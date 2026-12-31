package com.github.avbox.osc.offline

/**
 * 「多集下载到同一个资源」的判定。
 *
 * 真机现象（日志证据）：同一部剧并发下载 3 集，解析出的 URL 各不相同
 * （`.../115.4K.mp4`、`.../116.4K.mp4`、`.../117.4K.mp4`），但上游中转服务是有状态的，
 * 三个请求拿到的是**同一份** `Content-Range: bytes 0-568088241/568088242`，
 * 于是三集的 `done bytes` 完全一致（568088242），前两集点开黑屏、第三集能播。
 *
 * 为什么不能只靠解析地址判断：URL 是对的，错的是响应体内容。而容器嗅探也过不了关——
 * 串过来的也是一份合法视频，`detectContainer` 照样通过。唯一稳定可判的特征是
 * **同一组内不同集数产出了字节数完全相同的文件**：正常剧集几乎不可能出现这种巧合，
 * 而串流必然如此（后完成的集覆盖的是同一份内容）。
 *
 * 判定策略（后到者判坏）：
 * - 比较范围是**全库**（不限同组）：那条进程内代理的「当前资源」游标是进程级的，
 *   跨剧并发同样会串流，只比同组会漏判；
 * - 字节数完全相等即视为重复；
 * - **保留先完成的那一集，把后完成的判为无效**，因为串流时「先拿到的那份」通常是
 *   解析正确的那一集（日志里正是第 3 集正常）。这样最多牺牲一份，不会全组报废；
 * - 同一份文件（续传认回同一产物）、同一集重复下载，不判重复。
 *
 * 纯函数，不碰磁盘与数据库，可直接单测。
 */
object OfflineDuplicateGuard {

    /** 参与比较的一集的必要信息（避免直接依赖实体，便于单测构造）。 */
    data class Entry(
        val id: Int,
        val groupKey: String,
        val episodeIndex: Int,
        val sizeBytes: Long,
        val filePath: String?,
        /** 完成时间：越小越早。相同则用 id 兜底，保证判定稳定可复现。 */
        val finishedAt: Long,
        /** 产物首段指纹（前 64KB 的摘要）；拿不到时传空串，此时只比体积。 */
        val headHash: String = "",
    )

    /**
     * 在 [all] 里找出与 [current] 内容重复、且**比它更早完成**的那一集。
     *
     * 判定条件（两条都要满足）：
     * - 字节数完全相同；
     * - 首段指纹相同（任一方没有指纹时退化为只比字节数）。
     *
     * 只比体积有过误判风险：同一部片的不同压制、同剧不同线路偶尔会撞体积。
     * 加上首段指纹后，只有「真被喂了同一份数据」才会命中。
     *
     * @return 被「抢走」的原始集；没有重复返回 null（表示当前这份可以放心收下）。
     */
    fun findEarlierDuplicate(current: Entry, all: List<Entry>): Entry? {
        if (current.sizeBytes <= 0) return null
        var winner: Entry? = null
        for (other in all) {
            if (other.id == current.id) continue
            if (other.sizeBytes != current.sizeBytes) continue
            if (!sameContent(current, other)) continue
            // 同一集重复下载（用户点重试）不是串流
            if (other.groupKey == current.groupKey && other.episodeIndex == current.episodeIndex) continue
            // 同一份文件被两行引用（续传认回）不算串流
            if (isSameFile(current, other)) continue
            if (!finishedEarlier(other, current)) continue
            if (winner == null || finishedEarlier(other, winner)) winner = other
        }
        return winner
    }

    /** 首段指纹是否一致；双方都有指纹时才比对，否则退化为「只看体积」。 */
    private fun sameContent(a: Entry, b: Entry): Boolean {
        if (a.headHash.isEmpty() || b.headHash.isEmpty()) return true
        return a.headHash == b.headHash
    }

    private fun isSameFile(a: Entry, b: Entry): Boolean {
        val left = a.filePath
        val right = b.filePath
        if (left.isNullOrEmpty() || right.isNullOrEmpty()) return false
        return left == right
    }

    private fun finishedEarlier(candidate: Entry, current: Entry): Boolean =
        candidate.finishedAt < current.finishedAt ||
            (candidate.finishedAt == current.finishedAt && candidate.id < current.id)
}
