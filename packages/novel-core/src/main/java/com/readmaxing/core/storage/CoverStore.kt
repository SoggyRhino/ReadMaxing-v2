package com.readmaxing.core.storage

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

class CoverStore(
    private val coversDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun saveCoverBytes(
        novelId: String,
        bytes: ByteArray,
        mediaType: String?,
    ): String = withContext(ioDispatcher) {
        coversDir.mkdirs()
        deleteExistingForNovel(novelId)
        val ext = extensionForMediaType(mediaType)
        val file = File(coversDir, "${sanitizeFileStem(novelId)}.$ext")
        file.writeBytes(bytes)
        file.absolutePath
    }

    suspend fun saveCoverStream(
        novelId: String,
        inputStream: InputStream,
        mediaType: String?,
    ): String = withContext(ioDispatcher) {
        coversDir.mkdirs()
        deleteExistingForNovel(novelId)
        val ext = extensionForMediaType(mediaType)
        val file = File(coversDir, "${sanitizeFileStem(novelId)}.$ext")
        inputStream.use { input ->
            file.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        file.absolutePath
    }

    suspend fun deleteCover(novelId: String) = withContext(ioDispatcher) {
        deleteExistingForNovel(novelId)
    }

    suspend fun clearAll() = withContext(ioDispatcher) {
        coversDir.listFiles()?.forEach { it.delete() }
    }

    suspend fun storageStats(): Pair<Long, Int> = withContext(ioDispatcher) {
        if (!coversDir.exists()) return@withContext 0L to 0
        var totalBytes = 0L
        var fileCount = 0
        coversDir.walkTopDown().forEach { file ->
            if (file.isFile) {
                totalBytes += file.length()
                fileCount++
            }
        }
        totalBytes to fileCount
    }

    fun inferMediaType(filePath: String): String {
        val ext = filePath.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
    }

    private fun deleteExistingForNovel(novelId: String) {
        val prefix = "${sanitizeFileStem(novelId)}."
        coversDir.listFiles()?.forEach { file ->
            if (file.name.startsWith(prefix)) {
                file.delete()
            }
        }
    }

    private fun sanitizeFileStem(novelId: String): String {
        val sanitized = novelId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        require(sanitized.isNotEmpty() && sanitized != "." && sanitized != "..") {
            "Invalid novel ID for cover filename: $novelId"
        }
        return sanitized
    }

    private fun extensionForMediaType(mediaType: String?): String {
        return when (mediaType?.substringBefore(';')?.trim()?.lowercase()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "jpg"
        }
    }
}
