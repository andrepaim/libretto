"""Method C: sentence starts from aligning the known text to the audio (proposal, section 7).

The recognition pass (``match``, method A or B) still does everything it did: it locates each
audio file in the text, decides which sentences were read, and finds the notices. Method C only
refines the times. For every stretch of text the recognition pass placed, it:

1. cuts the stretch into pieces between *sure points*: ``sure_words`` text words matched
   exactly, in a row, by consecutive recognised words. A piece runs from one sure point to the
   end of the next. Each is aligned with the piece before it as context, so the words whose
   times are kept are never at the start of the audio given, and the next sure point after them.
   The audio runs from a little before the first word to a little after the last, as far as the
   recogniser's times allow (``word_bounds``), and is widened when the text ends up against one
   of its edges (``align_widening``). No piece is handed text that the recognition pass did not
   find read, a 38-minute file is never one alignment, and an error stays in its piece;
2. aligns each piece with a CTC acoustic model (``ctc``): stars at the edges absorb the extra
   audio around the text, and a star between words absorbs speech that is not in it;
3. checks the sentences: the recognition pass can place a sentence the reader skipped, and a
   forced aligner would squeeze it in. When a sentence scores very low, the candidate whose
   removal raises the log-probability of the whole path the most, by enough per token, is taken
   out and the piece aligned again (``refine_region``);
4. gives each sentence the time of its first word and a confidence from the aligner's own
   scores (``sentence_score``, ``sentence_conf``): for each model token, how far its best frame
   falls below what the model heard best there. The right text scores close to 0, wrong text
   far below it.

A sentence the recognition pass placed but no piece could align keeps its recognition time, its
confidence multiplied by ``fallback_factor``, and is marked ``"aligned": false``.

Other languages: the model is English only (letters A to Z and the apostrophe, trained on
LibriSpeech, which is LibriVox audio). Another language needs a CTC model for it, or a
multilingual one such as MMS with text romanised to its alphabet, a ``spoken_form`` for its
numbers and abbreviations, and the confidence thresholds checked again on that model.

The acoustic model is pinned in ``MODEL``: facebook/wav2vec2-base-960h at one revision, its
files checked against their SHA-256 before use. It needs the optional ``align`` dependencies
(torch, transformers, numpy); everything else in this module, and the trellis, is plain Python.

    python -m libretto_tools.forced fetch      download the pinned model into data/models/
"""
from __future__ import annotations

import argparse
import math
import re
import sys
import unicodedata
from bisect import bisect_right
from dataclasses import asdict, dataclass, field, replace
from pathlib import Path

from . import ctc, paths
from .align import EXACT
from .text16 import slice16

# --- the pinned model -------------------------------------------------------------------------

MODEL = {
    "name": "wav2vec2-base-960h",
    "repo": "facebook/wav2vec2-base-960h",
    "revision": "22aad52d435eb6dbaf354bdad9b0da84ce7d6156",
    "language": "en",
    "frame_ms": 20,
    "files": {
        "model.safetensors": {"size": 377_607_901, "sha256": "8aa76ab2243c81747a1f832954586bc566090c83a0ac167df6f31f0fa917d74a"},
        "config.json": {"sha256": "d3ec255c063d9f95057b553b19c20135b259875834a4fe9deb218a6be25b4cf3"},
        "preprocessor_config.json": {"sha256": "b225d617c025463b9e157e06afea8b90dc7078fc70b013c533328423e0486b4a"},
        "vocab.json": {"sha256": "19727f8944fe6459fc3f240ae2c198395b740f6a029bd23e06656266b83bcf64"},
    },
}
MODEL_URL = "https://huggingface.co/{repo}/resolve/{revision}/{file}"


class ForcedError(Exception):
    pass


def model_dir(model: dict = MODEL) -> Path:
    return paths.models_dir() / model["name"] / model["revision"]


def fetch_model(model: dict = MODEL, http=None, log=lambda s: None) -> Path:
    from .fetch import Http, download

    http = http or Http()
    dest = model_dir(model)
    for name, expected in model["files"].items():
        fields = tuple(k for k in ("size", "sha256") if k in expected)
        download(http, MODEL_URL.format(repo=model["repo"], revision=model["revision"], file=name),
                 dest / name, expected, fields=fields, log=log)
    return dest


def check_model(model: dict = MODEL) -> Path:
    """The model's directory, after checking every file against its pinned checksum."""
    from .fetch import file_digests

    dest = model_dir(model)
    for name, expected in model["files"].items():
        path = dest / name
        if not path.exists():
            raise ForcedError(f"{path} is missing; run python -m libretto_tools.forced fetch")
        if file_digests(path)["sha256"] != expected["sha256"]:
            raise ForcedError(f"{path} does not have the pinned checksum {expected['sha256']}")
    return dest


def dependencies_available() -> bool:
    """Whether the optional ``align`` dependencies are installed."""
    try:
        import numpy, safetensors, torch, transformers  # noqa: F401
    except ImportError:
        return False
    return True


def model_available(model: dict = MODEL) -> bool:
    return dependencies_available() and all((model_dir(model) / name).exists() for name in model["files"])


class Emitter:
    """Frame log-probabilities of a whole audio file, computed window by window."""

    def __init__(self, model: dict = MODEL, device: str | None = None, window_s: float = 30.0,
                 context_s: float = 2.0, batch: int = 8):
        import json

        import torch
        from transformers import Wav2Vec2ForCTC

        directory = check_model(model)
        self.model_info = model
        self.device = device or ("cuda" if torch.cuda.is_available() else "cpu")
        self.net = Wav2Vec2ForCTC.from_pretrained(str(directory), use_safetensors=True).to(self.device).eval()
        self.vocab: dict[str, int] = json.loads((directory / "vocab.json").read_text(encoding="utf-8"))
        self.blank = self.vocab["<pad>"]
        self.delimiter = self.vocab["|"]
        self.frame_ms = model["frame_ms"]
        self.stride = 16 * self.frame_ms  # samples per frame at 16 kHz
        self.window = int(window_s * 1000 / self.frame_ms) * self.stride
        self.context = int(context_s * 1000 / self.frame_ms) * self.stride
        self.batch = batch

    def identity(self) -> dict:
        import torch
        import transformers

        m = self.model_info
        return {"name": m["name"], "repo": m["repo"], "revision": m["revision"],
                "model_sha256": m["files"]["model.safetensors"]["sha256"],
                "files_sha256": {k: v["sha256"] for k, v in m["files"].items()},
                "language": m["language"], "frame_ms": self.frame_ms,
                "window_ms": self.window // 16, "context_ms": self.context // 16,
                "device": self.device, "torch": torch.__version__, "transformers": transformers.__version__,
                "precision": "float32"}

    def emissions(self, pcm: bytes):
        """(frames x tokens) log-softmax as a float32 numpy array; frame f starts at f * frame_ms."""
        import numpy as np
        import torch

        x = np.frombuffer(pcm, dtype="<i2").astype(np.float32) / 32768.0
        n_frames = len(x) // self.stride
        out = np.zeros((n_frames, len(self.vocab)), dtype=np.float32)
        out[:, :] = -30.0
        out[:, self.blank] = 0.0
        jobs = []
        for c0 in range(0, n_frames * self.stride, self.window):
            c1 = min(c0 + self.window, n_frames * self.stride)
            a, b = max(0, c0 - self.context), min(len(x), c1 + self.context)
            jobs.append((c0, c1, a, b))
        for q in range(0, len(jobs), self.batch):
            group = jobs[q : q + self.batch]
            longest = max(b - a for _, _, a, b in group)
            pieces = []
            for _, _, a, b in group:
                piece = x[a:b]
                piece = (piece - piece.mean()) / math.sqrt(float(piece.var()) + 1e-7)
                pieces.append(np.pad(piece, (0, longest - len(piece))))
            with torch.inference_mode():
                batch = torch.from_numpy(np.stack(pieces)).to(self.device)
                logits = self.net(batch).logits.float()
                logp = torch.log_softmax(logits, dim=-1).cpu().numpy()
            for (c0, c1, a, b), rows in zip(group, logp):
                first = (c0 - a) // self.stride
                count = (c1 - c0) // self.stride
                take = rows[first : first + count]
                out[c0 // self.stride : c0 // self.stride + len(take)] = take
        return out


# --- the text the model should hear -----------------------------------------------------------

_ONES = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split()
_TENS = "_ _ twenty thirty forty fifty sixty seventy eighty ninety".split()
ABBREVIATIONS = {"mr": "mister", "mrs": "missus", "dr": "doctor", "st": "saint", "messrs": "messieurs",
                 "no": None, "vs": "versus", "etc": "et cetera"}
_ROMAN = re.compile(r"^(?=[ivxlcdm]+$)m{0,3}(cm|cd|d?c{0,3})(xc|xl|l?x{0,3})(ix|iv|v?i{0,3})$")
_SPECIAL = {"æ": "ae", "œ": "oe", "ß": "ss", "ø": "o", "đ": "d", "ł": "l", "þ": "th", "ð": "d"}


def number_words(n: int) -> str:
    """English words for a whole number, as a reader would say it (years as two pairs)."""
    if n < 20:
        return _ONES[n]
    if n < 100:
        return _TENS[n // 10] + ("" if n % 10 == 0 else " " + _ONES[n % 10])
    if 1100 <= n < 2000 and n % 100 != 0:
        return number_words(n // 100) + " " + number_words(n % 100)
    if n < 1000:
        rest = n % 100
        return _ONES[n // 100] + " hundred" + ("" if rest == 0 else " and " + number_words(rest))
    if n < 1_000_000:
        rest = n % 1000
        return number_words(n // 1000) + " thousand" + ("" if rest == 0 else " " + number_words(rest))
    return " ".join(_ONES[int(d)] for d in str(n))


def roman_value(word: str) -> int | None:
    word = word.lower()
    if not word or not _ROMAN.match(word):
        return None
    values = {"i": 1, "v": 5, "x": 10, "l": 50, "c": 100, "d": 500, "m": 1000}
    total = 0
    for a, b in zip(word, word[1:] + " "):
        v = values[a]
        total += -v if b != " " and values[b] > v else v
    return total


def spoken_form(raw: str, heading: bool = False) -> str:
    """What the model should hear for one word of the edition, in its letters: lower case letters
    and apostrophes, with spaces where one written word is said as several. Empty when the word
    cannot be spelled in letters."""
    word = unicodedata.normalize("NFKC", raw).replace("’", "'").replace("‘", "'").replace("ʼ", "'")
    lower = word.lower()
    if lower.isdigit():
        return number_words(int(lower)) if len(lower) <= 6 else " ".join(_ONES[int(d)] for d in lower)
    if heading and word.isupper() and (value := roman_value(word)) is not None:
        return number_words(value)
    if lower in ABBREVIATIONS and ABBREVIATIONS[lower]:
        return ABBREVIATIONS[lower]
    out = []
    for ch in lower:
        if ch in _SPECIAL:
            out.append(_SPECIAL[ch])
            continue
        for c in unicodedata.normalize("NFKD", ch):
            if "a" <= c <= "z" or c == "'":
                out.append(c)
            elif c.isdigit():
                out.append(" " + number_words(int(c)) + " ")
    return " ".join("".join(out).split()).strip("'")


class SpokenText:
    """The spoken form of every word of an edition, and its model tokens."""

    def __init__(self, edition: dict):
        text = edition["text"]
        heading_blocks = {i for i, b in enumerate(edition["blocks"]) if b["kind"] == "heading"}
        sentence_block = [s["block"] for s in edition["sentences"]]
        self.word_sentence = [w["sentence"] for w in edition["words"]]
        self.forms = [spoken_form(slice16(text, w["start"], w["end"]), sentence_block[w["sentence"]] in heading_blocks)
                      for w in edition["words"]]

    def tokens(self, t: int, vocab: dict[str, int]) -> list[int]:
        form = self.forms[t]
        if not form:
            return [ctc.STAR]
        out = []
        for ch in form.upper():
            if ch == " ":
                out.append(vocab["|"])
            elif ch in vocab:
                out.append(vocab[ch])
        return out or [ctc.STAR]


# --- stretches between sure points ------------------------------------------------------------


@dataclass(frozen=True)
class ForcedParams:
    sure_words: int = 3            # a sure point: this many text words matched exactly in a row
    min_words: int = 15            # sure points chosen at least this many text words apart ...
    target_words: int = 45         # ... aiming at this many
    max_stretch_ms: int = 180_000  # a longer stretch of audio is not aligned
    pad_ms: int = 1500             # audio given beyond the recogniser's bounds of the outer words
    token_slack_ms: int = 1000     # bounds of a word timed by its tokens (method B) ...
    segment_slack_ms: int = 500    # ... or by its segment (method A)
    word_ms: int = 600             # allowance per text word beyond the last paired word
    context_pieces: int = 1        # pieces aligned before the kept one, as context
    edge_star: float = 0.0         # per-frame cost of audio outside the text, at the edges ...
    inner_star: float | None = 1.0 # ... and between words (None: no star between words)
    wildcard: float = 1.0          # per-frame cost of a word the model cannot spell
    conf_scale: float = 1.0        # conf = exp(score / conf_scale), score a mean token score (sentence_score)
    first_words: int = 3           # the sentence's opening words weigh on its confidence
    drop_conf: float = 0.3         # a sentence of lower confidence, with no sure point, raises the alarm: ...
    suspect_conf: float = 0.6      # ... of the sentences below this, with no sure point, ...
    drop_gain: float = 10.0        # ... the one whose removal raises the path's log-probability most, by more
    drop_gain_per_token: float = 5.0  # than this and than this per model token, was not read and is taken out ...
    drop_rounds: int = 4           # ... at most this many times per stretch
    read_words: int = 2            # before that, a run of the sentence's words kept from its start or end, ...
    read_tokens: int = 6           # ... at least this many words and model tokens long, ...
    read_conf: float = 0.6         # ... that scores at least this ...
    read_gain_per_token: float = 1.0  # ... and fits the audio better than leaving it out, by this per token,
                                   # was read: the sentence stays, timed from those words
    read_apart: bool = True        # a sentence taken out is looked for alone in the audio between its neighbours,
    apart_search_ms: int = 45_000  # ... or this far beyond the one neighbour it has
    edge_guard_ms: int = 300       # a stretch aligned this close to an edge of its audio ...
    widen_ms: int = 3000           # ... is given this much more audio there, ...
    widen_rounds: int = 2          # ... at most this many times
    fallback_factor: float = 0.5   # confidence of a sentence kept at its recognition time


@dataclass
class Stretch:
    first: int        # first text word aligned
    last: int         # last text word aligned (inclusive)
    keep_first: int   # text words whose times come from this stretch
    keep_last: int
    start_ms: int     # the audio given to the aligner
    end_ms: int


def sure_runs(pairs: dict[int, tuple[int, int]], lo: int, hi: int, min_len: int) -> list[tuple[int, int]]:
    """Maximal runs (first, last) of text words in [lo, hi] each matched exactly, by recognised
    words that follow one another, at least ``min_len`` long."""
    out = []
    t = lo
    while t <= hi:
        if t in pairs and pairs[t][1] == EXACT:
            u = t
            while u + 1 <= hi and (u + 1) in pairs and pairs[u + 1][1] == EXACT and pairs[u + 1][0] == pairs[u][0] + 1:
                u += 1
            if u - t + 1 >= min_len:
                out.append((t, u))
            t = u + 1
        else:
            t += 1
    return out


def choose_cuts(runs: list[tuple[int, int]], lo: int, hi: int, params: ForcedParams) -> list[tuple[int, int]]:
    """The sure points to cut [lo, hi] at, each (first, last) of ``sure_words`` words inside a
    sure run: as far apart as ``target_words`` where possible, never closer than ``min_words``,
    and never the very first or last words."""
    k = params.sure_words
    points = [(t, t + k - 1) for a, b in runs for t in range(a, b - k + 2)
              if t >= lo + params.min_words and t + k - 1 < hi]
    starts = [p[0] for p in points]
    cuts: list[tuple[int, int]] = []
    last = lo
    while True:
        # the furthest sure point within the target, else the nearest beyond it
        q = bisect_right(starts, last + params.target_words) - 1
        if q >= 0 and starts[q] >= last + params.min_words:
            pick = points[q]
        else:
            q = bisect_right(starts, last + params.target_words)
            if q >= len(points):
                break
            pick = points[q]
        cuts.append(pick)
        last = pick[0]
    return cuts


def cut_stretches(lo: int, hi: int, pairs: dict[int, tuple[int, int]], bounds, duration_ms: int,
                  params: ForcedParams) -> list[Stretch]:
    """Pieces of text [lo, hi] (all read, by the recognition pass) with the audio to align each
    against. ``bounds(t)`` gives (earliest, latest) ms at which paired text word t can be heard."""
    paired = [t for t in sorted(pairs) if lo <= t <= hi]
    if not paired:
        return []
    cuts = choose_cuts(sure_runs(pairs, lo, hi, params.sure_words), lo, hi, params)
    starts = [lo] + [c[0] for c in cuts]
    ends = [c[1] for c in cuts] + [hi]
    out = []
    for x, last in enumerate(ends):
        keep_first = starts[x]
        keep_last = starts[x + 1] - 1 if x + 1 < len(starts) else hi
        # the pieces before give context: the kept words are never at the start of the audio
        first = starts[max(0, x - params.context_pieces)]
        # the audio: from the earliest moment the first word can be heard to the latest for the last
        if first in pairs:
            a = bounds(first)[0]
        else:
            t = next(t for t in paired if t >= first)
            a = bounds(t)[0] - (t - first) * params.word_ms
        if last in pairs:
            b = bounds(last)[1]
        else:
            t = next(t for t in reversed(paired) if t <= last)
            b = bounds(t)[1] + (last - t) * params.word_ms
        a = max(0, a - params.pad_ms)
        b = min(duration_ms, b + params.pad_ms)
        out.append(Stretch(first, last, keep_first, keep_last, int(a), int(max(a + 1, b))))
    return out


# --- aligning a stretch -----------------------------------------------------------------------


@dataclass
class WordTime:
    start_ms: int
    end_ms: int
    score: float    # mean over the word's tokens of ctc.token_scores (0 is the best possible)
    tokens: int


@dataclass
class StretchResult:
    stretch: Stretch
    words: dict[int, WordTime] = field(default_factory=dict)  # text word -> time
    score: float = 0.0          # mean deficit over all frames of the stretch's words
    path_score: float = -math.inf  # log-probability of the whole path
    star_frames: int = 0        # frames between words given to the inner star
    ok: bool = True
    why: str = ""


def align_stretch(stretch: Stretch, ids: list[int], emissions, spoken: SpokenText, vocab: dict[str, int],
                  blank: int, delimiter: int, frame_ms: int, params: ForcedParams) -> StretchResult:
    """Align text words ``ids`` (in order, all within the stretch) against the stretch's frames
    of ``emissions`` (a numpy array or a list of rows for the whole file)."""
    f0 = stretch.start_ms // frame_ms
    f1 = min(len(emissions), -(-stretch.end_ms // frame_ms))
    rows = emissions[f0:f1]
    result = StretchResult(stretch)
    if stretch.end_ms - stretch.start_ms > params.max_stretch_ms:
        result.ok, result.why = False, "stretch too long"
        return result
    if not ids:
        result.ok, result.why = False, "no text"
        return result
    words = [spoken.tokens(t, vocab) for t in ids]
    graph = ctc.build_graph(words, blank, delimiter, edge_star=params.edge_star, inner_star=params.inner_star,
                            wildcard=params.wildcard)
    path = ctc.viterbi(rows, graph)
    if path is None:
        result.ok, result.why = False, "too little audio for the text"
        return result
    scores = ctc.token_scores(rows, path, graph)
    total, count = 0.0, 0
    for w, span in enumerate(ctc.word_spans(path, graph)):
        if span is None or not scores[w]:
            continue
        a, b = span
        total += sum(scores[w])
        count += len(scores[w])
        result.words[ids[w]] = WordTime((f0 + a) * frame_ms, (f0 + b) * frame_ms,
                                        sum(scores[w]) / len(scores[w]), len(scores[w]))
    inner = {s for s in range(graph.size) if graph.emit[s] == ctc.STAR and graph.word[s] < 0}
    edges = {s for s in inner if s in (0, graph.size - 1)}
    result.star_frames = sum(1 for s in path.states if s in inner and s not in edges)
    result.score = total / count if count else -math.inf
    result.path_score = path.score
    return result


def align_widening(stretch: Stretch, ids: list[int], emissions, spoken: SpokenText, vocab, blank, delimiter,
                   frame_ms: int, duration_ms: int, params: ForcedParams) -> tuple[Stretch, StretchResult]:
    """``align_stretch``, then, while the text sits against an edge of its audio that is not the
    edge of the file, the same with ``widen_ms`` more audio on that side: the recogniser's times
    were too tight, and the words at that edge were squeezed."""
    result = align_stretch(stretch, ids, emissions, spoken, vocab, blank, delimiter, frame_ms, params)
    for _ in range(params.widen_rounds):
        if not result.ok or not result.words:
            break
        first = min(w.start_ms for w in result.words.values())
        last = max(w.end_ms for w in result.words.values())
        start, end = stretch.start_ms, stretch.end_ms
        if start > 0 and first - start < params.edge_guard_ms:
            start = max(0, start - params.widen_ms)
        if end < duration_ms and end - last < params.edge_guard_ms:
            end = min(duration_ms, end + params.widen_ms)
        if (start, end) == (stretch.start_ms, stretch.end_ms):
            break
        stretch = replace(stretch, start_ms=start, end_ms=end)
        result = align_stretch(stretch, ids, emissions, spoken, vocab, blank, delimiter, frame_ms, params)
    return stretch, result


def sentence_score(words: list[WordTime], params: ForcedParams) -> float:
    """A sentence's score: the worse of the mean token score over all its words and over its
    first few (whose placement is its start)."""
    def mean(ws):
        tokens = sum(w.tokens for w in ws)
        return sum(w.score * w.tokens for w in ws) / tokens if tokens else -math.inf
    return min(mean(words), mean(words[: params.first_words]))


def sentence_conf(score: float, params: ForcedParams) -> float:
    if score == -math.inf:
        return 0.0
    return round(max(0.0, min(1.0, math.exp(score / params.conf_scale))), 3)


def word_bounds(heard, segments: list[dict], params: ForcedParams):
    """(earliest, latest) ms at which a recognised word can have been said: around its token
    times for method B, its segment for method A."""
    def bounds(h):
        if h.from_tokens:
            return h.start_ms - params.token_slack_ms, h.end_ms + params.token_slack_ms
        segment = segments[h.segment] if 0 <= h.segment < len(segments) else None
        if segment is None:
            return h.start_ms - params.segment_slack_ms, h.end_ms + params.segment_slack_ms
        return int(segment["start_ms"]) - params.segment_slack_ms, int(segment["end_ms"]) + params.segment_slack_ms
    return bounds


# --- one audio file ---------------------------------------------------------------------------


@dataclass
class Refined:
    sid: int
    start: int
    end: int
    conf: float
    aligned: bool
    read_words: tuple[int, int] | None = None  # a sentence read only in part: the text words read


def heard_letters(emissions, start_ms: int, end_ms: int, vocab: dict[str, int], blank: int, delimiter: int,
                  frame_ms: int) -> str:
    """What the model heard best in the frames from ``start_ms`` to ``end_ms``: the greedy CTC
    reading (repeats merged, blanks left out), the delimiter as a space."""
    names = {i: c for c, i in vocab.items()}
    out, last = [], None
    for row in emissions[max(0, start_ms // frame_ms): max(0, end_ms // frame_ms)]:
        row = list(row)
        token = max(range(len(row)), key=row.__getitem__)
        if token != last and token != blank:
            out.append(" " if token == delimiter else names.get(token, "?"))
        last = token
    return " ".join("".join(out).split())


def refine_region(placed, pairs, book_idx, heard, segments, edition, spoken: SpokenText, emissions,
                  vocab, blank, delimiter, frame_ms, duration_ms, params: ForcedParams, notes: list | None = None):
    """New times for one region's placed sentences (``match.Placed``), the stretch results, and
    the sentences the aligner showed were not read.

    Sentences are grouped into runs of consecutive identifiers: text between two runs was not
    found read, and is never handed to the aligner. The recognition pass can still place a
    sentence the reader skipped (it interpolates over short gaps), and a forced aligner would
    squeeze it into the audio and pull its neighbours with it. So when a sentence of a stretch's
    kept part, holding no sure point, has a confidence below ``drop_conf``, each such sentence
    below ``suspect_conf`` is tried out of the text; the one whose removal raises the path's
    log-probability most, by more than ``drop_gain`` and ``drop_gain_per_token`` per token, is
    taken out and the stretch aligned again, at most ``drop_rounds`` times.

    A reader can also say only part of a sentence ("is poison, is ruin" for "The communal holding
    of land is poison, is ruin"). So for each doubtful sentence below ``drop_conf``, every run of
    its words that keeps its first or its last word and leaves the rest out is tried as well. A
    run counts as read when it is at least ``read_words`` words and ``read_tokens`` model tokens
    long, scores ``read_conf``, fits the audio better than leaving the whole sentence out by
    ``read_gain_per_token`` per token of the run, and leaving out the rest gains what the drop
    rule asks for the tokens left out. Of all the candidates (whole sentences out, runs kept) the
    one that raises the path's log-probability most is taken. A sentence kept in part stays,
    timed from the first word of its run; only the rest of its words is out.

    A sentence taken out is then looked for alone (when ``read_apart``), in the audio left between
    its neighbours' words, with free edges: when at least ``read_tokens`` long it scores
    ``read_conf`` there, it was read apart from them (a heading said before the LibriVox notice)
    and stays where it was found.

    ``notes``, when given, receives one entry for each sentence taken out (``"dropped"``), kept
    in part (``"partly_read"``) or found apart (``"read_apart"``, with ``apart_conf`` and the
    audio searched, ``apart_ms``): its confidence before, the gain, the tokens, the threshold, and
    for a dropped one the audio left between its neighbours (``gap_ms``) with what the model
    heard best there (``heard``)."""
    sentences = edition["sentences"]
    ws = spoken.word_sentence
    sids = sorted(p.sid for p in placed)
    by_sid = {p.sid: p for p in placed}
    groups: list[list[int]] = []
    for sid in sids:
        if groups and sid == groups[-1][-1] + 1:
            groups[-1].append(sid)
        else:
            groups.append([sid])
    heard_bounds = word_bounds(heard, segments, params)

    def bounds(t):
        return heard_bounds(heard[book_idx[pairs[t][0]]])

    times: dict[int, WordTime] = {}
    results: list[StretchResult] = []
    dropped: set[int] = set()
    partial: dict[int, tuple[int, int]] = {}  # sentence read in part -> (first, last) text word read
    unread_words: set[int] = set()            # the other words of those sentences
    found: dict[int, dict] = {}
    dropped_in: dict[int, tuple[int, int]] = {}  # the audio of the stretch a sentence was taken out of

    def tokens_of(a: int, b: int) -> int:
        return sum(len(spoken.tokens(t, vocab)) for t in range(a, b + 1))

    def read_part(sid: int, ids: list[int], stretch: Stretch, full: StretchResult, without: StretchResult):
        """The best run of the sentence's words, from its first or to its last, that was read and
        the rest not: (first, last, conf, gain over the whole sentence, needed, gain over none)."""
        fw, lw = sentences[sid]["first_word"], sentences[sid]["last_word"]
        whole = tokens_of(fw, lw)
        runs = [(fw, b) for b in range(fw, lw)] + [(a, lw) for a in range(fw + 1, lw + 1)]
        best = None
        for a, b in runs:
            tokens = tokens_of(a, b)
            if b - a + 1 < params.read_words or tokens < params.read_tokens:
                continue
            trial = [t for t in ids if ws[t] != sid or a <= t <= b]
            r = align_stretch(stretch, trial, emissions, spoken, vocab, blank, delimiter, frame_ms, params)
            words = [r.words.get(t) for t in range(a, b + 1)] if r.ok else [None]
            if not all(words):
                continue
            conf = sentence_conf(sentence_score(words, params), params)
            gain = r.path_score - full.path_score
            needed = max(params.drop_gain, params.drop_gain_per_token * (whole - tokens))
            over_none = r.path_score - without.path_score if without.ok else math.inf
            if conf >= params.read_conf and gain > needed and over_none >= params.read_gain_per_token * tokens \
                    and (best is None or gain > best[3]):
                best = (a, b, conf, gain, needed, over_none)
        return best

    for group in groups:
        lo, hi = sentences[group[0]]["first_word"], sentences[group[-1]]["last_word"]
        sure = {t for a, b in sure_runs(pairs, lo, hi, params.sure_words) for t in range(a, b + 1)}
        members = set(group)
        for stretch in cut_stretches(lo, hi, pairs, bounds, duration_ms, params):
            for attempt in range(params.drop_rounds + 1):
                ids = [t for t in range(stretch.first, stretch.last + 1)
                       if ws[t] not in dropped and t not in unread_words]
                stretch, result = align_widening(stretch, ids, emissions, spoken, vocab, blank, delimiter,
                                                 frame_ms, duration_ms, params)
                if not result.ok or attempt == params.drop_rounds:
                    break
                doubtful = []
                for sid in range(ws[stretch.keep_first], ws[stretch.keep_last] + 1):
                    s = sentences[sid]
                    fw, lw = s["first_word"], s["last_word"]
                    if sid not in members or sid in dropped or sid in partial or fw < stretch.keep_first \
                            or lw > stretch.last:
                        continue
                    if any(t in sure for t in range(fw, lw + 1)):
                        continue
                    words = [result.words.get(t) for t in range(fw, lw + 1)]
                    if all(words):
                        conf = sentence_conf(sentence_score(words, params), params)
                        if conf < params.suspect_conf:
                            doubtful.append((conf, sid))
                if not doubtful or min(doubtful)[0] >= params.drop_conf:
                    break
                # A sentence squeezed in pulls its neighbours' scores down too, so a low score alone
                # does not say which one was not read. The one taken out is the one whose removal
                # raises the score of the whole path the most: audio that was read fits its text far
                # better than it fits blanks, so taking out a read sentence always costs.
                # A sentence the model merely hears badly (an interjection, a laugh) gains a little
                # per token when taken out; text that was not read gains far more.
                # A reader can also leave out part of a sentence: then a run of its words, with the
                # rest taken out, fits better than the whole and better than nothing.
                best = None
                for conf, sid in sorted(doubtful):
                    s = sentences[sid]
                    tokens = tokens_of(s["first_word"], s["last_word"])
                    trial = [t for t in ids if ws[t] != sid]
                    other = align_stretch(stretch, trial, emissions, spoken, vocab, blank, delimiter, frame_ms, params)
                    gain = other.path_score - result.path_score if other.ok else -math.inf
                    needed = max(params.drop_gain, params.drop_gain_per_token * tokens)
                    note = {"sentence": sid, "conf": conf, "tokens": tokens}
                    if conf < params.drop_conf and (part := read_part(sid, ids, stretch, result, other)):
                        a, b, read_conf, part_gain, part_needed, over_none = part
                        if best is None or part_gain > best[0]:
                            best = (part_gain, sid, {"kind": "partly_read", **note, "gain": round(part_gain, 1),
                                                     "needed": round(part_needed, 1), "read_words": [a, b],
                                                     "read_conf": read_conf, "read_gain": round(over_none, 1)})
                    if gain > needed and (best is None or gain > best[0]):
                        best = (gain, sid, {"kind": "dropped", **note, "gain": round(gain, 1),
                                            "needed": round(needed, 1)})
                if best is None:
                    break
                _, sid, note = best
                found[sid] = note
                if note["kind"] == "dropped":
                    dropped.add(sid)
                    dropped_in[sid] = (stretch.start_ms, stretch.end_ms)
                else:
                    a, b = note["read_words"]
                    partial[sid] = (a, b)
                    s = sentences[sid]
                    unread_words.update(t for t in range(s["first_word"], s["last_word"] + 1) if not a <= t <= b)
            results.append(result)
            if not result.ok:
                continue
            for t, wt in result.words.items():
                if stretch.keep_first <= t <= stretch.keep_last:
                    times[t] = wt
    # A sentence taken out may have been read apart from its neighbours: a heading said before the
    # LibriVox notice, twenty seconds before the chapter's first words. Squeezed against them it
    # scores badly; aligned alone, with free edges, in the audio left between them, it is found.
    for sid in sorted(dropped) if params.read_apart else []:
        s = sentences[sid]
        fw, lw = s["first_word"], s["last_word"]
        if tokens_of(fw, lw) < params.read_tokens:
            continue
        timed = sorted(times)
        q = bisect_right(timed, lw)
        before = timed[q - 1] if q > 0 and timed[q - 1] < fw else None
        after = timed[q] if q < len(timed) else None
        # with no aligned word on one side, look as far as apart_search_ms beyond the other: a
        # heading said before the notice lies outside the audio its stretch was given
        lo, hi = dropped_in[sid]
        b = times[after].start_ms if after is not None else hi
        a = times[before].end_ms if before is not None else max(0, min(lo, b - params.apart_search_ms))
        if after is None:
            b = min(duration_ms, max(hi, a + params.apart_search_ms))
        if not 0 < b - a <= params.max_stretch_ms:
            continue
        alone = align_stretch(Stretch(fw, lw, fw, lw, a, b), list(range(fw, lw + 1)), emissions, spoken, vocab,
                              blank, delimiter, frame_ms, params)
        words = [alone.words.get(t) for t in range(fw, lw + 1)] if alone.ok else [None]
        if not all(words):
            continue
        conf = sentence_conf(sentence_score(words, params), params)
        if conf < params.read_conf:
            continue
        dropped.discard(sid)
        times.update(zip(range(fw, lw + 1), words))
        found[sid] = {**found[sid], "kind": "read_apart", "apart_conf": conf, "apart_ms": [a, b]}
    out = []
    for sid in sids:
        if sid in dropped:
            continue
        s = sentences[sid]
        fw, lw = partial.get(sid, (s["first_word"], s["last_word"]))
        words = [times.get(t) for t in range(fw, lw + 1)]
        if words[0] is not None and all(w is not None for w in words):
            score = sentence_score(words, params)
            end = words[-1].end_ms
            out.append(Refined(sid, words[0].start_ms, max(end, words[0].start_ms + 1), sentence_conf(score, params),
                               True, partial.get(sid)))
        else:
            p = by_sid[sid]
            out.append(Refined(sid, p.start, p.est_end, round(p.conf * params.fallback_factor, 3), False))
    if notes is not None:
        timed = sorted(times)
        for sid in sorted(found):
            note = found[sid]
            if note["kind"] == "dropped":
                s = sentences[sid]
                q = bisect_right(timed, s["last_word"])
                before = timed[q - 1] if q > 0 and timed[q - 1] < s["first_word"] else None
                after = timed[q] if q < len(timed) else None
                if before is not None and after is not None:
                    a, b = times[before].end_ms, times[after].start_ms
                    note["gap_ms"] = [a, b]
                    note["heard"] = heard_letters(emissions, a, b, vocab, blank, delimiter, frame_ms)
                else:
                    note["gap_ms"], note["heard"] = None, None
            notes.append(note)
    return out, results, sorted(dropped)


def without_sentences(covered: list[tuple[int, int]], gone: set[int], word_sentence: list[int]) -> list[tuple[int, int]]:
    """Text word intervals ``covered`` with the words of sentences ``gone`` taken out."""
    out = []
    for a, b in covered:
        start = None
        for t in range(a, b + 1):
            if word_sentence[t] in gone:
                if start is not None:
                    out.append((start, t - 1))
                    start = None
            elif start is None:
                start = t
        if start is not None:
            out.append((start, b))
    return out


def default_cache_dir() -> Path:
    return paths.data_dir() / "cache" / "emissions"


class AudioSource:
    """Emissions of the audio files of one recording, decoded with ``audio.decode``.

    With ``cache_dir`` the emissions of each file are kept there (numpy ``.npy``), named by the
    audio's SHA-1 and a digest of the model's identity (revision, window, device, versions), so
    a later run on the same audio with the same model reads them instead of computing them."""

    def __init__(self, audio_dir: Path, emitter: Emitter | None = None, cache_dir: Path | None = None):
        self.audio_dir = audio_dir
        self.emitter = emitter or Emitter()
        self.vocab, self.blank, self.delimiter = self.emitter.vocab, self.emitter.blank, self.emitter.delimiter
        self.frame_ms = self.emitter.frame_ms
        self.cache_dir = Path(cache_dir) if cache_dir else None
        self.seconds = {"decode": 0.0, "emissions": 0.0}

    def _cache_path(self, sha1: str) -> Path:
        import hashlib
        import json

        model = hashlib.sha256(json.dumps(self.emitter.identity(), sort_keys=True).encode()).hexdigest()[:16]
        return self.cache_dir / f"{sha1}.{model}.npy"

    def emissions(self, entry: dict):
        import time

        from . import audio

        from .fetch import file_digests

        path = self.audio_dir / entry["name"]
        sha1 = file_digests(path)["sha1"]
        if entry.get("sha1") and sha1 != entry["sha1"]:
            raise ForcedError(f"{path} is not the audio recording.json describes (sha1 {entry['sha1']})")
        cached = self._cache_path(sha1) if self.cache_dir else None
        if cached is not None and cached.exists():
            import numpy as np

            return np.load(cached)
        t = time.monotonic()
        decoded = audio.decode(path)
        self.seconds["decode"] += time.monotonic() - t
        t = time.monotonic()
        rows = self.emitter.emissions(decoded.pcm)
        self.seconds["emissions"] += time.monotonic() - t
        if cached is not None:
            import numpy as np

            cached.parent.mkdir(parents=True, exist_ok=True)
            partial = cached.with_suffix(".part.npy")
            np.save(partial, rows)
            partial.replace(cached)
        return rows

    def identity(self) -> dict:
        return self.emitter.identity()


class Refiner:
    """Method C for ``match.match_recording``: called once per audio file, after the recognition
    pass, it replaces the times of the sentences of every accepted region."""

    def __init__(self, source, params: ForcedParams = ForcedParams()):
        self.source = source
        self.params = params
        self._spoken: tuple[int, SpokenText] | None = None
        self.seconds_aligning = 0.0

    def spoken(self, edition: dict) -> SpokenText:
        if self._spoken is None or self._spoken[0] != id(edition):
            self._spoken = (id(edition), SpokenText(edition))
        return self._spoken[1]

    def __call__(self, entry: dict, recognition: dict, result, edition) -> None:
        import time

        from .match import Placed, _monotone

        regions = [r for r in result.regions if r.accepted and r.placed]
        stats = {"stretches": 0, "failed_stretches": 0, "aligned_sentences": 0, "fallback_sentences": 0,
                 "dropped_sentences": [], "partly_read_sentences": [], "read_apart_sentences": [], "checked": [],
                 "aligned_ms": 0,
                 "inner_star_ms": 0, "mean_score": None}
        result.forced = stats
        if not regions:
            return
        rows = self.source.emissions(entry)
        spoken = self.spoken(edition.data)
        segments = recognition.get("segments") or []
        frame_ms = self.source.frame_ms
        scores = []
        t = time.monotonic()
        for region in regions:
            notes: list[dict] = []
            refined, stretches, dropped = refine_region(
                region.placed, region.pairs, result.book_idx, result.heard, segments, edition.data, spoken, rows,
                self.source.vocab, self.source.blank, self.source.delimiter, frame_ms, result.duration, self.params,
                notes=notes)
            stats["checked"].extend(notes)
            stats["partly_read_sentences"].extend(n["sentence"] for n in notes if n["kind"] == "partly_read")
            stats["read_apart_sentences"].extend(n["sentence"] for n in notes if n["kind"] == "read_apart")
            region.placed = _monotone([Placed(r.sid, r.start, r.conf, r.end, aligned=r.aligned, read_words=r.read_words)
                                       for r in refined])
            if dropped:
                # not read: their words pair with nothing and do not count as covered
                gone = set(dropped)
                ws = spoken.word_sentence
                region.pairs = {t: v for t, v in region.pairs.items() if ws[t] not in gone}
                region.covered = without_sentences(region.covered, gone, ws)
                stats["dropped_sentences"].extend(dropped)
            for s in stretches:
                stats["stretches"] += 1
                if not s.ok:
                    stats["failed_stretches"] += 1
                    continue
                stats["aligned_ms"] += s.stretch.end_ms - s.stretch.start_ms
                stats["inner_star_ms"] += s.star_frames * frame_ms
                scores.append(s.score)
            stats["aligned_sentences"] += sum(1 for p in region.placed if p.aligned)
            stats["fallback_sentences"] += sum(1 for p in region.placed if not p.aligned)
        self.seconds_aligning += time.monotonic() - t
        stats["mean_score"] = round(sum(scores) / len(scores), 4) if scores else None


def params_dict(params: ForcedParams) -> dict:
    return asdict(params)


# --- command line -----------------------------------------------------------------------------


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.forced", description=__doc__.split("\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("fetch", help="download the pinned acoustic model into data/models/")
    sub.add_parser("check", help="check the model's files against their checksums")
    args = parser.parse_args(argv)
    try:
        if args.command == "fetch":
            print(fetch_model(log=print))
        else:
            print(check_model())
    except ForcedError as error:
        print(f"forced: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
