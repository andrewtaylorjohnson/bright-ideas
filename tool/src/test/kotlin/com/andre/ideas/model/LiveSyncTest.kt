package com.andre.ideas.model

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Devices syncing through a stand-in for the server (the same rules as server/src/index.ts). */
class LiveSyncTest {
    private class MemoryLibrary : SyncLibrary {
        val canvases = LinkedHashMap<String, CanvasDoc>()
        var folderList = listOf<Folder>()
        val media = HashMap<String, ByteArray>()
        override suspend fun canvasIds() = canvases.keys.toSet()
        override suspend fun canvas(id: String) = canvases[id]
        override suspend fun putCanvas(doc: CanvasDoc) {
            if (doc.elements.isEmpty()) canvases.remove(doc.id) else canvases[doc.id] = doc
        }
        override suspend fun deleteCanvas(id: String) { canvases.remove(id) }
        override suspend fun setFolder(canvasId: String, folder: String?) {
            canvases[canvasId]?.let { canvases[canvasId] = it.copy(folder = folder) }
        }
        override suspend fun folders() = folderList
        override suspend fun putFolders(folders: List<Folder>) { folderList = folders }
        override suspend fun readMedia(canvasId: String, name: String) = media["$canvasId/$name"]
        override suspend fun hasMedia(canvasId: String, name: String) = "$canvasId/$name" in media
        override suspend fun writeMedia(canvasId: String, name: String, bytes: ByteArray) { media["$canvasId/$name"] = bytes }
    }

    private class Server {
        val records = LinkedHashMap<String, SyncRecord>()
        var seq = 0L
        val files = HashMap<String, ByteArray>()
        fun push(dev: String, incoming: List<SyncRecord>): List<SyncRecord> {
            val accepted = ArrayList<SyncRecord>()
            for (r in incoming) {
                val old = records[r.key]
                if (old != null && !r.copy(dev = dev).isAfter(old.ts, old.dev)) continue
                val stored = r.copy(dev = dev, seq = ++seq)
                records[r.key] = stored
                accepted += stored
            }
            return accepted
        }
        fun since(s: Long) = records.values.filter { it.seq > s }.sortedBy { it.seq }
    }

    private var time = 1_000L

    private inner class Device(val id: String, val server: Server) {
        val lib = MemoryLibrary()
        val sync = LiveSync(lib, id, now = { time })
        var online = true

        /** One round: send what changed here, then take in what changed anywhere. */
        fun round() = runBlocking {
            val out = sync.localChanges()
            if (!online) return@runBlocking
            out.media.forEach { (c, n) -> lib.readMedia(c, n)?.let { server.files["$c/$n"] = it; sync.uploaded(c, n) } }
            val sending = sync.outbox
            server.push(id, sending)
            sync.acknowledged(sending)
            val incoming = sync.apply(server.since(sync.state.seq), server.seq)
            incoming.media.forEach { (c, n) -> server.files["$c/$n"]?.let { lib.writeMedia(c, n, it) } }
        }

        fun edit(canvas: String, change: (CanvasDoc) -> CanvasDoc) {
            time += 10
            val doc = lib.canvases[canvas] ?: CanvasDoc(canvas)
            runBlocking { lib.putCanvas(change(doc)) }
        }

        fun texts(canvas: String) = lib.canvases[canvas]?.elements?.map { (it as TextBox).text }
    }

    private fun text(id: String, s: String, x: Float = 0f) = TextBox(id, x, 0f, 100f, 25f, 20f, s)

    private fun two(): Triple<Server, Device, Device> {
        val s = Server()
        return Triple(s, Device("a", s), Device("b", s))
    }

    @Test
    fun anEditOnOneDeviceShowsOnTheOther() {
        val (_, a, b) = two()
        a.edit("c") { it.copy(elements = listOf(text("t1", "hello")), name = "Ideas") }
        a.round(); b.round()
        assertEquals(listOf("hello"), b.texts("c"))
        assertEquals("Ideas", b.lib.canvases["c"]!!.name)
        // nothing changed: nothing more is sent
        assertEquals(0, runBlocking { b.sync.localChanges().records.size })
    }

    @Test
    fun refittingTextToThisDevicesFontIsNotAnEdit() {
        val (_, a, b) = two()
        a.edit("c") { it.copy(elements = listOf(text("t1", "hello").copy(autoWidth = true, wrapWidth = 400f))) }
        a.round(); b.round()
        // b's font is wider: the box comes out bigger there
        b.edit("c") { it.copy(elements = it.elements.map { e -> (e as TextBox).copy(width = 108f, height = 50f) }) }
        assertEquals(0, runBlocking { b.sync.localChanges().records.size })
        // a real edit still goes
        b.edit("c") { it.copy(elements = it.elements.map { e -> (e as TextBox).copy(text = "hello there") }) }
        assertEquals(1, runBlocking { b.sync.localChanges().records.size })
    }

    @Test
    fun editsToDifferentThingsBothSurvive() {
        val (_, a, b) = two()
        a.edit("c") { it.copy(elements = listOf(text("t1", "one"))) }
        a.round(); b.round()
        a.edit("c") { it.copy(elements = it.elements + text("t2", "from a")) }
        b.edit("c") { it.copy(elements = it.elements + text("t3", "from b")) }
        a.round(); b.round(); a.round()
        assertEquals(setOf("one", "from a", "from b"), a.texts("c")!!.toSet())
        assertEquals(a.texts("c")!!.toSet(), b.texts("c")!!.toSet())
    }

    @Test
    fun theLaterEditOfTheSameThingWins() {
        val (_, a, b) = two()
        a.edit("c") { it.copy(elements = listOf(text("t1", "first"))) }
        a.round(); b.round()
        a.edit("c") { it.copy(elements = listOf(text("t1", "a's edit"))) }
        b.edit("c") { it.copy(elements = listOf(text("t1", "b's later edit"))) }
        a.round(); b.round(); a.round()
        assertEquals(listOf("b's later edit"), a.texts("c"))
        assertEquals(listOf("b's later edit"), b.texts("c"))
    }

    @Test
    fun anEarlierEditSentLaterStillLoses() {
        val (_, a, b) = two()
        a.edit("c") { it.copy(elements = listOf(text("t1", "first"))) }
        a.round(); b.round()
        b.online = false
        b.edit("c") { it.copy(elements = listOf(text("t1", "b offline, earlier"))) }
        b.round() // the app looks for changes right after each save, online or not
        a.edit("c") { it.copy(elements = listOf(text("t1", "a, later"))) }
        a.round()
        b.online = true
        b.round(); a.round()
        assertEquals(listOf("a, later"), b.texts("c"))
        assertEquals(listOf("a, later"), a.texts("c"))
    }

    @Test
    fun offlineEditsGoUpOnReconnecting() {
        val (_, a, b) = two()
        a.online = false
        a.edit("c") { it.copy(elements = listOf(text("t1", "written offline"))) }
        a.edit("d") { it.copy(elements = listOf(text("t2", "another"))) }
        a.round()
        b.round()
        assertNull(b.texts("c"))
        a.online = true
        a.round(); b.round()
        assertEquals(listOf("written offline"), b.texts("c"))
        assertEquals(listOf("another"), b.texts("d"))
    }

    @Test
    fun deletingACanvasOrAnElementReachesTheOthers() {
        val (_, a, b) = two()
        a.edit("c") { it.copy(elements = listOf(text("t1", "keep"), text("t2", "drop"))) }
        a.edit("d") { it.copy(elements = listOf(text("t3", "whole canvas"))) }
        a.round(); b.round()
        b.edit("c") { it.copy(elements = it.elements.filter { e -> e.id != "t2" }) }
        runBlocking { b.lib.deleteCanvas("d") }
        b.round(); a.round()
        assertEquals(listOf("keep"), a.texts("c"))
        assertNull(a.lib.canvases["d"])
    }

    @Test
    fun stackingOrderFollowsAndNewThingsAddedAtOnceBothStay() {
        val (_, a, b) = two()
        a.edit("c") { it.copy(elements = listOf(text("t1", "bottom"), text("t2", "top"))) }
        a.round(); b.round()
        a.edit("c") { it.copy(elements = it.elements.reversed()) }
        a.round(); b.round()
        assertEquals(listOf("top", "bottom"), b.texts("c"))
        a.edit("c") { it.copy(elements = it.elements + text("ta", "a's")) }
        b.edit("c") { it.copy(elements = it.elements + text("tb", "b's")) }
        a.round(); b.round(); a.round(); b.round()
        assertEquals(4, a.texts("c")!!.size)
        assertEquals(a.texts("c"), b.texts("c"))
    }

    @Test
    fun foldersAndMediaSync() {
        val (s, a, b) = two()
        runBlocking {
            a.lib.putFolders(listOf(Folder("f", "Work")))
            a.lib.writeMedia("c", "p.jpg", byteArrayOf(1, 2))
        }
        a.edit("c") { it.copy(elements = listOf(ImageBox("i", 0f, 0f, 10f, 10f, "p.jpg")), folder = "f") }
        a.round(); b.round()
        assertEquals("Work", b.lib.folderList.single().name)
        assertEquals("f", b.lib.canvases["c"]!!.folder)
        assertEquals(listOf<Byte>(1, 2), b.lib.media["c/p.jpg"]!!.toList())
        assertEquals(setOf("c/p.jpg"), s.files.keys)
        // renaming the folder on b reaches a
        runBlocking { b.lib.putFolders(listOf(Folder("f", "Work stuff", modifiedAt = 5))) }
        b.round(); a.round()
        assertEquals("Work stuff", a.lib.folderList.single().name)
    }

    @Test
    fun aDeviceWithAClockBehindStillWritesAfterWhatItHasSeen() {
        val (_, a, b) = two()
        a.edit("c") { it.copy(elements = listOf(text("t1", "a"))) }
        a.round(); b.round()
        time -= 100_000 // b's clock is far behind
        b.edit("c") { it.copy(elements = listOf(text("t1", "b, after seeing a's"))) }
        b.round(); a.round()
        assertEquals(listOf("b, after seeing a's"), a.texts("c"))
    }
}
