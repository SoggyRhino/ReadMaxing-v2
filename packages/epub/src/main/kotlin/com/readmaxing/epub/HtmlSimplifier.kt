package com.readmaxing.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.ParseSettings
import org.jsoup.parser.Parser

object HtmlSimplifier {

    private val HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")

    private val INLINE_TAGS = setOf(
        "a", "b", "cite", "code", "del", "em", "i", "ins",
        "kbd", "mark", "q", "rp", "rt", "ruby", "s", "samp",
        "small", "strong", "sub", "sup", "u",
    )

    private val IGNORED_TAGS = setOf(
        "embed", "head", "iframe", "link", "meta", "noscript",
        "object", "script", "style", "template", "title",
    )

    private val BLOCK_CONTAINER_TAGS = setOf(
        "address", "article", "aside", "center", "dd", "details",
        "div", "dl", "dt", "figcaption", "figure", "footer",
        "header", "main", "nav", "section", "summary",
    )

    private val ATOMIC_BLOCK_TAGS = setOf(
        "p", "pre", "blockquote", "ul", "ol", "table", "hr", "img", "svg",
    )

    private val TABLE_SECTION_TAGS = setOf("thead", "tbody", "tfoot")

    private val XHTML_DOCTYPE_REGEX = Regex("""<!DOCTYPE\s+html[^>]*XHTML""", RegexOption.IGNORE_CASE)

    fun simplify(
        html: String,
        isXhtml: Boolean = looksLikeXhtml(html),
        preserveIds: Boolean = false,
        fragment: Boolean = true,
    ): String {
        if (html.isBlank()) return ""

        val sourceRoot: Element = if (isXhtml) {
            val parser = Parser.xmlParser().settings(ParseSettings.htmlDefault)
            val doc = Jsoup.parse(html, "", parser)
            doc.selectFirst("body") ?: doc
        } else {
            Jsoup.parse(html).body()
        }

        val outDoc = Document.createShell("")
        outDoc.outputSettings().prettyPrint(false)

        val outBody = outDoc.body()
        val pendingInline = Element("p")
        collectBlocks(sourceRoot, outBody, pendingInline, preserveIds)
        flushPendingParagraph(pendingInline, outBody)

        return if (fragment) outBody.html() else outDoc.outerHtml()
    }

    internal fun looksLikeXhtml(html: String): Boolean {
        val prefix = html.trimStart().take(512)
        return prefix.startsWith("<?xml", ignoreCase = true) ||
            prefix.contains("http://www.w3.org/1999/xhtml", ignoreCase = true) ||
            XHTML_DOCTYPE_REGEX.containsMatchIn(prefix)
    }

    private fun collectBlocks(
        source: Element,
        target: Element,
        pendingInline: Element,
        preserveIds: Boolean,
    ) {
        for (child in source.childNodes()) {
            when (child) {
                is TextNode -> appendText(pendingInline, child.wholeText, preserveWhitespace = false)
                is Element -> processBlockChild(child, target, pendingInline, preserveIds)
            }
        }
    }

    private fun processBlockChild(
        element: Element,
        target: Element,
        pendingInline: Element,
        preserveIds: Boolean,
    ) {
        val tag = element.normalName()

        if (tag in IGNORED_TAGS) return

        val isBlock = tag in HEADING_TAGS || tag in BLOCK_CONTAINER_TAGS || tag in ATOMIC_BLOCK_TAGS
        if (!isBlock) {
            processInlineElement(
                element = element,
                target = pendingInline,
                preserveWhitespace = false,
                preserveIds = preserveIds,
                onNestedList = null,
            )
            return
        }

        flushPendingParagraph(pendingInline, target)

        when (tag) {
            in HEADING_TAGS -> {
                val heading = buildInlineBlock(tag, element, preserveIds = preserveIds)
                if (hasMeaningfulContent(heading, preserveIds)) target.appendChild(heading)
            }
            "p" -> {
                val paragraph = buildInlineBlock("p", element, preserveIds = preserveIds)
                emitParagraphOrImage(paragraph, target, preserveIds)
            }
            "pre" -> {
                val pre = buildInlineBlock(
                    tag = "pre",
                    source = element,
                    preserveWhitespace = true,
                    trimBoundary = false,
                    preserveIds = preserveIds,
                )
                if (hasMeaningfulContent(pre, preserveIds)) target.appendChild(pre)
            }
            "blockquote" -> {
                val blockquote = Element("blockquote").also { copyIdIfNeeded(element, it, preserveIds) }
                val quoteInline = Element("p")
                collectBlocks(element, blockquote, quoteInline, preserveIds)
                flushPendingParagraph(quoteInline, blockquote)
                if (blockquote.childNodeSize() > 0) target.appendChild(blockquote)
            }
            "ul", "ol" -> simplifyList(element, preserveIds)?.let { target.appendChild(it) }
            "table" -> simplifyTable(element, preserveIds)?.let { target.appendChild(it) }
            "hr" -> target.appendChild(Element("hr").also { copyIdIfNeeded(element, it, preserveIds) })
            "img" -> simplifyImg(element, preserveIds)?.let { target.appendChild(it) }
            "svg" -> extractSvgImages(element).forEach { target.appendChild(it) }
            in BLOCK_CONTAINER_TAGS -> {
                collectBlocks(element, target, pendingInline, preserveIds)
                flushPendingParagraph(pendingInline, target)
            }
        }
    }

    private fun buildInlineBlock(
        tag: String,
        source: Element,
        preserveWhitespace: Boolean = false,
        trimBoundary: Boolean = true,
        preserveIds: Boolean = false,
    ): Element {
        val block = Element(tag).also { copyIdIfNeeded(source, it, preserveIds) }
        collectInline(source, block, preserveWhitespace, preserveIds, onNestedList = null)
        if (trimBoundary) trimInlineBoundary(block)
        return block
    }

    private fun simplifyList(listElement: Element, preserveIds: Boolean): Element? {
        val tag = listElement.normalName()
        val list = Element(tag).also { copyIdIfNeeded(listElement, it, preserveIds) }
        if (tag == "ol") {
            val start = listElement.attr("start").trim()
            if (start.isNotEmpty()) list.attr("start", start)
        }

        fun appendListItemsFrom(container: Element) {
            for (child in container.children()) {
                when (val childTag = child.normalName()) {
                    "li" -> simplifyListItem(child, preserveIds)?.let { list.appendChild(it) }
                    "ul", "ol" -> {
                        simplifyList(child, preserveIds)?.let { nested ->
                            val li = Element("li")
                            li.appendChild(nested)
                            list.appendChild(li)
                        }
                    }
                    else -> if (childTag !in IGNORED_TAGS) appendListItemsFrom(child)
                }
            }
        }

        appendListItemsFrom(listElement)
        return list.takeIf { it.childrenSize() > 0 }
    }

    private fun simplifyListItem(liElement: Element, preserveIds: Boolean): Element? {
        val li = Element("li").also { copyIdIfNeeded(liElement, it, preserveIds) }
        val inlineChunk = Element("div")

        fun flushChunk() {
            if (inlineChunk.childNodeSize() == 0) return
            trimInlineBoundary(inlineChunk)
            for (node in inlineChunk.childNodes().toList()) {
                li.appendChild(node)
            }
        }

        collectInline(
            source = liElement,
            target = inlineChunk,
            preserveWhitespace = false,
            preserveIds = preserveIds,
            onNestedList = { nestedList ->
                flushChunk()
                simplifyList(nestedList, preserveIds)?.let { li.appendChild(it) }
            },
        )
        flushChunk()
        return li.takeIf { hasMeaningfulContent(it, preserveIds) || it.childrenSize() > 0 }
    }

    private fun simplifyTable(tableElement: Element, preserveIds: Boolean): Element? {
        val table = Element("table").also { copyIdIfNeeded(tableElement, it, preserveIds) }

        fun simplifyCell(cellElement: Element): Element {
            val cell = buildInlineBlock(cellElement.normalName(), cellElement, preserveIds = preserveIds)
            val colspan = cellElement.attr("colspan").trim()
            val rowspan = cellElement.attr("rowspan").trim()
            if (colspan.isNotEmpty()) cell.attr("colspan", colspan)
            if (rowspan.isNotEmpty()) cell.attr("rowspan", rowspan)
            return cell
        }

        fun simplifyRow(rowElement: Element): Element? {
            val tr = Element("tr").also { copyIdIfNeeded(rowElement, it, preserveIds) }
            for (child in rowElement.children()) {
                val childTag = child.normalName()
                if (childTag == "td" || childTag == "th") {
                    tr.appendChild(simplifyCell(child))
                }
            }
            return tr.takeIf { it.childrenSize() > 0 }
        }

        for (child in tableElement.children()) {
            when (val tag = child.normalName()) {
                "caption" -> {
                    val caption = buildInlineBlock("caption", child, preserveIds = preserveIds)
                    if (hasMeaningfulContent(caption, preserveIds)) table.appendChild(caption)
                }
                in TABLE_SECTION_TAGS -> {
                    val section = Element(tag)
                    for (row in child.children()) {
                        if (row.normalName() == "tr") {
                            simplifyRow(row)?.let { section.appendChild(it) }
                        }
                    }
                    if (section.childrenSize() > 0) table.appendChild(section)
                }
                "tr" -> simplifyRow(child)?.let { table.appendChild(it) }
            }
        }

        return table.takeIf { table.selectFirst("tr") != null }
    }

    private fun collectInline(
        source: Element,
        target: Element,
        preserveWhitespace: Boolean,
        preserveIds: Boolean,
        onNestedList: ((Element) -> Unit)?,
    ) {
        for (child in source.childNodes()) {
            when (child) {
                is TextNode -> appendText(target, child.wholeText, preserveWhitespace)
                is Element -> processInlineElement(child, target, preserveWhitespace, preserveIds, onNestedList)
            }
        }
    }

    private fun processInlineElement(
        element: Element,
        target: Element,
        preserveWhitespace: Boolean,
        preserveIds: Boolean,
        onNestedList: ((Element) -> Unit)?,
    ) {
        val tag = element.normalName()
        when {
            tag in IGNORED_TAGS -> return
            onNestedList != null && (tag == "ul" || tag == "ol") -> {
                onNestedList(element)
            }
            tag == "br" -> {
                if (!preserveWhitespace) trimTrailingAsciiSpace(target)
                if (target.childNodeSize() > 0 || preserveWhitespace) {
                    target.appendChild(Element("br"))
                }
            }
            tag == "img" -> simplifyImg(element, preserveIds)?.let { target.appendChild(it) }
            tag == "svg" -> extractSvgImages(element).forEach { target.appendChild(it) }
            tag == "a" && element.attr("href").isBlank() -> {
                val id = if (preserveIds) element.attr("id").trim() else ""
                if (id.isNotEmpty()) {
                    val anchor = Element("a").attr("id", id)
                    collectInline(element, anchor, preserveWhitespace, preserveIds, onNestedList)
                    target.appendChild(anchor)
                } else {
                    collectInline(element, target, preserveWhitespace, preserveIds, onNestedList)
                }
            }
            tag == "span" && preserveIds && element.attr("id").isNotBlank() -> {
                val span = Element("span").attr("id", element.attr("id").trim())
                collectInline(element, span, preserveWhitespace, preserveIds, onNestedList)
                if (hasMeaningfulContent(span, preserveIds = true)) target.appendChild(span)
            }
            tag in INLINE_TAGS -> {
                val clean = Element(tag).also { copyIdIfNeeded(element, it, preserveIds) }
                if (tag == "a") {
                    val href = element.attr("href").trim()
                    if (href.isNotEmpty()) clean.attr("href", href)
                }
                collectInline(element, clean, preserveWhitespace, preserveIds, onNestedList)
                if (hasMeaningfulContent(clean, preserveIds)) target.appendChild(clean)
            }
            else -> {
                val isBlock = tag == "p" || tag in BLOCK_CONTAINER_TAGS || tag in HEADING_TAGS
                if (!preserveWhitespace && isBlock && target.childNodeSize() > 0 && !endsWithAsciiWhitespaceOrBr(target.childNodes())) {
                    target.appendChild(TextNode(" "))
                }
                val countBefore = target.childNodeSize()
                collectInline(element, target, preserveWhitespace, preserveIds, onNestedList)
                if (!preserveWhitespace && isBlock && target.childNodeSize() > countBefore && !endsWithAsciiWhitespaceOrBr(target.childNodes())) {
                    target.appendChild(TextNode(" "))
                }
            }
        }
    }

    private fun simplifyImg(imgElement: Element, preserveIds: Boolean): Element? {
        val src = imgElement.attr("src").trim()
        if (src.isEmpty()) return null
        val img = Element("img").attr("src", src).also { copyIdIfNeeded(imgElement, it, preserveIds) }
        if (imgElement.hasAttr("alt")) {
            img.attr("alt", imgElement.attr("alt"))
        }
        return img
    }

    private fun extractSvgImages(svgElement: Element): List<Element> {
        return svgElement.select("image").mapNotNull { svgImg ->
            val href = svgImg.attr("xlink:href").ifBlank { svgImg.attr("href") }.trim()
            if (href.isNotEmpty()) Element("img").attr("src", href) else null
        }
    }

    private fun flushPendingParagraph(pendingInline: Element, target: Element) {
        if (pendingInline.childNodeSize() == 0) return
        trimInlineBoundary(pendingInline)
        if (pendingInline.childNodeSize() == 0) return

        val paragraph = Element("p")
        for (node in pendingInline.childNodes().toList()) {
            paragraph.appendChild(node)
        }
        emitParagraphOrImage(paragraph, target, preserveIds = false)
    }

    private fun emitParagraphOrImage(paragraph: Element, target: Element, preserveIds: Boolean) {
        if (paragraph.childrenSize() == 1 &&
            paragraph.child(0).normalName() == "img" &&
            !paragraph.hasAttr("id") &&
            paragraph.text().none { !isAsciiWhitespace(it) }
        ) {
            target.appendChild(paragraph.child(0))
            return
        }
        if (hasMeaningfulContent(paragraph, preserveIds)) {
            target.appendChild(paragraph)
        }
    }

    private fun trimInlineBoundary(element: Element) {
        while (element.childNodeSize() > 0) {
            val first = element.childNode(0)
            if (first is TextNode) {
                val trimmed = trimAsciiStart(first.wholeText)
                if (trimmed.isEmpty()) {
                    first.remove()
                } else {
                    if (trimmed != first.wholeText) first.text(trimmed)
                    break
                }
            } else if (first is Element && first.normalName() == "br") {
                first.remove()
            } else {
                break
            }
        }
        while (element.childNodeSize() > 0) {
            val last = element.childNode(element.childNodeSize() - 1)
            if (last is TextNode) {
                val trimmed = trimAsciiEnd(last.wholeText)
                if (trimmed.isEmpty()) {
                    last.remove()
                } else {
                    if (trimmed != last.wholeText) last.text(trimmed)
                    break
                }
            } else if (last is Element && last.normalName() == "br") {
                last.remove()
            } else {
                break
            }
        }
    }

    private fun trimTrailingAsciiSpace(element: Element) {
        while (element.childNodeSize() > 0) {
            val last = element.childNode(element.childNodeSize() - 1)
            if (last is TextNode) {
                val trimmed = trimAsciiEnd(last.wholeText)
                if (trimmed.isEmpty()) {
                    last.remove()
                } else {
                    if (trimmed != last.wholeText) last.text(trimmed)
                    break
                }
            } else {
                break
            }
        }
    }

    private fun appendText(target: Element, text: String, preserveWhitespace: Boolean) {
        if (text.isEmpty()) return
        if (preserveWhitespace) {
            target.appendChild(TextNode(text))
            return
        }
        var collapsed = collapseAsciiSpaces(text)
        if (collapsed.startsWith(' ') && endsWithAsciiWhitespaceOrBr(target.childNodes())) {
            collapsed = collapsed.substring(1)
        }
        if (collapsed.isNotEmpty()) {
            target.appendChild(TextNode(collapsed))
        }
    }

    private fun copyIdIfNeeded(source: Element, target: Element, preserveIds: Boolean) {
        if (!preserveIds) return
        val id = source.attr("id").trim()
        if (id.isNotEmpty()) target.attr("id", id)
    }

    private fun hasMeaningfulContent(element: Element, preserveIds: Boolean = false): Boolean {
        if (element.text().any { !isAsciiWhitespace(it) }) return true
        if (element.selectFirst("img") != null) return true
        if (preserveIds && element.selectFirst("[id]") != null) return true
        return false
    }

    private fun endsWithAsciiWhitespaceOrBr(nodes: List<Node>): Boolean {
        return when (val last = nodes.lastOrNull()) {
            is TextNode -> last.wholeText.lastOrNull()?.let(::isAsciiWhitespace) == true
            is Element -> last.normalName() == "br" || endsWithAsciiWhitespaceOrBr(last.childNodes())
            else -> false
        }
    }

    private fun isAsciiWhitespace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C'

    private fun trimAsciiStart(text: String): String {
        var start = 0
        while (start < text.length && isAsciiWhitespace(text[start])) start++
        return if (start == 0) text else text.substring(start)
    }

    private fun trimAsciiEnd(text: String): String {
        var end = text.length
        while (end > 0 && isAsciiWhitespace(text[end - 1])) end--
        return if (end == text.length) text else text.substring(0, end)
    }

    private fun collapseAsciiSpaces(text: String): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var lastWasSpace = false
        for (ch in text) {
            if (isAsciiWhitespace(ch)) {
                if (!lastWasSpace) {
                    sb.append(' ')
                    lastWasSpace = true
                }
            } else {
                sb.append(ch)
                lastWasSpace = false
            }
        }
        return sb.toString()
    }
}
