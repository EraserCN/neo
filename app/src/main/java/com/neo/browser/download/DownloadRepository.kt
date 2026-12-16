package com.neo.browser.download

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class DownloadRepository(context: Context) {

    private val dbFile = File(context.filesDir, "downloads_db.json")
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val lock = Any()

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    init {
        load()
    }

    private fun load() {
        synchronized(lock) {
            if (!dbFile.exists()) {
                _tasks.value = emptyList()
                return
            }
            val loaded: List<DownloadTask> = try {
                gson.fromJson(
                    dbFile.readText(Charsets.UTF_8),
                    object : TypeToken<List<DownloadTask>>() {}.type
                ) ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
            // Any task left RUNNING/QUEUED from a previous process is reset to PAUSED cleanly
            val normalized = loaded.map { task ->
                if (task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED) {
                    task.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L)
                } else {
                    task
                }
            }
            _tasks.value = normalized
            saveLocked()
        }
    }

    fun getTask(id: String): DownloadTask? = _tasks.value.firstOrNull { it.id == id }

    fun addOrUpdate(task: DownloadTask, persist: Boolean = true) {
        synchronized(lock) {
            val current = _tasks.value.toMutableList()
            val idx = current.indexOfFirst { it.id == task.id }
            if (idx >= 0) {
                current[idx] = task
            } else {
                current.add(0, task)
            }
            _tasks.value = current
            if (persist) saveLocked()
        }
    }

    fun updateTask(id: String, persist: Boolean = true, transform: (DownloadTask) -> DownloadTask): DownloadTask? {
        synchronized(lock) {
            val current = _tasks.value.toMutableList()
            val idx = current.indexOfFirst { it.id == id }
            if (idx < 0) return null
            val updated = transform(current[idx])
            current[idx] = updated
            _tasks.value = current
            if (persist) saveLocked()
            return updated
        }
    }

    fun removeTask(id: String) {
        synchronized(lock) {
            _tasks.value = _tasks.value.filterNot { it.id == id }
            saveLocked()
        }
    }

    fun clearCompleted() {
        synchronized(lock) {
            _tasks.value = _tasks.value.filterNot { it.status == DownloadStatus.COMPLETED }
            saveLocked()
        }
    }

    fun persistNow() {
        synchronized(lock) {
            saveLocked()
        }
    }

    private fun saveLocked() {
        val tmp = File(dbFile.parentFile, "${dbFile.name}.tmp")
        tmp.writeText(gson.toJson(_tasks.value), Charsets.UTF_8)
        tmp.renameTo(dbFile)
    }
}
