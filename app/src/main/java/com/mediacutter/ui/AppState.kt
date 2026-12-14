package com.mediacutter.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mediacutter.MediaCutterApp
import com.mediacutter.data.UiMessage
import com.mediacutter.data.fs.Drafts
import com.mediacutter.data.fs.SourceKey
import com.mediacutter.data.media.Opened
import com.mediacutter.data.media.Source
import com.mediacutter.data.media.Sources
import com.mediacutter.ui.cut.CutEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface Screen {
    data object Home : Screen
    data class Opening(val name: String, val progress: Float) : Screen
    class Editing(val editor: CutEditor) : Screen
}

/**
 * Navigation and the file being edited. Lives in the application, so the editor survives the
 * activity (it is not recreated on configuration changes anyway, as in Media Viewer).
 */
@Stable
class AppState(private val app: MediaCutterApp) {
    var screen by mutableStateOf<Screen>(Screen.Home)
        private set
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
    fun open(path: String) {
        openJob?.cancel()
        closeEditor()
        val file = File(path)
        screen = Screen.Opening(file.name, 0f)
        openJob = app.appScope.launch {
            val job = coroutineContext[Job]
            val (opened, draft) = try {
                withContext(Dispatchers.IO) {
                    val o = Sources.open(file, app.meta, isCancelled = { job?.isActive != true }) { p ->
                        app.appScope.launch { if (screen is Screen.Opening) screen = Screen.Opening(file.name, p) }
                    }
                    o to (o as? Opened.Ok)?.let { app.drafts.get(SourceKey(path, it.source.size, it.source.mtime)) }
                }
            } catch (e: InterruptedException) {
                screen = Screen.Home
                return@launch
            }
            when (opened) {
                is Opened.Unsupported -> {
                    screen = Screen.Home
                    app.messages.show(opened.message)
                }
                is Opened.Ok -> {
                    val editor = CutEditor(
                        app.appScope, app.meta, app.drafts, opened.source, opened.table, app.settings.value.value,
                        onSettings = app.settings::update, draft = draft,
                    )
                    screen = Screen.Editing(editor)
                    if (draft != null && draft.sources.size > 1) reopenAppended(editor, draft)
                }
            }
        }
    }

    /** A draft with appended files: they are opened again, and the cut restored when all are unchanged. */
    private suspend fun reopenAppended(editor: CutEditor, draft: Drafts.Draft) {
        for (k in draft.sources.drop(1)) {
            val f = File(k.path)
            val o = withContext(Dispatchers.IO) {
                if (SourceKey.of(f) != k) null else Sources.open(f, app.meta, isCancelled = { false }) as? Opened.Ok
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
    fun append(path: String) {
        val editor = (screen as? Screen.Editing)?.editor ?: return
        app.appScope.launch {
            val o = withContext(Dispatchers.IO) { Sources.open(File(path), app.meta, isCancelled = { false }) }
            when {
                o is Opened.Unsupported -> app.messages.show(o.message)
                o is Opened.Ok && (o.source is Source.Video) != editor.isVideo ->
                    app.messages.show("Only videos can be joined with videos, and animations with animations")
                o is Opened.Ok && editor.sources.first() is Source.Animated &&
                    (o.source as Source.Animated).info.kind !=
                    (editor.sources.first() as Source.Animated).info.kind ->
                    app.messages.show("An animation can only be joined with one of the same format")
                o is Opened.Ok -> {
                    editor.append(o.source, o.table)
                    appended?.invoke()
                }
            }
        }
    }

    /** Set by the editor screen: the preview adds the new file. */
    var appended: (() -> Unit)? = null

    fun closeEditor(keepDraft: Boolean = true) {
        val e = (screen as? Screen.Editing)?.editor ?: return
        val saved = if (keepDraft) e.saveDraftNow() else null
        e.close()
        screen = Screen.Home
        refreshDrafts(after = saved)
    }

    fun cancelOpening() {
        openJob?.cancel()
        screen = Screen.Home
    }
}
