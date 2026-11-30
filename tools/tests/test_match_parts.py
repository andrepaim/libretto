"""The pieces of the matcher: recognised words, notices, locating and aligning."""
from __future__ import annotations

from libretto_tools.align import EXACT, SUBSTITUTED, AlignParams, align_region, edit_alignment, trim
from libretto_tools.heard import heard_words, spread_segment, token_words
from libretto_tools.locate import LocateParams, TextIndex, locate
from libretto_tools.notices import closing_at, find_closings, find_notices
from libretto_tools.norm import words


def test_method_a_spreads_a_segments_words_evenly():
    out = spread_segment({"start_ms": 1000, "end_ms": 3000, "text": " The old clerk, Ivan."}, 4)
    assert [(w.norm, w.start_ms, w.end_ms) for w in out] == [
        ("the", 1000, 1500), ("old", 1500, 2000), ("clerk", 2000, 2500), ("ivan", 2500, 3000)]
    assert all(w.segment == 4 and not w.from_tokens for w in out)


def test_method_b_joins_tokens_into_words():
    tokens = [
        {"text": " Croc", "start_ms": 100, "end_ms": 200, "p": 0.9},
        {"text": "odile", "start_ms": 200, "end_ms": 400, "p": 0.9},
        {"text": ",", "start_ms": 400, "end_ms": 400, "p": 0.9},
        {"text": " don", "start_ms": 500, "end_ms": 600, "p": 0.9},
        {"text": "'t", "start_ms": 600, "end_ms": 650, "p": 0.9},
        {"text": " librivox", "start_ms": 700, "end_ms": 900, "p": 0.9},
        {"text": ".org", "start_ms": 900, "end_ms": 1000, "p": 0.9},
        {"text": " —", "start_ms": 1000, "end_ms": 1000, "p": 0.9},
    ]
    out = token_words({"start_ms": 0, "end_ms": 1100, "text": "", "tokens": tokens}, 0)
    assert [(w.norm, w.start_ms, w.end_ms) for w in out] == [
        ("crocodile", 100, 400), ("dont", 500, 650), ("librivox", 700, 900), ("org", 900, 1000)]
    assert all(w.from_tokens for w in out)


def test_method_b_falls_back_to_spreading_for_a_segment_without_tokens():
    segments = [
        {"start_ms": 0, "end_ms": 1000, "text": " one two",
         "tokens": [{"text": " one", "start_ms": 100, "end_ms": 300, "p": 1}, {"text": " two", "start_ms": 600, "end_ms": 900, "p": 1}]},
        {"start_ms": 1000, "end_ms": 2000, "text": " three four"},
    ]
    out = heard_words(segments, "B")
    assert [(w.norm, w.start_ms, w.from_tokens) for w in out] == [
        ("one", 100, True), ("two", 600, True), ("three", 1000, False), ("four", 1500, False)]
    assert [w.start_ms for w in heard_words(segments, "A")] == [0, 500, 1000, 1500]


def test_the_librivox_notice_is_found_through_recognition_mistakes():
    heard = words("Chapter one of the Crocodile. This is a Libravox recording. All Libravox recordingks are "
                  "in the pbublic domain for more information or to volunteer please visit librivox dot org. "
                  "It was a dark night and the crocodile slept.")
    found = find_notices(heard)
    assert len(found) == 1
    notice = found[0]
    assert heard[notice.first] == "this" and heard[notice.last] == "org"
    assert notice.conf >= 0.7


def test_book_text_is_not_a_notice():
    heard = words("The public were admitted to the domain of the recording studio, where volunteers "
                  "gave information to visitors about the recordings of the old city.")
    assert find_notices(heard) == []


def test_closings():
    heard = words("and so it ended. End of chapter twenty one. Chapter twenty two. End of chater ane. Chapter three.")
    found = find_closings(heard)
    assert [heard[f.first:f.last + 1] for f in found] == [
        ["end", "of", "chapter", "twenty", "one"], ["end", "of", "chater", "ane"]]
    # "end of the" is not taken out before aligning; after aligning a title word confirms it
    heard = words("End of The Crocodile, by Fyodor Dostoevsky")
    assert find_closings(heard) == []
    assert closing_at(heard, 0, frozenset({"crocodile"}))
    assert not closing_at(words("at the end of the day"), 2, frozenset({"crocodile"}))


def test_edit_alignment_pairs_misheard_words_and_skips_extra_ones():
    rec = "the old clark uh sat by the fire".split()
    text = "the old clerk sat by the warm fire".split()
    pairs = edit_alignment(rec, text, AlignParams())
    assert pairs == [(0, 0, EXACT), (1, 1, EXACT), (2, 2, SUBSTITUTED), (4, 3, EXACT), (5, 4, EXACT),
                     (6, 5, EXACT), (7, 7, EXACT)]


def test_an_edge_alignment_with_free_text_finds_the_words_that_match():
    rec = "recording by jane reader the crocodile by fyodor chapter three wide".split()
    text = "her belly karl sat through semyon chapter iii a wide".split()
    pairs = edit_alignment(rec, text, AlignParams(), free_start=True)
    assert (8, 6, EXACT) in pairs and (10, 9, EXACT) in pairs


def test_trimming_undoes_pairings_where_few_words_match():
    pairs = {t: (t, EXACT) for t in range(30)}
    pairs.update({t: (t, SUBSTITUTED) for t in range(30, 60)})
    kept = trim(pairs, AlignParams())
    assert all(t in kept for t in range(30)) and not any(t in kept for t in range(40, 60))


def _prose(n, seed):
    import random
    rng = random.Random(seed)
    vocabulary = [f"w{i}" for i in range(3000)]
    return [rng.choice(vocabulary) for _ in range(n)]


def test_locate_finds_a_clear_winner_and_reports_the_runner_up():
    text = _prose(20000, 1)
    passage = text[5000:5200]
    text[15000:15040] = passage[100:140]  # 40 words of it also appear elsewhere
    rec = list(passage)
    rec[::7] = ["x"] * len(rec[::7])  # every seventh word misheard
    regions, _ = locate(rec, TextIndex(text, 4), LocateParams())
    assert len(regions) == 1
    region = regions[0]
    assert 5000 <= region.chain.j0 <= 5010 and 5190 <= region.chain.j1 <= 5200
    assert region.rival is not None and region.rival.j0 >= 15000
    assert region.ratio < 0.3


def test_locate_finds_two_stretches_read_out_of_order_and_nothing_in_unrelated_words():
    text = _prose(20000, 2)
    rec = text[9000:9300] + _prose(300, 3) + text[2000:2300]
    regions, _ = locate(rec, TextIndex(text, 4), LocateParams())
    assert [(r.chain.j0, r.chain.i0) for r in regions] == [(9000, 0), (2000, 600)]


def test_align_region_does_not_pair_across_a_stretch_of_other_words():
    text = _prose(2000, 4)
    rec = text[100:400] + _prose(200, 5)
    regions, _ = locate(rec, TextIndex(text, 4), LocateParams())
    chain = regions[0].chain
    _, pairs = align_region(rec, text, chain.anchors, 4, 0, len(rec), 0, len(text))
    assert all(r < 300 for r, _ in pairs.values())
    assert min(pairs) == 100 and max(pairs) == 399


def test_lines_before_a_region_that_nobody_read_are_not_placed():
    # survey fault M1: two contents lines, then "CHAPTER I" (heard as "chapter one", the first word
    # not paired), then the text. Only the sentence holding the first paired word is extended
    # back to its first word; the contents lines before it are not placed at the announcement.
    from libretto_tools.heard import HeardWord
    from libretto_tools.match import Edition, Params, _place_sentences

    norms = ["xxii", "xxiii", "chapter", "one", "it", "was", "a", "dark", "and", "stormy", "night"]
    spans = [(0, 1), (1, 2), (2, 4), (4, 11)]
    data = {"words": [{"norm": w, "sentence": next(i for i, (a, b) in enumerate(spans) if a <= t < b)}
                      for t, w in enumerate(norms)],
            "sentences": [{"first_word": a, "last_word": b - 1} for a, b in spans], "chapters": []}
    edition = Edition(data, 4)
    heard = [HeardWord(w, 20_000 + 400 * i, 20_350 + 400 * i, 0, True) for i, w in enumerate(norms[3:])]
    pairs = {t: (t - 3, EXACT) for t in range(3, 11)}
    placed = _place_sentences(pairs, list(range(len(heard))), heard, edition, Params())
    assert [p.sid for p in placed] == [2, 3]
    assert placed[0].start == 20_000 - Params().match.word_ms
    # with nothing of the heading paired, the chapter's own heading is still placed; the contents
    # lines (an `other` block of the front matter) are not
    data["blocks"] = [{"kind": "other", "chapter": None}, {"kind": "heading", "chapter": 0},
                      {"kind": "paragraph", "chapter": 0}]
    data["chapters"] = [{"title": "CHAPTER I", "start": 10, "end": 100, "level": 1}]
    for sid, block in enumerate([0, 0, 1, 2]):
        data["sentences"][sid]["block"] = block
    edition = Edition(data, 4)
    heard = heard[1:]
    pairs = {t: (t - 4, EXACT) for t in range(4, 11)}
    placed = _place_sentences(pairs, list(range(len(heard))), heard, edition, Params())
    assert [p.sid for p in placed] == [2, 3]


def test_a_long_stretch_of_audio_whose_sentences_were_not_placed_is_found():
    # sentences 4 and 5 lie between 3 and 6 in the text, and 20 s of audio between them
    from libretto_tools.match import Placed, unplaced_holes

    placed = [Placed(3, 1000, 1.0, 0, end=5000), Placed(6, 25000, 1.0, 0, end=30000),
              Placed(7, 30000, 1.0, 0, end=33000), Placed(9, 36000, 1.0, 0, end=40000)]
    assert unplaced_holes(placed, 10_000) == [(4, 5, 5000, 25000)]
    assert unplaced_holes(placed, 2_000) == [(4, 5, 5000, 25000), (8, 8, 33000, 36000)]


def test_sentences_whose_first_words_the_recogniser_gives_the_same_time_are_both_kept():
    # "My dear! I will fly at once": the recogniser timed "my", "dear" and "i" at one instant
    from libretto_tools.match import Placed, _monotone

    kept = _monotone([Placed(1, 1000, 1.0, 1000), Placed(2, 1000, 1.0, 5000), Placed(3, 6000, 1.0, 9000)])
    assert [(p.sid, p.start) for p in kept] == [(1, 1000), (2, 1001), (3, 6000)]
    # a sentence that starts before the one before it still gives way to the surer of the two
    kept = _monotone([Placed(1, 1000, 0.5, 1000), Placed(2, 900, 1.0, 5000)])
    assert [p.sid for p in kept] == [2]
