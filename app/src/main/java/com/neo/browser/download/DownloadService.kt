package com.neo.browser.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.neo.browser.NeoApp
import com.neo.browser.ui.DownloadManagerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private val additionalTasks = mutableSetOf<String>()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = notificationManager(this)
        val engine = (application as NeoApp).downloadEngine
        val initial = engine.tasks.value.firstOrNull { it.isDownloading }
        val foreground = if (initial == null) {
            builder(this, "准备下载…").setOngoing(true).build()
        } else {
            notification(this, initial)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(FOREGROUND_ID, foreground, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(FOREGROUND_ID, foreground)
        }

        val id = intent?.data?.schemeSpecificPart
        if (id != null) {
            val task = engine.tasks.value.firstOrNull { it.id == id }
            when (intent.action) {
                ACTION_PAUSE -> engine.pauseTask(id)
                ACTION_RESUME -> if (task?.status == DownloadStatus.PAUSED || task?.status == DownloadStatus.FAILED) {
                    engine.startTask(id)
                }
                ACTION_CANCEL -> engine.cancelUnfinished(id)
            }
            if (task == null) dismissTask(this, id)
        }

        if (monitorJob == null) {
            monitorJob = scope.launch {
                engine.tasks.collectLatest { list ->
                    val running = list.filter { it.isDownloading }
                    val others = running.drop(1).mapTo(mutableSetOf()) { it.id }
                    for (old in additionalTasks - others) manager.cancel(old, ACTIVE_ID)
                    additionalTasks.clear()
                    additionalTasks.addAll(others)
                    if (running.isEmpty()) {
                        delay(400)
                        if (engine.tasks.value.none { it.isDownloading }) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    } else {
                        manager.notify(FOREGROUND_ID, notification(this@DownloadService, running.first()))
                        running.drop(1).forEach { task ->
                            manager.notify(task.id, ACTIVE_ID, notification(this@DownloadService, task))
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 gives dataSync services only a short grace period. Stop the service
        // before any disk or notification work. The application owns the transfer jobs.
        monitorJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        (application as NeoApp).downloadEngine.pauseAll()
    }

    override fun onDestroy() {
        scope.cancel()
        val manager = getSystemService(NotificationManager::class.java)
        additionalTasks.forEach { manager.cancel(it, ACTIVE_ID) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "neo_downloads"
        private const val FOREGROUND_ID = 1001
        private const val ACTIVE_ID = 1002
        private const val RESULT_ID = 1003
        private const val ACTION_PAUSE = "com.neo.browser.download.PAUSE"
        private const val ACTION_RESUME = "com.neo.browser.download.RESUME"
        private const val ACTION_CANCEL = "com.neo.browser.download.CANCEL"
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private val DownloadTask.isDownloading: Boolean
            get() = status == DownloadStatus.RUNNING || status == DownloadStatus.QUEUED

        private fun notificationManager(context: Context): NotificationManager {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "文件下载", NotificationManager.IMPORTANCE_LOW)
            )
            return manager
        }

        private fun builder(context: Context, text: String): NotificationCompat.Builder {
            val open = PendingIntent.getActivity(context, 0, Intent(context, DownloadManagerActivity::class.java), FLAGS)
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Neo 浏览器下载")
                .setContentText(text)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }

        private fun action(context: Context, taskId: String, action: String): PendingIntent {
            val intent = Intent(context, DownloadService::class.java)
                .setAction(action)
                .setData(Uri.fromParts("neo-download", taskId, null))
            return PendingIntent.getForegroundService(context, 0, intent, FLAGS)
        }

        private fun notification(context: Context, task: DownloadTask): Notification {
            val progress = if (task.totalBytes > 0) "${task.progressPercent}%" else
                DownloadFormatter.formatBytes(task.downloadedBytes)
            val text = if (task.installingExtension) "正在安装扩展" else when (task.status) {
                DownloadStatus.PAUSED -> task.errorMessage ?: "已暂停 · $progress"
                DownloadStatus.FAILED -> "下载失败 · 可重试"
                DownloadStatus.COMPLETED -> when (task.managed?.kind) {
                    ManagedDownloads.XPI -> "扩展已安装"
                    null -> "下载完成 · 点击查看"
                    else -> "下载完成 · 前往下载管理安装"
                }
                else -> if (task.isLocalFile) "正在保存文件 · $progress"
                    else "$progress · ${DownloadFormatter.formatSpeed(task.speedBytesPerSec)}"
            }
            val result = builder(context, text).setContentTitle(task.fileName)
                .setOngoing(task.isDownloading).setAutoCancel(!task.isDownloading)
            if (task.installingExtension) return result.setProgress(0, 0, true).build()
            if (task.status == DownloadStatus.COMPLETED) {
                return result.setSmallIcon(android.R.drawable.stat_sys_download_done).build()
            }
            result.setProgress(100, task.progressPercent, task.totalBytes <= 0 && task.isDownloading)
            if (task.isDownloading) {
                result.addAction(android.R.drawable.ic_media_pause, "暂停", action(context, task.id, ACTION_PAUSE))
            } else {
                val label = if (task.status == DownloadStatus.FAILED) "重试" else "继续"
                result.addAction(android.R.drawable.ic_media_play, label, action(context, task.id, ACTION_RESUME))
            }
            return result.addAction(android.R.drawable.ic_menu_close_clear_cancel, "取消",
                action(context, task.id, ACTION_CANCEL)).build()
        }

        /** Result notifications outlive the foreground service and are keyed by the full task id. */
        internal fun showResult(context: Context, task: DownloadTask) {
            try {
                notificationManager(context).notify(task.id, RESULT_ID, notification(context, task))
            } catch (e: SecurityException) {
                // A denied notification must not cause a second install or an OTA fallback.
                Log.w("DownloadService", "无法显示下载通知", e)
            }
        }

        internal fun dismissTask(context: Context, taskId: String) {
            context.getSystemService(NotificationManager::class.java).cancel(taskId, RESULT_ID)
        }
    }
}
