package com.andre.ideas.desktop

import com.andre.ideas.SyncStatus
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.ImageBox
import com.andre.ideas.model.TextBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import kotlin.system.exitProcess

/**
 * Two "devices" (libraries in temp folders) syncing live through a sync server running locally:
 * start it with `npm run dev` in ../server, then `gradlew liveSyncCheck`. Pairs both (the setup
 * secret is in server/.dev.vars), edits on each and checks the other follows: live, offline, and
 * with a picture.
 */
object LiveSyncCheck {
@JvmStatic
fun main(args: Array<String>): Unit = runBlocking {
    val url = args.firstOrNull() ?: "http://127.0.0.1:8787"
    val tmp = Files.createTempDirectory("live-sync").toFile()
    val libA = Library(tmp.resolve("a"))
    val libB = Library(tmp.resolve("b"))
    // canvases open in this process are B's, so A only ever reads its own files
    val a = DesktopSync(libA, tmp.resolve("a-sync"), "Check A", openCanvases = false)
    val b = DesktopSync(libB, tmp.resolve("b-sync"), "Check B")
    // the server keeps what earlier runs sent, so each run uses a canvas of its own
    val c1 = "check-" + java.util.UUID.randomUUID()
    var failed = 0
    fun check(what: String, ok: Boolean) {
        println((if (ok) "ok   " else "FAIL ") + what)
        if (!ok) failed++
    }
    suspend fun until(what: String, test: () -> Boolean) {
        val ok = withTimeoutOrNull(10_000) { while (!test()) delay(100); true } ?: false
        check(what, ok)
    }
    fun text(lib: Library, id: String) = (runCatching { lib.load(id) }.getOrNull()?.elements?.filterIsInstance<TextBox>()?.map { it.text })
    fun box(id: String, s: String) = TextBox(id, 0f, 0f, 100f, 25f, 20f, s)
    /** An edit made here, as the app makes them: saved, then the sync is told. */
    suspend fun edit(lib: Library, doc: CanvasDoc) = withContext(Dispatchers.Main) {
        lib.save(doc)
        com.andre.ideas.LiveCanvases.onLocalChange(doc.id)
    }

    withContext(Dispatchers.Main) {
        check("A pairs with the setup secret", a.pair(url, "local-test-secret") == null)
        val code = a.newCode()
        check("A gets a code for another device", code != null)
        check("B pairs with it", b.pair(url, code!!.code) == null)
    }
    until("both are online") { a.status.value == SyncStatus.Online && b.status.value == SyncStatus.Online }

    // A writes; B follows (B's client is the one listening for local changes now, so A is told directly)
    withContext(Dispatchers.Main) { a.stop(); a.start() }
    until("A is back online") { a.status.value == SyncStatus.Online }
    edit(libA, CanvasDoc(c1, listOf(box("t1", "hello from A")), name = "Check"))
    until("B gets A's new canvas") { text(libB, c1) == listOf("hello from A") }
    check("with its name", libB.load(c1)?.name == "Check")

    // B edits (B listens now), A follows
    withContext(Dispatchers.Main) { b.stop(); b.start() }
    until("B is back online") { b.status.value == SyncStatus.Online }
    libB.imageFile(c1, "p.jpg").apply { parentFile.mkdirs() }.writeBytes(byteArrayOf(9, 8, 7))
    edit(libB, libB.load(c1)!!.let { it.copy(elements = it.elements + box("t2", "and B") + ImageBox("i1", 0f, 50f, 10f, 10f, "p.jpg")) })
    until("A gets B's text") { text(libA, c1)?.toSet() == setOf("hello from A", "and B") }
    until("and B's picture") { libA.imageFile(c1, "p.jpg").takeIf { it.isFile }?.readBytes()?.toList() == listOf<Byte>(9, 8, 7) }

    // B goes offline and edits; A edits something else; B comes back and both have both
    withContext(Dispatchers.Main) { b.stop() }
    edit(libB, libB.load(c1)!!.let { it.copy(elements = it.elements.map { e -> if (e.id == "t2") box("t2", "B, offline") else e }) })
    withContext(Dispatchers.Main) { a.stop(); a.start() }
    until("A is online") { a.status.value == SyncStatus.Online }
    edit(libA, libA.load(c1)!!.let { it.copy(elements = it.elements.map { e -> if (e.id == "t1") box("t1", "A, meanwhile") else e }) })
    delay(1500)
    withContext(Dispatchers.Main) { b.start() }
    until("after B reconnects, B has A's edit") { text(libB, c1)?.toSet() == setOf("A, meanwhile", "B, offline") }
    until("and A has B's offline edit") { text(libA, c1)?.toSet() == setOf("A, meanwhile", "B, offline") }

    // a canvas open on B takes A's edit in memory, and B's copy on disk follows
    val open = withContext(Dispatchers.Main) { EditorState(c1, libB) }
    edit(libA, libA.load(c1)!!.let { it.copy(elements = it.elements + box("t3", "live from A")) })
    withContext(Dispatchers.Main) { a.stop(); a.start() }
    until("the canvas open on B shows A's edit") {
        open.liveDoc().elements.any { it is TextBox && it.text == "live from A" }
    }
    until("and B saved it") { text(libB, c1)?.contains("live from A") == true }
    withContext(Dispatchers.Main) { open.close() }

    withContext(Dispatchers.Main) { a.stop(); b.stop() }
    tmp.deleteRecursively()
    println(if (failed == 0) "all passed" else "$failed failed")
    exitProcess(if (failed == 0) 0 else 1)
}
}
