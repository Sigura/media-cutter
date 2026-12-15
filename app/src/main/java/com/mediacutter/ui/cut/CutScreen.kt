package com.mediacutter.ui.cut

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.LastPage
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FirstPage
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.mediacutter.data.CutSettings
import com.mediacutter.data.SaveMode
import com.mediacutter.data.media.Thumbs
import com.mediacutter.domain.GroupLabel
import com.mediacutter.domain.Ruler
import com.mediacutter.domain.DatasetClips
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The filmstrip thumbnails of the open editor, for the timeline and the scenes grid. */
val LocalThumbs = staticCompositionLocalOf<Thumbs> { error("no thumbnails") }

/** What the screen asks its owner to do. */
class CutActions(
    val back: () -> Unit,
    val save: () -> Unit,
    val append: () -> Unit,
    val settings: () -> Unit,
    val desktop: Boolean,
    /** Android TV: the remote reaches ⋮ with a long press on the centre key or the menu key. */
    val tv: Boolean,
)

/** A centre / Enter key held down: a long press opens ⋮ instead of removing the block on release. */
private class KeyHold {
    var long = false
}

/**
 * The cut editor (todo §13.1): preview on top, transport row, timeline, and the action bar at the
 * bottom within thumb reach. In landscape and desktop windows the preview takes the left side and
 * the scenes panel the right; on a tall tablet screen the scenes panel sits under the preview.
 * A foldable half open with a horizontal hinge ([tabletopHinge], window pixels) shows the preview
 * above the hinge and the controls below it.
 * The keys act while the screen itself has focus; `Tab` moves into the buttons, `Esc` comes back.
 */
@Composable
fun CutScreen(
    editor: CutEditor, thumbs: Thumbs, preview: Preview, actions: CutActions, tabletopHinge: android.graphics.Rect? = null,
    /** A screen over the editor (Settings) has the keys; the editor takes them back when it closes. */
    covered: Boolean = false,
) {
    val zoom = remember { TimelineZoom() }
    val focus = remember { FocusRequester() }
    var scenesOpen by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var rootFocused by remember { mutableStateOf(false) }
    var topInWindow by remember { mutableStateOf(0f) }
    val hold = remember { KeyHold() }
    // Also when ⋮ or Settings closes, so the remote's keys work on the screen again (**verify** on TV).
    LaunchedEffect(menu, covered) { if (!menu && !covered) focus.requestFocus() }
    // While not playing, the preview follows the playhead (scrub, steps, jumps).
    LaunchedEffect(editor.current, preview.playing) {
        if (!preview.playing) preview.show(editor.current)
    }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .onPreviewKeyEvent {
                when {
                    rootFocused -> onKey(it, editor, preview, zoom, actions, hold, openMenu = { menu = true })
                    it.type == KeyEventType.KeyDown && it.key == Key.Escape -> true.also { focus.requestFocus() }
                    else -> false
                }
            }
            .onFocusChanged { rootFocused = it.isFocused }
            .focusRequester(focus)
            .focusable(),
    ) {
        val density = LocalDensity.current
        // Above the hinge: everything from this screen's top to the fold; null when the fold isn't on screen.
        val aboveHinge = tabletopHinge?.let { with(density) { (it.top - topInWindow).toDp() } }
            ?.takeIf { it > 0.dp && it < maxHeight }
        val tabletop = aboveHinge != null
        val wide = !tabletop && (maxWidth > maxHeight && maxWidth >= 600.dp || actions.desktop && maxWidth >= 720.dp)
        val tall = !tabletop && !wide && maxWidth >= 600.dp && maxHeight >= 900.dp
        val panelWidth = maxWidth * 0.36f
        val onScenes = { scenesOpen = !scenesOpen }
        Column(Modifier.fillMaxSize().onGloballyPositioned { topInWindow = it.positionInWindow().y }) {
            if (aboveHinge != null) {
                Column(Modifier.height(aboveHinge).fillMaxWidth()) {
                    TopBar(editor, actions, onScenes = onScenes, showScenesButton = true)
                    PreviewArea(editor, preview, Modifier.weight(1f).fillMaxWidth())
                }
                Spacer(Modifier.height(with(density) { tabletopHinge.height().toDp() }))
                Spacer(Modifier.weight(1f))
                Transport(editor, preview)
                Timeline(editor, thumbs, preview, zoom, Modifier.padding(vertical = 4.dp))
                ActionBar(editor, preview, actions, menu, onMenu = { menu = it }, onScenes = onScenes)
                return@Column
            }
            TopBar(editor, actions, onScenes = onScenes, showScenesButton = !wide && !tall)
            if (wide) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    PreviewArea(editor, preview, Modifier.weight(1f).fillMaxHeight())
                    ScenesPanel(editor, preview, Modifier.width(panelWidth).fillMaxHeight())
                }
            } else if (tall) {
                PreviewArea(editor, preview, Modifier.weight(1.3f).fillMaxWidth())
                ScenesPanel(editor, preview, Modifier.weight(1f).fillMaxWidth())
            } else {
                PreviewArea(editor, preview, Modifier.weight(1f).fillMaxWidth())
            }
            Transport(editor, preview)
            Timeline(editor, thumbs, preview, zoom, Modifier.padding(vertical = 4.dp))
            ActionBar(editor, preview, actions, menu, onMenu = { menu = it }, onScenes = if (wide || tall) null else onScenes)
        }
        if (scenesOpen && !wide && !tall) ScenesSheet(editor, preview, onClose = { scenesOpen = false })
    }
}

private fun onKey(
    e: KeyEvent, editor: CutEditor, preview: Preview, zoom: TimelineZoom, actions: CutActions, hold: KeyHold, openMenu: () -> Unit,
): Boolean {
    val centre = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
    if (centre && e.type == KeyEventType.KeyUp) {
        if (!hold.long) editor.toggleSelected()
        hold.long = false
        return true
    }
    if (e.type != KeyEventType.KeyDown) return false
    if (centre) {
        // The menu opens over the screen and takes the key up, so a new press starts over.
        if (e.nativeKeyEvent.repeatCount == 0) {
            hold.long = false
        } else if (!hold.long) {
            hold.long = true
            openMenu()
        }
        return true
    }
    val ctrl = e.isCtrlPressed
    val shift = e.isShiftPressed
    val alt = e.isAltPressed
    fun nav(f: () -> Unit): Boolean {
        preview.stopPlaying()
        f()
        return true
    }
    return when (e.key) {
        Key.Spacebar -> true.also { preview.toggle(preview.mode.takeIf { preview.playing } ?: PlayMode.ALL) }
        Key.DirectionLeft -> nav { if (alt) editor.moveSelected(-1) else if (shift) editor.stepTime(-1.0) else editor.step(-1) }
        Key.DirectionRight -> nav { if (alt) editor.moveSelected(1) else if (shift) editor.stepTime(1.0) else editor.step(1) }
        Key.DirectionUp -> nav { editor.jumpBoundary(forward = false) }
        Key.DirectionDown -> nav { editor.jumpBoundary(forward = true) }
        Key.J -> nav { editor.stepTime(-1.0) }
        Key.K -> nav {}
        Key.L -> true.also { preview.play(PlayMode.ALL) }
        Key.I -> true.also { editor.mark(isIn = true) }
        Key.O -> true.also { editor.mark(isIn = false) }
        Key.S -> if (ctrl) true.also { actions.save() } else nav { editor.split() }
        Key.Delete, Key.Backspace -> true.also { editor.toggleSelected() }
        Key.Z -> if (ctrl) true.also { if (shift) editor.redo() else editor.undo() } else false
        Key.Y -> if (ctrl) true.also { editor.redo() } else false
        Key.D -> if (ctrl) true.also { editor.duplicateSelected() } else false
        Key.MoveHome -> nav { editor.home() }
        Key.MoveEnd -> nav { editor.end() }
        Key.Menu -> true.also { openMenu() }
        Key.MediaPlayPause -> true.also { preview.toggle(preview.mode.takeIf { preview.playing } ?: PlayMode.ALL) }
        Key.Plus, Key.Equals, Key.NumPadAdd -> true.also { zoom.step(inward = true) }
        Key.Minus, Key.NumPadSubtract -> true.also { zoom.step(inward = false) }
        else -> false
    }
}

@Composable
private fun TopBar(editor: CutEditor, actions: CutActions, onScenes: () -> Unit, showScenesButton: Boolean) {
    @Suppress("UNUSED_VARIABLE") val v = editor.version
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = actions.back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
        Column(Modifier.weight(1f)) {
            Text(editor.sources[0].file.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            Text(
                "Source ${Ruler.format(editor.sourceDurationUs)}  →  Result ${Ruler.format(editor.resultDurationUs())}" +
                    if (editor.keyframeMode) "  (keyframes)" else "",
                color = Color(0xFFB0BAC5), fontSize = 12.sp, maxLines = 1,
            )
        }
        when {
            editor.analysing -> Text("Scenes ${(editor.analysedFraction * 100).toInt()} %", color = Color(0xFFB0BAC5), fontSize = 12.sp)
            editor.analysis.any { it.waiting } -> TextButton(onClick = editor::findScenes) { Text("Find scenes") }
        }
        if (showScenesButton) TextButton(onClick = onScenes) { Text("Scenes") }
        IconButton(onClick = actions.save) { Icon(Icons.Rounded.Save, "Save", tint = Color.White) }
    }
    if (editor.analysing) {
        LinearProgressIndicator(progress = { editor.analysedFraction }, modifier = Modifier.fillMaxWidth().height(2.dp))
    }
}

@Composable
private fun PreviewArea(editor: CutEditor, preview: Preview, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        val player = preview.player
        if (player != null) {
            AndroidView(factory = { ctx -> VideoView(ctx).also { it.player = player } }, modifier = Modifier.fillMaxSize(), onRelease = { it.player = null })
        } else {
            preview.animFrame?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
        preview.error?.let {
            Text(it, color = Color.White, modifier = Modifier.background(Color(0xCC000000)).padding(12.dp))
        }
    }
}

@Composable
private fun Transport(editor: CutEditor, preview: Preview) {
    val t = editor.timeUs(editor.current)
    val sel = editor.selected
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        RepeatButton(Icons.Rounded.ChevronLeft, "Frame back") {
            preview.stopPlaying()
            editor.step(-1)
        }
        IconButton(onClick = { preview.toggle(preview.mode.takeIf { preview.playing } ?: PlayMode.ALL) }) {
            Icon(if (preview.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (preview.playing) "Pause" else "Play", tint = Color.White)
        }
        RepeatButton(Icons.Rounded.ChevronRight, "Frame forward") {
            preview.stopPlaying()
            editor.step(1)
        }
        val resultOn = preview.playing && preview.mode == PlayMode.RESULT
        IconButton(onClick = { preview.toggle(PlayMode.RESULT) }) {
            Icon(Icons.Rounded.SlowMotionVideo, "Play result", tint = if (resultOn) MaterialTheme.colorScheme.primary else Color.White)
        }
        val loopOn = preview.playing && preview.mode == PlayMode.LOOP
        IconButton(onClick = { preview.toggle(PlayMode.LOOP) }, enabled = sel >= 0) {
            Icon(Icons.Rounded.Repeat, "Loop the selected block", tint = if (loopOn) MaterialTheme.colorScheme.primary else if (sel >= 0) Color.White else Color.Gray)
        }
        Spacer(Modifier.weight(1f))
        Text(
            "${Ruler.format(t, millis = true)} · ${editor.current.frame + 1}",
            color = Color.White, fontSize = 13.sp,
        )
    }
}

/** An icon button that repeats while held (frame steps). */
@Composable
private fun RepeatButton(icon: ImageVector, label: String, onStep: () -> Unit) {
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .size(48.dp)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    onStep()
                    val job: Job = scope.launch {
                        delay(400)
                        while (true) {
                            onStep()
                            delay(60)
                        }
                    }
                    tryAwaitRelease()
                    job.cancel()
                })
            },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = Color.White) }
}

@Composable
private fun ActionBar(editor: CutEditor, preview: Preview, actions: CutActions, menu: Boolean, onMenu: (Boolean) -> Unit, onScenes: (() -> Unit)?) {
    @Suppress("UNUSED_VARIABLE") val v = editor.version
    var dataset by remember { mutableStateOf(false) }
    val i = editor.selected.takeIf { it >= 0 } ?: editor.currentIndex
    val removed = editor.cut[i.coerceIn(0, editor.cut.size - 1)].removed
    Row(Modifier.fillMaxWidth().background(Color(0xFF14181D)).padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        Action(Icons.Rounded.ContentCut, "Split", modifier = Modifier.weight(1f)) { editor.split() }
        Action(if (removed) Icons.Rounded.RestoreFromTrash else Icons.Rounded.Delete, if (removed) "Restore" else "Remove", modifier = Modifier.weight(1f)) { editor.toggleSelected() }
        Action(Icons.Rounded.FirstPage, "Remove before", modifier = Modifier.weight(1f)) { editor.removeBefore() }
        Action(Icons.AutoMirrored.Rounded.LastPage, "Remove after", modifier = Modifier.weight(1f)) { editor.removeAfter() }
        Action(Icons.AutoMirrored.Rounded.Undo, "Undo", editor.canUndo, Modifier.weight(1f)) { editor.undo() }
        Action(Icons.AutoMirrored.Rounded.Redo, "Redo", editor.canRedo, Modifier.weight(1f)) { editor.redo() }
        Box(Modifier.weight(1f)) {
            Action(Icons.Rounded.MoreVert, "More", modifier = Modifier.fillMaxWidth()) { onMenu(true) }
            DropdownMenu(expanded = menu, onDismissRequest = { onMenu(false) }) {
                fun item(text: String, enabled: Boolean = true, f: () -> Unit): @Composable () -> Unit = {
                    DropdownMenuItem(text = { Text(text) }, enabled = enabled, onClick = {
                        onMenu(false)
                        f()
                    })
                }
                item("Save…") { actions.save() }()
                if (onScenes != null) item("Scenes") { onScenes() }()
                if (actions.tv) {
                    item(if (preview.playing) "Pause" else "Play") { preview.toggle(preview.mode.takeIf { preview.playing } ?: PlayMode.ALL) }()
                    item("Split") { editor.split() }()
                    item("Undo", editor.canUndo) { editor.undo() }()
                    item("Redo", editor.canRedo) { editor.redo() }()
                }
                HorizontalDivider()
                item("Mark in") { editor.mark(isIn = true) }()
                item("Mark out") { editor.mark(isIn = false) }()
                item("Remove range", editor.markIn != null && editor.markOut != null) { editor.removeRange() }()
                item("Merge with next", editor.cut.movable(i + 1)) { editor.mergeWithNext() }()
                item("Move block earlier", i > 0) { editor.moveSelected(-1) }()
                item("Move block later", i < editor.cut.size - 1) { editor.moveSelected(1) }()
                item("Duplicate block") { editor.duplicateSelected() }()
                item("Duplicate…") { editor.duplicating = true }()
                item("Best loop", editor.loopFit?.running != true) { editor.bestLoop() }()
                item("Append file…") { actions.append() }()
                HorizontalDivider()
                item("Remove all static", editor.cut.segments.any { it.label == GroupLabel.STATIC && !it.removed }) { editor.removeAll(GroupLabel.STATIC) }()
                item("Remove all blank", editor.cut.segments.any { it.label == GroupLabel.BLANK && !it.removed }) { editor.removeAll(GroupLabel.BLANK) }()
                item("Find scenes", editor.tables.any { !it.complete } && !editor.analysing) { editor.findScenes() }()
                if (editor.isVideo) item("Dataset clips…") { dataset = true }()
                item("Settings…") { actions.settings() }()
                HorizontalDivider()
                if (editor.isVideo) {
                    DropdownMenuItem(
                        text = { Text("No quality loss") },
                        trailingIcon = { Switch(checked = editor.settings.saveMode == SaveMode.KEYFRAMES, onCheckedChange = null) },
                        onClick = {
                            editor.updateSettings {
                                it.copy(saveMode = if (it.saveMode == SaveMode.KEYFRAMES) SaveMode.EXACT else SaveMode.KEYFRAMES)
                            }
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Hide removed") },
                    trailingIcon = { Switch(checked = editor.settings.hideRemoved, onCheckedChange = null) },
                    onClick = { editor.updateSettings { it.copy(hideRemoved = !it.hideRemoved) } },
                )
            }
        }
    }
    editor.loopFit?.let { LoopFitDialog(it, onClose = editor::closeLoopFit) }
    if (editor.duplicating) DuplicateDialog(editor) { editor.duplicating = false }
    if (dataset) {
        DatasetDialog(editor, onSave = {
            dataset = false
            actions.save()
        }) { dataset = false }
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier
            .onFocusChanged { focused = it.isFocused }
            .border(2.dp, if (focused) Color(0xFF4FC3F7) else Color.Transparent, RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label, tint = if (enabled) Color.White else Color.Gray)
        Text(label, color = if (enabled) Color(0xFFCFD8E3) else Color.Gray, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * *Dataset clips* (todo §14.2): fixed windows between cuts, static ones and leftovers removed, at
 * most a few per file; *Save* → *Each kept block as its own file* writes them.
 */
@Composable
private fun DatasetDialog(editor: CutEditor, onSave: () -> Unit, onDismiss: () -> Unit) {
    val s = editor.settings
    val kept = editor.cut.segments.count { !it.removed }
    // Once applied, a new value applies again at once, so the count below follows it.
    fun change(f: (CutSettings) -> CutSettings) {
        val applied = editor.isDatasetCut
        editor.updateSettings(f)
        if (applied) editor.datasetClips()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            // Applied and unchanged since: the next step is saving the clips.
            if (editor.isDatasetCut && kept > 0) {
                TextButton(onClick = onSave) { Text("Save clips…") }
            } else {
                TextButton(onClick = { editor.datasetClips() }, enabled = editor.canDatasetClips) { Text("Apply") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Dataset clips") },
        text = {
            Column {
                Text("Windows of ${s.clipFrames} frames at 24 fps (${"%.2f".format(s.clipFrames / DatasetClips.FPS)} s) between scene cuts; static windows and what is left over are removed.", fontSize = 13.sp)
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Frames", Modifier.weight(1f))
                    // LTX needs 8k + 1 frames.
                    TextButton(onClick = { change { it.copy(clipFrames = (it.clipFrames - 8).coerceAtLeast(9)) } }) { Text("−8") }
                    Text("${s.clipFrames}")
                    TextButton(onClick = { change { it.copy(clipFrames = (it.clipFrames + 8).coerceAtMost(481)) } }) { Text("+8") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Per file", Modifier.weight(1f))
                    TextButton(onClick = { change { it.copy(clipsPerFile = (it.clipsPerFile - 1).coerceAtLeast(0)) } }) { Text("−") }
                    Text(if (s.clipsPerFile <= 0) "All" else "${s.clipsPerFile}")
                    TextButton(onClick = { change { it.copy(clipsPerFile = it.clipsPerFile + 1) } }) { Text("+") }
                }
                Text(
                    when {
                        !editor.canDatasetClips -> "Find scenes first: the whole file must be analysed."
                        editor.isDatasetCut && kept == 0 -> "No window fits: no stretch between cuts is long enough and moving. Try fewer frames or lower sensitivity."
                        editor.isDatasetCut -> "$kept clips. Save clips… saves each as its own file; Undo brings back the cut before."
                        else -> "Apply replaces the cut with the clips; Undo brings it back."
                    },
                    Modifier.padding(top = 8.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

/** *Best loop*: searching, with Cancel, then what it changed. */
@Composable
private fun LoopFitDialog(state: LoopFitState, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(if (state.running) "Cancel" else "OK") } },
        title = { Text("Best loop") },
        text = { Text(state.text, fontSize = 13.sp) },
    )
}

/**
 * *Duplicate…*: a number of copies of the selected block, or as many as it takes to play for at
 * least a length (a whole number of seconds).
 */
@Composable
private fun DuplicateDialog(editor: CutEditor, onDismiss: () -> Unit) {
    val i = editor.selected.takeIf { it >= 0 } ?: editor.currentIndex
    val us = editor.segmentDurationUs(editor.cut[i]).coerceAtLeast(1)
    var copies by remember { mutableStateOf(1) }
    // Plays (the block and its copies) to last at least [seconds].
    fun fill(seconds: Long) {
        copies = ((seconds * 1_000_000 + us - 1) / us - 1).toInt().coerceIn(1, MAX_COPIES)
    }
    val totalUs = us * (copies + 1)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                editor.duplicateSelected(copies)
            }) { Text("Duplicate") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Duplicate block") },
        text = {
            Column {
                Text("The block is ${Ruler.format(us, millis = true)} long.", fontSize = 13.sp)
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Copies", Modifier.weight(1f))
                    TextButton(onClick = { copies = (copies - 1).coerceAtLeast(1) }) { Text("−") }
                    Text("$copies")
                    TextButton(onClick = { copies = (copies + 1).coerceAtMost(MAX_COPIES) }) { Text("+") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("At least", Modifier.weight(1f))
                    // Whole seconds below / above the current total, so each tap changes the copies.
                    TextButton(onClick = { fill((totalUs - us) / 1_000_000) }) { Text("−1 s") }
                    Text(Ruler.format(totalUs, millis = true))
                    TextButton(onClick = { fill(totalUs / 1_000_000 + 1) }) { Text("+1 s") }
                }
                Text("${copies + 1} plays in a row. Undo takes the copies away.", Modifier.padding(top = 8.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
    )
}

private const val MAX_COPIES = 100
