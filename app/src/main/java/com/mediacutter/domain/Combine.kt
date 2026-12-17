package com.mediacutter.domain

import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class CombineKind { VIDEO, GIF }

/** Side by side in one row (hconcat), or one after another (concat). */
enum class Layout { SIDE_BY_SIDE, ONE_AFTER_ANOTHER }

/** One file given to *Combine*, as probed. [width] and [height] are as displayed (rotation applied). */
data class CombineInput(
    val name: String,
    /** Null: neither a video nor a GIF. */
    val kind: CombineKind?,
    val width: Int,
    val height: Int,
    val frames: Int,
    val durationUs: Long,
    val codec: String = "",
    val bitrate: Int = 0,
    val hasAudio: Boolean = false,
    val bytes: Long = 0,
) {
    val aspect: Double get() = if (height > 0) width.toDouble() / height else 0.0
    val fps: Double get() = if (durationUs > 0) frames * 1e6 / durationUs else 0.0
    val valid: Boolean get() = kind != null && width > 0 && height > 0 && frames >= 1 && durationUs > 0
}

/** The limits of *Combine*; tolerances are ratios (0.05 = 5 %) between the largest and smallest value. */
data class CombineRules(
    val maxSideBySide: Int = 4,
    /** Every input of a row must be narrower than this (w / h). */
    val portraitMaxAspect: Double = 0.85,
    val rowAspect: Double = 16.0 / 9,
    val rowAspectTolerance: Double = 0.08,
    val durationTolerance: Double = 0.05,
    val fpsTolerance: Double = 0.05,
    /** GIFs are composed at their own pixels; videos can be resized, so they have no height limit. */
    val gifHeightTolerance: Double = 0.05,
    val minFrames: Int = 2,
    /** The largest upscale a plan may use to avoid a bigger loss. */
    val maxUpscale: Double = 1.05,
    /** The largest frame a video encoder is asked for. */
    val maxVideoWidth: Int = 4096,
    val maxVideoHeight: Int = 2304,
    /** The device's encoder can write a video of this size; a plan it can't is made smaller. */
    val videoSizeOk: (Int, Int) -> Boolean = { _, _ -> true },
    /** Side by side: the height the user asked for; null for the smallest input's (and a small upscale). */
    val rowHeight: Int? = null,
)

/** What a plan gives up, in the words the choice screen shows. [input] counts from 0. */
sealed interface Loss {
    val text: String

    data class Downscale(val input: Int, val factor: Double) : Loss {
        override val text get() = "file ${input + 1} downscaled ${pct(1 - factor)}"
    }

    data class Upscale(val input: Int, val factor: Double) : Loss {
        override val text get() = "file ${input + 1} upscaled ${pct(factor - 1)}"
    }

    /** [input] null: the whole frame. */
    data class Padding(val input: Int?, val fraction: Double, val bars: String) : Loss {
        override val text get() = (if (input != null) "file ${input + 1}: " else "") + "$bars ${pct(fraction)}"
    }

    data class Trim(val input: Int, val seconds: Double) : Loss {
        override val text get() = "${String.format(Locale.US, "%.1f", seconds)} s cut from file ${input + 1}"
    }

    data class Speed(val input: Int, val factor: Double) : Loss {
        override val text get() = "file ${input + 1} plays ${pct(abs(factor - 1))} ${if (factor > 1) "faster" else "slower"}"
    }

    data class Fps(val input: Int, val from: Double, val to: Double) : Loss {
        override val text get() = "file ${input + 1}: fps ${fps(from)}→${fps(to)}, frames dropped"
    }

    companion object {
        fun pct(f: Double): String = "${(f * 100).roundToInt()} %"
        fun fps(f: Double): String = String.format(Locale.US, "%.2f", f).trimEnd('0').trimEnd('.')
    }
}

/** A plan's losses as fractions, before weighting; see [LossWeights]. */
data class LossTerms(
    /** Mean share of pixels lost to downscaling (1 − scale²). */
    val downscale: Double = 0.0,
    /** Mean upscale beyond 1 (0.04 = 4 %). */
    val upscale: Double = 0.0,
    /** Share of the output frame that is padding (time-weighted for one after another). */
    val padding: Double = 0.0,
    /** Seconds cut over all input seconds. */
    val cut: Double = 0.0,
    /** Mean speed change (0.03 = 3 % faster or slower). */
    val speed: Double = 0.0,
    /** Mean share of frames dropped to bring faster inputs down to the output's frame rate. */
    val fps: Double = 0.0,
)

/** The weights of the loss score, in one place. Upscaling, cutting and speed changes cost more than padding. */
object LossWeights {
    const val DOWNSCALE = 1.0
    const val UPSCALE = 4.0
    const val PADDING = 1.0
    const val CUT = 3.0
    const val SPEED = 2.0
    const val FPS = 0.5

    fun score(t: LossTerms): Double =
        DOWNSCALE * t.downscale + UPSCALE * t.upscale + PADDING * t.padding + CUT * t.cut + SPEED * t.speed + FPS * t.fps
}

/** Where input [input] goes in the output frame, in output pixels. */
data class Placement(val input: Int, val x: Int, val y: Int, val width: Int, val height: Int)

/**
 * One way to combine the inputs. Side by side: every input plays at [fps] (input i at
 * [speeds]`[i]` of its speed) and the row ends after [frames] frames. One after another: the
 * inputs follow in order, each in its [placements] rect of the frame; faster inputs drop frames
 * down to [fps], slower ones keep their own rate (null for GIFs, which keep their delays).
 */
data class CombinePlan(
    val layout: Layout,
    val label: String,
    val width: Int,
    val height: Int,
    val placements: List<Placement>,
    val fps: Double?,
    val durationUs: Long,
    val speeds: List<Double>,
    /** Side by side: the output's frame count (the shortest input's); null for one after another. */
    val frames: Int?,
    val losses: List<Loss>,
    val terms: LossTerms,
    /** Why the frame is smaller than asked for (the size cap or the encoder). */
    val notes: List<String> = emptyList(),
) {
    val score: Double get() = LossWeights.score(terms)
}

/**
 * One scenario: why it can't be done, or its plans with the least lossy first. [warnings] are the
 * [CombineRules] the files break; they are shown, but the scenario stays possible.
 */
data class CombineOption(
    val layout: Layout,
    val blockers: List<String>,
    val plans: List<CombinePlan>,
    val warnings: List<String> = emptyList(),
) {
    val possible: Boolean get() = blockers.isEmpty() && plans.isNotEmpty()
    val best: CombinePlan? get() = plans.firstOrNull()
    /** Possible, breaks no rule and the best plan loses nothing. */
    val clean: Boolean get() = possible && warnings.isEmpty() && best!!.losses.isEmpty()
}

/** What the screen does with the files. */
sealed interface CombineChoice {
    /** Only one scenario works: shown at once, no question. */
    data class Direct(val layout: Layout) : CombineChoice

    /** Both work without losses: a plain question. */
    data object Ask : CombineChoice

    /** Both work, at least one with losses: cards with layouts, losses and scores. */
    data object Compare : CombineChoice

    data class Impossible(val reasons: List<String>) : CombineChoice
}

data class CombineAnalysis(val inputs: List<CombineInput>, val sideBySide: CombineOption, val oneAfter: CombineOption, val choice: CombineChoice) {
    fun option(l: Layout) = if (l == Layout.SIDE_BY_SIDE) sideBySide else oneAfter

    /**
     * The layout preselected on the screen: the only possible one; side by side when both lose
     * nothing (the files were made to fit a row); else the one that breaks no rule, then the one
     * whose best plan loses less.
     */
    val suggested: Layout?
        get() = when (val c = choice) {
            is CombineChoice.Direct -> c.layout
            CombineChoice.Ask -> Layout.SIDE_BY_SIDE
            CombineChoice.Compare -> when {
                sideBySide.warnings.isEmpty() != oneAfter.warnings.isEmpty() ->
                    if (sideBySide.warnings.isEmpty()) Layout.SIDE_BY_SIDE else Layout.ONE_AFTER_ANOTHER
                sideBySide.best!!.score <= oneAfter.best!!.score -> Layout.SIDE_BY_SIDE
                else -> Layout.ONE_AFTER_ANOTHER
            }
            is CombineChoice.Impossible -> null
        }
}

object Combine {
    /** Changes smaller than this are rounding, not losses. */
    private const val NEGLIGIBLE = 0.0005
    private const val EPS = 1e-9

    fun analyse(inputs: List<CombineInput>, rules: CombineRules = CombineRules()): CombineAnalysis {
        val side = CombineOption(Layout.SIDE_BY_SIDE, sideBySideBlockers(inputs), emptyList())
            .let { if (it.blockers.isEmpty()) it.copy(plans = sideBySidePlans(inputs, rules), warnings = sideBySideWarnings(inputs, rules)) else it }
        val after = CombineOption(Layout.ONE_AFTER_ANOTHER, oneAfterBlockers(inputs), emptyList())
            .let { if (it.blockers.isEmpty()) it.copy(plans = oneAfterPlans(inputs, rules)) else it }
        val choice = when {
            side.possible && after.possible -> if (side.clean && after.clean) CombineChoice.Ask else CombineChoice.Compare
            after.possible -> CombineChoice.Direct(Layout.ONE_AFTER_ANOTHER)
            side.possible -> CombineChoice.Direct(Layout.SIDE_BY_SIDE)
            else -> CombineChoice.Impossible(
                (side.blockers.map { "Side by side: $it" } + after.blockers.map { "One after another: $it" }).distinct(),
            )
        }
        return CombineAnalysis(inputs, side, after, choice)
    }

    /** How far apart the largest and smallest of [values] are: max / min − 1. */
    fun spread(values: List<Double>): Double {
        val lo = values.min()
        return if (lo <= 0) Double.POSITIVE_INFINITY else values.max() / lo - 1
    }

    private fun kindBlockers(inputs: List<CombineInput>): List<String> {
        val out = ArrayList<String>()
        if (inputs.size < 2) out.add("needs at least 2 files")
        inputs.forEachIndexed { i, f ->
            if (f.kind == null) out.add("file ${i + 1} (${f.name}) is not a video or GIF")
            else if (!f.valid) out.add("file ${i + 1} (${f.name}) has no readable frames")
        }
        if (inputs.mapNotNull { it.kind }.distinct().size > 1) out.add("GIFs and videos can't be mixed")
        return out
    }

    fun oneAfterBlockers(inputs: List<CombineInput>): List<String> = kindBlockers(inputs)

    fun sideBySideBlockers(inputs: List<CombineInput>): List<String> = kindBlockers(inputs)

    /** The [rules] a row of valid [inputs] breaks. */
    fun sideBySideWarnings(inputs: List<CombineInput>, rules: CombineRules): List<String> {
        val out = ArrayList<String>()
        if (inputs.size > rules.maxSideBySide) out.add("at most ${rules.maxSideBySide} files fit in a row, ${inputs.size} given")
        inputs.forEachIndexed { i, f ->
            if (f.aspect >= rules.portraitMaxAspect || f.aspect >= rules.rowAspect) {
                out.add("file ${i + 1} is not portrait (${f.width}×${f.height}, ${fmt(f.aspect)} wide per 1 high; needs under ${fmt(rules.portraitMaxAspect)})")
            }
            if (f.frames < rules.minFrames) out.add("file ${i + 1} has ${f.frames} frame, at least ${rules.minFrames} are needed")
        }
        val row = inputs.sumOf { it.aspect }
        if (abs(row / rules.rowAspect - 1) > rules.rowAspectTolerance + EPS) {
            val off = row / rules.rowAspect - 1
            out.add(
                "the row would be ${ratio(row * 9)}:9 (16:${ratio(16 / row)}), ${Loss.pct(abs(off))} " +
                    "${if (off < 0) "narrower" else "wider"} than 16:9; at most ${Loss.pct(rules.rowAspectTolerance)} is allowed",
            )
        }
        val d = spread(inputs.map { it.durationUs.toDouble() })
        if (d > rules.durationTolerance + EPS) out.add("durations differ by ${Loss.pct(d)}, at most ${Loss.pct(rules.durationTolerance)}")
        val r = spread(inputs.map { it.fps })
        if (r > rules.fpsTolerance + EPS) out.add("frame rates differ by ${Loss.pct(r)}, at most ${Loss.pct(rules.fpsTolerance)}")
        if (inputs[0].kind == CombineKind.GIF) {
            val h = spread(inputs.map { it.height.toDouble() })
            if (h > rules.gifHeightTolerance + EPS) out.add("GIF heights differ by ${Loss.pct(h)}, at most ${Loss.pct(rules.gifHeightTolerance)}")
        }
        return out
    }

    private fun fmt(v: Double) = String.format(Locale.US, "%.2f", v)

    /** One side of a 16:x or x:9 ratio: one decimal, none when whole. */
    private fun ratio(v: Double) = String.format(Locale.US, "%.1f", v).removeSuffix(".0")

    private fun even(v: Double): Int = maxOf(2, (v / 2).roundToInt() * 2)

    /** The smallest side a plan is shrunk to for the encoder. */
    private const val MIN_SIDE = 16

    /** 10 % smaller, rounded down to even, so it always gets smaller. */
    private fun shrink(v: Int): Int = (v * 9 / 10) / 2 * 2

    /**
     * The largest even height up to [h] whose frame ([width] of it) the encoder takes, or [MIN_SIDE]:
     * a binary search, as sizes the encoder takes mostly go up to one limit, then steps down past
     * any size it refuses for alignment.
     */
    private fun largestEncodable(h: Int, rules: CombineRules, width: (Int) -> Int): Int {
        fun ok(v: Int) = rules.videoSizeOk(width(v), v)
        if (h <= MIN_SIDE || ok(h)) return h
        var lo = MIN_SIDE
        var hi = h
        while (hi - lo > 2) {
            val mid = (lo + hi) / 4 * 2
            if (ok(mid)) lo = mid else hi = mid
        }
        while (lo > MIN_SIDE && !ok(lo)) lo -= 2
        return lo
    }

    /** Frame rates a GIF can show exactly: 100 / centiseconds. */
    private fun gifFps(fps: Double): Double = 100.0 / maxOf(2, (100 / fps).roundToInt())

    /** Side by side: a common height (the asked one, else the smallest or a slightly larger one by a small upscale) times a common frame rate (each input's). */
    fun sideBySidePlans(inputs: List<CombineInput>, rules: CombineRules): List<CombinePlan> {
        val video = inputs[0].kind == CombineKind.VIDEO
        val minH = inputs.minOf { it.height }
        val row = inputs.sumOf { it.aspect }
        val heights = rules.rowHeight?.let { listOf(it) }
            ?: (listOf(minH) + inputs.map { it.height }.filter { it <= minH * rules.maxUpscale + EPS }).distinct()
        val rates = inputs.map { if (video) it.fps else gifFps(it.fps) }.distinctBy { (it * 1000).roundToInt() }
        val n = inputs.minOf { it.frames }
        val totalS = inputs.sumOf { it.durationUs } / 1e6
        val plans = ArrayList<CombinePlan>()
        fun row(h: Int): List<Placement> {
            var x = 0
            return inputs.mapIndexed { i, input ->
                val w = if (video) even(input.aspect * h) else (input.aspect * h).roundToInt()
                Placement(i, x, 0, w, h).also { x += w }
            }
        }
        for (asked in heights) for (f in rates) {
            val losses = ArrayList<Loss>()
            val notes = ArrayList<String>()
            var h = if (!video) asked else minOf(asked.toDouble(), rules.maxVideoHeight.toDouble(), rules.maxVideoWidth / row).let { (it / 2).toInt() * 2 }
            if (h < asked - 1) notes.add("${row(asked).sumOf { it.width }}×$asked is over the ${rules.maxVideoWidth}×${rules.maxVideoHeight} limit")
            val capped = h
            if (video) h = largestEncodable(h, rules) { row(it).sumOf { p -> p.width } }
            val placements = row(h)
            if (h < capped) notes.add("this phone's encoder can't write ${row(capped).sumOf { it.width }}×$capped; made ${placements.sumOf { it.width }}×$h")
            val x = placements.sumOf { it.width }
            val scales = scaleLosses(inputs, placements, losses)
            val speeds = inputs.map { f / it.fps }
            var cutS = 0.0
            inputs.forEachIndexed { i, input ->
                if (input.frames > n) {
                    val s = (input.frames - n) / input.fps
                    cutS += s
                    losses.add(Loss.Trim(i, s))
                }
                if (abs(speeds[i] - 1) > NEGLIGIBLE) losses.add(Loss.Speed(i, speeds[i]))
            }
            val terms = scales.copy(
                cut = if (totalS > 0) cutS / totalS else 0.0,
                speed = speeds.map { abs(it - 1) }.filter { it > NEGLIGIBLE }.sum() / inputs.size,
            )
            val label = "Height $h, ${Loss.fps(f)} fps"
            plans.add(CombinePlan(Layout.SIDE_BY_SIDE, label, x, h, placements, f, (n * 1e6 / f).toLong(), speeds, n, losses.sorted(), terms, notes))
        }
        return plans.distinctBy { Triple(it.width, it.height, it.fps) }.sortedBy { it.score }
    }

    /** Downscale and upscale losses of [placements] and their terms; padding is left at 0. */
    private fun scaleLosses(inputs: List<CombineInput>, placements: List<Placement>, losses: MutableList<Loss>, weights: List<Double>? = null): LossTerms {
        var down = 0.0
        var up = 0.0
        placements.forEach { p ->
            val input = inputs[p.input]
            val s = minOf(p.width.toDouble() / input.width, p.height.toDouble() / input.height)
            val w = weights?.get(p.input) ?: (1.0 / inputs.size)
            if (s < 1 - NEGLIGIBLE * 10) {
                losses.add(Loss.Downscale(p.input, s))
                down += w * (1 - s * s)
            } else if (s > 1 + NEGLIGIBLE * 10) {
                losses.add(Loss.Upscale(p.input, s))
                up += w * (s - 1)
            }
        }
        return LossTerms(downscale = down, upscale = up)
    }

    /**
     * One after another: the frame of the largest input and of the most common size (larger
     * inputs fitted inside, smaller ones padded at their own size), against the bounding box of all
     * inputs (nothing scaled); each without and with a small upscale of inputs that nearly fill it.
     * Videos go to the highest and to the most common frame rate.
     */
    fun oneAfterPlans(inputs: List<CombineInput>, rules: CombineRules): List<CombinePlan> {
        val video = inputs[0].kind == CombineKind.VIDEO
        val largest = inputs.maxBy { it.width.toLong() * it.height }
        val frames = LinkedHashMap<Pair<Int, Int>, String>()
        frames[largest.width to largest.height] = "Frame of the largest file"
        inputs.groupingBy { it.width to it.height }.eachCount().filter { it.value >= 2 }.maxByOrNull { it.value }
            ?.let { frames.putIfAbsent(it.key, "Frame of the most common size") }
        frames.putIfAbsent(inputs.maxOf { it.width } to inputs.maxOf { it.height }, "Frame around every file")
        val rates: List<Double?> = if (!video) {
            listOf(null)
        } else {
            val common = inputs.groupingBy { (it.fps * 100).roundToInt() }.eachCount().entries
                .maxWith(compareBy<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }).key / 100.0
            listOf(inputs.maxOf { it.fps }, inputs.first { (it.fps * 100).roundToInt() / 100.0 == common }.fps)
                .distinctBy { (it * 1000).roundToInt() }
        }
        val totalUs = inputs.sumOf { it.durationUs }
        val timeShare = inputs.map { it.durationUs.toDouble() / totalUs }
        val plans = ArrayList<CombinePlan>()
        for ((size, name) in frames) for (upscale in listOf(false, true)) for (f in rates) {
            var (fw, fh) = size
            if (video && (fw > rules.maxVideoWidth || fh > rules.maxVideoHeight)) {
                val k = minOf(rules.maxVideoWidth.toDouble() / fw, rules.maxVideoHeight.toDouble() / fh)
                fw = (fw * k).toInt()
                fh = (fh * k).toInt()
            }
            if (video) {
                fw = fw / 2 * 2
                fh = fh / 2 * 2
                while (fw > MIN_SIDE && fh > MIN_SIDE && !rules.videoSizeOk(fw, fh)) {
                    fw = shrink(fw)
                    fh = shrink(fh)
                }
            }
            var anyUp = false
            val losses = ArrayList<Loss>()
            var padding = 0.0
            val placements = inputs.mapIndexed { i, input ->
                val fit = minOf(fw.toDouble() / input.width, fh.toDouble() / input.height)
                val s = when {
                    fit <= 1 -> fit
                    upscale && fit <= rules.maxUpscale + EPS -> fit.also { anyUp = true }
                    else -> 1.0
                }
                val w = minOf(fw, if (video) even(input.width * s) else (input.width * s).roundToInt())
                val h = minOf(fh, if (video) even(input.height * s) else (input.height * s).roundToInt())
                val pad = 1 - w.toDouble() * h / (fw.toDouble() * fh)
                if (pad > NEGLIGIBLE * 10) {
                    val bars = when {
                        w < fw && h < fh -> "padded on all sides"
                        w < fw -> "pillarbox"
                        else -> "letterbox"
                    }
                    losses.add(Loss.Padding(i, pad, bars))
                    padding += timeShare[i] * pad
                }
                Placement(i, (fw - w) / 2, (fh - h) / 2, w, h)
            }
            if (upscale && !anyUp) continue
            val scales = scaleLosses(inputs, placements, losses, timeShare)
            var fpsTerm = 0.0
            // Media3 can drop frames but not add them: a slower input keeps its rate (the file's rate then varies).
            if (f != null) inputs.forEachIndexed { i, input ->
                val dropped = 1 - f / input.fps
                if (dropped > NEGLIGIBLE) {
                    losses.add(Loss.Fps(i, input.fps, f))
                    fpsTerm += timeShare[i] * dropped
                }
            }
            val label = name + (if (upscale) ", small upscale" else "") + (f?.let { ", ${Loss.fps(it)} fps" } ?: "")
            plans.add(
                CombinePlan(
                    Layout.ONE_AFTER_ANOTHER, label, fw, fh, placements, f, totalUs, inputs.map { 1.0 }, null,
                    losses.sorted(), scales.copy(padding = padding, fps = fpsTerm),
                ),
            )
        }
        return plans.distinctBy { Triple(it.width, it.height, it.fps) to it.placements }.sortedBy { it.score }
    }

    private fun List<Loss>.sorted(): List<Loss> = sortedWith(compareBy({ inputOf(it) ?: -1 }, { it.javaClass.simpleName }))

    private fun inputOf(l: Loss): Int? = when (l) {
        is Loss.Downscale -> l.input
        is Loss.Upscale -> l.input
        is Loss.Padding -> l.input
        is Loss.Trim -> l.input
        is Loss.Speed -> l.input
        is Loss.Fps -> l.input
    }

    /**
     * The video bitrate for [plan]: the highest bits per pixel of any input (at least [minBpp], a
     * level near x264 CRF 18) times the output's pixels per second.
     */
    fun videoBitrate(inputs: List<CombineInput>, plan: CombinePlan, minBpp: Double = 0.1, maxBpp: Double = 0.3): Int {
        val bpp = inputs.filter { it.bitrate > 0 && it.fps > 0 }.maxOfOrNull { it.bitrate / (it.width.toDouble() * it.height * it.fps) } ?: 0.0
        val fps = plan.fps ?: inputs.maxOf { it.fps }
        return (bpp.coerceIn(minBpp, maxBpp) * plan.width * plan.height * fps).toInt()
    }

    /** A 64-bit difference hash of a 64×64 grey picture ([Grey.SIZE]): 9×8 cells, one bit per neighbour pair. */
    fun dHash(grey: ByteArray): Long {
        val cells = IntArray(9 * 8)
        val n = Grey.SIZE
        for (y in 0 until n) for (x in 0 until n) {
            cells[(y * 8 / n) * 9 + x * 9 / n] += grey[y * n + x].toInt() and 0xFF
        }
        var h = 0L
        for (y in 0 until 8) for (x in 0 until 8) {
            // Cells hold different pixel counts (64 / 9 isn't whole): compare averages.
            val a = cells[y * 9 + x] / cellPixels(x)
            val b = cells[y * 9 + x + 1] / cellPixels(x + 1)
            h = (h shl 1) or if (a > b) 1L else 0L
        }
        return h
    }

    private fun cellPixels(cx: Int): Double = (0 until Grey.SIZE).count { it * 9 / Grey.SIZE == cx } * (Grey.SIZE / 8.0)

    /**
     * The output's name for inputs with these hashes, in order: the MD5 hex of them, so the same
     * files give the same name, then `row` or `seq` for the layout and the plan's size.
     */
    fun outputName(hashes: List<Long>, plan: CombinePlan, ext: String): String {
        val md = MessageDigest.getInstance("MD5")
        for (h in hashes) for (k in 7 downTo 0) md.update((h ushr (k * 8)).toByte())
        val hex = md.digest().joinToString("") { String.format(Locale.US, "%02x", it) }
        return "$hex.${if (plan.layout == Layout.SIDE_BY_SIDE) "row" else "seq"}.${plan.width}x${plan.height}.$ext"
    }
}
