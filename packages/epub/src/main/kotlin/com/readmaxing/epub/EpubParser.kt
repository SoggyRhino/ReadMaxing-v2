package com.readmaxing.epub

import com.readmaxing.epub.zip.ZipDecoder
import java.io.Closeable
import java.io.File
import java.io.InputStream

class EpubParser @JvmOverloads constructor(
    private val archive: ZipDecoder,
    private val simplifyHtml: Boolean = false,
) : Closeable {
    @JvmOverloads
    constructor(
        inputStream: InputStream,
        simplifyHtml: Boolean = false,
    ) : this(ZipDecoder.fromStream(inputStream), simplifyHtml)

    override fun close() {
        archive.close()
    }

    companion object {
        private const val CONTAINER_FILE_PATH = "META-INF/container.xml"
        private const val DC_NAMESPACE = "http://purl.org/dc/elements/1.1/"
        private const val EPUB_OPS_NAMESPACE = "http://www.idpf.org/2007/ops"
        private const val NCX_MEDIA_TYPE = "application/x-dtbncx+xml"
        private val WHITESPACE_REGEX = Regex("\\s+")

        @JvmStatic
        @JvmOverloads
        fun fromFile(
            file: File,
            simplifyHtml: Boolean = false,
        ): EpubParser {
            return EpubParser(ZipDecoder.fromFile(file), simplifyHtml)
        }

        @JvmStatic
        @JvmOverloads
        fun fromBytes(
            bytes: ByteArray,
            simplifyHtml: Boolean = false,
        ): EpubParser {
            return EpubParser(ZipDecoder.fromBytes(bytes), simplifyHtml)
        }
    }

    fun parse(): Novel {
        val rootFilePath = parseRootFilePath()
        val baseDirectory = archive.parentDirectory(rootFilePath)

        val rootBytes = archive.findBytes(rootFilePath)
            ?: throw IllegalStateException("Root OPF file not found at '$rootFilePath'.")
        val packageElement = XmlDocument.parse(rootBytes).root

        val metadata = parseMetadata(packageElement)
        val manifest = parseManifest(packageElement, baseDirectory)
        val spineSections = parseSpine(packageElement, manifest)
        val sections = resolveChapters(packageElement, manifest, spineSections)

        val images = buildMap {
            for ((id, href, resolvedPath, mediaType) in manifest.items) {
                if (!mediaType.startsWith("image/", ignoreCase = true)) continue
                val data = archive.findBytes(resolvedPath) ?: continue
                put(
                    resolvedPath,
                    Image(
                        id = id,
                        href = href,
                        mediaType = mediaType,
                        bytes = data,
                    ),
                )
            }
        }

        val chapters = sections.map { section ->
            Chapter(
                title = section.title.orEmpty(),
                content = parseChapterContent(section.item),
                imagesRefs = emptyList(),
            )
        }

        return Novel(
            title = metadata.title,
            authors = metadata.authors,
            tags = metadata.tags,
            hash = archive.sha256,
            chapters = chapters,
            images = images,
        )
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
        val containerBytes = archive.findBytes(CONTAINER_FILE_PATH)
            ?: throw IllegalStateException("Container file '$CONTAINER_FILE_PATH' not found.")
        val rootFileElement = XmlDocument.parse(containerBytes).root
            .firstDescendant("rootfile")
            ?: throw IllegalStateException("No <rootfile> element found in container.xml.")

        return rootFileElement.attr("full-path")
            ?: throw IllegalStateException("full-path attribute not found on <rootfile>.")
    }

    private fun parseMetadata(packageElement: XmlElement): ParsedMetadata {
        val metadataElement = packageElement.firstChild("metadata")
            ?: return ParsedMetadata()

        var title = ""
        val authors = mutableListOf<String>()
        val tags = mutableListOf<String>()

        for (element in metadataElement.descendants()) {
            val isDublinCore = element.namespaceUri == DC_NAMESPACE ||
                element.prefix == "dc" ||
                element.tagName.startsWith("dc:")

            if (!isDublinCore) continue
            val text = element.text
            if (text.isEmpty()) continue

            when (element.localName) {
                "title" -> if (title.isEmpty()) title = text
                "creator" -> authors.add(text)
                "subject" -> tags.add(text)
            }
        }

        return ParsedMetadata(title = title, authors = authors, tags = tags)
    }

    private fun parseManifest(
        packageElement: XmlElement,
        baseDirectory: String,
    ): Manifest {
        val manifestElement = packageElement.firstChild("manifest")
            ?: return Manifest(emptyList())

        val items = manifestElement.children("item").mapNotNull { element ->
            val id = element.attr("id") ?: return@mapNotNull null
            val href = element.attr("href") ?: return@mapNotNull null
            val mediaType = element.attr("media-type").orEmpty()
            val properties = element.attr("properties")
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
        packageElement: XmlElement,
        manifest: Manifest,
    ): List<Section> {
        val spineElement = packageElement.firstChild("spine")
            ?: return emptyList()

        return spineElement.children("itemref").mapNotNull { itemRef ->
            val idRef = itemRef.attr("idref") ?: return@mapNotNull null
            val item = manifest.byId[idRef] ?: return@mapNotNull null
            val isLinear = !itemRef.attr("linear").equals("no", ignoreCase = true)
            Section(item = item, linear = isLinear)
        }
    }

    /**
     * Resolves ordered chapters using the spine as the authoritative reading order
     * (skipping nav and non-linear items) and enriches chapter titles from:
     * 1. EPUB 3 Navigation Document (`properties="nav"`)
     * 2. EPUB 2 NCX TOC (`<spine toc="...">` or `application/x-dtbncx+xml`)
     *
     * If the spine is empty, falls back to deduplicated TOC sections.
     */
    private fun resolveChapters(
        packageElement: XmlElement,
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
        packageElement: XmlElement,
        manifest: Manifest,
    ): List<Section> {
        // Attempt 1: EPUB 3 Navigation document
        val navItem = manifest.items.firstOrNull { "nav" in it.properties }
        if (navItem != null) {
            val navSections = parseEpub3Nav(navItem, manifest)
            if (navSections.isNotEmpty()) {
                return navSections
            }
        }

        // Attempt 2: EPUB 2 NCX TOC document
        val tocId = packageElement.firstChild("spine")?.attr("toc")
        val ncxItem = tocId?.let { manifest.byId[it] }
            ?: manifest.items.firstOrNull { it.mediaType.equals(NCX_MEDIA_TYPE, ignoreCase = true) }
        if (ncxItem != null) {
            val ncxSections = parseNcxNav(ncxItem, manifest)
            if (ncxSections.isNotEmpty()) {
                return ncxSections
            }
        }

        return emptyList()
    }

    private fun parseEpub3Nav(
        navItem: ManifestItem,
        manifest: Manifest,
    ): List<Section> {
        val navBytes = archive.findBytes(navItem.resolvedPath) ?: return emptyList()
        val navElements = XmlDocument.parse(navBytes).root.descendants("nav")

        fun navType(nav: XmlElement): String? =
            nav.attrNS(EPUB_OPS_NAMESPACE, "type")
                ?: nav.attr("epub:type")
                ?: nav.attr("type")

        val tocNav = navElements.firstOrNull { nav ->
            navType(nav)?.split(WHITESPACE_REGEX)?.contains("toc") == true
        } ?: navElements.firstOrNull { nav ->
            navType(nav) == null
        } ?: return emptyList()

        val navBaseDir = archive.parentDirectory(navItem.resolvedPath)
        val sections = mutableListOf<Section>()

        fun findDirectLink(element: XmlElement): XmlElement? {
            for (child in element.children()) {
                when (child.localName) {
                    "a" -> return child
                    "ol" -> continue
                    else -> findDirectLink(child)?.let { return it }
                }
            }
            return null
        }

        fun walkListItems(olElement: XmlElement) {
            for (li in olElement.children("li")) {
                val link = findDirectLink(li)
                val href = link?.attr("href")
                if (link != null && href != null) {
                    val item = manifest.resolve(archive, navBaseDir, href)
                    if (item != null) {
                        sections.add(Section(item = item, title = link.text))
                    }
                }
                li.children("ol").forEach(::walkListItems)
            }
        }

        val topLevelOls = tocNav.children("ol")
        if (topLevelOls.isNotEmpty()) {
            topLevelOls.forEach(::walkListItems)
        } else {
            // Fallback for non-standard nav markup
            for (link in tocNav.descendants("a")) {
                val href = link.attr("href") ?: continue
                val item = manifest.resolve(archive, navBaseDir, href) ?: continue
                sections.add(Section(item = item, title = link.text))
            }
        }

        return sections
    }

    private fun parseNcxNav(
        ncxItem: ManifestItem,
        manifest: Manifest,
    ): List<Section> {
        val ncxBytes = archive.findBytes(ncxItem.resolvedPath) ?: return emptyList()
        val navMap = XmlDocument.parse(ncxBytes).root
            .firstDescendant("navMap")
            ?: return emptyList()

        val ncxBaseDir = archive.parentDirectory(ncxItem.resolvedPath)
        val sections = mutableListOf<Section>()

        fun walkNavPoints(parent: XmlElement) {
            for (navPoint in parent.children("navPoint")) {
                val title = navPoint.firstChild("navLabel")
                    ?.firstChild("text")
                    ?.text
                    .orEmpty()
                val src = navPoint.firstChild("content")?.attr("src")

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

    private data class ParsedMetadata(
        val title: String = "",
        val authors: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
    )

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
}

data class Novel(
    val title: String,
    val authors: List<String>,
    val tags: List<String>,
    val hash: String,
    val chapters: List<Chapter>,
    val images: Map<String, Image>,
)

data class Chapter(
    val title: String,
    val content: String,
    val imagesRefs: List<String>,
)

data class Image(
    val id: String = "",
    val href: String = "",
    val mediaType: String = "",
    val bytes: ByteArray = ByteArray(0),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Image) return false
        return id == other.id &&
            href == other.href &&
            mediaType == other.mediaType &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + href.hashCode()
        result = 31 * result + mediaType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}
