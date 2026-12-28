package com.mediacutter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelineTest {
    private fun cut() = Cut.whole(0, 100).split(FramePos(0, 40)).split(FramePos(0, 60)).toggle(1)

    @Test
    fun layoutWithAndWithoutRemoved() {
        val full = TimelineLayout(cut(), 2f, hideRemoved = false, stubPx = 6f)
        assertEquals(200f, full.width)
        assertEquals(80f, full.start(1))
        assertEquals(FramePos(0, 50), full.positionAt(101f))
        assertEquals(101f, full.centreOf(FramePos(0, 50)))

        val hidden = TimelineLayout(cut(), 2f, hideRemoved = true, stubPx = 6f)
        assertEquals(80f + 6f + 80f, hidden.width)
        assertEquals(86f, hidden.start(2))
        assertEquals(FramePos(0, 60), hidden.positionAt(86f))
        assertEquals(FramePos(0, 99), hidden.positionAt(10_000f))
        assertEquals(FramePos(0, 0), hidden.positionAt(-5f))
    }

    @Test
    fun boundaryNearAPoint() {
        // Boundaries at x 80 (before 1) and 120 (before 2).
        val l = TimelineLayout(cut(), 2f, hideRemoved = false, stubPx = 6f)
        assertEquals(1, l.boundaryNear(90f, 30f))
        assertEquals(2, l.boundaryNear(105f, 30f))
        assertEquals(-1, l.boundaryNear(40f, 30f))
        // Block 1 moved after block 2: no boundary there continues the source, so none can move.
        val moved = TimelineLayout(cut().move(1, 2), 2f, hideRemoved = false, stubPx = 6f)
        assertEquals(-1, moved.boundaryNear(80f, 30f))
    }

    @Test
    fun snapPicksTheNearestWithinTolerance() {
        assertEquals(12, Snap.snap(10, listOf(3, 12, 20), 3))
        assertNull(Snap.snap(10, listOf(3, 20), 3))
    }

    @Test
    fun rulerSteps() {
        assertEquals(1, Ruler.step(80f, 25.0, 60f))
        assertEquals(12, Ruler.step(1f, 25.0, 11f)) // 0.5 s
        assertEquals(1500, Ruler.step(0.01f, 25.0, 10f)) // 60 s
        assertEquals("1:02:03", Ruler.format(3_723_000_000))
        assertEquals("2:03.250", Ruler.format(123_250_000, millis = true))
    }

    private fun table(n: Int, keyEvery: Int, reordered: Boolean = false) =
        FrameTable(LongArray(n) { it * 40_000L }, BooleanArray(n) { it % keyEvery == 0 }, n * 40_000L, reordered = reordered)

    @Test
    fun exactClipsJoinNeighbours() {
        val c = Cut.whole(0, 100).split(FramePos(0, 30)).split(FramePos(0, 50)).split(FramePos(0, 70)).toggle(2)
        val clips = ExportPlan.clips(c, { table(100, 25) }, keyframeMode = false)
        assertEquals(listOf(0 to 49, 70 to 99), clips.map { it.first to it.last })
        assertEquals(2_000_000L, clips[0].endUs)
        assertEquals(3_200_000L, ExportPlan.durationUs(clips))
    }

    @Test
    fun keyframeClipsOnlyShrink() {
        // Keyframes at 0, 25, 50, 75. Kept 0..39 and 60..99, removed 40..59.
        val c = Cut.whole(0, 100).removeRange(0, 40, 59)
        // Without B-frames the ends stay; 60..99 starts at keyframe 75.
        assertEquals(listOf(0 to 39, 75 to 99), ExportPlan.clips(c, { table(100, 25) }, keyframeMode = true).map { it.first to it.last })
        // With B-frames 0..39 ends before keyframe 25; 75..99 runs to the end of the source.
        assertEquals(listOf(0 to 24, 75 to 99), ExportPlan.clips(c, { table(100, 25, reordered = true) }, keyframeMode = true).map { it.first to it.last })
        // Kept 0..9 has no keyframe after its start to end before: dropped with B-frames.
        val c2 = Cut.whole(0, 100).removeRange(0, 10, 60)
        assertEquals(listOf(0 to 9, 75 to 99), ExportPlan.clips(c2, { table(100, 25) }, keyframeMode = true).map { it.first to it.last })
        assertEquals(listOf(75 to 99), ExportPlan.clips(c2, { table(100, 25, reordered = true) }, keyframeMode = true).map { it.first to it.last })
        // Neighbouring kept blocks are one run: 0..29 + 30..49 isn't cut at 30.
        val c3 = Cut.whole(0, 100).split(FramePos(0, 30)).split(FramePos(0, 50)).split(FramePos(0, 70)).toggle(2)
        assertEquals(listOf(0 to 49, 75 to 99), ExportPlan.clips(c3, { table(100, 25) }, keyframeMode = true).map { it.first to it.last })
    }

    @Test
    fun frameTableFromSamples() {
        // Decode order with B-frames: times out of order.
        val t = FrameTable.fromSamples(longArrayOf(1000, 81_000, 41_000, 161_000, 121_000), booleanArrayOf(true, false, false, true, false))
        assertEquals(listOf(0L, 40_000L, 80_000L, 120_000L, 160_000L), t.timesUs.toList())
        assertEquals(listOf(true, false, false, false, true), t.keyframes.toList())
        assertEquals(200_000L, t.endUs)
        assertEquals(2, t.frameAt(95_000))
        assertEquals(4, t.nearestKeyframe(3))
        assertEquals(0, t.keyframeAtOrBefore(3))
        assertEquals(25.0, t.fps, 0.001)
        assertEquals(true, t.reordered)
        assertEquals(false, FrameTable.fromSamples(longArrayOf(0, 40_000, 80_000), booleanArrayOf(true, false, false)).reordered)
    }

    @Test
    fun saveNames() {
        val taken = setOf("clip.cut.mp4", "clip.cut-2.mp4.part")
        assertEquals("clip.cut-3.mp4", SaveNames.cutName("clip.mkv", "mp4", taken::contains))
        assertEquals("clip.cut.mp4", SaveNames.cutName("clip.cut-2.mp4", "mp4") { false })
        assertEquals("anim.cut-03.gif", SaveNames.partName("anim.gif", "gif", 3, 2) { false })
        assertEquals("anim.cut-03-2.gif", SaveNames.partName("anim.gif", "gif", 3, 2) { it == "anim.cut-03.gif" })
        assertEquals("anim", SaveNames.baseOf("anim.cut-03-2.gif"))
        assertEquals("clip.mp4", SaveNames.restoreName("clip.mp4") { false })
        assertEquals("clip.original-2.mp4", SaveNames.restoreName("clip.mp4", setOf("clip.mp4", "clip.original.mp4")::contains))
        assertEquals("clip.original", SaveNames.restoreName("clip") { it == "clip" })
    }

    @Test
    fun videoBitrateFollowsTheSource() {
        // The track says 8 Mbit/s.
        assertEquals(8_000_000, ExportPlan.videoBitrate(8_000_000, 0, 0, 0, Quality.SAME))
        assertEquals(12_000_000, ExportPlan.videoBitrate(8_000_000, 0, 0, 0, Quality.HIGHER))
        assertEquals(4_000_000, ExportPlan.videoBitrate(8_000_000, 0, 0, 0, Quality.SMALLER))
        // 100 MB over 100 s is 8 Mbit/s in all; 128 kbit/s of it is sound.
        assertEquals(7_872_000, ExportPlan.videoBitrate(0, 100_000_000, 100_000_000, 128_000, Quality.SAME))
        assertEquals(null, ExportPlan.videoBitrate(0, 0, 100_000_000, 0, Quality.SAME))
        assertEquals(null, ExportPlan.videoBitrate(0, 1000, 0, 0, Quality.SAME))
        assertEquals(ExportPlan.MIN_VIDEO_BPS, ExportPlan.videoBitrate(100_000, 0, 0, 0, Quality.SMALLER))
    }

    @Test
    fun frameTableCacheRoundTripAndAnalysis() {
        val t = FrameTable.fromDelays(intArrayOf(100, 50, 70)).withAnalysis(0, floatArrayOf(3f, 4f), floatArrayOf(10f, 20f, 30f), 3)
        val bytes = java.io.ByteArrayOutputStream()
        t.write(java.io.DataOutputStream(bytes))
        val r = FrameTable.read(java.io.DataInputStream(bytes.toByteArray().inputStream()))
        assertEquals(t.timesUs.toList(), r.timesUs.toList())
        assertEquals(220_000L, r.endUs)
        assertEquals(listOf(3f, 4f), r.diff.toList().take(2))
        assertEquals(30f, r.mean[2])
        assertEquals(3, r.analysed)
        assertEquals(true, r.complete)
        val v = FrameTable.fromSamples(longArrayOf(0, 80_000, 40_000), booleanArrayOf(true, false, false))
        val vb = java.io.ByteArrayOutputStream()
        v.write(java.io.DataOutputStream(vb))
        assertEquals(true, FrameTable.read(java.io.DataInputStream(vb.toByteArray().inputStream())).reordered)
    }

    @Test
    fun greyMeanAndDiff() {
        val w = 128
        val h = 96
        val white = IntArray(w * h) { 0xffffffff.toInt() }
        val a = ByteArray(Grey.SIZE * Grey.SIZE)
        Grey.fromArgb(white, w, h, a)
        assertEquals(255f, Grey.mean(a))
        val b = ByteArray(a.size)
        Grey.fromArgb(IntArray(w * h), w, h, b) // transparent = black
        assertEquals(0f, Grey.mean(b))
        assertEquals(255f, Grey.diff(a, b))
    }
}
