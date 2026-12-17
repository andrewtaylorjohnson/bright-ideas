package com.andre.ideas.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState

/** Keyboard shortcuts go to whichever screen is showing. */
class KeyRouter {
    var handler: ((KeyEvent) -> Boolean)? = null
}

private sealed interface Screen {
    data object Library : Screen
    data object Settings : Screen
    data class Canvas(val id: String, val folder: String? = null) : Screen
}

fun main() = application {
    val keys = remember { KeyRouter() }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Bright Ideas",
        state = rememberWindowState(width = 1180.dp, height = 860.dp),
        onPreviewKeyEvent = { keys.handler?.invoke(it) ?: false },
    ) {
        App(keys)
    }
}

@Composable
private fun App(keys: KeyRouter) {
    val library = remember { Library.default() }
    val sync = remember { SyncStatus() }
    var settings by remember { mutableStateOf(DesktopSettings.load()) }
    // live sync (once paired): on while the app is open
    var liveChanges by remember { mutableStateOf(0) }
    val live = remember { DesktopSync(library, onRemoteChange = { liveChanges++ }) }
    DisposableEffect(live) {
        live.start()
        onDispose { live.stop() }
    }
    var screen by remember { mutableStateOf<Screen>(Screen.Library) }
    // the folder the list shows, kept while a canvas is open
    var folder by remember { mutableStateOf<String?>(null) }
    val colors = AppColors.of(settings.invertColors)

    when (val s = screen) {
        Screen.Library -> LibraryScreen(
            library, colors, sync, keys,
            folder = folder,
            onFolder = { folder = it },
            onOpen = { id, folder -> screen = Screen.Canvas(id, folder) },
            onSettings = { screen = Screen.Settings },
            liveChanges = liveChanges,
        )
        Screen.Settings -> SettingsScreen(
            library, live, colors, settings,
            onChange = { settings = it; it.save() },
            onBack = { screen = Screen.Library },
        )
        is Screen.Canvas -> {
            val state = remember(s.id) { EditorState(s.id, library, s.folder) }
            DisposableEffect(state) { onDispose { state.close() } }
            EditorScreen(state, colors, keys, onBack = { screen = Screen.Library })
        }
    }
}
