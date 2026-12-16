package com.andre.ideas.desktop

import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.CanvasMeta
import com.andre.ideas.model.Element
import com.andre.ideas.model.Folder
import com.andre.ideas.model.FolderFile
import com.andre.ideas.model.Folders
import com.andre.ideas.model.ImageBox
import com.andre.ideas.model.Stroke
import com.andre.ideas.model.TextBox
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun text(id: String, s: String, x: Float = 0f) = TextBox(id, x, 0f, 100f, 20f, 20f, s)
private fun stroke(id: String, x: Float = 0f) = Stroke(id, listOf(x, 0f, x + 10f, 10f), 4f)
private fun doc(vararg e: Element, name: String? = null) = CanvasDoc("c", e.toList(), name = name)
private fun ids(d: CanvasDoc?) = d?.elements?.map { it.id }

class MergeTest {
    @Test
    fun changesToDifferentElementsBothSurvive() {
        val base = doc(text("a", "one"), text("b", "two"))
        val phone = Side(doc(text("a", "ONE"), text("b", "two")), 10)
        val desk = Side(doc(text("a", "one"), text("b", "TWO"), stroke("s")), 20)
        val r = Merge.plan(base, phone, desk)!!
        assertEquals(listOf("a", "b", "s"), ids(r))
        assertEquals("ONE", (r.elements[0] as TextBox).text)
        assertEquals("TWO", (r.elements[1] as TextBox).text)
    }

    @Test
    fun theSameElementChangedOnBothSidesTakesTheNewerSide() {
        val base = doc(text("a", "one"))
        val phone = Side(doc(text("a", "phone")), 30)
        val desk = Side(doc(text("a", "desk")), 20)
        assertEquals("phone", (Merge.plan(base, phone, desk)!!.elements[0] as TextBox).text)
        assertEquals("desk", (Merge.plan(base, phone.copy(modifiedAt = 10), desk)!!.elements[0] as TextBox).text)
    }

    @Test
    fun deletedOnOneSideStaysDeletedUnlessTheOtherChangedIt() {
        val base = doc(text("a", "one"), text("b", "two"))
        val phone = Side(doc(text("b", "two")), 10) // deleted a
        val desk = Side(doc(text("a", "one"), text("b", "two")), 5)
        assertEquals(listOf("b"), ids(Merge.plan(base, phone, desk)))
        val deskChangedA = Side(doc(text("a", "edited"), text("b", "two")), 5)
        assertEquals(listOf("a", "b"), ids(Merge.plan(base, phone, deskChangedA)))
    }

    @Test
    fun erasingOnThePhoneReplacesTheStrokeWithItsPieces() {
        val base = doc(stroke("s"))
        val phone = Side(doc(stroke("s-0", 0f), stroke("s-1", 50f)), 10)
        val desk = Side(doc(stroke("s")), 5)
        assertEquals(listOf("s-0", "s-1"), ids(Merge.plan(base, phone, desk)))
    }

    @Test
    fun newElementsFromTheOlderSideKeepTheirPlaceInTheStack() {
        val base = doc(text("a", "1"), text("b", "2"))
        val phone = Side(doc(text("a", "1"), text("p", "phone"), text("b", "2")), 30)
        val desk = Side(doc(text("a", "1"), text("b", "2"), text("d", "desk")), 20)
        assertEquals(listOf("a", "p", "b", "d"), ids(Merge.plan(base, phone, desk)))
    }

    @Test
    fun wholeCanvases() {
        val base = doc(text("a", "1"))
        // new on one side
        assertEquals(listOf("a"), ids(Merge.plan(null, Side(base, 1), null)))
        // deleted on the phone, untouched here: gone
        assertNull(Merge.plan(base, null, Side(base, 1)))
        // deleted on the phone, but changed here since: kept
        val changed = doc(text("a", "1"), text("b", "2"))
        assertEquals(listOf("a", "b"), ids(Merge.plan(base, null, Side(changed, 1))))
    }

    @Test
    fun movingToAFolderMergesLikeTheName() {
        val base = doc(text("a", "1"))
        val phone = Side(base.copy(folder = "work"), 10)
        val desk = Side(doc(text("a", "2")), 20)
        val r = Merge.plan(base, phone, desk)!!
        assertEquals("work", r.folder)
        assertEquals("2", (r.elements[0] as TextBox).text)
        assertFalse(Merge.sameContent(base, base.copy(folder = "work")))
    }

    @Test
    fun renamesMergeLikeElements() {
        val base = doc(text("a", "1"), name = null)
        val phone = Side(doc(text("a", "1"), name = "Shopping"), 10)
        val desk = Side(doc(text("a", "2")), 20)
        val r = Merge.plan(base, phone, desk)!!
        assertEquals("Shopping", r.name)
        assertEquals("2", (r.elements[0] as TextBox).text)
    }
}

/** A stand-in for the phone's canvases folder. */
private class FakePhone : PhoneFiles {
    val files = sortedMapOf<String, ByteArray>()
    var writes = 0
    override fun list() = files.keys.toList()
    override fun read(path: String) = files[path] ?: error("no $path")
    override fun write(path: String, bytes: ByteArray) { files[path] = bytes; writes++ }
    override fun delete(path: String) { files.keys.filter { it == path || it.startsWith("$path/") }.forEach { files.remove(it) } }

    fun put(d: CanvasDoc, modifiedAt: Long) {
        files["${d.id}/canvas.json"] = Library.json.encodeToString(CanvasDoc.serializer(), d).toByteArray()
        files["${d.id}/meta.json"] = Library.json.encodeToString(CanvasMeta.serializer(), CanvasMeta(d.id, d.title, 1, modifiedAt)).toByteArray()
    }

    fun doc(id: String) = files["$id/canvas.json"]?.let { Library.json.decodeFromString<CanvasDoc>(String(it)) }
}

class SyncTest {
    private val dir: File = Files.createTempDirectory("bright-ideas-sync").toFile()
    private val library = Library(dir)
    private val phone = FakePhone()
    private fun sync() = Sync(library, phone, clock = { 1000L }).run()

    @Test
    fun theDriveThruCafeHomeDay() {
        // a canvas made on the phone comes across
        phone.put(CanvasDoc("x", listOf(text("a", "idea")), viewX = 5f), 100)
        assertEquals(1, sync().fromPhone)
        assertEquals(listOf("a"), ids(library.load("x")))

        // edited here, and separately on the phone, before the next sync
        library.write(CanvasDoc("x", listOf(text("a", "idea"), stroke("d"))), CanvasMeta("x", "idea", 1, 200))
        phone.put(CanvasDoc("x", listOf(text("a", "idea"), stroke("p")), viewX = 5f), 300)
        val r = sync()
        assertEquals(1, r.merged)
        assertEquals(setOf("a", "d", "p"), ids(library.load("x"))!!.toSet())
        assertEquals(setOf("a", "d", "p"), ids(phone.doc("x"))!!.toSet())
        // the phone kept its own view
        assertEquals(5f, phone.doc("x")!!.viewX)

        // nothing changed: nothing written
        val before = phone.writes
        assertEquals("Already up to date", sync().summary())
        assertEquals(before, phone.writes)
    }

    @Test
    fun deletionsCrossOver() {
        phone.put(CanvasDoc("x", listOf(text("a", "idea"))), 100)
        sync()
        library.delete("x")
        assertEquals(1, sync().deletedOnPhone)
        assertTrue(phone.files.isEmpty())
        assertFalse("x" in library.baseIds())
    }

    @Test
    fun aNewPhoneToolGetsEverythingInsteadOfDeletingIt() {
        // synced with the tool under its old id (before the marker file existed)
        phone.put(CanvasDoc("x", listOf(text("a", "idea"))), 100)
        sync()
        File(dir, ".sync/phone-tool").delete()
        // the tool's new id starts empty on the phone
        val fresh = FakePhone()
        val report = Sync(library, fresh, clock = { 1000L }).run()
        assertEquals(0, report.deletedHere)
        assertEquals(1, report.toPhone)
        assertEquals(listOf("a"), ids(fresh.doc("x")))
        assertEquals(listOf("a"), ids(library.load("x")))
    }

    @Test
    fun anUnreadableCanvasHereIsNeverTakenForADeletedOne() {
        phone.put(CanvasDoc("x", listOf(text("a", "idea"))), 100)
        sync()
        // damaged here (or saved by a newer version): the sync must leave the phone's copy alone
        File(dir, "canvases/x/canvas.json").writeText("{\"id\":\"x\",\"elements\":[{\"type\":\"hologram\"}]}")
        val report = sync()
        assertEquals(1, report.problems.size)
        assertEquals(0, report.deletedOnPhone)
        assertEquals(listOf("a"), ids(phone.doc("x")))
        assertTrue(File(dir, "canvases/x/canvas.json").isFile)
    }

    @Test
    fun picturesGoWhereTheyreMissing() {
        val pic = ImageBox("i", 0f, 0f, 10f, 10f, "p.jpg")
        phone.put(CanvasDoc("x", listOf(pic)), 100)
        phone.files["x/images/p.jpg"] = byteArrayOf(1, 2, 3)
        sync()
        assertEquals(listOf<Byte>(1, 2, 3), library.imageFile("x", "p.jpg").readBytes().toList())

        library.imageFile("x", "q.jpg").writeBytes(byteArrayOf(9))
        library.write(CanvasDoc("x", listOf(pic, pic.copy(id = "j", file = "q.jpg"))), CanvasMeta("x", "Picture", 1, 500))
        sync()
        assertEquals(listOf<Byte>(9), phone.files["x/images/q.jpg"]!!.toList())
    }
}

class TextFitMergeTest {
    @Test
    fun refittingTextIsNotAnEdit() {
        val base = doc(TextBox("t", 0f, 0f, 110f, 25f, 20f, "hello", wrapWidth = 400f))
        // the phone only refitted the box to its font (and was changed more recently)...
        val phone = Side(doc(TextBox("t", 0f, 0f, 132f, 25f, 20f, "hello", wrapWidth = 400f)), 10)
        // ...while the desktop really edited it
        val desk = Side(doc(TextBox("t", 0f, 0f, 150f, 25f, 20f, "hello there", wrapWidth = 400f)), 5)
        assertEquals("hello there", (Merge.plan(base, phone, desk)!!.elements[0] as TextBox).text)
        assertTrue(Merge.sameContent(base, phone.doc))
    }

}

class FolderSyncTest {
    private val library = Library(Files.createTempDirectory("bright-ideas-folders").toFile())
    private val phone = FakePhone()
    private fun sync() = Sync(library, phone, clock = { 1000L }).run()

    private fun phoneFolders() = Library.json.decodeFromString<FolderFile>(String(phone.files.getValue(Folders.FILE))).folders

    @Test
    fun foldersSyncBothWays() {
        // a folder made here, with a canvas in it, goes to the phone
        val work = library.createFolder("Work", null)
        library.write(CanvasDoc("x", listOf(text("a", "idea")), folder = work.id), CanvasMeta("x", "idea", 1, 100, work.id))
        val r = sync()
        assertTrue(r.foldersChanged)
        assertEquals(listOf("Work"), phoneFolders().map { it.name })
        assertEquals(work.id, phone.doc("x")!!.folder)
        val phoneMeta = Library.json.decodeFromString<CanvasMeta>(String(phone.files.getValue("x/meta.json")))
        assertEquals(work.id, phoneMeta.folder)

        // the phone renames it and makes a folder inside it, then moves the canvas there
        val inner = Folder("inner", "Inner", work.id, 1, 500)
        val renamed = phoneFolders().map { it.copy(name = "Job", modifiedAt = 500) } + inner
        phone.files[Folders.FILE] = Library.json.encodeToString(FolderFile.serializer(), FolderFile(renamed)).toByteArray()
        phone.put(phone.doc("x")!!.copy(folder = "inner"), 100)
        val r2 = sync()
        assertTrue(r2.foldersChanged)
        assertEquals(setOf("Job", "Inner"), library.folders().map { it.name }.toSet())
        assertEquals("inner", library.load("x")!!.folder)
        assertEquals("inner", library.meta("x")!!.folder)

        // nothing changed: nothing to do
        val writes = phone.writes
        assertFalse(sync().foldersChanged)
        assertEquals(writes, phone.writes)
    }

    @Test
    fun deletingAFolderOnThePhoneDeletesItHereButAnEditedCanvasKeepsIt() {
        val work = library.createFolder("Work", null)
        library.write(CanvasDoc("x", listOf(text("a", "idea")), folder = work.id), CanvasMeta("x", "idea", 1, 100, work.id))
        library.write(CanvasDoc("y", listOf(text("a", "other")), folder = work.id), CanvasMeta("y", "other", 1, 100, work.id))
        sync()
        // the phone deletes the folder with both canvases; meanwhile y is edited here
        phone.files[Folders.FILE] = Library.json.encodeToString(FolderFile.serializer(), FolderFile()).toByteArray()
        phone.delete("x"); phone.delete("y")
        library.save(library.load("y")!!.copy(elements = listOf(text("a", "edited"))))
        sync()
        assertNull(library.load("x"))
        assertEquals(work.id, library.load("y")!!.folder)
        // the folder y is in comes back, so it isn't left loose
        assertEquals(listOf("Work"), library.folders().map { it.name })
        assertEquals(listOf("Work"), phoneFolders().map { it.name })
    }
}
