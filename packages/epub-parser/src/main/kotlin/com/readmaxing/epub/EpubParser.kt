package com.readmaxing.epub

import java.io.File
import java.io.InputStream

class EpubParser private constructor(
    private val simplifyHtml: Boolean = false,
    archiveProvider: () -> ZipArchive,
) {
    private val archive: ZipArchive by lazy(archiveProvider)

    @JvmOverloads
    constructor(
        inputStream: InputStream,
        simplifyHtml: Boolean = false,
    ) : this(simplifyHtml, { ZipArchive.fromStream(inputStream) })

    @JvmOverloads
    constructor(
        archive: ZipArchive,
        simplifyHtml: Boolean = false,
    ) : this(simplifyHtml, { archive })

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
            return EpubParser(simplifyHtml) { ZipArchive.fromFile(file) }
        }

        @JvmStatic
        @JvmOverloads
        fun fromBytes(
            bytes: ByteArray,
            simplifyHtml: Boolean = false,
        ): EpubParser {
            return EpubParser(simplifyHtml) { ZipArchive.fromBytes(bytes) }
        }
    }

    fun parse(): Novel {
        val archive = this.archive
        val rootFilePath = parseRootFilePath(archive)
        val baseDirectory = archive.parentDirectory(rootFilePath)

        val rootBytes = archive.findBytes(rootFilePath)
            ?: throw IllegalStateException("Root OPF file not found at '$rootFilePath'.")
        val packageElement = XmlDocument.parse(rootBytes).root

        val metadata = parseMetadata(packageElement)
        val manifestItems = parseManifest(packageElement, archive, baseDirectory)
        val itemsById = manifestItems.associateBy { it.id }
        val itemsByPath = manifestItems.associateBy { it.resolvedPath }

        val spineSections = parseSpine(packageElement, itemsById)
        val sections = resolveChapters(
            packageElement = packageElement,
            archive = archive,
            manifestItems = manifestItems,
            itemsById = itemsById,
            itemsByPath = itemsByPath,
            spineSections = spineSections,
        )

        val images = buildMap {
            for ((id, href, resolvedPath, mediaType) in manifestItems) {
                if (mediaType.startsWith("image/", ignoreCase = true)) {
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
        }

        val chapters = sections.map { section ->
            Chapter(
                title = section.title.orEmpty(),
                content = parseChapterContent(archive, section.item),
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

    private fun parseChapterContent(
        archive: ZipArchive,
        item: ManifestItem,
    ): String {
        val rawHtml = archive.readText(item.resolvedPath).orEmpty()
        return if (simplifyHtml) {
            HtmlSimplifier.simplify(rawHtml)
        } else {
            rawHtml
        }
    }

    private fun parseRootFilePath(archive: ZipArchive): String {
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

            if (isDublinCore) {
                val text = element.text
                if (text.isEmpty()) continue
                when (element.localName) {
                    "title" -> if (title.isEmpty()) title = text
                    "creator" -> authors.add(text)
                    "subject" -> tags.add(text)
                }
            }
        }

        return ParsedMetadata(title = title, authors = authors, tags = tags)
    }

    private fun parseManifest(
        packageElement: XmlElement,
        archive: ZipArchive,
        baseDirectory: String,
    ): List<ManifestItem> {
        val manifestElement = packageElement.firstChild("manifest")
            ?: return emptyList()

        return manifestElement.children("item").mapNotNull { element ->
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
    }

    private fun parseSpine(
        packageElement: XmlElement,
        itemsById: Map<String, ManifestItem>,
    ): List<Section> {
        val spineElement = packageElement.firstChild("spine")
            ?: return emptyList()

        val sections = mutableListOf<Section>()
        for (itemRef in spineElement.children("itemref")) {
            val idRef = itemRef.attr("idref") ?: continue

            sections.add(
                Section(
                    item = itemsById[idRef] ?: continue, linear = (itemRef.attr("linear") ?: "yes").equals(
                        "yes",
                        ignoreCase = true
                    )
                ),
            )
        }
        return sections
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
        archive: ZipArchive,
        manifestItems: List<ManifestItem>,
        itemsById: Map<String, ManifestItem>,
        itemsByPath: Map<String, ManifestItem>,
        spineSections: List<Section>,
    ): List<Section> {
        val tocSections = parseTocSections(
            packageElement = packageElement,
            archive = archive,
            manifestItems = manifestItems,
            itemsById = itemsById,
            itemsByPath = itemsByPath,
        )

        val linearSpine = spineSections.filter { "nav" !in it.item.properties && it.linear }
        val orderedSpine = linearSpine.ifEmpty { spineSections }

        if (orderedSpine.isEmpty()) {
            val seenPaths = hashSetOf<String>()
            return tocSections.filter { seenPaths.add(it.item.resolvedPath) }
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
        archive: ZipArchive,
        manifestItems: List<ManifestItem>,
        itemsById: Map<String, ManifestItem>,
        itemsByPath: Map<String, ManifestItem>,
    ): List<Section> {
        // Attempt 1: EPUB 3 Navigation document
        val navItem = manifestItems.firstOrNull { "nav" in it.properties }
        if (navItem != null) {
            val navSections = runCatching {
                parseEpub3Nav(archive, navItem, itemsByPath)
            }.getOrDefault(emptyList())
            if (navSections.isNotEmpty()) {
                return navSections
            }
        }

        // Attempt 2: EPUB 2 NCX TOC document
        val tocId = packageElement.firstChild("spine")?.attr("toc")
        val ncxItem = tocId?.let { itemsById[it] }
            ?: manifestItems.firstOrNull { it.mediaType.equals(NCX_MEDIA_TYPE, ignoreCase = true) }
        if (ncxItem != null) {
            val ncxSections = runCatching {
                parseNcxNav(archive, ncxItem, itemsByPath)
            }.getOrDefault(emptyList())
            if (ncxSections.isNotEmpty()) {
                return ncxSections
            }
        }

        return emptyList()
    }

    private fun parseEpub3Nav(
        archive: ZipArchive,
        navItem: ManifestItem,
        itemsByPath: Map<String, ManifestItem>,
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

        fun walkListItems(olElement: XmlElement) {
            for (li in olElement.children("li")) {
                val link = li.firstChild("a")
                val href = link?.attr("href")
                if (link != null && href != null) {
                    val item = resolveManifestItem(archive, navBaseDir, href, itemsByPath)
                    if (item != null) {
                        sections.add(Section(item = item, title = link.text))
                    }
                }
                li.children("ol").forEach(::walkListItems)
            }
        }

        val topLevelOls = tocNav.children("ol")
        if (topLevelOls.isNotEmpty()) {
            topLevelOls.forEach { walkListItems(it) }
        } else {
            // Fallback for non-standard nav markup
            for (link in tocNav.descendants("a")) {
                val href = link.attr("href") ?: continue
                sections.add(
                    Section(
                        item = resolveManifestItem(archive, navBaseDir, href, itemsByPath) ?: continue,
                        title = link.text
                    )
                )
            }
        }

        return sections
    }

    private fun parseNcxNav(
        archive: ZipArchive,
        ncxItem: ManifestItem,
        itemsByPath: Map<String, ManifestItem>,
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
                    val item = resolveManifestItem(archive, ncxBaseDir, src, itemsByPath)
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

    private fun resolveManifestItem(
        archive: ZipArchive,
        baseDir: String,
        href: String,
        itemsByPath: Map<String, ManifestItem>,
    ): ManifestItem? {
        val resolved = archive.resolvePath(baseDir, href)
        if (resolved.isEmpty()) return null

        return itemsByPath[resolved]
            ?: itemsByPath.entries.firstOrNull { (path, _) ->
                path.equals(resolved, ignoreCase = true)
            }?.value
            ?: itemsByPath.entries.firstOrNull { (path, _) ->
                path.endsWith("/$resolved", ignoreCase = true)
            }?.value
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
