package com.omni.sync.ui.screen

import com.omni.sync.ui.components.OmniFormField
import omni.ui.OmniIconButton

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.media.MediaPlayer
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AlarmOff
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import com.omni.sync.service.AlarmService
import com.omni.sync.utils.AlarmScheduler
import com.omni.sync.utils.AlarmStore
import com.omni.sync.utils.ReminderDelivery
import com.omni.sync.viewmodel.MainViewModel
import com.omni.sync.data.repository.SignalRClient
import com.omni.sync.data.repository.ReminderData
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant
import omni.ui.OmniCard
import omni.ui.OmniColors
import omni.ui.OmniIconSwitch
import omni.ui.OmniSwitch
import omni.ui.OmniSpace
import omni.ui.OmniTextField
import omni.ui.OmniTheme
import omni.ui.SectionLabel
import omni.ui.StatusBadge
import omni.ui.Tone
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.*

data class AlarmData(
    var id: Int = 0,
    var enabled: Boolean = false,
    var hour: Int = 9,
    var minute: Int = 0,
    var isAM: Boolean = true,
    var quickToggleMode: Int = 0,
    var isWakeAlarm: Boolean = false,
    var autoStillAwake: Boolean = false,
    var latestWakeMinutes: Int? = 720,
    var repeatDaily: Boolean = false,
    var useGradual: Boolean = true,
    var gradualOverride: GradualConfig? = null, // null = use global gradual settings
    var soundId: String = "gentle",
    var macroOnTrigger: String? = null,
    var macroOnDismiss: String? = null,
    var quickActionOnTriggerId: String? = null,
    var quickActionOnDismissId: String? = null,
    var dismissActionDelaySeconds: Int = 0,
    var scheduledDate: Long? = null,
    var dismissText: String? = null,
    var applyChangesToNextTriggerOnly: Boolean = false,
    var nextTriggerOverride: AlarmData? = null,
    // Null means a pre-migration override; treat it as manual to protect existing wake choices.
    var nextTriggerSource: String? = null,
    var bedtimeAlarmEnabled: Boolean = false
) {
    /** Returns the one-off settings when a daily alarm has a pending next-trigger change. */
    fun resolvedForNextTrigger(): AlarmData {
        val override = nextTriggerOverride ?: return this
        return override.copy(
            id = id,
            enabled = enabled,
            isWakeAlarm = isWakeAlarm,
            autoStillAwake = autoStillAwake,
            latestWakeMinutes = latestWakeMinutes,
            bedtimeAlarmEnabled = bedtimeAlarmEnabled,
            repeatDaily = repeatDaily,
            applyChangesToNextTriggerOnly = applyChangesToNextTriggerOnly,
            nextTriggerOverride = nextTriggerOverride
        )
    }

    fun withNextTriggerOverride(changed: AlarmData, source: String = "manual"): AlarmData = copy(
        nextTriggerSource = source,
        enabled = changed.enabled,
        isWakeAlarm = changed.isWakeAlarm,
        autoStillAwake = changed.autoStillAwake,
        latestWakeMinutes = changed.latestWakeMinutes,
        bedtimeAlarmEnabled = changed.bedtimeAlarmEnabled,
        applyChangesToNextTriggerOnly = true,
        nextTriggerOverride = changed.copy(
            id = id,
            enabled = true,
            repeatDaily = false,
            applyChangesToNextTriggerOnly = false,
            nextTriggerOverride = null,
            nextTriggerSource = null
        )
    )
}

data class GradualConfig(
    var initialVolume: Int = 5,
    var alarmDuration: Int = 3,
    var snoozeDuration: Int = 10,
    var volumeIncrement: Int = 5,
    var maxRepetitions: Int = 6
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlarmScreen(
    mainViewModel: MainViewModel,
    signalRClient: SignalRClient,
    onBack: () -> Unit
) {
    // OmniUI, scoped to this screen.
    // Job: set tomorrow's wake-up and tell the phone you're still awake.
    // Primary action: Still awake (or Dismiss alarm while ringing). Highlight: the first enabled alarm card (glow).
    OmniTheme {
        Surface(color = OmniColors.Bg, contentColor = OmniColors.Text) {
            AlarmScreenContent(mainViewModel, signalRClient, onBack)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlarmScreenContent(
    mainViewModel: MainViewModel,
    signalRClient: SignalRClient,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var currentTime by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            currentTime = System.currentTimeMillis()
        }
    }
    val appConfig by mainViewModel.appConfig.collectAsState()
    val prefs = remember { context.getSharedPreferences("alarm_prefs", Context.MODE_PRIVATE) }
    val gson = remember { com.google.gson.Gson() }

    var alarms by remember { mutableStateOf(AlarmStore.load(prefs, gson)) }
    val omniReminders by signalRClient.reminders.collectAsState()
    val activeOmniReminders = remember(omniReminders, currentTime) {
        visibleOmniReminders(omniReminders, currentTime)
    }
    val omniTimeSensitive = remember(activeOmniReminders) {
        activeOmniReminders.filter { it.kind != 0 }
    }
    val omniTasks = remember(activeOmniReminders) {
        activeOmniReminders.filter { it.kind == 0 }
    }

    LaunchedEffect(signalRClient) {
        while (true) {
            signalRClient.refreshReminders()
            delay(30_000)
        }
    }

    var config by remember { 
        val json = prefs.getString("config", null)
        mutableStateOf(if (json != null) gson.fromJson(json, GradualConfig::class.java) else GradualConfig())
    }
    
    fun saveAlarms(updatedAlarms: List<AlarmData> = alarms) {
        val saved = prefs.edit()
            .putString(AlarmStore.ALARMS_KEY, gson.toJson(updatedAlarms))
            .putString("config", gson.toJson(config))
            .commit()
        com.omni.sync.utils.AlarmTrace.record("UI_SAVE", "committed=" + saved + " " +
            updatedAlarms.joinToString(" | ") { com.omni.sync.utils.AlarmTrace.describe(it) })
    }

    var showTimePicker by remember { mutableStateOf<Int?>(null) } 
    var editingTarget by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf<Int?>(null) }
    var showSoundPicker by remember { mutableStateOf<Int?>(null) }
    var showStatistics by remember { mutableStateOf(false) }
    
    val mediaPlayer = remember { MediaPlayer() }
    val scope = rememberCoroutineScope()
    var previewJob by remember { mutableStateOf<Job?>(null) }

    // Listen for Changes in SharedPreferences
    DisposableEffect(Unit) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sharedPrefs, key ->
            if (key == AlarmStore.ALARMS_KEY || key == "config") {
                val jsonC = sharedPrefs.getString("config", null)

                alarms = AlarmStore.load(sharedPrefs, gson)
                if (jsonC != null) config = gson.fromJson(jsonC, GradualConfig::class.java)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        
        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
            previewJob?.cancel()
            if (mediaPlayer.isPlaying) mediaPlayer.stop()
            mediaPlayer.release()
        }
    }

    fun updateSchedule(id: Int, data: AlarmData, manualNextWakeEdit: Boolean = false) {
        com.omni.sync.utils.AlarmTrace.record("USER_EDIT", "old=" +
            alarms.firstOrNull { it.id == id }?.let { com.omni.sync.utils.AlarmTrace.describe(it) } +
            " requested=" + com.omni.sync.utils.AlarmTrace.describe(data))
        val existing = alarms.firstOrNull { it.id == id }
        val normalizedData = if (data.isWakeAlarm) data.copy(repeatDaily = true, scheduledDate = null) else data
        val updatedData = if (existing != null && existing.isWakeAlarm && data.isWakeAlarm) {
            // Settings such as latest wake, sound, and Auto Still Awake must not reset
            // an explicitly selected next wake time. Only the one-time picker changes it.
            val selected = if (manualNextWakeEdit) {
                data.copy(repeatDaily = false, applyChangesToNextTriggerOnly = false,
                    nextTriggerOverride = null, nextTriggerSource = null)
            } else {
                existing.nextTriggerOverride?.copy(
                    enabled = data.enabled,
                    latestWakeMinutes = data.latestWakeMinutes,
                    autoStillAwake = data.autoStillAwake,
                    soundId = data.soundId,
                    gradualOverride = data.gradualOverride,
                    useGradual = data.useGradual,
                    quickActionOnTriggerId = data.quickActionOnTriggerId,
                    quickActionOnDismissId = data.quickActionOnDismissId,
                    macroOnTrigger = data.macroOnTrigger,
                    macroOnDismiss = data.macroOnDismiss,
                    dismissText = data.dismissText,
                    dismissActionDelaySeconds = data.dismissActionDelaySeconds
                )
            }
            normalizedData.copy(
                hour = existing.hour, minute = existing.minute, isAM = existing.isAM,
                applyChangesToNextTriggerOnly = selected != null,
                nextTriggerSource = when {
                    selected == null -> null
                    manualNextWakeEdit -> "manual"
                    else -> existing.nextTriggerSource
                },
                nextTriggerOverride = selected,
                bedtimeAlarmEnabled = data.bedtimeAlarmEnabled
            )
        } else if (
            existing?.repeatDaily == true &&
            normalizedData.repeatDaily &&
            normalizedData.applyChangesToNextTriggerOnly
        ) {
            existing.withNextTriggerOverride(data)
        } else {
            normalizedData.copy(id = id, nextTriggerOverride = null)
        }
        val updatedAlarms = alarms.map { if (it.id == id) updatedData else it }
        alarms = updatedAlarms
        saveAlarms(updatedAlarms)
        com.omni.sync.utils.AlarmTrace.record("USER_EDIT_SAVED", com.omni.sync.utils.AlarmTrace.describe(updatedData))
        mainViewModel.addLog("[Wake alarm $id] Settings saved: enabled=${updatedData.enabled}, wake=${updatedData.isWakeAlarm}, daily=${updatedData.repeatDaily}, nextOnly=${updatedData.nextTriggerOverride != null}", LogType.INFO)
        if (updatedData.enabled) {
            AlarmScheduler.scheduleAlarm(context, id, updatedData, config)
        } else {
            AlarmScheduler.cancelAlarm(context, id)
        }
    }

    fun updateRepeatChangeScope(id: Int, nextTriggerOnly: Boolean) {
        val updated = alarms.map { alarm ->
            if (alarm.id == id) alarm.copy(applyChangesToNextTriggerOnly = nextTriggerOnly) else alarm
        }
        alarms = updated
        saveAlarms(updated)
    }

    fun dismissUpcomingAlarm(alarm: AlarmData) {
        AlarmScheduler.cancelAlarm(context, alarm.id)
        val updated = if (alarm.isWakeAlarm) {
            val nextDay = Calendar.getInstance().apply {
                timeInMillis = com.omni.sync.utils.WakeAlarmActions.nextTrigger(alarm, System.currentTimeMillis())
                add(Calendar.DAY_OF_YEAR, 1)
            }
            val target = alarm.copy(nextTriggerOverride = null)
            target.withNextTriggerOverride(target.copy(scheduledDate = nextDay.timeInMillis))
        } else if (alarm.repeatDaily) {
            alarm.copy(nextTriggerOverride = null)
        } else {
            alarm.copy(enabled = false, nextTriggerOverride = null)
        }
        alarms = alarms.map { if (it.id == alarm.id) updated else it }
        saveAlarms(alarms)
        if (updated.enabled) {
            AlarmScheduler.scheduleAlarm(context, updated.id, updated, config, forceNextDay = !alarm.isWakeAlarm)
        }
    }

    val isRinging by AlarmService.isRinging.collectAsState()
    val isSnoozing by AlarmService.isSnoozing.collectAsState()

    // Use the actual triggered alarm ID if ringing or snoozing
    val activeAlarmId = if (isRinging || isSnoozing) {
        AlarmService.lastTriggeredAlarmId
    } else {
        alarms.firstOrNull { it.enabled }?.id ?: 0
    }
    val activeAlarm = alarms.firstOrNull { it.id == activeAlarmId }
    val isActiveAlarmRepeating = activeAlarm?.repeatDaily ?: AlarmService.lastTriggeredAlarmRepeating

    val availableAlarmSounds = listOf(
        "angel" to "Angel",
        "chime" to "Chime",
        "energy" to "Energy",
        "gentle" to "Gentle",
        "morning" to "Morning",
        "water1" to "Water 1",
        "water2" to "Water 2"
    )
    
    // 24 Hour Format for Display
    val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    
    fun playPreview(soundId: String) {
        previewJob?.cancel()
        if (mediaPlayer.isPlaying) mediaPlayer.stop()
        mediaPlayer.reset()
        
        previewJob = scope.launch {
            try {
                val resId = context.resources.getIdentifier(soundId, "raw", context.packageName)
                if (resId != 0) {
                    val uri = Uri.parse("android.resource://${context.packageName}/$resId")
                    mediaPlayer.setDataSource(context, uri)
                    mediaPlayer.prepare()
                    mediaPlayer.start()
                    delay(5000)
                    if (mediaPlayer.isPlaying) {
                        mediaPlayer.stop()
                        mediaPlayer.prepare() 
                        mediaPlayer.seekTo(0)
                    }
                } else {
                     val uri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                     mediaPlayer.setDataSource(context, uri)
                     mediaPlayer.prepare()
                     mediaPlayer.start()
                     delay(5000)
                     if (mediaPlayer.isPlaying) mediaPlayer.stop()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
    
    // Refresh alarms from prefs when ringing/snoozing state changes to false
    // This ensures the UI updates even if the SharedPreferences listener missed an update
    LaunchedEffect(isRinging, isSnoozing) {
        if (!isRinging && !isSnoozing) {
            alarms = AlarmStore.load(prefs, gson)
        }
    }
    
    if (showStatistics) {
        val sessions = com.omni.sync.utils.AlarmStatistics.load(context)
        AlertDialog(
            onDismissRequest = { showStatistics = false },
            title = { Text("Alarm 1 history") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (sessions.isEmpty()) Text("No dismissed alarms yet.", color = OmniColors.Muted)
                    sessions.reversed().forEach { session ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(
                                SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(Date(session.firstRing)),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = OmniColors.Faint, modifier = Modifier.padding(end = OmniSpace.S2)
                            )
                            Text(
                                "${session.rings} rings, dismissed after ${(session.dismissedAt - session.firstRing) / 60_000} min",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            confirmButton = { OmniButton(onClick = { showStatistics = false }, variant = OmniButtonVariant.Primary) { Text("Close") } }
        )
    }
    // Same callbacks for reminders and tasks.
    val reminderRow: @Composable (ReminderData) -> Unit = { reminder ->
        OmniReminderRow(
            reminder = reminder,
            nowMillis = currentTime,
            onDone = { signalRClient.completeReminder(reminder.id) },
            onDismiss = { signalRClient.dismissReminder(reminder.id) },
            onSnooze = { signalRClient.snoozeReminder(reminder.id, 10) },
            onReschedule = { signalRClient.postponeReminder(reminder.id, it) },
            onPostpone = {
                val tomorrow = OffsetDateTime.now()
                    .plusDays(1)
                    .withSecond(0)
                    .withNano(0)
                    .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                signalRClient.postponeReminder(reminder.id, tomorrow)
            }
        )
    }

    Column(Modifier.fillMaxSize()) {
        AlarmTopBar(onBack = onBack, onHistory = { showStatistics = true })

        // Pinned panel: Dismiss while ringing/snoozing, otherwise Still awake.
        Column(Modifier.fillMaxWidth().padding(horizontal = OmniSpace.S4).padding(bottom = OmniSpace.S2)) {
            if (isRinging || isSnoozing) {
                val dismissText = if (com.omni.sync.utils.AlarmScheduler.isBedtimeAlarmId(activeAlarmId))
                    "Time for bed" else activeAlarm?.dismissText

                OmniCard(Modifier.fillMaxWidth().padding(vertical = OmniSpace.S3), glow = true) {
                    Column(
                        Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(OmniSpace.S3)
                    ) {
                        StatusBadge(if (isRinging) "Ringing" else "Snoozing", if (isRinging) Tone.Accent else Tone.Warn)
                        if (!dismissText.isNullOrBlank()) {
                            Text(
                                dismissText,
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                                color = OmniColors.Text
                            )
                        }
                        OmniButton(
                            onClick = { AlarmService.stopAlarm(context, activeAlarmId, isActiveAlarmRepeating) },
                            modifier = Modifier.fillMaxWidth().height(64.dp),
                            variant = OmniButtonVariant.Primary
                        ) {
                            Text(if (isRinging) "Dismiss alarm" else "Cancel snooze", style = MaterialTheme.typography.titleLarge)
                        }
                    }
                }
            } else {
                val wakeAlarms = alarms.filter { it.enabled && it.isWakeAlarm }
                val todayWakeAlarm = wakeAlarms.map { alarm ->
                    alarm to com.omni.sync.utils.WakeAlarmActions.nextTrigger(alarm, currentTime)
                }.filter { (_, at) -> at > currentTime && at - currentTime <= 12L * 60 * 60 * 1000 }
                    .firstOrNull { (_, triggerTime) ->
                        val trigger = Calendar.getInstance().apply { timeInMillis = triggerTime }
                        val today = Calendar.getInstance().apply { timeInMillis = currentTime }
                        trigger.get(Calendar.YEAR) == today.get(Calendar.YEAR) &&
                            trigger.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)
                    }

                // Still Awake also starts the media timer when there is no enabled wake alarm.
                OmniButton(
                    onClick = { com.omni.sync.utils.WakeAlarmActions.stillAwake(context) },
                    modifier = Modifier.fillMaxWidth().padding(top = OmniSpace.S2).height(64.dp),
                    variant = OmniButtonVariant.Primary
                ) { Text("Still awake", style = MaterialTheme.typography.titleLarge) }

                if (todayWakeAlarm != null) {
                    OmniButton(
                        onClick = { dismissUpcomingAlarm(todayWakeAlarm.first) },
                        modifier = Modifier.fillMaxWidth().padding(top = OmniSpace.S2),
                        variant = OmniButtonVariant.Danger
                    ) {
                        Icon(Icons.Default.AlarmOff, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(OmniSpace.S2))
                        Text("Dismiss today's alarm, at ${timeFormat.format(Date(todayWakeAlarm.second))}")
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OmniSpace.S4),
            verticalArrangement = Arrangement.spacedBy(OmniSpace.S3)
        ) {
            Spacer(Modifier.height(OmniSpace.S2))
            SectionLabel("Alarms")

            // The first enabled alarm is the one that matters most tonight, so it gets the glow.
            val highlightId = alarms.firstOrNull { it.enabled }?.id
            alarms.forEachIndexed { index, storedAlarm ->
                val alarm = storedAlarm.resolvedForNextTrigger()
                key(alarm.id) {
                    AlarmCard(
                        alarmNumber = index + 1,
                        alarm = alarm,
                        targetAlarm = storedAlarm,
                        gradualDefaults = config,
                        onAlarmChange = { updateSchedule(alarm.id, it) },
                        onRepeatChangeScopeChange = { updateRepeatChangeScope(alarm.id, it) },
                        onDelete = {
                            AlarmScheduler.cancelAlarm(context, alarm.id)
                            val updatedAlarms = alarms.filterNot { it.id == alarm.id }
                            alarms = updatedAlarms
                            saveAlarms(updatedAlarms)
                        },
                        availableSounds = availableAlarmSounds,
                        timeFormat = timeFormat,
                        onShowTimePicker = { editingTarget = false; showTimePicker = alarm.id },
                        onShowTargetPicker = { editingTarget = true; showTimePicker = alarm.id },
                        onShowDatePicker = { showDatePicker = alarm.id },
                        onShowSoundPicker = { showSoundPicker = alarm.id },
                        hideOptionsWhenDisabled = index > 0,
                        highlighted = storedAlarm.id == highlightId,
                        macros = appConfig.macros,
                        quickActions = appConfig.notificationActions.ifEmpty {
                            mainViewModel.configManager.getDefaultNotificationActions()
                        }
                    )
                }
            }
            if (alarms.isEmpty()) {
                Text("No alarms yet. Add one to set a wake-up time.", style = MaterialTheme.typography.bodyMedium, color = OmniColors.Muted)
            }

            OmniButton(
                onClick = {
                    val id = AlarmStore.nextId(alarms)
                    val updatedAlarms = alarms + AlarmData(id = id)
                    alarms = updatedAlarms
                    saveAlarms(updatedAlarms)
                },
                modifier = Modifier.fillMaxWidth(),
                variant = OmniButtonVariant.Ghost
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(OmniSpace.S2))
                Text("Add alarm")
            }

            ReminderGroup("Reminders", omniTimeSensitive, reminderRow)
            ReminderGroup("Tasks", omniTasks, reminderRow)

            // --- Permissions Check ---
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
                !android.provider.Settings.canDrawOverlays(context)
            ) {
                OmniCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Permission needed", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        StatusBadge("Missing", Tone.Bad)
                    }
                    Text(
                        "To open the alarm screen when it rings, allow OmniSync to display over other apps.",
                        style = MaterialTheme.typography.bodySmall,
                        color = OmniColors.Muted,
                        modifier = Modifier.padding(top = OmniSpace.S1, bottom = OmniSpace.S3)
                    )
                    OmniButton(
                        onClick = {
                            val intent = Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        variant = OmniButtonVariant.Secondary
                    ) { Text("Open permission settings") }
                }
            }

            Spacer(Modifier.height(OmniSpace.S2))
            SectionLabel("Gradual wake defaults")
            OmniCard(Modifier.fillMaxWidth()) {
                Text(
                    "Starts quiet and gets louder each round. Used by every alarm without its own settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = OmniColors.Muted,
                    modifier = Modifier.padding(bottom = OmniSpace.S2)
                )
                AdjustableSettingRow("Initial volume", "${config.initialVolume}%", config.initialVolume, { config = config.copy(initialVolume = it); saveAlarms() }, 0, 100)
                AdjustableSettingRow("Ring length", "${config.alarmDuration}s", config.alarmDuration, { config = config.copy(alarmDuration = it); saveAlarms() }, 1, 300)
                AdjustableSettingRow("Auto-snooze", "${config.snoozeDuration} min", config.snoozeDuration, { config = config.copy(snoozeDuration = it); saveAlarms() }, 1, 60)
                AdjustableSettingRow("Volume step", "+${config.volumeIncrement}%", config.volumeIncrement, { config = config.copy(volumeIncrement = it); saveAlarms() }, 1, 20)
                AdjustableSettingRow("Max rounds", "${config.maxRepetitions}", config.maxRepetitions, { config = config.copy(maxRepetitions = it); saveAlarms() }, 1, 20)
            }

            OmniCard(Modifier.fillMaxWidth()) {
                Text("Calendar alert types", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.padding(top = OmniSpace.S2), verticalArrangement = Arrangement.spacedBy(OmniSpace.S1)) {
                    TierRow("Task", "A notification only, no ringing.")
                    TierRow("Reminder", "Gradual alarm: starts quiet, repeats louder until dismissed.")
                    TierRow("Alarm", "Rings at full volume right away.")
                }
                Text(
                    "Trial: every calendar event is treated as a reminder, including all-day events. Needs the updated Hub.",
                    style = MaterialTheme.typography.bodySmall,
                    color = OmniColors.Faint,
                    modifier = Modifier.padding(top = OmniSpace.S2)
                )
            }

            Spacer(Modifier.height(OmniSpace.S6))
        }
    }

    showTimePicker?.let { alarmId ->
        val storedAlarm = alarms.firstOrNull { it.id == alarmId }
        val currentAlarm = if (editingTarget) storedAlarm else storedAlarm?.resolvedForNextTrigger()
        if (currentAlarm == null) {
            showTimePicker = null
            return@let
        }
        
        // Convert internal 12h to 24h for initialization
        val initHour = if (currentAlarm.isAM) {
             if (currentAlarm.hour == 12) 0 else currentAlarm.hour
        } else {
             if (currentAlarm.hour == 12) 12 else currentAlarm.hour + 12
        }

        MaterialTimePickerDialogWrapper(
            initialHour = initHour,
            initialMinute = currentAlarm.minute,
            onDismiss = { showTimePicker = null },
            onConfirm = { hour24, minute ->
                // Convert selected 24h back to internal 12h
                val isAM = hour24 < 12
                val hour12 = if (hour24 == 0 || hour24 == 12) 12 else hour24 % 12
                
                val updated = currentAlarm.copy(
                    hour = hour12, 
                    minute = minute, 
                    isAM = isAM, 
                    quickToggleMode = 0,
                    enabled = true // Auto-enable on time change
                )
                
                if (editingTarget && storedAlarm != null) {
                    val target = updated.copy(applyChangesToNextTriggerOnly = false, repeatDaily = true, scheduledDate = null,
                        nextTriggerOverride = storedAlarm.nextTriggerOverride)
                    alarms = alarms.map { if (it.id == alarmId) target else it }
                    com.omni.sync.utils.AlarmTrace.record("TARGET_EDIT", "before=" +
                        com.omni.sync.utils.AlarmTrace.describe(storedAlarm) + " after=" +
                        com.omni.sync.utils.AlarmTrace.describe(target))
                    saveAlarms(alarms)
                    AlarmScheduler.scheduleAlarm(context, alarmId, target, config)
                } else {
                    updateSchedule(alarmId,
                        updated.copy(applyChangesToNextTriggerOnly = currentAlarm.isWakeAlarm || currentAlarm.applyChangesToNextTriggerOnly),
                        manualNextWakeEdit = currentAlarm.isWakeAlarm)
                }
                showTimePicker = null
            }
        )
    }
    
    showDatePicker?.let { alarmId ->
        val currentAlarm = alarms.firstOrNull { it.id == alarmId }
        if (currentAlarm == null) {
            showDatePicker = null
            return@let
        }
        val datedAlarm = if (currentAlarm.isWakeAlarm) currentAlarm.resolvedForNextTrigger() else currentAlarm
        val cal = Calendar.getInstance()
        if (datedAlarm.scheduledDate != null) cal.timeInMillis = datedAlarm.scheduledDate!!
        
        android.app.DatePickerDialog(
            context,
            { _, year, month, day ->
                val newCal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, day)
                    // Keep existing time if possible, or default to alarm time
                    set(Calendar.HOUR_OF_DAY, if (currentAlarm.isAM) (if (currentAlarm.hour == 12) 0 else currentAlarm.hour) else (if (currentAlarm.hour == 12) 12 else currentAlarm.hour + 12))
                    set(Calendar.MINUTE, currentAlarm.minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val updated = datedAlarm.copy(
                    scheduledDate = newCal.timeInMillis,
                    repeatDaily = currentAlarm.isWakeAlarm || (currentAlarm.repeatDaily && currentAlarm.applyChangesToNextTriggerOnly),
                    enabled = true
                )
                updateSchedule(alarmId, updated, manualNextWakeEdit = currentAlarm.isWakeAlarm)
                showDatePicker = null
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).apply {
            datePicker.minDate = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            setOnDismissListener { showDatePicker = null }
            show()
        }
    }
    
    showSoundPicker?.let { alarmId ->
        val currentAlarm = alarms.firstOrNull { it.id == alarmId }?.resolvedForNextTrigger()
        if (currentAlarm == null) {
            showSoundPicker = null
            return@let
        }
        AlertDialog(
            onDismissRequest = { 
                showSoundPicker = null 
                if (mediaPlayer.isPlaying) mediaPlayer.stop()
            },
            title = { Text("Alarm sound") },
            text = {
                Column {
                    availableAlarmSounds.forEach { (soundId, soundName) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = currentAlarm.soundId == soundId,
                                onClick = {
                                    val updated = currentAlarm.copy(soundId = soundId)
                                    updateSchedule(alarmId, updated)
                                    playPreview(soundId)
                                }
                            )
                            Text(text = soundName, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                OmniButton(onClick = { 
                    showSoundPicker = null 
                    if (mediaPlayer.isPlaying) mediaPlayer.stop()
                },
                    variant = OmniButtonVariant.Primary) { Text("Done") }
            }
        )
    }
}

/**
 * Reminders/tasks as compact rows in one card. Lists are sorted by fire time, so the
 * first rows are the ones due soonest; the rest hide behind "Show all".
 */
@Composable
private fun ReminderGroup(title: String, reminders: List<ReminderData>, row: @Composable (ReminderData) -> Unit, collapsedCount: Int = 5) {
    if (reminders.isEmpty()) return
    var showAll by rememberSaveable(title) { mutableStateOf(false) }
    val shown = if (showAll) reminders else reminders.take(collapsedCount)
    Row(Modifier.fillMaxWidth().padding(top = OmniSpace.S2), verticalAlignment = Alignment.CenterVertically) {
        SectionLabel(title, Modifier.weight(1f))
        if (reminders.size > collapsedCount) {
            OmniButton(onClick = { showAll = !showAll }, variant = OmniButtonVariant.Ghost) {
                Text(if (showAll) "Show less" else "Show all ${reminders.size}")
            }
        }
    }
    OmniCard(Modifier.fillMaxWidth()) {
        shown.forEachIndexed { i, reminder ->
            if (i > 0) CardDivider()
            key(reminder.id) { row(reminder) }
        }
    }
}

/** Top bar for the alarm screen: back, title, and the alarm history dialog. */
@Composable
private fun AlarmTopBar(onBack: () -> Unit, onHistory: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = OmniSpace.S1),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OmniIconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = OmniColors.Text) }
        Text("Alarms", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        OmniButton(onClick = onHistory, variant = OmniButtonVariant.Ghost) { Text("History") }
    }
}

/** One setting with a switch. Subtitle explains the setting or shows its current effect. */
@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    enabled: Boolean = true
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = OmniSpace.S3)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) OmniColors.Text else OmniColors.Faint)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted)
        }
        OmniSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** A tappable setting that opens a picker. Label on the left, current value on the right. */
@Composable
private fun ValueRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            value, style = MaterialTheme.typography.bodyMedium, color = OmniColors.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = OmniSpace.S3).widthIn(max = 200.dp)
        )
        trailing?.invoke()
    }
}

@Composable
private fun TierRow(name: String, description: String) {
    Row {
        Text(name, style = MaterialTheme.typography.bodySmall, color = OmniColors.Text, modifier = Modifier.width(72.dp))
        Text(description, style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted)
    }
}

@Composable
private fun CardDivider() = HorizontalDivider(color = OmniColors.Border)

/** 24h "HH:mm" from the stored 12h fields. */
private fun hhmm(alarm: AlarmData): String = "%02d:%02d".format(alarm.hour % 12 + if (alarm.isAM) 0 else 12, alarm.minute)

@Composable
fun AlarmCard(
    alarmNumber: Int,
    alarm: AlarmData,
    targetAlarm: AlarmData,
    gradualDefaults: GradualConfig,
    onAlarmChange: (AlarmData) -> Unit,
    onRepeatChangeScopeChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
    availableSounds: List<Pair<String, String>>,
    timeFormat: SimpleDateFormat,
    onShowTimePicker: () -> Unit,
    onShowTargetPicker: () -> Unit,
    onShowDatePicker: () -> Unit,
    onShowSoundPicker: () -> Unit,
    hideOptionsWhenDisabled: Boolean,
    macros: List<com.omni.sync.data.model.Macro>,
    quickActions: List<com.omni.sync.data.model.NotificationAction>,
    highlighted: Boolean = false
) {
    val context = LocalContext.current
    var hoursClicked by remember { mutableStateOf(false) }
    var latestPicker by remember { mutableStateOf(false) }
    var accessibilityHelpUntil by remember { mutableLongStateOf(0L) }
    LaunchedEffect(accessibilityHelpUntil) {
        if (accessibilityHelpUntil != 0L) {
            delay((accessibilityHelpUntil - System.currentTimeMillis()).coerceAtLeast(0))
            accessibilityHelpUntil = 0L
        }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(30_000) } }
    if (latestPicker) {
        val minutes = alarm.latestWakeMinutes ?: 720
        MaterialTimePickerDialogWrapper(minutes / 60, minutes % 60,
            onDismiss = { latestPicker = false },
            onConfirm = { h, m -> onAlarmChange(alarm.copy(latestWakeMinutes = h * 60 + m)); latestPicker = false })
    }

    // Display time (24h). Wake alarms show their real next trigger, which may be a one-time override.
    val hour24 = if (alarm.isAM) {
        if (alarm.hour == 12) 0 else alarm.hour
    } else {
        if (alarm.hour == 12) 12 else alarm.hour + 12
    }
    val displayCal = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour24)
        set(Calendar.MINUTE, alarm.minute)
        if (alarm.isWakeAlarm) timeInMillis = com.omni.sync.utils.WakeAlarmActions.nextTrigger(targetAlarm, now)
    }
    val summary = when {
        !alarm.enabled -> "Off"
        alarm.isWakeAlarm -> "Wake alarm, daily"
        alarm.repeatDaily -> "Daily at ${timeFormat.format(displayCal.time)}"
        else -> "Once at ${timeFormat.format(displayCal.time)}"
    }

    OmniCard(Modifier.fillMaxWidth(), glow = highlighted && alarm.enabled) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Alarm $alarmNumber", style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = if (alarm.enabled) OmniColors.Muted else OmniColors.Faint)
            }
            OmniIconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Delete alarm", tint = OmniColors.Faint) }
            OmniIconSwitch(alarm.enabled, { onAlarmChange(alarm.copy(enabled = it)) }, Icons.Default.Alarm, "Alarm $alarmNumber on")
        }

        val showContent = !hideOptionsWhenDisabled || alarm.enabled
        AnimatedVisibility(visible = showContent, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.padding(top = OmniSpace.S3), verticalArrangement = Arrangement.spacedBy(OmniSpace.S2)) {
                // The time is the hero. Tap it to change.
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(OmniColors.Surface2)
                        .border(1.dp, OmniColors.Border, MaterialTheme.shapes.medium)
                        .clickable(onClick = onShowTimePicker)
                        .padding(vertical = OmniSpace.S4, horizontal = OmniSpace.S3),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        if (alarm.isWakeAlarm) "Next wake" else "Rings at",
                        style = MaterialTheme.typography.labelMedium, color = OmniColors.Muted
                    )
                    Text(
                        timeFormat.format(displayCal.time),
                        style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"),
                        color = if (alarm.enabled) OmniColors.Text else OmniColors.Faint
                    )
                    if (alarm.isWakeAlarm) {
                        Text(SimpleDateFormat("EEEE d MMM", Locale.getDefault()).format(displayCal.time), style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted)
                        if (targetAlarm.nextTriggerOverride != null) {
                            Text("Changed for this time only", style = MaterialTheme.typography.bodySmall, color = OmniColors.AccentText)
                        }
                    }
                    Text("Tap to change", style = MaterialTheme.typography.labelSmall, color = OmniColors.Faint, modifier = Modifier.padding(top = OmniSpace.S1))
                }

                // Cycles Off -> 8h 30m -> 8h 45m -> 9h from now.
                OmniButton(
                    onClick = {
                        val newMode = if (!hoursClicked) 1 else (alarm.quickToggleMode + 1) % 4
                        hoursClicked = true
                        val cal = Calendar.getInstance()
                        when (newMode) {
                            1 -> cal.add(Calendar.HOUR_OF_DAY, 8).also { cal.add(Calendar.MINUTE, 30) }
                            2 -> cal.add(Calendar.HOUR_OF_DAY, 8).also { cal.add(Calendar.MINUTE, 45) }
                            3 -> cal.add(Calendar.HOUR_OF_DAY, 9)
                        }
                        val hour12 = if (newMode == 0) alarm.hour else {
                            val h24 = cal.get(Calendar.HOUR_OF_DAY)
                            if (h24 == 0) 12 else if (h24 > 12) h24 - 12 else h24
                        }
                        val isAM = if (newMode == 0) alarm.isAM else cal.get(Calendar.AM_PM) == Calendar.AM
                        onAlarmChange(alarm.copy(
                            quickToggleMode = newMode,
                            hour = hour12,
                            minute = if (newMode == 0) alarm.minute else cal.get(Calendar.MINUTE),
                            isAM = isAM,
                            scheduledDate = if (newMode == 0) alarm.scheduledDate else null,
                            enabled = true
                        ))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    variant = OmniButtonVariant.Secondary
                ) {
                    val text = when (alarm.quickToggleMode) {
                        1 -> "8h 30m"
                        2 -> "8h 45m"
                        3 -> "9h"
                        else -> "off"
                    }
                    Text("Sleep for: $text")
                }

                CardDivider()

                ValueRow(
                    label = "Date",
                    value = alarm.scheduledDate?.let { SimpleDateFormat("EEE d MMM yyyy", Locale.getDefault()).format(Date(it)) } ?: "Any day",
                    onClick = onShowDatePicker,
                    trailing = if (alarm.scheduledDate != null) {
                        {
                            OmniIconButton(onClick = { onAlarmChange(alarm.copy(scheduledDate = null)) }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Default.Close, "Clear date", modifier = Modifier.size(16.dp), tint = OmniColors.Muted)
                            }
                        }
                    } else null
                )

                ToggleRow(
                    title = "Wake alarm",
                    subtitle = "Repeats daily, with a target and a latest wake time",
                    checked = alarm.isWakeAlarm,
                    onCheckedChange = { onAlarmChange(alarm.copy(isWakeAlarm = it, applyChangesToNextTriggerOnly = false)) }
                )
                if (alarm.isWakeAlarm) {
                    ValueRow("Daily target", hhmm(targetAlarm), onShowTargetPicker)
                    val latest = alarm.latestWakeMinutes ?: 720
                    ValueRow("Latest wake time", "%02d:%02d".format(latest / 60, latest % 60), { latestPicker = true })
                    val bedtime = com.omni.sync.utils.AlarmScheduler.nextBedtimeTrigger(targetAlarm, now)
                    ToggleRow(
                        title = "Bedtime alarm",
                        subtitle = "Gradual alarm 10h before the target, next on " +
                            SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(bedtime)),
                        checked = targetAlarm.bedtimeAlarmEnabled,
                        onCheckedChange = { onAlarmChange(alarm.copy(bedtimeAlarmEnabled = it)) }
                    )
                    ToggleRow(
                        title = "Auto still awake",
                        subtitle = "Uses phone activity to tell when you're still up",
                        checked = alarm.autoStillAwake,
                        onCheckedChange = {
                            accessibilityHelpUntil = if (it) System.currentTimeMillis() + 10_000 else 0L
                            onAlarmChange(alarm.copy(autoStillAwake = it))
                        }
                    )
                    if (accessibilityHelpUntil != 0L) {
                        val service = remember(now) { com.omni.sync.service.OmniAccessibilityService.getInstance() }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(OmniSpace.S2)) {
                            StatusBadge(if (service != null) "Connected" else "Not connected", if (service != null) Tone.Ok else Tone.Warn)
                            Text("Phone activity detection", style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted)
                        }
                        Text("Turn on OmniSync in Android Accessibility, under Installed apps.", style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted)
                        OmniButton(
                            onClick = { context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                            modifier = Modifier.fillMaxWidth(),
                            variant = OmniButtonVariant.Secondary
                        ) { Text("Open accessibility settings") }
                    }
                }

                ToggleRow(
                    title = "Repeat daily",
                    subtitle = if (alarm.isWakeAlarm) "Wake alarms always repeat" else null,
                    checked = alarm.repeatDaily,
                    enabled = !alarm.isWakeAlarm,
                    onCheckedChange = { onAlarmChange(alarm.copy(repeatDaily = it, scheduledDate = if (it) null else alarm.scheduledDate)) }
                )
                if (alarm.repeatDaily && !alarm.isWakeAlarm) {
                    ToggleRow(
                        title = "Edits apply to next time only",
                        subtitle = if (alarm.applyChangesToNextTriggerOnly) "Only the next ring changes" else "Every daily ring changes",
                        checked = alarm.applyChangesToNextTriggerOnly,
                        onCheckedChange = onRepeatChangeScopeChange
                    )
                }

                ValueRow("Sound", availableSounds.find { it.first == alarm.soundId }?.second ?: "Choose", onShowSoundPicker)

                ToggleRow(
                    title = "Gradual wake",
                    subtitle = "Starts quiet and gets louder",
                    checked = alarm.useGradual,
                    onCheckedChange = { onAlarmChange(alarm.copy(useGradual = it)) }
                )
                if (alarm.useGradual) {
                    ToggleRow(
                        title = "Own gradual settings",
                        subtitle = if (alarm.gradualOverride == null) "Using the defaults below" else null,
                        checked = alarm.gradualOverride != null,
                        onCheckedChange = { onAlarmChange(alarm.copy(gradualOverride = if (it) gradualDefaults.copy() else null)) }
                    )
                    alarm.gradualOverride?.let { override ->
                        AdjustableSettingRow("Initial volume", "${override.initialVolume}%", override.initialVolume,
                            { onAlarmChange(alarm.copy(gradualOverride = override.copy(initialVolume = it))) }, 0, 100)
                        AdjustableSettingRow("Ring length", "${override.alarmDuration}s", override.alarmDuration,
                            { onAlarmChange(alarm.copy(gradualOverride = override.copy(alarmDuration = it))) }, 1, 300)
                        AdjustableSettingRow("Auto-snooze", "${override.snoozeDuration} min", override.snoozeDuration,
                            { onAlarmChange(alarm.copy(gradualOverride = override.copy(snoozeDuration = it))) }, 1, 60)
                        AdjustableSettingRow("Volume step", "+${override.volumeIncrement}%", override.volumeIncrement,
                            { onAlarmChange(alarm.copy(gradualOverride = override.copy(volumeIncrement = it))) }, 1, 20)
                        AdjustableSettingRow("Max rounds", "${override.maxRepetitions}", override.maxRepetitions,
                            { onAlarmChange(alarm.copy(gradualOverride = override.copy(maxRepetitions = it))) }, 1, 20)
                    }
                }

                CardDivider()
                SectionLabel("Automation", Modifier.padding(top = OmniSpace.S1))

                AutomationActionPicker(
                    label = "When it rings",
                    selectedMacroScript = alarm.macroOnTrigger,
                    selectedActionId = alarm.quickActionOnTriggerId,
                    macros = macros,
                    actions = quickActions,
                    dismissDelaySeconds = null,
                    onSave = { macroScript, actionId, _ ->
                        onAlarmChange(alarm.copy(macroOnTrigger = macroScript, quickActionOnTriggerId = actionId))
                    }
                )

                AutomationActionPicker(
                    label = "When dismissed",
                    selectedMacroScript = alarm.macroOnDismiss,
                    selectedActionId = alarm.quickActionOnDismissId,
                    macros = macros,
                    actions = quickActions,
                    dismissDelaySeconds = alarm.dismissActionDelaySeconds,
                    onSave = { macroScript, actionId, delaySeconds ->
                        onAlarmChange(
                            alarm.copy(
                                macroOnDismiss = macroScript,
                                quickActionOnDismissId = actionId,
                                dismissActionDelaySeconds = delaySeconds
                            )
                        )
                    }
                )

                OmniTextField(
                    value = alarm.dismissText ?: "",
                    onValueChange = { onAlarmChange(alarm.copy(dismissText = it)) },
                    label = "Message while ringing",
                    hint = "For example: Leave for the airport"
                )
            }
        }
    }
}

private enum class AutomationActionKind {
    NONE,
    MACRO,
    QUICK_ACTION
}

private enum class DelayUnit(val multiplierSeconds: Int) {
    SECONDS(1),
    MINUTES(60)
}

@Composable
private fun AutomationActionPicker(
    label: String,
    selectedMacroScript: String?,
    selectedActionId: String?,
    macros: List<com.omni.sync.data.model.Macro>,
    actions: List<com.omni.sync.data.model.NotificationAction>,
    dismissDelaySeconds: Int?,
    onSave: (macroScript: String?, actionId: String?, delaySeconds: Int) -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }
    val selectedMacro = macros.find { it.script == selectedMacroScript }
    val selectedAction = actions.find { it.id == selectedActionId }
    val selectionName = selectedMacro?.name ?: selectedAction?.label ?: "None"
    val delaySummary = dismissDelaySeconds
        ?.takeIf { it > 0 }
        ?.let { ", after ${formatAutomationDelay(it)}" }
        .orEmpty()

    ValueRow(label, selectionName + delaySummary, { showDialog = true })

    if (!showDialog) return

    var pendingKind by remember {
        mutableStateOf(
            when {
                selectedMacroScript != null -> AutomationActionKind.MACRO
                selectedActionId != null -> AutomationActionKind.QUICK_ACTION
                else -> AutomationActionKind.NONE
            }
        )
    }
    var pendingMacroScript by remember { mutableStateOf(selectedMacroScript) }
    var pendingActionId by remember { mutableStateOf(selectedActionId) }
    val initialDelay = dismissDelaySeconds ?: 0
    var delayUnit by remember {
        mutableStateOf(
            if (initialDelay >= 60 && initialDelay % 60 == 0) DelayUnit.MINUTES
            else DelayUnit.SECONDS
        )
    }
    var delayAmount by remember {
        mutableStateOf(
            (initialDelay / if (initialDelay >= 60 && initialDelay % 60 == 0) 60 else 1).toString()
        )
    }
    val parsedDelayAmount = delayAmount.toLongOrNull()
    val calculatedDelaySeconds = parsedDelayAmount?.times(delayUnit.multiplierSeconds)
    val delayIsValid = dismissDelaySeconds == null ||
        (calculatedDelaySeconds != null && calculatedDelaySeconds in 0..86_400)

    AlertDialog(
        onDismissRequest = { showDialog = false },
        title = { Text(label) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AutomationChoiceRow(
                    label = "None",
                    selected = pendingKind == AutomationActionKind.NONE,
                    onClick = {
                        pendingKind = AutomationActionKind.NONE
                        pendingMacroScript = null
                        pendingActionId = null
                    }
                )

                if (macros.isNotEmpty()) {
                    SectionLabel("Macros", Modifier.padding(top = OmniSpace.S2))
                    macros.forEach { macro ->
                        AutomationChoiceRow(
                            label = macro.name,
                            selected = pendingKind == AutomationActionKind.MACRO &&
                                pendingMacroScript == macro.script,
                            onClick = {
                                pendingKind = AutomationActionKind.MACRO
                                pendingMacroScript = macro.script
                                pendingActionId = null
                            }
                        )
                    }
                }

                if (actions.isNotEmpty()) {
                    SectionLabel("Quick actions", Modifier.padding(top = OmniSpace.S2))
                    actions.forEach { action ->
                        AutomationChoiceRow(
                            label = action.label,
                            selected = pendingKind == AutomationActionKind.QUICK_ACTION &&
                                pendingActionId == action.id,
                            onClick = {
                                pendingKind = AutomationActionKind.QUICK_ACTION
                                pendingActionId = action.id
                                pendingMacroScript = null
                            }
                        )
                    }
                }

                if (dismissDelaySeconds != null) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp), color = OmniColors.Border)
                    SectionLabel("Delay after dismissal")
                    OmniFormField(
                        value = delayAmount,
                        onValueChange = { value ->
                            if (value.all(Char::isDigit)) delayAmount = value
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Delay") },
                        isError = !delayIsValid,
                        supportingText = {
                            Text(if (delayIsValid) "Use 0 for no delay" else "Enter a delay up to 24 hours")
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = delayUnit == DelayUnit.SECONDS,
                            onClick = { delayUnit = DelayUnit.SECONDS },
                            label = { Text("Seconds") }
                        )
                        FilterChip(
                            selected = delayUnit == DelayUnit.MINUTES,
                            onClick = { delayUnit = DelayUnit.MINUTES },
                            label = { Text("Minutes") }
                        )
                    }
                }
            }
        },
        confirmButton = {
            OmniButton(
                enabled = delayIsValid,
                onClick = {
                    onSave(
                        pendingMacroScript.takeIf { pendingKind == AutomationActionKind.MACRO },
                        pendingActionId.takeIf { pendingKind == AutomationActionKind.QUICK_ACTION },
                        calculatedDelaySeconds?.toInt() ?: 0
                    )
                    showDialog = false
                },
                variant = OmniButtonVariant.Primary
            ) { Text("Save") }
        },
        dismissButton = {
            OmniButton(onClick = { showDialog = false }, variant = OmniButtonVariant.Ghost) { Text("Cancel") }
        }
    )
}

/**
 * Upcoming Calendar occurrences are distinct reminders, but only the next pending
 * occurrence of a series needs a row. Due/claimed occurrences remain visible so
 * an outstanding alert is never hidden by the next occurrence in its series.
 */
private fun visibleOmniReminders(reminders: List<ReminderData>, nowMillis: Long): List<ReminderData> {
    val nextBySeries = mutableMapOf<Pair<String?, String>, ReminderData>()
    val visible = mutableListOf<ReminderData>()
    reminders.filterNot { it.isTerminal }.forEach { reminder ->
        val series = reminder.recurrenceSeriesId?.takeIf { it.isNotBlank() }
        val fireAt = ReminderDelivery.fireTime(reminder)
        if (reminder.source != 1 || reminder.ownership != 0 || series == null ||
            fireAt == null || fireAt <= nowMillis
        ) {
            visible += reminder
        } else {
            val key = reminder.sourceCalendarId to series
            val previous = nextBySeries[key]
            if (previous == null || fireAt < (ReminderDelivery.fireTime(previous) ?: Long.MAX_VALUE)) {
                nextBySeries[key] = reminder
            }
        }
    }
    return (visible + nextBySeries.values).sortedWith(
        compareBy<ReminderData>({ ReminderDelivery.fireTime(it) ?: Long.MAX_VALUE }, { it.id })
    )
}

@Composable
private fun OmniReminderRow(
    reminder: ReminderData,
    nowMillis: Long,
    onDone: () -> Unit,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit,
    onReschedule: (String) -> Unit,
    onPostpone: () -> Unit
) {
    val context = LocalContext.current
    var menuExpanded by remember(reminder.id) { mutableStateOf(false) }
    val isDue = reminder.state == 1 ||
        (ReminderDelivery.fireTime(reminder)?.let { it <= nowMillis } == true)
    val kindLabel = when (reminder.kind) {
        2 -> "Alarm"
        1 -> "Reminder"
        else -> "Task"
    }
    val stateLabel = when {
        isDue -> "Due"
        reminder.state == 2 -> "Postponed"
        else -> null
    }

    Column(Modifier.fillMaxWidth().padding(vertical = OmniSpace.S2)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(reminder.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    buildString {
                        append(kindLabel)
                        if (reminder.source == 1) append(" from Google")
                        append(", ")
                        append(formatReminderDue(reminder.nextFireAt ?: reminder.dueAt))
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = OmniColors.Muted
                )
            }
            stateLabel?.let { StatusBadge(it, if (isDue) Tone.Warn else Tone.Neutral, Modifier.padding(start = OmniSpace.S2)) }

            if (!isDue) {
                Box {
                    OmniIconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.MoreVert, contentDescription = "Reminder options", tint = OmniColors.Muted)
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(
                            text = { Text("Reschedule") },
                            onClick = {
                                menuExpanded = false
                                showReminderReschedulePicker(context, reminder, onReschedule)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Skip this time") },
                            onClick = {
                                menuExpanded = false
                                onDismiss()
                            }
                        )
                    }
                }
            }
        }

        if (isDue) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = OmniSpace.S3),
                horizontalArrangement = Arrangement.spacedBy(OmniSpace.S2)
            ) {
                if (reminder.kind == 0) {
                    OmniButton(onClick = onDone, modifier = Modifier.weight(1f), variant = OmniButtonVariant.Secondary) { Text("Done") }
                    OmniButton(onClick = onPostpone, modifier = Modifier.weight(1f), variant = OmniButtonVariant.Secondary) { Text("Tomorrow") }
                    OmniButton(onClick = onDismiss, variant = OmniButtonVariant.Ghost) { Text("Remove") }
                } else {
                    OmniButton(onClick = onDismiss, modifier = Modifier.weight(1f), variant = OmniButtonVariant.Secondary) { Text("Dismiss") }
                    OmniButton(onClick = onSnooze, modifier = Modifier.weight(1f), variant = OmniButtonVariant.Secondary) { Text("Snooze 10 min") }
                }
            }
        }
    }
}

/** Select a local wall-clock date/time and send the resulting offset-aware instant to OmniHub. */
private fun showReminderReschedulePicker(
    context: Context,
    reminder: ReminderData,
    onReschedule: (String) -> Unit
) {
    val initial = runCatching {
        OffsetDateTime.parse(reminder.nextFireAt ?: reminder.dueAt)
            .atZoneSameInstant(ZoneId.systemDefault())
    }.getOrElse { java.time.ZonedDateTime.now() }
    DatePickerDialog(context, { _, year, month, day ->
        TimePickerDialog(context, { _, hour, minute ->
            val selected = java.time.LocalDateTime.of(year, month + 1, day, hour, minute)
                .atZone(ZoneId.systemDefault())
            if (selected.toInstant().isAfter(java.time.Instant.now())) {
                onReschedule(selected.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
            } else {
                Toast.makeText(context, "Choose a future time", Toast.LENGTH_SHORT).show()
            }
        }, initial.hour, initial.minute, true).show()
    }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
}

private fun formatReminderDue(value: String): String {
    return runCatching {
        OffsetDateTime.parse(value)
            .atZoneSameInstant(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("EEE d MMM HH:mm"))
    }.getOrElse {
        value
    }
}

@Composable
private fun AutomationChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}

private fun formatAutomationDelay(seconds: Int): String = when {
    seconds % 3600 == 0 -> "${seconds / 3600}h"
    seconds % 60 == 0 -> "${seconds / 60} min"
    else -> "${seconds}s"
}

/** Number setting with - / + steppers. Value is shown in tabular figures so it doesn't jump. */
@Composable
fun AdjustableSettingRow(label: String, valueText: String, value: Int, onValueChange: (Int) -> Unit, minValue: Int, maxValue: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        StepButton("−", enabled = value > minValue) { onValueChange(value - 1) }
        Text(
            valueText,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            textAlign = TextAlign.Center,
            modifier = Modifier.width(64.dp)
        )
        StepButton("+", enabled = value < maxValue) { onValueChange(value + 1) }
    }
}

@Composable
private fun StepButton(symbol: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(36.dp)
            .clip(MaterialTheme.shapes.small)
            .background(OmniColors.Surface2)
            .border(1.dp, OmniColors.BorderStrong, MaterialTheme.shapes.small)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, style = MaterialTheme.typography.titleMedium, color = if (enabled) OmniColors.Text else OmniColors.Faint)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MaterialTimePickerDialogWrapper(initialHour: Int, initialMinute: Int, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    val state = rememberTimePickerState(initialHour = initialHour, initialMinute = initialMinute, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { OmniButton(onClick = { onConfirm(state.hour, state.minute) }, variant = OmniButtonVariant.Primary) { Text("OK") } },
        dismissButton = { OmniButton(onClick = onDismiss, variant = OmniButtonVariant.Ghost) { Text("Cancel") } },
        text = { Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(state = state) } }
    )
}
