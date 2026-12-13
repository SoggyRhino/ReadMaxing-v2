package com.readmaxing.epub.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.main
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.file
import com.google.gson.GsonBuilder
import com.readmaxing.epub.EpubParser
import java.io.File
import java.nio.charset.StandardCharsets

data class ChapterOutput(
    val chapter_number: Int,
    val chapter_title: String?,
    val raw_content: String,
)

data class NovelOutput(
    val title: String,
    val authors: List<String>,
    val tags: List<String>,
    val hash: String,
    val chapters: List<ChapterOutput>,
)

data class ErrorOutput(
    val error: String,
)

class EpubCliCommand : CliktCommand(name = "epub-cli") {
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

    private val gson = GsonBuilder()
        .disableHtmlEscaping()
        .serializeNulls()
        .create()

    override fun run() {
        val novel = try {
            EpubParser.fromFile(epubFile, simplifyHtml = simplifyHtml).parse()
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
                    chapter_number = index + 1,
                    chapter_title = chapter.title.trim().ifEmpty { null },
                    raw_content = chapter.content,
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

fun main(args: Array<String>) = EpubCliCommand().main(args)
