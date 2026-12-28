package com.mediacutter.desktop

import androidx.compose.ui.window.FrameWindowScope
import java.awt.FileDialog
import java.io.File
import java.net.URI
import java.net.URISyntaxException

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
