package com.readmaxing.android.ui.reader

import com.readmaxing.core.runCatchingCancellable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.readmaxing.core.ChapterContent
import com.readmaxing.core.ChapterListItem
import com.readmaxing.core.InstanceSummary
import com.readmaxing.core.ReadMaxingLibrary
import com.readmaxing.core.ReadingMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TextReaderUiState(
    val instance: InstanceSummary? = null,
    val chapters: List<ChapterListItem> = emptyList(),
    val currentChapterNumber: Int = 1,
    val loadedChapters: Map<Int, ChapterContent> = emptyMap(),
    val loadingChapters: Set<Int> = emptySet(),
    val chapterErrors: Map<Int, String> = emptyMap(),
    val isSyncingToc: Boolean = false,
    val infiniteScroll: Boolean = false,
    val fontSizeSp: Float = 17f,
    val lineHeightMultiplier: Float = 1.6f,
    val userMessage: String? = null,
)

private data class ReaderLocalState(
    val currentChapterNumber: Int = 1,
    val loadedChapters: Map<Int, ChapterContent> = emptyMap(),
    val loadingChapters: Set<Int> = emptySet(),
    val chapterErrors: Map<Int, String> = emptyMap(),
    val isSyncingToc: Boolean = false,
    val infiniteScroll: Boolean = false,
    val fontSizeSp: Float = 17f,
    val lineHeightMultiplier: Float = 1.6f,
    val userMessage: String? = null,
)

class TextReaderViewModel(
    private val instanceKey: String,
    private val library: ReadMaxingLibrary,
    autoLoadOnInit: Boolean = true,
    private val prefs: com.readmaxing.android.data.ReaderPreferences? = null,
) : ViewModel() {

    private val localState = MutableStateFlow(
        ReaderLocalState(
            infiniteScroll = prefs?.infiniteScroll ?: false,
            fontSizeSp = prefs?.fontSizeSp ?: 17f,
            lineHeightMultiplier = prefs?.lineHeightMultiplier ?: 1.6f,
        ),
    )

    val uiState: StateFlow<TextReaderUiState> = combine(
        library.observeInstance(instanceKey),
        library.observeChapterList(instanceKey),
        localState,
    ) { instance, chapters, local ->
        TextReaderUiState(
            instance = instance,
            chapters = chapters,
            currentChapterNumber = local.currentChapterNumber,
            loadedChapters = local.loadedChapters,
            loadingChapters = local.loadingChapters,
            chapterErrors = local.chapterErrors,
            isSyncingToc = local.isSyncingToc,
            infiniteScroll = local.infiniteScroll,
            fontSizeSp = local.fontSizeSp,
            lineHeightMultiplier = local.lineHeightMultiplier,
            userMessage = local.userMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = TextReaderUiState(),
    )

    init {
        if (autoLoadOnInit) {
            viewModelScope.launch {
                val instance = library.observeInstance(instanceKey).first()
                val startChapter = instance?.lastReadChapter?.coerceAtLeast(1) ?: 1
                localState.update { it.copy(currentChapterNumber = startChapter) }
                syncTocIfNeeded()
                loadChapter(startChapter)
            }
        }
    }

    fun syncToc(showError: Boolean = true) {
        if (localState.value.isSyncingToc) return
        localState.update { it.copy(isSyncingToc = true) }
        viewModelScope.launch {
            runCatchingCancellable { library.syncChapterList(instanceKey) }
                .onSuccess {
                    localState.update { it.copy(isSyncingToc = false) }
                }
                .onFailure { err ->
                    localState.update {
                        it.copy(
                            isSyncingToc = false,
                            userMessage = if (showError) err.message ?: "Failed to sync table of contents" else it.userMessage,
                        )
                    }
                }
        }
    }

    private fun syncTocIfNeeded() {
        viewModelScope.launch {
            val currentList = library.observeChapterList(instanceKey).first()
            if (currentList.isEmpty()) {
                syncToc(showError = false)
            }
        }
    }

    fun selectChapter(chapterNumber: Int) {
        val target = chapterNumber.coerceAtLeast(1)
        localState.update { it.copy(currentChapterNumber = target) }
        loadChapter(target)
        persistProgress(target, scrollOffset = 0)
    }

    fun loadChapter(chapterNumber: Int, forceRefresh: Boolean = false) {
        if (chapterNumber < 1) return
        val state = localState.value
        if (!forceRefresh && (chapterNumber in state.loadedChapters || chapterNumber in state.loadingChapters)) {
            return
        }
        localState.update {
            it.copy(
                loadingChapters = it.loadingChapters + chapterNumber,
                chapterErrors = it.chapterErrors - chapterNumber,
            )
        }
        viewModelScope.launch {
            runCatchingCancellable {
                library.getChapterContent(
                    instanceKey = instanceKey,
                    chapterNumber = chapterNumber,
                    forceRefresh = forceRefresh,
                )
            }.onSuccess { content ->
                localState.update {
                    it.copy(
                        loadedChapters = it.loadedChapters + (chapterNumber to content),
                        loadingChapters = it.loadingChapters - chapterNumber,
                    )
                }
            }.onFailure { err ->
                localState.update {
                    it.copy(
                        loadingChapters = it.loadingChapters - chapterNumber,
                        chapterErrors = it.chapterErrors + (
                            chapterNumber to (err.message ?: "Failed to load chapter $chapterNumber")
                        ),
                    )
                }
            }
        }
    }

    fun onVisibleChapterChanged(chapterNumber: Int, scrollOffset: Int = 0) {
        if (chapterNumber < 1) return
        if (localState.value.currentChapterNumber != chapterNumber) {
            localState.update { it.copy(currentChapterNumber = chapterNumber) }
        }
        persistProgress(chapterNumber, scrollOffset)
    }

    fun setInfiniteScroll(enabled: Boolean) {
        localState.update { it.copy(infiniteScroll = enabled) }
        if (enabled) {
            val next = localState.value.currentChapterNumber + 1
            val maxChapters = uiState.value.instance?.totalChapters ?: 0
            if (maxChapters == 0 || next <= maxChapters) {
                loadChapter(next)
            }
        }
        prefs?.infiniteScroll = enabled
    }

    fun setFontSizeSp(sizeSp: Float) {
        val clamped = sizeSp.coerceIn(13f, 26f)
        localState.update { it.copy(fontSizeSp = clamped) }
        prefs?.fontSizeSp = clamped
    }

    fun setLineHeightMultiplier(multiplier: Float) {
        val clamped = multiplier.coerceIn(1.3f, 2.2f)
        localState.update { it.copy(lineHeightMultiplier = clamped) }
        prefs?.lineHeightMultiplier = clamped
    }

    fun consumeMessage() {
        localState.update { it.copy(userMessage = null) }
    }

    private fun persistProgress(chapterNumber: Int, scrollOffset: Int) {
        viewModelScope.launch {
            runCatchingCancellable {
                library.saveReadingProgress(
                    instanceKey = instanceKey,
                    chapterNumber = chapterNumber,
                    scrollOffset = scrollOffset,
                    mode = ReadingMode.TEXT,
                )
            }
        }
    }

    companion object {
        fun factory(
            instanceKey: String,
            library: ReadMaxingLibrary,
            prefs: com.readmaxing.android.data.ReaderPreferences? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TextReaderViewModel(instanceKey, library, prefs = prefs) as T
        }
    }
}
