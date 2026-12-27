package com.mediacutter.ui

import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mediacutter.MediaCutterApp
import com.mediacutter.data.UiMessage
import com.mediacutter.data.fs.Drafts
import com.mediacutter.data.fs.Paths
import com.mediacutter.data.fs.SourceKey
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.media.CombineProbe
import com.mediacutter.data.media.Opened
import com.mediacutter.data.media.Probed
import com.mediacutter.data.media.Source
import com.mediacutter.data.media.Sources
import com.mediacutter.data.media.VideoFrames
import com.mediacutter.domain.Combine
import com.mediacutter.domain.CombineAnalysis
import com.mediacutter.domain.CombineKind
import com.mediacutter.domain.Layout
import com.mediacutter.ui.combine.CombineSession
import com.mediacutter.ui.cut.CutEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

sealed interface Screen {
    data object Home : Screen
    data class Opening(val name: String, val progress: Float, val copying: Boolean = false) : Screen
    class Editing(val editor: CutEditor) : Screen
    class Combining(val session: CombineSession) : Screen
}

/**
 * Navigation and the file being edited. Lives in the application, so the editor survives the
 * activity (it is not recreated on configuration changes anyway, as in Media Viewer).
 */
@Stable
class AppState(private val app: MediaCutterApp) {
    var screen by mutableStateOf<Screen>(Screen.Home)
        private set

    /** The settings screen, over home or the editor. */
    var settingsOpen by mutableStateOf(false)
    var drafts by mutableStateOf<List<Drafts.Draft>>(emptyList())
        private set
    private var openJob: Job? = null

    /** Reloads the home screen's cuts in progress once [after] (a draft being written) is done. */
    fun refreshDrafts(after: Job? = null) {
        app.appScope.launch {
            after?.join()
            drafts = withContext(Dispatchers.IO) { app.drafts.all().filter { File(it.sources[0].path).isFile } }
        }
    }

    /** Forgets a cut in progress; the message offers it back. */
    fun removeDraft(d: Drafts.Draft) {
        refreshDrafts(app.appScope.launch(Dispatchers.IO) { app.drafts.remove(d.sources[0]) })
        app.messages.show(
            UiMessage("Removed ${File(d.sources[0].path).name} from cuts in progress", actionLabel = "Undo", onAction = {
                refreshDrafts(app.appScope.launch(Dispatchers.IO) { app.drafts.put(d) })
            }),
        )
    }

    /** Opens [path] in the editor; a file that can't be edited says why and stays on the home screen. */
    fun open(path: String, afterOpen: (() -> Unit)? = null, onFail: ((String) -> Unit)? = null) =
        startOpen(File(path).name, path = path, copyOf = null, afterOpen, onFail)

    /**
     * Opens a file the app can't reach by path: it is copied to the cache first (with progress and
     * Stop), and the cut is saved to shared storage. The copy is deleted when the editor closes.
     */
    fun openCopy(uri: Uri, afterOpen: (() -> Unit)? = null, onFail: ((String) -> Unit)? = null) =
        startOpen("…", path = null, copyOf = uri, afterOpen, onFail)

    /**
     * [afterOpen] runs once the editor shows the file (shared files appended to it); [onFail] gets
     * why it can't be edited instead of the message at the bottom.
     */
    private fun startOpen(name: String, path: String?, copyOf: Uri?, afterOpen: (() -> Unit)?, onFail: ((String) -> Unit)?) {
        val fail = { text: String -> if (onFail != null) onFail(text) else app.messages.show(text) }
        openJob?.cancel()
        closeEditor()
        closeCombine()
        screen = Screen.Opening(name, 0f, copying = copyOf != null)
        openJob = app.appScope.launch {
            val job = coroutineContext[Job]
            val cancelled = { job?.isActive != true }
            var shown = name
            val report = { p: Float ->
                app.appScope.launch { (screen as? Screen.Opening)?.let { screen = it.copy(name = shown, progress = p) } }
                Unit
            }
            var copy: File? = null
            val (opened, draft) = try {
                withContext(Dispatchers.IO) {
                    val file = if (copyOf != null) {
                        Paths.nameAndSize(app, copyOf).first?.let { shown = it }
                        report(0f)
                        Paths.copyToCache(app, copyOf, cancelled, report).also { copy = it }
                    } else {
                        File(path!!)
                    }
                    app.appScope.launch { (screen as? Screen.Opening)?.let { screen = it.copy(name = file.name, progress = 0f, copying = false) } }
                    val o = Sources.open(file, app.meta, ::VideoFrames, isCancelled = cancelled, progress = report)
                    o to if (copy == null) (o as? Opened.Ok)?.let { app.drafts.get(SourceKey(file.path, it.source.size, it.source.mtime)) } else null
                }
            } catch (e: InterruptedException) {
                dropCopy(copy)
                screen = Screen.Home
                return@launch
            } catch (e: IOException) {
                Log.w(TAG, "Can't copy $copyOf", e)
                screen = Screen.Home
                fail("Can't read this file: ${e.message ?: e.javaClass.simpleName}")
                return@launch
            } catch (e: SecurityException) {
                Log.w(TAG, "Can't copy $copyOf", e)
                screen = Screen.Home
                fail("The other app no longer lets this file be read. Open it again from there.")
                return@launch
            }
            when (opened) {
                is Opened.Unsupported -> {
                    dropCopy(copy)
                    screen = Screen.Home
                    fail(opened.message)
                }
                is Opened.Ok -> {
                    val c = copy
                    val editor = CutEditor(
                        app.appScope, app.meta, app.drafts, opened.source, opened.table, app.settings.value.value,
                        onSettings = app.settings::update, draft = draft, isCopy = c != null,
                        saveDir = if (c != null) Paths.publicDir(opened.source is Source.Video) else opened.source.file.absoluteFile.parentFile ?: File("/"),
                    )
                    if (c != null) copies.add(c)
                    screen = Screen.Editing(editor)
                    if (draft != null && draft.sources.size > 1) reopenAppended(editor, draft)
                    afterOpen?.invoke()
                }
            }
        }
    }

    /** Cache copies the open editor reads; deleted when it closes and no save reads them any more. */
    private val copies = mutableListOf<File>()

    private fun dropCopy(copy: File?) {
        if (copy != null) app.appScope.launch(Dispatchers.IO) { Paths.deleteCopy(app, copy) }
    }

    /** A draft with appended files: they are opened again, and the cut restored when all are unchanged. */
    private suspend fun reopenAppended(editor: CutEditor, draft: Drafts.Draft) {
        for (k in draft.sources.drop(1)) {
            val f = File(k.path)
            val o = withContext(Dispatchers.IO) {
                if (SourceKey.of(f) != k) null else Sources.open(f, app.meta, ::VideoFrames, isCancelled = { false }) as? Opened.Ok
            }
            if (o == null) {
                app.messages.show("${f.name} changed or is gone: the cut starts over")
                return
            }
            editor.append(o.source, o.table)
        }
        editor.restore(draft)
    }

    /** Appends another file to the cut being edited (todo §13.1, step 6). Same kind only: videos with videos. */
    fun append(path: String): Job? = startAppend(path, null)

    /** [append] for a file without a path: a cache copy, as in [openCopy]. */
    fun appendCopy(uri: Uri): Job? = startAppend(null, uri)

    /**
     * The file *Append file* picked, waiting in [appendChoice]: added to the cut ([addRefused] says
     * why it can't be), or combined with the open file(s) through *Combine*.
     */
    class AppendChoice(
        val editor: CutEditor,
        val opened: Opened,
        val copy: File?,
        val probed: List<Probed>,
        val analysis: CombineAnalysis,
        val addRefused: String?,
    )

    /** Shown by the editor screen as a question; null when nothing is asked. */
    var appendChoice by mutableStateOf<AppendChoice?>(null)
        private set

    /** The name of the file *Append file* is reading before it asks how to join it; null otherwise. */
    var appendReading by mutableStateOf<String?>(null)
        private set

    private fun startAppend(path: String?, copyOf: Uri?): Job? {
        val editor = (screen as? Screen.Editing)?.editor ?: return null
        return app.appScope.launch {
            var copy: File? = null
            appendReading = path?.let { File(it).name } ?: "…"
            val (o, probed, analysis) = try {
                withContext(Dispatchers.IO) {
                    val file = if (copyOf != null) Paths.copyToCache(app, copyOf, { false }, {}).also { copy = it } else File(path!!)
                    app.appScope.launch { appendReading = file.name }
                    val o = Sources.open(file, app.meta, ::VideoFrames, isCancelled = { false })
                    val probed = (editor.sources.map { it.file } + file).map { CombineProbe.probe(it, app.meta, { false }) }
                    Triple(o, probed, Combine.analyse(probed.map { it.input }, app.combines.rules()))
                }
            } catch (e: IOException) {
                Log.w(TAG, "Can't copy $copyOf", e)
                app.messages.show("Can't read this file: ${e.message ?: e.javaClass.simpleName}")
                return@launch
            } catch (e: SecurityException) {
                Log.w(TAG, "Can't copy $copyOf", e)
                app.messages.show("The other app no longer lets this file be read")
                return@launch
            } finally {
                appendReading = null
            }
            val c = copy
            if ((screen as? Screen.Editing)?.editor !== editor) {
                dropCopy(c)
                return@launch
            }
            val first = editor.sources.first()
            val refused = when {
                o is Opened.Unsupported -> o.message
                o is Opened.Ok && (o.source is Source.Video) != editor.isVideo ->
                    "Only videos can be joined with videos, and animations with animations"
                o is Opened.Ok && first is Source.Animated && (o.source as Source.Animated).info.kind != first.info.kind ->
                    "An animation can only be joined with one of the same format"
                else -> null
            }
            if (refused != null && !analysis.sideBySide.possible && !analysis.oneAfter.possible) {
                dropCopy(c)
                app.messages.show(refused)
                return@launch
            }
            appendChoice = AppendChoice(editor, o, c, probed, analysis, refused)
        }
    }

    /** *Add to this cut*: the file joins the cut, as before *Combine* existed. */
    fun appendToCut(ch: AppendChoice) {
        appendChoice = null
        val o = ch.opened
        if ((screen as? Screen.Editing)?.editor !== ch.editor || o !is Opened.Ok || ch.addRefused != null) {
            dropCopy(ch.copy)
            return
        }
        ch.copy?.let { copies.add(it) }
        ch.editor.append(o.source, o.table)
        appended?.invoke()
    }

    /** The open file(s) and the new one go to *Combine* with [layout]; the cut stays as a draft. */
    fun appendCombined(ch: AppendChoice, layout: Layout) {
        appendChoice = null
        if ((screen as? Screen.Editing)?.editor !== ch.editor) {
            dropCopy(ch.copy)
            return
        }
        // The editor's cache copies are now read by Combine: closing the editor must not delete them.
        val moved = copies.filter { c -> ch.probed.any { it.file == c } } + listOfNotNull(ch.copy)
        copies.removeAll(moved)
        closeEditor()
        val s = CombineSession(ch.probed.size)
        s.copies.addAll(moved)
        screen = Screen.Combining(s)
        app.appScope.launch {
            s.hevcSupported = withContext(Dispatchers.IO) { app.combines.hevcSupported() }
            rememberEncoding(s)
            s.dir = combineDir(ch.probed[0], s)
            s.ready(ch.probed, ch.analysis)
            s.choose(layout)
        }
    }

    fun dismissAppend(ch: AppendChoice) {
        appendChoice = null
        dropCopy(ch.copy)
    }

    /** Set by the editor screen: the preview adds the new file. */
    var appended: (() -> Unit)? = null

    fun closeEditor(keepDraft: Boolean = true) {
        val e = (screen as? Screen.Editing)?.editor ?: return
        appendChoice?.let { dismissAppend(it) }
        val saved = if (keepDraft) e.saveDraftNow() else null
        e.close()
        screen = Screen.Home
        refreshDrafts(after = saved)
        if (copies.isNotEmpty()) {
            val gone = copies.toList()
            copies.clear()
            app.appScope.launch {
                app.saves.awaitUnused(gone)
                withContext(Dispatchers.IO) { gone.forEach { Paths.deleteCopy(app, it) } }
            }
        }
    }

    fun cancelOpening() {
        openJob?.cancel()
        screen = Screen.Home
    }

    /** Several files at once: each is read and probed in order, then *Combine* shows what can be done with them. */
    fun combine(uris: List<Uri>) {
        openJob?.cancel()
        closeEditor()
        closeCombine()
        val s = CombineSession(uris.size)
        screen = Screen.Combining(s)
        openJob = app.appScope.launch {
            val job = coroutineContext[Job]
            val cancelled = { job?.isActive != true }
            val probed = ArrayList<Probed>()
            try {
                val report = { p: Float ->
                    app.appScope.launch { s.readingProgress = p }
                    Unit
                }
                for ((k, u) in uris.withIndex()) {
                    s.reading = k
                    s.readingProgress = 0f
                    probed.add(
                        withContext(Dispatchers.IO) {
                            val path = Paths.fromUri(app, u)
                            val file = if (path != null) {
                                File(path)
                            } else {
                                app.appScope.launch { s.copying = true }
                                Paths.copyToCache(app, u, cancelled, report).also { s.copies.add(it) }
                            }
                            app.appScope.launch { s.copying = false }
                            CombineProbe.probe(file, app.meta, cancelled, report)
                        },
                    )
                }
                s.hevcSupported = withContext(Dispatchers.IO) { app.combines.hevcSupported() }
                rememberEncoding(s)
            } catch (e: InterruptedException) {
                return@launch
            } catch (e: IOException) {
                Log.w(TAG, "Can't read the files to combine", e)
                s.failed = "Can't read file ${s.reading + 1}: ${e.message ?: e.javaClass.simpleName}"
                return@launch
            } catch (e: SecurityException) {
                Log.w(TAG, "Can't read the files to combine", e)
                s.failed = "The other app no longer lets file ${s.reading + 1} be read. Share the files again."
                return@launch
            }
            s.dir = combineDir(probed[0], s)
            s.ready(probed, withContext(Dispatchers.IO) { Combine.analyse(probed.map { it.input }, app.combines.rules()) })
        }
    }

    /** Next to the first file, or in the shared folder when it is a cache copy. */
    private fun combineDir(first: Probed, s: CombineSession): File =
        if (first.file in s.copies) Paths.publicDir(first.input.kind != CombineKind.GIF) else first.file.absoluteFile.parentFile ?: File("/")

    private fun rememberEncoding(s: CombineSession) {
        s.chooseHevc(app.settings.value.value.hevc)
        s.onHevc = { on -> app.settings.update { it.copy(hevc = on) } }
        s.chooseLossyGif(app.settings.value.value.lossyGif)
        s.onLossyGif = { on -> app.settings.update { it.copy(lossyGif = on) } }
    }

    /**
     * Writes [s]'s chosen plan. The result goes to [returnTo] when another app asked for it (*Edit*),
     * else it opens in the editor when *Combine* still shows it.
     */
    fun startCombine(s: CombineSession, returnTo: ((File, Uri?) -> Unit)? = null) {
        val job = s.job() ?: return
        app.combines.start(job) { f, uri ->
            app.messages.show(UiMessage("Saved ${f.name}", long = true))
            when {
                returnTo != null -> returnTo(f, uri)
                (screen as? Screen.Combining)?.session === s -> open(f.path)
            }
        }
    }

    /** Removals and moves run one after another, each on the list the one before left. */
    private var changing: Job? = null

    /** Takes file [i] out of *Combine* and works out the layouts again; its cache copy goes once no save reads it. */
    fun removeFromCombine(s: CombineSession, i: Int) {
        val gone = s.inputs.getOrNull(i) ?: return
        changeCombine(s) { before ->
            before.filter { it !== gone }.also {
                if (gone.file in s.copies) {
                    s.copies.remove(gone.file)
                    // Not in the change job: a running save would hold up the next change.
                    app.appScope.launch {
                        app.saves.awaitUnused(listOf(gone.file))
                        withContext(Dispatchers.IO) { Paths.deleteCopy(app, gone.file) }
                    }
                }
            }
        }
    }

    /** Moves file [from] of *Combine* to place [to]; the order is the order in the row or in time. */
    fun moveInCombine(s: CombineSession, from: Int, to: Int) {
        val moved = s.inputs.getOrNull(from) ?: return
        changeCombine(s) { before ->
            val rest = before.filter { it !== moved }
            if (rest.size == before.size) before else rest.toMutableList().apply { add(to.coerceIn(0, size), moved) }
        }
    }

    /** Side by side at height [h] (null: the smallest file's); the layouts are worked out again. */
    fun setCombineHeight(s: CombineSession, h: Int?) {
        s.rowHeight = h
        changeCombine(s) { it }
    }

    /** Applies [change] to [s]'s files once the changes before it are done, then works out the layouts again. */
    private fun changeCombine(s: CombineSession, change: (List<Probed>) -> List<Probed>) {
        val previous = changing
        changing = app.appScope.launch {
            previous?.join()
            val after = change(s.inputs)
            val a = withContext(Dispatchers.IO) { Combine.analyse(after.map { it.input }, app.combines.rules().copy(rowHeight = s.rowHeight)) }
            if (after.isNotEmpty()) s.dir = combineDir(after[0], s)
            s.changed(after, a)
        }
    }

    fun closeCombine() {
        val s = (screen as? Screen.Combining)?.session ?: return
        openJob?.cancel()
        screen = Screen.Home
        if (s.copies.isNotEmpty()) {
            val gone = s.copies.toList()
            s.copies.clear()
            app.appScope.launch {
                app.saves.awaitUnused(gone)
                withContext(Dispatchers.IO) { gone.forEach { Paths.deleteCopy(app, it) } }
            }
        }
    }
}
