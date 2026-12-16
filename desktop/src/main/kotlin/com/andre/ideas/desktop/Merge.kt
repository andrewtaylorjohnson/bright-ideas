package com.andre.ideas.desktop

import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.Element
import com.andre.ideas.model.TextBox

/** One side's copy of a canvas, and when that side last changed it (milliseconds). */
data class Side(val doc: CanvasDoc, val modifiedAt: Long)

/**
 * Merging the phone's and the desktop's copies of a canvas. The desktop keeps a "base" copy of
 * every canvas as it was at the last sync, so each side's changes since then can be told apart:
 * an element only one side changed takes that change, and different elements changed on each
 * side all survive. Only when both sides changed the *same* element (or the name) does one win:
 * the side whose canvas changed most recently. The view (pan and zoom) is never merged; each
 * side keeps its own.
 */
object Merge {

    /** Same contents, ignoring the view and how each side's font sized the text boxes. */
    fun sameContent(a: CanvasDoc?, b: CanvasDoc?): Boolean =
        if (a == null || b == null) a == null && b == null
        else a.name == b.name && a.folder == b.folder && a.elements.size == b.elements.size &&
            a.elements.zip(b.elements).all { (x, y) -> same(x, y) }

    /**
     * The same element, give or take text sizing: each side fits text boxes to its own font
     * (`CanvasEditor.refitText`), and that mustn't count as an edit, or it could win over a real
     * one from the other side.
     */
    fun same(a: Element?, b: Element?): Boolean = a?.let(::ignoringFit) == b?.let(::ignoringFit)

    private fun ignoringFit(e: Element): Element =
        if (e is TextBox) e.copy(width = if (e.autoWidth) 0f else e.width, height = 0f, wrapWidth = null) else e

    /**
     * What a canvas should be after syncing, or null if it should be deleted on both sides.
     * [base] is how it was at the last sync (null if it's new since then); [phone] and [desk]
     * are null where that side doesn't have it (never had it, or deleted it).
     */
    fun plan(base: CanvasDoc?, phone: Side?, desk: Side?): CanvasDoc? = when {
        phone == null && desk == null -> null
        base == null -> when {
            phone == null -> desk!!.doc
            desk == null -> phone.doc
            else -> merge(null, phone, desk)
        }
        // deleted on the phone: delete it here too, unless it was changed here since
        phone == null -> if (sameContent(desk!!.doc, base)) null else desk.doc
        desk == null -> if (sameContent(phone.doc, base)) null else phone.doc
        else -> merge(base, phone, desk)
    }

    /** Three-way merge of the elements, the name and the folder. The result has [desk]'s id and view. */
    fun merge(base: CanvasDoc?, phone: Side, desk: Side): CanvasDoc {
        val phoneWins = phone.modifiedAt >= desk.modifiedAt
        val b = base?.elements.orEmpty().associateBy { it.id }
        val p = phone.doc.elements.associateBy { it.id }
        val d = desk.doc.elements.associateBy { it.id }

        val keep = HashMap<String, Element>()
        for (id in p.keys + d.keys) {
            val pick = pick(b[id], p[id], d[id], phoneWins, ::same)
            if (pick != null) keep[id] = pick
        }

        // stacking order: the winning side's, with the other side's new elements slotted in
        // just above whatever they sat on there
        val (first, second) = if (phoneWins) phone.doc.elements to desk.doc.elements else desk.doc.elements to phone.doc.elements
        val order = first.map { it.id }.filterTo(ArrayList()) { it in keep }
        val placed = order.toMutableSet()
        var below: String? = null
        for (e in second) {
            if (e.id !in keep) continue
            if (e.id in placed) { below = e.id; continue }
            val at = below?.let { order.indexOf(it) + 1 } ?: 0
            order.add(at, e.id)
            placed += e.id
            below = e.id
        }

        val name = pick(base?.name, phone.doc.name, desk.doc.name, phoneWins)
        val folder = pick(base?.folder, phone.doc.folder, desk.doc.folder, phoneWins)
        return desk.doc.copy(elements = order.map { keep.getValue(it) }, name = name, folder = folder)
    }

    /** One value, three ways: whichever side changed it, or the winner if both did. */
    private fun <T> pick(
        base: T?, phone: T?, desk: T?, phoneWins: Boolean,
        same: (T?, T?) -> Boolean = { x, y -> x == y },
    ): T? = when {
        same(phone, desk) -> phone
        same(phone, base) -> desk
        same(desk, base) -> phone
        // deleted on one side, changed on the other: keep the change rather than lose work
        phone == null -> desk
        desk == null -> phone
        else -> if (phoneWins) phone else desk
    }
}
