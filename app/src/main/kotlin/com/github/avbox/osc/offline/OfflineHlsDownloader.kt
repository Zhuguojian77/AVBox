package com.github.avbox.osc.offline

import com.github.avbox.osc.util.AppLog
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * HLS（m3u8 + ts/fMP4）下载器：
 * - master 播放列表自动选最高码率；
 * - AES-128 加密（密钥一并下载、改写为本地相对路径、保留 IV）；
 * - `#EXT-X-MAP` init 段；
 * - 分片按序号命名，已存在且合法即跳过 → 断点续传精确到分片；
 * - 分片被 401/404 拒绝（签名短时效 / 死节点）时通知上层重新解析续传；
 * - 产物 = 本地 `index.m3u8` + `parts/`（`HlsMediaSource` 直接可播），**不再合成 MP4**。
 *
 * 不支持项以 [OfflineFailure] 返回，不写任何中文字面量。
 */
object OfflineHlsDownloader {

    fun interface AbortChecker {
        fun shouldAbort(): Boolean
    }

    fun interface ProgressListener {
        fun onProgress(segmentsDone: Int, segmentsTotal: Int, bytesDone: Long, totalBytes: Long)
    }

    class DownloadCode {
        @JvmField
        var code: Int = -1

        /** 响应 Content-Length（未知为 -1），用于估算整集总字节 */
        @JvmField
        var contentLength: Long = -1
    }

    fun interface PlaylistRefresher {
        fun refresh(): Refreshed?
    }

    class Refreshed {
        @JvmField
        var url: String = ""

        @JvmField
        var headers: Map<String, String>? = null
    }

    class Result {
        @JvmField
        var success: Boolean = false

        @JvmField
        var paused: Boolean = false

        @JvmField
        var failure: OfflineFailure? = null

        /** 本次尝试完成的分片数（失败时也有效） */
        @JvmField
        var segmentsDone: Int = 0

        /** 失败可经重新解析修复（分片 401/404 或播放列表过期） */
        @JvmField
        var refreshable: Boolean = false

        @JvmField
        var localPlaylistPath: String? = null

        @JvmField
        var totalBytes: Long = 0
    }

    /**
     * 分片并发数。
     *
     * ## 为什么取 24
     *
     * 分片很碎（真机专线：692 个分片、平均 1.2MB），每个分片都要一次完整 HTTP 往返；
     * 单分片耗时基本是「延迟 + 传输」，并发度直接决定吞吐。
     * 实测同一源：4 路 0.53MB/s、16 路 1.8MB/s（另一次波动到 0.9，受暂停打断影响）。
     * 24 路是为了继续压低长尾 —— 692 个分片里最后几十个往往拖得最久。
     *
     * ## 上限
     *
     * 受 `OfflineHttp.MAX_REQUESTS_PER_HOST` 约束，两者要一起调（见那里）。
     * 真机 Wi-Fi 是 2.4Gbps、RSSI -42，带宽不是瓶颈，瓶颈在单连接延迟。
     *
     * ## 被限流的判据
     *
     * 若日志里出现成规模的 `downloadFile failed: timeout` / `Read timed out`，
     * 或 `SEGMENT_FAILED` 集群，说明源站对单 IP 并发有限制，应回退到 16。
     * 注意区分 `interrupted` / `null`：那些是暂停打断（`pool.shutdownNow()`），不是限流。
     */
    private const val THREADS = 24

    /** 走本机回环代理时的分片并发（见 THREADS 附近的说明）。 */
    private const val HLS_THREADS_VIA_PROXY = 24

    /** 是否走本机回环代理（`127.0.0.1` / `localhost`）。 */
    private fun isLoopbackUrl(url: String): Boolean =
        url.startsWith("http://127.0.0.1") || url.startsWith("https://127.0.0.1") ||
            url.startsWith("http://localhost") || url.startsWith("https://localhost")

    /**
     * 这批分片是否都经由本机回环代理。
     *
     * 分片地址与播放列表同源（相对地址在解析阶段已拼成绝对地址），所以看首个分片即可；
     * 列表为空时按「不走代理」处理（此时没有并发可谈）。
     */
    private fun segmentsViaProxy(parsed: OfflineHlsPlaylist.ParseResult): Boolean {
        val first = parsed.segments.firstOrNull() ?: return false
        return isLoopbackUrl(first.remoteUrl)
    }

    private const val SEGMENT_RETRY = 2

    /** 单次尝试内播放列表刷新上限：防死循环烧解析接口 */
    private const val MAX_PLAYLIST_REFRESH = 3

    private const val RETRY_POLL_MS = 150L

    fun download(
        playlistUrl: String,
        headers: Map<String, String>?,
        episodeDir: File,
        abort: AbortChecker,
        listener: ProgressListener?,
        refresher: PlaylistRefresher?,
        owner: OfflineHttp.Owner?,
    ): Result {
        var url = playlistUrl
        var currentHeaders = headers
        var result = Result()
        for (refresh in 0..MAX_PLAYLIST_REFRESH) {
            result = downloadOnce(url, currentHeaders, episodeDir, abort, listener, owner)
            if (result.success || result.paused || !result.refreshable || refresher == null) return result
            if (refresh >= MAX_PLAYLIST_REFRESH || abort.shouldAbort()) {
                return if (abort.shouldAbort()) aborted(result) else result
            }
            AppLog.i("echo-offline-hls: " + "refresh playlist, done=" + result.segmentsDone)
            val fresh = refresher.refresh()
            if (fresh == null || fresh.url.isEmpty()) {
                AppLog.i("echo-offline-hls: " + "refresh failed, keep original failure")
                return result
            }
            url = fresh.url
            currentHeaders = fresh.headers
        }
        return result
    }

    private fun downloadOnce(
        playlistUrl: String,
        headers: Map<String, String>?,
        episodeDir: File,
        abort: AbortChecker,
        listener: ProgressListener?,
        owner: OfflineHttp.Owner?,
    ): Result {
        val result = Result()
        try {
            if (abort.shouldAbort()) return aborted(result)
            var playlistUrl = playlistUrl
            var content = OfflineHttp.fetchText(playlistUrl, headers, owner)
            if (abort.shouldAbort()) return aborted(result)
            if (content.isNullOrEmpty() || !content.contains(OfflineHlsPlaylist.HEADER_TAG)) {
                result.failure = OfflineFailure.PLAYLIST_FETCH_FAILED
                result.refreshable = true
                return result
            }
            if (OfflineHlsPlaylist.isMasterPlaylist(content)) {
                val child = OfflineHlsPlaylist.pickBestVariant(content, playlistUrl)
                if (child.isNullOrEmpty()) {
                    result.failure = OfflineFailure.PLAYLIST_NOT_FOUND
                    return result
                }
                playlistUrl = child
                content = OfflineHttp.fetchText(playlistUrl, headers, owner)
                if (abort.shouldAbort()) return aborted(result)
                if (content.isNullOrEmpty() || !content.contains(OfflineHlsPlaylist.HEADER_TAG)) {
                    result.failure = OfflineFailure.PLAYLIST_FETCH_FAILED
                    result.refreshable = true
                    return result
                }
            }
            return when (val outcome = OfflineHlsPlaylist.parseMedia(content, playlistUrl)) {
                is OfflineHlsPlaylist.Outcome.Fail -> {
                    result.failure = outcome.failure
                    result
                }

                is OfflineHlsPlaylist.Outcome.Ok -> downloadSegments(
                    result,
                    outcome.result,
                    episodeDir,
                    headers,
                    abort,
                    listener,
                    owner,
                )
            }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-hls", th)
            result.failure = OfflineFailure.UNKNOWN
            return result
        }
    }

    private fun downloadSegments(
        result: Result,
        parsed: OfflineHlsPlaylist.ParseResult,
        episodeDir: File,
        headers: Map<String, String>?,
        abort: AbortChecker,
        listener: ProgressListener?,
        owner: OfflineHttp.Owner?,
    ): Result {
        val partsDir = OfflineStorage.partsDir(episodeDir)

        // 1. 密钥
        for (key in parsed.keys) {
            if (abort.shouldAbort()) return aborted(result)
            val file = File(partsDir, key.localName)
            if (file.exists() && file.length() > 0) continue
            file.parentFile?.mkdirs()
            val fetch = downloadFile(key.remoteUrl, headers, file, abort, owner)
            if (abort.shouldAbort()) return aborted(result)
            if (fetch.code != 200 && fetch.code != 206) {
                result.failure = OfflineFailure.KEY_FETCH_FAILED
                return result
            }
        }

        // 2. init 段
        for (init in parsed.inits) {
            if (abort.shouldAbort()) return aborted(result)
            val file = File(partsDir, init.localName)
            if (file.exists() && file.length() > 0) continue
            file.parentFile?.mkdirs()
            val fetch = downloadFile(init.remoteUrl, headers, file, abort, owner)
            if (abort.shouldAbort()) return aborted(result)
            if (fetch.code != 200 && fetch.code != 206) {
                result.failure = OfflineFailure.INIT_SEGMENT_FAILED
                return result
            }
        }

        // 3. 分片并发下载
        val total = parsed.segments.size
        // 已有合法分片直接复用（断点续传精确到分片）：先数一遍，避免「重新下载却显示 0 进度」
        var reusedSegments = 0
        var reusedBytes = 0L
        for (segment in parsed.segments) {
            val file = File(partsDir, segment.localName)
            if (file.exists() && file.length() > 0 &&
                !OfflineContentSniff.isGarbageHead(OfflineContentSniff.sniff(file, 16))
            ) {
                reusedSegments++
                reusedBytes += file.length()
            }
        }
        if (reusedSegments > 0) {
            AppLog.i("echo-offline-hls: resume reuse=" + reusedSegments + "/" + total + " bytes=" + reusedBytes)
        }
        val doneCount = AtomicInteger(reusedSegments)
        val bytesCount = AtomicLong(reusedBytes)
        // 分片总字节：已下完的分片取实测长度，未下的取服务器给的 Content-Length，
        // 两者之和 = 已知下限。HLS 没有整集总长，只有这样才能显示「已下载 / 总体积」。
        val declaredBytes = AtomicLong(reusedBytes)
        val failed = AtomicBoolean(false)
        var failure: OfflineFailure? = null
        var refreshable = false
        // 分片并发对回环代理也不降级：okio 的 `AsyncTimeout.enter` 断言是该代理自身
        // 线程的竞态（jar 的 `online-video-pump` 读 / `NanoHttpd` 线程同一条流 `close`），
        // 真机上它在**纯 resolve 阶段**（单线程）就已出现，与分片并发度无因果关系。
        // 进程不被杀由 BootGuard.isRecoverableVendorFailure 兜底。
        //
        // 线程必须**命名 + daemon**：默认 `newFixedThreadPool` 产出的是非 daemon 的
        // `pool-N-thread-M`，崩溃日志里看不出是 HLS 分片，且会拖住进程退出。
        // 与 OfflineSegmentedDownloader / OfflineTaskManager 的写法保持一致。
        //
        // 走回环代理时降到 4 路：24 路并发同时读同一个进程内代理，会把那个已知的 okio
        // `AsyncTimeout` 竞态放大到必现（2026-12-19 23:57:50 一条 `download start type=hls`
        // 之后进程静默重启，就是这条路径）。
        val threads = if (segmentsViaProxy(parsed)) HLS_THREADS_VIA_PROXY else THREADS
        val pool: ExecutorService = Executors.newFixedThreadPool(threads) { runnable ->
            Thread(runnable, "offline-hls").apply { isDaemon = true }
        }
        val futures = ArrayList<Future<*>>(total)
        // 尚未结束的分片任务数：供等待循环用计数器轮询，避免每轮遍历 692 个 future
        val pending = AtomicInteger(0)
        try {
            for (segment in parsed.segments) {
                if (abort.shouldAbort()) break
                pending.incrementAndGet()
                futures.add(
                    pool.submit submitOne@{
                        // pending 必须无条件递减：下面有多处提前 return，漏掉任何一条都会
                        // 让等待循环永远转下去（表现为「下完了但任务不收尾」）。
                        try {
                            if (failed.get() || abort.shouldAbort()) return@submitOne
                            val target = File(partsDir, segment.localName)
                            var ok = target.exists() && target.length() > 0 &&
                                !OfflineContentSniff.isGarbageHead(OfflineContentSniff.sniff(target, 16))
                            // 已复用的分片不再重复上报进度（阶段 3 的起始计数里已经算过）
                            if (ok) return@submitOne
                            var lastCode = -1
                            var retry = 0
                            while (!ok && retry <= SEGMENT_RETRY) {
                                if (failed.get() || abort.shouldAbort()) return@submitOne
                                val fetch = downloadFile(segment.remoteUrl, headers, target, abort, owner)
                                lastCode = fetch.code
                                if (lastCode == 200 || lastCode == 206) {
                                    if (fetch.contentLength > 0) declaredBytes.addAndGet(fetch.contentLength)
                                    if (OfflineContentSniff.stripImageWrapper(target) < 0) {
                                        // HTTP 成功但内容是纯图片/网页（防盗链占位图）
                                        target.delete()
                                        lastCode = -2
                                    }
                                }
                                ok = lastCode == 200 || lastCode == 206
                                retry++
                            }
                            if (!ok) {
                                if (abort.shouldAbort()) return@submitOne
                                failed.set(true)
                                failure = OfflineFailure.SEGMENT_FAILED
                                // 401=签名/授权过期，404=分片地址失效：重新解析可能修复
                                refreshable = lastCode == 401 || lastCode == 404
                                return@submitOne
                            }
                            bytesCount.addAndGet(target.length())
                            val done = doneCount.incrementAndGet()
                            // ⚠️ 不要把 `declaredBytes` 当总长上报：它只是「已完成分片的长度之和」，
                            // 随分片推进单调增长，分母跟着长 ⇒ 百分比永远贴着 100% 乱跳
                            // （真机表现：通知进度条一开始就快满、随后来回弹）。
                            // HLS 的进度只能按**分片数**算：done/total。
                            // 总字节只作为「已知下限」传给 UI 显示体积，不参与百分比。
                            val known = declaredBytes.get()
                            if (!failed.get()) {
                                val floorBytes = if (known > 0) known else bytesCount.get()
                                listener?.onProgress(done, total, bytesCount.get(), floorBytes)
                            }
                        } finally {
                            pending.decrementAndGet()
                        }
                    },
                )
            }
            // 等全部完成。**不要逐个 future 顺序 get()**：那样第 1 个分片慢就会让后面
            // 已完成的结果白等，且每个 future 各轮询一次 150ms，长尾被放大成「下完了还在转」。
            // 用计数器而不是 `futures.any { !it.isDone }`：后者每轮要遍历全部 future
            // （692 个分片时是 692 次调用/轮），比睡眠本身还贵。
            while (pending.get() > 0) {
                if (abort.shouldAbort() || failed.get()) {
                    pool.shutdownNow()
                    result.segmentsDone = doneCount.get()
                    if (abort.shouldAbort()) return aborted(result)
                    result.failure = failure ?: OfflineFailure.SEGMENT_FAILED
                    result.refreshable = refreshable
                    return result
                }
                Thread.sleep(RETRY_POLL_MS)
            }
            // 收尾：把可能抛出的异常转成失败（分片内部已捕获，这里只是兜底）
            for (future in futures) {
                try {
                    future.get()
                } catch (ignored: Throwable) {
                    failed.set(true)
                }
            }
        } catch (th: Throwable) {
            pool.shutdownNow()
            AppLog.e("echo-offline-hls", th)
            result.segmentsDone = doneCount.get()
            result.failure = OfflineFailure.SEGMENT_FAILED
            return result
        } finally {
            pool.shutdown()
        }
        if (failed.get()) {
            result.segmentsDone = doneCount.get()
            result.failure = failure ?: OfflineFailure.SEGMENT_FAILED
            result.refreshable = refreshable
            return result
        }
        if (abort.shouldAbort()) return aborted(result)

        // 4. 写本地 index.m3u8
        val playlistFile = File(episodeDir, OfflineStorage.LOCAL_PLAYLIST)
        try {
            FileOutputStream(playlistFile).use { output ->
                output.write(parsed.rewritten.toByteArray(Charsets.UTF_8))
                output.flush()
            }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-hls", th)
            result.failure = OfflineFailure.STORAGE_UNAVAILABLE
            return result
        }

        // 5. 落盘完成：本地 index.m3u8 + parts 就是可播产物，不再额外拼一份整文件
        //    （拼接只服务 MP4 合成，合成已移除 ⇒ 拼了纯属双倍占盘）
        result.success = true
        result.localPlaylistPath = playlistFile.absolutePath
        result.totalBytes = OfflineStorage.dirSize(episodeDir)
        result.segmentsDone = doneCount.get()
        return result
    }

    private fun aborted(result: Result): Result {
        result.paused = true
        return result
    }

    /**
     * 下载单个 URL 到文件，返回 HTTP 码与 Content-Length（失败 -1）。
     *
     * ⚠️ **失败时必须删掉残片**。截断的 ts 分片头几个字节仍是合法的 TS 同步字节，
     * `OfflineContentSniff.isGarbageHead` 认不出来 ⇒ 下次续传会把它当「已下载完成」
     * 直接复用，产物中间少了一段音频/视频（真机表现：下完能播但有卡顿/爆音，
     * 且永远不会自愈）。断点续传的粒度是**整个分片**，半截分片必须丢弃重下。
     */
    private fun downloadFile(
        url: String,
        headers: Map<String, String>?,
        target: File,
        abort: AbortChecker,
        owner: OfflineHttp.Owner?,
    ): DownloadCode {
        val out = DownloadCode()
        return try {
            OfflineHttp.execute(OfflineHttp.buildRequest(url, headers), owner).use { response ->
                out.code = response.code
                if (!response.isSuccessful) return out
                val body = response.body ?: return out
                out.contentLength = body.contentLength()
                target.parentFile?.mkdirs()
                var written = 0L
                body.byteStream().use { stream ->
                    FileOutputStream(target).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (abort.shouldAbort()) {
                                out.code = -1
                                return out
                            }
                            val read = stream.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            written += read
                        }
                        output.flush()
                    }
                }
                // 声明了长度就必须收满：收不满说明连接中途断了，落盘的是残片
                if (out.contentLength > 0 && written != out.contentLength) {
                    AppLog.i("echo-offline-hls: short segment want=" + out.contentLength
                            + " got=" + written)
                    out.code = -1
                    target.delete()
                    return out
                }
                out
            }
        } catch (th: Throwable) {
            out.code = -1
            out.contentLength = -1
            if (abort.shouldAbort()) {
                // 暂停不是失败：残片留着也无用（下次必然重下整片），一并清掉避免被误复用
                target.delete()
                return out
            }
            AppLog.i("echo-offline-hls: " + "downloadFile failed: " + th.message)
            target.delete()
            out
        }
    }
}
