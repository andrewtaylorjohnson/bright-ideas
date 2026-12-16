package com.andre.ideas.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListsTest {
    /** Types [typed] at the cursor (the end of [before]) and tidies it like the keyboard does. */
    private fun type(before: String, typed: String, cursor: Int = before.length): Pair<String, Int> {
        val now = before.substring(0, cursor) + typed + before.substring(cursor)
        return continueList(before, now, cursor + typed.length) ?: (now to cursor + typed.length)
    }

    private fun backspace(before: String, cursor: Int = before.length): Pair<String, Int> {
        val now = before.removeRange(cursor - 1, cursor)
        return continueList(before, now, cursor - 1) ?: (now to cursor - 1)
    }

    @Test fun returnStartsANewItemOfTheSameKind() {
        assertEquals("${UNCHECKED}milk\n$UNCHECKED" to 9, type("${UNCHECKED}milk", "\n"))
        assertEquals("${BULLET}milk\n$BULLET" to 9, type("${BULLET}milk", "\n"))
        // a ticked item's next one starts unticked
        assertEquals("${CHECKED}milk\n$UNCHECKED" to 9, type("${CHECKED}milk", "\n"))
    }

    @Test fun returnInsideAnItemSplitsIt() {
        val (text, cursor) = type("${UNCHECKED}eggs ham", "\n", cursor = 6)
        assertEquals("${UNCHECKED}eggs\n$UNCHECKED ham", text)
        assertEquals(9, cursor)
    }

    @Test fun returnOnAnEmptyItemEndsTheList() {
        val (text, cursor) = type("${UNCHECKED}milk\n$UNCHECKED", "\n")
        assertEquals("${UNCHECKED}milk\n", text)
        assertEquals(7, cursor)
    }

    @Test fun returnAtTheEndOfTheLastItemCarriesOn() {
        // the list was ended, then the cursor went back to the end of "milk"
        val (text, cursor) = type("${UNCHECKED}milk\nnotes", "\n", cursor = 6)
        assertEquals("${UNCHECKED}milk\n$UNCHECKED\nnotes", text)
        assertEquals(9, cursor)
    }

    @Test fun returnOnAPlainLineIsJustANewLine() {
        assertEquals("hello\n" to 6, type("hello", "\n"))
    }

    @Test fun backspaceAtTheStartOfAnItemRemovesItsMarker() {
        val (text, cursor) = backspace("${UNCHECKED}a\n${UNCHECKED}milk", cursor = 6)
        assertEquals("${UNCHECKED}a\nmilk", text)
        assertEquals(4, cursor)
    }

    @Test fun theCursorStaysOutOfMarkers() {
        assertEquals("${BULLET}hi" to 2, continueList("${BULLET}hi", "${BULLET}hi", 0))
        assertNull(continueList("${BULLET}hi", "${BULLET}hi", 3))
    }

    @Test fun tidyDropsEmptyItemsAtTheEnd() {
        assertEquals("${UNCHECKED}milk", tidyList("${UNCHECKED}milk\n$UNCHECKED"))
        assertEquals("", tidyList(UNCHECKED))
        assertEquals("${BULLET}a\n${BULLET}b", tidyList("${BULLET}a\n${BULLET}b"))
    }

    @Test fun itemsAreFoundLineByLine() {
        val items = listItems("Shopping\n${UNCHECKED}milk\n${CHECKED}eggs\n${BULLET}note")
        assertEquals(listOf(1, 2, 3), items.map { it.line })
        assertEquals(listOf(Marker.Unchecked, Marker.Checked, Marker.Bullet), items.map { it.marker })
        assertEquals(9, items[0].start)
        assertEquals(15, items[0].end)
    }

    @Test fun tickingFlipsOnlyThatItem() {
        val text = "${UNCHECKED}milk\n${UNCHECKED}eggs"
        assertEquals("${UNCHECKED}milk\n${CHECKED}eggs", toggleCheck(text, 1))
        assertEquals(text, toggleCheck(toggleCheck(text, 1)!!, 1))
        assertNull(toggleCheck("${BULLET}a", 0))
        assertNull(toggleCheck("plain", 0))
    }

    @Test fun movingALine() {
        assertEquals("b\na\nc", moveLine("a\nb\nc", 0, 1))
        assertEquals("c\na\nb", moveLine("a\nb\nc", 2, 0))
        assertEquals("b\nc\na", moveLine("a\nb\nc", 0, 9))
    }

    @Test fun theTitleLeavesOutTheMarker() {
        val box = TextBox("t", 0f, 0f, 10f, 10f, 10f, "${UNCHECKED}Groceries")
        assertEquals("Groceries", canvasTitle(listOf(box)))
    }

    @Test fun replaceTextIsOneUndoStep() {
        val box = TextBox("t", 0f, 0f, 10f, 10f, 10f, "${UNCHECKED}milk")
        val editor = CanvasEditor(listOf(box)) { _, _, _ -> 10f to 10f }
        editor.replaceText("t", "${CHECKED}milk")
        assertEquals("${CHECKED}milk", (editor.elements[0] as TextBox).text)
        editor.undo()
        assertEquals("${UNCHECKED}milk", (editor.elements[0] as TextBox).text)
    }
}
