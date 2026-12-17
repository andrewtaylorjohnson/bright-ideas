package com.andre.ideas

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.viewModelScope
import com.thelightphone.lp3Keyboard.ui.LayoutOptions
import com.thelightphone.lp3Keyboard.ui.viewmodel.EnQwertyLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.Lp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.TextFieldKeyboardCallback
import com.thelightphone.sdk.LightMedia
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.defaultKeyboardOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The canvas screen's view model: holds the phone's [PhoneCanvas] for as long as the screen is
 * open and passes the screen's comings and goings on to it.
 */
class CanvasViewModel(
    /** The tool's files, for starting the live sync. */
    private val filesDir: File,
    makeCanvas: (CoroutineScope) -> PhoneCanvas,
) : LightViewModel<Unit>() {
    val canvas = makeCanvas(viewModelScope)

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        PhoneSync.start(filesDir)
        if (canvas.loaded || canvas.unreadable) return
        viewModelScope.launch {
            canvas.open()
            if (!canvas.loaded) return@launch
            // from now on, take in what the desktop app syncs while this canvas is open
            CanvasStore.changedElsewhere.drop(1).collect { canvas.reloadIfChangedElsewhere() }
        }
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        // leaving for the photo picker, or the canvas closing: keep what was recorded, stop playing
        canvas.stopRecording()
        canvas.pauseClip()
        super.onScreenHide(screen)
    }

    override fun onAppPause() {
        PhoneSync.stop()
        canvas.stopRecording()
        canvas.pauseClip()
        super.onAppPause()
    }

    override fun onCleared() {
        canvas.dispose()
        super.onCleared()
    }

    /** Back closes the keyboard, a menu or an option bar before it leaves the canvas. */
    override fun onBackPressed(): Boolean = canvas.onBackPressed()
}

/**
 * The shared [CanvasController] as the phone drives it: fingers, Light's own keyboard, photos from
 * the phone's library.
 */
class PhoneCanvas(
    canvasId: String,
    store: CanvasStore,
    audio: ClipAudio? = null,
    newFolder: String? = null,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    /** Reads a photo's bytes (Light's media library on the phone; a stand-in in tests). */
    private val readPhoto: suspend (LightMedia.Item.Image) -> ByteArray?,
) : CanvasController(canvasId, store, audio, newFolder, EditorFeel.Touch, scope) {

    override suspend fun decodeImage(file: File): ImageBitmap? = withContext(Dispatchers.IO) {
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
    }

    /** Copies a photo from the phone's library into the canvas, in the middle of the view. */
    fun insertImage(item: LightMedia.Item.Image) {
        scope.launch {
            val bytes = readPhoto(item) ?: return@launch
            insertImage(bytes)
        }
    }

    /** Two-finger pan and pinch zoom. */
    fun onTransform(centroid: androidx.compose.ui.geometry.Offset, pan: androidx.compose.ui.geometry.Offset, zoom: Float) =
        zoomAbout(centroid, pan, zoom)

    fun onTransformEnd() = saveView()

    // ---- Light's keyboard, typing straight onto the canvas ----

    /** The phone's keyboard settings; the screen keeps them up to date. */
    val keyboardOptions = MutableStateFlow(defaultKeyboardOptions())

    private val keyboardCallback = TextFieldKeyboardCallback(
        state = textState,
        singleLine = false,
        onReturn = {},
        onHaptic = { haptic() },
        onCapsModeChange = { caps -> keyboard.setCapsMode(caps) },
    )

    /** The on-screen keyboard, kept for as long as the canvas is open. */
    val keyboard: Lp3KeyboardViewModel<*> by lazy {
        EnQwertyLp3KeyboardViewModel<Unit>(
            keyboardCallback,
            keyboardOptionsFlow = keyboardOptions,
            optionsForLayout = { LayoutOptions(!it.isRootLayout) },
        )
    }

    /** Call when the cursor moves or the text changes, so the keyboard capitalises sentences. */
    fun updateCaps() = capsCheck()

    /** Asks the keyboard to update its caps. Tests swap in a no-op (it needs Android). */
    var capsCheck: () -> Unit = { keyboardCallback.updateCapsMode() }

    override fun onStartTyping() = updateCaps()
}
