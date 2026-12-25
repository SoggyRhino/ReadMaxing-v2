package com.readmaxing.android.ui.settings

import com.readmaxing.core.runCatchingCancellable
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

data class ProviderConfig(
    val id: String,
    val name: String,
    val models: List<String>,
    val defaultModel: String,
    val enabled: Boolean = true,
)

private val DefaultAiProviders = listOf(
    ProviderConfig(
        id = "gemini",
        name = "Gemini",
        models = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"),
        defaultModel = "gemini-2.5-flash",
    ),
    ProviderConfig(
        id = "workers-ai",
        name = "Workers AI",
        models = listOf(
            "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
            "@cf/meta/llama-3.1-8b-instruct",
            "@cf/qwen/qwen2.5-72b-instruct",
        ),
        defaultModel = "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
    ),
    ProviderConfig(
        id = "openai",
        name = "OpenAI",
        models = listOf("gpt-4o-mini", "gpt-4o"),
        defaultModel = "gpt-4o-mini",
    ),
    ProviderConfig(
        id = "anthropic",
        name = "Anthropic",
        models = listOf("claude-3-5-sonnet-latest", "claude-3-5-haiku-latest"),
        defaultModel = "claude-3-5-sonnet-latest",
    ),
)

private val DefaultTtsProviders = listOf(
    ProviderConfig(
        id = "kokoro",
        name = "Kokoro",
        models = listOf("kokoro-v1.0", "kokoro-v0.19"),
        defaultModel = "kokoro-v1.0",
    ),
    ProviderConfig(
        id = "piper",
        name = "Piper",
        models = listOf("en_US-lessac-medium", "en_US-amy-medium"),
        defaultModel = "en_US-lessac-medium",
    ),
    ProviderConfig(
        id = "openai-tts",
        name = "OpenAI TTS",
        models = listOf("gpt-4o-mini-tts", "tts-1", "tts-1-hd"),
        defaultModel = "gpt-4o-mini-tts",
    ),
)

data class SettingsUiState(
    val authState: AuthState = AuthState.Unpaired,
    val aiConfig: AiProviderConfig = AiProviderConfig(),
    val isTestingConnection: Boolean = false,
    val connectionResult: ConnectionTestResult? = null,
    val statusError: String? = null,
    val aiConfigSaved: Boolean = false,
    val isSigningOut: Boolean = false,
    val aiProviders: List<ProviderConfig> = DefaultAiProviders,
    val defaultAiProviderId: String = DefaultAiProviders.first().id,
    val ttsProviders: List<ProviderConfig> = DefaultTtsProviders,
    val defaultTtsProviderId: String = DefaultTtsProviders.first().id,
    val defaultTtsAudioFormat: String = "opus",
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
            runCatchingCancellable { library.setDefaultAiConfig(config) }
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
            runCatchingCancellable { library.testConnection() }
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
            runCatchingCancellable { library.signOut(clearLocalCache = clearLocalCache) }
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

    // AI provider management
    fun setDefaultAiProvider(providerId: String) {
        localState.update { it.copy(defaultAiProviderId = providerId) }
    }

    fun setDefaultAiModel(providerId: String, model: String) {
        localState.update { state ->
            state.copy(
                aiProviders = state.aiProviders.map { p ->
                    if (p.id == providerId) p.copy(defaultModel = model) else p
                },
            )
        }
    }

    fun toggleAiProviderEnabled(providerId: String, enabled: Boolean) {
        localState.update { state ->
            state.copy(
                aiProviders = state.aiProviders.map { p ->
                    if (p.id == providerId) p.copy(enabled = enabled) else p
                },
            )
        }
    }

    fun addAiProvider(name: String, initialModel: String) {
        val cleanName = name.trim()
        val cleanModel = initialModel.trim()
        if (cleanName.isEmpty() || cleanModel.isEmpty()) return
        val id = cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "custom-ai" }
        localState.update { state ->
            if (state.aiProviders.any { it.id == id }) return@update state
            state.copy(
                aiProviders = state.aiProviders + ProviderConfig(
                    id = id,
                    name = cleanName,
                    models = listOf(cleanModel),
                    defaultModel = cleanModel,
                ),
            )
        }
    }

    fun removeAiProvider(providerId: String) {
        localState.update { state ->
            if (state.aiProviders.size <= 1) return@update state
            val updated = state.aiProviders.filterNot { it.id == providerId }
            val nextDefault = if (state.defaultAiProviderId == providerId) {
                updated.first().id
            } else {
                state.defaultAiProviderId
            }
            state.copy(aiProviders = updated, defaultAiProviderId = nextDefault)
        }
    }

    fun addAiModel(providerId: String, model: String) {
        val cleanModel = model.trim()
        if (cleanModel.isEmpty()) return
        localState.update { state ->
            state.copy(
                aiProviders = state.aiProviders.map { p ->
                    if (p.id == providerId && cleanModel !in p.models) {
                        p.copy(models = p.models + cleanModel)
                    } else {
                        p
                    }
                },
            )
        }
    }

    fun removeAiModel(providerId: String, model: String) {
        localState.update { state ->
            state.copy(
                aiProviders = state.aiProviders.map { p ->
                    if (p.id == providerId && p.models.size > 1) {
                        val remaining = p.models.filterNot { it == model }
                        val nextDefault = if (p.defaultModel == model) remaining.first() else p.defaultModel
                        p.copy(models = remaining, defaultModel = nextDefault)
                    } else {
                        p
                    }
                },
            )
        }
    }

    // TTS provider management
    fun setDefaultTtsProvider(providerId: String) {
        localState.update { it.copy(defaultTtsProviderId = providerId) }
    }

    fun setDefaultTtsModel(providerId: String, model: String) {
        localState.update { state ->
            state.copy(
                ttsProviders = state.ttsProviders.map { p ->
                    if (p.id == providerId) p.copy(defaultModel = model) else p
                },
            )
        }
    }

    fun toggleTtsProviderEnabled(providerId: String, enabled: Boolean) {
        localState.update { state ->
            state.copy(
                ttsProviders = state.ttsProviders.map { p ->
                    if (p.id == providerId) p.copy(enabled = enabled) else p
                },
            )
        }
    }

    fun addTtsProvider(name: String, initialModel: String) {
        val cleanName = name.trim()
        val cleanModel = initialModel.trim()
        if (cleanName.isEmpty() || cleanModel.isEmpty()) return
        val id = cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "custom-tts" }
        localState.update { state ->
            if (state.ttsProviders.any { it.id == id }) return@update state
            state.copy(
                ttsProviders = state.ttsProviders + ProviderConfig(
                    id = id,
                    name = cleanName,
                    models = listOf(cleanModel),
                    defaultModel = cleanModel,
                ),
            )
        }
    }

    fun removeTtsProvider(providerId: String) {
        localState.update { state ->
            if (state.ttsProviders.size <= 1) return@update state
            val updated = state.ttsProviders.filterNot { it.id == providerId }
            val nextDefault = if (state.defaultTtsProviderId == providerId) {
                updated.first().id
            } else {
                state.defaultTtsProviderId
            }
            state.copy(ttsProviders = updated, defaultTtsProviderId = nextDefault)
        }
    }

    fun addTtsModel(providerId: String, model: String) {
        val cleanModel = model.trim()
        if (cleanModel.isEmpty()) return
        localState.update { state ->
            state.copy(
                ttsProviders = state.ttsProviders.map { p ->
                    if (p.id == providerId && cleanModel !in p.models) {
                        p.copy(models = p.models + cleanModel)
                    } else {
                        p
                    }
                },
            )
        }
    }

    fun removeTtsModel(providerId: String, model: String) {
        localState.update { state ->
            state.copy(
                ttsProviders = state.ttsProviders.map { p ->
                    if (p.id == providerId && p.models.size > 1) {
                        val remaining = p.models.filterNot { it == model }
                        val nextDefault = if (p.defaultModel == model) remaining.first() else p.defaultModel
                        p.copy(models = remaining, defaultModel = nextDefault)
                    } else {
                        p
                    }
                },
            )
        }
    }

    fun setDefaultTtsAudioFormat(format: String) {
        localState.update { it.copy(defaultTtsAudioFormat = format) }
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
