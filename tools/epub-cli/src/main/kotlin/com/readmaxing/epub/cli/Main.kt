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
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.readmaxing.epub.EpubBuilder
import com.readmaxing.epub.EpubParser
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Base64

data class ChapterOutput(
    val chapterNumber: Int,
    val chapterTitle: String?,
    val rawContent: String,
)

data class NovelOutput(
    val title: String,
    val authors: List<String>,
    val tags: List<String>,
    val hash: String,
    val chapters: List<ChapterOutput>,
)

data class BuildCoverInput(
    val bytesBase64: String? = null,
    val filePath: String? = null,
    val mediaType: String? = null,
    val fileName: String? = null,
)

data class BuildImageInput(
    val path: String? = null,
    val bytesBase64: String? = null,
    val filePath: String? = null,
    val mediaType: String? = null,
)

data class BuildChapterInput(
    val title: String? = null,
    val chapterTitle: String? = null,
    val chapter_title: String? = null,
    val content: String? = null,
    val rawContent: String? = null,
    val raw_content: String? = null,
    val fileName: String? = null,
    val plainText: Boolean = false,
)

data class BuildNovelInput(
    val title: String? = null,
    val authors: List<String>? = null,
    val tags: List<String>? = null,
    val language: String? = null,
    val identifier: String? = null,
    val description: String? = null,
    val publisher: String? = null,
    val stylesheet: String? = null,
    val coverImage: BuildCoverInput? = null,
    val images: List<BuildImageInput>? = null,
    val chapters: List<BuildChapterInput>? = null,
)

data class BuildOutput(
    val outputPath: String,
    val title: String,
    val chapterCount: Int,
    val sizeBytes: Long,
)

data class ErrorOutput(
    val error: String,
)

internal fun createGson(): Gson = GsonBuilder()
    .disableHtmlEscaping()
    .serializeNulls()
    .create()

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

    private val gson = createGson()

    override fun run() {
        val novel = try {
            EpubParser.fromFile(epubFile, simplifyHtml = simplifyHtml).use { it.parse() }
        } catch (err: Exception) {
            val message = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
            echo(gson.toJson(ErrorOutput(error = message)), err = true)
            throw ProgramResult(1)
        }

        val payload = NovelOutput(
            title = novel.title,
            authors = novel.authors,
            tags = novel.tags,
            hash = novel.hash,
            chapters = novel.chapters.mapIndexed { index, chapter ->
                ChapterOutput(
                    chapterNumber = index + 1,
                    chapterTitle = chapter.title.trim().ifEmpty { null },
                    rawContent = chapter.content,
                )
            },
        )

        val json = gson.toJson(payload)
        val destination = outFile
        if (destination != null) {
            try {
                destination.parentFile?.mkdirs()
                destination.writeText(json, StandardCharsets.UTF_8)
            } catch (err: Exception) {
                val message = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
                echo(gson.toJson(ErrorOutput(error = "Failed to write output file: $message")), err = true)
                throw ProgramResult(1)
            }
        } else {
            echo(json)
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

    private val gson = createGson()

    override fun run() {
        val result = try {
            val rawJson = readInputJson()
            val input = gson.fromJson(rawJson, BuildNovelInput::class.java)
                ?: throw IllegalArgumentException("Input JSON payload must be an object.")
            buildEpubFromInput(input, outFile)
        } catch (err: Exception) {
            val message = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
            echo(gson.toJson(ErrorOutput(error = message)), err = true)
            throw ProgramResult(1)
        }

        echo(gson.toJson(result))
    }

    private fun readInputJson(): String {
        val path = inputPath?.trim()
        if (path.isNullOrEmpty() || path == "-") {
            return stdinProvider().bufferedReader(StandardCharsets.UTF_8).readText()
        }
        val file = File(path)
        if (!file.isFile) {
            throw IllegalArgumentException("Input JSON file not found: ${file.absolutePath}")
        }
        return file.readText(StandardCharsets.UTF_8)
    }
}

internal fun buildEpubFromInput(input: BuildNovelInput, outFile: File): BuildOutput {
    val title = input.title?.trim().orEmpty()
    val builder = EpubBuilder(title)

    input.identifier?.takeIf { it.isNotBlank() }?.let(builder::setIdentifier)
    input.language?.takeIf { it.isNotBlank() }?.let(builder::setLanguage)
    input.description?.takeIf { it.isNotBlank() }?.let(builder::setDescription)
    input.publisher?.takeIf { it.isNotBlank() }?.let(builder::setPublisher)
    input.stylesheet?.let(builder::setStylesheet)

    input.authors.orEmpty()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach(builder::addAuthor)

    input.tags.orEmpty()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .forEach(builder::addTag)

    input.coverImage?.let { cover ->
        val coverBytes = resolveBinaryBytes(cover.bytesBase64, cover.filePath, "coverImage")
        val fileName = cover.fileName?.takeIf { it.isNotBlank() }
            ?: cover.filePath?.let { File(it).name }
        builder.setCoverImage(
            bytes = coverBytes,
            mediaType = cover.mediaType?.takeIf { it.isNotBlank() },
            fileName = fileName,
        )
    }

    input.images.orEmpty().forEach { img ->
        val imgBytes = resolveBinaryBytes(img.bytesBase64, img.filePath, "image")
        val path = img.path?.takeIf { it.isNotBlank() }
            ?: img.filePath?.let { File(it).name }
            ?: throw IllegalArgumentException("Each image must specify 'path' or 'filePath'.")
        builder.addImage(
            path = path,
            bytes = imgBytes,
            mediaType = img.mediaType?.takeIf { it.isNotBlank() },
        )
    }

    val chapters = input.chapters.orEmpty()
    chapters.forEach { ch ->
        val chTitle = ch.title ?: ch.chapterTitle ?: ch.chapter_title ?: ""
        val chContent = ch.content ?: ch.rawContent ?: ch.raw_content
            ?: throw IllegalArgumentException("Each chapter must provide 'content' or 'rawContent'.")
        val fileName = ch.fileName?.takeIf { it.isNotBlank() }
        if (ch.plainText) {
            builder.addTextChapter(title = chTitle, plainText = chContent, fileName = fileName)
        } else {
            builder.addChapter(title = chTitle, content = chContent, fileName = fileName)
        }
    }

    val epubBytes = builder.build()
    outFile.parentFile?.mkdirs()
    outFile.writeBytes(epubBytes)

    return BuildOutput(
        outputPath = outFile.absolutePath,
        title = title,
        chapterCount = chapters.size,
        sizeBytes = epubBytes.size.toLong(),
    )
}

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
        return file.readBytes()
    }
    throw IllegalArgumentException("$label must provide 'bytesBase64' or 'filePath'.")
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
