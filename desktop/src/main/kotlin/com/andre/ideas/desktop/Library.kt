package com.andre.ideas.desktop

import com.andre.ideas.LiveCanvases
import com.andre.ideas.model.UnreadableCanvas
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.CanvasMeta
import com.andre.ideas.model.Folder
import com.andre.ideas.model.FolderFile
import com.andre.ideas.model.Folders
import com.andre.ideas.model.ToolSettings
import com.andre.ideas.model.mediaFiles
import kotlinx.serialization.json.Json
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The desktop's canvases, laid out exactly like the phone's (so sync just copies files):
 * `canvases/<id>/canvas.json`, `meta.json` and `images/`, plus `canvases/folders.json`.
 * [root] is "Documents\Bright Ideas". `.sync/base/<id>.json` is each canvas as it was at the last
 * sync (see [Merge]), and `.sync/folders-base.json` the folders.
 */
/** A canvas whose file is there but can't be read: damaged, or saved by a newer version. */

class Library(val root: File) {
    private val canvases = File(root, "canvases").apply { mkdirs() }
    private val baseDir = File(root, ".sync/base").apply { mkdirs() }
    private val lock = Any()
    /** Each canvas's own tool settings, `<id>.json`: this computer's, never synced. */
    private val toolsDir = File(root, ".tools")

    fun dir(id: String) = File(canvases, id)
    fun imageDir(id: String) = File(dir(id), "images")
    fun imageFile(id: String, name: String) = File(imageDir(id), name)

    /** Copies of the pictures and clips Copy or Cut last took, so any canvas can paste them later. */
    private val clipDir = File(root, ".clipboard")

    /** Keeps copies of [names] (media files of canvas [id]), replacing what the last copy kept. */
    fun clipMedia(id: String, names: Set<String>) = synchronized(lock) {
        clipDir.deleteRecursively()
        if (names.isEmpty()) return@synchronized
        clipDir.mkdirs()
        names.forEach { n -> imageFile(id, n).takeIf { it.isFile }?.copyTo(File(clipDir, n), overwrite = true) }
    }

    /** Puts the kept copies of [names] into canvas [id]'s media folder, where they're missing. */
    fun pasteMedia(id: String, names: Set<String>) = synchronized(lock) {
        if (names.isEmpty()) return@synchronized
        val dir = imageDir(id).apply { mkdirs() }
        names.forEach { n ->
            val to = File(dir, n)
            if (!to.exists()) File(clipDir, n).takeIf { it.isFile }?.copyTo(to)
        }
    }

    /** Canvas [id]'s tool settings, or the defaults (a new canvas, or one never opened here). */
    fun loadTools(id: String): ToolSettings =
        runCatching { json.decodeFromString<ToolSettings>(File(toolsDir, "$id.json").readText()) }
            .getOrNull() ?: ToolSettings()

    fun saveTools(id: String, settings: ToolSettings) {
        runCatching {
            toolsDir.mkdirs()
            File(toolsDir, "$id.json").writeText(json.encodeToString(ToolSettings.serializer(), settings))
        }
    }

    /** Drops the tool settings of canvases that are gone. */
    fun pruneTools() {
        val ids = ids()
        toolsDir.listFiles().orEmpty().filter { it.name.removeSuffix(".json") !in ids }.forEach { it.delete() }
    }

    fun ids(): Set<String> = synchronized(lock) {
        canvases.listFiles().orEmpty().filter { File(it, DOC).isFile }.mapTo(mutableSetOf()) { it.name }
    }

    fun list(): List<CanvasMeta> = synchronized(lock) {
        canvases.listFiles().orEmpty().mapNotNull { meta(it.name) }.sortedByDescending { it.modifiedAt }
    }

    // ---- folders ----

    private val folderFile = File(canvases, Folders.FILE)

    /** Every folder, tidied (see [Folders.tidy]). */
    fun folders(): List<Folder> = synchronized(lock) { Folders.tidy(readFolderFile(folderFile)) }

    /** Writes the folders as given (sync uses this). */
    fun writeFolders(folders: List<Folder>) = synchronized(lock) {
        writeAtomically(folderFile, json.encodeToString(FolderFile.serializer(), FolderFile(folders)))
    }

    fun createFolder(name: String, parent: String?): Folder = synchronized(lock) {
        val now = System.currentTimeMillis()
        val all = folders()
        val f = Folder(UUID.randomUUID().toString(), name, Folders.placeOf(parent, all), now, now)
        writeFolders(all + f)
        LiveCanvases.onLocalChange(null)
        f
    }

    fun renameFolder(id: String, name: String) = synchronized(lock) {
        writeFolders(Folders.rename(folders(), id, name, System.currentTimeMillis()))
        LiveCanvases.onLocalChange(null)
    }

    /** Moves canvases and folders into [target] (null: the main list). Canvases keep their dates. */
    fun move(canvasIds: Collection<String>, folderIds: Collection<String>, target: String?) = synchronized(lock) {
        val all = folders()
        val to = Folders.placeOf(target, all)
        if (folderIds.isNotEmpty()) writeFolders(Folders.move(all, folderIds, to, System.currentTimeMillis()))
        for (id in canvasIds) {
            val doc = runCatching { load(id) }.getOrNull() ?: continue
            val meta = meta(id) ?: continue
            if (doc.folder == to && meta.folder == to) continue
            writeAtomically(File(dir(id), DOC), json.encodeToString(CanvasDoc.serializer(), doc.copy(folder = to)))
            writeAtomically(File(dir(id), META), json.encodeToString(CanvasMeta.serializer(), meta.copy(folder = to)))
        }
        if (folderIds.isNotEmpty()) LiveCanvases.onLocalChange(null)
        canvasIds.forEach { LiveCanvases.onLocalChange(it) }
    }

    /** Deletes canvases, and folders with everything in them. */
    fun deleteItems(canvasIds: Collection<String>, folderIds: Collection<String>) = synchronized(lock) {
        val all = folders()
        val gone = Folders.subtree(all, folderIds)
        val inside = list().filter { Folders.placeOf(it.folder, all) in gone }.map { it.id }
        (canvasIds + inside).forEach { delete(it) }
        if (gone.isNotEmpty()) writeFolders(all.filter { it.id !in gone })
        if (gone.isNotEmpty()) LiveCanvases.onLocalChange(null)
        (canvasIds + inside).forEach { LiveCanvases.onLocalChange(it) }
    }

    private val folderBase = File(root, ".sync/folders-base.json")

    /** The folders as they were at the last sync. */
    fun folderBase(): List<Folder> = readFolderFile(folderBase)

    fun saveFolderBase(folders: List<Folder>) =
        writeAtomically(folderBase, json.encodeToString(FolderFile.serializer(), FolderFile(folders)))

    private fun readFolderFile(f: File): List<Folder> =
        runCatching { json.decodeFromString<FolderFile>(f.readText()).folders }.getOrDefault(emptyList())

    fun meta(id: String): CanvasMeta? = synchronized(lock) {
        runCatching { json.decodeFromString<CanvasMeta>(File(dir(id), META).readText()) }.getOrNull()
    }

    /**
     * The canvas, or null if there's none. Throws [UnreadableCanvas] if its file is there but
     * can't be read, so a damaged or newer canvas is never taken for a deleted or empty one.
     */
    fun load(id: String): CanvasDoc? = synchronized(lock) {
        val f = File(dir(id), DOC)
        if (!f.exists()) return@synchronized null
        try {
            json.decodeFromString<CanvasDoc>(f.readText())
        } catch (e: Exception) {
            throw UnreadableCanvas(e)
        }
    }

    /** Saves a canvas just edited here (an empty one is removed), dated now. */
    fun save(doc: CanvasDoc) = synchronized(lock) {
        if (doc.elements.isEmpty()) {
            dir(doc.id).deleteRecursively()
            return@synchronized
        }
        val now = System.currentTimeMillis()
        // a canvas already saved stays in its folder (moving is the list's job); a new one goes
        // where it was started
        val old = meta(doc.id)
        val folder = if (old != null) old.folder else doc.folder
        write(doc.copy(folder = folder), CanvasMeta(doc.id, doc.title, old?.createdAt ?: now, now, folder))
    }

    /** Saves only the view (pan and zoom), keeping the modified date. */
    fun saveView(doc: CanvasDoc) = synchronized(lock) {
        val d = dir(doc.id)
        if (doc.elements.isEmpty() || !File(d, DOC).isFile) return@synchronized
        writeAtomically(File(d, DOC), json.encodeToString(CanvasDoc.serializer(), doc.copy(folder = meta(doc.id)?.folder)))
    }

    /** Writes a canvas and its list entry as given (sync uses this, with the phone's dates). */
    fun write(doc: CanvasDoc, meta: CanvasMeta) = synchronized(lock) {
        val d = dir(doc.id).apply { mkdirs() }
        writeAtomically(File(d, DOC), json.encodeToString(CanvasDoc.serializer(), doc))
        writeAtomically(File(d, META), json.encodeToString(CanvasMeta.serializer(), meta))
    }

    fun delete(id: String) = synchronized(lock) { dir(id).deleteRecursively(); Unit }

    /** Deletes pictures and audio clips nothing points at any more. */
    fun pruneImages(doc: CanvasDoc) = synchronized(lock) {
        val used = mediaFiles(doc.elements)
        imageDir(doc.id).listFiles().orEmpty().filter { it.name !in used }.forEach { it.delete() }
    }

    // ---- the last-synced copies ----

    fun baseIds(): Set<String> =
        baseDir.listFiles().orEmpty().filter { it.name.endsWith(".json") }.mapTo(mutableSetOf()) { it.name.removeSuffix(".json") }

    fun loadBase(id: String): CanvasDoc? =
        runCatching { json.decodeFromString<CanvasDoc>(File(baseDir, "$id.json").readText()) }.getOrNull()

    fun saveBase(doc: CanvasDoc) = writeAtomically(File(baseDir, "${doc.id}.json"), json.encodeToString(CanvasDoc.serializer(), doc))

    fun deleteBase(id: String) { File(baseDir, "$id.json").delete() }

    private val phoneToolFile = File(root, ".sync/phone-tool")

    /**
     * Ties the last-synced copies to the phone tool they came from. If the sync is now with a
     * different tool (a new tool id: it starts empty), the old copies are dropped, so the sync sees
     * canvases that are only here as new rather than as deleted on the phone, and sends them over.
     */
    fun syncingWith(tool: String) = synchronized(lock) {
        val hadBase = baseIds().isNotEmpty() || folderBase.isFile
        // syncs from before the marker existed were all with the tool's first id
        val last = phoneToolFile.takeIf { it.isFile }?.readText()?.trim() ?: if (hadBase) PhoneLink.OLD_AUTHORITY else null
        if (last != null && last != tool) {
            baseDir.listFiles().orEmpty().forEach { it.delete() }
            folderBase.delete()
        }
        if (last != tool) writeAtomically(phoneToolFile, tool)
    }

    // ---- saving in the background, in order ----

    private val saver = Executors.newSingleThreadExecutor { r -> Thread(r, "canvas-saver").apply { isDaemon = true } }

    fun saveLater(doc: CanvasDoc, viewOnly: Boolean = false) {
        saver.execute { runCatching { if (viewOnly) saveView(doc) else save(doc) } }
    }

    /** Waits for background saves, e.g. before listing or syncing. */
    fun awaitSaves() {
        saver.submit {}.get()
    }

    // ---- pictures ----

    /**
     * Copies a picture into the canvas the way the phone does: upright, at most [MAX_EDGE] pixels
     * on its long side, as a JPEG. Returns the stored file name and its pixel size.
     */
    fun importImage(id: String, bytes: ByteArray): Triple<String, Int, Int>? {
        val src = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
        val turns = when (exifOrientation(bytes)) { 6 -> 1; 3 -> 2; 8 -> 3; else -> 0 }
        val f = minOf(1.0, MAX_EDGE.toDouble() / max(src.width, src.height))
        val sw = max(1, (src.width * f).roundToInt()); val sh = max(1, (src.height * f).roundToInt())
        val (w, h) = if (turns % 2 == 1) sh to sw else sw to sh
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.color = java.awt.Color.WHITE
        g.fillRect(0, 0, w, h)
        val t = AffineTransform()
        when (turns) {
            1 -> { t.translate(w.toDouble(), 0.0); t.rotate(Math.PI / 2) }
            2 -> { t.translate(w.toDouble(), h.toDouble()); t.rotate(Math.PI) }
            3 -> { t.translate(0.0, h.toDouble()); t.rotate(-Math.PI / 2) }
        }
        g.transform(t)
        g.drawImage(src, 0, 0, sw, sh, null)
        g.dispose()

        val name = "${UUID.randomUUID()}.jpg"
        val file = imageFile(id, name).apply { parentFile.mkdirs() }
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        file.outputStream().use { os ->
            ImageIO.createImageOutputStream(os).use { ios ->
                writer.output = ios
                val param = writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = 0.88f
                }
                writer.write(null, IIOImage(out, null, null), param)
            }
        }
        writer.dispose()
        return Triple(name, w, h)
    }

    private fun writeAtomically(file: File, text: String) {
        file.parentFile.mkdirs()
        val tmp = File(file.parentFile, "." + file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        const val DOC = "canvas.json"
        const val META = "meta.json"
        const val MAX_EDGE = 1600

        /** The same JSON settings as the phone's CanvasStore. */
        val json = Json { ignoreUnknownKeys = true }

        fun default() = Library(File(System.getProperty("user.home"), "Documents/Bright Ideas"))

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
                    if (marker == 0xE1 && String(b, i + 4, 4, Charsets.ISO_8859_1) == "Exif") {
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
    }
}
