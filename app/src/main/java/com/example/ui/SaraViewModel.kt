package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.SaraApp
import com.example.actions.DeviceContextProvider
import com.example.actions.OrionLiveTools
import com.example.actions.PermissionHelper
import com.example.ai.GeminiLiveClient
import com.example.ai.MultiProviderAiClient
import com.example.data.ActionType
import com.example.data.AgentActionStep
import com.example.data.AiProvider
import com.example.data.ApiVoiceCatalog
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
import com.example.data.VoiceProviderMode
import com.example.data.VoiceState
import com.example.data.db.ActionLog
import com.example.data.db.ConversationMessage
import com.example.data.db.MemoryEntry
import com.example.service.SaraAccessibilityService
import com.example.service.SaraForegroundService
import com.example.service.ScreenCaptureConsentActivity
import com.example.voice.VoiceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PermissionsSnapshot(
    val mic: Boolean = false,
    val notifications: Boolean = false,
    val calls: Boolean = false,
    val contacts: Boolean = false,
    val overlay: Boolean = false,
    val accessibility: Boolean = false,
    val notificationListener: Boolean = false,
    val batteryUnrestricted: Boolean = false
)

class SaraViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as SaraApp
    private val repository = app.repository
    private val aiClient = app.aiClient
    private val actionExecutor = app.actionExecutor
    private val actionCoordinator = app.actionCoordinator
    private val voiceEngine = app.voiceEngine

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
    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()
    val isSynthesizingVoice: StateFlow<Boolean> = voiceEngine.isSynthesizing
    val lastVoiceLabel: StateFlow<String> = voiceEngine.lastVoiceLabel

    private val _selectedTab = MutableStateFlow(AppTab.HOME)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _voiceState = MutableStateFlow(VoiceState.IDLE)
    val voiceState: StateFlow<VoiceState> = _voiceState.asStateFlow()

    private val _statusHint = MutableStateFlow<String?>(null)
    val statusHint: StateFlow<String?> = _statusHint.asStateFlow()

    private val _agentThought = MutableStateFlow<String?>(null)
    val agentThought: StateFlow<String?> = _agentThought.asStateFlow()

    private val _isPreviewingVoice = MutableStateFlow(false)
    val isPreviewingVoice: StateFlow<Boolean> = _isPreviewingVoice.asStateFlow()

    private val _pendingConfirmationQueue = MutableStateFlow<List<PendingActionConfirmation>>(emptyList())
    val pendingConfirmation: StateFlow<PendingActionConfirmation?> = _pendingConfirmationQueue
        .map { it.firstOrNull() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val pendingConfirmationCount: StateFlow<Int> = _pendingConfirmationQueue
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private val _permissions = MutableStateFlow(PermissionsSnapshot())
    val permissions: StateFlow<PermissionsSnapshot> = _permissions.asStateFlow()

    private val _cooldownCount = MutableStateFlow(0)
    val cooldownCount: StateFlow<Int> = _cooldownCount.asStateFlow()

    private val _toastEvent = MutableSharedFlow<String>(extraBufferCapacity = 6)
    val toastEvent: SharedFlow<String> = _toastEvent.asSharedFlow()

    private var liveLoopPausedByUser = false
    private var liveClient: GeminiLiveClient? = null
    private var liveTools: OrionLiveTools? = null
    private var liveModelsQueue: List<String> = emptyList()
    private var liveModelIndex = 0
    private var liveSearchEnabled = true
    private var liveScreenStreamJob: Job? = null
    private var liveSessionActive = false

    init {
        refreshPermissions()
        refreshCooldownCount()
        viewModelScope.launch {
            val prefs = repository.preferences.first()
            if (prefs.floatingEnabled &&
                PermissionHelper.hasOverlayPermission(app) &&
                !SaraForegroundService.isRunning.value
            ) {
                val startIntent = Intent(app, SaraForegroundService::class.java).apply {
                    action = SaraForegroundService.ACTION_START
                }
                runCatching { ContextCompat.startForegroundService(app, startIntent) }
            }
        }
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
        viewModelScope.launch {
            voiceEngine.audioLevel.collect { level ->
                if (!liveSessionActive) {
                    _audioLevel.value = level
                }
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
        if (tab == AppTab.SETTINGS) refreshCooldownCount()
    }

    fun refreshPermissions() {
        val overlayGranted = PermissionHelper.hasOverlayPermission(app)
        _permissions.value = PermissionsSnapshot(
            mic = PermissionHelper.hasMicPermission(app),
            notifications = PermissionHelper.hasNotificationPermission(app),
            calls = PermissionHelper.hasCallPermission(app),
            contacts = PermissionHelper.hasContactsPermission(app),
            overlay = overlayGranted,
            accessibility = PermissionHelper.isAccessibilityEnabled(),
            notificationListener = PermissionHelper.isNotificationListenerEnabled(app),
            batteryUnrestricted = PermissionHelper.isIgnoringBatteryOptimizations(app)
        )
        // Auto-restore capsule if user left Top Capsule enabled and OS restarted the process
        if (overlayGranted && preferences.value.floatingEnabled && !SaraForegroundService.isRunning.value) {
            val startIntent = Intent(app, SaraForegroundService::class.java).apply {
                action = SaraForegroundService.ACTION_START
            }
            runCatching { ContextCompat.startForegroundService(app, startIntent) }
        }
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

    fun setLiveConversationMode(enabled: Boolean) {
        liveLoopPausedByUser = !enabled
        viewModelScope.launch { repository.preferencesRepo.setLiveConversationMode(enabled) }
        if (!enabled) {
            stopGeminiLiveSession()
            if (_voiceState.value == VoiceState.LISTENING) {
                voiceEngine.stopListening()
            }
        }
    }

    fun toggleLiveConversationMode() {
        val next = !preferences.value.liveConversationMode
        setLiveConversationMode(next)
        if (next && PermissionHelper.hasMicPermission(app) && _voiceState.value == VoiceState.IDLE) {
            startVoiceOrLive(fastTurnTaking = true)
        }
    }

    fun startFromAssist() {
        if (!PermissionHelper.hasMicPermission(app)) return
        if (_voiceState.value == VoiceState.IDLE || _voiceState.value == VoiceState.ERROR) {
            startVoiceOrLive(fastTurnTaking = true)
        }
    }

    fun setVoiceProviderMode(mode: VoiceProviderMode) {
        viewModelScope.launch {
            repository.preferencesRepo.setVoiceProviderMode(mode)
            val currentVoice = preferences.value.selectedVoiceName
            val matchingList = ApiVoiceCatalog.voicesFor(mode)
            if (matchingList.isNotEmpty() && matchingList.none { it.id.equals(currentVoice, ignoreCase = true) }) {
                repository.preferencesRepo.setSelectedVoiceName(ApiVoiceCatalog.defaultVoiceFor(mode))
            }
        }
    }

    fun setSelectedVoiceName(voiceName: String) {
        viewModelScope.launch { repository.preferencesRepo.setSelectedVoiceName(voiceName) }
    }

    fun setVoiceStylePrompt(style: String) {
        viewModelScope.launch { repository.preferencesRepo.setVoiceStylePrompt(style) }
    }

    fun previewSelectedVoice() {
        val prefs = preferences.value
        val strings = StringsProvider.forLanguage(prefs.language)
        val sample = if (prefs.language == AppLanguage.BENGALI) {
            "হ্যালো! আমি অরিয়ন, আপনার পার্সোনাল এআই অ্যাসিস্ট্যান্ট। বলুন, আজ আপনাকে কীভাবে সাহায্য করতে পারি?"
        } else {
            "Hi! I am Orion, your personal AI assistant. Tell me what you need and I will handle it right away."
        }
        _isPreviewingVoice.value = true
        voiceEngine.speak(
            text = sample,
            language = prefs.language,
            speechRate = prefs.speechRate,
            voiceMode = prefs.voiceProviderMode,
            voiceName = prefs.selectedVoiceName,
            stylePrompt = prefs.voiceStylePrompt,
            configs = repository.providerConfigs.value,
            onApiFallback = { _toastEvent.tryEmit(strings.voiceFallbackToast) },
            onComplete = { _isPreviewingVoice.value = false }
        )
        // Ensure spinner never lingers if device TTS handles it
        viewModelScope.launch {
            delay(1800L)
            if (!voiceEngine.isSynthesizing.value) {
                _isPreviewingVoice.value = false
            }
        }
    }

    fun replayMessage(text: String) {
        val prefs = preferences.value
        val strings = StringsProvider.forLanguage(prefs.language)
        voiceEngine.speak(
            text = text,
            language = prefs.language,
            speechRate = prefs.speechRate,
            voiceMode = prefs.voiceProviderMode,
            voiceName = prefs.selectedVoiceName,
            stylePrompt = prefs.voiceStylePrompt,
            configs = repository.providerConfigs.value,
            onApiFallback = { _toastEvent.tryEmit(strings.voiceFallbackToast) }
        )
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
        if (liveSessionActive) {
            liveLoopPausedByUser = true
            voiceEngine.pulseHaptic(prefs.hapticFeedback)
            stopGeminiLiveSession()
            _voiceState.value = VoiceState.IDLE
            return
        }
        when (_voiceState.value) {
            VoiceState.LISTENING -> {
                liveLoopPausedByUser = true
                voiceEngine.pulseHaptic(prefs.hapticFeedback)
                voiceEngine.stopListening()
            }
            VoiceState.SPEAKING -> {
                voiceEngine.pulseHaptic(prefs.hapticFeedback)
                voiceEngine.stopSpeaking()
                if (prefs.liveConversationMode) {
                    // Instant barge-in!
                    liveLoopPausedByUser = false
                    startVoiceOrLive(fastTurnTaking = true)
                }
            }
            VoiceState.THINKING -> {
                voiceEngine.pulseHaptic(prefs.hapticFeedback)
                voiceEngine.stopSpeaking()
            }
            VoiceState.IDLE, VoiceState.ERROR -> {
                liveLoopPausedByUser = false
                voiceEngine.pulseHaptic(prefs.hapticFeedback, strong = true)
                startVoiceOrLive(fastTurnTaking = prefs.liveConversationMode)
            }
        }
    }

    private fun startVoiceOrLive(fastTurnTaking: Boolean) {
        val prefs = preferences.value
        val geminiCfg = repository.providerConfigs.value[AiProvider.GEMINI]
        if (prefs.liveConversationMode && geminiCfg?.isConfigured == true && PermissionHelper.hasMicPermission(app)) {
            startGeminiLiveSession(geminiCfg.apiKey)
        } else {
            startVoiceListening(fastTurnTaking = fastTurnTaking)
        }
    }

    private fun startGeminiLiveSession(geminiKey: String) {
        val prefs = preferences.value
        val strings = StringsProvider.forLanguage(prefs.language)
        stopGeminiLiveSession()
        liveSessionActive = true
        _voiceState.value = VoiceState.LISTENING
        _statusHint.value = strings.liveWsConnecting
        _agentThought.value = null

        viewModelScope.launch {
            val memoriesText = repository.getRelevantMemories("live voice context", 20)
                .joinToString("\n") { "- ${it.title}: ${it.content}" }
            if (liveModelsQueue.isEmpty()) {
                liveModelsQueue = GeminiLiveClient.discoverLiveModels(app.httpClient, geminiKey)
                liveModelIndex = 0
                liveSearchEnabled = true
            }
            if (!liveSessionActive) return@launch
            launchNextLiveModel(geminiKey, memoriesText)
        }
    }

    private fun launchNextLiveModel(geminiKey: String, memorySummary: String) {
        val prefs = preferences.value
        val strings = StringsProvider.forLanguage(prefs.language)
        val model = liveModelsQueue.getOrNull(liveModelIndex)
        if (model == null) {
            stopGeminiLiveSession()
            _toastEvent.tryEmit(strings.liveWsFallback)
            _statusHint.value = strings.liveWsFallback
            if (!liveLoopPausedByUser && PermissionHelper.hasMicPermission(app)) {
                startVoiceListening(fastTurnTaking = true)
            }
            return
        }

        val tools = OrionLiveTools(
            scope = viewModelScope,
            repository = repository,
            coordinator = actionCoordinator,
            onStartScreenView = { startLiveScreenStreaming() },
            onStopScreenView = { stopLiveScreenStreaming() },
            onLogMessage = { line -> _agentThought.value = line }
        )
        liveTools = tools

        val voiceName = prefs.selectedVoiceName.takeIf {
            it.isNotBlank() && it !in listOf("alloy", "nova", "shimmer", "echo", "fable", "onyx", "coral")
        } ?: "Aoede"

        val client = GeminiLiveClient(
            baseHttpClient = app.httpClient,
            apiKey = geminiKey,
            model = model,
            voiceName = voiceName,
            memorySummary = memorySummary,
            declarations = tools.declarations(),
            onToolCall = { name, args, reply -> tools.execute(name, args, reply) },
            onTranscript = { spoken ->
                viewModelScope.launch { repository.appendMessage("user", spoken, providerName = "Live") }
            },
            onAudioLevel = { level -> _audioLevel.value = level },
            onSpeakingChanged = { speaking ->
                if (liveSessionActive) {
                    _voiceState.value = if (speaking) VoiceState.SPEAKING else VoiceState.LISTENING
                }
            },
            onStatus = { status ->
                if (liveSessionActive) _statusHint.value = status
            },
            onEnded = { shouldRetry, reason ->
                if (!liveSessionActive) return@GeminiLiveClient
                liveScreenStreamJob?.cancel()
                liveScreenStreamJob = null
                when {
                    reason == "retry_no_search" && liveSearchEnabled -> {
                        liveSearchEnabled = false
                        launchNextLiveModel(geminiKey, memorySummary)
                    }
                    reason == "sleep" || reason == "stopped" || reason == "idle" -> {
                        stopGeminiLiveSession()
                        _voiceState.value = VoiceState.IDLE
                        _statusHint.value = null
                    }
                    shouldRetry -> {
                        liveModelIndex++
                        launchNextLiveModel(geminiKey, memorySummary)
                    }
                    else -> {
                        liveModelIndex++
                        if (liveModelIndex < liveModelsQueue.size) {
                            launchNextLiveModel(geminiKey, memorySummary)
                        } else {
                            stopGeminiLiveSession()
                            _toastEvent.tryEmit(strings.liveWsFallback)
                            _voiceState.value = VoiceState.IDLE
                        }
                    }
                }
            }
        )
        liveClient = client
        client.start(enableSearch = liveSearchEnabled)
    }

    private fun startLiveScreenStreaming() {
        liveScreenStreamJob?.cancel()
        liveScreenStreamJob = viewModelScope.launch(Dispatchers.IO) {
            while (liveSessionActive && liveClient != null) {
                if (SaraAccessibilityService.isRunning) {
                    val shot = kotlinx.coroutines.suspendCancellableCoroutine<String?> { cont ->
                        SaraAccessibilityService.takeScreenshotBase64 { b64 ->
                            if (cont.isActive) cont.resumeWith(Result.success(b64))
                        }
                    }
                    if (!shot.isNullOrBlank()) {
                        liveClient?.sendVideoFrame(shot)
                    }
                }
                delay(1800L)
            }
        }
    }

    private fun stopLiveScreenStreaming() {
        liveScreenStreamJob?.cancel()
        liveScreenStreamJob = null
    }

    private fun stopGeminiLiveSession() {
        liveSessionActive = false
        stopLiveScreenStreaming()
        val existing = liveClient
        liveClient = null
        liveTools = null
        existing?.stop(retry = false, reason = "stopped")
        _audioLevel.value = 0f
    }

    private fun startVoiceListening(fastTurnTaking: Boolean) {
        val prefs = preferences.value
        _statusHint.value = null
        voiceEngine.startListening(
            language = prefs.language,
            fastTurnTaking = fastTurnTaking,
            onResult = { spoken -> sendPrompt(spoken, fromVoice = true) },
            onError = { err ->
                _statusHint.value = err
                _voiceState.value = VoiceState.ERROR
            }
        )
    }

    fun sendPrompt(rawText: String, fromVoice: Boolean = false) {
        val query = rawText.trim()
        if (query.isBlank()) return

        val prefs = preferences.value
        val strings = StringsProvider.forLanguage(prefs.language)

        // Allow natural voice exit from Live Mode
        val lowerQuery = query.lowercase()
        val isStopPhrase = lowerQuery in listOf(
            "stop listening", "exit live mode", "stop live mode", "goodbye orion", "bye orion",
            "goodbye sara", "bye sara",
            "থামো", "বন্ধ করো", "লাইভ বন্ধ করো", "চুপ করো"
        )
        if (isStopPhrase && prefs.liveConversationMode) {
            setLiveConversationMode(false)
            val bye = if (prefs.language == AppLanguage.BENGALI) "ঠিক আছে, আমি থামছি। দরকার হলে ডাকবেন!" else "Okay, stopping live mode. Call me anytime."
            viewModelScope.launch {
                repository.appendMessage("user", query)
                repository.appendMessage("assistant", bye, providerName = "Orion")
            }
            if (prefs.autoSpeak) {
                voiceEngine.speak(
                    text = bye,
                    language = prefs.language,
                    speechRate = prefs.speechRate,
                    voiceMode = prefs.voiceProviderMode,
                    voiceName = prefs.selectedVoiceName,
                    stylePrompt = prefs.voiceStylePrompt,
                    configs = repository.providerConfigs.value
                )
            }
            return
        }

        viewModelScope.launch {
            repository.appendMessage("user", query)

            val allConfigs = repository.providerConfigs.value
            val hasAnyKey = allConfigs.values.any { it.isConfigured }

            if (!hasAnyKey) {
                val hint = "${strings.noKeyBannerTitle}: ${prefs.activeProvider.displayName}"
                repository.appendMessage("assistant", hint, providerName = "Orion")
                _voiceState.value = VoiceState.IDLE
                _statusHint.value = hint
                _toastEvent.tryEmit(hint)
                return@launch
            }

            _voiceState.value = VoiceState.THINKING
            _agentThought.value = strings.agentPlanningLabel
            _statusHint.value = null

            val memoriesSnapshot = repository.getRelevantMemories(query)
            val historySnapshot = repository.getRecentMessagesContext()
            val deviceContext = DeviceContextProvider.buildLiveContext(app)

            val result = aiClient.askWithFallback(
                preferredProvider = prefs.activeProvider,
                priorityOrder = prefs.fallbackPriority,
                allConfigs = allConfigs,
                language = prefs.language,
                userPrompt = query,
                memories = memoriesSnapshot,
                history = historySnapshot,
                liveDeviceContext = deviceContext,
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
                val steps = reply.steps
                _agentThought.value = reply.thought.ifBlank { null }

                val badgeParts = buildList {
                    add("${outcome.usedProvider.displayName} (${outcome.usedModel})")
                    if (outcome.usedFallback) add("Fallback")
                    if (steps.size > 1) add("${steps.size} steps")
                }
                repository.appendMessage(
                    role = "assistant",
                    text = reply.spokenReply,
                    providerName = badgeParts.joinToString(" • ")
                )
                _statusHint.value = if (outcome.usedFallback) {
                    if (prefs.language == AppLanguage.BENGALI) {
                        "উত্তর দিয়েছে: ${outcome.usedProvider.displayName} (${outcome.usedModel})"
                    } else {
                        "Answered by ${outcome.usedProvider.displayName} (${outcome.usedModel})"
                    }
                } else null

                val launchesExternal = executeAgentPlan(steps, reply.spokenReply)
                if (steps.isNotEmpty()) {
                    _agentThought.value = "${strings.agentStepsDonePrefix} ${steps.size}"
                }

                val shouldAutoListenAgain = fromVoice &&
                    prefs.liveConversationMode &&
                    !liveLoopPausedByUser &&
                    !launchesExternal &&
                    _pendingConfirmationQueue.value.isEmpty()

                if (prefs.autoSpeak) {
                    voiceEngine.speak(
                        text = reply.spokenReply,
                        language = prefs.language,
                        speechRate = prefs.speechRate,
                        voiceMode = prefs.voiceProviderMode,
                        voiceName = prefs.selectedVoiceName,
                        stylePrompt = prefs.voiceStylePrompt,
                        configs = repository.providerConfigs.value,
                        onApiFallback = { _toastEvent.tryEmit(strings.voiceFallbackToast) },
                        onComplete = {
                            if (shouldAutoListenAgain && PermissionHelper.hasMicPermission(app)) {
                                viewModelScope.launch {
                                    delay(350L)
                                    if (!liveLoopPausedByUser && preferences.value.liveConversationMode &&
                                        _voiceState.value == VoiceState.IDLE
                                    ) {
                                        startVoiceListening(fastTurnTaking = true)
                                    }
                                }
                            }
                        }
                    )
                } else {
                    _voiceState.value = VoiceState.IDLE
                    if (shouldAutoListenAgain && PermissionHelper.hasMicPermission(app)) {
                        delay(350L)
                        startVoiceListening(fastTurnTaking = true)
                    }
                }
                delay(2400L)
                _agentThought.value = null
            }.onFailure { err ->
                val message = err.message ?: strings.stateError
                repository.appendMessage("assistant", message, providerName = prefs.activeProvider.displayName)
                _statusHint.value = message
                _agentThought.value = null
                _voiceState.value = VoiceState.ERROR
            }
        }
    }

    /**
     * Executes multi-step agentic action plans sequentially. Returns true if an external
     * app activity was opened (so Live Mode won't prematurely hijack the mic over it).
     */
    private suspend fun executeAgentPlan(
        steps: List<AgentActionStep>,
        spokenIntro: String
    ): Boolean {
        var openedExternal = false
        for (step in steps) {
            if (step.actionType == ActionType.NONE) continue
            val isExternal = step.actionType in listOf(
                ActionType.CALL, ActionType.WHATSAPP, ActionType.SMS,
                ActionType.YOUTUBE, ActionType.SEARCH, ActionType.OPEN_URL,
                ActionType.OPEN_APP, ActionType.CALENDAR_EVENT, ActionType.NOTE_SHARE
            )
            if (isExternal) openedExternal = true
            handleAssistantAction(step = step, spokenIntro = spokenIntro)
        }
        return openedExternal
    }

    private suspend fun handleAssistantAction(
        step: AgentActionStep,
        spokenIntro: String
    ) {
        val prefs = preferences.value
        val strings = StringsProvider.forLanguage(prefs.language)

        when (step.actionType) {
            ActionType.NONE -> Unit
            ActionType.SAVE_MEMORY -> {
                val res = actionCoordinator.executeStep(step, confirmed = false)
                if (res != null && res.success) {
                    _toastEvent.tryEmit("${strings.memorySavedConfirm} ${res.detail}")
                }
            }
            ActionType.DELETE_MEMORY -> {
                actionCoordinator.executeStep(step, confirmed = false)
            }
            ActionType.CALL -> {
                val shouldConfirm = prefs.confirmationMode == ConfirmationMode.ASK_FIRST && prefs.confirmCalls
                val (displayName, phone) = actionExecutor.resolveContactOrNumber(step.target)
                val label = if (!phone.isNullOrBlank() && displayName != phone) "$displayName ($phone)" else displayName
                if (shouldConfirm) {
                    enqueueConfirmation(
                        PendingActionConfirmation(
                            actionType = ActionType.CALL,
                            targetDisplay = label,
                            rawTarget = step.target,
                            spokenIntro = spokenIntro
                        )
                    )
                } else {
                    executeConfirmedStep(step, confirmed = false)
                }
            }
            ActionType.WHATSAPP, ActionType.SMS -> {
                val shouldConfirm = prefs.confirmationMode == ConfirmationMode.ASK_FIRST && prefs.confirmWhatsApp
                val (displayName, _) = actionExecutor.resolveContactOrNumber(step.target)
                if (shouldConfirm) {
                    enqueueConfirmation(
                        PendingActionConfirmation(
                            actionType = step.actionType,
                            targetDisplay = displayName,
                            rawTarget = step.target,
                            messageBody = step.messageBody,
                            spokenIntro = spokenIntro
                        )
                    )
                } else {
                    executeConfirmedStep(step, confirmed = false)
                }
            }
            ActionType.YOUTUBE, ActionType.SEARCH, ActionType.OPEN_URL, ActionType.OPEN_APP -> {
                val shouldConfirm = prefs.confirmationMode == ConfirmationMode.ASK_FIRST && prefs.confirmOpens
                if (shouldConfirm) {
                    enqueueConfirmation(
                        PendingActionConfirmation(
                            actionType = step.actionType,
                            targetDisplay = step.target,
                            rawTarget = step.target,
                            spokenIntro = spokenIntro
                        )
                    )
                } else {
                    executeConfirmedStep(step, confirmed = false)
                }
            }
            ActionType.SET_ALARM, ActionType.SET_TIMER, ActionType.FLASHLIGHT,
            ActionType.VOLUME, ActionType.CALENDAR_EVENT, ActionType.NOTE_SHARE -> {
                executeConfirmedStep(step, confirmed = false)
            }
        }
    }

    private fun enqueueConfirmation(item: PendingActionConfirmation) {
        _pendingConfirmationQueue.value = _pendingConfirmationQueue.value + item
    }

    fun confirmPendingAction() {
        val currentQueue = _pendingConfirmationQueue.value
        val pending = currentQueue.firstOrNull() ?: return
        _pendingConfirmationQueue.value = currentQueue.drop(1)
        viewModelScope.launch {
            executeConfirmedStep(
                AgentActionStep(
                    actionType = pending.actionType,
                    target = pending.rawTarget,
                    messageBody = pending.messageBody
                ),
                confirmed = true
            )
        }
    }

    fun dismissPendingAction() {
        val currentQueue = _pendingConfirmationQueue.value
        val pending = currentQueue.firstOrNull() ?: return
        _pendingConfirmationQueue.value = currentQueue.drop(1)
        viewModelScope.launch {
            repository.logAction(pending.actionType, pending.targetDisplay, "cancelled")
        }
    }

    private suspend fun executeConfirmedStep(step: AgentActionStep, confirmed: Boolean) {
        val strings = StringsProvider.forLanguage(preferences.value.language)
        val result = actionCoordinator.executeStep(step, confirmed = confirmed) ?: return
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
        stopGeminiLiveSession()
        // Shared VoiceEngine belongs to SaraApp; only stop in-app audio if capsule service isn't running
        if (!SaraForegroundService.isRunning.value) {
            voiceEngine.stopListening()
            voiceEngine.stopSpeaking()
        }
    }
}
