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
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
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
 * running app over a Unix socket in `$XDG_RUNTIME_DIR` (else the data folder) and exits.
 */
internal object SingleInstance {
    private val socket = (System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }?.let(::File) ?: Dirs.data)
        .toPath().resolve("media-cutter.sock")

    /** Sends [files] to a running app; false when none listens. */
    fun handOver(files: List<File>): Boolean = try {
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
        val server = try {
            Files.createDirectories(socket.parent)
            // handOver found no one listening, so a socket file here was left by a killed app.
            Files.deleteIfExists(socket)
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(socket)).also {
                Files.setPosixFilePermissions(socket, setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))
            }
        } catch (e: IOException) {
            Log.w(TAG, "Can't listen on $socket: other launches open their own window", e)
            return
        }
        socket.toFile().deleteOnExit()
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
