package com.readmaxing.android.ui.settings

import com.readmaxing.core.runCatchingCancellable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.readmaxing.core.AiProviderOption
import com.readmaxing.core.ReadMaxingLibrary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AiProvidersUiState(
    val providers: List<AiProviderOption> = emptyList(),
    val isLoading: Boolean = false,
    val mutatingProviderIds: Set<String> = emptySet(),
    val error: String? = null,
)

class AiProvidersViewModel(
    private val library: ReadMaxingLibrary,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AiProvidersUiState())
    val uiState: StateFlow<AiProvidersUiState> = _uiState.asStateFlow()

    fun loadProviders() {
        if (_uiState.value.isLoading) return
        _uiState.update { it.copy(isLoading = true, error = null) }
        viewModelScope.launch {
            runCatchingCancellable { library.listAiProviders(includeDisabled = true) }
                .onSuccess { providers ->
                    _uiState.update {
                        it.copy(
                            providers = providers,
                            isLoading = false,
                            error = null,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = err.message ?: "Failed to load AI providers",
                        )
                    }
                }
        }
    }

    fun setProviderEnabled(providerId: String, enabled: Boolean) {
        if (providerId in _uiState.value.mutatingProviderIds) return
        _uiState.update {
            it.copy(
                mutatingProviderIds = it.mutatingProviderIds + providerId,
                error = null,
            )
        }
        viewModelScope.launch {
            runCatchingCancellable { library.setAiProviderEnabled(providerId, enabled) }
                .onSuccess { updated ->
                    _uiState.update { state ->
                        state.copy(
                            providers = state.providers.map { p ->
                                if (p.id == updated.id) updated else p
                            },
                            mutatingProviderIds = state.mutatingProviderIds - providerId,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { state ->
                        state.copy(
                            mutatingProviderIds = state.mutatingProviderIds - providerId,
                            error = err.message ?: "Failed to update provider",
                        )
                    }
                }
        }
    }

    fun addModel(providerId: String, modelId: String, displayName: String?) {
        val cleanId = modelId.trim()
        if (cleanId.isEmpty() || providerId in _uiState.value.mutatingProviderIds) return
        _uiState.update {
            it.copy(
                mutatingProviderIds = it.mutatingProviderIds + providerId,
                error = null,
            )
        }
        viewModelScope.launch {
            runCatchingCancellable { library.addAiProviderModel(providerId, cleanId, displayName) }
                .onSuccess { added ->
                    _uiState.update { state ->
                        state.copy(
                            providers = state.providers.map { provider ->
                                if (provider.id == providerId) {
                                    provider.copy(models = provider.models + added)
                                } else {
                                    provider
                                }
                            },
                            mutatingProviderIds = state.mutatingProviderIds - providerId,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { state ->
                        state.copy(
                            mutatingProviderIds = state.mutatingProviderIds - providerId,
                            error = err.message ?: "Failed to add model",
                        )
                    }
                }
        }
    }

    fun deleteModel(providerId: String, modelId: String) {
        if (providerId in _uiState.value.mutatingProviderIds) return
        _uiState.update {
            it.copy(
                mutatingProviderIds = it.mutatingProviderIds + providerId,
                error = null,
            )
        }
        viewModelScope.launch {
            runCatchingCancellable { library.deleteAiProviderModel(providerId, modelId) }
                .onSuccess {
                    _uiState.update { state ->
                        state.copy(
                            providers = state.providers.map { provider ->
                                if (provider.id == providerId) {
                                    provider.copy(models = provider.models.filterNot { it.id == modelId })
                                } else {
                                    provider
                                }
                            },
                            mutatingProviderIds = state.mutatingProviderIds - providerId,
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update { state ->
                        state.copy(
                            mutatingProviderIds = state.mutatingProviderIds - providerId,
                            error = err.message ?: "Failed to delete model",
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
                    AiProvidersViewModel(library) as T
            }
    }
}

@Composable
fun AiProvidersSettingsRoute(
    viewModel: AiProvidersViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.loadProviders()
    }

    AiProvidersSettingsScreen(
        state = state,
        onNavigateBack = onNavigateBack,
        onRefresh = viewModel::loadProviders,
        onToggleEnabled = viewModel::setProviderEnabled,
        onAddModel = viewModel::addModel,
        onDeleteModel = viewModel::deleteModel,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiProvidersSettingsScreen(
    state: AiProvidersUiState,
    onNavigateBack: () -> Unit,
    onRefresh: () -> Unit,
    onToggleEnabled: (providerId: String, enabled: Boolean) -> Unit,
    onAddModel: (providerId: String, modelId: String, displayName: String?) -> Unit,
    onDeleteModel: (providerId: String, modelId: String) -> Unit,
) {
    var expandedProviderId by remember { mutableStateOf<String?>(null) }
    var addModelTargetProvider by remember { mutableStateOf<AiProviderOption?>(null) }
    var newModelId by remember { mutableStateOf("") }
    var newModelDisplayName by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI Providers") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, enabled = !state.isLoading) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Refresh",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Configure which AI providers and suggested models are available when creating AI stages. Third-party providers require BYOK keys or Unified Billing configured in Cloudflare AI Gateway.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            state.error?.let { err ->
                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onRefresh) {
                            Text("Retry")
                        }
                    }
                }
            }

            state.providers.forEach { provider ->
                val isExpanded = expandedProviderId == provider.id
                val isBusy = provider.id in state.mutatingProviderIds

                OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    expandedProviderId = if (isExpanded) null else provider.id
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = provider.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${provider.id} · ${provider.models.size} models",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Switch(
                                    checked = provider.enabled,
                                    onCheckedChange = { checked ->
                                        onToggleEnabled(provider.id, checked)
                                    },
                                )
                            }
                            Icon(
                                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (isExpanded) "Collapse" else "Expand",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        AnimatedVisibility(visible = isExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                HorizontalDivider()
                                if (provider.models.isEmpty()) {
                                    Text(
                                        text = "No suggested models yet. Users can still enter custom model IDs.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    provider.models.forEach { model ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    text = model.label,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (!model.displayName.isNullOrBlank() && model.displayName != model.id) {
                                                    Text(
                                                        text = model.id,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            IconButton(
                                                enabled = !isBusy,
                                                onClick = { onDeleteModel(provider.id, model.id) },
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Outlined.DeleteOutline,
                                                    contentDescription = "Remove ${model.id}",
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                        }
                                    }
                                }
                                OutlinedButton(
                                    enabled = !isBusy,
                                    onClick = {
                                        newModelId = ""
                                        newModelDisplayName = ""
                                        addModelTargetProvider = provider
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Add model")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val targetProvider = addModelTargetProvider
    if (targetProvider != null) {
        AlertDialog(
            onDismissRequest = { addModelTargetProvider = null },
            title = { Text("Add model to ${targetProvider.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = newModelId,
                        onValueChange = { newModelId = it },
                        label = { Text("Model ID") },
                        placeholder = { Text("e.g. gpt-4.1-mini or provider/model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = newModelDisplayName,
                        onValueChange = { newModelDisplayName = it },
                        label = { Text("Display name (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newModelId.isNotBlank(),
                    onClick = {
                        onAddModel(
                            targetProvider.id,
                            newModelId.trim(),
                            newModelDisplayName.trim().ifEmpty { null },
                        )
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
