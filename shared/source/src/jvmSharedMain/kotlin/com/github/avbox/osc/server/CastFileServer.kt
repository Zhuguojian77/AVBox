package com.github.avbox.osc.server

import com.github.avbox.osc.util.AppLog
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 投屏用的本地文件服务索引。
 *
 * 为什么需要:投屏设备(DLNA / 电视)只能拿一个 HTTP 地址,拿到 `file:///...` 必然无法播放。
 * 而投屏协议的播放器普遍依赖 **Range 请求**做 seek / 起播探测,一次性的固定长度响应会让
 * 部分设备直接报错。所以这里把本地文件登记成 token,由 [RemoteServer] 的 `/cast/<token>`
 * 路由按 Range 返回 206 分片。
 *
 * 安全:URL 里只出现随机 token,不暴露真实路径;进程重启后 token 失效(重新投屏会再登记)。
 */
object CastFileServer {

    private val files = ConcurrentHashMap<String, File>()

    /** 登记一个本地文件,返回可用于投屏的 token。 */
    fun register(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val token = UUID.randomUUID().toString().replace("-", "")
        files[token] = file
        AppLog.i("echo-cast: register token=" + token + " file=" + file.name)
        return token
    }

    fun find(token: String): File? = files[token]

    /** 把 token 拼成设备可访问的完整地址。 */
    fun urlFor(token: String): String {
        val server = ControlManager.get().getAddress(false)
        if (server.isNullOrEmpty()) return ""
        val base = server.trimEnd('/')
        return base + "/cast/" + token
    }

    fun release(token: String) {
        files.remove(token)
    }

    fun clear() {
        files.clear()
    }

    /**
     * 解析 `Range: bytes=start-end`，返回 (start, end)；越界或格式非法返回 null。
     *
     * 投屏设备普遍用 `bytes=0-`（起播探测）和 `bytes=N-N`（seek），单字节探测也必须正确，
     * 否则部分电视会判定「不支持 seek」而拒绝播放。
     */
    fun parseRange(header: String?, total: Long): Pair<Long, Long>? {
        if (header == null || total <= 0) return null
        val raw = header.substringAfter("bytes=", "").trim()
        if (raw.isEmpty()) return null
        val dash = raw.indexOf('-')
        if (dash < 0) return null
        val startText = raw.substring(0, dash).trim()
        val endText = raw.substring(dash + 1).trim()
        return if (startText.isEmpty()) {
            // `bytes=-N`：最后 N 字节
            val suffix = endText.toLongOrNull() ?: return null
            if (suffix <= 0) return null
            val from = (total - suffix).coerceAtLeast(0)
            from to (total - 1)
        } else {
            val from = startText.toLongOrNull() ?: return null
            if (from >= total) return null
            val to = if (endText.isEmpty()) total - 1 else (endText.toLongOrNull() ?: return null)
            if (to < from) return null
            from to to.coerceAtMost(total - 1)
        }
    }
}
