package com.andre.ideas.desktop

import com.andre.ideas.model.Box as WorldBox
import com.andre.ideas.model.Limits
import com.andre.ideas.model.Tool
import com.andre.ideas.model.TextEdit
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.SystemFont
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.andre.ideas.drawListMarkers
import com.andre.ideas.lineAt
import com.andre.ideas.listItemAt
import com.andre.ideas.measureCanvasText
import com.andre.ideas.model.Handle
import com.andre.ideas.model.MARKER_EM
import com.andre.ideas.model.AudioClip
import com.andre.ideas.model.ImageBox
import com.andre.ideas.drawAudioClip
import com.andre.ideas.drawRecordingClip
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import com.andre.ideas.model.OrientedBox
import com.andre.ideas.model.Shape
import com.andre.ideas.model.ShapeKind
import com.andre.ideas.model.Stroke
import com.andre.ideas.model.TextBox
import com.andre.ideas.model.TextMeasure
import com.andre.ideas.model.boundsOf
import com.andre.ideas.model.rotatePoints
import com.andre.ideas.model.rotateVector
import java.awt.Cursor
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke

/** The app's own text (buttons, lists, titles). */
val CanvasFont: FontFamily = FontFamily.SansSerif

/**
 * Text on the canvas. The phone draws it in Akkurat (built into LightOS, and licensed, so it
 * can't come with this app). Of the fonts every Windows computer has, Arial looks and measures
 * closest; drawn [AKKURAT_WIDTH] times bigger it comes out as wide as Akkurat on average (measured
 * against text sized on the phone: `gradlew fontCheck`), so text wraps the same way on both.
 */
@OptIn(ExperimentalTextApi::class)
val CanvasTextFont: FontFamily = FontFamily(SystemFont("Arial"))

/** How much wider Akkurat is than Arial at the same size (1.01 to 1.10, 1.04 on average). */
const val AKKURAT_WIDTH = 1.04f

/** The framed, endless drawing surface: the phone's, drawn the same way, worked with a mouse. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CanvasView(state: EditorState, colors: AppColors, modifier: Modifier = Modifier) {
    val ink = colors.ink
    val paper = colors.paper
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 64)

    // lines stay 1.25 of the nominal size apart, as on the phone, though the letters are bigger
    fun style(fontSizePx: Float) = TextStyle(
        color = ink,
        fontFamily = CanvasTextFont,
        fontSize = with(density) { (fontSizePx * AKKURAT_WIDTH).toSp() },
        lineHeight = with(density) { (fontSizePx * 1.25f).toSp() },
    )

    // the marker slot is as wide as the phone's, though the letters here are drawn bigger
    fun layout(text: String, fontSizePx: Float, width: Float) = measurer.measureCanvasText(
        text, style(fontSizePx), width, MARKER_EM / AKKURAT_WIDTH,
        indent = with(density) { (fontSizePx * MARKER_EM).toSp() },
    )

    fun editLayout(edit: TextEdit) = layout(state.textState.text.toString(), edit.fontSize, edit.layoutWidth)

    SideEffect {
        state.touchSlop = with(density) { 4.dp.toPx() }
        state.snapPx = with(density) { Limits.SNAP_DP.dp.toPx() }
        state.handleRadius = with(density) { 9.dp.toPx() }
        state.selectionPad = with(density) { 4.dp.toPx() }
        state.rotateOffset = with(density) { 20.dp.toPx() }
        state.smoothPx = with(density) { 1.5.dp.toPx() }
        state.setTextMeasure(
            TextMeasure { text, fontSize, maxWidth ->
                val r = layout(text, fontSize, maxWidth)
                (r.size.width + fontSize * 0.1f) to r.size.height.toFloat()
            },
        )
        state.textOffsetAt = { w ->
            state.textEdit?.let { edit ->
                val l = editLayout(edit)
                val slack = edit.fontSize * 0.5f
                val (lx, ly) = rotateVector(w.x - edit.x, w.y - edit.y, -edit.rotation)
                val inside = lx in -slack..max(l.size.width.toFloat(), edit.fontSize) + slack && ly in -slack..l.size.height + slack
                if (inside) l.getOffsetForPosition(Offset(lx, ly)).coerceAtMost(state.textState.text.length) else null
            }
        }
        state.listItemAt = { box, w, slack ->
            val (lx, ly) = rotateVector(w.x - box.x, w.y - box.y, -box.rotation)
            listItemAt(layout(box.text, box.fontSize, box.width), box.text, lx, ly, slack)
        }
        state.listLineAt = { box, w ->
            val (lx, ly) = rotateVector(w.x - box.x, w.y - box.y, -box.rotation)
            lineAt(layout(box.text, box.fontSize, box.width), box.text, lx, ly)
        }
    }

    // keep the cursor in view while typing
    val edit = state.textEdit
    LaunchedEffect(edit) {
        if (edit == null) return@LaunchedEffect
        snapshotFlow { state.textState.text.toString() to state.textState.selection }
            .collect { (text, sel) ->
                state.onTyped() // Return in a list starts the next item (and changes the text again)
                val l = layout(text, edit.fontSize, edit.layoutWidth)
                val c = l.getCursorRect(sel.start.coerceIn(0, text.length))
                val corners = rotatePoints(listOf(c.left, c.top, c.right + 1f, c.top, c.right + 1f, c.bottom, c.left, c.bottom), 0f, 0f, edit.rotation)
                val b = boundsOf(corners)
                state.bringIntoView(Rect(edit.x + b.left, edit.y + b.top, edit.x + b.right, edit.y + b.bottom))
            }
    }

    val paths = remember { IdentityHashMap<Stroke, Path>() }
    // the clip being recorded breathes, about once a second (only animates while recording)
    val pulse = if (state.recording) {
        rememberInfiniteTransition(label = "recording").animateFloat(
            0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "pulse",
        )
    } else {
        null
    }
    var hover by remember { mutableStateOf<Offset?>(null) }
    var panning by remember { mutableStateOf(false) }

    val cursor = when {
        panning -> Cursor(Cursor.MOVE_CURSOR)
        state.textEdit != null -> Cursor(Cursor.TEXT_CURSOR)
        else -> when (val t = hover?.let { state.hoverTarget(it) } ?: HoverTarget.None) {
            HoverTarget.Move -> Cursor(Cursor.MOVE_CURSOR)
            HoverTarget.Rotate -> Cursor(Cursor.HAND_CURSOR)
            is HoverTarget.Resize -> Cursor(resizeCursor(t.handle, t.angle))
            HoverTarget.None -> when (state.tool) {
                Tool.Brush -> if (state.erasing) Cursor(Cursor.DEFAULT_CURSOR) else Cursor(Cursor.CROSSHAIR_CURSOR)
                Tool.Shape, Tool.Marquee -> Cursor(Cursor.CROSSHAIR_CURSOR)
                Tool.Text -> Cursor(Cursor.TEXT_CURSOR)
                Tool.Select -> Cursor(Cursor.DEFAULT_CURSOR)
            }
        }
    }

    Box(
        modifier
            .border(1.dp, ink)
            .padding(1.dp)
            .clipToBounds()
            .onSizeChanged { state.viewport = it },
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerHoverIcon(PointerIcon(cursor))
                .pointerInput(state) {
                    awaitPointerEventScope {
                        // 0: nothing, 1: using the tool (left button), 2: moving the view
                        var mode = 0
                        var panDown = Offset.Zero
                        var panMoved = false
                        var contextButton = false
                        // a left press held still can pick up a list item (see EditorState.onHold)
                        var holdAt: Long? = null
                        var holdFrom = Offset.Zero
                        var lastTime = 0L
                        while (true) {
                            val due = holdAt
                            val event = if (due == null) awaitPointerEvent() else {
                                withTimeoutOrNull((due - lastTime).coerceAtLeast(1L)) { awaitPointerEvent() }
                            }
                            if (event == null) {
                                holdAt = null
                                if (mode == 1) state.onHold(holdFrom)
                                continue
                            }
                            val change = event.changes.firstOrNull() ?: continue
                            lastTime = change.uptimeMillis
                            if (holdAt != null && (event.type == PointerEventType.Release ||
                                    (change.position - holdFrom).getDistance() > state.touchSlop)
                            ) holdAt = null
                            val p = change.position
                            val b = event.buttons
                            when (event.type) {
                                PointerEventType.Press -> {
                                    if (mode == 0) {
                                        if (b.isPrimaryPressed && state.onRecordingDot(p)) {
                                            // the live clip's record dot stops recording
                                            state.finishRecording()
                                        } else if (b.isPrimaryPressed) {
                                            mode = 1
                                            state.onDown(p)
                                            holdAt = change.uptimeMillis + Limits.HOLD_ITEM_MILLIS
                                            holdFrom = p
                                        } else if (b.isSecondaryPressed || b.isTertiaryPressed) {
                                            mode = 2
                                            panDown = p
                                            panMoved = false
                                            contextButton = b.isSecondaryPressed
                                            state.onPanStart(p)
                                        }
                                    }
                                    change.consume()
                                }
                                PointerEventType.Move -> {
                                    hover = p
                                    when (mode) {
                                        1 -> state.onMove(p)
                                        2 -> {
                                            if ((p - panDown).getDistance() > state.touchSlop) { panMoved = true; panning = true }
                                            if (panMoved) state.onPanMove(p)
                                        }
                                        else -> state.onHover(p)
                                    }
                                    change.consume()
                                }
                                PointerEventType.Release -> {
                                    if (mode == 1 && !b.isPrimaryPressed) {
                                        state.onUp(p)
                                        mode = 0
                                    } else if (mode == 2 && !b.isSecondaryPressed && !b.isTertiaryPressed) {
                                        state.onPanEnd()
                                        if (contextButton && !panMoved) state.onContextClick(p)
                                        panning = false
                                        mode = 0
                                    }
                                    change.consume()
                                }
                                PointerEventType.Scroll -> {
                                    state.onScroll(p, change.scrollDelta)
                                    change.consume()
                                }
                                PointerEventType.Exit -> {
                                    hover = null
                                    if (mode == 0) state.onHover(null)
                                }
                                else -> Unit
                            }
                        }
                    }
                },
        ) {
            @Suppress("UNUSED_VARIABLE")
            val v = state.version
            val elements = state.editor.elements
            if (paths.size > elements.size * 2 + 32) paths.clear()

            val editing = state.textEdit
            withTransform({
                translate(state.offset.x, state.offset.y)
                scale(state.scale, state.scale, pivot = Offset.Zero)
            }) {
                // only what's on screen (a little margin for thick lines and text that's grown)
                val view = WorldBox(
                    -state.offset.x / state.scale, -state.offset.y / state.scale,
                    (size.width - state.offset.x) / state.scale, (size.height - state.offset.y) / state.scale,
                ).inflate(24.dp.toPx() / state.scale)
                for (e in elements) {
                    if (!e.bounds.intersects(view)) continue
                    when (e) {
                        is Stroke -> drawInk(e, paths.getOrPut(e) { pathOf(e.points) }, ink)
                        is TextBox -> if (e.id != editing?.id) {
                            rotate(e.rotation, pivot = Offset(e.x, e.y)) {
                                val l = layout(e.text, e.fontSize, e.width)
                                drawText(l, topLeft = Offset(e.x, e.y))
                                drawListMarkers(l, e.text, Offset(e.x, e.y), e.fontSize, ink)
                            }
                        }
                        is ImageBox -> drawPicture(state, e, ink)
                        is AudioClip -> drawAudioClip(
                            e, state.clipPositions[e.id] ?: 0L, state.playingClip == e.id && state.clipPlaying,
                            ink, 1.dp.toPx() / state.scale,
                        ) { text, size -> measurer.measure(text, style(size)) }
                        is Shape -> drawShape(e, ink)
                    }
                }
                if (state.liveStroke.size >= 2) {
                    val live = Stroke("live", state.smoothed(state.liveStroke.toList()), state.brushSize)
                    drawInk(live, pathOf(live.points), ink)
                }
                state.recordingClip?.let {
                    drawRecordingClip(
                        it, state.recordedMs, state.liveLevels, state.liveScrolled, pulse?.value ?: 0f,
                        ink, 1.dp.toPx() / state.scale,
                    ) { text, size -> measurer.measure(text, style(size)) }
                }
                state.liveShape?.let { drawShape(it, ink) }
                if (state.placingFreeform) drawFreeformInProgress(state, ink)
                if (editing != null) rotate(editing.rotation, pivot = Offset(editing.x, editing.y)) {
                    val l = editLayout(editing)
                    drawText(l, topLeft = Offset(editing.x, editing.y))
                    val text = state.textState.text
                    drawListMarkers(l, text.toString(), Offset(editing.x, editing.y), editing.fontSize, ink)
                    val sel = state.textState.selection
                    val px = 1f / state.scale
                    // the selected stretch of text, if any
                    if (!sel.collapsed) {
                        val path = l.getPathForRange(sel.min.coerceIn(0, text.length), sel.max.coerceIn(0, text.length))
                        translate(editing.x, editing.y) { drawPath(path, ink, alpha = 0.25f) }
                    }
                    val c = l.getCursorRect(sel.start.coerceIn(0, text.length))
                    drawRect(ink, Offset(editing.x + c.left, editing.y + c.top), Size(1.5.dp.toPx() * px, c.height))
                    val pad = 4.dp.toPx() * px
                    val w = max(l.size.width.toFloat(), editing.fontSize) + pad * 2
                    drawRect(
                        ink, Offset(editing.x - pad, editing.y - pad), Size(w, l.size.height + pad * 2),
                        style = DrawStroke(1.dp.toPx() * px, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx() * px, 4.dp.toPx() * px))),
                        alpha = 0.6f,
                    )
                }
            }

            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
            // guides along the sides a moved selection has lined up with (snapping)
            state.editor.snapGuides.forEach { g ->
                val a = state.toScreen(g.x1, g.y1); val b = state.toScreen(g.x2, g.y2)
                val ext = 8.dp.toPx()
                val dir = if (a.x == b.x) Offset(0f, ext) else Offset(ext, 0f)
                drawLine(ink, a - dir, b + dir, strokeWidth = 1.dp.toPx())
            }
            state.editor.selectionFrame()?.let { sel -> drawSelection(state, sel, ink, paper, dash) }
            state.marquee?.let { area ->
                val b = area.box
                val tl = state.toScreen(b.left, b.top); val br = state.toScreen(b.right, b.bottom)
                val line = DrawStroke(1.dp.toPx(), pathEffect = dash)
                when {
                    area.lasso != null -> {
                        val screen = area.lasso!!.chunked(2) { (x, y) -> state.toScreen(x, y) }.flatMap { listOf(it.x, it.y) }
                        drawPath(pathOf(screen).apply { close() }, ink, style = line)
                    }
                    area.oval -> drawOval(ink, tl, Size(br.x - tl.x, br.y - tl.y), style = line)
                    else -> drawRect(ink, tl, Size(br.x - tl.x, br.y - tl.y), style = line)
                }
            }
            drawLassoPolygon(state, ink, paper, dash)
            state.eraserAt?.let { drawCircle(ink, state.eraserRadius * state.scale, it, style = DrawStroke(1.dp.toPx())) }
        }
    }
}

/** The arrow-shaped cursor that best matches dragging [h] on a frame turned [angle] degrees. */
private fun resizeCursor(h: Handle, angle: Float): Int {
    // the handle's direction from the frame's centre, turned with the frame, to the nearest 45 degrees
    val deg = Math.toDegrees(kotlin.math.atan2(h.dy.toDouble(), h.dx.toDouble())) + angle
    val octant = (((deg / 45.0).let { kotlin.math.round(it) }.toInt() % 8) + 8) % 8
    return when (octant) {
        0, 4 -> Cursor.E_RESIZE_CURSOR
        2, 6 -> Cursor.N_RESIZE_CURSOR
        1, 5 -> Cursor.SE_RESIZE_CURSOR
        else -> Cursor.NE_RESIZE_CURSOR
    }
}

private fun pathOf(points: List<Float>): Path {
    val path = Path()
    path.moveTo(points[0], points[1])
    var i = 2
    while (i + 1 < points.size) {
        path.lineTo(points[i], points[i + 1])
        i += 2
    }
    return path
}

private fun DrawScope.drawInk(s: Stroke, path: Path, ink: Color) {
    if (s.pointCount == 1) drawCircle(ink, s.width / 2f, Offset(s.points[0], s.points[1]))
    else drawPath(path, ink, style = DrawStroke(s.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawShape(s: Shape, ink: Color) {
    val line = DrawStroke(s.width, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val box = s.box
    val tl = Offset(box.left, box.top)
    val size = Size(box.width, box.height)
    val center = Offset(box.centerX, box.centerY)
    when (s.kind) {
        ShapeKind.Rectangle -> rotate(s.rotation, pivot = center) {
            if (s.filled) drawRect(ink, tl, size)
            drawRect(ink, tl, size, style = DrawStroke(s.width, join = StrokeJoin.Miter))
        }
        ShapeKind.Oval -> rotate(s.rotation, pivot = center) {
            if (s.filled) drawOval(ink, tl, size)
            drawOval(ink, tl, size, style = line)
        }
        ShapeKind.Polygon, ShapeKind.Freeform -> {
            val path = pathOf(s.outline()).apply { close() }
            if (s.filled) drawPath(path, ink)
            drawPath(path, ink, style = line)
        }
        ShapeKind.Line -> drawPath(pathOf(s.points), ink, style = line)
        ShapeKind.Arrow -> {
            drawPath(pathOf(s.arrowShaft()), ink, style = line)
            s.arrowHead()?.let { head ->
                val path = pathOf(head).apply { close() }
                drawPath(path, ink)
                drawPath(path, ink, style = DrawStroke(max(1f, s.width / 2f), join = StrokeJoin.Round))
            }
        }
    }
}

private fun DrawScope.drawPicture(state: EditorState, e: ImageBox, ink: Color) {
    val bitmap = state.images[e.file]
    rotate(e.rotation, pivot = Offset(e.x, e.y)) {
        if (bitmap == null) {
            drawRect(ink, Offset(e.x, e.y), Size(e.width, e.height), style = DrawStroke(1f / state.scale))
        } else {
            translate(e.x, e.y) {
                scale(e.width / bitmap.width, e.height / bitmap.height, pivot = Offset.Zero) { drawImage(bitmap) }
            }
        }
    }
}

/** A freeform polygon shape being placed, in canvas units (see the phone's CanvasSurface). */
private fun DrawScope.drawFreeformInProgress(state: EditorState, ink: Color) {
    val pts = state.lassoPolygon.toList()
    if (pts.size < 4) {
        drawCircle(ink, state.shapeWidth / 2f, Offset(pts[0], pts[1]))
        return
    }
    val line = DrawStroke(state.shapeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    if (pts.size >= 6) {
        if (state.shapeFilled) drawPath(pathOf(pts).apply { close() }, ink, alpha = 0.3f)
        drawPath(pathOf(listOf(pts[pts.size - 2], pts[pts.size - 1], pts[0], pts[1])), ink, style = line, alpha = 0.3f)
    }
    drawPath(pathOf(pts), ink, style = line)
}

private fun DrawScope.drawLassoPolygon(state: EditorState, ink: Color, paper: Color, dash: PathEffect) {
    val pts = state.lassoPolygon.toList().chunked(2) { (x, y) -> state.toScreen(x, y) }
    if (pts.isEmpty()) return
    // a freeform shape draws its own sides (in canvas units); only the corner marks go on top
    if (!state.placingFreeform) {
        val width = 1.dp.toPx()
        for (i in 1 until pts.size) drawLine(ink, pts[i - 1], pts[i], strokeWidth = width, pathEffect = dash)
        if (pts.size >= 3) drawLine(ink, pts.last(), pts.first(), strokeWidth = width, pathEffect = dash, alpha = 0.4f)
    }
    val dot = 3.dp.toPx()
    pts.drop(1).forEach { drawCircle(ink, dot, it) }
    val ring = 7.dp.toPx()
    drawCircle(paper, ring, pts.first())
    drawCircle(ink, ring, pts.first(), style = DrawStroke(1.5.dp.toPx()))
    drawCircle(ink, dot, pts.first())
}

private fun DrawScope.drawSelection(state: EditorState, sel: OrientedBox, ink: Color, paper: Color, dash: PathEffect) {
    withTransform({
        translate(state.offset.x, state.offset.y)
        rotate(sel.angle, pivot = Offset.Zero)
    }) { drawFrame(state, state.selectionFrame(sel), ink, paper, dash) }
}

private fun DrawScope.drawFrame(state: EditorState, frame: Rect, ink: Color, paper: Color, dash: PathEffect) {
    drawRect(ink, frame.topLeft, frame.size, style = DrawStroke(1.dp.toPx(), pathEffect = dash))
    val half = 4.dp.toPx()
    for (h in Handle.entries) {
        val corner = state.handlePosition(frame, h) - Offset(half, half)
        drawRect(paper, corner, Size(half * 2, half * 2))
        drawRect(ink, corner, Size(half * 2, half * 2), style = DrawStroke(1.dp.toPx()))
    }
    val c = state.rotateHandlePosition(frame)
    val r = 8.dp.toPx()
    val line = 1.2.dp.toPx()
    val toCorner = Offset(frame.right, frame.top) - c
    if (abs(toCorner.getDistance()) > 0f) drawLine(ink, c + toCorner * (r / toCorner.getDistance()), Offset(frame.right, frame.top), strokeWidth = 1.dp.toPx())
    drawCircle(paper, r, c)
    drawCircle(ink, r, c, style = DrawStroke(line))
    val ar = 3.6.dp.toPx()
    drawArc(ink, startAngle = -60f, sweepAngle = 280f, useCenter = false, topLeft = c - Offset(ar, ar), size = Size(ar * 2, ar * 2), style = DrawStroke(line, cap = StrokeCap.Round))
    val endA = Math.toRadians(220.0)
    val tip = c + Offset((ar * kotlin.math.cos(endA)).toFloat(), (ar * kotlin.math.sin(endA)).toFloat())
    val along = Offset(-kotlin.math.sin(endA).toFloat(), kotlin.math.cos(endA).toFloat())
    val out = Offset(kotlin.math.cos(endA).toFloat(), kotlin.math.sin(endA).toFloat())
    val headLen = 2.5.dp.toPx()
    drawLine(ink, tip, tip - along * headLen + out * headLen * 0.8f, strokeWidth = line, cap = StrokeCap.Round)
    drawLine(ink, tip, tip - along * headLen - out * headLen * 0.8f, strokeWidth = line, cap = StrokeCap.Round)
}
