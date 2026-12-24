package com.readmaxing.core.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HtmlTextExtractorTest {

    @Test
    fun `extracts clean paragraphs from HTML fragments`() {
        val html = "<p>First &amp; foremost.</p><p>Second line<br/>continued.</p><script>bad()</script>"
        val paragraphs = HtmlTextExtractor.extractParagraphs(html)

        assertEquals(
            listOf("First & foremost.", "Second line\ncontinued."),
            paragraphs,
        )
    }

    @Test
    fun `splits plain text on blank lines`() {
        val plain = "Paragraph one.\r\n\r\nParagraph two.\n\n\nParagraph three."
        val paragraphs = HtmlTextExtractor.extractParagraphs(plain)

        assertEquals(
            listOf("Paragraph one.", "Paragraph two.", "Paragraph three."),
            paragraphs,
        )
    }
}
