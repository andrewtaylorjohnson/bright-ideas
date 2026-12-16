package com.andre.ideas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.andre.ideas.model.ListItem
import com.andre.ideas.model.MARKER_LENGTH
import com.andre.ideas.model.Marker
import com.andre.ideas.model.lineOf
import com.andre.ideas.model.listItems
import kotlin.math.ceil
import kotlin.math.max

/*
 * Canvas text with lists in it, laid out and drawn the same way by the phone and the desktop app
 * (this file is shared with the desktop build, like the model). Each item's marker is swapped for
 * an empty slot of a fixed width that the marker is drawn into, and the item's wrapped lines hang
 * under its words.
 */

/** Stands in for a line break in a list's text (see [measureCanvasText]). */
private const val INVISIBLE_BREAK = '\u200B'

/**
 * Lays out [text] at [width]. [markerEm] is the marker slot's width in ems of [style]'s font size,
 * and [indent] the same width as a text size (for the wrapped lines of an item).
 */
fun TextMeasurer.measureCanvasText(
    text: String,
    style: TextStyle,
    width: Float,
    markerEm: Float,
    indent: TextUnit,
): TextLayoutResult {
    val items = listItems(text)
    val constraints = Constraints(maxWidth = ceil(width).toInt().coerceAtLeast(1))
    if (items.isEmpty()) return measure(AnnotatedString(text), style, constraints = constraints)
    val hanging = ParagraphStyle(textIndent = TextIndent(firstLine = 0.sp, restLine = indent))
    val plain = ParagraphStyle()
    val slot = Placeholder(markerEm.em, 1.em, PlaceholderVerticalAlign.TextCenter)
    // Each line is its own paragraph (so an item's wrapped lines can hang under its words). Compose
    // puts a line break between paragraphs itself, so the text's own breaks become an invisible
    // character (keeping every offset where it was), or each would add a blank line. A text that
    // ends in a line break gets one more, so its empty last line is still a paragraph of its own.
    val display = buildString(text.length + 1) {
        for (ch in text) append(if (ch == '\n') INVISIBLE_BREAK else ch)
        if (text.endsWith('\n')) append(INVISIBLE_BREAK)
    }
    val itemStarts = items.mapTo(HashSet()) { it.start }
    val paragraphs = ArrayList<AnnotatedString.Range<ParagraphStyle>>()
    var ls = 0
    while (ls < display.length) {
        val br = text.indexOf('\n', ls)
        val next = if (br < 0) display.length else br + 1
        paragraphs += AnnotatedString.Range(if (ls in itemStarts) hanging else plain, ls, next)
        ls = next
    }
    return measure(
        AnnotatedString(display, paragraphStyles = paragraphs),
        style,
        constraints = constraints,
        placeholders = items.map { AnnotatedString.Range(slot, it.start, it.start + MARKER_LENGTH) },
    )
}

/**
 * Draws the list markers of [text] (laid out as [layout], drawn at [topLeft]) at [fontSize]: a dot
 * for a bullet, a box for a checklist item, filled (a little in from its outline) when ticked.
 */
fun DrawScope.drawListMarkers(layout: TextLayoutResult, text: String, topLeft: Offset, fontSize: Float, ink: Color) {
    val items = listItems(text)
    if (items.isEmpty()) return
    val line = max(fontSize * 0.07f, 0.5f)
    items.forEachIndexed { i, item ->
        val slot = layout.placeholderRects.getOrNull(i) ?: return@forEachIndexed
        val cy = topLeft.y + slot.center.y
        val left = topLeft.x + slot.left
        if (item.marker == Marker.Bullet) {
            drawCircle(ink, fontSize * 0.13f, Offset(left + fontSize * 0.45f, cy))
            return@forEachIndexed
        }
        val s = fontSize * 0.72f
        val tl = Offset(left + fontSize * 0.08f, cy - s / 2f)
        drawRect(ink, tl + Offset(line / 2f, line / 2f), Size(s - line, s - line), style = Stroke(line))
        if (item.marker == Marker.Checked) {
            val inset = line + fontSize * 0.08f
            drawRect(ink, tl + Offset(inset, inset), Size(s - inset * 2, s - inset * 2))
        }
    }
}

/**
 * The list item at (lx, ly), measured from the text's top-left corner along its own axes, and
 * whether the point is on its marker (within [slack]). Null if it's on a plain line.
 */
fun listItemAt(layout: TextLayoutResult, text: String, lx: Float, ly: Float, slack: Float): Pair<ListItem, Boolean>? {
    val items = listItems(text)
    if (items.isEmpty()) return null
    items.forEachIndexed { i, item ->
        val slot = layout.placeholderRects.getOrNull(i) ?: return@forEachIndexed
        if (lx in slot.left - slack..slot.right + slack / 2f && ly in slot.top - slack..slot.bottom + slack) {
            return item to true
        }
    }
    val line = lineAt(layout, text, lx, ly)
    return items.firstOrNull { it.line == line }?.let { it to false }
}

/** The line (from 0) at height [ly] in the laid-out text; above or below it gives the first or last. */
fun lineAt(layout: TextLayoutResult, text: String, lx: Float, ly: Float): Int {
    val y = ly.coerceIn(0f, max(layout.size.height - 1f, 0f))
    val x = lx.coerceIn(0f, max(layout.size.width - 1f, 0f))
    return lineOf(text, layout.getOffsetForPosition(Offset(x, y)))
}
