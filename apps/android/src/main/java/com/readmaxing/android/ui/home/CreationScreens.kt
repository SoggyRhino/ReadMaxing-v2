package com.readmaxing.android.ui.home

import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.StageSummary
import com.readmaxing.core.StageType
import java.io.File
import kotlin.math.abs

private val TtsEngineModels = linkedMapOf(
    "kokoro" to listOf("kokoro-v1.0", "kokoro-v0.19"),
    "piper" to listOf("en_US-lessac-medium", "en_US-amy-medium"),
    "openai-tts" to listOf("gpt-4o-mini-tts", "tts-1", "tts-1-hd"),
)

private val TtsAudioFormats = listOf("opus", "mp3", "wav", "aac")

private data class SelectedEpubInfo(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long?,
    val mimeType: String?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportEpubRoute(
    viewModel: HomeViewModel,
    onNavigateBack: () -> Unit,
) {
    val context = LocalContext.current

    var selectedFile by remember { mutableStateOf<SelectedEpubInfo?>(null) }
    var uploadToCloud by remember { mutableStateOf(true) }
    var simplifyHtml by remember { mutableStateOf(true) }

    val openEpubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            selectedFile = resolveEpubInfo(context, uri)
        }
    }

    val launchPicker = {
        openEpubLauncher.launch(
            arrayOf("application/epub+zip", "application/octet-stream"),
        )
    }

    Scaffold(
        containerColor = PitchBlack,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Import EPUB", fontWeight = FontWeight.SemiBold) },
            )
        },
        bottomBar = {
            Surface(color = PitchBlack) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding(),
                ) {
                    HorizontalDivider(color = SubtleDivider)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Button(
                            enabled = selectedFile != null,
                            shape = RoundedCornerShape(999.dp),
                            onClick = {
                                val file = selectedFile ?: return@Button
                                viewModel.importEpub(
                                    openInputStream = { context.contentResolver.openInputStream(file.uri) },
                                    simplifyHtml = simplifyHtml,
                                    pipelineId = null,
                                    startCursorImmediately = false,
                                )
                                onNavigateBack()
                            },
                        ) {
                            Text("Continue")
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val file = selectedFile
            if (file == null) {
                Surface(
                    onClick = launchPicker,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.UploadFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier
                                    .padding(14.dp)
                                    .size(28.dp),
                            )
                        }
                        Text(
                            text = "Choose EPUB file",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Tap to select an .epub book from your device",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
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
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier
                                        .padding(10.dp)
                                        .size(24.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = file.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val metaParts = buildList {
                                    file.sizeBytes?.let { add(formatFileSize(it)) }
                                    add("EPUB")
                                }.joinToString(" · ")
                                Text(
                                    text = metaParts,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = launchPicker) {
                                Text("Change")
                            }
                        }
                        file.mimeType?.takeIf { it.isNotBlank() }?.let { mime ->
                            Text(
                                text = "Type: $mime",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text("Upload to Cloud", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Sync parsed chapters and cover to Edge",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = uploadToCloud, onCheckedChange = { uploadToCloud = it })
                    }
                    HorizontalDivider(
                        color = SubtleDivider,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text("Simplify chapter HTML", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "Strip extra markup for cleaner reading & processing",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = simplifyHtml, onCheckedChange = { simplifyHtml = it })
                    }
                }
            }
        }
    }
}

private enum class PipelineSelectionMode {
    USE,
    CREATE,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateInstanceRoute(
    viewModel: HomeViewModel,
    onNavigateBack: () -> Unit,
    onOpenCreatePipeline: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var selectedNovel by remember(state.novels) { mutableStateOf(state.novels.firstOrNull()) }
    var pipelineMode by remember { mutableStateOf(PipelineSelectionMode.USE) }
    var selectedPipeline by remember { mutableStateOf<PipelineSummary?>(null) }
    var startImmediately by remember { mutableStateOf(true) }

    var showNovelPopover by remember { mutableStateOf(false) }
    var showPipelinePopover by remember { mutableStateOf(false) }
    var expandedPipelineId by remember { mutableStateOf<String?>(null) }

    val anyPopoverOpen = showNovelPopover || showPipelinePopover

    BackHandler(enabled = anyPopoverOpen) {
        showNovelPopover = false
        showPipelinePopover = false
    }

    val blurModifier = if (anyPopoverOpen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.blur(6.dp)
    } else {
        Modifier
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = PitchBlack,
            modifier = blurModifier,
            topBar = {
                if (selectedNovel == null) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                        navigationIcon = {
                            IconButton(onClick = onNavigateBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        },
                        title = { Text("Create Instance", fontWeight = FontWeight.SemiBold) },
                    )
                }
            },
            bottomBar = {
                Surface(color = PitchBlack) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding(),
                    ) {
                        HorizontalDivider(color = SubtleDivider)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                enabled = selectedNovel != null,
                                shape = RoundedCornerShape(999.dp),
                                onClick = {
                                    val novel = selectedNovel ?: return@Button
                                    val chosenPipeline = if (pipelineMode == PipelineSelectionMode.USE) {
                                        selectedPipeline
                                    } else {
                                        null
                                    }
                                    viewModel.createInstance(
                                        novelId = novel.id,
                                        pipelineId = chosenPipeline?.id,
                                        startImmediately = chosenPipeline != null && startImmediately,
                                    )
                                    onNavigateBack()
                                },
                            ) {
                                Text("Create")
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = innerPadding.calculateBottomPadding())
                    .verticalScroll(rememberScrollState()),
            ) {
                val novel = selectedNovel
                if (novel == null) {
                    Text(
                        text = "No novels found on Edge yet. Import an EPUB first or sync from Cloud.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(top = innerPadding.calculateTopPadding())
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                } else {
                    NovelOverviewHeader(
                        title = novel.title,
                        author = novel.author,
                        subtitle = "${novel.chapterCount} chapters",
                        localCoverPath = novel.localCoverPath,
                        onNavigateBack = onNavigateBack,
                        topBarActions = {
                            IconButton(onClick = { showNovelPopover = true }) {
                                Icon(
                                    imageVector = Icons.Outlined.SwapHoriz,
                                    contentDescription = "Change novel",
                                )
                            }
                        },
                        coverClickAction = { showNovelPopover = true },
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("Pipeline", style = MaterialTheme.typography.titleSmall)
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = pipelineMode == PipelineSelectionMode.USE,
                                onClick = { pipelineMode = PipelineSelectionMode.USE },
                                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            ) {
                                Text("Use")
                            }
                            SegmentedButton(
                                selected = pipelineMode == PipelineSelectionMode.CREATE,
                                onClick = { pipelineMode = PipelineSelectionMode.CREATE },
                                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            ) {
                                Text("Create")
                            }
                        }

                        if (pipelineMode == PipelineSelectionMode.USE) {
                            SelectablePill(
                                title = selectedPipeline?.name ?: "Raw text (no pipeline)",
                                subtitle = selectedPipeline?.description,
                                onClick = { showPipelinePopover = true },
                            )

                            if (selectedPipeline != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Start processing immediately",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Switch(
                                        checked = startImmediately,
                                        onCheckedChange = { startImmediately = it },
                                    )
                                }
                            }
                        } else {
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(20.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "Build a new pipeline first, then return here to attach it to this novel.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    OutlinedButton(
                                        shape = RoundedCornerShape(999.dp),
                                        onClick = {
                                            pipelineMode = PipelineSelectionMode.USE
                                            onOpenCreatePipeline()
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.AccountTree,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Create new pipeline")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        LoosePopoverOverlay(
            visible = showNovelPopover,
            onDismiss = { showNovelPopover = false },
        ) {
            state.novels.forEach { novel: NovelSummary ->
                val isSelected = selectedNovel?.id == novel.id
                Surface(
                    onClick = {
                        selectedNovel = novel
                        showNovelPopover = false
                    },
                    shape = RoundedCornerShape(20.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = novel.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!novel.author.isNullOrBlank()) {
                            Text(
                                text = novel.author.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        LoosePopoverOverlay(
            visible = showPipelinePopover,
            onDismiss = { showPipelinePopover = false },
        ) {
            Surface(
                onClick = {
                    selectedPipeline = null
                    showPipelinePopover = false
                },
                shape = RoundedCornerShape(20.dp),
                color = if (selectedPipeline == null) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Raw text (no pipeline)",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }

            state.pipelines.forEach { pipeline ->
                val isExpanded = expandedPipelineId == pipeline.id
                val isSelected = selectedPipeline?.id == pipeline.id
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    expandedPipelineId = if (isExpanded) null else pipeline.id
                                }
                                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = pipeline.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (isExpanded) "Collapse" else "Expand",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            IconButton(
                                onClick = {
                                    selectedPipeline = pipeline
                                    showPipelinePopover = false
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Select ${pipeline.name}",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        AnimatedVisibility(visible = isExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (!pipeline.description.isNullOrBlank()) {
                                    Text(
                                        text = pipeline.description.orEmpty(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (pipeline.steps.isNotEmpty()) {
                                    pipeline.steps.forEach { step ->
                                        val typeLabel = when (step.type) {
                                            StageType.AI -> "AI"
                                            StageType.REGEX -> "Regex"
                                            StageType.TTS -> "TTS"
                                        }
                                        Text(
                                            text = " - ${step.name} ($typeLabel)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                } else {
                                    val countLabel = if (pipeline.stepCount == 1) "1 stage" else "${pipeline.stepCount} stages"
                                    Text(
                                        text = countLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                onClick = {
                    showPipelinePopover = false
                    onOpenCreatePipeline()
                },
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("New", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatePipelineWizardRoute(
    viewModel: HomeViewModel,
    onNavigateBack: () -> Unit,
    onOpenCreateStage: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.loadStages()
    }

    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var selectedStages by remember { mutableStateOf<List<StageSummary>>(emptyList()) }
    var expandedSelectedId by remember { mutableStateOf<String?>(null) }

    var showStagePopover by remember { mutableStateOf(false) }
    var expandedPopoverStageId by remember { mutableStateOf<String?>(null) }
    var pendingReplaceTtsStage by remember { mutableStateOf<StageSummary?>(null) }

    var draggingStageId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    fun normalizeStageOrder(stages: List<StageSummary>): List<StageSummary> {
        val nonTts = stages.filter { it.type != StageType.TTS }
        val tts = stages.lastOrNull { it.type == StageType.TTS }
        return if (tts != null) nonTts + tts else nonTts
    }

    fun addStageWithTtsRule(stage: StageSummary) {
        if (stage.type == StageType.TTS && selectedStages.any { it.type == StageType.TTS }) {
            pendingReplaceTtsStage = stage
            showStagePopover = false
        } else {
            selectedStages = normalizeStageOrder(selectedStages + stage)
            showStagePopover = false
        }
    }

    val availableStages = remember(state.stages, selectedStages) {
        val chosenIds = selectedStages.map { it.id }.toSet()
        state.stages.filterNot { it.id in chosenIds }
    }

    val swapThresholdPx = with(LocalDensity.current) { 56.dp.toPx() }
    val latestStages by rememberUpdatedState(selectedStages)

    BackHandler(enabled = showStagePopover) {
        showStagePopover = false
    }

    val blurModifier = if (showStagePopover && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.blur(6.dp)
    } else {
        Modifier
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = PitchBlack,
            modifier = blurModifier,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = { Text("Create Pipeline", fontWeight = FontWeight.SemiBold) },
                )
            },
            bottomBar = {
                Surface(color = PitchBlack) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .imePadding(),
                    ) {
                        HorizontalDivider(color = SubtleDivider)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            Button(
                                enabled = name.isNotBlank() && selectedStages.isNotEmpty(),
                                shape = RoundedCornerShape(999.dp),
                                onClick = {
                                    viewModel.createPipeline(
                                        name = name.trim(),
                                        description = description.trim().ifEmpty { null },
                                        steps = selectedStages,
                                    )
                                    onNavigateBack()
                                },
                            ) {
                                Text("Create")
                            }
                        }
                    }
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CleanM3TextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "Name",
                    singleLine = true,
                )
                CleanM3TextField(
                    value = description,
                    onValueChange = { description = it },
                    label = "Description",
                    minLines = 3,
                    maxLines = 5,
                )

                HorizontalDivider(
                    color = SubtleDivider,
                    modifier = Modifier.padding(vertical = 4.dp),
                )

                selectedStages.forEachIndexed { idx, stage ->
                    val isExpanded = expandedSelectedId == stage.id
                    val isDragging = draggingStageId == stage.id

                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = if (isDragging) {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        shadowElevation = if (isDragging) 8.dp else 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .zIndex(if (isDragging) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) dragOffsetY else 0f
                            },
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedSelectedId = if (isExpanded) null else stage.id
                                    }
                                    .padding(start = 8.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (stage.type != StageType.TTS) {
                                    Icon(
                                        imageVector = Icons.Default.DragHandle,
                                        contentDescription = "Drag to reorder",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .size(32.dp)
                                            .pointerInput(stage.id) {
                                                detectDragGestures(
                                                    onDragStart = {
                                                        draggingStageId = stage.id
                                                        dragOffsetY = 0f
                                                    },
                                                    onDragEnd = {
                                                        draggingStageId = null
                                                        dragOffsetY = 0f
                                                    },
                                                    onDragCancel = {
                                                        draggingStageId = null
                                                        dragOffsetY = 0f
                                                    },
                                                    onDrag = { change, dragAmount ->
                                                        change.consume()
                                                        dragOffsetY += dragAmount.y
                                                        val currentList = latestStages
                                                        val currentIdx = currentList.indexOfFirst { it.id == stage.id }
                                                        val maxNonTtsIdx = if (currentList.lastOrNull()?.type == StageType.TTS) {
                                                            currentList.lastIndex - 1
                                                        } else {
                                                            currentList.lastIndex
                                                        }
                                                        if (currentIdx != -1) {
                                                            if (dragOffsetY > swapThresholdPx && currentIdx < maxNonTtsIdx) {
                                                                val mutable = currentList.toMutableList()
                                                                val moved = mutable.removeAt(currentIdx)
                                                                mutable.add(currentIdx + 1, moved)
                                                                selectedStages = normalizeStageOrder(mutable)
                                                                dragOffsetY -= swapThresholdPx
                                                            } else if (dragOffsetY < -swapThresholdPx && currentIdx > 0) {
                                                                val mutable = currentList.toMutableList()
                                                                val moved = mutable.removeAt(currentIdx)
                                                                mutable.add(currentIdx - 1, moved)
                                                                selectedStages = normalizeStageOrder(mutable)
                                                                dragOffsetY += swapThresholdPx
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                            .padding(4.dp),
                                    )
                                } else {
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Text(
                                    text = "${idx + 1}. ${stage.name}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                ) {
                                    Text(
                                        text = stage.type.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                                Icon(
                                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (isExpanded) "Collapse" else "Expand",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            AnimatedVisibility(visible = isExpanded) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 12.dp, bottom = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    StageDetailsBlock(stage = stage)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                    ) {
                                        IconButton(
                                            onClick = {
                                                selectedStages = selectedStages.filterNot { it.id == stage.id }
                                                expandedSelectedId = null
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.DeleteOutline,
                                                contentDescription = "Remove stage",
                                                tint = MaterialTheme.colorScheme.error,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    shape = RoundedCornerShape(999.dp),
                    onClick = { showStagePopover = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add stage")
                }
            }
        }

        LoosePopoverOverlay(
            visible = showStagePopover,
            onDismiss = { showStagePopover = false },
        ) {
            if (state.isLoadingStages) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else if (availableStages.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (state.stages.isEmpty()) {
                            "No stages on Edge yet. Tap New below to create one."
                        } else {
                            "All available stages are already in this pipeline."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            } else {
                availableStages.forEach { stage ->
                    val isExpanded = expandedPopoverStageId == stage.id
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shadowElevation = 6.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedPopoverStageId = if (isExpanded) null else stage.id
                                    }
                                    .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stage.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                ) {
                                    Text(
                                        text = stage.type.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    )
                                }
                                Icon(
                                    imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (isExpanded) "Collapse" else "Expand",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                                IconButton(
                                    onClick = { addStageWithTtsRule(stage) },
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Add ${stage.name}",
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }

                            AnimatedVisibility(visible = isExpanded) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                ) {
                                    StageDetailsBlock(stage = stage)
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                onClick = {
                    showStagePopover = false
                    onOpenCreateStage()
                },
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("New", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        val pendingTts = pendingReplaceTtsStage
        if (pendingTts != null) {
            val existingTts = selectedStages.firstOrNull { it.type == StageType.TTS }
            AlertDialog(
                onDismissRequest = { pendingReplaceTtsStage = null },
                title = { Text("Replace TTS stage?") },
                text = {
                    Text(
                        "Only one TTS stage is allowed per pipeline. Replace \"${existingTts?.name ?: "existing TTS"}\" with \"${pendingTts.name}\"?",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            selectedStages = normalizeStageOrder(
                                selectedStages.filterNot { it.type == StageType.TTS } + pendingTts,
                            )
                            pendingReplaceTtsStage = null
                        },
                    ) {
                        Text("Replace")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingReplaceTtsStage = null }) {
                        Text("Cancel")
                    }
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateStageRoute(
    viewModel: HomeViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.loadAiProviders(forceRefresh = true)
    }

    var stageType by remember { mutableStateOf(StageType.AI) }
    var stageName by remember { mutableStateOf("") }

    // Regex state
    var pattern by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var flags by remember { mutableStateOf("gi") }

    // AI state
    var provider by remember { mutableStateOf("") }
    var providerExpanded by remember { mutableStateOf(false) }
    var aiModelName by remember { mutableStateOf("") }
    var aiModelExpanded by remember { mutableStateOf(false) }
    var systemPrompt by remember { mutableStateOf("") }
    var userPromptTemplate by remember { mutableStateOf("Clean up this chapter:\n\n{{content}}") }

    LaunchedEffect(state.aiProviders) {
        val providers = state.aiProviders
        if (providers.isEmpty()) {
            provider = ""
            return@LaunchedEffect
        }
        val matching = providers.firstOrNull { it.id == provider }
        if (matching == null) {
            val first = providers.first()
            provider = first.id
            aiModelName = first.models.firstOrNull()?.id.orEmpty()
        } else if (aiModelName.isBlank()) {
            aiModelName = matching.models.firstOrNull()?.id.orEmpty()
        }
    }

    // TTS state
    var engineId by remember { mutableStateOf(TtsEngineModels.keys.first()) }
    var engineExpanded by remember { mutableStateOf(false) }
    var ttsModelName by remember { mutableStateOf(TtsEngineModels.values.first().first()) }
    var ttsModelExpanded by remember { mutableStateOf(false) }
    var audioFormat by remember { mutableStateOf(TtsAudioFormats.first()) }
    var formatExpanded by remember { mutableStateOf(false) }

    val selectedProviderOption = state.aiProviders.firstOrNull { it.id == provider }

    val canSubmit = stageName.isNotBlank() && when (stageType) {
        StageType.REGEX -> pattern.isNotBlank()
        StageType.AI -> provider.isNotBlank() && aiModelName.isNotBlank() && userPromptTemplate.isNotBlank()
        StageType.TTS -> engineId.isNotBlank() && ttsModelName.isNotBlank()
    }

    Scaffold(
        containerColor = PitchBlack,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Create Stage", fontWeight = FontWeight.SemiBold) },
            )
        },
        bottomBar = {
            Surface(color = PitchBlack) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding(),
                ) {
                    HorizontalDivider(color = SubtleDivider)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Button(
                            enabled = canSubmit,
                            shape = RoundedCornerShape(999.dp),
                            onClick = {
                                when (stageType) {
                                    StageType.REGEX -> viewModel.createRegexStage(
                                        stageName.trim(),
                                        pattern,
                                        replacement,
                                        flags,
                                    )
                                    StageType.AI -> viewModel.createAiStage(
                                        stageName.trim(),
                                        provider,
                                        aiModelName.trim(),
                                        systemPrompt.trim().ifEmpty { null },
                                        userPromptTemplate,
                                        0.2,
                                    )
                                    StageType.TTS -> viewModel.createTtsStage(
                                        stageName.trim(),
                                        engineId,
                                        ttsModelName,
                                        audioFormat,
                                    )
                                }
                                onNavigateBack()
                            },
                        ) {
                            Text("Create")
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                StageType.entries.forEachIndexed { index, type ->
                    SegmentedButton(
                        selected = stageType == type,
                        onClick = { stageType = type },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = StageType.entries.size,
                        ),
                    ) {
                        Text(type.name)
                    }
                }
            }

            CleanM3TextField(
                value = stageName,
                onValueChange = { stageName = it },
                label = "Stage Name",
                singleLine = true,
            )

            when (stageType) {
                StageType.REGEX -> {
                    CleanM3TextField(
                        value = pattern,
                        onValueChange = { pattern = it },
                        label = "Regex Pattern",
                        singleLine = true,
                    )
                    CleanM3TextField(
                        value = replacement,
                        onValueChange = { replacement = it },
                        label = "Replacement",
                        singleLine = true,
                    )
                    CleanM3TextField(
                        value = flags,
                        onValueChange = { flags = it },
                        label = "Flags (e.g. gi)",
                        singleLine = true,
                    )
                }

                StageType.AI -> {
                    if (state.isLoadingAiProviders) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    val providersError = state.aiProvidersError
                    if (providersError != null && state.aiProviders.isEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = providersError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { viewModel.loadAiProviders(forceRefresh = true) }) {
                                    Text("Retry")
                                }
                            }
                        }
                    } else if (!state.isLoadingAiProviders && state.aiProviders.isEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "No AI providers are enabled on Edge. Enable one in Settings → AI Providers & Models.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(14.dp),
                            )
                        }
                    }

                    CleanDropdownField(
                        label = "Provider",
                        value = selectedProviderOption?.displayName ?: provider,
                        expanded = providerExpanded,
                        onExpandedChange = { expanded ->
                            if (state.aiProviders.isNotEmpty()) {
                                providerExpanded = expanded
                            }
                        },
                    ) {
                        state.aiProviders.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(option.displayName)
                                        Text(
                                            text = option.id,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                },
                                onClick = {
                                    provider = option.id
                                    aiModelName = option.models.firstOrNull()?.id.orEmpty()
                                    providerExpanded = false
                                },
                            )
                        }
                    }

                    val modelsForProvider = selectedProviderOption?.models.orEmpty()
                    EditableModelDropdownField(
                        label = "Model (pick or type custom ID)",
                        value = aiModelName,
                        onValueChange = { aiModelName = it },
                        expanded = aiModelExpanded,
                        onExpandedChange = { aiModelExpanded = it },
                        suggestions = modelsForProvider,
                    )

                    CleanM3TextField(
                        value = systemPrompt,
                        onValueChange = { systemPrompt = it },
                        label = "System Prompt (optional)",
                        minLines = 5,
                        maxLines = 10,
                    )

                    CleanM3TextField(
                        value = userPromptTemplate,
                        onValueChange = { userPromptTemplate = it },
                        label = "User Prompt Template",
                        minLines = 4,
                        maxLines = 8,
                    )
                }

                StageType.TTS -> {
                    CleanDropdownField(
                        label = "Engine",
                        value = engineId,
                        expanded = engineExpanded,
                        onExpandedChange = { engineExpanded = it },
                    ) {
                        TtsEngineModels.keys.forEach { engine ->
                            DropdownMenuItem(
                                text = { Text(engine) },
                                onClick = {
                                    engineId = engine
                                    ttsModelName = TtsEngineModels[engine]?.firstOrNull().orEmpty()
                                    engineExpanded = false
                                },
                            )
                        }
                    }

                    val modelsForEngine = TtsEngineModels[engineId].orEmpty()
                    CleanDropdownField(
                        label = "Model",
                        value = ttsModelName,
                        expanded = ttsModelExpanded,
                        onExpandedChange = { ttsModelExpanded = it },
                    ) {
                        modelsForEngine.forEach { model ->
                            DropdownMenuItem(
                                text = { Text(model) },
                                onClick = {
                                    ttsModelName = model
                                    ttsModelExpanded = false
                                },
                            )
                        }
                    }

                    CleanDropdownField(
                        label = "Audio Format",
                        value = audioFormat,
                        expanded = formatExpanded,
                        onExpandedChange = { formatExpanded = it },
                    ) {
                        TtsAudioFormats.forEach { format ->
                            DropdownMenuItem(
                                text = { Text(format) },
                                onClick = {
                                    audioFormat = format
                                    formatExpanded = false
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StageDetailsBlock(stage: StageSummary) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        StageMetaRow("Type", stage.type.name)
        when (stage.type) {
            StageType.AI -> {
                stage.provider?.let { StageMetaRow("Provider", it) }
                stage.modelName?.let { StageMetaRow("Model", it) }
                stage.systemPrompt?.takeIf { it.isNotBlank() }?.let {
                    StageMetaRow("System prompt", it, maxLines = 3)
                }
                stage.userPromptTemplate?.takeIf { it.isNotBlank() }?.let {
                    StageMetaRow("Prompt", it, maxLines = 3)
                }
            }

            StageType.TTS -> {
                stage.engineId?.let { StageMetaRow("Engine", it) }
                stage.modelName?.let { StageMetaRow("Model", it) }
                stage.audioFormat?.let { StageMetaRow("Format", it) }
            }

            StageType.REGEX -> {
                stage.pattern?.let { StageMetaRow("Pattern", it, maxLines = 2) }
                stage.replacement?.let { StageMetaRow("Replace", it, maxLines = 2) }
                stage.flags?.let { StageMetaRow("Flags", it) }
            }
        }
        StageMetaRow("ID", stage.id)
    }
}

@Composable
private fun StageMetaRow(
    label: String,
    value: String,
    maxLines: Int = 1,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun CleanM3TextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    modifier: Modifier = Modifier,
) {
    TextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        shape = RoundedCornerShape(16.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CleanDropdownField(
    label: String,
    value: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    menuContent: @Composable () -> Unit,
) {
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = onExpandedChange,
    ) {
        TextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
            },
            shape = RoundedCornerShape(16.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
        ) {
            menuContent()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditableModelDropdownField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    suggestions: List<com.readmaxing.core.AiModelOption>,
) {
    val trimmedQuery = value.trim()
    val filtered = remember(suggestions, trimmedQuery) {
        if (trimmedQuery.isEmpty() || suggestions.any { it.id == trimmedQuery }) {
            suggestions
        } else {
            suggestions.filter { option ->
                option.id.contains(trimmedQuery, ignoreCase = true) ||
                    (option.displayName?.contains(trimmedQuery, ignoreCase = true) == true)
            }.ifEmpty { suggestions }
        }
    }

    ExposedDropdownMenuBox(
        expanded = expanded && filtered.isNotEmpty(),
        onExpandedChange = { next ->
            if (filtered.isNotEmpty()) {
                onExpandedChange(next)
            }
        },
    ) {
        TextField(
            value = value,
            onValueChange = { next ->
                onValueChange(next)
                if (suggestions.isNotEmpty() && !expanded) {
                    onExpandedChange(true)
                }
            },
            singleLine = true,
            label = { Text(label) },
            trailingIcon = {
                if (suggestions.isNotEmpty()) {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                }
            },
            shape = RoundedCornerShape(16.dp),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
            ),
            modifier = Modifier
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(
            expanded = expanded && filtered.isNotEmpty(),
            onDismissRequest = { onExpandedChange(false) },
        ) {
            filtered.forEach { model ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(model.label)
                            if (!model.displayName.isNullOrBlank() && model.displayName != model.id) {
                                Text(
                                    text = model.id,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    onClick = {
                        onValueChange(model.id)
                        onExpandedChange(false)
                    },
                )
            }
        }
    }
}

@Composable
private fun SelectablePill(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.Default.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LoosePopoverOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.65f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .padding(horizontal = 24.dp, vertical = 48.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn() + slideInVertically { it / 6 },
                exit = fadeOut() + slideOutVertically { it / 6 },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    content()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NovelOverviewHeader(
    title: String,
    author: String?,
    subtitle: String?,
    localCoverPath: String?,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    topBarActions: @Composable RowScope.() -> Unit = {},
    coverClickAction: (() -> Unit)? = null,
) {
    val coverFile = remember(localCoverPath) {
        localCoverPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
    }
    val fallbackTint = remember(title) {
        when (abs(title.hashCode()) % 3) {
            0 -> Color(0xFF1A241C)
            1 -> Color(0xFF17222B)
            else -> Color(0xFF231D29)
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        if (coverFile != null) {
            AsyncImage(
                model = coverFile,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .alpha(0.42f)
                    .then(
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            Modifier.blur(2.dp)
                        } else {
                            Modifier
                        },
                    ),
            )
        } else {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(fallbackTint),
            )
        }

        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.30f),
                        0.65f to Color.Black.copy(alpha = 0.78f),
                        1.0f to PitchBlack,
                    ),
                ),
        )

        Column(modifier = Modifier.fillMaxWidth()) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                title = {},
                actions = topBarActions,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverThumbnail(
                    title = title,
                    localCoverPath = localCoverPath,
                    modifier = Modifier
                        .width(104.dp)
                        .height(154.dp)
                        .then(
                            if (coverClickAction != null) {
                                Modifier.clickable(onClick = coverClickAction)
                            } else {
                                Modifier
                            },
                        ),
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!author.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Edit,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = author,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (!subtitle.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AutoStories,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun resolveEpubInfo(context: android.content.Context, uri: Uri): SelectedEpubInfo {
    var displayName: String? = null
    var sizeBytes: Long? = null
    runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
            }
        }
    }
    val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
    return SelectedEpubInfo(
        uri = uri,
        displayName = displayName ?: uri.lastPathSegment ?: "Selected EPUB",
        sizeBytes = sizeBytes,
        mimeType = mimeType,
    )
}

private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
    bytes >= 1024L -> "${bytes / 1024L} KB"
    else -> "$bytes B"
}
