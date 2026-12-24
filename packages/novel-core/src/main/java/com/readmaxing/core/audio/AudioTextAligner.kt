package com.readmaxing.core.audio

data class TextBlockSpan(
    val index: Int,
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

/**
 * Estimates proportional block/paragraph timestamps across a chapter's audio duration
 * until per-block alignment metadata is stored on Edge.
 */
object AudioTextAligner {

    fun computeSpans(paragraphs: List<String>, durationMs: Long): List<TextBlockSpan> {
        if (paragraphs.isEmpty()) return emptyList()
        if (durationMs <= 0L) {
            return paragraphs.mapIndexed { idx, text ->
                TextBlockSpan(index = idx, text = text, startMs = 0L, endMs = 0L)
            }
        }

        val weights = paragraphs.map { it.length.coerceAtLeast(1).toLong() }
        val totalWeight = weights.sum().coerceAtLeast(1L)

        var cursorWeight = 0L
        return paragraphs.mapIndexed { idx, text ->
            val startMs = (cursorWeight * durationMs) / totalWeight
            cursorWeight += weights[idx]
            val endMs = if (idx == paragraphs.lastIndex) {
                durationMs
            } else {
                (cursorWeight * durationMs) / totalWeight
            }
            TextBlockSpan(index = idx, text = text, startMs = startMs, endMs = endMs)
        }
    }

    fun activeBlockIndex(positionMs: Long, spans: List<TextBlockSpan>): Int {
        if (spans.isEmpty()) return -1
        val clamped = positionMs.coerceAtLeast(0L)
        val idx = spans.indexOfFirst { clamped < it.endMs }
        return if (idx >= 0) idx else spans.lastIndex
    }

    fun seekPositionForBlockDelta(
        currentPositionMs: Long,
        deltaBlocks: Int,
        spans: List<TextBlockSpan>,
    ): Long {
        if (spans.isEmpty()) return currentPositionMs
        val currentIdx = activeBlockIndex(currentPositionMs, spans).coerceAtLeast(0)
        val targetIdx = (currentIdx + deltaBlocks).coerceIn(0, spans.lastIndex)
        return spans[targetIdx].startMs
    }
}
