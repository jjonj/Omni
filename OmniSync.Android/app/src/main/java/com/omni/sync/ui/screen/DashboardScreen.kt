package com.omni.sync.ui.screen

import omni.ui.OmniIconButton

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.omni.sync.OmniSyncApplication
import com.omni.sync.data.repository.SignalRClient
import com.omni.sync.update.AndroidUpdateManager
import com.omni.sync.update.AndroidUpdatePhase
import com.omni.sync.update.AndroidUpdateState
import com.omni.sync.viewmodel.AppScreen
import com.omni.sync.viewmodel.MainViewModel
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant
import omni.ui.OmniCard
import omni.ui.OmniColors
import omni.ui.OmniSpace
import omni.ui.OmniTheme
import omni.ui.SectionLabel
import omni.ui.StatusBadge
import omni.ui.StatusDot
import omni.ui.Tone

// Dashboard (home) screen. First screen on OmniUI: it is wrapped in OmniTheme {} on its own,
// so the rest of the app keeps the old theme until it is migrated too.
//
// Job: check the PC link and fire quick PC actions.
// Primary action: Jarvis (voice) when connected, Wake PC when the Hub is unreachable.
// Highlight: the Hub card (ember glow).

enum class ConnectionStatus { CONNECTED, DISCONNECTED, ERROR, UNKNOWN }

private val timeFormat = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
private fun clock(ms: Long): String = timeFormat.format(java.util.Date(ms))

@Composable
fun DashboardScreen(modifier: Modifier = Modifier, signalRClient: SignalRClient, mainViewModel: MainViewModel) {
    val context = LocalContext.current
    val appConfig by mainViewModel.appConfig.collectAsState()
    val updateManager = remember(context) {
        (context.applicationContext as OmniSyncApplication).androidUpdateManager
    }
    val updateState by updateManager.state.collectAsState()
    val activeBaseUrl by mainViewModel.activeBaseUrl.collectAsState()
    val updateHubUrl = activeBaseUrl.ifBlank { appConfig.hubUrl }
    val connectionStateString by signalRClient.connectionState.collectAsState()
    val isConnected by mainViewModel.isConnected.collectAsState()
    val hasActiveWakeAlarm by mainViewModel.hasActiveWakeAlarm.collectAsState()
    val sleepDuration by mainViewModel.sleepDuration.collectAsState()
    val isSleeping by mainViewModel.isSleeping.collectAsState()
    val logs by mainViewModel.dashboardLogs.collectAsState()
    val hubLogs by mainViewModel.hubLogs.collectAsState()
    val isShowingHubLogs by mainViewModel.isShowingHubLogs.collectAsState()
    val displayLogs = if (isShowingHubLogs) hubLogs else logs
    val homeCards = rememberHomeCards(signalRClient, mainViewModel)
    val listState = rememberLazyListState()
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

    val connectionStatus = when {
        isConnected -> ConnectionStatus.CONNECTED
        connectionStateString.contains("Error", ignoreCase = true) -> ConnectionStatus.ERROR
        connectionStateString.contains("Disconnected", ignoreCase = true) -> ConnectionStatus.DISCONNECTED
        else -> ConnectionStatus.UNKNOWN
    }

    LaunchedEffect(isConnected) {
        if (isConnected) updateManager.checkForUpdate(updateHubUrl, appConfig.apiKey)
    }

    val wakePc = { mainViewModel.sendWakeOnLan(appConfig.wakeOnLanMac) }

    OmniTheme {
        Surface(modifier.fillMaxSize(), color = OmniColors.Bg) {
            Column(Modifier.fillMaxSize()) {
                DashboardTopBar(onSettings = { mainViewModel.navigateTo(AppScreen.SETTINGS) })

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = OmniSpace.S4, end = OmniSpace.S4, bottom = OmniSpace.S6)
                ) {
                    // Blocks are separated by gap() spacer items; log rows stay tight.
                    item(key = "home-cards") { HomeCardsSection(homeCards) }

                    item(key = "hub") {
                        HubConnectionCard(
                            connectionStatus = connectionStatus,
                            connectionMessage = connectionStateString,
                            onReconnect = { signalRClient.manualReconnect() },
                            onWake = wakePc
                        )
                    }

                    gap()
                    item(key = "actions") {
                        QuickActions(
                            isConnected = isConnected,
                            onJarvis = { signalRClient.requestVoiceCapture(SignalRClient.VoiceMode.JARVIS) },
                            onType = { signalRClient.requestVoiceCapture(SignalRClient.VoiceMode.TYPE) },
                            onAiClip = { sendClipboardToAi(context, isConnected, signalRClient, mainViewModel) },
                            onSleepPc = {
                                mainViewModel.addLog("Triggering Sleep...", LogType.INFO)
                                signalRClient.executeCommand("B:\\GDrive\\Tools\\05 Automation\\sleep.bat")
                            },
                            onTv = {
                                mainViewModel.addLog("Toggling TV...", LogType.INFO)
                                signalRClient.executeCommand("B:\\GDrive\\Tools\\05 Automation\\TVActive3\\tv_toggle.bat")
                            },
                            onWake = wakePc,
                            onAdbLog = {
                                mainViewModel.addLog("Capturing ADB logs...", LogType.INFO)
                                val scriptPath = "D:\\SSDProjects\\Omni\\OmniSync.Android\\extractcrash.py"
                                signalRClient.executeCommand("python \"$scriptPath\"")
                            },
                            onShutdown = {
                                mainViewModel.addLog("Triggering Shutdown...", LogType.WARNING)
                                signalRClient.executeCommand("D:\\SSDProjects\\Omni\\Omni.Other\\OmniPower\\OmniShutdown.exe")
                            }
                        )
                    }

                    gap()
                    item(key = "calendar") { CalendarDashboardCard(mainViewModel, isConnected) }

                    if (hasActiveWakeAlarm) {
                        gap()
                        item(key = "sleep") {
                            SleepTrackingCard(
                                isSleeping = isSleeping,
                                duration = sleepDuration,
                                onStartSleep = { mainViewModel.startSleep() },
                                onWokeUp = { mainViewModel.resetSleep() }
                            )
                        }
                    }

                    gap()
                    item(key = "update") {
                        AndroidUpdateCard(updateState, updateManager, updateHubUrl, appConfig.apiKey)
                    }

                    gap()
                    item(key = "log-header") {
                        LogHeader(
                            showingHub = isShowingHubLogs,
                            onShowApp = { if (isShowingHubLogs) mainViewModel.toggleLogSource() },
                            onShowHub = {
                                if (!isShowingHubLogs) {
                                    mainViewModel.fetchHubLogs(signalRClient)
                                    mainViewModel.toggleLogSource()
                                }
                            },
                            onCopy = {
                                val allLogs = displayLogs.joinToString("\n") { "[${clock(it.timestamp)}] ${it.message}" }
                                clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(allLogs))
                                mainViewModel.addLog("Copied log to clipboard", LogType.SUCCESS)
                            },
                            onClear = {
                                mainViewModel.clearLogs()
                                mainViewModel.addLog("Cleared log", LogType.INFO)
                            }
                        )
                    }

                    if (displayLogs.isEmpty()) {
                        item(key = "log-empty") {
                            Text(
                                if (isShowingHubLogs) "No Hub log lines yet. They load when the Hub answers." else "App events show up here as they happen.",
                                style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted,
                                modifier = Modifier.padding(vertical = OmniSpace.S2)
                            )
                        }
                    } else {
                        items(displayLogs) { LogItem(it) }
                    }
                }
            }
        }
    }
}

/** 12dp space between dashboard blocks (LazyColumn spacing would also split the log rows). */
private fun androidx.compose.foundation.lazy.LazyListScope.gap() = item { Spacer(Modifier.height(OmniSpace.S3)) }

@Composable
private fun DashboardTopBar(onSettings: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(start = OmniSpace.S4, end = OmniSpace.S1),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("OmniSync", style = MaterialTheme.typography.titleLarge, color = OmniColors.Text, modifier = Modifier.weight(1f))
        OmniIconButton(onClick = onSettings) {
            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = OmniColors.Muted)
        }
    }
}

/** Hub link status. Carries the glow: it's the one thing that decides whether anything else works. */
@Composable
fun HubConnectionCard(
    connectionStatus: ConnectionStatus,
    connectionMessage: String,
    onReconnect: () -> Unit,
    onWake: () -> Unit
) {
    val (statusText, tone) = when (connectionStatus) {
        ConnectionStatus.CONNECTED -> "Connected" to Tone.Ok
        ConnectionStatus.DISCONNECTED -> "Disconnected" to Tone.Warn
        ConnectionStatus.ERROR -> "Connection error" to Tone.Bad
        ConnectionStatus.UNKNOWN -> "Connecting" to Tone.Neutral
    }
    val connected = connectionStatus == ConnectionStatus.CONNECTED

    OmniCard(Modifier.fillMaxWidth(), glow = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(tone)
            Spacer(Modifier.width(OmniSpace.S2))
            Text("PC link", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            StatusBadge(statusText, tone)
        }
        if (connectionMessage.isNotBlank() && !connectionMessage.equals(statusText, ignoreCase = true)) {
            Text(
                connectionMessage, style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = OmniSpace.S1)
            )
        }
        if (!connected) {
            Row(Modifier.padding(top = OmniSpace.S3), horizontalArrangement = Arrangement.spacedBy(OmniSpace.S2)) {
                OmniButton(onWake, Modifier.weight(1f), OmniButtonVariant.Primary) {
                    Icon(Icons.Default.PowerSettingsNew, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(OmniSpace.S2))
                    Text("Wake PC")
                }
                OmniButton(onReconnect, Modifier.weight(1f)) { Text("Reconnect") }
            }
            Text(
                "Waking from outside home needs UDP port 9 forwarded to the PC, with a fixed IP for its MAC address.",
                style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted, modifier = Modifier.padding(top = OmniSpace.S2)
            )
        }
    }
}

/** Grid of PC shortcuts. Jarvis is the primary action while the Hub is reachable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickActions(
    isConnected: Boolean,
    onJarvis: () -> Unit,
    onType: () -> Unit,
    onAiClip: () -> Unit,
    onSleepPc: () -> Unit,
    onTv: () -> Unit,
    onWake: () -> Unit,
    onAdbLog: () -> Unit,
    onShutdown: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(OmniSpace.S2)) {
        SectionLabel("Quick actions", Modifier.padding(top = OmniSpace.S2))
        Row(horizontalArrangement = Arrangement.spacedBy(OmniSpace.S2)) {
            OmniButton(onJarvis, Modifier.weight(1f), if (isConnected) OmniButtonVariant.Primary else OmniButtonVariant.Secondary) {
                Text("Jarvis", maxLines = 1)
            }
            OmniButton(onType, Modifier.weight(1f)) {
                Text("Voice type", maxLines = 1)
            }
            // TooltipBox ignores a weight modifier, so the Box owns the width.
            Box(Modifier.weight(1f)) {
                TooltipBox(
                    positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
                    tooltip = { PlainTooltip { Text("Send clipboard text to your selected T3 session. Choose a session in AI first. In Legacy mode, uses the original AI session.") } },
                    state = rememberTooltipState()
                ) {
                    OmniButton(onAiClip, Modifier.fillMaxWidth()) {
                        Text("AI clip", maxLines = 1)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(OmniSpace.S2)) {
            OmniButton(onSleepPc, Modifier.weight(1f)) { Text("Sleep PC", maxLines = 1) }
            OmniButton(onTv, Modifier.weight(1f)) { Text("TV", maxLines = 1) }
            OmniButton(onWake, Modifier.weight(1f)) { Text("Wake PC", maxLines = 1) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(OmniSpace.S2)) {
            OmniButton(onAdbLog, Modifier.weight(1f)) { Text("Capture ADB log", maxLines = 1) }
            OmniButton(onShutdown, Modifier.weight(1f), OmniButtonVariant.Danger) { Text("Shut down PC", maxLines = 1) }
        }
    }
}

/** Sends the clipboard to the selected T3 session (or legacy AI) and opens the AI screen. */
private fun sendClipboardToAi(context: Context, isConnected: Boolean, signalRClient: SignalRClient, mainViewModel: MainViewModel) {
    fun toast(msg: String, long: Boolean = false) =
        android.widget.Toast.makeText(context, msg, if (long) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT).show()
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
    when {
        text.isNullOrBlank() -> toast("Clipboard is empty")
        !isConnected -> toast("Not sent: the Hub is disconnected", long = true)
        !signalRClient.legacyAiEnabled.value && signalRClient.selectedT3Id.value == null -> {
            toast("Open AI and choose a T3 session first", long = true)
            mainViewModel.navigateTo(AppScreen.AGENTS)
        }
        else -> {
            signalRClient.sendAiMessage("Summarize and analyze the following content from my clipboard:\n\n$text")
            toast("Sent clipboard to AI")
            mainViewModel.navigateTo(AppScreen.AGENTS)
        }
    }
}

@Composable
fun SleepTrackingCard(isSleeping: Boolean, duration: String, onStartSleep: () -> Unit, onWokeUp: () -> Unit) {
    OmniCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Sleep", style = MaterialTheme.typography.titleMedium)
                if (isSleeping) {
                    Text(duration, style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"))
                    Text("Estimated so far", style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted)
                } else {
                    Text("Not tracking", style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted)
                }
            }
            if (isSleeping) {
                OmniButton(onWokeUp) { Text("Woke up") }
            } else {
                OmniButton(onStartSleep) { Text("Start sleep") }
            }
        }
    }
}

@Composable
private fun AndroidUpdateCard(state: AndroidUpdateState, updateManager: AndroidUpdateManager, hubUrl: String, apiKey: String) {
    val busy = state.phase == AndroidUpdatePhase.CHECKING ||
        state.phase == AndroidUpdatePhase.DOWNLOADING ||
        state.phase == AndroidUpdatePhase.INSTALLING
    val installable = state.phase == AndroidUpdatePhase.AVAILABLE || state.phase == AndroidUpdatePhase.PERMISSION_REQUIRED
    val actionLabel = when (state.phase) {
        AndroidUpdatePhase.AVAILABLE -> "Install update"
        AndroidUpdatePhase.PERMISSION_REQUIRED -> "Continue install"
        else -> "Check for update"
    }

    // Nothing to do: one quiet line instead of a whole card.
    if (state.phase == AndroidUpdatePhase.CURRENT || state.phase == AndroidUpdatePhase.IDLE) {
        Row(Modifier.fillMaxWidth().padding(start = OmniSpace.S1), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (state.phase == AndroidUpdatePhase.CURRENT) "App is up to date" else "App updates come from the Hub",
                style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted, modifier = Modifier.weight(1f)
            )
            OmniButton(
                onClick = { updateManager.checkForUpdate(hubUrl, apiKey) },
                variant = OmniButtonVariant.Ghost) { Text("Check now") }
        }
        return
    }

    OmniCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("App update", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (installable) StatusBadge("Available", Tone.Accent)
        }
        if (state.message.isNotBlank()) {
            Text(state.message, style = MaterialTheme.typography.bodySmall, color = OmniColors.Muted, modifier = Modifier.padding(top = OmniSpace.S1))
        }
        if (state.progressPercent != null) {
            LinearProgressIndicator(
                progress = { state.progressPercent / 100f },
                modifier = Modifier.fillMaxWidth().padding(top = OmniSpace.S2),
                color = OmniColors.Accent,
                trackColor = OmniColors.Surface3
            )
        }
        OmniButton(
            onClick = {
                if (installable) updateManager.installAvailableUpdate(hubUrl, apiKey)
                else updateManager.checkForUpdate(hubUrl, apiKey)
            },
            modifier = Modifier.padding(top = OmniSpace.S3),
            enabled = !busy
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = OmniColors.Muted)
                Spacer(Modifier.width(OmniSpace.S2))
            }
            Text(actionLabel)
        }
    }
}

/** Log title, App/Hub source switch, and copy/clear actions. */
@Composable
private fun LogHeader(showingHub: Boolean, onShowApp: () -> Unit, onShowHub: () -> Unit, onCopy: () -> Unit, onClear: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = OmniSpace.S2), verticalAlignment = Alignment.CenterVertically) {
        SectionLabel("Log", Modifier.weight(1f))
        Segmented(listOf("App", "Hub"), if (showingHub) 1 else 0) { if (it == 0) onShowApp() else onShowHub() }
        OmniIconButton(onClick = onCopy) {
            Icon(Icons.Default.ContentCopy, contentDescription = "Copy log", tint = OmniColors.Muted, modifier = Modifier.size(18.dp))
        }
        if (!showingHub) {
            OmniButton(onClick = onClear, variant = OmniButtonVariant.Ghost) { Text("Clear") }
        }
    }
}

/** Small segmented control (gallery .o-seg). */
@Composable
private fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = MaterialTheme.shapes.small
    Row(
        Modifier.border(1.dp, OmniColors.Border, shape).background(OmniColors.Surface, shape).padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        options.forEachIndexed { i, label ->
            val active = i == selected
            Surface(
                onClick = { onSelect(i) },
                shape = MaterialTheme.shapes.extraSmall,
                color = if (active) OmniColors.Surface3 else OmniColors.Surface,
                contentColor = if (active) OmniColors.Text else OmniColors.Muted,
                modifier = Modifier.heightIn(min = 32.dp)
            ) {
                Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** One log row: mono time, then the message. Only non-info rows get a status color. */
@Composable
fun LogItem(log: LogEntry) {
    val textColor = when (log.type) {
        LogType.SUCCESS -> OmniColors.Ok
        LogType.ERROR -> OmniColors.Bad
        LogType.WARNING -> OmniColors.Warn
        LogType.INFO -> OmniColors.Text
    }
    // Long lines are cut to 2 lines; tap to expand (expanded text is selectable).
    var expanded by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .clickable { expanded = !expanded }
            .padding(vertical = 3.dp)
    ) {
        Text(
            clock(log.timestamp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = OmniColors.Faint,
            modifier = Modifier.padding(end = OmniSpace.S2)
        )
        if (expanded) {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(log.message, style = MaterialTheme.typography.bodySmall, color = textColor)
            }
        } else {
            Text(log.message, style = MaterialTheme.typography.bodySmall, color = textColor, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
