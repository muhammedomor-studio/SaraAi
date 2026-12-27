package com.example.data

enum class AiProvider(
    val id: String,
    val displayName: String,
    val vendorLabel: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val supportsVision: Boolean
) {
    GEMINI(
        id = "gemini",
        displayName = "Gemini",
        vendorLabel = "Google AI",
        defaultModel = "gemini-3.8-flash",
        suggestedModels = listOf("gemini-3.8-flash", "gemini-2.5-flash", "gemini-2.5-pro"),
        supportsVision = true
    ),
    OPENAI(
        id = "openai",
        displayName = "ChatGPT",
        vendorLabel = "OpenAI",
        defaultModel = "gpt-4o-mini",
        suggestedModels = listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini"),
        supportsVision = true
    ),
    CLAUDE(
        id = "claude",
        displayName = "Claude",
        vendorLabel = "Anthropic",
        defaultModel = "claude-3-5-sonnet-latest",
        suggestedModels = listOf(
            "claude-3-5-sonnet-latest",
            "claude-3-5-haiku-latest",
            "claude-3-7-sonnet-latest"
        ),
        supportsVision = true
    );

    companion object {
        fun fromId(id: String?): AiProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: GEMINI

        fun parsePriorityOrder(raw: String?): List<AiProvider> {
            val parsed = raw
                ?.split(",")
                ?.mapNotNull { token -> entries.firstOrNull { it.id == token.trim() } }
                ?.distinct()
                .orEmpty()
            return (parsed + entries.filterNot { it in parsed })
        }
    }
}

enum class AppLanguage(val code: String, val localeTag: String, val displayLabel: String) {
    ENGLISH("en", "en-US", "English"),
    BENGALI("bn", "bn-BD", "বাংলা");

    companion object {
        fun fromCode(code: String?): AppLanguage =
            entries.firstOrNull { it.code == code } ?: ENGLISH
    }
}

enum class ThemeMode(val id: String) {
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromId(id: String?): ThemeMode =
            entries.firstOrNull { it.id == id } ?: LIGHT
    }
}

enum class ConfirmationMode(val id: String) {
    ASK_FIRST("ask_first"),
    DIRECT("direct");

    companion object {
        fun fromId(id: String?): ConfirmationMode =
            entries.firstOrNull { it.id == id } ?: ASK_FIRST
    }
}

enum class ScreenVisionMode(val id: String) {
    AUTO("auto"),
    FULL_IMAGE("full_image"),
    TEXT_ONLY("text_only");

    companion object {
        fun fromId(id: String?): ScreenVisionMode =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

enum class MemoryCategory(val id: String) {
    PROFILE("profile"),
    PREFERENCE("preference"),
    NOTE("note"),
    FACT("fact");

    companion object {
        fun fromId(id: String?): MemoryCategory =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: NOTE
    }
}

enum class VoiceState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    ERROR
}

enum class ActionType(val id: String) {
    NONE("none"),
    CALL("call"),
    WHATSAPP("whatsapp"),
    YOUTUBE("youtube"),
    SEARCH("search"),
    OPEN_URL("open_url"),
    SAVE_MEMORY("save_memory"),
    SET_ALARM("set_alarm"),
    SET_TIMER("set_timer"),
    FLASHLIGHT("flashlight"),
    VOLUME("volume"),
    CALENDAR_EVENT("calendar_event"),
    OPEN_APP("open_app");

    companion object {
        fun fromId(id: String?): ActionType =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: NONE
    }
}

data class UserPreferences(
    val language: AppLanguage = AppLanguage.ENGLISH,
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val confirmationMode: ConfirmationMode = ConfirmationMode.ASK_FIRST,
    val confirmCalls: Boolean = true,
    val confirmWhatsApp: Boolean = true,
    val confirmOpens: Boolean = false,
    val activeProvider: AiProvider = AiProvider.GEMINI,
    val fallbackPriority: List<AiProvider> = listOf(AiProvider.GEMINI, AiProvider.OPENAI, AiProvider.CLAUDE),
    val autoSpeak: Boolean = true,
    val speechRate: Float = 1.0f,
    val hapticFeedback: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val screenVisionMode: ScreenVisionMode = ScreenVisionMode.AUTO,
    val floatingEnabled: Boolean = false,
    val screenVisionEnabled: Boolean = false
)

enum class ModelTier(val id: String) {
    AUTO_FREE("auto_free"),
    PAID_PRO("paid_pro"),
    CUSTOM("custom");

    companion object {
        fun fromId(id: String?): ModelTier =
            entries.firstOrNull { it.id == id } ?: AUTO_FREE
    }
}

data class ProviderKeyState(
    val provider: AiProvider,
    val apiKey: String = "",
    val model: String = "",
    val modelTier: ModelTier = ModelTier.AUTO_FREE,
    val autoDetectedModel: String = "",
    val liveModels: List<String> = emptyList(),
    val isRefreshingModels: Boolean = false,
    val connectionStatus: ConnectionStatus = ConnectionStatus.Idle
) {
    val isConfigured: Boolean get() = apiKey.isNotBlank()
}

sealed interface ConnectionStatus {
    data object Idle : ConnectionStatus
    data object Testing : ConnectionStatus
    data class Success(val message: String) : ConnectionStatus
    data class Error(val message: String) : ConnectionStatus
}

data class ParsedAssistantReply(
    val spokenReply: String,
    val actionType: ActionType = ActionType.NONE,
    val target: String = "",
    val messageBody: String = "",
    val memoryTitle: String = "",
    val memoryCategory: MemoryCategory = MemoryCategory.NOTE
)

data class PendingActionConfirmation(
    val actionType: ActionType,
    val targetDisplay: String,
    val rawTarget: String,
    val messageBody: String = "",
    val spokenIntro: String = ""
)

enum class AppTab(val route: String) {
    HOME("home"),
    MEMORY("memory"),
    VAULT("vault"),
    SETTINGS("settings")
}
