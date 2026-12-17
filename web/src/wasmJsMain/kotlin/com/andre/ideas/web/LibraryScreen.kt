package com.andre.ideas.web

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import com.andre.ideas.SyncStatus
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.andre.ideas.ToolIcon
import com.andre.ideas.ToolIcons
import com.andre.ideas.model.CanvasMeta
import com.andre.ideas.model.Folder
import com.andre.ideas.model.Folders
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.andre.ideas.web.platform.UUID

@Composable
fun LibraryScreen(
    library: WebLibrary,
    colors: AppColors,
    live: WebSync,
    keys: KeyRouter,
    /** The folder being shown (null: the main list); kept by the app so it's still there after a canvas. */
    folder: String?,
    onFolder: (String?) -> Unit,
    /** Opens a canvas: its id, and the folder a new one goes in. */
    onOpen: (String, String?) -> Unit,
    onSettings: () -> Unit,
    /** Goes up each time the live sync takes in other devices' changes. */
    liveChanges: Int = 0,
) {
    val scope = rememberCoroutineScope()
    var canvases by remember { mutableStateOf<List<CanvasMeta>?>(null) }
    var folders by remember { mutableStateOf(emptyList<Folder>()) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var selectedFolders by remember { mutableStateOf(emptySet<String>()) }
    var confirming by remember { mutableStateOf(false) }
    // picking where the selection goes, and where that started
    var moving by remember { mutableStateOf(false) }
    var moveFrom by remember { mutableStateOf<String?>(null) }
    // typing a folder's name: a new one, or renaming the one shown
    var naming by remember { mutableStateOf<Naming?>(null) }
    // the + button's menu
    var addMenu by remember { mutableStateOf(false) }
    val here = folders.firstOrNull { it.id == folder }

    fun reload() {
        scope.launch {
            library.awaitSaves()
            val (f, c) = library.allFolders() to library.list()
            folders = f
            canvases = c
            if (folder != null && f.none { it.id == folder }) onFolder(null)
            selectedFolders = selectedFolders.filterTo(mutableSetOf()) { id -> f.any { it.id == id } }
        }
    }

    fun endSelecting() {
        selecting = false; confirming = false; moving = false
        selected = emptySet(); selectedFolders = emptySet()
    }

    fun up() {
        if (here != null) onFolder(Folders.placeOf(here.parent, folders))
    }

    fun newCanvas() = onOpen(UUID.randomUUID().toString(), folder)

    fun finishNaming(text: String) {
        val n = naming ?: return
        naming = null
        val name = text.trim()
        scope.launch {
            when (n) {
                Naming.New -> library.createFolder(name.ifBlank { Folders.DEFAULT_NAME }, folder)
                Naming.Rename -> if (name.isNotEmpty() && folder != null) library.renameFolder(folder, name)
            }
            reload()
        }
    }

    LaunchedEffect(liveChanges) { reload() }

    DisposableEffect(folder, here, selecting, confirming, moving, naming) {
        keys.handler = { e ->
            if (e.type != KeyEventType.KeyDown || naming != null) false
            else when {
                e.key == Key.N && !moving && !confirming -> { newCanvas(); true }
                e.key == Key.Escape && confirming -> { confirming = false; true }
                e.key == Key.Escape && moving -> { moving = false; onFolder(moveFrom); true }
                e.key == Key.Escape && selecting -> { endSelecting(); true }
                (e.key == Key.Escape || e.key == Key.Backspace) && here != null -> { up(); true }
                else -> false
            }
        }
        onDispose { keys.handler = null }
    }

    Column(Modifier.fillMaxSize().background(colors.paper)) {
        // ---- top bar ----
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp)) {
            if (here != null && !(selecting && !moving)) {
                IconButton(AppIcons.Back, colors, modifier = Modifier.align(Alignment.CenterStart)) { up() }
            }
            val count = selected.size + selectedFolders.size
            // on the main list: "Bright Ideas", a size up (like the phone)
            if (here == null && !(selecting && !moving)) {
                Label("Bright Ideas", colors.ink, 28.sp, Modifier.align(Alignment.Center), maxLines = 1)
            } else Label(
                when {
                    selecting && !moving -> "$count selected"
                    else -> here?.name ?: ""
                },
                colors.ink, Type.title,
                Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 420.dp)
                    .let { m ->
                        if (here != null && !selecting) {
                            m.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { naming = Naming.Rename }
                                .pointerHoverIcon(PointerIcon.Hand)
                        } else m
                    },
                maxLines = 1,
            )
            // how the live sync is doing (click it for Settings)
            val status by live.status.collectAsState()
            Box(Modifier.align(Alignment.CenterEnd).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSettings() }.pointerHoverIcon(PointerIcon.Hand).padding(8.dp)) {
                Label(syncLine(live.pairing != null, status), colors.dim, Type.detail, maxLines = 1)
            }
        }

        // ---- the folders and canvases ----
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val all = canvases
            val n = naming
            when {
                n != null -> NameFolder(
                    title = if (n == Naming.New) "New folder" else "Rename folder",
                    initial = if (n == Naming.Rename) here?.name.orEmpty() else "",
                    colors = colors,
                    onDone = ::finishNaming,
                    onCancel = { naming = null },
                )
                confirming -> Column(Modifier.padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val under = Folders.subtree(folders, selectedFolders)
                    val inside = all.orEmpty().count { it.id !in selected && Folders.placeOf(it.folder, folders) in under }
                    Label("Delete ${describeCount(selected.size, selectedFolders.size)}?", colors.ink, Type.title)
                    Spacer(Modifier.height(10.dp))
                    if (inside > 0) Label("The $inside canvas${if (inside == 1) "" else "es"} inside go${if (inside == 1) "es" else ""} too.", colors.dim, Type.body)
                    Label("This can't be undone. Synced devices delete them too.", colors.dim, Type.body)
                    Label("Click Delete again to delete.", colors.dim, Type.body)
                }
                all == null -> Unit
                else -> {
                    val subfolders = Folders.children(folders, folder)
                    val inHere = if (moving) emptyList() else all.filter { Folders.placeOf(it.folder, folders) == folder }
                    if (subfolders.isEmpty() && inHere.isEmpty()) {
                        Column(Modifier.padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            when {
                                moving -> Label("No folders here. Click + to make one.", colors.dim, Type.body)
                                here != null -> Label("This folder is empty. Click + to start a canvas.", colors.dim, Type.body)
                                else -> {
                                    Label("No canvases yet.", colors.dim, Type.body)
                                    Label(if (live.pairing == null) "Click + to start one, or pair this browser in Settings (bottom left)." else "Click + to start one.", colors.dim, Type.body)
                                }
                            }
                        }
                    } else {
                        val blocked = if (moving) Folders.subtree(folders, selectedFolders) else emptySet()
                        LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 24.dp)) {
                            items(subfolders, key = { "f:" + it.id }) { f ->
                                val enabled = f.id !in blocked
                                ListRow(
                                    title = f.name,
                                    detail = Folders.describe(
                                        folders.count { it.parent == f.id },
                                        all.count { Folders.placeOf(it.folder, folders) == f.id },
                                    ),
                                    icon = ToolIcons.Folder,
                                    checked = if (selecting && !moving) f.id in selectedFolders else null,
                                    enabled = enabled,
                                    colors = colors,
                                ) {
                                    if (selecting && !moving) {
                                        selectedFolders = if (f.id in selectedFolders) selectedFolders - f.id else selectedFolders + f.id
                                    } else {
                                        onFolder(f.id)
                                    }
                                }
                            }
                            items(inHere, key = { it.id }) { meta ->
                                ListRow(
                                    title = meta.title,
                                    detail = formatDate(meta.modifiedAt),
                                    icon = null,
                                    checked = if (selecting) meta.id in selected else null,
                                    enabled = true,
                                    colors = colors,
                                ) {
                                    if (selecting) {
                                        selected = if (meta.id in selected) selected - meta.id else selected + meta.id
                                    } else {
                                        onOpen(meta.id, null)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ---- bottom bar ----
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp)) {
            when {
                naming != null -> Unit
                // Delete stays in the same place on the "are you sure?" step, so a second click deletes
                confirming -> {
                    TextButton("Delete", colors, plain = true, modifier = Modifier.align(Alignment.CenterStart)) {
                        library.deleteItems(selected, selectedFolders)
                        endSelecting()
                        reload()
                    }
                    TextButton("Cancel", colors, plain = true, modifier = Modifier.align(Alignment.Center)) { confirming = false }
                }
                moving -> {
                    TextButton("Cancel", colors, plain = true, modifier = Modifier.align(Alignment.CenterStart)) {
                        moving = false
                        onFolder(moveFrom?.takeIf { id -> folders.any { it.id == id } })
                    }
                    TextButton(
                        "Confirm", colors, plain = true,
                        enabled = Folders.canMoveInto(folders, selectedFolders, folder),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        library.move(selected, selectedFolders, folder)
                        endSelecting()
                        reload()
                    }
                    // + makes a folder here (only folders make sense while moving)
                    IconButton(AppIcons.Add, colors, modifier = Modifier.align(Alignment.CenterEnd)) { naming = Naming.New }
                }
                selecting -> {
                    TextButton(
                        "Delete", colors, plain = true,
                        enabled = selected.isNotEmpty() || selectedFolders.isNotEmpty(),
                        modifier = Modifier.align(Alignment.CenterStart),
                    ) { confirming = true }
                    TextButton("Done", colors, plain = true, modifier = Modifier.align(Alignment.Center)) { endSelecting() }
                    TextButton(
                        "Move to…", colors, plain = true,
                        enabled = selected.isNotEmpty() || selectedFolders.isNotEmpty(),
                        modifier = Modifier.align(Alignment.CenterEnd),
                    ) {
                        moveFrom = folder
                        // picking starts on the main list, so it's the first place offered
                        onFolder(null)
                        moving = true
                    }
                }
                else -> {
                    IconButton(AppIcons.Settings, colors, modifier = Modifier.align(Alignment.CenterStart)) { onSettings() }
                    TextButton("Select", colors, plain = true, modifier = Modifier.align(Alignment.Center)) {
                        selecting = true
                        selected = emptySet(); selectedFolders = emptySet()
                    }
                    // + opens a small menu: New canvas / New folder (Ctrl+N is still a new canvas)
                    Box(Modifier.align(Alignment.CenterEnd)) {
                        IconButton(AppIcons.Add, colors) { addMenu = !addMenu }
                        if (addMenu) {
                            AddMenu(
                                colors,
                                onCanvas = { addMenu = false; newCanvas() },
                                onFolder = { addMenu = false; naming = Naming.New },
                                onDismiss = { addMenu = false },
                            )
                        }
                    }
                }
            }
        }
    }
}

private enum class Naming { New, Rename }

/** The + button's menu, just above it with its right edge in line: New canvas, New folder. */
@Composable
private fun AddMenu(colors: AppColors, onCanvas: () -> Unit, onFolder: () -> Unit, onDismiss: () -> Unit) {
    val gap = with(androidx.compose.ui.platform.LocalDensity.current) { 6.dp.roundToPx() }
    val above = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
                IntOffset(anchorBounds.right - popupContentSize.width, anchorBounds.top - popupContentSize.height - gap)
        }
    }
    Popup(popupPositionProvider = above, onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
        Column(Modifier.background(colors.paper).border(1.dp, colors.ink).padding(vertical = 4.dp)) {
            AddMenuRow(ToolIcons.Canvas, "New canvas", colors, onCanvas)
            AddMenuRow(ToolIcons.Folder, "New folder", colors, onFolder)
        }
    }
}

@Composable
private fun AddMenuRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, colors: AppColors, onClick: () -> Unit) {
    Row(
        Modifier
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolIcon(icon, colors.ink, Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Label(label, colors.ink, Type.body, maxLines = 1)
    }
}

/** "2 folders and 3 canvases", "1 canvas"... */
private fun describeCount(canvases: Int, folders: Int): String = buildList {
    if (folders > 0) add("$folders folder${if (folders == 1) "" else "s"}")
    if (canvases > 0) add("$canvases canvas${if (canvases == 1) "" else "es"}")
}.joinToString(" and ")

/** One line of the list: a folder (with its icon) or a canvas, with a tick box while selecting. */
@Composable
private fun ListRow(
    title: String,
    detail: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    checked: Boolean?,
    enabled: Boolean,
    colors: AppColors,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (checked != null) {
            Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                ToolIcon(if (checked) AppIcons.Checked else AppIcons.Unchecked, colors.ink, Modifier.size(22.dp))
            }
            Spacer(Modifier.width(10.dp))
        }
        if (icon != null) {
            ToolIcon(icon, if (enabled) colors.ink else colors.dim, Modifier.size(26.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column {
            Label(title, if (enabled) colors.ink else colors.dim, Type.body, maxLines = 1)
            Label(detail, colors.dim, Type.detail)
        }
    }
}

/** Typing a folder's name: Enter or OK to finish, Esc or Cancel to leave it. */
@Composable
private fun NameFolder(title: String, initial: String, colors: AppColors, onDone: (String) -> Unit, onCancel: () -> Unit) {
    val state = rememberTextFieldState(initial, TextRange(0, initial.length))
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.padding(top = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Label(title, colors.ink, Type.title)
        Spacer(Modifier.height(14.dp))
        Box(Modifier.width(360.dp).border(1.dp, colors.ink).padding(horizontal = 10.dp, vertical = 8.dp)) {
            if (state.text.isEmpty()) Label(Folders.DEFAULT_NAME, colors.dim, Type.body)
            BasicTextField(
                state = state,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = TextStyle(color = colors.ink, fontSize = Type.body, fontFamily = CanvasFont),
                cursorBrush = SolidColor(colors.ink),
                onKeyboardAction = { onDone(state.text.toString()) },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.key == Key.Escape) { onCancel(); true }
                        else if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) { onDone(state.text.toString()); true }
                        else false
                    },
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton("Cancel", colors, plain = true) { onCancel() }
            TextButton("OK", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) { onDone(state.text.toString()) }
        }
    }
}

@Composable
internal fun SettingsField(state: androidx.compose.foundation.text.input.TextFieldState, colors: AppColors, width: androidx.compose.ui.unit.Dp, hint: String) {
    Box(Modifier.width(width).border(1.dp, colors.dim).padding(horizontal = 8.dp, vertical = 6.dp)) {
        if (state.text.isEmpty()) Label(hint, colors.dim, Type.body)
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = TextStyle(color = colors.ink, fontSize = Type.body, fontFamily = CanvasFont),
            cursorBrush = SolidColor(colors.ink),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The top bar's sync status. */
fun syncLine(paired: Boolean, status: SyncStatus): String = when {
    !paired -> "Not synced"
    else -> when (status) {
        SyncStatus.Online -> "Synced"
        SyncStatus.Connecting -> "Connecting…"
        SyncStatus.Offline -> "Offline: changes wait"
        SyncStatus.Unpaired -> "Unpaired"
        SyncStatus.Off -> "Sync paused"
    }
}
