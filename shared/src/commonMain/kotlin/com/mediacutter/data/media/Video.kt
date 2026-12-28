package com.mediacutter.data.media

import androidx.compose.ui.graphics.ImageBitmap
import com.mediacutter.domain.FrameTable

/** What the editor needs to know about a video before it opens (todo §13.1). */
class VideoInfo(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val durationUs: Long,
    val mime: String,
    val hasAudio: Boolean,
    /** A platform decoder for the video track exists. */
    val decodable: Boolean,
    /** The video track's bitrate as the container states it, 0 when it doesn't. */
    val bitrate: Int = 0,
    /** The other tracks' stated bitrates together. */
    val otherBitrate: Int = 0,
)

/**
 * The platform's reader of a video's frames: the frame table from the container and the 64×64 grey
 * analysis (todo §13.1, rules 1–6). Blocking and cancellable through `isCancelled`; call on a background thread.
 */
interface VideoReader {
    fun info(): VideoInfo

    /** Every frame's time and keyframe flag: walks the samples, reads no picture data. */
    fun table(isCancelled: () -> Boolean, progress: (Float) -> Unit = {}): FrameTable

    /**
     * Decodes frames from [from] on and reports `diff` / `mean` of each through [chunk] about four
     * times a second: `chunk(first, diffs, means, analysedUpTo)`. Stops at [until] (exclusive).
     * [onGrey] gets each frame's grey picture (a reused buffer), from [from] - 1 on.
     */
    fun analyse(
        table: FrameTable,
        from: Int,
        until: Int = table.count,
        isCancelled: () -> Boolean,
        chunk: (Int, FloatArray, FloatArray, Int) -> Unit,
        onGrey: ((Int, ByteArray) -> Unit)? = null,
    )

    /** A grabber of thumbnails, used and released on one thread. */
    fun thumbnailer(): VideoThumbnailer
}

interface VideoThumbnailer {
    /** The frame at [us], or the keyframe before it unless [exact], scaled to [w]×[h]. */
    fun frame(us: Long, exact: Boolean, w: Int, h: Int): ImageBitmap?
    fun release()
}
