package com.andre.ideas.model

import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CanvasEditorTest {
    // pretend every character is half the font size wide and lines never wrap
    private val measure = TextMeasure { text, fontSize, _ -> text.length * fontSize / 2f to fontSize * 1.25f }

    private fun editor() = CanvasEditor(measure = measure)

    private fun line(x1: Float, y1: Float, x2: Float, y2: Float) = listOf(x1, y1, x2, y2)

    @Test
    fun undoStepsBackOneActionAtATime() {
        val e = editor()
        e.addStroke(line(0f, 0f, 100f, 0f), 4f)
        e.addText(0f, 50f, "hello", 20f, 500f)
        assertEquals(2, e.elements.size)
        assertTrue(e.undo())
        assertEquals(1, e.elements.size)
        assertTrue(e.undo())
        assertEquals(0, e.elements.size)
        assertFalse(e.undo())
    }

    @Test
    fun anotherDevicesChangesStayWhenUndoing() {
        val e = editor()
        val mine = e.addText(0f, 0f, "mine", 20f, 500f)!!
        e.addStroke(line(0f, 50f, 100f, 50f), 4f)
        // another device adds a stroke and changes my text
        val theirs = Stroke("theirs", line(0f, 90f, 10f, 90f), 2f)
        e.applyRemote(mapOf("theirs" to theirs, mine.id to mine.copy(text = "edited there")), null)
        assertEquals(3, e.elements.size)
        // undoing my own two steps leaves their changes alone
        assertTrue(e.undo())
        assertTrue(e.undo())
        assertEquals(listOf("theirs"), e.elements.map { it.id })
        assertTrue(e.redo())
        assertEquals("edited there", (e.elements.first { it.id == mine.id } as TextBox).text)
        // and a delete from there stays deleted, even through redo
        e.applyRemote(mapOf(mine.id to null), null)
        assertTrue(e.redo())
        assertTrue(e.elements.none { it.id == mine.id })
    }

    @Test
    fun undoHistoryIsCapped() {
        val e = editor()
        repeat(CanvasEditor.MAX_UNDO + 20) { e.addStroke(line(0f, it.toFloat(), 10f, it.toFloat()), 2f) }
        var undos = 0
        while (e.undo()) undos++
        assertEquals(CanvasEditor.MAX_UNDO, undos)
        assertEquals(20, e.elements.size)
    }

    @Test
    fun blankTextAddsNothing() {
        val e = editor()
        assertNull(e.addText(0f, 0f, "   ", 20f, 500f))
        assertFalse(e.canUndo)
    }

    @Test
    fun editingTextToBlankRemovesIt() {
        val e = editor()
        val t = e.addText(0f, 0f, "hi", 20f, 500f)!!
        e.editText(t.id, "", 500f)
        assertTrue(e.elements.isEmpty())
        e.undo()
        assertEquals("hi", (e.elements.single() as TextBox).text)
    }

    @Test
    fun editingAutoWidthTextRefitsIt() {
        val e = editor()
        val t = e.addText(0f, 0f, "hi", 20f, 500f)!!
        assertEquals(20f, t.width)
        e.editText(t.id, "hello there", 500f)
        assertEquals(110f, (e.elements.single() as TextBox).width)
    }

    @Test
    fun hitTestFindsTopmostAndIgnoresMisses() {
        val e = editor()
        val s = e.addStroke(line(0f, 0f, 100f, 0f), 4f)!!
        val t = e.addText(40f, -10f, "abc", 20f, 500f)!!
        assertEquals(t.id, e.hitTest(45f, 0f, 2f)?.id)
        assertEquals(s.id, e.hitTest(90f, 1f, 2f)?.id)
        assertNull(e.hitTest(90f, 30f, 2f))
    }

    private fun rect(l: Float, t: Float, r: Float, b: Float) = Area(Box(l, t, r, b), oval = false)

    @Test
    fun marqueeSelectsStrokesItTouches() {
        val e = editor()
        val a = e.addStroke(line(0f, 0f, 100f, 0f), 4f)!!
        val b = e.addStroke(line(0f, 200f, 100f, 200f), 4f)!!
        e.selectIn(rect(50f, -10f, 60f, 10f))
        assertEquals(setOf(a.id), e.selection)
        e.selectIn(rect(-10f, -10f, 300f, 300f))
        assertEquals(setOf(a.id, b.id), e.selection)
    }

    @Test
    fun marqueeSelectsTextAndPicturesOnlyIfFullyInside() {
        val e = editor()
        val t = e.addText(0f, 0f, "abcd", 20f, 500f)!! // 40 x 25
        val i = e.addImage(100f, 0f, 50f, 50f, "a.jpg")
        e.selectIn(rect(-5f, -5f, 20f, 30f))
        assertTrue(e.selection.isEmpty())
        e.selectIn(rect(20f, -5f, 120f, 30f))
        assertTrue(e.selection.isEmpty())
        e.selectIn(rect(-5f, -5f, 45f, 30f))
        assertEquals(setOf(t.id), e.selection)
        e.selectIn(rect(-5f, -5f, 155f, 55f))
        assertEquals(setOf(t.id, i.id), e.selection)
    }

    @Test
    fun ovalMarqueeLeavesOutTheCorners() {
        val e = editor()
        e.addImage(0f, 0f, 100f, 100f, "a.jpg")
        e.selectIn(Area(Box(0f, 0f, 100f, 100f), oval = true))
        assertTrue(e.selection.isEmpty()) // corners poke out of the circle
        e.selectIn(Area(Box(-30f, -30f, 130f, 130f), oval = true))
        assertEquals(1, e.selection.size)
        e.selectIn(Area(Box(-30f, -30f, 130f, 130f), oval = false))
        assertEquals(1, e.selection.size)
    }

    @Test
    fun partlySelectedStrokeShowsOnlyThatPartUntilMoved() {
        val e = editor()
        val s = e.addStroke(line(0f, 0f, 100f, 0f), 2f)!!
        e.selectIn(rect(40f, -10f, 60f, 10f))
        val b = e.selectionBounds()!!
        assertEquals(39f, b.left, 0.1f) // 40, less half the width
        assertEquals(61f, b.right, 0.1f)
        assertEquals(listOf<Element>(s), e.elements) // not cut yet
    }

    @Test
    fun tappingAPartlySelectedStrokeLeavesItWhole() {
        val e = editor()
        e.addStroke(line(0f, 0f, 100f, 0f), 2f)
        e.selectIn(rect(40f, -10f, 60f, 10f))
        e.beginTransform()
        e.endTransform()
        assertTrue(e.discardEmptyCheckpoint())
        assertEquals(1, e.elements.size)
    }

    @Test
    fun movingAPartlySelectedStrokeCutsItOff() {
        val e = editor()
        e.addStroke(line(0f, 0f, 100f, 0f), 2f)
        e.selectIn(rect(40f, -10f, 60f, 10f))
        e.beginTransform()
        e.moveTo(0f, 50f)
        e.endTransform()
        val strokes = e.elements.filterIsInstance<Stroke>()
        assertEquals(3, strokes.size) // left part, right part, and the moved middle
        val moved = strokes.single { it.bounds.top > 10f }
        assertEquals(setOf(moved.id), e.selection)
        assertEquals(40f, moved.points.first(), 0.01f)
        assertEquals(60f, moved.points[moved.points.size - 2], 0.01f)
        // the pieces left behind still meet the gap exactly
        val stayed = strokes.filter { it !== moved }
        assertTrue(stayed.any { s -> s.points.chunked(2).any { abs(it[0] - 40f) < 0.01f } })
        assertTrue(stayed.any { s -> s.points.chunked(2).any { abs(it[0] - 60f) < 0.01f } })
        e.undo()
        assertEquals(1, e.elements.size)
        assertTrue(e.selection.isEmpty())
    }

    @Test
    fun deletingAPartlySelectedStrokeKeepsTheRest() {
        val e = editor()
        e.addStroke(line(0f, 0f, 100f, 0f), 2f)
        e.selectIn(rect(-10f, -10f, 50f, 10f))
        e.deleteSelection()
        val left = e.elements.single() as Stroke
        assertEquals(50f, left.points.first(), 0.01f)
        assertEquals(100f, left.points[left.points.size - 2], 0.01f)
        e.undo()
        assertEquals(0f, (e.elements.single() as Stroke).points.first())
    }

    @Test
    fun movingTheSelectionIsOneUndoStep() {
        val e = editor()
        val t = e.addText(0f, 0f, "move me", 20f, 500f)!!
        e.select(setOf(t.id))
        e.beginTransform()
        e.moveTo(5f, 5f)
        e.moveTo(30f, 40f)
        e.endTransform()
        val moved = e.elements.single() as TextBox
        assertEquals(30f, moved.x)
        assertEquals(40f, moved.y)
        e.undo()
        assertEquals(0f, (e.elements.single() as TextBox).x)
    }

    @Test
    fun cornerResizeKeepsProportions() {
        val from = Box(0f, 0f, 100f, 50f)
        val to = CanvasEditor.resizedBox(from, Handle.BottomRight, 100f, 50f)
        assertEquals(Box(0f, 0f, 200f, 100f), to)
        val shrunk = CanvasEditor.resizedBox(from, Handle.TopLeft, 50f, 10f)
        assertEquals(100f, shrunk.right)
        assertEquals(50f, shrunk.bottom)
        assertEquals(2f, shrunk.width / shrunk.height, 0.001f)
    }

    @Test
    fun cornerResizeNeverJumpsAsTheFingerWanders() {
        // a tall box, the finger circling around the corner: each tiny step changes the size a little
        val from = Box(0f, 0f, 100f, 400f)
        var last: Box? = null
        for (i in 0..720) {
            val a = Math.toRadians(i / 2.0)
            val dx = (60 * kotlin.math.cos(a)).toFloat(); val dy = (60 * kotlin.math.sin(a)).toFloat()
            val b = CanvasEditor.resizedBox(from, Handle.BottomRight, dx, dy)
            last?.let { assertTrue(abs(b.width - it.width) < 1.5f, "jumped at step $i") }
            last = b
        }
    }

    @Test
    fun aFlatThingShrinksFromACorner() {
        // a horizontal line's frame is barely taller than its thickness
        val from = Box(0f, 0f, 300f, 4f)
        val shrunk = CanvasEditor.resizedBox(from, Handle.BottomRight, -150f, 0f)
        assertEquals(150f, shrunk.width, 1f)
    }

    @Test
    fun stretchingTextUpOrDownKeepsItsLineBreaks() {
        val e = editor()
        val t = e.addText(0f, 0f, "abcd", 20f, 500f)!!
        e.select(setOf(t.id))
        e.beginTransform()
        e.resizeTo(Handle.Bottom, 0f, t.height)
        val r = e.elements.single() as TextBox
        assertEquals(40f, r.fontSize, 0.01f)
        assertEquals(t.width * 2f, r.width, 0.01f)
        assertEquals(t.height * 2f, r.height, 0.01f) // still one line
        assertTrue(r.autoWidth)
    }

    @Test
    fun sideResizeStretchesOneEdgeAndNeverFlips() {
        val from = Box(0f, 0f, 100f, 50f)
        assertEquals(Box(0f, 0f, 150f, 50f), CanvasEditor.resizedBox(from, Handle.Right, 50f, 99f))
        val squashed = CanvasEditor.resizedBox(from, Handle.Left, 500f, 0f)
        assertEquals(CanvasEditor.MIN_SIZE, squashed.width)
    }

    @Test
    fun resizingAStrokeScalesItsPoints() {
        val e = editor()
        val s = e.addStroke(line(0f, 0f, 100f, 100f), 2f)!!
        e.select(setOf(s.id))
        val box = e.beginTransform()!!
        e.resizeTo(Handle.BottomRight, box.width, box.height)
        e.endTransform()
        val r = e.elements.single() as Stroke
        assertEquals(box.left, r.bounds.left, 0.5f)
        assertEquals(box.right + box.width, r.bounds.right, 2f)
        assertTrue(r.width > 2f)
    }

    @Test
    fun resizingTextScalesTheFont() {
        val e = editor()
        val t = e.addText(0f, 0f, "abcd", 20f, 500f)!!
        e.select(setOf(t.id))
        e.beginTransform()
        e.resizeTo(Handle.BottomRight, t.width, t.height)
        val r = e.elements.single() as TextBox
        assertEquals(40f, r.fontSize, 0.01f)
        assertEquals(50f, r.height, 0.01f) // remeasured
    }

    @Test
    fun eraserSplitsAStrokeAndLeavesTextAlone() {
        val e = editor()
        e.addStroke(line(0f, 0f, 100f, 0f), 2f)
        e.addText(40f, -5f, "text", 10f, 500f)
        e.checkpoint()
        assertTrue(e.erase(50f, 0f, 5f))
        val strokes = e.elements.filterIsInstance<Stroke>()
        assertEquals(2, strokes.size)
        assertTrue(strokes.all { s -> s.distanceTo(50f, 0f) > 5f })
        assertEquals(1, e.elements.filterIsInstance<TextBox>().size)
        e.undo()
        assertEquals(1, e.elements.filterIsInstance<Stroke>().size)
    }

    @Test
    fun erasingNothingLeavesNoUndoStep() {
        val e = editor()
        e.addStroke(line(0f, 0f, 100f, 0f), 2f)
        e.checkpoint()
        assertFalse(e.erase(50f, 80f, 5f))
        assertTrue(e.discardEmptyCheckpoint())
        e.undo()
        assertTrue(e.elements.isEmpty())
    }

    @Test
    fun deleteSelectionCanBeUndone() {
        val e = editor()
        val a = e.addStroke(line(0f, 0f, 100f, 0f), 2f)!!
        e.addStroke(line(0f, 50f, 100f, 50f), 2f)
        e.select(setOf(a.id))
        e.deleteSelection()
        assertEquals(1, e.elements.size)
        assertTrue(e.selection.isEmpty())
        e.undo()
        assertEquals(2, e.elements.size)
    }

    @Test
    fun canvasesSurviveASaveAndLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val doc = CanvasDoc(
            "n1",
            listOf(
                Stroke("s", line(0f, 0f, 1f, 1f), 3f),
                TextBox("t", 1f, 2f, 30f, 12f, 10f, "hi\nthere", autoWidth = false),
                ImageBox("i", 0f, 0f, 40f, 30f, "a.jpg"),
            ),
            viewX = 5f, viewY = 6f, viewScale = 2f,
            name = "Plans",
        )
        val back = json.decodeFromString<CanvasDoc>(json.encodeToString(CanvasDoc.serializer(), doc))
        assertEquals(doc, back)
    }

    @Test
    fun titleComesFromTheTopmostText() {
        assertEquals("Empty canvas", canvasTitle(emptyList()))
        assertEquals("Sketch", canvasTitle(listOf(Stroke("s", line(0f, 0f, 1f, 1f), 1f))))
        val els = listOf(
            TextBox("b", 0f, 100f, 10f, 10f, 10f, "Lower"),
            TextBox("a", 0f, 10f, 10f, 10f, 10f, "\nGroceries\nmilk"),
        )
        assertEquals("Groceries", canvasTitle(els))
    }

    @Test
    fun aTypedNameWinsOverTheContents() {
        val els = listOf(TextBox("a", 0f, 0f, 10f, 10f, 10f, "Groceries"))
        assertEquals("Groceries", CanvasDoc("n", els).title)
        assertEquals("Trip", CanvasDoc("n", els, name = "Trip").title)
        assertEquals("Groceries", CanvasDoc("n", els, name = "  ").title)
    }

    // ---- redo ----

    @Test
    fun redoStepsForwardAgain() {
        val e = editor()
        e.addStroke(line(0f, 0f, 10f, 0f), 2f)
        e.addStroke(line(0f, 10f, 10f, 10f), 2f)
        assertFalse(e.canRedo)
        e.undo(); e.undo()
        assertEquals(0, e.elements.size)
        assertTrue(e.redo())
        assertEquals(1, e.elements.size)
        assertTrue(e.redo())
        assertEquals(2, e.elements.size)
        assertFalse(e.redo())
        e.undo()
        assertEquals(1, e.elements.size)
    }

    @Test
    fun aNewEditDropsTheRedoSteps() {
        val e = editor()
        e.addStroke(line(0f, 0f, 10f, 0f), 2f)
        e.undo()
        assertTrue(e.canRedo)
        e.addText(0f, 0f, "hi", 10f, 100f)
        assertFalse(e.canRedo)
        // undoing the new edit must not bring the old redo step back
        e.undo()
        assertEquals(0, e.elements.size)
        assertTrue(e.redo())
        assertTrue(e.elements.single() is TextBox)
    }

    @Test
    fun aTapThatChangesNothingKeepsRedo() {
        val e = editor()
        e.addStroke(line(0f, 0f, 10f, 0f), 2f)
        e.addStroke(line(0f, 10f, 10f, 10f), 2f)
        e.undo()
        e.select(setOf(e.elements.single().id))
        e.beginTransform()
        e.endTransform()
        e.discardEmptyCheckpoint()
        assertTrue(e.redo())
        assertEquals(2, e.elements.size)
    }

    // ---- shapes ----

    private fun shape(kind: ShapeKind, vararg p: Float, filled: Boolean = false) =
        Shape(CanvasEditor.newId(), kind, p.toList(), 2f, filled = filled)

    @Test
    fun outlinedShapesAreHitOnTheirEdgeFilledOnesAnywhere() {
        val hollow = shape(ShapeKind.Rectangle, 0f, 0f, 100f, 100f)
        assertTrue(hollow.hits(0f, 50f, 2f))
        assertFalse(hollow.hits(50f, 50f, 2f))
        val solid = shape(ShapeKind.Oval, 0f, 0f, 100f, 100f, filled = true)
        assertTrue(solid.hits(50f, 50f, 2f))
        assertFalse(solid.hits(3f, 3f, 1f)) // outside the circle, inside its box
    }

    @Test
    fun outlinedBoxShapesArePickedFromInsideButThingsInThemComeFirst() {
        val e = editor()
        val big = e.addShape(shape(ShapeKind.Rectangle, 0f, 0f, 200f, 200f))!!
        val small = e.addShape(shape(ShapeKind.Oval, 50f, 50f, 150f, 150f))!!
        e.addShape(shape(ShapeKind.Line, 0f, 0f, 200f, 200f)) // a line has no inside
        assertEquals(big.id, e.hitTest(20f, 180f, 2f)?.id) // inside the box only
        assertEquals(small.id, e.hitTest(100f, 60f, 2f)?.id) // inside both: the smaller one
        assertNull(e.hitTest(300f, 100f, 2f))
        // a stroke inside the box is still picked by its line
        val s = e.addStroke(line(20f, 30f, 40f, 30f), 4f)!!
        assertEquals(s.id, e.hitTest(30f, 30f, 2f)?.id)
    }

    @Test
    fun freeformPolygonsHaveAnInsideAndSurviveASaveAndLoad() {
        val e = editor()
        // a triangle with its point at the bottom left
        val hollow = e.addShape(shape(ShapeKind.Freeform, 0f, 0f, 100f, 0f, 0f, 100f))!!
        assertTrue(hollow.hits(50f, 0f, 2f)) // on a side
        assertTrue(hollow.hits(50f, 50f, 2f)) // on the closing side, back to the start
        assertFalse(hollow.hits(20f, 20f, 2f))
        assertEquals(hollow.id, e.hitTest(20f, 20f, 2f)?.id) // picked from inside, like a box
        assertNull(e.hitTest(80f, 80f, 2f)) // inside its box but outside the triangle
        val solid = shape(ShapeKind.Freeform, 0f, 0f, 100f, 0f, 0f, 100f, filled = true)
        assertTrue(solid.hits(20f, 20f, 1f))
        assertFalse(solid.hits(80f, 80f, 1f))
        val json = Json { ignoreUnknownKeys = true }
        val doc = CanvasDoc("n1", listOf(solid))
        assertEquals(doc, json.decodeFromString<CanvasDoc>(json.encodeToString(CanvasDoc.serializer(), doc)))
    }

    @Test
    fun polygonFillsItsBox() {
        val pts = Shape.polygonPoints(Box(0f, 0f, 60f, 40f), 3)
        val b = boundsOf(pts)
        assertEquals(0f, b.left, 0.01f); assertEquals(60f, b.right, 0.01f)
        assertEquals(0f, b.top, 0.01f); assertEquals(40f, b.bottom, 0.01f)
        assertEquals(6, pts.size)
        // one corner points straight up
        assertEquals(30f, pts[0], 0.01f); assertEquals(0f, pts[1], 0.01f)
    }

    @Test
    fun arrowHeadPointsAlongTheEndOfTheCurve() {
        val a = shape(ShapeKind.Arrow, 0f, 100f, 0f, 50f, 0f, 0f, 50f, 0f, 100f, 0f)
        val head = a.arrowHead()!!
        assertEquals(100f, head[0]); assertEquals(0f, head[1])
        // the two back corners sit to the left of the tip, either side of the line
        assertTrue(head[2] < 100f && head[4] < 100f)
        assertTrue(head[3] * head[5] < 0f)
        assertTrue(a.bounds.right >= 100f)
    }

    @Test
    fun shapesMoveResizeAndUndoLikeEverythingElse() {
        val e = editor()
        val s = e.addShape(shape(ShapeKind.Line, 0f, 0f, 10f, 10f))!!
        e.select(setOf(s.id))
        e.beginTransform()
        e.moveTo(5f, 5f)
        e.endTransform()
        assertEquals(listOf(5f, 5f, 15f, 15f), (e.elements.single() as Shape).points)
        e.undo()
        assertEquals(listOf(0f, 0f, 10f, 10f), (e.elements.single() as Shape).points)
        e.undo()
        assertTrue(e.elements.isEmpty())
    }

    @Test
    fun theEraserLeavesShapesAlone() {
        val e = editor()
        e.addShape(shape(ShapeKind.Rectangle, 0f, 0f, 100f, 100f))
        assertFalse(e.erase(0f, 50f, 10f))
    }

    @Test
    fun shapesSurviveASaveAndLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val doc = CanvasDoc("n1", listOf(Shape("s", ShapeKind.Polygon, listOf(0f, 0f, 9f, 9f), 3f, filled = true, sides = 7)))
        val back = json.decodeFromString<CanvasDoc>(json.encodeToString(CanvasDoc.serializer(), doc))
        assertEquals(doc, back)
    }

    // ---- lasso ----

    /** An L-shaped lasso: the square 0..100 with its top-right quarter cut away. */
    private val lShape = Area.lasso(listOf(0f, 0f, 50f, 0f, 50f, 50f, 100f, 50f, 100f, 100f, 0f, 100f))!!

    @Test
    fun lassoFollowsItsOwnOutline() {
        assertTrue(lShape.contains(25f, 25f))
        assertTrue(lShape.contains(75f, 75f))
        assertFalse(lShape.contains(75f, 25f))
        assertTrue(lShape.containsBox(Box(10f, 60f, 90f, 90f)))
        // all four corners are inside, but the notch cuts through the middle of it
        assertFalse(lShape.containsBox(Box(10f, 10f, 90f, 90f)))
    }

    @Test
    fun lassoSelectsAndCutsStrokes() {
        val e = editor()
        val text = e.addText(60f, 10f, "x", 10f, 100f)!! // in the notch: left out
        val stroke = e.addStroke(line(10f, 25f, 90f, 25f), 2f)!! // runs out into the notch
        e.selectIn(lShape)
        assertEquals(setOf(stroke.id), e.selection)
        assertTrue(text.id !in e.selection)
        val picked = e.selectedElements.single() as Stroke
        assertTrue(picked.points.last() <= 51f || picked.points[picked.points.size - 2] <= 51f)
        assertTrue(Area.lasso(listOf(0f, 0f, 1f, 1f)) == null)
    }

    // ---- duplicate ----

    @Test
    fun duplicateAddsMovedCopiesAndSelectsThem() {
        val e = editor()
        val t = e.addText(0f, 0f, "hi", 10f, 100f)!!
        e.select(setOf(t.id))
        val copies = e.duplicateSelection(20f, 30f)
        assertEquals(2, e.elements.size)
        val c = copies.single() as TextBox
        assertTrue(c.id != t.id)
        assertEquals(20f, c.x); assertEquals(30f, c.y)
        assertEquals(setOf(c.id), e.selection)
        e.undo()
        assertEquals(listOf<Element>(t), e.elements)
    }

    @Test
    fun duplicatingAPartlySelectedStrokeCopiesOnlyThatPart() {
        val e = editor()
        val s = e.addStroke(line(0f, 0f, 100f, 0f), 2f)!!
        e.selectIn(rect(-10f, -10f, 50f, 10f))
        val part = e.selectedElements.single() as Stroke
        assertTrue(part.bounds.right <= 52f)
        assertEquals(1, e.elements.size) // nothing is cut until it's used
        val copy = e.duplicateSelection(0f, 20f).single() as Stroke
        assertTrue(copy.bounds.right <= 52f)
        // the original stays whole
        assertEquals(listOf(s, copy), e.elements)
    }

    @Test
    fun aDuplicateOfATurnedGroupKeepsItsTurnedFrame() {
        val e = editor()
        val a = e.addStroke(line(0f, 0f, 100f, 0f), 2f)!!
        e.select(setOf(a.id))
        e.beginTransform(); e.rotateTo(30f); e.endTransform()
        e.duplicateSelection(10f, 10f)
        assertEquals(30f, e.selectionAngle)
    }

    @Test
    fun contentBoundsCoverEverything() {
        val e = editor()
        assertNull(e.contentBounds())
        e.addText(0f, 0f, "hi", 10f, 100f)
        e.addShape(shape(ShapeKind.Rectangle, 200f, 300f, 250f, 400f))
        val b = e.contentBounds()!!
        assertEquals(0f, b.left); assertEquals(0f, b.top)
        assertTrue(b.right >= 250f && b.bottom >= 400f)
    }

    // ---- rotation ----

    @Test
    fun rotatingAQuarterTurnAboutTheCentre() {
        val e = editor()
        val s = e.addStroke(line(0f, 0f, 100f, 0f), 2f)!!
        e.select(setOf(s.id))
        e.beginTransform()
        e.rotateTo(90f)
        e.endTransform()
        val p = (e.elements.single() as Stroke).points
        // a flat line through (50, 0) stands up through the same centre
        assertEquals(50f, p.first(), 0.01f); assertEquals(-50f, p[1], 0.01f)
        assertEquals(50f, p[p.size - 2], 0.01f); assertEquals(50f, p.last(), 0.01f)
        e.undo()
        assertEquals(line(0f, 0f, 100f, 0f), (e.elements.single() as Stroke).points.let { listOf(it[0], it[1], it[it.size - 2], it.last()) })
    }

    @Test
    fun rotatedTextKeepsItsSizeAndIsHitWhereItIsDrawn() {
        val t = TextBox("t", 0f, 0f, 100f, 20f, 16f, "hello").rotated(0f, 0f, 90f) as TextBox
        assertEquals(90f, t.rotation)
        assertEquals(100f, t.width)
        // turned clockwise about its top-left corner, it now hangs down and to the left
        assertTrue(t.covers(-10f, 50f, 0f))
        assertFalse(t.covers(50f, 10f, 0f))
        val b = t.bounds
        assertEquals(-20f, b.left, 0.01f); assertEquals(100f, b.bottom, 0.01f)
    }

    @Test
    fun fourQuarterTurnsComeBackExactly() {
        var s: Element = Shape("s", ShapeKind.Rectangle, listOf(0f, 0f, 40f, 20f), 2f)
        repeat(4) { s = s.rotated(100f, 100f, 90f) }
        s as Shape
        assertEquals(0f, s.rotation)
        assertEquals(0f, s.box.left, 0.01f); assertEquals(40f, s.box.right, 0.01f)
    }

    @Test
    fun rotatedShapesFollowTheirTurnedOutline() {
        val s = Shape("s", ShapeKind.Rectangle, listOf(0f, 0f, 100f, 10f), 2f, filled = true, rotation = 90f)
        // standing on end about its centre (50, 5)
        assertTrue(s.hits(50f, 40f, 0f))
        assertFalse(s.hits(90f, 5f, 0f))
        assertEquals(45f - 1f, s.bounds.left, 0.01f)
    }

    @Test
    fun resizingRotatedThingsKeepsTheirProportions() {
        val t = TextBox("t", 0f, 0f, 100f, 20f, 16f, "hello", rotation = 30f)
        val r = t.transformed(t.bounds, Box(t.bounds.left, t.bounds.top, t.bounds.left + t.bounds.width * 2, t.bounds.top + t.bounds.height * 2)) as TextBox
        assertEquals(200f, r.width, 0.01f); assertEquals(40f, r.height, 0.01f); assertEquals(32f, r.fontSize, 0.01f)
        assertEquals(30f, r.rotation)
    }

    @Test
    fun rotationSurvivesASaveAndLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val doc = CanvasDoc("n", listOf(TextBox("t", 1f, 2f, 3f, 4f, 5f, "x", rotation = 12f), ImageBox("i", 0f, 0f, 1f, 1f, "a.jpg", rotation = -45f)))
        assertEquals(doc, json.decodeFromString<CanvasDoc>(json.encodeToString(CanvasDoc.serializer(), doc)))
        // older canvases have no rotation and load upright
        val old = json.decodeFromString<CanvasDoc>("""{"id":"n","elements":[{"type":"text","id":"t","x":0,"y":0,"width":1,"height":1,"fontSize":1,"text":"x"}]}""")
        assertEquals(0f, (old.elements.single() as TextBox).rotation)
    }

    // ---- forgiving lasso ----

    @Test
    fun lassoTakesTextThatsMostlyInside() {
        val e = editor()
        val t = e.addText(0f, 0f, "hello", 20f, 500f)!! // 50 x 25
        // a snug loop that clips the box's corners
        val loop = (0 until 40).flatMap { k ->
            val a = k * 2 * Math.PI / 40
            listOf(25f + 33f * kotlin.math.cos(a).toFloat(), 12.5f + 17f * kotlin.math.sin(a).toFloat())
        }
        e.selectIn(Area.lasso(loop)!!)
        assertEquals(setOf(t.id), e.selection)
        // the same snug oval as a marquee still wants the whole box
        e.selectIn(Area(Box(-8f, -4.5f, 58f, 29.5f), oval = true))
        assertTrue(e.selection.isEmpty())
    }

    // ---- turned selection frames ----

    @Test
    fun theFrameTurnsWithATurnedItemAndStaysUprightForMixedGroups() {
        val e = editor()
        val t = e.addText(0f, 0f, "abcd", 20f, 500f)!! // 40 x 25
        val s = e.addStroke(line(200f, 0f, 300f, 0f), 2f)!!
        e.select(setOf(t.id))
        e.beginTransform(); e.rotateTo(30f); e.endTransform()
        assertEquals(30f, e.selectionAngle)
        e.clearSelection()
        e.select(setOf(t.id))
        val f = e.selectionFrame()!!
        assertEquals(30f, f.angle)
        assertEquals(40f, f.local.width, 0.01f); assertEquals(25f, f.local.height, 0.01f)
        // with a stroke that wasn't turned with it, the frame is upright
        e.select(setOf(t.id, s.id))
        assertEquals(0f, e.selectionFrame()!!.angle)
    }

    @Test
    fun aGroupTurnedTogetherKeepsATurnedFrameWhileSelected() {
        val e = editor()
        val a = e.addStroke(line(0f, 0f, 100f, 0f), 2f)!!
        val b = e.addStroke(line(0f, 50f, 100f, 50f), 2f)!!
        e.select(setOf(a.id, b.id))
        e.beginTransform(); e.rotateTo(45f); e.endTransform()
        val f = e.selectionFrame()!!
        assertEquals(45f, f.angle)
        assertEquals(102f, f.local.width, 0.1f) // still 100 long (plus the line's width) along its own axis
        // moving it keeps the turn
        e.beginTransform(); e.moveTo(10f, 10f); e.endTransform()
        assertEquals(45f, e.selectionAngle)
    }

    @Test
    fun resizingATurnedItemWorksAlongItsOwnSides() {
        val e = editor()
        val img = ImageBox("i", 0f, 0f, 100f, 50f, "a.jpg", rotation = 90f)
        e.replaceAll(listOf(img))
        e.select(setOf("i"))
        val box = e.beginTransform()!!
        assertEquals(100f, box.width, 0.01f)
        e.resizeTo(Handle.Right, 50f, 0f) // stretch along its own width only
        e.endTransform()
        val r = e.elements.single() as ImageBox
        assertEquals(150f, r.width, 0.01f); assertEquals(50f, r.height, 0.01f)
        assertEquals(90f, r.rotation)
        // its top-left corner (the pivot of its turn) stays put
        assertEquals(0f, r.x, 0.01f); assertEquals(0f, r.y, 0.01f)
    }

    // ---- front and back ----

    @Test
    fun bringingToFrontAndSendingToBackRestacks() {
        val e = editor()
        val a = e.addText(0f, 0f, "a", 10f, 100f)!!
        val b = e.addText(0f, 0f, "b", 10f, 100f)!!
        val c = e.addText(0f, 0f, "c", 10f, 100f)!!
        e.select(setOf(a.id, b.id))
        assertTrue(e.bringToFront())
        assertEquals(listOf(c.id, a.id, b.id), e.elements.map { it.id }) // a and b keep their order
        assertFalse(e.bringToFront()) // already there: no extra undo step
        assertTrue(e.sendToBack())
        assertEquals(listOf(a.id, b.id, c.id), e.elements.map { it.id })
        assertEquals(setOf(a.id, b.id), e.selection)
        e.undo()
        assertEquals(listOf(c.id, a.id, b.id), e.elements.map { it.id })
    }

    @Test
    fun aPartlySelectedStrokeSendsOnlyItsSelectedPartToTheBack() {
        val e = editor()
        e.addText(0f, 0f, "a", 10f, 100f)
        e.addStroke(line(0f, 0f, 100f, 0f), 2f)
        e.selectIn(rect(20f, -10f, 50f, 10f)) // the middle of the stroke, missing the text
        assertTrue(e.sendToBack())
        assertEquals(4, e.elements.size) // the stroke was cut in three
        val back = e.elements.first() as Stroke
        assertTrue(back.bounds.left >= 18f && back.bounds.right <= 52f)
    }

    // ---- groups and pasting ----

    @Test
    fun groupedThingsAreSelectedTogether() {
        val e = editor()
        val a = e.addText(0f, 0f, "a", 10f, 100f)!!
        val b = e.addStroke(line(200f, 0f, 300f, 0f), 2f)!!
        val c = e.addText(0f, 200f, "c", 10f, 100f)!!
        e.select(setOf(a.id))
        assertFalse(e.canGroup) // just one thing
        e.select(setOf(a.id, b.id))
        assertTrue(e.canGroup); assertFalse(e.canUngroup)
        assertTrue(e.groupSelection())
        assertFalse(e.canGroup) // already one group
        assertTrue(e.canUngroup)
        e.select(setOf(b.id))
        assertEquals(setOf(a.id, b.id), e.selection)
        e.select(setOf(c.id))
        assertEquals(setOf(c.id), e.selection)
        // a marquee catching part of the group takes all of it, and the stroke whole
        e.selectIn(rect(-10f, -10f, 250f, 50f))
        assertEquals(setOf(a.id, b.id), e.selection)
        e.beginTransform(); e.moveTo(5f, 0f); e.endTransform()
        assertEquals(2 + 1, e.elements.size) // the stroke wasn't cut
        // undo takes the move, then the group away
        e.undo(); e.undo()
        e.select(setOf(b.id))
        assertEquals(setOf(b.id), e.selection)
    }

    @Test
    fun groupingGroupsMergesThemAndUngroupingBreaksThemUp() {
        val e = editor()
        val ids = (0 until 4).map { e.addText(it * 50f, 0f, "x", 10f, 100f)!!.id }
        e.select(setOf(ids[0], ids[1])); e.groupSelection()
        e.select(setOf(ids[2], ids[3])); e.groupSelection()
        e.select(setOf(ids[0], ids[2]))
        assertEquals(ids.toSet(), e.selection)
        assertTrue(e.canGroup) // two groups: can become one
        e.groupSelection()
        assertEquals(1, e.elements.map { it.group }.toSet().size)
        assertTrue(e.ungroupSelection())
        assertEquals(ids.toSet(), e.selection) // still selected
        assertTrue(e.elements.all { it.group == null })
        e.select(setOf(ids[1]))
        assertEquals(setOf(ids[1]), e.selection)
    }

    @Test
    fun pastedGroupsBecomeNewGroups() {
        val e = editor()
        val a = e.addText(0f, 0f, "a", 10f, 100f)!!
        val b = e.addText(50f, 0f, "b", 10f, 100f)!!
        e.select(setOf(a.id, b.id)); e.groupSelection()
        val copies = e.paste(e.selectedElements, 0f, 100f)
        assertEquals(2, copies.size)
        val g = copies.first().group
        assertTrue(g != null && copies.all { it.group == g })
        assertTrue(g != e.elements.first { it.id == a.id }.group)
        e.select(setOf(a.id))
        assertEquals(setOf(a.id, b.id), e.selection) // the originals didn't join the copies
        // a duplicate is a new group too
        val dup = e.duplicateSelection(10f, 10f)
        assertTrue(dup.all { it.group != null && it.group != e.elements.first { x -> x.id == a.id }.group })
    }

    @Test
    fun groupsSurviveSavingAndOldCanvasesHaveNone() {
        val json = Json { ignoreUnknownKeys = true }
        val e = editor()
        val a = e.addText(0f, 0f, "a", 10f, 100f)!!
        e.addStroke(line(0f, 0f, 10f, 0f), 2f)
        e.select(e.elements.map { it.id }.toSet()); e.groupSelection()
        val doc = CanvasDoc("d", e.elements)
        val back = json.decodeFromString(CanvasDoc.serializer(), json.encodeToString(CanvasDoc.serializer(), doc))
        assertEquals(doc.elements, back.elements)
        // a canvas saved before groups existed doesn't write the field at all
        val plain = json.encodeToString(CanvasDoc.serializer(), CanvasDoc("d", listOf(a)))
        assertFalse("group" in plain)
    }
}
