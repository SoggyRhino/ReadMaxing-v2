package com.readmaxing.epub

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubParserTest {

    @Test
    fun `parses EPUB 3 with nav document and metadata`(@TempDir tempDir: Path) {
        val epubBytes = buildEpub(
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
                    <dc:title>Test EPUB 3 Novel</dc:title>
                    <dc:creator>Author One</dc:creator>
                    <dc:creator>Author Two</dc:creator>
                    <dc:subject>Fantasy</dc:subject>
                    <dc:subject>Adventure</dc:subject>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="Text/ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="cover" href="Images/cover.png" media-type="image/png" properties="cover-image"/>
                  </manifest>
                  <spine>
                    <itemref idref="nav" linear="no"/>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/nav.xhtml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="toc">
                      <ol>
                        <li><a href="Text/ch1.xhtml">Chapter 1</a></li>
                        <li>
                          <span>Part Two</span>
                          <ol>
                            <li><a href="Text/ch2.xhtml#start">Chapter 2</a></li>
                          </ol>
                        </li>
                      </ol>
                    </nav>
                  </body>
                </html>
            """.trimIndent().toByteArray(),
            "OEBPS/Text/ch1.xhtml" to "<html><body><p>Hello 1</p></body></html>".toByteArray(),
            "OEBPS/Text/ch2.xhtml" to "<html><body><p>Hello 2</p></body></html>".toByteArray(),
            "OEBPS/Images/cover.png" to byteArrayOf(1, 2, 3, 4),
        )

        val epubFile = tempDir.resolve("sample.epub").toFile()
        epubFile.writeBytes(epubBytes)

        Epub.open(epubFile).use { book ->
            assertEquals("Test EPUB 3 Novel", book.title)
            assertEquals(listOf("Author One", "Author Two"), book.authors)
            assertEquals(listOf("Fantasy", "Adventure"), book.tags)
            assertTrue(book.hash.isNotBlank())
            assertEquals(2, book.chapters.size)
            assertEquals("Chapter 1", book.chapters[0].title)
            assertTrue(book.chapters[0].content.contains("Hello 1"))
            assertEquals("Chapter 2", book.chapters[1].title)
            assertTrue(book.chapters[1].content.contains("Hello 2"))
            assertEquals("Images/cover.png", book.cover?.href)
            assertEquals(4, book.cover?.readBytes()?.size)
        }
    }

    @Test
    fun `parses EPUB 2 with NCX toc and root OPF`() {
        val epubBytes = buildEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="2.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>EPUB 2 Classic</dc:title>
                    <dc:creator>Jane Doe</dc:creator>
                    <meta name="cover" content="cover-img"/>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c1" href="ch1.html" media-type="text/html"/>
                    <item id="c2" href="ch2.html" media-type="text/html"/>
                    <item id="cover-img" href="cover.jpg" media-type="image/jpeg"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "toc.ncx" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="np-1" playOrder="1">
                      <navLabel><text>Prologue</text></navLabel>
                      <content src="ch1.html"/>
                      <navPoint id="np-2" playOrder="2">
                        <navLabel><text>Section 1.1</text></navLabel>
                        <content src="ch2.html#p1"/>
                      </navPoint>
                    </navPoint>
                  </navMap>
                </ncx>
            """.trimIndent().toByteArray(),
            "ch1.html" to "<html><body>Prologue body</body></html>".toByteArray(),
            "ch2.html" to "<html><body>Section body</body></html>".toByteArray(),
            "cover.jpg" to byteArrayOf(9, 8, 7),
        )

        Epub.fromBytes(epubBytes).use { book ->
            assertEquals("EPUB 2 Classic", book.title)
            assertEquals(listOf("Jane Doe"), book.authors)
            assertEquals(2, book.chapters.size)
            assertEquals("Prologue", book.chapters[0].title)
            assertEquals("Section 1.1", book.chapters[1].title)
            assertEquals("cover.jpg", book.cover?.href)
        }
    }

    @Test
    fun `falls back to spine skipping non-linear and nav items`() {
        val epubBytes = buildEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Spine Fallback</dc:title>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="notes" href="notes.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="notes" linear="no"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "ch1.xhtml" to "<html/>".toByteArray(),
            "notes.xhtml" to "<html/>".toByteArray(),
            "ch2.xhtml" to "<html/>".toByteArray(),
        )

        val novel = EpubParser.fromBytes(epubBytes).parse()

        assertEquals("Spine Fallback", novel.title)
        assertEquals(2, novel.chapters.size)
    }

    @Test
    fun `deduplicates fragment TOC entries and preserves spine items omitted from TOC`() {
        val epubBytes = buildEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS\content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Fragment &amp; Spine Test</dc:title>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="intro" href="Text/intro.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="nav" linear="no"/>
                    <itemref idref="intro"/>
                    <itemref idref="ch1"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/nav.xhtml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="toc">
                      <ol>
                        <li>
                          <a href="Text/ch1.xhtml#part1">Chapter 1</a>
                          <ol>
                            <li><a href="Text/ch1.xhtml#part2">Section 1.2</a></li>
                          </ol>
                        </li>
                      </ol>
                    </nav>
                  </body>
                </html>
            """.trimIndent().toByteArray(),
            "OEBPS/Text/intro.xhtml" to "<html><body>Intro</body></html>".toByteArray(),
            "OEBPS/Text/ch1.xhtml" to "<html><body><div id='part1'>A</div><div id='part2'>B</div></body></html>".toByteArray(),
        )

        val novel = EpubParser.fromBytes(epubBytes).parse()

        assertEquals(2, novel.chapters.size)
        assertEquals("", novel.chapters[0].title)
        assertTrue(novel.chapters[0].content.contains("Intro"))
        assertEquals("Chapter 1", novel.chapters[1].title)
        assertTrue(novel.chapters[1].content.contains("part2"))
    }

    @Test
    fun `falls back to NCX when nav document is malformed XML`() {
        val epubBytes = buildEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Malformed Nav Test</dc:title>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="ch1"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "nav.xhtml" to "<html><body><nav epub:type=\"toc\"><ol><li>unclosed".toByteArray(),
            "toc.ncx" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="np-1">
                      <navLabel><text>NCX Chapter 1</text></navLabel>
                      <content src="ch1.xhtml"/>
                    </navPoint>
                  </navMap>
                </ncx>
            """.trimIndent().toByteArray(),
            "ch1.xhtml" to "<html><body>Body</body></html>".toByteArray(),
        )

        val novel = EpubParser.fromBytes(epubBytes).use { it.parse() }
        assertEquals(1, novel.chapters.size)
        assertEquals("NCX Chapter 1", novel.chapters[0].title)
    }

    @Test
    fun `parses EPUB 2 named HTML entities like nbsp and mdash in OPF and NCX`() {
        val epubBytes = buildEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="2.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Book&nbsp;One &mdash; Revised</dc:title>
                    <dc:creator>Author&nbsp;Name</dc:creator>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c1" href="ch1.html" media-type="text/html"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="c1"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "toc.ncx" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="np-1">
                      <navLabel><text>Chapter&nbsp;1 &mdash; Opening</text></navLabel>
                      <content src="ch1.html"/>
                    </navPoint>
                  </navMap>
                </ncx>
            """.trimIndent().toByteArray(),
            "ch1.html" to "<html><body>Body</body></html>".toByteArray(),
        )

        val novel = EpubParser.fromBytes(epubBytes).use { it.parse() }
        assertEquals("Book One \u2014 Revised", novel.title)
        assertEquals(listOf("Author Name"), novel.authors)
        assertEquals("Chapter 1 \u2014 Opening", novel.chapters[0].title)
    }

    @Test
    fun `ignores landmarks nav and falls back to NCX`() {
        val epubBytes = buildEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Landmarks Only</dc:title>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="ch1"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "nav.xhtml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="landmarks">
                      <ol><li><a href="ch1.xhtml">Start Reading</a></li></ol>
                    </nav>
                  </body>
                </html>
            """.trimIndent().toByteArray(),
            "toc.ncx" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="np-1">
                      <navLabel><text>Real Chapter Title</text></navLabel>
                      <content src="ch1.xhtml"/>
                    </navPoint>
                  </navMap>
                </ncx>
            """.trimIndent().toByteArray(),
            "ch1.xhtml" to "<html><body>Body</body></html>".toByteArray(),
        )

        val novel = EpubParser.fromBytes(epubBytes).parse()

        assertEquals(1, novel.chapters.size)
        assertEquals("Real Chapter Title", novel.chapters[0].title)
    }

    @Test
    fun `supports repeated parse calls and value equality on Novel and Image`(@TempDir tempDir: Path) {
        val epubBytes = buildEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Equality Test</dc:title>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="img" href="cover.png" media-type="image/png"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "ch1.xhtml" to "<html/>".toByteArray(),
            "cover.png" to byteArrayOf(10, 20, 30),
        )

        val epubFile = tempDir.resolve("repeat.epub").toFile()
        epubFile.writeBytes(epubBytes)

        EpubParser.fromFile(epubFile).use { fileParser ->
            val first = fileParser.parse()
            val second = fileParser.parse()
            Epub.fromStream(epubBytes.inputStream()).use { fromStream ->
                assertEquals(first.metadata, second.metadata)
                assertEquals(first.hash, second.hash)
                assertEquals(first.hash, fromStream.hash)
                assertEquals(first.chapters.map { it.title to it.content }, fromStream.chapters.map { it.title to it.content })
                assertEquals(first.resources.map { it.href }, fromStream.resources.map { it.href })
            }
        }
    }

    @Test
    fun `simplifies chapter HTML only when simplifyHtml flag is enabled`() {
        val chapterHtml = "<html><body><div><div><div class=\"wrap\"><p class=\"p1\">Deep <span>Text</span></p></div></div></div></body></html>"
        val epubBytes = buildEpub(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Simplify Flag Test</dc:title>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "ch1.xhtml" to chapterHtml.toByteArray(),
        )

        val raw = EpubParser.fromBytes(epubBytes).parse()
        assertEquals(chapterHtml, raw.chapters[0].content)

        val simplified = EpubParser.fromBytes(epubBytes, simplifyHtml = true).parse()
        assertEquals("<html><head></head><body><p>Deep Text</p></body></html>", simplified.chapters[0].content)
    }

    @Test
    fun `throws IllegalStateException when container xml is missing`() {
        val invalidZip = buildEpub("dummy.txt" to "hello".toByteArray())
        assertThrows(IllegalStateException::class.java) {
            EpubParser.fromBytes(invalidZip).parse()
        }
    }

    @Test
    fun `resolves wrapped links in EPUB 3 nav li elements and detects chapter encodings`() {
        val isoChapter = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><html><body><p>Caf\u00E9</p></body></html>"
            .toByteArray(Charsets.ISO_8859_1)
        val utf16Chapter = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            "<html><body><p>Na\u00EFve</p></body></html>".toByteArray(Charsets.UTF_16LE)

        val epubBytes = buildEpub(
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
                    <dc:title>Encoding &amp; Nav Test</dc:title>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ch1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="Text/ch2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/nav.xhtml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="toc">
                      <ol>
                        <li><span><a href="Text/ch1.xhtml">Wrapped Chapter 1</a></span></li>
                        <li>
                          <span>Part Header</span>
                          <ol>
                            <li><a href="Text/ch2.xhtml">Chapter 2</a></li>
                          </ol>
                        </li>
                      </ol>
                    </nav>
                  </body>
                </html>
            """.trimIndent().toByteArray(),
            "OEBPS/Text/ch1.xhtml" to isoChapter,
            "OEBPS/Text/ch2.xhtml" to utf16Chapter,
        )

        val parser = epubBytes.inputStream().use { EpubParser(it) }
        val novel = parser.parse()

        assertEquals(2, novel.chapters.size)
        assertEquals("Wrapped Chapter 1", novel.chapters[0].title)
        assertTrue(novel.chapters[0].content.contains("Café"))
        assertEquals("Chapter 2", novel.chapters[1].title)
        assertTrue(novel.chapters[1].content.contains("Naïve"))
    }

    @Test
    fun `detects EPUB 2 cover metadata with arbitrary ID and rejects DRM encryption while allowing font obfuscation`() {
        val baseEntries = arrayOf(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package version="2.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Cover &amp; Encryption Test</dc:title>
                    <meta name="cover" content="img-99"/>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="img-99" href="artwork.jpg" media-type="image/jpeg"/>
                  </manifest>
                  <spine>
                    <itemref idref="ch1"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "ch1.xhtml" to "<html><body><p>Hello</p></body></html>".toByteArray(),
            "artwork.jpg" to byteArrayOf(1, 2, 3),
        )

        val fontObfuscationXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"
                        xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
              <enc:EncryptedData>
                <enc:EncryptionMethod Algorithm="http://www.idpf.org/2008/embedding"/>
                <enc:CipherData><enc:CipherReference URI="Fonts/serif.otf"/></enc:CipherData>
              </enc:EncryptedData>
            </encryption>
        """.trimIndent().toByteArray()

        val drmXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"
                        xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
              <enc:EncryptedData>
                <enc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/>
                <enc:CipherData><enc:CipherReference URI="ch1.xhtml"/></enc:CipherData>
              </enc:EncryptedData>
            </encryption>
        """.trimIndent().toByteArray()

        val withFonts = buildEpub(*baseEntries, "META-INF/encryption.xml" to fontObfuscationXml)
        Epub.fromBytes(withFonts).use { parsed ->
            assertEquals("artwork.jpg", parsed.cover?.href)
            assertTrue(parsed.resource("artwork.jpg")?.isCover == true)
        }

        val withDrm = buildEpub(*baseEntries, "META-INF/encryption.xml" to drmXml)
        assertThrows(DrmProtectedEpubException::class.java) {
            Epub.fromBytes(withDrm).use { }
        }
    }

    private fun buildEpub(vararg entries: Pair<String, ByteArray>): ByteArray {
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
