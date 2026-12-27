package com.mediacutter.desktop

import com.mediacutter.data.save.CombineJob
import com.mediacutter.data.save.writeCombinedGif
import com.mediacutter.desktop.video.writeCombinedVideo
import com.mediacutter.domain.CombineKind
import androidx.compose.runtime.mutableStateListOf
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Saves cuts next to the first source, as the Android app does (videos through ffmpeg): written to `name.part`
 * and renamed when complete; *Replace original* moves the original to the desktop trash.
 */
class DesktopSaves(
    private val scope: CoroutineScope,
    private val messages: Messages,
    private val trash: DesktopTrash,
    /** *Save as HEVC*, read at each save. */
    private val hevc: () -> Boolean,
) {
    val running = mutableStateListOf<SaveTask>()

    /** [onSaved] gets each saved file and whether it replaced the original. */
    fun save(r: SaveRequest, eachBlock: Boolean, onSaved: (File, Boolean) -> Unit) {
        if (r.anims.all { it == null }) return saveVideo(r, eachBlock, onSaved)
        val infos = r.anims.map { it ?: return messages.show("Only animations can be joined with animations") }
        if (infos.any { it.kind != infos[0].kind }) return messages.show("An animation can only be joined with one of the same format")
        val kind = infos[0].kind
        fun write(one: SaveRequest): (File, (Float) -> Boolean) -> Unit = { part, progress ->
            val frames = AnimPlan.keptFrames(one.cut)
            val fades = if (one.smoothSeams) Seams.fades(one.cut, frames) else emptyMap()
            writeAnimated(one.sources, infos, kind, frames, fades, part, WriteProgress { k, total -> progress(k / total.toFloat()) }, SkiaWebpEncoder)
        }
        if (!eachBlock) {
            if (AnimPlan.keptFrames(r.cut).isEmpty()) return messages.show("Everything is removed: there is nothing to save")
            scope.launch { run(r, kind.ext, write(r), onSaved) }
            return
        }
        eachBlock(r) { one -> run(one, kind.ext, write(one), onSaved) }
    }

    private fun saveVideo(r: SaveRequest, eachBlock: Boolean, onSaved: (File, Boolean) -> Unit) {
        if (!Ffmpeg.available) return messages.show("Videos need ffmpeg, which isn't installed")
        if (r.smoothSeams) messages.show("Smoothing seams isn't available for videos on the desktop yet: saving without it")
        fun write(one: SaveRequest, clips: List<Clip>): (File, (Float) -> Boolean) -> Unit = { part, progress ->
            // A clip from a file without sound would leave the joined sound track short: then there is none.
            val sound = one.hasSound && !one.withoutSound && one.sources.distinct().all { FfmpegVideoReader(it.path).info().hasAudio }
            FfmpegSave(one, clips, hevc()).write(part, sound, progress)
        }
        if (!eachBlock) {
            val clips = ExportPlan.clips(r.cut, r.tables::get, r.keyframes)
            if (clips.isEmpty()) {
                return messages.show(
                    if (r.cut.segments.all { it.removed }) "Everything is removed: there is nothing to save"
                    else "No kept block reaches a keyframe: save it exact instead",
                )
            }
            scope.launch { run(r, "mp4", write(r, clips), onSaved) }
            return
        }
        eachBlock(r) { one ->
            val clips = ExportPlan.clips(one.cut, one.tables::get, one.keyframes)
            clips.isNotEmpty() && run(one, "mp4", write(one, clips), onSaved)
        }
    }

    /** *Each kept block as its own file*: [each] saves one, true when the user cancelled. */
    private fun eachBlock(r: SaveRequest, each: suspend (SaveRequest) -> Boolean) {
        val kept = r.cut.segments.filter { !it.removed }
        if (kept.isEmpty()) return messages.show("Everything is removed: there is nothing to save")
        val digits = maxOf(2, kept.size.toString().length)
        scope.launch {
            for ((k, s) in kept.withIndex()) {
                if (each(r.copy(cut = Cut(listOf(s)), replaceOriginal = false, part = SavePart(k + 1, digits)))) break
            }
        }
    }

    /** Writes a *Combine* plan to its target (over an earlier result of the same files); [onSaved] gets the file. */
    fun combine(job: CombineJob, onSaved: (File) -> Unit) {
        scope.launch {
            val target = job.target
            val part = File(target.path + ".part")
            val stop = AtomicBoolean(false)
            val task = SaveTask(target.name) { stop.set(true) }
            running.add(task)
            val progress = { f: Float ->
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
                messages.show(UiMessage("Couldn't save ${target.name} (${e.message ?: e.javaClass.simpleName})", long = true))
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
                    messages.show(UiMessage("Saved ${target.name}", long = true))
                    onSaved(target)
                }
            }
        }
    }

    /** Writes with [write] to `target.part` and renames it; true when the user cancelled. */
    private suspend fun run(r: SaveRequest, ext: String, write: (File, (Float) -> Boolean) -> Unit, onSaved: (File, Boolean) -> Unit): Boolean {
        val src = r.sources[0]
        val target = withContext(Dispatchers.IO) {
            r.dir.mkdirs()
            File(r.dir, targetName(r, ext))
        }
        val part = File(target.path + ".part")
        val stop = AtomicBoolean(false)
        val task = SaveTask(target.name) { stop.set(true) }
        running.add(task)
        var cancelled = false
        val done = try {
            withContext(Dispatchers.IO) {
                write(part) { f ->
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
            messages.show(UiMessage(if (target.parentFile?.canWrite() == false) "Couldn't save ${target.name}: ${target.parent} can't be written to" else "Couldn't save ${target.name} ($why)", long = true))
            false
        } finally {
            running.remove(task)
        }
        if (done) finish(r, part, target, onSaved) else withContext(Dispatchers.IO) { part.delete() }
        return cancelled
    }

    private fun targetName(r: SaveRequest, ext: String): String {
        val src = r.sources[0]
        val p = r.part ?: return SaveNames.cutName(src.name, ext) { File(r.dir, it).exists() }
        return SaveNames.partName(src.name, ext, p.index, p.digits) { File(r.dir, it).exists() }
    }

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
            val ticket = trash.moveToTrash(src) ?: return@withContext null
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
                "Saved ${final.name}; the original is in the trash",
                actionLabel = "Undo",
                onAction = {
                    scope.launch(Dispatchers.IO) {
                        // The result keeps its cut name, the original gets its own back.
                        if (final != target) final.renameTo(target)
                        if (!trash.restore(ticket)) messages.show("Couldn't restore ${src.name}")
                    }
                },
            ),
        )
    }
}
