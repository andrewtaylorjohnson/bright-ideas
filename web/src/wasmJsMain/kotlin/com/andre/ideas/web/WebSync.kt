package com.andre.ideas.web

import com.andre.ideas.Pairing
import com.andre.ideas.PairingCode
import com.andre.ideas.SyncClient
import com.andre.ideas.SyncServer
import com.andre.ideas.SyncStatus
import com.andre.ideas.model.LiveSync
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The website's live sync: this browser's pairing with the sync server (the one serving the
 * page), kept in localStorage when canvases are kept here, else only until the tab closes.
 */
class WebSync(
    private val library: WebLibrary,
    /** Called after other devices' changes were taken in. */
    var onRemoteChange: (Set<String>) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var client: SyncClient? = null
    private var follow: Job? = null

    private val _status = MutableStateFlow(SyncStatus.Off)
    val status: StateFlow<SyncStatus> = _status

    val http by lazy { HttpClient(Js) { install(WebSockets) } }

    /** Not kept: the pairing lasts until the tab closes. */
    private val session get() = !library.kept

    val pairing: Pairing?
        get() = storageGet(session, KEY)?.let { runCatching { LiveSync.json.decodeFromString(Pairing.serializer(), it) }.getOrNull() }

    fun start() {
        if (client != null) return
        val p = pairing ?: return
        val c = SyncClient(
            p, library, http,
            loadState = { library.loadSyncState() },
            saveState = { library.saveSyncState(it) },
            onRemoteChange = { onRemoteChange(it) },
            scope = scope,
        )
        client = c
        follow = scope.launch { c.status.collect { s -> _status.value = s } }
        c.start()
    }

    fun stop() {
        client?.stop()
        client = null
        follow?.cancel()
        _status.value = SyncStatus.Off
    }

    /** Pairs this browser: the first device with the server's setup secret, any other with a 6-digit code. */
    suspend fun pair(secretOrCode: String, url: String = serverUrl()): String? {
        val s = secretOrCode.trim()
        val p = try {
            if (s.length == 6 && s.all { it.isDigit() }) SyncServer.pair(http, url, s, deviceName())
            else SyncServer.setup(http, url, s, deviceName())
        } catch (e: Exception) {
            return e.message ?: "Couldn't reach the server"
        }
        stop()
        library.saveSyncState("")
        storageSet(session, KEY, LiveSync.json.encodeToString(Pairing.serializer(), p))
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
        storageSet(false, KEY, null)
        storageSet(true, KEY, null)
    }

    companion object {
        private const val KEY = "bright-ideas-pairing"

        /** The sync server: the one serving this page. */
        fun serverUrl(): String = pageOrigin()

        private fun deviceName() = "Web browser"
    }
}
