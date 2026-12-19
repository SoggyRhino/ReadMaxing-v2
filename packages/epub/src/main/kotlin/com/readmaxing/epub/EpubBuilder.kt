package com.readmaxing.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.DocumentType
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

class EpubBuilder @JvmOverloads constructor(
    title: String = "",
) {
    private var title: String = title.trim()
    private var identifier: String = "urn:uuid:${UUID.randomUUID()}"
    private var language: String = "en"
    private var description: String? = null
    private var publisher: String? = null
    private var modified: Instant = Instant.now().truncatedTo(ChronoUnit.SECONDS)
    private var stylesheet: String? = null

    private val authors = mutableListOf<String>()
    private val tags = mutableListOf<String>()
    private var coverImage: ImageEntry? = null
    private val images = linkedMapOf<String, ImageEntry>()
    private val chapters = mutableListOf<ChapterEntry>()
    private val imageHrefRemap = mutableMapOf<String, String>()

    fun setTitle(title: String): EpubBuilder {
        this.title = title.trim()
        return this
    }

    fun setIdentifier(identifier: String): EpubBuilder {
        val trimmed = identifier.trim()
        require(trimmed.isNotEmpty()) { "EPUB identifier must not be blank." }
        this.identifier = trimmed
        return this
    }

    fun setLanguage(language: String): EpubBuilder {
        val trimmed = language.trim()
        require(trimmed.isNotEmpty()) { "EPUB language must not be blank." }
        this.language = trimmed
        return this
    }

    fun setDescription(description: String): EpubBuilder {
        this.description = description.trim().ifEmpty { null }
        return this
    }

    fun setPublisher(publisher: String): EpubBuilder {
        this.publisher = publisher.trim().ifEmpty { null }
        return this
    }

    fun setModified(modified: Instant): EpubBuilder {
        this.modified = modified.truncatedTo(ChronoUnit.SECONDS)
        return this
    }

    fun addAuthor(author: String): EpubBuilder {
        val trimmed = author.trim()
        require(trimmed.isNotEmpty()) { "Author must not be blank." }
        authors.add(trimmed)
        return this
    }

    fun addAuthors(authors: Iterable<String>): EpubBuilder {
        authors.forEach(::addAuthor)
        return this
    }

    fun addTag(tag: String): EpubBuilder {
        val trimmed = tag.trim()
        require(trimmed.isNotEmpty()) { "Tag must not be blank." }
        tags.add(trimmed)
        return this
    }

    fun addTags(tags: Iterable<String>): EpubBuilder {
        tags.forEach(::addTag)
        return this
    }

    @JvmOverloads
    fun setCoverImage(
        bytes: ByteArray,
        mediaType: String? = null,
        fileName: String? = null,
    ): EpubBuilder {
        require(bytes.isNotEmpty()) { "Cover image bytes must not be empty." }
        val resolvedMediaType = resolveImageMediaType(mediaType, fileName, bytes)
        val href = if (fileName != null) {
            normalizeImageHref(fileName)
        } else {
            "images/cover.${extensionForMediaType(resolvedMediaType)}"
        }
        checkNotReserved(href)
        checkNoImageCollision(href, includeCover = false)
        checkNoExplicitChapterCollision(href)
        coverImage = ImageEntry(
            href = href,
            mediaType = resolvedMediaType,
            bytes = bytes.copyOf(),
        )
        return this
    }

    @JvmOverloads
    fun setCoverImage(
        file: File,
        mediaType: String? = null,
    ): EpubBuilder {
        return setCoverImage(
            bytes = file.readBytes(),
            mediaType = mediaType,
            fileName = file.name,
        )
    }

    fun setCoverImage(image: Image): EpubBuilder {
        return setCoverImage(
            bytes = image.bytes,
            mediaType = image.mediaType.ifBlank { null },
            fileName = image.href.ifBlank { null },
        )
    }

    @JvmOverloads
    fun addImage(
        path: String,
        bytes: ByteArray,
        mediaType: String? = null,
    ): EpubBuilder {
        require(bytes.isNotEmpty()) { "Image bytes must not be empty for '$path'." }
        val href = normalizeImageHref(path)
        val resolvedMediaType = resolveImageMediaType(mediaType, href, bytes)
        checkNotReserved(href)
        checkNoImageCollision(href, includeCover = true)
        checkNoExplicitChapterCollision(href)
        images[href] = ImageEntry(
            href = href,
            mediaType = resolvedMediaType,
            bytes = bytes.copyOf(),
        )
        return this
    }

    @JvmOverloads
    fun addImage(
        file: File,
        path: String = file.name,
        mediaType: String? = null,
    ): EpubBuilder {
        return addImage(
            path = path,
            bytes = file.readBytes(),
            mediaType = mediaType,
        )
    }

    fun addImage(image: Image): EpubBuilder {
        val path = image.href.ifBlank {
            throw IllegalArgumentException("Image href must not be blank.")
        }
        return addImage(
            path = path,
            bytes = image.bytes,
            mediaType = image.mediaType.ifBlank { null },
        )
    }

    @JvmOverloads
    fun addChapter(
        title: String,
        content: String,
        fileName: String? = null,
    ): EpubBuilder {
        val normalizedHref = fileName?.let(::normalizeChapterHref)
        if (normalizedHref != null) {
            checkNotReserved(normalizedHref)
            checkNoImageCollision(normalizedHref, includeCover = true)
            checkNoExplicitChapterCollision(normalizedHref)
        }
        chapters.add(
            ChapterEntry(
                title = title.trim(),
                content = content,
                explicitHref = normalizedHref,
            ),
        )
        return this
    }

    @JvmOverloads
    fun addChapter(
        chapter: Chapter,
        fileName: String? = null,
    ): EpubBuilder {
        val normalizedHref = fileName?.let(::normalizeChapterHref)
        if (normalizedHref != null) {
            checkNotReserved(normalizedHref)
            checkNoImageCollision(normalizedHref, includeCover = true)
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
        return this
    }

    fun addChapters(chapters: Iterable<Chapter>): EpubBuilder {
        chapters.forEach { addChapter(it) }
        return this
    }

    @JvmOverloads
    fun addTextChapter(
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
        return addChapter(title = title, content = paragraphs, fileName = fileName)
    }

    fun setStylesheet(css: String): EpubBuilder {
        this.stylesheet = css
        return this
    }

    fun build(): ByteArray {
        val baos = ByteArrayOutputStream()
        buildTo(baos)
        return baos.toByteArray()
    }

    fun buildTo(outputStream: OutputStream) {
        check(title.isNotBlank()) { "EPUB title must not be blank." }
        check(chapters.isNotEmpty()) { "EPUB must contain at least one chapter." }

        val resolvedChapters = resolveChapters()
        val resolvedImages = images.values.mapIndexed { index, entry ->
            ResolvedImage(
                id = "image-${index + 1}",
                href = entry.href,
                mediaType = entry.mediaType,
                bytes = entry.bytes,
            )
        }

        val zip = ZipOutputStream(outputStream)
        val createdDirs = HashSet<String>()

        writeStoredEntry(zip, MIMETYPE_PATH, MIMETYPE_BYTES)
        ensureDirs(zip, createdDirs, "META-INF")
        writeTextEntry(zip, CONTAINER_PATH, renderContainerXml())
        ensureDirs(zip, createdDirs, CONTENT_DIR)
        writeTextEntry(zip, "$CONTENT_DIR/$OPF_HREF", renderContentOpf(resolvedChapters, resolvedImages))
        writeTextEntry(zip, "$CONTENT_DIR/$NAV_HREF", renderNavXhtml(resolvedChapters))
        writeTextEntry(zip, "$CONTENT_DIR/$NCX_HREF", renderTocNcx(resolvedChapters))

        val css = stylesheet
        if (css != null) {
            writeTextEntry(zip, "$CONTENT_DIR/$STYLESHEET_HREF", css)
        }

        val imageTargetsByLowerPath = buildImageTargetLookup(resolvedImages)
        for ((index, chapter) in resolvedChapters.withIndex()) {
            val fullPath = "$CONTENT_DIR/${chapter.href}"
            ensureParentDir(zip, createdDirs, fullPath)
            writeTextEntry(zip, fullPath, renderChapterXhtml(chapter, index + 1, imageTargetsByLowerPath))
        }

        val cover = coverImage
        if (cover != null) {
            val fullPath = "$CONTENT_DIR/${cover.href}"
            ensureParentDir(zip, createdDirs, fullPath)
            writeMediaEntry(zip, fullPath, cover.bytes, cover.mediaType)
        }

        for (image in resolvedImages) {
            val fullPath = "$CONTENT_DIR/${image.href}"
            ensureParentDir(zip, createdDirs, fullPath)
            writeMediaEntry(zip, fullPath, image.bytes, image.mediaType)
        }

        zip.finish()
        zip.flush()
    }

    fun buildToFile(file: File) {
        file.parentFile?.mkdirs()
        file.outputStream().buffered().use { buildTo(it) }
    }

    private fun resolveChapters(): List<ResolvedChapter> {
        val width = maxOf(3, chapters.size.toString().length)
        val usedLowerHrefs = mutableSetOf<String>()
        usedLowerHrefs.addAll(RESERVED_HREFS)
        coverImage?.let { usedLowerHrefs.add(it.href.lowercase()) }
        images.keys.forEach { usedLowerHrefs.add(it.lowercase()) }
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
        resolvedImages: List<ResolvedImage>,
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
        description?.let {
            appendLine("""    <dc:description>${escapeXml(it)}</dc:description>""")
        }
        publisher?.let {
            appendLine("""    <dc:publisher>${escapeXml(it)}</dc:publisher>""")
        }
        if (coverImage != null) {
            appendLine("""    <meta name="cover" content="$COVER_IMAGE_ID"/>""")
        }
        appendLine("""  </metadata>""")
        appendLine("""  <manifest>""")
        appendLine("""    <item id="$NAV_ID" href="$NAV_HREF" media-type="application/xhtml+xml" properties="nav"/>""")
        appendLine("""    <item id="$NCX_ID" href="$NCX_HREF" media-type="application/x-dtbncx+xml"/>""")
        if (stylesheet != null) {
            appendLine("""    <item id="$STYLESHEET_ID" href="$STYLESHEET_HREF" media-type="text/css"/>""")
        }
        coverImage?.let { cover ->
            appendLine(
                """    <item id="$COVER_IMAGE_ID" href="${escapeXmlAttr(percentEncodePath(cover.href))}" media-type="${escapeXmlAttr(cover.mediaType)}" properties="cover-image"/>""",
            )
        }
        for (chapter in resolvedChapters) {
            appendLine(
                """    <item id="${chapter.id}" href="${escapeXmlAttr(percentEncodePath(chapter.href))}" media-type="application/xhtml+xml"/>""",
            )
        }
        for (image in resolvedImages) {
            appendLine(
                """    <item id="${image.id}" href="${escapeXmlAttr(percentEncodePath(image.href))}" media-type="${escapeXmlAttr(image.mediaType)}"/>""",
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
        appendLine("""  <docTitle>""")
        appendLine("""    <text>${escapeXml(title)}</text>""")
        appendLine("""  </docTitle>""")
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
        imageTargetsByLowerPath: Map<String, String>,
    ): String = buildString {
        val langAttr = escapeXmlAttr(language)
        val pageTitle = chapter.title.ifBlank { "Chapter $chapterNumber" }
        val bodyHtml = normalizeChapterBody(chapter, imageTargetsByLowerPath)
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
        if (bodyHtml.isNotEmpty()) {
            appendLine(bodyHtml)
        }
        appendLine("""  </body>""")
        append("""</html>""")
    }

    private fun buildImageTargetLookup(resolvedImages: List<ResolvedImage>): Map<String, String> = buildMap {
        coverImage?.let { put(it.href.lowercase(), it.href) }
        for (image in resolvedImages) {
            put(image.href.lowercase(), image.href)
        }
        putAll(imageHrefRemap)
    }

    private fun normalizeChapterBody(
        chapter: ResolvedChapter,
        imageTargetsByLowerPath: Map<String, String>,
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

        if (imageTargetsByLowerPath.isNotEmpty()) {
            rewriteImageReferences(
                outBody = outBody,
                sourceDir = parentDir(chapter.sourceHref ?: chapter.href),
                targetDir = parentDir(chapter.href),
                imageTargetsByLowerPath = imageTargetsByLowerPath,
            )
        }

        return outBody.html()
    }

    private fun rewriteImageReferences(
        outBody: org.jsoup.nodes.Element,
        sourceDir: String,
        targetDir: String,
        imageTargetsByLowerPath: Map<String, String>,
    ) {
        fun rewriteAttr(element: org.jsoup.nodes.Element, attrName: String) {
            if (!element.hasAttr(attrName)) return
            val raw = element.attr(attrName).trim()
            if (raw.isEmpty() || raw.startsWith("#") || isExternalOrDataUri(raw)) return

            val fragment = if ('#' in raw) "#${raw.substringAfter('#')}" else ""
            val pathPart = raw.substringBefore('#').substringBefore('?')
            val decodedPath = percentDecodePath(pathPart)
            val resolvedOriginal = resolveRelativePath(sourceDir, decodedPath)
            val targetHref = imageTargetsByLowerPath[resolvedOriginal.lowercase()]
                ?: imageTargetsByLowerPath[resolveRelativePath("", decodedPath).lowercase()]
                ?: return
            val relativeTarget = computeRelativePath(targetDir, targetHref)
            element.attr(attrName, percentEncodePath(relativeTarget) + fragment)
        }

        for (img in outBody.select("img[src]")) {
            rewriteAttr(img, "src")
        }
        for (svgImage in outBody.select("image")) {
            rewriteAttr(svgImage, "href")
            rewriteAttr(svgImage, "xlink:href")
        }
    }

    private fun ensureParentDir(zip: ZipOutputStream, createdDirs: MutableSet<String>, fullPath: String) {
        val slash = fullPath.lastIndexOf('/')
        if (slash > 0) {
            ensureDirs(zip, createdDirs, fullPath.substring(0, slash))
        }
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

    private fun writeDeflatedEntry(zip: ZipOutputStream, path: String, bytes: ByteArray) {
        val entry = ZipEntry(path).apply {
            method = ZipEntry.DEFLATED
            timeLocal = FIXED_ZIP_TIME
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeTextEntry(zip: ZipOutputStream, path: String, content: String) {
        writeDeflatedEntry(zip, path, content.toByteArray(Charsets.UTF_8))
    }

    private fun writeMediaEntry(zip: ZipOutputStream, path: String, bytes: ByteArray, mediaType: String) {
        if (isPrecompressedMediaType(mediaType)) {
            writeStoredEntry(zip, path, bytes)
        } else {
            writeDeflatedEntry(zip, path, bytes)
        }
    }

    private fun checkNotReserved(href: String) {
        if (href.lowercase() in RESERVED_HREFS) {
            throw IllegalArgumentException("Path '$href' conflicts with a reserved EPUB path.")
        }
    }

    private fun checkNoImageCollision(href: String, includeCover: Boolean) {
        val lower = href.lowercase()
        if (includeCover && coverImage?.href?.equals(href, ignoreCase = true) == true) {
            throw IllegalArgumentException("Path '$href' collides with the cover image path.")
        }
        if (images.keys.any { it.lowercase() == lower }) {
            throw IllegalArgumentException("Duplicate image path: '$href'.")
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

    private fun normalizeChapterHref(path: String): String {
        return normalizeRelativePath(path)
    }

    private fun normalizeRelativePath(path: String): String {
        var normalized = path.replace('\\', '/').trimStart('/')
        if (normalized.startsWith("$CONTENT_DIR/", ignoreCase = true)) {
            normalized = normalized.substring(CONTENT_DIR.length + 1)
        }
        if (normalized.isBlank() || normalized.endsWith('/')) {
            throw IllegalArgumentException("Invalid resource path: '$path'.")
        }
        val segments = normalized.split('/')
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                throw IllegalArgumentException("Invalid resource path: '$path'.")
            }
        }
        return segments.joinToString("/")
    }

    private data class ImageEntry(
        val href: String,
        val mediaType: String,
        val bytes: ByteArray,
    )

    private data class ResolvedImage(
        val id: String,
        val href: String,
        val mediaType: String,
        val bytes: ByteArray,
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

        private val RESERVED_HREFS = setOf(
            OPF_HREF,
            NAV_HREF,
            NCX_HREF,
            STYLESHEET_HREF,
        )

        private val MODIFIED_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")

        private val FIXED_ZIP_TIME: LocalDateTime = LocalDateTime.of(2000, 1, 1, 0, 0)

        private val STORED_IMAGE_MEDIA_TYPES = setOf(
            "image/jpeg",
            "image/png",
            "image/gif",
            "image/webp",
            "image/avif",
        )

        private fun isPrecompressedMediaType(mediaType: String): Boolean {
            val lower = mediaType.lowercase()
            return lower in STORED_IMAGE_MEDIA_TYPES ||
                lower.startsWith("audio/") ||
                lower.startsWith("video/")
        }

        private val BLANK_LINE_REGEX = Regex("""\n\s*\n+""")

        private val PNG_MAGIC = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )

        @JvmStatic
        fun fromNovel(novel: Novel): EpubBuilder {
            val builder = EpubBuilder(novel.title)
            novel.authors.filter { it.isNotBlank() }.forEach(builder::addAuthor)
            novel.tags.filter { it.isNotBlank() }.forEach(builder::addTag)
            novel.chapters.forEach { builder.addChapter(it) }

            val explicitCover = novel.images.values.firstOrNull { it.isCover }
            var coverAssigned = false
            for ((resolvedPath, image) in novel.images) {
                val rawPath = image.href.ifBlank { resolvedPath }
                val path = percentDecodePath(rawPath)
                val mediaType = image.mediaType.ifBlank { null }
                val isCover = if (explicitCover != null) {
                    image === explicitCover
                } else {
                    !coverAssigned && (
                        image.id.equals(COVER_IMAGE_ID, ignoreCase = true) ||
                            image.id.equals("cover", ignoreCase = true)
                        )
                }
                val targetHref = if (isCover) {
                    builder.setCoverImage(
                        bytes = image.bytes,
                        mediaType = mediaType,
                        fileName = path,
                    )
                    coverAssigned = true
                    builder.coverImage!!.href
                } else {
                    builder.addImage(
                        path = path,
                        bytes = image.bytes,
                        mediaType = mediaType,
                    )
                    builder.images.values.last().href
                }
                val normalizedOriginal = resolveRelativePath("", percentDecodePath(path))
                if (normalizedOriginal.isNotEmpty()) {
                    builder.imageHrefRemap[normalizedOriginal.lowercase()] = targetHref
                }
            }
            return builder
        }

        internal fun resolveImageMediaType(
            explicit: String?,
            path: String?,
            bytes: ByteArray,
        ): String {
            if (explicit != null) {
                val normalized = explicit.trim().lowercase()
                require(normalized.startsWith("image/") && normalized.length > "image/".length) {
                    "Invalid image media type: '$explicit'."
                }
                return normalized
            }

            val fromExtension = path?.let(::mediaTypeFromExtension)
            if (fromExtension != null) return fromExtension

            val fromBytes = mediaTypeFromMagicBytes(bytes)
            if (fromBytes != null) return fromBytes

            val location = if (path != null) " for '$path'" else ""
            throw IllegalArgumentException(
                "Unable to determine image media type$location. Provide an explicit mediaType.",
            )
        }

        private fun mediaTypeFromExtension(path: String): String? {
            val fileName = path.substringAfterLast('/')
            val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
            return when (ext) {
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "gif" -> "image/gif"
                "webp" -> "image/webp"
                "svg" -> "image/svg+xml"
                "avif" -> "image/avif"
                else -> null
            }
        }

        private fun mediaTypeFromMagicBytes(bytes: ByteArray): String? {
            if (bytes.size >= PNG_MAGIC.size &&
                PNG_MAGIC.indices.all { bytes[it] == PNG_MAGIC[it] }
            ) {
                return "image/png"
            }
            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte()
            ) {
                return "image/jpeg"
            }
            if (bytes.size >= 6 &&
                bytes[0] == 'G'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == '8'.code.toByte() &&
                (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
                bytes[5] == 'a'.code.toByte()
            ) {
                return "image/gif"
            }
            if (bytes.size >= 12 &&
                bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
            ) {
                return "image/webp"
            }
            val prefix = String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8)
                .trimStart()
                .lowercase()
            if (prefix.startsWith("<svg") || (prefix.startsWith("<?xml") && "<svg" in prefix)) {
                return "image/svg+xml"
            }
            return null
        }

        private fun extensionForMediaType(mediaType: String): String = when (mediaType.lowercase()) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/svg+xml" -> "svg"
            "image/avif" -> "avif"
            else -> throw IllegalArgumentException(
                "Unsupported cover media type '$mediaType' without an explicit fileName.",
            )
        }

        private fun stripIllegalXmlChars(input: String): String {
            var needsClean = false
            for (ch in input) {
                if (isIllegalXmlChar(ch)) {
                    needsClean = true
                    break
                }
            }
            if (!needsClean) return input
            return buildString(input.length) {
                for (ch in input) {
                    if (!isIllegalXmlChar(ch)) append(ch)
                }
            }
        }

        private fun isIllegalXmlChar(ch: Char): Boolean {
            val code = ch.code
            return (code in 0x00..0x08) ||
                code == 0x0B ||
                code == 0x0C ||
                (code in 0x0E..0x1F) ||
                code == 0xFFFE ||
                code == 0xFFFF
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
            while (common < fromParts.size && common < toParts.size && fromParts[common] == toParts[common]) {
                common++
            }
            val up = List(fromParts.size - common) { ".." }
            val down = toParts.subList(common, toParts.size)
            return (up + down).joinToString("/")
        }

        private fun percentEncodePath(path: String): String {
            return path.split('/').joinToString("/") { segment ->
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
