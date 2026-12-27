package com.mediacutter.desktop

import androidx.compose.runtime.mutableStateListOf
import com.mediacutter.data.Messages
import com.mediacutter.data.UiMessage
import com.mediacutter.data.anim.CutException
import com.mediacutter.data.anim.WriteProgress
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.media.AnimInfo
import com.mediacutter.data.media.SkiaWebpEncoder
import com.mediacutter.data.save.SavePart
import com.mediacutter.data.save.SaveRequest
import com.mediacutter.data.save.SaveTask
import com.mediacutter.data.save.writeAnimated
import com.mediacutter.domain.AnimPlan
import com.mediacutter.domain.Cut
import com.mediacutter.domain.FramePos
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
 * Saves animated cuts next to the first source, as the Android app does: written to `name.part`
 * and renamed when complete; *Replace original* moves the original to the desktop trash.
 */
class DesktopSaves(private val scope: CoroutineScope, private val messages: Messages, private val trash: DesktopTrash) {
    val running = mutableStateListOf<SaveTask>()

    /** [onSaved] gets each saved file and whether it replaced the original. */
    fun save(r: SaveRequest, eachBlock: Boolean, onSaved: (File, Boolean) -> Unit) {
        val infos = r.anims.map { it ?: return messages.show("Only animations can be joined with animations") }
        if (infos.any { it.kind != infos[0].kind }) return messages.show("An animation can only be joined with one of the same format")
        if (!eachBlock) {
            val frames = AnimPlan.keptFrames(r.cut)
            if (frames.isEmpty()) return messages.show("Everything is removed: there is nothing to save")
            scope.launch { run(r, infos, frames, onSaved) }
            return
        }
        val kept = r.cut.segments.filter { !it.removed }
        if (kept.isEmpty()) return messages.show("Everything is removed: there is nothing to save")
        val digits = maxOf(2, kept.size.toString().length)
        scope.launch {
            for ((k, s) in kept.withIndex()) {
                val one = r.copy(cut = Cut(listOf(s)), replaceOriginal = false, part = SavePart(k + 1, digits))
                if (run(one, infos, AnimPlan.keptFrames(one.cut), onSaved)) break
            }
        }
    }

    /** True when the user cancelled it. */
    private suspend fun run(r: SaveRequest, infos: List<AnimInfo>, frames: List<FramePos>, onSaved: (File, Boolean) -> Unit): Boolean {
        val src = r.sources[0]
        val kind = infos[0].kind
        val target = withContext(Dispatchers.IO) {
            r.dir.mkdirs()
            File(r.dir, targetName(r, kind.ext))
        }
        val part = File(target.path + ".part")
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
            withContext(Dispatchers.IO) { writeAnimated(r.sources, infos, kind, frames, fades, part, progress, SkiaWebpEncoder) }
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
