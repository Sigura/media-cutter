package com.mediacutter.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class GreyTest {
    private fun plane(w: Int, h: Int, rowStride: Int, pixelStride: Int, value: (Int, Int) -> ByteArray): ByteArray {
        val b = ByteArray(rowStride * h)
        for (y in 0 until h) for (x in 0 until w) value(x, y).copyInto(b, y * rowStride + x * pixelStride)
        return b
    }

    private fun sampled(b: ByteArray, w: Int, h: Int, rowStride: Int, pixelStride: Int, sixteenBit: Boolean, fullRange: Boolean): ByteArray {
        val out = ByteArray(Grey.SIZE * Grey.SIZE)
        Grey.fromYPlane(w, h, 0, 0, rowStride, pixelStride, sixteenBit, fullRange, out) { b[it].toInt() }
        return out
    }

    @Test
    fun limitedRangeStretchesToFull() {
        assertEquals(0, Grey.expandLimited(16))
        assertEquals(0, Grey.expandLimited(0))
        assertEquals(255, Grey.expandLimited(235))
        assertEquals(255, Grey.expandLimited(255))
        assertEquals(128, Grey.expandLimited(126))
    }

    @Test
    fun limitedBlackAndWhiteReachTheBlankThresholds() {
        val w = 128
        val h = 72
        for ((y, want) in listOf(16 to 0f, 235 to 255f)) {
            val b = plane(w, h, w + 32, 1) { _, _ -> byteArrayOf(y.toByte()) }
            assertEquals(want, Grey.mean(sampled(b, w, h, w + 32, 1, sixteenBit = false, fullRange = false)), 0f)
            assertEquals(y.toFloat(), Grey.mean(sampled(b, w, h, w + 32, 1, sixteenBit = false, fullRange = true)), 0f)
        }
    }

    @Test
    fun tenBitReadsTheHighByte() {
        val w = 64
        val h = 64
        // P010: a 10-bit value v stored as v << 6 in a little-endian 16-bit word.
        val v10 = 940 // limited-range white in 10 bits; its top 8 bits are 235
        val word = v10 shl 6
        val b = plane(w, h, w * 2, 2) { _, _ -> byteArrayOf(word.toByte(), (word shr 8).toByte()) }
        assertEquals(255f, Grey.mean(sampled(b, w, h, w * 2, 2, sixteenBit = true, fullRange = false)), 0f)
        // Reading the low byte, as before, gives a different picture.
        assertEquals((word and 0xff).toFloat(), Grey.mean(sampled(b, w, h, w * 2, 2, sixteenBit = false, fullRange = true)), 0f)
    }

    @Test
    fun cropOffsetIsApplied() {
        val w = 64
        val h = 64
        val stride = 200
        val b = ByteArray(stride * (h + 10)) { 16 }
        for (y in 0 until h) for (x in 0 until w) b[(y + 10) * stride + x + 8] = 235.toByte()
        val out = ByteArray(Grey.SIZE * Grey.SIZE)
        Grey.fromYPlane(w, h, 8, 10, stride, 1, sixteenBit = false, fullRange = false, out = out) { b[it].toInt() }
        assertEquals(255f, Grey.mean(out), 0f)
    }
}
