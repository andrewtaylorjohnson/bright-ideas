package com.andre.ideas

import com.andre.ideas.model.Tool
import com.andre.ideas.model.Limits
import kotlinx.coroutines.runBlocking
import com.andre.ideas.model.MarqueeKind
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.unit.IntSize
import com.andre.ideas.model.Handle
import com.andre.ideas.model.Stroke
import com.andre.ideas.model.TextBox
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** Drives the canvas the way fingers do, without a screen. */
class CanvasViewModelTest {
    private fun vm(id: String = "n", store: CanvasStore = CanvasStore(Files.createTempDirectory("ideas").toFile())): CanvasViewModel {
        return CanvasViewModel(id, store) { null }.apply {
            viewport = IntSize(1000, 1000)
            // what a 3x phone screen gives (see CanvasSurface)
            touchSlop = 30f
            handleRadius = 60f
            selectionPad = 12f
            rotateOffset = 66f
            capsCheck = {}
            setTextMeasure { text, fontSize, _ -> text.length * fontSize / 2f to fontSize * 1.25f }
        }
    }

    /** One finger going down at the first point, through the rest, and lifting at the last. */
    private fun CanvasViewModel.swipe(points: List<Offset>) {
        onDown(points.first())
        points.drop(1).forEach { onMove(it) }
        onUp(points.last())
    }

    private fun CanvasViewModel.tap(p: Offset) = swipe(listOf(p, p))

    @Test
    fun eachCanvasKeepsItsOwnToolSettingsAndANewOneStartsOnSelect() {
        val store = CanvasStore(Files.createTempDirectory("ideas").toFile())
        val a = vm("a", store)
        assertEquals(Tool.Select, a.tool)
        assertEquals(Limits.DEFAULT_BRUSH, a.brushSize)
        a.pickTool(Tool.Brush)
        a.setBrush(20f)
        a.useEraser(true)
        runBlocking { store.awaitSaves() }

        val b = vm("b", store) // another canvas starts on the defaults
        assertEquals(Tool.Select, b.tool)
        assertEquals(Limits.DEFAULT_BRUSH, b.brushSize)
        assertEquals(false, b.erasing)

        val again = vm("a", store) // and the first comes back as it was left
        assertEquals(Tool.Brush, again.tool)
        assertEquals(20f, again.brushSize)
        assertEquals(true, again.erasing)
    }

    @Test
    fun aDoubleTapClosesTheLassoAndBackCancelsIt() {
        val v = vm()
        v.editor.addText(480f, 490f, "hi", 20f, 200f)
        v.pickTool(Tool.Marquee)
        v.setMarquee(MarqueeKind.Lasso)
        listOf(Offset(400f, 400f), Offset(650f, 400f), Offset(550f, 650f), Offset(550f, 650f)).forEach { v.tap(it) }
        assertEquals(1, v.editor.selection.size)
        listOf(Offset(100f, 100f), Offset(200f, 100f)).forEach { v.tap(it) }
        assertEquals(4, v.lassoPolygon.size)
        assert(v.onBackPressed())
        assertEquals(0, v.lassoPolygon.size)
    }

    @Test
    fun freeformPolygonIsPlacedCornerByCorner() {
        val v = vm()
        v.pickTool(Tool.Shape)
        v.setShape(com.andre.ideas.model.ShapeKind.Freeform)
        v.setFilled(true)
        listOf(Offset(400f, 400f), Offset(600f, 400f), Offset(650f, 600f), Offset(420f, 620f)).forEach { v.tap(it) }
        assertEquals(8, v.lassoPolygon.size)
        assert(v.placingFreeform)
        assert(v.editor.elements.isEmpty()) // nothing until it's closed
        v.tap(Offset(405f, 395f)) // back on the first corner
        assertEquals(0, v.lassoPolygon.size)
        val s = v.editor.elements.single() as com.andre.ideas.model.Shape
        assertEquals(com.andre.ideas.model.ShapeKind.Freeform, s.kind)
        assertEquals(listOf(400f, 400f, 600f, 400f, 650f, 600f, 420f, 620f), s.points)
        assert(s.filled)
        // one undo step takes it away
        v.undo()
        assert(v.editor.elements.isEmpty())
        // a half-placed one is dropped by switching shapes
        listOf(Offset(100f, 100f), Offset(200f, 100f)).forEach { v.tap(it) }
        v.setShape(com.andre.ideas.model.ShapeKind.Rectangle)
        assertEquals(0, v.lassoPolygon.size)
    }

    @Test
    fun lassoSelectsWhatItsTappedCornersEnclose() {
        val v = vm()
        v.editor.addText(480f, 490f, "hi", 20f, 200f)
        v.editor.addStroke(listOf(470f, 530f, 530f, 530f), 4f)
        val far = v.editor.addText(900f, 900f, "far", 20f, 200f)!!
        v.pickTool(Tool.Marquee)
        v.setMarquee(MarqueeKind.Lasso)
        // five corners round the middle, then a tap back on the first closes it
        val corners = listOf(Offset(400f, 380f), Offset(620f, 400f), Offset(640f, 600f), Offset(500f, 650f), Offset(370f, 580f))
        corners.forEach { v.tap(it) }
        assertEquals(10, v.lassoPolygon.size)
        assertEquals(0, v.editor.selection.size) // nothing until it's closed
        v.tap(Offset(410f, 385f))
        assertEquals(0, v.lassoPolygon.size)
        assertEquals(2, v.editor.selection.size)
        assert(far.id !in v.editor.selection)
        assert(v.editor.selectedElements.any { it is TextBox } && v.editor.selectedElements.any { it is Stroke })
    }

    @Test
    fun rectangleMarqueeStillWorks() {
        val v = vm()
        v.editor.addText(480f, 490f, "hi", 20f, 200f)
        v.pickTool(Tool.Marquee)
        v.setMarquee(MarqueeKind.Rectangle)
        v.swipe(listOf(Offset(400f, 400f), Offset(450f, 450f), Offset(600f, 600f)))
        assertEquals(1, v.editor.selection.size)
    }

    private fun line(from: Offset, to: Offset, steps: Int = 10) =
        (0..steps).map { from + (to - from) * (it / steps.toFloat()) }

    @Test
    fun draggingInsideASmallSelectionMovesItInsteadOfResizing() {
        val v = vm()
        // 30 x 30: small enough that every handle's old reach covered the middle
        val s = v.editor.addShape(com.andre.ideas.model.Shape("s", com.andre.ideas.model.ShapeKind.Rectangle, listOf(500f, 500f, 530f, 530f), 2f, filled = true))!!
        v.pickTool(Tool.Select)
        v.editor.select(setOf(s.id))
        // start 9px in from the top-left corner, inside the selection
        v.swipe(line(Offset(508f, 508f), Offset(608f, 508f)))
        val b = (v.editor.elements.single() as com.andre.ideas.model.Shape).box
        assertEquals(30f, b.width, 0.01f)
        assertEquals(600f, b.left, 0.01f)
    }

    @Test
    fun aBigSelectionStillResizesFromRightOnAHandle() {
        val v = vm()
        val s = v.editor.addShape(com.andre.ideas.model.Shape("s", com.andre.ideas.model.ShapeKind.Rectangle, listOf(300f, 300f, 600f, 600f), 2f, filled = true))!!
        v.pickTool(Tool.Select)
        v.editor.select(setOf(s.id))
        // the bottom-right handle sits 12px out from the corner; touch just inside the frame
        v.swipe(line(Offset(606f, 606f), Offset(706f, 706f)))
        val b = (v.editor.elements.single() as com.andre.ideas.model.Shape).box
        // grown by the drag, give or take the outline's thickness
        assertEquals(300f, b.left, 1f)
        assertEquals(400f, b.width, 3f)
    }

    @Test
    fun theRotateHandleTurnsTheSelection() {
        val v = vm()
        val t = v.editor.addText(400f, 490f, "hello", 20f, 500f)!!
        v.pickTool(Tool.Select)
        v.editor.select(setOf(t.id))
        val sel = v.editor.selectionFrame()!!
        val frame = v.selectionFrame(sel)
        val handle = v.fromFramePx(v.rotateHandlePosition(frame), sel.angle)
        val c = v.fromFramePx(frame.center, sel.angle)
        // swing the handle a quarter turn clockwise around the centre
        val r = (handle - c).getDistance()
        val a0 = kotlin.math.atan2(handle.y - c.y, handle.x - c.x)
        val arc = (0..20).map { k ->
            val a = a0 + (Math.PI / 2 * k / 20).toFloat()
            c + Offset(r * kotlin.math.cos(a), r * kotlin.math.sin(a))
        }
        v.swipe(arc)
        assertEquals(90f, (v.editor.elements.single() as TextBox).rotation, 0.01f)
        v.undo()
        assertEquals(0f, (v.editor.elements.single() as TextBox).rotation)
    }

    @Test
    fun aTurnedTextBoxStretchesAlongItsOwnWidth() {
        val v = vm()
        val t = v.editor.addText(300f, 300f, "hello there", 40f, 2000f)!! // 220 x 50
        v.pickTool(Tool.Select)
        v.editor.select(setOf(t.id))
        v.editor.beginTransform(); v.editor.rotateTo(90f); v.editor.endTransform()
        v.editor.clearSelection()
        v.editor.select(setOf(t.id))
        val sel = v.editor.selectionFrame()!!
        // the frame turns with the text, and hugs it
        assertEquals(90f, sel.angle)
        assertEquals(220f, sel.local.width, 0.5f)
        // drag the frame's right-hand handle (now pointing down the screen) 100 px further along
        val frame = v.selectionFrame(sel)
        val from = v.fromFramePx(v.handlePosition(frame, Handle.Right), sel.angle)
        v.swipe((0..10).map { k -> from + Offset(0f, 10f * k) })
        val r = v.editor.elements.single() as TextBox
        assertEquals(90f, r.rotation)
        assertEquals(320f, r.width, 1f)
        assertEquals(40f, r.fontSize, 0.01f) // stretched sideways, so the text rewraps instead of growing
    }

    @Test
    fun holdingAToolOrTappingTheActiveOneOpensItsOptions() {
        val v = vm()
        v.pickTool(Tool.Brush)
        assertEquals(null, v.popup)
        v.pickTool(Tool.Brush) // tapping the active tool again opens its bar
        assertEquals(Popup.Brush, v.popup)
        v.pickTool(Tool.Brush) // and again closes it
        assertEquals(null, v.popup)
        v.holdTool(Tool.Shape) // holding another tool picks it and opens its bar
        assertEquals(Tool.Shape, v.tool)
        assertEquals(Popup.Shape, v.popup)
        v.holdTool(Tool.Shape) // holding keeps it open
        assertEquals(Popup.Shape, v.popup)
        v.pickTool(Tool.Text)
        assertEquals(null, v.popup)
    }

    @Test
    fun copyAndPastePutACopyWhereTheMenuWasOpened() {
        var now = 0L
        val v = vm().apply { clock = { now } }
        val t = v.editor.addText(400f, 400f, "hello", 40f, 2000f)!! // 100 x 50
        v.pickTool(Tool.Select)
        v.editor.select(setOf(t.id))
        v.copy()
        assert(v.canPaste)
        // double-tap empty canvas: the menu opens there, with nothing selected
        now += 1000; v.tap(Offset(200f, 800f))
        now += 100; v.tap(Offset(200f, 800f))
        assertEquals(true, v.selectionMenu)
        assert(v.editor.selection.isEmpty() && !v.canCopy && !v.canGroup && !v.canUngroup)
        v.paste()
        assertEquals(2, v.editor.elements.size)
        val copy = v.editor.selectedElements.single() as TextBox
        assert(copy.id != t.id)
        assertEquals(200f, copy.x + copy.width / 2f, 0.01f) // centred on the double tap
        assertEquals(800f, copy.y + copy.height / 2f, 0.01f)
        v.undo()
        assertEquals(1, v.editor.elements.size)
    }

    @Test
    fun pastingOnTopOfTheOriginalStepsItAside() {
        var now = 0L
        val v = vm().apply { clock = { now } }
        val t = v.editor.addText(400f, 400f, "hello", 40f, 2000f)!!
        v.pickTool(Tool.Select)
        val middle = Offset(450f, 425f)
        v.tap(middle)
        now += 100; v.tap(middle) // the menu, on the selection
        v.copy()
        v.paste()
        val copy = v.editor.selectedElements.single() as TextBox
        assertEquals(t.x + 90f, copy.x, 0.01f) // 3x the touch slop, below-right
        assertEquals(t.y + 90f, copy.y, 0.01f)
    }

    @Test
    fun cutTakesTheSelectionAwayAndAnotherCanvasCanPasteIt() {
        val v = vm()
        val t = v.editor.addText(400f, 400f, "moving", 40f, 2000f)!!
        v.editor.select(setOf(t.id))
        v.cut()
        assert(v.editor.elements.isEmpty())
        val other = vm()
        other.paste()
        assertEquals("moving", (other.editor.elements.single() as TextBox).text)
    }

    @Test
    fun groupingFromTheMenuSelectsTheGroupAsOne() {
        val v = vm()
        val a = v.editor.addText(400f, 400f, "hello", 40f, 2000f)!!
        val b = v.editor.addText(400f, 600f, "there", 40f, 2000f)!!
        v.pickTool(Tool.Select)
        v.editor.select(setOf(a.id, b.id))
        assert(v.canGroup && !v.canUngroup)
        v.group()
        assert(!v.canGroup && v.canUngroup)
        v.tap(Offset(100f, 100f)) // deselect
        v.tap(Offset(450f, 425f)) // one of them: both
        assertEquals(setOf(a.id, b.id), v.editor.selection)
        v.ungroup()
        v.tap(Offset(100f, 100f))
        v.tap(Offset(450f, 425f))
        assertEquals(setOf(a.id), v.editor.selection)
    }

    @Test
    fun doubleTappingASelectionOpensItsMenu() {
        var now = 0L
        val v = vm().apply { clock = { now } }
        val t = v.editor.addText(400f, 400f, "hello", 40f, 2000f)!! // 100 x 50
        v.pickTool(Tool.Select)
        val inside = Offset(450f, 425f)
        v.tap(inside) // selects it
        assertEquals(setOf(t.id), v.editor.selection)
        assertEquals(false, v.selectionMenu)
        now += 200
        v.tap(inside) // quickly again: the menu
        assertEquals(true, v.selectionMenu)
        assertEquals(setOf(t.id), v.editor.selection)
        // touching the canvas closes it; a slow second tap doesn't open it
        now += 1000
        v.tap(inside)
        assertEquals(false, v.selectionMenu)
        now += 1000
        v.tap(inside)
        assertEquals(false, v.selectionMenu)
    }

    @Test
    fun tappingInsideAGroupKeepsTheWholeGroup() {
        val v = vm()
        val a = v.editor.addText(400f, 400f, "hello", 40f, 2000f)!!
        val b = v.editor.addText(400f, 500f, "there", 40f, 2000f)!!
        v.pickTool(Tool.Select)
        v.editor.select(setOf(a.id, b.id))
        v.tap(Offset(450f, 425f))
        assertEquals(setOf(a.id, b.id), v.editor.selection)
    }

    @Test
    fun withTheSelectToolOnlyASelectionMovesAndOtherDragsPan() {
        val v = vm()
        v.pickTool(Tool.Select)
        val t = v.editor.addText(480f, 490f, "hi", 20f, 200f)!!
        // dragging it before it's selected pans the view and leaves it where it was
        v.swipe(line(Offset(490f, 500f), Offset(690f, 500f)))
        assertEquals(Offset(200f, 0f), v.offset)
        assertEquals(480f, (v.editor.elements.single() as TextBox).x)
        assert(v.editor.selection.isEmpty())
        // tap it to select it, then the same drag moves it
        v.tap(Offset(690f, 500f))
        assertEquals(setOf(t.id), v.editor.selection)
        v.swipe(line(Offset(690f, 500f), Offset(790f, 500f)))
        assertEquals(Offset(200f, 0f), v.offset)
        assertEquals(580f, (v.editor.elements.single() as TextBox).x)
    }

    @Test
    fun newTextZoomsInUntilItIsEasyToRead() {
        val v = vm()
        v.readableTextPx = 44f
        v.pickTool(Tool.Text)
        v.setText(22f)
        v.tap(Offset(600f, 600f))
        assertEquals(2f, v.scale)
        val edit = v.textEdit!!
        // the new box starts at the top, a fifth of the way in from the left
        val at = v.toScreen(edit.x, edit.y)
        assertEquals(200f, at.x, 0.5f)
        assertEquals(60f, at.y, 0.5f)
        v.finishTextEdit()
        // text that's already big enough leaves the view alone
        v.setText(60f)
        val before = v.offset
        v.tap(Offset(300f, 800f))
        assertEquals(2f, v.scale)
        assertEquals(before, v.offset)
        v.finishTextEdit()
    }

    @Test
    fun theSizeOfTextBeingTypedCanBeChanged() {
        val v = vm()
        v.readableTextPx = 10f
        v.pickTool(Tool.Text)
        v.setText(40f)
        v.tap(Offset(300f, 300f))
        v.textState.setTextAndPlaceCursorAtEnd("hello")
        v.setEditSize(80f)
        v.finishTextEdit()
        assertEquals(80f, (v.editor.elements.single() as TextBox).fontSize)
        assertEquals(80f, v.textSize) // a new box sets the size for the next one
        // editing it again and changing its size is one undo step
        val box = v.editor.elements.single() as TextBox
        v.tap(v.toScreen(box.x + 10f, box.y + 10f))
        v.setEditSize(30f)
        v.finishTextEdit()
        assertEquals(30f, (v.editor.elements.single() as TextBox).fontSize)
        assertEquals(80f, v.textSize) // editing an old box leaves the tool's size alone
        v.undo()
        assertEquals(80f, (v.editor.elements.single() as TextBox).fontSize)
    }

    @Test
    fun wideTextIsMovedLeftOrFittedToTheScreen() {
        val v = vm()
        v.readableTextPx = 44f
        v.pickTool(Tool.Text)
        // the test's measure makes n letters n * 10 wide at size 20: 700 wide, 1540 at 2.2x
        val wide = v.editor.addText(0f, 0f, "x".repeat(70), 20f, 2000f)!!
        v.tap(v.toScreen(wide.x + 5f, wide.y + 5f))
        // too wide to read at 2.2x even from the left edge: fitted to the width instead
        assertEquals(880f / wide.width, v.scale, 0.01f) // 1000 less a 60 px margin each side
        assertEquals(60f, v.toScreen(wide.x, wide.y).x, 0.5f)
        v.finishTextEdit()
        // a box that fits at 2.2x only from the left edge starts there
        val mid = v.editor.addText(0f, 100f, "x".repeat(40), 20f, 2000f)!!
        v.tap(v.toScreen(mid.x + 5f, mid.y + 5f))
        assertEquals(2.2f, v.scale, 0.01f)
        assertEquals(60f, v.toScreen(mid.x, mid.y).x, 0.5f)
        v.finishTextEdit()
    }

    private class FakePlayer : ClipPlayer {
        override val position = kotlinx.coroutines.flow.MutableStateFlow(0L)
        override val playing = kotlinx.coroutines.flow.MutableStateFlow(false)
        override val ended = kotlinx.coroutines.flow.MutableStateFlow(false)
        val calls = mutableListOf<String>()
        override fun load(file: File) { calls += "load ${file.name}" }
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun seekTo(ms: Long) { calls += "seek $ms" }
        override fun release() { calls += "release" }
    }

    @Test
    fun clipsPlayPauseAndScrub() {
        val player = FakePlayer()
        val audio = object : ClipAudio {
            override fun microphone() = kotlinx.coroutines.flow.emptyFlow<ShortArray>()
            override fun newPlayer() = player
        }
        val dir: File = Files.createTempDirectory("ideas").toFile()
        val v = CanvasViewModel("n", CanvasStore(dir), audio) { null }.apply {
            viewport = IntSize(1000, 1000)
            touchSlop = 30f
            handleRadius = 60f
            capsCheck = {}
            playerScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        }
        // button 100..200, timeline 200..510 (wide), length to the right
        v.editor.addAudio(com.andre.ideas.model.AudioClip("c", 100f, 400f, 550f, 100f, "c.wav", 10_000L))
        v.deselect()
        v.pickTool(Tool.Select)

        v.tap(Offset(150f, 450f))
        assertEquals(listOf("load c.wav", "seek 0", "play"), player.calls)
        assert(v.clipPlaying)
        assert(v.editor.selection.isEmpty()) // pressing play doesn't select it
        player.position.value = 1200L
        assertEquals(1200L, v.clipPositions["c"])
        v.tap(Offset(150f, 450f))
        assertEquals("pause", player.calls.last())
        assert(!v.clipPlaying)

        // dragging along the timeline scrubs (and seeks the clip that's loaded)
        v.swipe(listOf(Offset(250f, 450f), Offset(300f, 450f), Offset(355f, 450f)))
        assertEquals(5000L, v.clipPositions["c"])
        assertEquals("seek 5000", player.calls.last())
        // playing again carries on from there
        v.tap(Offset(150f, 450f))
        assertEquals(listOf("seek 5000", "play"), player.calls.takeLast(2))

        // the end puts the playhead back at the start
        player.ended.value = true
        assert(!v.clipPlaying)
        assertEquals(0L, v.clipPositions["c"])

        // selected, a drag on the timeline still scrubs, and a drag on the frame's edge moves it
        v.tap(Offset(600f, 450f))
        assertEquals(setOf("c"), v.editor.selection)
        v.swipe(listOf(Offset(400f, 450f), Offset(450f, 450f)))
        assertEquals(100f, (v.editor.elements.single() as com.andre.ideas.model.AudioClip).x)
        v.swipe(listOf(Offset(600f, 480f), Offset(600f, 580f)))
        assertEquals(500f, (v.editor.elements.single() as com.andre.ideas.model.AudioClip).y)

        // deleting it stops the player
        v.tap(Offset(150f, 550f))
        assert(v.clipPlaying)
        v.deleteSelection()
        assert(!v.clipPlaying)
        assertEquals(null, v.playingClip)
    }
}
