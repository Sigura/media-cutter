package com.mediacutter.domain

import kotlin.math.abs

/** A seam fade on one output frame: [weight] × (canvas of [a] − canvas of [b]) / 2 is added to it. */
data class Fade(val a: FramePos, val b: FramePos, val weight: Float)

/**
 * *Smooth seams* of an animated save: where playback jumps into or out of a duplicated block, the
 * picture difference across the jump is spread over the frames on both sides, so the two ends
 * meet in the middle instead of jumping. Only jumps next to a copy are smoothed: a block that
 * shows frames an earlier kept block already showed. Reordered blocks, cuts in the original and
 * the loop back to the first frame stay as they are.
 */
object Seams {
    /** Frames faded on each side of a seam, at most. */
    const val FRAMES = 8

    /** Seams whose end frames differ more (mean over RGB, 0–255) are left alone: a fade would smear them. */
    const val MAX_DIFF = 20f

    /** A seam before output frame [at], between kept blocks of [before] and [after] frames. */
    data class Seam(val at: Int, val before: Int, val after: Int)

    fun find(cut: Cut): List<Seam> {
        val kept = cut.segments.filter { !it.removed }
        val shown = HashMap<Int, MutableList<IntRange>>()
        val repeat = BooleanArray(kept.size)
        for ((j, s) in kept.withIndex()) {
            val ranges = shown.getOrPut(s.source) { ArrayList() }
            repeat[j] = ranges.any { it.first <= s.last && s.first <= it.last }
            ranges.add(s.first..s.last)
        }
        val out = ArrayList<Seam>()
        var at = 0
        for (j in kept.indices) {
            if (j > 0 && !kept[j - 1].continuedBy(kept[j]) && (repeat[j - 1] || repeat[j])) {
                out.add(Seam(at, kept[j - 1].frames, kept[j].frames))
            }
            at += kept[j].frames
        }
        return out
    }

    /** The fade of each output frame near a seam, by output index. */
    fun fades(cut: Cut, frames: List<FramePos>, n: Int = FRAMES): Map<Int, Fade> {
        val out = HashMap<Int, Fade>()
        for (s in find(cut)) {
            // Half of each block at most, so the fades of a block's two seams never overlap.
            val m = minOf(n, s.before / 2, s.after / 2)
            if (m <= 0) continue
            val a = frames[s.at - 1]
            val b = frames[s.at]
            for (j in 0 until m) {
                val w = (j + 1f) / (m + 1)
                out[s.at - m + j] = Fade(a, b, -w)
                out[s.at + j] = Fade(a, b, 1 - w)
            }
        }
        return out
    }

    /** Mean absolute difference of the RGB channels of two ARGB canvases, 0–255. */
    fun meanDiff(a: IntArray, b: IntArray): Float {
        var sum = 0L
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            sum += abs((x shr 16 and 0xFF) - (y shr 16 and 0xFF)) + abs((x shr 8 and 0xFF) - (y shr 8 and 0xFF)) + abs((x and 0xFF) - (y and 0xFF))
        }
        return if (a.isEmpty()) 0f else sum.toFloat() / (3L * a.size)
    }

    /** Adds [weight] × ([a] − [b]) / 2 to the RGB of [canvas] in place; alpha stays. */
    fun apply(canvas: IntArray, a: IntArray, b: IntArray, weight: Float) {
        val h = weight / 2
        for (i in canvas.indices) {
            val c = canvas[i]
            val x = a[i]
            val y = b[i]
            fun ch(shift: Int): Int {
                val v = (c shr shift and 0xFF) + h * ((x shr shift and 0xFF) - (y shr shift and 0xFF))
                return Math.round(v).coerceIn(0, 255) shl shift
            }
            canvas[i] = (c and 0xFF000000.toInt()) or ch(16) or ch(8) or ch(0)
        }
    }
}
