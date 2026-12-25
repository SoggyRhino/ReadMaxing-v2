package com.readmaxing.epub

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterOutputStream
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDateTime
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Document as DomDocument

class EpubBuilderTest {

    private val samplePng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D,
    )
    private val sampleJpeg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
    )
    private val sampleGif = "GIF89a\u0001\u0000".toByteArray(Charsets.US_ASCII)
    private val sampleWebp = "RIFF\u0010\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.US_ASCII)
    private val sampleSvg = """<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"/>"""
        .toByteArray(Charsets.UTF_8)

    @Test
    fun `writes spec-compliant uncompressed mimetype as first ZIP entry`() {
        val bytes = epub("Spec Test") {
            cover(samplePng)
            chapter("Chapter 1", "<p>Hello</p>")
        }

        val entryNames = mutableListOf<String>()
        var firstMethod = -1
        var firstCrc = -1L
        var firstSize = -1L
        var firstBytes = ByteArray(0)

        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entryNames.isEmpty()) {
                    firstMethod = entry.method
                    firstCrc = entry.crc
                    firstSize = entry.size
                    firstBytes = zis.readBytes()
                }
                entryNames.add(entry.name)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val expectedMime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        val expectedCrc = CRC32().apply { update(expectedMime) }.value

        assertEquals("mimetype", entryNames.first())
        assertEquals(ZipEntry.STORED, firstMethod)
        assertEquals(20L, firstSize)
        assertEquals(expectedCrc, firstCrc)
        assertArrayEquals(expectedMime, firstBytes)
        assertTrue("META-INF/" in entryNames)
        assertTrue("OEBPS/" in entryNames)
        assertTrue("OEBPS/images/" in entryNames)
    }

    @Test
    fun `builds full EPUB 3 that round-trips metadata chapters and lazy resources cleanly`(@TempDir tempDir: Path) {
        val modified = Instant.parse("2026-06-15T12:34:56Z")
        val epubFile = tempDir.resolve("novel.epub").toFile()

        val builder = EpubBuilder("The Starlight Archive").apply {
            identifier = "urn:uuid:12345678-1234-1234-1234-1234567890ab"
            language = "en"
            description = "A grand space opera."
            publisher = "ReadMaxing Press"
            this.modified = modified
            author("Alice Vance")
            authors(listOf("Bob Mercer"))
            tag("Sci-Fi")
            tags(listOf("Adventure", "Space Opera"))
            cover(sampleJpeg)
            image("map.png", samplePng)
            image("illustrations/ship.webp", sampleWebp)
            chapter("Prologue", "<p>Stars burned bright.</p><img src=\"images/map.png\" alt=\"Map\">")
            chapter("Chapter 1: Departure", "<html><body><p>Launch<br>sequence.</p></body></html>")
        }

        val bytes = builder.build()
        builder.buildToFile(epubFile)

        Epub.fromBytes(bytes).use { parsedFromBytes ->
            Epub.open(epubFile).use { parsedFromFile ->
                assertEquals(parsedFromBytes.metadata, parsedFromFile.metadata)
                assertEquals(parsedFromBytes.hash, parsedFromFile.hash)
                assertEquals("The Starlight Archive", parsedFromBytes.title)
                assertEquals("urn:uuid:12345678-1234-1234-1234-1234567890ab", parsedFromBytes.metadata.identifier)
                assertEquals("en", parsedFromBytes.metadata.language)
                assertEquals("A grand space opera.", parsedFromBytes.metadata.description)
                assertEquals("ReadMaxing Press", parsedFromBytes.metadata.publisher)
                assertEquals(modified, parsedFromBytes.metadata.modified)
                assertEquals(listOf("Alice Vance", "Bob Mercer"), parsedFromBytes.authors)
                assertEquals(listOf("Sci-Fi", "Adventure", "Space Opera"), parsedFromBytes.tags)

                assertEquals(2, parsedFromBytes.chapters.size)
                assertEquals("Prologue", parsedFromBytes.chapters[0].title)
                assertTrue(parsedFromBytes.chapters[0].content.contains("Stars burned bright."))
                assertTrue(parsedFromBytes.chapters[0].content.contains("images/map.png"))
                assertEquals("Chapter 1: Departure", parsedFromBytes.chapters[1].title)
                assertTrue(parsedFromBytes.chapters[1].content.contains("Launch"))

                assertEquals(3, parsedFromBytes.images.size)
                val cover = parsedFromBytes.cover
                assertNotNull(cover)
                assertEquals("cover-image", cover!!.id)
                assertEquals("images/cover.jpg", cover.href)
                assertEquals("image/jpeg", cover.mediaType)
                assertArrayEquals(sampleJpeg, cover.readBytes())

                val map = parsedFromBytes.resource("images/map.png")
                assertNotNull(map)
                assertEquals("image/png", map!!.mediaType)
                assertArrayEquals(samplePng, map.readBytes())

                val ship = parsedFromBytes.resource("illustrations/ship.webp")
                assertNotNull(ship)
                assertEquals("image/webp", ship!!.mediaType)
                assertArrayEquals(sampleWebp, ship.readBytes())
            }
        }

        ZipDecoder.fromBytes(bytes).use { decoder ->
            parseStrictXml(decoder.findBytes("META-INF/container.xml")!!)
            val opfRoot = parseStrictXml(decoder.findBytes("OEBPS/content.opf")!!).documentElement
            parseStrictXml(decoder.findBytes("OEBPS/nav.xhtml")!!)
            parseStrictXml(decoder.findBytes("OEBPS/toc.ncx")!!)
            parseStrictXml(decoder.findBytes("OEBPS/chapter-001.xhtml")!!)
            parseStrictXml(decoder.findBytes("OEBPS/chapter-002.xhtml")!!)

            assertEquals("pub-id", opfRoot.getAttribute("unique-identifier"))
            val opfText = decoder.readText("OEBPS/content.opf")!!
            assertTrue("""<meta property="dcterms:modified">2026-06-15T12:34:56Z</meta>""" in opfText)
            assertTrue("""<meta name="cover" content="cover-image"/>""" in opfText)
            assertTrue("""properties="cover-image"""" in opfText)
            assertTrue("""<dc:description>A grand space opera.</dc:description>""" in opfText)
            assertTrue("""<dc:publisher>ReadMaxing Press</dc:publisher>""" in opfText)
        }
    }

    @Test
    fun `round-trips simplified HTML via Epub toBytes into valid XHTML`() {
        val original = epub("Simplify Roundtrip") {
            author("Jane Doe")
            tag("Mystery")
            cover(samplePng)
            image("scene.gif", sampleGif)
            chapter(
                "Ch 1",
                "<div><p>Line 1<br>Line 2 &amp; more&nbsp;text</p><hr><img src=\"images/scene.gif\" alt=\"Scene\"></div>",
            )
        }

        val rebuiltBytes = Epub.fromBytes(original, simplifyHtml = true).use { it.toBytes() }

        ZipDecoder.fromBytes(rebuiltBytes).use { decoder ->
            val chapterDoc = parseStrictXml(decoder.findBytes("OEBPS/chapter-001.xhtml")!!)
            assertTrue(chapterDoc.getElementsByTagName("img").length > 0)
            assertTrue(chapterDoc.getElementsByTagName("hr").length > 0)
        }

        Epub.fromBytes(rebuiltBytes).use { reparsed ->
            assertEquals("Simplify Roundtrip", reparsed.title)
            assertEquals(listOf("Jane Doe"), reparsed.authors)
            assertEquals(listOf("Mystery"), reparsed.tags)
            assertEquals(1, reparsed.chapters.size)
            assertEquals("Ch 1", reparsed.chapters[0].title)
            assertEquals(2, reparsed.images.size)
            assertEquals("images/cover.png", reparsed.cover?.href)
        }
    }

    @Test
    fun `escapes XML special characters Unicode and strips illegal XML control characters`() {
        val bytes = epub("Tom & Jerry <\"Best\" 'Volume'> 日本語\u0000\u000B") {
            author("A & B <Co.>")
            tag("Sci-Fi & Fantasy")
            chapter("Ch 1: <Start> & \"End\"\u0007", "<p>Body with &amp; and \u0000null</p>")
        }

        ZipDecoder.fromBytes(bytes).use { decoder ->
            parseStrictXml(decoder.findBytes("OEBPS/content.opf")!!)
            parseStrictXml(decoder.findBytes("OEBPS/nav.xhtml")!!)
            parseStrictXml(decoder.findBytes("OEBPS/toc.ncx")!!)
            parseStrictXml(decoder.findBytes("OEBPS/chapter-001.xhtml")!!)
        }

        Epub.fromBytes(bytes).use { parsed ->
            assertEquals("Tom & Jerry <\"Best\" 'Volume'> 日本語", parsed.title)
            assertEquals(listOf("A & B <Co.>"), parsed.authors)
            assertEquals(listOf("Sci-Fi & Fantasy"), parsed.tags)
            assertEquals("Ch 1: <Start> & \"End\"", parsed.chapters[0].title)
        }
    }

    @Test
    fun `strips unpaired UTF-16 surrogates while preserving valid emoji pairs`() {
        val loneHigh = '\uD800'
        val loneLow = '\uDC00'
        val emoji = "\uD83D\uDE00"
        val bytes = epub("Surrogate $loneHigh Book $emoji $loneLow") {
            chapter("Ch $loneHigh 1 $emoji", "<p>Hi $loneLow there $emoji!</p>")
        }

        ZipDecoder.fromBytes(bytes).use { decoder ->
            parseStrictXml(decoder.findBytes("OEBPS/content.opf")!!)
            parseStrictXml(decoder.findBytes("OEBPS/chapter-001.xhtml")!!)
        }

        Epub.fromBytes(bytes).use { parsed ->
            assertTrue(emoji in parsed.title)
            assertTrue(parsed.title.none { it == loneHigh || it == loneLow })
            assertTrue(emoji in parsed.chapters[0].content)
        }
    }

    @Test
    fun `supports textChapter stylesheet custom chapter paths and generic EpubResource`() {
        val bytes = epub("Styled Book") {
            stylesheet = "body { font-family: serif; }"
            resource(
                EpubResource.fromBytes(
                    href = "audio/ch1.mp3",
                    bytes = byteArrayOf(0x49, 0x44, 0x33),
                    mediaType = "audio/mpeg",
                ),
            )
            textChapter(
                title = "Chapter One",
                plainText = "First paragraph with <tags> & ampersand.\nLine two.\n\nSecond paragraph.",
                fileName = "Text/ch1.xhtml",
            )
        }

        ZipDecoder.fromBytes(bytes).use { decoder ->
            assertEquals("body { font-family: serif; }", decoder.readText("OEBPS/styles.css"))

            val chapterText = decoder.readText("OEBPS/Text/ch1.xhtml")!!
            assertTrue("""href="../styles.css"""" in chapterText)
            assertTrue("&lt;tags&gt; &amp; ampersand." in chapterText)
            assertTrue("<br />" in chapterText)

            val chapterDoc = parseStrictXml(decoder.findBytes("OEBPS/Text/ch1.xhtml")!!)
            assertEquals(2, chapterDoc.getElementsByTagName("p").length)
        }

        Epub.fromBytes(bytes).use { parsed ->
            assertEquals("Chapter One", parsed.chapters[0].title)
            assertArrayEquals(byteArrayOf(0x49, 0x44, 0x33), parsed.resource("audio/ch1.mp3")?.readBytes())
        }
    }

    @Test
    fun `detects image media types from magic bytes and extensions and replaces cover`(@TempDir tempDir: Path) {
        val coverFile = tempDir.resolve("cover.svg").toFile().apply { writeBytes(sampleSvg) }
        val extraFile = tempDir.resolve("diagram.gif").toFile().apply { writeBytes(sampleGif) }

        val bytes = epub("Media Test") {
            cover(samplePng)
            cover(coverFile)
            image(extraFile)
            image("noext-jpeg", sampleJpeg)
            image("noext-webp", sampleWebp)
            image("noext-svg", sampleSvg)
            chapter("Only Chapter", "<p>Hi</p>")
        }

        Epub.fromBytes(bytes).use { parsed ->
            assertEquals(5, parsed.images.size)
            assertEquals("image/svg+xml", parsed.resource("images/cover.svg")?.mediaType)
            assertEquals("image/gif", parsed.resource("images/diagram.gif")?.mediaType)
            assertEquals("image/jpeg", parsed.resource("images/noext-jpeg")?.mediaType)
            assertEquals("image/webp", parsed.resource("images/noext-webp")?.mediaType)
            assertEquals("image/svg+xml", parsed.resource("images/noext-svg")?.mediaType)
        }
    }

    @Test
    fun `guards blank chapter title with fallback TOC label`() {
        val bytes = epub("Fallback Test") {
            chapter("", "<p>Untitled intro</p>")
        }

        ZipDecoder.fromBytes(bytes).use { decoder ->
            val navText = decoder.readText("OEBPS/nav.xhtml")!!
            val ncxText = decoder.readText("OEBPS/toc.ncx")!!
            assertTrue(">Chapter 1</a>" in navText)
            assertTrue("<text>Chapter 1</text>" in ncxText)
        }

        Epub.fromBytes(bytes).use { parsed ->
            assertEquals(1, parsed.chapters.size)
            assertEquals("Chapter 1", parsed.chapters[0].title)
        }
    }

    @Test
    fun `fails fast on missing required fields invalid inputs and collisions`() {
        assertThrows(IllegalStateException::class.java) {
            EpubBuilder().chapter("Ch 1", "<p>Hi</p>").build()
        }
        assertThrows(IllegalStateException::class.java) {
            EpubBuilder("Empty Book").build()
        }
        assertThrows(IllegalArgumentException::class.java) { EpubBuilder("T").author("  ") }
        assertThrows(IllegalArgumentException::class.java) { EpubBuilder("T").tag("") }
        assertThrows(IllegalArgumentException::class.java) { EpubBuilder("T").apply { language = " " } }
        assertThrows(IllegalArgumentException::class.java) { EpubBuilder("T").apply { identifier = "" } }

        assertThrows(IllegalArgumentException::class.java) {
            EpubBuilder("T").cover(ByteArray(0), "image/png")
        }
        assertThrows(IllegalArgumentException::class.java) {
            EpubBuilder("T").image("a.png", ByteArray(0))
        }

        assertThrows(IllegalArgumentException::class.java) {
            EpubBuilder("T").image("mystery", byteArrayOf(1, 2, 3, 4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            EpubBuilder("T").cover(byteArrayOf(1, 2, 3, 4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            EpubBuilder("T").image("a.png", samplePng, mediaType = "application/octet-stream")
        }

        assertThrows(IllegalArgumentException::class.java) {
            EpubBuilder("T").image("../evil.png", samplePng)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EpubBuilder("T").chapter("Ch", "<p>Hi</p>", fileName = "content.opf")
        }

        val builder = EpubBuilder("T").cover(samplePng).image("pic.png", samplePng)
        assertThrows(IllegalArgumentException::class.java) {
            builder.image("pic.png", samplePng)
        }
        assertThrows(IllegalArgumentException::class.java) {
            builder.image("cover.png", samplePng)
        }
    }

    @Test
    fun `build is non-destructive and deterministic across repeated calls`() {
        val builder = EpubBuilder("Repeat Test")
            .author("Author")
            .chapter("Ch 1", "<p>Hello</p>")

        val first = builder.build()
        val second = builder.build()

        assertArrayEquals(first, second)
    }

    @Test
    fun `stores raster media uncompressed deflates SVG and text sets fixed timestamps and leaves output stream open`() {
        var streamClosed = false
        val baos = ByteArrayOutputStream()
        val trackedStream = object : FilterOutputStream(baos) {
            override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            override fun close() {
                streamClosed = true
            }
        }

        EpubBuilder("Stream & Compression Test")
            .cover(samplePng)
            .image("photo.jpg", sampleJpeg)
            .image("vector.svg", sampleSvg)
            .chapter("Ch 1", "<p>Hello</p>")
            .buildTo(trackedStream)

        assertTrue(!streamClosed, "buildTo() must finish the ZIP without closing the caller's OutputStream")

        val methodsByPath = mutableMapOf<String, Int>()
        val timesByPath = mutableMapOf<String, LocalDateTime>()
        ZipInputStream(ByteArrayInputStream(baos.toByteArray())).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                methodsByPath[entry.name] = entry.method
                timesByPath[entry.name] = entry.timeLocal
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        assertEquals(ZipEntry.STORED, methodsByPath["mimetype"])
        assertEquals(ZipEntry.STORED, methodsByPath["OEBPS/images/cover.png"])
        assertEquals(ZipEntry.STORED, methodsByPath["OEBPS/images/photo.jpg"])
        assertEquals(ZipEntry.DEFLATED, methodsByPath["OEBPS/images/vector.svg"])
        assertEquals(ZipEntry.DEFLATED, methodsByPath["OEBPS/content.opf"])
        assertEquals(ZipEntry.DEFLATED, methodsByPath["OEBPS/chapter-001.xhtml"])

        val expectedTime = LocalDateTime.of(2000, 1, 1, 0, 0)
        for ((path, time) in timesByPath) {
            assertEquals(expectedTime, time, "Expected fixed timestamp for $path")
        }
    }

    @Test
    fun `emits xmlns epub on chapters and percent-encodes hrefs with spaces and Unicode`() {
        val bytes = epub("Href & Namespace Test") {
            image("illustrations/café map.png", samplePng)
            chapter(
                title = "Chapter 1",
                content = """<p>See <a epub:type="noteref" href="#fn1">1</a></p><img src="illustrations/café map.png" alt="Map"/>""",
                fileName = "Text/chapter 1.xhtml",
            )
        }

        ZipDecoder.fromBytes(bytes).use { decoder ->
            val chapterXml = decoder.readText("OEBPS/Text/chapter 1.xhtml")!!
            assertTrue("""xmlns:epub="http://www.idpf.org/2007/ops"""" in chapterXml)
            parseStrictXml(decoder.findBytes("OEBPS/Text/chapter 1.xhtml")!!)

            val opfText = decoder.readText("OEBPS/content.opf")!!
            assertTrue("""href="Text/chapter%201.xhtml"""" in opfText)
            assertTrue("""href="illustrations/caf%C3%A9%20map.png"""" in opfText)

            val navText = decoder.readText("OEBPS/nav.xhtml")!!
            assertTrue("""href="Text/chapter%201.xhtml"""" in navText)

            assertTrue("""src="../illustrations/caf%C3%A9%20map.png"""" in chapterXml)
        }

        Epub.fromBytes(bytes).use { reparsed ->
            assertEquals(1, reparsed.chapters.size)
            assertEquals("Chapter 1", reparsed.chapters[0].title)
            assertNotNull(reparsed.resource("illustrations/café map.png"))
        }
    }

    @Test
    fun `round-trips nested chapters with relative image paths and arbitrary cover ID via fromEpub`() {
        val original = buildRawEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Nested Roundtrip</dc:title>
                  </metadata>
                  <manifest>
                    <item id="img-hero" href="art/hero.png" media-type="image/png" properties="cover-image"/>
                    <item id="img-map" href="Images/world%20map.jpg" media-type="image/jpeg"/>
                    <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/Text/ch1.xhtml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <p><a epub:type="noteref" href="#n1">note</a></p>
                    <img src="../Images/world%20map.jpg" alt="World Map"/>
                  </body>
                </html>
            """.trimIndent().toByteArray(),
            "OEBPS/art/hero.png" to samplePng,
            "OEBPS/Images/world map.jpg" to sampleJpeg,
        )

        val rebuilt = Epub.fromBytes(original).use { parsed ->
            assertEquals("art/hero.png", parsed.cover?.href)
            assertTrue(parsed.resource("Images/world map.jpg")?.isCover == false)
            parsed.toBytes()
        }

        ZipDecoder.fromBytes(rebuilt).use { decoder ->
            val ch1Xml = decoder.readText("OEBPS/chapter-001.xhtml")!!
            parseStrictXml(decoder.findBytes("OEBPS/chapter-001.xhtml")!!)
            assertTrue("""src="Images/world%20map.jpg"""" in ch1Xml)
        }

        Epub.fromBytes(rebuilt).use { reparsed ->
            assertEquals("art/hero.png", reparsed.cover?.href)
            assertArrayEquals(samplePng, reparsed.cover?.readBytes())
            assertArrayEquals(sampleJpeg, reparsed.resource("Images/world map.jpg")?.readBytes())
        }
    }

    private fun buildRawEpub(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(baos).use { zip ->
            for ((path, content) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun parseStrictXml(bytes: ByteArray): DomDocument {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isValidating = false
        }
        return ByteArrayInputStream(bytes).use { factory.newDocumentBuilder().parse(it) }
    }
}
