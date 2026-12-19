package com.readmaxing.epub.cli

import com.github.ajalt.clikt.testing.test
import com.readmaxing.epub.Epub
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.Base64

class EpubCliTest {

    private val samplePng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D,
    )

    @Test
    fun `build subcommand creates EPUB from stdin JSON and parse subcommand reads it back`(@TempDir tempDir: Path) {
        val outEpub = tempDir.resolve("built.epub").toFile()
        val coverB64 = Base64.getEncoder().encodeToString(samplePng)
        val inputJson = """
            {
              "title": "CLI Built Novel",
              "authors": ["Author A", "Author B"],
              "tags": ["Fantasy", "Action"],
              "coverImage": {
                "bytesBase64": "$coverB64",
                "mediaType": "image/png"
              },
              "chapters": [
                { "chapterTitle": "Prologue", "content": "<p>HTML intro</p>" },
                { "chapterTitle": "Chapter 1", "content": "First plain para.\n\nSecond plain para.", "plainText": true }
              ]
            }
        """.trimIndent()

        val buildCli = EpubCliCommand(
            stdinProvider = { ByteArrayInputStream(inputJson.toByteArray(StandardCharsets.UTF_8)) },
        )
        val buildResult = buildCli.test(listOf("build", "--out", outEpub.absolutePath))
        assertEquals(0, buildResult.statusCode, buildResult.stderr)
        assertTrue(outEpub.isFile)

        val buildOutput = createGson().fromJson(buildResult.stdout, BuildOutput::class.java)
        assertEquals("CLI Built Novel", buildOutput.title)
        assertEquals(2, buildOutput.chapterCount)
        assertTrue(buildOutput.sizeBytes > 0)

        // Parse back via `parse` subcommand
        val parseResult = EpubCliCommand().test(listOf("parse", outEpub.absolutePath))
        assertEquals(0, parseResult.statusCode, parseResult.stderr)
        val parsedOutput = createGson().fromJson(parseResult.stdout, NovelOutput::class.java)
        assertEquals("CLI Built Novel", parsedOutput.title)
        assertEquals(listOf("Author A", "Author B"), parsedOutput.authors)
        assertEquals(listOf("Fantasy", "Action"), parsedOutput.tags)
        assertEquals(2, parsedOutput.chapters.size)
        assertEquals("Prologue", parsedOutput.chapters[0].chapterTitle)
        assertTrue(parsedOutput.chapters[0].rawContent.contains("HTML intro"))
        assertEquals("Chapter 1", parsedOutput.chapters[1].chapterTitle)
        assertTrue(parsedOutput.chapters[1].rawContent.contains("<p>First plain para.</p>"))
        assertTrue(parsedOutput.chapters[1].rawContent.contains("<p>Second plain para.</p>"))

        // Verify cover image round-tripped
        Epub.open(outEpub).use { book ->
            assertArrayEquals(samplePng, book.cover?.readBytes())
            assertEquals("images/cover.png", book.cover?.href)
        }
    }

    @Test
    fun `build subcommand supports --input file and emits JSON error on failure`(@TempDir tempDir: Path) {
        val jsonFile = tempDir.resolve("bad.json").toFile().apply {
            writeText("""{"title": "No Chapters", "chapters": []}""", StandardCharsets.UTF_8)
        }
        val outEpub = tempDir.resolve("out.epub").toFile()

        val result = EpubCliCommand().test(
            listOf("build", "--input", jsonFile.absolutePath, "--out", outEpub.absolutePath),
        )
        assertEquals(1, result.statusCode)
        val err = createGson().fromJson(result.stderr, ErrorOutput::class.java)
        assertTrue(err.error.contains("at least one chapter"))
    }

    @Test
    fun `normalizeCliArgs routes legacy positional arguments to parse`() {
        assertArrayEquals(
            arrayOf("parse", "book.epub", "--simplify-html"),
            normalizeCliArgs(arrayOf("book.epub", "--simplify-html")),
        )
        assertArrayEquals(
            arrayOf("build", "--out", "out.epub"),
            normalizeCliArgs(arrayOf("build", "--out", "out.epub")),
        )
        assertArrayEquals(
            arrayOf("parse", "book.epub"),
            normalizeCliArgs(arrayOf("parse", "book.epub")),
        )
    }
}
