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
