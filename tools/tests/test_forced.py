"""Method C without the model: spoken forms, sure points and stretches, mapping alignments to
words and sentences, the confidence, and a whole recording matched with synthetic emissions."""
from __future__ import annotations

import json
import math
import os
from pathlib import Path

import pytest

from support_forced import VOCAB, SyntheticSource, rows_for
from support_match import Noise, make_book, sentence_errors, share_within, write_scenario

from libretto_tools import ctc, forced, match
from libretto_tools.align import EXACT, SUBSTITUTED
from libretto_tools.heard import HeardWord
from libretto_tools.forced import ForcedParams, Stretch

# --- what the model should hear ---------------------------------------------------------------


@pytest.mark.parametrize("raw, heading, expected", [
    ("Mr", False, "mister"),
    ("don't", False, "don't"),
    ("don’t", False, "don't"),
    ("1865", False, "eighteen sixty five"),
    ("12", False, "twelve"),
    ("300", False, "three hundred"),
    ("IV", True, "four"),
    ("I", True, "one"),
    ("I", False, "i"),
    ("IV", False, "iv"),
    ("café", False, "cafe"),
    ("Ohé", False, "ohe"),
    ("Œuvre", False, "oeuvre"),
    ("Straße", False, "strasse"),
    ("中", False, ""),
])
def test_the_spoken_form_of_a_word(raw, heading, expected):
    assert forced.spoken_form(raw, heading) == expected


def test_spoken_words_become_model_tokens():
    edition = {"text": "CHAPTER IV\n\nMr Smith said 1865 中.", "blocks": [
        {"kind": "heading", "start": 0, "end": 10, "chapter": None},
        {"kind": "paragraph", "start": 12, "end": 34, "chapter": None}],
        "sentences": [{"start": 0, "end": 10, "block": 0, "first_word": 0, "last_word": 1},
                      {"start": 12, "end": 34, "block": 1, "first_word": 2, "last_word": 6}],
        "words": [{"start": 0, "end": 7, "sentence": 0}, {"start": 8, "end": 10, "sentence": 0},
                  {"start": 12, "end": 14, "sentence": 1}, {"start": 15, "end": 20, "sentence": 1},
                  {"start": 21, "end": 25, "sentence": 1}, {"start": 26, "end": 30, "sentence": 1},
                  {"start": 31, "end": 32, "sentence": 1}]}
    spoken = forced.SpokenText(edition)
    assert spoken.forms == ["chapter", "four", "mister", "smith", "said", "eighteen sixty five", ""]
    assert spoken.tokens(1, VOCAB) == [VOCAB[c] for c in "FOUR"]
    assert spoken.tokens(5, VOCAB).count(VOCAB["|"]) == 2
    assert spoken.tokens(6, VOCAB) == [ctc.STAR]


# --- sure points and stretches ----------------------------------------------------------------


def exact_pairs(text_words, offset=0, skip=()):
    """Text word t paired exactly with recognised word t + offset, except ``skip``."""
    return {t: (t + offset, EXACT) for t in text_words if t not in skip}


def test_sure_runs_need_consecutive_exact_matches():
    pairs = exact_pairs(range(0, 20), skip={5, 12})
    pairs[8] = (8, SUBSTITUTED)
    pairs[16] = (99, EXACT)  # matched, but not by the next recognised word
    assert forced.sure_runs(pairs, 0, 19, 3) == [(0, 4), (9, 11), (13, 15), (17, 19)]
    assert forced.sure_runs(pairs, 0, 19, 4) == [(0, 4)]


def test_cuts_are_spaced_and_stay_off_the_ends():
    runs = [(t, t + 2) for t in range(0, 300, 10)]
    p = ForcedParams(min_words=15, target_words=45)
    cuts = forced.choose_cuts(runs, 0, 299, p)
    starts = [c[0] for c in cuts]
    assert starts[0] >= 15 and cuts[-1][1] < 299
    gaps = [b - a for a, b in zip([0] + starts, starts)]
    assert all(15 <= g <= 45 for g in gaps)


def test_a_long_gap_without_sure_points_is_one_stretch():
    runs = [(20, 23), (400, 403)]
    cuts = forced.choose_cuts(runs, 0, 500, ForcedParams())
    assert cuts == [(21, 23), (400, 402)]


def test_stretches_keep_every_word_once_and_cover_their_audio():
    pairs = exact_pairs(range(10, 290))
    times = {t: (t * 400, t * 400 + 300) for t in range(300)}
    p = ForcedParams()
    stretches = forced.cut_stretches(5, 295, pairs, lambda t: times[t], 200_000, p)
    kept = [t for s in stretches for t in range(s.keep_first, s.keep_last + 1)]
    assert kept == list(range(5, 296))
    for x, s in enumerate(stretches):
        assert s.first <= s.keep_first <= s.keep_last <= s.last
        if x:  # one piece of context before the kept words, and the next sure point after them
            assert s.first == stretches[x - 1].keep_first
        if x + 1 < len(stretches):
            assert s.last > s.keep_last
        first_paired = max(s.first, 10)
        last_paired = min(s.last, 289)
        assert s.start_ms <= max(0, times[first_paired][0] - (first_paired - s.first) * p.word_ms - p.pad_ms)
        assert s.end_ms >= min(200_000, times[last_paired][1] + p.pad_ms)
    assert stretches[0].start_ms == max(0, times[10][0] - 5 * p.word_ms - p.pad_ms)


def test_without_context_stretches_start_at_their_cut():
    pairs = exact_pairs(range(0, 200))
    stretches = forced.cut_stretches(0, 199, pairs, lambda t: (t * 400, t * 400 + 300), 100_000,
                                     ForcedParams(context_pieces=0))
    assert all(s.first == s.keep_first for s in stretches)


# --- aligning a stretch and placing sentences -------------------------------------------------


WORDS = ["the", "old", "clerk", "sat", "down", "and", "wept", "a", "storm", "came", "over", "the", "hill"]


def toy_edition(words, sentence_sizes):
    """An edition of one paragraph; ``sentence_sizes`` words per sentence."""
    text, spans = "", []
    for w in words:
        if text:
            text += " "
        spans.append((len(text), len(text) + len(w)))
        text += w
    sentences, out_words, t = [], [], 0
    for sid, size in enumerate(sentence_sizes):
        sentences.append({"start": spans[t][0], "end": spans[t + size - 1][1], "block": 0,
                          "first_word": t, "last_word": t + size - 1})
        for q in range(t, t + size):
            out_words.append({"start": spans[q][0], "end": spans[q][1], "norm": words[q], "sentence": sid})
        t += size
    return {"text": text, "blocks": [{"kind": "paragraph", "start": 0, "end": len(text), "chapter": None}],
            "sentences": sentences, "words": out_words}


def timeline(words, start=1000, word=400, pause=100, gaps=None):
    """(word, start, end) for words said one after another; ``gaps`` adds silence before word i."""
    gaps = gaps or {}
    out, t = [], start
    for i, w in enumerate(words):
        t += gaps.get(i, 0)
        out.append((w, t, t + word))
        t += word + pause
    return out


def test_an_aligned_stretch_gives_word_times_and_scores():
    edition = toy_edition(WORDS, [7, 6])
    spoken = forced.SpokenText(edition)
    said = timeline(WORDS, gaps={7: 800})
    rows = rows_for(said, 9000, 20)
    stretch = Stretch(0, 12, 0, 12, 0, 9000)
    result = forced.align_stretch(stretch, list(range(13)), rows, spoken, VOCAB, 0, 1, 20, ForcedParams())
    assert result.ok
    for t, (_, start, _) in enumerate(said):
        assert abs(result.words[t].start_ms - start) <= 20
        assert result.words[t].score > -0.2
    assert result.path_score < 0


def test_the_confidence_separates_right_text_from_wrong_text():
    p = ForcedParams()
    right = toy_edition(WORDS, [7, 6])
    wrong = toy_edition(["many", "years", "ago", "in", "a", "far", "kingdom", "lived", "queen", "mab",
                         "quietly", "with", "jugs"], [7, 6])
    said = timeline(WORDS)
    rows = rows_for(said, 8000, 20)
    stretch = Stretch(0, 12, 0, 12, 0, 8000)
    confs = {}
    for label, edition in (("right", right), ("wrong", wrong)):
        spoken = forced.SpokenText(edition)
        result = forced.align_stretch(stretch, list(range(13)), rows, spoken, VOCAB, 0, 1, 20, p)
        confs[label] = [forced.sentence_conf(forced.sentence_score(
            [result.words[t] for t in range(s["first_word"], s["last_word"] + 1)], p), p) for s in edition["sentences"]]
    assert min(confs["right"]) > 0.8
    assert max(confs["wrong"]) < 0.1


def test_sentence_conf_is_a_monotone_map_into_0_1():
    p = ForcedParams()
    values = [forced.sentence_conf(s, p) for s in (0.0, -0.1, -0.5, -2.0, -10.0, -math.inf)]
    assert values[0] == 1.0 and values[-1] == 0.0
    assert values == sorted(values, reverse=True)


def placed(sid, start, conf=0.9, est_end=None):
    return match.Placed(sid, start, conf, est_end or start + 1000)


def heard_for(said, offset_ms=0):
    from libretto_tools.heard import HeardWord

    return [HeardWord(w, s + offset_ms, e + offset_ms, 0, True) for w, s, e in said]


def test_a_sentence_that_was_not_read_is_taken_out_and_its_neighbours_realigned():
    # three sentences in the text; the reader skips the middle one
    words = WORDS[:7] + ["many", "years", "ago", "lived", "queen", "mab"] + WORDS[7:]
    edition = toy_edition(words, [7, 6, 6])
    spoken = forced.SpokenText(edition)
    said_words = WORDS  # sentences 0 and 2 only
    said = timeline(said_words, gaps={7: 600})
    rows = rows_for(said, 9000, 20)
    heard = heard_for(said)
    # the recognition pass paired the read words exactly; nothing for the skipped sentence
    text_index = list(range(7)) + list(range(13, 19))
    pairs = {t: (r, EXACT) for r, t in enumerate(text_index)}
    book_idx = list(range(len(heard)))
    sentences = [placed(0, said[0][1]), placed(1, 3500, 0.4), placed(2, said[7][1])]
    p = ForcedParams(min_words=3, target_words=6)
    refined, results, dropped = forced.refine_region(
        sentences, pairs, book_idx, heard, [], edition, spoken, rows, VOCAB, 0, 1, 20, 9000, p)
    assert dropped == [1]
    by_sid = {r.sid: r for r in refined}
    assert set(by_sid) == {0, 2}
    assert abs(by_sid[2].start - said[7][1]) <= 40
    assert by_sid[2].conf > 0.8 and by_sid[2].aligned


MIDDLE = ["many", "years", "ago", "in", "a", "far", "green", "kingdom", "lived", "queen", "mab"]


def skipped_scenario(said_middle):
    """Three sentences; the reader says only the words ``said_middle`` of the middle one (a
    suffix of ``MIDDLE``, or nothing). The recognition pass paired the first and last sentences
    exactly and placed the middle one by interpolation. The model hears clearly, as the real one
    does: a letter squeezed into a pause costs about ten."""
    words = WORDS[:7] + MIDDLE + WORDS[7:]
    n = len(MIDDLE)
    edition = toy_edition(words, [7, n, 6])
    spoken = forced.SpokenText(edition)
    said_words = WORDS[:7] + said_middle + WORDS[7:]
    said = timeline(said_words, gaps={7: 600})
    rows = rows_for(said, 10000, 20, p=0.9995)
    heard = heard_for([x for i, x in enumerate(said) if i < 7 or i >= 7 + len(said_middle)])
    text_index = list(range(7)) + list(range(7 + n, 13 + n))
    pairs = {t: (r, EXACT) for r, t in enumerate(text_index)}
    sentences = [placed(0, said[0][1]), placed(1, 3500, 0.4), placed(2, said[7 + len(said_middle)][1])]
    p = ForcedParams(min_words=3, target_words=6)
    notes: list = []
    refined, _, dropped = forced.refine_region(
        sentences, pairs, list(range(len(heard))), heard, [], edition, spoken, rows, VOCAB, 0, 1, 20, 10000, p,
        notes=notes)
    return said, refined, dropped, notes


def test_a_dropped_sentence_is_reported_with_its_scores_and_the_audio_it_leaves():
    said, refined, dropped, notes = skipped_scenario([])
    assert dropped == [1]
    [note] = [n for n in notes if n["kind"] == "dropped"]
    assert note["sentence"] == 1
    assert note["gain"] > note["needed"] > 0 and 0 <= note["conf"] < 0.3 and note["tokens"] > 0
    # the audio left between the neighbours: the pause, where the model heard nothing
    gap_start, gap_end = note["gap_ms"]
    assert abs(gap_start - said[6][2]) <= 120 and abs(gap_end - said[7][1]) <= 60
    assert note["heard"] == ""


def test_a_sentence_read_only_in_part_is_kept_from_the_words_read():
    # "the communal holding of land is poison, is ruin" said as "is poison, is ruin"
    said, refined, dropped, notes = skipped_scenario(["lived", "queen", "mab"])
    assert dropped == []
    by_sid = {r.sid: r for r in refined}
    assert set(by_sid) == {0, 1, 2}
    assert abs(by_sid[1].start - said[7][1]) <= 40  # where "lived" is heard
    assert by_sid[1].aligned and by_sid[1].read_words == (15, 17)
    assert abs(by_sid[2].start - said[10][1]) <= 40
    [note] = [n for n in notes if n["kind"] == "partly_read"]
    assert note["sentence"] == 1 and note["read_words"] == [15, 17]


def test_a_single_short_word_in_a_pause_does_not_save_a_skipped_sentence():
    # only "queen" is said: too little to call the sentence read
    said, refined, dropped, notes = skipped_scenario(["queen"])
    assert dropped == [1]
    assert [n["kind"] for n in notes] == ["dropped"]
    assert notes[0]["heard"] == "QUEEN"


@pytest.mark.parametrize("heading_paired", [True, False])
def test_a_heading_read_before_the_notice_is_found_where_it_was_said(heading_paired):
    # "Chapter 20. [This is a LibriVox recording ...] I sat one evening ...": the heading is said,
    # then 20 s of notice no text stands for, then the chapter. Squeezed against the chapter's
    # first words it scores badly and the drop rule takes it out; alone, it is found at 0.7 s.
    # The recognition pass may have heard it inside the notice and paired nothing of it, so that
    # its stretch of audio begins only a little before the chapter's first words.
    text = ["chapter", "20"] + WORDS[:7]
    edition = toy_edition(text, [2, 7])
    edition["blocks"] = [{"kind": "heading", "start": 0, "end": 10, "chapter": None},
                         {"kind": "paragraph", "start": 11, "end": len(edition["text"]), "chapter": None}]
    edition["sentences"][1]["block"] = 1
    spoken = forced.SpokenText(edition)
    notice = [(w, 2000 + 600 * i, 2400 + 600 * i) for i, w in
              enumerate("this is a librivox recording all librivox recordings are in the public domain for more "
                        "information or to volunteer please visit librivox org recording by".split())]
    said = [("chapter", 700, 1100), ("twenty", 1150, 1500)] + notice + timeline(WORDS[:7], start=21000)
    rows = rows_for(said, 26000, 20, p=0.9995)
    heard = [HeardWord("chapter", 700, 13000, 0, True)] + heard_for(said[-7:])
    pairs = {0: (0, EXACT), **{t: (t - 1, EXACT) for t in range(2, 9)}}
    if not heading_paired:
        heard = heard[1:]
        pairs = {t: (t - 2, EXACT) for t in range(2, 9)}
    sentences = [placed(0, 700 if heading_paired else 20300, 0.7), placed(1, 21000)]
    notes: list = []
    refined, _, dropped = forced.refine_region(
        sentences, pairs, list(range(len(heard))), heard, [], edition, spoken, rows, VOCAB, 0, 1, 20, 26000,
        ForcedParams(min_words=3, target_words=6), notes=notes)
    assert dropped == []
    by_sid = {r.sid: r for r in refined}
    assert abs(by_sid[0].start - 700) <= 40 and by_sid[0].aligned
    assert abs(by_sid[1].start - 21000) <= 40
    [note] = notes
    assert note["kind"] == "read_apart" and note["sentence"] == 0 and note["apart_conf"] >= 0.6


def test_a_read_sentence_with_a_low_score_is_kept():
    # the sentence is read, but the model hears it badly: removing it would cost more
    edition = toy_edition(WORDS, [7, 6])
    spoken = forced.SpokenText(edition)
    said = timeline(WORDS, gaps={7: 600})
    rows = rows_for(said, 9000, 20)
    for f in range(said[7][1] // 20, said[9][2] // 20):  # blur the first three words of sentence 1
        rows[f] = [math.log(1 / len(VOCAB))] * len(VOCAB)
    heard = heard_for(said)
    pairs = {t: (t, EXACT) for t in range(7)}
    sentences = [placed(0, said[0][1]), placed(1, said[7][1], 0.5)]
    p = ForcedParams(min_words=3, target_words=6)
    refined, _, dropped = forced.refine_region(
        sentences, pairs, list(range(13)), heard, [], edition, spoken, rows, VOCAB, 0, 1, 20, 9000, p)
    assert dropped == []
    assert [r.sid for r in refined] == [0, 1]


def test_a_sentence_no_stretch_could_align_keeps_its_recognition_time():
    edition = toy_edition(WORDS, [7, 6])
    spoken = forced.SpokenText(edition)
    said = timeline(WORDS)
    rows = rows_for(said, 8000, 20)
    heard = heard_for(said)
    pairs = {t: (t, EXACT) for t in range(13)}
    sentences = [placed(0, 1000, 0.9), placed(1, 4500, 0.8)]
    p = ForcedParams(max_stretch_ms=100)  # every stretch is too long to align
    refined, results, _ = forced.refine_region(
        sentences, pairs, list(range(13)), heard, [], edition, spoken, rows, VOCAB, 0, 1, 20, 8000, p)
    assert all(not r.ok for r in results)
    assert [(r.sid, r.start, r.conf, r.aligned) for r in refined] == [(0, 1000, 0.45, False), (1, 4500, 0.4, False)]


def test_a_stretch_cut_into_its_first_word_is_given_more_audio():
    edition = toy_edition(WORDS, [7, 6])
    spoken = forced.SpokenText(edition)
    said = timeline(WORDS, start=4000)
    rows = rows_for(said, 12000, 20)
    tight = Stretch(0, 12, 0, 12, 4100, 12000)  # starts after "the" began
    p = ForcedParams()
    stretch, result = forced.align_widening(tight, list(range(13)), rows, spoken, VOCAB, 0, 1, 20, 12000, p)
    assert stretch.start_ms == 4100 - p.widen_ms
    assert abs(result.words[0].start_ms - 4000) <= 20
    # a stretch with room on both sides is left alone
    roomy = Stretch(0, 12, 0, 12, 2000, 12000)
    assert forced.align_widening(roomy, list(range(13)), rows, spoken, VOCAB, 0, 1, 20, 12000, p)[0] == roomy


def test_a_short_sentence_heard_badly_is_not_dropped_for_a_small_gain():
    # "hm" is read, but the model hears only a smear: removing it gains a little, not enough
    words = WORDS[:7] + ["hm"] + WORDS[7:]
    edition = toy_edition(words, [7, 1, 6])
    spoken = forced.SpokenText(edition)
    said = timeline(WORDS[:7]) + [("hm", 4600, 4900)] + [(w, s + 1000, e + 1000) for w, s, e in timeline(WORDS[7:], start=4600)]
    rows = rows_for(said, 11000, 20)
    for f in range(4600 // 20, 4900 // 20):  # nothing clear in the "hm"
        rows[f] = [math.log(0.5)] + [math.log(0.5 / (len(VOCAB) - 1))] * (len(VOCAB) - 1)
    heard = heard_for([x for x in said if x[0] != "hm"])
    pairs = {t: (t if t < 7 else t - 1, EXACT) for t in range(14) if t != 7}
    sentences = [placed(0, said[0][1]), placed(1, 4600, 0.3), placed(2, said[8][1])]
    p = ForcedParams(min_words=3, target_words=6)
    refined, _, dropped = forced.refine_region(
        sentences, pairs, list(range(13)), heard, [], edition, spoken, rows, VOCAB, 0, 1, 20, 11000, p)
    assert dropped == []
    assert [r.sid for r in refined] == [0, 1, 2]


def test_the_model_files_are_checked_against_their_pinned_checksums(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    model = {**forced.MODEL, "files": {"vocab.json": {"sha256": "0" * 64}}}
    with pytest.raises(forced.ForcedError, match="missing"):
        forced.check_model(model)
    path = forced.model_dir(model) / "vocab.json"
    path.parent.mkdir(parents=True)
    path.write_text("{}")
    with pytest.raises(forced.ForcedError, match="checksum"):
        forced.check_model(model)
    import hashlib
    good = {**model, "files": {"vocab.json": {"sha256": hashlib.sha256(b"{}").hexdigest()}}}
    assert forced.check_model(good) == path.parent


def test_the_pinned_model_names_its_revision_and_checksums():
    assert len(forced.MODEL["revision"]) == 40
    assert all(len(f["sha256"]) == 64 for f in forced.MODEL["files"].values())
    assert "model.safetensors" in forced.MODEL["files"]


def test_covered_text_loses_the_words_of_dropped_sentences():
    ws = [0, 0, 1, 1, 1, 2, 2, 3]
    assert forced.without_sentences([(0, 7)], {1}, ws) == [(0, 1), (5, 7)]
    assert forced.without_sentences([(0, 4), (5, 7)], {2, 3}, ws) == [(0, 4)]


# --- a whole recording ------------------------------------------------------------------------


def small_plan(book):
    c = {n: book.chapter_uids(1, n) for n in range(0, 3)}
    return [("01_crocodile", [("notice", 1), ("text", c[0] + c[1]), ("closing", "End of chapter one.")]),
            ("02_crocodile", [("notice", 2), ("text", c[2]), ("other", "a remark the reader makes about the weather today")])]


@pytest.fixture(scope="module")
def small(tmp_path_factory):
    book = make_book(11, chapters_per_story=(2, 2, 2), sentences_per_chapter=(12, 16))
    return write_scenario(tmp_path_factory.mktemp("forced"), seed=11, noise=Noise(wer=0.15), book=book,
                          plan=small_plan(book))


def run_method(scenario, method, source=None, first_pass=None):
    out = scenario.data_dir / f"timing-{method}{first_pass or ''}.json"
    old = os.environ.get("LIBRETTO_DATA")
    os.environ["LIBRETTO_DATA"] = str(scenario.data_dir)
    try:
        match.run(str(scenario.librivox_id), method, "test", out=out, source=source, first=first_pass)
    finally:
        if old is None:
            del os.environ["LIBRETTO_DATA"]
        else:
            os.environ["LIBRETTO_DATA"] = old
    return json.loads(out.read_text(encoding="utf-8"))


@pytest.fixture(scope="module")
def small_c(small):
    source = SyntheticSource({t.name: t for t in small.files})
    return run_method(small, "C", source)


def test_method_c_writes_a_timing_file_that_follows_the_format(small, small_c):
    timing = small_c
    assert timing["format"] == 1 and timing["method"] == "C"
    aligner = timing["config"]["aligner"]
    assert aligner["model"]["name"] == "synthetic" and aligner["first_pass"] == ["B"]
    assert set(aligner["params"]) == set(forced.params_dict(ForcedParams()))
    seen = set()
    for entry in timing["files"]:
        sentences = entry["sentences"]
        for a, b in zip(sentences, sentences[1:]):
            assert a["start_ms"] < a["end_ms"] <= b["start_ms"]
        for s in sentences:
            assert 0 <= s["conf"] <= 1 and isinstance(s["aligned"], bool)
            assert s["id"] not in seen
            seen.add(s["id"])
        assert "forced" in entry and entry["forced"]["failed_stretches"] == 0
    assert timing["accepted"], timing["reasons"]
    assert "run" in timing


def test_method_c_places_sentence_starts_closer_than_a_and_b(small, small_c):
    errors_c, _ = sentence_errors(small, small_c)
    errors_b, _ = sentence_errors(small, run_method(small, "B"))
    assert share_within(errors_c, 0.2) >= 0.95
    assert share_within(errors_c, 0.05) > share_within(errors_b, 0.05)
    assert sorted(errors_c)[len(errors_c) // 2] < sorted(errors_b)[len(errors_b) // 2]


def test_method_c_keeps_what_the_recognition_pass_decided(small, small_c):
    timing_b = run_method(small, "B")
    for fc, fb in zip(small_c["files"], timing_b["files"]):
        assert fc["state"] == fb["state"]
        assert fc["proposed_skips"] and len(fc["proposed_skips"]) == len(fb["proposed_skips"])
        assert {s["id"] for s in fc["sentences"]} == {s["id"] for s in fb["sentences"]}
    assert small_c["unread"] == timing_b["unread"]


def test_method_c_can_start_from_phrase_times_when_the_recognition_has_token_times(small, small_c):
    assert small_c["config"]["aligner"]["first_pass"] == ["B"]
    timing_a = run_method(small, "A")
    from_a = run_method(small, "C", SyntheticSource({t.name: t for t in small.files}), first_pass="A")
    assert from_a["config"]["aligner"]["first_pass"] == ["A"]
    for fc, fa in zip(from_a["files"], timing_a["files"]):
        assert fc["state"] == fa["state"]
        assert {s["id"] for s in fc["sentences"]} <= {s["id"] for s in fa["sentences"]}
    errors, _ = sentence_errors(small, from_a)
    assert share_within(errors, 0.2) >= 0.95


def test_method_c_without_its_dependencies_says_how_to_install_them(small, monkeypatch):
    monkeypatch.setattr(forced, "dependencies_available", lambda: False)
    with pytest.raises(match.MatchError, match=r"\[align\]"):
        run_method(small, "C")


def test_method_c_on_the_command_line_needs_an_aligner():
    with pytest.raises(match.MatchError):
        match.match_recording({"files": []}, [], {"words": [], "sentences": [], "chapters": []}, "C")


class CountingEmitter:
    """Stands in for the acoustic model: rows from the PCM's length, and a count of the calls."""
    vocab, blank, delimiter, frame_ms = VOCAB, 0, 1, 20

    def __init__(self, window_ms=30_000):
        self.calls = 0
        self.window_ms = window_ms

    def emissions(self, pcm):
        import numpy as np

        self.calls += 1
        return np.full((len(pcm) // 640, len(VOCAB)), -1.0, dtype=np.float32)

    def identity(self):
        return {"name": "fake", "revision": "f" * 40, "window_ms": self.window_ms, "context_ms": 2000}


def test_emissions_are_computed_once_per_audio_and_model_when_a_cache_is_given(tmp_path, monkeypatch):
    pytest.importorskip("numpy")
    import hashlib

    from libretto_tools import audio

    body = b"not really mp3"
    (tmp_path / "a.mp3").write_bytes(body)
    entry = {"name": "a.mp3", "sha1": hashlib.sha1(body).hexdigest()}
    monkeypatch.setattr(audio, "decode", lambda path: audio.Decoded(b"\0" * 64000, 16000, 1, 32000))
    emitter = CountingEmitter()
    first = forced.AudioSource(tmp_path, emitter, cache_dir=tmp_path / "cache").emissions(entry)
    again = forced.AudioSource(tmp_path, emitter, cache_dir=tmp_path / "cache").emissions(entry)
    assert emitter.calls == 1 and first.shape == again.shape == (100, len(VOCAB))
    # another model setting, or no cache, computes them again
    other = CountingEmitter(window_ms=10_000)
    forced.AudioSource(tmp_path, other, cache_dir=tmp_path / "cache").emissions(entry)
    forced.AudioSource(tmp_path, emitter).emissions(entry)
    assert emitter.calls == 2 and other.calls == 1
