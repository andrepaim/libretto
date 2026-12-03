// The downmix and resampling are DistillPod's PcmWaveWriter (core/src/main/kotlin/dev/distillpod/core/
// PcmWaveWriter.kt) at commit 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only). Changes: the
// samples go to a queue of floats instead of a 16-bit WAV file, unrounded, with no length limit.
package io.github.andrepaim.libretto.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decoded PCM16 (little-endian, [channels] interleaved, at [sampleRate]) to 16 kHz mono floats
 * in [-1, 1]: the channels are averaged, then each output sample is the average of the input over
 * its own sixteen-thousandth of a second (area averaging, which also serves as the low-pass filter
 * when the rate goes down). Streaming: pieces of any size give the same samples as the whole.
 */
class To16k(private val sampleRate: Int, private val channels: Int) {
    init {
        require(sampleRate in 8_000..192_000 && channels in 1..8) { "unsupported decoded audio: $sampleRate Hz, $channels channels" }
    }

    private var remaining = sampleRate
    private var weighted = 0.0

    fun push(pcm: ByteBuffer, out: SampleQueue) {
        pcm.order(ByteOrder.LITTLE_ENDIAN)
        require(pcm.remaining() % (channels * 2) == 0) { "incomplete PCM sample frame" }
        val scale = 1.0 / (sampleRate.toDouble() * 32768.0)
        while (pcm.hasRemaining()) {
            var sum = 0
            repeat(channels) { sum += pcm.short }
            val mono = sum.toDouble() / channels
            var units = OUT_RATE
            while (units > 0) {
                val take = minOf(units, remaining)
                weighted += mono * take
                units -= take
                remaining -= take
                if (remaining == 0) {
                    out.add((weighted * scale).toFloat().coerceIn(-1f, 1f))
                    weighted = 0.0
                    remaining = sampleRate
                }
            }
        }
    }

    private companion object {
        const val OUT_RATE = 16_000
    }
}

/** Samples decoded and not yet read, first in first out; it grows as needed. */
class SampleQueue {
    private var data = FloatArray(16_384)
    private var head = 0
    private var tail = 0

    val size: Int get() = tail - head

    fun add(sample: Float) {
        if (tail == data.size) {
            val live = tail - head
            if (live <= data.size / 2) {
                data.copyInto(data, 0, head, tail)
            } else {
                val grown = FloatArray(data.size * 2)
                data.copyInto(grown, 0, head, tail)
                data = grown
            }
            head = 0
            tail = live
        }
        data[tail++] = sample
    }

    /** Drops up to [count] samples from the front; returns how many. */
    fun drop(count: Long): Int {
        val n = minOf(count, size.toLong()).toInt()
        head += n
        if (head == tail) {
            head = 0
            tail = 0
        }
        return n
    }

    /** Moves up to [length] samples into [into] from [offset]; returns how many. */
    fun read(into: FloatArray, offset: Int, length: Int): Int {
        val n = minOf(length, size)
        data.copyInto(into, offset, head, head + n)
        head += n
        if (head == tail) {
            head = 0
            tail = 0
        }
        return n
    }
}
