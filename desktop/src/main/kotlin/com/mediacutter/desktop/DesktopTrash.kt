package com.mediacutter.desktop

import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The desktop trash of the FreeDesktop.org Trash spec, in the home trash only (`~/.local/share/Trash`):
 * a file on another file system can't be renamed there, so it isn't moved.
 */
class DesktopTrash(private val home: File) {
    class Ticket(val original: File, val trashed: File, val info: File)

    /** Moves [file] to the trash; null when it can't. Blocking. */
    fun moveToTrash(file: File): Ticket? {
        val files = File(home, "files")
        val infoDir = File(home, "info")
        if (!files.isDirectory && !files.mkdirs() || !infoDir.isDirectory && !infoDir.mkdirs()) return null
        val abs = file.absoluteFile
        var name = abs.name
        var n = 1
        while (File(files, name).exists() || File(infoDir, "$name.trashinfo").exists()) {
            name = "${abs.nameWithoutExtension}.${++n}" + if (abs.extension.isEmpty()) "" else ".${abs.extension}"
        }
        val info = File(infoDir, "$name.trashinfo")
        val path = abs.path.split('/').joinToString("/") { URLEncoder.encode(it, Charsets.UTF_8).replace("+", "%20") }
        return try {
            info.writeText("[Trash Info]\nPath=$path\nDeletionDate=${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME).substringBefore('.')}\n")
            val trashed = File(files, name)
            if (abs.renameTo(trashed)) {
                Ticket(abs, trashed, info)
            } else {
                info.delete()
                null
            }
        } catch (e: IOException) {
            Log.w(TAG, "Can't move ${abs.path} to the trash", e)
            info.delete()
            null
        }
    }

    /** Puts the file back where it was; false when that path is taken or the move fails. */
    fun restore(t: Ticket): Boolean {
        if (t.original.exists() || !t.trashed.renameTo(t.original)) return false
        t.info.delete()
        return true
    }

    companion object {
        fun home(): DesktopTrash = DesktopTrash(File(Dirs.data.parentFile, "Trash"))
    }
}
