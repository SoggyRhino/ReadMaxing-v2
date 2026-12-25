package com.readmaxing.epub.zip

import com.readmaxing.epub.ZipDecoder
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipDecoderTest {

    @Test
    fun `reads entries consistently via bytes stream and file`(@TempDir tempDir: Path) {
        val zipBytes = createZip(
            "docs/nested/hello.txt" to "Café".toByteArray(Charsets.UTF_8),
            "raw.bin" to byteArrayOf(10, 20, 30),
            "from-disk.bin" to byteArrayOf(42, 43, 44),
        )
        val outFile = tempDir.resolve("nested/out.zip").toFile().apply {
            parentFile.mkdirs()
            writeBytes(zipBytes)
        }

        ZipDecoder.fromBytes(zipBytes).use { decodedBytes ->
            ZipDecoder.fromFile(outFile).use { decodedFile ->
                ZipDecoder.fromStream(ByteArrayInputStream(zipBytes)).use { decodedStream ->
                    assertEquals(decodedBytes.sha256, decodedFile.sha256)
                    assertEquals(decodedBytes.sha256, decodedStream.sha256)

                    assertTrue("docs/nested/hello.txt" in decodedFile)
                    assertFalse("missing.txt" in decodedFile)
                    assertEquals("Café", decodedBytes.readText("docs/nested/hello.txt"))
                    assertEquals("Café", decodedFile.readText("DOCS/NESTED/HELLO.TXT"))
                    assertArrayEquals(byteArrayOf(10, 20, 30), decodedBytes.findBytes("raw.bin"))
                    assertArrayEquals(
                        byteArrayOf(42, 43, 44),
                        decodedFile.openStream("from-disk.bin")!!.use { it.readBytes() },
                    )
                }
            }
        }
    }

    @Test
    fun `fromStream with tempDir streams lazily via ZipFile and cleans up temp file on close`(@TempDir tempDir: Path) {
        val cacheDir = tempDir.resolve("cache").toFile()
        val zipBytes = createZip(
            "OEBPS/ch1.xhtml" to "<p>Streamed</p>".toByteArray(Charsets.UTF_8),
            "OEBPS/data.bin" to byteArrayOf(1, 2, 3),
        )

        val expectedHash = ZipDecoder.fromBytes(zipBytes).use { it.sha256 }

        ZipDecoder.fromStream(ByteArrayInputStream(zipBytes), tempDir = cacheDir).use { decoder ->
            assertEquals(1, cacheDir.listFiles()?.size ?: 0)
            assertEquals(expectedHash, decoder.sha256)
            assertEquals("<p>Streamed</p>", decoder.readText("OEBPS/ch1.xhtml"))
            assertArrayEquals(byteArrayOf(1, 2, 3), decoder.openStream("OEBPS/data.bin")!!.use { it.readBytes() })
        }

        assertEquals(0, cacheDir.listFiles()?.size ?: 0)
    }

    @Test
    fun `resolvePath strips query and fragment handles root-relative paths and tolerates stray percent`() {
        val zipBytes = createZip("dummy.txt" to "ok".toByteArray(Charsets.UTF_8))
        ZipDecoder.fromBytes(zipBytes).use { decoder ->
            assertEquals("OEBPS/Text/ch1.xhtml", decoder.resolvePath("OEBPS", "Text/ch1.xhtml?v=2#sec1"))
            assertEquals("OEBPS/Text/ch1.xhtml", decoder.resolvePath("OEBPS", "Text/ch1.xhtml?lang=en"))
            assertEquals("Images/cover.png", decoder.resolvePath("OEBPS/Text", "/Images/cover.png"))
            assertEquals("OEBPS/100%_done sale.xhtml", decoder.resolvePath("OEBPS", "100%_done%20sale.xhtml"))
            assertEquals("OEBPS/café+tea.xhtml", decoder.resolvePath("OEBPS", "caf%C3%A9+tea.xhtml"))
            assertEquals("OEBPS/file%.xhtml", decoder.resolvePath("OEBPS", "file%.xhtml"))
            assertEquals("top.xhtml", decoder.resolvePath("OEBPS/Text", "../../../../top.xhtml"))
        }
    }

    @Test
    fun `readText sniffs HTML meta charset and http-equiv content-type`() {
        val isoBytes = "<html><head><meta charset=\"ISO-8859-1\"></head><body><p>Caf\u00E9</p></body></html>"
            .toByteArray(Charsets.ISO_8859_1)
        val httpEquivBytes = (
            "<html><head>" +
                "<meta name=\"description\" content=\"charset=UTF-16\">" +
                "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=ISO-8859-1\">" +
                "</head><body><p>Na\u00EFve</p></body></html>"
            ).toByteArray(Charsets.ISO_8859_1)
        val reversedAttrBytes = (
            "<html><head>" +
                "<meta content=\"text/html; charset=ISO-8859-1\" http-equiv=\"Content-Type\">" +
                "</head><body><p>R\u00E9sum\u00E9</p></body></html>"
            ).toByteArray(Charsets.ISO_8859_1)

        val zipBytes = createZip(
            "meta-charset.html" to isoBytes,
            "http-equiv.html" to httpEquivBytes,
            "reversed-attrs.html" to reversedAttrBytes,
        )

        ZipDecoder.fromBytes(zipBytes).use { decoder ->
            assertTrue(decoder.readText("meta-charset.html")!!.contains("Café"))
            assertTrue(decoder.readText("http-equiv.html")!!.contains("Naïve"))
            assertTrue(decoder.readText("reversed-attrs.html")!!.contains("Résumé"))
        }
    }

    @Test
    fun `fromBytes enforces entry count single entry and total byte limits`() {
        val zipBytes = createZip(
            "a.txt" to "0123456789".toByteArray(Charsets.UTF_8),
            "b.txt" to "abcdefghij".toByteArray(Charsets.UTF_8),
            "c.txt" to "KLMNOPQRST".toByteArray(Charsets.UTF_8),
        )

        assertThrows(IllegalArgumentException::class.java) {
            ZipDecoder.fromBytes(zipBytes, maxEntries = 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZipDecoder.fromBytes(zipBytes, maxEntryBytes = 5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ZipDecoder.fromBytes(zipBytes, maxTotalBytes = 25)
        }
    }

    private fun createZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            for ((path, content) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
