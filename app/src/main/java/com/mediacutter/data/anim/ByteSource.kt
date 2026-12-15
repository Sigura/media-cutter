package com.mediacutter.data.anim

import java.io.File
import java.io.RandomAccessFile

/** Random access to a file's bytes, so the readers run on byte arrays in tests. */
interface ByteSource {
    val size: Long

    /** Reads up to [len] bytes at [pos]; fewer only at the end. */
    fun read(pos: Long, buf: ByteArray, off: Int = 0, len: Int = buf.size): Int
}

class ArraySource(private val bytes: ByteArray) : ByteSource {
    override val size: Long get() = bytes.size.toLong()

    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (pos >= bytes.size || pos < 0) return 0
        val n = minOf(len.toLong(), bytes.size - pos).toInt()
        System.arraycopy(bytes, pos.toInt(), buf, off, n)
        return n
    }
}

/**
 * A file through one 64 KB window: walking Matroska clusters reads thousands of 12-byte headers,
 * mostly close together; larger reads go to the file directly.
 */
class FileSource(file: File) : ByteSource, AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()
    private val window = ByteArray(WINDOW)
    private var windowPos = -1L
    private var windowLen = 0

    override fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (pos >= size || pos < 0) return 0
        if (len > WINDOW / 4) return readDirect(pos, buf, off, len)
        if (windowPos < 0 || pos < windowPos || pos + len > windowPos + windowLen) {
            windowLen = readDirect(pos, window, 0, minOf(WINDOW.toLong(), size - pos).toInt())
            windowPos = pos
        }
        val n = minOf(len.toLong(), windowPos + windowLen - pos).toInt().coerceAtLeast(0)
        System.arraycopy(window, (pos - windowPos).toInt(), buf, off, n)
        return n
    }

    private fun readDirect(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        raf.seek(pos)
        var done = 0
        while (done < len) {
            val n = raf.read(buf, off + done, len - done)
            if (n <= 0) break
            done += n
        }
        return done
    }

    override fun close() = raf.close()

    private companion object {
        const val WINDOW = 64 * 1024
    }
}
