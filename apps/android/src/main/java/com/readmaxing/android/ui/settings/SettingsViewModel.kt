package com.readmaxing.android.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.readmaxing.core.ConnectionTestResult
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.auth.AuthState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsUiState(
    val authState: AuthState = AuthState.Unpaired,
    val aiConfig: AiProviderConfig = AiProviderConfig(),
    val isTestingConnection: Boolean = false,
    val connectionResult: ConnectionTestResult? = null,
    val statusError: String? = null,
    val aiConfigSaved: Boolean = false,
    val isSigningOut: Boolean = false,
)

class SettingsViewModel(
    private val library: ReadMaxingLibrary,
) : ViewModel() {

    private val localState = MutableStateFlow(SettingsUiState())

    val uiState: StateFlow<SettingsUiState> = combine(
        library.authState,
        library.defaultAiConfig,
        localState,
    ) { auth, aiConfig, local ->
        local.copy(authState = auth, aiConfig = aiConfig)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState(),
    )

    fun saveDefaultAiConfig(config: AiProviderConfig) {
        viewModelScope.launch {
            runCatching { library.setDefaultAiConfig(config) }
                .onSuccess {
                    localState.update { it.copy(aiConfigSaved = true, statusError = null) }
                }
                .onFailure { err ->
                    localState.update {
                        it.copy(
                            aiConfigSaved = false,
                            statusError = err.message ?: "Failed to save AI provider settings",
                        )
                    }
                }
        }
    }

    fun consumeAiConfigSaved() {
        localState.update { it.copy(aiConfigSaved = false) }
    }

    fun testConnection() {
        if (localState.value.isTestingConnection) return
        localState.update {
            it.copy(
                isTestingConnection = true,
                connectionResult = null,
                statusError = null,
            )
        }
        viewModelScope.launch {
            runCatching { library.testConnection() }
                .onSuccess { result ->
                    localState.update {
                        it.copy(isTestingConnection = false, connectionResult = result)
                    }
                }
                .onFailure { err ->
                    localState.update {
                        it.copy(
                            isTestingConnection = false,
                            statusError = err.message ?: "Connection check failed",
                        )
                    }
                }
        }
    }

    fun signOut(clearLocalCache: Boolean, onSignedOut: () -> Unit) {
        if (localState.value.isSigningOut) return
        localState.update { it.copy(isSigningOut = true, statusError = null) }
        viewModelScope.launch {
            runCatching { library.signOut(clearLocalCache = clearLocalCache) }
                .onSuccess {
                    localState.update { it.copy(isSigningOut = false) }
                    onSignedOut()
                }
                .onFailure { err ->
                    localState.update {
                        it.copy(
                            isSigningOut = false,
                            statusError = err.message ?: "Failed to sign out",
                        )
                    }
                }
        }
    }

    companion object {
        fun factory(library: ReadMaxingLibrary): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    SettingsViewModel(library) as T
            }
    }
}
