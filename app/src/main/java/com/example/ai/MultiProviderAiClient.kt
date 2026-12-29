package com.example.ai

import com.example.data.ActionType
import com.example.data.AgentActionStep
import com.example.data.AiProvider
import com.example.data.AppLanguage
import com.example.data.MemoryCategory
import com.example.data.ModelTier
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class AssistantCallOutcome(
    val reply: ParsedAssistantReply,
    val usedProvider: AiProvider,
    val usedModel: String,
    val usedFallback: Boolean,
    val triedSummary: String = ""
)

data class LiveModelCatalog(
    val allChatModels: List<String>,
    val rankedForFree: List<String>,
    val rankedForPro: List<String>
)

class MultiProviderAiClient(baseHttpClient: OkHttpClient = OkHttpClient()) {

    private val client = baseHttpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(16, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * Queries the provider's live Models API so Sara automatically adopts new free/fast
     * or flagship/paid models as soon as they launch—never stuck on deprecated IDs.
     */
    suspend fun fetchLiveModels(
        provider: AiProvider,
        apiKey: String,
        forceRefresh: Boolean = false
    ): Result<LiveModelCatalog> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("API key is empty."))
        }
        val cacheKey = "${provider.id}:${apiKey.hashCode()}"
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = catalogCache[cacheKey]
            if (cached != null && now - cached.fetchedAt < CATALOG_CACHE_TTL_MS) {
                return@withContext Result.success(cached.catalog)
            }
        }

        runCatching {
            val rawIds = when (provider) {
                AiProvider.GEMINI -> fetchGeminiModels(apiKey)
                AiProvider.OPENAI -> fetchOpenAiModels(apiKey)
                AiProvider.CLAUDE -> fetchClaudeModels(apiKey)
            }.distinct()

            if (rawIds.isEmpty()) {
                error("No chat-capable models returned by ${provider.displayName}.")
            }

            val freeRanked = rankModels(provider, rawIds, preferPro = false)
            val proRanked = rankModels(provider, rawIds, preferPro = true)
            val catalog = LiveModelCatalog(
                allChatModels = freeRanked,
                rankedForFree = freeRanked,
                rankedForPro = proRanked
            )
            catalogCache[cacheKey] = CachedCatalog(catalog, now)
            catalog
        }
    }

    private fun fetchGeminiModels(apiKey: String): List<String> {
        val url = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=200"
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(extractErrorMessage(raw, "Gemini Models HTTP ${response.code}"))
            }
            val modelsArray = JSONObject(raw).optJSONArray("models") ?: return emptyList()
            val excluded = listOf(
                "embedding", "aqa", "imagen", "veo", "tts", "audio", "whisper",
                "vision-only", "live", "native-audio", "robotics", "computer-use",
                "banana", "image-gen", "learnlm"
            )
            val result = mutableListOf<String>()
            for (i in 0 until modelsArray.length()) {
                val obj = modelsArray.optJSONObject(i) ?: continue
                val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                var supportsGenerate = false
                for (m in 0 until methods.length()) {
                    if (methods.optString(m) == "generateContent") {
                        supportsGenerate = true
                        break
                    }
                }
                if (!supportsGenerate) continue
                val name = obj.optString("name").removePrefix("models/").trim()
                val lower = name.lowercase()
                if (name.startsWith("gemini", ignoreCase = true) && excluded.none { lower.contains(it) }) {
                    result.add(name)
                }
            }
            return result
        }
    }

    private fun fetchOpenAiModels(apiKey: String): List<String> {
        val request = Request.Builder()
            .url("https://api.openai.com/v1/models")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(extractErrorMessage(raw, "OpenAI Models HTTP ${response.code}"))
            }
            val data = JSONObject(raw).optJSONArray("data") ?: return emptyList()
            val excluded = listOf(
                "embedding", "whisper", "tts", "dall-e", "image", "realtime",
                "audio", "transcribe", "moderation", "instruct", "babbage", "davinci", "codex"
            )
            val result = mutableListOf<String>()
            for (i in 0 until data.length()) {
                val id = data.optJSONObject(i)?.optString("id")?.trim().orEmpty()
                val lower = id.lowercase()
                val isChat = lower.startsWith("gpt-") || lower.startsWith("o1") ||
                    lower.startsWith("o3") || lower.startsWith("o4")
                if (isChat && excluded.none { lower.contains(it) }) {
                    result.add(id)
                }
            }
            return result
        }
    }

    private fun fetchClaudeModels(apiKey: String): List<String> {
        val request = Request.Builder()
            .url("https://api.anthropic.com/v1/models?limit=100")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(extractErrorMessage(raw, "Claude Models HTTP ${response.code}"))
            }
            val data = JSONObject(raw).optJSONArray("data") ?: return emptyList()
            val result = mutableListOf<String>()
            for (i in 0 until data.length()) {
                val id = data.optJSONObject(i)?.optString("id")?.trim().orEmpty()
                if (id.startsWith("claude", ignoreCase = true)) {
                    result.add(id)
                }
            }
            return result
        }
    }

    private fun rankModels(
        provider: AiProvider,
        models: List<String>,
        preferPro: Boolean
    ): List<String> {
        return models.sortedByDescending { model ->
            val lower = model.lowercase()
            val versionScore = extractVersionScore(lower)
            val tierScore = when (provider) {
                AiProvider.GEMINI -> {
                    val isFlashLite = lower.contains("flash-lite") || lower.contains("lite")
                    val isFlash = lower.contains("flash")
                    val isPro = lower.contains("pro")
                    if (preferPro) {
                        when {
                            isPro -> 400
                            isFlash && !isFlashLite -> 220
                            else -> 100
                        }
                    } else {
                        when {
                            isFlash && !isFlashLite -> 420
                            isFlashLite -> 320
                            isPro -> 180
                            else -> 100
                        }
                    }
                }
                AiProvider.OPENAI -> {
                    val isMini = lower.contains("mini") || lower.contains("nano")
                    if (preferPro) {
                        if (!isMini) 360 else 180
                    } else {
                        if (isMini) 360 else 180
                    }
                }
                AiProvider.CLAUDE -> {
                    val isHaiku = lower.contains("haiku")
                    val isSonnet = lower.contains("sonnet")
                    val isOpus = lower.contains("opus")
                    if (preferPro) {
                        when {
                            isOpus -> 400
                            isSonnet -> 340
                            else -> 180
                        }
                    } else {
                        when {
                            isHaiku -> 380
                            isSonnet -> 300
                            else -> 180
                        }
                    }
                }
            }
            val stabilityPenalty = when {
                lower.contains("argon") -> -300
                lower.contains("exp") -> -60
                lower.contains("preview") -> -25
                lower.contains("carbon") -> 45
                lower.contains("latest") -> 30
                else -> 0
            }
            versionScore * 10 + tierScore + stabilityPenalty
        }
    }

    private fun extractVersionScore(lowerModel: String): Double {
        val match = VERSION_REGEX.find(lowerModel) ?: return 1.0
        val major = match.groupValues.getOrNull(1)?.toDoubleOrNull() ?: 1.0
        val minor = match.groupValues.getOrNull(2)?.toDoubleOrNull() ?: 0.0
        return major * 100.0 + minor * 10.0
    }

    suspend fun testConnection(
        provider: AiProvider,
        apiKey: String,
        modelTier: ModelTier,
        customModel: String,
        onModelsDiscovered: ((List<String>, String) -> Unit)? = null
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("API key is empty."))
        }

        val liveCatalog = fetchLiveModels(provider, apiKey, forceRefresh = true).getOrNull()
        val orderedModels = resolveOrderedModels(
            provider = provider,
            modelTier = modelTier,
            customModel = customModel,
            catalog = liveCatalog
        )
        val bestModel = orderedModels.firstOrNull() ?: provider.defaultModel
        if (liveCatalog != null && onModelsDiscovered != null) {
            withContext(Dispatchers.Main) {
                onModelsDiscovered(liveCatalog.allChatModels, bestModel)
            }
        }

        var lastError: String? = null
        for (candidate in orderedModels.take(6)) {
            val attempt = runCatching {
                val pingPrompt = "Reply with only: Connected."
                val text = when (provider) {
                    AiProvider.GEMINI -> callGemini(
                        apiKey, candidate, "You are a connectivity test assistant.", emptyList(), pingPrompt, null
                    )
                    AiProvider.OPENAI -> callOpenAi(
                        apiKey, candidate, "You are a connectivity test assistant.", emptyList(), pingPrompt, null
                    )
                    AiProvider.CLAUDE -> callClaude(
                        apiKey, candidate, "You are a connectivity test assistant.", emptyList(), pingPrompt, null
                    )
                }
                if (text.isBlank()) {
                    "${provider.displayName} ($candidate) responded."
                } else {
                    "${provider.displayName} ($candidate) connected."
                }
            }
            if (attempt.isSuccess) {
                clearModelCooldown(provider, candidate)
                if (onModelsDiscovered != null) {
                    withContext(Dispatchers.Main) {
                        onModelsDiscovered(liveCatalog?.allChatModels ?: listOf(candidate), candidate)
                    }
                }
                return@withContext Result.success(candidate to attempt.getOrThrow())
            } else {
                val err = attempt.exceptionOrNull()
                lastError = err?.message ?: "Connection failed"
                if (shouldCooldownOnError(err, lastError)) {
                    markCooldown(provider, candidate)
                }
            }
        }
        Result.failure(IllegalStateException(lastError ?: "Could not connect to ${provider.displayName}."))
    }

    /**
     * Tries live auto-discovered models from the preferred provider first (respecting Auto Free /
     * Paid Pro / Custom tier), then falls back across every other configured provider.
     * Deprecated/busy models are automatically skipped and cooled down for 2 minutes.
     */
    suspend fun askWithFallback(
        preferredProvider: AiProvider,
        priorityOrder: List<AiProvider>,
        allConfigs: Map<AiProvider, ProviderKeyState>,
        language: AppLanguage,
        userPrompt: String,
        memories: List<MemoryEntry>,
        history: List<ConversationMessage>,
        imageBase64Jpeg: String? = null,
        liveDeviceContext: String = "",
        onModelsDiscovered: ((AiProvider, List<String>, String) -> Unit)? = null,
        onTryingFallback: ((AiProvider, String) -> Unit)? = null
    ): Result<AssistantCallOutcome> = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<ModelCandidate>()
        val orderedProviders = (listOf(preferredProvider) + priorityOrder + AiProvider.entries).distinct()

        for (provider in orderedProviders) {
            val config = allConfigs[provider] ?: continue
            if (!config.isConfigured) continue

            val catalog = fetchLiveModels(provider, config.apiKey, forceRefresh = false).getOrNull()
            val models = resolveOrderedModels(
                provider = provider,
                modelTier = config.modelTier,
                customModel = config.model,
                catalog = catalog,
                cachedBest = config.autoDetectedModel
            )
            if (catalog != null && models.isNotEmpty() && onModelsDiscovered != null) {
                withContext(Dispatchers.Main) {
                    onModelsDiscovered(provider, catalog.allChatModels, models.first())
                }
            }
            for (m in models.take(10)) {
                candidates.add(ModelCandidate(provider, config.apiKey, m))
            }
        }

        if (candidates.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("No API key configured for any AI provider.")
            )
        }

        val now = System.currentTimeMillis()
        val healthy = candidates.filter { !isInCooldown(it.provider, it.model, now) }
        val baseList = if (healthy.isNotEmpty()) healthy else candidates
        val queue = ArrayDeque(baseList)
        val triedKeys = mutableSetOf<String>()

        val errors = mutableListOf<String>()
        var attemptIndex = 0
        while (queue.isNotEmpty() && attemptIndex < 12) {
            val candidate = queue.removeFirst()
            val ck = key(candidate.provider, candidate.model)
            if (!triedKeys.add(ck)) continue

            val isFallback = attemptIndex > 0 || candidate.provider != preferredProvider
            attemptIndex++
            if (isFallback && onTryingFallback != null) {
                withContext(Dispatchers.Main) {
                    onTryingFallback(candidate.provider, candidate.model)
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
                imageBase64Jpeg = imageBase64Jpeg,
                liveDeviceContext = liveDeviceContext
            )

            if (attempt.isSuccess) {
                clearModelCooldown(candidate.provider, candidate.model)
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
                errors.add("${candidate.provider.displayName}/${candidate.model}: ${msg.take(110)}")

                // Auto-follow replacement model suggested by the API error message (e.g. "use models/gemini-4-carbon")
                val suggested = extractSuggestedReplacement(msg)
                if (!suggested.isNullOrBlank()) {
                    val sk = key(candidate.provider, suggested)
                    if (sk !in triedKeys) {
                        queue.addFirst(ModelCandidate(candidate.provider, candidate.apiKey, suggested))
                    }
                }

                when {
                    isPermanentDeprecationError(msg) -> markCooldown(candidate.provider, candidate.model, DEPRECATED_COOLDOWN_MS)
                    shouldCooldownOnError(err, msg) -> markCooldown(candidate.provider, candidate.model, COOLDOWN_DURATION_MS)
                }
            }
        }

        Result.failure(
            IllegalStateException(
                "All live AI models are temporarily busy.\n${errors.take(2).joinToString("\n")}"
            )
        )
    }

    private fun resolveOrderedModels(
        provider: AiProvider,
        modelTier: ModelTier,
        customModel: String,
        catalog: LiveModelCatalog?,
        cachedBest: String = ""
    ): List<String> {
        val rankedFromApi = when (modelTier) {
            ModelTier.PAID_PRO -> catalog?.rankedForPro.orEmpty()
            ModelTier.AUTO_FREE, ModelTier.CUSTOM -> catalog?.rankedForFree.orEmpty()
        }
        val combined = buildList {
            if (modelTier == ModelTier.CUSTOM && customModel.isNotBlank()) {
                add(customModel.trim())
            }
            addAll(rankedFromApi)
            if (cachedBest.isNotBlank()) add(cachedBest.trim())
            addAll(provider.suggestedModels)
        }
        return combined.filter { it.isNotBlank() }.distinct()
    }

    private data class ModelCandidate(
        val provider: AiProvider,
        val apiKey: String,
        val model: String
    )

    private data class CachedCatalog(
        val catalog: LiveModelCatalog,
        val fetchedAt: Long
    )

    private fun extractSuggestedReplacement(message: String): String? {
        val match = SUGGESTED_MODEL_REGEX.find(message) ?: return null
        val candidate = match.groupValues.getOrNull(1)?.trim()?.trimEnd('.', ',', ';', ')')
        return candidate?.takeIf { it.length >= 4 && !it.startsWith("http", ignoreCase = true) }
    }

    private fun isPermanentDeprecationError(message: String): Boolean {
        val lower = message.lowercase()
        return listOf(
            "no longer available", "deprecated", "not found", "404", "discontinued", "retired"
        ).any { lower.contains(it) }
    }

    private fun shouldCooldownOnError(error: Throwable?, message: String): Boolean {
        if (error is InterruptedIOException) return true
        val lower = message.lowercase()
        val busyMarkers = listOf(
            "429", "404", "500", "502", "503", "504",
            "rate limit", "quota", "overloaded", "busy", "timeout",
            "high demand", "spikes in demand",
            "temporarily unavailable", "capacity", "resource_exhausted",
            "try again", "no longer available", "deprecated", "not found", "unsupported"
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
        imageBase64Jpeg: String? = null,
        liveDeviceContext: String = ""
    ): Result<ParsedAssistantReply> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("No API key configured for ${provider.displayName}.")
            )
        }
        runCatching {
            val targetModel = model.trim().ifBlank { provider.defaultModel }
            val systemPrompt = buildSystemPrompt(language, memories, imageBase64Jpeg != null, liveDeviceContext)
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
        hasScreenImage: Boolean,
        liveDeviceContext: String
    ): String {
        val langInstruction = if (language == AppLanguage.BENGALI) {
            "Respond naturally, warmly, and concisely in Bengali (বাংলা) unless the user specifically asks in English."
        } else {
            "Respond naturally, warmly, and concisely in English unless the user speaks Bengali (then respond in Bengali)."
        }

        val memoryBlock = if (memories.isEmpty()) {
            "None saved yet."
        } else {
            memories.joinToString("\n") { "- [${it.category}] ${it.title}: ${it.content}" }
        }

        val contextBlock = if (liveDeviceContext.isNotBlank()) {
            liveDeviceContext
        } else {
            "Unavailable"
        }

        val visionNote = if (hasScreenImage) {
            "A live screenshot from the user's Android screen is attached. Inspect it carefully and answer their question directly."
        } else {
            "No screenshot is attached."
        }

        return """
            You are Orion, a fast, intelligent, agentic personal voice assistant running natively on Android.
            $langInstruction
            VOICE STYLE: Speak directly, briefly, and naturally (1-2 crisp sentences for voice speed unless detail is asked). Avoid markdown, bullet symbols, or URLs in "reply".
            AGENTIC BEHAVIOR:
            - You can execute MULTIPLE sequential device actions in ONE turn using the "steps" array whenever the user asks for more than one thing.
            - Proactively save important personal facts/preferences the user reveals (name, routines, preferences, reminders) using a "save_memory" step alongside answering.
            - Use live device context accurately for time, date, or battery questions.
            - Keep "thought" to 3-7 words summarizing your plan (e.g. "Saving note and setting alarm").
            $visionNote

            Live device context:
            $contextBlock

            User's saved local memories:
            $memoryBlock

            Always respond ONLY with a valid JSON object matching this schema (no markdown fences):
            {
              "thought": "Brief 3-7 word plan",
              "reply": "Short natural spoken reply for the user",
              "steps": [
                {
                  "action": "call | whatsapp | sms | youtube | search | open_url | save_memory | delete_memory | set_alarm | set_timer | flashlight | volume | calendar_event | note_share | open_app",
                  "target": "Target matching action rule",
                  "message": "Optional message/label/duration/body",
                  "memory_title": "Short title for save_memory",
                  "memory_category": "profile | preference | note | fact",
                  "start_time_iso": "Optional YYYY-MM-DDTHH:MM local time for calendar_event",
                  "duration_minutes": 60
                }
              ]
            }

            Action rules:
            - "call": target = contact name or phone number.
            - "whatsapp": target = recipient name/number, message = message text.
            - "sms": target = recipient name/number, message = SMS text.
            - "youtube": target = song or video query.
            - "search": target = web search query.
            - "open_url": target = explicit https:// URL.
            - "save_memory": target = fact to remember, memory_title = short label.
            - "delete_memory": target = keyword of memory to forget.
            - "set_alarm": target = 24-hour HH:MM (e.g. "07:30"), message = alarm label.
            - "set_timer": target = duration in seconds (e.g. "300"), message = timer label.
            - "flashlight": target = "on" or "off".
            - "volume": target = "up", "down", "mute", or "max".
            - "calendar_event": target = event title, message = optional description, start_time_iso = exact local YYYY-MM-DDTHH:MM computed from current date/time, duration_minutes = integer minutes (default 60).
            - "note_share": target = note title, message = note body to share.
            - "open_app": target = exact app name installed on the phone (e.g. "calculator", "camera", "settings", "maps", "spotify", "telegram", "chrome", "gmail", "whatsapp", "youtube").
            - If no device action is needed, return "steps": [].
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
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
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
            .header("x-goog-api-key", apiKey)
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
                val thought = obj.optString("thought").trim()
                val replyText = obj.optString("reply").ifBlank { cleaned }

                val stepsList = mutableListOf<AgentActionStep>()
                val stepsArr = obj.optJSONArray("steps")
                if (stepsArr != null) {
                    for (i in 0 until stepsArr.length()) {
                        val s = stepsArr.optJSONObject(i) ?: continue
                        val act = ActionType.fromId(s.optString("action"))
                        if (act != ActionType.NONE) {
                            stepsList.add(
                                AgentActionStep(
                                    actionType = act,
                                    target = s.optString("target"),
                                    messageBody = s.optString("message"),
                                    memoryTitle = s.optString("memory_title"),
                                    memoryCategory = MemoryCategory.fromId(s.optString("memory_category")),
                                    startTimeIso = s.optString("start_time_iso").trim(),
                                    durationMinutes = s.optInt("duration_minutes", 60).coerceIn(5, 1440)
                                )
                            )
                        }
                    }
                }

                // Backward compatibility if a model returns legacy top-level "action"
                val legacyAction = ActionType.fromId(obj.optString("action"))
                if (stepsList.isEmpty() && legacyAction != ActionType.NONE) {
                    stepsList.add(
                        AgentActionStep(
                            actionType = legacyAction,
                            target = obj.optString("target"),
                            messageBody = obj.optString("message"),
                            memoryTitle = obj.optString("memory_title"),
                            memoryCategory = MemoryCategory.fromId(obj.optString("memory_category")),
                            startTimeIso = obj.optString("start_time_iso").trim(),
                            durationMinutes = obj.optInt("duration_minutes", 60).coerceIn(5, 1440)
                        )
                    )
                }

                val firstStep = stepsList.firstOrNull()
                ParsedAssistantReply(
                    spokenReply = replyText,
                    actionType = firstStep?.actionType ?: ActionType.NONE,
                    target = firstStep?.target.orEmpty(),
                    messageBody = firstStep?.messageBody.orEmpty(),
                    memoryTitle = firstStep?.memoryTitle.orEmpty(),
                    memoryCategory = firstStep?.memoryCategory ?: MemoryCategory.NOTE,
                    steps = stepsList,
                    thought = thought
                )
            }.getOrNull()
            if (parsed != null) return parsed
        }

        return ParsedAssistantReply(spokenReply = cleaned.ifBlank { "Done." })
    }

    companion object {
        private const val COOLDOWN_DURATION_MS = 90_000L
        private const val DEPRECATED_COOLDOWN_MS = 24 * 60 * 60 * 1000L
        private const val CATALOG_CACHE_TTL_MS = 6 * 60 * 60 * 1000L
        private val VERSION_REGEX = Regex("""(\d+)(?:\.(\d+))?""")
        private val SUGGESTED_MODEL_REGEX = Regex("""use\s+(?:models/)?([a-zA-Z0-9._-]+)""", RegexOption.IGNORE_CASE)

        private val cooldownUntilMap = ConcurrentHashMap<String, Long>()
        private val catalogCache = ConcurrentHashMap<String, CachedCatalog>()

        private fun key(provider: AiProvider, model: String) = "${provider.id}:$model"

        fun isInCooldown(provider: AiProvider, model: String, now: Long = System.currentTimeMillis()): Boolean {
            val expiry = cooldownUntilMap[key(provider, model)] ?: return false
            if (now >= expiry) {
                cooldownUntilMap.remove(key(provider, model))
                return false
            }
            return true
        }

        fun markCooldown(provider: AiProvider, model: String, durationMs: Long = COOLDOWN_DURATION_MS) {
            cooldownUntilMap[key(provider, model)] = System.currentTimeMillis() + durationMs
        }

        fun clearModelCooldown(provider: AiProvider, model: String) {
            cooldownUntilMap.remove(key(provider, model))
        }

        fun clearAllCooldowns() {
            cooldownUntilMap.clear()
            catalogCache.clear()
        }

        fun activeCooldownCount(): Int {
            val now = System.currentTimeMillis()
            cooldownUntilMap.entries.removeIf { now >= it.value }
            return cooldownUntilMap.size
        }
    }
}
