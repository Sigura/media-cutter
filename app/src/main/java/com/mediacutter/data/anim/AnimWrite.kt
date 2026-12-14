package com.mediacutter.data.anim

import java.io.IOException

/** The composed canvas (ARGB, the source's width × height) of a source frame; the array may be reused by the next call. */
fun interface CanvasSource {
    fun canvas(source: Int, frame: Int): IntArray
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
