package com.github.avbox.osc.offline

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale

/**
 * 文件头嗅探：识别「下载回来其实是网页/播放列表/占位图」的假成功，
 * 以及防盗链源把真视频包一层图片头的形态。
 *
 * 纯字节判定，可直接单测。
 */
object OfflineContentSniff {

    private const val HEAD_SIZE = 512

    fun sniff(file: File?, size: Int = HEAD_SIZE): ByteArray {
        if (file == null || !file.exists()) return ByteArray(0)
        var stream: FileInputStream? = null
        return try {
            stream = FileInputStream(file)
            val buffer = ByteArray(size)
            val read = stream.read(buffer)
            if (read <= 0) ByteArray(0) else buffer.copyOf(read)
        } catch (th: Throwable) {
            ByteArray(0)
        } finally {
            try {
                stream?.close()
            } catch (ignored: Throwable) {
            }
        }
    }

    fun isM3u8(head: ByteArray): Boolean = textStartsWith(head, "#EXTM3U")

    fun isHtml(head: ByteArray): Boolean {
        val text = head.take(HEAD_SIZE).toByteArray().toString(Charsets.UTF_8)
            .trimStart('\uFEFF', ' ', '\r', '\n', '\t')
            .lowercase(Locale.US)
        return text.startsWith("<!doctype") || text.startsWith("<html") ||
            text.startsWith("<?xml") || text.startsWith("<head") || text.startsWith("<body")
    }

    /** PNG / BMP / GIF / JPEG 等图片文件头 */
    fun isImageHead(head: ByteArray): Boolean = imagePayloadOffset(head) >= 0

    /** 空文件、全零、明显非媒体内容 */
    fun isGarbageHead(head: ByteArray): Boolean {
        if (head.isEmpty()) return true
        if (head.all { it == 0.toByte() }) return true
        return isM3u8(head) || isHtml(head) || isImageHead(head)
    }

    /** gzip 魔数 `1F 8B`：说明拿到的是压缩流而不是媒体本体。 */
    fun isGzipHead(head: ByteArray): Boolean =
        head.size >= 2 && head[0] == 0x1F.toByte() && head[1] == 0x8B.toByte()

    /**
     * 若文件是 gzip 压缩流，就地解压。
     *
     * 为什么需要：下载侧强制 `Accept-Encoding: identity` 以避免 OkHttp 剥掉 `Content-Length`，
     * 但源站（尤其网盘类 spider 的本地服务）可能无视该头仍然 gzip。此时 OkHttp 只解压
     * **自己**请求的 gzip，不会解压响应里自带的 ⇒ 视频被原样按压缩字节落盘，
     * 表现 = 体积对得上、播放器「所有解封装器都读不了」。
     *
     * @return true 表示已解压并替换原文件；false 表示不是 gzip 或解压失败（原文件保持不动）
     */
    fun expandGzipIfNeeded(file: File?): Boolean {
        if (file == null || !file.exists() || file.length() <= 0) return false
        if (!isGzipHead(sniff(file, 2))) return false
        val temp = File(file.parentFile, file.name + ".ungzip")
        return try {
            java.util.zip.GZIPInputStream(FileInputStream(file).buffered(BUFFER_SIZE)).use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            if (temp.length() <= 0) {
                temp.delete()
                return false
            }
            if (file.delete() && temp.renameTo(file)) {
                true
            } else {
                temp.delete()
                false
            }
        } catch (th: Throwable) {
            temp.delete()
            false
        }
    }

    private const val BUFFER_SIZE = 64 * 1024

    /**
     * 按**字节头**判定容器类型，返回短名（`mp4` / `ts` / `mkv` / `flv` / `avi` / `ps` /
     * `ogg` / `flac` / `mp3` / `aac` / `wav`），无法识别返回 null。
     *
     * 为什么不用平台 `MediaExtractor` 做这道判定：它比播放内核（media3）支持的容器窄得多，
     * mkv/flv/MPEG-PS/部分 mp4 变体一律读不出轨道 ⇒ 会把**能播的文件**判成「内容非视频」。
     * 这里只做「是不是媒体容器」的正向识别，能不能真正解码交给播放器。
     */
    fun detectContainer(head: ByteArray): String? {
        if (head.size < 8) return null
        // ISO BMFF：MP4 / MOV / fMP4（moov 在前的、分片 styp/moof 的、纯 mdat 的）
        when (asciiAt(head, 4, 4)) {
            "ftyp", "styp", "moov", "moof", "mdat", "free", "wide", "skip", "pnot", "uuid" -> return "mp4"
        }
        if (hasTsSync(head)) return "ts"
        // Matroska / WebM：1A 45 DF A3
        if (head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
            head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()
        ) {
            return "mkv"
        }
        if (asciiAt(head, 0, 3) == "FLV") return "flv"
        if (asciiAt(head, 0, 4) == "RIFF") {
            when (asciiAt(head, 8, 4)) {
                "AVI " -> return "avi"
                "WAVE" -> return "wav"
            }
        }
        if (asciiAt(head, 0, 4) == "OggS") return "ogg"
        if (asciiAt(head, 0, 4) == "fLaC") return "flac"
        // ID3 标签头也算 MP3
        if (asciiAt(head, 0, 3) == "ID3") return "mp3"
        // 帧同步：ADTS(AAC) 的第二字节只能是 F0/F1/F8/F9（layer 位必须为 00），
        // 其余 0xFFE_ 是 MPEG 音频（含 MP3）；JPEG 的 FFD8 高位是 C，不会误命中
        if (byteAt(head, 0) == 0xFF) {
            val second = byteAt(head, 1)
            if (second == 0xF0 || second == 0xF1 || second == 0xF8 || second == 0xF9) return "aac"
            if ((second and 0xE0) == 0xE0) return "mp3"
        }
        // MPEG-PS（00 00 01 BA）/ MPEG-V（00 00 01 B3）
        if (byteAt(head, 0) == 0 && byteAt(head, 1) == 0 && byteAt(head, 2) == 1) {
            when (byteAt(head, 3)) {
                0xBA, 0xB3 -> return "ps"
            }
        }
        return null
    }

    /** 字节头是否属于已知媒体容器（正向判定，见 [detectContainer]）。 */
    fun isKnownContainer(head: ByteArray): Boolean = detectContainer(head) != null

    /**
     * 若文件头是图片包装（源站给 ts 套了 PNG/BMP 头），原地剥离图片头。
     *
     * @return `>= 0` 表示文件可用（0 = 无需剥离；> 0 = 已剥离的字节数）；
     *         `-1` 表示确认是纯图片/网页，没有视频负载。
     */
    fun stripImageWrapper(file: File?): Int {
        if (file == null || !file.exists() || file.length() <= 0) return -1
        val head = sniff(file, 2048)
        if (isM3u8(head) || isHtml(head)) return -1
        val offset = imagePayloadOffset(head)
        if (offset < 0) return 0
        // 判断图片头之后是否真有媒体负载（TS 同步字节 / fMP4 box / MP4 ftyp）
        val payload = if (offset > 0 && offset < head.size) head.copyOfRange(offset, head.size) else head
        if (!looksLikeMediaPayload(payload)) return -1
        if (offset <= 0) return 0
        return if (stripPrefix(file, offset)) offset else 0
    }

    private fun looksLikeMediaPayload(data: ByteArray): Boolean {
        if (data.isEmpty()) return false
        if (hasTsSync(data)) return true
        val text = data.take(12).toByteArray().toString(Charsets.ISO_8859_1)
        return text.contains("ftyp") || text.contains("styp") || text.contains("moof") || text.contains("moov")
    }

    /** 原地剥掉文件前 [count] 字节（先搬到临时文件再替换）。 */
    private fun stripPrefix(file: File, count: Int): Boolean {
        if (count <= 0 || count >= file.length()) return false
        val temp = File(file.parentFile, file.name + ".strip")
        return try {
            RandomAccessFile(file, "r").use { input ->
                input.seek(count.toLong())
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
            if (temp.length() <= 0) {
                temp.delete()
                return false
            }
            if (file.delete() && temp.renameTo(file)) {
                true
            } else {
                temp.delete()
                false
            }
        } catch (th: Throwable) {
            temp.delete()
            false
        }
    }

    /**
     * 图片负载起点：若文件以图片头开始，返回图片头长度（>0）；
     * 若是已知图片但判断不出长度返回 0；不是图片返回 -1。
     */
    fun imagePayloadOffset(head: ByteArray): Int {
        if (head.size < 8) return -1
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (head[0] == 0x89.toByte() && head[1] == 0x50.toByte() &&
            head[2] == 0x4E.toByte() && head[3] == 0x47.toByte()
        ) {
            // 后面的 chunk 里找 IEND（49 45 4E 44 AE 42 60 82）
            return iendOffset(head)
        }
        // JPEG: FF D8 FF
        if (head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) {
            // JPEG 结束标记 FF D9
            val eoi = indexOf(head, byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
            return if (eoi >= 0) eoi + 2 else 0
        }
        // GIF: 47 49 46 38
        if (head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() &&
            head[2] == 'F'.code.toByte() && head[3] == '8'.code.toByte()
        ) {
            // GIF trailer 3B
            val end = head.indexOfLast { it == 0x3B.toByte() }
            return if (end >= 0) end + 1 else 0
        }
        // BMP: 42 4D
        if (head[0] == 'B'.code.toByte() && head[1] == 'M'.code.toByte()) {
            return 0
        }
        return -1
    }

    /** 判断字节里是否出现 TS 同步字节 0x47（188 字节一包，抽查前若干包） */
    fun hasTsSync(data: ByteArray): Boolean {
        if (data.size < 188 * 2) return false
        for (start in 0 until minOf(188 * 3, data.size) step 188) {
            if (data[start] == 0x47.toByte()) return true
        }
        return false
    }

    private fun byteAt(data: ByteArray, index: Int): Int =
        if (index >= 0 && index < data.size) data[index].toInt() and 0xFF else -1

    private fun asciiAt(data: ByteArray, offset: Int, length: Int): String? {
        if (offset < 0 || offset + length > data.size) return null
        val builder = StringBuilder(length)
        for (index in offset until offset + length) {
            val value = data[index].toInt() and 0xFF
            if (value < 0x20 || value > 0x7E) return null
            builder.append(value.toChar())
        }
        return builder.toString()
    }

    fun copyPrefixOnly(src: File, length: Int, dst: File): Boolean {
        if (!src.exists()) return false
        return try {
            RandomAccessFile(src, "r").use { input ->
                FileOutputStream(dst).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (copied < length) {
                        val want = minOf(buffer.size.toLong(), length - copied).toInt()
                        if (want <= 0) break
                        val read = input.read(buffer, 0, want)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                    }
                    output.flush()
                }
            }
            true
        } catch (th: Throwable) {
            false
        }
    }
    private fun textStartsWith(head: ByteArray, prefix: String): Boolean {
        val text = head.take(prefix.length + 8).toByteArray().toString(Charsets.UTF_8)
            .trimStart('\uFEFF')
        return text.startsWith(prefix)
    }

    private fun iendOffset(head: ByteArray): Int {
        val marker = byteArrayOf(0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte())
        val index = indexOf(head, marker)
        return if (index >= 0) index + marker.size else 0
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray): Int {
        if (pattern.isEmpty() || data.size < pattern.size) return -1
        outer@ for (i in 0..data.size - pattern.size) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) continue@outer
            }
            return i
        }
        return -1
    }
}
