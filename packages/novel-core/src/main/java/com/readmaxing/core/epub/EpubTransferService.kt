package com.readmaxing.core.epub

import com.readmaxing.core.ExportResult
import com.readmaxing.core.TransferProgress
import com.readmaxing.core.api.ChapterInputDto
import com.readmaxing.core.api.CreateNovelRequest
import com.readmaxing.core.api.EdgeApiClient
import com.readmaxing.core.api.NovelDto
import com.readmaxing.core.api.ResolvedChapterDto
import com.readmaxing.core.storage.CoverStore
import com.readmaxing.epub.Epub
import com.readmaxing.epub.EpubBuilder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.InputStream
import java.io.OutputStream

data class ParsedUploadPayload(
    val request: CreateNovelRequest,
    val coverBytes: ByteArray?,
    val coverMediaType: String?,
)

data class ExportChapterData(
    val chapterNumber: Int,
    val title: String?,
    val content: String,
    val isProcessed: Boolean,
)

class EpubTransferService(
    private val apiClient: EdgeApiClient,
    private val coverStore: CoverStore,
    private val tempDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun parseEpubForUpload(
        inputStream: InputStream,
        simplifyHtml: Boolean,
    ): ParsedUploadPayload = withContext(ioDispatcher) {
        tempDir.mkdirs()
        Epub.fromStream(inputStream, simplifyHtml = simplifyHtml, tempDir = tempDir).use { book ->
            val title = book.title.trim()
            require(title.isNotEmpty()) { "Parsed EPUB has an empty title" }
            require(book.chapters.isNotEmpty()) { "Parsed EPUB contains no chapters" }

            val authors = book.authors.map { it.trim() }.filter { it.isNotEmpty() }
            val tags = book.tags.map { it.trim() }.filter { it.isNotEmpty() }
            val metadata = buildJsonObject {
                put("authors", JsonArray(authors.map { JsonPrimitive(it) }))
                put("tags", JsonArray(tags.map { JsonPrimitive(it) }))
                put("hash", JsonPrimitive(book.hash))
                put("simplify_html", JsonPrimitive(simplifyHtml))
            }

            val chapters = book.chapters.mapIndexed { idx, ch ->
                ChapterInputDto(
                    chapterNumber = idx + 1,
                    chapterTitle = ch.title.trim().ifEmpty { null },
                    rawContent = ch.content,
                )
            }

            val coverResource = book.cover
            val coverBytes = coverResource?.runCatching { readBytes() }?.getOrNull()
                ?.takeIf { it.isNotEmpty() }
            val coverMediaType = coverResource?.mediaType

            ParsedUploadPayload(
                request = CreateNovelRequest(
                    title = title,
                    author = authors.takeIf { it.isNotEmpty() }?.joinToString(", "),
                    metadata = metadata,
                    chapters = chapters,
                ),
                coverBytes = coverBytes,
                coverMediaType = coverMediaType,
            )
        }
    }

    suspend fun uploadParsedEpub(
        parsed: ParsedUploadPayload,
        onProgress: (TransferProgress) -> Unit = {},
    ): Pair<NovelDto, String?> {
        onProgress(
            TransferProgress(
                message = "Uploading ${parsed.request.chapters.size} chapters...",
                current = 1,
                total = 2,
            ),
        )
        val created = apiClient.createNovel(parsed.request)
        val coverPath = if (parsed.coverBytes != null) {
            coverStore.saveCoverBytes(
                novelId = created.id,
                bytes = parsed.coverBytes,
                mediaType = parsed.coverMediaType,
            )
        } else {
            null
        }
        onProgress(TransferProgress(message = "Upload complete", current = 2, total = 2))
        return created to coverPath
    }

    suspend fun downloadChaptersForExport(
        novelId: String,
        pipelineId: String?,
        onProgress: (TransferProgress) -> Unit = {},
    ): Pair<NovelDto, List<ResolvedChapterDto>> {
        val downloaded = apiClient.downloadAllChapters(
            novelId = novelId,
            pipelineId = pipelineId,
            onPage = { page, totalPages, loaded ->
                onProgress(
                    TransferProgress(
                        message = "Syncing chapters ($loaded loaded)...",
                        current = page,
                        total = totalPages + 1,
                    ),
                )
            },
        )
        return downloaded.novel to downloaded.chapters
    }

    suspend fun writeEpubToStream(
        title: String,
        author: String?,
        metadata: JsonObject?,
        pipelineName: String?,
        localCoverPath: String?,
        chapters: List<ExportChapterData>,
        outputStream: OutputStream,
        onProgress: (TransferProgress) -> Unit = {},
    ): ExportResult = withContext(ioDispatcher) {
        require(chapters.isNotEmpty()) { "No chapters available to export" }
        onProgress(TransferProgress(message = "Building EPUB archive...", current = 1, total = 2))

        val builder = EpubBuilder(title.trim().ifEmpty { "Untitled Novel" })

        val metaAuthors = metadata?.get("authors")
            ?.runCatching { jsonArray.mapNotNull { it.jsonPrimitive.content.trim().ifEmpty { null } } }
            ?.getOrNull()
            .orEmpty()
        if (metaAuthors.isNotEmpty()) {
            builder.authors(metaAuthors)
        } else if (!author.isNullOrBlank()) {
            builder.author(author)
        }

        val metaTags = metadata?.get("tags")
            ?.runCatching { jsonArray.mapNotNull { it.jsonPrimitive.content.trim().ifEmpty { null } } }
            ?.getOrNull()
            .orEmpty()
        if (metaTags.isNotEmpty()) {
            builder.tags(metaTags)
        }

        if (!localCoverPath.isNullOrBlank()) {
            val coverFile = File(localCoverPath)
            if (coverFile.isFile && coverFile.length() > 0L) {
                builder.cover(
                    file = coverFile,
                    mediaType = coverStore.inferMediaType(coverFile.absolutePath),
                )
            }
        }

        var processedCount = 0
        var fallbackCount = 0
        for (ch in chapters.sortedBy { it.chapterNumber }) {
            val chTitle = ch.title?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Chapter ${ch.chapterNumber}"
            if (looksLikeHtml(ch.content)) {
                builder.chapter(title = chTitle, content = ch.content)
            } else {
                builder.textChapter(title = chTitle, plainText = ch.content)
            }
            if (ch.isProcessed) processedCount++ else fallbackCount++
        }

        outputStream.use { out ->
            builder.buildTo(out)
        }

        onProgress(TransferProgress(message = "EPUB exported", current = 2, total = 2))
        ExportResult(
            title = title,
            pipelineName = pipelineName,
            totalChapters = chapters.size,
            processedChapters = processedCount,
            fallbackChapters = fallbackCount,
        )
    }

    companion object {
        private val HTML_TAG_REGEX = Regex("<(p|div|html|body|br|h[1-6]|section|article|blockquote|ul|ol|li)[\\s>/]", RegexOption.IGNORE_CASE)

        internal fun looksLikeHtml(content: String): Boolean = HTML_TAG_REGEX.containsMatchIn(content)
    }
}
