package com.readmaxing.epub

import com.readmaxing.epub.zip.ZipDecoder
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class EpubParser(
    private val archive: ZipDecoder,
    private val simplifyHtml: Boolean = false,
) : Closeable {
    constructor(
        inputStream: InputStream,
        simplifyHtml: Boolean = false,
        tempDir: File? = null,
    ) : this(ZipDecoder.fromStream(inputStream, tempDir = tempDir), simplifyHtml)

    override fun close() {
        archive.close()
    }

    fun parse(): Epub {
        checkForDrm()

        val rootFilePath = parseRootFilePath()
        val baseDirectory = archive.parentDirectory(rootFilePath)

        val rootXml = archive.readText(rootFilePath)
            ?: throw IllegalStateException("Root OPF file not found at '$rootFilePath'.")
        val opfDoc = parseXml(rootXml)
        val packageElement = opfDoc.children().firstOrNull { it.localName() == "package" }
            ?: opfDoc.children().firstOrNull()
            ?: throw IllegalStateException("No <package> element found in '$rootFilePath'.")

        val metadata = parseMetadata(packageElement)
        val manifest = parseManifest(packageElement, baseDirectory)
        val coverItemId = resolveCoverItemId(packageElement, manifest)
        val spineSections = parseSpine(packageElement, manifest)
        val sections = resolveChapters(packageElement, manifest, spineSections)

        val spinePaths = spineSections.mapTo(HashSet()) { it.item.resolvedPath }
        val tocId = packageElement.firstChildByLocalName("spine")?.attrOrNull("toc")

        val resources = buildList {
            for (item in manifest.items) {
                if (item.resolvedPath in spinePaths) continue
                if ("nav" in item.properties) continue
                if (item.id == tocId || item.mediaType.equals(NCX_MEDIA_TYPE, ignoreCase = true)) continue
                if (item.resolvedPath !in archive) continue

                val properties = if (item.id == coverItemId && "cover-image" !in item.properties) {
                    item.properties + "cover-image"
                } else {
                    item.properties
                }
                val normalizedHref = archive.resolvePath("", item.href)
                val resolvedPath = item.resolvedPath
                add(
                    EpubResource(
                        href = normalizedHref,
                        mediaType = item.mediaType,
                        properties = properties,
                        id = item.id,
                        openStream = {
                            archive.openStream(resolvedPath)
                                ?: throw FileNotFoundException("Resource not found in archive: '$resolvedPath'")
                        },
                    ),
                )
            }
        }

        val chapters = sections.map { section ->
            EpubChapter(
                title = section.title.orEmpty(),
                href = archive.resolvePath("", section.item.href),
                id = section.item.id,
                contentProvider = { parseChapterContent(section.item) },
            )
        }

        return Epub(
            metadata = metadata,
            chapters = chapters,
            resources = resources,
            hash = archive.sha256,
            closeable = archive,
        )
    }

    private fun checkForDrm() {
        val encryptionXml = archive.readText(ENCRYPTION_FILE_PATH) ?: return
        val doc = parseXml(encryptionXml)
        val encryptedEntries = doc.allElements.filter { it.localName() == "EncryptedData" }
        for (encryptedData in encryptedEntries) {
            val algorithm = encryptedData.firstDescendantByLocalName("EncryptionMethod")
                ?.attrOrNull("Algorithm")
            if (algorithm == null || algorithm !in FONT_OBFUSCATION_ALGORITHMS) {
                throw DrmProtectedEpubException(
                    "EPUB is DRM-protected (encrypted via ${algorithm ?: "unknown algorithm"}).",
                )
            }
        }
    }

    private fun resolveCoverItemId(
        packageElement: Element,
        manifest: Manifest,
    ): String? {
        manifest.items.firstOrNull { "cover-image" in it.properties }?.let { return it.id }

        val metadataElement = packageElement.firstChildByLocalName("metadata") ?: return null
        for (meta in metadataElement.childrenByLocalName("meta")) {
            if (meta.attrOrNull("name").equals("cover", ignoreCase = true)) {
                val contentId = meta.attrOrNull("content")
                if (contentId != null && contentId in manifest.byId) {
                    return contentId
                }
            }
        }
        return null
    }

    private fun parseChapterContent(item: ManifestItem): String {
        val rawHtml = archive.readText(item.resolvedPath).orEmpty()
        return if (simplifyHtml) {
            HtmlSimplifier.simplify(rawHtml)
        } else {
            rawHtml
        }
    }

    private fun parseRootFilePath(): String {
        val containerXml = archive.readText(CONTAINER_FILE_PATH)
            ?: throw IllegalStateException("Container file '$CONTAINER_FILE_PATH' not found.")
        val rootFileElement = parseXml(containerXml)
            .allElements
            .firstOrNull { it.localName() == "rootfile" }
            ?: throw IllegalStateException("No <rootfile> element found in container.xml.")

        return rootFileElement.attrOrNull("full-path")
            ?: throw IllegalStateException("full-path attribute not found on <rootfile>.")
    }

    private fun parseMetadata(packageElement: Element): EpubMetadata {
        val metadataElement = packageElement.firstChildByLocalName("metadata")
            ?: return EpubMetadata(title = "")

        val dcPrefixes = findNamespacePrefixes(packageElement, metadataElement, namespaceUri = DC_NAMESPACE) + "dc"
        val uniqueIdAttr = packageElement.attrOrNull("unique-identifier")

        var title = ""
        val authors = mutableListOf<String>()
        val tags = mutableListOf<String>()
        var language: String? = null
        var identifier: String? = null
        var fallbackIdentifier: String? = null
        var description: String? = null
        var publisher: String? = null
        var modified: Instant? = null

        for (element in metadataElement.allElements) {
            if (element === metadataElement) continue
            val tag = element.tagName()
            val prefix = if (':' in tag) tag.substringBefore(':') else ""
            val isDublinCore = prefix in dcPrefixes || tag.startsWith("dc:", ignoreCase = true)
            val text = element.text().trim()
            if (text.isEmpty()) continue

            if (isDublinCore) {
                when (element.localName()) {
                    "title" -> if (title.isEmpty()) title = text
                    "creator" -> authors.add(text)
                    "subject" -> tags.add(text)
                    "language" -> if (language == null) language = text
                    "identifier" -> {
                        if (uniqueIdAttr != null && element.attrOrNull("id") == uniqueIdAttr) {
                            identifier = text
                        } else if (fallbackIdentifier == null) {
                            fallbackIdentifier = text
                        }
                    }
                    "description" -> if (description == null) description = text
                    "publisher" -> if (publisher == null) publisher = text
                }
            } else if (element.localName() == "meta" && element.attrOrNull("property") == "dcterms:modified") {
                if (modified == null) {
                    modified = runCatching { Instant.parse(text) }.getOrNull()
                }
            }
        }

        return EpubMetadata(
            title = title,
            authors = authors,
            tags = tags,
            language = language ?: "en",
            identifier = identifier ?: fallbackIdentifier,
            description = description,
            publisher = publisher,
            modified = modified,
        )
    }

    private fun parseManifest(
        packageElement: Element,
        baseDirectory: String,
    ): Manifest {
        val manifestElement = packageElement.firstChildByLocalName("manifest")
            ?: return Manifest(emptyList())

        val items = manifestElement.childrenByLocalName("item").mapNotNull { element ->
            val id = element.attrOrNull("id") ?: return@mapNotNull null
            val href = element.attrOrNull("href") ?: return@mapNotNull null
            val mediaType = element.attrOrNull("media-type").orEmpty()
            val properties = element.attrOrNull("properties")
                ?.split(WHITESPACE_REGEX)
                ?.filter { it.isNotBlank() }
                ?.toSet()
                ?: emptySet()

            ManifestItem(
                id = id,
                href = href,
                resolvedPath = archive.resolvePath(baseDirectory, href),
                mediaType = mediaType,
                properties = properties,
            )
        }

        return Manifest(items)
    }

    private fun parseSpine(
        packageElement: Element,
        manifest: Manifest,
    ): List<Section> {
        val spineElement = packageElement.firstChildByLocalName("spine")
            ?: return emptyList()

        return spineElement.childrenByLocalName("itemref").mapNotNull { itemRef ->
            val idRef = itemRef.attrOrNull("idref") ?: return@mapNotNull null
            val item = manifest.byId[idRef] ?: return@mapNotNull null
            val isLinear = !itemRef.attrOrNull("linear").equals("no", ignoreCase = true)
            Section(item = item, linear = isLinear)
        }
    }

    private fun resolveChapters(
        packageElement: Element,
        manifest: Manifest,
        spineSections: List<Section>,
    ): List<Section> {
        val tocSections = parseTocSections(packageElement, manifest)

        val linearSpine = spineSections.filter { "nav" !in it.item.properties && it.linear }
        val orderedSpine = linearSpine.ifEmpty { spineSections }

        if (orderedSpine.isEmpty()) {
            return tocSections.distinctBy { it.item.resolvedPath }
        }

        val titlesByPath = buildMap {
            for ((item, title) in tocSections) {
                if (!title.isNullOrBlank()) {
                    putIfAbsent(item.resolvedPath, title)
                }
            }
        }

        return orderedSpine.map { section ->
            val tocTitle = titlesByPath[section.item.resolvedPath]
            if (tocTitle != null) section.copy(title = tocTitle) else section
        }
    }

    private fun parseTocSections(
        packageElement: Element,
        manifest: Manifest,
    ): List<Section> {
        val navItem = manifest.items.firstOrNull { "nav" in it.properties }
        if (navItem != null) {
            val navSections = parseEpub3Nav(navItem, manifest)
            if (navSections.isNotEmpty()) return navSections
        }

        val tocId = packageElement.firstChildByLocalName("spine")?.attrOrNull("toc")
        val ncxItem = tocId?.let { manifest.byId[it] }
            ?: manifest.items.firstOrNull { it.mediaType.equals(NCX_MEDIA_TYPE, ignoreCase = true) }
        if (ncxItem != null) {
            val ncxSections = parseNcxNav(ncxItem, manifest)
            if (ncxSections.isNotEmpty()) return ncxSections
        }

        return emptyList()
    }

    private fun parseEpub3Nav(
        navItem: ManifestItem,
        manifest: Manifest,
    ): List<Section> {
        val navXml = archive.readText(navItem.resolvedPath) ?: return emptyList()
        val navDoc = parseXml(navXml)
        val rootElement = navDoc.children().firstOrNull() ?: return emptyList()
        val navElements = rootElement.descendantsByLocalName("nav")
        val epubPrefixes = findNamespacePrefixes(rootElement, namespaceUri = EPUB_OPS_NAMESPACE) + "epub"

        fun navType(nav: Element): String? {
            for (prefix in epubPrefixes) {
                val attrName = if (prefix.isEmpty()) "type" else "$prefix:type"
                nav.attrOrNull(attrName)?.let { return it }
            }
            return nav.attrOrNull("type")
        }

        val tocNav = navElements.firstOrNull { nav ->
            navType(nav)?.split(WHITESPACE_REGEX)?.contains("toc") == true
        } ?: navElements.firstOrNull { nav ->
            navType(nav) == null
        } ?: return emptyList()

        val navBaseDir = archive.parentDirectory(navItem.resolvedPath)
        val sections = mutableListOf<Section>()

        fun findDirectLink(element: Element): Element? {
            for (child in element.children()) {
                when (child.localName()) {
                    "a" -> return child
                    "ol" -> continue
                    else -> findDirectLink(child)?.let { return it }
                }
            }
            return null
        }

        fun walkListItems(olElement: Element) {
            for (li in olElement.childrenByLocalName("li")) {
                val link = findDirectLink(li)
                val href = link?.attrOrNull("href")
                if (link != null && href != null) {
                    val item = manifest.resolve(archive, navBaseDir, href)
                    if (item != null) {
                        sections.add(Section(item = item, title = link.text().trim()))
                    }
                }
                li.childrenByLocalName("ol").forEach(::walkListItems)
            }
        }

        val topLevelOls = tocNav.childrenByLocalName("ol")
        if (topLevelOls.isNotEmpty()) {
            topLevelOls.forEach(::walkListItems)
        } else {
            for (link in tocNav.descendantsByLocalName("a")) {
                val href = link.attrOrNull("href") ?: continue
                val item = manifest.resolve(archive, navBaseDir, href) ?: continue
                sections.add(Section(item = item, title = link.text().trim()))
            }
        }

        return sections
    }

    private fun parseNcxNav(
        ncxItem: ManifestItem,
        manifest: Manifest,
    ): List<Section> {
        val ncxXml = archive.readText(ncxItem.resolvedPath) ?: return emptyList()
        val navMap = parseXml(ncxXml)
            .allElements
            .firstOrNull { it.localName() == "navMap" }
            ?: return emptyList()

        val ncxBaseDir = archive.parentDirectory(ncxItem.resolvedPath)
        val sections = mutableListOf<Section>()

        fun walkNavPoints(parent: Element) {
            for (navPoint in parent.childrenByLocalName("navPoint")) {
                val title = navPoint.firstChildByLocalName("navLabel")
                    ?.firstChildByLocalName("text")
                    ?.text()
                    ?.trim()
                    .orEmpty()
                val src = navPoint.firstChildByLocalName("content")?.attrOrNull("src")

                if (src != null) {
                    val item = manifest.resolve(archive, ncxBaseDir, src)
                    if (item != null) {
                        sections.add(Section(item = item, title = title))
                    }
                }

                walkNavPoints(navPoint)
            }
        }

        walkNavPoints(navMap)
        return sections
    }

    private class Manifest(val items: List<ManifestItem>) {
        val byId: Map<String, ManifestItem> = items.associateBy { it.id }
        private val byPath: Map<String, ManifestItem> = items.associateBy { it.resolvedPath }
        private val byLowerPath: Map<String, ManifestItem> = items.associateBy { it.resolvedPath.lowercase() }

        fun resolve(archive: ZipDecoder, baseDir: String, href: String): ManifestItem? {
            if (href.substringBefore('#').substringBefore('?').isBlank()) return null
            val resolved = archive.resolvePath(baseDir, href)
            if (resolved.isEmpty()) return null
            return byPath[resolved] ?: byLowerPath[resolved.lowercase()]
        }
    }

    private data class ManifestItem(
        val id: String,
        val href: String,
        val resolvedPath: String,
        val mediaType: String,
        val properties: Set<String> = emptySet(),
    )

    private data class Section(
        val item: ManifestItem,
        val title: String? = null,
        val linear: Boolean = true,
    )

    companion object {
        private const val CONTAINER_FILE_PATH = "META-INF/container.xml"
        private const val ENCRYPTION_FILE_PATH = "META-INF/encryption.xml"
        private const val DC_NAMESPACE = "http://purl.org/dc/elements/1.1/"
        private const val EPUB_OPS_NAMESPACE = "http://www.idpf.org/2007/ops"
        private const val NCX_MEDIA_TYPE = "application/x-dtbncx+xml"
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val FONT_OBFUSCATION_ALGORITHMS = setOf(
            "http://www.idpf.org/2008/embedding",
            "http://ns.adobe.com/pdf/enc#RC",
        )

        fun fromFile(file: File, simplifyHtml: Boolean = false): EpubParser =
            EpubParser(ZipDecoder.fromFile(file), simplifyHtml)

        fun fromBytes(bytes: ByteArray, simplifyHtml: Boolean = false): EpubParser =
            EpubParser(ZipDecoder.fromBytes(bytes), simplifyHtml)

        private fun parseXml(xml: String): Document =
            Jsoup.parse(xml, "", Parser.xmlParser())

        private fun Element.localName(): String = tagName().substringAfter(':')

        private fun Element.attrOrNull(name: String): String? =
            if (hasAttr(name)) attr(name).takeIf { it.isNotBlank() } else null

        private fun Element.childrenByLocalName(name: String): List<Element> =
            children().filter { it.localName() == name }

        private fun Element.firstChildByLocalName(name: String): Element? =
            children().firstOrNull { it.localName() == name }

        private fun Element.firstDescendantByLocalName(name: String): Element? =
            allElements.firstOrNull { it !== this && it.localName() == name }

        private fun Element.descendantsByLocalName(name: String): List<Element> =
            allElements.filter { it !== this && it.localName() == name }

        private fun findNamespacePrefixes(vararg elements: Element, namespaceUri: String): Set<String> {
            val prefixes = mutableSetOf<String>()
            for (element in elements) {
                for (attr in element.attributes()) {
                    if (attr.value == namespaceUri) {
                        when {
                            attr.key == "xmlns" -> prefixes.add("")
                            attr.key.startsWith("xmlns:") -> prefixes.add(attr.key.substringAfter("xmlns:"))
                        }
                    }
                }
            }
            return prefixes
        }
    }
}
