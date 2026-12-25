package com.readmaxing.android.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.auth.AiProviderDefaults
import com.readmaxing.core.auth.AuthState
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToPairing: () -> Unit,
    onSignedOut: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SettingsScreen(
        state = state,
        onNavigateBack = onNavigateBack,
        onTestConnection = viewModel::testConnection,
        onRePair = onNavigateToPairing,
        onSaveAiConfig = viewModel::saveDefaultAiConfig,
        onConsumeAiConfigSaved = viewModel::consumeAiConfigSaved,
        onSignOut = { clearCache -> viewModel.signOut(clearCache, onSignedOut) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onNavigateBack: () -> Unit,
    onTestConnection: () -> Unit,
    onRePair: () -> Unit,
    onSaveAiConfig: (AiProviderConfig) -> Unit = {},
    onConsumeAiConfigSaved: () -> Unit = {},
    onSignOut: (clearLocalCache: Boolean) -> Unit,
) {
    var showSignOutDialog by remember { mutableStateOf(false) }
    var clearCacheOnSignOut by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    var providerInput by remember(state.aiConfig) { mutableStateOf(state.aiConfig.provider) }
    var modelInput by remember(state.aiConfig) { mutableStateOf(state.aiConfig.model) }
    var temperatureInput by remember(state.aiConfig) { mutableDoubleStateOf(state.aiConfig.temperature) }

    val aiDirty = providerInput.trim().lowercase() != state.aiConfig.provider ||
        modelInput.trim() != state.aiConfig.model ||
        kotlin.math.abs(temperatureInput - state.aiConfig.temperature) > 0.01

    LaunchedEffect(state.aiConfigSaved) {
        if (state.aiConfigSaved) {
            snackbarHostState.showSnackbar("Saved default AI provider")
            onConsumeAiConfigSaved()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Cloudflare Edge Connection",
                style = MaterialTheme.typography.titleMedium,
            )

            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                when (val auth = state.authState) {
                    is AuthState.Unpaired -> {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Not paired", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Pair this device with a Cloudflare Edge Worker to sync novels and pipelines.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(onClick = onRePair) {
                                Text("Pair Device")
                            }
                        }
                    }

                    is AuthState.Paired -> {
                        Column {
                            ListItem(
                                headlineContent = { Text(auth.serverUrl) },
                                supportingContent = { Text("Server URL") },
                                leadingContent = {
                                    Icon(Icons.Outlined.CloudDone, contentDescription = null)
                                },
                            )
                            HorizontalDivider()
                            ListItem(
                                headlineContent = { Text(auth.deviceName.ifBlank { "Android Device" }) },
                                supportingContent = { Text("Device · Role: ${auth.role}") },
                            )
                        }
                    }
                }
            }

            if (state.authState is AuthState.Paired) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FilledTonalButton(
                        onClick = onTestConnection,
                        enabled = !state.isTestingConnection,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (state.isTestingConnection) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text("Testing...")
                        } else {
                            Text("Test Connection")
                        }
                    }

                    OutlinedButton(
                        onClick = onRePair,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Re-pair")
                    }
                }

                state.connectionResult?.let { result ->
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Column {
                                Text(
                                    text = if (result.healthy) "Connected (${result.serviceName})" else "Service unhealthy",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "Authenticated as ${result.deviceName} (${result.role})",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                state.statusError?.let { error ->
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // Default AI Provider section for Novel Chat.
                // TODO(edge-ai): Populate provider & model options dynamically from Edge's
                // supported-providers endpoint once multi-provider discovery lands.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Default AI Provider",
                        style = MaterialTheme.typography.titleMedium,
                    )
                }

                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Used by Novel Chat via your Edge worker. Custom providers added on Edge can be entered directly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AiProviderDefaults.PRESET_MODELS.keys.forEach { preset ->
                                FilterChip(
                                    selected = providerInput.trim().equals(preset, ignoreCase = true),
                                    onClick = {
                                        providerInput = preset
                                        modelInput = AiProviderDefaults.defaultModelFor(preset)
                                    },
                                    label = { Text(preset) },
                                )
                            }
                        }

                        OutlinedTextField(
                            value = providerInput,
                            onValueChange = { providerInput = it },
                            label = { Text("Provider ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        val presetModels = AiProviderDefaults.PRESET_MODELS[providerInput.trim().lowercase()].orEmpty()
                        if (presetModels.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                presetModels.forEach { modelOption ->
                                    FilterChip(
                                        selected = modelInput.trim() == modelOption,
                                        onClick = { modelInput = modelOption },
                                        label = { Text(modelOption) },
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = modelInput,
                            onValueChange = { modelInput = it },
                            label = { Text("Default Model") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Temperature", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    text = String.format(Locale.US, "%.1f", temperatureInput),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = temperatureInput.toFloat(),
                                onValueChange = { raw ->
                                    temperatureInput = ((raw * 10f).roundToInt() / 10.0).coerceIn(0.0, 1.0)
                                },
                                valueRange = 0f..1f,
                                steps = 9,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                enabled = aiDirty && providerInput.isNotBlank() && modelInput.isNotBlank(),
                                onClick = {
                                    onSaveAiConfig(
                                        AiProviderConfig(
                                            provider = providerInput.trim().lowercase(),
                                            model = modelInput.trim(),
                                            temperature = temperatureInput,
                                        ),
                                    )
                                },
                            ) {
                                Text("Save AI Default")
                            }
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                OutlinedButton(
                    onClick = { showSignOutDialog = true },
                    enabled = !state.isSigningOut,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Logout,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("Sign Out")
                }
            }
        }
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            title = { Text("Sign out of this device?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Your encrypted device token will be removed from this device.")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = clearCacheOnSignOut,
                            onCheckedChange = { clearCacheOnSignOut = it },
                        )
                        Text(
                            text = "Also delete local cached chapters and covers",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSignOutDialog = false
                        onSignOut(clearCacheOnSignOut)
                    },
                ) {
                    Text("Sign Out", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Preview(name = "Settings Screen", showBackground = true)
@Composable
private fun SettingsScreenPreview() {
    ReadMaxingTheme(dynamicColor = false) {
        SettingsScreen(
            state = SettingsUiState(
                authState = AuthState.Paired(
                    serverUrl = "https://readmaxing.example.workers.dev",
                    deviceName = "Pixel 9",
                    role = "ADMIN",
                    tokenId = "tok-1",
                ),
            ),
            onNavigateBack = {},
            onTestConnection = {},
            onRePair = {},
            onSignOut = {},
        )
    }
}
