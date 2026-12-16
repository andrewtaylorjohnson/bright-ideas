package com.andre.ideas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

/** The tool's settings, opened from the gear on the list of canvases. */
class SettingsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        var settings by remember { mutableStateOf(AppSettings.load(lightContext.filesDir)) }

        fun change(new: AppSettings) {
            settings = new
            new.save(lightContext.filesDir)
            new.apply()
        }

        LightTheme(colors = appColors()) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Settings"),
                    modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .lightClickable { change(settings.copy(invertColors = !settings.invertColors)) }
                        .padding(horizontal = 1.5f.gridUnitsAsDp(), vertical = 1f.gridUnitsAsDp()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LightText("Invert colors", LightTextVariant.Copy, modifier = Modifier.weight(1f))
                    LightIcon(
                        if (settings.invertColors) LightIcons.TOGGLE_STATE_ON else LightIcons.TOGGLE_STATE_OFF,
                        size = 2.5f,
                    )
                }
                // what happens to the user's data (Light's guidelines ask tools to say so)
                LightText(
                    PRIVACY_NOTE,
                    LightTextVariant.Fine,
                    modifier = Modifier.padding(horizontal = 1.5f.gridUnitsAsDp(), vertical = 2f.gridUnitsAsDp()),
                )
            }
        }
    }
}

const val PRIVACY_NOTE = "Your canvases stay on this phone. Bright Ideas has no internet access, " +
    "and nothing is tracked or collected. Canvases leave the phone only if you sync them with " +
    "the Bright Ideas desktop app over USB."
