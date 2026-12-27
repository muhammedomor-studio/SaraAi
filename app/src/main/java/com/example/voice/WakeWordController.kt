package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.example.data.AppLanguage

/**
 * Lightweight zero-dependency hands-free wake phrase listener ("Hey Sara" / "সারা").
 * Uses Android SpeechRecognizer with safe restart backoff and automatic pause during
 * active voice commands or TTS playback.
 */
class WakeWordController(
    private val context: Context,
    private val onWakeDetected: (trailingCommand: String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var enabled = false
    private var paused = false
    private var currentLanguage = AppLanguage.ENGLISH

    private val wakePhrases = listOf(
        "hey sara",
        "hi sara",
        "hello sara",
        "ok sara",
        "okay sara",
        "sara",
        "হেই সারা",
        "ওকে সারা",
        "হ্যালো সারা",
        "সারা"
    )

    private val restartRunnable = Runnable {
        if (enabled && !paused) {
            beginListenPass()
        }
    }

    fun start(language: AppLanguage) {
        currentLanguage = language
        enabled = true
        paused = false
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return
        mainHandler.removeCallbacks(restartRunnable)
        beginListenPass()
    }

    fun pause() {
        paused = true
        mainHandler.removeCallbacks(restartRunnable)
        destroyRecognizer()
    }

    fun resume(language: AppLanguage = currentLanguage) {
        currentLanguage = language
        if (!enabled) return
        paused = false
        scheduleRestart(delayMs = 700L)
    }

    fun stop() {
        enabled = false
        paused = false
        mainHandler.removeCallbacks(restartRunnable)
        destroyRecognizer()
    }

    private fun scheduleRestart(delayMs: Long = 850L) {
        mainHandler.removeCallbacks(restartRunnable)
        if (enabled && !paused) {
            mainHandler.postDelayed(restartRunnable, delayMs)
        }
    }

    private fun beginListenPass() {
        if (!enabled || paused) return
        destroyRecognizer()

        runCatching {
            val sr = SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    val backoff = when (error) {
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1800L
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                            enabled = false
                            return
                        }
                        else -> 950L
                    }
                    scheduleRestart(backoff)
                }

                override fun onResults(results: Bundle?) {
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (!checkAndTrigger(text)) {
                        scheduleRestart(600L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    checkAndTrigger(text)
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLanguage.localeTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            sr.startListening(intent)
        }.onFailure {
            scheduleRestart(2000L)
        }
    }

    private fun checkAndTrigger(transcript: String): Boolean {
        if (transcript.isBlank()) return false
        val lower = transcript.lowercase()
        val matched = wakePhrases.firstOrNull { lower.contains(it) } ?: return false
        val idx = lower.indexOf(matched)
        val trailing = transcript.substring(idx + matched.length)
            .trim()
            .trimStart(',', '.', '!', '?')
            .trim()

        pause()
        onWakeDetected(trailing)
        return true
    }

    private fun destroyRecognizer() {
        runCatching {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        }
        recognizer = null
    }
}
