package com.mediacutter.desktop

import androidx.compose.ui.window.FrameWindowScope
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import java.awt.FileDialog
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.URI
import java.net.URISyntaxException
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import kotlin.concurrent.thread

private val OPENABLE = setOf("gif", "webp", "png", "apng", "mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "ts", "mts", "m2ts", "mpg", "mpeg", "wmv", "flv")

/** A dropped file's `file:` URI as a file; null for anything else. */
internal fun fileOf(uri: String): File? = try {
    File(URI(uri))
} catch (e: URISyntaxException) {
    null
} catch (e: IllegalArgumentException) {
    null
}

/** The system's file chooser; null when cancelled. */
internal fun FrameWindowScope.chooseFile(title: String): File? {
    val d = FileDialog(window, title, FileDialog.LOAD)
    d.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in OPENABLE }
    d.isVisible = true
    val name = d.file ?: return null
    return File(d.directory, name)
}

/** The system's file chooser with several files picked; empty when cancelled. */
internal fun FrameWindowScope.chooseFiles(title: String): List<File> {
    val d = FileDialog(window, title, FileDialog.LOAD)
    d.isMultipleMode = true
    d.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in OPENABLE }
    d.isVisible = true
    return d.files.toList()
}

/**
 * One window per user: a later launch (*Open with* from the file manager) hands its files to the
 * running app over a Unix socket in `$XDG_RUNTIME_DIR` (else a private folder in the data folder)
 * and exits. The running app holds a lock next to the socket for as long as it runs; the system
 * drops the lock when the process dies, even when killed.
 */
internal object SingleInstance {
    private val dir = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }?.let(::File)?.toPath()
        ?: File(Dirs.data, "run").toPath()
    private val socket = dir.resolve("media-cutter.sock")
    private var server: ServerSocketChannel? = null

    // Kept referenced: an unreachable channel is closed by the GC, which would drop the lock.
    private var lock: FileLock? = null

    /**
     * True when a running app took [files]: this launch then exits. Otherwise this one becomes the
     * running app and [listen] takes later launches. Blocking: waits for an app that is still starting.
     */
    fun handOverOrClaim(files: List<File>): Boolean {
        val held = try {
            Files.createDirectories(dir)
            if (System.getenv("XDG_RUNTIME_DIR").isNullOrBlank()) Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
            FileChannel.open(dir.resolve("media-cutter.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).tryLock()
        } catch (e: IOException) {
            Log.w(TAG, "No single window: can't lock in $dir", e)
            return false
        }
        if (held == null) {
            // Another app runs or is starting: it binds the socket right after taking the lock.
            repeat(100) {
                if (send(files)) return true
                Thread.sleep(100)
            }
            Log.w(TAG, "The running app doesn't answer on $socket: this launch opens its own window")
            return false
        }
        lock = held
        server = try {
            // Only the lock holder binds, so a socket file here was left by an app that is gone.
            Files.deleteIfExists(socket)
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(socket)).also {
                Files.setPosixFilePermissions(socket, setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))
            }
        } catch (e: IOException) {
            Log.w(TAG, "Can't listen on $socket: other launches open their own window", e)
            null
        }
        socket.toFile().deleteOnExit()
        return false
    }

    private fun send(files: List<File>): Boolean = try {
        SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
            ch.connect(UnixDomainSocketAddress.of(socket))
            // NUL can't be part of a path; a newline can.
            Channels.newOutputStream(ch).write(files.joinToString("\u0000") { it.absolutePath }.toByteArray())
        }
        true
    } catch (e: IOException) {
        false
    }

    /** Takes the files of later launches; [onFiles] runs on a background thread, possibly with none (raise the window). */
    fun listen(onFiles: (List<File>) -> Unit) {
        val server = server ?: return
        thread(isDaemon = true, name = "single-instance") {
            while (true) {
                val text = try {
                    server.accept().use { Channels.newInputStream(it).readBytes().toString(Charsets.UTF_8) }
                } catch (e: IOException) {
                    Log.w(TAG, "A launch couldn't hand over its files", e)
                    continue
                }
                onFiles(text.split('\u0000').filter { it.isNotEmpty() }.map(::File))
            }
        }
    }
}
