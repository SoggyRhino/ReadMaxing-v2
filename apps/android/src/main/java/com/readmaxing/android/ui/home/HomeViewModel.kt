package com.readmaxing.android.ui.home

import com.readmaxing.core.runCatchingCancellable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.readmaxing.core.AiProviderOption
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.StageSummary
import com.readmaxing.core.TransferProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.InputStream
import java.io.OutputStream

data class HomeUiState(
    val instances: List<InstanceSummary> = emptyList(),
    val novels: List<NovelSummary> = emptyList(),
    val pipelines: List<PipelineSummary> = emptyList(),
    val stages: List<StageSummary> = emptyList(),
    val isLoadingStages: Boolean = false,
    val aiProviders: List<AiProviderOption> = emptyList(),
    val isLoadingAiProviders: Boolean = false,
    val aiProvidersError: String? = null,
    val isRefreshing: Boolean = false,
    val activeTransfer: TransferProgress? = null,
    val userMessage: String? = null,
)

private data class HomeTransientState(
    val stages: List<StageSummary> = emptyList(),
    val isLoadingStages: Boolean = false,
    val aiProviders: List<AiProviderOption> = emptyList(),
    val isLoadingAiProviders: Boolean = false,
    val aiProvidersError: String? = null,
    val isRefreshing: Boolean = false,
    val activeTransfer: TransferProgress? = null,
    val userMessage: String? = null,
)

class HomeViewModel(
    private val library: ReadMaxingLibrary,
    autoSyncOnInit: Boolean = true,
) : ViewModel() {

    private val transientState = MutableStateFlow(HomeTransientState())
    private var activeTransferJob: Job? = null

    fun cancelTransfer() {
        activeTransferJob?.cancel()
        activeTransferJob = null
        transientState.update { it.copy(activeTransfer = null) }
    }

    val uiState: StateFlow<HomeUiState> = combine(
        library.observeInstances(),
        library.observeNovels(),
        library.observePipelines(),
        transientState,
    ) { instances, novels, pipelines, transient ->
        HomeUiState(
            instances = instances,
            novels = novels,
            pipelines = pipelines,
            stages = transient.stages,
            isLoadingStages = transient.isLoadingStages,
            aiProviders = transient.aiProviders,
            isLoadingAiProviders = transient.isLoadingAiProviders,
            aiProvidersError = transient.aiProvidersError,
            isRefreshing = transient.isRefreshing,
            activeTransfer = transient.activeTransfer,
            userMessage = transient.userMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = HomeUiState(),
    )

    init {
        if (autoSyncOnInit) {
            refresh(showError = false)
        }
    }

    fun refresh(showError: Boolean = true) {
        if (transientState.value.isRefreshing) return
        transientState.update { it.copy(isRefreshing = true) }
        viewModelScope.launch {
            runCatchingCancellable { library.syncFromEdge() }
                .onSuccess {
                    transientState.update { it.copy(isRefreshing = false) }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(
                            isRefreshing = false,
                            userMessage = if (showError) err.message ?: "Sync failed" else it.userMessage,
                        )
                    }
                }
        }
    }

    fun openInstance(instanceKey: String, onOpened: (String) -> Unit) {
        viewModelScope.launch {
            runCatchingCancellable { library.setActiveInstance(instanceKey) }
            onOpened(instanceKey)
        }
    }

    fun importEpub(
        openInputStream: () -> InputStream?,
        simplifyHtml: Boolean,
        pipelineId: String?,
        startCursorImmediately: Boolean,
        uploadToCloud: Boolean = true,
    ) {
        if (transientState.value.activeTransfer != null) return
        transientState.update {
            it.copy(activeTransfer = TransferProgress(message = "Opening EPUB..."))
        }
        activeTransferJob = viewModelScope.launch {
            runCatchingCancellable {
                val stream = openInputStream()
                    ?: throw IllegalStateException("Could not open selected EPUB file")
                stream.use { input ->
                    library.importEpub(
                        inputStream = input,
                        simplifyHtml = simplifyHtml,
                        pipelineId = pipelineId,
                        startCursorImmediately = startCursorImmediately,
                        uploadToCloud = uploadToCloud,
                        onProgress = { progress ->
                            transientState.update { it.copy(activeTransfer = progress) }
                        },
                    )
                }
            }.onSuccess { result ->
                activeTransferJob = null
                transientState.update {
                    it.copy(
                        activeTransfer = null,
                        userMessage = "Imported \"${result.title}\" (${result.chapterCount} chapters)",
                    )
                }
            }.onFailure { err ->
                activeTransferJob = null
                if (err is CancellationException) return@onFailure
                transientState.update {
                    it.copy(
                        activeTransfer = null,
                        userMessage = err.message ?: "Failed to import EPUB",
                    )
                }
            }
        }
    }

    fun createInstance(
        novelId: String,
        pipelineId: String?,
        startImmediately: Boolean,
        seekChapter: Int? = null,
    ) {
        viewModelScope.launch {
            runCatchingCancellable {
                library.createInstance(
                    novelId = novelId,
                    pipelineId = pipelineId,
                    startImmediately = startImmediately,
                    seekChapter = seekChapter,
                )
            }.onSuccess {
                transientState.update { it.copy(userMessage = "Instance added") }
            }.onFailure { err ->
                transientState.update {
                    it.copy(userMessage = err.message ?: "Failed to create instance")
                }
            }
        }
    }

    fun loadStages() {
        if (transientState.value.isLoadingStages) return
        transientState.update { it.copy(isLoadingStages = true) }
        viewModelScope.launch {
            runCatchingCancellable { library.listStages() }
                .onSuccess { stages ->
                    transientState.update { it.copy(stages = stages, isLoadingStages = false) }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(
                            isLoadingStages = false,
                            userMessage = err.message ?: "Failed to load stages",
                        )
                    }
                }
        }
    }

    fun loadAiProviders(forceRefresh: Boolean = false) {
        val current = transientState.value
        if (current.isLoadingAiProviders) return
        if (!forceRefresh && current.aiProviders.isNotEmpty()) return
        transientState.update {
            it.copy(isLoadingAiProviders = true, aiProvidersError = null)
        }
        viewModelScope.launch {
            runCatchingCancellable { library.listAiProviders(includeDisabled = false) }
                .onSuccess { providers ->
                    transientState.update {
                        it.copy(
                            aiProviders = providers,
                            isLoadingAiProviders = false,
                            aiProvidersError = null,
                        )
                    }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(
                            isLoadingAiProviders = false,
                            aiProvidersError = err.message ?: "Failed to load AI providers",
                        )
                    }
                }
        }
    }

    fun createPipeline(
        name: String,
        description: String?,
        steps: List<StageSummary>,
    ) {
        viewModelScope.launch {
            runCatchingCancellable { library.createPipeline(name, description, steps) }
                .onSuccess { created ->
                    transientState.update {
                        it.copy(userMessage = "Created pipeline \"${created.name}\"")
                    }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(userMessage = err.message ?: "Failed to create pipeline")
                    }
                }
        }
    }

    fun createRegexStage(name: String, pattern: String, replacement: String, flags: String) {
        viewModelScope.launch {
            runCatchingCancellable { library.createRegexStage(name, pattern, replacement, flags) }
                .onSuccess { created ->
                    transientState.update {
                        it.copy(
                            stages = listOf(created) + it.stages,
                            userMessage = "Created Regex stage \"${created.name}\"",
                        )
                    }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(userMessage = err.message ?: "Failed to create Regex stage")
                    }
                }
        }
    }

    fun createAiStage(
        name: String,
        provider: String,
        modelName: String,
        systemPrompt: String?,
        userPromptTemplate: String,
        temperature: Double,
    ) {
        viewModelScope.launch {
            runCatchingCancellable {
                library.createAiStage(
                    name = name,
                    provider = provider,
                    modelName = modelName,
                    systemPrompt = systemPrompt,
                    userPromptTemplate = userPromptTemplate,
                    temperature = temperature,
                )
            }.onSuccess { created ->
                transientState.update {
                    it.copy(
                        stages = listOf(created) + it.stages,
                        userMessage = "Created AI stage \"${created.name}\"",
                    )
                }
            }.onFailure { err ->
                transientState.update {
                    it.copy(userMessage = err.message ?: "Failed to create AI stage")
                }
            }
        }
    }

    fun createTtsStage(
        name: String,
        engineId: String,
        modelName: String,
        audioFormat: String,
    ) {
        viewModelScope.launch {
            runCatchingCancellable {
                library.createTtsStage(
                    name = name,
                    engineId = engineId,
                    modelName = modelName,
                    audioFormat = audioFormat,
                )
            }.onSuccess { created ->
                transientState.update {
                    it.copy(
                        stages = listOf(created) + it.stages,
                        userMessage = "Created TTS stage \"${created.name}\"",
                    )
                }
            }.onFailure { err ->
                transientState.update {
                    it.copy(userMessage = err.message ?: "Failed to create TTS stage")
                }
            }
        }
    }

    fun exportInstance(
        instanceKey: String,
        openOutputStream: () -> OutputStream?,
    ) {
        if (transientState.value.activeTransfer != null) return
        transientState.update {
            it.copy(activeTransfer = TransferProgress(message = "Preparing export..."))
        }
        activeTransferJob = viewModelScope.launch {
            runCatchingCancellable {
                val out = openOutputStream()
                    ?: throw IllegalStateException("Could not open destination file")
                library.exportInstanceAsEpub(
                    instanceKey = instanceKey,
                    outputStream = out,
                    onProgress = { progress ->
                        transientState.update { it.copy(activeTransfer = progress) }
                    },
                )
            }.onSuccess { result ->
                activeTransferJob = null
                val detail = if (result.fallbackChapters > 0) {
                    "Exported \"${result.title}\" (${result.processedChapters}/${result.totalChapters} processed)"
                } else {
                    "Exported \"${result.title}\" (${result.totalChapters} chapters)"
                }
                transientState.update {
                    it.copy(activeTransfer = null, userMessage = detail)
                }
            }.onFailure { err ->
                activeTransferJob = null
                if (err is CancellationException) return@onFailure
                transientState.update {
                    it.copy(
                        activeTransfer = null,
                        userMessage = err.message ?: "Failed to export EPUB",
                    )
                }
            }
        }
    }

    fun setNovelCover(
        novelId: String,
        openInputStream: () -> InputStream?,
        mediaType: String?,
    ) {
        viewModelScope.launch {
            runCatchingCancellable {
                val stream = openInputStream()
                    ?: throw IllegalStateException("Could not read selected image")
                library.setNovelCover(novelId, stream, mediaType)
            }.onSuccess {
                transientState.update { it.copy(userMessage = "Cover updated") }
            }.onFailure { err ->
                transientState.update {
                    it.copy(userMessage = err.message ?: "Failed to update cover")
                }
            }
        }
    }

    fun startOrResumeCursor(instanceKey: String) {
        viewModelScope.launch {
            runCatchingCancellable { library.startOrResumeCursor(instanceKey) }
                .onSuccess {
                    transientState.update { it.copy(userMessage = "Processing started") }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(userMessage = err.message ?: "Failed to start processing")
                    }
                }
        }
    }

    fun stopCursor(instanceKey: String) {
        viewModelScope.launch {
            runCatchingCancellable { library.stopCursor(instanceKey) }
                .onSuccess {
                    transientState.update { it.copy(userMessage = "Processing stopped") }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(userMessage = err.message ?: "Failed to stop processing")
                    }
                }
        }
    }

    fun removeInstance(instanceKey: String, deleteEdgeCursor: Boolean) {
        viewModelScope.launch {
            runCatchingCancellable { library.removeInstance(instanceKey, deleteEdgeCursor) }
                .onSuccess {
                    transientState.update { it.copy(userMessage = "Instance removed") }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(userMessage = err.message ?: "Failed to remove instance")
                    }
                }
        }
    }

    fun deleteNovelFromServer(novelId: String) {
        viewModelScope.launch {
            runCatchingCancellable { library.deleteNovelFromServer(novelId) }
                .onSuccess {
                    transientState.update { it.copy(userMessage = "Novel deleted from server") }
                }
                .onFailure { err ->
                    transientState.update {
                        it.copy(userMessage = err.message ?: "Failed to delete novel")
                    }
                }
        }
    }

    fun consumeMessage() {
        transientState.update { it.copy(userMessage = null) }
    }

    companion object {
        fun factory(library: ReadMaxingLibrary): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    HomeViewModel(library) as T
            }
    }
}
