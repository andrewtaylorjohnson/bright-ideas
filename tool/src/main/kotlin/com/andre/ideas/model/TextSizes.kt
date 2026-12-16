package com.andre.ideas.model

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The text sizes the size sliders snap to (canvas units): steps of 4 for small text, wider steps
 * for headings, like a word processor's size list. Every size gets an equal share of the slider,
 * so each is easy to land on, and boxes are easy to match.
 */
object TextSizes {
    val STOPS = listOf(16f, 20f, 24f, 28f, 32f, 36f, 40f, 44f, 48f, 56f, 64f, 72f, 80f, 96f, 112f, 128f, 144f, 160f)

    val MIN get() = STOPS.first()
    val MAX get() = STOPS.last()

    /**
     * Where [size] sits along the slider, from 0 (smallest) to `STOPS.size - 1` (largest). A size
     * between two stops (from before sizes snapped) sits in proportion between them.
     */
    fun position(size: Float): Float {
        if (size <= MIN) return 0f
        if (size >= MAX) return (STOPS.size - 1).toFloat()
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
