package com.readmaxing.android.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.readmaxing.android.ui.theme.ProcessCyan
import com.readmaxing.android.ui.theme.SageGreen
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.StageType
import com.readmaxing.core.chat.ChatToolCall
import com.readmaxing.core.chat.ChatUiCard
import com.readmaxing.core.chat.ProposalStatus
import com.readmaxing.core.chat.ProposedPipelineStep
import com.readmaxing.core.chat.StageDraft

@Composable
fun ToolCallAccordion(
    toolCalls: List<ChatToolCall>,
    modifier: Modifier = Modifier,
) {
    if (toolCalls.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, SubtleDivider),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Build,
                    contentDescription = null,
                    tint = ProcessCyan,
                    modifier = Modifier.size(14.dp),
                )
                val summaryLine = toolCalls.mapNotNull { it.summary?.takeIf { s -> s.isNotBlank() } }
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString(" · ")
                    ?: toolCalls.joinToString(" · ") { it.name }
                Text(
                    text = summaryLine,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse tools" else "Expand tools",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HorizontalDivider(color = SubtleDivider)
                    toolCalls.forEach { call ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = call.name + (call.summary?.let { " — $it" } ?: ""),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium,
                            )
                            if (call.arguments.isNotEmpty()) {
                                Text(
                                    text = call.arguments.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PipelineReviewCard(
    card: ChatUiCard.PipelineProposalCard,
    novelTitle: String?,
    isAdmin: Boolean,
    onApprove: (attachToNovel: Boolean) -> Unit,
    onReject: (feedback: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var attachToNovel by remember(card.proposalId, card.attachToNovel) { mutableStateOf(card.attachToNovel) }
    var expandedStepIndex by remember(card.proposalId) { mutableStateOf<Int?>(null) }
    var showRejectDialog by remember { mutableStateOf(false) }

    val canAct = card.status == ProposalStatus.PENDING || card.status == ProposalStatus.FAILED

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = when (card.status) {
                ProposalStatus.APPROVED -> SageGreen.copy(alpha = 0.6f)
                ProposalStatus.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            },
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AccountTree,
                    contentDescription = null,
                    tint = SageGreen,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${card.steps.size} stage${if (card.steps.size == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ProposalStatusBadge(status = card.status)
            }

            card.description?.takeIf { it.isNotBlank() }?.let { desc ->
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = SubtleDivider)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                card.steps.forEachIndexed { idx, step ->
                    PipelineStepPreviewRow(
                        index = idx + 1,
                        step = step,
                        expanded = expandedStepIndex == idx,
                        onToggleExpand = {
                            expandedStepIndex = if (expandedStepIndex == idx) null else idx
                        },
                    )
                }
            }

            if (canAct && !novelTitle.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Also attach to $novelTitle",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Switch(
                        checked = attachToNovel,
                        onCheckedChange = { attachToNovel = it },
                    )
                }
            }

            card.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            when (card.status) {
                ProposalStatus.CREATING -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Creating stages & pipeline on Edge…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                ProposalStatus.APPROVED -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = SageGreen,
                            modifier = Modifier.size(16.dp),
                        )
                        val detail = buildString {
                            append("Pipeline created")
                            card.createdPipelineId?.let { append(" (${it.take(8)})") }
                            if (card.createdInstanceKey != null) append(" · Attached to novel")
                        }
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = SageGreen,
                        )
                    }
                }

                ProposalStatus.REJECTED -> {
                    Text(
                        text = "Proposal rejected — nothing was created.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                ProposalStatus.PENDING, ProposalStatus.FAILED -> {
                    if (!isAdmin) {
                        Text(
                            text = "Admin device role required to create pipelines on Edge.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { showRejectDialog = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Reject")
                        }
                        Button(
                            enabled = isAdmin,
                            onClick = { onApprove(attachToNovel) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (card.status == ProposalStatus.FAILED) "Retry" else "Approve")
                        }
                    }
                }
            }
        }
    }

    if (showRejectDialog) {
        RejectFeedbackDialog(
            title = "Reject pipeline proposal?",
            onDismiss = { showRejectDialog = false },
            onConfirm = { note ->
                showRejectDialog = false
                onReject(note)
            },
        )
    }
}

@Composable
fun StageReviewCard(
    card: ChatUiCard.StageProposalCard,
    isAdmin: Boolean,
    onApprove: () -> Unit,
    onReject: (feedback: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(card.proposalId) { mutableStateOf(true) }
    var showRejectDialog by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            width = 1.dp,
            color = when (card.status) {
                ProposalStatus.APPROVED -> SageGreen.copy(alpha = 0.6f)
                ProposalStatus.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
                else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)
            },
        ),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = null,
                    tint = ProcessCyan,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = card.draft.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                StageTypeChip(typeName = card.draft.type)
                ProposalStatusBadge(status = card.status)
            }

            AnimatedVisibility(visible = expanded) {
                StageDraftDetails(draft = card.draft)
            }

            card.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            when (card.status) {
                ProposalStatus.CREATING -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("Creating stage on Edge…", style = MaterialTheme.typography.bodySmall)
                    }
                }

                ProposalStatus.APPROVED -> {
                    Text(
                        text = "Stage created" + (card.createdStageId?.let { " (${it.take(8)})" } ?: ""),
                        style = MaterialTheme.typography.bodySmall,
                        color = SageGreen,
                    )
                }

                ProposalStatus.REJECTED -> {
                    Text(
                        text = "Stage proposal rejected.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                ProposalStatus.PENDING, ProposalStatus.FAILED -> {
                    if (!isAdmin) {
                        Text(
                            text = "Admin device role required to create stages on Edge.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { showRejectDialog = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Reject")
                        }
                        Button(
                            enabled = isAdmin,
                            onClick = onApprove,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (card.status == ProposalStatus.FAILED) "Retry" else "Approve")
                        }
                    }
                }
            }
        }
    }

    if (showRejectDialog) {
        RejectFeedbackDialog(
            title = "Reject stage proposal?",
            onDismiss = { showRejectDialog = false },
            onConfirm = { note ->
                showRejectDialog = false
                onReject(note)
            },
        )
    }
}

@Composable
fun PipelineDisplayCardView(
    card: ChatUiCard.PipelineDisplayCard,
    modifier: Modifier = Modifier,
) {
    var expandedStepIndex by remember(card.pipelineId) { mutableStateOf<Int?>(null) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, SubtleDivider),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AccountTree,
                    contentDescription = null,
                    tint = ProcessCyan,
                    modifier = Modifier.size(20.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${card.steps.size} steps · ID ${card.pipelineId.take(8)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                card.attachedInstanceStatus?.let { status ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = status,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            card.description?.takeIf { it.isNotBlank() }?.let { desc ->
                Text(
                    text = desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = SubtleDivider)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                card.steps.forEachIndexed { idx, step ->
                    PipelineStepPreviewRow(
                        index = idx + 1,
                        step = step,
                        expanded = expandedStepIndex == idx,
                        onToggleExpand = {
                            expandedStepIndex = if (expandedStepIndex == idx) null else idx
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PipelineStepPreviewRow(
    index: Int,
    step: ProposedPipelineStep,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val isNew = step is ProposedPipelineStep.NewInlineStage
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "$index.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = step.displayName,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isNew) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = "NEW",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                StageTypeChip(typeName = step.stageTypeName)
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    when (step) {
                        is ProposedPipelineStep.NewInlineStage -> StageDraftDetails(draft = step.draft)
                        is ProposedPipelineStep.ExistingStageRef -> {
                            step.details?.let { StageDraftDetails(draft = it) }
                            MetaRow("Stage ID", step.stageId)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StageDraftDetails(draft: StageDraft) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (draft.stageType) {
            StageType.REGEX -> {
                draft.pattern?.let { MetaRow("Pattern", it, monospace = true, maxLines = 3) }
                draft.replacement?.let { MetaRow("Replace", it.ifEmpty { "(remove)" }, monospace = true, maxLines = 2) }
                draft.flags?.let { MetaRow("Flags", it) }
            }
            StageType.AI -> {
                draft.provider?.let { MetaRow("Provider", it) }
                draft.modelName?.let { MetaRow("Model", it) }
                draft.temperature?.let { MetaRow("Temp", it.toString()) }
                draft.systemPrompt?.takeIf { it.isNotBlank() }?.let {
                    MetaRow("System", it, maxLines = 4)
                }
                draft.userPromptTemplate?.takeIf { it.isNotBlank() }?.let {
                    MetaRow("Prompt", it, maxLines = 5)
                }
            }
            StageType.TTS -> {
                draft.engineId?.let { MetaRow("Engine", it) }
                draft.modelName?.let { MetaRow("Model", it) }
                draft.audioFormat?.let { MetaRow("Format", it) }
                draft.sampleRateHz?.let { MetaRow("Rate", "${it} Hz") }
                draft.bitrateKbps?.let { MetaRow("Bitrate", "${it} kbps") }
            }
        }
    }
}

@Composable
private fun MetaRow(
    label: String,
    value: String,
    monospace: Boolean = false,
    maxLines: Int = 2,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = if (monospace) {
                MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            } else {
                MaterialTheme.typography.bodySmall
            },
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StageTypeChip(typeName: String) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Text(
            text = typeName.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun ProposalStatusBadge(status: ProposalStatus) {
    val (label, containerColor, contentColor) = when (status) {
        ProposalStatus.PENDING -> Triple(
            "Review",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        ProposalStatus.CREATING -> Triple(
            "Creating",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        ProposalStatus.APPROVED -> Triple(
            "Approved",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        ProposalStatus.REJECTED -> Triple(
            "Rejected",
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ProposalStatus.FAILED -> Triple(
            "Failed",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun RejectFeedbackDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (feedback: String?) -> Unit,
) {
    var feedback by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Optionally tell the assistant what you'd like changed:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = feedback,
                    onValueChange = { feedback = it },
                    placeholder = { Text("e.g., Skip TTS or use a different regex") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(feedback.trim().takeIf { it.isNotEmpty() }) }) {
                Text(if (feedback.isBlank()) "Reject" else "Reject & Revise")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
