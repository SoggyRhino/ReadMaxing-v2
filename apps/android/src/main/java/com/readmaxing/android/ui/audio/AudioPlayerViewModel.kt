package com.readmaxing.android.ui.audio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.readmaxing.core.ChapterAudioItem
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.audio.AudioTextAligner
import com.readmaxing.core.audio.TextBlockSpan
import com.readmaxing.core.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AudioSeekMode {
    TIME,
    BLOCK,
}

data class AudioPlayerUiState(
    val instance: InstanceSummary? = null,
    val chapters: List<ChapterAudioItem> = emptyList(),
    val currentChapterNumber: Int = 1,
    val currentChapterTitle: String? = null,
    val currentFilePath: String? = null,
    val isSyncingIndex: Boolean = false,
    val isLoadingAudio: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val seekMode: AudioSeekMode = AudioSeekMode.TIME,
    val textSpans: List<TextBlockSpan> = emptyList(),
    val activeBlockIndex: Int = -1,
    val userMessage: String? = null,
)

private data class AudioLocalState(
    val currentChapterNumber: Int = 1,
    val currentChapterTitle: String? = null,
    val currentFilePath: String? = null,
    val isSyncingIndex: Boolean = false,
    val isLoadingAudio: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val seekMode: AudioSeekMode = AudioSeekMode.TIME,
    val paragraphs: List<String> = emptyList(),
    val userMessage: String? = null,
)

class AudioPlayerViewModel(
    private val instanceKey: String,
    private val library: ReadMaxingLibrary,
    autoLoadOnInit: Boolean = true,
    private val prefs: com.readmaxing.android.data.ReaderPreferences? = null,
) : ViewModel() {

    private val localState = MutableStateFlow(
        AudioLocalState(
            playbackSpeed = prefs?.playbackSpeed ?: 1.0f,
            seekMode = prefs?.seekMode ?: AudioSeekMode.TIME,
        ),
    )
    private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val uiState: StateFlow<AudioPlayerUiState> = combine(
        library.observeInstance(instanceKey),
        library.observeChapterAudioList(instanceKey),
        localState,
    ) { instance, chapters, local ->
        val spans = AudioTextAligner.computeSpans(local.paragraphs, local.durationMs)
        val activeIdx = AudioTextAligner.activeBlockIndex(local.positionMs, spans)
        AudioPlayerUiState(
            instance = instance,
            chapters = chapters,
            currentChapterNumber = local.currentChapterNumber,
            currentChapterTitle = local.currentChapterTitle,
            currentFilePath = local.currentFilePath,
            isSyncingIndex = local.isSyncingIndex,
            isLoadingAudio = local.isLoadingAudio,
            isPlaying = local.isPlaying,
            positionMs = local.positionMs,
            durationMs = local.durationMs,
            playbackSpeed = local.playbackSpeed,
            seekMode = local.seekMode,
            textSpans = spans,
            activeBlockIndex = activeIdx,
            userMessage = local.userMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = AudioPlayerUiState(),
    )

    init {
        if (autoLoadOnInit) {
            viewModelScope.launch {
                val instance = library.observeInstance(instanceKey).first()
                val startChapter = (instance?.lastAudioChapter ?: instance?.lastReadChapter ?: 1)
                    .coerceAtLeast(1)
                syncAudioIndex(showError = false)
                selectChapter(startChapter)
            }
        }
    }

    fun syncAudioIndex(showError: Boolean = true) {
        if (localState.value.isSyncingIndex) return
        localState.update { it.copy(isSyncingIndex = true) }
        viewModelScope.launch {
            runCatchingCancellable {
                library.syncChapterList(instanceKey)
                library.syncAudioIndex(instanceKey)
            }.onSuccess {
                localState.update { it.copy(isSyncingIndex = false) }
            }.onFailure { err ->
                localState.update {
                    it.copy(
                        isSyncingIndex = false,
                        userMessage = if (showError) err.message ?: "Failed to sync audio list" else it.userMessage,
                    )
                }
            }
        }
    }

    fun selectChapter(chapterNumber: Int) {
        val target = chapterNumber.coerceAtLeast(1)
        localState.update {
            it.copy(
                currentChapterNumber = target,
                currentFilePath = null,
                isLoadingAudio = true,
                positionMs = 0L,
                durationMs = 0L,
            )
        }
        viewModelScope.launch {
            // Load chapter text for the "lyrics" view in parallel with audio download.
            launch {
                runCatchingCancellable { library.getChapterContent(instanceKey, target) }
                    .onSuccess { content ->
                        if (localState.value.currentChapterNumber == target) {
                            localState.update {
                                it.copy(
                                    currentChapterTitle = content.title ?: it.currentChapterTitle,
                                    paragraphs = content.paragraphs,
                                )
                            }
                        }
                    }
            }

            runCatchingCancellable { library.ensureChapterAudioCached(instanceKey, target) }
                .onSuccess { audioItem ->
                    if (localState.value.currentChapterNumber == target) {
                        localState.update {
                            it.copy(
                                currentChapterTitle = audioItem.title ?: it.currentChapterTitle,
                                currentFilePath = audioItem.localFilePath,
                                isLoadingAudio = false,
                            )
                        }
                    }
                }
                .onFailure { err ->
                    if (localState.value.currentChapterNumber == target) {
                        localState.update {
                            it.copy(
                                isLoadingAudio = false,
                                userMessage = err.message ?: "Audio for Chapter $target is not ready yet",
                            )
                        }
                    }
                }
        }
    }

    fun onPlaybackStateChanged(isPlaying: Boolean, positionMs: Long, durationMs: Long) {
        localState.update {
            it.copy(
                isPlaying = isPlaying,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
            )
        }
    }

    fun setSeekMode(mode: AudioSeekMode) {
        localState.update { it.copy(seekMode = mode) }
        prefs?.seekMode = mode
    }

    fun cyclePlaybackSpeed(): Float {
        val speeds = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        val currentIdx = speeds.indexOfFirst { it == localState.value.playbackSpeed }
        val next = speeds[(currentIdx + 1) % speeds.size]
        localState.update { it.copy(playbackSpeed = next) }
        prefs?.playbackSpeed = next
        return next
    }

    fun computeSkipTargetMs(forward: Boolean): Long {
        val state = uiState.value
        val direction = if (forward) 1 else -1
        return when (state.seekMode) {
            AudioSeekMode.TIME -> {
                val deltaMs = direction * TIME_SKIP_MS
                (state.positionMs + deltaMs).coerceIn(0L, state.durationMs.coerceAtLeast(0L))
            }
            AudioSeekMode.BLOCK -> {
                if (state.textSpans.isNotEmpty()) {
                    AudioTextAligner.seekPositionForBlockDelta(
                        currentPositionMs = state.positionMs,
                        deltaBlocks = direction,
                        spans = state.textSpans,
                    )
                } else {
                    val deltaMs = direction * TIME_SKIP_MS
                    (state.positionMs + deltaMs).coerceIn(0L, state.durationMs.coerceAtLeast(0L))
                }
            }
        }
    }

    fun saveProgress(positionMs: Long) {
        val chapter = localState.value.currentChapterNumber
        persistScope.launch {
            withContext(NonCancellable) {
                runCatchingCancellable { library.saveAudioProgress(instanceKey, chapter, positionMs) }
            }
        }
    }

    fun consumeMessage() {
        localState.update { it.copy(userMessage = null) }
    }

    companion object {
        const val TIME_SKIP_MS = 10_000L

        fun factory(
            instanceKey: String,
            library: ReadMaxingLibrary,
            prefs: com.readmaxing.android.data.ReaderPreferences? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AudioPlayerViewModel(instanceKey, library, prefs = prefs) as T
        }
    }
}
