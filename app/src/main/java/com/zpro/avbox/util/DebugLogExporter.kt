package com.zpro.avbox.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.zpro.avbox.io.FileUtils
import java.io.File
import java.io.IOException

/**
 * 调试日志的导出入口。
 *
 * 日志本来只写在应用私有目录 `files/preload_debug.log`，普通文件管理器看不到，
 * 用户无法自行取用。这里把它复制到**外置私有目录**（`Android/data/<包名>/files/logs/`，
 * 文件管理器可浏览）并通过 FileProvider 分享出去，两种方式都能拿到。
 */
object DebugLogExporter {

    // i18n: keep —— 输出目录/文件名
    private const val EXPORT_DIR = "logs"

    // i18n: keep
    private const val EXPORT_NAME = "avbox-debug.log"

    /** 当前日志源（debug 包才有内容）。 */
    fun sourceFiles(context: Context): List<File> {
        val dir = context.filesDir ?: return emptyList()
        return listOf(File(dir, "preload_debug.log"), File(dir, "preload_debug.log.1"))
            .filter { it.exists() && it.length() > 0 }
    }

    /**
     * 把日志复制到外置私有目录并返回目标文件。
     *
     * @return 目标文件；没有任何日志时返回 null
     */
    fun export(context: Context): File? {
        val sources = sourceFiles(context)
        if (sources.isEmpty()) return null
        val external = context.getExternalFilesDir(null) ?: context.filesDir ?: return null
        val dir = File(external, EXPORT_DIR)
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) return null
        val target = File(dir, EXPORT_NAME)
        try {
            if (target.exists()) target.delete()
            // 轮转文件在前（更旧），新日志追加在后，时间顺序才正确
            target.outputStream().use { out ->
                for (source in sources.sortedByDescending { it.name.endsWith(".1") }) {
                    out.write((source.readText(Charsets.UTF_8)).toByteArray(Charsets.UTF_8))
                }
            }
            return if (target.length() > 0) target else null
        } catch (th: Throwable) {
            AppLog.e("DebugLogExporter", th)
            return null
        }
    }

    /** 一键分享：把导出的日志通过系统分享面板发出去（微信/文件管理器均可）。 */
    fun share(context: Context): Boolean {
        val file = export(context) ?: return false
        return try {
            val uri = FileProvider.getUriForFile(
                context,
                context.packageName + ".fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, null))
            true
        } catch (th: Throwable) {
            AppLog.e("DebugLogExporter", th)
            false
        }
    }

    /** 日志文件大小，用于设置页展示。 */
    fun totalSize(context: Context): Long = sourceFiles(context).sumOf { it.length() }

    @Throws(IOException::class)
    fun copyTo(source: File, dest: File) {
        FileUtils.copyFile(source, dest)
    }
}
