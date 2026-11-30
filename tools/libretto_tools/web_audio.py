"""Audio helpers for the local server: byte ranges, decoded audio to play, and short excerpts
for the waveform.

The label is the play position of the audio element, so the browser must play each moment at
the time the tools give it. For WAV it does. For MP3 it does not after a jump: Chromium (and so
Chrome and Edge) places a seek in an MP3 by estimate, and on the Crocodile recording the audio
heard after a jump was 0 to 96 ms away from the position the element reported, different at
every place. So the server plays an MP3 (or any format the project's decoder reads) as the WAV
that decode16k makes of it, 16 kHz mono: the same samples, on the same time line, as the
recognition and the timing files use. ``DecodedAudio`` keeps the last few of these in memory.

The labelling page draws a waveform of the few seconds around the play position. A browser
can decode a short piece of audio itself, but only if the piece is cut cleanly: for WAV a new
header in front of the right samples, for MP3 whole frames. The server cuts the piece and says
at what time in the file it starts, so the drawing lines up with what the audio element plays.
When the decoded WAV exists the piece is cut from it; the MP3 cut is kept for when the decoder
has not been built.
"""
from __future__ import annotations

import io
import re
import threading
import wave
from collections import OrderedDict
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path

from . import audio as _audio

AudioError = _audio.AudioError

_RANGE = re.compile(r"^\s*bytes\s*=\s*(\d*)\s*-\s*(\d*)\s*$", re.IGNORECASE)

# Frames decoded before the asked start, so the decoder has its bit reservoir by then.
MP3_PREROLL_FRAMES = 4
# The fixed delay of an MP3 decoder, in samples, added to the encoder delay in the LAME tag.
MP3_DECODER_DELAY = 529
EXCERPT_MAX_MS = 30_000


class RangeNotSatisfiable(Exception):
    """The Range header asks only for bytes beyond the end of the file (answer 416)."""


class NoExcerpt(Exception):
    """This kind of audio file cannot be cut into an excerpt."""


def parse_range(header: str, size: int) -> tuple[int, int] | None:
    """The inclusive byte range a Range header asks for, or None to send the whole file.

    Only a single range is honoured. A header that cannot be understood, a reversed range or a
    list of several ranges is ignored, which RFC 9110 allows. A range starting at or beyond the
    end raises RangeNotSatisfiable.
    """
    match = _RANGE.match(header or "")
    if not match:
        return None
    first, last = match.groups()
    if first == "" and last == "":
        return None
    if first == "":
        length = int(last)
        if length == 0 or size == 0:
            raise RangeNotSatisfiable
        return max(0, size - length), size - 1
    start = int(first)
    end = int(last) if last != "" else size - 1
    if last != "" and end < start:
        return None
    if start >= size:
        raise RangeNotSatisfiable
    return start, min(end, size - 1)


# --- excerpts -------------------------------------------------------------------------------


def excerpt(path: Path, start_ms: int, end_ms: int) -> tuple[bytes, float, str]:
    """A decodable piece of ``path`` covering at least start_ms..end_ms (clamped to the file).

    Returns (bytes, the time in ms of the piece's first sample, content type).
    """
    start_ms = max(0, int(start_ms))
    end_ms = max(start_ms + 1, min(int(end_ms), start_ms + EXCERPT_MAX_MS))
    suffix = path.suffix.lower()
    if suffix == ".wav":
        return _wav_excerpt(path, start_ms, end_ms)
    if suffix == ".mp3":
        return _mp3_excerpt(path, start_ms, end_ms)
    raise NoExcerpt(suffix)


def wav_excerpt(wav: bytes, start_ms: int, end_ms: int) -> tuple[bytes, float, str]:
    """``excerpt`` for a WAV file held in memory."""
    start_ms = max(0, int(start_ms))
    end_ms = max(start_ms + 1, min(int(end_ms), start_ms + EXCERPT_MAX_MS))
    return _wav_excerpt(io.BytesIO(wav), start_ms, end_ms)


def _wav_excerpt(path, start_ms: int, end_ms: int) -> tuple[bytes, float, str]:
    with wave.open(path if isinstance(path, io.IOBase) else str(path), "rb") as source:
        rate = source.getframerate()
        total = source.getnframes()
        first = min(total, start_ms * rate // 1000)
        last = min(total, -(-end_ms * rate // 1000))
        source.setpos(first)
        frames = source.readframes(last - first)
        out = io.BytesIO()
        with wave.open(out, "wb") as target:
            target.setnchannels(source.getnchannels())
            target.setsampwidth(source.getsampwidth())
            target.setframerate(rate)
            target.writeframes(frames)
    start = first * 1000 / rate
    return out.getvalue(), int(start) if start == int(start) else start, "audio/wav"


# MPEG audio frame headers -------------------------------------------------------------------

_BITRATES = {  # kbit/s by (MPEG-1?, layer III) index 1..14
    True: [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320],
    False: [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160],
}
_RATES = {3: [44100, 48000, 32000], 2: [22050, 24000, 16000], 0: [11025, 12000, 8000]}


@dataclass(frozen=True)
class Mp3Index:
    offsets: tuple[int, ...]  # byte offset of every audio frame, the Info/Xing frame excluded
    lengths: tuple[int, ...]
    sample_rate: int
    samples_per_frame: int
    delay_samples: int  # samples a player drops at the start (encoder delay + decoder delay)

    def frame_time_ms(self, frame: int) -> float:
        return (frame * self.samples_per_frame - self.delay_samples) * 1000 / self.sample_rate


def _frame_header(data: bytes, at: int):
    """(length, sample_rate, samples_per_frame, mpeg1, mono) of a Layer III frame, or None."""
    if at + 4 > len(data) or data[at] != 0xFF or (data[at + 1] & 0xE0) != 0xE0:
        return None
    version = (data[at + 1] >> 3) & 3
    layer = (data[at + 1] >> 1) & 3
    bitrate_index = data[at + 2] >> 4
    rate_index = (data[at + 2] >> 2) & 3
    if version == 1 or layer != 1 or bitrate_index in (0, 15) or rate_index == 3:
        return None
    mpeg1 = version == 3
    rate = _RATES[version][rate_index]
    padding = (data[at + 2] >> 1) & 1
    bitrate = _BITRATES[mpeg1][bitrate_index] * 1000
    length = (144 if mpeg1 else 72) * bitrate // rate + padding
    mono = (data[at + 3] >> 6) == 3
    return length, rate, 1152 if mpeg1 else 576, mpeg1, mono


def _id3_size(data: bytes) -> int:
    if data[:3] != b"ID3" or len(data) < 10:
        return 0
    size = 0
    for byte in data[6:10]:
        size = (size << 7) | (byte & 0x7F)
    footer = 10 if data[5] & 0x10 else 0
    return 10 + size + footer


def _info_delay(data: bytes, at: int, mpeg1: bool, mono: bool) -> int | None:
    """If the frame at ``at`` is a Xing/Info frame, the encoder delay in its LAME tag (or 0)."""
    side = (17 if mono else 32) if mpeg1 else (9 if mono else 17)
    tag = at + 4 + side
    if data[tag : tag + 4] not in (b"Xing", b"Info"):
        return None
    flags = int.from_bytes(data[tag + 4 : tag + 8], "big")
    lame = tag + 8 + (4 if flags & 1 else 0) + (4 if flags & 2 else 0)
    lame += (100 if flags & 4 else 0) + (4 if flags & 8 else 0)
    if data[lame : lame + 4] != b"LAME":
        return 0
    value = int.from_bytes(data[lame + 21 : lame + 24], "big")
    return value >> 12


@lru_cache(maxsize=16)
def _mp3_index_cached(path: str, size: int, mtime: float) -> Mp3Index:
    data = Path(path).read_bytes()
    at = _id3_size(data)
    offsets: list[int] = []
    lengths: list[int] = []
    rate = spf = 0
    delay = None
    while at + 4 <= len(data):
        header = _frame_header(data, at)
        if header is None:
            at += 1  # resynchronise
            continue
        length, frame_rate, frame_spf, mpeg1, mono = header
        if not offsets and delay is None:
            info = _info_delay(data, at, mpeg1, mono)
            if info is not None:
                delay = info + MP3_DECODER_DELAY
                at += length
                continue
        if not offsets:
            rate, spf = frame_rate, frame_spf
        offsets.append(at)
        lengths.append(min(length, len(data) - at))
        at += length
    if not offsets:
        raise NoExcerpt("no MPEG audio frames")
    return Mp3Index(tuple(offsets), tuple(lengths), rate, spf, delay or 0)


def mp3_index(path: Path) -> Mp3Index:
    stat = path.stat()
    return _mp3_index_cached(str(path), stat.st_size, stat.st_mtime)


def _mp3_excerpt(path: Path, start_ms: int, end_ms: int) -> tuple[bytes, float, str]:
    index = mp3_index(path)
    frame_ms = index.samples_per_frame * 1000 / index.sample_rate
    delay_ms = index.delay_samples * 1000 / index.sample_rate
    count = len(index.offsets)
    first = max(0, int((start_ms + delay_ms) // frame_ms) - MP3_PREROLL_FRAMES)
    last = min(count - 1, int((end_ms + delay_ms) // frame_ms) + 1)
    first = min(first, last)
    begin = index.offsets[first]
    finish = index.offsets[last] + index.lengths[last]
    with open(path, "rb") as handle:
        handle.seek(begin)
        data = handle.read(finish - begin)
    return data, index.frame_time_ms(first), "audio/mpeg"


# --- decoded audio to play ------------------------------------------------------------------


def wav_bytes(pcm: bytes, rate: int = _audio.RATE) -> bytes:
    """A whole WAV file (mono, 16-bit) holding ``pcm``."""
    out = io.BytesIO()
    with wave.open(out, "wb") as target:
        target.setnchannels(1)
        target.setsampwidth(2)
        target.setframerate(rate)
        target.writeframes(pcm)
    return out.getvalue()


class DecodedAudio:
    """The audio files of the recordings as 16 kHz WAV made by decode16k, the last few in memory.

    A file of 40 minutes takes about 77 MB and a second or two to decode. ``wav`` returns None
    when the file is a WAV already (the browser seeks in it exactly), and raises
    ``audio.AudioError`` when the decoder is missing or cannot read the file.
    """

    def __init__(self, keep: int = 4, decode=None):
        self.keep = keep
        self._decode = decode  # None: audio.decode, looked up when used
        self._files: OrderedDict = OrderedDict()  # path -> (stat key, wav bytes)
        self._lock = threading.Lock()
        self._busy: dict[str, threading.Lock] = {}

    @staticmethod
    def needed(path: Path) -> bool:
        return Path(path).suffix.lower() != ".wav"

    @staticmethod
    def available() -> bool:
        return _audio.decoder_path().is_file()

    def wav(self, path: Path) -> bytes | None:
        path = Path(path)
        if not self.needed(path):
            return None
        stat = path.stat()
        key = (stat.st_size, stat.st_mtime_ns)
        name = str(path)
        with self._lock:
            busy = self._busy.setdefault(name, threading.Lock())
        with busy:  # one decoding of a file at a time; the others wait for it
            with self._lock:
                cached = self._files.get(name)
                if cached and cached[0] == key:
                    self._files.move_to_end(name)
                    return cached[1]
            data = wav_bytes((self._decode or _audio.decode)(path).pcm)
            with self._lock:
                self._files[name] = (key, data)
                self._files.move_to_end(name)
                while len(self._files) > self.keep:
                    self._files.popitem(last=False)
            return data
