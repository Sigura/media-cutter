package com.mediacutter.desktop.video

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.mediacutter.data.media.VideoInfo
import com.mediacutter.data.media.VideoReader
import com.mediacutter.data.media.VideoThumbnailer
import com.mediacutter.domain.FrameTable
import com.mediacutter.domain.Grey
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A video's frames through ffprobe and ffmpeg: the frame table from the packets (no decoding) and
 * the grey analysis from ffmpeg's decoder, mapped to frames by their presentation times as the
 * Android reader does with MediaCodec.
 */
class FfmpegVideoReader(private val path: String) : VideoReader {
    /** The video stream's index in the file (cover pictures are skipped). */
    private var stream = -1

    override fun info(): VideoInfo {
        val f = Ffmpeg.flat(
            Ffmpeg.run(
                listOf(
                    Ffmpeg.ffprobe!!, "-v", "error", "-show_entries",
                    "format=duration,bit_rate:stream=index,codec_type,codec_name,width,height,bit_rate,duration:" +
                        "stream_disposition=attached_pic:stream_tags=rotate:stream_side_data=rotation",
                    "-of", "flat", path,
                ),
            ),
        )
        val streams = f.keys.mapNotNull { Regex("""streams\.stream\.(\d+)\.codec_type""").matchEntire(it)?.groupValues?.get(1)?.toInt() }.sorted()
        fun s(i: Int, k: String) = f["streams.stream.$i.$k"]
        val v = streams.firstOrNull { s(it, "codec_type") == "video" && s(it, "disposition.attached_pic") != "1" } ?: throw IOException("no video track")
        stream = s(v, "index")?.toIntOrNull() ?: v
        // The display matrix turns counterclockwise; Android's rotation, like the old `rotate` tag, clockwise.
        val rotation = s(v, "side_data_list.side_data.0.rotation")?.toDoubleOrNull()?.let { Math.floorMod(-it.toInt(), 360) }
            ?: s(v, "tags.rotate")?.toIntOrNull()?.let { Math.floorMod(it, 360) } ?: 0
        val durationUs = ((s(v, "duration") ?: f["format.duration"])?.toDoubleOrNull() ?: 0.0).times(1e6).toLong()
        val bitrate = s(v, "bit_rate")?.toIntOrNull() ?: 0
        val other = streams.filter { it != v }.sumOf { s(it, "bit_rate")?.toIntOrNull() ?: 0 }
        val codec = s(v, "codec_name")
        return VideoInfo(
            s(v, "width")?.toIntOrNull() ?: 0, s(v, "height")?.toIntOrNull() ?: 0, rotation, durationUs,
            "video/" + (codec ?: "unknown"), streams.any { s(it, "codec_type") == "audio" }, codec != null, bitrate, other,
        )
    }

    /** The video's HDR transfer (`smpte2084` for PQ, `arib-std-b67` for HLG), null for SDR. */
    fun hdrTransfer(): String? {
        val f = Ffmpeg.flat(
            Ffmpeg.run(listOf(Ffmpeg.ffprobe!!, "-v", "error", "-select_streams", "${stream()}", "-show_entries", "stream=color_transfer", "-of", "flat", path)),
        )
        return f.values.firstOrNull { it == "smpte2084" || it == "arib-std-b67" }
    }

    private fun stream(): Int {
        if (stream < 0) info()
        return stream
    }

    override fun table(isCancelled: () -> Boolean, progress: (Float) -> Unit): FrameTable {
        val duration = info().durationUs
        val p = Ffmpeg.start(
            listOf(Ffmpeg.ffprobe!!, "-v", "error", "-select_streams", "${stream()}", "-show_entries", "packet=pts_time,dts_time,flags", "-of", "csv=p=0", path),
        )
        val err = Drain(p.errorStream)
        var times = LongArray(4096)
        var sync = BooleanArray(4096)
        var n = 0
        try {
            p.inputStream.bufferedReader().useLines { lines ->
                for (l in lines) {
                    // pts_time,dts_time,flags; a packet without a presentation time uses its decoding time.
                    val parts = l.split(',')
                    if (parts.size < 3) continue
                    val t = (parts[0].toDoubleOrNull() ?: parts[1].toDoubleOrNull() ?: continue).times(1e6).let { Math.round(it) }
                    if (n == times.size) {
                        times = times.copyOf(n * 2)
                        sync = sync.copyOf(n * 2)
                    }
                    times[n] = t
                    sync[n] = parts.last().startsWith("K")
                    n++
                    if (n % 2048 == 0) {
                        if (isCancelled()) throw InterruptedException()
                        if (duration > 0) progress((t.toFloat() / duration).coerceIn(0f, 1f))
                    }
                }
            }
        } finally {
            p.destroy()
        }
        if (p.waitFor() != 0 && n == 0) throw IOException("ffprobe failed: ${err.tail()}")
        if (n == 0) throw IOException("no video frames")
        val ts = times.copyOf(n)
        val last = if (duration > 0) (duration - (ts.max() - ts.min())).takeIf { it in 1..1_000_000 } ?: -1 else -1
        return FrameTable.fromSamples(ts, sync.copyOf(n), last)
    }

    override fun analyse(
        table: FrameTable,
        from: Int,
        until: Int,
        isCancelled: () -> Boolean,
        chunk: (Int, FloatArray, FloatArray, Int) -> Unit,
        onGrey: ((Int, ByteArray) -> Unit)?,
    ) {
        // diff[from - 1] needs the picture of from - 1 again.
        val start = (from - 1).coerceAtLeast(0)
        // A 256×256 nearest-neighbour picture has exactly the pixels Grey.sample reads at 4 points per cell.
        val side = Grey.SIZE * 4
        val p = Ffmpeg.start(
            listOf(
                Ffmpeg.ffmpeg!!, "-hide_banner", "-nostdin", "-noaccurate_seek", "-seek_timestamp", "1",
                "-ss", Ffmpeg.us(table.baseUs + table.timeUs(start)), "-noautorotate", "-i", path,
                "-map", "0:${stream()}", "-copyts", "-an", "-fps_mode", "passthrough",
                "-vf", "scale=$side:$side:flags=neighbor:out_range=full,format=gray,showinfo",
                "-f", "rawvideo", "-",
            ),
        )
        val pts = LinkedBlockingQueue<Long>()
        val err = Drain(p.errorStream) { l ->
            if ("Parsed_showinfo" in l) Regex("""pts_time:\s*(-?[0-9.]+)""").find(l)?.groupValues?.get(1)?.toDoubleOrNull()?.let { pts.add(Math.round(it * 1e6)) }
        }
        try {
            val input = DataInputStream(p.inputStream.buffered(1 shl 20))
            val picture = ByteArray(side * side)
            val grey = ByteArray(Grey.SIZE * Grey.SIZE)
            var prev: ByteArray? = null
            val diffs = FloatArray(until - start) { Float.NaN }
            val means = FloatArray(until - start) { Float.NaN }
            var next = start
            var flushed = start
            var lastFlush = System.nanoTime()

            fun flush() {
                // From the frame before: its diff became known with this chunk's first picture.
                val first = (flushed - 1).coerceAtLeast(start)
                if (next <= first) return
                chunk(first, diffs.copyOfRange(first - start, next - start), means.copyOfRange(first - start, next - start), next)
                flushed = next
                lastFlush = System.nanoTime()
            }

            while (next < until) {
                if (isCancelled()) throw InterruptedException()
                try {
                    input.readFully(picture)
                } catch (e: EOFException) {
                    break
                }
                val t = pts.poll(10, TimeUnit.SECONDS) ?: throw IOException("ffmpeg gave no frame times: ${err.tail()}")
                val idx = table.frameAt(t - table.baseUs)
                if (idx >= next) {
                    Grey.sample(side, side, grey) { x, y -> picture[y * side + x].toInt() and 0xff }
                    val m = Grey.mean(grey)
                    // Frames the decoder skipped repeat this picture.
                    while (next <= idx && next < until) {
                        if (next > start) diffs[next - 1 - start] = prev?.let { Grey.diff(it, grey) } ?: 0f
                        means[next - start] = m
                        onGrey?.invoke(next, grey)
                        grey.copyInto(prev ?: ByteArray(grey.size).also { prev = it })
                        next++
                    }
                }
                if (System.nanoTime() - lastFlush > 250_000_000L) flush()
            }
            if (next == start) throw IOException("ffmpeg decoded nothing: ${err.tail()}")
            // The decoder ended before [until]: the rest repeat the last picture, as on Android.
            val last = prev
            if (next < until && last != null) {
                val m = Grey.mean(last)
                while (next < until) {
                    if (next > start) diffs[next - 1 - start] = 0f
                    means[next - start] = m
                    onGrey?.invoke(next, last)
                    next++
                }
            }
            flush()
        } finally {
            p.destroy()
        }
    }

    override fun thumbnailer(): VideoThumbnailer = FfmpegThumbnailer(path)
}

/** One ffmpeg run per thumbnail: a keyframe seek is fast, an exact one decodes from the keyframe before. */
private class FfmpegThumbnailer(private val path: String) : VideoThumbnailer {
    override fun frame(us: Long, exact: Boolean, w: Int, h: Int): ImageBitmap? {
        val cmd = listOf(Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin") +
            (if (exact) emptyList() else listOf("-noaccurate_seek")) +
            listOf(
                // Half a millisecond early: the frame starting at [us] is the first one at or after it.
                "-seek_timestamp", "1", "-ss", Ffmpeg.us(us - 500), "-i", path,
                "-frames:v", "1", "-an", "-vf", "scale=$w:$h", "-pix_fmt", "bgra", "-f", "rawvideo", "-",
            )
        return bgraImage(cmd, w, h)
    }

    override fun release() {}
}

/** The first [w]×[h] BGRA picture [cmd] writes, or null when it writes none. */
fun bgraImage(cmd: List<String>, w: Int, h: Int): ImageBitmap? {
    val p = Ffmpeg.start(cmd)
    val err = Drain(p.errorStream)
    val bytes = ByteArray(w * h * 4)
    try {
        DataInputStream(p.inputStream).readFully(bytes)
    } catch (e: EOFException) {
        if (p.waitFor() != 0) throw IOException("ffmpeg failed: ${err.tail()}")
        return null
    } finally {
        p.destroy()
    }
    return Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), bytes, w * 4).toComposeImageBitmap()
}
