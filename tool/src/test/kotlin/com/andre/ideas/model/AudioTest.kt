package com.andre.ideas.model

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AudioTest {
    private val clip = AudioClip("a", 100f, 200f, 550f, 100f, "x.wav", 10_000L, listOf(0f, 0.5f, 1f))

    @Test
    fun durationsReadLikeAClock() {
        assertEquals("0:00", formatDuration(0))
        assertEquals("0:42", formatDuration(42_900))
        assertEquals("12:03", formatDuration(723_000))
        assertEquals("1:02:03", formatDuration(3_723_000))
    }

    @Test
    fun wavHeaderDescribesMono16Bit() {
        val h = wavHeader(32_000, 16_000)
        assertEquals(44, h.size)
        assertEquals("RIFF", String(h, 0, 4))
        assertEquals("WAVE", String(h, 8, 4))
        assertEquals("data", String(h, 36, 4))
        fun int(at: Int) = (0 until 4).sumOf { (h[at + it].toInt() and 0xff) shl (8 * it) }
        assertEquals(36 + 32_000, int(4))
        assertEquals(16_000, int(24))
        assertEquals(32_000, int(28)) // bytes a second
        assertEquals(32_000, int(40))
        assertEquals(1, h[22].toInt()) // mono
        assertEquals(16, h[34].toInt()) // bits
    }

    @Test
    fun levelsKeepTheLoudestOfEachStretchAndScaleToTheTop() {
        val rms = List(96) { if (it < 48) 0.01f else 0.2f }
        val l = reduceLevels(rms, 48)
        assertEquals(48, l.size)
        assertEquals(1f, l.last())
        assertTrue(l.first() < 0.4f)
        // fewer readings than bars: one bar each
        assertEquals(3, reduceLevels(listOf(0.1f, 0.2f, 0.4f), 48).size)
        // near-silence stays low instead of filling the clip
        assertTrue(reduceLevels(List(10) { 0.001f }).all { it < 0.3f })
        assertEquals(emptyList(), reduceLevels(emptyList()))
    }

    @Test
    fun meterCountsTimeAndWindows() {
        val m = LevelMeter(16_000)
        m.feed(ShortArray(16_000) { 8000 })
        assertEquals(1000L, m.durationMs)
        assertEquals(20, m.levels(48).size) // a window every 50 ms
        assertTrue(m.latest > 0.2f)
    }

    @Test
    fun liveWaveformKeepsTheLatestBars() {
        val m = LevelMeter(16_000)
        m.feed(ShortArray(16_000) { 8000 }) // 20 loud readings
        assertEquals(20, m.recent(48).size)
        assertEquals(1f, m.recent(48).last())
        m.feed(ShortArray(32_000)) // 40 silent readings: the oldest scroll off
        val r = m.recent(48)
        assertEquals(48, r.size)
        assertEquals(60, m.readings)
        assertEquals(1f, r.first()) // still some loud ones at the left
        assertEquals(0f, r.last())
    }

    @Test
    fun newClipFindsAFreeSpotNearTheMiddle() {
        // nothing there: right in the middle
        assertEquals(-275f to -50f, findClipSpot(emptyList(), 0f, 0f, 550f, 100f))
        // a picture in the middle: the clip goes just above or below it, not sideways
        val pic = ImageBox("p", -200f, -100f, 400f, 200f, "p.jpg")
        val (x, y) = findClipSpot(listOf(pic), 0f, 0f, 550f, 100f)
        val clip = Box(x, y, x + 550f, y + 100f)
        assertTrue(!clip.intersects(pic.bounds))
        assertEquals(-275f, x)
        assertTrue(y >= 100f || y + 100f <= -100f)
        // the outline of an empty rectangle doesn't fill its inside
        val frame = Shape("s", ShapeKind.Rectangle, listOf(-1000f, -1000f, 1000f, 1000f), 4f)
        assertEquals(-275f to -50f, findClipSpot(listOf(frame), 0f, 0f, 550f, 100f))
        // a filled one does
        val solid = frame.copy(filled = true)
        assertTrue(findClipSpot(listOf(solid), 0f, 0f, 550f, 100f) != (-275f to -50f))
    }

    @Test
    fun timelineMapsToTime() {
        val t = clip.timelineBox
        assertEquals(0L, clip.timeAt(t.left - 50f))
        assertEquals(10_000L, clip.timeAt(t.right + 50f))
        assertEquals(5_000L, clip.timeAt(t.centerX))
        assertTrue(clip.buttonBox.right <= t.left)
        assertTrue(t.right < clip.timeBox.left)
    }

    @Test
    fun clipsStretchButNeverGetTooNarrowAndStayUpright() {
        val squeezed = clip.transformed(clip.bounds, Box(100f, 200f, 200f, 300f))
        assertEquals(100f * AudioClip.MIN_ASPECT, squeezed.width)
        val wider = clip.transformed(clip.bounds, Box(100f, 200f, 900f, 300f))
        assertEquals(800f, wider.width)
        assertEquals(100f, wider.height)
        // turning a group moves the clip around the centre, but it doesn't turn
        val turned = clip.rotated(clip.bounds.centerX, clip.bounds.centerY + 100f, 180f)
        assertEquals(clip.width, turned.width)
        assertEquals(clip.bounds.centerY + 200f, turned.bounds.centerY, 0.01f)
        assertEquals(null, turned.turn)
    }

    @Test
    fun clipsSaveAndLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val doc = CanvasDoc("c", listOf(clip))
        val back = json.decodeFromString(CanvasDoc.serializer(), json.encodeToString(CanvasDoc.serializer(), doc))
        assertEquals(doc, back)
        assertEquals(setOf("x.wav"), mediaFiles(back.elements))
        assertEquals("Audio", canvasTitle(back.elements))
    }

    @Test
    fun clipsAreAddedSelectedAndPickedByTheirBox() {
        val e = CanvasEditor(measure = { _, _, _ -> 0f to 0f })
        e.addAudio(clip)
        assertEquals(setOf("a"), e.selection)
        assertEquals("a", e.hitTest(400f, 250f, 0f)?.id)
        e.undo()
        assertTrue(e.elements.isEmpty())
    }
}
