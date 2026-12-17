package com.andre.ideas.web

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.andre.ideas.PairingCode
import com.andre.ideas.SyncClient
import com.andre.ideas.SyncStatus
import kotlinx.coroutines.launch
import qrcode.QRCode

/** Colours, keeping canvases in this browser, and live sync. */
@Composable
fun SettingsScreen(live: WebSync, colors: AppColors, settings: WebSettings, onChange: (WebSettings) -> Unit, onBack: () -> Unit) {
    var keepChanged by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(colors.paper)) {
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp)) {
            IconButton(AppIcons.Back, colors, modifier = Modifier.align(Alignment.CenterStart)) { onBack() }
            Label("Settings", colors.ink, Type.title, Modifier.align(Alignment.Center))
        }
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Invert colors", colors.ink, Type.body, Modifier.weight(1f))
                TextButton(if (settings.invertColors) "On" else "Off", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) {
                    onChange(settings.copy(invertColors = !settings.invertColors))
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Keep canvases on this computer", colors.ink, Type.body, Modifier.weight(1f))
                TextButton(if (settings.keepCanvases) "On" else "Off", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) {
                    onChange(settings.copy(keepCanvases = !settings.keepCanvases))
                    keepChanged = true
                }
            }
            Label(
                if (settings.keepCanvases) {
                    "Your canvases (and this browser's pairing) are kept in this browser, so they open offline and " +
                        "load quickly. Turn this off on a computer that isn't yours."
                } else {
                    "Nothing is kept in this browser: canvases come from your other devices each time, and are " +
                        "gone (with the pairing) when you close the tab."
                },
                colors.dim, Type.detail,
            )
            if (keepChanged) Label("Reload the page for this to take effect.", colors.ink, Type.detail)
            Spacer(Modifier.height(16.dp))
            LiveSyncSettings(live, colors)
            Spacer(Modifier.height(16.dp))
            Label("Shortcuts", colors.ink, Type.body)
            Label(
                "N new canvas (on the list) · V select · T text · B brush · E eraser · S shapes · M marquee · I picture · R record · " +
                    "Ctrl+Z / Ctrl+Y undo, redo · Delete removes the selection · Ctrl+D duplicate · Ctrl+] / Ctrl+[ front, back · " +
                    "Ctrl+C / Ctrl+X / Ctrl+V copy, cut, paste (also a picture) · Ctrl+G / Ctrl+Shift+G group, ungroup · " +
                    "Scroll to zoom · right- or middle-drag to pan · Ctrl+A select all · Ctrl+0 show all · Esc finish typing or deselect",
                colors.dim, Type.detail,
            )
        }
    }
}

/** Pair this browser with the sync server, and show a code that pairs the phone. */
@Composable
private fun LiveSyncSettings(live: WebSync, colors: AppColors) {
    val scope = rememberCoroutineScope()
    val status by live.status.collectAsState()
    var paired by remember { mutableStateOf(live.pairing) }
    var message by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf<PairingCode?>(null) }
    var confirmUnpair by remember { mutableStateOf(false) }
    val secret = rememberTextFieldState()

    Label("Live sync", colors.ink, Type.body)
    val p = paired
    if (p == null) {
        Label(
            "Keeps this browser and your phones in step. Type a 6-digit code from a device that's already " +
                "paired (its Settings → Pair a device), or the server's setup secret if this is the first one.",
            colors.dim, Type.detail,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsField(secret, colors, 260.dp, "code or secret")
            TextButton("Pair", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) {
                message = "Pairing…"
                scope.launch {
                    val why = live.pair(secret.text.toString())
                    paired = live.pairing
                    message = why ?: "Paired."
                }
            }
        }
    } else {
        val state = when (status) {
            SyncStatus.Online -> "on"
            SyncStatus.Connecting -> "connecting…"
            SyncStatus.Offline -> "offline (your edits are kept and sent when it reconnects)"
            SyncStatus.Unpaired -> "this browser was unpaired on the server"
            SyncStatus.Off -> "paused"
        }
        Label("Sync is $state.", colors.dim, Type.detail)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton("Pair a device", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) {
                scope.launch {
                    code = live.newCode()
                    message = if (code == null) "Couldn't get a code from the server." else null
                }
            }
            TextButton(if (confirmUnpair) "Click again to unpair" else "Unpair", colors, plain = true) {
                if (!confirmUnpair) confirmUnpair = true
                else {
                    live.unpair()
                    paired = null
                    code = null
                    confirmUnpair = false
                    message = "Unpaired. Canvases already here stay until you delete them."
                }
            }
        }
        code?.let { c ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                QrCode(SyncClient.qrText(c), Modifier.size(180.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("On the Light Phone: Bright Ideas → gear → Sync → Pair, and scan this.", colors.dim, Type.detail)
                    Label("In another browser, type the code ${c.code} in its Settings.", colors.dim, Type.detail)
                    Label("It works once, for 5 minutes.", colors.dim, Type.detail)
                }
            }
        }
    }
    message?.let { Label(it, colors.dim, Type.detail) }
}

/** A QR code, black on white with a quiet margin whatever the colours (so phones can read it). */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val squares = remember(text) { QRCode.ofSquares().build(text).rawData }
    Canvas(modifier.background(Color.White).padding(12.dp)) {
        val n = squares.size
        val cell = minOf(size.width, size.height) / n
        for (y in 0 until n) for (x in 0 until n) {
            if (squares[y][x].dark) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
