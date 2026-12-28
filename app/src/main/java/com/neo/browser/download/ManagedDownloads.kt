package com.neo.browser.download

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.neo.browser.NeoApp
import com.neo.browser.extensions.XpiInstaller
import com.neo.browser.ui.MainActivity
import com.neo.browser.update.OtaUpdateManager
import java.io.File

/** Private downloads are finalized before the queue can mark them complete. */
object ManagedDownloads {
    const val XPI = "xpi"

    fun enqueueExtension(app: NeoApp, url: String, label: String?) {
        val target = ManagedDownload(XPI, app.activeEngineType.id)
        val active = app.downloadEngine.tasks.value.any {
            it.managed == target && it.url == url &&
                it.status in listOf(DownloadStatus.RUNNING, DownloadStatus.QUEUED, DownloadStatus.PAUSED)
        }
        if (active) {
            Toast.makeText(app, "下载任务已存在，请在下载管理中查看", Toast.LENGTH_SHORT).show()
            return
        }
        val name = label?.takeIf { it.isNotBlank() }
            ?: android.net.Uri.parse(url).lastPathSegment?.takeIf { it.isNotBlank() }
            ?: "Firefox 扩展"
        app.downloadEngine.enqueueDownload(
            url, if (name.endsWith(".xpi", true)) name else "$name.xpi", "application/x-xpinstall",
            -1L, false, 1, null, null, null, managed = target
        )
        Toast.makeText(app, "扩展已加入下载，可在下载管理中暂停或继续", Toast.LENGTH_SHORT).show()
    }

    suspend fun finish(context: Context, task: DownloadTask, file: File): File? {
        val managed = requireNotNull(task.managed)
        if (managed.kind == XPI) {
            XpiInstaller.installDownload(context.applicationContext as NeoApp, file, task.url, managed.payload)
            return null
        }
        return OtaUpdateManager.finishDownload(context, task, file)
    }

    fun fullFallback(task: DownloadTask): DownloadTask? =
        if (task.managed == null || task.managed.kind == XPI) null else OtaUpdateManager.fullFallback(task)

    fun open(activity: Activity, task: DownloadTask) {
        if (task.managed?.kind == XPI) {
            if (task.managed.payload != (activity.application as NeoApp).activeEngineType.id) {
                Toast.makeText(activity, "请先切换到安装该扩展时使用的内核", Toast.LENGTH_LONG).show()
                return
            }
            // MainActivity owns the active tab and handles the manager's store/options result.
            activity.startActivity(Intent(activity, MainActivity::class.java)
                .setAction(MainActivity.ACTION_MANAGE_EXTENSIONS))
        } else {
            val apk = task.localPath?.let { File(it) }
            if (apk == null || !apk.isFile) {
                Toast.makeText(activity, "更新包不存在，请重新下载", Toast.LENGTH_LONG).show()
                return
            }
            OtaUpdateManager.installDownloaded(activity, apk)
        }
    }

    fun onFinished(activity: Activity, task: DownloadTask) {
        when {
            task.status == DownloadStatus.FAILED ->
                Toast.makeText(activity, "${task.fileName} 下载或安装失败，请在下载管理中重试", Toast.LENGTH_LONG).show()
            task.managed?.kind == XPI -> {
                (activity as? MainActivity)?.refreshGeckoExtensions()
                Toast.makeText(activity, "扩展安装成功，刷新目标网页后生效", Toast.LENGTH_LONG).show()
            }
            else -> open(activity, task)
        }
    }
}
