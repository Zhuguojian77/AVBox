package com.github.avbox.osc.sourcedata

import com.github.avbox.osc.bean.AbsXml
import com.github.avbox.osc.bean.Movie
import com.github.avbox.osc.bean.SourceBean
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.BoundedCall
import com.github.avbox.osc.util.KV
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLDecoder
import java.util.ArrayList
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap

class DetailLoader(
    private val gson: Gson,
    private val extendCache: ConcurrentHashMap<String, String>,
    private val detailResult: SourceChannel<AbsXml?>,
    private val resultParser: SourceResultParser,
    private val detailCache: DetailMemoryCache = SourceRuntimeState.detailCache,
) {

    private class Route(val key: String?, val id: String)

    private val emptyStreak = ConcurrentHashMap<String, Int>()

    suspend fun getDetail(sourceKey: String?, urlid: String) {
        getDetail(sourceKey, urlid, false)
    }

    suspend fun getDetail(sourceKey: String?, urlid: String, fallback: Boolean) {
        getDetail(sourceKey, urlid, fallback, null)
    }

    suspend fun getDetail(sourceKey: String?, urlid: String, fallback: Boolean, requestToken: Int?) {
        val route = routeOf(sourceKey, urlid)
        val key = route.key
        val id = route.id

        val sourceBean = SourceRegistry.get().source(key)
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

    fun invalidate(sourceKey: String?, urlid: String) {
        val route = routeOf(sourceKey, urlid)
        detailCache.invalidate(DetailMemoryCache.key(route.key, route.id))
        DetailResponseCache.remove(DetailResponseCache.key(route.key, route.id)) { key -> KV.delete(key) }
    }

    fun hasCachedDetail(sourceKey: String?, id: String): Boolean =
        DetailResponseCache.peekMemory(
            DetailResponseCache.key(sourceKey, id),
            System.currentTimeMillis(),
        )

    private fun readResponseEntry(key: String): DetailResponseCache.Entry? {
        val body: String = KV.get(key, "")
        val at: Long = KV.get(DetailResponseCache.atKey(key), 0L)
        return if (body.isEmpty()) null else DetailResponseCache.Entry(body, at)
    }

    private fun cachedBody(cacheKey: String): String? = try {
        DetailResponseCache.read(cacheKey, System.currentTimeMillis()) { key -> readResponseEntry(key) }
    } catch (e: Exception) {
        null
    }

    private fun staleCachedBody(cacheKey: String): String? = try {
        DetailResponseCache.readStale(cacheKey, System.currentTimeMillis()) { key -> readResponseEntry(key) }
    } catch (e: Exception) {
        null
    }

    private fun rememberBody(cacheKey: String, body: String?) {
        try {
            DetailResponseCache.write(cacheKey, body, System.currentTimeMillis()) { key, entry ->
                KV.put(key, entry.body)
                KV.put(DetailResponseCache.atKey(key), entry.at)
            }
        } catch (e: Exception) {
            AppLog.d("DetailLoader", "echo-detail-cache-write-failed " + e.message)
        }
    }

    private fun routeOf(sourceKey: String?, urlid: String): Route {
        var key = sourceKey
        var id = urlid
        if (id.startsWith("push://") && SourceRegistry.get().source(PushUrlParser.PUSH_AGENT) != null) {
            var pushUrl = id.substring(7)
            if (pushUrl.startsWith("b64:")) {
                try {
                    pushUrl = String(decodeBase64Url(pushUrl.substring(4)), Charsets.UTF_8)
                } catch (e: Exception) {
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
        return Route(key, id)
    }

    private suspend fun detailFromSpider(sourceBean: SourceBean, id: String, fallback: Boolean, requestToken: Int?) {
        withContext(Dispatchers.IO) {
            val cacheKey = DetailMemoryCache.key(sourceBean.key, id)
            val responseKey = DetailResponseCache.key(sourceBean.key, id)
            val cached = detailCache.get(cacheKey)
            if (cached != null) {
                AppLog.i("echo-detail-cache-hit key=" + sourceBean.key + " id=" + id + " from=spider len=" + cached.length)
                resultParser.json(detailResult, cached, sourceBean.key, "", requestToken)
                return@withContext
            }
            var servedStale = false
            if (!fallback) {
                cachedBody(responseKey)?.let { hit ->
                    AppLog.i("echo-detail-cache-hit key=" + sourceBean.key + " id=" + id + " from=spider-persist len=" + hit.length)
                    detailCache.put(cacheKey, hit)
                    resultParser.json(detailResult, hit, sourceBean.key, "", requestToken)
                    return@withContext
                }
                staleCachedBody(responseKey)?.let { stale ->
                    servedStale = true
                    AppLog.i("echo-detail-cache-stale-hit key=" + sourceBean.key + " id=" + id + " len=" + stale.length)
                    resultParser.json(detailResult, stale, sourceBean.key, "", requestToken)
                }
            }
            val json = BoundedCall.call(Callable<String?> {
                val ids = ArrayList<String>()
                ids.add(id)
                try {
                    SourceRegistry.get().spider(sourceBean)?.detail(ids)
                } catch (e: Exception) {
                    AppLog.i("echo--getDetail--error: " + e.message)
                    ""
                }
            }, if (fallback) 6_000L else SourceRuntimeState.timeoutSeconds(sourceBean) * 1000L, "echo--getDetail--" + sourceBean.key)
            val body = json.orEmpty()
            if (servedStale && body.isBlank()) return@withContext
            AppLog.i("echo-detail-body key=" + sourceBean.key + " id=" + id + " len=" + body.length
                    + " fallback=" + fallback + " head=" + body.take(200).replace('\n', ' '))
            rememberBody(responseKey, body)
            val probeKey = sourceBean.key.orEmpty() + "|" + id
            if (body.isEmpty()) {
                val streak = (emptyStreak[probeKey] ?: 0) + 1
                if (streak >= 2) {
                    emptyStreak.remove(probeKey)
                    SourceRegistry.get().invalidateSpider(sourceBean)
                } else {
                    emptyStreak[probeKey] = streak
                }
            } else {
                emptyStreak.remove(probeKey)
            }
            val parsed = resultParser.json(detailResult, json, sourceBean.key, "", requestToken)
            if (parsed?.movie?.videoList?.isNotEmpty() == true) {
                detailCache.put(cacheKey, body)
            }
        }
    }

    private suspend fun detailFromApi(sourceBean: SourceBean, id: String, fallback: Boolean, requestToken: Int?) {
        val type = sourceBean.type
        val cacheKey = DetailMemoryCache.key(sourceBean.key, id)
        val cached = detailCache.get(cacheKey)
        if (cached != null) {
            AppLog.i("echo-detail-cache-hit key=" + sourceBean.key + " id=" + id + " type=" + type
                    + " len=" + cached.length)
            withContext(Dispatchers.IO) {
                if (type == 0) {
                    resultParser.xml(detailResult, cached, sourceBean.key, "", requestToken)
                } else {
                    resultParser.json(detailResult, cached, sourceBean.key, "", requestToken)
                }
            }
            return
        }

        val responseKey = DetailResponseCache.key(sourceBean.key, id)
        var servedStale = false
        if (!fallback) {
            cachedBody(responseKey)?.let { hit ->
                AppLog.i("echo-detail-cache-hit key=" + sourceBean.key + " id=" + id + " type=" + type
                        + " from=api-persist len=" + hit.length)
                detailCache.put(cacheKey, hit)
                withContext(Dispatchers.IO) {
                    if (type == 0) {
                        resultParser.xml(detailResult, hit, sourceBean.key, "", requestToken)
                    } else {
                        resultParser.json(detailResult, hit, sourceBean.key, "", requestToken)
                    }
                }
                return
            }
            staleCachedBody(responseKey)?.let { stale ->
                servedStale = true
                AppLog.i("echo-detail-cache-stale-hit key=" + sourceBean.key + " id=" + id + " type=" + type
                        + " len=" + stale.length)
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
            rememberBody(responseKey, body)
            withContext(Dispatchers.IO) {
                val parsed = if (type == 0) {
                    resultParser.xml(detailResult, body, sourceBean.key, "", requestToken)
                } else {
                    AppLog.i(body)
                    resultParser.json(detailResult, body, sourceBean.key, "", requestToken)
                }
                if (parsed?.movie?.videoList?.isNotEmpty() == true) {
                    detailCache.put(cacheKey, body)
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
