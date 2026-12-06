package com.zpro.avbox.offline

import com.zpro.avbox.util.AppLog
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

    private const val THREADS = 4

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
        val pool: ExecutorService = Executors.newFixedThreadPool(THREADS)
        val futures = ArrayList<Future<*>>(total)
        try {
            for (segment in parsed.segments) {
                futures.add(
                    pool.submit {
                        if (failed.get() || abort.shouldAbort()) return@submit
                        val target = File(partsDir, segment.localName)
                        var ok = target.exists() && target.length() > 0 &&
                            !OfflineContentSniff.isGarbageHead(OfflineContentSniff.sniff(target, 16))
                        // 已复用的分片不再重复上报进度（阶段 3 的起始计数里已经算过）
                        if (ok) return@submit
                        var lastCode = -1
                        var retry = 0
                        while (!ok && retry <= SEGMENT_RETRY) {
                            if (failed.get() || abort.shouldAbort()) return@submit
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
                            if (abort.shouldAbort()) return@submit
                            failed.set(true)
                            failure = OfflineFailure.SEGMENT_FAILED
                            // 401=签名/授权过期，404=分片地址失效：重新解析可能修复
                            refreshable = lastCode == 401 || lastCode == 404
                            return@submit
                        }
                        bytesCount.addAndGet(target.length())
                        val done = doneCount.incrementAndGet()
                        // 总长未知时上报已知下限，让 UI 能显示体积（并据此算百分比）
                        val known = declaredBytes.get()
                        if (!failed.get()) {
                            val estimated = if (known > 0) known else bytesCount.get()
                            listener?.onProgress(done, total, bytesCount.get(), estimated)
                        }
                    },
                )
            }
            for (future in futures) {
                while (!future.isDone) {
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
                future.get()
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

    /** 下载单个 URL 到文件，返回 HTTP 码与 Content-Length（失败 -1）。 */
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
                        }
                        output.flush()
                    }
                }
                out
            }
        } catch (th: Throwable) {
            out.code = -1
            out.contentLength = -1
            if (abort.shouldAbort()) return out
            AppLog.i("echo-offline-hls: " + "downloadFile failed: " + th.message)
            out
        }
    }
}
