package com.readmaxing.core.epub

import com.readmaxing.core.api.EdgeApiClient
import com.readmaxing.core.api.EdgeCredentialProvider
import com.readmaxing.core.storage.CoverStore
import com.readmaxing.epub.Epub
import com.readmaxing.epub.EpubBuilder
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class EpubTransferServiceTest {

    @TempDir
    lateinit var tempDir: File

    private lateinit var server: MockWebServer
    private lateinit var service: EpubTransferService
    private lateinit var coverStore: CoverStore

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        val apiClient = EdgeApiClient(
            credentialProvider = object : EdgeCredentialProvider {
                override suspend fun getBaseUrl(): String = server.url("/").toString().trimEnd('/')
                override suspend fun getBearerToken(): String = "admin-token"
            },
        )
        coverStore = CoverStore(File(tempDir, "covers"))
        service = EpubTransferService(
            apiClient = apiClient,
            coverStore = coverStore,
            tempDir = File(tempDir, "epub_work"),
        )
    }

    @AfterEach
    fun tearDown() {
        server.close()
    }

    @Test
    fun `parses EPUB with cover, uploads novel to Edge, and exports valid EPUB round-trip`() = runTest {
        // Minimal valid 1x1 PNG bytes for cover extraction check
        val pngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x02, 0x00, 0x00, 0x00, 0x90.toByte(), 0x77, 0x53,
            0xDE.toByte(),
        )

        val epubBytes = EpubBuilder("Sample Book")
            .author("Jane Doe")
            .tag("Sci-Fi")
            .cover(pngBytes, mediaType = "image/png", fileName = "cover.png")
            .textChapter("Chapter One", "Hello world.\n\nSecond paragraph.")
            .textChapter("Chapter Two", "Final chapter text.")
            .build()

        val parsed = service.parseEpubForUpload(ByteArrayInputStream(epubBytes), simplifyHtml = true)
        assertEquals("Sample Book", parsed.request.title)
        assertEquals("Jane Doe", parsed.request.author)
        assertEquals(2, parsed.request.chapters.size)
        assertNotNull(parsed.coverBytes)

        server.enqueue(
            MockResponse.Builder()
                .code(201)
                .body(
                    """
                    {
                      "id": "novel-42",
                      "title": "Sample Book",
                      "author": "Jane Doe",
                      "chapter_count": 2,
                      "created_at": 1700000100
                    }
                    """.trimIndent(),
                )
                .build(),
        )

        val (created, savedCoverPath) = service.uploadParsedEpub(parsed)
        assertEquals("novel-42", created.id)
        assertNotNull(savedCoverPath)
        assertTrue(File(savedCoverPath!!).isFile)

        val postRequest = server.takeRequest()
        assertEquals("POST", postRequest.method)
        assertEquals("/novels", postRequest.url.encodedPath)

        // Now export back to an EPUB stream and verify it parses cleanly via :packages:epub
        val out = ByteArrayOutputStream()
        val exportResult = service.writeEpubToStream(
            title = created.title,
            author = created.author,
            metadata = parsed.request.metadata,
            pipelineName = "Clean Pipeline",
            localCoverPath = savedCoverPath,
            chapters = listOf(
                ExportChapterData(1, "Chapter One", "Processed chapter one.", isProcessed = true),
                ExportChapterData(2, "Chapter Two", "<p>Processed chapter two.</p>", isProcessed = true),
            ),
            outputStream = out,
        )

        assertEquals(2, exportResult.totalChapters)
        assertEquals(2, exportResult.processedChapters)
        assertEquals(0, exportResult.fallbackChapters)

        Epub.fromBytes(out.toByteArray()).use { exported ->
            assertEquals("Sample Book", exported.title)
            assertEquals(listOf("Jane Doe"), exported.authors)
            assertEquals(2, exported.chapters.size)
            assertNotNull(exported.cover)
            assertTrue(exported.chapters[0].content.contains("Processed chapter one."))
            assertTrue(exported.chapters[1].content.contains("Processed chapter two."))
        }
    }
}
