package com.readmaxing.android.ui.cloud

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PauseCircleOutline
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.theme.ProcessCyan
import com.readmaxing.android.ui.theme.SageGreen
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.android.ui.theme.SurfaceElevated
import com.readmaxing.android.ui.theme.SurfaceElevatedHigh
import com.readmaxing.core.AiUsage
import com.readmaxing.core.CloudCursor
import com.readmaxing.core.CloudCursorsSnapshot
import com.readmaxing.core.CloudOverview
import com.readmaxing.core.CloudRange
import com.readmaxing.core.CloudStorage
import com.readmaxing.core.CloudUsage
import com.readmaxing.core.CloudWorkers
import com.readmaxing.core.InstanceStatus
import com.readmaxing.core.LocalStorageStats
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.RecentActivityItem
import com.readmaxing.core.StageSummary
import com.readmaxing.core.StageType
import com.readmaxing.core.WorkerNode
import kotlinx.coroutines.delay
import java.util.Locale

private val CardShape = RoundedCornerShape(14.dp)
private val CardBorder = BorderStroke(1.dp, SubtleDivider)
private val PurpleAccent = Color(0xFFB39DDB)

@Composable
fun CloudTopBarActions(
    state: CloudUiState,
    onToggleAutoRefresh: () -> Unit,
    onOpenTokens: () -> Unit,
    onRefresh: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Live Edge status pill
        val isOnline = state.healthLatencyMs != null && state.healthError == null
        val dotColor = when {
            isOnline -> SageGreen
            state.healthError != null -> SoftError
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val statusLabel = when {
            state.healthLatencyMs != null -> "${state.healthLatencyMs}ms"
            state.healthError != null -> "Offline"
            else -> "Edge"
        }
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = SurfaceElevated,
            border = CardBorder,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        IconButton(onClick = onToggleAutoRefresh) {
            Icon(
                imageVector = Icons.Outlined.Sync,
                contentDescription = if (state.autoRefreshEnabled) "Disable 15s auto-refresh" else "Enable 15s auto-refresh",
                tint = if (state.autoRefreshEnabled) ProcessCyan else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onOpenTokens) {
            Icon(
                imageVector = Icons.Outlined.Key,
                contentDescription = "Devices and tokens",
            )
        }
        IconButton(onClick = onRefresh, enabled = !state.isRefreshing) {
            Icon(
                imageVector = Icons.Outlined.Refresh,
                contentDescription = "Refresh cloud telemetry",
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudTabContent(
    viewModel: CloudViewModel,
    onOpenCreatePipeline: () -> Unit,
    onOpenCreateStage: () -> Unit,
    onShowSnackbar: (String) -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(state.userMessage) {
        val msg = state.userMessage
        if (msg != null) {
            onShowSnackbar(msg)
            viewModel.consumeMessage()
        }
    }

    // Lifecycle-aware 15s auto-refresh while the Cloud tab is composed
    LaunchedEffect(state.autoRefreshEnabled) {
        if (!state.autoRefreshEnabled) return@LaunchedEffect
        while (true) {
            delay(15_000L)
            viewModel.refresh(forceUsageRefresh = false)
        }
    }

    var showClearAiCacheConfirm by remember { mutableStateOf(false) }
    var showClearLocalAudioConfirm by remember { mutableStateOf(false) }
    var pendingDeleteStage by remember { mutableStateOf<StageSummary?>(null) }

    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = { viewModel.refresh(forceUsageRefresh = true) },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Health & KPI Strip + Failure alert banner
            item(key = "health_strip") {
                HealthKpiStrip(
                    overview = state.overview,
                    onOpenFailures = viewModel::openFailuresSheet,
                )
            }

            // 2. Unified Cloud Usage Card (single interactive chart)
            item(key = "cloud_usage") {
                CloudUsageCard(
                    selectedRange = state.selectedRange,
                    selectedMetric = state.selectedUsageMetric,
                    usage = state.usage,
                    error = state.usageError,
                    onSelectRange = viewModel::selectRange,
                    onSelectMetric = viewModel::selectUsageMetric,
                )
            }

            // 3. Active Workers Table Card
            item(key = "workers") {
                WorkersTableCard(
                    workers = state.workers,
                    error = state.workersError,
                    onPairWorker = { viewModel.openTokensSheet(prefillWorkerPair = true) },
                )
            }

            // 4. AI Usage Card
            item(key = "ai_usage") {
                AiUsageCard(
                    aiUsage = state.aiUsage,
                    error = state.aiError,
                    busy = state.busyAction == "ai_cache",
                    onClearCacheClick = { showClearAiCacheConfirm = true },
                )
            }

            // 5. Processing Queue & Cursors Card
            item(key = "queue_cursors") {
                ProcessingQueueCard(
                    cursors = state.cursors,
                    error = state.cursorsError,
                    busyAction = state.busyAction,
                    onTriggerFeeder = viewModel::triggerFeeder,
                    onActivateCursor = viewModel::activateCursor,
                    onPauseCursor = viewModel::pauseCursor,
                )
            }

            // 6. Pipelines & Stages Card
            item(key = "pipelines_stages") {
                PipelinesStagesCard(
                    pipelines = state.pipelines,
                    stages = state.stages,
                    stagesError = state.stagesError,
                    busyAction = state.busyAction,
                    onOpenCreatePipeline = onOpenCreatePipeline,
                    onOpenCreateStage = onOpenCreateStage,
                    onSelectPipeline = { viewModel.openPipelineDetail(it.id) },
                    onDeleteStageClick = { pendingDeleteStage = it },
                )
            }

            // 7. Storage Card (R2 + D1 + On-Device)
            item(key = "storage") {
                StorageOverviewCard(
                    storage = state.storage,
                    localStorage = state.localStorage,
                    error = state.storageError,
                    busyAction = state.busyAction,
                    onPurgeExpired = viewModel::purgeExpiredEdgeStorage,
                    onClearLocalAudioClick = { showClearLocalAudioConfirm = true },
                )
            }

            // 8. Recent Activity Card
            item(key = "activity") {
                RecentActivityCard(
                    items = state.activity,
                    error = state.activityError,
                )
            }
        }
    }

    // ── Secondary Operational Bottom Sheets & Confirm Dialogs ────────────────

    if (state.showFailuresSheet) {
        FailuresBottomSheet(
            failures = state.failures,
            isLoading = state.failuresLoading,
            error = state.failuresError,
            busyAction = state.busyAction,
            onRetry = viewModel::retryFailure,
            onRetryAll = viewModel::retryAllFailures,
            onDismiss = viewModel::dismissFailuresSheet,
        )
    }

    if (state.showTokensSheet) {
        DevicesTokensBottomSheet(
            tokens = state.tokens,
            isLoading = state.tokensLoading,
            error = state.tokensError,
            currentTokenId = state.currentTokenId,
            prefillWorkerRole = state.prefillWorkerPairing,
            generatedCode = state.generatedPairingCode,
            pairingCodeBusy = state.pairingCodeBusy,
            busyAction = state.busyAction,
            onGenerateCode = viewModel::generatePairingCode,
            onClearCode = viewModel::clearGeneratedPairingCode,
            onRevokeToken = viewModel::revokeToken,
            onDismiss = viewModel::dismissTokensSheet,
        )
    }

    val detail = state.selectedPipelineDetail
    if (detail != null) {
        PipelineDetailBottomSheet(
            detail = detail,
            busyAction = state.busyAction,
            onRename = { name, desc -> viewModel.renamePipeline(detail.id, name, desc) },
            onDelete = { viewModel.deletePipeline(detail.id) },
            onDismiss = viewModel::dismissPipelineDetail,
        )
    }

    if (showClearAiCacheConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAiCacheConfirm = false },
            title = { Text("Clear all AI cache?") },
            text = {
                Text("This deletes all cached AI stage outputs on Edge. Future chapters or downloads will re-run AI models.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearAiCacheConfirm = false
                        viewModel.clearAiCache()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = SoftError),
                ) {
                    Text("Clear Cache")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAiCacheConfirm = false }) { Text("Cancel") }
            },
        )
    }

    if (showClearLocalAudioConfirm) {
        AlertDialog(
            onDismissRequest = { showClearLocalAudioConfirm = false },
            title = { Text("Clear downloaded audio?") },
            text = {
                Text("Deletes offline audio files stored on this device. Cloud R2 copies are not affected.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearLocalAudioConfirm = false
                        viewModel.clearLocalAudioCache()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = SoftError),
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearLocalAudioConfirm = false }) { Text("Cancel") }
            },
        )
    }

    val stageToDelete = pendingDeleteStage
    if (stageToDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteStage = null },
            title = { Text("Delete stage '${stageToDelete.name}'?") },
            text = {
                Text("Stages still referenced by an existing pipeline cannot be deleted until that pipeline is removed.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteStage = null
                        viewModel.deleteStage(stageToDelete)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = SoftError),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteStage = null }) { Text("Cancel") }
            },
        )
    }
}

// ── 1. Health & KPI Strip ────────────────────────────────────────────────────

@Composable
private fun HealthKpiStrip(
    overview: CloudOverview?,
    onOpenFailures: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val workersVal = overview?.let { "${it.workersOnline}/${it.workersTotal}" } ?: "—"
            val workersAccent = when {
                overview == null -> MaterialTheme.colorScheme.onSurface
                overview.workersProcessing > 0 -> ProcessCyan
                overview.workersOnline > 0 -> SageGreen
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            KpiTile(
                label = "Workers",
                value = workersVal,
                accent = workersAccent,
                modifier = Modifier.weight(1f),
            )

            val queueVal = overview?.let { "${it.inFlight}/${it.windowSize}" } ?: "—"
            KpiTile(
                label = "Queue",
                value = queueVal,
                accent = if ((overview?.inFlight ?: 0) > 0) ProcessCyan else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )

            val failures = overview?.failuresCount ?: 0
            KpiTile(
                label = "Failures",
                value = overview?.failuresCount?.toString() ?: "—",
                accent = if (failures > 0) AmberWarning else SageGreen,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenFailures),
            )

            val cronVal = overview?.cronFeeder?.let {
                formatRelativeTime(it.ranAt, overview.serverTime)
            } ?: "—"
            KpiTile(
                label = "Cron",
                value = cronVal,
                accent = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
        }

        if (overview != null && overview.failuresCount > 0) {
            Surface(
                onClick = onOpenFailures,
                shape = RoundedCornerShape(12.dp),
                color = AmberWarningContainer,
                border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = AmberWarning,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "${overview.failuresCount} failed chapter${if (overview.failuresCount == 1) "" else "s"} need attention",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = AmberWarning,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Inspect",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AmberWarning,
                        )
                        Icon(
                            imageVector = Icons.Outlined.ChevronRight,
                            contentDescription = null,
                            tint = AmberWarning,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun KpiTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SurfaceElevated,
        border = CardBorder,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ── 2. Unified Cloud Usage Card ──────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudUsageCard(
    selectedRange: CloudRange,
    selectedMetric: UsageMetricKind,
    usage: CloudUsage?,
    error: String?,
    onSelectRange: (CloudRange) -> Unit,
    onSelectMetric: (UsageMetricKind) -> Unit,
) {
    CloudCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Cloud Usage",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            SingleChoiceSegmentedButtonRow {
                CloudRange.entries.forEachIndexed { index, range ->
                    SegmentedButton(
                        selected = selectedRange == range,
                        onClick = { onSelectRange(range) },
                        shape = SegmentedButtonDefaults.itemShape(index, CloudRange.entries.size),
                        icon = {},
                        label = {
                            Text(
                                text = range.label,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UsageMetricKind.entries.forEach { metric ->
                val accent = accentForMetric(metric)
                FilterChip(
                    selected = selectedMetric == metric,
                    onClick = { onSelectMetric(metric) },
                    label = { Text(metric.label, style = MaterialTheme.typography.labelMedium) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = accent.copy(alpha = 0.16f),
                        selectedLabelColor = accent,
                    ),
                )
            }
        }

        val series = when (selectedMetric) {
            UsageMetricKind.WORKERS -> usage?.workers
            UsageMetricKind.D1_WRITES -> usage?.d1Writes
            UsageMetricKind.D1_READS -> usage?.d1Reads
            UsageMetricKind.QUEUES -> usage?.queues
            UsageMetricKind.R2_OPS -> usage?.r2Ops
        }
        val accent = accentForMetric(selectedMetric)

        if (series != null) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = formatCompactCount(series.total),
                        style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                        color = accent,
                    )
                    Text(
                        text = series.unit,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                if (!series.secondaryValue.isNullOrBlank()) {
                    Text(
                        text = series.secondaryValue!!,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            UsageTimeSeriesChart(
                points = series.points,
                isHourly = usage?.bucketInterval == "hour",
                accentColor = accent,
                unitLabel = series.unit,
                secondaryLabel = series.secondaryLabel,
            )

            if (usage != null && usage.isFallback) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = SurfaceElevatedHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (usage.analyticsConfigured) {
                            "Showing D1 fallback (${usage.warning ?: "Analytics unavailable"})"
                        } else {
                            "D1 activity mode · Add CF_ANALYTICS_API_TOKEN for full Cloudflare telemetry"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
        } else if (error != null) {
            SectionErrorRow(error)
        } else {
            SectionPlaceholderRow("Loading usage telemetry…")
        }
    }
}

// ── 3. Active Workers Table Card ─────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkersTableCard(
    workers: CloudWorkers?,
    error: String?,
    onPairWorker: () -> Unit,
) {
    var expandedWorkerId by rememberSaveable { mutableStateOf<String?>(null) }

    CloudCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Workers",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                val list = workers?.workers.orEmpty()
                val onlineCount = list.count { it.online }
                val avgList = list.mapNotNull { it.avgChapterMs }
                val overallAvg = if (avgList.isNotEmpty()) avgList.average().toLong() else null
                Text(
                    text = if (list.isEmpty()) {
                        "No worker nodes registered yet"
                    } else {
                        "$onlineCount online · ${formatDurationMs(overallAvg)} avg/ch"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(
                onClick = onPairWorker,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Text("Pair", style = MaterialTheme.typography.labelMedium)
            }
        }

        val list = workers?.workers.orEmpty()
        if (error != null && list.isEmpty()) {
            SectionErrorRow(error)
        } else if (list.isEmpty()) {
            SectionPlaceholderRow("Pair a compute worker to see live CPU, RAM, models, and chapter timings.")
        } else {
            // Compact table header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Worker",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1.9f),
                )
                Text(
                    text = "Avg/Ch",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(0.95f),
                )
                Text(
                    text = "Done",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(0.75f),
                )
                Text(
                    text = "Uptime",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(0.95f),
                )
            }

            HorizontalDivider(color = SubtleDivider)

            list.forEachIndexed { idx, worker ->
                val isExpanded = expandedWorkerId == worker.tokenId
                WorkerTableRow(
                    worker = worker,
                    serverTime = workers?.serverTime ?: (System.currentTimeMillis() / 1000L),
                    expanded = isExpanded,
                    onToggle = {
                        expandedWorkerId = if (isExpanded) null else worker.tokenId
                    },
                )
                if (idx < list.lastIndex) {
                    HorizontalDivider(color = SubtleDivider.copy(alpha = 0.6f))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkerTableRow(
    worker: WorkerNode,
    serverTime: Long,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val dotColor = when {
        !worker.online -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        worker.state == "PROCESSING" -> ProcessCyan
        else -> SageGreen
    }
    val subLine = when {
        !worker.online -> "Offline ${formatRelativeTime(worker.lastHeartbeatAt, serverTime)}"
        worker.currentJob != null -> {
            val job = worker.currentJob!!
            "Ch. ${job.chapterNumber}${job.stageType?.let { " · $it" } ?: ""}"
        }
        else -> worker.state.lowercase().replaceFirstChar { it.uppercase() }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 8.dp, horizontal = 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1.9f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = worker.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (worker.online && worker.state == "PROCESSING") ProcessCyan else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = formatDurationMs(worker.avgChapterMs),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                modifier = Modifier.weight(0.95f),
            )
            Text(
                text = worker.chaptersCompleted.toString(),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(0.75f),
            )
            Text(
                text = formatUptimeSeconds(worker.uptimeSeconds),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.95f),
            )
        }

        AnimatedVisibility(visible = expanded) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = SurfaceElevatedHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val job = worker.currentJob
                    if (job != null) {
                        val elapsedSec = job.startedAt?.let { (serverTime - it).coerceAtLeast(0L) }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = ProcessCyan.copy(alpha = 0.14f),
                        ) {
                            Text(
                                text = listOfNotNull(
                                    job.novelTitle ?: job.novelId,
                                    "Ch. ${job.chapterNumber}",
                                    job.stageType,
                                    elapsedSec?.let { "${it}s" },
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = ProcessCyan,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            )
                        }
                    }

                    // CPU & RAM bars
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (worker.cpuPercent != null) {
                            MetricSlimBar(
                                label = "CPU ${String.format(Locale.US, "%.0f%%", worker.cpuPercent)}",
                                fraction = (worker.cpuPercent!! / 100.0).toFloat().coerceIn(0f, 1f),
                                color = ProcessCyan,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (worker.memoryUsedMb != null && worker.memoryTotalMb != null && worker.memoryTotalMb!! > 0) {
                            val memFrac = worker.memoryUsedMb!!.toFloat() / worker.memoryTotalMb!!.toFloat()
                            MetricSlimBar(
                                label = "RAM ${worker.memoryUsedMb}/${worker.memoryTotalMb} MB",
                                fraction = memFrac.coerceIn(0f, 1f),
                                color = SageGreen,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }

                    // Throughput & stats row
                    Text(
                        text = buildString {
                            append("24h: ${worker.chaptersLast24h} ch")
                            append(" (${String.format(Locale.US, "%.1f", worker.chaptersPerHour)} ch/hr)")
                            append(" · 24h avg: ${formatDurationMs(worker.recentAvgChapterMs)}")
                            if (worker.chaptersFailed > 0) {
                                append(" · Failed: ${worker.chaptersFailed}")
                            }
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (worker.loadedModels.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            worker.loadedModels.forEach { model ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = SageGreen.copy(alpha = 0.14f),
                                ) {
                                    Text(
                                        text = model,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SageGreen,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }

                    val hostMeta = listOfNotNull(
                        worker.hostname,
                        listOfNotNull(worker.platform, worker.arch).joinToString("/").ifBlank { null },
                        worker.cpuCores?.let { "${it}c" },
                        "hb ${formatRelativeTime(worker.lastHeartbeatAt, serverTime)}",
                    ).joinToString(" · ")
                    if (hostMeta.isNotBlank()) {
                        Text(
                            text = hostMeta,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricSlimBar(
    label: String,
    fraction: Float,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = color,
            trackColor = SubtleDivider,
        )
    }
}

// ── 4. AI Usage Card ─────────────────────────────────────────────────────────

@Composable
private fun AiUsageCard(
    aiUsage: AiUsage?,
    error: String?,
    busy: Boolean,
    onClearCacheClick: () -> Unit,
) {
    CloudCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = SageGreen,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "AI Usage",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (aiUsage != null) {
                val pct = (aiUsage.cacheHitRate * 100.0).toInt()
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SageGreen.copy(alpha = 0.16f),
                ) {
                    Text(
                        text = "$pct% cached",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        color = SageGreen,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
        }

        if (aiUsage == null && error != null) {
            SectionErrorRow(error)
        } else if (aiUsage == null) {
            SectionPlaceholderRow("Loading AI telemetry…")
        } else {
            // 3-column KPI strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AiKpiCell(
                    label = "Tokens",
                    value = formatCompactCount(aiUsage.totalTokens),
                    sub = "${formatCompactCount(aiUsage.inputTokens)} in / ${formatCompactCount(aiUsage.outputTokens)} out",
                    modifier = Modifier.weight(1f),
                )
                AiKpiCell(
                    label = "Requests",
                    value = aiUsage.totalRequests.toString(),
                    sub = "${aiUsage.cachedRequests} cached${if (aiUsage.errorCount > 0) " · ${aiUsage.errorCount} err" else ""}",
                    modifier = Modifier.weight(1f),
                )
                AiKpiCell(
                    label = "Est. Cost",
                    value = formatUsd(aiUsage.estimatedCostUsd),
                    sub = aiUsage.avgLatencyMs?.let { "${formatDurationMs(it)} avg" } ?: "—",
                    modifier = Modifier.weight(1f),
                )
            }

            if (aiUsage.byModel.isNotEmpty()) {
                val maxModelTokens = aiUsage.byModel.maxOf { it.totalTokens }.coerceAtLeast(1L)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    aiUsage.byModel.forEach { m ->
                        val isGemini = m.provider.equals("gemini", ignoreCase = true)
                        val providerColor = if (isGemini) ProcessCyan else SageGreen
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = providerColor.copy(alpha = 0.16f),
                                    ) {
                                        Text(
                                            text = if (isGemini) "Gemini" else "CF AI",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = providerColor,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                        )
                                    }
                                    Text(
                                        text = m.model,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "${formatCompactCount(m.totalTokens)} tok · ${m.requests} req",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (m.totalTokens.toFloat() / maxModelTokens.toFloat()).coerceIn(0.04f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = providerColor,
                                trackColor = SubtleDivider,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = SubtleDivider)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Cache: ${aiUsage.cacheEntryCount} entries · ${formatBytes(aiUsage.cacheTotalBytes)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = onClearCacheClick,
                    enabled = !busy && aiUsage.cacheEntryCount > 0,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("Clear Cache", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun AiKpiCell(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = SurfaceElevatedHigh,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// ── 5. Processing Queue & Cursors Card ───────────────────────────────────────

@Composable
private fun ProcessingQueueCard(
    cursors: CloudCursorsSnapshot?,
    error: String?,
    busyAction: String?,
    onTriggerFeeder: () -> Unit,
    onActivateCursor: (String) -> Unit,
    onPauseCursor: (String) -> Unit,
) {
    var showAllCursors by rememberSaveable { mutableStateOf(false) }

    CloudCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Processing Queue",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (cursors != null) {
                    Text(
                        text = "${cursors.inFlight} in flight · ${cursors.cursors.size}/${cursors.maxCursors} cursors",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedButton(
                onClick = onTriggerFeeder,
                enabled = busyAction == null,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            ) {
                if (busyAction == "feeder") {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text("Trigger Feeder", style = MaterialTheme.typography.labelMedium)
            }
        }

        val list = cursors?.cursors.orEmpty()
        if (error != null && list.isEmpty()) {
            SectionErrorRow(error)
        } else if (list.isEmpty()) {
            SectionPlaceholderRow("No active or queued cursors.")
        } else {
            val active = list.firstOrNull { it.status == InstanceStatus.ACTIVE }
            if (active != null) {
                val window = active.windowSize ?: cursors?.defaultWindowSize ?: 25
                val progress = if (active.totalChapters > 0) {
                    (active.completedChapters.toFloat() / active.totalChapters.toFloat()).coerceIn(0f, 1f)
                } else 0f
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ProcessCyan.copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, ProcessCyan.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = active.novelTitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${active.pipelineName} · Seek Ch. ${active.seekChapter} · ${active.inFlightChapters}/$window window",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = ProcessCyan,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { onPauseCursor(active.id) },
                                enabled = busyAction == null,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PauseCircleOutline,
                                    contentDescription = "Pause cursor",
                                    tint = ProcessCyan,
                                )
                            }
                        }
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = ProcessCyan,
                            trackColor = SubtleDivider,
                        )
                        Text(
                            text = "${active.completedChapters} / ${active.totalChapters} chapters completed",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            val others = list.filter { it.id != active?.id }
            val visibleOthers = if (showAllCursors) others else others.take(3)
            visibleOthers.forEach { cursor ->
                SecondaryCursorRow(
                    cursor = cursor,
                    busy = busyAction != null,
                    onActivate = { onActivateCursor(cursor.id) },
                    onPause = { onPauseCursor(cursor.id) },
                )
            }
            if (others.size > 3) {
                TextButton(
                    onClick = { showAllCursors = !showAllCursors },
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(if (showAllCursors) "Show fewer" else "Show all ${others.size} queued/stopped")
                }
            }
        }
    }
}

@Composable
private fun SecondaryCursorRow(
    cursor: CloudCursor,
    busy: Boolean,
    onActivate: () -> Unit,
    onPause: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = cursor.novelTitle,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${cursor.status.name} · ${cursor.pipelineName} · ${cursor.completedChapters}/${cursor.totalChapters}",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (cursor.status != InstanceStatus.COMPLETED) {
            IconButton(
                onClick = if (cursor.status == InstanceStatus.PENDING || cursor.status == InstanceStatus.STOPPED) onActivate else onPause,
                enabled = !busy,
            ) {
                Icon(
                    imageVector = if (cursor.status == InstanceStatus.ACTIVE) Icons.Outlined.PauseCircleOutline else Icons.Outlined.PlayCircleOutline,
                    contentDescription = if (cursor.status == InstanceStatus.ACTIVE) "Pause" else "Activate",
                    tint = SageGreen,
                )
            }
        }
    }
}

// ── 6. Pipelines & Stages Card ───────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PipelinesStagesCard(
    pipelines: List<PipelineSummary>,
    stages: List<StageSummary>,
    stagesError: String?,
    busyAction: String?,
    onOpenCreatePipeline: () -> Unit,
    onOpenCreateStage: () -> Unit,
    onSelectPipeline: (PipelineSummary) -> Unit,
    onDeleteStageClick: (StageSummary) -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Pipelines, 1 = Stages
    var stageFilter by rememberSaveable { mutableStateOf<String>("ALL") }

    CloudCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Pipelines & Stages",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            IconButton(
                onClick = if (selectedTab == 0) onOpenCreatePipeline else onOpenCreateStage,
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = if (selectedTab == 0) "Create pipeline" else "Create stage",
                    tint = SageGreen,
                )
            }
        }

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                icon = {},
                label = { Text("Pipelines (${pipelines.size})") },
            )
            SegmentedButton(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                icon = {},
                label = { Text("Stages (${stages.size})") },
            )
        }

        if (selectedTab == 0) {
            if (pipelines.isEmpty()) {
                SectionPlaceholderRow("No pipelines yet. Tap + to compose one.")
            } else {
                pipelines.forEachIndexed { idx, pipeline ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectPipeline(pipeline) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pipeline.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = buildString {
                                    append("${pipeline.stepCount} step${if (pipeline.stepCount == 1) "" else "s"}")
                                    if (!pipeline.description.isNullOrBlank()) {
                                        append(" · ")
                                        append(pipeline.description)
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.Outlined.ChevronRight,
                            contentDescription = "Inspect pipeline",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (idx < pipelines.lastIndex) {
                        HorizontalDivider(color = SubtleDivider.copy(alpha = 0.6f))
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("ALL" to "All", "AI" to "AI", "REGEX" to "Regex", "TTS" to "TTS").forEach { (key, label) ->
                    FilterChip(
                        selected = stageFilter == key,
                        onClick = { stageFilter = key },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }

            val filtered = if (stageFilter == "ALL") stages else stages.filter { it.type.name == stageFilter }
            if (stagesError != null && stages.isEmpty()) {
                SectionErrorRow(stagesError)
            } else if (filtered.isEmpty()) {
                SectionPlaceholderRow("No matching stages.")
            } else {
                filtered.forEachIndexed { idx, stage ->
                    val typeColor = when (stage.type) {
                        StageType.REGEX -> PurpleAccent
                        StageType.AI -> SageGreen
                        StageType.TTS -> ProcessCyan
                    }
                    val subtitle = when (stage.type) {
                        StageType.AI -> listOfNotNull(stage.provider, stage.modelName).joinToString(" · ")
                        StageType.TTS -> listOfNotNull(stage.engineId, stage.modelName, stage.audioFormat).joinToString(" · ")
                        StageType.REGEX -> stage.pattern?.let { "/$it/${stage.flags ?: "m"}" } ?: "Regex rule"
                    }.ifBlank { stage.type.name }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = typeColor.copy(alpha = 0.16f),
                            ) {
                                Text(
                                    text = stage.type.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = typeColor,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stage.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        IconButton(
                            onClick = { onDeleteStageClick(stage) },
                            enabled = busyAction == null,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Delete stage",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    if (idx < filtered.lastIndex) {
                        HorizontalDivider(color = SubtleDivider.copy(alpha = 0.6f))
                    }
                }
            }
        }
    }
}

// ── 7. Storage Overview Card ─────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StorageOverviewCard(
    storage: CloudStorage?,
    localStorage: LocalStorageStats?,
    error: String?,
    busyAction: String?,
    onPurgeExpired: () -> Unit,
    onClearLocalAudioClick: () -> Unit,
) {
    var expandTopNovels by rememberSaveable { mutableStateOf(false) }

    CloudCard {
        val d1Bytes = storage?.d1FileSizeBytes
            ?: ((storage?.d1ChaptersTextBytes ?: 0L) + (storage?.d1AiCacheBytes ?: 0L))
        val cloudTotal = (storage?.r2TotalBytes ?: 0L) + d1Bytes

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Storage",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (storage != null) "${formatBytes(cloudTotal)} cloud" else "—",
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                color = SageGreen,
            )
        }

        if (storage != null) {
            SegmentedStorageBar(
                segments = listOf(
                    StorageSegment("R2 Audio", storage.r2TotalBytes, ProcessCyan),
                    StorageSegment("D1 DB", (d1Bytes - storage.d1AiCacheBytes).coerceAtLeast(0L), SageGreen),
                    StorageSegment("AI Cache", storage.d1AiCacheBytes, AmberWarning),
                ),
            )

            HorizontalDivider(color = SubtleDivider)

            // Cloudflare R2 section
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Cloudflare R2 Audio",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    val formats = storage.r2ByFormat.joinToString(", ") { "${it.audioFormat} (${it.objectCount})" }
                    Text(
                        text = "${formatBytes(storage.r2TotalBytes)} · ${storage.r2ObjectCount} objects" +
                            if (formats.isNotBlank()) " · $formats" else "",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = onPurgeExpired,
                    enabled = busyAction == null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text("Purge Expired", style = MaterialTheme.typography.labelSmall)
                }
            }

            if (storage.r2Expiring7dCount > 0 || storage.r2ExpiredPendingCount > 0) {
                Text(
                    text = buildString {
                        if (storage.r2ExpiredPendingCount > 0) {
                            append("${storage.r2ExpiredPendingCount} expired pending cleanup")
                        }
                        if (storage.r2Expiring7dCount > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("${storage.r2Expiring7dCount} expiring within 7d (${formatBytes(storage.r2Expiring7dBytes)})")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberWarning,
                )
            }

            if (storage.r2TopNovels.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandTopNovels = !expandTopNovels }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Top novels by audio size (${storage.r2TopNovels.size})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(
                        imageVector = if (expandTopNovels) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                AnimatedVisibility(visible = expandTopNovels) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        storage.r2TopNovels.forEach { n ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = n.novelTitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${formatBytes(n.totalBytes)} (${n.objectCount})",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = SubtleDivider)

            // Cloudflare D1 section
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Cloudflare D1 Database",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = if (storage.d1FileSizeBytes != null) {
                        "DB size: ${formatBytes(storage.d1FileSizeBytes!!)} · Text: ${formatBytes(storage.d1ChaptersTextBytes)}"
                    } else {
                        "Text: ${formatBytes(storage.d1ChaptersTextBytes)} · AI cache: ${formatBytes(storage.d1AiCacheBytes)}"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val rc = storage.d1RowCounts
                    listOf(
                        "Novels" to rc.novels,
                        "Chapters" to rc.chapters,
                        "Receipts" to rc.chapterReceipts,
                        "AI Cache" to rc.aiArtifactCache,
                        "Audio" to rc.chapterAudio,
                    ).forEach { (label, count) ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = SurfaceElevatedHigh,
                        ) {
                            Text(
                                text = "$label $count",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
        } else if (error != null) {
            SectionErrorRow(error)
        } else {
            SectionPlaceholderRow("Loading cloud storage…")
        }

        // On-Device Cache section (always shown even if cloud fails)
        if (localStorage != null) {
            HorizontalDivider(color = SubtleDivider)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "On-Device Cache",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Audio: ${formatBytes(localStorage.audioBytes)} (${localStorage.audioFileCount}) · Covers: ${formatBytes(localStorage.coverBytes)} (${localStorage.coverFileCount})",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onClearLocalAudioClick,
                    enabled = busyAction == null && localStorage.audioBytes > 0L,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text("Clear Audio", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

// ── 8. Recent Activity Card ──────────────────────────────────────────────────

@Composable
private fun RecentActivityCard(
    items: List<RecentActivityItem>,
    error: String?,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    CloudCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Recent Completions",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (items.size > 5) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(if (expanded) "Show 5" else "Show ${items.size}")
                }
            }
        }

        if (error != null && items.isEmpty()) {
            SectionErrorRow(error)
        } else if (items.isEmpty()) {
            SectionPlaceholderRow("No recent chapter completions yet.")
        } else {
            val visible = if (expanded) items else items.take(5)
            visible.forEachIndexed { idx, item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (item.failed) Icons.Outlined.ErrorOutline else Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = if (item.failed) SoftError else SageGreen,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${item.novelTitle} · Ch. ${item.chapterNumber}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = listOfNotNull(
                                item.pipelineName,
                                item.workerName,
                                item.durationMs?.let { formatDurationMs(it) },
                                item.audioSizeBytes?.let { formatBytes(it) },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = formatRelativeTime(item.completedAt),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (idx < visible.lastIndex) {
                    HorizontalDivider(color = SubtleDivider.copy(alpha = 0.55f))
                }
            }
        }
    }
}

// ── Shared Card Primitives ───────────────────────────────────────────────────

@Composable
private fun CloudCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        shape = CardShape,
        color = SurfaceElevated,
        border = CardBorder,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun SectionPlaceholderRow(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SectionErrorRow(error: String) {
    Text(
        text = error,
        style = MaterialTheme.typography.bodySmall,
        color = SoftError,
    )
}
