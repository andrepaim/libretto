"""Decode audio to 16 kHz mono 16-bit PCM, and measure its length.

Decoding is done by `decode16k` (tools/scripts/decode16k.c, built by tools/scripts/build_whisper.sh),
which uses the miniaudio decoder that ships with whisper.cpp and then mixes down and resamples as
DistillPod's PcmWaveWriter does. `area_average` is the same algorithm in Python, used as the reference
in the tests.

    python -m libretto_tools.audio <file>      prints the decoded length in milliseconds
"""
from __future__ import annotations

import math
import os
import subprocess
import sys
import tempfile
import wave
from dataclasses import dataclass
from pathlib import Path

from . import paths

RATE = 16_000
BYTES_PER_MS = RATE * 2 // 1000  # 32


class AudioError(Exception):
    pass


@dataclass(frozen=True)
class Decoded:
    pcm: bytes  # 16 kHz mono signed 16-bit little-endian
    input_rate: int
    input_channels: int
    input_frames: int

    @property
    def duration_ms(self) -> int:
        """Length of the decoded audio, from the frames at the file's own rate."""
        return self.input_frames * 1000 // self.input_rate if self.input_rate else 0


def build_dir() -> Path:
    return paths.data_dir() / "build" / "whisper.cpp"


def decoder_path() -> Path:
    return Path(os.environ.get("LIBRETTO_DECODE16K", build_dir() / "bin" / "decode16k"))


def area_average(interleaved: list[int], rate: int, channels: int) -> list[int]:
    """Mean of the channels, then area-average resampling to 16 kHz, as DistillPod's PcmWaveWriter
    (commit 8b204f715d3d175b49089420c0f31e17b79effee): each input frame carries 16000 units, each
    output sample collects `rate` units; rounded half up (Kotlin roundToInt) and clamped."""
    if len(interleaved) % channels:
        raise AudioError("incomplete sample frame")
    out: list[int] = []
    remaining = rate
    weighted = 0.0
    for i in range(0, len(interleaved), channels):
        mono = sum(interleaved[i : i + channels]) / channels
        units = RATE
        while units > 0:
            take = min(units, remaining)
            weighted += mono * take
            units -= take
            remaining -= take
            if remaining == 0:
                out.append(max(-32768, min(32767, math.floor(weighted / rate + 0.5))))
                weighted = 0.0
                remaining = rate
    return out


def decode(path: Path) -> Decoded:
    """Decode a whole file with decode16k."""
    binary = decoder_path()
    if not binary.exists():
        raise AudioError(f"{binary} is missing; run tools/scripts/build_whisper.sh")
    with tempfile.TemporaryDirectory(prefix="libretto-decode-") as tmp:
        raw = Path(tmp) / "out.raw"
        result = subprocess.run([str(binary), str(path), str(raw)], capture_output=True, text=True)
        if result.returncode != 0:
            raise AudioError(f"decode16k failed on {path}: {result.stderr.strip()}")
        rate, channels, frames, samples = (int(x) for x in result.stdout.split())
        pcm = raw.read_bytes()
    if len(pcm) != samples * 2:
        raise AudioError(f"decode16k wrote {len(pcm)} bytes, expected {samples * 2}")
    return Decoded(pcm, rate, channels, frames)


def duration_ms(path: Path) -> int:
    return decode(path).duration_ms


def samples_to_ms(samples: int) -> int:
    return samples * 1000 // RATE


def slice_ms(pcm: bytes, start_ms: int, length_ms: int) -> bytes:
    """The PCM from `start_ms` for `length_ms`, cut short at the end of the audio."""
    return pcm[start_ms * BYTES_PER_MS : (start_ms + length_ms) * BYTES_PER_MS]


def pcm_to_float32(pcm: bytes):
    """16-bit PCM -> float32 samples in [-1, 1), divided by 32768 as Whisper's own loaders do.
    A numpy array when numpy is installed (the `transcribe` group brings it), otherwise array('f')."""
    try:
        import numpy
    except ImportError:
        import array
        ints = array.array("h")
        ints.frombytes(pcm)
        if sys.byteorder == "big":
            ints.byteswap()
        return array.array("f", (x / 32768 for x in ints))
    return numpy.frombuffer(pcm, dtype="<i2").astype(numpy.float32) / numpy.float32(32768)


def write_wav(path: Path, pcm: bytes) -> None:
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(pcm)


def read_wav_16k(path: Path) -> bytes:
    with wave.open(str(path), "rb") as w:
        if (w.getnchannels(), w.getsampwidth(), w.getframerate()) != (1, 2, RATE):
            raise AudioError(f"{path} is not 16 kHz mono 16-bit PCM")
        return w.readframes(w.getnframes())


def main(argv: list[str] | None = None) -> int:
    args = sys.argv[1:] if argv is None else argv
    if len(args) != 1:
        print("usage: python -m libretto_tools.audio <file>", file=sys.stderr)
        return 2
    d = decode(Path(args[0]))
    print(f"{d.duration_ms} ms ({d.input_rate} Hz, {d.input_channels} channel(s), {d.input_frames} frames)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
