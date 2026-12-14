package com.mediacutter.data.save

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.mediacutter.data.Messages
import com.mediacutter.data.UiMessage
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.fs.Trash
import com.mediacutter.domain.Clip
import com.mediacutter.domain.Cut
import com.mediacutter.domain.ExportPlan
import com.mediacutter.domain.FrameTable
import com.mediacutter.domain.SaveNames
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One save in progress, shown over the editor and the home screen. */
@Stable
class SaveTask(val name: String, private val onCancel: () -> Unit) {
    /** 0..1, or null while the writer can't tell. */
    var progress by mutableStateOf<Float?>(null)
        internal set

    fun cancel() = onCancel()
}

/** What to save: a snapshot of the editor taken on the main thread. */
data class SaveRequest(
    val sources: List<File>,
    val tables: List<FrameTable>,
    val cut: Cut,
    /** *No quality loss* (videos only). */
    val keyframes: Boolean,
    val replaceOriginal: Boolean,
)

/**
 * Saves cuts as new files next to the first source (todo §13.1, step 4). Every save runs in the
 * application scope, so leaving the editor doesn't stop it; it is written to `name.part` and renamed
 * when complete. Results and errors are messages, never dialogs.
 * **verify**: a save surviving the app in the background (no foreground service).
 */
class Saves(
    private val context: Context,
    private val scope: CoroutineScope,
    private val messages: Messages,
    private val trash: Trash,
) {
    val running = mutableStateListOf<SaveTask>()

    /** [onSaved] gets the final file and whether the original was replaced. */
    fun saveVideo(r: SaveRequest, onSaved: (File, Boolean) -> Unit) {
        val clips = ExportPlan.clips(r.cut, r.tables::get, r.keyframes)
        if (clips.isEmpty()) {
            messages.show("Everything is removed: there is nothing to save")
            return
        }
        scope.launch { runVideo(r, clips, onSaved) }
    }

    private sealed interface Outcome {
        class Done(val result: ExportResult) : Outcome
        class Failed(val e: ExportException) : Outcome
        data object Cancelled : Outcome
    }

    private suspend fun runVideo(r: SaveRequest, clips: List<Clip>, onSaved: (File, Boolean) -> Unit) {
        val src = r.sources[0]
        val dir = src.absoluteFile.parentFile ?: return messages.show("Can't save next to ${src.name}")
        val target = withContext(Dispatchers.IO) { File(dir, SaveNames.cutName(src.name, "mp4") { File(dir, it).exists() }) }
        val part = File(target.path + ".part")
        val outcome = CompletableDeferred<Outcome>()
        val transformer = Transformer.Builder(context)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    outcome.complete(Outcome.Done(exportResult))
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    outcome.complete(Outcome.Failed(exportException))
                }
            })
            .build()
        val task = SaveTask(target.name) {
            transformer.cancel()
            outcome.complete(Outcome.Cancelled)
        }
        running.add(task)
        val poll = scope.launch {
            val h = ProgressHolder()
            while (true) {
                if (transformer.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) task.progress = h.progress / 100f
                delay(250)
            }
        }
        val result = try {
            transformer.start(composition(r, clips), part.path)
            outcome.await()
        } catch (e: IllegalArgumentException) {
            Outcome.Failed(ExportException.createForUnexpected(e))
        } catch (e: IllegalStateException) {
            Outcome.Failed(ExportException.createForUnexpected(e))
        } finally {
            poll.cancel()
            running.remove(task)
        }
        when (result) {
            Outcome.Cancelled -> withContext(Dispatchers.IO) { part.delete() }
            is Outcome.Failed -> {
                Log.w(TAG, "Save of ${src.path} failed", result.e)
                withContext(Dispatchers.IO) { part.delete() }
                val why = ExportException.getErrorCodeName(result.e.errorCode)
                if (r.keyframes) {
                    offerExact(r, "Couldn't save without quality loss ($why)", onSaved)
                } else {
                    messages.show(UiMessage("Couldn't save ${target.name} ($why)", long = true))
                }
            }
            is Outcome.Done -> {
                // Transformer falls back to re-encoding when the streams can't be copied as they are.
                if (r.keyframes && result.result.videoConversionProcess != ExportResult.CONVERSION_PROCESS_TRANSMUXED) {
                    withContext(Dispatchers.IO) { part.delete() }
                    offerExact(r, "This video can't be cut without re-encoding", onSaved)
                } else {
                    finish(r, part, target, onSaved)
                }
            }
        }
    }

    private fun offerExact(r: SaveRequest, text: String, onSaved: (File, Boolean) -> Unit) {
        messages.show(UiMessage(text, actionLabel = "Save exact", onAction = { saveVideo(r.copy(keyframes = false), onSaved) }))
    }

    /** Renames the finished [part]; with *Replace original* the original goes to the trash, with Undo. */
    private suspend fun finish(r: SaveRequest, part: File, target: File, onSaved: (File, Boolean) -> Unit) {
        val src = r.sources[0]
        if (!withContext(Dispatchers.IO) { part.renameTo(target) }) {
            withContext(Dispatchers.IO) { part.delete() }
            messages.show(UiMessage("Couldn't write ${target.name}", long = true))
            return
        }
        if (!r.replaceOriginal) {
            onSaved(target, false)
            messages.show(UiMessage("Saved ${target.name}", long = true))
            return
        }
        val replaced = withContext(Dispatchers.IO) {
            val ticket = trash.moveToTrash(src.path) ?: return@withContext null
            val dest = File(target.parentFile, src.nameWithoutExtension + "." + target.extension)
            val final = if (!dest.exists() && target.renameTo(dest)) dest else target
            ticket to final
        }
        if (replaced == null) {
            onSaved(target, false)
            messages.show(UiMessage("Saved ${target.name}; the original couldn't be moved to the trash", long = true))
            return
        }
        val (ticket, final) = replaced
        onSaved(final, true)
        messages.show(
            UiMessage(
                "Saved ${final.name}, the original is in the trash",
                actionLabel = "Undo",
                onAction = {
                    scope.launch(Dispatchers.IO) {
                        // The result keeps its cut name, the original gets its own back.
                        if (final != target) final.renameTo(target)
                        if (!trash.restore(ticket)) messages.show("Couldn't restore ${src.name}")
                    }
                },
                onDismiss = { scope.launch(Dispatchers.IO) { trash.purge(ticket) } },
            ),
        )
    }

    /**
     * One clipped item per kept block, in one sequence. Clip times are the table's (container time
     * minus the first sample's), assumed equal to Transformer's positions (**verify**, as for seeks).
     */
    private fun composition(r: SaveRequest, clips: List<Clip>): Composition {
        val items = clips.map { c ->
            val t = r.tables[c.source]
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionUs(c.startUs)
                .setEndPositionUs(if (c.last >= t.count - 1) C.TIME_END_OF_SOURCE else c.endUs)
                .setStartsAtKeyFrame(r.keyframes)
                .build()
            val item = MediaItem.Builder().setUri(Uri.fromFile(r.sources[c.source])).setClippingConfiguration(clipping).build()
            EditedMediaItem.Builder(item).build()
        }
        return Composition.Builder(EditedMediaItemSequence(items))
            .setTransmuxVideo(r.keyframes)
            .setTransmuxAudio(r.keyframes)
            .build()
    }
}
