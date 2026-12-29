package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.view.drawToBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.actions.PermissionHelper
import com.example.data.ActionType
import com.example.data.AppTab
import com.example.data.StringsProvider
import com.example.data.ThemeMode
import com.example.ui.SaraViewModel
import com.example.ui.components.ThemeCircularRevealOverlay
import com.example.ui.components.ThemeRevealState
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.MemoryScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.VaultScreen
import com.example.ui.theme.SaraTheme

class MainActivity : ComponentActivity() {

    private val viewModel: SaraViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleAssistIntent(intent)
        setContent {
            SaraAppRoot(viewModel = viewModel)
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAssistIntent(intent)
    }

    private fun handleAssistIntent(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(com.example.service.OrionAssistSession.EXTRA_START_VOICE, false) == true) {
            intent.removeExtra(com.example.service.OrionAssistSession.EXTRA_START_VOICE)
            viewModel.startFromAssist()
        }
    }
}

@Composable
private fun SaraAppRoot(viewModel: SaraViewModel) {
    val context = LocalContext.current
    val rootView = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var revealState by remember { mutableStateOf<ThemeRevealState?>(null) }

    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val configs by viewModel.providerConfigs.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val actionLogs by viewModel.actionLogs.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val partialTranscript by viewModel.partialTranscript.collectAsStateWithLifecycle()
    val audioLevel by viewModel.audioLevel.collectAsStateWithLifecycle()
    val isSynthesizingVoice by viewModel.isSynthesizingVoice.collectAsStateWithLifecycle()
    val cooldownCount by viewModel.cooldownCount.collectAsStateWithLifecycle()
    val statusHint by viewModel.statusHint.collectAsStateWithLifecycle()
    val agentThought by viewModel.agentThought.collectAsStateWithLifecycle()
    val isPreviewingVoice by viewModel.isPreviewingVoice.collectAsStateWithLifecycle()
    val pendingConfirmation by viewModel.pendingConfirmation.collectAsStateWithLifecycle()
    val pendingConfirmationCount by viewModel.pendingConfirmationCount.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val isFloatingRunning by viewModel.isFloatingRunning.collectAsStateWithLifecycle()
    val isVisionActive by viewModel.isVisionActive.collectAsStateWithLifecycle()

    val strings = remember(preferences.language) { StringsProvider.forLanguage(preferences.language) }
    val snackbarHostState = remember { SnackbarHostState() }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) viewModel.exportMemoriesToUri(uri)
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importMemoriesFromUri(uri)
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshPermissions()
        if (granted) {
            viewModel.onOrbTapped()
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshPermissions() }

    val callLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshPermissions() }

    val contactsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refreshPermissions() }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.toastEvent.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Back gesture from secondary tabs returns smoothly to Home
    BackHandler(enabled = selectedTab != AppTab.HOME) {
        viewModel.selectTab(AppTab.HOME)
    }

    val activeConfig = configs[preferences.activeProvider]
    val isActiveKeyConfigured = activeConfig?.isConfigured == true
    val hasAnyConfiguredKey = configs.values.any { it.isConfigured }

    val switchThemeWithReveal: (ThemeMode, Offset) -> Unit = { targetMode, origin ->
        if (targetMode != preferences.themeMode) {
            runCatching {
                val snapshot = rootView.drawToBitmap()
                revealState = ThemeRevealState(snapshotBitmap = snapshot, origin = origin)
            }
            viewModel.setThemeMode(targetMode)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        SaraTheme(
            darkTheme = preferences.themeMode == ThemeMode.DARK,
            language = preferences.language
        ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useNavRail = maxWidth >= 600.dp

            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                bottomBar = {
                    if (!useNavRail) {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            AppTab.entries.forEach { tab ->
                                val selected = selectedTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { viewModel.selectTab(tab) },
                                    icon = {
                                        Icon(
                                            imageVector = tabIcon(tab, selected),
                                            contentDescription = tabLabel(tab, strings)
                                        )
                                    },
                                    label = { Text(tabLabel(tab, strings)) },
                                    modifier = Modifier.testTag("nav_${tab.route}")
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useNavRail) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                        ) {
                            Spacer(modifier = Modifier.height(12.dp))
                            AppTab.entries.forEach { tab ->
                                val selected = selectedTab == tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { viewModel.selectTab(tab) },
                                    icon = {
                                        Icon(
                                            imageVector = tabIcon(tab, selected),
                                            contentDescription = tabLabel(tab, strings)
                                        )
                                    },
                                    label = { Text(tabLabel(tab, strings)) },
                                    modifier = Modifier.testTag("rail_${tab.route}")
                                )
                            }
                        }
                    }

                    Box(
                        contentAlignment = Alignment.TopCenter,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                    ) {
                        Crossfade(targetState = selectedTab, label = "tab_crossfade") { tab ->
                            when (tab) {
                                AppTab.HOME -> HomeScreen(
                                    strings = strings,
                                    preferences = preferences,
                                    isActiveKeyConfigured = hasAnyConfiguredKey,
                                    voiceState = voiceState,
                                    audioLevel = audioLevel,
                                    isSynthesizingVoice = isSynthesizingVoice,
                                    partialTranscript = partialTranscript,
                                    statusHint = statusHint,
                                    agentThought = agentThought,
                                    messages = messages,
                                    isFloatingRunning = isFloatingRunning,
                                    isVisionActive = isVisionActive,
                                    onOrbTapped = {
                                        if (PermissionHelper.hasMicPermission(context)) {
                                            viewModel.onOrbTapped()
                                        } else {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    },
                                    onSendPrompt = { text -> viewModel.sendPrompt(text, fromVoice = false) },
                                    onReplayMessage = viewModel::replayMessage,
                                    onToggleLiveMode = {
                                        if (!preferences.liveConversationMode && !PermissionHelper.hasMicPermission(context)) {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                        viewModel.toggleLiveConversationMode()
                                    },
                                    onToggleFloating = viewModel::toggleFloatingCapsule,
                                    onToggleVision = viewModel::toggleScreenVision,
                                    onToggleWakeWord = {
                                        if (!preferences.wakeWordEnabled && !PermissionHelper.hasMicPermission(context)) {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                        viewModel.setWakeWordEnabled(!preferences.wakeWordEnabled)
                                    },
                                    onOpenVault = { viewModel.selectTab(AppTab.VAULT) },
                                    onOpenSettings = { viewModel.selectTab(AppTab.SETTINGS) },
                                    onToggleTheme = { origin ->
                                        val next = if (preferences.themeMode == ThemeMode.DARK) {
                                            ThemeMode.LIGHT
                                        } else {
                                            ThemeMode.DARK
                                        }
                                        switchThemeWithReveal(next, origin)
                                    },
                                    onClearChat = viewModel::clearConversation
                                )

                                AppTab.MEMORY -> MemoryScreen(
                                    strings = strings,
                                    memories = memories,
                                    actionLogs = actionLogs,
                                    onSaveMemory = viewModel::saveMemory,
                                    onDeleteMemory = viewModel::deleteMemory,
                                    onExportBackup = { exportBackupLauncher.launch("orion_memories_backup.json") },
                                    onImportBackup = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) }
                                )

                                AppTab.VAULT -> VaultScreen(
                                    strings = strings,
                                    activeProvider = preferences.activeProvider,
                                    configs = configs,
                                    onSetActive = viewModel::setActiveProvider,
                                    onSaveConfig = viewModel::saveProviderConfig,
                                    onClearKey = viewModel::clearProviderKey,
                                    onTestConnection = viewModel::testProviderConnection,
                                    onRefreshModels = viewModel::refreshLiveModels
                                )

                                AppTab.SETTINGS -> SettingsScreen(
                                    strings = strings,
                                    preferences = preferences,
                                    permissions = permissions,
                                    cooldownCount = cooldownCount,
                                    isPreviewingVoice = isPreviewingVoice,
                                    onSetLanguage = viewModel::setLanguage,
                                    onSetThemeMode = switchThemeWithReveal,
                                    onSetLiveConversationMode = { enabled ->
                                        if (enabled && !PermissionHelper.hasMicPermission(context)) {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                        viewModel.setLiveConversationMode(enabled)
                                    },
                                    onSetVoiceProviderMode = viewModel::setVoiceProviderMode,
                                    onSetSelectedVoiceName = viewModel::setSelectedVoiceName,
                                    onSetVoiceStylePrompt = viewModel::setVoiceStylePrompt,
                                    onPreviewVoice = viewModel::previewSelectedVoice,
                                    onSetConfirmationMode = viewModel::setConfirmationMode,
                                    onSetConfirmCalls = viewModel::setConfirmCalls,
                                    onSetConfirmWhatsApp = viewModel::setConfirmWhatsApp,
                                    onSetConfirmOpens = viewModel::setConfirmOpens,
                                    onSetAutoSpeak = viewModel::setAutoSpeak,
                                    onSetHapticFeedback = viewModel::setHapticFeedback,
                                    onSetSpeechRate = viewModel::setSpeechRate,
                                    onSetWakeWordEnabled = { enabled ->
                                        if (enabled && !PermissionHelper.hasMicPermission(context)) {
                                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                        viewModel.setWakeWordEnabled(enabled)
                                    },
                                    onSetScreenVisionMode = viewModel::setScreenVisionMode,
                                    onMovePriority = viewModel::moveFallbackPriority,
                                    onResetCooldowns = viewModel::resetCooldowns,
                                    onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                    onRequestNotifications = {
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        }
                                    },
                                    onRequestCall = { callLauncher.launch(Manifest.permission.CALL_PHONE) },
                                    onRequestContacts = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) },
                                    onOpenOverlaySettings = { PermissionHelper.openOverlaySettings(context) },
                                    onOpenAccessibilitySettings = { PermissionHelper.openAccessibilitySettings(context) },
                                    onOpenNotificationReaderSettings = { PermissionHelper.openNotificationListenerSettings(context) },
                                    onOpenDefaultAssistantSettings = { PermissionHelper.openDefaultAssistantSettings(context) },
                                    onOpenBatterySettings = { PermissionHelper.openBatteryOptimizationSettings(context) }
                                )
                            }
                        }
                    }
                }
            }

            // Action Confirmation Dialog (Ask First mode)
            pendingConfirmation?.let { pending ->
                val desc = when (pending.actionType) {
                    ActionType.CALL -> strings.confirmCallDesc
                    ActionType.WHATSAPP -> strings.confirmWhatsAppDesc
                    else -> strings.confirmOpenDesc
                }
                AlertDialog(
                    onDismissRequest = viewModel::dismissPendingAction,
                    title = {
                        val queueSuffix = if (pendingConfirmationCount > 1) " (1/$pendingConfirmationCount)" else ""
                        Text("${strings.confirmActionTitle}$queueSuffix")
                    },
                    text = {
                        Column {
                            Text(desc, style = MaterialTheme.typography.bodyMedium)
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = pending.targetDisplay,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (pending.messageBody.isNotBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "\"${pending.messageBody}\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = viewModel::confirmPendingAction,
                            modifier = Modifier.testTag("confirm_action_button")
                        ) {
                            Text(strings.confirmButton)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::dismissPendingAction) {
                            Text(strings.cancelButton)
                        }
                    }
                )
            }
        }
        }

        ThemeCircularRevealOverlay(
            revealState = revealState,
            onFinished = { revealState = null }
        )
    }
}

private fun tabLabel(tab: AppTab, strings: com.example.data.AppStrings): String = when (tab) {
    AppTab.HOME -> strings.tabHome
    AppTab.MEMORY -> strings.tabMemory
    AppTab.VAULT -> strings.tabVault
    AppTab.SETTINGS -> strings.tabSettings
}

private fun tabIcon(tab: AppTab, selected: Boolean) = when (tab) {
    AppTab.HOME -> if (selected) Icons.Filled.Home else Icons.Outlined.Home
    AppTab.MEMORY -> if (selected) Icons.Filled.Psychology else Icons.Outlined.Psychology
    AppTab.VAULT -> if (selected) Icons.Filled.Key else Icons.Outlined.Key
    AppTab.SETTINGS -> if (selected) Icons.Filled.Settings else Icons.Outlined.Settings
}
