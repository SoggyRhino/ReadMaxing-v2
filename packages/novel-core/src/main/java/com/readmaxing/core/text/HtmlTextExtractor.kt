package com.readmaxing.core.text

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

/**
 * Converts HTML chapter fragments or plain text into clean, readable paragraphs
 * for Jetpack Compose text rendering.
 */
object HtmlTextExtractor {

    private val HTML_LIKELY = Regex("<[a-zA-Z][^>]*>")
    private val BLANK_LINE_SPLIT = Regex("\\n\\s*\\n+")
    private val BLOCK_TAGS = setOf(
        "p", "div", "h1", "h2", "h3", "h4", "h5", "h6",
        "blockquote", "li", "section", "article", "header", "footer",
        "tr", "hr", "pre",
    )

    fun extractPlainText(raw: String): String =
        extractParagraphs(raw).joinToString("\n\n")

    fun extractParagraphs(raw: String): List<String> {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (normalized.isEmpty()) return emptyList()

        if (!HTML_LIKELY.containsMatchIn(normalized)) {
            return BLANK_LINE_SPLIT.split(normalized)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        val doc = Jsoup.parseBodyFragment(normalized)
        doc.select("script, style, head").remove()

        val paragraphs = mutableListOf<String>()
        val buffer = StringBuilder()

        fun flush() {
            val text = buffer.toString()
                .replace('\u00A0', ' ')
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
                .trim()
            if (text.isNotEmpty()) {
                paragraphs.add(text)
            }
            buffer.setLength(0)
        }

        fun walk(node: Node) {
            when (node) {
                is TextNode -> {
                    buffer.append(node.text())
                }
                is Element -> {
                    val tag = node.tagName().lowercase()
                    if (tag == "br") {
                        buffer.append('\n')
                    } else if (tag in BLOCK_TAGS) {
                        flush()
                        for (child in node.childNodes()) {
                            walk(child)
                        }
                        flush()
                    } else {
                        for (child in node.childNodes()) {
                            walk(child)
                        }
                    }
                }
            }
        }

        for (child in doc.body().childNodes()) {
            walk(child)
        }
        flush()

        return if (paragraphs.isNotEmpty()) {
            paragraphs
        } else {
            val fallback = doc.body().text().trim()
            if (fallback.isNotEmpty()) listOf(fallback) else emptyList()
        }
    }
}
