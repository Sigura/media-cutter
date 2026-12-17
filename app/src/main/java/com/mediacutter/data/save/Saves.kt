package com.mediacutter.data.save

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.TransformationRequest
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.mediacutter.data.Messages
import com.mediacutter.data.UiMessage
import com.mediacutter.data.exportErrorText
import com.mediacutter.data.anim.ApngInput
import com.mediacutter.data.anim.ApngWriter
import com.mediacutter.data.anim.CutException
import com.mediacutter.data.anim.FadedCanvases
import com.mediacutter.data.anim.FileSource
import com.mediacutter.data.anim.GifInput
import com.mediacutter.data.anim.GifWriter
import com.mediacutter.data.anim.WebpInput
import com.mediacutter.data.anim.WebpWriter
import com.mediacutter.data.anim.WriteProgress
import com.mediacutter.data.fs.Paths
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.fs.Trash
import com.mediacutter.data.media.AnimCanvases
import com.mediacutter.data.media.AnimInfo
import com.mediacutter.data.media.AnimKind
import com.mediacutter.data.media.PlatformWebpEncoder
import com.mediacutter.domain.AnimPlan
import com.mediacutter.domain.Clip
import com.mediacutter.domain.Cut
import com.mediacutter.domain.Fade
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.Seams
import com.mediacutter.domain.ExportPlan
import com.mediacutter.domain.FrameTable
import com.mediacutter.domain.SaveNames
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** One save in progress, shown over the editor and the home screen. */
@Stable
class SaveTask(val name: String, private val onCancel: () -> Unit) {
    /** 0..1, or null while the writer can't tell. */
    var progress by mutableStateOf<Float?>(null)
        internal set

    /** Still getting ready (reading seam frames, starting the encoder): nothing is written yet. */
    var preparing by mutableStateOf(false)
        internal set

    fun cancel() = onCancel()
}

/** What to save: a snapshot of the editor taken on the main thread. */
data class SaveRequest(
    val sources: List<File>,
    val tables: List<FrameTable>,
    /** Per source, null for a video. */
    val anims: List<AnimInfo?>,
    val cut: Cut,
    /** *No quality loss* (videos only). */
    val keyframes: Boolean,
    val replaceOriginal: Boolean,
    /** The folder the result goes to. */
    val dir: File,
    /** The bitrate a re-encoded video asks for; null leaves it to the encoder. */
    val videoBitrate: Int? = null,
    /** A source has a sound track. */
    val hasSound: Boolean = false,
    /** The result has no sound track. */
    val withoutSound: Boolean = false,
    /** Animations: fade the jumps next to duplicated blocks ([Seams]). */
    val smoothSeams: Boolean = false,
    /** Set for one file of *Each kept block as its own file*: named `name.cut-NN.ext`. */
    val part: SavePart? = null,
)

/** Called with each saved file, its MediaStore URI when it has one, and whether the original was replaced. */
typealias OnSaved = (File, Uri?, Boolean) -> Unit

/** File [index] (from 1) of a save split by kept blocks; the number is padded to [digits]. */
data class SavePart(val index: Int, val digits: Int)

/**
 * Saves cuts as new files next to the first source (todo §13.1, step 4). Every save runs in the
 * application scope, so leaving the editor doesn't stop it; it is written to `name.part` and renamed
 * when complete. *Replace original* keeps the original in [Trash] for 7 days. Results and errors are
 * messages, never dialogs.
 * [SaveService] keeps the process alive while a save runs.
 */
@OptIn(UnstableApi::class)
class Saves(
    private val context: Context,
    private val scope: CoroutineScope,
    private val messages: Messages,
    private val trash: Trash,
) {
    val running = mutableStateListOf<SaveTask>()

    /** Source files read by saves in progress, with a count per file. */
    private val inUse = mutableStateMapOf<File, Int>()

    /** A save runs or is about to run its next file. */
    val busy: Boolean get() = inUse.isNotEmpty() || running.isNotEmpty()

    /**
     * Runs [block] in the application scope; [files] count as in use from now until it ends. The
     * foreground service keeps the process alive meanwhile.
     */
    internal fun launchReading(files: List<File>, block: suspend () -> Unit) {
        SaveService.start(context)
        for (f in files) inUse[f] = (inUse[f] ?: 0) + 1
        scope.launch {
            try {
                block()
            } finally {
                for (f in files) {
                    val n = (inUse[f] ?: 1) - 1
                    if (n <= 0) inUse.remove(f) else inUse[f] = n
                }
            }
        }
    }

    private val partsFile = File(context.filesDir, "saving.txt")
    private val parts = HashSet<String>()

    /** Keeps the list of `.part` files being written, with this process's id, on disk. */
    @Synchronized
    private fun track(part: File, writing: Boolean) {
        if (writing) parts.add(part.path) else parts.remove(part.path)
        writeParts()
    }

    private fun writeParts() {
        try {
            partsFile.writeText(parts.joinToString("\n") { "${Process.myPid()}\t$it" })
        } catch (e: IOException) {
            Log.w(TAG, "Can't save the list of saves in progress", e)
        }
    }

    /** Deletes the `.part` files of saves an earlier process didn't finish. Blocking. */
    @Synchronized
    fun purgeLeftoverParts() {
        val lines = try {
            if (partsFile.exists()) partsFile.readLines() else return
        } catch (e: IOException) {
            Log.w(TAG, "Can't read the list of saves in progress", e)
            return
        }
        for (line in lines) {
            val pid = line.substringBefore('\t').toIntOrNull() ?: continue
            val path = line.substringAfter('\t')
            if (pid != Process.myPid() && path.endsWith(".part") && File(path).exists() && !File(path).delete()) {
                Log.w(TAG, "Couldn't delete $path")
            }
        }
        writeParts()
    }

    /** Runs [block] with [part] recorded as being written, so a kill leaves no stray `.part`. */
    internal suspend fun <T> withPart(part: File, block: suspend () -> T): T {
        withContext(Dispatchers.IO) { track(part, true) }
        try {
            return block()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { track(part, false) }
        }
    }

    /** Suspends until no save reads any of [files] (a cache copy is deleted after that). */
    suspend fun awaitUnused(files: List<File>) {
        snapshotFlow { files.none { it in inUse } }.first { it }
    }

    /**
     * Saves [r] as one file, or with [eachBlock] every kept block as its own file, one after the
     * other; cancelling one of them stops the rest. [onSaved] gets each final file, its URI and whether the
     * original was replaced.
     */
    fun save(r: SaveRequest, video: Boolean, eachBlock: Boolean, onSaved: OnSaved) {
        if (!eachBlock) return if (video) saveVideo(r, onSaved) else saveAnimated(r, onSaved)
        val kept = r.cut.segments.filter { !it.removed }
        if (kept.isEmpty()) return messages.show("Everything is removed: there is nothing to save")
        val digits = maxOf(2, kept.size.toString().length)
        launchReading(r.sources) {
            for ((k, s) in kept.withIndex()) {
                val one = r.copy(cut = Cut(listOf(s)), replaceOriginal = false, part = SavePart(k + 1, digits))
                val cancelled = if (video) {
                    val clips = ExportPlan.clips(one.cut, one.tables::get, one.keyframes)
                    clips.isNotEmpty() && runVideo(one, clips, onSaved)
                } else {
                    val infos = animInfos(one) ?: return@launchReading
                    runAnimated(one, infos, AnimPlan.keptFrames(one.cut), onSaved)
                }
                if (cancelled) break
            }
        }
    }

    /** Why a save failed; a folder that can't be written to is the usual reason (SD cards, other apps' folders). */
    internal suspend fun failText(target: File, why: String): String =
        if (withContext(Dispatchers.IO) { target.parentFile?.canWrite() == false }) {
            "Couldn't save ${target.name}: ${target.parent} can't be written to"
        } else {
            "Couldn't save ${target.name} ($why)"
        }

    private fun targetName(r: SaveRequest, ext: String, dir: File): String {
        val src = r.sources[0]
        val p = r.part ?: return SaveNames.cutName(src.name, ext) { File(dir, it).exists() }
        return SaveNames.partName(src.name, ext, p.index, p.digits) { File(dir, it).exists() }
    }

    private fun saveVideo(r: SaveRequest, onSaved: OnSaved) {
        val clips = ExportPlan.clips(r.cut, r.tables::get, r.keyframes)
        if (clips.isEmpty()) {
            messages.show("Everything is removed: there is nothing to save")
            return
        }
        launchReading(r.sources) { runVideo(r, clips, onSaved) }
    }

    private sealed interface Outcome {
        class Done(val result: ExportResult) : Outcome
        class Failed(val e: ExportException) : Outcome
        data object Cancelled : Outcome
    }

    /** True when the user cancelled it. */
    private suspend fun runVideo(r: SaveRequest, clips: List<Clip>, onSaved: OnSaved): Boolean {
        val dir = r.dir
        val target = withContext(Dispatchers.IO) {
            dir.mkdirs()
            File(dir, targetName(r, "mp4", dir))
        }
        val part = File(target.path + ".part")
        val outcome = CompletableDeferred<Outcome>()
        var transformer: Transformer? = null
        // Shown at once: reading seam frames and starting the encoder can take seconds before any progress.
        val task = SaveTask(target.name) {
            transformer?.cancel()
            outcome.complete(Outcome.Cancelled)
        }
        task.preparing = true
        running.add(task)
        try {
            val seams = if (r.smoothSeams && !r.keyframes) withContext(Dispatchers.IO) { seamEffects(r, clips) } else emptyList()
            if (outcome.isCompleted) return true
            return runTransformer(r, clips, seams, target, part, outcome, task, onSaved) { transformer = it }
        } finally {
            running.remove(task)
        }
    }

    /** The rest of [runVideo]: [task] is shown, [outcome] completes on Cancel; [started] gets the transformer. */
    private suspend fun runTransformer(
        r: SaveRequest, clips: List<Clip>, seams: List<SeamEffect?>, target: File, part: File,
        outcome: CompletableDeferred<Outcome>, task: SaveTask, onSaved: OnSaved, started: (Transformer) -> Unit,
    ): Boolean {
        val src = r.sources[0]
        return withPart(part) {
            var note: String? = null
            val builder = Transformer.Builder(context)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        outcome.complete(Outcome.Done(exportResult))
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        outcome.complete(Outcome.Failed(exportException))
                    }

                    override fun onFallbackApplied(composition: Composition, original: TransformationRequest, fallback: TransformationRequest) {
                        Log.i(TAG, "Save of ${src.path}: encoder fallback, HDR mode ${original.hdrMode} -> ${fallback.hdrMode}")
                        // An HDR source on a device with no HDR encoder is tone-mapped to SDR.
                        if (fallback.hdrMode != original.hdrMode) note = "as SDR: this device can't encode HDR"
                    }
                })
            val bps = r.videoBitrate
            if (!r.keyframes && bps != null) {
                val settings = VideoEncoderSettings.Builder().setBitrate(bps).build()
                builder.setEncoderFactory(DefaultEncoderFactory.Builder(context).setRequestedVideoEncoderSettings(settings).build())
            }
            val transformer = builder.build()
            started(transformer)
            val poll = scope.launch {
                val h = ProgressHolder()
                while (true) {
                    if (transformer.getProgress(h) == Transformer.PROGRESS_STATE_AVAILABLE) task.progress = h.progress / 100f
                    delay(250)
                }
            }
            val result = try {
                transformer.start(composition(r, clips, seams), part.path)
                task.preparing = false
                outcome.await()
            } catch (e: IllegalArgumentException) {
                Outcome.Failed(ExportException.createForUnexpected(e))
            } catch (e: IllegalStateException) {
                Outcome.Failed(ExportException.createForUnexpected(e))
            } finally {
                poll.cancel()
            }
            when (result) {
                Outcome.Cancelled -> {
                    withContext(Dispatchers.IO) { part.delete() }
                    return@withPart true
                }
                is Outcome.Failed -> {
                    Log.w(TAG, "Save of ${src.path} failed: ${ExportException.getErrorCodeName(result.e.errorCode)}", result.e)
                    withContext(Dispatchers.IO) { part.delete() }
                    val why = exportErrorText(result.e.errorCode)
                    if (r.keyframes) {
                        offerExact(r, "Couldn't save without quality loss ($why)", onSaved)
                    } else if (r.hasSound && !r.withoutSound && result.e.errorCode in SOUND_SUSPECTS) {
                        // The preview plays AC-3, DTS and the like through the FFmpeg extension; Transformer can't decode them.
                        messages.show(
                            UiMessage(failText(target, why), actionLabel = "Save without sound", long = true, onAction = {
                                saveVideo(r.copy(withoutSound = true), onSaved)
                            }),
                        )
                    } else {
                        messages.show(UiMessage(failText(target, why), long = true))
                    }
                }
                is Outcome.Done -> {
                    // Transformer falls back to re-encoding when the streams can't be copied as they are.
                    if (r.keyframes && result.result.videoConversionProcess != ExportResult.CONVERSION_PROCESS_TRANSMUXED) {
                        withContext(Dispatchers.IO) { part.delete() }
                        offerExact(r, "This video can't be cut without re-encoding", onSaved)
                    } else {
                        finish(r, part, target, onSaved, note)
                    }
                }
            }
            false
        }
    }

    /** Writes an animated cut with the GIF / WebP / APNG writers (todo §13.2) on the IO threads. */
    private fun saveAnimated(r: SaveRequest, onSaved: OnSaved) {
        val frames = AnimPlan.keptFrames(r.cut)
        if (frames.isEmpty()) {
            messages.show("Everything is removed: there is nothing to save")
            return
        }
        val infos = animInfos(r) ?: return
        launchReading(r.sources) { runAnimated(r, infos, frames, onSaved) }
    }

    private fun animInfos(r: SaveRequest): List<AnimInfo>? {
        val infos = r.anims.map { it ?: return null.also { messages.show("Only animations can be joined with animations") } }
        if (infos.any { it.kind != infos[0].kind }) return null.also { messages.show("An animation can only be joined with one of the same format") }
        return infos
    }

    /** True when the user cancelled it. */
    private suspend fun runAnimated(r: SaveRequest, infos: List<AnimInfo>, frames: List<FramePos>, onSaved: OnSaved): Boolean {
        val src = r.sources[0]
        val dir = r.dir
        val kind = infos[0].kind
        val target = withContext(Dispatchers.IO) {
            dir.mkdirs()
            File(dir, targetName(r, kind.ext, dir))
        }
        val part = File(target.path + ".part")
        return withPart(part) {
            val stop = AtomicBoolean(false)
            val task = SaveTask(target.name) { stop.set(true) }
            running.add(task)
            val progress = WriteProgress { k, total ->
                task.progress = k / total.toFloat()
                stop.get()
            }
            var cancelled = false
            val done = try {
                val fades = if (r.smoothSeams) Seams.fades(r.cut, frames) else emptyMap()
                withContext(Dispatchers.IO) { writeAnimated(r.sources, infos, kind, frames, fades, part, progress) }
                true
            } catch (e: InterruptedException) {
                cancelled = true
                false
            } catch (e: CutException) {
                messages.show(UiMessage(e.message ?: "This cut can't be saved", long = true))
                false
            } catch (e: IOException) {
                Log.w(TAG, "Save of ${src.path} failed", e)
                messages.show(UiMessage(failText(target, e.message ?: e.javaClass.simpleName), long = true))
                false
            } finally {
                running.remove(task)
            }
            if (done) finish(r, part, target, onSaved) else withContext(Dispatchers.IO) { part.delete() }
            cancelled
        }
    }

    private fun writeAnimated(
        files: List<File>, infos: List<AnimInfo>, kind: AnimKind, frames: List<FramePos>, fades: Map<Int, Fade>, part: File, progress: WriteProgress,
    ) {
        val srcs = files.map { FileSource(it) }
        try {
            AnimCanvases(files, infos).use { decoded ->
                val canvases = if (fades.isEmpty()) decoded else FadedCanvases(decoded)
                when (kind) {
                    AnimKind.GIF -> {
                        val inputs = srcs.mapIndexed { i, s -> GifInput(s, infos[i].gif!!) }
                        BufferedOutputStream(FileOutputStream(part)).use { GifWriter.write(inputs, GifWriter.plan(inputs, frames, fades), canvases, it, progress) }
                    }
                    AnimKind.WEBP -> {
                        val inputs = srcs.mapIndexed { i, s -> WebpInput(s, infos[i].webp!!) }
                        WebpWriter.write(inputs, WebpWriter.plan(inputs, frames, fades), canvases, PlatformWebpEncoder, part, progress)
                    }
                    AnimKind.APNG -> {
                        val inputs = srcs.mapIndexed { i, s -> ApngInput(s, infos[i].apng!!) }
                        BufferedOutputStream(FileOutputStream(part)).use { ApngWriter.write(inputs, ApngWriter.plan(inputs, frames, fades), canvases, it, progress) }
                    }
                }
            }
        } finally {
            srcs.forEach { it.close() }
        }
    }

    private fun offerExact(r: SaveRequest, text: String, onSaved: OnSaved) {
        messages.show(UiMessage(text, actionLabel = "Save exact", onAction = { saveVideo(r.copy(keyframes = false), onSaved) }))
    }

    /** Renames the finished [part]; with *Replace original* the original goes to the trash, with Undo. */
    private suspend fun finish(r: SaveRequest, part: File, target: File, onSaved: OnSaved, note: String? = null) {
        val how = note?.let { " ($it)" }.orEmpty()
        val src = r.sources[0]
        if (!withContext(Dispatchers.IO) { part.renameTo(target) }) {
            withContext(Dispatchers.IO) { part.delete() }
            messages.show(UiMessage("Couldn't write ${target.name}", long = true))
            return
        }
        if (!r.replaceOriginal) {
            val uri = Paths.scan(context, target.path)[0]
            onSaved(target, uri, false)
            messages.show(UiMessage("Saved ${target.name}$how", long = true))
            return
        }
        val replaced = withContext(Dispatchers.IO) {
            val ticket = trash.moveToTrash(src.path) ?: return@withContext null
            val dest = File(target.parentFile, src.nameWithoutExtension + "." + target.extension)
            val final = if (!dest.exists() && target.renameTo(dest)) dest else target
            ticket to final
        }
        if (replaced == null) {
            val uri = Paths.scan(context, target.path)[0]
            onSaved(target, uri, false)
            messages.show(UiMessage("Saved ${target.name}; the original couldn't be moved to the trash", long = true))
            return
        }
        val (ticket, final) = replaced
        // The original's path is gone (or is now the result's): MediaStore drops or updates it.
        val uri = Paths.scan(context, final.path, src.path)[0]
        onSaved(final, uri, true)
        messages.show(
            UiMessage(
                "Saved ${final.name}$how; the original is kept in the trash for 7 days",
                actionLabel = "Undo",
                onAction = {
                    scope.launch(Dispatchers.IO) {
                        // The result keeps its cut name, the original gets its own back.
                        if (final != target) final.renameTo(target)
                        val back = trash.restore(ticket)
                        if (back == null) messages.show("Couldn't restore ${src.name}")
                        Paths.scan(context, *listOfNotNull(target.path, final.path, back?.path).toTypedArray())
                    }
                },
            ),
        )
    }

    /** Per clip, the [SeamEffect] of its seams with a duplicated block, or null; reads the seams' end frames. */
    private fun seamEffects(r: SaveRequest, clips: List<Clip>): List<SeamEffect?> {
        val seams = Seams.videoSeams(clips)
        if (seams.isEmpty()) return emptyList()
        val residuals = seams.associate { it.clip to SeamEffect.residual(r.sources, r.tables, it.a, it.b) }
        val fades = Seams.clipFades(clips, seams, r.tables::get)
        return clips.indices.map { i ->
            val before = residuals[i]
            val after = residuals[i + 1]
            if (fades[i].isEmpty() || before == null && after == null) return@map null
            val t = r.tables[clips[i].source]
            SeamEffect(fades[i], before, after, toleranceUs = t.spanUs(clips[i].first, clips[i].first) / 2)
        }
    }

    private companion object {
        /** Failures a sound track the device can't decode may cause. */
        val SOUND_SUSPECTS = setOf(
            ExportException.ERROR_CODE_DECODER_INIT_FAILED,
            ExportException.ERROR_CODE_DECODING_FAILED,
            ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            ExportException.ERROR_CODE_AUDIO_PROCESSING_FAILED,
        )
    }

    /**
     * One clipped item per kept block, in one sequence. Clip times are the table's (container time
     * minus the first sample's), assumed equal to Transformer's positions (**verify**, as for seeks).
     */
    private fun composition(r: SaveRequest, clips: List<Clip>, seams: List<SeamEffect?>): Composition {
        val items = clips.mapIndexed { i, c ->
            val t = r.tables[c.source]
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionUs(c.startUs)
                .setEndPositionUs(if (c.last >= t.count - 1) C.TIME_END_OF_SOURCE else c.endUs)
                .setStartsAtKeyFrame(r.keyframes)
                .build()
            val item = MediaItem.Builder().setUri(Uri.fromFile(r.sources[c.source])).setClippingConfiguration(clipping).build()
            val b = EditedMediaItem.Builder(item).setRemoveAudio(r.withoutSound)
            seams.getOrNull(i)?.let { b.setEffects(Effects(emptyList(), listOf(it))) }
            b.build()
        }
        return Composition.Builder(EditedMediaItemSequence.Builder(items).build())
            .setTransmuxVideo(r.keyframes)
            .setTransmuxAudio(r.keyframes)
            .build()
    }
}
