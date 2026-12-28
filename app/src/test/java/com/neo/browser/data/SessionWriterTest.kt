package com.neo.browser.data

import com.neo.browser.data.TabSessionStore.Session
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionWriterTest {
    private val queue = ArrayDeque<Runnable>()
    private val executor = Executor { queue.addLast(it) }
    private val writes = mutableListOf<Session>()
    private val writer = SessionWriter(executor) { writes.add(it) }
    private val last = Session((1..33).map { "http://localhost/$it" }, 32)
    private val previous = last.copy(active = 31)

    private fun drain() {
        while (queue.isNotEmpty()) queue.removeFirst().run()
    }

    @Test fun onlyTheLatestSnapshotIsWrittenDuringABurst() {
        writer.save(last, flush = false)
        writer.save(previous, flush = false)
        drain()
        writer.save(previous, flush = true)
        assertEquals(listOf(previous), writes)
    }

    @Test fun lifecycleFlushWinsOverPendingWork() {
        writer.save(last, flush = false)
        writer.save(previous, flush = true)
        assertEquals(listOf(previous), writes)
        drain()
        assertEquals(listOf(previous), writes)
    }

    @Test fun explicitCloseAllCannotBeUndoneByAQueuedSave() {
        writer.save(last, flush = true)
        writer.save(previous, flush = false)
        writer.save(Session(), flush = true)
        drain()
        assertEquals(listOf(last, Session()), writes)
    }

    @Test fun failedWritesAreRetried() {
        var attempts = 0
        val flaky = SessionWriter(executor) { ++attempts > 1 }
        flaky.save(last, flush = false)
        drain()
        flaky.save(last, flush = true)
        assertEquals(2, attempts)
    }
}
