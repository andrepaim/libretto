"""Recognise the speech in each audio file of a fetched recording.

    python -m libretto_tools.recognise <librivox_id> --config <name> [--file N ...]

Writes recordings/<id>/recognition/<stem>.<config>.json (docs/formats.md, section 3).

Configurations:
  tiny-phone, base-phone   DistillPod's path: 120-second windows, each decoded from 2 seconds before its
                           start; segments moved to file time, clipped to the window, and the first one
                           trimmed of words repeated from the previous 6 seconds. Greedy decoding, at
                           most 4 threads, the language given, CPU only. Like the phone, nothing is
                           carried from one window to the next (no_context), but inside a window each
                           30-second piece is decoded with the text of the pieces before it as prompt
                           (whisper.cpp's n_max_text_ctx, left at its default as the phone leaves it).
  base-phone-tokens        as base-phone, with per-token times.
  base-whole               the file in one run with the same decoding settings.
  base-whole-tokens        as base-whole, with per-token times.
  ...-noprev               as the configuration without the suffix, without the previous text as
                           prompt inside a run: whisper-cli -mc 0 (n_max_text_ctx 0), faster-whisper
                           condition_on_previous_text False. Not what the phone does today.
  small-gpu, medium-gpu,   larger Whisper models for transcripts made ahead of time on a desktop:
  large-v3-turbo-gpu,      faster-whisper (CTranslate2) on an NVIDIA GPU in float16, the file in one
  large-v3-gpu             run, beam search of 5 with faster-whisper's usual fallback settings. Needs
                           the optional dependency group `transcribe` (uv pip install -e '.[transcribe]').

The phone logic follows DistillPod's TranscriptionRepository.kt (the chunk loop) and ChunkJoin.kt
(trimRepeatedOverlap) at DistillPod commit 8b204f715d3d175b49089420c0f31e17b79effee, translated to
Python; that part is GPL-3.0-only.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import re
import resource
import subprocess
import sys
import tempfile
import threading
import time
import unicodedata
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

from . import audio, fetch, paths

ENGINE_NAME = "whisper.cpp"
PINNED_REVISION = "482279b8a18855ba741d7b88c30fcb3874691f59"
SUBMODULE = paths.REPO_ROOT / "third_party" / "whisper.cpp"
CHUNK_MS = 120_000
LEAD_IN_MS = 2_000
OVERLAP_LOOKBACK_MS = 6_000

TOKEN_TIMES = (
    "start_ms/end_ms: whisper.cpp token_timestamps (the timestamp-token heuristic, thold_pt 0.01), "
    "per token. dtw_ms: the token's DTW time (cross-attention alignment heads preset '<model>', "
    "context flash_attn off because DTW needs it), the point where whisper.cpp places the token. "
    "In phone mode token times are clamped into their segment's clipped range."
)


class RecognitionError(Exception):
    pass


@dataclass(frozen=True)
class Config:
    model: str
    mode: str  # "phone" or "whole"
    tokens: bool
    engine: str = ENGINE_NAME
    # Decode each 30-second piece with the text decoded before it in the same run as prompt:
    # faster-whisper's condition_on_previous_text; for whisper.cpp, False passes -mc 0.
    previous_text: bool = True


FASTER = "faster-whisper"

CONFIGS = {
    "tiny-phone": Config("tiny", "phone", False),
    "base-phone": Config("base", "phone", False),
    "base-phone-tokens": Config("base", "phone", True),
    "base-whole": Config("base", "whole", False),
    "base-whole-tokens": Config("base", "whole", True),
    "small-gpu": Config("small", "whole", False, FASTER),
    "medium-gpu": Config("medium", "whole", False, FASTER),
    "large-v3-turbo-gpu": Config("large-v3-turbo", "whole", False, FASTER),
    "large-v3-gpu": Config("large-v3", "whole", False, FASTER),
    # Without the previous text as prompt: large-v3-turbo otherwise drifts into lower case without
    # punctuation for whole files (seen on recording 11117).
    "large-v3-turbo-gpu-noprev": Config("large-v3-turbo", "whole", False, FASTER, previous_text=False),
    "large-v3-gpu-noprev": Config("large-v3", "whole", False, FASTER, previous_text=False),
    # Without the previous text inside a run, against repetition loops that carry on from one piece
    # to the next and segment times that settle on whole seconds.
    "tiny-phone-noprev": Config("tiny", "phone", False, previous_text=False),
    "base-phone-tokens-noprev": Config("base", "phone", True, previous_text=False),
    "base-whole-tokens-noprev": Config("base", "whole", True, previous_text=False),
    "medium-gpu-noprev": Config("medium", "whole", False, FASTER, previous_text=False),
}

# LibriVox language names -> whisper language codes. Extend as needed.
LANGUAGES = {
    "english": "en", "portuguese": "pt", "spanish": "es", "french": "fr", "german": "de",
    "italian": "it", "dutch": "nl", "russian": "ru", "polish": "pl", "latin": "la",
    "finnish": "fi", "swedish": "sv", "danish": "da", "greek": "el", "japanese": "ja", "chinese": "zh",
}


def language_code(name: str) -> str:
    try:
        return LANGUAGES[name.strip().lower()]
    except KeyError:
        raise RecognitionError(f"no whisper language code known for LibriVox language {name!r}") from None


# --- the phone's window plan and joining --------------------------------------------------------

@dataclass(frozen=True)
class Window:
    start: int         # the window's own range, in file time
    end: int
    decode_start: int  # the audio handed to the recogniser: [decode_start, decode_end)
    decode_end: int


def plan_windows(duration_ms: int, chunk_ms: int = CHUNK_MS, lead_in_ms: int = LEAD_IN_MS) -> list[Window]:
    """Windows start at 0, chunk, 2*chunk, ... while before the end; each is decoded from lead_in
    before its start (decodeChunk(source, wave, decodeStart, CHUNK_MS + start - decodeStart))."""
    windows = []
    start = 0
    while start < duration_ms:
        decode_start = max(start - lead_in_ms, 0)
        length = chunk_ms + start - decode_start
        windows.append(Window(start, min(start + chunk_ms, duration_ms), decode_start,
                              min(decode_start + length, duration_ms)))
        start += chunk_ms
    return windows


_JAVA_SPACE = re.compile(r"[ \t\n\x0b\f\r]+")  # Java's \s


def _normalize(word: str) -> str:
    return "".join(c for c in word.lower() if unicodedata.category(c)[0] in "LN")


def overlap_word_count(previous: str, following: str) -> int:
    """How many leading words of `following` repeat the end of `previous` (0, or at least 2)."""
    before = _JAVA_SPACE.split(previous.strip())[-40:]
    after = _JAVA_SPACE.split(following.strip())
    for count in range(min(len(before), len(after), 40), 1, -1):
        a = [_normalize(w) for w in before[-count:]]
        b = [_normalize(w) for w in after[:count]]
        if a == b and any(x.strip() for x in a):
            return count
    return 0


def trim_repeated_overlap(previous: str, following: str) -> str:
    """trimRepeatedOverlap: drop a repeated overlap only when several normalised words agree."""
    count = overlap_word_count(previous, following)
    if count:
        return " ".join(_JAVA_SPACE.split(following.strip())[count:])
    return following.strip()


def _drop_words(tokens: list[dict], count: int) -> list[dict]:
    """Drop the tokens that make up the first `count` whitespace-separated words."""
    if not count:
        return tokens
    words, kept = 0, []
    for t in tokens:
        text = t["text"]
        if text.strip() and (text[:1].isspace() or words == 0):
            words += 1
        if words > count:
            kept.append(t)
    return kept


def _move_tokens(tokens: list[dict], offset: int, lo: int, hi: int) -> list[dict]:
    out = []
    clamp = lambda v: max(lo, min(hi, v))
    for t in tokens:
        moved = {"text": t["text"]}
        moved["start_ms"] = clamp(t["start_ms"] + offset) if t.get("start_ms") is not None else None
        moved["end_ms"] = clamp(t["end_ms"] + offset) if t.get("end_ms") is not None else None
        moved["p"] = t["p"]
        if "dtw_ms" in t:
            moved["dtw_ms"] = clamp(t["dtw_ms"] + offset) if t["dtw_ms"] is not None else None
        out.append(moved)
    return out


def join_window(raw: list[dict], window: Window, previous: list[dict]) -> list[dict]:
    """One window's raw segments (clip time) -> file-time segments, as TranscriptionRepository does.

    `previous` holds the segments already kept from earlier windows."""
    start, end = window.start, window.end
    context = " ".join(s["text"] for s in sorted(previous, key=lambda s: s["start_ms"])
                       if s["end_ms"] > max(start - OVERLAP_LOOKBACK_MS, 0) and s["start_ms"] < start)
    out, first = [], True
    for segment in raw:
        a = window.decode_start + segment["start_ms"]
        b = window.decode_start + segment["end_ms"]
        if b <= start or a >= end:
            continue
        body = segment["text"].strip()
        dropped = 0
        if first and a < start:
            dropped = overlap_word_count(context, body)
            body = trim_repeated_overlap(context, body)
        first = False
        if not body.strip():
            continue
        a2 = max(a, start)
        b2 = max(min(b, end), a2)
        kept = {"start_ms": a2, "end_ms": b2, "text": body}
        if "tokens" in segment:
            kept["tokens"] = _move_tokens(_drop_words(segment["tokens"], dropped), window.decode_start, a2, b2)
        out.append(kept)
    return out


def run_phone(engine, pcm: bytes, duration_ms: int, language: str, tokens: bool,
              log: Callable[[str], None] = lambda s: None) -> list[dict]:
    if duration_ms <= 0:
        raise RecognitionError("the audio has no duration")
    saved: list[dict] = []
    windows = plan_windows(duration_ms)
    for i, w in enumerate(windows):
        clip = audio.slice_ms(pcm, w.decode_start, w.decode_end - w.decode_start)
        raw = engine.transcribe(clip, language, tokens)
        saved.extend(join_window(raw, w, saved))
        log(f"  window {i + 1}/{len(windows)} {w.start / 1000:.0f}-{w.end / 1000:.0f} s: {len(raw)} raw segments")
    return sorted(saved, key=lambda s: s["start_ms"])


def run_whole(engine, pcm: bytes, duration_ms: int, language: str, tokens: bool,
              log: Callable[[str], None] = lambda s: None) -> list[dict]:
    out = []
    for segment in engine.transcribe(pcm, language, tokens):
        a, b = segment["start_ms"], min(segment["end_ms"], duration_ms)
        body = segment["text"].strip()
        if a >= duration_ms or not body:
            continue
        b = max(a, b)
        kept = {"start_ms": a, "end_ms": b, "text": body}
        if "tokens" in segment:
            kept["tokens"] = _move_tokens(segment["tokens"], 0, a, b)
        out.append(kept)
    return out


# --- whisper.cpp's command-line program -----------------------------------------------------------

_SPECIAL = re.compile(r"^(\[_.*\]|<\|.*\|>)$")


def parse_cli_json(doc: dict, tokens: bool, dtw: bool) -> list[dict]:
    """whisper-cli -oj / -ojf output -> segments in clip time (ms), special tokens left out."""
    model = doc.get("model") or {}
    eot = (50257 if model.get("multilingual") else 50256) if model else None
    out = []
    for s in doc.get("transcription") or []:
        seg = {"start_ms": int(s["offsets"]["from"]), "end_ms": int(s["offsets"]["to"]), "text": s["text"]}
        if tokens:
            toks = []
            for t in s.get("tokens") or []:
                if _SPECIAL.match(t["text"]) or (eot is not None and t.get("id", 0) >= eot):
                    continue
                offsets = t.get("offsets")
                tok = {
                    "text": t["text"],
                    "start_ms": int(offsets["from"]) if offsets else None,
                    "end_ms": int(offsets["to"]) if offsets else None,
                    "p": round(float(t["p"]), 6),
                }
                if dtw:
                    tok["dtw_ms"] = int(t["t_dtw"]) * 10 if t.get("t_dtw", -1) >= 0 else None
                toks.append(tok)
            seg["tokens"] = toks
        out.append(seg)
    return out


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def built_revision() -> str:
    marker = audio.build_dir() / "REVISION"
    if not marker.exists():
        raise RecognitionError(f"{marker} is missing; run tools/scripts/build_whisper.sh")
    revision = marker.read_text().strip()
    if revision != PINNED_REVISION:
        raise RecognitionError(f"whisper.cpp was built at {revision}, expected {PINNED_REVISION}")
    return revision


class WhisperCli:
    """Runs whisper-cli on one clip at a time, with the settings of DistillPod's WhisperBridge.cpp:
    whisper_full_default_params(GREEDY) (best_of 5, temperature 0 with fallback step 0.2,
    no_context, n_max_text_ctx 16384), translate off, language given, at most 4 threads, CPU.
    previous_text False adds -mc 0 (n_max_text_ctx 0), which the phone does not do."""

    def __init__(self, binary: Path, model: Path, model_id: str, threads: int | None = None,
                 previous_text: bool = True):
        self.binary = Path(binary)
        self.model = Path(model)
        self.model_id = model_id
        self.threads = threads or min(4, max(1, os.cpu_count() or 1))
        self.previous_text = previous_text
        self._sha256: str | None = None
        self.last_args: list[str] = []

    @classmethod
    def for_model(cls, model_id: str, log: Callable[[str], None] = lambda s: None,
                  previous_text: bool = True) -> "WhisperCli":
        binary = audio.build_dir() / "bin" / "whisper-cli"
        if not binary.exists():
            raise RecognitionError(f"{binary} is missing; run tools/scripts/build_whisper.sh")
        return cls(binary, fetch.fetch_model(model_id, log=log), model_id, previous_text=previous_text)

    def _extra_flags(self, tokens: bool) -> list[str]:
        return (["-ojf", "-dtw", self.model_id, "-nfa"] if tokens else []) + ([] if self.previous_text else ["-mc", "0"])

    def arguments(self, wav: Path, out_prefix: Path, language: str, tokens: bool) -> list[str]:
        args = [str(self.binary), "-m", str(self.model), "-f", str(wav), "-of", str(out_prefix),
                "-l", language, "-t", str(self.threads), "-bs", "1", "-bo", "5", "-ng", "-np", "-oj"]
        return args + self._extra_flags(tokens)

    def transcribe(self, pcm: bytes, language: str, tokens: bool) -> list[dict]:
        with tempfile.TemporaryDirectory(prefix="libretto-whisper-") as tmp:
            wav, prefix = Path(tmp) / "clip.wav", Path(tmp) / "out"
            audio.write_wav(wav, pcm)
            args = self.arguments(wav, prefix, language, tokens)
            self.last_args = args
            result = subprocess.run(args, capture_output=True)
            if result.returncode != 0:
                raise RecognitionError(f"whisper-cli failed ({result.returncode}): "
                                       f"{result.stderr.decode('utf-8', 'replace')[-2000:]}")
            text = prefix.with_suffix(".json").read_bytes().decode("utf-8", "replace")
        return parse_cli_json(json.loads(text, strict=False), tokens=tokens, dtw=tokens)

    def describe(self, tokens: bool = False) -> dict:
        if self._sha256 is None:
            self._sha256 = sha256_file(self.model)
        return {
            "name": ENGINE_NAME,
            "revision": built_revision(),
            "model": self.model.name,
            "model_sha256": self._sha256,
            "params": {
                "program": "whisper-cli",
                "strategy": "greedy",
                "best_of": 5,
                "beam_size": 1,
                "temperature": 0.0,
                "temperature_inc": 0.2,
                "entropy_thold": 2.4,
                "logprob_thold": -1.0,
                "no_speech_thold": 0.6,
                "no_context": True,
                "n_max_text_ctx": 16384 if self.previous_text else 0,
                "suppress_blank": True,
                "suppress_nst": False,
                "translate": False,
                "threads": self.threads,
                "use_gpu": False,
                "flash_attn": not tokens,
                "token_timestamps": tokens,
                "dtw": self.model_id if tokens else None,
                "cli_flags": ["-l", "<language>", "-t", str(self.threads), "-bs", "1", "-bo", "5", "-ng", "-np", "-oj"]
                + self._extra_flags(tokens),
                "audio_decoder": "decode16k: miniaudio (whisper.cpp examples/miniaudio.h) at the file's rate, "
                                 "channel mean, area-average resampling to 16 kHz as DistillPod's PcmWaveWriter",
            },
        }


# --- faster-whisper on the GPU ------------------------------------------------------------------

# The decoding settings, passed explicitly so that what is recorded is what was used. They are
# faster-whisper 1.2's defaults for WhisperModel.transcribe.
FASTER_OPTIONS = {
    "beam_size": 5,
    "best_of": 5,
    "patience": 1.0,
    "length_penalty": 1.0,
    "repetition_penalty": 1.0,
    "no_repeat_ngram_size": 0,
    "temperature": [0.0, 0.2, 0.4, 0.6, 0.8, 1.0],
    "compression_ratio_threshold": 2.4,
    "log_prob_threshold": -1.0,
    "no_speech_threshold": 0.6,
    "condition_on_previous_text": True,
    "prompt_reset_on_temperature": 0.5,
    "initial_prompt": None,
    "suppress_blank": True,
    "suppress_tokens": [-1],
    "without_timestamps": False,
    "word_timestamps": False,
    "vad_filter": False,
}


def load_cuda_libraries() -> list[str]:
    """Load the CUDA 12 and cuDNN 9 libraries of the nvidia-* wheels, so that CTranslate2 finds
    them without a system CUDA toolkit or LD_LIBRARY_PATH. Returns the libraries loaded."""
    import ctypes
    import importlib

    found = []
    for package in ("nvidia.cublas", "nvidia.cudnn", "nvidia.cuda_nvrtc"):
        try:
            module = importlib.import_module(package)
        except ImportError:
            continue
        for root in module.__path__:
            found += sorted(str(p) for p in (Path(root) / "lib").glob("lib*.so*"))
    loaded, pending = [], found
    while pending:  # in whatever order their dependencies allow
        failed = []
        for path in pending:
            try:
                ctypes.CDLL(path, mode=ctypes.RTLD_GLOBAL)
                loaded.append(path)
            except OSError:
                failed.append(path)
        if len(failed) == len(pending):
            break
        pending = failed
    return loaded


def faster_segments(segments) -> list[dict]:
    """faster-whisper segments (times in seconds) -> segments in clip time (ms)."""
    return [{"start_ms": int(round(s.start * 1000)), "end_ms": int(round(s.end * 1000)), "text": s.text}
            for s in segments]


def nvidia_smi_memory() -> int | None:
    """MiB in use on GPU 0, or None when nvidia-smi cannot say."""
    try:
        out = subprocess.run(["nvidia-smi", "--query-gpu=memory.used", "--format=csv,noheader,nounits", "-i", "0"],
                             capture_output=True, text=True, timeout=10)
        return int(out.stdout.strip().splitlines()[0]) if out.returncode == 0 else None
    except (OSError, ValueError, IndexError, subprocess.TimeoutExpired):
        return None


class GpuMemory:
    """The peak GPU memory in use while recognising, above what was in use before the model was
    loaded. nvidia-smi reports the whole device (per-process figures are not available under WSL),
    so anything else using the GPU at the same time is counted too."""

    def __init__(self, read: Callable[[], int | None] = nvidia_smi_memory, every_s: float = 0.25):
        self.read = read
        self.every_s = every_s
        self.baseline = read()
        self.peak = self.baseline
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None

    def sample(self) -> None:
        value = self.read()
        if value is not None and (self.peak is None or value > self.peak):
            self.peak = value

    def start(self) -> None:
        self._stop.clear()

        def loop():
            while not self._stop.wait(self.every_s):
                self.sample()

        self._thread = threading.Thread(target=loop, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        if self._thread:
            self._thread.join()
            self._thread = None
        self.sample()

    def used_mib(self) -> int | None:
        if self.baseline is None or self.peak is None:
            return None
        return self.peak - self.baseline


class FasterWhisper:
    """faster-whisper (CTranslate2) on an NVIDIA GPU. The model is loaded when the engine is made,
    so that loading is not counted in the first file's time; run_info() reports it."""

    def __init__(self, model, model_id: str, repo: str, model_dir: Path | None, device: str = "cuda",
                 compute_type: str = "float16", memory: GpuMemory | None = None, load_ms: int | None = None,
                 options: dict | None = None):
        self.model = model
        self.model_id = model_id
        self.repo = repo
        self.model_dir = Path(model_dir) if model_dir else None
        self.device = device
        self.compute_type = compute_type
        self.memory = memory
        self.load_ms = load_ms
        self.options = dict(FASTER_OPTIONS if options is None else options)
        self._sha256: str | None = None

    @classmethod
    def for_model(cls, model_id: str, log: Callable[[str], None] = lambda s: None,
                  options: dict | None = None) -> "FasterWhisper":
        try:
            load_cuda_libraries()
            from faster_whisper import WhisperModel
            from faster_whisper.utils import _MODELS, download_model
        except ImportError as error:
            raise RecognitionError(f"faster-whisper is not installed ({error}); "
                                   "run: uv pip install -e '.[transcribe]'") from None
        cache = paths.models_dir() / "faster-whisper"
        repo = _MODELS.get(model_id, model_id)
        log(f"model {model_id}: {repo}, cached in {cache}")
        model_dir = Path(download_model(model_id, cache_dir=str(cache)))
        memory = GpuMemory()
        started = time.monotonic()
        model = WhisperModel(str(model_dir), device="cuda", compute_type="float16")
        load_ms = int((time.monotonic() - started) * 1000)
        return cls(model, model_id, repo, model_dir, memory=memory, load_ms=load_ms, options=options)

    def transcribe(self, pcm: bytes, language: str, tokens: bool) -> list[dict]:
        if tokens:
            raise RecognitionError("token times are not offered for the faster-whisper configurations")
        if self.memory:
            self.memory.start()
        try:
            segments, _info = self.model.transcribe(audio.pcm_to_float32(pcm), language=language,
                                                    task="transcribe", **self.options)
            return faster_segments(list(segments))
        finally:
            if self.memory:
                self.memory.stop()

    def run_info(self) -> dict:
        return {"gpu_memory_mib": self.memory.used_mib() if self.memory else None,
                "gpu_memory_baseline_mib": self.memory.baseline if self.memory else None,
                "model_load_ms": self.load_ms}

    def describe(self, tokens: bool = False) -> dict:
        import importlib.metadata as metadata

        def version(name):
            try:
                return metadata.version(name)
            except metadata.PackageNotFoundError:
                return None

        if self._sha256 is None and self.model_dir and (self.model_dir / "model.bin").exists():
            self._sha256 = sha256_file(self.model_dir / "model.bin")
        return {
            "name": FASTER,
            "revision": f"faster-whisper {version('faster-whisper')}, ctranslate2 {version('ctranslate2')}",
            "model": self.repo,
            "model_sha256": self._sha256,
            "params": {
                "program": "faster_whisper.WhisperModel.transcribe",
                "model_id": self.model_id,
                "model_revision": self.model_dir.name if self.model_dir else None,
                "device": self.device,
                "compute_type": self.compute_type,
                "task": "transcribe",
                **self.options,
                "audio_decoder": "decode16k, as for the whisper.cpp configurations; samples / 32768 as float32",
            },
        }


# --- the command --------------------------------------------------------------------------------

def _now() -> str:
    return dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _sha1(path: Path) -> str:
    h = hashlib.sha1()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def _cpu_seconds() -> float:
    """Processor time used so far by this process and the programs it has waited for."""
    own = resource.getrusage(resource.RUSAGE_SELF)
    children = resource.getrusage(resource.RUSAGE_CHILDREN)
    return own.ru_utime + own.ru_stime + children.ru_utime + children.ru_stime


def recognise_recording(librivox_id: int, config_name: str, engine=None, decode=audio.decode,
                        only: list[str] | None = None, log: Callable[[str], None] = lambda s: None) -> list[Path]:
    if config_name not in CONFIGS:
        raise RecognitionError(f"unknown configuration {config_name}; known: {sorted(CONFIGS)}")
    config = CONFIGS[config_name]
    rec_dir = paths.recording_dir(librivox_id)
    record = json.loads((rec_dir / "recording.json").read_text(encoding="utf-8"))
    language = language_code(record["language"])
    files = record["files"]
    if only:
        files = [f for f in files if str(f["index"]) in only or f["name"] in only]
        if not files:
            raise RecognitionError(f"no audio file matches {only}")
    if engine is None:
        if config.engine == FASTER:
            engine = FasterWhisper.for_model(
                config.model, log=log, options=dict(FASTER_OPTIONS, condition_on_previous_text=config.previous_text))
        else:
            engine = WhisperCli.for_model(config.model, log=log, previous_text=config.previous_text)
    elif getattr(engine, "previous_text", config.previous_text) != config.previous_text:
        raise RecognitionError(f"the engine given {'uses' if engine.previous_text else 'does not use'} the previous "
                               f"text as prompt, configuration {config_name} {'does' if config.previous_text else 'does not'}")
    written = []
    for f in files:
        path = rec_dir / "audio" / f["name"]
        sha1 = _sha1(path)
        if sha1 != f["sha1"]:
            raise RecognitionError(f"{f['name']}: sha1 is {sha1}, recording.json says {f['sha1']}")
        decoded = decode(path)
        duration = decoded.duration_ms
        if f.get("duration_ms") not in (None, duration):
            log(f"warning: {f['name']} decodes to {duration} ms, recording.json says {f['duration_ms']} ms")
        log(f"{f['name']}: {duration / 1000:.1f} s, {config_name}")
        started = time.monotonic()
        cpu_started = _cpu_seconds()
        run = run_phone if config.mode == "phone" else run_whole
        segments = run(engine, decoded.pcm, duration, language, config.tokens, log=log)
        elapsed_ms = int((time.monotonic() - started) * 1000)
        cpu_ms = int((_cpu_seconds() - cpu_started) * 1000)
        described = engine.describe(config.tokens)
        params = dict(described.get("params", {}))
        params["token_times"] = TOKEN_TIMES.replace("<model>", config.model) if config.tokens else None
        doc = {
            "format": 1,
            "config": config_name,
            "created_at": _now(),
            "audio": {"name": f["name"], "sha1": sha1, "duration_ms": duration},
            "engine": {
                "name": described["name"],
                "revision": described["revision"],
                "model": described["model"],
                "model_sha256": described["model_sha256"],
                "language": language,
                "mode": config.mode,
                "window_ms": CHUNK_MS if config.mode == "phone" else None,
                "lead_in_ms": LEAD_IN_MS if config.mode == "phone" else None,
                "params": params,
            },
            "run": {"elapsed_ms": elapsed_ms, "cpu_ms": cpu_ms, "cpu_count": os.cpu_count(),
                    "seconds_per_audio_hour": round(elapsed_ms / 1000 / (duration / 3_600_000), 1) if duration else None,
                    **(engine.run_info() if hasattr(engine, "run_info") else {})},
            "segments": segments,
        }
        out = rec_dir / "recognition" / f"{Path(f['name']).stem}.{config_name}.json"
        out.parent.mkdir(parents=True, exist_ok=True)
        tmp = out.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(doc, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
        os.replace(tmp, out)
        log(f"  wrote {out} ({len(segments)} segments, {elapsed_ms / 1000:.1f} s)")
        written.append(out)
    return written


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.recognise", description=__doc__.splitlines()[0])
    parser.add_argument("librivox_id", type=int)
    parser.add_argument("--config", required=True, choices=sorted(CONFIGS))
    parser.add_argument("--file", action="append", help="only this audio file (index from 0, or name); repeatable")
    args = parser.parse_args(argv)
    log = lambda s: print(s, file=sys.stderr, flush=True)
    try:
        for path in recognise_recording(args.librivox_id, args.config, only=args.file, log=log):
            print(path)
    except (RecognitionError, fetch.FetchError, audio.AudioError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
