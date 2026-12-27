package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.SaraApp
import com.example.actions.DeviceActionExecutor
import com.example.actions.PermissionHelper
import com.example.ai.MultiProviderAiClient
import com.example.data.ActionType
import com.example.data.AiProvider
import com.example.data.AppLanguage
import com.example.data.AppTab
import com.example.data.ConfirmationMode
import com.example.data.ConnectionStatus
import com.example.data.MemoryCategory
import com.example.data.ModelTier
import com.example.data.PendingActionConfirmation
import com.example.data.ProviderKeyState
import com.example.data.ScreenVisionMode
import com.example.data.StringsProvider
import com.example.data.ThemeMode
import com.example.data.UserPreferences
import com.example.data.VoiceState
import com.example.data.db.ActionLog
import com.example.data.db.ConversationMessage
import com.example.data.db.MemoryEntry
import com.example.service.SaraForegroundService
import com.example.service.ScreenCaptureConsentActivity
import com.example.voice.VoiceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PermissionsSnapshot(
    val mic: Boolean = false,
    val notifications: Boolean = false,
    val calls: Boolean = false,
    val contacts: Boolean = false,
    val overlay: Boolean = false,
    val accessibility: Boolean = false
)

class SaraViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as SaraApp
    private val repository = app.repository
    private val aiClient = MultiProviderAiClient()
    private val actionExecutor = DeviceActionExecutor(application)
    private val voiceEngine = VoiceEngine(application)

    val preferences: StateFlow<UserPreferences> = repository.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    val providerConfigs: StateFlow<Map<AiProvider, ProviderKeyState>> = repository.providerConfigs

    val memories: StateFlow<List<MemoryEntry>> = repository.memories
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val messages: StateFlow<List<ConversationMessage>> = repository.messages
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val actionLogs: StateFlow<List<ActionLog>> = repository.actionLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val isFloatingRunning: StateFlow<Boolean> = SaraForegroundService.isRunning
    val isVisionActive: StateFlow<Boolean> = SaraForegroundService.isVisionActive
    val partialTranscript: StateFlow<String> = voiceEngine.partialTranscript
    val audioLevel: StateFlow<Float> = voiceEngine.audioLevel

    private val _selectedTab = MutableStateFlow(AppTab.HOME)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _voiceState = MutableStateFlow(VoiceState.IDLE)
    val voiceState: StateFlow<VoiceState> = _voiceState.asStateFlow()

    private val _statusHint = MutableStateFlow<String?>(null)
    val statusHint: StateFlow<String?> = _statusHint.asStateFlow()

    private val _pendingConfirmation = MutableStateFlow<PendingActionConfirmation?>(null)
    val pendingConfirmation: StateFlow<PendingActionConfirmation?> = _pendingConfirmation.asStateFlow()

    private val _permissions = MutableStateFlow(PermissionsSnapshot())
    val permissions: StateFlow<PermissionsSnapshot> = _permissions.asStateFlow()

    private val _cooldownCount = MutableStateFlow(0)
    val cooldownCount: StateFlow<Int> = _cooldownCount.asStateFlow()

    private val _toastEvent = MutableSharedFlow<String>(extraBufferCapacity = 6)
    val toastEvent: SharedFlow<String> = _toastEvent.asSharedFlow()

    init {
        refreshPermissions()
        refreshCooldownCount()
        viewModelScope.launch {
            voiceEngine.isListening.collect { listening ->
                if (listening) {
                    _voiceState.value = VoiceState.LISTENING
                } else if (_voiceState.value == VoiceState.LISTENING) {
                    _voiceState.value = VoiceState.IDLE
                }
            }
        }
        viewModelScope.launch {
            voiceEngine.isSpeaking.collect { speaking ->
                if (speaking) {
                    _voiceState.value = VoiceState.SPEAKING
                } else if (_voiceState.value == VoiceState.SPEAKING) {
                    _voiceState.value = VoiceState.IDLE
                }
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
        if (tab == AppTab.SETTINGS) refreshCooldownCount()
    }

    fun refreshPermissions() {
        _permissions.value = PermissionsSnapshot(
            mic = PermissionHelper.hasMicPermission(app),
            notifications = PermissionHelper.hasNotificationPermission(app),
            calls = PermissionHelper.hasCallPermission(app),
            contacts = PermissionHelper.hasContactsPermission(app),
            overlay = PermissionHelper.hasOverlayPermission(app),
            accessibility = PermissionHelper.isAccessibilityEnabled()
        )
    }

    fun refreshCooldownCount() {
        _cooldownCount.value = MultiProviderAiClient.activeCooldownCount()
    }

    // ---- Preferences ----
    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            repository.preferencesRepo.setLanguage(language)
            notifyServiceRefreshWakeWord()
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { repository.preferencesRepo.setThemeMode(mode) }
    }

    fun setConfirmationMode(mode: ConfirmationMode) {
        viewModelScope.launch { repository.preferencesRepo.setConfirmationMode(mode) }
    }

    fun setConfirmCalls(value: Boolean) {
        viewModelScope.launch { repository.preferencesRepo.setConfirmCalls(value) }
    }

    fun setConfirmWhatsApp(value: Boolean) {
        viewModelScope.launch { repository.preferencesRepo.setConfirmWhatsApp(value) }
    }

    fun setConfirmOpens(value: Boolean) {
        viewModelScope.launch { repository.preferencesRepo.setConfirmOpens(value) }
    }

    fun setActiveProvider(provider: AiProvider) {
        viewModelScope.launch { repository.preferencesRepo.setActiveProvider(provider) }
    }

    fun setAutoSpeak(value: Boolean) {
        viewModelScope.launch { repository.preferencesRepo.setAutoSpeak(value) }
    }

    fun setHapticFeedback(value: Boolean) {
        viewModelScope.launch { repository.preferencesRepo.setHapticFeedback(value) }
    }

    fun setSpeechRate(rate: Float) {
        viewModelScope.launch { repository.preferencesRepo.setSpeechRate(rate) }
    }

    fun setScreenVisionMode(mode: ScreenVisionMode) {
        viewModelScope.launch { repository.preferencesRepo.setScreenVisionMode(mode) }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        viewModelScope.launch {
            repository.preferencesRepo.setWakeWordEnabled(enabled)
            notifyServiceRefreshWakeWord()
        }
    }

    fun moveFallbackPriority(provider: AiProvider, delta: Int) {
        val current = preferences.value.fallbackPriority.toMutableList()
        val index = current.indexOf(provider)
        val target = (index + delta).coerceIn(0, current.lastIndex)
        if (index < 0 || index == target) return
        current.removeAt(index)
        current.add(target, provider)
        viewModelScope.launch { repository.preferencesRepo.setFallbackPriority(current) }
    }

    fun resetCooldowns() {
        MultiProviderAiClient.clearAllCooldowns()
        _cooldownCount.value = 0
        val strings = StringsProvider.forLanguage(preferences.value.language)
        _toastEvent.tryEmit(strings.cooldownClearedToast)
    }

    private fun notifyServiceRefreshWakeWord() {
        if (SaraForegroundService.isRunning.value) {
            val intent = Intent(app, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_REFRESH_WAKE_WORD
            }
            app.startService(intent)
        }
    }

    // ---- Vault / BYOK Keys ----
    fun saveProviderConfig(
        provider: AiProvider,
        apiKey: String,
        modelTier: ModelTier,
        customModel: String
    ) {
        val trimmedKey = apiKey.trim()
        repository.keyVault.saveProviderConfig(provider, trimmedKey, modelTier, customModel)
        val strings = StringsProvider.forLanguage(preferences.value.language)
        _toastEvent.tryEmit(strings.keySavedToast)
        if (trimmedKey.isNotBlank()) {
            refreshLiveModels(provider, trimmedKey, modelTier, customModel)
        }
    }

    fun refreshLiveModels(
        provider: AiProvider,
        apiKeyInput: String = "",
        modelTier: ModelTier? = null,
        customModel: String? = null
    ) {
        val strings = StringsProvider.forLanguage(preferences.value.language)
        val existing = repository.keyVault.getConfig(provider)
        val key = apiKeyInput.trim().ifBlank { existing.apiKey }
        if (key.isBlank()) {
            repository.keyVault.updateConnectionStatus(
                provider,
                ConnectionStatus.Error(strings.keyMissingError)
            )
            return
        }
        val activeTier = modelTier ?: existing.modelTier
        val activeCustom = (customModel ?: existing.model).trim()
        repository.keyVault.setRefreshingModels(provider, true)

        viewModelScope.launch {
            val result = aiClient.fetchLiveModels(provider, key, forceRefresh = true)
            result.onSuccess { catalog ->
                val bestModel = when (activeTier) {
                    ModelTier.PAID_PRO -> catalog.rankedForPro.firstOrNull()
                    ModelTier.CUSTOM -> activeCustom.ifBlank { catalog.rankedForFree.firstOrNull() }
                    ModelTier.AUTO_FREE -> catalog.rankedForFree.firstOrNull()
                } ?: provider.defaultModel
                repository.keyVault.updateDiscoveredModels(provider, catalog.allChatModels, bestModel)
            }.onFailure { err ->
                repository.keyVault.setRefreshingModels(provider, false)
                val msg = err.message
                if (!msg.isNullOrBlank()) {
                    _toastEvent.tryEmit(msg)
                }
            }
        }
    }

    fun clearProviderKey(provider: AiProvider) {
        repository.keyVault.clearProviderKey(provider)
        val strings = StringsProvider.forLanguage(preferences.value.language)
        _toastEvent.tryEmit(strings.keyClearedToast)
    }

    fun testProviderConnection(
        provider: AiProvider,
        apiKeyInput: String,
        modelTier: ModelTier,
        customModel: String
    ) {
        val strings = StringsProvider.forLanguage(preferences.value.language)
        val key = apiKeyInput.trim().ifBlank { repository.keyVault.getConfig(provider).apiKey }
        if (key.isBlank()) {
            repository.keyVault.updateConnectionStatus(
                provider,
                ConnectionStatus.Error(strings.keyMissingError)
            )
            return
        }
        val trimmedCustom = customModel.trim()
        repository.keyVault.saveProviderConfig(provider, key, modelTier, trimmedCustom)
        repository.keyVault.updateConnectionStatus(provider, ConnectionStatus.Testing)

        viewModelScope.launch {
            val result = aiClient.testConnection(
                provider = provider,
                apiKey = key,
                modelTier = modelTier,
                customModel = trimmedCustom,
                onModelsDiscovered = { models, best ->
                    repository.keyVault.updateDiscoveredModels(provider, models, best)
                }
            )
            result.onSuccess { (usedModel, msg) ->
                MultiProviderAiClient.clearModelCooldown(provider, usedModel)
                refreshCooldownCount()
                repository.keyVault.updateConnectionStatus(provider, ConnectionStatus.Success(msg))
            }.onFailure { err ->
                repository.keyVault.updateConnectionStatus(
                    provider,
                    ConnectionStatus.Error(err.message ?: "Connection failed")
                )
            }
        }
    }

    // ---- Memory CRUD & Backup ----
    fun saveMemory(title: String, content: String, category: MemoryCategory, id: Long = 0L) {
        if (title.isBlank() && content.isBlank()) return
        viewModelScope.launch {
            repository.saveMemory(
                title = title.ifBlank { content.take(28) },
                content = content.ifBlank { title },
                category = category,
                existingId = id
            )
        }
    }

    fun deleteMemory(id: Long) {
        viewModelScope.launch { repository.deleteMemory(id) }
    }

    fun exportMemoriesToUri(uri: Uri) {
        val strings = StringsProvider.forLanguage(preferences.value.language)
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val json = repository.exportMemoriesAsJson()
                    app.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("Cannot write file")
                }
            }
            _toastEvent.tryEmit(
                if (outcome.isSuccess) strings.backupExportedToast else strings.backupFailedToast
            )
        }
    }

    fun importMemoriesFromUri(uri: Uri) {
        val strings = StringsProvider.forLanguage(preferences.value.language)
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = app.contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                        it.readText()
                    } ?: error("Cannot read file")
                    repository.importMemoriesFromJson(raw)
                }
            }
            outcome.onSuccess { count ->
                _toastEvent.tryEmit("${strings.backupImportedToast} $count")
            }.onFailure {
                _toastEvent.tryEmit(strings.backupFailedToast)
            }
        }
    }

    fun clearConversation() {
        viewModelScope.launch { repository.clearConversation() }
    }

    // ---- Floating Capsule & Screen Share ----
    fun toggleFloatingCapsule() {
        val strings = StringsProvider.forLanguage(preferences.value.language)
        if (SaraForegroundService.isRunning.value) {
            val stopIntent = Intent(app, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_STOP
            }
            app.startService(stopIntent)
            viewModelScope.launch { repository.preferencesRepo.setFloatingEnabled(false) }
            _toastEvent.tryEmit(strings.stopFloating)
        } else {
            if (!PermissionHelper.hasOverlayPermission(app)) {
                _toastEvent.tryEmit(strings.overlayPermissionNeeded)
                PermissionHelper.openOverlaySettings(app)
                return
            }
            val startIntent = Intent(app, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_START
            }
            ContextCompat.startForegroundService(app, startIntent)
            viewModelScope.launch { repository.preferencesRepo.setFloatingEnabled(true) }
        }
    }

    fun toggleScreenVision() {
        val strings = StringsProvider.forLanguage(preferences.value.language)
        if (!SaraForegroundService.isRunning.value) {
            if (!PermissionHelper.hasOverlayPermission(app)) {
                _toastEvent.tryEmit(strings.overlayPermissionNeeded)
                PermissionHelper.openOverlaySettings(app)
                return
            }
            val startIntent = Intent(app, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_START
            }
            ContextCompat.startForegroundService(app, startIntent)
        }

        if (SaraForegroundService.isVisionActive.value) {
            val disableIntent = Intent(app, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_DISABLE_PROJECTION
            }
            app.startService(disableIntent)
        } else {
            val consentIntent = Intent(app, ScreenCaptureConsentActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            app.startActivity(consentIntent)
        }
    }

    // ---- Voice & Command Handling ----
    fun onOrbTapped() {
        val prefs = preferences.value
        when (_voiceState.value) {
            VoiceState.LISTENING -> {
                voiceEngine.pulseHaptic(prefs.hapticFeedback)
                voiceEngine.stopListening()
            }
            VoiceState.SPEAKING -> {
                voiceEngine.pulseHaptic(prefs.hapticFeedback)
                voiceEngine.stopSpeaking()
            }
            VoiceState.THINKING -> Unit
            VoiceState.IDLE, VoiceState.ERROR -> {
                voiceEngine.pulseHaptic(prefs.hapticFeedback, strong = true)
                _statusHint.value = null
                voiceEngine.startListening(
                    language = prefs.language,
                    onResult = { spoken -> sendPrompt(spoken) },
                    onError = { err ->
                        _statusHint.value = err
                        _voiceState.value = VoiceState.ERROR
                    }
                )
            }
        }
    }

    fun sendPrompt(rawText: String) {
        val query = rawText.trim()
        if (query.isBlank()) return

        val prefs = preferences.value
        val strings = StringsProvider.forLanguage(prefs.language)

        viewModelScope.launch {
            repository.appendMessage("user", query)

            val allConfigs = repository.providerConfigs.value
            val hasAnyKey = allConfigs.values.any { it.isConfigured }

            if (!hasAnyKey) {
                val hint = "${strings.noKeyBannerTitle}: ${prefs.activeProvider.displayName}"
                repository.appendMessage("assistant", hint, providerName = "Sara")
                _voiceState.value = VoiceState.IDLE
                _statusHint.value = hint
                _toastEvent.tryEmit(hint)
                return@launch
            }

            _voiceState.value = VoiceState.THINKING
            _statusHint.value = null

            val memoriesSnapshot = repository.getMemoriesSnapshot()
            val historySnapshot = repository.getRecentMessagesContext()

            val result = aiClient.askWithFallback(
                preferredProvider = prefs.activeProvider,
                priorityOrder = prefs.fallbackPriority,
                allConfigs = allConfigs,
                language = prefs.language,
                userPrompt = query,
                memories = memoriesSnapshot,
                history = historySnapshot,
                onModelsDiscovered = { provider, models, best ->
                    repository.keyVault.updateDiscoveredModels(provider, models, best)
                },
                onTryingFallback = { fallbackProvider, fallbackModel ->
                    _statusHint.value = if (prefs.language == AppLanguage.BENGALI) {
                        "মডেল ব্যস্ত — চেষ্টা করছি: ${fallbackProvider.displayName} ($fallbackModel)"
                    } else {
                        "Busy — trying ${fallbackProvider.displayName} ($fallbackModel)..."
                    }
                }
            )
            refreshCooldownCount()

            result.onSuccess { outcome ->
                val reply = outcome.reply
                val providerBadge = if (outcome.usedFallback) {
                    "${outcome.usedProvider.displayName} (${outcome.usedModel}) • Fallback"
                } else {
                    "${outcome.usedProvider.displayName} (${outcome.usedModel})"
                }
                repository.appendMessage(
                    role = "assistant",
                    text = reply.spokenReply,
                    providerName = providerBadge
                )
                _statusHint.value = if (outcome.usedFallback) {
                    if (prefs.language == AppLanguage.BENGALI) {
                        "উত্তর দিয়েছে: ${outcome.usedProvider.displayName} (${outcome.usedModel})"
                    } else {
                        "Answered by ${outcome.usedProvider.displayName} (${outcome.usedModel})"
                    }
                } else null

                if (prefs.autoSpeak) {
                    voiceEngine.speak(reply.spokenReply, prefs.language, prefs.speechRate)
                } else {
                    _voiceState.value = VoiceState.IDLE
                }
                handleAssistantAction(
                    reply.actionType,
                    reply.target,
                    reply.messageBody,
                    reply.memoryTitle,
                    reply.memoryCategory,
                    reply.spokenReply
                )
            }.onFailure { err ->
                val message = err.message ?: strings.stateError
                repository.appendMessage("assistant", message, providerName = prefs.activeProvider.displayName)
                _statusHint.value = message
                _voiceState.value = VoiceState.ERROR
            }
        }
    }

    private suspend fun handleAssistantAction(
        actionType: ActionType,
        target: String,
        messageBody: String,
        memoryTitle: String,
        category: MemoryCategory,
        spokenIntro: String
    ) {
        val prefs = preferences.value
        val strings = StringsProvider.forLanguage(prefs.language)

        when (actionType) {
            ActionType.NONE -> Unit
            ActionType.SAVE_MEMORY -> {
                if (target.isNotBlank()) {
                    val title = memoryTitle.ifBlank { target.take(30) }
                    repository.saveMemory(title, target, category)
                    repository.logAction(actionType, title, "executed")
                    _toastEvent.tryEmit("${strings.memorySavedConfirm} $title")
                }
            }
            ActionType.CALL -> {
                val shouldConfirm = prefs.confirmationMode == ConfirmationMode.ASK_FIRST && prefs.confirmCalls
                val (displayName, phone) = actionExecutor.resolveContactOrNumber(target)
                val label = if (!phone.isNullOrBlank() && displayName != phone) "$displayName ($phone)" else displayName
                if (shouldConfirm) {
                    _pendingConfirmation.value = PendingActionConfirmation(
                        actionType = ActionType.CALL,
                        targetDisplay = label,
                        rawTarget = target,
                        spokenIntro = spokenIntro
                    )
                } else {
                    executeConfirmedAction(ActionType.CALL, target, "")
                }
            }
            ActionType.WHATSAPP -> {
                val shouldConfirm = prefs.confirmationMode == ConfirmationMode.ASK_FIRST && prefs.confirmWhatsApp
                val (displayName, _) = actionExecutor.resolveContactOrNumber(target)
                if (shouldConfirm) {
                    _pendingConfirmation.value = PendingActionConfirmation(
                        actionType = ActionType.WHATSAPP,
                        targetDisplay = displayName,
                        rawTarget = target,
                        messageBody = messageBody,
                        spokenIntro = spokenIntro
                    )
                } else {
                    executeConfirmedAction(ActionType.WHATSAPP, target, messageBody)
                }
            }
            ActionType.YOUTUBE, ActionType.SEARCH, ActionType.OPEN_URL, ActionType.OPEN_APP -> {
                val shouldConfirm = prefs.confirmationMode == ConfirmationMode.ASK_FIRST && prefs.confirmOpens
                if (shouldConfirm) {
                    _pendingConfirmation.value = PendingActionConfirmation(
                        actionType = actionType,
                        targetDisplay = target,
                        rawTarget = target,
                        spokenIntro = spokenIntro
                    )
                } else {
                    executeConfirmedAction(actionType, target, "")
                }
            }
            ActionType.SET_ALARM, ActionType.SET_TIMER, ActionType.FLASHLIGHT,
            ActionType.VOLUME, ActionType.CALENDAR_EVENT -> {
                executeConfirmedAction(actionType, target, messageBody)
            }
        }
    }

    fun confirmPendingAction() {
        val pending = _pendingConfirmation.value ?: return
        _pendingConfirmation.value = null
        viewModelScope.launch {
            executeConfirmedAction(pending.actionType, pending.rawTarget, pending.messageBody, confirmed = true)
        }
    }

    fun dismissPendingAction() {
        val pending = _pendingConfirmation.value ?: return
        _pendingConfirmation.value = null
        viewModelScope.launch {
            repository.logAction(pending.actionType, pending.targetDisplay, "cancelled")
        }
    }

    private suspend fun executeConfirmedAction(
        actionType: ActionType,
        target: String,
        messageBody: String,
        confirmed: Boolean = false
    ) {
        val strings = StringsProvider.forLanguage(preferences.value.language)
        val result = when (actionType) {
            ActionType.CALL -> actionExecutor.placeCall(target)
            ActionType.WHATSAPP -> actionExecutor.sendWhatsApp(target, messageBody)
            ActionType.YOUTUBE -> actionExecutor.playYouTube(target)
            ActionType.SEARCH -> actionExecutor.searchBrowser(target)
            ActionType.OPEN_URL -> actionExecutor.openUrl(target)
            ActionType.SET_ALARM -> actionExecutor.setAlarm(target, messageBody)
            ActionType.SET_TIMER -> actionExecutor.setTimer(target, messageBody)
            ActionType.FLASHLIGHT -> actionExecutor.setFlashlight(target)
            ActionType.VOLUME -> actionExecutor.adjustVolume(target)
            ActionType.CALENDAR_EVENT -> actionExecutor.createCalendarEvent(target, messageBody)
            ActionType.OPEN_APP -> actionExecutor.openAppByName(target)
            else -> return
        }
        val statusLabel = if (result.success) {
            if (confirmed) "confirmed" else "executed"
        } else "failed"
        repository.logAction(actionType, result.detail, statusLabel)

        val logLine = if (result.success) {
            "${strings.actionExecutedPrefix} ${result.detail}"
        } else {
            "${strings.actionFailedPrefix} ${result.detail}"
        }
        repository.appendMessage("action", logLine)
        _toastEvent.tryEmit(logLine)
    }

    override fun onCleared() {
        super.onCleared()
        voiceEngine.release()
    }
}
