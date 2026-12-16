package com.andre.ideas.desktop

import com.andre.ideas.model.Limits
import com.andre.ideas.model.Tool
import com.andre.ideas.model.MarqueeKind
import com.andre.ideas.model.TextKind
import com.andre.ideas.model.SHAPE_ORDER
import com.andre.ideas.shapeIcon
import com.andre.ideas.textIcon
import com.andre.ideas.model.TextSizes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndSelectAll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.andre.ideas.ToolIcons
import com.andre.ideas.model.Shape
import com.andre.ideas.model.ShapeKind
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.io.File
import kotlin.math.roundToInt



@Composable
fun EditorScreen(
    state: EditorState,
    colors: AppColors,
    keys: KeyRouter,
    onBack: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val typing = remember { FocusRequester() }
    var renaming by remember { mutableStateOf(false) }

    fun pickImage() {
        val dialog = FileDialog(null as Frame?, "Add a picture", FileDialog.LOAD).apply {
            setFilenameFilter { _, name -> name.lowercase().substringAfterLast('.') in setOf("jpg", "jpeg", "png", "gif", "bmp") }
            file = "*.jpg;*.jpeg;*.png;*.gif;*.bmp"
            isVisible = true
        }
        val name = dialog.file ?: return
        state.insertImageFile(File(dialog.directory, name))
    }

    /** Ctrl+V: a picture (or a picture file) on the clipboard goes onto the canvas. */
    fun pasteImage(): Boolean {
        val clip = Toolkit.getDefaultToolkit().systemClipboard
        runCatching {
            if (clip.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)) {
                @Suppress("UNCHECKED_CAST")
                val files = clip.getData(DataFlavor.javaFileListFlavor) as List<File>
                files.firstOrNull()?.let { state.insertImageFile(it); return true }
            }
            if (clip.isDataFlavorAvailable(DataFlavor.imageFlavor)) {
                val img = clip.getData(DataFlavor.imageFlavor) as java.awt.Image
                val buffered = java.awt.image.BufferedImage(img.getWidth(null), img.getHeight(null), java.awt.image.BufferedImage.TYPE_INT_RGB)
                buffered.createGraphics().apply { drawImage(img, 0, 0, null); dispose() }
                val bytes = java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(buffered, "png", it) }.toByteArray()
                state.insertImage(bytes)
                return true
            }
        }
        return false
    }

    // keyboard shortcuts (the window passes keys here first)
    DisposableEffect(state) {
        keys.handler = { e: KeyEvent ->
                if (e.type != KeyEventType.KeyDown || renaming) false
                else if (state.textEdit != null) {
                    // typing: only Escape (or Ctrl+Enter) is ours, the rest goes into the text
                    if (e.key == Key.Escape || (e.key == Key.Enter && e.isCtrlPressed)) { state.finishTextEdit(); true } else false
                } else if (e.isCtrlPressed) when (e.key) {
                    Key.Z -> { if (e.isShiftPressed) state.redo() else state.undo(); true }
                    Key.Y -> { state.redo(); true }
                    Key.A -> { state.selectAll(); true }
                    Key.D -> { state.duplicate(); true }
                    Key.C -> { state.copy(); true }
                    Key.X -> { state.cut(); true }
                    // a picture on the system clipboard (copied after our own copy) wins
                    Key.V -> pasteImage() || state.canPaste.also { if (it) state.paste(atMenu = false) }
                    Key.G -> { if (e.isShiftPressed) state.ungroup() else state.group(); true }
                    Key.Zero -> { state.showAll(); true }
                    Key.RightBracket -> { state.bringToFront(); true }
                    Key.LeftBracket -> { state.sendToBack(); true }
                    else -> false
                } else when (e.key) {
                    Key.Delete, Key.Backspace -> { state.deleteSelection(); true }
                    Key.Escape -> { state.onEscape(); true }
                    Key.V -> { state.pickTool(Tool.Select); true }
                    Key.T -> { state.pickTool(Tool.Text); true }
                    Key.B -> { state.pickTool(Tool.Brush); state.useEraser(false); true }
                    Key.E -> { state.pickTool(Tool.Brush); state.useEraser(true); true }
                    Key.S -> { state.pickTool(Tool.Shape); true }
                    Key.M -> { state.pickTool(Tool.Marquee); true }
                    Key.I -> { pickImage(); true }
                    Key.R -> { state.toggleRecording(); true }
                    else -> false
                }
        }
        onDispose { keys.handler = null }
    }

    // the keyboard types into a hidden field while a text box is open on the canvas
    LaunchedEffect(state.textEdit) {
        if (state.textEdit != null) typing.requestFocus() else focus.clearFocus()
    }

    Column(Modifier.fillMaxSize().background(colors.paper)) {
        // ---- top bar ----
        Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 8.dp)) {
            val hasSelection = state.editor.selection.isNotEmpty() && state.version >= 0
            Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
                IconButton(AppIcons.Back, colors) { if (state.textEdit != null) state.finishTextEdit(); onBack() }
                if (hasSelection) IconButton(AppIcons.Trash, colors) { state.deleteSelection() }
            }
            Box(Modifier.align(Alignment.Center).widthIn(max = 420.dp)) {
                when {
                    renaming -> RenameField(state, colors) { renaming = false }
                    state.textEdit != null -> TextButton("Done", colors, plain = true) { state.finishTextEdit() }
                    hasSelection -> TextButton("Deselect", colors, plain = true) { state.deselect() }
                    else -> Box(
                        Modifier
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { renaming = true }
                            .pointerHoverIcon(PointerIcon.Text)
                            .padding(8.dp),
                    ) { Label(state.title.also { state.version }, colors.ink, Type.title, maxLines = 1) }
                }
            }
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                if (state.recording) {
                    // recording: a dot and the time so far; click to stop
                    Row(
                        Modifier
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { state.finishRecording() }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(10.dp).background(colors.ink, androidx.compose.foundation.shape.CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Label(com.andre.ideas.model.formatDuration(state.recordedMs), colors.ink, Type.title, maxLines = 1)
                    }
                } else if (state.micProblem) {
                    Label("No microphone found", colors.ink, Type.title, maxLines = 1)
                } else if (state.textEdit == null) {
                    IconButton(ToolIcons.Undo, colors, enabled = state.editor.canUndo && state.version >= 0) { state.undo() }
                    IconButton(ToolIcons.Redo, colors, enabled = state.editor.canRedo && state.version >= 0) { state.redo() }
                }
            }
        }

        // ---- the canvas, with the selection menu over it ----
        var canvasSize by remember { mutableStateOf(IntSize.Zero) }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp).onSizeChanged { canvasSize = it }) {
            if (state.unreadable) {
                Label(
                    "This canvas can't be opened. It may have been saved by a newer version of Bright Ideas: " +
                        "update the app, then try again.",
                    colors.ink,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            } else {
                CanvasView(state, colors, Modifier.fillMaxSize())
            }
            if (state.selectionMenu) SelectionMenu(state, colors, canvasSize)
        }

        // ---- the current tool's options, then the tools ----
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) { ToolOptions(state, colors) }
        Row(
            Modifier.fillMaxWidth().height(60.dp).padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val gap = 10.dp
            IconButton(ToolIcons.Select, colors, 48.dp, 28.dp, boxed = state.tool == Tool.Select) { state.pickTool(Tool.Select) }
            Spacer(Modifier.width(gap))
            IconButton(textIcon(state.textKind), colors, 48.dp, 28.dp, boxed = state.tool == Tool.Text) { state.pickTool(Tool.Text) }
            Spacer(Modifier.width(gap))
            IconButton(if (state.erasing) ToolIcons.Eraser else ToolIcons.Brush, colors, 48.dp, 28.dp, boxed = state.tool == Tool.Brush) {
                // clicking the brush again switches between drawing and erasing, as on the phone
                if (state.tool == Tool.Brush) state.useEraser(!state.erasing) else state.pickTool(Tool.Brush)
            }
            Spacer(Modifier.width(gap))
            IconButton(shapeIcon(state.shapeKind, state.shapeFilled), colors, 48.dp, 28.dp, boxed = state.tool == Tool.Shape) { state.pickTool(Tool.Shape) }
            Spacer(Modifier.width(gap))
            IconButton(ToolIcons.Image, colors, 48.dp, 28.dp) { pickImage() }
            Spacer(Modifier.width(gap))
            IconButton(
                if (state.recording) ToolIcons.Stop else ToolIcons.Mic, colors, 48.dp, 28.dp,
                boxed = state.recording, enabled = MicRecorder.available,
            ) { state.toggleRecording() }
            Spacer(Modifier.width(gap))
            IconButton(
                when (state.marqueeKind) {
                    MarqueeKind.Rectangle -> ToolIcons.Marquee
                    MarqueeKind.Oval -> ToolIcons.MarqueeOval
                    MarqueeKind.Lasso -> ToolIcons.Lasso
                },
                colors, 48.dp, 28.dp, boxed = state.tool == Tool.Marquee,
            ) { state.pickTool(Tool.Marquee) }
            Spacer(Modifier.width(gap))
            IconButton(ToolIcons.Fit, colors, 48.dp, 28.dp) { state.showAll() }
        }

        // where the keyboard types while a text box is open (never seen)
        BasicTextField(
            state = state.textState,
            modifier = Modifier.size(1.dp).alpha(0f).focusRequester(typing),
            lineLimits = TextFieldLineLimits.MultiLine(),
        )
    }
}

/** Renaming the canvas in the top bar: Enter keeps it, Escape doesn't. A blank name goes back to an automatic one. */
@Composable
private fun RenameField(state: EditorState, colors: AppColors, onDone: () -> Unit) {
    val field = rememberTextFieldState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        field.setTextAndSelectAll(state.name ?: state.title)
        focus.requestFocus()
    }
    BasicTextField(
        state = field,
        lineLimits = TextFieldLineLimits.SingleLine,
        textStyle = TextStyle(color = colors.ink, fontSize = Type.title, fontFamily = CanvasFont),
        cursorBrush = SolidColor(colors.ink),
        modifier = Modifier
            .width(360.dp)
            .border(1.dp, colors.dim)
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .focusRequester(focus)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.Enter -> { state.rename(field.text.toString()); onDone(); true }
                    Key.Escape -> { onDone(); true }
                    else -> false
                }
            },
    )
}

/** The current tool's settings, always in view (the phone shows them in a bar you open). */
@Composable
private fun ToolOptions(state: EditorState, colors: AppColors) {
    val density = LocalDensity.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        when (state.tool) {
            Tool.Select -> Label(
                "Drag to move, handles to resize · click a checkbox to tick it, hold a list item to drag it up or down · double-click or right-click for more · right-drag to move around, scroll to zoom",
                colors.dim, Type.detail,
            )
            Tool.Text -> {
                for (k in TextKind.entries) {
                    IconButton(textIcon(k), colors, 36.dp, 22.dp, boxed = state.textKind == k) { state.chooseTextKind(k) }
                }
                Spacer(Modifier.width(12.dp))
                Label("SIZE", colors.dim, Type.button)
                // snaps to the same sizes as the phone; − and + step one size at a time
                TextButton("−", colors) { state.setText(TextSizes.smaller(state.textSize)) }
                Slider(TextSizes.position(state.textSize), 0f..(TextSizes.STOPS.size - 1).toFloat(), colors) {
                    state.setText(TextSizes.at(it))
                }
                TextButton("+", colors) { state.setText(TextSizes.larger(state.textSize)) }
                Label("${state.textSize.roundToInt()}", colors.ink, Type.detail)
            }
            Tool.Brush -> {
                TextButton("Draw", colors.takeIf { !state.erasing } ?: colors.copy(ink = colors.dim)) { state.useEraser(false) }
                TextButton("Erase", colors.takeIf { state.erasing } ?: colors.copy(ink = colors.dim)) { state.useEraser(true) }
                Spacer(Modifier.width(12.dp))
                Label("SIZE", colors.dim, Type.button)
                Slider(state.brushSize, Limits.MIN_BRUSH..Limits.MAX_BRUSH, colors) { state.setBrush(it) }
                // how big it looks at the current zoom
                val dot = with(density) { (state.brushSize * (if (state.erasing) 3f else 1f) * state.scale).coerceIn(1f, 64f).toDp() }
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(dot).background(colors.ink, androidx.compose.foundation.shape.CircleShape))
                }
            }
            Tool.Shape -> {
                for (k in SHAPE_ORDER) {
                    IconButton(shapeIcon(k, state.shapeFilled), colors, 36.dp, 22.dp, boxed = state.shapeKind == k) { state.setShape(k) }
                }
                val box = state.shapeKind != ShapeKind.Line && state.shapeKind != ShapeKind.Arrow
                if (box) {
                    Spacer(Modifier.width(8.dp))
                    IconButton(ToolIcons.Outline, colors, 36.dp, 22.dp, boxed = !state.shapeFilled) { state.setFilled(false) }
                    IconButton(ToolIcons.Filled, colors, 36.dp, 22.dp, boxed = state.shapeFilled) { state.setFilled(true) }
                }
                if (state.shapeKind == ShapeKind.Polygon) {
                    Spacer(Modifier.width(8.dp))
                    TextButton("−", colors, enabled = state.polygonSides > Shape.MIN_SIDES) { state.setSides(state.polygonSides - 1) }
                    Label("${state.polygonSides} SIDES", colors.ink, Type.button)
                    TextButton("+", colors, enabled = state.polygonSides < Shape.MAX_SIDES) { state.setSides(state.polygonSides + 1) }
                }
                Spacer(Modifier.width(8.dp))
                Label("LINE", colors.dim, Type.button)
                Slider(state.shapeWidth, Limits.MIN_LINE..Limits.MAX_LINE, colors, width = 140.dp) { state.setLineWidth(it) }
                if (state.shapeKind == ShapeKind.Freeform) {
                    Spacer(Modifier.width(8.dp))
                    Label("Click each corner; click the first one (or double-click) to finish", colors.dim, Type.detail)
                }
            }
            Tool.Marquee -> {
                IconButton(ToolIcons.Marquee, colors, 36.dp, 22.dp, boxed = state.marqueeKind == MarqueeKind.Rectangle) { state.setMarquee(MarqueeKind.Rectangle) }
                IconButton(ToolIcons.MarqueeOval, colors, 36.dp, 22.dp, boxed = state.marqueeKind == MarqueeKind.Oval) { state.setMarquee(MarqueeKind.Oval) }
                IconButton(ToolIcons.Lasso, colors, 36.dp, 22.dp, boxed = state.marqueeKind == MarqueeKind.Lasso) { state.setMarquee(MarqueeKind.Lasso) }
                if (state.marqueeKind == MarqueeKind.Lasso) {
                    Spacer(Modifier.width(8.dp))
                    Label("Click each corner; click the first one (or double-click) to finish", colors.dim, Type.detail)
                }
            }
        }
    }
}

/** A thin upright line between groups of buttons in the selection menu. */
@Composable
private fun Divider(colors: AppColors) {
    Box(Modifier.padding(horizontal = 2.dp).width(1.dp).height(22.dp).background(colors.ink))
}

/**
 * Copy, cut, paste | group, ungroup | delete, greyed out where they can't do anything: just
 * below the selection (or above it if there's no room), or under the click with nothing selected.
 */
@Composable
private fun SelectionMenu(state: EditorState, colors: AppColors, canvas: IntSize) {
    @Suppress("UNUSED_VARIABLE")
    val v = state.version // greys and ungreys the buttons as things change
    val bounds = state.selectionScreenBounds() ?: state.menuAt?.let { Rect(it, it) } ?: return
    val selected = state.canCopy
    val density = LocalDensity.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    val gap = with(density) { 12.dp.toPx() }
    val below = bounds.bottom + gap
    val y = if (below + size.height <= canvas.height) below else (bounds.top - gap - size.height).coerceAtLeast(0f)
    val x = (bounds.center.x - size.width / 2f).coerceIn(0f, (canvas.width - size.width).toFloat().coerceAtLeast(0f))
    Row(
        Modifier
            .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .onSizeChanged { size = it }
            .background(colors.paper)
            .border(1.dp, colors.ink)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(ToolIcons.Copy, colors, 40.dp, 22.dp, enabled = selected) { state.copy() }
        IconButton(ToolIcons.Cut, colors, 40.dp, 22.dp, enabled = selected) { state.cut() }
        IconButton(ToolIcons.Paste, colors, 40.dp, 22.dp, enabled = state.canPaste) { state.paste() }
        Divider(colors)
        IconButton(ToolIcons.Group, colors, 40.dp, 22.dp, enabled = state.canGroup) { state.group() }
        IconButton(ToolIcons.Ungroup, colors, 40.dp, 22.dp, enabled = state.canUngroup) { state.ungroup() }
        Divider(colors)
        IconButton(AppIcons.Trash, colors, 40.dp, 22.dp, enabled = selected) { state.deleteSelection() }
    }
}

