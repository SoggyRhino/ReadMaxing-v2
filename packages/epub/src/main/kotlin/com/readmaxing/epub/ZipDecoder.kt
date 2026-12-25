package com.readmaxing.epub

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.collections.iterator

class ZipDecoder private constructor(
    private val source: Source,
    sha256Provider: () -> String,
) : Closeable {

    val sha256: String by lazy(sha256Provider)

    val paths: Set<String>
        get() = source.paths

    operator fun contains(path: String): Boolean = source.contains(path)

    fun openStream(path: String): InputStream? = source.openStream(path)

    fun findBytes(path: String): ByteArray? = source.findBytes(path)

    fun readText(path: String, charset: Charset? = null): String? {
        val bytes = findBytes(path) ?: return null
        return if (charset != null) bytes.toString(charset) else decodeBytes(bytes)
    }

    fun resolvePath(baseDir: String, relativePath: String): String {
        val stripped = relativePath
            .substringBefore('#')
            .substringBefore('?')
            .trim()
        val decoded = percentDecode(stripped).replace('\\', '/')
        val isRootRelative = decoded.startsWith('/')

        val combined = if (isRootRelative || baseDir.isBlank()) decoded else "$baseDir/$decoded"
        val stack = ArrayDeque<String>()
        for (part in combined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(part)
            }
        }
        return stack.joinToString("/")
    }

    fun parentDirectory(path: String): String {
        val normalized = path.replace('\\', '/').trimStart('/')
        return if ('/' in normalized) normalized.substringBeforeLast('/') else ""
    }

    override fun close() {
        source.close()
    }

    private sealed interface Source : Closeable {
        val paths: Set<String>
        fun contains(path: String): Boolean
        fun openStream(path: String): InputStream?
        fun findBytes(path: String): ByteArray?
    }

    private class ZipFileSource(
        private val zipFile: ZipFile,
        private val tempFileToDelete: File? = null,
    ) : Source {
        private val entryIndex: LinkedHashMap<String, ZipEntry> = linkedMapOf()
        private val lowerCaseIndex: HashMap<String, ZipEntry> = hashMapOf()

        init {
            val entries = zipFile.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.isDirectory) {
                    val normalized = normalizePath(entry.name)
                    entryIndex[normalized] = entry
                    lowerCaseIndex.putIfAbsent(normalized.lowercase(), entry)
                }
            }
        }

        override val paths: Set<String>
            get() = entryIndex.keys

        private fun resolveEntry(path: String): ZipEntry? {
            val normalized = normalizePath(path)
            return entryIndex[normalized] ?: lowerCaseIndex[normalized.lowercase()]
        }

        override fun contains(path: String): Boolean = resolveEntry(path) != null

        override fun openStream(path: String): InputStream? {
            val entry = resolveEntry(path) ?: return null
            return zipFile.getInputStream(entry)
        }

        override fun findBytes(path: String): ByteArray? = openStream(path)?.use { it.readBytes() }

        override fun close() {
            try {
                zipFile.close()
            } finally {
                tempFileToDelete?.delete()
            }
        }
    }

    private class InMemorySource(
        private val entries: Map<String, ByteArray>,
    ) : Source {
        private val lowerCaseIndex: HashMap<String, ByteArray> = hashMapOf()

        init {
            for ((path, bytes) in entries) {
                lowerCaseIndex.putIfAbsent(path.lowercase(), bytes)
            }
        }

        override val paths: Set<String>
            get() = entries.keys

        override fun contains(path: String): Boolean = findBytes(path) != null

        override fun openStream(path: String): InputStream? = findBytes(path)?.let(::ByteArrayInputStream)

        override fun findBytes(path: String): ByteArray? {
            val normalized = normalizePath(path)
            return entries[normalized] ?: lowerCaseIndex[normalized.lowercase()]
        }

        override fun close() = Unit
    }

    companion object {
        private const val IO_BUFFER_SIZE = 64 * 1024
        private const val HEADER_SNIFF_BYTES = 1024
        const val MAX_ENTRIES = 10_000
        const val MAX_ENTRY_BYTES = 64L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 256L * 1024 * 1024

        private val XML_ENCODING_REGEX = Regex(
            """<\?xml[^?]*encoding\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        private val META_TAG_REGEX = Regex(
            """<meta\b[^>]*>""",
            RegexOption.IGNORE_CASE,
        )
        private val META_CHARSET_ATTR_REGEX = Regex(
            """\scharset\s*=\s*["']?\s*([A-Za-z0-9._-]+)""",
            RegexOption.IGNORE_CASE,
        )
        private val META_HTTP_EQUIV_CONTENT_TYPE_REGEX = Regex(
            """\bhttp-equiv\s*=\s*["']?\s*content-type\b""",
            RegexOption.IGNORE_CASE,
        )
        private val META_CONTENT_CHARSET_REGEX = Regex(
            """\bcontent\s*=\s*["'][^"']*\bcharset\s*=\s*([A-Za-z0-9._-]+)""",
            RegexOption.IGNORE_CASE,
        )

        @JvmStatic
        fun fromFile(file: File): ZipDecoder {
            val zipFile = ZipFile(file)
            return ZipDecoder(
                source = ZipFileSource(zipFile),
                sha256Provider = { hashFile(file) },
            )
        }

        @JvmStatic
        @JvmOverloads
        fun fromStream(inputStream: InputStream, tempDir: File? = null): ZipDecoder {
            if (tempDir == null) {
                val rawBytes = inputStream.use { it.readBytes() }
                return fromBytes(rawBytes)
            }

            tempDir.mkdirs()
            val tempFile = File.createTempFile("readmaxing-epub-", ".zip", tempDir)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(IO_BUFFER_SIZE)
                inputStream.use { input ->
                    tempFile.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                        }
                    }
                }
                val hash = digest.digest().toHexString()
                val zipFile = ZipFile(tempFile)
                return ZipDecoder(
                    source = ZipFileSource(zipFile, tempFileToDelete = tempFile),
                    sha256Provider = { hash },
                )
            } catch (err: Throwable) {
                tempFile.delete()
                throw err
            }
        }

        @JvmStatic
        @JvmOverloads
        fun fromBytes(
            bytes: ByteArray,
            maxEntries: Int = MAX_ENTRIES,
            maxEntryBytes: Long = MAX_ENTRY_BYTES,
            maxTotalBytes: Long = MAX_TOTAL_BYTES,
        ): ZipDecoder {
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

            val entries = linkedMapOf<String, ByteArray>()
            var entryCount = 0
            var totalBytes = 0L
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    entryCount++
                    if (entryCount > maxEntries) {
                        throw IllegalArgumentException(
                            "ZIP archive exceeds maximum entry count ($maxEntries).",
                        )
                    }
                    if (!entry.isDirectory) {
                        val remaining = maxTotalBytes - totalBytes
                        val entryBytes = readBoundedBytes(zip, entry.name, maxEntryBytes, remaining)
                        totalBytes += entryBytes.size
                        entries[normalizePath(entry.name)] = entryBytes
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            return ZipDecoder(
                source = InMemorySource(entries),
                sha256Provider = { hash },
            )
        }

        private fun readBoundedBytes(
            input: InputStream,
            entryName: String,
            maxEntryBytes: Long,
            remainingTotalBytes: Long,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(IO_BUFFER_SIZE)
            var entryTotal = 0L
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                entryTotal += read
                if (entryTotal > maxEntryBytes) {
                    throw IllegalArgumentException(
                        "ZIP entry '$entryName' exceeds maximum decompressed size ($maxEntryBytes bytes).",
                    )
                }
                if (entryTotal > remainingTotalBytes) {
                    throw IllegalArgumentException(
                        "ZIP archive exceeds maximum total decompressed size.",
                    )
                }
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }

        private fun normalizePath(path: String): String =
            path.replace('\\', '/').trimStart('/')

        private fun hashFile(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(IO_BUFFER_SIZE)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHexString()
        }

        private fun decodeBytes(bytes: ByteArray): String {
            if (bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte()
            ) {
                return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            }
            if (bytes.size >= 2) {
                if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                    return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
                }
                if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                    return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
                }
            }

            val headerLength = minOf(bytes.size, HEADER_SNIFF_BYTES)
            val header = String(bytes, 0, headerLength, Charsets.ISO_8859_1)
            val declaredCharset = sniffCharset(header)

            return String(bytes, declaredCharset ?: Charsets.UTF_8)
        }

        private fun sniffCharset(header: String): Charset? {
            XML_ENCODING_REGEX.find(header)
                ?.groupValues
                ?.get(1)
                ?.let { name -> runCatching { Charset.forName(name) }.getOrNull() }
                ?.let { return it }

            for (metaMatch in META_TAG_REGEX.findAll(header)) {
                val tag = metaMatch.value
                val charsetName = META_CHARSET_ATTR_REGEX.find(tag)?.groupValues?.get(1)
                    ?: if (META_HTTP_EQUIV_CONTENT_TYPE_REGEX.containsMatchIn(tag)) {
                        META_CONTENT_CHARSET_REGEX.find(tag)?.groupValues?.get(1)
                    } else {
                        null
                    }
                if (charsetName != null) {
                    val charset = runCatching { Charset.forName(charsetName) }.getOrNull()
                    if (charset != null) return charset
                }
            }

            return null
        }

        private fun percentDecode(input: String): String {
            if ('%' !in input) return input
            val result = StringBuilder(input.length)
            val byteBuffer = ByteArrayOutputStream()
            var i = 0
            while (i < input.length) {
                val ch = input[i]
                if (ch == '%' && i + 2 < input.length) {
                    val hi = hexDigit(input[i + 1])
                    val lo = hexDigit(input[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        byteBuffer.reset()
                        while (i + 2 < input.length && input[i] == '%') {
                            val h = hexDigit(input[i + 1])
                            val l = hexDigit(input[i + 2])
                            if (h < 0 || l < 0) break
                            byteBuffer.write((h shl 4) or l)
                            i += 3
                        }
                        result.append(String(byteBuffer.toByteArray(), Charsets.UTF_8))
                        continue
                    }
                }
                result.append(ch)
                i += 1
            }
            return result.toString()
        }

        private fun hexDigit(ch: Char): Int = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> -1
        }
    }
}
