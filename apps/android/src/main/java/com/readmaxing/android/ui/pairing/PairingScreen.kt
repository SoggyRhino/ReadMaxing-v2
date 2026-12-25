package com.readmaxing.android.ui.pairing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.theme.ReadMaxingTheme

@Composable
fun PairingRoute(
    viewModel: PairingViewModel,
    canNavigateBack: Boolean,
    onNavigateBack: () -> Unit,
    onPaired: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(state.pairedSuccess) {
        if (state.pairedSuccess) {
            onPaired()
        }
    }

    PairingScreen(
        state = state,
        canNavigateBack = canNavigateBack,
        onNavigateBack = onNavigateBack,
        onServerUrlChanged = viewModel::onServerUrlChanged,
        onPairingCodeChanged = viewModel::onPairingCodeChanged,
        onDeviceNameChanged = viewModel::onDeviceNameChanged,
        onSubmit = viewModel::submit,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingScreen(
    state: PairingUiState,
    canNavigateBack: Boolean,
    onNavigateBack: () -> Unit,
    onServerUrlChanged: (String) -> Unit,
    onPairingCodeChanged: (String) -> Unit,
    onDeviceNameChanged: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Pair Device") },
                navigationIcon = {
                    if (canNavigateBack) {
                        IconButton(onClick = onNavigateBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.PhonelinkLock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = "Connect to ReadMaxing",
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = "Enter your server URL and a one-time pairing code, or open a pairing QR link (readmaxing://pair).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val trimmedUrl = state.serverUrl.trim()
            val urlInvalid = trimmedUrl.isNotEmpty() &&
                !trimmedUrl.startsWith("https://", ignoreCase = true) &&
                !trimmedUrl.startsWith("http://", ignoreCase = true)
            val canSubmit = !state.isSubmitting &&
                state.serverUrl.isNotBlank() &&
                !urlInvalid &&
                state.pairingCode.isNotBlank() &&
                state.deviceName.isNotBlank()

            OutlinedTextField(
                value = state.serverUrl,
                onValueChange = onServerUrlChanged,
                label = { Text("Server URL") },
                placeholder = { Text("https://readmaxing.example.workers.dev") },
                singleLine = true,
                isError = urlInvalid,
                supportingText = if (urlInvalid) {
                    { Text("URL must start with https:// or http://") }
                } else {
                    null
                },
                enabled = !state.isSubmitting,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = state.pairingCode,
                onValueChange = onPairingCodeChanged,
                label = { Text("Pairing Code") },
                placeholder = { Text("ABCD-EFGH") },
                singleLine = true,
                enabled = !state.isSubmitting,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    imeAction = ImeAction.Next,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = state.deviceName,
                onValueChange = onDeviceNameChanged,
                label = { Text("Device Name") },
                singleLine = true,
                enabled = !state.isSubmitting,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                    onDone = { if (canSubmit) onSubmit() },
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            if (state.errorMessage != null) {
                Text(
                    text = state.errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Button(
                onClick = onSubmit,
                enabled = canSubmit,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("Pairing...")
                } else {
                    Text("Redeem & Pair Device")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "How to mint a pairing code",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "Run `just pair --role admin` on your computer. Codes expire after 5 minutes and issue a dedicated device token stored with Android Keystore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Preview(name = "Pairing Screen", showBackground = true)
@Composable
private fun PairingScreenPreview() {
    ReadMaxingTheme(dynamicColor = false) {
        PairingScreen(
            state = PairingUiState(
                serverUrl = "https://readmaxing.example.workers.dev",
                pairingCode = "ABCD-EFGH",
                deviceName = "Pixel 9",
            ),
            canNavigateBack = false,
            onNavigateBack = {},
            onServerUrlChanged = {},
            onPairingCodeChanged = {},
            onDeviceNameChanged = {},
            onSubmit = {},
        )
    }
}
