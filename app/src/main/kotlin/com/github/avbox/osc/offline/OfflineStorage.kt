package com.github.avbox.osc.offline

import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.AppLog
import java.io.File

/**
 * 应用内缓存（离线缓存）的目录规划与文件清理。
 *
 * 所有缓存都落在应用私有外部目录 `Android/data/<包名>/files/offline/` 下并写 `.nomedia`，
 * 相册与媒体库不可见、卸载即清；目录层级 `<vodId_剧名>/<线路>/<NNN_集名>/parts`。
 *
 * 纯路径计算部分（[sanitize] / [episodeRelativePath] / [formatSize]）不碰 Context，可单测。
 */
object OfflineStorage {

    // i18n: keep —— 目录名/占位名,不参与显示
    private const val ROOT_DIR = "offline"

    // i18n: keep
    private const val PARTS_DIR = "parts"

    /** 分片目录名（改写后的 m3u8 里用相对路径 `parts/seg_x.ts`） */
    const val PARTS_DIR_NAME = PARTS_DIR

    // i18n: keep
    private const val NO_MEDIA = ".nomedia"

    // i18n: keep —— 目录名占位
    private const val UNKNOWN = "unknown"

    // i18n: keep —— 线路缺失时的目录名占位
    private const val UNKNOWN_FLAG = "flag"

    // i18n: keep —— 分片文件名前缀
    const val SEGMENT_PREFIX = "seg_"

    // i18n: keep —— 本地索引文件名
    const val LOCAL_PLAYLIST = "index.m3u8"

    private const val MAX_NAME_LENGTH = 50

    fun baseDir(): File {
        val context = AppContextHolder.context()
        val external = context?.getExternalFilesDir(null)
        val base = File(external ?: context?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: "."), ROOT_DIR)
        if (!base.exists()) {
            val created = base.mkdirs()
            if (!created && !base.exists()) AppLog.e("echo-offline-store", "base dir create failed", null)
        }
        ensureNoMedia(base)
        return base
    }

    fun ensureNoMedia(dir: File) {
        if (!dir.exists()) return
        val marker = File(dir, NO_MEDIA)
        if (marker.exists()) return
        try {
            marker.createNewFile()
        } catch (th: Throwable) {
            AppLog.e("echo-offline-store", "nomedia create failed: " + th, null)
        }
    }

    /**
     * 本集缓存目录的**相对**层级：`<vodId_剧名>/<线路>/<NNN_集名>/`。
     * 抽成纯函数是为了单测（不碰磁盘）。
     */
    fun episodeRelativePath(
        vodId: String?,
        vodName: String?,
        flag: String?,
        episodeIndex: Int,
        episodeName: String?,
    ): String {
        val safeVodId = sanitize(vodId?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN)
        val safeVodName = sanitize(vodName?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN)
        val seriesDir = safeVodId + "_" + safeVodName
        val flagDir = sanitize(flag?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN_FLAG)
        val epDir = String.format(java.util.Locale.US, "%03d", episodeIndex + 1) + "_" +
            sanitize(episodeName?.trim()?.takeIf { it.isNotEmpty() } ?: UNKNOWN)
        return seriesDir + "/" + flagDir + "/" + epDir
    }

    fun episodeDir(
        vodId: String?,
        vodName: String?,
        flag: String?,
        episodeIndex: Int,
        episodeName: String?,
    ): File {
        val dir = File(baseDir(), episodeRelativePath(vodId, vodName, flag, episodeIndex, episodeName))
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IllegalStateException(OfflineFailure.STORAGE_UNAVAILABLE.name)
        }
        ensureNoMedia(dir)
        return dir
    }

    fun partsDir(episodeDir: File): File {
        val dir = File(episodeDir, PARTS_DIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IllegalStateException(OfflineFailure.STORAGE_UNAVAILABLE.name)
        }
        ensureNoMedia(dir)
        return dir
    }

    /** 目录名清洗：去掉路径分隔与各平台非法字符、控制字符，截断到 50 字符。 */
    fun sanitize(name: String?): String {
        if (name.isNullOrEmpty()) return UNKNOWN
        val cleaned = name.replace(INVALID_NAME_CHARS, "_").trim()
        val truncated = if (cleaned.length > MAX_NAME_LENGTH) cleaned.substring(0, MAX_NAME_LENGTH) else cleaned
        return truncated.ifEmpty { UNKNOWN }
    }

    fun dirSize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        val files = dir.listFiles() ?: return 0L
        var size = 0L
        for (file in files) {
            size += if (file.isDirectory) dirSize(file) else file.length()
        }
        return size
    }

    fun deleteRecursive(file: File?) {
        if (file == null || !file.exists()) return
        val children = file.listFiles()
        if (children != null) {
            for (child in children) deleteRecursive(child)
        }
        if (!file.delete()) AppLog.d("echo-offline-store", "delete failed: " + file.name)
    }

    /** 删除空的父目录，直到 baseDir（不含 baseDir 自身）。 */
    fun cleanEmptyParents(dir: File?) {
        val base = baseDir().absolutePath
        var current = dir
        while (current != null && current.absolutePath != base) {
            val children = current.listFiles()
            if (children != null && children.isNotEmpty()) return
            if (!current.delete()) return
            current = current.parentFile
        }
    }

    fun formatSize(bytes: Long): String = formatSizeText(bytes)

    /**
     * 从集名里解析体积提示，例如 `[701.98MB] D.陡.坡…E180.mp3` → 736,113,131 字节。
     *
     * 用途：夸父盘一类的源对 `Range` 只回 `Content-Range: bytes 0`（无总长）且
     * `Content-Length` 为 -1，真实总量拿不到 ⇒ 进度条全程没有百分比。集名里的体积
     * 是列表接口给出的提示值，虽然不精确（差个零头），但足以显示一个**近似**进度。
     *
     * 只认行首的方括号块，避免把剧名/年份里的数字误当体积；无匹配返回 0。
     */
    fun estimateSizeFromName(episodeName: String?): Long {
        val name = episodeName?.trim().orEmpty()
        if (name.isEmpty()) return 0L
        val match = SIZE_HINT.find(name) ?: return 0L
        val value = match.groupValues[1].toDoubleOrNull() ?: return 0L
        if (value <= 0.0) return 0L
        val unit = match.groupValues[2].uppercase()
        val scale = when (unit) {
            "KB" -> 1024.0
            "MB" -> 1024.0 * 1024.0
            "GB" -> 1024.0 * 1024.0 * 1024.0
            else -> return 0L
        }
        val bytes = (value * scale).toLong()
        return if (bytes > 0L) bytes else 0L
    }

    private val SIZE_HINT = Regex("^\\s*\\[\\s*([0-9]+(?:\\.[0-9]+)?)\\s*(KB|MB|GB)\\s*\\]", RegexOption.IGNORE_CASE)

    /** 网速文案（纯函数，可单测）：`1.2 MB/s`、`860 KB/s`；0 表示测不出，返回空串。 */
    fun formatSpeedText(bytesPerSecond: Long): String {
        if (bytesPerSecond <= 0) return ""
        val base = formatSizeText(bytesPerSecond)
        return base + "/s"
    }

    /** 纯函数版本：不碰磁盘，可直接单测。 */
    fun formatSizeText(bytes: Long): String {
        if (bytes < 0) return "0 B"
        if (bytes < 1024) return bytes.toString() + " B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(java.util.Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(java.util.Locale.US, "%.1f MB", mb)
        return String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
    }

    fun guessExt(url: String?, fallback: String): String {
        val path = url?.substringBefore('?')?.substringBefore('#') ?: return fallback
        val dot = path.lastIndexOf('.')
        if (dot <= 0 || dot == path.length - 1) return fallback
        val ext = path.substring(dot + 1).lowercase(java.util.Locale.US)
        if (ext.length > 5) return fallback
        return if (ext.all { it.isLetterOrDigit() }) ext else fallback
    }

    private val INVALID_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\r\\n\\t\\u0000-\\u001f]")
}
