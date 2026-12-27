package com.example

import android.app.Application
import com.example.actions.ActionCoordinator
import com.example.actions.DeviceActionExecutor
import com.example.ai.MultiProviderAiClient
import com.example.data.EncryptedKeyVault
import com.example.data.SaraPreferencesRepository
import com.example.data.SaraRepository
import com.example.data.db.SaraDatabase
import com.example.voice.VoiceEngine
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class SaraApp : Application() {

    lateinit var httpClient: OkHttpClient
        private set

    lateinit var repository: SaraRepository
        private set

    lateinit var aiClient: MultiProviderAiClient
        private set

    lateinit var actionExecutor: DeviceActionExecutor
        private set

    lateinit var actionCoordinator: ActionCoordinator
        private set

    lateinit var voiceEngine: VoiceEngine
        private set

    override fun onCreate() {
        super.onCreate()
        httpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        val database = SaraDatabase.getInstance(this)
        val keyVault = EncryptedKeyVault(this)
        val prefsRepo = SaraPreferencesRepository(this)
        repository = SaraRepository(
            memoryDao = database.memoryDao(),
            messageDao = database.messageDao(),
            actionLogDao = database.actionLogDao(),
            keyVault = keyVault,
            preferencesRepo = prefsRepo
        )
        aiClient = MultiProviderAiClient(httpClient)
        actionExecutor = DeviceActionExecutor(this)
        actionCoordinator = ActionCoordinator(repository, actionExecutor)
        voiceEngine = VoiceEngine(this, httpClient)
    }
}

