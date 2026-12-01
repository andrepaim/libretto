package libretto.core

import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ChecksumsTest {
    @Test
    fun knownDigests() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", Checksums.sha1Hex(ByteArray(0)))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Checksums.sha1Hex("abc".toByteArray()))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Checksums.sha256Hex("abc".toByteArray()))
    }

    @Test
    fun aStreamIsDigestedInPiecesWithItsLength() {
        val data = ByteArray(1_000_003) { (it * 31 + 7).toByte() }
        // A stream that hands out odd-sized pieces, as a network stream does.
        val stream = object : InputStream() {
            var at = 0
            override fun read(): Int = if (at < data.size) data[at++].toInt() and 0xff else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (at == data.size) return -1
                val n = minOf(len, 1 + at % 4093, data.size - at)
                System.arraycopy(data, at, b, off, n)
                at += n
                return n
            }
        }
        val d = Checksums.digest(stream, Checksums.SHA1)
        assertEquals(Checksums.sha1Hex(data), d.hex)
        assertEquals(data.size.toLong(), d.size)
    }

    @Test
    fun theDownloaderFeedsTheSamePiecesItWrites() {
        val data = "the bytes of an audio file".toByteArray()
        val sink = Checksums.Sink(Checksums.SHA1)
        sink.update(data, 0, 4)
        sink.update(data, 4, data.size - 4)
        val d = sink.finish()
        assertEquals(Checksums.sha1Hex(data), d.hex)
        assertEquals(data.size.toLong(), d.size)
    }

    @Test
    fun aDigestingStreamPassesTheBytesThroughUnchanged() {
        val data = ByteArray(70_000) { it.toByte() }
        val stream = Checksums.DigestingStream(ByteArrayInputStream(data), Checksums.SHA1)
        val copy = stream.readBytes()
        assertArrayEquals(data, copy)
        assertEquals(Checksums.sha1Hex(data), stream.result().hex)
    }

    @Test
    fun textIsDigestedAsUtf8() {
        assertEquals(Checksums.sha256Hex("é😀".toByteArray(Charsets.UTF_8)), Checksums.sha256Hex(Checksums.utf8("é😀")))
    }
}
