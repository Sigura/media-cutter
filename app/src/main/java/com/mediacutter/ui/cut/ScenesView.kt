package com.mediacutter.ui.cut

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediacutter.data.media.ThumbRequest
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.GroupLabel
import com.mediacutter.domain.Ruler

/** The scenes panel of wide layouts: the blocks of the cut as a grid (todo §13.1). */
@Composable
fun ScenesPanel(editor: CutEditor, preview: Preview, modifier: Modifier) {
    Box(modifier.background(Color(0xFF101418))) { ScenesGrid(editor, preview, onJump = {}) }
}

/** The scenes sheet of narrow layouts: over the preview, the timeline stays below. */
@Composable
fun ScenesSheet(editor: CutEditor, preview: Preview, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Color(0xF0101418))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Scenes", color = Color.White, fontSize = 16.sp)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Close") }
        }
        ScenesGrid(editor, preview, onJump = onClose)
    }
}

/**
 * Tiles of the cut's blocks: first, middle and last frame, length, badge. Tap toggles removed,
 * long press plays the block in a loop, *Select* removes or restores several; the time jumps the
 * timeline there; the handle drags a block to another place. The same cut as the timeline, only
 * another view.
 */
@Composable
private fun ScenesGrid(editor: CutEditor, preview: Preview, onJump: () -> Unit) {
    val thumbs = LocalThumbs.current
    val grid = rememberLazyGridState()
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<Int>()) }
    var dragFrom by remember { mutableStateOf(-1) }
    var dragBy by remember { mutableStateOf(Offset.Zero) }
    var dropAt by remember { mutableStateOf(-1) }
    var dragStart by remember { mutableStateOf(Offset.Zero) }
    var splitting by remember { mutableStateOf(false) }

    // The slot under the dragged tile's centre; the last one while over a gap.
    fun dropTarget(): Int {
        val c = dragStart + dragBy
        return grid.layoutInfo.visibleItemsInfo.firstOrNull { c.x >= it.offset.x && c.x < it.offset.x + it.size.width && c.y >= it.offset.y && c.y < it.offset.y + it.size.height }?.index ?: dropAt
    }
    @Suppress("UNUSED_VARIABLE") val v = editor.version + thumbs.version
    val cut = editor.cut
    LaunchedEffect(grid, editor.version) {
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.map { it.index } }.collect { visible ->
            val c = editor.cut
            thumbs.request(
                1,
                visible.filter { it < c.size }.flatMap { i ->
                    val s = c[i]
                    listOf(s.first, (s.first + s.last) / 2, s.last).map { ThumbRequest(s.source, it, exact = true) }
                },
            )
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${cut.size} blocks, ${cut.segments.count { it.removed }} removed", color = Color(0xFFB0BAC5), fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            if (selecting) {
                TextButton(onClick = {
                    picked = if (picked.size == cut.size) emptySet() else cut.segments.indices.toSet()
                }) { Text(if (picked.size == cut.size) "None" else "All") }
                TextButton(onClick = {
                    selecting = false
                    picked = emptySet()
                }) { Text("Done") }
            } else {
                TextButton(onClick = { selecting = true }) { Text("Select") }
            }
        }
        if (selecting) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = {
                    editor.setRemoved(picked, true)
                    picked = emptySet()
                }, enabled = picked.isNotEmpty()) { Text("Remove") }
                TextButton(onClick = {
                    editor.setRemoved(picked, false)
                    picked = emptySet()
                }, enabled = picked.isNotEmpty()) { Text("Restore") }
                TextButton(onClick = { splitting = true }, enabled = picked.isNotEmpty()) { Text("Split…") }
                TextButton(onClick = {
                    editor.merge(picked)
                    picked = emptySet()
                }, enabled = cut.merge(picked) !== cut) { Text("Unite") }
            }
        }
        if (splitting) {
            SplitDialog(picked.size, onDismiss = { splitting = false }) { n ->
                editor.splitEqual(picked, n)
                picked = emptySet()
                splitting = false
            }
        }
        val keys = remember(cut) { cut.keys() }
        // While dragging, the tiles show the order a drop would give, with the dragged one's slot as the placeholder.
        val order = cut.segments.indices.toMutableList()
        if (dragFrom in order.indices && dropAt in order.indices) order.add(dropAt, order.removeAt(dragFrom))
        LazyVerticalGrid(
            GridCells.Adaptive(150.dp), state = grid, modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(order, key = { keys[it] }) { i ->
                val s = cut[i]
                val key = keys[i]
                val on = if (selecting) i in picked else i == editor.selected
                val dragged = i == dragFrom
                Column(
                    Modifier
                        .zIndex(if (dragged) 1f else 0f)
                        .drawBehind {
                            if (dragged) {
                                drawRect(Color(0x33FFCC80))
                                drawRect(Color(0xFFFFCC80), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(), 6.dp.toPx()))))
                            }
                        }
                        .graphicsLayer {
                            if (dragged) {
                                // The tile is laid out in the drop slot; this keeps it under the finger.
                                val at = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
                                val c = dragStart + dragBy
                                translationX = if (at == null) dragBy.x else c.x - at.offset.x - at.size.width / 2f
                                translationY = if (at == null) dragBy.y else c.y - at.offset.y - at.size.height / 2f
                                alpha = 0.85f
                            }
                        }
                        .border(2.dp, if (on) Color(0xFF4FC3F7) else Color.Transparent)
                        .background(Color(0xFF1B2128))
                        .combinedClickable(
                            onClick = {
                                if (selecting) picked = if (i in picked) picked - i else picked + i else editor.toggle(i)
                            },
                            onLongClick = {
                                if (!selecting) {
                                    editor.select(i)
                                    preview.play(PlayMode.LOOP)
                                }
                            },
                        ),
                ) {
                    Row(Modifier.fillMaxWidth().aspectRatio(3f * 16 / 9)) {
                        for (f in listOf(s.first, (s.first + s.last) / 2, s.last)) {
                            Box(Modifier.weight(1f).fillMaxHeight().background(Color.Black)) {
                                thumbs.nearest(s.source, f)?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            }
                        }
                    }
                    if (s.removed) Box(Modifier.fillMaxWidth().background(Color(0x99FF5A5A)).padding(1.dp))
                    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            Ruler.format(editor.timeUs(FramePos(s.source, s.first))),
                            color = Color(0xFF4FC3F7), fontSize = 12.sp, textDecoration = TextDecoration.Underline,
                            modifier = Modifier.clickable {
                                preview.stopPlaying()
                                editor.seek(FramePos(s.source, s.first), i)
                                editor.select(i)
                                onJump()
                            },
                        )
                        Spacer(Modifier.weight(1f))
                        if (cut.size > 1 && !selecting) {
                            Icon(
                                Icons.Rounded.DragIndicator, "Drag to move", tint = Color(0xFFB0BAC5),
                                modifier = Modifier.pointerInput(key) {
                                    detectDragGestures(
                                        onDragStart = {
                                            dragFrom = editor.cut.keys().indexOf(key)
                                            dropAt = dragFrom
                                            dragBy = Offset.Zero
                                            grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.let {
                                                dragStart = Offset(it.offset.x + it.size.width / 2f, it.offset.y + it.size.height / 2f)
                                            }
                                        },
                                        onDrag = { change, d ->
                                            change.consume()
                                            dragBy += d
                                            dropAt = dropTarget()
                                        },
                                        onDragEnd = {
                                            if (dragFrom >= 0 && dropAt >= 0 && dropAt != dragFrom) {
                                                editor.select(dragFrom)
                                                editor.moveSelected(dropAt - dragFrom)
                                            }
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
                            Spacer(Modifier.padding(2.dp))
                        }
                        if (s.label != GroupLabel.NONE) {
                            Text(if (s.label == GroupLabel.STATIC) "static" else "blank", color = Color.White, fontSize = 10.sp, modifier = Modifier.background(Color(0xFF3A4450)).padding(horizontal = 4.dp))
                            Spacer(Modifier.padding(2.dp))
                        }
                        Text(
                            Ruler.format(editor.segmentDurationUs(s), millis = true),
                            color = if (s.removed) Color(0xFFFF8A80) else Color.White, fontSize = 12.sp,
                            textDecoration = if (s.removed) TextDecoration.LineThrough else null,
                        )
                    }
                }
            }
        }
    }
}

/** *Split…* of the scenes grid: how many equal parts each picked block becomes. */
@Composable
private fun SplitDialog(blocks: Int, onDismiss: () -> Unit, onSplit: (Int) -> Unit) {
    var n by remember { mutableStateOf(2) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onSplit(n) }) { Text("Split") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        title = { Text("Split into equal parts") },
        text = {
            Column {
                Text(if (blocks == 1) "The block becomes $n blocks of equal length." else "Each of the $blocks blocks becomes $n blocks of equal length.", fontSize = 13.sp)
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Parts", Modifier.weight(1f))
                    TextButton(onClick = { n = (n - 1).coerceAtLeast(2) }) { Text("−") }
                    Text("$n")
                    TextButton(onClick = { n = (n + 1).coerceAtMost(50) }) { Text("+") }
                }
                Text("Drag the borders on the timeline to adjust them.", Modifier.padding(top = 8.dp), fontSize = 12.sp)
            }
        },
    )
}
