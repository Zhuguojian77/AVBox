package com.zpro.avbox.sourcedata

import android.util.Base64
import com.github.catvod.crawler.SpiderReaper
import com.zpro.avbox.api.ApiConfig
import com.zpro.avbox.bean.AbsXml
import com.zpro.avbox.bean.Movie
import com.zpro.avbox.bean.SourceBean
import com.zpro.avbox.util.BoundedCall
import com.zpro.avbox.util.AppLog
import com.zpro.avbox.util.KV
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.UnsupportedEncodingException
import java.net.URLDecoder
import java.util.ArrayList
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap

class DetailLoader(
    private val gson: Gson,
    private val extendCache: ConcurrentHashMap<String, String>,
    private val detailResult: SourceChannel<AbsXml?>,
    private val resultParser: SourceResultParser,
) {

    suspend fun getDetail(sourceKey: String?, urlid: String) {
        getDetail(sourceKey, urlid, false)
    }

    suspend fun getDetail(sourceKey: String?, urlid: String, fallback: Boolean) {
        getDetail(sourceKey, urlid, fallback, null)
    }

    suspend fun getDetail(sourceKey: String?, urlid: String, fallback: Boolean, requestToken: Int?) {
        var key = sourceKey
        var id = urlid
        if (id.startsWith("push://") && ApiConfig.get().getSource(PushUrlParser.PUSH_AGENT) != null) {
            var pushUrl = id.substring(7)
            if (pushUrl.startsWith("b64:")) {
                try {
                    pushUrl = String(Base64.decode(pushUrl.substring(4), Base64.DEFAULT or Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
                } catch (e: UnsupportedEncodingException) {
                    AppLog.e("SourceViewModel", e)
                }
            } else {
                pushUrl = URLDecoder.decode(pushUrl)
            }
            key = if (PushUrlParser.isCastPushUrl(pushUrl)) PushUrlParser.PUSH_FALLBACK else PushUrlParser.PUSH_AGENT
            id = pushUrl
        } else if (PushUrlParser.PUSH_AGENT == key && PushUrlParser.isCastPushUrl(id)) {
            key = PushUrlParser.PUSH_FALLBACK
        }

        val sourceBean = ApiConfig.get().getSource(key)
        if (PushUrlParser.isPushFallback(key, sourceBean)) {
            detailResult.postValue(createPushDetail(id, key, requestToken))
            return
        }
        if (sourceBean == null) {
            AppLog.i("echo--getDetail--source-null--$key")
            detailResult.postValue(createEmptyDetail(key, requestToken))
            return
        }
        val type = sourceBean.type
        if (type == 3) {
            detailFromSpider(sourceBean, id, fallback, requestToken)
        } else if (type == 0 || type == 1 || type == 4) {
            detailFromApi(sourceBean, id, fallback, requestToken)
        } else {
            detailResult.postValue(createEmptyDetail(key, requestToken))
        }
    }

    private val emptyStreak = ConcurrentHashMap<String, Int>()

    // ⚠️ 持久层只读写 String / Long 两种基本类型。
    // 曾写成 `KV.get<DetailResponseCache.Entry>(key)`：没有类型提示时 KVCodec 会把值
    // 反序列化成 JsonObject，强转 Entry 直接 ClassCastException 崩在详情页入口。
    private fun cachedBody(cacheKey: String): String? = DetailResponseCache.read(
        cacheKey = cacheKey,
        now = System.currentTimeMillis(),
        store = { key ->
            val body: String = KV.get(key, "")
            val at: Long = KV.get(DetailResponseCache.atKey(key), 0L)
            if (body.isEmpty()) null else DetailResponseCache.Entry(body, at)
        },
    )

    private fun staleCachedBody(cacheKey: String): String? = DetailResponseCache.readStale(
        cacheKey = cacheKey,
        now = System.currentTimeMillis(),
        store = { key ->
            val body: String = KV.get(key, "")
            val at: Long = KV.get(DetailResponseCache.atKey(key), 0L)
            if (body.isEmpty()) null else DetailResponseCache.Entry(body, at)
        },
    )

    /**
     * 是否已有可用详情缓存。
     *
     * 只读内存热层，不碰 KV（KV 读取虽快但仍在主线程做 IO 不合适）。
     * 用途：详情页在设置 Loading 之前先问一句，命中就不闪骨架屏。
     */
    fun hasCachedDetail(sourceKey: String?, id: String): Boolean =
        DetailResponseCache.peekMemory(
            DetailResponseCache.key(sourceKey, id),
            System.currentTimeMillis(),
        )

    private fun rememberBody(cacheKey: String, body: String?) {
        DetailResponseCache.write(
            cacheKey = cacheKey,
            body = body,
            now = System.currentTimeMillis(),
            store = { key, entry ->
                KV.put(key, entry.body)
                KV.put(DetailResponseCache.atKey(key), entry.at)
            },
        )
    }

    private suspend fun detailFromSpider(sourceBean: SourceBean, id: String, fallback: Boolean, requestToken: Int?) {
        withContext(Dispatchers.IO) {
            val cacheKey = DetailResponseCache.key(sourceBean.key, id)
            var servedStale = false
            // 手动「重试」走 fallback=true，必须穿透缓存去站点重新拉，否则永远看到同一份旧数据
            if (!fallback) {
                cachedBody(cacheKey)?.let { hit ->
                    AppLog.i("echo-detail-cache: hit key=" + sourceBean.key + " id=" + id + " len=" + hit.length)
                    resultParser.json(detailResult, hit, sourceBean.key, "", requestToken)
                    return@withContext
                }
                staleCachedBody(cacheKey)?.let { stale ->
                    servedStale = true
                    AppLog.i("echo-detail-cache: stale-hit key=" + sourceBean.key + " id=" + id + " len=" + stale.length)
                    resultParser.json(detailResult, stale, sourceBean.key, "", requestToken)
                }
            }
            val json = BoundedCall.call(Callable<String> {
                val sp = ApiConfig.get().getCSP(sourceBean)
                val ids = ArrayList<String>()
                ids.add(id)
                try {
                    SpiderReaper.track(sp) { sp.detailContent(ids) }
                } catch (e: Exception) {
                    AppLog.i("echo--getDetail--error: " + e.message)
                    ""
                }
            }, if (fallback) 6_000L else sourceBean.playTimeoutSeconds() * 1000L, "echo--getDetail--" + sourceBean.key)
            val body = json.orEmpty()
            AppLog.i("echo-detail-body key=" + sourceBean.key + " id=" + id + " len=" + body.length
                    + " fallback=" + fallback + " head=" + body.take(200).replace('\n', ' '))
            if (servedStale && body.isBlank()) return@withContext
            // 正常响应才缓存：空响应/极短响应是站点故障或下架，缓存后会让失败态持续一段时间
            rememberBody(cacheKey, body)
            // 空响应 = 这个爬虫实例很可能在断网期间 init 失败后被缓存了（详见 JarLoader.invalidateSpider），
            // 丢掉它，下次请求会重建并重新 init —— 否则会一直空到重启 App。
            //
            // 但「这部剧下架」也是空响应，不能一次空就重建（重建要重新 init，代价不小）。
            // 判据 = 同一部片**连续**两次空才认定实例坏了：换一部片（含搜索换源）就重置计数，
            // 这样下架的单部片最多白重建一次，而真坏了实例能在第二次重试时自愈。
            val probeKey = sourceBean.key.orEmpty() + "|" + id
            if (body.isEmpty()) {
                val streak = (emptyStreak[probeKey] ?: 0) + 1
                if (streak >= 2) {
                    emptyStreak.remove(probeKey)
                    ApiConfig.get().invalidateSpider(sourceBean)
                } else {
                    emptyStreak[probeKey] = streak
                }
            } else {
                emptyStreak.remove(probeKey)
            }
            resultParser.json(detailResult, json, sourceBean.key, "", requestToken)
        }
    }

    private suspend fun detailFromApi(sourceBean: SourceBean, id: String, fallback: Boolean, requestToken: Int?) {
        val type = sourceBean.type
        val cacheKey = DetailResponseCache.key(sourceBean.key, id)
        var servedStale = false
        // 手动重试（fallback=true）穿透缓存
        if (!fallback) {
            cachedBody(cacheKey)?.let { hit ->
                AppLog.i("echo-detail-cache: hit key=" + sourceBean.key + " id=" + id + " len=" + hit.length)
                withContext(Dispatchers.IO) {
                    if (type == 0) {
                        resultParser.xml(detailResult, hit, sourceBean.key, "", requestToken)
                    } else {
                        resultParser.json(detailResult, hit, sourceBean.key, "", requestToken)
                    }
                }
                return
            }
            staleCachedBody(cacheKey)?.let { stale ->
                servedStale = true
                AppLog.i("echo-detail-cache: stale-hit key=" + sourceBean.key + " id=" + id + " len=" + stale.length)
                withContext(Dispatchers.IO) {
                    if (type == 0) {
                        resultParser.xml(detailResult, stale, sourceBean.key, "", requestToken)
                    } else {
                        resultParser.json(detailResult, stale, sourceBean.key, "", requestToken)
                    }
                }
            }
        }

        val extend = withContext(Dispatchers.IO) {
            if (fallback) {
                SourceHelper.getFixUrl(extendCache, gson, sourceBean.ext, 6L)
            } else {
                SourceHelper.getFixUrl(extendCache, gson, sourceBean.ext, sourceBean.playTimeoutSeconds().toLong())
            }
        }

        try {
            val body = SourceHelper.siteGet(sourceBean) {
                params("ac", if (type == 0) "videolist" else "detail")
                params("ids", id)
                if (extend != null && extend.isNotEmpty()) {
                    params("extend", extend)
                }
            }
            if (servedStale && body.isBlank()) return
            rememberBody(cacheKey, body)
            withContext(Dispatchers.IO) {
                if (type == 0) {
                    resultParser.xml(detailResult, body, sourceBean.key, "", requestToken)
                } else {
                    AppLog.i(body)
                    resultParser.json(detailResult, body, sourceBean.key, "", requestToken)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (servedStale) return
            withContext(Dispatchers.IO) { resultParser.json(detailResult, "", sourceBean.key, "", requestToken) }
        }
    }

    private fun createEmptyDetail(sourceKey: String?, requestToken: Int?): AbsXml {
        val data = AbsXml()
        data.sourceKey = sourceKey
        data.detailToken = requestToken
        return data
    }

    private fun createPushDetail(url: String?, sourceKey: String?, requestToken: Int?): AbsXml {
        val data = AbsXml()
        data.sourceKey = sourceKey
        data.detailToken = requestToken
        val movie = Movie()
        val videoList = ArrayList<Movie.Video>()
        movie.videoList = videoList
        val video = Movie.Video()
        video.id = url
        video.name = url
        // i18n: keep —— 以下是合成 Movie 的结构化数据(type/flag/`线路名$地址` 格式),会被持久化与比较,不能翻
        video.type = "推送"
        video.sourceKey = sourceKey
        val urlBean = Movie.Video.UrlBean()
        video.urlBean = urlBean
        val infoList = ArrayList<Movie.Video.UrlBean.UrlInfo>()
        urlBean.infoList = infoList
        val urlInfo = Movie.Video.UrlBean.UrlInfo()
        urlInfo.flag = "推送" // i18n: keep
        urlInfo.urls = "播放$url" // i18n: keep
        val beanList = ArrayList<Movie.Video.UrlBean.UrlInfo.InfoBean>()
        urlInfo.beanList = beanList
        beanList.add(Movie.Video.UrlBean.UrlInfo.InfoBean("播放", url)) // i18n: keep
        infoList.add(urlInfo)
        videoList.add(video)
        data.movie = movie
        return data
    }

}
