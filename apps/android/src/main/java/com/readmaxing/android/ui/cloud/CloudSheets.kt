package com.readmaxing.android.ui.cloud

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.readmaxing.android.ui.theme.ProcessCyan
import com.readmaxing.android.ui.theme.SageGreen
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.android.ui.theme.SurfaceElevated
import com.readmaxing.android.ui.theme.SurfaceElevatedHigh
import com.readmaxing.core.AuthTokenInfo
import com.readmaxing.core.PairingCode
import com.readmaxing.core.PipelineDetail
import com.readmaxing.core.StageType
import com.readmaxing.core.WorkFailure
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FailuresBottomSheet(
    failures: List<WorkFailure>,
    isLoading: Boolean,
    error: String?,
    busyAction: String?,
    onRetry: (String) -> Unit,
    onRetryAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SurfaceElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = AmberWarning,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = "Failed Chapters (${failures.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (failures.isNotEmpty()) {
                    TextButton(
                        onClick = onRetryAll,
                        enabled = busyAction == null,
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Retry All")
                    }
                }
            }

            if (isLoading) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                }
            } else if (error != null && failures.isEmpty()) {
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = SoftError,
                )
            } else if (failures.isEmpty()) {
                Text(
                    text = "No failed chapters. Everything is processing cleanly.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(failures, key = { it.id }) { failure ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = SurfaceElevatedHigh,
                            border = BorderStroke(1.dp, SubtleDivider),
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
                                            text = "${failure.novelTitle} · Ch. ${failure.chapterNumber}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = listOfNotNull(
                                                failure.pipelineName,
                                                failure.failedStageType,
                                                "${failure.attemptCount} attempts",
                                                formatRelativeTime(failure.createdAt),
                                            ).joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { onRetry(failure.id) },
                                        enabled = busyAction == null,
                                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                            horizontal = 12.dp,
                                            vertical = 4.dp,
                                        ),
                                    ) {
                                        Text("Retry", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                Text(
                                    text = failure.errorMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SoftError,
                                    maxLines = 4,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesTokensBottomSheet(
    tokens: List<AuthTokenInfo>,
    isLoading: Boolean,
    error: String?,
    currentTokenId: String?,
    prefillWorkerRole: Boolean,
    generatedCode: PairingCode?,
    pairingCodeBusy: Boolean,
    busyAction: String?,
    onGenerateCode: (role: String, label: String?) -> Unit,
    onClearCode: () -> Unit,
    onRevokeToken: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedRole by remember(prefillWorkerRole) {
        mutableStateOf(if (prefillWorkerRole) "WORKER" else "ADMIN")
    }
    var labelInput by remember { mutableStateOf("") }
    var pendingRevoke by remember { mutableStateOf<AuthTokenInfo?>(null) }
    val clipboard = LocalClipboardManager.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SurfaceElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Key,
                    contentDescription = null,
                    tint = SageGreen,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = "Devices & Access Tokens",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            // Generate pairing code card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = SurfaceElevatedHigh,
                border = BorderStroke(1.dp, SubtleDivider),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Generate Pairing Code",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )

                    if (generatedCode != null) {
                        var remainingSec by remember(generatedCode.code) {
                            mutableLongStateOf(
                                (generatedCode.expiresAt - System.currentTimeMillis() / 1000L).coerceAtLeast(0L),
                            )
                        }
                        LaunchedEffect(generatedCode.code) {
                            while (remainingSec > 0L) {
                                delay(1000L)
                                remainingSec =
                                    (generatedCode.expiresAt - System.currentTimeMillis() / 1000L).coerceAtLeast(0L)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(
                                    text = generatedCode.code,
                                    style = MaterialTheme.typography.headlineSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        letterSpacing = 2.sp,
                                    ),
                                    fontWeight = FontWeight.Bold,
                                    color = SageGreen,
                                )
                                Text(
                                    text = "${generatedCode.role} · ${if (remainingSec > 0L) "Expires in ${remainingSec}s" else "Expired"}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (remainingSec > 0L) MaterialTheme.colorScheme.onSurfaceVariant else SoftError,
                                )
                            }
                            Row {
                                IconButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(generatedCode.code))
                                    },
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy code")
                                }
                                TextButton(onClick = onClearCode) {
                                    Text("New")
                                }
                            }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = selectedRole == "WORKER",
                                onClick = { selectedRole = "WORKER" },
                                label = { Text("Worker Node") },
                            )
                            FilterChip(
                                selected = selectedRole == "ADMIN",
                                onClick = { selectedRole = "ADMIN" },
                                label = { Text("Admin Device") },
                            )
                        }
                        OutlinedTextField(
                            value = labelInput,
                            onValueChange = { labelInput = it },
                            label = { Text("Optional label (e.g. Oracle VM)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = { onGenerateCode(selectedRole, labelInput.ifBlank { null }) },
                            enabled = !pairingCodeBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (pairingCodeBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text("Create $selectedRole Pairing Code")
                        }
                    }
                }
            }

            HorizontalDivider(color = SubtleDivider)

            Text(
                text = "Paired Devices (${tokens.count { !it.isRevoked }} active)",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (isLoading) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            } else if (error != null && tokens.isEmpty()) {
                Text(text = error, style = MaterialTheme.typography.bodySmall, color = SoftError)
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(tokens, key = { it.id }) { token ->
                        val isSelf = token.id == currentTokenId
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SurfaceElevatedHigh.copy(alpha = if (token.isRevoked) 0.45f else 1f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = token.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (isSelf) {
                                            Text(
                                                text = "This device",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = SageGreen,
                                            )
                                        }
                                    }
                                    Text(
                                        text = buildString {
                                            append(token.role)
                                            if (token.isRevoked) {
                                                append(" · Revoked ")
                                                append(formatRelativeTime(token.revokedAt))
                                            } else {
                                                append(" · Used ")
                                                append(formatRelativeTime(token.lastUsedAt))
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (!token.isRevoked) {
                                    TextButton(
                                        onClick = { pendingRevoke = token },
                                        enabled = busyAction == null,
                                        colors = ButtonDefaults.textButtonColors(contentColor = SoftError),
                                    ) {
                                        Text("Revoke")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val revokeTarget = pendingRevoke
    if (revokeTarget != null) {
        val isSelf = revokeTarget.id == currentTokenId
        AlertDialog(
            onDismissRequest = { pendingRevoke = null },
            title = { Text("Revoke '${revokeTarget.name}'?") },
            text = {
                Text(
                    if (isSelf) {
                        "Warning: This is your current device's token. Revoking it will immediately lock this app out until you re-pair."
                    } else {
                        "This ${revokeTarget.role} token will immediately lose access to Edge."
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRevoke = null
                        onRevokeToken(revokeTarget.id)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = SoftError),
                ) {
                    Text("Revoke")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRevoke = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PipelineDetailBottomSheet(
    detail: PipelineDetail,
    busyAction: String?,
    onRename: (name: String, description: String?) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SurfaceElevated,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = detail.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (!detail.description.isNullOrBlank()) {
                        Text(
                            text = detail.description!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row {
                    IconButton(onClick = { showRenameDialog = true }, enabled = busyAction == null) {
                        Icon(Icons.Outlined.Edit, contentDescription = "Rename pipeline")
                    }
                    IconButton(onClick = { showDeleteConfirm = true }, enabled = busyAction == null) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete pipeline",
                            tint = SoftError,
                        )
                    }
                }
            }

            HorizontalDivider(color = SubtleDivider)

            Text(
                text = "Ordered Steps (${detail.steps.size})",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            detail.steps.forEach { step ->
                val chipColor = when (step.stageType) {
                    StageType.REGEX -> Color(0xFFB39DDB)
                    StageType.AI -> SageGreen
                    StageType.TTS -> ProcessCyan
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = SurfaceElevatedHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = chipColor.copy(alpha = 0.16f),
                        ) {
                            Text(
                                text = "${step.stepOrder} · ${step.stageType.name}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = chipColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = step.stageName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            if (!step.summary.isNullOrBlank()) {
                                Text(
                                    text = step.summary!!,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRenameDialog) {
        var nextName by remember(detail.name) { mutableStateOf(detail.name) }
        var nextDesc by remember(detail.description) { mutableStateOf(detail.description.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Pipeline") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = nextName,
                        onValueChange = { nextName = it },
                        label = { Text("Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = nextDesc,
                        onValueChange = { nextDesc = it },
                        label = { Text("Description (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showRenameDialog = false
                        onRename(nextName, nextDesc.ifBlank { null })
                    },
                    enabled = nextName.isNotBlank(),
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete '${detail.name}'?") },
            text = {
                Text("This permanently deletes the pipeline, its cursors, and any R2 audio generated with it.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = SoftError),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}
