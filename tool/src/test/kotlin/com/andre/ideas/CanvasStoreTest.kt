package com.andre.ideas

import com.andre.ideas.model.UnreadableCanvas
import com.andre.ideas.model.CanvasDoc
import com.andre.ideas.model.TextBox
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CanvasStoreTest {
    private val dir: File = Files.createTempDirectory("ideas-store").toFile()
    private val store = CanvasStore(dir)

    @Test
    fun aMissingCanvasIsNullButADamagedOneIsAnError() = runBlocking {
        assertNull(store.load("nope"))
        store.save(CanvasDoc("c", listOf(TextBox("t", 0f, 0f, 10f, 10f, 20f, "hi"))))
        assertEquals("hi", (store.load("c")!!.elements.single() as TextBox).text)

        // a canvas from a newer version (an element type this one doesn't know)
        val file = File(dir, "shared/canvases/c/canvas.json")
        file.writeText("{\"id\":\"c\",\"elements\":[{\"type\":\"hologram\",\"id\":\"h\"}]}")
        assertFailsWith<UnreadableCanvas> { store.load("c") }
        assertTrue(file.isFile) // left alone
    }
}
