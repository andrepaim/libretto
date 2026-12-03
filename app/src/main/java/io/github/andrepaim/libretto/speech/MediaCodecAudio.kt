// Adapted from DistillPod's AudioClipDecoder.kt (app/src/main/java/dev/distillpod/android/) at commit
// 8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only): MediaExtractor and MediaCodec asked for
// PCM16, the seek to the previous sync sample and the frames before the start dropped by their
// presentation time, the stall check, the release of each resource in turn. Changes: the file is
// decoded once, in order, into a queue the recogniser reads window by window (no WAV file, no
// ten-minute limit); a float output is accepted; a gap after a seek is filled with silence.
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
 */
class MediaCodecAudio private constructor(private val file: File, private val startMs: Long) : SpeechAudio {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private var started = false
    private val queue = SampleQueue()
    private var converter: To16k? = null
    private var converterFormat: Pair<Int, Int>? = null
    private var floatOutput = false
    private var inputDone = false
    private var outputDone = false
    private var reachedStart = startMs == 0L
    private val info = MediaCodec.BufferInfo()
    private var lastProgress = System.nanoTime()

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
        if (startMs > 0) extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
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

    override fun read(into: FloatArray, offset: Int, length: Int): Int {
        try {
            while (queue.size < length && !outputDone) step()
        } catch (e: SpeechFailure) {
            throw e
        } catch (e: Exception) {
            throw SpeechFailure(SpeechFailure.Kind.AUDIO, "the audio could not be decoded: ${e.message}", e)
        }
        if (queue.size == 0 && outputDone) return -1
        return queue.read(into, offset, length)
    }

    private fun step() {
        val decoder = checkNotNull(codec)
        if (System.nanoTime() - lastProgress > STALL_NS) throw SpeechFailure(SpeechFailure.Kind.AUDIO, "the audio decoder stopped making progress")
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
                lastProgress = System.nanoTime()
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
            lastProgress = System.nanoTime()
        } else if (index >= 0) {
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buffer = requireNotNull(decoder.getOutputBuffer(index))
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    take(if (floatOutput) toPcm16(buffer) else buffer.slice().order(ByteOrder.LITTLE_ENDIAN), info.presentationTimeUs)
                }
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
            lastProgress = System.nanoTime()
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
        }
    }

    /** One decoded buffer of PCM16 frames presented at [ptsUs]; frames before the start are dropped. */
    private fun take(pcm: ByteBuffer, ptsUs: Long) {
        val (rate, channels) = checkNotNull(converterFormat) { "decoded audio before its format" }
        val convert = checkNotNull(converter)
        val frameSize = channels * 2
        val frames = pcm.remaining() / frameSize
        if (!reachedStart) {
            val startUs = startMs * 1000
            val skip = (((startUs - ptsUs).coerceAtLeast(0) * rate + 999_999) / 1_000_000).coerceAtMost(frames.toLong()).toInt()
            if (skip == frames) return
            reachedStart = true
            // The first frame kept is late (a seek that landed after the start): silence keeps the times true.
            val firstUs = ptsUs + skip * 1_000_000L / rate
            val gap = ((firstUs - startUs) * 16 / 1000).coerceIn(0, MAX_GAP_SAMPLES)
            repeat(gap.toInt()) { queue.add(0f) }
            pcm.position(pcm.position() + skip * frameSize)
        }
        val whole = pcm.remaining() / frameSize * frameSize
        pcm.limit(pcm.position() + whole)
        convert.push(pcm, queue)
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
        private const val STALL_NS = 30_000_000_000L
        private const val MAX_GAP_SAMPLES = 16_000L * 5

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
