package com.mediacutter

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.mediacutter.data.CrashHandler
import com.mediacutter.data.fs.Paths
import com.mediacutter.data.fs.Trash
import com.mediacutter.data.media.Thumbs
import com.mediacutter.ui.AppState
import com.mediacutter.ui.CrashActivity
import com.mediacutter.ui.Desktop
import com.mediacutter.ui.Screen
import com.mediacutter.ui.SettingsScreen
import com.mediacutter.ui.combine.AppendDialog
import com.mediacutter.ui.combine.CombineScreen
import com.mediacutter.ui.cut.CutActions
import com.mediacutter.ui.cut.CutEditor
import com.mediacutter.ui.cut.CutScreen
import com.mediacutter.ui.cut.LocalThumbs
import com.mediacutter.ui.cut.ExoVideoPlayer
import com.mediacutter.ui.cut.Preview
import com.mediacutter.ui.cut.SaveDialog
import com.mediacutter.ui.cut.SaveProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    private val app get() = application as MediaCutterApp
    private var hasAccess by mutableStateOf(false)

    /** What waits for the answer to [askAccess]. */
    private var accessAnswer: ((Boolean) -> Unit)? = null
    private val allFilesAccess = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { accessAnswered() }
    private val storagePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { accessAnswered() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A crash whose screen couldn't open (the app was in the background): show it now.
        if (CrashHandler.hasPending(this)) {
            startActivity(Intent(this, CrashActivity::class.java))
            finish()
            return
        }
        enableEdgeToEdge()
        hasAccess = storageAccess()
        app.state.drafts.refresh()
        if (savedInstanceState == null) handle(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Root() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        hasAccess = storageAccess()
    }

    override fun onPause() {
        super.onPause()
        (app.state.screen as? Screen.Editing)?.editor?.saveDraftNow()
    }

    private fun storageAccess(): Boolean = if (Build.VERSION.SDK_INT >= 30) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

    private fun accessAnswered() {
        hasAccess = storageAccess()
        accessAnswer?.also { accessAnswer = null }?.invoke(hasAccess)
    }

    /** Asks for access to all files (the storage permissions before Android 11); [then] gets whether it was given. */
    private fun askAccess(then: (Boolean) -> Unit = {}) {
        accessAnswer = then
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                allFilesAccess.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: android.content.ActivityNotFoundException) {
                allFilesAccess.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            storagePermissions.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        }
    }

    /** "Edit with" / "Open with" / "Share" from another app (Media Viewer among them). Several files at once go to *Combine*, in their order. */
    private fun handle(intent: Intent?) {
        val clip = intent?.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty()
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> if (clip.size > 1) clip else listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                },
            )
            Intent.ACTION_SEND_MULTIPLE -> if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
            }.orEmpty().ifEmpty { clip }
            else -> emptyList()
        }
        returnsResult = intent?.action == Intent.ACTION_EDIT && uris.isNotEmpty()
        savedUris.clear()
        when {
            uris.size > 1 -> app.state.combine(uris)
            uris.size == 1 -> openUri(uris[0], append = false, fromOtherApp = true)
        }
    }

    /** Started by another app with a file: leaving the editor goes back to that app, not to the home screen. */
    private val fromOtherApp: Boolean
        get() = intent?.action in listOf(Intent.ACTION_VIEW, Intent.ACTION_EDIT, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)

    private fun closeEditor() {
        app.state.closeEditor()
        if (fromOtherApp) finish()
    }

    private fun closeCombine() {
        app.state.closeCombine()
        if (fromOtherApp) finish()
    }

    private fun cancelOpening() {
        app.state.cancelOpening()
        if (fromOtherApp) finish()
    }

    /** Opened by ACTION_EDIT: the saved files go back to the caller (setResult), then the activity finishes. */
    private var returnsResult = false
    private val savedUris = ArrayList<Uri>()

    /** A file another app sent that can't be edited: a toast (a message would close with the activity), then back to that app. */
    private fun refuse(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun returnResult(file: File, uri: Uri?, last: Boolean) {
        savedUris.add(uri ?: FileProvider.getUriForFile(this, "$packageName.files", file))
        val data = Intent().setData(savedUris[0]).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (savedUris.size > 1) {
            data.clipData = ClipData.newRawUri(null, savedUris[0]).apply { savedUris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        }
        setResult(RESULT_OK, data)
        if (last) {
            Toast.makeText(this, "Saved ${file.name}", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /**
     * Opens [uri], or appends it with [append]. A file whose path is known but closed to the app asks for
     * access first, on every open while access is missing: only its path lets *Replace original* work.
     */
    fun openUri(uri: Uri, append: Boolean, fromOtherApp: Boolean = false, accessAsked: Boolean = false) {
        app.appScope.launch {
            val (known, path) = withContext(Dispatchers.IO) {
                Paths.pathOf(this@MainActivity, uri).let { it to it?.takeIf { p -> File(p).canRead() } }
            }
            if (path == null && known != null && !append && !accessAsked && !storageAccess()) {
                askAccess { openUri(uri, append, fromOtherApp, accessAsked = true) }
                return@launch
            }
            val onFail = if (fromOtherApp) ::refuse else null
            when {
                path == null && append -> app.state.appendCopy(uri)
                path == null -> app.state.openCopy(uri, onFail = onFail, originalPath = known)
                append -> app.state.append(path)
                else -> app.state.open(path, onFail = onFail)
            }
        }
    }

    @Composable
    private fun Root() {
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(Unit) {
            app.messages.flow.collect { m ->
                launch {
                    val r = snackbar.showSnackbar(m.text, m.actionLabel, duration = if (m.long || m.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short)
                    if (r == SnackbarResult.ActionPerformed) m.onAction?.invoke() else m.onDismiss?.invoke()
                }
            }
        }
        val mime = arrayOf("video/*", "image/gif", "image/webp", "image/png", "image/apng")
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { openUri(it, append = false) } }
        val pickAppend = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { openUri(it, append = true) } }
        val pickCombine = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            when {
                uris.size > 1 -> app.state.combine(uris)
                uris.size == 1 -> openUri(uris[0], append = false)
            }
        }
        // The screen stays on while a save runs with the app in front.
        val saving = app.saves.busy
        DisposableEffect(saving) {
            if (saving) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when (val s = app.state.screen) {
                Screen.Home -> Home(onOpen = { pick.launch(mime) }, onCombine = { pickCombine.launch(mime) })
                is Screen.Opening -> Opening(s)
                is Screen.Editing -> EditorHost(s.editor, onAppend = { pickAppend.launch(mime) })
                is Screen.Combining -> CombineScreen(
                    s.session, app.saves.running,
                    onStart = {
                        askForNotifications()
                        // Opened by another app: back to it once saved; for ACTION_EDIT with the combined file as the result.
                        val returnTo = when {
                            returnsResult -> { f: File, uri: Uri? ->
                                if (!isFinishing) {
                                    app.state.closeCombine()
                                    returnResult(f, uri, last = true)
                                }
                            }
                            fromOtherApp -> { f: File, _: Uri? ->
                                if (!isFinishing) {
                                    Toast.makeText(this@MainActivity, "Saved ${f.name}", Toast.LENGTH_SHORT).show()
                                    app.state.closeCombine()
                                    finish()
                                }
                            }
                            else -> null
                        }
                        app.state.startCombine(s.session, returnTo)
                    },
                    onOpen = { app.state.open(it.path) },
                    onRemove = { app.state.removeFromCombine(s.session, it) },
                    onMove = { from, to -> app.state.moveInCombine(s.session, from, to) },
                    onHeight = { app.state.setCombineHeight(s.session, it) },
                    onClose = ::closeCombine,
                )
            }
            if (app.state.settingsOpen) {
                val editor = (app.state.screen as? Screen.Editing)?.editor
                val settings by app.settings.value.collectAsState()
                SettingsScreen(settings, editor?.let { it::updateSettings } ?: app.settings::update, editor) { app.state.settingsOpen = false }
            }
            Column(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = 72.dp)) {
                app.state.appendReading?.let { name ->
                    Text("Reading $name…", color = Color.White, modifier = Modifier.padding(horizontal = 16.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                }
                SnackbarHost(snackbar)
                SaveProgress(app.saves.running)
            }
        }
    }

    @Composable
    private fun Home(onOpen: () -> Unit, onCombine: () -> Unit) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Media Cutter", color = Color.White, fontSize = 24.sp)
            Text("Remove blocks of frames from a video, GIF, animated WebP or APNG and save the result next to it.", color = Color(0xFFB0BAC5))
            if (!hasAccess) {
                Text("To save a cut next to its file, the app needs access to all files.", color = Color(0xFFFFCC80))
                Button(onClick = { askAccess() }) { Text("Allow access") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onOpen) { Text("Open a file") }
                OutlinedButton(onClick = onCombine) { Text("Combine files") }
                OutlinedButton(onClick = { app.state.settingsOpen = true }) { Text("Settings") }
            }
            val drafts = app.state.drafts.list
            val trashed by produceState(emptyList<Trash.Ticket>()) {
                withContext(Dispatchers.IO) { app.trash }.items.collect { value = it }
            }
            val dates = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
            LazyColumn {
                if (drafts.isNotEmpty()) item(key = "drafts") {
                    Text("Cuts in progress", color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
                }
                items(drafts, key = { "d:" + it.sources[0].path }) { d ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f)
                                .combinedClickable(onLongClick = { app.state.drafts.remove(d) }) { app.state.open(d.sources[0].path) }
                                .padding(vertical = 10.dp),
                        ) {
                            Text(File(d.sources[0].path).name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                File(d.sources[0].path).parent.orEmpty() + " · " + dates.format(Date(d.time)),
                                color = Color(0xFF8C98A6), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { app.state.drafts.remove(d) }) { Text("Forget") }
                    }
                }
                if (trashed.isNotEmpty()) item(key = "trash") {
                    Text("Replaced originals (kept 7 days)", color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(top = 16.dp))
                }
                items(trashed, key = { "t:" + it.trashed }) { t ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(File(t.original).name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                File(t.original).parent.orEmpty() + " · until " + dates.format(Date(t.time + Trash.KEEP_MS)),
                                color = Color(0xFF8C98A6), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { restore(t) }) { Text("Restore") }
                    }
                }
            }
        }
    }

    private fun restore(t: Trash.Ticket) {
        app.appScope.launch {
            val back = withContext(Dispatchers.IO) { app.trash.restore(t) }
            if (back != null) Paths.scan(app, back.path)
            app.messages.show(if (back != null) "Restored ${back.name}" else "Couldn't restore ${File(t.original).name}")
        }
    }

    @Composable
    private fun Opening(s: Screen.Opening) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (s.copying) "Copying ${s.name}…" else "Reading ${s.name}…", color = Color.White)
            Spacer(Modifier.height(12.dp))
            LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = ::cancelOpening) { Text("Stop") }
        }
        BackHandler { cancelOpening() }
    }

    @Composable
    private fun EditorHost(editor: CutEditor, onAppend: () -> Unit) {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        val heightPx = with(LocalDensity.current) { 64.dp.roundToPx() }
        val thumbs = remember(editor) {
            Thumbs(app.appScope, heightPx).also { t -> editor.sources.forEachIndexed { i, s -> t.add(s, editor.table(i)) } }
        }
        val preview = remember(editor) { Preview(editor, scope) { files, listener -> ExoVideoPlayer(ctx, files, listener) } }
        // Playback stops when the app goes to the background.
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { preview.stopPlaying() }
        DisposableEffect(editor) {
            editor.onAnimFrame = { src, i, canvas, w, h ->
                thumbs.putAnimFrame(src, i, canvas, w, h, keepEvery = maxOf(1, editor.table(src).count / 400))
            }
            app.state.appended = {
                thumbs.add(editor.sources.last(), editor.table(editor.sources.size - 1))
                preview.sourceAdded()
            }
            onDispose {
                editor.onAnimFrame = null
                app.state.appended = null
                preview.release()
                thumbs.close()
            }
        }
        var saving by remember(editor) { mutableStateOf(false) }
        if (saving) {
            SaveDialog(editor, onSave = { replace, eachBlock, withoutSound, smoothSeams ->
                saving = false
                askForNotifications()
                save(editor, replace, eachBlock, withoutSound, smoothSeams)
            }, onDismiss = { saving = false }, onAllowAccess = editor.originalPath?.takeIf { editor.sources.size == 1 }?.let { original ->
                {
                    saving = false
                    askAccess { if (it) app.state.reopenOriginal(editor, original) }
                }
            })
        }
        BackHandler { closeEditor() }
        app.state.appendChoice?.takeIf { it.editor === editor }?.let { ch ->
            AppendDialog(
                ch.probed.last().file.name, ch.analysis, ch.addRefused,
                onAdd = { app.state.appendToCut(ch) },
                onCombine = { app.state.appendCombined(ch, it) },
                onDismiss = { app.state.dismissAppend(ch) },
            )
        }
        val desktop = remember { Desktop.isDesktop(ctx) }
        val tv = remember { Desktop.isTv(ctx) }
        val layoutInfo by remember { WindowInfoTracker.getOrCreate(this).windowLayoutInfo(this) }.collectAsState(initial = null)
        val hinge = layoutInfo?.displayFeatures?.filterIsInstance<FoldingFeature>()
            ?.firstOrNull { it.state == FoldingFeature.State.HALF_OPENED && it.orientation == FoldingFeature.Orientation.HORIZONTAL }
        CompositionLocalProvider(LocalThumbs provides thumbs) {
            CutScreen(
                editor, thumbs, preview,
                CutActions(back = ::closeEditor, save = { saving = true }, append = onAppend, settings = { app.state.settingsOpen = true }, desktop = desktop, tv = tv),
                tabletopHinge = hinge?.bounds?.let { IntRect(it.left, it.top, it.right, it.bottom) },
                covered = app.state.settingsOpen,
            )
        }
    }

    /** The save notification needs this on Android 13+; asked once, a refusal only hides the notification. */
    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.getBoolean("askedNotifications", false)) return
        prefs.edit().putBoolean("askedNotifications", true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
    }

    private fun save(editor: CutEditor, replaceOriginal: Boolean, eachBlock: Boolean, withoutSound: Boolean, smoothSeams: Boolean) {
        val r = editor.saveRequest(replaceOriginal, withoutSound, smoothSeams)
        val files = if (eachBlock) r.cut.segments.count { !it.removed } else 1
        var saved = 0
        val forCaller = returnsResult
        val backToCaller = fromOtherApp
        val onSaved = { file: File, uri: Uri?, replaced: Boolean ->
            val open = (app.state.screen as? Screen.Editing)?.editor === editor
            // The original is in the trash: the editor on it closes.
            if (replaced && open) app.state.closeEditor(keepDraft = false)
            if (replaced || editor.cut == r.cut && editor.sources.size == r.sources.size) app.state.drafts.refresh(after = editor.dropDraft())
            if ((forCaller || backToCaller) && !isFinishing) {
                val last = ++saved == files
                if (last && (app.state.screen as? Screen.Editing)?.editor === editor) app.state.closeEditor(keepDraft = false)
                if (forCaller) returnResult(file, uri, last)
                else if (last) {
                    Toast.makeText(this, "Saved ${file.name}", Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        }
        app.saves.save(r, editor.isVideo, eachBlock, onSaved)
    }
}
