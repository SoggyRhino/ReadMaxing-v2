package com.readmaxing.epub

import com.readmaxing.epub.zip.ZipDecoder
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

class DrmProtectedEpubException(message: String) : IllegalStateException(message)

data class EpubMetadata(
    val title: String,
    val authors: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val language: String = "en",
    val identifier: String? = null,
    val description: String? = null,
    val publisher: String? = null,
    val modified: Instant? = null,
)

class EpubResource(
    val href: String,
    val mediaType: String,
    val properties: Set<String> = emptySet(),
    val id: String = "",
    val openStream: () -> InputStream,
) {
    val isCover: Boolean
        get() = "cover-image" in properties

    fun readBytes(): ByteArray = openStream().use { it.readBytes() }

    fun readText(charset: Charset = Charsets.UTF_8): String = readBytes().toString(charset)

    companion object {
        fun fromBytes(
            href: String,
            bytes: ByteArray,
            mediaType: String,
            properties: Set<String> = emptySet(),
            id: String = "",
        ): EpubResource {
            val copy = bytes.copyOf()
            return EpubResource(
                href = href,
                mediaType = mediaType,
                properties = properties,
                id = id,
                openStream = { ByteArrayInputStream(copy) },
            )
        }

        fun fromFile(
            href: String,
            file: File,
            mediaType: String,
            properties: Set<String> = emptySet(),
            id: String = "",
        ): EpubResource {
            return EpubResource(
                href = href,
                mediaType = mediaType,
                properties = properties,
                id = id,
                openStream = { file.inputStream() },
            )
        }
    }
}

class EpubChapter(
    val title: String,
    val href: String = "",
    val id: String = "",
    contentProvider: () -> String,
) {
    constructor(
        title: String,
        content: String,
        href: String = "",
        id: String = "",
    ) : this(title = title, href = href, id = id, contentProvider = { content })

    val content: String by lazy(contentProvider)
}

class Epub(
    val metadata: EpubMetadata,
    val chapters: List<EpubChapter>,
    val resources: List<EpubResource> = emptyList(),
    val hash: String = "",
    private val closeable: Closeable? = null,
) : Closeable {

    val title: String get() = metadata.title
    val authors: List<String> get() = metadata.authors
    val tags: List<String> get() = metadata.tags

    val cover: EpubResource?
        get() = resources.firstOrNull { it.isCover }

    val images: List<EpubResource>
        get() = resources.filter { it.mediaType.startsWith("image/", ignoreCase = true) }

    fun resource(href: String): EpubResource? {
        val normalized = href.replace('\\', '/').trimStart('/')
        return resources.firstOrNull { it.href == normalized }
            ?: resources.firstOrNull { it.href.equals(normalized, ignoreCase = true) }
    }

    fun writeTo(outputStream: OutputStream) {
        EpubBuilder.fromEpub(this).buildTo(outputStream)
    }

    fun writeToFile(file: File) {
        EpubBuilder.fromEpub(this).buildToFile(file)
    }

    fun toBytes(): ByteArray = EpubBuilder.fromEpub(this).build()

    override fun close() {
        closeable?.close()
    }

    companion object {
        fun open(file: File, simplifyHtml: Boolean = false): Epub {
            val archive = ZipDecoder.fromFile(file)
            return try {
                EpubParser(archive, simplifyHtml).parse()
            } catch (err: Throwable) {
                archive.close()
                throw err
            }
        }

        fun fromBytes(bytes: ByteArray, simplifyHtml: Boolean = false): Epub {
            val archive = ZipDecoder.fromBytes(bytes)
            return try {
                EpubParser(archive, simplifyHtml).parse()
            } catch (err: Throwable) {
                archive.close()
                throw err
            }
        }

        fun fromStream(
            inputStream: InputStream,
            simplifyHtml: Boolean = false,
            tempDir: File? = null,
        ): Epub {
            val archive = ZipDecoder.fromStream(inputStream, tempDir = tempDir)
            return try {
                EpubParser(archive, simplifyHtml).parse()
            } catch (err: Throwable) {
                archive.close()
                throw err
            }
        }
    }
}
