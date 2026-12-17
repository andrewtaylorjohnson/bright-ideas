package com.andre.ideas.model

import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Measures text laid out at [fontSize], wrapping at [maxWidth]. Returns (width, height). */
fun interface TextMeasure {
    fun measure(text: String, fontSize: Float, maxWidth: Float): Pair<Float, Float>
}

/** The eight drag handles around a selection. */
enum class Handle(val dx: Int, val dy: Int) {
    TopLeft(-1, -1), Top(0, -1), TopRight(1, -1), Right(1, 0),
    BottomRight(1, 1), Bottom(0, 1), BottomLeft(-1, 1), Left(-1, 0);

    val isCorner get() = dx != 0 && dy != 0

    fun position(b: Box): Pair<Float, Float> {
        val x = when (dx) { -1 -> b.left; 0 -> b.centerX; else -> b.right }
        val y = when (dy) { -1 -> b.top; 0 -> b.centerY; else -> b.bottom }
        return x to y
    }
}

/**
 * The canvas's contents and every edit to them, without any UI. All coordinates are canvas
 * ("world") units. Callers mark the start of each user action with [checkpoint], which is
 * what [undo] steps back to.
 */
class CanvasEditor(initial: List<Element> = emptyList(), var measure: TextMeasure) {
    var elements: List<Element> = initial
        private set
    var selection: Set<String> = emptySet()
        private set(value) {
            field = value
            splits = emptyMap()
            selectionAngle = naturalAngle(value)
        }

    /**
     * Which way the selection's frame is turned, in degrees clockwise. A single turned item (or
     * several turned the same way) gets a frame turned with it; turning a selection with the
     * rotate handle turns its frame too, until the selection changes.
     */
    var selectionAngle: Float = 0f
        private set

    /** The turn shared by everything in [ids], or 0 if they differ or any of them can't turn. */
    private fun naturalAngle(ids: Set<String>): Float {
        if (ids.isEmpty()) return 0f
        val turns = elements.filter { it.id in ids }.map { it.turn ?: return 0f }
        val first = turns.firstOrNull() ?: return 0f
        return if (turns.all { it == first }) first else 0f
    }

    /**
     * A stroke the marquee only partly covers. It stays whole until the selection is moved,
     * resized or deleted; then [rest] stays put and [picked] becomes the selection.
     */
    private class Split(val original: Stroke, val picked: List<Stroke>, val rest: List<Stroke>)

    /** Partly selected strokes, by id. Their ids are in [selection] too. */
    private var splits: Map<String, Split> = emptyMap()

    private val history = ArrayDeque<List<Element>>()
    val canUndo get() = history.isNotEmpty()

    /** Undone states, newest last. Only valid while [elements] is still what undo/redo left. */
    private val future = ArrayDeque<List<Element>>()
    private var futureBase: List<Element>? = null
    val canRedo get() = future.isNotEmpty() && elements === futureBase

    /** What's selected, with partly selected strokes cut down to the selected part. */
    val selectedElements: List<Element>
        get() = elements.flatMap { e ->
            when {
                e.id !in selection -> emptyList()
                else -> splits[e.id]?.takeIf { it.original === e }?.picked ?: listOf(e)
            }
        }

    fun selectionBounds(): Box? = selectedElements.map { it.bounds }.reduceOrNull { a, b -> a.union(b) }

    private var frameKey: List<Any?> = emptyList()
    private var frameValue: OrientedBox? = null

    /** The selection's frame, turned by [selectionAngle] and fitted around everything in it. */
    fun selectionFrame(): OrientedBox? {
        val a = selectionAngle
        val key = listOf(elements, selection, splits, a)
        if (frameKey.size == 4 && frameKey[0] === elements && frameKey[1] === selection &&
            frameKey[2] === splits && frameKey[3] == a
        ) return frameValue
        val items = selectedElements
        frameValue = if (items.isEmpty()) null else OrientedBox(
            items.map { if (a == 0f) it.bounds else it.rotated(0f, 0f, -a).bounds }.reduce { x, y -> x.union(y) },
            a,
        )
        frameKey = key
        return frameValue
    }

    // ---- history ----

    fun checkpoint() {
        history.addLast(elements)
        while (history.size > MAX_UNDO) history.removeFirst()
    }

    /** Drops the last checkpoint if nothing changed since. Returns true if it did. */
    fun discardEmptyCheckpoint(): Boolean {
        if (history.lastOrNull() !== elements) return false
        history.removeLast()
        return true
    }

    /** Replaces everything without touching undo, e.g. after loading from disk. */
    fun replaceAll(newElements: List<Element>) {
        elements = newElements
        selection = emptySet()
        history.clear()
        future.clear()
    }

    /**
     * Takes in changes made on another device while this canvas is open: [changes] are elements
     * to add or replace (or remove, when null), by id, and [order] the stacking order, if it
     * changed. Undo and redo keep working on this device's own edits: the same changes are made
     * to every step they hold, so undoing never brings back what the other device changed.
     */
    fun applyRemote(changes: Map<String, Element?>, order: List<String>?) {
        if (changes.isEmpty() && order == null) return
        // elements new to this device go into every undo step (undo never takes them away); a
        // change to one already here only updates the steps it's in
        val here = elements.mapTo(HashSet()) { it.id }
        fun rebase(state: List<Element>, reorder: Boolean): List<Element> {
            val byId = LinkedHashMap<String, Element>()
            state.forEach { byId[it.id] = it }
            for ((id, e) in changes) when {
                e == null -> byId.remove(id)
                id in byId || id !in here -> byId[id] = e
            }
            return if (reorder) LiveSync.orderBy(byId, order) else byId.values.toList()
        }
        val wasRedoable = elements === futureBase
        val next = rebase(elements, order != null)
        for (i in history.indices) history[i] = rebase(history[i], false)
        for (i in future.indices) future[i] = rebase(future[i], false)
        elements = next
        futureBase = if (wasRedoable) next else futureBase
        selection = selection.filterTo(mutableSetOf()) { id -> next.any { it.id == id } }
    }

    fun undo(): Boolean {
        val previous = history.removeLastOrNull() ?: return false
        // anything edited since the last undo means the old redo steps no longer apply
        if (elements !== futureBase) future.clear()
        future.addLast(elements)
        restore(previous)
        return true
    }

    fun redo(): Boolean {
        if (!canRedo) return false
        val next = future.removeLast()
        history.addLast(elements)
        restore(next)
        return true
    }

    private fun restore(state: List<Element>) {
        elements = state
        futureBase = state
        // a partly selected stroke would come back whole, so drop it
        selection = selection.filterTo(mutableSetOf()) { id -> id !in splits && state.any { it.id == id } }
    }

    // ---- finding things ----

    /** The top-most element under (x, y), with [tolerance] of slack for small targets. */
    /**
     * The top-most element at (x, y). Anything actually under the point comes first (a stroke
     * drawn inside an outlined box is still picked by its line); failing that, the inside of an
     * outlined rectangle, oval or polygon counts too, the smallest one when they're nested.
     */
    fun hitTest(x: Float, y: Float, tolerance: Float): Element? =
        directHit(x, y, tolerance) ?: elements
            .filter { it is Shape && it.isClosed && !it.filled && it.encloses(x, y) }
            .minByOrNull { it.bounds.width * it.bounds.height }

    private fun directHit(x: Float, y: Float, tolerance: Float): Element? =
        elements.lastOrNull { e ->
            when (e) {
                is Stroke -> e.bounds.inflate(tolerance).contains(x, y) &&
                    e.distanceTo(x, y) <= e.width / 2f + tolerance
                is Shape -> e.hits(x, y, tolerance)
                is TextBox -> e.covers(x, y, tolerance)
                is ImageBox -> e.covers(x, y, tolerance)
                else -> e.bounds.inflate(tolerance).contains(x, y)
            }
        }

    // ---- selection ----

    /** Selects [ids], and everything grouped with any of them. */
    fun select(ids: Set<String>) {
        selection = withGroups(ids.filterTo(mutableSetOf()) { id -> elements.any { it.id == id } })
    }

    /** [ids] plus every element that shares a group with one of them. */
    private fun withGroups(ids: Set<String>): Set<String> {
        val groups = elements.mapNotNullTo(mutableSetOf()) { e -> e.group?.takeIf { e.id in ids } }
        if (groups.isEmpty()) return ids
        return ids + elements.filter { it.group in groups }.map { it.id }
    }

    fun clearSelection() { selection = emptySet() }

    /**
     * Marquee selection. Text, pictures and shapes are selected only if they're entirely inside
     * [area], or for a lasso, mostly inside.
     * Brush strokes are selected wherever their line is inside; a stroke that's only partly
     * inside has just that part selected (see [Split]), unless it's in a group. Catching any part
     * of a group selects all of it.
     */
    fun selectIn(area: Area) {
        val ids = mutableSetOf<String>()
        val partial = mutableMapOf<String, Split>()
        for (e in elements) {
            when (e) {
                is Stroke -> {
                    if (!e.bounds.intersects(area.box)) continue
                    val (inside, outside) = cut(e, area)
                    if (inside.isEmpty()) continue
                    ids += e.id
                    if (outside.isNotEmpty() && e.group == null) partial[e.id] = Split(e, inside, outside)
                }
                // a hand-drawn lasso is never exact, so for it "mostly inside" is enough
                else -> if (if (area.lasso != null) area.coversMost(e.samples()) else area.containsBox(e.bounds)) ids += e.id
            }
        }
        selection = withGroups(ids)
        splits = partial
    }

    /** Cuts [s] where it crosses the edge of [area]. Returns (pieces inside, pieces outside). */
    private fun cut(s: Stroke, area: Area): Pair<List<Stroke>, List<Stroke>> {
        val inside = mutableListOf<List<Float>>()
        val outside = mutableListOf<List<Float>>()
        var current = mutableListOf<Float>()
        var currentIn = false
        var i = 0
        while (i + 1 < s.points.size) {
            val x = s.points[i]; val y = s.points[i + 1]
            val isIn = area.contains(x, y)
            if (i == 0) {
                currentIn = isIn
            } else if (isIn != currentIn) {
                // both pieces share the crossing point, so they still meet seamlessly
                val (cx, cy) = area.crossing(s.points[i - 2], s.points[i - 1], x, y)
                current += cx; current += cy
                (if (currentIn) inside else outside) += current
                current = mutableListOf(cx, cy)
                currentIn = isIn
            }
            current += x; current += y
            i += 2
        }
        (if (currentIn) inside else outside) += current
        fun strokes(pieces: List<List<Float>>) = pieces.map { Stroke(newId(), it, s.width, s.group) }
        return strokes(inside) to strokes(outside)
    }

    /** The elements and selection with partly selected strokes actually cut in two. */
    private fun withSplitsApplied(): Pair<List<Element>, Set<String>> {
        if (splits.isEmpty()) return elements to selection
        val out = ArrayList<Element>(elements.size + splits.size * 2)
        val ids = selection.toMutableSet()
        for (e in elements) {
            val split = splits[e.id]?.takeIf { it.original === e && e.id in selection }
            if (split == null) {
                out += e
                continue
            }
            out += split.rest
            out += split.picked
            ids -= e.id
            split.picked.mapTo(ids) { it.id }
        }
        return out to ids
    }

    fun deleteSelection() {
        if (selection.isEmpty()) return
        checkpoint()
        val (all, ids) = withSplitsApplied()
        elements = all.filterNot { it.id in ids }
        selection = emptySet()
    }

    // ---- moving and resizing the selection ----

    private var transformStart: List<Element>? = null
    private var transformIds: Set<String> = emptySet()
    private var transformFrame: OrientedBox? = null

    /** Guide lines showing what the selection being moved lined up with (empty when not snapped). */
    var snapGuides: List<Guide> = emptyList()
        private set

    /**
     * Call at the start of a move, resize or turn. Partly selected strokes are cut apart only
     * once the drag actually changes something, so a tap leaves the canvas as it was. Returns the
     * selection's frame, measured along its own (turned) axes.
     */
    fun beginTransform(): Box? {
        val frame = selectionFrame() ?: return null
        checkpoint()
        val (start, ids) = withSplitsApplied()
        transformStart = start
        transformIds = ids
        transformFrame = frame
        return frame.local
    }

    /** Puts back the selection a transform works on, keeping the frame's turn. */
    private fun keepTransformSelection(angle: Float) {
        if (selection != transformIds) selection = transformIds
        selectionAngle = angle
    }

    /**
     * Moves the selection by (dx, dy) from where it was at [beginTransform]. With [snap] > 0, a
     * side of the selection that comes within [snap] of a side of something within [reach] lines
     * up with it exactly (see [snapMove]); [snapGuides] then shows what it lined up with.
     */
    fun moveTo(dx: Float, dy: Float, snap: Float = 0f, reach: Float = 0f) {
        val start = transformStart ?: return
        var mx = dx; var my = dy
        snapGuides = emptyList()
        if (snap > 0f) {
            val moving = start.filter { it.id in transformIds }.map { it.bounds }.reduceOrNull { a, b -> a.union(b) }
            if (moving != null) {
                val others = start.filter { it.id !in transformIds }.map { it.bounds }
                val s = snapMove(moving.offset(dx, dy), others, snap, reach)
                mx += s.dx; my += s.dy
                snapGuides = s.guides
            }
        }
        elements = start.map { if (it.id in transformIds) it.moved(mx, my) else it }
        keepTransformSelection(transformFrame?.angle ?: 0f)
    }

    /**
     * Resizes the selection by dragging [handle] by (dx, dy) from where it was at [beginTransform].
     * (dx, dy) is measured along the frame's own axes, so a turned item stretches along its own
     * width and height.
     */
    fun resizeTo(handle: Handle, dx: Float, dy: Float) {
        val start = transformStart ?: return
        val frame = transformFrame ?: return
        val a = frame.angle
        val to = resizedBox(frame.local, handle, dx, dy)
        elements = start.map { e ->
            if (e.id !in transformIds) return@map e
            // turn into the frame's axes, resize there, and turn back
            val t = if (a == 0f) e.transformed(frame.local, to)
            else e.rotated(0f, 0f, -a).transformed(frame.local, to).rotated(0f, 0f, a)
            if (t is TextBox) remeasure(t) else t
        }
        keepTransformSelection(a)
    }

    /** Turns the selection [degrees] clockwise about the centre it had at [beginTransform]. */
    fun rotateTo(degrees: Float) {
        val start = transformStart ?: return
        val frame = transformFrame ?: return
        val (cx, cy) = frame.center
        elements = start.map { if (it.id in transformIds) it.rotated(cx, cy, degrees) else it }
        keepTransformSelection(normalizeDegrees(frame.angle + degrees))
    }

    fun endTransform() {
        snapGuides = emptyList()
        transformStart = null
        transformIds = emptySet()
        transformFrame = null
    }

    // ---- adding and editing ----

    fun addStroke(points: List<Float>, width: Float): Stroke? {
        if (points.size < 2) return null
        checkpoint()
        val stroke = Stroke(newId(), densify(points, max(1f, width / 3f)), width)
        elements = elements + stroke
        return stroke
    }

    /** Erases brush strokes within [radius] of (x, y), splitting strokes it cuts through. */
    fun erase(x: Float, y: Float, radius: Float): Boolean {
        var changed = false
        val out = ArrayList<Element>(elements.size)
        for (e in elements) {
            if (e !is Stroke || !e.bounds.inflate(radius).contains(x, y)) {
                out += e
                continue
            }
            val reach = radius + e.width / 2f
            val pieces = mutableListOf<MutableList<Float>>()
            var current: MutableList<Float>? = null
            var hit = false
            var i = 0
            while (i + 1 < e.points.size) {
                val px = e.points[i]; val py = e.points[i + 1]
                if (dist(px, py, x, y) <= reach) {
                    hit = true
                    current = null
                } else {
                    if (current == null) { current = mutableListOf(); pieces += current }
                    current += px; current += py
                }
                i += 2
            }
            if (!hit) {
                out += e
                continue
            }
            changed = true
            pieces.forEachIndexed { n, p ->
                // keep short leftovers only if the stroke was a dot to begin with
                if (p.size >= 4 || e.pointCount == 1) out += Stroke("${e.id}-$n-${newId().take(6)}", p, e.width, e.group)
            }
        }
        if (changed) {
            elements = out
            selection = selection.filterTo(mutableSetOf()) { id -> out.any { it.id == id } }
        }
        return changed
    }

    /** Adds a text box with its top-left corner at (x, y). Blank text adds nothing. */
    fun addText(x: Float, y: Float, text: String, fontSize: Float, maxWidth: Float): TextBox? {
        if (text.isBlank()) return null
        checkpoint()
        val (w, h) = measure.measure(text, fontSize, maxWidth)
        val box = TextBox(newId(), x, y, w, h, fontSize, text, autoWidth = true, wrapWidth = maxWidth)
        elements = elements + box
        return box
    }

    /**
     * Changes a text box's text, and its size if [fontSize] is given (one undo step for both).
     * Blank text removes the box.
     */
    fun editText(id: String, text: String, defaultMaxWidth: Float, fontSize: Float? = null) {
        val old = elements.firstOrNull { it.id == id } as? TextBox ?: return
        val size = fontSize ?: old.fontSize
        if (old.text == text && old.fontSize == size) return
        checkpoint()
        if (text.isBlank()) {
            elements = elements.filterNot { it.id == id }
            selection = selection - id
            return
        }
        val updated = old.copy(text = text, fontSize = size)
        val fitted = if (updated.autoWidth) updated.withAutoWidth(max(defaultMaxWidth, old.wrapWidth ?: old.width)) else remeasure(updated)
        elements = elements.map { if (it.id == id) fitted else it }
    }

    /**
     * Changes a list's text where it is (ticking a box, moving an item), keeping how the box sizes
     * itself. Adds an undo step if [step]. Returns false if nothing changed.
     */
    fun replaceText(id: String, text: String, step: Boolean = true): Boolean {
        val old = elements.firstOrNull { it.id == id } as? TextBox ?: return false
        if (old.text == text) return false
        if (step) checkpoint()
        val updated = old.copy(text = text)
        val fitted = if (updated.autoWidth) updated.withAutoWidth(old.wrapWidth ?: old.width) else remeasure(updated)
        elements = elements.map { if (it.id == id) fitted else it }
        return true
    }

    /** Adds a shape. Returns null (and adds nothing) if it has no points. */
    fun addShape(shape: Shape): Shape? {
        if (shape.points.size < 4) return null
        checkpoint()
        elements = elements + shape
        return shape
    }

    /**
     * Adds copies of what's selected (only the selected part of a partly selected stroke), moved
     * by (dx, dy), with new ids. The copies become the selection, with the frame turned the same way.
     */
    fun duplicateSelection(dx: Float, dy: Float): List<Element> {
        val angle = selectionAngle
        val copies = paste(selectedElements, dx, dy)
        if (copies.isNotEmpty()) selectionAngle = angle
        return copies
    }

    /**
     * Adds copies of [items] (from [selectedElements], maybe of another canvas), moved by (dx, dy),
     * with new ids. Groups among them are copied as new groups of their own. The copies become
     * the selection. One undo step; nothing happens if [items] is empty.
     */
    fun paste(items: List<Element>, dx: Float, dy: Float): List<Element> {
        if (items.isEmpty()) return emptyList()
        checkpoint()
        val groups = mutableMapOf<String, String>()
        val copies = items.map { e ->
            val c = e.withId(newId()).moved(dx, dy)
            val g = c.group ?: return@map c
            c.withGroup(groups.getOrPut(g) { newId() })
        }
        elements = elements + copies
        selection = copies.mapTo(mutableSetOf()) { it.id }
        return copies
    }

    // ---- groups ----

    /** Grouping makes sense: two or more things are selected, and they aren't already one group. */
    val canGroup: Boolean
        get() {
            val items = selectedElements
            if (items.size < 2) return false
            val g = items.first().group
            return g == null || items.any { it.group != g }
        }

    /** Ungrouping makes sense: something selected is in a group. */
    val canUngroup: Boolean
        get() = elements.any { it.id in selection && it.group != null }

    /**
     * Puts everything selected into one new group (merging any groups among it). A partly
     * selected stroke is cut, and just its selected part joins. One undo step.
     */
    fun groupSelection(): Boolean {
        if (!canGroup) return false
        val angle = selectionAngle
        checkpoint()
        val (all, ids) = withSplitsApplied()
        val g = newId()
        elements = all.map { if (it.id in ids) it.withGroup(g) else it }
        selection = ids
        selectionAngle = angle
        return true
    }

    /** Takes everything selected out of its group. The selection stays. One undo step. */
    fun ungroupSelection(): Boolean {
        if (!canUngroup) return false
        checkpoint()
        // grouped strokes are never partly selected, so leaving the others as they are keeps
        // any partial selection intact (and the selection, and its frame's turn, stay put)
        elements = elements.map { if (it.id in selection && it.group != null) it.withGroup(null) else it }
        return true
    }

    /** Puts what's selected on top of everything else, keeping its own order. */
    fun bringToFront() = restack(front = true)

    /** Puts what's selected underneath everything else, keeping its own order. */
    fun sendToBack() = restack(front = false)

    /**
     * Moves the selection to the top or bottom of the pile (a partly selected stroke is cut, and
     * just its selected part moves). Returns false, adding no undo step, if nothing would change.
     */
    private fun restack(front: Boolean): Boolean {
        if (selection.isEmpty()) return false
        val (all, ids) = withSplitsApplied()
        val (picked, rest) = all.partition { it.id in ids }
        val out = if (front) rest + picked else picked + rest
        if (out.size == elements.size && out.indices.all { out[it] === elements[it] }) return false
        val angle = selectionAngle
        checkpoint()
        elements = out
        selection = ids
        selectionAngle = angle
        return true
    }

    /** The bounds of everything on the canvas, or null if it's empty. */
    fun contentBounds(): Box? = elements.map { it.bounds }.reduceOrNull { a, b -> a.union(b) }

    fun addImage(x: Float, y: Float, width: Float, height: Float, file: String): ImageBox {
        checkpoint()
        val image = ImageBox(newId(), x, y, width, height, file)
        elements = elements + image
        selection = setOf(image.id)
        return image
    }

    /** Adds an audio clip (selected, like a new picture). */
    fun addAudio(clip: AudioClip): AudioClip {
        checkpoint()
        elements = elements + clip
        selection = setOf(clip.id)
        return clip
    }

    private fun TextBox.withAutoWidth(maxWidth: Float): TextBox {
        val (w, h) = measure.measure(text, fontSize, maxWidth)
        return copy(width = w, height = h, wrapWidth = maxWidth)
    }

    /**
     * Fits every text box to this device's font, after loading. The phone draws text in Akkurat
     * and the desktop can't (it's licensed; it uses Arial, made as wide as Akkurat on average), so
     * a box sized on one can be a few percent too narrow on the other. A box that sizes itself to
     * its text is measured again at its [TextBox.wrapWidth] (its own width for boxes from before
     * v0.8.1); if that gives it more lines than it had where it was last laid out, it gets up to
     * [FONT_SLACK] more room to keep its lines. A box the user resized keeps its width and only its
     * height follows the text. Not an edit: nothing goes into undo, and nothing is saved until the
     * user changes something. Returns whether anything changed.
     */
    fun refitText(): Boolean {
        var changed = false
        val out = elements.map { e ->
            if (e !is TextBox) return@map e
            val fitted = if (e.autoWidth) {
                val wrap = e.wrapWidth ?: e.width
                val had = lines(e.height, e.fontSize)
                var (w, h) = measure.measure(e.text, e.fontSize, wrap)
                if (lines(h, e.fontSize) > had) {
                    val (w2, h2) = measure.measure(e.text, e.fontSize, wrap * FONT_SLACK + e.fontSize * 0.5f)
                    if (lines(h2, e.fontSize) < lines(h, e.fontSize)) { w = w2; h = h2 }
                }
                e.copy(width = w, height = h, wrapWidth = wrap)
            } else {
                remeasure(e)
            }
            if (fitted != e) changed = true
            fitted
        }
        if (changed) elements = out
        return changed
    }

    private fun lines(height: Float, fontSize: Float) = (height / (fontSize * LINE_HEIGHT)).roundToInt()

    private fun remeasure(t: TextBox): TextBox {
        val (_, h) = measure.measure(t.text, t.fontSize, t.width)
        return t.copy(height = h)
    }

    companion object {
        const val MAX_UNDO = 100
        const val MIN_SIZE = 12f
        /** Text line height, in font sizes (both apps lay text out at 1.25em). */
        const val LINE_HEIGHT = 1.25f
        /** How much wider a self-sizing text box may get to keep its lines in another font. */
        const val FONT_SLACK = 1.12f

        fun newId(): String = UUID.randomUUID().toString()

        /** The box after dragging [handle] by (dx, dy). Corners keep the proportions. */
        fun resizedBox(from: Box, handle: Handle, dx: Float, dy: Float): Box {
            var l = from.left; var t = from.top; var r = from.right; var b = from.bottom
            if (handle.isCorner) {
                // Scale uniformly so the corner lands as close to the finger as it can: the
                // finger's spot projected onto the diagonal from the opposite corner. This changes
                // smoothly however the finger wanders (picking whichever of x or y moved further
                // used to jump between the two).
                val w = max(from.width, MIN_SIZE); val h = max(from.height, MIN_SIZE)
                val px = w + handle.dx * dx
                val py = h + handle.dy * dy
                val projected = (px * w + py * h) / (w * w + h * h)
                // the longer side never gets smaller than MIN_SIZE (so a flat line can still shrink)
                val s = max(projected, MIN_SIZE / max(max(from.width, from.height), MIN_SIZE))
                val nw = from.width * s; val nh = from.height * s
                if (handle.dx < 0) l = r - nw else r = l + nw
                if (handle.dy < 0) t = b - nh else b = t + nh
            } else {
                if (handle.dx < 0) l = min(l + dx, r - MIN_SIZE)
                if (handle.dx > 0) r = max(r + dx, l + MIN_SIZE)
                if (handle.dy < 0) t = min(t + dy, b - MIN_SIZE)
                if (handle.dy > 0) b = max(b + dy, t + MIN_SIZE)
            }
            return Box(l, t, r, b)
        }

        /** Adds points along long gaps so the eraser can cut anywhere along a stroke. */
        fun densify(points: List<Float>, spacing: Float): List<Float> {
            if (points.size < 4) return points
            val out = ArrayList<Float>(points.size)
            out += points[0]; out += points[1]
            var i = 2
            while (i + 1 < points.size) {
                val ax = out[out.size - 2]; val ay = out[out.size - 1]
                val bx = points[i]; val by = points[i + 1]
                val d = dist(ax, ay, bx, by)
                val steps = (d / spacing).toInt()
                for (s in 1 until steps) {
                    val f = s.toFloat() / steps
                    out += ax + (bx - ax) * f; out += ay + (by - ay) * f
                }
                out += bx; out += by
                i += 2
            }
            return out
        }
    }
}
