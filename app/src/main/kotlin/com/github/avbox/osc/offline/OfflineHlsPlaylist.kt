package com.github.avbox.osc.offline

import java.util.Locale

/**
 * HLS 播放列表的纯解析/改写：不碰网络与磁盘，可直接单测。
 *
 * 职责：
 * - 从 master 播放列表里选出码率最高的子流；
 * - 把媒体播放列表解析成「分片 + 密钥 + init 段」结构，并把 URI 改写成相对路径；
 * - 明确拒绝直播流（无 `#EXT-X-ENDLIST`）、`#EXT-X-BYTERANGE`、`SAMPLE-AES`。
 */
object OfflineHlsPlaylist {

    // i18n: keep —— HLS 协议标签
    const val HEADER_TAG = "#EXTM3U"

    private const val TAG_HEADER = HEADER_TAG

    // i18n: keep
    private const val TAG_ENDLIST = "#EXT-X-ENDLIST"

    // i18n: keep
    private const val TAG_STREAM_INF = "#EXT-X-STREAM-INF"

    // i18n: keep
    private const val TAG_KEY = "#EXT-X-KEY"

    // i18n: keep
    private const val TAG_MAP = "#EXT-X-MAP"

    // i18n: keep
    private const val TAG_BYTERANGE = "#EXT-X-BYTERANGE"

    // i18n: keep
    private const val TAG_MEDIA_SEQUENCE = "#EXT-X-MEDIA-SEQUENCE:"

    // i18n: keep
    private const val TAG_INF = "#EXTINF:"

    // i18n: keep
    private const val ATTR_METHOD_NONE = "METHOD=NONE"

    // i18n: keep
    private const val ATTR_SAMPLE_AES = "SAMPLE-AES"

    // i18n: keep
    private const val PATH_KEYS = "keys/"

    private val URI_ATTR = Regex("URI=\"([^\"]+)\"")
    private val IV_ATTR = Regex("IV=0[xX]([0-9a-fA-F]+)")
    private val BANDWIDTH_ATTR = Regex("BANDWIDTH=(\\d+)")
    private val RESOLUTION_ATTR = Regex("RESOLUTION=(\\d+)x(\\d+)")

    class Segment(
        val remoteUrl: String,
        val localName: String,
        val keyLocalName: String?,
        val iv: String?,
        val initLocalName: String?,
        val sequence: Long,
    )

    class KeyFile(val remoteUrl: String, val localName: String)

    class InitFile(val remoteUrl: String, val localName: String)

    class ParseResult(
        val segments: List<Segment>,
        val keys: List<KeyFile>,
        val inits: List<InitFile>,
        /** 改写后的播放列表（分片/密钥/init 全部为相对路径） */
        val rewritten: String,
        val newline: String,
        /** 播放列表里所有 `#EXTINF` 时长之和（秒）；用于估算总时长与进度 */
        val durationSeconds: Double = 0.0,
    )

    sealed interface Outcome {
        data class Ok(val result: ParseResult) : Outcome

        data class Fail(val failure: OfflineFailure) : Outcome
    }

    /** 是否为 master 播放列表（含 `#EXT-X-STREAM-INF`）。 */
    fun isMasterPlaylist(content: String): Boolean = content.contains(TAG_STREAM_INF)

    /** 是否含结束标记（直播流没有）。 */
    fun hasEndList(content: String): Boolean = content.contains(TAG_ENDLIST)

    /** 基础校验：空内容 / 非 `#EXTM3U` 开头。 */
    fun isValid(content: String?): Boolean {
        if (content.isNullOrEmpty()) return false
        val trimmed = content.removePrefix("\uFEFF")
        return trimmed.startsWith(TAG_HEADER)
    }

    data class Variant(val url: String, val bandwidth: Long, val resolutionPixels: Long)

    /**
     * 从 master 播放列表里挑码率最高的子流（同码率比分辨率）。
     */
    fun pickBestVariant(content: String, playlistUrl: String): String? {
        val newline = if (content.contains("\r\n")) "\r\n" else "\n"
        val lines = content.split(newline)
        val base = baseOf(playlistUrl)
        val variants = ArrayList<Variant>()
        for (index in lines.indices) {
            val line = lines[index].trim()
            if (!line.startsWith(TAG_STREAM_INF)) continue
            val next = nextUriLine(lines, index) ?: continue
            val bandwidth = BANDWIDTH_ATTR.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            val pixels = RESOLUTION_ATTR.find(line)?.let { match ->
                val width = match.groupValues.getOrNull(1)?.toLongOrNull() ?: 0L
                val height = match.groupValues.getOrNull(2)?.toLongOrNull() ?: 0L
                width * height
            } ?: 0L
            variants.add(Variant(resolveUrl(base, next), bandwidth, pixels))
        }
        return OfflineHlsPlaylist.pickBest(variants)?.url
    }

    /** 纯函数：按码率、再按分辨率挑最高（同分时取先出现的，保证结果稳定）。 */
    fun pickBest(variants: List<Variant>): Variant? {
        var best: Variant? = null
        for (variant in variants) {
            val current = best
            if (current == null ||
                variant.bandwidth > current.bandwidth ||
                (variant.bandwidth == current.bandwidth && variant.resolutionPixels > current.resolutionPixels)
            ) {
                best = variant
            }
        }
        return best
    }

    /**
     * 解析媒体播放列表并改写为相对路径。
     */
    fun parseMedia(content: String, playlistUrl: String): Outcome {
        if (!isValid(content)) return Outcome.Fail(OfflineFailure.PLAYLIST_INVALID)
        if (!hasEndList(content)) return Outcome.Fail(OfflineFailure.PLAYLIST_LIVE_UNSUPPORTED)

        val newline = if (content.contains("\r\n")) "\r\n" else "\n"
        val lines = content.split(newline)
        val base = baseOf(playlistUrl)

        val keys = LinkedHashMap<String, KeyFile>()
        val inits = LinkedHashMap<String, InitFile>()
        val segments = ArrayList<Segment>()
        val rewritten = ArrayList<String>(lines.size)

        var mediaSequence = 0L
        var currentKey: String? = null
        var currentIv: String? = null
        var currentInit: String? = null
        var durationSeconds = 0.0

        for (raw in lines) {
            var line = raw
            when {
                line.startsWith(TAG_BYTERANGE) -> return Outcome.Fail(OfflineFailure.PLAYLIST_BYTERANGE_UNSUPPORTED)

                line.startsWith(TAG_INF) -> {
                    durationSeconds += extInfDuration(line)
                }

                line.startsWith(TAG_MEDIA_SEQUENCE) -> {
                    mediaSequence = line.substring(TAG_MEDIA_SEQUENCE.length).trim().toLongOrNull() ?: mediaSequence
                }

                line.startsWith(TAG_KEY) -> {
                    currentKey = null
                    currentIv = null
                    if (!line.contains(ATTR_METHOD_NONE)) {
                        if (line.contains(ATTR_SAMPLE_AES)) {
                            return Outcome.Fail(OfflineFailure.PLAYLIST_SAMPLE_AES_UNSUPPORTED)
                        }
                        val uri = URI_ATTR.find(line)?.groupValues?.getOrNull(1)
                        if (uri != null) {
                            val keyUrl = resolveUrl(base, uri)
                            val localName = keys.getOrPut(keyUrl) {
                                KeyFile(keyUrl, PATH_KEYS + md5Of(keyUrl) + ".key")
                            }.localName
                            currentKey = localName
                            // 密钥文件落在 parts/ 下，播放列表里必须同步加 parts/ 前缀，
                            // 否则本地播放取不到密钥（分片降级模式会整片解不出来）
                            line = line.replace(
                                "URI=\"" + uri + "\"",
                                "URI=\"" + OfflineStorage.PARTS_DIR_NAME + "/" + localName + "\"",
                            )
                        }
                        currentIv = IV_ATTR.find(line)?.groupValues?.getOrNull(1)
                    }
                }

                line.startsWith(TAG_MAP) -> {
                    currentInit = null
                    val uri = URI_ATTR.find(line)?.groupValues?.getOrNull(1)
                    if (uri != null) {
                        val initUrl = resolveUrl(base, uri)
                        val localName = inits.getOrPut(initUrl) {
                            InitFile(initUrl, "init_" + md5Of(initUrl) + "." + OfflineStorage.guessExt(initUrl, "mp4"))
                        }.localName
                        currentInit = localName
                        // 同密钥：init 段落在 parts/ 下，相对路径要带前缀
                        line = line.replace(
                            "URI=\"" + uri + "\"",
                            "URI=\"" + OfflineStorage.PARTS_DIR_NAME + "/" + localName + "\"",
                        )
                    }
                }

                line.isNotEmpty() && !line.startsWith("#") -> {
                    val remoteUrl = resolveUrl(base, line.trim())
                    val ext = OfflineStorage.guessExt(remoteUrl, "ts")
                    val localName = OfflineStorage.SEGMENT_PREFIX + segments.size + "." + ext
                    segments.add(
                        Segment(
                            remoteUrl = remoteUrl,
                            localName = localName,
                            keyLocalName = currentKey,
                            iv = currentIv,
                            initLocalName = currentInit,
                            sequence = mediaSequence,
                        ),
                    )
                    mediaSequence++
                    line = OfflineStorage.PARTS_DIR_NAME + "/" + localName
                }
            }
            rewritten.add(line)
        }

        if (segments.isEmpty()) return Outcome.Fail(OfflineFailure.PLAYLIST_NO_SEGMENTS)

        val builder = StringBuilder()
        for (line in rewritten) builder.append(line).append(newline)
        return Outcome.Ok(
            ParseResult(
                segments = segments,
                keys = keys.values.toList(),
                inits = inits.values.toList(),
                rewritten = builder.toString(),
                newline = newline,
                durationSeconds = durationSeconds,
            ),
        )
    }

    /** 解析 `#EXTINF:4.000,` 的时长；无效返回 0。 */
    fun extInfDuration(line: String): Double {
        val body = line.removePrefix(TAG_INF)
        val value = body.substringBefore(',').trim()
        return value.toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() } ?: 0.0
    }

    /** 相对地址补全为绝对地址。 */
    fun resolveUrl(base: String, url: String): String {
        if (url.startsWith("http://") || url.startsWith("https://")) return url
        if (url.startsWith("//")) return "https:" + url
        if (url.startsWith("/")) {
            val origin = originOf(base)
            return if (origin != null) origin + url else base + url.removePrefix("/")
        }
        return base + url
    }

    fun baseOf(playlistUrl: String): String {
        val query = playlistUrl.indexOf('?')
        val hash = playlistUrl.indexOf('#')
        val cut = listOf(query, hash).filter { it >= 0 }.minOrNull() ?: playlistUrl.length
        val clean = playlistUrl.substring(0, cut)
        val slash = clean.lastIndexOf('/')
        return if (slash >= 0) clean.substring(0, slash + 1) else clean + "/"
    }

    private fun originOf(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return null
        val pathStart = url.indexOf('/', schemeEnd + 3)
        return if (pathStart < 0) url else url.substring(0, pathStart)
    }

    private fun nextUriLine(lines: List<String>, streamInfIndex: Int): String? {
        for (index in streamInfIndex + 1 until lines.size) {
            val line = lines[index].trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) continue
            return line
        }
        return null
    }

    // 本地 MD5：不依赖 android.util/android.text，纯函数可直接单测
    private fun md5Of(value: String): String {
        return try {
            val digest = java.security.MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
            val builder = StringBuilder(digest.size * 2)
            for (byte in digest) {
                val int = byte.toInt() and 0xFF
                builder.append(HEX[int ushr 4]).append(HEX[int and 0x0F])
            }
            builder.toString()
        } catch (th: Throwable) {
            value.hashCode().toString(16)
        }
    }

    private val HEX = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    /** 解密 IV：显式 IV 优先，缺省时按 HLS 规范用分片序号。 */
    fun ivBytes(explicitIv: String?, sequence: Long): ByteArray {
        val iv = ByteArray(16)
        if (!explicitIv.isNullOrEmpty()) {
            val parsed = hexToBytes(explicitIv)
            val copyLength = minOf(parsed.size, 16)
            System.arraycopy(parsed, 0, iv, 16 - copyLength, copyLength)
            return iv
        }
        var seq = sequence
        for (index in 15 downTo 8) {
            iv[index] = (seq and 0xFF).toByte()
            seq = seq ushr 8
        }
        return iv
    }

    fun hexToBytes(hex: String): ByteArray {
        var value = hex.trim().lowercase(Locale.US)
        if (value.length % 2 != 0) value = "0" + value
        val bytes = ByteArray(value.length / 2)
        for (index in bytes.indices) {
            val high = Character.digit(value[index * 2], 16)
            val low = Character.digit(value[index * 2 + 1], 16)
            if (high < 0 || low < 0) return ByteArray(0)
            bytes[index] = ((high shl 4) or low).toByte()
        }
        return bytes
    }
}
