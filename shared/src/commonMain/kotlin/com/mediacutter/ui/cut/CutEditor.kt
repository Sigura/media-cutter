package com.mediacutter.ui.cut

import com.mediacutter.data.fs.uptimeMillis
import com.mediacutter.data.fs.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mediacutter.data.CutSettings
import com.mediacutter.data.SaveMode
import com.mediacutter.data.fs.Drafts
import com.mediacutter.data.fs.SourceKey
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.media.Opened
import com.mediacutter.data.media.Source
import com.mediacutter.data.media.Sources
import com.mediacutter.data.meta.MetaStore
import com.mediacutter.data.save.SaveRequest
import com.mediacutter.domain.BoundaryKind
import com.mediacutter.domain.Cut
import com.mediacutter.domain.DatasetClips
import com.mediacutter.domain.CutCodec
import com.mediacutter.domain.EditHistory
import com.mediacutter.domain.ExportPlan
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.FrameTable
import com.mediacutter.domain.GroupLabel
import com.mediacutter.domain.LoopFit
import com.mediacutter.domain.SceneGroup
import com.mediacutter.domain.SceneParams
import com.mediacutter.domain.Scenes
import com.mediacutter.domain.Segment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** *Best loop* searching ([running]) or its outcome, for the screen's dialog. */
data class LoopFitState(val running: Boolean, val text: String)

/** *Best loop* looks this far from each border; in *No quality loss*, at this many keyframes per border. */
private const val LOOP_REACH_US = 1_000_000L
private const val LOOP_MAX_FRAMES = 60
private const val LOOP_KEYFRAMES = 5

/** Analysis of one source: how far it got, and whether it waits for *Find scenes*. */
data class AnalysisState(val running: Boolean = false, val waiting: Boolean = false, val failed: String? = null)

/**
 * The cut editor's state (todo §13.1): the cut with undo, the current frame, the selected block,
 * marks, scene groups and analysis, and the draft. Operations run on the main thread and are
 * cheap (a cut has tens or hundreds of segments); decoding runs in [scope] off the main thread.
 */
@Stable
class CutEditor(
    private val scope: CoroutineScope,
    private val meta: MetaStore,
    private val drafts: Drafts,
    first: Source,
    firstTable: FrameTable,
    settings: CutSettings,
    private val onSettings: ((CutSettings) -> CutSettings) -> Unit,
    /** A single-file draft of [first], read on IO before the editor is built. */
    draft: Drafts.Draft? = null,
    /**
     * [first] is a cache copy of a file the app can't reach by path: no draft (it could never
     * reopen), no *Replace original*, and the cut is saved to [saveDir] in shared storage.
     */
    val isCopy: Boolean = false,
    /** For a copy: the path of its original when it is known but closed to this app (no all-files access). */
    val originalPath: String? = null,
    /** Where cuts are saved: next to the first source, or the shared folder for a copy. */
    val saveDir: File = first.file.absoluteFile.parentFile ?: File("/"),
) {
    val sources = mutableStateListOf(first)
    val tables = mutableStateListOf(firstTable)
    private val groups = mutableListOf<List<SceneGroup>>(emptyList())
    val analysis = mutableStateListOf(AnalysisState())
    private val analysisJobs = mutableListOf<Job?>(null)

    var settings by mutableStateOf(settings)
        private set
    var cut by mutableStateOf(Cut.whole(0, firstTable.count))
        private set
    private val history = EditHistory<Cut>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** The frame under the playhead. */
    var current by mutableStateOf(FramePos(0, 0))
        private set

    /** The block [current] was last placed in: which copy, when a block is duplicated. */
    private var currentHint by mutableStateOf(-1)

    /** A frame inside the selected block, so the selection survives splits and merges; null = none. */
    var selectedAt by mutableStateOf<FramePos?>(null)
        private set
    private var selectedHint by mutableStateOf(-1)
    var markIn by mutableStateOf<FramePos?>(null)
        private set
    var markOut by mutableStateOf<FramePos?>(null)
        private set

    /** Bumped when the cut or a table changes, so derived values are recomputed. */
    var version by mutableStateOf(0)
        private set

    val isVideo: Boolean get() = sources[0] is Source.Video

    /** *No quality loss* edits a video only at keyframes (todo §13.1). */
    val keyframeMode: Boolean get() = isVideo && settings.saveMode == SaveMode.KEYFRAMES

    val selected: Int get() = selectedAt?.let { cut.indexOf(it, selectedHint) } ?: -1
    val currentIndex: Int get() = cut.indexOf(current, currentHint).coerceAtLeast(0)

    fun table(source: Int): FrameTable = tables[source]

    // ------------------------------------------------------------------ edits

    private fun apply(next: Cut, group: String? = null) {
        if (next === cut) return
        history.record(cut, uptimeMillis(), group)
        replaceCut(next)
    }

    private fun replaceCut(next: Cut) {
        cut = next
        canUndo = history.canUndo
        canRedo = history.canRedo
        version++
        scheduleDraft()
    }

    private fun snap(p: FramePos): FramePos = if (keyframeMode) FramePos(p.source, table(p.source).nearestKeyframe(p.frame)) else p

    fun split() = apply(cut.split(snap(current), currentIndex))

    /** *Remove* / *Restore*: the selected block, or the one under the playhead. */
    fun toggleSelected() {
        val i = selected.takeIf { it >= 0 } ?: currentIndex
        apply(cut.toggle(i))
        select(i.coerceAtMost(cut.size - 1))
    }

    fun toggle(i: Int) {
        if (i !in 0 until cut.size) return
        apply(cut.toggle(i))
    }

    fun setRemoved(indices: Collection<Int>, removed: Boolean) = apply(cut.setRemoved(indices, removed))

    fun removeBefore() = apply(cut.removeBefore(snap(current), currentIndex))
    fun removeAfter() = apply(cut.removeAfter(current, currentIndex))

    fun mark(isIn: Boolean) {
        if (isIn) markIn = current else markOut = current
    }

    /** Removes the frames between the marks (same source); clears them. */
    fun removeRange(): Boolean {
        val a = markIn ?: return false
        val b = markOut ?: return false
        if (a.source != b.source) return false
        val t = table(a.source)
        // No quality loss widens the range to where the copied streams can cut, as the save will.
        val from = if (keyframeMode && t.reordered) t.keyframeAtOrBefore(a.frame) else a.frame
        val to = if (keyframeMode) t.keyframeAtOrAfter(b.frame + 1) - 1 else b.frame
        if (to < from) return false
        apply(cut.removeRange(a.source, from, to))
        markIn = null
        markOut = null
        return true
    }

    fun mergeWithNext() {
        val i = selected.takeIf { it >= 0 } ?: currentIndex
        apply(cut.mergeWithNext(i))
    }

    fun removeAll(label: GroupLabel) = apply(cut.removeAll(label))

    /** Splits each of the blocks [indices] into [n] equal parts, at keyframes in *No quality loss*; one undo step. */
    fun splitEqual(indices: Collection<Int>, n: Int) {
        var c = cut
        // From the last, so a split doesn't shift the indices still to come.
        for (i in indices.sortedDescending()) {
            if (i !in c.segments.indices) continue
            val t = table(c[i].source)
            c = c.splitEqual(i, n) { if (keyframeMode) t.nearestKeyframe(it) else it }
        }
        apply(c)
    }

    /** Unites the runs of neighbouring blocks among [indices] that go on in the same file. */
    fun merge(indices: Collection<Int>) = apply(cut.merge(indices))

    /**
     * Drags the edge before block [i] of [base], the cut when the drag began, to [frame]; one undo
     * step per drag ([dragId]). Blocks the edge passed over come back when it is dragged back.
     * The edge stays under the finger; [endBoundaryDrag] puts it on a keyframe in *No quality loss*.
     */
    fun moveBoundary(base: Cut, i: Int, frame: Int, dragId: Int) = apply(base.moveBoundary(i, frame), group = "edge$dragId")

    fun endBoundaryDrag(base: Cut, i: Int, frame: Int, dragId: Int) {
        if (!keyframeMode) return
        val next = base.moveBoundary(i, table(base[i].source).nearestKeyframe(frame))
        if (!next.sameAs(cut)) apply(next, group = "edge$dragId")
    }

    fun move(from: Int, to: Int) = apply(cut.move(from, to))

    /** Moves the selected block (or the one under the playhead) [by] places; the selection follows it. */
    fun moveSelected(by: Int) {
        val i = selected.takeIf { it >= 0 } ?: currentIndex
        move(i, i + by)
        select((i + by).coerceIn(0, cut.size - 1))
    }

    /** Puts [times] copies of the selected block (or the one under the playhead) right after it and selects the last. */
    fun duplicateSelected(times: Int = 1) {
        val i = selected.takeIf { it >= 0 } ?: currentIndex
        apply(cut.duplicate(i, times))
        select(i + times)
    }

    /** *Duplicate…* asks how many copies; the screen shows the dialog while this is set. */
    var duplicating by mutableStateOf(false)

    /** *Best loop*: searching or its outcome; null when the dialog is closed. */
    var loopFit by mutableStateOf<LoopFitState?>(null)
        private set
    private var loopFitJob: Job? = null

    /**
     * *Best loop* for the selected block (or the one under the playhead): moves its borders, and its
     * copies', within about a second to where the jump from its end back to its start is smallest
     * In *No quality loss* both borders stay on keyframes.
     */
    fun bestLoop() {
        val i = selected.takeIf { it >= 0 } ?: currentIndex
        val before = cut
        val s = before[i]
        val src = sources[s.source]
        val t = table(s.source)
        val (lo, hiBound) = before.refitBounds(i)
        val hi = minOf(hiBound, t.count - 1)
        val kf = keyframeMode
        val firsts: List<Int>
        val lasts: List<Int>
        if (kf) {
            firsts = (lo..hi).filter { t.keyframes[it] }.sortedBy { kotlin.math.abs(it - s.first) }.take(LOOP_KEYFRAMES)
            lasts = (lo..hi).filter { it == t.count - 1 || t.keyframes[it + 1] }.sortedBy { kotlin.math.abs(it - s.last) }.take(LOOP_KEYFRAMES)
        } else {
            val reach = (t.count * LOOP_REACH_US.toDouble() / t.endUs.coerceAtLeast(1)).toInt().coerceIn(2, LOOP_MAX_FRAMES)
            firsts = (s.first - reach..s.first + reach).filter { it in lo..hi }
            lasts = (s.last - reach..s.last + reach).filter { it in lo..hi }
        }
        loopFitJob?.cancel()
        if (firsts.isEmpty() || lasts.isEmpty()) {
            loopFit = LoopFitState(false, "No borders nearby can move.")
            return
        }
        val minFrames = (s.frames / 2).coerceAtLeast(1)
        val r = LoopFit.REACH
        // Frames around the candidate starts, and around the frames after the candidate ends.
        val spans = listOf(firsts.min() - r..firsts.max() + r, lasts.min() + 1 - r..lasts.max() + 1 + r)
            .map { it.first.coerceAtLeast(0)..it.last.coerceAtMost(t.count - 1) }
            .sortedBy { it.first }
            .fold(listOf<IntRange>()) { acc, x ->
                val p = acc.lastOrNull()
                if (p != null && x.first <= p.last + 1) acc.dropLast(1) + listOf(p.first..maxOf(p.last, x.last)) else acc + listOf(x)
            }
        loopFit = LoopFitState(true, "Finding the best loop…")
        loopFitJob = scope.launch {
            val job = coroutineContext[Job]
            // A search cancelled by a newer one leaves the dialog to it.
            fun show(state: LoopFitState?) {
                if (loopFitJob === job) loopFit = state
            }
            try {
                val fit = withContext(Dispatchers.Default) {
                    val greys = HashMap<Int, ByteArray>()
                    for (span in spans) {
                        Sources.greys(src, t, span.first, span.last + 1, isCancelled = { job?.isActive != true }) { f, g -> greys[f] = g.copyOf() }
                    }
                    LoopFit.best(s.first, s.last, firsts, lasts, minFrames) { greys[it] }
                }
                show(LoopFitState(false, loopFitText(before, i, s, fit)))
            } catch (e: InterruptedException) {
                show(null)
            } catch (e: IOException) {
                Log.w(TAG, "Best loop of ${src.path} stopped", e)
                show(LoopFitState(false, "Can't decode the frames: ${e.message}"))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Best loop of ${src.path} stopped", e)
                show(LoopFitState(false, "The decoder stopped: ${e.message}"))
            }
        }
    }

    private fun loopFitText(before: Cut, i: Int, s: Segment, fit: LoopFit.Fit?): String {
        if (cut !== before) return "The cut changed while searching; try again."
        if (fit == null) return "No borders nearby leave the block at least half its length."
        val diff = "Seam difference ${"%.1f".format(fit.was)} → ${"%.1f".format(fit.cost)} (mean grey, 0–255)."
        if (fit.first == s.first && fit.last == s.last) return "The borders already loop best. $diff"
        apply(cut.refit(i, fit.first, fit.last))
        select(i)
        fun moved(d: Int) = if (d == 0) "stays" else "moves ${if (d > 0) "+" else "−"}${kotlin.math.abs(d)} frames"
        return "Start ${moved(fit.first - s.first)}, end ${moved(fit.last - s.last)}. $diff Undo puts them back."
    }

    fun closeLoopFit() {
        loopFitJob?.cancel()
        loopFitJob = null
        loopFit = null
    }

    fun undo() {
        val v = history.undo(cut) ?: return
        replaceCut(v)
    }

    fun redo() {
        val v = history.redo(cut) ?: return
        replaceCut(v)
    }

    // ------------------------------------------------------------------ position

    fun select(i: Int?) {
        selectedAt = i?.takeIf { it in 0 until cut.size }?.let { FramePos(cut[it].source, cut[it].first) }
        selectedHint = i ?: -1
    }

    /** Moves the playhead to [p]; [block] says which copy when the cut holds [p] more than once. */
    fun seek(p: FramePos, block: Int = -1) {
        val t = tables.getOrNull(p.source) ?: return
        val q = FramePos(p.source, p.frame.coerceIn(0, t.count - 1))
        if (block >= 0) currentHint = block
        if (q != current) {
            current = q
            scheduleDraft()
        }
    }

    /** [n] frames along the cut's order (across blocks), clamped to its ends. */
    fun step(n: Int) {
        var i = currentIndex
        var f = current.frame + n
        while (true) {
            val s = cut[i]
            when {
                f < s.first && i > 0 -> {
                    f = cut[i - 1].last - (s.first - f - 1)
                    i--
                }
                f > s.last && i < cut.size - 1 -> {
                    f = cut[i + 1].first + (f - s.last - 1)
                    i++
                }
                else -> {
                    seek(FramePos(s.source, f.coerceIn(s.first, s.last)), i)
                    return
                }
            }
        }
    }

    /** About [seconds] along the cut (Shift + arrows). */
    fun stepTime(seconds: Double) = step((seconds * table(current.source).fps).toInt().coerceAtLeast(1) * if (seconds < 0) -1 else 1)

    /** The start of the next block (or the previous one; the current block's start first). */
    fun jumpBoundary(forward: Boolean) {
        val i = currentIndex
        val s = cut[i]
        val target = when {
            forward -> if (i + 1 < cut.size) i + 1 else -1
            current.frame > s.first -> i
            else -> i - 1
        }
        if (target < 0) return
        seek(FramePos(cut[target].source, cut[target].first), target)
    }

    fun home() = seek(FramePos(cut[0].source, cut[0].first), 0)
    fun end() = cut[cut.size - 1].let { seek(FramePos(it.source, it.last), cut.size - 1) }

    // ------------------------------------------------------------------ lengths

    val sourceDurationUs: Long get() = tables.sumOf { it.endUs }

    fun resultDurationUs(): Long = ExportPlan.durationUs(ExportPlan.clips(cut, ::table, keyframeMode))

    /** Time of [p] in its own source. */
    fun timeUs(p: FramePos): Long = table(p.source).timeUs(p.frame)

    fun segmentDurationUs(s: Segment): Long = table(s.source).spanUs(s.first, s.last)

    /** The cut as it is now, for a save that runs on after further edits. */
    fun saveRequest(replaceOriginal: Boolean, withoutSound: Boolean = false, smoothSeams: Boolean = false) = SaveRequest(
        sources.map { it.file }, tables.toList(), sources.map { (it as? Source.Animated)?.info }, cut, keyframeMode,
        replaceOriginal && !isCopy, saveDir, videoBitrate = videoBitrate(), hasSound = hasSound, withoutSound = withoutSound,
        smoothSeams = smoothSeams,
    )

    /** A video source with a sound track. */
    val hasSound: Boolean get() = sources.any { (it as? Source.Video)?.info?.hasAudio == true }

    /** The bitrate an *Exact* save asks the encoder for: from the first source and the *Quality* setting. */
    fun videoBitrate(): Int? {
        val v = sources[0] as? Source.Video ?: return null
        return ExportPlan.videoBitrate(v.info.bitrate, v.size, tables[0].endUs, v.info.otherBitrate, settings.quality)
    }

    // ------------------------------------------------------------------ scenes

    fun params() = SceneParams(settings.sensitivity, settings.limitSec, settings.minSec)

    fun updateSettings(f: (CutSettings) -> CutSettings) {
        val old = settings
        settings = f(settings)
        onSettings(f)
        if (old.sensitivity != settings.sensitivity || old.limitSec != settings.limitSec || old.minSec != settings.minSec) {
            for (s in sources.indices) regroup(s)
        }
        if (old.saveMode != settings.saveMode || old.quality != settings.quality) version++
    }

    /** *Auto* needs the analysis of at least part of a source. */
    val canAuto: Boolean get() = tables.any { it.analysed > 0 }

    /** Sets Longest and Shortest group from the open files' hard-cut groups ([Scenes.auto]); how many there were, or -1 for no analysis. */
    fun autoGroups(): Int {
        val off = SceneParams(settings.sensitivity, limitSec = 0.0, minSec = 0.0)
        val shots = ArrayList<Double>()
        var totalUs = 0L
        for (t in tables) {
            if (t.analysed == 0) continue
            totalUs += t.timeUs(t.analysed) - t.timeUs(0)
            for (g in Scenes.detect(t, off)) if (g.label == GroupLabel.NONE) shots.add(t.spanUs(g.first, g.last) / 1e6)
        }
        if (totalUs <= 0) return -1
        val (longest, shortest) = Scenes.auto(shots, totalUs / 1e6)
        updateSettings { it.copy(limitSec = longest, minSec = shortest) }
        return shots.size
    }

    /** The cut [datasetClips] made, until it is edited. */
    private var datasetCut by mutableStateOf<Cut?>(null)
    val isDatasetCut: Boolean get() = datasetCut != null && datasetCut === cut

    /** *Dataset clips* needs every file analysed to the end. */
    val canDatasetClips: Boolean get() = tables.all { it.complete }

    /**
     * Replaces the cut with the dataset windows of every file ([DatasetClips]). Applying again
     * soon after (new frames or count per file) stays one undo step.
     */
    fun datasetClips() {
        if (!canDatasetClips) return
        val off = SceneParams(settings.sensitivity, limitSec = 0.0, minSec = 0.0)
        val windowUs = DatasetClips.windowUs(settings.clipFrames)
        val windows = tables.map { t -> DatasetClips.windows(t.diff, Scenes.detect(t, off), windowUs, settings.clipsPerFile, t::timeUs) }
        apply(DatasetClips.cut(tables.map { it.count }, windows), group = "dataset")
        datasetCut = cut
        select(null)
    }

    private fun regroup(source: Int) {
        val t = tables[source]
        if (t.analysed == 0) return
        val g = Scenes.detect(t, params())
        groups[source] = g
        val f = { c: Cut -> c.regroup(source, g, t.analysed) }
        history.mapAll(f)
        val next = f(cut)
        if (next !== cut) {
            cut = next
            version++
            scheduleDraft()
        }
    }

    /** Scene boundaries of [source] (group starts after the first), for snapping. */
    fun sceneStarts(source: Int): List<Int> = groups.getOrNull(source)?.drop(1)?.map { it.first } ?: emptyList()

    /** *Find scenes*: analyses every source that isn't done. */
    fun findScenes() {
        for (s in sources.indices) if (!tables[s].complete) startAnalysis(s, auto = false)
    }

    private fun startAnalysis(source: Int, auto: Boolean) {
        val src = sources[source]
        val t = tables[source]
        if (t.complete) {
            regroup(source)
            return
        }
        if (auto && src is Source.Video && t.endUs > Sources.AUTO_ANALYSIS_MAX_US) {
            analysis[source] = AnalysisState(waiting = true)
            if (t.analysed > 0) regroup(source)
            return
        }
        if (analysisJobs[source]?.isActive == true) return
        analysis[source] = AnalysisState(running = true)
        analysisJobs[source] = scope.launch {
            val job = coroutineContext[Job]
            try {
                withContext(Dispatchers.Default) {
                    Sources.analyse(
                        src, t, t.analysed, meta, isCancelled = { job?.isActive != true },
                        update = { nt -> scope.launch { onTable(source, nt) } },
                        thumb = { i, canvas, w, h -> onAnimFrame?.invoke(source, i, canvas, w, h) },
                    )
                }
                analysis[source] = AnalysisState()
            } catch (e: InterruptedException) {
                analysis[source] = AnalysisState()
            } catch (e: IOException) {
                Log.w(TAG, "Analysis of ${src.path} stopped", e)
                analysis[source] = AnalysisState(failed = e.message ?: "can't decode")
            } catch (e: IllegalStateException) {
                // MediaCodec errors (a decoder that gives up) are IllegalStateException / CodecException.
                Log.w(TAG, "Analysis of ${src.path} stopped", e)
                analysis[source] = AnalysisState(failed = e.message ?: "decoder error")
            }
        }
    }

    /** Animation frames decoded by the analysis, for the filmstrip (set by the screen). */
    var onAnimFrame: ((source: Int, index: Int, canvas: IntArray, w: Int, h: Int) -> Unit)? = null

    private fun onTable(source: Int, t: FrameTable) {
        if (source >= tables.size || t.analysed < tables[source].analysed) return
        tables[source] = t
        regroup(source)
        version++
    }

    val analysing: Boolean get() = analysis.any { it.running }
    val analysedFraction: Float get() = tables.sumOf { it.analysed }.toFloat() / tables.sumOf { it.count }.coerceAtLeast(1)

    // ------------------------------------------------------------------ more files

    /** Appends another file (todo §13.1, step 6) as a new source at the end of the cut. */
    fun append(src: Source, t: FrameTable) {
        sources.add(src)
        tables.add(t)
        groups.add(emptyList())
        analysis.add(AnalysisState())
        analysisJobs.add(null)
        apply(cut.append(sources.size - 1, t.count))
        startAnalysis(sources.size - 1, auto = true)
    }

    /** Why [o] can't be [append]ed: a file that doesn't open, another kind, or another animation format. Null when it can. */
    fun appendRefusal(o: Opened): String? {
        val first = sources.first()
        return when {
            o is Opened.Unsupported -> o.message
            o is Opened.Ok && (o.source is Source.Video) != isVideo -> "Only videos can be joined with videos, and animations with animations"
            o is Opened.Ok && first is Source.Animated && (o.source as Source.Animated).info.kind != first.info.kind ->
                "An animation can only be joined with one of the same format"
            else -> null
        }
    }

    // ------------------------------------------------------------------ draft

    private var draftJob: Job? = null

    private fun scheduleDraft() {
        if (isCopy) return
        draftJob?.cancel()
        draftJob = scope.launch {
            delay(800)
            saveDraftNow()
        }
    }

    fun keys(): List<SourceKey> = sources.map { SourceKey(it.path, it.size, it.mtime) }

    /** Saves the draft at once (on pause), or removes it when nothing is edited. */
    fun saveDraftNow(): Job {
        if (isCopy) return Job().apply { complete() }
        val keys = keys()
        val c = cut
        val p = current
        // Scene boundaries alone are no edit: they come back from the cache.
        val edited = sources.size > 1 || c.segments.any { it.removed || it.boundary == BoundaryKind.USER } ||
            c.segments.zipWithNext().any { (a, b) -> !a.continuedBy(b) }
        return scope.launch(Dispatchers.IO) {
            if (edited) {
                drafts.put(Drafts.Draft(keys, CutCodec.encode(c), p.source, p.frame, System.currentTimeMillis()))
            } else {
                drafts.remove(keys[0])
            }
        }
    }

    /** Stores this cut as the draft of [file], which has the same content as the one edited: the original of a copy. */
    fun draftFor(file: File): Job {
        val c = cut
        val p = current
        return scope.launch(Dispatchers.IO) {
            drafts.put(Drafts.Draft(listOf(SourceKey.of(file)), CutCodec.encode(c), p.source, p.frame, System.currentTimeMillis()))
        }
    }

    /** Called after a save that consumed the edit: the draft goes. */
    fun dropDraft(): Job {
        if (isCopy) return Job().apply { complete() }
        draftJob?.cancel()
        val k = keys()[0]
        return scope.launch(Dispatchers.IO) { drafts.remove(k) }
    }

    /** Restores a draft whose files are all open and unchanged (multi-file drafts once all files are appended). */
    fun restore(d: Drafts.Draft) {
        val c = CutCodec.decode(d.cut) ?: return
        if (!CutCodec.fits(c) { tables.getOrNull(it)?.count }) return
        cut = c
        current = FramePos(d.source.coerceIn(0, sources.size - 1), d.frame)
        version++
    }

    fun close() {
        analysisJobs.forEach { it?.cancel() }
    }

    // Last, so every property above is initialised before analysis can call back.
    init {
        if (draft != null && draft.sources.size == 1) restore(draft)
        startAnalysis(0, auto = true)
    }
}
