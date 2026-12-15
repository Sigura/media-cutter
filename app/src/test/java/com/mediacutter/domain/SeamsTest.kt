package com.mediacutter.domain

import com.mediacutter.data.anim.CanvasSource
import com.mediacutter.data.anim.FadedCanvases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeamsTest {
    private val rules = object : AnimFrameRules {
        override fun selfContained(frame: Int) = false
        override fun keepsCanvas(frame: Int) = true
    }

    @Test
    fun onlyJumpsNextToACopyAreSeams() {
        // [0..39][0..39 copy][40..99]: the jump into the copy; the copy goes on into 40 in the file.
        val dup = Cut.whole(0, 100).split(FramePos(0, 40)).duplicate(0)
        assertEquals(listOf(Seams.Seam(40, 40, 40)), Seams.find(dup))
        // Reordered without a copy, or cut in the original: no seam.
        assertEquals(emptyList<Seams.Seam>(), Seams.find(Cut.whole(0, 100).split(FramePos(0, 40)).move(1, 0)))
        assertEquals(emptyList<Seams.Seam>(), Seams.find(Cut.whole(0, 100).split(FramePos(0, 40)).split(FramePos(0, 60)).toggle(1)))
        // A copy moved away from its original: both of its jumps.
        val away = Cut.whole(0, 100).split(FramePos(0, 40)).split(FramePos(0, 60)).duplicate(0).move(1, 3)
        assertEquals(listOf(0 to 39, 40 to 59, 60 to 99, 0 to 39), away.segments.map { it.first to it.last })
        assertEquals(listOf(100), Seams.find(away).map { it.at })
    }

    @Test
    fun fadesMeetInTheMiddle() {
        val cut = Cut.whole(0, 10).split(FramePos(0, 4)).duplicate(0) // [0..3][0..3][4..9]
        val frames = AnimPlan.keptFrames(cut)
        val f = Seams.fades(cut, frames)
        // Two frames each side (half of the 4-frame blocks): weights −1/3, −2/3 | 2/3, 1/3.
        assertEquals(setOf(2, 3, 4, 5), f.keys)
        assertEquals(-2f / 3, f[3]!!.weight, 1e-6f)
        assertEquals(2f / 3, f[4]!!.weight, 1e-6f)
        assertEquals(FramePos(0, 3), f[4]!!.a)
        assertEquals(FramePos(0, 0), f[4]!!.b)
        // Faded frames are composed, and the canvas after them no longer matches the source's.
        val plan = AnimPlan.plan(frames, { rules }, f)
        assertEquals(listOf(2, 3, 4, 5, 6), plan.indices.filter { plan[it].composed })
    }

    @Test
    fun applyMovesTowardsTheOtherEnd() {
        val c = intArrayOf(0xFF646464.toInt())
        Seams.apply(c, intArrayOf(0xFF6E6E6E.toInt()), intArrayOf(0xFF646464.toInt()), 1f) // +10 / 2
        assertEquals(0xFF696969.toInt(), c[0])
        Seams.apply(c, intArrayOf(0xFF000000.toInt()), intArrayOf(0xFFFFFFFF.toInt()), 1f)
        assertEquals(0xFF000000.toInt(), c[0]) // clamped
        assertEquals(10f, Seams.meanDiff(intArrayOf(0xFF6E6E6E.toInt()), intArrayOf(0xFF646464.toInt())))
    }

    @Test
    fun fadedCanvasesSkipSeamsThatDifferTooMuch() {
        val grey = { v: Int -> intArrayOf(0xFF000000.toInt() or (v shl 16) or (v shl 8) or v) }
        val near = FadedCanvases(CanvasSource { _, f -> grey(100 + f) })
        val fade = Fade(FramePos(0, 9), FramePos(0, 0), 0.5f)
        assertEquals(grey(105 + 2)[0], near.canvas(AnimOut(0, 5, true, fade))[0]) // 105 + 0.5 × 9 / 2
        val far = FadedCanvases(CanvasSource { _, f -> grey(if (f == 9) 200 else 100) })
        assertEquals(grey(100)[0], far.canvas(AnimOut(0, 5, true, fade))[0])
        assertTrue(Seams.MAX_DIFF < 100f)
    }
}
