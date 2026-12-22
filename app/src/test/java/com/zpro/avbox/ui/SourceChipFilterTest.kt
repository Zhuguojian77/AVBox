package com.zpro.avbox.ui

import com.zpro.avbox.ui.SourceChipFilter.Candidate
import com.zpro.avbox.ui.SourceChipFilter.Probe
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「换源」面板的候选筛选。
 *
 * 用户的预期是：**搜索页能搜到几个源，详情页换源就该有几个**。
 * 但搜索命中不等于点进去有片源（下架、线路被清空的条目搜得到却播不了），
 * 所以面板只显示探测确认有片源的源。
 */
class SourceChipFilterTest {

    private fun chips(
        candidates: List<Candidate>,
        probes: Map<String, Probe>,
    ): List<String> = SourceChipFilter.visibleChips(
        candidates = candidates,
        probeOf = { probes[it] },
        displayNameOf = { it },
    ).map { it.first }

    private val allHasContent = Probe.HasContent

    @Test
    fun showsOnlySourcesWithContent() {
        val shown = chips(
            candidates = listOf(
                Candidate("A", "1"),
                Candidate("B", "1"),
                Candidate("C", "1"),
            ),
            probes = mapOf(
                "A|1" to Probe.HasContent,
                "B|1" to Probe.HasContent,
                "C|1" to Probe.NoContent,
            ),
        )
        // C 没有片源，不显示；A 是当前源也要保留（否则切换时高度会跳）
        assertEquals(listOf("A", "B"), shown)
    }

    @Test
    fun probingSourcesAreHiddenUntilConfirmed() {
        val shown = chips(
            candidates = listOf(Candidate("B", "1"), Candidate("C", "1")),
            probes = mapOf(
                "B|1" to Probe.Probing,
                "C|1" to Probe.HasContent,
            ),
        )
        assertEquals(listOf("C"), shown)
    }

    @Test
    fun unknownProbeStateIsTreatedAsNotReady() {
        // 探测结论还没有（连 Probing 都没写入）时也不能提前显示，
        // 否则面板会闪出一个点进去是空页面的源
        val shown = chips(
            candidates = listOf(Candidate("B", "1")),
            probes = emptyMap(),
        )
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun currentSourceIsNotExcluded() {
        // 当前源必须保留在列表里 —— 排除它会让面板在切换瞬间少一条、
        // 详情返回后又补回来，高度先缩后涨（真机踩过）
        val shown = chips(
            candidates = listOf(Candidate("A", "1"), Candidate("B", "1")),
            probes = mapOf("A|1" to allHasContent, "B|1" to allHasContent),
        )
        assertEquals(listOf("A", "B"), shown)
    }

    @Test
    fun switchingSourceKeepsEntryCountStable() {
        // 候选与探测结论都不变时，列表内容与「谁是当前源」无关 ⇒ 切换前后高度恒定
        val candidates = listOf(Candidate("A", "1"), Candidate("B", "1"))
        val probes = mapOf("A|1" to allHasContent, "B|1" to allHasContent)
        val before = chips(candidates, probes)
        val after = chips(candidates, probes)
        assertEquals("切换前后条目数必须一致，否则面板高度会跳", before.size, after.size)
        assertEquals(before, after)
    }

    @Test
    fun duplicateSourcesAppearOnce() {
        // 同一个源在搜索结果里可能有多个条目（不同 id），面板只该出现一次
        val shown = chips(
            candidates = listOf(
                Candidate("B", "1"),
                Candidate("B", "2"),
                Candidate("C", "1"),
            ),
            probes = mapOf(
                "B|1" to Probe.HasContent,
                "B|2" to Probe.HasContent,
                "C|1" to Probe.HasContent,
            ),
        )
        assertEquals(listOf("B", "C"), shown)
    }

    @Test
    fun emptySourceKeyIsDropped() {
        val shown = chips(
            candidates = listOf(Candidate("", "1"), Candidate("B", "1")),
            probes = mapOf("|1" to Probe.HasContent, "B|1" to Probe.HasContent),
        )
        assertEquals(listOf("B"), shown)
    }

    @Test
    fun displayNameComesFromLookup() {
        val names = SourceChipFilter.visibleChips(
            candidates = listOf(Candidate("B", "1")),
            probeOf = { Probe.HasContent },
            displayNameOf = { key -> "$key-显示名" },
        )
        assertEquals(listOf("B" to "B-显示名"), names)
    }

    @Test
    fun allSourcesWithoutContentYieldsEmptyPanel() {
        val shown = chips(
            candidates = listOf(Candidate("B", "1"), Candidate("C", "1")),
            probes = mapOf("B|1" to Probe.NoContent, "C|1" to Probe.NoContent),
        )
        assertEquals(emptyList<String>(), shown)
    }
}
