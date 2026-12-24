package com.readmaxing.core.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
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
            AuthState.Paired(
                serverUrl = url,
                deviceName = prefs[KEY_DEVICE_NAME].orEmpty(),
                role = prefs[KEY_ROLE].orEmpty(),
                tokenId = prefs[KEY_TOKEN_ID].orEmpty(),
            )
        }
    }

    val activeInstanceKey: Flow<String?> = dataStore.data.map { prefs ->
        prefs[KEY_ACTIVE_INSTANCE]?.takeIf { it.isNotBlank() }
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

    companion object {
        private val KEY_SERVER_URL = stringPreferencesKey("server_url")
        private val KEY_ENCRYPTED_TOKEN = stringPreferencesKey("encrypted_token")
        private val KEY_TOKEN_ID = stringPreferencesKey("token_id")
        private val KEY_DEVICE_NAME = stringPreferencesKey("device_name")
        private val KEY_ROLE = stringPreferencesKey("role")
        private val KEY_ACTIVE_INSTANCE = stringPreferencesKey("active_instance_key")
    }
}
