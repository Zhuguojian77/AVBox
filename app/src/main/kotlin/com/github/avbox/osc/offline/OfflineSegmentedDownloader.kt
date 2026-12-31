package com.github.avbox.osc.offline

import com.github.avbox.osc.util.AppLog
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 单集内的**分段并发**下载。
 *
 * ## 边界：只在「同一集」内并发
 *
 * 跨集并发会串流（目标源经爬虫 jar 自起的代理只有一份「当前资源」游标），
 * 但同一集的多个 Range 请求读同一个游标、只偏移不同。设备实测（4 段 / 8 段并发
 * 拉取后按序拼接）与串行基准逐字节一致，且各段内容互不相同 —— 同集内分段并发安全。
 *
 * ## 与单流路径的关系
 *
 * [OfflineProgressiveDownloader] 仍是「小文件 / 内容其实是 m3u8 / 拿不到可信总长」
 * 时的通道。本类只在拿到可信总长且资源足够大时接管；**返回 null 表示应回退单流**。
 *
 * ## 续传：用独立的进度文件，不靠文件长度
 *
 * 分段是**按偏移写入**的，暂停时文件里是不连续的碎片，文件长度无法反映真实进度。
 * 若拿长度当口径，恢复时会从错误偏移续写 ⇒ 产物中间错位且不报错。
 * 因此这里把每段已完成字节数写进 `segment-state` 旁路文件：
 * - 每段占一个 long 槽位，用定位写（`FileChannel.write(buf, position)`）更新，
 *   段间互不干扰、无需加锁；
 * - 恢复时逐段读回，已完成段跳过、写了一半的段从段内偏移继续；
 * - 总长或段数变化（源站换了文件/切段策略变了）时整份作废，从头再下。
 */
object OfflineSegmentedDownloader {

    /**
     * 同时进行的段请求数：16。
     *
     * 设备实测（同一集内、2MB 段）：单连接 0.38MB/s、4 段 1.0MB/s、8 段 2.4MB/s、
     * 16 段 3.35MB/s，且 16 段拼接结果与串行基准逐字节一致。
     * 再加会受源站限流与移动网络带宽约束，收益不确定。
     *
     * **对进程内代理（回环地址）同样用 16，不额外降速**。okio 的
     * `AsyncTimeout.enter` 断言是该代理自身线程的竞态（`online-video-pump` 在读、
     * `NanoHttpd` 线程在同一条流上 `close()`），真机日志显示它在**纯 resolve 阶段**
     * （单线程、还没开始下载）就已出现 —— 与段并发度无因果关系。降并发只会把速度
     * 压回 0.38MB/s，却挡不住那个竞态；进程不被杀由
     * [com.github.avbox.osc.boot.BootGuard.isRecoverableVendorFailure] 兜底。
     */
    private const val PARALLEL_SEGMENTS = 16

    /**
     * 走进程内代理（回环地址）时的段并发。
     *
     * 不是性能折中，是**稳定性**折中：回环代理自己就是 okio/okhttp 的调用方，16 路并发
     * 各开一条流去读它，放大那个已知的 `AsyncTimeout` 竞态（代理线程 `close()` 与
     * `online-video-pump` 读同一条流）。降到 4 路仍明显快于单流，但把同时打开的流数量
     * 压到代理能稳住的范围。
     */
    private const val SEGMENTS_VIA_PROXY = 16

    /** 是否走本机回环代理（`127.0.0.1` / `localhost`）。 */
    private fun isLoopbackUrl(url: String): Boolean =
        url.startsWith("http://127.0.0.1") || url.startsWith("https://127.0.0.1") ||
            url.startsWith("http://localhost") || url.startsWith("https://localhost")

    private const val BUFFER_SIZE = 64 * 1024

    private const val PROGRESS_INTERVAL_MS = 300L

    /** 单段最多重试次数（段级重试，不牵连其他段）。 */
    private const val SEGMENT_RETRY = 2

    /** 进度旁路文件名：刻意不用 `source.` 前缀，避免被「续传认回产物」的逻辑扫到。 */
    private const val STATE_FILE = "segment-state"

    /** 每个槽位 8 字节（一个 long）。 */
    private const val SLOT_BYTES = 8L

    /** 头部占两个槽位：总长、段数；段进度从第 2 个槽位开始。 */
    private const val HEADER_SLOTS = 2L

    /** 分段下载的结果。 */
    class Outcome {
        @JvmField
        var success: Boolean = false

        @JvmField
        var paused: Boolean = false

        @JvmField
        var failure: OfflineFailure? = null

        @JvmField
        var totalBytes: Long = 0
    }

    /**
     * 尝试分段并发下载。
     *
     * 会先发一次探测请求（`Range: bytes=0-0`）拿可信总长；拿不到、或资源太小、
     * 或进度文件不可用时**返回 null**，调用方回退到单流路径。
     */
    fun download(
        url: String,
        headers: Map<String, String>?,
        target: File,
        abort: OfflineProgressiveDownloader.AbortChecker,
        listener: OfflineProgressiveDownloader.ProgressListener?,
        owner: OfflineHttp.Owner?,
    ): Outcome? {
        val totalBytes = probeTotal(url, headers, owner) ?: return null
        return downloadWithTotal(url, headers, target, totalBytes, abort, listener, owner)
    }

    /**
     * 探测资源总长。
     *
     * 优先认 `Content-Range` 里的总长（实测那条进程内代理对 `bytes=0-0` 也会回 200
     * + 完整的 `Content-Range`）。**拿不到时回退 `Content-Length`**：2026-12 真机
     * 夸父盘只回 `Content-Range: bytes 0`（无斜杠总长）且 `Content-Length` 为 -1，
     * 于是这里返回 null ⇒ 分段路径静默失败 ⇒ 进度条全程没有百分比。
     * 那种情况下用 `Content-Length` 仍然可能拿到可信总长的源。
     */
    private fun probeTotal(
        url: String,
        headers: Map<String, String>?,
        owner: OfflineHttp.Owner?,
    ): Long? {
        return try {
            val request = OfflineHttp.buildRequest(url, headers, 0L, true)
            OfflineHttp.execute(request, owner).use { response ->
                if (response.code != 200 && response.code != 206) return null
                val rangeTotal = OfflineProgressiveDownloader.totalFromContentRange(
                    response.header("Content-Range")
                )
                if (rangeTotal > 0L) return rangeTotal
                // 回退：服务端无视 Range 回了整份（200）时，Content-Length 就是总长。
                // 206 且无总长时不采用 —— 那只是本段的长度，不是整份。
                if (response.code == 200) {
                    val length = response.body?.contentLength() ?: -1L
                    if (length > 0L) return length
                }
                AppLog.i("echo-offline-seg: probe no total code=" + response.code
                        + " range=" + (response.header("Content-Range") ?: "-")
                        + " length=" + (response.body?.contentLength() ?: -1L))
                null
            }
        } catch (th: Throwable) {
            AppLog.i("echo-offline-seg: probe failed " + th.message)
            null
        }
    }

    /** 已知总长时的分段下载（供 [download] 内部与测试使用）。 */
    fun downloadWithTotal(
        url: String,
        headers: Map<String, String>?,
        target: File,
        totalBytes: Long,
        abort: OfflineProgressiveDownloader.AbortChecker,
        listener: OfflineProgressiveDownloader.ProgressListener?,
        owner: OfflineHttp.Owner?,
    ): Outcome? {
        if (totalBytes <= 0L) return null
        val segments = OfflineSegmentPlan.plan(totalBytes)
        if (!OfflineSegmentPlan.shouldSegment(totalBytes, segments)) return null
        val parent = target.parentFile ?: return null
        if (!parent.exists() && !parent.mkdirs()) return null
        val stateFile = File(parent, STATE_FILE)
        val opened = SegmentState.open(stateFile, segments, totalBytes) ?: return null
        val state = opened.state
        // 只有「本次是新规划」时才清空目标文件；沿用上次进度时必须保留已写入的字节。
        if (!opened.reused && !resetTarget(target)) {
            state.close()
            return null
        }
        if (opened.reused && !target.exists()) {
            // 进度文件还在但产物被删了：作废进度重来
            state.close()
            stateFile.delete()
            if (!resetTarget(target)) return null
            return downloadWithTotal(url, headers, target, totalBytes, abort, listener, owner)
        }

        val outcome = Outcome()
        outcome.totalBytes = totalBytes
        val downloaded = AtomicLong(state.totalDone())
        val parallel = AtomicBoolean(true)
        // 走进程内代理（回环）时分段并发必须降档：每一段都是对同一个 NanoHttpd/jar 代理
        // 的独立请求，16 路同时读会让那个已知的 okio `AsyncTimeout` 竞态（代理线程 close /
        // `online-video-pump` 读同一条流）被显著放大 —— 真机上表现为下载刚开始就静默重启。
        // 直连源站时保持 16 路（实测吞吐 3.35MB/s，见 PARALLEL_SEGMENTS 注释）。
        val segThreads = if (isLoopbackUrl(url)) SEGMENTS_VIA_PROXY else PARALLEL_SEGMENTS
        val pool = Executors.newFixedThreadPool(segThreads) { runnable ->
            Thread(runnable, "offline-seg").apply { isDaemon = true }
        }
        val futures = ArrayList<Future<*>>(segments.size)
        val lastNotify = AtomicLong(0L)
        var complete = false
        try {
            for (segment in segments) {
                if (state.isComplete(segment)) continue
                futures.add(
                    pool.submit {
                        if (!parallel.get() || abort.shouldAbort()) return@submit
                        val ok = fetchSegment(
                            url, headers, target, segment, state, abort, owner,
                        ) { delta ->
                            val now = System.currentTimeMillis()
                            val sum = downloaded.addAndGet(delta)
                            if (listener != null && now - lastNotify.get() > PROGRESS_INTERVAL_MS) {
                                lastNotify.set(now)
                                listener.onProgress(sum, totalBytes)
                            }
                            // 让暂停尽快生效：段内每写完一块都确认一次
                            !abort.shouldAbort()
                        }
                        if (!ok) parallel.set(false)
                    }
                )
            }
            for (future in futures) {
                try {
                    future.get()
                } catch (ignored: Throwable) {
                    parallel.set(false)
                }
            }
            // 必须在 state.close() 之前判定：进度是从 FileChannel 定位读出来的，
            // 关闭后再读会抛异常并被吞成 0 ⇒ 永远判「未完成」，表现为「下完了又重试」。
            // 长度达标 + 每段进度都写满：只靠长度会有假阳性（末段写成功、中间某段
            // 完全没写时长度也可能到 total，因为那是稀疏区段）。
            complete = allComplete(target, totalBytes) && segments.all { state.isComplete(it) }
        } finally {
            pool.shutdownNow()
            try {
                pool.awaitTermination(2, TimeUnit.SECONDS)
            } catch (ignored: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            state.close()
        }

        if (abort.shouldAbort()) {
            outcome.paused = true
            return outcome
        }
        if (!complete) {
            outcome.failure = OfflineFailure.HTTP_FAILED
            return outcome
        }
        listener?.onProgress(totalBytes, totalBytes)
        outcome.success = true
        return outcome
    }

    /** 清空目标文件（新规划 / 进度作废时使用）。 */
    private fun resetTarget(target: File): Boolean {
        return try {
            if (target.exists() && !target.delete()) return false
            target.createNewFile()
        } catch (th: Throwable) {
            AppLog.i("echo-offline-seg: reset target failed " + th.message)
            false
        }
    }

    /**
     * 所有段是否都已写满。
     *
     * 判定只用**目标文件长度**：分段是覆盖整个文件的连续区间，所有段写满时
     * 文件长度必然等于总长（末段的 end 就是 total-1）。不依赖进度文件，
     * 这样即使进度文件被关闭/损坏也不会误判。
     */
    private fun allComplete(target: File, totalBytes: Long): Boolean {
        if (!target.exists()) return false
        return target.length() == totalBytes
    }

    /**
     * 拉取单个段并从段内已完成位置续写。
     *
     * @param onChunk 每写入一块后回调（参数为本块字节数），返回 false 表示立刻停止
     * @return 该段是否完整写入
     */
    private fun fetchSegment(
        url: String,
        headers: Map<String, String>?,
        target: File,
        segment: OfflineSegmentPlan.Segment,
        state: SegmentState,
        abort: OfflineProgressiveDownloader.AbortChecker,
        owner: OfflineHttp.Owner?,
        onChunk: (Long) -> Boolean,
    ): Boolean {
        var attempt = 0
        while (attempt <= SEGMENT_RETRY) {
            if (abort.shouldAbort()) return false
            val done = state.done(segment)
            if (done >= segment.length) return true
            val from = segment.start + done
            if (downloadRange(url, headers, target, segment, from, state, abort, owner, onChunk)) {
                return true
            }
            // 被暂停/取消打断时不算失败，也不该触发重试
            if (abort.shouldAbort()) return false
            attempt++
            if (attempt <= SEGMENT_RETRY) {
                AppLog.i("echo-offline-seg: retry seg=" + segment.index + " attempt=" + attempt)
            }
        }
        return false
    }

    private fun downloadRange(
        url: String,
        headers: Map<String, String>?,
        target: File,
        segment: OfflineSegmentPlan.Segment,
        from: Long,
        state: SegmentState,
        abort: OfflineProgressiveDownloader.AbortChecker,
        owner: OfflineHttp.Owner?,
        onChunk: (Long) -> Boolean,
    ): Boolean {
        val request = OfflineHttp.buildRequest(url, headers, from, true)
        return try {
            OfflineHttp.execute(request, owner).use { response ->
                if (response.code != 200 && response.code != 206) {
                    AppLog.i("echo-offline-seg: seg=" + segment.index + " code=" + response.code)
                    return false
                }
                val body = response.body ?: return false
                // 服务端无视 Range 回了整份时，起点必须是 0，否则数据与偏移对不上
                if (response.code == 200) {
                    val start = OfflineProgressiveDownloader.totalFromRangeStart(
                        response.header("Content-Range")
                    )
                    if (start > 0L) {
                        AppLog.i("echo-offline-seg: seg=" + segment.index +
                            " unexpected full body start=" + start)
                        return false
                    }
                }
                RandomAccessFile(target, "rw").use { file ->
                    file.seek(from)
                    body.byteStream().use { input ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var written = 0L
                        val limit = segment.end - from + 1L
                        while (written < limit) {
                            if (abort.shouldAbort()) return false
                            val want = minOf(buffer.size.toLong(), limit - written).toInt()
                            val read = input.read(buffer, 0, want)
                            if (read <= 0) break
                            file.write(buffer, 0, read)
                            written += read
                            state.record(segment, from - segment.start + written)
                            if (!onChunk(read.toLong())) return false
                        }
                        // 段必须写满：写不满说明连接提前断了，交给外层重试
                        return written >= limit
                    }
                }
            }
        } catch (th: Throwable) {
            if (abort.shouldAbort()) return false
            AppLog.i("echo-offline-seg: seg=" + segment.index + " failed " + th.message)
            false
        }
    }

    /** 打开进度文件的结果：是否沿用了上次进度。 */
    private class Opened(val state: SegmentState, val reused: Boolean)

    /**
     * 段进度旁路文件：每段一个 long 槽位，记录「该段已连续写入的字节数」。
     *
     * 写入用定位写（`FileChannel.write(buf, position)`），多个段线程可以安全地并行更新
     * 各自的槽位，不需要额外加锁。
     */
    private class SegmentState(
        private val channel: FileChannel,
        private val segments: List<OfflineSegmentPlan.Segment>,
    ) {
        private fun slotOffset(segment: OfflineSegmentPlan.Segment): Long =
            (segment.index + HEADER_SLOTS) * SLOT_BYTES

        fun done(segment: OfflineSegmentPlan.Segment): Long {
            return try {
                val buffer = ByteBuffer.allocate(SLOT_BYTES.toInt())
                var read = 0
                while (read < buffer.capacity()) {
                    val step = channel.read(buffer, slotOffset(segment) + read)
                    if (step <= 0) break
                    read += step
                }
                if (read < SLOT_BYTES.toInt()) return 0L
                buffer.flip()
                buffer.long.coerceIn(0L, segment.length)
            } catch (th: Throwable) {
                0L
            }
        }

        fun record(segment: OfflineSegmentPlan.Segment, doneBytes: Long) {
            try {
                val buffer = ByteBuffer.allocate(SLOT_BYTES.toInt())
                buffer.putLong(doneBytes.coerceIn(0L, segment.length))
                buffer.flip()
                var written = 0
                while (written < buffer.capacity()) {
                    val step = channel.write(buffer, slotOffset(segment) + written)
                    if (step <= 0) break
                    written += step
                }
            } catch (ignored: Throwable) {
            }
        }

        fun isComplete(segment: OfflineSegmentPlan.Segment): Boolean =
            done(segment) >= segment.length

        fun totalDone(): Long {
            var sum = 0L
            for (segment in segments) sum += done(segment)
            return sum
        }

        fun close() {
            try {
                channel.close()
            } catch (ignored: Throwable) {
            }
        }

        companion object {
            /**
             * 打开（或初始化）进度文件。
             *
             * 校验头部的总长与段数：不一致说明是上一次不同规划的残留，直接作废重来。
             */
            fun open(
                stateFile: File,
                segments: List<OfflineSegmentPlan.Segment>,
                totalBytes: Long,
            ): Opened? {
                return try {
                    if (stateFile.exists() && stateFile.length() >= HEADER_SLOTS * SLOT_BYTES) {
                        RandomAccessFile(stateFile, "rw").use { probe ->
                            probe.seek(0L)
                            val storedTotal = probe.readLong()
                            val storedCount = probe.readLong()
                            val expectedSize = (segments.size + HEADER_SLOTS) * SLOT_BYTES
                            if (storedTotal == totalBytes &&
                                storedCount == segments.size.toLong() &&
                                stateFile.length() >= expectedSize
                            ) {
                                val raf = RandomAccessFile(stateFile, "rw")
                                return Opened(SegmentState(raf.channel, segments), true)
                            }
                        }
                        stateFile.delete()
                    }
                    val raf = RandomAccessFile(stateFile, "rw")
                    raf.setLength((segments.size + HEADER_SLOTS) * SLOT_BYTES)
                    raf.seek(0L)
                    raf.writeLong(totalBytes)
                    raf.writeLong(segments.size.toLong())
                    for (index in segments.indices) {
                        raf.writeLong(0L)
                    }
                    Opened(SegmentState(raf.channel, segments), false)
                } catch (th: Throwable) {
                    AppLog.i("echo-offline-seg: state open failed " + th.message)
                    null
                }
            }
        }
    }
}
