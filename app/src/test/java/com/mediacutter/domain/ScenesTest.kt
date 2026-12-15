package com.mediacutter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenesTest {
    /** A table of [n] frames at [fps] with the given arrays; everything analysed. */
    private fun table(fps: Double, diff: FloatArray, mean: FloatArray): FrameTable {
        val n = diff.size
        val step = (1_000_000 / fps).toLong()
        return FrameTable(LongArray(n) { it * step }, BooleanArray(n) { it == 0 }, n * step, diff, mean, n)
    }

    private fun flat(n: Int, d: Float = 2f, m: Float = 120f) = FloatArray(n) { d } to FloatArray(n) { m }
    private val noLimit = SceneParams(limitSec = 0.0)

    @Test
    fun shortGroupsJoinAcrossTheWeakerBoundary() {
        // 24 fps: cuts after 47, 53 and 59 leave 6-frame (0.25 s) groups 48..53 and 54..59.
        val (d, m) = flat(120)
        d[47] = 60f
        d[53] = 30f
        d[59] = 40f
        assertEquals(4, Scenes.detect(table(24.0, d, m), noLimit).size)
        val g = Scenes.detect(table(24.0, d, m), noLimit.copy(minSec = 0.4))
        // 48..53 joins 54..59 (30 < 60); the 12-frame result, 0.5 s, is long enough.
        assertEquals(listOf(0 to 47, 48 to 59, 60 to 119), g.map { it.first to it.last })
        assertEquals(BoundaryKind.HARD, g[1].kind)
        // Longer than every group: one group.
        assertEquals(1, Scenes.detect(table(24.0, d, m), noLimit.copy(minSec = 10.0)).size)
    }

    @Test
    fun nearestSliderPosition() {
        assertEquals(0, SceneParams.nearest(SceneParams.LONGEST, 0.0))
        assertEquals(SceneParams.LONGEST.indexOf(5.0), SceneParams.nearest(SceneParams.LONGEST, 5.4))
        assertEquals(SceneParams.SHORTEST.indexOf(0.75), SceneParams.nearest(SceneParams.SHORTEST, 0.8))
        assertEquals(SceneParams.LONGEST.size - 1, SceneParams.nearest(SceneParams.LONGEST, 500.0))
    }

    @Test
    fun autoFromMedianShot() {
        // 10 min, shots around 4 s: Longest 8 s, Shortest 1 s.
        assertEquals(8.0 to 1.0, Scenes.auto(listOf(3.0, 4.0, 5.0, 4.0, 2.0), 600.0))
        // Short shots: Longest at its 2 s floor, Shortest off under 0.3 s.
        assertEquals(2.0 to 0.0, Scenes.auto(listOf(0.5, 0.8, 1.0), 30.0))
        // Long shots: Longest capped at 30 s, Shortest at 2 s.
        assertEquals(30.0 to 2.0, Scenes.auto(listOf(40.0, 60.0), 300.0))
    }

    @Test
    fun autoWithoutCuts() {
        // One group: about 12 tiles, no shortest.
        assertEquals(5.0 to 0.0, Scenes.auto(listOf(60.0), 60.0))
        assertEquals(2.0 to 0.0, Scenes.auto(emptyList(), 6.0))
        // A 2-hour single shot: 30 s would be 240 tiles, so total / 200 = 36 s, snapped to 45.
        assertEquals(45.0, Scenes.auto(listOf(7200.0), 7200.0).first, 0.0)
    }

    @Test
    fun hardCut() {
        val (d, m) = flat(100)
        d[49] = 40f // between frames 49 and 50
        val g = Scenes.detect(table(24.0, d, m), noLimit)
        assertEquals(listOf(0 to 49, 50 to 99), g.map { it.first to it.last })
        assertEquals(BoundaryKind.START, g[0].kind)
        assertEquals(BoundaryKind.HARD, g[1].kind)
    }

    @Test
    fun fastContinuousMotionIsNoCut() {
        // Every difference is high (a pan): no single one stands out against its neighbours.
        val (d, m) = flat(200, 30f)
        for (i in d.indices) d[i] = 25f + (i % 7) * 3
        val g = Scenes.detect(table(24.0, d, m), noLimit)
        assertEquals(1, g.size)
        assertEquals(GroupLabel.NONE, g[0].label)
    }

    @Test
    fun smallSpikeBelowMinimumIsNoCut() {
        val (d, m) = flat(100, 0.5f)
        d[49] = 11f // > 4 × median but not > 12
        assertEquals(1, Scenes.detect(table(24.0, d, m), noLimit).size)
    }

    @Test
    fun flashIsItsOwnBlankGroup() {
        val (d, m) = flat(60)
        for (i in 30..32) m[i] = 250f
        val g = Scenes.detect(table(24.0, d, m), noLimit)
        assertEquals(listOf(0 to 29, 30 to 32, 33 to 59), g.map { it.first to it.last })
        assertEquals(GroupLabel.BLANK, g[1].label)
        assertEquals(BoundaryKind.HARD, g[1].kind)
        assertEquals(BoundaryKind.HARD, g[2].kind)
    }

    @Test
    fun fadeToBlackHasNoCutsInsideTheBlankRun() {
        val (d, m) = flat(80)
        for (i in 40..60) {
            m[i] = 5f
            d[i] = if (i % 2 == 0) 50f else 0f // noise in the dark frames
        }
        val g = Scenes.detect(table(24.0, d, m), noLimit)
        assertEquals(listOf(0 to 39, 40 to 60, 61 to 79), g.map { it.first to it.last })
        assertEquals(GroupLabel.BLANK, g[1].label)
    }

    @Test
    fun staticStretchIsLabelledAndKept() {
        val (d, m) = flat(100)
        for (i in 50..99) d[i] = 0.1f
        d[49] = 40f
        val g = Scenes.detect(table(24.0, d, m), noLimit)
        assertEquals(2, g.size)
        assertEquals(GroupLabel.NONE, g[0].label)
        assertEquals(GroupLabel.STATIC, g[1].label)
    }

    @Test
    fun longGroupIsDividedIntoEqualSoftParts() {
        // 12 s at 25 fps, limit 5 s: ceil(12 / 5) = 3 parts of 4 s.
        val (d, m) = flat(300)
        val g = Scenes.detect(table(25.0, d, m), SceneParams(limitSec = 5.0))
        assertEquals(listOf(0 to 99, 100 to 199, 200 to 299), g.map { it.first to it.last })
        assertEquals(listOf(BoundaryKind.START, BoundaryKind.SOFT, BoundaryKind.SOFT), g.map { it.kind })
    }

    @Test
    fun staticAndBlankGroupsAreNotDivided() {
        // 2 s of action, a 60 s still, 20 s of black, 2 s of action at 25 fps; limit 5 s.
        val n = 50 + 1500 + 500 + 50
        val d = FloatArray(n) { 2f }
        val m = FloatArray(n) { 120f }
        for (i in 50 until 1550) d[i] = 0.1f
        d[49] = 40f
        for (i in 1550 until 2050) m[i] = 5f
        val g = Scenes.detect(table(25.0, d, m), SceneParams(limitSec = 5.0))
        assertEquals(listOf(0 to 49, 50 to 1549, 1550 to 2049, 2050 to 2099), g.map { it.first to it.last })
        assertEquals(listOf(GroupLabel.NONE, GroupLabel.STATIC, GroupLabel.BLANK, GroupLabel.NONE), g.map { it.label })
    }

    @Test
    fun divisionFollowsFrameTimesNotCounts() {
        // Variable frame rate: the first 100 frames last 4 s, the next 100 last 2 s; 6 s, limit 3 s.
        val times = LongArray(200) { if (it < 100) it * 40_000L else 4_000_000L + (it - 100) * 20_000L }
        val n = times.size
        val t = FrameTable(times, BooleanArray(n), 6_000_000L, FloatArray(n) { 2f }, FloatArray(n) { 120f }, n)
        val g = Scenes.detect(t, SceneParams(limitSec = 3.0))
        assertEquals(listOf(0 to 74, 75 to 199), g.map { it.first to it.last })
    }

    @Test
    fun windowScalesWithFrameRate() {
        // A spike at 100 with busy stretches 13–30 frames away on both sides: outside the 12-frame
        // window at 24 fps (a cut), inside the 24-frame window at 48 fps (the median rises: no cut).
        val d = FloatArray(220) { 1f }
        val m = FloatArray(220) { 120f }
        d[100] = 20f
        for (i in 70..87) d[i] = 30f
        for (i in 113..130) d[i] = 30f
        assertEquals(12, Scenes.halfWindow(24.0))
        assertEquals(24, Scenes.halfWindow(48.0))
        val at24 = Scenes.detect(table(24.0, d, m), noLimit)
        val at48 = Scenes.detect(table(48.0, d, m), noLimit)
        assertTrue(at24.any { it.first == 101 })
        assertTrue(at48.none { it.first == 101 })
    }

    @Test
    fun sensitivityRegroupsTheSameArrays() {
        val (d, m) = flat(100, 1f)
        d[49] = 9f // under 12: no cut at 0.5; at 0.9 the threshold is 12 × 2^-0.8 ≈ 6.9
        val t = table(24.0, d, m)
        assertEquals(1, Scenes.detect(t, noLimit).size)
        assertEquals(2, Scenes.detect(t, noLimit.copy(sensitivity = 0.9f)).size)
    }

    @Test
    fun progressiveAnalysisGroupsTheKnownPrefix() {
        val (d, m) = flat(100)
        d[30] = 40f
        d[70] = 40f
        val t = table(24.0, d, m)
        val part = FrameTable(t.timesUs, t.keyframes, t.endUs, t.diff, t.mean, 50)
        assertEquals(listOf(0 to 30, 31 to 49), Scenes.detect(part, noLimit).map { it.first to it.last })
    }

    @Test
    fun medianOfEvenAndOdd() {
        assertEquals(2f, Scenes.median(floatArrayOf(3f, 1f, 2f), 3))
        assertEquals(2.5f, Scenes.median(floatArrayOf(4f, 1f, 2f, 3f), 4))
        assertEquals(0f, Scenes.median(FloatArray(0), 0))
    }
}
