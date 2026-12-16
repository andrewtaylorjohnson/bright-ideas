package com.andre.ideas.desktop

import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.TextBox
import java.io.File
import java.nio.file.Files

/**
 * A check against the real phone (plugged in, Tool Manager open): `gradlew liveCheck`.
 * It syncs into a throwaway folder, so the first pass only reads the phone. With `--args=write`
 * it also sends one test canvas to the phone and then deletes it again.
 */
fun main(args: Array<String>) {
    val config = PhoneSettings.load() ?: error("No phone settings found (run from inside the LightPhone folder)")
    val link = PhoneLink(config)
    link.check()
    val phone = link.canvases()
    val dir = Files.createTempDirectory("bright-ideas-live").toFile()
    val library = Library(dir)

    println("Phone files: ${phone.list().size}")
    val first = Sync(library, phone).run { println("  $it") }
    println("First sync: ${first.summary()}")
    for (m in library.list()) {
        val doc = library.load(m.id)!!
        val pics = File(library.dir(m.id), "images").listFiles().orEmpty().size
        println("  ${m.title}: ${doc.elements.size} elements, $pics pictures, changed ${formatDate(m.modifiedAt)}")
    }
    println("Second sync: ${Sync(library, phone).run().summary()}")

    if (args.firstOrNull() == "write") {
        val id = "sync-check-" + System.currentTimeMillis()
        val text = TextBox("t", 40f, 40f, 400f, 50f, 44f, "Sync check (deletes itself)")
        library.write(CanvasDoc(id, listOf(text)), com.andre.ideas.model.CanvasMeta(id, text.text, System.currentTimeMillis(), System.currentTimeMillis()))
        println("Send test canvas: ${Sync(library, phone).run().summary()}")
        val there = phone.list().any { it.startsWith("$id/") }
        println("  on the phone: $there")
        Thread.sleep(4000)
        library.delete(id)
        println("Delete it again: ${Sync(library, phone).run().summary()}")
        println("  still on the phone: ${phone.list().any { it.startsWith("$id/") }}")
    }
    dir.deleteRecursively()
}
