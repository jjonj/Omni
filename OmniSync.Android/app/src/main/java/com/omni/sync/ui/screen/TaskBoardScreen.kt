package com.omni.sync.ui.screen

import com.omni.sync.ui.components.OmniFormField
import com.omni.sync.ui.components.OmniPanel
import omni.ui.OmniIconButton

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.omni.sync.data.taskboard.TaskBoardColumn
import com.omni.sync.data.taskboard.TaskBoardProject
import com.omni.sync.data.taskboard.TaskBoardQuestion
import com.omni.sync.data.taskboard.TaskBoardSnapshot
import com.omni.sync.data.taskboard.TaskBoardStore
import com.omni.sync.data.taskboard.TaskBoardTask
import com.omni.sync.data.taskboard.TaskBoardTaskDraft
import com.omni.sync.data.taskboard.TaskBoardTimeline
import com.omni.sync.data.taskboard.TaskBoardOfflineDrafts
import com.omni.sync.data.taskboard.TaskBoardAttachmentStore
import com.omni.sync.data.taskboard.TaskBoardPhoneClient
import com.omni.sync.data.taskboard.TaskBoardConflictException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.omni.sync.data.repository.SignalRClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant

/** Transient transport failure means a durable phone draft, not a failed user edit. */
private class TaskBoardQueuedException : Exception()

/** Phone-only presentation. The PC remains authoritative and assigns the real task ID. */
private data class OptimisticTaskCreate(
    val operationId: String, val draft: TaskBoardTaskDraft, val status: String,
    val taskId: String? = null
)

private fun requirePcApplied(receipt: TaskBoardPhoneClient.Submission) {
    when (receipt.status) {
        "applied" -> Unit
        "queued" -> throw TaskBoardQueuedException()
        else -> throw TaskBoardConflictException(receipt.details ?: "PC edit needs review")
    }
}

// Queue snoozes are UI-only (like desktop TaskBoard), not competing Markdown state.
private fun queueSnoozeKey(root: String): String = "taskboard.queue.snoozed:$root"

private fun readTaskQueueSnoozes(
    preferences: android.content.SharedPreferences,
    root: String
): Map<String, Long> = runCatching {
    val json = JSONObject(preferences.getString(queueSnoozeKey(root), "{}") ?: "{}")
    buildMap {
        val keys = json.keys()
        while (keys.hasNext()) {
            val id = keys.next()
            val expiry = json.optLong(id)
            if (expiry > System.currentTimeMillis()) put(id, expiry)
        }
    }
}.getOrDefault(emptyMap())

private fun saveTaskQueueSnoozes(
    preferences: android.content.SharedPreferences,
    root: String,
    snoozes: Map<String, Long>
) {
    val json = JSONObject()
    snoozes.filterValues { it > System.currentTimeMillis() }
        .forEach { (id, expiry) -> json.put(id, expiry) }
    preferences.edit().putString(queueSnoozeKey(root), json.toString()).apply()
}

private fun readCollapsedEpics(preferences: android.content.SharedPreferences, root: String): Set<String> =
    preferences.getStringSet("collapsed_epics:$root", emptySet())?.toSet() ?: emptySet()

private fun visibleTaskQueue(
    board: TaskBoardSnapshot,
    snoozes: Map<String, Long>
): List<TaskBoardTask> = board.userQueue().filter {
    (snoozes[it.id] ?: 0L) <= System.currentTimeMillis()
}

/** Phone workbench uses the same task/column concepts as desktop but keeps
 * filters and selection local. No transient UI state is written to Markdown. */
private fun mobileTaskMatches(task: TaskBoardTask, board: TaskBoardSnapshot, mode: String,
    queueModes: Map<String, String> = emptyMap(), todayIds: Set<String>? = null): Boolean {
    if (mode == "today") return task.id in (todayIds ?: mobileTodaysWorkIds(board))
    val terminal = task.completed != null || board.columns.any { it.id == task.column && it.terminal }
    val waiting = board.waitingFor(task).isNotEmpty()
    return when (mode) {
        "focus" -> !terminal && task.kind != "epic" &&
            ("priority" in task.attention || task.kind == "for_user" ||
                "needs-user" in task.attention || (task.question != null && task.question.answer.isNullOrBlank()))
        "doing" -> !terminal && (task.column == "in-progress" || task.claimedBy != null)
        "ready" -> !terminal && board.columns.any { it.id == task.column && it.aiReady }
        "queued" -> !terminal && queueModes[task.id] == "queue"
        "priority" -> !terminal && "priority" in task.attention
        "attention" -> task.attention.isNotEmpty() || task.question != null
        "user" -> board.isInUserInbox(task)
        "waiting" -> waiting
        "blocked" -> "blocked" in task.attention || task.column == "blocked"
        "done" -> terminal && task.kind != "epic"
        "epics" -> task.kind == "epic"
        else -> true
    }
}

/** A creation has no locally synced Markdown yet. Match view filters using its
 * persisted draft, without inventing a canonical task or enabling PC-side actions. */
private fun pendingCreateMatches(
    create: OptimisticTaskCreate, board: TaskBoardSnapshot, mode: String
): Boolean {
    val draft = create.draft
    val column = board.columns.firstOrNull { it.id == draft.column }
    val terminal = column?.terminal == true
    val waiting = draft.dependsOn.any { id ->
        id !in board.archivedIds && board.taskById(id)?.let { task ->
            task.completed == null && board.columns.none { it.id == task.column && it.terminal }
        } != false
    }
    return when (mode) {
        "all", "today" -> true // The creation is always new today.
        "ready" -> !terminal && column?.aiReady == true
        "doing" -> !terminal && draft.column == "in-progress"
        "focus" -> !terminal && draft.kind != "epic" &&
            (draft.kind == "for_user" || draft.attention.any { it in setOf("priority", "needs-user") })
        "priority" -> !terminal && "priority" in draft.attention
        "attention" -> draft.attention.isNotEmpty()
        "user" -> draft.kind == "for_user" || "needs-user" in draft.attention
        "waiting" -> waiting
        "blocked" -> draft.column == "blocked" || "blocked" in draft.attention
        "done" -> terminal && draft.kind != "epic"
        "epics" -> draft.kind == "epic"
        "queued" -> false // Queue intent is PC-owned, never inferred from a draft.
        else -> true
    }
}

private fun mobileTaskSort(mode: String): Comparator<TaskBoardTask> = when (mode) {
    "newest" -> compareByDescending<TaskBoardTask> { it.created.orEmpty() }.thenByDescending { it.id }
    "oldest" -> compareBy<TaskBoardTask> { it.created.orEmpty() }.thenBy { it.id }
    "title" -> compareBy<TaskBoardTask> { it.title.lowercase() }.thenBy { it.id }
    else -> compareBy<TaskBoardTask>({ attentionRank(it) }, { it.kind != "epic" }, { it.id })
}

/** Match desktop's column-local persisted insertion anchors. A compact
 * 'Position below' chooser replaces mouse drag/drop on the phone. */
private fun completionTime(task: TaskBoardTask): Long =
    task.completedAt?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
        ?: task.completed?.let { runCatching { java.time.LocalDate.parse(it).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull() }
        ?: 0L

private fun mobileOrderedTasks(tasks: List<TaskBoardTask>, sort: String, terminal: Boolean = false): List<TaskBoardTask> {
    if (terminal) return tasks.sortedWith(compareByDescending<TaskBoardTask> { completionTime(it) }.thenByDescending { it.id })
    val base = tasks.sortedWith(mobileTaskSort(sort))
    if (sort != "priority") return base
    val arranged = base.toMutableList()
    base.filter { it.positionAfter != null && it.positionAfter != it.id }
        .sortedWith(compareBy<TaskBoardTask> { it.positionedAt.orEmpty() }.thenBy { it.id })
        .forEach { placed ->
            val current = arranged.indexOfFirst { it.id == placed.id }
            if (current < 0 || arranged.none { it.id == placed.positionAfter }) return@forEach
            arranged.removeAt(current)
            val anchor = arranged.indexOfFirst { it.id == placed.positionAfter }
            if (anchor >= 0) arranged.add(anchor + 1, placed)
        }
    return arranged
}

private fun TaskBoardColumn.canAutoQueue(): Boolean =
    aiReady && !advisory && !terminal && id != "draft"

private fun TaskBoardSnapshot.canQueue(task: TaskBoardTask): Boolean =
    columns.any { it.id == task.column && it.canAutoQueue() } &&
        task.kind in setOf("task", "recurring") && task.completed == null &&
        task.claimedBy == null && waitingFor(task).isEmpty() &&
        task.attention.none { it in setOf("blocked", "needs-user", "question") } &&
        task.question?.answer?.isBlank() != true

private fun TaskBoardColumn.snoozedNow(): Boolean =
    snoozedUntil?.let { runCatching {
        java.time.Instant.parse(it).isAfter(java.time.Instant.now())
    }.getOrDefault(false) } ?: false

/** Today's activity plus the ten highest-priority unclaimed pickups, matching desktop intent. */
private fun mobileTodaysWorkIds(board: TaskBoardSnapshot): Set<String> {
    val now = java.time.ZonedDateTime.now()
    val day = now.toLocalDate().toString()
    fun date(value: String?): java.time.LocalDate? = runCatching {
        if (value.isNullOrBlank()) null else if (value.length == 10) java.time.LocalDate.parse(value)
        else java.time.Instant.parse(value).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    }.getOrNull()
    val active = board.tasks.filter { it.kind != "epic" }
    val touched = active.filter { task ->
        listOf(task.created, task.completed, task.completedAt).any { date(it)?.toString() == day } ||
            java.time.Instant.ofEpochMilli(task.modifiedAtMillis)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString() == day
    }.map { it.id }.toMutableSet()
    val candidates = active.mapNotNull { task ->
        val column = board.columns.firstOrNull { it.id == task.column }
        if (column == null || column.terminal || task.completed != null || task.claimedBy != null ||
            task.kind !in setOf("task", "recurring") || task.column == "draft" ||
            board.waitingFor(task).isNotEmpty() || task.attention.any { it in setOf("needs-user", "question", "prepare") }) return@mapNotNull null
        val ageHours = (System.currentTimeMillis() - task.modifiedAtMillis) / 3600000
        val tier = when {
            "priority" in task.attention -> 1
            task.column == "in-progress" && ageHours >= 24 -> 2
            task.column == "blocked" && ageHours >= 6 -> 3
            column.aiReady && task.column !in setOf("in-progress", "blocked") && "blocked" !in task.attention ->
                if (date(task.created)?.isAfter(now.toLocalDate().minusDays(7)) == true) 4 else 5
            else -> return@mapNotNull null
        }
        task to tier
    }.sortedWith(compareBy<Pair<TaskBoardTask, Int>> { it.second }
        .thenByDescending { it.first.created.orEmpty() }.thenBy { it.first.id })
    touched.addAll(candidates.take(10).map { it.first.id })
    return touched
}

private val mobileFilters = listOf(
    "all" to "All", "today" to "Today's work", "focus" to "Focus", "doing" to "In progress",
    "ready" to "AI ready", "queued" to "Queued", "priority" to "Priority", "user" to "Inbox",
    "blocked" to "Blocked", "waiting" to "Waiting", "done" to "Done",
    "epics" to "Epics"
)

private data class CreateTaskRequest(
    val column: String,
    val parent: String? = null,
    val category: String? = null,
    val kind: String = "task",
    val seedDraft: TaskBoardTaskDraft? = null
)

private fun splitPhoneDumpLine(source: String): Pair<String, String> {
    val clean = source.trim().replace(Regex("\\s+"), " ")
    if (clean.length <= 105) return clean to ""
    val breakpoint = clean.lastIndexOf(' ', 105).takeIf { it >= 45 } ?: 105
    return clean.take(breakpoint).trim() to clean.drop(breakpoint).trim()
}

@Composable
fun TaskBoardScreen(signalR: SignalRClient, parentPadding: PaddingValues = PaddingValues(0.dp),
                    onOpenAgentSession: (String) -> Unit = {}) {
    TaskBoardTheme {
        TaskBoardContents(parentPadding, signalR, onOpenAgentSession)
    }
}

@Composable
private fun TaskBoardContents(parentPadding: PaddingValues, signalR: SignalRClient,
                              onOpenAgentSession: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val boardPreferences = remember { context.getSharedPreferences("taskboard_mobile", android.content.Context.MODE_PRIVATE) }
    var selectedRoot by remember { mutableStateOf(boardPreferences.getString("selected_board", TaskBoardStore.defaultRoot().absolutePath) ?: TaskBoardStore.defaultRoot().absolutePath) }
    val store = remember(selectedRoot) { TaskBoardStore(java.io.File(selectedRoot)) }
    val offlineDrafts = remember { TaskBoardOfflineDrafts(context) }
    val phoneWriter = remember(signalR) { TaskBoardPhoneClient(signalR, offlineDrafts, context) }
    var projects by remember { mutableStateOf<List<TaskBoardProject>>(emptyList()) }
    var projectOrder by remember { mutableStateOf(
        boardPreferences.getString("mobile_board_order", "").orEmpty().split('|').filter { it.isNotBlank() }
    ) }
    val displayedProjects = projects.sortedWith(
        compareBy<TaskBoardProject> { path -> projectOrder.indexOf(path.root.absolutePath)
            .let { if (it < 0) Int.MAX_VALUE else it } }.thenBy { it.name.lowercase() })
    fun setProjectOrder(paths: List<String>) {
        projectOrder = paths
        boardPreferences.edit().putString("mobile_board_order", paths.joinToString("|")).apply()
    }
    var showBoardOrder by remember { mutableStateOf(false) }
    var boardSelectorExpanded by remember { mutableStateOf(false) }
    var showCreateBoard by remember { mutableStateOf(false) }
    var actionsExpanded by remember { mutableStateOf(false) }
    var newMenuExpanded by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var showColumnTabs by remember { mutableStateOf(boardPreferences.getBoolean("mobile_column_tabs", false)) }
    var showHiddenColumns by remember { mutableStateOf(false) }
    var showTaskDump by remember { mutableStateOf(false) }
    var taskDumpText by remember { mutableStateOf("") }
    var taskDumpPriorities by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var compactView by remember {
        mutableStateOf(boardPreferences.getBoolean("mobile_list_view", true))
    }
    var queueMode by remember { mutableStateOf(false) }
    var reviewMode by remember { mutableStateOf(false) }
    var pendingInboxTask by remember { mutableStateOf<Pair<String, String>?>(null) }
    var returnToInbox by remember { mutableStateOf(false) }
    var skippedQueueIds by remember(selectedRoot) { mutableStateOf<Set<String>>(emptySet()) }
    var queueSnoozes by remember(selectedRoot) { mutableStateOf(readTaskQueueSnoozes(boardPreferences, selectedRoot)) }
    var filterMode by remember { mutableStateOf(boardPreferences.getString("mobile_filter", "all") ?: "all") }
    var sortMode by remember { mutableStateOf(boardPreferences.getString("mobile_sort", "priority") ?: "priority") }
    var queueModes by remember(selectedRoot) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var queueModesLoaded by remember(selectedRoot) { mutableStateOf(false) }
    // PC ACK can precede Syncthing's updated _board.md; show the acknowledged
    // policy and prevent a second tap accidentally reverting it until phone sync.
    var awaitingColumnSync by remember(selectedRoot) { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var queueOverviewOpen by remember(selectedRoot) { mutableStateOf(false) }
    var agentControlsTask by remember(selectedRoot) { mutableStateOf<TaskBoardTask?>(null) }
    var queueOverview by remember(selectedRoot) {
        mutableStateOf<Map<String, TaskBoardPhoneClient.QueueIntent>?>(null)
    }
    var queueOverviewError by remember(selectedRoot) { mutableStateOf<String?>(null) }
    var queueOverviewRefresh by remember { mutableStateOf(0) }
    var hideWaiting by remember { mutableStateOf(boardPreferences.getBoolean("mobile_hide_waiting", false)) }
    var advancedOpen by remember { mutableStateOf(boardPreferences.getBoolean("mobile_tools_open", false)) }
    var focusedColumn by remember(selectedRoot) { mutableStateOf<String?>(null) }
    var collapsedEpics by remember(selectedRoot) { mutableStateOf(readCollapsedEpics(boardPreferences, selectedRoot)) }
    var selection by remember(selectedRoot) { mutableStateOf<Set<String>>(emptySet()) }
    var selecting by remember(selectedRoot) { mutableStateOf(false) }
    var showBatchActions by remember { mutableStateOf(false) }
    var batchDestination by remember { mutableStateOf<String?>(null) }
    var batchArchiveConfirm by remember { mutableStateOf(false) }


    var snapshot by remember { mutableStateOf<TaskBoardSnapshot?>(null) }
    var changedTaskIds by remember(selectedRoot) { mutableStateOf<Set<String>>(emptySet()) }
    var editingTask by remember { mutableStateOf<TaskBoardTask?>(null) }
    var createTaskRequest by remember { mutableStateOf<CreateTaskRequest?>(null) }
    var showColumns by remember { mutableStateOf(false) }
    var showPendingPhoneEdits by remember { mutableStateOf(false) }
    var pendingPhoneEditsRevision by remember { mutableStateOf(0) }
    var creatingLocally by remember(selectedRoot) { mutableStateOf<List<OptimisticTaskCreate>>(emptyList()) }
    val predictedCreates = remember(selectedRoot, pendingPhoneEditsRevision, snapshot, creatingLocally) {
        val current = snapshot
        val boardId = runCatching { phoneWriter.boardIdentity(store.root) }.getOrNull()
        if (current != null && boardId != null) {
            offlineDrafts.retireSyncedCreates(boardId,
                current.tasks.map { it.id }.toSet() + current.archivedIds,
                current.tasks.map { it.revision }.toSet())
        }
        val persisted = if (boardId == null) emptyList() else offlineDrafts.all()
            .filter { it.boardId == boardId && it.taskId == "CREATE" }
            .mapNotNull { saved ->
                runCatching {
                    val json = JSONObject(saved.edited)
                    fun strings(key: String): List<String> = json.optJSONArray(key)?.let { array ->
                        (0 until array.length()).mapNotNull { index ->
                            array.optString(index).takeIf { it.isNotBlank() }
                        }
                    }.orEmpty()
                    fun optional(key: String): String? =
                        json.optString(key).takeUnless { it.isBlank() || it == "null" }
                    OptimisticTaskCreate(saved.operationId, TaskBoardTaskDraft(
                        title = json.getString("title"), column = json.getString("column"),
                        kind = json.optString("kind", "task"), description = json.optString("description"),
                        parent = optional("parent"), category = optional("category"),
                        attention = strings("attention"), dependsOn = strings("depends_on")
                    ), when (saved.state) {
                        "applied" -> "Created on PC · awaiting phone sync"
                        "draft" -> "Saved on phone · sending to PC"
                        else -> "Unconfirmed · review Pending PC edits"
                    }, saved.createdTaskId)
                }.getOrNull()
            }
        (persisted + creatingLocally.filterNot { local ->
            persisted.any { it.operationId == local.operationId }
        }).distinctBy { it.operationId }
    }
    var showAddColumn by remember { mutableStateOf(false) }
    var renameColumn by remember { mutableStateOf<TaskBoardColumn?>(null) }
    var deleteColumn by remember { mutableStateOf<TaskBoardColumn?>(null) }
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember(selectedRoot) { mutableStateOf(false) }
    var storageAccess by remember { mutableStateOf(TaskBoardStore.hasStorageAccess()) }
    var error by remember { mutableStateOf<String?>(null) }
    var syncNotice by remember { mutableStateOf<String?>(null) }
    var archiveConfirmation by remember { mutableStateOf<TaskBoardTask?>(null) }
    var archiveUndo by remember(selectedRoot) { mutableStateOf<Pair<String, String>?>(null) }
    var taskQuery by remember { mutableStateOf("") }
    var attentionOnly by remember { mutableStateOf(false) }

    fun refresh() {
        storageAccess = TaskBoardStore.hasStorageAccess()
        if (!storageAccess) {
            snapshot = null
            return
        }
        // Only one full PC scan at a time. A distant connection can take far
        // longer than the polling period, especially for a large board.
        if (refreshing) return
        refreshing = true
        val currentStore = store
        scope.launch {
            loading = snapshot == null
            error = null
            try {
                // Read-only, clearly offline-marked cached data appears before
                // the potentially slow PC round-trip. Never replace a live board
                // with an older cache or a different selected board's snapshot.
                if (snapshot == null) {
                    val cached = withContext(Dispatchers.IO) { phoneWriter.cachedBoard(currentStore) }
                    if (selectedRoot == currentStore.root.absolutePath && snapshot == null && cached != null) {
                        snapshot = cached
                        loading = false
                    }
                }
                val (available, board) = withContext(Dispatchers.IO) {
                    TaskBoardStore.discoverBoards() to phoneWriter.loadBoard(currentStore)
                }
                if (selectedRoot == currentStore.root.absolutePath) {
                    projects = available
                    val canonical = available.firstOrNull { it.name.equals(board.name, ignoreCase = true) }
                    if (available.none { it.root.absolutePath == selectedRoot } && canonical != null) {
                        selectedRoot = canonical.root.absolutePath
                        boardPreferences.edit().putString("selected_board", selectedRoot).apply()
                    } else if (!loading || snapshot == null) {
                        // A concurrent edit must not be replaced by a stale read.
                        val previous = snapshot?.takeIf { it.root.absolutePath == currentStore.root.absolutePath }
                        if (previous != null) {
                            val revisions = previous.tasks.associate { it.id to it.revision }
                            changedTaskIds = changedTaskIds + board.tasks.filter {
                                revisions[it.id] != it.revision
                            }.map { it.id }
                        }
                        snapshot = board
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (selectedRoot == currentStore.root.absolutePath) {
                    error = failure.message ?: failure.toString()
                    projects = withContext(Dispatchers.IO) { TaskBoardStore.discoverBoards() }
                }
            } finally {
                if (selectedRoot == currentStore.root.absolutePath) loading = false
                refreshing = false
            }
        }
    }

    fun mutate(
        action: suspend () -> Unit,
        onSuccess: () -> Unit = {},
        onFailure: () -> Unit = {}
    ) {
        scope.launch {
            loading = true
            error = null
            runCatching {
                withContext(Dispatchers.IO) {
                    action()
                    phoneWriter.loadBoard(store)
                }
            }.onSuccess {
                snapshot = it
                onSuccess()
            }.onFailure {
                if (it is TaskBoardQueuedException) {
                    syncNotice = "Saved on phone; syncing to PC automatically"
                    onSuccess() // Close the editor, but never claim the PC board has updated.
                } else {
                    error = it.message ?: it.toString()
                    onFailure()
                }
            }
            pendingPhoneEditsRevision++
            loading = false
        }
    }

    /** Batch edits preserve original operation IDs and stop on real conflicts. */
    fun applyBatch(mode: String, destination: String? = null) {
        val board = snapshot ?: return
        val tasks = board.tasks.filter { it.id in selection && it.kind != "epic" }
        if (tasks.isEmpty()) return
        showBatchActions = false
        batchArchiveConfirm = false
        scope.launch {
            loading = true
            error = null
            var confirmed = 0
            var queued = 0
            try {
                withContext(Dispatchers.IO) {
                    for (task in tasks) {
                        val receipt = when (mode) {
                            "archive" -> phoneWriter.submitArchive(store.root, task)
                            "priority" -> phoneWriter.submitUpdate(store.root, task,
                                task.toDraft().copy(attention = (task.attention + "priority").distinct()))
                            "unpriority" -> phoneWriter.submitUpdate(store.root, task,
                                task.toDraft().copy(attention = task.attention - "priority"))
                            "move" -> phoneWriter.submitUpdate(store.root, task,
                                task.toDraft().copy(column = requireNotNull(destination)))
                            "queue", "backlog" -> phoneWriter.submitQueue(store.root, task, mode == "queue")
                            else -> error("Unknown bulk action")
                        }
                        when (receipt.status) {
                            "applied" -> confirmed++
                            "queued" -> queued++
                            else -> throw TaskBoardConflictException(
                                receipt.details ?: "Batch edit needs review")
                        }
                    }
                }
                if (queued > 0) syncNotice = "$queued edits saved on phone; syncing automatically"
                if (mode == "queue" || mode == "backlog") {
                    runCatching { withContext(Dispatchers.IO) { phoneWriter.queueModes(store.root) } }
                        .onSuccess { queueModes = it; queueModesLoaded = true }
                }
                selection = emptySet()
                selecting = false
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                error = "$confirmed confirmed, $queued queued. " +
                    (failure.message ?: "Remaining edits not applied")
            } finally {
                snapshot = runCatching { withContext(Dispatchers.IO) { phoneWriter.loadBoard(store) } }
                    .getOrNull() ?: snapshot
                pendingPhoneEditsRevision++
                loading = false
            }
        }
    }

    suspend fun saveColumnsViaPc(columns: List<TaskBoardColumn>, expectedRevision: String) {
        val result = phoneWriter.submitColumns(store.root, expectedRevision, columns, snapshot?.sourceText)
        requirePcApplied(result)
    }

    fun reloadQueueIntents() {
        queueOverviewRefresh++
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { phoneWriter.queueModes(store.root) } }
                .onSuccess { queueModes = it; queueModesLoaded = true }
        }
    }

    fun toggleTaskQueue(task: TaskBoardTask) {
        if (loading || queueModes[task.id] == null) return
        val enable = queueModes[task.id] != "queue"
        mutate(action = {
            // Use the authoritative queue revision, not an eventually synced phone file.
            val intent = phoneWriter.queueIntents(store.root)[task.id]
                ?: error("PC queue no longer contains ${task.id}; refresh the board")
            if ((intent.mode == "queue") != enable)
                requirePcApplied(phoneWriter.submitQueue(store.root, task, enable, intent.revision))
        }, onSuccess = { reloadQueueIntents() })
    }

    fun toggleColumnQueue(column: TaskBoardColumn, board: TaskBoardSnapshot) {
        if (loading || !column.canAutoQueue() || column.id in awaitingColumnSync) return
        val enable = !column.autoQueue
        val changed = board.columns.map { if (it.id == column.id) it.copy(autoQueue = enable) else it }
        val failed = mutableListOf<String>()
        mutate(action = {
            // First save future-task policy, then align today's eligible tasks (desktop semantics).
            saveColumnsViaPc(changed, board.boardRevision)
            val remote = phoneWriter.queueIntents(store.root)
            for (task in board.tasks.filter { it.column == column.id && board.canQueue(it) }) {
                val intent = remote[task.id] ?: continue
                if ((intent.mode == "queue") == enable) continue
                try {
                    requirePcApplied(phoneWriter.submitQueue(store.root, task, enable, intent.revision))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // The policy is already saved; preserve that success and report partial alignment.
                    failed += "${task.id}: ${failure.message ?: "conflict"}"
                }
            }
        }, onSuccess = {
            awaitingColumnSync = awaitingColumnSync + (column.id to enable)
            reloadQueueIntents()
            if (failed.isNotEmpty()) error = "${column.name} auto-queue saved on PC, but " +
                "${failed.size} task(s) need reconciliation: ${failed.take(3).joinToString("; ")}"
            else syncNotice = "${column.name} auto-queue ${if (enable) "on" else "off"} on PC; awaiting phone sync"
        })
    }

    fun generateDump() {
        val board = snapshot ?: return
        val rows = taskDumpText.lines().withIndex().filter { it.value.isNotBlank() }
        if (rows.isEmpty() || loading) return
        val priorities = taskDumpPriorities
        val prepared = rows.map { row ->
            val (title, description) = splitPhoneDumpLine(row.value)
            OptimisticTaskCreate(java.util.UUID.randomUUID().toString(),
                TaskBoardTaskDraft(title = title, description = description,
                    column = defaultCreateColumn(board),
                    attention = if (row.index in priorities) listOf("priority") else emptyList()),
                "Preparing on phone…")
        }
        creatingLocally = creatingLocally + prepared
        val currentStore = store
        scope.launch {
            loading = true
            error = null
            var completed = 0
            try {
                val nextSnapshot = withContext(Dispatchers.IO) {
                    for (preview in prepared) {
                        val result = phoneWriter.submitCreate(currentStore.root, board.boardRevision,
                            preview.draft, preview.operationId, board.sourceText)
                        requirePcApplied(result)
                        completed++
                    }
                    phoneWriter.loadBoard(currentStore)
                }
                snapshot = nextSnapshot
                showTaskDump = false
                taskDumpText = ""
                taskDumpPriorities = emptySet()
            } catch (failure: Exception) {
                val pending = failure is TaskBoardQueuedException
                val rest = rows.drop(completed + if (pending) 1 else 0)
                if (pending) syncNotice = "Saved on phone; syncing automatically"
                taskDumpText = rest.joinToString("\n") { it.value }
                taskDumpPriorities = rest.mapIndexedNotNull { index, item ->
                    if (item.index in priorities) index else null
                }.toSet()
                if (!pending) error = "$completed of ${rows.size} tasks created; remaining lines preserved. ${failure.message}"
                snapshot = runCatching { withContext(Dispatchers.IO) { phoneWriter.loadBoard(currentStore) } }.getOrNull() ?: snapshot
            } finally {
                val ids = prepared.map { it.operationId }.toSet()
                creatingLocally = creatingLocally.filterNot { it.operationId in ids }
                pendingPhoneEditsRevision++
                loading = false
            }
        }
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refresh()
    }

    LaunchedEffect(selectedRoot) {
        snapshot = null
        refresh()
    }

    LaunchedEffect(snapshot, pendingInboxTask, loading) {
        val target = pendingInboxTask ?: return@LaunchedEffect
        val current = snapshot ?: return@LaunchedEffect
        if (loading || current.root.absolutePath != target.first || !current.liveFromPc) return@LaunchedEffect
        pendingInboxTask = null
        editingTask = current.taskById(target.second)
        queueMode = false
        if (editingTask == null) {
            returnToInbox = false
            reviewMode = true
        }
    }
    LaunchedEffect(snapshot?.boardRevision, selectedRoot) {
        snapshot?.let { board ->
            awaitingColumnSync = awaitingColumnSync.filter { (id, expected) ->
                board.columns.firstOrNull { it.id == id }?.autoQueue != expected
            }
        }
    }

    // No manual retry dialog for ordinary connectivity changes. Pending drafts
    // survive app restarts and replay with the original idempotent operation ID.
    LaunchedEffect(phoneWriter) {
        delay(1200) // Allow a newly submitted edit to complete its first attempt.
        var lastReceiptCheck = 0L
        while (true) {
            val localEdits = offlineDrafts.all()
            val hasPending = localEdits.any { it.state == "draft" }
            val needsReceipt = localEdits.any {
                it.taskId == "CREATE" && it.state == "applied" && it.createdTaskId == null
            }
            if (hasPending || needsReceipt) signalR.ensureAgentAuthentication()
            if (signalR.hubAuthenticated.value) {
                try {
                    val delivered = if (hasPending) withContext(Dispatchers.IO) {
                        phoneWriter.syncPending()
                    } else 0
                    if (delivered > 0) refresh()
                    val now = android.os.SystemClock.elapsedRealtime()
                    val recovered = if (lastReceiptCheck == 0L || now - lastReceiptCheck > 45_000L) {
                        lastReceiptCheck = now
                        withContext(Dispatchers.IO) { phoneWriter.recoverAppliedCreateIdentities() }
                    } else 0
                    if (hasPending || recovered > 0) pendingPhoneEditsRevision++
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    android.util.Log.w("TaskBoardPhone", "Deferred draft sync: ${failure.message}")
                }
            }
            delay(4000)
        }
    }

    // Refresh against the PC while connected. The independent vault sync may be
    // minutes behind (or stopped entirely), so local mtime is not an online signal.
    LaunchedEffect(selectedRoot, reviewMode) {
        if (!reviewMode) {
            delay(60000)
            while (true) {
                if (!loading && !refreshing && editingTask == null && createTaskRequest == null) {
                    val currentStore = store
                    signalR.ensureAgentAuthentication()
                    runCatching { withContext(Dispatchers.IO) {
                        phoneWriter.loadBoard(currentStore)
                    } }.onSuccess { fresh ->
                        if (selectedRoot == currentStore.root.absolutePath && !loading &&
                            editingTask == null && createTaskRequest == null) {
                            val previous = snapshot
                            if (previous != null) {
                                val revisions = previous.tasks.associate { it.id to it.revision }
                                changedTaskIds = changedTaskIds + fresh.tasks.filter {
                                    revisions[it.id] != it.revision
                                }.map { it.id }
                            }
                            if (previous != fresh) snapshot = fresh
                        }
                    }.onFailure { failure ->
                        if (failure is CancellationException) throw failure
                    }
                }
                delay(60000)
            }
        }
    }

    // Queue state is PC-owned; avoid expensive full PC board scans every 9s.
    LaunchedEffect(selectedRoot, reviewMode) {
        while (!reviewMode) {
            if (signalR.hubAuthenticated.value) {
                runCatching { withContext(Dispatchers.IO) { phoneWriter.queueModes(store.root) } }
                    .onSuccess { queueModes = it; queueModesLoaded = true }
            }
            delay(45000)
        }
    }

    LaunchedEffect(selectedRoot, queueOverviewOpen, queueOverviewRefresh) {
        if (queueOverviewOpen) {
            queueOverviewError = null
            runCatching { withContext(Dispatchers.IO) { phoneWriter.queueIntents(store.root) } }
                .onSuccess {
                    queueOverview = it
                    queueModes = it.mapValues { (_, intent) -> intent.mode }
                    queueModesLoaded = true
                }
                .onFailure { queueOverviewError = it.message ?: "PC queue unavailable" }
        }
    }

    LaunchedEffect(syncNotice) {
        if (syncNotice != null) {
            delay(4200)
            syncNotice = null
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .padding(parentPadding),
        topBar = {
            if (!reviewMode) TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = TaskBoardColors.surface,
                    titleContentColor = TaskBoardColors.text,
                    actionIconContentColor = TaskBoardColors.blue
                ),
                title = {
                    Box {
                            OmniButton(
                                onClick = { boardSelectorExpanded = true },
                                modifier = Modifier.widthIn(max = 108.dp),
                                enabled = !loading && editingTask == null && createTaskRequest == null,
                                variant = OmniButtonVariant.Ghost
                            ) {
                                Text(
                                    "${snapshot?.name ?: projects.firstOrNull { it.root.absolutePath == selectedRoot }?.name ?: "Tasks"}  ▾",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TaskBoardColors.text,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            DropdownMenu(expanded = boardSelectorExpanded, onDismissRequest = { boardSelectorExpanded = false }) {
                                displayedProjects.forEach { project ->
                                    DropdownMenuItem(text = { Text(project.name) }, onClick = {
                                        boardSelectorExpanded = false
                                        if (selectedRoot != project.root.absolutePath) {
                                            selectedRoot = project.root.absolutePath
                                            boardPreferences.edit().putString("selected_board", selectedRoot).apply()
                                            editingTask = null
                                            createTaskRequest = null
                                            showColumns = false
                                            focusedColumn = null
                                            selecting = false
                                            selection = emptySet()
                                            taskQuery = ""
                                            queueMode = false
                                        }
                                    })
                                }
                                DropdownMenuItem(text = { Text("Reorder boards…") }, onClick = {
                                    boardSelectorExpanded = false
                                    showBoardOrder = true
                                })
                                DropdownMenuItem(text = { Text("+ New board") }, onClick = {
                                    boardSelectorExpanded = false
                                    showCreateBoard = true
                                })
                            }
                    }
                },
                actions = {
                    OmniButton(onClick = { reviewMode = true },
                        enabled = storageAccess && editingTask == null && createTaskRequest == null,
                        variant = OmniButtonVariant.Ghost) {
                        Text("Inbox", color = TaskBoardColors.orange)
                    }
                    Box {
                        OmniButton(onClick = { newMenuExpanded = true },
                            enabled = snapshot != null && !loading,
                            variant = OmniButtonVariant.Ghost) {
                            Text("+ New", fontWeight = FontWeight.Bold)
                        }
                        DropdownMenu(expanded = newMenuExpanded, onDismissRequest = { newMenuExpanded = false }) {
                            DropdownMenuItem(text = { Text("New task") }, onClick = {
                                newMenuExpanded = false
                                snapshot?.let { createTaskRequest = CreateTaskRequest(defaultCreateColumn(it)) }
                            })
                            DropdownMenuItem(text = { Text("New epic") }, onClick = {
                                newMenuExpanded = false
                                snapshot?.let { createTaskRequest = CreateTaskRequest(
                                    it.columns.firstOrNull { c -> c.id == "draft" }?.id ?: defaultCreateColumn(it),
                                    kind = "epic") }
                            })
                            DropdownMenuItem(text = { Text("Paste task list") }, onClick = {
                                newMenuExpanded = false
                                taskDumpText = ""
                                taskDumpPriorities = emptySet()
                                showTaskDump = true
                            })
                        }
                    }
                    Box {
                        OmniButton(onClick = { actionsExpanded = true }, enabled = snapshot != null && !loading, variant = OmniButtonVariant.Ghost) {
                            Text("⋮", style = MaterialTheme.typography.titleLarge)
                        }
                        DropdownMenu(expanded = actionsExpanded, onDismissRequest = { actionsExpanded = false }) {
                            DropdownMenuItem(text = { Text("Task Dump") }, onClick = {
                                actionsExpanded = false
                                taskDumpText = ""
                                taskDumpPriorities = emptySet()
                                showTaskDump = true
                            })
                            DropdownMenuItem(text = { Text("AI queue overview") }, onClick = {
                                actionsExpanded = false
                                queueOverviewOpen = true
                            })
                            DropdownMenuItem(text = { Text("Inbox replies (questions and verification)") }, onClick = {
                                actionsExpanded = false
                                snapshot?.let { board ->
                                    queueMode = true
                                    skippedQueueIds = emptySet()
                                    editingTask = visibleTaskQueue(board, queueSnoozes).firstOrNull()
                                    if (editingTask == null) {
                                        queueMode = false
                                        filterMode = "user"
                                    }
                                }
                            })
                            archiveUndo?.let { undo ->
                                DropdownMenuItem(text = { Text("Undo archive ${undo.first}") }, onClick = {
                                    actionsExpanded = false
                                    mutate(action = {
                                        requirePcApplied(phoneWriter.submitRestore(store.root, undo.first, undo.second))
                                    }, onSuccess = { archiveUndo = null })
                                })
                            }
                            DropdownMenuItem(text = { Text("Pending PC edits") }, onClick = {
                                actionsExpanded = false
                                pendingPhoneEditsRevision++
                                showPendingPhoneEdits = true
                            })
                            DropdownMenuItem(text = { Text("Manage columns") }, onClick = {
                                actionsExpanded = false
                                showColumns = true
                            })
                            DropdownMenuItem(text = { Text("Select multiple cards") }, onClick = {
                                actionsExpanded = false
                                selecting = true
                                selection = emptySet()
                            })
                            DropdownMenuItem(text = { Text(if (hideWaiting) "Show waiting tasks" else "Hide dependent tasks") }, onClick = {
                                actionsExpanded = false
                                hideWaiting = !hideWaiting
                                boardPreferences.edit().putBoolean("mobile_hide_waiting", hideWaiting).apply()
                            })
                            DropdownMenuItem(text = { Text("Refresh board") }, onClick = {
                                actionsExpanded = false
                                refresh()
                            })
                        }
                    }
                }
            )
        }
    ) { contentPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
        ) {
            when {
                !storageAccess -> StoragePermissionPanel(
                    path = store.root.absolutePath,
                    onGrant = {
                        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                        } else {
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.parse("package:${context.packageName}")
                            }
                        }
                        storagePermissionLauncher.launch(intent)
                    }
                )

                reviewMode -> Dialog(
                    onDismissRequest = { reviewMode = false; refresh() },
                    properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
                ) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        TaskBoardReviewScreen(onClose = { reviewMode = false; refresh() },
                            phoneWriter = phoneWriter,
                            onOpenTask = { item ->
                                val root = item.project.root.absolutePath
                                pendingInboxTask = root to item.taskId
                                returnToInbox = true
                                reviewMode = false
                                if (selectedRoot == root) refresh()
                                else {
                                    selectedRoot = root
                                    boardPreferences.edit().putString("selected_board", root).apply()
                                }
                            })
                    }
                }

                loading && snapshot == null -> CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center)
                )

                snapshot == null -> Column(
                    modifier = Modifier.fillMaxSize().padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text("Board not available on this phone", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text("The PC board and offline copy are unavailable. Reconnect to OmniHub or select another board above.", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Text(selectedRoot, style = MaterialTheme.typography.labelSmall)
                    OmniButton(onClick = { refresh() }, variant = OmniButtonVariant.Ghost) { Text("Retry discovery") }
                }

                else -> snapshot?.let {
                    Column(Modifier.fillMaxSize().background(TaskBoardColors.background)) {
                        if (!it.liveFromPc) {
                            Text(if (refreshing) "Showing saved tasks - refreshing from PC"
                                else "PC board unavailable - showing offline copy",
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
                                color = TaskBoardColors.amber,
                                style = MaterialTheme.typography.labelSmall)
                        }
                        val filterCounts = remember(it, queueModes) {
                            val todayIds = mobileTodaysWorkIds(it)
                            mobileFilters.associate { (id, _) ->
                                id to it.tasks.count { task -> mobileTaskMatches(task, it, id, queueModes, todayIds) }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().background(TaskBoardColors.surface)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OmniIconButton(onClick = { searchOpen = !searchOpen },
                                modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Filled.Search, contentDescription = "Search tasks",
                                    tint = if (searchOpen || taskQuery.isNotEmpty()) TaskBoardColors.blue
                                    else TaskBoardColors.muted, modifier = Modifier.size(20.dp))
                            }
                            mobileFilters.forEach { (id, label) ->
                                val tint = when (id) {
                                    "focus", "user", "today" -> TaskBoardColors.orange
                                    "priority", "waiting" -> TaskBoardColors.amber
                                    "blocked" -> TaskBoardColors.red
                                    "doing" -> TaskBoardColors.green
                                    "ready" -> TaskBoardColors.blue
                                    "queued" -> TaskBoardColors.teal
                                    "epics" -> TaskBoardColors.purple
                                    else -> TaskBoardColors.muted
                                }
                                FilterChip(
                                    selected = filterMode == id,
                                    onClick = {
                                        filterMode = id
                                        focusedColumn = null
                                        boardPreferences.edit().putString("mobile_filter", id).apply()
                                    },
                                    label = {
                                        Text("$label ${filterCounts[id] ?: 0}",
                                            color = if (filterMode == id) tint else TaskBoardColors.text,
                                            style = MaterialTheme.typography.labelSmall)
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    modifier = Modifier.height(32.dp)
                                )
                            }
                            FilterChip(
                                selected = advancedOpen,
                                onClick = {
                                    advancedOpen = !advancedOpen
                                    boardPreferences.edit().putBoolean("mobile_tools_open", advancedOpen).apply()
                                },
                                label = { Text("Tools", style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.height(32.dp)
                            )
                        }
                        // Queue is a primary TaskBoard control, not a hidden Tools dialog.
                        Row(
                            modifier = Modifier.fillMaxWidth().background(TaskBoardColors.card)
                                .clickable { queueOverviewOpen = true; queueOverviewRefresh++ }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Text("AI queue", color = TaskBoardColors.teal,
                                fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                            Text(if (!queueModesLoaded) "Loading PC queue…" else
                                "${queueModes.count { it.value == "queue" }} queued · " +
                                "${it.columns.count { column -> column.canAutoQueue() && (awaitingColumnSync[column.id] ?: column.autoQueue) }} " +
                                "of ${it.columns.count { column -> column.canAutoQueue() }} columns auto",
                                color = TaskBoardColors.text, style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.weight(1f), maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text("Manage ›", color = TaskBoardColors.blue,
                                style = MaterialTheme.typography.labelSmall)
                        }
                        if (searchOpen || taskQuery.isNotBlank()) {
                            OmniFormField(
                                value = taskQuery, onValueChange = { taskQuery = it },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp),
                                placeholder = { Text("Search ID, title, description, notes…") },
                                singleLine = true, shape = RoundedCornerShape(7.dp),
                                trailingIcon = {
                                    OmniButton(onClick = {
                                        taskQuery = ""
                                        searchOpen = false
                                    },
                                        variant = OmniButtonVariant.Ghost) { Text("Close") }
                                }
                            )
                        }
                        if (advancedOpen) {
                        Row(
                            Modifier.fillMaxWidth().background(TaskBoardColors.surface)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 10.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Box {
                                var sortsOpen by remember { mutableStateOf(false) }
                                OmniButton(onClick = { sortsOpen = true }, variant = OmniButtonVariant.Ghost) {
                                    Text("Sort: " + when (sortMode) {
                                        "newest" -> "Newest"; "oldest" -> "Oldest"
                                        "title" -> "A–Z"; else -> "Priority"
                                    }, style = MaterialTheme.typography.labelMedium)
                                }
                                DropdownMenu(expanded = sortsOpen, onDismissRequest = { sortsOpen = false }) {
                                    listOf("priority" to "Priority", "newest" to "Newest",
                                        "oldest" to "Oldest", "title" to "Title A–Z").forEach { (id, label) ->
                                        DropdownMenuItem(text = { Text(label) }, onClick = {
                                            sortsOpen = false; sortMode = id
                                            boardPreferences.edit().putString("mobile_sort", id).apply()
                                        })
                                    }
                                }
                            }
                            FilterChip(
                                selected = hideWaiting,
                                onClick = {
                                    hideWaiting = !hideWaiting
                                    boardPreferences.edit().putBoolean("mobile_hide_waiting", hideWaiting).apply()
                                },
                                label = { Text("Hide dependent") }, modifier = Modifier.height(32.dp)
                            )
                            OmniButton(onClick = {
                                if (collapsedEpics.isEmpty()) collapsedEpics = it.tasks.filter { task -> task.kind == "epic" }.map { task -> task.id }.toSet()
                                else collapsedEpics = emptySet()
                                boardPreferences.edit().putStringSet("collapsed_epics:$selectedRoot", collapsedEpics).apply()
                            },
                                variant = OmniButtonVariant.Ghost) { Text(if (collapsedEpics.isEmpty()) "Fold epics" else "Expand epics", style = MaterialTheme.typography.labelMedium) }
                            OmniButton(onClick = {
                                selecting = !selecting
                                if (!selecting) selection = emptySet()
                            },
                                variant = OmniButtonVariant.Ghost) { Text(if (selecting) "Cancel select" else "Select", style = MaterialTheme.typography.labelMedium) }
                            OmniButton(onClick = {
                                compactView = !compactView
                                boardPreferences.edit().putBoolean("mobile_list_view", compactView).apply()
                            },
                                variant = OmniButtonVariant.Ghost) { Text(if (compactView) "Board view" else "List view",
                                style = MaterialTheme.typography.labelMedium) }
                            OmniButton(onClick = {
                                showColumnTabs = !showColumnTabs
                                boardPreferences.edit().putBoolean("mobile_column_tabs", showColumnTabs).apply()
                            },
                                variant = OmniButtonVariant.Ghost) { Text(if (showColumnTabs) "Hide columns" else "Columns",
                                style = MaterialTheme.typography.labelMedium) }
                            OmniButton(onClick = { showHiddenColumns = !showHiddenColumns }, variant = OmniButtonVariant.Ghost) {
                                Text(if (showHiddenColumns) "Hide hidden" else "Show hidden",
                                    style = MaterialTheme.typography.labelMedium)
                            }
                            archiveUndo?.let { undo ->
                                OmniButton(onClick = {
                                    mutate(action = {
                                        requirePcApplied(phoneWriter.submitRestore(store.root, undo.first, undo.second))
                                    }, onSuccess = { archiveUndo = null })
                                },
                                    variant = OmniButtonVariant.Ghost) { Text("Undo archive ${undo.first}", style = MaterialTheme.typography.labelMedium) }
                            }
                            OmniButton(onClick = { refresh() }, variant = OmniButtonVariant.Ghost) { Text("Refresh", style = MaterialTheme.typography.labelMedium) }
                        }
                        if (showColumnTabs && filterMode == "all" && !selecting) {
                            Row(Modifier.fillMaxWidth().background(TaskBoardColors.surface)
                                .horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 1.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                FilterChip(selected = focusedColumn == null, onClick = { focusedColumn = null },
                                    label = { Text("All columns") }, modifier = Modifier.height(30.dp))
                                it.columns.filter { column -> showHiddenColumns || !column.hidden }.forEach { column ->
                                    FilterChip(selected = focusedColumn == column.id,
                                        onClick = { focusedColumn = if (focusedColumn == column.id) null else column.id },
                                        label = { Text(column.name) }, modifier = Modifier.height(30.dp))
                                }
                            }
                        }
                        }
                        if (selecting) {
                            Row(Modifier.fillMaxWidth().background(TaskBoardColors.card)
                                .horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("${selection.size} selected", fontWeight = FontWeight.Bold, color = TaskBoardColors.text)
                                OmniButton(onClick = {
                                    selection = it.tasks.filter { task ->
                                        task.kind != "epic" && mobileTaskMatches(task, it, filterMode) &&
                                            (focusedColumn == null || it.displayColumn(task) == focusedColumn)
                                    }.map { task -> task.id }.toSet()
                                },
                                    variant = OmniButtonVariant.Ghost) { Text("All") }
                                OmniButton(onClick = { selection = emptySet() }, variant = OmniButtonVariant.Ghost) { Text("None") }
                                OmniButton(onClick = { showBatchActions = true }, enabled = selection.isNotEmpty(), variant = OmniButtonVariant.Ghost) {
                                    Text("Actions…", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            TaskBoardColumns(
                                snapshot = it,
                                query = taskQuery,
                                attentionOnly = attentionOnly,
                                filterMode = filterMode,
                                compactView = compactView,
                                sortMode = sortMode,
                                queueModes = queueModes,
                                onQueueToggle = { task -> toggleTaskQueue(task) },
                                onColumnQueueToggle = { column -> toggleColumnQueue(column, it) },
                                queueBusy = loading,
                                awaitingColumnSync = awaitingColumnSync,
                                hideWaiting = hideWaiting,
                                focusedColumn = focusedColumn,
                                showHiddenColumns = showHiddenColumns,
                                collapsedEpics = collapsedEpics,
                                selection = selection,
                                selecting = selecting,
                                changedTaskIds = changedTaskIds,
                                predictedCreates = predictedCreates,
                                onSelect = { task ->
                                    selection = if (task.id in selection) selection - task.id
                                        else selection + task.id
                                },
                                onStartSelection = { task ->
                                    selecting = true
                                    selection = selection + task.id
                                },
                                onToggleEpic = { epic ->
                                    collapsedEpics = if (epic.id in collapsedEpics) collapsedEpics - epic.id
                                        else collapsedEpics + epic.id
                                    boardPreferences.edit().putStringSet(
                                        "collapsed_epics:$selectedRoot", collapsedEpics).apply()
                                },
                                onTaskClick = { task ->
                                    changedTaskIds = changedTaskIds - task.id
                                    editingTask = task
                                },
                                onTaskChange = { task, draft ->
                                    mutate(action = {
                                        val result = phoneWriter.submitUpdate(store.root, task, draft)
                                        requirePcApplied(result)
                                   })
                                },
                                onTaskArchive = { task -> archiveConfirmation = task },
                                onCreateChild = { epic ->
                                    createTaskRequest = CreateTaskRequest(defaultCreateColumn(it), epic.id, epic.category)
                                },
                                onAddTask = { column ->
                                    createTaskRequest = CreateTaskRequest(column)
                                }
                            )
                        }
                    }
                }
            }

            if (loading && snapshot != null) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                )
            }

            if (error == null) syncNotice?.let { message ->
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
                    color = TaskBoardColors.card,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(message, modifier = Modifier.padding(12.dp),
                        color = TaskBoardColors.text, style = MaterialTheme.typography.bodySmall)
                }
            }

            error?.let { message ->
                OmniPanel(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = message,
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        OmniButton(onClick = { error = null }, variant = OmniButtonVariant.Ghost) {
                            Text("Dismiss")
                        }
                    }
                }
            }
        }
    }

    if (showPendingPhoneEdits) {
        val privateDrafts = remember(pendingPhoneEditsRevision) { offlineDrafts.all() }
        PendingPhoneTaskEditsDialog(
            drafts = privateDrafts,
            busy = loading,
            onRetryExact = { operationId ->
                scope.launch {
                    loading = true
                    error = null
                    try {
                        val result = withContext(Dispatchers.IO) { phoneWriter.sendSaved(operationId) }
                        if (result.status == "queued") syncNotice = "Saved on phone; syncing automatically"
                        else if (result.status != "applied") error = result.details ?: "PC operation needs review"
                        refresh()
                    } catch (failure: Exception) {
                        if (failure is TaskBoardQueuedException)
                            syncNotice = "Saved on phone; syncing automatically"
                        else error = failure.message ?: failure.toString()
                    } finally {
                        pendingPhoneEditsRevision++
                        loading = false
                    }
                }
            },
            onClose = { showPendingPhoneEdits = false }
        )
    }

    snapshot?.let { board ->
        createTaskRequest?.let { request ->
            TaskEditorDialog(
                original = null,
                initialColumn = request.column,
                initialParent = request.parent,
                initialCategory = request.category,
                initialKind = request.kind,
                snapshot = board,
                busy = loading,
                seedDraft = request.seedDraft,
                onDismiss = { createTaskRequest = null },
                onSave = { draft, attachments ->
                    // The board renders the submitted card *before* upload, PC ACK or Syncthing.
                    // Its operation ID will match the durable journal entry exactly.
                    val operationId = java.util.UUID.randomUUID().toString()
                    creatingLocally = creatingLocally + OptimisticTaskCreate(
                        operationId, draft, "Preparing on phone…")
                    createTaskRequest = null
                    mutate(
                        action = {
                            val references = TaskBoardAttachmentStore.copyPickedFiles(
                                context.contentResolver, store.root, attachments)
                            val result = phoneWriter.submitCreate(store.root, board.boardRevision,
                                TaskBoardAttachmentStore.withReferences(draft, references), operationId, board.sourceText)
                            requirePcApplied(result)
                        },
                        onSuccess = {
                            creatingLocally = creatingLocally.filterNot { it.operationId == operationId }
                        },
                        onFailure = {
                            // A genuine local persistence failure must not lose the typed task.
                            // If already journaled, its preview owns reconciliation instead.
                            if (offlineDrafts.all().none { it.operationId == operationId })
                                createTaskRequest = request.copy(seedDraft = draft)
                            creatingLocally = creatingLocally.filterNot { it.operationId == operationId }
                        }
                    )
                }
            )
        }

        editingTask?.let { task ->
            TaskEditorDialog(
                original = task,
                initialColumn = task.column,
                initialParent = task.parent,
                initialCategory = task.category,
                initialKind = task.kind,
                snapshot = board,
                busy = loading,
                onDismiss = { editingTask = null; queueMode = false; if (returnToInbox) { returnToInbox = false; reviewMode = true } },
                inQueue = queueMode,
                onSkip = {
                    skippedQueueIds = skippedQueueIds + task.id
                    editingTask = visibleTaskQueue(board, queueSnoozes)
                        .firstOrNull { it.id !in skippedQueueIds }
                    if (editingTask == null) queueMode = false
                },
                onSnooze = {
                    val next = queueSnoozes + (task.id to (System.currentTimeMillis() + 86_400_000L))
                    queueSnoozes = next
                    saveTaskQueueSnoozes(boardPreferences, selectedRoot, next)
                    skippedQueueIds = skippedQueueIds + task.id
                    editingTask = visibleTaskQueue(board, queueSnoozes)
                        .firstOrNull { it.id !in skippedQueueIds }
                    if (editingTask == null) queueMode = false
                },
                onSave = { draft, attachments ->
                    mutate(
                        action = {
                            val references = TaskBoardAttachmentStore.copyPickedFiles(
                                context.contentResolver, store.root, attachments)
                            val result = phoneWriter.submitUpdate(store.root, task,
                                TaskBoardAttachmentStore.withReferences(draft, references))
                            requirePcApplied(result)
                        },
                        onSuccess = {
                            if (queueMode) {
                                skippedQueueIds = skippedQueueIds + task.id
                                editingTask = snapshot?.let { visibleTaskQueue(it, queueSnoozes)
                                    .firstOrNull { next -> next.id !in skippedQueueIds } }
                                if (editingTask == null) queueMode = false
                            } else {
                                editingTask = null
                                if (returnToInbox) { returnToInbox = false; reviewMode = true }
                            }
                        }
                    )
                },
                onCreateSubtask = if (task.kind == "epic") {{
                    createTaskRequest = CreateTaskRequest(
                        column = defaultCreateColumn(board),
                        parent = task.id,
                        category = task.category
                    )
                    editingTask = null
                }} else null,
                onArchive = if (task.kind != "epic" || board.epicChildren(task).isEmpty()) {{
                    editingTask = null
                    archiveConfirmation = task
                }} else null,
                onAgentControls = { agentControlsTask = task },
                onOpenT3 = { intent ->
                    scope.launch {
                        loading = true
                        error = null
                        try {
                            val response = withContext(Dispatchers.IO) {
                                phoneWriter.openTaskSession(store.root, task, intent)
                            }
                            if (response.sessionId != null && response.status in
                                    setOf("opened", "created", "prompt_unknown")) {
                                // Reuse the existing phone AI conversation route.
                                onOpenAgentSession(response.sessionId)
                            } else {
                                syncNotice = "T3: ${response.details}. Check the PC session before retrying."
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            // An uncertain T3 receipt must not trigger another spawn automatically.
                            error = "T3 request: ${failure.message}. Check the PC session before retrying."
                        } finally {
                            loading = false
                        }
                    }
                }
            )
        }

        agentControlsTask?.let { selected ->
            TaskBoardAgentSheet(task = selected, root = store.root, phone = phoneWriter,
                signalR = signalR, onOpenAgent = onOpenAgentSession,
                onDismiss = { agentControlsTask = null })
        }

        if (queueOverviewOpen) {
            val intents = queueOverview.orEmpty()
            val queued = intents.filterValues { it.mode == "queue" }
                .entries.sortedWith(compareBy({ when (it.value.state) {
                    "working" -> 0; "starting" -> 1; "reserved" -> 2; else -> 3
                } }, { it.key }))
            val backlog = board.tasks.filter { board.canQueue(it) &&
                intents[it.id]?.mode == "backlog" }.sortedWith(mobileTaskSort("priority"))
            AlertDialog(
                onDismissRequest = { if (!loading) queueOverviewOpen = false },
                title = { Text("AI queue · ${board.name}") },
                text = {
                    Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text("${queued.size} queued · ${queued.count { it.value.state == "working" }} working · " +
                            "${queued.count { it.value.state == "starting" || it.value.state == "reserved" }} starting",
                            style = MaterialTheme.typography.bodyMedium)
                        queueOverviewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (queueOverview == null && queueOverviewError == null)
                            CircularProgressIndicator(Modifier.size(22.dp))

                        Text("COLUMN AUTO-QUEUE", color = TaskBoardColors.muted,
                            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                        Text("Controls new and currently eligible tasks in each AI-ready column.",
                            style = MaterialTheme.typography.labelSmall)
                        board.columns.filter { it.canAutoQueue() }.sortedBy { it.order }.forEach { column ->
                            val eligible = board.tasks.filter { it.column == column.id && board.canQueue(it) }
                            val count = eligible.count { intents[it.id]?.mode == "queue" }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(column.name, color = TaskBoardColors.text,
                                        style = MaterialTheme.typography.bodyMedium)
                                    Text("$count/${eligible.size} eligible queued" +
                                        (if (column.id in awaitingColumnSync) " · syncing to phone" else "") +
                                        (if (column.snoozedNow()) " · snoozed" else ""),
                                        color = TaskBoardColors.muted,
                                        style = MaterialTheme.typography.labelSmall)
                                }
                                OmniButton(onClick = { toggleColumnQueue(column, board) },
                                    enabled = !loading && column.id !in awaitingColumnSync) {
                                    val shown = awaitingColumnSync[column.id] ?: column.autoQueue
                                    Text(if (shown) "Auto ON" else "Auto OFF",
                                        color = if (shown) TaskBoardColors.teal else TaskBoardColors.muted)
                                }
                            }
                        }
                        HorizontalDivider()
                        Text("QUEUED TASKS", color = TaskBoardColors.muted,
                            fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                        queued.take(40).forEach { (id, intent) ->
                            val task = board.taskById(id)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                OmniButton(onClick = {
                                    task?.let { editingTask = it }
                                    queueOverviewOpen = false
                                }, modifier = Modifier.weight(1f),
                                    variant = OmniButtonVariant.Ghost) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text("$id · ${task?.title ?: intent.state ?: "queued"}",
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text(intent.state ?: "queued", color = TaskBoardColors.teal,
                                            style = MaterialTheme.typography.labelSmall)
                                        intent.error?.let { Text(it, color = TaskBoardColors.amber,
                                            style = MaterialTheme.typography.labelSmall) }
                                    }
                                }
                                if (task != null && board.canQueue(task)) OmniButton(
                                    onClick = { toggleTaskQueue(task) }, enabled = !loading,
                                    variant = OmniButtonVariant.Ghost) {
                                    Text("Unqueue")
                                }
                            }
                        }
                        if (queued.size > 40) Text("Showing first 40 queued tasks.",
                            style = MaterialTheme.typography.labelSmall)
                        if (queued.isEmpty() && queueOverview != null)
                            Text("No tasks queued.", style = MaterialTheme.typography.bodySmall)
                        if (backlog.isNotEmpty()) {
                            HorizontalDivider()
                            Text("AVAILABLE TO QUEUE", color = TaskBoardColors.muted,
                                fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall)
                            backlog.take(30).forEach { task ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${task.id} · ${task.title}", modifier = Modifier.weight(1f),
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall)
                                    OmniButton(onClick = { toggleTaskQueue(task) }, enabled = !loading, variant = OmniButtonVariant.Ghost) {
                                        Text("Queue")
                                    }
                                }
                            }
                            if (backlog.size > 30)
                                Text("Showing 30. Filter AI ready on the board for more.",
                                    style = MaterialTheme.typography.labelSmall)
                        }
                        Text("Queue states come from the PC. Dispatch and capacity are managed by T3.",
                            style = MaterialTheme.typography.labelSmall)
                    }
                },
                confirmButton = {
                    OmniButton(onClick = { queueOverviewOpen = false }, enabled = !loading, variant = OmniButtonVariant.Primary) { Text("Close") }
                },
                dismissButton = {
                    Row {
                        OmniButton(onClick = {
                            queueOverviewOpen = false
                            showColumns = true
                        }, enabled = !loading,
                            variant = OmniButtonVariant.Ghost) { Text("Columns") }
                        OmniButton(onClick = { queueOverviewRefresh++ }, enabled = !loading, variant = OmniButtonVariant.Ghost) {
                            Text("Refresh")
                        }
                    }
                }
            )
        }

        if (showColumns) {
            ColumnManagerDialog(
                snapshot = board,
                busy = loading,
                onDismiss = { showColumns = false },
                onAdd = { showAddColumn = true },
                onRename = { renameColumn = it },
                onToggleHidden = { column ->
                    val changed = board.columns.map {
                        if (it.id == column.id) it.copy(hidden = !it.hidden) else it
                    }
                    mutate(action = { saveColumnsViaPc(changed, board.boardRevision) })
                },
                onToggleSnooze = { column, hours ->
                    val next = if (hours <= 0) null
                        else java.time.Instant.now().plusSeconds(hours.toLong() * 3600L).toString()
                    val changed = board.columns.map {
                        if (it.id == column.id) it.copy(snoozedUntil = next) else it
                    }
                    mutate(action = { saveColumnsViaPc(changed, board.boardRevision) })
                },
                onToggleQueue = { column -> toggleColumnQueue(column, board) },
                awaitingColumnSync = awaitingColumnSync,
                onToggleAiReady = { column ->
                    val changed = board.columns.map {
                        if (it.id == column.id) it.copy(
                            aiReady = !it.aiReady && !it.advisory,
                            advisory = it.aiReady
                        ) else it
                    }
                    mutate(action = { saveColumnsViaPc(changed, board.boardRevision) })
                },
                onMove = { column, delta ->
                    val changed = moveColumn(board.columns, column.id, delta)
                    mutate(action = { saveColumnsViaPc(changed, board.boardRevision) })
                },
                onDelete = { deleteColumn = it }
            )
        }

        if (showAddColumn) {
            TextEntryDialog(
                title = "New column",
                label = "Column name",
                initialValue = "",
                confirmText = "Create",
                busy = loading,
                onDismiss = { showAddColumn = false },
                onConfirm = { name ->
                    mutate(
                        action = {
                            val trimmed = name.trim()
                            require(trimmed.isNotEmpty()) { "Column name cannot be empty" }
                            val base = trimmed.lowercase(java.util.Locale.US)
                                .replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "column" }
                            var newId = base
                            var suffix = 2
                            while (board.columns.any { it.id == newId }) newId = "$base-${suffix++}"
                            val palette = listOf("#718f78", "#7388a8", "#8e7da8", "#a48669",
                                "#6f8679", "#8c7d72", "#6f8b91", "#927b86")
                            val used = board.columns.map { it.color }.toSet()
                            val color = palette.firstOrNull { it !in used } ?: palette.first()
                            saveColumnsViaPc(board.columns + TaskBoardColumn(
                                id = newId, name = trimmed, order = board.columns.size,
                                terminal = false, hidden = false, aiReady = false, color = color),
                                board.boardRevision)
                        },
                        onSuccess = { showAddColumn = false }
                    )
                }
            )
        }

        renameColumn?.let { column ->
            TextEntryDialog(
                title = "Rename column",
                label = "Column name",
                initialValue = column.name,
                confirmText = "Rename",
                busy = loading,
                onDismiss = { renameColumn = null },
                onConfirm = { name ->
                    val changed = board.columns.map {
                        if (it.id == column.id) it.copy(name = name.trim()) else it
                    }
                    mutate(
                        action = { saveColumnsViaPc(changed, board.boardRevision) },
                        onSuccess = { renameColumn = null }
                    )
                }
            )
        }

        deleteColumn?.let { column ->
            DeleteColumnDialog(
                column = column,
                snapshot = board,
                busy = loading,
                onDismiss = { deleteColumn = null },
                onDelete = { destination ->
                    mutate(
                        action = {
                            val remaining = board.columns.filterNot { it.id == column.id }
                            require(remaining.isNotEmpty()) { "Board needs at least one column" }
                            val occupied = board.tasks.filter { it.column == column.id }
                            if (occupied.isNotEmpty()) {
                                val target = destination ?: error("Select destination for active tasks")
                                require(remaining.any { it.id == target }) { "Unknown destination column" }
                                for (task in occupied) {
                                    val moved = phoneWriter.submitUpdate(store.root, task,
                                        task.toDraft().copy(column = target))
                                    requirePcApplied(moved)
                                }
                            }
                            saveColumnsViaPc(remaining.mapIndexed { index, item ->
                                item.copy(order = index)
                            }, board.boardRevision)
                        },
                        onSuccess = { deleteColumn = null }
                    )
                }
            )
        }
    }

    if (showBatchActions && selection.isNotEmpty()) {
        val board = snapshot
        AlertDialog(
            onDismissRequest = { showBatchActions = false },
            title = { Text("Batch actions · ${selection.size} cards") },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text("PC writes are sent per card. Conflicts stop the batch.",
                        style = MaterialTheme.typography.bodySmall)
                    OmniButton(onClick = { applyBatch("priority") }, variant = OmniButtonVariant.Ghost) { Text("Mark priority") }
                    OmniButton(onClick = { applyBatch("unpriority") }, variant = OmniButtonVariant.Ghost) { Text("Remove priority") }
                    if (board?.tasks?.filter { it.id in selection }?.all {
                        it.column == "ai-ready" && it.claimedBy == null && it.completed == null &&
                            it.kind == "task" && board.waitingFor(it).isEmpty()
                    } == true) {
                        OmniButton(onClick = { applyBatch("queue") }, variant = OmniButtonVariant.Ghost) { Text("Queue selected for AI") }
                        OmniButton(onClick = { applyBatch("backlog") }, variant = OmniButtonVariant.Ghost) { Text("Move selected to Backlog") }
                    }
                    Text("Move selected to", fontWeight = FontWeight.Bold)
                    board?.columns?.filter { !it.hidden }?.forEach { column ->
                        OmniButton(onClick = { applyBatch("move", column.id) }, variant = OmniButtonVariant.Ghost) {
                            Text(column.name)
                        }
                    }
                    OmniButton(onClick = {
                        showBatchActions = false
                        batchArchiveConfirm = true
                    },
                        variant = OmniButtonVariant.Ghost) { Text("Archive selected…", color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { OmniButton(onClick = { showBatchActions = false }, variant = OmniButtonVariant.Primary) { Text("Close") } }
        )
    }
    if (batchArchiveConfirm) {
        AlertDialog(
            onDismissRequest = { batchArchiveConfirm = false },
            title = { Text("Archive ${selection.size} cards?") },
            text = { Text("Move these cards to the PC Archive?") },
            confirmButton = {
                OmniButton(onClick = { applyBatch("archive") }, variant = OmniButtonVariant.Primary) {
                    Text("Archive", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                OmniButton(onClick = { batchArchiveConfirm = false }, variant = OmniButtonVariant.Ghost) { Text("Cancel") }
            }
        )
    }

    archiveConfirmation?.let { task ->
        AlertDialog(
            onDismissRequest = { archiveConfirmation = null },
            title = { Text("Archive ${task.id}?") },
            text = { Text("Move this card to Archive? A confirmed PC archive can be undone on the phone.") },
            confirmButton = {
                OmniButton(onClick = {
                    archiveConfirmation = null
                    var confirmedRevision: String? = null
                    mutate(action = {
                        val result = phoneWriter.submitArchive(store.root, task)
                        if (result.status == "applied") confirmedRevision = result.revision
                        requirePcApplied(result)
                    }, onSuccess = {
                        confirmedRevision?.let { archiveUndo = task.id to it }
                    })
                },
                    variant = OmniButtonVariant.Primary) { Text("Archive") }
            },
            dismissButton = {
                OmniButton(onClick = { archiveConfirmation = null }, variant = OmniButtonVariant.Ghost) { Text("Cancel") }
            }
        )
    }

    if (showTaskDump) {
        TaskDumpDialog(
            text = taskDumpText,
            priorityLines = taskDumpPriorities,
            busy = loading,
            onTextChange = { taskDumpText = it },
            onPriorityChange = { index ->
                taskDumpPriorities = if (index in taskDumpPriorities) taskDumpPriorities - index
                    else taskDumpPriorities + index
            },
            onDismiss = { showTaskDump = false },
            onGenerate = { generateDump() }
        )
    }

    if (showBoardOrder) {
        AlertDialog(
            onDismissRequest = { showBoardOrder = false },
            title = { Text("Board order on this phone") },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                    displayedProjects.forEachIndexed { index, project ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(project.name, Modifier.weight(1f), maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            OmniButton(onClick = {
                                val paths = displayedProjects.map { it.root.absolutePath }.toMutableList()
                                java.util.Collections.swap(paths, index, index - 1)
                                setProjectOrder(paths)
                            }, enabled = index > 0,
                                variant = OmniButtonVariant.Ghost) { Text("↑") }
                            OmniButton(onClick = {
                                val paths = displayedProjects.map { it.root.absolutePath }.toMutableList()
                                java.util.Collections.swap(paths, index, index + 1)
                                setProjectOrder(paths)
                            }, enabled = index < displayedProjects.lastIndex,
                                variant = OmniButtonVariant.Ghost) { Text("↓") }
                        }
                    }
                }
            },
            confirmButton = { OmniButton(onClick = { showBoardOrder = false }, variant = OmniButtonVariant.Primary) { Text("Done") } }
        )
    }

    if (showCreateBoard) {
        TextEntryDialog(
            title = "New TaskBoard",
            label = "Board name (new synced project folder)",
            initialValue = "",
            confirmText = "Create board",
            busy = loading,
            onDismiss = { showCreateBoard = false },
            onConfirm = { name ->
                scope.launch {
                    loading = true
                    error = null
                    runCatching {
                        withContext(Dispatchers.IO) { phoneWriter.submitNewBoard(name) }
                    }.onSuccess { receipt ->
                        if (receipt.status == "applied") {
                            showCreateBoard = false
                            error = "Project created on PC. Sync SharedWithPc/Obsidian/jjj to this phone, then Refresh board before selecting it."
                        } else if (receipt.status == "queued") {
                            syncNotice = "Saved on phone; project will sync automatically"
                            showCreateBoard = false
                        } else {
                            error = receipt.details ?: "PC board creation needs review"
                        }
                        pendingPhoneEditsRevision++
                    }.onFailure { failure ->
                        error = failure.message ?: failure.toString()
                        pendingPhoneEditsRevision++
                    }
                    loading = false
                }
            }
        )
    }
}

@Composable
private fun TaskDumpDialog(
    text: String,
    priorityLines: Set<Int>,
    busy: Boolean,
    onTextChange: (String) -> Unit,
    onPriorityChange: (Int) -> Unit,
    onDismiss: () -> Unit,
    onGenerate: () -> Unit
) {
    val rows = text.lines().withIndex().filter { it.value.isNotBlank() }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Task Dump") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("One task per line. Mark Priority for urgent items.",
                    style = MaterialTheme.typography.bodySmall)
                OmniFormField(
                    value = text,
                    onValueChange = onTextChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Paste or type tasks") },
                    minLines = 6,
                    maxLines = 12
                )
                Text("${rows.size} tasks · ${rows.count { it.index in priorityLines }} priority",
                    style = MaterialTheme.typography.labelMedium)
                rows.forEach { row ->
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Checkbox(checked = row.index in priorityLines, onCheckedChange = {
                            onPriorityChange(row.index)
                        }, enabled = !busy)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(row.value.trim(), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            OmniButton(onClick = onGenerate, enabled = !busy && rows.isNotEmpty(), variant = OmniButtonVariant.Primary) {
                Text(if (busy) "Generating…" else "Generate")
            }
        },
        dismissButton = { OmniButton(onClick = onDismiss, enabled = !busy, variant = OmniButtonVariant.Ghost) { Text("Cancel") } }
    )
}

@Composable
private fun StoragePermissionPanel(
    path: String,
    onGrant: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "TaskBoard reads and writes the phone's local SharedWithPc folder.",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(Modifier.height(12.dp))
        Text(
            path,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
        OmniButton(onClick = onGrant) {
            Text("Grant all files access")
        }
    }
}

@Composable
private fun TaskBoardColumns(
    snapshot: TaskBoardSnapshot,
    query: String,
    attentionOnly: Boolean,
    filterMode: String,
    compactView: Boolean,
    sortMode: String,
    queueModes: Map<String, String>,
    onQueueToggle: (TaskBoardTask) -> Unit,
    onColumnQueueToggle: (TaskBoardColumn) -> Unit,
    queueBusy: Boolean,
    awaitingColumnSync: Map<String, Boolean>,
    hideWaiting: Boolean,
    focusedColumn: String?,
    showHiddenColumns: Boolean,
    collapsedEpics: Set<String>,
    selection: Set<String>,
    selecting: Boolean,
    changedTaskIds: Set<String>,
    predictedCreates: List<OptimisticTaskCreate>,
    onSelect: (TaskBoardTask) -> Unit,
    onStartSelection: (TaskBoardTask) -> Unit,
    onToggleEpic: (TaskBoardTask) -> Unit,
    onTaskClick: (TaskBoardTask) -> Unit,
    onTaskChange: (TaskBoardTask, TaskBoardTaskDraft) -> Unit,
    onTaskArchive: (TaskBoardTask) -> Unit,
    onCreateChild: (TaskBoardTask) -> Unit,
    onAddTask: (String) -> Unit
) {
    val filterText = query.trim()
    val todayIds = remember(snapshot, filterMode) {
        if (filterMode == "today") mobileTodaysWorkIds(snapshot) else emptySet()
    }
    val filteredTasks = snapshot.tasks.filter { task ->
        val matchMode = mobileTaskMatches(task, snapshot, filterMode, queueModes, todayIds)
        val folded = filterText.isBlank() && task.parent in collapsedEpics && filterMode == "all"
        matchMode && !folded &&
            (!hideWaiting || filterMode == "waiting" || filterMode == "blocked" ||
                snapshot.waitingFor(task).isEmpty() || task.kind == "epic") &&
            (focusedColumn == null || snapshot.displayColumn(task) == focusedColumn) &&
            (!attentionOnly || task.attention.isNotEmpty()) && (filterText.isBlank() ||
            listOf(task.id, task.title, task.description, task.category.orEmpty(), task.parent.orEmpty(),
                task.aiNotes, task.userNotes, task.claimedBy.orEmpty(), task.kind)
                .any { it.contains(filterText, ignoreCase = true) })
    }
    val tasksByColumn = filteredTasks.groupBy { snapshot.displayColumn(it) }
    val createsByColumn = predictedCreates.filter { create ->
        val draft = create.draft
        val folded = query.isBlank() && draft.parent in collapsedEpics && filterMode == "all"
        val waiting = draft.dependsOn.any { id ->
            id !in snapshot.archivedIds && snapshot.taskById(id)?.let { task ->
                task.completed == null && snapshot.columns.none { it.id == task.column && it.terminal }
            } != false
        }
        pendingCreateMatches(create, snapshot, filterMode) && !folded &&
            (!hideWaiting || filterMode == "waiting" || filterMode == "blocked" || !waiting) &&
            (focusedColumn == null || draft.column == focusedColumn) &&
            (!attentionOnly || draft.attention.isNotEmpty()) &&
            (query.isBlank() || listOfNotNull(create.taskId, draft.title, draft.description,
                draft.category, draft.parent, draft.kind).any {
                it.contains(query.trim(), ignoreCase = true)
            })
    }.groupBy { it.draft.column }
    val visibleColumns = snapshot.columns.filter { if (filterMode == "user")
        tasksByColumn[it.id]?.isNotEmpty() == true || createsByColumn[it.id]?.isNotEmpty() == true
        else showHiddenColumns ||
        (!it.hidden && !it.snoozedNow()) }
        .filter { focusedColumn == null || it.id == focusedColumn }
        // Keep configured columns visible even when filtering leaves them empty.

    var foldedColumns by remember(snapshot.root.absolutePath) {
        mutableStateOf(setOf("draft", "blocked", "done"))
    }
    Column(modifier = Modifier.fillMaxSize()) {
        if (snapshot.warnings.isNotEmpty()) {
            Text(
                text = snapshot.warnings.joinToString(" • "),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        if (visibleColumns.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (query.isNotBlank() || attentionOnly || filterMode != "all")
                    "No matching tasks." else "No visible columns. Tools → Show hidden, or Manage columns.")
            }
            return
        }

        if (compactView) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 7.dp, vertical = 3.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                visibleColumns.forEach { column ->
                    val columnTasks = mobileOrderedTasks(tasksByColumn[column.id].orEmpty(), sortMode, column.terminal)
                    val columnCreates = createsByColumn[column.id].orEmpty().asReversed()
                    item(key = "heading-${column.id}") {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(top = 7.dp, bottom = 2.dp)
                                .background(TaskBoardColors.surface, RoundedCornerShape(6.dp))
                                .border(1.dp, parseColumnColor(column.color).copy(alpha = .38f), RoundedCornerShape(6.dp))
                                .clickable {
                                    foldedColumns = if (column.id in foldedColumns)
                                        foldedColumns - column.id else foldedColumns + column.id
                                }
                                .padding(start = 8.dp, end = 3.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(8.dp).background(parseColumnColor(column.color), CircleShape))
                            Spacer(Modifier.width(6.dp))
                            Text(if (column.id in foldedColumns) "▸" else "▾",
                                color = TaskBoardColors.muted, style = MaterialTheme.typography.labelSmall)
                            Spacer(Modifier.width(4.dp))
                            Text(column.name, style = MaterialTheme.typography.titleSmall,
                                color = TaskBoardColors.text, fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f))
                            if (column.hidden) Text("HIDDEN", color = TaskBoardColors.muted,
                                style = MaterialTheme.typography.labelSmall)
                            if (column.snoozedNow()) Text("SNOOZED", color = TaskBoardColors.amber,
                                style = MaterialTheme.typography.labelSmall)
                            TaskBoardBadge("${columnTasks.size + columnCreates.size}", parseColumnColor(column.color),
                                TaskBoardColors.card)
                            if (column.canAutoQueue()) OmniButton(
                                onClick = { onColumnQueueToggle(column) },
                                enabled = !queueBusy && column.id !in awaitingColumnSync,
                                variant = OmniButtonVariant.Ghost) {
                                val shown = awaitingColumnSync[column.id] ?: column.autoQueue
                                Text(if (shown) "Auto ON" else "Auto OFF",
                                    color = if (shown) TaskBoardColors.teal else TaskBoardColors.muted,
                                    style = MaterialTheme.typography.labelSmall)
                            }
                            OmniButton(onClick = { onAddTask(column.id) }, variant = OmniButtonVariant.Ghost) {
                                Text("+", style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                    if (column.id !in foldedColumns || filterMode == "user") {
                        items(columnCreates, key = { "create-${it.operationId}" }) { create ->
                            PendingCreateCard(create, column)
                        }
                        itemsIndexed(columnTasks, key = { _, task -> "${column.id}-${task.id}" }) { index, task ->
                            val epic = task.parent?.let { id -> snapshot.taskById(id)?.takeIf { it.kind == "epic" } }
                            if (epic != null && snapshot.displayColumn(epic) != column.id &&
                                columnTasks.getOrNull(index - 1)?.parent != epic.id) {
                                EpicProxy(epic, onTaskClick)
                            }
                            TaskCard(task, snapshot, onTaskClick, onTaskChange, onTaskArchive, onCreateChild,
                                selecting, task.id in selection, onSelect, onStartSelection,
                                task.id in collapsedEpics, onToggleEpic,
                                queueModes[task.id], onQueueToggle, task.id in changedTaskIds)
                        }
                    }
                }
            }
        } else {
            LazyRow(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(visibleColumns, key = { it.id }) { column ->
                    TaskColumn(
                        column = column,
                        tasks = tasksByColumn[column.id].orEmpty(),
                        pendingCreates = createsByColumn[column.id].orEmpty().asReversed(),
                        snapshot = snapshot,
                        onTaskClick = onTaskClick,
                        onTaskChange = onTaskChange,
                        onTaskArchive = onTaskArchive,
                        onCreateChild = onCreateChild,
                        onAddTask = { onAddTask(column.id) },
                        sortMode = sortMode,
                        queueModes = queueModes,
                        onQueueToggle = onQueueToggle,
                        onColumnQueueToggle = onColumnQueueToggle,
                        queueBusy = queueBusy,
                        awaitingColumnSync = awaitingColumnSync,
                        collapsedEpics = collapsedEpics,
                        selection = selection,
                        selecting = selecting,
                        changedTaskIds = changedTaskIds,
                        onSelect = onSelect,
                        onStartSelection = onStartSelection,
                        onToggleEpic = onToggleEpic
                    )
                }
            }
        }
    }
}

/** Placeholder occupies the actual target column immediately; it is not an editable
 * TaskBoardTask until the PC-authored Markdown arrives on the phone. */
@Composable
private fun PendingCreateCard(create: OptimisticTaskCreate, column: TaskBoardColumn) {
    var expanded by remember(create.operationId) { mutableStateOf(false) }
    val confirmed = create.status.startsWith("Created on PC")
    val accent = if (confirmed) parseColumnColor(column.color) else TaskBoardColors.amber
    OmniPanel(
        modifier = Modifier.fillMaxWidth()
            .border(1.dp, accent.copy(alpha = .6f), RoundedCornerShape(7.dp))
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(7.dp),
        colors = CardDefaults.cardColors(containerColor = TaskBoardColors.card)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().drawBehind {
                drawRect(accent, size = Size(4.dp.toPx(), size.height))
            }.padding(start = 12.dp, end = 9.dp, top = 7.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(create.taskId ?: "NEW", style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold, color = accent)
                Spacer(Modifier.weight(1f))
                Text(if (confirmed) "Syncing" else "Pending",
                    style = MaterialTheme.typography.labelSmall, color = accent)
            }
            Text(create.draft.title, fontWeight = FontWeight.SemiBold,
                color = TaskBoardColors.text, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(create.status, color = TaskBoardColors.muted,
                style = MaterialTheme.typography.labelSmall)
            if (expanded) {
                if (create.draft.description.isNotBlank())
                    Text(create.draft.description.trim().take(500),
                        color = TaskBoardColors.muted, style = MaterialTheme.typography.bodySmall)
                Text("Editing available after the task file reaches this phone.",
                    color = TaskBoardColors.muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun TaskColumn(
    column: TaskBoardColumn,
    tasks: List<TaskBoardTask>,
    pendingCreates: List<OptimisticTaskCreate>,
    snapshot: TaskBoardSnapshot,
    onTaskClick: (TaskBoardTask) -> Unit,
    onTaskChange: (TaskBoardTask, TaskBoardTaskDraft) -> Unit,
    onTaskArchive: (TaskBoardTask) -> Unit,
    onCreateChild: (TaskBoardTask) -> Unit,
    onAddTask: () -> Unit,
    sortMode: String,
    queueModes: Map<String, String>,
    onQueueToggle: (TaskBoardTask) -> Unit,
    onColumnQueueToggle: (TaskBoardColumn) -> Unit,
    queueBusy: Boolean,
    awaitingColumnSync: Map<String, Boolean>,
    collapsedEpics: Set<String>,
    selection: Set<String>,
    selecting: Boolean,
    changedTaskIds: Set<String>,
    onSelect: (TaskBoardTask) -> Unit,
    onStartSelection: (TaskBoardTask) -> Unit,
    onToggleEpic: (TaskBoardTask) -> Unit
) {
    val sortedTasks = remember(tasks, sortMode, column.terminal) { mobileOrderedTasks(tasks, sortMode, column.terminal) }
    val tint = parseColumnColor(column.color)

    OmniPanel(
        modifier = Modifier
            .width(286.dp)
            .fillMaxHeight()
            .border(1.dp, TaskBoardColors.border, RoundedCornerShape(10.dp)),
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(
            containerColor = TaskBoardColors.surface
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(TaskBoardColors.card)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(9.dp).background(tint, CircleShape))
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(column.name, fontWeight = FontWeight.Bold, color = TaskBoardColors.text)
                Text("${tasks.size + pendingCreates.size} cards", style = MaterialTheme.typography.labelSmall,
                    color = TaskBoardColors.muted)
            }
            if (column.canAutoQueue()) OmniButton(
                onClick = { onColumnQueueToggle(column) },
                enabled = !queueBusy && column.id !in awaitingColumnSync,
                variant = OmniButtonVariant.Ghost) {
                val shown = awaitingColumnSync[column.id] ?: column.autoQueue
                Text(if (shown) "Auto ON" else "Auto OFF",
                    color = if (shown) TaskBoardColors.teal else TaskBoardColors.muted,
                    style = MaterialTheme.typography.labelSmall)
            }
            if (column.advisory) TaskBoardBadge("Notice", TaskBoardColors.amber, TaskBoardColors.amberDark)
            OmniButton(onClick = onAddTask, variant = OmniButtonVariant.Ghost) { Text("+", style = MaterialTheme.typography.titleLarge) }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            items(pendingCreates, key = { "create-${it.operationId}" }) { create ->
                PendingCreateCard(create, column)
            }
            itemsIndexed(sortedTasks, key = { _, task -> task.id }) { index, task ->
                val epic = task.parent?.let { id -> snapshot.taskById(id)?.takeIf { it.kind == "epic" } }
                if (epic != null && snapshot.displayColumn(epic) != column.id &&
                    sortedTasks.getOrNull(index - 1)?.parent != epic.id) {
                    EpicProxy(epic, onTaskClick)
                }
                TaskCard(task, snapshot, onTaskClick, onTaskChange, onTaskArchive, onCreateChild,
                    selecting, task.id in selection, onSelect, onStartSelection,
                    task.id in collapsedEpics, onToggleEpic,
                            queueModes[task.id], onQueueToggle, task.id in changedTaskIds)
            }
        }
    }
}

@Composable
private fun EpicProxy(epic: TaskBoardTask, onTaskClick: (TaskBoardTask) -> Unit) {
    OmniButton(onClick = { onTaskClick(epic) }, modifier = Modifier.fillMaxWidth(), variant = OmniButtonVariant.Ghost) {
        Text("◇ ${epic.id} · ${epic.title}  ↗", style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskCard(
    task: TaskBoardTask,
    snapshot: TaskBoardSnapshot,
    onTaskClick: (TaskBoardTask) -> Unit,
    onTaskChange: (TaskBoardTask, TaskBoardTaskDraft) -> Unit,
    onTaskArchive: (TaskBoardTask) -> Unit,
    onCreateChild: (TaskBoardTask) -> Unit,
    selecting: Boolean,
    selected: Boolean,
    onSelect: (TaskBoardTask) -> Unit,
    onStartSelection: (TaskBoardTask) -> Unit,
    folded: Boolean,
    onToggleEpic: (TaskBoardTask) -> Unit,
    queueMode: String?,
    onQueueToggle: (TaskBoardTask) -> Unit,
    changed: Boolean = false
) {
    var menuExpanded by remember(task.id) { mutableStateOf(false) }
    var showMoveDialog by remember(task.id) { mutableStateOf(false) }
    var showPositionDialog by remember(task.id) { mutableStateOf(false) }
    var detailsExpanded by remember(task.id) { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val visual = taskBoardCardVisual(task, snapshot, queueMode)
    val isEpicChild = task.parent?.let { parentId ->
        snapshot.taskById(parentId)?.kind == "epic"
    } == true
    val waiting = snapshot.waitingFor(task)
    val related = task.relatedTo
    val childTasks = if (task.kind == "epic") snapshot.epicChildren(task) else emptyList()
    val canToggleQueue = snapshot.canQueue(task) && queueMode != null
    val hasDetails = childTasks.isNotEmpty() || task.dependsOn.isNotEmpty() ||
        related.isNotEmpty() || task.claimedBy != null || task.question != null ||
        task.description.isNotBlank() || task.parent != null

    Box {
        OmniPanel(
            modifier = Modifier.fillMaxWidth()
                .drawBehind {
                    if (isEpicChild) drawLine(
                        color = TaskBoardColors.purple.copy(alpha = .65f),
                        start = Offset(6.dp.toPx(), 1.dp.toPx()),
                        end = Offset(6.dp.toPx(), size.height - 1.dp.toPx()),
                        strokeWidth = 2.dp.toPx()
                    )
                }
                .padding(start = if (isEpicChild) 16.dp else 0.dp)
                .border(1.dp, visual.accent.copy(alpha = if (selected) .95f else .45f),
                    RoundedCornerShape(7.dp))
                .combinedClickable(
                    onClick = { if (selecting) onSelect(task) else onTaskClick(task) },
                    onLongClick = { if (selecting) onSelect(task) else menuExpanded = true }
                ),
            shape = RoundedCornerShape(7.dp),
            colors = CardDefaults.cardColors(containerColor = visual.background)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().drawBehind {
                    drawRect(visual.accent, size = Size(4.dp.toPx(), size.height))
                }.padding(start = 12.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (selecting) Checkbox(checked = selected, onCheckedChange = { onSelect(task) },
                        modifier = Modifier.size(32.dp))
                    if (task.kind == "epic") OmniIconButton(
                        onClick = { onToggleEpic(task) },
                        modifier = Modifier.size(28.dp),
                        variant = OmniButtonVariant.Ghost
                    ) { Text(if (folded) "▸" else "▾", color = TaskBoardColors.purple) }
                    if (isEpicChild) Text("↳", color = TaskBoardColors.purple,
                        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text(task.id, style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (task.kind == "epic") TaskBoardColors.purple else visual.accent,
                        maxLines = 1)
                    if (task.claimedBy != null) Box(
                        Modifier.size(7.dp).background(TaskBoardColors.green, CircleShape))
                    Spacer(Modifier.weight(1f))
                    OmniIconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Actions for ${task.id}",
                            tint = TaskBoardColors.muted, modifier = Modifier.size(18.dp))
                    }
                }
                Text(task.title, fontWeight = FontWeight.SemiBold,
                    color = TaskBoardColors.text, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().padding(end = 5.dp),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    TaskBoardBadge(visual.label, visual.accent, visual.background)
                    if (changed) TaskBoardBadge("Updated", TaskBoardColors.orange, TaskBoardColors.card)
                    if (task.kind == "epic") {
                        val completed = childTasks.count { it.completed != null ||
                            snapshot.columns.any { col -> col.id == it.column && col.terminal } }
                        Text("$completed/${childTasks.size}", color = TaskBoardColors.purple,
                            style = MaterialTheme.typography.labelSmall)
                    }
                    if (queueMode == "queue" && visual.label != "Queued")
                        Text("Queued", color = TaskBoardColors.teal,
                            style = MaterialTheme.typography.labelSmall)
                    if (task.category != null)
                        Text(task.category, color = TaskBoardColors.muted,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    else Spacer(Modifier.weight(1f))
                    if (canToggleQueue) OmniButton(
                        onClick = { onQueueToggle(task) },
                        modifier = Modifier.height(30.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        variant = OmniButtonVariant.Ghost
                    ) {
                        Text(if (queueMode == "queue") "Unqueue" else "Queue",
                            color = if (queueMode == "queue") TaskBoardColors.teal else TaskBoardColors.blue,
                            style = MaterialTheme.typography.labelSmall)
                    }
                    if (hasDetails) OmniIconButton(onClick = { detailsExpanded = !detailsExpanded }, modifier = Modifier.size(30.dp),
                        variant = OmniButtonVariant.Ghost) {
                        Text(if (detailsExpanded) "⌃" else "⌄", color = TaskBoardColors.muted)
                    }
                }
                if (task.kind == "epic" && childTasks.isNotEmpty()) {
                    val complete = childTasks.count { it.completed != null ||
                        snapshot.columns.any { col -> col.id == it.column && col.terminal } }
                    Box(Modifier.fillMaxWidth().padding(end = 6.dp).height(3.dp)
                        .background(TaskBoardColors.border, RoundedCornerShape(3.dp))) {
                        Box(Modifier.fillMaxWidth(complete.toFloat() / childTasks.size)
                            .height(3.dp).background(TaskBoardColors.purple, RoundedCornerShape(3.dp)))
                    }
                }
                if (detailsExpanded) {
                    if (task.parent != null) {
                        task.parent?.let(snapshot::taskById)?.let { parent ->
                            OmniButton(onClick = { onTaskClick(parent) },
                                variant = OmniButtonVariant.Ghost) {
                                Text("Parent: ${parent.id} · ${parent.title}",
                                    color = TaskBoardColors.purple,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    if (waiting.isNotEmpty())
                        Text("Waiting on ${waiting.joinToString(", ")}",
                            color = TaskBoardColors.amber, style = MaterialTheme.typography.bodySmall)
                    if (task.dependsOn.isNotEmpty() || related.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            (task.dependsOn + related).distinct().forEach { id ->
                                val linked = snapshot.taskById(id)
                                if (linked != null) OmniButton(onClick = { onTaskClick(linked) },
                                    variant = OmniButtonVariant.Ghost) {
                                    Text(id, color = if (id in waiting) TaskBoardColors.amber
                                        else TaskBoardColors.blue,
                                        style = MaterialTheme.typography.labelSmall)
                                } else Text(id, color = TaskBoardColors.muted,
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    if (task.claimedBy != null)
                        Text("Claimed: ${task.claimedBy}", color = TaskBoardColors.green,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    task.question?.let { question ->
                        Text(if (question.answer.isNullOrBlank()) "Question: ${question.prompt}"
                            else "Answered: ${question.answer}",
                            color = if (question.answer.isNullOrBlank()) TaskBoardColors.amber
                                else TaskBoardColors.muted,
                            style = MaterialTheme.typography.bodySmall, maxLines = 3)
                    }
                    if (task.description.isNotBlank())
                        Text(task.description.trim().take(250), color = TaskBoardColors.muted,
                            style = MaterialTheme.typography.bodySmall, maxLines = 4)
                }
            }
        }
    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
        DropdownMenuItem(text = { Text("Edit task") }, onClick = {
            menuExpanded = false
            onTaskClick(task)
        })
        DropdownMenuItem(text = { Text("Select multiple") }, onClick = {
            menuExpanded = false
            onStartSelection(task)
        })
        DropdownMenuItem(text = { Text("Copy ID") }, onClick = {
            menuExpanded = false
            clipboard.setText(AnnotatedString(task.id))
        })
        if (canToggleQueue) {
            DropdownMenuItem(
                text = { Text(if (queueMode == "queue") "Remove from AI queue" else "Queue for AI") },
                onClick = {
                    menuExpanded = false
                    onQueueToggle(task)
                }
            )
        }
        if (task.kind != "epic") {
            DropdownMenuItem(
                text = { Text(if ("priority" in task.attention) "Remove priority" else "Mark priority") },
                onClick = {
                    menuExpanded = false
                    val attention = if ("priority" in task.attention)
                        task.attention - "priority" else task.attention + "priority"
                    onTaskChange(task, task.toDraft().copy(attention = attention))
                }
            )
            if (task.claimedBy == null) DropdownMenuItem(
                text = { Text(if (task.kind == "for_user") "Convert to task" else "Set For user") },
                onClick = {
                    menuExpanded = false
                    onTaskChange(task, task.toDraft().copy(
                        kind = if (task.kind == "for_user") "task" else "for_user"
                    ))
                }
            )
        } else {
            DropdownMenuItem(text = { Text("Create subtask") }, onClick = {
                menuExpanded = false
                onCreateChild(task)
            })
        }

        if (task.kind != "epic" && task.completed == null && task.claimedBy == null &&
            task.column != "blocked") {
            snapshot.columns.firstOrNull { it.id == "blocked" }?.let { blocked ->
                DropdownMenuItem(text = { Text("Move to Blocked") }, onClick = {
                    menuExpanded = false
                    onTaskChange(task, task.toDraft().copy(column = blocked.id))
                })
            }
        }
        if (task.kind != "epic" && task.completed == null) {
            snapshot.columns.firstOrNull { it.terminal }?.let { done ->
                DropdownMenuItem(text = { Text("Move to " + done.name) }, onClick = {
                    menuExpanded = false
                    onTaskChange(task, task.toDraft().copy(column = done.id))
                })
            }
        }
        if (task.kind != "epic" && snapshot.tasks.any {
                it.id != task.id && snapshot.displayColumn(it) == snapshot.displayColumn(task) &&
                    it.kind != "epic"
            }) {
            DropdownMenuItem(text = { Text("Position below…") }, onClick = {
                menuExpanded = false
                showPositionDialog = true
            })
            if (task.positionAfter != null) DropdownMenuItem(
                text = { Text("Reset manual position") }, onClick = {
                    menuExpanded = false
                    onTaskChange(task, task.toDraft().copy(positionAfter = null, positionedAt = null))
                })
        }
        if (task.kind != "epic") DropdownMenuItem(
            text = { Text("Move to column…") }, onClick = {
                menuExpanded = false
                showMoveDialog = true
            }
        )
        if (task.kind != "epic" || snapshot.epicChildren(task).isEmpty()) {
            DropdownMenuItem(text = { Text("Archive") }, onClick = {
                menuExpanded = false
                onTaskArchive(task)
            })
        }
    }
    if (showPositionDialog) {
        val peers = mobileOrderedTasks(snapshot.tasks.filter {
            it.kind != "epic" && it.id != task.id &&
                snapshot.displayColumn(it) == snapshot.displayColumn(task)
        }, "priority")
        AlertDialog(
            onDismissRequest = { showPositionDialog = false },
            title = { Text("Place ${task.id} below…") },
            text = {
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                    peers.forEach { peer ->
                        OmniButton(onClick = {
                            showPositionDialog = false
                            onTaskChange(task, task.toDraft().copy(
                                positionAfter = peer.id,
                                positionedAt = java.time.Instant.now().toString()))
                        }, modifier = Modifier.fillMaxWidth(),
                            variant = OmniButtonVariant.Ghost) {
                            Text("${peer.id} · ${peer.title}", maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = { OmniButton(onClick = { showPositionDialog = false }, variant = OmniButtonVariant.Primary) { Text("Cancel") } }
        )
    }
    if (showMoveDialog) {
        AlertDialog(
            onDismissRequest = { showMoveDialog = false },
            title = { Text("Move ${task.id}") },
            text = {
                Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                    snapshot.columns.sortedBy { it.order }.forEach { column ->
                        Row(Modifier.fillMaxWidth().clickable {
                            showMoveDialog = false
                            if (column.id != task.column)
                                onTaskChange(task, task.toDraft().copy(column = column.id))
                        }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).background(parseColumnColor(column.color), CircleShape))
                            Spacer(Modifier.width(9.dp))
                            Text(column.name, modifier = Modifier.weight(1f))
                            if (column.id == task.column) Text("Current", color = TaskBoardColors.muted,
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            },
            confirmButton = { OmniButton(onClick = { showMoveDialog = false }, variant = OmniButtonVariant.Primary) { Text("Cancel") } }
        )
    }
    }
}

@Composable
private fun TaskEditorDialog(
    original: TaskBoardTask?,
    initialColumn: String,
    initialParent: String?,
    initialCategory: String?,
    initialKind: String,
    snapshot: TaskBoardSnapshot,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (TaskBoardTaskDraft, List<Uri>) -> Unit,
    seedDraft: TaskBoardTaskDraft? = null,
    inQueue: Boolean = false,
    onSkip: (() -> Unit)? = null,
    onSnooze: (() -> Unit)? = null,
    onCreateSubtask: (() -> Unit)? = null,
    onArchive: (() -> Unit)? = null,
    onOpenT3: ((String) -> Unit)? = null,
    onAgentControls: (() -> Unit)? = null
) {
    val initial = original?.toDraft() ?: seedDraft ?: TaskBoardTaskDraft(
        title = "",
        column = initialColumn,
        kind = initialKind,
        parent = initialParent,
        category = initialCategory
    )

    var title by remember(original?.revision, initialColumn, initialParent) {
        mutableStateOf(initial.title)
    }
    var column by remember(original?.revision, initialColumn) {
        mutableStateOf(initial.column)
    }
    var kind by remember(original?.revision, initialKind) { mutableStateOf(initial.kind) }
    var dependsOn by remember(original?.revision) { mutableStateOf(initial.dependsOn.joinToString(", ")) }
    var relatedTo by remember(original?.revision) { mutableStateOf(initial.relatedTo.joinToString(", ")) }
    var iconName by remember(original?.revision) { mutableStateOf(initial.icon.orEmpty()) }
    var questionAnswer by remember(original?.revision) { mutableStateOf(initial.question?.answer.orEmpty()) }
    var parent by remember(original?.revision, initialParent) {
        mutableStateOf(initial.parent.orEmpty())
    }
    var category by remember(original?.revision, initialCategory) {
        mutableStateOf(initial.category.orEmpty())
    }
    var attention by remember(original?.revision) {
        mutableStateOf(initial.attention.toSet())
    }
    var questionPrompt by remember(original?.revision) {
        mutableStateOf(initial.question?.prompt.orEmpty())
    }
    var questionOptions by remember(original?.revision) {
        mutableStateOf(initial.question?.options.orEmpty().joinToString("\n"))
    }
    val timeline = remember(original?.revision) { TaskBoardTimeline.parse(initial.description) }
    var description by remember(original?.revision) {
        mutableStateOf(timeline.initial)
    }
    var descriptionUpdate by remember(original?.revision) { mutableStateOf("") }
    var acceptanceCriteria by remember(original?.revision) {
        mutableStateOf(initial.acceptanceCriteria.joinToString("\n"))
    }
    var aiNotes by remember(original?.revision) {
        mutableStateOf(initial.aiNotes)
    }
    // This is a new submission composer; legacy notes are imported to history by the store.
    var userNotes by remember(original?.revision) { mutableStateOf("") }
    var notes by remember(original?.revision) {
        mutableStateOf(initial.notes)
    }

    // Inbox replies use the original PC revision and go through the normal
    // operation-journaled phone writer, not a second Markdown mutation path.
    val pendingInboxQuestion = original?.question?.takeIf { it.answer.isNullOrBlank() }
    var quickReply by remember(original?.revision) { mutableStateOf("") }
    var quickFeedback by remember(original?.revision) { mutableStateOf("") }
    var showHistory by remember(original?.id) { mutableStateOf(false) }
    val context = LocalContext.current
    var selectedFiles by remember(original?.revision, initialColumn, initialParent) {
        mutableStateOf<List<Uri>>(emptyList())
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        selectedFiles = (selectedFiles + uris).distinct().take(10)
    }
    val columns = snapshot.columns.sortedBy { it.order }
    val selectedColumnName = columns.firstOrNull { it.id == column }?.name ?: column
    val isAdvisory = columns.any { it.id == column && it.advisory }
    val parentOptions = listOf("" to "No parent") +
        snapshot.tasks
            .filter { it.kind == "epic" && it.id != original?.id }
            .map { it.id to "${it.id} — ${it.title}" }
    val parentName = parentOptions.firstOrNull { it.first == parent }?.second ?: "No parent"
    val isQuestion = "question" in attention || original?.question?.answer.isNullOrBlank() && original?.question != null


    var editorSection by remember(original?.id, initialColumn) { mutableStateOf("Basics") }
    val sectionAccent = when (kind) {
        "epic" -> TaskBoardColors.purple
        "for_user" -> TaskBoardColors.orange
        else -> TaskBoardColors.blue
    }
    Dialog(onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Reserve keyboard space before sizing the dialog, keeping Cancel/Create/Save visible
        // while the form scrolls independently above the pinned action row.
        Surface(modifier = Modifier.fillMaxWidth().imePadding().fillMaxHeight(.95f)
            .padding(horizontal = 7.dp, vertical = 6.dp),
            color = TaskBoardColors.background, shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().background(TaskBoardColors.surface)
                    .padding(start = 17.dp, end = 7.dp, top = 13.dp, bottom = 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(3.dp).height(35.dp)
                        .background(sectionAccent, RoundedCornerShape(3.dp)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (original != null) "Edit task"
                            else when (kind) {
                                "epic" -> "Create epic"
                                "for_user" -> "Create user action"
                                else -> "Create task"
                            },
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold, color = TaskBoardColors.text)
                        Text(original?.id ?: "Set up the task",
                            style = MaterialTheme.typography.labelSmall,
                            color = TaskBoardColors.muted, maxLines = 1,
                            overflow = TextOverflow.Ellipsis)
                    }
                    OmniButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy, variant = OmniButtonVariant.Ghost) {
                        Text(if (selectedFiles.isEmpty()) "+ Attach" else "+ Attach (${selectedFiles.size})")
                    }
                    OmniIconButton(onClick = onDismiss, enabled = !busy) {
                        Icon(Icons.Filled.Close, contentDescription = "Close",
                            tint = TaskBoardColors.muted)
                    }
                }
                pendingInboxQuestion?.let { question ->
                    val verification = question.requestType == "verification"
                    val answerOptions = question.options.ifEmpty {
                        if (verification) listOf("Done", "Needs changes") else emptyList()
                    }
                    Column(Modifier.fillMaxWidth().background(TaskBoardColors.raised)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(if (verification) "INBOX · VERIFY IMPLEMENTATION" else "INBOX · YOUR DECISION",
                            color = TaskBoardColors.orange,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold)
                        Text(question.prompt, style = MaterialTheme.typography.bodyMedium,
                            color = TaskBoardColors.text)
                        if (answerOptions.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                answerOptions.forEach { option ->
                                    FilterChip(selected = quickReply == option,
                                        onClick = { quickReply = option },
                                        label = { Text(option) })
                                }
                            }
                        }
                        OmniFormField(value = quickReply, onValueChange = { quickReply = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(if (answerOptions.isEmpty()) "Your response" else "Selected / custom response") },
                            minLines = 1, maxLines = 3)
                        if (verification) {
                            OmniFormField(value = quickFeedback, onValueChange = { quickFeedback = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("What needs changing? (optional)") }, maxLines = 3)
                        }
                        OmniButton(onClick = {
                            val response = quickReply.trim().let {
                                if (verification && it.equals("Needs changes/Reopen", true)) "Needs changes" else it
                            }
                            val needsChanges = verification && response.equals("Needs changes", true)
                            val feedback = quickFeedback.trim().ifBlank { if (needsChanges) "Needs changes" else "" }
                            val newAttention = original.attention.filterNot { it == "question" ||
                                (needsChanges && it == "needs-user") } +
                                if (needsChanges) listOf("user-note") else emptyList()
                            onSave(original.toDraft().copy(
                                column = if (needsChanges) "ai-ready" else original.column,
                                question = question.copy(answer = response),
                                attention = newAttention.distinct(),
                                userNotes = listOf(original.userNotes, feedback)
                                    .filter { it.isNotBlank() }.joinToString("\n\n")
                            ), emptyList())
                        }, enabled = !busy && quickReply.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()) {
                            Text(if (verification) "Submit verification to PC" else "Submit decision to PC")
                        }
                        Text("Submits this reply only. Use the editor tabs below for other changes.",
                            style = MaterialTheme.typography.labelSmall, color = TaskBoardColors.muted)
                    }
                }
                Row(Modifier.fillMaxWidth().background(TaskBoardColors.surface)
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf("Basics", "Content", "More").forEach { tab ->
                        val current = tab == editorSection
                        Box(Modifier.weight(1f)
                            .background(if (current) TaskBoardColors.raised else TaskBoardColors.surface,
                                RoundedCornerShape(8.dp))
                            .border(1.dp, if (current) sectionAccent else TaskBoardColors.border,
                                RoundedCornerShape(8.dp))
                            .clickable { editorSection = tab }.padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center) {
                            Text(tab, style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                                color = if (current) sectionAccent else TaskBoardColors.muted)
                        }
                    }
                }
                if (selectedFiles.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        selectedFiles.forEach { uri ->
                            OmniButton(onClick = { selectedFiles = selectedFiles - uri }, enabled = !busy, variant = OmniButtonVariant.Ghost) {
                                Text("× " + TaskBoardAttachmentStore.displayName(context.contentResolver, uri),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Text("Attached when you save; synced through your TaskBoard files.",
                        Modifier.padding(horizontal = 18.dp),
                        style = MaterialTheme.typography.labelSmall, color = TaskBoardColors.muted)
                }
                Column(Modifier.weight(1f).fillMaxWidth()
                    .verticalScroll(remember(editorSection) { androidx.compose.foundation.ScrollState(0) })
                    .padding(horizontal = 18.dp, vertical = 15.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when(editorSection) {
                        "Basics" -> {
                            Text("Identity & workflow", color = sectionAccent,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold)
                OmniFormField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Title") },
                    singleLine = true
                )
                Spacer(Modifier.height(10.dp))
                if (isAdvisory) {
                    Text("Advisory: temporary instructions shared with agents. Moving to Done deletes this notice; Draft hides it from agents.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                    SelectionField(
                        label = "Column",
                        selectedText = selectedColumnName,
                        options = columns.map { it.id to it.name },
                        onSelected = { column = it }
                    )
                    Spacer(Modifier.height(10.dp))
                    OmniFormField(
                        value = description,
                        onValueChange = { description = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Advisory content") },
                        minLines = 6
                    )
                } else {
                if (original == null) {
                    SelectionField(
                        label = "Type",
                        selectedText = when (kind) { "epic" -> "Epic · container"; "for_user" -> "For user · human action"; else -> "Task · executable" },
                        options = listOf("task" to "Task · executable", "epic" to "Epic · container", "for_user" to "For user · human action"),
                        onSelected = { kind = it; if (it == "epic") { parent = ""; attention = emptySet(); dependsOn = ""; relatedTo = "" } }
                    )
                } else {
                    Text("Type: ${when (kind) { "epic" -> "Epic"; "for_user" -> "For user"; else -> "Task" }}", style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.height(10.dp))

                if (original != null && kind != "epic") {
                    Spacer(Modifier.height(8.dp))
                    if (original.claimedBy != null) {
                        Text("Claimed by ${original.claimedBy} · release claim before setting For user", style = MaterialTheme.typography.labelSmall)
                    } else {
                        AttentionToggle(
                            label = if (kind == "for_user") "◆ For user (tap to switch to Task)" else "Set For user",
                            active = kind == "for_user",
                            onClick = {
                                kind = if (kind == "for_user") "task" else "for_user"
                                if (kind == "task") attention = attention - "needs-user"
                            }
                        )
                    }
                }
                if (kind != "epic") SelectionField(
                    label = "Column",
                    selectedText = selectedColumnName,
                    options = columns.map { it.id to it.name },
                    onSelected = { column = it }
                )
                Spacer(Modifier.height(10.dp))

                if (kind != "epic") SelectionField(
                    label = "Parent epic",
                    selectedText = parentName,
                    options = parentOptions,
                    onSelected = { parent = it }
                )
                Spacer(Modifier.height(10.dp))

                OmniFormField(
                    value = category,
                    onValueChange = { category = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Category") },
                    placeholder = { Text("Optional") },
                    singleLine = true
                )

                if (kind != "epic") {
                Spacer(Modifier.height(14.dp))
                Text("Attention", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AttentionToggle(
                        label = "? Question",
                        active = "question" in attention,
                        onClick = {
                            attention = toggleFlag(attention, "question")
                        }
                    )
                    AttentionToggle(
                        label = "◆ Needs user",
                        active = "needs-user" in attention,
                        onClick = {
                            attention = toggleFlag(attention, "needs-user")
                        }
                    )
                    AttentionToggle(
                        label = "! Priority",
                        active = "priority" in attention,
                        onClick = { attention = toggleFlag(attention, "priority") }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AttentionToggle(
                        label = "× Blocked",
                        active = "blocked" in attention,
                        onClick = {
                            attention = toggleFlag(attention, "blocked")
                        }
                    )
                }

                if (isQuestion) {
                    Spacer(Modifier.height(10.dp))
                    OmniFormField(
                        value = questionPrompt,
                        onValueChange = { questionPrompt = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Question") },
                        minLines = 2
                    )
                    Spacer(Modifier.height(8.dp))
                    OmniFormField(
                        value = questionOptions,
                        onValueChange = { questionOptions = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Question options") },
                        placeholder = { Text("Optional — one per line") },
                        minLines = 2
                    )
                    OmniFormField(value = questionAnswer, onValueChange = { questionAnswer = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Your answer") }, minLines = 2)
                }
                }

                }

                        }
                        "Content" -> {
                            Text("Description, feedback & criteria",
                                color = sectionAccent, style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                OmniFormField(
                    value = description,
                    onValueChange = { description = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Original description") },
                    minLines = 4
                )
                if (timeline.updates.isNotEmpty()) {
                    OmniButton(onClick = { showHistory = !showHistory }, variant = OmniButtonVariant.Ghost) {
                        Text(if (showHistory) "▾ Hide description history"
                            else "▸ Description history (${timeline.updates.size})",
                            color = TaskBoardColors.muted, style = MaterialTheme.typography.labelMedium)
                    }
                    if (showHistory) timeline.updates.forEach { update ->
                        Text("${update.kind} · ${update.timestamp}",
                            style = MaterialTheme.typography.labelSmall, color = TaskBoardColors.blue)
                        Text(update.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
                OmniFormField(
                    value = descriptionUpdate,
                    onValueChange = { descriptionUpdate = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Add dated description update") },
                    minLines = 2
                )

                Spacer(Modifier.height(10.dp))
                if (kind != "epic") OmniFormField(
                    value = acceptanceCriteria,
                    onValueChange = { acceptanceCriteria = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Acceptance criteria") },
                    placeholder = { Text("One criterion per line") },
                    minLines = 3
                )



                HorizontalDivider(color = TaskBoardColors.border)
                Text("Feedback to AI", style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold, color = sectionAccent)
                Spacer(Modifier.height(12.dp))
                if (original?.userNotes?.isNotBlank() == true) {
                    Text("Previous user note (will be preserved in history on save)", style = MaterialTheme.typography.labelSmall)
                    Text(original.userNotes, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                }
                OmniFormField(
                    value = userNotes,
                    onValueChange = {
                        userNotes = it
                        if (it.isNotBlank() && kind == "for_user") {
                            kind = "task"
                            attention = attention - "needs-user"
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Note to AI") },
                    minLines = 3
                )
                Text(
                    "Changing this note marks the task for AI attention.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                        }
                        else -> {
                            Text("Dependencies, metadata & actions",
                                color = sectionAccent, style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold)
                if (kind != "epic") {
                        OmniFormField(value = dependsOn, onValueChange = { dependsOn = it },
                            modifier = Modifier.fillMaxWidth(), label = { Text("Prerequisite task IDs") },
                            supportingText = { Text("Tasks that must finish before work begins") })
                        OmniFormField(value = relatedTo, onValueChange = { relatedTo = it },
                            modifier = Modifier.fillMaxWidth(), label = { Text("Related task / epic IDs") })
                        OmniFormField(value = iconName, onValueChange = { iconName = it },
                            modifier = Modifier.fillMaxWidth(), label = { Text("Icon (optional)") },
                            singleLine = true)
                }

                Spacer(Modifier.height(10.dp))
                OmniFormField(
                    value = notes,
                    onValueChange = { notes = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Notes") },
                    minLines = 3
                )

                Spacer(Modifier.height(10.dp))
                if (kind != "epic" && aiNotes.isNotBlank()) OmniFormField(
                    value = aiNotes,
                    onValueChange = { aiNotes = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Historical AI Notes") },
                    minLines = 3,
                    readOnly = true
                )


                if (inQueue) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OmniButton(onClick = { onSkip?.invoke() }, enabled = !busy) { Text("Skip") }
                        OmniButton(onClick = { onSnooze?.invoke() }, enabled = !busy) { Text("Snooze 24h") }
                    }
                }

                if (original != null && (onCreateSubtask != null || onArchive != null || onOpenT3 != null)) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        onAgentControls?.let { action ->
                            OmniButton(onClick = action, enabled = !busy) { Text("Agent controls") }
                        }
                        onOpenT3?.let { action ->
                            val linkedToT3 = original.claimedBy?.startsWith("t3:", ignoreCase = true) == true ||
                                original.claimedBy?.startsWith("t3-browser:", ignoreCase = true) == true
                            if (linkedToT3) {
                                OmniButton(onClick = { action("conversation") }, enabled = !busy) {
                                    Text("Open T3")
                                }
                            } else if (original.kind in setOf("task", "recurring") && original.claimedBy == null &&
                                original.completed == null && snapshot.waitingFor(original).isEmpty()) {
                                OmniButton(onClick = { action("implement") }, enabled = !busy) {
                                    Text("Spawn T3")
                                }
                            }
                        }
                        onCreateSubtask?.let {
                            OmniButton(onClick = it, enabled = !busy) {
                                Text("+ Subtask")
                            }
                        }
                        onArchive?.let {
                            OmniButton(onClick = it, enabled = !busy, variant = OmniButtonVariant.Ghost) {
                                Text("Archive")
                            }
                        }
                    }
                }

                        }
                    }
                }
                HorizontalDivider(color = TaskBoardColors.border)
                Row(Modifier.fillMaxWidth().background(TaskBoardColors.surface)
                    .padding(horizontal = 17.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OmniButton(onClick = onDismiss, enabled = !busy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("Cancel")
                    }
                    OmniButton(onClick = {
                    val retainedQuestionAnswer = original?.question?.answer
                    val draft = TaskBoardTaskDraft(
                        title = title.trim(),
                        column = column,
                        kind = kind,
                        dependsOn = if (kind == "epic") emptyList() else dependsOn.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() },
                        relatedTo = if (kind == "epic") emptyList() else relatedTo.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() },
                        icon = if (kind == "epic") null else iconName.trim().takeIf { it.isNotBlank() },
                        parent = if (kind == "epic") null else parent.takeIf { it.isNotBlank() },
                        category = category.trim().takeIf { it.isNotEmpty() },
                        attention = if (kind == "epic") emptyList() else attention.filterNot {
                            it == "question" && questionAnswer.isNotBlank()
                        },
                        question = if ((isQuestion || original?.question != null) && kind != "epic") {
                            TaskBoardQuestion(
                                prompt = questionPrompt.trim(),
                                options = questionOptions.lines()
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() },
                                answer = questionAnswer.trim().ifBlank { retainedQuestionAnswer },
                                requestType = original?.question?.requestType
                            )
                        } else null,
                        description = TaskBoardTimeline.append(
                            TaskBoardTimeline.format(description, timeline.updates),
                            listOf("update" to descriptionUpdate)
                        ),
                        acceptanceCriteria = acceptanceCriteria.lines()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() },
                        aiNotes = aiNotes,
                        userNotes = userNotes,
                        notes = notes,
                        positionAfter = initial.positionAfter,
                        positionedAt = initial.positionedAt
                    )
                    onSave(draft, selectedFiles)
                    }, enabled = !busy && title.isNotBlank() &&
                            (!isQuestion || questionPrompt.isNotBlank()),
                        modifier = Modifier.weight(1.4f).heightIn(min = 48.dp)) {
                        Text(if (busy) "Saving…" else if (original == null) "Create" else "Save changes")
                    }
                }
            }
        }
    }

}

@Composable
private fun SelectionField(
    label: String,
    selectedText: String,
    options: List<Pair<String, String>>,
    onSelected: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium,
            color = TaskBoardColors.muted)
        Box {
            OmniButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(selectedText, modifier = Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = TaskBoardColors.text)
                    Spacer(Modifier.width(8.dp))
                    Text("▾", color = TaskBoardColors.blue)
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false }
            ) {
                options.forEach { (value, text) ->
                    DropdownMenuItem(
                        text = { Text(text) },
                        onClick = {
                            onSelected(value)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AttentionToggle(
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val accent = when {
        label.contains("Blocked", ignoreCase = true) -> TaskBoardColors.red
        label.contains("Priority", ignoreCase = true) -> TaskBoardColors.amber
        label.contains("user", ignoreCase = true) -> TaskBoardColors.orange
        else -> TaskBoardColors.blue
    }
    FilterChip(
        selected = active,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelSmall,
            color = if (active) accent else TaskBoardColors.muted) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = TaskBoardColors.card,
            selectedLabelColor = accent),
        modifier = Modifier.height(34.dp),
        shape = RoundedCornerShape(6.dp)
    )
}

@Composable
private fun ColumnManagerDialog(
    snapshot: TaskBoardSnapshot,
    busy: Boolean,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onRename: (TaskBoardColumn) -> Unit,
    onToggleHidden: (TaskBoardColumn) -> Unit,
    onToggleAiReady: (TaskBoardColumn) -> Unit,
    onToggleQueue: (TaskBoardColumn) -> Unit,
    awaitingColumnSync: Map<String, Boolean>,
    onToggleSnooze: (TaskBoardColumn, Int) -> Unit,
    onMove: (TaskBoardColumn, Int) -> Unit,
    onDelete: (TaskBoardColumn) -> Unit
) {
    val columns = snapshot.columns.sortedBy { it.order }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Columns") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                columns.forEachIndexed { index, column ->
                    OmniPanel(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(column.name, fontWeight = FontWeight.Bold)
                                    Text(
                                        buildList {
                                            add(column.id)
                                            if (column.terminal) add("terminal")
                                            if (column.aiReady) add("AI ready")
                                            if (column.advisory) add("Advisory")
                                            if (column.hidden) add("hidden")
                                            if (column.snoozedNow()) add("snoozed")
                                        }.joinToString(" • "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    "●",
                                    color = parseColumnColor(column.color),
                                    style = MaterialTheme.typography.titleLarge
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                OmniButton(
                                    onClick = { onMove(column, -1) },
                                    enabled = !busy && index > 0,
                                    variant = OmniButtonVariant.Ghost
                                ) { Text("←") }
                                OmniButton(
                                    onClick = { onMove(column, 1) },
                                    enabled = !busy && index < columns.lastIndex,
                                    variant = OmniButtonVariant.Ghost
                                ) { Text("→") }
                                OmniButton(
                                    onClick = { onRename(column) },
                                    enabled = !busy,
                                    variant = OmniButtonVariant.Ghost
                                ) { Text("Rename") }
                                OmniButton(
                                    onClick = { onToggleHidden(column) },
                                    enabled = !busy,
                                    variant = OmniButtonVariant.Ghost
                                ) { Text(if (column.hidden) "Show" else "Hide") }
                                Box {
                                    var snoozeMenu by remember(column.id) { mutableStateOf(false) }
                                    OmniButton(onClick = { snoozeMenu = true }, enabled = !busy, variant = OmniButtonVariant.Ghost) {
                                        Text(if (column.snoozedNow()) "Wake" else "Snooze")
                                    }
                                    DropdownMenu(expanded = snoozeMenu,
                                        onDismissRequest = { snoozeMenu = false }) {
                                        listOf(0 to "Wake now", 1 to "1 hour",
                                            6 to "6 hours", 24 to "24 hours").forEach { (hours, text) ->
                                            DropdownMenuItem(text = { Text(text) }, onClick = {
                                                snoozeMenu = false
                                                onToggleSnooze(column, hours)
                                            })
                                        }
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (column.canAutoQueue()) OmniButton(
                                    onClick = { onToggleQueue(column) },
                                    enabled = !busy && column.id !in awaitingColumnSync,
                                    variant = OmniButtonVariant.Ghost
                                ) { Text(if (awaitingColumnSync[column.id] ?: column.autoQueue)
                                    "✓ Queue all: ON" else "Queue all: OFF") }
                                OmniButton(
                                    onClick = { onToggleAiReady(column) },
                                    enabled = !busy &&
                                        column.id != "draft" &&
                                        column.id != "ai-ready" &&
                                        !column.terminal,
                                    variant = OmniButtonVariant.Ghost
                                ) {
                                    Text(when {
                                        column.aiReady -> "✓ AI Ready → Advisory"
                                        column.advisory -> "! Advisory → Off"
                                        else -> "Off → AI Ready"
                                    })
                                }
                                OmniButton(
                                    onClick = { onDelete(column) },
                                    enabled = !busy && columns.size > 1,
                                    variant = OmniButtonVariant.Ghost
                                ) {
                                    Text("Delete")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            OmniButton(onClick = onAdd, enabled = !busy, variant = OmniButtonVariant.Primary) {
                Text("+ Column")
            }
        },
        dismissButton = {
            OmniButton(onClick = onDismiss, enabled = !busy, variant = OmniButtonVariant.Ghost) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun TextEntryDialog(
    title: String,
    label: String,
    initialValue: String,
    confirmText: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember(initialValue) { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OmniFormField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(label) },
                singleLine = true
            )
        },
        confirmButton = {
            OmniButton(
                onClick = { onConfirm(value) },
                enabled = !busy && value.isNotBlank(),
                variant = OmniButtonVariant.Primary
            ) {
                Text(confirmText)
            }
        },
        dismissButton = {
            OmniButton(onClick = onDismiss, enabled = !busy, variant = OmniButtonVariant.Ghost) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun DeleteColumnDialog(
    column: TaskBoardColumn,
    snapshot: TaskBoardSnapshot,
    busy: Boolean,
    onDismiss: () -> Unit,
    onDelete: (String?) -> Unit
) {
    val occupied = snapshot.tasks.filter { it.column == column.id }
    val remaining = snapshot.columns.filterNot { it.id == column.id }.sortedBy { it.order }
    var destination by remember(column.id, snapshot.boardRevision) {
        mutableStateOf(remaining.firstOrNull()?.id.orEmpty())
    }
    val destinationName = remaining.firstOrNull { it.id == destination }?.name.orEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete ${column.name}?") },
        text = {
            Column {
                if (occupied.isEmpty()) {
                    Text("This column is empty.")
                } else {
                    Text(
                        "This column contains ${occupied.size} task(s). " +
                            "Choose where those tasks should move before deleting it."
                    )
                    Spacer(Modifier.height(12.dp))
                    SelectionField(
                        label = "Move tasks to",
                        selectedText = destinationName,
                        options = remaining.map { it.id to it.name },
                        onSelected = { destination = it }
                    )
                }
            }
        },
        confirmButton = {
            OmniButton(
                onClick = { onDelete(destination.takeIf { occupied.isNotEmpty() }) },
                enabled = !busy && (occupied.isEmpty() || destination.isNotBlank()),
                variant = OmniButtonVariant.Danger
            ) {
                Text("Delete")
            }
        },
        dismissButton = {
            OmniButton(onClick = onDismiss, enabled = !busy, variant = OmniButtonVariant.Ghost) {
                Text("Cancel")
            }
        }
    )
}

private fun defaultCreateColumn(snapshot: TaskBoardSnapshot): String =
    snapshot.columns.firstOrNull { it.id == "ai-ready" }?.id
        ?: snapshot.columns.firstOrNull { it.aiReady }?.id
        ?: snapshot.columns.firstOrNull { !it.terminal && it.id != "draft" }?.id
        ?: snapshot.columns.first().id

private fun moveColumn(
    columns: List<TaskBoardColumn>,
    id: String,
    delta: Int
): List<TaskBoardColumn> {
    val ordered = columns.sortedBy { it.order }.toMutableList()
    val index = ordered.indexOfFirst { it.id == id }
    if (index < 0) return columns
    val target = (index + delta).coerceIn(0, ordered.lastIndex)
    if (target == index) return ordered
    val item = ordered.removeAt(index)
    ordered.add(target, item)
    return ordered.mapIndexed { order, column -> column.copy(order = order) }
}

private fun toggleFlag(flags: Set<String>, flag: String): Set<String> =
    if (flag in flags) flags - flag else flags + flag

private fun attentionRank(task: TaskBoardTask): Int = when {
    task.attention.any { it == "question" || it == "needs-user" || it == "user-note" || it == "priority" } || task.kind == "for_user" -> 0
    "blocked" in task.attention -> 2
    else -> 1
}

private fun attentionText(attention: List<String>): String =
    attention.joinToString(" ") {
        when (it) {
            "question" -> "?"
            "needs-user" -> "◆"
            "user-note" -> "✎"
            "blocked" -> "×"
            "priority" -> "!"
            else -> it
        }
    }

private fun parseColumnColor(raw: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(raw)) }
        .getOrDefault(Color.Gray)
