package com.andre.ideas.web

import com.andre.ideas.LiveCanvases
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.CanvasMeta
import com.andre.ideas.model.Folder
import com.andre.ideas.model.FolderFile
import com.andre.ideas.model.Folders
import com.andre.ideas.model.SyncLibrary
import com.andre.ideas.model.ToolSettings
import com.andre.ideas.model.UnreadableCanvas
import com.andre.ideas.model.mediaFiles
import com.andre.ideas.web.platform.File
import com.andre.ideas.web.platform.MemoryFiles
import com.andre.ideas.web.platform.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * The website's canvases. Everything is held in memory; with "Keep canvases on this computer"
 * on ([idb] set), every change is also written to the browser's own database (IndexedDB) and read
 * back when the page opens, so canvases are there offline. Off, nothing is kept once the tab closes.
 *
 * Media (pictures and clips) live at `media/<canvasId>/<name>`: in [MemoryFiles] when not kept,
 * in the database's "media" store when kept (plus [MemoryFiles] for clips just recorded).
 */
class WebLibrary private constructor(private val idb: Idb?, private val scope: CoroutineScope) : SyncLibrary {
    private val docs = HashMap<String, CanvasDoc>()
    private val metas = HashMap<String, CanvasMeta>()
    /** Canvases whose stored text can't be read (damaged, or from a newer version): never overwritten. */
    private val unreadable = HashSet<String>()
    private var folderList: List<Folder> = emptyList()
    private val tools = HashMap<String, ToolSettings>()

    val kept get() = idb != null

    // ---- writing to the database, in order ----

    private var last: Job? = null

    private fun persist(op: suspend (Idb) -> Unit) {
        val db = idb ?: return
        val before = last
        last = scope.launch {
            before?.join()
            runCatching { op(db) }
        }
    }

    suspend fun awaitSaves() { last?.join() }

    // ---- canvases ----

    fun ids(): Set<String> = docs.keys.toSet() + unreadable

    fun list(): List<CanvasMeta> = metas.values.filter { it.id in docs || it.id in unreadable }.sortedByDescending { it.modifiedAt }

    fun meta(id: String): CanvasMeta? = metas[id]

    /** The canvas, or null if there's none. Throws [UnreadableCanvas] if it's there but can't be read. */
    fun load(id: String): CanvasDoc? {
        if (id in unreadable) throw UnreadableCanvas(IllegalStateException("can't read canvas $id"))
        return docs[id]
    }

    /** Saves a canvas just edited here (an empty one is removed), dated now. */
    fun save(doc: CanvasDoc) {
        if (doc.id in unreadable) return
        if (doc.elements.isEmpty()) {
            delete(doc.id)
            return
        }
        val now = now()
        // a canvas already saved stays in its folder (moving is the list's job); a new one goes where it was started
        val old = metas[doc.id]
        val folder = if (old != null) old.folder else doc.folder
        write(doc.copy(folder = folder), CanvasMeta(doc.id, doc.title, old?.createdAt ?: now, now, folder))
    }

    /** Saves only the view (pan and zoom), keeping the modified date. */
    fun saveView(doc: CanvasDoc) {
        if (doc.elements.isEmpty() || doc.id !in docs) return
        val d = doc.copy(folder = metas[doc.id]?.folder)
        docs[doc.id] = d
        persist { it.putText("doc/${d.id}", json.encodeToString(CanvasDoc.serializer(), d)) }
    }

    fun saveLater(doc: CanvasDoc, viewOnly: Boolean = false) = if (viewOnly) saveView(doc) else save(doc)

    /** Writes a canvas and its list entry as given. */
    fun write(doc: CanvasDoc, meta: CanvasMeta) {
        docs[doc.id] = doc
        metas[doc.id] = meta
        persist {
            it.putText("doc/${doc.id}", json.encodeToString(CanvasDoc.serializer(), doc))
            it.putText("meta/${doc.id}", json.encodeToString(CanvasMeta.serializer(), meta))
        }
    }

    fun delete(id: String) {
        docs.remove(id); metas.remove(id); unreadable.remove(id); tools.remove(id)
        val prefix = "media/$id/"
        MemoryFiles.files.keys.filter { it.startsWith(prefix) }.forEach { MemoryFiles.files.remove(it) }
        persist { db ->
            db.deleteText("doc/$id"); db.deleteText("meta/$id"); db.deleteText("tools/$id")
            db.byteKeys(prefix).forEach { db.deleteBytes(it) }
        }
    }

    // ---- folders ----

    fun allFolders(): List<Folder> = Folders.tidy(folderList)

    fun writeFolders(folders: List<Folder>) {
        folderList = folders
        persist { it.putText("folders", json.encodeToString(FolderFile.serializer(), FolderFile(folders))) }
    }

    fun createFolder(name: String, parent: String?): Folder {
        val now = now()
        val all = allFolders()
        val f = Folder(UUID.randomUUID(), name, Folders.placeOf(parent, all), now, now)
        writeFolders(all + f)
        LiveCanvases.onLocalChange(null)
        return f
    }

    fun renameFolder(id: String, name: String) {
        writeFolders(Folders.rename(allFolders(), id, name, now()))
        LiveCanvases.onLocalChange(null)
    }

    /** Moves canvases and folders into [target] (null: the main list). Canvases keep their dates. */
    fun move(canvasIds: Collection<String>, folderIds: Collection<String>, target: String?) {
        val all = allFolders()
        val to = Folders.placeOf(target, all)
        if (folderIds.isNotEmpty()) writeFolders(Folders.move(all, folderIds, to, now()))
        for (id in canvasIds) {
            val doc = docs[id] ?: continue
            val meta = metas[id] ?: continue
            if (doc.folder == to && meta.folder == to) continue
            write(doc.copy(folder = to), meta.copy(folder = to))
        }
        if (folderIds.isNotEmpty()) LiveCanvases.onLocalChange(null)
        canvasIds.forEach { LiveCanvases.onLocalChange(it) }
    }

    /** Deletes canvases, and folders with everything in them. */
    fun deleteItems(canvasIds: Collection<String>, folderIds: Collection<String>) {
        val all = allFolders()
        val gone = Folders.subtree(all, folderIds)
        val inside = list().filter { Folders.placeOf(it.folder, all) in gone }.map { it.id }
        (canvasIds + inside).forEach { delete(it) }
        if (gone.isNotEmpty()) writeFolders(all.filter { it.id !in gone })
        if (gone.isNotEmpty()) LiveCanvases.onLocalChange(null)
        (canvasIds + inside).forEach { LiveCanvases.onLocalChange(it) }
    }

    // ---- tool settings (this browser's, never synced) ----

    fun loadTools(id: String): ToolSettings = tools[id] ?: ToolSettings()

    fun saveTools(id: String, settings: ToolSettings) {
        tools[id] = settings
        persist { it.putText("tools/$id", json.encodeToString(ToolSettings.serializer(), settings)) }
    }

    // ---- media ----

    fun mediaFile(canvasId: String, name: String) = File("media/$canvasId/$name")

    suspend fun readMediaPath(path: String): ByteArray? = MemoryFiles.files[path] ?: idb?.getBytes(path)

    suspend fun putMedia(canvasId: String, name: String, bytes: ByteArray) {
        val path = "media/$canvasId/$name"
        if (idb != null) {
            idb.putBytes(path, bytes)
            MemoryFiles.files.remove(path)
        } else {
            MemoryFiles.files[path] = bytes
        }
    }

    /** Deletes pictures and clips nothing in [doc] uses any more. */
    suspend fun pruneImages(doc: CanvasDoc) {
        val used = mediaFiles(doc.elements)
        val prefix = "media/${doc.id}/"
        MemoryFiles.files.keys.filter { it.startsWith(prefix) && it.removePrefix(prefix) !in used && !it.removePrefix(prefix).startsWith(".") }
            .forEach { MemoryFiles.files.remove(it) }
        idb?.byteKeys(prefix)?.filter { it.removePrefix(prefix) !in used }?.forEach { idb.deleteBytes(it) }
    }

    /** Copies of the pictures and clips Copy or Cut last took, so any canvas can paste them later. */
    private val clipboard = HashMap<String, ByteArray>()

    fun clipMedia(canvasId: String, names: Set<String>) {
        clipboard.clear()
        scope.launch {
            names.forEach { n -> readMediaPath("media/$canvasId/$n")?.let { clipboard[n] = it } }
        }
    }

    suspend fun pasteMedia(canvasId: String, names: Set<String>) {
        names.forEach { n ->
            if (!hasMedia(canvasId, n)) clipboard[n]?.let { putMedia(canvasId, n, it) }
        }
    }

    // ---- what the live sync sees ----

    override suspend fun canvasIds(): Set<String> = ids()
    override suspend fun canvas(id: String): CanvasDoc? = load(id)

    override suspend fun putCanvas(doc: CanvasDoc) {
        if (doc.elements.isEmpty()) { delete(doc.id); return }
        val before = docs[doc.id]
        val meta = metas[doc.id]
        val now = now()
        // keep this browser's own view of it
        val out = before?.let { doc.copy(viewX = it.viewX, viewY = it.viewY, viewScale = it.viewScale) } ?: doc
        unreadable.remove(doc.id)
        write(out, CanvasMeta(doc.id, doc.title, meta?.createdAt ?: now, now, doc.folder))
    }

    override suspend fun deleteCanvas(id: String) = delete(id)

    override suspend fun setFolder(canvasId: String, folder: String?) {
        val doc = docs[canvasId] ?: return
        val meta = metas[canvasId] ?: return
        write(doc.copy(folder = folder), meta.copy(folder = folder))
    }

    override suspend fun folders(): List<Folder> = allFolders()
    override suspend fun putFolders(folders: List<Folder>) = writeFolders(folders)
    override suspend fun readMedia(canvasId: String, name: String) = readMediaPath("media/$canvasId/$name")

    override suspend fun hasMedia(canvasId: String, name: String): Boolean {
        val path = "media/$canvasId/$name"
        return path in MemoryFiles.files || idb?.byteKeys(path)?.contains(path) == true
    }

    override suspend fun writeMedia(canvasId: String, name: String, bytes: ByteArray) = putMedia(canvasId, name, bytes)

    // ---- what this browser's sync remembers ----

    suspend fun loadSyncState(): String? = idb?.getText("sync/state") ?: syncStateInMemory

    suspend fun saveSyncState(text: String) {
        if (idb != null) idb.putText("sync/state", text) else syncStateInMemory = text
    }

    private var syncStateInMemory: String? = null

    companion object {
        val json = Json { ignoreUnknownKeys = true }

        fun now(): Long = Clock.System.now().toEpochMilliseconds()

        /** Opens the library: from the browser's database if [keep], else empty. */
        suspend fun open(keep: Boolean, scope: CoroutineScope): WebLibrary {
            val idb = if (keep) runCatching { Idb.open() }.getOrNull() else null
            val lib = WebLibrary(idb, scope)
            if (idb != null) lib.readAll(idb)
            // a clip finished recording (or one deleted) goes to (or from) the database
            MemoryFiles.onChange = { path, bytes ->
                if (path.startsWith("media/") && !path.substringAfterLast('/').startsWith(".")) {
                    lib.persist { db -> if (bytes == null) db.deleteBytes(path) else db.putBytes(path, bytes) }
                }
            }
            return lib
        }
    }

    private suspend fun readAll(db: Idb) {
        for (key in db.textKeys("doc/")) {
            val id = key.removePrefix("doc/")
            val text = db.getText(key) ?: continue
            runCatching { json.decodeFromString(CanvasDoc.serializer(), text) }
                .onSuccess { docs[id] = it }
                .onFailure { unreadable += id }
        }
        for (key in db.textKeys("meta/")) {
            val text = db.getText(key) ?: continue
            runCatching { json.decodeFromString(CanvasMeta.serializer(), text) }.onSuccess { metas[it.id] = it }
        }
        db.getText("folders")?.let { t -> runCatching { folderList = json.decodeFromString(FolderFile.serializer(), t).folders } }
        for (key in db.textKeys("tools/")) {
            val text = db.getText(key) ?: continue
            runCatching { tools[key.removePrefix("tools/")] = json.decodeFromString(ToolSettings.serializer(), text) }
        }
        // a canvas without its list entry still shows
        for ((id, d) in docs) if (id !in metas) metas[id] = CanvasMeta(id, d.title, 0L, 0L, d.folder)
        for (id in unreadable) if (id !in metas) metas[id] = CanvasMeta(id, "Can't be opened", 0L, 0L, null)
    }
}
