package com.mediacutter.domain

/** One kept stretch of a source for the writer: frames [first]..[last], [startUs] until [endUs]. */
data class Clip(val source: Int, val first: Int, val last: Int, val startUs: Long, val endUs: Long) {
    val durationUs: Long get() = endUs - startUs
    val frames: Int get() = last - first + 1
}

/** *Quality* of a re-encoded video: the source's bitrate, more, or less. */
enum class Quality(val factor: Double) { SAME(1.0), HIGHER(1.5), SMALLER(0.5) }

/** What a save writes (todo §13.1). */
object ExportPlan {
    /** No re-encode goes below this, whatever the source says. */
    const val MIN_VIDEO_BPS = 250_000

    /**
     * The bitrate to re-encode a video at: the source track's ([trackBps]), else the file's average
     * less its other tracks ([otherBps]), times [quality]'s factor. Null when the source doesn't say
     * and the file can't tell (the encoder's default is used then).
     */
    fun videoBitrate(trackBps: Int, fileBytes: Long, durationUs: Long, otherBps: Int, quality: Quality): Int? {
        val base = when {
            trackBps > 0 -> trackBps.toLong()
            fileBytes > 0 && durationUs > 0 -> fileBytes * 8 * 1_000_000 / durationUs - otherBps
            else -> return null
        }
        if (base <= 0) return null
        return (base * quality.factor).toLong().coerceIn(MIN_VIDEO_BPS.toLong(), Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * The kept segments in output order as clips; neighbours that go on in the same source become
     * one clip. In [keyframeMode] (*No quality loss*) a clip only shrinks, so nothing removed comes
     * back: it starts at the first keyframe inside it, and ends at its last frame, or, when the
     * source has B-frames ([FrameTable.reordered]), right before the last keyframe inside it unless
     * a keyframe follows it anyway. A clip with nothing left is dropped.
     */
    fun clips(cut: Cut, table: (Int) -> FrameTable, keyframeMode: Boolean): List<Clip> {
        val runs = ArrayList<IntArray>() // source, first, last
        for (s in cut.segments) {
            if (s.removed) continue
            val prev = runs.lastOrNull()
            if (prev != null && prev[0] == s.source && s.first == prev[2] + 1) prev[2] = s.last else runs.add(intArrayOf(s.source, s.first, s.last))
        }
        return runs.mapNotNull { (source, first, last) ->
            val t = table(source)
            var a = first
            var b = last
            if (keyframeMode) {
                a = t.keyframeAtOrAfter(first)
                if (t.reordered && last + 1 < t.count && !t.keyframes[last + 1]) b = t.keyframeAtOrBefore(last) - 1
            }
            if (a > b) null else clip(t, source, a, b)
        }
    }

    private fun clip(t: FrameTable, source: Int, a: Int, b: Int) = Clip(source, a, b, t.timeUs(a), t.timeUs(b + 1))

    /** Length of the result. */
    fun durationUs(clips: List<Clip>): Long = clips.sumOf { it.durationUs }
}

/** File names for a save (todo §13.1): `name.cut.ext`, then `name.cut-2.ext`, … next to the source. */
object SaveNames {
    private val CUT_SUFFIX = Regex("""\.cut(-\d+){0,2}$""")

    fun baseOf(name: String): String {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        return base.replace(CUT_SUFFIX, "")
    }

    /** The first free name for a cut of [sourceName] with extension [ext]; [taken] says whether a name exists. */
    fun cutName(sourceName: String, ext: String, taken: (String) -> Boolean): String {
        val base = baseOf(sourceName)
        var n = 1
        while (true) {
            val name = if (n == 1) "$base.cut.$ext" else "$base.cut-$n.$ext"
            if (!taken(name) && !taken("$name.part")) return name
            n++
        }
    }

    /** One file per kept group (todo §13.1, step 6): `name.cut-01.ext`, …, then `name.cut-01-2.ext` when taken. */
    fun partName(sourceName: String, ext: String, index: Int, digits: Int, taken: (String) -> Boolean): String {
        val base = baseOf(sourceName)
        val num = index.toString().padStart(digits, '0')
        var n = 1
        while (true) {
            val name = if (n == 1) "$base.cut-$num.$ext" else "$base.cut-$num-$n.$ext"
            if (!taken(name) && !taken("$name.part")) return name
            n++
        }
    }

    /** Where a restored original goes: its own name, or `name.original.ext`, `name.original-2.ext`, … when taken. */
    fun restoreName(name: String, taken: (String) -> Boolean): String {
        val base = name.substringBeforeLast(".")
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var candidate = name
        var n = 1
        while (taken(candidate)) {
            candidate = "$base." + (if (n == 1) "original" else "original-$n") + ext
            n++
        }
        return candidate
    }
}
