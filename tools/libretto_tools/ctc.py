"""CTC forced alignment: the best path of a known token sequence through an emission matrix.

Method C (proposal, section 7) gives an acoustic model the audio and the text, and lets it
place every word. The model (a wav2vec2 CTC model, see ``forced``) gives, for each 20 ms frame,
log-probabilities over its tokens: letters, the apostrophe, a word delimiter and a *blank*. This
module finds the single most likely way the given text produced those frames (a Viterbi path),
and reads word times and scores off it. It is our own code, so that nothing depends on library
helpers that come and go (torchaudio's ``forced_align`` was deprecated in 2.8 and removed in 2.9).

The states of the text, in order, follow the usual CTC topology: an optional blank before and
after every token, required tokens, and between words the delimiter. Two additions make it safe
to hand the aligner a stretch of audio whose edges are not known exactly:

- an optional *star* state at each edge, which emits whatever the model heard best in that frame
  (its score is the frame's maximum log-probability, minus a cost). It absorbs audio before the
  first and after the last word, so a stretch can be cut generously;
- optionally a star between words, at a cost per frame, for speech that is not in the text (a
  reader's remark, a restart). A pause is a blank and costs nearly nothing, so the star is not
  used for it.

A word whose letters the model cannot spell (a symbol, a number written in a script it does not
know) is a *wildcard*: one required star state.

A path is the state of every frame. A move goes from a state to itself, to the next state, or
over any run of optional states, except over only optional states between two identical tokens
(CTC would merge them). The path starts in any state before the first required one and ends in
any state after the last. ``viterbi`` runs in pure Python on lists of rows, or with numpy when
given an array; both give the same path.
"""
from __future__ import annotations

from dataclasses import dataclass

STAR = -1
NEG = float("-inf")


@dataclass(frozen=True)
class Graph:
    emit: tuple[int, ...]          # per state: the token it emits, or STAR
    optional: tuple[bool, ...]
    word: tuple[int, ...]          # per state: the word a token state (or a blank inside a word) belongs to, else -1
    cost: tuple[float, ...]        # per state: subtracted from a star's score, per frame
    preds: tuple[tuple[int, ...], ...]  # per state: offsets k such that state s - k may precede s
    n_words: int
    blank: int

    @property
    def size(self) -> int:
        return len(self.emit)

    def required(self) -> int:
        return sum(1 for o in self.optional if not o)


def build_graph(words: list[list[int]], blank: int, delimiter: int | None = None, *,
                edge_star: float | None = 0.0, inner_star: float | None = None,
                wildcard: float = 1.0, delimiter_optional: bool = True) -> Graph:
    """The states for ``words`` (each a list of token ids; ``[STAR]`` for a wildcard word).
    ``edge_star`` and ``inner_star`` are the per-frame costs of the edge and inner stars, or
    None for none."""
    emit: list[int] = []
    optional: list[bool] = []
    word: list[int] = []
    cost: list[float] = []

    def add(token, is_optional, w=-1, c=0.0):
        emit.append(token)
        optional.append(is_optional)
        word.append(w)
        cost.append(c)

    if edge_star is not None:
        add(STAR, True, -1, edge_star)
    for w, tokens in enumerate(words):
        if w > 0:
            add(blank, True)
            if delimiter is not None:
                add(delimiter, delimiter_optional)
                add(blank, True)
            if inner_star is not None:
                add(STAR, True, -1, inner_star)
                add(blank, True)
        if w == 0:
            add(blank, True)
        for q, token in enumerate(tokens):
            if q > 0:
                add(blank, True, w)
            add(token, False, w, wildcard if token == STAR else 0.0)
    add(blank, True)
    if edge_star is not None:
        add(STAR, True, -1, edge_star)

    preds = []
    for s in range(len(emit)):
        offsets = [0]
        if s >= 1:
            offsets.append(1)
        k = 2
        while s - k >= 0 and optional[s - k + 1]:
            a, b = emit[s - k], emit[s]
            if not (a == b and a != blank and a != STAR):
                offsets.append(k)
            k += 1
        preds.append(tuple(offsets))
    return Graph(tuple(emit), tuple(optional), tuple(word), tuple(cost), tuple(preds), len(words), blank)


@dataclass
class Path:
    states: list[int]   # the state of every frame
    score: float        # sum of the emission scores along the path


def _first_required(graph: Graph) -> int:
    return next((s for s, o in enumerate(graph.optional) if not o), graph.size - 1)


def _last_required(graph: Graph) -> int:
    return next((s for s in range(graph.size - 1, -1, -1) if not graph.optional[s]), 0)


def viterbi(rows, graph: Graph) -> Path | None:
    """The best path of ``graph`` through ``rows`` (frames x tokens log-probabilities: a list of
    lists, or a numpy array). None when there are fewer frames than required states."""
    n = len(rows)
    if n == 0 or n < graph.required():
        return None
    if not isinstance(rows, list):
        return _viterbi_numpy(rows, graph)
    S = graph.size
    emit, cost, preds = graph.emit, graph.cost, graph.preds
    first, last = _first_required(graph), _last_required(graph)
    stars = [s for s in range(S) if emit[s] == STAR]
    plain = [s for s in range(S) if emit[s] != STAR]

    def scores(row):
        out = [0.0] * S
        for s in plain:
            out[s] = row[emit[s]]
        if stars:
            top = max(row)
            for s in stars:
                out[s] = top - cost[s]
        return out

    e = scores(rows[0])
    score = [e[s] if s <= first else NEG for s in range(S)]
    back: list[bytearray] = [bytearray(S)]
    for t in range(1, n):
        e = scores(rows[t])
        new = [NEG] * S
        bt = bytearray(S)
        for s in range(S):
            best, arg = NEG, 0
            for k in preds[s]:
                v = score[s - k]
                if v > best:
                    best, arg = v, k
            if best != NEG:
                new[s] = best + e[s]
                bt[s] = arg
        score = new
        back.append(bt)
    end = max(range(last, S), key=lambda s: (score[s], -s))
    if score[end] == NEG:
        return None
    return Path(_backtrack(back, end, n), score[end])


def _backtrack(back, end: int, n: int) -> list[int]:
    states = [0] * n
    s = end
    for t in range(n - 1, -1, -1):
        states[t] = s
        s -= int(back[t][s])
    return states


def _viterbi_numpy(rows, graph: Graph) -> Path | None:
    import numpy as np

    rows = np.asarray(rows, dtype=np.float64)
    n = rows.shape[0]
    S = graph.size
    emit = np.array(graph.emit)
    is_star = emit == STAR
    cost = np.array(graph.cost)
    first, last = _first_required(graph), _last_required(graph)
    E = rows[:, np.where(is_star, 0, emit)]
    if is_star.any():
        E[:, is_star] = rows.max(axis=1, keepdims=True) - cost[is_star]
    K = max(max(p) for p in graph.preds) + 1
    allowed = np.zeros((K, S), dtype=bool)
    for s, offsets in enumerate(graph.preds):
        for k in offsets:
            allowed[k, s] = True
    score = np.full(S, NEG)
    score[: first + 1] = E[0, : first + 1]
    back = np.zeros((n, S), dtype=np.uint8)
    cand = np.full((K, S), NEG)
    for t in range(1, n):
        cand.fill(NEG)
        cand[0] = score
        for k in range(1, K):
            cand[k, k:] = score[:-k]
        cand[~allowed] = NEG
        arg = cand.argmax(axis=0)
        best = cand[arg, np.arange(S)]
        back[t] = arg
        score = best + E[t]
    tail = score[last:]
    end = last + int(np.argmax(tail))
    if not np.isfinite(score[end]):
        return None
    return Path(_backtrack(back, end, n), float(score[end]))


def word_spans(path: Path, graph: Graph) -> list[tuple[int, int] | None]:
    """(first frame, frame after the last) of each word's token frames; blanks inside a word
    count only between its first and last token."""
    out: list[list[int] | None] = [None] * graph.n_words
    for t, s in enumerate(path.states):
        w = graph.word[s]
        if w < 0 or graph.emit[s] == graph.blank:
            continue
        if out[w] is None:
            out[w] = [t, t + 1]
        else:
            out[w][1] = t + 1
    return [tuple(x) if x else None for x in out]


def token_scores(rows, path: Path, graph: Graph) -> list[list[float]]:
    """For each word, one value per token: the best, over the frames the path spends in that
    token, of its log-probability minus the frame's best (0 when the model heard that token
    best somewhere in its frames). Blank frames do not count, so a wrong token cannot hide in a
    long pause."""
    best: dict[int, float] = {}
    for t, s in enumerate(path.states):
        w = graph.word[s]
        if w < 0 or graph.emit[s] == graph.blank:
            continue
        row = rows[t]
        top = float(max(row))
        token = graph.emit[s]
        value = (top - graph.cost[s] if token == STAR else float(row[token])) - top
        if s not in best or value > best[s]:
            best[s] = value
    out: list[list[float]] = [[] for _ in range(graph.n_words)]
    for s in sorted(best):
        out[graph.word[s]].append(best[s])
    return out


def deficits(rows, path: Path, graph: Graph) -> list[float]:
    """For each frame: the path's score there minus the best score the model gave any token
    (0 when the path says what the model heard best, negative otherwise)."""
    out = []
    for t, s in enumerate(path.states):
        row = rows[t]
        top = float(max(row))
        token = graph.emit[s]
        value = top - graph.cost[s] if token == STAR else float(row[token])
        out.append(value - top)
    return out
