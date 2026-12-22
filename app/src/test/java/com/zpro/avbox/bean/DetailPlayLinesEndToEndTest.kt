package com.zpro.avbox.bean

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.zpro.avbox.sourcedata.SourceHelper
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 用**真机抓到的一条真实响应**跑完整链路，确认多条线路在每一环都没被丢掉。
 *
 * 数据来自花卷源 `26336`（《云初令》），`vod_play_from` / `vod_play_url` 各 4 段。
 * 真机现象是详情页「换线路」面板只显示 1 条，所以这里逐环断言：
 * gson → beanList → VodInfo.seriesFlags / seriesMap。
 */
class DetailPlayLinesEndToEndTest {

    private val realResponse = """
        {"code":1,"msg":"数据列表","page":1,"pagecount":1,"limit":"20","total":1,
        "list":[{"vod_id":26336,"vod_name":"云初令",
        "vod_pic":"","vod_content":"",
        "vod_play_from":"百度原画${'$'}${'$'}${'$'}百度原画(无限)${'$'}${'$'}${'$'}夸克原画${'$'}${'$'}${'$'}移动原画",
        "vod_play_url":"第01集${'$'}http://a/1#第02集${'$'}http://a/2${'$'}${'$'}${'$'}第01集${'$'}http://b/1#第02集${'$'}http://b/2${'$'}${'$'}${'$'}第01集${'$'}http://c/1#第02集${'$'}http://c/2${'$'}${'$'}${'$'}第01集${'$'}http://d/1#第02集${'$'}http://d/2"}]}
    """.trimIndent()

    private fun load(): VodInfo {
        val absJson = Gson().fromJson<AbsJson>(realResponse, object : TypeToken<AbsJson>() {}.type)
        val data = absJson.toAbsXml()
        SourceHelper.absXml(data, "花卷")
        return VodInfo.fromVideo(data.movie!!.videoList!![0])
    }

    @Test
    fun everyLineSurvivesFullChain() {
        val info = load()
        assertEquals(
            listOf("百度原画", "百度原画(无限)", "夸克原画", "移动原画"),
            info.seriesFlags.orEmpty().map { it.name },
        )
        assertEquals(4, info.seriesMap?.size)
    }

    @Test
    fun eachLineKeepsItsEpisodes() {
        val info = load()
        for (flag in listOf("百度原画", "百度原画(无限)", "夸克原画", "移动原画")) {
            val eps = info.seriesMap?.get(flag)
            assertEquals("线路 $flag 的集数不对", 2, eps?.size)
        }
    }

    @Test
    fun lineFlagsInDisplayOrderMatchesSeriesFlags() {
        val info = load()
        assertEquals(
            listOf("百度原画", "百度原画(无限)", "夸克原画", "移动原画"),
            com.zpro.avbox.data.EpisodeMatcher.lineFlagsInDisplayOrder(info),
        )
    }
}
