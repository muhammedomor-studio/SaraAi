package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Build
import android.util.Base64
import com.example.data.AiProvider
import com.example.data.ApiVoiceCatalog
import com.example.data.AppLanguage
import com.example.data.ProviderKeyState
import com.example.data.VoiceProviderMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Real-time API neural TTS synthesizer supporting live-discovered Gemini TTS models
 * (24kHz PCM via AudioTrack with real-time RMS orb animation) and OpenAI TTS
 * (gpt-4o-mini-tts / tts-1 MP3 via MediaPlayer).
 */
class ApiVoiceSynthesizer(
    private val context: Context,
    baseHttpClient: OkHttpClient = OkHttpClient()
) {

    private val client = baseHttpClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val generation = AtomicInteger(0)
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    @Volatile
    private var activeMediaPlayer: MediaPlayer? = null

    fun stop() {
        cancelled.set(true)
        generation.incrementAndGet()
        runCatching {
            activeAudioTrack?.pause()
            activeAudioTrack?.flush()
            activeAudioTrack?.stop()
            activeAudioTrack?.release()
        }
        activeAudioTrack = null
        runCatching {
            activeMediaPlayer?.stop()
            activeMediaPlayer?.release()
        }
        activeMediaPlayer = null
    }

    /**
     * Synthesizes and plays speech via the selected API voice engine.
     * Returns Result.success(label) if API audio finished cleanly, or Result.failure on error/cancel.
     */
    suspend fun synthesizeAndPlay(
        text: String,
        language: AppLanguage,
        voiceMode: VoiceProviderMode,
        voiceName: String,
        stylePrompt: String,
        speechRate: Float,
        configs: Map<AiProvider, ProviderKeyState>,
        onSynthesizing: (Boolean) -> Unit,
        onPlayingStart: () -> Unit,
        onAudioLevel: (Float) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        stop()
        val myGen = generation.incrementAndGet()
        cancelled.set(false)

        val candidates = resolveVoiceProviders(voiceMode, configs)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("No API key configured for Gemini or OpenAI voice synthesis.")
            )
        }

        val cleanedText = cleanTextForSpeech(text)
        if (cleanedText.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Empty text."))
        }

        onSynthesizing(true)
        var lastError: Throwable? = null

        try {
            for ((provider, apiKey) in candidates) {
                if (myGen != generation.get() || cancelled.get()) {
                    return@withContext Result.failure(CancellationMarker())
                }
                val resolvedVoice = resolveVoiceForProvider(provider, voiceName)
                val attempt = when (provider) {
                    AiProvider.GEMINI -> synthesizeAndPlayGemini(
                        apiKey = apiKey,
                        text = cleanedText,
                        language = language,
                        voiceName = resolvedVoice,
                        stylePrompt = stylePrompt,
                        speechRate = speechRate,
                        myGen = myGen,
                        onSynthesizingDone = { onSynthesizing(false) },
                        onPlayingStart = onPlayingStart,
                        onAudioLevel = onAudioLevel
                    )
                    AiProvider.OPENAI -> synthesizeAndPlayOpenAi(
                        apiKey = apiKey,
                        text = cleanedText,
                        language = language,
                        voiceName = resolvedVoice,
                        stylePrompt = stylePrompt,
                        speechRate = speechRate,
                        myGen = myGen,
                        onSynthesizingDone = { onSynthesizing(false) },
                        onPlayingStart = onPlayingStart,
                        onAudioLevel = onAudioLevel
                    )
                    AiProvider.CLAUDE -> Result.failure(IllegalStateException("Claude does not provide TTS."))
                }

                if (attempt.isSuccess) {
                    return@withContext attempt
                } else {
                    val err = attempt.exceptionOrNull()
                    if (err is CancellationMarker) return@withContext Result.failure(err)
                    lastError = err
                }
            }
        } finally {
            onSynthesizing(false)
            onAudioLevel(0f)
        }

        Result.failure(lastError ?: IllegalStateException("API voice synthesis failed."))
    }

    private fun resolveVoiceProviders(
        mode: VoiceProviderMode,
        configs: Map<AiProvider, ProviderKeyState>
    ): List<Pair<AiProvider, String>> {
        val geminiKey = configs[AiProvider.GEMINI]?.apiKey?.trim().orEmpty()
        val openAiKey = configs[AiProvider.OPENAI]?.apiKey?.trim().orEmpty()
        return buildList {
            when (mode) {
                VoiceProviderMode.GEMINI_TTS -> {
                    if (geminiKey.isNotBlank()) add(AiProvider.GEMINI to geminiKey)
                    if (openAiKey.isNotBlank()) add(AiProvider.OPENAI to openAiKey)
                }
                VoiceProviderMode.OPENAI_TTS -> {
                    if (openAiKey.isNotBlank()) add(AiProvider.OPENAI to openAiKey)
                    if (geminiKey.isNotBlank()) add(AiProvider.GEMINI to geminiKey)
                }
                VoiceProviderMode.AUTO_API -> {
                    if (geminiKey.isNotBlank()) add(AiProvider.GEMINI to geminiKey)
                    if (openAiKey.isNotBlank()) add(AiProvider.OPENAI to openAiKey)
                }
                VoiceProviderMode.DEVICE_TTS -> Unit
            }
        }
    }

    private fun resolveVoiceForProvider(provider: AiProvider, requested: String): String {
        val trimmed = requested.trim()
        return when (provider) {
            AiProvider.GEMINI -> {
                val match = ApiVoiceCatalog.geminiVoices.firstOrNull {
                    it.id.equals(trimmed, ignoreCase = true)
                }
                when {
                    match != null -> match.id
                    trimmed.isNotBlank() && ApiVoiceCatalog.openAiVoices.none {
                        it.id.equals(trimmed, ignoreCase = true)
                    } -> trimmed
                    else -> "Aoede"
                }
            }
            AiProvider.OPENAI -> {
                val match = ApiVoiceCatalog.openAiVoices.firstOrNull {
                    it.id.equals(trimmed, ignoreCase = true)
                }
                match?.id ?: "nova"
            }
            AiProvider.CLAUDE -> trimmed
        }
    }

    private fun discoverGeminiTtsModels(apiKey: String): List<String> {
        val cacheKey = "gemini_tts:${apiKey.hashCode()}"
        val now = System.currentTimeMillis()
        cachedTtsModels[cacheKey]?.let { entry ->
            if (now - entry.fetchedAt < TTS_CACHE_TTL_MS && entry.models.isNotEmpty()) {
                return entry.models
            }
        }
        val fallback = listOf(
            "gemini-2.5-flash-preview-tts",
            "gemini-2.5-pro-preview-tts"
        )
        val discovered = runCatching {
            val req = Request.Builder()
                .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=200")
                .header("x-goog-api-key", apiKey)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList<String>()
                val raw = resp.body?.string().orEmpty()
                val arr = JSONObject(raw).optJSONArray("models") ?: return@runCatching emptyList<String>()
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").removePrefix("models/").trim()
                    val lower = name.lowercase()
                    if (lower.contains("tts") && lower.startsWith("gemini")) {
                        val methods = obj.optJSONArray("supportedGenerationMethods")
                        var ok = false
                        if (methods != null) {
                            for (m in 0 until methods.length()) {
                                if (methods.optString(m) == "generateContent") {
                                    ok = true
                                    break
                                }
                            }
                        }
                        if (ok) list.add(name)
                    }
                }
                // Prefer faster flash TTS models first, newer versions first
                list.sortedByDescending { m ->
                    val lower = m.lowercase()
                    val ver = Regex("""(\d+)(?:\.(\d+))?""").find(lower)
                    val score = (ver?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 2.0) * 100 +
                        (ver?.groupValues?.getOrNull(2)?.toDoubleOrNull() ?: 0.0) * 10
                    score + if (lower.contains("flash")) 50 else 10
                }
            }
        }.getOrDefault(emptyList())

        val merged = (discovered + fallback).distinct()
        cachedTtsModels[cacheKey] = CachedModels(merged, now)
        return merged
    }

    private fun synthesizeAndPlayGemini(
        apiKey: String,
        text: String,
        language: AppLanguage,
        voiceName: String,
        stylePrompt: String,
        speechRate: Float,
        myGen: Int,
        onSynthesizingDone: () -> Unit,
        onPlayingStart: () -> Unit,
        onAudioLevel: (Float) -> Unit
    ): Result<String> {
        val models = discoverGeminiTtsModels(apiKey)
        val promptPrefix = buildString {
            val defaultTone = if (language == AppLanguage.BENGALI) {
                "Read aloud naturally and warmly in Bengali with clear pronunciation:"
            } else {
                "Read aloud warmly, naturally, and concisely:"
            }
            if (stylePrompt.isNotBlank()) {
                append("Speak in this style: ${stylePrompt.trim()}. ")
            } else {
                append("$defaultTone ")
            }
        }

        val bodyJson = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", "$promptPrefix$text"))
                    )
                )
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put(
                        "speechConfig",
                        JSONObject().put(
                            "voiceConfig",
                            JSONObject().put(
                                "prebuiltVoiceConfig",
                                JSONObject().put("voiceName", voiceName)
                            )
                        )
                    )
            )
        }

        var lastError: Throwable? = null
        for (model in models.take(4)) {
            if (myGen != generation.get() || cancelled.get()) {
                return Result.failure(CancellationMarker())
            }
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(bodyJson.toString().toRequestBody(jsonMediaType))
                .build()

            val audioPayload = runCatching {
                client.newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val msg = runCatching {
                            JSONObject(raw).optJSONObject("error")?.optString("message")
                        }.getOrNull().orEmpty()
                        error(msg.ifBlank { "Gemini TTS HTTP ${response.code}" })
                    }
                    extractGeminiAudio(raw) ?: error("No audio returned by $model")
                }
            }

            if (audioPayload.isSuccess) {
                if (myGen != generation.get() || cancelled.get()) {
                    return Result.failure(CancellationMarker())
                }
                val (pcmBytes, sampleRate) = audioPayload.getOrThrow()
                onSynthesizingDone()
                onPlayingStart()
                playPcmWithLevel(pcmBytes, sampleRate, speechRate, myGen, onAudioLevel)
                return if (myGen == generation.get() && !cancelled.get()) {
                    Result.success("Gemini · $voiceName")
                } else {
                    Result.failure(CancellationMarker())
                }
            } else {
                lastError = audioPayload.exceptionOrNull()
            }
        }
        return Result.failure(lastError ?: IllegalStateException("Gemini TTS unavailable."))
    }

    private fun extractGeminiAudio(rawJson: String): Pair<ByteArray, Int>? {
        val root = JSONObject(rawJson)
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts") ?: return null

        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
            if (inlineData != null) {
                val b64 = inlineData.optString("data")
                val mime = inlineData.optString("mimeType").ifBlank { inlineData.optString("mime_type") }
                if (b64.isNotBlank()) {
                    val sampleRate = Regex("""rate=(\d+)""").find(mime)
                        ?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 24000
                    return Base64.decode(b64, Base64.DEFAULT) to sampleRate
                }
            }
        }
        return null
    }

    private fun playPcmWithLevel(
        pcmBytes: ByteArray,
        sampleRate: Int,
        speechRate: Float,
        myGen: Int,
        onAudioLevel: (Float) -> Unit
    ) {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        activeAudioTrack = track
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val clampedSpeed = speechRate.coerceIn(0.75f, 1.45f)
                track.playbackParams = PlaybackParams().setSpeed(clampedSpeed)
            }
            track.play()
            val chunkSize = 2400
            var offset = 0
            while (offset < pcmBytes.size && myGen == generation.get() && !cancelled.get()) {
                val len = minOf(chunkSize, pcmBytes.size - offset)
                val written = track.write(pcmBytes, offset, len)
                if (written <= 0) break
                val rms = computePcm16Rms(pcmBytes, offset, len)
                onAudioLevel(rms)
                offset += len
            }
            // Wait accurately for the final buffered PCM frames to drain at the active speed
            if (myGen == generation.get() && !cancelled.get()) {
                val safeSpeed = speechRate.coerceIn(0.75f, 1.45f)
                val drainMs = ((minBuf.toDouble() / (sampleRate * 2.0)) * 1000.0 / safeSpeed)
                    .toLong()
                    .coerceIn(180L, 650L)
                val stepMs = 40L
                var waited = 0L
                while (waited < drainMs && myGen == generation.get() && !cancelled.get()) {
                    Thread.sleep(stepMs)
                    waited += stepMs
                }
            }
        }
        runCatching {
            track.stop()
            track.release()
        }
        if (activeAudioTrack === track) activeAudioTrack = null
        onAudioLevel(0f)
    }

    private fun computePcm16Rms(bytes: ByteArray, offset: Int, len: Int): Float {
        var sumSq = 0.0
        var count = 0
        var i = offset
        while (i + 1 < offset + len) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort() / 32768.0
            sumSq += sample * sample
            count++
            i += 2
        }
        if (count == 0) return 0f
        val rms = sqrt(sumSq / count).toFloat()
        return (rms * 4.2f).coerceIn(0f, 1f)
    }

    private suspend fun synthesizeAndPlayOpenAi(
        apiKey: String,
        text: String,
        language: AppLanguage,
        voiceName: String,
        stylePrompt: String,
        speechRate: Float,
        myGen: Int,
        onSynthesizingDone: () -> Unit,
        onPlayingStart: () -> Unit,
        onAudioLevel: (Float) -> Unit
    ): Result<String> {
        val attempts = listOf("gpt-4o-mini-tts" to true, "tts-1" to false)
        var lastError: Throwable? = null

        for ((model, supportsInstructions) in attempts) {
            if (myGen != generation.get() || cancelled.get()) {
                return Result.failure(CancellationMarker())
            }
            val payload = JSONObject().apply {
                put("model", model)
                put("voice", voiceName)
                put("input", text)
                put("response_format", "mp3")
                put("speed", speechRate.coerceIn(0.7f, 1.5f).toDouble())
                if (supportsInstructions) {
                    val instr = stylePrompt.trim().ifBlank {
                        if (language == AppLanguage.BENGALI) {
                            "Speak warmly, naturally, and clearly in Bengali."
                        } else {
                            "Speak warmly, naturally, and concisely like a smart assistant."
                        }
                    }
                    put("instructions", instr)
                }
            }

            val req = Request.Builder()
                .url("https://api.openai.com/v1/audio/speech")
                .header("Authorization", "Bearer $apiKey")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            val mp3Result = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val err = resp.body?.string().orEmpty()
                        val msg = runCatching {
                            JSONObject(err).optJSONObject("error")?.optString("message")
                        }.getOrNull().orEmpty()
                        error(msg.ifBlank { "OpenAI TTS HTTP ${resp.code}" })
                    }
                    resp.body?.bytes() ?: error("Empty audio response")
                }
            }

            if (mp3Result.isSuccess) {
                if (myGen != generation.get() || cancelled.get()) {
                    return Result.failure(CancellationMarker())
                }
                val outFile = File(context.cacheDir, "sara_tts_reply.mp3")
                outFile.writeBytes(mp3Result.getOrThrow())
                onSynthesizingDone()
                onPlayingStart()
                playMp3File(outFile, speechRate, myGen, onAudioLevel)
                return if (myGen == generation.get() && !cancelled.get()) {
                    Result.success("OpenAI · $voiceName")
                } else {
                    Result.failure(CancellationMarker())
                }
            } else {
                lastError = mp3Result.exceptionOrNull()
            }
        }
        return Result.failure(lastError ?: IllegalStateException("OpenAI TTS unavailable."))
    }

    private suspend fun playMp3File(
        file: File,
        speechRate: Float,
        myGen: Int,
        onAudioLevel: (Float) -> Unit
    ) {
        val player = MediaPlayer()
        activeMediaPlayer = player
        val finished = AtomicBoolean(false)
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.prepare()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching {
                    player.playbackParams = player.playbackParams.setSpeed(speechRate.coerceIn(0.75f, 1.45f))
                }
            }
            player.setOnCompletionListener { finished.set(true) }
            player.setOnErrorListener { _, _, _ ->
                finished.set(true)
                true
            }
            player.start()
            var tick = 0
            while (!finished.get() && myGen == generation.get() && !cancelled.get()) {
                val wave = 0.35f + 0.45f * abs(kotlin.math.sin(tick * 0.55)).toFloat()
                onAudioLevel(wave)
                tick++
                delay(75L)
            }
        } finally {
            runCatching {
                player.stop()
                player.release()
            }
            if (activeMediaPlayer === player) activeMediaPlayer = null
            onAudioLevel(0f)
        }
    }

    private fun cleanTextForSpeech(raw: String): String = raw
        .replace(Regex("""[*_`#~]"""), "")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(1200)

    class CancellationMarker : Exception("Speech cancelled")

    private data class CachedModels(val models: List<String>, val fetchedAt: Long)

    companion object {
        private const val TTS_CACHE_TTL_MS = 6 * 60 * 60 * 1000L
        private val cachedTtsModels = ConcurrentHashMap<String, CachedModels>()
    }
}
