package com.mediacutter.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.text.font.FontFamily
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.net.URI
import java.net.URISyntaxException
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.mediacutter.data.Messages
import com.mediacutter.data.fs.Drafts
import com.mediacutter.data.fs.Log
import com.mediacutter.data.fs.TAG
import com.mediacutter.data.media.CombineProbe
import com.mediacutter.data.media.Probed
import com.mediacutter.domain.Combine
import com.mediacutter.domain.CombineAnalysis
import com.mediacutter.domain.CombineRules
import com.mediacutter.domain.Layout
import com.mediacutter.ui.combine.AppendDialog
import com.mediacutter.ui.combine.CombineScreen
import com.mediacutter.ui.combine.CombineSession
import com.mediacutter.data.media.Opened
import com.mediacutter.data.media.Source
import com.mediacutter.data.media.Sources
import com.mediacutter.data.media.Thumbs
import com.mediacutter.data.media.VideoReader
import com.mediacutter.data.meta.MetaStore
import com.mediacutter.desktop.video.Ffmpeg
import com.mediacutter.desktop.video.FfmpegPlayer
import com.mediacutter.desktop.video.FfmpegVideoReader
import com.mediacutter.ui.CutsInProgress
import com.mediacutter.ui.SettingsScreen
import com.mediacutter.ui.cut.CutActions
import com.mediacutter.ui.cut.CutEditor
import com.mediacutter.ui.cut.CutScreen
import com.mediacutter.ui.cut.LocalThumbs
import com.mediacutter.ui.cut.Preview
import com.mediacutter.ui.cut.SaveDialog
import com.mediacutter.ui.cut.SaveProgress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.prefs.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

private sealed interface Screen {
    data object Home : Screen
    data class Opening(val name: String, val progress: Float = 0f) : Screen
    class Editing(val editor: CutEditor) : Screen
    class Combining(val session: CombineSession) : Screen
}

/** The desktop app: the Android app's editor on videos (through ffmpeg) and animated GIF, WebP and APNG files. */
private class DesktopApp {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val meta = MetaStore(File(Dirs.cache, "frames"))
    val drafts: Drafts = PropertiesDrafts(File(Dirs.data, "drafts"))
    val settings = DesktopSettings()
    val messages = Messages()
    val trash = DesktopTrash.home()
    val saves = DesktopSaves(scope, messages, trash, File(Dirs.data, "saving"), hevc = { settings.value.value.hevc })

    /** Puts a replaced original back from the trash. */
    fun restore(t: DesktopTrash.Ticket) {
        scope.launch {
            val back = withContext(Dispatchers.IO) { trash.restore(t) }
            messages.show(if (back != null) "Restored ${back.name}" else "Couldn't restore ${t.original.name}")
        }
    }

    /** Closing was asked for while a save runs: the question is shown. */
    var closeAsked by mutableStateOf(false)

    /** Saves the open cut as a draft, then [exit]s. */
    fun quit(exit: () -> Unit) {
        val e = (screen as? Screen.Editing)?.editor
        if (e == null) exit() else scope.launch { e.saveDraftNow().join(); exit() }
    }

    /**
     * Keeps the computer from sleeping or going idle while a save runs, through systemd's inhibitor
     * (where there is one); null when it can't. The inhibitor holds for as long as `cat` reads this
     * process's pipe, so it ends with the process even when it is killed.
     */
    fun inhibitSleep(): Process? {
        val inhibit = Ffmpeg.find("systemd-inhibit") ?: return null
        return try {
            ProcessBuilder(inhibit, "--what=idle:sleep", "--who=Media Cutter", "--why=Saving a cut", "--mode=block", "cat")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        } catch (e: IOException) {
            Log.w(TAG, "Can't keep the computer awake during the save", e)
            null
        }
    }

    /** Closes once no save runs; with [stop], after cancelling them. */
    fun quitAfterSaves(stop: Boolean, exit: () -> Unit) {
        closeAsked = false
        if (stop) saves.stopAll()
        scope.launch {
            snapshotFlow { saves.busy }.first { !it }
            quit(exit)
        }
    }

    /** Videos open through ffmpeg; without it they say so. */
    private val videoReader: ((String) -> VideoReader)? = if (Ffmpeg.available) ::FfmpegVideoReader else null

    var screen by mutableStateOf<Screen>(Screen.Home)
    var settingsOpen by mutableStateOf(false)
    val cuts = CutsInProgress(scope, drafts, meta, messages, videoReader)
    private var openJob: Job? = null

    fun open(file: File, afterOpen: ((CutEditor) -> Unit)? = null) {
        openJob?.cancel()
        closeEditor()
        closeCombine()
        screen = Screen.Opening(file.name)
        openJob = scope.launch {
            val job = coroutineContext[Job]
            val report = { p: Float ->
                scope.launch { (screen as? Screen.Opening)?.let { screen = it.copy(progress = p) } }
                Unit
            }
            val (opened, draft) = try {
                withContext(Dispatchers.IO) {
                    val o = Sources.open(file, meta, videoReader, isCancelled = { job?.isActive != true }, progress = report)
                    o to cuts.of(file, o)
                }
            } catch (e: InterruptedException) {
                screen = Screen.Home
                return@launch
            }
            when (opened) {
                is Opened.Unsupported -> {
                    screen = Screen.Home
                    messages.show(opened.message)
                }
                is Opened.Ok -> {
                    val editor = CutEditor(
                        scope, meta, drafts, opened.source, opened.table, settings.value.value,
                        onSettings = settings::update, draft = draft,
                    )
                    screen = Screen.Editing(editor)
                    if (draft != null && draft.sources.size > 1) cuts.restore(editor, draft) { appended?.invoke() }
                    afterOpen?.invoke(editor)
                }
            }
        }
    }

    fun cancelOpening() {
        openJob?.cancel()
        screen = Screen.Home
    }

    /**
     * Files *Add a file* or a drop brought, waiting in [appendChoice]: added to the cut ([addRefused]
     * says why they can't be), or combined with the open file(s) through *Combine*.
     */
    class AppendChoice(
        val editor: CutEditor,
        val files: List<File>,
        val opened: List<Opened>,
        val probed: List<Probed>,
        val analysis: CombineAnalysis,
        val addRefused: String?,
    )

    /** Shown over the editor as a question; null when nothing is asked. */
    var appendChoice by mutableStateOf<AppendChoice?>(null)
        private set

    /** The name of the file being read before the question; null otherwise. */
    var appendReading by mutableStateOf<String?>(null)
        private set

    /** Reads [files], then asks how they join the open cut: added to it in order, or combined. */
    fun append(editor: CutEditor, files: List<File>) {
        if (files.isEmpty() || appendReading != null || appendChoice != null) return
        scope.launch {
            appendReading = files[0].name
            val (opened, probed, analysis) = try {
                withContext(Dispatchers.IO) {
                    val opened = files.map { f ->
                        scope.launch { appendReading = f.name }
                        Sources.open(f, meta, videoReader, isCancelled = { false })
                    }
                    val probed = (editor.sources.map { it.file } + files).map { CombineProbe.probe(it, meta, videoReader, { false }) }
                    Triple(opened, probed, Combine.analyse(probed.map { it.input }, CombineRules()))
                }
            } catch (e: IOException) {
                Log.w(TAG, "Can't read $files", e)
                messages.show("Can't read this file: ${e.message ?: e.javaClass.simpleName}")
                return@launch
            } finally {
                appendReading = null
            }
            if ((screen as? Screen.Editing)?.editor !== editor) return@launch
            val refused = opened.firstNotNullOfOrNull(editor::appendRefusal)
            if (refused != null && !analysis.sideBySide.possible && !analysis.oneAfter.possible) {
                messages.show(refused)
                return@launch
            }
            appendChoice = AppendChoice(editor, files, opened, probed, analysis, refused)
        }
    }

    /** *Add to this cut*: the files join the cut in order; the editor adds each to its strip and preview through [appended]. */
    fun appendToCut(ch: AppendChoice) {
        appendChoice = null
        if ((screen as? Screen.Editing)?.editor !== ch.editor || ch.addRefused != null) return
        for (o in ch.opened.filterIsInstance<Opened.Ok>()) {
            ch.editor.append(o.source, o.table)
            appended?.invoke()
        }
    }

    /** The open file(s) and the new ones go to *Combine* with [layout]; the cut stays as a draft. */
    fun appendCombined(ch: AppendChoice, layout: Layout) {
        appendChoice = null
        if ((screen as? Screen.Editing)?.editor !== ch.editor) return
        closeEditor()
        val s = CombineSession(ch.probed.size)
        screen = Screen.Combining(s)
        openJob = scope.launch {
            prepare(s, ch.probed, ch.analysis)
            s.choose(layout)
        }
    }

    fun dismissAppend() {
        appendChoice = null
    }

    /** Dropped files: in the editor they are added to the cut or combined with it, as asked; elsewhere one opens and several go to *Combine*. */
    fun drop(files: List<File>) {
        val editor = (screen as? Screen.Editing)?.editor
        when {
            files.isEmpty() -> return
            editor != null -> append(editor, files)
            files.size == 1 -> open(files[0])
            else -> combine(files)
        }
    }

    /** Several files: each is probed in order, then *Combine* shows what can be done with them. */
    fun combine(files: List<File>) {
        openJob?.cancel()
        closeEditor()
        closeCombine()
        val s = CombineSession(files.size)
        screen = Screen.Combining(s)
        openJob = scope.launch {
            val job = coroutineContext[Job]
            val cancelled = { job?.isActive != true }
            val probed = ArrayList<Probed>()
            try {
                for ((k, f) in files.withIndex()) {
                    s.reading = k
                    s.readingProgress = 0f
                    probed.add(
                        withContext(Dispatchers.IO) {
                            CombineProbe.probe(f, meta, videoReader, cancelled) { p -> scope.launch { s.readingProgress = p } }
                        },
                    )
                }
            } catch (e: InterruptedException) {
                return@launch
            }
            prepare(s, probed, withContext(Dispatchers.IO) { Combine.analyse(probed.map { it.input }, CombineRules()) })
        }
    }

    private suspend fun prepare(s: CombineSession, probed: List<Probed>, analysis: CombineAnalysis) {
        s.hevcSupported = withContext(Dispatchers.IO) { "libx265" in Ffmpeg.encoders }
        s.chooseHevc(settings.value.value.hevc)
        s.onHevc = { on -> settings.update { it.copy(hevc = on) } }
        s.chooseLossyGif(settings.value.value.lossyGif)
        s.onLossyGif = { on -> settings.update { it.copy(lossyGif = on) } }
        s.dir = combineDir(probed[0])
        s.ready(probed, analysis)
    }

    private fun combineDir(first: Probed) = first.file.absoluteFile.parentFile ?: File("/")

    /** Writes [s]'s chosen plan; the result opens in the editor when *Combine* still shows it. */
    fun startCombine(s: CombineSession) {
        val job = s.job() ?: return
        saves.combine(job) { f -> if ((screen as? Screen.Combining)?.session === s) open(f) }
    }

    /** Removals, moves and height changes run one after another, each on the list the one before left. */
    private var changing: Job? = null

    fun changeCombine(s: CombineSession, change: (List<Probed>) -> List<Probed>) {
        val previous = changing
        changing = scope.launch {
            previous?.join()
            val after = change(s.inputs)
            val a = withContext(Dispatchers.IO) { Combine.analyse(after.map { it.input }, CombineRules(rowHeight = s.rowHeight)) }
            if (after.isNotEmpty()) s.dir = combineDir(after[0])
            s.changed(after, a)
        }
    }

    fun moveInCombine(s: CombineSession, from: Int, to: Int) {
        val moved = s.inputs.getOrNull(from) ?: return
        changeCombine(s) { before ->
            val rest = before.filter { it !== moved }
            if (rest.size == before.size) before else rest.toMutableList().apply { add(to.coerceIn(0, size), moved) }
        }
    }

    fun closeCombine() {
        if (screen !is Screen.Combining) return
        openJob?.cancel()
        screen = Screen.Home
    }

    var appended: (() -> Unit)? = null

    fun closeEditor(keepDraft: Boolean = true) {
        val e = (screen as? Screen.Editing)?.editor ?: return
        appendChoice = null
        val saved = if (keepDraft) e.saveDraftNow() else null
        e.close()
        screen = Screen.Home
        cuts.refresh(after = saved)
    }
}

private val OPENABLE = setOf("gif", "webp", "png", "apng", "mp4", "m4v", "mov", "mkv", "webm", "avi", "3gp", "ts", "mts", "m2ts", "mpg", "mpeg", "wmv", "flv")

/** A dropped file's `file:` URI as a file; null for anything else. */
private fun fileOf(uri: String): File? = try {
    File(URI(uri))
} catch (e: URISyntaxException) {
    null
} catch (e: IllegalArgumentException) {
    null
}

/** The system's file chooser; null when cancelled. */
private fun FrameWindowScope.chooseFile(title: String): File? {
    val d = FileDialog(window, title, FileDialog.LOAD)
    d.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in OPENABLE }
    d.isVisible = true
    val name = d.file ?: return null
    return File(d.directory, name)
}

/** The system's file chooser with several files picked; empty when cancelled. */
private fun FrameWindowScope.chooseFiles(title: String): List<File> {
    val d = FileDialog(window, title, FileDialog.LOAD)
    d.isMultipleMode = true
    d.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in OPENABLE }
    d.isVisible = true
    return d.files.toList()
}

/**
 * Last resort for uncaught exceptions, as on Android: the report is written to a file, the app
 * starts again on the crash screen, and this process ends. A report whose screen didn't open is
 * shown at the next start.
 */
private object Crashes {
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
private fun crashScreen() {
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

fun main(args: Array<String>) {
    Crashes.install(args)
    if (Crashes.hasPending()) return crashScreen()
    val app = DesktopApp()
    app.cuts.refresh()
    app.scope.launch(Dispatchers.IO) {
        app.saves.purgeLeftoverParts()
        app.trash.load()
        app.meta.prune()
    }
    // One file opens, several go to Combine, as when dropped on the window.
    app.drop(args.map(::File))
    application {
        val state = rememberWindowState(size = DpSize(1280.dp, 800.dp))
        // The title shows a save's progress, as Android's notification does, also while the window is minimised.
        val task = app.saves.running.firstOrNull()
        val title = task?.let { t ->
            "Saving ${t.name}" + t.progress?.let { " ${(it * 100).toInt()} %" }.orEmpty() +
                (if (app.saves.running.size > 1) " and ${app.saves.running.size - 1} more" else "") + " — Media Cutter"
        } ?: (app.screen as? Screen.Editing)?.editor?.sources?.firstOrNull()?.file?.name?.let { "$it — Media Cutter" } ?: "Media Cutter"
        val busy = app.saves.busy
        DisposableEffect(busy) {
            val inhibitor = if (busy) app.inhibitSleep() else null
            onDispose { inhibitor?.destroy() }
        }
        Window(
            onCloseRequest = { if (app.saves.busy) app.closeAsked = true else app.quit(::exitApplication) },
            state = state,
            title = title,
        ) {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Root(app)
                if (app.closeAsked) {
                    AlertDialog(
                        onDismissRequest = { app.closeAsked = false },
                        confirmButton = { TextButton(onClick = { app.quitAfterSaves(stop = false, ::exitApplication) }) { Text("Close when done") } },
                        dismissButton = { TextButton(onClick = { app.quitAfterSaves(stop = true, ::exitApplication) }) { Text("Stop and close") } },
                        title = { Text("A save is running") },
                        text = { Text("Close the window when it is done, or stop it now. A stopped save leaves no file.") },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun FrameWindowScope.Root(app: DesktopApp) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        app.messages.flow.collect { m ->
            launch {
                val r = snackbar.showSnackbar(m.text, m.actionLabel, duration = if (m.long || m.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed) m.onAction?.invoke() else m.onDismiss?.invoke()
            }
        }
    }
    var dragging by remember { mutableStateOf(false) }
    val drop = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) {
                dragging = true
            }

            override fun onExited(event: DragAndDropEvent) {
                dragging = false
            }

            override fun onEnded(event: DragAndDropEvent) {
                dragging = false
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragging = false
                val files = (event.dragData() as? DragData.FilesList)?.readFiles()
                    ?.mapNotNull(::fileOf)?.filter { it.isFile }.orEmpty()
                if (files.isEmpty()) return false
                app.drop(files)
                return true
            }
        }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .dragAndDropTarget(shouldStartDragAndDrop = { (it.dragData() as? DragData.FilesList) != null }, target = drop),
    ) {
        when (val s = app.screen) {
            Screen.Home -> Home(
                app,
                onOpen = { chooseFile("Open a video or animation")?.let(app::open) },
                onCombine = { chooseFiles("Choose the files to combine").takeIf { it.size > 1 }?.let(app::combine) },
            )
            is Screen.Opening -> Opening(app, s)
            is Screen.Editing -> EditorHost(app, s.editor, onAppend = { chooseFile("Add a file")?.let { app.append(s.editor, listOf(it)) } })
            is Screen.Combining -> {
                val c = s.session
                CombineScreen(
                    c, app.saves.running,
                    onStart = { app.startCombine(c) },
                    onOpen = app::open,
                    onRemove = { i -> c.inputs.getOrNull(i)?.let { gone -> app.changeCombine(c) { l -> l.filter { it !== gone } } } },
                    onMove = { from, to -> app.moveInCombine(c, from, to) },
                    onHeight = { h ->
                        c.rowHeight = h
                        app.changeCombine(c) { it }
                    },
                    onClose = app::closeCombine,
                )
            }
        }
        if (app.settingsOpen) {
            val editor = (app.screen as? Screen.Editing)?.editor
            val settings by app.settings.value.collectAsState()
            SettingsScreen(settings, editor?.let { it::updateSettings } ?: app.settings::update, editor) { app.settingsOpen = false }
        }
        if (dragging) {
            val text = if (app.screen is Screen.Editing) "Drop to add to the cut or combine" else "Drop one file to open it, several to combine them"
            Box(Modifier.fillMaxSize().background(Color(0x99000000)).border(3.dp, Color(0xFF80CBC4)), contentAlignment = Alignment.Center) {
                Text(text, color = Color.White, fontSize = 20.sp)
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 72.dp)) {
            app.appendReading?.let { name ->
                Text("Reading $name…", color = Color.White, modifier = Modifier.padding(horizontal = 16.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            }
            SnackbarHost(snackbar)
            SaveProgress(app.saves.running)
        }
    }
}

@Composable
private fun Home(app: DesktopApp, onOpen: () -> Unit, onCombine: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Media Cutter", color = Color.White, fontSize = 24.sp)
        Text("Remove blocks of frames from a video, GIF, animated WebP or APNG and save the result next to it. Open a file here or drop it on the window; drop several to combine them side by side or one after another.", color = Color(0xFFB0BAC5))
        if (!Ffmpeg.available) Text("Videos need ffmpeg: install the ffmpeg package to edit them.", color = Color(0xFFFFCC80))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onOpen) { Text("Open a file") }
            OutlinedButton(onClick = onCombine) { Text("Combine files") }
            OutlinedButton(onClick = { app.settingsOpen = true }) { Text("Settings") }
        }
        val dates = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
        val trashed by app.trash.items.collectAsState()
        LazyColumn {
            if (app.cuts.list.isNotEmpty()) item(key = "drafts") {
                Text("Cuts in progress", color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
            }
            items(app.cuts.list, key = { "d:" + it.sources[0].path }) { d ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { app.open(File(d.sources[0].path)) }.padding(vertical = 10.dp)) {
                        Text(File(d.sources[0].path).name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            File(d.sources[0].path).parent.orEmpty() + " · " + dates.format(Date(d.time)),
                            color = Color(0xFF8A96A3), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = { app.cuts.remove(d) }) { Text("Forget") }
                }
            }
            if (trashed.isNotEmpty()) item(key = "trash") {
                Text("Replaced originals (in the trash)", color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(top = 16.dp))
            }
            items(trashed, key = { "t:" + it.trashed.path }) { t ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.original.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            t.original.parent.orEmpty() + " · replaced " + dates.format(Date(t.time)),
                            color = Color(0xFF8A96A3), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(onClick = { app.restore(t) }) { Text("Restore") }
                }
            }
        }
    }
}

@Composable
private fun Opening(app: DesktopApp, s: Screen.Opening) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Reading ${s.name}…", color = Color.White)
        Spacer(Modifier.height(12.dp))
        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
        TextButton(onClick = app::cancelOpening) { Text("Stop") }
    }
}

@Composable
private fun EditorHost(app: DesktopApp, editor: CutEditor, onAppend: () -> Unit) {
    val scope = rememberCoroutineScope()
    val heightPx = with(LocalDensity.current) { 64.dp.roundToPx() }
    val thumbs = remember(editor) {
        Thumbs(app.scope, heightPx).also { t -> editor.sources.forEachIndexed { i, s -> t.add(s, editor.table(i)) } }
    }
    val preview = remember(editor) {
        Preview(editor, scope) { files, listener ->
            FfmpegPlayer(
                files, listener, editor::table,
                size = { i -> editor.sources[i].let { it.width to it.height } },
                hasSound = { i -> (editor.sources[i] as? Source.Video)?.info?.hasAudio == true },
            )
        }
    }
    DisposableEffect(editor) {
        editor.onAnimFrame = { src, i, canvas, w, h ->
            thumbs.putAnimFrame(src, i, canvas, w, h, keepEvery = maxOf(1, editor.table(src).count / 400))
        }
        app.appended = {
            thumbs.add(editor.sources.last(), editor.table(editor.sources.size - 1))
            preview.sourceAdded()
        }
        onDispose {
            editor.onAnimFrame = null
            app.appended = null
            preview.release()
            thumbs.close()
        }
    }
    var saving by remember(editor) { mutableStateOf(false) }
    if (saving) {
        SaveDialog(editor, onSave = { replace, eachBlock, withoutSound, smoothSeams ->
            saving = false
            val r = editor.saveRequest(replace, withoutSound, smoothSeams)
            app.saves.save(r, eachBlock) { _, replaced ->
                val open = (app.screen as? Screen.Editing)?.editor === editor
                // The original is in the trash: the editor on it closes.
                if (replaced && open) app.closeEditor(keepDraft = false)
                if (replaced || editor.cut == r.cut && editor.sources.size == r.sources.size) app.cuts.refresh(after = editor.dropDraft())
            }
        }, onDismiss = { saving = false })
    }
    app.appendChoice?.takeIf { it.editor === editor }?.let { ch ->
        AppendDialog(
            ch.files.singleOrNull()?.name ?: "${ch.files.size} files", ch.analysis, ch.addRefused,
            onAdd = { app.appendToCut(ch) },
            onCombine = { app.appendCombined(ch, it) },
            onDismiss = app::dismissAppend,
        )
    }
    CompositionLocalProvider(LocalThumbs provides thumbs) {
        CutScreen(
            editor, thumbs, preview,
            CutActions(back = { app.closeEditor() }, save = { saving = true }, append = onAppend, settings = { app.settingsOpen = true }, desktop = true, tv = false),
            covered = app.settingsOpen,
        )
    }
}
