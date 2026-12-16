package com.readmaxing.epub.zip

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class ZipDecoder private constructor(
    private val entries: Map<String, ByteArray>,
    val sha256: String,
) {
    companion object {
        @JvmStatic
        fun fromStream(inputStream: InputStream): ZipDecoder {
            val rawBytes = inputStream.use { it.readBytes() }
            return fromBytes(rawBytes)
        }

        @JvmStatic
        fun fromBytes(bytes: ByteArray): ZipDecoder {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val hash = digest.joinToString("") { "%02x".format(it) }

            val entries = linkedMapOf<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val normalized = entry.name.replace('\\', '/').trimStart('/')
                        entries[normalized] = zip.readBytes()
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }

            return ZipDecoder(entries = entries, sha256 = hash)
        }

        private val XML_ENCODING_REGEX = Regex(
            """<\?xml[^?]*encoding\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )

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

            val headerLength = minOf(bytes.size, 256)
            val header = String(bytes, 0, headerLength, Charsets.ISO_8859_1)
            val declaredCharset = XML_ENCODING_REGEX.find(header)
                ?.groupValues
                ?.get(1)
                ?.let { name -> runCatching { Charset.forName(name) }.getOrNull() }

            return String(bytes, declaredCharset ?: Charsets.UTF_8)
        }

        @JvmStatic
        fun fromFile(file: File): ZipDecoder {
            return fromStream(file.inputStream())
        }
    }

    val paths: Set<String>
        get() = entries.keys

    operator fun contains(path: String): Boolean = findBytes(path) != null

    fun findBytes(path: String): ByteArray? {
        val normalized = path.replace('\\', '/').trimStart('/')
        return entries[normalized]
            ?: entries.entries.firstOrNull { it.key.equals(normalized, ignoreCase = true) }?.value
    }

    fun readText(path: String, charset: Charset? = null): String? {
        val bytes = findBytes(path) ?: return null
        return if (charset != null) bytes.toString(charset) else decodeBytes(bytes)
    }

    fun resolvePath(baseDir: String, relativePath: String): String {
        val withoutFragment = relativePath.substringBefore('#').trim()
        val decoded = runCatching {
            URLDecoder.decode(withoutFragment.replace("+", "%2B"), Charsets.UTF_8.name())
        }
            .getOrDefault(withoutFragment)
            .replace('\\', '/')

        val combined = if (baseDir.isBlank()) decoded else "$baseDir/$decoded"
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
}
