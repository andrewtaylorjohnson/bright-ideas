@file:OptIn(ExperimentalWasmJsInterop::class)

package com.andre.ideas.web

import com.andre.ideas.ClipAudio
import com.andre.ideas.ClipPlayer
import com.andre.ideas.model.AUDIO_SAMPLE_RATE
import com.andre.ideas.web.platform.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/*
 * Recording and playing audio clips in the browser. Recording asks for the microphone, takes the
 * browser's own sample rate and brings it down to the phone's (16 kHz mono 16-bit), so clips are
 * the same WAV files everywhere. Playing uses an <audio> element.
 */

@JsFun("() => !!(navigator.mediaDevices && navigator.mediaDevices.getUserMedia && (window.AudioContext || window.webkitAudioContext))")
external fun micSupported(): Boolean

@JsFun(
    """(rate, onChunk, onError) => {
        navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: true } })
        .then(stream => {
            const Ctx = window.AudioContext || window.webkitAudioContext;
            const ctx = new Ctx();
            const src = ctx.createMediaStreamSource(stream);
            const node = ctx.createScriptProcessor(4096, 1, 1);
            const step = ctx.sampleRate / rate;
            let pos = 0;
            node.onaudioprocess = (e) => {
                const f = e.inputBuffer.getChannelData(0);
                let s = '';
                // average the input samples that fall in each output sample
                while (pos < f.length) {
                    const a = Math.floor(pos), b = Math.min(f.length, Math.floor(pos + step));
                    let sum = 0, n = 0;
                    for (let i = a; i < Math.max(b, a + 1); i++) { sum += f[i]; n++; }
                    const v = Math.max(-1, Math.min(1, sum / n));
                    const x = Math.round(v * 32767) & 0xffff;
                    s += String.fromCharCode(x & 255, x >> 8);
                    pos += step;
                }
                pos -= f.length;
                if (s.length) onChunk(s);
            };
            src.connect(node);
            node.connect(ctx.destination);
            window.__brightIdeasMic = { stream, ctx, node, src };
        })
        .catch(err => onError(String(err)));
    }""",
)
private external fun micStart(rate: Int, onChunk: (String) -> Unit, onError: (String) -> Unit)

@JsFun(
    """() => {
        const m = window.__brightIdeasMic;
        if (!m) return;
        try { m.node.disconnect(); m.src.disconnect(); } catch (e) {}
        m.stream.getTracks().forEach(t => t.stop());
        m.ctx.close();
        window.__brightIdeasMic = null;
    }""",
)
private external fun micStop()

@JsFun(
    """(bin) => {
        const a = new Uint8Array(bin.length);
        for (let i = 0; i < bin.length; i++) a[i] = bin.charCodeAt(i);
        const url = URL.createObjectURL(new Blob([a], { type: 'audio/wav' }));
        const el = new Audio(url);
        el.preload = 'auto';
        el.__url = url;
        return el;
    }""",
)
private external fun audioMake(bin: String): JsAny

@JsFun("(el) => { const p = el.play(); if (p && p.catch) p.catch(() => {}); }")
private external fun audioPlay(el: JsAny)

@JsFun("(el) => el.pause()")
private external fun audioPause(el: JsAny)

@JsFun("(el) => el.currentTime * 1000")
private external fun audioPosition(el: JsAny): Double

@JsFun("(el, ms) => { el.currentTime = ms / 1000; }")
private external fun audioSeek(el: JsAny, ms: Double)

@JsFun("(el) => el.ended")
private external fun audioEnded(el: JsAny): Boolean

@JsFun("(el) => { el.pause(); URL.revokeObjectURL(el.__url); }")
private external fun audioRelease(el: JsAny)

class WebAudio(private val library: WebLibrary, private val scope: CoroutineScope) : ClipAudio {
    override fun microphone(): Flow<ShortArray> = callbackFlow {
        micStart(
            AUDIO_SAMPLE_RATE,
            { s -> trySend(ShortArray(s.length / 2) { i -> ((s[i * 2].code) or (s[i * 2 + 1].code shl 8)).toShort() }) },
            { why -> close(IllegalStateException("No microphone: $why")) },
        )
        awaitClose { micStop() }
    }.buffer(Channel.UNLIMITED)

    override fun newPlayer(): ClipPlayer = WebPlayer(library, scope)
}

private class WebPlayer(private val library: WebLibrary, private val scope: CoroutineScope) : ClipPlayer {
    private var el: JsAny? = null
    private var loading: Job? = null
    private var playWhenLoaded = false
    private var seekWhenLoaded: Long? = null
    private val isPlaying = MutableStateFlow(false)
    private val atEnd = MutableStateFlow(false)

    override val position: Flow<Long> = flow {
        while (true) {
            val e = el
            if (e != null && isPlaying.value) {
                emit(audioPosition(e).toLong())
                if (audioEnded(e)) {
                    isPlaying.value = false
                    atEnd.value = true
                }
            }
            delay(50)
        }
    }
    override val playing: Flow<Boolean> = isPlaying
    override val ended: Flow<Boolean> = atEnd

    override fun load(file: File) {
        release()
        atEnd.value = false
        // the clip's bytes come from the browser's storage, a moment later
        loading = scope.launch {
            val bytes = library.readMediaPath(file.path) ?: return@launch
            val e = audioMake(bytes.toBinaryString())
            el = e
            seekWhenLoaded?.let { audioSeek(e, it.toDouble()) }
            seekWhenLoaded = null
            if (playWhenLoaded) { audioPlay(e); isPlaying.value = true }
            playWhenLoaded = false
        }
    }

    override fun play() {
        atEnd.value = false
        val e = el
        if (e == null) { playWhenLoaded = true; isPlaying.value = true; return }
        audioPlay(e)
        isPlaying.value = true
    }

    override fun pause() {
        playWhenLoaded = false
        el?.let { audioPause(it) }
        isPlaying.value = false
    }

    override fun seekTo(ms: Long) {
        atEnd.value = false
        val e = el
        if (e == null) seekWhenLoaded = ms else audioSeek(e, ms.toDouble())
    }

    override fun release() {
        loading?.cancel()
        playWhenLoaded = false
        el?.let { audioRelease(it) }
        el = null
        isPlaying.value = false
    }
}
