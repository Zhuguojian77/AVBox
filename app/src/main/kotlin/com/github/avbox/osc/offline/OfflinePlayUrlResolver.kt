package com.github.avbox.osc.offline

import android.text.TextUtils
import com.github.catvod.crawler.SpiderReaper
import com.github.avbox.osc.api.ApiConfig
import com.github.avbox.osc.bean.ParseBean
import com.github.avbox.osc.sourcedata.SourceHelper
import com.github.avbox.osc.bean.SourceBean
import com.github.avbox.osc.util.AppLog
import com.github.avbox.osc.util.BoundedCall
import com.github.avbox.osc.util.ConfigDefaults
import com.github.avbox.osc.util.HeaderGuard
import com.github.avbox.osc.util.net.Http
import java.net.URLEncoder
import java.util.HashMap
import java.util.LinkedHashMap
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/**
 * 脱离播放会话解析某一集的真实直链（离线缓存用）。
 *
 * 规则与 [PlayLoader] 对齐：spider 走 `playerContent`，api 类源走直连/`?play=` 接口，
 * 结果 `parse=1` 时再走 JSON 解析接口（ParseBean type 1/2/3）。
 * **需要网页嗅探的集数明确返回 [OfflineFailure.SNIFF_UNSUPPORTED]**，不做后台 WebView。
 */
object OfflinePlayUrlResolver {

    class Resolved {
        @JvmField
        var ok: Boolean = false

        @JvmField
        var url: String? = null

        @JvmField
        var headers: HashMap<String, String>? = null

        @JvmField
        var failure: OfflineFailure? = null

        companion object {
            fun fail(failure: OfflineFailure): Resolved = Resolved().also {
                it.failure = failure
            }

            fun success(url: String, headers: HashMap<String, String>?): Resolved = Resolved().also {
                it.ok = true
                it.url = url
                it.headers = headers
            }
        }
    }

    /** spider 解析走 [BoundedCall]（自带超时与独立线程），这里保留池引用以便后续扩展。 */
    @Suppress("unused")
    private val parsePool: ExecutorService = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "offline-resolve").apply { isDaemon = true }
    }
    /**
     * 点播配置是否已解析完成。
     *
     * 离线缓存调度用它在起任务前把关：配置没就绪时 `getSource()` 必为 null，
     * 这时候解析只会得到假失败（热启动那 1 秒里能连烧 3 次自动重试）。
     * 由本对象代转，避免 `offline` 包直接依赖 `api`。
     */
    @JvmStatic
    fun isConfigReady(): Boolean = ApiConfig.get().isVodConfigReady()

    fun resolve(sourceKey: String?, flag: String?, rawUrl: String?): Resolved {
        if (TextUtils.isEmpty(rawUrl)) return Resolved.fail(OfflineFailure.RAW_URL_EMPTY)
        // 配置还没解析完（热启动/切源瞬间）时 getSource 必然返回 null，
        // 必须与「源真的被删了」区分开：前者不是任务失败，不能消耗自动重试额度。
        val config = ApiConfig.get()
        if (!config.isVodConfigReady()) return Resolved.fail(OfflineFailure.CONFIG_NOT_READY)
        val sourceBean = config.getSource(sourceKey)
            ?: return Resolved.fail(OfflineFailure.SOURCE_MISSING)
        val requestUrl = rawUrl.orEmpty()
        return try {
            when (sourceBean.type) {
                3 -> resolveFromSpider(sourceBean, flag, requestUrl)
                0, 1 -> resolveFromApi(sourceBean, requestUrl)
                4 -> resolveFromExtendedApi(sourceBean, flag, requestUrl)
                else -> Resolved.fail(OfflineFailure.SOURCE_MISSING)
            }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            Resolved.fail(OfflineFailure.RESOLVE_ERROR)
        }
    }

    private fun resolveFromSpider(sourceBean: SourceBean, flag: String?, requestUrl: String): Resolved {
        val json = BoundedCall.call(
            Callable<String> {
                try {
                    val spider = ApiConfig.get().getCSP(sourceBean) ?: return@Callable ""
                    SpiderReaper.track(spider) {
                        spider.playerContent(flag, requestUrl, ApiConfig.get().vipParseFlags)
                    }
                } catch (th: Throwable) {
                    AppLog.e("echo-offline-resolve", th)
                    ""
                }
            },
            sourceBean.playTimeoutSeconds() * 1000L,
            "offline-resolve-" + sourceBean.key,
        )
        if (TextUtils.isEmpty(json)) return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        val result = try {
            normalizePlayerResult(JSONObject(json.orEmpty())) ?: return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        }
        return resultFromPlayerJson(result, sourceBean)
    }

    private fun resolveFromApi(sourceBean: SourceBean, requestUrl: String): Resolved {
        val result = JSONObject()
        val playUrl = sourceBean.playerUrl.orEmpty().trim()
        if (ConfigDefaults.isVideoFormat(requestUrl) && playUrl.isEmpty()) {
            result.put("parse", 0)
            result.put("url", requestUrl)
        } else {
            result.put("parse", 1)
            result.put("url", requestUrl)
        }
        result.put("playUrl", playUrl)
        return resultFromPlayerJson(result, sourceBean)
    }

    private fun resolveFromExtendedApi(sourceBean: SourceBean, flag: String?, requestUrl: String): Resolved {
        val json = try {
            kotlinx.coroutines.runBlocking {
                SourceHelper.siteGet(sourceBean) {
                    params("play", requestUrl)
                    params("flag", flag)
                }
            }
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        }
        if (TextUtils.isEmpty(json)) return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        val result = try {
            normalizePlayerResult(JSONObject(json)) ?: return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        }
        return resultFromPlayerJson(result, sourceBean)
    }

    /** 把播放结果 JSON 归一化成「可直接下载的地址 + 请求头」。 */
    private fun resultFromPlayerJson(result: JSONObject, sourceBean: SourceBean?): Resolved {
        val playUrl = result.optString("playUrl", "")
        var url = result.optString("url", "")
        if (TextUtils.isEmpty(url)) return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        // 多地址数组：取第一个
        if (url.startsWith("[") && url.endsWith("]")) {
            url = try {
                val array = JSONArray(url)
                var picked = ""
                for (index in 0 until array.length()) {
                    val item = array.opt(index)
                    if (item is String && item.isNotEmpty()) {
                        picked = item
                        break
                    }
                }
                picked
            } catch (th: Throwable) {
                ""
            }
            if (url.isEmpty()) return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
        }
        if (url.startsWith("video://")) url = url.substring(8)
        if (url.startsWith("proxy://")) url = ConfigDefaults.checkReplaceProxy(url)

        val parse = result.optString("parse", "0") == "1" || result.optString("jx", "0") == "1"
        if (!parse) {
            val headers = mergedHeaders(result, sourceBean)
            if (!isHttpUrl(url)) return Resolved.fail(OfflineFailure.PLAY_INFO_EMPTY)
            return Resolved.success(url, headers)
        }
        // parse=1：走 JSON 解析接口
        return resolveByParse(url, playUrl, result, sourceBean)
    }

    private fun resolveByParse(
        url: String,
        playUrl: String,
        playerJson: JSONObject,
        sourceBean: SourceBean?,
    ): Resolved {
        val bean = chooseParseBean(playUrl) ?: return Resolved.fail(OfflineFailure.PARSE_UNAVAILABLE)
        val parsed = when (bean.type) {
            1 -> parseByJsonEndpoint(bean, url)
            2 -> parseByJsonExt(bean, url)
            3 -> parseByJsonExtMix(bean, url)
            0 -> null
            else -> null
        }
        if (bean.type == 0) {
            // 网页嗅探：明确不支持
            return Resolved.fail(OfflineFailure.SNIFF_UNSUPPORTED)
        }
        if (parsed == null) return Resolved.fail(OfflineFailure.PARSE_RESULT_INVALID)
        val resultUrl = parsed.optString("url", "")
        if (TextUtils.isEmpty(resultUrl)) return Resolved.fail(OfflineFailure.PARSE_RESULT_INVALID)
        val needsSniff = parsed.optInt("parse", 0) == 1
        if (needsSniff) return Resolved.fail(OfflineFailure.SNIFF_UNSUPPORTED)
        val headers = mergedHeaders(parsed, sourceBean) ?: mergedHeaders(playerJson, sourceBean)
        if (!isHttpUrl(resultUrl)) return Resolved.fail(OfflineFailure.PARSE_RESULT_INVALID)
        return Resolved.success(resultUrl, headers)
    }

    /** 与播放链路的 initParse 同口径选择 ParseBean。 */
    private fun chooseParseBean(playUrl: String): ParseBean? {
        if (playUrl.startsWith("json:")) {
            val bean = ParseBean()
            bean.type = 1
            bean.url = playUrl.substring(5)
            return bean
        }
        if (playUrl.startsWith("parse:")) {
            val name = playUrl.substring(6)
            val matched = ApiConfig.get().parseBeanList.firstOrNull { it.name == name }
            if (matched != null) return matched
        }
        if (playUrl.isEmpty()) {
            val default = ApiConfig.get().defaultParseBean
            if (default != null) return default
        }
        val bean = ParseBean()
        bean.type = 0
        bean.url = playUrl
        return bean
    }

    /** type 1：解析接口前缀 + 集数地址 */
    private fun parseByJsonEndpoint(bean: ParseBean, url: String): JSONObject? {
        val prefix = bean.url ?: return null
        val requestUrl = try {
            prefix + URLEncoder.encode(url, "UTF-8")
        } catch (th: Throwable) {
            prefix + url
        }
        val body = try {
            runBlockingHttp(requestUrl, bean.ext)
        } catch (th: Throwable) {
            null
        }
        if (TextUtils.isEmpty(body)) return null
        return jsonParse(url, body.orEmpty())
    }

    private fun parseByJsonExt(bean: ParseBean, url: String): JSONObject? {
        val jxs = LinkedHashMap<String, String>()
        for (parse in ApiConfig.get().parseBeanList) {
            if (parse.type != 1) continue
            val name = parse.name ?: continue
            val mixUrl = parse.mixUrl() ?: continue
            jxs[name] = mixUrl
        }
        val key = bean.url ?: return null
        return try {
            ApiConfig.get().jsonExt(key, jxs, url)
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            null
        }
    }

    private fun parseByJsonExtMix(bean: ParseBean, url: String): JSONObject? {
        val jxs = LinkedHashMap<String, HashMap<String, String>>()
        var extendName = ""
        for (parse in ApiConfig.get().parseBeanList) {
            val data = HashMap<String, String>()
            parse.url?.let { data["url"] = it }
            if (parse.url == bean.url) extendName = parse.name ?: ""
            data["type"] = parse.type.toString()
            parse.ext?.let { data["ext"] = it }
            val name = parse.name ?: continue
            jxs[name] = data
        }
        val key = bean.url ?: return null
        return try {
            ApiConfig.get().jsonExtMix("offline", key, extendName, jxs, url)
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            null
        }
    }

    private fun runBlockingHttp(url: String, ext: String?): String? {
        val headers = HashMap<String, String>()
        if (!ext.isNullOrEmpty()) {
            try {
                val json = JSONObject(ext)
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = json.optString(key, "")
                    if (!HeaderGuard.isSendable(key, value)) continue
                    headers[key] = value
                }
            } catch (ignored: Throwable) {
            }
        }
        return try {
            kotlinx.coroutines.runBlocking {
                Http.get(url) {
                    for ((key, value) in headers) headers(key, value)
                }
            }
        } catch (th: CancellationException) {
            null
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            null
        }
    }

    /** 与播放链路 jsonParse 同口径：data.url / url，`//` 补协议，ua/referer 转 header。 */
    private fun jsonParse(rawUrl: String, json: String): JSONObject? {
        return try {
            val root = JSONObject(json)
            val data = root.optJSONObject("data") ?: root
            var url = data.optString("url", root.optString("url", ""))
            if (url.startsWith("//")) url = "http:$url"
            if (url.startsWith("video://")) url = url.substring(8)
            url = ConfigDefaults.checkReplaceProxy(url)
            if (url.isEmpty()) return null
            val headers = JSONObject()
            val rootHeaders = SourceHelper.extractPlayHeaders(root)
            val dataHeaders = SourceHelper.extractPlayHeaders(data)
            mergeHeaders(headers, rootHeaders)
            mergeHeaders(headers, dataHeaders)
            val ua = data.optString("user-agent", root.optString("user-agent", ""))
            if (ua.trim().isNotEmpty()) headers.put("User-Agent", ua.trim())
            val referer = data.optString("referer", root.optString("referer", ""))
            if (referer.trim().isNotEmpty()) headers.put("Referer", referer.trim())
            val result = JSONObject()
            if (headers.length() > 0) result.put("header", headers)
            result.put("url", url)
            result.put("parse", if (data.optInt("parse", root.optInt("parse", 0)) == 1) 1 else 0)
            result
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            null
        }
    }

    private fun mergeHeaders(target: JSONObject, extra: Map<String, String>?) {
        if (extra == null || extra.isEmpty()) return
        for ((key, value) in extra) target.put(key, value)
    }

    private fun mergedHeaders(result: JSONObject, sourceBean: SourceBean?): HashMap<String, String>? {
        val headers = HashMap<String, String>()
        SourceHelper.extractPlayHeaders(result)?.let { headers.putAll(it) }
        val siteHeaders = sourceBean?.header
        if (siteHeaders != null) {
            for ((key, value) in siteHeaders) {
                if (!headers.containsKey(key)) headers[key] = value
            }
        }
        return if (headers.isEmpty()) null else headers
    }

    private fun normalizePlayerResult(result: JSONObject?): JSONObject? {
        if (result == null) return null
        return try {
            var url = result.optString("url", "")
            if (TextUtils.isEmpty(url)) return result
            if (url.startsWith("[") && url.endsWith("]")) {
                val array = JSONArray(url)
                for (index in 0 until array.length()) {
                    val item = array.opt(index)
                    if (item is String) {
                        var text = item
                        if (text.startsWith("proxy://")) {
                            text = ConfigDefaults.checkReplaceProxy(text)
                            array.put(index, text)
                        } else if (text.startsWith("video://")) {
                            text = text.substring(8)
                            array.put(index, text)
                        }
                    }
                }
                result.put("url", array.toString())
                result.put("parse", 0)
                return result
            }
            if (url.startsWith("video://")) {
                url = url.substring(8)
                result.put("url", url)
                result.put("parse", 1)
            } else if (url.startsWith("proxy://")) {
                url = ConfigDefaults.checkReplaceProxy(url)
                result.put("url", url)
                result.put("parse", 0)
            }
            result
        } catch (th: Throwable) {
            AppLog.e("echo-offline-resolve", th)
            result
        }
    }

    private fun isHttpUrl(url: String?): Boolean =
        !url.isNullOrEmpty() && (url.startsWith("http://") || url.startsWith("https://"))
}
