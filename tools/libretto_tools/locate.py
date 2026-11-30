"""Locating an audio file in the text (proposal section 7, step 3).

Every run of K recognised words that also occurs in the text, at most a few times, is an anchor
(position in the recognised words, position in the text). Anchors that belong to one reading
of one stretch of text lie near one diagonal; they are chained by dynamic programming, where a
chain may skip words on either side but pays for drifting off its diagonal. The best chain is a
region. Its anchors are removed and the search repeated, so one file may yield several regions
(several stretches of text, possibly out of book order). For each region the runner-up is the
best chain over the same recognised words that lies elsewhere in the text: a region is a clear
winner only when the runner-up scores much less.
"""
from __future__ import annotations

from dataclasses import dataclass


@dataclass(frozen=True)
class LocateParams:
    k: int = 4                      # words in an anchor
    max_occurrences: int = 8        # an anchor's words may occur at most this often in the text
    lookback: int = 64              # anchors looked back at when chaining
    max_jump: int = 2000            # longest step between two chained anchors, in words
    slack_abs: int = 20             # a step may drift this many words off its diagonal ...
    slack_rel: float = 0.25         # ... or this share of its length, whichever is more
    drift_cost: float = 0.2         # score lost per word of drift
    min_region_score: float = 16.0  # a chain scoring less is not a region
    max_regions: int = 12
    rival_margin: int = 50          # text within this many words of a region is the same place


class TextIndex:
    """The text's words and where each run of K of them occurs."""

    def __init__(self, words: list[str], k: int):
        self.words = words
        self.k = k
        grams: dict[str, list[int]] = {}
        for j, key in enumerate(_keys(words, k)):
            positions = grams.get(key)
            if positions is None:
                grams[key] = [j]
            else:
                positions.append(j)
        self.grams = grams


def _keys(words: list[str], k: int) -> list[str]:
    return [" ".join(t) for t in zip(*(words[q:] for q in range(k)))]


@dataclass
class Chain:
    anchors: list[tuple[int, int]]
    score: float
    k: int

    @property
    def i0(self) -> int:
        return self.anchors[0][0]

    @property
    def i1(self) -> int:  # exclusive
        return self.anchors[-1][0] + self.k

    @property
    def j0(self) -> int:
        return self.anchors[0][1]

    @property
    def j1(self) -> int:  # exclusive
        return self.anchors[-1][1] + self.k


@dataclass
class Region:
    chain: Chain
    rival: Chain | None

    @property
    def rival_score(self) -> float:
        return self.rival.score if self.rival else 0.0

    @property
    def ratio(self) -> float:
        return self.rival_score / self.chain.score if self.chain.score else 1.0


def find_anchors(rec: list[str], index: TextIndex, params: LocateParams) -> list[tuple[int, int]]:
    anchors = []
    grams = index.grams
    for i, key in enumerate(_keys(rec, index.k)):
        positions = grams.get(key)
        if positions and len(positions) <= params.max_occurrences:
            for j in positions:
                anchors.append((i, j))
    return anchors


def best_chain(anchors: list[tuple[int, int]], params: LocateParams) -> Chain | None:
    """The highest-scoring chain. ``anchors`` must be sorted by recognised position."""
    n = len(anchors)
    if n == 0:
        return None
    k = params.k
    I = [a[0] for a in anchors]
    J = [a[1] for a in anchors]
    score = [0.0] * n
    back = [-1] * n
    lookback, max_jump = params.lookback, params.max_jump
    slack_abs, slack_rel, cost = params.slack_abs, params.slack_rel, params.drift_cost
    best = 0
    for x in range(n):
        ix, jx = I[x], J[x]
        top, link = float(k), -1
        for y in range(x - 1, max(-1, x - 1 - lookback), -1):
            di = ix - I[y]
            if di > max_jump:
                break
            if di <= 0:
                continue
            dj = jx - J[y]
            if dj <= 0 or dj > max_jump:
                continue
            drift = di - dj if di > dj else dj - di
            longest = di if di > dj else dj
            if drift > slack_abs and drift > slack_rel * longest:
                continue
            gain = min(k, di, dj)
            value = score[y] + gain - cost * drift
            if value > top:
                top, link = value, y
        score[x], back[x] = top, link
        if top > score[best]:
            best = x
    chain = []
    x = best
    while x >= 0:
        chain.append(anchors[x])
        x = back[x]
    chain.reverse()
    return Chain(chain, score[best], k)


def locate(rec: list[str], index: TextIndex, params: LocateParams = LocateParams()) -> tuple[list[Region], Chain | None]:
    """The regions of the text that ``rec`` (recognised words) was read from, in recognised order,
    and the best chain found at all (for reporting, even when it is too weak to be a region)."""
    anchors = find_anchors(rec, index, params)
    chains: list[Chain] = []
    remaining = anchors
    strongest = None
    while remaining and len(chains) < params.max_regions:
        chain = best_chain(remaining, params)
        if chain is None:
            break
        if strongest is None:
            strongest = chain
        if chain.score < params.min_region_score:
            break
        chains.append(chain)
        lo, hi = chain.i0, chain.i1
        remaining = [a for a in remaining if a[0] + params.k <= lo or a[0] >= hi]

    chains = _drop_rereadings(chains)
    chains.sort(key=lambda c: c.i0)
    chains = _merge(chains, params)
    regions = []
    for chain in chains:
        lo, hi = chain.i0, chain.i1
        j_lo, j_hi = chain.j0 - params.rival_margin, chain.j1 + params.rival_margin
        elsewhere = [a for a in anchors if lo <= a[0] < hi and (a[1] + params.k <= j_lo or a[1] >= j_hi)]
        regions.append(Region(chain, best_chain(elsewhere, params)))
    return regions, strongest


def _drop_rereadings(chains: list[Chain]) -> list[Chain]:
    """A later, weaker chain over mostly the same text as a stronger one is the same text read
    again (a restart): it is not a region of its own."""
    kept: list[Chain] = []
    for chain in chains:  # strongest first
        repeat = False
        for other in kept:
            common = min(chain.j1, other.j1) - max(chain.j0, other.j0)
            if common > 0.5 * (chain.j1 - chain.j0):
                repeat = True
                break
        if not repeat:
            kept.append(chain)
    return kept


def _merge(chains: list[Chain], params: LocateParams) -> list[Chain]:
    """Join neighbouring chains that continue one another along a diagonal."""
    out: list[Chain] = []
    for chain in chains:
        if out:
            last = out[-1]
            di, dj = chain.i0 - last.anchors[-1][0], chain.j0 - last.anchors[-1][1]
            drift, longest = abs(di - dj), max(di, dj)
            if di > 0 and dj > 0 and longest <= params.max_jump and (
                drift <= params.slack_abs or drift <= params.slack_rel * longest
            ):
                out[-1] = Chain(last.anchors + chain.anchors, last.score + chain.score - params.drift_cost * drift, params.k)
                continue
        out.append(chain)
    return out
