package com.neo.browser.update

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Pure-Kotlin streaming binary delta patch applier for NPATCH01 OTA patches.
 * Verifies both base APK SHA-256 before patching and reconstructed target APK SHA-256 after.
 */
object NeoPatchApplier {

    private val MAGIC = "NPATCH01".toByteArray(Charsets.US_ASCII)
    const val OP_COPY: Int = 0x01
    const val OP_DIFF: Int = 0x02
    const val OP_EXTRA: Int = 0x03

    fun sha256Bytes(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest()
    }

    fun sha256Hex(file: File): String = sha256Bytes(file).toHex()

    fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    fun applyPatch(
        baseApk: File,
        patchFile: File,
        outputApk: File,
        onProgress: (percent: Int) -> Unit = {}
    ): Result<Unit> {
        return runCatching {
            require(baseApk.exists() && baseApk.canRead()) { "无法读取当前安装包" }
            require(patchFile.exists() && patchFile.canRead()) { "增量补丁文件不存在" }

            outputApk.parentFile?.mkdirs()
            if (outputApk.exists()) outputApk.delete()

            val actualBaseSha = sha256Bytes(baseApk)

            BufferedInputStream(FileInputStream(patchFile), 64 * 1024).use { rawIn ->
                val headerIn = DataInputStream(rawIn)
                val magic = ByteArray(MAGIC.size)
                headerIn.readFully(magic)
                require(magic.contentEquals(MAGIC)) { "无效的增量补丁格式" }

                val expectedBaseSha = ByteArray(32)
                headerIn.readFully(expectedBaseSha)
                require(expectedBaseSha.contentEquals(actualBaseSha)) {
                    "当前安装包校验不一致，需回退完整安装包"
                }

                val expectedTargetSha = ByteArray(32)
                headerIn.readFully(expectedTargetSha)
                val targetSize = headerIn.readLong()
                require(targetSize > 0L) { "补丁目标长度无效" }

                val outDigest = MessageDigest.getInstance("SHA-256")
                val copyBuf = ByteArray(64 * 1024)
                var written = 0L
                var lastPct = -1

                RandomAccessFile(baseApk, "r").use { baseRaf ->
                    BufferedOutputStream(FileOutputStream(outputApk), 64 * 1024).use { out ->
                        DataInputStream(BufferedInputStream(GZIPInputStream(rawIn, 32 * 1024), 32 * 1024)).use { patchIn ->
                            while (written < targetSize) {
                                val op = try {
                                    patchIn.readUnsignedByte()
                                } catch (e: EOFException) {
                                    throw IllegalStateException("补丁数据不完整", e)
                                }
                                when (op) {
                                    OP_COPY -> {
                                        val offset = patchIn.readLong()
                                        val length = patchIn.readInt()
                                        require(offset >= 0 && length > 0 && written + length <= targetSize) {
                                            "无效的 COPY 指令范围"
                                        }
                                        baseRaf.seek(offset)
                                        var remaining = length
                                        while (remaining > 0) {
                                            val chunk = minOf(remaining, copyBuf.size)
                                            baseRaf.readFully(copyBuf, 0, chunk)
                                            out.write(copyBuf, 0, chunk)
                                            outDigest.update(copyBuf, 0, chunk)
                                            remaining -= chunk
                                            written += chunk
                                        }
                                    }
                                    OP_DIFF -> {
                                        val offset = patchIn.readLong()
                                        val length = patchIn.readInt()
                                        require(offset >= 0 && length > 0 && written + length <= targetSize) {
                                            "无效的 DIFF 指令范围"
                                        }
                                        baseRaf.seek(offset)
                                        val oldChunk = ByteArray(minOf(length, copyBuf.size))
                                        val diffChunk = ByteArray(minOf(length, copyBuf.size))
                                        var remaining = length
                                        while (remaining > 0) {
                                            val chunk = minOf(remaining, copyBuf.size)
                                            baseRaf.readFully(oldChunk, 0, chunk)
                                            patchIn.readFully(diffChunk, 0, chunk)
                                            for (i in 0 until chunk) {
                                                copyBuf[i] = ((oldChunk[i].toInt() + diffChunk[i].toInt()) and 0xFF).toByte()
                                            }
                                            out.write(copyBuf, 0, chunk)
                                            outDigest.update(copyBuf, 0, chunk)
                                            remaining -= chunk
                                            written += chunk
                                        }
                                    }
                                    OP_EXTRA -> {
                                        val length = patchIn.readInt()
                                        require(length > 0 && written + length <= targetSize) {
                                            "无效的 EXTRA 指令范围"
                                        }
                                        var remaining = length
                                        while (remaining > 0) {
                                            val chunk = minOf(remaining, copyBuf.size)
                                            patchIn.readFully(copyBuf, 0, chunk)
                                            out.write(copyBuf, 0, chunk)
                                            outDigest.update(copyBuf, 0, chunk)
                                            remaining -= chunk
                                            written += chunk
                                        }
                                    }
                                    else -> throw IllegalStateException("未知补丁指令: $op")
                                }

                                val pct = ((written * 100L) / targetSize).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        out.flush()
                    }
                }

                require(written == targetSize) { "合成文件大小不一致 ($written != $targetSize)" }
                val actualTargetSha = outDigest.digest()
                require(actualTargetSha.contentEquals(expectedTargetSha)) {
                    "合成安装包 SHA-256 校验失败"
                }
            }
        }.onFailure {
            if (outputApk.exists()) outputApk.delete()
        }
    }
}
