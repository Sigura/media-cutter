package com.mediacutter.data.fs

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Originals replaced by a cut (todo §13.1 Replace original, §14 2.3). A file is renamed into a
 * hidden `.mediacutter-trash/` folder next to it, on the same volume, so the move is instant even
 * for huge files. It stays there for [KEEP_MS] and is listed on the home screen with *Restore*;
 * older entries are purged on start. The entries, with the time each was trashed, are kept in a
 * small file. Blocking: call on IO.
 */
class Trash(context: Context) {
    data class Ticket(val original: String, val trashed: String, val time: Long)

    private val pendingFile = File(context.filesDir, "pending_trash.txt")
    private val pending = LinkedHashMap<String, Ticket>()
    private val _items = MutableStateFlow<List<Ticket>>(emptyList())

    /** What can still be restored, newest first. */
    val items: StateFlow<List<Ticket>> = _items.asStateFlow()

    init {
        load()
    }

    /** Returns null (and logs) if the file couldn't be moved. */
    @Synchronized
    fun moveToTrash(path: String): Ticket? {
        val src = File(path)
        val dir = File(src.parentFile, TRASH_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) return null.also { Log.w(TAG, "Can't create ${dir.path}") }
        var dst = File(dir, src.name)
        var n = 1
        while (dst.exists()) dst = File(dir, "${n++}_${src.name}")
        if (!src.renameTo(dst)) return null.also { Log.w(TAG, "Can't move $path to the trash") }
        val t = Ticket(path, dst.path, System.currentTimeMillis())
        pending[t.trashed] = t
        save()
        return t
    }

    /**
     * Moves [t] back. When a file now has the original's name (the cut took it), the original comes
     * back as `name.original.ext`. Returns where it went, or null.
     */
    @Synchronized
    fun restore(t: Ticket): File? {
        val src = File(t.trashed)
        if (!src.exists()) {
            forget(t)
            return null
        }
        val orig = File(t.original)
        var dest = orig
        var n = 1
        while (dest.exists()) {
            val tag = if (n == 1) "original" else "original-$n"
            dest = File(orig.parentFile, "${orig.nameWithoutExtension}.$tag" + (if (orig.extension.isEmpty()) "" else ".${orig.extension}"))
            n++
        }
        if (!src.renameTo(dest)) return null
        forget(t)
        cleanupDir(src.parentFile)
        return dest
    }

    private fun forget(t: Ticket) {
        pending.remove(t.trashed)
        save()
    }

    private fun cleanupDir(dir: File?) {
        if (dir != null && dir.name == TRASH_DIR && dir.list()?.isEmpty() == true) dir.delete()
    }

    private fun save() {
        _items.value = pending.values.sortedByDescending { it.time }
        try {
            pendingFile.writeText(pending.values.joinToString("\n") { "${it.time}\t${it.trashed}\t${it.original}" })
        } catch (e: Exception) {
            Log.w(TAG, "Can't save trash list", e)
        }
    }

    /** Reads the entries and purges those older than [KEEP_MS] or gone. */
    private fun load() {
        val lines = try {
            if (pendingFile.exists()) pendingFile.readLines() else emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Can't read trash list", e)
            emptyList()
        }
        val now = System.currentTimeMillis()
        for (line in lines) {
            val p = line.split('\t')
            // Lines without a time are from before entries were kept: purge them.
            val t = if (p.size == 3) p[0].toLongOrNull()?.let { Ticket(p[2], p[1], it) } else null
            val path = t?.trashed ?: line
            if (path.isBlank()) continue
            val f = File(path)
            if (t != null && now - t.time < KEEP_MS && f.exists()) {
                pending[t.trashed] = t
            } else {
                if (f.exists() && !f.deleteRecursively()) Log.w(TAG, "Couldn't purge $path")
                cleanupDir(f.parentFile)
            }
        }
        save()
    }

    companion object {
        const val TRASH_DIR = ".mediacutter-trash"
        const val KEEP_MS = 7L * 24 * 3600 * 1000
    }
}
