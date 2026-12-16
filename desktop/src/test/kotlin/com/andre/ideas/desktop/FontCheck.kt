package com.andre.ideas.desktop

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.use
import androidx.compose.ui.text.platform.SystemFont
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlin.math.sqrt

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
/** How wide the phone's text (Akkurat, measured on the phone) comes out in each desktop font. */
fun main() {
    val samples = listOf(
        "Text test." to (81.3f to 366.7f), "Bugs" to (108.6f to 260.9f), "Ideas" to (108.6f to 282.9f),
        "-Mic dictation" to (45.5f to 295.6f), "-Lists? Tables?" to (47.9f to 326.8f),
        "Todo List" to (105.4f to 449.6f), "Answers" to (105.7f to 428.6f), "Journal" to (106.4f to 378.5f),
        "-Todo list (shared)" to (44f to 364.4f), "-3D garden of house plants" to (44f to 555.4f),
        "Plant Tracker" to (96.5f to 601.6f), "Scanner" to (97.6f to 382.8f),
    )
    var m: TextMeasurer? = null
    androidx.compose.ui.ImageComposeScene(10, 10, Density(1f)) { m = androidx.compose.ui.text.rememberTextMeasurer() }.use { it.render() }
    measureAll(samples, m!!)
    System.exit(0)
}

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private fun measureAll(samples: List<Pair<String, Pair<Float, Float>>>, m: TextMeasurer) {
    val fonts = listOf("(SansSerif)", "Arial", "Segoe UI", "Helvetica", "Verdana", "Tahoma", "Calibri", "Trebuchet MS", "Segoe UI Variable Text", "Aptos", "Bahnschrift", "Inter", "Roboto", "Open Sans", "Gill Sans MT", "Franklin Gothic Book", "Corbel", "Candara", "Selawik")
    for (name in fonts) {
        val family = if (name == "(SansSerif)") FontFamily.SansSerif else FontFamily(SystemFont(name))
        val ratios = samples.map { (text, sw) ->
            val (size, phoneW) = sw
            val r = m.measure(text, TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = 1.25.em))
            (phoneW - size * 0.1f) / r.size.width
        }
        val mean = ratios.average()
        val sd = sqrt(ratios.map { (it - mean) * (it - mean) }.average())
        println("%-24s phone/desk mean %.3f  spread %.3f  min %.3f max %.3f".format(name, mean, sd, ratios.min(), ratios.max()))
    }
}
