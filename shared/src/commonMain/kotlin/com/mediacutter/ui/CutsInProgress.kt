package com.mediacutter.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mediacutter.data.Messages
import com.mediacutter.data.UiMessage
import com.mediacutter.data.fs.Drafts
import com.mediacutter.data.fs.SourceKey
import com.mediacutter.data.media.Opened
import com.mediacutter.data.media.Sources
import com.mediacutter.data.media.VideoReader
import com.mediacutter.data.meta.MetaStore
import com.mediacutter.ui.cut.CutEditor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The home screen's cuts in progress, and reopening one, on Android and the desktop alike. */
@Stable
class CutsInProgress(
    private val scope: CoroutineScope,
    private val store: Drafts,
    private val meta: MetaStore,
    private val messages: Messages,
    /** Opens a video; null when the platform can't (the desktop without ffmpeg). */
    private val video: ((String) -> VideoReader)?,
) {
    /** The drafts whose first file is still there. */
    var list by mutableStateOf<List<Drafts.Draft>>(emptyList())
        private set

    /** Reloads [list] once [after] (a draft being written) is done. */
    fun refresh(after: Job? = null) {
        scope.launch {
            after?.join()
            list = withContext(Dispatchers.IO) { store.all().filter { File(it.sources[0].path).isFile } }
        }
    }

    /** Forgets a cut in progress; the message offers it back. */
    fun remove(d: Drafts.Draft) {
        refresh(scope.launch(Dispatchers.IO) { store.remove(d.sources[0]) })
        messages.show(
            UiMessage("Removed ${File(d.sources[0].path).name} from cuts in progress", actionLabel = "Undo", onAction = {
                refresh(scope.launch(Dispatchers.IO) { store.put(d) })
            }),
        )
    }

    /** The draft of [file] just opened as [o], if there is one. */
    fun of(file: File, o: Opened): Drafts.Draft? = (o as? Opened.Ok)?.let { store.get(SourceKey(file.path, it.source.size, it.source.mtime)) }

    /**
     * Restores [draft] in [editor], which shows its first file: a draft with appended files opens them
     * again ([onAppended] after each, for the strip and preview), and the cut is restored when all are
     * unchanged.
     */
    suspend fun restore(editor: CutEditor, draft: Drafts.Draft, onAppended: () -> Unit) {
        for (k in draft.sources.drop(1)) {
            val f = File(k.path)
            val o = withContext(Dispatchers.IO) {
                if (SourceKey.of(f) != k) null else Sources.open(f, meta, video, isCancelled = { false }) as? Opened.Ok
            }
            if (o == null) {
                messages.show("${f.name} changed or is gone: the cut starts over")
                return
            }
            editor.append(o.source, o.table)
            onAppended()
        }
        editor.restore(draft)
    }
}
