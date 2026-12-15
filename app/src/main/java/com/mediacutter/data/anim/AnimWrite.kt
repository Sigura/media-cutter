package com.mediacutter.data.anim

import com.mediacutter.domain.AnimOut
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.Seams
import java.io.IOException

/** The composed canvas (ARGB, the source's width × height) of a source frame; the array may be reused by the next call. */
fun interface CanvasSource {
    fun canvas(source: Int, frame: Int): IntArray

    /** The canvas an output frame shows. */
    fun canvas(o: AnimOut): IntArray = canvas(o.source, o.frame)
}

/**
 * [base] with the seam fades of the output frames applied ([Seams]). A seam whose two end frames
 * differ by [Seams.MAX_DIFF] or more is left as it is.
 */
class FadedCanvases(private val base: CanvasSource) : CanvasSource {
    private val ends = HashMap<FramePos, IntArray>()
    private val close = HashMap<Pair<FramePos, FramePos>, Boolean>()

    override fun canvas(source: Int, frame: Int): IntArray = base.canvas(source, frame)

    override fun canvas(o: AnimOut): IntArray {
        val f = o.fade ?: return base.canvas(o.source, o.frame)
        val a = end(f.a)
        val b = end(f.b)
        if (!close.getOrPut(f.a to f.b) { Seams.meanDiff(a, b) < Seams.MAX_DIFF }) return base.canvas(o.source, o.frame)
        val c = base.canvas(o.source, o.frame).copyOf()
        Seams.apply(c, a, b, f.weight)
        return c
    }

    private fun end(p: FramePos) = ends.getOrPut(p) { base.canvas(p.source, p.frame).copyOf() }
}

/** A cut this writer can't save as asked; the message says why, for the user. */
class CutException(message: String) : IOException(message)

/** Progress and cancellation of a writer: [frame] of [total] written; true = stop. */
fun interface WriteProgress {
    fun onFrame(frame: Int, total: Int): Boolean
}

internal fun ByteSource.bytes(pos: Long, len: Int): ByteArray {
    val b = ByteArray(len)
    if (read(pos, b) < len) throw IOException("file ends early")
    return b
}

/** Copies [len] bytes at [pos] of [src] to [out] in 64 KB pieces. */
internal fun ByteSource.copyTo(out: java.io.OutputStream, pos: Long, len: Long) {
    val buf = ByteArray(64 * 1024)
    var p = pos
    var left = len
    while (left > 0) {
        val n = read(p, buf, 0, minOf(left, buf.size.toLong()).toInt())
        if (n <= 0) throw IOException("file ends early")
        out.write(buf, 0, n)
        p += n
        left -= n
    }
}
