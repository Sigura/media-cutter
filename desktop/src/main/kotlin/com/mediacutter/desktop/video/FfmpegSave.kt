package com.mediacutter.desktop.video

import com.mediacutter.data.save.SaveRequest
import com.mediacutter.domain.Clip
import com.mediacutter.domain.ExportPlan
import java.io.File
import java.io.IOException

/**
 * Writes the clips of a video cut to [part] (MP4) with ffmpeg. Exact: each clip decoded from its
 * first frame to its last and re-encoded in one go (H.264, or HEVC with the setting), at the
 * source's bitrate times *Quality*. *No quality loss*: each clip stream-copied from its keyframe,
 * then the copies joined. [progress] gets 0..1 and returns true to cancel. Blocking.
 */
class FfmpegSave(private val r: SaveRequest, private val clips: List<Clip>, private val hevc: Boolean) {
    private val totalUs = ExportPlan.durationUs(clips).coerceAtLeast(1)

    fun write(part: File, sound: Boolean, progress: (Float) -> Boolean) {
        if (r.keyframes) copy(part, sound, progress) else encode(part, sound, progress)
    }

    /** Clip [c] as an input, decoded from half a millisecond before its first frame for exactly its length. */
    private fun clipInput(c: Clip): List<String> {
        val t = r.tables[c.source]
        return listOf(
            "-seek_timestamp", "1", "-ss", Ffmpeg.us(t.baseUs + c.startUs - 500), "-t", Ffmpeg.us(c.durationUs), "-i", r.sources[c.source].path,
        )
    }

    private fun encode(part: File, sound: Boolean, progress: (Float) -> Boolean) {
        val (w, h) = displaySize(r.sources[clips[0].source])
        val inputs = clips.flatMap { clipInput(it) }
        val graph = buildString {
            for (k in clips.indices) {
                append("[$k:v:0]scale=$w:$h:force_original_aspect_ratio=decrease,pad=$w:$h:(ow-iw)/2:(oh-ih)/2,setsar=1,format=yuv420p,setpts=PTS-STARTPTS[v$k];")
                if (sound) append("[$k:a:0]aresample=48000,aformat=channel_layouts=stereo,asetpts=PTS-STARTPTS[a$k];")
            }
            for (k in clips.indices) append(if (sound) "[v$k][a$k]" else "[v$k]")
            append("concat=n=${clips.size}:v=1:a=${if (sound) 1 else 0}[v]")
            if (sound) append("[a]")
        }
        val codec = if (hevc && "libx265" in Ffmpeg.encoders) listOf("-c:v", "libx265", "-tag:v", "hvc1") else listOf("-c:v", "libx264")
        val rate = r.videoBitrate?.let { listOf("-b:v", "$it", "-maxrate", "${it * 3 / 2}", "-bufsize", "${it * 2}") } ?: listOf("-crf", "20")
        val cmd = listOf(Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin", "-y", "-progress", "pipe:1") + inputs +
            listOf("-filter_complex", graph, "-map", "[v]") + (if (sound) listOf("-map", "[a]", "-c:a", "aac", "-b:a", "192k") else emptyList()) +
            codec + rate + listOf("-preset", "medium", "-movflags", "+faststart", "-f", "mp4", part.path)
        run(cmd, 0L, progress)
    }

    private fun copy(part: File, sound: Boolean, progress: (Float) -> Boolean) {
        val dir = File(part.path + ".d")
        dir.mkdirs()
        try {
            var doneUs = 0L
            val segments = clips.mapIndexed { k, c ->
                val seg = File(dir, "$k.mp4")
                // Half a millisecond late: a copy starts at the keyframe at or before the seek point.
                // A clip ends right before a keyframe when the source has B-frames (ExportPlan), so its
                // first [Clip.frames] packets from the keyframe are exactly its frames; a time limit
                // would let B-frames shown after the end through. The sound stops at the clip's length.
                val t = r.tables[c.source]
                val cmd = listOf(Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin", "-y", "-progress", "pipe:1") +
                    listOf("-seek_timestamp", "1", "-ss", Ffmpeg.us(t.baseUs + c.startUs + 500), "-i", r.sources[c.source].path) +
                    listOf("-map", "0:v:0") + (if (sound) listOf("-map", "0:a:0") else listOf("-an")) +
                    listOf("-frames:v", "${c.frames}", "-t", Ffmpeg.us(c.durationUs), "-c", "copy", "-avoid_negative_ts", "make_zero", "-f", "mp4", seg.path)
                run(cmd, doneUs, progress)
                doneUs += c.durationUs
                seg
            }
            val list = File(dir, "list.txt")
            list.writeText(segments.joinToString("") { "file '${it.path.replace("'", "'\\''")}'\n" })
            run(
                listOf(Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin", "-y", "-f", "concat", "-safe", "0", "-i", list.path, "-c", "copy", "-movflags", "+faststart", "-f", "mp4", part.path),
                totalUs, progress,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Runs one ffmpeg; its `-progress` output moves [progress] on from [doneUs] of the whole. */
    private fun run(cmd: List<String>, doneUs: Long, progress: (Float) -> Boolean) {
        val p = Ffmpeg.start(cmd)
        val err = Drain(p.errorStream)
        var cancelled = false
        try {
            p.inputStream.bufferedReader().useLines { lines ->
                for (l in lines) {
                    val us = l.removePrefix("out_time_us=").takeIf { it != l }?.toLongOrNull() ?: continue
                    if (progress(((doneUs + us).toFloat() / totalUs).coerceIn(0f, 1f))) {
                        cancelled = true
                        break
                    }
                }
            }
            if (!cancelled) p.waitFor()
        } finally {
            p.destroy()
        }
        if (cancelled) throw InterruptedException()
        if (p.waitFor() != 0) throw IOException("ffmpeg failed: ${err.tail()}")
    }

    /** The picture size of [file], turned upright. */
    private fun displaySize(file: File): Pair<Int, Int> {
        val i = FfmpegVideoReader(file.path).info()
        return if (i.rotation == 90 || i.rotation == 270) i.height to i.width else i.width to i.height
    }
}
