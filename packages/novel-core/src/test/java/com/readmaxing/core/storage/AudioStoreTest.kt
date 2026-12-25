package com.readmaxing.core.storage

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Path

class AudioStoreTest {

    @Test
    fun `saves audio with allowlisted formats and cleans up on delete`(@TempDir tempDir: Path) = runTest {
        val store = AudioStore(tempDir.toFile())
        val payload = byteArrayOf(1, 2, 3, 4)

        val saved = store.saveAudioStream(
            instanceKey = "novel-1::pipe-1",
            chapterNumber = 5,
            audioFormat = " MP3 ",
            inputStream = ByteArrayInputStream(payload),
        )

        assertTrue(saved.isFile)
        assertEquals("ch_5.mp3", saved.name)
        assertArrayEquals(payload, saved.readBytes())

        store.deleteInstanceAudio("novel-1::pipe-1")
        assertEquals(0L to 0, store.storageStats())
    }

    @Test
    fun `rejects non-allowlisted audioFormat extensions and path traversal`(@TempDir tempDir: Path) = runTest {
        val store = AudioStore(tempDir.toFile())

        for (badFormat in listOf("../../evil", "opus/../../x", "exe", "mp3;rm", "../wav")) {
            assertThrows(IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking {
                    store.saveAudioStream(
                        instanceKey = "novel-1::raw",
                        chapterNumber = 1,
                        audioFormat = badFormat,
                        inputStream = ByteArrayInputStream(byteArrayOf(9)),
                    )
                }
            }
        }
    }
}
