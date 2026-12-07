// Adapted from DistillPod's AudioClipDecoder.kt (app/src/main/java/dev/distillpod/android/) at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only): MediaExtractor and MediaCodec asked for
// PCM16, the stall check, the release of each resource in turn. Changes: the file is decoded once,
// in order, into a queue the recogniser reads window by window (no WAV file, no ten-minute limit);
// a start past 0 is reached by decoding from the start and dropping samples, not by seeking; a
// float output is accepted.
package io.github.andrepaim.libretto.speech

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * An audio file decoded by Android's own decoders (MP3, AAC, Vorbis, Opus, FLAC, WAV), as
 * 16 kHz mono samples from [startMs]. Only what the next read needs is decoded: memory holds a
 * few decoder buffers and the samples not yet read.
 *
 * A start past 0 is not a seek. The file is decoded from its start and the first `startMs × 16`
 * samples are dropped, so the samples, and every time measured by counting them, are exactly
 * those of a recognition from the start. A seek would not give that: an MP3's seek goes by its
 * Xing table of contents (to 1/256 of the file, seconds in an hour-long file) and reports the
 * time asked for, and after any jump the decoder no longer removes the encoder's delay, so the
 * audio comes 88 ms early in whisper.cpp's sample MP3. The cost is decoding the part skipped, at
 * the decoder's speed (about 100 times real time on the emulator), only when resuming. A read
 * skips for at most [DecodedSamples.SKIP_SLICE_NS] and then returns 0, so a caller can stop between
 * reads; the reading rules, the stall check among them, are [DecodedSamples]'.
 */
class MediaCodecAudio private constructor(private val file: File, startMs: Long) : SpeechAudio {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private var started = false
    private val queue = SampleQueue()
    private var converter: To16k? = null
    private var converterFormat: Pair<Int, Int>? = null
    private var floatOutput = false
    private var inputDone = false
    private var outputDone = false
    private val info = MediaCodec.BufferInfo()
    private val samples = DecodedSamples(
        object : DecoderSteps {
            override fun step(): Boolean = this@MediaCodecAudio.step()
            override val outputDone: Boolean get() = this@MediaCodecAudio.outputDone
        },
        queue, startMs,
    )

    override var durationMs: Long? = null
        private set

    private fun start() {
        try {
            extractor.setDataSource(file.absolutePath)
        } catch (e: Exception) {
            throw SpeechFailure(SpeechFailure.Kind.AUDIO, "the audio file cannot be read: ${e.message}", e)
        }
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw SpeechFailure(SpeechFailure.Kind.AUDIO, "no audio track in the file")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        if (format.containsKey(MediaFormat.KEY_DURATION)) durationMs = format.getLong(MediaFormat.KEY_DURATION) / 1000
        format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        val decoder = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            throw SpeechFailure(SpeechFailure.Kind.AUDIO, "no decoder for $mime", e)
        }
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()
        started = true
    }

    override fun read(into: FloatArray, offset: Int, length: Int): Int = try {
        samples.read(into, offset, length)
    } catch (e: SpeechFailure) {
        throw e
    } catch (e: Exception) {
        throw SpeechFailure(SpeechFailure.Kind.AUDIO, "the audio could not be decoded: ${e.message}", e)
    }

    /** One step of the decoder: true when it took input or gave output. */
    private fun step(): Boolean {
        val decoder = checkNotNull(codec)
        var moved = false
        if (!inputDone) {
            val index = decoder.dequeueInputBuffer(10_000)
            if (index >= 0) {
                val buffer = requireNotNull(decoder.getInputBuffer(index))
                buffer.clear()
                val count = extractor.readSampleData(buffer, 0)
                if (count < 0) {
                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(index, 0, count, extractor.sampleTime.coerceAtLeast(0), 0)
                    extractor.advance()
                }
                moved = true
            }
        }
        val index = decoder.dequeueOutputBuffer(info, 10_000)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            val f = decoder.outputFormat
            val encoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            floatOutput = when (encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> false
                AudioFormat.ENCODING_PCM_FLOAT -> true
                else -> throw SpeechFailure(SpeechFailure.Kind.AUDIO, "the decoder gives PCM encoding $encoding")
            }
            val next = f.getInteger(MediaFormat.KEY_SAMPLE_RATE) to f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (next != converterFormat) {
                converter = To16k(next.first, next.second)
                converterFormat = next
            }
            moved = true
        } else if (index >= 0) {
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buffer = requireNotNull(decoder.getOutputBuffer(index))
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val pcm = if (floatOutput) toPcm16(buffer) else buffer.slice().order(ByteOrder.LITTLE_ENDIAN)
                    val channels = checkNotNull(converterFormat) { "decoded audio before its format" }.second
                    pcm.limit(pcm.remaining() / (channels * 2) * (channels * 2))
                    checkNotNull(converter).push(pcm, queue)
                }
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
            moved = true
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
        }
        return moved
    }

    private fun toPcm16(floats: ByteBuffer): ByteBuffer {
        val f = floats.slice().order(ByteOrder.nativeOrder()).asFloatBuffer()
        val out = ByteBuffer.allocate(f.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN)
        while (f.hasRemaining()) out.putShort((f.get().coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        out.flip()
        return out
    }

    override fun close() {
        try {
            if (started) codec?.stop()
        } finally {
            try {
                codec?.release()
            } finally {
                extractor.release()
            }
        }
    }

    companion object : SpeechAudioOpener {
        override fun open(file: File, startMs: Long): SpeechAudio {
            val audio = MediaCodecAudio(file, startMs)
            try {
                audio.start()
            } catch (e: Exception) {
                runCatching { audio.close() }
                if (e is SpeechFailure) throw e
                throw SpeechFailure(SpeechFailure.Kind.AUDIO, "the audio file cannot be decoded: ${e.message}", e)
            }
            return audio
        }
    }
}
