package com.andre.ideas

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewModelScope
import com.andre.ideas.model.CanvasMeta
import com.andre.ideas.model.Folder
import com.andre.ideas.model.Folders
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

class CanvasListViewModel(private val store: CanvasStore) : LightViewModel<Unit>() {
    val canvases = MutableStateFlow<List<CanvasMeta>?>(null)
    val folders = MutableStateFlow<List<Folder>>(emptyList())

    /** The folder being shown (null: the main list). */
    val current = MutableStateFlow<String?>(null)
    val selecting = MutableStateFlow(false)
    val selected = MutableStateFlow<Set<String>>(emptySet())
    val selectedFolders = MutableStateFlow<Set<String>>(emptySet())
    val confirmingDelete = MutableStateFlow(false)

    /** The + button's menu (New canvas / New folder) is open. */
    val addMenu = MutableStateFlow(false)

    /** Picking where the selected canvases and folders go. */
    val moving = MutableStateFlow(false)
    /** The folder the move started from, to go back to if it's cancelled. */
    private var moveFrom: String? = null

    init {
        // the desktop app synced: show what it changed
        viewModelScope.launch { CanvasStore.changedElsewhere.drop(1).collect { reload() } }
    }

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        PhoneSync.start(store.filesDir)
        reload()
    }

    override fun onAppPause() {
        PhoneSync.stop()
        super.onAppPause()
    }

    fun reload() {
        viewModelScope.launch {
            store.awaitSaves()
            show(store.listAll())
        }
    }

    private fun show(all: Pair<List<Folder>, List<CanvasMeta>>) {
        folders.value = all.first
        canvases.value = all.second
        // the folder being shown may have gone (deleted on the laptop and synced)
        if (current.value != null && all.first.none { it.id == current.value }) current.value = null
        selectedFolders.value = selectedFolders.value.filterTo(mutableSetOf()) { id -> all.first.any { it.id == id } }
    }

    /** The folder being shown, or null on the main list. */
    fun currentFolder(): Folder? = folders.value.firstOrNull { it.id == current.value }

    fun openFolder(id: String) {
        current.value = id
    }

    /** Up one folder. False on the main list. */
    fun up(): Boolean {
        val here = currentFolder() ?: return false
        current.value = Folders.placeOf(here.parent, folders.value)
        return true
    }

    fun toggleSelecting() {
        selecting.value = !selecting.value
        selected.value = emptySet()
        selectedFolders.value = emptySet()
        confirmingDelete.value = false
        moving.value = false
    }

    fun toggle(id: String) {
        selected.value = if (id in selected.value) selected.value - id else selected.value + id
    }

    fun toggleFolder(id: String) {
        selectedFolders.value = if (id in selectedFolders.value) selectedFolders.value - id else selectedFolders.value + id
    }

    val selectedCount get() = selected.value.size + selectedFolders.value.size

    /** Canvases inside the selected folders (however deep), which deleting them takes too. */
    fun canvasesInsideSelected(): Int {
        val all = folders.value
        val under = Folders.subtree(all, selectedFolders.value)
        return canvases.value.orEmpty().count { it.id !in selected.value && Folders.placeOf(it.folder, all) in under }
    }

    fun deleteSelected() {
        val ids = selected.value
        val folderIds = selectedFolders.value
        viewModelScope.launch {
            store.deleteItems(ids, folderIds)
            confirmingDelete.value = false
            selecting.value = false
            selected.value = emptySet()
            selectedFolders.value = emptySet()
            show(store.listAll())
        }
    }

    fun startMove() {
        if (selectedCount == 0) return
        moveFrom = current.value
        // picking starts on the main list, so it's the first place offered
        current.value = null
        moving.value = true
    }

    fun cancelMove() {
        moving.value = false
        current.value = moveFrom?.takeIf { id -> folders.value.any { it.id == id } }
    }

    /** Whether the selection can go into the folder being shown (a folder can't go inside itself). */
    fun canMoveHere(): Boolean = Folders.canMoveInto(folders.value, selectedFolders.value, current.value)

    /** Moves the selection into the folder being shown, and stays there. */
    fun moveHere() {
        if (!canMoveHere()) return
        val ids = selected.value
        val folderIds = selectedFolders.value
        val target = current.value
        viewModelScope.launch {
            store.move(ids, folderIds, target)
            moving.value = false
            selecting.value = false
            selected.value = emptySet()
            selectedFolders.value = emptySet()
            show(store.listAll())
        }
    }

    fun createFolder(name: String) {
        val parent = current.value
        viewModelScope.launch {
            store.createFolder(name.trim().ifBlank { Folders.DEFAULT_NAME }, parent)
            show(store.listAll())
        }
    }

    fun renameCurrent(name: String) {
        val id = current.value ?: return
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            store.renameFolder(id, clean)
            show(store.listAll())
        }
    }

    override fun onBackPressed(): Boolean {
        if (addMenu.value) { addMenu.value = false; return true }
        if (confirmingDelete.value) { confirmingDelete.value = false; return true }
        if (moving.value) { if (!up()) cancelMove(); return true }
        if (selecting.value) { toggleSelecting(); return true }
        return up()
    }
}

@InitialScreen
class CanvasListScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, CanvasListViewModel>(sealedActivity) {

    override val viewModelClass get() = CanvasListViewModel::class.java
    override fun createViewModel(): CanvasListViewModel {
        // the tool starts here, so this is where the saved colours are put in place
        AppSettings.load(lightContext.filesDir).apply()
        return CanvasListViewModel(CanvasStore(lightContext.filesDir))
    }

    private fun open(id: String, folder: String? = null) {
        navigateTo({ a -> CanvasScreen(a, id, folder) })
    }

    private fun newFolder() {
        editText(title = "New folder", text = "", singleLine = true, submitLabel = "DONE") { result ->
            if (result is LightTextEditResult.Submitted) viewModel.createFolder(result.text)
        }
    }

    private fun renameFolder(folder: Folder) {
        editText(title = "Folder name", text = folder.name, singleLine = true, submitLabel = "DONE") { result ->
            if (result is LightTextEditResult.Submitted) viewModel.renameCurrent(result.text)
        }
    }

    @Composable
    override fun Content() {
        val canvases by viewModel.canvases.collectAsState()
        val folders by viewModel.folders.collectAsState()
        val current by viewModel.current.collectAsState()
        val selecting by viewModel.selecting.collectAsState()
        val selected by viewModel.selected.collectAsState()
        val selectedFolders by viewModel.selectedFolders.collectAsState()
        val confirming by viewModel.confirmingDelete.collectAsState()
        val moving by viewModel.moving.collectAsState()
        val here = folders.firstOrNull { it.id == current }
        val count = selected.size + selectedFolders.size

        val addMenu by viewModel.addMenu.collectAsState()

        LightTheme(colors = appColors()) {
          Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                Box(Modifier.fillMaxWidth()) {
                    // inside a folder (or while picking where things go) the back arrow goes up a
                    // folder; while ticking things there's none (DONE is at the bottom)
                    LightTopBar(
                        leftButton = when {
                            selecting && !moving -> null
                            here != null -> LightBarButton.LightIcon(LightIcons.BACK, onClick = { viewModel.up() })
                            else -> null
                        },
                    )
                    // the tool's name (a size up from a canvas's name on its own top bar), or the
                    // folder's (tap it to rename)
                    val title = when {
                        selecting && !moving -> "$count selected"
                        here != null -> here.name
                        else -> "Bright Ideas"
                    }
                    LightText(
                        text = title,
                        variant = LightTextVariant.Copy,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .widthIn(max = 13f.gridUnitsAsDp())
                            .let { m ->
                                if (here != null && !selecting) m.lightClickable { renameFolder(here) } else m
                            },
                    )
                }

                Box(Modifier.weight(1f).fillMaxWidth().padding(top = 1f.gridUnitsAsDp())) {
                    val all = canvases
                    when {
                        confirming -> ConfirmDelete(selected.size, selectedFolders.size, viewModel.canvasesInsideSelected())
                        all == null -> Unit
                        else -> {
                            val subfolders = Folders.children(folders, current)
                            val inHere = if (moving) emptyList() else all.filter { Folders.placeOf(it.folder, folders) == current }
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.weight(1f).fillMaxWidth()) {
                                    if (subfolders.isEmpty() && inHere.isEmpty()) {
                                        LightText(
                                            text = when {
                                                moving -> "No folders here.\nTap + to make one."
                                                here != null -> "This folder is empty.\nTap + to start a canvas."
                                                else -> "No canvases yet.\nTap + to start one."
                                            },
                                            variant = LightTextVariant.Copy,
                                            lighten = true,
                                            align = TextAlign.Center,
                                            modifier = Modifier.align(Alignment.Center),
                                        )
                                    } else {
                                        LightScrollView(Modifier.fillMaxSize().padding(horizontal = 1f.gridUnitsAsDp())) {
                                            subfolders.forEach { folder ->
                                                // a folder being moved can't be opened as a destination
                                                val blocked = moving && folder.id in Folders.subtree(folders, selectedFolders)
                                                FolderRow(
                                                    folder = folder,
                                                    detail = Folders.describe(
                                                        folders.count { it.parent == folder.id },
                                                        all.count { Folders.placeOf(it.folder, folders) == folder.id },
                                                    ),
                                                    selecting = selecting && !moving,
                                                    checked = folder.id in selectedFolders,
                                                    enabled = !blocked,
                                                    onClick = {
                                                        if (selecting && !moving) viewModel.toggleFolder(folder.id)
                                                        else viewModel.openFolder(folder.id)
                                                    },
                                                )
                                            }
                                            inHere.forEach { canvas ->
                                                CanvasRow(
                                                    canvas = canvas,
                                                    selecting = selecting,
                                                    checked = canvas.id in selected,
                                                    onClick = { if (selecting) viewModel.toggle(canvas.id) else open(canvas.id) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // our look-alike of Light's bar, with "Select"-style words (the user's ask)
                val bar = when {
                        // DELETE stays in the same place on the "are you sure?" step, so a second
                        // tap there deletes
                        confirming -> listOf(
                            LightBarButton.Text("Delete", onClick = { viewModel.deleteSelected() }),
                            LightBarButton.Text("Cancel", onClick = { viewModel.confirmingDelete.value = false }),
                            null,
                        )
                        // nothing moves until CONFIRM: it moves the selection into the folder shown
                        // (or onto the main list)
                        // the + in the middle makes a folder here (only folders make sense here)
                        moving -> listOf(
                            LightBarButton.Text("Cancel", onClick = { viewModel.cancelMove() }),
                            LightBarButton.LightIcon(LightIcons.ADD, onClick = ::newFolder),
                            LightBarButton.Text("Confirm", enabled = viewModel.canMoveHere(), onClick = { viewModel.moveHere() }),
                        )
                        selecting -> listOf(
                            LightBarButton.Text("Delete", enabled = count > 0, onClick = { viewModel.confirmingDelete.value = true }),
                            LightBarButton.Text("Done", onClick = { viewModel.toggleSelecting() }),
                            LightBarButton.Text("Move", enabled = count > 0, onClick = { viewModel.startMove() }),
                        )
                        else -> listOf(
                            LightBarButton.LightIcon(LightIcons.SETTINGS, onClick = { navigateTo(::SettingsScreen) }),
                            LightBarButton.Text(
                                "Select",
                                enabled = Folders.children(folders, current).isNotEmpty() ||
                                    canvases.orEmpty().any { Folders.placeOf(it.folder, folders) == current },
                                onClick = { viewModel.toggleSelecting() },
                            ),
                            LightBarButton.LightIcon(LightIcons.ADD, onClick = { viewModel.addMenu.value = !viewModel.addMenu.value }),
                        )
                    }
                WordBottomBar(bar[0], bar[1], bar[2])
            }
            if (addMenu && !selecting) {
                AddMenu(
                    onCanvas = { viewModel.addMenu.value = false; open(UUID.randomUUID().toString(), current) },
                    onFolder = { viewModel.addMenu.value = false; newFolder() },
                    onDismiss = { viewModel.addMenu.value = false },
                )
            }
          }
        }
    }

    /**
     * The + button's menu: New canvas and New folder, in a framed box just over the + (bottom
     * right). A tap anywhere else, or back, closes it.
     */
    @Composable
    private fun AddMenu(onCanvas: () -> Unit, onFolder: () -> Unit, onDismiss: () -> Unit) {
        val colors = LightThemeTokens.colors
        Box(Modifier.fillMaxSize().lightClickable(onClick = onDismiss)) {
            Column(
                Modifier
                    .align(Alignment.BottomEnd)
                    // over the bottom bar (4 units), its right edge in line with the +
                    .padding(end = 1f.gridUnitsAsDp(), bottom = 4.2f.gridUnitsAsDp())
                    .background(colors.background)
                    .border(1.dp, colors.content)
                    .padding(vertical = 0.3f.gridUnitsAsDp()),
            ) {
                AddMenuRow(ToolIcons.Canvas, "New canvas", onCanvas)
                AddMenuRow(ToolIcons.Folder, "New folder", onFolder)
            }
        }
    }

    @Composable
    private fun AddMenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
        Row(
            Modifier
                .lightClickable(onClick = onClick)
                .padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.6f.gridUnitsAsDp()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolIcon(icon, tint = LightThemeTokens.colors.content, modifier = Modifier.size(1.6f.gridUnitsAsDp()))
            Box(Modifier.width(0.8f.gridUnitsAsDp()))
            LightText(label, LightTextVariant.Copy, maxLines = 1)
        }
    }

    @Composable
    private fun ConfirmDelete(canvases: Int, folders: Int, inside: Int) {
        val what = describeCount(canvases, folders)
        val also = when (inside) {
            0 -> ""
            1 -> "\nThe canvas inside goes too."
            else -> "\nThe $inside canvases inside go too."
        }
        Box(Modifier.fillMaxSize().padding(horizontal = 2f.gridUnitsAsDp()), contentAlignment = Alignment.Center) {
            LightText(
                text = (if (canvases + folders == 1) "Delete this ${if (folders == 1) "folder" else "canvas"}?" else "Delete $what?") +
                    also + "\nThis can't be undone.\n\nTap Delete again to delete.",
                variant = LightTextVariant.Copy,
                align = TextAlign.Center,
            )
        }
    }

    /** "2 folders and 3 canvases", "1 canvas"... */
    private fun describeCount(canvases: Int, folders: Int): String {
        val parts = buildList {
            if (folders > 0) add("$folders folder${if (folders == 1) "" else "s"}")
            if (canvases > 0) add("$canvases canvas${if (canvases == 1) "" else "es"}")
        }
        return parts.joinToString(" and ")
    }

    @Composable
    private fun FolderRow(
        folder: Folder,
        detail: String,
        selecting: Boolean,
        checked: Boolean,
        enabled: Boolean,
        onClick: () -> Unit,
    ) {
        val colors = LightThemeTokens.colors
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .lightClickable(enabled = enabled, onClick = onClick)
                .padding(vertical = 0.75f.gridUnitsAsDp()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) {
                LightIcon(
                    icon = if (checked) LightIcons.SELECT_ON else LightIcons.SELECT_OFF,
                    size = 1.5f,
                    modifier = Modifier.padding(end = 1f.gridUnitsAsDp()),
                )
            }
            ToolIcon(
                ToolIcons.Folder,
                tint = if (enabled) colors.content else colors.contentSecondary,
                modifier = Modifier.padding(end = 0.8f.gridUnitsAsDp()).size(1.8f.gridUnitsAsDp()),
            )
            Column(Modifier.weight(1f)) {
                LightText(folder.name, LightTextVariant.Copy, maxLines = 1, overflow = TextOverflow.Ellipsis, lighten = !enabled)
                LightText(detail, LightTextVariant.Detail, lighten = true)
            }
            Box(Modifier.width(0.5f.gridUnitsAsDp()))
        }
    }

    @Composable
    private fun CanvasRow(canvas: CanvasMeta, selecting: Boolean, checked: Boolean, onClick: () -> Unit) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .lightClickable(onClick = onClick)
                .padding(vertical = 0.75f.gridUnitsAsDp()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selecting) {
                LightIcon(
                    icon = if (checked) LightIcons.SELECT_ON else LightIcons.SELECT_OFF,
                    size = 1.5f,
                    modifier = Modifier.padding(end = 1f.gridUnitsAsDp()),
                )
            }
            Column(Modifier.weight(1f)) {
                LightText(canvas.title, LightTextVariant.Copy, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LightText(formatDate(canvas.modifiedAt), LightTextVariant.Detail, lighten = true)
            }
            Box(Modifier.width(0.5f.gridUnitsAsDp()))
        }
    }

    /** When it was last changed: the date, then the time ("Dec 8, 3:42 PM"). */
    private fun formatDate(millis: Long): String {
        val then = Calendar.getInstance().apply { timeInMillis = millis }
        val sameYear = then.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR)
        val pattern = if (sameYear) "MMM d, h:mm a" else "MMM d, yyyy, h:mm a"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
    }
}
