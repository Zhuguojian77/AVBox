package com.zpro.avbox.data

/**
 * 「一部剧一条历史」的存量清理计划。
 *
 * 升级前同一部剧会并存两行（`origin` = 在线 / 离线），现在只保留一行。
 * 保留判据用**自增 id** 而不是 `updateTime`：`updateTime` 是毫秒时间戳，两条记录很容易落在
 * 同一毫秒（离线进页即写 + 采样立刻 touch），按时间戳取最大值会并列、导致一行都删不掉。
 * 自增 id 单调递增，同一毫秒内后写的必然更大，判据唯一。
 *
 * SQL 只负责落地（见 `HistoryRepository.collapseDuplicates`），保留哪些行由这里决定，便于单测。
 */
internal object HistoryDedupePlan {

    /** 分组键：同一部剧（不含 origin）。 */
    internal fun groupKey(record: VodRecord): String =
        record.cid.orEmpty() + "|" + record.sourceKey.orEmpty() + "|" + record.vodId.orEmpty()

    /**
     * 返回应保留的行 id 集合。
     *
     * 空 `vodId` 的记录不参与合并：它们无法确定归属，删了只会丢数据，让其在列表里自生自灭
     * （历史列表本身按 `updateTime` 排序、受条数上限裁剪）。
     */
    internal fun pickSurvivorIds(records: List<VodRecord>): Set<Int> {
        val inbox = LinkedHashMap<String, VodRecord>()
        records.forEach { record ->
            if (record.vodId.isNullOrEmpty()) return@forEach
            val key = groupKey(record)
            val existing = inbox[key]
            if (existing == null || record.id > existing.id) inbox[key] = record
        }
        return inbox.values.map { it.id }.toSet()
    }

    /** 应删除的行 id（即有归属、但未被选为保留项的重复行）。 */
    internal fun pickObsolete(records: List<VodRecord>): List<VodRecord> {
        val survivors = pickSurvivorIds(records)
        return records.filter { !it.vodId.isNullOrEmpty() && it.id !in survivors }
    }
}
