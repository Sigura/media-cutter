package com.mediacutter.desktop.video

import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import java.io.File
import java.io.IOException
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.LineUnavailableException
import javax.sound.sampled.SourceDataLine

/** Where decoded sound goes: 48 kHz 16-bit stereo PCM, little-endian. */
interface PcmSink {
    /** Blocks while the device's buffer is full. */
    fun write(b: ByteArray, n: Int)
    /** Sample frames the device has played. */
    val playedFrames: Long
    /** Waits until everything written has played. */
    fun drain()
    fun close()

    companion object {
        const val RATE = 48_000
        val FORMAT = AudioFormat(RATE.toFloat(), 16, 2, true, false)

        @Volatile private var warned = false

        /** The default sound output, or null when there is none (then the preview plays silent). */
        fun open(): PcmSink? = try {
            val line = AudioSystem.getSourceDataLine(FORMAT)
            // A fifth of a second of buffer: enough not to stutter, little enough to stop at once.
            line.open(FORMAT, RATE / 5 * 4)
            line.start()
            LineSink(line)
        } catch (e: LineUnavailableException) {
            noLine(e)
        } catch (e: IllegalArgumentException) {
            noLine(e)
        }

        private fun noLine(e: Exception): PcmSink? {
            if (!warned) Log.w(TAG, "No sound output: the preview plays without sound", e)
            warned = true
            return null
        }
    }
}

private class LineSink(private val line: SourceDataLine) : PcmSink {
    override fun write(b: ByteArray, n: Int) {
        line.write(b, 0, n)
    }

    override val playedFrames: Long get() = line.longFramePosition

    override fun drain() = line.drain()

    override fun close() {
        line.stop()
        line.flush()
        line.close()
    }
}

/**
 * The sound of [file] from [fromUs] (container time) decoded by ffmpeg into a [PcmSink], on its
 * own thread. Its [clockUs] is what the picture follows while it plays.
 */
class AudioOut(file: File, private val fromUs: Long, private val sink: PcmSink) {
    @Volatile private var done = false
    private val process: Process = Ffmpeg.start(
        listOf(
            Ffmpeg.ffmpeg!!, "-hide_banner", "-v", "error", "-nostdin", "-seek_timestamp", "1", "-ss", Ffmpeg.us(fromUs), "-i", file.path,
            "-vn", "-map", "0:a:0", "-f", "s16le", "-ac", "2", "-ar", "${PcmSink.RATE}", "-",
        ),
    )

    init {
        val err = Drain(process.errorStream)
        Thread({
            val buf = ByteArray(8192)
            try {
                process.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        sink.write(buf, n)
                    }
                }
                if (process.waitFor() == 0) sink.drain() else if (!done) Log.w(TAG, "Sound of ${file.path} stopped: ${err.tail()}")
            } catch (e: IOException) {
                // close() destroys the process, which ends the read; anything else is worth a line in the log.
                if (!done) Log.w(TAG, "Sound of ${file.path} stopped", e)
            } finally {
                done = true
            }
        }, "preview-sound").apply { isDaemon = true }.start()
    }

    /** The container time the sound has played up to; null once it has ended or failed. */
    fun clockUs(): Long? = if (done) null else fromUs + sink.playedFrames * 1_000_000 / PcmSink.RATE

    fun close() {
        done = true
        process.destroy()
        sink.close()
    }
}
