package com.zpro.avbox.bean

import com.zpro.avbox.util.RegexUtils
import java.io.Serializable
import java.util.Collections
import java.util.LinkedHashMap

data class VodInfo(
    val last: String? = null,
    val id: String? = null,
    val tid: Int = 0,
    val name: String? = null,
    val type: String? = null,
    val en: String? = null,
    val dt: String? = null,
    val pic: String? = null,
    val lang: String? = null,
    val area: String? = null,
    val year: Int = 0,
    val state: String? = null,
    val note: String? = null,
    /** 站点自带的豆瓣评分（`vod_douban_score` 原文，可能为空串或「8.7」）。 */
    val doubanScore: String? = null,
    val actor: String? = null,
    val director: String? = null,
    val seriesFlags: ArrayList<VodSeriesFlag>? = null,
    val seriesMap: LinkedHashMap<String?, MutableList<VodSeries>>? = null,
    val des: String? = null,
    val playFlag: String? = null,
    val playIndex: Int = 0,
    val playNote: String = "",
    /**
     * 播放时的**站点原始集名**（未净化），只用于历史续播的集名匹配。
     *
     * 与 [playNote] 分开保存的原因：
     * - `playNote` 是**展示名**，会跟随「净化」开关（可能被压成 `缩写 S04E02 [351MB]`）；
     * - 续播匹配要和源站 `seriesMap` 里的全名做精确/包含比对，
     *   拿净化名去比永远对不上，会退化成只能靠集号，跨线路折算直接失效。
     *
     * 空值表示这条记录来自旧版本（那时 `playNote` 就是原始名），读取时按 `playNote` 兜底。
     */
    val playNoteRaw: String = "",
    val sourceKey: String? = null,
    val sourceName: String = "",
    val sourceUnavailable: Boolean = false,
    val updateTime: Long = 0,
    val playerCfg: String = "",
    val reverseSort: Boolean = false,
    /** 这条记录来自离线缓存播放（历史列表据此区分在线/离线，并决定点击去向） */
    val offlineRecord: Boolean = false,
) : Serializable {

    fun reverse() {
        val map = seriesMap ?: return
        for (flag in map.keys) {
            val series = map[flag] ?: continue
            Collections.reverse(series)
        }
    }

    class VodSeriesFlag(val name: String? = null) : Serializable

    class VodSeries(val name: String? = null, val url: String? = null) : Serializable

    companion object {

        fun fromVideo(video: Movie.Video): VodInfo {
            var flags: ArrayList<VodSeriesFlag>? = null
            var map: LinkedHashMap<String?, MutableList<VodSeries>>? = null
            val infoList = video.urlBean?.infoList
            if (infoList != null && infoList.isNotEmpty()) {
                val tempSeriesMap = LinkedHashMap<String?, MutableList<VodSeries>>()
                val builtFlags = ArrayList<VodSeriesFlag>()
                for (urlInfo in infoList) {
                    val beanList = urlInfo.beanList
                    if (beanList != null && beanList.isNotEmpty()) {
                        val seriesList = ArrayList<VodSeries>()
                        for (infoBean in beanList) {
                            seriesList.add(VodSeries(infoBean.name, infoBean.url))
                        }
                        tempSeriesMap[urlInfo.flag] = seriesList
                        builtFlags.add(VodSeriesFlag(urlInfo.flag))
                    }
                }
                val ordered = LinkedHashMap<String?, MutableList<VodSeries>>()
                for (flag in builtFlags) {
                    val series = tempSeriesMap[flag.name] ?: continue
                    if (builtFlags.size <= 5) {
                        if (isReverse(series)) Collections.reverse(series)
                    }
                    ordered[flag.name] = series
                }
                flags = builtFlags
                map = ordered
            }
            return VodInfo(
                last = video.last,
                id = video.id,
                tid = video.tid,
                name = video.name,
                en = video.en,
                type = video.type,
                pic = video.pic,
                lang = video.lang,
                area = video.area,
                year = video.year,
                state = video.state,
                note = video.note,
                doubanScore = video.doubanScore,
                actor = video.actor,
                director = video.director,
                des = video.des,
                seriesFlags = flags,
                seriesMap = map,
            )
        }

        private fun extractNumber(name: String): Int {
            val matcher = RegexUtils.getPattern("\\d+").matcher(name)
            if (matcher.find()) {
                return Integer.parseInt(matcher.group())
            }
            return 0
        }

        private fun isReverse(list: List<VodSeries>): Boolean {
            var ascCount = 0
            var descCount = 0
            val limit = Math.min(list.size - 1, 6)
            for (i in 0 until limit) {
                val current = extractNumber(list[i].name ?: "")
                val next = extractNumber(list[i + 1].name ?: "")
                if (current < next) {
                    ascCount++
                    if (ascCount == 2) return false
                } else if (current > next) {
                    descCount++
                    if (descCount == 2) return true
                }
            }
            return false
        }
    }
}
