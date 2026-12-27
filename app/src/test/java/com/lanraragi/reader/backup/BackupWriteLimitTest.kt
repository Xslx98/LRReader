package com.lanraragi.reader.backup

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupWriteLimitTest {
    @get:Rule val cache = TemporaryFolder()

    private val backup = LrrBackup(appVersion = "⭐\n\\\"")

    @Test
    fun limitUsesActualUtf8BytesBeforeOpeningTheDocument() {
        val bytes = ByteArrayOutputStream().also { BackupCodec.write(backup, it) }.toByteArray()
        val size = bytes.size.toLong()
        for (limit in listOf(size, size + 1)) {
            val saved = ByteArrayOutputStream()
            BackupCodec.export(backup, cache.root, limit) { saved }
            assertEquals(backup, BackupCodec.read(saved.toByteArray().inputStream(), limit))
        }
        var opened = false
        assertThrows(BackupFormatException::class.java) {
            BackupCodec.export(backup, cache.root, size - 1) {
                opened = true
                ByteArrayOutputStream()
            }
        }
        assertFalse(opened)
        assertEquals(0, cache.root.listFiles()!!.size)
    }

    @Test
    fun failedDocumentWritesAndCloseAreReportedAndStagingFileIsRemoved() {
        for (failOnClose in listOf(false, true)) {
            assertThrows(IOException::class.java) {
                BackupCodec.export(backup, cache.root) {
                    object : ByteArrayOutputStream() {
                        override fun write(b: ByteArray, off: Int, len: Int) {
                            if (!failOnClose) throw IOException("Full")
                            super.write(b, off, len)
                        }

                        override fun close() = throw IOException("Close failed")
                    }
                }
            }
            assertEquals(0, cache.root.listFiles()!!.size)
        }
    }
}
