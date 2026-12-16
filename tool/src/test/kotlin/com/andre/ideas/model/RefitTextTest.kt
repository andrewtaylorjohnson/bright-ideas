package com.andre.ideas.model

import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Text boxes sized in one font (the desktop's) and shown in another (the phone's Akkurat). */
class RefitTextTest {

    /** A pretend font whose letters are all [k] font sizes wide, wrapping by letters. */
    private fun font(k: Float) = TextMeasure { text, fontSize, maxWidth ->
        val cw = fontSize * k
        val perLine = max(1, (maxWidth / cw).toInt())
        val lines = (text.length + perLine - 1) / perLine
        min(text.length, perLine) * cw to lines * fontSize * 1.25f
    }

    private val narrow = font(0.5f)
    private val wide = font(0.6f)

    @Test
    fun aBoxFromANarrowerFontStaysOnOneLine() {
        val e = CanvasEditor(measure = narrow)
        val box = e.addText(0f, 0f, "hello world", 20f, 400f)!!
        assertEquals(110f, box.width)
        assertEquals(400f, box.wrapWidth)

        val phone = CanvasEditor(listOf(box), measure = wide)
        assertTrue(phone.refitText())
        val fitted = phone.elements[0] as TextBox
        assertEquals(132f, fitted.width)
        assertEquals(25f, fitted.height) // one line, not two
        assertEquals(400f, fitted.wrapWidth)
        assertFalse(phone.refitText()) // settled
        assertFalse(phone.undo()) // not an edit
    }

    @Test
    fun anOldBoxGetsRoomOnlyIfItsLinesWouldChange() {
        val old = TextBox("t", 0f, 0f, 110f, 25f, 20f, "hello world") // sized in the narrow font
        val phone = CanvasEditor(listOf(old), measure = wide)
        phone.refitText()
        val fitted = phone.elements[0] as TextBox
        assertEquals(25f, fitted.height)
        assertEquals(132f, fitted.width)

        assertFalse(phone.refitText()) // settled
        assertEquals(110f, fitted.wrapWidth)

        val same = CanvasEditor(listOf(old), measure = narrow)
        same.refitText()
        assertEquals(110f, (same.elements[0] as TextBox).width)
        assertEquals(110f, (same.elements[0] as TextBox).wrapWidth)
    }

    @Test
    fun aBoxPinnedToItsOwnWidthStillKeepsItsLines() {
        // fitted on the desktop: wrapping at exactly its own width
        val desk = TextBox("t", 0f, 0f, 110f, 25f, 20f, "hello world", wrapWidth = 110f)
        val phone = CanvasEditor(listOf(desk), measure = wide)
        phone.refitText()
        val fitted = phone.elements[0] as TextBox
        assertEquals(25f, fitted.height)
        assertEquals(132f, fitted.width)
        assertEquals(110f, fitted.wrapWidth)
        // and back on the desktop it comes out as it was
        val back = CanvasEditor(listOf(fitted), measure = narrow)
        back.refitText()
        assertEquals(desk, back.elements[0])
    }

    @Test
    fun aParagraphKeepsItsWrapWidthAndLineCount() {
        val e = CanvasEditor(measure = narrow)
        val box = e.addText(0f, 0f, "a".repeat(30), 20f, 100f)!! // 10 per line: 3 lines
        assertEquals(75f, box.height)
        val phone = CanvasEditor(listOf(box), measure = wide)
        phone.refitText()
        val fitted = phone.elements[0] as TextBox
        assertEquals(75f, fitted.height) // still 3 lines (given a little more room), not 4
        assertEquals(100f, fitted.wrapWidth)
    }

    @Test
    fun aResizedBoxKeepsItsWidth() {
        val resized = TextBox("t", 0f, 0f, 110f, 25f, 20f, "hello world", autoWidth = false)
        val phone = CanvasEditor(listOf(resized), measure = wide)
        phone.refitText()
        val fitted = phone.elements[0] as TextBox
        assertEquals(110f, fitted.width)
        assertEquals(50f, fitted.height) // two lines in the wider font
    }

    @Test
    fun editingKeepsTheWrapWidth() {
        val e = CanvasEditor(measure = narrow)
        val box = e.addText(0f, 0f, "hi", 20f, 400f)!!
        e.editText(box.id, "hello there", 100f)
        assertEquals(400f, (e.elements[0] as TextBox).wrapWidth)
    }
}
