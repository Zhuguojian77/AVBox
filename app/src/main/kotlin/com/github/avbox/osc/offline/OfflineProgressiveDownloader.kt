package com.github.avbox.osc.offline

import com.github.avbox.osc.util.AppLog
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.PushbackInputStream

/**
 * 渐进式（mp4/mkv/ts/flv…）单文件下载器，支持 Range 断点续传。
 *
 * 与参考实现的一处必要增强：响应体其实是 m3u8 播放列表（伪装直链）时回传
 * [Result.playlistContent]，让上层转 HLS 流水线重新下载。
 */
object OfflineProgressiveDownloader {

    fun interface AbortChecker {
        fun shouldAbort(): Boolean
    }

    fun interface ProgressListener {
        fun onProgress(downloadedBytes: Long, totalBytes: Long)
    }

    class Result {
        @JvmField
        var success: Boolean = false

        @JvmField
        var paused: Boolean = false

        @JvmField
        var restart: Boolean = false

        /** 内容实为 m3u8 播放列表（URL 不带 .m3u8 的伪装直链） */
        @JvmField
        var playlistContent: Boolean = false

        @JvmField
        var failure: OfflineFailure? = null

        @JvmField
        var localFilePath: String? = null

        @JvmField
        var totalBytes: Long = 0
    }

    private const val BUFFER_SIZE = 64 * 1024

    private const val PROGRESS_INTERVAL_MS = 500L

    /** 超过这个体积就不再当成播放列表探测 */
    private const val MAX_PLAYLIST_PROBE_BYTES = 4L * 1024 * 1024

    /** 续传前读多少字节判断文件头 */
    private const val RESUME_PROBE_BYTES = 4096

    /** 播放列表探测最多读多少字节（`#EXTM3U` 判定只需开头几个字节） */
    private const val PLAYLIST_PROBE_BYTES = 16

    private const val CONTENT_RANGE = "Content-Range"

    /**
     * 服务端起点相对请求起点的可容忍偏移。
     *
     * 真机夸父盘恒定回 `N+8`；正常「错位」是代理串流导致的 MB 级偏差（见
     * [alignedStart]）。取 64KB 足以区分这两类，又不会放过真正的错位。
     */
    private const val RANGE_START_TOLERANCE = 64L * 1024L

    fun download(
        url: String,
        headers: Map<String, String>?,
        target: File,
        abort: AbortChecker,
        listener: ProgressListener?,
        owner: OfflineHttp.Owner?,
    ): Result {
        val existing = if (target.exists() && target.length() > 0) target.length() else 0L
        // 续传前提:已有部分必须本身是「可识别容器的开头」。
        // 残片(例如上次只写了 8 字节)如果拿来当续传基底,会发出 `Range: bytes=8-`,
        // 于是从第 8 字节开始的数据被覆盖写入 ⇒ 产物永久缺头,播放器认不出
        // (真机症状:体积与集名完全对得上,但 MP4 的 `ftyp` box 没了,所有解封装器都读不了)。
        // gzip 压缩流同样不可续传(Range 偏移与压缩流不对应),一并清掉重下。
        val appendable = existing > 0 && isResumablePrefix(target)
        if (existing > 0 && !appendable) {
            AppLog.i("echo-offline-prog: drop unusable prefix bytes=" + existing)
            target.delete()
        }
        val resumeFrom = if (appendable) existing else 0L
        // 最多清零重下一次：再次 416 直接失败，防「Range 越界 → 416 → 重试」死循环
        for (attempt in 0 until 2) {
            val from = if (attempt == 0) resumeFrom else 0L
            val result = downloadOnce(url, headers, target, abort, listener, from, owner)
            if (result.restart) continue
            return result
        }
        val failed = Result()
        failed.failure = OfflineFailure.HTTP_FAILED
        return failed
    }

    private fun downloadOnce(
        url: String,
        headers: Map<String, String>?,
        target: File,
        abort: AbortChecker,
        listener: ProgressListener?,
        downloaded: Long,
        owner: OfflineHttp.Owner?,
    ): Result {
        val result = Result()
        if (abort.shouldAbort()) {
            result.paused = true
            return result
        }
        try {
            OfflineHttp.execute(OfflineHttp.buildRequest(url, headers, downloaded, true), owner).use { response ->
                if (response.code == 416) {
                    val total = totalFromContentRange(response.header(CONTENT_RANGE))
                    if (total >= 0 && downloaded >= total) {
                        result.success = true
                        result.totalBytes = maxOf(total, target.length())
                        result.localFilePath = target.absolutePath
                    } else {
                        result.restart = true
                    }
                    return result
                }
                if (!response.isSuccessful) {
                    result.failure = OfflineFailure.HTTP_FAILED
                    return result
                }
                val body = response.body
                if (body == null) {
                    result.failure = OfflineFailure.HTTP_FAILED
                    return result
                }
                val range = response.header(CONTENT_RANGE)
                val contentLength = body.contentLength()
                // 请求 `Range: bytes=N-` 后必须核对服务器实际返回的起点。不一致说明服务端
                // 没有按请求给数据（典型:有状态的本地代理按自己的游标发），按 N 写会错位
                // ⇒ 产物缺头且不报错。
                // 首次请求（N=0）同样要校验：服务端从 8 之类的位置开始发就是坏数据。
                // 但**小偏移**要容忍并按服务端起点写：夸父盘对任何 N 都回 N+8，严格相等会
                // 让每次续传都 restart（真机症状：暂停→继续从 0 重下）。见 [alignedStart]。
                var alignedFrom = downloaded
                // 服务端起点比请求点多出来、但仍在容差内的字节数：这些字节要**丢弃**，
                // 不能用来写，否则产物整体后移（见 [alignedStart]）。
                var skipBytes = 0L
                if (response.code == 206) {
                    val start = alignedStart(downloaded, range)
                    if (start < 0) {
                        AppLog.i("echo-offline-prog: range start mismatch want=" + downloaded +
                            " got=" + totalFromRangeStart(range))
                        result.restart = true
                        return result
                    }
                    if (start != downloaded) {
                        skipBytes = start - downloaded
                        AppLog.i("echo-offline-prog: range start drift want=" + downloaded +
                            " got=" + start + ", skip=" + skipBytes)
                    }
                } else if (range != null) {
                    // 200 却带 Content-Range：起点必须是 0，否则说明服务端从中间开始发，
                    // 按整份写入会得到一个缺头的文件
                    val start = totalFromRangeStart(range)
                    if (start > 0) {
                        AppLog.i("echo-offline-prog: full response starts at " + start + ", restart")
                        result.restart = true
                        return result
                    }
                }
                // 总长的唯一可靠来源是 `Content-Range`（chunked 响应的 contentLength 恒为 -1）。
                // 不能只看状态码:实测有的源对 `Range: bytes=0-` 回 **200** 却仍带完整的
                // `Content-Range: bytes 0-164072514/164072515`，按 200 处理就会丢总长 ⇒
                // 进度条全程无百分比（暂停续传改走 206 才有，正是现场症状）。
                val rangeTotal = totalFromContentRange(range)
                var totalBytes: Long
                // 写入起点始终是 `downloaded`：服务端多出来的那几字节在上面用 skipBytes
                // 丢掉，文件才是连续追加的、不产生空洞。`alignedFrom` 只用于算总长。
                var append = downloaded
                if (response.code == 206) {
                    totalBytes = when {
                        rangeTotal > 0 -> rangeTotal
                        contentLength > 0 -> alignedFrom + contentLength
                        else -> -1L
                    }
                } else {
                    // 200 表示服务端从头给整份；但若它同时给了 Content-Range，用其中的总长
                    append = 0
                    totalBytes = when {
                        rangeTotal > 0 -> rangeTotal
                        contentLength > 0 -> contentLength
                        else -> -1L
                    }
                }
                if (append > 0 && totalBytes > 0 && append >= totalBytes && target.exists()) {
                    // 已下满：跳过下载直接成功，由上层走合并/收尾
                    result.success = true
                    result.totalBytes = maxOf(totalBytes, target.length())
                    result.localFilePath = target.absolutePath
                    return result
                }
                // 探测与写入必须共用**同一个**流：PushbackInputStream 的缓冲区是实例私有的，
                // 若在探测里临时包一层、把字节 unread 到那个临时包装流,后续 write 读原始流时
                // 字节已经丢了(每轮稳定少 16 字节 ⇒ 产物缺 ftyp 头)。
                val stream = PushbackInputStream(body.byteStream(), PLAYLIST_PROBE_BYTES)
                // 每次响应的关键信息留档：定位「产物缺头」时必须知道服务端到底回了什么
                AppLog.i("echo-offline-prog: resp code=" + response.code +
                    " reqFrom=" + downloaded +
                    " range=" + (range ?: "-") +
                    " contentLength=" + contentLength +
                    " total=" + totalBytes)
                // 直链实际返回 m3u8：删掉误存文件，交给上层转 HLS
                if (append == 0L && isPlaylistResponse(stream, totalBytes)) {
                    target.delete()
                    result.playlistContent = true
                    return result
                }
                // 服务端多回了开头那几字节（容差内的小偏移）：丢弃后再按 append 追加，
                // 文件才是连续的。放在播放列表探测之后，避免白丢一段影响嗅探。
                if (skipBytes > 0L && !skipFully(stream, skipBytes)) {
                    AppLog.i("echo-offline-prog: skip drift bytes failed want=" + skipBytes)
                    result.failure = OfflineFailure.HTTP_FAILED
                    return result
                }
                val written = write(stream, target, append, abort, listener, totalBytes)
                if (written == null) {
                    result.failure = OfflineFailure.HTTP_FAILED
                    return result
                }
                if (abort.shouldAbort()) {
                    result.paused = true
                    // 总量未知就写 0：把「已下多少」当总量会让续传后的进度条直接 100%
                    result.totalBytes = if (totalBytes > 0) totalBytes else 0L
                    return result
                }
                result.success = true
                result.totalBytes = if (totalBytes > 0) totalBytes else written
                result.localFilePath = target.absolutePath
                return result
            }
        } catch (th: Throwable) {
            AppLog.i("echo-offline-prog: " + "download failed: " + th.message)
            if (abort.shouldAbort()) {
                result.paused = true
            } else {
                result.failure = OfflineFailure.HTTP_FAILED
            }
            return result
        }
    }

    /**
     * 已落盘的部分能不能作为续传基底。
     *
     * 判据 = 文件头必须落在已知容器的合法起点上：只有从**第 0 字节**开始的完整容器头
     * 才能证明这份残片是从头写的。任何「缺头」的残片都不许续传 —— 否则会从错误偏移
     * 继续写，产出永久损坏的文件。
     */
    private fun isResumablePrefix(target: File): Boolean {
        val head = OfflineContentSniff.sniff(target, RESUME_PROBE_BYTES)
        if (head.size < 16) return false
        if (OfflineContentSniff.isGzipHead(head)) return false
        if (OfflineContentSniff.isM3u8(head) || OfflineContentSniff.isHtml(head)) return false
        return OfflineContentSniff.detectContainer(head) != null
    }

    /**
     * 响应开头是不是 `#EXTM3U`（伪装成直链的播放列表）。
     *
     * 调用方必须传 `PushbackInputStream`：探测会读走开头几个字节，靠 `unread` 还回去，
     * 后续 `write` 才能拿到完整内容。`ResponseBody.byteStream()` **不保证支持 mark/reset**，
     * 早先用 mark/reset 的做法在复位失败时会静默丢字节（真机:每轮少 16 字节、MP4 缺 ftyp 头）。
     */
    internal fun isPlaylistResponse(stream: PushbackInputStream, totalBytes: Long): Boolean {
        if (totalBytes > MAX_PLAYLIST_PROBE_BYTES) return false
        return try {
            val buffer = ByteArray(PLAYLIST_PROBE_BYTES)
            val read = stream.read(buffer)
            if (read <= 0) return false
            // 无论是不是播放列表，读到的字节都必须还回去
            stream.unread(buffer, 0, read)
            buffer.copyOf(read).toString(Charsets.UTF_8).trimStart('\uFEFF').startsWith("#EXTM3U")
        } catch (th: Throwable) {
            false
        }
    }

    /** @return 目标文件当前总长；null 表示写入失败 */
    private fun write(
        stream: InputStream,
        target: File,
        appendFrom: Long,
        abort: AbortChecker,
        listener: ProgressListener?,
        totalBytes: Long,
    ): Long? {
        var written = appendFrom
        try {
            if (appendFrom == 0L && target.exists()) target.delete()
            FileOutputStream(target, appendFrom > 0).use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                var lastNotify = 0L
                while (true) {
                    if (abort.shouldAbort()) return written
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    written += read
                    val now = System.currentTimeMillis()
                    if (listener != null && now - lastNotify > PROGRESS_INTERVAL_MS) {
                        lastNotify = now
                        // 总量未知时上报 0（= 只有已下载量），不能拿已下载量冒充总量
                        listener.onProgress(written, if (totalBytes > 0) totalBytes else 0L)
                    }
                }
                output.flush()
            }
            listener?.onProgress(written, if (totalBytes > 0) totalBytes else 0L)
            return written
        } catch (th: Throwable) {
            AppLog.i("echo-offline-prog: " + "write failed: " + th.message)
            return null
        }
    }

    /**
     * 从流里精确丢弃 [count] 字节。
     *
     * 用于服务端回起点比请求点多出几字节的场景（见 [alignedStart]）：这些字节不属于
     * 目标偏移位置，必须跳过而不是写入，否则产物整体后移。
     * `InputStream.skip` 允许提前返回，所以这里循环直到丢满或流结束。
     *
     * @return 是否丢弃了完整的 [count] 字节
     */
    private fun skipFully(stream: InputStream, count: Long): Boolean {
        var remaining = count
        val buffer = ByteArray(BUFFER_SIZE.coerceAtMost(remaining.toInt().coerceAtLeast(1)))
        while (remaining > 0L) {
            val step = stream.skip(remaining)
            if (step > 0L) {
                remaining -= step
                continue
            }
            // skip 返回 0：退回读一次，读不出来说明流提前结束
            val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read <= 0) return false
            remaining -= read
        }
        return true
    }

    /** 取 `Content-Range: bytes 0-164072514/164072515` 里的总长 164072515；解析不出返回 -1。 */
    fun totalFromContentRange(header: String?): Long {
        if (header == null) return -1
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash == header.length - 1) return -1
        return header.substring(slash + 1).trim().toLongOrNull() ?: -1
    }

    /** 取 `Content-Range: bytes 100-199/1000` 里的起点 100；解析不出返回 -1。 */
    fun totalFromRangeStart(header: String?): Long {
        if (header == null) return -1
        val body = header.substringAfter("bytes", header).trim()
        val start = body.substringBefore('-').trim()
        return start.toLongOrNull() ?: -1
    }

    /**
     * 服务端回的起点是否与请求的 [wanted] 一致（续传时容忍 [RANGE_START_TOLERANCE]）。
     *
     * 为什么不能要求严格相等：2026-12 真机夸父盘对 `Range: bytes=N-` 恒定回
     * `N+8`（`Content-Range: bytes N+8-…`，实测 N=19361792 → 19361800）。
     * 严格相等会一直判「错位」⇒ `restart` ⇒ 每次「暂停→继续」都从头下，
     * 已下载的几十 MB 全部作废（用户看到的正是「继续后进度回到 0」）。
     *
     * ⚠️ **首次请求（[wanted] == 0）不适用容差**：服务端从 8 之类的非零位置开始发，
     * 意味着文件头（ftyp/ID3 等）整段缺失，必须照旧判错位重来 —— 这正是原注释
     * 「首次请求同样要校验」要守住的东西。
     *
     * 容差取 64KB 的理由：正常错位是「服务端从完全不同的位置发」（典型是进程内代理
     * 按自己的游标发另一集的内容），偏差是 MB 级以上；而这类固定小偏移只有几字节。
     *
     * @return 实际应采用的写入起点；服务端起点不可解析、或超出容差时返回 -1
     */
    fun alignedStart(wanted: Long, header: String?): Long {
        val start = totalFromRangeStart(header)
        if (start < 0) return wanted
        if (start == wanted) return wanted
        if (wanted <= 0L) return -1L
        val drift = kotlin.math.abs(start - wanted)
        return if (drift <= RANGE_START_TOLERANCE) start else -1L
    }
}
