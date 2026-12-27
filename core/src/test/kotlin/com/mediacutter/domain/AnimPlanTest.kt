package com.mediacutter.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class AnimPlanTest {
    /** Frames listed in [selfContained] cover the canvas; frames in [clears] don't keep it. */
    private fun rules(selfContained: Set<Int> = emptySet(), clears: Set<Int> = emptySet()) = object : AnimFrameRules {
        override fun selfContained(frame: Int) = frame in selfContained
        override fun keepsCanvas(frame: Int) = frame !in clears
    }

    private fun composed(plan: List<AnimOut>) = plan.filter { it.composed }.map { it.frame }

    private fun frames(vararg f: Int) = f.map { FramePos(0, it) }

    @Test fun uncutCopiesEverything() {
        assertEquals(emptyList<Int>(), composed(AnimPlan.plan(frames(0, 1, 2, 3), { rules() })))
    }

    @Test fun frameAfterCutIsComposed() {
        assertEquals(listOf(3), composed(AnimPlan.plan(frames(0, 1, 3, 4), { rules() })))
        // The first kept frame when the start is removed.
        assertEquals(listOf(2), composed(AnimPlan.plan(frames(2, 3), { rules() })))
    }

    @Test fun selfContainedFrameIsCopied() {
        assertEquals(emptyList<Int>(), composed(AnimPlan.plan(frames(0, 3, 4), { rules(selfContained = setOf(3)) })))
    }

    @Test fun composingGoesOnWhileDisposalClears() {
        // 3 is composed; its disposal clears part of the canvas, so 4 is composed too; 4 keeps it, 5 is copied.
        assertEquals(listOf(3, 4), composed(AnimPlan.plan(frames(0, 3, 4, 5), { rules(clears = setOf(3)) })))
    }

    @Test fun copiedSelfContainedFrameThatRestoresPrevious() {
        // 3 covers the canvas but restores what was under it (which doesn't match the source): 4 is composed.
        assertEquals(listOf(4), composed(AnimPlan.plan(frames(0, 3, 4), { rules(selfContained = setOf(3), clears = setOf(3)) })))
    }

    @Test fun formatRuleForcesComposition() {
        val plan = AnimPlan.plan(frames(0, 1), { rules() }) { k, _, _ -> k == 0 }
        assertEquals(listOf(0), composed(plan))
    }

    @Test fun anotherSourceStartsOver() {
        val f = listOf(FramePos(0, 0), FramePos(0, 1), FramePos(1, 1), FramePos(1, 2))
        assertEquals(listOf(AnimOut(1, 1, true)), AnimPlan.plan(f, { rules() }).filter { it.composed })
    }

    @Test fun keptFramesFollowTheCut() {
        val cut = Cut.whole(0, 6).removeRange(0, 1, 2)
        assertEquals(frames(0, 3, 4, 5), AnimPlan.keptFrames(cut))
    }
}
