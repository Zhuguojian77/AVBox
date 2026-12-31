package com.github.avbox.osc.offline

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer

/**
 * 缓存产物自检：确认文件能被平台解封装器解析出**至少一条可播轨道**，并且真的读得出样本。
 *
 * 为什么必须做：`MediaMuxer.stop()` 不校验样本表是否按时间戳交错，
 * 写坏的 MP4 一样能「成功」落盘（有体积、无异常），只有真正打开才失败。
 * 只读 `trackCount`/轨道格式也不够 —— 索引错乱的 MP4 仍能报出轨道，
 * 必须实际 seek 到片尾读一个样本才能发现（[verifyThrough]）。
 *
 * ⚠️ 本探测器只适用于平台解封装器覆盖的容器（MP4/TS/MKV 等）。
 * 「文件是不是媒体」的**正判**用 [OfflineContentSniff.detectContainer]（字节头），
 * 不能用本类 —— 平台支持的容器比播放内核（media3）窄，会把能播的文件判死。
 */
object OfflineMediaProbe {

    /** 取样缓冲：一个样本远小于 4 MB（关键帧也不会这么大） */
    private const val TAIL_SAMPLE_SIZE = 4 * 1024 * 1024

    /** 片尾回溯距离：跳到末尾前 1.5s 取样本 */
    private const val TAIL_BACKOFF_US = 1_500_000L

    /**
     * @return null 表示可解析；否则返回失败原因（英文短句，直接进日志/`lastFailure`）。
     */
    fun inspect(file: File?): String? {
        if (file == null || !file.exists()) return "file missing"
        if (file.length() <= 0) return "file empty"
        var extractor: MediaExtractor? = null
        return try {
            extractor = MediaExtractor()
            extractor.setDataSource(file.absolutePath)
            val trackCount = extractor.trackCount
            if (trackCount <= 0) return "no track"
            var playable = 0
            for (index in 0 until trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                // 视频轨必须能给出宽高，否则说明解码器配置残缺
                if (mime.startsWith("video/")) {
                    val width = format.getIntOrZero(MediaFormat.KEY_WIDTH)
                    val height = format.getIntOrZero(MediaFormat.KEY_HEIGHT)
                    if (width <= 0 || height <= 0) continue
                }
                playable++
            }
            if (playable <= 0) "no playable track" else null
        } catch (th: Throwable) {
            th.message ?: th.javaClass.simpleName
        } finally {
            try {
                extractor?.release()
            } catch (ignored: Throwable) {
            }
        }
    }

    /**
     * 比 [inspect] 更严的验证：**真的读出样本**。
     *
     * 用「首样本 + 片尾样本」两处取样覆盖样本表两端 —— 交错写错/索引错乱的 MP4
     * 能通过轨道元数据检查，但片尾取样必然失败。这也是历史坏缓存的自愈判据。
     *
     * @return null 表示可播；否则返回失败原因
     */
    fun verifyThrough(file: File?): String? {
        val basic = inspect(file)
        if (basic != null) return basic
        val source = file ?: return "file missing"
        var extractor: MediaExtractor? = null
        return try {
            extractor = MediaExtractor()
            extractor.setDataSource(source.absolutePath)
            var videoTrack = -1
            var anyTrack = -1
            var durationUs = 0L
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (anyTrack < 0) anyTrack = index
                if (mime.startsWith("video/") && videoTrack < 0) {
                    videoTrack = index
                    durationUs = format.getLongOrZero(MediaFormat.KEY_DURATION)
                }
            }
            val track = if (videoTrack >= 0) videoTrack else anyTrack
            if (track < 0) return "no track"
            extractor.selectTrack(track)
            val buffer = ByteBuffer.allocateDirect(TAIL_SAMPLE_SIZE)
            if (!readSample(extractor, buffer, 0L)) return "no sample at start"
            if (durationUs > 0) {
                val from = if (durationUs > TAIL_BACKOFF_US) durationUs - TAIL_BACKOFF_US else 0L
                if (!readSample(extractor, buffer, from)) return "no sample at tail"
            }
            null
        } catch (th: Throwable) {
            th.message ?: th.javaClass.simpleName
        } finally {
            try {
                extractor?.release()
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun readSample(extractor: MediaExtractor, buffer: ByteBuffer, positionUs: Long): Boolean {
        extractor.seekTo(positionUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        buffer.clear()
        return try {
            extractor.readSampleData(buffer, 0) >= 0
        } catch (th: Throwable) {
            false
        }
    }

    private fun MediaFormat.getIntOrZero(key: String): Int = try {
        if (containsKey(key)) getInteger(key) else 0
    } catch (ignored: Throwable) {
        0
    }

    private fun MediaFormat.getLongOrZero(key: String): Long = try {
        if (containsKey(key)) getLong(key) else 0L
    } catch (ignored: Throwable) {
        0L
    }
}
