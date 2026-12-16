package com.neo.browser.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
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

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = buildNotification("准备下载...", 0, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        if (monitorJob == null) {
            val engine = (application as NeoApp).downloadEngine
            monitorJob = scope.launch {
                engine.tasks.collectLatest { list ->
                    val running = list.filter {
                        it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
                    }
                    if (running.isEmpty()) {
                        delay(800)
                        val stillRunning = engine.tasks.value.any {
                            it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED
                        }
                        if (!stillRunning) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    } else {
                        val primary = running.first()
                        val speedText = DownloadFormatter.formatSpeed(primary.speedBytesPerSec)
                        val text = if (running.size > 1) {
                            "${primary.fileName} 等 ${running.size} 个任务 ($speedText)"
                        } else {
                            "${primary.fileName} · $speedText"
                        }
                        val manager = getSystemService(NotificationManager::class.java)
                        manager.notify(
                            NOTIF_ID,
                            buildNotification(
                                text,
                                primary.progressPercent,
                                primary.totalBytes <= 0L
                            )
                        )
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(text: String, progress: Int, indeterminate: Boolean): Notification {
        val openIntent = Intent(this, DownloadManagerActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Neo 浏览器下载")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .setContentIntent(pending)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "文件下载",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "neo_downloads"
        private const val NOTIF_ID = 1001
    }
}
