package com.mediacutter.domain

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlin.math.abs

/**
 * The frames of one source (todo §13.1): presentation time and keyframe flag per frame, and from
 * the analysis [diff] (mean |frame[i+1] − frame[i]| on 0–255) and [mean] (brightness). Analysis
 * values are NaN until [analysed] frames are done. Positions everywhere are frame indices.
 */
class FrameTable(
    /** Presentation time of each frame, µs, ascending, the first one 0. */
    val timesUs: LongArray,
    val keyframes: BooleanArray,
    /** End of the last frame (its time plus its duration), µs. */
    val endUs: Long,
    val diff: FloatArray = FloatArray(timesUs.size) { Float.NaN },
    val mean: FloatArray = FloatArray(timesUs.size) { Float.NaN },
    /** Frames whose [mean] is known; [diff] is known for one less (it needs the next frame). */
    val analysed: Int = 0,
    /** The container's time of frame 0 (MPEG-TS starts anywhere); [timesUs] count from it. */
    val baseUs: Long = 0,
    /** Samples come out of presentation order (B-frames): a stream copy can't end at any frame. */
    val reordered: Boolean = false,
) {
    init {
        require(keyframes.size == timesUs.size && diff.size == timesUs.size && mean.size == timesUs.size)
    }

    val count: Int get() = timesUs.size
    val complete: Boolean get() = analysed >= count

    /** Start of frame [i]; [count] gives [endUs]. */
    fun timeUs(i: Int): Long = if (i >= count) endUs else timesUs[i.coerceAtLeast(0)]

    /** Duration of frames [first]..[last]. */
    fun spanUs(first: Int, last: Int): Long = timeUs(last + 1) - timeUs(first)

    /** Average frames per second; 25 for a single frame. */
    val fps: Double get() = if (count < 2 || endUs <= 0) 25.0 else count * 1_000_000.0 / endUs

    /** The frame shown at [us]: the last one starting at or before it. */
    fun frameAt(us: Long): Int {
        if (count == 0) return 0
        var lo = 0
        var hi = count - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (timesUs[mid] <= us) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** The keyframe at or before [i] (frame 0 counts as one). */
    fun keyframeAtOrBefore(i: Int): Int {
        var k = i.coerceIn(0, (count - 1).coerceAtLeast(0))
        while (k > 0 && !keyframes[k]) k--
        return k
    }

    /** The first keyframe at or after [i]; [count] when there is none. */
    fun keyframeAtOrAfter(i: Int): Int {
        var k = i.coerceAtLeast(0)
        while (k < count && !keyframes[k]) k++
        return k
    }

    /** The keyframe nearest to [i]; ties go to the earlier one. */
    fun nearestKeyframe(i: Int): Int {
        val before = keyframeAtOrBefore(i)
        var after = i
        while (after < count && !keyframes[after]) after++
        return if (after >= count || abs(after - i) >= abs(i - before)) before else after
    }

    /** A copy with frames [from] until [from] + values given analysed. */
    fun withAnalysis(from: Int, diffs: FloatArray, means: FloatArray, upTo: Int): FrameTable {
        val d = diff.copyOf()
        val m = mean.copyOf()
        diffs.copyInto(d, from, 0, minOf(diffs.size, count - from))
        means.copyInto(m, from, 0, minOf(means.size, count - from))
        return FrameTable(timesUs, keyframes, endUs, d, m, upTo.coerceIn(0, count), baseUs, reordered)
    }

    /** The cache format (todo §13.1, rule 6): versioned, every array in full. */
    fun write(out: DataOutputStream) {
        out.writeInt(MAGIC)
        out.writeInt(count)
        out.writeLong(endUs)
        out.writeInt(analysed)
        out.writeLong(baseUs)
        out.writeBoolean(reordered)
        for (t in timesUs) out.writeLong(t)
        for (k in keyframes) out.writeBoolean(k)
        for (d in diff) out.writeFloat(d)
        for (m in mean) out.writeFloat(m)
    }

    companion object {
        private const val MAGIC = 0x4d43_4633 // "MCF3"

        fun read(input: DataInputStream): FrameTable {
            if (input.readInt() != MAGIC) throw IOException("not a frame table")
            val n = input.readInt()
            if (n !in 0..20_000_000) throw IOException("bad frame count $n")
            val end = input.readLong()
            val analysed = input.readInt()
            val base = input.readLong()
            val reordered = input.readBoolean()
            val t = LongArray(n) { input.readLong() }
            val k = BooleanArray(n) { input.readBoolean() }
            val d = FloatArray(n) { input.readFloat() }
            val m = FloatArray(n) { input.readFloat() }
            return FrameTable(t, k, end, d, m, analysed.coerceIn(0, n), base, reordered)
        }

        /**
         * A table from sample times in any order (decode order for video) with their sync flags;
         * duplicate times are dropped. The last frame lasts as long as the one before it, or
         * [lastDurationUs] when given.
         */
        fun fromSamples(times: LongArray, sync: BooleanArray, lastDurationUs: Long = -1): FrameTable {
            val order = times.indices.sortedBy { times[it] }
            val t = ArrayList<Long>(order.size)
            val k = ArrayList<Boolean>(order.size)
            for (i in order) {
                if (t.isNotEmpty() && t.last() == times[i]) continue
                t.add(times[i])
                k.add(sync[i])
            }
            if (t.isEmpty()) return FrameTable(LongArray(0), BooleanArray(0), 0)
            val base = t[0]
            val ts = LongArray(t.size) { t[it] - base }
            val keys = BooleanArray(k.size) { k[it] }
            keys[0] = true
            val last = when {
                lastDurationUs > 0 -> lastDurationUs
                ts.size >= 2 -> ts[ts.size - 1] - ts[ts.size - 2]
                else -> 40_000
            }
            val reordered = (1 until times.size).any { times[it] < times[it - 1] }
            return FrameTable(ts, keys, ts.last() + last, baseUs = base, reordered = reordered)
        }

        /** A table from per-frame delays (GIF / WebP / APNG); every frame of an animation is a keyframe for editing. */
        fun fromDelays(delaysMs: IntArray, keys: BooleanArray? = null): FrameTable {
            val ts = LongArray(delaysMs.size)
            var t = 0L
            for (i in delaysMs.indices) {
                ts[i] = t
                t += delaysMs[i].coerceAtLeast(0) * 1000L
            }
            return FrameTable(ts, keys ?: BooleanArray(delaysMs.size) { true }, t)
        }
    }
}
