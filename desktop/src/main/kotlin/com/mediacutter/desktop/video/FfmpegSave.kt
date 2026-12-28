package com.mediacutter.desktop.video

import com.mediacutter.data.save.SaveRequest
import com.mediacutter.domain.Clip
import com.mediacutter.domain.ExportPlan
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.Seams
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.File

/**
 * Writes the clips of a video cut to [part] (MP4) with ffmpeg. Exact: each clip decoded from its
 * first frame to its last and re-encoded in one go (HEVC for an HEVC source, as Transformer keeps the source's codec, else H.264), at the
 * source's bitrate times *Quality*, with *Smooth seams* faded in by ffmpeg's blend. *No quality loss*: each clip stream-copied from its keyframe,
 * then the copies joined. [progress] gets 0..1 and returns true to cancel. Blocking.
 *
 * HDR sources stay HDR in an exact save when they share one transfer, as 10-bit HEVC (Transformer
 * keeps HDR too), and without *Smooth seams* (Android's seam effect leaves HDR alone). An ffmpeg
 * without libx265, or files that differ in HDR, get their HDR clips tone-mapped to SDR instead.
 */
class FfmpegSave(private val r: SaveRequest, private val clips: List<Clip>) {
    private val totalUs = ExportPlan.durationUs(clips)

    /** Returns a note for the saved message, or null. */
    fun write(part: File, sound: Boolean, progress: (Float) -> Boolean): String? {
        if (r.keyframes) {
            copy(part, sound, progress)
            return null
        }
        return encode(part, sound, progress)
    }

    /** Clip [c] as an input, decoded from half a millisecond before its first frame for exactly its length. */
    private fun clipInput(c: Clip): List<String> {
        val t = r.tables[c.source]
        return listOf(
            "-seek_timestamp", "1", "-ss", Ffmpeg.us(t.baseUs + c.startUs - 500), "-t", Ffmpeg.us(c.durationUs), "-i", r.sources[c.source].path,
        )
    }

    private fun encode(part: File, sound: Boolean, progress: (Float) -> Boolean): String? {
        val first = r.sources[clips[0].source]
        val (w, h) = displaySize(first)
        val hevc = FfmpegVideoReader(first.path).info().mime == "video/hevc"
        val transfers = clips.map { it.source }.distinct().associateWith { FfmpegVideoReader(r.sources[it].path).hdrTransfer() }
        // HDR stays only when every clip has the same transfer; else the HDR clips are tone-mapped to SDR.
        val transfer = transfers.values.distinct().singleOrNull()
        val keepHdr = transfer != null && "libx265" in Ffmpeg.encoders
        val toSdr = !keepHdr && transfers.values.any { it != null }
        fun fit(source: Int) = "scale=$w:$h:force_original_aspect_ratio=decrease,pad=$w:$h:(ow-iw)/2:(oh-ih)/2" +
            if (!keepHdr && transfers[source] != null) ",zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv" else ""
        val pixels = if (keepHdr) "yuv420p10le" else "yuv420p"
        val seams = if (r.smoothSeams && !keepHdr) seamFiles(part, ::fit, w, h) else emptyMap()
        try {
            val inputs = clips.flatMap { clipInput(it) } + seams.values.flatMap { listOf("-loop", "1", "-i", it.path) }
            val seamInput = seams.keys.withIndex().associate { (k, clip) -> clip to clips.size + k }
            val fades = if (seams.isEmpty()) emptyList() else Seams.clipFades(clips, Seams.videoSeams(clips), r.tables::get)
            val graph = buildString {
                for (k in clips.indices) {
                    append("[$k:v:0]${fit(clips[k].source)},setsar=1,setpts=PTS-STARTPTS")
                    // The seam before clip k fades out over its first frames, the one after it in over its last. Frames
                    // are told apart by their time from the clip's first one (blend's frame count starts at 1 on some versions).
                    val tol = r.tables[clips[k].source].let { t -> t.spanUs(clips[k].first, clips[k].first) / 2 }
                    fun weight(after: Boolean) = fades[k].filter { it.afterSeam == after }.takeIf { it.isNotEmpty() }
                        ?.joinToString("+") { f -> "if(lt(abs(T-${num(f.relUs / 1e6)}),${num(tol / 1e6)}),${num(f.weight.toDouble())},0)" }
                    val blends = listOfNotNull(
                        seamInput[k]?.let { i -> weight(true)?.let { i to it } },
                        seamInput[k + 1]?.let { i -> weight(false)?.let { i to it } },
                    )
                    if (blends.isEmpty()) {
                        append(",format=$pixels[v$k];")
                    } else {
                        append(",format=gbrp[s$k];")
                        var cur = "s$k"
                        for ((i, w8) in blends) {
                            append("[$i:v:0]scale=$w:$h,format=gbrp[r${k}_$i];")
                            append("[$cur][r${k}_$i]blend=all_expr='A+($w8)*(B-127.5)':shortest=1[t${k}_$i];")
                            cur = "t${k}_$i"
                        }
                        append("[$cur]format=$pixels[v$k];")
                    }
                    if (sound) append("[$k:a:0]aresample=48000,aformat=channel_layouts=stereo,asetpts=PTS-STARTPTS[a$k];")
                }
                for (k in clips.indices) append(if (sound) "[v$k][a$k]" else "[v$k]")
                append("concat=n=${clips.size}:v=1:a=${if (sound) 1 else 0}[v]")
                if (sound) append("[a]")
            }
            val codec = if (!keepHdr) Ffmpeg.videoCodec(hevc) else listOf(
                "-c:v", "libx265", "-tag:v", "hvc1", "-x265-params", "colorprim=bt2020:transfer=$transfer:colormatrix=bt2020nc",
                "-color_primaries", "bt2020", "-color_trc", transfer!!, "-colorspace", "bt2020nc",
            )
            val rate = r.videoBitrate?.let { listOf("-b:v", "$it", "-maxrate", "${it * 3 / 2}", "-bufsize", "${it * 2}") } ?: listOf("-crf", "20")
            val cmd = listOf(Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin", "-y", "-progress", "pipe:1") + inputs +
                listOf("-filter_complex", graph, "-map", "[v]") + (if (sound) listOf("-map", "[a]", "-c:a", "aac", "-b:a", "192k") else emptyList()) +
                codec + rate + listOf("-preset", "medium", "-movflags", "+faststart", "-f", "mp4", part.path)
            run(cmd, 0L, progress)
        } finally {
            seams.values.forEach { it.delete() }
        }
        return when {
            keepHdr && !hevc -> "as HEVC, to keep HDR"
            toSdr && transfer != null -> "as SDR: this ffmpeg can't encode HDR"
            toSdr -> "as SDR: the joined files differ in HDR"
            else -> null
        }
    }

    /**
     * *Smooth seams*: per clip after a seam, the difference picture of the seam (as Android's
     * SeamEffect: (a − b) / 2 + 127.5 per RGB channel, at most [RESIDUAL_WIDTH] wide) in a PNG next
     * to [part]. A seam whose ends differ by [Seams.MAX_DIFF] or more is left as it is.
     */
    private fun seamFiles(part: File, fit: (Int) -> String, w: Int, h: Int): Map<Int, File> {
        val rw = minOf(RESIDUAL_WIDTH, w)
        val rh = maxOf(1, h * rw / w)
        fun frame(p: FramePos): IntArray? {
            val t = r.tables[p.source]
            val cmd = listOf(
                Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin",
                "-seek_timestamp", "1", "-ss", Ffmpeg.us(t.baseUs + t.timeUs(p.frame) - 500), "-i", r.sources[p.source].path,
                "-frames:v", "1", "-an", "-vf", "${fit(p.source)},scale=$rw:$rh", "-pix_fmt", "bgra", "-f", "rawvideo", "-",
            )
            return bgraImage(cmd, rw, rh)?.let { b -> IntArray(rw * rh).also { b.readPixels(it) } }
        }
        val out = LinkedHashMap<Int, File>()
        try {
            writeSeams(out, rw, rh, part, ::frame)
        } catch (e: Throwable) {
            out.values.forEach { it.delete() }
            throw e
        }
        return out
    }

    private fun writeSeams(out: MutableMap<Int, File>, rw: Int, rh: Int, part: File, frame: (FramePos) -> IntArray?) {
        for (s in Seams.videoSeams(clips)) {
            val a = frame(s.a) ?: continue
            val b = frame(s.b) ?: continue
            if (Seams.meanDiff(a, b) >= Seams.MAX_DIFF) continue
            val px = Seams.residual(a, b)
            val bytes = ByteBuffer.allocate(px.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asIntBuffer().put(px) }.array()
            val png = Image.makeRaster(ImageInfo(rw, rh, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), bytes, rw * 4)
                .encodeToData(EncodedImageFormat.PNG) ?: throw IOException("Can't write the seam picture")
            val f = File(part.parentFile, "${part.name}.seam${s.clip}.png")
            out[s.clip] = f
            f.writeBytes(png.bytes)
        }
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

    private fun run(cmd: List<String>, doneUs: Long, progress: (Float) -> Boolean) = Ffmpeg.runWithProgress(cmd, doneUs, totalUs, progress)

    private companion object {
        /** Width of the difference pictures: a seam's difference is smooth, so a small one does. */
        const val RESIDUAL_WIDTH = 480
    }

    /** The picture size of [file], turned upright. */
    private fun displaySize(file: File): Pair<Int, Int> {
        val i = FfmpegVideoReader(file.path).info()
        return if (i.rotation == 90 || i.rotation == 270) i.height to i.width else i.width to i.height
    }
}
