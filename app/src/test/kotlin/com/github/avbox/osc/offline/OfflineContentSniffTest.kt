package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 容器识别的纯字节判定。
 *
 * 判据的意义：**不能**用平台 `MediaExtractor` 判「是不是媒体」——
 * 它支持的面比播放内核（media3）窄，mkv/flv 会读不出轨道，把能播的文件判死。
 */
class OfflineContentSniffTest {

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun ascii(value: String): ByteArray = value.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun detectContainer_recognizesIsoBmff() {
        val ftyp = ascii("\u0000\u0000\u0000\u0020ftypisom") + ByteArray(32)
        assertEquals("mp4", OfflineContentSniff.detectContainer(ftyp))
        // 分片 MP4（styp/moof/mdat 开头）
        assertEquals("mp4", OfflineContentSniff.detectContainer(ascii("\u0000\u0000\u0000\u0018styp") + ByteArray(32)))
        assertEquals("mp4", OfflineContentSniff.detectContainer(ascii("\u0000\u0000\u0001\u0000mdat") + ByteArray(32)))
    }

    @Test
    fun detectContainer_recognizesTsBySyncByte() {
        val ts = ByteArray(188 * 3)
        for (start in 0 until 188 * 3 step 188) ts[start] = 0x47
        assertEquals("ts", OfflineContentSniff.detectContainer(ts))
    }

    @Test
    fun detectContainer_recognizesMkvAndFlv() {
        assertEquals("mkv", OfflineContentSniff.detectContainer(bytes(0x1A, 0x45, 0xDF, 0xA3) + ByteArray(32)))
        assertEquals("flv", OfflineContentSniff.detectContainer(ascii("FLV\u0001\u0005\u0000\u0000\u0000\u0009") + ByteArray(32)))
    }

    @Test
    fun detectContainer_recognizesAudioContainers() {
        assertEquals("flac", OfflineContentSniff.detectContainer(ascii("fLaC") + ByteArray(32)))
        assertEquals("ogg", OfflineContentSniff.detectContainer(ascii("OggS") + ByteArray(32)))
        assertEquals("mp3", OfflineContentSniff.detectContainer(ascii("ID3\u0004\u0000\u0000") + ByteArray(32)))
        assertEquals("wav", OfflineContentSniff.detectContainer(ascii("RIFF\u0000\u0000\u0000\u0000WAVE") + ByteArray(32)))
    }

    @Test
    fun detectContainer_returnsNullForHtmlAndImages() {
        assertNull(OfflineContentSniff.detectContainer(ascii("<!DOCTYPE html><html>") + ByteArray(32)))
        assertNull(OfflineContentSniff.detectContainer(bytes(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(32)))
        assertNull(OfflineContentSniff.detectContainer(ByteArray(0)))
        assertNull(OfflineContentSniff.detectContainer(ByteArray(32)))
    }

    @Test
    fun detectContainer_recognizesRawFrameSyncAudio() {
        assertEquals("aac", OfflineContentSniff.detectContainer(bytes(0xFF, 0xF1, 0x50) + ByteArray(32)))
        assertEquals("mp3", OfflineContentSniff.detectContainer(bytes(0xFF, 0xFB, 0x90) + ByteArray(32)))
        // JPEG 的 FFD8 不能当音频帧同步
        assertNull(OfflineContentSniff.detectContainer(bytes(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(32)))
    }

    @Test
    fun isKnownContainer_matchesDetectContainer() {
        assertTrue(OfflineContentSniff.isKnownContainer(ascii("FLV\u0001\u0005\u0000\u0000\u0000\u0009") + ByteArray(32)))
        assertFalse(OfflineContentSniff.isKnownContainer(ascii("<!DOCTYPE html>") + ByteArray(32)))
    }

    @Test
    fun isGarbageHead_stillRejectsNonMedia() {
        assertTrue(OfflineContentSniff.isGarbageHead(ByteArray(0)))
        assertTrue(OfflineContentSniff.isGarbageHead(ByteArray(32)))
        assertTrue(OfflineContentSniff.isGarbageHead(ascii("<html>") + ByteArray(32)))
        assertTrue(OfflineContentSniff.isGarbageHead(bytes(0xFF, 0xD8, 0xFF, 0xE0) + ByteArray(32)))
        assertFalse(OfflineContentSniff.isGarbageHead(ascii("FLV\u0001\u0005\u0000\u0000\u0000\u0009") + ByteArray(32)))
    }

    @Test
    fun isGzipHead_detectsMagic() {
        assertTrue(OfflineContentSniff.isGzipHead(bytes(0x1F, 0x8B, 0x08)))
        assertFalse(OfflineContentSniff.isGzipHead(bytes(0x1F)))
        assertFalse(OfflineContentSniff.isGzipHead(ByteArray(0)))
        assertFalse(OfflineContentSniff.isGzipHead(ascii("FLV")))
    }

    @Test
    fun expandGzipIfNeeded_unwrapsRealGzipPayload() {
        val dir = java.nio.file.Files.createTempDirectory("sniff-gzip").toFile()
        try {
            val payload = ascii("FLV\u0001\u0005\u0000\u0000\u0000\u0009") + ByteArray(2048)
            val file = java.io.File(dir, "wrapped.bin")
            java.util.zip.GZIPOutputStream(java.io.FileOutputStream(file)).use { it.write(payload) }
            assertTrue(OfflineContentSniff.isGzipHead(OfflineContentSniff.sniff(file, 2)))

            assertTrue(OfflineContentSniff.expandGzipIfNeeded(file))
            assertFalse(OfflineContentSniff.isGzipHead(OfflineContentSniff.sniff(file, 2)))
            assertEquals(payload.size.toLong(), file.length())
            assertEquals("flv", OfflineContentSniff.detectContainer(OfflineContentSniff.sniff(file, 32)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun expandGzipIfNeeded_leavesPlainFileUntouched() {
        val dir = java.nio.file.Files.createTempDirectory("sniff-plain").toFile()
        try {
            val file = java.io.File(dir, "plain.bin")
            file.writeBytes(ascii("FLV\u0001\u0005\u0000\u0000\u0000\u0009") + ByteArray(512))
            val before = file.length()
            assertFalse(OfflineContentSniff.expandGzipIfNeeded(file))
            assertEquals(before, file.length())
            assertEquals("flv", OfflineContentSniff.detectContainer(OfflineContentSniff.sniff(file, 32)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun detectContainer_rejectsMp4WithStrippedHeader() {
        // 真机产物:开头 8 字节(`00 00 00 1C 66 74 79 70`,即 ftyp box 头)丢失,
        // 文件直接从 `isom` 开始。这类残片必须判成「认不出」,否则会被拿去续传。
        val stripped = ascii("isomiso2avc1mp41") + bytes(0x00, 0x00, 0x00, 0x08) + ascii("freemdat")
        assertNull("缺 ftyp box 的 MP4 不能被认成 mp4", OfflineContentSniff.detectContainer(stripped + ByteArray(64)))
    }

    @Test
    fun detectContainer_acceptsIntactMp4Header() {
        val intact = bytes(0x00, 0x00, 0x00, 0x1C) + ascii("ftypisomiso2avc1mp41") +
            bytes(0x00, 0x00, 0x00, 0x08) + ascii("freemdat")
        assertEquals("mp4", OfflineContentSniff.detectContainer(intact + ByteArray(64)))
    }
}
