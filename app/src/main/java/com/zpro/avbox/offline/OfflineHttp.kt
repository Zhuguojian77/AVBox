package com.zpro.avbox.offline

import com.zpro.avbox.net.HttpClients
import com.zpro.avbox.util.AppLog
import java.util.Collections
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * 离线下载的 HTTP 层：复用项目 OkHttp 客户端，统一默认 UA，并登记在途请求，
 * 让「暂停 / 取消」能立刻打断阻塞中的连接（不能等它自然超时）。
 */
object OfflineHttp {

    // i18n: keep —— HTTP 头值
    private const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    // i18n: keep —— HTTP 头值：取原始字节，禁掉透明 gzip
    private const val ACCEPT_ENCODING_IDENTITY = "identity"

    private val inflight: MutableSet<Call> = Collections.synchronizedSet(HashSet())

    @Volatile
    private var client: OkHttpClient? = null

    fun client(): OkHttpClient {
        val existing = client
        if (existing != null) return existing
        synchronized(this) {
            val cached = client
            if (cached != null) return cached
            val base = HttpClients.itvClient() ?: HttpClients.defaultClient
                ?: OkHttpClient.Builder().build()
            val created = base.newBuilder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .callTimeout(0, TimeUnit.SECONDS)
                .build()
            client = created
            return created
        }
    }

    fun buildRequest(url: String, headers: Map<String, String>?, rangeStart: Long = 0L): Request =
        buildRequest(url, headers, rangeStart, false)

    /**
     * @param alwaysRange 为 true 时即使 [rangeStart] 为 0 也发 `Range: bytes=0-`。
     *   只有整文件下载需要：那才能让源站回 206 + `Content-Range`（拿到总字节的唯一通道，
     *   chunked 响应没有 Content-Length）。播放列表/分片请求不要开，否则可能被源站拒绝。
     */
    fun buildRequest(
        url: String,
        headers: Map<String, String>?,
        rangeStart: Long,
        alwaysRange: Boolean,
    ): Request {
        val builder = Request.Builder().url(url)
        if (alwaysRange || rangeStart > 0) {
            builder.header("Range", "bytes=" + rangeStart.coerceAtLeast(0L) + "-")
        }
        var hasUserAgent = false
        var hasAcceptEncoding = false
        if (headers != null) {
            for ((key, value) in headers) {
                if (key.isNullOrBlank() || value == null) continue
                when {
                    key.equals("User-Agent", ignoreCase = true) -> {
                        builder.header("User-Agent", value)
                        hasUserAgent = true
                    }

                    key.equals("Accept-Encoding", ignoreCase = true) -> {
                        builder.header("Accept-Encoding", value)
                        hasAcceptEncoding = true
                    }

                    else -> builder.header(key, value)
                }
            }
        }
        if (!hasUserAgent) builder.header("User-Agent", DEFAULT_UA)
        // 离线下载必须拿原始字节：默认带 gzip 时 OkHttp 会透明解压并剥掉 Content-Length，
        // 于是拿不到总大小（进度条直接 100%），且 Range 的字节偏移与解压后的流不对应。
        if (!hasAcceptEncoding) builder.header("Accept-Encoding", ACCEPT_ENCODING_IDENTITY)
        builder.tag("OfflineTag")
        return builder.build()
    }

    fun execute(request: Request): Response {
        val call = client().newCall(request)
        inflight.add(call)
        try {
            return call.execute()
        } finally {
            inflight.remove(call)
        }
    }

    /** 打断全部在途请求（暂停 / 取消 / 全局暂停时调用）。 */
    fun cancelAll() {
        val snapshot = synchronized(inflight) { ArrayList(inflight) }
        for (call in snapshot) {
            try {
                call.cancel()
            } catch (th: Throwable) {
                AppLog.d("echo-offline-http", "cancel failed")
            }
        }
        inflight.clear()
    }

    /** 带超时拉取文本（播放列表 / 解析接口）。失败返回 null。 */
    fun fetchText(url: String, headers: Map<String, String>?): String? {
        return try {
            execute(buildRequest(url, headers)).use { response ->
                if (!response.isSuccessful) {
                    AppLog.i("echo-offline-http: " + "fetchText code=" + response.code)
                    return null
                }
                response.body?.string()
            }
        } catch (th: Throwable) {
            AppLog.i("echo-offline-http: " + "fetchText failed: " + th.message)
            null
        }
    }
}
