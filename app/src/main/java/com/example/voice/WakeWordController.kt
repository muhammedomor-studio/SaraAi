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

    private var consecutiveErrors = 0

    // Multi-word wake phrases only to prevent false triggers during normal conversation
    private val wakePhrases = listOf(
        "hey orion",
        "hi orion",
        "hello orion",
        "ok orion",
        "okay orion",
        "হেই অরিয়ন",
        "ওকে অরিয়ন",
        "হ্যালো অরিয়ন",
        "হেই ওরিয়ন",
        "ওকে ওরিয়ন",
        "শোনো অরিয়ন"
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
        consecutiveErrors = 0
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
        consecutiveErrors = 0
        scheduleRestart(delayMs = 900L)
    }

    fun stop() {
        enabled = false
        paused = false
        consecutiveErrors = 0
        mainHandler.removeCallbacks(restartRunnable)
        destroyRecognizer()
    }

    private fun scheduleRestart(delayMs: Long = 1100L) {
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
                override fun onReadyForSpeech(params: Bundle?) {
                    consecutiveErrors = 0
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    consecutiveErrors = (consecutiveErrors + 1).coerceAtMost(6)
                    val backoff = when (error) {
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 2500L
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                            enabled = false
                            return
                        }
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 1200L
                        else -> (1400L * consecutiveErrors).coerceAtMost(8000L)
                    }
                    scheduleRestart(backoff)
                }

                override fun onResults(results: Bundle?) {
                    consecutiveErrors = 0
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (!checkAndTrigger(text)) {
                        scheduleRestart(800L)
                    }
                }

                // Wait for final onResults() so trailing commands are never cut off mid-sentence
                override fun onPartialResults(partialResults: Bundle?) {}

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLanguage.localeTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            }
            sr.startListening(intent)
        }.onFailure {
            scheduleRestart(2500L)
        }
    }

    private fun checkAndTrigger(transcript: String): Boolean {
        if (transcript.isBlank()) return false
        val lower = transcript.lowercase()
        val matched = wakePhrases.firstOrNull { phrase ->
            val idx = lower.indexOf(phrase)
            if (idx < 0) return@firstOrNull false
            val beforeOk = idx == 0 || !lower[idx - 1].isLetterOrDigit()
            val afterIdx = idx + phrase.length
            val afterOk = afterIdx >= lower.length || !lower[afterIdx].isLetterOrDigit()
            beforeOk && afterOk
        } ?: return false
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
