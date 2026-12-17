package com.andre.ideas.web

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.andre.ideas.CanvasController
import com.andre.ideas.CanvasFiles
import com.andre.ideas.EditorFeel
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.ClipWriter
import com.andre.ideas.model.Element
import com.andre.ideas.model.Handle
import com.andre.ideas.model.TextBox
import com.andre.ideas.model.Tool
import com.andre.ideas.model.ToolSettings
import com.andre.ideas.web.platform.File
import com.andre.ideas.web.platform.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * One open canvas in the browser: the shared [CanvasController] (the same editor as the phone's
 * and the laptop app's) driven by a mouse. Left button uses the tool; right or middle button moves
 * the view; the wheel zooms.
 */
class WebEditor(
    canvasId: String,
    private val library: WebLibrary,
    newFolder: String? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
) : CanvasController(canvasId, WebFiles(library, scope), WebAudio(library, scope), newFolder, EditorFeel.Mouse, scope) {

    init {
        touchSlop = 6f
        snapPx = 8f
        handleRadius = 12f
        selectionPad = 6f
        rotateOffset = 30f
        smoothPx = 3f
        scope.launch { open() }
    }

    override suspend fun decodeImage(file: File): ImageBitmap? {
        val bytes = library.readMediaPath(file.path) ?: return null
        return runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
    }

    override val canRecord get() = micSupported()

    /** Saves the view and stops background work (keeping a clip still recording). Call when leaving the canvas. */
    fun close() {
        scope.launch {
            if (recording) stopRecordingAndWait()
            dispose()
            scope.cancel()
        }
    }

    /** Any text copied also goes on the computer's clipboard. */
    override fun onCopied(items: List<Element>) {
        val text = items.filterIsInstance<TextBox>().joinToString("\n") { it.text }
        if (text.isNotEmpty()) copyTextToClipboard(text)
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

    /**
     * The wheel zooms about the pointer. Browsers report the wheel in pixels (about 100 a notch) and
     * trackpads in many small steps, so it's measured in notches.
     */
    fun onScroll(p: Offset, delta: Offset) {
        if (delta.y == 0f) return
        val notches = if (kotlin.math.abs(delta.y) >= 20f) delta.y / 100f else delta.y
        val before = scale
        zoomAbout(p, Offset.Zero, 1.12f.pow(-notches.coerceIn(-3f, 3f)))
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

/** The website's [WebLibrary] as the editor's [CanvasFiles]. */
private class WebFiles(private val library: WebLibrary, private val scope: CoroutineScope) : CanvasFiles {
    override suspend fun load(id: String): CanvasDoc? = library.load(id)
    override fun saveLater(doc: CanvasDoc, viewOnly: Boolean) = library.saveLater(doc, viewOnly)
    override suspend fun awaitSaves() = library.awaitSaves()
    override fun loadTools(id: String) = library.loadTools(id)
    override fun saveTools(id: String, settings: ToolSettings) = library.saveTools(id, settings)
    override suspend fun pruneImages(doc: CanvasDoc) = library.pruneImages(doc)
    override fun imageFile(canvasId: String, name: String) = library.mediaFile(canvasId, name)
    override fun newRecording(canvasId: String) = ClipWriter(File("media/$canvasId"))
    override fun clipMedia(canvasId: String, names: Set<String>) = library.clipMedia(canvasId, names)
    override suspend fun pasteMedia(canvasId: String, names: Set<String>) = library.pasteMedia(canvasId, names)

    /** Copies a picture in the way the phone does: upright, at most [MAX_EDGE] pixels on its long side, as a JPEG. */
    override suspend fun importImage(canvasId: String, bytes: ByteArray): Triple<String, Int, Int>? {
        val src = runCatching { Image.makeFromEncoded(bytes) }.getOrNull() ?: return null
        val turns = when (exifOrientation(bytes)) { 6 -> 1; 3 -> 2; 8 -> 3; else -> 0 }
        val f = min(1.0, MAX_EDGE.toDouble() / max(src.width, src.height))
        val sw = max(1, (src.width * f).roundToInt()); val sh = max(1, (src.height * f).roundToInt())
        val (w, h) = if (turns % 2 == 1) sh to sw else sw to sh
        val surface = Surface.makeRasterN32Premul(w, h)
        val c = surface.canvas
        c.clear(Color.WHITE)
        when (turns) {
            1 -> { c.translate(w.toFloat(), 0f); c.rotate(90f) }
            2 -> { c.translate(w.toFloat(), h.toFloat()); c.rotate(180f) }
            3 -> { c.translate(0f, h.toFloat()); c.rotate(-90f) }
        }
        c.drawImageRect(
            src, Rect.makeWH(src.width.toFloat(), src.height.toFloat()), Rect.makeWH(sw.toFloat(), sh.toFloat()),
            FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true,
        )
        val jpeg = surface.makeImageSnapshot().encodeToData(EncodedImageFormat.JPEG, 88)?.bytes ?: return null
        val name = "${UUID.randomUUID()}.jpg"
        library.putMedia(canvasId, name, jpeg)
        return Triple(name, w, h)
    }

    companion object {
        const val MAX_EDGE = 1600
    }
}

/** The EXIF orientation of a JPEG (1 = upright), or 1 if it has none. */
fun exifOrientation(b: ByteArray): Int {
    fun u16(i: Int, le: Boolean) = if (le) (b[i].toInt() and 255) or ((b[i + 1].toInt() and 255) shl 8)
        else ((b[i].toInt() and 255) shl 8) or (b[i + 1].toInt() and 255)
    fun u32(i: Int, le: Boolean) = if (le) u16(i, true) or (u16(i + 2, true) shl 16) else (u16(i, false) shl 16) or u16(i + 2, false)
    return runCatching {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return 1
        var i = 2
        while (i + 4 < b.size && b[i] == 0xFF.toByte()) {
            val marker = b[i + 1].toInt() and 255
            val len = u16(i + 2, false)
            val exif = b[i + 4] == 'E'.code.toByte() && b[i + 5] == 'x'.code.toByte() && b[i + 6] == 'i'.code.toByte() && b[i + 7] == 'f'.code.toByte()
            if (marker == 0xE1 && exif) {
                val tiff = i + 10
                val le = b[tiff] == 'I'.code.toByte()
                val ifd = tiff + u32(tiff + 4, le)
                val n = u16(ifd, le)
                for (k in 0 until n) {
                    val e = ifd + 2 + k * 12
                    if (u16(e, le) == 0x0112) return u16(e + 8, le)
                }
                return 1
            }
            if (marker == 0xDA) return 1
            i += 2 + len
        }
        1
    }.getOrDefault(1)
}
