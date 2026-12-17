package com.andre.ideas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.Folder
import com.andre.ideas.model.SyncLibrary
import com.andre.ideas.model.LiveSync
import com.thelightphone.sdk.LightQrCodeScanner
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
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
 * The phone's side of the live sync: off until the phone is paired with the user's own sync
 * server (by scanning a QR code another paired device shows); then on while the tool is in use.
 * The pairing and what's been synced are kept in `files/sync/` (not in `shared/`, so Tool
 * Manager never serves the key).
 */
object PhoneSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var client: SyncClient? = null
    private var follow: Job? = null
    private var filesDir: File? = null

    private val _status = MutableStateFlow(SyncStatus.Off)
    val status: StateFlow<SyncStatus> = _status

    val http by lazy { HttpClient(OkHttp) { install(WebSockets) } }

    private fun dir(files: File) = File(files, "sync")
    private fun pairingFile(files: File) = File(dir(files), "pairing.json")
    private fun stateFile(files: File) = File(dir(files), "state.json")

    fun pairing(files: File): Pairing? = runCatching {
        LiveSync.json.decodeFromString(Pairing.serializer(), pairingFile(files).readText())
    }.getOrNull()

    /** Starts syncing, if the phone is paired (call whenever a screen of the tool shows). */
    fun start(files: File) {
        filesDir = files
        if (client != null) return
        val p = pairing(files) ?: run { _status.value = SyncStatus.Off; return }
        val store = CanvasStore(files)
        val c = SyncClient(
            p, StoreSyncLibrary(store), http,
            loadState = { withContext(Dispatchers.IO) { runCatching { stateFile(files).readText() }.getOrNull() } },
            saveState = { text -> withContext(Dispatchers.IO) { writeAtomically(stateFile(files), text) } },
            onRemoteChange = { CanvasStore.changedElsewhere.value = System.currentTimeMillis() },
            scope = scope,
        )
        client = c
        follow = scope.launch { c.status.collect { s -> _status.value = s; if (s == SyncStatus.Unpaired) stop() } }
        c.start()
    }

    /** Stops syncing (the tool was put away); [start] picks up where it left off. */
    fun stop() {
        client?.stop()
        client = null
        follow?.cancel()
        if (_status.value != SyncStatus.Unpaired) _status.value = SyncStatus.Off
    }

    /** Pairs with the server in a scanned QR code, then starts syncing. Returns why not, if it couldn't. */
    suspend fun pair(files: File, qr: String): String? {
        val code = SyncClient.parseQr(qr) ?: return "That isn't a Bright Ideas pairing code."
        val p = try {
            SyncServer.pair(http, code.url, code.code, "Light Phone")
        } catch (e: Exception) {
            return "Couldn't pair: ${e.message ?: "no connection"}"
        }
        stop()
        withContext(Dispatchers.IO) {
            stateFile(files).delete()
            writeAtomically(pairingFile(files), LiveSync.json.encodeToString(Pairing.serializer(), p))
        }
        _status.value = SyncStatus.Off
        start(files)
        return null
    }

    /** Stops syncing with the server and forgets it (the canvases stay on the phone). */
    suspend fun unpair(files: File) {
        stop()
        withContext(Dispatchers.IO) { dir(files).deleteRecursively() }
        _status.value = SyncStatus.Off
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

/** The phone's [CanvasStore] as the live sync sees it. */
private class StoreSyncLibrary(private val store: CanvasStore) : SyncLibrary {
    override suspend fun canvasIds() = store.listCanvases().mapTo(HashSet()) { it.id }

    override suspend fun canvas(id: String): CanvasDoc? = store.load(id)

    override suspend fun putCanvas(doc: CanvasDoc) {
        val before = runCatching { store.load(doc.id) }.getOrNull()
        // keep this phone's own view of it
        val view = before?.let { doc.copy(viewX = it.viewX, viewY = it.viewY, viewScale = it.viewScale) } ?: doc
        store.save(view)
        if (before != null && before.folder != doc.folder) setFolder(doc.id, doc.folder)
    }

    override suspend fun deleteCanvas(id: String) = store.delete(listOf(id))

    override suspend fun setFolder(canvasId: String, folder: String?) =
        store.move(listOf(canvasId), emptyList(), folder)

    override suspend fun folders(): List<Folder> = store.listAll().first

    override suspend fun putFolders(folders: List<Folder>) = store.putFolders(folders)

    override suspend fun readMedia(canvasId: String, name: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { store.imageFile(canvasId, name).readBytes() }.getOrNull()
    }

    override suspend fun hasMedia(canvasId: String, name: String) = withContext(Dispatchers.IO) {
        store.imageFile(canvasId, name).isFile
    }

    override suspend fun writeMedia(canvasId: String, name: String, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val f = store.imageFile(canvasId, name)
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, ".$name.part")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) tmp.delete()
        Unit
    }
}

/** Scans the pairing QR code another device shows, and pairs with its server. Returns true if it paired. */
class PairScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Boolean>(sealedActivity) {
    @Composable
    override fun Content() {
        var scanned by remember { mutableStateOf<String?>(null) }
        var problem by remember { mutableStateOf<String?>(null) }
        LightTheme(colors = appColors()) {
            Box(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                if (scanned == null) {
                    LightQrCodeScanner(
                        title = "Scan pairing code",
                        onScanned = { scanned = it },
                        onBack = { goBack(false) },
                        modifier = Modifier.background(LightThemeTokens.colors.background),
                    )
                } else {
                    LightText(
                        problem ?: "Pairing…",
                        LightTextVariant.Copy,
                        align = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(2f.gridUnitsAsDp()),
                    )
                }
            }
        }
        LaunchedEffect(scanned) {
            val qr = scanned ?: return@LaunchedEffect
            val why = PhoneSync.pair(lightContext.filesDir, qr)
            if (why == null) goBack(true) else problem = why
        }
    }
}
