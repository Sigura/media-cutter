package com.mediacutter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoopFitTest {
    // Every frame a different flat grey, except that frames 23..27 repeat frames 3..7.
    private fun v(i: Int) = (i * 73 + 41) % 256
    private val frames = (0 until 40).map { i -> ByteArray(16) { (if (i in 23..27) v(i - 20) else v(i)).toByte() } }
    private val grey = { i: Int -> frames.getOrNull(i) }

    @Test
    fun findsTheRepeatedStretch() {
        // From block 3..20: the jump 24 -> 5 shows 5 where 25 (the same picture) would come.
        val fit = LoopFit.best(3, 20, (0..9).toList(), (14..26).toList(), 9, grey)!!
        assertEquals(5, fit.first)
        assertEquals(24, fit.last)
        assertEquals(0f, fit.cost, 0f)
        assertEquals(LoopFit.cost(3, 20, grey), fit.was, 0f)
    }

    @Test
    fun keepsTheMinimumLength() {
        assertNull(LoopFit.best(3, 20, listOf(5), listOf(24), 21, grey))
    }

    @Test
    fun costSkipsFramesOutsideTheSource() {
        assertEquals(Grey.diff(frames[0], frames[39]), LoopFit.cost(0, 38, grey), 0f)
    }
}
