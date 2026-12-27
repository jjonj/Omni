package com.omni.sync.viewmodel

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.omni.sync.utils.PhoneFileOps
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** A starting point on the phone. [start] is the folder it opens; [root] is as far up as it goes. */
data class PhonePlace(val label: String, val kind: Kind, val root: File, val start: File = root) {
    enum class Kind { STORAGE, FOLDER, APP }
}

/** One row. [children] is null for files and for folders Android won't open. */
data class PhoneItem(val file: File, val isFolder: Boolean, val size: Long, val modified: Long, val children: Int?) {
    val name: String get() = file.name
}

enum class PhoneSort(val label: String) { NAME("Name"), DATE("Date"), SIZE("Size"), TYPE("Type") }

/** Running file work. [fraction] is null while the amount is unknown. */
data class PhoneWork(val label: String, val fraction: Float? = null)

data class PhoneClip(val files: List<File>, val move: Boolean)
data class PhoneText(val file: File, val original: String)
data class PhoneDetails(val size: Long, val files: Int, val folders: Int)

/**
 * Phone tab of the Files screen. Works directly on the phone's files, without the Hub.
 * File names and paths stay in memory: only the sort and hidden-file settings are saved,
 * and nothing here writes to the app log.
 */
class PhoneFilesViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("phone_files", Context.MODE_PRIVATE)

    var places by mutableStateOf<List<PhonePlace>>(emptyList()); private set
    var hasAccess by mutableStateOf(true); private set
    /** Null while the list of places is shown. */
    var place by mutableStateOf<PhonePlace?>(null); private set
    var folder by mutableStateOf<File?>(null); private set
    /** The open folder's items, or the matches while searching. */
    var items by mutableStateOf<List<PhoneItem>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var problem by mutableStateOf<String?>(null); private set
    var query by mutableStateOf(""); private set
    var searchCut by mutableStateOf(false); private set
    var selected by mutableStateOf<Set<File>>(emptySet()); private set
    var clip by mutableStateOf<PhoneClip?>(null); private set
    var work by mutableStateOf<PhoneWork?>(null); private set
    var text by mutableStateOf<PhoneText?>(null); private set
    /** A short result for the user; the screen shows it once and clears it. */
    var message by mutableStateOf<String?>(null)

    var sort by mutableStateOf(PhoneSort.values().getOrElse(prefs.getInt("sort", 0)) { PhoneSort.NAME }); private set
    var descending by mutableStateOf(prefs.getBoolean("descending", false)); private set
    var showHidden by mutableStateOf(prefs.getBoolean("hidden", false)); private set

    /** Scroll position (row, offset) per folder. */
    val scroll = HashMap<String, Pair<Int, Int>>()
    private var loadJob: Job? = null
    private var workJob: Job? = null

    init { refreshPlaces() }

    // ---- Places and navigation ----

    /** Also re-checks file access, which the user can change in Android's settings. */
    fun refreshPlaces() {
        val app = getApplication<Application>()
        hasAccess = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        val found = mutableListOf<PhonePlace>()
        @Suppress("DEPRECATION") val internal = Environment.getExternalStorageDirectory()
        found += PhonePlace("Internal storage", PhonePlace.Kind.STORAGE, internal)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = app.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            manager.storageVolumes.filterNot { it.isPrimary }.forEach { volume ->
                volume.directory?.let { found += PhonePlace(volume.getDescription(app), PhonePlace.Kind.STORAGE, it) }
            }
        }
        listOf("Downloads" to "Download", "Camera" to "DCIM/Camera", "Pictures" to "Pictures",
            "Documents" to "Documents", "Movies" to "Movies", "Music" to "Music").forEach { (label, path) ->
            val start = File(internal, path)
            if (start.isDirectory) found += PhonePlace(label, PhonePlace.Kind.FOLDER, internal, start)
        }
        // Other apps can't open this one. It holds files/, cache/, shared_prefs/ and databases/.
        found += PhonePlace("Omni's private files", PhonePlace.Kind.APP, app.dataDir, app.filesDir)
        places = found
    }

    fun openPlace(target: PhonePlace) = open(target.start, target)

    fun open(target: File, inPlace: PhonePlace? = place) {
        query = ""
        load(target, inPlace)
    }

    /** Opens a typed path. A file opens its folder. */
    fun openPath(path: String) {
        val file = File(path.trim())
        val target = if (file.isDirectory) file else file.parentFile
        if (!file.exists() || target == null) { message = "Nothing found at that path"; return }
        val inPlace = places.filter { it.kind != PhonePlace.Kind.FOLDER }
            .firstOrNull { target.path == it.root.path || target.path.startsWith(it.root.path + "/") }
            ?: PhonePlace("Phone", PhonePlace.Kind.STORAGE, File("/"))
        open(target, inPlace)
    }

    fun showPlaces() {
        loadJob?.cancel()
        place = null; folder = null; items = emptyList(); selected = emptySet()
        query = ""; problem = null; loading = false
        refreshPlaces()
    }

    /** One step back: selection, then search, then the parent folder, then the places. */
    fun back() {
        val current = folder
        when {
            selected.isNotEmpty() -> selected = emptySet()
            query.isNotEmpty() -> search("")
            current == null || current.path == place?.root?.path -> showPlaces()
            else -> current.parentFile?.let { open(it) } ?: showPlaces()
        }
    }

    fun reload() {
        val current = folder
        when {
            query.isNotEmpty() -> search(query)
            current != null -> load(current, place)
            else -> refreshPlaces()
        }
    }

    /** The folder on screen only changes once the new one has been read, so the list never flickers. */
    private fun load(target: File, inPlace: PhonePlace?) {
        loadJob?.cancel()
        loading = true
        loadJob = viewModelScope.launch {
            val rows = withContext(Dispatchers.IO) { target.listFiles()?.let { arrange(it.asList()) } }
            place = inPlace
            if (folder != target) selected = emptySet()
            folder = target
            items = rows.orEmpty()
            selected = selected.filterTo(HashSet()) { file -> items.any { it.file == file } }
            problem = if (rows == null) "Android doesn't let Omni open this folder." else null
            searchCut = false
            loading = false
        }
    }

    // ---- Search and sorting ----

    /** Finds names in the open folder and everything below it, or in internal storage from the places list. */
    fun search(words: String) {
        query = words
        selected = emptySet()
        loadJob?.cancel()
        if (words.isBlank() || words.startsWith("/")) {   // "/" starts a path, see openPath
            val current = folder
            if (current != null) load(current, place) else { items = emptyList(); loading = false }
            return
        }
        @Suppress("DEPRECATION") val from = folder ?: Environment.getExternalStorageDirectory()
        loading = true
        problem = null
        loadJob = viewModelScope.launch {
            delay(250)   // wait for a pause in typing
            val found = ArrayList<File>()
            withContext(Dispatchers.IO) {
                val job = coroutineContext.job
                fun look(dir: File) {
                    for (file in dir.listFiles().orEmpty()) {
                        job.ensureActive()
                        if (found.size >= MAX_MATCHES) return
                        if (!showHidden && file.isHidden) continue
                        if (file.name.contains(words.trim(), ignoreCase = true)) found += file
                        if (file.isDirectory && !PhoneFileOps.isLink(file)) look(file)
                    }
                }
                look(from)
                arrange(found)
            }.let { items = it }
            searchCut = found.size >= MAX_MATCHES
            loading = false
        }
    }

    fun sortBy(choice: PhoneSort) {
        // Newest and biggest first is what people want from those two.
        descending = if (choice == sort) !descending else choice == PhoneSort.DATE || choice == PhoneSort.SIZE
        sort = choice
        prefs.edit().putInt("sort", sort.ordinal).putBoolean("descending", descending).apply()
        reload()
    }

    fun toggleHidden() {
        showHidden = !showHidden
        prefs.edit().putBoolean("hidden", showHidden).apply()
        reload()
    }

    private fun arrange(files: List<File>): List<PhoneItem> {
        val rows = files.filter { showHidden || !it.isHidden }.map {
            val isFolder = it.isDirectory
            PhoneItem(it, isFolder, if (isFolder) 0 else it.length(), it.lastModified(),
                if (isFolder) it.list()?.size else null)
        }
        val byName = compareBy<PhoneItem, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val order = when (sort) {
            PhoneSort.NAME -> byName
            PhoneSort.DATE -> compareBy { it.modified }
            PhoneSort.SIZE -> compareBy { it.size }
            PhoneSort.TYPE -> compareBy { it.file.extension.lowercase() }
        }
        return rows.sortedWith(compareByDescending<PhoneItem> { it.isFolder }
            .then(if (descending) order.reversed() else order).then(byName))
    }

    // ---- Selection ----

    fun toggle(file: File) { selected = if (file in selected) selected - file else selected + file }
    fun selectAll() { selected = if (selected.size == items.size) emptySet() else items.mapTo(HashSet()) { it.file } }
    fun clearSelection() { selected = emptySet() }

    /** Selected files in the order shown. */
    fun chosen(): List<PhoneItem> = items.filter { it.file in selected }

    fun pickUp(move: Boolean) {
        clip = PhoneClip(chosen().map { it.file }, move)
        selected = emptySet()
    }
    fun dropClip() { clip = null }

    // ---- File work ----

    fun paste() {
        val picked = clip ?: return
        val target = folder ?: return
        clip = null
        val count = count(picked.files.size)
        startWork(if (picked.move) "Moving $count" else "Copying $count",
            if (picked.move) "Moved $count" else "Copied $count") {
            total = picked.files.sumOf { PhoneFileOps.sizeOf(it, this) }
            picked.files.forEach {
                if (picked.move) PhoneFileOps.move(it, target, this) else PhoneFileOps.copy(it, target, this)
            }
        }
    }

    fun delete(files: List<File>) = startWork("Deleting ${count(files.size)}", "Deleted ${count(files.size)}") {
        files.forEach { PhoneFileOps.delete(it, this) }
    }

    fun zip(files: List<File>, name: String) {
        val target = folder ?: return
        startWork("Zipping ${count(files.size)}", "Zipped ${count(files.size)}") {
            total = files.sumOf { PhoneFileOps.sizeOf(it, this) }
            PhoneFileOps.zip(files, PhoneFileOps.freeName(target, name.removeSuffix(".zip") + ".zip", false), this)
        }
    }

    /** Extracts into a new folder next to the zip, named after it. */
    fun unzip(archive: File) = startWork("Extracting", "Extracted") {
        PhoneFileOps.unzip(archive,
            PhoneFileOps.freeName(archive.parentFile!!, archive.nameWithoutExtension, true), this)
    }

    fun rename(file: File, name: String) = startWork("Renaming", "Renamed") { PhoneFileOps.rename(file, name) }

    fun create(name: String, isFolder: Boolean) {
        val target = File(folder ?: return, name)
        startWork("Creating", if (isFolder) "Folder created" else "File created") {
            if (target.exists()) throw java.io.IOException("$name already exists")
            if (!(if (isFolder) target.mkdir() else target.createNewFile()))
                throw java.io.IOException("Couldn't create $name")
        }
    }

    /** Null if [name] can be used, otherwise what's wrong with it. */
    fun nameProblem(name: String): String? = when {
        name.isBlank() || name == "." || name == ".." -> "Enter a name"
        '/' in name -> "A name can't contain /"
        else -> null
    }

    suspend fun details(files: List<File>): PhoneDetails = withContext(Dispatchers.IO) {
        val job = coroutineContext.job
        var size = 0L; var fileCount = 0; var folders = 0
        files.forEach { top ->
            PhoneFileOps.walk(top) {
                job.ensureActive()
                if (it.isDirectory) folders++ else { fileCount++; size += it.length() }
            }
        }
        PhoneDetails(size, fileCount, folders)
    }

    fun cancelWork() { workJob?.cancel() }

    /** Progress and cancelling for one piece of work. */
    private inner class Working(private val job: Job, private val label: String) : PhoneFileOps.Step {
        var total = 0L
        private var done = 0L
        private var shownAt = 0L
        override fun add(bytes: Long) {
            job.ensureActive()
            done += bytes
            val now = System.currentTimeMillis()
            if (total > 0 && now - shownAt > 100) {
                shownAt = now
                work = PhoneWork(label, (done.toFloat() / total).coerceIn(0f, 1f))
            }
        }
    }

    private fun startWork(label: String, finished: String, block: Working.() -> Unit) {
        if (work != null) { message = "Wait until the current task is finished"; return }
        work = PhoneWork(label)
        selected = emptySet()
        workJob = viewModelScope.launch {
            message = try {
                withContext(Dispatchers.IO) { Working(coroutineContext.job, label).block() }
                finished
            } catch (_: CancellationException) {
                "Stopped. Items that were already finished stay as they are."
            } catch (e: Exception) {
                e.message ?: "That didn't work"
            }
            work = null
            reload()
        }
    }

    private fun count(number: Int) = if (number == 1) "1 item" else "$number items"

    // ---- Text files ----

    /** Opens a small text file in Omni. [otherwise] runs if it's too big or not really text. */
    fun openText(file: File, otherwise: () -> Unit) {
        viewModelScope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching {
                    if (file.length() > MAX_TEXT) return@runCatching null
                    // Strict: showing damaged characters and saving them would ruin the file.
                    try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.readBytes())).toString() }
                    catch (_: CharacterCodingException) { null }
                }
            }
            content.onFailure { message = "Couldn't open ${file.name}" }
                .onSuccess { if (it == null) otherwise() else text = PhoneText(file, it) }
        }
    }

    fun saveText(content: String) {
        val open = text ?: return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                // Written in place: replacing the file makes Android's media scanner log its name.
                runCatching { open.file.writeText(content) }
            }
            if (result.isSuccess) text = open.copy(original = content)
            message = if (result.isSuccess) "Saved" else "Couldn't save ${open.file.name}"
        }
    }

    fun closeText() { text = null; reload() }

    private companion object {
        const val MAX_MATCHES = 500
        const val MAX_TEXT = 256 * 1024L
    }
}
