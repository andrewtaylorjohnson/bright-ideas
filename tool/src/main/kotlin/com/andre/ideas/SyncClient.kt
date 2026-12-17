package com.andre.ideas

import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.Element
import com.andre.ideas.model.Folder
import com.andre.ideas.model.LiveSync
import com.andre.ideas.model.SyncKeys
import com.andre.ideas.model.SyncLibrary
import com.andre.ideas.model.SyncRecord
import com.andre.ideas.model.SyncState
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/*
 * Live sync over the network (see server/PROTOCOL.md and model/LiveSync.kt): keeps a WebSocket
 * open to the server, sends this device's changes a moment after each edit, and takes in other
 * devices' as they come. Shared by every app; each gives it its own library and HTTP client.
 */

/** What a paired device keeps: where the server is and its own key to it. */
@Serializable
data class Pairing(val url: String, val token: String, val deviceId: String)

/** What a pairing QR code holds. */
@Serializable
data class PairingCode(val url: String, val code: String)

enum class SyncStatus { Off, Connecting, Online, Offline, Unpaired }

/** Pairing calls (before there's a [SyncClient]). */
object SyncServer {
    private val json = LiveSync.json

    /** Pairs the first device, with the server's setup secret. */
    suspend fun setup(http: HttpClient, url: String, secret: String, device: String): Pairing =
        paired(http, url, "setup", buildJsonObject { put("secret", secret); put("device", device) })

    /** Pairs a device with a code another paired device showed. */
    suspend fun pair(http: HttpClient, url: String, code: String, device: String): Pairing =
        paired(http, url, "pair/finish", buildJsonObject { put("code", code.trim()); put("device", device) })

    /** Asks for a code (good for 5 minutes) that pairs another device. */
    suspend fun newCode(http: HttpClient, p: Pairing): PairingCode {
        val res = http.post(api(p.url, "pair/start")) { header("Authorization", "Bearer ${p.token}") }
        val body = json.parseToJsonElement(res.bodyAsText()).jsonObject
        if (!res.status.isSuccess()) throw SyncError(body["error"]?.jsonPrimitive?.content ?: res.status.toString())
        return PairingCode(p.url, body.getValue("code").jsonPrimitive.content)
    }

    private suspend fun paired(http: HttpClient, url: String, path: String, body: JsonObject): Pairing {
        val res = http.post(api(url, path)) {
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        val out = json.parseToJsonElement(res.bodyAsText()).jsonObject
        if (!res.status.isSuccess()) throw SyncError(out["error"]?.jsonPrimitive?.content ?: res.status.toString())
        return Pairing(url.trimEnd('/'), out.getValue("token").jsonPrimitive.content, out.getValue("deviceId").jsonPrimitive.content)
    }

    fun api(url: String, path: String) = url.trimEnd('/') + "/api/" + path
}

class SyncError(message: String) : Exception(message)

/**
 * The live sync for one device. Make it, then [start] it while the app is in use and [stop] it
 * when it's put away. All its work happens on [scope], which must run on the main thread (it
 * reads and changes open canvases in memory).
 */
class SyncClient(
    private val pairing: Pairing,
    base: SyncLibrary,
    private val http: HttpClient,
    private val loadState: suspend () -> String?,
    private val saveState: suspend (String) -> Unit,
    /** Called after other devices' changes were taken in (with the canvases they touched), so lists reload. */
    private val onRemoteChange: (Set<String>) -> Unit,
    private val scope: CoroutineScope,
    /** Read and change open canvases in memory (off only when two test devices share one process). */
    openCanvases: Boolean = true,
) {
    private val library = if (openCanvases) OpenCanvasLibrary(base) else base
    private val json = LiveSync.json

    private val _status = MutableStateFlow(SyncStatus.Off)
    val status: StateFlow<SyncStatus> = _status

    /** Why the last connection failed, if it did. */
    var lastError: String? = null
        private set

    private sealed interface Event {
        /** Edits here: canvas ids (null in the set: folders or the list). */
        data class Local(val ids: Set<String?>) : Event
        data class Connected(val session: WebSocketSession) : Event
        data class Message(val text: String) : Event
        data object Disconnected : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)
    private var job: Job? = null
    private var engine: LiveSync? = null
    private var session: WebSocketSession? = null
    private var nextPush = 1L
    private val sent = HashMap<Long, List<SyncRecord>>()
    private val toUpload = LinkedHashSet<Pair<String, String>>()
    private val toDownload = LinkedHashSet<Pair<String, String>>()

    /** Connects (and keeps reconnecting) until [stop]. */
    fun start() {
        if (job != null) return
        LiveCanvases.onLocalChange = ::localChange
        job = scope.launch {
            val state = runCatching { loadState()?.let { json.decodeFromString(SyncState.serializer(), it) } }.getOrNull()
            engine = LiveSync(library, pairing.deviceId, state ?: SyncState())
            launch { connect() }
            launch { debounceLocal() }
            for (e in events) handle(e)
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        session = null
        if (LiveCanvases.onLocalChange == ::localChange) LiveCanvases.onLocalChange = {}
        _status.value = SyncStatus.Off
        engine?.let { e -> scope.launch { runCatching { saveState(json.encodeToString(SyncState.serializer(), e.state)) } } }
    }

    /** Something was edited here: canvas [canvasId], or the folders when it's null. */
    fun localChange(canvasId: String?) {
        localQueue.trySend(canvasId)
    }

    private val localQueue = Channel<String?>(Channel.UNLIMITED)

    /** Gathers edits for a moment, so a burst of saves is looked at once. */
    private suspend fun debounceLocal() {
        while (true) {
            val first = localQueue.receive()
            delay(LOCAL_DELAY_MS)
            val ids = mutableSetOf(first)
            while (true) ids += localQueue.tryReceive().getOrNull() ?: break
            events.send(Event.Local(ids))
        }
    }

    private suspend fun connect() {
        var wait = 1_000L
        val ws = SyncServer.api(pairing.url, "sync").replaceFirst("http", "ws") + "?token=" + pairing.token
        while (scope.isActive) {
            _status.value = SyncStatus.Connecting
            var unpaired = false
            try {
                http.webSocket(ws) {
                    events.send(Event.Connected(this))
                    wait = 1_000L
                    for (frame in incoming) if (frame is Frame.Text) events.send(Event.Message(frame.readText()))
                    val reason = closeReason.await()
                    if (reason?.code?.toInt() == 4001) unpaired = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message
                if (e.message?.contains("401") == true) unpaired = true
            }
            events.send(Event.Disconnected)
            if (unpaired) {
                _status.value = SyncStatus.Unpaired
                return
            }
            _status.value = SyncStatus.Offline
            delay(wait)
            wait = minOf(wait * 2, 30_000L)
        }
    }

    private suspend fun handle(e: Event) {
        val engine = engine ?: return
        try {
            when (e) {
                is Event.Local -> {
                    toUpload += engine.localChanges(e.ids.filterNotNull().toSet(), folders = null in e.ids).media
                    send()
                }
                is Event.Connected -> {
                    session = e.session
                    _status.value = SyncStatus.Online
                    e.session.send(buildJsonObject { put("t", "hello"); put("since", engine.state.seq) }.toString())
                    toUpload += engine.localChanges(null).media
                    send()
                    download()
                }
                is Event.Message -> message(engine, e.text)
                Event.Disconnected -> {
                    session = null
                    sent.clear()
                }
            }
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: Exception) {
            lastError = ex.message
        }
        saveSoon()
    }

    private suspend fun message(engine: LiveSync, text: String) {
        val msg = json.parseToJsonElement(text).jsonObject
        when (msg["t"]?.jsonPrimitive?.content) {
            "changes" -> {
                val records = json.decodeFromJsonElement<List<SyncRecord>>(msg["records"] ?: JsonArray(emptyList()))
                val seq = msg["seq"]?.jsonPrimitive?.longOrNull ?: 0L
                // this device's own edits to the same canvases are timed first, so they aren't overwritten
                val touched = records.mapNotNull { SyncKeys.canvasOf(it.key) }.toSet()
                if (touched.isNotEmpty()) toUpload += engine.localChanges(touched).media
                val incoming = engine.apply(records, seq)
                toDownload += incoming.media
                if (incoming.canvases.isNotEmpty() || records.any { SyncKeys.isFolder(it.key) }) onRemoteChange(incoming.canvases)
                download()
                send()
            }
            "ack" -> {
                val id = msg["id"]?.jsonPrimitive?.longOrNull ?: return
                sent.remove(id)?.let { engine.acknowledged(it) }
            }
        }
    }

    /** Uploads new media, then sends every unconfirmed change (in messages of a sensible size). */
    private suspend fun send() {
        val engine = engine ?: return
        val s = session ?: return
        for (m in toUpload.toList()) {
            val (canvas, name) = m
            val bytes = library.readMedia(canvas, name)
            if (bytes != null) {
                val res = http.put(SyncServer.api(pairing.url, "media/$canvas/$name")) {
                    header("Authorization", "Bearer ${pairing.token}")
                    setBody(bytes)
                }
                // too big for the server (a clip over ~15 minutes): it stays on this device only
                if (res.status.value == 413) { toUpload -= m; continue }
                if (!res.status.isSuccess()) return // try again later, before sending what uses it
                engine.uploaded(canvas, name)
            }
            toUpload -= m
        }
        val waiting = sent.values.flatten().map { it.key to it.ts }.toSet()
        val records = engine.outbox.filter { (it.key to it.ts) !in waiting }
        var batch = ArrayList<SyncRecord>()
        var bytes = 0
        suspend fun flush() {
            if (batch.isEmpty()) return
            val id = nextPush++
            sent[id] = batch
            val body = buildJsonObject {
                put("t", "push")
                put("id", id)
                put("records", json.encodeToJsonElement(batch.toList()))
            }
            s.send(body.toString())
            batch = ArrayList()
            bytes = 0
        }
        for (r in records) {
            batch += r
            bytes += r.key.length + (r.value?.toString()?.length ?: 4) + 40
            if (batch.size >= 200 || bytes >= 256 * 1024) flush()
        }
        flush()
    }

    /** Fetches media other devices added that isn't here yet (what isn't on the server yet waits). */
    private suspend fun download() {
        val engine = engine ?: return
        if (session == null) return
        for (m in toDownload.toList()) {
            val (canvas, name) = m
            if (library.hasMedia(canvas, name)) { toDownload -= m; continue }
            val res = runCatching {
                http.get(SyncServer.api(pairing.url, "media/$canvas/$name")) { header("Authorization", "Bearer ${pairing.token}") }
            }.getOrNull() ?: return
            if (!res.status.isSuccess()) continue
            library.writeMedia(canvas, name, res.readRawBytes())
            engine.uploaded(canvas, name)
            toDownload -= m
            LiveCanvases[canvas]?.mediaArrived(name)
        }
    }

    private var saveJob: Job? = null

    private fun saveSoon() {
        if (saveJob?.isActive == true) return
        saveJob = scope.launch {
            delay(1_000)
            val e = engine ?: return@launch
            runCatching { saveState(json.encodeToString(SyncState.serializer(), e.state)) }
        }
    }

    companion object {
        /** How long after an edit its changes are looked for (gathering a burst of saves). */
        const val LOCAL_DELAY_MS = 300L

        /** The QR code text that pairs a device: `{"url":..., "code":...}`. */
        fun qrText(code: PairingCode) = LiveSync.json.encodeToString(PairingCode.serializer(), code)

        fun parseQr(text: String): PairingCode? =
            runCatching { LiveSync.json.decodeFromString(PairingCode.serializer(), text) }.getOrNull()
    }
}

/**
 * The device's own library, except that canvases open right now are read and changed in memory
 * (through [LiveCanvases]), where the user is working on them, not on disk.
 */
private class OpenCanvasLibrary(private val base: SyncLibrary) : SyncLibrary by base {
    /** What each open canvas looked like when the sync last read it, to tell what the sync changed. */
    private val handedOut = HashMap<String, CanvasDoc>()

    override suspend fun canvas(id: String): CanvasDoc? {
        val open = LiveCanvases[id]?.takeIf { it.loaded } ?: return base.canvas(id)
        val folder = runCatching { base.canvas(id)?.folder }.getOrNull()
        val doc = open.liveDoc().let { d -> if (folder != null) d.copy(folder = folder) else d }
        handedOut[id] = doc
        return doc
    }

    override suspend fun putCanvas(doc: CanvasDoc) {
        val open = LiveCanvases[doc.id]?.takeIf { it.loaded } ?: return base.putCanvas(doc)
        val before = handedOut.remove(doc.id) ?: open.liveDoc()
        val old = before.elements.associateBy { it.id }
        val changes = LinkedHashMap<String, Element?>()
        doc.elements.forEach { e -> if (old[e.id] != e) changes[e.id] = e }
        old.keys.forEach { id -> if (doc.elements.none { it.id == id }) changes[id] = null }
        val newOrder = doc.elements.map { it.id }
        val order = newOrder.takeIf { it != before.elements.map { e -> e.id } }
        open.takeRemote(changes, order, doc.name, renamed = doc.name != before.name)
        if (doc.folder != before.folder) base.setFolder(doc.id, doc.folder)
    }

    override suspend fun deleteCanvas(id: String) {
        LiveCanvases[id]?.takeIf { it.loaded }?.let { open ->
            open.takeRemote(open.liveDoc().elements.associate { it.id to null }, null, null, renamed = false)
        }
        base.deleteCanvas(id)
    }
}
