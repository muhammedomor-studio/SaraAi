package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Assistant
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.AiProvider
import com.example.data.ApiVoiceCatalog
import com.example.data.AppLanguage
import com.example.data.AppStrings
import com.example.data.ConfirmationMode
import com.example.data.ScreenVisionMode
import com.example.data.ThemeMode
import com.example.data.UserPreferences
import com.example.data.VoiceProviderMode
import com.example.ui.PermissionsSnapshot

@Composable
fun SettingsScreen(
    strings: AppStrings,
    preferences: UserPreferences,
    permissions: PermissionsSnapshot,
    cooldownCount: Int,
    isPreviewingVoice: Boolean,
    onSetLanguage: (AppLanguage) -> Unit,
    onSetThemeMode: (ThemeMode, Offset) -> Unit,
    onSetLiveConversationMode: (Boolean) -> Unit,
    onSetVoiceProviderMode: (VoiceProviderMode) -> Unit,
    onSetSelectedVoiceName: (String) -> Unit,
    onSetVoiceStylePrompt: (String) -> Unit,
    onPreviewVoice: () -> Unit,
    onSetConfirmationMode: (ConfirmationMode) -> Unit,
    onSetConfirmCalls: (Boolean) -> Unit,
    onSetConfirmWhatsApp: (Boolean) -> Unit,
    onSetConfirmOpens: (Boolean) -> Unit,
    onSetAutoSpeak: (Boolean) -> Unit,
    onSetHapticFeedback: (Boolean) -> Unit,
    onSetSpeechRate: (Float) -> Unit,
    onSetWakeWordEnabled: (Boolean) -> Unit,
    onSetScreenVisionMode: (ScreenVisionMode) -> Unit,
    onMovePriority: (AiProvider, Int) -> Unit,
    onResetCooldowns: () -> Unit,
    onRequestMic: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestCall: () -> Unit,
    onRequestContacts: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenNotificationReaderSettings: () -> Unit,
    onOpenDefaultAssistantSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showSafetyDialog by remember { mutableStateOf(false) }
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .fillMaxSize()
            .widthIn(max = 680.dp)
    ) {
        item(key = "settings_header") {
            Column {
                Text(
                    text = strings.settingsTitle,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = strings.settingsSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Language & Appearance
        item(key = "appearance_card") {
            SettingsCard(title = strings.sectionAppearance) {
                Text(
                    text = strings.languageLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    AppLanguage.entries.forEachIndexed { idx, lang ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(
                                index = idx,
                                count = AppLanguage.entries.size
                            ),
                            selected = preferences.language == lang,
                            onClick = { onSetLanguage(lang) },
                            modifier = Modifier.testTag("settings_lang_${lang.code}")
                        ) {
                            Text(lang.displayLabel)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = strings.themeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val modes = listOf(ThemeMode.LIGHT to strings.lightMode, ThemeMode.DARK to strings.darkMode)
                    modes.forEachIndexed { idx, (mode, label) ->
                        var buttonOrigin by remember { mutableStateOf(Offset.Unspecified) }
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                            selected = preferences.themeMode == mode,
                            onClick = { onSetThemeMode(mode, buttonOrigin) },
                            modifier = Modifier
                                .onGloballyPositioned { coords ->
                                    val pos = coords.positionInRoot()
                                    buttonOrigin = Offset(
                                        pos.x + coords.size.width / 2f,
                                        pos.y + coords.size.height / 2f
                                    )
                                }
                                .testTag("settings_theme_${mode.id}")
                        ) {
                            Text(label)
                        }
                    }
                }
            }
        }

        // API Neural Voice & Real-time Loop
        item(key = "api_voice_card") {
            SettingsCard(title = strings.sectionApiVoice) {
                ToggleRow(
                    label = strings.liveAutoListenLabel,
                    checked = preferences.liveConversationMode,
                    onCheckedChange = onSetLiveConversationMode
                )
                Text(
                    text = strings.liveAutoListenDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = strings.voiceEngineLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                val voiceModes = listOf(
                    VoiceProviderMode.AUTO_API to strings.voiceEngineAuto,
                    VoiceProviderMode.GEMINI_TTS to strings.voiceEngineGemini,
                    VoiceProviderMode.OPENAI_TTS to strings.voiceEngineOpenAi,
                    VoiceProviderMode.DEVICE_TTS to strings.voiceEngineDevice
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    voiceModes.forEachIndexed { idx, (mode, label) ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = voiceModes.size),
                            selected = preferences.voiceProviderMode == mode,
                            onClick = { onSetVoiceProviderMode(mode) },
                            modifier = Modifier.testTag("settings_voice_mode_${mode.id}")
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (preferences.voiceProviderMode != VoiceProviderMode.DEVICE_TTS) {
                    val voiceOptions = ApiVoiceCatalog.voicesFor(preferences.voiceProviderMode)
                    val initialVoice = if (voiceOptions.any { it.id.equals(preferences.selectedVoiceName, ignoreCase = true) }) {
                        preferences.selectedVoiceName
                    } else {
                        ApiVoiceCatalog.defaultVoiceFor(preferences.voiceProviderMode)
                    }
                    var customVoiceDraft by remember(preferences.voiceProviderMode) {
                        mutableStateOf(initialVoice)
                    }
                    var styleDraft by remember {
                        mutableStateOf(preferences.voiceStylePrompt)
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = strings.voiceSelectLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(voiceOptions, key = { it.id }) { option ->
                            val selected = preferences.selectedVoiceName.equals(option.id, ignoreCase = true)
                            Surface(
                                onClick = {
                                    customVoiceDraft = option.id
                                    onSetSelectedVoiceName(option.id)
                                },
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                },
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier.testTag("voice_option_${option.id}")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Filled.GraphicEq,
                                            contentDescription = null,
                                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = option.displayName,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = if (preferences.language == AppLanguage.BENGALI) option.toneBn else option.toneEn,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = customVoiceDraft,
                        onValueChange = {
                            customVoiceDraft = it
                            if (it.isNotBlank()) onSetSelectedVoiceName(it)
                        },
                        label = { Text(strings.customVoiceLabel) },
                        placeholder = { Text(strings.customVoiceHint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_custom_voice_input")
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = styleDraft,
                        onValueChange = {
                            styleDraft = it
                            onSetVoiceStylePrompt(it)
                        },
                        label = { Text(strings.voiceStyleLabel) },
                        placeholder = { Text(strings.voiceStyleHint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_voice_style_input")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onPreviewVoice,
                    enabled = !isPreviewingVoice,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_preview_voice_button")
                ) {
                    if (isPreviewingVoice) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(strings.previewingVoice, maxLines = 1)
                    } else {
                        Icon(
                            imageVector = Icons.Filled.VolumeUp,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(strings.previewVoice, maxLines = 1)
                    }
                }
            }
        }

        // Confirmation Policy & Voice
        item(key = "behavior_card") {
            SettingsCard(title = strings.sectionBehavior) {
                Text(
                    text = strings.confirmationModeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val choices = listOf(
                        ConfirmationMode.ASK_FIRST to strings.modeAskFirst,
                        ConfirmationMode.DIRECT to strings.modeDirect
                    )
                    choices.forEachIndexed { idx, (mode, label) ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = choices.size),
                            selected = preferences.confirmationMode == mode,
                            onClick = { onSetConfirmationMode(mode) },
                            modifier = Modifier.testTag("settings_confirm_${mode.id}")
                        ) {
                            Text(label)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (preferences.confirmationMode == ConfirmationMode.ASK_FIRST) {
                        strings.modeAskFirstDesc
                    } else {
                        strings.modeDirectDesc
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (preferences.confirmationMode == ConfirmationMode.ASK_FIRST) {
                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = strings.perActionConfirmTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    ToggleRow(strings.confirmCallsLabel, preferences.confirmCalls, onSetConfirmCalls)
                    ToggleRow(strings.confirmWhatsAppLabel, preferences.confirmWhatsApp, onSetConfirmWhatsApp)
                    ToggleRow(strings.confirmOpensLabel, preferences.confirmOpens, onSetConfirmOpens)
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(8.dp))

                ToggleRow(strings.autoSpeakLabel, preferences.autoSpeak, onSetAutoSpeak)
                ToggleRow(strings.hapticsLabel, preferences.hapticFeedback, onSetHapticFeedback)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(strings.speechSpeedLabel, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "${"%.1f".format(preferences.speechRate)}x",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = preferences.speechRate,
                    onValueChange = onSetSpeechRate,
                    valueRange = 0.7f..1.4f
                )
            }
        }

        // Smart Engine: Wake Word, Vision Mode & Fallback Priority
        item(key = "smart_engine_card") {
            SettingsCard(title = strings.sectionSmartEngine) {
                ToggleRow(strings.wakeWordLabel, preferences.wakeWordEnabled, onSetWakeWordEnabled)
                Text(
                    text = strings.wakeWordDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = strings.visionModeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val modes = listOf(
                        ScreenVisionMode.AUTO to strings.visionModeAuto,
                        ScreenVisionMode.FULL_IMAGE to strings.visionModeImage,
                        ScreenVisionMode.TEXT_ONLY to strings.visionModeText
                    )
                    modes.forEachIndexed { idx, (mode, label) ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                            selected = preferences.screenVisionMode == mode,
                            onClick = { onSetScreenVisionMode(mode) },
                            modifier = Modifier.testTag("settings_vision_${mode.id}")
                        ) {
                            Text(label, maxLines = 1)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = strings.visionModeHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = strings.fallbackPriorityTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    TextButton(
                        onClick = onResetCooldowns,
                        modifier = Modifier.testTag("settings_reset_cooldowns")
                    ) {
                        Text(
                            if (cooldownCount > 0) "${strings.clearCooldowns} ($cooldownCount)"
                            else strings.clearCooldowns
                        )
                    }
                }
                Text(
                    text = strings.fallbackPriorityDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                preferences.fallbackPriority.forEachIndexed { idx, provider ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp)
                        ) {
                            Text(
                                text = "${idx + 1}. ${provider.displayName}",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { onMovePriority(provider, -1) },
                                enabled = idx > 0
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ArrowUpward,
                                    contentDescription = "Move up",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            IconButton(
                                onClick = { onMovePriority(provider, 1) },
                                enabled = idx < preferences.fallbackPriority.lastIndex
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ArrowDownward,
                                    contentDescription = "Move down",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Permissions Checklist
        item(key = "permissions_card") {
            SettingsCard(title = strings.sectionPermissions) {
                PermissionRow(
                    icon = Icons.Filled.Mic,
                    title = strings.permMic,
                    description = strings.permMicDesc,
                    granted = permissions.mic,
                    actionLabel = strings.grant,
                    strings = strings,
                    onAction = onRequestMic
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                PermissionRow(
                    icon = Icons.Filled.Notifications,
                    title = strings.permNotifications,
                    description = strings.permNotificationsDesc,
                    granted = permissions.notifications,
                    actionLabel = strings.grant,
                    strings = strings,
                    onAction = onRequestNotifications
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                PermissionRow(
                    icon = Icons.Filled.Call,
                    title = strings.permCalls,
                    description = strings.permCallsDesc,
                    granted = permissions.calls,
                    actionLabel = strings.grant,
                    strings = strings,
                    onAction = onRequestCall
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                PermissionRow(
                    icon = Icons.Filled.Contacts,
                    title = strings.permContacts,
                    description = strings.permContactsDesc,
                    granted = permissions.contacts,
                    actionLabel = strings.grant,
                    strings = strings,
                    onAction = onRequestContacts
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                PermissionRow(
                    icon = Icons.Filled.Layers,
                    title = strings.permOverlay,
                    description = strings.permOverlayDesc,
                    granted = permissions.overlay,
                    actionLabel = strings.openSettings,
                    strings = strings,
                    onAction = onOpenOverlaySettings
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                PermissionRow(
                    icon = Icons.Filled.AccessibilityNew,
                    title = strings.permAccessibility,
                    description = strings.permAccessibilityDesc,
                    granted = permissions.accessibility,
                    actionLabel = strings.openSettings,
                    strings = strings,
                    onAction = onOpenAccessibilitySettings
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                PermissionRow(
                    icon = Icons.Filled.NotificationsActive,
                    title = strings.permNotifReader,
                    description = strings.permNotifReaderDesc,
                    granted = permissions.notificationListener,
                    actionLabel = strings.openSettings,
                    strings = strings,
                    onAction = onOpenNotificationReaderSettings
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                PermissionRow(
                    icon = Icons.Filled.Assistant,
                    title = strings.permDefaultAssistant,
                    description = strings.permDefaultAssistantDesc,
                    granted = false,
                    actionLabel = strings.openSettings,
                    strings = strings,
                    onAction = onOpenDefaultAssistantSettings
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(vertical = 8.dp))
                PermissionRow(
                    icon = Icons.Filled.BatteryChargingFull,
                    title = strings.permBattery,
                    description = strings.permBatteryDesc,
                    granted = permissions.batteryUnrestricted,
                    actionLabel = strings.openSettings,
                    strings = strings,
                    onAction = onOpenBatterySettings
                )
                Spacer(modifier = Modifier.height(14.dp))
                OutlinedButton(
                    onClick = { showSafetyDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_safety_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Security,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(strings.safetySummaryButton)
                }
            }
        }
    }

    if (showSafetyDialog) {
        AlertDialog(
            onDismissRequest = { showSafetyDialog = false },
            title = { Text(strings.safetySummaryTitle) },
            text = {
                Text(
                    text = strings.safetySummaryBody,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = { showSafetyDialog = false }) {
                    Text(strings.save)
                }
            }
        )
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    description: String,
    granted: Boolean,
    actionLabel: String,
    strings: AppStrings,
    onAction: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (granted) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (granted) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = strings.permGranted,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        } else {
            OutlinedButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(actionLabel)
            }
        }
    }
}
