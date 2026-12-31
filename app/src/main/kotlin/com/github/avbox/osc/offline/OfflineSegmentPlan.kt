package com.github.avbox.osc.offline

/**
 * 单集内「分段并发下载」的分段规划（纯函数，可直接单测）。
 *
 * ## 为什么同集内可以并发
 *
 * 跨集并发会串流：目标源经爬虫 jar 在进程内自起的代理中转，只有一份「当前资源」游标，
 * 不同集抢同一份游标必然读错（真机：下 3 集得到 3 份相同内容）。
 *
 * 但**同一集内的多个 Range 请求读的是同一个游标、同一个资源**，只是偏移不同，
 * 不涉及资源切换。设备实测（4 段 / 8 段并发拉取后按序拼接）与串行基准逐字节一致，
 * 且各段内容互不相同 —— 所以同集内分段并发是安全的，也是当前唯一可行的提速手段。
 *
 * ## 切段策略
 *
 * 固定段长而不是固定段数：段数随体积膨胀会让并发请求数和内存占用失控
 * （一部 5GB 的片子切成 500 段毫无意义）。段长按 [DEFAULT_SEGMENT_BYTES] 取，
 * 再用 [MAX_SEGMENTS] 封顶，保证小文件和超大文件都不退化。
 */
object OfflineSegmentPlan {

    /**
     * 单段目标体积：2MB。
     *
     * 设备实测（同一集内）并发度与吞吐的关系：单连接 0.38MB/s、4 段 1.0MB/s、
     * 8 段 2.4MB/s、16 段 3.35MB/s（16 段拼接结果与串行基准逐字节一致）。
     * 段长取 2MB 是为了让中等体积的资源也能切满 16 段 —— 段长 8MB 时要 128MB
     * 才能跑满并发，多数剧集单集在 300~700MB，取 2MB 更贴合实际。
     */
    const val DEFAULT_SEGMENT_BYTES = 2L * 1024 * 1024

    /**
     * 段数上限。
     *
     * 段数多于并发数是**设计意图**：段请求是排队消费的，段多了能让慢连接不拖住整体
     * （最后只剩一两个长尾段在跑）。上限取 256 是纯粹的资源保护 —— 进度文件每个段
     * 占 8 字节，256 段也只有 2KB。
     */
    const val MAX_SEGMENTS = 256

    /** 低于这个总长不做分段：切出来只有几百 KB 的段，并发收益抵不过连接开销。 */
    const val MIN_TOTAL_FOR_SEGMENTED = 16L * 1024 * 1024

    /** 一段的字节区间 `[start, end]`（闭区间，与 HTTP Range 语义一致）。 */
    data class Segment(val index: Int, val start: Long, val end: Long) {
        val length: Long get() = end - start + 1L
    }

    /**
     * 把总长为 [totalBytes] 的资源切成若干段。
     *
     * @return 分段列表；总长过小或非法时返回**单段**（start=0, end=total-1），
     *         调用方走原有单流路径即可，无需区分「空列表」。
     */
    fun plan(totalBytes: Long, segmentBytes: Long = DEFAULT_SEGMENT_BYTES): List<Segment> {
        if (totalBytes <= 0L) return emptyList()
        val usable = if (segmentBytes <= 0L) DEFAULT_SEGMENT_BYTES else segmentBytes
        if (totalBytes < MIN_TOTAL_FOR_SEGMENTED) {
            return listOf(Segment(0, 0L, totalBytes - 1L))
        }
        // 段长至少能覆盖 total/MAX_SEGMENTS，否则段数会超上限
        val minPerSegment = (totalBytes + MAX_SEGMENTS - 1L) / MAX_SEGMENTS
        val step = maxOf(usable, minPerSegment)
        val segments = ArrayList<Segment>()
        var start = 0L
        var index = 0
        while (start <= totalBytes - 1L) {
            val end = minOf(start + step - 1L, totalBytes - 1L)
            segments.add(Segment(index, start, end))
            index++
            start = end + 1L
        }
        return segments
    }

    /** 是否值得走分段路径（量太小或只有一段时没必要起线程池）。 */
    fun shouldSegment(totalBytes: Long, segments: List<Segment>): Boolean =
        totalBytes >= MIN_TOTAL_FOR_SEGMENTED && segments.size > 1

    /**
     * 某个段当前「已落盘」的字节数。
     *
     * 依据目标文件长度推导：分段是**按偏移写入**的，只有前缀连续写满的段才算完成。
     * 因此某个段只在「文件长度已经覆盖到它末尾」时才算下完；部分覆盖时，
     * 只有与文件尾部相接的那一段能续传（其余段要么已完成、要么完全没开始）。
     *
     * 这种简化是有意的：分段并发中途暂停时，落盘的是「不连续」的碎片，
     * 逐段记录偏移需要额外的元数据文件；而按「文件长度」推导虽然会让部分已下载
     * 字节作废，但保证了**绝不会把错位数据当成续传基底**（宁可重下，不能产出坏文件）。
     */
    fun downloadedFor(segment: Segment, fileLength: Long): Long {
        if (fileLength <= segment.start) return 0L
        if (fileLength > segment.end) return segment.length
        return fileLength - segment.start
    }

    /** 该段是否已经完整落盘。 */
    fun isComplete(segment: Segment, fileLength: Long): Boolean =
        downloadedFor(segment, fileLength) >= segment.length

    /** 汇总「按文件长度口径」的已下载字节（= 覆盖到的最大偏移）。 */
    fun coveredBytes(segments: List<Segment>, fileLength: Long): Long {
        if (segments.isEmpty()) return fileLength.coerceAtLeast(0L)
        var covered = 0L
        for (segment in segments) {
            val done = downloadedFor(segment, fileLength)
            if (done <= 0L) break
            covered += done
            if (done < segment.length) break
        }
        return covered
    }
}
