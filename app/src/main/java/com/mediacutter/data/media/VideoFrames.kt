package com.mediacutter.data.media

import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.mediacutter.domain.FrameTable
import com.mediacutter.domain.Grey
import java.io.IOException

/**
 * The frames of a video without decoding them (sample times and sync flags from the container)
 * and their 64×64 grey analysis through `MediaCodec` (todo §13.1, rules 1–6). Blocking and
 * cancellable through [isCancelled]; call on a background thread.
 */
class VideoFrames(private val path: String) : VideoReader {
    override fun thumbnailer(): VideoThumbnailer = RetrieverThumbnailer(path)

    override fun info(): VideoInfo {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(path)
            val v = videoTrack(ex) ?: throw IOException("no video track")
            val f = ex.getTrackFormat(v)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            val hasAudio = (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            val bitrate = f.bitrate()
            val other = (0 until ex.trackCount).filter { it != v }.sumOf { ex.getTrackFormat(it).bitrate() }
            val decodable = try {
                f.setString(MediaFormat.KEY_FRAME_RATE, null)
                MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(f) != null
            } catch (e: IllegalArgumentException) {
                false
            }
            return VideoInfo(
                f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT),
                if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION) else 0,
                if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L,
                mime, hasAudio, decodable, bitrate, other,
            )
        } finally {
            ex.release()
        }
    }

    /** Every frame's time and keyframe flag: walks the samples, reads no picture data. */
    override fun table(isCancelled: () -> Boolean, progress: (Float) -> Unit): FrameTable {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(path)
            val v = videoTrack(ex) ?: throw IOException("no video track")
            ex.selectTrack(v)
            val f = ex.getTrackFormat(v)
            val duration = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
            var times = LongArray(4096)
            var sync = BooleanArray(4096)
            var n = 0
            while (true) {
                val t = ex.sampleTime
                if (t < 0) break
                if (n == times.size) {
                    times = times.copyOf(n * 2)
                    sync = sync.copyOf(n * 2)
                }
                times[n] = t
                sync[n] = ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                n++
                if (n % 2048 == 0) {
                    if (isCancelled()) throw InterruptedException()
                    if (duration > 0) progress((t.toFloat() / duration).coerceIn(0f, 1f))
                }
                if (!ex.advance()) break
            }
            if (n == 0) throw IOException("no video frames")
            val ts = times.copyOf(n)
            val last = if (duration > 0) (duration - (ts.max() - ts.min())).takeIf { it in 1..1_000_000 } ?: -1 else -1
            return FrameTable.fromSamples(ts, sync.copyOf(n), last)
        } finally {
            ex.release()
        }
    }

    /**
     * Decodes frames from [from] on and reports `diff` / `mean` of each through [chunk] about four
     * times a second: `chunk(first, diffs, means, analysedUpTo)`. Frames the decoder skips get the
     * picture after them, frames after the decoder's last picture repeat it. Stops at [until]
     * (exclusive). [onGrey] gets each frame's grey picture (a reused buffer), from [from] - 1 on.
     */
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
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(path)
            val v = videoTrack(ex) ?: throw IOException("no video track")
            ex.selectTrack(v)
            val format = ex.getTrackFormat(v)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw IOException("no video type")
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            format.setInteger(MediaFormat.KEY_PRIORITY, 1) // not real time
            format.setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            ex.seekTo(table.baseUs + table.timeUs(start), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val grey = ByteArray(Grey.SIZE * Grey.SIZE)
            var prev: ByteArray? = null
            val diffs = FloatArray(until - start) { Float.NaN }
            val means = FloatArray(until - start) { Float.NaN }
            var next = start // the next frame to fill
            var flushed = start // frames before this were reported
            var lastFlush = System.nanoTime()
            val info = MediaCodec.BufferInfo()
            var inputDone = false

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
                if (!inputDone) {
                    val inIx = codec.dequeueInputBuffer(10_000)
                    if (inIx >= 0) {
                        val buf = codec.getInputBuffer(inIx)!!
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIx, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val outIx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIx < 0) continue
                val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                if (info.size > 0) {
                    val idx = table.frameAt(info.presentationTimeUs - table.baseUs)
                    if (idx >= next) {
                        val full = colorRange(codec.getOutputFormat(outIx), format) == MediaFormat.COLOR_RANGE_FULL
                        codec.getOutputImage(outIx)?.use { img ->
                            val plane = img.planes[0]
                            val buf = plane.buffer
                            val crop = img.cropRect
                            // 10-bit output (P010) has two bytes per Y sample; 8-bit Y always has one.
                            val sixteenBit = img.format == ImageFormat.YCBCR_P010 || plane.pixelStride == 2
                            Grey.fromYPlane(
                                crop.width(), crop.height(), crop.left, crop.top, plane.rowStride, plane.pixelStride,
                                sixteenBit, full, grey,
                            ) { buf.get(it).toInt() }
                        }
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
                }
                codec.releaseOutputBuffer(outIx, false)
                if (eos) break
                if (System.nanoTime() - lastFlush > 250_000_000L) flush()
            }
            // The decoder ended before [until] (samples it never output): the rest repeat the last
            // picture, so the table is complete and isn't analysed again on every open.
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
            try {
                codec?.stop()
            } catch (e: IllegalStateException) {
                // Already stopped by an error.
            }
            codec?.release()
            ex.release()
        }
    }

    /** The output's colour range, else the track's; limited when neither says. */
    private fun colorRange(output: MediaFormat, track: MediaFormat): Int = when {
        output.containsKey(MediaFormat.KEY_COLOR_RANGE) -> output.getInteger(MediaFormat.KEY_COLOR_RANGE)
        track.containsKey(MediaFormat.KEY_COLOR_RANGE) -> track.getInteger(MediaFormat.KEY_COLOR_RANGE)
        else -> MediaFormat.COLOR_RANGE_LIMITED
    }

    private fun MediaFormat.bitrate(): Int = if (containsKey(MediaFormat.KEY_BIT_RATE)) getInteger(MediaFormat.KEY_BIT_RATE) else 0

    private fun videoTrack(ex: MediaExtractor): Int? =
        (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
}

/** Thumbnails through one `MediaMetadataRetriever` (Media Viewer README §3.4). */
private class RetrieverThumbnailer(private val path: String) : VideoThumbnailer {
    private var r: MediaMetadataRetriever? = null

    override fun frame(us: Long, exact: Boolean, w: Int, h: Int): ImageBitmap? {
        val r = r ?: MediaMetadataRetriever().also {
            it.setDataSource(path)
            r = it
        }
        val option = if (exact) MediaMetadataRetriever.OPTION_CLOSEST else MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        val bmp = if (Build.VERSION.SDK_INT >= 27) {
            r.getScaledFrameAtTime(us, option, w, h)
        } else {
            r.getFrameAtTime(us, option)?.let { b -> Bitmap.createScaledBitmap(b, w, h, true).also { if (it !== b) b.recycle() } }
        }
        return bmp?.asImageBitmap()
    }

    override fun release() {
        r?.release()
    }
}
