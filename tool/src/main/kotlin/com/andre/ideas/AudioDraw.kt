package com.andre.ideas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import com.andre.ideas.model.AUDIO_LEVELS
import com.andre.ideas.model.AudioClip
import com.andre.ideas.model.formatDuration
import kotlin.math.max

/*
 * How an audio clip looks, shared by the phone and the desktop app (the desktop build copies this
 * file in, like ToolIcons.kt and ListText.kt). Drawn in canvas units, inside the canvas's
 * pan/zoom transform.
 */

/**
 * Draws [c]: a thin frame, a play (or pause) button, the waveform with the played part solid and
 * the rest faint, a playhead, and the length (or, once started, where it's at).
 * [line] is how thick a thin line is, in canvas units (about one screen dp). [layoutText] lays out
 * a string at a font size in canvas units.
 */
fun DrawScope.drawAudioClip(
    c: AudioClip,
    positionMs: Long,
    playing: Boolean,
    ink: Color,
    line: Float,
    layoutText: (String, Float) -> TextLayoutResult,
) {
    val h = c.height
    drawRect(ink, Offset(c.x, c.y), Size(c.width, h), style = Stroke(line))

    // the button
    val cx = c.x + h / 2f; val cy = c.y + h / 2f
    val s = h * 0.36f
    if (playing) {
        val bar = s * 0.3f
        drawRect(ink, Offset(cx - s * 0.4f, cy - s / 2f), Size(bar, s))
        drawRect(ink, Offset(cx + s * 0.4f - bar, cy - s / 2f), Size(bar, s))
    } else {
        val play = Path().apply {
            moveTo(cx - s * 0.35f, cy - s / 2f)
            lineTo(cx + s * 0.55f, cy)
            lineTo(cx - s * 0.35f, cy + s / 2f)
            close()
        }
        drawPath(play, ink)
    }

    // the waveform, solid up to the playhead
    val t = c.timelineBox
    val progress = if (c.durationMs > 0) (positionMs.toFloat() / c.durationMs).coerceIn(0f, 1f) else 0f
    val started = playing || positionMs > 0
    val levels = c.levels
    if (levels.isEmpty() || t.width <= 0f) {
        drawLine(ink, Offset(t.left, t.centerY), Offset(t.right, t.centerY), strokeWidth = line)
    } else {
        val slot = t.width / levels.size
        val barW = max(slot * 0.55f, line)
        levels.forEachIndexed { i, level ->
            val bh = max(level * t.height, line * 1.5f)
            val x = t.left + slot * i + (slot - barW) / 2f
            val played = started && (i + 0.5f) / levels.size <= progress
            drawRect(ink, Offset(x, t.centerY - bh / 2f), Size(barW, bh), alpha = if (played) 1f else 0.35f)
        }
    }
    if (started) {
        val px = t.left + t.width * progress
        drawLine(ink, Offset(px, c.y + h * 0.12f), Offset(px, c.y + h * 0.88f), strokeWidth = line * 1.5f)
    }

    // the length, or where it's at
    drawClipTime(c, formatDuration(if (started) positionMs else c.durationMs), layoutText)
}

private fun DrawScope.drawClipTime(c: AudioClip, text: String, layoutText: (String, Float) -> TextLayoutResult) {
    val tb = c.timeBox
    val label = layoutText(text, c.height * 0.3f)
    drawText(
        label,
        topLeft = Offset(
            tb.centerX - label.size.width / 2f,
            tb.centerY - label.size.height / 2f,
        ),
    )
}

/**
 * The clip being recorded, where it will land: a heavier frame, a solid record dot that breathes
 * with a ring rippling out of it (tapping it stops), the live waveform growing from the left
 * (one bar per twentieth of a second; once full it scrolls, the oldest bars fading out) with a
 * write head after the newest bar, and the time so far.
 * [levels] come from [com.andre.ideas.model.LevelMeter.recent], [scrolled] says whether older
 * readings have scrolled off, and [pulse] runs 0..1 over and over (about once a second).
 */
fun DrawScope.drawRecordingClip(
    c: AudioClip,
    elapsedMs: Long,
    levels: List<Float>,
    scrolled: Boolean,
    pulse: Float,
    ink: Color,
    line: Float,
    layoutText: (String, Float) -> TextLayoutResult,
) {
    val h = c.height
    val frame = line * 2f
    drawRect(
        ink, Offset(c.x + frame / 2f, c.y + frame / 2f), Size(c.width - frame, h - frame),
        style = Stroke(frame),
    )

    // the record dot: breathes in and out, with a ring rippling out of it
    val cx = c.x + h / 2f; val cy = c.y + h / 2f
    val r = h * 0.17f
    val breathe = 0.5f - 0.5f * kotlin.math.cos(pulse * 2f * Math.PI.toFloat()) // 0..1..0
    drawCircle(ink, r * (0.88f + 0.12f * breathe), Offset(cx, cy))
    val ring = r + (h * 0.36f - r) * pulse
    drawCircle(ink, ring, Offset(cx, cy), alpha = (1f - pulse) * 0.6f, style = Stroke(line * 1.2f))

    // the live waveform
    val t = c.timelineBox
    if (t.width > 0f) {
        val slot = t.width / AUDIO_LEVELS
        val barW = max(slot * 0.55f, line)
        val fade = 8 // bars that fade out at the left once it scrolls
        levels.forEachIndexed { i, level ->
            val bh = max(level * t.height, line * 1.5f)
            val x = t.left + slot * i + (slot - barW) / 2f
            val alpha = if (scrolled && i < fade) 0.15f + 0.85f * (i + 1) / (fade + 1) else 1f
            drawRect(ink, Offset(x, t.centerY - bh / 2f), Size(barW, bh), alpha = alpha)
        }
        // the rest of the line still to fill, faint
        val head = t.left + slot * levels.size
        if (levels.size < AUDIO_LEVELS) {
            drawLine(ink, Offset(head, t.centerY), Offset(t.right, t.centerY), strokeWidth = line, alpha = 0.35f)
        }
        // the write head, just after the newest bar
        val hx = kotlin.math.min(head, t.right)
        drawLine(ink, Offset(hx, c.y + h * 0.12f), Offset(hx, c.y + h * 0.88f), strokeWidth = line * 1.5f)
    }

    drawClipTime(c, formatDuration(elapsedMs), layoutText)
}
