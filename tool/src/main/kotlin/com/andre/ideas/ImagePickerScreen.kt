package com.andre.ideas

import android.Manifest
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.LightMedia
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.asKotlinResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shows the phone's photos; tapping one returns it to the canvas. */
class ImagePickerScreen(sealedActivity: SealedLightActivity) :
    SimpleLightScreen<LightMedia.Item.Image>(sealedActivity) {

    private var shown by mutableIntStateOf(0)

    override fun willShow() {
        shown++ // re-check permission after returning from the system prompt
    }

    @Composable
    override fun Content() {
        var images by remember { mutableStateOf<List<LightMedia.Item.Image>?>(null) }
        var denied by remember { mutableStateOf(false) }
        val launcher = rememberPermissionRequestLauncher(Manifest.permission.READ_MEDIA_IMAGES)

        LaunchedEffect(shown) {
            val granted = checkPermission(Manifest.permission.READ_MEDIA_IMAGES).asKotlinResult
                .map { it.permissionResult == LightServiceMethod.GetPermission.Result.Granted }
                .getOrDefault(false)
            if (!granted) {
                if (!denied) launcher?.launch()
                denied = true
                return@LaunchedEffect
            }
            denied = false
            images = withContext(Dispatchers.IO) { lightContext.media.loadImages(limit = 300).items }
        }

        LightTheme(colors = appColors()) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Add a photo"),
                    modifier = Modifier.padding(bottom = 0.5f.gridUnitsAsDp()),
                )
                val list = images
                when {
                    list == null && denied -> Message(
                        "Bright Ideas needs access to your photos to add one.\n\nTap here to allow it.",
                        Modifier.lightClickable { launcher?.launch() },
                    )
                    list == null -> Unit
                    list.isEmpty() -> Message("No photos on this phone yet.")
                    else -> LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxSize().padding(horizontal = 0.5f.gridUnitsAsDp()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(list, key = { it.id }) { item -> Thumb(item) }
                    }
                }
            }
        }
    }

    @Composable
    private fun Message(text: String, modifier: Modifier = Modifier) {
        Box(Modifier.fillMaxSize().padding(2f.gridUnitsAsDp()), contentAlignment = Alignment.Center) {
            LightText(text, LightTextVariant.Copy, align = TextAlign.Center, modifier = modifier)
        }
    }

    @Composable
    private fun Thumb(item: LightMedia.Item.Image) {
        val bitmap by produceState<ImageBitmap?>(null, item) {
            value = lightContext.media.readItem(item) { input ->
                val bytes = input.readBytes()
                CanvasStore.decodeSampled(bytes, 300)
                    ?.let { CanvasStore.rotateForExif(it, bytes) }
                    ?.asImageBitmap()
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .border(1.dp, LightThemeTokens.colors.contentSecondary)
                .lightClickable { goBack(item) },
        ) {
            bitmap?.let {
                Image(it, contentDescription = item.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
    }
}
