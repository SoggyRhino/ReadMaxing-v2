package com.readmaxing.epub

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipInputStream

class ZipArchive private constructor(
    private val entries: Map<String, ByteArray>,
    val sha256: String,
) {
    companion object {
        @JvmStatic
        fun fromStream(inputStream: InputStream): ZipArchive {
            val rawBytes = inputStream.use { it.readBytes() }
            return fromBytes(rawBytes)
        }

        @JvmStatic
        fun fromBytes(bytes: ByteArray): ZipArchive {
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

            return ZipArchive(entries = entries, sha256 = hash)
        }

        @JvmStatic
        fun fromFile(file: File): ZipArchive {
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

    fun readText(path: String, charset: Charset = Charsets.UTF_8): String? {
        return findBytes(path)?.toString(charset)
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
