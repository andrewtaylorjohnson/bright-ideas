package com.andre.ideas

import com.andre.ideas.model.Limits
import com.andre.ideas.model.MarqueeKind
import com.andre.ideas.model.TextKind
import com.andre.ideas.model.SHAPE_ORDER
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalHapticFeedback
import com.thelightphone.sdk.ui.LocalHapticsEnabled
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke as DrawStroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.andre.ideas.model.Shape
import com.andre.ideas.model.ShapeKind
import com.andre.ideas.model.TextSizes
import com.andre.ideas.model.BrushSizes
import com.andre.ideas.model.LineSizes
import com.andre.ideas.model.SizeSteps
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlin.math.max
import kotlin.math.roundToInt

/** The main toolbar's active-tool box, in grid units (its buttons are 4 tall). */
const val TOOL_BOX = 3f

/** Height of one row in an option bar, in grid units. */
const val OPTION_ROW = 2.4f

/** An option bar's active-choice box and its icons, in grid units. */
const val OPTION_BOX = 2.2f
const val OPTION_ICON = 1.5f

/** The thin outline used for the canvas frame, the active tool and the option bars. */
val OUTLINE = 1.dp

/**
 * A toolbar button: a line icon, outlined in a square box when it's the active choice.
 * [boxModifier] goes on that box (the toolbar uses it to find where to dock an option bar).
 * With [onHold], pressing and holding the button calls it instead of [onClick].
 */
@Composable
fun ToolButton(
    icon: ImageVector,
    active: Boolean,
    width: Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 4f.gridUnitsAsDp(),
    boxSize: Dp = TOOL_BOX.gridUnitsAsDp(),
    iconSize: Dp = 1.7f.gridUnitsAsDp(),
    boxModifier: Modifier = Modifier,
    onHold: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val colors = LightThemeTokens.colors
    Box(
        modifier
            .width(width)
            .height(height)
            .then(if (onHold != null && enabled) Modifier.onHold(onHold) else Modifier)
            .lightClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            boxModifier
                .size(boxSize)
                .then(if (active) Modifier.border(OUTLINE, colors.content) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            ToolIcon(
                icon,
                tint = if (enabled) colors.content else colors.contentSecondary,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/** An icon choice inside an option bar: a smaller [ToolButton] on a shorter row. Greyed out when not [enabled]. */
@Composable
fun OptionButton(icon: ImageVector, active: Boolean, enabled: Boolean = true, onClick: () -> Unit) = ToolButton(
    icon, active, OPTION_BUTTON.gridUnitsAsDp(),
    enabled = enabled,
    height = OPTION_ROW.gridUnitsAsDp(),
    boxSize = OPTION_BOX.gridUnitsAsDp(),
    iconSize = OPTION_ICON.gridUnitsAsDp(),
    onClick = onClick,
)

/** Width of an [OptionButton], in grid units. */
const val OPTION_BUTTON = 3.2f

/** How long to hold a tool before its option bar opens (Android's usual long press is 400). */
const val HOLD_MILLIS = 250L

/**
 * Calls [action] when the finger stays down (and still) for [HOLD_MILLIS]. The rest of that touch
 * is swallowed, so letting go doesn't also count as a tap.
 */
fun Modifier.onHold(action: () -> Unit): Modifier = composed {
    val haptics = LocalHapticFeedback.current
    val hapticsOn = LocalHapticsEnabled.current
    val latest by rememberUpdatedState(action)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val letGo = withTimeoutOrNull(HOLD_MILLIS) {
                var done = false
                while (!done) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val c = event.changes.firstOrNull { it.id == down.id }
                    done = c == null || !c.pressed ||
                        (c.position - down.position).getDistance() > viewConfiguration.touchSlop
                }
                true
            }
            if (letGo == null) {
                if (hapticsOn) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                latest()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
}

/**
 * Shows [content] (an option bar) docked on top of its toolbar button's box [anchor] (pixels, in
 * this layout's own coordinates): centred over it as far as the edges allow, with one thin
 * outline running round both, open where they join.
 */
@Composable
fun DockedPopup(anchor: Rect, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val ink = LightThemeTokens.colors.content
    val margin = with(LocalDensity.current) { 0.5f.gridUnitsAsDp().roundToPx() }
    var placed by remember { mutableStateOf(Rect.Zero) }
    Layout(
        content,
        modifier.fillMaxSize().drawWithContent {
            drawContent()
            val p = placed
            if (p.width == 0f) return@drawWithContent
            val s = OUTLINE.toPx()
            fun line(l: Float, t: Float, r: Float, b: Float) = drawRect(ink, Offset(l, t), Size(r - l, b - t))
            line(p.left, p.top, p.right, p.top + s)
            line(p.left, p.top, p.left + s, p.bottom)
            line(p.right - s, p.top, p.right, p.bottom)
            // the bar's bottom edge, open over the box
            line(p.left, p.bottom - s, anchor.left + s, p.bottom)
            line(anchor.right - s, p.bottom - s, p.right, p.bottom)
            // the box's sides and bottom
            line(anchor.left, p.bottom - s, anchor.left + s, anchor.bottom)
            line(anchor.right - s, p.bottom - s, anchor.right, anchor.bottom)
            line(anchor.left, anchor.bottom - s, anchor.right, anchor.bottom)
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeables.forEach { pl ->
                val x = (anchor.center.x - pl.width / 2f).roundToInt()
                    .coerceIn(margin, max(margin, constraints.maxWidth - pl.width - margin))
                // overlap the box's top edge, so the bar's background hides it and the two join
                val y = (anchor.top + OUTLINE.toPx()).roundToInt() - pl.height
                val r = Rect(x.toFloat(), y.toFloat(), (x + pl.width).toFloat(), (y + pl.height).toFloat())
                if (r != placed) placed = r
                pl.place(x, y)
            }
        }
    }
}

/**
 * The inside of an option bar: the toolbar's look (its outline is drawn by [DockedPopup]).
 * Having a touch handler of its own keeps touches between its buttons from reaching the canvas
 * underneath; it consumes nothing, so the buttons still get their taps.
 */
@Composable
fun OptionBar(width: Dp, content: @Composable () -> Unit) {
    val colors = LightThemeTokens.colors
    Column(
        Modifier
            .width(width)
            .background(colors.background)
            .padding(horizontal = 0.3f.gridUnitsAsDp(), vertical = 0.1f.gridUnitsAsDp())
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    while (awaitPointerEvent().changes.any { it.pressed }) Unit
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

@Composable
fun OptionRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** A word button in an option bar, greyed out when it can't do anything. */
@Composable
fun OptionWord(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .height(OPTION_ROW.gridUnitsAsDp())
            .padding(horizontal = 0.2f.gridUnitsAsDp())
            .lightClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 0.6f.gridUnitsAsDp()),
        contentAlignment = Alignment.Center,
    ) {
        LightText(text, variant = LightTextVariant.Fine, lighten = !enabled, maxLines = 1)
    }
}

/**
 * A horizontal slider from [min] to [max], with [preview] drawn at its right (in a box
 * [previewWidth] wide) to show the size as it will look at the current zoom, or as a number.
 */
@Composable
fun SizeSlider(
    value: Float,
    min: Float,
    max: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    previewWidth: Dp = OPTION_ROW.gridUnitsAsDp(),
    preview: @Composable () -> Unit,
) {
    val ink = LightThemeTokens.colors.content
    val paper = LightThemeTokens.colors.background
    // the gesture below outlives recompositions, so it must always call the latest onChange
    val latestOnChange by rememberUpdatedState(onChange)
    Row(
        modifier.fillMaxWidth().height(OPTION_ROW.gridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(
            Modifier
                .weight(1f)
                .fillMaxSize()
                .pointerInput(min, max) {
                    fun setFrom(x: Float) {
                        val inset = 10.dp.toPx()
                        val f = ((x - inset) / (size.width - inset * 2)).coerceIn(0f, 1f)
                        latestOnChange(min + f * (max - min))
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        setFrom(down.position.x)
                        while (true) {
                            val event = awaitPointerEvent()
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) break
                            setFrom(c.position.x)
                            c.consume()
                        }
                    }
                },
        ) {
            val inset = 10.dp.toPx()
            val y = size.height / 2f
            drawLine(ink, Offset(inset, y), Offset(size.width - inset, y), strokeWidth = 1.dp.toPx())
            val f = ((value - min) / (max - min)).coerceIn(0f, 1f)
            val x = inset + f * (size.width - inset * 2)
            drawCircle(paper, 9.dp.toPx(), Offset(x, y))
            drawCircle(ink, 7.dp.toPx(), Offset(x, y))
        }
        Box(
            Modifier.size(previewWidth, OPTION_ROW.gridUnitsAsDp()).clipToBounds(),
            contentAlignment = Alignment.Center,
        ) { preview() }
    }
}

/** A dot [sizePx] across (an outline for the eraser), capped to the space it has. */
@Composable
fun DotPreview(sizePx: Float, hollow: Boolean = false) {
    val ink = LightThemeTokens.colors.content
    Canvas(Modifier.fillMaxSize()) {
        val r = (sizePx / 2f).coerceIn(1.dp.toPx(), size.minDimension / 2f - 1.dp.toPx())
        if (hollow) drawCircle(ink, r, center, style = DrawStroke(1.5.dp.toPx()))
        else drawCircle(ink, r, center)
    }
}

/** A text size as a whole number (canvas units), so sizes are easy to match across a canvas. */
@Composable
fun SizeNumber(size: Float) {
    LightText(size.roundToInt().toString(), variant = LightTextVariant.Fine, maxLines = 1)
}

/**
 * A size slider that snaps to [steps] (each size gets an equal share of it), with [preview] at
 * its right. [onStep] runs each time it lands on a different size (a haptic tick on the phone).
 */
@Composable
fun SteppedSizeSlider(
    size: Float,
    steps: SizeSteps,
    onChange: (Float) -> Unit,
    onStep: () -> Unit,
    previewWidth: Dp = OPTION_ROW.gridUnitsAsDp(),
    preview: @Composable () -> Unit,
) {
    SizeSlider(
        steps.position(size), 0f, steps.LAST,
        onChange = {
            val s = steps.at(it)
            if (s != size) {
                onStep()
                onChange(s)
            }
        },
        previewWidth = previewWidth,
        preview = preview,
    )
}

/** The text size control: snaps to [TextSizes.STOPS], with the size shown as a number. */
@Composable
fun TextSizeSlider(size: Float, onChange: (Float) -> Unit, onStep: () -> Unit) {
    SteppedSizeSlider(size, TextSizes, onChange, onStep, previewWidth = 2.6f.gridUnitsAsDp()) { SizeNumber(size) }
}

/** How wide the text bars (the text tool's, and the size bar while typing) are, in grid units. */
const val TEXT_BAR_WIDTH = 20f


/**
 * The selection menu (double-tap): Copy, Cut, Paste | Group, Ungroup, each greyed out when it
 * can't do anything. On a selection it sits just below the selection's frame, or above it when
 * there's no room below; opened on empty canvas (nothing selected), it sits under that spot.
 * Either way it's kept on the canvas.
 */
@Composable
fun SelectionMenu(vm: CanvasViewModel) {
    @Suppress("UNUSED_VARIABLE")
    val v = vm.version // follows the selection as it changes
    if (!vm.selectionMenu || vm.textEdit != null) return
    val target = vm.selectionScreenBounds() ?: vm.menuAt?.let { Rect(it, it) } ?: return
    val ink = LightThemeTokens.colors.content
    val gap = with(LocalDensity.current) { 14.dp.toPx() } // clear of the frame's handles
    val inset = with(LocalDensity.current) { 1.dp.toPx() } // the canvas sits inside its 1dp frame
    val hasSelection = vm.canCopy
    Layout(
        content = {
            Box(Modifier.border(OUTLINE, ink)) {
                OptionBar(OPTION_BUTTON.gridUnitsAsDp() * 5 + 0.6f.gridUnitsAsDp() + OUTLINE) {
                    OptionRow {
                        OptionButton(ToolIcons.Copy, active = false, enabled = hasSelection, onClick = vm::copy)
                        OptionButton(ToolIcons.Cut, active = false, enabled = hasSelection, onClick = vm::cut)
                        OptionButton(ToolIcons.Paste, active = false, enabled = vm.canPaste, onClick = vm::paste)
                        // sets the clipboard apart from grouping
                        Box(Modifier.width(OUTLINE).height(1.4f.gridUnitsAsDp()).background(ink))
                        OptionButton(ToolIcons.Group, active = false, enabled = vm.canGroup, onClick = vm::group)
                        OptionButton(ToolIcons.Ungroup, active = false, enabled = vm.canUngroup, onClick = vm::ungroup)
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val p = measurables.single().measure(loose)
        layout(constraints.maxWidth, constraints.maxHeight) {
            val w = constraints.maxWidth; val h = constraints.maxHeight
            val x = (inset + target.center.x - p.width / 2f).roundToInt().coerceIn(0, max(0, w - p.width))
            val below = inset + target.bottom + gap
            val above = inset + target.top - gap - p.height
            val y = when {
                below + p.height <= h -> below
                above >= 0f -> above
                else -> h - p.height.toFloat() // a tall selection: along the bottom of the canvas
            }.roundToInt()
            p.place(x, y)
        }
    }
}

/** The option bar for whichever [Popup] is open. */
@Composable
fun PopupContent(popup: Popup, vm: CanvasViewModel) {
    val button = OPTION_BUTTON.gridUnitsAsDp()
    val row = OPTION_ROW.gridUnitsAsDp()
    when (popup) {
        Popup.Text -> OptionBar(TEXT_BAR_WIDTH.gridUnitsAsDp()) {
            OptionRow {
                TextKind.entries.forEach { k ->
                    OptionButton(textIcon(k), vm.textKind == k) { vm.chooseTextKind(k) }
                }
            }
            TextSizeSlider(vm.textSize, vm::setText) { vm.haptic() }
        }

        Popup.Brush -> OptionBar(15f.gridUnitsAsDp()) {
            OptionRow {
                OptionButton(ToolIcons.Brush, !vm.erasing) { vm.useEraser(false) }
                OptionButton(ToolIcons.Eraser, vm.erasing) { vm.useEraser(true) }
            }
            SteppedSizeSlider(vm.brushSize, BrushSizes, vm::setBrush, { vm.haptic() }) {
                if (vm.erasing) DotPreview(vm.eraserRadius * 2f * vm.scale, hollow = true)
                else DotPreview(vm.brushSize * vm.scale)
            }
        }

        // top to bottom: the polygon's sides (only for polygons), outline/filled (box shapes),
        // the shapes, then the line thickness. Each row stays put as others come and go.
        Popup.Shape -> OptionBar((button * SHAPE_ORDER.size) + 1f.gridUnitsAsDp()) {
            val kind = vm.shapeKind
            if (kind == ShapeKind.Polygon) {
                OptionRow {
                    OptionWord("−", enabled = vm.polygonSides > Shape.MIN_SIDES) { vm.setSides(vm.polygonSides - 1) }
                    LightText("${vm.polygonSides} SIDES", variant = LightTextVariant.Fine, maxLines = 1)
                    OptionWord("+", enabled = vm.polygonSides < Shape.MAX_SIDES) { vm.setSides(vm.polygonSides + 1) }
                }
            }
            if (kind != ShapeKind.Line && kind != ShapeKind.Arrow) {
                OptionRow {
                    OptionButton(ToolIcons.Outline, !vm.shapeFilled) { vm.setFilled(false) }
                    OptionButton(ToolIcons.Filled, vm.shapeFilled) { vm.setFilled(true) }
                }
            }
            OptionRow {
                SHAPE_ORDER.forEach { k ->
                    OptionButton(shapeIcon(k, vm.shapeFilled), kind == k) { vm.setShape(k) }
                }
            }
            SteppedSizeSlider(vm.shapeWidth, LineSizes, vm::setLineWidth, { vm.haptic() }) {
                DotPreview(vm.shapeWidth * vm.scale)
            }
        }

        Popup.Marquee -> OptionBar(button * MarqueeKind.entries.size + 1f.gridUnitsAsDp()) {
            OptionRow {
                MarqueeKind.entries.forEach { kind ->
                    OptionButton(marqueeIcon(kind), vm.marqueeKind == kind) { vm.setMarquee(kind) }
                }
            }
        }
    }
}
