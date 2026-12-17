package com.andre.ideas.desktop

import com.andre.ideas.model.Tool
import com.andre.ideas.model.MarqueeKind
import com.andre.ideas.model.TextKind
import com.andre.ideas.model.ToolSettings
import com.andre.ideas.model.TextEdit
import com.andre.ideas.model.Limits
import com.andre.ideas.model.snapAngle
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntSize
import com.andre.ideas.model.Area
import com.andre.ideas.model.AUDIO_SAMPLE_RATE
import com.andre.ideas.model.AudioClip
import com.andre.ideas.model.ClipWriter
import com.andre.ideas.model.LevelMeter
import com.andre.ideas.model.findClipSpot
import com.andre.ideas.model.Box
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.CanvasEditor
import com.andre.ideas.model.Handle
import com.andre.ideas.model.ImageBox
import com.andre.ideas.model.Element
import com.andre.ideas.model.mediaFiles
import com.andre.ideas.model.OrientedBox
import com.andre.ideas.model.Shape
import com.andre.ideas.model.ShapeKind
import com.andre.ideas.model.TextBox
import com.andre.ideas.model.TextMeasure
import com.andre.ideas.model.BULLET
import com.andre.ideas.model.ListItem
import com.andre.ideas.model.Marker
import com.andre.ideas.model.UNCHECKED
import com.andre.ideas.model.continueList
import com.andre.ideas.model.moveLine
import com.andre.ideas.model.tidyList
import com.andre.ideas.model.toggleCheck
import com.andre.ideas.model.normalizeDegrees
import com.andre.ideas.model.rotateVector
import com.andre.ideas.model.smoothLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round





/** What the mouse is doing right now. */
private sealed interface Drag {
    data object None : Drag
    data object Draw : Drag
    data object Erase : Drag
    data class Pending(val down: Offset, val hitId: String?) : Drag
    data class Move(val down: Offset, val started: Boolean = false) : Drag
    data class Resize(val down: Offset, val handle: Handle, val angle: Float, val started: Boolean = false) : Drag
    data class Rotate(val down: Offset, val center: Offset, val startAngle: Float, val frameAngle: Float, val started: Boolean = false) : Drag
    data class Marquee(val down: Offset) : Drag
    data object PlacePoint : Drag
    data class DrawShape(val down: Offset) : Drag
    data class Pan(val down: Offset, val startOffset: Offset) : Drag
    /** Dragging list item [line] of text box [id] up or down (after pressing and holding it). */
    data class Reorder(val id: String, val line: Int) : Drag
    /** Dragging along audio clip [id]'s timeline. */
    data class Scrub(val id: String) : Drag
}

/**
 * One open canvas on the desktop: the phone's [CanvasViewModel] logic (same tools, same
 * selection rules, same [CanvasEditor] underneath) driven by a mouse instead of fingers.
 * The left button uses the tool; the right or middle button moves the view; the scroll wheel zooms.
 */
class EditorState(
    val canvasId: String,
    private val library: Library,
    /** The folder a new canvas goes in (a canvas already saved stays in its own). */
    private val newFolder: String? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val editor = CanvasEditor(measure = { _, _, _ -> 0f to 0f })

    /** Bumped after every change to [editor], so the canvas redraws. */
    var version by mutableIntStateOf(0)
        private set

    /** This canvas's own tool settings, as last left here (a new canvas starts on the defaults). */
    private val savedTools = library.loadTools(canvasId)

    var tool by mutableStateOf(savedTools.tool)
        private set
    var erasing by mutableStateOf(savedTools.erasing)
        private set
    var brushSize by mutableFloatStateOf(savedTools.brushSize)
        private set
    var textSize by mutableFloatStateOf(savedTools.textSize)
        private set
    var textKind by mutableStateOf(savedTools.textKind)
        private set
    var shapeKind by mutableStateOf(savedTools.shapeKind)
        private set
    var shapeFilled by mutableStateOf(savedTools.shapeFilled)
        private set
    var shapeWidth by mutableFloatStateOf(savedTools.shapeWidth)
        private set
    var polygonSides by mutableIntStateOf(savedTools.polygonSides)
        private set
    var marqueeKind by mutableStateOf(savedTools.marqueeKind)
        private set

    // the view: screen = world * scale + offset
    var offset by mutableStateOf(Offset.Zero)
        private set
    var scale by mutableFloatStateOf(1f)
        private set
    var viewport by mutableStateOf(IntSize.Zero)

    val liveStroke = mutableStateListOf<Float>()
    var liveShape by mutableStateOf<Shape?>(null)
        private set
    var marquee by mutableStateOf<Area?>(null)
        private set
    /** Corners of the polygon lasso, or of a freeform polygon shape, being placed (x/y pairs). */
    val lassoPolygon = mutableStateListOf<Float>()
    private val arrowPoints = ArrayList<Float>()
    /** Where the eraser is, on screen: while erasing, or hovering with the eraser picked. */
    var eraserAt by mutableStateOf<Offset?>(null)
        private set

    val images = mutableStateMapOf<String, ImageBitmap>()

    // set by the canvas from the screen's density
    var touchSlop = 6f
    /** How near (screen px) a moved selection's side must come to another's to line up; 0 = off. */
    var snapPx = 8f
    var handleRadius = 12f
    var selectionPad = 6f
    var rotateOffset = 30f
    var smoothPx = 3f

    fun smoothed(points: List<Float>) = smoothLine(points, smoothPx / scale)

    private var drag: Drag = Drag.None

    var name by mutableStateOf<String?>(null)
        private set
    val title: String get() = doc().title

    /** The canvas's file is there but couldn't be read: it's shown empty and never saved. */
    val unreadable: Boolean

    init {
        val loaded = runCatching { library.load(canvasId) }
        unreadable = loaded.isFailure
        val doc = loaded.getOrNull() ?: CanvasDoc(canvasId)
        editor.replaceAll(doc.elements)
        offset = Offset(doc.viewX, doc.viewY)
        scale = doc.viewScale
        name = doc.name
        if (!unreadable) library.pruneImages(doc)
        doc.elements.filterIsInstance<ImageBox>().forEach { loadImage(it.file) }
    }

    /** Saves the view and stops background work. Call when leaving the canvas. */
    fun close() {
        finishRecording()
        sound.release()
        if (textEdit != null) finishTextEdit()
        if (!unreadable) library.saveLater(doc(), viewOnly = true)
        scope.cancel()
    }

    private fun doc() = CanvasDoc(canvasId, editor.elements, offset.x, offset.y, scale, name, newFolder)

    fun rename(newName: String) {
        name = newName.trim().ifBlank { null }
        changed()
    }

    private fun changed(save: Boolean = true) {
        stopIfClipGone()
        version++
        if (save && !unreadable) library.saveLater(doc())
    }

    fun toWorld(p: Offset) = Offset((p.x - offset.x) / scale, (p.y - offset.y) / scale)
    fun toScreen(x: Float, y: Float) = Offset(x * scale + offset.x, y * scale + offset.y)

    // ---- tools and their settings ----

    fun pickTool(t: Tool) {
        selectionMenu = false
        if (t == tool) return
        if (textEdit != null) finishTextEdit()
        cancelLasso()
        if (t == Tool.Brush || t == Tool.Text || t == Tool.Shape) editor.clearSelection()
        tool = t
        rememberTools()
        eraserAt = null
        version++
    }

    fun useEraser(on: Boolean) { erasing = on; rememberTools() }
    fun setBrush(size: Float) { brushSize = size; rememberTools() }
    fun setText(size: Float) { textSize = size; rememberTools() }
    fun chooseTextKind(kind: TextKind) { textKind = kind; rememberTools() }
    fun setShape(kind: ShapeKind) {
        if (kind != shapeKind) cancelLasso()
        shapeKind = kind
        rememberTools()
    }
    fun setFilled(filled: Boolean) { shapeFilled = filled; rememberTools() }
    fun setLineWidth(width: Float) { shapeWidth = width; rememberTools() }
    fun setSides(sides: Int) {
        polygonSides = sides.coerceIn(Shape.MIN_SIDES, Shape.MAX_SIDES)
        rememberTools()
    }
    fun setMarquee(kind: MarqueeKind) {
        if (kind != marqueeKind) cancelLasso()
        marqueeKind = kind
        rememberTools()
    }

    /** Saves this canvas's tool settings as they are now. */
    private fun rememberTools() = library.saveTools(
        canvasId,
        ToolSettings(tool, erasing, brushSize, textSize, textKind, shapeKind, shapeFilled, shapeWidth, polygonSides, marqueeKind),
    )

    fun undo() { if (textEdit == null && editor.undo()) changed() }
    fun redo() { if (textEdit == null && editor.redo()) changed() }

    fun deselect() {
        selectionMenu = false
        editor.clearSelection()
        version++
    }

    fun selectAll() {
        if (textEdit != null) return
        if (tool != Tool.Select && tool != Tool.Marquee) pickTool(Tool.Select)
        editor.select(editor.elements.mapTo(mutableSetOf()) { it.id })
        version++
    }

    fun deleteSelection() {
        selectionMenu = false
        editor.deleteSelection()
        changed()
    }

    val eraserRadius get() = max(3f, brushSize * 1.5f)

    /**
     * Frames the selection (up to 2x, with room for its handles), or with nothing selected fits
     * everything in view, never zooming in past normal size.
     */
    fun showAll() {
        val sel = editor.selectionBounds()
        val b = sel ?: editor.contentBounds()
        if (b == null || viewport.width == 0) {
            scale = 1f
            offset = Offset.Zero
        } else {
            val margin = touchSlop * if (sel != null) 12f else 6f
            val fit = min((viewport.width - margin * 2) / max(b.width, 1f), (viewport.height - margin * 2) / max(b.height, 1f))
            scale = fit.coerceIn(Limits.MIN_SCALE, if (sel != null) Limits.SELECTION_FIT_MAX else 1f)
            offset = Offset(viewport.width / 2f - b.centerX * scale, viewport.height / 2f - b.centerY * scale)
        }
        version++
        saveView()
    }

    // ---- the selection menu: copy, cut, paste | group, ungroup | delete ----

    var selectionMenu by mutableStateOf(false)
        private set

    /** Where the menu was opened (screen px): it sits there with nothing selected, and Paste puts things there. */
    var menuAt: Offset? = null
        private set

    private fun openMenu(at: Offset) {
        menuAt = at
        selectionMenu = true
    }

    val canCopy get() = editor.selection.isNotEmpty()
    val canPaste get() = clipboard != null
    val canGroup get() = editor.canGroup
    val canUngroup get() = editor.canUngroup

    /**
     * Keeps a copy of what's selected for pasting into any canvas. Any text in it also goes on the
     * system clipboard, which (pictures aside) tells Ctrl+V to paste these rather than an older picture.
     */
    fun copy() {
        val items = editor.selectedElements
        if (items.isEmpty()) return
        clipboard = Clipboard(items, canvasId)
        library.clipMedia(canvasId, mediaFiles(items))
        val text = items.filterIsInstance<TextBox>().joinToString("\n") { t -> t.text }
        runCatching {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null)
        }
        version++
    }

    fun cut() {
        if (editor.selection.isEmpty()) return
        copy()
        deleteSelection()
    }

    /**
     * Adds a copy of what was last copied or cut, centred where the menu was opened (or the
     * middle of the view, for Ctrl+V), and selects it. Pasting right on top of the originals
     * steps it a little below-right instead.
     */
    fun paste(atMenu: Boolean = true) {
        val clip = clipboard ?: return
        if (textEdit != null) finishTextEdit()
        val at = menuAt.takeIf { atMenu } ?: Offset(viewport.width / 2f, viewport.height / 2f)
        library.pasteMedia(canvasId, mediaFiles(clip.items))
        clip.items.forEach { if (it is ImageBox) loadImage(it.file) }
        val b = clip.items.map { it.bounds }.reduce { a, c -> a.union(c) }
        val w = toWorld(at)
        var dx = w.x - b.centerX
        var dy = w.y - b.centerY
        val nudge = 24f / scale
        if (clip.canvasId == canvasId && abs(dx) < nudge && abs(dy) < nudge) { dx = nudge; dy = nudge }
        editor.paste(clip.items, dx, dy)
        if (tool != Tool.Select && tool != Tool.Marquee) { tool = Tool.Select; rememberTools() }
        changed()
    }

    fun group() { if (editor.groupSelection()) changed() }
    fun ungroup() { if (editor.ungroupSelection()) changed() }

    fun closeSelectionMenu() { selectionMenu = false }

    /**
     * Right-click: opens the menu on the selection if [p] is on it (selecting what's there first,
     * if needed), or on empty canvas with nothing selected (for Paste).
     */
    fun onContextClick(p: Offset) {
        if (textEdit != null) return
        val sel = editor.selectionFrame()
        val inside = sel != null && framePx(sel).inflate(touchSlop).contains(toFramePx(p, sel.angle))
        if (!inside) {
            val w = toWorld(p)
            val hit = editor.hitTest(w.x, w.y, touchSlop / scale)
            if (hit == null) {
                deselect()
            } else {
                if (tool != Tool.Select && tool != Tool.Marquee) pickTool(Tool.Select)
                editor.select(setOf(hit.id))
            }
        }
        openMenu(p)
        version++
    }

    fun bringToFront() { if (editor.bringToFront()) changed() }
    fun sendToBack() { if (editor.sendToBack()) changed() }

    private var lastTap: Pair<Offset, Long>? = null

    private fun isDoubleTap(p: Offset): Boolean {
        val now = System.nanoTime() / 1_000_000
        val last = lastTap
        val double = last != null && now - last.second <= DOUBLE_CLICK_MILLIS && (p - last.first).getDistance() <= touchSlop * 3f
        lastTap = if (double) null else p to now
        return double
    }

    fun duplicate() {
        val nudge = 24f / scale
        if (editor.duplicateSelection(nudge, nudge).isEmpty()) return
        if (tool != Tool.Select && tool != Tool.Marquee) { tool = Tool.Select; rememberTools() }
        changed()
    }

    // ---- the left button (screen pixels) ----

    fun onDown(p: Offset) {
        selectionMenu = false
        val w = toWorld(p)
        if (textEdit != null) {
            drag = Drag.Pending(p, null)
            return
        }
        drag = when (tool) {
            Tool.Brush -> if (erasing) {
                editor.checkpoint()
                eraserAt = p
                eraseAt(w)
                Drag.Erase
            } else {
                liveStroke.clear()
                liveStroke += w.x; liveStroke += w.y
                Drag.Draw
            }
            Tool.Shape -> if (shapeKind == ShapeKind.Freeform) {
                // each click places a corner of the polygon
                lassoPolygon += w.x; lassoPolygon += w.y
                version++
                Drag.PlacePoint
            } else {
                Drag.DrawShape(p)
            }
            Tool.Select, Tool.Marquee -> if (placingLasso) {
                lassoPolygon += w.x; lassoPolygon += w.y
                Drag.PlacePoint
            } else {
                val sel = editor.selectionFrame()
                val q = sel?.let { toFramePx(p, it.angle) }
                val handle = if (sel != null && q != null) handleAt(q, sel) else null
                when {
                    sel != null && q != null && onRotateHandle(q, sel) -> {
                        editor.beginTransform()
                        val c = fromFramePx(selectionFrame(sel).center, sel.angle)
                        Drag.Rotate(p, c, angleOf(p - c), sel.angle)
                    }
                    handle != null && sel != null -> { editor.beginTransform(); Drag.Resize(p, handle, sel.angle) }
                    clipTimelineAt(p) != null -> startScrub(p)
                    sel != null && q != null && framePx(sel).inflate(touchSlop).contains(q) -> {
                        editor.beginTransform(); Drag.Move(p)
                    }
                    tool == Tool.Marquee && marqueeKind == MarqueeKind.Lasso -> {
                        editor.clearSelection()
                        lassoPolygon += w.x; lassoPolygon += w.y
                        version++
                        Drag.PlacePoint
                    }
                    else -> Drag.Pending(p, editor.hitTest(w.x, w.y, touchSlop / scale)?.id)
                }
            }
            Tool.Text -> if (clipTimelineAt(p) != null) startScrub(p)
            else Drag.Pending(p, (editor.hitTest(w.x, w.y, touchSlop / scale) as? TextBox)?.id)
        }
    }

    fun onMove(p: Offset) {
        when (val d = drag) {
            Drag.Draw -> {
                val w = toWorld(p)
                val n = liveStroke.size
                if (n < 2 || abs(liveStroke[n - 2] - w.x) + abs(liveStroke[n - 1] - w.y) >= 1.5f / scale) {
                    liveStroke += w.x; liveStroke += w.y
                }
            }
            Drag.Erase -> {
                val from = eraserAt ?: p
                val stepPx = max(2f, eraserRadius * scale / 2f)
                val steps = ceil((p - from).getDistance() / stepPx).toInt().coerceAtLeast(1)
                for (i in 1..steps) eraseAt(toWorld(from + (p - from) * (i / steps.toFloat())))
                eraserAt = p
            }
            is Drag.DrawShape -> {
                val a = toWorld(d.down); val b = toWorld(p)
                val points = when {
                    shapeKind != ShapeKind.Arrow -> listOf(a.x, a.y, b.x, b.y)
                    liveShape == null -> {
                        arrowPoints.clear()
                        arrowPoints += listOf(a.x, a.y, b.x, b.y)
                        arrowPoints.toList()
                    }
                    else -> {
                        val n = arrowPoints.size
                        if (abs(arrowPoints[n - 2] - b.x) + abs(arrowPoints[n - 1] - b.y) < 3f / scale) return
                        arrowPoints += b.x; arrowPoints += b.y
                        smoothed(arrowPoints)
                    }
                }
                liveShape = Shape(
                    "live", shapeKind, points, shapeWidth,
                    filled = shapeFilled && shapeKind != ShapeKind.Line && shapeKind != ShapeKind.Arrow,
                    sides = polygonSides,
                )
            }
            is Drag.Move -> {
                if (!d.started) {
                    if ((p - d.down).getDistance() < touchSlop) return
                    drag = d.copy(started = true)
                }
                editor.moveTo((p.x - d.down.x) / scale, (p.y - d.down.y) / scale, snapPx / scale, snapPx * (Limits.SNAP_REACH_DP / Limits.SNAP_DP) / scale)
                version++
            }
            is Drag.Resize -> {
                if (!d.started) {
                    if ((p - d.down).getDistance() < touchSlop / 2f) return
                    drag = d.copy(started = true)
                }
                val (dx, dy) = rotateVector(p.x - d.down.x, p.y - d.down.y, -d.angle)
                editor.resizeTo(d.handle, dx / scale, dy / scale)
                version++
            }
            is Drag.Rotate -> {
                if (!d.started) {
                    if ((p - d.down).getDistance() < touchSlop / 2f) return
                    drag = d.copy(started = true)
                }
                val target = snapAngle(normalizeDegrees(d.frameAngle + angleOf(p - d.center) - d.startAngle))
                editor.rotateTo(normalizeDegrees(target - d.frameAngle))
                version++
            }
            is Drag.Marquee -> {
                val a = toWorld(d.down); val b = toWorld(p)
                marquee = Area(Box.of(a.x, a.y, b.x, b.y), oval = marqueeKind == MarqueeKind.Oval)
            }
            Drag.PlacePoint -> {
                val w = toWorld(p)
                val n = lassoPolygon.size
                if (n >= 2) { lassoPolygon[n - 2] = w.x; lassoPolygon[n - 1] = w.y }
            }
            is Drag.Pan -> offset = d.startOffset + (p - d.down)
            is Drag.Scrub -> scrubTo(d.id, p)
            is Drag.Reorder -> {
                val box = editor.elements.firstOrNull { it.id == d.id } as? TextBox ?: return
                val target = listLineAt?.invoke(box, toWorld(p)) ?: return
                if (target == d.line) return
                editor.replaceText(d.id, moveLine(box.text, d.line, target), step = false)
                drag = d.copy(line = target)
                version++
            }
            is Drag.Pending -> {
                if ((p - d.down).getDistance() < touchSlop) return
                drag = when {
                    textEdit != null -> Drag.Pan(d.down, offset)
                    tool == Tool.Marquee -> Drag.Marquee(d.down)
                    tool == Tool.Select && d.hitId != null -> {
                        editor.select(setOf(d.hitId))
                        editor.beginTransform()
                        Drag.Move(d.down, started = true)
                    }
                    // with the select tool, dragging empty canvas draws a selection box
                    tool == Tool.Select -> Drag.Marquee(d.down)
                    else -> Drag.Pan(d.down, offset)
                }
                onMove(p)
            }
            Drag.None -> Unit
        }
    }

    fun onUp(p: Offset) {
        when (val d = drag) {
            Drag.Draw -> {
                if (liveStroke.size >= 2) editor.addStroke(smoothed(liveStroke.toList()), brushSize)
                liveStroke.clear()
                changed()
            }
            Drag.Erase -> {
                eraserAt = p
                if (editor.discardEmptyCheckpoint()) version++ else changed()
            }
            is Drag.DrawShape -> {
                val shape = liveShape
                liveShape = null
                val box = shape?.box
                if (shape != null && box != null && max(box.width, box.height) * scale >= touchSlop) {
                    editor.addShape(shape.copy(id = CanvasEditor.newId()))
                    changed()
                } else {
                    version++
                }
            }
            is Drag.Move, is Drag.Resize, is Drag.Rotate -> {
                editor.endTransform()
                val started = when (d) {
                    is Drag.Move -> d.started
                    is Drag.Resize -> d.started
                    else -> (d as Drag.Rotate).started
                }
                when {
                    !started && d is Drag.Rotate -> editor.discardEmptyCheckpoint()
                    !started -> {
                        editor.discardEmptyCheckpoint()
                        val button = clipButtonAt(p)
                        if (button != null) {
                            lastTap = null
                            toggleClip(button)
                        } else if (tickAt(p)) {
                            lastTap = null
                            changed()
                        } else if (isDoubleTap(p)) {
                            openMenu(p)
                        }
                        version++
                    }
                    editor.discardEmptyCheckpoint() -> version++
                    else -> changed()
                }
            }
            is Drag.Marquee -> {
                val area = marquee
                if (area != null) editor.selectIn(area) else editor.clearSelection()
                marquee = null
                version++
            }
            Drag.PlacePoint -> placedLassoPoint(p)
            is Drag.Pan -> saveView()
            is Drag.Reorder -> if (editor.discardEmptyCheckpoint()) version++ else changed()
            is Drag.Scrub -> {
                scrubTo(d.id, p)
                scrubbing = null
            }
            is Drag.Pending -> tap(p, d.hitId)
            Drag.None -> Unit
        }
        drag = Drag.None
    }

    /** The mouse moved with no button down: the eraser follows it. */
    fun onHover(p: Offset?) {
        val show = tool == Tool.Brush && erasing
        eraserAt = if (show) p else null
    }

    private val placingLasso get() = tool == Tool.Marquee && marqueeKind == MarqueeKind.Lasso && lassoPolygon.isNotEmpty()

    /** Corners of a freeform polygon shape are being placed (they're in [lassoPolygon]). */
    val placingFreeform get() = tool == Tool.Shape && shapeKind == ShapeKind.Freeform && lassoPolygon.isNotEmpty()

    private fun placedLassoPoint(p: Offset) {
        val n = lassoPolygon.size / 2
        if (n < 2) return
        val first = toScreen(lassoPolygon[0], lassoPolygon[1])
        val prev = toScreen(lassoPolygon[n * 2 - 4], lassoPolygon[n * 2 - 3])
        val onFirst = n >= 4 && (p - first).getDistance() <= handleRadius
        val onPrev = (p - prev).getDistance() <= touchSlop
        if (!onFirst && !onPrev) return
        dropLastLassoPoint()
        if (lassoPolygon.size / 2 >= 3) finishLasso()
    }

    private fun dropLastLassoPoint() {
        val n = lassoPolygon.size
        if (n >= 2) lassoPolygon.removeRange(n - 2, n)
    }

    private fun finishLasso() {
        if (tool == Tool.Shape) {
            val corners = lassoPolygon.toList()
            lassoPolygon.clear()
            editor.addShape(Shape(CanvasEditor.newId(), ShapeKind.Freeform, corners, shapeWidth, filled = shapeFilled))
            changed()
            return
        }
        val area = Area.lasso(lassoPolygon.toList())
        lassoPolygon.clear()
        if (area != null) editor.selectIn(area) else editor.clearSelection()
        version++
    }

    fun cancelLasso() { lassoPolygon.clear() }

    /** Escape: closes the menu, finishes typing, drops a half-placed lasso, or deselects. */
    fun onEscape() {
        when {
            selectionMenu -> selectionMenu = false
            textEdit != null -> finishTextEdit()
            lassoPolygon.isNotEmpty() -> cancelLasso()
            else -> deselect()
        }
        version++
    }

    // ---- moving the view: right/middle drag, scroll wheel ----

    private var panFrom: Pair<Offset, Offset>? = null

    fun onPanStart(p: Offset) { panFrom = p to offset }
    fun onPanMove(p: Offset) { panFrom?.let { (down, start) -> offset = start + (p - down) } }
    fun onPanEnd() { if (panFrom != null) { panFrom = null; saveView() } }

    /** The wheel zooms about the pointer (the user asked for this; panning is a right/middle drag). Sideways scrolling is ignored. */
    fun onScroll(p: Offset, delta: Offset) {
        if (delta.y == 0f) return
        val newScale = (scale * 1.12f.pow(-delta.y)).coerceIn(Limits.MIN_SCALE, Limits.MAX_SCALE)
        if (newScale == scale) return
        val f = newScale / scale
        offset = p - (p - offset) * f
        scale = newScale
        version++
        saveViewSoon()
    }

    private var viewSave: kotlinx.coroutines.Job? = null
    private fun saveViewSoon() {
        viewSave?.cancel()
        viewSave = scope.launch { kotlinx.coroutines.delay(600); saveView() }
    }

    private fun saveView() {
        if (editor.elements.isNotEmpty() && !unreadable) library.saveLater(doc(), viewOnly = true)
    }

    private fun eraseAt(w: Offset) {
        if (editor.erase(w.x, w.y, eraserRadius)) version++
    }

    // ---- the selection frame, in "frame pixels" (screen pixels along the frame's turned axes) ----

    fun toFramePx(p: Offset, angle: Float): Offset {
        val (x, y) = rotateVector(p.x - offset.x, p.y - offset.y, -angle)
        return Offset(x, y)
    }

    fun fromFramePx(q: Offset, angle: Float): Offset {
        val (x, y) = rotateVector(q.x, q.y, angle)
        return Offset(x + offset.x, y + offset.y)
    }

    private fun framePx(sel: OrientedBox) =
        sel.local.let { Rect(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }

    fun selectionFrame(sel: OrientedBox): Rect = framePx(sel).inflate(selectionPad)

    fun selectionScreenBounds(): Rect? {
        val sel = editor.selectionFrame() ?: return null
        val f = selectionFrame(sel)
        val pts = listOf(f.topLeft, f.topRight, f.bottomRight, f.bottomLeft).map { fromFramePx(it, sel.angle) }
        return Rect(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
    }

    fun handlePosition(frame: Rect, h: Handle) = Offset(
        when (h.dx) { -1 -> frame.left; 0 -> frame.center.x; else -> frame.right },
        when (h.dy) { -1 -> frame.top; 0 -> frame.center.y; else -> frame.bottom },
    )

    fun rotateHandlePosition(frame: Rect) = Offset(frame.right + rotateOffset, frame.top - rotateOffset)

    private fun onRotateHandle(q: Offset, sel: OrientedBox): Boolean {
        val frame = selectionFrame(sel)
        val d = (rotateHandlePosition(frame) - q).getDistance()
        return d <= handleRadius && d < (handlePosition(frame, Handle.TopRight) - q).getDistance()
    }

    /** The resize handle under the pointer ([p] in frame pixels), if any. */
    fun handleAt(p: Offset, sel: OrientedBox): Handle? {
        val frame = selectionFrame(sel)
        val (h, d) = Handle.entries.map { h -> h to (handlePosition(frame, h) - p).getDistance() }.minBy { it.second }
        val reach = when {
            !frame.contains(p) -> handleRadius
            min(frame.width, frame.height) < handleRadius * 3f -> 0f
            else -> handleRadius * 0.6f
        }
        return if (d <= reach) h else null
    }

    /** What the pointer would grab at [p], for choosing the mouse cursor. */
    fun hoverTarget(p: Offset): HoverTarget {
        if (textEdit != null || (tool != Tool.Select && tool != Tool.Marquee) || placingLasso) return HoverTarget.None
        val sel = editor.selectionFrame() ?: return HoverTarget.None
        val q = toFramePx(p, sel.angle)
        if (onRotateHandle(q, sel)) return HoverTarget.Rotate
        handleAt(q, sel)?.let { return HoverTarget.Resize(it, sel.angle) }
        if (framePx(sel).inflate(touchSlop).contains(q)) return HoverTarget.Move
        return HoverTarget.None
    }

    private fun angleOf(v: Offset) = (atan2(v.y, v.x) * 180.0 / PI).toFloat()


    private fun tap(p: Offset, hitId: String?) {
        val double = isDoubleTap(p)
        val w = toWorld(p)
        if (textEdit != null) {
            val at = textOffsetAt?.invoke(w)
            if (at != null) textState.edit { selection = TextRange(at) } else finishTextEdit()
            version++
            return
        }
        clipButtonAt(p)?.let { toggleClip(it); return }
        when (tool) {
            Tool.Select -> when {
                tickAt(p) -> { lastTap = null; changed() }
                hitId == null -> editor.clearSelection()
                // double-clicking text with the select tool types into it
                double && editor.elements.firstOrNull { it.id == hitId } is TextBox -> editText(hitId)
                else -> editor.select(setOf(hitId))
            }
            Tool.Marquee -> editor.clearSelection()
            Tool.Text -> if (hitId != null) editText(hitId) else newText(p, w)
            else -> Unit
        }
        version++
    }

    // ---- audio clips: recording (as on the phone, from the computer's microphone) ----

    var recording by mutableStateOf(false)
        private set
    /** How long the clip being recorded is so far. */
    var recordedMs by mutableStateOf(0L)
        private set
    /** Shown in the top bar when recording couldn't start. */
    var micProblem by mutableStateOf(false)
        private set

    /** Where the clip being recorded is drawn live; it becomes the real clip there when it stops. */
    var recordingClip by mutableStateOf<AudioClip?>(null)
        private set
    /** The live waveform while recording (latest readings, oldest first). */
    var liveLevels by mutableStateOf<List<Float>>(emptyList())
        private set
    /** Whether older readings have scrolled off the live waveform. */
    var liveScrolled by mutableStateOf(false)
        private set

    private val mic = MicRecorder()
    private var writer: ClipWriter? = null
    private var meter: LevelMeter? = null

    fun toggleRecording() = if (recording) finishRecording() else startRecording()

    /** Whether [p] (screen) is on the live clip's record dot, which stops recording when clicked. */
    fun onRecordingDot(p: Offset): Boolean {
        val c = recordingClip ?: return false
        val w = toWorld(p)
        return c.buttonBox.inflate(4f / scale).contains(w.x, w.y)
    }

    fun startRecording() {
        if (recording) return
        pauseClip()
        val w = ClipWriter(library.imageDir(canvasId).apply { mkdirs() })
        val m = LevelMeter()
        val started = mic.start { buffer, n ->
            w.write(buffer, n)
            m.feed(buffer, n)
            val ms = m.durationMs
            val recent = m.recent()
            val scrolled = m.readings > recent.size
            scope.launch {
                if (!recording) return@launch
                recordedMs = ms
                liveLevels = recent
                liveScrolled = scrolled
            }
        }
        if (!started) {
            w.cancel()
            micProblem = true
            scope.launch { kotlinx.coroutines.delay(3000); micProblem = false }
            return
        }
        micProblem = false
        writer = w
        meter = m
        recordedMs = 0L
        liveLevels = emptyList()
        liveScrolled = false
        val cw = min(viewport.width * 0.5f, 600f) / scale; val ch = cw / AudioClip.ASPECT
        // a free spot near the middle of the view, then the view centres on it
        val center = toWorld(Offset(viewport.width / 2f, viewport.height / 2f))
        val (x, y) = findClipSpot(editor.elements, center.x, center.y, cw, ch)
        recordingClip = AudioClip("recording", x, y, cw, ch, "", 0L, emptyList())
        offset = Offset(viewport.width / 2f - (x + cw / 2f) * scale, viewport.height / 2f - (y + ch / 2f) * scale)
        version++
        recording = true
    }

    /** Stops recording and adds the clip in the middle of the view, selected. */
    fun finishRecording() {
        if (!recording) return
        mic.stop()
        recording = false
        val box = recordingClip
        recordingClip = null
        liveLevels = emptyList()
        val w = writer ?: return
        val m = meter ?: return
        writer = null
        meter = null
        val file = w.finish(AUDIO_SAMPLE_RATE)
        // too short to be meant (a double click): drop it
        if (file == null || m.durationMs < 500L || box == null) {
            file?.let { library.imageFile(canvasId, it).delete() }
            version++
            return
        }
        if (textEdit != null) finishTextEdit()
        // the real clip lands where the live one was drawn
        editor.addAudio(box.copy(id = CanvasEditor.newId(), file = file, durationMs = m.durationMs, levels = m.levels()))
        if (tool != Tool.Marquee) { tool = Tool.Select; rememberTools() }
        changed()
    }

    // ---- audio clips: play, pause and scrub (as on the phone) ----

    private val sound = ClipSound().apply {
        onEnd = {
            scope.launch {
                val id = playingClip
                if (id != null && clipPlaying) {
                    clipPlaying = false
                    clipPositions[id] = 0L
                }
            }
        }
    }

    var playingClip by mutableStateOf<String?>(null)
        private set
    var clipPlaying by mutableStateOf(false)
        private set
    /** Where each clip's playhead is (ms), by id. Clips not in here are at the start. */
    val clipPositions = mutableStateMapOf<String, Long>()
    private var scrubbing: String? = null
    private var follow: kotlinx.coroutines.Job? = null

    private fun clip(id: String) = editor.elements.firstOrNull { it.id == id } as? AudioClip

    fun toggleClip(id: String) {
        val c = clip(id) ?: return
        if (recording) return
        if (playingClip == id && clipPlaying) {
            pauseClip()
            return
        }
        if (!sound.load(library.imageFile(canvasId, c.file))) return
        playingClip = id
        var from = clipPositions[id] ?: 0L
        if (from >= c.durationMs - 250L) from = 0L
        sound.seekTo(from)
        clipPositions[id] = from
        sound.play()
        clipPlaying = true
        follow?.cancel()
        follow = scope.launch {
            while (clipPlaying && playingClip == id) {
                if (scrubbing != id) clipPositions[id] = sound.positionMs
                kotlinx.coroutines.delay(50)
            }
        }
    }

    fun pauseClip() {
        if (!clipPlaying) return
        sound.pause()
        clipPlaying = false
    }

    private fun stopIfClipGone() {
        val id = playingClip ?: return
        if (clip(id) != null) return
        sound.release()
        clipPlaying = false
        playingClip = null
    }

    private fun clipUnder(p: Offset): AudioClip? {
        if (textEdit != null || lassoPolygon.isNotEmpty() || tool == Tool.Brush || tool == Tool.Shape) return null
        val w = toWorld(p)
        return editor.hitTest(w.x, w.y, touchSlop / scale) as? AudioClip
    }

    private fun clipButtonAt(p: Offset): String? {
        val c = clipUnder(p) ?: return null
        val w = toWorld(p)
        return c.id.takeIf { c.buttonBox.inflate(touchSlop / scale).contains(w.x, w.y) }
    }

    private fun clipTimelineAt(p: Offset): AudioClip? {
        val c = clipUnder(p) ?: return null
        val w = toWorld(p)
        val t = c.timelineBox
        val slack = touchSlop / scale
        return c.takeIf { w.x in t.left - slack..t.right + slack && w.y in c.y..c.y + c.height }
    }

    private fun startScrub(p: Offset): Drag {
        val c = clipTimelineAt(p) ?: return Drag.None
        scrubbing = c.id
        scrubTo(c.id, p)
        return Drag.Scrub(c.id)
    }

    private fun scrubTo(id: String, p: Offset) {
        val c = clip(id) ?: return
        val ms = c.timeAt(toWorld(p).x)
        clipPositions[id] = ms
        if (playingClip == id) sound.seekTo(ms)
    }

    // ---- lists: ticking boxes and moving items (as on the phone) ----

    /** Set by the canvas: the list item at a canvas point, and whether it's on the marker. */
    var listItemAt: ((TextBox, Offset, Float) -> Pair<ListItem, Boolean>?)? = null

    /** Set by the canvas: which line of a text box is at the height of a canvas point. */
    var listLineAt: ((TextBox, Offset) -> Int)? = null

    private fun listItemUnder(p: Offset): Triple<TextBox, ListItem, Boolean>? {
        val w = toWorld(p)
        val box = editor.hitTest(w.x, w.y, touchSlop / scale) as? TextBox ?: return null
        val (item, onMarker) = listItemAt?.invoke(box, w, touchSlop / scale) ?: return null
        return Triple(box, item, onMarker)
    }

    /** With the select tool, a click on a checkbox ticks or unticks it (one undo step). */
    private fun tickAt(p: Offset): Boolean {
        if (tool != Tool.Select) return false
        val (box, item, onMarker) = listItemUnder(p) ?: return false
        if (!onMarker || item.marker == Marker.Bullet) return false
        val ticked = toggleCheck(box.text, item.line) ?: return false
        return editor.replaceText(box.id, ticked)
    }

    /** The button has been held still: with the select tool, on a list item, pick the item up. */
    fun onHold(p: Offset) {
        if (tool != Tool.Select || textEdit != null) return
        val d = drag
        if (d !is Drag.Pending && !(d is Drag.Move && !d.started)) return
        val (box, item, _) = listItemUnder(p) ?: return
        if (d is Drag.Move) {
            editor.endTransform()
            editor.discardEmptyCheckpoint()
        }
        editor.checkpoint()
        drag = Drag.Reorder(box.id, item.line)
        version++
    }

    /** The text as it was after the last keystroke, to spot Return in a list. */
    private var typedBefore = ""

    /** Call when the typed text or cursor changes: keeps lists tidy (see [continueList]). */
    fun onTyped() {
        val now = textState.text.toString()
        val before = typedBefore
        typedBefore = now
        val (text, cursor) = continueList(before, now, textState.selection.start) ?: return
        typedBefore = text
        textState.edit {
            replace(0, length, text)
            selection = TextRange(cursor)
        }
    }

    // ---- text, typed straight onto the canvas with the computer's keyboard ----

    var textEdit by mutableStateOf<TextEdit?>(null)
        private set

    /** What's typed into [textEdit]; a hidden text field feeds it from the keyboard. */
    val textState = TextFieldState()

    var textOffsetAt: ((Offset) -> Int?)? = null

    private fun newText(p: Offset, w: Offset) {
        editor.clearSelection()
        val maxWidthPx = max(viewport.width - p.x - touchSlop * 4, viewport.width * 0.4f)
        val start = when (textKind) {
            TextKind.Text -> ""
            TextKind.Bullets -> BULLET
            TextKind.Checklist -> UNCHECKED
        }
        startTextEdit(TextEdit(null, w.x, w.y - textSize * 0.7f, textSize, maxWidthPx / scale, fixedWidth = null), start)
    }

    private fun editText(id: String) {
        val box = editor.elements.firstOrNull { it.id == id } as? TextBox ?: return
        editor.clearSelection()
        val maxWidth = max(viewport.width * 0.6f / scale, box.wrapWidth ?: box.width)
        startTextEdit(
            TextEdit(id, box.x, box.y, box.fontSize, maxWidth, fixedWidth = if (box.autoWidth) null else box.width, rotation = box.rotation),
            box.text,
        )
    }

    private fun startTextEdit(edit: TextEdit, text: String) {
        textState.setTextAndPlaceCursorAtEnd(text)
        typedBefore = text
        textEdit = edit
        version++
    }

    fun finishTextEdit() {
        val edit = textEdit ?: return
        textEdit = null
        val text = tidyList(textState.text.toString())
        if (edit.id == null) editor.addText(edit.x, edit.y, text, edit.fontSize, edit.maxWidth)
        else editor.editText(edit.id, text, edit.maxWidth)
        changed()
    }

    fun bringIntoView(r: Rect) {
        if (viewport.width == 0 || viewport.height == 0) return
        val margin = touchSlop * 4f
        val tl = toScreen(r.left, r.top); val br = toScreen(r.right, r.bottom)
        var dx = 0f; var dy = 0f
        if (br.x > viewport.width - margin) dx = viewport.width - margin - br.x
        if (tl.x + dx < margin) dx = margin - tl.x
        if (br.y > viewport.height - margin) dy = viewport.height - margin - br.y
        if (tl.y + dy < margin) dy = margin - tl.y
        if (dx != 0f || dy != 0f) offset += Offset(dx, dy)
    }

    // ---- pictures ----

    /** Copies a picture in and places it in the middle of the view, selected. */
    fun insertImage(bytes: ByteArray) {
        scope.launch {
            val imported = withContext(Dispatchers.IO) { library.importImage(canvasId, bytes) } ?: return@launch
            val (file, pw, ph) = imported
            loadImage(file)
            if (textEdit != null) finishTextEdit()
            val wPx = min(viewport.width * 0.6f, pw.toFloat() * scale)
            val hPx = wPx * ph / pw
            val center = toWorld(Offset(viewport.width / 2f, viewport.height / 2f))
            val w = wPx / scale; val h = hPx / scale
            editor.addImage(center.x - w / 2f, center.y - h / 2f, w, h, file)
            tool = Tool.Select
            rememberTools()
            changed()
        }
    }

    fun insertImageFile(file: File) {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return
        insertImage(bytes)
    }

    private fun loadImage(file: String) {
        if (file in images) return
        val f = library.imageFile(canvasId, file)
        val bitmap = runCatching { org.jetbrains.skia.Image.makeFromEncoded(f.readBytes()).toComposeImageBitmap() }.getOrNull() ?: return
        images[file] = bitmap
    }

    /**
     * Set by the canvas once it can measure text (every redraw). The first time, the text boxes
     * are fitted to this computer's font: they may have been sized on the phone, in Akkurat.
     */
    fun setTextMeasure(m: TextMeasure) {
        editor.measure = m
        if (!canMeasure) {
            canMeasure = true
            if (editor.refitText()) version++
        }
    }

    private var canMeasure = false

    companion object {
        /** What Copy or Cut last took: shared by every canvas while the app is open. */
        private var clipboard: Clipboard? = null

        const val DOUBLE_CLICK_MILLIS = 400L
    }
}

/** What's under the pointer, for the mouse cursor's shape. */
sealed interface HoverTarget {
    data object None : HoverTarget
    data object Move : HoverTarget
    data object Rotate : HoverTarget
    data class Resize(val handle: Handle, val angle: Float) : HoverTarget
}

/** What Copy or Cut took ([items], as they were) and the canvas they came from. */
class Clipboard(val items: List<Element>, val canvasId: String)
