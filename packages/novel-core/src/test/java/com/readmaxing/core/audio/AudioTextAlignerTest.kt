package com.readmaxing.core.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AudioTextAlignerTest {

    @Test
    fun `computes proportional spans and seeks by block delta`() {
        val paragraphs = listOf(
            "1234567890", // 10 chars -> 0..25_000
            "12345678901234567890", // 20 chars -> 25_000..75_000
            "1234567890", // 10 chars -> 75_000..100_000
        )
        val spans = AudioTextAligner.computeSpans(paragraphs, durationMs = 100_000L)

        assertEquals(3, spans.size)
        assertEquals(0L, spans[0].startMs)
        assertEquals(25_000L, spans[0].endMs)
        assertEquals(25_000L, spans[1].startMs)
        assertEquals(75_000L, spans[1].endMs)
        assertEquals(75_000L, spans[2].startMs)
        assertEquals(100_000L, spans[2].endMs)

        assertEquals(0, AudioTextAligner.activeBlockIndex(10_000L, spans))
        assertEquals(1, AudioTextAligner.activeBlockIndex(40_000L, spans))
        assertEquals(2, AudioTextAligner.activeBlockIndex(99_999L, spans))

        assertEquals(25_000L, AudioTextAligner.seekPositionForBlockDelta(10_000L, +1, spans))
        assertEquals(75_000L, AudioTextAligner.seekPositionForBlockDelta(40_000L, +1, spans))
        assertEquals(0L, AudioTextAligner.seekPositionForBlockDelta(40_000L, -1, spans))
    }
}
