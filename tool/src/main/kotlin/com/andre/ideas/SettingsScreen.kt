package com.andre.ideas

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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

    override fun willShow() = PhoneSync.start(lightContext.filesDir)

    override fun onAppPause() = PhoneSync.stop()

    @Composable
    override fun Content() {
        var settings by remember { mutableStateOf(AppSettings.load(lightContext.filesDir)) }
        val files = lightContext.filesDir
        val status by PhoneSync.status.collectAsState()
        var paired by remember { mutableStateOf(PhoneSync.pairing(files) != null) }
        var confirmUnpair by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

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
                // live sync with the user's own server: off until paired
                val syncLabel = when {
                    !paired -> "Sync"
                    else -> "Sync: " + when (status) {
                        SyncStatus.Online -> "on"
                        SyncStatus.Connecting -> "connecting"
                        SyncStatus.Offline -> "offline"
                        SyncStatus.Unpaired -> "unpaired by the server"
                        SyncStatus.Off -> "paused"
                    }
                }
                val syncAction = when {
                    !paired -> "Pair"
                    confirmUnpair -> "Tap to unpair"
                    else -> "Unpair"
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .lightClickable {
                            when {
                                !paired -> navigateTo(::PairScreen) { ok -> paired = ok || PhoneSync.pairing(files) != null }
                                !confirmUnpair -> confirmUnpair = true
                                else -> scope.launch {
                                    PhoneSync.unpair(files)
                                    paired = false
                                    confirmUnpair = false
                                }
                            }
                        }
                        .padding(horizontal = 1.5f.gridUnitsAsDp(), vertical = 1f.gridUnitsAsDp()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LightText(syncLabel, LightTextVariant.Copy, modifier = Modifier.weight(1f))
                    LightText(syncAction, LightTextVariant.Fine)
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

const val PRIVACY_NOTE = "Your canvases stay on this phone, and nothing is tracked or collected. " +
    "Bright Ideas uses the internet only if you pair it with your own Bright Ideas sync server: " +
    "then your canvases, pictures and voice clips are also kept there, to keep your devices in " +
    "step. Sync is off until you pair."
