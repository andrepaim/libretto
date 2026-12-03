package io.github.andrepaim.libretto.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Decoded PCM16 of any rate and channel count, to the 16 kHz mono samples whisper.cpp takes. */
class To16kTest {
    private fun pcm(vararg samples: Int): ByteBuffer {
        val b = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { b.putShort(it.toShort()) }
        b.flip()
        return b
    }

    private fun drain(q: SampleQueue): FloatArray {
        val out = FloatArray(q.size)
        assertEquals(out.size, q.read(out, 0, out.size))
        return out
    }

    @Test
    fun `16 kHz mono passes through`() {
        val q = SampleQueue()
        To16k(16_000, 1).push(pcm(0, 16384, -32768, 32767), q)
        assertArrayEquals(floatArrayOf(0f, 0.5f, -1f, 32767f / 32768f), drain(q), 1e-6f)
    }

    @Test
    fun `48 kHz stereo is averaged over channels and every three frames`() {
        val q = SampleQueue()
        To16k(48_000, 2).push(pcm(100, 300, 200, 200, 300, 100, -600, 0, -600, 0, -600, 0), q)
        assertArrayEquals(floatArrayOf(200f / 32768f, -300f / 32768f), drain(q), 1e-7f)
    }

    @Test
    fun `a second of 44_1 or 22_05 kHz is a second at 16 kHz, and keeps a steady level`() {
        for (rate in listOf(44_100, 22_050, 8_000, 11_025, 32_000)) {
            val q = SampleQueue()
            val t = To16k(rate, 1)
            t.push(pcm(*IntArray(rate) { 8192 }), q)
            assertEquals("rate $rate", 16_000, q.size)
            assertTrue(drain(q).all { abs(it - 0.25f) < 1e-4f })
        }
    }

    @Test
    fun `pieces of any size give the same samples as the whole`() {
        val input = IntArray(44_100) { (sin(it * 2 * PI * 440 / 44_100) * 20_000).toInt() }
        val whole = SampleQueue().also { To16k(44_100, 1).push(pcm(*input), it) }
        val pieces = SampleQueue()
        val t = To16k(44_100, 1)
        var at = 0
        var n = 1
        while (at < input.size) {
            val len = minOf(n, input.size - at)
            t.push(pcm(*input.copyOfRange(at, at + len)), pieces)
            at += len
            n = n * 3 % 1_201 + 1
        }
        assertArrayEquals(drain(whole), drain(pieces), 0f)
    }

    @Test
    fun `a tone keeps its pitch`() {
        // 440 Hz at 44.1 kHz: at 16 kHz a period is 36.36 samples; count the rising zero crossings.
        val input = IntArray(44_100) { (sin(it * 2 * PI * 440 / 44_100) * 20_000).toInt() }
        val q = SampleQueue().also { To16k(44_100, 1).push(pcm(*input), it) }
        val out = drain(q)
        val rising = (1 until out.size).count { out[it - 1] < 0 && out[it] >= 0 }
        assertTrue("$rising", rising in 439..441)
    }

    @Test
    fun `the queue gives what it was given, in order, across its growth`() {
        val q = SampleQueue()
        val t = To16k(16_000, 1)
        t.push(pcm(*IntArray(10) { it }), q)
        val first = FloatArray(4)
        assertEquals(4, q.read(first, 0, 4))
        t.push(pcm(*IntArray(100_000) { (10 + it) % 30_000 }), q)
        val rest = FloatArray(200_000)
        assertEquals(100_006, q.read(rest, 0, rest.size))
        assertEquals(4f / 32768f, rest[0], 0f)
        assertEquals(10f / 32768f, rest[6], 0f)
        assertEquals(0, q.read(rest, 0, 10))
    }

    @Test
    fun `samples can be dropped from the front, as many as there are`() {
        val q = SampleQueue()
        To16k(16_000, 1).push(pcm(*IntArray(10) { it }), q)
        assertEquals(3, q.drop(3))
        assertEquals(7, q.drop(1_000_000_000_000))
        assertEquals(0, q.drop(5))
        To16k(16_000, 1).push(pcm(42), q)
        val out = FloatArray(1)
        assertEquals(1, q.read(out, 0, 1))
        assertEquals(42f / 32768f, out[0], 0f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `half a frame is refused`() {
        To16k(16_000, 2).push(pcm(1, 2, 3), SampleQueue())
    }
}
