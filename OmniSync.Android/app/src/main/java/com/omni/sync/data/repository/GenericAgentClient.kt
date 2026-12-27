package com.omni.sync.data.repository

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.compose.runtime.Immutable
import com.omni.sync.OmniSyncApplication
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.Collections
import java.util.LinkedHashMap

data class AgentProviderUi(
    val id: String, val name: String, val enabled: Boolean, val active: Boolean,
    val capabilities: List<String> = emptyList(),
    val kinds: List<String> = emptyList()
)
@Immutable data class AgentSessionUi(
    val provider: String, val id: String, val title: String,
    val kind: String, val activity: String, val confidence: String,
    val conversation: String?, val modes: List<String>,
    val capabilities: List<String> = emptyList(),
    val attention: String = "None",
    val unread: Boolean? = null,
    val parentId: String? = null,
    val reachability: String = "Unknown",
    val lastActivityAt: String? = null,
    val visibilityHidden: Boolean? = null,
    val visibilityHiddenAt: Long? = null,
    val visibilitySnoozedUntil: Long? = null,
    val visibilitySnoozedAt: Long? = null,
    val visibilityCreatedAt: Long? = null,
    val createdAt: Long? = null,
    val workspace: String? = null,
    // Live turn status (provider-neutral, optional): when the current turn began
    // and a short "what it's doing" line. Null when the provider doesn't report them.
    val turnStartedAt: String? = null,
    val activityText: String? = null,
    // Native T3 sidebar placement: settled shelf, pinned, and the desktop sort time (ms).
    val settled: Boolean = false,
    val pinned: Boolean = false,
    val sortAt: Long? = null,
    // Desktop-owned compact indicators. Null means the publisher did not report a flag.
    val returnMarker: String? = null,
    val caffyMode: String? = null,
    val caffyPaused: Boolean = false,
    val caffyOnceOnly: Boolean = false,
    val caffyIntervalMinutes: Int? = null,
    val caffyBeginAt: Long? = null,
    val borderColor: String? = null,
    val conversationFull: Boolean = false,
    val verificationPending: Boolean = false
) {
    val key get() = "$provider:$id"
}
@Immutable data class AgentHistoryUi(
    val id: String, val kind: String, val text: String, val partial: Boolean,
    val revision: Long = 1, val streaming: Boolean = false,
    /** Provider UTC timestamp, needed to prove native user-message reconciliation. */
    val sourceAt: String? = null,
    /** Set while the agent is waiting for the user to answer; null once answered. */
    val question: AgentQuestionUi? = null,
    /** Set while the agent is stopped on a permission prompt; null once answered. */
    val approval: AgentApprovalUi? = null
)
/** A permission prompt: [title] is the kind of action, [detail] the exact file or command. */
@Immutable data class AgentApprovalUi(val requestId: String, val title: String, val detail: String,
    val reason: String, val options: List<AgentApprovalOptionUi>)
@Immutable data class AgentApprovalOptionUi(val decision: String, val label: String, val warning: String)
/** [needsAnswer]: the reply is sent as a message, so it can't be left entirely empty. */
@Immutable data class AgentQuestionUi(val requestId: String, val questions: List<AgentQuestionItemUi>,
    val needsAnswer: Boolean = false)
/** [required] is null when the agent didn't say; [choicesOnly] means typed answers aren't accepted. */
@Immutable data class AgentQuestionItemUi(val id: String, val question: String, val multiSelect: Boolean,
    val options: List<AgentQuestionOptionUi>, val required: Boolean? = null,
    val minSelections: Int? = null, val choicesOnly: Boolean = false, val initialAnswer: String? = null)
/** [label] is shown; [value] is what the agent receives. */
data class AgentQuestionOptionUi(val label: String, val value: String, val description: String)
data class NativeProjectUi(
    val id: String, val title: String, val workspaceRoot: String,
    val defaultInstanceId: String? = null, val defaultModel: String? = null,
    val defaultEffort: String? = null
)
data class NativeModelUi(
    val instanceId: String, val slug: String, val provider: String,
    val label: String, val effortId: String?, val efforts: List<Pair<String, String>>,
    val favorite: Boolean = false
) {
    val key get() = "$instanceId|$slug"
}
data class NativeCatalogUi(val projects: List<NativeProjectUi>, val models: List<NativeModelUi>,
    val nativeModelSelectionReady: Boolean)
data class AgentQueuedUi(val id: String, val text: String)
/** Confirmed recovery of a previously unacknowledged T3 create. */
data class RecoveredCapacityCreateUi(
    val kind: String, val project: String, val instruction: String, val sessionKey: String
)
data class PendingAgentUi(
    val id: String, val target: String, val text: String, val state: String,
    val error: String?, val createdAt: Long,
    val needsVerification: Boolean = false,
    val provider: String = "",
    val targetType: String = "session",
    /** User-facing phase: "sending" (still on the phone or being retried automatically),
     *  "sent" (PC accepted it; T3 owns delivery), "delivered", or "failed" (needs a tap). */
    val phase: String = "sending"
) {
    val failed get() = phase == "failed"
}
data class AddressIdentityPreview(
    val requestId: String, val summary: String, val stableRecipientJson: String
)
private data class SavedAgentRequest(
    val id: String,
    val provider: String,
    val targetType: String, // session or address
    val target: String,
    /** Null = a not-yet-started ChatGPT chat; adopted once the PC binds one (see canDeliver). */
    var conversation: String?,
    val message: String,
    var state: String = "Pending",
    val createdAt: Long = System.currentTimeMillis(),
    var operationId: String? = null,
    var error: String? = null,
    var stableRecipientJson: String? = null,
    val kind: String? = null,
    /** ChatGPT WhenIdle/Steer is re-picked from live state right before first submit (see canDeliver). */
    var deliveryMode: String? = null,
    val maxActiveWorkers: Int? = null,
    /** Count of same-ID retransmissions for diagnostics; not a delivery cutoff. */
    var autoRetries: Int = 0
)

/** Hub journals clientRequestId before dispatch for 24h. Retransmit only a
 * receipt-less Unknown with the SAME ID during a conservative 23h window.
 * A fixed attempt cap would exhaust during a bad cellular stretch, long before
 * a brief usable connection returns. */
private const val SAFE_RESUBMIT_WINDOW_MS = 23L * 3600 * 1000
/** Newest messages of a native thread: enough to show it or bring it up to date, at a fraction of
 * the size of [NATIVE_PAGE_ROWS], the most the Hub sends at once. */
private const val NATIVE_TAIL_ROWS = 40
private const val NATIVE_PAGE_ROWS = 250
private val T3_MSG_STAMP = Regex("""\[T3-MSG:([0-9a-fA-F-]{36})]""")
private fun retryableUnknown(item: SavedAgentRequest) =
    item.state == "Unknown" && item.operationId == null &&
        System.currentTimeMillis() - item.createdAt < SAFE_RESUBMIT_WINDOW_MS

/**
 * Android-side client infrastructure for the generic provider API.
 *
 * Important: the Hub cannot store a message when the Android device is offline.
 * Pending requests are stored locally before they are sent, and use the same
 * clientRequestId on every transport invocation. InFlight becomes Unknown after
 * a process restart, because submission could have succeeded before a crash.
 */
class GenericAgentClient(
    private val context: Context,
    private val signalR: SignalRClient
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val operationMutex = Mutex()
    // Remote diagnostics persist only request UUID, stage, timestamp and elapsed milliseconds.
    // No prompts, transcript contents, device identifiers or connection secrets are exported.
    private val deliveryDiagnostics by lazy {
        (context.applicationContext as? OmniSyncApplication)?.androidDiagnostics
    }
    private val userVisibleTraces = Collections.synchronizedSet(mutableSetOf<String>())
    private val assistantVisibleTraces = Collections.synchronizedSet(mutableSetOf<String>())

    private fun traceAgentDelivery(
        item: SavedAgentRequest, stage: String, status: String = "ok",
        elapsedMs: Long? = null, atMs: Long = System.currentTimeMillis()
    ) {
        if (item.kind != "t3/chatgpt" && item.kind != "t3/thread") return
        try {
            deliveryDiagnostics?.record(
                "agents.delivery", status, operationId = item.id,
                source = "GenericAgentClient", eventName = stage, timestampMs = atMs,
                // Count holds stage duration (ms), not an event count, for agents.delivery.
                count = elapsedMs?.coerceIn(0, 1_000_000)?.toInt()
            )
        } catch (error: Exception) {
            Log.w("GenericAgents", "Could not store delivery stage $stage", error)
        }
    }

    /** Called only for the visible T3 timeline after Compose receives content.
     * Match locally without uploading message text. Native messages also require the
     * authoritative source timestamp so old identical messages cannot clear receipts.
     */
    fun noteTimelineVisible(sessionKey: String, rows: List<AgentHistoryUi>) {
        if (!sessionKey.startsWith("t3:") || rows.isEmpty()) return
        val now = System.currentTimeMillis()
        val candidates = synchronized(diskGuard) {
            entries.values.filter { entry ->
                "t3:${entry.target}" == sessionKey &&
                    (entry.kind == "t3/chatgpt" && entry.state == "Delivered" ||
                     entry.kind == "t3/thread" && entry.state in listOf("Accepted", "Delivered")) &&
                    now - entry.createdAt in 0L..300_000L &&
                    (entry.kind == "t3/thread" && entry.state == "Accepted" ||
                     !userVisibleTraces.contains(entry.id) || !assistantVisibleTraces.contains(entry.id))
            }.map { it.copy() }.sortedBy { it.createdAt }
        }
        if (candidates.isEmpty()) return
        scope.launch {
            val claimedNativeRows = mutableSetOf<String>()
            for (entry in candidates) {
                val native = entry.kind == "t3/thread"
                val index = rows.indexOfLast { row ->
                    if (native) {
                        // Native Queue returns Accepted when its command is committed.
                        // Only a real, timestamped provider history item proves the
                        // corresponding user turn actually appeared. Never match stale
                        // identical messages (or another pending outbox placeholder).
                        val at = row.sourceAt?.let {
                            runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
                        }
                        row.kind == "user_message" && row.id !in claimedNativeRows &&
                            row.text.trim() == entry.message.trim() &&
                            at != null && at in (entry.createdAt - 30_000L)..(entry.createdAt + 300_000L)
                    } else {
                        row.kind.equals("user", ignoreCase = true) &&
                            (row.text.trim() == entry.message.trim() ||
                                (row.text.startsWith("[T3-MSG:${entry.id}]") &&
                                    row.text.contains(entry.message.trim())))
                    }
                }
                if (index < 0) continue
                if (native) {
                    claimedNativeRows.add(rows[index].id)
                    synchronized(diskGuard) {
                        entries[entry.id]?.let { stored ->
                            if (stored.state == "Accepted" || stored.state == "Queued") {
                                stored.state = "Delivered"
                                stored.error = null
                                if (outboxWritable) persistOutbox()
                                publishOutbox()
                            }
                        }
                    }
                }
                if (userVisibleTraces.add(entry.id)) {
                    traceAgentDelivery(entry, "agent_user_visible", elapsedMs = now - entry.createdAt)
                }
                if (rows.drop(index + 1).any {
                        it.kind.equals(if (native) "assistant_message" else "assistant", ignoreCase = true) &&
                            it.text.isNotBlank()
                    } && assistantVisibleTraces.add(entry.id)) {
                    traceAgentDelivery(entry, "agent_assistant_visible", elapsedMs = now - entry.createdAt)
                }
            }
        }
    }
    private val capacityCreateMutex = Mutex()
    private val diskGuard = Any()
    private val gson = Gson()
    private val disk = AtomicFile(File(context.filesDir, "agent-offline-outbox-v1.json"))
    /** Offline copies, one file per conversation: only the opened one is read, only the changed one written. */
    private val historyDir = File(context.filesDir, "agent-history-v2")
    private val oldHistoryFile = File(context.filesDir, "agent-history-cache-v1.json")
    private val sessionDisk = AtomicFile(File(context.filesDir, "agent-sessions-cache-v1.json"))
    private val archivePrefs=context.getSharedPreferences("agent-history-archive",Context.MODE_PRIVATE)
    private val providerPrefs=context.getSharedPreferences("agent-provider-binding",Context.MODE_PRIVATE)
    private val blankCreatePrefs=context.getSharedPreferences("agent-blank-create-v1",Context.MODE_PRIVATE)
    // Keep uncertain blank creates separate: a previous request must never block a new one.
    private fun blankCreateKey(kind: String, project: String, instruction: String,
                               title: String, modelSelection: Map<String, Any?>?): String {
        val payload = gson.toJson(listOf(kind, project, instruction, title, modelSelection))
        val hash = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return "pending:$hash"
    }
    private val genericCreatePrefs=context.getSharedPreferences("agent-generic-create-v1",Context.MODE_PRIVATE)
    private val archive:AgentHistoryArchive by lazy {AgentHistoryArchive(context)}
    private val workCreate by lazy { AgentWorkCreateStore(context) }
    @Volatile private var outboxWritable = true
    private val entries = linkedMapOf<String, SavedAgentRequest>()
    // History paging and live session events can finish on different IO threads.
    // Preserve recent-session cache ordering without exposing an unsynchronized map.
    private val historyCache: MutableMap<String, List<AgentHistoryUi>> =
        Collections.synchronizedMap(LinkedHashMap<String, List<AgentHistoryUi>>(64, .75f, true))
    private val historyOlderCursors: MutableMap<String, String?> =
        Collections.synchronizedMap(mutableMapOf())
    @Volatile private var lastHistoryReadAt = 0L
    private val historyLoadMutex = Mutex()
    /** Newest message each native thread got from a page; later ones were pushed live, perhaps after a gap. */
    private val pageEnds = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val watchMutex = Mutex()
    /** Latest-page reads currently in flight, per conversation. */
    private val historyReads = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val refreshMutex = Mutex()
    private val refreshQueued = java.util.concurrent.atomic.AtomicBoolean()
    /** Held while switching conversations, so a late read can't show its rows under another one. */
    private val openGuard = Any()
    private inline fun ifOpen(key: String, update: () -> Unit) =
        synchronized(openGuard) { if (_selected.value == key) update() }
    /** Conversations with a read that must be repeated, because newer content was announced meanwhile. */
    private val rereads: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Opened by the user, but not read successfully yet. */
    @Volatile private var opening: String? = null
    /** Marked unread here; the PC's list doesn't report that for native threads. */
    private val markedUnread: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Rows last written to disk per conversation (hash, ignoring revisions). */
    private val savedHistory = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** Conversations whose offline copy has been read into [historyCache]. */
    private val offlineLoaded: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val draftPrefs = context.getSharedPreferences("agent-compose-drafts-v1", Context.MODE_PRIVATE)

    // Drafts are scoped to a specific session (or the contact composer), never shared
    // across recipients. Keep them after process death, but clear only after durable enqueue.
    fun getDraft(key: String): String = draftPrefs.getString(key, "").orEmpty()
    fun saveDraft(key: String, text: String) {
        if (text.isEmpty()) draftPrefs.edit().remove(key).apply()
        else draftPrefs.edit().putString(key, text.take(30_000)).apply()
    }

    private val _providers = MutableStateFlow<List<AgentProviderUi>>(emptyList())
    val providers: StateFlow<List<AgentProviderUi>> = _providers
    private val clientId=providerPrefs.getString("clientId",null) ?: UUID.randomUUID().toString().also {
        providerPrefs.edit().putString("clientId",it).apply()
    }
    private val _lastProvider = MutableStateFlow(providerPrefs.getString("lastActive",null))
    val lastProvider: StateFlow<String?> = _lastProvider
    private val _sessions = MutableStateFlow<List<AgentSessionUi>>(emptyList())
    val sessions: StateFlow<List<AgentSessionUi>> = _sessions
    // Native T3 publishes Caffy badges through a separate desktop snapshot. A
    // confirmed controls.read is more authoritative when that snapshot lags.
    private data class VerifiedNativeCaffy(
        val mode: String?, val paused: Boolean, val onceOnly: Boolean,
        val intervalMinutes: Int?, val beginAt: Long?,
        val readAt: Long = System.currentTimeMillis()
    )
    private val verifiedNativeCaffy = Collections.synchronizedMap(mutableMapOf<String, VerifiedNativeCaffy>())
    /** Adds what this phone knows better than the PC's list. */
    private fun withLocalState(row: AgentSessionUi): AgentSessionUi {
        val session = if (row.unread == null && row.key in markedUnread) row.copy(unread = true) else row
        // The snapshot only lags briefly; after that it is the newer source again.
        val state = verifiedNativeCaffy[session.key]
            ?.takeIf { System.currentTimeMillis() - it.readAt < 60_000L } ?: return session
        return session.copy(caffyMode = state.mode, caffyPaused = state.paused,
            caffyOnceOnly = state.onceOnly, caffyIntervalMinutes = state.intervalMinutes,
            caffyBeginAt = state.beginAt)
    }
    private val _history = MutableStateFlow<List<AgentHistoryUi>>(emptyList())
    val history: StateFlow<List<AgentHistoryUi>> = _history
    private val _olderHistoryCursor = MutableStateFlow<String?>(null)
    val olderHistoryCursor: StateFlow<String?> = _olderHistoryCursor
    private val _archiveEnabled=MutableStateFlow(archivePrefs.getBoolean("enabled",false))
    val archiveEnabled:StateFlow<Boolean> = _archiveEnabled
    private val _archiveSearch=MutableStateFlow<List<Pair<String,AgentHistoryUi>>>(emptyList())
    val archiveSearch:StateFlow<List<Pair<String,AgentHistoryUi>>> = _archiveSearch
    fun setArchiveEnabled(enabled:Boolean){
        _archiveEnabled.value=enabled
        savedHistory.clear() // Saved again, now with (or without) the archive.
        archivePrefs.edit().putBoolean("enabled",enabled).apply()
    }
    private val _archiveQuery = MutableStateFlow("")
    suspend fun searchArchive(phrase: String) {
        // Record intent before dispatching to IO; worker startup itself can be
        // reordered, not just completion of the underlying SQLite search.
        _archiveQuery.value = phrase
        val results = kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (!_archiveEnabled.value || phrase.isBlank()) emptyList()
            else archive.search(phrase)
        }
        if (_archiveQuery.value == phrase) _archiveSearch.value = results
    }
    private val _historyNotice = MutableStateFlow<String?>(null)
    val historyNotice: StateFlow<String?> = _historyNotice
    private val _remoteQueue = MutableStateFlow<List<AgentQueuedUi>>(emptyList())
    val remoteQueue: StateFlow<List<AgentQueuedUi>> = _remoteQueue
    private val _selected = MutableStateFlow<String?>(null)
    val selected: StateFlow<String?> = _selected
    private val _outbox = MutableStateFlow<List<PendingAgentUi>>(emptyList())
    val outbox: StateFlow<List<PendingAgentUi>> = _outbox
    private val _status = MutableStateFlow<String>("")
    val status: StateFlow<String> = _status
    private val _historyLoading = MutableStateFlow(false)
    val historyLoading: StateFlow<Boolean> = _historyLoading
    private val lastBrowserLoadAttempt = Collections.synchronizedMap(mutableMapOf<String, Long>())
    private val _createdSessionKey = MutableStateFlow(providerPrefs.getString("lastCreatedSession", null))
    val createdSessionKey: StateFlow<String?> = _createdSessionKey
    private val _recoveredCreates = MutableStateFlow<List<RecoveredCapacityCreateUi>>(emptyList())
    val recoveredCreates: StateFlow<List<RecoveredCapacityCreateUi>> = _recoveredCreates

    init {
        synchronized(diskGuard) {
            loadOutbox()
            loadSessions()
            // A process can die after calling Hub, before persisting the result.
            // Such messages cannot safely be retransmitted without reconciliation.
            for (item in entries.values) {
                if (item.state == "InFlight") {
                    item.state = "Unknown"
                    // Resubmitted automatically with the same ID; the Hub dedupes it.
                    item.error = "App restarted mid-send; resending"
                }
            }
            if (outboxWritable) persistOutbox()
            publishOutbox()
        }
        scope.launch { splitOldHistory() }
        scope.launch {
            _createdSessionKey.collectLatest { id ->
                if (id != null) providerPrefs.edit().putString("lastCreatedSession", id).apply()
            }
        }
        scope.launch {
            signalR.hubAuthenticated.collectLatest { authenticated ->
                if (authenticated) {
                    // Durable messages first; the list doesn't wait for them.
                    scope.launch {
                        drain()
                        recoverCapacityCreate()
                    }
                    refresh()
                } else {
                    _status.value = "Offline; messages are saved on this device."
                }
            }
        }
        scope.launch {
            // Never collectLatest: the next push would cancel a refresh already in progress.
            signalR.agentEvents.collect { event ->
                when (event.get("method")?.asString) {
                    "providers.changed" -> scope.launch { queueRefresh(); drain() }
                    "session.changed" -> {
                        val summary = event.obj("payload")
                        val updated = summary?.let { parseSession(it) }
                        if (updated != null) {
                            val previous = _sessions.value.firstOrNull { it.key == updated.key }
                            // Some providers emit compact state-only deltas. Preserve
                            // identity/capabilities rather than briefly erasing the
                            // controls or changing a title to an opaque ID.
                            val preserved = updated.copy(
                                title = if (summary.has("title")) updated.title
                                    else previous?.title ?: updated.title,
                                kind = if (summary.has("kind")) updated.kind
                                    else previous?.kind ?: updated.kind,
                                conversation = updated.conversation ?: previous?.conversation,
                                modes = if (updated.modes.isNotEmpty()) updated.modes
                                    else previous?.modes.orEmpty(),
                                capabilities = if (updated.capabilities.isNotEmpty()) updated.capabilities
                                    else previous?.capabilities.orEmpty(),
                                attention = if (summary.has("attention")) updated.attention
                                    else previous?.attention ?: updated.attention,
                                unread = updated.unread ?: previous?.unread,
                                parentId = if (summary.has("parent")) updated.parentId else previous?.parentId,
                                visibilityHidden = if (summary.has("visibility")) updated.visibilityHidden else previous?.visibilityHidden,
                                visibilityHiddenAt = if (summary.has("visibility")) updated.visibilityHiddenAt else previous?.visibilityHiddenAt,
                                visibilitySnoozedUntil = if (summary.has("visibility")) updated.visibilitySnoozedUntil else previous?.visibilitySnoozedUntil,
                                visibilitySnoozedAt = if (summary.has("visibility")) updated.visibilitySnoozedAt else previous?.visibilitySnoozedAt,
                                visibilityCreatedAt = if (summary.has("visibility")) updated.visibilityCreatedAt else previous?.visibilityCreatedAt,
                                settled = if (summary.has("visibility")) updated.settled else previous?.settled ?: false,
                                pinned = if (summary.has("visibility")) updated.pinned else previous?.pinned ?: false,
                                sortAt = if (summary.has("visibility")) updated.sortAt else previous?.sortAt,
                                returnMarker = if (summary.has("visibility")) updated.returnMarker else previous?.returnMarker,
                                caffyMode = if (summary.has("visibility")) updated.caffyMode else previous?.caffyMode,
                                caffyPaused = if (summary.has("visibility")) updated.caffyPaused else previous?.caffyPaused ?: false,
                                caffyOnceOnly = if (summary.has("visibility")) updated.caffyOnceOnly else previous?.caffyOnceOnly ?: false,
                                caffyIntervalMinutes = if (summary.has("visibility")) updated.caffyIntervalMinutes else previous?.caffyIntervalMinutes,
                                caffyBeginAt = if (summary.has("visibility")) updated.caffyBeginAt else previous?.caffyBeginAt,
                                borderColor = if (summary.has("visibility")) updated.borderColor else previous?.borderColor,
                                conversationFull = if (summary.has("visibility")) updated.conversationFull else previous?.conversationFull ?: false,
                                verificationPending = if (summary.has("visibility")) updated.verificationPending else previous?.verificationPending ?: false,
                                workspace = if (summary.has("workspace")) updated.workspace else previous?.workspace,
                                reachability = if (summary.obj("state")?.has("reachability") == true)
                                    updated.reachability else previous?.reachability ?: updated.reachability,
                                lastActivityAt = if (summary.has("lastActivityAt") ||
                                    summary.obj("state")?.has("activityAt") == true) updated.lastActivityAt else previous?.lastActivityAt,
                                turnStartedAt = if (summary.obj("state")?.has("turnStartedAt") == true ||
                                    summary.has("turnStartedAt")) updated.turnStartedAt else previous?.turnStartedAt,
                                activityText = if (summary.obj("state")?.has("activityText") == true ||
                                    summary.has("activityText")) updated.activityText else previous?.activityText,
                                activity = if (summary.obj("state")?.has("activity") == true)
                                    updated.activity else previous?.activity ?: updated.activity,
                                confidence = if (summary.obj("state")?.has("confidence") == true)
                                    updated.confidence else previous?.confidence ?: updated.confidence
                            )
                            _sessions.value = if (previous == null) listOf(preserved) + _sessions.value
                                else _sessions.value.map { if (it.key == updated.key) preserved else it }
                            val current = _selected.value
                            val now = System.currentTimeMillis()
                            // Skipped right after any other read, such as the screen's own poll:
                            // a working native thread changes every second.
                            val pace = if ((previous ?: updated).kind == "t3/thread") 3_000L else 900L
                            if (onScreen && current == updated.key && now - lastHistoryReadAt > pace) {
                                lastHistoryReadAt = now
                                scope.launch { select(current, reload = true) }
                            }
                        }
                    }
                    "session.item" -> applyLiveItem(event.obj("payload"))
                    "operation.changed" -> {
                        val payload = event.get("payload")?.takeIf { it.isJsonObject }?.asJsonObject
                        val id = payload?.str("clientRequestId")
                        var nativeRefreshKey: String? = null
                        if (id != null) synchronized(diskGuard) {
                            val item = entries[id]
                            val state = payload.str("state")
                            if (item != null && state in listOf("Delivered","Failed","Unknown","Accepted","Queued")) {
                                // A late Accepted event must not undo proof from native history.
                                if (item.state != "Delivered" || state == "Delivered") {
                                    item.state = state!!
                                    item.operationId = payload.str("id")
                                    item.error = payload.str("error")
                                    if (outboxWritable) persistOutbox()
                                    publishOutbox()
                                }
                                if (item.kind == "t3/thread" && state == "Accepted" &&
                                    _selected.value == "t3:${item.target}") {
                                    nativeRefreshKey = "t3:${item.target}"
                                }
                            }
                        }
                        // Native Accepted is a durable, committed user turn. Fetch it now
                        // instead of waiting for the 1-2s UI poll or a model reply.
                        nativeRefreshKey?.let { key -> scope.launch { select(key, reload = true, fresh = true) } }
                    }
                    "resync.required" -> scope.launch { queueRefresh() }
                }
            }
        }
        scope.launch {
            while (true) {
                delay(120_000)
                if (signalR.hubAuthenticated.value && onScreen && _selected.value != null) watchSelection()
            }
        }
        // Independent delivery clock: a slow catalog refresh or status poll must
        // never monopolize a brief cellular connection window.
        scope.launch {
            while (true) {
                delay(6_000)
                if (signalR.hubAuthenticated.value) {
                    try { drain() } catch (e: Exception) {
                        Log.w("GenericAgents", "Outbox drain will retry", e)
                    }
                }
            }
        }
        scope.launch {
            while (true) {
                delay(30_000)
                if (signalR.hubAuthenticated.value) refresh()
            }
        }
        scope.launch {
            while (true) {
                delay(30_000)
                if (signalR.hubAuthenticated.value) {
                    try { reconcileAccepted() } catch (e: Exception) {
                        Log.w("GenericAgents", "Receipt reconciliation will retry", e)
                    }
                }
            }
        }
    }
    private fun JsonObject.str(key: String): String? =
        get(key)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }
    private fun JsonObject.obj(key: String): JsonObject? =
        get(key)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.array(key: String): JsonArray? =
        get(key)?.takeIf { it.isJsonArray }?.asJsonArray
    private fun JsonObject.flag(key: String): Boolean =
        get(key)?.let { runCatching { it.asBoolean }.getOrDefault(false) } ?: false
    private fun JsonObject.strings(key: String): List<String> =
        array(key)?.mapNotNull { runCatching { it.asString }.getOrNull() } ?: emptyList()
    private fun JsonElement.asObjectOrNull(): JsonObject? = if (isJsonObject) asJsonObject else null

    /** Last T3 catalog seen, so the New thread sheet opens instantly; refresh with [nativeCatalog]. */
    fun cachedNativeCatalog(): NativeCatalogUi? =
        providerPrefs.getString("nativeCatalog", null)?.let { raw ->
            runCatching { parseNativeCatalog(JsonParser.parseString(raw).asJsonObject) }.getOrNull()
        }

    /**
     * Live source-owned T3 project/model/effort options, never Android guesswork.
     * Runs in the client's scope: closing the sheet mid-fetch must not discard the reply, or the
     * cached list would never move on. A reply without models is an error and keeps the last list.
     */
    suspend fun nativeCatalog(): NativeCatalogUi = scope.async {
        val response = signalR.agentCall("t3.catalog").asJsonObject
        val catalog = parseNativeCatalog(response)
        check(catalog.models.isNotEmpty()) { "T3 reported no available models" }
        providerPrefs.edit().putString("nativeCatalog", response.toString()).apply()
        catalog
    }.await()

    /** Star/unstar a model in T3's shared favorites (same list the desktop picker uses). */
    suspend fun setModelFavorite(model: NativeModelUi, favorite: Boolean) {
        signalR.agentCall("t3.model.favorite", mapOf("instanceId" to model.instanceId,
            "model" to model.slug, "favorite" to favorite))
    }

    private fun parseNativeCatalog(response: JsonObject): NativeCatalogUi {
        val projects = response.array("projects")?.mapNotNull { el ->
            val p = el.asObjectOrNull() ?: return@mapNotNull null
            val id = p.str("id") ?: return@mapNotNull null
            val selection = p.obj("defaultModelSelection")
            NativeProjectUi(id, p.str("title") ?: id, p.str("workspaceRoot").orEmpty(),
                selection?.str("instanceId"), selection?.str("model"),
                selection?.array("options")?.firstOrNull()?.asObjectOrNull()?.str("value"))
        }.orEmpty()
        val models = response.array("models")?.mapNotNull { el ->
            val m = el.asObjectOrNull() ?: return@mapNotNull null
            val id = m.str("instanceId") ?: return@mapNotNull null
            val slug = m.str("slug") ?: return@mapNotNull null
            NativeModelUi(id, slug, m.str("provider").orEmpty(), m.str("label") ?: slug,
                m.str("effortId"),
                m.array("efforts")?.mapNotNull { option ->
                    val o = option.asObjectOrNull() ?: return@mapNotNull null
                    val value = o.str("id") ?: return@mapNotNull null
                    value to (o.str("label") ?: value)
                }.orEmpty(), m.flag("favorite"))
        }.orEmpty()
        return NativeCatalogUi(projects, models, response.flag("nativeModelSelectionReady"))
    }

    suspend fun createNativeProject(name: String): NativeProjectUi {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty() && trimmed.length <= 80 &&
            !trimmed.contains('/') && !trimmed.contains('\\')) { "Invalid project name" }
        val result = signalR.agentCall("t3.project.create", mapOf("name" to trimmed)).asJsonObject
        val id = result.str("id") ?: error("T3 project creation returned no ID; verify before retrying")
        return NativeProjectUi(id, result.str("title") ?: trimmed, result.str("workspaceRoot").orEmpty())
    }

    /** Display human-readable history only. T3's native.turn_item is transport
     * metadata, not chat content; never stringify it into the conversation. */
    private fun historyContent(row: JsonObject): String {
        val parts = row.array("parts")?.mapNotNull { it.asObjectOrNull() }.orEmpty()
        val readable = parts.mapNotNull { part ->
            part.str("markdown") ?: part.str("text") ?: part.str("summary")
                ?: part.str("label")
        }.filter(String::isNotBlank)
        // Agents often end with blank lines, which would leave gaps in the chat.
        if (readable.isNotEmpty()) return readable.joinToString("\n").trimEnd()
        // Some older T3 bridges provide text only inside the native item.
        return parts.mapNotNull { part ->
            if (part.str("type") != "native.turn_item") return@mapNotNull null
            part.obj("item")?.let { it.str("text") ?: it.str("markdown") }
                ?.takeIf(String::isNotBlank)
        }.joinToString("\n")
    }

    private fun parseHistoryRow(element: JsonElement): AgentHistoryUi? {
        val row = element.asObjectOrNull() ?: return null
        val id = row.str("id") ?: return null
        return AgentHistoryUi(id, row.str("kind") ?: "Notice", historyContent(row),
            row.str("completeness") != "Full",
            row.get("revision")?.let { runCatching { it.asLong }.getOrNull() } ?: 1L,
            row.flag("streaming"), row.str("at"),
            row.array("parts")?.mapNotNull { it.asObjectOrNull() }
                ?.firstOrNull { it.str("type") == "question" }?.let(::parseQuestion),
            approval = row.array("parts")?.mapNotNull { it.asObjectOrNull() }
                ?.firstOrNull { it.str("type") == "approval" }?.let(::parseApproval))
    }
    private fun parseApproval(part: JsonObject): AgentApprovalUi? {
        val options = part.array("options")?.mapNotNull { raw ->
            val o = raw.asObjectOrNull() ?: return@mapNotNull null
            AgentApprovalOptionUi(o.str("decision") ?: return@mapNotNull null,
                o.str("label") ?: return@mapNotNull null, o.str("warning").orEmpty())
        }.orEmpty()
        return AgentApprovalUi(part.str("requestId") ?: return null, part.str("title") ?: "Use a tool",
            part.str("detail").orEmpty(), part.str("reason").orEmpty(), options)
    }
    private fun parseQuestion(part: JsonObject): AgentQuestionUi? {
        val requestId = part.str("requestId") ?: return null
        val questions = part.array("questions")?.mapNotNull { raw ->
            val q = raw.asObjectOrNull() ?: return@mapNotNull null
            AgentQuestionItemUi(q.str("id") ?: return@mapNotNull null, q.str("question").orEmpty(),
                q.flag("multiSelect"), q.array("options")?.mapNotNull { option ->
                    val o = option.asObjectOrNull() ?: return@mapNotNull null
                    val label = o.str("label") ?: return@mapNotNull null
                    AgentQuestionOptionUi(label, o.str("value") ?: label, o.str("description").orEmpty())
                }.orEmpty(),
                q.get("required")?.takeIf { it.isJsonPrimitive }?.asBoolean,
                q.get("minSelections")?.takeIf { it.isJsonPrimitive }?.asInt,
                q.flag("choicesOnly"), q.str("initialAnswer"))
        }.orEmpty()
        return if (questions.isEmpty()) null
            else AgentQuestionUi(requestId, questions, part.flag("needsAnswer"))
    }
    /** Messages the offline archive has for a conversation; empty when archiving is off. */
    private suspend fun archived(key: String): List<AgentHistoryUi> =
        if (!_archiveEnabled.value) emptyList() else withContext(Dispatchers.IO) {
            runCatching { archive.read(key, 500) }.getOrDefault(emptyList())
        }
    /** What the open conversation shows: the loaded messages, preceded by [archived] ones that aren't
     * loaded. The archive must never replace what was just downloaded. */
    private fun shownHistory(key: String, archived: List<AgentHistoryUi>): List<AgentHistoryUi> {
        val current = historyCache[key].orEmpty()
        val known = current.mapTo(HashSet()) { stableId(it.id) }
        // The archive may hold several numbered copies of one browser message.
        return archived.filterNot { stableId(it.id) in known }
            .asReversed().distinctBy { stableId(it.id) to it.text }.asReversed() + current
    }
    /** Browser chat IDs ("dom:turn:role:index") are renumbered as the chat grows; turn and role stay. */
    private fun stableId(id: String) = if (id.startsWith("dom:")) id.substringBeforeLast(':') else id

    /** Collapses the transport states into the few the user cares about. */
    private fun phaseOf(it: SavedAgentRequest) = when {
        it.state == "Delivered" -> "delivered"
        it.state in listOf("Accepted", "Queued") -> "sent"
        it.state == "Failed" -> "failed"
        // Past the Hub's journal window nothing resolves an Unknown by itself anymore.
        it.state == "Unknown" && System.currentTimeMillis() - it.createdAt >= SAFE_RESUBMIT_WINDOW_MS -> "failed"
        else -> "sending" // Pending/Blocked/InFlight, or Unknown being auto-retried/reconciled
    }
    private fun publishOutbox() {
        pruneOutbox()
        _outbox.value = entries.values.sortedByDescending { it.createdAt }.map {
            PendingAgentUi(it.id, it.target, it.message, it.state, it.error, it.createdAt,
                it.targetType=="address" && it.stableRecipientJson.isNullOrBlank(),
                it.provider, it.targetType, phaseOf(it))
        }
    }
    /** Finished receipts are history, not outbox content. Without this the outbox
     * eventually hit its 1000-entry cap and refused every new message. Delivered drops
     * after an hour; a PC-accepted send after a day (T3's own queue owns it by then);
     * failures stay a week so they can't vanish unseen. Caller holds diskGuard. */
    private fun pruneOutbox() {
        val now = System.currentTimeMillis()
        val stale = entries.values.filter {
            val age = now - it.createdAt
            when (it.state) {
                "Delivered" -> age > 3_600_000L
                "Accepted", "Queued" -> age > 24 * 3_600_000L
                "Failed", "Unknown" -> age > 7 * 24 * 3_600_000L
                else -> false
            }
        }
        if (stale.isEmpty()) return
        stale.forEach { entries.remove(it.id) }
        if (outboxWritable) runCatching { persistOutbox() }
    }
    private fun loadOutbox() {
        if (!disk.baseFile.exists()) return
        try {
            if (disk.baseFile.length() > 2 * 1024 * 1024) throw IllegalStateException("Outbox too large")
            val root = disk.openRead().bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
            if (root.get("version")?.asInt != 1) throw IllegalStateException("Unsupported outbox format")
            root.array("items")?.forEach { row ->
                val item = gson.fromJson(row, SavedAgentRequest::class.java)
                if (item.id.isNotBlank() && entries.size < 1000) entries[item.id] = item
            }
        } catch (e: Exception) {
            Log.e("GenericAgents", "Preserving unreadable outbox", e)
            _status.value = "Local outbox damaged. Original preserved; sending disabled."
            outboxWritable = false
            _status.value = "Local outbox unreadable; messages cannot be queued or sent until manually repaired."
        }
    }
    private fun persistOutbox() {
        check(outboxWritable) { "Outbox file damaged; original preserved" }
        val snapshot = JsonObject().also {
            it.addProperty("version", 1)
            it.add("items", gson.toJsonTree(entries.values.toList()))
        }
        val encoded = gson.toJson(snapshot).toByteArray(Charsets.UTF_8)
        require(encoded.size <= 2 * 1024 * 1024) { "Outbox capacity exceeded" }
        val stream = disk.startWrite()
        try {
            stream.write(encoded)
            disk.finishWrite(stream)
        } catch (e: Exception) {
            disk.failWrite(stream)
            throw e
        }
    }
    private fun loadSessions() {
        if (!sessionDisk.baseFile.exists()) return
        try {
            if (sessionDisk.baseFile.length() > 2 * 1024 * 1024) return
            val rows = sessionDisk.openRead().bufferedReader().use {
                JsonParser.parseReader(it).asJsonArray
            }
            _sessions.value = rows.take(1500).mapNotNull {
                runCatching { gson.fromJson(it,AgentSessionUi::class.java) }.getOrNull()
            }
        } catch (e: Exception) { Log.w("GenericAgents", "Offline session listing unavailable", e) }
    }
    private fun saveSessions() {
        try {
            val encoded=gson.toJson(_sessions.value.take(1500)).toByteArray(Charsets.UTF_8)
            if (encoded.size>2*1024*1024) return
            val stream=sessionDisk.startWrite()
            try {stream.write(encoded);sessionDisk.finishWrite(stream)}
            catch (e: Exception) {sessionDisk.failWrite(stream);throw e}
        } catch (e: Exception) {Log.w("GenericAgents","Session cache write failed",e)}
    }
    private fun historyFile(key: String) = AtomicFile(File(historyDir,
        MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".json"))
    /** Finished messages only: offline, a reply still being written would look "writing" forever. */
    private fun offlineRows(rows: List<AgentHistoryUi>) = rows.filterNot { it.streaming }.takeLast(200)
    private fun contentHash(rows: List<AgentHistoryUi>) = rows.map { it.copy(revision = 0) }.hashCode()
    private fun parseSaved(rows: JsonElement): List<AgentHistoryUi> = rows.asJsonArray.mapNotNull {
        runCatching { gson.fromJson(it, AgentHistoryUi::class.java) }.getOrNull()
    }
    /** Reads a conversation's offline copy, the first time it is opened. */
    private suspend fun loadOffline(key: String) = withContext(Dispatchers.IO) {
        if (!offlineLoaded.add(key)) return@withContext
        val file = historyFile(key)
        if (!file.baseFile.exists()) return@withContext
        runCatching {
            val saved = file.openRead().bufferedReader().use { parseSaved(JsonParser.parseReader(it)) }
            synchronized(historyCache) {
                // Already read from the PC: these rows may not connect to that page.
                if (historyOlderCursors.containsKey(key)) return@synchronized
                val live = historyCache[key].orEmpty()
                val ids = live.mapTo(HashSet()) { it.id }
                historyCache[key] = saved.filterNot { it.id in ids } + live
                savedHistory[key] = contentHash(saved)
            }
        }.onFailure { Log.w("GenericAgents", "Offline copy unavailable", it) }
    }
    private fun writeOffline(key: String, rows: List<AgentHistoryUi>) = synchronized(historyDir) {
        historyDir.mkdirs()
        val file = historyFile(key)
        val added = !file.baseFile.exists()
        val stream = file.startWrite()
        try {
            stream.write(gson.toJson(rows).toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        if (added) historyDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(64)?.forEach { it.delete() }
    }
    /** Earlier versions kept every conversation in one file. */
    private fun splitOldHistory() {
        if (!oldHistoryFile.exists()) return
        runCatching {
            val root = oldHistoryFile.bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
            for ((key, rows) in root.entrySet())
                if (!historyFile(key).baseFile.exists()) writeOffline(key, offlineRows(parseSaved(rows)))
        }.onFailure { Log.w("GenericAgents", "Earlier offline copies not carried over", it) }
        oldHistoryFile.delete()
    }
    /** Whether the selected conversation is visible; only then is it watched and re-read on changes. */
    @Volatile private var onScreen = false
    fun setOnScreen(visible: Boolean) {
        if (onScreen == visible) return
        onScreen = visible
        if (signalR.hubAuthenticated.value) scope.launch { watchSelection() }
    }
    /** One at a time, so the last call always sends the current state. */
    private suspend fun watchSelection() = watchMutex.withLock {
        val key=_selected.value.takeIf { onScreen }
        val session=_sessions.value.firstOrNull {it.key==key}
        runCatching {
            signalR.agentCall("sessions.watch",mapOf("sessions" to (
                if(session==null) emptyList() else listOf(mapOf(
                    "provider" to session.provider,"id" to session.id)))))
        }.onFailure {Log.d("GenericAgents","Watch unavailable: ${it.message}")}
    }
    /** Live streams and history reads use different revision counters: a finished
     * (non-streaming) item always wins; between two streaming copies the longer text wins. */
    private fun newer(prev: AgentHistoryUi, item: AgentHistoryUi): Boolean = when {
        prev.streaming && !item.streaming -> true
        !prev.streaming && item.streaming -> false
        prev.streaming -> item.text.length >= prev.text.length
        else -> prev.revision <= item.revision
    }

    /** The newer copy of each page row, in the page's own order. A row whose content didn't change
     * stays the same object (every T3 event ticks its revision), so nothing is redrawn or saved for it. */
    private fun freshest(loaded: List<AgentHistoryUi>, page: List<AgentHistoryUi>): List<AgentHistoryUi> {
        val known = loaded.associateBy { it.id }
        return page.map { row ->
            known[row.id]?.takeIf { !newer(it, row) || it == row.copy(revision = it.revision) } ?: row
        }
    }
    /** Where a native page continues the loaded rows without a gap, or -1. Without a cursor, rows from
     * disk or a trimmed list restart together with it. A live push alone doesn't connect either:
     * messages before it may be missing. A reply last seen unfinished has moved past this page: it
     * has to be fetched again. Caller holds [historyCache]. */
    private fun nativeOverlap(key: String, loaded: List<AgentHistoryUi>, page: List<AgentHistoryUi>): Int {
        val overlap = loaded.indexOfFirst { it.id == page.first().id }
        return if (overlap >= 0 && historyOlderCursors.containsKey(key) &&
            overlap <= loaded.indexOfLast { it.id == pageEnds[key] } &&
            loaded.take(overlap).none { it.streaming }) overlap else -1
    }
    /** Puts the latest page into the loaded rows. For [native] threads T3 is authoritative: rows it
     * no longer returns are gone (rolled back), and rows from before a possible gap are dropped, since
     * "Load earlier" fetches them again. A browser chat can't be paged, so its older rows stay.
     * [connected] is false when the page starts at a row we never had; [start] is what was loaded when
     * the read began. */
    private fun mergeLatest(cached: List<AgentHistoryUi>, page: List<AgentHistoryUi>, older: String?,
                            connected: Boolean, native: Boolean,
                            start: Set<AgentHistoryUi>): List<AgentHistoryUi> {
        val wholeThread = native && older == null
        if (page.isEmpty() && !wholeThread) return cached
        val ids = page.mapTo(HashSet()) { it.id }
        // Drop the old copy of renumbered browser messages.
        val stable = page.mapTo(HashSet()) { stableId(it.id) }
        val loaded = cached.filter { it.id in ids || stableId(it.id) !in stable }
        val last = loaded.indexOfLast { it.id in ids }
        // Replies pushed while the read was running can be ahead of the page.
        val ahead = loaded.drop(last + 1).filter {
            if (it in start) !native && last >= 0 else it.streaming || last >= 0
        }
        val before = when {
            wholeThread || (native && !connected) -> emptyList()
            connected -> loaded.takeWhile { it.id != page.first().id }
            else -> loaded.take(last + 1).ifEmpty { loaded - ahead.toSet() }
        }
        return before.filterNot { it.id in ids } + freshest(loaded, page) + ahead
    }
    /** Puts an earlier page in front of the loaded rows (or over the part it overlaps). */
    private fun mergeEarlier(loaded: List<AgentHistoryUi>, page: List<AgentHistoryUi>): List<AgentHistoryUi> {
        if (page.isEmpty()) return loaded
        val ids = page.mapTo(HashSet()) { it.id }
        val start = loaded.indexOfFirst { it.id == page.first().id }.coerceAtLeast(0)
        return loaded.take(start) + freshest(loaded, page) + loaded.drop(start).filterNot { it.id in ids }
    }

    /** Hub `session.item` push: the in-progress assistant reply (full text so far) for a
     * watched session. Upserted into the open timeline; a final push triggers a canonical read. */
    private fun applyLiveItem(payload: JsonObject?) {
        val ref = payload?.obj("session") ?: return
        val key = "${ref.str("provider") ?: return}:${ref.str("id") ?: return}"
        val raw = payload.obj("item") ?: return
        val id = raw.str("id") ?: return
        val streaming = raw.flag("streaming")
        val item = AgentHistoryUi(id, raw.str("kind") ?: "Assistant", historyContent(raw),
            raw.str("completeness") != "Full",
            raw.get("revision")?.let { runCatching { it.asLong }.getOrNull() } ?: 1L,
            streaming, raw.str("at"))
        synchronized(historyCache) {
            val list = historyCache[key].orEmpty()
            val prev = list.firstOrNull { it.id == id }
            if (prev != null && !newer(prev, item)) return@synchronized null
            (if (prev == null) list + item else list.map { if (it.id == id) item else it })
                .also { historyCache[key] = it }
        } ?: return
        payload.str("activityAt")?.let { at ->
            _sessions.value = _sessions.value.map { if (it.key == key) it.copy(lastActivityAt = at) else it }
        }
        ifOpen(key) {
            // Keep archived rows shown above the live ones.
            _history.value = shownHistory(key, _history.value)
            if (!streaming) scope.launch { select(key, reload = true, fresh = true) }
        }
    }

    private fun parseSession(obj: JsonObject): AgentSessionUi? {
        val ref = obj.obj("ref") ?: return null
        val provider = ref.str("provider") ?: return null
        val id = ref.str("id") ?: return null
        return AgentSessionUi(provider, id, obj.str("title") ?: id,
            obj.str("kind") ?: "session", obj.obj("state")?.str("activity") ?: "Unknown",
            obj.obj("state")?.str("confidence") ?: "Unknown",
            obj.str("conversation"), obj.strings("deliveryModes"), obj.strings("capabilities"),
            obj.str("attention") ?: "None",
            obj.get("unread")?.takeIf { it.isJsonPrimitive }?.let {
                runCatching { it.asBoolean }.getOrNull()
            }, obj.obj("parent")?.str("id"),
            obj.obj("state")?.str("reachability") ?: "Unknown",
            obj.obj("state")?.str("activityAt") ?: obj.str("lastActivityAt"),
            obj.obj("visibility")?.get("hidden")?.let { runCatching { it.asBoolean }.getOrNull() },
            obj.obj("visibility")?.get("hiddenAt")?.let { runCatching { it.asLong }.getOrNull() },
            obj.obj("visibility")?.get("snoozedUntil")?.let { runCatching { it.asLong }.getOrNull() },
            obj.obj("visibility")?.get("snoozedAt")?.let { runCatching { it.asLong }.getOrNull() },
            obj.obj("visibility")?.get("createdAt")?.let { runCatching { it.asLong }.getOrNull() },
            obj.get("createdAt")?.let { runCatching { it.asLong }.getOrNull() },
            obj.str("workspace"),
            obj.obj("state")?.str("turnStartedAt") ?: obj.str("turnStartedAt"),
            obj.obj("state")?.str("activityText") ?: obj.str("activityText"),
            obj.obj("visibility")?.flag("settled") ?: false,
            obj.obj("visibility")?.flag("pinned") ?: false,
            obj.obj("visibility")?.get("sortAt")?.let { runCatching { it.asLong }.getOrNull() },
            obj.obj("visibility")?.str("returnMarker"),
            obj.obj("visibility")?.str("caffyMode"),
            obj.obj("visibility")?.flag("caffyPaused") ?: false,
            obj.obj("visibility")?.flag("caffyOnceOnly") ?: false,
            obj.obj("visibility")?.get("caffyIntervalMinutes")?.let { runCatching { it.asInt }.getOrNull() },
            obj.obj("visibility")?.get("caffyBeginAt")?.let { runCatching { it.asLong }.getOrNull() },
            obj.obj("visibility")?.str("borderColor"),
            obj.obj("visibility")?.flag("conversationFull") ?: false,
            obj.obj("visibility")?.flag("verificationPending") ?: false)
    }

    /** When true, the catalog also loads settled/snoozed native threads (off by default: there are hundreds). */
    @Volatile var includeSettled = false

    private val _settledChildren = MutableStateFlow<List<AgentSessionUi>>(emptyList())
    /** Settled subagents of native threads, so the list can offer them under their parent.
     * Kept apart from [sessions], which leaves settled threads out. */
    val settledChildren: StateFlow<List<AgentSessionUi>> = _settledChildren
    @Volatile private var settledChildrenAt = 0L

    /** Reload [settledChildren]; waits so it runs at most every 30s. Cancel and call again freely. */
    suspend fun refreshSettledChildren() = withContext(Dispatchers.IO) {
        delay((settledChildrenAt + 30_000L - System.currentTimeMillis()).coerceIn(1_000L, 30_000L))
        try {
            val found = LinkedHashMap<String, AgentSessionUi>()
            var cursor: String? = null
            for (pageIndex in 0 until 20) {
                val params = mutableMapOf<String, Any>("clientId" to clientId, "limit" to 500,
                    "kinds" to listOf("t3/thread"), "includeSettled" to true)
                cursor?.let { params["page"] = it }
                val page = signalR.agentCall("sessions.list", params).asJsonObject
                page.array("items")?.forEach { item ->
                    val s = item.asObjectOrNull()?.let { parseSession(it) } ?: return@forEach
                    if (s.settled && s.parentId != null) found[s.key] = s
                }
                val next = page.str("next")
                if (next.isNullOrBlank() || next == cursor) break
                cursor = next
            }
            _settledChildren.value = found.values.sortedByDescending { it.sortAt ?: it.createdAt ?: 0L }
            settledChildrenAt = System.currentTimeMillis()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d("GenericAgents", "Settled subagents not loaded", e)
        }
    }

    /** Refresh for a pushed event: a burst shares the one refresh that hasn't started yet. */
    private suspend fun queueRefresh() {
        if (refreshQueued.compareAndSet(false, true)) refresh()
    }

    suspend fun refresh() = withContext(Dispatchers.IO) { refreshMutex.withLock {
        refreshQueued.set(false)
        if (!signalR.hubAuthenticated.value) return@withLock
        try {
            val rows = signalR.agentCall("providers.list").asJsonArray
            _providers.value = rows.mapNotNull { item ->
                val p = item.asObjectOrNull() ?: return@mapNotNull null
                val id = p.str("id") ?: return@mapNotNull null
                AgentProviderUi(id, p.str("name") ?: id, p.flag("enabled"), p.flag("active"),
                    p.strings("capabilities"),p.strings("kinds"))
            }
            _providers.value.firstOrNull {it.active}?.let {
                _lastProvider.value=it.id
                providerPrefs.edit().putString("lastActive",it.id).apply()
            }
            // Publish each page as it arrives. Waiting for the entire desktop
            // catalog makes the AI screen appear empty if any later page stalls.
            // The first page also carries cached entries until traversal finishes.
            val collected = LinkedHashMap<String, AgentSessionUi>()
            val cursors = HashSet<String>()
            var cursor: String? = null
            var warning: String? = null
            var complete = false
            for (pageIndex in 0 until 20) {
                val params = mutableMapOf<String, Any>("clientId" to clientId, "limit" to 100)
                if (includeSettled) params["includeSettled"] = true
                cursor?.let { params["page"] = it }
                val page = try {
                    signalR.agentCall("sessions.list", params).asJsonObject
                } catch (e: Exception) {
                    warning = "Session catalog partially refreshed (${collected.size} loaded): ${e.message}"
                    break
                }
                page.array("items")?.forEach { item ->
                    val session = item.asObjectOrNull()?.let { parseSession(it) } ?: return@forEach
                    collected[session.key] = withLocalState(session)
                }
                _sessions.value = (collected.values +
                    _sessions.value.filterNot { collected.containsKey(it.key) }).toList()
                if (pageIndex == 0) saveSessions()
                warning = page.str("warning") ?: warning
                val next = page.str("next")
                if (next.isNullOrBlank() || !cursors.add(next)) {
                    complete = next.isNullOrBlank()
                    break
                }
                cursor = next
            }
            // The open conversation stays, even when settled threads are not being listed.
            if (complete) {
                val open = _sessions.value.firstOrNull {
                    it.key == _selected.value && !collected.containsKey(it.key) }
                _sessions.value = collected.values.toList() + listOfNotNull(open)
                // It was settled, archived or deleted on the PC: show its real state, or drop it.
                if (open != null && refreshExactSession(open.key) == null)
                    _sessions.value = _sessions.value.filterNot { it.key == open.key }
            }
            if (collected.isNotEmpty()) saveSessions()
            if (!complete && warning.isNullOrBlank())
                warning = "Session catalog is incomplete; showing cached conversations too."
            watchSelection()
            _status.value = warning ?: ""
        } catch (e: Exception) {
            _status.value = "Provider refresh failed: ${e.message}"
        }
    } }
    /** Resolve an exact session independently of the paginated catalog.
     * Useful immediately after Create, while the desktop publication catches up. */
    suspend fun ensureSession(key: String): Boolean {
        if (_sessions.value.any { it.key == key }) return true
        if (!signalR.hubAuthenticated.value) return false
        val parts = key.split(':', limit = 2)
        if (parts.size != 2 || parts.any { it.isBlank() }) return false
        return try {
            val result = signalR.agentCall("sessions.get", mapOf(
                "session" to mapOf("provider" to parts[0], "id" to parts[1])
            )).asJsonObject
            val row = parseSession(result) ?: return false
            _sessions.value = listOf(row) + _sessions.value.filterNot { it.key == row.key }
            saveSessions()
            true
        } catch (e: Exception) {
            Log.d("GenericAgents", "Exact session lookup not yet available: $key", e)
            false
        }
    }
    /** Update just one session: polling the complete 500+ session catalog would delay
     * conversation reads. Null when the PC no longer has it; the known row when it can't say. */
    private suspend fun refreshExactSession(key: String): AgentSessionUi? {
        val known = _sessions.value.firstOrNull { it.key == key } ?: return null
        return try {
            val result = signalR.agentCall("sessions.get", mapOf(
                "session" to mapOf("provider" to known.provider, "id" to known.id)
            )).asJsonObject
            val updated = withLocalState(parseSession(result) ?: return known)
            _sessions.value = _sessions.value.map { if (it.key == key) updated else it }
            updated
        } catch (e: Exception) {
            Log.d("GenericAgents", "Exact session state not available: $key", e)
            if (e.message?.contains("NotFound") == true) null else known
        }
    }

    /** Opens a conversation, or with [reload] re-reads the open one. [fresh] also repeats a read that
     * was already running, for when it may have missed something new. */
    suspend fun select(key: String?, reload: Boolean = false, fresh: Boolean = false) {
        // Polls and pushes only ever update the conversation that is still open.
        if (reload && _selected.value != key) return
        if (!reload) {
            val cached = key?.let { historyCache[it] }.orEmpty()
            val previous = synchronized(openGuard) {
                _selected.value.also {
                    _selected.value = key
                    _history.value = cached
                    _remoteQueue.value = emptyList()
                    _olderHistoryCursor.value = key?.let { historyOlderCursors[it] }
                    // Loading state is shown by the header/progress bar; notices are for problems only.
                    _historyLoading.value = key != null && signalR.hubAuthenticated.value
                    _historyNotice.value = null
                }
            }
            key?.let(markedUnread::remove)
            opening = key
            // Only the open conversation keeps every page the user loaded.
            if (previous != null && previous != key) synchronized(historyCache) {
                val rows = historyCache[previous].orEmpty()
                if (rows.size > 500) {
                    historyCache[previous] = rows.takeLast(500)
                    historyOlderCursors.remove(previous)
                }
            }
            if (key != null) loadOffline(key)
            // Until the first read (or while offline) the archive can fill in more.
            if (key != null && !(key.startsWith("t3:thread:") && historyOlderCursors.containsKey(key))) {
                val archived = archived(key)
                ifOpen(key) { _history.value = shownHistory(key, archived) }
            }
        }
        if (key == null || !signalR.hubAuthenticated.value) {
            _historyLoading.value = false
            if (key == null && signalR.hubAuthenticated.value) watchSelection()
            return
        }
        // Screens call this on the UI thread; parsing and merging would make it stutter.
        withContext(Dispatchers.IO) { read(key, reload, fresh) }
    }
    /** The part of [select] that talks to the PC. */
    private suspend fun read(key: String, reload: Boolean, fresh: Boolean) {
        // A poll never piles onto a read that is still running for the same conversation.
        // Asking for the re-read comes first, so a read finishing right now can't miss it.
        if (reload && fresh) rereads.add(key)
        if (reload && (historyReads[key] ?: 0) > 0) return
        // Opened while offline: this is its first real read.
        if (fresh && opening == key) _historyLoading.value = true
        // Settled or brand-new threads may not be in the loaded list; look them up directly.
        val listed = _sessions.value.any { it.key == key }
        if (!listed) ensureSession(key)
        val found = _sessions.value.firstOrNull { it.key == key }
        if (found == null) {
            if (!reload && onScreen) scope.launch { watchSelection() }
            ifOpen(key) {
                _historyLoading.value = false
                _historyNotice.value = "Loading failed: the PC doesn't have this conversation right now"
            }
            return
        }
        // Live updates are a bonus; reading the messages doesn't wait for them.
        // When the screen isn't showing it yet, setOnScreen starts them.
        if (onScreen && (!reload || !listed || fresh)) scope.launch { watchSelection() }
        var chosen: AgentSessionUi = found
        val isBrowser = chosen.provider == "t3" && chosen.kind == "t3/chatgpt"
        val now = System.currentTimeMillis()
        val cold = chosen.reachability != "Reachable" || chosen.conversation.isNullOrBlank()
        // The desktop may be restarting when the first wake request arrives.
        // Reissue a read-only, idempotent load after 30s while the user remains
        // in the cold session; never force a manual Load-on-PC action.
        val shouldLoad = isBrowser && (!reload || (cold &&
            now - (lastBrowserLoadAttempt[key] ?: 0L) >= 30_000L))
        if (shouldLoad) {
            lastBrowserLoadAttempt[key] = now
            if (!reload) {
                val patch = mutableMapOf<String, Any?>()
                if (chosen.visibilityHidden == true) patch["hidden"] = false
                if ((chosen.visibilitySnoozedUntil ?: 0L) > now)
                    patch["snoozedUntil"] = null
                if (patch.isNotEmpty()) {
                    // An explicit user open may unhide/unsnooze. Ordinary
                    // background refresh never changes the session visibility.
                    runCatching { sessionAction(chosen, "Visibility", patch) }
                        .onFailure { Log.w("GenericAgents", "Visibility update unavailable", it) }
                }
            }
            try {
                signalR.agentCall("sessions.load", mapOf(
                    "session" to mapOf("provider" to chosen.provider, "id" to chosen.id)
                ))
                if (_selected.value == key) _historyNotice.value = null
            } catch (e: Exception) {
                // Sending doesn't depend on this: T3's queue wakes the chat itself.
                if (_selected.value == key) _historyNotice.value =
                    "Couldn't open this chat on the PC yet; retrying"
            }
        }
        if (isBrowser) chosen = refreshExactSession(key) ?: chosen
        if (_selected.value != key) return
        if (isBrowser && chosen.conversation.isNullOrBlank()) {
            // A fresh ChatGPT chat has no conversation (so no history) until its first
            // message is delivered. Nothing to wait for; let the user send that message.
            if (_selected.value == key) {
                _historyLoading.value = false
                _historyNotice.value = null
            }
            return
        }
        if (isBrowser && chosen.reachability != "Reachable") {
            // The PC owner wakes and loads the browser asynchronously. Keep the
            // cached transcript visible while Android polls the exact binding.
            if (_selected.value == key) {
                _historyLoading.value = true
            }
            return
        }
        var keepLoading = false
        historyReads.merge(key, 1, Int::plus)
        lastHistoryReadAt = System.currentTimeMillis()
        rereads.remove(key)
        try {
            val session = chosen
            val native = session.kind == "t3/thread"
            val start = historyCache[key].orEmpty().toHashSet()
            suspend fun fetch(limit: Int) = signalR.agentCall("sessions.history", mapOf(
                "session" to mapOf("provider" to session.provider, "id" to session.id), "limit" to limit
            ), timeoutSeconds = 45L).asJsonObject
            fun rowsOf(page: JsonObject) =
                page.array("items")?.mapNotNull(::parseHistoryRow).orEmpty().distinctBy { it.id }
            var page = fetch(if (native) NATIVE_TAIL_ROWS else 100)
            var rows = rowsOf(page)
            // The Hub cut this page short, so it has no usable "older" cursor. That is fine when it
            // continues what is loaded; otherwise show it and get the whole page.
            var tail = native && rows.isNotEmpty() && (page.array("items")?.size() ?: 0) >= NATIVE_TAIL_ROWS
            if (tail) {
                val preview = synchronized(historyCache) {
                    val loaded = historyCache[key].orEmpty()
                    val overlap = nativeOverlap(key, loaded, rows)
                    // A question before this page may have been answered meanwhile.
                    if (overlap >= 0 && loaded.take(overlap).none { it.question != null }) null
                    else mergeLatest(loaded, rows, "", loaded.any { it.id == rows.first().id }, true, start)
                }
                if (preview != null) {
                    if (opening == key) ifOpen(key) { _history.value = preview }
                    tail = false
                    page = fetch(NATIVE_PAGE_ROWS)
                    rows = rowsOf(page)
                }
            }
            // A full read is only the *latest page*, not a replacement for pages
            // fetched with Load earlier. Even a manual refresh/reconnect preserves them.
            // Merge against the cache as it stands after the network call, since an
            // older-page request can finish while the latest page is in flight.
            val older = if (tail) "" else page.str("older")
            val merged = synchronized(historyCache) {
                val loaded = historyCache[key].orEmpty()
                // A question on an earlier page may have been answered since this thread was last open.
                if (native && !tail && opening == key && loaded.any { it.question != null }) historyOlderCursors.remove(key)
                val connected = rows.isEmpty() || (if (native) nativeOverlap(key, loaded, rows) >= 0
                    else loaded.any { it.id == rows.first().id })
                if (native) rows.lastOrNull()?.let { pageEnds[key] = it.id }
                // An existing cursor (null: paged to the beginning) stays, unless this page is now
                // the oldest thing we hold.
                if (!tail && (!historyOlderCursors.containsKey(key) || (native && (!connected || older == null))))
                    historyOlderCursors[key] = older
                mergeLatest(loaded, rows, older, connected, native, start)
                    .let { if (native) it else it.takeLast(500) }.also { historyCache[key] = it }
            }
            // Settle sent messages first, so one never shows both as sending and as delivered.
            withContext(Dispatchers.IO) {
                runCatching { absorbDeliveredFromHistory(key, merged) }
                    .onFailure { Log.w("GenericAgents", "Receipts for $key not updated", it) }
            }
            // T3 now decides which messages a native thread has; the archive would bring back removed ones.
            val archived = if (native) emptyList() else archived(key)
            ifOpen(key) {
                _history.value = shownHistory(key, archived)
                _historyLoading.value = false
                _olderHistoryCursor.value = historyOlderCursors[key]
                // "Load earlier messages" already signals a partial page; no extra notice.
                _historyNotice.value = page.str("warning")
            }
            if (opening == key) {
                opening = null
                scope.launch { afterOpen(session, rows.lastOrNull()?.id) }
            }
            keepOffline(key, merged)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // A browser chat that is still opening just keeps the progress bar; polling retries.
            keepLoading = isBrowser
            Log.w("GenericAgents", "History read failed for $key", e)
            if (!isBrowser) ifOpen(key) {
                _historyNotice.value = if (_history.value.isEmpty()) "Loading failed; retrying"
                    else "Refresh failed; showing saved messages"
            }
        } finally {
            val others = historyReads.merge(key, -1, Int::plus) ?: 0
            if (others <= 0 && rereads.remove(key)) scope.launch { select(key, reload = true) }
            if (_selected.value == key && others <= 0) _historyLoading.value = keepLoading
        }
    }
    /** Saves a conversation for offline use when its content changed. */
    private suspend fun keepOffline(key: String, rows: List<AgentHistoryUi>) = withContext(Dispatchers.IO) {
        val saved = offlineRows(rows)
        val content = contentHash(saved)
        if (savedHistory[key] != content) runCatching {
            writeOffline(key, saved)
            if (_archiveEnabled.value) archive.record(key, rows.filterNot { it.streaming })
            savedHistory[key] = content
        }.onFailure { Log.w("GenericAgents", "Offline copy of $key not saved", it) }
    }
    /** Queue and read-receipt for a conversation the user just opened. */
    private suspend fun afterOpen(session: AgentSessionUi, latestItemId: String?) {
        if (session.capabilities.contains("NativeQueue")) fetchQueue(session)
        if (latestItemId == null || _selected.value != session.key) return
        runCatching {
            signalR.agentCall("sessions.markSeen",mapOf(
                "session" to mapOf("provider" to session.provider, "id" to session.id),
                "item" to latestItemId, "clientId" to clientId))
        }.onSuccess {
            _sessions.value = _sessions.value.map { item ->
                // Marked unread again while this was on its way: that wins.
                if (item.key == session.key && item.key !in markedUnread) item.copy(unread = false) else item
            }
        }.onFailure {Log.d("GenericAgents","MarkSeen not supported: ${it.message}")}
    }
    /** One true provider-owned history page at a time. The cursor is opaque;
     * it is never synthesized from timestamps, turns or browser DOM. */
    suspend fun loadOlderHistory() = withContext(Dispatchers.IO) { historyLoadMutex.withLock {
        val key = _selected.value ?: return@withLock
        if (!signalR.hubAuthenticated.value) return@withLock
        val session = _sessions.value.firstOrNull { it.key == key } ?: return@withLock
        val cursor = historyOlderCursors[key] ?: return@withLock
        try {
            val page = signalR.agentCall("sessions.history", mapOf(
                "session" to mapOf("provider" to session.provider, "id" to session.id),
                "before" to cursor, "limit" to if (session.kind == "t3/thread") NATIVE_PAGE_ROWS else 100
            )).asJsonObject
            val olderRows = page.array("items")?.mapNotNull(::parseHistoryRow).orEmpty().distinctBy { it.id }
            val merged = synchronized(historyCache) {
                // A latest page that arrived meanwhile restarted paging; this page no longer connects.
                if (historyOlderCursors[key] != cursor) return@withLock
                // A provider repeating the same cursor must not create an infinite
                // 'Load earlier' button that keeps fetching the same page.
                historyOlderCursors[key] = page.str("older")?.takeIf { it != cursor }
                mergeEarlier(historyCache[key].orEmpty(), olderRows).also { historyCache[key] = it }
            }
            val archived = if (session.kind == "t3/thread") emptyList() else archived(key)
            ifOpen(key) {
                _olderHistoryCursor.value = historyOlderCursors[key]
                _history.value = shownHistory(key, archived)
                _historyNotice.value = page.str("warning")
            }
            keepOffline(key, merged)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch(e:Exception) {
            ifOpen(key) {
                _historyNotice.value = "Older history unavailable; retained loaded messages: ${e.message}"
            }
        }
    } }

    fun enqueueSession(session: AgentSessionUi, text: String,
                       deliveryMode: String = "WhenIdle", maxActiveWorkers: Int? = null,
                       stableMessageId: String? = null): String {
        require(deliveryMode in listOf("WhenIdle","Steer","WaitForSlot")) { "Unknown delivery choice" }
        require(session.kind != "t3/chatgpt" || !session.conversationFull) {
            "Maximum conversation length reached; reboot the T3 session before sending."
        }
        require(maxActiveWorkers==null || maxActiveWorkers in 1..100) { "Max working agents must be 1..100" }
        return enqueue(SavedAgentRequest(stableMessageId ?: UUID.randomUUID().toString(), session.provider,
            "session", session.id, session.conversation, text, kind = session.kind,
            deliveryMode = deliveryMode, maxActiveWorkers = maxActiveWorkers))
    }
    fun enqueueAddress(address: String, text: String, provider: String): String {
        require(address.contains("@") && address.length in 3..320) { "Invalid contact address" }
        return enqueue(SavedAgentRequest(UUID.randomUUID().toString(),provider,
            "address",address,null,text))
    }
    private fun enqueue(item: SavedAgentRequest): String {
        require(item.message.isNotBlank() && item.message.length <= 30_000) { "Message is empty or too long" }
        synchronized(diskGuard) {
            check(outboxWritable) { "Outbox unreadable. Original preserved; queue disabled." }
            entries[item.id]?.let { previous ->
                require(previous.provider==item.provider && previous.target==item.target &&
                    previous.conversation==item.conversation && previous.message==item.message &&
                    (previous.deliveryMode==item.deliveryMode || item.kind=="t3/chatgpt") &&
                    previous.maxActiveWorkers==item.maxActiveWorkers) {
                    "Original queued message identity conflicts; never overwrite an existing outbox entry"
                }
                return item.id
            }
            check(entries.size < 1000) { "Outbox is full" }
            entries[item.id] = item
            try { persistOutbox() }
            catch (e: Exception) { entries.remove(item.id); throw e }
            publishOutbox()
        }
        scope.launch {
            traceAgentDelivery(item, "agent_enqueue", status = "attempt",
                elapsedMs = 0, atMs = item.createdAt)
            drain()
        }
        return item.id
    }
    private fun buildRequest(item: SavedAgentRequest): Map<String, Any?> {
        val recipient: Map<String, Any> = if (item.targetType == "session") {
            mapOf("type" to "session", "session" to
                mapOf("provider" to item.provider,"id" to item.target))
        } else {
            mapOf("type" to "address", "address" to item.target)
        }
        return mapOf(
            "provider" to item.provider,
            "recipient" to recipient,
            "content" to listOf(mapOf("type" to "Text", "markdown" to item.message)),
            "delivery" to if (item.kind == "t3/thread") "Queue" else (item.deliveryMode ?: "WhenIdle"),
            "maxActiveWorkers" to if (item.deliveryMode == "WaitForSlot") item.maxActiveWorkers else null,
            "routing" to if (item.targetType == "session") "pinSession" else "followAgent",
            "clientRequestId" to item.id,
            "expectedConversation" to item.conversation,
            "expectedRecipient" to item.stableRecipientJson?.let { JsonParser.parseString(it) }
        )
    }
    /**
     * Read-only readiness probe, done before durable InFlight admission.
     * For a compatibility provider without a native Queue, wait until idle
     * rather than committing a Busy rejection permanently to the idempotency
     * journal. Missing provider capabilities means the item stays on device.
     */
    suspend fun previewAddressRecipient(id: String): AddressIdentityPreview {
        if (!signalR.hubAuthenticated.value) throw IllegalStateException("Hub offline")
        val item=synchronized(diskGuard){entries[id]?.copy()}
            ?:throw IllegalStateException("Outbox message not found")
        require(item.targetType=="address" && item.state in listOf("Pending","Blocked")) {
            "Only pending contact messages can be verified"
        }
        val resolved=signalR.agentCall("addresses.resolve",mapOf(
            "provider" to item.provider,"address" to item.target)).asJsonObject
        if (resolved.str("address")!=item.target || !resolved.flag("available")) {
            throw IllegalStateException("Contact currently unavailable or not verified")
        }
        val identity=resolved.obj("recipient")
            ?:throw IllegalStateException("Contact did not resolve to a stable identity")
        val label=when(identity.str("type")){
            "agent"->{
                val agent=identity.obj("agent")
                    ?:throw IllegalStateException("Missing agent identity")
                val provider=agent.str("provider")
                    ?:throw IllegalStateException("Agent missing provider")
                val durableId=agent.str("id")
                    ?:throw IllegalStateException("Agent missing durable ID")
                if (provider!=item.provider) throw IllegalStateException("Address redirected to a different provider")
                "Agent $durableId on provider $provider"
            }
            "human"->{
                val human=identity.obj("human")
                    ?:throw IllegalStateException("Missing human identity")
                "Human ${human.str("id") ?: throw IllegalStateException("Missing identity")} at ${human.str("system") ?: throw IllegalStateException("Missing system")}"
            }
            else->throw IllegalStateException("Address did not resolve to a stable agent/human identity")
        }
        return AddressIdentityPreview(item.id,
            "${item.target} → $label",gson.toJson(identity))
    }
    fun confirmAddressRecipient(candidate: AddressIdentityPreview) {
        synchronized(diskGuard) {
            val item=entries[candidate.requestId] ?:throw IllegalStateException("Message not found")
            require(item.targetType=="address" && item.state in listOf("Pending","Blocked")) {
                "Cannot change recipient identity after submission"
            }
            val current=item.stableRecipientJson
            if (!current.isNullOrBlank() &&
                JsonParser.parseString(current)!=JsonParser.parseString(candidate.stableRecipientJson)) {
                throw IllegalStateException("Previously verified recipient differs; user must compose a new message")
            }
            item.stableRecipientJson=candidate.stableRecipientJson
            item.state="Pending"
            item.error=null
            persistOutbox()
            publishOutbox()
        }
        scope.launch {drain()}
    }
    private suspend fun canDeliver(item: SavedAgentRequest): Boolean {
        if (item.targetType=="address") {
            if(item.stableRecipientJson.isNullOrBlank()) {
                notePending(item.id,"Recipient identity needs confirmation before dispatch; select Verify")
                return false
            }
            val supported = _providers.value.any { it.active && it.id==item.provider &&
                it.capabilities.contains("SubmitToAgent") }
            if (!supported) {
                notePending(item.id, "Waiting for original provider ${item.provider} with verified address delivery")
                return false
            }
            return try {
                val resolved=signalR.agentCall("addresses.resolve",mapOf(
                    "provider" to item.provider,"address" to item.target)).asJsonObject
                val identity=resolved.obj("recipient")
                if (!resolved.flag("available") || resolved.str("address")!=item.target ||
                    identity==null || identity!=JsonParser.parseString(item.stableRecipientJson)) {
                    notePending(item.id,"Contact identity changed or unavailable; message remains on this device")
                    false
                } else {
                    notePending(item.id,null)
                    true
                }
            } catch (e: Exception){
                notePending(item.id,"Could not confirm contact identity: ${e.message}")
                false
            }
        }
        return try {
            val detail=signalR.agentCall("sessions.get", mapOf("session" to mapOf(
                "provider" to item.provider,"id" to item.target)), timeoutSeconds = 12L).asJsonObject
            val status=detail.obj("state")?.str("activity") ?: "Unknown"
            val currentBinding=detail.str("conversation")
            // Recheck the PC's authoritative full-conversation flag before draining
            // previously queued/offline messages. Never send to a terminal chat.
            if (item.kind == "t3/chatgpt" &&
                detail.obj("visibility")?.flag("conversationFull") == true) {
                notePending(item.id, "Maximum conversation length reached; reboot the session on T3 before sending")
                return false
            }
            val browser = item.kind == "t3/chatgpt"
            // The message was typed into this session, so it follows the session's current
            // conversation (fresh chat binding, T3 auto-reboot of a full chat, stale phone
            // list). T3's own delivery queue follows the slot the same way. Only a
            // never-submitted message is rebound: a retransmission must stay identical to
            // what the Hub may already have journaled, and the Hub rejects it if stale.
            if (item.state in listOf("Pending", "Blocked") && item.operationId == null &&
                item.conversation != currentBinding) {
                synchronized(diskGuard) {
                    entries[item.id]?.conversation = currentBinding
                    persistOutbox()
                }
                item.conversation = currentBinding
            }
            val nativeQueue = item.kind == "t3/thread"
            if (nativeQueue && (!detail.strings("deliveryModes").contains("Queue") ||
                !detail.strings("capabilities").contains("Submit"))) {
                notePending(item.id, "Native T3 queue is unavailable; keeping message on the phone")
                return false
            }
            // Phone messages to ChatGPT interrupt instead of waiting for idle: an open chat
            // gets a direct Steer send (works mid-reply). A sleeping/unloaded guest falls back
            // to T3's queue, which wakes it. Only re-picked before the first submit so a
            // same-ID retransmission never changes the request the Hub journaled.
            if (browser && item.state == "Pending" && item.operationId == null &&
                item.deliveryMode in listOf(null, "WhenIdle", "Steer")) {
                val open = detail.obj("state")?.str("reachability") == "Reachable" &&
                    currentBinding != null && detail.strings("deliveryModes").contains("Steer")
                val picked = if (open) "Steer" else "WhenIdle"
                if (picked != item.deliveryMode) {
                    synchronized(diskGuard) { entries[item.id]?.deliveryMode = picked; persistOutbox() }
                    item.deliveryMode = picked
                }
            }
            val mode=item.deliveryMode ?: "WhenIdle"
            // T3 ChatGPT sessions own a durable queue that wakes the guest and waits for
            // idle itself; gating on "Idle" here starved sleeping/unknown-activity sessions.
            if (!nativeQueue && (!detail.strings("deliveryModes").contains(mode) ||
                    !detail.strings("capabilities").contains("Submit") ||
                    (mode == "WhenIdle" && !browser && status!="Idle"))) {
                notePending(item.id, "Waiting until the original session supports $mode delivery")
                return false
            }
            notePending(item.id,null)
            true
        } catch (e: Exception) {
            notePending(item.id,"Session unavailable; queued on device")
            false
        }
    }
    /** History is the delivery receipt; the Hub journal itself stays "Queued" forever for
     * queued browser sends. Two proofs:
     *  - T3's browser queue stamps each turn it types with "[T3-MSG:<clientRequestId>]".
     *  - Otherwise, a user turn with the same text that is newer than the send. Only for
     *    messages the PC already has (never Pending/InFlight, which would then never be
     *    sent), each history row proves at most one message, and timestamped rows must
     *    fall in the send window, so an old identical "continue" can't count. Without a
     *    timestamp the row must sit among the newest turns. Worst case of a false match is
     *    a "Sent" bubble hiding early; the message itself is already with T3. */
    private fun absorbDeliveredFromHistory(key: String, rows: List<AgentHistoryUi>) {
        val seen = rows.flatMap { row -> T3_MSG_STAMP.findAll(row.text).map { it.groupValues[1].lowercase() }.toList() }
            .toSet()
        synchronized(diskGuard) {
            val open = entries.values.filter { "${it.provider}:${it.target}" == key &&
                it.targetType == "session" && it.state != "Delivered" }
            if (open.isEmpty()) return
            val hits = open.filter { it.id.lowercase() in seen }.toMutableSet()
            val userRows = rows.withIndex().filter { (_, r) ->
                r.kind.lowercase().let { it.contains("user") || it.contains("human") }
            }
            val claimed = mutableSetOf<String>()
            open.filter { it !in hits && (it.state in listOf("Accepted", "Queued") ||
                    it.state == "Unknown" && it.operationId != null) }
                .sortedBy { it.createdAt }.forEach { entry ->
                    val text = entry.message.trim()
                    val match = userRows.firstOrNull { (index, row) ->
                        if (row.id in claimed) return@firstOrNull false
                        val body = row.text.replace(T3_MSG_STAMP, "").trim()
                        if (body != text) return@firstOrNull false
                        val at = row.sourceAt?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
                        if (at != null) at in (entry.createdAt - 30_000L)..(entry.createdAt + 24 * 3_600_000L)
                        else index >= rows.size - 8
                    }
                    if (match != null) { claimed += match.value.id; hits += entry }
                }
            if (hits.isEmpty()) return
            hits.forEach { it.state = "Delivered"; it.error = null }
            persistOutbox()
            publishOutbox()
        }
    }
    private fun notePending(id:String,detail:String?) = synchronized(diskGuard) {
        val item=entries[id] ?: return@synchronized
        if (item.error!=detail) {
            item.error=detail
            persistOutbox()
            publishOutbox()
        }
    }
    /**
     * Single serialized drain: Pending/Blocked messages are auto-submitted
     * ONLY if preflight capabilities/readiness allow it. A receipt-less
     * Unknown is resubmitted with the SAME clientRequestId inside the Hub's
     * journal window (idempotent, see [retryableUnknown]); never after it.
     */
    suspend fun drain() = operationMutex.withLock {
        if (!outboxWritable) return@withLock
        if (!signalR.hubAuthenticated.value) return@withLock
        val sendable = { it: SavedAgentRequest -> it.state in listOf("Pending","Blocked") || retryableUnknown(it) }
        val pending = synchronized(diskGuard) { entries.values.filter(sendable).map { it.id } }
        for (id in pending) {
            if (!signalR.hubAuthenticated.value) break
            val preview = synchronized(diskGuard) { entries[id]?.copy() } ?: continue
            val preflightStartMs = System.currentTimeMillis()
            if (!canDeliver(preview)) continue
            traceAgentDelivery(preview, "agent_preflight_ready",
                elapsedMs = System.currentTimeMillis() - preflightStartMs)
            val item = synchronized(diskGuard) {
                val current = entries[id] ?: return@synchronized null
                if (!sendable(current)) return@synchronized null
                if (current.state == "Unknown") current.autoRetries++
                current.state = "InFlight"
                persistOutbox()
                publishOutbox()
                current.copy()
            } ?: continue
            val submitStartMs = System.currentTimeMillis()
            traceAgentDelivery(item, "agent_submit_start", status = "attempt",
                elapsedMs = submitStartMs - item.createdAt, atMs = submitStartMs)
            try {
                // A short timeout gives intermittent mobile links more chances to
                // recover; the Hub's durable clientRequestId prevents duplicates.
                val answer = signalR.agentCall("messages.submit", buildRequest(item),
                    timeoutSeconds = 20L).asJsonObject
                val operationId = answer.str("id")
                val state = answer.str("state") ?: "Unknown"
                traceAgentDelivery(item, "agent_hub_receipt",
                    status = if (state == "Delivered" || state == "Accepted") "ok" else "unknown",
                    elapsedMs = System.currentTimeMillis() - submitStartMs)
                synchronized(diskGuard) {
                    entries[id]?.let {
                        // A parallel native history read may already have proved the
                        // canonical user turn. Never regress Delivered to Accepted.
                        if (it.state != "Delivered" || state == "Delivered") {
                            it.state = if (state in listOf("Delivered","Accepted","Queued","Failed")) state else "Unknown"
                            it.operationId = operationId
                            it.error = answer.str("error")
                        }
                    }
                    persistOutbox()
                    publishOutbox()
                }
                if (item.kind == "t3/thread" && state == "Accepted") {
                    val key = "t3:${item.target}"
                    if (_selected.value == key) scope.launch { select(key, reload = true) }
                }
            } catch (e: Exception) {
                traceAgentDelivery(item, "agent_transport_unknown", status = "unknown",
                    elapsedMs = System.currentTimeMillis() - submitStartMs)
                synchronized(diskGuard) {
                    entries[id]?.let {
                        // Unsupported is a pre-dispatch refusal (nothing was sent), so
                        // show it as Failed with the reason instead of looking pending.
                        val knownUnsupported=e.message?.startsWith("Unsupported:")==true
                        it.state = if (knownUnsupported) "Failed" else "Unknown"
                        it.error = when {
                            knownUnsupported -> "Not sent: ${e.message}"
                            retryableUnknown(it) -> "Connection hiccup; resending automatically"
                            else -> "Unconfirmed delivery; check the recipient before retrying: ${e.message}"
                        }
                    }
                    persistOutbox()
                    publishOutbox()
                }
                // Stop here. Disconnects can have ambiguous side effects and the
                // queued messages after this one must wait for fresh connectivity.
                if (!signalR.hubAuthenticated.value) break
            }
        }
    }
    private suspend fun reconcileAccepted() {
        // A large offline backlog must not monopolize the single serialized
        // drain with hundreds of network round trips on reconnect.
        val statuses = synchronized(diskGuard) { entries.values.filter {
            it.operationId != null && (it.state in listOf("Accepted","Queued") ||
                (it.state == "Unknown" && System.currentTimeMillis() - it.createdAt < SAFE_RESUBMIT_WINDOW_MS))
        }.take(12).map { it.id to it.operationId!! } }
        for ((id, operation) in statuses) {
            if (!signalR.hubAuthenticated.value) return
            try {
                val result = signalR.agentCall("operations.get", mapOf("operation" to operation),
                    timeoutSeconds = 12L).asJsonObject
                val state = result.str("state") ?: "Unknown"
                synchronized(diskGuard) {
                    if (state in listOf("Delivered","Failed","Unknown","Accepted","Queued")) {
                        val item = entries[id]
                        val error = result.str("error")
                        if (item != null && (item.state != state || item.error != error) &&
                            (item.state != "Delivered" || state == "Delivered")) {
                            item.state = state
                            item.error = error
                            persistOutbox()
                            publishOutbox()
                        }
                    }
                }
            } catch (e: Exception) {
                // Inside our window the journal can't have expired, so NotFound means
                // the Hub lost it. Resubmit (same ID) rather than leaving it stuck;
                // a rare duplicate beats a message that silently never arrives.
                if (e.message?.contains("NotFound") != true) continue
                synchronized(diskGuard) {
                    entries[id]?.let {
                        it.state = "Unknown"
                        it.operationId = null
                        it.error = "PC lost track of this message; resending"
                        persistOutbox()
                        publishOutbox()
                    }
                }
            }
        }
    }
    /** Discard only messages known not to be in transport. A concurrent drain
     * rechecks their existence/state before transitioning to InFlight. */
    fun cancelPending(id: String) = synchronized(diskGuard) {
        val item = entries[id] ?: return@synchronized
        require(item.state in listOf("Pending", "Blocked")) {
            "Message is already being processed; cannot cancel locally"
        }
        entries.remove(id)
        try { persistOutbox() } catch (e: Exception) { entries[id] = item; throw e }
        publishOutbox()
    }
    /** One-tap resend of a failed bubble: a fresh request (new ID) to the same session's
     * current conversation, replacing the failed receipt. Used by the chat bubble menu. */
    fun retry(id: String): String {
        val old = synchronized(diskGuard) { entries[id]?.copy() } ?: error("Message not found")
        require(old.targetType == "session" && phaseOf(old) == "failed") { "Only failed messages can be resent" }
        val session = _sessions.value.firstOrNull { it.provider == old.provider && it.id == old.target }
        val newId = enqueue(SavedAgentRequest(UUID.randomUUID().toString(), old.provider, "session",
            old.target, session?.conversation ?: old.conversation, old.message,
            kind = old.kind, deliveryMode = old.deliveryMode,
            maxActiveWorkers = old.maxActiveWorkers))
        dismissReceipt(id)
        return newId
    }
    /** The user has checked the destination and explicitly accepted losing the
     * uncertain local receipt. This NEVER retransmits an ambiguous message. */
    fun dismissReceipt(id: String) = synchronized(diskGuard) {
        val item = entries[id] ?: return@synchronized
        require(item.state in listOf("Delivered", "Failed", "Unknown")) {
            "Only finished/unconfirmed receipts may be dismissed"
        }
        entries.remove(id)
        try { persistOutbox() } catch (e: Exception) { entries[id] = item; throw e }
        publishOutbox()
    }
    suspend fun fetchQueue(session: AgentSessionUi) {
        if (!signalR.hubAuthenticated.value) return
        try {
            val result=signalR.agentCall("sessions.queue",mapOf(
                "session" to mapOf("provider" to session.provider,"id" to session.id)))
            val list=result.asJsonArray.mapNotNull { element ->
                val row=element.asObjectOrNull() ?: return@mapNotNull null
                val id=row.str("Id") ?: row.str("id") ?: return@mapNotNull null
                AgentQueuedUi(id,row.str("Text") ?: row.str("text") ?: "")
            }
            if (_selected.value==session.key) _remoteQueue.value=list
        } catch (e: Exception) {_status.value="Queue read failed: ${e.message}"}
    }
    /** Fresh T3-owned context details (browser sessions: URLs, role, Caffy, parent/project;
     * native threads: settle/snooze/pin/auto-settle + Caffy), never guessed from the cached list. */
    suspend fun sessionControls(session: AgentSessionUi, timeoutSeconds: Long = 105L): JsonObject {
        require(session.provider == "t3" && (session.kind == "t3/chatgpt" || session.kind == "t3/thread")) {
            "T3 session required"
        }
        check(signalR.hubAuthenticated.value) { "Hub offline" }
        val status = signalR.agentCall("sessions.controls", mapOf(
            "session" to mapOf("provider" to session.provider, "id" to session.id)
        ), timeoutSeconds).asJsonObject
        if (session.kind == "t3/thread" && status.flag("caffyAvailable")) {
            val caffy = status.obj("caffy")
            val state = VerifiedNativeCaffy(
                caffy?.str("mode"), caffy?.flag("paused") ?: false,
                caffy?.flag("onceOnly") ?: false,
                caffy?.get("intervalMinutes")?.takeUnless { it.isJsonNull }?.let { runCatching { it.asInt }.getOrNull() },
                caffy?.get("beginAt")?.takeUnless { it.isJsonNull }?.let { runCatching { it.asLong }.getOrNull() }
            )
            verifiedNativeCaffy[session.key] = state
            _sessions.value = _sessions.value.map { if (it.key == session.key) withLocalState(it) else it }
        }
        return status
    }

    /** Reflect a confirmed native placement change at once; the next catalog refresh corrects it. */
    fun applyNativeControl(key: String, command: String, options: Map<String, Any?>) {
        if (command == "mark_unread") markedUnread.add(key)
        if (command == "archive" || command == "delete" || command == "unsettle")
            _settledChildren.value = _settledChildren.value.filterNot { it.key == key }
        if (command == "archive" || command == "delete") {
            _sessions.value = _sessions.value.filterNot { it.key == key }
            return
        }
        _sessions.value = _sessions.value.map { s ->
            if (s.key != key) s else when (command) {
                // Same side effects as T3: settling also unpins and wakes, pinning also un-settles and wakes.
                "pin" -> s.copy(pinned = true, settled = false, visibilitySnoozedUntil = null)
                "unpin" -> s.copy(pinned = false)
                "settle" -> s.copy(settled = true, pinned = false, visibilitySnoozedUntil = null)
                "unsettle" -> s.copy(settled = false)
                "snooze" -> s.copy(visibilitySnoozedUntil = options["until"] as? Long)
                "unsnooze" -> s.copy(visibilitySnoozedUntil = null)
                "mark_unread" -> s.copy(unread = true)
                "rename" -> s.copy(title = options["value"] as? String ?: s.title)
                else -> s
            }
        }
    }

    /** Answer an agent's pending question; [answers] is question ID to chosen value(s) or typed text.
     * Accepted or not, the messages are read again from the latest page: polls don't refresh earlier
     * pages, so an old question would keep its outdated card. */
    suspend fun answerQuestion(session: AgentSessionUi, requestId: String, answers: Map<String, Any>) =
        answerPrompt(session, "answer_question", mapOf("requestId" to requestId, "answers" to answers))

    /** Answer a permission prompt; [decision] is one of the prompt's own options. */
    suspend fun answerApproval(session: AgentSessionUi, requestId: String, decision: String) =
        answerPrompt(session, "answer_approval", mapOf("requestId" to requestId, "decision" to decision))

    private suspend fun answerPrompt(session: AgentSessionUi, command: String, options: Map<String, Any>) {
        try {
            val receipt = sessionAction(session, "Control", mapOf("command" to command, "options" to options),
                timeoutSeconds = 60L, refreshAfter = false)
            check(receipt == "Delivered") { "The PC didn't confirm the answer. Check whether the question is still open." }
        } finally {
            synchronized(historyCache) { historyOlderCursors.remove(session.key) }
            ifOpen(session.key) { _olderHistoryCursor.value = null }
            scope.launch { select(session.key, reload = true, fresh = true) }
        }
    }

    /** Native control with a returned payload (guest URL or newly created thread). */
    suspend fun nativeControlData(session: AgentSessionUi, command: String,
        options: Map<String, Any?> = emptyMap()): JsonObject {
        require(session.kind == "t3/thread" && session.provider == "t3")
        check(signalR.hubAuthenticated.value) { "Hub offline" }
        val receipt = signalR.agentCall("sessions.control", mapOf(
            "session" to mapOf("provider" to session.provider, "id" to session.id),
            "command" to command, "options" to options,
            "clientRequestId" to UUID.randomUUID().toString()
        )).asJsonObject
        check(receipt.str("state") == "Delivered") { "Control outcome unconfirmed; refresh before retrying." }
        return receipt.obj("result")?.obj("data") ?: error("Confirmed control did not return a payload.")
    }

    suspend fun sessionAction(session: AgentSessionUi, action:String,
        extra: Map<String, Any?> = emptyMap(), timeoutSeconds: Long = 105L,
        refreshAfter: Boolean = true): String {
        if (!signalR.hubAuthenticated.value) throw IllegalStateException("Hub offline")
        val method=when(action) {
            "Interrupt"->"sessions.interrupt"
            "Rename"->"sessions.update"
            "Visibility"->"sessions.visibility"
            "Control"->"sessions.control"
            "Delete"->"sessions.delete"
            "QueueEdit"->"sessions.queue.edit"
            else->throw IllegalArgumentException("Unknown agent operation")
        }
        val params=mutableMapOf<String,Any?>(
            "session" to mapOf("provider" to session.provider,"id" to session.id),
            "clientRequestId" to UUID.randomUUID().toString()
        )
        params.putAll(extra)
        val receipt=signalR.agentCall(method,params,timeoutSeconds).asJsonObject
        val state = receipt.str("state") ?: "Unknown"
        if (state == "Failed") throw IllegalStateException(receipt.str("error") ?: "Provider rejected $action")
        // The remote mutation may have succeeded even when the follow-up
        // listing is unavailable (or the target was just closed). Never turn a
        // confirmed Control receipt into a failure that invites a duplicate.
        if (refreshAfter) {
            if (action == "Control") {
                try { refresh() } catch (_: Exception) { /* refresh on next poll */ }
            } else refresh()
        }
        if (action=="QueueEdit") fetchQueue(session)
        _status.value="Provider operation: $state"
        return state
    }
    /** A blank T3 session and its first capacity-gated prompt are two durable
     * operations. Persist their stable IDs and instructions before creating a
     * guest; on restart we can complete the queueing step without spawning
     * another browser or guessing an ambiguous creation result. */
    private fun pendingCapacityCreate(key: String): JsonObject? =
        runCatching { providerPrefs.getString(key, null)?.let {
            JsonParser.parseString(it).takeIf { value -> value.isJsonObject }?.asJsonObject
        } }.getOrNull()

    private fun persistCapacityCreate(key: String, value: JsonObject?) {
        val ok=providerPrefs.edit().apply {
            if(value==null) remove(key)
            else putString(key,value.toString())
        }.commit()
        check(ok) { "Could not durably save the capacity session operation" }
    }

    private suspend fun recoverCapacityCreate(): String? = capacityCreateMutex.withLock {
        // Recover every confirmed create, not just the latest one. Unconfirmed
        // creates retain their own request IDs without blocking new work.
        var recovered: String? = null
        val keys = providerPrefs.all.keys.filter {
            it == "capacityCreatePending" || it.startsWith("capacityCreatePending:")
        }
        for (key in keys) {
            val intent = pendingCapacityCreate(key) ?: continue
            val first = intent.str("message") ?: continue
            val messageId = intent.str("queueId") ?: continue
            val workers = intent.get("maxWorkers")?.takeIf { it.isJsonPrimitive }?.asInt ?: 4
            val kind = intent.str("kind") ?: "t3/chatgpt"
            val project = intent.str("workspace") ?: continue
            var target = intent.str("sessionId")
            if (target == null) {
                // The Hub journals clientRequestId for 24h. Resend only inside its
                // safe window, with the ORIGINAL ID and options; never spawn an
                // untracked replacement after an ambiguous acknowledgement.
                val started = intent.get("createdAtMs")?.takeIf { it.isJsonPrimitive }?.asLong
                    ?: continue // Pre-upgrade records have no safe automatic retry age.
                if (System.currentTimeMillis() - started !in 0L..SAFE_RESUBMIT_WINDOW_MS) continue
                val requestId = intent.str("requestId") ?: continue
                val payload = mutableMapOf<String, Any?>(
                    "provider" to "t3", "kind" to kind, "workspace" to project,
                    "project" to project, "title" to intent.str("title"),
                    "clientRequestId" to requestId)
                intent.obj("modelSelection")?.let { payload["modelSelection"] =
                    gson.fromJson(it, Map::class.java) }
                val result = try { signalR.agentCall("sessions.create", payload).asJsonObject }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { continue } // Keep intent for the next connection.
                if (result.str("state") == "Failed") {
                    persistCapacityCreate(key, null) // Hub definitively rejected creation.
                    continue
                }
                target = (result.obj("result")?.obj("session") ?: result.obj("session"))?.str("id")
                    ?: continue
                intent.addProperty("sessionId", target)
                persistCapacityCreate(key, intent) // Durably confirm before queuing.
            }
            val session = AgentSessionUi("t3", target, "Queued first instruction", kind,
                "Unknown", "Unknown", null, listOf("WaitForSlot"))
            enqueueSession(session, first, if (kind == "t3/thread") "WhenIdle" else "WaitForSlot",
                if (kind == "t3/thread") null else workers, messageId)
            persistCapacityCreate(key, null)
            _createdSessionKey.value = "t3:$target"
            val resolved = RecoveredCapacityCreateUi(kind, project, first, "t3:$target")
            _recoveredCreates.value = (_recoveredCreates.value.filterNot {
                it.kind == kind && it.project == project && it.instruction == first
            } + resolved).takeLast(20)
            recovered = "T3 session $target created; initial instruction queued."
        }
        recovered
    }

    private suspend fun createCapacitySession(
        kind:String,workspace:String,firstMessage:String,maxWorkers:Int,title:String,
        modelSelection:Map<String,Any?>? = null
    ): String = capacityCreateMutex.withLock {
        require(kind in listOf("t3/chatgpt", "t3/thread") && maxWorkers in 1..100)
        val key = "capacityCreatePending:${blankCreateKey(kind, workspace, firstMessage, title, modelSelection)}:$maxWorkers"
        // Migrate only a matching pre-upgrade request. Other unresolved creates stay intact.
        val legacy = pendingCapacityCreate("capacityCreatePending")?.takeIf {
            it.str("workspace") == workspace && it.str("message") == firstMessage &&
                it.str("kind") == kind && it.str("title") == title &&
                it.get("modelSelection")?.toString() == gson.toJsonTree(modelSelection).toString() &&
                (it.get("maxWorkers")?.asInt ?: 4) == maxWorkers
        }
        val intentKey = if (pendingCapacityCreate(key) != null) key
            else if (legacy != null) "capacityCreatePending" else key
        val pending = pendingCapacityCreate(intentKey)
        val intent = pending ?: JsonObject().apply {
            addProperty("requestId",UUID.randomUUID().toString())
            addProperty("createdAtMs",System.currentTimeMillis())
            addProperty("queueId",UUID.randomUUID().toString())
            addProperty("kind",kind)
            addProperty("workspace",workspace)
            addProperty("message",firstMessage)
            addProperty("maxWorkers",maxWorkers)
            addProperty("title",title)
            add("modelSelection",gson.toJsonTree(modelSelection))
        }.also {persistCapacityCreate(intentKey, it)}
        require(intent.str("workspace")==workspace && intent.str("message")==firstMessage &&
            intent.str("kind")==kind && (intent.str("title") ?: "Android AI work")==title &&
            intent.get("modelSelection")?.toString() == gson.toJsonTree(modelSelection).toString()) {
            "A previous blank T3 create is unresolved. Recover it before starting another."
        }
        val existing=intent.str("sessionId")
        if(existing!=null){
            val session=AgentSessionUi("t3",existing,"Queued first instruction",kind,
                "Unknown","Unknown",null,listOf("WaitForSlot"))
            enqueueSession(session, firstMessage, if (kind == "t3/thread") "WhenIdle" else "WaitForSlot",
                if (kind == "t3/thread") null else maxWorkers, intent.str("queueId"))
            persistCapacityCreate(intentKey, null)
            _createdSessionKey.value="t3:$existing"
            return@withLock "T3 session $existing created; first instruction queued."
        }
        val result=try {
            val payload = mutableMapOf<String,Any?>(
                "provider" to "t3","kind" to kind,"workspace" to workspace,
                "project" to workspace,"title" to title,
                "clientRequestId" to intent.str("requestId")
                // Omit initialMessage: blank guest must not begin working yet.
            )
            intent.obj("modelSelection")?.let { payload["modelSelection"] =
                gson.fromJson(it, Map::class.java) }
            signalR.agentCall("sessions.create",payload).asJsonObject
        } catch(e:Exception) {
            return@withLock "Blank T3 creation outcome uncertain: ${e.message}. Original request ID preserved."
        }
        val ref=result.obj("result")?.obj("session") ?: result.obj("session")
        val id=ref?.str("id")
        if (result.str("state") == "Failed") {
            persistCapacityCreate(intentKey, null) // Hub confirmed that no session was created.
            return@withLock "T3 creation rejected: " +
                (result.obj("result")?.obj("details")?.str("reason") ?: result.str("error") ?: "unknown reason")
        }
        if(id==null) return@withLock "T3 creation not confirmed; original request preserved."
        intent.addProperty("sessionId",id)
        persistCapacityCreate(intentKey, intent) // crash after this cannot lose first message
        val session=AgentSessionUi("t3",id,"Queued first instruction",kind,
            "Unknown","Unknown",null,listOf("WaitForSlot"))
        enqueueSession(session, firstMessage, if (kind == "t3/thread") "WhenIdle" else "WaitForSlot",
            if (kind == "t3/thread") null else maxWorkers, intent.str("queueId"))
        persistCapacityCreate(intentKey, null)
        _createdSessionKey.value="t3:$id"
        "T3 session $id created blank; first instruction queued."
    }

    suspend fun createSession(provider: AgentProviderUi,kind:String,workspace:String,
                              firstMessage:String,deliveryMode:String="WhenIdle",
                              maxActiveWorkers:Int=4, title:String="",
                              modelSelection:Map<String,Any?>? = null): String {
        require(provider.active&&provider.capabilities.contains("CreateSession")) {
            "Selected provider cannot create a session"
        }
        require(kind in provider.kinds) {"Session kind not supported by this provider"}
        // Do not return the last successful session key for a failed new request.
        _createdSessionKey.value = null
        val effectiveTitle = title.trim().take(180).ifBlank {
            if (kind == "t3/thread") firstMessage.lineSequence().firstOrNull()?.trim()?.take(120)
                ?.ifBlank { "New native T3 thread" } ?: "New native T3 thread"
            else firstMessage.lineSequence().firstOrNull()?.trim()?.take(120)
                ?.ifBlank { "New ChatGPT session" } ?: "New ChatGPT session"
        }

        if (provider.id != "t3") require(workspace.isNotBlank() && firstMessage.isNotBlank()) {
            "Workspace and first message are required for this provider"
        }
        val resultText = if (provider.id == "t3" && kind == "t3/thread" && firstMessage.isNotBlank()) {
            // The native thread is created without a prompt; the write-ahead mobile outbox
            // owns the first Queue delivery, including recovery after an app restart.
            createCapacitySession(kind, workspace.trim(), firstMessage.trim(), 4, effectiveTitle,
                modelSelection)
        } else if (provider.id == "t3" && (firstMessage.isBlank() ||
            (kind == "t3/chatgpt" && workspace.isBlank() && deliveryMode != "WaitForSlot"))) {
            // Persist before contacting T3. A lost ACK is not proof of failure;
            // subsequent Create retries use the same idempotent request ID.
            val project = workspace.trim()
            val instruction = firstMessage.trim()
            val pendingKey = blankCreateKey(kind, project, instruction, effectiveTitle, modelSelection)
            // Preserve pre-upgrade pending IDs when the original settings are retried.
            val legacyMatches = blankCreatePrefs.getString("requestId", null) != null &&
                blankCreatePrefs.getString("kind", null) == kind &&
                blankCreatePrefs.getString("project", null) == project &&
                blankCreatePrefs.getString("instruction", "") == instruction &&
                (blankCreatePrefs.getString("title", null) ?: "Android AI work") == effectiveTitle &&
                blankCreatePrefs.getString("modelSelection", "null") == gson.toJson(modelSelection)
            val pendingId = blankCreatePrefs.getString(pendingKey, null)
                ?: blankCreatePrefs.getString("requestId", null).takeIf { legacyMatches }
            val requestId = pendingId ?: UUID.randomUUID().toString()
            check(blankCreatePrefs.edit().putString(pendingKey, requestId).commit()) {
                "Could not persist create identity; no new session started"
            }
            fun clearThisRequest() {
                val edit = blankCreatePrefs.edit().remove(pendingKey)
                if (legacyMatches) listOf("requestId", "kind", "project", "instruction", "title", "modelSelection")
                    .forEach { edit.remove(it) }
                edit.commit()
            }
            val params = mutableMapOf<String, Any>(
                "provider" to provider.id, "kind" to kind, "title" to effectiveTitle,
                "clientRequestId" to requestId
            )
            if (project.isNotEmpty()) params["project"] = project
            if (instruction.isNotEmpty()) params["initialMessage"] = instruction
            modelSelection?.let { params["modelSelection"] = it }
            val receipt = try {
                signalR.agentCall("sessions.create", params).asJsonObject
            } catch (_: Exception) {
                null
            }
            val ref = receipt?.obj("result")?.obj("session") ?: receipt?.obj("session")
            val id = ref?.str("id")
            if (id != null) {
                _createdSessionKey.value = "t3:$id"
                providerPrefs.edit().putString("lastCreatedSession", "t3:$id").commit()
                clearThisRequest()
                if (instruction.isEmpty()) "Created empty ${if (kind == "t3/thread") "native T3 thread" else "ChatGPT session"} $id."
                else "Created ChatGPT session $id. Initial instruction requested."
            } else if (receipt?.str("state") == "Failed") {
                clearThisRequest()
                "Session creation rejected: " +
                    (receipt.obj("result")?.obj("details")?.str("reason") ?: receipt.str("error") ?: "unknown reason")
            } else "Creation unconfirmed. Original request saved; retry Create to reconcile without duplicates."
        } else if (provider.id == "t3" && deliveryMode=="WaitForSlot") {
            createCapacitySession(kind,workspace,firstMessage,maxActiveWorkers,effectiveTitle,
                modelSelection)
        } else if (provider.id == "t3") {
            require(kind == "t3/chatgpt") { "Native T3 MAIN does not support session creation" }
            // A repeated tap with the same work request must recover its
            // original operation instead of silently creating a second T3 tab.
            val previous = workCreate.latest("OmniHub.Android")
            // Identical instructions can legitimately start *another* session.
            // Only reuse an unresolved request: successful prior work must not
            // silently swallow an explicit second Create tap.
            val same = previous?.state == "Unknown" && previous.kind == kind &&
                previous.project == workspace && previous.instructions == firstMessage &&
                previous.title == effectiveTitle
            val incidentId = if (same) previous!!.incidentId else "manual-" + UUID.randomUUID()
            val receipt = workCreate.create(
                source = "OmniHub.Android", incidentId = incidentId,
                project = workspace, instructions = firstMessage,
                title = effectiveTitle, kind = kind,
                send = { method, params -> signalR.agentCall(method, params).asJsonObject },
            )
            if (receipt.state == "Started" && receipt.sessionId != null)
                _createdSessionKey.value = "${receipt.sessionProvider ?: provider.id}:${receipt.sessionId}"
            when (receipt.state) {
                "Started" -> "T3 session ${receipt.sessionId ?: "ID pending"} created. Initial prompt: ${receipt.delivery ?: "unconfirmed"}."
                "Failed" -> "T3 creation failed: ${receipt.error ?: "provider rejected"}"
                else -> "T3 creation uncertain; check last creation before trying again."
            }
        } else {
            // Generic providers also need a durable request ID. A timeout is not
            // permission to generate a second session on the next tap.
            val params = gson.toJson(listOf(provider.id, kind, workspace, firstMessage))
            val previousId = genericCreatePrefs.getString("requestId", null)
            if (previousId != null) require(genericCreatePrefs.getString("payload", "") == params) {
                "Another session creation is unconfirmed; reconcile it before creating different work."
            }
            val requestId = previousId ?: UUID.randomUUID().toString().also { id ->
                check(genericCreatePrefs.edit().putString("requestId", id)
                    .putString("payload", params).commit()) { "Unable to preserve creation identity" }
            }
            val receipt = try { signalR.agentCall("sessions.create", mapOf(
                "provider" to provider.id, "kind" to kind,
                "workspace" to workspace, "initialMessage" to firstMessage,
                "clientRequestId" to requestId
            )).asJsonObject } catch (e: Exception) {
                null // Hub may have accepted it; keep ID for exact retry.
            }
            val ref = receipt?.obj("result")?.obj("session") ?: receipt?.obj("session")
            val id = ref?.str("id")
            if (id != null) {
                _createdSessionKey.value = "${ref.str("provider") ?: provider.id}:$id"
                genericCreatePrefs.edit().clear().commit()
                "Session $id created; waiting for catalog."
            } else if (receipt?.str("state") == "Failed") {
                genericCreatePrefs.edit().clear().commit()
                "Session creation rejected: ${receipt.str("error") ?: "provider rejected"}"
            } else "Creation unconfirmed. Original request preserved; retry with the same details."
        }
        _createdSessionKey.value?.let { ensureSession(it) }
        scope.launch { refresh() }
        _status.value = resultText
        return resultText
    }
    /** Read-only recovery by the original durable Android client request ID.
     * Never calls work.create or starts another session. */
    suspend fun checkLastWork(): String {
        require(signalR.hubAuthenticated.value) { "Connect to OmniHub to reconcile AI work" }
        val existing = workCreate.latest("OmniHub.Android")
            ?: return "No application AI creation recorded on this phone."
        val observed = workCreate.check(
            existing.source, existing.incidentId,
            send = { method, params -> signalR.agentCall(method, params).asJsonObject },
        ) ?: existing
        val state = "AI work: ${observed.state}"
        val id = observed.sessionId?.let { " · T3 session $it" } ?: ""
        val turn = observed.delivery?.let { " · first prompt $it" } ?: ""
        val message = "$state$id$turn"
        if (observed.state == "Started" && observed.sessionId != null)
            _createdSessionKey.value = "${observed.sessionProvider ?: "t3"}:${observed.sessionId}"
        refresh()
        _status.value = message
        return message
    }
    suspend fun activate(provider: AgentProviderUi) {
        if (!signalR.hubAuthenticated.value) throw IllegalStateException("Hub offline")
        if (!provider.enabled) signalR.agentCall("providers.configure", mapOf("id" to provider.id,"enabled" to true))
        signalR.agentCall("providers.activate", mapOf("id" to provider.id))
        refresh()
        select(null)
    }
}
