package com.mediacutter.domain

/** What starts a segment: the start of a source, a scene cut, an even division of a long group, or the user. */
enum class BoundaryKind { START, HARD, SOFT, USER }

/** Badge of a segment from the scene detector. */
enum class GroupLabel { NONE, STATIC, BLANK }

/** A frame of a source: [source] is an index into the editor's list of files. */
data class FramePos(val source: Int, val frame: Int)

/** Frames [first]..[last] (inclusive) of [source]. */
data class Segment(
    val source: Int,
    val first: Int,
    val last: Int,
    val removed: Boolean = false,
    val boundary: BoundaryKind = BoundaryKind.START,
    val label: GroupLabel = GroupLabel.NONE,
) {
    init {
        require(first in 0..last) { "bad segment $first..$last" }
    }

    val frames: Int get() = last - first + 1
    operator fun contains(p: FramePos) = p.source == source && p.frame in first..last

    /** [next] goes on right after this one in the same source. */
    fun continuedBy(next: Segment) = next.source == source && next.first == last + 1
}

/**
 * The edit (todo §13.1): segments in output order. Every operation returns a new cut; an
 * operation that doesn't apply returns the same instance, so callers can skip an undo step.
 */
class Cut(val segments: List<Segment>) {
    init {
        require(segments.isNotEmpty())
    }

    val size: Int get() = segments.size
    operator fun get(i: Int) = segments[i]

    /** The segment holding [p], or -1. */
    fun indexOf(p: FramePos): Int = segments.indexOfFirst { p in it }

    /**
     * The segment holding [p] nearest to [hint], or -1: a duplicated block holds the same frames
     * twice, and the hint (the index the position had) tells the copies apart, also after an edit
     * shifted the indices by a few. A negative [hint] gives the first.
     */
    fun indexOf(p: FramePos, hint: Int): Int {
        if (hint < 0) return indexOf(p)
        var best = -1
        for (i in segments.indices) if (p in segments[i] && (best < 0 || kotlin.math.abs(i - hint) < kotlin.math.abs(best - hint))) best = i
        return best
    }

    /** A key per segment that stays with it through edits: its first frame, and which copy of that frame it is. */
    fun keys(): List<String> {
        val seen = HashMap<FramePos, Int>()
        return segments.map { s ->
            val p = FramePos(s.source, s.first)
            val n = seen.merge(p, 1, Int::plus)!!
            "${s.source}:${s.first}:$n"
        }
    }

    val keptFrames: Int get() = segments.sumOf { if (it.removed) 0 else it.frames }
    val sources: Set<Int> get() = segments.mapTo(LinkedHashSet()) { it.source }

    /** Splits the segment holding [p] (the copy nearest [hint]) so that a new segment, a user boundary, starts at [p]. */
    fun split(p: FramePos, hint: Int = -1): Cut {
        val i = indexOf(p, hint)
        if (i < 0 || segments[i].first == p.frame) return this
        val s = segments[i]
        return replace(i, i, listOf(s.copy(last = p.frame - 1), s.copy(first = p.frame, boundary = BoundaryKind.USER)))
    }

    fun setRemoved(i: Int, removed: Boolean): Cut =
        if (i !in segments.indices || segments[i].removed == removed) this else replace(i, i, listOf(segments[i].copy(removed = removed)))

    fun setRemoved(indices: Collection<Int>, removed: Boolean): Cut {
        if (indices.none { it in segments.indices && segments[it].removed != removed }) return this
        return Cut(segments.mapIndexed { i, s -> if (i in indices) s.copy(removed = removed) else s })
    }

    fun toggle(i: Int): Cut = if (i !in segments.indices) this else setRemoved(i, !segments[i].removed)

    /** Removes frames [from]..[to] of [source] (either order), splitting where needed. */
    fun removeRange(source: Int, from: Int, to: Int): Cut {
        val a = minOf(from, to)
        val b = maxOf(from, to)
        val c = split(FramePos(source, a)).split(FramePos(source, b + 1))
        val hit = c.segments.indices.filter { c[it].source == source && c[it].first >= a && c[it].last <= b }
        val out = c.setRemoved(hit, true)
        return if (out.sameAs(this)) this else out
    }

    /** Removes everything before [p] in output order; [p] stays. */
    fun removeBefore(p: FramePos, hint: Int = -1): Cut {
        val i0 = indexOf(p, hint)
        if (i0 < 0) return this
        val c = split(p, i0)
        val i = if (c === this) i0 else i0 + 1
        if (i <= 0) return this
        val out = c.setRemoved((0 until i).toList(), true)
        return if (out.sameAs(this)) this else out
    }

    /** Removes everything after [p] in output order; [p] stays. */
    fun removeAfter(p: FramePos, hint: Int = -1): Cut {
        val i = indexOf(p, hint)
        if (i < 0) return this
        val c = if (p.frame < segments[i].last) split(FramePos(p.source, p.frame + 1), i) else this
        if (i == c.size - 1) return this
        val out = c.setRemoved((i + 1 until c.size).toList(), true)
        return if (out.sameAs(this)) this else out
    }

    /** Whether the boundary before segment [i] can be dragged: its neighbour before goes on in the same source. */
    fun movable(i: Int) = i in 1 until size && segments[i - 1].continuedBy(segments[i])

    /**
     * The frame range the boundary before segment [i] can move in (the new first frame after it):
     * across the neighbours on both sides that go on in the same source, leaving a frame at each end.
     */
    fun boundaryRange(i: Int): IntRange {
        if (!movable(i)) return IntRange.EMPTY
        var lo = i - 1
        while (lo > 0 && segments[lo - 1].continuedBy(segments[lo])) lo--
        var hi = i
        while (hi + 1 < size && segments[hi].continuedBy(segments[hi + 1])) hi++
        return (segments[lo].first + 1)..segments[hi].last
    }

    /**
     * Moves the boundary before segment [i] so that the frames after it start at [newFirst]; it
     * becomes a user boundary. Blocks it passes over join the side it is dragged from.
     */
    fun moveBoundary(i: Int, newFirst: Int): Cut {
        if (!movable(i)) return this
        val f = newFirst.coerceIn(boundaryRange(i))
        val a = segments[i - 1]
        val b = segments[i]
        if (f > b.last) {
            var j = i + 1
            while (segments[j].last < f) j++
            return replace(i - 1, j, listOf(a.copy(last = f - 1), segments[j].copy(first = f, boundary = BoundaryKind.USER)))
        }
        if (f <= a.first) {
            var j = i - 2
            while (segments[j].first >= f) j--
            return replace(j, i, listOf(segments[j].copy(last = f - 1), b.copy(first = f, boundary = BoundaryKind.USER)))
        }
        if (f == b.first && b.boundary == BoundaryKind.USER) return this
        return replace(i - 1, i, listOf(a.copy(last = f - 1), b.copy(first = f, boundary = BoundaryKind.USER)))
    }

    /** Merges segment [i] with the next one when it goes on in the same source; [i]'s state wins. */
    fun mergeWithNext(i: Int): Cut {
        if (!movable(i + 1)) return this
        val a = segments[i]
        val b = segments[i + 1]
        return replace(i, i + 1, listOf(a.copy(last = b.last, label = if (a.label == b.label) a.label else GroupLabel.NONE)))
    }

    /**
     * Splits segment [i] into [n] parts of nearly equal length, with user boundaries. [snap] moves
     * each boundary (to a keyframe); boundaries that land on the segment's start or on each other are dropped.
     */
    fun splitEqual(i: Int, n: Int, snap: (Int) -> Int = { it }): Cut {
        if (i !in segments.indices || n < 2) return this
        val s = segments[i]
        val starts = (1 until n).map { snap(s.first + (it.toLong() * s.frames / n).toInt()) }
            .filter { it in s.first + 1..s.last }.distinct().sorted()
        if (starts.isEmpty()) return this
        val firsts = listOf(s.first) + starts
        val parts = firsts.mapIndexed { k, f ->
            val last = if (k + 1 < firsts.size) firsts[k + 1] - 1 else s.last
            if (k == 0) s.copy(last = last) else s.copy(first = f, last = last, boundary = BoundaryKind.USER)
        }
        return replace(i, i, parts)
    }

    /**
     * Unites each run of neighbouring [indices] whose segments go on in the same source, as
     * [mergeWithNext] does; the first segment of a run keeps its state.
     */
    fun merge(indices: Collection<Int>): Cut {
        val out = ArrayList<Segment>(segments.size)
        for (i in segments.indices) {
            val s = segments[i]
            val prev = out.lastOrNull()
            if (prev != null && i in indices && i - 1 in indices && movable(i)) {
                out[out.size - 1] = prev.copy(last = s.last, label = if (prev.label == s.label) prev.label else GroupLabel.NONE)
            } else {
                out.add(s)
            }
        }
        return if (out.size == segments.size) this else Cut(out)
    }

    /** Segment [i] and its copies: segments of the same frames. */
    private fun copiesOf(i: Int): List<Int> {
        val s = segments[i]
        return segments.indices.filter { segments[it].source == s.source && segments[it].first == s.first && segments[it].last == s.last }
    }

    /**
     * How far [refit] can move segment [i]: the lowest first and highest last frame that leave a
     * frame to each neighbour going on in the source, of [i] and of its copies. No such neighbour
     * after gives [Int.MAX_VALUE].
     */
    fun refitBounds(i: Int): Pair<Int, Int> {
        var lo = 0
        var hi = Int.MAX_VALUE
        for (j in copiesOf(i)) {
            if (movable(j)) lo = maxOf(lo, segments[j - 1].first + 1)
            if (movable(j + 1)) hi = minOf(hi, segments[j + 1].last - 1)
        }
        return lo to hi
    }

    /**
     * Gives segment [i] and its copies frames [first]..[last]; neighbours going on in the source
     * give or take the frames, so nothing is lost or shown twice. The moved boundaries are the user's.
     */
    fun refit(i: Int, first: Int, last: Int): Cut {
        if (i !in segments.indices || first > last) return this
        val (lo, hi) = refitBounds(i)
        val s = segments[i]
        if (first < lo || last > hi || (first == s.first && last == s.last)) return this
        val l = segments.toMutableList()
        for (j in copiesOf(i)) {
            val before = movable(j)
            if (before) l[j - 1] = l[j - 1].copy(last = first - 1)
            if (movable(j + 1)) l[j + 1] = l[j + 1].copy(first = last + 1, boundary = BoundaryKind.USER)
            l[j] = l[j].copy(first = first, last = last, boundary = if (before) BoundaryKind.USER else l[j].boundary)
        }
        return Cut(l)
    }

    /** [times] copies of segment [i] right after it, each starting with a user boundary. */
    fun duplicate(i: Int, times: Int = 1): Cut =
        if (i !in segments.indices || times < 1) this
        else replace(i, i, listOf(segments[i]) + List(times) { segments[i].copy(boundary = BoundaryKind.USER) })

    /** Moves segment [from] to position [to] (an index in the result). */
    fun move(from: Int, to: Int): Cut {
        if (from !in segments.indices || to !in segments.indices || from == to) return this
        val l = segments.toMutableList()
        l.add(to, l.removeAt(from))
        return Cut(l)
    }

    /** Appends all frames of another source as one segment. */
    fun append(source: Int, frames: Int): Cut =
        if (frames <= 0) this else Cut(segments + Segment(source, 0, frames - 1, boundary = BoundaryKind.START))

    /**
     * The block playback goes on with after block [i]: the next one in output order, skipping
     * removed blocks when [skipRemoved] (*Play result*); -1 at the end.
     */
    fun nextPlayed(i: Int, skipRemoved: Boolean): Int {
        var j = i + 1
        while (j < size && skipRemoved && segments[j].removed) j++
        return if (j < size) j else -1
    }

    /** The first block *Play result* shows from [i] on (itself when kept); -1 when none is left. */
    fun keptFrom(i: Int): Int = if (i in segments.indices && !segments[i].removed) i else nextPlayed(i, true)

    /** Removes every segment with [label]. */
    fun removeAll(label: GroupLabel): Cut = setRemoved(segments.indices.filter { segments[it].label == label }, true)

    /**
     * Applies scene groups of [source] (todo §13.1, rule 6): runs of segments that the user hasn't
     * separated are joined, then split at the groups' boundaries again. A boundary stays when it is
     * the user's, when the segments on both sides differ in removed state, or when they don't go on
     * in the source (reordered or another file). Groups need not cover the whole source; frames
     * from [analysed] on get no label.
     */
    fun regroup(source: Int, groups: List<SceneGroup>, analysed: Int): Cut {
        val pieces = ArrayList<Segment>()
        for (s in segments) {
            val prev = pieces.lastOrNull()
            if (prev != null && s.source == source && prev.continuedBy(s) && prev.removed == s.removed &&
                s.boundary != BoundaryKind.USER && s.boundary != BoundaryKind.START
            ) {
                pieces[pieces.size - 1] = prev.copy(last = s.last)
            } else {
                pieces.add(s)
            }
        }
        val starts = groups.filter { it.first > 0 }
        val out = ArrayList<Segment>()
        for (p in pieces) {
            if (p.source != source) {
                out.add(p)
                continue
            }
            var first = p.first
            var kind = p.boundary
            for (g in starts) {
                if (g.first <= first || g.first > p.last) continue
                out.add(p.copy(first = first, last = g.first - 1, boundary = kind, label = labelOf(groups, first, g.first - 1, analysed)))
                first = g.first
                kind = g.kind
            }
            out.add(p.copy(first = first, boundary = kind, label = labelOf(groups, first, p.last, analysed)))
        }
        val c = Cut(out)
        return if (c.sameAs(this)) this else c
    }

    private fun labelOf(groups: List<SceneGroup>, first: Int, last: Int, analysed: Int): GroupLabel {
        val mid = (first + last) / 2
        if (mid >= analysed) return GroupLabel.NONE
        return groups.firstOrNull { mid in it.first..it.last }?.label ?: GroupLabel.NONE
    }

    private fun replace(from: Int, to: Int, with: List<Segment>): Cut {
        val l = ArrayList<Segment>(segments.size + with.size)
        l.addAll(segments.subList(0, from))
        l.addAll(with)
        l.addAll(segments.subList(to + 1, segments.size))
        return Cut(l)
    }

    fun sameAs(other: Cut) = segments == other.segments

    override fun equals(other: Any?) = other is Cut && sameAs(other)
    override fun hashCode() = segments.hashCode()
    override fun toString() = segments.joinToString(" ") { "${it.source}:${it.first}-${it.last}${if (it.removed) "x" else ""}" }

    companion object {
        /** A new cut: every frame of [source] in one segment. */
        fun whole(source: Int, frames: Int) = Cut(listOf(Segment(source, 0, frames - 1)))
    }
}

/**
 * The draft text of a cut (todo §13.1): one line per segment,
 * `source first last removed boundary label`. [decode] returns null for anything it can't read.
 */
object CutCodec {
    fun encode(cut: Cut): String = buildString {
        append("cut 1\n")
        for (s in cut.segments) {
            append(s.source).append(' ').append(s.first).append(' ').append(s.last).append(' ')
            append(if (s.removed) 1 else 0).append(' ').append(s.boundary.name).append(' ').append(s.label.name).append('\n')
        }
    }

    fun decode(text: String): Cut? = try {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.firstOrNull() != "cut 1") {
            null
        } else {
            val segs = lines.drop(1).map { l ->
                val p = l.trim().split(' ')
                Segment(p[0].toInt(), p[1].toInt(), p[2].toInt(), p[3] == "1", BoundaryKind.valueOf(p[4]), GroupLabel.valueOf(p[5]))
            }
            if (segs.isEmpty()) null else Cut(segs)
        }
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: IndexOutOfBoundsException) {
        null
    }

    /** Whether [cut] fits sources with [frames] frames each (a draft for another version of the file doesn't). */
    fun fits(cut: Cut, frames: (Int) -> Int?): Boolean = cut.segments.all { s ->
        val n = frames(s.source)
        n != null && s.last < n
    }
}
