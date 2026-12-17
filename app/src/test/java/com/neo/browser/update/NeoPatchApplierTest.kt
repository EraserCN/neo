package com.neo.browser.update

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

class NeoPatchApplierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun applyPatch_reconstructsTargetAndVerifiesSha256() {
        val baseBytes = ByteArray(16 * 1024) { idx -> (idx % 251).toByte() }
        val targetBytes = baseBytes.copyOf()
        // Modify a section and append extra bytes
        for (i in 2048 until 2500) {
            targetBytes[i] = ((i * 7) % 256).toByte()
        }
        val extendedTarget = targetBytes + "NEO_OTA_EXTRA_BLOCK".toByteArray()

        val baseFile = tempFolder.newFile("base.apk").apply { writeBytes(baseBytes) }
        val expectedFile = tempFolder.newFile("expected.apk").apply { writeBytes(extendedTarget) }
        val outFile = File(tempFolder.root, "patched.apk")
        val patchFile = tempFolder.newFile("delta.npatch")

        val payload = ByteArrayOutputStream().apply {
            DataOutputStream(GZIPOutputStream(this)).use { dos ->
                // Copy [0 .. 2048)
                dos.writeByte(NeoPatchApplier.OP_COPY)
                dos.writeLong(0L)
                dos.writeInt(2048)
                // Extra [2048 .. 2500)
                dos.writeByte(NeoPatchApplier.OP_EXTRA)
                dos.writeInt(452)
                dos.write(extendedTarget, 2048, 452)
                // Copy [2500 .. 16384)
                dos.writeByte(NeoPatchApplier.OP_COPY)
                dos.writeLong(2500L)
                dos.writeInt(baseBytes.size - 2500)
                // Extra suffix
                val suffixLen = extendedTarget.size - baseBytes.size
                dos.writeByte(NeoPatchApplier.OP_EXTRA)
                dos.writeInt(suffixLen)
                dos.write(extendedTarget, baseBytes.size, suffixLen)
            }
        }.toByteArray()

        ByteArrayOutputStream().use { headerOut ->
            DataOutputStream(headerOut).use { h ->
                h.write("NPATCH01".toByteArray(Charsets.US_ASCII))
                h.write(NeoPatchApplier.sha256Bytes(baseFile))
                h.write(NeoPatchApplier.sha256Bytes(expectedFile))
                h.writeLong(extendedTarget.size.toLong())
                h.write(payload)
            }
            patchFile.writeBytes(headerOut.toByteArray())
        }

        val result = NeoPatchApplier.applyPatch(baseFile, patchFile, outFile)
        assertTrue(result.isSuccess)
        assertArrayEquals(extendedTarget, outFile.readBytes())
    }
}
