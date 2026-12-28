package com.neo.browser.data

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** The session contains committed, non-private documents in tab order. */
internal object TabSessionStore {
    data class Session(val urls: List<String> = emptyList(), val active: Int = 0)

    private const val TAG = "NeoSession"
    private val io = Executors.newSingleThreadExecutor { job -> Thread(job, "neo-tab-session") }
    private var writer: SessionWriter? = null

    private fun file(ctx: Context) = AtomicFile(File(ctx.filesDir, "browser_data/tab_session.json"))

    // All calls from the activity run on the main thread. The worker owns only the file and data.
    private fun writer(ctx: Context): SessionWriter {
        writer?.let { return it }
        val file = file(ctx)
        return SessionWriter(io) { session ->
            try {
                if (session.urls.isEmpty()) {
                    file.delete()
                } else {
                    val json = JSONObject().put("urls", JSONArray(session.urls)).put("active", session.active)
                    val stream = file.startWrite()
                    try {
                        stream.write(json.toString().toByteArray(Charsets.UTF_8))
                        file.finishWrite(stream)
                    } catch (e: Exception) {
                        file.failWrite(stream)
                        throw e
                    }
                }
                true
            } catch (e: Exception) {
                Log.w(TAG, "Could not persist tab session", e)
                false
            }
        }.also { writer = it }
    }

    fun save(ctx: Context, session: Session, flush: Boolean) = writer(ctx).save(session, flush)

    fun clear(ctx: Context) = save(ctx, Session(), flush = true)

    // AtomicFile's recovery can discard a pending .new file. Never read mid-write.
    fun load(ctx: Context): Session = synchronized(writer(ctx)) {
        try {
            // openRead also recovers a backup left by an interrupted write on older Android versions.
            val json = JSONObject(file(ctx).openRead().bufferedReader().use { it.readText() })
            val urls = json.getJSONArray("urls")
            Session(List(urls.length()) { urls.getString(it) }, json.optInt("active", 0))
        } catch (_: FileNotFoundException) {
            Session()
        } catch (e: Exception) {
            Log.w(TAG, "Could not load tab session", e)
            Session()
        }
    }
}

/** A pause or explicit close must supersede earlier writes, even if they are already queued. */
internal class SessionWriter(
    private val executor: Executor,
    private val write: (TabSessionStore.Session) -> Boolean
) {
    private val version = AtomicLong()
    private var saved: TabSessionStore.Session? = null

    fun save(session: TabSessionStore.Session, flush: Boolean) {
        val ticket = version.incrementAndGet()
        val task = Runnable {
            synchronized(this) {
                if (ticket == version.get() && session != saved && write(session)) saved = session
            }
        }
        if (flush) task.run() else executor.execute(task)
    }
}
