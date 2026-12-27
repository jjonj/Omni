package com.omni.sync.ui.screen

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.omni.sync.ui.components.OmniFormField
import com.omni.sync.ui.components.VerticalScrollbar
import com.omni.sync.utils.*
import com.omni.sync.viewmodel.*
import omni.ui.*

/**
 * File explorer for the phone's own storage, SD cards and Omni's private folder.
 * Tap opens, long press selects. State and file work live in [PhoneFilesViewModel];
 * dialogs, the text editor and opening/sharing are in PhoneFilesDialogs.kt.
 */
@Composable
fun PhoneFilesScreen(main: MainViewModel, parentPadding: PaddingValues) {
    val vm: PhoneFilesViewModel = viewModel()
    val context = LocalContext.current
    val currentScreen by main.currentScreen.collectAsState()
    var dialog by remember { mutableStateOf<PhoneDialog?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }

    // Files change outside Omni too, and file access is granted in Android's settings.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) { vm.refreshPlaces(); if (vm.work == null) vm.reload() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(vm.message) {
        vm.message?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); vm.message = null }
    }

    fun openItem(item: PhoneItem) {
        fun paths(match: (String) -> Boolean) = vm.items.filter { !it.isFolder && match(it.name) }.map { it.file.path }
        when {
            item.isFolder -> { searching = false; vm.open(item.file) }
            isImageFile(item.name) -> main.viewImages(item.file.path, paths(::isImageFile))
            isVideoFile(item.name) -> main.playVideo(item.file.path, paths(::isVideoFile))
            isAudioFile(item.name) -> main.playVideo(item.file.path, paths(::isAudioFile))
            item.file.extension.equals("zip", true) -> dialog = PhoneDialog.Extract(item.file)
            isTextLike(item.file) -> vm.openText(item.file) { openWith(context, item.file) }
            else -> openWith(context, item.file)
        }
    }

    // The pager keeps this page alive behind other screens, where Back isn't ours to handle.
    val hasBack = vm.folder != null || vm.query.isNotEmpty() || vm.selected.isNotEmpty() || searching
    BackHandler(enabled = currentScreen == AppScreen.FILES && hasBack) {
        if (searching && vm.selected.isEmpty()) { searching = false; if (vm.query.isNotEmpty()) vm.search("") }
        else vm.back()
    }

    Column(Modifier.fillMaxSize().padding(bottom = parentPadding.calculateBottomPadding())) {
        val text = vm.text
        if (text != null) {
            PhoneTextEditor(vm, text, parentPadding, active = currentScreen == AppScreen.FILES, Modifier.weight(1f))
        } else {
            if (vm.selected.isNotEmpty()) SelectionHeader(vm)
            else Header(vm, searching, onSearch = { searching = it }) { dialog = it }
            // Always takes its space, so the list doesn't jump when loading starts and stops.
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (vm.loading) LinearProgressIndicator(Modifier.fillMaxSize())
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (vm.folder == null && (vm.query.isBlank() || vm.query.startsWith("/"))) Places(vm)
                else ItemList(vm, ::openItem)
            }
            when {
                vm.work != null -> WorkBar(vm)
                vm.selected.isNotEmpty() -> SelectionBar(vm, onLeaveSearch = { searching = false }) { dialog = it }
                vm.clip != null -> ClipBar(vm)
            }
        }
    }
    dialog?.let { PhoneDialogs(vm, it) { dialog = null } }
}

// ---- Top of the screen ----

@Composable
private fun Header(vm: PhoneFilesViewModel, searching: Boolean, onSearch: (Boolean) -> Unit, onDialog: (PhoneDialog) -> Unit) {
    val clipboard = LocalClipboardManager.current
    val folder = vm.folder
    var adding by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    Row(Modifier.fillMaxWidth().padding(horizontal = OmniSpace.S2), verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            OmniFormField(
                value = vm.query,
                onValueChange = vm::search,
                placeholder = { Text(if (folder == null) "Search, or type a path" else "Search in this folder") },
                singleLine = true,
                modifier = Modifier.weight(1f).focusRequester(focus)
            )
            if (vm.query.startsWith("/")) {
                OmniButton(onClick = { onSearch(false); vm.openPath(vm.query) }) { Text("Open") }
            }
            OmniIconButton(onClick = { onSearch(false); if (vm.query.isNotEmpty()) vm.search("") }) {
                Icon(Icons.Outlined.Close, "Close search")
            }
        } else {
            Breadcrumbs(vm, Modifier.weight(1f))
            OmniIconButton(onClick = { onSearch(true) }) { Icon(Icons.Outlined.Search, "Search") }
            if (folder != null) Box {
                OmniIconButton(onClick = { adding = true }) { Icon(Icons.Outlined.Add, "New folder or file") }
                DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                    DropdownMenuItem(text = { Text("New folder") }, onClick = {
                        adding = false
                        onDialog(PhoneDialog.Name("New folder", "Create", "") { vm.create(it, isFolder = true) })
                    })
                    DropdownMenuItem(text = { Text("New text file") }, onClick = {
                        adding = false
                        onDialog(PhoneDialog.Name("New text file", "Create", "New file.txt") { vm.create(it, isFolder = false) })
                    })
                }
            }
            Box {
                OmniIconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "View options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    PhoneSort.values().forEach { choice ->
                        DropdownMenuItem(
                            text = { Text("Sort by ${choice.label.lowercase()}") },
                            trailingIcon = {
                                if (choice == vm.sort) Icon(
                                    if (vm.descending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward,
                                    if (vm.descending) "Descending" else "Ascending"
                                )
                            },
                            onClick = { menu = false; vm.sortBy(choice) }
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(if (vm.showHidden) "Hide hidden files" else "Show hidden files") },
                        onClick = { menu = false; vm.toggleHidden() }
                    )
                    if (folder != null) {
                        DropdownMenuItem(text = { Text("Select all") }, onClick = { menu = false; vm.selectAll() })
                        DropdownMenuItem(text = { Text("Copy folder path") }, onClick = {
                            menu = false; clipboard.setText(AnnotatedString(folder.path))
                        })
                    }
                    DropdownMenuItem(text = { Text("Refresh") }, onClick = { menu = false; vm.reload() })
                }
            }
        }
    }
}

/** Home, the place's name, then every folder down to the open one. Each part can be tapped. Goes in a Row. */
@Composable
private fun Breadcrumbs(vm: PhoneFilesViewModel, modifier: Modifier) {
    val place = vm.place
    val folder = vm.folder
    if (place == null || folder == null) {
        Text("Phone storage", modifier.padding(start = OmniSpace.S2), style = MaterialTheme.typography.titleMedium)
        return
    }
    val root = place.root.path
    val rootName = if (place.kind == PhonePlace.Kind.FOLDER) "Internal storage" else place.label
    val parts = generateSequence(folder) { if (it.path == root) null else it.parentFile }.toList().asReversed()
    val scroll = rememberScrollState()
    // Keep the open folder's name in view, also once a longer path has been laid out.
    LaunchedEffect(folder, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    OmniIconButton(onClick = vm::showPlaces) { Icon(Icons.Outlined.Home, "All storage") }
    Row(modifier.horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
        parts.forEach { part ->
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp), tint = OmniColors.Faint)
            Text(
                if (part.path == root) rootName else part.name,
                Modifier.clickable { vm.open(part) }.heightIn(min = OmniControlHeight).wrapContentHeight()
                    .padding(horizontal = OmniSpace.S1),
                color = if (part == folder) OmniColors.Text else OmniColors.Muted,
                style = MaterialTheme.typography.bodyMedium, maxLines = 1
            )
        }
    }
}

@Composable
private fun SelectionHeader(vm: PhoneFilesViewModel) {
    Row(Modifier.fillMaxWidth().padding(horizontal = OmniSpace.S2), verticalAlignment = Alignment.CenterVertically) {
        OmniIconButton(onClick = vm::clearSelection) { Icon(Icons.Outlined.Close, "Clear selection") }
        Text("${vm.selected.size} selected", Modifier.weight(1f).padding(start = OmniSpace.S2),
            style = MaterialTheme.typography.titleMedium)
        OmniIconButton(onClick = vm::selectAll) { Icon(Icons.Outlined.SelectAll, "Select all or none") }
    }
}

// ---- Lists ----

@Composable
private fun Places(vm: PhoneFilesViewModel) {
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize()) {
        if (!vm.hasAccess) item {
            OmniCard(Modifier.fillMaxWidth().padding(OmniSpace.S4)) {
                Text("Omni needs file access to show this phone's storage.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(OmniSpace.S3))
                OmniButton(onClick = { askForAccess(context) }, variant = OmniButtonVariant.Primary) { Text("Allow file access") }
            }
        }
        items(vm.places) { place ->
            val icon = when (place.kind) {
                PhonePlace.Kind.APP -> Icons.Outlined.Lock
                PhonePlace.Kind.STORAGE -> if (place == vm.places.first()) Icons.Outlined.PhoneAndroid else Icons.Outlined.SdCard
                PhonePlace.Kind.FOLDER -> when (place.label) {
                    "Downloads" -> Icons.Outlined.Download
                    "Camera" -> Icons.Outlined.PhotoCamera
                    "Pictures" -> Icons.Outlined.Image
                    "Movies" -> Icons.Outlined.Movie
                    "Music" -> Icons.Outlined.MusicNote
                    else -> Icons.Outlined.Folder
                }
            }
            Row(
                Modifier.fillMaxWidth().clickable { vm.openPlace(place) }.heightIn(min = 56.dp)
                    .padding(horizontal = OmniSpace.S4),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(OmniSpace.S4)
            ) {
                Icon(icon, null, tint = OmniColors.Muted)
                Text(place.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                if (place.kind == PhonePlace.Kind.STORAGE) {
                    val free = remember(place) { place.root.usableSpace }
                    Text("${formatBytes(free)} free", color = OmniColors.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ItemList(vm: PhoneFilesViewModel, onOpen: (PhoneItem) -> Unit) {
    val folder = vm.folder
    val searchingFor = vm.query.isNotBlank() && !vm.query.startsWith("/")
    if (vm.items.isEmpty()) {
        if (!vm.loading) Text(
            vm.problem ?: if (searchingFor) "Nothing found." else "This folder is empty.",
            Modifier.padding(OmniSpace.S4), color = OmniColors.Muted, style = MaterialTheme.typography.bodyMedium
        )
        return
    }
    // One list state per folder, so going back up lands where you left off.
    key(folder?.path, searchingFor) {
        val spot = if (searchingFor) null else folder?.let { vm.scroll[it.path] }
        val state = rememberLazyListState(spot?.first ?: 0, spot?.second ?: 0)
        DisposableEffect(Unit) {
            onDispose {
                if (folder != null && !searchingFor)
                    vm.scroll[folder.path] = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
            }
        }
        Box(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), state) {
                if (vm.searchCut) item {
                    Text("Showing the first ${vm.items.size} matches.", Modifier.padding(OmniSpace.S4),
                        color = OmniColors.Muted, style = MaterialTheme.typography.bodySmall)
                }
                items(vm.items, key = { it.file.path }) { item ->
                    ItemRow(item, item.file in vm.selected,
                        // Search results come from many folders, so they say which one.
                        where = if (searchingFor) item.file.parent.orEmpty().removePrefix(folder?.path ?: "").removePrefix("/") else null,
                        onTap = { if (vm.selected.isEmpty()) onOpen(item) else vm.toggle(item.file) },
                        onLongPress = { vm.toggle(item.file) })
                }
            }
            VerticalScrollbar(Modifier.align(Alignment.CenterEnd), state)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ItemRow(item: PhoneItem, selected: Boolean, where: String?, onTap: () -> Unit, onLongPress: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth()
            .background(if (selected) OmniColors.Surface3 else Color.Transparent)
            .combinedClickable(onClick = onTap, onLongClick = onLongPress)
            .heightIn(min = 56.dp).padding(horizontal = OmniSpace.S4, vertical = OmniSpace.S1),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(OmniSpace.S3)
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            when {
                selected -> Icon(Icons.Outlined.CheckCircle, "Selected", tint = OmniColors.AccentText)
                !item.isFolder && isImageFile(item.name) -> AsyncImage(item.file, null,
                    Modifier.fillMaxSize().clip(MaterialTheme.shapes.extraSmall).background(OmniColors.Surface2),
                    contentScale = ContentScale.Crop)
                else -> Icon(iconFor(item), null, tint = if (item.isFolder) OmniColors.Text else OmniColors.Muted)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(where?.ifEmpty { "This folder" } ?: dateOf(context, item.modified), color = OmniColors.Muted,
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(
            when {
                !item.isFolder -> sizeText(item.size)
                item.children == null -> "Locked"
                item.children == 1 -> "1 item"
                else -> "${item.children} items"
            },
            color = OmniColors.Muted, style = MaterialTheme.typography.bodySmall
        )
    }
}

private fun iconFor(item: PhoneItem): ImageVector = when {
    item.isFolder -> Icons.Outlined.Folder
    isVideoFile(item.name) -> Icons.Outlined.Movie
    isAudioFile(item.name) -> Icons.Outlined.MusicNote
    isPdfFile(item.name) -> Icons.Outlined.PictureAsPdf
    item.file.extension.lowercase() in setOf("zip", "rar", "7z", "gz", "tar") -> Icons.Outlined.FolderZip
    item.file.extension.equals("apk", true) -> Icons.Outlined.Android
    isTextLike(item.file) -> Icons.Outlined.Description
    else -> Icons.AutoMirrored.Outlined.InsertDriveFile
}

// ---- Bottom bars ----

@Composable
private fun BottomBar(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().background(OmniColors.Surface).padding(horizontal = OmniSpace.S2, vertical = OmniSpace.S1),
    verticalAlignment = Alignment.CenterVertically, content = content
)

/** Icon with its name below, for the selection bar. */
@Composable
private fun BarAction(icon: ImageVector, label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val color = if (enabled) OmniColors.Text else OmniColors.BorderStrong
    Column(modifier.clickable(enabled = enabled, onClick = onClick).padding(vertical = OmniSpace.S2),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = color)
        Text(label, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun SelectionBar(vm: PhoneFilesViewModel, onLeaveSearch: () -> Unit, onDialog: (PhoneDialog) -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val chosen = vm.chosen()
    val files = chosen.map { it.file }
    val single = chosen.singleOrNull()
    val folder = vm.folder
    var menu by remember { mutableStateOf(false) }

    BottomBar {
        val even = Modifier.weight(1f)
        BarAction(Icons.Outlined.ContentCopy, "Copy", even) { vm.pickUp(move = false) }
        BarAction(Icons.Outlined.ContentCut, "Move", even) { vm.pickUp(move = true) }
        BarAction(Icons.Outlined.Delete, "Delete", even) { onDialog(PhoneDialog.Delete(files)) }
        // Android can only share files, not folders.
        BarAction(Icons.Outlined.Share, "Share", even, chosen.isNotEmpty() && chosen.none { it.isFolder }) { share(context, files) }
        Box(even) {
            BarAction(Icons.Outlined.MoreHoriz, "More", Modifier.fillMaxWidth()) { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                @Composable fun option(label: String, onClick: () -> Unit) =
                    DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; onClick() })
                if (single != null) option("Rename") {
                    onDialog(PhoneDialog.Name("Rename", "Rename", single.name) { vm.rename(single.file, it) })
                }
                if (single != null && !single.isFolder) {
                    option("Open with another app") { openWith(context, single.file, choose = true) }
                    option("Open as text") { vm.openText(single.file) { vm.message = "Too big, or not a text file" } }
                    if (single.file.extension.equals("zip", true)) option("Extract") { onDialog(PhoneDialog.Extract(single.file)) }
                }
                if (folder != null) option("Zip") {
                    val name = single?.file?.nameWithoutExtension ?: folder.name.ifEmpty { "Files" }
                    onDialog(PhoneDialog.Name("Zip", "Create zip", "$name.zip") { vm.zip(files, it) })
                }
                if (single != null && vm.query.isNotEmpty()) option("Show in its folder") {
                    onLeaveSearch()
                    single.file.parent?.let(vm::openPath)
                }
                option("Copy path") { clipboard.setText(AnnotatedString(files.joinToString("\n") { it.path })) }
                option("Details") { onDialog(PhoneDialog.Details(chosen)) }
            }
        }
    }
}

/** Shown after Copy or Move until the files are placed somewhere. */
@Composable
private fun ClipBar(vm: PhoneFilesViewModel) {
    val clip = vm.clip ?: return
    BottomBar {
        val items = if (clip.files.size == 1) clip.files[0].name else "${clip.files.size} items"
        Text("${if (clip.move) "Move" else "Copy"} $items", Modifier.weight(1f).padding(start = OmniSpace.S2),
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        OmniButton(onClick = vm::dropClip, variant = OmniButtonVariant.Ghost) { Text("Cancel") }
        OmniButton(onClick = vm::paste, variant = OmniButtonVariant.Primary, enabled = vm.folder != null && vm.query.isEmpty()) {
            Text(if (clip.move) "Move here" else "Paste here")
        }
    }
}

@Composable
private fun WorkBar(vm: PhoneFilesViewModel) {
    val work = vm.work ?: return
    BottomBar {
        Column(Modifier.weight(1f).padding(horizontal = OmniSpace.S2), verticalArrangement = Arrangement.spacedBy(OmniSpace.S1)) {
            Text(work.label, style = MaterialTheme.typography.bodyMedium)
            val fraction = work.fraction
            if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
        }
        OmniButton(onClick = vm::cancelWork, variant = OmniButtonVariant.Ghost) { Text("Cancel") }
    }
}
