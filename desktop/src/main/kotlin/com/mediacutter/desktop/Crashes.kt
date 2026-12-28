package com.mediacutter.desktop

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.prefs.Preferences

/**
 * Last resort for uncaught exceptions, as on Android: the report is written to a file, the app
 * starts again on the crash screen, and this process ends. A report whose screen didn't open is
 * shown at the next start.
 */
internal object Crashes {
    private val pending = File(Dirs.data, "crash_pending.txt")
    private val last = File(Dirs.data, "last_crash.txt")
    private val crashing = AtomicBoolean(false)

    /** The crash screen runs: a crash of its own only ends the process, or it would restart forever. */
    @Volatile
    var showing = false

    /** This program's command line without the files it was given, so a restart opens none. */
    private var relaunch: List<String>? = null

    fun install(args: Array<String>) {
        // ProcessHandle gives no arguments on Linux; the kernel's copy has them all, NUL-separated.
        relaunch = try {
            File("/proc/self/cmdline").readText().split('\u0000').dropLast(1 + args.size).takeIf { it.isNotEmpty() }
        } catch (e: IOException) {
            Log.w(TAG, "Can't read this program's command line", e)
            null
        }
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            // A second exception while this one is handled ends the process too.
            if (crashing.compareAndSet(false, true)) {
                Log.w(TAG, "Uncaught exception in ${thread.name}", e)
                if (!showing) {
                    try {
                        pending.parentFile?.mkdirs()
                        pending.writeText(report(thread, e))
                        restart()
                    } catch (t: IOException) {
                        Log.w(TAG, "Couldn't open the crash screen", t)
                    }
                }
            }
            Runtime.getRuntime().halt(10)
        }
    }

    fun hasPending(): Boolean = pending.exists()

    /** The report to show; marks it as seen, so a normal start doesn't show it again. */
    fun takeReport(): String? = try {
        if (pending.exists()) {
            last.delete()
            if (!pending.renameTo(last)) pending.copyTo(last, overwrite = true).also { pending.delete() }
        }
        if (last.exists()) last.readText() else null
    } catch (e: IOException) {
        Log.w(TAG, "Can't read the crash report", e)
        null
    }

    fun restart() {
        ProcessBuilder(relaunch ?: return).inheritIO().start()
    }

    /** The frame tables and analyses; drafts stay. */
    fun clearCache() {
        Dirs.cache.deleteRecursively()
    }

    /** Back to default settings (sensitivity, longest group, save options). */
    fun resetSettings() {
        Preferences.userRoot().node("media-cutter").removeNode()
        // Written now, before the restarted app reads them.
        Preferences.userRoot().flush()
    }

    private fun report(thread: Thread, e: Throwable): String = buildString {
        appendLine("Media Cutter ${System.getProperty("jpackage.app-version") ?: "(not packaged)"}")
        appendLine("${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")}), Java ${System.getProperty("java.version")}")
        appendLine("Time: ${DateFormat.getDateTimeInstance().format(Date())}")
        appendLine("Thread: ${thread.name}")
        appendLine()
        append(e.stackTraceToString())
    }
}

/** The crash screen, as Android's: the report, with ways to start again. */
@OptIn(ExperimentalLayoutApi::class)
internal fun crashScreen() {
    Crashes.showing = true
    val report = Crashes.takeReport() ?: "No crash details were saved."
    // The first line after the header block is the exception itself.
    val summary = report.substringAfter("\n\n", report).lineSequence().firstOrNull().orEmpty()
    application {
        Window(onCloseRequest = ::exitApplication, state = rememberWindowState(size = DpSize(900.dp, 640.dp)), title = "Media Cutter stopped") {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    var copied by remember { mutableStateOf(false) }
                    fun restart() {
                        Crashes.restart()
                        exitApplication()
                    }
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Media Cutter stopped", style = MaterialTheme.typography.headlineSmall)
                        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        Text(
                            "If it keeps happening, reset the settings and clear the cache. Settings go back to " +
                                "defaults; your files and cuts in progress are not touched.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                Crashes.resetSettings()
                                Crashes.clearCache()
                                restart()
                            }) { Text("Reset settings and clear cache") }
                            OutlinedButton(onClick = {
                                Crashes.clearCache()
                                restart()
                            }) { Text("Clear cache only") }
                            OutlinedButton(onClick = ::restart) { Text("Restart") }
                            TextButton(onClick = {
                                Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(report), null)
                                copied = true
                            }) { Text(if (copied) "Copied" else "Copy details") }
                            TextButton(onClick = ::exitApplication) { Text("Close") }
                        }
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth().weight(1f)) {
                            Text(
                                report,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
