package com.readmaxing.epub.zip

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipEncoder {

    enum class Compression {
        DEFLATED,
        STORED,
    }

    private sealed class Entry {
        data object Directory : Entry()
        class FileData(
            val bytes: ByteArray,
            val compression: Compression,
        ) : Entry()
    }

    private val entries = linkedMapOf<String, Entry>()

    val paths: Set<String>
        get() = entries.keys.toCollection(linkedSetOf())

    operator fun contains(path: String): Boolean {
        val normalized = path.replace('\\', '/').trimStart('/')
        return normalized in entries
    }

    fun mkdir(path: String): ZipEncoder {
        val segments = normalizeSegments(path, allowTrailingSlash = true)
        val prefix = StringBuilder()
        for (segment in segments) {
            prefix.append(segment)
            val asFile = prefix.toString()
            if (entries[asFile] is Entry.FileData) {
                throw IllegalArgumentException(
                    "Cannot create directory '$asFile/': a file already exists at '$asFile'.",
                )
            }
            prefix.append('/')
            val asDir = prefix.toString()
            if (asDir !in entries) {
                entries[asDir] = Entry.Directory
            }
        }
        return this
    }

    @JvmOverloads
    fun addFile(
        path: String,
        bytes: ByteArray,
        compression: Compression = Compression.DEFLATED,
    ): ZipEncoder {
        val segments = normalizeSegments(path, allowTrailingSlash = false)
        val filePath = segments.joinToString("/")

        if (filePath in entries) {
            throw IllegalArgumentException("Duplicate ZIP entry path: '$filePath'.")
        }
        if ("$filePath/" in entries) {
            throw IllegalArgumentException(
                "Cannot add file '$filePath': a directory already exists at '$filePath/'.",
            )
        }
        for (i in 1 until segments.size) {
            val ancestor = segments.subList(0, i).joinToString("/")
            if (entries[ancestor] is Entry.FileData) {
                throw IllegalArgumentException(
                    "Cannot add file '$filePath': ancestor path '$ancestor' is already a file.",
                )
            }
        }

        entries[filePath] = Entry.FileData(bytes.copyOf(), compression)
        return this
    }

    @JvmOverloads
    fun addFile(
        path: String,
        file: File,
        compression: Compression = Compression.DEFLATED,
    ): ZipEncoder {
        return addFile(path, file.readBytes(), compression)
    }

    @JvmOverloads
    fun addTextFile(
        path: String,
        content: String,
        charset: Charset = Charsets.UTF_8,
        compression: Compression = Compression.DEFLATED,
    ): ZipEncoder {
        return addFile(path, content.toByteArray(charset), compression)
    }

    fun encode(): ByteArray {
        val baos = ByteArrayOutputStream()
        writeTo(baos)
        return baos.toByteArray()
    }

    fun writeTo(outputStream: OutputStream) {
        ZipOutputStream(NonClosingOutputStream(outputStream)).use { zip ->
            for ((path, entry) in entries) {
                when (entry) {
                    Entry.Directory -> {
                        val zipEntry = ZipEntry(path).apply {
                            method = ZipEntry.STORED
                            size = 0L
                            compressedSize = 0L
                            crc = 0L
                            extra = null
                        }
                        zip.putNextEntry(zipEntry)
                        zip.closeEntry()
                    }
                    is Entry.FileData -> {
                        val zipEntry = ZipEntry(path)
                        when (entry.compression) {
                            Compression.STORED -> {
                                val crc = CRC32().apply { update(entry.bytes) }.value
                                zipEntry.method = ZipEntry.STORED
                                zipEntry.size = entry.bytes.size.toLong()
                                zipEntry.compressedSize = entry.bytes.size.toLong()
                                zipEntry.crc = crc
                                zipEntry.extra = null
                            }
                            Compression.DEFLATED -> {
                                zipEntry.method = ZipEntry.DEFLATED
                            }
                        }
                        zip.putNextEntry(zipEntry)
                        zip.write(entry.bytes)
                        zip.closeEntry()
                    }
                }
            }
        }
    }

    fun writeToFile(file: File) {
        file.parentFile?.mkdirs()
        file.outputStream().use { writeTo(it) }
    }

    private fun normalizeSegments(path: String, allowTrailingSlash: Boolean): List<String> {
        val normalized = path.replace('\\', '/').trimStart('/')
        if (normalized.isBlank()) {
            throw IllegalArgumentException("ZIP entry path must not be blank.")
        }
        if (!allowTrailingSlash && normalized.endsWith('/')) {
            throw IllegalArgumentException("ZIP file path must not end with '/': '$path'.")
        }
        val stripped = if (allowTrailingSlash) normalized.trimEnd('/') else normalized
        if (stripped.isEmpty()) {
            throw IllegalArgumentException("ZIP entry path must not be blank.")
        }
        val segments = stripped.split('/')
        for (segment in segments) {
            if (segment.isEmpty() || segment == "." || segment == "..") {
                throw IllegalArgumentException("Invalid ZIP entry path: '$path'.")
            }
        }
        return segments
    }

    private class NonClosingOutputStream(
        out: OutputStream,
    ) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
        }

        override fun close() {
            flush()
        }
    }
}
