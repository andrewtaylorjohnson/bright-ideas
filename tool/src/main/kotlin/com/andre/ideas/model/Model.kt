package com.andre.ideas.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A canvas whose file is there but can't be read: damaged, or saved by a newer version. */
class UnreadableCanvas(cause: Throwable) : Exception("it can't be read (damaged, or from a newer version)", cause)

/** An axis-aligned rectangle in canvas ("world") coordinates. */
@Serializable
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f

    fun contains(x: Float, y: Float) = x in left..right && y in top..bottom

    fun intersects(o: Box) = left <= o.right && o.left <= right && top <= o.bottom && o.top <= bottom

    fun inflate(by: Float) = Box(left - by, top - by, right + by, bottom + by)

    fun union(o: Box) = Box(min(left, o.left), min(top, o.top), max(right, o.right), max(bottom, o.bottom))

    fun offset(dx: Float, dy: Float) = Box(left + dx, top + dy, right + dx, bottom + dy)

    /** Maps x from this box onto [to], proportionally. */
    fun mapX(x: Float, to: Box) = if (width == 0f) to.left + (x - left) else to.left + (x - left) * (to.width / width)
    fun mapY(y: Float, to: Box) = if (height == 0f) to.top + (y - top) else to.top + (y - top) * (to.height / height)

    companion object {
        fun of(x1: Float, y1: Float, x2: Float, y2: Float) = Box(min(x1, x2), min(y1, y2), max(x1, x2), max(y1, y2))
    }
}

/**
 * A box turned [angle] degrees clockwise about the canvas origin: [local] is the box measured
 * along the turned axes. A selection's frame turns with what's selected.
 */
data class OrientedBox(val local: Box, val angle: Float) {
    /** A point on the turned axes, back in canvas coordinates. */
    fun toWorld(lx: Float, ly: Float) = rotateVector(lx, ly, angle)

    /** The frame's centre, in canvas coordinates. */
    val center get() = toWorld(local.centerX, local.centerY)
}

/**
 * What a marquee drag covers: the dragged [box], the oval that fits inside it, or a hand-drawn
 * [lasso] (x, y pairs, closed back to the start). For a lasso, [box] is its bounds.
 */
data class Area(val box: Box, val oval: Boolean = false, val lasso: List<Float>? = null) {
    fun contains(x: Float, y: Float): Boolean {
        if (lasso != null) return box.contains(x, y) && pointInPolygon(x, y, lasso)
        if (!oval) return box.contains(x, y)
        val rx = box.width / 2f; val ry = box.height / 2f
        if (rx <= 0f || ry <= 0f) return false
        val nx = (x - box.centerX) / rx; val ny = (y - box.centerY) / ry
        return nx * nx + ny * ny <= 1f
    }

    /**
     * True if all of [b] is inside. The rectangle and oval are convex, so checking the corners
     * is enough; a lasso also mustn't cut through the box anywhere.
     */
    fun containsBox(b: Box): Boolean {
        val corners = contains(b.left, b.top) && contains(b.right, b.top) &&
            contains(b.left, b.bottom) && contains(b.right, b.bottom)
        if (!corners || lasso == null) return corners
        val n = lasso.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            if (segmentHitsBox(lasso[i * 2], lasso[i * 2 + 1], lasso[j * 2], lasso[j * 2 + 1], b)) return false
        }
        return true
    }

    /** True if at least [share] of [points] (x, y pairs) are inside. */
    fun coversMost(points: List<Float>, share: Float = 0.7f): Boolean {
        val n = points.size / 2
        if (n == 0) return false
        var inside = 0
        for (i in 0 until n) if (contains(points[i * 2], points[i * 2 + 1])) inside++
        return inside >= n * share
    }

    /** Where the segment from a to b crosses the edge (one end in, one out). */
    fun crossing(ax: Float, ay: Float, bx: Float, by: Float): Pair<Float, Float> {
        val aIn = contains(ax, ay)
        var lo = 0f; var hi = 1f
        repeat(20) {
            val m = (lo + hi) / 2f
            if (contains(ax + (bx - ax) * m, ay + (by - ay) * m) == aIn) lo = m else hi = m
        }
        val t = (lo + hi) / 2f
        return (ax + (bx - ax) * t) to (ay + (by - ay) * t)
    }

    companion object {
        /** A lasso through [points] (x, y pairs), or null if it's too small to mean anything. */
        fun lasso(points: List<Float>): Area? {
            if (points.size < 6) return null
            return Area(boundsOf(points), lasso = points)
        }
    }
}

/** Anything placed on the canvas. Later elements are drawn on top. */
@Serializable
sealed interface Element {
    val id: String
    val bounds: Box

    fun moved(dx: Float, dy: Float): Element

    /** The same element under a new id (for pasting copies). */
    fun withId(newId: String): Element

    /**
     * The group this element belongs to, or null. Elements sharing a group are selected, moved
     * and copied together. Groups are flat: grouping groups merges them into one.
     */
    val group: String?

    /** The same element in another group (null: in none). */
    fun withGroup(group: String?): Element

    /** Re-maps this element from the group box [from] onto [to] (used for resizing a selection). */
    fun transformed(from: Box, to: Box): Element

    /** Turns this element [degrees] clockwise about (cx, cy) (used for rotating a selection). */
    fun rotated(cx: Float, cy: Float, degrees: Float): Element

    /** Points spread over the element, to judge how much of it a lasso covers. */
    fun samples(): List<Float>

    /** The element's own turn in degrees, or null if it has none (brush strokes, lines, arrows). */
    val turn: Float? get() = null
}

/**
 * Shared by [TextBox] and [ImageBox]: a [width] x [height] rectangle whose top-left corner is
 * at (x, y), turned [rotation] degrees clockwise about that corner.
 */
private fun rectCorners(x: Float, y: Float, width: Float, height: Float, rotation: Float) =
    listOf(0f, 0f, width, 0f, width, height, 0f, height).chunked(2).flatMap { (dx, dy) ->
        val (rx, ry) = rotateVector(dx, dy, rotation)
        listOf(x + rx, y + ry)
    }

/**
 * Where the top-left corner of a [rotation]-degree rectangle goes when its rotated box is mapped
 * from [from] onto [to]. Rotated boxes keep their proportions (scaled by the average stretch),
 * since squashing them sideways would skew them. Returns (x, y, scale).
 */
private fun rotatedTransform(
    x: Float, y: Float, width: Float, height: Float, rotation: Float, from: Box, to: Box,
): Triple<Float, Float, Float> {
    val sx = if (from.width == 0f) 1f else to.width / from.width
    val sy = if (from.height == 0f) 1f else to.height / from.height
    val s = (abs(sx) + abs(sy)) / 2f
    val (hx, hy) = rotateVector(width / 2f, height / 2f, rotation)
    val ncx = from.mapX(x + hx, to); val ncy = from.mapY(y + hy, to)
    val (nhx, nhy) = rotateVector(width * s / 2f, height * s / 2f, rotation)
    return Triple(ncx - nhx, ncy - nhy, s)
}

/** A 5 x 5 grid over the four-cornered shape [c] (x, y pairs, clockwise from top-left). */
private fun quadGrid(c: List<Float>): List<Float> {
    val out = ArrayList<Float>(50)
    for (i in 0..4) for (j in 0..4) {
        val u = i / 4f; val v = j / 4f
        val topX = c[0] + (c[2] - c[0]) * u; val topY = c[1] + (c[3] - c[1]) * u
        val botX = c[6] + (c[4] - c[6]) * u; val botY = c[7] + (c[5] - c[7]) * u
        out += topX + (botX - topX) * v; out += topY + (botY - topY) * v
    }
    return out
}

/** A brush stroke. [points] holds x, y pairs. */
@Serializable
@SerialName("stroke")
data class Stroke(
    override val id: String,
    val points: List<Float>,
    val width: Float,
    override val group: String? = null,
) : Element {
    override val bounds: Box by lazy { boundsOf(points).inflate(width / 2f) }

    val pointCount get() = points.size / 2

    override fun withId(newId: String) = copy(id = newId)
    override fun withGroup(group: String?) = copy(group = group)

    override fun moved(dx: Float, dy: Float) =
        copy(points = points.mapIndexed { i, v -> if (i % 2 == 0) v + dx else v + dy })

    override fun transformed(from: Box, to: Box): Stroke {
        val sx = if (from.width == 0f) 1f else to.width / from.width
        val sy = if (from.height == 0f) 1f else to.height / from.height
        return copy(
            points = points.mapIndexed { i, v -> if (i % 2 == 0) from.mapX(v, to) else from.mapY(v, to) },
            width = max(0.5f, width * (abs(sx) + abs(sy)) / 2f),
        )
    }

    override fun rotated(cx: Float, cy: Float, degrees: Float) = copy(points = rotatePoints(points, cx, cy, degrees))

    override fun samples() = points

    /** Shortest distance from (x, y) to the stroke's centre line. */
    fun distanceTo(x: Float, y: Float) = polylineDistance(x, y, points)
}

/** New kinds go at the end: canvases store the name, and older copies of the tool can't read new ones. */
enum class ShapeKind { Rectangle, Oval, Line, Polygon, Arrow, Freeform }

/**
 * A drawn shape. For [ShapeKind.Rectangle], [ShapeKind.Oval] and [ShapeKind.Polygon], [points]
 * holds two opposite corners of its box. A [ShapeKind.Line] holds its two ends, and an
 * [ShapeKind.Arrow] the whole hand-drawn curve, with the head at the last point. A
 * [ShapeKind.Freeform] polygon holds its corners in order (tapped one by one); it closes back to
 * the first.
 */
@Serializable
@SerialName("shape")
data class Shape(
    override val id: String,
    val kind: ShapeKind,
    val points: List<Float>,
    val width: Float,
    val filled: Boolean = false,
    val sides: Int = 5,
    /** Degrees clockwise about the box's centre. Only box shapes use it; lines turn their points. */
    val rotation: Float = 0f,
    override val group: String? = null,
) : Element {
    val isBoxShape get() = kind == ShapeKind.Rectangle || kind == ShapeKind.Oval || kind == ShapeKind.Polygon
    /** Has an inside: can be filled, and an outlined one is picked from inside. */
    val isClosed get() = isBoxShape || kind == ShapeKind.Freeform
    override val turn get() = if (isBoxShape) rotation else null
    /** The box before [rotation]. */
    val box get() = boundsOf(points)

    override val bounds: Box by lazy {
        val reach = if (kind == ShapeKind.Arrow) max(width / 2f, arrowHeadLength(width)) else width / 2f
        (if (isBoxShape && rotation != 0f) boundsOf(outline()) else box).inflate(reach)
    }

    override fun rotated(cx: Float, cy: Float, degrees: Float): Shape {
        if (!isBoxShape) return copy(points = rotatePoints(points, cx, cy, degrees))
        val b = box
        val (ncx, ncy) = rotatePoint(b.centerX, b.centerY, cx, cy, degrees)
        return moved(ncx - b.centerX, ncy - b.centerY).copy(rotation = normalizeDegrees(rotation + degrees))
    }

    /** The box's four corners after [rotation], clockwise from top-left. */
    fun corners(): List<Float> = box.let { b ->
        rotatePoints(listOf(b.left, b.top, b.right, b.top, b.right, b.bottom, b.left, b.bottom), b.centerX, b.centerY, rotation)
    }

    override fun samples() = if (isBoxShape) quadGrid(corners()) else points

    override fun withId(newId: String) = copy(id = newId)
    override fun withGroup(group: String?) = copy(group = group)

    override fun moved(dx: Float, dy: Float) =
        copy(points = points.mapIndexed { i, v -> if (i % 2 == 0) v + dx else v + dy })

    override fun transformed(from: Box, to: Box): Shape {
        val sx = if (from.width == 0f) 1f else to.width / from.width
        val sy = if (from.height == 0f) 1f else to.height / from.height
        if (isBoxShape && rotation != 0f) {
            val b = box
            val (x, y, s) = rotatedTransform(b.left, b.top, b.width, b.height, 0f, from, to)
            // the box turns about its centre, so map the centre and keep the proportions
            return copy(
                points = listOf(x, y, x + b.width * s, y + b.height * s),
                width = max(0.5f, width * s),
            )
        }
        return copy(
            points = points.mapIndexed { i, v -> if (i % 2 == 0) from.mapX(v, to) else from.mapY(v, to) },
            width = max(0.5f, width * (abs(sx) + abs(sy)) / 2f),
        )
    }

    /**
     * The closed outline of a box shape or freeform polygon as x, y pairs (an oval is
     * approximated), or the line itself for a line or arrow.
     */
    fun outline(): List<Float> {
        val b = box
        val flat = when (kind) {
            ShapeKind.Line, ShapeKind.Arrow, ShapeKind.Freeform -> return points
            ShapeKind.Rectangle -> listOf(b.left, b.top, b.right, b.top, b.right, b.bottom, b.left, b.bottom)
            ShapeKind.Oval -> (0 until 48).flatMap { k ->
                val a = k * 2.0 * PI / 48
                listOf(b.centerX + b.width / 2f * cos(a).toFloat(), b.centerY + b.height / 2f * sin(a).toFloat())
            }
            ShapeKind.Polygon -> polygonPoints(b, sides)
        }
        return if (rotation == 0f) flat else rotatePoints(flat, b.centerX, b.centerY, rotation)
    }

    fun hits(x: Float, y: Float, tolerance: Float): Boolean {
        if (!bounds.inflate(tolerance).contains(x, y)) return false
        val o = outline()
        if (isClosed && filled && pointInPolygon(x, y, o)) return true
        val closed = if (isClosed) o + listOf(o[0], o[1]) else o
        if (polylineDistance(x, y, closed) <= width / 2f + tolerance) return true
        return kind == ShapeKind.Arrow && arrowHead()?.let { h ->
            pointInPolygon(x, y, h) || polylineDistance(x, y, h + listOf(h[0], h[1])) <= tolerance
        } == true
    }

    /** Is (x, y) inside a closed shape's outline (filled or not)? Lines and arrows have no inside. */
    fun encloses(x: Float, y: Float): Boolean =
        isClosed && bounds.contains(x, y) && pointInPolygon(x, y, outline())

    /** The arrow's head as a triangle (tip first), or null if the arrow has no length. */
    fun arrowHead(): List<Float>? {
        if (kind != ShapeKind.Arrow || points.size < 4) return null
        val len = arrowHeadLength(width)
        val tx = points[points.size - 2]; val ty = points[points.size - 1]
        // aim along the end of the curve, not just its last tiny segment
        var i = points.size - 4
        while (i > 0 && dist(points[i], points[i + 1], tx, ty) < len * 0.8f) i -= 2
        val dx = tx - points[i]; val dy = ty - points[i + 1]
        val d = sqrt(dx * dx + dy * dy)
        if (d == 0f) return null
        val ux = dx / d; val uy = dy / d
        val bx = tx - ux * len; val by = ty - uy * len
        val half = len * 0.55f
        return listOf(tx, ty, bx - uy * half, by + ux * half, bx + uy * half, by - ux * half)
    }

    /** The arrow's line, stopped where the head starts so it doesn't poke through the tip. */
    fun arrowShaft(): List<Float> {
        val head = arrowHead() ?: return points
        val bx = (head[2] + head[4]) / 2f; val by = (head[3] + head[5]) / 2f
        val tx = head[0]; val ty = head[1]
        val len = dist(bx, by, tx, ty)
        val out = ArrayList<Float>(points.size)
        var i = 0
        while (i + 1 < points.size - 2) {
            if (dist(points[i], points[i + 1], tx, ty) > len) { out += points[i]; out += points[i + 1] }
            i += 2
        }
        if (out.isEmpty()) { out += points[0]; out += points[1] }
        out += bx; out += by
        return out
    }

    companion object {
        const val MIN_SIDES = 3
        const val MAX_SIDES = 8

        fun arrowHeadLength(width: Float) = 10f + width * 2.5f

        /** A regular polygon with [sides], one corner pointing up, stretched to fill [box]. */
        fun polygonPoints(box: Box, sides: Int): List<Float> {
            val n = sides.coerceIn(MIN_SIDES, MAX_SIDES)
            val unit = (0 until n).flatMap { k ->
                val a = -PI / 2 + k * 2.0 * PI / n
                listOf(cos(a).toFloat(), sin(a).toFloat())
            }
            val u = boundsOf(unit)
            return unit.mapIndexed { i, v -> if (i % 2 == 0) u.mapX(v, box) else u.mapY(v, box) }
        }
    }
}

/**
 * A text box. [height] is measured from the text (see [TextMeasure]); [autoWidth] stays true
 * until the user resizes the box sideways, so short text stays snug in its box.
 */
@Serializable
@SerialName("text")
data class TextBox(
    override val id: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val fontSize: Float,
    val text: String,
    val autoWidth: Boolean = true,
    /** Degrees clockwise about the top-left corner (x, y). */
    val rotation: Float = 0f,
    /**
     * For an [autoWidth] box: the width its text wraps at. [width] is then just how wide the text
     * came out in this device's font, so the phone (Akkurat) and the desktop (another font) each
     * fit the box to their own font without wrapping it differently (see [CanvasEditor.refitText]).
     * Null in boxes saved before v0.8.1.
     */
    val wrapWidth: Float? = null,
    override val group: String? = null,
) : Element {
    override val bounds get() = if (rotation == 0f) Box(x, y, x + width, y + height) else boundsOf(corners())
    override val turn get() = rotation

    fun corners() = rectCorners(x, y, width, height, rotation)

    /** Is (px, py) on the box, give or take [tolerance]? Works when it's rotated too. */
    fun covers(px: Float, py: Float, tolerance: Float): Boolean {
        val (lx, ly) = rotateVector(px - x, py - y, -rotation)
        return Box(0f, 0f, width, height).inflate(tolerance).contains(lx, ly)
    }

    override fun withId(newId: String) = copy(id = newId)
    override fun withGroup(group: String?) = copy(group = group)

    override fun moved(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)

    override fun rotated(cx: Float, cy: Float, degrees: Float): TextBox {
        val (nx, ny) = rotatePoint(x, y, cx, cy, degrees)
        return copy(x = nx, y = ny, rotation = normalizeDegrees(rotation + degrees))
    }

    override fun samples() = quadGrid(corners())

    override fun transformed(from: Box, to: Box): TextBox {
        if (rotation != 0f) {
            val (nx, ny, s) = rotatedTransform(x, y, width, height, rotation, from, to)
            return copy(
                x = nx, y = ny, width = width * s, height = height * s, fontSize = max(4f, fontSize * s),
                wrapWidth = wrapWidth?.let { it * s },
            )
        }
        val l = from.mapX(x, to); val r = from.mapX(x + width, to)
        val t = from.mapY(y, to); val b = from.mapY(y + height, to)
        val sy = if (height == 0f) 1f else (b - t) / height
        val sx = if (width == 0f) 1f else (r - l) / width
        // An up/down-only stretch grows the letters; the width grows with them, so the text keeps
        // its line breaks instead of rewrapping (which made the height jump about under the finger).
        val upDownOnly = abs(sx - 1f) < 0.001f && abs(sy - 1f) >= 0.001f
        return copy(
            x = l, y = t, width = if (upDownOnly) width * sy else r - l, height = b - t,
            fontSize = max(4f, fontSize * sy),
            // a sideways-only stretch rewraps the text, so the width is now the user's choice
            autoWidth = autoWidth && (upDownOnly || abs(sx - sy) < 0.01f),
            wrapWidth = wrapWidth?.let { it * sy },
        )
    }
}

/** A photo, stored as [file] inside the canvas's own image folder. */
@Serializable
@SerialName("image")
data class ImageBox(
    override val id: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val file: String,
    /** Degrees clockwise about the top-left corner (x, y). */
    val rotation: Float = 0f,
    override val group: String? = null,
) : Element {
    override val bounds get() = if (rotation == 0f) Box(x, y, x + width, y + height) else boundsOf(corners())
    override val turn get() = rotation

    fun corners() = rectCorners(x, y, width, height, rotation)

    /** Is (px, py) on the picture, give or take [tolerance]? Works when it's rotated too. */
    fun covers(px: Float, py: Float, tolerance: Float): Boolean {
        val (lx, ly) = rotateVector(px - x, py - y, -rotation)
        return Box(0f, 0f, width, height).inflate(tolerance).contains(lx, ly)
    }

    override fun withId(newId: String) = copy(id = newId)
    override fun withGroup(group: String?) = copy(group = group)

    override fun moved(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)

    override fun rotated(cx: Float, cy: Float, degrees: Float): ImageBox {
        val (nx, ny) = rotatePoint(x, y, cx, cy, degrees)
        return copy(x = nx, y = ny, rotation = normalizeDegrees(rotation + degrees))
    }

    override fun samples() = quadGrid(corners())

    override fun transformed(from: Box, to: Box): ImageBox {
        if (rotation != 0f) {
            val (nx, ny, s) = rotatedTransform(x, y, width, height, rotation, from, to)
            return copy(x = nx, y = ny, width = width * s, height = height * s)
        }
        val l = from.mapX(x, to); val r = from.mapX(x + width, to)
        val t = from.mapY(y, to); val b = from.mapY(y + height, to)
        return copy(x = l, y = t, width = r - l, height = b - t)
    }
}

/** Everything saved for one canvas. The view (pan and zoom) is remembered too. */
@Serializable
data class CanvasDoc(
    val id: String,
    val elements: List<Element> = emptyList(),
    val viewX: Float = 0f,
    val viewY: Float = 0f,
    val viewScale: Float = 1f,
    /** The name the user typed, or null to name the canvas after its contents. */
    val name: String? = null,
    /** The [Folder] it's in, or null if it's loose on the main list. */
    val folder: String? = null,
) {
    val title get() = name?.takeIf { it.isNotBlank() } ?: canvasTitle(elements)
}

/** What the list of canvases shows. Kept in a small file beside each canvas so the list loads fast. */
@Serializable
data class CanvasMeta(
    val id: String,
    val title: String,
    val createdAt: Long,
    val modifiedAt: Long,
    /** A copy of [CanvasDoc.folder], so the list doesn't have to read every canvas. */
    val folder: String? = null,
)

/** The files in a canvas's media folder that [elements] use (pictures and audio clips). */
fun mediaFiles(elements: List<Element>): Set<String> = elements.mapNotNullTo(mutableSetOf()) {
    when (it) {
        is ImageBox -> it.file
        is AudioClip -> it.file
        else -> null
    }
}

/** Title for the list of canvases: the first line of the top-most text, or a fallback. */
fun canvasTitle(elements: List<Element>): String {
    val text = elements.filterIsInstance<TextBox>()
        .filter { it.text.isNotBlank() }
        .minWithOrNull(compareBy<TextBox>({ it.y }, { it.x }))
        ?.text?.lineSequence()?.map { withoutMarker(it) }?.firstOrNull { it.isNotBlank() }?.trim()
    if (text != null) return text.take(60)
    return when {
        elements.any { it is ImageBox } -> "Picture"
        elements.any { it is AudioClip } -> "Audio"
        elements.isNotEmpty() && elements.all { it is Shape } -> "Shapes"
        elements.isNotEmpty() -> "Sketch"
        else -> "Empty canvas"
    }
}

/** The vector (dx, dy) turned [degrees] clockwise (screen y points down). */
fun rotateVector(dx: Float, dy: Float, degrees: Float): Pair<Float, Float> {
    if (degrees == 0f) return dx to dy
    val r = degrees * PI / 180.0
    val c = cos(r).toFloat(); val s = sin(r).toFloat()
    return (dx * c - dy * s) to (dx * s + dy * c)
}

fun rotatePoint(x: Float, y: Float, cx: Float, cy: Float, degrees: Float): Pair<Float, Float> {
    val (dx, dy) = rotateVector(x - cx, y - cy, degrees)
    return (cx + dx) to (cy + dy)
}

/** x, y pairs turned [degrees] clockwise about (cx, cy). */
fun rotatePoints(points: List<Float>, cx: Float, cy: Float, degrees: Float): List<Float> {
    if (degrees == 0f) return points
    val r = degrees * PI / 180.0
    val c = cos(r).toFloat(); val s = sin(r).toFloat()
    val out = ArrayList<Float>(points.size)
    var i = 0
    while (i + 1 < points.size) {
        val dx = points[i] - cx; val dy = points[i + 1] - cy
        out += cx + dx * c - dy * s; out += cy + dx * s + dy * c
        i += 2
    }
    return out
}

/** An angle in degrees, brought into -180..180, and exactly 0 when it's within a hair of it. */
fun normalizeDegrees(d: Float): Float {
    var a = d % 360f
    if (a > 180f) a -= 360f
    if (a <= -180f) a += 360f
    return if (abs(a) < 0.01f) 0f else a
}

/** The bounds of x, y pairs. */
fun boundsOf(points: List<Float>): Box {
    var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
    var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
    var i = 0
    while (i + 1 < points.size) {
        val x = points[i]; val y = points[i + 1]
        if (x < l) l = x
        if (x > r) r = x
        if (y < t) t = y
        if (y > b) b = y
        i += 2
    }
    return Box(l, t, r, b)
}

/** Shortest distance from (x, y) to the line through [points] (x, y pairs). */
fun polylineDistance(x: Float, y: Float, points: List<Float>): Float {
    if (points.size < 4) return if (points.size < 2) Float.MAX_VALUE else dist(x, y, points[0], points[1])
    var best = Float.MAX_VALUE
    var i = 0
    while (i + 3 < points.size) {
        best = min(best, segmentDistance(x, y, points[i], points[i + 1], points[i + 2], points[i + 3]))
        i += 2
    }
    return best
}

/** Even-odd test: is (x, y) inside the closed polygon through [points]? */
fun pointInPolygon(x: Float, y: Float, points: List<Float>): Boolean {
    val n = points.size / 2
    var inside = false
    var j = n - 1
    for (i in 0 until n) {
        val xi = points[i * 2]; val yi = points[i * 2 + 1]
        val xj = points[j * 2]; val yj = points[j * 2 + 1]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
        j = i
    }
    return inside
}

/** Does the segment from a to b touch the box [r] anywhere? */
internal fun segmentHitsBox(ax: Float, ay: Float, bx: Float, by: Float, r: Box): Boolean {
    // Liang-Barsky clipping
    var t0 = 0f; var t1 = 1f
    val dx = bx - ax; val dy = by - ay
    val p = floatArrayOf(-dx, dx, -dy, dy)
    val q = floatArrayOf(ax - r.left, r.right - ax, ay - r.top, r.bottom - ay)
    for (k in 0 until 4) {
        if (p[k] == 0f) {
            if (q[k] < 0f) return false
        } else {
            val t = q[k] / p[k]
            if (p[k] < 0f) { if (t > t1) return false; if (t > t0) t0 = t }
            else { if (t < t0) return false; if (t < t1) t1 = t }
        }
    }
    return true
}

internal fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val dx = x1 - x2; val dy = y1 - y2
    return sqrt(dx * dx + dy * dy)
}

internal fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax; val dy = by - ay
    val len2 = dx * dx + dy * dy
    if (len2 == 0f) return dist(px, py, ax, ay)
    val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
    return dist(px, py, ax + t * dx, ay + t * dy)
}

/**
 * Lightly smooths a hand-drawn line ([points] as x, y pairs), keeping both ends where they were.
 * Three cheap steps, each one pass over the points:
 *  1. drop points closer than [gap] to the last one kept, so tiny finger wobbles don't count;
 *  2. average each point with its neighbours (1-2-1), which evens out the remaining jitter;
 *     no point moves more than [gap], so real corners survive this step;
 *  3. turn the corners into curves (a quadratic B-spline through the midpoints), sampled about
 *     every [gap], so a fast stroke with far-apart points doesn't look like a polygon.
 * [gap] is in canvas units; the caller passes a few screen pixels' worth, so the feel doesn't
 * change with the zoom.
 */
fun smoothLine(points: List<Float>, gap: Float): List<Float> {
    if (points.size < 6 || gap <= 0f) return points
    val n = points.size / 2

    // 1. thin
    val xs = ArrayList<Float>(n); val ys = ArrayList<Float>(n)
    xs += points[0]; ys += points[1]
    for (k in 1 until n - 1) {
        val x = points[k * 2]; val y = points[k * 2 + 1]
        if (dist(xs.last(), ys.last(), x, y) >= gap) { xs += x; ys += y }
    }
    val lx = points[points.size - 2]; val ly = points[points.size - 1]
    if (xs.size > 1 && dist(xs.last(), ys.last(), lx, ly) < gap / 2f) {
        xs[xs.size - 1] = lx; ys[ys.size - 1] = ly // too close to the end: let the end replace it
    } else {
        xs += lx; ys += ly
    }
    val m = xs.size
    if (m < 3) return listOf(xs[0], ys[0], lx, ly)

    // 2. average with neighbours, ends fixed. A point moves at most [gap]: this is for jitter,
    // and shouldn't flatten a real corner between far-apart points (step 3 rounds those).
    val ax = FloatArray(m); val ay = FloatArray(m)
    ax[0] = xs[0]; ay[0] = ys[0]; ax[m - 1] = xs[m - 1]; ay[m - 1] = ys[m - 1]
    for (k in 1 until m - 1) {
        var dx = (xs[k - 1] + xs[k + 1]) / 4f - xs[k] / 2f
        var dy = (ys[k - 1] + ys[k + 1]) / 4f - ys[k] / 2f
        val d = sqrt(dx * dx + dy * dy)
        if (d > gap) { dx *= gap / d; dy *= gap / d }
        ax[k] = xs[k] + dx; ay[k] = ys[k] + dy
    }

    // 3. curve from midpoint to midpoint, each averaged point pulling its curve towards it
    val out = ArrayList<Float>(m * 4)
    out += ax[0]; out += ay[0]
    var sx = ax[0]; var sy = ay[0] // where the current curve starts
    for (k in 1 until m - 1) {
        val cx = ax[k]; val cy = ay[k]
        val ex = if (k == m - 2) ax[m - 1] else (ax[k] + ax[k + 1]) / 2f
        val ey = if (k == m - 2) ay[m - 1] else (ay[k] + ay[k + 1]) / 2f
        val len = dist(sx, sy, cx, cy) + dist(cx, cy, ex, ey)
        val steps = (len / gap).toInt().coerceIn(1, 16)
        for (s in 1..steps) {
            val t = s.toFloat() / steps; val u = 1f - t
            out += u * u * sx + 2f * u * t * cx + t * t * ex
            out += u * u * sy + 2f * u * t * cy + t * t * ey
        }
        sx = ex; sy = ey
    }
    return out
}
