package com.readmaxing.android.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.QrCode
import androidx.compose.material.icons.outlined.RecordVoiceOver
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.ReadMaxingTheme
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.auth.AiProviderConfig
import com.readmaxing.core.auth.AiProviderDefaults
import com.readmaxing.core.auth.AuthState
import java.util.Locale
import kotlin.math.roundToInt

private val AudioFormatOptions = listOf("opus", "mp3", "wav", "aac")

@Composable
fun SettingsRoute(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToPairing: () -> Unit,
    onOpenAiProviders: () -> Unit,
    onSignedOut: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    SettingsScreen(
        state = state,
        onNavigateBack = onNavigateBack,
        onTestConnection = viewModel::testConnection,
        onRePair = onNavigateToPairing,
        onOpenAiProviders = onOpenAiProviders,
        onSaveAiConfig = viewModel::saveDefaultAiConfig,
        onConsumeAiConfigSaved = viewModel::consumeAiConfigSaved,
        onSignOut = { clearCache -> viewModel.signOut(clearCache, onSignedOut) },
        onSetDefaultAiProvider = viewModel::setDefaultAiProvider,
        onSetDefaultAiModel = viewModel::setDefaultAiModel,
        onToggleAiProvider = viewModel::toggleAiProviderEnabled,
        onAddAiProvider = viewModel::addAiProvider,
        onRemoveAiProvider = viewModel::removeAiProvider,
        onAddAiModel = viewModel::addAiModel,
        onRemoveAiModel = viewModel::removeAiModel,
        onSetDefaultTtsProvider = viewModel::setDefaultTtsProvider,
        onSetDefaultTtsModel = viewModel::setDefaultTtsModel,
        onToggleTtsProvider = viewModel::toggleTtsProviderEnabled,
        onAddTtsProvider = viewModel::addTtsProvider,
        onRemoveTtsProvider = viewModel::removeTtsProvider,
        onAddTtsModel = viewModel::addTtsModel,
        onRemoveTtsModel = viewModel::removeTtsModel,
        onSetDefaultTtsFormat = viewModel::setDefaultTtsAudioFormat,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onNavigateBack: () -> Unit,
    onTestConnection: () -> Unit,
    onRePair: () -> Unit,
    onOpenAiProviders: () -> Unit = {},
    onSaveAiConfig: (AiProviderConfig) -> Unit = {},
    onConsumeAiConfigSaved: () -> Unit = {},
    onSignOut: (clearLocalCache: Boolean) -> Unit,
    onSetDefaultAiProvider: (String) -> Unit = {},
    onSetDefaultAiModel: (providerId: String, model: String) -> Unit = { _, _ -> },
    onToggleAiProvider: (providerId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onAddAiProvider: (name: String, initialModel: String) -> Unit = { _, _ -> },
    onRemoveAiProvider: (String) -> Unit = {},
    onAddAiModel: (providerId: String, model: String) -> Unit = { _, _ -> },
    onRemoveAiModel: (providerId: String, model: String) -> Unit = { _, _ -> },
    onSetDefaultTtsProvider: (String) -> Unit = {},
    onSetDefaultTtsModel: (providerId: String, model: String) -> Unit = { _, _ -> },
    onToggleTtsProvider: (providerId: String, enabled: Boolean) -> Unit = { _, _ -> },
    onAddTtsProvider: (name: String, initialModel: String) -> Unit = { _, _ -> },
    onRemoveTtsProvider: (String) -> Unit = {},
    onAddTtsModel: (providerId: String, model: String) -> Unit = { _, _ -> },
    onRemoveTtsModel: (providerId: String, model: String) -> Unit = { _, _ -> },
    onSetDefaultTtsFormat: (String) -> Unit = {},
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
        containerColor = PitchBlack,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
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
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // 1. Cloudflare Edge Connection Card
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudDone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = "Cloudflare Edge",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    when (val auth = state.authState) {
                        is AuthState.Unpaired -> {
                            Text(
                                text = "Pair this device with your Cloudflare Edge Worker to sync novels, pipelines, and audio.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = onRePair,
                                shape = RoundedCornerShape(999.dp),
                            ) {
                                Text("Pair Device")
                            }
                        }

                        is AuthState.Paired -> {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = auth.deviceName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = auth.serverUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Role: ${auth.role}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                FilledTonalButton(
                                    onClick = onTestConnection,
                                    enabled = !state.isTestingConnection,
                                    shape = RoundedCornerShape(999.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (state.isTestingConnection) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Text("Test Connection")
                                    }
                                }
                                OutlinedButton(
                                    onClick = onRePair,
                                    shape = RoundedCornerShape(999.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.QrCode,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Re-pair")
                                }
                            }

                            state.connectionResult?.let { result ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Column {
                                            Text(
                                                text = if (result.healthy) "Connected (${result.serviceName})" else "Service unhealthy",
                                                style = MaterialTheme.typography.labelLarge,
                                            )
                                            Text(
                                                text = "${result.deviceName} Â· ${result.role}",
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
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }

            // 2. AI Management Card
            ProviderManagementCard(
                title = "AI Management",
                icon = Icons.Outlined.AutoAwesome,
                providers = state.aiProviders,
                defaultProviderId = state.defaultAiProviderId,
                providerEntityLabel = "Provider",
                onSetDefaultProvider = onSetDefaultAiProvider,
                onSetDefaultModel = onSetDefaultAiModel,
                onToggleProvider = onToggleAiProvider,
                onAddProvider = onAddAiProvider,
                onRemoveProvider = onRemoveAiProvider,
                onAddModel = onAddAiModel,
                onRemoveModel = onRemoveAiModel,
            )
            // 3. TTS Management Card
            ProviderManagementCard(
                title = "TTS Management",
                icon = Icons.Outlined.RecordVoiceOver,
                providers = state.ttsProviders,
                defaultProviderId = state.defaultTtsProviderId,
                providerEntityLabel = "Engine",
                onSetDefaultProvider = onSetDefaultTtsProvider,
                onSetDefaultModel = onSetDefaultTtsModel,
                onToggleProvider = onToggleTtsProvider,
                onAddProvider = onAddTtsProvider,
                onRemoveProvider = onRemoveTtsProvider,
                onAddModel = onAddTtsModel,
                onRemoveModel = onRemoveTtsModel,
                extraFooter = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Default Audio Format",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            AudioFormatOptions.forEachIndexed { index, format ->
                                SegmentedButton(
                                    selected = state.defaultTtsAudioFormat == format,
                                    onClick = { onSetDefaultTtsFormat(format) },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = index,
                                        count = AudioFormatOptions.size,
                                    ),
                                ) {
                                    Text(format.uppercase())
                                }
                            }
                        }
                    }
                },
            )

            val pairedAuth = state.authState as? AuthState.Paired
            if (pairedAuth?.role?.equals("ADMIN", ignoreCase = true) == true) {
                OutlinedCard(
                    onClick = onOpenAiProviders,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ListItem(
                        headlineContent = { Text("AI Providers & Models") },
                        supportingContent = {
                            Text("Enable providers and manage suggested models for AI stages")
                        },
                    )
                }
            }

            if (state.authState is AuthState.Paired) {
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
                    shape = RoundedCornerShape(999.dp),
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
                    Spacer(modifier = Modifier.width(8.dp))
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = clearCacheOnSignOut,
                                role = Role.Checkbox,
                                onValueChange = { clearCacheOnSignOut = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = clearCacheOnSignOut,
                            onCheckedChange = null,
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

@Composable
private fun ProviderManagementCard(
    title: String,
    icon: ImageVector,
    providers: List<ProviderConfig>,
    defaultProviderId: String,
    providerEntityLabel: String,
    onSetDefaultProvider: (String) -> Unit,
    onSetDefaultModel: (providerId: String, model: String) -> Unit,
    onToggleProvider: (providerId: String, enabled: Boolean) -> Unit,
    onAddProvider: (name: String, initialModel: String) -> Unit,
    onRemoveProvider: (String) -> Unit,
    onAddModel: (providerId: String, model: String) -> Unit,
    onRemoveModel: (providerId: String, model: String) -> Unit,
    extraFooter: (@Composable () -> Unit)? = null,
) {
    var expandedProviderId by remember { mutableStateOf<String?>(null) }
    var showAddProviderDialog by remember { mutableStateOf(false) }
    var addModelTargetProvider by remember { mutableStateOf<ProviderConfig?>(null) }

    val defaultProvider = providers.firstOrNull { it.id == defaultProviderId } ?: providers.firstOrNull()

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TextButton(onClick = { showAddProviderDialog = true }) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add")
                }
            }

            if (defaultProvider != null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Default: ${defaultProvider.name}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Model: ${defaultProvider.defaultModel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            providers.forEach { provider ->
                val isDefault = provider.id == defaultProviderId
                val isExpanded = expandedProviderId == provider.id

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    expandedProviderId = if (isExpanded) null else provider.id
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = provider.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (isDefault) {
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                        ) {
                                            Text(
                                                text = "Default",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = "${provider.defaultModel} Â· ${provider.models.size} model${if (provider.models.size == 1) "" else "s"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(
                                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (isExpanded) "Collapse" else "Expand",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        AnimatedVisibility(visible = isExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                HorizontalDivider(color = SubtleDivider)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("Enabled", style = MaterialTheme.typography.bodySmall)
                                    Switch(
                                        checked = provider.enabled,
                                        onCheckedChange = { onToggleProvider(provider.id, it) },
                                    )
                                }

                                if (!isDefault) {
                                    FilledTonalButton(
                                        onClick = { onSetDefaultProvider(provider.id) },
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Set as default ${providerEntityLabel.lowercase()}")
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Models",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(onClick = { addModelTargetProvider = provider }) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Add model")
                                    }
                                }

                                provider.models.forEach { model ->
                                    val isDefaultModel = model == provider.defaultModel
                                    Surface(
                                        onClick = { onSetDefaultModel(provider.id, model) },
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (isDefaultModel) {
                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            if (isDefaultModel) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = "Default model",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                            Text(
                                                text = model,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = if (isDefaultModel) FontWeight.SemiBold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (provider.models.size > 1) {
                                                IconButton(
                                                    onClick = { onRemoveModel(provider.id, model) },
                                                    modifier = Modifier.size(32.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Close,
                                                        contentDescription = "Remove model",
                                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                if (providers.size > 1) {
                                    TextButton(
                                        onClick = {
                                            expandedProviderId = null
                                            onRemoveProvider(provider.id)
                                        },
                                        colors = ButtonDefaults.textButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error,
                                        ),
                                        modifier = Modifier.align(Alignment.End),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteOutline,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Remove ${providerEntityLabel.lowercase()}")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (extraFooter != null) {
                HorizontalDivider(color = SubtleDivider)
                extraFooter()
            }
        }
    }

    if (showAddProviderDialog) {
        var newName by remember { mutableStateOf("") }
        var newModel by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddProviderDialog = false },
            title = { Text("Add $providerEntityLabel") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("$providerEntityLabel Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newModel,
                        onValueChange = { newModel = it },
                        label = { Text("Initial Model ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank() && newModel.isNotBlank(),
                    onClick = {
                        onAddProvider(newName, newModel)
                        showAddProviderDialog = false
                    },
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddProviderDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    val targetProvider = addModelTargetProvider
    if (targetProvider != null) {
        var newModel by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addModelTargetProvider = null },
            title = { Text("Add Model to ${targetProvider.name}") },
            text = {
                OutlinedTextField(
                    value = newModel,
                    onValueChange = { newModel = it },
                    label = { Text("Model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newModel.isNotBlank(),
                    onClick = {
                        onAddModel(targetProvider.id, newModel)
                        addModelTargetProvider = null
                    },
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                TextButton(onClick = { addModelTargetProvider = null }) {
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
