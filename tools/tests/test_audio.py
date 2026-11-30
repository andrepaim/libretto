import random
import struct
import subprocess
import wave

import pytest

from libretto_tools import audio


def test_area_average_matches_distillpod_downmix_and_resampling():
    # Vectors from DistillPod's PcmWaveWriterTest (commit 8b204f715d3d175b49089420c0f31e17b79effee).
    stereo = [12000, 6000, 6000, 0, 0, -6000, -12000, -6000, -6000, 0, 0, 6000]
    assert audio.area_average(stereo, 48000, 2) == [3000, -3000]
    mono = [1234] * 44100
    out = audio.area_average(mono, 44100, 1)
    assert len(out) == 16000
    assert out[-1] == 1234


def test_area_average_rounds_half_up_and_clamps():
    # 32000 Hz -> 16000 Hz averages pairs: (1+2)/2 = 1.5 -> 2, (-1-2)/2 = -1.5 -> -1 (Kotlin roundToInt).
    assert audio.area_average([1, 2, -1, -2], 32000, 1) == [2, -1]
    assert audio.area_average([32767, 32767], 16000, 2) == [32767]


def test_wav_round_trip_and_slicing(tmp_path):
    samples = list(range(-8000, 8000))  # one second
    pcm = struct.pack(f"<{len(samples)}h", *samples)
    path = tmp_path / "x.wav"
    audio.write_wav(path, pcm)
    with wave.open(str(path)) as w:
        assert (w.getnchannels(), w.getframerate(), w.getsampwidth()) == (1, 16000, 2)
    assert audio.read_wav_16k(path) == pcm
    part = audio.slice_ms(pcm, 250, 500)
    assert len(part) == 8000 * 2
    assert struct.unpack("<h", part[:2])[0] == samples[4000]
    assert audio.slice_ms(pcm, 900, 500) == pcm[900 * 32 :]
    assert audio.samples_to_ms(len(pcm) // 2) == 1000


def test_decoded_pcm_reports_its_length():
    decoded = audio.Decoded(pcm=b"\0\0" * 16000 * 3, input_rate=44100, input_channels=2, input_frames=44100 * 3 + 10)
    assert decoded.duration_ms == 3000


@pytest.mark.skipif(not audio.decoder_path().exists(), reason="decode16k not built (tools/scripts/build_whisper.sh)")
def test_c_decoder_matches_python_reference(tmp_path):
    rng = random.Random(7)
    frames = 44100 // 2
    interleaved = [rng.randint(-20000, 20000) for _ in range(frames * 2)]
    src = tmp_path / "in.wav"
    with wave.open(str(src), "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(44100)
        w.writeframes(struct.pack(f"<{len(interleaved)}h", *interleaved))
    decoded = audio.decode(src)
    expected = audio.area_average(interleaved, 44100, 2)
    assert decoded.input_rate == 44100 and decoded.input_channels == 2 and decoded.input_frames == frames
    assert decoded.pcm == struct.pack(f"<{len(expected)}h", *expected)
    assert decoded.duration_ms == 500


@pytest.mark.skipif(not audio.decoder_path().exists(), reason="decode16k not built")
def test_c_decoder_fails_on_garbage(tmp_path):
    bad = tmp_path / "bad.mp3"
    bad.write_bytes(b"not audio at all" * 10)
    with pytest.raises((audio.AudioError, subprocess.CalledProcessError)):
        audio.decode(bad)


def test_pcm_to_float32_scales_by_32768():
    pcm = struct.pack("<4h", -32768, -16384, 0, 32767)
    samples = audio.pcm_to_float32(pcm)
    assert list(samples) == [-1.0, -0.5, 0.0, 32767 / 32768]
    assert samples.itemsize == 4
    assert len(audio.pcm_to_float32(b"")) == 0
