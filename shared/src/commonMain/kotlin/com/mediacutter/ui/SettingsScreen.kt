package com.mediacutter.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediacutter.data.CutSettings
import com.mediacutter.data.SaveMode
import com.mediacutter.domain.Quality
import com.mediacutter.domain.SceneParams
import com.mediacutter.ui.cut.CutEditor
import kotlin.math.roundToInt

/**
 * The editor's settings, from home or from the editor's ⋮. With an [editor] open, a change goes
 * through it, so the scene settings regroup the open cut at once.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SettingsScreen(settings: CutSettings, onChange: ((CutSettings) -> CutSettings) -> Unit, editor: CutEditor?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    // Focus leaves the editor underneath, so its keys (Space, Delete, S, …) don't act on the cut meanwhile.
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.focusRequester(focus)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Text("Settings", fontSize = 20.sp)
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                Section("Scenes")
                GroupSettings(settings, onChange)
                if (editor != null) {
                    var shots by remember(editor) { mutableStateOf(-1) }
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { shots = editor.autoGroups() }, enabled = editor.canAuto) { Text("Auto") }
                        Text(
                            when {
                                !editor.canAuto -> "Auto works once scenes are found"
                                shots >= 2 -> "Set from the lengths of $shots scenes"
                                shots >= 0 -> "Too few scene cuts: set from the file's length"
                                else -> "Longest and Shortest group from this file's scenes"
                            },
                            Modifier.padding(start = 12.dp), fontSize = 12.sp, color = HINT,
                        )
                    }
                    Text("${editor.cut.size} blocks", Modifier.padding(top = 4.dp), color = HINT)
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Section("Saving videos")
                Choice("Exact", "Cuts at the chosen frames; the video is re-encoded", settings.saveMode == SaveMode.EXACT) {
                    onChange { it.copy(saveMode = SaveMode.EXACT) }
                }
                Choice("No quality loss", "The streams are copied; cuts move inward to keyframes", settings.saveMode == SaveMode.KEYFRAMES) {
                    onChange { it.copy(saveMode = SaveMode.KEYFRAMES) }
                }
                // As in the save dialog: a copy keeps the source's quality, so the choice only shows for Exact.
                if (settings.saveMode == SaveMode.EXACT) {
                    Text("Quality", Modifier.padding(top = 12.dp))
                    for ((q, label) in listOf(Quality.SAME to "Same as source", Quality.HIGHER to "Higher", Quality.SMALLER to "Smaller")) {
                        Choice(label, null, settings.quality == q) { onChange { it.copy(quality = q) } }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                Section("Timeline")
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(settings.hideRemoved, role = Role.Switch) { v -> onChange { it.copy(hideRemoved = v) } }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Hide removed")
                        Text("Removed blocks shrink to a narrow stub", fontSize = 12.sp, color = HINT)
                    }
                    Switch(checked = settings.hideRemoved, onCheckedChange = null)
                }
                Spacer(Modifier.padding(bottom = 24.dp))
            }
        }
    }
}

private val HINT = Color(0xFF8C98A6)

@Composable
private fun Section(title: String) {
    Text(title, Modifier.padding(top = 8.dp, bottom = 4.dp), color = Color(0xFF4FC3F7), fontSize = 14.sp)
}

@Composable
private fun Choice(title: String, detail: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(end = 8.dp))
        Column {
            Text(title)
            if (detail != null) Text(detail, fontSize = 12.sp, color = HINT)
        }
    }
}

/** Sensitivity and group lengths regroup at once from the stored arrays: no new decode (todo §13.1). */
@Composable
fun GroupSettings(settings: CutSettings, onChange: ((CutSettings) -> CutSettings) -> Unit) {
    Text("Scene sensitivity")
    Slider(value = settings.sensitivity, onValueChange = { v -> onChange { it.copy(sensitivity = v) } })
    Row {
        Text("Fewer scenes", fontSize = 12.sp)
        Spacer(Modifier.weight(1f))
        Text("More scenes", fontSize = 12.sp)
    }
    StepSlider("Longest group", settings.limitSec, SceneParams.LONGEST) { v -> onChange { it.copy(limitSec = v) } }
    Text("Longer groups are divided into equal parts", fontSize = 12.sp, color = HINT)
    StepSlider("Shortest group", settings.minSec, SceneParams.SHORTEST) { v -> onChange { it.copy(minSec = v) } }
    val clash = settings.limitSec > 0 && settings.minSec > 0 && settings.minSec * 2 > settings.limitSec
    Text(
        // Joined groups longer than Longest are divided again, into parts that can be shorter than Shortest.
        if (clash) "Shortest is more than half of Longest: divided groups can still come out shorter" else "Shorter groups join a neighbour",
        fontSize = 12.sp, color = if (clash) Color(0xFFFFCC80) else HINT,
    )
}

/** A slider over fixed positions in seconds; the first, 0, is *Off*. */
@Composable
private fun StepSlider(label: String, sec: Double, steps: List<Double>, onChange: (Double) -> Unit) {
    val i = SceneParams.nearest(steps, sec)
    Row(Modifier.padding(top = 12.dp)) {
        Text(label)
        Spacer(Modifier.weight(1f))
        Text(if (sec <= 0) "Off" else "${sec.toString().removeSuffix(".0")} s")
    }
    Slider(
        value = i.toFloat(),
        onValueChange = { v -> steps[v.roundToInt().coerceIn(steps.indices)].let { if (it != sec) onChange(it) } },
        valueRange = 0f..(steps.size - 1).toFloat(),
        steps = steps.size - 2,
    )
}
