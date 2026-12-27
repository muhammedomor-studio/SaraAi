package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.saraDataStore by preferencesDataStore(name = "sara_preferences")

class SaraPreferencesRepository(private val context: Context) {

    private object Keys {
        val LANGUAGE = stringPreferencesKey("app_language")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val CONFIRM_MODE = stringPreferencesKey("confirm_mode")
        val CONFIRM_CALLS = booleanPreferencesKey("confirm_calls")
        val CONFIRM_WHATSAPP = booleanPreferencesKey("confirm_whatsapp")
        val CONFIRM_OPENS = booleanPreferencesKey("confirm_opens")
        val ACTIVE_PROVIDER = stringPreferencesKey("active_provider")
        val FALLBACK_PRIORITY = stringPreferencesKey("fallback_priority")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak")
        val HAPTIC_FEEDBACK = booleanPreferencesKey("haptic_feedback")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val SCREEN_VISION_MODE = stringPreferencesKey("screen_vision_mode")
        val FLOATING_ENABLED = booleanPreferencesKey("floating_enabled")
        val SCREEN_VISION_ENABLED = booleanPreferencesKey("screen_vision_enabled")
        val LIVE_CONVERSATION_MODE = booleanPreferencesKey("live_conversation_mode")
        val VOICE_PROVIDER_MODE = stringPreferencesKey("voice_provider_mode")
        val SELECTED_VOICE_NAME = stringPreferencesKey("selected_voice_name")
        val VOICE_STYLE_PROMPT = stringPreferencesKey("voice_style_prompt")
    }

    val preferences: Flow<UserPreferences> = context.saraDataStore.data.map { prefs ->
        UserPreferences(
            language = AppLanguage.fromCode(prefs[Keys.LANGUAGE]),
            themeMode = ThemeMode.fromId(prefs[Keys.THEME_MODE]),
            confirmationMode = ConfirmationMode.fromId(prefs[Keys.CONFIRM_MODE]),
            confirmCalls = prefs[Keys.CONFIRM_CALLS] ?: true,
            confirmWhatsApp = prefs[Keys.CONFIRM_WHATSAPP] ?: true,
            confirmOpens = prefs[Keys.CONFIRM_OPENS] ?: false,
            activeProvider = AiProvider.fromId(prefs[Keys.ACTIVE_PROVIDER]),
            fallbackPriority = AiProvider.parsePriorityOrder(prefs[Keys.FALLBACK_PRIORITY]),
            autoSpeak = prefs[Keys.AUTO_SPEAK] ?: true,
            speechRate = prefs[Keys.SPEECH_RATE] ?: 1.0f,
            hapticFeedback = prefs[Keys.HAPTIC_FEEDBACK] ?: true,
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
            screenVisionMode = ScreenVisionMode.fromId(prefs[Keys.SCREEN_VISION_MODE]),
            floatingEnabled = prefs[Keys.FLOATING_ENABLED] ?: false,
            screenVisionEnabled = prefs[Keys.SCREEN_VISION_ENABLED] ?: false,
            liveConversationMode = prefs[Keys.LIVE_CONVERSATION_MODE] ?: false,
            voiceProviderMode = VoiceProviderMode.fromId(prefs[Keys.VOICE_PROVIDER_MODE]),
            selectedVoiceName = prefs[Keys.SELECTED_VOICE_NAME] ?: "Aoede",
            voiceStylePrompt = prefs[Keys.VOICE_STYLE_PROMPT].orEmpty()
        )
    }

    suspend fun setLanguage(language: AppLanguage) {
        context.saraDataStore.edit { it[Keys.LANGUAGE] = language.code }
    }

    suspend fun setThemeMode(themeMode: ThemeMode) {
        context.saraDataStore.edit { it[Keys.THEME_MODE] = themeMode.id }
    }

    suspend fun setConfirmationMode(mode: ConfirmationMode) {
        context.saraDataStore.edit { it[Keys.CONFIRM_MODE] = mode.id }
    }

    suspend fun setConfirmCalls(value: Boolean) {
        context.saraDataStore.edit { it[Keys.CONFIRM_CALLS] = value }
    }

    suspend fun setConfirmWhatsApp(value: Boolean) {
        context.saraDataStore.edit { it[Keys.CONFIRM_WHATSAPP] = value }
    }

    suspend fun setConfirmOpens(value: Boolean) {
        context.saraDataStore.edit { it[Keys.CONFIRM_OPENS] = value }
    }

    suspend fun setActiveProvider(provider: AiProvider) {
        context.saraDataStore.edit { it[Keys.ACTIVE_PROVIDER] = provider.id }
    }

    suspend fun setFallbackPriority(order: List<AiProvider>) {
        context.saraDataStore.edit { it[Keys.FALLBACK_PRIORITY] = order.joinToString(",") { p -> p.id } }
    }

    suspend fun setAutoSpeak(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.AUTO_SPEAK] = enabled }
    }

    suspend fun setHapticFeedback(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.HAPTIC_FEEDBACK] = enabled }
    }

    suspend fun setSpeechRate(rate: Float) {
        context.saraDataStore.edit { it[Keys.SPEECH_RATE] = rate.coerceIn(0.6f, 1.6f) }
    }

    suspend fun setWakeWordEnabled(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.WAKE_WORD_ENABLED] = enabled }
    }

    suspend fun setScreenVisionMode(mode: ScreenVisionMode) {
        context.saraDataStore.edit { it[Keys.SCREEN_VISION_MODE] = mode.id }
    }

    suspend fun setFloatingEnabled(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.FLOATING_ENABLED] = enabled }
    }

    suspend fun setScreenVisionEnabled(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.SCREEN_VISION_ENABLED] = enabled }
    }

    suspend fun setLiveConversationMode(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.LIVE_CONVERSATION_MODE] = enabled }
    }

    suspend fun setVoiceProviderMode(mode: VoiceProviderMode) {
        context.saraDataStore.edit { it[Keys.VOICE_PROVIDER_MODE] = mode.id }
    }

    suspend fun setSelectedVoiceName(voiceName: String) {
        context.saraDataStore.edit { it[Keys.SELECTED_VOICE_NAME] = voiceName.trim().ifBlank { "Aoede" } }
    }

    suspend fun setVoiceStylePrompt(style: String) {
        context.saraDataStore.edit { it[Keys.VOICE_STYLE_PROMPT] = style.trim() }
    }
}
