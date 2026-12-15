package com.mediacutter.domain

import kotlin.math.abs

/** A seam fade on one output frame: [weight] × (canvas of [a] − canvas of [b]) / 2 is added to it. */
data class Fade(val a: FramePos, val b: FramePos, val weight: Float)

/**
 * *Smooth seams*: where playback jumps into or out of a duplicated block, the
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
        val starts = IntArray(kept.size)
        for (j in 1 until kept.size) starts[j] = starts[j - 1] + kept[j - 1].frames
        return before(kept.map { Triple(it.source, it.first, it.last) }).map { j -> Seam(starts[j], kept[j - 1].frames, kept[j].frames) }
    }

    /** The indices j of the [runs] (source, first, last frame, in output order) with a seam before them. */
    private fun before(runs: List<Triple<Int, Int, Int>>): List<Int> {
        val shown = HashMap<Int, MutableList<IntRange>>()
        val repeat = BooleanArray(runs.size)
        for ((j, r) in runs.withIndex()) {
            val ranges = shown.getOrPut(r.first) { ArrayList() }
            repeat[j] = ranges.any { it.first <= r.third && r.second <= it.last }
            ranges.add(r.second..r.third)
        }
        return (1 until runs.size).filter { j ->
            val p = runs[j - 1]
            val q = runs[j]
            val continued = p.first == q.first && q.second == p.third + 1
            !continued && (repeat[j - 1] || repeat[j])
        }
    }

    /** A seam of a video save before clip [clip]: from frame [a] (the last of the clip before) to [b] (its first). */
    data class VideoSeam(val clip: Int, val a: FramePos, val b: FramePos)

    /** A fade on a frame of a video clip, [relUs] after the clip's first frame, from the seam before the clip or after it. */
    data class ClipFade(val relUs: Long, val afterSeam: Boolean, val weight: Float)

    fun videoSeams(clips: List<Clip>): List<VideoSeam> =
        before(clips.map { Triple(it.source, it.first, it.last) }).map { j ->
            VideoSeam(j, FramePos(clips[j - 1].source, clips[j - 1].last), FramePos(clips[j].source, clips[j].first))
        }

    /**
     * The fades of each clip, as for animations: the frames after a seam get 1 − w of the seam's
     * difference, the frames before the next one −w; [afterSeam] says which seam: the one before
     * the clip (true, its first frames) or the one after it (false, its last frames).
     */
    fun clipFades(clips: List<Clip>, seams: List<VideoSeam>, table: (Int) -> FrameTable, n: Int = FRAMES): List<List<ClipFade>> {
        val out = List(clips.size) { ArrayList<ClipFade>() }
        for (s in seams) {
            val a = clips[s.clip - 1]
            val b = clips[s.clip]
            val m = minOf(n, a.frames / 2, b.frames / 2)
            if (m <= 0) continue
            val ta = table(a.source)
            val tb = table(b.source)
            for (j in 0 until m) {
                val w = (j + 1f) / (m + 1)
                out[s.clip - 1].add(ClipFade(ta.timeUs(a.last - m + 1 + j) - ta.timeUs(a.first), afterSeam = false, weight = -w))
                out[s.clip].add(ClipFade(tb.timeUs(b.first + j) - tb.timeUs(b.first), afterSeam = true, weight = 1 - w))
            }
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

    /**
     * ([a] − [b]) / 2 per RGB channel as an opaque ARGB picture offset by 127.5, for a GPU effect
     * that adds weight × (texel − 0.5) to a frame: the same as [apply] on 0–1 colours.
     */
    fun residual(a: IntArray, b: IntArray): IntArray = IntArray(a.size) { i ->
        val x = a[i]
        val y = b[i]
        fun ch(shift: Int) = Math.round(((x shr shift and 0xFF) - (y shr shift and 0xFF)) / 2f + 127.5f).coerceIn(0, 255) shl shift
        (0xFF shl 24) or ch(16) or ch(8) or ch(0)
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
