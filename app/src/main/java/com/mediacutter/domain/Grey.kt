package com.mediacutter.domain

import kotlin.math.abs

/** The detector's 64×64 grey frames (todo §13.1, rule 1). */
object Grey {
    const val SIZE = 64

    /**
     * Samples [w]×[h] brightness values (0–255, from [luma]) into [out], 64×64: each cell is the
     * average of a 4×4 grid of points inside it, enough to see cuts and fades, cheap on 4K frames.
     */
    inline fun sample(w: Int, h: Int, out: ByteArray, luma: (x: Int, y: Int) -> Int) {
        val n = SIZE * 4
        for (cy in 0 until SIZE) for (cx in 0 until SIZE) {
            var sum = 0
            for (sy in 0 until 4) {
                val y = ((cy * 4 + sy) * 2 + 1) * h / (n * 2)
                for (sx in 0 until 4) {
                    val x = ((cx * 4 + sx) * 2 + 1) * w / (n * 2)
                    sum += luma(x, y)
                }
            }
            out[cy * SIZE + cx] = (sum / 16).toByte()
        }
    }

    /**
     * Samples a decoder's Y plane ([w]×[h] from [left], [top]) into [out]. [byteAt] reads the
     * plane's byte at an offset. With [sixteenBit] samples (P010: 10 bits in the top of a
     * little-endian 16-bit word) only the high byte is read. Limited-range luma (16–235, the default
     * when the format doesn't say full) is stretched to 0–255, so blank thresholds mean the same
     * for every source.
     */
    inline fun fromYPlane(
        w: Int, h: Int, left: Int, top: Int, rowStride: Int, pixelStride: Int,
        sixteenBit: Boolean, fullRange: Boolean, out: ByteArray, byteAt: (Int) -> Int,
    ) {
        val high = if (sixteenBit) 1 else 0
        sample(w, h, out) { x, y ->
            val v = byteAt((top + y) * rowStride + (left + x) * pixelStride + high) and 0xff
            if (fullRange) v else expandLimited(v)
        }
    }

    fun expandLimited(y: Int): Int = (((y - 16) * 255 + 109) / 219).coerceIn(0, 255)

    /** Brightness of an ARGB pixel over black (transparent counts as black). */
    fun luma(argb: Int): Int {
        val a = argb ushr 24
        val l = (((argb shr 16) and 0xff) * 77 + ((argb shr 8) and 0xff) * 150 + (argb and 0xff) * 29) shr 8
        return l * a / 255
    }

    fun fromArgb(canvas: IntArray, w: Int, h: Int, out: ByteArray) = sample(w, h, out) { x, y -> luma(canvas[y * w + x]) }

    fun mean(a: ByteArray): Float {
        var s = 0L
        for (b in a) s += b.toInt() and 0xff
        return s.toFloat() / a.size
    }

    fun diff(a: ByteArray, b: ByteArray): Float {
        var s = 0L
        for (i in a.indices) s += abs((a[i].toInt() and 0xff) - (b[i].toInt() and 0xff))
        return s.toFloat() / a.size
    }
}
