package com.andre.ideas.web

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.window.ComposeViewport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.browser.document
import kotlinx.coroutines.launch

/** Keyboard shortcuts go to whichever screen is showing. */
class KeyRouter {
    var handler: ((KeyEvent) -> Boolean)? = null
}

/** The page itself holds the keyboard when no text field does, so shortcuts reach [KeyRouter]. */
object RootFocus {
    val requester = FocusRequester()
    fun request() { runCatching { requester.requestFocus() } }
}

/** The canvas open now, which the browser's paste goes to. */
object PasteTarget {
    var current: WebEditor? = null
}

/** The site's font (see CanvasView.kt's CanvasTextFont), loaded before the first screen. */
object Fonts {
    var ui: FontFamily = FontFamily.SansSerif
}

private sealed interface Screen {
    data object Library : Screen
    data object Settings : Screen
    data class Canvas(val id: String, val folder: String? = null) : Screen
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    disableContextMenu()
    registerServiceWorker()
    listenForPaste(
        active = { PasteTarget.current?.let { it.textEdit == null } == true },
        onImage = { bin -> PasteTarget.current?.insertImage(bin.binaryToBytes()) },
        onOther = { PasteTarget.current?.let { if (it.canPaste) it.paste(atMenu = false) } },
    )
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    scope.launch {
        runCatching { Fonts.ui = FontFamily(Font("Arimo", fetchBytes("fonts/Arimo.ttf"))) }
        val settings = WebSettings.load()
        val library = WebLibrary.open(settings.keepCanvases, scope)
        hideLoading()
        ComposeViewport(document.body!!) { App(library, settings) }
    }
}

@Composable
private fun App(library: WebLibrary, initial: WebSettings) {
    val keys = remember { KeyRouter() }
    var settings by remember { mutableStateOf(initial) }
    var screen by remember { mutableStateOf<Screen>(Screen.Library) }
    // the folder the list shows, kept while a canvas is open
    var folder by remember { mutableStateOf<String?>(null) }
    var liveChanges by remember { mutableIntStateOf(0) }
    val live = remember { WebSync(library, onRemoteChange = { liveChanges++ }) }
    DisposableEffect(live) {
        live.start()
        onDispose { live.stop() }
    }
    val colors = AppColors.of(settings.invertColors)

    Box(
        Modifier
            .fillMaxSize()
            .background(colors.paper)
            .focusRequester(RootFocus.requester)
            .focusable()
            .onPreviewKeyEvent { keys.handler?.invoke(it) ?: false },
    ) {
        LaunchedEffect(Unit) { RootFocus.request() }
        when (val s = screen) {
            Screen.Library -> LibraryScreen(
                library, colors, live, keys,
                folder = folder,
                onFolder = { folder = it },
                onOpen = { id, f -> screen = Screen.Canvas(id, f) },
                onSettings = { screen = Screen.Settings },
                liveChanges = liveChanges,
            )
            Screen.Settings -> SettingsScreen(
                live, colors, settings,
                onChange = { settings = it; it.save() },
                onBack = { screen = Screen.Library; RootFocus.request() },
            )
            is Screen.Canvas -> key(s.id) {
                val state = remember { WebEditor(s.id, library, s.folder) }
                DisposableEffect(state) { onDispose { state.close() } }
                if (state.loaded || state.unreadable) {
                    EditorScreen(state, colors, keys, onBack = { screen = Screen.Library; RootFocus.request() })
                } else {
                    Box(Modifier.fillMaxSize().background(colors.paper))
                }
            }
        }
    }
}

/** Shown while the page starts (the font and canvases load first). */
@Composable
fun Blank() = Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {}
