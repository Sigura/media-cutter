package com.mediacutter.desktop

import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.format.DateTimeFormatter

/**
 * The desktop trash of the FreeDesktop.org Trash spec: the home trash (`~/.local/share/Trash`) for
 * files on its file system, else the trash at the top of the file's own one (`.Trash/$uid` when the
 * admin made `.Trash`, else `.Trash-$uid`), so the move is a rename however large the file. What it
 * moved is listed in [listFile] for the home screen's *Restore* for [KEEP_MS], as on Android; the
 * trash itself keeps the files until it is emptied.
 */
class DesktopTrash(private val home: File, private val listFile: File) {
    class Ticket(val original: File, val trashed: File, val info: File, val time: Long)

    private val _items = MutableStateFlow<List<Ticket>>(emptyList())

    /** What can still be restored, newest first. */
    val items: StateFlow<List<Ticket>> = _items.asStateFlow()

    /** Reads the list, without the entries older than [KEEP_MS] or no longer in the trash. Blocking. */
    @Synchronized
    fun load() {
        val now = System.currentTimeMillis()
        val lines = try {
            if (listFile.exists()) listFile.readLines() else emptyList()
        } catch (e: IOException) {
            Log.w(TAG, "Can't read the list of replaced originals", e)
            emptyList()
        }
        _items.value = lines.mapNotNull { l ->
            val p = l.split('\t')
            if (p.size != 4) return@mapNotNull null
            // Paths are URL-encoded: a file name may hold a tab or a newline.
            fun f(i: Int) = File(URLDecoder.decode(p[i], Charsets.UTF_8))
            val t = Ticket(f(1), f(2), f(3), p[0].toLongOrNull() ?: return@mapNotNull null)
            t.takeIf { now - it.time < KEEP_MS && it.trashed.exists() }
        }.sortedByDescending { it.time }
        save()
    }

    private fun save() {
        try {
            listFile.parentFile?.mkdirs()
            listFile.writeText(_items.value.joinToString("\n") { t -> listOf(t.original, t.trashed, t.info).joinToString("\t", "${t.time}\t") { URLEncoder.encode(it.path, Charsets.UTF_8) } })
        } catch (e: IOException) {
            Log.w(TAG, "Can't save the list of replaced originals", e)
        }
    }

    /** Moves [file] to the trash; null when it can't. Blocking. */
    @Synchronized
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
                Ticket(abs, trashed, info, System.currentTimeMillis()).also {
                    _items.value = listOf(it) + _items.value
                    save()
                }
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

    /**
     * Puts the file back where it was; when a file now has its name (the cut took it), as
     * `name.original.ext`, as on Android. Returns where it went, or null. Blocking.
     */
    @Synchronized
    fun restore(t: Ticket): File? {
        if (!t.trashed.exists()) {
            forget(t)
            return null
        }
        val orig = t.original
        var dest = orig
        var n = 1
        while (dest.exists()) {
            val tag = if (n == 1) "original" else "original-$n"
            dest = File(orig.parentFile, "${orig.nameWithoutExtension}.$tag" + (if (orig.extension.isEmpty()) "" else ".${orig.extension}"))
            n++
        }
        if (!t.trashed.renameTo(dest)) return null
        t.info.delete()
        forget(t)
        return dest
    }

    private fun forget(t: Ticket) {
        _items.value = _items.value.filter { it.trashed != t.trashed }
        save()
    }

    companion object {
        const val KEEP_MS = 7L * 24 * 3600 * 1000

        fun home(): DesktopTrash = DesktopTrash(File(Dirs.data.parentFile, "Trash"), File(Dirs.data, "replaced.txt"))
    }
}
