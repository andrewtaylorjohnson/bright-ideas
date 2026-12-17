package com.andre.ideas.model

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A list of sizes a slider snaps to (canvas units). Every size gets an equal share of the
 * slider, so each is easy to land on, and things are easy to match.
 */
open class SizeSteps(val STOPS: List<Float>) {
    val MIN get() = STOPS.first()
    val MAX get() = STOPS.last()
    /** The slider's last position (it runs from 0 to this). */
    val LAST get() = (STOPS.size - 1).toFloat()

    /**
     * Where [size] sits along the slider, from 0 (smallest) to [LAST] (largest). A size between
     * two stops (from before sizes snapped) sits in proportion between them.
     */
    fun position(size: Float): Float {
        if (size <= MIN) return 0f
        if (size >= MAX) return LAST
        val i = STOPS.indexOfLast { it <= size }
        val a = STOPS[i]; val b = STOPS[i + 1]
        return i + (size - a) / (b - a)
    }

    /** The size at a slider position (rounded to the nearest stop). */
    fun at(position: Float): Float = STOPS[position.roundToInt().coerceIn(0, STOPS.size - 1)]

    /** The nearest stop to [size]. */
    fun nearest(size: Float): Float = STOPS.minBy { abs(it - size) }

    /** The next size up from [size] (the largest stays put). */
    fun larger(size: Float): Float = STOPS.firstOrNull { it > size + 0.01f } ?: MAX

    /** The next size down from [size] (the smallest stays put). */
    fun smaller(size: Float): Float = STOPS.lastOrNull { it < size - 0.01f } ?: MIN
}

/** Text sizes: steps of 4 for small text, wider steps for headings, like a word processor's list. */
object TextSizes : SizeSteps(listOf(16f, 20f, 24f, 28f, 32f, 36f, 40f, 44f, 48f, 56f, 64f, 72f, 80f, 96f, 112f, 128f, 144f, 160f))

/** Brush (and eraser) sizes: ten steps from [Limits.MIN_BRUSH] to [Limits.MAX_BRUSH], finer at the thin end. */
object BrushSizes : SizeSteps(listOf(2f, 4f, 6f, 8f, 12f, 16f, 20f, 28f, 36f, 48f))

/** Line thicknesses (shapes, lines, arrows): ten steps from [Limits.MIN_LINE] to [Limits.MAX_LINE]. */
object LineSizes : SizeSteps(listOf(1f, 2f, 3f, 4f, 6f, 8f, 12f, 16f, 24f, 32f))
