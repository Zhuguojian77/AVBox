package com.github.avbox.osc.offline

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.github.avbox.osc.R
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.LanguageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * 离线缓存前台服务：常驻进度通知 + 每集完成通知 + 暂停/继续 action。
 *
 * 通知形态（需求 1「一个剧集一条通知」）：
 * - **只有一部剧在下载**：前台常驻那条就是该剧的通知（剧名 + 已缓存 x/y 集 + 该剧的暂停/继续）；
 * - **多部剧同时下载**：前台条退化为汇总（共 N 部 · 已缓存 a/b 集），另外每部剧各发一条进度通知。
 *
 * 下载期间持 `PARTIAL_WAKE_LOCK` + `WifiLock`（长任务在锁屏后会掐断网络）；
 * 队列排空后自停。前台类型用 `dataSync`（`mediaPlayback` 已被播放服务占用）。
 */
class OfflineService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    private var wifiLock: WifiManager.WifiLock? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var lastNotifyAt = 0L

    /** 已发过的分组通知 id：groupKey -> notificationId（稳定映射，避免刷新时反复换 id 闪动） */
    private val groupNotificationIds = HashMap<String, Int>()

    private var nextGroupNotificationId = GROUP_NOTIFICATION_ID_BASE

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LanguageManager.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        markRunning(true)
        createChannels()
        acquireLocks()
        scope.launch {
            OfflineTaskManager.groupsSnapshot.collect { groups ->
                renderNotifications(groups)
            }
        }
        scope.launch {
            OfflineTaskManager.events.collect { event ->
                if (event is OfflineEvent.Done) {
                    notifyDone(event.episodeId, event.title, event.episodeName)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // action 型 start（通知按钮）要按目标剧集处理，前台通知本身由 groupsSnapshot 驱动刷新
        when (intent?.action) {
            ACTION_PAUSE_ALL -> OfflineTaskManager.pauseAll()

            ACTION_RESUME_ALL -> OfflineTaskManager.resumeAll()

            ACTION_PAUSE_GROUP -> {
                val key = intent.getStringExtra(EXTRA_GROUP_KEY)
                if (!key.isNullOrEmpty()) OfflineTaskManager.pauseGroup(key)
            }

            ACTION_RESUME_GROUP -> {
                val key = intent.getStringExtra(EXTRA_GROUP_KEY)
                if (!key.isNullOrEmpty()) OfflineTaskManager.resumeGroup(key)
            }
        }
        startForegroundSafely(buildForegroundNotification(OfflineTaskManager.groupsSnapshot.value))
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        markRunning(false)
        scope.cancel()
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

    // ---------------------------------------------------------------- 通知渲染

    /**
     * 按「剧集分组」渲染通知：**一个剧集一条通知，不再额外发聚合条**。
     *
     * 单组时直接复用前台条承载该组（否则前台服务和该组通知会重复出现两条）；
     * 多组时前台条不再承担展示职责，把每条剧集通知都发出来。
     */
    private fun renderNotifications(groups: List<OfflineNotifyGroup>) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (groups.isEmpty()) {
            // 没有任何"在跑/排队"的剧（典型：因切流量全部暂停）：**不留任何通知**。
            // 早先这里会刷新一条「正在缓存视频」的前台占位，用户看到的就是"暂停了还挂着一条通知"。
            // 服务此刻没有活，[OfflineTaskManager.maybeStopService] 会把它停掉；
            // 网络恢复由进程级 [OfflineNetworkMonitor] 负责，不依赖前台服务存活。
            cancelAllGroupNotifications(manager, keep = emptySet())
            return
        }
        // 前台条永远承载「第一部剧」，其余剧各发一条 ⇒ 通知栏里只有剧集通知，
        // 没有任何额外的汇总/聚合条。前台条本身也随剧集切换内容。
        updateNotification(buildGroupNotification(groups.first()))
        val rest = groups.drop(1)
        for (group in rest) {
            val id = groupNotificationIdOf(group.groupKey) ?: allocateGroupNotificationId(group.groupKey)
            try {
                manager.notify(id, buildGroupNotification(group))
            } catch (th: Throwable) {
                AppLog.d("echo-offline-service", "group notify failed")
            }
        }
        cancelAllGroupNotifications(manager, keep = rest.map { it.groupKey }.toSet())
    }

    /** 撤掉不在 [keep] 里的剧集通知（剧已下完/被删除）。 */
    private fun cancelAllGroupNotifications(manager: NotificationManager, keep: Set<String>) {
        val iterator = groupNotificationIds.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key in keep) continue
            try {
                manager.cancel(entry.value)
            } catch (ignored: Throwable) {
            }
            iterator.remove()
        }
    }

    private fun groupNotificationIdOf(groupKey: String): Int? = groupNotificationIds[groupKey]

    private fun allocateGroupNotificationId(groupKey: String): Int {
        val id = nextGroupNotificationId
        nextGroupNotificationId += 1
        groupNotificationIds[groupKey] = id
        return id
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

    private fun buildForegroundNotification(groups: List<OfflineNotifyGroup>): Notification {
        val single = groups.size == 1
        val group = groups.firstOrNull()
        val paused = groups.isNotEmpty() && groups.all { !it.running && !it.waiting }
        val title = when {
            single && group != null -> group.activeEpisodeName.ifEmpty { group.title }
            paused -> getString(R.string.offline_notify_paused_title)
            else -> getString(R.string.offline_notify_downloading_title)
        }
        val text = when {
            single && group != null -> group.title
            groups.isNotEmpty() -> {
                val done = groups.sumOf { it.doneCount }
                val total = groups.sumOf { it.totalCount }
                getString(R.string.offline_notify_group_summary, groups.size, done, total)
            }

            paused -> getString(R.string.offline_notify_paused_text)
            groups.isEmpty() -> ""
            else -> ""
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_play_cache)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (single && group != null) {
            builder.setContentIntent(groupContentIntent(group))
            applyProgress(builder, group)
            builder.addAction(
                0,
                getString(
                    if (group.running || group.waiting) {
                        R.string.offline_notify_pause
                    } else {
                        R.string.offline_notify_resume
                    },
                ),
                groupActionIntent(
                    group.groupKey,
                    if (group.running || group.waiting) ACTION_PAUSE_GROUP else ACTION_RESUME_GROUP,
                ),
            )
        } else {
            // 多组 / 空：保留全局暂停/继续
            builder.addAction(
                0,
                getString(
                    if (paused) R.string.offline_notify_resume else R.string.offline_notify_pause,
                ),
                serviceActionIntent(if (paused) ACTION_RESUME_ALL else ACTION_PAUSE_ALL),
            )
        }
        return builder.build()
    }

    /**
     * 单部剧的通知：**标题 = 当前集名，副标题 = 剧名**，进度条只反映当前这一集。
     *
     * 下载已全局串行（同一时刻只跑一集），原先「剧名 + 已缓存 x/y 集」的聚合口径
     * 在通知里既看不出进度、又与用户在列表里看到的当前集对不上，所以改成本集口径。
     */
    private fun buildGroupNotification(group: OfflineNotifyGroup): Notification {
        val title = group.activeEpisodeName.ifEmpty { group.title }
        val builder = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_play_cache)
            .setContentTitle(title)
            .setContentText(group.title)
            .setContentIntent(groupContentIntent(group))
            .setOngoing(group.running || group.waiting)
            .setShowWhen(false)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        applyProgress(builder, group)
        builder.addAction(
            0,
            getString(
                if (group.running || group.waiting) {
                    R.string.offline_notify_pause
                } else {
                    R.string.offline_notify_resume
                },
            ),
            groupActionIntent(
                group.groupKey,
                if (group.running || group.waiting) ACTION_PAUSE_GROUP else ACTION_RESUME_GROUP,
            ),
        )
        return builder.build()
    }

    /**
     * 给通知设置进度条。
     *
     * 优先级：**分片比例 > 字节比例 > 不确定进度**。
     *
     * HLS 没有整集总长，它的 `episodeTotalBytes` 是「已完成分片长度之和」，
     * 与已下载字节同步增长 ⇒ 相除恒在 100% 附近（真机症状：进度条一上来就快满、
     * 随后来回弹）。所以只要拿到分片比例就用它，字节比例只服务直链。
     */
    private fun applyProgress(builder: NotificationCompat.Builder, group: OfflineNotifyGroup) {
        val fraction = group.episodeFraction
        if (fraction >= 0f) {
            builder.setProgress(100, (fraction * 100).toInt().coerceIn(0, 100), false)
            return
        }
        if (group.episodeTotalBytes > 0L) {
            val percent = (group.episodeDownloadedBytes * 100 / group.episodeTotalBytes)
                .coerceIn(0L, 100L).toInt()
            builder.setProgress(100, percent, false)
            return
        }
        builder.setProgress(0, 0, group.running)
    }

    private fun groupContentIntent(group: OfflineNotifyGroup): PendingIntent? {
        return try {
            val intent = Intent()
                .setClassName(this, "com.github.avbox.osc.ui.OfflineSeriesActivity")
                .putExtra(EXTRA_GROUP_KEY, group.groupKey)
                .putExtra(EXTRA_GROUP_TITLE, group.title)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            PendingIntent.getActivity(
                this,
                group.groupKey.hashCode(),
                intent,
                pendingFlags(),
            )
        } catch (th: Throwable) {
            null
        }
    }

    /**
     * 完成通知：标题带剧名与集名。
     *
     * ⚠️ 剧名/集名由事件直接带过来，**不能**去 `groupsSnapshot` 里反查 ——
     * 某部剧的最后一集完成时该组已不再「有活」，会从快照里消失，反查必然落空。
     */
    private fun notifyDone(episodeId: Int, title: String, episodeName: String) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val doneTitle = if (title.isEmpty()) {
                getString(R.string.offline_notify_done_title)
            } else {
                getString(R.string.offline_notify_done_group, title, episodeName)
            }
            val notification = NotificationCompat.Builder(this, CHANNEL_DONE)
                .setSmallIcon(R.drawable.ic_play_cache)
                .setContentTitle(doneTitle)
                .setContentText(getString(R.string.offline_notify_done_text))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            // 按剧集分 id：多部剧同时完成时不再互相覆盖
            // 按剧集分 id：多部剧先后完成时不再互相覆盖
            manager.notify(DONE_NOTIFICATION_ID + (title.hashCode() and 0x3FF), notification)
        } catch (th: Throwable) {
            AppLog.d("echo-offline-service", "done notify failed")
        }
    }

    private fun pendingFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    private fun serviceActionIntent(action: String): PendingIntent {
        val intent = Intent(this, OfflineService::class.java).setAction(action)
        return servicePendingIntent(action.hashCode(), intent)
    }

    private fun groupActionIntent(groupKey: String, action: String): PendingIntent {
        val intent = Intent(this, OfflineService::class.java)
            .setAction(action)
            .putExtra(EXTRA_GROUP_KEY, groupKey)
        return servicePendingIntent((action + groupKey).hashCode(), intent)
    }

    /**
     * 通知按钮统一走 `getForegroundService`。
     *
     * 服务若恰好在这一刻刚被回收，`getService` 拉起的普通 Service 再调 `startForeground`
     * 在 Android 8+ 会抛 `ForegroundServiceDidNotStartInTimeException`。
     */
    private fun servicePendingIntent(requestCode: Int, intent: Intent): PendingIntent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(this, requestCode, intent, pendingFlags())
        } else {
            PendingIntent.getService(this, requestCode, intent, pendingFlags())
        }

    // ---------------------------------------------------------------- 基础设施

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
        const val ACTION_PAUSE_ALL = "com.github.avbox.osc.offline.ACTION_PAUSE_ALL"

        const val ACTION_RESUME_ALL = "com.github.avbox.osc.offline.ACTION_RESUME_ALL"

        /** 按剧集暂停（通知 action 用，配 [EXTRA_GROUP_KEY]） */
        const val ACTION_PAUSE_GROUP = "com.github.avbox.osc.offline.ACTION_PAUSE_GROUP"

        /** 按剧集继续 */
        const val ACTION_RESUME_GROUP = "com.github.avbox.osc.offline.ACTION_RESUME_GROUP"

        const val EXTRA_GROUP_KEY = "groupKey"

        const val EXTRA_GROUP_TITLE = "groupTitle"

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

        /** 分组通知 id 从这里往上分配（与前台条 / 完成通知不冲突） */
        private const val GROUP_NOTIFICATION_ID_BASE = 200

        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60 * 60 * 1000

        private const val NOTIFY_THROTTLE_MS = 800L

        /** 服务是否已在运行（避免为了保活反复 startForegroundService）。 */
        @Volatile
        var running: Boolean = false
            private set

        internal fun markRunning(value: Boolean) {
            running = value
        }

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
