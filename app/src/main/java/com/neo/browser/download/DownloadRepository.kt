package com.neo.browser.download

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.InstanceCreator
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

// Gson normally bypasses Kotlin constructors for classes with mandatory parameters.
// Supply defaults for older records that predate fields such as segments and managed.
internal val downloadJson: Gson = GsonBuilder()
    .registerTypeAdapter(DownloadTask::class.java, InstanceCreator { DownloadTask(url = "", fileName = "") })
    .create()

class DownloadRepository(private val context: Context) {

    private val dbFile = AtomicFile(File(context.filesDir, "downloads_db.json"))
    private val lock = Any()

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    init {
        load()
    }

    private fun load() {
        synchronized(lock) {
            val loaded: List<DownloadTask> = try {
                dbFile.openRead().bufferedReader().use { reader ->
                    downloadJson.fromJson<List<DownloadTask>>(
                        reader, object : TypeToken<List<DownloadTask>>() {}.type
                    ) ?: emptyList()
                }
            } catch (_: Exception) {
                return
            }
            val normalized = loaded.map { it.onProcessRestart() }
            _tasks.value = normalized
            if (normalized != loaded) saveLocked()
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

    /** Batch controls should publish one snapshot and perform at most one synchronous disk commit. */
    internal fun updateTasks(ids: Set<String>, transform: (DownloadTask) -> DownloadTask): List<DownloadTask> {
        if (ids.isEmpty()) return emptyList()
        return synchronized(lock) {
            val next = _tasks.value.map { if (it.id in ids) transform(it) else it }
            if (next != _tasks.value) {
                _tasks.value = next
                saveLocked()
            }
            next.filter { it.id in ids }
        }
    }

    fun removeTask(id: String) {
        synchronized(lock) {
            _tasks.value = _tasks.value.filterNot { it.id == id }
            saveLocked()
        }
    }

    fun clearCompleted() {
        val removed = synchronized(lock) {
            val (completed, keep) = _tasks.value.partition { it.status == DownloadStatus.COMPLETED }
            _tasks.value = keep
            saveLocked()
            completed
        }
        removed.forEach { DownloadService.dismissTask(context, it.id) }
    }

    private fun saveLocked() {
        try {
            val out = dbFile.startWrite()
            try {
                out.write(downloadJson.toJson(_tasks.value).toByteArray(Charsets.UTF_8))
                dbFile.finishWrite(out)
            } catch (e: Exception) {
                dbFile.failWrite(out)
                throw e
            }
        } catch (e: IOException) {
            Log.e("DownloadRepository", "无法持久化下载进度", e)
        }
    }
}
