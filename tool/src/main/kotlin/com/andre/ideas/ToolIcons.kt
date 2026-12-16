package com.andre.ideas

import com.andre.ideas.model.MarqueeKind
import com.andre.ideas.model.TextKind
import com.andre.ideas.model.ShapeKind
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Line icons in the LightOS style, for the tools Light's icon set doesn't cover. */
object ToolIcons {
    private fun icon(name: String, block: PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        ).build()

    private fun filledIcon(name: String, block: PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
            fill = SolidColor(Color.White),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        ).build()

    val Undo = icon("undo") {
        moveTo(8.5f, 5f); lineTo(4f, 9.5f); lineTo(8.5f, 14f)
        moveTo(4f, 9.5f); lineTo(14f, 9.5f)
        arcToRelative(5f, 5f, 0f, false, true, 0f, 10f)
        lineTo(9f, 19.5f)
    }

    val Redo = icon("redo") {
        moveTo(15.5f, 5f); lineTo(20f, 9.5f); lineTo(15.5f, 14f)
        moveTo(20f, 9.5f); lineTo(10f, 9.5f)
        arcToRelative(5f, 5f, 0f, false, false, 0f, 10f)
        lineTo(15f, 19.5f)
    }

    /** A folder: a box with a tab on its top left. */
    val Folder = icon("folder") { folderOutline() }

    /** A canvas: a framed page with a scribble on it (the + menu's "New canvas"). */
    val Canvas = icon("canvas") {
        moveTo(4f, 4.5f); lineTo(20f, 4.5f); lineTo(20f, 19.5f); lineTo(4f, 19.5f); close()
        moveTo(7.5f, 14.5f)
        curveTo(9f, 9.5f, 10.5f, 9.5f, 11.5f, 12.5f)
        curveTo(12.5f, 15.5f, 14.5f, 15.5f, 16.5f, 10f)
    }

    private fun PathBuilder.folderOutline() {
        moveTo(3f, 5.5f); lineTo(9.2f, 5.5f); lineTo(11.2f, 7.8f); lineTo(21f, 7.8f)
        lineTo(21f, 18.8f); lineTo(3f, 18.8f); close()
    }

    val Select = icon("select") {
        moveTo(6f, 3f); lineTo(6f, 19f); lineTo(10.5f, 14.8f); lineTo(13.4f, 21f)
        lineTo(15.8f, 19.9f); lineTo(13f, 13.8f); lineTo(19f, 13.6f); close()
    }

    val Text = icon("text") {
        moveTo(5f, 6f); lineTo(5f, 4.5f); lineTo(19f, 4.5f); lineTo(19f, 6f)
        moveTo(12f, 4.5f); lineTo(12f, 19.5f)
        moveTo(9f, 19.5f); lineTo(15f, 19.5f)
    }

    /** A bulleted list: three dots, each with a line of text. */
    val Bullets = ImageVector.Builder("bulleted list", 24.dp, 24.dp, 24f, 24f)
        .path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
        ) {
            for (y in listOf(6f, 12f, 18f)) { moveTo(9.5f, y); lineTo(20f, y) }
        }
        .path(fill = SolidColor(Color.White)) {
            for (y in listOf(6f, 12f, 18f)) {
                moveTo(3.4f, y)
                arcToRelative(1.6f, 1.6f, 0f, true, true, 3.2f, 0f)
                arcToRelative(1.6f, 1.6f, 0f, true, true, -3.2f, 0f)
            }
        }
        .build()

    /** A checklist: a ticked (filled) box and an empty one, each with a line of text. */
    val Checklist = ImageVector.Builder("checklist", 24.dp, 24.dp, 24f, 24f)
        .path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            for (top in listOf(3.5f, 13.5f)) {
                moveTo(3.5f, top); lineTo(10.5f, top); lineTo(10.5f, top + 7f); lineTo(3.5f, top + 7f); close()
                moveTo(13.5f, top + 3.5f); lineTo(20.5f, top + 3.5f)
            }
        }
        .path(fill = SolidColor(Color.White)) {
            moveTo(5.6f, 5.6f); lineTo(8.4f, 5.6f); lineTo(8.4f, 8.4f); lineTo(5.6f, 8.4f); close()
        }
        .build()

    val Brush = icon("brush") {
        moveTo(4f, 20f); lineTo(5f, 15f); lineTo(15.5f, 4.5f); lineTo(19.5f, 8.5f); lineTo(9f, 19f); close()
        moveTo(13.5f, 6.5f); lineTo(17.5f, 10.5f)
    }

    val Eraser = icon("eraser") {
        moveTo(8f, 20f); lineTo(3.5f, 15.5f); lineTo(13.5f, 5.5f); lineTo(20f, 12f); lineTo(12f, 20f); close()
        moveTo(8.5f, 10.5f); lineTo(15f, 17f)
        moveTo(12f, 20f); lineTo(20.5f, 20f)
    }

    val Marquee = icon("marquee") {
        moveTo(4f, 7f); lineTo(4f, 4f); lineTo(7f, 4f)
        moveTo(10.5f, 4f); lineTo(13.5f, 4f)
        moveTo(17f, 4f); lineTo(20f, 4f); lineTo(20f, 7f)
        moveTo(20f, 10.5f); lineTo(20f, 13.5f)
        moveTo(20f, 17f); lineTo(20f, 20f); lineTo(17f, 20f)
        moveTo(13.5f, 20f); lineTo(10.5f, 20f)
        moveTo(7f, 20f); lineTo(4f, 20f); lineTo(4f, 17f)
        moveTo(4f, 13.5f); lineTo(4f, 10.5f)
    }

    /** A dashed circle: eight dashes around the same 8-unit radius as the square's corners. */
    val MarqueeOval = icon("marquee oval") {
        val r = 8f
        fun at(deg: Float) = (12f + r * cos(deg * PI.toFloat() / 180f)) to (12f + r * sin(deg * PI.toFloat() / 180f))
        for (k in 0 until 8) {
            val start = k * 45f - 13.5f
            val (x0, y0) = at(start)
            val (x1, y1) = at(start + 27f)
            moveTo(x0, y0)
            arcTo(r, r, 0f, false, true, x1, y1)
        }
    }

    /** Record an audio clip. */
    val Mic = icon("mic") {
        // the capsule
        moveTo(9f, 6.5f); arcToRelative(3f, 3f, 0f, false, true, 6f, 0f)
        lineTo(15f, 11.5f); arcToRelative(3f, 3f, 0f, false, true, -6f, 0f); close()
        // its holder, stand and foot
        moveTo(6f, 11f); arcToRelative(6f, 6f, 0f, false, false, 12f, 0f)
        moveTo(12f, 17f); lineTo(12f, 20.5f)
        moveTo(9f, 20.5f); lineTo(15f, 20.5f)
    }

    /** Stop recording: a solid square. */
    val Stop = filledIcon("stop") {
        moveTo(7f, 7f); lineTo(17f, 7f); lineTo(17f, 17f); lineTo(7f, 17f); close()
    }

    val Image = icon("image") {
        moveTo(3.5f, 5f); lineTo(20.5f, 5f); lineTo(20.5f, 19f); lineTo(3.5f, 19f); close()
        moveTo(3.5f, 16f); lineTo(9f, 10.5f); lineTo(13f, 14.5f); lineTo(15.5f, 12f); lineTo(20.5f, 17f)
        moveTo(14.5f, 8.5f)
        arcToRelative(1.5f, 1.5f, 0f, true, false, 3f, 0f)
        arcToRelative(1.5f, 1.5f, 0f, true, false, -3f, 0f)
    }

    /** The shape tool: a square behind a circle. */
    val Shapes = icon("shapes") {
        // the square's corner hides behind the circle
        moveTo(13.5f, 8.6f); lineTo(13.5f, 3.5f); lineTo(3.5f, 3.5f); lineTo(3.5f, 13.5f); lineTo(8.6f, 13.5f)
        moveTo(8.5f, 14.5f)
        arcToRelative(6f, 6f, 0f, true, true, 12f, 0f)
        arcToRelative(6f, 6f, 0f, true, true, -12f, 0f)
    }

    private val rectangle: PathBuilder.() -> Unit = {
        moveTo(4f, 6f); lineTo(20f, 6f); lineTo(20f, 18f); lineTo(4f, 18f); close()
    }
    val Rectangle = icon("rectangle", rectangle)
    val RectangleFilled = filledIcon("rectangle filled", rectangle)

    private val oval: PathBuilder.() -> Unit = {
        moveTo(4f, 12f)
        arcToRelative(8f, 8f, 0f, true, true, 16f, 0f)
        arcToRelative(8f, 8f, 0f, true, true, -16f, 0f)
    }
    val Oval = icon("circle", oval)
    val OvalFilled = filledIcon("circle filled", oval)

    val Line = icon("line") {
        moveTo(5f, 19f); lineTo(19f, 5f)
    }

    private val polygon: PathBuilder.() -> Unit = {
        val pts = com.andre.ideas.model.Shape.polygonPoints(com.andre.ideas.model.Box(4f, 4f, 20f, 19.5f), 5)
        moveTo(pts[0], pts[1])
        var i = 2
        while (i < pts.size) { lineTo(pts[i], pts[i + 1]); i += 2 }
        close()
    }
    val Polygon = icon("polygon", polygon)
    val PolygonFilled = filledIcon("polygon filled", polygon)

    /**
     * The freeform polygon: the polygon lasso's icon (same uneven shape and pointer) drawn with a
     * solid line instead of dashes; solid all over when filled.
     */
    private val lassoCorners = listOf(4f to 10f, 10f to 4f, 19.5f to 6.5f, 16f to 14f, 6.5f to 17.5f)
    private val freeform: PathBuilder.() -> Unit = {
        moveTo(lassoCorners[0].first, lassoCorners[0].second)
        lassoCorners.drop(1).forEach { (x, y) -> lineTo(x, y) }
        close()
    }

    /** A small pointer whose tip is on the lasso shape's corner at (16, 14). */
    private val pointer: PathBuilder.() -> Unit = {
        moveTo(16f, 14f); lineTo(16f, 21.5f); lineTo(17.9f, 19.7f); lineTo(19.4f, 22.8f)
        lineTo(20.8f, 22.1f); lineTo(19.3f, 19.1f); lineTo(21.8f, 18.9f); close()
    }

    private fun ImageVector.Builder.pointerPath() = path(
        fill = SolidColor(Color.White),
        stroke = SolidColor(Color.White),
        strokeLineWidth = 0.8f,
        strokeLineJoin = StrokeJoin.Round,
        pathBuilder = pointer,
    )

    val Freeform = ImageVector.Builder("freeform polygon", 24.dp, 24.dp, 24f, 24f)
        .path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = freeform,
        )
        .pointerPath()
        .build()
    val FreeformFilled = ImageVector.Builder("freeform polygon filled", 24.dp, 24.dp, 24f, 24f)
        .path(
            fill = SolidColor(Color.White),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = freeform,
        )
        .pointerPath()
        .build()

    val Arrow = icon("arrow") {
        moveTo(4f, 19f)
        curveTo(5f, 11f, 11f, 6.5f, 18.5f, 6.5f)
        moveTo(14.5f, 3f); lineTo(19f, 6.5f); lineTo(14.5f, 10f)
    }

    val Outline = icon("outline") {
        moveTo(5f, 5f); lineTo(19f, 5f); lineTo(19f, 19f); lineTo(5f, 19f); close()
    }

    val Filled = filledIcon("filled") {
        moveTo(5f, 5f); lineTo(19f, 5f); lineTo(19f, 19f); lineTo(5f, 19f); close()
    }

    /**
     * Polygon lasso: an uneven five-cornered shape in dashes the same length as the marquee
     * icons', with a small pointer on one corner to show its corners are placed by tapping.
     */
    val Lasso = ImageVector.Builder("polygon lasso", 24.dp, 24.dp, 24f, 24f)
        .path(
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.6f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            dashedLoop(lassoCorners, dash = 3f, gap = 3f)
        }
        .pointerPath()
        .build()

    /** Dashes all the way round the closed shape through [points], turning its corners. */
    private fun PathBuilder.dashedLoop(points: List<Pair<Float, Float>>, dash: Float, gap: Float) {
        val loop = points + points.first()
        var on = true
        var left = dash
        var drawing = false
        for (i in 0 until loop.size - 1) {
            val (ax, ay) = loop[i]
            val (bx, by) = loop[i + 1]
            val len = kotlin.math.hypot(bx - ax, by - ay)
            var pos = 0f
            while (pos < len) {
                val step = kotlin.math.min(left, len - pos)
                if (on) {
                    if (!drawing) {
                        moveTo(ax + (bx - ax) * pos / len, ay + (by - ay) * pos / len)
                        drawing = true
                    }
                    lineTo(ax + (bx - ax) * (pos + step) / len, ay + (by - ay) * (pos + step) / len)
                }
                pos += step
                left -= step
                if (left <= 0.0001f) {
                    on = !on
                    left = if (on) dash else gap
                    drawing = false
                }
            }
        }
    }

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcToRelative(r, r, 0f, true, true, r * 2f, 0f)
        arcToRelative(r, r, 0f, true, true, -r * 2f, 0f)
    }

    /** Copy: two sheets, the one behind showing only where the front one doesn't cover it. */
    val Copy = icon("copy") {
        moveTo(14.5f, 6.5f); lineTo(14.5f, 3.5f); lineTo(3.5f, 3.5f); lineTo(3.5f, 14.5f); lineTo(6.5f, 14.5f)
        moveTo(9.5f, 9.5f); lineTo(20.5f, 9.5f); lineTo(20.5f, 20.5f); lineTo(9.5f, 20.5f); close()
    }

    /** Cut: scissors, handles down. */
    val Cut = icon("cut") {
        circle(6.8f, 17.5f, 2.9f)
        circle(17.2f, 17.5f, 2.9f)
        moveTo(8.7f, 15.3f); lineTo(16.8f, 3.5f)
        moveTo(15.3f, 15.3f); lineTo(7.2f, 3.5f)
    }

    /** Paste: a clipboard. */
    val Paste = icon("paste") {
        moveTo(8.5f, 5f); lineTo(5f, 5f); lineTo(5f, 21f); lineTo(19f, 21f); lineTo(19f, 5f); lineTo(15.5f, 5f)
        moveTo(9f, 3f); lineTo(15f, 3f); lineTo(15f, 7f); lineTo(9f, 7f); close()
        moveTo(8.5f, 12f); lineTo(15.5f, 12f)
        moveTo(8.5f, 16f); lineTo(13.5f, 16f)
    }

    /** Group: a square and a circle held together in one frame. */
    val Group = icon("group") {
        moveTo(3f, 3f); lineTo(21f, 3f); lineTo(21f, 21f); lineTo(3f, 21f); close()
        moveTo(6.5f, 6.5f); lineTo(12f, 6.5f); lineTo(12f, 12f); lineTo(6.5f, 12f); close()
        circle(15.3f, 15.3f, 2.9f)
    }

    /** Ungroup: the same square and circle, loose and apart. */
    val Ungroup = icon("ungroup") {
        moveTo(3f, 3f); lineTo(10.5f, 3f); lineTo(10.5f, 10.5f); lineTo(3f, 10.5f); close()
        circle(17f, 17f, 3.8f)
    }

    /** Show everything: a viewfinder with a dot in the middle. */
    val Fit = icon("show all") {
        moveTo(4f, 9f); lineTo(4f, 4f); lineTo(9f, 4f)
        moveTo(15f, 4f); lineTo(20f, 4f); lineTo(20f, 9f)
        moveTo(20f, 15f); lineTo(20f, 20f); lineTo(15f, 20f)
        moveTo(9f, 20f); lineTo(4f, 20f); lineTo(4f, 15f)
        moveTo(10.5f, 12f)
        arcToRelative(1.5f, 1.5f, 0f, true, true, 3f, 0f)
        arcToRelative(1.5f, 1.5f, 0f, true, true, -3f, 0f)
    }
}

@Composable
fun ToolIcon(icon: ImageVector, tint: Color, modifier: Modifier = Modifier) {
    Icon(painter = rememberVectorPainter(icon), contentDescription = icon.name, tint = tint, modifier = modifier)
}

/** The icon for [kind], solid when [filled] (lines and arrows have nothing to fill). */
fun shapeIcon(kind: ShapeKind, filled: Boolean) = when (kind) {
    ShapeKind.Rectangle -> if (filled) ToolIcons.RectangleFilled else ToolIcons.Rectangle
    ShapeKind.Oval -> if (filled) ToolIcons.OvalFilled else ToolIcons.Oval
    ShapeKind.Line -> ToolIcons.Line
    ShapeKind.Polygon -> if (filled) ToolIcons.PolygonFilled else ToolIcons.Polygon
    ShapeKind.Arrow -> ToolIcons.Arrow
    ShapeKind.Freeform -> if (filled) ToolIcons.FreeformFilled else ToolIcons.Freeform
}

fun textIcon(kind: TextKind) = when (kind) {
    TextKind.Text -> ToolIcons.Text
    TextKind.Bullets -> ToolIcons.Bullets
    TextKind.Checklist -> ToolIcons.Checklist
}

fun marqueeIcon(kind: MarqueeKind) = when (kind) {
    MarqueeKind.Rectangle -> ToolIcons.Marquee
    MarqueeKind.Oval -> ToolIcons.MarqueeOval
    MarqueeKind.Lasso -> ToolIcons.Lasso
}
