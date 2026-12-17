package com.andre.ideas

import com.andre.ideas.model.Tool
import com.andre.ideas.model.MarqueeKind
import com.andre.ideas.model.TextKind
import com.andre.ideas.model.ToolSettings
import com.andre.ideas.model.TextEdit
import com.andre.ideas.model.Limits
import com.andre.ideas.model.snapAngle
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.viewModelScope
import com.andre.ideas.model.AUDIO_SAMPLE_RATE
import com.andre.ideas.model.Area
import com.andre.ideas.model.AudioClip
import com.andre.ideas.model.ClipWriter
import com.andre.ideas.model.LevelMeter
import com.andre.ideas.model.findClipSpot
import com.andre.ideas.model.Box
import com.andre.ideas.model.CanvasEditor
import com.andre.ideas.model.Handle
import com.andre.ideas.model.ImageBox
import com.andre.ideas.model.Element
import com.andre.ideas.model.mediaFiles
import com.andre.ideas.model.CanvasDoc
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
import com.thelightphone.lp3Keyboard.ui.LayoutOptions
import com.thelightphone.lp3Keyboard.ui.viewmodel.EnQwertyLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.Lp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.TextFieldKeyboardCallback
import com.thelightphone.sdk.LightMedia
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.defaultKeyboardOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.andre.ideas.model.normalizeDegrees
import com.andre.ideas.model.rotateVector
import com.andre.ideas.model.smoothLine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.round
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min



/** What Copy or Cut took ([items], as they were) and the canvas they came from. */
class Clipboard(val items: List<Element>, val canvasId: String)

/** The small option bars that open over a toolbar button. */
enum class Popup { Text, Brush, Shape, Marquee }



/** What the finger is doing right now. */
private sealed interface Drag {
    data object None : Drag
    data object Draw : Drag
    data object Erase : Drag
    data class Pending(val down: Offset, val hitId: String?) : Drag
    data class Move(val down: Offset, val started: Boolean = false) : Drag
    /** Dragging a handle of a frame turned [angle] degrees. */
    data class Resize(val down: Offset, val handle: Handle, val angle: Float, val started: Boolean = false) : Drag
    /**
     * Turning the selection about [center] (screen), from the finger's angle at the start.
     * [frameAngle] is how the selection's frame was turned when the drag began.
     */
    data class Rotate(
        val down: Offset,
        val center: Offset,
        val startAngle: Float,
        val frameAngle: Float,
        val started: Boolean = false,
    ) : Drag
    data class Marquee(val down: Offset) : Drag
    /** A polygon lasso point just placed; it follows the finger until it lifts. */
    data object PlacePoint : Drag
    data class DrawShape(val down: Offset) : Drag
    data class Pan(val down: Offset, val startOffset: Offset) : Drag
    /** Dragging list item [line] of text box [id] up or down (after pressing and holding it). */
    data class Reorder(val id: String, val line: Int) : Drag
    /** Dragging along audio clip [id]'s timeline. */
    data class Scrub(val id: String) : Drag
}

class CanvasViewModel(
    private val canvasId: String,
    private val store: CanvasStore,
    /** The microphone and speaker for audio clips; null where there are none (most tests). */
    private val audio: ClipAudio? = null,
    /** The folder a new canvas goes in (a canvas already saved stays in its own). */
    private val newFolder: String? = null,
    /** Reads a photo's bytes (Light's media library on the phone; a stand-in in tests). */
    private val readPhoto: suspend (LightMedia.Item.Image) -> ByteArray?,
) : LightViewModel<Unit>() {

    val editor = CanvasEditor(measure = { _, _, _ -> 0f to 0f })

    /** Bumped after every change to [editor], so the canvas redraws. */
    var version by mutableIntStateOf(0)
        private set

    var loaded by mutableStateOf(false)
        private set
    /** The canvas's file is there but couldn't be read (damaged, or from a newer version). */
    var unreadable by mutableStateOf(false)
        private set
    /** This canvas's own tool settings, as last left (a new canvas starts on the defaults). */
    private val savedTools = store.loadTools(canvasId)

    var tool by mutableStateOf(savedTools.tool)
        private set
    var popup by mutableStateOf<Popup?>(null)
        private set

    // tool settings, each canvas its own (saved by [rememberTools]). Sizes are canvas units, so they
    // look bigger when zoomed in and smaller when zoomed out, like everything else on the canvas.
    /** Whether the brush button erases instead of drawing. */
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

    // live feedback while a finger is down
    val liveStroke = mutableStateListOf<Float>()
    var liveShape by mutableStateOf<Shape?>(null)
        private set
    var marquee by mutableStateOf<Area?>(null)
        private set
    /**
     * The polygon lasso, or the freeform polygon shape, being placed, one tap per corner (canvas
     * units, x/y pairs). Empty when there's none. Tapping its first corner (or the last one again)
     * closes it: the lasso selects what's inside, the shape is added.
     */
    val lassoPolygon = mutableStateListOf<Float>()
    /** The arrow's points as the finger drew them; [liveShape] holds them smoothed. */
    private val arrowPoints = ArrayList<Float>()
    var eraserAt by mutableStateOf<Offset?>(null)
        private set

    val images = mutableStateMapOf<String, ImageBitmap>()

    /** Set by the screen, in pixels, from the phone's density. */
    var touchSlop = 16f
    /** How near (screen px) a moved selection's side must come to another's to line up; 0 = off. */
    var snapPx = 20f
    var handleRadius = 48f
    /** How far the dashed selection frame (and its handles) sits outside the selection. */
    var selectionPad = 10f
    /** How far up and right of the frame's top-right corner the rotate handle sits. */
    var rotateOffset = 60f
    /** Hand-drawn lines are smoothed over about this many screen pixels (see [smoothLine]). */
    var smoothPx = 6f

    /** [points] (canvas units) smoothed the way a finished stroke or arrow will be. */
    fun smoothed(points: List<Float>) = smoothLine(points, smoothPx / scale)

    private var drag: Drag = Drag.None

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        if (loaded) return
        viewModelScope.launch {
            val doc = try {
                store.load(canvasId) ?: CanvasDoc(canvasId)
            } catch (_: UnreadableCanvas) {
                // never open it as empty: saving (or pruning its pictures) would lose it
                unreadable = true
                return@launch
            }
            editor.replaceAll(doc.elements)
            refitText()
            offset = Offset(doc.viewX, doc.viewY)
            name = doc.name
            scale = doc.viewScale
            loaded = true
            lastWritten = doc
            changed(save = false)
            store.pruneImages(doc)
            doc.elements.filterIsInstance<ImageBox>().forEach { loadImage(it.file) }
            // from now on, take in what the desktop app syncs while this canvas is open
            CanvasStore.changedElsewhere.drop(1).collect { reloadIfChangedElsewhere() }
        }
    }

    /** What this screen last saved, to tell its own saves from the desktop app's. */
    private var lastWritten: CanvasDoc? = null


    /**
     * Takes in what the desktop app synced, if it changed this canvas. Undo starts over, since
     * the old steps were for a different canvas. Text being typed is kept and put back on top.
     */
    private suspend fun reloadIfChangedElsewhere() {
        if (!loaded) return
        store.awaitSaves()
        val disk = runCatching { store.load(canvasId) }.getOrNull() ?: return
        val mine = lastWritten
        if (mine != null && disk.elements == mine.elements && disk.name == mine.name) return
        if (disk.elements == editor.elements && disk.name == name) return
        val typing = textEdit
        val typed = tidyList(textState.text.toString())
        textEdit = null
        sizeBarOpen = false
        if (drag != Drag.None) onCancel()
        cancelLasso()
        selectionMenu = false
        popup = null
        editor.replaceAll(disk.elements)
        refitText()
        name = disk.name
        lastWritten = disk
        disk.elements.filterIsInstance<ImageBox>().forEach { loadImage(it.file) }
        if (typing != null) {
            if (typing.id == null) editor.addText(typing.x, typing.y, typed, typing.fontSize, typing.maxWidth)
            else editor.editText(typing.id, typed, typing.maxWidth, typing.fontSize)
            changed()
        } else {
            version++
        }
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        // leaving for the photo picker, or the canvas closing: keep what was recorded, stop playing
        stopRecording()
        pauseClip()
        super.onScreenHide(screen)
    }

    override fun onAppPause() {
        stopRecording()
        pauseClip()
        super.onAppPause()
    }

    override fun onCleared() {
        recordJob?.cancel()
        recorder?.cancel()
        player?.release()
        player = null
        if (textEdit != null) finishTextEdit()
        if (loaded) store.saveLater(doc(), viewOnly = true)
        super.onCleared()
    }

    /** Back closes the keyboard or an open option bar before it leaves the canvas. */
    override fun onBackPressed(): Boolean {
        if (selectionMenu) {
            selectionMenu = false
            return true
        }
        if (sizeBarOpen) {
            sizeBarOpen = false
            return true
        }
        if (textEdit != null) {
            finishTextEdit()
            return true
        }
        if (popup != null) {
            popup = null
            return true
        }
        if (lassoPolygon.isNotEmpty()) {
            cancelLasso()
            return true
        }
        return false
    }

    private fun doc() = CanvasDoc(canvasId, editor.elements, offset.x, offset.y, scale, name, newFolder)

    /** The name the user gave the canvas, if any. */
    var name by mutableStateOf<String?>(null)
        private set

    /** What the top bar shows: the user's name, or one taken from the contents. */
    val title: String get() = doc().title

    /** Renames the canvas. A blank name goes back to naming it after its contents. */
    fun rename(newName: String) {
        name = newName.trim().ifBlank { null }
        changed()
    }

    private fun changed(save: Boolean = true) {
        stopIfClipGone()
        version++
        // nothing is saved before the canvas has loaded, or it would be saved over
        if (save && loaded) doc().also { lastWritten = it; store.saveLater(it) }
    }

    fun toWorld(p: Offset) = Offset((p.x - offset.x) / scale, (p.y - offset.y) / scale)
    fun toScreen(x: Float, y: Float) = Offset(x * scale + offset.x, y * scale + offset.y)

    // ---- toolbar ----

    /**
     * Tapping a tool picks it (and closes any option bar). Tapping the tool that's already
     * active opens or closes its option bar.
     */
    fun pickTool(t: Tool) {
        selectionMenu = false
        if (t == tool) {
            val options = optionsFor(t)
            popup = if (popup == options) null else options
            return
        }
        popup = null
        cancelLasso()
        if (t == Tool.Brush || t == Tool.Text || t == Tool.Shape) editor.clearSelection()
        tool = t
        rememberTools()
        version++
    }

    /** Holding a tool down picks it and opens its option bar (whether it was active or not). */
    fun holdTool(t: Tool) {
        if (t != tool) pickTool(t)
        popup = optionsFor(t)
    }

    private fun optionsFor(t: Tool) = when (t) {
        Tool.Select -> null
        Tool.Text -> Popup.Text
        Tool.Brush -> Popup.Brush
        Tool.Shape -> Popup.Shape
        Tool.Marquee -> Popup.Marquee
    }

    /** Saves this canvas's tool settings as they are now. */
    private fun rememberTools() {
        store.saveToolsLater(
            canvasId,
            ToolSettings(
                tool, erasing, brushSize, textSize, textKind, shapeKind, shapeFilled, shapeWidth,
                polygonSides, marqueeKind,
            ),
        )
    }

    fun closePopup() {
        popup = null
    }

    fun chooseTextKind(kind: TextKind) {
        textKind = kind
        rememberTools()
    }

    fun useEraser(on: Boolean) {
        erasing = on
        rememberTools()
    }

    fun setBrush(size: Float) {
        brushSize = size
        rememberTools()
    }

    fun setText(size: Float) {
        textSize = size
        rememberTools()
    }

    fun setShape(kind: ShapeKind) {
        if (kind != shapeKind) cancelLasso()
        shapeKind = kind
        rememberTools()
    }

    fun setFilled(filled: Boolean) {
        shapeFilled = filled
        rememberTools()
    }

    fun setLineWidth(width: Float) {
        shapeWidth = width
        rememberTools()
    }

    fun setSides(sides: Int) {
        polygonSides = sides.coerceIn(Shape.MIN_SIDES, Shape.MAX_SIDES)
        rememberTools()
    }

    /** Picking a marquee shape is all that bar is for, so it closes. */
    fun setMarquee(kind: MarqueeKind) {
        if (kind != marqueeKind) cancelLasso()
        marqueeKind = kind
        rememberTools()
        popup = null
    }

    fun undo() {
        if (editor.undo()) changed()
    }

    fun redo() {
        if (editor.redo()) changed()
    }

    fun deselect() {
        selectionMenu = false
        editor.clearSelection()
        version++
    }

    fun deleteSelection() {
        selectionMenu = false
        editor.deleteSelection()
        changed()
    }

    val eraserRadius get() = max(3f, brushSize * 1.5f)

    /**
     * Moves and zooms the view to frame the selection (up to 2x, with room for its handles), or
     * with nothing selected to show everything on the canvas, at most at normal size. An empty
     * canvas goes back to where it started.
     */
    fun showAll() {
        popup = null
        val sel = editor.selectionBounds()
        val b = sel ?: editor.contentBounds()
        if (b == null || viewport.width == 0) {
            scale = 1f
            offset = Offset.Zero
        } else {
            val margin = touchSlop * if (sel != null) 4f else 2f
            val fit = min(
                (viewport.width - margin * 2) / max(b.width, 1f),
                (viewport.height - margin * 2) / max(b.height, 1f),
            )
            scale = fit.coerceIn(Limits.MIN_SCALE, if (sel != null) Limits.SELECTION_FIT_MAX else 1f)
            offset = Offset(viewport.width / 2f - b.centerX * scale, viewport.height / 2f - b.centerY * scale)
        }
        version++
        saveView()
    }

    // ---- the selection menu (double-tap): copy, cut, paste | group, ungroup ----

    /**
     * Whether the selection menu is open. A double tap on a selection opens it there; a double
     * tap on empty canvas (select or marquee tool) opens it with nothing selected, for Paste.
     */
    var selectionMenu by mutableStateOf(false)
        private set

    /** Where the double tap that opened the menu was (screen px). Paste centres things there. */
    var menuAt: Offset? = null
        private set

    fun closeSelectionMenu() {
        selectionMenu = false
    }

    private fun openMenu(at: Offset) {
        popup = null
        menuAt = at
        selectionMenu = true
    }

    val canCopy get() = editor.selection.isNotEmpty()
    val canPaste get() = clipboard != null
    val canGroup get() = editor.canGroup
    val canUngroup get() = editor.canUngroup

    /** Keeps a copy of what's selected (only the selected part of a partly selected stroke). */
    fun copy() {
        val items = editor.selectedElements
        if (items.isEmpty()) return
        clipboard = Clipboard(items, canvasId)
        store.clipMedia(canvasId, mediaFiles(items))
        version++
    }

    /** Copies what's selected, then deletes it (one undo step: the delete). */
    fun cut() {
        if (editor.selection.isEmpty()) return
        copy()
        deleteSelection()
    }

    /**
     * Adds a copy of what was last copied or cut (from any canvas), centred where the menu was
     * opened, and selects it. Pasting right on top of the things it was copied from steps it a
     * little below-right instead, like a duplicate.
     */
    fun paste() {
        val clip = clipboard ?: return
        val at = menuAt ?: Offset(viewport.width / 2f, viewport.height / 2f)
        val media = mediaFiles(clip.items)
        if (media.isEmpty()) {
            pasteAt(clip, at)
            return
        }
        viewModelScope.launch {
            store.pasteMedia(canvasId, media)
            clip.items.forEach { if (it is ImageBox) loadImage(it.file) }
            pasteAt(clip, at)
        }
    }

    private fun pasteAt(clip: Clipboard, at: Offset) {
        val b = clip.items.map { it.bounds }.reduce { a, c -> a.union(c) }
        val w = toWorld(at)
        var dx = w.x - b.centerX
        var dy = w.y - b.centerY
        val nudge = touchSlop * 3f / scale
        if (clip.canvasId == canvasId && abs(dx) < nudge && abs(dy) < nudge) {
            dx = nudge; dy = nudge
        }
        editor.paste(clip.items, dx, dy)
        if (tool != Tool.Select && tool != Tool.Marquee) {
            tool = Tool.Select
            rememberTools()
        }
        changed()
    }

    /** Joins everything selected into one group: it's then selected, moved and copied as one. */
    fun group() {
        if (editor.groupSelection()) changed()
    }

    /** Breaks the selected groups back into their separate pieces (they stay selected). */
    fun ungroup() {
        if (editor.ungroupSelection()) changed()
    }

    /** Where the last tap was, and when (from [clock]), to spot a double tap. */
    private var lastTap: Pair<Offset, Long>? = null

    /** Milliseconds, for double taps. Tests swap in their own. */
    var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /** Is a tap at [p] the second of a double tap? Remembers it for next time either way. */
    private fun isDoubleTap(p: Offset): Boolean {
        val now = clock()
        val last = lastTap
        val double = last != null && now - last.second <= Limits.DOUBLE_TAP_MILLIS &&
            (p - last.first).getDistance() <= touchSlop * 3f
        lastTap = if (double) null else p to now
        return double
    }

    // ---- touches (screen pixels) ----

    fun onDown(p: Offset) {
        popup = null
        selectionMenu = false
        sizeBarOpen = false
        val w = toWorld(p)
        // a tap on the live clip's record dot stops recording
        val rec = recordingClip
        if (rec != null && rec.buttonBox.inflate(touchSlop / scale).contains(w.x, w.y)) {
            stopRecording()
            drag = Drag.None
            return
        }
        if (textEdit != null) {
            // a tap places the cursor or finishes typing; a drag pans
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
                // each tap places a corner of the polygon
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
                    handle != null && sel != null -> {
                        editor.beginTransform(); Drag.Resize(p, handle, sel.angle)
                    }
                    clipTimelineAt(p) != null -> startScrub(p)
                    sel != null && q != null && framePx(sel).inflate(touchSlop).contains(q) -> {
                        editor.beginTransform(); Drag.Move(p)
                    }
                    tool == Tool.Marquee && marqueeKind == MarqueeKind.Lasso -> {
                        // the first corner of a new polygon lasso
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
                val minGap = 1.5f / scale
                if (n < 2 || abs(liveStroke[n - 2] - w.x) + abs(liveStroke[n - 1] - w.y) >= minGap) {
                    liveStroke += w.x; liveStroke += w.y
                }
            }
            Drag.Erase -> {
                val from = eraserAt ?: p
                // step along the swipe so a fast finger doesn't skip over strokes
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
                // along the frame's own axes, so a turned item stretches along its own sides
                val (dx, dy) = rotateVector(p.x - d.down.x, p.y - d.down.y, -d.angle)
                editor.resizeTo(d.handle, dx / scale, dy / scale)
                version++
            }
            is Drag.Rotate -> {
                if (!d.started) {
                    if ((p - d.down).getDistance() < touchSlop / 2f) return
                    drag = d.copy(started = true)
                }
                // snap where the selection ends up (upright, on its side...), not how far it turned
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
                    // with the select tool, only what's already selected moves: dragging anything
                    // else (or empty canvas) pans the view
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
                eraserAt = null
                if (editor.discardEmptyCheckpoint()) version++ else changed()
            }
            is Drag.DrawShape -> {
                val shape = liveShape
                liveShape = null
                // a tap, or a shape too small to see, adds nothing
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
                        // a tap inside the selection keeps it (or ticks a checkbox); a second one
                        // quickly after opens the selection menu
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

    /** A second finger landed: undo whatever the first finger started. */
    fun onCancel() {
        when (drag) {
            Drag.Draw -> liveStroke.clear()
            Drag.Erase -> {
                eraserAt = null
                if (!editor.discardEmptyCheckpoint()) editor.undo()
            }
            is Drag.DrawShape -> liveShape = null
            is Drag.Move, is Drag.Resize, is Drag.Rotate -> {
                editor.endTransform()
                if (!editor.discardEmptyCheckpoint()) editor.undo()
            }
            is Drag.Marquee -> marquee = null
            is Drag.Reorder -> if (!editor.discardEmptyCheckpoint()) editor.undo()
            is Drag.Scrub -> scrubbing = null
            // a pinch began: the corner that finger placed wasn't meant
            Drag.PlacePoint -> dropLastLassoPoint()
            else -> Unit
        }
        drag = Drag.None
        version++
    }

    private val placingLasso get() = tool == Tool.Marquee && marqueeKind == MarqueeKind.Lasso && lassoPolygon.isNotEmpty()

    /** Corners of a freeform polygon shape are being placed (they're in [lassoPolygon]). */
    val placingFreeform get() = tool == Tool.Shape && shapeKind == ShapeKind.Freeform && lassoPolygon.isNotEmpty()

    /**
     * A lasso (or freeform polygon) corner was placed at [p] (screen). On the first corner, or on
     * the one just before it (a double tap), it closes the shape and selects what's inside (or adds
     * the polygon); a corner landing on the one before it with too few corners for a shape is just
     * dropped.
     */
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

    /** Selects what the polygon lasso encloses, or adds the freeform polygon. */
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

    /** Drops a half-placed polygon lasso. */
    fun cancelLasso() {
        lassoPolygon.clear()
    }

    /** Two-finger pan and pinch zoom. */
    fun onTransform(centroid: Offset, pan: Offset, zoom: Float) {
        val newScale = (scale * zoom).coerceIn(Limits.MIN_SCALE, Limits.MAX_SCALE)
        val f = newScale / scale
        val moved = offset + pan
        offset = centroid - (centroid - moved) * f
        scale = newScale
    }

    fun onTransformEnd() = saveView()

    private fun saveView() {
        if (editor.elements.isNotEmpty()) store.saveLater(doc(), viewOnly = true)
    }

    private fun eraseAt(w: Offset) {
        if (editor.erase(w.x, w.y, eraserRadius)) version++
    }

    /*
     * The selection frame turns with the selection, so its handles are worked out in "frame
     * pixels": screen pixels measured along the frame's turned axes, about the canvas origin.
     * Screen = (frame pixels turned by the frame's angle) + offset.
     */

    /** A screen point in frame pixels, for a frame turned [angle] degrees. */
    fun toFramePx(p: Offset, angle: Float): Offset {
        val (x, y) = rotateVector(p.x - offset.x, p.y - offset.y, -angle)
        return Offset(x, y)
    }

    /** A point in frame pixels back on screen. */
    fun fromFramePx(q: Offset, angle: Float): Offset {
        val (x, y) = rotateVector(q.x, q.y, angle)
        return Offset(x + offset.x, y + offset.y)
    }

    /** The selection itself, in frame pixels. */
    private fun framePx(sel: OrientedBox) =
        sel.local.let { Rect(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }

    /** The dashed frame around the selection (a little outside it), in frame pixels. */
    fun selectionFrame(sel: OrientedBox): Rect = framePx(sel).inflate(selectionPad)

    /** The selection's dashed frame on screen (the box around it, when it's turned), or null. */
    fun selectionScreenBounds(): Rect? {
        val sel = editor.selectionFrame() ?: return null
        val f = selectionFrame(sel)
        val pts = listOf(f.topLeft, f.topRight, f.bottomRight, f.bottomLeft).map { fromFramePx(it, sel.angle) }
        return Rect(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
    }

    /** Where a resize handle sits on the frame, in frame pixels. */
    fun handlePosition(frame: Rect, h: Handle) = Offset(
        when (h.dx) { -1 -> frame.left; 0 -> frame.center.x; else -> frame.right },
        when (h.dy) { -1 -> frame.top; 0 -> frame.center.y; else -> frame.bottom },
    )

    /** Where the rotate handle sits, in frame pixels: off the frame's top-right corner. */
    fun rotateHandlePosition(frame: Rect) = Offset(frame.right + rotateOffset, frame.top - rotateOffset)

    /** Is [q] (frame pixels) on the rotate handle? */
    private fun onRotateHandle(q: Offset, sel: OrientedBox): Boolean {
        val frame = selectionFrame(sel)
        val d = (rotateHandlePosition(frame) - q).getDistance()
        // nearer the rotate handle than the corner it hangs off
        return d <= handleRadius && d < (handlePosition(frame, Handle.TopRight) - q).getDistance()
    }

    /**
     * The resize handle under the finger. From outside the frame a handle grabs generously; from
     * inside, only right on it, so dragging anywhere else in the selection moves it. A small
     * selection always moves when dragged from inside: grab its handles from just outside.
     * [p] is in frame pixels.
     */
    private fun handleAt(p: Offset, sel: OrientedBox): Handle? {
        val frame = selectionFrame(sel)
        val (h, d) = Handle.entries
            .map { h -> h to (handlePosition(frame, h) - p).getDistance() }
            .minBy { it.second }
        val reach = when {
            !frame.contains(p) -> handleRadius
            min(frame.width, frame.height) < handleRadius * 3f -> 0f
            else -> handleRadius * 0.45f
        }
        return if (d <= reach) h else null
    }

    /** Clockwise angle of [v] in degrees. */
    private fun angleOf(v: Offset) = (atan2(v.y, v.x) * 180.0 / PI).toFloat()


    private fun tap(p: Offset, hitId: String?) {
        // a quick second tap on what this selects opens the menu; on empty canvas, it opens it too
        val double = isDoubleTap(p)
        val w = toWorld(p)
        if (textEdit != null) {
            val at = textOffsetAt?.invoke(w)
            if (at != null) {
                textState.edit { selection = TextRange(at) }
            } else {
                finishTextEdit()
            }
            return
        }
        clipButtonAt(p)?.let { toggleClip(it); return }
        when (tool) {
            Tool.Select -> when {
                tickAt(p) -> { changed(); return }
                hitId != null -> editor.select(setOf(hitId))
                else -> {
                    editor.clearSelection()
                    if (double) openMenu(p)
                }
            }
            Tool.Marquee -> {
                editor.clearSelection()
                if (double) openMenu(p)
            }
            Tool.Text -> if (hitId != null) editText(hitId) else newText(w)
            else -> Unit
        }
        version++
    }

    // ---- lists: ticking boxes and moving items ----

    /**
     * Set by the canvas: the list item of a text box at a canvas point, and whether the point is on
     * its marker (give or take the slack, in canvas units). Null on a plain line.
     */
    var listItemAt: ((TextBox, Offset, Float) -> Pair<ListItem, Boolean>?)? = null

    /** Set by the canvas: which line of a text box is at the height of a canvas point. */
    var listLineAt: ((TextBox, Offset) -> Int)? = null

    /** The list item under [p] (screen), with its text box, if there is one. */
    private fun listItemUnder(p: Offset): Triple<TextBox, ListItem, Boolean>? {
        val w = toWorld(p)
        val box = editor.hitTest(w.x, w.y, touchSlop / scale) as? TextBox ?: return null
        val (item, onMarker) = listItemAt?.invoke(box, w, touchSlop / scale) ?: return null
        return Triple(box, item, onMarker)
    }

    /** With the select tool, a tap on a checkbox ticks or unticks it (one undo step). */
    private fun tickAt(p: Offset): Boolean {
        if (tool != Tool.Select) return false
        val (box, item, onMarker) = listItemUnder(p) ?: return false
        if (!onMarker || item.marker == Marker.Bullet) return false
        val ticked = toggleCheck(box.text, item.line) ?: return false
        return editor.replaceText(box.id, ticked)
    }

    /**
     * The finger has been held still on the canvas. With the select tool, on a list item, this
     * picks the item up: dragging then moves it up or down the list (one undo step).
     */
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
        haptic()
        version++
    }

    // ---- text, typed straight onto the canvas ----

    /** The text box being typed into, or null when the keyboard is closed. */
    var textEdit by mutableStateOf<TextEdit?>(null)
        private set

    /** What's typed into [textEdit]. */
    val textState = TextFieldState()

    /** Set by the canvas: the character offset at a canvas point inside the text being typed, or null if outside it. */
    var textOffsetAt: ((Offset) -> Int?)? = null

    /** Set by the screen: a light tap of the motor (key presses, slider steps...), if the user has haptics on. */
    var haptic: () -> Unit = {}

    /** The phone's keyboard settings; the screen keeps them up to date. */
    val keyboardOptions = MutableStateFlow(defaultKeyboardOptions())

    private val keyboardCallback = TextFieldKeyboardCallback(
        state = textState,
        singleLine = false,
        onReturn = {},
        onHaptic = { haptic() },
        onCapsModeChange = { caps -> keyboard.setCapsMode(caps) },
    )

    /** The on-screen keyboard, kept for as long as the canvas is open. */
    val keyboard: Lp3KeyboardViewModel<*> by lazy {
        EnQwertyLp3KeyboardViewModel<Unit>(
            keyboardCallback,
            keyboardOptionsFlow = keyboardOptions,
            optionsForLayout = { LayoutOptions(!it.isRootLayout) },
        )
    }

    /** Call when the cursor moves or the text changes, so the keyboard capitalises sentences. */
    fun updateCaps() = capsCheck()

    /** Asks the keyboard to update its caps. Tests swap in a no-op (it needs Android). */
    var capsCheck: () -> Unit = { keyboardCallback.updateCapsMode() }

    /** The text as it was after the last keystroke, to spot Return in a list. */
    private var typedBefore = ""

    /**
     * Call when the typed text changes: Return on a bulleted line bullets the next one (or, on an
     * empty item, ends the list).
     */
    fun onTyped() {
        val now = textState.text.toString()
        val before = typedBefore
        typedBefore = now
        if (now == before) return
        val (text, cursor) = continueList(before, now, textState.selection.start) ?: return
        typedBefore = text
        textState.edit {
            replace(0, length, text)
            selection = TextRange(cursor)
        }
    }

    private fun newText(w: Offset) {
        editor.clearSelection()
        val top = w.y - textSize * 0.7f
        focusOnText(w.x, top, textSize)
        val p = toScreen(w.x, top)
        val maxWidthPx = max(viewport.width - p.x - touchSlop, viewport.width * 0.5f)
        startTextEdit(
            TextEdit(null, w.x, top, textSize, maxWidthPx / scale, fixedWidth = null),
            when (textKind) {
                TextKind.Text -> ""
                TextKind.Bullets -> BULLET
                TextKind.Checklist -> UNCHECKED
            },
        )
    }

    private fun editText(id: String) {
        val box = editor.elements.firstOrNull { it.id == id } as? TextBox ?: return
        editor.clearSelection()
        focusOnText(box.x, box.y, box.fontSize, box.width)
        val maxWidth = max(viewport.width * 0.8f / scale, box.wrapWidth ?: box.width)
        startTextEdit(
            TextEdit(
                id, box.x, box.y, box.fontSize, maxWidth,
                fixedWidth = if (box.autoWidth) null else box.width,
                rotation = box.rotation,
            ),
            box.text,
        )
    }

    private fun startTextEdit(edit: TextEdit, text: String) {
        textState.setTextAndPlaceCursorAtEnd(text)
        typedBefore = text
        textEdit = edit
        updateCaps()
        version++
    }

    /** Saves what was typed and closes the keyboard. Blank text removes the box. */
    fun finishTextEdit() {
        val edit = textEdit ?: return
        textEdit = null
        sizeBarOpen = false
        val text = tidyList(textState.text.toString())
        if (edit.id == null) {
            editor.addText(edit.x, edit.y, text, edit.fontSize, edit.maxWidth)
        } else {
            editor.editText(edit.id, text, edit.maxWidth, edit.fontSize)
        }
        changed()
    }

    /** Whether the size bar (opened from the top bar while typing) is showing. */
    var sizeBarOpen by mutableStateOf(false)
        private set

    fun toggleSizeBar() {
        sizeBarOpen = !sizeBarOpen && textEdit != null
    }

    /**
     * Sets the size of all the text being typed. For a new box it also becomes the text tool's
     * size, so the next new box matches.
     */
    fun setEditSize(size: Float) {
        val edit = textEdit ?: return
        if (edit.fontSize == size) return
        textEdit = edit.copy(fontSize = size)
        if (edit.id == null) setText(size)
        version++
    }

    /**
     * Set by the canvas: how big text should look on screen (pixels) to be easy to read while
     * typing it.
     */
    var readableTextPx = 44f

    /**
     * Before typing into text of [fontSize] whose top-left is at ([x], [y]) and that is [width]
     * wide (canvas units; 0 for a new box): if it would look too small to read, zooms in until it
     * doesn't and moves the view so the text starts at the top, [FOCUS_FROM_LEFT] of the way in
     * from the left. A box too wide for that starts at the left edge instead, and one too wide even
     * for that is zoomed to fit the screen's width. Text that's already easy to read leaves the
     * view be.
     */
    private fun focusOnText(x: Float, y: Float, fontSize: Float, width: Float = 0f) {
        if (viewport.width == 0 || viewport.height == 0) return
        val wanted = (readableTextPx / fontSize).coerceAtMost(Limits.MAX_SCALE)
        if (scale >= wanted * 0.97f) return
        val margin = touchSlop * 2f
        val room = viewport.width - margin * 2
        val inset = viewport.width * FOCUS_FROM_LEFT
        val (newScale, left) = when {
            inset + width * wanted <= viewport.width - margin -> wanted to inset
            width * wanted <= room -> wanted to margin
            else -> room / width to margin
        }
        if (newScale <= scale) return
        scale = newScale
        offset = Offset(left - x * scale, margin - y * scale)
        saveView()
    }

    /** Pans the view the least it takes to bring [r] (canvas units) into view, e.g. to follow the cursor. */
    fun bringIntoView(r: Rect) {
        if (viewport.width == 0 || viewport.height == 0) return
        val margin = touchSlop * 2f
        val tl = toScreen(r.left, r.top); val br = toScreen(r.right, r.bottom)
        var dx = 0f; var dy = 0f
        if (br.x > viewport.width - margin) dx = viewport.width - margin - br.x
        if (tl.x + dx < margin) dx = margin - tl.x
        if (br.y > viewport.height - margin) dy = viewport.height - margin - br.y
        if (tl.y + dy < margin) dy = margin - tl.y
        if (dx != 0f || dy != 0f) offset += Offset(dx, dy)
    }

    // ---- audio clips: recording ----

    /** Whether the microphone is recording a new clip. */
    var recording by mutableStateOf(false)
        private set

    /** How long the clip being recorded is so far. */
    var recordedMs by mutableLongStateOf(0L)
        private set

    /**
     * Where the clip being recorded sits on the canvas (drawn live, with [liveLevels]); it becomes
     * the real clip, in the same spot, when recording stops. Null when not recording.
     */
    var recordingClip by mutableStateOf<AudioClip?>(null)
        private set

    /** The live waveform while recording (the latest readings, oldest first). */
    var liveLevels by mutableStateOf<List<Float>>(emptyList())
        private set

    /** Whether older readings have scrolled off the live waveform. */
    var liveScrolled by mutableStateOf(false)
        private set

    private var recordJob: Job? = null
    private var recorder: ClipWriter? = null
    private var meter: LevelMeter? = null

    /** Whether this canvas can record (it has a microphone to use). */
    val canRecord get() = audio != null

    /** Starts recording a clip (the screen has checked the microphone permission). */
    fun startRecording() {
        val mic = audio ?: return
        if (recording) return
        pauseClip()
        popup = null
        val writer = store.newRecording(canvasId)
        val levels = LevelMeter()
        recorder = writer
        meter = levels
        recordedMs = 0L
        liveLevels = emptyList()
        liveScrolled = false
        val w = viewport.width * 0.7f / scale; val h = w / AudioClip.ASPECT
        // a free spot near the middle of the view, then the view centres on it
        val center = toWorld(Offset(viewport.width / 2f, viewport.height / 2f))
        val (x, y) = findClipSpot(editor.elements, center.x, center.y, w, h)
        recordingClip = AudioClip("recording", x, y, w, h, "", 0L, emptyList())
        offset = Offset(viewport.width / 2f - (x + w / 2f) * scale, viewport.height / 2f - (y + h / 2f) * scale)
        version++
        recording = true
        recordJob = viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    mic.microphone().collect { buffer ->
                        writer.write(buffer)
                        levels.feed(buffer)
                        val ms = levels.durationMs
                        val recent = levels.recent()
                        val scrolled = levels.readings > recent.size
                        withContext(Dispatchers.Main) {
                            recordedMs = ms
                            liveLevels = recent
                            liveScrolled = scrolled
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // no microphone (or the permission was taken away): keep whatever came in
                finishRecording()
            }
        }
    }

    /** Stops recording and adds the clip in the middle of the view, selected. */
    fun stopRecording() {
        if (!recording) return
        val job = recordJob
        viewModelScope.launch {
            job?.cancelAndJoin()
            finishRecording()
        }
    }

    private suspend fun finishRecording() {
        val writer = recorder ?: return
        val levels = meter ?: return
        val box = recordingClip
        recorder = null
        meter = null
        recordJob = null
        recording = false
        recordingClip = null
        liveLevels = emptyList()
        val file = withContext(Dispatchers.IO) { writer.finish(AUDIO_SAMPLE_RATE) }
        // too short to be meant (a double tap on the button): drop it
        if (file == null || levels.durationMs < Limits.MIN_CLIP_MILLIS || box == null) {
            if (file != null) withContext(Dispatchers.IO) { store.imageFile(canvasId, file).delete() }
            version++
            return
        }
        // the real clip lands where the live one was drawn
        editor.addAudio(
            box.copy(id = CanvasEditor.newId(), file = file, durationMs = levels.durationMs, levels = levels.levels()),
        )
        if (textEdit == null && tool != Tool.Marquee) {
            tool = Tool.Select
            rememberTools()
        }
        changed()
    }

    // ---- audio clips: playing ----

    private var player: ClipPlayer? = null

    /** Where the player is followed from. Tests swap in their own (there's no main thread there). */
    var playerScope: CoroutineScope? = null

    /** The clip loaded into the player, if any. */
    var playingClip by mutableStateOf<String?>(null)
        private set

    /** Whether [playingClip] is playing (rather than paused). */
    var clipPlaying by mutableStateOf(false)
        private set

    /** Where each clip's playhead is (ms), by id. Clips not in here are at the start. */
    val clipPositions = mutableStateMapOf<String, Long>()

    /** The clip being scrubbed: the player's position reports wait till the finger lifts. */
    private var scrubbing: String? = null

    private fun clip(id: String) = editor.elements.firstOrNull { it.id == id } as? AudioClip

    /** Plays or pauses a clip. Starting one stops any other. */
    fun toggleClip(id: String) {
        val c = clip(id) ?: return
        if (recording) return
        if (playingClip == id && clipPlaying) {
            pauseClip()
            return
        }
        val p = player ?: audio?.newPlayer()?.also { startPlayer(it) } ?: return
        var from = clipPositions[id] ?: 0L
        if (from >= c.durationMs - Limits.END_SLACK_MILLIS) from = 0L
        if (playingClip != id) {
            p.load(store.imageFile(canvasId, c.file))
            playingClip = id
        }
        p.seekTo(from)
        clipPositions[id] = from
        p.play()
        clipPlaying = true
    }

    fun pauseClip() {
        if (!clipPlaying) return
        player?.pause()
        clipPlaying = false
    }

    /** Follows the player: its position moves the playhead, and the end puts it back to the start. */
    private fun startPlayer(p: ClipPlayer) {
        player = p
        val scope = playerScope ?: viewModelScope
        scope.launch {
            p.position.collect { ms ->
                val id = playingClip ?: return@collect
                if (scrubbing != id && clipPlaying) clipPositions[id] = ms
            }
        }
        scope.launch {
            p.ended.collect { ended ->
                val id = playingClip ?: return@collect
                if (ended && clipPlaying) {
                    clipPlaying = false
                    clipPositions[id] = 0L
                }
            }
        }
    }

    /** Stops the player if the clip it's on was deleted (or undone away). */
    private fun stopIfClipGone() {
        val id = playingClip ?: return
        if (clip(id) != null) return
        player?.pause()
        clipPlaying = false
        playingClip = null
    }

    /**
     * The audio clip whose play button is under [p] (screen), if the current tool uses taps on
     * clips (it doesn't while drawing, placing a lasso, typing or recording).
     */
    private fun clipButtonAt(p: Offset): String? {
        val c = clipUnder(p) ?: return null
        val slack = touchSlop / scale
        return c.id.takeIf { c.buttonBox.inflate(slack).contains(toWorld(p).x, toWorld(p).y) }
    }

    /** The audio clip whose timeline is under [p] (screen). The whole height of the clip counts. */
    private fun clipTimelineAt(p: Offset): AudioClip? {
        val c = clipUnder(p) ?: return null
        val w = toWorld(p)
        val t = c.timelineBox
        val slack = touchSlop / scale
        return c.takeIf { w.x in t.left - slack..t.right + slack && w.y in c.y..c.y + c.height }
    }

    private fun clipUnder(p: Offset): AudioClip? {
        if (textEdit != null || recording || lassoPolygon.isNotEmpty()) return null
        if (tool == Tool.Brush || tool == Tool.Shape) return null
        val w = toWorld(p)
        return editor.hitTest(w.x, w.y, touchSlop / scale) as? AudioClip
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
        if (playingClip == id) player?.seekTo(ms)
    }

    // ---- images ----

    /** Copies [item] into the canvas and places it in the middle of the view. */
    fun insertImage(item: LightMedia.Item.Image) {
        viewModelScope.launch {
            val bytes = readPhoto(item) ?: return@launch
            val (file, pw, ph) = store.importImage(canvasId, bytes) ?: return@launch
            loadImage(file)
            val wPx = viewport.width * 0.6f
            val hPx = wPx * ph / pw
            val center = toWorld(Offset(viewport.width / 2f, viewport.height / 2f))
            val w = wPx / scale; val h = hPx / scale
            editor.addImage(center.x - w / 2f, center.y - h / 2f, w, h, file)
            tool = Tool.Select
            rememberTools()
            changed()
        }
    }

    private suspend fun loadImage(file: String) {
        if (file in images) return
        val bitmap = withContext(Dispatchers.IO) {
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
            BitmapFactory.decodeFile(store.imageFile(canvasId, file).path, options)?.asImageBitmap()
        } ?: return
        images[file] = bitmap
    }

    /** Set by the canvas once it can measure text (every redraw; only the first one refits). */
    fun setTextMeasure(m: TextMeasure) {
        editor.measure = m
        if (!canMeasure) {
            canMeasure = true
            refitText()
        }
    }

    private var canMeasure = false

    /** Fits the text boxes to this phone's font (they may have been sized on the desktop). */
    private fun refitText() {
        if (canMeasure && editor.refitText()) version++
    }

    companion object {
        /** How far in from the left text being typed starts when the view zooms in to it. */
        const val FOCUS_FROM_LEFT = 0.2f

        /** What Copy or Cut last took: shared by every canvas while the tool is open. */
        private var clipboard: Clipboard? = null
    }
}
