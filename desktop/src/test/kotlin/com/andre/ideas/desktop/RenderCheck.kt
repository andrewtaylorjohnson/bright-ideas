package com.andre.ideas.desktop

import com.andre.ideas.model.Tool
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import com.andre.ideas.ToolIcons
import androidx.compose.runtime.Composable
import com.andre.ideas.drawRecordingClip
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files

/**
 * Draws the app's screens to PNG files without opening a window (`gradlew renderCheck`), with
 * the phone's canvases synced into a throwaway folder. For checking the layout.
 */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "render").apply { mkdirs() }
    val library = Library(Files.createTempDirectory("bright-ideas-render").toFile())
    PhoneSettings.load()?.let { runCatching { Sync(library, PhoneLink(it).canvases()).run() } }
    // a canvas with each kind of list, to check how they're drawn
    library.save(
        com.andre.ideas.model.CanvasDoc(
            "render-lists",
            listOf(
                com.andre.ideas.model.TextBox(
                    "checklist", 0f, 0f, 420f, 300f, 44f,
                    "Groceries\n☐ milk\n☑ eggs and a very long item that wraps onto another line\n☐ bread",
                    autoWidth = false,
                ),
                com.andre.ideas.model.TextBox("bullets", 480f, 0f, 360f, 200f, 44f, "• one\n• two\n• three", autoWidth = false),
            ),
            name = "Lists",
        ),
    )
    // a canvas with audio clips: a made-up recording (a tone that swells and fades, with gaps)
    run {
        val rate = com.andre.ideas.model.AUDIO_SAMPLE_RATE
        val samples = ShortArray(rate * 6) { i ->
            val t = i.toDouble() / rate
            val env = kotlin.math.abs(kotlin.math.sin(t * 1.7)) * (if ((t * 2).toInt() % 5 == 4) 0.05 else 1.0)
            (kotlin.math.sin(2 * Math.PI * 220 * t) * env * 9000).toInt().toShort()
        }
        val meter = com.andre.ideas.model.LevelMeter(rate).apply { feed(samples) }
        val pcm = java.nio.ByteBuffer.allocate(samples.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        samples.forEach { pcm.putShort(it) }
        val wav = library.imageFile("render-audio", "tone.wav").apply { parentFile.mkdirs() }
        wav.writeBytes(com.andre.ideas.model.wavHeader(samples.size * 2, rate) + pcm.array())
        // Java's sound can open it (what the desktop app plays clips with)
        val sound = ClipSound()
        println("Desktop can play the WAV: " + sound.load(wav))
        sound.release()
        library.save(
            com.andre.ideas.model.CanvasDoc(
                "render-audio",
                listOf(
                    com.andre.ideas.model.TextBox("t", 0f, 0f, 400f, 60f, 44f, "Voice memo"),
                    com.andre.ideas.model.AudioClip("a1", 0f, 80f, 550f, 100f, "tone.wav", meter.durationMs, meter.levels()),
                    com.andre.ideas.model.AudioClip("a2", 0f, 220f, 350f, 64f, "tone.wav", meter.durationMs, meter.levels()),
                ),
                name = "Audio",
            ),
        )
    }
    val colors = AppColors.of(false)
    val keys = KeyRouter()

    shot(File(out, "library.png")) {
        LibraryScreen(library, colors, SyncStatus().apply { message = "3 from the phone" }, keys, null, {}, { _, _ -> }, {})
    }
    // Settings, not yet paired for live sync, and a pairing QR code
    val live = DesktopSync(library, java.nio.file.Files.createTempDirectory("render-sync").toFile())
    shot(File(out, "settings.png")) {
        SettingsScreen(library, live, colors, DesktopSettings(), {}, {})
    }
    shot(File(out, "pairing-qr.png")) {
        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().background(colors.paper)) {
            QrCode(com.andre.ideas.SyncClient.qrText(com.andre.ideas.PairingCode("https://bright-ideas.example.workers.dev", "123456")), androidx.compose.ui.Modifier.size(240.dp))
        }
    }
    // folders: one on the main list holding a folder and a canvas
    val work = library.createFolder("Work", null)
    library.createFolder("Old projects", work.id)
    library.move(listOf(library.list().last().id), emptyList(), work.id)
    shot(File(out, "library-folders.png")) {
        LibraryScreen(library, colors, SyncStatus(), keys, null, {}, { _, _ -> }, {})
    }
    shot(File(out, "library-in-folder.png")) {
        LibraryScreen(library, colors, SyncStatus(), keys, work.id, {}, { _, _ -> }, {})
    }
    val metas = library.list()
    for ((n, meta) in metas.withIndex()) {
        val state = EditorState(meta.id, library)
        if (meta.id == "render-audio") state.clipPositions["a2"] = 2500L
        shot(File(out, "canvas-$n.png"), before = { state.showAll() }) {
            EditorScreen(remember { state }, colors, keys) {}
        }
    }
    // the live clip while recording: just started, and scrolled (with the ring at two points)
    shot(File(out, "recording.png")) {
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        androidx.compose.foundation.Canvas(
            androidx.compose.ui.Modifier.fillMaxSizeWhite(),
        ) {
            val rate = com.andre.ideas.model.AUDIO_SAMPLE_RATE
            fun meter(seconds: Double) = com.andre.ideas.model.LevelMeter(rate).apply {
                feed(ShortArray((rate * seconds).toInt()) { i ->
                    val t = i.toDouble() / rate
                    (kotlin.math.sin(2 * Math.PI * 220 * t) * kotlin.math.abs(kotlin.math.sin(t * 2.3)) * 9000).toInt().toShort()
                })
            }
            val style = { size: Float -> androidx.compose.ui.text.TextStyle(fontSize = androidx.compose.ui.unit.TextUnit(size, androidx.compose.ui.unit.TextUnitType.Sp)) }
            val ink = androidx.compose.ui.graphics.Color.Black
            for ((i, sec) in listOf(1.2, 9.0).withIndex()) {
                val m = meter(sec)
                val clip = com.andre.ideas.model.AudioClip("r", 60f, 60f + i * 200f, 770f, 140f, "", 0L, emptyList())
                drawRecordingClip(
                    clip, m.durationMs, m.recent(), m.readings > m.recent().size, if (i == 0) 0.25f else 0.7f,
                    ink, 1.5f,
                ) { text, size -> measurer.measure(text, style(size)) }
            }
        }
    }
    val first = metas.firstOrNull() ?: return
    val shapes = EditorState(first.id, library).apply { pickTool(Tool.Shape); setShape(com.andre.ideas.model.ShapeKind.Polygon) }
    shot(File(out, "shape-options.png"), before = { shapes.showAll() }) { EditorScreen(remember { shapes }, AppColors.of(true), keys) {} }
    // the selection menu, after a copy (so Paste is on), with everything selected
    val menu = EditorState(first.id, library)
    shot(File(out, "selection-menu.png"), before = {
        menu.showAll()
        menu.selectAll()
        menu.copy()
        menu.selectionScreenBounds()?.let { menu.onContextClick(it.center) }
    }) { EditorScreen(remember { menu }, colors, keys) {} }
    // the menu's icons, large
    shot(File(out, "menu-icons.png")) {
        androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxSizeWhite()) {
            listOf(ToolIcons.Copy, ToolIcons.Cut, ToolIcons.Paste, ToolIcons.Group, ToolIcons.Ungroup).forEach {
                androidx.compose.material3.Icon(
                    androidx.compose.ui.graphics.vector.rememberVectorPainter(it), null,
                    androidx.compose.ui.Modifier.padding(20.dp).size(160.dp),
                    tint = androidx.compose.ui.graphics.Color.Black,
                )
            }
        }
    }
    System.exit(0)
}

private fun androidx.compose.ui.Modifier.fillMaxSizeWhite() =
    fillMaxSize().background(androidx.compose.ui.graphics.Color.White)

private fun shot(file: File, before: () -> Unit = {}, content: @Composable () -> Unit) {
    ImageComposeScene(1180, 860, Density(1f)) { content() }.use { scene ->
        scene.render(0)
        Thread.sleep(300)
        scene.render(16_000_000)
        before()
        scene.render(400_000_000)
        Thread.sleep(300)
        val img = scene.render(800_000_000)
        file.writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
    }
    println("Wrote $file")
}
