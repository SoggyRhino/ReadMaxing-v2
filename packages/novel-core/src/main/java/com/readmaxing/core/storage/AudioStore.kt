package com.readmaxing.core.storage

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

class AudioStore(
    private val audioRootDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun saveAudioStream(
        instanceKey: String,
        chapterNumber: Int,
        audioFormat: String,
        inputStream: InputStream,
    ): File = withContext(ioDispatcher) {
        val dir = File(audioRootDir, sanitizeSegment(instanceKey))
        dir.mkdirs()
        val ext = audioFormat.trim().lowercase().ifEmpty { "opus" }
        require(ext in ALLOWED_FORMATS) { "Unsupported audio format: $audioFormat" }
        val target = File(dir, "ch_${chapterNumber}.$ext")
        val temp = File(dir, "ch_${chapterNumber}.$ext.tmp")
        val canonicalDir = dir.canonicalPath + File.separator
        require(target.canonicalPath.startsWith(canonicalDir)) { "Invalid audio target path" }
        require(temp.canonicalPath.startsWith(canonicalDir)) { "Invalid audio temp path" }
        inputStream.use { input ->
            temp.outputStream().buffered().use { output ->
                input.copyTo(output)
            }
        }
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
        target
    }

    suspend fun deleteInstanceAudio(instanceKey: String) = withContext(ioDispatcher) {
        File(audioRootDir, sanitizeSegment(instanceKey)).deleteRecursively()
    }

    suspend fun clearAll() = withContext(ioDispatcher) {
        audioRootDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    suspend fun storageStats(): Pair<Long, Int> = withContext(ioDispatcher) {
        if (!audioRootDir.exists()) return@withContext 0L to 0
        var totalBytes = 0L
        var fileCount = 0
        audioRootDir.walkTopDown().forEach { file ->
            if (file.isFile) {
                totalBytes += file.length()
                fileCount++
            }
        }
        totalBytes to fileCount
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9._-]"), "_")

    companion object {
        val ALLOWED_FORMATS: Set<String> = setOf("opus", "mp3", "wav", "aac", "m4a", "ogg", "flac")
    }
}
