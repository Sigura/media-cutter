package com.mediacutter.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class DatasetClipsTest {
    private fun table(fps: Double, diff: FloatArray, mean: FloatArray = FloatArray(diff.size) { 120f }): FrameTable {
        val n = diff.size
        val step = (1_000_000 / fps).toLong()
        return FrameTable(LongArray(n) { it * step }, BooleanArray(n) { it == 0 }, n * step, diff, mean, n)
    }

    private fun windows(t: FrameTable, perFile: Int = 0): List<IntRange> {
        val groups = Scenes.detect(t, SceneParams(limitSec = 0.0, minSec = 0.0))
        return DatasetClips.windows(t.diff, groups, DatasetClips.windowUs(DatasetClips.FRAMES), perFile, t::timeUs)
    }

    @Test
    fun windowsPackFromEachStretchStart() {
        // 24 fps, a cut after frame 149: 150 frames (one window), then 250 (two).
        val d = FloatArray(400) { 2f }
        d[149] = 40f
        assertEquals(listOf(0..120, 150..270, 271..391), windows(table(24.0, d)))
    }

    @Test
    fun sameSecondsAtAnotherFrameRate() {
        // 30 fps: 5.04 s is 151 frames.
        assertEquals(listOf(0..150, 151..301), windows(table(30.0, FloatArray(320) { 2f })))
    }

    @Test
    fun staticAndBlankGiveNothing() {
        val d = FloatArray(500) { 2f }
        for (i in 0 until 130) d[i] = 0.1f // still for the first window
        val m = FloatArray(500) { 120f }
        for (i in 300 until 310) m[i] = 5f // black frames break the stretch
        // 0..120 static; 121..241 moves; 242..299 too short before the black; 310..430 moves.
        assertEquals(listOf(121..241, 310..430), windows(table(24.0, d, m)))
    }

    @Test
    fun spreadPicksEvenly() {
        val items = (0 until 10).toList()
        assertEquals(listOf(0, 5, 9), DatasetClips.spread(items, 3))
        assertEquals(listOf(4), DatasetClips.spread(items, 1))
        assertEquals(items, DatasetClips.spread(items, 0))
        assertEquals(listOf(0, 1), DatasetClips.spread(listOf(0, 1), 3))
    }

    @Test
    fun cutKeepsOnlyTheWindows() {
        val c = DatasetClips.cut(listOf(400, 50), listOf(listOf(0..120, 150..270), emptyList()))
        assertEquals(
            listOf(Triple(0, 0..120, false), Triple(0, 121..149, true), Triple(0, 150..270, false), Triple(0, 271..399, true), Triple(1, 0..49, true)),
            c.segments.map { Triple(it.source, it.first..it.last, it.removed) },
        )
        assertEquals(BoundaryKind.USER, c[2].boundary)
        assertEquals(BoundaryKind.START, c[4].boundary)
    }
}
