package com.mediacutter.desktop

import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The desktop trash of the FreeDesktop.org Trash spec: the home trash (`~/.local/share/Trash`) for
 * files on its file system, else the trash at the top of the file's own one (`.Trash/$uid` when the
 * admin made `.Trash`, else `.Trash-$uid`), so the move is a rename however large the file.
 */
class DesktopTrash(private val home: File) {
    class Ticket(val original: File, val trashed: File, val info: File)

    /** Moves [file] to the trash; null when it can't. Blocking. */
    fun moveToTrash(file: File): Ticket? {
        val abs = file.absoluteFile
        return try {
            val store = Files.getFileStore(abs.toPath())
            home.mkdirs()
            if (Files.getFileStore(home.toPath()) == store) return moveInto(home, abs, abs.path)
            val top = topDir(abs.toPath())
            val trash = topTrash(top.toFile())
            moveInto(trash, abs, top.relativize(abs.toPath()).toString())
        } catch (e: IOException) {
            Log.w(TAG, "Can't move ${abs.path} to the trash", e)
            null
        }
    }

    /** Moves [abs] into [trash]; [path] is what the info file names (relative in a top trash). */
    private fun moveInto(trash: File, abs: File, path: String): Ticket? {
        val files = File(trash, "files")
        val infoDir = File(trash, "info")
        if (!files.isDirectory && !files.mkdirs() || !infoDir.isDirectory && !infoDir.mkdirs()) return null
        var name = abs.name
        var n = 1
        while (File(files, name).exists() || File(infoDir, "$name.trashinfo").exists()) {
            name = "${abs.nameWithoutExtension}.${++n}" + if (abs.extension.isEmpty()) "" else ".${abs.extension}"
        }
        val info = File(infoDir, "$name.trashinfo")
        val encoded = path.split('/').joinToString("/") { URLEncoder.encode(it, Charsets.UTF_8).replace("+", "%20") }
        return try {
            info.writeText("[Trash Info]\nPath=$encoded\nDeletionDate=${LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME).substringBefore('.')}\n")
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

    /** The mount point of [file]: the last folder up from it on the same file system. */
    private fun topDir(file: Path): Path {
        val store = Files.getFileStore(file)
        var top = file.parent
        while (true) {
            val up = top.parent ?: return top
            if (Files.getFileStore(up) != store) return top
            top = up
        }
    }

    /** The spec's trash at [top] for this user, made if needed; throws when it can't be made. */
    private fun topTrash(top: File): File {
        val uid = Files.getAttribute(File(System.getProperty("user.home")).toPath(), "unix:uid") as Int
        val shared = File(top, ".Trash").toPath()
        // An admin-made .Trash must be a real folder with the sticky bit, or it isn't safe to use.
        if (Files.isDirectory(shared, LinkOption.NOFOLLOW_LINKS) && (Files.getAttribute(shared, "unix:mode") as Int) and 0x200 != 0) {
            val own = File(shared.toFile(), "$uid")
            if (own.isDirectory || own.mkdir()) return own
        }
        val own = File(top, ".Trash-$uid")
        if (own.isDirectory) return own
        Files.createDirectory(own.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        return own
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
