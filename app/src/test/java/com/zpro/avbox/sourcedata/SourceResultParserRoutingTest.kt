package com.zpro.avbox.sourcedata

import com.zpro.avbox.bean.AbsXml
import com.zpro.avbox.ui.DetailResponseGuard
import com.google.gson.Gson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceResultParserRoutingTest {

    private val gson = Gson()

    private class RecordingChannel : SourceChannel<AbsXml?>() {
        val posted = ArrayList<AbsXml?>()
        override fun postValue(value: AbsXml?) {
            posted.add(value)
        }
    }

    private val payload =
        """{"list":[{"vod_id":"1","vod_name":"测试片","vod_play_from":"线路甲","vod_play_url":"第1集${'$'}http://a.example/1.m3u8"}]}"""

    private fun newParser(search: SourceChannel<AbsXml?>, detail: SourceChannel<AbsXml?>) =
        SourceResultParser(gson, search, detail, PushDetailResolver(gson, detail))

    @Test
    fun searchChannelReceivesSearchResult() {
        val search = RecordingChannel()
        val detail = RecordingChannel()
        runBlocking { newParser(search, detail).json(search, payload, "src", "token") }
        assertEquals("搜索结果应统一经 searchResult 通道投递", 1, search.posted.size)
        assertTrue("载荷应为 AbsXml", search.posted[0] is AbsXml)
    }

    @Test
    fun detailChannelReceivesParsedDetail() {
        val search = RecordingChannel()
        val detail = RecordingChannel()
        runBlocking { newParser(search, detail).json(detail, payload, "src") }
        assertEquals(1, detail.posted.size)
        val data = detail.posted[0]!!
        val videos = data.movie!!.videoList!!
        assertEquals(1, videos.size)
        assertEquals("测试片", videos[0].name)
        assertEquals("src", data.sourceKey)
    }

    @Test
    fun plainChannelReceivesValue() {
        val search = RecordingChannel()
        val detail = RecordingChannel()
        val list = RecordingChannel()
        runBlocking { newParser(search, detail).json(list, payload, "src") }
        assertEquals(1, list.posted.size)
        assertEquals("src", list.posted[0]!!.sourceKey)
    }

    @Test
    fun detailTokenSurvivesFlowDelivery() = runBlocking {
        val search = SourceChannel<AbsXml?>()
        val detail = SourceChannel<AbsXml?>()
        newParser(search, detail).json(detail, payload, "src", "", 42)
        val data = withTimeout(1000) { detail.flow.first() }
        assertEquals(42, data?.detailToken)
        assertTrue("当前代次应被守卫采信", DetailResponseGuard.isCurrent(42, data?.detailToken))
        assertTrue("上一代必须被守卫丢弃", !DetailResponseGuard.isCurrent(41, data?.detailToken))
    }

    /**
     * 负数 token = 详情页在静默探测候选源有没有片源。
     *
     * 这条路径会跳过 `checkPush` / `checkThunder`（省掉 push 与迅雷的二次解析），
     * 于是**必须自己投递结果** —— 正常详情的投递原本发生在 `checkThunder` 内部。
     * 漏掉这一步会让探测端永远收不到响应，全部超时后判成「没有片源」，
     * 「换源」面板因此只剩当前源（真机实测踩过）。
     */
    @Test
    fun probeTokenStillDeliversDetail() {
        val search = RecordingChannel()
        val detail = RecordingChannel()
        runBlocking { newParser(search, detail).json(detail, payload, "src", "", -1) }
        assertEquals("探测路径也必须投递详情结果", 1, detail.posted.size)
        val data = detail.posted[0]!!
        assertEquals(-1, data.detailToken)
        assertEquals("探测要能拿到剧集列表来判断有没有片源", 1, data.movie?.videoList?.size)
    }

    @Test
    fun probeResultKeepsSeriesUsableForHasContentCheck() {
        // 详情页的判定是 `seriesMap.isNotEmpty()`，所以探测投递出来的数据必须能据此成立。
        val search = RecordingChannel()
        val detail = RecordingChannel()
        runBlocking { newParser(search, detail).json(detail, payload, "src", "", -7) }
        val video = detail.posted[0]?.movie?.videoList?.firstOrNull()
        val info = com.zpro.avbox.bean.VodInfo.fromVideo(video!!)
        assertTrue("探测拿到的 seriesMap 不能为空，否则会被判成没有片源", !info.seriesMap.isNullOrEmpty())
    }
}
