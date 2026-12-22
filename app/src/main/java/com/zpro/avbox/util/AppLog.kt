package com.zpro.avbox.util

import android.util.Log

import com.zpro.avbox.BuildConfig

import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

object AppLog {
    private var TAG = "TVBox-runtime"
    private const val MAX_LOG_LENGTH = 3000

    /** 崩溃前最多保留多少行待落盘（防止内存里无限堆积）。 */
    private const val MAX_PENDING_LINES = 4000

    private val FILE_LOG = BuildConfig.DEBUG
    private val FILE_LOG_PREFIXES = arrayOf("echo-preload", "echo-setDataSource", "echo-play-cache", "echo-kv", "echo-progress", "echo-bar-draw", "echo-exo", "echo-music", "echo-lyric", "echo-sub", "echo-danmu", "echo-p2", "echo-p3", "echo-p4", "echo-p5", "clearCache", "echo--jar", "echo-local-src", "echo-setTrack", "echo-autoRetry", "echo-player", "echo-switch", "echo-goPlayUrl", "echo-history", "echo-iso", "echo-render", "echo-surface", "echo-output-size", "echo-picture", "echo-anime4k", "echo--list", "echo--getList", "echo--parse", "echo--getSort", "echo--sort", "echo-detail", "echo-thunder", "echo-proxy", "echo-home-backdrop", "echo-cast", "echo-resolvePlayUrl", "echo-playM3u8", "echo-tmdb", "echo-live", "echo-load", "echo-zero-start", "echo-storage", "echo-config-refresh", "echo-boot", "echo-offline")
    private const val FILE_LOG_NAME = "preload_debug.log"
    private const val FILE_LOG_BACKUP = ".1"
    internal const val FILE_LOG_MAX_BYTES = 8L * 1024 * 1024
    private var fileLogExecutor: ExecutorService? = null

    /**
     * 进程即将死亡时同步刷盘用的钩子。
     *
     * 平时日志走单线程异步队列（不阻塞 UI / 下载线程）。但**进程被杀时队列里没执行完的
     * 行会全部丢失** —— 真机上表现为「某次操作后日志直接断掉、看不出死因」。
     * 典型：2026-12-19 23:57:50 一条 `download start type=hls` 之后 28 秒完全静默，
     * 随后进程重启，中间发生了什么日志里一个字都没有。
     *
     * 因此 UncaughtExceptionHandler 里要先调 [flushNow]，把队列排空再交回系统。
     *
     * 用「带序号的待写项」而不是裸字符串：同一条日志可能出现多次，按内容 remove 会删错。
     */
    private class PendingLine(val line: String)

    private val pendingLines = java.util.concurrent.ConcurrentLinkedQueue<PendingLine>()

    /** pendingLines 的当前条数（ConcurrentLinkedQueue.size() 是 O(n)，别在热路径调）。 */
    private val pendingCount = java.util.concurrent.atomic.AtomicInteger(0)

    internal fun shouldRotateLog(sizeBytes: Long): Boolean = sizeBytes >= FILE_LOG_MAX_BYTES

    private fun writeLine(text: String) {
        try {
            val dir = requireNotNull(AppContextHolder.context()) { "app context not initialized" }.filesDir
            val file = File(dir, FILE_LOG_NAME)
            if (shouldRotateLog(file.length())) {
                val backup = File(dir, FILE_LOG_NAME + FILE_LOG_BACKUP)
                if (backup.exists()) backup.delete()
                file.renameTo(backup)
            }
            FileWriter(file, true).use { writer ->
                writer.write(text + "\n")
            }
        } catch (ignored: Throwable) {
        }
    }

    /**
     * 把异步队列里还没落盘的行**同步**写入文件。
     *
     * 只在崩溃处理路径调用（不能放进正常日志路径：每条一次同步 IO 会拖垮下载线程）。
     * 全程吞异常 —— 崩溃处理里再抛异常会让原始崩溃信息彻底丢失。
     */
    @JvmStatic
    fun flushNow() {
        if (!FILE_LOG) return
        try {
            val buffer = StringBuilder()
            while (true) {
                val item = pendingLines.poll() ?: break
                pendingCount.decrementAndGet()
                buffer.append(item.line).append('\n')
            }
            if (buffer.isEmpty()) return
            // 一次性追加，避免逐行开关文件
            writeLine(buffer.toString().trimEnd('\n'))
        } catch (ignored: Throwable) {
        }
    }

    private fun fileLog(level: String, msg: String?) {
        if (!FILE_LOG || msg == null) return
        var match = false
        for (prefix in FILE_LOG_PREFIXES) {
            if (msg.startsWith(prefix)) {
                match = true
                break
            }
        }
        if (!match) return
        val line = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date()) + " " + level + " " + msg
        // 入队一份供 flushNow 兜底：线程池里的任务可能永远轮不到执行
        val item = PendingLine(line)
        if (pendingCount.get() < MAX_PENDING_LINES) {
            pendingLines.add(item)
            pendingCount.incrementAndGet()
        }
        synchronized(AppLog::class.java) {
            if (fileLogExecutor == null) fileLogExecutor = Executors.newSingleThreadExecutor()
        }
        val executor = fileLogExecutor
        try {
            executor?.execute {
                // 从 pending 摘下再写：摘不到说明 flushNow 已经把它刷过盘了，不重复写
                if (pendingLines.remove(item)) {
                    pendingCount.decrementAndGet()
                    writeLine(line)
                }
            }
        } catch (ignored: Throwable) {
        }
    }

    @JvmStatic
    fun e(msg: String?) {
        Log.e(TAG, "" + msg)
        fileLog("E", msg.toString())
    }

    @JvmStatic
    fun i(msg: String?) {
        if (!BuildConfig.DEBUG) return
        Log.i(TAG, "" + msg)
        fileLog("I", msg.toString())
    }

    @JvmStatic
    fun debugI(msg: String?) {
        if (!BuildConfig.DEBUG) return
        i(msg)
    }

    @JvmStatic
    fun d(tag: String?, msg: String?) {
        if (!BuildConfig.DEBUG) return
        Log.d(TAG, tag + ": " + msg)
        // 同样要带 tag，否则 echo-offline-* 的 debug 行不会落盘
        fileLog("D", if (tag.isNullOrEmpty()) msg.toString() else tag + ": " + msg)
    }

    @JvmStatic
    fun e(tag: String?, msg: String?, tr: Throwable?) {
        Log.e(TAG, tag + ": " + msg, tr)
        // 必须把 tag 拼进来：fileLog 按消息前缀匹配白名单，只传 msg 会让所有
        // 带 tag 的错误行被静默丢弃（表现为"文件里只有 INFO，没有 ERROR"）。
        fileLog("E", if (tag.isNullOrEmpty()) msg.toString() else tag + ": " + msg)
        if (tr != null) tr.printStackTrace()
    }

    @JvmStatic
    fun e(tag: String?, tr: Throwable?) {
        e(tag, tr?.toString() ?: "null", tr)
    }

    @JvmStatic
    fun longI(prefix: String?, msg: String?) {
        if (!BuildConfig.DEBUG) return
        longLog(Log.INFO, prefix, msg)
    }

    @JvmStatic
    fun longE(prefix: String?, msg: String?) {
        longLog(Log.ERROR, prefix, msg)
    }

    private fun longLog(priority: Int, prefix: String?, msg: String?) {
        val text = msg ?: "null"
        val title = prefix ?: ""
        val length = text.length
        if (length <= MAX_LOG_LENGTH) {
            Log.println(priority, TAG, title + text)
            return
        }
        val count = (length + MAX_LOG_LENGTH - 1) / MAX_LOG_LENGTH
        for (i in 0 until count) {
            val start = i * MAX_LOG_LENGTH
            val end = Math.min(start + MAX_LOG_LENGTH, length)
            Log.println(priority, TAG, title + "[" + (i + 1) + "/" + count + "] " + text.substring(start, end))
        }
    }
}
