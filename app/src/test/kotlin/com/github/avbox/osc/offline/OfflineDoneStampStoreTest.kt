package com.github.avbox.osc.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OfflineDoneStampStoreTest {

    @Test
    fun encodeDecodeRoundTrip() {
        val map = mapOf(1 to "1|100|200|300", 42 to "1|7|8|9")
        assertEquals(map, OfflineDoneStampStore.decode(OfflineDoneStampStore.encode(map)))
    }

    @Test
    fun decodeIgnoresMalformedLines() {
        val decoded = OfflineDoneStampStore.decode("badline\n1\t2\n\nx\ty")
        assertEquals(1, decoded.size)
        assertEquals("2", decoded[1])
    }

    @Test
    fun signatureChangesWithSize() {
        val dir = Files.createTempDirectory("stamp-test").toFile()
        val file = File(dir, "a.bin")
        file.writeBytes(ByteArray(10))
        val first = OfflineDoneStampStore.signature(file)
        assertTrue(first.isNotEmpty())
        file.writeBytes(ByteArray(20))
        assertNotEquals(first, OfflineDoneStampStore.signature(file))
    }

    @Test
    fun missingFileHasEmptySignature() {
        val dir = Files.createTempDirectory("stamp-test").toFile()
        assertEquals("", OfflineDoneStampStore.signature(File(dir, "none.bin")))
    }
}
