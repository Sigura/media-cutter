package com.mediacutter.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CutTest {
    private fun p(f: Int) = FramePos(0, f)
    private fun ranges(c: Cut) = c.segments.map { Triple(it.first, it.last, it.removed) }

    @Test
    fun splitAndToggle() {
        val c = Cut.whole(0, 100).split(p(40))
        assertEquals(listOf(Triple(0, 39, false), Triple(40, 99, false)), ranges(c))
        assertEquals(BoundaryKind.USER, c[1].boundary)
        assertSame(c, c.split(p(40)))
        val r = c.toggle(1)
        assertTrue(r[1].removed)
        assertEquals(40, r.keptFrames)
        assertFalse(r.toggle(1)[1].removed)
    }

    @Test
    fun removeRangeSplitsBothEnds() {
        val c = Cut.whole(0, 100).removeRange(0, 60, 20)
        assertEquals(listOf(Triple(0, 19, false), Triple(20, 60, true), Triple(61, 99, false)), ranges(c))
        assertSame(c, c.removeRange(0, 20, 60))
    }

    @Test
    fun removeBeforeAndAfterKeepTheFrame() {
        val c = Cut.whole(0, 100)
        assertEquals(listOf(Triple(0, 29, true), Triple(30, 99, false)), ranges(c.removeBefore(p(30))))
        assertEquals(listOf(Triple(0, 30, false), Triple(31, 99, true)), ranges(c.removeAfter(p(30))))
        assertSame(c, c.removeBefore(p(0)))
        assertSame(c, c.removeAfter(p(99)))
    }

    @Test
    fun moveBoundaryClampsAndMarksUser() {
        val c = Cut.whole(0, 100).split(p(50)).toggle(1)
        val m = c.moveBoundary(1, 70)
        assertEquals(listOf(Triple(0, 69, false), Triple(70, 99, true)), ranges(m))
        assertEquals(listOf(Triple(0, 98, false), Triple(99, 99, true)), ranges(c.moveBoundary(1, 500)))
        assertEquals(listOf(Triple(0, 0, false), Triple(1, 99, true)), ranges(c.moveBoundary(1, -5)))
        assertSame(c, c.moveBoundary(0, 10))
    }

    @Test
    fun moveBoundaryPassesOverBlocksOfTheSameRun() {
        // A removed first scene dragged past the next one used to leave that one as a single kept frame.
        val c = Cut.whole(0, 300).split(p(100)).split(p(200)).toggle(0)
        assertEquals(1..299, c.boundaryRange(1))
        assertEquals(listOf(Triple(0, 249, true), Triple(250, 299, false)), ranges(c.moveBoundary(1, 250)))
        assertEquals(BoundaryKind.USER, c.moveBoundary(1, 250)[1].boundary)
        assertEquals(listOf(Triple(0, 49, true), Triple(50, 299, false)), ranges(c.moveBoundary(2, 50)))
        val moved = Cut.whole(0, 300).split(p(100)).split(p(200)).move(2, 0)
        assertEquals(1..199, moved.boundaryRange(2))
    }

    @Test
    fun mergeKeepsTheFirstState() {
        val c = Cut.whole(0, 100).split(p(50)).toggle(1)
        assertEquals(listOf(Triple(0, 99, false)), ranges(c.mergeWithNext(0)))
        assertSame(c, c.mergeWithNext(1))
    }

    @Test
    fun reorderedSegmentsDontMergeOrMove() {
        val c = Cut.whole(0, 100).split(p(50)).move(1, 0)
        assertEquals(listOf(50 to 99, 0 to 49), c.segments.map { it.first to it.last })
        assertFalse(c.movable(1))
        assertSame(c, c.mergeWithNext(0))
    }

    @Test
    fun appendAnotherSource() {
        val c = Cut.whole(0, 10).append(1, 5)
        assertEquals(15, c.keptFrames)
        assertEquals(1, c.indexOf(FramePos(1, 3)))
        assertEquals(-1, c.indexOf(FramePos(2, 0)))
    }

    private val groups = listOf(
        SceneGroup(0, 29, GroupLabel.NONE, BoundaryKind.START),
        SceneGroup(30, 59, GroupLabel.STATIC, BoundaryKind.HARD),
        SceneGroup(60, 99, GroupLabel.NONE, BoundaryKind.SOFT),
    )

    @Test
    fun regroupSplitsAtGroupsAndLabels() {
        val c = Cut.whole(0, 100).regroup(0, groups, 100)
        assertEquals(listOf(0 to 29, 30 to 59, 60 to 99), c.segments.map { it.first to it.last })
        assertEquals(listOf(BoundaryKind.START, BoundaryKind.HARD, BoundaryKind.SOFT), c.segments.map { it.boundary })
        assertEquals(GroupLabel.STATIC, c[1].label)
        assertEquals(listOf(Triple(0, 29, false), Triple(30, 59, true), Triple(60, 99, false)), ranges(c.removeAll(GroupLabel.STATIC)))
    }

    @Test
    fun regroupNeverMovesUserBoundariesOrRemovedEdges() {
        // The user split at 45 and removed the block 30..44; a new grouping has a cut at 50 only.
        val c = Cut.whole(0, 100).regroup(0, groups, 100).split(p(45)).toggle(1)
        val newGroups = listOf(
            SceneGroup(0, 49, GroupLabel.NONE, BoundaryKind.START),
            SceneGroup(50, 99, GroupLabel.NONE, BoundaryKind.HARD),
        )
        val r = c.regroup(0, newGroups, 100)
        assertEquals(listOf(Triple(0, 29, false), Triple(30, 44, true), Triple(45, 49, false), Triple(50, 99, false)), ranges(r))
        assertEquals(BoundaryKind.USER, r[2].boundary)
        // Regrouping with the same groups changes nothing.
        assertSame(r, r.regroup(0, newGroups, 100))
    }

    @Test
    fun regroupBeforeAnalysisEndsLeavesTheRestUnlabelled() {
        val c = Cut.whole(0, 100).regroup(0, listOf(SceneGroup(0, 9, GroupLabel.STATIC, BoundaryKind.START), SceneGroup(10, 39, GroupLabel.STATIC, BoundaryKind.HARD)), 40)
        assertEquals(listOf(0 to 9, 10 to 99), c.segments.map { it.first to it.last })
        // The middle of 10..99 is past the analysed frames.
        assertEquals(GroupLabel.NONE, c[1].label)
    }

    @Test
    fun codecRoundTrip() {
        val c = Cut.whole(0, 100).regroup(0, groups, 100).split(p(45)).toggle(1).append(1, 20).move(4, 0)
        assertEquals(c, CutCodec.decode(CutCodec.encode(c)))
        assertNull(CutCodec.decode("cut 2\n0 0 1 0 START NONE"))
        assertNull(CutCodec.decode("cut 1\n0 x 1 0 START NONE"))
        assertNull(CutCodec.decode("cut 1\n0 0 1 0 WHAT NONE"))
        assertTrue(CutCodec.fits(c) { if (it == 0) 100 else 20 })
        assertFalse(CutCodec.fits(c) { if (it == 0) 90 else 20 })
    }

    @Test
    fun historyUndoRedoAndGroupedDrag() {
        val h = EditHistory<Cut>()
        val a = Cut.whole(0, 100)
        val b = a.split(p(50))
        h.record(a, 0)
        val c1 = b.moveBoundary(1, 55)
        h.record(b, 100, group = "edge")
        val c2 = c1.moveBoundary(1, 60)
        h.record(c1, 200, group = "edge")
        assertEquals(b, h.undo(c2))
        assertEquals(a, h.undo(b))
        assertNull(h.undo(a))
        assertEquals(b, h.redo(a))
        assertEquals(c2, h.redo(b))
        assertFalse(h.canRedo)
    }

    @Test
    fun historyMapAllAppliesARegroup() {
        val h = EditHistory<Cut>()
        val a = Cut.whole(0, 100)
        h.record(a, 0)
        h.mapAll { it.regroup(0, groups, 100) }
        assertEquals(3, h.undo(a.toggle(0))!!.size)
    }

    @Test
    fun playbackOrderSkipsRemovedInResultMode() {
        val c = Cut.whole(0, 100).split(p(20)).split(p(40)).split(p(60)).toggle(1).toggle(2)
        assertEquals(1, c.nextPlayed(0, skipRemoved = false))
        assertEquals(3, c.nextPlayed(0, skipRemoved = true))
        assertEquals(-1, c.nextPlayed(3, skipRemoved = true))
        assertEquals(3, c.keptFrom(1))
        assertEquals(0, c.keptFrom(0))
        assertEquals(-1, c.toggle(3).keptFrom(1))
    }

    @Test
    fun duplicateAndTellTheCopiesApart() {
        val c = Cut.whole(0, 100).split(FramePos(0, 40)).duplicate(0)
        assertEquals(listOf(0 to 39, 0 to 39, 40 to 99), c.segments.map { it.first to it.last })
        assertEquals(BoundaryKind.USER, c[1].boundary)
        assertEquals(listOf("0:0:1", "0:0:2", "0:40:1"), c.keys())
        val p = FramePos(0, 10)
        assertEquals(0, c.indexOf(p))
        assertEquals(1, c.indexOf(p, 1))
        assertEquals(1, c.indexOf(p, 2)) // the nearest copy
        assertEquals(-1, c.indexOf(FramePos(0, 100), 1))
        val three = Cut.whole(0, 100).split(FramePos(0, 40)).duplicate(1, 3)
        assertEquals(listOf(0 to 39, 40 to 99, 40 to 99, 40 to 99, 40 to 99), three.segments.map { it.first to it.last })
        assertEquals(listOf("0:0:1", "0:40:1", "0:40:2", "0:40:3", "0:40:4"), three.keys())
        assertSame(c, c.duplicate(0, 0))
        // Splitting the second copy leaves the first whole.
        val s = c.split(p, 1)
        assertEquals(listOf(0 to 39, 0 to 9, 10 to 39, 40 to 99), s.segments.map { it.first to it.last })
        // Remove before / after act on the copy given.
        assertEquals(listOf(true, true, false, false), c.removeBefore(p, 1).segments.map { it.removed })
        assertEquals(listOf(false, false, true, true), c.removeAfter(p, 1).segments.map { it.removed })
        // The copy saves as its own clip; the block after it goes on from it in the file and joins it.
        assertEquals(2, ExportPlan.clips(c, { FrameTable(LongArray(100) { it * 40_000L }, BooleanArray(100) { true }, 4_000_000) }, false).size)
    }

    @Test
    fun splitEqualParts() {
        val c = Cut.whole(0, 100).toggle(0).splitEqual(0, 3)
        assertEquals(listOf(Triple(0, 32, true), Triple(33, 65, true), Triple(66, 99, true)), ranges(c))
        assertEquals(listOf(BoundaryKind.START, BoundaryKind.USER, BoundaryKind.USER), c.segments.map { it.boundary })
        assertSame(c, c.splitEqual(0, 1))
        assertEquals(listOf(Triple(0, 32, true), Triple(33, 48, true), Triple(49, 65, true), Triple(66, 99, true)), ranges(c.splitEqual(1, 2)))
    }

    @Test
    fun splitEqualSnapsAndDropsDuplicates() {
        val c = Cut.whole(0, 100)
        // Keyframes every 40 frames: 25 snaps to the start and is dropped, 50 and 75 both snap to 40.
        val k = c.splitEqual(0, 4) { it / 40 * 40 }
        assertEquals(listOf(Triple(0, 39, false), Triple(40, 99, false)), ranges(k))
        assertSame(c, c.splitEqual(0, 4) { 0 })
        assertEquals(3, Cut.whole(0, 3).splitEqual(0, 10).size)
    }

    @Test
    fun mergeUnitesRunsOfPickedNeighbours() {
        val c = Cut.whole(0, 100).split(p(30)).split(p(60)).split(p(80))
        assertEquals(listOf(Triple(0, 59, false), Triple(60, 79, false), Triple(80, 99, false)), ranges(c.merge(setOf(0, 1))))
        assertEquals(listOf(Triple(0, 29, false), Triple(30, 99, false)), ranges(c.merge(setOf(1, 2, 3))))
        assertEquals(listOf(Triple(0, 99, false)), ranges(c.merge(setOf(0, 1, 2, 3))))
        assertSame(c, c.merge(setOf(0, 2)))
        // A moved block doesn't go on in the source, so it stays apart.
        val m = c.move(3, 1)
        assertSame(m, m.merge(setOf(0, 1)))
        assertEquals(listOf(Triple(0, 29, false), Triple(80, 99, false), Triple(30, 79, false)), ranges(m.merge(setOf(2, 3))))
    }

    @Test
    fun refitMovesCopiesAndNeighbours() {
        // [0..29][30..59][30..59 copy][60..99]: the block goes on from the first, its copy into the last.
        val c = Cut.whole(0, 100).split(p(30)).split(p(60)).duplicate(1)
        assertEquals(1 to 98, c.refitBounds(1))
        val r = c.refit(1, 33, 55)
        assertEquals(listOf(Triple(0, 32, false), Triple(33, 55, false), Triple(33, 55, false), Triple(56, 99, false)), ranges(r))
        assertEquals(listOf(BoundaryKind.START, BoundaryKind.USER, BoundaryKind.USER, BoundaryKind.USER), r.segments.map { it.boundary })
        assertSame(c, c.refit(1, 0, 55))
        assertSame(c, c.refit(1, 30, 59))
        // Without neighbours going on, the block just takes other frames of its source.
        assertEquals(listOf(Triple(10, 90, false)), ranges(Cut.whole(0, 100).refit(0, 10, 90)))
    }
}
