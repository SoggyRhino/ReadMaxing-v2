package com.readmaxing.epub.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.NoOpCliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.file
import com.readmaxing.epub.Epub
import com.readmaxing.epub.EpubBuilder
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.InputStream
import java.util.Base64

@Serializable
data class ChapterOutput(
    @SerialName("chapter_number") val chapterNumber: Int,
    @SerialName("chapter_title") val chapterTitle: String? = null,
    @SerialName("raw_content") val rawContent: String,
)

@Serializable
data class NovelOutput(
    val title: String,
    val authors: List<String>,
    val tags: List<String>,
    val hash: String,
    val chapters: List<ChapterOutput>,
)

@Serializable
data class BuildCoverInput(
    @SerialName("bytes_base64") val bytesBase64: String? = null,
    @SerialName("file_path") val filePath: String? = null,
    @SerialName("media_type") val mediaType: String? = null,
    @SerialName("file_name") val fileName: String? = null,
)

@Serializable
data class BuildImageInput(
    val path: String? = null,
    @SerialName("bytes_base64") val bytesBase64: String? = null,
    @SerialName("file_path") val filePath: String? = null,
    @SerialName("media_type") val mediaType: String? = null,
)

@Serializable
data class BuildChapterInput(
    @SerialName("chapter_title") val chapterTitle: String = "",
    val content: String,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("plain_text") val plainText: Boolean = false,
)

@Serializable
data class BuildNovelInput(
    val title: String,
    val authors: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val language: String? = null,
    val identifier: String? = null,
    val description: String? = null,
    val publisher: String? = null,
    val stylesheet: String? = null,
    @SerialName("cover_image") val coverImage: BuildCoverInput? = null,
    val images: List<BuildImageInput> = emptyList(),
    val chapters: List<BuildChapterInput> = emptyList(),
)

@Serializable
data class BuildOutput(
    @SerialName("output_path") val outputPath: String,
    val title: String,
    @SerialName("chapter_count") val chapterCount: Int,
    @SerialName("size_bytes") val sizeBytes: Long,
)

@Serializable
data class ErrorOutput(
    val error: String,
)

@OptIn(ExperimentalSerializationApi::class)
internal val cliJson: Json = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = true
}

class EpubCliCommand(
    stdinProvider: () -> InputStream = { System.`in` },
) : NoOpCliktCommand(name = "epub-cli") {
    init {
        subcommands(
            ParseCommand(),
            BuildCommand(stdinProvider),
        )
    }
}

class ParseCommand : CliktCommand(name = "parse") {
    private val epubFile: File by argument(
        name = "file",
        help = "Path to the EPUB file to parse",
    ).file(mustExist = true, canBeDir = false, mustBeReadable = true)

    private val simplifyHtml: Boolean by option(
        "--simplify-html",
        help = "Simplify chapter HTML content",
    ).flag(default = false)

    private val outFile: File? by option(
        "--out",
        help = "Write parsed JSON to this file instead of stdout",
    ).file(canBeDir = false)

    @OptIn(ExperimentalSerializationApi::class)
    override fun run() {
        val payload = try {
            // Epub.open() keeps resources lazy, so image bytes are never read during `parse`.
            Epub.open(epubFile, simplifyHtml = simplifyHtml).use { book ->
                NovelOutput(
                    title = book.title,
                    authors = book.authors,
                    tags = book.tags,
                    hash = book.hash,
                    chapters = book.chapters.mapIndexed { index, chapter ->
                        ChapterOutput(
                            chapterNumber = index + 1,
                            chapterTitle = chapter.title.trim().ifEmpty { null },
                            rawContent = chapter.content,
                        )
                    },
                )
            }
        } catch (err: Exception) {
            val message = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
            echo(cliJson.encodeToString(ErrorOutput(error = message)), err = true)
            throw ProgramResult(1)
        }

        val destination = outFile
        if (destination != null) {
            try {
                destination.parentFile?.mkdirs()
                destination.outputStream().buffered().use { out ->
                    cliJson.encodeToStream(payload, out)
                }
            } catch (err: Exception) {
                val message = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
                echo(cliJson.encodeToString(ErrorOutput(error = "Failed to write output file: $message")), err = true)
                throw ProgramResult(1)
            }
        } else {
            echo(cliJson.encodeToString(payload))
        }
    }
}

class BuildCommand(
    private val stdinProvider: () -> InputStream = { System.`in` },
) : CliktCommand(name = "build") {
    private val inputPath: String? by option(
        "--input",
        "-i",
        help = "Path to input JSON file (defaults to stdin when omitted or '-')",
    )

    private val outFile: File by option(
        "--out",
        "-o",
        help = "Destination path for the generated .epub file",
    ).file(canBeDir = false).required()

    @OptIn(ExperimentalSerializationApi::class)
    override fun run() {
        val result = try {
            val input = openInputStream().buffered().use { stream ->
                cliJson.decodeFromStream<BuildNovelInput>(stream)
            }
            buildEpubFromInput(input, outFile)
        } catch (err: Exception) {
            val message = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
            echo(cliJson.encodeToString(ErrorOutput(error = message)), err = true)
            throw ProgramResult(1)
        }

        echo(cliJson.encodeToString(result))
    }

    private fun openInputStream(): InputStream {
        val path = inputPath?.trim()
        if (path.isNullOrEmpty() || path == "-") {
            return stdinProvider()
        }
        val file = File(path)
        if (!file.isFile) {
            throw IllegalArgumentException("Input JSON file not found: ${file.absolutePath}")
        }
        return file.inputStream()
    }
}

internal fun buildEpubFromInput(input: BuildNovelInput, outFile: File): BuildOutput {
    val title = input.title.trim()
    val builder = EpubBuilder(title).apply {
        input.identifier?.takeIf { it.isNotBlank() }?.let { identifier = it }
        input.language?.takeIf { it.isNotBlank() }?.let { language = it }
        input.description?.takeIf { it.isNotBlank() }?.let { description = it }
        input.publisher?.takeIf { it.isNotBlank() }?.let { publisher = it }
        input.stylesheet?.let { stylesheet = it }
    }

    input.authors
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach(builder::author)

    input.tags
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach(builder::tag)

    input.coverImage?.let { cover ->
        val coverBytes = resolveBinaryBytes(cover.bytesBase64, cover.filePath, "cover_image")
        val fileName = cover.fileName?.takeIf { it.isNotBlank() }
            ?: cover.filePath?.let { File(it).name }
        builder.cover(
            bytes = coverBytes,
            mediaType = cover.mediaType?.takeIf { it.isNotBlank() },
            fileName = fileName,
        )
    }

    input.images.forEach { img ->
        val imgBytes = resolveBinaryBytes(img.bytesBase64, img.filePath, "image")
        val path = img.path?.takeIf { it.isNotBlank() }
            ?: img.filePath?.let { File(it).name }
            ?: throw IllegalArgumentException("Each image must specify 'path' or 'file_path'.")
        builder.image(
            path = path,
            bytes = imgBytes,
            mediaType = img.mediaType?.takeIf { it.isNotBlank() },
        )
    }

    input.chapters.forEach { ch ->
        val fileName = ch.fileName?.takeIf { it.isNotBlank() }
        if (ch.plainText) {
            builder.textChapter(title = ch.chapterTitle, plainText = ch.content, fileName = fileName)
        } else {
            builder.chapter(title = ch.chapterTitle, content = ch.content, fileName = fileName)
        }
    }

    builder.buildToFile(outFile)

    return BuildOutput(
        outputPath = outFile.absolutePath,
        title = title,
        chapterCount = input.chapters.size,
        sizeBytes = outFile.length(),
    )
}

private const val MAX_BINARY_BYTES = 50L * 1024 * 1024

private fun resolveBinaryBytes(
    bytesBase64: String?,
    filePath: String?,
    label: String,
): ByteArray {
    if (!bytesBase64.isNullOrBlank()) {
        return Base64.getDecoder().decode(bytesBase64.trim())
    }
    if (!filePath.isNullOrBlank()) {
        val file = File(filePath)
        if (!file.isFile) {
            throw IllegalArgumentException("$label file not found: ${file.absolutePath}")
        }
        if (file.length() > MAX_BINARY_BYTES) {
            throw IllegalArgumentException(
                "$label file exceeds maximum allowed size of $MAX_BINARY_BYTES bytes: ${file.absolutePath}",
            )
        }
        return file.readBytes()
    }
    throw IllegalArgumentException("$label must provide 'bytes_base64' or 'file_path'.")
}

internal fun normalizeCliArgs(args: Array<String>): Array<String> {
    if (args.isEmpty()) return args
    val first = args[0]
    if (first in setOf("parse", "build", "-h", "--help")) {
        return args
    }
    // Preserve backwards compatibility for `epub-cli <file.epub> [--simplify-html] [--out ...]`
    return arrayOf("parse", *args)
}

fun main(args: Array<String>) = EpubCliCommand().main(normalizeCliArgs(args))
