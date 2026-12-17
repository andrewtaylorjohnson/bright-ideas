package com.andre.ideas.desktop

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
import java.util.UUID

/** Syncing: what the status line under the title says. */
class SyncStatus {
    var running by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var lastSynced by mutableStateOf<Long?>(null)
}

@Composable
fun LibraryScreen(
    library: Library,
    colors: AppColors,
    sync: SyncStatus,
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
            val (f, c) = withContext(Dispatchers.IO) { library.awaitSaves(); library.pruneTools(); library.folders() to library.list() }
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

    fun runSync() {
        if (sync.running) return
        val config = PhoneSettings.load()
        if (config == null) {
            sync.message = "Set up the phone first: click the gear, bottom left."
            return
        }
        sync.running = true
        sync.message = "Connecting to the phone…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val link = PhoneLink(config)
                    link.check()
                    Sync(library, link.canvases()).run { msg -> sync.message = msg }
                }
            }
            sync.running = false
            result.onSuccess {
                sync.lastSynced = System.currentTimeMillis()
                sync.message = it.summary()
            }.onFailure {
                sync.message = if (it is PhoneException) it.message else "Sync stopped: ${it.message ?: it.javaClass.simpleName}"
            }
            reload()
        }
    }

    fun finishNaming(text: String) {
        val n = naming ?: return
        naming = null
        val name = text.trim()
        scope.launch {
            withContext(Dispatchers.IO) {
                when (n) {
                    Naming.New -> library.createFolder(name.ifBlank { Folders.DEFAULT_NAME }, folder)
                    Naming.Rename -> if (name.isNotEmpty() && folder != null) library.renameFolder(folder, name)
                }
            }
            reload()
        }
    }

    LaunchedEffect(liveChanges) { reload() }

    DisposableEffect(folder, here, selecting, confirming, moving, naming) {
        keys.handler = { e ->
            if (e.type != KeyEventType.KeyDown || naming != null) false
            else when {
                e.isCtrlPressed && e.key == Key.N -> { newCanvas(); true }
                e.isCtrlPressed && e.key == Key.S -> { runSync(); true }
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
            TextButton(
                if (sync.running) "Syncing…" else "Sync with phone", colors, plain = true, enabled = !sync.running,
                modifier = Modifier.align(Alignment.CenterEnd).border(1.dp, if (sync.running) colors.dim else colors.ink),
            ) { runSync() }
        }
        Box(Modifier.fillMaxWidth().height(22.dp), contentAlignment = Alignment.Center) {
            val line = sync.message ?: sync.lastSynced?.let { "Last synced ${formatDate(it)}" }
                ?: "Plug the phone in by USB and open Tool Manager on it to sync."
            Label(line, colors.dim, Type.detail, maxLines = 1)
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
                    Label("This can't be undone. The next sync deletes them from the phone too.", colors.dim, Type.body)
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
                                    Label("Click + to start one, or sync with the phone.", colors.dim, Type.body)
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
                        scope.launch {
                            withContext(Dispatchers.IO) { library.deleteItems(selected, selectedFolders) }
                            endSelecting()
                            reload()
                        }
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
                        val target = folder
                        scope.launch {
                            withContext(Dispatchers.IO) { library.move(selected, selectedFolders, target) }
                            endSelecting()
                            reload()
                        }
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

/** Colours, and how this computer reaches the phone. */
@Composable
fun SettingsScreen(library: Library, live: DesktopSync, colors: AppColors, settings: DesktopSettings, onChange: (DesktopSettings) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf(PhoneSettings.source()) }
    var pairMessage by remember { mutableStateOf<String?>(null) }
    val address = rememberTextFieldState(PhoneSettings.lastAddress() ?: "lightphone-")
    val code = rememberTextFieldState()

    Column(Modifier.fillMaxSize().background(colors.paper)) {
        Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp)) {
            IconButton(AppIcons.Back, colors, modifier = Modifier.align(Alignment.CenterStart)) { onBack() }
            Label("Settings", colors.ink, Type.title, Modifier.align(Alignment.Center))
        }
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 32.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Invert colors", colors.ink, Type.body, Modifier.weight(1f))
                TextButton(if (settings.invertColors) "On" else "Off", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) {
                    onChange(settings.copy(invertColors = !settings.invertColors))
                }
            }
            Spacer(Modifier.height(16.dp))
            LiveSyncSettings(live, colors)
            Spacer(Modifier.height(16.dp))
            Label("Phone over USB", colors.ink, Type.body)
            Label("Using $source.", colors.dim, Type.detail)
            Label(
                "To pair this computer on its own instead: plug the phone in, open Tool Manager on it, " +
                    "and type the 6-digit code the phone shows when asked to pair.",
                colors.dim, Type.detail,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsField(address, colors, 240.dp, "address")
                SettingsField(code, colors, 110.dp, "code")
                TextButton("Pair", colors, plain = true, modifier = Modifier.border(1.dp, colors.ink)) {
                    pairMessage = "Pairing…"
                    scope.launch {
                        val a = address.text.toString().trim(); val c = code.text.toString().trim()
                        pairMessage = withContext(Dispatchers.IO) {
                            runCatching {
                                val key = PhoneLink.pair(a, c)
                                PhoneSettings.savePaired(PhoneConfig(a, key))
                                "Paired."
                            }.getOrElse { it.message ?: "Couldn't pair." }
                        }
                        source = PhoneSettings.source()
                    }
                }
            }
            pairMessage?.let { Label(it, colors.dim, Type.detail) }
            Spacer(Modifier.height(16.dp))
            Label("Canvases on this computer", colors.ink, Type.body)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(library.root.path, colors.dim, Type.detail, Modifier.weight(1f))
                TextButton("Open folder", colors, plain = true) { runCatching { java.awt.Desktop.getDesktop().open(library.root) } }
            }
            Spacer(Modifier.height(16.dp))
            Label("Shortcuts", colors.ink, Type.body)
            Label(
                "Ctrl+N new canvas · Ctrl+S sync · V select · T text · B brush · E eraser · S shapes · M marquee · I picture · " +
                    "Ctrl+Z / Ctrl+Y undo, redo · Delete removes the selection · Ctrl+D duplicate · Ctrl+] / Ctrl+[ front, back · " +
                    "Ctrl+C / Ctrl+X / Ctrl+V copy, cut, paste (also a picture) · Ctrl+G / Ctrl+Shift+G group, ungroup · " +
                    "Scroll to zoom · right- or middle-drag to pan · Ctrl+A select all · Ctrl+0 show all · Esc finish typing or deselect",
                colors.dim, Type.detail,
            )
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
