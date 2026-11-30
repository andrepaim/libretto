"""Byte ranges and the short audio excerpts the waveform is drawn from."""
from __future__ import annotations

import io
import struct
import wave

import pytest

from libretto_tools import web_audio as wa


@pytest.mark.parametrize(
    "header,expected",
    [
        ("bytes=0-9", (0, 9)),
        ("bytes=10-", (10, 99)),
        ("bytes=-5", (95, 99)),
        ("bytes=-500", (0, 99)),
        ("bytes=90-500", (90, 99)),
        ("bytes=99-99", (99, 99)),
        ("bytes= 3 - 7", (3, 7)),
        ("BYTES=3-7", (3, 7)),
    ],
)
def test_satisfiable_ranges(header, expected):
    assert wa.parse_range(header, 100) == expected


@pytest.mark.parametrize("header", ["bytes=100-", "bytes=150-200", "bytes=-0"])
def test_unsatisfiable_ranges(header):
    with pytest.raises(wa.RangeNotSatisfiable):
        wa.parse_range(header, 100)


@pytest.mark.parametrize(
    "header",
    ["", "bytes", "bytes=", "bytes=abc", "items=0-1", "bytes=5-2", "bytes=-", "bytes=0-1,5-6",
     "bytes=1-2-3", "bytes=+1-2"],
)
def test_ranges_that_are_ignored(header):
    """A Range header that cannot be understood is ignored: the whole file is sent (RFC 9110)."""
    assert wa.parse_range(header, 100) is None


def test_empty_file_has_no_satisfiable_range():
    with pytest.raises(wa.RangeNotSatisfiable):
        wa.parse_range("bytes=0-0", 0)


# --- WAV excerpts ---------------------------------------------------------------------------


def write_wav(path, rate=8000, seconds=3):
    frames = b"".join(struct.pack("<h", (i % 1000) - 500) for i in range(rate * seconds))
    with wave.open(str(path), "wb") as out:
        out.setnchannels(1)
        out.setsampwidth(2)
        out.setframerate(rate)
        out.writeframes(frames)
    return frames


def test_wav_excerpt_starts_exactly_where_asked(tmp_path):
    path = tmp_path / "x.wav"
    frames = write_wav(path)
    data, start_ms, kind = wa.excerpt(path, 1_250, 1_750)
    assert kind == "audio/wav" and start_ms == 1_250
    with wave.open(io.BytesIO(data)) as part:
        assert part.getframerate() == 8000
        got = part.readframes(part.getnframes())
    assert got == frames[10_000 * 2 : 14_000 * 2]


def test_wav_excerpt_is_clamped_to_the_file(tmp_path):
    path = tmp_path / "x.wav"
    write_wav(path)
    data, start_ms, _ = wa.excerpt(path, 2_500, 9_000)
    with wave.open(io.BytesIO(data)) as part:
        assert part.getnframes() == 4_000
    assert start_ms == 2_500


# --- MP3 frame index ------------------------------------------------------------------------

# MPEG-1 Layer III, 64 kbit/s, 44100 Hz, no padding, no CRC: frame of 208 bytes.
HEADER = bytes([0xFF, 0xFB, 0x50, 0x00])
FRAME = 208


def fake_mp3(frames, id3=True, info=None):
    out = bytearray()
    if id3:
        body = b"\x00" * 100
        size = len(body)
        syncsafe = bytes([(size >> 21) & 0x7F, (size >> 14) & 0x7F, (size >> 7) & 0x7F, size & 0x7F])
        out += b"ID3\x04\x00\x00" + syncsafe + body
    if info is not None:
        out += info
    for k in range(frames):
        out += HEADER + bytes([k % 256]) * (FRAME - 4)
    return bytes(out)


def info_frame(delay, padding):
    frame = bytearray(HEADER + b"\x00" * (FRAME - 4))
    at = 4 + 32  # side information of MPEG-1 stereo
    frame[at : at + 4] = b"Info"
    frame[at + 4 : at + 8] = struct.pack(">I", 0x0F)  # frames, bytes, toc, quality
    lame = at + 8 + 4 + 4 + 100 + 4
    frame[lame : lame + 9] = b"LAME3.100"
    value = (delay << 12) | padding
    frame[lame + 21 : lame + 24] = value.to_bytes(3, "big")
    return bytes(frame)


def test_mp3_index_finds_every_frame(tmp_path):
    path = tmp_path / "x.mp3"
    path.write_bytes(fake_mp3(100))
    index = wa.mp3_index(path)
    assert index.sample_rate == 44_100 and index.samples_per_frame == 1152
    assert len(index.offsets) == 100
    assert index.offsets[0] == 110 and index.offsets[1] == 110 + FRAME
    assert index.delay_samples == 0


def test_mp3_info_frame_is_skipped_and_its_delay_read(tmp_path):
    path = tmp_path / "x.mp3"
    path.write_bytes(fake_mp3(50, info=info_frame(576, 1000)))
    index = wa.mp3_index(path)
    assert len(index.offsets) == 50
    assert index.offsets[0] == 110 + FRAME
    assert index.delay_samples == 576 + 529


def test_mp3_excerpt_is_whole_frames_with_their_start_time(tmp_path):
    path = tmp_path / "x.mp3"
    path.write_bytes(fake_mp3(400))
    frame_ms = 1152 / 44.1
    data, start_ms, kind = wa.excerpt(path, 2_000, 3_000)
    assert kind == "audio/mpeg"
    first = int(2_000 // frame_ms) - wa.MP3_PREROLL_FRAMES
    assert start_ms == pytest.approx(first * frame_ms, abs=0.01)
    assert data[:4] == HEADER and len(data) % FRAME == 0
    assert data[4] == first % 256
    last = len(data) // FRAME + first - 1
    assert last * frame_ms >= 3_000 - frame_ms


def test_mp3_excerpt_times_account_for_the_encoder_delay(tmp_path):
    path = tmp_path / "x.mp3"
    path.write_bytes(fake_mp3(400, info=info_frame(576, 0)))
    data, start_ms, _ = wa.excerpt(path, 2_000, 2_500)
    delay_ms = (576 + 529) / 44.1
    frame_ms = 1152 / 44.1
    first = data[4]
    assert start_ms == pytest.approx(first * frame_ms - delay_ms, abs=0.01)
    assert start_ms <= 2_000 - wa.MP3_PREROLL_FRAMES * frame_ms + frame_ms


def test_other_formats_have_no_excerpt(tmp_path):
    path = tmp_path / "x.ogg"
    path.write_bytes(b"OggS" + b"\x00" * 100)
    with pytest.raises(wa.NoExcerpt):
        wa.excerpt(path, 0, 1000)


# --- the frame layout of the LibriVox 64 kbit/s files -------------------------------------
# MPEG-2 Layer III, 22050 Hz, mono, 64 kbit/s: 576 samples a frame, 208 or 209 bytes (the padding
# bit is set on most frames), and an Info frame whose LAME tag gives an encoder delay of 576.

LSF_FRAME = 72 * 64_000 // 22_050  # 208 bytes, 209 with padding


def lsf_header(padding):
    return bytes([0xFF, 0xF3, 0x80 | (padding << 1), 0xC4])


def lsf_mp3(frames, delay=576):
    out = bytearray(b"ID3\x03\x00\x00\x00\x00\x02\x1c" + b"\x00" * 284)  # a 294-byte ID3 tag
    info = bytearray(lsf_header(0) + b"\x00" * (LSF_FRAME - 4))
    at = 4 + 9  # side information of MPEG-2 mono
    info[at : at + 4] = b"Info"
    info[at + 4 : at + 8] = struct.pack(">I", 0x0F)
    lame = at + 8 + 4 + 4 + 100 + 4
    info[lame : lame + 9] = b"LAME3.99r"
    info[lame + 21 : lame + 24] = ((delay << 12) | 600).to_bytes(3, "big")
    out += info
    for k in range(frames):
        pad = 0 if k % 50 == 0 else 1
        out += lsf_header(pad) + bytes([k % 256]) * (LSF_FRAME + pad - 4)
    return bytes(out)


def test_mpeg2_mono_frames_and_their_delay_are_read(tmp_path):
    path = tmp_path / "x.mp3"
    path.write_bytes(lsf_mp3(300))
    index = wa.mp3_index(path)
    assert (index.sample_rate, index.samples_per_frame) == (22_050, 576)
    assert len(index.offsets) == 300
    assert index.offsets[0] == 294 + LSF_FRAME
    assert index.lengths[0] == LSF_FRAME and index.lengths[1] == LSF_FRAME + 1
    assert index.delay_samples == 576 + 529


@pytest.mark.parametrize("asked", [0, 40, 300, 1_234, 5_000])
def test_mpeg2_excerpt_starts_where_its_first_frame_is_heard(tmp_path, asked):
    path = tmp_path / "x.mp3"
    path.write_bytes(lsf_mp3(300))
    data, start_ms, _ = wa.excerpt(path, asked, asked + 1_000)
    first = data[4]  # each fake frame is filled with its own number
    assert data[:2] == b"\xff\xf3"
    # a player drops 576 + 529 samples, so frame k is heard from (576 k - 1105) / 22.05 ms
    assert start_ms == pytest.approx((576 * first - 1105) / 22.05, abs=0.001)
    assert first == 0 or start_ms <= asked - (wa.MP3_PREROLL_FRAMES - 1) * 576 / 22.05
    frames_in = 0
    at = 0
    while at < len(data):
        frames_in += 1
        at += LSF_FRAME + ((data[at + 2] >> 1) & 1)
    assert at == len(data)  # whole frames only
    assert (576 * (first + frames_in) - 1105) / 22.05 >= asked + 1_000


# --- decoded audio to play ------------------------------------------------------------------


class FakeDecode:
    def __init__(self):
        self.calls = []

    def __call__(self, path):
        from libretto_tools.audio import Decoded

        self.calls.append(path.name)
        pcm = b"".join(struct.pack("<h", k % 1000) for k in range(16_000 * 2))  # 2 s
        return Decoded(pcm, 22_050, 1, 44_100)


def test_decoded_audio_is_a_16k_wav_kept_for_later(tmp_path):
    fake = FakeDecode()
    cache = wa.DecodedAudio(keep=2, decode=fake)
    for name in ("a.mp3", "b.mp3", "c.mp3"):
        (tmp_path / name).write_bytes(b"x")
    wav = cache.wav(tmp_path / "a.mp3")
    with wave.open(io.BytesIO(wav)) as w:
        assert (w.getnchannels(), w.getsampwidth(), w.getframerate(), w.getnframes()) == (
            1, 2, 16_000, 32_000)
    assert cache.wav(tmp_path / "a.mp3") is wav and fake.calls == ["a.mp3"]
    cache.wav(tmp_path / "b.mp3")
    cache.wav(tmp_path / "c.mp3")  # a.mp3 is the oldest and is let go
    cache.wav(tmp_path / "a.mp3")
    assert fake.calls == ["a.mp3", "b.mp3", "c.mp3", "a.mp3"]


def test_a_changed_file_is_decoded_again(tmp_path):
    import os

    fake = FakeDecode()
    cache = wa.DecodedAudio(decode=fake)
    path = tmp_path / "a.mp3"
    path.write_bytes(b"x")
    cache.wav(path)
    path.write_bytes(b"xy")
    os.utime(path, ns=(1, 1))
    cache.wav(path)
    assert fake.calls == ["a.mp3", "a.mp3"]


def test_a_wav_needs_no_decoding(tmp_path):
    cache = wa.DecodedAudio(decode=FakeDecode())
    assert cache.wav(tmp_path / "x.wav") is None


def test_excerpt_of_the_decoded_wav_starts_exactly_where_asked():
    pcm = b"".join(struct.pack("<h", k % 30000) for k in range(16_000 * 3))
    data, start_ms, kind = wa.wav_excerpt(wa.wav_bytes(pcm), 1_250, 2_000)
    assert kind == "audio/wav" and start_ms == 1_250
    with wave.open(io.BytesIO(data)) as w:
        frames = w.readframes(w.getnframes())
    assert frames[:2] == struct.pack("<h", 20_000) and len(frames) == 750 * 16 * 2
