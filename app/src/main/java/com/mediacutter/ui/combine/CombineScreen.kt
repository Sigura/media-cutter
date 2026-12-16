package com.mediacutter.ui.combine

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material3.FilterChip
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
import com.mediacutter.domain.CombinePlan
import com.mediacutter.domain.Layout
import com.mediacutter.domain.Loss
import com.mediacutter.ui.AppState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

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

    /** Null while the user hasn't picked one. */
    var layout by mutableStateOf<Layout?>(null)
    var planIndex by mutableIntStateOf(0)

    /** Side by side: the input whose sound is kept, null for none. */
    var audioFrom by mutableStateOf<Int?>(null)
    var hevc by mutableStateOf(false)
        private set
    var hevcSupported = false

    /** Remembers the choice for the next time. */
    var onHevc: (Boolean) -> Unit = {}

    fun chooseHevc(on: Boolean) {
        hevc = on
        onHevc(on)
    }
    var dir = File("/")

    /** Cache copies of files without a path; deleted when the screen closes and no save reads them. */
    val copies = mutableListOf<File>()

    fun ready(probed: List<Probed>, a: CombineAnalysis) {
        inputs = probed
        analysis = a
        layout = (a.choice as? CombineChoice.Direct)?.layout
        audioFrom = probed.indexOfFirst { it.input.hasAudio }.takeIf { it >= 0 }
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
        return CombineJob(inputs, p, target(p), if (p.layout == Layout.SIDE_BY_SIDE) audioFrom else null, hevc && hevcSupported)
    }
}

private val dim = Color(0xFFB0BAC5)
private val faint = Color(0xFF8C98A6)
private val warn = Color(0xFFFFCC80)

@Composable
fun CombineScreen(s: CombineSession, running: List<SaveTask>, onStart: () -> Unit, onOpen: (File) -> Unit, onClose: () -> Unit) {
    val a = s.analysis
    val back = {
        if (s.layout != null && a?.choice !is CombineChoice.Direct) s.choose(null) else onClose()
    }
    BackHandler { back() }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = back) { Text("Back") }
            Text("Combine ${s.count} files", color = Color.White, fontSize = 20.sp)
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
            a.choice is CombineChoice.Impossible -> {
                Text("These files can't be combined:", color = Color.White)
                (a.choice as CombineChoice.Impossible).reasons.forEach { Text("• $it", color = warn) }
                Inputs(s.inputs)
            }
            s.layout == null && a.choice == CombineChoice.Ask -> {
                Text("How should they play?", color = Color.White, fontSize = 16.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { s.choose(Layout.SIDE_BY_SIDE) }) { Text("Side by side") }
                    Button(onClick = { s.choose(Layout.ONE_AFTER_ANOTHER) }) { Text("One after another") }
                }
                Inputs(s.inputs)
            }
            s.layout == null -> {
                Text("Both ways lose something. Pick one:", color = Color.White, fontSize = 16.sp)
                for (l in Layout.entries) a.option(l).best?.let { p -> Card(s.inputs, p) { s.choose(l) } }
                Inputs(s.inputs)
            }
            else -> Details(s, running, onStart, onOpen)
        }
        Spacer(Modifier.height(96.dp))
    }
}

private fun title(l: Layout) = if (l == Layout.SIDE_BY_SIDE) "Side by side" else "One after another"

private fun summary(p: CombinePlan): String =
    "${p.width}×${p.height} · ${seconds(p.durationUs)}" + (p.fps?.let { " · ${Loss.fps(it)} fps" } ?: " · GIF delays kept")

private fun seconds(us: Long) = String.format(Locale.US, "%.1f s", us / 1e6)

private fun scoreText(p: CombinePlan) = "quality loss ${(p.score * 100).roundToInt()}"

@Composable
private fun Card(inputs: List<Probed>, p: CombinePlan, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().border(1.dp, faint, RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title(p.layout), color = Color.White, fontSize = 16.sp)
        LayoutPreview(inputs, p, Modifier.heightIn(max = 140.dp))
        Text(summary(p) + " · " + scoreText(p), color = dim, fontSize = 13.sp)
        Losses(p)
    }
}

@Composable
private fun Losses(p: CombinePlan) {
    if (p.losses.isEmpty()) Text("Nothing lost", color = dim, fontSize = 13.sp)
    p.losses.forEach { Text("• ${it.text}", color = warn, fontSize = 13.sp) }
}

@Composable
private fun Details(s: CombineSession, running: List<SaveTask>, onStart: () -> Unit, onOpen: (File) -> Unit) {
    val option = s.analysis!!.option(s.layout!!)
    val p = s.plan ?: return
    val target = s.target(p)
    // Changes with the plan's layout (the name has `row` or `seq`), so it is looked up again then.
    val exists by produceState(false, target) { value = withContext(Dispatchers.IO) { target.exists() } }
    val busy = running.any { it.name == target.name }
    Text(title(p.layout), color = Color.White, fontSize = 18.sp)
    LayoutPreview(s.inputs, p, Modifier.heightIn(max = 220.dp))
    Text(summary(p) + " · " + scoreText(p), color = dim)
    Losses(p)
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
    Inputs(s.inputs)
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

@Composable
private fun Inputs(inputs: List<Probed>) {
    Text("Files", color = Color.White, modifier = Modifier.padding(top = 8.dp))
    inputs.forEachIndexed { i, p ->
        val f = p.input
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            val thumb = remember(p) { p.thumb?.asImageBitmap() }
            if (thumb != null) {
                Image(thumb, contentDescription = null, modifier = Modifier.size(width = (40f * thumb.width / thumb.height).dp, height = 40.dp))
            } else {
                Spacer(Modifier.size(40.dp).background(Color(0xFF37474F)))
            }
            Column(Modifier.padding(start = 10.dp)) {
                Text("${i + 1}. ${p.file.name}", color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    AppendOption("${title(l)} (Combine)", what.orEmpty(), o.blockers.firstOrNull()) { onCombine(l) }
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
