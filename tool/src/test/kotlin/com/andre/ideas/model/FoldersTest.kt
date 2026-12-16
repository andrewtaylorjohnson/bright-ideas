package com.andre.ideas.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FoldersTest {
    private fun f(id: String, parent: String? = null, name: String = id, at: Long = 0) = Folder(id, name, parent, 0, at)

    @Test
    fun missingParentMeansLoose() {
        val out = Folders.tidy(listOf(f("a", "gone"), f("b", "a")))
        assertNull(out.first { it.id == "a" }.parent)
        assertEquals("a", out.first { it.id == "b" }.parent)
    }

    @Test
    fun aLoopIsBrokenAtTheLowestId() {
        val out = Folders.tidy(listOf(f("b", "a"), f("a", "b"), f("c", "b")))
        assertNull(out.first { it.id == "a" }.parent)
        assertEquals("a", out.first { it.id == "b" }.parent)
        assertEquals("b", out.first { it.id == "c" }.parent)
    }

    @Test
    fun subtreeAndPath() {
        val all = listOf(f("a"), f("b", "a"), f("c", "b"), f("d"))
        assertEquals(setOf("a", "b", "c"), Folders.subtree(all, listOf("a")))
        assertEquals(listOf("a", "b", "c"), Folders.pathTo(all, "c").map { it.id })
        assertEquals(emptyList(), Folders.pathTo(all, null))
    }

    @Test
    fun aFolderCantGoInsideItself() {
        val all = listOf(f("a"), f("b", "a"), f("d"))
        assertFalse(Folders.canMoveInto(all, listOf("a"), "b"))
        assertFalse(Folders.canMoveInto(all, listOf("a"), "a"))
        assertTrue(Folders.canMoveInto(all, listOf("a"), "d"))
        assertTrue(Folders.canMoveInto(all, listOf("b"), null))
        val moved = Folders.move(all, listOf("a", "d"), "b", now = 5)
        assertNull(moved.first { it.id == "a" }.parent) // would be inside itself: stays
        assertEquals("b", moved.first { it.id == "d" }.parent)
        assertEquals(5, moved.first { it.id == "d" }.modifiedAt)
    }

    @Test
    fun aCanvasInAMissingFolderIsLoose() {
        val all = listOf(f("a"))
        assertEquals("a", Folders.placeOf("a", all))
        assertNull(Folders.placeOf("gone", all))
        assertNull(Folders.placeOf(null, all))
    }

    @Test
    fun childrenAreByNameAndDescribeCounts() {
        val all = listOf(f("1", name = "zebra"), f("2", name = "Apple"), f("3", "1", name = "inner"))
        assertEquals(listOf("Apple", "zebra"), Folders.children(all, null).map { it.name })
        assertEquals("Empty", Folders.describe(0, 0))
        assertEquals("1 folder, 2 canvases", Folders.describe(1, 2))
        assertEquals("1 canvas", Folders.describe(0, 1))
    }

    @Test
    fun mergeTakesEachSidesChanges() {
        val base = listOf(f("a", name = "A"), f("b", name = "B"), f("c"))
        val phone = listOf(f("a", name = "A2", at = 10), f("b", name = "B"), f("p")) // renamed a, deleted c, new p
        val desk = listOf(f("a", name = "A"), f("b", "a", name = "B", at = 20), f("c"), f("d")) // moved b, new d
        val out = Folders.merge(base, phone, desk).associateBy { it.id }
        assertEquals(setOf("a", "b", "d", "p"), out.keys)
        assertEquals("A2", out.getValue("a").name)
        assertEquals("a", out.getValue("b").parent)
    }

    @Test
    fun mergeConflictGoesToTheLaterChangeAndEditsBeatDeletes() {
        val base = listOf(f("a", name = "A"), f("b", name = "B"))
        val phone = listOf(f("a", name = "phone", at = 30)) // deleted b
        val desk = listOf(f("a", name = "desk", at = 20), f("b", name = "B2", at = 5))
        val out = Folders.merge(base, phone, desk).associateBy { it.id }
        assertEquals("phone", out.getValue("a").name)
        assertEquals("B2", out.getValue("b").name)
    }

    @Test
    fun aFolderStillInUseComesBackWithItsParents() {
        val base = listOf(f("a"), f("b", "a"))
        val out = Folders.merge(base, phone = emptyList(), desk = base, keep = setOf("b"))
        assertEquals(setOf("a", "b"), out.map { it.id }.toSet())
    }

    @Test
    fun movesOnBothSidesThatMakeALoopEndUpTidy() {
        val base = listOf(f("a"), f("b"))
        val phone = listOf(f("a", "b", at = 1), f("b"))
        val desk = listOf(f("a"), f("b", "a", at = 2))
        val out = Folders.merge(base, phone, desk).associateBy { it.id }
        assertNull(out.getValue("a").parent)
        assertEquals("a", out.getValue("b").parent)
    }
}
