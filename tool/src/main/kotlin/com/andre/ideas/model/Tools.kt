package com.andre.ideas.model

import kotlin.math.abs
import kotlin.math.round

// The editor's tools and limits, shared by the phone and the desktop app so the two never drift.

enum class Tool { Select, Text, Brush, Shape, Marquee }

enum class MarqueeKind { Rectangle, Oval, Lasso }

/** What the text button makes: plain text, a bulleted list or a checklist (they share the button). */
enum class TextKind { Text, Bullets, Checklist }

/** The shapes in the order the shape bar shows them. */
val SHAPE_ORDER = listOf(ShapeKind.Rectangle, ShapeKind.Oval, ShapeKind.Polygon, ShapeKind.Freeform, ShapeKind.Line, ShapeKind.Arrow)

/** A text box being typed into on the canvas. [id] is null for a new one. */
data class TextEdit(
    val id: String?,
    val x: Float,
    val y: Float,
    val fontSize: Float,
    /** Wrap width for a box that sizes itself to its text. */
    val maxWidth: Float,
    /** Set for a box whose width the user chose by resizing it. */
    val fixedWidth: Float?,
    /** Degrees clockwise about (x, y). */
    val rotation: Float = 0f,
) {
    val layoutWidth get() = fixedWidth ?: maxWidth
}

/** Sizes, zoom and timings the two editors share. Sizes are canvas units. */
object Limits {
    const val MIN_SCALE = 0.2f
    const val MAX_SCALE = 5f
    /** How far show-all zooms in to frame a small selection. */
    const val SELECTION_FIT_MAX = 2f

    const val MIN_BRUSH = 2f
    const val MAX_BRUSH = 48f
    const val MIN_LINE = 1f
    const val MAX_LINE = 32f

    /** A turned selection clicks onto 0/90/180/270 degrees within this many degrees. */
    const val SNAP_DEGREES = 5f
    const val DOUBLE_TAP_MILLIS = 350L
    /** How long to hold a list item still before it can be dragged up or down. */
    const val HOLD_ITEM_MILLIS = 350L
    /** Recordings shorter than this are dropped (a quick double tap on the button). */
    const val MIN_CLIP_MILLIS = 500L
    /** Starting a clip this near its end plays it from the start again. */
    const val END_SLACK_MILLIS = 250L

    // what a new canvas starts with, the first time the tool is opened
    const val DEFAULT_BRUSH = 8f
    const val DEFAULT_TEXT = 44f
    const val DEFAULT_LINE = 4f
    const val DEFAULT_SIDES = 5
}

/** Clicks onto square angles (0, 90, 180, 270) when within [Limits.SNAP_DEGREES] of one. */
fun snapAngle(degrees: Float): Float {
    val nearest = round(degrees / 90f) * 90f
    return if (abs(degrees - nearest) <= Limits.SNAP_DEGREES) nearest else degrees
}
