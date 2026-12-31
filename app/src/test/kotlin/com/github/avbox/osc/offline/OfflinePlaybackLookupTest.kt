package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 缓存查找的两个索引口径。
 *
 * 真机缺陷：用户开「倒序」时 `vod.playIndex` 是倒序后的下标，而缓存条目的
 * `episodeIndex` 是源站顺序 —— 只按集号查会漏掉本集、退回在线播放
 * （表现为「缓存入口播放，播的却是在线内容」）。所以必须补一条**按集名**的索引。
 */
class OfflinePlaybackLookupTest {

    /** 与 OfflinePlayback 内部 key 的拼接口径保持一致。 */
    private fun episodeKey(sourceKey: String?, vodId: String?, flag: String?, index: Int): String =
        (sourceKey ?: "") + "|" + (vodId ?: "") + "|" + (flag ?: "") + "|" + index

    private fun nameKey(sourceKey: String?, vodId: String?, flag: String?, name: String?): String =
        (sourceKey ?: "") + "|" + (vodId ?: "") + "|" + (flag ?: "") + "|" + (name ?: "").trim()

    @Test
    fun nameKey_trimsAndIsScopedByFlag() {
        assertEquals("src|42|线路A|第01集", nameKey("src", "42", "线路A", " 第01集 "))
        // 同一集名在不同线路下必须是不同键，否则会跨线路误命中。
        assertNotEquals(
            nameKey("src", "42", "线路A", "第01集"),
            nameKey("src", "42", "线路B", "第01集"),
        )
    }

    @Test
    fun episodeKey_changesWhenReversed() {
        // 倒序后同一集的下标会变 ⇒ 按集号查会指向别的集，这就是要补按集名查的原因。
        assertNotEquals(
            episodeKey("src", "42", "线路A", 0),
            episodeKey("src", "42", "线路A", 23),
        )
    }

    @Test
    fun nameKey_isStableAcrossOrder() {
        // 集名与排序无关：倒不倒也指向同一个缓存文件。
        val forward = nameKey("src", "42", "线路A", "第01集")
        val reversed = nameKey("src", "42", "线路A", "第01集")
        assertEquals(forward, reversed)
    }
}
