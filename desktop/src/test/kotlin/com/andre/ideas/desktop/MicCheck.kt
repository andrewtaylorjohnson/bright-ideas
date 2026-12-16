package com.andre.ideas.desktop

import com.andre.ideas.model.AUDIO_SAMPLE_RATE
import com.andre.ideas.model.ClipWriter
import com.andre.ideas.model.LevelMeter
import java.io.File
import java.nio.file.Files

/**
 * Records two seconds from the computer's microphone the way the app does (`gradlew micCheck`),
 * saves it as a clip's WAV file in a temp folder, and checks Java's sound can open it again.
 */
fun main() {
    println("Microphone available: ${MicRecorder.available}")
    val dir = Files.createTempDirectory("bright-ideas-mic").toFile()
    val writer = ClipWriter(dir)
    val meter = LevelMeter()
    val mic = MicRecorder()
    val started = mic.start { b, n -> writer.write(b, n); meter.feed(b, n) }
    println("Recording started: $started")
    if (!started) { writer.cancel(); System.exit(1) }
    Thread.sleep(2000)
    mic.stop()
    val name = writer.finish(AUDIO_SAMPLE_RATE)
    val file = name?.let { File(dir, it) }
    println("Recorded ${meter.durationMs} ms, ${file?.length()} bytes, loudest window ${"%.4f".format(meter.levels(1).firstOrNull() ?: 0f)} (scaled), raw level now ${"%.4f".format(meter.latest)}")
    val sound = ClipSound()
    println("WAV opens for playback: ${file != null && sound.load(file)}")
    sound.release()
    dir.deleteRecursively()
    System.exit(0)
}
