package com.github.avbox.osc.ui

import com.github.avbox.osc.bean.VodInfo
import com.github.avbox.osc.util.AppContextHolder
import com.github.avbox.osc.util.AppLog
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.util.UUID
import java.util.concurrent.Executors

internal object PlaybackHandoff {

    private const val DIR_NAME = "playback_handoff"
    private const val MAX_SLOTS = 4
    private const val TOKEN_MAX_LENGTH = 64
    private const val FILE_PREFIX = "vod-"
    private const val FILE_SUFFIX = ".bin"

    private val memory = object : LinkedHashMap<String, VodInfo>(MAX_SLOTS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, VodInfo>): Boolean = size > MAX_SLOTS
    }

    private val lock = Any()

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "playback-handoff").apply { isDaemon = true }
    }

    fun offer(vod: VodInfo?): String? {
        if (vod == null) return null
        val token = UUID.randomUUID().toString()
        synchronized(lock) { memory[token] = vod }
        val dir = directory()
        writer.execute {
            if (dir == null) return@execute
            try {
                writeTo(dir, token, vod)
                prune(dir)
            } catch (th: Throwable) {
                AppLog.e("PlaybackHandoff", th)
            }
        }
        return token
    }

    fun resolve(token: String?): VodInfo? {
        if (token == null || !isValidToken(token)) return null
        synchronized(lock) { memory[token]?.let { return it } }
        val dir = directory() ?: return null
        val restored = readFrom(dir, token) ?: return null
        synchronized(lock) { memory[token] = restored }
        return restored
    }

    internal fun writeTo(dir: File, token: String, vod: VodInfo) {
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("handoff dir missing")
        val temp = File(dir, fileName(token) + ".tmp")
        try {
            ObjectOutputStream(FileOutputStream(temp).buffered()).use { output ->
                output.writeObject(vod)
            }
            val target = File(dir, fileName(token))
            if (!temp.renameTo(target)) {
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) throw IllegalStateException("handoff rename failed")
            }
        } catch (th: Throwable) {
            temp.delete()
            throw th
        }
    }

    internal fun readFrom(dir: File, token: String): VodInfo? {
        val file = File(dir, fileName(token))
        if (!file.exists()) return null
        return try {
            ObjectInputStream(FileInputStream(file).buffered()).use { input ->
                input.readObject() as? VodInfo
            } ?: run {
                file.delete()
                null
            }
        } catch (th: Throwable) {
            AppLog.e("PlaybackHandoff", th)
            file.delete()
            null
        }
    }

    internal fun prune(dir: File, maxSlots: Int = MAX_SLOTS) {
        val files = dir.listFiles { file ->
            file.isFile && file.name.startsWith(FILE_PREFIX) && file.name.endsWith(FILE_SUFFIX)
        } ?: return
        if (files.size <= maxSlots) return
        files.sortBy { it.lastModified() }
        for (i in 0 until files.size - maxSlots) files[i].delete()
    }

    private fun directory(): File? {
        val filesDir = AppContextHolder.context()?.filesDir ?: return null
        val dir = File(filesDir, DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) return null
        return dir
    }

    private fun fileName(token: String): String = FILE_PREFIX + token + FILE_SUFFIX

    private fun isValidToken(token: String): Boolean {
        if (token.isEmpty() || token.length > TOKEN_MAX_LENGTH) return false
        for (ch in token) {
            val allowed = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-'
            if (!allowed) return false
        }
        return true
    }
}
