/*
 * decode16k: decode an audio file and write 16 kHz mono signed 16-bit little-endian PCM.
 *
 *   decode16k <input> <output.raw>
 *
 * The file is decoded at its own sample rate and channel count with miniaudio (the copy that ships
 * in third_party/whisper.cpp/examples), then mixed down and resampled exactly as DistillPod's
 * PcmWaveWriter does (core/src/main/kotlin/dev/distillpod/core/PcmWaveWriter.kt, DistillPod commit
 * 8b204f715d3d175b49089420c0f31e17b79effee): the mean of the channels, then an area average in which
 * every input frame contributes 16000 units and every output sample collects `rate` units. Each
 * output sample is rounded to the nearest integer with ties towards positive infinity (Kotlin's
 * roundToInt) and clamped to 16 bits. The algorithm is reimplemented here, not copied; the Python
 * reference is libretto_tools.audio.area_average and the tests compare the two.
 *
 * On success it prints one line to stdout: "<input_rate> <input_channels> <input_frames> <output_samples>".
 */
#define MINIAUDIO_IMPLEMENTATION
#define MA_NO_DEVICE_IO
#define MA_NO_THREADING
#define MA_NO_ENCODING
#define MA_NO_GENERATION
#define MA_NO_RESOURCE_MANAGER
#define MA_NO_NODE_GRAPH
#define MA_NO_ENGINE
#include "miniaudio.h"

#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>

static int16_t clamp16(double value) {
    double rounded = floor(value + 0.5);
    if (rounded < -32768.0) return -32768;
    if (rounded > 32767.0) return 32767;
    return (int16_t) rounded;
}

int main(int argc, char **argv) {
    if (argc != 3) {
        fprintf(stderr, "usage: decode16k <input> <output.raw>\n");
        return 2;
    }
    ma_decoder_config config = ma_decoder_config_init(ma_format_s16, 0, 0);
    ma_decoder decoder;
    if (ma_decoder_init_file(argv[1], &config, &decoder) != MA_SUCCESS) {
        fprintf(stderr, "decode16k: cannot open or decode %s\n", argv[1]);
        return 1;
    }
    const ma_uint32 channels = decoder.outputChannels;
    const ma_uint32 rate = decoder.outputSampleRate;
    if (channels < 1 || channels > 8 || rate < 8000 || rate > 192000) {
        fprintf(stderr, "decode16k: unsupported format %u Hz, %u channels\n", rate, channels);
        ma_decoder_uninit(&decoder);
        return 1;
    }
    FILE *out = fopen(argv[2], "wb");
    if (!out) {
        fprintf(stderr, "decode16k: cannot write %s\n", argv[2]);
        ma_decoder_uninit(&decoder);
        return 1;
    }
    enum { CHUNK = 8192 };
    int16_t *buffer = malloc(sizeof(int16_t) * CHUNK * channels);
    int16_t outbuf[CHUNK];
    size_t outcount = 0;
    unsigned long long input_frames = 0, output_samples = 0;
    long long remaining = rate;
    double weighted = 0.0;
    for (;;) {
        ma_uint64 got = 0;
        ma_result result = ma_decoder_read_pcm_frames(&decoder, buffer, CHUNK, &got);
        for (ma_uint64 f = 0; f < got; ++f) {
            long long sum = 0;
            for (ma_uint32 c = 0; c < channels; ++c) sum += buffer[f * channels + c];
            const double mono = (double) sum / channels;
            long long units = 16000;
            while (units > 0) {
                const long long take = units < remaining ? units : remaining;
                weighted += mono * take;
                units -= take;
                remaining -= take;
                if (remaining == 0) {
                    outbuf[outcount++] = clamp16(weighted / rate);
                    output_samples++;
                    if (outcount == CHUNK) { fwrite(outbuf, sizeof(int16_t), outcount, out); outcount = 0; }
                    weighted = 0.0;
                    remaining = rate;
                }
            }
        }
        input_frames += got;
        if (result != MA_SUCCESS || got == 0) break;
    }
    if (outcount) fwrite(outbuf, sizeof(int16_t), outcount, out);
    free(buffer);
    ma_decoder_uninit(&decoder);
    if (fclose(out) != 0) {
        fprintf(stderr, "decode16k: write failed\n");
        return 1;
    }
    if (output_samples == 0) {
        fprintf(stderr, "decode16k: no samples decoded\n");
        return 1;
    }
    printf("%u %u %llu %llu\n", rate, channels, input_frames, output_samples);
    return 0;
}
