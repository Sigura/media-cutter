package com.mediacutter.domain

import kotlin.math.abs
import kotlin.math.floor

/**
 * Where segments sit on the filmstrip (todo §13.1): every frame is [pxPerFrame] wide, so the strip
 * runs in frame indices whatever the frame rate. With [hideRemoved], a removed segment is a stub of
 * [stubPx] and the strip shows the result.
 */
class TimelineLayout(val cut: Cut, val pxPerFrame: Float, val hideRemoved: Boolean, val stubPx: Float) {
    private val starts = FloatArray(cut.size)
    private val widths = FloatArray(cut.size)
    val width: Float

    init {
        var x = 0f
        for (i in 0 until cut.size) {
            val s = cut[i]
            starts[i] = x
            widths[i] = if (hideRemoved && s.removed) stubPx else s.frames * pxPerFrame
            x += widths[i]
        }
        width = x
    }

    fun start(i: Int) = starts[i]
    fun width(i: Int) = widths[i]
    fun end(i: Int) = starts[i] + widths[i]
    fun isStub(i: Int) = hideRemoved && cut[i].removed

    /** Left edge of frame [p] in segment [i]. */
    fun xOf(i: Int, frame: Int): Float {
        val s = cut[i]
        val k = (frame - s.first).coerceIn(0, s.frames - 1)
        return starts[i] + if (isStub(i)) widths[i] * k / s.frames else k * pxPerFrame
    }

    /** Centre of frame [p] (in the copy nearest block [hint]): where the playhead stands when [p] is current. */
    fun centreOf(p: FramePos, hint: Int = -1): Float {
        val i = cut.indexOf(p, hint)
        if (i < 0) return 0f
        return xOf(i, p.frame) + if (isStub(i)) 0f else pxPerFrame / 2
    }

    /** The movable boundary nearest [x] within [maxPx], as the index of the segment it starts; -1 for none. */
    fun boundaryNear(x: Float, maxPx: Float): Int {
        var best = -1
        var bestD = maxPx
        for (i in 1 until cut.size) {
            val d = abs(starts[i] - x)
            if (d <= bestD && cut.movable(i)) {
                best = i
                bestD = d
            }
        }
        return best
    }

    /** The segment under [x], clamped to the strip. */
    fun segmentAt(x: Float): Int {
        if (x <= 0f) return 0
        var lo = 0
        var hi = cut.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= x) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** The frame under [x], clamped to the strip. */
    fun positionAt(x: Float): FramePos {
        val i = segmentAt(x)
        val s = cut[i]
        val k = floor((x - starts[i]) / if (isStub(i)) widths[i] / s.frames else pxPerFrame).toInt()
        return FramePos(s.source, s.first + k.coerceIn(0, s.frames - 1))
    }

    companion object {
        /** Zoom that fits [frames] into [viewPx]. */
        fun fitZoom(frames: Int, viewPx: Float): Float = if (frames <= 0) 1f else viewPx / frames
    }
}

/** Edge snapping while a boundary is dragged (todo §13.1). */
object Snap {
    /** The candidate nearest to [frame] within [tolerance] frames, or null. */
    fun snap(frame: Int, candidates: Iterable<Int>, tolerance: Int): Int? {
        var best: Int? = null
        for (c in candidates) {
            val d = abs(c - frame)
            if (d <= tolerance && (best == null || d < abs(best - frame))) best = c
        }
        return best
    }
}

/** The ruler (todo §13.1): tick spacing and time labels. */
object Ruler {
    private val STEPS_SEC = doubleArrayOf(0.5, 1.0, 2.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0, 600.0, 900.0, 1800.0, 3600.0)

    /** Frames between labelled ticks so that they are at least [minPx] apart. */
    fun step(pxPerFrame: Float, fps: Double, minPx: Float): Int {
        for (f in intArrayOf(1, 2, 5, 10)) if (f * pxPerFrame >= minPx && f < fps / 2) return f
        for (s in STEPS_SEC) {
            val f = maxOf(1, (s * fps).toInt())
            if (f * pxPerFrame >= minPx) return f
        }
        return maxOf(1, (7200 * fps).toInt())
    }

    /** `1:02:03`, `2:03`, or with [millis] `2:03.250`. */
    fun format(us: Long, millis: Boolean = false): String {
        val totalMs = us / 1000
        val h = totalMs / 3_600_000
        val m = totalMs / 60_000 % 60
        val s = totalMs / 1000 % 60
        val base = if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        return if (millis) base + ".%03d".format(totalMs % 1000) else base
    }
}
