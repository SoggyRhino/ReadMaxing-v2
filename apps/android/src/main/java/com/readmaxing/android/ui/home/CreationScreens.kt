package com.readmaxing.android.ui.home

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.UploadFile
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.readmaxing.android.ui.theme.PitchBlack
import com.readmaxing.android.ui.theme.SubtleDivider
import com.readmaxing.core.NovelSummary
import com.readmaxing.core.PipelineSummary
import com.readmaxing.core.StageSummary
import com.readmaxing.core.StageType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportEpubRoute(
    viewModel: HomeViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var selectedFileName by remember { mutableStateOf<String?>(null) }
    var simplifyHtml by remember { mutableStateOf(true) }
    var selectedPipeline by remember { mutableStateOf<PipelineSummary?>(null) }
    var startImmediately by remember { mutableStateOf(true) }
    var dropdownExpanded by remember { mutableStateOf(false) }

    val openEpubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            selectedUri = uri
            selectedFileName = resolveDisplayName(context, uri)
        }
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
                    Button(
                        enabled = selectedUri != null,
                        onClick = {
                            val uri = selectedUri ?: return@Button
                            viewModel.importEpub(
                                openInputStream = { context.contentResolver.openInputStream(uri) },
                                simplifyHtml = simplifyHtml,
                                pipelineId = selectedPipeline?.id,
                                startCursorImmediately = selectedPipeline != null && startImmediately,
                            )
                            onNavigateBack()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text("Import EPUB")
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
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("EPUB File", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = selectedFileName ?: "Choose an .epub file from your device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (selectedFileName != null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                    OutlinedButton(
                        onClick = {
                            openEpubLauncher.launch(
                                arrayOf("application/epub+zip", "application/octet-stream"),
                            )
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.UploadFile,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (selectedUri == null) "Choose EPUB file" else "Change file")
                    }
                }
            }

            ExposedDropdownMenuBox(
                expanded = dropdownExpanded,
                onExpandedChange = { dropdownExpanded = it },
            ) {
                OutlinedTextField(
                    value = selectedPipeline?.name ?: "Raw text (no pipeline)",
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("Pipeline") },
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = dropdownExpanded)
                    },
                    modifier = Modifier
                        .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                        .fillMaxWidth(),
                )
                ExposedDropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("Raw text (no pipeline)") },
                        onClick = {
                            selectedPipeline = null
                            dropdownExpanded = false
                        },
                    )
                    state.pipelines.forEach { pipeline ->
                        DropdownMenuItem(
                            text = { Text(pipeline.name) },
                            onClick = {
                                selectedPipeline = pipeline
                                dropdownExpanded = false
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Simplify chapter HTML", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = simplifyHtml, onCheckedChange = { simplifyHtml = it })
            }

            if (selectedPipeline != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Start processing immediately", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = startImmediately, onCheckedChange = { startImmediately = it })
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateInstanceRoute(
    viewModel: HomeViewModel,
    onNavigateBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var selectedNovel by remember(state.novels) { mutableStateOf(state.novels.firstOrNull()) }
    var selectedPipeline by remember { mutableStateOf<PipelineSummary?>(null) }
    var startImmediately by remember { mutableStateOf(true) }
    var novelExpanded by remember { mutableStateOf(false) }
    var pipelineExpanded by remember { mutableStateOf(false) }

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
                title = { Text("Create Instance", fontWeight = FontWeight.SemiBold) },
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
                    Button(
                        enabled = selectedNovel != null,
                        onClick = {
                            val novel = selectedNovel ?: return@Button
                            viewModel.createInstance(
                                novelId = novel.id,
                                pipelineId = selectedPipeline?.id,
                                startImmediately = selectedPipeline != null && startImmediately,
                            )
                            onNavigateBack()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text("Create Instance")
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
            if (state.novels.isEmpty()) {
                Text(
                    text = "No novels found on Edge yet. Import an EPUB first or sync from Cloud.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                ExposedDropdownMenuBox(
                    expanded = novelExpanded,
                    onExpandedChange = { novelExpanded = it },
                ) {
                    OutlinedTextField(
                        value = selectedNovel?.title ?: "Select novel",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Novel") },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = novelExpanded)
                        },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = novelExpanded,
                        onDismissRequest = { novelExpanded = false },
                    ) {
                        state.novels.forEach { novel: NovelSummary ->
                            DropdownMenuItem(
                                text = { Text(novel.title) },
                                onClick = {
                                    selectedNovel = novel
                                    novelExpanded = false
                                },
                            )
                        }
                    }
                }

                ExposedDropdownMenuBox(
                    expanded = pipelineExpanded,
                    onExpandedChange = { pipelineExpanded = it },
                ) {
                    OutlinedTextField(
                        value = selectedPipeline?.name ?: "Raw text (no pipeline)",
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("Pipeline") },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = pipelineExpanded)
                        },
                        modifier = Modifier
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                            .fillMaxWidth(),
                    )
                    ExposedDropdownMenu(
                        expanded = pipelineExpanded,
                        onDismissRequest = { pipelineExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Raw text (no pipeline)") },
                            onClick = {
                                selectedPipeline = null
                                pipelineExpanded = false
                            },
                        )
                        state.pipelines.forEach { pipeline ->
                            DropdownMenuItem(
                                text = { Text(pipeline.name) },
                                onClick = {
                                    selectedPipeline = pipeline
                                    pipelineExpanded = false
                                },
                            )
                        }
                    }
                }

                if (selectedPipeline != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Start processing immediately", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = startImmediately, onCheckedChange = { startImmediately = it })
                    }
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
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.loadStages()
    }

    var step by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var selectedStages by remember { mutableStateOf<List<StageSummary>>(emptyList()) }
    var showNewStageForm by remember { mutableStateOf(false) }

    // Inline stage creation state
    var stageType by remember { mutableStateOf(StageType.REGEX) }
    var stageName by remember { mutableStateOf("") }
    var pattern by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var flags by remember { mutableStateOf("gi") }
    var provider by remember { mutableStateOf("gemini") }
    var aiModelName by remember { mutableStateOf("gemini-2.5-flash") }
    var systemPrompt by remember { mutableStateOf("") }
    var userPromptTemplate by remember { mutableStateOf("Clean up this chapter:\n\n{{content}}") }
    var engineId by remember { mutableStateOf("kokoro") }
    var ttsModelName by remember { mutableStateOf("kokoro-v1.0") }
    var audioFormat by remember { mutableStateOf("opus") }

    val canCreateStage = stageName.isNotBlank() && when (stageType) {
        StageType.REGEX -> pattern.isNotBlank()
        StageType.AI -> provider.isNotBlank() && aiModelName.isNotBlank() && userPromptTemplate.isNotBlank()
        StageType.TTS -> engineId.isNotBlank() && ttsModelName.isNotBlank()
    }

    val stepTitle = when (step) {
        0 -> "Step 1 of 3 · Details"
        1 -> "Step 2 of 3 · Stages"
        else -> "Step 3 of 3 · Review"
    }

    Scaffold(
        containerColor = PitchBlack,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = PitchBlack),
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (step > 0) step -= 1 else onNavigateBack()
                            },
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {
                        Column {
                            Text("Create Pipeline", fontWeight = FontWeight.SemiBold)
                            Text(
                                text = stepTitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
                LinearProgressIndicator(
                    progress = { (step + 1) / 3f },
                    modifier = Modifier.fillMaxWidth(),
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
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (step > 0) {
                            OutlinedButton(
                                onClick = { step -= 1 },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Back")
                            }
                        }
                        Button(
                            enabled = when (step) {
                                0 -> name.isNotBlank()
                                1 -> selectedStages.isNotEmpty()
                                else -> name.isNotBlank() && selectedStages.isNotEmpty()
                            },
                            onClick = {
                                if (step < 2) {
                                    step += 1
                                } else {
                                    viewModel.createPipeline(
                                        name = name.trim(),
                                        description = description.trim().ifEmpty { null },
                                        steps = selectedStages,
                                    )
                                    onNavigateBack()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (step < 2) "Next" else "Create Pipeline")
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
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (step) {
                0 -> {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Pipeline Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("Description (optional)") },
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                1 -> {
                    Text(
                        text = "Selected steps (${selectedStages.size})",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (selectedStages.isEmpty()) {
                        Text(
                            text = "Pick one or more stages below, or create a new stage.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        selectedStages.forEachIndexed { idx, stage ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${idx + 1}. ${stage.name} (${stage.type.name})",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = {
                                            selectedStages = selectedStages.filterIndexed { i, _ -> i != idx }
                                        },
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Remove step")
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = SubtleDivider)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Available stages", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { showNewStageForm = !showNewStageForm }) {
                            Icon(
                                imageVector = if (showNewStageForm) Icons.Default.Close else Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (showNewStageForm) "Cancel" else "New stage")
                        }
                    }

                    if (showNewStageForm) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text("Create New Stage", style = MaterialTheme.typography.titleSmall)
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

                                OutlinedTextField(
                                    value = stageName,
                                    onValueChange = { stageName = it },
                                    label = { Text("Stage Name") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )

                                when (stageType) {
                                    StageType.REGEX -> {
                                        OutlinedTextField(
                                            value = pattern,
                                            onValueChange = { pattern = it },
                                            label = { Text("Regex Pattern") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = replacement,
                                            onValueChange = { replacement = it },
                                            label = { Text("Replacement") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = flags,
                                            onValueChange = { flags = it },
                                            label = { Text("Flags (e.g. gi)") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }

                                    StageType.AI -> {
                                        OutlinedTextField(
                                            value = provider,
                                            onValueChange = { provider = it },
                                            label = { Text("Provider (gemini / workers-ai)") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = aiModelName,
                                            onValueChange = { aiModelName = it },
                                            label = { Text("Model Name") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = systemPrompt,
                                            onValueChange = { systemPrompt = it },
                                            label = { Text("System Prompt (optional)") },
                                            maxLines = 3,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = userPromptTemplate,
                                            onValueChange = { userPromptTemplate = it },
                                            label = { Text("User Prompt Template") },
                                            maxLines = 3,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }

                                    StageType.TTS -> {
                                        OutlinedTextField(
                                            value = engineId,
                                            onValueChange = { engineId = it },
                                            label = { Text("Engine ID (e.g. kokoro)") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = ttsModelName,
                                            onValueChange = { ttsModelName = it },
                                            label = { Text("Model Name") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = audioFormat,
                                            onValueChange = { audioFormat = it },
                                            label = { Text("Audio Format (opus, mp3, ...)") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                }

                                Button(
                                    enabled = canCreateStage,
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
                                                aiModelName,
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
                                        stageName = ""
                                        pattern = ""
                                        replacement = ""
                                        showNewStageForm = false
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Save Stage")
                                }
                            }
                        }
                    }

                    if (state.isLoadingStages) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else if (state.stages.isEmpty()) {
                        Text(
                            text = "No stages on Edge yet. Tap \"New stage\" above to create one.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        state.stages.forEach { stage ->
                            OutlinedButton(
                                onClick = { selectedStages = selectedStages + stage },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("+ ${stage.name} (${stage.type.name})")
                            }
                        }
                    }
                }

                else -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = name.trim(),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            if (description.isNotBlank()) {
                                Text(
                                    text = description.trim(),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Stages (${selectedStages.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            selectedStages.forEachIndexed { idx, stage ->
                                Text(
                                    text = "${idx + 1}. ${stage.name} (${stage.type.name})",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull() ?: uri.lastPathSegment
}
