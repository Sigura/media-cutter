package com.mediacutter.data.meta

import android.content.Context
import android.util.Log
import com.mediacutter.data.fs.TAG
import com.mediacutter.domain.FrameTable
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Cache of frame tables and their analysis arrays (todo §13.1, rule 6), keyed by path + size +
 * mtime as in Media Viewer, so a sensitivity change or a reopened file needs no decode. One file
 * per source (a 1-hour 30 fps video is ~1.8 MB); files unused for 90 days are removed. Blocking:
 * call on IO. The cache is an optimisation only: every failure reads as a miss.
 */
class MetaStore(context: Context) {
    private val dir = File(context.filesDir, "frames")

    private fun fileFor(path: String, size: Long, mtime: Long): File {
        val md = MessageDigest.getInstance("SHA-1").digest("$path|$size|$mtime".toByteArray())
        return File(dir, md.joinToString("") { "%02x".format(it) } + ".bin")
    }

    fun get(path: String, size: Long, mtime: Long): FrameTable? {
        val f = fileFor(path, size, mtime)
        if (!f.isFile) return null
        return try {
            DataInputStream(BufferedInputStream(f.inputStream(), 64 * 1024)).use { FrameTable.read(it) }.also {
                f.setLastModified(System.currentTimeMillis())
            }
        } catch (e: IOException) {
            Log.w(TAG, "Dropping a broken frame cache for $path", e)
            f.delete()
            null
        }
    }

    fun put(path: String, size: Long, mtime: Long, table: FrameTable) {
        try {
            dir.mkdirs()
            val f = fileFor(path, size, mtime)
            val tmp = File(dir, f.name + ".tmp")
            DataOutputStream(BufferedOutputStream(tmp.outputStream(), 64 * 1024)).use { table.write(it) }
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (e: IOException) {
            Log.w(TAG, "Can't cache frames of $path", e)
        }
    }

    /** Removes cache files unused for 90 days. */
    fun prune() {
        val cutoff = System.currentTimeMillis() - 90L * 24 * 3600 * 1000
        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
    }
}
