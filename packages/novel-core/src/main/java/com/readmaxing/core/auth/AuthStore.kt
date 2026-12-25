package com.readmaxing.core.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.readmaxing.core.api.EdgeCredentialProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.readMaxingAuthDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "readmaxing_auth_prefs",
)

data class AiProviderConfig(
    val provider: String = AiProviderDefaults.DEFAULT_PROVIDER,
    val model: String = AiProviderDefaults.DEFAULT_MODEL,
    val temperature: Double = AiProviderDefaults.DEFAULT_TEMPERATURE,
)

object AiProviderDefaults {
    const val DEFAULT_PROVIDER = "gemini"
    const val DEFAULT_MODEL = "gemini-2.5-flash"
    const val DEFAULT_TEMPERATURE = 0.4

    // TODO(edge-ai): Fetch supported providers & models dynamically once Edge exposes a
    // providers/capabilities endpoint (parallel multi-provider Edge work).
    val PRESET_MODELS: Map<String, List<String>> = linkedMapOf(
        "gemini" to listOf(
            "gemini-2.5-flash",
            "gemini-2.5-pro",
            "gemini-2.0-flash",
        ),
        "cloudflare" to listOf(
            "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
            "@cf/meta/llama-3.1-8b-instruct-fast",
            "@cf/qwen/qwen2.5-72b-instruct",
        ),
    )

    fun defaultModelFor(provider: String): String =
        PRESET_MODELS[provider.trim().lowercase()]?.firstOrNull() ?: DEFAULT_MODEL
}

sealed interface AuthState {
    data object Unpaired : AuthState

    data class Paired(
        val serverUrl: String,
        val deviceName: String,
        val role: String,
        val tokenId: String,
    ) : AuthState
}

class AuthStore(
    private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher = AndroidKeystoreTokenCipher(),
) : EdgeCredentialProvider {

    constructor(
        context: Context,
        cipher: SecretCipher = AndroidKeystoreTokenCipher(),
    ) : this(context.applicationContext.readMaxingAuthDataStore, cipher)

    val authState: Flow<AuthState> = dataStore.data.map { prefs ->
        val url = prefs[KEY_SERVER_URL]
        val encryptedToken = prefs[KEY_ENCRYPTED_TOKEN]
        if (url.isNullOrBlank() || encryptedToken.isNullOrBlank()) {
            AuthState.Unpaired
        } else {
            val decrypted = runCatching { cipher.decrypt(encryptedToken) }.getOrNull()
            if (decrypted.isNullOrBlank()) {
                AuthState.Unpaired
            } else {
                AuthState.Paired(
                    serverUrl = url,
                    deviceName = prefs[KEY_DEVICE_NAME].orEmpty(),
                    role = prefs[KEY_ROLE].orEmpty(),
                    tokenId = prefs[KEY_TOKEN_ID].orEmpty(),
                )
            }
        }
    }

    val activeInstanceKey: Flow<String?> = dataStore.data.map { prefs ->
        prefs[KEY_ACTIVE_INSTANCE]?.takeIf { it.isNotBlank() }
    }

    val defaultAiConfig: Flow<AiProviderConfig> = dataStore.data.map { prefs ->
        val provider = prefs[KEY_AI_PROVIDER]?.trim()?.takeIf { it.isNotEmpty() }
            ?: AiProviderDefaults.DEFAULT_PROVIDER
        val model = prefs[KEY_AI_MODEL]?.trim()?.takeIf { it.isNotEmpty() }
            ?: AiProviderDefaults.defaultModelFor(provider)
        val temperature = (prefs[KEY_AI_TEMPERATURE] ?: AiProviderDefaults.DEFAULT_TEMPERATURE)
            .coerceIn(0.0, 2.0)
        AiProviderConfig(
            provider = provider,
            model = model,
            temperature = temperature,
        )
    }

    override suspend fun getBaseUrl(): String? =
        dataStore.data.first()[KEY_SERVER_URL]?.takeIf { it.isNotBlank() }

    override suspend fun getBearerToken(): String? {
        val encrypted = dataStore.data.first()[KEY_ENCRYPTED_TOKEN] ?: return null
        return cipher.decrypt(encrypted)
    }

    suspend fun saveCredentials(
        serverUrl: String,
        token: String,
        tokenId: String,
        deviceName: String,
        role: String,
    ) {
        val encrypted = cipher.encrypt(token)
        dataStore.edit { prefs ->
            prefs[KEY_SERVER_URL] = serverUrl.trim().trimEnd('/')
            prefs[KEY_ENCRYPTED_TOKEN] = encrypted
            prefs[KEY_TOKEN_ID] = tokenId
            prefs[KEY_DEVICE_NAME] = deviceName
            prefs[KEY_ROLE] = role
        }
    }

    suspend fun clearCredentials() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_SERVER_URL)
            prefs.remove(KEY_ENCRYPTED_TOKEN)
            prefs.remove(KEY_TOKEN_ID)
            prefs.remove(KEY_DEVICE_NAME)
            prefs.remove(KEY_ROLE)
            prefs.remove(KEY_ACTIVE_INSTANCE)
        }
    }

    suspend fun setActiveInstanceKey(instanceKey: String?) {
        dataStore.edit { prefs ->
            if (instanceKey.isNullOrBlank()) {
                prefs.remove(KEY_ACTIVE_INSTANCE)
            } else {
                prefs[KEY_ACTIVE_INSTANCE] = instanceKey
            }
        }
    }

    suspend fun setDefaultAiConfig(config: AiProviderConfig) {
        val cleanProvider = config.provider.trim().lowercase().ifEmpty { AiProviderDefaults.DEFAULT_PROVIDER }
        val cleanModel = config.model.trim().ifEmpty { AiProviderDefaults.defaultModelFor(cleanProvider) }
        val cleanTemp = config.temperature.coerceIn(0.0, 2.0)
        dataStore.edit { prefs ->
            prefs[KEY_AI_PROVIDER] = cleanProvider
            prefs[KEY_AI_MODEL] = cleanModel
            prefs[KEY_AI_TEMPERATURE] = cleanTemp
        }
    }

    companion object {
        private val KEY_SERVER_URL = stringPreferencesKey("server_url")
        private val KEY_ENCRYPTED_TOKEN = stringPreferencesKey("encrypted_token")
        private val KEY_TOKEN_ID = stringPreferencesKey("token_id")
        private val KEY_DEVICE_NAME = stringPreferencesKey("device_name")
        private val KEY_ROLE = stringPreferencesKey("role")
        private val KEY_ACTIVE_INSTANCE = stringPreferencesKey("active_instance_key")
        private val KEY_AI_PROVIDER = stringPreferencesKey("default_ai_provider")
        private val KEY_AI_MODEL = stringPreferencesKey("default_ai_model")
        private val KEY_AI_TEMPERATURE = doublePreferencesKey("default_ai_temperature")
    }
}
