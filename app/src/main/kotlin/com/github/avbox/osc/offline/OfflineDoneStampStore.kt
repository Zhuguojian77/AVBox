package com.github.avbox.osc.offline

import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.AppLog
import java.io.File

internal object OfflineDoneStampStore {

    private const val FILE_NAME = "offline_verified.json"
    private const val STAMP_VERSION = 1

    fun signature(file: File): String {
        if (!file.exists()) return ""
        return STAMP_VERSION.toString() + "|" + file.absolutePath.hashCode() + "|" +
            file.length() + "|" + file.lastModified()
    }

    fun load(): MutableMap<Int, String> {
        val file = stampFile() ?: return HashMap()
        if (!file.exists()) return HashMap()
        return try {
            decode(file.readText())
        } catch (th: Throwable) {
            AppLog.e("OfflineDoneStampStore", th)
            HashMap()
        }
    }

    fun save(stamps: Map<Int, String>) {
        val file = stampFile() ?: return
        try {
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(encode(stamps))
            if (!temp.renameTo(file)) {
                file.delete()
                if (!temp.renameTo(file)) throw IllegalStateException("offline stamp rename failed")
            }
        } catch (th: Throwable) {
            AppLog.e("OfflineDoneStampStore", th)
        }
    }

    internal fun encode(stamps: Map<Int, String>): String =
        stamps.entries.joinToString("\n") { it.key.toString() + "\t" + it.value }

    internal fun decode(text: String): MutableMap<Int, String> {
        val out = HashMap<Int, String>()
        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            val sep = line.indexOf('\t')
            if (sep <= 0) continue
            val id = line.substring(0, sep).toIntOrNull() ?: continue
            out[id] = line.substring(sep + 1)
        }
        return out
    }

    private fun stampFile(): File? {
        val filesDir = AppContextHolder.context()?.filesDir ?: return null
        return File(filesDir, FILE_NAME)
    }
}
