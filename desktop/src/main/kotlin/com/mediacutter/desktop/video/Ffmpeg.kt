package com.mediacutter.desktop.video

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The ffmpeg and ffprobe programs on the PATH; videos need both. */
object Ffmpeg {
    /** The program [name] on the PATH, or null. */
    internal fun find(name: String): String? = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
        .map { File(it, name) }.firstOrNull { it.isFile && it.canExecute() }?.path

    val ffmpeg: String? = find("ffmpeg")
    val ffprobe: String? = find("ffprobe")
    val available: Boolean get() = ffmpeg != null && ffprobe != null

    /** Encoders this ffmpeg has, read once. */
    val encoders: Set<String> by lazy {
        try {
            run(listOf(ffmpeg ?: return@lazy emptySet(), "-hide_banner", "-encoders")).lines()
                .mapNotNull { l -> l.trim().split(Regex("\\s+")).takeIf { it.size >= 2 && it[0].length == 6 }?.get(1) }.toSet()
        } catch (e: IOException) {
            emptySet()
        }
    }

    /** `-ss` / `-t` value for a time in µs; ffmpeg reads the `us` suffix exactly. */
    fun us(t: Long) = "${t}us"

    fun start(cmd: List<String>): Process = ProcessBuilder(cmd).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null"))).start()

    /** Runs [cmd] to its end and returns its output; throws with the end of its error output when it fails. */
    fun run(cmd: List<String>, isCancelled: () -> Boolean = { false }): String {
        val p = start(cmd)
        val err = Drain(p.errorStream)
        val out = p.inputStream.bufferedReader().readText()
        while (!p.waitFor(100, TimeUnit.MILLISECONDS)) {
            if (isCancelled()) {
                p.destroy()
                throw InterruptedException()
            }
        }
        if (p.exitValue() != 0) throw IOException("${File(cmd[0]).name} failed: ${err.tail()}")
        return out
    }

    /**
     * Runs an ffmpeg [cmd] that has `-progress pipe:1`; its `out_time_us` moves [progress] (0..1,
     * true to cancel) on from [doneUs] of [totalUs]. Throws InterruptedException when cancelled.
     */
    fun runWithProgress(cmd: List<String>, doneUs: Long, totalUs: Long, progress: (Float) -> Boolean) {
        val p = start(cmd)
        val err = Drain(p.errorStream)
        var cancelled = false
        try {
            p.inputStream.bufferedReader().useLines { lines ->
                for (l in lines) {
                    val us = l.removePrefix("out_time_us=").takeIf { it != l }?.toLongOrNull() ?: continue
                    if (progress(((doneUs + us).toFloat() / totalUs.coerceAtLeast(1)).coerceIn(0f, 1f))) {
                        cancelled = true
                        break
                    }
                }
            }
            if (!cancelled) p.waitFor()
        } finally {
            p.destroy()
        }
        if (cancelled) throw InterruptedException()
        if (p.waitFor() != 0) throw IOException("ffmpeg failed: ${err.tail()}")
    }

    /** The video encoder arguments: HEVC when asked and this ffmpeg has it, else H.264. */
    fun videoCodec(hevc: Boolean): List<String> =
        if (hevc && "libx265" in encoders) listOf("-c:v", "libx265", "-tag:v", "hvc1") else listOf("-c:v", "libx264")

    /** `key=value` lines of ffprobe's flat output, the values unquoted. */
    fun flat(text: String): Map<String, String> = text.lines().mapNotNull { l ->
        val i = l.indexOf('=')
        if (i <= 0) null else l.substring(0, i) to l.substring(i + 1).removeSurrounding("\"")
    }.toMap()
}

/** A number for an ffmpeg filter or option: dot decimal, at most six places. */
internal fun num(d: Double) = String.format(Locale.US, "%.6f", d).trimEnd('0').trimEnd('.')

/** Reads a process's error output on its own thread so the process never blocks on it; keeps the last lines. */
class Drain(stream: InputStream, private val onLine: (String) -> Unit = {}) {
    private val last = ArrayDeque<String>()

    private val thread = Thread {
        try {
            stream.bufferedReader().useLines { lines ->
                for (l in lines) {
                    onLine(l)
                    synchronized(last) {
                        last.addLast(l)
                        if (last.size > 8) last.removeFirst()
                    }
                }
            }
        } catch (e: IOException) {
            // The process was stopped on purpose (destroy closes its pipes): nothing more to read.
        }
    }.apply {
        isDaemon = true
        start()
    }

    /** The last lines; waits a moment for the process's last words. */
    fun tail(): String {
        thread.join(1000)
        return synchronized(last) { last.joinToString(" / ").ifEmpty { "no details" } }
    }
}
