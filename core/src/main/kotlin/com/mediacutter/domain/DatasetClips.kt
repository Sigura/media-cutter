package com.mediacutter.domain

/**
 * *Dataset clips*: fixed-length windows for a video model's training set, as
 * `experiments/ltx2_lora/make_clips.py` picks them. Between breaks (hard cuts, and blank frames
 * on both sides) windows of [FRAMES] frames at [FPS] are packed back to back from the start of
 * each stretch; what is left over, and a stretch shorter than a window, gives nothing. A window
 * whose median `diff` is under [Scenes.STATIC_MEDIAN] is dropped, and at most `perFile` of the
 * rest are kept per file, evenly spread. Windows go by time, so a source at another frame rate
 * gives the same seconds, which the script then resamples to [FPS].
 */
object DatasetClips {
    /** LTX needs 8k + 1 frames. */
    const val FRAMES = 121
    const val FPS = 24.0
    const val PER_FILE = 3

    fun windowUs(frames: Int): Long = Math.round(frames * 1_000_000 / FPS)

    /**
     * The windows (frame ranges) of one source, from its groups detected with both length rules
     * off. [timeUs] gives the start of a frame, and of the end for the frame count.
     */
    fun windows(diff: FloatArray, groups: List<SceneGroup>, windowUs: Long, perFile: Int, timeUs: (Int) -> Long): List<IntRange> {
        val moving = ArrayList<IntRange>()
        for (g in groups) {
            if (g.label == GroupLabel.BLANK) continue
            var a = g.first
            while (a <= g.last) {
                // Frames starting before the window's end, less half a frame against rounding.
                val half = (timeUs(a + 1) - timeUs(a)) / 2
                val end = timeUs(a) + windowUs - half
                var b = a
                while (b + 1 <= g.last && timeUs(b + 1) < end) b++
                if (timeUs(b + 1) - timeUs(a) < windowUs - half) break // the stretch ends first
                if (!static(diff, a, b)) moving.add(a..b)
                a = b + 1
            }
        }
        return spread(moving, perFile)
    }

    private fun static(diff: FloatArray, a: Int, b: Int): Boolean {
        val w = FloatArray(b - a)
        var k = 0
        for (i in a until b) if (!diff[i].isNaN()) w[k++] = diff[i]
        return k == 0 || Scenes.median(w, k) < Scenes.STATIC_MEDIAN
    }

    /** At most [n] of [items] (all for n ≤ 0), evenly spaced; one is the middle one. */
    fun <T> spread(items: List<T>, n: Int): List<T> {
        if (n <= 0 || items.size <= n) return items
        if (n == 1) return listOf(items[(items.size - 1) / 2])
        return (0 until n).map { k -> items[Math.round(k * (items.size - 1) / (n - 1).toDouble()).toInt()] }
    }

    /**
     * A cut of every frame of [counts] sources in file order, the [windows] of each kept as blocks
     * and the rest removed. Every boundary is the user's, so changing the scene settings keeps them.
     */
    fun cut(counts: List<Int>, windows: List<List<IntRange>>): Cut {
        val out = ArrayList<Segment>()
        for ((s, n) in counts.withIndex()) {
            var next = 0
            for (w in windows[s]) {
                if (w.first > next) out.add(Segment(s, next, w.first - 1, removed = true, boundary = kind(next)))
                out.add(Segment(s, w.first, w.last, boundary = kind(w.first)))
                next = w.last + 1
            }
            if (next < n) out.add(Segment(s, next, n - 1, removed = true, boundary = kind(next)))
        }
        return Cut(out)
    }

    private fun kind(first: Int) = if (first == 0) BoundaryKind.START else BoundaryKind.USER
}
