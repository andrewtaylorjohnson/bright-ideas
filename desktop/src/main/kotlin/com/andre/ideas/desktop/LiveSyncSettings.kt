package com.andre.ideas.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.launch

/** Settings → Live sync: pair this computer with the sync server, and show a code that pairs the phone. */
@Composable
fun LiveSyncSettings(live: DesktopSync, colors: AppColors) {
    val scope = rememberCoroutineScope()
    val status by live.status.collectAsState()
    var paired by remember { mutableStateOf(live.pairing) }
    var message by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf<PairingCode?>(null) }
    var confirmUnpair by remember { mutableStateOf(false) }
    val url = rememberTextFieldState(paired?.url ?: "http://127.0.0.1:8787")
    val secret = rememberTextFieldState()

    Label("Live sync", colors.ink, Type.body)
    val p = paired
    if (p == null) {
        Label(
            "Keeps this computer and your phones in step over the internet, through your own " +
                "Bright Ideas server. Type its address and its setup secret (the first device) or a 6-digit " +
                "code from a device that's already paired.",
            colors.dim, Type.detail,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsField(url, colors, 300.dp, "server address")
            SettingsField(secret, colors, 200.dp, "secret or code")
            TextButton("Pair", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) {
                message = "Pairing…"
                scope.launch {
                    val why = live.pair(url.text.toString().trim(), secret.text.toString())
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
            SyncStatus.Unpaired -> "this computer was unpaired on the server"
            SyncStatus.Off -> "paused"
        }
        Label("Paired with ${p.url}: $state.", colors.dim, Type.detail)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton("Pair a phone", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) {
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
                    message = "Unpaired. Your canvases stay on this computer."
                }
            }
        }
        code?.let { c ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                QrCode(SyncClient.qrText(c), Modifier.size(180.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Label("On the Light Phone: Bright Ideas → gear → Sync → Pair, and scan this.", colors.dim, Type.detail)
                    Label("Or on another computer or iPhone, type the code ${c.code}.", colors.dim, Type.detail)
                    Label("It works for 5 minutes, once.", colors.dim, Type.detail)
                }
            }
        }
    }
    message?.let { Label(it, colors.dim, Type.detail) }
}

/** A QR code, black on white with a quiet margin whatever the colours (so phones can read it). */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
    }
    Canvas(modifier.background(Color.White).padding(12.dp)) {
        val cell = minOf(size.width, size.height) / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
