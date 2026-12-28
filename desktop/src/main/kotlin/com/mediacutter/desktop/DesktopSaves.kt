package com.mediacutter.desktop

import com.mediacutter.data.save.CombineJob
import com.mediacutter.data.save.writeCombinedGif
import com.mediacutter.desktop.video.writeCombinedVideo
import com.mediacutter.domain.CombineKind
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import com.mediacutter.data.Messages
import com.mediacutter.data.UiMessage
import com.mediacutter.data.anim.CutException
import com.mediacutter.data.anim.WriteProgress
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.media.SkiaWebpEncoder
import com.mediacutter.data.save.SavePart
import com.mediacutter.data.save.SaveRequest
import com.mediacutter.data.save.SaveTask
import com.mediacutter.data.save.writeAnimated
import com.mediacutter.desktop.video.Ffmpeg
import com.mediacutter.desktop.video.FfmpegSave
import com.mediacutter.desktop.video.FfmpegVideoReader
import com.mediacutter.domain.AnimPlan
import com.mediacutter.domain.Clip
import com.mediacutter.domain.Cut
import com.mediacutter.domain.ExportPlan
import com.mediacutter.domain.SaveNames
import com.mediacutter.domain.Seams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Saves cuts next to the first source, as the Android app does (videos through ffmpeg): written to `name.part`
 * and renamed when complete; *Replace original* moves the original to the desktop trash. The `.part` files
 * being written are listed in [partsDir], one list per process, so the next start can delete what a killed one left.
 */
class DesktopSaves(
    private val scope: CoroutineScope,
    private val messages: Messages,
    private val trash: DesktopTrash,
    private val partsDir: File,
) {
    val running = mutableStateListOf<SaveTask>()

    private var launched by mutableIntStateOf(0)
    private var stopping = false

    /** A save runs or is about to write its next file. */
    val busy: Boolean get() = launched > 0 || running.isNotEmpty()

    private fun launch(block: suspend () -> Unit) {
        launched++
        scope.launch {
            try {
                block()
            } finally {
                launched--
            }
        }
    }

    /** Cancels every save and any file still to come; for quitting. */
    fun stopAll() {
        stopping = true
        running.toList().forEach { it.cancel() }
    }

    private val partsFile = File(partsDir, "${ProcessHandle.current().pid()}.txt")
    private val parts = HashSet<String>()

    @Synchronized
    private fun track(part: File, writing: Boolean) {
        if (writing) parts.add(part.path) else parts.remove(part.path)
        try {
            if (parts.isEmpty()) {
                partsFile.delete()
            } else {
                partsDir.mkdirs()
                partsFile.writeText(parts.joinToString("\n"))
            }
        } catch (e: IOException) {
            Log.w(TAG, "Can't save the list of saves in progress", e)
        }
    }

    /**
     * Deletes what saves of processes that are gone left: their `.part` files, the folders of
     * *No quality loss* pieces and the seam pictures next to them. Blocking.
     */
    fun purgeLeftoverParts() {
        val lists = partsDir.listFiles { f -> f.name.endsWith(".txt") } ?: return
        for (list in lists) {
            val pid = list.nameWithoutExtension.toLongOrNull() ?: continue
            if (pid == ProcessHandle.current().pid() || ProcessHandle.of(pid).isPresent) continue
            try {
                for (path in list.readLines()) {
                    if (!path.endsWith(".part")) continue
                    val part = File(path)
                    part.delete()
                    File("$path.d").deleteRecursively()
                    part.parentFile?.listFiles { f -> f.name.startsWith("${part.name}.seam") && f.name.endsWith(".png") }?.forEach { it.delete() }
                }
                list.delete()
            } catch (e: IOException) {
                Log.w(TAG, "Can't clear the saves listed in $list", e)
            }
        }
    }

    /** [onSaved] gets each saved file and whether it replaced the original. */
    fun save(r: SaveRequest, eachBlock: Boolean, onSaved: (File, Boolean) -> Unit) {
        if (r.anims.all { it == null }) return saveVideo(r, eachBlock, onSaved)
        val infos = r.anims.map { it ?: return messages.show("Only animations can be joined with animations") }
        if (infos.any { it.kind != infos[0].kind }) return messages.show("An animation can only be joined with one of the same format")
        val kind = infos[0].kind
        fun write(one: SaveRequest): (File, (Float) -> Boolean) -> String? = { part, progress ->
            val frames = AnimPlan.keptFrames(one.cut)
            val fades = if (one.smoothSeams) Seams.fades(one.cut, frames) else emptyMap()
            writeAnimated(one.sources, infos, kind, frames, fades, part, WriteProgress { k, total -> progress(k / total.toFloat()) }, SkiaWebpEncoder)
            null
        }
        if (!eachBlock) {
            if (AnimPlan.keptFrames(r.cut).isEmpty()) return messages.show("Everything is removed: there is nothing to save")
            launch { run(r, kind.ext, write(r), onSaved) }
            return
        }
        eachBlock(r) { one -> run(one, kind.ext, write(one), onSaved) }
    }

    private fun saveVideo(r: SaveRequest, eachBlock: Boolean, onSaved: (File, Boolean) -> Unit) {
        if (!Ffmpeg.available) return messages.show("Videos need ffmpeg, which isn't installed")
        fun exact(one: SaveRequest, text: String) =
            UiMessage(text, actionLabel = "Save exact", long = true, onAction = { saveVideo(one.copy(keyframes = false), false, onSaved) })
        suspend fun runClips(one: SaveRequest, clips: List<Clip>): Boolean {
            var sound = false
            val write: (File, (Float) -> Boolean) -> String? = { part, progress ->
                // A clip from a file without sound would leave the joined sound track short: then there is none.
                sound = one.hasSound && !one.withoutSound && one.sources.distinct().all { FfmpegVideoReader(it.path).info().hasAudio }
                FfmpegSave(one, clips).write(part, sound, progress)
            }
            return run(one, "mp4", write, onSaved) { text, why ->
                when {
                    one.keyframes -> exact(one, "Couldn't save without quality loss ($why)")
                    // ffmpeg can't decode every sound track the preview plays, or put it in an MP4.
                    sound -> UiMessage(text, actionLabel = "Save without sound", long = true, onAction = {
                        saveVideo(one.copy(withoutSound = true), false, onSaved)
                    })
                    else -> null
                }
            }
        }
        if (!eachBlock) {
            val clips = ExportPlan.clips(r.cut, r.tables::get, r.keyframes)
            if (clips.isEmpty()) {
                return messages.show(
                    if (r.cut.segments.all { it.removed }) UiMessage("Everything is removed: there is nothing to save")
                    else exact(r, "No kept block reaches a keyframe: save it exact instead"),
                )
            }
            launch { runClips(r, clips) }
            return
        }
        eachBlock(r) { one ->
            val clips = ExportPlan.clips(one.cut, one.tables::get, one.keyframes)
            clips.isNotEmpty() && runClips(one, clips)
        }
    }

    /** *Each kept block as its own file*: [each] saves one, true when the user cancelled. */
    private fun eachBlock(r: SaveRequest, each: suspend (SaveRequest) -> Boolean) {
        val kept = r.cut.segments.filter { !it.removed }
        if (kept.isEmpty()) return messages.show("Everything is removed: there is nothing to save")
        val digits = maxOf(2, kept.size.toString().length)
        launch {
            for ((k, s) in kept.withIndex()) {
                if (each(r.copy(cut = Cut(listOf(s)), replaceOriginal = false, part = SavePart(k + 1, digits)))) break
            }
        }
    }

    /** Writes a *Combine* plan to its target (over an earlier result of the same files); [onSaved] gets the file. */
    fun combine(job: CombineJob, onSaved: (File) -> Unit) {
        launch {
            if (stopping) return@launch
            val target = job.target
            val part = File(target.path + ".part")
            withContext(Dispatchers.IO) { track(part, true) }
            combine(job, part, onSaved)
            withContext(Dispatchers.IO) { track(part, false) }
        }
    }

    private suspend fun combine(job: CombineJob, part: File, onSaved: (File) -> Unit) {
        val target = job.target
        val stop = AtomicBoolean(false)
        val task = SaveTask(target.name) { stop.set(true) }
        task.preparing = true
        running.add(task)
        val progress = { f: Float ->
            if (task.preparing) task.preparing = false
            task.progress = f
            stop.get()
        }
        val done = try {
            withContext(Dispatchers.IO) {
                target.parentFile?.mkdirs()
                if (job.inputs[0].input.kind == CombineKind.GIF) {
                    writeCombinedGif(job, part, WriteProgress { k, total -> progress(k / total.toFloat()) })
                } else {
                    writeCombinedVideo(job, part, progress)
                }
            }
            true
        } catch (e: InterruptedException) {
            false
        } catch (e: IOException) {
            Log.w(TAG, "Combine to ${target.path} failed", e)
            messages.show(UiMessage(failText(target, e.message ?: e.javaClass.simpleName), long = true))
            false
        } finally {
            running.remove(task)
        }
        when {
            !done -> withContext(Dispatchers.IO) { part.delete() }
            !withContext(Dispatchers.IO) { part.renameTo(target) } -> {
                withContext(Dispatchers.IO) { part.delete() }
                messages.show(UiMessage("Couldn't write ${target.name}", long = true))
            }
            else -> {
                messages.show(saved("Saved ${target.name}", target))
                onSaved(target)
            }
        }
    }

    /**
     * Writes with [write] to `target.part` and renames it; true when the user cancelled. When writing fails,
     * [retry] gets the failure text and its reason, and may give a message with another way to save.
     */
    private suspend fun run(
        r: SaveRequest, ext: String, write: (File, (Float) -> Boolean) -> String?, onSaved: (File, Boolean) -> Unit,
        retry: (String, String) -> UiMessage? = { _, _ -> null },
    ): Boolean {
        if (stopping) return true
        val src = r.sources[0]
        val target = withContext(Dispatchers.IO) {
            r.dir.mkdirs()
            File(r.dir, targetName(r, ext))
        }
        val part = File(target.path + ".part")
        withContext(Dispatchers.IO) { track(part, true) }
        val stop = AtomicBoolean(false)
        val task = SaveTask(target.name) { stop.set(true) }
        task.preparing = true
        running.add(task)
        var cancelled = false
        var note: String? = null
        val done = try {
            note = withContext(Dispatchers.IO) {
                write(part) { f ->
                    if (task.preparing) task.preparing = false
                    task.progress = f
                    stop.get()
                }
            }
            true
        } catch (e: InterruptedException) {
            cancelled = true
            false
        } catch (e: CutException) {
            messages.show(UiMessage(e.message ?: "This cut can't be saved", long = true))
            false
        } catch (e: IOException) {
            Log.w(TAG, "Save of ${src.path} failed", e)
            val why = e.message ?: e.javaClass.simpleName
            val text = failText(target, why)
            messages.show((if (unwritable(target)) null else retry(text, why)) ?: UiMessage(text, long = true))
            false
        } finally {
            running.remove(task)
        }
        if (done) finish(r, part, target, onSaved, note) else withContext(Dispatchers.IO) { part.delete() }
        withContext(Dispatchers.IO) { track(part, false) }
        return cancelled
    }

    private fun saved(text: String, file: File) = UiMessage(text, actionLabel = "Show in folder", long = true, onAction = { showInFolder(file) })

    /** The file manager's window on [file]'s folder with it selected (Dolphin, Nautilus, Thunar, … all take FileManager1). */
    private fun showInFolder(file: File) {
        scope.launch {
            val shown = withContext(Dispatchers.IO) {
                val dbus = Ffmpeg.find("dbus-send") ?: return@withContext false
                // dbus-send splits an array at commas, so they are escaped like the rest of the URI.
                val uri = file.toPath().toUri().toString().replace(",", "%2C")
                try {
                    val p = ProcessBuilder(
                        dbus, "--session", "--print-reply", "--dest=org.freedesktop.FileManager1", "--type=method_call",
                        "/org/freedesktop/FileManager1", "org.freedesktop.FileManager1.ShowItems", "array:string:$uri", "string:",
                    ).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
                    val done = p.waitFor(10, TimeUnit.SECONDS)
                    if (!done) p.destroy()
                    done && p.exitValue() == 0
                } catch (e: IOException) {
                    Log.w(TAG, "Can't ask the file manager to show ${file.path}", e)
                    false
                }
            }
            if (!shown) messages.show("Couldn't show ${file.name} in the file manager")
        }
    }

    private fun unwritable(target: File) = target.parentFile?.canWrite() == false

    /** Why a save failed; a folder that can't be written to is the usual reason, as on Android. */
    private fun failText(target: File, why: String) =
        if (unwritable(target)) "Couldn't save ${target.name}: ${target.parent} can't be written to" else "Couldn't save ${target.name} ($why)"

    private fun targetName(r: SaveRequest, ext: String): String {
        val src = r.sources[0]
        val p = r.part ?: return SaveNames.cutName(src.name, ext) { File(r.dir, it).exists() }
        return SaveNames.partName(src.name, ext, p.index, p.digits) { File(r.dir, it).exists() }
    }

    private suspend fun finish(r: SaveRequest, part: File, target: File, onSaved: (File, Boolean) -> Unit, note: String?) {
        val how = note?.let { " ($it)" }.orEmpty()
        val src = r.sources[0]
        if (!withContext(Dispatchers.IO) { part.renameTo(target) }) {
            withContext(Dispatchers.IO) { part.delete() }
            messages.show(UiMessage("Couldn't write ${target.name}", long = true))
            return
        }
        if (!r.replaceOriginal) {
            onSaved(target, false)
            messages.show(saved("Saved ${target.name}$how", target))
            return
        }
        val replaced = withContext(Dispatchers.IO) {
            val ticket = trash.moveToTrash(src) ?: return@withContext null
            val dest = File(target.parentFile, src.nameWithoutExtension + "." + target.extension)
            val final = if (!dest.exists() && target.renameTo(dest)) dest else target
            ticket to final
        }
        if (replaced == null) {
            onSaved(target, false)
            messages.show(saved("Saved ${target.name}$how; the original couldn't be moved to the trash", target))
            return
        }
        val (ticket, final) = replaced
        onSaved(final, true)
        messages.show(
            UiMessage(
                "Saved ${final.name}$how; the original is in the trash",
                actionLabel = "Undo",
                onAction = {
                    scope.launch(Dispatchers.IO) {
                        // The result keeps its cut name, the original gets its own back.
                        if (final != target) final.renameTo(target)
                        if (trash.restore(ticket) == null) messages.show("Couldn't restore ${src.name}")
                    }
                },
            ),
        )
    }
}
