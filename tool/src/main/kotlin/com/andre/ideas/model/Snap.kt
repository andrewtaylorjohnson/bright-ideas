package com.andre.ideas.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A straight guide line drawn while a moved selection is snapped, in canvas coordinates. */
data class Guide(val x1: Float, val y1: Float, val x2: Float, val y2: Float)

/** How far to nudge a moved box so it lines up, and the guides that show what it lined up with. */
data class Snapped(val dx: Float, val dy: Float, val guides: List<Guide>)

/**
 * Light snapping for moves. Sides line up with sides (left or right with left or right, top or
 * bottom with top or bottom) and centres with centres, when within [threshold]. x and y snap
 * separately, each to the nearest match.
 *
 * Only close neighbours pull: [neighbours] keeps, on each side of [moving] (above, below, left,
 * right), just the nearest thing within [reach], plus anything [moving] overlaps. So a title moved
 * above a block of text lines up with the text, not with whatever sits below the text.
 * Pure, so both apps share it and it's unit-tested.
 */
fun snapMove(moving: Box, others: List<Box>, threshold: Float, reach: Float): Snapped {
    if (threshold <= 0f) return Snapped(0f, 0f, emptyList())
    val candidates = neighbours(moving, others, reach, threshold)

    var bestX: Float? = null
    var bestY: Float? = null
    for (o in candidates) {
        for ((m, t) in xPairs(moving, o)) {
            val d = t - m
            if (abs(d) <= threshold && (bestX == null || abs(d) < abs(bestX))) bestX = d
        }
        for ((m, t) in yPairs(moving, o)) {
            val d = t - m
            if (abs(d) <= threshold && (bestY == null || abs(d) < abs(bestY))) bestY = d
        }
    }
    val moved = moving.offset(bestX ?: 0f, bestY ?: 0f)

    // a guide for every side or centre that now lines up exactly, spanning both boxes
    val eps = 0.01f
    val guides = mutableListOf<Guide>()
    for (o in candidates) {
        if (bestX != null) for ((m, t) in xPairs(moved, o)) if (abs(t - m) < eps) {
            guides += Guide(m, min(moved.top, o.top), m, max(moved.bottom, o.bottom))
        }
        if (bestY != null) for ((m, t) in yPairs(moved, o)) if (abs(t - m) < eps) {
            guides += Guide(min(moved.left, o.left), m, max(moved.right, o.right), m)
        }
    }
    return Snapped(bestX ?: 0f, bestY ?: 0f, guides.distinct())
}

/** What may line up on x: sides with sides, centre with centre. */
private fun xPairs(m: Box, o: Box) = listOf(
    m.left to o.left, m.left to o.right, m.right to o.left, m.right to o.right, m.centerX to o.centerX,
)

private fun yPairs(m: Box, o: Box) = listOf(
    m.top to o.top, m.top to o.bottom, m.bottom to o.top, m.bottom to o.bottom, m.centerY to o.centerY,
)

private enum class Side { Overlap, Above, Below, Left, Right }

/**
 * The boxes [moving] may snap to: everything it overlaps, and on each side the nearest box within
 * [reach] (and any others no more than [slack] further, so two things side by side both count).
 * A box mostly above or below counts as above or below, else left or right.
 */
internal fun neighbours(moving: Box, others: List<Box>, reach: Float, slack: Float): List<Box> {
    data class Near(val box: Box, val side: Side, val gap: Float)
    val near = others.mapNotNull { o ->
        val gx = max(0f, max(o.left - moving.right, moving.left - o.right))
        val gy = max(0f, max(o.top - moving.bottom, moving.top - o.bottom))
        val gap = sqrt(gx * gx + gy * gy)
        if (gap > reach) return@mapNotNull null
        val side = when {
            gx == 0f && gy == 0f -> Side.Overlap
            gy >= gx -> if (o.bottom <= moving.top) Side.Above else Side.Below
            else -> if (o.right <= moving.left) Side.Left else Side.Right
        }
        Near(o, side, gap)
    }
    return near.groupBy { it.side }.flatMap { (side, list) ->
        if (side == Side.Overlap) list.map { it.box }
        else {
            val nearest = list.minOf { it.gap }
            list.filter { it.gap <= nearest + slack }.map { it.box }
        }
    }
}
