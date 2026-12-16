package com.andre.ideas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.thelightphone.sdk.ui.LightColors
import com.thelightphone.sdk.ui.LightThemeController
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The tool's colours: white on black, or black on white with "Invert colours" on in Settings.
 * (Light's SDK doesn't pass on the phone's own colour setting, and Android's light/dark mode
 * didn't follow it either, so it's a setting of our own.)
 */
@Composable
fun appColors(): LightColors {
    val colors by LightThemeController.colors.collectAsState()
    return colors
}

/** The tool's settings, in `files/settings.json`. Tiny, so it's read straight away at start. */
@Serializable
data class AppSettings(val invertColors: Boolean = false) {
    fun apply() {
        if (invertColors) LightThemeController.setLightTheme() else LightThemeController.setDarkTheme()
    }

    fun save(filesDir: File) {
        runCatching { File(filesDir, FILE).writeText(json.encodeToString(serializer(), this)) }
    }

    companion object {
        private const val FILE = "settings.json"
        private val json = Json { ignoreUnknownKeys = true }

        fun load(filesDir: File): AppSettings =
            runCatching { json.decodeFromString<AppSettings>(File(filesDir, FILE).readText()) }.getOrNull() ?: AppSettings()
    }
}
