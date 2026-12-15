package com.mediacutter.domain

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** A scene group: frames [first]..[last]; [kind] is the boundary before [first]. */
data class SceneGroup(val first: Int, val last: Int, val label: GroupLabel, val kind: BoundaryKind)

/**
 * Settings of the detector. [sensitivity] 0..1 (0.5 = the rules as written) scales the hard-cut
 * thresholds between ×2 (fewer cuts) and ×0.5 (more). [limitSec] ≤ 0 turns the longest-group
 * division off, [minSec] ≤ 0 the shortest-group merge.
 */
data class SceneParams(
    val sensitivity: Float = 0.5f,
    val limitSec: Double = 5.0,
    val minSec: Double = 0.0,
) {
    val factor: Float get() = 2.0.pow(((0.5f - sensitivity.coerceIn(0f, 1f)) * 2).toDouble()).toFloat()

    companion object {
        /** Slider positions of *Longest group* in seconds, 0 = off. */
        val LONGEST = listOf(0.0, 1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 10.0, 12.0, 15.0, 20.0, 25.0, 30.0, 45.0, 60.0)

        /** Slider positions of *Shortest group* in seconds, 0 = off. */
        val SHORTEST = listOf(0.0, 0.2, 0.3, 0.5, 0.75, 1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0)

        /** Index of the position in [steps] nearest to [sec]. */
        fun nearest(steps: List<Double>, sec: Double): Int = steps.indices.minBy { kotlin.math.abs(steps[it] - sec) }
    }
}

/**
 * Scene groups from the stored per-frame arrays (todo §13.1): no decoding, so a new sensitivity
 * regroups at once. Rules, on 64×64 grey frames at the source frame rate:
 * 1. `diff[i]` = mean |frame[i+1] − frame[i]| (0–255), `mean[i]` = mean brightness;
 * 2. a hard boundary between i and i+1 when `diff[i] > 12` and `diff[i] > 4 × max(median of diff
 *    over 0.5 s before and after, without i, 1)`;
 * 3. a frame with `mean < 12` or `> 245` is a boundary on both sides; runs of them are *blank* groups;
 * 4. a group whose median `diff` is under 0.4 is *static*;
 * 5. a group longer than the limit is divided into `ceil(length / limit)` equal parts (soft
 *    boundaries); *static* and *blank* groups stay whole, so a long still is one tile;
 * 6. before rule 5, a group shorter than the shortest length joins the neighbour across the weaker
 *    boundary (lower `diff`), shortest first; *blank* groups neither join nor take others in.
 */
object Scenes {
    const val HARD_MIN = 12f
    const val HARD_RATIO = 4f
    const val WINDOW_SEC = 0.5
    const val DARK = 12f
    const val BRIGHT = 245f
    const val STATIC_MEDIAN = 0.4f

    /** Frames each side of the median window: 12 at 24 fps. */
    fun halfWindow(fps: Double): Int = max(1, (WINDOW_SEC * fps).roundToInt())

    /** Groups over the analysed frames of [table]. */
    fun detect(table: FrameTable, params: SceneParams): List<SceneGroup> =
        detect(table.diff, table.mean, table.analysed, table.fps, params) { a, b -> table.spanUs(a, b) }

    /**
     * Groups over frames 0 until [n]. `diff[i]` must be known for i < n − 1. [spanUs] gives the
     * duration of a range of frames, for the longest-group rule.
     */
    fun detect(
        diff: FloatArray,
        mean: FloatArray,
        n: Int,
        fps: Double,
        params: SceneParams,
        spanUs: (Int, Int) -> Long,
    ): List<SceneGroup> {
        if (n <= 0) return emptyList()
        val blank = BooleanArray(n) { mean[it] < DARK || mean[it] > BRIGHT }
        // starts[i] = a group starts at frame i, with that kind.
        val starts = arrayOfNulls<BoundaryKind>(n)
        starts[0] = BoundaryKind.START
        val half = halfWindow(fps)
        val minDiff = HARD_MIN * params.factor
        val ratio = HARD_RATIO * params.factor
        val window = FloatArray(2 * half)
        for (i in 0 until n - 1) {
            if (blank[i] != blank[i + 1]) {
                starts[i + 1] = BoundaryKind.HARD
                continue
            }
            if (blank[i]) continue // inside a blank run
            val d = diff[i]
            if (!(d > minDiff)) continue
            var w = 0
            for (j in maxOf(0, i - half)..minOf(n - 2, i + half)) if (j != i && !diff[j].isNaN()) window[w++] = diff[j]
            if (d > ratio * max(median(window, w), 1f)) starts[i + 1] = BoundaryKind.HARD
        }
        val raw = ArrayList<SceneGroup>()
        var first = 0
        for (i in 1..n) {
            if (i < n && starts[i] == null) continue
            raw.add(SceneGroup(first, i - 1, label(diff, blank, first, i - 1), starts[first]!!))
            first = i
        }
        val merged = mergeShort(raw, diff, blank, params, spanUs)
        return merged.flatMap { divide(it.first, it.last, it.kind, it.label, params, spanUs) }
    }

    /** Rule 6. */
    private fun mergeShort(
        groups: MutableList<SceneGroup>, diff: FloatArray, blank: BooleanArray, params: SceneParams, spanUs: (Int, Int) -> Long,
    ): List<SceneGroup> {
        val minUs = (params.minSec * 1_000_000).toLong()
        if (minUs <= 0) return groups
        fun boundary(i: Int) = diff[groups[i].first - 1].let { if (it.isNaN()) Float.MAX_VALUE else it }
        while (true) {
            var pick = -1
            var pickSpan = Long.MAX_VALUE
            for (i in groups.indices) {
                val g = groups[i]
                if (g.label == GroupLabel.BLANK) continue
                val canLeft = i > 0 && groups[i - 1].label != GroupLabel.BLANK
                val canRight = i < groups.size - 1 && groups[i + 1].label != GroupLabel.BLANK
                val span = spanUs(g.first, g.last)
                if (span < minUs && (canLeft || canRight) && span < pickSpan) {
                    pick = i
                    pickSpan = span
                }
            }
            if (pick < 0) return groups
            val canLeft = pick > 0 && groups[pick - 1].label != GroupLabel.BLANK
            val canRight = pick < groups.size - 1 && groups[pick + 1].label != GroupLabel.BLANK
            val left = if (canLeft && canRight) boundary(pick) <= boundary(pick + 1) else canLeft
            val a = if (left) pick - 1 else pick
            val f = groups[a].first
            val l = groups[a + 1].last
            groups[a] = SceneGroup(f, l, label(diff, blank, f, l), groups[a].kind)
            groups.removeAt(a + 1)
        }
    }

    private fun label(diff: FloatArray, blank: BooleanArray, first: Int, last: Int): GroupLabel {
        if (blank[first]) return GroupLabel.BLANK
        // The differences inside the group; a single frame has none and counts as still.
        val w = last - first
        if (w <= 0) return GroupLabel.STATIC
        val a = FloatArray(w)
        var k = 0
        for (i in first until last) if (!diff[i].isNaN()) a[k++] = diff[i]
        return if (k == 0 || median(a, k) < STATIC_MEDIAN) GroupLabel.STATIC else GroupLabel.NONE
    }

    /** Rule 5: equal parts by time, each at least one frame. */
    private fun divide(
        first: Int, last: Int, kind: BoundaryKind, label: GroupLabel, params: SceneParams, spanUs: (Int, Int) -> Long,
    ): List<SceneGroup> {
        val limitUs = (params.limitSec * 1_000_000).toLong()
        val span = spanUs(first, last)
        if (limitUs <= 0 || span <= limitUs || label != GroupLabel.NONE) return listOf(SceneGroup(first, last, label, kind))
        val parts = minOf(ceil(span.toDouble() / limitUs).toInt(), last - first + 1)
        val startUs = spanUs(0, first - 1).let { if (first == 0) 0L else it }
        val out = ArrayList<SceneGroup>(parts)
        var a = first
        for (p in 1 until parts) {
            // The first frame at or after the p-th equal point.
            val target = startUs + span * p / parts
            var b = a + 1
            while (b < last && spanUs(0, b - 1) < target) b++
            if (b > last) break
            out.add(SceneGroup(a, b - 1, label, if (a == first) kind else BoundaryKind.SOFT))
            a = b
        }
        out.add(SceneGroup(a, last, label, if (a == first) kind else BoundaryKind.SOFT))
        return out
    }

    /**
     * *Auto*: Longest and Shortest group (seconds, slider positions, 0 = off) from the lengths of the
     * ordinary hard-cut groups [shotSec] (detected with both rules off) and the length [totalSec].
     * m = their median; Longest = 2m in 2–30 s, or with fewer than two groups total / 12 (about 12
     * tiles); raised to total / 200 when it would make more tiles. Shortest = m / 4, at most 2 s and
     * Longest / 3; off under 0.3 s or with fewer than two groups.
     */
    fun auto(shotSec: List<Double>, totalSec: Double): Pair<Double, Double> {
        val cuts = shotSec.size >= 2
        val m = if (cuts) shotSec.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 } else 0.0
        var longest = (if (cuts) 2 * m else totalSec / 12).coerceIn(2.0, 30.0)
        longest = if (totalSec / longest > 200) {
            (totalSec / 200).let { min -> SceneParams.LONGEST.firstOrNull { it >= min } ?: SceneParams.LONGEST.last() }
        } else {
            SceneParams.LONGEST[SceneParams.nearest(SceneParams.LONGEST, longest)]
        }
        val short = minOf(m / 4, 2.0, longest / 3)
        val shortest = if (!cuts || short < 0.3) 0.0 else SceneParams.SHORTEST[SceneParams.nearest(SceneParams.SHORTEST, short)]
        return longest to shortest
    }

    /** Median of the first [n] values of [a] (reorders them); 0 for none. */
    fun median(a: FloatArray, n: Int): Float {
        if (n <= 0) return 0f
        a.sort(0, n)
        return if (n % 2 == 1) a[n / 2] else (a[n / 2 - 1] + a[n / 2]) / 2
    }
}
