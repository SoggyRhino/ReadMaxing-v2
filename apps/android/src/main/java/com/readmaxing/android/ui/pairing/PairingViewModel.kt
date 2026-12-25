package com.readmaxing.android.ui.pairing

import com.readmaxing.core.runCatchingCancellable
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.readmaxing.core.ReadMaxingLibrary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PairingUiState(
    val serverUrl: String = "",
    val pairingCode: String = "",
    val deviceName: String = defaultDeviceName(),
    val isSubmitting: Boolean = false,
    val errorMessage: String? = null,
    val pairedSuccess: Boolean = false,
)

private fun defaultDeviceName(): String {
    val model = Build.MODEL?.trim().orEmpty()
    return model.ifEmpty { "Android Device" }
}

class PairingViewModel(
    private val library: ReadMaxingLibrary,
    initialUrl: String? = null,
    initialCode: String? = null,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        PairingUiState(
            serverUrl = initialUrl.orEmpty(),
            pairingCode = initialCode.orEmpty(),
        ),
    )
    val uiState: StateFlow<PairingUiState> = _uiState.asStateFlow()

    fun applyDeepLink(serverUrl: String, code: String) {
        _uiState.update {
            it.copy(
                serverUrl = serverUrl,
                pairingCode = code,
                errorMessage = null,
            )
        }
    }

    fun onServerUrlChanged(value: String) {
        _uiState.update { it.copy(serverUrl = value, errorMessage = null) }
    }

    fun onPairingCodeChanged(value: String) {
        _uiState.update { it.copy(pairingCode = value.uppercase(), errorMessage = null) }
    }

    fun onDeviceNameChanged(value: String) {
        _uiState.update { it.copy(deviceName = value, errorMessage = null) }
    }

    fun submit() {
        val state = _uiState.value
        if (state.isSubmitting) return

        _uiState.update { it.copy(isSubmitting = true, errorMessage = null) }
        viewModelScope.launch {
            runCatchingCancellable {
                library.redeemPairingCode(
                    serverUrl = state.serverUrl,
                    pairingCode = state.pairingCode,
                    deviceName = state.deviceName,
                )
                runCatchingCancellable { library.syncFromEdge() }
            }.onSuccess {
                _uiState.update { it.copy(isSubmitting = false, pairedSuccess = true) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSubmitting = false,
                        errorMessage = err.message ?: "Failed to redeem pairing code",
                    )
                }
            }
        }
    }

    companion object {
        fun factory(
            library: ReadMaxingLibrary,
            initialUrl: String? = null,
            initialCode: String? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                PairingViewModel(library, initialUrl, initialCode) as T
        }
    }
}
