package com.andre.ideas.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andre.ideas.ToolIcon
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** The two colours, like LightOS: white on black, or black on white when inverted. */
@Immutable
data class AppColors(val ink: Color, val paper: Color) {
    val dim get() = ink.copy(alpha = 0.55f)

    companion object {
        fun of(inverted: Boolean) = if (inverted) AppColors(Color.Black, Color.White) else AppColors(Color.White, Color.Black)
    }
}

@Serializable
data class DesktopSettings(val invertColors: Boolean = false) {
    fun save() {
        runCatching { file.parentFile.mkdirs(); file.writeText(json.encodeToString(serializer(), this)) }
    }

    companion object {
        private val file = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "Bright Ideas/settings.json")
        private val json = Json { ignoreUnknownKeys = true }
        fun load(): DesktopSettings = runCatching { json.decodeFromString<DesktopSettings>(file.readText()) }.getOrNull() ?: DesktopSettings()
    }
}

/** Text sizes, LightOS-like but smaller for a computer screen. */
object Type {
    val title = 22.sp
    val body = 17.sp
    val button = 14.sp
    val detail = 13.sp
}

@Composable
fun Label(
    text: String,
    color: Color,
    size: TextUnit = Type.body,
    modifier: Modifier = Modifier,
    weight: FontWeight = FontWeight.Normal,
    spacing: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
) {
    BasicText(
        text,
        modifier,
        style = TextStyle(color = color, fontSize = size, fontFamily = CanvasFont, fontWeight = weight, letterSpacing = spacing),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * A clickable word in capitals, like LightOS's bar buttons. [plain] writes it as given ("Select",
 * not "SELECT") a size smaller, as the phone's list does (the list's, dialogs' and settings'
 * buttons; option choices stay in capitals).
 */
@Composable
fun TextButton(
    text: String,
    colors: AppColors,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    plain: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clickable(enabled = enabled, interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .padding(horizontal = if (plain) 8.dp else 10.dp, vertical = if (plain) 5.dp else 8.dp),
    ) {
        val color = if (enabled) colors.ink else colors.dim
        if (plain) Label(text, color, Type.detail, spacing = 0.3.sp)
        else Label(text.uppercase(), color, Type.button, weight = FontWeight.Medium, spacing = 1.5.sp)
    }
}

/** An icon button. [boxed] draws the square outline that marks the active tool. */
@Composable
fun IconButton(
    icon: ImageVector,
    colors: AppColors,
    size: Dp = 40.dp,
    iconSize: Dp = 24.dp,
    boxed: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(size)
            .clickable(enabled = enabled, interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default),
        contentAlignment = Alignment.Center,
    ) {
        if (boxed) Box(Modifier.size(size - 4.dp).border(1.dp, colors.ink))
        ToolIcon(icon, if (enabled) colors.ink else colors.dim, Modifier.size(iconSize))
    }
}

/** A thin slider: a line with a round knob. Click or drag along it. */
@Composable
fun Slider(value: Float, range: ClosedFloatingPointRange<Float>, colors: AppColors, width: Dp = 180.dp, onChange: (Float) -> Unit) {
    fun at(x: Float, w: Float) = (range.start + (x / w).coerceIn(0f, 1f) * (range.endInclusive - range.start)).roundToInt().toFloat()
    Canvas(
        Modifier
            .width(width)
            .height(28.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(range) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        val c = e.changes.first()
                        if (c.pressed) {
                            onChange(at(c.position.x, size.width.toFloat()))
                            c.consume()
                        }
                    }
                }
            },
    ) {
        val y = size.height / 2f
        drawLine(colors.ink, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        val f = (value - range.start) / (range.endInclusive - range.start)
        val r = 6.dp.toPx()
        val x = r + f * (size.width - r * 2)
        drawCircle(colors.paper, r, Offset(x, y))
        drawCircle(colors.ink, r, Offset(x, y), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
    }
}

/** "Dec 8, 3:42 PM", with the year when it isn't this year (as on the phone). */
fun formatDate(millis: Long): String {
    val then = Calendar.getInstance().apply { timeInMillis = millis }
    val now = Calendar.getInstance()
    val pattern = if (then.get(Calendar.YEAR) == now.get(Calendar.YEAR)) "MMM d, h:mm a" else "MMM d, yyyy, h:mm a"
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
}

/** Line icons for what LightOS's own icon set covers on the phone. */
object AppIcons {
    private fun icon(name: String, block: PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        ).build()

    val Back = icon("back") {
        moveTo(14.5f, 5f); lineTo(7.5f, 12f); lineTo(14.5f, 19f)
    }
    val Trash = icon("trash") {
        moveTo(4.5f, 6.5f); lineTo(19.5f, 6.5f)
        moveTo(9.5f, 6.5f); lineTo(9.5f, 4f); lineTo(14.5f, 4f); lineTo(14.5f, 6.5f)
        moveTo(6.5f, 6.5f); lineTo(7.5f, 20f); lineTo(16.5f, 20f); lineTo(17.5f, 6.5f)
        moveTo(10.5f, 10f); lineTo(10.5f, 16.5f)
        moveTo(13.5f, 10f); lineTo(13.5f, 16.5f)
    }
    val Add = icon("new canvas") {
        moveTo(12f, 5f); lineTo(12f, 19f)
        moveTo(5f, 12f); lineTo(19f, 12f)
    }
    val Settings = icon("settings") {
        // a gear: a ring with eight short teeth
        for (k in 0 until 8) {
            val a = k * Math.PI / 4
            val c = kotlin.math.cos(a).toFloat(); val s = kotlin.math.sin(a).toFloat()
            moveTo(12f + c * 6.5f, 12f + s * 6.5f); lineTo(12f + c * 8.5f, 12f + s * 8.5f)
        }
        moveTo(12f, 5.5f)
        arcToRelative(6.5f, 6.5f, 0f, true, true, 0f, 13f)
        arcToRelative(6.5f, 6.5f, 0f, true, true, 0f, -13f)
        moveTo(12f, 9.5f)
        arcToRelative(2.5f, 2.5f, 0f, true, true, 0f, 5f)
        arcToRelative(2.5f, 2.5f, 0f, true, true, 0f, -5f)
    }
    val Unchecked = icon("not ticked") {
        moveTo(5f, 5f); lineTo(19f, 5f); lineTo(19f, 19f); lineTo(5f, 19f); close()
    }
    val Checked = icon("ticked") {
        moveTo(5f, 5f); lineTo(19f, 5f); lineTo(19f, 19f); lineTo(5f, 19f); close()
        moveTo(8.5f, 12f); lineTo(11f, 14.5f); lineTo(15.5f, 9.5f)
    }
}
