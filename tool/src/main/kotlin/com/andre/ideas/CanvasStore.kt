package com.andre.ideas

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import com.andre.ideas.model.mediaFiles
import com.andre.ideas.model.ClipWriter
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.CanvasMeta
import com.andre.ideas.model.Folder
import com.andre.ideas.model.FolderFile
import com.andre.ideas.model.Folders
import com.andre.ideas.model.ToolSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import com.andre.ideas.model.UnreadableCanvas
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

/**
 * Canvases live in the tool's private storage, one folder per canvas:
 * `shared/canvases/<id>/canvas.json` (the canvas), `meta.json` (title and dates, for the list)
 * and `images/` (photos copied in from the library), plus `shared/canvases/folders.json` (the
 * folders; each canvas names its own folder). `shared/` is the folder LightOS's Tool
 * Manager can reach over USB, so the desktop app can sync it; nothing leaves the phone otherwise.
 */
class CanvasStore(val filesDir: File) : CanvasFiles {
    private val root = File(filesDir, "shared/canvases").apply {
        // until v0.8.0 canvases sat in files/canvases, and before that they were files/notes
        if (!exists()) {
            parentFile?.mkdirs()
            val older = listOf(File(filesDir, "canvases"), File(filesDir, "notes"))
            older.firstOrNull { it.isDirectory }?.renameTo(this)
        }
        mkdirs()
        listFiles().orEmpty().forEach { d ->
            val oldDoc = File(d, "note.json")
            if (oldDoc.isFile && !File(d, DOC).exists()) oldDoc.renameTo(File(d, DOC))
        }
    }

    /**
     * Copies of the pictures and audio clips that Copy or Cut last took, so they can be pasted
     * into any canvas even after their own canvas drops them. Not shared with Tool Manager.
     */
    private val clipDir = File(filesDir, "clipboard")

    /**
     * Each canvas's own tool settings, `<id>.json` (see [ToolSettings]). Kept apart from the
     * canvases so they're never shared with Tool Manager or synced.
     */
    private val toolsDir = File(filesDir, "tool-settings")

    private fun dir(id: String) = File(root, id)
    fun imageDir(id: String) = File(dir(id), "images")

    suspend fun listCanvases(): List<CanvasMeta> = withContext(Dispatchers.IO) {
        lock.withLock {
            listCanvasesLocked()
        }
    }

    /** Every folder, tidied (see [Folders.tidy]), and every canvas, newest first. */
    suspend fun listAll(): Pair<List<Folder>, List<CanvasMeta>> = withContext(Dispatchers.IO) {
        lock.withLock {
            val canvases = listCanvasesLocked()
            // settings of canvases that are gone (deleted, left empty, or deleted by a sync)
            val ids = canvases.mapTo(HashSet()) { it.id }
            toolsDir.listFiles().orEmpty().filter { it.name.removeSuffix(".json") !in ids }.forEach { it.delete() }
            readFolders() to canvases
        }
    }

    /** Canvas [id]'s tool settings, or the defaults (a new canvas, or one never opened here). */
    override fun loadTools(id: String): ToolSettings =
        runCatching { json.decodeFromString<ToolSettings>(File(toolsDir, "$id.json").readText()) }
            .getOrNull() ?: ToolSettings()

    /** Saves canvas [id]'s tool settings in the background; only the latest is written. */
    override fun saveTools(id: String, settings: ToolSettings) {
        synchronized(toolsPending) { toolsPending[id] = settings }
        val job = saveScope.launch {
            toolsLock.withLock {
                val s = synchronized(toolsPending) { toolsPending.remove(id) } ?: return@withLock
                runCatching {
                    toolsDir.mkdirs()
                    writeAtomically(File(toolsDir, "$id.json"), json.encodeToString(ToolSettings.serializer(), s))
                }
            }
        }
        synchronized(pending) { pending += job }
        job.invokeOnCompletion { synchronized(pending) { pending -= job } }
    }

    private fun listCanvasesLocked() = root.listFiles().orEmpty()
        .mapNotNull { d -> runCatching { json.decodeFromString<CanvasMeta>(File(d, META).readText()) }.getOrNull() }
        .sortedByDescending { it.modifiedAt }

    private val folderFile get() = File(root, Folders.FILE)

    private fun readFolders(): List<Folder> = Folders.tidy(
        runCatching { json.decodeFromString<FolderFile>(folderFile.readText()).folders }.getOrDefault(emptyList()),
    )

    private fun writeFolders(folders: List<Folder>) =
        writeAtomically(folderFile, json.encodeToString(FolderFile.serializer(), FolderFile(folders)))

    /** Makes a folder called [name] inside [parent] (null: the main list). */
    suspend fun createFolder(name: String, parent: String?): Folder = withContext(Dispatchers.IO) {
        lock.withLock {
            val now = System.currentTimeMillis()
            val folder = Folder(UUID.randomUUID().toString(), name, Folders.placeOf(parent, readFolders()), now, now)
            writeFolders(readFolders() + folder)
            folder
        }
    }.also { LiveCanvases.onLocalChange(null) }

    suspend fun renameFolder(id: String, name: String) = withContext(Dispatchers.IO) {
        lock.withLock { writeFolders(Folders.rename(readFolders(), id, name, System.currentTimeMillis())) }
        LiveCanvases.onLocalChange(null)
    }

    /**
     * Moves canvases and folders into [target] (null: the main list). A folder can't go inside
     * itself; those stay where they are. Moving isn't an edit, so canvases keep their dates.
     */
    suspend fun move(canvasIds: Collection<String>, folderIds: Collection<String>, target: String?) = withContext(Dispatchers.IO) {
        lock.withLock {
            val folders = readFolders()
            val to = Folders.placeOf(target, folders)
            if (folderIds.isNotEmpty()) writeFolders(Folders.move(folders, folderIds, to, System.currentTimeMillis()))
            for (id in canvasIds) {
                val d = dir(id)
                val doc = runCatching { json.decodeFromString<CanvasDoc>(File(d, DOC).readText()) }.getOrNull() ?: continue
                val meta = runCatching { json.decodeFromString<CanvasMeta>(File(d, META).readText()) }.getOrNull() ?: continue
                if (doc.folder == to && meta.folder == to) continue
                writeAtomically(File(d, DOC), json.encodeToString(CanvasDoc.serializer(), doc.copy(folder = to)))
                writeAtomically(File(d, META), json.encodeToString(CanvasMeta.serializer(), meta.copy(folder = to)))
            }
        }
        if (folderIds.isNotEmpty()) LiveCanvases.onLocalChange(null)
        canvasIds.forEach { LiveCanvases.onLocalChange(it) }
    }

    /** Every folder, as stored, replaced by [folders] (the live sync's). */
    suspend fun putFolders(folders: List<Folder>) = withContext(Dispatchers.IO) {
        lock.withLock { writeFolders(folders) }
    }

    /** Deletes canvases, and folders with everything inside them. */
    suspend fun deleteItems(canvasIds: Collection<String>, folderIds: Collection<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val folders = readFolders()
            val gone = Folders.subtree(folders, folderIds)
            val inside = listCanvasesLocked().filter { Folders.placeOf(it.folder, folders) in gone }.map { it.id }
            (canvasIds + inside).forEach { dir(it).deleteRecursively() }
            if (gone.isNotEmpty()) writeFolders(folders.filter { it.id !in gone })
            if (gone.isNotEmpty()) LiveCanvases.onLocalChange(null)
            (canvasIds + inside).forEach { LiveCanvases.onLocalChange(it) }
        }
    }

    /**
     * The canvas, or null if there's none. Throws [UnreadableCanvas] if its file is there but
     * can't be read (damaged, or saved by a newer version), so it's never taken for an empty
     * canvas and saved over.
     */
    override suspend fun load(id: String): CanvasDoc? = withContext(Dispatchers.IO) {
        lock.withLock {
            val f = File(dir(id), DOC)
            if (!f.exists()) return@withLock null
            try {
                json.decodeFromString<CanvasDoc>(f.readText())
            } catch (e: Exception) {
                throw UnreadableCanvas(e)
            }
        }
    }

    /** Saves in the background, so leaving a canvas never drops the last change. */
    override fun saveLater(doc: CanvasDoc, viewOnly: Boolean) {
        // a failed save (storage full) mustn't crash the tool; the next change tries again
        val job = saveScope.launch { runCatching { if (viewOnly) saveView(doc) else save(doc) } }
        synchronized(pending) { pending += job }
        job.invokeOnCompletion { synchronized(pending) { pending -= job } }
    }

    /** Waits for background saves, so the list shows the latest titles. */
    override suspend fun awaitSaves() {
        synchronized(pending) { pending.toList() }.forEach { it.join() }
    }

    /** Saves the canvas, or removes it if it's empty. */
    suspend fun save(doc: CanvasDoc) = withContext(Dispatchers.IO) {
        lock.withLock {
            val d = dir(doc.id)
            if (doc.elements.isEmpty()) {
                d.deleteRecursively()
                return@withLock
            }
            d.mkdirs()
            val metaFile = File(d, META)
            val old = runCatching { json.decodeFromString<CanvasMeta>(metaFile.readText()) }.getOrNull()
            val now = System.currentTimeMillis()
            // the folder is the list's business: a canvas already saved stays where it was put
            // (it may have been moved by a sync while open); a new one goes where it was started
            val folder = if (old != null) old.folder else doc.folder
            writeAtomically(File(d, DOC), json.encodeToString(CanvasDoc.serializer(), doc.copy(folder = folder)))
            val meta = CanvasMeta(doc.id, doc.title, old?.createdAt ?: now, now, folder)
            writeAtomically(metaFile, json.encodeToString(CanvasMeta.serializer(), meta))
        }
    }

    /** Saves only the view (pan and zoom) without touching the canvas's modified date. */
    suspend fun saveView(doc: CanvasDoc) = withContext(Dispatchers.IO) {
        lock.withLock {
            val d = dir(doc.id)
            if (doc.elements.isEmpty() || !d.exists()) return@withLock
            val folder = runCatching { json.decodeFromString<CanvasMeta>(File(d, META).readText()) }.getOrNull()?.folder
            writeAtomically(File(d, DOC), json.encodeToString(CanvasDoc.serializer(), doc.copy(folder = folder)))
        }
    }

    suspend fun delete(ids: Collection<String>) = withContext(Dispatchers.IO) {
        lock.withLock { ids.forEach { dir(it).deleteRecursively() } }
    }

    /**
     * Deletes photos and audio clips no element points at any more (left over from deletes, once
     * undo is gone), and any recording left half-written.
     */
    override suspend fun pruneImages(doc: CanvasDoc) = withContext(Dispatchers.IO) {
        lock.withLock {
            val used = mediaFiles(doc.elements)
            imageDir(doc.id).listFiles().orEmpty().filter { it.name !in used }.forEach { it.delete() }
        }
    }

    /**
     * Copies a photo into the canvas, upright and at most [MAX_EDGE] pixels on its long side.
     * Returns the stored file name and its pixel size.
     */
    override suspend fun importImage(canvasId: String, bytes: ByteArray): Triple<String, Int, Int>? = withContext(Dispatchers.IO) {
        runCatching {
            val bitmap = decodeSampled(bytes, MAX_EDGE) ?: return@withContext null
            val upright = rotateForExif(bitmap, bytes)
            val name = "${UUID.randomUUID()}.jpg"
            val dir = imageDir(canvasId).apply { mkdirs() }
            File(dir, name).outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            Triple(name, upright.width, upright.height)
        }.getOrNull() // out of memory or storage: the photo just isn't added
    }

    override fun imageFile(canvasId: String, name: String) = File(imageDir(canvasId), name)

    /**
     * Keeps copies of [names] (media files of [canvasId]) for pasting later, replacing what the
     * last copy kept. Runs in the background, past the canvas closing; [pasteMedia] waits for it.
     */
    override fun clipMedia(canvasId: String, names: Set<String>) {
        val job = saveScope.launch {
            lock.withLock {
                runCatching {
                    clipDir.deleteRecursively()
                    clipDir.mkdirs()
                    names.forEach { n ->
                        imageFile(canvasId, n).takeIf { it.isFile }?.copyTo(File(clipDir, n), overwrite = true)
                    }
                }
            }
        }
        clipJob = job
    }

    /** Puts the kept copies of [names] into [canvasId]'s media folder, where they're missing. */
    override suspend fun pasteMedia(canvasId: String, names: Set<String>) {
        clipJob?.join()
        if (names.isEmpty()) return
        withContext(Dispatchers.IO) {
            lock.withLock {
                val dir = imageDir(canvasId).apply { mkdirs() }
                names.forEach { n ->
                    val to = File(dir, n)
                    if (!to.exists()) runCatching { File(clipDir, n).takeIf { it.isFile }?.copyTo(to) }
                }
            }
        }
    }

    /** Starts a new recording for [canvasId]: samples go to a hidden file until [ClipWriter.finish]. */
    override fun newRecording(canvasId: String): ClipWriter = ClipWriter(imageDir(canvasId).apply { mkdirs() })

    private fun writeAtomically(file: File, text: String) {
        // dot-prefixed, so Tool Manager (and the desktop sync) never lists a half-written file
        val tmp = File(file.parentFile, "." + file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        private const val DOC = "canvas.json"
        private const val META = "meta.json"
        const val MAX_EDGE = 1600

        val json = Json { ignoreUnknownKeys = true }

        /**
         * Bumped when something outside the tool (the desktop app, through Tool Manager) changed
         * the canvases, so open screens reload.
         */
        val changedElsewhere = MutableStateFlow(0L)

        /** One lock for every store instance: each screen makes its own. */
        private val lock = Mutex()

        private val pending = mutableSetOf<Job>()
        private val toolsPending = mutableMapOf<String, ToolSettings>()
        private val toolsLock = Mutex()
        private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var clipJob: Job? = null

        /** Decodes [bytes] scaled down by powers of two until the long edge fits [maxEdge]. */
        fun decodeSampled(bytes: ByteArray, maxEdge: Int): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxEdge || bounds.outHeight / (sample * 2) >= maxEdge) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
            val long = maxOf(decoded.width, decoded.height)
            if (long <= maxEdge) return decoded
            val f = maxEdge.toFloat() / long
            return Bitmap.createScaledBitmap(decoded, (decoded.width * f).toInt(), (decoded.height * f).toInt(), true)
        }

        fun rotateForExif(bitmap: Bitmap, bytes: ByteArray): Bitmap {
            val orientation = runCatching {
                ExifInterface(ByteArrayInputStream(bytes))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            val degrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> return bitmap
            }
            val m = Matrix().apply { postRotate(degrees) }
            return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        }
    }
}
