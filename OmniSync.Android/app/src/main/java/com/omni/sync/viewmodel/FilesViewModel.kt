package com.omni.sync.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.omni.sync.data.model.FileSystemEntry
import com.omni.sync.data.model.PendingEdit
import com.omni.sync.data.model.DownloadedVideo
import com.omni.sync.data.repository.SignalRClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.schedulers.Schedulers
import android.util.Log
import java.io.File
import android.content.Context
import java.io.FileOutputStream
import java.nio.file.Paths
import java.text.DecimalFormat
import android.app.Application // New import
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.rx3.asCoroutineDispatcher
import kotlin.math.min
import androidx.core.content.FileProvider
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.IvParameterSpec
import java.security.MessageDigest
import java.io.FileInputStream
import java.util.UUID
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

enum class BulkFileOperation { COPY, MOVE, DELETE, DUPLICATE }

class FilesViewModel(
    application: Application, // Add application to constructor
    val signalRClient: SignalRClient,
    val mainViewModel: MainViewModel // To access connection status, etc.
) : AndroidViewModel(application) {

    // Track pending offline edits (paths waiting to sync)
    private val _pendingEditPaths = MutableStateFlow<Set<String>>(emptySet())
    val pendingEditPaths: StateFlow<Set<String>> = _pendingEditPaths

    private val _currentPath = MutableStateFlow("")
    val currentPath: StateFlow<String> = _currentPath

    private val _fileSystemEntries = MutableStateFlow<List<FileSystemEntry>>(emptyList())
    val fileSystemEntries: StateFlow<List<FileSystemEntry>> = _fileSystemEntries

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage

    private val _isBulkOperationRunning = MutableStateFlow(false)
    val isBulkOperationRunning: StateFlow<Boolean> = _isBulkOperationRunning
    private val _bulkOperationProgress = MutableStateFlow<String?>(null)
    val bulkOperationProgress: StateFlow<String?> = _bulkOperationProgress

    // --- File Streaming/Download State ---
    private val _downloadingFile = MutableStateFlow<FileSystemEntry?>(null)
    val downloadingFile: StateFlow<FileSystemEntry?> = _downloadingFile

    private val _downloadProgress = MutableStateFlow(0) // Percentage 0-100
    val downloadProgress: StateFlow<Int> = _downloadProgress

    private val _downloadingSpeed = MutableStateFlow<String?>(null) // e.g., "1.2 MB/s"
    val downloadingSpeed: StateFlow<String?> = _downloadingSpeed

    private val _isDownloading = MutableStateFlow(false)
    val isDownloading: StateFlow<Boolean> = _isDownloading

    private val _downloadErrorMessage = MutableStateFlow<String?>(null)
    val downloadErrorMessage: StateFlow<String?> = _downloadErrorMessage
    // -------------------------------------

    // --- Downloaded Videos State ---
    private val _downloadedVideos = MutableStateFlow<List<DownloadedVideo>>(emptyList())
    val downloadedVideos: StateFlow<List<DownloadedVideo>> = _downloadedVideos
    
    private val downloadedVideosPrefs = application.getSharedPreferences("downloaded_videos_prefs", Context.MODE_PRIVATE)
    // -------------------------------------

    // --- Text Editor State ---
    private val _editingFile = MutableStateFlow<FileSystemEntry?>(null)
    val editingFile: StateFlow<FileSystemEntry?> = _editingFile

    private val _openFiles = MutableStateFlow<List<FileSystemEntry>>(emptyList())
    val openFiles: StateFlow<List<FileSystemEntry>> = _openFiles

    private val _openFileContents = MutableStateFlow<Map<String, String>>(emptyMap())
    val openFileContents: StateFlow<Map<String, String>> = _openFileContents

    private val _recentFiles = MutableStateFlow<List<FileSystemEntry>>(emptyList())
    val recentFiles: StateFlow<List<FileSystemEntry>> = _recentFiles.asStateFlow()

    private val _editingContent = MutableStateFlow("")
    val editingContent: StateFlow<String> = _editingContent

    private val _fileScrollPositions = MutableStateFlow<Map<String, Int>>(emptyMap())
    val fileScrollPositions: StateFlow<Map<String, Int>> = _fileScrollPositions

    private val _fileCursorPositions = MutableStateFlow<Map<String, androidx.compose.ui.text.TextRange>>(emptyMap())
    val fileCursorPositions: StateFlow<Map<String, androidx.compose.ui.text.TextRange>> = _fileCursorPositions

    private val _aiHookinPid = MutableStateFlow<Int?>(null)
    val aiHookinPid: StateFlow<Int?> = _aiHookinPid
    private var _wasAutoSaveEnabledBeforeHookin = false

    private val _wordWrap = MutableStateFlow(true)
    val wordWrap: StateFlow<Boolean> = _wordWrap.asStateFlow()

    fun setWordWrap(enabled: Boolean) {
        _wordWrap.value = enabled
    }

    fun updateScrollPosition(path: String, position: Int) {
        _fileScrollPositions.value = _fileScrollPositions.value + (path to position)
    }

    fun updateCursorPosition(path: String, selection: androidx.compose.ui.text.TextRange) {
        _fileCursorPositions.value = _fileCursorPositions.value + (path to selection)
    }

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving

    private var verifiedGlobalPassword: String? = null
    private val suppressedPaths = mutableMapOf<String, Long>()
    // -------------------------

    // --- Bookmarks State ---
    private val _bookmarks = MutableStateFlow<List<FileSystemEntry>>(emptyList())
    val bookmarks: StateFlow<List<FileSystemEntry>> = _bookmarks

    private val prefs = application.getSharedPreferences("files_prefs", Context.MODE_PRIVATE)
    private val cachePrefs = application.getSharedPreferences("files_cache_prefs", Context.MODE_PRIVATE)
    private var directoryRequestVersion = 0L
    /** Folder whose live listing failed/was skipped offline; reloaded once the Hub re-authenticates. */
    private var pendingListingRetry: String? = null
    /** Flight links can take far longer than 15s per round trip. */
    private val listingTimeoutSeconds get() = if (mainViewModel.appConfig.value.unstableInternetMode) 45L else 20L
    private var searchRequestVersion = 0L
    private fun pathKey(path: String) = path.replace('\\', '/').trimEnd('/').lowercase(java.util.Locale.ROOT)
    private val textCachePrefs = application.getSharedPreferences("text_cache_prefs", Context.MODE_PRIVATE)
    private val pendingEditsPrefs = application.getSharedPreferences("pending_edits_prefs", Context.MODE_PRIVATE)
    private val gson = com.google.gson.Gson()

    private val _recentlyChangedPaths = MutableStateFlow<Set<String>>(emptySet())
    val recentlyChangedPaths: StateFlow<Set<String>> = _recentlyChangedPaths

    private val _cachedPaths = MutableStateFlow<List<String>>(emptyList())
    val cachedPaths: StateFlow<List<String>> = _cachedPaths.asStateFlow()

    private val encryptionManager = com.omni.sync.utils.EncryptionManager(application)

    private fun refreshCachedPaths() {
        val dirCaches = cachePrefs.all.keys
            .filter { it.startsWith("cache_") }
            .map { it.removePrefix("cache_") }
        
        val fileCaches = textCachePrefs.all.keys
            .filter { it.startsWith("text_") }
            .map { it.removePrefix("text_") }
        
        _cachedPaths.value = (dirCaches + fileCaches).distinct().sorted()
    }

    init {
        loadBookmarks()
        loadDownloadedVideos()
        loadPendingEditPaths()
        refreshCachedPaths()
        // Plaintext copies of encrypted files only live for one app session
        clearDecryptedCache()

        // Restore last opened file if any (CONTEXT ONLY, NO NAVIGATION)
        val lastOpenedPath = prefs.getString("last_opened_file_path", null)
        if (lastOpenedPath != null && !isMediaFile(lastOpenedPath)) {
             val cachedContent = textCachePrefs.getString("text_$lastOpenedPath", null)
             if (cachedContent != null) {
                 val name = lastOpenedPath.substringAfterLast("/").substringAfterLast("\\")
                 val entry = FileSystemEntry(name, lastOpenedPath, false, 0, java.util.Date())
                 
                 // Manual context setup without navigation (only restore tabs, don't set active)
                 // _editingFile.value = entry
                 _editingContent.value = cachedContent
                 
                 val currentOpen = _openFiles.value.toMutableList()
                 if (currentOpen.none { it.path == entry.path }) {
                     currentOpen.add(entry)
                     _openFiles.value = currentOpen
                 }
                 val currentContents = _openFileContents.value.toMutableMap()
                 currentContents[entry.path] = cachedContent
                 _openFileContents.value = currentContents
                 
                 // If we have an open file, but no active edit, default back to the list
                 // but keep the state ready for when they pick a tab
                 // _editingFile.value = entry // DISABLED: Always start on FILES list
             }
        }

        // Listen for connection changes to trigger sync
        viewModelScope.launch {
            mainViewModel.isConnected.collect { connected ->
                if (connected) {
                    _errorMessage.value = null
                    _downloadErrorMessage.value = null
                    syncPendingChanges()
                }
            }
        }

        // Reload a listing that was lost to a drop. Wait for the auth ACK, not
        // just the socket: calls sent earlier are rejected as Unauthorized.
        viewModelScope.launch {
            signalRClient.hubAuthenticated.collect { authenticated ->
                val path = pendingListingRetry
                if (authenticated && path != null) loadDirectory(path)
            }
        }

        // Listen to Hub file change events to invalidate caches (no polling)
        viewModelScope.launch {
            signalRClient.fileChangeEvents.collect { (path, _) ->
                onHubFileChanged(path)
            }
        }

        // Listen for deep link navigation
        viewModelScope.launch {
            mainViewModel.pendingNavigationPath.collect { path ->
                if (path == null) return@collect
                
                if (path.startsWith("AI_FILE:")) {
                    val filename = path.removePrefix("AI_FILE:")
                    Log.i("FilesViewModel", "AI_FILE requested: '$filename'")
                    mainViewModel.addLog("AI Link: Resolving '$filename'...", com.omni.sync.ui.screen.LogType.INFO)
                    
                    // 1. Try to find in current directory or bookmarks
                    val entry = findEntryByFilename(filename)
                    if (entry != null) {
                        Log.i("FilesViewModel", "Found matching entry for AI_FILE: ${entry.path}")
                        mainViewModel.addLog("AI Link: Found ${entry.name}", com.omni.sync.ui.screen.LogType.SUCCESS)
                        if (isMediaFile(entry.name)) handleFileOpen(entry) else openForEditing(entry)
                        mainViewModel.setPendingNavigationPath(null)
                        return@collect
                    }

                    // 2. Try absolute or workspace-relative path
                    val selectedPid = signalRClient.selectedPid.value
                    val workspace = signalRClient.aiWorkspaces.value[selectedPid]
                    val separator = if (filename.contains("\\") || (workspace != null && workspace.contains("\\"))) "\\" else "/"
                    
                    val potentialPath = if (filename.startsWith("/") || (filename.length > 2 && filename[1] == ':')) {
                        filename
                    } else if (workspace != null) {
                        if (workspace.endsWith(separator)) "$workspace$filename" else "$workspace$separator$filename"
                    } else null

                    if (potentialPath != null) {
                        Log.i("FilesViewModel", "Checking potential path: $potentialPath")
                        val info = withContext(Dispatchers.IO) {
                            try {
                                val result = signalRClient.getFileInfo(potentialPath)
                                    ?.subscribeOn(Schedulers.io())
                                    ?.blockingGet()
                                Log.d("FilesViewModel", "getFileInfo result for $potentialPath: $result")
                                result
                            } catch (e: Exception) {
                                Log.e("FilesViewModel", "Error getting info for $potentialPath: ${e.message}", e)
                                null
                            }
                        } as? FileSystemEntry
                        
                        if (info != null && info.path.isNotEmpty() && !info.isDirectory) {
                            Log.i("FilesViewModel", "Found via direct path: $potentialPath")
                            mainViewModel.addLog("AI Link: Found at $potentialPath", com.omni.sync.ui.screen.LogType.SUCCESS)
                            openForEditing(info)
                            mainViewModel.setPendingNavigationPath(null)
                            return@collect
                        } else {
                            Log.d("FilesViewModel", "Direct path check failed for $potentialPath. Info: $info")
                        }
                    }

                    // 3. Fallback: Clever search in workspace (if filename is partial)
                    if (workspace != null) {
                        mainViewModel.addLog("Searching workspace for '$filename'...", com.omni.sync.ui.screen.LogType.INFO)
                        val searchResults = withContext(Dispatchers.IO) {
                            try {
                                val result = signalRClient.searchFiles(workspace, filename)
                                    ?.subscribeOn(Schedulers.io())
                                    ?.blockingGet()
                                Log.d("FilesViewModel", "searchFiles result for $filename in $workspace: ${result?.size ?: 0} items")
                                result
                            } catch (e: Exception) {
                                Log.e("FilesViewModel", "Error searching workspace for $filename: ${e.message}", e)
                                null
                            }
                        } as? List<FileSystemEntry>
                        
                        val bestMatch = searchResults?.find { it.name.equals(filename, ignoreCase = true) } 
                                     ?: searchResults?.firstOrNull { it.path.endsWith(filename, ignoreCase = true) || it.path.contains(filename, ignoreCase = true) }
                        
                        if (bestMatch != null) {
                            Log.i("FilesViewModel", "Found via search: ${bestMatch.path}")
                            mainViewModel.addLog("AI Link: Found ${bestMatch.name} via search", com.omni.sync.ui.screen.LogType.SUCCESS)
                            openForEditing(bestMatch)
                            mainViewModel.setPendingNavigationPath(null)
                            return@collect
                        } else {
                            Log.d("FilesViewModel", "Search failed to find best match for '$filename' in results.")
                        }
                    }

                    Log.w("FilesViewModel", "Could not resolve AI_FILE: '$filename'")
                    mainViewModel.addLog("File not found: $filename", com.omni.sync.ui.screen.LogType.ERROR)
                    mainViewModel.setPendingNavigationPath(null)
                    // CRITICAL: We DO NOT navigate to AppScreen.FILES here if not found, to avoid "no files found" screen break
                } else {
                    val isLikelyFile = path.contains(".") && !path.endsWith("/") && !path.endsWith("\\")
                    if (!isLikelyFile) {
                        Log.i("FilesViewModel", "Normal navigation to directory: $path")
                        loadDirectory(path)
                        mainViewModel.setPendingNavigationPath(null)
                    }
                }
            }
        }

        // Listen for drive list
        viewModelScope.launch {
            signalRClient.availableDrivesReceived.collect { drives ->
                val entries = drives.map { drive ->
                    FileSystemEntry(drive, drive, true, 0, java.util.Date(0))
                }
                _fileSystemEntries.value = enrichWithPendingFiles("", entries)
                _currentPath.value = ""
                _isLoading.value = false
                _errorMessage.value = null
                saveToCache("", entries)
            }
        }
    }

    private fun findEntryByFilename(filename: String): FileSystemEntry? {
        // Search in current entries
        _fileSystemEntries.value.find { it.name.equals(filename, ignoreCase = true) }?.let { return it }
        // Search in bookmarks
        _bookmarks.value.find { it.name.equals(filename, ignoreCase = true) }?.let { return it }
        return null
    }

    private fun loadBookmarks() {
        val json = prefs.getString("folder_bookmarks", null) ?: return
        val type = object : com.google.gson.reflect.TypeToken<List<FileSystemEntry>>() {}.type
        _bookmarks.value = runCatching {
            (gson.fromJson<List<FileSystemEntry>>(json, type) ?: emptyList())
                .filter { it.path.isNotBlank() }
                .distinctBy { pathKey(it.path) }
        }.getOrElse {
            Log.w("FilesViewModel", "Bookmarks could not be parsed; leaving saved data untouched", it)
            emptyList()
        }
    }

    private fun saveBookmarks() {
        val json = gson.toJson(_bookmarks.value)
        prefs.edit().putString("folder_bookmarks", json).apply()
    }

    private fun isPathInsideAnyBookmark(path: String): Boolean {
        if (path.isEmpty()) return true // Always cache root/drives for navigation
        val normalizedPath = pathKey(path)
        return _bookmarks.value.any { bookmark ->
            val bookmarkPath = pathKey(bookmark.path)
            if (bookmark.isDirectory) {
                normalizedPath == bookmarkPath || 
                normalizedPath.startsWith(if (bookmarkPath.endsWith("/")) bookmarkPath else "$bookmarkPath/")
            } else {
                normalizedPath == bookmarkPath
            }
        }
    }

    private fun saveToCache(path: String, entries: List<FileSystemEntry>) {
        val json = gson.toJson(entries)
        cachePrefs.edit().putString("cache_$path", json).apply()
        refreshCachedPaths()
        mainViewModel.addLog("Cached ${entries.size} items for: ${if(path.isEmpty()) "(root)" else path}", com.omni.sync.ui.screen.LogType.INFO)
    }

    private fun getFromCache(path: String): List<FileSystemEntry>? {
        val matchingKey = cachePrefs.all.keys.firstOrNull {
            it.startsWith("cache_") && pathKey(it.removePrefix("cache_")) == pathKey(path)
        }
        val json = cachePrefs.getString("cache_$path", null)
            ?: matchingKey?.let { cachePrefs.getString(it, null) }
        if (json != null) {
            val type = object : com.google.gson.reflect.TypeToken<List<FileSystemEntry>>() {}.type
            return try {
                gson.fromJson(json, type)
            } catch (e: Exception) {
                null
            }
        }

        // If not explicitly cached, check if this path is a parent of any cached paths
        // This allows navigating C -> A -> B -> C if C:/A/B/C is cached
        val allCachedPaths = cachePrefs.all.keys
            .filter { it.startsWith("cache_") }
            .map { it.removePrefix("cache_") }

        val normalizedPath = path.replace("\\", "/").removeSuffix("/")
        
        // Find cached paths that are deeper than current path
        val deeperCachedPaths = allCachedPaths.filter { cachedPath ->
            val normalizedCached = cachedPath.replace("\\", "/").removeSuffix("/")
            if (normalizedPath.isEmpty()) true 
            else normalizedCached.startsWith("$normalizedPath/") && normalizedCached.length > normalizedPath.length
        }

        if (deeperCachedPaths.isNotEmpty()) {
            val entries = mutableListOf<FileSystemEntry>()
            
            // Add ".." if not at root
            if (normalizedPath.isNotEmpty()) {
                val parentPath = getParentPath(path)
                entries.add(FileSystemEntry(
                    name = "..",
                    path = parentPath,
                    isDirectory = true,
                    size = 0,
                    lastModified = java.util.Date(0)
                ))
            }

            // Synthesize immediate children that lead to cached paths
            val immediateChildren = deeperCachedPaths.map { childPath ->
                val normalizedChild = childPath.replace("\\", "/").removeSuffix("/")
                val relativeToParent = if (normalizedPath.isEmpty()) normalizedChild else normalizedChild.removePrefix("$normalizedPath/")
                val parts = relativeToParent.split("/").filter { it.isNotEmpty() }
                parts.firstOrNull() ?: ""
            }.filter { it.isNotEmpty() }.distinct()

            for (childName in immediateChildren) {
                val childPath = if (normalizedPath.isEmpty()) childName else {
                    if (normalizedPath.endsWith(":")) "$normalizedPath/$childName" // Handle C:/
                    else "$normalizedPath/$childName"
                }
                
                entries.add(FileSystemEntry(
                    name = childName,
                    path = childPath,
                    isDirectory = true,
                    size = 0,
                    lastModified = java.util.Date(0)
                ))
            }
            
            return entries.sortedWith(compareByDescending<FileSystemEntry> { it.name == ".." }.thenBy { it.name })
        }

        return null
    }

    fun getAllCachedPaths(): List<String> {
        return cachePrefs.all.keys
            .filter { it.startsWith("cache_") }
            .map { it.removePrefix("cache_") }
            .sorted()
    }

    fun uncachePath(path: String) {
        cachePrefs.edit().remove("cache_$path").apply()
        textCachePrefs.edit().remove("text_$path").apply()
        refreshCachedPaths()
        mainViewModel.addLog("Uncached: $path", com.omni.sync.ui.screen.LogType.INFO)
    }

    fun clearAllCaches() {
        cachePrefs.edit().clear().apply()
        textCachePrefs.edit().clear().apply()
        refreshCachedPaths()
        mainViewModel.addLog("Cleared all local caches", com.omni.sync.ui.screen.LogType.INFO)
    }

    fun toggleBookmark(entry: FileSystemEntry) {
        // Allow bookmarking files or folders
        val current = _bookmarks.value.toMutableList()
        val existing = current.find { pathKey(it.path) == pathKey(entry.path) }
        
        if (existing != null) {
            current.remove(existing)
        } else {
            current.add(0, entry)
        }
        
        _bookmarks.value = current
        saveBookmarks()
    }

    fun isBookmarked(path: String): Boolean {
        return _bookmarks.value.any { pathKey(it.path) == pathKey(path) }
    }

    fun bookmarkCurrentDirectory() {
        if (_currentPath.value.isEmpty() || _currentPath.value == "/") return
        
        val separator = if (_currentPath.value.contains("/")) "/" else "\\"
        val name = _currentPath.value.substringAfterLast(separator).ifEmpty { _currentPath.value }
        
        val entry = FileSystemEntry(
            name = name,
            path = _currentPath.value,
            isDirectory = true,
            size = 0,
            lastModified = java.util.Date()
        )
        toggleBookmark(entry)
    }

    fun removeBookmark(entry: FileSystemEntry) {
        val current = _bookmarks.value.toMutableList()
        current.removeAll { pathKey(it.path) == pathKey(entry.path) }
        _bookmarks.value = current
        saveBookmarks()
    }

    fun moveBookmarkUp(entry: FileSystemEntry) {
        val current = _bookmarks.value.toMutableList()
        val index = current.indexOfFirst { it.path == entry.path }
        if (index > 0) {
            val item = current.removeAt(index)
            current.add(index - 1, item)
            _bookmarks.value = current
            saveBookmarks()
        }
    }

    fun moveBookmarkDown(entry: FileSystemEntry) {
        val current = _bookmarks.value.toMutableList()
        val index = current.indexOfFirst { it.path == entry.path }
        if (index != -1 && index < current.size - 1) {
            val item = current.removeAt(index)
            current.add(index + 1, item)
            _bookmarks.value = current
            saveBookmarks()
        }
    }

    /**
     * A failed live listing on the current request: retry once shortly if the Hub
     * is still authenticated (lost completion), else defer to the reconnect
     * collector in init. Cached entries stay visible meanwhile.
     */
    private fun scheduleListingRetry(path: String, requestVersion: Long, isRetry: Boolean) {
        if (signalRClient.hubAuthenticated.value && !isRetry) {
            viewModelScope.launch {
                delay(1500)
                if (requestVersion == directoryRequestVersion) loadDirectory(path, isRetry = true)
            }
        } else pendingListingRetry = path
    }

    /** [isRetry] is internal: set by [scheduleListingRetry] to cap immediate retries at one. */
    fun loadDirectory(path: String, isRetry: Boolean = false) {
        Log.d("FilesViewModel", "loadDirectory called for: $path")
        val requestVersion = ++directoryRequestVersion
        ++searchRequestVersion
        pendingListingRetry = null // a new request supersedes any deferred one
        if (path == "" || path == "/") {
            // Root - Request drives
            if (mainViewModel.isConnected.value) {
                _isLoading.value = true
                Log.d("FilesViewModel", "Requesting available drives from Hub")
                signalRClient.getAiSessions() // Refresh sessions just in case

                val drives = signalRClient.getAvailableDrives()
                if (drives == null) {
                    pendingListingRetry = path
                    _isLoading.value = false
                    return
                }
                drives
                    .timeout(listingTimeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(
                        { entries ->
                            if (requestVersion != directoryRequestVersion) return@subscribe
                            _fileSystemEntries.value = enrichWithPendingFiles("", entries)
                            _currentPath.value = ""
                            _isLoading.value = false
                            _errorMessage.value = null
                            saveToCache("", entries)
                        },
                        { error ->
                            if (requestVersion != directoryRequestVersion) return@subscribe
                            val cached = getFromCache("")
                            if (cached != null) {
                                _fileSystemEntries.value = enrichWithPendingFiles("", cached)
                                _currentPath.value = ""
                            }
                            _errorMessage.value = if (cached != null) "Showing cached drives: ${error.message}" else "Error loading drives: ${error.message}"
                            _isLoading.value = false
                            scheduleListingRetry(path, requestVersion, isRetry)
                        }
                    )
            } else {
                val cached = getFromCache("")
                signalRClient.recordOfflineFileBrowse(path, cached != null)
                if (cached != null) {
                    _fileSystemEntries.value = enrichWithPendingFiles("", cached)
                    _currentPath.value = ""
                } else {
                    _errorMessage.value = "Not connected and root not cached."
                }
                _isLoading.value = false
                pendingListingRetry = path
            }
            return
        } else if (path == "VIRTUAL_DOWNLOADS") {
            val entries = _downloadedVideos.value.filter { !it.isEncrypted }.map { video ->
                FileSystemEntry(video.fileName, video.localPath, false, video.fileSize, video.downloadDate)
            }.toMutableList()
            // Add ".." to go back to root
            entries.add(0, FileSystemEntry("..", "", true, 0, java.util.Date(0)))
            _fileSystemEntries.value = entries
            _currentPath.value = path
            _isLoading.value = false
            return
        } else if (path == "VIRTUAL_ENCRYPTED") {
            val entries = _downloadedVideos.value.filter { it.isEncrypted }.map { video ->
                FileSystemEntry(video.fileName, video.localPath, false, video.fileSize, video.downloadDate)
            }.toMutableList()
            // Add ".." to go back to root
            entries.add(0, FileSystemEntry("..", "", true, 0, java.util.Date(0)))
            _fileSystemEntries.value = entries
            _currentPath.value = path
            _isLoading.value = false
            return
        }

        if (!mainViewModel.isConnected.value) {
            Log.d("FilesViewModel", "Not connected, checking cache for: $path")
            val cachedEntries = getFromCache(path)
            signalRClient.recordOfflineFileBrowse(path, cachedEntries != null)
            if (cachedEntries != null) {
                Log.d("FilesViewModel", "Cache hit for: $path")
                val enrichedEntries = enrichWithPendingFiles(path, cachedEntries)
                _fileSystemEntries.value = enrichedEntries
                _currentPath.value = path
                _errorMessage.value = null
                mainViewModel.addLog("Loaded directory from cache: ${if (path.isEmpty()) "(root)" else path}", com.omni.sync.ui.screen.LogType.INFO)
            } else {
                Log.d("FilesViewModel", "Cache miss for: $path")
                _errorMessage.value = "Not connected and directory not cached."
            }
            _isLoading.value = false
            pendingListingRetry = path
            return
        }

        _searchQuery.value = "" // Clear search when navigating
        _isLoading.value = true
        _errorMessage.value = null
        resetDownloadState() // Reset download state when navigating
        mainViewModel.addLog("Loading directory: ${if (path.isEmpty()) "(root)" else path}", com.omni.sync.ui.screen.LogType.INFO)

        val directoryObservable = signalRClient.listDirectory(path)
        if (directoryObservable == null) {
            _isLoading.value = false
            _errorMessage.value = "Failed to initiate directory listing (not connected?)."
            mainViewModel.addLog("Failed to initiate directory listing", com.omni.sync.ui.screen.LogType.ERROR)
            Log.e("FilesViewModel", "directoryObservable is null for path: $path")
            pendingListingRetry = path
            return
        }

        directoryObservable
            .timeout(listingTimeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(
                { entries ->
                    if (requestVersion != directoryRequestVersion) return@subscribe
                    Log.d("FilesViewModel", "Successfully loaded ${entries.size} entries for: $path")
                    mainViewModel.addLog("Loaded ${entries.size} entries", com.omni.sync.ui.screen.LogType.SUCCESS)
                    val enrichedEntries = enrichWithPendingFiles(path, entries)
                    _fileSystemEntries.value = enrichedEntries
                    _currentPath.value = path
                    _isLoading.value = false
                    _errorMessage.value = null

                    // Cache if it's inside a bookmark or root
                    if (isPathInsideAnyBookmark(path)) {
                        saveToCache(path, entries)
                    }

                    // Check for git repo
                    checkGitRepo(path)
                },
                { error ->
                    if (requestVersion != directoryRequestVersion) return@subscribe
                    val cached = getFromCache(path)
                    if (cached != null) {
                        _fileSystemEntries.value = enrichWithPendingFiles(path, cached)
                        _currentPath.value = path
                    }
                    _errorMessage.value = if (cached != null) "Showing cached folder: ${error.message}" else "Error loading directory: ${error.message}"
                    _isLoading.value = false
                    mainViewModel.addLog("Error loading directory: ${error.message}", com.omni.sync.ui.screen.LogType.ERROR)
                    Log.e("FilesViewModel", "Error loading directory", error)
                    scheduleListingRetry(path, requestVersion, isRetry)
                }
            )
    }

    private fun enrichWithPendingFiles(directoryPath: String, entries: List<FileSystemEntry>): List<FileSystemEntry> {
        val newEntries = entries.map { entry ->
            val maxFileSize = mainViewModel.appConfig.value.maxCacheFileSize
            if (!entry.isDirectory && entry.size > maxFileSize) {
                // If it's oversized, and we have a placeholder cached, show it as .fake
                if (textCachePrefs.contains("text_${entry.path}")) {
                    entry.copy(name = entry.name + ".fake")
                } else entry
            } else entry
        }.toMutableList()

        if (directoryPath.isEmpty() || directoryPath == "/") {
            // Add virtual folders
            clearGitState()
            if (newEntries.none { it.path == "VIRTUAL_DOWNLOADS" }) {
                newEntries.add(FileSystemEntry(
                    name = "Downloads:/",
                    path = "VIRTUAL_DOWNLOADS",
                    isDirectory = true,
                    size = 0,
                    lastModified = java.util.Date(0)
                ))
            }
            if (newEntries.none { it.path == "VIRTUAL_ENCRYPTED" }) {
                newEntries.add(FileSystemEntry(
                    name = "Add...",
                    path = "VIRTUAL_ENCRYPTED",
                    isDirectory = true,
                    size = 0,
                    lastModified = java.util.Date(0)
                ))
            }
        }

        val pendingPaths = _pendingEditPaths.value
        if (pendingPaths.isEmpty()) return newEntries

        val normalizedDir = directoryPath.replace("\\", "/").removeSuffix("/")
        
        for (pendingPath in pendingPaths) {
            val parent = getParentPath(pendingPath).replace("\\", "/").removeSuffix("/")
            
            if (parent == normalizedDir) {
                val fileName = pendingPath.substringAfterLast("/").substringAfterLast("\\")
                if (newEntries.none { it.name == fileName }) {
                    // It's a new file created offline
                    newEntries.add(FileSystemEntry(
                        name = fileName,
                        path = pendingPath,
                        isDirectory = false,
                        size = 0,
                        lastModified = java.util.Date()
                    ))
                }
            }
        }
        
        return newEntries.sortedWith(
            compareByDescending<FileSystemEntry> { it.name == ".." }
                .thenByDescending { it.isDirectory }
                .thenBy { it.name }
        )
    }

    fun isAbsoluteSearchPath(value: String): Boolean {
        val path = value.trim().trim('"', '\'')
        return (path.length >= 3 && path[1] == ':' && path[0].isLetter() &&
            (path[2] == '\\' || path[2] == '/')) ||
            path.startsWith("\\\\") || path.startsWith("//") || path.startsWith("/")
    }

    /** Path input uses metadata, not a filename search; folder and file results open directly. */
    fun openSearchPath(value: String) {
        val path = value.trim().trim('"', '\'')
        if (!isAbsoluteSearchPath(path)) return
        val requestVersion = ++directoryRequestVersion // Earlier listings are stale.
        ++searchRequestVersion // Earlier text searches are stale.
        _errorMessage.value = null
        if (!mainViewModel.isConnected.value) {
            when {
                getFromCache(path) != null -> loadDirectory(path)
                textCachePrefs.contains("text_$path") -> {
                    val name = path.trimEnd('\\', '/').substringAfterLast('\\').substringAfterLast('/')
                    openForEditing(FileSystemEntry(name, path, false, 0, java.util.Date()))
                }
                else -> _errorMessage.value = "Path unavailable offline; connect to the Hub or cache it first."
            }
            return
        }
        _isLoading.value = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { signalRClient.getFileInfo(path)
                    ?.timeout(listingTimeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
                    ?.subscribeOn(Schedulers.io())?.blockingGet() as? FileSystemEntry }.getOrNull()
            }
            if (requestVersion != directoryRequestVersion) return@launch
            _isLoading.value = false
            when {
                result == null -> _errorMessage.value = "Path not found: $path"
                result.isDirectory -> loadDirectory(result.path)
                else -> {
                    _searchQuery.value = ""
                    if (isMediaFile(result.name)) handleFileOpen(result) else openForEditing(result)
                }
            }
        }
    }

    fun performSearch(query: String) {
        val requestVersion = ++searchRequestVersion
        _searchQuery.value = query
        _errorMessage.value = null
        if (isAbsoluteSearchPath(query)) return
        if (query.isBlank()) {
            loadDirectory(_currentPath.value)
            return
        }

        if (!mainViewModel.isConnected.value) return

        _isLoading.value = true
        signalRClient.searchFiles(_currentPath.value, query)
            ?.subscribeOn(Schedulers.io())
            ?.observeOn(AndroidSchedulers.mainThread())
            ?.subscribe(
                { entries ->
                    if (requestVersion != searchRequestVersion) return@subscribe
                    _fileSystemEntries.value = entries
                    _isLoading.value = false
                },
                { error ->
                    if (requestVersion != searchRequestVersion) return@subscribe
                    _errorMessage.value = "Search error: ${error.message}"
                    _isLoading.value = false
                }
            )
    }

    fun startFileDownload(entry: FileSystemEntry) {
        if (!mainViewModel.isConnected.value) {
            _errorMessage.value = "Not connected to OmniSync Hub. Please connect first."
            return
        }
        if (entry.isDirectory) {
            _errorMessage.value = "Cannot download a directory."
            return
        }
        if (_isDownloading.value) {
            _errorMessage.value = "Another download is already in progress."
            return
        }

        _downloadingFile.value = entry
        _downloadProgress.value = 0
        _downloadingSpeed.value = null
        _downloadErrorMessage.value = null
        _isDownloading.value = true

        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                val chunkSize = 64 * 1024 // 64 KB
                var currentOffset = 0L
                val totalSize = entry.size
                var downloadedBytes = 0L
                val startTime = System.currentTimeMillis()

                // Determine download location (e.g., Downloads folder)
                // For simplicity, let's just use app's cache directory for now.
                // In a real app, you'd ask for WRITE_EXTERNAL_STORAGE permission
                // and use Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                // Goes away with the other temporary copies, see clearDecryptedCache.
                val openedDir = File(mainViewModel.applicationContext.cacheDir, "decrypted/${java.util.UUID.randomUUID()}")
                openedDir.mkdirs()
                val tempFile = File(openedDir, "download.tmp")
                val outputFile = File(openedDir, namelessFile(entry.name)) // Final destination

                FileOutputStream(tempFile).use { fos ->
                    while (currentOffset < totalSize) {
                        val remainingBytes = totalSize - currentOffset
                        val currentChunkSize = minOf(chunkSize.toLong(), remainingBytes).toInt()

                        if (currentChunkSize == 0) break // No more bytes to read

                        signalRClient.getFileChunk(entry.path, currentOffset, currentChunkSize)
                            ?.subscribeOn(Schedulers.io())
                            ?.blockingGet() // Blocking call for simplicity within coroutine
                            ?.let { chunk ->
                                fos.write(chunk as ByteArray)
                                downloadedBytes += chunk.size
                                currentOffset += chunk.size

                                val progress = ((downloadedBytes * 100) / totalSize).toInt()
                                _downloadProgress.value = progress

                                val elapsedSeconds = (System.currentTimeMillis() - startTime) / 1000.0
                                if (elapsedSeconds > 0) {
                                    val speedBps = downloadedBytes / elapsedSeconds
                                    _downloadingSpeed.value = formatBytesPerSecond(speedBps)
                                }
                            } ?: run {
                                throw Exception("Failed to get file chunk.")
                            }
                    }
                }
                
                // Rename temp file to final file
                if (tempFile.renameTo(outputFile)) {
                    _downloadErrorMessage.value = null
                    // Open the file with an appropriate app
                    openFile(outputFile)
                } else {
                    throw Exception("Failed to rename temporary file to final destination.")
                }
            } catch (e: Exception) {
                _downloadErrorMessage.value = "Download failed: ${e.message}"
                Log.e("FilesViewModel", "File download error: ${e.javaClass.simpleName}")
            } finally {
                _isDownloading.value = false
                _downloadingFile.value = null
                _downloadProgress.value = 0
                _downloadingSpeed.value = null
            }
        }
    }

    fun openFileOnPC(entry: FileSystemEntry) {
        if (!mainViewModel.isConnected.value) {
            _errorMessage.value = "Not connected to OmniSync Hub. Please connect first."
            return
        }
        mainViewModel.addLog("Opening on PC: ${entry.name}", com.omni.sync.ui.screen.LogType.INFO)
        signalRClient.sendPayload("OPEN_ON_PC", mapOf("Path" to entry.path))
    }

    fun openCliHere(entry: FileSystemEntry) {
        if (!mainViewModel.isConnected.value) {
            _errorMessage.value = "Not connected to OmniSync Hub. Please connect first."
            return
        }
        if (!entry.isDirectory) return
        mainViewModel.addLog("Opening CLI at: ${entry.path}", com.omni.sync.ui.screen.LogType.INFO)
        signalRClient.startCliAtWorkspace(entry.path)
        mainViewModel.navigateTo(AppScreen.AGENT_TERMINAL)
    }

    fun startCliHookin() {
        val entry = _editingFile.value ?: return
        val content = _editingContent.value
        
        if (!mainViewModel.isConnected.value) {
            _errorMessage.value = "Not connected to OmniSync Hub."
            return
        }

        mainViewModel.addLog("Starting AI Hookin for: ${entry.name}", com.omni.sync.ui.screen.LogType.INFO)
        
        // Disable Autosave temporarily
        _wasAutoSaveEnabledBeforeHookin = autoSaveEnabled.value
        if (_wasAutoSaveEnabledBeforeHookin) {
            setAutoSaveEnabled(false)
            mainViewModel.addLog("Autosave paused during AI Hookin", com.omni.sync.ui.screen.LogType.INFO)
        }
        
        // 1. Start CLI at the file's parent workspace
        val parent = getParentPath(entry.path)
        signalRClient.startNewAiSession(parent)
        
        // 2. Wait for the new session and send message
        viewModelScope.launch {
            try {
                // Use first() to wait for the next emission and then stop listening
                // Add a timeout to prevent hanging forever if session creation fails
                kotlinx.coroutines.withTimeout(30000) {
                    val newPid = signalRClient.lastCreatedSessionPid.first()
                    _aiHookinPid.value = newPid
                    
                    val prompt = """
                        I am currently editing the file: `${entry.path}`
                        
                        CURRENT CONTENT:
                        ```
                        $content
                        ```
                        
                        I may ask you to suggest improvements or additions to this file. 
                        
                        INSTRUCTIONS FOR FILE CHANGES:
                        If and ONLY IF I ask you to modify or improve the file, you must return your suggested changes in the following JSON format:
                        ```json
                        {
                          "action": "edit",
                          "explanation": "Brief explanation of what was changed",
                          "newContent": "The entire new content of the file"
                        }
                        ```
                        When returning JSON, do not return any other text.
                        
                        For now, simply acknowledge that you have the file context and reply with: "Ready to help!"
                    """.trimIndent()
                    
                    signalRClient.sendAiMessage(prompt, newPid)
                }
            } catch (e: Exception) {
                mainViewModel.addLog("AI Hookin timed out or failed: ${e.message}", com.omni.sync.ui.screen.LogType.ERROR)
                stopCliHookin() // Cleanup if failed
            }
        }
    }

    fun stopCliHookin() {
        val pid = _aiHookinPid.value
        if (pid != null) {
            signalRClient.stopAiSession(pid)
            _aiHookinPid.value = null
            
            // Restore Autosave
            if (_wasAutoSaveEnabledBeforeHookin) {
                setAutoSaveEnabled(true)
                mainViewModel.addLog("Autosave restored", com.omni.sync.ui.screen.LogType.INFO)
            }
        }
    }

    fun loadFileByPath(path: String) {
        if (!mainViewModel.isConnected.value) {
            _errorMessage.value = "Cannot load remote file: Not connected."
            return
        }

        _isLoading.value = true
        signalRClient.getFileInfo(path)
            ?.subscribeOn(Schedulers.io())
            ?.observeOn(AndroidSchedulers.mainThread())
            ?.subscribe(
                { entry ->
                    openForEditing(entry)
                },
                { error ->
                    _isLoading.value = false
                    _errorMessage.value = "Error getting file info: ${error.message}"
                    Log.e("FilesViewModel", "Error getting file info for $path", error)
                }
            )
    }

    fun openForEditing(entry: FileSystemEntry) {
        if (isMediaFile(entry.name)) {
            Log.w("FilesViewModel", "Blocking openForEditing for media file: ${entry.name}")
            mainViewModel.addLog("Cannot open media file in editor: ${entry.name}", com.omni.sync.ui.screen.LogType.WARNING)
            // Redirect to appropriate viewer
            handleFileOpen(entry)
            return
        }

        // Track recent files
        val currentRecent = _recentFiles.value.toMutableList()
        currentRecent.removeAll { it.path == entry.path }
        currentRecent.add(0, entry)
        _recentFiles.value = currentRecent.take(10)

        // Save LAST_OPENED_FILE for session persistence
        prefs.edit().putString("last_opened_file_path", entry.path).apply()

        if (!mainViewModel.isConnected.value) {
            Log.d("FilesViewModel", "Offline: attempting to open from cache: ${entry.path}")
            val cachedContent = textCachePrefs.getString("text_${entry.path}", null)
            if (cachedContent != null) {
                Log.d("FilesViewModel", "Cache hit for text: ${entry.path}, content length: ${cachedContent.length}")
                // Manage multiple open files even when offline
                val currentOpen = _openFiles.value.toMutableList()
                if (currentOpen.none { it.path == entry.path }) {
                    currentOpen.add(entry)
                    _openFiles.value = currentOpen
                }
                
                val currentContents = _openFileContents.value.toMutableMap()
                currentContents[entry.path] = cachedContent
                _openFileContents.value = currentContents

                _editingFile.value = entry
                _editingContent.value = cachedContent
                
                viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                    mainViewModel.navigateTo(AppScreen.EDITOR)
                }
                mainViewModel.addLog("Opened file from cache: ${entry.name}", com.omni.sync.ui.screen.LogType.INFO)
            } else {
                Log.w("FilesViewModel", "Cache miss for text: ${entry.path}")
                _errorMessage.value = "Not connected and file not cached."
            }
            return
        }

        _isLoading.value = true
        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                // Download the entire file into memory as a string
                val totalSize = entry.size
                val outputStream = java.io.ByteArrayOutputStream()
                val chunkSize = 128 * 1024 // 128 KB for text is plenty

                var currentOffset = 0L
                while (currentOffset < totalSize) {
                    val remainingBytes = totalSize - currentOffset
                    val currentChunkSize = minOf(chunkSize.toLong(), remainingBytes).toInt()

                    if (currentChunkSize == 0) break

                    val chunk = signalRClient.getFileChunk(entry.path, currentOffset, currentChunkSize)
                        ?.subscribeOn(Schedulers.io())
                        ?.blockingGet() as? ByteArray

                    if (chunk != null && chunk.isNotEmpty()) {
                        outputStream.write(chunk)
                        currentOffset += chunk.size
                    } else if (chunk != null && chunk.isEmpty()) {
                        // End of file reached earlier than expected (e.g. stale bookmark size)
                        break
                    } else {
                        throw Exception("Failed to get file chunk during editing.")
                    }
                }

                val content = outputStream.toString("UTF-8")
                
                // Manage multiple open files
                val currentOpen = _openFiles.value.toMutableList()
                if (currentOpen.none { it.path == entry.path }) {
                    currentOpen.add(entry)
                    _openFiles.value = currentOpen
                }
                
                val currentContents = _openFileContents.value.toMutableMap()
                currentContents[entry.path] = content
                _openFileContents.value = currentContents

                _editingFile.value = entry
                _editingContent.value = content
                _isLoading.value = false
                
                // Update recent files
                val recent = _recentFiles.value.toMutableList()
                recent.removeAll { it.path == entry.path }
                recent.add(0, entry)
                _recentFiles.value = recent.take(10)
                
                // Cache it
                textCachePrefs.edit().putString("text_${entry.path}", content).apply()
                refreshCachedPaths()
                mainViewModel.addLog("Cached file content: ${entry.name}", com.omni.sync.ui.screen.LogType.INFO)

                viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                    mainViewModel.navigateTo(AppScreen.EDITOR)
                }
            } catch (e: Exception) {
                _isLoading.value = false
                _errorMessage.value = "Failed to open for editing: ${e.message}"
            }
        }
    }

    fun updateEditingContent(newContent: String) {
        if (_editingContent.value != newContent) {
            _editingContent.value = newContent
            _hasUnsavedChanges.value = true
            
            // Update multi-file state
            _editingFile.value?.let { entry ->
                val currentContents = _openFileContents.value.toMutableMap()
                currentContents[entry.path] = newContent
                _openFileContents.value = currentContents
            }
        }
    }

    fun switchToFile(entry: FileSystemEntry) {
        if (_editingFile.value?.path == entry.path) return
        
        val content = _openFileContents.value[entry.path] ?: ""
        _editingFile.value = entry
        _editingContent.value = content
        // Note: we don't clear hasUnsavedChanges here because it's global for the "session" 
        // but ideally it should be per-file. For now, keep it simple as requested.
    }

    fun closeFile(entry: FileSystemEntry) {
        val currentOpen = _openFiles.value.toMutableList()
        currentOpen.removeAll { it.path == entry.path }
        _openFiles.value = currentOpen
        
        val currentContents = _openFileContents.value.toMutableMap()
        currentContents.remove(entry.path)
        _openFileContents.value = currentContents
        
        if (_editingFile.value?.path == entry.path) {
            if (currentOpen.isNotEmpty()) {
                switchToFile(currentOpen.last())
            } else {
                _editingFile.value = null
                _editingContent.value = ""
                _hasUnsavedChanges.value = false
            }
        }
    }

    fun closeAllFiles() {
        _openFiles.value = emptyList()
        _openFileContents.value = emptyMap()
        _editingFile.value = null
        _editingContent.value = ""
        _hasUnsavedChanges.value = false
    }

    fun exitEditor() {
        _editingFile.value = null
        _editingContent.value = ""
        _hasUnsavedChanges.value = false
        // Clear LAST_OPENED_FILE as we explicitly closed it
        prefs.edit().remove("last_opened_file_path").apply()
        
        mainViewModel.navigateTo(AppScreen.FILES)
    }

    fun saveEditingContentAsCopy(newFileName: String) {
        val entry = _editingFile.value ?: return
        val content = _editingContent.value
        val parent = getParentPath(entry.path)
        val newPath = if (parent.isEmpty()) newFileName else {
            val separator = if (parent.contains("/")) "/" else "\\"
            if (parent.endsWith(separator)) parent + newFileName else parent + separator + newFileName
        }

        _isSaving.value = true
        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                signalRClient.writeFileContent(newPath, content)
                    ?.subscribeOn(Schedulers.io())
                    ?.blockingGet()
                
                mainViewModel.addLog("Saved copy: $newFileName", com.omni.sync.ui.screen.LogType.SUCCESS)
                // We don't switch to the new file, just save it
            } catch (e: Exception) {
                _errorMessage.value = "Failed to save copy: ${e.message}"
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun markSaved() {
        _hasUnsavedChanges.value = false
    }

    fun saveEditingContent() {
        val entry = _editingFile.value ?: return
        val content = _editingContent.value

        if (!mainViewModel.isConnected.value) {
            // Save as pending edit
            val pendingEdit = PendingEdit(
                path = entry.path,
                content = content,
                originalLastModified = entry.lastModified.time,
                isNewFile = entry.size == -1L // Marker for new files
            )
            val json = gson.toJson(pendingEdit)
            pendingEditsPrefs.edit().putString("pending_${entry.path}", json).apply()
            
            // Track pending path for UI indicator
            addPendingPath(entry.path)
            
            // Also update text cache so if we reopen it offline, we see our changes
            textCachePrefs.edit().putString("text_${entry.path}", content).apply()
            refreshCachedPaths()
            markSaved()

            mainViewModel.addLog("Saved locally (offline): ${entry.name}", com.omni.sync.ui.screen.LogType.INFO)
            return
        }

        _isSaving.value = true
        suppressedPaths[entry.path] = System.currentTimeMillis() + 5000 // Suppress for 5 seconds
        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                signalRClient.sendPayload("SAVE_FILE", mapOf(
                    "Path" to entry.path,
                    "Content" to content
                ))
                
                // Update cache
                textCachePrefs.edit().putString("text_${entry.path}", content).apply()
                refreshCachedPaths()
                markSaved()

                viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                    mainViewModel.addLog("File saved and cached: ${entry.name}", com.omni.sync.ui.screen.LogType.SUCCESS)
                    _isSaving.value = false
                    markSaved()
                }
            } catch (e: Exception) {
                _isSaving.value = false
                _errorMessage.value = "Save failed: ${e.message}"
            }
        }
    }

    private val conflictResolver = com.omni.sync.logic.ConflictResolver()

    private fun syncPendingChanges() {
        val allPending = pendingEditsPrefs.all
        if (allPending.isEmpty()) return

        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            for ((key, value) in allPending) {
                if (value !is String) continue
                val pendingEdit = try {
                    gson.fromJson(value, PendingEdit::class.java)
                } catch (e: Exception) {
                    continue
                }

                try {
                    // 1. Get current file info from Hub
                    val parentPath = getParentPath(pendingEdit.path)
                    val currentEntries = signalRClient.listDirectory(parentPath)
                        ?.subscribeOn(Schedulers.io())
                        ?.blockingGet()
                    
                    val currentEntry = currentEntries?.find { it.path == pendingEdit.path }

                    var savePath = pendingEdit.path
                    var finalContent = pendingEdit.content

                    if (pendingEdit.isNewFile) {
                        if (currentEntry != null) {
                            savePath = pendingEdit.path + ".conflicted"
                        }
                    } else {
                        if (currentEntry == null || currentEntry.lastModified.time != pendingEdit.originalLastModified) {
                            // CONFLICT: Try to merge
                            if (currentEntry != null) {
                                try {
                                    val remoteContent = downloadFileContent(currentEntry)
                                    val mergeResult = conflictResolver.merge(pendingEdit.content, remoteContent)
                                    
                                    if (mergeResult.conflictRatio > 0.5f) {
                                        finalContent = pendingEdit.content
                                        savePath = pendingEdit.path + ".conflicted"
                                    } else {
                                        finalContent = mergeResult.content
                                        savePath = pendingEdit.path + ".merged"
                                    }
                                } catch (e: Exception) {
                                    savePath = pendingEdit.path + ".conflicted"
                                }
                            } else {
                                savePath = pendingEdit.path + ".restored"
                            }
                        }
                    }

                    signalRClient.sendPayload("SAVE_FILE", mapOf(
                        "Path" to savePath,
                        "Content" to finalContent
                    ))
                    
                    viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                        mainViewModel.addLog("Synced offline edit: ${savePath}", com.omni.sync.ui.screen.LogType.SUCCESS)
                    }

                    // Remove from pending and update indicator set
                    pendingEditsPrefs.edit().remove(key).apply()
                    removePendingPath(pendingEdit.path)

                } catch (e: Exception) {
                    viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                        mainViewModel.addLog("Failed to sync ${pendingEdit.path}: ${e.message}", com.omni.sync.ui.screen.LogType.ERROR)
                    }
                }
            }
        }
    }

    private fun loadPendingEditPaths() {
        val paths = pendingEditsPrefs.all.keys
            .filter { it.startsWith("pending_") }
            .map { it.removePrefix("pending_") }
            .toSet()
        _pendingEditPaths.value = paths
    }

    private fun addPendingPath(path: String) {
        _pendingEditPaths.value = _pendingEditPaths.value + path
    }

    private fun removePendingPath(path: String) {
        _pendingEditPaths.value = _pendingEditPaths.value - path
    }

    private val _remoteChangeDetected = kotlinx.coroutines.flow.MutableSharedFlow<String>()
    val remoteChangeDetected: kotlinx.coroutines.flow.SharedFlow<String> = _remoteChangeDetected.asSharedFlow()

    private fun onHubFileChanged(path: String) {
        val suppressionExpiry = suppressedPaths[path]
        if (suppressionExpiry != null) {
            if (System.currentTimeMillis() < suppressionExpiry) {
                // Still invalidated cache but don't show popup
                textCachePrefs.edit().remove("text_$path").apply()
                val parent = getParentPath(path)
                cachePrefs.edit().remove("cache_$parent").apply()
                refreshCachedPaths()
                if (mainViewModel.isConnected.value && _currentPath.value == parent) {
                    loadDirectory(parent)
                }
                return
            } else {
                suppressedPaths.remove(path)
            }
        }

        try {
            // Check if currently editing this file
            val currentEditing = _editingFile.value
            if (currentEditing != null && currentEditing.path == path) {
                viewModelScope.launch {
                    _remoteChangeDetected.emit(currentEditing.name)
                }
            }

            // Track for flashing in UI
            _recentlyChangedPaths.value = _recentlyChangedPaths.value + path
            viewModelScope.launch {
                delay(3000) // Flash for 3 seconds
                _recentlyChangedPaths.value = _recentlyChangedPaths.value - path
            }

            // Invalidate text cache for this exact file
            textCachePrefs.edit().remove("text_$path").apply()
            // Invalidate directory cache for its parent so next browse reloads
            val parent = getParentPath(path)
            cachePrefs.edit().remove("cache_$parent").apply()
            refreshCachedPaths()
            // If we are currently in that parent directory and connected, refresh listing
            if (mainViewModel.isConnected.value && _currentPath.value == parent) {
                loadDirectory(parent)
            }
            // If this was pending, keep the pending mark until a successful sync clears it
        } catch (_: Exception) {}
    }

    fun cacheFolderRecursive(rootEntry: FileSystemEntry) {
        if (!mainViewModel.isConnected.value) {
            _errorMessage.value = "Must be connected to cache folders."
            return
        }
        if (!rootEntry.isDirectory) return

        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            val queue = mutableListOf(rootEntry.path)
            val visited = mutableSetOf<String>()
            val maxFileSize = mainViewModel.appConfig.value.maxCacheFileSize
            val exclusionPatterns = mainViewModel.appConfig.value.cacheExclusionPatterns

            while (queue.isNotEmpty()) {
                val currentPath = queue.removeAt(0)
                if (!visited.add(pathKey(currentPath))) continue

                if (shouldExclude(currentPath, exclusionPatterns)) {
                    mainViewModel.addLog("Excluding from cache: $currentPath", com.omni.sync.ui.screen.LogType.INFO)
                    continue
                }

                try {
                    val entries = signalRClient.listDirectory(currentPath)
                        ?.subscribeOn(Schedulers.io())
                        ?.blockingGet() ?: emptyList()

                    saveToCache(currentPath, entries)
                    
                    for (entry in entries) {
                        if (entry.isDirectory) {
                            if (entry.name != "..") {
                                queue.add(entry.path)
                            }
                        } else {
                            if (!shouldExclude(entry.path, exclusionPatterns)) {
                                if (entry.size <= maxFileSize) {
                                    // Cache full content
                                    try {
                                        val content = downloadFileContent(entry)
                                        textCachePrefs.edit().putString("text_${entry.path}", content).apply()
                                        mainViewModel.addLog("Cached: ${entry.name}", com.omni.sync.ui.screen.LogType.INFO)
                                    } catch (e: Exception) {
                                        Log.w("FilesViewModel", "Failed to cache file content: ${entry.path}")
                                        mainViewModel.addLog("Failed to cache: ${entry.name}", com.omni.sync.ui.screen.LogType.WARNING)
                                    }
                                } else {
                                    // Cache .fake placeholder
                                    textCachePrefs.edit().putString("text_${entry.path}", "[FILE_TOO_LARGE] size: ${entry.size}").apply()
                                    mainViewModel.addLog("Cached placeholder: ${entry.name}", com.omni.sync.ui.screen.LogType.INFO)
                                    // Also mark the path as fake in some way or just use the extension in UI if needed
                                    // For now, we'll just rename it in the listing if we were smart, 
                                    // but let's just stick to the content indicator for now.
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("FilesViewModel", "Error during recursive cache of $currentPath", e)
                }
            }
            
            viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                mainViewModel.addLog("Recursive cache complete for ${rootEntry.name}", com.omni.sync.ui.screen.LogType.SUCCESS)
                refreshCachedPaths()
            }
        }
    }

    private fun shouldExclude(path: String, patterns: List<String>): Boolean {
        if (patterns.isEmpty()) return false
        val normalizedPath = path.replace("\\", "/")
        return patterns.any { pattern ->
            val regex = pattern.replace("*", ".*").replace("?", ".")
            normalizedPath.contains(Regex(regex, RegexOption.IGNORE_CASE))
        }
    }

    private fun downloadFileContent(entry: FileSystemEntry): String {
        val totalSize = entry.size
        val contentBuilder = StringBuilder()
        val chunkSize = 128 * 1024
        var currentOffset = 0L
        while (currentOffset < totalSize) {
            val remainingBytes = totalSize - currentOffset
            val currentChunkSize = minOf(chunkSize.toLong(), remainingBytes).toInt()
            if (currentChunkSize == 0) break
            val chunk = signalRClient.getFileChunk(entry.path, currentOffset, currentChunkSize)
                ?.subscribeOn(Schedulers.io())
                ?.blockingGet() as? ByteArray
            if (chunk == null || chunk.isEmpty()) throw java.io.IOException("Incomplete file download: ${entry.path}")
            contentBuilder.append(String(chunk, Charsets.UTF_8))
            currentOffset += chunk.size
        }
        return contentBuilder.toString()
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

    fun duplicateFile(entry: FileSystemEntry) {
        if (!mainViewModel.isConnected.value) {
            _errorMessage.value = "Not connected to OmniSync Hub."
            return
        }
        if (entry.isDirectory) {
            _errorMessage.value = "Cannot duplicate directories yet."
            return
        }

        val dotIndex = entry.name.lastIndexOf('.')
        val newName = if (dotIndex != -1) {
            entry.name.substring(0, dotIndex) + ".copy" + entry.name.substring(dotIndex)
        } else {
            entry.name + ".copy"
        }

        val parent = getParentPath(entry.path)
        val separator = if (entry.path.contains("/")) "/" else "\\"
        val newPath = if (parent.isEmpty()) newName else {
            if (parent.endsWith(separator)) parent + newName else parent + separator + newName
        }

        _isSaving.value = true
        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                // 1. Get original content
                val totalSize = entry.size
                val contentBuilder = StringBuilder()
                val chunkSize = 128 * 1024
                var currentOffset = 0L
                while (currentOffset < totalSize) {
                    val remainingBytes = totalSize - currentOffset
                    val currentChunkSize = minOf(chunkSize.toLong(), remainingBytes).toInt()
                    if (currentChunkSize == 0) break
                    val chunk = signalRClient.getFileChunk(entry.path, currentOffset, currentChunkSize)
                        ?.subscribeOn(Schedulers.io())
                        ?.blockingGet() as? ByteArray
                    if (chunk != null) {
                        contentBuilder.append(String(chunk, Charsets.UTF_8))
                        currentOffset += chunk.size
                    } else break
                }

                // 2. Write to new path
                signalRClient.writeFileContent(newPath, contentBuilder.toString())
                    ?.subscribeOn(Schedulers.io())
                    ?.blockingGet()

                mainViewModel.addLog("Duplicated file: $newName", com.omni.sync.ui.screen.LogType.SUCCESS)
                
                // 3. Refresh directory
                viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                    loadDirectory(_currentPath.value)
                    _isSaving.value = false
                }
            } catch (e: Exception) {
                _isSaving.value = false
                _errorMessage.value = "Duplicate failed: ${e.message}"
            }
        }
    }

    fun createNewFile(name: String) {
        var fileName = name
        if (!fileName.contains(".")) {
            fileName += ".txt"
        }
        
        val separator = if (_currentPath.value.contains("/")) "/" else "\\"
        val fullPath = if (_currentPath.value.isEmpty()) fileName else {
            if (_currentPath.value.endsWith(separator)) _currentPath.value + fileName
            else _currentPath.value + separator + fileName
        }
        
        val newEntry = FileSystemEntry(
            name = fileName,
            path = fullPath,
            isDirectory = false,
            size = -1L, // Marker for new file
            lastModified = java.util.Date()
        )
        
        // Add to open files list
        val currentOpen = _openFiles.value.toMutableList()
        if (currentOpen.none { it.path == newEntry.path }) {
            currentOpen.add(newEntry)
            _openFiles.value = currentOpen
        }
        
        val currentContents = _openFileContents.value.toMutableMap()
        currentContents[newEntry.path] = ""
        _openFileContents.value = currentContents

        _editingFile.value = newEntry
        _editingContent.value = ""
        _hasUnsavedChanges.value = true // Force save on first edit
        mainViewModel.navigateTo(AppScreen.EDITOR)
    }

    private fun resetDownloadState() {
        _downloadingFile.value = null
        _downloadProgress.value = 0
        _downloadingSpeed.value = null
        _downloadErrorMessage.value = null
        _isDownloading.value = false
    }

    fun handleFileOpen(entry: FileSystemEntry) {
        val encrypted = findEncryptedVideo(entry)
        if (encrypted != null) {
            openDownloadedFile(encrypted, verifiedGlobalPassword, forceExternal = true)
        } else if (entry.path.contains("downloaded_videos")) {
            // It's a local file, open it directly
            openFile(File(entry.path))
        } else {
            // It's a remote file, download it first
            startFileDownload(entry)
        }
    }

    private fun openFile(file: File) {
        val uri: Uri = FileProvider.getUriForFile(
            getApplication(),
            getApplication<Application>().packageName + ".fileprovider",
            file
        )
        
        var mimeType: String? = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
        
        if (mimeType == null) {
            // Fallback to text/plain for unknown file types as requested
            mimeType = "text/plain"
        }
        
        val intent = Intent(Intent.ACTION_VIEW)
        intent.setDataAndType(uri, mimeType)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) // Needed when starting activity from non-activity context
        
        try {
            getApplication<Application>().startActivity(intent)
        } catch (e: Exception) {
            // If opening with detected/fallback mime type fails, try one last time with */*
            try {
                val genericIntent = Intent(Intent.ACTION_VIEW)
                genericIntent.setDataAndType(uri, "*/*")
                genericIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                genericIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                getApplication<Application>().startActivity(genericIntent)
            } catch (e2: Exception) {
                _errorMessage.value = "No app found to open this file: ${e2.message}"
            }
        }
    }

    private fun isMediaFile(fileName: String): Boolean {
        val extension = fileName.substringAfterLast(".", "").lowercase()
        val mimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        return mimeType?.startsWith("audio/") == true || mimeType?.startsWith("video/") == true ||
               extension in listOf("m4a", "m4v", "mp4", "mkv", "avi", "mov", "webm", "3gp", "ts", "flv")
    }
    
    // --- UI State Helpers ---
    private val _scrollPositions = mutableMapOf<String, Int>() // Path -> Index
    private val _scrollOffsets = mutableMapOf<String, Int>() // Path -> Offset

    private val _hasUnsavedChanges = MutableStateFlow(false)
    val hasUnsavedChanges: StateFlow<Boolean> = _hasUnsavedChanges

    private val _autoSaveEnabled = MutableStateFlow(mainViewModel.appConfig.value.autosaveEnabled)
    val autoSaveEnabled: StateFlow<Boolean> = _autoSaveEnabled

    fun setAutoSaveEnabled(enabled: Boolean) {
        _autoSaveEnabled.value = enabled
        val current = mainViewModel.appConfig.value
        // We can't assign to it, must use mainViewModel save method
        // But mainViewModel should expose a way to update config.
        // Actually mainViewModel has saveAppConfig() which emits.
        // I will add an updateConfig helper to MainViewModel or just update it here if I had access.
        // Since I'm refactoring, let's assume I added a way to update.
        // Actually, mainViewModel has no direct update method for single fields yet.
        // I will add a generic updateConfig to MainViewModel.
        mainViewModel.updateConfig { it.copy(autosaveEnabled = enabled) }
    }

    fun saveScrollPosition(path: String, index: Int, offset: Int) {
        _scrollPositions[path] = index
        _scrollOffsets[path] = offset
    }

    fun getScrollPosition(path: String): Pair<Int, Int> {
        return Pair(_scrollPositions[path] ?: 0, _scrollOffsets[path] ?: 0)
    }

    fun setGlobalPassword(oldPassword: String?, newPassword: String): Boolean {
        val currentHash = mainViewModel.appConfig.value.globalPasswordHash
        if (currentHash != null) {
            if (oldPassword == null || !verifyGlobalPassword(oldPassword)) {
                mainViewModel.addLog("Incorrect old password", com.omni.sync.ui.screen.LogType.ERROR)
                return false
            }
            
            // Re-encrypt keys if they exist
            if (encryptionManager.hasKeys() && oldPassword != null) {
                val privateKey = encryptionManager.getPrivateKey(oldPassword)
                if (privateKey != null) {
                    encryptionManager.encryptAndStorePrivateKey(privateKey, newPassword)
                }
            }
        } else {
            // New password, generate keys
            encryptionManager.generateKeys(newPassword)
        }

        mainViewModel.updateConfig { it.copy(globalPasswordHash = hashPassword(newPassword)) }
        verifiedGlobalPassword = newPassword
        mainViewModel.addLog("Global password set successfully", com.omni.sync.ui.screen.LogType.SUCCESS)
        return true
    }

    fun verifyGlobalPassword(password: String): Boolean {
        val currentHash = mainViewModel.appConfig.value.globalPasswordHash ?: return true // No password set
        val verified = currentHash == hashPassword(password)
        if (verified) {
            verifiedGlobalPassword = password
        }
        return verified
    }

    /** Forgotten-password escape hatch: deletes every encrypted file and the key pair, then clears the password. */
    fun hardResetPassword() {
        deleteAllEncrypted()
        // Also remove orphaned encrypted files that are no longer in the video list
        File(mainViewModel.applicationContext.filesDir, "downloaded_videos")
            .listFiles { f -> f.extension == "encrypted" }
            ?.forEach { it.delete() }
        clearDecryptedCache()
        encryptionManager.clearKeys()
        verifiedGlobalPassword = null
        mainViewModel.updateConfig { it.copy(globalPasswordHash = null) }
        mainViewModel.addLog("Password reset; all encrypted files deleted", com.omni.sync.ui.screen.LogType.WARNING)
    }

    fun isGlobalPasswordSet(): Boolean {
        return mainViewModel.appConfig.value.globalPasswordHash != null
    }

    fun getVerifiedPassword(): String? = verifiedGlobalPassword

    private fun hashPassword(password: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = digest.digest(password.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun formatBytesPerSecond(bytesPerSecond: Double): String {
        val df = DecimalFormat("#.##")
        return when {
            bytesPerSecond >= 1_000_000_000 -> "${df.format(bytesPerSecond / 1_000_000_000)} GB/s"
            bytesPerSecond >= 1_000_000 -> "${df.format(bytesPerSecond / 1_000_000)} MB/s"
            bytesPerSecond >= 1_000 -> "${df.format(bytesPerSecond / 1_000)} KB/s"
            else -> "${df.format(bytesPerSecond)} B/s"
        }
    }

    private val _isGitRepo = MutableStateFlow(false)
    val isGitRepo: StateFlow<Boolean> = _isGitRepo

    private val _gitLog = MutableStateFlow<String?>(null)
    val gitLog: StateFlow<String?> = _gitLog

    private val _commitDiff = MutableStateFlow<String?>(null)
    val commitDiff: StateFlow<String?> = _commitDiff

    private val _isGitLoading = MutableStateFlow(false)
    val isGitLoading: StateFlow<Boolean> = _isGitLoading

    fun checkGitRepo(path: String) {
        if (!mainViewModel.isConnected.value) return
        _isGitRepo.value = false
        _gitLog.value = null
        _commitDiff.value = null
        
        signalRClient.isGitRepository(path)
            ?.subscribeOn(Schedulers.io())
            ?.observeOn(AndroidSchedulers.mainThread())
            ?.subscribe({ isRepo ->
                _isGitRepo.value = isRepo
                if (isRepo) {
                    loadGitLog(path)
                }
            }, { 
                _isGitRepo.value = false
            })
    }

    fun loadGitLog(path: String) {
        if (!mainViewModel.isConnected.value) return
        _isGitLoading.value = true
        signalRClient.getGitLog(path)
            ?.subscribeOn(Schedulers.io())
            ?.observeOn(AndroidSchedulers.mainThread())
            ?.subscribe({ log ->
                _gitLog.value = log
                _isGitLoading.value = false
            }, { 
                _isGitLoading.value = false
                _gitLog.value = "Error loading git log: ${it.message}"
            })
    }

    fun loadCommitDiff(path: String, hash: String) {
        if (!mainViewModel.isConnected.value) return
        _isGitLoading.value = true
        signalRClient.getCommitDiff(path, hash)
            ?.subscribeOn(Schedulers.io())
            ?.observeOn(AndroidSchedulers.mainThread())
            ?.subscribe({ diff ->
                _commitDiff.value = diff
                _isGitLoading.value = false
            }, { 
                _isGitLoading.value = false
                _commitDiff.value = "Error loading diff: ${it.message}"
            })
    }

    fun clearGitState() {
        _isGitRepo.value = false
        _gitLog.value = null
        _commitDiff.value = null
    }

    fun formatFileSize(size: Long): String {
        if (size < 0) return "" // New file
        val mb = size.toDouble() / (1024.0 * 1024.0)
        return "${mb.toInt()} MB"
    }

    // ============ Downloaded Videos Management ============
    
    /** The list holds file names, so it is only saved in a form nothing else can read. */
    private fun loadDownloadedVideos() {
        val json = downloadedVideosPrefs.getString("downloaded_videos", null)?.let(encryptionManager::openText)
        if (json != null) {
            val type = object : com.google.gson.reflect.TypeToken<List<DownloadedVideo>>() {}.type
            _downloadedVideos.value = gson.fromJson(json, type)
        }
    }

    private fun saveDownloadedVideos() {
        val json = gson.toJson(_downloadedVideos.value)
        downloadedVideosPrefs.edit().putString("downloaded_videos", encryptionManager.sealText(json)).apply()
    }

    /**
     * What a file is called on the phone. It leaves out the real name, which could otherwise be found there,
     * but keeps the extension, which tells viewers and other apps the file's type.
     */
    private fun namelessFile(name: String): String {
        val extension = name.substringAfterLast('.', "")
        return if (extension.isEmpty()) "file" else "file.$extension"
    }

    /** Executes file actions serially over one selection, reporting partial failures and refreshing once. */
    fun performBulkFileOperation(entries: List<FileSystemEntry>, operation: BulkFileOperation, destinationDir: String? = null) {
        if (entries.isEmpty() || _isBulkOperationRunning.value) return
        if (operation != BulkFileOperation.DELETE && !mainViewModel.isConnected.value) {
            _errorMessage.value = "Not connected to OmniSync Hub."
            return
        }
        if ((operation == BulkFileOperation.COPY || operation == BulkFileOperation.MOVE) && destinationDir.isNullOrBlank()) {
            _errorMessage.value = "Choose a destination folder."
            return
        }
        _isBulkOperationRunning.value = true
        _errorMessage.value = null
        viewModelScope.launch(Dispatchers.IO) {
            var completed = 0
            val failures = mutableListOf<String>()
            try {
                for ((index, entry) in entries.withIndex()) {
                    _bulkOperationProgress.value = "${operation.name.lowercase().replaceFirstChar { it.uppercase() }} ${index + 1}/${entries.size}: ${entry.name}"
                    try {
                        require(entry.name != ".." && !entry.path.startsWith("VIRTUAL_")) { "Virtual item" }
                        val local = _downloadedVideos.value.firstOrNull { it.localPath == entry.path }
                        if (local != null && operation == BulkFileOperation.DELETE) {
                            val file = File(local.localPath)
                            check(!file.exists() || file.delete()) { "Could not delete local file" }
                            File(getApplication<Application>().cacheDir, "decrypted/${local.id}").deleteRecursively()
                            _downloadedVideos.value = _downloadedVideos.value.filterNot { it.id == local.id }
                            saveDownloadedVideos()
                            completed++
                            continue
                        }
                        require(local == null) { "Local files only support Delete" }
                        check(mainViewModel.isConnected.value) { "Disconnected" }
                        val separator = if (destinationDir?.contains('\\') == true) "\\" else "/"
                        val target = when (operation) {
                            BulkFileOperation.COPY, BulkFileOperation.MOVE -> destinationDir!!.trimEnd('\\', '/') + separator + entry.name
                            BulkFileOperation.DUPLICATE -> {
                                require(!entry.isDirectory) { "Cannot duplicate folders" }
                                val dot = entry.name.lastIndexOf('.')
                                val name = if (dot > 0) entry.name.substring(0, dot) + ".copy" + entry.name.substring(dot) else entry.name + ".copy"
                                val parent = getParentPath(entry.path)
                                parent.trimEnd('\\', '/') + (if (entry.path.contains('\\')) "\\" else "/") + name
                            }
                            BulkFileOperation.DELETE -> ""
                        }
                        if (operation != BulkFileOperation.DELETE) {
                            check(pathKey(target) != pathKey(entry.path)) { "Source and destination are the same" }
                            if (entry.isDirectory) {
                                check(!pathKey(target).startsWith(pathKey(entry.path) + "/")) { "Cannot move or copy a folder into itself" }
                            }
                        }
                        val result = when (operation) {
                            BulkFileOperation.DELETE -> signalRClient.deleteFile(entry.path)
                            BulkFileOperation.MOVE -> signalRClient.moveFile(entry.path, target)
                            BulkFileOperation.COPY, BulkFileOperation.DUPLICATE -> signalRClient.copyFile(entry.path, target)
                        }?.subscribeOn(Schedulers.io())?.timeout(60, java.util.concurrent.TimeUnit.SECONDS)?.blockingGet() ?: false
                        check(result) { "Hub rejected operation" }
                        completed++
                    } catch (e: Exception) {
                        failures.add("${entry.name}: ${e.message}")
                    }
                }
                mainViewModel.addLog("${operation.name}: $completed/${entries.size} succeeded", if (failures.isEmpty()) com.omni.sync.ui.screen.LogType.SUCCESS else com.omni.sync.ui.screen.LogType.WARNING)
                if (failures.isNotEmpty()) _errorMessage.value = "${operation.name}: $completed/${entries.size} succeeded. ${failures.joinToString("; ").take(400)}"
                if (completed > 0) withContext(Dispatchers.Main) { loadDirectory(_currentPath.value) }
            } finally {
                _bulkOperationProgress.value = null
                _isBulkOperationRunning.value = false
            }
        }
    }

    fun deleteByPath(path: String) {
        val video = _downloadedVideos.value.find { it.localPath == path }
        if (video != null) {
            deleteDownloadedVideo(video)
        } else {
            // Not a local video, try remote delete
            deleteRemoteFile(path)
        }
    }

    fun deleteRemoteFile(path: String) {
        if (!mainViewModel.isConnected.value) {
            _errorMessage.value = "Not connected to OmniSync Hub."
            return
        }

        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                val success = signalRClient.deleteFile(path)
                    ?.subscribeOn(Schedulers.io())
                    ?.blockingGet() ?: false

                if (success) {
                    mainViewModel.addLog("Deleted remote file: $path", com.omni.sync.ui.screen.LogType.SUCCESS)
                    viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                        loadDirectory(_currentPath.value)
                    }
                } else {
                    _errorMessage.value = "Failed to delete remote file."
                }
            } catch (e: Exception) {
                _errorMessage.value = "Delete failed: ${e.message}"
            }
        }
    }

    fun copyFile(sourcePath: String, destPath: String) {
        if (!mainViewModel.isConnected.value) return
        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                val success = signalRClient.copyFile(sourcePath, destPath)
                    ?.subscribeOn(Schedulers.io())
                    ?.blockingGet() ?: false
                
                if (success) {
                    mainViewModel.addLog("Copied successfully", com.omni.sync.ui.screen.LogType.SUCCESS)
                    viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                        loadDirectory(_currentPath.value)
                    }
                } else {
                    _errorMessage.value = "Copy failed."
                }
            } catch (e: Exception) {
                _errorMessage.value = "Copy error: ${e.message}"
            }
        }
    }

    fun moveFile(sourcePath: String, destPath: String) {
        if (!mainViewModel.isConnected.value) return
        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                val success = signalRClient.moveFile(sourcePath, destPath)
                    ?.subscribeOn(Schedulers.io())
                    ?.blockingGet() ?: false
                
                if (success) {
                    mainViewModel.addLog("Moved successfully", com.omni.sync.ui.screen.LogType.SUCCESS)
                    viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                        loadDirectory(_currentPath.value)
                    }
                } else {
                    _errorMessage.value = "Move failed."
                }
            } catch (e: Exception) {
                _errorMessage.value = "Move error: ${e.message}"
            }
        }
    }

    fun deleteAllEncrypted() {
        val encrypted = _downloadedVideos.value.filter { it.isEncrypted }
        encrypted.forEach { deleteDownloadedVideo(it) }
    }

    fun downloadVideoToAppData(entry: FileSystemEntry, isEncrypted: Boolean) {
        if (!mainViewModel.isConnected.value) {
            _downloadErrorMessage.value = "Not connected to OmniSync Hub."
            return
        }
        
        val password = if (isEncrypted) {
            // Get from settings? User wants ONE global password. 
            // We should have it cached or prompt? 
            // Design says "one global password that can be set in settings"
            // For download, we need the actual password string to derive the key.
            // We can't use the hash. We'll have to ask the user for it or store it temporarily.
            // Let's assume for now we pass it in.
            null // Placeholder
        } else null

        // Need to refactor this to take the password string from UI
    }

    fun downloadVideoWithGlobalPassword(entry: FileSystemEntry, password: String?, isEncrypted: Boolean) =
        downloadFilesToApp(listOf(entry), password, isEncrypted)

    /** Queues app-storage downloads in order; avoids silently rejecting every file after the first. */
    fun downloadFilesToApp(entries: List<FileSystemEntry>, password: String?, isEncrypted: Boolean) {
        if (!mainViewModel.isConnected.value) {
            _downloadErrorMessage.value = "Not connected to OmniSync Hub."
            return
        }
        val files = entries.filterNot { it.isDirectory || it.path.contains("downloaded_videos") }
        if (files.isEmpty()) {
            _downloadErrorMessage.value = "No remote files selected for download."
            return
        }

        // Use either provided password, session password, OR RSA Public Key (no password needed!)
        val finalPassword = password ?: verifiedGlobalPassword
        val publicKey = if (isEncrypted) encryptionManager.getPublicKey() else null

        if (isEncrypted && finalPassword == null && publicKey == null) {
             _downloadErrorMessage.value = "Encryption key or password required."
             return
        }

        if (_isDownloading.value) {
            _errorMessage.value = "Another download is already in progress."
            return
        }

        _downloadErrorMessage.value = null
        _isDownloading.value = true

        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            val failures = mutableListOf<String>()
            try {
                for (entry in files) {
                    _downloadingFile.value = entry
                    _downloadProgress.value = 0
                    _downloadingSpeed.value = null
                    var partialOutput: File? = null
                    try {
                val videoId = java.util.UUID.randomUUID().toString()
                val videosDir = File(mainViewModel.applicationContext.filesDir, "downloaded_videos")
                if (!videosDir.exists()) {
                    videosDir.mkdirs()
                }

                val chunkSize = 64 * 1024
                var currentOffset = 0L
                val totalSize = entry.size
                var downloadedBytes = 0L
                val startTime = System.currentTimeMillis()

                val fileName = if (isEncrypted) "$videoId.encrypted" else videoId + namelessFile(entry.name).removePrefix("file")
                val outputFile = File(videosDir, fileName)
                partialOutput = outputFile

                val fos = FileOutputStream(outputFile)
                
                var cipher: Cipher? = null
                
                if (isEncrypted) {
                    Log.d("FilesViewModel", "Initializing RSA-AES encryption")
                    val aesKey = encryptionManager.generateRandomAesKey()
                    val iv = ByteArray(16).apply { SecureRandom().nextBytes(this) }
                    
                    // 1. Encrypt AES Key with RSA Public Key (if available) or Password
                    val encryptedAesKey = if (publicKey != null) {
                        encryptionManager.encryptAesKeyWithRsa(aesKey, publicKey)
                    } else {
                        // Fallback to password-based encryption for the AES key itself
                        val passwordKey = deriveKeyFromPassword(finalPassword!!, iv) // Use IV as salt for simplicity here
                        val aesCipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
                        aesCipher.init(Cipher.ENCRYPT_MODE, passwordKey as java.security.Key)
                        aesCipher.doFinal(aesKey.encoded)
                    }
                    
                    // 2. Write Metadata: [Key Type (1 byte)] [Encrypted Key Size (4 bytes)] [Encrypted Key] [IV (16 bytes)]
                    fos.write(if (publicKey != null) 1 else 2) // 1=RSA, 2=Password
                    val keySizeBuf = java.nio.ByteBuffer.allocate(4).putInt(encryptedAesKey.size).array()
                    fos.write(keySizeBuf)
                    fos.write(encryptedAesKey)
                    fos.write(iv)
                    
                    // 3. Initialize File Cipher (AES-CBC)
                    cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    cipher.init(Cipher.ENCRYPT_MODE, aesKey, IvParameterSpec(iv))
                    Log.d("FilesViewModel", "Metadata written. Key size: ${encryptedAesKey.size}")
                }

                try {
                    while (currentOffset < totalSize) {
                        val remainingBytes = totalSize - currentOffset
                        val currentChunkSize = minOf(chunkSize.toLong(), remainingBytes).toInt()

                        if (currentChunkSize == 0) break

                        signalRClient.getFileChunk(entry.path, currentOffset, currentChunkSize)
                            ?.subscribeOn(Schedulers.io())
                            ?.blockingGet()
                            ?.let { chunk ->
                                val bytes = chunk as ByteArray
                                val processedBytes = if (cipher != null) {
                                    cipher.update(bytes)
                                } else bytes
                                
                                if (processedBytes != null) {
                                    fos.write(processedBytes)
                                }
                                downloadedBytes += bytes.size
                                currentOffset += bytes.size

                                val progress = ((downloadedBytes * 100) / totalSize).toInt()
                                _downloadProgress.value = progress

                                val elapsedSeconds = (System.currentTimeMillis() - startTime) / 1000.0
                                if (elapsedSeconds > 0) {
                                    val speedBps = downloadedBytes / elapsedSeconds
                                    _downloadingSpeed.value = formatBytesPerSecond(speedBps)
                                }
                            } ?: throw Exception("Failed to get file chunk.")
                    }
                    
                    if (cipher != null) {
                        val finalBytes = cipher.doFinal()
                        if (finalBytes != null) {
                            fos.write(finalBytes)
                        }
                    }
                } finally {
                    fos.close()
                }

                val downloadedVideo = DownloadedVideo(
                    id = videoId,
                    fileName = entry.name,
                    localPath = outputFile.absolutePath,
                    fileSize = entry.size,
                    downloadDate = java.util.Date(),
                    isEncrypted = isEncrypted
                )

                val updatedList = _downloadedVideos.value.toMutableList()
                updatedList.add(downloadedVideo)
                _downloadedVideos.value = updatedList
                saveDownloadedVideos()

                _downloadErrorMessage.value = null
                mainViewModel.addLog("Downloaded to app", com.omni.sync.ui.screen.LogType.SUCCESS)
                    } catch (e: Exception) {
                        partialOutput?.delete()
                        failures.add("${entry.name}: ${e.message}")
                        Log.e("FilesViewModel", "App download failed: ${e.javaClass.simpleName}")
                    }
                }
                if (failures.isNotEmpty()) _downloadErrorMessage.value = "${files.size - failures.size}/${files.size} downloads succeeded. ${failures.joinToString("; ").take(400)}"
            } finally {
                _isDownloading.value = false
                _downloadingFile.value = null
                _downloadProgress.value = 0
                _downloadingSpeed.value = null
            }
        }
    }

    fun deleteDownloadedVideo(video: DownloadedVideo) {
        try {
            val file = File(video.localPath)
            if (file.exists()) {
                file.delete()
            }
            File(getApplication<Application>().cacheDir, "decrypted/${video.id}").deleteRecursively()

            val updatedList = _downloadedVideos.value.toMutableList()
            updatedList.remove(video)
            _downloadedVideos.value = updatedList
            saveDownloadedVideos()

            // Refresh current directory to update the virtual list if we are in it
            loadDirectory(_currentPath.value)

            mainViewModel.addLog("Deleted downloaded file", com.omni.sync.ui.screen.LogType.INFO)
        } catch (e: Exception) {
            _errorMessage.value = "Failed to delete video: ${e.message}"
            Log.e("FilesViewModel", "Delete video error", e)
        }
    }

    /** Returns the encrypted download backing a virtual-folder entry, or null if the entry is not one. */
    fun findEncryptedVideo(entry: FileSystemEntry): DownloadedVideo? =
        _downloadedVideos.value.firstOrNull { it.isEncrypted && it.localPath == entry.path }

    /**
     * Opens a file downloaded to app storage, decrypting it to the cache first if needed.
     * Videos and images open in the in-app viewers; anything else goes to an external app
     * (or always, when [forceExternal] is set).
     */
    fun openDownloadedFile(video: DownloadedVideo, password: String? = null, forceExternal: Boolean = false) {
        if (video.isEncrypted && password == null) {
            _errorMessage.value = "Password required to open encrypted file."
            return
        }

        viewModelScope.launch(Schedulers.io().asCoroutineDispatcher()) {
            try {
                val file = File(video.localPath)
                if (!file.exists()) {
                    _errorMessage.value = "File not found."
                    return@launch
                }

                val openableFile = if (video.isEncrypted && password != null) {
                    val decryptedDir = File(mainViewModel.applicationContext.cacheDir, "decrypted/${video.id}")
                    decryptedDir.mkdirs()
                    val decryptedFile = File(decryptedDir, namelessFile(video.fileName))
                    if (!decryptedFile.exists()) {
                        val partFile = File(decryptedDir, "decrypted.part")
                        try {
                            decryptVideo(file, partFile, password)
                            if (!partFile.renameTo(decryptedFile)) throw Exception("Failed to finalize decrypted file")
                        } finally {
                            partFile.delete()
                        }
                    }
                    decryptedFile
                } else {
                    file
                }

                viewModelScope.launch(AndroidSchedulers.mainThread().asCoroutineDispatcher()) {
                    // In-app viewers use plain file:// URIs; external apps need a FileProvider URI
                    val uri = "file://${openableFile.absolutePath}"
                    when {
                        forceExternal -> openFile(openableFile)
                        com.omni.sync.utils.isVideoFile(video.fileName) -> mainViewModel.playVideo(uri, emptyList())
                        com.omni.sync.utils.isImageFile(video.fileName) -> mainViewModel.viewImages(uri, emptyList())
                        else -> openFile(openableFile)
                    }
                }
            } catch (e: Exception) {
                _errorMessage.value = "Failed to open file: ${e.message}"
                Log.e("FilesViewModel", "Open downloaded file error: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Deletes the readable copies left in the cache by [openDownloadedFile] and [startFileDownload]. */
    fun clearDecryptedCache() {
        val cacheDir = getApplication<Application>().cacheDir
        File(cacheDir, "decrypted").deleteRecursively()
        // Older builds decrypted to cacheDir/temp_<id>.<ext>
        cacheDir.listFiles { f -> f.isFile && f.name.startsWith("temp_") }?.forEach { it.delete() }
    }

    fun copyPathToClipboard(path: String) {
        val clipboard = mainViewModel.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = android.content.ClipData.newPlainText("File Path", path)
        clipboard.setPrimaryClip(clip)
        mainViewModel.addLog("Copied path to clipboard: $path", com.omni.sync.ui.screen.LogType.INFO)
    }

    private fun deriveKeyFromPassword(password: String, salt: ByteArray? = null): SecretKey {
        val digest = MessageDigest.getInstance("SHA-256")
        if (salt != null) {
            digest.update(salt)
        }
        val keyBytes = digest.digest(password.toByteArray(Charsets.UTF_8))
        return SecretKeySpec(keyBytes, "AES")
    }

    private fun decryptVideo(encryptedFile: File, decryptedFile: File, password: String) {
        Log.d("FilesViewModel", "Starting decryption of ${encryptedFile.name}")
        val fis = FileInputStream(encryptedFile)
        val fos = FileOutputStream(decryptedFile)

        try {
            // 1. Read Metadata
            val keyType = fis.read() // 1=RSA, 2=Password
            if (keyType == -1) throw Exception("Empty encrypted file")
            
            val keySizeBuf = ByteArray(4)
            if (fis.read(keySizeBuf) < 4) throw Exception("Failed to read key size")
            val keySize = java.nio.ByteBuffer.wrap(keySizeBuf).int
            
            val encryptedAesKey = ByteArray(keySize)
            if (fis.read(encryptedAesKey) < keySize) throw Exception("Failed to read encrypted key")
            
            val iv = ByteArray(16)
            if (fis.read(iv) < 16) throw Exception("Failed to read IV")
            Log.d("FilesViewModel", "Metadata read. KeyType=$keyType, KeySize=$keySize")

            // 2. Decrypt AES Key
            val aesKey = if (keyType == 1) {
                val privateKey = encryptionManager.getPrivateKey(password) ?: throw Exception("Invalid password or private key missing")
                encryptionManager.decryptAesKeyWithRsa(encryptedAesKey, privateKey)
            } else {
                val passwordKey = deriveKeyFromPassword(password, iv)
                val aesCipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
                aesCipher.init(Cipher.DECRYPT_MODE, passwordKey as java.security.Key)
                val aesKeyBytes = aesCipher.doFinal(encryptedAesKey)
                SecretKeySpec(aesKeyBytes, "AES")
            }

            // 3. Decrypt File Data
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, aesKey, IvParameterSpec(iv))

            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (fis.read(buffer).also { bytesRead = it } != -1) {
                val decrypted = cipher.update(buffer, 0, bytesRead)
                if (decrypted != null) {
                    fos.write(decrypted)
                }
            }

            val finalBytes = cipher.doFinal()
            if (finalBytes != null) {
                fos.write(finalBytes)
            }
            Log.d("FilesViewModel", "Decryption successful for ${encryptedFile.name}")
        } catch (e: Exception) {
            Log.e("FilesViewModel", "Decryption failed: ${e.message}", e)
            throw e
        } finally {
            fis.close()
            fos.close()
        }
    }
}
