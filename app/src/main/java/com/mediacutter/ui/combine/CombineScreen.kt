package com.mediacutter.ui.combine

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.runtime.key
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediacutter.data.media.Probed
import com.mediacutter.data.save.CombineJob
import com.mediacutter.data.save.SaveTask
import com.mediacutter.domain.Combine
import com.mediacutter.domain.CombineAnalysis
import com.mediacutter.domain.CombineChoice
import com.mediacutter.domain.CombineKind
import com.mediacutter.domain.CombineOption
import com.mediacutter.domain.CombinePlan
import com.mediacutter.domain.Layout
import com.mediacutter.domain.Loss
import com.mediacutter.ui.AppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import android.content.Context
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

/** *Combine*: several files shared at once, being probed, then the scenario and plan the user picks. */
@Stable
class CombineSession(val count: Int) {
    /** The file being read, from 0, how far (0..1), and whether it is being copied first. */
    var reading by mutableIntStateOf(0)
    var readingProgress by mutableFloatStateOf(0f)
    var copying by mutableStateOf(false)
    var failed by mutableStateOf<String?>(null)
    var inputs by mutableStateOf<List<Probed>>(emptyList())
        private set
    var analysis by mutableStateOf<CombineAnalysis?>(null)
        private set

    /** Preselected from [CombineAnalysis.suggested]; null when neither layout is possible. */
    var layout by mutableStateOf<Layout?>(null)
    var planIndex by mutableIntStateOf(0)

    /** Side by side: the input whose sound is kept, null for none. */
    var audioFrom by mutableStateOf<Int?>(null)

    /** Side by side: the height asked for; null for the smallest file's. */
    var rowHeight by mutableStateOf<Int?>(null)
    var hevc by mutableStateOf(false)
        private set
    var hevcSupported = false

    /** Remembers the choice for the next time. */
    var onHevc: (Boolean) -> Unit = {}

    fun chooseHevc(on: Boolean) {
        hevc = on
        onHevc(on)
    }

    var lossyGif by mutableStateOf(false)
        private set

    /** Remembers the choice for the next time. */
    var onLossyGif: (Boolean) -> Unit = {}

    fun chooseLossyGif(on: Boolean) {
        lossyGif = on
        onLossyGif(on)
    }
    var dir = File("/")

    /** Cache copies of files without a path; deleted when the screen closes and no save reads them. */
    val copies = mutableListOf<File>()

    fun ready(probed: List<Probed>, a: CombineAnalysis) {
        inputs = probed
        analysis = a
        choose(a.suggested)
        audioFrom = probed.indexOfFirst { it.input.hasAudio }.takeIf { it >= 0 }
    }

    /**
     * The files after a removal or a move: the chosen layout stays while it is still possible, and
     * the sound stays with its file (the first with sound when that file is gone).
     */
    fun changed(probed: List<Probed>, a: CombineAnalysis) {
        val sound = audioFrom?.let { inputs.getOrNull(it) }
        inputs = probed
        analysis = a
        val l = layout
        if (l == null || !a.option(l).possible) choose(a.suggested) else planIndex = 0
        if (sound != null) {
            audioFrom = probed.indexOfFirst { it === sound }.takeIf { it >= 0 } ?: probed.indexOfFirst { it.input.hasAudio }.takeIf { it >= 0 }
        }
    }

    fun choose(l: Layout?) {
        layout = l
        planIndex = 0
    }

    val plan: CombinePlan? get() = layout?.let { analysis?.option(it)?.plans?.getOrNull(planIndex) }
    val video: Boolean get() = inputs.firstOrNull()?.input?.kind == CombineKind.VIDEO

    fun target(p: CombinePlan): File = File(dir, Combine.outputName(inputs.flatMap { it.hashes }, p, if (video) "mp4" else "gif"))

    fun job(): CombineJob? {
        val p = plan ?: return null
        return CombineJob(inputs, p, target(p), if (p.layout == Layout.SIDE_BY_SIDE) audioFrom else null, hevc && hevcSupported, lossyGif)
    }
}

private val dim = Color(0xFFB0BAC5)
private val faint = Color(0xFF8C98A6)
private val warn = Color(0xFFFFCC80)

@Composable
fun CombineScreen(
    s: CombineSession,
    running: List<SaveTask>,
    onStart: () -> Unit,
    onOpen: (File) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    onHeight: (Int?) -> Unit,
    onClose: () -> Unit,
) {
    val a = s.analysis
    BackHandler { onClose() }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("Back") }
            Text("Combine ${if (a == null) s.count else s.inputs.size} files", color = Color.White, fontSize = 20.sp)
        }
        when {
            s.failed != null -> {
                Text(s.failed!!, color = warn)
                OutlinedButton(onClick = onClose) { Text("Close") }
            }
            a == null -> {
                Text("${if (s.copying) "Copying" else "Reading"} file ${s.reading + 1} of ${s.count}…", color = Color.White)
                LinearProgressIndicator(progress = { (s.reading + s.readingProgress) / s.count }, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = onClose) { Text("Stop") }
            }
            s.inputs.size == 1 -> {
                val f = s.inputs[0].file
                Text("Only ${f.name} is left: there is nothing to combine.", color = Color.White)
                if (f in s.copies) {
                    Text("Share it on its own to cut it.", color = dim)
                } else {
                    Button(onClick = { onOpen(f) }) { Text("Open it in the editor") }
                }
            }
            else -> {
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (l in Layout.entries) LayoutChoice(a.option(l), selected = s.layout == l, Modifier.weight(1f)) { s.choose(l) }
                }
                val c = a.choice
                if (c is CombineChoice.Impossible) {
                    Text("These files can't be combined:", color = Color.White)
                    c.reasons.forEach { Text("• $it", color = warn) }
                    Text("Remove a file that doesn't belong with ✕ below.", color = dim)
                } else if (s.layout != null) {
                    Details(s, running, onStart, onOpen, onHeight)
                }
            }
        }
        if (a != null) Inputs(s.inputs, onRemove, onMove)
        Spacer(Modifier.height(96.dp))
    }
}

private fun title(l: Layout) = if (l == Layout.SIDE_BY_SIDE) "Side by side" else "One after another"

private fun summary(p: CombinePlan): String =
    "${p.width}×${p.height} · ${seconds(p.durationUs)}" + (p.fps?.let { " · ${Loss.fps(it)} fps" } ?: " · GIF delays kept")

private fun seconds(us: Long) = String.format(Locale.US, "%.1f s", us / 1e6)

private fun scoreText(p: CombinePlan) = "quality loss ${(p.score * 100).roundToInt()}"

/** One layout to pick: its best plan in short and the first rule it breaks, or why it can't be done (greyed out). */
@Composable
private fun LayoutChoice(o: CombineOption, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val best = o.best
    val possible = o.possible && best != null
    Column(
        modifier
            .fillMaxHeight()
            .border(if (selected) 2.dp else 1.dp, if (selected) Color.White else faint, RoundedCornerShape(8.dp))
            .selectable(selected = selected, enabled = possible, role = Role.RadioButton, onClick = onClick)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title(o.layout), color = if (possible) Color.White else faint, fontSize = 15.sp)
        if (possible) {
            Text(summary(best!!), color = dim, fontSize = 12.sp)
            Text(if (best.losses.isEmpty()) "nothing lost" else scoreText(best), color = if (best.losses.isEmpty()) dim else warn, fontSize = 12.sp)
            o.warnings.firstOrNull()?.let { Text(it, color = faint, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        } else {
            Text(o.blockers.firstOrNull().orEmpty(), color = faint, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

private const val MIN_HEIGHT = 16
private const val MAX_HEIGHT = 4096

/** The display's height in pixels in the current orientation. */
private fun screenHeight(context: Context): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.height()
    } else {
        context.resources.displayMetrics.heightPixels
    }

/**
 * Side by side: the row's height, typed in or set to the smallest file's or the screen's. The field
 * shows the height [p] can be made at; when that differs from the one asked for, the reason is below.
 */
@Composable
private fun HeightChoice(s: CombineSession, p: CombinePlan, onHeight: (Int?) -> Unit) {
    val smallest = s.inputs.minOf { it.input.height }
    val context = LocalContext.current
    val screen = remember(context) { screenHeight(context) }
    val current = p.height
    var text by remember(current) { mutableStateOf(current.toString()) }
    val typed = text.toIntOrNull()?.takeIf { it in MIN_HEIGHT..MAX_HEIGHT }
    // The smallest file's height is the default, which also tries a small upscale.
    fun apply(h: Int) = onHeight(h.takeIf { it != smallest })
    Text("Height", color = Color.White, modifier = Modifier.padding(top = 8.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { v -> text = v.filter { it.isDigit() }.take(4) },
            modifier = Modifier.width(96.dp),
            singleLine = true,
            isError = typed == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { typed?.let(::apply) }),
        )
        TextButton(onClick = { typed?.let(::apply) }, enabled = typed != null && typed != current) { Text("Apply") }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = s.rowHeight == null, onClick = { onHeight(null) }, label = { Text("Smallest file $smallest") })
        FilterChip(selected = s.rowHeight == screen, onClick = { apply(screen) }, label = { Text("Screen $screen") })
    }
    if (typed == null) Text("$MIN_HEIGHT to $MAX_HEIGHT", color = warn, fontSize = 12.sp)
    val asked = s.rowHeight
    if (asked != null && asked != p.height) {
        Text("$asked aligned to ${p.height}" + if (p.notes.isEmpty() && s.video) ": videos need an even height" else "", color = dim, fontSize = 12.sp)
    }
    p.notes.forEach { Text(it, color = dim, fontSize = 12.sp) }
}

@Composable
private fun Losses(p: CombinePlan) {
    if (p.losses.isEmpty()) Text("Nothing lost", color = dim, fontSize = 13.sp)
    p.losses.forEach { Text("• ${it.text}", color = warn, fontSize = 13.sp) }
}

@Composable
private fun Details(s: CombineSession, running: List<SaveTask>, onStart: () -> Unit, onOpen: (File) -> Unit, onHeight: (Int?) -> Unit) {
    val option = s.analysis!!.option(s.layout!!)
    val p = s.plan ?: return
    val target = s.target(p)
    // Changes with the plan's layout (the name has `row` or `seq`), so it is looked up again then.
    val exists by produceState(false, target) { value = withContext(Dispatchers.IO) { target.exists() } }
    val busy = running.any { it.name == target.name }
    LayoutPreview(s.inputs, p, Modifier.heightIn(max = 220.dp))
    Text(summary(p) + " · " + scoreText(p), color = dim)
    option.warnings.forEach { Text("• $it", color = warn, fontSize = 13.sp) }
    Losses(p)
    if (p.layout == Layout.SIDE_BY_SIDE) HeightChoice(s, p, onHeight)
    if (option.plans.size > 1) {
        Text("Plans, least loss first", color = Color.White, modifier = Modifier.padding(top = 8.dp))
        Column(Modifier.selectableGroup()) {
            option.plans.forEachIndexed { i, plan ->
                Row(
                    Modifier.fillMaxWidth().selectable(selected = i == s.planIndex, role = Role.RadioButton) { s.planIndex = i },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = i == s.planIndex, onClick = null)
                    Column(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp)) {
                        Text(plan.label, color = Color.White, fontSize = 14.sp)
                        Text(summary(plan) + " · " + scoreText(plan), color = faint, fontSize = 12.sp)
                    }
                }
            }
        }
    }
    if (p.layout == Layout.SIDE_BY_SIDE && s.video) {
        Text("Sound", color = Color.White, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = s.audioFrom == null, onClick = { s.audioFrom = null }, label = { Text("None") })
            s.inputs.forEachIndexed { i, input ->
                if (input.input.hasAudio) FilterChip(selected = s.audioFrom == i, onClick = { s.audioFrom = i }, label = { Text("File ${i + 1}") })
            }
        }
    }
    if (s.video && s.hevcSupported) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = s.hevc, onCheckedChange = s::chooseHevc)
            Text("HEVC (smaller file, not every player has it)", color = Color.White, modifier = Modifier.padding(start = 8.dp))
        }
    }
    if (!s.video) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = s.lossyGif, onCheckedChange = s::chooseLossyGif)
            Text("Lossy (smaller file, a little noisier)", color = Color.White, modifier = Modifier.padding(start = 8.dp))
        }
    }
    Text("Saved as ${target.name} in ${target.parent}", color = faint, fontSize = 12.sp)
    when {
        busy -> Text("Combining…", color = dim)
        exists -> {
            Text("These files were combined this way before.", color = Color.White)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { onOpen(target) }) { Text("Open it") }
                OutlinedButton(onClick = onStart) { Text("Combine again") }
            }
        }
        else -> Button(onClick = onStart) { Text("Combine") }
    }
}

/** The output frame with each input's thumbnail where the plan puts it; one after another shows one frame per input. */
@Composable
private fun LayoutPreview(inputs: List<Probed>, p: CombinePlan, modifier: Modifier) {
    val thumbs = remember(inputs) { inputs.map { it.thumb?.asImageBitmap() } }
    val frames = if (p.layout == Layout.SIDE_BY_SIDE) listOf(p.placements) else p.placements.map { listOf(it) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (f in frames) {
            Canvas(modifier.aspectRatio(p.width.toFloat() / p.height).background(Color(0xFF202428))) {
                drawRect(Color.Black, size = size)
                for (pl in f) {
                    val k = size.width / p.width
                    val topLeft = Offset(pl.x * k, pl.y * k)
                    val box = Size(pl.width * k, pl.height * k)
                    val t = thumbs[pl.input]
                    if (t != null) drawThumb(t, topLeft, box) else drawRect(Color(0xFF37474F), topLeft, box)
                }
            }
        }
    }
}

private fun DrawScope.drawThumb(t: ImageBitmap, topLeft: Offset, box: Size) {
    drawImage(
        t, srcOffset = IntOffset.Zero, srcSize = IntSize(t.width, t.height),
        dstOffset = IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()),
        dstSize = IntSize(box.width.roundToInt().coerceAtLeast(1), box.height.roundToInt().coerceAtLeast(1)),
    )
}

/**
 * The files in their order. The handle drags a file to another place (as the scenes grid does): the
 * list shows the order a drop would give, with the dragged row under the finger.
 */
@Composable
private fun Inputs(inputs: List<Probed>, onRemove: (Int) -> Unit, onMove: (Int, Int) -> Unit) {
    var dragFrom by remember { mutableIntStateOf(-1) }
    var dropAt by remember { mutableIntStateOf(-1) }
    var dragBy by remember { mutableFloatStateOf(0f) }
    // Each row's top and height in the list, for the slot under the dragged row's centre.
    val rows = remember { HashMap<Probed, Pair<Float, Float>>() }
    // The drag handlers outlive a move: they read the list and the callback as they are now.
    val current by rememberUpdatedState(inputs)
    val move by rememberUpdatedState(onMove)
    fun dropTarget(): Int {
        val list = current
        val (top, h) = rows[list[dragFrom]] ?: return dropAt
        val c = top + h / 2 + dragBy
        val byTop = list.sortedBy { rows[it]?.first ?: 0f }
        val over = byTop.indexOfFirst { p -> rows[p]?.let { (t, rh) -> c >= t && c < t + rh } == true }
        return when {
            over >= 0 -> list.indexOf(byTop[over])
            c < 0 -> 0
            else -> list.size - 1
        }
    }
    Text("Files", color = Color.White, modifier = Modifier.padding(top = 8.dp))
    val order = inputs.indices.toMutableList()
    if (dragFrom in order.indices && dropAt in order.indices) order.add(dropAt, order.removeAt(dragFrom))
    Column(Modifier.fillMaxWidth()) {
        order.forEachIndexed { shown, i ->
            val p = inputs[i]
            val f = p.input
            val dragged = i == dragFrom
            key(p) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { if (dragFrom < 0) rows[p] = it.positionInParent().y to it.size.height.toFloat() }
                        .zIndex(if (dragged) 1f else 0f)
                        .graphicsLayer {
                            if (dragged) {
                                // The row is laid out in the drop slot; this keeps it under the finger.
                                val (top, h) = rows[p] ?: (0f to 0f)
                                val slotTop = order.take(shown).sumOf { (rows[inputs[it]]?.second ?: h).toDouble() }.toFloat() +
                                    (rows[inputs[0]]?.first ?: 0f)
                                translationY = top + dragBy - slotTop
                                alpha = 0.85f
                            }
                        }
                        .drawBehind { if (dragged) drawRect(Color(0x33FFCC80)) }
                        .padding(vertical = 4.dp),
                ) {
                    val thumb = remember(p) { p.thumb?.asImageBitmap() }
                    if (thumb != null) {
                        Image(thumb, contentDescription = null, modifier = Modifier.size(width = (40f * thumb.width / thumb.height).dp, height = 40.dp))
                    } else {
                        Spacer(Modifier.size(40.dp).background(Color(0xFF37474F)))
                    }
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text("${shown + 1}. ${p.file.name}", color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val parts = if (f.kind == null) {
                            listOf("not a video or GIF")
                        } else {
                            listOfNotNull(
                                "${f.width}×${f.height}", seconds(f.durationUs), "${Loss.fps(f.fps)} fps", f.codec.ifEmpty { null },
                                String.format(Locale.US, "%.1f MB", f.bytes / 1e6), if (f.hasAudio) "sound" else null,
                            )
                        }
                        Text(parts.joinToString(" · "), color = faint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (inputs.size > 1) {
                        Icon(
                            Icons.Rounded.DragIndicator, "Drag to move", tint = dim,
                            modifier = Modifier.padding(horizontal = 8.dp).pointerInput(p) {
                                detectDragGestures(
                                    onDragStart = {
                                        dragFrom = current.indexOf(p)
                                        dropAt = dragFrom
                                        dragBy = 0f
                                    },
                                    onDrag = { change, d ->
                                        change.consume()
                                        dragBy += d.y
                                        dropAt = dropTarget()
                                    },
                                    onDragEnd = {
                                        if (dragFrom >= 0 && dropAt >= 0 && dropAt != dragFrom) move(dragFrom, dropAt)
                                        dragFrom = -1
                                        dropAt = -1
                                    },
                                    onDragCancel = {
                                        dragFrom = -1
                                        dropAt = -1
                                    },
                                )
                            },
                        )
                        IconButton(onClick = { onRemove(i) }) { Icon(Icons.Default.Close, contentDescription = "Remove ${p.file.name}", tint = dim) }
                    }
                }
            }
        }
    }
}

/**
 * *Append file*: how the picked file joins the open one(s). Every way is listed; one that can't be
 * done is greyed out with its first reason.
 */
@Composable
fun AppendDialog(ch: AppState.AppendChoice, onAdd: () -> Unit, onCombine: (Layout) -> Unit, onDismiss: () -> Unit) {
    val a = ch.analysis
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Append ${ch.probed.last().file.name}") },
        text = {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppendOption("Add to this cut", "Its frames join the timeline after the open file, to cut and save together", ch.addRefused, onAdd)
                for (l in Layout.entries) {
                    val o = a.option(l)
                    val what = o.best?.let { summary(it) + if (it.losses.isEmpty()) ", nothing lost" else ", ${it.losses.size} loss" + if (it.losses.size == 1) "" else "es" }
                    AppendOption("${title(l)} (Combine)", listOfNotNull(what, o.warnings.firstOrNull()).joinToString("\n"), o.blockers.firstOrNull()) { onCombine(l) }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AppendOption(title: String, detail: String, refused: String?, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clickable(enabled = refused == null, role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
    ) {
        Text(title, color = if (refused == null) Color.White else faint, fontSize = 15.sp)
        Text(refused ?: detail, color = if (refused == null) dim else faint, fontSize = 12.sp)
    }
}
