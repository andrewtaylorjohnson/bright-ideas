package com.andre.ideas.desktop

import com.andre.ideas.Pairing
import com.andre.ideas.PairingCode
import com.andre.ideas.SyncClient
import com.andre.ideas.SyncServer
import com.andre.ideas.SyncStatus
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.CanvasMeta
import com.andre.ideas.model.Folder
import com.andre.ideas.model.LiveSync
import com.andre.ideas.model.SyncLibrary
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The desktop's side of the live sync (until the website replaces this app): pairs with the
 * user's sync server and keeps [library] in step with it while the app is open. The pairing
 * key is kept in [dir] (by default `%APPDATA%\Bright Ideas\sync`), never beside the canvases.
 */
class DesktopSync(
    private val library: Library,
    private val dir: File = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "Bright Ideas/sync"),
    private val device: String = "Laptop",
    /** Called (on the main thread) after other devices' changes were taken in. */
    var onRemoteChange: (Set<String>) -> Unit = {},
    /** Off only for a second test device in the same process (see LiveSyncCheck). */
    private val openCanvases: Boolean = true,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var client: SyncClient? = null
    private var follow: Job? = null

    private val _status = MutableStateFlow(SyncStatus.Off)
    val status: StateFlow<SyncStatus> = _status

    val http by lazy { HttpClient(OkHttp) { install(WebSockets) } }

    private val pairingFile get() = File(dir, "pairing.json")
    private val stateFile get() = File(dir, "state.json")

    val pairing: Pairing?
        get() = runCatching { LiveSync.json.decodeFromString(Pairing.serializer(), pairingFile.readText()) }.getOrNull()

    fun start() {
        if (client != null) return
        val p = pairing ?: return
        val c = SyncClient(
            p, LibrarySyncLibrary(library), http,
            loadState = { withContext(Dispatchers.IO) { runCatching { stateFile.readText() }.getOrNull() } },
            saveState = { text -> withContext(Dispatchers.IO) { writeAtomically(stateFile, text) } },
            onRemoteChange = { onRemoteChange(it) },
            scope = scope,
            openCanvases = openCanvases,
        )
        client = c
        follow = scope.launch { c.status.collect { s -> _status.value = s } }
        c.start()
    }

    /** Why the last connection or change failed, if one did. */
    val lastError: String? get() = client?.lastError

    fun stop() {
        client?.stop()
        client = null
        follow?.cancel()
        _status.value = SyncStatus.Off
    }

    /** Pairs this computer: the first device with the server's setup secret, any other with a code. */
    suspend fun pair(url: String, secretOrCode: String): String? {
        val s = secretOrCode.trim()
        val p = try {
            if (s.length == 6 && s.all { it.isDigit() }) SyncServer.pair(http, url, s, device)
            else SyncServer.setup(http, url, s, device)
        } catch (e: Exception) {
            return e.message ?: "Couldn't reach the server"
        }
        stop()
        withContext(Dispatchers.IO) {
            stateFile.delete()
            writeAtomically(pairingFile, LiveSync.json.encodeToString(Pairing.serializer(), p))
        }
        start()
        return null
    }

    /** A code (and its QR text) that pairs another device, good for 5 minutes. */
    suspend fun newCode(): PairingCode? {
        val p = pairing ?: return null
        return runCatching { SyncServer.newCode(http, p) }.getOrNull()
    }

    fun unpair() {
        stop()
        dir.deleteRecursively()
    }

    private fun writeAtomically(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "." + file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}

/** The desktop's [Library] as the live sync sees it. */
class LibrarySyncLibrary(private val library: Library) : SyncLibrary {
    override suspend fun canvasIds() = withContext(Dispatchers.IO) { library.ids() }

    override suspend fun canvas(id: String): CanvasDoc? = withContext(Dispatchers.IO) { library.load(id) }

    override suspend fun putCanvas(doc: CanvasDoc) = withContext(Dispatchers.IO) {
        if (doc.elements.isEmpty()) {
            library.delete(doc.id)
            return@withContext
        }
        val before = runCatching { library.load(doc.id) }.getOrNull()
        val meta = library.meta(doc.id)
        val now = System.currentTimeMillis()
        // keep this computer's own view of it
        val out = before?.let { doc.copy(viewX = it.viewX, viewY = it.viewY, viewScale = it.viewScale) } ?: doc
        library.write(out, CanvasMeta(doc.id, doc.title, meta?.createdAt ?: now, now, doc.folder))
    }

    override suspend fun deleteCanvas(id: String) = withContext(Dispatchers.IO) { library.delete(id) }

    override suspend fun setFolder(canvasId: String, folder: String?) = withContext(Dispatchers.IO) {
        val doc = runCatching { library.load(canvasId) }.getOrNull() ?: return@withContext
        val meta = library.meta(canvasId) ?: return@withContext
        library.write(doc.copy(folder = folder), meta.copy(folder = folder))
    }

    override suspend fun folders(): List<Folder> = withContext(Dispatchers.IO) { library.folders() }

    override suspend fun putFolders(folders: List<Folder>) = withContext(Dispatchers.IO) { library.writeFolders(folders) }

    override suspend fun readMedia(canvasId: String, name: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { library.imageFile(canvasId, name).readBytes() }.getOrNull()
    }

    override suspend fun hasMedia(canvasId: String, name: String) = withContext(Dispatchers.IO) {
        library.imageFile(canvasId, name).isFile
    }

    override suspend fun writeMedia(canvasId: String, name: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val f = library.imageFile(canvasId, name)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, ".$name.part")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) tmp.delete()
        Unit
    }
}
