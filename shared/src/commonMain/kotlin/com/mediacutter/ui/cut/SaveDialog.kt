package com.mediacutter.ui.cut

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediacutter.data.SaveMode
import com.mediacutter.data.save.SaveTask
import com.mediacutter.domain.Quality
import com.mediacutter.domain.Seams
import com.mediacutter.domain.Ruler
import com.mediacutter.domain.SaveNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** The extension a cut of [editor] is saved with: videos become MP4, animations keep their format. */
fun saveExtension(editor: CutEditor): String = if (editor.isVideo) "mp4" else editor.sources[0].file.extension.lowercase()

/**
 * Save (todo §13.1, step 4): the new file's name and length, *Exact* or *No quality loss* for a
 * video, *Replace original*, and *Each kept block as its own file* (step 6).
 */
@Composable
fun SaveDialog(
    editor: CutEditor,
    onSave: (replaceOriginal: Boolean, eachBlock: Boolean, withoutSound: Boolean, smoothSeams: Boolean) -> Unit,
    onDismiss: () -> Unit,
    /** For a copy whose original is closed to the app: asks for access, so the original can be opened and replaced. */
    onAllowAccess: (() -> Unit)? = null,
) {
    @Suppress("UNUSED_VARIABLE") val v = editor.version
    var replace by remember { mutableStateOf(true) }
    var withoutSound by remember { mutableStateOf(false) }
    // Dataset clips are meant to be saved one file each.
    var eachBlock by remember { mutableStateOf(editor.isDatasetCut && editor.cut.segments.count { !it.removed } > 1) }
    var smooth by remember { mutableStateOf(true) }
    val seams = (!editor.isVideo || editor.settings.saveMode == SaveMode.EXACT) && Seams.find(editor.cut).isNotEmpty()
    val kept = editor.cut.segments.count { !it.removed }
    val src = editor.sources[0].file
    val ext = saveExtension(editor)
    var name by remember { mutableStateOf<String?>(null) }
    val replacing = replace && !eachBlock && !editor.isCopy
    LaunchedEffect(src, ext) {
        name = withContext(Dispatchers.IO) { SaveNames.cutName(src.name, ext) { File(editor.saveDir, it).exists() } }
    }
    val result = editor.resultDurationUs()
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onSave(replace && !eachBlock, eachBlock, withoutSound && editor.hasSound, smooth && seams && !eachBlock) }, enabled = result > 0) { Text(if (replacing) "Save" else "Save as") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Save cut") },
        text = {
            Column {
                Text(
                    if (eachBlock) "$kept files: ${SaveNames.baseOf(src.name)}.cut-${"1".padStart(maxOf(2, kept.toString().length), '0')}.$ext, …" else if (replacing) "${src.nameWithoutExtension}.$ext" else name ?: "…",
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (result > 0) "${Ruler.format(result)} of ${Ruler.format(editor.sourceDurationUs)}" else "Everything is removed",
                    fontSize = 13.sp, color = Color(0xFFB0BAC5), modifier = Modifier.padding(bottom = 8.dp),
                )
                if (editor.isVideo) {
                    Choice("Exact", "Cuts at the chosen frames; the video is re-encoded", editor.settings.saveMode == SaveMode.EXACT) {
                        editor.updateSettings { it.copy(saveMode = SaveMode.EXACT) }
                    }
                    Choice("No quality loss", "The streams are copied; cuts move inward to keyframes", editor.settings.saveMode == SaveMode.KEYFRAMES) {
                        editor.updateSettings { it.copy(saveMode = SaveMode.KEYFRAMES) }
                    }
                    if (editor.settings.saveMode == SaveMode.EXACT) QualityRow(editor)
                }
                if (editor.hasSound) {
                    Row(Modifier.fillMaxWidth().clickable { withoutSound = !withoutSound }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = withoutSound, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                        Text("Without sound")
                    }
                }
                if (seams && !eachBlock) {
                    Row(Modifier.fillMaxWidth().clickable { smooth = !smooth }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = smooth, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                        Text("Smooth seams of duplicated blocks")
                    }
                }
                if (kept > 1) {
                    Row(Modifier.fillMaxWidth().clickable { eachBlock = !eachBlock }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = eachBlock, onCheckedChange = null, modifier = Modifier.padding(12.dp))
                        Text("Each kept block as its own file")
                    }
                }
                if (editor.isCopy) {
                    Text("Saved to ${editor.saveDir.path}", fontSize = 12.sp, color = Color(0xFFB0BAC5), modifier = Modifier.padding(top = 8.dp))
                    if (onAllowAccess != null) {
                        Text("Replacing the original needs access to all files.", fontSize = 12.sp, color = Color(0xFFFFCC80), modifier = Modifier.padding(top = 8.dp))
                        TextButton(onClick = onAllowAccess) { Text("Allow access") }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().clickable(enabled = !eachBlock) { replace = !replace }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = replace && !eachBlock, onCheckedChange = null, enabled = !eachBlock, modifier = Modifier.padding(12.dp))
                        Text("Replace original (it goes to the trash, with Undo)", color = if (eachBlock) Color.Gray else Color.Unspecified)
                    }
                }
            }
        },
    )
}

/** *Quality* of an *Exact* save: the source's bitrate, more, or less. */
@Composable
private fun QualityRow(editor: CutEditor) {
    val bps = editor.videoBitrate()
    Text(
        "Quality" + if (bps != null) " · %.1f Mbit/s".format(bps / 1e6) else "",
        fontSize = 13.sp, color = Color(0xFFB0BAC5), modifier = Modifier.padding(start = 12.dp, top = 4.dp),
    )
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        for ((q, label) in listOf(Quality.SAME to "Same as source", Quality.HIGHER to "Higher", Quality.SMALLER to "Smaller")) {
            Row(
                Modifier.weight(1f).selectable(editor.settings.quality == q, role = Role.RadioButton) { editor.updateSettings { it.copy(quality = q) } },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = editor.settings.quality == q, onClick = null, modifier = Modifier.padding(8.dp))
                Text(label, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun Choice(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(12.dp))
        Column {
            Text(title)
            Text(detail, fontSize = 12.sp, color = Color(0xFFB0BAC5))
        }
    }
}

/** Saves in progress, one line each with Cancel; they go on after the editor closes. */
@Composable
fun SaveProgress(tasks: List<SaveTask>, modifier: Modifier = Modifier) {
    if (tasks.isEmpty()) return
    Column(modifier.fillMaxWidth().background(Color(0xE014181D)).padding(horizontal = 12.dp, vertical = 4.dp)) {
        for (t in tasks) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (t.preparing) "Preparing ${t.name}…" else "Saving ${t.name}", color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val p = t.progress
                    if (p == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                    }
                }
                TextButton(onClick = t::cancel) { Text("Cancel") }
            }
        }
    }
}
