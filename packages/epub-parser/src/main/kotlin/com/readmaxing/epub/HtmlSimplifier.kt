package com.readmaxing.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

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

    @JvmStatic
    fun simplify(html: String): String {
        if (html.isBlank()) return ""

        val sourceDoc = Jsoup.parse(html)
        val outDoc = Jsoup.parse("<html><head></head><body></body></html>")
        outDoc.outputSettings().prettyPrint(false)

        val outBody = outDoc.body()
        val pendingInline = mutableListOf<Node>()
        collectBodyChunks(sourceDoc.body(), outBody, pendingInline)
        flushPendingInline(pendingInline, outBody)

        return outDoc.outerHtml()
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
        when (val tag = element.normalName()) {
            in IGNORED_TAGS -> Unit
            in HEADING_TAGS -> {
                flushPendingInline(pendingInline, target)
                val heading = Element(tag)
                collectInlineNodes(element, heading)
                trimInlineBoundary(heading)
                if (hasMeaningfulContent(heading)) {
                    target.appendChild(heading)
                }
            }
            "p" -> {
                flushPendingInline(pendingInline, target)
                val paragraph = Element("p")
                collectInlineNodes(element, paragraph)
                trimInlineBoundary(paragraph)
                emitParagraphOrImage(paragraph, target)
            }
            "pre" -> {
                flushPendingInline(pendingInline, target)
                val pre = Element("pre")
                collectInlineNodes(element, pre, preserveWhitespace = true)
                if (hasMeaningfulContent(pre)) {
                    target.appendChild(pre)
                }
            }
            "blockquote" -> {
                flushPendingInline(pendingInline, target)
                val blockquote = Element("blockquote")
                val quoteInline = mutableListOf<Node>()
                collectBodyChunks(element, blockquote, quoteInline)
                flushPendingInline(quoteInline, blockquote)
                if (blockquote.childNodeSize() > 0) {
                    target.appendChild(blockquote)
                }
            }
            "ul", "ol" -> {
                flushPendingInline(pendingInline, target)
                simplifyList(element)?.let { target.appendChild(it) }
            }
            "table" -> {
                flushPendingInline(pendingInline, target)
                simplifyTable(element)?.let { target.appendChild(it) }
            }
            "hr" -> {
                flushPendingInline(pendingInline, target)
                target.appendChild(Element("hr"))
            }
            "img" -> {
                flushPendingInline(pendingInline, target)
                simplifyImg(element)?.let { target.appendChild(it) }
            }
            "svg" -> {
                flushPendingInline(pendingInline, target)
                for (svgImg in element.select("image")) {
                    val href = svgImg.attr("xlink:href").ifBlank { svgImg.attr("href") }.trim()
                    if (href.isNotEmpty()) {
                        target.appendChild(Element("img").attr("src", href))
                    }
                }
            }
            "br" -> {
                if (pendingInline.isNotEmpty()) {
                    pendingInline.add(Element("br"))
                }
            }
            in INLINE_TAGS -> {
                val simplified = simplifyInlineElement(element)
                if (simplified != null) {
                    pendingInline.add(simplified)
                }
            }
            in BLOCK_CONTAINER_TAGS -> {
                flushPendingInline(pendingInline, target)
                collectBodyChunks(element, target, pendingInline)
                flushPendingInline(pendingInline, target)
            }
            else -> {
                collectBodyChunks(element, target, pendingInline)
            }
        }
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

        fun flushToLi() {
            val trimmed = trimBoundaryNodes(pendingInline)
            pendingInline.clear()
            for (node in trimmed) {
                li.appendChild(node)
            }
        }

        fun walk(node: Element) {
            for (child in node.childNodes()) {
                when (child) {
                    is TextNode -> pendingInline.add(TextNode(child.wholeText))
                    is Element -> {
                        when (child.normalName()) {
                            in IGNORED_TAGS -> Unit
                            "ul", "ol" -> {
                                flushToLi()
                                simplifyList(child)?.let { li.appendChild(it) }
                            }

                            "br" -> {
                                if (pendingInline.isNotEmpty()) pendingInline.add(Element("br"))
                            }

                            "img" -> simplifyImg(child)?.let { pendingInline.add(it) }
                            in INLINE_TAGS -> simplifyInlineElement(child)?.let { pendingInline.add(it) }
                            "p", in BLOCK_CONTAINER_TAGS -> {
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
        flushToLi()
        return li.takeIf { hasMeaningfulContent(it) || it.childrenSize() > 0 }
    }

    private fun simplifyTable(tableElement: Element): Element? {
        val table = Element("table")

        fun simplifyCell(cellElement: Element): Element {
            val cell = Element(cellElement.normalName())
            val colspan = cellElement.attr("colspan").trim()
            val rowspan = cellElement.attr("rowspan").trim()
            if (colspan.isNotEmpty()) cell.attr("colspan", colspan)
            if (rowspan.isNotEmpty()) cell.attr("rowspan", rowspan)
            collectInlineNodes(cellElement, cell)
            trimInlineBoundary(cell)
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
                    val caption = Element("caption")
                    collectInlineNodes(child, caption)
                    trimInlineBoundary(caption)
                    if (hasMeaningfulContent(caption)) {
                        table.appendChild(caption)
                    }
                }
                tag in TABLE_SECTION_TAGS -> {
                    val section = Element(tag)
                    for (row in child.children()) {
                        if (row.normalName() == "tr") {
                            simplifyRow(row)?.let { section.appendChild(it) }
                        }
                    }
                    if (section.childrenSize() > 0) {
                        table.appendChild(section)
                    }
                }
                tag == "tr" -> {
                    simplifyRow(child)?.let { table.appendChild(it) }
                }
            }
        }

        return table.takeIf { table.select("tr").isNotEmpty() }
    }

    private fun simplifyInlineElement(element: Element): Element? {
        val tag = element.normalName()
        val clean = Element(tag)
        if (tag == "a") {
            val href = element.attr("href").trim()
            if (href.isNotEmpty()) clean.attr("href", href)
        }
        collectInlineNodes(element, clean)
        return clean.takeIf { hasMeaningfulContent(it) }
    }

    private fun collectInlineNodes(
        source: Element,
        target: Element,
        preserveWhitespace: Boolean = false,
    ) {
        for (child in source.childNodes()) {
            when (child) {
                is TextNode -> {
                    val text = if (preserveWhitespace) child.wholeText else collapseSpaces(child.wholeText)
                    if (text.isNotEmpty()) {
                        target.appendChild(TextNode(text))
                    }
                }
                is Element -> {
                    val tag = child.normalName()
                    when {
                        tag in IGNORED_TAGS -> Unit
                        tag == "br" -> target.appendChild(Element("br"))
                        tag == "img" -> simplifyImg(child)?.let { target.appendChild(it) }
                        tag in INLINE_TAGS -> simplifyInlineElement(child)?.let { target.appendChild(it) }
                        else -> {
                            val isBlock = tag == "p" || tag in BLOCK_CONTAINER_TAGS || tag in HEADING_TAGS
                            if (isBlock && target.childNodeSize() > 0 && !endsWithWhitespace(target.childNodes())) {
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
        val alt = imgElement.attr("alt")
        if (imgElement.hasAttr("alt")) {
            img.attr("alt", alt)
        }
        return img
    }

    private fun flushPendingInline(pendingInline: MutableList<Node>, target: Element) {
        if (pendingInline.isEmpty()) return
        val trimmed = trimBoundaryNodes(pendingInline)
        pendingInline.clear()
        if (trimmed.isEmpty()) return

        val paragraph = Element("p")
        for (node in trimmed) {
            if (node is TextNode) {
                val collapsed = collapseSpaces(node.wholeText)
                if (collapsed.isNotEmpty()) paragraph.appendChild(TextNode(collapsed))
            } else {
                paragraph.appendChild(node)
            }
        }
        trimInlineBoundary(paragraph)
        emitParagraphOrImage(paragraph, target)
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

    private fun trimBoundaryNodes(nodes: List<Node>): List<Node> {
        val mutable = nodes.toMutableList()
        while (mutable.isNotEmpty()) {
            val first = mutable.first()
            if (first is TextNode && first.wholeText.isBlank()) {
                mutable.removeAt(0)
            } else if (first is Element && first.normalName() == "br") {
                mutable.removeAt(0)
            } else {
                break
            }
        }
        while (mutable.isNotEmpty()) {
            val last = mutable.last()
            if (last is TextNode && last.wholeText.isBlank()) {
                mutable.removeAt(mutable.lastIndex)
            } else if (last is Element && last.normalName() == "br") {
                mutable.removeAt(mutable.lastIndex)
            } else {
                break
            }
        }
        return mutable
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

    private fun hasMeaningfulContent(element: Element): Boolean {
        return element.text().isNotBlank() || element.select("img").isNotEmpty()
    }

    private fun endsWithWhitespace(nodes: List<Node>): Boolean {
        val last = nodes.lastOrNull() ?: return false
        return last is TextNode && last.wholeText.lastOrNull()?.isWhitespace() == true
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
