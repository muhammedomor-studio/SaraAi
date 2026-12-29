package com.example.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import com.example.MainActivity

/**
 * Android Default Digital Assistant integration ported from Orion.
 * Allows users to select Orion as their system assistant (long-press power/home or swipe corner).
 */
class OrionAssistService : VoiceInteractionService()

class OrionAssistSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = OrionAssistSession(this)
}

class OrionAssistSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val launch = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_START_VOICE, true)
        }
        runCatching { context.startActivity(launch) }
        hide()
    }

    companion object {
        const val EXTRA_START_VOICE = "orion_start_voice"
    }
}

class OrionAssistRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        // Orion handles speech directly inside its Live / VoiceEngine pipeline.
        listener?.error(android.speech.SpeechRecognizer.ERROR_CLIENT)
    }

    override fun onCancel(listener: Callback?) = Unit
    override fun onStopListening(listener: Callback?) = Unit
}

class OrionAssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(OrionAssistSession.EXTRA_START_VOICE, true)
        }
        runCatching { startActivity(launch) }
        finish()
    }
}
