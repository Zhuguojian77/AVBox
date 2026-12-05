package com.zpro.avbox.offline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.zpro.avbox.R
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.LanguageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 离线缓存前台服务：常驻进度通知 + 每集完成通知 + 暂停/继续 action。
 *
 * 下载期间持 `PARTIAL_WAKE_LOCK` + `WifiLock`（长任务在锁屏后会掐断网络）；
 * 队列排空后自停。前台类型用 `dataSync`（`mediaPlayback` 已被播放服务占用）。
 */
class OfflineService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    private var wifiLock: WifiManager.WifiLock? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var lastNotifyAt = 0L

    private val actionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PAUSE_ALL -> {
                    OfflineTaskManager.pauseAll()
                    updateNotification(buildProgressNotification(paused = true))
                }

                ACTION_RESUME_ALL -> OfflineTaskManager.resumeAll()
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LanguageManager.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        createChannels()
        registerActionReceiver()
        acquireLocks()
        scope.launch {
            combine(OfflineTaskManager.live, OfflineTaskManager.pausedAllFlow) { live, paused -> live to paused }
                .collect { (live, paused) ->
                    if (live.isEmpty() && paused) {
                        // 全局暂停且没有在途进度：保留常驻通知，等服务自停
                        return@collect
                    }
                    updateNotification(buildProgressNotification(paused))
                }
        }
        scope.launch {
            OfflineTaskManager.events.collect { event ->
                if (event is OfflineEvent.Done) notifyDone()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val paused = OfflineTaskManager.isPausedAll()
        startForegroundSafely(buildProgressNotification(paused))
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        try {
            unregisterReceiver(actionReceiver)
        } catch (ignored: Throwable) {
        }
        releaseLocks()
        super.onDestroy()
    }

    private fun startForegroundSafely(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(FOREGROUND_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(FOREGROUND_ID, notification)
            }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-service", "startForeground failed: " + th, null)
        }
    }

    private fun updateNotification(notification: Notification) {
        val now = System.currentTimeMillis()
        if (now - lastNotifyAt < NOTIFY_THROTTLE_MS) return
        lastNotifyAt = now
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            manager.notify(FOREGROUND_ID, notification)
        } catch (th: Throwable) {
            AppLog.d("echo-offline-service", "notify failed")
        }
    }

    private fun buildProgressNotification(paused: Boolean): Notification {
        val liveValues = OfflineTaskManager.live.value.values
        val downloaded = liveValues.sumOf { it.downloadedBytes }
        val declared = liveValues.sumOf { it.totalBytes }
        val title = getString(
            if (paused) R.string.offline_notify_paused_title else R.string.offline_notify_downloading_title,
        )
        val text = if (paused) {
            getString(R.string.offline_notify_paused_text)
        } else {
            val speed = OfflineStorage.formatSpeedText(liveValues.sumOf { it.bytesPerSecond })
            if (speed.isEmpty()) {
                getString(R.string.offline_notify_progress_text, OfflineStorage.formatSize(downloaded))
            } else {
                getString(
                    R.string.offline_notify_progress_speed_text,
                    OfflineStorage.formatSize(downloaded),
                    speed,
                )
            }
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_play_cache)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        // 通知栏进度条：有总长走确定进度，没有就走不确定（indeterminate）；
        // 暂停时同样保留进度条，用户能看出停在哪
        if (declared > 0) {
            val percent = (downloaded * 100 / declared).coerceIn(0L, 100L).toInt()
            builder.setProgress(100, percent, false)
        } else {
            builder.setProgress(0, 0, !paused)
        }
        if (paused) {
            builder.addAction(0, getString(R.string.offline_notify_resume), serviceActionIntent(ACTION_RESUME_ALL))
        } else {
            builder.addAction(0, getString(R.string.offline_notify_pause), serviceActionIntent(ACTION_PAUSE_ALL))
        }
        return builder.build()
    }

    private fun notifyDone() {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val notification = NotificationCompat.Builder(this, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_play_cache)
                .setContentTitle(getString(R.string.offline_notify_done_title))
                .setContentText(getString(R.string.offline_notify_done_text))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            manager.notify(DONE_NOTIFICATION_ID, notification)
        } catch (th: Throwable) {
            AppLog.d("echo-offline-service", "done notify failed")
        }
    }

    private fun serviceActionIntent(action: String): PendingIntent {
        val intent = Intent(this, OfflineService::class.java).setAction(action)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getService(this, action.hashCode(), intent, flags)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val progress = NotificationChannel(
            CHANNEL_PROGRESS,
            getString(R.string.offline_notify_channel_progress),
            NotificationManager.IMPORTANCE_LOW,
        )
        progress.setShowBadge(false)
        manager.createNotificationChannel(progress)
        val done = NotificationChannel(
            CHANNEL_DONE,
            getString(R.string.offline_notify_channel_done),
            NotificationManager.IMPORTANCE_DEFAULT,
        )
        manager.createNotificationChannel(done)
    }

    private fun registerActionReceiver() {
        val filter = IntentFilter()
        filter.addAction(ACTION_PAUSE_ALL)
        filter.addAction(ACTION_RESUME_ALL)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(actionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(actionReceiver, filter)
            }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-service", "register receiver failed: " + th, null)
        }
    }

    private fun acquireLocks() {
        try {
            val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val lock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            lock?.setReferenceCounted(false)
            if (lock != null && !lock.isHeld) lock.acquire(WAKE_LOCK_TIMEOUT_MS)
            wakeLock = lock
        } catch (th: Throwable) {
            AppLog.e("echo-offline-service", "wake lock failed: " + th, null)
        }
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WIFI_LOCK_TAG)
            lock?.setReferenceCounted(false)
            if (lock != null && !lock.isHeld) lock.acquire()
            wifiLock = lock
        } catch (th: Throwable) {
            AppLog.e("echo-offline-service", "wifi lock failed: " + th, null)
        }
    }

    private fun releaseLocks() {
        try {
            val lock = wakeLock
            if (lock != null && lock.isHeld) lock.release()
        } catch (ignored: Throwable) {
        }
        wakeLock = null
        try {
            val lock = wifiLock
            if (lock != null && lock.isHeld) lock.release()
        } catch (ignored: Throwable) {
        }
        wifiLock = null
    }

    companion object {
        const val ACTION_PAUSE_ALL = "com.zpro.avbox.offline.ACTION_PAUSE_ALL"

        const val ACTION_RESUME_ALL = "com.zpro.avbox.offline.ACTION_RESUME_ALL"

        // i18n: keep —— 通知渠道 id
        private const val CHANNEL_PROGRESS = "offline_progress"

        // i18n: keep
        private const val CHANNEL_DONE = "offline_done"

        // i18n: keep —— 锁 tag
        private const val WAKE_LOCK_TAG = "AVBox:offline"

        // i18n: keep
        private const val WIFI_LOCK_TAG = "AVBox:offlineWifi"

        private const val FOREGROUND_ID = 120

        private const val DONE_NOTIFICATION_ID = 121

        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60 * 60 * 1000

        private const val NOTIFY_THROTTLE_MS = 800L

        fun start(context: Context?) {
            if (context == null) return
            val app = context.applicationContext ?: return
            try {
                ContextCompat.startForegroundService(app, Intent(app, OfflineService::class.java))
            } catch (th: Throwable) {
                AppLog.e("echo-offline-service", "start failed: " + th, null)
            }
        }

        fun stop(context: Context?) {
            if (context == null) return
            val app = context.applicationContext ?: return
            try {
                app.stopService(Intent(app, OfflineService::class.java))
            } catch (th: Throwable) {
                AppLog.e("echo-offline-service", "stop failed: " + th, null)
            }
        }
    }
}
