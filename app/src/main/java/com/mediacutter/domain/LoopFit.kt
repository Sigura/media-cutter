package com.mediacutter.domain

import kotlin.math.abs

/**
 * *Best loop*: new first and last frames for a block near its borders, so that the jump from its
 * last frame back to its first (into a copy, or a looped play) looks like the video going on. As in
 * Video Textures (Schödl et al. 2000), first' should look like last' + 1, and the frames around them
 * alike, so that motion lines up as well as the picture.
 */
object LoopFit {
    /** Frames compared on each side of the seam. */
    const val REACH = 2
    private val WEIGHTS = floatArrayOf(1f, 2f, 4f, 2f, 1f)

    /** Borders [first], [last] with seam [cost]; [was] is the cost of the borders before. */
    data class Fit(val first: Int, val last: Int, val cost: Float, val was: Float)

    /** Weighted mean grey difference (0–255) across a jump from [last] to [first]; NaN when no frame pair is known. */
    fun cost(first: Int, last: Int, grey: (Int) -> ByteArray?): Float {
        var sum = 0f
        var weight = 0f
        for (k in -REACH..REACH) {
            val a = grey(first + k) ?: continue
            val b = grey(last + 1 + k) ?: continue
            sum += WEIGHTS[k + REACH] * Grey.diff(a, b)
            weight += WEIGHTS[k + REACH]
        }
        return if (weight == 0f) Float.NaN else sum / weight
    }

    /** The cheapest pair of [firsts] × [lasts] at least [minFrames] long; of equal ones, the nearest to [first], [last]. */
    fun best(first: Int, last: Int, firsts: List<Int>, lasts: List<Int>, minFrames: Int, grey: (Int) -> ByteArray?): Fit? {
        var best: Fit? = null
        var bestMove = 0
        for (f in firsts) for (l in lasts) {
            if (l - f + 1 < minFrames) continue
            val c = cost(f, l, grey)
            if (c.isNaN()) continue
            val move = abs(f - first) + abs(l - last)
            val b = best
            if (b == null || c < b.cost || (c == b.cost && move < bestMove)) {
                best = Fit(f, l, c, Float.NaN)
                bestMove = move
            }
        }
        return best?.copy(was = cost(first, last, grey))
    }
}
