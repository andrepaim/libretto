"""The CTC trellis and backtracking of method C, on synthetic emission matrices."""
from __future__ import annotations

import math
import random

import pytest

from libretto_tools.ctc import STAR, build_graph, deficits, token_scores, viterbi, word_spans

BLANK, DELIM = 0, 1
V = 12  # tokens 2..11 are "letters"


def emissions(frames: list[int], p: float = 0.9, vocab: int = V) -> list[list[float]]:
    """One row of log-probabilities per frame: ``p`` for the token said in that frame."""
    rest = math.log((1 - p) / (vocab - 1))
    rows = []
    for token in frames:
        row = [rest] * vocab
        row[token] = math.log(p)
        rows.append(row)
    return rows


def spans(frames, words, **kw):
    graph = build_graph(words, BLANK, kw.pop("delimiter", None), **kw)
    path = viterbi(emissions(frames), graph)
    assert path is not None
    return word_spans(path, graph), path, graph


def test_words_are_placed_where_their_tokens_are_heard():
    #        0  1  2  3  4  5  6  7  8  9 10
    frames = [0, 0, 2, 2, 0, 3, 0, 0, 4, 4, 0]
    found, _, _ = spans(frames, [[2, 3], [4]], edge_star=None)
    assert found == [(2, 6), (8, 10)]  # (first frame, frame after the last token frame)


def test_a_repeated_token_needs_a_blank_between():
    found, path, graph = spans([5, 5, 0, 5, 0], [[5, 5]], edge_star=None)
    assert found == [(0, 4)]
    # with no blank heard, the path still passes a blank between the two tokens
    path = viterbi(emissions([5, 5, 5, 5]), graph)
    kinds = [graph.emit[s] for s in path.states]
    assert BLANK in kinds[1:3] or kinds.count(BLANK) >= 1
    assert word_spans(path, graph) == [(0, 4)]


def test_the_word_delimiter_sits_between_words():
    frames = [2, 2, 0, 1, 0, 3, 3]
    found, path, graph = spans(frames, [[2], [3]], delimiter=DELIM, edge_star=None)
    assert found == [(0, 2), (5, 7)]
    assert graph.emit[path.states[3]] == DELIM


def test_an_edge_star_absorbs_audio_before_and_after_the_text():
    noise = [7, 8, 9, 7, 8, 9, 0, 7, 8]
    frames = noise + [2, 0, 3, 0, 4] + noise
    found, path, graph = spans(frames, [[2, 3, 4]], edge_star=0.0)
    assert found == [(9, 14)]
    d = deficits(emissions(frames), path, graph)
    assert max(abs(x) for x in d) < 1e-9  # every frame explained as well as the model could


def test_without_an_edge_star_the_same_audio_costs_more():
    noise = [7, 8, 9, 7, 8, 9]
    frames = noise + [2, 0, 3] + noise
    with_star = viterbi(emissions(frames), build_graph([[2, 3]], BLANK, edge_star=0.0))
    without = viterbi(emissions(frames), build_graph([[2, 3]], BLANK, edge_star=None))
    assert with_star.score > without.score + 10


def test_an_inner_star_absorbs_speech_that_is_not_in_the_text():
    remark = [7, 8, 9, 10, 11, 7, 8, 9, 10, 11, 7, 8]
    frames = [2, 0, 3, 0, 1] + remark + [0, 4, 0, 5, 0]
    # the edge stars cost as much per frame as the inner one: with free edges, it would be
    # cheaper to push the first word onto the remark than to pay for the remark
    graph = build_graph([[2, 3], [4, 5]], BLANK, DELIM, edge_star=1.0, inner_star=1.0)
    path = viterbi(emissions(frames), graph)
    assert word_spans(path, graph) == [(0, 3), (18, 21)]
    free_edges = build_graph([[2, 3], [4, 5]], BLANK, DELIM, edge_star=0.0, inner_star=1.0)
    assert word_spans(viterbi(emissions(frames), free_edges), free_edges)[0] != (0, 3)
    # the remark went to the star, at its cost per frame
    stars = [t for t, s in enumerate(path.states) if graph.emit[s] == STAR]
    assert set(range(5, 17)) <= set(stars)


def test_an_inner_star_is_not_used_for_a_pause():
    frames = [2, 0, 3] + [0] * 30 + [4, 0, 5]
    graph = build_graph([[2, 3], [4, 5]], BLANK, None, edge_star=None, inner_star=1.0)
    path = viterbi(emissions(frames), graph)
    assert not any(graph.emit[s] == STAR for s in path.states)
    assert word_spans(path, graph) == [(0, 3), (33, 36)]


def test_a_wildcard_word_takes_whatever_is_between_its_neighbours():
    frames = [2, 0, 0, 9, 9, 8, 0, 0, 4]
    graph = build_graph([[2], [STAR], [4]], BLANK, None, edge_star=None, wildcard=0.5)
    path = viterbi(emissions(frames), graph)
    found = word_spans(path, graph)
    assert found[0] == (0, 1) and found[2] == (8, 9)
    assert 1 <= found[1][0] and found[1][1] <= 8


def test_too_few_frames_for_the_text_gives_no_path():
    graph = build_graph([[2, 3, 4, 5]], BLANK, edge_star=None)
    assert viterbi(emissions([2, 3, 4]), graph) is None
    assert viterbi(emissions([2, 3, 4, 5]), graph) is not None


def test_wrong_text_scores_far_below_the_right_text():
    said = [0, 2, 0, 3, 3, 0, 1, 0, 4, 0, 5, 0, 1, 6, 6, 0, 7, 0]
    right = build_graph([[2, 3], [4, 5], [6, 7]], BLANK, DELIM)
    wrong = build_graph([[8, 9], [10, 11], [9, 8]], BLANK, DELIM)
    rows = emissions(said)
    pr, pw = viterbi(rows, right), viterbi(rows, wrong)
    mean = lambda path, graph: sum(deficits(rows, path, graph)) / len(rows)
    assert mean(pr, right) > -0.01
    assert mean(pw, wrong) < -1.0


def test_a_wrong_token_cannot_hide_in_a_long_pause():
    # the text says [2, 9, 3]; the audio has 2 and 3 with a long pause between
    frames = [2] + [0] * 40 + [3]
    rows = emissions(frames)
    graph = build_graph([[2, 9, 3]], BLANK, edge_star=None)
    path = viterbi(rows, graph)
    frame_mean = sum(deficits(rows, path, graph)) / len(rows)
    (tokens,) = token_scores(rows, path, graph)
    assert frame_mean > -0.2          # diluted by the free blank frames
    assert tokens[0] == pytest.approx(0) and tokens[2] == pytest.approx(0)
    assert tokens[1] < -4             # the token that was never heard


def test_numpy_and_pure_python_give_the_same_path():
    np = pytest.importorskip("numpy")
    rng = random.Random(3)
    for trial in range(20):
        words = [[rng.randint(2, V - 1) for _ in range(rng.randint(1, 4))] for _ in range(rng.randint(1, 5))]
        n = sum(len(w) for w in words) * 2 + rng.randint(2, 30)
        rows = [[math.log(rng.random() + 1e-6) for _ in range(V)] for _ in range(n)]
        z = [math.log(sum(math.exp(x) for x in row)) for row in rows]
        rows = [[x - zz for x in row] for row, zz in zip(rows, z)]
        graph = build_graph(words, BLANK, DELIM if trial % 2 else None,
                            edge_star=0.0 if trial % 3 else None, inner_star=1.5 if trial % 4 == 1 else None)
        slow = viterbi(rows, graph)
        fast = viterbi(np.array(rows, dtype=np.float64), graph)
        assert slow is not None and fast is not None
        assert fast.score == pytest.approx(slow.score, abs=1e-6)
        assert word_spans(fast, graph) == word_spans(slow, graph)
