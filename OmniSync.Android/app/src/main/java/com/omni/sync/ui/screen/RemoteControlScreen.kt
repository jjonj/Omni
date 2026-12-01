package com.omni.sync.ui.screen

import com.omni.sync.ui.components.OmniPanel
import omni.ui.OmniIconButton

import android.content.Context
import android.content.ClipboardManager
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omni.sync.data.repository.SignalRClient
import com.omni.sync.viewmodel.MainViewModel
import com.omni.sync.viewmodel.AppScreen
import com.omni.sync.data.model.Macro
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.foundation.Image
import coil.imageLoader
import coil.request.SuccessResult
import com.omni.sync.utils.WindowsKeyCodes.VK_A
import com.omni.sync.utils.WindowsKeyCodes.VK_BACK
import com.omni.sync.utils.WindowsKeyCodes.VK_CONTROL
import com.omni.sync.utils.WindowsKeyCodes.VK_DELETE
import com.omni.sync.utils.WindowsKeyCodes.VK_DOWN
import com.omni.sync.utils.WindowsKeyCodes.VK_ESCAPE
import com.omni.sync.utils.WindowsKeyCodes.VK_LEFT
import com.omni.sync.utils.WindowsKeyCodes.VK_MENU
import com.omni.sync.utils.WindowsKeyCodes.VK_RETURN
import com.omni.sync.utils.WindowsKeyCodes.VK_RIGHT
import com.omni.sync.utils.WindowsKeyCodes.VK_SHIFT
import com.omni.sync.utils.WindowsKeyCodes.VK_TAB
import com.omni.sync.utils.WindowsKeyCodes.VK_UP
import com.omni.sync.utils.WindowsKeyCodes.VK_LWIN
import com.omni.sync.ui.components.CustomKeyboard
import com.omni.sync.ui.components.ActionKeyButton
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.layout.ContentScale
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.app.Activity
import android.content.Intent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import android.os.SystemClock

import android.view.HapticFeedbackConstants
import android.media.ToneGenerator
import android.media.AudioManager
import android.media.SoundPool
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.ui.platform.LocalView
import com.omni.sync.utils.WindowsKeyCodes.VK_F1
import com.omni.sync.utils.WindowsKeyCodes.VK_F10
import com.omni.sync.utils.WindowsKeyCodes.VK_F11
import com.omni.sync.utils.WindowsKeyCodes.VK_F12
import com.omni.sync.utils.WindowsKeyCodes.VK_F2
import com.omni.sync.utils.WindowsKeyCodes.VK_F3
import com.omni.sync.utils.WindowsKeyCodes.VK_F4
import com.omni.sync.utils.WindowsKeyCodes.VK_F5
import com.omni.sync.utils.WindowsKeyCodes.VK_F6
import com.omni.sync.utils.WindowsKeyCodes.VK_F7
import com.omni.sync.utils.WindowsKeyCodes.VK_F8
import com.omni.sync.utils.WindowsKeyCodes.VK_F9
import com.omni.sync.utils.WindowsKeyCodes.VK_CAPITAL
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_1
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_2
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_3
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_4
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_5
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_6
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_7
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_COMMA
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_MINUS
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_PERIOD
import com.omni.sync.utils.WindowsKeyCodes.VK_OEM_PLUS
import com.omni.sync.utils.WindowsKeyCodes.VK_SPACE
import com.omni.sync.utils.WindowsKeyCodes.VK_0
import com.omni.sync.utils.WindowsKeyCodes.VK_1
import com.omni.sync.utils.WindowsKeyCodes.VK_2
import com.omni.sync.utils.WindowsKeyCodes.VK_3
import com.omni.sync.utils.WindowsKeyCodes.VK_4
import com.omni.sync.utils.WindowsKeyCodes.VK_5
import com.omni.sync.utils.WindowsKeyCodes.VK_6
import com.omni.sync.utils.WindowsKeyCodes.VK_7
import com.omni.sync.utils.WindowsKeyCodes.VK_8
import com.omni.sync.utils.WindowsKeyCodes.VK_9
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import omni.ui.OmniButton
import omni.ui.OmniButtonVariant

@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun RemoteControlScreen(
    modifier: Modifier = Modifier,
    signalRClient: SignalRClient,
    mainViewModel: MainViewModel,
    paddingValues: PaddingValues = PaddingValues(0.dp)
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val isKeyboardVisible = WindowInsets.isImeVisible
    var isMonitorVisible by remember { mutableStateOf(false) }
    var monitorIndex by remember { mutableIntStateOf(-1) }
    var monitorCount by remember { mutableIntStateOf(1) }
    var monitorScale by remember { mutableFloatStateOf(1f) }
    var monitorOffset by remember { mutableStateOf(Offset.Zero) }
    var isLeftHeld by remember { mutableStateOf(false) }
    val currentLeftHeld by rememberUpdatedState(isLeftHeld)
    var showMacroGrid by remember { mutableStateOf(false) }
    var showMoreButtons by remember { mutableStateOf(false) }
    var showWakeSchedule by remember { mutableStateOf(false) }

    val selectedPid by signalRClient.selectedPid.collectAsState()
    val currentScreen by mainViewModel.currentScreen.collectAsState()
    val isRemoteControlActive = currentScreen == AppScreen.REMOTECONTROL
    
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val appConfig by mainViewModel.appConfig.collectAsState()
    val connectionState by signalRClient.connectionState.collectAsState()
    val commandOutcomes by signalRClient.reliableCommandRecords.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(connectionState) {
        val request = signalRClient.getScreenCount()?.subscribe({ count ->
            monitorCount = count.coerceAtLeast(1)
        }, {})
        onDispose { request?.dispose() }
    }

    // Confine the real Windows cursor only while the streamed monitor is in use.
    // Reaffirm the Hub's short lease; pausing, leaving Remote or losing network
    // releases it immediately (or automatically when the lease expires).
    LaunchedEffect(isMonitorVisible, isRemoteControlActive, showMacroGrid, showWakeSchedule, monitorIndex, connectionState, lifecycleOwner) {
        if (!isMonitorVisible || !isRemoteControlActive || showMacroGrid || showWakeSchedule || monitorIndex < 0 ||
            !connectionState.contains("Connected")) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (isActive) {
                    signalRClient.sendPayload("MOUSE_MONITOR_LOCK", mapOf("Monitor" to monitorIndex, "Enabled" to true))
                    delay(2000)
                }
            } finally {
                signalRClient.sendPayload("MOUSE_MONITOR_LOCK", mapOf("Monitor" to monitorIndex, "Enabled" to false))
            }
        }
    }

    DisposableEffect(lifecycleOwner, signalRClient) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && currentLeftHeld) {
                signalRClient.sendPayload("MOUSE_CLICK_UP", mapOf("Button" to "Left"))
                isLeftHeld = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (currentLeftHeld) signalRClient.sendPayload("MOUSE_CLICK_UP", mapOf("Button" to "Left"))
        }
    }

    // The remote mic and the labeled Type quick action share the same
    // speech recognizer flow and PC text-input channel.
    fun startVoiceRecognition() {
        signalRClient.requestVoiceCapture(SignalRClient.VoiceMode.TYPE)
    }

    // Handle back press
    androidx.activity.compose.BackHandler(enabled = (showWakeSchedule || showMacroGrid || showMoreButtons) && !isLandscape) {
        if (showWakeSchedule) {
            showWakeSchedule = false
        } else if (showMoreButtons) {
            showMoreButtons = false
        } else if (showMacroGrid) {
            showMacroGrid = false
        }
    }

    if (isLandscape) {
        CustomKeyboard(
            signalRClient = signalRClient,
            appConfig = appConfig,
            modifier = Modifier.fillMaxSize()
        )
    } else if (showWakeSchedule) {
        Column(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OmniIconButton(onClick = { showWakeSchedule = false }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to remote control")
                }
                Text("Wake PC", style = MaterialTheme.typography.titleLarge)
            }
            Column(modifier = Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp)) {
                WakeScheduleCard(mainViewModel, signalRClient)
            }
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            if (!showMacroGrid) {
                TrackpadArea(
                    signalRClient = signalRClient,
                    modifier = Modifier.fillMaxSize(),
                    mainViewModel = mainViewModel,
                    appConfig = appConfig,
                    isMonitorVisible = isMonitorVisible,
                    isRemoteControlActive = isRemoteControlActive,
                    monitorIndex = monitorIndex,
                    isLeftHeld = isLeftHeld,
                    scale = monitorScale,
                    offset = monitorOffset,
                    onTransform = { zoom, pan, centroid, imageSize ->
                        val newScale = (monitorScale * zoom).coerceIn(1f, 5f)
                        val appliedZoom = newScale / monitorScale
                        val center = Offset(imageSize.width / 2f, imageSize.height / 2f)
                        val nextOffset = monitorOffset + pan + (centroid - center - monitorOffset) * (1f - appliedZoom)
                        monitorScale = newScale
                        monitorOffset = if (newScale == 1f) Offset.Zero else Offset(
                            nextOffset.x.coerceIn(-(newScale - 1f) * center.x, (newScale - 1f) * center.x),
                            nextOffset.y.coerceIn(-(newScale - 1f) * center.y, (newScale - 1f) * center.y)
                        )
                    }
                )
            } else {
                MacroGridPanel(
                    mainViewModel = mainViewModel,
                    signalRClient = signalRClient,
                    modifier = Modifier.fillMaxSize()
                )
            }
            
            // The latest command remains visible even when the socket dies
            // after a tap. "Pending" is not optimistically called success.
            commandOutcomes.firstOrNull()?.let { outcome ->
                Surface(
                    modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(8.dp),
                    tonalElevation = 3.dp,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = "PC command ${outcome.method}: ${outcome.state}" +
                            (outcome.error?.let { " — $it" } ?: ""),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            val imeHeight = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
            val bottomBarHeight = paddingValues.calculateBottomPadding()
            
            val restHeight = bottomBarHeight
            val keyboardOverlapOffset = 15.dp
            val floatHeight = imeHeight - keyboardOverlapOffset
            
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = maxOf(floatHeight, restHeight)),
                tonalElevation = 2.dp,
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                ButtonPanel(
                    signalRClient = signalRClient,
                    mainViewModel = mainViewModel,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    keyboardController = keyboardController,
                    isKeyboardVisible = isKeyboardVisible,
                    focusRequester = focusRequester,
                    isMonitorVisible = isMonitorVisible,
                    monitorIndex = monitorIndex,
                    isLeftHeld = isLeftHeld,
                    onToggleLeftHeld = {
                        isLeftHeld = !isLeftHeld
                        signalRClient.sendPayload(if (isLeftHeld) "MOUSE_CLICK_DOWN" else "MOUSE_CLICK_UP", mapOf("Button" to "Left"))
                    },
                    showMoreButtons = showMoreButtons,
                    onToggleMore = { showMoreButtons = it },
                    onOpenWakeSchedule = { showWakeSchedule = true; showMoreButtons = false },
                    onToggleMonitor = {
                        monitorIndex = if (monitorIndex + 1 < monitorCount) monitorIndex + 1 else -1
                        isMonitorVisible = monitorIndex >= 0
                        monitorScale = 1f
                        monitorOffset = Offset.Zero
                    },
                    onToggleMacros = { showMacroGrid = !showMacroGrid },
                    onStartVoice = { startVoiceRecognition() }
                )
            }
        }
    }
}

@Composable
fun MacroGridPanel(
    mainViewModel: MainViewModel,
    signalRClient: SignalRClient,
    modifier: Modifier = Modifier
) {
    val appConfig by mainViewModel.appConfig.collectAsState()
    var macros by remember(appConfig.macros) { mutableStateOf(appConfig.macros) }
    val coroutineScope = rememberCoroutineScope()
    val parser = remember { com.omni.sync.logic.macro.MacroParser() }
    val executor = remember { com.omni.sync.logic.macro.MacroExecutor(signalRClient, macros) }
    val context = LocalContext.current
    var macroProgress by remember { mutableStateOf<String?>(null) }

    var draggingMacroId by remember { mutableStateOf<String?>(null) }

    Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(16.dp)) {
        if (macros.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Default.AutoFixOff, null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(16.dp))
                Text("No macros defined", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                OmniButton(onClick = { mainViewModel.navigateTo(com.omni.sync.viewmodel.AppScreen.MACRO_MANAGER) }, variant = OmniButtonVariant.Primary) {
                    Text("Manage Macros")
                }
            }
        } else {
            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize().padding(bottom = 180.dp)
            ) {
                itemsIndexed(macros, key = { _, m -> m.id }) { index, macro ->
                    val isDragging = draggingMacroId == macro.id
                    
                    MacroButton(
                        macro = macro,
                        isDragging = isDragging,
                        onDragStart = { draggingMacroId = macro.id },
                        onDragEnd = { 
                            draggingMacroId = null
                            // Update the config with the new macro order
                            val newConfig = appConfig.copy(macros = macros)
                            // We need a way to push this back to ViewModel. 
                            // Since appConfig is read-only StateFlow, we must update the underlying object and call save.
                            // Ideally, ViewModel should have a updateMacros method.
                            // For now, we update the object inside the flow's current value (if mutable) or create copy.
                            // But mainViewModel.appConfig is a StateFlow of a Data Class.
                            // We must update the value in ViewModel.
                            // Let's modify MainViewModel to support updates or just hack it for now by modifying the object 
                            // IF AppConfig was a class, but it's a data class.
                            // We need to update the ViewModel's state.
                            // For now, let's assume we can't easily write back to the flow without a method.
                            // BUT, we can't assign to appConfig.macros if appConfig is from collectAsState (it's val).
                            // The previous code did appConfig.macros = macros.
                            // We need to fix MainViewModel to allow updating config.
                            // Or just access the raw config object for writing?
                            // No, we should add updateConfig to ViewModel.
                            mainViewModel.updateMacros(macros)
                        },
                        onDrag = { dragAmount ->
                            val threshold = 50f
                            if (java.lang.Math.abs(dragAmount.x) > java.lang.Math.abs(dragAmount.y)) {
                                if (dragAmount.x > threshold && index % 3 < 2 && index + 1 < macros.size) {
                                    val newList = macros.toMutableList()
                                    val item = newList.removeAt(index)
                                    newList.add(index + 1, item)
                                    macros = newList
                                } else if (dragAmount.x < -threshold && index % 3 > 0) {
                                    val newList = macros.toMutableList()
                                    val item = newList.removeAt(index)
                                    newList.add(index - 1, item)
                                    macros = newList
                                }
                            } else {
                                if (dragAmount.y > threshold && index + 3 < macros.size) {
                                    val newList = macros.toMutableList()
                                    val item = newList.removeAt(index)
                                    newList.add(index + 3, item)
                                    macros = newList
                                } else if (dragAmount.y < -threshold && index - 3 >= 0) {
                                    val newList = macros.toMutableList()
                                    val item = newList.removeAt(index)
                                    newList.add(index - 3, item)
                                    macros = newList
                                }
                            }
                        },
                        onClick = {
                            if (draggingMacroId == null) {
                                coroutineScope.launch {
                                    executor.execute(parser.parse(macro.script, context), context) { macroProgress = it }
                                    macroProgress = null
                                }
                            }
                        }
                    )
                }
                
                item {
                    OmniPanel(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(90.dp)
                            .clickable { mainViewModel.navigateTo(com.omni.sync.viewmodel.AppScreen.MACRO_MANAGER) },
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.outlinedCardColors(containerColor = Color.Transparent)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                            Icon(Icons.Default.Settings, contentDescription = "Manage", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        if (macroProgress != null) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center
            ) {
                OmniPanel(
                    modifier = Modifier.width(250.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(macroProgress!!, style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(24.dp))
                        OmniButton(
                            onClick = { macroProgress = null },
                            variant = OmniButtonVariant.Danger) {
                            Text("Stop")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MacroButton(
    macro: Macro,
    isDragging: Boolean,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    onDrag: (Offset) -> Unit,
    onClick: () -> Unit
) {
    OmniPanel(
        modifier = Modifier
            .fillMaxWidth()
            .height(90.dp)
            .graphicsLayer {
                if (isDragging) {
                    scaleX = 1.1f
                    scaleY = 1.1f
                    alpha = 0.7f
                }
            }
            .pointerInput(macro.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { onDragStart() },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount)
                    }
                )
            }
            .clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isDragging) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
            contentColor = if (isDragging) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
        )
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            val icon = when (macro.iconName?.lowercase() ?: "") {
                "browser" -> Icons.Default.Language
                "folder" -> Icons.Default.Folder
                "ai" -> Icons.Default.SmartToy
                "terminal" -> Icons.Default.Terminal
                "code" -> Icons.Default.Code
                "settings" -> Icons.Default.Settings
                "music" -> Icons.Default.MusicNote
                "video" -> Icons.Default.Movie
                "chat" -> Icons.Default.Chat
                "work" -> Icons.Default.Work
                else -> Icons.Default.PlayArrow
            }
            Icon(icon, null, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(4.dp))
            Text(
                macro.name ?: "Unknown", 
                style = MaterialTheme.typography.labelMedium, 
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun TrackpadArea(
    signalRClient: SignalRClient,
    mainViewModel: MainViewModel,
    appConfig: com.omni.sync.data.config.AppConfig,
    modifier: Modifier = Modifier,
    isMonitorVisible: Boolean = false,
    isRemoteControlActive: Boolean = true,
    monitorIndex: Int = -1,
    isLeftHeld: Boolean = false,
    scale: Float = 1f,
    offset: Offset = Offset.Zero,
    onTransform: (Float, Offset, Offset, IntSize) -> Unit = { _, _, _, _ -> }
) {
    var lastTapTime by remember { mutableLongStateOf(0L) }
    var lastTapPosition by remember { mutableStateOf<Offset?>(null) }
    val activeBaseUrl by mainViewModel.activeBaseUrl.collectAsState()
    val baseUrl = activeBaseUrl.ifBlank { mainViewModel.getBaseUrl() }.trimEnd('/')
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var currentFrame by remember(isMonitorVisible, monitorIndex, baseUrl) { mutableStateOf<Painter?>(null) }
    var streamError by remember(isMonitorVisible, monitorIndex, baseUrl) { mutableStateOf(false) }
    var imageSize by remember { mutableStateOf(IntSize.Zero) }
    val currentTransform by rememberUpdatedState(onTransform)
    // A touch on the image targets the displayed desktop pixel, accounting for
    // ContentScale.Fit letterboxing and user pinch-zoom/pan.
    val pointAtTouch by rememberUpdatedState(newValue = { position: Offset ->
        val painterSize = currentFrame?.intrinsicSize
        if (!isMonitorVisible || monitorIndex < 0 || painterSize == null ||
            painterSize.width <= 0f || painterSize.height <= 0f ||
            imageSize.width <= 0 || imageSize.height <= 0) {
            false
        } else {
            val fit = minOf(imageSize.width / painterSize.width, imageSize.height / painterSize.height)
            val shownWidth = painterSize.width * fit * scale
            val shownHeight = painterSize.height * fit * scale
            val u = (position.x - imageSize.width / 2f - offset.x) / shownWidth + 0.5f
            val v = (position.y - imageSize.height / 2f - offset.y) / shownHeight + 0.5f
            if (u in 0f..1f && v in 0f..1f) {
                signalRClient.sendPayload("MOUSE_MONITOR_POINT", mapOf("Monitor" to monitorIndex, "X" to u.toDouble(), "Y" to v.toDouble()))
                true
            } else false
        }
    })

    LaunchedEffect(isMonitorVisible, isRemoteControlActive, monitorIndex, baseUrl, appConfig.streamFps, appConfig.streamResolution, lifecycleOwner) {
        if (!isMonitorVisible || !isRemoteControlActive) {
            currentFrame = null
            return@LaunchedEffect
        }
        val fps = appConfig.streamFps.takeIf { it > 0 } ?: 10
        val interval = (1000L / fps).coerceAtLeast(1L)
        val resolution = appConfig.streamResolution.coerceIn(1, 100)
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            Log.d("TrackpadArea", "Screen stream started: $baseUrl, fps=$fps, resolution=$resolution")
            try {
                while (isActive) {
                    val startedAt = SystemClock.elapsedRealtime()
                    val request = ImageRequest.Builder(context)
                        .data("$baseUrl/api/screenshot?t=${System.nanoTime()}&scale=${resolution / 100f}&quality=$resolution&monitor=$monitorIndex")
                        .size(coil.size.Size.ORIGINAL)
                        .diskCachePolicy(coil.request.CachePolicy.DISABLED)
                        .memoryCachePolicy(coil.request.CachePolicy.DISABLED)
                        .build()
                    // Finish each request before starting another, and keep the last complete frame visible.
                    val result = context.imageLoader.execute(request)
                    if (result is SuccessResult) {
                        currentFrame = BitmapPainter(result.drawable.toBitmap().asImageBitmap())
                        streamError = false
                    } else {
                        if (!streamError) {
                            Log.e("TrackpadArea", "Screen stream capture failed", (result as coil.request.ErrorResult).throwable)
                        }
                        streamError = true
                    }
                    delay(if (streamError) 1000L else (interval - (SystemClock.elapsedRealtime() - startedAt)).coerceAtLeast(1L))
                }
            } finally {
                Log.d("TrackpadArea", "Screen stream stopped")
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black)
            .clipToBounds()
            .pointerInput(signalRClient, isMonitorVisible, isLeftHeld, imageSize) {
                awaitEachGesture {
                    // A click is sent only on finger release, never on touch-down.
                    // Ignore touches already consumed by overlays such as Find cursor.
                    val down = awaitFirstDown(requireUnconsumed = true)
                    val startTime = SystemClock.uptimeMillis()
                    val downPoint = down.position
                    val onSharedImage = if (isMonitorVisible) pointAtTouch(downPoint) else false
                    val canClick = !isMonitorVisible || onSharedImage
                    val movementThreshold = 7.dp.toPx()
                    val scrollStep = 30.dp.toPx()
                    val isSecondTap = lastTapTime > 0L && startTime - lastTapTime in 0L..320L &&
                        (lastTapPosition?.let { (it - downPoint).getDistance() <= 42.dp.toPx() } == true)

                    var moved = false
                    var fingersUsed = 1
                    var multiMoved = false
                    var totalMultiPan = 0f
                    var endedOnRelease = false
                    var leftDragStarted = false
                    var zoomGesture = false
                    var cumulativeZoom = 1f
                    var scrollRemainder = 0f
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) {
                                endedOnRelease = true
                                break
                            }

                            if (pressed.size >= 2) {
                                fingersUsed = maxOf(fingersUsed, pressed.size)
                                val pan = event.calculatePan()
                                val zoom = event.calculateZoom()
                                totalMultiPan += pan.getDistance()
                                if (totalMultiPan > movementThreshold || kotlin.math.abs(zoom - 1f) > 0.02f) {
                                    multiMoved = true
                                }
                                if (isMonitorVisible && pressed.size >= 3) {
                                    // Three fingers pan a zoomed desktop without moving the PC cursor.
                                    currentTransform(1f, pan, event.calculateCentroid(), imageSize)
                                    multiMoved = true
                                } else {
                                    cumulativeZoom *= zoom
                                    if (isMonitorVisible && kotlin.math.abs(cumulativeZoom - 1f) > 0.055f) zoomGesture = true
                                    if (zoomGesture) {
                                        currentTransform(zoom, pan, event.calculateCentroid(), imageSize)
                                        multiMoved = true
                                    } else {
                                        // Two-finger swipes scroll; accumulate fractional motion into
                                        // real 120-unit Windows wheel detents for reliable scrolling.
                                        scrollRemainder += pan.y
                                        if (kotlin.math.abs(scrollRemainder) >= scrollStep) {
                                            val ticks = (scrollRemainder / scrollStep).toInt()
                                            signalRClient.sendPayload("MOUSE_SCROLL", mapOf("Delta" to ticks * 120))
                                            scrollRemainder -= ticks * scrollStep
                                            multiMoved = true
                                        }
                                    }
                                }
                                event.changes.filter { it.positionChanged() }.forEach { it.consume() }
                                continue
                            }
                            if (fingersUsed > 1) continue // wait until every finger is released
                            val change = pressed.firstOrNull { it.id == down.id } ?: continue
                            if (!moved && (change.position - downPoint).getDistance() > movementThreshold) {
                                moved = true
                                if (isSecondTap && !isLeftHeld && canClick) {
                                    // Double-tap then drag picks up an item. A single-finger drag
                                    // always moves the pointer without holding any mouse button.
                                    signalRClient.sendPayload("MOUSE_CLICK_DOWN", mapOf("Button" to "Left"))
                                    leftDragStarted = true
                                }
                            }
                            if (moved && change.positionChanged()) {
                                if (onSharedImage) {
                                    pointAtTouch(change.position)
                                } else {
                                    val delta = change.positionChange()
                                    signalRClient.sendMouseMove(delta.x * 0.72f, delta.y * 0.72f)
                                }
                                change.consume()
                            }
                        }
                    } finally {
                        // Release even on gesture cancellation, navigation, or recomposition.
                        if (leftDragStarted) {
                            signalRClient.sendPayload("MOUSE_CLICK_UP", mapOf("Button" to "Left"))
                        } else if (endedOnRelease && !isLeftHeld && canClick && fingersUsed == 2 && !multiMoved &&
                            SystemClock.uptimeMillis() - startTime < 800L) {
                            signalRClient.sendRightClick() // two-finger tap, on release
                        } else if (endedOnRelease && !isLeftHeld && canClick && fingersUsed == 1 && !moved) {
                            val heldMs = SystemClock.uptimeMillis() - startTime
                            if (heldMs >= 600L) {
                                signalRClient.sendRightClick() // long tap, on release
                            } else {
                                signalRClient.sendLeftClick() // consecutive quick taps = double click
                                if (!isSecondTap) {
                                    lastTapTime = SystemClock.uptimeMillis()
                                    lastTapPosition = downPoint
                                }
                            }
                        }
                        if (!endedOnRelease || leftDragStarted || fingersUsed > 1 || moved ||
                            (SystemClock.uptimeMillis() - startTime >= 600L) || isSecondTap) {
                            lastTapTime = 0L
                            lastTapPosition = null
                        }
                    }
                }
            }
    ) {
        if (isMonitorVisible && currentFrame != null) {
            Image(
                painter = currentFrame!!,
                contentDescription = "PC Monitor",
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { imageSize = it }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    ),
                contentScale = ContentScale.Fit
            )
            OmniButton(
                onClick = {
                    signalRClient.sendPayload("MOUSE_MONITOR_POINT", mapOf("Monitor" to monitorIndex, "X" to 0.5, "Y" to 0.5))
                },
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)) {
                Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("Find cursor", style = MaterialTheme.typography.labelSmall)
            }
        }

        Text(
            text = when {
                !isMonitorVisible -> "Trackpad Active\nTap: Click  •  Hold: Right Click\nDouble tap + drag: Left Drag  •  Two fingers: Scroll"
                streamError -> "Screen stream unavailable. Retrying..."
                currentFrame == null -> "Connecting to screen stream..."
                else -> ""
            },
            modifier = if (isMonitorVisible) Modifier.align(Alignment.TopCenter).padding(16.dp)
                       else Modifier.align(Alignment.Center),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        )
    }
}

@Composable
fun HiddenKeyboardInput(
    signalRClient: SignalRClient,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val bufferSize = 100
    val refillThreshold = 20
    val maxBufferSize = 500
    val dummyChar = 'x'
    
    var textFieldValue by remember { 
        mutableStateOf(
            TextFieldValue(
                text = String(CharArray(bufferSize) { dummyChar }), 
                selection = TextRange(bufferSize)
            )
        ) 
    }

    BasicTextField(
        value = textFieldValue,
        onValueChange = { newValue ->
            val oldText = textFieldValue.text
            val newText = newValue.text
            val cursor = newValue.selection.start
            
            if (cursor < newText.length) {
                textFieldValue = newValue.copy(selection = TextRange(newText.length))
                return@BasicTextField
            }

            if (newText.length > oldText.length) {
                val addedCount = newText.length - oldText.length
                val addedText = newText.takeLast(addedCount)
                
                if (addedText.isNotEmpty()) {
                    if (addedText.length == 2 && addedText[1] == ' ' && !addedText[0].isLetterOrDigit()) {
                        signalRClient.sendText(addedText[0].toString())
                    } else {
                        signalRClient.sendText(addedText)
                    }
                }
                textFieldValue = newValue
            } 
            else if (newText.length < oldText.length) {
                val deletedCount = oldText.length - newText.length
                if (deletedCount > 0) {
                    repeat(deletedCount) {
                        signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_BACK)
                    }
                }
                textFieldValue = newValue
            } else {
                textFieldValue = newValue
            }

            if (newText.length < refillThreshold || newText.length > maxBufferSize) {
                val resetText = String(CharArray(bufferSize) { dummyChar })
                textFieldValue = TextFieldValue(resetText, TextRange(resetText.length))
            }
        },
        keyboardOptions = KeyboardOptions(
            autoCorrect = false, 
            keyboardType = KeyboardType.Uri, 
            imeAction = ImeAction.Send
        ),
        keyboardActions = KeyboardActions(
            onSend = {
                signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_RETURN)
            }
        ),
        modifier = modifier
            .focusRequester(focusRequester)
            .size(1.dp) 
            .alpha(0f)
            .onKeyEvent { keyEvent ->
                if (keyEvent.type == KeyEventType.KeyDown) {
                     when (keyEvent.key) {
                         Key.Tab -> { signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_TAB); true }
                         Key.DirectionUp -> { signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_UP); true }
                         Key.DirectionDown -> { signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_DOWN); true }
                         Key.DirectionLeft -> { signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_LEFT); true }
                         Key.DirectionRight -> { signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_RIGHT); true }
                         Key.Escape -> { signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_ESCAPE); true }
                         else -> false
                     }
                } else false
            }
    )
}

@Composable
fun ButtonPanel(
    signalRClient: SignalRClient,
    mainViewModel: MainViewModel,
    modifier: Modifier = Modifier,
    keyboardController: androidx.compose.ui.platform.SoftwareKeyboardController?,
    isKeyboardVisible: Boolean,
    focusRequester: FocusRequester,
    isMonitorVisible: Boolean,
    monitorIndex: Int,
    isLeftHeld: Boolean,
    onToggleLeftHeld: () -> Unit,
    showMoreButtons: Boolean,
    onToggleMore: (Boolean) -> Unit,
    onOpenWakeSchedule: () -> Unit,
    onToggleMonitor: () -> Unit,
    onToggleMacros: () -> Unit,
    onStartVoice: () -> Unit = {}
) {
    val coroutineScope = rememberCoroutineScope()
    val isShiftPressed by mainViewModel.isShiftPressed.collectAsState()
    val isCtrlPressed by mainViewModel.isCtrlPressed.collectAsState()
    val isAltPressed by mainViewModel.isAltPressed.collectAsState()
    val isWinPressed by mainViewModel.isWinPressed.collectAsState()
    val scheduledShutdownTime by mainViewModel.scheduledShutdownTime.collectAsState()
    val shutdownMode by mainViewModel.shutdownMode.collectAsState()

    var volumeLevel by remember { mutableFloatStateOf(50f) }
    var isMutedState by remember { mutableStateOf(false) }
    var shutdownLabel by remember { mutableStateOf("None") }
    var shutdownIndex by remember { mutableIntStateOf(0) }

    val context = LocalContext.current

    LaunchedEffect(scheduledShutdownTime) {
        if (scheduledShutdownTime == null) {
            shutdownLabel = "None"
            shutdownIndex = 0
        } else {
            try {
                val targetTime = java.time.OffsetDateTime.parse(scheduledShutdownTime).toInstant().toEpochMilli()
                while (true) {
                    val now = System.currentTimeMillis()
                    val diff = targetTime - now
                    if (diff <= 0) {
                        shutdownLabel = "Now"
                        break
                    }
                    val totalMinutes = (diff / 1000) / 60
                    val hours = totalMinutes / 60
                    val minutes = totalMinutes % 60
                    shutdownLabel = if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
                    delay(1000)
                }
            } catch (e: Exception) {
                shutdownLabel = "Active"
            }
        }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        if (signalRClient.connectionState.value.contains("Connected")) {
            signalRClient.getVolume()?.subscribe({ volumeLevel = it }, {})
            signalRClient.isMuted()?.subscribe({ isMutedState = it }, {})
        }
    }

    Column(modifier = modifier.padding(8.dp)) {
        HiddenKeyboardInput(signalRClient = signalRClient, focusRequester = focusRequester)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OmniIconButton(onClick = {
                signalRClient.sendToggleMute()
                isMutedState = !isMutedState
            }, modifier = Modifier.size(32.dp)) {
                Icon(if (isMutedState) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp, null, modifier = Modifier.size(20.dp))
            }
            Slider(
                value = volumeLevel,
                onValueChange = { volumeLevel = it },
                onValueChangeFinished = { signalRClient.sendSetVolume(volumeLevel) },
                valueRange = 0f..100f,
                modifier = Modifier.weight(1f)
            )
            FilterChip(
                selected = isLeftHeld,
                onClick = onToggleLeftHeld,
                label = { Text(if (isLeftHeld) "Release" else "Hold Left") }
            )
        }
        Spacer(Modifier.height(4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ModifierKeyButton("Ctrl", isCtrlPressed, Modifier.weight(1f), label = "Ctrl", mainViewModel = mainViewModel, onToggle = { 
                    if (it) signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_CONTROL)
                    else signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_CONTROL)
                    mainViewModel.setCtrlPressed(it)
                }, onDoubleClick = {
                    signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_CONTROL)
                    signalRClient.sendMouseClick("Left")
                    signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_CONTROL)
                    mainViewModel.setCtrlPressed(false)
                })
                ModifierKeyButton("Alt", isAltPressed, Modifier.weight(1f), label = "Alt", mainViewModel = mainViewModel, onToggle = { 
                    if (it) signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_MENU)
                    else signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_MENU)
                    mainViewModel.setAltPressed(it)
                }, onDoubleClick = {
                    signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_MENU)
                    signalRClient.sendMouseClick("Left")
                    signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_MENU)
                    mainViewModel.setAltPressed(false)
                })
                ModifierKeyButton("Win", isWinPressed, Modifier.weight(1f), toggleOnTap = false, label = "Win", mainViewModel = mainViewModel, onToggle = { 
                    signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_LWIN)
                }, onDoubleClick = {}, onLongPress = {
                    val newState = !isWinPressed
                    if (newState) signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_LWIN)
                    else signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_LWIN)
                    mainViewModel.setWinPressed(newState)
                })
                ActionKeyButton(text = "Tab", modifier = Modifier.weight(1f)) {
                    signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_TAB)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ActionKeyButton(text = "Esc", modifier = Modifier.weight(1f)) {
                    signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_ESCAPE)
                }
                ModifierKeyButton("Shift", isShiftPressed, Modifier.weight(1f), label = "Shift", mainViewModel = mainViewModel, onToggle = { 
                    if (it) signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_SHIFT)
                    else signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_SHIFT)
                    mainViewModel.setShiftPressed(it)
                }, onDoubleClick = {
                    signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_SHIFT)
                    signalRClient.sendMouseClick("Left")
                    signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_SHIFT)
                    mainViewModel.setShiftPressed(false)
                })
                ActionKeyButton(icon = Icons.AutoMirrored.Filled.ArrowBack, modifier = Modifier.weight(1f)) {
                    signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_LEFT)
                }
                Column(modifier = Modifier.weight(1f)) {
                    ActionKeyButton(icon = Icons.Default.KeyboardArrowUp, modifier = Modifier.fillMaxWidth().height(20.dp)) {
                        signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_UP)
                    }
                    ActionKeyButton(icon = Icons.Default.KeyboardArrowDown, modifier = Modifier.fillMaxWidth().height(20.dp)) {
                        signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_DOWN)
                    }
                }
                ActionKeyButton(icon = Icons.AutoMirrored.Filled.ArrowForward, modifier = Modifier.weight(1f)) {
                    signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_RIGHT)
                }
                ActionKeyButton(icon = Icons.AutoMirrored.Filled.KeyboardBackspace, modifier = Modifier.weight(1f)) {
                    signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_BACK)
                }
            }

            val shutdownTimes = listOf(0, 15, 30, 60, 120, 300, 720)
            if (!showMoreButtons) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ActionKeyButton(icon = Icons.Default.Keyboard, modifier = Modifier.weight(1f)) { 
                        if (isKeyboardVisible) keyboardController?.hide() else { focusRequester.requestFocus(); keyboardController?.show() }
                    }
                    ActionKeyButton(icon = Icons.Default.AutoFixHigh, modifier = Modifier.weight(1f)) { onToggleMacros() }
                    ActionKeyButton(icon = Icons.Default.Mic, modifier = Modifier.weight(1f)) { onStartVoice() }
                    ActionKeyButton(icon = Icons.AutoMirrored.Filled.KeyboardReturn, modifier = Modifier.weight(1f)) { signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_RETURN) }
                    ActionKeyButton(icon = Icons.Default.Tv, text = if (isMonitorVisible) "${monitorIndex + 1}" else "Off", modifier = Modifier.weight(1f), onClick = onToggleMonitor)
                    ActionKeyButton(text = "More", modifier = Modifier.weight(1f)) { onToggleMore(true) }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ActionKeyButton(text = "Clipboard", icon = Icons.Default.ArrowUpward, modifier = Modifier.weight(1.1f)) {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.primaryClip?.getItemAt(0)?.text?.let { signalRClient.sendText(it.toString()) }
                        }
                        ActionKeyButton(text = "Clip", icon = Icons.Default.ArrowDownward, modifier = Modifier.weight(0.9f)) {
                            signalRClient.requestClipboard()
                        }
                        var showFKeys by remember { mutableStateOf(false) }
                        Box(modifier = Modifier.weight(1f)) {
                            ActionKeyButton(text = "F-Keys", icon = Icons.Default.ArrowDropDown) { showFKeys = true }
                            DropdownMenu(expanded = showFKeys, onDismissRequest = { showFKeys = false }) {
                                val fkeys = listOf("F1" to VK_F1, "F2" to VK_F2, "F3" to VK_F3, "F4" to VK_F4, "F5" to VK_F5, "F6" to VK_F6, "F7" to VK_F7, "F8" to VK_F8, "F9" to VK_F9, "F10" to VK_F10, "F11" to VK_F11, "F12" to VK_F12)
                                fkeys.chunked(4).forEach { row ->
                                    Row {
                                        row.forEach { (label, code) ->
                                            DropdownMenuItem(text = { Text(label) }, onClick = { signalRClient.sendKeyEvent("INPUT_KEY_PRESS", code); showFKeys = false }, modifier = Modifier.width(80.dp))
                                        }
                                    }
                                }
                            }
                        }
                        val isSleep = shutdownMode.contains("Sleep", ignoreCase = true)
                        ActionKeyButton(icon = if (isSleep) Icons.Default.ModeNight else Icons.Default.PowerSettingsNew, text = shutdownLabel, modifier = Modifier.weight(1f), onClick = { shutdownIndex = (shutdownIndex + 1) % shutdownTimes.size; signalRClient.sendScheduleShutdown(shutdownTimes[shutdownIndex]) }, onLongClick = { signalRClient.toggleShutdownMode() })
                        ActionKeyButton(text = "Alt+Tab", modifier = Modifier.weight(1f)) { signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_MENU); signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_TAB); signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_MENU) }
                        ActionKeyButton(text = "Monitor", icon = Icons.Default.Tv, modifier = Modifier.weight(1f)) {
                            signalRClient.cycleFocusedWindowMonitor()
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ActionKeyButton(icon = Icons.Default.Delete, modifier = Modifier.weight(1f)) {
                            coroutineScope.launch {
                                signalRClient.sendKeyEvent("INPUT_KEY_DOWN", VK_CONTROL); signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_A)
                                delay(100); signalRClient.sendKeyEvent("INPUT_KEY_UP", VK_CONTROL); signalRClient.sendKeyEvent("INPUT_KEY_PRESS", VK_BACK)
                            }
                        }
                        ActionKeyButton(text = "Wake PC", modifier = Modifier.weight(1f)) { onOpenWakeSchedule() }
                        ActionKeyButton(text = "Back", modifier = Modifier.weight(1f)) { onToggleMore(false) }
                    }
                }
            }
        }
    }
}

@Composable

fun ModifierKeyButton(


    text: String,
    isToggled: Boolean,
    modifier: Modifier = Modifier,
    toggleOnTap: Boolean = true,
    label: String = text,
    mainViewModel: MainViewModel? = null,
    onToggle: (Boolean) -> Unit,
    onDoubleClick: () -> Unit,
    onLongPress: (() -> Unit)? = null
) {
    var localToggled by remember { mutableStateOf(isToggled) }
    LaunchedEffect(isToggled) { if (localToggled != isToggled) localToggled = isToggled }
    val containerColor = if (localToggled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer
    val contentColor = if (localToggled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
            .height(40.dp)
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { mainViewModel?.addLog("[Remote] $label Double-Tapped", LogType.INFO); onDoubleClick() },
                    onTap = { if (toggleOnTap) { localToggled = !localToggled; mainViewModel?.addLog("[Remote] $label Toggled: $localToggled", LogType.INFO); onToggle(localToggled) } else { mainViewModel?.addLog("[Remote] $label Tapped (No toggle)", LogType.INFO); onToggle(localToggled) } },
                    onLongPress = { localToggled = !localToggled; mainViewModel?.addLog("[Remote] $label Long-Pressed. New state: $localToggled", LogType.INFO); onLongPress?.invoke() }
                )
            }
    ) { Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) { Text(text, maxLines = 1, overflow = TextOverflow.Visible, fontSize = 11.sp) } }
}
