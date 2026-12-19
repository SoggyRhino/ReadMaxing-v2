package com.readmaxing.epub.zip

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
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

class ZipCodecTest {

    @Test
    fun `encodes entries in exact insertion order with STORED and DEFLATED modes`() {
        val mimetypeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        val expectedCrc = CRC32().apply { update(mimetypeBytes) }.value

        val encoder = ZipEncoder()
            .addFile("mimetype", mimetypeBytes, ZipEncoder.Compression.STORED)
            .mkdir("META-INF")
            .addTextFile("META-INF/container.xml", "<container/>")
            .mkdir("OEBPS/images")
            .addFile("OEBPS/images/pic.bin", byteArrayOf(1, 2, 3, 4))

        assertEquals(
            listOf(
                "mimetype",
                "META-INF/",
                "META-INF/container.xml",
                "OEBPS/",
                "OEBPS/images/",
                "OEBPS/images/pic.bin",
            ),
            encoder.paths.toList(),
        )
        assertTrue("mimetype" in encoder)
        assertTrue("OEBPS/images/" in encoder)
        assertFalse("missing.txt" in encoder)

        val zipBytes = encoder.encode()
        val seenEntries = mutableListOf<Triple<String, Int, Long>>()
        var mimetypeCrc = -1L
        var mimetypeSize = -1L

        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "mimetype") {
                    mimetypeCrc = entry.crc
                    mimetypeSize = entry.size
                }
                seenEntries.add(Triple(entry.name, entry.method, entry.size))
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        assertEquals(
            listOf(
                "mimetype",
                "META-INF/",
                "META-INF/container.xml",
                "OEBPS/",
                "OEBPS/images/",
                "OEBPS/images/pic.bin",
            ),
            seenEntries.map { it.first },
        )
        assertEquals(ZipEntry.STORED, seenEntries[0].second)
        assertEquals(20L, mimetypeSize)
        assertEquals(expectedCrc, mimetypeCrc)
        assertEquals(ZipEntry.STORED, seenEntries[1].second)
        assertEquals(0L, seenEntries[1].third)
        assertEquals(ZipEntry.DEFLATED, seenEntries[2].second)
    }

    @Test
    fun `round-trips between ZipEncoder and ZipDecoder via bytes stream and file`(@TempDir tempDir: Path) {
        val sourceFile = tempDir.resolve("input.bin").toFile().apply {
            writeBytes(byteArrayOf(42, 43, 44))
        }
        val outFile = tempDir.resolve("nested/out.zip").toFile()

        val mutableBytes = byteArrayOf(10, 20, 30)
        val encoder = ZipEncoder()
            .mkdir("docs\\nested")
            .addTextFile("/docs/nested/hello.txt", "Café ☕")
            .addFile("raw.bin", mutableBytes)
            .addFile("from-disk.bin", sourceFile)

        // Mutating caller's array after addFile must not affect encoded bytes
        mutableBytes[0] = 99

        val firstBytes = encoder.encode()
        val secondBytes = encoder.encode()
        encoder.writeToFile(outFile)

        val streamBaos = ByteArrayOutputStream()
        encoder.writeTo(streamBaos)

        ZipDecoder.fromBytes(firstBytes).use { decodedFirst ->
            ZipDecoder.fromBytes(secondBytes).use { decodedSecond ->
                ZipDecoder.fromFile(outFile).use { decodedFile ->
                    ZipDecoder.fromBytes(streamBaos.toByteArray()).use { decodedStream ->
                        assertEquals(decodedFirst.sha256, decodedSecond.sha256)
                        assertEquals(decodedFirst.sha256, decodedFile.sha256)
                        assertEquals(decodedFirst.sha256, decodedStream.sha256)

                        assertEquals("Café ☕", decodedFirst.readText("docs/nested/hello.txt"))
                        assertEquals("Café ☕", decodedFile.readText("DOCS/NESTED/HELLO.TXT"))
                        assertArrayEquals(byteArrayOf(10, 20, 30), decodedFirst.findBytes("raw.bin"))
                        assertArrayEquals(byteArrayOf(42, 43, 44), decodedFile.openStream("from-disk.bin")!!.use { it.readBytes() })
                    }
                }
            }
        }
    }

    @Test
    fun `mkdir is idempotent and rejects collisions with files`() {
        val encoder = ZipEncoder()
            .mkdir("OEBPS")
            .mkdir("OEBPS/")
            .mkdir("OEBPS/images")
            .addTextFile("readme.txt", "hi")

        assertEquals(listOf("OEBPS/", "OEBPS/images/", "readme.txt"), encoder.paths.toList())

        assertThrows(IllegalArgumentException::class.java) {
            encoder.mkdir("readme.txt")
        }
        assertThrows(IllegalArgumentException::class.java) {
            encoder.mkdir("readme.txt/sub")
        }
        assertThrows(IllegalArgumentException::class.java) {
            encoder.addTextFile("OEBPS", "collide with dir")
        }
        assertThrows(IllegalArgumentException::class.java) {
            encoder.addTextFile("readme.txt/child.txt", "collide with file ancestor")
        }
    }

    @Test
    fun `rejects invalid paths traversal and duplicate files`() {
        val encoder = ZipEncoder().addTextFile("a.txt", "one")

        assertThrows(IllegalArgumentException::class.java) { encoder.addTextFile("a.txt", "two") }
        assertThrows(IllegalArgumentException::class.java) { encoder.addTextFile("", "blank") }
        assertThrows(IllegalArgumentException::class.java) { encoder.addTextFile("   ", "blank") }
        assertThrows(IllegalArgumentException::class.java) { encoder.addTextFile("dir/", "trailing slash") }
        assertThrows(IllegalArgumentException::class.java) { encoder.addTextFile("../escape.txt", "bad") }
        assertThrows(IllegalArgumentException::class.java) { encoder.addTextFile("a/../b.txt", "bad") }
        assertThrows(IllegalArgumentException::class.java) { encoder.addTextFile("a/./b.txt", "bad") }
        assertThrows(IllegalArgumentException::class.java) { encoder.addTextFile("a//b.txt", "bad") }
        assertThrows(IllegalArgumentException::class.java) { encoder.mkdir("") }
        assertThrows(IllegalArgumentException::class.java) { encoder.mkdir("a/../b") }
    }

    @Test
    fun `fromStream with tempDir streams lazily via ZipFile and cleans up temp file on close`(@TempDir tempDir: Path) {
        val cacheDir = tempDir.resolve("cache").toFile()
        val zipBytes = ZipEncoder()
            .addTextFile("OEBPS/ch1.xhtml", "<p>Streamed</p>")
            .addFile("OEBPS/data.bin", byteArrayOf(1, 2, 3))
            .encode()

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
        val zipBytes = ZipEncoder().addTextFile("dummy.txt", "ok").encode()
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

        val zipBytes = ZipEncoder()
            .addFile("meta-charset.html", isoBytes)
            .addFile("http-equiv.html", httpEquivBytes)
            .addFile("reversed-attrs.html", reversedAttrBytes)
            .encode()

        ZipDecoder.fromBytes(zipBytes).use { decoder ->
            assertTrue(decoder.readText("meta-charset.html")!!.contains("Café"))
            assertTrue(decoder.readText("http-equiv.html")!!.contains("Naïve"))
            assertTrue(decoder.readText("reversed-attrs.html")!!.contains("Résumé"))
        }
    }
}
