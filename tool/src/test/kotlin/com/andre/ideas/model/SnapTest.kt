package com.andre.ideas.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SnapTest {
    private val other = Box(0f, 0f, 100f, 50f)

    @Test
    fun aLeftSideNearAnotherLeftSideLinesUp() {
        val s = snapMove(Box(4f, 80f, 64f, 120f), listOf(other), threshold = 8f, reach = 200f)
        assertEquals(-4f, s.dx, 0.001f)
        assertEquals(0f, s.dy, 0.001f)
        assertEquals(listOf(Guide(0f, 0f, 0f, 120f)), s.guides)
    }

    @Test
    fun aRightSideCanLineUpWithALeftSide() {
        // moving box's right side (95) is 5 from the other's right (100) and 95 from its left
        val s = snapMove(Box(35f, 80f, 95f, 120f), listOf(other), 8f, 200f)
        assertEquals(5f, s.dx, 0.001f)
    }

    @Test
    fun topsAndBottomsSnapToo() {
        // beside the other box, its top 3 below the other's top
        val s = snapMove(Box(120f, 3f, 160f, 30f), listOf(other), 8f, 200f)
        assertEquals(0f, s.dx, 0.001f)
        assertEquals(-3f, s.dy, 0.001f)
        assertEquals(listOf(Guide(0f, 0f, 160f, 0f)), s.guides)
    }

    @Test
    fun theNearestSideWins() {
        val near = Box(0f, 0f, 102f, 10f)
        val s = snapMove(Box(105f, 40f, 150f, 60f), listOf(other, near), 8f, 200f)
        assertEquals(-3f, s.dx, 0.001f)
    }

    @Test
    fun nothingHappensWhenNoSideIsClose() {
        val s = snapMove(Box(20f, 80f, 60f, 120f), listOf(other), 8f, 200f)
        assertEquals(0f, s.dx, 0.001f)
        assertEquals(0f, s.dy, 0.001f)
        assertTrue(s.guides.isEmpty())
    }

    @Test
    fun farAwayThingsDontPull() {
        val s = snapMove(Box(2f, 1000f, 60f, 1040f), listOf(other), 8f, reach = 200f)
        assertEquals(0f, s.dx, 0.001f)
    }

    @Test
    fun centresLineUp() {
        // a narrow box under the other, its centre 4 right of the other's centre (50)
        val s = snapMove(Box(34f, 80f, 74f, 120f), listOf(other), 8f, 200f)
        assertEquals(-4f, s.dx, 0.001f)
        assertEquals(listOf(Guide(50f, 0f, 50f, 120f)), s.guides)
    }

    @Test
    fun onlyTheNearestThingOnEachSidePulls() {
        // a title above a block of text, with a wider box further below the text
        val text = Box(0f, 100f, 200f, 300f)
        val below = Box(-30f, 340f, 230f, 400f)
        // the title's left side (-27) is 3 from the far box's left but 27 from the text's
        val s = snapMove(Box(-27f, 40f, 100f, 80f), listOf(text, below), 8f, 500f)
        assertEquals(0f, s.dx, 0.001f)
        // with the far box alone, it would have snapped
        assertEquals(-3f, snapMove(Box(-27f, 40f, 100f, 80f), listOf(below), 8f, 500f).dx, 0.001f)
    }

    @Test
    fun thingsSideBySideOnTheSameSideBothCount() {
        val a = Box(0f, 0f, 50f, 50f)
        val b = Box(60f, 2f, 120f, 50f)
        // under both, its right side 3 left of b's right side; b is 2 further away than a
        val s = snapMove(Box(10f, 60f, 117f, 90f), listOf(a, b), 8f, 200f)
        assertEquals(3f, s.dx, 0.001f)
    }

    @Test
    fun movingASelectionSnapsItAndEndingTheMoveClearsTheGuides() {
        val ed = CanvasEditor(measure = { text, fontSize, _ -> text.length * fontSize / 2f to fontSize * 1.25f })
        val a = ed.addStroke(listOf(0f, 0f, 100f, 0f), 4f)!!
        val b = ed.addStroke(listOf(5f, 50f, 105f, 50f), 4f)!!
        ed.select(setOf(b.id))
        ed.beginTransform()
        ed.moveTo(1f, 0f, snap = 8f, reach = 200f)
        assertEquals(a.bounds.left, ed.elements.first { it.id == b.id }.bounds.left, 0.001f)
        assertTrue(ed.snapGuides.isNotEmpty())
        ed.moveTo(30f, 0f, snap = 8f, reach = 200f)
        assertEquals(b.bounds.left + 30f, ed.elements.first { it.id == b.id }.bounds.left, 0.001f)
        assertTrue(ed.snapGuides.isEmpty())
        ed.endTransform()
    }
}
