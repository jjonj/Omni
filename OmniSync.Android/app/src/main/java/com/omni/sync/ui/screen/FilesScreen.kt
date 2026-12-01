package com.omni.sync.ui.screen

import omni.ui.OmniColors

import com.omni.sync.ui.components.OmniFormField
import com.omni.sync.ui.components.OmniPanel
import omni.ui.OmniIconButton

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import com.omni.sync.viewmodel.BulkFileOperation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Context
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.omni.sync.data.model.FileSystemEntry
import com.omni.sync.viewmodel.FilesViewModel
import com.omni.sync.utils.isAudioFile
import com.omni.sync.utils.isImageFile
import com.omni.sync.utils.isPdfFile
import com.omni.sync.utils.isVideoFile
import java.text.SimpleDateFormat
import java.util.Locale
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.filled.Add
import androidx.activity.compose.BackHandler
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.unit.sp
import com.omni.sync.ui.components.VerticalScrollbar
import com.omni.sync.ui.components.DirectoryPickerDialog
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(
    modifier: Modifier = Modifier,
    filesViewModel: FilesViewModel = viewModel(),
    parentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val currentPath by filesViewModel.currentPath.collectAsState()
    val fileSystemEntries by filesViewModel.fileSystemEntries.collectAsState()
    val bookmarks by filesViewModel.bookmarks.collectAsState()
    val isLoading by filesViewModel.isLoading.collectAsState()
    val searchQuery by filesViewModel.searchQuery.collectAsState()
    val errorMessage by filesViewModel.errorMessage.collectAsState()
    val pendingEditPaths by filesViewModel.pendingEditPaths.collectAsState()
    val recentlyChangedPaths by filesViewModel.recentlyChangedPaths.collectAsState()
    val cachedPaths by filesViewModel.cachedPaths.collectAsState()

    val isGitRepo by filesViewModel.isGitRepo.collectAsState()
    val gitLog by filesViewModel.gitLog.collectAsState()
    val commitDiff by filesViewModel.commitDiff.collectAsState()
    val isGitLoading by filesViewModel.isGitLoading.collectAsState()

    var showGitDialog by remember { mutableStateOf(false) }
    var showDiffDialog by remember { mutableStateOf(false) }

    val sessions by filesViewModel.signalRClient.aiSessions.collectAsState()
    val selectedPid by filesViewModel.signalRClient.selectedPid.collectAsState()
    val activeSessionName = sessions[selectedPid]

    var showBookmarksList by remember { mutableStateOf(false) }
    var showCachesList by remember { mutableStateOf(false) }
    var showCreateFileDialog by remember { mutableStateOf(false) }
    var newFileName by remember { mutableStateOf("") }
    
    var showPasswordDialog by remember { mutableStateOf(false) }
    var passwordInput by remember { mutableStateOf("") }
    var passwordTargetEntry by remember { mutableStateOf<FileSystemEntry?>(null) }
    var passwordAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    var showCopyDialog by remember { mutableStateOf(false) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var sourceEntry by remember { mutableStateOf<FileSystemEntry?>(null) }
    var bulkDestinationEntries by remember { mutableStateOf<List<FileSystemEntry>>(emptyList()) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showBulkActions by remember { mutableStateOf(false) }
    var showBulkDeleteConfirmation by remember { mutableStateOf(false) }
    var showBulkDownloadDialog by remember { mutableStateOf(false) }
    var bulkEncrypt by remember { mutableStateOf(false) }
    val bulkEntries = fileSystemEntries.filter { it.path in selectedPaths }
    val selectionMode = selectedPaths.isNotEmpty()
    val remoteSelection = bulkEntries.isNotEmpty() && bulkEntries.all { !it.path.contains("downloaded_videos") }
    val remoteFiles = bulkEntries.filter { !it.isDirectory }
    val bulkBusy by filesViewModel.isBulkOperationRunning.collectAsState()
    val bulkProgress by filesViewModel.bulkOperationProgress.collectAsState()

    fun toggleSelection(entry: FileSystemEntry) {
        if (entry.name == ".." || entry.path.startsWith("VIRTUAL_") ||
            (entry.path.length <= 3 && entry.path.contains(':'))) return
        selectedPaths = if (entry.path in selectedPaths) selectedPaths - entry.path else selectedPaths + entry.path
        if (selectedPaths.isEmpty()) showBulkActions = false
    }

    // Selections belong to one visible listing, never to a previously visited folder/search.
    LaunchedEffect(currentPath, searchQuery) {
        selectedPaths = emptySet()
        showBulkActions = false
    }

    // Handle back press to navigate up or close panels
    val isKeyboardVisible = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0

    BackHandler(enabled = !isKeyboardVisible && ((currentPath.isNotEmpty() && currentPath != "/") || showBookmarksList || showCachesList || showCopyDialog || showMoveDialog || selectionMode)) {
        if (showBookmarksList) {
            showBookmarksList = false
        } else if (showCachesList) {
            showCachesList = false
        } else if (showCopyDialog) {
            showCopyDialog = false
        } else if (showMoveDialog) {
            showMoveDialog = false
        } else if (selectionMode) {
            selectedPaths = emptySet()
            showBulkActions = false
        } else {
            filesViewModel.loadDirectory(getParentPath(currentPath))
        }
    }

    // Download-specific states
    val isDownloading by filesViewModel.isDownloading.collectAsState()
    val downloadingFile by filesViewModel.downloadingFile.collectAsState()
    val downloadProgress by filesViewModel.downloadProgress.collectAsState()
    val downloadingSpeed by filesViewModel.downloadingSpeed.collectAsState()
    val downloadErrorMessage by filesViewModel.downloadErrorMessage.collectAsState()

    val context = LocalContext.current // Get context for Toast

    val listState = rememberLazyListState()
    
    // Restore scroll position when currentPath changes
    LaunchedEffect(currentPath) {
        val (index, offset) = filesViewModel.getScrollPosition(currentPath)
        listState.scrollToItem(index, offset)
    }

    // Save scroll position when navigating away or scrolling
    DisposableEffect(currentPath) {
        onDispose {
            filesViewModel.saveScrollPosition(currentPath, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
    }

    LaunchedEffect(Unit) {
        if (currentPath.isEmpty() && filesViewModel.mainViewModel.pendingNavigationPath.value == null) {
            filesViewModel.loadDirectory("")
        }
    }

    Scaffold(
        topBar = {
            var showHeaderMenu by remember { mutableStateOf(false) }
            TopAppBar(
                title = { 
                    Box {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AutoResizingText(
                                text = "Files: ${currentPath.ifEmpty { "/" }}",
                                modifier = Modifier.combinedClickable(
                                    onClick = { },
                                    onLongClick = { showHeaderMenu = true }
                                )
                            )
                            if (isGitRepo) {
                                Spacer(Modifier.width(8.dp))
                                OmniIconButton(onClick = { showGitDialog = true }) {
                                    Icon(
                                        imageVector = Icons.Default.Menu, // Using Menu as placeholder for branch/git icon
                                        contentDescription = "Git Log",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                        DropdownMenu(
                            expanded = showHeaderMenu,
                            onDismissRequest = { showHeaderMenu = false }
                        ) {
                            if (currentPath.isNotEmpty() && currentPath != "/") {
                                if (isGitRepo) {
                                    DropdownMenuItem(
                                        text = { Text("View Git Log") },
                                        onClick = {
                                            showHeaderMenu = false
                                            showGitDialog = true
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Copy Path to Clipboard") },
                                    onClick = {
                                        showHeaderMenu = false
                                        filesViewModel.copyPathToClipboard(currentPath)
                                        Toast.makeText(context, "Path copied to clipboard", Toast.LENGTH_SHORT).show()
                                    }
                                )
                                if (selectedPid != -1 && activeSessionName != null) {
                                     DropdownMenuItem(
                                        text = { Text("AI: Add dir to $activeSessionName") },
                                        onClick = {
                                            showHeaderMenu = false
                                            filesViewModel.signalRClient.sendAiMessage("/dir add $currentPath")
                                            Toast.makeText(context, "Added to $activeSessionName", Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Open folder in AI chat") },
                                    onClick = {
                                        showHeaderMenu = false
                                        filesViewModel.mainViewModel.navigateTo(com.omni.sync.viewmodel.AppScreen.AGENTS)
                                        filesViewModel.signalRClient.sendAiMessage("/dir add $currentPath")
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("CLI Here") },
                                    onClick = {
                                        showHeaderMenu = false
                                        filesViewModel.openCliHere(FileSystemEntry("", currentPath, true, 0, java.util.Date()))
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Cache Whole Folder") },
                                    onClick = {
                                        showHeaderMenu = false
                                        filesViewModel.cacheFolderRecursive(FileSystemEntry("", currentPath, true, 0, java.util.Date()))
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text(if (filesViewModel.isBookmarked(currentPath)) "Remove Bookmark" else "Add Bookmark") },
                                    onClick = {
                                        showHeaderMenu = false
                                        filesViewModel.bookmarkCurrentDirectory()
                                    }
                                )
                            }
                        }
                    }
                },
                navigationIcon = {
                    if (showBookmarksList) {
                        OmniIconButton(onClick = { showBookmarksList = false }) {
                            Icon(Icons.Default.Close, "Close Bookmarks")
                        }
                    } else if (currentPath.isNotEmpty() && currentPath != "/") {
                        OmniIconButton(onClick = { filesViewModel.loadDirectory(getParentPath(currentPath)) }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                        }
                    }
                },
                actions = {
                    if (currentPath.isNotEmpty() && currentPath != "/") {
                        OmniIconButton(onClick = { filesViewModel.bookmarkCurrentDirectory() }) {
                            Icon(
                                if (filesViewModel.isBookmarked(currentPath)) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = "Bookmark Current Folder"
                            )
                        }
                    }
                    OmniIconButton(onClick = { filesViewModel.loadDirectory("") }) {
                        Icon(Icons.Default.Home, contentDescription = "Home")
                    }
                    OmniIconButton(onClick = { filesViewModel.loadDirectory(currentPath) }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                }
            )
        },
        floatingActionButton = {
            if (currentPath.isNotEmpty() && !showBookmarksList && !showCachesList) {
                FloatingActionButton(
                    onClick = { showCreateFileDialog = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ) {
                    Icon(imageVector = Icons.Default.Add, contentDescription = "Create New File")
                }
            }
        },
        bottomBar = {
            // --- Compact Bookmarks Area (Bottom, always visible) ---
            Surface(
                tonalElevation = 2.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                Column {
                    HorizontalDivider()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(end = 8.dp)
                    ) {
                        OmniIconButton(onClick = { 
                            showBookmarksList = !showBookmarksList
                            if (showBookmarksList) showCachesList = false
                        }) {
                            Icon(if (showBookmarksList) Icons.Default.Close else Icons.Default.Menu, contentDescription = "Manage Bookmarks")
                        }
                        OmniIconButton(onClick = { 
                            showCachesList = !showCachesList
                            if (showCachesList) showBookmarksList = false
                        }) {
                            Icon(if (showCachesList) Icons.Default.Close else Icons.Default.Storage, contentDescription = "Manage Caches")
                        }
                        if (bookmarks.isEmpty()) {
                            Text(
                                "No bookmarks yet", 
                                style = MaterialTheme.typography.bodySmall, 
                                modifier = Modifier.weight(1f).padding(8.dp),
                                color = MaterialTheme.colorScheme.outline
                            )
                        } else {
                            LazyRow(
                                modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(bookmarks) { bookmark ->
                                    InputChip(
                                        selected = currentPath == bookmark.path,
                                        onClick = { 
                                            if (bookmark.isDirectory) {
                                                filesViewModel.loadDirectory(bookmark.path)
                                            } else {
                                                filesViewModel.openForEditing(bookmark)
                                            }
                                        },
                                        label = { Text(bookmark.name, maxLines = 1) },
                                        leadingIcon = { 
                                            Icon(
                                                if (bookmark.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile, 
                                                null, 
                                                modifier = Modifier.size(16.dp)
                                            ) 
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        modifier = modifier.fillMaxSize().padding(bottom = parentPadding.calculateBottomPadding())
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(top = innerPadding.calculateTopPadding(), bottom = innerPadding.calculateBottomPadding())
                .fillMaxSize()
        ) {
            // --- Search Bar ---
            OmniFormField(
                value = searchQuery,
                onValueChange = { newText ->
                    val wasPaste = newText.length - searchQuery.length >= 3
                    filesViewModel.performSearch(newText)
                    if (wasPaste && filesViewModel.isAbsoluteSearchPath(newText)) {
                        filesViewModel.openSearchPath(newText)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                placeholder = { Text("Search or paste a file/folder path...") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    if (filesViewModel.isAbsoluteSearchPath(searchQuery)) filesViewModel.openSearchPath(searchQuery)
                }),
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (filesViewModel.isAbsoluteSearchPath(searchQuery)) {
                        OmniButton(onClick = { filesViewModel.openSearchPath(searchQuery) }, variant = OmniButtonVariant.Ghost) { Text("Go") }
                    } else if (searchQuery.isNotEmpty()) {
                        OmniIconButton(onClick = { filesViewModel.performSearch("") }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )

            if (selectionMode) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, tonalElevation = 2.dp) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OmniIconButton(onClick = { selectedPaths = emptySet(); showBulkActions = false }) {
                            Icon(Icons.Default.Close, contentDescription = "Exit selection")
                        }
                        Text("${bulkEntries.size} selected", modifier = Modifier.weight(1f))
                        OmniButton(onClick = {
                            val selectable = fileSystemEntries.filter { it.name != ".." &&
                                !it.path.startsWith("VIRTUAL_") &&
                                !(it.path.length <= 3 && it.path.contains(':')) }.map { it.path }.toSet()
                            selectedPaths = if (selectedPaths.size == selectable.size) emptySet() else selectable
                        },
                            variant = OmniButtonVariant.Ghost) { Text("All") }
                        Box {
                            OmniButton(onClick = { showBulkActions = true }, enabled = !bulkBusy) {
                                Text("Actions")
                            }
                            DropdownMenu(expanded = showBulkActions, onDismissRequest = { showBulkActions = false }) {
                                if (remoteSelection) {
                                    DropdownMenuItem(text = { Text("Copy to...") }, onClick = {
                                        bulkDestinationEntries = bulkEntries.toList()
                                        showCopyDialog = true
                                        showBulkActions = false
                                    })
                                    DropdownMenuItem(text = { Text("Move to...") }, onClick = {
                                        bulkDestinationEntries = bulkEntries.toList()
                                        showMoveDialog = true
                                        showBulkActions = false
                                    })
                                    if (remoteFiles.isNotEmpty()) {
                                        DropdownMenuItem(text = { Text("Download to App (${remoteFiles.size})") }, onClick = {
                                            showBulkActions = false
                                            showBulkDownloadDialog = true
                                        })
                                    }
                                    if (bulkEntries.all { !it.isDirectory }) {
                                        DropdownMenuItem(text = { Text("Duplicate") }, onClick = {
                                            showBulkActions = false
                                            filesViewModel.performBulkFileOperation(bulkEntries, BulkFileOperation.DUPLICATE)
                                            selectedPaths = emptySet()
                                        })
                                    }
                                    if (bulkEntries.any { it.isDirectory }) {
                                        DropdownMenuItem(text = { Text("Cache selected folders") }, onClick = {
                                            showBulkActions = false
                                            bulkEntries.filter { it.isDirectory }.forEach(filesViewModel::cacheFolderRecursive)
                                            selectedPaths = emptySet()
                                        })
                                    }
                                    DropdownMenuItem(text = { Text("Open on PC") }, onClick = {
                                        showBulkActions = false
                                        bulkEntries.forEach(filesViewModel::openFileOnPC)
                                        selectedPaths = emptySet()
                                    })
                                }
                                DropdownMenuItem(text = { Text("Copy paths") }, onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Paths", bulkEntries.joinToString("\n") { it.path }))
                                    showBulkActions = false
                                })
                                DropdownMenuItem(text = { Text("Add bookmarks") }, onClick = {
                                    bulkEntries.filterNot { filesViewModel.isBookmarked(it.path) }.forEach(filesViewModel::toggleBookmark)
                                    showBulkActions = false
                                })
                                DropdownMenuItem(text = { Text("Remove bookmarks") }, onClick = {
                                    bulkEntries.filter { filesViewModel.isBookmarked(it.path) }.forEach(filesViewModel::toggleBookmark)
                                    showBulkActions = false
                                })
                                DropdownMenuItem(text = { Text("Delete (${bulkEntries.size})") }, onClick = {
                                    showBulkActions = false
                                    showBulkDeleteConfirmation = true
                                })
                            }
                        }
                    }
                }
            }
            if (bulkBusy && bulkProgress != null) {
                Text(bulkProgress!!, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (isLoading || isDownloading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (isDownloading && downloadingFile != null) {
                    Text(
                        text = "Downloading ${downloadingFile?.name}: $downloadProgress% (${downloadingSpeed})",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            errorMessage?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(8.dp)
                )
            }
            downloadErrorMessage?.let {
                Text(
                    text = it,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(8.dp)
                )
            }


            if (fileSystemEntries.isEmpty() && !isLoading && errorMessage == null && !isDownloading) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Text("No files found.")
                }
            } else {
                Box(modifier = Modifier.weight(1f)) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        items(fileSystemEntries) { entry ->
                            val hasPendingEdit = !entry.isDirectory && pendingEditPaths.contains(entry.path)
                            val isRecentlyChanged = recentlyChangedPaths.contains(entry.path)
                            FileSystemEntryItem(
                                entry = entry,
                                activeSessionName = activeSessionName,
                                isSearching = searchQuery.isNotEmpty(),
                                isBookmarked = filesViewModel.isBookmarked(entry.path),
                                hasPendingEdit = hasPendingEdit,
                                isRecentlyChanged = isRecentlyChanged,
                                isSelectionMode = selectionMode,
                                isSelected = entry.path in selectedPaths,
                                onSelect = { toggleSelection(it) },
                                onSelectionActions = { showBulkActions = true },
                                formatFileSize = { filesViewModel.formatFileSize(it) },
                                onBookmarkToggle = { filesViewModel.toggleBookmark(it) },
                                onAddToSession = { entry, name ->
                                    filesViewModel.signalRClient.sendAiMessage("/dir add ${entry.path}")
                                    Toast.makeText(context, "Added to $name", Toast.LENGTH_SHORT).show()
                                },
                                onClick = { clickedEntry ->
                                    if (selectionMode) {
                                        toggleSelection(clickedEntry)
                                    } else if (clickedEntry.isDirectory) {
                                        if (clickedEntry.path == "VIRTUAL_ENCRYPTED") {
                                            if (filesViewModel.isGlobalPasswordSet()) {
                                                passwordAction = { filesViewModel.loadDirectory(clickedEntry.path) }
                                                showPasswordDialog = true
                                            } else {
                                                // First time setup handled in dialog
                                                passwordTargetEntry = clickedEntry
                                                showPasswordDialog = true
                                            }
                                        } else {
                                            filesViewModel.loadDirectory(clickedEntry.path)
                                        }
                                    } else {
                                        val encryptedVideo = filesViewModel.findEncryptedVideo(clickedEntry)
                                        when {
                                            encryptedVideo != null -> {
                                                val cachedPassword = filesViewModel.getVerifiedPassword()
                                                if (cachedPassword != null) {
                                                    filesViewModel.openDownloadedFile(encryptedVideo, cachedPassword)
                                                } else {
                                                    passwordAction = {
                                                        filesViewModel.openDownloadedFile(encryptedVideo, filesViewModel.getVerifiedPassword())
                                                    }
                                                    showPasswordDialog = true
                                                }
                                            }
                                            clickedEntry.name.lowercase().endsWith(".flv") -> {
                                                Toast.makeText(context, "FLV format not supported by player", Toast.LENGTH_SHORT).show()
                                            }
                                            isVideoFile(clickedEntry.name) -> {
                                                val playlist = fileSystemEntries.filter { isVideoFile(it.name) }.map { it.path }
                                                filesViewModel.mainViewModel.playVideo(clickedEntry.path, playlist)
                                            }
                                            isImageFile(clickedEntry.name) -> {
                                                val playlist = fileSystemEntries.filter { isImageFile(it.name) }.map { it.path }
                                                filesViewModel.mainViewModel.viewImages(clickedEntry.path, playlist)
                                            }
                                            isPdfFile(clickedEntry.name) || isAudioFile(clickedEntry.name) ||
                                                clickedEntry.path.contains("downloaded_videos") -> {
                                                filesViewModel.handleFileOpen(clickedEntry)
                                            }
                                            else -> {
                                                filesViewModel.openForEditing(clickedEntry)
                                            }
                                        }
                                    }
                                },
                                onLongClick = { clickedEntry ->
                                    filesViewModel.openFileOnPC(clickedEntry)
                                    Toast.makeText(context, "Opening ${clickedEntry.name} on PC", Toast.LENGTH_SHORT).show()
                                },
                                onDownloadAndOpen = { clickedEntry ->
                                    filesViewModel.handleFileOpen(clickedEntry)
                                },
                                onOpenFolder = { path ->
                                    filesViewModel.loadDirectory(path)
                                },
                                onOpenInAiChat = { entry ->
                                    filesViewModel.mainViewModel.navigateTo(com.omni.sync.viewmodel.AppScreen.AGENTS)
                                    filesViewModel.signalRClient.sendAiMessage("/dir add ${entry.path}")
                                },
                                onDuplicate = { entry ->
                                    filesViewModel.duplicateFile(entry)
                                },
                                onCliHere = { entry ->
                                    filesViewModel.openCliHere(entry)
                                },
                                onCacheFolderRecursive = { entry ->
                                    filesViewModel.cacheFolderRecursive(entry)
                                },
                                onDownloadVideo = { entry, isEncrypted ->
                                    if (isEncrypted) {
                                        val cachedPassword = filesViewModel.getVerifiedPassword()
                                        if (cachedPassword != null) {
                                            filesViewModel.downloadVideoWithGlobalPassword(entry, cachedPassword, true)
                                        } else if (filesViewModel.isGlobalPasswordSet()) {
                                            passwordAction = { 
                                                filesViewModel.downloadVideoWithGlobalPassword(entry, filesViewModel.getVerifiedPassword(), true)
                                            }
                                            passwordTargetEntry = entry
                                            showPasswordDialog = true
                                        } else {
                                            // First time setup handled in dialog
                                            passwordTargetEntry = entry
                                            showPasswordDialog = true
                                        }
                                    } else {
                                        filesViewModel.downloadVideoWithGlobalPassword(entry, null, false)
                                    }
                                },
                                onDeleteByPath = { path ->
                                    filesViewModel.deleteByPath(path)
                                },
                                onDeleteAllEncrypted = {
                                    filesViewModel.deleteAllEncrypted()
                                },
                                onCopyTo = { entry ->
                                    sourceEntry = entry
                                    showCopyDialog = true
                                },
                                onMoveTo = { entry ->
                                    sourceEntry = entry
                                    showMoveDialog = true
                                },
                                onViewGitLog = { entry ->
                                    filesViewModel.loadGitLog(entry.path)
                                    showGitDialog = true
                                }
                            )
                        }
                    }
                    
                    VerticalScrollbar(
                        state = listState,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 2.dp, top = 4.dp, bottom = 4.dp)
                    )
                }
            }

            // --- Bookmarks Management List (Toggleable) - Moved to bottom ---
            if (showBookmarksList && bookmarks.isNotEmpty()) {
                OmniPanel(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Manage Bookmarks", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            OmniIconButton(onClick = { showBookmarksList = false }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Default.Close, null)
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        bookmarks.forEach { bookmark ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    if (bookmark.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile, 
                                    null, 
                                    modifier = Modifier.size(16.dp), 
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(bookmark.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                
                                OmniIconButton(onClick = { filesViewModel.moveBookmarkUp(bookmark) }, modifier = Modifier.size(24.dp)) {
                                    Icon(Icons.Default.KeyboardArrowUp, null)
                                }
                                OmniIconButton(onClick = { filesViewModel.moveBookmarkDown(bookmark) }, modifier = Modifier.size(24.dp)) {
                                    Icon(Icons.Default.KeyboardArrowDown, null)
                                }
                                OmniIconButton(onClick = { filesViewModel.removeBookmark(bookmark) }, modifier = Modifier.size(24.dp)) {
                                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }

            if (showCachesList) {
                OmniPanel(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("Manage Caches", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            OmniButton(onClick = { filesViewModel.clearAllCaches() }, variant = OmniButtonVariant.Ghost) {
                                Text("Clear All", color = MaterialTheme.colorScheme.error)
                            }
                            OmniIconButton(onClick = { showCachesList = false }, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Default.Close, null)
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        if (cachedPaths.isEmpty()) {
                            Text("No items cached", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                        }
                        LazyColumn(modifier = Modifier.heightIn(max = 200.dp)) {
                            items(cachedPaths) { path ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Storage, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.secondary)
                                    Spacer(Modifier.width(8.dp))
                                    Text(path, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    
                                    OmniIconButton(onClick = { filesViewModel.uncachePath(path) }, modifier = Modifier.size(24.dp)) {
                                        Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateFileDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFileDialog = false },
            title = { Text("Create New File") },
            text = {
                OmniFormField(
                    value = newFileName,
                    onValueChange = { newFileName = it },
                    label = { Text("Filename (e.g. note.txt)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                OmniButton(
                    onClick = {
                        if (newFileName.isNotBlank()) {
                            filesViewModel.createNewFile(newFileName)
                            showCreateFileDialog = false
                            newFileName = ""
                        }
                    },
                    variant = OmniButtonVariant.Primary
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                OmniButton(onClick = { showCreateFileDialog = false }, variant = OmniButtonVariant.Ghost) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showPasswordDialog) {
        AlertDialog(
            onDismissRequest = { showPasswordDialog = false; passwordInput = ""; passwordTargetEntry = null; passwordAction = null },
            title = { 
                if (filesViewModel.isGlobalPasswordSet()) Text("Enter Password")
                else Text("Create drive")
            },
            text = {
                Column {
                    if (!filesViewModel.isGlobalPasswordSet()) {
                        Text("Name: Add...", style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    OmniFormField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        label = { Text("Password") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                OmniButton(
                    onClick = {
                        if (filesViewModel.isGlobalPasswordSet()) {
                            if (filesViewModel.verifyGlobalPassword(passwordInput)) {
                                passwordAction?.invoke()
                                passwordAction = null
                                showPasswordDialog = false
                                passwordInput = ""
                            } else {
                                Toast.makeText(context, "Incorrect Password", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            if (passwordInput.isNotBlank()) {
                                filesViewModel.setGlobalPassword(null, passwordInput)
                                passwordAction?.invoke()
                                passwordAction = null
                                if (passwordTargetEntry != null) {
                                    filesViewModel.loadDirectory(passwordTargetEntry!!.path)
                                }
                                showPasswordDialog = false
                                passwordInput = ""
                            }
                        }
                    },
                    variant = OmniButtonVariant.Primary
                ) {
                    Text("Confirm")
                }
            },
            dismissButton = {
                OmniButton(onClick = { showPasswordDialog = false; passwordInput = ""; passwordTargetEntry = null; passwordAction = null }, variant = OmniButtonVariant.Ghost) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showBulkDeleteConfirmation) {
        AlertDialog(
            onDismissRequest = { showBulkDeleteConfirmation = false },
            title = { Text("Delete ${bulkEntries.size} selected items?") },
            text = { Text("Selected files and folders will be permanently deleted. This cannot be undone.") },
            confirmButton = {
                OmniButton(
                    onClick = {
                        showBulkDeleteConfirmation = false
                        filesViewModel.performBulkFileOperation(bulkEntries.toList(), BulkFileOperation.DELETE)
                        selectedPaths = emptySet()
                    },
                    variant = OmniButtonVariant.Danger) { Text("Delete") }
            },
            dismissButton = { OmniButton(onClick = { showBulkDeleteConfirmation = false }, variant = OmniButtonVariant.Ghost) { Text("Cancel") } }
        )
    }

    if (showBulkDownloadDialog) {
        AlertDialog(
            onDismissRequest = { showBulkDownloadDialog = false },
            title = { Text("Download to App") },
            text = {
                Column {
                    Text("Download ${remoteFiles.size} selected files into app storage?")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = bulkEncrypt, onCheckedChange = { bulkEncrypt = it })
                        Text("Encrypt with global password")
                    }
                }
            },
            confirmButton = {
                OmniButton(onClick = {
                    showBulkDownloadDialog = false
                    val entries = remoteFiles.toList()
                    if (bulkEncrypt && (!filesViewModel.isGlobalPasswordSet() || filesViewModel.getVerifiedPassword() == null)) {
                        passwordAction = {
                            filesViewModel.downloadFilesToApp(entries, filesViewModel.getVerifiedPassword(), true)
                            selectedPaths = emptySet()
                        }
                        showPasswordDialog = true
                    } else {
                        filesViewModel.downloadFilesToApp(entries, filesViewModel.getVerifiedPassword(), bulkEncrypt)
                        selectedPaths = emptySet()
                    }
                },
                    variant = OmniButtonVariant.Primary) { Text("Download") }
            },
            dismissButton = { OmniButton(onClick = { showBulkDownloadDialog = false }, variant = OmniButtonVariant.Ghost) { Text("Cancel") } }
        )
    }

    if (showCopyDialog && (sourceEntry != null || bulkDestinationEntries.isNotEmpty())) {
        val isConnectedState by filesViewModel.mainViewModel.isConnected.collectAsState()
        DirectoryPickerDialog(
            signalRClient = filesViewModel.signalRClient,
            isConnected = isConnectedState,
            onDismiss = { showCopyDialog = false; bulkDestinationEntries = emptyList(); sourceEntry = null },
            onConfirm = { destDir, _ ->
                showCopyDialog = false
                val separator = if (destDir.contains("/")) "/" else "\\"
                val entryName = sourceEntry?.name ?: ""
                val destPath = if (destDir.endsWith(separator)) "${destDir}${entryName}" else "${destDir}${separator}${entryName}"
                if (bulkDestinationEntries.isNotEmpty()) {
                    filesViewModel.performBulkFileOperation(bulkDestinationEntries, BulkFileOperation.COPY, destDir)
                    bulkDestinationEntries = emptyList()
                    selectedPaths = emptySet()
                } else {
                    filesViewModel.copyFile(sourceEntry!!.path, destPath)
                }
                sourceEntry = null
            }
        )
    }

    if (showMoveDialog && (sourceEntry != null || bulkDestinationEntries.isNotEmpty())) {
        val isConnectedState by filesViewModel.mainViewModel.isConnected.collectAsState()
        DirectoryPickerDialog(
            signalRClient = filesViewModel.signalRClient,
            isConnected = isConnectedState,
            onDismiss = { showMoveDialog = false; bulkDestinationEntries = emptyList(); sourceEntry = null },
            onConfirm = { destDir, _ ->
                showMoveDialog = false
                val separator = if (destDir.contains("/")) "/" else "\\"
                val entryName = sourceEntry?.name ?: ""
                val destPath = if (destDir.endsWith(separator)) "${destDir}${entryName}" else "${destDir}${separator}${entryName}"
                if (bulkDestinationEntries.isNotEmpty()) {
                    filesViewModel.performBulkFileOperation(bulkDestinationEntries, BulkFileOperation.MOVE, destDir)
                    bulkDestinationEntries = emptyList()
                    selectedPaths = emptySet()
                } else {
                    filesViewModel.moveFile(sourceEntry!!.path, destPath)
                }
                sourceEntry = null
            }
        )
    }

    if (showGitDialog) {
        AlertDialog(
            onDismissRequest = { showGitDialog = false },
            title = { Text("Git Log: ${currentPath.substringAfterLast("\\").substringAfterLast("/")}") },
            text = {
                Box(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    if (isGitLoading) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    } else if (gitLog.isNullOrBlank()) {
                        Text("No log available or error loading.")
                    } else {
                        val commits = gitLog!!.split("\n").filter { it.isNotBlank() }
                        LazyColumn {
                            items(commits) { commitLine ->
                                // Format: "hash|author|relative_date|subject"
                                val parts = commitLine.removeSurrounding("\"").split("|")
                                if (parts.size >= 4) {
                                    val hash = parts[0]
                                    val author = parts[1]
                                    val date = parts[2]
                                    val subject = parts[3]
                                    
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { 
                                                filesViewModel.loadCommitDiff(currentPath, hash)
                                                showDiffDialog = true
                                            }
                                            .padding(vertical = 8.dp)
                                    ) {
                                        Text(subject, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Row {
                                            Text(author, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                            Spacer(Modifier.width(8.dp))
                                            Text(date, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                                        }
                                        Text(hash.take(8), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                                        HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                OmniButton(onClick = { showGitDialog = false }, variant = OmniButtonVariant.Primary) {
                    Text("Close")
                }
            }
        )
    }

    if (showDiffDialog) {
        AlertDialog(
            onDismissRequest = { showDiffDialog = false },
            title = { Text("Commit Diff") },
            text = {
                Box(modifier = Modifier.fillMaxWidth().heightIn(max = 500.dp)) {
                    if (isGitLoading) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    } else if (commitDiff.isNullOrBlank()) {
                        Text("No diff available.")
                    } else {
                        LazyColumn {
                            val lines = commitDiff!!.split("\n")
                            items(lines) { line ->
                                val color = when {
                                    line.startsWith("+") && !line.startsWith("+++") -> OmniColors.Ok.copy(alpha = .12f)
                                    line.startsWith("-") && !line.startsWith("---") -> OmniColors.Bad.copy(alpha = .12f)
                                    line.startsWith("@@") -> OmniColors.Info.copy(alpha = .12f)
                                    else -> Color.Transparent
                                }
                                val textColor = when {
                                    line.startsWith("+") && !line.startsWith("+++") -> OmniColors.Ok
                                    line.startsWith("-") && !line.startsWith("---") -> OmniColors.Bad
                                    line.startsWith("@@") -> OmniColors.Info
                                    else -> MaterialTheme.colorScheme.onSurface
                                }
                                
                                Text(
                                    text = line,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(color)
                                        .padding(horizontal = 4.dp),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                    ),
                                    color = textColor
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                OmniButton(onClick = { showDiffDialog = false }, variant = OmniButtonVariant.Primary) {
                    Text("Back")
                }
            }
        )
    }
}

// Add this at the bottom of the file or in a separate file if preferred
@Composable
fun AutoResizingText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    targetTextSize: androidx.compose.ui.unit.TextUnit = MaterialTheme.typography.titleMedium.fontSize
) {
    var textSize by remember { mutableStateOf(targetTextSize) }
    var readyToDraw by remember { mutableStateOf(false) }

    Text(
        text = text,
        color = color,
        maxLines = 2,
        style = MaterialTheme.typography.titleMedium,
        fontSize = textSize,
        lineHeight = textSize * 1.1f,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.drawWithContent {
            if (readyToDraw) drawContent()
        },
        onTextLayout = { textLayoutResult ->
            if (textLayoutResult.didOverflowHeight || textLayoutResult.didOverflowWidth) {
                if (textSize.value > 8f) { // Scale down until 8sp
                    textSize = (textSize.value * 0.9f).sp
                } else {
                    readyToDraw = true
                }
            } else {
                readyToDraw = true
            }
        }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FileSystemEntryItem(
    entry: FileSystemEntry, 
    activeSessionName: String? = null,
    onAddToSession: (FileSystemEntry, String) -> Unit = { _, _ -> },
    isSearching: Boolean = false,
    isBookmarked: Boolean = false,
    hasPendingEdit: Boolean = false,
    isRecentlyChanged: Boolean = false,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onSelect: (FileSystemEntry) -> Unit = {},
    onSelectionActions: () -> Unit = {},
    formatFileSize: (Long) -> String = { "" },
    onBookmarkToggle: (FileSystemEntry) -> Unit = {},
    onClick: (FileSystemEntry) -> Unit, 
    onLongClick: (FileSystemEntry) -> Unit,
    onDownloadAndOpen: (FileSystemEntry) -> Unit = {},
    onOpenFolder: (String) -> Unit = {},
    onOpenInAiChat: (FileSystemEntry) -> Unit = {},
    onDuplicate: (FileSystemEntry) -> Unit = {},
    onCliHere: (FileSystemEntry) -> Unit = {},
    onCacheFolderRecursive: (FileSystemEntry) -> Unit = {},
    onDownloadVideo: (FileSystemEntry, Boolean) -> Unit = { _, _ -> },
    onDeleteByPath: (String) -> Unit = {},
    onDeleteAllEncrypted: () -> Unit = {},
    onCopyTo: (FileSystemEntry) -> Unit = {},
    onMoveTo: (FileSystemEntry) -> Unit = {},
    onViewGitLog: (FileSystemEntry) -> Unit = {}
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    var showDownloadDialog by remember { mutableStateOf(false) }
    var showDeleteConfirmation by remember { mutableStateOf(false) }

    val flashColor by androidx.compose.animation.animateColorAsState(
        targetValue = if (isRecentlyChanged) MaterialTheme.colorScheme.tertiaryContainer else Color.Transparent,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 500)
    )

    Box(modifier = Modifier.background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else flashColor, RoundedCornerShape(8.dp))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { if (isSelectionMode) onSelect(entry) else onClick(entry) },
                    onLongClick = {
                        if (isSelectionMode) onSelectionActions() else showMenu = true
                    }
                )
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val icon = when {
                entry.isDirectory -> Icons.Default.Folder
                isVideoFile(entry.name) -> Icons.Default.InsertDriveFile
                isAudioFile(entry.name) -> Icons.Default.InsertDriveFile
                isImageFile(entry.name) -> Icons.Default.InsertDriveFile
                isPdfFile(entry.name) -> Icons.Default.InsertDriveFile
                else -> Icons.Default.InsertDriveFile
            }

            // The leftmost icon alone starts selection; long-pressing the row otherwise
            // preserves its original single-file menu. Once selecting, long-press opens bulk actions.
            Box(
                modifier = Modifier.size(40.dp).combinedClickable(
                    onClick = { if (isSelectionMode) onSelect(entry) else onClick(entry) },
                    onLongClick = { if (isSelectionMode) onSelectionActions() else onSelect(entry) }
                ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isSelected) Icons.Default.CheckCircle else if (isSelectionMode) Icons.Default.RadioButtonUnchecked else icon,
                    contentDescription = if (isSelected) "Selected" else if (isSelectionMode) "Select" else "Long press to select",
                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(24.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                val displayName = if (!entry.isDirectory && hasPendingEdit) entry.name + " *" else entry.name
                Text(text = displayName, style = MaterialTheme.typography.bodyLarge)
                if (isSearching) {
                    Text(text = entry.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!entry.isDirectory) {
                    Text(text = formatFileSize(entry.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            
            if (!isSelectionMode) OmniIconButton(onClick = { onBookmarkToggle(entry) }) {
                Icon(
                    imageVector = if (isBookmarked) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Bookmark",
                    tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                )
            }

            val lmText = run {
                val ts = entry.lastModified.time
                if (ts <= 0L) "" else SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()).format(entry.lastModified)
            }
            if (!isSelectionMode && lmText.isNotEmpty()) {
                Text(
                    text = lmText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        DropdownMenu(
            expanded = showMenu && !isSelectionMode,
            onDismissRequest = { showMenu = false }
        ) {
            if (entry.path == "VIRTUAL_ENCRYPTED") {
                DropdownMenuItem(
                    text = { Text("Delete All Encrypted") },
                    onClick = {
                        showMenu = false
                        onDeleteAllEncrypted()
                    }
                )
            } else if (entry.path != "VIRTUAL_DOWNLOADS" && entry.name != "..") {
                val deleteLabel = if (entry.path.contains("downloaded_videos")) "Delete Local File" else "Delete"
                DropdownMenuItem(
                    text = { Text(deleteLabel) },
                    onClick = {
                        showMenu = false
                        showDeleteConfirmation = true
                    }
                )
                
                if (!entry.path.contains("downloaded_videos")) {
                    DropdownMenuItem(
                        text = { Text("Copy to...") },
                        onClick = {
                            showMenu = false
                            onCopyTo(entry)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Move to...") },
                        onClick = {
                            showMenu = false
                            onMoveTo(entry)
                        }
                    )
                }
            }

            val isLocal = entry.path.contains("downloaded_videos")

            if (!entry.isDirectory) {
                DropdownMenuItem(
                    text = { Text("Edit as Text") },
                    onClick = {
                        showMenu = false
                        onClick(entry)
                    }
                )
                DropdownMenuItem(
                    text = { Text("Duplicate") },
                    onClick = {
                        showMenu = false
                        onDuplicate(entry)
                    }
                )
                DropdownMenuItem(
                    text = { Text(if (isLocal) "Open (Ext App)" else "Download & Open (Ext App)") },
                    onClick = {
                        showMenu = false
                        onDownloadAndOpen(entry)
                    }
                )
                if (!isLocal) {
                    DropdownMenuItem(
                        text = { Text("Download to App") },
                        onClick = {
                            showMenu = false
                            showDownloadDialog = true
                        }
                    )
                }
            }
            if (isSearching) {
                DropdownMenuItem(
                    text = { Text("Open Containing Folder") },
                    onClick = {
                        showMenu = false
                        onOpenFolder(getParentPath(entry.path))
                    }
                )
            }
            if (!isLocal) {
                DropdownMenuItem(
                    text = { Text("Open on PC") },
                    onClick = {
                        showMenu = false
                        onLongClick(entry)
                    }
                )
            }
            if (entry.isDirectory) {
                if (activeSessionName != null) {
                    DropdownMenuItem(
                        text = { Text("AI: Add dir to $activeSessionName") },
                        onClick = {
                            showMenu = false
                            onAddToSession(entry, activeSessionName)
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Open folder in AI chat") },
                    onClick = {
                        showMenu = false
                        onOpenInAiChat(entry)
                    }
                )
                DropdownMenuItem(
                    text = { Text("CLI Here") },
                    onClick = {
                        showMenu = false
                        onCliHere(entry)
                    }
                )
                DropdownMenuItem(
                    text = { Text("Copy Path") },
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("Path", entry.path)
                        clipboard.setPrimaryClip(clip)
                        showMenu = false
                    },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, null) }
                )
                DropdownMenuItem(
                    text = { Text("Cache Whole Folder") },
                    onClick = {
                        showMenu = false
                        onCacheFolderRecursive(entry)
                    }
                )
                DropdownMenuItem(
                    text = { Text("View Git Log") },
                    onClick = {
                        showMenu = false
                        onViewGitLog(entry)
                    }
                )
            }
            DropdownMenuItem(
                text = { Text(if (isBookmarked) "Remove Bookmark" else "Add Bookmark") },
                onClick = {
                    showMenu = false
                    onBookmarkToggle(entry)
                }
            )
        }
        
        if (showDownloadDialog) {
            var encrypt by remember { mutableStateOf(false) }
            
            AlertDialog(
                onDismissRequest = { showDownloadDialog = false },
                title = { Text("Download to App") },
                text = {
                    Column {
                        Text("Download '${entry.name}' to app storage?")
                        Spacer(modifier = Modifier.height(16.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Checkbox(
                                checked = encrypt,
                                onCheckedChange = { encrypt = it }
                            )
                            Text("Encrypt with global password")
                        }
                    }
                },
                confirmButton = {
                    OmniButton(
                        onClick = {
                            showDownloadDialog = false
                            onDownloadVideo(entry, encrypt)
                        },
                        variant = OmniButtonVariant.Primary
                    ) {
                        Text("Download")
                    }
                },
                dismissButton = {
                    OmniButton(onClick = { showDownloadDialog = false }, variant = OmniButtonVariant.Ghost) {
                        Text("Cancel")
                    }
                }
            )
        }

        if (showDeleteConfirmation) {
            AlertDialog(
                onDismissRequest = { showDeleteConfirmation = false },
                title = { Text("Confirm Delete") },
                text = { Text("Are you sure you want to delete '${entry.name}'? This action cannot be undone.") },
                confirmButton = {
                    OmniButton(
                        onClick = {
                            showDeleteConfirmation = false
                            onDeleteByPath(entry.path)
                        },
                        variant = OmniButtonVariant.Danger) {
                        Text("Delete")
                    }
                },
                dismissButton = {
                    OmniButton(onClick = { showDeleteConfirmation = false }, variant = OmniButtonVariant.Ghost) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

private fun getParentPath(path: String): String {
    if (path.isEmpty()) return ""
    val separator = if (path.contains("/")) "/" else "\\"
    
    // Check if it's a root drive (e.g. "C:\" or "C:/")
    if (path.length <= 3 && path.contains(":")) {
        return "" // Go to drive list (root)
    }

    val lastIndex = path.lastIndexOf(separator)
    if (lastIndex > 0) {
        val parent = path.substring(0, lastIndex)
        if (parent.endsWith(":")) {
            return parent + separator
        }
        return parent
    }
    return ""
}