package com.andre.ideas.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * Live sync, the part without any networking (see server/PROTOCOL.md): turning canvases and
 * folders into records, finding what changed here since the last sync, and taking in what changed
 * elsewhere, latest change winning record by record. Shared by every app.
 */

/** One synced thing (see PROTOCOL.md). [value] null = deleted. */
@Serializable
data class SyncRecord(
    val key: String,
    val value: JsonElement? = null,
    val ts: Long,
    val dev: String = "",
    val seq: Long = 0,
) {
    /** Whether this change comes after [ts]/[dev] (the latest change wins; ties go to the higher device id). */
    fun isAfter(ts: Long, dev: String) = this.ts > ts || (this.ts == ts && this.dev > dev)
}

/** What this device last synced for one key: when, by whom, and a fingerprint of the value. */
@Serializable
data class KnownRecord(val ts: Long, val dev: String, val hash: Long)

/** Everything a device remembers between syncs. Saved as JSON by each app. */
@Serializable
data class SyncState(
    /** The highest server sequence number seen. */
    val seq: Long = 0,
    /** The highest change time seen (the hybrid clock never goes below it). */
    val clock: Long = 0,
    val known: Map<String, KnownRecord> = emptyMap(),
    /** Media files ("<canvasId>/<name>") the server already has. */
    val uploaded: Set<String> = emptySet(),
    /**
     * Changes made here that the server hasn't confirmed yet, by key. They're timed when they're
     * found (soon after the edit, online or not), so an edit made offline doesn't beat a later one
     * made elsewhere just because it was sent later.
     */
    val outbox: Map<String, SyncRecord> = emptyMap(),
)

/** Where a device keeps its canvases, as the sync sees them. */
interface SyncLibrary {
    suspend fun canvasIds(): Set<String>
    /** The canvas, or null if there's none. Throws [UnreadableCanvas] if it can't be read. */
    suspend fun canvas(id: String): CanvasDoc?
    /** Saves a canvas's contents, name and folder as synced (this device's view of it stays its own). */
    suspend fun putCanvas(doc: CanvasDoc)
    suspend fun deleteCanvas(id: String)
    /** Moves a canvas to [folder] (null: the main list) without changing anything else. */
    suspend fun setFolder(canvasId: String, folder: String?)
    suspend fun folders(): List<Folder>
    suspend fun putFolders(folders: List<Folder>)
    suspend fun readMedia(canvasId: String, name: String): ByteArray?
    suspend fun hasMedia(canvasId: String, name: String): Boolean
    suspend fun writeMedia(canvasId: String, name: String, bytes: ByteArray)
}

object SyncKeys {
    fun canvas(id: String) = "canvas/$id"
    fun order(id: String) = "order/$id"
    fun element(canvasId: String, id: String) = "el/$canvasId/$id"
    fun folder(id: String) = "folder/$id"

    /** The canvas a key belongs to, or null for a folder. */
    fun canvasOf(key: String): String? = when {
        key.startsWith("canvas/") -> key.removePrefix("canvas/")
        key.startsWith("order/") -> key.removePrefix("order/")
        key.startsWith("el/") -> key.removePrefix("el/").substringBefore('/')
        else -> null
    }

    fun isFolder(key: String) = key.startsWith("folder/")
    fun isElement(key: String) = key.startsWith("el/")
}

/** A canvas's name and folder, as synced under `canvas/<id>`. */
@Serializable
data class CanvasInfo(val name: String? = null, val folder: String? = null)

/**
 * Finds this device's changes and takes in other devices' (see the file comment). Not thread-safe:
 * the client calls it from one coroutine at a time.
 */
class LiveSync(
    private val library: SyncLibrary,
    /** This device's id, as the server gave it when pairing. */
    val device: String,
    var state: SyncState = SyncState(),
    /** Milliseconds since 1970 (tests use their own). */
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    /** Changes not yet confirmed: an older change from elsewhere mustn't overwrite them here. */
    private val pending get() = state.outbox

    /** Everything to send: all changes made here and not yet confirmed. */
    val outbox: List<SyncRecord> get() = state.outbox.values.toList()

    /** The next change time: the clock, but always after anything seen. */
    private fun tick(): Long {
        val t = maxOf(now(), state.clock + 1)
        state = state.copy(clock = t)
        return t
    }

    /** Everything one canvas syncs as, by key. */
    fun recordsOf(doc: CanvasDoc): Map<String, JsonElement> {
        val out = LinkedHashMap<String, JsonElement>()
        out[SyncKeys.canvas(doc.id)] = json.encodeToJsonElement(CanvasInfo(doc.name, doc.folder))
        out[SyncKeys.order(doc.id)] = JsonArray(doc.elements.map { JsonPrimitive(it.id) })
        doc.elements.forEach { out[SyncKeys.element(doc.id, it.id)] = json.encodeToJsonElement(Element.serializer(), it) }
        return out
    }

    /** What this device changed since the last look: new records (also in [outbox]), and media to upload before sending. */
    class Outgoing(val records: List<SyncRecord>, val media: List<Pair<String, String>>)

    /**
     * Compares canvases [ids] (null: all) and, if [folders], the folders with what was last synced. Anything
     * different is a change; anything synced before and missing now was deleted. A canvas that
     * can't be read is left alone. Call it soon after each edit, online or not: changes are timed
     * now and wait in the [outbox] until the server confirms them.
     */
    suspend fun localChanges(ids: Set<String>? = null, folders: Boolean = ids == null): Outgoing {
        val current = LinkedHashMap<String, JsonElement>()
        val scopes = ArrayList<String>()
        val media = ArrayList<Pair<String, String>>()
        val canvasIds = ids ?: (library.canvasIds() + state.known.keys.mapNotNull { SyncKeys.canvasOf(it) })
        for (id in canvasIds) {
            val doc = try {
                library.canvas(id)
            } catch (_: UnreadableCanvas) {
                continue // never taken for deleted
            }
            scopes += SyncKeys.canvas(id); scopes += SyncKeys.order(id); scopes += "el/$id/"
            if (doc == null || doc.elements.isEmpty()) continue
            current += recordsOf(doc)
            mediaFiles(doc.elements).forEach { if ("$id/$it" !in state.uploaded) media += id to it }
        }
        if (folders) {
            scopes += "folder/"
            library.folders().forEach { current[SyncKeys.folder(it.id)] = json.encodeToJsonElement(Folder.serializer(), it) }
        }
        val out = ArrayList<SyncRecord>()
        for ((key, value) in current) {
            val known = state.known[key]
            val sent = pending[key]
            val hash = hashOf(key, value)
            if ((sent?.value?.let { hashOf(key, it) } ?: known?.hash) == hash) continue
            out += SyncRecord(key, value, 0L, device)
        }
        for ((key, known) in state.known) {
            if (known.hash == DELETED || key in current || scopes.none { key.startsWith(it) || key == it }) continue
            if (key in pending && pending[key]?.value == null) continue
            out += SyncRecord(key, null, 0L, device)
        }
        val stamped = out.map { it.copy(ts = tick()) }
        state = state.copy(outbox = state.outbox + stamped.associateBy { it.key })
        return Outgoing(stamped, media.distinct())
    }

    /** The server has the media file now. */
    fun uploaded(canvasId: String, name: String) {
        state = state.copy(uploaded = state.uploaded + "$canvasId/$name")
    }

    /**
     * The server answered a push of [records]: what it took came back in its changes already, and
     * what it didn't lost to a later change it holds (which came back first), so none of them wait any more.
     */
    fun acknowledged(records: List<SyncRecord>) {
        val done = records.filter { r -> pending[r.key]?.let { it.ts == r.ts && it.dev == r.dev } == true }.map { it.key }
        if (done.isNotEmpty()) state = state.copy(outbox = state.outbox - done.toSet())
    }

    /**
     * Takes in changes from the server (call [localChanges] and send them first, so this device's
     * own newer edits are already marked as sent). Returns the canvases that changed, and media
     * files to download ("canvasId" to "name") that this device doesn't have.
     */
    suspend fun apply(records: List<SyncRecord>, seq: Long): Incoming {
        val take = ArrayList<SyncRecord>()
        for (r in records) {
            state = state.copy(clock = maxOf(state.clock, r.ts))
            val known = state.known[r.key]
            if (known != null && !r.isAfter(known.ts, known.dev) && !(r.ts == known.ts && r.dev == known.dev)) continue
            val sent = pending[r.key]
            if (sent != null) {
                // our own change coming back is confirmed; anything older than it waits for the server to settle
                if (!(r.ts == sent.ts && r.dev == sent.dev) && !r.isAfter(sent.ts, sent.dev)) continue
                state = state.copy(outbox = state.outbox - r.key)
            }
            take += r
        }
        val changed = LinkedHashSet<String>()
        val wanted = ArrayList<Pair<String, String>>()
        var known = state.known
        val byCanvas = take.filter { SyncKeys.canvasOf(it.key) != null }.groupBy { SyncKeys.canvasOf(it.key)!! }
        for ((id, recs) in byCanvas) {
            val applied = applyToCanvas(id, recs) ?: continue
            changed += id
            for (r in applied.taken) known = known + (r.key to KnownRecord(r.ts, r.dev, applied.hashes[r.key] ?: DELETED))
            applied.doc?.let { d -> mediaFiles(d.elements).forEach { if (!library.hasMedia(id, it)) wanted += id to it } }
        }
        val folderRecs = take.filter { SyncKeys.isFolder(it.key) }
        if (folderRecs.isNotEmpty()) {
            val folders = LinkedHashMap<String, Folder>()
            library.folders().forEach { folders[it.id] = it }
            for (r in folderRecs) {
                val id = r.key.removePrefix("folder/")
                val f = r.value?.takeIf { it !is JsonNull }?.let { runCatching { json.decodeFromJsonElement(Folder.serializer(), it) }.getOrNull() }
                if (r.value != null && r.value !is JsonNull && f == null) continue // from a newer version: leave it
                if (f == null) folders.remove(id) else folders[id] = f
                known = known + (r.key to KnownRecord(r.ts, r.dev, f?.let { fingerprint(json.encodeToJsonElement(Folder.serializer(), it)) } ?: DELETED))
            }
            library.putFolders(folders.values.toList())
        }
        state = state.copy(known = known, seq = maxOf(state.seq, seq))
        return Incoming(changed, wanted)
    }

    class Incoming(val canvases: Set<String>, val media: List<Pair<String, String>>)

    private class Applied(val doc: CanvasDoc?, val taken: List<SyncRecord>, val hashes: Map<String, Long>)

    /** Applies one canvas's records to it, here. Null if it can't be read (it's left alone). */
    private suspend fun applyToCanvas(id: String, recs: List<SyncRecord>): Applied? {
        val local = try {
            library.canvas(id)
        } catch (_: UnreadableCanvas) {
            return null
        }
        val infoRec = recs.lastOrNull { it.key == SyncKeys.canvas(id) }
        if (infoRec != null && (infoRec.value == null || infoRec.value is JsonNull)) {
            // deleted elsewhere: everything of it goes
            library.deleteCanvas(id)
            return Applied(null, recs, emptyMap())
        }
        var info = CanvasInfo(local?.name, local?.folder)
        if (infoRec != null) info = runCatching { json.decodeFromJsonElement<CanvasInfo>(infoRec.value!!) }.getOrDefault(info)
        val elements = LinkedHashMap<String, Element>()
        local?.elements?.forEach { elements[it.id] = it }
        val taken = ArrayList<SyncRecord>()
        val hashes = HashMap<String, Long>()
        var order: List<String>? = null
        for (r in recs) {
            when {
                r.key == SyncKeys.canvas(id) -> {
                    taken += r
                    hashes[r.key] = fingerprint(json.encodeToJsonElement(info))
                }
                r.key == SyncKeys.order(id) -> {
                    order = runCatching { r.value!!.jsonArray.map { it.jsonPrimitive.content } }.getOrNull() ?: continue
                    taken += r
                    hashes[r.key] = fingerprint(r.value!!)
                }
                else -> {
                    val eid = r.key.substringAfterLast('/')
                    val v = r.value?.takeIf { it !is JsonNull }
                    if (v == null) {
                        elements.remove(eid)
                        taken += r
                        continue
                    }
                    // an element type from a newer version can't be shown here: leave it out (and unknown)
                    val e = runCatching { json.decodeFromJsonElement(Element.serializer(), v) }.getOrNull() ?: continue
                    elements[eid] = e
                    taken += r
                    hashes[r.key] = hashOf(r.key, json.encodeToJsonElement(Element.serializer(), e))
                }
            }
        }
        val ordered = orderBy(elements, order ?: local?.elements?.map { it.id })
        val doc = (local ?: CanvasDoc(id)).copy(elements = ordered, name = info.name, folder = info.folder)
        // the order this device ends up with is what it now knows (elements it couldn't place go on top)
        if (order != null) {
            val r = recs.last { it.key == SyncKeys.order(id) }
            val mine = JsonArray(ordered.map { JsonPrimitive(it.id) })
            hashes[r.key] = if (ordered.map { it.id } == order) fingerprint(mine) else fingerprint(r.value!!)
        }
        if (ordered.isEmpty() && local == null) return Applied(null, taken, hashes)
        library.putCanvas(doc)
        return Applied(doc, taken, hashes)
    }

    companion object {
        /** The fingerprint remembered for a deleted record. */
        const val DELETED = 0L

        val json = Json { ignoreUnknownKeys = true }

        /** Elements in [order] (ids), then any it doesn't name, as they were. */
        fun orderBy(elements: Map<String, Element>, order: List<String>?): List<Element> {
            if (order == null) return elements.values.toList()
            val placed = order.mapNotNull { elements[it] }
            val seen = placed.mapTo(HashSet()) { it.id }
            return placed + elements.values.filter { it.id !in seen }
        }

        /**
         * The fingerprint that decides whether record [key] changed. A text box's size is left out
         * (the width too if it sizes itself, as in `Merge.same`): each device refits text to its own
         * font, and that mustn't count as an edit, or two devices would keep sending sizes back and forth.
         */
        fun hashOf(key: String, value: JsonElement): Long {
            if (!SyncKeys.isElement(key)) return fingerprint(value)
            val e = runCatching { json.decodeFromJsonElement(Element.serializer(), value) }.getOrNull()
            if (e !is TextBox) return fingerprint(value)
            val fit = e.copy(width = if (e.autoWidth) 0f else e.width, height = 0f, wrapWidth = null)
            return fingerprint(json.encodeToJsonElement(Element.serializer(), fit))
        }

        /** A 64-bit fingerprint of a JSON value (FNV-1a of its text; never [DELETED]). */
        fun fingerprint(value: JsonElement): Long {
            var h = -0x340d631b7bdddcdbL
            for (c in value.toString()) {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
            return if (h == DELETED) 1L else h
        }
    }
}
