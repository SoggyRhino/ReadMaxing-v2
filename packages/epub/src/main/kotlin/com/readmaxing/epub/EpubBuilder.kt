package com.readmaxing.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.DocumentType
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.XmlDeclaration
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubBuilder(title: String = "") {

    var title: String = title.trim()
        set(value) {
            field = value.trim()
        }

    var identifier: String = "urn:uuid:${UUID.randomUUID()}"
        set(value) {
            val trimmed = value.trim()
            require(trimmed.isNotEmpty()) { "Identifier must not be blank." }
            field = trimmed
        }

    var language: String = "en"
        set(value) {
            val trimmed = value.trim()
            require(trimmed.isNotEmpty()) { "Language must not be blank." }
            field = trimmed
        }

    var description: String? = null
        set(value) {
            field = value?.trim()?.ifEmpty { null }
        }

    var publisher: String? = null
        set(value) {
            field = value?.trim()?.ifEmpty { null }
        }

    var modified: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        set(value) {
            field = value.truncatedTo(ChronoUnit.SECONDS)
        }

    var stylesheet: String? = null

    private val authors = mutableListOf<String>()
    private val tags = mutableListOf<String>()
    private var coverResource: EpubResource? = null
    private val resources = linkedMapOf<String, EpubResource>()
    private val chapters = mutableListOf<ChapterEntry>()
    private val resourceHrefRemap = mutableMapOf<String, String>()

    fun author(name: String): EpubBuilder = apply {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Author name must not be blank." }
        authors.add(trimmed)
    }

    fun authors(names: Iterable<String>): EpubBuilder = apply { names.forEach(::author) }

    fun tag(name: String): EpubBuilder = apply {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Tag must not be blank." }
        tags.add(trimmed)
    }

    fun tags(names: Iterable<String>): EpubBuilder = apply { names.forEach(::tag) }

    fun cover(
        bytes: ByteArray,
        mediaType: String? = null,
        fileName: String? = null,
    ): EpubBuilder = apply {
        require(bytes.isNotEmpty()) { "Cover image bytes must not be empty." }
        val resolvedType = resolveImageMediaType(mediaType, fileName, bytes)
        val href = normalizeImageHref(fileName ?: "cover.${extensionForMediaType(resolvedType)}")
        registerCover(
            EpubResource.fromBytes(
                href = href,
                bytes = bytes,
                mediaType = resolvedType,
                properties = setOf("cover-image"),
                id = COVER_IMAGE_ID,
            ),
        )
    }

    fun cover(
        file: File,
        mediaType: String? = null,
        fileName: String? = null,
    ): EpubBuilder = apply {
        require(file.isFile) { "Cover image file not found: ${file.absolutePath}" }
        require(file.length() > 0L) { "Cover image file must not be empty: ${file.absolutePath}" }
        val resolvedName = fileName ?: file.name
        val resolvedType = resolveImageMediaType(mediaType, resolvedName, readHeaderBytes(file))
        val href = normalizeImageHref(resolvedName.ifBlank { "cover.${extensionForMediaType(resolvedType)}" })
        registerCover(
            EpubResource.fromFile(
                href = href,
                file = file,
                mediaType = resolvedType,
                properties = setOf("cover-image"),
                id = COVER_IMAGE_ID,
            ),
        )
    }

    fun image(
        path: String,
        bytes: ByteArray,
        mediaType: String? = null,
    ): EpubBuilder = apply {
        require(bytes.isNotEmpty()) { "Image bytes must not be empty." }
        val href = normalizeImageHref(path)
        val resolvedType = resolveImageMediaType(mediaType, href, bytes)
        registerResource(
            EpubResource.fromBytes(
                href = href,
                bytes = bytes,
                mediaType = resolvedType,
            ),
        )
    }

    fun image(
        file: File,
        path: String? = null,
        mediaType: String? = null,
    ): EpubBuilder = apply {
        require(file.isFile) { "Image file not found: ${file.absolutePath}" }
        require(file.length() > 0L) { "Image file must not be empty: ${file.absolutePath}" }
        val href = normalizeImageHref(path ?: file.name)
        val resolvedType = resolveImageMediaType(mediaType, href, readHeaderBytes(file))
        registerResource(
            EpubResource.fromFile(
                href = href,
                file = file,
                mediaType = resolvedType,
            ),
        )
    }

    fun resource(resource: EpubResource): EpubBuilder = apply {
        val normalizedHref = normalizeRelativePath(resource.href)
        val res = EpubResource(
            href = normalizedHref,
            mediaType = resource.mediaType,
            properties = resource.properties,
            id = resource.id,
            openStream = resource.openStream,
        )
        if (res.isCover) {
            registerCover(res)
        } else {
            registerResource(res)
        }
    }

    fun chapter(
        title: String,
        content: String,
        fileName: String? = null,
    ): EpubBuilder = apply {
        val normalizedHref = fileName?.let(::normalizeRelativePath)
        if (normalizedHref != null) {
            checkNotReserved(normalizedHref)
            checkNoResourceCollision(normalizedHref, includeCover = true)
            checkNoExplicitChapterCollision(normalizedHref)
        }
        chapters.add(
            ChapterEntry(
                title = title.trim(),
                content = content,
                explicitHref = normalizedHref,
            ),
        )
    }

    fun chapter(
        chapter: EpubChapter,
        fileName: String? = null,
    ): EpubBuilder = apply {
        val normalizedHref = fileName?.let(::normalizeRelativePath)
        if (normalizedHref != null) {
            checkNotReserved(normalizedHref)
            checkNoResourceCollision(normalizedHref, includeCover = true)
            checkNoExplicitChapterCollision(normalizedHref)
        }
        chapters.add(
            ChapterEntry(
                title = chapter.title.trim(),
                content = chapter.content,
                explicitHref = normalizedHref,
                sourceHref = chapter.href.ifBlank { null },
            ),
        )
    }

    fun textChapter(
        title: String,
        plainText: String,
        fileName: String? = null,
    ): EpubBuilder {
        val normalized = plainText.replace("\r\n", "\n").replace('\r', '\n')
        val paragraphs = BLANK_LINE_REGEX.split(normalized)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("") { paragraph ->
                val escapedLines = paragraph.split('\n').joinToString("<br/>") { escapeXml(it) }
                "<p>$escapedLines</p>"
            }
        return chapter(title = title, content = paragraphs, fileName = fileName)
    }

    fun build(): ByteArray {
        val baos = ByteArrayOutputStream()
        buildTo(baos)
        return baos.toByteArray()
    }

    fun buildToFile(file: File) {
        file.parentFile?.mkdirs()
        file.outputStream().buffered().use { buildTo(it) }
    }

    fun buildTo(outputStream: OutputStream) {
        check(title.isNotBlank()) { "EPUB title must not be blank." }
        check(chapters.isNotEmpty()) { "EPUB must contain at least one chapter." }

        val resolvedChapters = resolveChapters()
        val resolvedResources = resources.values.mapIndexed { index, res ->
            ResolvedResource(
                id = res.id.ifBlank { "resource-${index + 1}" },
                resource = res,
            )
        }

        val nonClosingOutput = object : java.io.FilterOutputStream(outputStream) {
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
            }

            override fun close() {
                flush()
            }
        }
        ZipOutputStream(nonClosingOutput).use { zip ->
            val createdDirs = HashSet<String>()

            writeStoredEntry(zip, MIMETYPE_PATH, MIMETYPE_BYTES)
            ensureDirs(zip, createdDirs, "META-INF")
            writeTextEntry(zip, CONTAINER_PATH, renderContainerXml())
            ensureDirs(zip, createdDirs, CONTENT_DIR)
            writeTextEntry(zip, "$CONTENT_DIR/$OPF_HREF", renderContentOpf(resolvedChapters, resolvedResources))
            writeTextEntry(zip, "$CONTENT_DIR/$NAV_HREF", renderNavXhtml(resolvedChapters))
            writeTextEntry(zip, "$CONTENT_DIR/$NCX_HREF", renderTocNcx(resolvedChapters))

            stylesheet?.let { css ->
                writeTextEntry(zip, "$CONTENT_DIR/$STYLESHEET_HREF", css)
            }

            val imageTargetsByLowerPath = buildResourceTargetLookup(resolvedResources)
            for ((index, chapter) in resolvedChapters.withIndex()) {
                val fullPath = "$CONTENT_DIR/${chapter.href}"
                ensureParentDir(zip, createdDirs, fullPath)
                writeTextEntry(zip, fullPath, renderChapterXhtml(chapter, index + 1, imageTargetsByLowerPath))
            }

            coverResource?.let { cover ->
                val fullPath = "$CONTENT_DIR/${cover.href}"
                ensureParentDir(zip, createdDirs, fullPath)
                writeResourceEntry(zip, fullPath, cover)
            }

            for (entry in resolvedResources) {
                val fullPath = "$CONTENT_DIR/${entry.resource.href}"
                ensureParentDir(zip, createdDirs, fullPath)
                writeResourceEntry(zip, fullPath, entry.resource)
            }

            zip.finish()
            zip.flush()
        }
    }

    private fun registerCover(resource: EpubResource) {
        checkNotReserved(resource.href)
        checkNoResourceCollision(resource.href, includeCover = false)
        checkNoExplicitChapterCollision(resource.href)
        coverResource = resource
    }

    private fun registerResource(resource: EpubResource) {
        checkNotReserved(resource.href)
        checkNoResourceCollision(resource.href, includeCover = true)
        checkNoExplicitChapterCollision(resource.href)
        resources[resource.href] = resource
    }

    private fun resolveChapters(): List<ResolvedChapter> {
        val width = maxOf(3, chapters.size.toString().length)
        val usedLowerHrefs = mutableSetOf<String>()
        usedLowerHrefs.addAll(RESERVED_HREFS)
        coverResource?.let { usedLowerHrefs.add(it.href.lowercase()) }
        resources.keys.forEach { usedLowerHrefs.add(it.lowercase()) }
        chapters.mapNotNull { it.explicitHref }.forEach { usedLowerHrefs.add(it.lowercase()) }

        return chapters.mapIndexed { index, chapter ->
            val href = chapter.explicitHref ?: run {
                val candidate = "chapter-${(index + 1).toString().padStart(width, '0')}.xhtml"
                if (!usedLowerHrefs.add(candidate.lowercase())) {
                    throw IllegalArgumentException(
                        "Generated chapter path '$candidate' collides with an existing resource.",
                    )
                }
                candidate
            }
            ResolvedChapter(
                id = "chapter-${index + 1}",
                href = href,
                title = chapter.title,
                content = chapter.content,
                sourceHref = chapter.sourceHref,
            )
        }
    }

    private fun renderContainerXml(): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">""")
        appendLine("""  <rootfiles>""")
        appendLine("""    <rootfile full-path="$CONTENT_DIR/$OPF_HREF" media-type="application/oebps-package+xml"/>""")
        appendLine("""  </rootfiles>""")
        append("""</container>""")
    }

    private fun renderContentOpf(
        resolvedChapters: List<ResolvedChapter>,
        resolvedResources: List<ResolvedResource>,
    ): String = buildString {
        val modifiedText = MODIFIED_FORMATTER.format(modified.atOffset(ZoneOffset.UTC))

        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="$UNIQUE_ID_ATTR">""")
        appendLine("""  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""")
        appendLine("""    <dc:identifier id="$UNIQUE_ID_ATTR">${escapeXml(identifier)}</dc:identifier>""")
        appendLine("""    <dc:title>${escapeXml(title)}</dc:title>""")
        appendLine("""    <dc:language>${escapeXml(language)}</dc:language>""")
        appendLine("""    <meta property="dcterms:modified">$modifiedText</meta>""")
        for (author in authors) {
            appendLine("""    <dc:creator>${escapeXml(author)}</dc:creator>""")
        }
        for (tag in tags) {
            appendLine("""    <dc:subject>${escapeXml(tag)}</dc:subject>""")
        }
        description?.let { appendLine("""    <dc:description>${escapeXml(it)}</dc:description>""") }
        publisher?.let { appendLine("""    <dc:publisher>${escapeXml(it)}</dc:publisher>""") }
        if (coverResource != null) {
            appendLine("""    <meta name="cover" content="$COVER_IMAGE_ID"/>""")
        }
        appendLine("""  </metadata>""")
        appendLine("""  <manifest>""")
        appendLine("""    <item id="$NAV_ID" href="$NAV_HREF" media-type="application/xhtml+xml" properties="nav"/>""")
        appendLine("""    <item id="$NCX_ID" href="$NCX_HREF" media-type="application/x-dtbncx+xml"/>""")
        if (stylesheet != null) {
            appendLine("""    <item id="$STYLESHEET_ID" href="$STYLESHEET_HREF" media-type="text/css"/>""")
        }
        coverResource?.let { cover ->
            val props = (cover.properties + "cover-image").joinToString(" ")
            appendLine(
                """    <item id="$COVER_IMAGE_ID" href="${escapeXmlAttr(percentEncodePath(cover.href))}" media-type="${escapeXmlAttr(cover.mediaType)}" properties="${escapeXmlAttr(props)}"/>""",
            )
        }
        for (chapter in resolvedChapters) {
            appendLine(
                """    <item id="${chapter.id}" href="${escapeXmlAttr(percentEncodePath(chapter.href))}" media-type="application/xhtml+xml"/>""",
            )
        }
        for ((id, res) in resolvedResources) {
            val propsAttr = if (res.properties.isNotEmpty()) {
                """ properties="${escapeXmlAttr(res.properties.joinToString(" "))}""""
            } else {
                ""
            }
            appendLine(
                """    <item id="${escapeXmlAttr(id)}" href="${escapeXmlAttr(percentEncodePath(res.href))}" media-type="${escapeXmlAttr(res.mediaType)}"$propsAttr/>""",
            )
        }
        appendLine("""  </manifest>""")
        appendLine("""  <spine toc="$NCX_ID">""")
        for (chapter in resolvedChapters) {
            appendLine("""    <itemref idref="${chapter.id}"/>""")
        }
        appendLine("""  </spine>""")
        append("""</package>""")
    }

    private fun renderNavXhtml(resolvedChapters: List<ResolvedChapter>): String = buildString {
        val langAttr = escapeXmlAttr(language)
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<!DOCTYPE html>""")
        appendLine("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$langAttr" lang="$langAttr">""")
        appendLine("""  <head>""")
        appendLine("""    <meta charset="UTF-8"/>""")
        appendLine("""    <title>${escapeXml(title)}</title>""")
        appendLine("""  </head>""")
        appendLine("""  <body>""")
        appendLine("""    <nav epub:type="toc" id="toc">""")
        appendLine("""      <h1>${escapeXml(title)}</h1>""")
        appendLine("""      <ol>""")
        resolvedChapters.forEachIndexed { index, chapter ->
            val tocTitle = chapter.title.ifBlank { "Chapter ${index + 1}" }
            appendLine(
                """        <li><a href="${escapeXmlAttr(percentEncodePath(chapter.href))}">${escapeXml(tocTitle)}</a></li>""",
            )
        }
        appendLine("""      </ol>""")
        appendLine("""    </nav>""")
        appendLine("""  </body>""")
        append("""</html>""")
    }

    private fun renderTocNcx(resolvedChapters: List<ResolvedChapter>): String = buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">""")
        appendLine("""  <head>""")
        appendLine("""    <meta name="dtb:uid" content="${escapeXmlAttr(identifier)}"/>""")
        appendLine("""    <meta name="dtb:depth" content="1"/>""")
        appendLine("""    <meta name="dtb:totalPageCount" content="0"/>""")
        appendLine("""    <meta name="dtb:maxPageNumber" content="0"/>""")
        appendLine("""  </head>""")
        appendLine("""  <docTitle><text>${escapeXml(title)}</text></docTitle>""")
        appendLine("""  <navMap>""")
        resolvedChapters.forEachIndexed { index, chapter ->
            val playOrder = index + 1
            val tocTitle = chapter.title.ifBlank { "Chapter $playOrder" }
            appendLine("""    <navPoint id="navPoint-$playOrder" playOrder="$playOrder">""")
            appendLine("""      <navLabel><text>${escapeXml(tocTitle)}</text></navLabel>""")
            appendLine("""      <content src="${escapeXmlAttr(percentEncodePath(chapter.href))}"/>""")
            appendLine("""    </navPoint>""")
        }
        appendLine("""  </navMap>""")
        append("""</ncx>""")
    }

    private fun renderChapterXhtml(
        chapter: ResolvedChapter,
        chapterNumber: Int,
        resourceTargetsByLowerPath: Map<String, String>,
    ): String = buildString {
        val langAttr = escapeXmlAttr(language)
        val pageTitle = chapter.title.ifBlank { "Chapter $chapterNumber" }
        val bodyHtml = normalizeChapterBody(chapter, resourceTargetsByLowerPath)
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<!DOCTYPE html>""")
        appendLine("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$langAttr" lang="$langAttr">""")
        appendLine("""  <head>""")
        appendLine("""    <meta charset="UTF-8"/>""")
        appendLine("""    <title>${escapeXml(pageTitle)}</title>""")
        if (stylesheet != null) {
            val depth = chapter.href.count { it == '/' }
            val cssHref = "../".repeat(depth) + STYLESHEET_HREF
            appendLine("""    <link rel="stylesheet" type="text/css" href="${escapeXmlAttr(percentEncodePath(cssHref))}"/>""")
        }
        appendLine("""  </head>""")
        appendLine("""  <body>""")
        if (bodyHtml.isNotEmpty()) appendLine(bodyHtml)
        appendLine("""  </body>""")
        append("""</html>""")
    }

    private fun buildResourceTargetLookup(resolvedResources: List<ResolvedResource>): Map<String, String> = buildMap {
        coverResource?.let { put(it.href.lowercase(), it.href) }
        for ((_, res) in resolvedResources) {
            put(res.href.lowercase(), res.href)
        }
        putAll(resourceHrefRemap)
    }

    private fun normalizeChapterBody(
        chapter: ResolvedChapter,
        resourceTargetsByLowerPath: Map<String, String>,
    ): String {
        val sanitized = stripIllegalXmlChars(chapter.content)
        if (sanitized.isBlank()) return ""

        val sourceNodes = if (HtmlSimplifier.looksLikeXhtml(sanitized)) {
            val doc = Jsoup.parse(sanitized, "", Parser.xmlParser())
            val body = doc.selectFirst("body")
            if (body != null) {
                body.childNodes().toList()
            } else {
                doc.childNodes().filter { it !is XmlDeclaration && it !is DocumentType }
            }
        } else {
            Jsoup.parse(sanitized).body().childNodes().toList()
        }

        val outDoc = Document.createShell("")
        outDoc.outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(Charsets.UTF_8)
            .prettyPrint(false)

        val outBody = outDoc.body()
        for (node in sourceNodes) {
            outBody.appendChild(node)
        }

        if (resourceTargetsByLowerPath.isNotEmpty()) {
            rewriteImageReferences(
                outBody = outBody,
                sourceDir = parentDir(chapter.sourceHref ?: chapter.href),
                targetDir = parentDir(chapter.href),
                resourceTargetsByLowerPath = resourceTargetsByLowerPath,
            )
        }

        return outBody.html()
    }

    private fun rewriteImageReferences(
        outBody: Element,
        sourceDir: String,
        targetDir: String,
        resourceTargetsByLowerPath: Map<String, String>,
    ) {
        fun rewriteAttr(element: Element, attrName: String) {
            if (!element.hasAttr(attrName)) return
            val raw = element.attr(attrName).trim()
            if (raw.isEmpty() || raw.startsWith("#") || isExternalOrDataUri(raw)) return

            val fragment = if ('#' in raw) "#${raw.substringAfter('#')}" else ""
            val decodedPath = percentDecodePath(raw.substringBefore('#').substringBefore('?'))
            val targetHref = resourceTargetsByLowerPath[resolveRelativePath(sourceDir, decodedPath).lowercase()]
                ?: resourceTargetsByLowerPath[resolveRelativePath("", decodedPath).lowercase()]
                ?: return
            val relativeTarget = computeRelativePath(targetDir, targetHref)
            element.attr(attrName, percentEncodePath(relativeTarget) + fragment)
        }

        for (img in outBody.select("img[src]")) rewriteAttr(img, "src")
        for (svgImage in outBody.select("image")) {
            rewriteAttr(svgImage, "href")
            rewriteAttr(svgImage, "xlink:href")
        }
    }

    private fun ensureParentDir(zip: ZipOutputStream, createdDirs: MutableSet<String>, fullPath: String) {
        val slash = fullPath.lastIndexOf('/')
        if (slash > 0) ensureDirs(zip, createdDirs, fullPath.substring(0, slash))
    }

    private fun ensureDirs(zip: ZipOutputStream, createdDirs: MutableSet<String>, dirPath: String) {
        val prefix = StringBuilder()
        for (segment in dirPath.split('/')) {
            if (segment.isEmpty()) continue
            prefix.append(segment).append('/')
            val entryName = prefix.toString()
            if (createdDirs.add(entryName)) {
                val entry = ZipEntry(entryName).apply {
                    method = ZipEntry.STORED
                    size = 0L
                    compressedSize = 0L
                    crc = 0L
                    timeLocal = FIXED_ZIP_TIME
                    extra = null
                }
                zip.putNextEntry(entry)
                zip.closeEntry()
            }
        }
    }

    private fun writeStoredEntry(zip: ZipOutputStream, path: String, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes) }.value
        val entry = ZipEntry(path).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc
            timeLocal = FIXED_ZIP_TIME
            extra = null
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeTextEntry(zip: ZipOutputStream, path: String, content: String) {
        val entry = ZipEntry(path).apply {
            method = ZipEntry.DEFLATED
            timeLocal = FIXED_ZIP_TIME
        }
        zip.putNextEntry(entry)
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun writeResourceEntry(zip: ZipOutputStream, path: String, resource: EpubResource) {
        if (isPrecompressedMediaType(resource.mediaType)) {
            val crc = CRC32()
            var totalSize = 0L
            val buffer = ByteArray(16 * 1024)
            resource.openStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    crc.update(buffer, 0, read)
                    totalSize += read
                }
            }
            val entry = ZipEntry(path).apply {
                method = ZipEntry.STORED
                size = totalSize
                compressedSize = totalSize
                this.crc = crc.value
                timeLocal = FIXED_ZIP_TIME
                extra = null
            }
            zip.putNextEntry(entry)
            resource.openStream().use { it.copyTo(zip) }
            zip.closeEntry()
        } else {
            val entry = ZipEntry(path).apply {
                method = ZipEntry.DEFLATED
                timeLocal = FIXED_ZIP_TIME
            }
            zip.putNextEntry(entry)
            resource.openStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }

    private fun readHeaderBytes(file: File, maxBytes: Int = 32): ByteArray {
        val buf = ByteArray(maxBytes)
        val read = file.inputStream().use { it.read(buf) }
        return if (read <= 0) ByteArray(0) else buf.copyOf(read)
    }

    private fun checkNotReserved(href: String) {
        if (href.lowercase() in RESERVED_HREFS) {
            throw IllegalArgumentException("Path '$href' conflicts with a reserved EPUB path.")
        }
    }

    private fun checkNoResourceCollision(href: String, includeCover: Boolean) {
        val lower = href.lowercase()
        if (includeCover && coverResource?.href?.equals(href, ignoreCase = true) == true) {
            throw IllegalArgumentException("Path '$href' collides with the cover image path.")
        }
        if (resources.keys.any { it.lowercase() == lower }) {
            throw IllegalArgumentException("Duplicate resource path: '$href'.")
        }
    }

    private fun checkNoExplicitChapterCollision(href: String) {
        val lower = href.lowercase()
        if (chapters.any { it.explicitHref?.lowercase() == lower }) {
            throw IllegalArgumentException("Path '$href' collides with an existing chapter path.")
        }
    }

    private fun normalizeImageHref(path: String): String {
        val cleaned = normalizeRelativePath(path)
        return if ('/' in cleaned) cleaned else "images/$cleaned"
    }

    private fun normalizeRelativePath(path: String): String {
        val normalized = path.replace('\\', '/').trimStart('/')
        require(normalized.isNotBlank()) { "Resource path must not be blank." }
        require(!normalized.endsWith('/')) { "Resource path must not end with '/': '$path'." }
        val segments = normalized.split('/')
        for (segment in segments) {
            require(segment.isNotEmpty() && segment != "." && segment != "..") {
                "Invalid resource path: '$path'."
            }
        }
        return segments.joinToString("/")
    }

    private data class ResolvedResource(
        val id: String,
        val resource: EpubResource,
    )

    private data class ChapterEntry(
        val title: String,
        val content: String,
        val explicitHref: String?,
        val sourceHref: String? = null,
    )

    private data class ResolvedChapter(
        val id: String,
        val href: String,
        val title: String,
        val content: String,
        val sourceHref: String? = null,
    )

    companion object {
        private const val MIMETYPE_PATH = "mimetype"
        private val MIMETYPE_BYTES = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        private const val CONTAINER_PATH = "META-INF/container.xml"
        private const val CONTENT_DIR = "OEBPS"
        private const val OPF_HREF = "content.opf"
        private const val NAV_HREF = "nav.xhtml"
        private const val NCX_HREF = "toc.ncx"
        private const val STYLESHEET_HREF = "styles.css"

        private const val UNIQUE_ID_ATTR = "pub-id"
        private const val NAV_ID = "nav"
        private const val NCX_ID = "ncx"
        private const val STYLESHEET_ID = "style"
        private const val COVER_IMAGE_ID = "cover-image"

        private val RESERVED_HREFS = setOf(OPF_HREF, NAV_HREF, NCX_HREF, STYLESHEET_HREF)
        private val MODIFIED_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
        private val FIXED_ZIP_TIME: LocalDateTime = LocalDateTime.of(2000, 1, 1, 0, 0)
        private val BLANK_LINE_REGEX = Regex("""\n\s*\n+""")

        private val STORED_IMAGE_MEDIA_TYPES = setOf(
            "image/jpeg",
            "image/png",
            "image/gif",
            "image/webp",
            "image/avif",
        )

        private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        fun fromEpub(epub: Epub): EpubBuilder {
            val meta = epub.metadata
            val builder = EpubBuilder(meta.title).apply {
                meta.identifier?.takeIf { it.isNotBlank() }?.let { identifier = it }
                language = meta.language
                description = meta.description
                publisher = meta.publisher
                meta.modified?.let { modified = it }
                authors(meta.authors.filter { it.isNotBlank() })
                tags(meta.tags.filter { it.isNotBlank() })
            }
            epub.chapters.forEach { builder.chapter(it) }

            for (res in epub.resources) {
                val decodedHref = percentDecodePath(res.href)
                if (decodedHref.equals(STYLESHEET_HREF, ignoreCase = true) && res.mediaType.equals("text/css", ignoreCase = true)) {
                    builder.stylesheet = res.readText()
                    continue
                }
                val normalizedHref = if (res.mediaType.startsWith("image/", ignoreCase = true)) {
                    builder.normalizeImageHref(decodedHref)
                } else {
                    builder.normalizeRelativePath(decodedHref)
                }
                val mappedResource = EpubResource(
                    href = normalizedHref,
                    mediaType = res.mediaType,
                    properties = res.properties,
                    id = res.id,
                    openStream = res.openStream,
                )
                builder.resource(mappedResource)
                val normalizedOriginal = resolveRelativePath("", decodedHref)
                if (normalizedOriginal.isNotEmpty()) {
                    builder.resourceHrefRemap[normalizedOriginal.lowercase()] = normalizedHref
                }
            }
            return builder
        }

        private fun isPrecompressedMediaType(mediaType: String): Boolean {
            val lower = mediaType.lowercase()
            return lower in STORED_IMAGE_MEDIA_TYPES ||
                lower.startsWith("audio/") ||
                lower.startsWith("video/")
        }

        private fun resolveImageMediaType(explicit: String?, path: String?, bytes: ByteArray): String {
            if (explicit != null) {
                val normalized = explicit.trim().lowercase()
                require(normalized.startsWith("image/") && normalized.length > "image/".length) {
                    "Invalid image media type: '$explicit'."
                }
                return normalized
            }
            path?.let(::mediaTypeFromExtension)?.let { return it }
            mediaTypeFromMagicBytes(bytes)?.let { return it }
            val location = if (path != null) " for '$path'" else ""
            throw IllegalArgumentException("Unable to determine image media type$location. Provide an explicit mediaType.")
        }

        private fun mediaTypeFromExtension(path: String): String? =
            when (path.substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "svg" -> "image/svg+xml"
                "avif" -> "image/avif"
                else -> null
            }

        private fun mediaTypeFromMagicBytes(bytes: ByteArray): String? {
            if (bytes.size >= PNG_MAGIC.size && PNG_MAGIC.indices.all { bytes[it] == PNG_MAGIC[it] }) return "image/png"
            if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) return "image/jpeg"
            if (bytes.size >= 6) {
                val head = String(bytes, 0, 6, Charsets.US_ASCII)
                if (head == "GIF87a" || head == "GIF89a") return "image/gif"
            }
            if (bytes.size >= 12 &&
                String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP"
            ) {
                return "image/webp"
            }
            val probe = String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8).trimStart()
            if (probe.startsWith("<svg", ignoreCase = true) ||
                (probe.startsWith("<?xml", ignoreCase = true) && probe.contains("<svg", ignoreCase = true))
            ) {
                return "image/svg+xml"
            }
            return null
        }

        private fun extensionForMediaType(mediaType: String): String = when (mediaType.lowercase()) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/svg+xml" -> "svg"
            "image/avif" -> "avif"
            else -> "bin"
        }

        private fun isExternalOrDataUri(uri: String): Boolean {
            val lower = uri.lowercase()
            return lower.startsWith("http://") ||
                lower.startsWith("https://") ||
                lower.startsWith("data:") ||
                lower.startsWith("mailto:")
        }

        private fun parentDir(path: String): String {
            val normalized = path.replace('\\', '/').trimStart('/')
            return if ('/' in normalized) normalized.substringBeforeLast('/') else ""
        }

        private fun resolveRelativePath(baseDir: String, relativePath: String): String {
            val cleaned = relativePath.replace('\\', '/')
            val combined = if (cleaned.startsWith('/') || baseDir.isBlank()) cleaned else "$baseDir/$cleaned"
            val stack = ArrayDeque<String>()
            for (part in combined.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (stack.isNotEmpty()) stack.removeLast()
                    else -> stack.addLast(part)
                }
            }
            return stack.joinToString("/")
        }

        private fun computeRelativePath(fromDir: String, toPath: String): String {
            val fromParts = fromDir.split('/').filter { it.isNotEmpty() }
            val toParts = toPath.split('/').filter { it.isNotEmpty() }
            var common = 0
            while (common < fromParts.size && common < toParts.size && fromParts[common] == toParts[common]) common++
            val up = List(fromParts.size - common) { ".." }
            val down = toParts.subList(common, toParts.size)
            return (up + down).joinToString("/")
        }

        private fun percentEncodePath(path: String): String =
            path.split('/').joinToString("/") { segment ->
                buildString(segment.length) {
                    for (byte in segment.toByteArray(Charsets.UTF_8)) {
                        val b = byte.toInt() and 0xFF
                        val isUnreserved = (b in 'A'.code..'Z'.code) ||
                            (b in 'a'.code..'z'.code) ||
                            (b in '0'.code..'9'.code) ||
                            b == '-'.code || b == '.'.code || b == '_'.code || b == '~'.code
                        if (isUnreserved) {
                            append(b.toChar())
                        } else {
                            append('%')
                            append("0123456789ABCDEF"[b ushr 4])
                            append("0123456789ABCDEF"[b and 0x0F])
                        }
                    }
                }
            }

        private fun percentDecodePath(input: String): String {
            if ('%' !in input) return input
            val result = StringBuilder(input.length)
            val byteBuffer = ByteArrayOutputStream()
            var i = 0
            while (i < input.length) {
                if (input[i] == '%' && i + 2 < input.length) {
                    val hi = hexDigit(input[i + 1])
                    val lo = hexDigit(input[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        byteBuffer.reset()
                        while (i + 2 < input.length && input[i] == '%') {
                            val h = hexDigit(input[i + 1])
                            val l = hexDigit(input[i + 2])
                            if (h < 0 || l < 0) break
                            byteBuffer.write((h shl 4) or l)
                            i += 3
                        }
                        result.append(String(byteBuffer.toByteArray(), Charsets.UTF_8))
                        continue
                    }
                }
                result.append(input[i])
                i += 1
            }
            return result.toString()
        }

        private fun hexDigit(ch: Char): Int = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> -1
        }

        private fun stripIllegalXmlChars(input: String): String {
            var needsClean = false
            var i = 0
            while (i < input.length) {
                val ch = input[i]
                if (Character.isHighSurrogate(ch)) {
                    if (i + 1 < input.length && Character.isLowSurrogate(input[i + 1])) {
                        i += 2
                        continue
                    }
                    needsClean = true
                    break
                } else if (Character.isLowSurrogate(ch) || isIllegalXmlChar(ch)) {
                    needsClean = true
                    break
                }
                i++
            }
            if (!needsClean) return input
            return buildString(input.length) {
                var j = 0
                while (j < input.length) {
                    val ch = input[j]
                    if (Character.isHighSurrogate(ch)) {
                        if (j + 1 < input.length && Character.isLowSurrogate(input[j + 1])) {
                            append(ch)
                            append(input[j + 1])
                            j += 2
                            continue
                        }
                    } else if (!Character.isLowSurrogate(ch) && !isIllegalXmlChar(ch)) {
                        append(ch)
                    }
                    j++
                }
            }
        }

        private fun isIllegalXmlChar(ch: Char): Boolean {
            val code = ch.code
            return (code in 0x00..0x08) || code == 0x0B || code == 0x0C ||
                (code in 0x0E..0x1F) || (code in 0xD800..0xDFFF) || code == 0xFFFE || code == 0xFFFF
        }

        private fun escapeXml(input: String): String {
            val clean = stripIllegalXmlChars(input)
            return buildString(clean.length) {
                for (ch in clean) {
                    when (ch) {
                        '&' -> append("&amp;")
                        '<' -> append("&lt;")
                        '>' -> append("&gt;")
                        else -> append(ch)
                    }
                }
            }
        }

        private fun escapeXmlAttr(input: String): String {
            val clean = stripIllegalXmlChars(input)
            return buildString(clean.length) {
                for (ch in clean) {
                    when (ch) {
                        '&' -> append("&amp;")
                        '<' -> append("&lt;")
                        '>' -> append("&gt;")
                        '"' -> append("&quot;")
                        '\'' -> append("&apos;")
                        else -> append(ch)
                    }
                }
            }
        }
    }
}

inline fun epub(title: String = "", block: EpubBuilder.() -> Unit): ByteArray =
    EpubBuilder(title).apply(block).build()
