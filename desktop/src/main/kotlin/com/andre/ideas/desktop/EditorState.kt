package com.andre.ideas.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.andre.ideas.CanvasController
import com.andre.ideas.CanvasFiles
import com.andre.ideas.ClipAudio
import com.andre.ideas.ClipPlayer
import com.andre.ideas.EditorFeel
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.ClipWriter
import com.andre.ideas.model.Element
import com.andre.ideas.model.Handle
import com.andre.ideas.model.TextBox
import com.andre.ideas.model.Tool
import com.andre.ideas.model.ToolSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.pow

/**
 * One open canvas on the desktop: the shared [CanvasController] (the same editor as the phone's)
 * driven by a mouse. The left button uses the tool; the right or middle button moves the view; the
 * scroll wheel zooms.
 */
class EditorState(
    canvasId: String,
    library: Library,
    /** The folder a new canvas goes in (a canvas already saved stays in its own). */
    newFolder: String? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
) : CanvasController(canvasId, LibraryFiles(library), DesktopAudio(), newFolder, EditorFeel.Mouse, scope) {

    init {
        touchSlop = 6f
        snapPx = 8f
        handleRadius = 12f
        selectionPad = 6f
        rotateOffset = 30f
        smoothPx = 3f
        // the canvas is read straight away, so the first frame already shows it
        runBlocking { open() }
    }

    override suspend fun decodeImage(file: File): ImageBitmap? =
        runCatching { org.jetbrains.skia.Image.makeFromEncoded(file.readBytes()).toComposeImageBitmap() }.getOrNull()

    /** Whether the computer has a microphone to record from. */
    override val canRecord get() = MicRecorder.available

    /** Saves the view and stops background work (keeping a clip still recording). Call when leaving the canvas. */
    fun close() {
        if (recording) {
            scope.launch {
                stopRecordingAndWait()
                dispose()
                scope.cancel()
            }
        } else {
            dispose()
            scope.cancel()
        }
    }

    /** Any text copied also goes on the computer's clipboard (and tells Ctrl+V to paste ours, not an older picture). */
    override fun onCopied(items: List<Element>) {
        val text = items.filterIsInstance<TextBox>().joinToString("\n") { it.text }
        runCatching {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null)
        }
    }

    fun insertImageFile(file: File) {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return
        insertImage(bytes)
    }

    /** Escape: closes the menu, finishes typing, drops a half-placed lasso, or deselects. */
    fun onEscape() {
        if (!onBackPressed()) deselect()
        version++
    }

    /** The mouse moved with no button down: the eraser follows it. */
    fun onHover(p: Offset?) {
        eraserAt = if (tool == Tool.Brush && erasing) p else null
    }

    /** The wheel zooms about the pointer (the user asked for this; panning is a right/middle drag). Sideways scrolling is ignored. */
    fun onScroll(p: Offset, delta: Offset) {
        if (delta.y == 0f) return
        val before = scale
        zoomAbout(p, Offset.Zero, 1.12f.pow(-delta.y))
        if (scale == before) return
        version++
        saveViewSoon()
    }

    private var viewSave: Job? = null
    private fun saveViewSoon() {
        viewSave?.cancel()
        viewSave = scope.launch { delay(600); saveView() }
    }

    /** What the pointer would grab at [p], for choosing the mouse cursor. */
    fun hoverTarget(p: Offset): HoverTarget {
        if (textEdit != null || (tool != Tool.Select && tool != Tool.Marquee) || lassoPolygon.isNotEmpty()) return HoverTarget.None
        val sel = editor.selectionFrame() ?: return HoverTarget.None
        val q = toFramePx(p, sel.angle)
        if (onRotateHandle(q, sel)) return HoverTarget.Rotate
        handleAt(q, sel)?.let { return HoverTarget.Resize(it, sel.angle) }
        if (framePx(sel).inflate(touchSlop).contains(q)) return HoverTarget.Move
        return HoverTarget.None
    }
}

/** What's under the pointer, for the mouse cursor's shape. */
sealed interface HoverTarget {
    data object None : HoverTarget
    data object Move : HoverTarget
    data object Rotate : HoverTarget
    data class Resize(val handle: Handle, val angle: Float) : HoverTarget
}

/** The desktop's [Library] as the editor's [CanvasFiles]. */
private class LibraryFiles(private val library: Library) : CanvasFiles {
    override suspend fun load(id: String): CanvasDoc? = library.load(id)
    override fun saveLater(doc: CanvasDoc, viewOnly: Boolean) = library.saveLater(doc, viewOnly)
    override suspend fun awaitSaves() = library.awaitSaves()
    override fun loadTools(id: String) = library.loadTools(id)
    override fun saveTools(id: String, settings: ToolSettings) = library.saveTools(id, settings)
    override suspend fun pruneImages(doc: CanvasDoc) = library.pruneImages(doc)
    override suspend fun importImage(canvasId: String, bytes: ByteArray) = library.importImage(canvasId, bytes)
    override fun imageFile(canvasId: String, name: String) = library.imageFile(canvasId, name)
    override fun newRecording(canvasId: String) = ClipWriter(library.imageDir(canvasId).apply { mkdirs() })
    override fun clipMedia(canvasId: String, names: Set<String>) = library.clipMedia(canvasId, names)
    override suspend fun pasteMedia(canvasId: String, names: Set<String>) = library.pasteMedia(canvasId, names)
}

/** The computer's microphone ([MicRecorder]) and speaker ([ClipSound]) as the editor's [ClipAudio]. */
private class DesktopAudio : ClipAudio {
    override fun microphone(): Flow<ShortArray> = callbackFlow {
        val mic = MicRecorder()
        // the recorder reuses its buffer, so each piece is copied
        if (!mic.start { buffer, n -> trySend(buffer.copyOf(n)) }) throw IllegalStateException("No microphone")
        awaitClose { mic.stop() }
    }.buffer(Channel.UNLIMITED)

    override fun newPlayer(): ClipPlayer = DesktopPlayer()
}

private class DesktopPlayer : ClipPlayer {
    private val sound = ClipSound()
    private val isPlaying = MutableStateFlow(false)
    private val atEnd = MutableStateFlow(false)

    init {
        sound.onEnd = {
            isPlaying.value = false
            atEnd.value = true
        }
    }

    override val position: Flow<Long> = flow {
        while (true) {
            if (isPlaying.value) emit(sound.positionMs)
            delay(50)
        }
    }
    override val playing: Flow<Boolean> = isPlaying
    override val ended: Flow<Boolean> = atEnd

    override fun load(file: File) {
        atEnd.value = false
        sound.load(file)
    }

    override fun play() {
        atEnd.value = false
        sound.play()
        isPlaying.value = true
    }

    override fun pause() {
        sound.pause()
        isPlaying.value = false
    }

    override fun seekTo(ms: Long) {
        atEnd.value = false
        sound.seekTo(ms)
    }

    override fun release() {
        isPlaying.value = false
        sound.release()
    }
}
