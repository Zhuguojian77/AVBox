package com.github.avbox.osc.util

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 「进程内中转代理」的全局互斥闸门。
 *
 * ## 为什么需要
 *
 * 部分爬虫 jar 会在**应用进程内**自己起一个 HTTP 服务（2026-12 真机实测端口 6677，
 * 与宿主 9978 同进程同 uid），`playerContent` 返回的 `/proxy/play/<盘>/<剧>/<集>`
 * 指向它。实测该服务的**全部**行为：
 *
 * 1. **路径完全不参与内容选择**。`/proxy/play/优汐盘/aaa/one.mp4` 与
 *    `/proxy/play/优汐盘/bbb/two.mp4` 返回的 `Content-Range` 总长完全相同
 *    （实测都是 `bytes 0-631985238/631985239`）。盘名/剧名/集名只是它自己的标签。
 * 2. **它只有一份「当前资源」游标，指向最后一次 `playerContent` 解析的那一集**。
 *    三个 resolve 依次打完后，三个下载请求拿到的总长与内容哈希完全一致；
 *    产物落在不同目录、名字不同，但字节完全相同 ⇒ 只有最后那一集能播。
 * 3. 游标一旦确定就**持续有效**，不会因为请求结束而重置：错开 1 秒启动两个不同
 *    URL 的请求，拿到的仍是同一份内容。
 *
 * ## 由此得出两个硬结论
 *
 * - **并行下载不可能正确**：路径不参与选择，任何并发都读同一个游标。
 * - **请求级互斥也不够**：让每个 HTTP 请求排队并不能阻止「两次请求之间游标被改」，
 *   因为改了之后所有后续请求都会读到新资源。必须让「**解析 → 整段下载完成**」这
 *   个整体处于同一个独占窗口内。
 *
 * ## 使用约定
 *
 * - 离线下载：任务在「解析 + 下载」全程持有 [hold]，单集结束才释放；
 * - 播放链路：调 `playerContent` 时必须 [hold]（或 [withHold]），否则下载中的集
 *   会被播放器改写的游标污染。
 */
object LocalProxyGate {

    /** 播放侧等待闸门的默认上限：超过就放弃这次解析，让上层走「稍后重试」。 */
    const val DEFAULT_PLAY_WAIT_MS = 8_000L

    private val permit = Semaphore(1, true)

    private val stateLock = Any()

    private val held = AtomicBoolean(false)

    @Volatile
    private var heldSince: Long = 0L

    @Volatile
    private var holderTag: String = ""

    /**
     * 独占并执行 [block]，结束自动释放。
     *
     * @param tag       仅用于日志，例如 `offline:123`、`play:剧名`
     * @param timeoutMs 最多等多久；≤0 表示不等待（立即尝试）
     * @return [block] 的返回值；等不到闸门返回 null
     */
    fun <T> withHold(tag: String, timeoutMs: Long = DEFAULT_PLAY_WAIT_MS, block: () -> T): T? {
        if (!acquire(tag, timeoutMs)) return null
        try {
            return block()
        } finally {
            release()
        }
    }

    /** 独占（手动版）：拿到返回 true，调用方**必须**在 finally 里 [release]。 */
    fun acquire(tag: String, timeoutMs: Long = 0L): Boolean {
        val ok = try {
            if (timeoutMs > 0L) {
                permit.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)
            } else {
                permit.tryAcquire()
            }
        } catch (th: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!ok) return false
        synchronized(stateLock) {
            holderTag = tag
            heldSince = System.currentTimeMillis()
            held.set(true)
        }
        return true
    }

    /** 释放独占。重复调用无副作用（只有真正持有者才会归还，不会放大许可数）。 */
    fun release() {
        synchronized(stateLock) {
            if (!held.compareAndSet(true, false)) return
            holderTag = ""
            heldSince = 0L
        }
        permit.release()
    }

    fun releaseTagged(tag: String): Boolean {
        synchronized(stateLock) {
            if (!held.get() || holderTag != tag) return false
            held.set(false)
            holderTag = ""
            heldSince = 0L
        }
        permit.release()
        return true
    }

    /** 当前是否被占用。 */
    fun isBusy(): Boolean = held.get()

    /** 当前占用者标签；未占用返回空串。 */
    fun currentTag(): String = if (held.get()) holderTag else ""

    /** 占用持续时长（毫秒）；未占用返回 0。 */
    fun busyMillis(now: Long = System.currentTimeMillis()): Long {
        val since = heldSince
        if (!held.get() || since <= 0L) return 0L
        return (now - since).coerceAtLeast(0L)
    }
}
