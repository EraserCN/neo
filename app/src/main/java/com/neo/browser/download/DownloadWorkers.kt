package com.neo.browser.download

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Keep one file writer per task, even when a cancelled job is still closing the socket. */
internal class DownloadWorkers(private val scope: CoroutineScope) {
    private class Slot {
        val mutex = Mutex()
        var latest: Job? = null
        var pending = 0
    }

    private val slots = mutableMapOf<String, Slot>()

    @Synchronized
    fun start(id: String, block: suspend () -> Unit) {
        val slot = slots.getOrPut(id) { Slot() }
        if (slot.latest?.isActive == true) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            slot.mutex.withLock {
                ensureActive()
                block()
            }
        }
        slot.latest = job
        slot.pending++
        job.invokeOnCompletion {
            synchronized(this) {
                if (--slot.pending == 0) slots.remove(id)
            }
        }
        job.start()
    }

    @Synchronized
    fun cancel(id: String) {
        slots[id]?.latest?.cancel()
    }
}
