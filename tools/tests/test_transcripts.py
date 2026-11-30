import json

import pytest

from libretto_tools import transcripts as tr
from libretto_tools.score_measures import word_error_rate


def seg(a, b, text):
    return {"start_ms": a, "end_ms": b, "text": text}


# --- recognised words ---

def test_recognised_words_keep_their_surface_and_spread_times():
    words = tr.recognised_words([seg(0, 3000, " Elena Ivanovna, said:"), seg(3000, 4000, "“Ivan!”")])
    assert [w.norm for w in words] == ["elena", "ivanovna", "said", "ivan"]
    assert [w.display for w in words] == ["Elena", "Ivanovna,", "said:", "“Ivan!”"]
    assert [(w.start_ms, w.end_ms) for w in words] == [(0, 1000), (1000, 2000), (2000, 3000), (3000, 4000)]
    assert [w.segment for w in words] == [0, 0, 0, 1]


def test_words_inside_a_notice_or_closing_are_left_out():
    words = tr.recognised_words([seg(0, 4000, "This is a LibriVox recording."), seg(4000, 6000, "One two"),
                                 seg(6000, 8000, "End of chapter")])
    kept = tr.drop_ranges(words, [(0, 4000), (6000, 9000)])
    assert [w.norm for w in kept] == ["one", "two"]
    # a word is dropped when its middle lies in a range
    kept = tr.drop_ranges(words, [(0, 4600)])
    assert [w.norm for w in kept] == ["two", "end", "of", "chapter"]


def test_excluded_ranges_are_notices_and_closings_only():
    entry = {"audio_without_text": [
        {"start_ms": 0, "end_ms": 16000, "kind": "notice", "conf": 0.9},
        {"start_ms": 16000, "end_ms": 26000, "kind": "other", "conf": 0.2},
        {"start_ms": 900000, "end_ms": 910000, "kind": "closing", "conf": 1.0},
    ]}
    assert tr.excluded_ranges(entry) == [(0, 16000, "notice"), (900000, 910000, "closing")]


# --- alignment and word error rate ---

def test_alignment_counts_hand_computed_edits():
    ref = "the crocodile swallowed ivan matveitch whole".split()
    hyp = "the crocodile swallowed even mat vich whole".split()
    ops = tr.align(ref, hyp)
    # ivan -> even, matveitch -> mat, + vich: three edits over six book words
    assert tr.edit_count(ops) == 3
    assert tr.edit_count(ops) == word_error_rate(ref, hyp)
    assert [o for o in ops if o[0] != "eq"] == [("sub", 3, 3), ("sub", 4, 4), ("ins", None, 5)]


def test_alignment_of_deletions_and_insertions():
    ref = "a b c d e".split()
    hyp = "a x b d e e".split()
    ops = tr.align(ref, hyp)
    assert tr.edit_count(ops) == word_error_rate(ref, hyp) == 3
    # every reference and every hypothesis index appears once, in order
    assert [o[1] for o in ops if o[1] is not None] == list(range(5))
    assert [o[2] for o in ops if o[2] is not None] == list(range(6))


def test_anchored_alignment_matches_the_exact_count_on_long_input():
    import random
    rng = random.Random(4)
    vocab = "the a of and crocodile ivan elena german said he she it was in".split()
    ref = [rng.choice(vocab) for _ in range(600)]
    hyp = list(ref)
    for _ in range(40):
        i = rng.randrange(len(hyp))
        kind = rng.choice("sdi")
        if kind == "s":
            hyp[i] = "zz"
        elif kind == "d":
            del hyp[i]
        else:
            hyp.insert(i, "yy")
    hyp[100:100] = ["loop"] * 30  # an invented stretch
    del hyp[400:420]              # a dropped stretch
    ops = tr.align(ref, hyp)
    assert tr.edit_count(ops) == word_error_rate(ref, hyp)


def test_word_error_rate_by_file_and_total():
    result = tr.wer_summary([(10, 2), (30, 3)])
    assert result == {"book_words": 40, "edits": 5, "wer": 0.125}


# --- names ---

EDITION_TEXT = "THE CROCODILE\n\nIvan Matveitch went. Then Ivan saw the crocodile. Then Elena saw Ivan. The Crocodile ate."


def _edition(text=EDITION_TEXT):
    import re
    words, sentences = [], []
    blocks = [{"kind": "heading", "start": 0, "end": 13, "chapter": None},
              {"kind": "paragraph", "start": 15, "end": len(text), "chapter": None}]
    spans = [(0, 13, 0)] + [(m.start() + 15, m.end() + 15, 1) for m in re.finditer(r"[^.]+\.", text[15:])]
    for s, (a, b, block) in enumerate(spans):
        a += len(text[a:b]) - len(text[a:b].lstrip())
        first = len(words)
        for m in re.finditer(r"\w+", text[a:b]):
            words.append({"start": a + m.start(), "end": a + m.end(), "norm": m.group().lower(), "sentence": s})
        sentences.append({"start": a, "end": b, "block": block, "first_word": first, "last_word": len(words) - 1})
    return {"text": text, "blocks": blocks, "sentences": sentences, "words": words}


def test_name_candidates_are_capitalised_words_not_at_sentence_start_and_never_lower_case():
    edition = _edition()
    # Ivan: twice inside a sentence; Elena: once; Crocodile: also written lower case; headings ignored
    assert tr.name_candidates(edition, 0, len(edition["sentences"]) - 1, min_count=2) == ["ivan"]
    assert tr.name_candidates(edition, 0, len(edition["sentences"]) - 1, min_count=1) == ["ivan", "matveitch", "elena"]


def test_name_variants_count_distinct_spellings_with_neighbouring_insertions():
    ref = "then ivan saw elena ivanovna said ivan to elena ivanovna".split()
    hyp = "then even saw elena even ovena said ivan to elena".split()
    variants = tr.name_variants(tr.align(ref, hyp), ref, hyp, ["ivan", "elena", "ivanovna"])
    assert variants["ivan"]["occurrences"] == 2
    assert variants["ivan"]["spellings"] == {"even": 1, "ivan": 1}
    assert variants["ivan"]["correct"] == 1
    assert variants["elena"]["spellings"] == {"elena": 2}
    assert variants["ivanovna"]["spellings"] == {"even ovena": 1, "(missing)": 1}
    assert variants["ivanovna"]["distinct"] == 2


# --- numbers ---

def test_number_errors_count_book_numbers_and_digit_forms():
    ref = "on the thirteenth of january 1865 at half past twelve two men".split()
    hyp = "on the 13th of january 1865 at half past 12 to men".split()
    result = tr.number_errors(tr.align(ref, hyp), ref, hyp)
    assert result["book_numbers"] == 4          # thirteenth, 1865, twelve, two
    assert result["correct"] == 1               # 1865
    assert result["as_digits"] == 2             # thirteenth -> 13th, twelve -> 12
    assert result["substitutions"] == {"thirteenth -> 13th": 1, "twelve -> 12": 1, "two -> to": 1}


# --- stretches and repeats ---

def test_dropped_and_invented_stretches():
    ref = [f"w{i}" for i in range(30)]
    hyp = ref[:5] + ref[12:20] + ["la"] * 6 + ref[20:]
    times = [i * 1000 for i in range(len(hyp))]
    result = tr.stretches(tr.align(ref, hyp), ref, hyp, times, min_words=5)
    assert [(s["words"], s["at_ms"]) for s in result["dropped"]] == [(7, 4000)]
    assert result["dropped"][0]["book"].startswith("w5 w6")
    assert [(s["words"], s["at_ms"]) for s in result["invented"]] == [(6, 13000)]
    assert result["dropped_words"] == 7 and result["invented_words"] == 6


def test_repeats_are_insertions_that_copy_the_words_beside_them():
    ref = "he said that it was alive and it moved".split()
    hyp = "he said that it was alive it was alive and it moved".split()
    times = [i * 10_000 for i in range(len(hyp))]  # the inserted copy spans 30 to 60 s
    result = tr.repeats(tr.align(ref, hyp), hyp, times, window_ms=120_000, near_ms=3000)
    assert result["count"] == 1 and result["words"] == 3
    assert result["items"][0]["text"] == "it was alive"
    assert result["at_joins"] == 0
    result = tr.repeats(tr.align(ref, hyp), hyp, times, window_ms=60_000, near_ms=3000)
    assert result["at_joins"] == 1
    # whole-file recognition has no window joins to compare with
    assert tr.repeats(tr.align(ref, hyp), hyp, times, window_ms=None)["at_joins"] is None


def test_wrong_stretches_cover_loops_that_replace_the_book_text():
    ref = [f"w{i}" for i in range(40)]
    loop = "i will not worry about the rest".split() * 3  # 21 words heard in place of w10..w29
    hyp = ref[:10] + loop[:11] + ["w20"] + loop[11:] + ref[30:]  # one chance match inside the loop
    starts = [i * 1000 for i in range(len(hyp))]
    ends = [s + 900 for s in starts]
    ops = tr.align(ref, hyp)
    # dropped/invented see nothing: about as many words were heard as the book has
    assert tr.stretches(ops, ref, hyp, starts)["invented"] == []
    result = tr.wrong_stretches(ops, ref, hyp, starts, ends, min_words=8, bridge=2)
    assert result["count"] == 1
    item = result["items"][0]
    assert item["at_ms"] == 10_000 and item["seconds"] == pytest.approx(21.9)
    assert item["loop"] is True and item["heard_words"] == 22
    assert result["seconds"] == pytest.approx(21.9) and result["loops"] == 1
    # short slips are not stretches
    assert tr.wrong_stretches(tr.align(ref, ref[:5] + ["x", "y"] + ref[7:]), ref, ref[:5] + ["x", "y"] + ref[7:],
                              starts, ends)["count"] == 0


def test_a_long_invented_stretch_that_does_not_loop():
    ref = "a b c d".split()
    hyp = "a b".split() + [f"n{i}" for i in range(10)] + "c d".split()
    starts = [i * 500 for i in range(len(hyp))]
    result = tr.wrong_stretches(tr.align(ref, hyp), ref, hyp, starts, [s + 500 for s in starts], min_words=8)
    assert result["count"] == 1 and result["loops"] == 0
    assert result["items"][0]["book_words"] == 0 and result["items"][0]["seconds"] == 5.0


# --- phrases ---

def test_phrase_statistics_median_and_ninetieth_percentile():
    segments = [seg(i * 10_000, i * 10_000 + (i + 1) * 1000, " ".join(["w"] * (i + 1))) for i in range(10)]
    segments.append(seg(200_000, 201_000, "..."))  # no words: not a phrase
    result = tr.phrase_stats(segments)
    assert result["count"] == 10
    assert result["seconds"] == {"median": 5.5, "p90": 9.0, "max": 10.0}
    assert result["words"] == {"median": 5.5, "p90": 9, "max": 10}
    assert result["whole_second_share"] == 1.0
    assert tr.phrase_stats([seg(0, 1500, "a"), seg(1500, 3000, "b")])["whole_second_share"] == 0.0


def test_bare_phrases_have_neither_capitals_nor_punctuation():
    segments = [seg(0, 1000, " He said, “Come here at once.”"), seg(1000, 2000, " yes indeed it can you see it"),
                seg(2000, 3000, " so it was"), seg(3000, 4000, " I think so")]
    result = tr.writing_stats(segments)
    # phrases of at least five words with no capital letter and no . , ; : ? ! mark
    assert result["bare_phrase_share"] == pytest.approx(1 / 2)
    assert result["punctuation_per_100_words"] == pytest.approx(100 * 2 / 19)


# --- cost ---

def test_cost_per_audio_hour_and_where_it_ran():
    docs = [
        {"audio": {"duration_ms": 1_800_000}, "run": {"elapsed_ms": 60_000, "cpu_ms": 30_000, "gpu_memory_mib": 3000},
         "engine": {"name": "faster-whisper", "params": {"device": "cuda", "compute_type": "float16"}}},
        {"audio": {"duration_ms": 1_800_000}, "run": {"elapsed_ms": 30_000, "cpu_ms": 30_000, "gpu_memory_mib": 3500},
         "engine": {"name": "faster-whisper", "params": {"device": "cuda", "compute_type": "float16"}}},
    ]
    cost = tr.cost(docs)
    assert cost["audio_hours"] == 1.0
    assert cost["seconds_per_audio_hour"] == 90.0
    assert cost["cpu_seconds_per_audio_hour"] == 60.0
    assert cost["gpu_memory_mib"] == 3500
    assert cost["ran_on"] == "GPU (cuda, float16)"
    cpu = tr.cost([{"audio": {"duration_ms": 3_600_000}, "run": {"elapsed_ms": 100_000},
                    "engine": {"name": "whisper.cpp", "params": {"use_gpu": False, "threads": 4}}}])
    assert cpu["ran_on"] == "CPU, 4 threads" and cpu["cpu_seconds_per_audio_hour"] is None


# --- passages ---

def test_passages_pick_narration_and_dialogue():
    text = ("He walked. He sat down. " * 10) + "“Come,” she said. “No,” he said. “Why?” she asked. "
    import re
    words, sentences, offset = [], [], 0
    for m in re.finditer(r"[^.?]+[.?]\S*\s*", text):
        a, b = m.start(), m.end()
        first = len(words)
        for w in re.finditer(r"\w+", text[a:b]):
            words.append({"start": a + w.start(), "end": a + w.end(), "norm": w.group().lower(), "sentence": len(sentences)})
        sentences.append({"start": a, "end": b, "block": 0, "first_word": first, "last_word": len(words) - 1})
    edition = {"text": text, "blocks": [{"kind": "paragraph", "start": 0, "end": len(text), "chapter": None}],
               "sentences": sentences, "words": words}
    narration, dialogue = tr.pick_passages(edition, 0, len(sentences) - 1, target_words=6)
    assert narration == (0, 2)
    assert dialogue[0] >= 20


def test_passage_view_shows_the_recognised_words_aligned_with_the_book_words():
    ref = "a b c d e f".split()
    heard = tr.recognised_words([seg(0, 6000, "A, b. X d e! F")])
    hyp = [w.norm for w in heard]
    ops = tr.align(ref, hyp)
    assert tr.passage_text(ops, heard, 1, 3) == "b. X d"
    assert tr.passage_text(ops, heard, 0, 5) == "A, b. X d e! F"


def test_report_on_a_small_recording(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    edition = _edition()
    gid = 9
    (tmp_path / "texts" / str(gid)).mkdir(parents=True)
    edition.update({"format": 1, "text_sha256": "ab" * 32, "importer": "0.1.0"})
    (tmp_path / "texts" / str(gid) / "edition.json").write_text(json.dumps(edition))
    rec = tmp_path / "recordings" / "5"
    (rec / "timing").mkdir(parents=True)
    (rec / "recognition").mkdir()
    (rec / "timing" / "t.json").write_text(json.dumps({
        "format": 1, "edition": {"text_sha256": "ab" * 32, "gutenberg_id": gid},
        "files": [{"name": "a_01.mp3", "span": {"first_sentence": 1, "last_sentence": 4},
                   "audio_without_text": [{"start_ms": 0, "end_ms": 2000, "kind": "notice"}]}]}))
    (rec / "recognition" / "a_01.m.json").write_text(json.dumps({
        "format": 1, "config": "m", "audio": {"name": "a_01.mp3", "duration_ms": 20_000},
        "engine": {"name": "fake", "model": "fake", "mode": "whole", "window_ms": None, "params": {}},
        "run": {"elapsed_ms": 2000},
        "segments": [seg(0, 2000, "This is a LibriVox recording."),
                     seg(2000, 12000, "Ivan Matveitch went. Then Ivan saw the crocodile."),
                     seg(12000, 20000, "Then Elena saw Evan. The Crocodile ate.")]}))
    report = tr.report(5, "t", ["m"], passages=[(3, 3)], name_min_count=2)
    row = report["models"]["m"]
    assert row["book_words"] == 15 and row["edits"] == 1
    assert row["wer"] == pytest.approx(1 / 15)
    assert row["names"]["ivan"]["spellings"] == {"ivan": 2, "evan": 1}
    assert row["cost"]["seconds_per_audio_hour"] == 360.0
    assert report["passages"][0]["book"] == "Then Elena saw Ivan."
    assert report["passages"][0]["transcripts"]["m"] == "Then Elena saw Evan."
    assert "Ivan" in tr.render(report)
    assert tr.report(5, "t", ["m"])["passages"] == []  # too short for the default passages
