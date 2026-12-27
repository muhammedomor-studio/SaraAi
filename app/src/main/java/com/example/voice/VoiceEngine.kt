package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.data.AiProvider
import com.example.data.AppLanguage
import com.example.data.ProviderKeyState
import com.example.data.VoiceProviderMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.UUID

class VoiceEngine(
    private val context: Context,
    httpClient: OkHttpClient = OkHttpClient()
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val apiSynthesizer = ApiVoiceSynthesizer(context.applicationContext, httpClient)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var activeFocusRequest: AudioFocusRequest? = null
    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { }

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingDeviceSpeech: Triple<String, AppLanguage, (() -> Unit)?>? = null
    private var currentSpeechRate = 1.0f
    private var activeSpeakJob: Job? = null
    private var deviceDoneCallback: (() -> Unit)? = null

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _isSynthesizing = MutableStateFlow(false)
    val isSynthesizing: StateFlow<Boolean> = _isSynthesizing.asStateFlow()

    private val _lastVoiceLabel = MutableStateFlow("")
    val lastVoiceLabel: StateFlow<String> = _lastVoiceLabel.asStateFlow()

    private val _partialTranscript = MutableStateFlow("")
    val partialTranscript: StateFlow<String> = _partialTranscript.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.setSpeechRate(currentSpeechRate)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _isSpeaking.value = true
                    }

                    override fun onDone(utteranceId: String?) {
                        mainHandler.post {
                            _isSpeaking.value = false
                            _audioLevel.value = 0f
                            abandonAudioFocus()
                            val cb = deviceDoneCallback
                            deviceDoneCallback = null
                            cb?.invoke()
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        mainHandler.post {
                            _isSpeaking.value = false
                            _audioLevel.value = 0f
                            abandonAudioFocus()
                            deviceDoneCallback = null
                        }
                    }
                })
                pendingDeviceSpeech?.let { (text, lang, onDone) ->
                    pendingDeviceSpeech = null
                    speakDeviceTts(text, lang, currentSpeechRate, onDone)
                }
            }
        }
    }

    fun pulseHaptic(enabled: Boolean, strong: Boolean = false) {
        if (!enabled) return
        runCatching {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(VibratorManager::class.java)
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(
                        VibrationEffect.createOneShot(
                            if (strong) 45L else 22L,
                            if (strong) 180 else 95
                        )
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(if (strong) 45L else 22L)
                }
            }
        }
    }

    fun startListening(
        language: AppLanguage,
        fastTurnTaking: Boolean = false,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        stopSpeaking()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError(
                if (language == AppLanguage.BENGALI) {
                    "এই ডিভাইসে ভয়েস রেকগনিশন পাওয়া যায়নি।"
                } else {
                    "Speech recognition is not available on this device."
                }
            )
            return
        }

        stopListening()
        requestAudioFocus(duckOnly = false)
        _partialTranscript.value = ""
        _audioLevel.value = 0f

        val recognizer = SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                _isListening.value = true
            }

            override fun onBeginningOfSpeech() {}

            override fun onRmsChanged(rmsdB: Float) {
                val normalized = ((rmsdB + 2f) / 14f).coerceIn(0f, 1f)
                _audioLevel.value = normalized
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                _isListening.value = false
                _audioLevel.value = 0f
            }

            override fun onError(error: Int) {
                _isListening.value = false
                _audioLevel.value = 0f
                abandonAudioFocus()
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH ->
                        if (language == AppLanguage.BENGALI) "কথা স্পষ্ট বোঝা যায়নি, আবার বলুন।"
                        else "Didn't catch that. Please try again."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                        if (language == AppLanguage.BENGALI) "কোনো কথা শোনা যায়নি।"
                        else "No speech detected."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                        if (language == AppLanguage.BENGALI) "মাইক্রোফোন পারমিশন প্রয়োজন।"
                        else "Microphone permission is required."
                    else ->
                        if (language == AppLanguage.BENGALI) "ভয়েস সার্ভিস সমস্যা ($error)"
                        else "Voice recognition error ($error)"
                }
                onError(msg)
            }

            override fun onResults(results: Bundle?) {
                _isListening.value = false
                _audioLevel.value = 0f
                abandonAudioFocus()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val transcript = matches?.firstOrNull()?.trim().orEmpty()
                _partialTranscript.value = ""
                if (transcript.isNotBlank()) {
                    onResult(transcript)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                _partialTranscript.value = matches?.firstOrNull().orEmpty()
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.localeTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.localeTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            if (fastTurnTaking) {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1150L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 850L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 450L)
            }
        }
        _isListening.value = true
        recognizer.startListening(intent)
    }

    fun stopListening() {
        runCatching {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
        _isListening.value = false
        _audioLevel.value = 0f
        abandonAudioFocus()
    }

    /**
     * Speaks using real neural API voices (Gemini TTS / OpenAI TTS) when available,
     * with automatic fallback to local Android TTS so Sara always responds smoothly.
     */
    fun speak(
        text: String,
        language: AppLanguage,
        speechRate: Float,
        voiceMode: VoiceProviderMode = VoiceProviderMode.DEVICE_TTS,
        voiceName: String = "Aoede",
        stylePrompt: String = "",
        configs: Map<AiProvider, ProviderKeyState> = emptyMap(),
        onApiFallback: ((String) -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        if (text.isBlank()) {
            onComplete?.invoke()
            return
        }
        stopSpeaking()
        currentSpeechRate = speechRate.coerceIn(0.7f, 1.5f)

        val wantsApi = voiceMode != VoiceProviderMode.DEVICE_TTS &&
            (configs[AiProvider.GEMINI]?.isConfigured == true || configs[AiProvider.OPENAI]?.isConfigured == true)

        if (!wantsApi) {
            _lastVoiceLabel.value = "Device"
            speakDeviceTts(text, language, currentSpeechRate, onComplete)
            return
        }

        activeSpeakJob = scope.launch {
            requestAudioFocus(duckOnly = true)
            val result = apiSynthesizer.synthesizeAndPlay(
                text = text,
                language = language,
                voiceMode = voiceMode,
                voiceName = voiceName,
                stylePrompt = stylePrompt,
                speechRate = currentSpeechRate,
                configs = configs,
                onSynthesizing = { synth -> _isSynthesizing.value = synth },
                onPlayingStart = { _isSpeaking.value = true },
                onAudioLevel = { lvl -> _audioLevel.value = lvl }
            )
            _isSynthesizing.value = false
            _audioLevel.value = 0f

            result.onSuccess { label ->
                _isSpeaking.value = false
                abandonAudioFocus()
                _lastVoiceLabel.value = label
                onComplete?.invoke()
            }.onFailure { err ->
                if (err is ApiVoiceSynthesizer.CancellationMarker) {
                    _isSpeaking.value = false
                    abandonAudioFocus()
                    return@launch
                }
                _isSpeaking.value = false
                _lastVoiceLabel.value = "Device"
                onApiFallback?.invoke(err.message ?: "API voice unavailable")
                speakDeviceTts(text, language, currentSpeechRate, onComplete)
            }
        }
    }

    private fun speakDeviceTts(
        text: String,
        language: AppLanguage,
        speechRate: Float,
        onComplete: (() -> Unit)?
    ) {
        if (!ttsReady) {
            pendingDeviceSpeech = Triple(text, language, onComplete)
            return
        }
        requestAudioFocus(duckOnly = true)
        deviceDoneCallback = onComplete
        val locale = if (language == AppLanguage.BENGALI) Locale.forLanguageTag("bn-BD") else Locale.US
        tts?.language = locale
        tts?.setSpeechRate(speechRate)
        _isSpeaking.value = true
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, UUID.randomUUID().toString())
    }

    fun stopSpeaking() {
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        apiSynthesizer.stop()
        deviceDoneCallback = null
        pendingDeviceSpeech = null
        runCatching { tts?.stop() }
        _isSynthesizing.value = false
        _isSpeaking.value = false
        _audioLevel.value = 0f
        abandonAudioFocus()
    }

    private fun requestAudioFocus(duckOnly: Boolean) {
        val am = audioManager ?: return
        runCatching {
            val gainType = if (duckOnly) {
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            } else {
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(gainType)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                activeFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(focusChangeListener, AudioManager.STREAM_MUSIC, gainType)
            }
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                activeFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusChangeListener)
            }
        }
    }

    fun release() {
        stopListening()
        stopSpeaking()
        abandonAudioFocus()
        runCatching { tts?.shutdown() }
        tts = null
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()
    }
}
