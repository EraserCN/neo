package com.neo.browser.update

import com.google.gson.Gson
import com.neo.browser.download.DownloadSegment
import com.neo.browser.download.DownloadStatus
import com.neo.browser.download.DownloadTask
import com.neo.browser.download.ManagedDownload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

class OtaDownloadTest {
    @get:Rule val temp = TemporaryFolder()

    private val full = OtaDownload("1.2.3", "http://127.0.0.1/full.apk", 0, "", null)
    private val delta = OtaUpdateManager.DeltaPatchInfo(
        7, "1.2.2", "", "http://127.0.0.1/update.npatch", 123, "", ""
    )

    private fun task(plan: OtaDownload, kind: String = OtaUpdateManager.KIND_APP) = DownloadTask(
        url = plan.url,
        fileName = plan.apkName(kind),
        mimeType = "application/vnd.android.package-archive",
        totalBytes = plan.totalBytes,
        managed = plan.managed(kind)
    )

    private fun restore(task: DownloadTask): DownloadTask =
        Gson().fromJson(Gson().toJson(task), DownloadTask::class.java)

    @Test
    fun fallbackSurvivesRestartAndDropsAllPatchTransferState() {
        for (kind in listOf(OtaUpdateManager.KIND_APP, OtaUpdateManager.KIND_GECKO)) {
            val plan = full.copy(fullApkSize = 4096, fullApkSha256 = "full", patch = delta)
            val original = task(plan, kind).copy(
                downloadedBytes = 115, speedBytesPerSec = 25, etaSeconds = 1,
                status = DownloadStatus.RUNNING, errorMessage = "previous failure",
                segments = listOf(DownloadSegment(0, 0, 122, 115)), rangeValidator = "patch-etag"
            )
            val resumed = restore(original)
            assertEquals(plan, OtaDownload.from(resumed))
            val fallback = requireNotNull(OtaUpdateManager.fullFallback(resumed))
            assertEquals(original.id, fallback.id)
            assertEquals(original.createdAt, fallback.createdAt)
            assertEquals(original.fileName, fallback.fileName)
            assertEquals(plan.fullApkUrl, fallback.url)
            assertEquals(4096L, fallback.totalBytes)
            assertEquals(0L, fallback.downloadedBytes)
            assertEquals(0L, fallback.speedBytesPerSec)
            assertEquals(-1L, fallback.etaSeconds)
            assertEquals(DownloadStatus.QUEUED, fallback.status)
            assertNull(fallback.errorMessage)
            assertNull(fallback.rangeValidator)
            assertTrue(fallback.segments.isEmpty())
            assertEquals(plan.copy(patch = null), OtaDownload.from(restore(fallback)))
            assertNull(OtaUpdateManager.fullFallback(restore(fallback)))
        }
    }

    @Test
    fun fullOrUnrelatedDownloadNeverTriggersFallback() {
        assertNull(OtaUpdateManager.fullFallback(task(full)))
        assertNull(OtaUpdateManager.fullFallback(task(full).copy(managed = null)))
        val patch = task(full.copy(patch = delta))
        assertNull(OtaUpdateManager.fullFallback(patch.copy(url = full.url)))
        assertNull(OtaUpdateManager.fullFallback(patch.copy(managed = ManagedDownload("xpi", "{}"))))
        assertNull(OtaUpdateManager.fullFallback(patch.copy(managed = ManagedDownload(OtaUpdateManager.KIND_APP, "{"))))
    }

    @Test
    fun missingBaseCanFallBackToVerifiedFullApkWithoutAnotherTask() = runBlocking {
        val input = temp.newFile("complete.part").apply { writeText("complete package") }
        val plan = full.copy(
            fullApkSize = input.length(), fullApkSha256 = NeoPatchApplier.sha256Hex(input), patch = delta
        )
        val task = task(plan)
        val missingBase = runCatching { plan.prepareApk(temp.root, task, temp.newFile("patch.part"), null) }
        assertTrue(missingBase.exceptionOrNull() is IllegalArgumentException)
        val fallback = restore(requireNotNull(OtaUpdateManager.fullFallback(task)))
        val output = OtaDownload.from(fallback).prepareApk(temp.root, fallback, input, null)
        assertEquals(File(temp.root, "ota-updates/${task.id}/neo-v1.2.3.apk"), output)
        assertEquals("complete package", output.readText())
        assertNull(OtaUpdateManager.fullFallback(fallback))
    }

    @Test
    fun initialGeckoInstallsWithTheSameFileNameHaveSeparatePrivateOutputs() = runBlocking {
        val plan = full.copy(versionName = "")
        assertEquals(-1L, plan.totalBytes)
        val outputs = (1..2).map { n ->
            val task = task(plan, OtaUpdateManager.KIND_GECKO)
            val input = temp.newFile("$n.part").apply { writeText("plugin $n") }
            val output = plan.prepareApk(temp.root, task, input, null)
            assertEquals(File(temp.root, "ota-updates/${task.id}/neo-gecko-engine.apk"), output)
            output
        }
        assertEquals("plugin 1", outputs.first().readText())
        assertEquals("plugin 2", outputs.last().readText())
    }

    @Test
    fun rejectsEmptyTruncatedOrCorruptedFullApkBeforePublishing() {
        val input = temp.newFile("full.part")
        for (plan in listOf(full, full.copy(fullApkSize = 20), full.copy(fullApkSha256 = "bad"))) {
            val task = task(plan)
            if (plan != full) input.writeText("bad")
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { plan.prepareApk(temp.root, task, input, null) }
            }
            assertTrue(File(temp.root, "ota-updates/${task.id}").listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun reconstructsAndChecksEveryDeclaredDigestBeforePublishing() = runBlocking {
        val base = temp.newFile("base.apk").apply { writeText("old") }
        val target = temp.newFile("expected.apk").apply { writeText("new version") }
        val source = temp.newFile("delta.part")
        DataOutputStream(source.outputStream()).use { header ->
            header.writeBytes("NPATCH01")
            header.write(NeoPatchApplier.sha256Bytes(base))
            header.write(NeoPatchApplier.sha256Bytes(target))
            header.writeLong(target.length())
            DataOutputStream(GZIPOutputStream(header)).use { body ->
                body.writeByte(NeoPatchApplier.OP_EXTRA)
                body.writeInt(target.length().toInt())
                body.write(target.readBytes())
            }
        }
        val patch = delta.copy(
            patchSize = source.length(),
            patchSha256 = NeoPatchApplier.sha256Hex(source),
            baseSha256 = NeoPatchApplier.sha256Hex(base),
            targetSha256 = NeoPatchApplier.sha256Hex(target)
        )
        val plan = full.copy(
            fullApkSize = target.length(), fullApkSha256 = patch.targetSha256.uppercase(), patch = patch
        )
        val task = restore(task(plan))
        val output = OtaDownload.from(task).prepareApk(temp.root, task, source, base)
        assertEquals(File(temp.root, "ota-updates/${task.id}/neo-v1.2.3.apk"), output)
        assertArrayEquals(target.readBytes(), output.readBytes())
        for (invalid in listOf(
            plan.copy(patch = patch.copy(patchSha256 = "bad")),
            plan.copy(patch = patch.copy(baseSha256 = "bad")),
            plan.copy(patch = patch.copy(targetSha256 = "bad")),
            plan.copy(fullApkSha256 = "bad")
        )) {
            val failedTask = task(invalid)
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { invalid.prepareApk(temp.root, failedTask, source, base) }
            }
            assertFalse(File(temp.root, "ota-updates/${failedTask.id}").walk().any { it.isFile })
        }
    }
}
