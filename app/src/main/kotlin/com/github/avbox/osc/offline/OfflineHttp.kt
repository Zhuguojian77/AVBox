package com.github.avbox.osc.offline

import com.github.avbox.osc.net.HttpClients
import com.github.avbox.osc.util.AppLog
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * 离线下载的 HTTP 层：复用项目 OkHttp 客户端，统一默认 UA，并登记在途请求，
 * 让「暂停 / 取消」能立刻打断阻塞中的连接（不能等它自然超时）。
 *
 * ⚠️ **取消必须按所有者收窄**：多集并发下载时，`cancelAll()` 会把别的剧/别的集的
 * 任务一起打断（表现为「暂停 A 剧，B 剧也停了」）。所以每个请求都带 [Owner]，
 * 暂停/取消只清理该组或该集的在途 Call。
 */
object OfflineHttp {

    // i18n: keep —— HTTP 头值
    private const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    // i18n: keep —— HTTP 头值：取原始字节，禁掉透明 gzip
    private const val ACCEPT_ENCODING_IDENTITY = "identity"

    /** 在途请求的归属：一集（[episodeId]）+ 它所属的剧（[groupKey]）。 */
    data class Owner(val groupKey: String, val episodeId: Int)

    private val inflight: MutableSet<Call> = Collections.synchronizedSet(HashSet())

    /** owner -> 该集当前在途的 Call（HLS 分片并发时会有多条） */
    private val byOwner = ConcurrentHashMap<Owner, MutableSet<Call>>()

    /**
     * 离线下载专用的单主机并发上限。
     *
     * 不复用宿主 `itvClient` 的 `Dispatcher`：它被设成 `maxRequestsPerHost = 10`
     * （`HttpClients.init`，为播放/搜索留的余量），而离线 HLS 的分片**全部**发往同一个
     * 主机（要么源站，要么 `127.0.0.1:9978` 的进程内代理），会直接排在 10 之后
     * —— 表现为「并发调到 16 但吞吐不动」。
     *
     * 取 32 而不是正好等于 `THREADS`：给「分片请求 + 偶发的 m3u8/探针请求」留余量。
     * 分片并发本身是 `OfflineHlsDownloader.THREADS`（24）/
     * `OfflineSegmentedDownloader.PARALLEL_SEGMENTS`（16），同一时刻只会有一路在跑
     * （全局单集串行），所以 32 够用且不会失控。
     *
     * ⚠️ 与 `OfflineHlsDownloader.THREADS` 是**联动**的：调大那个必须同时调大这里，
     * 否则并发会被这一层悄悄截断，看起来「改了没效果」。
     *
     * 副作用是有意的：离线下载不再占用播放侧的并发额度，播放/搜索不会被下载挤掉。
     */
    private const val MAX_REQUESTS_PER_HOST = 32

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
            // 独立 Dispatcher：与播放侧隔离，否则共享的 maxRequestsPerHost 会把并发卡在 10
            val dispatcher = Dispatcher().apply {
                maxRequests = MAX_REQUESTS_PER_HOST * 2
                maxRequestsPerHost = MAX_REQUESTS_PER_HOST
            }
            val created = base.newBuilder()
                .dispatcher(dispatcher)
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

    fun execute(request: Request, owner: Owner?): Response {
        val call = client().newCall(request)
        inflight.add(call)
        if (owner != null) {
            byOwner.getOrPut(owner) { Collections.synchronizedSet(HashSet()) }.add(call)
        }
        try {
            return call.execute()
        } finally {
            inflight.remove(call)
            if (owner != null) {
                val calls = byOwner[owner]
                if (calls != null) {
                    calls.remove(call)
                    if (calls.isEmpty()) byOwner.remove(owner, calls)
                }
            }
        }
    }

    /** 只打断某一集的在途请求（单集暂停/取消）。 */
    fun cancelEpisode(episodeId: Int) {
        val snapshot = ArrayList<Call>()
        for ((owner, calls) in byOwner) {
            if (owner.episodeId != episodeId) continue
            synchronized(calls) { snapshot.addAll(calls) }
        }
        cancelCalls(snapshot)
        byOwner.keys.removeAll { it.episodeId == episodeId }
    }

    /** 只打断某一部剧（该组全部集）的在途请求。 */
    fun cancelGroup(groupKey: String) {
        val snapshot = ArrayList<Call>()
        for ((owner, calls) in byOwner) {
            if (owner.groupKey != groupKey) continue
            synchronized(calls) { snapshot.addAll(calls) }
        }
        cancelCalls(snapshot)
        byOwner.keys.removeAll { it.groupKey == groupKey }
    }

    /** 打断全部在途请求（仅「清空全部缓存」这类全量操作使用）。 */
    fun cancelAll() {
        val snapshot = synchronized(inflight) { ArrayList(inflight) }
        cancelCalls(snapshot)
        inflight.clear()
        byOwner.clear()
    }

    private fun cancelCalls(calls: List<Call>) {
        for (call in calls) {
            try {
                call.cancel()
            } catch (th: Throwable) {
                AppLog.d("echo-offline-http", "cancel failed")
            }
        }
    }

    /** 带超时拉取文本（播放列表 / 解析接口）。失败返回 null。 */
    fun fetchText(url: String, headers: Map<String, String>?, owner: Owner?): String? {
        return try {
            execute(buildRequest(url, headers), owner).use { response ->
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
