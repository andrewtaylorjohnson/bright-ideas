package com.andre.ideas

import com.thelightphone.sdk.EntryPoint
import com.thelightphone.sdk.LightEntryPoint
import com.thelightphone.toolmanager.ClientLeafNode
import com.thelightphone.toolmanager.ClientToolManifest
import com.thelightphone.toolmanager.FileBrowserSpec

/**
 * Makes the canvases reachable through LightOS's Tool Manager (over USB only), which is how the
 * Bright Ideas desktop app syncs them. Light's cloud backups stay off for them: backups flatten
 * folders, and every canvas has a file called canvas.json.
 */
@EntryPoint
object ToolEntryPoint : LightEntryPoint {
    override fun getToolManagerManifest() = ClientToolManifest(
        title = "Bright Ideas",
        roots = listOf(
            ClientLeafNode(
                FileBrowserSpec(
                    label = "Canvases",
                    path = "canvases",
                    headerText = "One folder per canvas. The Bright Ideas desktop app syncs these; " +
                        "editing them by hand can lose work.",
                ),
            ),
        ),
    )

    /** Tool Manager wrote or deleted files: tell the open screens to reload. */
    override suspend fun onToolManagerDataUpdate() {
        super.onToolManagerDataUpdate()
        CanvasStore.changedElsewhere.value = System.currentTimeMillis()
    }
}
