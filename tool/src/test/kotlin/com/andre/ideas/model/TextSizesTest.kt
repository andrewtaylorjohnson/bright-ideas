package com.andre.ideas.model

import kotlin.test.Test
import kotlin.test.assertEquals

class TextSizesTest {
    @Test
    fun positionsAndStopsRoundTrip() {
        TextSizes.STOPS.forEachIndexed { i, s ->
            assertEquals(i.toFloat(), TextSizes.position(s))
            assertEquals(s, TextSizes.at(i.toFloat()))
        }
        assertEquals(44f, TextSizes.at(7.4f))
        assertEquals(48f, TextSizes.at(7.6f))
        assertEquals(16f, TextSizes.at(-3f))
        assertEquals(160f, TextSizes.at(99f))
    }

    @Test
    fun anOldInBetweenSizeSitsBetweenItsStops() {
        assertEquals(8.5f, TextSizes.position(52f)) // halfway from 48 to 56
        assertEquals(48f, TextSizes.nearest(49.5f))
    }

    @Test
    fun stepsGoToTheNextStop() {
        assertEquals(48f, TextSizes.larger(44f))
        assertEquals(56f, TextSizes.larger(50f))
        assertEquals(48f, TextSizes.smaller(50f))
        assertEquals(40f, TextSizes.smaller(44f))
        assertEquals(160f, TextSizes.larger(160f))
        assertEquals(16f, TextSizes.smaller(16f))
    }

    @Test
    fun brushSizesAreTenStepsFromTheThinnestToTheThickest() {
        assertEquals(10, BrushSizes.STOPS.size)
        assertEquals(Limits.MIN_BRUSH, BrushSizes.MIN)
        assertEquals(Limits.MAX_BRUSH, BrushSizes.MAX)
        assert(Limits.DEFAULT_BRUSH in BrushSizes.STOPS)
        assertEquals(8f, BrushSizes.at(BrushSizes.position(8f)))
        assertEquals(12f, BrushSizes.at(3.6f))
        assertEquals(3.5f, BrushSizes.position(10f)) // halfway from 8 to 12
    }

    @Test
    fun lineSizesAreTenStepsFromTheThinnestToTheThickest() {
        assertEquals(10, LineSizes.STOPS.size)
        assertEquals(Limits.MIN_LINE, LineSizes.MIN)
        assertEquals(Limits.MAX_LINE, LineSizes.MAX)
        assert(Limits.DEFAULT_LINE in LineSizes.STOPS)
        assertEquals(LineSizes.STOPS, LineSizes.STOPS.sorted())
    }
}
