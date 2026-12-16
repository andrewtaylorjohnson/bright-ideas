package com.andre.ideas

import com.andre.ideas.model.AUDIO_SAMPLE_RATE
import com.thelightphone.sdk.audio.CaptureConfig
import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.audio.LightAudioPlayer
import com.thelightphone.sdk.audio.LightAudioUsage
import com.thelightphone.sdk.audio.LightPlaybackState
import com.thelightphone.sdk.audio.LightPlayerSpec
import com.thelightphone.sdk.audio.MicSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

/** The microphone and speaker, for audio clips. Light's audio on the phone; a stand-in in tests. */
interface ClipAudio {
    /** Microphone samples, mono 16-bit at [AUDIO_SAMPLE_RATE], for as long as it's collected. */
    fun microphone(): Flow<ShortArray>

    /** A player for one clip at a time. Make it on the main thread. */
    fun newPlayer(): ClipPlayer
}

interface ClipPlayer {
    /** Where playback is (ms), updated while playing. */
    val position: Flow<Long>
    val playing: Flow<Boolean>
    /** True once the clip has played to its end. */
    val ended: Flow<Boolean>
    fun load(file: File)
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun release()
}

/** [ClipAudio] through Light's SDK. */
class LightClipAudio(private val audio: LightAudio) : ClipAudio {
    override fun microphone(): Flow<ShortArray> = audio.newCapture(
        CaptureConfig(
            sampleRate = AUDIO_SAMPLE_RATE,
            // a tenth of a second per buffer: few enough that writing them never falls behind
            bufferFrames = AUDIO_SAMPLE_RATE / 10,
            // the phone's usual processed microphone (levels evened out), best for voices
            source = MicSource.Mic,
        ),
    ).asFlow()

    override fun newPlayer(): ClipPlayer = LightClipPlayer(audio.newPlayer(LightPlayerSpec(usage = LightAudioUsage.Speech)))
}

private class LightClipPlayer(private val p: LightAudioPlayer) : ClipPlayer {
    override val position get() = p.positionMs
    override val playing get() = p.isPlaying
    override val ended get() = p.playbackState.map { it == LightPlaybackState.Ended }
    override fun load(file: File) = p.setSource(file)
    override fun play() = p.play()
    override fun pause() = p.pause()
    override fun seekTo(ms: Long) = p.seekTo(ms)
    override fun release() = p.release()
}
