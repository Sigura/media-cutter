package com.mediacutter.domain

/** What an animated writer needs to know about one source frame (todo §13.2). */
interface AnimFrameRules {
    /** Draws every pixel of the canvas without blending: the canvas under it doesn't matter. */
    fun selfContained(frame: Int): Boolean

    /** Its disposal leaves the canvas as drawn (GIF *none*, WebP no dispose, APNG *none*). */
    fun keepsCanvas(frame: Int): Boolean
}

/**
 * One output frame: source frame [frame] of [source], copied as it is or [composed] into a full
 * frame, with the [fade] of a smoothed seam applied ([Seams]).
 */
data class AnimOut(val source: Int, val frame: Int, val composed: Boolean, val fade: Fade? = null)

/**
 * Which kept frames of an animation are copied byte for byte and which are composed from the
 * source and written as full frames (todo §13.2). A frame is copied when the canvas under it is
 * the one it has in the source, or when it doesn't depend on that canvas; the output canvas
 * matches the source's again after a frame whose disposal leaves it as drawn.
 */
object AnimPlan {
    /** The kept frames of [cut] in output order. */
    fun keptFrames(cut: Cut): List<FramePos> = cut.segments.filter { !it.removed }.flatMap { s -> (s.first..s.last).map { FramePos(s.source, it) } }

    /**
     * [mustCompose] adds a format's own rule (output index, source, frame), such as APNG's first
     * frame having to cover the canvas. A frame with a seam fade in [fades] (by output index) is
     * composed, and its canvas no longer matches the source's.
     */
    fun plan(
        frames: List<FramePos>,
        rules: (Int) -> AnimFrameRules,
        fades: Map<Int, Fade> = emptyMap(),
        mustCompose: (Int, Int, Int) -> Boolean = { _, _, _ -> false },
    ): List<AnimOut> {
        val out = ArrayList<AnimOut>(frames.size)
        var prev: FramePos? = null
        var matchAfter = false
        for ((k, p) in frames.withIndex()) {
            val r = rules(p.source)
            // The output starts on a clear canvas, like the source before its frame 0.
            val matchBefore = if (prev == null) p.frame == 0 else prev.source == p.source && prev.frame == p.frame - 1 && matchAfter
            val fade = fades[k]
            val copy = (matchBefore || r.selfContained(p.frame)) && !mustCompose(k, p.source, p.frame) && fade == null
            out.add(AnimOut(p.source, p.frame, composed = !copy, fade = fade))
            matchAfter = fade == null && (copy && matchBefore || r.keepsCanvas(p.frame))
            prev = p
        }
        return out
    }
}
