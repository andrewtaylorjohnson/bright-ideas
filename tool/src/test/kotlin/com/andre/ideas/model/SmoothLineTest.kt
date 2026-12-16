package com.andre.ideas.model

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmoothLineTest {
    private fun ys(points: List<Float>) = points.filterIndexed { i, _ -> i % 2 == 1 }

    @Test
    fun keepsBothEnds() {
        val raw = (0..40).flatMap { k -> listOf(k * 5f, if (k % 2 == 0) 0f else 3f) }
        val s = smoothLine(raw, 4f)
        assertEquals(listOf(raw[0], raw[1]), s.take(2))
        assertEquals(raw.takeLast(2), s.takeLast(2))
    }

    @Test
    fun calmsAWobble() {
        // a line along y = 0 that wobbles up and down by 3 units every 5
        val raw = (0..40).flatMap { k -> listOf(k * 5f, if (k % 2 == 0) 0f else 3f) }
        val s = smoothLine(raw, 4f)
        // away from the ends, the smoothed line stays near the middle of the wobble
        val middle = ys(s).drop(10).dropLast(10)
        assertTrue(middle.all { abs(it - 1.5f) < 1f }, "still wobbly: $middle")
    }

    @Test
    fun roundsASharpCorner() {
        // two straight sides meeting at a right angle, sampled every 25 like a fast finger
        val raw = (0..4).flatMap { listOf(it * 25f, 0f) } + (1..4).flatMap { listOf(100f, it * 25f) }
        val s = smoothLine(raw, 4f)
        // nothing passes exactly through the corner any more, but the curve stays close to it
        val nearest = s.chunked(2).minOf { (x, y) -> dist(x, y, 100f, 0f) }
        assertTrue(nearest > 1f && nearest < 10f, "corner distance $nearest")
    }

    @Test
    fun leavesAStraightLineStraight() {
        val raw = (0..50).flatMap { k -> listOf(k * 2f, k * 1f) }
        val s = smoothLine(raw, 4f)
        s.chunked(2).forEach { (x, y) -> assertTrue(abs(y - x / 2f) < 0.01f) }
    }

    @Test
    fun shortLinesAndDotsAreUntouched() {
        assertEquals(listOf(5f, 5f), smoothLine(listOf(5f, 5f), 4f))
        assertEquals(listOf(0f, 0f, 1f, 1f), smoothLine(listOf(0f, 0f, 1f, 1f), 4f))
        // three points all within the gap become just the two ends
        assertEquals(listOf(0f, 0f, 2f, 0f), smoothLine(listOf(0f, 0f, 1f, 0f, 2f, 0f), 4f))
    }
}
