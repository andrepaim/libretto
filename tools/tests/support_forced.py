"""Synthetic emission matrices for method C: what a CTC model would give for a reading whose
truth is known (support_match.AudioTruth). Plain Python, no model."""
from __future__ import annotations

import math
import random

from libretto_tools import norm

LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ'"
VOCAB = {"<pad>": 0, "|": 1, **{c: i + 2 for i, c in enumerate(LETTERS)}}


SAID_AS = {"mr": "mister", "mrs": "missus"}  # as a reader says them


def letters(word: str) -> str:
    out = []
    for w in norm.words(word):
        out.append("".join(c for c in SAID_AS.get(w, w).upper() if c in VOCAB))
    return "".join(out)


def rows_for(spoken: list[tuple[str, int, int]], duration_ms: int, frame_ms: int, seed: int = 0,
             p: float = 0.92) -> list[list[float]]:
    """Frames of log-probabilities: blank, except one spike per letter, spread evenly over the
    word's time, and a delimiter spike right after each word. ``spoken`` is (word, start, end)."""
    rng = random.Random(seed)
    n = duration_ms // frame_ms
    V = len(VOCAB)
    spikes: dict[int, int] = {}
    for word, start, end in spoken:
        chars = letters(word)
        if not chars:
            continue
        f0, f1 = start // frame_ms, max(start // frame_ms + len(chars), end // frame_ms)
        step = (f1 - f0) / len(chars)
        for q, c in enumerate(chars):
            f = f0 + int(q * step)
            spikes.setdefault(f, VOCAB[c])
        spikes.setdefault(f1, VOCAB["|"])
    out = []
    for f in range(n):
        token = spikes.get(f, 0)
        q = p - rng.random() * 0.1
        rest = math.log((1 - q) / (V - 1))
        row = [rest] * V
        row[token] = math.log(q)
        out.append(row)
    return out


class SyntheticSource:
    """An emission source for ``forced.Refiner`` built from the true reading of each file."""

    def __init__(self, truths: dict[str, object], frame_ms: int = 40, as_array: bool = False):
        self.truths = truths
        self.vocab, self.blank, self.delimiter, self.frame_ms = VOCAB, 0, 1, frame_ms
        self.as_array = as_array  # a numpy array, so that the aligner takes its faster path
        self._rows: dict[str, object] = {}

    def emissions(self, entry: dict):
        name = entry["name"]
        if name not in self._rows:
            truth = self.truths[name]
            spoken = [(w.text, w.start, w.end) for w in truth.words]
            rows = rows_for(spoken, truth.duration_ms, self.frame_ms, seed=len(name))
            if self.as_array:
                import numpy

                rows = numpy.asarray(rows, dtype=numpy.float32)
            self._rows[name] = rows
        return self._rows[name]

    def identity(self) -> dict:
        return {"name": "synthetic", "revision": "0", "model_sha256": "0" * 64, "frame_ms": self.frame_ms}
