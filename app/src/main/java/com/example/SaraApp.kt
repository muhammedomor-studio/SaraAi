package com.example

import android.app.Application
import com.example.data.EncryptedKeyVault
import com.example.data.SaraPreferencesRepository
import com.example.data.SaraRepository
import com.example.data.db.SaraDatabase

class SaraApp : Application() {

    lateinit var repository: SaraRepository
        private set

    override fun onCreate() {
        super.onCreate()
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
    }
}
