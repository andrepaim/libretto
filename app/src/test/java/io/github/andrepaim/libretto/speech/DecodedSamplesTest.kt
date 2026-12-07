package io.github.andrepaim.libretto.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Reading a decoder's samples: skipping to a resumed start in slices, and a decoder that stalls (issue #91). */
class DecodedSamplesTest {
    /** A clock that moves [stepNs] at each step of the decoder, and when told. */
    private class Clock(var ns: Long = 0)

    /**
     * A decoder that gives [perStep] samples a step for its first [goodSteps] steps, then (with
     * [stallAfter]) nothing at all, or else ends.
     */
    private class Decoder(
        private val queue: SampleQueue,
        private val clock: Clock,
        private val goodSteps: Int,
        private val stallAfter: Boolean,
        private val perStep: Int = 1_600,
        private val stepNs: Long = 10_000_000,
    ) : DecoderSteps {
        var steps = 0
        override var outputDone = false
        override fun step(): Boolean {
            clock.ns += stepNs
            steps++
            if (steps <= goodSteps) {
                repeat(perStep) { queue.add(0.1f) }
                return true
            }
            if (!stallAfter) outputDone = true
            return !stallAfter
        }
    }

    /** Reads as WindowedRecogniser.fill does: again after 0, until [into] is full or the end. */
    private fun fill(samples: DecodedSamples, into: FloatArray, maxReads: Int = 100_000): Int {
        var at = 0
        var reads = 0
        while (at < into.size) {
            if (++reads > maxReads) fail("still reading after $maxReads reads: the stall was never reached")
            val n = samples.read(into, at, into.size - at)
            if (n < 0) break
            at += n
        }
        return at
    }

    @Test fun aResumedStartIsSkippedInSlicesAndTheSamplesAfterItAreRead() {
        val clock = Clock()
        val queue = SampleQueue()
        val decoder = Decoder(queue, clock, goodSteps = 2_000, stallAfter = false)
        val samples = DecodedSamples(decoder, queue, startMs = 60_000, nanoTime = { clock.ns })
        // 60 s are 960,000 samples, 600 steps of 10 ms: more than one slice of 200 ms.
        val first = samples.read(FloatArray(16_000), 0, 16_000)
        assertEquals("the first read gives the caller a moment", 0, first)
        val into = FloatArray(16_000)
        assertEquals(16_000, fill(samples, into))
        assertEquals(600 + 10, decoder.steps)
    }

    @Test fun aDecoderThatStallsWhileSkippingToAResumedStartFails() {
        val clock = Clock()
        val queue = SampleQueue()
        // It decodes 5 s of the 60 s to skip, then gives nothing.
        val decoder = Decoder(queue, clock, goodSteps = 50, stallAfter = true)
        val samples = DecodedSamples(decoder, queue, startMs = 60_000, nanoTime = { clock.ns })
        try {
            fill(samples, FloatArray(16_000))
            fail("no failure")
        } catch (e: SpeechFailure) {
            assertEquals(SpeechFailure.Kind.AUDIO, e.kind)
        }
        val stalledFor = clock.ns - 50 * 10_000_000L
        assertTrue("it fails at about the stall limit: ${stalledFor / 1_000_000} ms", stalledFor in DecodedSamples.STALL_NS..DecodedSamples.STALL_NS + 1_000_000_000L)
    }

    @Test fun theTimeBetweenReadsIsNotTheDecoders() {
        val clock = Clock()
        val queue = SampleQueue()
        val decoder = Decoder(queue, clock, goodSteps = 1_000, stallAfter = false)
        val samples = DecodedSamples(decoder, queue, startMs = 0, nanoTime = { clock.ns })
        val into = FloatArray(16_000)
        assertEquals(16_000, fill(samples, into))
        // The recogniser hears a window for a minute: longer than the stall limit, but not decoding.
        clock.ns += 60_000_000_000L
        assertEquals(16_000, fill(samples, into))
    }

    @Test fun aDecoderThatStallsAfterTheStartFails() {
        val clock = Clock()
        val queue = SampleQueue()
        val decoder = Decoder(queue, clock, goodSteps = 10, stallAfter = true)
        val samples = DecodedSamples(decoder, queue, startMs = 0, nanoTime = { clock.ns })
        try {
            fill(samples, FloatArray(160_000))
            fail("no failure")
        } catch (e: SpeechFailure) {
            assertEquals(SpeechFailure.Kind.AUDIO, e.kind)
        }
    }
}
