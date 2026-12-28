package com.mediacutter.ui.cut

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.DpOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediacutter.data.media.ThumbRequest
import com.mediacutter.data.media.Thumbs
import com.mediacutter.domain.BoundaryKind
import com.mediacutter.domain.Cut
import com.mediacutter.domain.FramePos
import com.mediacutter.domain.GroupLabel
import com.mediacutter.domain.Ruler
import com.mediacutter.domain.Snap
import com.mediacutter.domain.TimelineLayout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Zoom of the strip: pixels per frame, kept between "whole cut fits" and "one thumbnail per frame". */
@Stable
class TimelineZoom {
    var pxPerFrame by mutableFloatStateOf(0f)
    var min = 0f
    var max = 1f

    fun set(v: Float) {
        pxPerFrame = v.coerceIn(min, max.coerceAtLeast(min))
    }

    /** One step of the keyboard / wheel zoom. */
    fun step(inward: Boolean) = set(pxPerFrame * if (inward) 1.25f else 0.8f)
}

private val RULER = 22.dp
private val STRIP = 64.dp
private val EDGE_GRAB = 20.dp

/** How far from a boundary a long press grabs it. */
private val LONG_GRAB = 48.dp
private val AUTO_SCROLL_EDGE = 36.dp

/** Accent and line colours of the strip. */
private object TlColors {
    val ruler = Color(0xFF1B2128)
    val tick = Color(0xFF8C98A6)
    val label = Color(0xFFC9D2DC)
    val key = Color(0xFFF2B33D)
    val hard = Color(0xFFFFFFFF)
    val soft = Color(0xCCFFFFFF)
    val user = Color(0xFF4FC3F7)
    val removed = Color(0x8C000000)
    val hatch = Color(0x66FF5A5A)
    val removedEdge = Color(0xCCFF5A5A)
    val stub = Color(0xFF3A2224)
    val selected = Color(0xFF4FC3F7)
    val playhead = Color(0xFFFF5252)
    val mark = Color(0xFF81C784)
    val badge = Color(0xCC000000)
    val empty = Color(0xFF252B33)
}

/**
 * The filmstrip (todo §13.1): it scrolls under a playhead fixed in the centre; blocks of the cut
 * are drawn over it. A touch near an edge of the selected block, or a long press near any boundary,
 * drags that edge (snapping to scene boundaries, the playhead and keyframes); anywhere else it scrubs. Tap selects a block, double tap
 * toggles it removed. Pinch, or `Ctrl` + wheel, zooms; the wheel steps. With a mouse (Chromebook,
 * DeX) hovering shows the time under the pointer and a right click opens the block's menu.
 */
@Composable
fun Timeline(editor: CutEditor, thumbs: Thumbs, preview: Preview, zoom: TimelineZoom, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val stubPx = with(density) { 8.dp.toPx() }
    val rulerPx = with(density) { RULER.toPx() }
    val stripPx = with(density) { STRIP.toPx() }
    val grabPx = with(density) { EDGE_GRAB.toPx() }
    val edgePx = with(density) { AUTO_SCROLL_EDGE.toPx() }
    val labelStyle = TextStyle(color = TlColors.label, fontSize = 10.sp)
    val badgeStyle = TextStyle(color = Color.White, fontSize = 9.sp)
    // Read in draw and in gestures; the gesture coroutine lives across recompositions.
    val ed by rememberUpdatedState(editor)
    var hoverX by remember { mutableStateOf<Float?>(null) }
    // Right click: the pointer position and the frame under it.
    var context by remember { mutableStateOf<Triple<Offset, FramePos, Int>?>(null) }

    fun layout(): TimelineLayout = TimelineLayout(ed.cut, zoom.pxPerFrame.coerceAtLeast(1e-6f), ed.settings.hideRemoved, stubPx)

    // Keyframe indices per source; analysis updates keep the same keyframe arrays, so this stays.
    val keyArrays = editor.tables.map { it.keyframes }
    val keyListsNow = remember(keyArrays) {
        keyArrays.map { k -> if (!editor.isVideo) IntArray(0) else k.indices.filter { k[it] }.toIntArray() }
    }
    val keyLists by rememberUpdatedState(keyListsNow)

    Box(modifier) {
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(RULER + STRIP + 6.dp)
            .pointerInput(Unit) {
                var lastTapAt = 0L
                var lastTapBlock = -1
                var dragIds = 0
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitPointerEvent()
                        val first = down.changes.firstOrNull() ?: continue
                        if (down.type == PointerEventType.Scroll) {
                            val dy = first.scrollDelta.y + first.scrollDelta.x
                            if (down.keyboardModifiers.isCtrlPressed) {
                                zoom.step(inward = dy < 0)
                            } else {
                                preview.stopPlaying()
                                ed.step(if (dy > 0) maxOf(1, (8 / zoom.pxPerFrame).toInt()) else -maxOf(1, (8 / zoom.pxPerFrame).toInt()))
                            }
                            first.consume()
                            continue
                        }
                        if (down.type == PointerEventType.Move && !first.pressed) {
                            hoverX = first.position.x
                            continue
                        }
                        if (down.type == PointerEventType.Exit) {
                            hoverX = null
                            continue
                        }
                        if (down.type != PointerEventType.Press || !first.pressed) continue
                        preview.stopPlaying()
                        val l = layout()
                        if (down.buttons.isSecondaryPressed) {
                            val x = first.position.x + l.centreOf(ed.current, ed.currentIndex) - size.width / 2f
                            ed.select(l.segmentAt(x))
                            context = Triple(first.position, l.positionAt(x), l.segmentAt(x))
                            first.consume()
                            continue
                        }
                        val scroll = l.centreOf(ed.current, ed.currentIndex) - size.width / 2f
                        val x0 = first.position.x
                        val contentX0 = x0 + scroll
                        // Edge of the selected block under the finger: the boundary before it (sel) or after it (sel + 1).
                        val sel = ed.selected
                        var edge = -1
                        if (sel >= 0) {
                            if (abs(contentX0 - l.start(sel)) <= grabPx && ed.cut.movable(sel)) edge = sel
                            else if (abs(contentX0 - l.end(sel)) <= grabPx && ed.cut.movable(sel + 1)) edge = sel + 1
                        }
                        val dragId = ++dragIds
                        val startCentre = l.centreOf(ed.current, ed.currentIndex)
                        var moved = false
                        var pinchStart = 0f
                        var zoomAtPinch = zoom.pxPerFrame
                        var lastSnap: Int? = null
                        var dragBase: Cut? = null
                        var dragFrame = -1
                        var pointerX = x0
                        // A long press near any movable boundary grabs it, selected block or not.
                        val downAt = System.currentTimeMillis()
                        var grabbed = false
                        while (true) {
                            // At the screen edges an edge drag scrolls on its own, so wake up every frame there.
                            val atEdge = edge >= 0 && (pointerX < edgePx || pointerX > size.width - edgePx)
                            val longWait = if (edge < 0 && !moved && !grabbed) {
                                (viewConfiguration.longPressTimeoutMillis - (System.currentTimeMillis() - downAt)).coerceAtLeast(1)
                            } else {
                                null
                            }
                            val ev = when {
                                atEdge -> withTimeoutOrNull(16) { awaitPointerEvent() }
                                longWait != null -> withTimeoutOrNull(longWait) { awaitPointerEvent() }
                                else -> awaitPointerEvent()
                            }
                            if (ev == null && longWait != null) {
                                grabbed = true
                                edge = layout().boundaryNear(contentX0, LONG_GRAB.toPx())
                                if (edge >= 0) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    ed.select(edge)
                                }
                                continue
                            }
                            val pressed = ev?.changes?.filter { it.pressed } ?: emptyList()
                            if (ev != null && pressed.isEmpty()) break
                            if (pressed.size >= 2) {
                                val d = hypot(pressed[0].position.x - pressed[1].position.x, pressed[0].position.y - pressed[1].position.y)
                                if (pinchStart == 0f) {
                                    pinchStart = d
                                    zoomAtPinch = zoom.pxPerFrame
                                } else if (pinchStart > 0f) {
                                    zoom.set(zoomAtPinch * d / pinchStart)
                                }
                                moved = true
                                ev?.changes?.forEach { it.consume() }
                                continue
                            }
                            val c = pressed.firstOrNull()
                            if (c != null) pointerX = c.position.x
                            if (!moved && abs(pointerX - x0) < viewConfiguration.touchSlop && !atEdge) continue
                            moved = true
                            ev?.changes?.forEach { it.consume() }
                            if (edge >= 0) {
                                if (atEdge) ed.step(if (pointerX < edgePx) -maxOf(1, (6 / zoom.pxPerFrame).toInt()) else maxOf(1, (6 / zoom.pxPerFrame).toInt()))
                                val lay = layout()
                                val sc = lay.centreOf(ed.current, ed.currentIndex) - size.width / 2f
                                val base = dragBase ?: ed.cut.also { dragBase = it }
                                val seg = base[edge]
                                val under = lay.positionAt(pointerX + sc)
                                val range = base.boundaryRange(edge)
                                if (range.isEmpty()) continue
                                var f = if (under.source == seg.source) under.frame else seg.first
                                f = f.coerceIn(range)
                                val tol = maxOf(1, (grabPx / 2 / lay.pxPerFrame).roundToInt())
                                val cands = ArrayList<Int>()
                                cands.addAll(ed.sceneStarts(seg.source))
                                if (ed.current.source == seg.source) cands.add(ed.current.frame)
                                val keys = keyLists.getOrNull(seg.source)
                                if (keys != null) for (k in keys) if (abs(k - f) <= tol) cands.add(k)
                                val snapped = Snap.snap(f, cands.filter { it in range }, tol)
                                if (snapped != null && snapped != lastSnap) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                lastSnap = snapped
                                f = snapped ?: f
                                ed.moveBoundary(base, edge, f, dragId)
                                dragFrame = f
                                // The frame at the dragged edge of the selected block: its last one when the edge is its end.
                                preview.show(FramePos(seg.source, if (ed.selected == edge - 1) f - 1 else f))
                            } else if (pressed.isNotEmpty()) {
                                val lay = layout()
                                val x = startCentre - (pointerX - x0)
                                ed.seek(lay.positionAt(x), lay.segmentAt(x))
                            }
                        }
                        if (edge >= 0 && moved) {
                            dragBase?.let { if (dragFrame >= 0) ed.endBoundaryDrag(it, edge, dragFrame, dragId) }
                            preview.show(ed.current)
                        }
                        if (!moved && !grabbed) {
                            val i = layout().segmentAt(contentX0)
                            val now = System.currentTimeMillis()
                            if (i == lastTapBlock && now - lastTapAt < 350) {
                                ed.toggle(i)
                                lastTapAt = 0
                            } else {
                                ed.select(i)
                                lastTapAt = now
                                lastTapBlock = i
                            }
                        }
                    }
                }
            },
    ) {
        val cut = editor.cut
        @Suppress("UNUSED_VARIABLE") val v = editor.version + thumbs.version // redraw on changes
        val totalFrames = cut.segments.sumOf { it.frames }
        zoom.min = TimelineLayout.fitZoom(totalFrames, size.width)
        zoom.max = thumbs.width(editor.current.source).toFloat().coerceAtLeast(zoom.min)
        if (zoom.pxPerFrame <= 0f) zoom.pxPerFrame = zoom.min else if (zoom.pxPerFrame !in zoom.min..zoom.max) zoom.set(zoom.pxPerFrame)
        val l = layout()
        val scroll = l.centreOf(editor.current, editor.currentIndex) - size.width / 2f
        val firstSeg = l.segmentAt(scroll)
        val lastSeg = l.segmentAt(scroll + size.width)
        val stripTop = rulerPx
        drawRect(TlColors.ruler, Offset.Zero, Size(size.width, rulerPx))
        drawRect(TlColors.empty, Offset(0f, stripTop), Size(size.width, stripPx))

        val requests = ArrayList<ThumbRequest>()
        for (i in firstSeg..lastSeg) {
            val s = cut[i]
            val x0 = l.start(i) - scroll
            val x1 = l.end(i) - scroll
            if (l.isStub(i)) {
                drawRect(TlColors.stub, Offset(x0, stripTop), Size(x1 - x0, stripPx))
                hatch(x0, x1, stripTop, stripPx)
                removedEdge(x0, x1, stripTop, stripPx)
                continue
            }
            // Thumbnails: tiles of the source's aspect, each showing the frame at its centre.
            val tw = thumbs.width(s.source).toFloat()
            val exact = tw / l.pxPerFrame <= 8f
            clipRect(x0.coerceAtLeast(0f), stripTop, x1.coerceAtMost(size.width), stripTop + stripPx) {
                var tx = x0 + (((-x0).coerceAtLeast(0f) / tw).toInt()) * tw
                while (tx < x1 && tx < size.width) {
                    val p = l.positionAt(tx + tw / 2 + scroll)
                    if (p.source == s.source) {
                        requests.add(ThumbRequest(p.source, p.frame, exact))
                        val img = thumbs.nearest(p.source, p.frame)
                        if (img != null) {
                            drawImage(img, dstOffset = IntOffset(tx.roundToInt(), stripTop.roundToInt()), dstSize = IntSize(tw.roundToInt(), stripPx.roundToInt()))
                        }
                    }
                    tx += tw
                }
            }
            if (s.removed) {
                drawRect(TlColors.removed, Offset(x0, stripTop), Size(x1 - x0, stripPx))
                hatch(x0, x1, stripTop, stripPx)
                removedEdge(x0, x1, stripTop, stripPx)
            }
            if (s.label != GroupLabel.NONE && x1 - x0 > 36.dp.toPx()) {
                val text = if (s.label == GroupLabel.STATIC) "static" else "blank"
                val m = measurer.measure(text, badgeStyle)
                val bx = x0.coerceAtLeast(0f) + 3.dp.toPx()
                drawRect(TlColors.badge, Offset(bx, stripTop + 3.dp.toPx()), Size(m.size.width + 6.dp.toPx(), m.size.height.toFloat()))
                drawText(m, topLeft = Offset(bx + 3.dp.toPx(), stripTop + 3.dp.toPx()))
            }
            // The boundary at the block's start.
            if (i > 0) boundary(x0, stripTop, stripPx, if (cut[i - 1].continuedBy(s)) s.boundary else BoundaryKind.HARD)
            // Ruler: labelled ticks, then keyframes.
            val step = Ruler.step(l.pxPerFrame, editor.table(s.source).fps, 64.dp.toPx())
            var f = (ceil(s.first / step.toDouble()) * step).toInt()
            while (f <= s.last) {
                val x = l.xOf(i, f) - scroll
                if (x > size.width) break
                if (x >= -80f) {
                    drawLine(TlColors.tick, Offset(x, rulerPx * 0.45f), Offset(x, rulerPx), 1f)
                    val label = Ruler.format(editor.table(s.source).timeUs(f), millis = step < editor.table(s.source).fps) + " · " + (f + 1)
                    // Measured unconstrained: drawText(measurer, ...) derives maxWidth from size.width - x and throws once x passes the right edge.
                    clipRect { drawText(measurer.measure(label, labelStyle), topLeft = Offset(x + 3f, 1f)) }
                }
                f += step
            }
            val keys = keyLists.getOrNull(s.source)
            if (keys != null && keys.isNotEmpty() && l.pxPerFrame * 2 >= 1f) {
                var k = keys.binarySearch(s.first).let { if (it < 0) -it - 1 else it }
                while (k < keys.size && keys[k] <= s.last) {
                    val x = l.xOf(i, keys[k]) - scroll
                    if (x > size.width) break
                    if (x >= 0) drawLine(TlColors.key, Offset(x, rulerPx * 0.75f), Offset(x, rulerPx), 2f)
                    k++
                }
            }
        }
        thumbs.request(0, requests)

        val sel = editor.selected
        if (sel >= 0) {
            val x0 = l.start(sel) - scroll
            val x1 = l.end(sel) - scroll
            drawRect(TlColors.selected, Offset(x0 + 1.5f, stripTop + 1.5f), Size((x1 - x0 - 3f).coerceAtLeast(1f), stripPx - 3f), style = Stroke(3f))
            // Grab handles on the draggable edges.
            if (editor.cut.movable(sel)) handle(x0, stripTop, stripPx)
            if (editor.cut.movable(sel + 1)) handle(x1, stripTop, stripPx)
        }
        for (m in listOfNotNull(editor.markIn, editor.markOut)) {
            if (editor.cut.indexOf(m) < 0) continue
            val x = l.centreOf(m) - scroll
            drawLine(TlColors.mark, Offset(x, stripTop), Offset(x, stripTop + stripPx), 2f)
        }
        val cx = size.width / 2f
        drawLine(TlColors.playhead, Offset(cx, 0f), Offset(cx, rulerPx + stripPx + 6.dp.toPx()), 2.5f)
        val tri = Path().apply {
            moveTo(cx - 6.dp.toPx(), 0f)
            lineTo(cx + 6.dp.toPx(), 0f)
            lineTo(cx, 7.dp.toPx())
            close()
        }
        drawPath(tri, TlColors.playhead)
        hoverX?.let { hx ->
            drawLine(TlColors.label, Offset(hx, rulerPx), Offset(hx, rulerPx + stripPx), 1.5f)
            val text = Ruler.format(editor.timeUs(l.positionAt(hx + scroll)), millis = true)
            val m = measurer.measure(text, badgeStyle)
            val tx = (hx + 4f).coerceAtMost(size.width - m.size.width - 2f)
            drawRect(Color(0xCC000000), Offset(tx - 2f, rulerPx + 2f), Size(m.size.width + 4f, m.size.height.toFloat()))
            drawText(m, topLeft = Offset(tx, rulerPx + 2f))
        }
    }
    context?.let { (at, pos, i) ->
        val close = { context = null }
        DropdownMenu(
            expanded = true, onDismissRequest = close,
            offset = with(density) { DpOffset(at.x.toDp(), (at.y - (RULER + STRIP + 6.dp).toPx()).toDp()) },
        ) {
            @Composable
            fun item(text: String, enabled: Boolean = true, f: () -> Unit) {
                DropdownMenuItem(text = { Text(text) }, enabled = enabled, onClick = {
                    close()
                    f()
                })
            }
            if (i in 0 until editor.cut.size) {
                val removed = editor.cut[i].removed
                item("Split here") {
                    editor.seek(pos, i)
                    editor.split()
                }
                item(if (removed) "Restore block" else "Remove block") { editor.toggle(i) }
                item("Play block") {
                    editor.select(i)
                    preview.play(PlayMode.LOOP)
                }
                item("Mark in here") {
                    editor.seek(pos, i)
                    editor.mark(isIn = true)
                }
                item("Mark out here") {
                    editor.seek(pos, i)
                    editor.mark(isIn = false)
                }
                item("Merge with next", editor.cut.movable(i + 1)) { editor.mergeWithNext() }
                item("Move block earlier", i > 0) { editor.moveSelected(-1) }
                item("Move block later", i < editor.cut.size - 1) { editor.moveSelected(1) }
                item("Duplicate block") { editor.duplicateSelected() }
                item("Duplicate…") {
                    editor.select(i)
                    editor.duplicating = true
                }
                item("Best loop", editor.loopFit?.running != true) {
                    editor.select(i)
                    editor.bestLoop()
                }
            }
        }
    }
    }
}

private fun DrawScope.hatch(x0: Float, x1: Float, top: Float, h: Float) {
    clipRect(x0, top, x1, top + h) {
        val stepPx = 10.dp.toPx()
        var x = x0 - h
        while (x < x1) {
            drawLine(TlColors.hatch, Offset(x, top + h), Offset(x + h, top), 1.5f)
            x += stepPx
        }
    }
}

// An outline, so a removed block reads as a block next to its neighbour and not as empty strip.
private fun DrawScope.removedEdge(x0: Float, x1: Float, top: Float, h: Float) {
    val w = 1.5.dp.toPx()
    drawRect(TlColors.removedEdge, Offset(x0 + w / 2, top + w / 2), Size((x1 - x0 - w).coerceAtLeast(1f), h - w), style = Stroke(w))
}

private fun DrawScope.boundary(x: Float, top: Float, h: Float, kind: BoundaryKind) {
    when (kind) {
        BoundaryKind.HARD, BoundaryKind.START -> drawLine(TlColors.hard, Offset(x, top), Offset(x, top + h), 2f)
        BoundaryKind.SOFT -> drawLine(TlColors.soft, Offset(x, top), Offset(x, top + h), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
        BoundaryKind.USER -> drawLine(TlColors.user, Offset(x, top), Offset(x, top + h), 3f)
    }
}

private fun DrawScope.handle(x: Float, top: Float, h: Float) {
    val w = 6.dp.toPx()
    drawRect(TlColors.selected, Offset(x - w / 2, top + h * 0.3f), Size(w, h * 0.4f))
}
