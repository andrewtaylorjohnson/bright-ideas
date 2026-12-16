package com.andre.ideas.desktop

import java.io.File
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent

/**
 * Plays one audio clip's WAV file through Java's own sound (no extra libraries: the phone records
 * WAV so the laptop can play it). Load a file, then play, pause and seek.
 */
class ClipSound {
    private var clip: Clip? = null
    private var loaded: File? = null

    /** Called (on Java's sound thread) when a clip plays to its end. */
    var onEnd: () -> Unit = {}

    /** Loads [file], unless it's already loaded. Returns false if it can't be played. */
    fun load(file: File): Boolean {
        if (file == loaded && clip != null) return true
        release()
        return runCatching {
            val c = AudioSystem.getClip()
            AudioSystem.getAudioInputStream(file).use { c.open(it) }
            c.addLineListener { e ->
                // a STOP at the very end is the clip finishing (pause also sends STOP, mid-way)
                if (e.type == LineEvent.Type.STOP && c.framePosition >= c.frameLength) onEnd()
            }
            clip = c
            loaded = file
        }.isSuccess
    }

    val positionMs get() = (clip?.microsecondPosition ?: 0L) / 1000

    fun play() { clip?.start() }

    fun pause() { clip?.stop() }

    fun seekTo(ms: Long) {
        val c = clip ?: return
        c.microsecondPosition = (ms * 1000).coerceIn(0L, c.microsecondLength)
    }

    fun release() {
        clip?.close()
        clip = null
        loaded = null
    }
}
