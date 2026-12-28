package com.neo.browser.download

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException

class StreamDownloadTest {
    @get:Rule val cache = TemporaryFolder()

    @Test fun unknownLengthPreservesBinaryAndClosesStream() {
        val data = ByteArray(140000) { it.toByte() }
        var closed = false
        val body = object : ByteArrayInputStream(data) {
            override fun close() { closed = true }
        }
        val file = stageStreamDownload(cache.root, body, -1)
        assertTrue(closed)
        assertArrayEquals(data, file.readBytes())
    }

    @Test fun shortResponseIsNotPublished() {
        assertThrows(IllegalStateException::class.java) {
            stageStreamDownload(cache.root, "article".byteInputStream(), 80)
        }
        assertTrue(cache.root.listFiles()!!.isEmpty())
    }

    @Test fun interruptedReadRemovesPartialFile() {
        var closed = false
        val broken = object : ByteArrayInputStream(byteArrayOf(1)) {
            override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                if (available() == 0) throw IOException("stream closed")
                return super.read(buffer, off, len)
            }
            override fun close() { closed = true }
        }
        assertThrows(IOException::class.java) { stageStreamDownload(cache.root, broken, -1) }
        assertTrue(closed)
        assertTrue(cache.root.listFiles()!!.isEmpty())
    }
}
