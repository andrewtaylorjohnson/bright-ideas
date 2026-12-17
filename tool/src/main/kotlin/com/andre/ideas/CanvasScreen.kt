package com.andre.ideas

import com.andre.ideas.model.Tool
import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.toSize
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.PermissionRequestLauncher
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.audio.DefaultLightAudio
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.asKotlinResult
import com.andre.ideas.model.formatDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.thelightphone.sdk.rememberKeyboardOptions
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LocalHapticsEnabled
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.keyboard.LightEmbeddedLp3Keyboard
import com.thelightphone.sdk.ui.lightClickable

class CanvasScreen(
    sealedActivity: SealedLightActivity,
    private val canvasId: String,
    /** Where a new canvas goes: the folder the list was showing. */
    private val folder: String? = null,
) :
    LightScreen<Unit, CanvasViewModel>(sealedActivity) {

    private val vibrator = sealedActivity.vibrator
    private val clipAudio = LightClipAudio(DefaultLightAudio(sealedActivity))

    override val viewModelClass get() = CanvasViewModel::class.java

    override fun createViewModel() =
        CanvasViewModel(lightContext.filesDir) { scope ->
            PhoneCanvas(canvasId, CanvasStore(lightContext.filesDir), clipAudio, folder, scope) { item ->
                lightContext.media.readItem(item) { it.readBytes() }
            }
        }

    private fun rename() {
        editText(
            title = "Canvas name",
            text = viewModel.canvas.name ?: "",
            singleLine = true,
            submitLabel = "DONE",
        ) { result ->
            if (result is LightTextEditResult.Submitted) viewModel.canvas.rename(result.text)
        }
    }

    private fun pickImage() {
        viewModel.canvas.closePopup()
        navigateTo(::ImagePickerScreen) { item -> viewModel.canvas.insertImage(item) }
    }

    /**
     * The mic button: starts recording (asking for the microphone the first time; then tap it
     * again), or stops it.
     */
    private fun record(scope: CoroutineScope, ask: PermissionRequestLauncher?) {
        val vm = viewModel.canvas
        vm.closePopup()
        if (vm.recording) {
            vm.stopRecording()
            return
        }
        scope.launch {
            val granted = checkPermission(Manifest.permission.RECORD_AUDIO).asKotlinResult
                .map { it.permissionResult == LightServiceMethod.GetPermission.Result.Granted }
                .getOrDefault(false)
            if (granted) vm.startRecording() else ask?.launch()
        }
    }

    /** The back button closes the keyboard or an option bar first, like the phone's back. */
    private fun back() {
        if (!viewModel.onBackPressed()) goBack()
    }

    @Composable
    override fun Content() {
        val vm = viewModel.canvas
        // a light tap of the motor (key presses, slider steps, picking up a list item), if the
        // user has haptics on
        val hapticsOn = LocalHapticsEnabled.current
        SideEffect { vm.haptic = { if (hapticsOn) vibrator.click() } }

        LightTheme(colors = appColors()) {
            // where each toolbar button's box sits (in root pixels), so its option bar can dock on it
            val anchors = remember { mutableStateMapOf<Popup, Rect>() }
            var origin by remember { mutableStateOf(Offset.Zero) }
            val scope = rememberCoroutineScope()
            val askForMic = rememberPermissionRequestLauncher(Manifest.permission.RECORD_AUDIO)

            Box(
                Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background)
                    .onGloballyPositioned { origin = it.positionInRoot() },
            ) {
                Column(Modifier.fillMaxSize()) {
                    TopBar(vm)

                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 0.5f.gridUnitsAsDp()),
                    ) {
                        if (vm.loaded) CanvasSurface(vm, Modifier.fillMaxSize())
                        if (vm.unreadable) {
                            LightText(
                                text = "This canvas can't be opened. It may have been saved by a newer " +
                                    "version of Bright Ideas: update the tool, then try again.",
                                variant = LightTextVariant.Fine,
                                align = TextAlign.Center,
                                modifier = Modifier.align(Alignment.Center).padding(2f.gridUnitsAsDp()),
                            )
                        }
                        SelectionMenu(vm)
                        if (vm.sizeBarOpen) {
                            vm.textEdit?.let { edit ->
                                // hangs from the size button in the top bar, over the canvas
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .border(OUTLINE, LightThemeTokens.colors.content),
                                ) {
                                    OptionBar(TEXT_BAR_WIDTH.gridUnitsAsDp()) {
                                        TextSizeSlider(edit.fontSize, vm::setEditSize) { vm.haptic() }
                                    }
                                }
                            }
                        }
                    }

                    when {
                        vm.textEdit != null -> Keyboard(vm)
                        !vm.unreadable -> Toolbar(vm, anchors) { record(scope, askForMic) }
                    }
                }

                // over everything, so the bar can reach down onto its button
                val popup = vm.popup
                val anchor = popup?.let { anchors[it] }
                if (popup != null && anchor != null && vm.textEdit == null) {
                    DockedPopup(anchor.translate(-origin)) { PopupContent(popup, vm) }
                }
            }
        }
    }

    @Composable
    private fun TopBar(vm: PhoneCanvas) {
        @Suppress("UNUSED_VARIABLE")
        val v = vm.version // undo, redo and the selection follow edits
        val editing = vm.textEdit != null
        val hasSelection = vm.editor.selection.isNotEmpty() && !editing
        Box(Modifier.fillMaxWidth()) {
            LightTopBar(leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = ::back))
            // the canvas's name in the middle (tap to rename); while typing it's DONE, and with
            // something selected, DESELECT
            val (label, onClick) = when {
                editing -> "Done" to vm::finishTextEdit
                hasSelection -> "Deselect" to vm::deselect
                vm.loaded -> vm.title to ::rename
                else -> null to null
            }
            if ((editing || hasSelection) && label != null && onClick != null) {
                // DONE and DESELECT are buttons, written like the list's
                WordButton(
                    label, onClick,
                    modifier = Modifier.align(Alignment.Center),
                    variant = LightTextVariant.Fine,
                )
            } else if (label != null && onClick != null) {
                LightText(
                    text = label,
                    variant = LightTextVariant.Fine,
                    align = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        // clear of the back button and of undo/redo
                        .widthIn(max = 13f.gridUnitsAsDp())
                        .lightClickable(onClick = onClick),
                )
            }
            // the trash sits just right of the back arrow while something is selected
            if (hasSelection) {
                Box(Modifier.align(Alignment.CenterStart).padding(start = 3.5f.gridUnitsAsDp())) {
                    TrashIcon(vm::deleteSelection)
                }
            }
            val edit = vm.textEdit
            if (edit != null) {
                // the size of the text being typed: tap to open a slider for it
                Row(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 0.5f.gridUnitsAsDp())
                        .height(3f.gridUnitsAsDp())
                        .lightClickable(onClick = vm::toggleSizeBar)
                        .padding(horizontal = 0.5f.gridUnitsAsDp()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ToolIcon(
                        ToolIcons.Text,
                        tint = LightThemeTokens.colors.content,
                        modifier = Modifier.size(1.5f.gridUnitsAsDp()),
                    )
                    Spacer(Modifier.width(0.3f.gridUnitsAsDp()))
                    SizeNumber(edit.fontSize)
                }
            } else if (vm.recording) {
                // recording: a dot and the time so far; tap to stop
                Row(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 0.5f.gridUnitsAsDp())
                        .height(3f.gridUnitsAsDp())
                        .lightClickable(onClick = vm::stopRecording)
                        .padding(horizontal = 0.5f.gridUnitsAsDp()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(0.8f.gridUnitsAsDp())
                            .background(LightThemeTokens.colors.content, CircleShape),
                    )
                    Spacer(Modifier.width(0.5f.gridUnitsAsDp()))
                    LightText(text = formatDuration(vm.recordedMs), variant = LightTextVariant.Fine, maxLines = 1)
                }
            } else {
                Row(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 0.5f.gridUnitsAsDp()),
                ) {
                    TopIcon(ToolIcons.Undo, enabled = vm.editor.canUndo, onClick = vm::undo)
                    TopIcon(ToolIcons.Redo, enabled = vm.editor.canRedo, onClick = vm::redo)
                }
            }
        }
    }

    @Composable
    private fun TrashIcon(onClick: () -> Unit) {
        Box(
            Modifier
                .size(width = 2.8f.gridUnitsAsDp(), height = 3f.gridUnitsAsDp())
                .lightClickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            LightIcon(LightIcons.TRASH, size = 1.7f)
        }
    }

    @Composable
    private fun TopIcon(icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
        val colors = LightThemeTokens.colors
        Box(
            Modifier
                .size(width = 2.8f.gridUnitsAsDp(), height = 3f.gridUnitsAsDp())
                .lightClickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            ToolIcon(
                icon,
                tint = if (enabled) colors.content else colors.contentSecondary,
                modifier = Modifier.size(1.7f.gridUnitsAsDp()),
            )
        }
    }

    @Composable
    private fun Toolbar(vm: PhoneCanvas, anchors: MutableMap<Popup, Rect>, onRecord: () -> Unit) {
        @Suppress("UNUSED_VARIABLE")
        val v = vm.version
        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .height(4f.gridUnitsAsDp())
                .padding(horizontal = 0.5f.gridUnitsAsDp()),
        ) {
            // spread out when they all fit; otherwise keep a usable size and swipe sideways
            val count = 8
            val width = max(3.2f.gridUnitsAsDp(), maxWidth / count)
            /** Records where the button's box is, for docking its option bar. */
            fun anchor(p: Popup) = Modifier.onGloballyPositioned {
                anchors[p] = Rect(it.positionInRoot(), it.size.toSize())
            }

            /** Tap picks the tool; press and hold picks it and opens its options. */
            @Composable
            fun ToolChoice(t: Tool, icon: ImageVector, popup: Popup?) = ToolButton(
                icon, vm.tool == t, width,
                boxModifier = popup?.let { anchor(it) } ?: Modifier,
                onHold = { vm.holdTool(t) },
            ) { vm.pickTool(t) }

            Row(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                ToolChoice(Tool.Select, ToolIcons.Select, null)
                ToolChoice(Tool.Text, textIcon(vm.textKind), Popup.Text)
                ToolChoice(Tool.Brush, if (vm.erasing) ToolIcons.Eraser else ToolIcons.Brush, Popup.Brush)
                ToolChoice(Tool.Shape, shapeIcon(vm.shapeKind, vm.shapeFilled), Popup.Shape)
                ToolButton(ToolIcons.Image, active = false, width, onClick = ::pickImage)
                ToolButton(
                    if (vm.recording) ToolIcons.Stop else ToolIcons.Mic,
                    active = vm.recording, width, enabled = vm.canRecord, onClick = onRecord,
                )
                ToolChoice(Tool.Marquee, marqueeIcon(vm.marqueeKind), Popup.Marquee)
                ToolButton(ToolIcons.Fit, active = false, width, onClick = vm::showAll)
            }
        }
    }

    /** Light's own keyboard, in place of the toolbar, typing straight into the text on the canvas. */
    @Composable
    private fun Keyboard(vm: PhoneCanvas) {
        val options = rememberKeyboardOptions()
        LaunchedEffect(options) { options.collect { vm.keyboardOptions.value = it } }
        LightEmbeddedLp3Keyboard(viewModel = vm.keyboard)
    }
}
