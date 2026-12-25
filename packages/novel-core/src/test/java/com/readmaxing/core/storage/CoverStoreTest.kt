package com.readmaxing.core.storage

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class CoverStoreTest {

    @Test
    fun `saves and deletes cover bytes safely`(@TempDir tempDir: Path) = runTest {
        val store = CoverStore(tempDir.toFile())
        val path = store.saveCoverBytes("novel-42", byteArrayOf(10, 20, 30), "image/png")
        val saved = File(path)

        assertTrue(saved.isFile)
        assertArrayEquals(byteArrayOf(10, 20, 30), saved.readBytes())

        store.deleteCover("novel-42")
        assertTrue(!saved.exists())
    }

    @Test
    fun `rejects dot and dot-dot novel IDs`() {
        val tempDir = kotlin.io.path.createTempDirectory("cover-store-test").toFile()
        try {
            val store = CoverStore(tempDir)
            for (badId in listOf(".", "..", "")) {
                assertThrows(IllegalArgumentException::class.java) {
                    kotlinx.coroutines.runBlocking {
                        store.saveCoverBytes(badId, byteArrayOf(1), "image/jpeg")
                    }
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
