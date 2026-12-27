package com.mediacutter.desktop.video

import com.mediacutter.data.save.CombineJob
import com.mediacutter.domain.Combine
import com.mediacutter.domain.Layout
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * Writes a *Combine* plan of videos to [part] (MP4) with ffmpeg, as the Android app's Transformer
 * composition does. Side by side: each input cut to the row's frame count, sped to the row's rate,
 * scaled to its tile and laid over a black frame, with the sound of [CombineJob.audioFrom]. One
 * after another: each input scaled to its rect, centred on a black frame and joined, with silence
 * where an input has no sound. [progress] gets 0..1 and returns true to cancel. Blocking.
 */
fun writeCombinedVideo(job: CombineJob, part: File, progress: (Float) -> Boolean) {
    val plan = job.plan
    val inputs = ArrayList<String>()
    val graph = StringBuilder()
    var sound = false
    if (plan.layout == Layout.SIDE_BY_SIDE) {
        val n = plan.frames!!
        val fps = plan.fps!!
        job.inputs.forEachIndexed { i, p ->
            val t = p.table!!
            if (n < t.count) inputs += listOf("-t", Ffmpeg.us(t.timeUs(n)))
            inputs += listOf("-i", p.file.path)
            val pl = plan.placements[i]
            val speed = plan.speeds[i]
            val pts = if (abs(speed - 1) > 1e-4) "(PTS-STARTPTS)/${num(speed)}" else "PTS-STARTPTS"
            graph.append("[$i:v:0]setpts=$pts,scale=${pl.width}:${pl.height},setsar=1[v$i];")
            if (i == job.audioFrom && p.input.hasAudio) {
                sound = true
                val tempo = if (abs(speed - 1) > 1e-4) "atempo=${num(speed)}," else ""
                graph.append("[$i:a:0]${tempo}aresample=48000,aformat=channel_layouts=stereo,asetpts=PTS-STARTPTS[a];")
            }
        }
        graph.append("color=c=black:s=${plan.width}x${plan.height}:r=${num(fps)}[b0];")
        job.inputs.indices.forEach { i ->
            val pl = plan.placements[i]
            val next = if (i == job.inputs.lastIndex) "v" else "b${i + 1}"
            graph.append("[b$i][v$i]overlay=${pl.x}:${pl.y}:eof_action=repeat[$next];")
        }
        graph.setLength(graph.length - 1)
    } else {
        sound = job.inputs.any { it.input.hasAudio }
        job.inputs.forEachIndexed { i, p ->
            inputs += listOf("-i", p.file.path)
            val pl = plan.placements[i]
            val f = plan.fps
            val drop = if (f != null && p.input.fps > f * 1.001) "fps=${num(f)}," else ""
            graph.append(
                "[$i:v:0]${drop}scale=${pl.width}:${pl.height},pad=${plan.width}:${plan.height}:${pl.x}:${pl.y}:black," +
                    "setsar=1,format=yuv420p,setpts=PTS-STARTPTS[v$i];",
            )
            if (sound) {
                if (p.input.hasAudio) {
                    graph.append("[$i:a:0]aresample=48000,aformat=channel_layouts=stereo,asetpts=PTS-STARTPTS[a$i];")
                } else {
                    graph.append("anullsrc=r=48000:cl=stereo,atrim=duration=${num(p.input.durationUs / 1e6)}[a$i];")
                }
            }
        }
        job.inputs.indices.forEach { i -> graph.append(if (sound) "[v$i][a$i]" else "[v$i]") }
        graph.append("concat=n=${job.inputs.size}:v=1:a=${if (sound) 1 else 0}[v]")
        if (sound) graph.append("[a]")
    }
    val rate = Combine.videoBitrate(job.inputs.map { it.input }, plan)
    val length = if (plan.layout == Layout.SIDE_BY_SIDE) listOf("-frames:v", "${plan.frames}", "-t", Ffmpeg.us(plan.durationUs)) else emptyList()
    val cmd = listOf(Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin", "-y", "-progress", "pipe:1") + inputs +
        listOf("-filter_complex", graph.toString(), "-map", "[v]") +
        (if (sound) listOf("-map", "[a]", "-c:a", "aac", "-b:a", "192k") else emptyList()) +
        Ffmpeg.videoCodec(job.hevc) + listOf("-pix_fmt", "yuv420p", "-b:v", "$rate", "-maxrate", "${rate * 3 / 2}", "-bufsize", "${rate * 2}") +
        length + listOf("-fps_mode", "vfr", "-preset", "medium", "-movflags", "+faststart", "-f", "mp4", part.path)
    Ffmpeg.runWithProgress(cmd, 0L, plan.durationUs, progress)
}

private fun num(d: Double) = String.format(Locale.US, "%.6f", d).trimEnd('0').trimEnd('.')
