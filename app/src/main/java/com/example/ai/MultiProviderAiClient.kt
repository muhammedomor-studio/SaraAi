package com.example.ai

import com.example.data.ActionType
import com.example.data.AiProvider
import com.example.data.AppLanguage
import com.example.data.MemoryCategory
import com.example.data.ParsedAssistantReply
import com.example.data.ProviderKeyState
import com.example.data.db.ConversationMessage
import com.example.data.db.MemoryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

data class AssistantCallOutcome(
    val reply: ParsedAssistantReply,
    val usedProvider: AiProvider,
    val usedModel: String,
    val usedFallback: Boolean,
    val triedSummary: String = ""
)

class MultiProviderAiClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun testConnection(
        provider: AiProvider,
        apiKey: String,
        model: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("API key is empty."))
        }
        runCatching {
            val targetModel = model.trim().ifBlank { provider.defaultModel }
            val pingPrompt = "Reply with only: Connected."
            val text = when (provider) {
                AiProvider.GEMINI -> callGemini(
                    apiKey = apiKey,
                    model = targetModel,
                    systemPrompt = "You are a connectivity test assistant.",
                    history = emptyList(),
                    userPrompt = pingPrompt,
                    imageBase64Jpeg = null
                )
                AiProvider.OPENAI -> callOpenAi(
                    apiKey = apiKey,
                    model = targetModel,
                    systemPrompt = "You are a connectivity test assistant.",
                    history = emptyList(),
                    userPrompt = pingPrompt,
                    imageBase64Jpeg = null
                )
                AiProvider.CLAUDE -> callClaude(
                    apiKey = apiKey,
                    model = targetModel,
                    systemPrompt = "You are a connectivity test assistant.",
                    history = emptyList(),
                    userPrompt = pingPrompt,
                    imageBase64Jpeg = null
                )
            }
            if (text.isBlank()) {
                "${provider.displayName} responded with empty text."
            } else {
                "${provider.displayName} ($targetModel) connected."
            }
        }
    }

    /**
     * Tries the user's selected provider + model first.
     * If that model is busy, rate-limited, overloaded, timed out, or unavailable,
     * automatically cycles through alternate models of the same provider and then
     * every other configured provider until one responds successfully.
     */
    suspend fun askWithFallback(
        preferredProvider: AiProvider,
        allConfigs: Map<AiProvider, ProviderKeyState>,
        language: AppLanguage,
        userPrompt: String,
        memories: List<MemoryEntry>,
        history: List<ConversationMessage>,
        imageBase64Jpeg: String? = null,
        onTryingFallback: ((AiProvider, String) -> Unit)? = null
    ): Result<AssistantCallOutcome> = withContext(Dispatchers.IO) {
        val candidates = buildCandidateQueue(preferredProvider, allConfigs)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("No API key configured for any AI provider.")
            )
        }

        val errors = mutableListOf<String>()

        for ((index, candidate) in candidates.withIndex()) {
            val isFallback = index > 0
            if (isFallback) {
                withContext(Dispatchers.Main) {
                    onTryingFallback?.invoke(candidate.provider, candidate.model)
                }
            }

            val attempt = askAssistant(
                provider = candidate.provider,
                apiKey = candidate.apiKey,
                model = candidate.model,
                language = language,
                userPrompt = userPrompt,
                memories = memories,
                history = history,
                imageBase64Jpeg = imageBase64Jpeg
            )

            if (attempt.isSuccess) {
                return@withContext Result.success(
                    AssistantCallOutcome(
                        reply = attempt.getOrThrow(),
                        usedProvider = candidate.provider,
                        usedModel = candidate.model,
                        usedFallback = isFallback,
                        triedSummary = errors.joinToString("; ")
                    )
                )
            } else {
                val err = attempt.exceptionOrNull()
                val msg = err?.message ?: "Unknown error"
                errors.add("${candidate.provider.displayName}/${candidate.model}: $msg")

                // Only stop immediately on auth failure for a single key? Still continue to other providers!
                if (!shouldFallbackOnError(err, msg) && candidate.provider == preferredProvider && index == 0) {
                    // Skip remaining models on same provider if API key itself is invalid
                    continue
                }
            }
        }

        Result.failure(
            IllegalStateException(
                "All configured models are busy or unavailable.\n${errors.take(3).joinToString("\n")}"
            )
        )
    }

    private data class ModelCandidate(
        val provider: AiProvider,
        val apiKey: String,
        val model: String
    )

    private fun buildCandidateQueue(
        preferredProvider: AiProvider,
        allConfigs: Map<AiProvider, ProviderKeyState>
    ): List<ModelCandidate> {
        val queue = mutableListOf<ModelCandidate>()
        val orderedProviders = listOf(preferredProvider) +
            AiProvider.entries.filter { it != preferredProvider }

        for (provider in orderedProviders) {
            val config = allConfigs[provider] ?: continue
            if (!config.isConfigured) continue

            val preferredModel = config.model.trim().ifBlank { provider.defaultModel }
            val modelList = (listOf(preferredModel) + provider.suggestedModels)
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()

            for (model in modelList) {
                queue.add(ModelCandidate(provider, config.apiKey, model))
            }
        }
        return queue
    }

    private fun shouldFallbackOnError(error: Throwable?, message: String): Boolean {
        if (error is InterruptedIOException) return true
        val lower = message.lowercase()
        val busyMarkers = listOf(
            "429", "500", "502", "503", "504",
            "rate limit", "quota", "overloaded", "busy", "timeout",
            "temporarily unavailable", "capacity", "resource_exhausted",
            "try again", "model not found", "not found"
        )
        return busyMarkers.any { lower.contains(it) }
    }

    suspend fun askAssistant(
        provider: AiProvider,
        apiKey: String,
        model: String,
        language: AppLanguage,
        userPrompt: String,
        memories: List<MemoryEntry>,
        history: List<ConversationMessage>,
        imageBase64Jpeg: String? = null
    ): Result<ParsedAssistantReply> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("No API key configured for ${provider.displayName}.")
            )
        }
        runCatching {
            val targetModel = model.trim().ifBlank { provider.defaultModel }
            val systemPrompt = buildSystemPrompt(language, memories, imageBase64Jpeg != null)
            val rawResponse = when (provider) {
                AiProvider.GEMINI -> callGemini(
                    apiKey, targetModel, systemPrompt, history, userPrompt, imageBase64Jpeg
                )
                AiProvider.OPENAI -> callOpenAi(
                    apiKey, targetModel, systemPrompt, history, userPrompt, imageBase64Jpeg
                )
                AiProvider.CLAUDE -> callClaude(
                    apiKey, targetModel, systemPrompt, history, userPrompt, imageBase64Jpeg
                )
            }
            parseStructuredReply(rawResponse)
        }
    }

    private fun buildSystemPrompt(
        language: AppLanguage,
        memories: List<MemoryEntry>,
        hasScreenImage: Boolean
    ): String {
        val langInstruction = if (language == AppLanguage.BENGALI) {
            "Respond naturally and concisely in Bengali (বাংলা) unless the user specifically asks in English."
        } else {
            "Respond naturally and concisely in English unless the user speaks Bengali (then respond in Bengali)."
        }

        val memoryBlock = if (memories.isEmpty()) {
            "None saved yet."
        } else {
            memories.joinToString("\n") { "- [${it.category}] ${it.title}: ${it.content}" }
        }

        val visionNote = if (hasScreenImage) {
            "A live screenshot from the user's Android screen is attached. Inspect it carefully and answer their question directly."
        } else {
            "No screenshot is attached."
        }

        return """
            You are Sara, a calm, capable, professional personal voice assistant on Android.
            $langInstruction
            Keep spoken replies short, clear, and helpful (1-3 sentences unless detailed info is requested).
            $visionNote

            User's saved local memories:
            $memoryBlock

            Always respond ONLY with a valid JSON object matching this exact schema (no markdown fences):
            {
              "reply": "Short natural message to speak and show to the user",
              "action": "none | call | whatsapp | youtube | search | open_url | save_memory",
              "target": "Contact name/number for call or whatsapp, search query for youtube/search, https URL for open_url, or memory content for save_memory",
              "message": "Message text when action is whatsapp; empty otherwise",
              "memory_title": "Short title when action is save_memory; empty otherwise",
              "memory_category": "profile | preference | note | fact"
            }

            Action rules:
            - Use "call" when the user wants to phone/call someone.
            - Use "whatsapp" when the user asks to send a WhatsApp message (put recipient in target, text in message).
            - Use "youtube" when the user wants to play a song/video on YouTube.
            - Use "search" when the user asks to search Google/web/browser.
            - Use "open_url" only for explicit valid https:// website URLs.
            - Use "save_memory" when the user says remember/note/save a personal fact or preference (put fact in target).
            - Otherwise use "none".
        """.trimIndent()
    }

    private fun callGemini(
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ConversationMessage>,
        userPrompt: String,
        imageBase64Jpeg: String?
    ): String {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val contents = JSONArray()

        history.takeLast(8).forEach { msg ->
            if (msg.role == "user" || msg.role == "assistant") {
                val role = if (msg.role == "user") "user" else "model"
                contents.put(
                    JSONObject().apply {
                        put("role", role)
                        put("parts", JSONArray().put(JSONObject().put("text", msg.text)))
                    }
                )
            }
        }

        val currentParts = JSONArray().apply {
            put(JSONObject().put("text", userPrompt))
            if (!imageBase64Jpeg.isNullOrBlank()) {
                put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", imageBase64Jpeg)
                    )
                )
            }
        }
        contents.put(JSONObject().put("role", "user").put("parts", currentParts))

        val bodyJson = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            put("contents", contents)
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.4)
                    .put("maxOutputTokens", 700)
            )
        }

        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(extractErrorMessage(raw, "Gemini HTTP ${response.code}"))
            }
            val root = JSONObject(raw)
            val candidates = root.optJSONArray("candidates") ?: return ""
            val first = candidates.optJSONObject(0) ?: return ""
            val parts = first.optJSONObject("content")?.optJSONArray("parts") ?: return ""
            return buildString {
                for (i in 0 until parts.length()) {
                    append(parts.optJSONObject(i)?.optString("text").orEmpty())
                }
            }.trim()
        }
    }

    private fun callOpenAi(
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ConversationMessage>,
        userPrompt: String,
        imageBase64Jpeg: String?
    ): String {
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            history.takeLast(8).forEach { msg ->
                if (msg.role == "user" || msg.role == "assistant") {
                    put(JSONObject().put("role", msg.role).put("content", msg.text))
                }
            }
            if (!imageBase64Jpeg.isNullOrBlank()) {
                val contentParts = JSONArray()
                    .put(JSONObject().put("type", "text").put("text", userPrompt))
                    .put(
                        JSONObject()
                            .put("type", "image_url")
                            .put(
                                "image_url",
                                JSONObject().put("url", "data:image/jpeg;base64,$imageBase64Jpeg")
                            )
                    )
                put(JSONObject().put("role", "user").put("content", contentParts))
            } else {
                put(JSONObject().put("role", "user").put("content", userPrompt))
            }
        }

        val bodyJson = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            put("temperature", 0.4)
            put("max_tokens", 700)
        }

        val request = Request.Builder()
            .url("https://api.openai.com/v1/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(extractErrorMessage(raw, "OpenAI HTTP ${response.code}"))
            }
            val root = JSONObject(raw)
            val choices = root.optJSONArray("choices") ?: return ""
            return choices.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                ?.trim()
                .orEmpty()
        }
    }

    private fun callClaude(
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ConversationMessage>,
        userPrompt: String,
        imageBase64Jpeg: String?
    ): String {
        val messages = JSONArray()
        history.takeLast(8).forEach { msg ->
            if (msg.role == "user" || msg.role == "assistant") {
                messages.put(JSONObject().put("role", msg.role).put("content", msg.text))
            }
        }

        if (!imageBase64Jpeg.isNullOrBlank()) {
            val contentParts = JSONArray()
                .put(
                    JSONObject()
                        .put("type", "image")
                        .put(
                            "source",
                            JSONObject()
                                .put("type", "base64")
                                .put("media_type", "image/jpeg")
                                .put("data", imageBase64Jpeg)
                        )
                )
                .put(JSONObject().put("type", "text").put("text", userPrompt))
            messages.put(JSONObject().put("role", "user").put("content", contentParts))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", userPrompt))
        }

        val bodyJson = JSONObject().apply {
            put("model", model)
            put("max_tokens", 700)
            put("system", systemPrompt)
            put("messages", messages)
        }

        val request = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(extractErrorMessage(raw, "Claude HTTP ${response.code}"))
            }
            val root = JSONObject(raw)
            val content = root.optJSONArray("content") ?: return ""
            return buildString {
                for (i in 0 until content.length()) {
                    val block = content.optJSONObject(i)
                    if (block?.optString("type") == "text") {
                        append(block.optString("text"))
                    }
                }
            }.trim()
        }
    }

    private fun extractErrorMessage(rawBody: String, fallback: String): String {
        return runCatching {
            val obj = JSONObject(rawBody)
            obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: fallback
        }.getOrDefault(fallback)
    }

    private fun parseStructuredReply(raw: String): ParsedAssistantReply {
        val cleaned = raw
            .trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val jsonStart = cleaned.indexOf('{')
        val jsonEnd = cleaned.lastIndexOf('}')
        if (jsonStart >= 0 && jsonEnd > jsonStart) {
            val slice = cleaned.substring(jsonStart, jsonEnd + 1)
            val parsed = runCatching {
                val obj = JSONObject(slice)
                ParsedAssistantReply(
                    spokenReply = obj.optString("reply").ifBlank { cleaned },
                    actionType = ActionType.fromId(obj.optString("action")),
                    target = obj.optString("target"),
                    messageBody = obj.optString("message"),
                    memoryTitle = obj.optString("memory_title"),
                    memoryCategory = MemoryCategory.fromId(obj.optString("memory_category"))
                )
            }.getOrNull()
            if (parsed != null) return parsed
        }

        return ParsedAssistantReply(spokenReply = cleaned.ifBlank { "Done." })
    }
}
