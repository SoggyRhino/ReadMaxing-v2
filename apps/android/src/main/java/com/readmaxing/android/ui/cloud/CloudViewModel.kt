package com.readmaxing.android.ui.cloud

import com.readmaxing.core.runCatchingCancellable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.readmaxing.core.AiUsage
import com.readmaxing.core.AuthTokenInfo
import com.readmaxing.core.CloudCursorsSnapshot
import com.readmaxing.core.CloudOverview
import com.readmaxing.core.CloudRange
import com.readmaxing.core.CloudStorage
import com.readmaxing.core.CloudUsage
import com.readmaxing.core.CloudWorkers
import com.readmaxing.core.LocalStorageStats
import com.readmaxing.core.PairingCode
import com.readmaxing.core.PipelineDetail
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.RecentActivityItem
import com.readmaxing.core.StageSummary
import com.readmaxing.core.UsageMetricSeries
import com.readmaxing.core.WorkFailure
import com.readmaxing.core.auth.AuthState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class UsageMetricKind(val label: String) {
    WORKERS("Workers"),
    D1_WRITES("DB Writes"),
    D1_READS("DB Reads"),
    QUEUES("Queue"),
    R2_OPS("R2 Ops"),
}

data class CloudUiState(
    val selectedRange: CloudRange = CloudRange.HOURS_24,
    val selectedUsageMetric: UsageMetricKind = UsageMetricKind.WORKERS,
    val autoRefreshEnabled: Boolean = false,
    val isRefreshing: Boolean = false,
    val hasLoadedOnce: Boolean = false,
    val lastUpdatedEpochSec: Long? = null,
    val healthLatencyMs: Long? = null,
    val healthError: String? = null,
    val overview: CloudOverview? = null,
    val overviewError: String? = null,
    val usage: CloudUsage? = null,
    val usageError: String? = null,
    val workers: CloudWorkers? = null,
    val workersError: String? = null,
    val aiUsage: AiUsage? = null,
    val aiError: String? = null,
    val storage: CloudStorage? = null,
    val storageError: String? = null,
    val localStorage: LocalStorageStats? = null,
    val activity: List<RecentActivityItem> = emptyList(),
    val activityError: String? = null,
    val cursors: CloudCursorsSnapshot? = null,
    val cursorsError: String? = null,
    val pipelines: List<PipelineSummary> = emptyList(),
    val stages: List<StageSummary> = emptyList(),
    val stagesError: String? = null,
    // Secondary sheets
    val showFailuresSheet: Boolean = false,
    val failures: List<WorkFailure> = emptyList(),
    val failuresLoading: Boolean = false,
    val failuresError: String? = null,
    val showTokensSheet: Boolean = false,
    val prefillWorkerPairing: Boolean = false,
    val tokens: List<AuthTokenInfo> = emptyList(),
    val tokensLoading: Boolean = false,
    val tokensError: String? = null,
    val generatedPairingCode: PairingCode? = null,
    val pairingCodeBusy: Boolean = false,
    val currentTokenId: String? = null,
    val selectedPipelineDetail: PipelineDetail? = null,
    val pipelineDetailLoading: Boolean = false,
    val busyAction: String? = null,
    val userMessage: String? = null,
) {
    val activeUsageSeries: UsageMetricSeries?
        get() {
            val u = usage ?: return null
            return when (selectedUsageMetric) {
                UsageMetricKind.WORKERS -> u.workers
                UsageMetricKind.D1_WRITES -> u.d1Writes
                UsageMetricKind.D1_READS -> u.d1Reads
                UsageMetricKind.QUEUES -> u.queues
                UsageMetricKind.R2_OPS -> u.r2Ops
            }
        }
}

class CloudViewModel(
    private val library: ReadMaxingLibrary,
    private val autoLoadOnInit: Boolean = true,
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) : ViewModel() {

    private val _uiState = MutableStateFlow(CloudUiState())
    val uiState: StateFlow<CloudUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            library.observePipelines().collect { pipelines ->
                _uiState.update { it.copy(pipelines = pipelines) }
            }
        }
        viewModelScope.launch {
            library.authState.collect { auth ->
                val tokenId = (auth as? AuthState.Paired)?.tokenId
                _uiState.update { it.copy(currentTokenId = tokenId) }
            }
        }
        if (autoLoadOnInit) {
            refresh(forceUsageRefresh = false)
        }
    }

    fun refresh(forceUsageRefresh: Boolean = false) {
        if (_uiState.value.isRefreshing) return
        val range = _uiState.value.selectedRange
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            try {
                coroutineScope {
                    val healthDef = async { runCatchingCancellable { library.pingHealthLatencyMs() } }
                    val overviewDef = async { runCatchingCancellable { library.getCloudOverview(range) } }
                    val usageDef = async { runCatchingCancellable { library.getCloudUsage(range, forceUsageRefresh) } }
                    val workersDef = async { runCatchingCancellable { library.getCloudWorkers() } }
                    val aiDef = async { runCatchingCancellable { library.getCloudAiUsage(range) } }
                    val storageDef = async { runCatchingCancellable { library.getCloudStorage() } }
                    val localStorageDef = async { runCatchingCancellable { library.getLocalStorageStats() } }
                    val activityDef = async { runCatchingCancellable { library.getRecentActivity(20) } }
                    val cursorsDef = async { runCatchingCancellable { library.listCloudCursors() } }
                    val stagesDef = async { runCatchingCancellable { library.listStages() } }

                    val healthRes = healthDef.await()
                    val overviewRes = overviewDef.await()
                    val usageRes = usageDef.await()
                    val workersRes = workersDef.await()
                    val aiRes = aiDef.await()
                    val storageRes = storageDef.await()
                    val localStorageRes = localStorageDef.await()
                    val activityRes = activityDef.await()
                    val cursorsRes = cursorsDef.await()
                    val stagesRes = stagesDef.await()

                    _uiState.update { prev ->
                        prev.copy(
                            isRefreshing = false,
                            hasLoadedOnce = true,
                            lastUpdatedEpochSec = clockSeconds(),
                            healthLatencyMs = healthRes.getOrNull(),
                            healthError = healthRes.exceptionOrNull()?.message,
                            overview = overviewRes.getOrNull() ?: prev.overview,
                            overviewError = overviewRes.exceptionOrNull()?.message,
                            usage = usageRes.getOrNull() ?: prev.usage,
                            usageError = usageRes.exceptionOrNull()?.message,
                            workers = workersRes.getOrNull() ?: prev.workers,
                            workersError = workersRes.exceptionOrNull()?.message,
                            aiUsage = aiRes.getOrNull() ?: prev.aiUsage,
                            aiError = aiRes.exceptionOrNull()?.message,
                            storage = storageRes.getOrNull() ?: prev.storage,
                            storageError = storageRes.exceptionOrNull()?.message,
                            localStorage = localStorageRes.getOrNull() ?: prev.localStorage,
                            activity = activityRes.getOrNull() ?: prev.activity,
                            activityError = activityRes.exceptionOrNull()?.message,
                            cursors = cursorsRes.getOrNull() ?: prev.cursors,
                            cursorsError = cursorsRes.exceptionOrNull()?.message,
                            stages = stagesRes.getOrNull() ?: prev.stages,
                            stagesError = stagesRes.exceptionOrNull()?.message,
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun selectRange(range: CloudRange) {
        if (_uiState.value.selectedRange == range) return
        _uiState.update { it.copy(selectedRange = range) }
        viewModelScope.launch {
            coroutineScope {
                val overviewDef = async { runCatchingCancellable { library.getCloudOverview(range) } }
                val usageDef = async { runCatchingCancellable { library.getCloudUsage(range, refresh = false) } }
                val aiDef = async { runCatchingCancellable { library.getCloudAiUsage(range) } }

                val overviewRes = overviewDef.await()
                val usageRes = usageDef.await()
                val aiRes = aiDef.await()

                _uiState.update { prev ->
                    if (prev.selectedRange != range) return@update prev
                    prev.copy(
                        overview = overviewRes.getOrNull() ?: prev.overview,
                        overviewError = overviewRes.exceptionOrNull()?.message,
                        usage = usageRes.getOrNull() ?: prev.usage,
                        usageError = usageRes.exceptionOrNull()?.message,
                        aiUsage = aiRes.getOrNull() ?: prev.aiUsage,
                        aiError = aiRes.exceptionOrNull()?.message,
                    )
                }
            }
        }
    }

    fun selectUsageMetric(metric: UsageMetricKind) {
        _uiState.update { it.copy(selectedUsageMetric = metric) }
    }

    fun toggleAutoRefresh() {
        _uiState.update { it.copy(autoRefreshEnabled = !it.autoRefreshEnabled) }
    }

    fun triggerFeeder() {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "feeder") }
            val result = runCatchingCancellable { library.triggerFeeder() }
            _uiState.update { prev ->
                prev.copy(
                    busyAction = null,
                    userMessage = if (result.isSuccess) {
                        "Feeder triggered"
                    } else {
                        result.exceptionOrNull()?.message ?: "Failed to trigger feeder"
                    },
                )
            }
            if (result.isSuccess) {
                refreshCursorsAndOverview()
            }
        }
    }

    fun activateCursor(cursorId: String) {
        patchCursor(cursorId, status = "ACTIVE", trigger = true, successMsg = "Cursor activated")
    }

    fun pauseCursor(cursorId: String) {
        patchCursor(cursorId, status = "STOPPED", trigger = false, successMsg = "Cursor paused")
    }

    private fun patchCursor(cursorId: String, status: String, trigger: Boolean, successMsg: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "cursor:$cursorId") }
            val result = runCatchingCancellable { library.patchCursorStatus(cursorId, status, trigger) }
            _uiState.update { prev ->
                prev.copy(
                    busyAction = null,
                    userMessage = if (result.isSuccess) successMsg else result.exceptionOrNull()?.message ?: "Cursor update failed",
                )
            }
            if (result.isSuccess) {
                refreshCursorsAndOverview()
            }
        }
    }

    private suspend fun refreshCursorsAndOverview() {
        val range = _uiState.value.selectedRange
        coroutineScope {
            val overviewDef = async { runCatchingCancellable { library.getCloudOverview(range) } }
            val cursorsDef = async { runCatchingCancellable { library.listCloudCursors() } }
            val overviewRes = overviewDef.await()
            val cursorsRes = cursorsDef.await()
            _uiState.update { prev ->
                prev.copy(
                    overview = overviewRes.getOrNull() ?: prev.overview,
                    cursors = cursorsRes.getOrNull() ?: prev.cursors,
                )
            }
        }
    }

    // ── Pipelines & Stages ───────────────────────────────────────────────────

    fun openPipelineDetail(pipelineId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(pipelineDetailLoading = true) }
            val res = runCatchingCancellable { library.getPipelineDetail(pipelineId) }
            _uiState.update { prev ->
                prev.copy(
                    pipelineDetailLoading = false,
                    selectedPipelineDetail = res.getOrNull(),
                    userMessage = res.exceptionOrNull()?.message ?: prev.userMessage,
                )
            }
        }
    }

    fun dismissPipelineDetail() {
        _uiState.update { it.copy(selectedPipelineDetail = null) }
    }

    fun renamePipeline(pipelineId: String, name: String, description: String?) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "pipeline:$pipelineId") }
            val res = runCatchingCancellable { library.renamePipeline(pipelineId, name, description) }
            _uiState.update { prev ->
                val updated = res.getOrNull()
                prev.copy(
                    busyAction = null,
                    selectedPipelineDetail = if (updated != null && prev.selectedPipelineDetail?.id == pipelineId) {
                        prev.selectedPipelineDetail.copy(name = updated.name, description = updated.description)
                    } else {
                        prev.selectedPipelineDetail
                    },
                    userMessage = if (updated != null) {
                        "Renamed pipeline to '${updated.name}'"
                    } else {
                        res.exceptionOrNull()?.message ?: "Failed to rename pipeline"
                    },
                )
            }
        }
    }

    fun deletePipeline(pipelineId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "pipeline:$pipelineId") }
            val res = runCatchingCancellable { library.deletePipeline(pipelineId) }
            _uiState.update { prev ->
                prev.copy(
                    busyAction = null,
                    selectedPipelineDetail = if (res.isSuccess) null else prev.selectedPipelineDetail,
                    userMessage = if (res.isSuccess) {
                        val deletedAudio = res.getOrDefault(0)
                        if (deletedAudio > 0) "Deleted pipeline ($deletedAudio audio files removed)" else "Deleted pipeline"
                    } else {
                        res.exceptionOrNull()?.message ?: "Failed to delete pipeline"
                    },
                )
            }
        }
    }

    fun deleteStage(stage: StageSummary) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "stage:${stage.id}") }
            val res = runCatchingCancellable { library.deleteStage(stage.type, stage.id) }
            if (res.isSuccess) {
                val updatedStages = runCatchingCancellable { library.listStages() }.getOrNull()
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        stages = updatedStages ?: prev.stages.filterNot { it.id == stage.id },
                        userMessage = "Deleted stage '${stage.name}'",
                    )
                }
            } else {
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        userMessage = res.exceptionOrNull()?.message ?: "Cannot delete stage",
                    )
                }
            }
        }
    }

    // ── Failures Sheet ───────────────────────────────────────────────────────

    fun openFailuresSheet() {
        _uiState.update { it.copy(showFailuresSheet = true, failuresLoading = true, failuresError = null) }
        viewModelScope.launch {
            val res = runCatchingCancellable { library.listFailures() }
            _uiState.update { prev ->
                prev.copy(
                    failuresLoading = false,
                    failures = res.getOrNull() ?: prev.failures,
                    failuresError = res.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun dismissFailuresSheet() {
        _uiState.update { it.copy(showFailuresSheet = false) }
    }

    fun retryFailure(failureId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "failure:$failureId") }
            val res = runCatchingCancellable { library.retryFailure(failureId) }
            if (res.isSuccess) {
                val updated = runCatchingCancellable { library.listFailures() }.getOrNull()
                _uiState.update { prev ->
                    val nextList = updated ?: prev.failures.filterNot { it.id == failureId }
                    prev.copy(
                        busyAction = null,
                        failures = nextList,
                        overview = prev.overview?.copy(failuresCount = nextList.size),
                        userMessage = "Chapter queued for retry",
                    )
                }
            } else {
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        userMessage = res.exceptionOrNull()?.message ?: "Failed to retry chapter",
                    )
                }
            }
        }
    }

    fun retryAllFailures() {
        val current = _uiState.value.failures
        if (current.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "failures:all") }
            val res = runCatchingCancellable { library.retryAllFailures(current) }
            if (res.isSuccess) {
                val count = res.getOrDefault(current.size)
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        failures = emptyList(),
                        overview = prev.overview?.copy(failuresCount = 0),
                        userMessage = "Requeued $count failed chapter${if (count == 1) "" else "s"}",
                    )
                }
            } else {
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        userMessage = res.exceptionOrNull()?.message ?: "Failed to retry all chapters",
                    )
                }
            }
        }
    }

    // ── AI Cache & Storage Actions ───────────────────────────────────────────

    fun clearAiCache() {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "ai_cache") }
            val res = runCatchingCancellable { library.clearAiCache(all = true) }
            if (res.isSuccess) {
                val deleted = res.getOrDefault(0)
                val range = _uiState.value.selectedRange
                val refreshedAi = runCatchingCancellable { library.getCloudAiUsage(range) }.getOrNull()
                val refreshedStorage = runCatchingCancellable { library.getCloudStorage() }.getOrNull()
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        aiUsage = refreshedAi ?: prev.aiUsage,
                        storage = refreshedStorage ?: prev.storage,
                        userMessage = "Cleared $deleted AI cache entr${if (deleted == 1) "y" else "ies"}",
                    )
                }
            } else {
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        userMessage = res.exceptionOrNull()?.message ?: "Failed to clear AI cache",
                    )
                }
            }
        }
    }

    fun purgeExpiredEdgeStorage() {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "purge") }
            val res = runCatchingCancellable { library.purgeExpiredEdgeStorage() }
            if (res.isSuccess) {
                val purge = res.getOrThrow()
                val refreshedStorage = runCatchingCancellable { library.getCloudStorage() }.getOrNull()
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        storage = refreshedStorage ?: prev.storage,
                        userMessage = "Purged ${purge.expiredAudioPurged} expired audio, ${purge.expiredPairingCodesPurged} codes",
                    )
                }
            } else {
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        userMessage = res.exceptionOrNull()?.message ?: "Failed to purge expired storage",
                    )
                }
            }
        }
    }

    fun clearLocalAudioCache() {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "local_audio") }
            val res = runCatchingCancellable {
                library.clearLocalAudioCache()
                library.getLocalStorageStats()
            }
            _uiState.update { prev ->
                prev.copy(
                    busyAction = null,
                    localStorage = res.getOrNull() ?: prev.localStorage,
                    userMessage = if (res.isSuccess) {
                        "Cleared on-device audio cache"
                    } else {
                        res.exceptionOrNull()?.message ?: "Failed to clear local audio cache"
                    },
                )
            }
        }
    }

    // ── Devices & Tokens Sheet ───────────────────────────────────────────────

    fun openTokensSheet(prefillWorkerPair: Boolean = false) {
        _uiState.update {
            it.copy(
                showTokensSheet = true,
                prefillWorkerPairing = prefillWorkerPair,
                tokensLoading = true,
                tokensError = null,
            )
        }
        viewModelScope.launch {
            val res = runCatchingCancellable { library.listTokens() }
            _uiState.update { prev ->
                prev.copy(
                    tokensLoading = false,
                    tokens = res.getOrNull() ?: prev.tokens,
                    tokensError = res.exceptionOrNull()?.message,
                )
            }
        }
    }

    fun dismissTokensSheet() {
        _uiState.update {
            it.copy(
                showTokensSheet = false,
                generatedPairingCode = null,
            )
        }
    }

    fun generatePairingCode(role: String, label: String?) {
        viewModelScope.launch {
            _uiState.update { it.copy(pairingCodeBusy = true) }
            val res = runCatchingCancellable { library.createPairingCode(role, label) }
            _uiState.update { prev ->
                prev.copy(
                    pairingCodeBusy = false,
                    generatedPairingCode = res.getOrNull() ?: prev.generatedPairingCode,
                    userMessage = res.exceptionOrNull()?.message ?: prev.userMessage,
                )
            }
        }
    }

    fun clearGeneratedPairingCode() {
        _uiState.update { it.copy(generatedPairingCode = null) }
    }

    fun revokeToken(tokenId: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyAction = "token:$tokenId") }
            val res = runCatchingCancellable { library.revokeToken(tokenId) }
            if (res.isSuccess) {
                val refreshed = runCatchingCancellable { library.listTokens() }.getOrNull()
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        tokens = refreshed ?: prev.tokens,
                        userMessage = "Token revoked",
                    )
                }
            } else {
                _uiState.update { prev ->
                    prev.copy(
                        busyAction = null,
                        userMessage = res.exceptionOrNull()?.message ?: "Failed to revoke token",
                    )
                }
            }
        }
    }

    fun consumeMessage() {
        _uiState.update { it.copy(userMessage = null) }
    }

    companion object {
        fun factory(library: ReadMaxingLibrary): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    CloudViewModel(library) as T
            }
    }
}
