"""Lining recognised words up with the true words (proposal section 7, step 4).

The located region's anchors are exact matches; between two of them, the words are aligned by
an edit-distance alignment when the gap is small, and otherwise by splitting it further at words
that occur exactly once on both sides (as patience diff does) until the pieces are small. The
ends of a region are aligned with free text on the outside, so recognised words before the first
anchor only claim text they match. Last, any pairing in a stretch of text where few words match
exactly is undone: it is more likely audio of something else than a misheard reading.
"""
from __future__ import annotations

from bisect import bisect_left
from collections import Counter
from dataclasses import dataclass

from .notices import similarity

EXACT = 1
SUBSTITUTED = 2


@dataclass(frozen=True)
class AlignParams:
    cell_limit: int = 40_000      # largest gap (recognised words x text words) aligned directly
    match_cost: float = -1.0      # an exact match is a gain: otherwise, with free text at an edge,
                                  # leaving every recognised word unpaired costs as little as aligning
    sub_cost: float = 1.2         # a misheard word; insertion and deletion cost 1
    similar_sub_cost: float = 0.7 # a misheard word close in spelling to the true one ...
    similar: float = 0.6          # ... same first letter and 1 - edit distance / length at least this
    edge_words: int = 60          # recognised words aligned beyond the outermost anchors
    edge_max_step: int = 4        # there, a pair may follow the previous one by at most this many words
    density_half_window: int = 6  # text words on each side used to judge local agreement
    min_density: float = 0.35     # share of exact matches below which pairings are undone


def _similar(a: str, b: str, threshold: float) -> bool:
    return a[0] == b[0] and similarity(a, b) >= threshold


def edit_alignment(a: list[str], b: list[str], params: AlignParams, free_start: bool = False,
                   free_end: bool = False) -> list[tuple[int, int, int]]:
    """(index in a, index in b, kind) for each aligned pair. ``a`` is recognised, ``b`` is text.
    With ``free_start``/``free_end`` text words before/after the aligned part cost nothing."""
    n, m = len(a), len(b)
    if n == 0 or m == 0:
        return []
    sub, similar_sub, match = params.sub_cost, params.similar_sub_cost, params.match_cost
    near = params.similar
    width = m + 1
    previous = [0.0] * width if free_start else [float(c) for c in range(width)]
    back = bytearray(width * (n + 1))
    for r in range(1, n + 1):
        word = a[r - 1]
        current = [previous[0] + 1.0] + [0.0] * m
        base = r * width
        back[base] = 1
        for c in range(1, width):
            other = b[c - 1]
            if word == other:
                d = previous[c - 1] + match
            else:
                d = previous[c - 1] + (similar_sub if _similar(word, other, near) else sub)
            u = previous[c] + 1.0
            left = current[c - 1] + 1.0
            if d <= u and d <= left:
                current[c] = d
            elif u <= left:
                current[c] = u
                back[base + c] = 1
            else:
                current[c] = left
                back[base + c] = 2
        previous = current
    c = m
    if free_end:
        c = min(range(width), key=lambda x: (previous[x], -x))
    r = n
    out = []
    while r > 0 and c > 0:
        op = back[r * width + c]
        if op == 0:
            out.append((r - 1, c - 1, EXACT if a[r - 1] == b[c - 1] else SUBSTITUTED))
            r -= 1
            c -= 1
        elif op == 1:
            r -= 1
        else:
            c -= 1
    out.reverse()
    return out


def _increasing(pairs: list[tuple[int, int]]) -> list[tuple[int, int]]:
    """Longest chain of pairs increasing in both coordinates; ``pairs`` sorted by the first."""
    tails: list[int] = []
    tail_index: list[int] = []
    previous = [-1] * len(pairs)
    for x, (_, j) in enumerate(pairs):
        p = bisect_left(tails, j)
        if p == len(tails):
            tails.append(j)
            tail_index.append(x)
        else:
            tails[p] = j
            tail_index[p] = x
        previous[x] = tail_index[p - 1] if p else -1
    out = []
    x = tail_index[-1] if tail_index else -1
    while x >= 0:
        out.append(pairs[x])
        x = previous[x]
    out.reverse()
    return out


def _unique_matches(rec, r0, r1, text, t0, t1, k):
    def grams(words, lo, hi):
        return [" ".join(words[p : p + k]) for p in range(lo, hi - k + 1)]

    rg, tg = grams(rec, r0, r1), grams(text, t0, t1)
    rc, tc = Counter(rg), Counter(tg)
    where = {g: t0 + p for p, g in enumerate(tg) if tc[g] == 1}
    pairs = [(r0 + p, where[g]) for p, g in enumerate(rg) if rc[g] == 1 and g in where]
    return _increasing(pairs)


class _Aligner:
    def __init__(self, rec: list[str], text: list[str], params: AlignParams):
        self.rec, self.text, self.params = rec, text, params
        self.pairs: dict[int, tuple[int, int]] = {}  # text index -> (recognised index, kind)

    def add(self, i: int, j: int, kind: int) -> None:
        self.pairs[j] = (i, kind)

    def fill(self, r0: int, r1: int, t0: int, t1: int) -> None:
        """Align rec[r0:r1] with text[t0:t1], both ends fixed."""
        if r1 <= r0 or t1 <= t0:
            return
        if (r1 - r0) * (t1 - t0) <= self.params.cell_limit:
            for i, j, kind in edit_alignment(self.rec[r0:r1], self.text[t0:t1], self.params):
                self.add(r0 + i, t0 + j, kind)
            return
        for k in (3, 2, 1):
            chain = _unique_matches(self.rec, r0, r1, self.text, t0, t1, k)
            if chain:
                break
        else:
            return  # large and nothing in common: leave it unpaired
        last_i, last_j = r0 - 1, t0 - 1
        for i, j in chain:
            if i <= last_i or j <= last_j:
                continue
            self.fill(last_i + 1, i, last_j + 1, j)
            step = 0
            while step < k and i + step < r1 and j + step < t1:
                self.add(i + step, j + step, EXACT)
                step += 1
            last_i, last_j = i + step - 1, j + step - 1
        self.fill(last_i + 1, r1, last_j + 1, t1)

    def edge(self, r0: int, r1: int, t0: int, t1: int, leading: bool, anchor: tuple[int, int]) -> None:
        """Align the words beyond the outermost anchor, keeping only the pairs that continue the
        anchor without a break: walking away from it, stop at a jump of more than
        ``edge_max_step`` words on either side, or where fewer than half of the last pairs are exact."""
        if r1 <= r0 or t1 <= t0:
            return
        found = edit_alignment(self.rec[r0:r1], self.text[t0:t1], self.params,
                               free_start=leading, free_end=not leading)
        walk = [(r0 + i, t0 + j, kind) for i, j, kind in found]
        if leading:
            walk.reverse()
        kinds = [EXACT] * 3  # the anchor's own words
        last_i, last_j = anchor
        step = self.params.edge_max_step
        for i, j, kind in walk:
            if abs(i - last_i) > step or abs(j - last_j) > step:
                break
            kinds.append(kind)
            recent = kinds[-6:]
            if 2 * sum(1 for k in recent if k == EXACT) < len(recent):
                break
            self.add(i, j, kind)
            last_i, last_j = i, j


def align_region(rec: list[str], text: list[str], seeds: list[tuple[int, int]], k: int,
                 rec_lo: int, rec_hi: int, text_lo: int, text_hi: int,
                 params: AlignParams = AlignParams()):
    """Pair recognised words in rec[rec_lo:rec_hi] with text words in text[text_lo:text_hi].

    ``seeds`` are the region's anchors: (recognised index, text index) of K exactly matching
    words, increasing in both. Returns the pairs before and after trimming, each as
    {text index: (recognised index, EXACT or SUBSTITUTED)}."""
    aligner = _Aligner(rec, text, params)
    exact: list[tuple[int, int]] = []
    for i, j in seeds:
        for q in range(k):
            pair = (i + q, j + q)
            if not exact or (pair[0] > exact[-1][0] and pair[1] > exact[-1][1]):
                exact.append(pair)
    if not exact:
        return {}, {}
    edge = params.edge_words
    first_i, first_j = exact[0]
    lo = max(rec_lo, first_i - edge)
    aligner.edge(lo, first_i, max(text_lo, first_j - int((first_i - lo) * 1.3) - 10), first_j,
                 leading=True, anchor=exact[0])
    for (i, j), (ni, nj) in zip(exact, exact[1:]):
        aligner.add(i, j, EXACT)
        aligner.fill(i + 1, ni, j + 1, nj)
    last_i, last_j = exact[-1]
    aligner.add(last_i, last_j, EXACT)
    hi = min(rec_hi, last_i + 1 + edge)
    aligner.edge(last_i + 1, hi, last_j + 1, min(text_hi, last_j + 1 + int((hi - last_i - 1) * 1.3) + 10),
                 leading=False, anchor=exact[-1])
    return aligner.pairs, trim(aligner.pairs, params)


def trim(pairs: dict[int, tuple[int, int]], params: AlignParams) -> dict[int, tuple[int, int]]:
    """Undo pairings where, around a text word, too few words match exactly."""
    if not pairs:
        return {}
    lo, hi = min(pairs), max(pairs) + 1
    prefix = [0]
    for t in range(lo, hi):
        entry = pairs.get(t)
        prefix.append(prefix[-1] + (1 if entry and entry[1] == EXACT else 0))
    h = params.density_half_window
    kept = {}
    for t, entry in pairs.items():
        a, b = max(lo, t - h), min(hi, t + h + 1)
        # at the ends of the region the window is cut short, but never below h + 1 words
        density = (prefix[b - lo] - prefix[a - lo]) / max(b - a, h + 1)
        if density >= params.min_density:
            kept[t] = entry
    return kept
