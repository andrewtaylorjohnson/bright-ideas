package com.andre.ideas.model

/*
 * Bulleted lists and checklists live inside an ordinary text box: each item is a line that
 * starts with a two-character marker (a symbol and a space). Keeping them as plain text means
 * undo, syncing and merging work as for any text, and an older copy of the app just shows the
 * symbols. Both apps draw the markers themselves (a dot, an empty box or a filled box) in a
 * fixed-width slot, so a list lays out the same in every font.
 */

const val BULLET = "• "
const val UNCHECKED = "☐ "
const val CHECKED = "☑ "

/** How wide a marker's slot is, in font sizes (ems); wrapped lines of an item are indented as much. */
const val MARKER_EM = 1.4f

enum class Marker(val text: String) { Bullet(BULLET), Unchecked(UNCHECKED), Checked(CHECKED) }

/** One item: the line from [start] (its marker) to [end] (before the line break). */
data class ListItem(val line: Int, val start: Int, val end: Int, val marker: Marker) {
    val isEmpty get() = end - start <= MARKER_LENGTH
}

const val MARKER_LENGTH = 2

private fun markerOf(text: String, at: Int): Marker? =
    Marker.entries.firstOrNull { text.startsWith(it.text, at) }

/** Every list item in [text], in order. Lines without a marker are plain text. */
fun listItems(text: String): List<ListItem> {
    if (text.none { it == '•' || it == '☐' || it == '☑' }) return emptyList()
    val out = ArrayList<ListItem>()
    var start = 0
    var line = 0
    while (start <= text.length) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        markerOf(text, start)?.let { out += ListItem(line, start, end, it) }
        start = end + 1
        line++
    }
    return out
}

/** [line] without its marker, if it has one. */
fun withoutMarker(line: String): String = if (markerOf(line, 0) != null) line.substring(MARKER_LENGTH) else line

/**
 * Keeps a list tidy as it's typed. [before] and [now] are the text before and after a keystroke,
 * [cursor] where the cursor is now. Returns the corrected text and cursor, or null if nothing
 * needs changing.
 *  - Return at the end of (or inside) an item starts a new item of the same kind (checklist items
 *    start unticked).
 *  - Return on an empty item ends the list: the marker goes, leaving an empty plain line.
 *  - Backspace over a marker's space removes the whole marker, so the line becomes plain text.
 *  - The cursor can't sit inside a marker.
 */
fun continueList(before: String, now: String, cursor: Int): Pair<String, Int>? {
    var text = now
    var c = cursor.coerceIn(0, text.length)

    val returned = text.length == before.length + 1 && c > 0 && text[c - 1] == '\n' &&
        text.removeRange(c - 1, c) == before
    if (returned) {
        val ls = text.lastIndexOf('\n', c - 2) + 1
        val marker = markerOf(text, ls)
        if (marker != null && c - 1 - ls >= MARKER_LENGTH) {
            if (c - 1 - ls == MARKER_LENGTH) {
                // an empty item: end the list here
                text = text.removeRange(ls, c)
                c = ls
            } else {
                val next = if (marker == Marker.Bullet) BULLET else UNCHECKED
                text = text.substring(0, c) + next + text.substring(c)
                c += MARKER_LENGTH
            }
            return text to c
        }
    }

    // a marker whose space was deleted (backspace at the start of an item) goes altogether
    var changed = false
    var start = 0
    while (start <= text.length) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        val ch = text.getOrNull(start)
        if ((ch == '•' || ch == '☐' || ch == '☑') && text.getOrNull(start + 1) != ' ' && text.length < before.length) {
            text = text.removeRange(start, start + 1)
            if (c > start) c--
            changed = true
            continue
        }
        start = end + 1
    }

    // keep the cursor out of the marker
    val ls = text.lastIndexOf('\n', c - 1) + 1
    if (markerOf(text, ls) != null && c < ls + MARKER_LENGTH) {
        c = ls + MARKER_LENGTH
        changed = true
    }
    return if (changed) text to c else null
}

/** Typing finished: empty items at the end of the text are dropped. */
fun tidyList(text: String): String {
    val lines = text.split('\n').toMutableList()
    while (lines.isNotEmpty() && markerOf(lines.last(), 0) != null && lines.last().length <= MARKER_LENGTH) {
        lines.removeAt(lines.size - 1)
    }
    while (lines.isNotEmpty() && lines.last().isEmpty() && lines.size > 1) lines.removeAt(lines.size - 1)
    return lines.joinToString("\n")
}

/** Ticks or unticks the checklist item on [line]. Null if that line isn't a checklist item. */
fun toggleCheck(text: String, line: Int): String? {
    val item = listItems(text).firstOrNull { it.line == line } ?: return null
    val flipped = when (item.marker) {
        Marker.Unchecked -> CHECKED
        Marker.Checked -> UNCHECKED
        Marker.Bullet -> return null
    }
    return text.substring(0, item.start) + flipped + text.substring(item.start + MARKER_LENGTH)
}

/** Moves line [from] to line [to] (both counted from 0), the other lines closing up around it. */
fun moveLine(text: String, from: Int, to: Int): String {
    val lines = text.split('\n').toMutableList()
    if (from !in lines.indices) return text
    val target = to.coerceIn(0, lines.lastIndex)
    if (target == from) return text
    val moved = lines.removeAt(from)
    lines.add(target, moved)
    return lines.joinToString("\n")
}

/** Which line (from 0) the character at [offset] is on. */
fun lineOf(text: String, offset: Int): Int {
    var n = 0
    for (i in 0 until offset.coerceIn(0, text.length)) if (text[i] == '\n') n++
    return n
}
