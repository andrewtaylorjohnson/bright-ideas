package com.andre.ideas

import com.andre.ideas.model.Box as WorldBox
import com.andre.ideas.model.Limits
import com.andre.ideas.model.TextEdit
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.andre.ideas.model.AudioClip
import com.andre.ideas.model.Handle
import com.andre.ideas.model.ImageBox
import com.andre.ideas.model.OrientedBox
import com.andre.ideas.model.Shape
import com.andre.ideas.model.ShapeKind
import com.andre.ideas.model.Stroke
import com.andre.ideas.model.TextBox
import com.andre.ideas.model.TextMeasure
import com.andre.ideas.model.MARKER_EM
import com.andre.ideas.model.boundsOf
import com.andre.ideas.model.rotatePoints
import com.andre.ideas.model.rotateVector
import com.thelightphone.sdk.ui.LightThemeTokens
import java.util.IdentityHashMap
import kotlin.math.max

/** The framed, endless drawing surface. */
@Composable
fun CanvasSurface(vm: CanvasViewModel, modifier: Modifier = Modifier) {
    val colors = LightThemeTokens.colors
    val ink = colors.content
    val paper = colors.background
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val fontFamily = LightThemeTokens.typography.copy.fontFamily

    fun style(fontSizePx: Float) = TextStyle(
        color = ink,
        fontFamily = fontFamily,
        fontSize = with(density) { fontSizePx.toSp() },
        lineHeight = 1.25.em,
    )

    /** Lays out canvas text, list markers and all (see [measureCanvasText]). */
    fun layout(text: String, fontSizePx: Float, width: Float) = measurer.measureCanvasText(
        text, style(fontSizePx), width, MARKER_EM,
        indent = with(density) { (fontSizePx * MARKER_EM).toSp() },
    )

    /** The text being typed, laid out in canvas units. */
    fun editLayout(edit: TextEdit) = layout(vm.textState.text.toString(), edit.fontSize, edit.layoutWidth)

    SideEffect {
        vm.touchSlop = with(density) { 10.dp.toPx() }
        vm.snapPx = with(density) { Limits.SNAP_DP.dp.toPx() }
        vm.handleRadius = with(density) { 20.dp.toPx() }
        vm.selectionPad = with(density) { 4.dp.toPx() }
        vm.rotateOffset = with(density) { 22.dp.toPx() }
        vm.smoothPx = with(density) { 2.dp.toPx() }
        vm.readableTextPx = with(density) { 16.dp.toPx() }
        vm.setTextMeasure(
            TextMeasure { text, fontSize, maxWidth ->
                val r = layout(text, fontSize, maxWidth)
                // a little slack so a remeasure never wraps differently
                (r.size.width + fontSize * 0.1f) to r.size.height.toFloat()
            },
        )
        vm.textOffsetAt = { w ->
            vm.textEdit?.let { edit ->
                val l = editLayout(edit)
                val slack = edit.fontSize * 0.5f
                // into the text's own (unrotated) frame
                val (lx, ly) = rotateVector(w.x - edit.x, w.y - edit.y, -edit.rotation)
                val inside = lx in -slack..max(l.size.width.toFloat(), edit.fontSize) + slack &&
                    ly in -slack..l.size.height + slack
                if (inside) l.getOffsetForPosition(Offset(lx, ly)).coerceAtMost(vm.textState.text.length) else null
            }
        }
        vm.listItemAt = { box, w, slack ->
            val (lx, ly) = rotateVector(w.x - box.x, w.y - box.y, -box.rotation)
            listItemAt(layout(box.text, box.fontSize, box.width), box.text, lx, ly, slack)
        }
        vm.listLineAt = { box, w ->
            val (lx, ly) = rotateVector(w.x - box.x, w.y - box.y, -box.rotation)
            lineAt(layout(box.text, box.fontSize, box.width), box.text, lx, ly)
        }
    }

    // keep the cursor in view as the user types, and when the keyboard makes the canvas shorter
    val edit = vm.textEdit
    LaunchedEffect(edit) {
        if (edit == null) return@LaunchedEffect
        snapshotFlow { Triple(vm.textState.text.toString(), vm.textState.selection, vm.viewport) }
            .collect { (text, sel, _) ->
                vm.onTyped() // Return in a list bullets the next line (and changes the text again)
                vm.updateCaps()
                val l = layout(text, edit.fontSize, edit.layoutWidth)
                val c = l.getCursorRect(sel.start.coerceIn(0, text.length))
                val corners = rotatePoints(
                    listOf(c.left, c.top, c.right + 1f, c.top, c.right + 1f, c.bottom, c.left, c.bottom),
                    0f, 0f, edit.rotation,
                )
                val b = boundsOf(corners)
                vm.bringIntoView(Rect(edit.x + b.left, edit.y + b.top, edit.x + b.right, edit.y + b.bottom))
            }
    }

    val paths = remember { IdentityHashMap<Stroke, Path>() }

    // the clip being recorded breathes, about once a second (only animates while recording)
    val pulse = if (vm.recording) {
        rememberInfiniteTransition(label = "recording").animateFloat(
            0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "pulse",
        )
    } else {
        null
    }

    Box(
        modifier
            .border(1.dp, ink)
            .padding(1.dp)
            .clipToBounds()
            .onSizeChanged { vm.viewport = it },
    ) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(vm) { canvasGestures(vm) },
        ) {
            @Suppress("UNUSED_VARIABLE")
            val v = vm.version // redraw on every edit
            val elements = vm.editor.elements
            if (paths.size > elements.size * 2 + 32) paths.clear()

            val editing = vm.textEdit
            withTransform({
                translate(vm.offset.x, vm.offset.y)
                scale(vm.scale, vm.scale, pivot = Offset.Zero)
            }) {
                // only what's on screen (a little margin for thick lines and text that's grown)
                val view = WorldBox(
                    -vm.offset.x / vm.scale, -vm.offset.y / vm.scale,
                    (size.width - vm.offset.x) / vm.scale, (size.height - vm.offset.y) / vm.scale,
                ).inflate(24.dp.toPx() / vm.scale)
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
                        is ImageBox -> drawPicture(vm, e, ink)
                        is AudioClip -> drawAudioClip(
                            e, vm.clipPositions[e.id] ?: 0L, vm.playingClip == e.id && vm.clipPlaying,
                            ink, 1.dp.toPx() / vm.scale,
                        ) { text, size -> measurer.measure(text, style(size)) }
                        is Shape -> drawShape(e, ink)
                    }
                }
                if (vm.liveStroke.size >= 2) {
                    val live = Stroke("live", vm.smoothed(vm.liveStroke.toList()), vm.brushSize)
                    drawInk(live, pathOf(live.points), ink)
                }
                vm.recordingClip?.let {
                    drawRecordingClip(
                        it, vm.recordedMs, vm.liveLevels, vm.liveScrolled, pulse?.value ?: 0f,
                        ink, 1.dp.toPx() / vm.scale,
                    ) { text, size -> measurer.measure(text, style(size)) }
                }
                vm.liveShape?.let { drawShape(it, ink) }
                if (vm.placingFreeform) drawFreeformInProgress(vm, ink)
                if (editing != null) rotate(editing.rotation, pivot = Offset(editing.x, editing.y)) {
                    val l = editLayout(editing)
                    drawText(l, topLeft = Offset(editing.x, editing.y))
                    val text = vm.textState.text
                    drawListMarkers(l, text.toString(), Offset(editing.x, editing.y), editing.fontSize, ink)
                    val c = l.getCursorRect(vm.textState.selection.start.coerceIn(0, text.length))
                    val px = 1f / vm.scale
                    drawRect(
                        ink,
                        Offset(editing.x + c.left, editing.y + c.top),
                        Size(2.dp.toPx() * px, c.height),
                    )
                    // a light dashed frame shows which box is being typed into
                    val pad = 4.dp.toPx() * px
                    val w = max(l.size.width.toFloat(), editing.fontSize) + pad * 2
                    drawRect(
                        ink,
                        Offset(editing.x - pad, editing.y - pad),
                        Size(w, l.size.height + pad * 2),
                        style = DrawStroke(1.dp.toPx() * px, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx() * px, 4.dp.toPx() * px))),
                        alpha = 0.6f,
                    )
                }
            }

            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
            // guides along the sides a moved selection has lined up with (snapping)
            vm.editor.snapGuides.forEach { g ->
                val a = vm.toScreen(g.x1, g.y1); val b = vm.toScreen(g.x2, g.y2)
                val ext = 8.dp.toPx()
                val dir = if (a.x == b.x) Offset(0f, ext) else Offset(ext, 0f)
                drawLine(ink, a - dir, b + dir, strokeWidth = 1.dp.toPx())
            }
            vm.editor.selectionFrame()?.let { sel -> drawSelection(vm, sel, ink, paper, dash) }
            vm.marquee?.let { area ->
                val b = area.box
                val tl = vm.toScreen(b.left, b.top); val br = vm.toScreen(b.right, b.bottom)
                val line = DrawStroke(1.dp.toPx(), pathEffect = dash)
                val lasso = area.lasso
                when {
                    lasso != null -> {
                        val screen = lasso.chunked(2) { (x, y) -> vm.toScreen(x, y) }.flatMap { listOf(it.x, it.y) }
                        drawPath(pathOf(screen).apply { close() }, ink, style = line)
                    }
                    area.oval -> drawOval(ink, tl, Size(br.x - tl.x, br.y - tl.y), style = line)
                    else -> drawRect(ink, tl, Size(br.x - tl.x, br.y - tl.y), style = line)
                }
            }
            drawLassoPolygon(vm, ink, paper, dash)
            vm.eraserAt?.let { drawCircle(ink, vm.eraserRadius * vm.scale, it, style = DrawStroke(1.dp.toPx())) }
        }

    }
}

/** One finger uses the current tool; two fingers pan and zoom. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.canvasGestures(vm: CanvasViewModel) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        first.consume()
        vm.onDown(first.position)
        // held still long enough, a list item can be picked up (see CanvasViewModel.onHold)
        val holdAt = first.uptimeMillis + Limits.HOLD_ITEM_MILLIS
        var holding = true
        var multi = false
        var last = first.position
        var pair: Pair<PointerId, PointerId>? = null
        var lastCentroid = Offset.Zero
        var lastSpan = 0f
        while (true) {
            val event = if (!holding) awaitPointerEvent() else {
                val wait = holdAt - (currentEvent.changes.firstOrNull()?.uptimeMillis ?: first.uptimeMillis)
                withTimeoutOrNull(wait.coerceAtLeast(1L)) { awaitPointerEvent() }
            }
            if (event == null) {
                holding = false
                vm.onHold(last)
                continue
            }
            val down = event.changes.filter { it.pressed }
            if (holding && (down.size != 1 || (down[0].position - first.position).getDistance() > vm.touchSlop)) holding = false
            if (down.isEmpty()) {
                if (multi) vm.onTransformEnd() else vm.onUp(last)
                break
            }
            if (down.size >= 2) {
                val a = down[0]; val b = down[1]
                val centroid = (a.position + b.position) / 2f
                val span = (a.position - b.position).getDistance()
                if (!multi) {
                    multi = true
                    vm.onCancel()
                }
                if (pair == (a.id to b.id) && lastSpan > 0f) {
                    vm.onTransform(centroid, centroid - lastCentroid, span / lastSpan)
                }
                pair = a.id to b.id
                lastCentroid = centroid
                lastSpan = span
            } else if (!multi) {
                last = down[0].position
                vm.onMove(last)
            } else {
                pair = null // one finger left after a pinch: wait for it to lift
            }
            event.changes.forEach { it.consume() }
        }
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
    if (s.pointCount == 1) {
        drawCircle(ink, s.width / 2f, Offset(s.points[0], s.points[1]))
    } else {
        drawPath(path, ink, style = DrawStroke(s.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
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

private fun DrawScope.drawPicture(vm: CanvasViewModel, e: ImageBox, ink: Color) {
    val bitmap = vm.images[e.file]
    rotate(e.rotation, pivot = Offset(e.x, e.y)) {
        if (bitmap == null) {
            drawRect(ink, Offset(e.x, e.y), Size(e.width, e.height), style = DrawStroke(1f / vm.scale))
        } else {
            translate(e.x, e.y) {
                scale(e.width / bitmap.width, e.height / bitmap.height, pivot = Offset.Zero) {
                    drawImage(bitmap)
                }
            }
        }
    }
}

/**
 * The polygon lasso being placed: dashed sides through its corners, a fainter dashed side back
 * to the start to preview the shape, and a ring on the first corner (tap it to close).
 */
private fun DrawScope.drawLassoPolygon(vm: CanvasViewModel, ink: Color, paper: Color, dash: PathEffect) {
    val pts = vm.lassoPolygon.toList().chunked(2) { (x, y) -> vm.toScreen(x, y) }
    if (pts.isEmpty()) return
    // a freeform shape draws its own sides (in canvas units); only the corner marks go on top
    if (!vm.placingFreeform) {
        val line = DrawStroke(1.dp.toPx(), pathEffect = dash)
        for (i in 1 until pts.size) drawLine(ink, pts[i - 1], pts[i], strokeWidth = line.width, pathEffect = dash)
        if (pts.size >= 3) {
            drawLine(ink, pts.last(), pts.first(), strokeWidth = line.width, pathEffect = dash, alpha = 0.4f)
        }
    }
    val dot = 3.dp.toPx()
    pts.drop(1).forEach { drawCircle(ink, dot, it) }
    val ring = 7.dp.toPx()
    drawCircle(paper, ring, pts.first())
    drawCircle(ink, ring, pts.first(), style = DrawStroke(1.5.dp.toPx()))
    drawCircle(ink, dot, pts.first())
}

/**
 * A freeform polygon shape being placed (drawn in canvas units): its sides so far at the line
 * thickness, a faint side back to the first corner, and a faint fill if it'll be filled.
 */
private fun DrawScope.drawFreeformInProgress(vm: CanvasViewModel, ink: Color) {
    val pts = vm.lassoPolygon.toList()
    if (pts.size < 4) {
        drawCircle(ink, vm.shapeWidth / 2f, Offset(pts[0], pts[1]))
        return
    }
    val line = DrawStroke(vm.shapeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    if (pts.size >= 6) {
        if (vm.shapeFilled) drawPath(pathOf(pts).apply { close() }, ink, alpha = 0.3f)
        drawPath(pathOf(listOf(pts[pts.size - 2], pts[pts.size - 1], pts[0], pts[1])), ink, style = line, alpha = 0.3f)
    }
    drawPath(pathOf(pts), ink, style = line)
}

/** The dashed frame, its handles and the rotate handle, all turned with the selection. */
private fun DrawScope.drawSelection(vm: CanvasViewModel, sel: OrientedBox, ink: Color, paper: Color, dash: PathEffect) {
    withTransform({
        translate(vm.offset.x, vm.offset.y)
        rotate(sel.angle, pivot = Offset.Zero)
    }) { drawFrame(vm, vm.selectionFrame(sel), ink, paper, dash) }
}

/** Drawn in frame pixels (see [CanvasViewModel.toFramePx]). */
private fun DrawScope.drawFrame(vm: CanvasViewModel, frame: Rect, ink: Color, paper: Color, dash: PathEffect) {
    drawRect(ink, frame.topLeft, frame.size, style = DrawStroke(1.dp.toPx(), pathEffect = dash))
    val half = 5.dp.toPx()
    for (h in Handle.entries) {
        val corner = vm.handlePosition(frame, h) - Offset(half, half)
        drawRect(paper, corner, Size(half * 2, half * 2))
        drawRect(ink, corner, Size(half * 2, half * 2), style = DrawStroke(1.5.dp.toPx()))
    }

    // the rotate handle: a round button with a turning arrow, on a short stalk off the corner
    val c = vm.rotateHandlePosition(frame)
    val r = 10.dp.toPx()
    val line = 1.5.dp.toPx()
    val toCorner = Offset(frame.right, frame.top) - c
    drawLine(ink, c + toCorner * (r / toCorner.getDistance()), Offset(frame.right, frame.top), strokeWidth = 1.dp.toPx())
    drawCircle(paper, r, c)
    drawCircle(ink, r, c, style = DrawStroke(line))
    // a turning arrow: an open arc with a solid arrowhead past its end, a clear gap before its start
    val ar = 4.5.dp.toPx()
    drawArc(
        ink, startAngle = -50f, sweepAngle = 245f, useCenter = false,
        topLeft = c - Offset(ar, ar), size = Size(ar * 2, ar * 2),
        style = DrawStroke(line, cap = StrokeCap.Butt),
    )
    // the head's base sits across the arc's end (-50 + 245 = 195 degrees); its tip points on,
    // along the circle, so neither barb lies on the arc
    val endA = Math.toRadians(195.0)
    val cosA = kotlin.math.cos(endA).toFloat(); val sinA = kotlin.math.sin(endA).toFloat()
    val end = c + Offset(ar * cosA, ar * sinA)
    val along = Offset(-sinA, cosA) // clockwise tangent
    val out = Offset(cosA, sinA)
    val headLen = 3.5.dp.toPx()
    val headHalf = 2.6.dp.toPx()
    val head = Path().apply {
        moveTo(end.x + out.x * headHalf, end.y + out.y * headHalf)
        lineTo(end.x - out.x * headHalf, end.y - out.y * headHalf)
        val tip = end + along * headLen - out * (headLen * headLen / (2f * ar)) // stays on the circle
        lineTo(tip.x, tip.y)
        close()
    }
    drawPath(head, ink)
}
