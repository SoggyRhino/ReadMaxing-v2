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

    private val TABLE_SECTION_TAGS = setOf("thead", "tbody", "tfoot")

    private val XHTML_DOCTYPE_REGEX = Regex("""<!DOCTYPE\s+html[^>]*XHTML""", RegexOption.IGNORE_CASE)

    @JvmStatic
    @JvmOverloads
    fun simplify(html: String, isXhtml: Boolean = looksLikeXhtml(html)): String {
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
        val pendingInline = mutableListOf<Node>()
        collectBodyChunks(sourceRoot, outBody, pendingInline)
        flushPendingInline(pendingInline, outBody)

        return outDoc.outerHtml()
    }

    internal fun looksLikeXhtml(html: String): Boolean {
        val prefix = html.trimStart().take(512)
        return prefix.startsWith("<?xml", ignoreCase = true) ||
            prefix.contains("http://www.w3.org/1999/xhtml", ignoreCase = true) ||
            XHTML_DOCTYPE_REGEX.containsMatchIn(prefix)
    }

    private fun collectBodyChunks(
        source: Element,
        target: Element,
        pendingInline: MutableList<Node>,
    ) {
        for (child in source.childNodes()) {
            when (child) {
                is TextNode -> pendingInline.add(TextNode(child.wholeText))
                is Element -> processBodyChild(child, target, pendingInline)
            }
        }
    }

    private fun processBodyChild(
        element: Element,
        target: Element,
        pendingInline: MutableList<Node>,
    ) {
        val tag = element.normalName()

        // Non-flushing cases (ignored, inline, or transparent wrappers)
        when {
            tag in IGNORED_TAGS -> return
            tag == "br" -> {
                if (pendingInline.isNotEmpty()) pendingInline.add(Element("br"))
                return
            }
            tag == "a" && element.attr("href").isBlank() -> {
                collectBodyChunks(element, target, pendingInline)
                return
            }
            tag in INLINE_TAGS -> {
                simplifyInlineElement(element)?.let { pendingInline.add(it) }
                return
            }
            tag !in HEADING_TAGS &&
                tag !in BLOCK_CONTAINER_TAGS &&
                tag !in setOf("p", "pre", "blockquote", "ul", "ol", "table", "hr", "img", "svg") -> {
                collectBodyChunks(element, target, pendingInline)
                return
            }
        }

        // All remaining tags are block-level: flush pending inline text first
        flushPendingInline(pendingInline, target)

        when (tag) {
            in HEADING_TAGS -> {
                val heading = buildInlineBlock(tag, element)
                if (hasMeaningfulContent(heading)) target.appendChild(heading)
            }
            "p" -> emitParagraphOrImage(buildInlineBlock("p", element), target)
            "pre" -> {
                val pre = buildInlineBlock("pre", element, preserveWhitespace = true, trimBoundary = false)
                if (hasMeaningfulContent(pre)) target.appendChild(pre)
            }
            "blockquote" -> {
                val blockquote = Element("blockquote")
                val quoteInline = mutableListOf<Node>()
                collectBodyChunks(element, blockquote, quoteInline)
                flushPendingInline(quoteInline, blockquote)
                if (blockquote.childNodeSize() > 0) target.appendChild(blockquote)
            }
            "ul", "ol" -> simplifyList(element)?.let { target.appendChild(it) }
            "table" -> simplifyTable(element)?.let { target.appendChild(it) }
            "hr" -> target.appendChild(Element("hr"))
            "img" -> simplifyImg(element)?.let { target.appendChild(it) }
            "svg" -> extractSvgImages(element).forEach { target.appendChild(it) }
            in BLOCK_CONTAINER_TAGS -> {
                collectBodyChunks(element, target, pendingInline)
                flushPendingInline(pendingInline, target)
            }
        }
    }

    private fun buildInlineBlock(
        tag: String,
        source: Element,
        preserveWhitespace: Boolean = false,
        trimBoundary: Boolean = true,
    ): Element {
        val block = Element(tag)
        collectInlineNodes(source, block, preserveWhitespace)
        if (trimBoundary) trimInlineBoundary(block)
        return block
    }

    private fun simplifyList(listElement: Element): Element? {
        val tag = listElement.normalName()
        val list = Element(tag)
        if (tag == "ol") {
            val start = listElement.attr("start").trim()
            if (start.isNotEmpty()) list.attr("start", start)
        }

        fun appendListItemsFrom(container: Element) {
            for (child in container.children()) {
                when (val childTag = child.normalName()) {
                    "li" -> simplifyListItem(child)?.let { list.appendChild(it) }
                    "ul", "ol" -> {
                        simplifyList(child)?.let { nested ->
                            val li = Element("li")
                            li.appendChild(nested)
                            list.appendChild(li)
                        }
                    }
                    else -> if (childTag !in IGNORED_TAGS) {
                        appendListItemsFrom(child)
                    }
                }
            }
        }

        appendListItemsFrom(listElement)
        return list.takeIf { it.childrenSize() > 0 }
    }

    private fun simplifyListItem(liElement: Element): Element? {
        val li = Element("li")
        val pendingInline = mutableListOf<Node>()

        fun walk(node: Element) {
            for (child in node.childNodes()) {
                when (child) {
                    is TextNode -> pendingInline.add(TextNode(child.wholeText))
                    is Element -> {
                        val tag = child.normalName()
                        when {
                            tag in IGNORED_TAGS -> Unit
                            tag == "ul" || tag == "ol" -> {
                                flushPendingNodes(pendingInline, li)
                                simplifyList(child)?.let { li.appendChild(it) }
                            }
                            tag == "br" -> {
                                if (pendingInline.isNotEmpty()) pendingInline.add(Element("br"))
                            }
                            tag == "img" -> simplifyImg(child)?.let { pendingInline.add(it) }
                            tag == "svg" -> pendingInline.addAll(extractSvgImages(child))
                            tag == "a" && child.attr("href").isBlank() -> walk(child)
                            tag in INLINE_TAGS -> simplifyInlineElement(child)?.let { pendingInline.add(it) }
                            tag == "p" || tag in BLOCK_CONTAINER_TAGS -> {
                                if (pendingInline.isNotEmpty() && !endsWithWhitespace(pendingInline)) {
                                    pendingInline.add(TextNode(" "))
                                }
                                walk(child)
                            }
                            else -> walk(child)
                        }
                    }
                }
            }
        }

        walk(liElement)
        flushPendingNodes(pendingInline, li)
        return li.takeIf { hasMeaningfulContent(it) || it.childrenSize() > 0 }
    }

    private fun simplifyTable(tableElement: Element): Element? {
        val table = Element("table")

        fun simplifyCell(cellElement: Element): Element {
            val cell = buildInlineBlock(cellElement.normalName(), cellElement)
            val colspan = cellElement.attr("colspan").trim()
            val rowspan = cellElement.attr("rowspan").trim()
            if (colspan.isNotEmpty()) cell.attr("colspan", colspan)
            if (rowspan.isNotEmpty()) cell.attr("rowspan", rowspan)
            return cell
        }

        fun simplifyRow(rowElement: Element): Element? {
            val tr = Element("tr")
            for (child in rowElement.children()) {
                val childTag = child.normalName()
                if (childTag == "td" || childTag == "th") {
                    tr.appendChild(simplifyCell(child))
                }
            }
            return tr.takeIf { it.childrenSize() > 0 }
        }

        for (child in tableElement.children()) {
            val tag = child.normalName()
            when {
                tag == "caption" -> {
                    val caption = buildInlineBlock("caption", child)
                    if (hasMeaningfulContent(caption)) table.appendChild(caption)
                }
                tag in TABLE_SECTION_TAGS -> {
                    val section = Element(tag)
                    for (row in child.children()) {
                        if (row.normalName() == "tr") {
                            simplifyRow(row)?.let { section.appendChild(it) }
                        }
                    }
                    if (section.childrenSize() > 0) table.appendChild(section)
                }
                tag == "tr" -> simplifyRow(child)?.let { table.appendChild(it) }
            }
        }

        return table.takeIf { table.selectFirst("tr") != null }
    }

    private fun simplifyInlineElement(
        element: Element,
        preserveWhitespace: Boolean = false,
    ): Element? {
        val tag = element.normalName()
        val clean = Element(tag)
        if (tag == "a") {
            val href = element.attr("href").trim()
            if (href.isNotEmpty()) clean.attr("href", href)
        }
        collectInlineNodes(element, clean, preserveWhitespace)
        return clean.takeIf { hasMeaningfulContent(it) }
    }

    private fun collectInlineNodes(
        source: Element,
        target: Element,
        preserveWhitespace: Boolean = false,
    ) {
        for (child in source.childNodes()) {
            when (child) {
                is TextNode -> appendText(target, child.wholeText, preserveWhitespace)
                is Element -> {
                    val tag = child.normalName()
                    when {
                        tag in IGNORED_TAGS -> Unit
                        tag == "br" -> target.appendChild(Element("br"))
                        tag == "img" -> simplifyImg(child)?.let { target.appendChild(it) }
                        tag == "svg" -> extractSvgImages(child).forEach { target.appendChild(it) }
                        tag == "a" && child.attr("href").isBlank() -> {
                            collectInlineNodes(child, target, preserveWhitespace)
                        }
                        tag in INLINE_TAGS -> {
                            simplifyInlineElement(child, preserveWhitespace)?.let { target.appendChild(it) }
                        }
                        else -> {
                            val isBlock = tag == "p" || tag in BLOCK_CONTAINER_TAGS || tag in HEADING_TAGS
                            if (!preserveWhitespace && isBlock && target.childNodeSize() > 0 && !endsWithWhitespace(target.childNodes())) {
                                target.appendChild(TextNode(" "))
                            }
                            collectInlineNodes(child, target, preserveWhitespace)
                        }
                    }
                }
            }
        }
    }

    private fun simplifyImg(imgElement: Element): Element? {
        val src = imgElement.attr("src").trim()
        if (src.isEmpty()) return null
        val img = Element("img").attr("src", src)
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

    private fun flushPendingInline(pendingInline: MutableList<Node>, target: Element) {
        if (pendingInline.isEmpty()) return
        val paragraph = Element("p")
        flushPendingNodes(pendingInline, paragraph)
        emitParagraphOrImage(paragraph, target)
    }

    private fun flushPendingNodes(pendingInline: MutableList<Node>, target: Element) {
        if (pendingInline.isEmpty()) return
        val container = Element("div")
        for (node in pendingInline) {
            if (node is TextNode) {
                appendText(container, node.wholeText, preserveWhitespace = false)
            } else {
                container.appendChild(node)
            }
        }
        pendingInline.clear()
        trimInlineBoundary(container)
        for (node in container.childNodes().toList()) {
            target.appendChild(node)
        }
    }

    private fun emitParagraphOrImage(paragraph: Element, target: Element) {
        if (paragraph.childrenSize() == 1 &&
            paragraph.child(0).normalName() == "img" &&
            paragraph.text().isBlank()
        ) {
            target.appendChild(paragraph.child(0))
            return
        }
        if (hasMeaningfulContent(paragraph)) {
            target.appendChild(paragraph)
        }
    }

    private fun trimInlineBoundary(element: Element) {
        while (element.childNodeSize() > 0) {
            val first = element.childNode(0)
            if (first is TextNode) {
                val trimmed = first.wholeText.trimStart()
                if (trimmed.isEmpty()) {
                    first.remove()
                } else {
                    first.text(trimmed)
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
                val trimmed = last.wholeText.trimEnd()
                if (trimmed.isEmpty()) {
                    last.remove()
                } else {
                    last.text(trimmed)
                    break
                }
            } else if (last is Element && last.normalName() == "br") {
                last.remove()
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
        var collapsed = collapseSpaces(text)
        if (collapsed.startsWith(' ') && endsWithWhitespace(target.childNodes())) {
            collapsed = collapsed.substring(1)
        }
        if (collapsed.isNotEmpty()) {
            target.appendChild(TextNode(collapsed))
        }
    }

    private fun hasMeaningfulContent(element: Element): Boolean {
        return element.text().isNotBlank() || element.selectFirst("img") != null
    }

    private fun endsWithWhitespace(nodes: List<Node>): Boolean {
        return when (val last = nodes.lastOrNull()) {
            is TextNode -> last.wholeText.lastOrNull()?.isWhitespace() == true
            is Element -> endsWithWhitespace(last.childNodes())
            else -> false
        }
    }

    private fun collapseSpaces(text: String): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var lastWasSpace = false
        for (ch in text) {
            if (ch.isWhitespace()) {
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
