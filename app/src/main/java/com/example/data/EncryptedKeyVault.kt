package com.example.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed AES-GCM encrypted local vault for end-user BYOK AI provider keys.
 * Persists user's preferred model tier (Auto Free / Paid Pro / Custom) and caches the
 * latest auto-discovered model ID returned by the provider's live Models API.
 */
class EncryptedKeyVault(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private val _configs = MutableStateFlow(loadAllConfigs())
    val configs: StateFlow<Map<AiProvider, ProviderKeyState>> = _configs.asStateFlow()

    private fun getOrCreateMasterKey(): SecretKey {
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        if (plainText.isBlank()) return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val dataB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
            "$ivB64:$dataB64"
        }.getOrElse {
            runCatching { keyStore.deleteEntry(KEY_ALIAS) }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            "${Base64.encodeToString(iv, Base64.NO_WRAP)}:${Base64.encodeToString(encrypted, Base64.NO_WRAP)}"
        }
    }

    private fun decrypt(payload: String?): String {
        if (payload.isNullOrBlank()) return ""
        return runCatching {
            val parts = payload.split(":")
            if (parts.size != 2) return ""
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun loadAllConfigs(): Map<AiProvider, ProviderKeyState> {
        return AiProvider.entries.associateWith { provider ->
            val key = decrypt(prefs.getString(keyPrefName(provider), null))
            val customModel = prefs.getString(modelPrefName(provider), "").orEmpty()
            val tier = ModelTier.fromId(prefs.getString(tierPrefName(provider), ModelTier.AUTO_FREE.id))
            val detected = prefs.getString(detectedPrefName(provider), "").orEmpty()
            ProviderKeyState(
                provider = provider,
                apiKey = key,
                model = customModel,
                modelTier = tier,
                autoDetectedModel = detected
            )
        }
    }

    fun getConfig(provider: AiProvider): ProviderKeyState {
        return _configs.value[provider] ?: ProviderKeyState(provider = provider)
    }

    fun saveProviderConfig(
        provider: AiProvider,
        apiKey: String,
        modelTier: ModelTier,
        customModel: String
    ) {
        val trimmedKey = apiKey.trim()
        val trimmedCustom = customModel.trim()
        val editor = prefs.edit()
        if (trimmedKey.isBlank()) {
            editor.remove(keyPrefName(provider))
            editor.remove(detectedPrefName(provider))
        } else {
            editor.putString(keyPrefName(provider), encrypt(trimmedKey))
        }
        editor.putString(tierPrefName(provider), modelTier.id)
        editor.putString(modelPrefName(provider), trimmedCustom)
        editor.apply()

        val current = getConfig(provider)
        val updated = _configs.value.toMutableMap()
        updated[provider] = current.copy(
            apiKey = trimmedKey,
            modelTier = modelTier,
            model = trimmedCustom,
            autoDetectedModel = if (trimmedKey.isBlank()) "" else current.autoDetectedModel,
            liveModels = if (trimmedKey.isBlank()) emptyList() else current.liveModels,
            connectionStatus = ConnectionStatus.Idle
        )
        _configs.value = updated
    }

    fun updateDiscoveredModels(
        provider: AiProvider,
        models: List<String>,
        bestModel: String
    ) {
        if (bestModel.isNotBlank()) {
            prefs.edit().putString(detectedPrefName(provider), bestModel).apply()
        }
        val current = getConfig(provider)
        val updated = _configs.value.toMutableMap()
        updated[provider] = current.copy(
            liveModels = models,
            autoDetectedModel = bestModel.ifBlank { current.autoDetectedModel },
            isRefreshingModels = false
        )
        _configs.value = updated
    }

    fun setRefreshingModels(provider: AiProvider, refreshing: Boolean) {
        val current = getConfig(provider)
        val updated = _configs.value.toMutableMap()
        updated[provider] = current.copy(isRefreshingModels = refreshing)
        _configs.value = updated
    }

    fun clearProviderKey(provider: AiProvider) {
        prefs.edit()
            .remove(keyPrefName(provider))
            .remove(detectedPrefName(provider))
            .apply()
        val current = getConfig(provider)
        val updated = _configs.value.toMutableMap()
        updated[provider] = current.copy(
            apiKey = "",
            autoDetectedModel = "",
            liveModels = emptyList(),
            isRefreshingModels = false,
            connectionStatus = ConnectionStatus.Idle
        )
        _configs.value = updated
    }

    fun updateConnectionStatus(provider: AiProvider, status: ConnectionStatus) {
        val current = getConfig(provider)
        val updated = _configs.value.toMutableMap()
        updated[provider] = current.copy(connectionStatus = status)
        _configs.value = updated
    }

    private fun keyPrefName(provider: AiProvider) = "enc_key_${provider.id}"
    private fun modelPrefName(provider: AiProvider) = "model_${provider.id}"
    private fun tierPrefName(provider: AiProvider) = "tier_${provider.id}"
    private fun detectedPrefName(provider: AiProvider) = "detected_${provider.id}"

    companion object {
        private const val PREFS_NAME = "sara_encrypted_vault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "sara_byok_master_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
