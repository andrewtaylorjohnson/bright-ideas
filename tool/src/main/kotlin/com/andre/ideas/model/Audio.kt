package com.andre.ideas.model

import kotlinx.serialization.SerialName
import java.io.BufferedOutputStream
import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A recorded audio clip: a play/pause button, a timeline with a small waveform, and its length.
 * The sound is a WAV file ([file]) in the canvas's media folder (`images/`, shared with pictures, so
 * syncing and tidying treat both alike). [levels] (0..1, about [AUDIO_LEVELS] of them) draw the
 * waveform without reading the file. A clip doesn't turn: turning a selection with a clip in it
 * just moves the clip, which stays upright.
 */
@Serializable
@SerialName("audio")
data class AudioClip(
    override val id: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val file: String,
    val durationMs: Long,
    val levels: List<Float> = emptyList(),
    override val group: String? = null,
) : Element {
    override val bounds get() = Box(x, y, x + width, y + height)

    override fun withId(newId: String) = copy(id = newId)
    override fun withGroup(group: String?) = copy(group = group)

    override fun moved(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)

    override fun rotated(cx: Float, cy: Float, degrees: Float): AudioClip {
        val b = bounds
        val (ncx, ncy) = rotatePoint(b.centerX, b.centerY, cx, cy, degrees)
        return moved(ncx - b.centerX, ncy - b.centerY)
    }

    override fun transformed(from: Box, to: Box): AudioClip {
        val l = from.mapX(x, to); val r = from.mapX(x + width, to)
        val t = from.mapY(y, to); val b = from.mapY(y + height, to)
        val h = max(b - t, 1f)
        // never so narrow that the button, timeline and time squeeze into each other
        return copy(x = l, y = t, width = max(r - l, h * MIN_ASPECT), height = h)
    }

    override fun samples(): List<Float> = bounds.let { b ->
        val out = ArrayList<Float>(50)
        for (i in 0..4) for (j in 0..4) { out += b.left + b.width * i / 4f; out += b.top + b.height * j / 4f }
        out
    }

    /** The play/pause button: a square at the left end. */
    val buttonBox get() = Box(x, y, x + height, y + height)

    /** Where the length is written, at the right end. */
    val timeBox get() = Box(x + width - height * TIME_WIDTH, y, x + width, y + height)

    /** The timeline (and waveform), between the button and the length. */
    val timelineBox get() = Box(x + height, y + height * 0.2f, x + width - height * (TIME_WIDTH + 0.1f), y + height * 0.8f)

    /** The point in the clip (ms) at canvas x [px] along the timeline. */
    fun timeAt(px: Float): Long {
        val t = timelineBox
        if (t.width <= 0f) return 0L
        return (((px - t.left) / t.width).coerceIn(0f, 1f) * durationMs).toLong()
    }

    companion object {
        /** How many times wider than tall a clip is when it's made, and at the least. */
        const val ASPECT = 5.5f
        const val MIN_ASPECT = 3.5f
        /** The length's share of the clip, in clip heights. */
        const val TIME_WIDTH = 1.3f
    }
}

/** How many bars a clip's waveform has. */
const val AUDIO_LEVELS = 48

/** Recordings are mono 16-bit PCM at this rate (voice quality, about 1.9 MB a minute). */
const val AUDIO_SAMPLE_RATE = 16_000

/** "0:42", "12:03" or "1:02:03". */
fun formatDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = (s / 60) % 60; val sec = s % 60
    fun two(v: Long) = v.toString().padStart(2, '0')
    return if (h > 0) "$h:${two(m)}:${two(sec)}" else "$m:${two(sec)}"
}

/** The 44-byte header of a mono 16-bit WAV file holding [dataBytes] bytes of samples. */
fun wavHeader(dataBytes: Int, sampleRate: Int = AUDIO_SAMPLE_RATE): ByteArray {
    val b = ByteArray(44)
    fun str(at: Int, s: String) = s.forEachIndexed { i, c -> b[at + i] = c.code.toByte() }
    fun int(at: Int, v: Int) { for (i in 0 until 4) b[at + i] = (v shr (8 * i)).toByte() }
    fun short(at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte() }
    str(0, "RIFF"); int(4, 36 + dataBytes); str(8, "WAVE")
    str(12, "fmt "); int(16, 16); short(20, 1); short(22, 1) // PCM, mono
    int(24, sampleRate); int(28, sampleRate * 2); short(32, 2); short(34, 16)
    str(36, "data"); int(40, dataBytes)
    return b
}

/**
 * Follows the loudness of a recording as it comes in, in short windows (a twentieth of a second),
 * so the waveform can be drawn without keeping the sound in memory.
 */
class LevelMeter(private val sampleRate: Int = AUDIO_SAMPLE_RATE) {
    private val window = max(1, sampleRate / 20)
    private val rms = ArrayList<Float>()
    private var sum = 0.0
    private var count = 0
    var samples = 0L
        private set

    val durationMs get() = samples * 1000 / sampleRate

    private var peak = 0f

    /** Readings so far (one per twentieth of a second). */
    val readings get() = synchronized(this) { rms.size }

    @Synchronized
    fun feed(buffer: ShortArray, size: Int = buffer.size) {
        for (i in 0 until size) {
            val v = buffer[i] / 32768.0
            sum += v * v
            if (++count == window) {
                val r = sqrt(sum / count).toFloat()
                rms += r
                peak = max(peak, r)
                sum = 0.0; count = 0
            }
        }
        samples += size
    }

    /** The loudness of the latest window, 0..1, for a live meter. */
    val latest get() = synchronized(this) { rms.lastOrNull() ?: 0f }

    /** The waveform: [bars] levels (0..1), see [reduceLevels]. */
    fun levels(bars: Int = AUDIO_LEVELS): List<Float> = synchronized(this) { reduceLevels(rms, bars) }

    /**
     * The live waveform while recording: the latest [bars] readings, one bar each (oldest first),
     * scaled and eased like [reduceLevels] against the loudest reading so far. Safe to call from
     * another thread than the one feeding it.
     */
    fun recent(bars: Int = AUDIO_LEVELS): List<Float> = synchronized(this) {
        val top = max(peak, QUIET)
        rms.subList(max(0, rms.size - bars), rms.size).map { (sqrt(it / top) * 100f).roundToInt() / 100f }
    }
}

/**
 * Squeezes loudness readings into [bars] bars: each bar is the loudest reading in its stretch,
 * scaled so the loudest bar is 1 (near-silence stays low rather than being blown up to full height)
 * and eased up so quiet speech still shows. Rounded to two places to keep canvas files small.
 */
fun reduceLevels(rms: List<Float>, bars: Int = AUDIO_LEVELS): List<Float> {
    if (rms.isEmpty() || bars <= 0) return emptyList()
    val n = min(bars, rms.size)
    val peaks = (0 until n).map { i ->
        val from = i * rms.size / n
        val to = max(from + 1, (i + 1) * rms.size / n)
        (from until to).maxOf { rms[it] }
    }
    val top = max(peaks.max(), QUIET)
    return peaks.map { (sqrt(it / top) * 100f).roundToInt() / 100f }
}

/** Loudness (RMS, 0..1) that counts as "loud enough to fill the clip". Quieter recordings look quiet. */
private const val QUIET = 0.02f

/**
 * Writes a recording as it comes in: 16-bit samples go to a dot-prefixed file (hidden from Tool
 * Manager and the desktop sync) and [finish] turns it into a WAV file. Not thread-safe: use it from
 * one thread at a time.
 */
class ClipWriter(private val dir: File) {
    private val name = "${UUID.randomUUID()}.wav"
    private val tmp = File(dir, ".$name.pcm")
    private val out = BufferedOutputStream(tmp.outputStream(), 64 * 1024)
    private var bytes = 0
    private var bytesBuf = ByteArray(0)

    fun write(buffer: ShortArray, size: Int = buffer.size) {
        if (bytesBuf.size < size * 2) bytesBuf = ByteArray(size * 2)
        for (i in 0 until size) {
            val v = buffer[i].toInt()
            bytesBuf[i * 2] = v.toByte(); bytesBuf[i * 2 + 1] = (v shr 8).toByte()
        }
        out.write(bytesBuf, 0, size * 2)
        bytes += size * 2
    }

    /** Saves the WAV file and returns its name, or null if nothing was recorded. */
    fun finish(sampleRate: Int): String? {
        out.close()
        if (bytes == 0) { tmp.delete(); return null }
        val wav = File(dir, name)
        val part = File(dir, ".$name")
        part.outputStream().use { o ->
            o.write(wavHeader(bytes, sampleRate))
            tmp.inputStream().use { it.copyTo(o, 64 * 1024) }
        }
        tmp.delete()
        if (!part.renameTo(wav)) { part.delete(); return null }
        return name
    }

    fun cancel() {
        runCatching { out.close() }
        tmp.delete()
    }
}

/**
 * Where to put a new clip [w] by [h] so it isn't over anything: the free spot nearest to
 * ([cx], [cy]) (the middle of the view), leaving a small gap round other things. Spots are tried
 * on a grid out to about 1.5 clip widths sideways and 10 clip heights up and down, sideways moves
 * counting a little more than vertical ones (a new clip slots in above or below things). If none
 * is free, the least covered one wins. Returns the clip's top-left corner.
 *
 * Lines count where they are, not by their whole box: a long stroke or the outline of an empty
 * rectangle doesn't rule out the space beside or inside it.
 */
fun findClipSpot(elements: List<Element>, cx: Float, cy: Float, w: Float, h: Float): Pair<Float, Float> {
    val gap = h * 0.3f
    val obstacles = clipObstacles(elements, h)
    var best: Pair<Float, Float>? = null
    var bestCovered = Float.MAX_VALUE
    var bestDistance = Float.MAX_VALUE
    for (i in -6..6) for (j in -20..20) {
        val dx = i * w * 0.25f; val dy = j * h * 0.5f
        val box = Box(cx + dx - w / 2f, cy + dy - h / 2f, cx + dx + w / 2f, cy + dy + h / 2f).inflate(gap)
        var covered = 0f
        for (o in obstacles) {
            if (!box.intersects(o)) continue
            covered += (min(box.right, o.right) - max(box.left, o.left)) * (min(box.bottom, o.bottom) - max(box.top, o.top))
        }
        val distance = sqrt(dx * dx * 2.25f + dy * dy)
        val better = when {
            covered == 0f && bestCovered > 0f -> true
            covered == 0f -> distance < bestDistance
            bestCovered == 0f -> false
            // nothing free: the least covered, nearer if about the same
            else -> covered < bestCovered * 0.9f || (covered <= bestCovered * 1.1f && distance < bestDistance)
        }
        if (best == null || better) {
            best = (cx + dx - w / 2f) to (cy + dy - h / 2f)
            bestCovered = covered
            bestDistance = distance
        }
    }
    return best!!
}

/** What a new clip should stay off: boxes for solid things, short pieces for lines and outlines. */
private fun clipObstacles(elements: List<Element>, piece: Float): List<Box> {
    val out = ArrayList<Box>()
    fun pieces(points: List<Float>, closed: Boolean, width: Float) {
        val pts = if (closed && points.size >= 4) points + listOf(points[0], points[1]) else points
        val n = pts.size / 2
        if (n < 2) { if (n == 1) out += Box(pts[0], pts[1], pts[0], pts[1]).inflate(width / 2f); return }
        // short pieces (no more than [piece] across), so a long or diagonal line isn't one big box
        var box: Box? = null
        var lastX = 0f; var lastY = 0f
        fun add(x: Float, y: Float) {
            val b = box
            box = if (b == null) {
                Box(x, y, x, y)
            } else {
                val grown = Box(min(b.left, x), min(b.top, y), max(b.right, x), max(b.bottom, y))
                if (grown.right - grown.left > piece || grown.bottom - grown.top > piece) {
                    out += b.inflate(width / 2f)
                    // the next piece starts where this one ended, so there's no gap between them
                    Box(min(lastX, x), min(lastY, y), max(lastX, x), max(lastY, y))
                } else {
                    grown
                }
            }
            lastX = x; lastY = y
        }
        for (i in 0 until n - 1) {
            val x0 = pts[i * 2]; val y0 = pts[i * 2 + 1]; val x1 = pts[i * 2 + 2]; val y1 = pts[i * 2 + 3]
            val steps = max(1, kotlin.math.ceil(kotlin.math.hypot(x1 - x0, y1 - y0) / (piece / 2f)).toInt())
            for (s in 0 until steps) add(x0 + (x1 - x0) * s / steps, y0 + (y1 - y0) * s / steps)
        }
        add(pts[pts.size - 2], pts[pts.size - 1])
        box?.let { out += it.inflate(width / 2f) }
    }
    for (e in elements) when (e) {
        is Stroke -> pieces(e.points, false, e.width)
        is Shape -> when {
            e.isClosed && !e.filled -> pieces(e.outline(), true, e.width)
            e.isClosed -> out += e.bounds
            else -> pieces(e.points, false, e.width)
        }
        else -> out += e.bounds
    }
    return out
}
