package com.neo.browser.download

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class DownloadTransferTest {
    @get:Rule val tmp = TemporaryFolder()
    private val bytes = "0123456789abcdef".toByteArray()
    private val task = DownloadTask(
        url = "http://127.0.0.1/test", fileName = "test.bin", totalBytes = bytes.size.toLong(),
        supportsRange = true, threadCount = 4, status = DownloadStatus.RUNNING
    )

    // All requests are intercepted before any socket is opened.
    private fun transfer(block: (Request) -> Response) = DownloadTransfer(
        OkHttpClient.Builder().addInterceptor { block(it.request()) }.build()
    )

    private fun Request.response(data: ByteArray, range: String? = null, status: Int = if (range == null) 200 else 206) =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).code(status).message("test")
            .apply { range?.let { header("Content-Range", it) } }
            .body(data.toResponseBody()).build()

    @Test fun interruptedSegmentsResumeFromTheirOwnOffsets() {
        val file = tmp.newFile().apply { writeBytes("0123xxxx89axxxxx".toByteArray()) }
        val interrupted = task.copy(segments = listOf(
            DownloadSegment(0, 0, 3, 4), DownloadSegment(1, 4, 7, 0),
            DownloadSegment(2, 8, 11, 3), DownloadSegment(3, 12, 15, 0)
        ))
        val engine = transfer { request ->
            val range = request.header("Range")!!.removePrefix("bytes=")
            assertTrue(range in setOf("4-7", "11-11", "12-15"))
            val (first, last) = range.split('-').map { it.toInt() }
            request.response(bytes.copyOfRange(first, last + 1), "bytes $range/16")
        }
        val result = runBlocking(Dispatchers.IO) { engine.download(interrupted, file) { _, _ -> } }
        assertEquals(16L, result.downloadedBytes)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun rangeIgnoredRestartsExactlyOnceAndNeverWritesTheWholeBodyAtAnOffset() {
        val file = tmp.newFile()
        val full = AtomicInteger()
        val engine = transfer { request ->
            if (request.header("Range") == null) full.incrementAndGet()
            request.response(bytes)
        }
        val result = runBlocking(Dispatchers.IO) { engine.download(task, file) { _, _ -> } }
        assertEquals(1, full.get())
        assertEquals(1, result.threadCount)
        assertTrue(result.segments.isEmpty())
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun wrongBoundsOrLengthNeverComplete() {
        for (mode in listOf("start", "end", "total", "missing", "short", "long")) {
            val file = tmp.newFile()
            val engine = transfer { request ->
                val (first, last) = request.header("Range")!!.removePrefix("bytes=").split('-').map { it.toInt() }
                val range = when (mode) {
                    "start" -> "bytes ${first + 1}-$last/16"
                    "end" -> "bytes $first-${last - 1}/16"
                    "total" -> "bytes $first-$last/17"
                    "missing" -> null
                    else -> "bytes $first-$last/16"
                }
                request.response(ByteArray(when (mode) { "short" -> 3; "long" -> 5; else -> 4 }), range, 206)
            }
            assertThrows(mode, IOException::class.java) {
                runBlocking(Dispatchers.IO) { engine.download(task, file) { _, _ -> } }
            }
            assertEquals(16L, file.length())
        }
    }

    @Test fun privateTaskResumesOneStreamWithValidator() {
        val file = tmp.newFile().apply { writeBytes(bytes.copyOf(5)) }
        val privateTask = task.copy(managed = ManagedDownload("app", "plan"), rangeValidator = "\"revision\"")
        val engine = transfer { request ->
            assertEquals("bytes=5-", request.header("Range"))
            assertEquals("\"revision\"", request.header("If-Range"))
            request.response(bytes.copyOfRange(5, 16), "bytes 5-15/16")
        }
        val result = runBlocking(Dispatchers.IO) { engine.download(privateTask, file) { _, _ -> } }
        assertEquals(1, result.threadCount)
        assertEquals(privateTask.managed, result.managed)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun singleStreamChecksRangeAndHandlesIgnoredOrUnsatisfiableResume() {
        for (status in listOf(200, 206, 416)) {
            val file = tmp.newFile().apply { writeBytes("old".toByteArray()) }
            val engine = transfer { request ->
                if (request.header("Range") == null) request.response(bytes)
                else when (status) {
                    206 -> request.response(bytes.copyOfRange(4, 16), "bytes 4-15/16")
                    416 -> request.response(byteArrayOf(), status = 416)
                    else -> request.response(bytes)
                }
            }
            val run = { runBlocking(Dispatchers.IO) { engine.download(task.copy(threadCount = 1), file) { _, _ -> } } }
            if (status == 206) {
                assertThrows(IOException::class.java) { run() }
                assertEquals("old", file.readText())
            } else {
                run()
                assertArrayEquals(bytes, file.readBytes())
            }
        }
    }

    @Test fun singleStreamRejectsShortResponse() {
        val file = tmp.newFile()
        val engine = transfer { it.response(bytes.copyOf(8)) }
        assertThrows(IOException::class.java) {
            runBlocking(Dispatchers.IO) { engine.download(task.copy(threadCount = 1), file) { _, _ -> } }
        }
    }

    @Test fun changedEngineUrlReplacesOldLengthAfter200Or416() {
        for (status in listOf(200, 416)) {
            val file = tmp.newFile().apply { writeBytes("old".toByteArray()) }
            val prior = task.copy(
                totalBytes = 27, downloadedBytes = 3, rangeValidator = "\"old\"",
                managed = ManagedDownload("engine", "initial-install")
            )
            val engine = transfer { request ->
                if (request.header("Range") != null && status == 416) {
                    request.response(byteArrayOf(), status = 416)
                } else request.response(bytes).newBuilder().header("ETag", "\"new\"").build()
            }
            val result = runBlocking(Dispatchers.IO) { engine.download(prior, file) { _, _ -> } }
            assertEquals(16L, result.totalBytes)
            assertEquals("\"new\"", result.rangeValidator)
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    @Test fun committingExtensionHasNoPauseActionAndIsNotPersistedAsInstalling() {
        val committing = task.copy(managed = ManagedDownload("xpi", "gecko"), installingExtension = true)
        assertTrue(task.canPause)
        assertFalse(committing.canPause)
        val restored = downloadJson.fromJson(downloadJson.toJson(committing), DownloadTask::class.java)
            .onProcessRestart()
        assertFalse(restored.installingExtension)
        assertEquals(DownloadStatus.PAUSED, restored.status)
    }

    @Test fun oldRecordsArePausedAndCompletedRecordsLoseCookies() {
        val old = """{"id":"old-id","url":"http://127.0.0.1/test","fileName":"file.txt",
            "status":"RUNNING","cookies":"example=1","downloadedBytes":42}"""
        val restored = downloadJson.fromJson(old, DownloadTask::class.java).onProcessRestart()
        assertEquals("old-id", restored.id)
        assertEquals(42L, restored.downloadedBytes)
        assertTrue(restored.segments.isEmpty())
        assertNull(restored.managed)
        assertFalse(restored.isLocalFile)
        assertEquals(DownloadStatus.PAUSED, restored.status)
        assertEquals("example=1", restored.cookies)
        assertNull(restored.copy(status = DownloadStatus.COMPLETED).onProcessRestart().cookies)
    }

    @Test fun localFileSurvivesRestartAndPublicationRetryWithoutHttp() {
        val cache = tmp.newFolder("cache")
        val parts = tmp.newFolder("downloading")
        val source = cache.resolve("singlefile.tmp").apply { writeBytes(bytes) }
        val queued = DownloadSources(parts, cache).adopt(source, "saved.html", "text/html")
        assertTrue(queued.isLocalFile)
        assertEquals("", queued.url)
        assertFalse(source.exists())
        assertEquals(DownloadCategory.DOCUMENT, queued.category)
        val restored = downloadJson.fromJson(downloadJson.toJson(queued), DownloadTask::class.java)
            .onProcessRestart()
        assertEquals(DownloadStatus.PAUSED, restored.status)
        val file = DownloadSources(parts, cache).fileFor(restored)
        val engine = transfer { error("a local save must never make an HTTP request") }
        for (status in listOf(DownloadStatus.PAUSED, DownloadStatus.FAILED)) {
            val ready = runBlocking(Dispatchers.IO) {
                engine.download(restored.copy(status = status), file) { _, _ -> }
            }
            assertEquals(16L, ready.downloadedBytes)
            assertArrayEquals(bytes, file.readBytes())
        }
        assertTrue(file.delete())
        assertThrows(IllegalStateException::class.java) {
            runBlocking(Dispatchers.IO) { engine.download(restored, file) { _, _ -> } }
        }
        assertThrows(IllegalArgumentException::class.java) {
            downloadRequest("blob:null/123", null, null, null)
        }
    }

    @Test fun cacheFallbackIsOwnedByTheTaskAndRejectsTruncation() {
        val cache = tmp.newFolder("cache")
        val store = DownloadSources(tmp.root.resolve("missing-folder"), cache)
        val source = cache.resolve("input.tmp").apply { writeBytes(bytes) }
        val queued = store.adopt(source, "page.html", "text/html")
        assertFalse(source.exists())
        val owned = store.fileFor(queued)
        assertEquals(cache, owned.parentFile)
        assertArrayEquals(bytes, owned.readBytes())
        owned.writeText("short")
        val engine = transfer { error("a truncated local file must not be fetched") }
        assertThrows(IllegalStateException::class.java) {
            runBlocking(Dispatchers.IO) { engine.download(queued, owned) { _, _ -> } }
        }
        assertTrue(store.fileFor(queued).delete())
        assertFalse(owned.exists())
    }

    @Test fun cancellingBlockedStreamClosesCallAndRestartResumesPersistedPrivateTask() = runBlocking(Dispatchers.IO) {
        val file = tmp.newFile()
        val started = CompletableDeferred<Unit>()
        val interrupted = CompletableDeferred<Boolean>()
        val persisted = AtomicReference<String>()
        val managed = task.copy(managed = ManagedDownload("app", "plan"), totalBytes = -1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val source = object : Source {
                var sent = false
                override fun timeout() = Timeout.NONE
                override fun close() = Unit
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (!sent) {
                        sent = true
                        sink.write(bytes, 0, 5)
                        return 5
                    }
                    started.complete(Unit)
                    val deadline = System.nanoTime() + 2_000_000_000
                    while (!chain.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
                    interrupted.complete(chain.call().isCanceled())
                    throw IOException("interrupted")
                }
            }
            chain.request().response(bytes).newBuilder()
                .header("ETag", "\"v1\"")
                .body(source.buffer().asResponseBody(contentLength = 16))
                .build()
        }.build()
        val job = launch {
            DownloadTransfer(client).download(managed, file) { progress, persist ->
                if (persist) persisted.set(downloadJson.toJson(progress))
            }
        }
        withTimeout(5000) {
            started.await()
            job.cancelAndJoin()
            assertTrue(interrupted.await())
        }
        val restored = downloadJson.fromJson(persisted.get(), DownloadTask::class.java).onProcessRestart()
        assertEquals(managed.managed, restored.managed)
        assertEquals(DownloadStatus.PAUSED, restored.status)
        assertEquals(5L, restored.downloadedBytes)
        assertEquals(16L, restored.totalBytes)
        val engine = transfer { request ->
            assertEquals("bytes=5-", request.header("Range"))
            assertEquals("\"v1\"", request.header("If-Range"))
            request.response(bytes.copyOfRange(5, 16), "bytes 5-15/16")
        }
        engine.download(restored.copy(status = DownloadStatus.RUNNING), file) { _, _ -> }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun quickResumeWaitsForOldWriterAndDoesNotBlockOtherTasks() = runBlocking(Dispatchers.IO) {
        withTimeout(5000) {
            val workers = DownloadWorkers(this)
            val started = CompletableDeferred<Unit>()
            val close = CompletableDeferred<Unit>()
            val resumed = CompletableDeferred<Unit>()
            val other = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            workers.start("one") {
                started.complete(Unit)
                try { awaitCancellation() } finally { withContext(NonCancellable) { close.await() } }
            }
            started.await()
            workers.cancel("one")
            workers.start("one") { error("cancelled before acquiring file") }
            workers.cancel("one")
            workers.start("one") {
                resumed.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
            workers.start("two") { other.complete(Unit) }
            other.await()
            assertFalse(resumed.isCompleted)
            close.complete(Unit)
            resumed.await()
            workers.cancel("one")
            stopped.await()
        }
    }
}
