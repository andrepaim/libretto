"""The matcher (proposal section 7, steps 3 to 6) on synthetic books whose truth is known."""
from __future__ import annotations

import json
import os
import random
import time
from contextlib import contextmanager
from pathlib import Path

import pytest

from support_match import (
    NOUNS,
    Noise,
    make_book,
    make_sentence,
    remove_chapter,
    sentence_errors,
    share_within,
    standard_plan,
    translate_book,
    write_scenario,
)

from libretto_tools import match


@contextmanager
def data_env(path: Path):
    old = os.environ.get("LIBRETTO_DATA")
    os.environ["LIBRETTO_DATA"] = str(path)
    try:
        yield
    finally:
        if old is None:
            del os.environ["LIBRETTO_DATA"]
        else:
            os.environ["LIBRETTO_DATA"] = old


def run(scenario, method="A", config="test", extra=()):
    out = scenario.data_dir / f"timing-{method}-{config}.json"
    with data_env(scenario.data_dir):
        code = match.main([str(scenario.librivox_id), "--method", method, "--recognition", config,
                           "--out", str(out), *extra])
    assert code == 0
    return json.loads(out.read_text(encoding="utf-8"))


def file_entry(timing, name):
    return next(f for f in timing["files"] if f["name"] == name)


def overlap(a0, a1, b0, b1):
    return max(0, min(a1, b1) - max(a0, b0))


@pytest.fixture(scope="module")
def standard(tmp_path_factory):
    return write_scenario(tmp_path_factory.mktemp("standard"), seed=7, noise=Noise(wer=0.15))


@pytest.fixture(scope="module")
def standard_a(standard):
    return run(standard, "A")


@pytest.fixture(scope="module")
def standard_b(standard):
    return run(standard, "B")


# --- the timing file --------------------------------------------------------------------------


@pytest.mark.parametrize("method", ["A", "B"])
def test_timing_file_follows_the_format(standard, standard_a, standard_b, method):
    timing = standard_a if method == "A" else standard_b
    assert timing["format"] == 1
    assert timing["method"] == method
    assert timing["config"]["recognition"] == "test"
    assert timing["edition"] == {
        "text_sha256": standard.edition["text_sha256"], "importer": "test-0",
        "gutenberg_id": standard.gutenberg_id,
    }
    assert timing["recording"] == {"librivox_id": standard.librivox_id}
    assert [f["name"] for f in timing["files"]] == standard.listed
    n_sentences = len(standard.edition["sentences"])
    seen = set()
    for entry, truth in zip(timing["files"], standard.files):
        assert entry["sha1"]
        assert entry["state"] in {"matched", "partly_matched", "not_matched", "no_book_text"}
        last_end = -1
        for s in entry["sentences"]:
            assert 0 <= s["id"] < n_sentences
            assert 0 <= s["start_ms"] < s["end_ms"] <= truth.duration_ms
            assert s["start_ms"] >= last_end, "sentence times overlap or are out of order"
            assert 0 <= s["conf"] <= 1
            last_end = s["end_ms"]
            assert s["id"] not in seen, "a sentence appears in two files"
            seen.add(s["id"])
        if entry["sentences"]:
            ids = [s["id"] for s in entry["sentences"]]
            assert entry["span"] == {"first_sentence": min(ids), "last_sentence": max(ids)}
        for skip in entry["proposed_skips"]:
            assert skip["kind"] in {"notice", "closing"}
            assert 0 <= skip["start_ms"] < skip["end_ms"] <= truth.duration_ms
            for s in entry["sentences"]:
                assert overlap(skip["start_ms"], skip["end_ms"], s["start_ms"], s["end_ms"]) == 0
        for gap in entry["audio_without_text"]:
            assert gap["kind"] in {"notice", "closing", "other"}
            assert 0 <= gap["start_ms"] < gap["end_ms"] <= truth.duration_ms
            assert 0 <= gap["conf"] <= 1
        assert "score" in entry["runner_up"]
    for first, last in timing["unread"]:
        assert 0 <= first <= last < n_sentences
    assert isinstance(timing["accepted"], bool)
    assert isinstance(timing["reasons"], list)


def test_the_standard_recording_is_accepted(standard_a, standard_b):
    for timing in (standard_a, standard_b):
        assert timing["accepted"], timing["reasons"]
        assert timing["reasons"] == []
        states = [f["state"] for f in timing["files"]]
        assert states == ["matched"] * 4 + ["no_book_text"]
        assert timing["order"]["in_text_order"]


def test_each_file_is_located_in_a_much_larger_text(standard, standard_a):
    assert len(standard.edition["words"]) > 3 * sum(len(f.words) for f in standard.files)
    for entry, truth in zip(standard_a["files"][:4], standard.files[:4]):
        uids = sorted(truth.sentence_starts)
        assert standard.uid_of(entry["span"]["first_sentence"]) == uids[0]
        assert standard.uid_of(entry["span"]["last_sentence"]) == uids[-1]
        assert entry["runner_up"]["ratio"] < 0.2


def test_text_never_read_is_unread(standard, standard_a):
    read = {uid for f in standard.files for uid in f.sentence_starts}
    unread = set()
    for first, last in standard_a["unread"]:
        unread.update(range(first, last + 1))
    for sid, uid in enumerate(standard.edition_uids):
        assert (sid in unread) == (uid not in read), sid


def test_a_file_that_holds_only_a_notice(standard, standard_a):
    entry = standard_a["files"][4]
    assert entry["state"] == "no_book_text"
    assert entry["sentences"] == [] and entry["span"] is None
    truth = standard.files[4]
    covered = sum(overlap(s["start_ms"], s["end_ms"], a, b)
                  for s in entry["proposed_skips"] for _, a, b in truth.notices)
    assert covered >= 0.9 * sum(b - a for _, a, b in truth.notices)


def test_proposed_skips_are_the_notices_and_nothing_else(standard, standard_a, standard_b):
    for timing in (standard_a, standard_b):
        for entry, truth in zip(timing["files"], standard.files):
            text_words = [(w.start, w.end) for w in truth.words if w.kind == "text"]
            for skip in entry["proposed_skips"]:
                inside = sum(overlap(skip["start_ms"], skip["end_ms"], a, b) for a, b in text_words)
                assert inside == 0, (entry["name"], skip)
            # skips stop 1.5 s short of book text, so a short closing between two chapters may
            # not be proposed at all; every notice of more than a few seconds is
            for kind, a, b in truth.notices:
                covered = sum(overlap(s["start_ms"], s["end_ms"], a, b) for s in entry["proposed_skips"])
                assert covered >= 0.8 * (b - a) - 2 * 1500, (entry["name"], kind, a, b)
            assert sum(s["kind"] == "notice" for s in entry["proposed_skips"]) >= 1


@pytest.mark.parametrize("seed", [21, 22, 23, 24])
@pytest.mark.parametrize("wer", [0.05, 0.25, 0.4])
def test_proposed_skips_never_cover_book_text(tmp_path, seed, wer):
    scenario = write_scenario(tmp_path, seed=seed, noise=Noise(wer=wer))
    for method in ("A", "B"):
        timing = run(scenario, method)
        for entry, truth in zip(timing["files"], scenario.files):
            text_words = [(w.start, w.end) for w in truth.words if w.kind == "text"]
            for skip in entry["proposed_skips"]:
                inside = sum(overlap(skip["start_ms"], skip["end_ms"], a, b) for a, b in text_words)
                assert inside == 0, (method, entry["name"], skip, inside)


def test_a_passage_that_fails_to_match_is_never_proposed_as_a_skip(tmp_path):
    book = make_book(11)
    plan = standard_plan(book)
    rng = random.Random(3)
    remark = " ".join(make_sentence(rng) for _ in range(6))  # prose that is in no text
    name, items = plan[1]
    plan[1] = (name, items[:1] + [("other", remark)] + items[1:])
    scenario = write_scenario(tmp_path, seed=11, book=book, plan=plan, noise=Noise(wer=0.1))
    timing = run(scenario, "A")
    entry = timing["files"][1]
    (a, b), = scenario.files[1].others
    assert all(overlap(s["start_ms"], s["end_ms"], a, b) <= 500 for s in entry["proposed_skips"])
    other = [g for g in entry["audio_without_text"] if g["kind"] == "other"]
    assert sum(overlap(g["start_ms"], g["end_ms"], a, b) for g in other) >= 0.8 * (b - a)
    # the passage is short, so the file is still matched around it
    assert entry["state"] in {"matched", "partly_matched"}


# --- accuracy ---------------------------------------------------------------------------------

ACCURACY = [
    # (wer, method, share of sentence starts within one second that must be reached). Method A
    # is limited by the segment times (jittered by 0.25 s, 4% off by about a second) and by
    # spreading words evenly over pauses inside a segment; method B by token times.
    (0.05, "A", 0.88), (0.15, "A", 0.88), (0.30, "A", 0.80),
    (0.05, "B", 0.97), (0.15, "B", 0.97), (0.30, "B", 0.93),
]


@pytest.mark.parametrize("wer,method,required", ACCURACY)
def test_sentence_starts_within_one_second(tmp_path, wer, method, required):
    scenario = write_scenario(tmp_path, seed=21, noise=Noise(wer=wer))
    timing = run(scenario, method)
    errors, count = sentence_errors(scenario, timing)
    assert count > 200
    assert share_within(errors, 1.0) >= required, sorted(errors)[int(0.8 * count):][:20]
    assert timing["accepted"], timing["reasons"]


def test_method_a_with_exact_segment_times_is_limited_only_by_spreading(tmp_path):
    exact = Noise(wer=0.0, hallucination=0, seg_jitter_ms=0, seg_outlier=0, window_offset_ms=0)
    scenario = write_scenario(tmp_path, seed=22, noise=exact)
    errors, _ = sentence_errors(scenario, run(scenario, "A"))
    assert share_within(errors, 1.0) >= 0.92


def test_a_file_may_read_text_out_of_book_order(tmp_path):
    book = make_book(9)
    plan = standard_plan(book)
    c5, c6 = book.chapter_uids(1, 5), book.chapter_uids(1, 6)
    plan[2] = ("03_crocodile", [("notice", 3), ("text", c6), ("text", c5)])
    plan[3] = ("04_crocodile", [("notice", 4), ("text", book.chapter_uids(1, 4)[-3:])])
    scenario = write_scenario(tmp_path, seed=9, book=book, plan=plan, noise=Noise(wer=0.1))
    timing = run(scenario, "B")
    entry = timing["files"][2]
    assert entry["state"] == "matched"
    assert len([r for r in entry["regions"] if r["accepted"]]) == 2
    placed = [scenario.uid_of(s["id"]) for s in entry["sentences"]]  # in time order
    assert placed[:3] == c6[:3] and set(c5) <= set(placed)
    assert any("out of book order" in w for w in timing["warnings"])
    errors, _ = sentence_errors(scenario, timing)
    assert share_within(errors, 1.0) >= 0.95


def test_the_repeated_passage_is_placed_in_its_own_story(standard, standard_a):
    # story 1 chapter 2 holds a paragraph that appears again, word for word, in story 2
    repeated = [b for b in standard.book.chapter_blocks(1, 2) if len(b.sentences) == 6][0]
    placed = {standard.uid_of(s["id"]): f["name"] for f in standard_a["files"] for s in f["sentences"]}
    assert all(placed.get(uid) == standard.files[0].name for uid in repeated.uids)


# --- controls (proposal section 11) -----------------------------------------------------------


def test_control_a_different_translation_is_not_accepted(tmp_path):
    book = make_book(7)
    scenario = write_scenario(tmp_path, seed=7, book=book, edition_book=translate_book(book, 99),
                              noise=Noise(wer=0.1))
    for method in ("A", "B"):
        timing = run(scenario, method)
        assert not timing["accepted"]
        assert timing["reasons"]
        assert all(f["state"] in {"not_matched", "no_book_text"} for f in timing["files"])


@pytest.mark.parametrize("wer", [0.1, 0.15, 0.3])
def test_control_one_chapter_removed(tmp_path, wer):
    book = make_book(7)
    scenario = write_scenario(tmp_path, seed=7, book=book, edition_book=remove_chapter(book, 1, 3),
                              noise=Noise(wer=wer))
    removed = set(book.chapter_uids(1, 3))
    truth = scenario.files[1]  # reads chapter 3, then half of chapter 4
    starts = [truth.sentence_starts[uid] for uid in removed]
    gap_start, gap_end = min(starts), max(starts) + 3000
    for method in ("A", "B"):
        timing = run(scenario, method)
        assert not timing["accepted"]
        entry = timing["files"][1]
        assert entry["state"] == "partly_matched"
        other = [g for g in entry["audio_without_text"] if g["kind"] == "other"]
        covered = sum(overlap(g["start_ms"], g["end_ms"], gap_start, gap_end) for g in other)
        assert covered >= 0.9 * (gap_end - gap_start)
        # nothing is paired across the gap: this file places only what it truly read
        read_here = set(truth.sentence_starts)
        for s in entry["sentences"]:
            assert scenario.uid_of(s["id"]) in read_here, s
            assert not (gap_start + 1500 < s["start_ms"] < gap_end - 1500), s
        # the rest is still where it belongs
        errors, _ = sentence_errors(scenario, timing)
        assert share_within(errors, 1.0) >= 0.8
        assert any(truth.name in reason for reason in timing["reasons"])


def test_control_audio_files_in_the_wrong_order(tmp_path, standard_a):
    book = make_book(7)
    scenario = write_scenario(tmp_path, seed=7, book=book, noise=Noise(wer=0.15), listed_order=[2, 0, 3, 1, 4])
    timing = run(scenario, "A")
    assert [f["name"] for f in timing["files"]] == scenario.listed
    reference = {f["name"]: f["span"] for f in standard_a["files"]}
    for entry in timing["files"]:
        assert entry["span"] == reference[entry["name"]]
    assert all(f["state"] in {"matched", "no_book_text"} for f in timing["files"])
    assert not timing["order"]["in_text_order"]
    assert timing["order"]["text_order"] == [f.name for f in scenario.files[:4]]
    assert timing["order"]["problems"]
    # the order problem is reported as a reason, so the recording is not accepted as it stands
    assert not timing["accepted"]
    assert len(timing["reasons"]) == 1 and "order" in timing["reasons"][0]


# --- other behaviour --------------------------------------------------------------------------


def test_a_sentence_read_in_two_files_is_given_to_one(tmp_path):
    book = make_book(13)
    plan = standard_plan(book)
    # the second file starts by reading again the last paragraph of the first
    last_paragraph = book.chapter_blocks(1, 2)[-1].uids
    name, items = plan[1]
    plan[1] = (name, items[:1] + [("text", last_paragraph)] + items[1:])
    scenario = write_scenario(tmp_path, seed=13, book=book, plan=plan, noise=Noise(wer=0.1))
    timing = run(scenario, "A")
    seen = {}
    for entry in timing["files"]:
        for s in entry["sentences"]:
            assert s["id"] not in seen
            seen[s["id"]] = entry["name"]


def test_method_b_needs_token_times(tmp_path, capsys):
    scenario = write_scenario(tmp_path, seed=5, tokens=False, noise=Noise(wer=0.1))
    with data_env(scenario.data_dir):
        code = match.main([str(scenario.librivox_id), "--method", "B", "--recognition", "test",
                           "--out", str(tmp_path / "t.json")])
    assert code != 0
    assert "token" in capsys.readouterr().err
    assert run(scenario, "A")["accepted"]


def test_the_default_output_goes_into_the_recording_timing_directory(tmp_path):
    scenario = write_scenario(tmp_path, seed=5, noise=Noise(wer=0.1))
    with data_env(scenario.data_dir):
        assert match.main([str(scenario.librivox_id), "--method", "A", "--recognition", "test"]) == 0
    path = tmp_path / "recordings" / str(scenario.librivox_id) / "timing" / "test-A.json"
    assert json.loads(path.read_text())["method"] == "A"


def test_a_long_book_is_located_and_aligned_in_seconds(tmp_path):
    # about 150,000 words of text and one audio file of about 6,000 recognised words
    book = make_book(17, chapters_per_story=(84, 84, 84), sentences_per_chapter=(52, 60), repeat_passage=False)
    c = [uid for n in range(20, 31) for uid in book.chapter_uids(1, n)]
    plan = [("01_long", [("notice", 1), ("text", c), ("closing", "End of section one.")])]
    scenario = write_scenario(tmp_path, seed=17, book=book, plan=plan, noise=Noise(wer=0.15))
    assert len(scenario.edition["words"]) > 140_000
    assert len(scenario.files[0].words) > 5000
    started = time.perf_counter()
    timing = run(scenario, "B")
    elapsed = time.perf_counter() - started
    print(f"long book: {len(scenario.edition['words'])} words of text, "
          f"{len(scenario.files[0].words)} spoken words, {elapsed:.2f} s")
    assert timing["files"][0]["state"] == "matched"
    errors, _ = sentence_errors(scenario, timing)
    assert share_within(errors, 1.0) >= 0.9
    assert elapsed < 30


def test_a_recording_fetched_in_part_is_matched_only_when_asked_and_never_accepted(tmp_path, capsys):
    # fetch recording --first-file: recording.json lists one file and says the others were left out
    scenario = write_scenario(tmp_path, seed=7, noise=Noise(wer=0.1))
    path = scenario.data_dir / f"recordings/{scenario.librivox_id}/recording.json"
    record = json.loads(path.read_text())
    record.update(files=record["files"][:1], partial=True, not_fetched=[{"name": f["name"]} for f in record["files"][1:]])
    path.write_text(json.dumps(record))
    out = scenario.data_dir / "partial.json"
    with data_env(scenario.data_dir):
        code = match.main([str(scenario.librivox_id), "--method", "A", "--recognition", "test", "--out", str(out)])
    assert code == 2 and not out.exists()
    assert "fetched in part" in capsys.readouterr().err
    timing = run(scenario, "A", extra=("--partial",))
    assert timing["partial"] is True and timing["accepted"] is False
    assert any("fetched in part" in r and "4 audio files" in r for r in timing["reasons"])
    assert timing["files"][0]["state"] == "matched"
