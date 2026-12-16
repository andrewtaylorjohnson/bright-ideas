package com.andre.ideas.desktop

import com.andre.ideas.model.AUDIO_SAMPLE_RATE
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread

/**
 * Records from the computer's default microphone with Java's own sound, in the same format as the
 * phone (mono 16-bit at [AUDIO_SAMPLE_RATE]), handing each tenth of a second to [onBuffer] on its
 * own thread.
 */
class MicRecorder {
    private var line: TargetDataLine? = null
    private var reader: Thread? = null
    @Volatile private var running = false

    /** Starts recording. Returns false if there's no microphone (or it's in use). */
    fun start(onBuffer: (ShortArray, Int) -> Unit): Boolean {
        if (running) return true
        val l = runCatching {
            (AudioSystem.getLine(DataLine.Info(TargetDataLine::class.java, FORMAT)) as TargetDataLine).apply {
                open(FORMAT, AUDIO_SAMPLE_RATE / 5 * 2)
                start()
            }
        }.getOrNull() ?: return false
        line = l
        running = true
        reader = thread(isDaemon = true, name = "MicRecorder") {
            val bytes = ByteArray(AUDIO_SAMPLE_RATE / 10 * 2)
            val shorts = ShortArray(bytes.size / 2)
            while (running) {
                val n = l.read(bytes, 0, bytes.size)
                if (n <= 0) continue
                val count = n / 2
                for (i in 0 until count) {
                    shorts[i] = ((bytes[i * 2].toInt() and 0xff) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
                }
                onBuffer(shorts, count)
            }
        }
        return true
    }

    /** Stops recording; when this returns, [onBuffer] won't be called again. */
    fun stop() {
        if (!running) return
        running = false
        line?.run { stop(); flush(); close() }
        reader?.join(1000)
        line = null
        reader = null
    }

    companion object {
        private val FORMAT = AudioFormat(AUDIO_SAMPLE_RATE.toFloat(), 16, 1, true, false)

        /** Whether the computer has a microphone Java can record from. */
        val available: Boolean by lazy {
            runCatching { AudioSystem.isLineSupported(DataLine.Info(TargetDataLine::class.java, FORMAT)) }.getOrDefault(false)
        }
    }
}
