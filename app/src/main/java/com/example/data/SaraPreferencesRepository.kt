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
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val FLOATING_ENABLED = booleanPreferencesKey("floating_enabled")
        val SCREEN_VISION_ENABLED = booleanPreferencesKey("screen_vision_enabled")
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
            autoSpeak = prefs[Keys.AUTO_SPEAK] ?: true,
            speechRate = prefs[Keys.SPEECH_RATE] ?: 1.0f,
            floatingEnabled = prefs[Keys.FLOATING_ENABLED] ?: false,
            screenVisionEnabled = prefs[Keys.SCREEN_VISION_ENABLED] ?: false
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

    suspend fun setAutoSpeak(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.AUTO_SPEAK] = enabled }
    }

    suspend fun setSpeechRate(rate: Float) {
        context.saraDataStore.edit { it[Keys.SPEECH_RATE] = rate.coerceIn(0.6f, 1.6f) }
    }

    suspend fun setFloatingEnabled(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.FLOATING_ENABLED] = enabled }
    }

    suspend fun setScreenVisionEnabled(enabled: Boolean) {
        context.saraDataStore.edit { it[Keys.SCREEN_VISION_ENABLED] = enabled }
    }
}
