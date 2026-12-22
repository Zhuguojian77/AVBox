package com.zpro.avbox.bean

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `AbsJson.toXmlVideo` 对 `vod_play_from` / `vod_play_url` 的配对规则。
 *
 * 真机背景：站点常给出「线路数 > 地址数」的响应（多线路共用一批播放地址，只给前几段 url）。
 * 原实现用 `min(线路数, 地址数)` 配对，多出来的线路被**整条丢弃**，
 * 详情页「换线路」面板因此只剩当前一条 —— 这是用户报障的直接原因。
 */
class AbsJsonPlayLinesTest {

    private fun vod(playFrom: String?, playUrl: String?): Movie.Video {
        val json = AbsJson()
        val item = json.AbsJsonVod()
        item.vod_id = "1"
        item.vod_name = "测试片"
        item.vod_play_from = playFrom
        item.vod_play_url = playUrl
        return item.toXmlVideo()
    }

    @Test
    fun pairedLinesAreAllKept() {
        val video = vod(
            "线路A\$\$\$线路B\$\$\$线路C",
            "第01集\$http://a/1#第02集\$http://a/2" +
                "\$\$\$第01集\$http://b/1" +
                "\$\$\$第01集\$http://c/1",
        )
        val flags = video.urlBean?.infoList.orEmpty().map { it.flag }
        assertEquals(listOf("线路A", "线路B", "线路C"), flags)
    }

    @Test
    fun moreFlagsThanUrlsKeepsEveryLineWithAddress() {
        // 真机形态：8 条线路，地址只给了 2 段。能用的 2 条必须都留下。
        val video = vod(
            "百度原画\$\$\$百度极速\$\$\$UC原画\$\$\$夸克原画",
            "第01集\$http://a/1\$\$\$第01集\$http://b/1",
        )
        val list = video.urlBean?.infoList.orEmpty()
        assertEquals(2, list.size)
        assertEquals("百度原画", list[0].flag)
        assertEquals("百度极速", list[1].flag)
    }

    @Test
    fun blankAddressLineIsSkippedWithoutDroppingLaterOnes() {
        // 中间那条地址为空：只跳过它，后面的线路不能一起丢
        val video = vod(
            "线路A\$\$\$线路B\$\$\$线路C",
            "第01集\$http://a/1\$\$\$\$\$\$第01集\$http://c/1",
        )
        val flags = video.urlBean?.infoList.orEmpty().map { it.flag }
        assertEquals(listOf("线路A", "线路C"), flags)
    }

    @Test
    fun moreUrlsThanFlagsKeepsPairedPrefix() {
        // 地址比线路多：多出来的段没有线路名，必须丢弃而不是生成空名线路
        val video = vod(
            "线路A",
            "第01集\$http://a/1\$\$\$第01集\$http://b/1",
        )
        val list = video.urlBean?.infoList.orEmpty()
        assertEquals(1, list.size)
        assertTrue(list[0].flag == "线路A")
    }

    @Test
    fun blankFlagIsSkipped() {
        val video = vod(
            "线路A\$\$\$\$\$\$线路C",
            "第01集\$http://a/1\$\$\$第01集\$http://b/1\$\$\$第01集\$http://c/1",
        )
        val flags = video.urlBean?.infoList.orEmpty().map { it.flag }
        assertEquals(listOf("线路A", "线路C"), flags)
    }

    @Test
    fun missingPlayFieldsYieldsNoLines() {
        assertEquals(0, vod(null, "x").urlBean?.infoList.orEmpty().size)
        assertEquals(0, vod("线路A", null).urlBean?.infoList.orEmpty().size)
    }
}
