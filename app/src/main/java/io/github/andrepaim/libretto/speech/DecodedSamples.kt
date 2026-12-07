package io.github.andrepaim.libretto.speech

/**
 * One step of a decoder ([MediaCodecAudio]'s): it is fed input and what it gives goes into a
 * queue. A seam, so that [DecodedSamples]' rules are tested on a desktop (issue #91).
 */
internal interface DecoderSteps {
    /** One step; true when the decoder took input or gave output (it made progress). */
    fun step(): Boolean

    /** The decoder gave its last output. */
    val outputDone: Boolean
}

/**
 * Reading [decoder]'s samples, from [queue], from [startMs] on.
 *
 * - The samples before [startMs] are decoded and dropped, for at most [skipSliceNs] per read,
 *   which then returns 0 (nothing yet), so a caller can stop between reads.
 * - A decoder that makes no progress for [stallNs] of decoding fails the read ([SpeechFailure],
 *   [SpeechFailure.Kind.AUDIO]). The time between reads (the recogniser hearing a window) is not
 *   decoding and does not count; the time of reads that ended without progress does, so a decoder
 *   that stalls while skipping to a resumed start fails as one that stalls anywhere else, instead
 *   of being polled for ever (issue #91).
 */
internal class DecodedSamples(
    private val decoder: DecoderSteps,
    private val queue: SampleQueue,
    startMs: Long,
    private val nanoTime: () -> Long = System::nanoTime,
    private val stallNs: Long = STALL_NS,
    private val skipSliceNs: Long = SKIP_SLICE_NS,
) {
    private var toSkip = startMs * SAMPLES_PER_MS

    /** Decoding time since the decoder last made progress, carried from one read to the next. */
    private var idleNs = 0L

    fun read(into: FloatArray, offset: Int, length: Int): Int {
        val began = nanoTime()
        var last = began
        while ((toSkip > 0 || queue.size < length) && !decoder.outputDone) {
            val moved = decoder.step()
            val now = nanoTime()
            if (moved) {
                idleNs = 0
            } else {
                idleNs += now - last
                if (idleNs > stallNs) throw SpeechFailure(SpeechFailure.Kind.AUDIO, "the audio decoder stopped making progress")
            }
            last = now
            if (toSkip > 0) {
                toSkip -= queue.drop(toSkip)
                // Skipping to a resumed start can take many seconds: give the caller a moment to see a cancel.
                if (toSkip > 0 && now - began > skipSliceNs) return 0
            }
        }
        if (toSkip > 0) toSkip -= queue.drop(toSkip)
        if (queue.size == 0 && decoder.outputDone) return -1
        return queue.read(into, offset, length)
    }

    companion object {
        const val STALL_NS = 30_000_000_000L

        /** The longest a read spends skipping to the start before it returns 0 (nothing yet). */
        const val SKIP_SLICE_NS = 200_000_000L
        private const val SAMPLES_PER_MS = 16L
    }
}
