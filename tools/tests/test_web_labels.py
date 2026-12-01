"""The labelling tool's logic: selection, estimates, repeats and the labels file (formats.md 6)."""
from __future__ import annotations

import hashlib
import json
import math
import os
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

from libretto_tools import web_labels as wl
from support_web import small_book

T0 = datetime(2026, 11, 2, 9, 0, tzinfo=timezone.utc)
FILES = [("a.mp3", 5 * 60_000), ("b.mp3", 20 * 60_000), ("c.mp3", 30_000)]
ITEM_FIELDS = {"kind", "file", "sentence", "status", "time_ms", "end_ms", "at", "repeat_of"}


@pytest.fixture
def book(tmp_path):
    small_book(tmp_path, FILES, sentences_per_file=40)
    return wl.Book.load(tmp_path, 4242)


def ids_of_file(book, index):
    """Sentence ids of the text belonging to file ``index`` in small_book (heading + 40)."""
    per = 41
    return list(range(index * per, index * per + per))


def answer(book, labels, now=T0, **fields):
    base = {"file": None, "sentence": None, "status": "marked", "time_ms": None,
            "end_ms": None, "repeat_of": None}
    base.update(fields)
    return wl.add_answer(book, labels, base, now=now)


def label_boundaries(book, labels, now=T0):
    a, b = ids_of_file(book, 0), ids_of_file(book, 1)
    answer(book, labels, now, kind="file_first", file="a.mp3", sentence=a[0], time_ms=1_000)
    answer(book, labels, now, kind="file_last", file="a.mp3", sentence=a[-1], time_ms=280_000)
    answer(book, labels, now, kind="file_first", file="b.mp3", sentence=b[0], time_ms=2_000)
    answer(book, labels, now, kind="file_last", file="b.mp3", sentence=b[-1], time_ms=1_190_000)
    answer(book, labels, now, kind="file_first", file="c.mp3", status="no_book_text")
    answer(book, labels, now, kind="file_last", file="c.mp3", status="no_book_text")
    middle = wl.boundaries(book, labels)[1]["middle_sentence"]
    answer(book, labels, now, kind="file_middle", file="b.mp3", sentence=middle, time_ms=600_000)


# --- the labels file ---------------------------------------------------------------------


def test_new_labels_have_the_section_6_fields(book):
    labels = wl.new_labels(book, seed=17)
    assert labels["format"] == 1
    assert labels["librivox_id"] == 4242
    assert labels["text_sha256"] == book.edition["text_sha256"]
    assert labels["seed"] == 17
    assert labels["main_order"] is None and labels["passage"] is None
    assert labels["items"] == []


def test_items_have_exactly_the_section_6_fields(book):
    labels = wl.new_labels(book, seed=17)
    label_boundaries(book, labels)
    for item in labels["items"]:
        assert ITEM_FIELDS <= set(item)
        assert set(item) - ITEM_FIELDS <= {"spent_ms"}
        assert item["repeat_of"] is None
        assert datetime.fromisoformat(item["at"]).tzinfo is not None
    no_text = [i for i in labels["items"] if i["status"] == "no_book_text"]
    assert [(i["kind"], i["sentence"], i["time_ms"]) for i in no_text] == [
        ("file_first", None, None), ("file_last", None, None)]


def test_save_is_atomic(tmp_path, book, monkeypatch):
    path = tmp_path / "labels" / "4242.json"
    labels = wl.new_labels(book, seed=1)
    wl.save_labels(path, labels)
    before = path.read_bytes()
    label_boundaries(book, labels)

    def broken_replace(src, dst):
        raise OSError("disk full")

    monkeypatch.setattr(os, "replace", broken_replace)
    with pytest.raises(OSError):
        wl.save_labels(path, labels)
    assert path.read_bytes() == before
    assert sorted(p.name for p in path.parent.iterdir()) == ["4242.json"]


def test_store_is_resumable(tmp_path, book):
    store = wl.LabelStore(tmp_path, book)
    assert store.load() is None
    store.start(seed=5, now=T0)
    a = ids_of_file(book, 0)
    store.answer({"kind": "file_first", "file": "a.mp3", "sentence": a[0], "status": "marked",
                  "time_ms": 1234}, now=T0)
    # A new store, as after a restart, sees every answer.
    again = wl.LabelStore(tmp_path, book)
    labels = again.load()
    assert [i["time_ms"] for i in labels["items"]] == [1234]
    on_disk = json.loads((tmp_path / "labels" / "4242.json").read_text(encoding="utf-8"))
    assert on_disk == labels
    again.answer({"kind": "file_last", "file": "a.mp3", "sentence": a[-1], "status": "marked",
                  "time_ms": 99_000}, now=T0)
    assert len(wl.LabelStore(tmp_path, book).load()["items"]) == 2


def test_store_refuses_labels_of_another_text(tmp_path, book):
    store = wl.LabelStore(tmp_path, book)
    store.start(seed=5, now=T0)
    path = tmp_path / "labels" / "4242.json"
    labels = json.loads(path.read_text(encoding="utf-8"))
    labels["text_sha256"] = "f" * 64
    path.write_text(json.dumps(labels), encoding="utf-8")
    with pytest.raises(wl.LabelError):
        wl.LabelStore(tmp_path, book).load()


def test_a_later_answer_replaces_an_earlier_one(book):
    labels = wl.new_labels(book, seed=1)
    a = ids_of_file(book, 0)
    answer(book, labels, kind="file_first", file="a.mp3", sentence=a[0], time_ms=1_000)
    answer(book, labels, kind="file_first", file="a.mp3", sentence=a[1], time_ms=4_000)
    first = wl.boundaries(book, labels)[0]["first"]
    assert (first["sentence"], first["time_ms"]) == (a[1], 4_000)
    assert len(labels["items"]) == 2  # every answer stays on record


def test_bad_answers_are_refused(book):
    labels = wl.new_labels(book, seed=1)
    bad = [
        dict(kind="file_first", file="nope.mp3", sentence=0, time_ms=1),
        dict(kind="file_first", file="a.mp3", sentence=99_999, time_ms=1),
        dict(kind="file_first", file="a.mp3", sentence=0, time_ms=None),
        dict(kind="file_first", file="a.mp3", sentence=0, time_ms=5 * 60_000 + 1),
        dict(kind="file_first", file="a.mp3", sentence=0, time_ms=-1),
        dict(kind="file_first", file="a.mp3", sentence=0, status="maybe", time_ms=1),
        dict(kind="whatever", file="a.mp3", sentence=0, time_ms=1),
        dict(kind="main", file="a.mp3", sentence=3, time_ms=1),  # no main list yet
        dict(kind="passage", file="a.mp3", sentence=3, time_ms=1),  # no passage yet
    ]
    for fields in bad:
        with pytest.raises(wl.LabelError):
            answer(book, labels, **fields)
    assert labels["items"] == []


# --- boundaries and the middle sentence ----------------------------------------------------


def test_middle_sentence_only_for_long_files_and_from_the_word_midpoint(book):
    labels = wl.new_labels(book, seed=1)
    label_boundaries(book, labels)
    bounds = wl.boundaries(book, labels)
    assert [b["needs_middle"] for b in bounds] == [False, True, False]
    b = ids_of_file(book, 1)
    words = book.edition["words"]
    first_word = book.edition["sentences"][b[0]]["first_word"]
    last_word = book.edition["sentences"][b[-1]]["last_word"]
    middle_word = (first_word + last_word) // 2
    assert bounds[1]["middle_sentence"] == words[middle_word]["sentence"]
    assert all(b["done"] for b in bounds)
    assert wl.page_state(book, labels, T0)["boundaries_done"]


def test_boundaries_are_not_done_without_the_middle(book):
    labels = wl.new_labels(book, seed=1)
    label_boundaries(book, labels)
    labels["items"] = [i for i in labels["items"] if i["kind"] != "file_middle"]
    assert not wl.boundaries(book, labels)[1]["done"]
    with pytest.raises(wl.LabelError):
        wl.begin_main(book, labels)


# --- the starting point -------------------------------------------------------------------


def test_estimate_before_boundaries_is_the_start_of_the_file(book):
    labels = wl.new_labels(book, seed=1)
    assert wl.estimate_start(book, labels, 20, 0) == 0
    assert wl.estimate_start(book, labels, 60, 1) == 0


def test_estimate_with_only_the_first_sentence_starts_there(book):
    labels = wl.new_labels(book, seed=1)
    a = ids_of_file(book, 0)
    answer(book, labels, kind="file_first", file="a.mp3", sentence=a[0], time_ms=7_000)
    assert wl.estimate_start(book, labels, a[5], 0) == 7_000


def test_estimate_interpolates_by_word_count(book):
    labels = wl.new_labels(book, seed=1)
    label_boundaries(book, labels)
    labels["items"] = [i for i in labels["items"] if i["kind"] != "file_middle"]
    b = ids_of_file(book, 1)
    sentences = book.edition["sentences"]
    w0, w1 = sentences[b[0]]["first_word"], sentences[b[-1]]["first_word"]
    for sentence in (b[0], b[7], b[20], b[-1]):
        w = sentences[sentence]["first_word"]
        expected = round(2_000 + (w - w0) / (w1 - w0) * (1_190_000 - 2_000))
        assert wl.estimate_start(book, labels, sentence, 1) == expected
    # Outside the file's labelled text the estimate is clamped to the file.
    assert wl.estimate_start(book, labels, ids_of_file(book, 0)[3], 1) == 0
    assert wl.default_file(book, labels, b[7]) == 1
    assert wl.default_file(book, labels, ids_of_file(book, 2)[3]) is None


def _line(book, sentence, a, b):
    """The time of ``sentence`` on the line through the marked sentences a and b: (id, ms)."""
    s = book.edition["sentences"]
    w, wa, wb = (s[x]["first_word"] for x in (sentence, a[0], b[0]))
    return round(a[1] + (w - wa) / (wb - wa) * (b[1] - a[1]))


def _put_main(labels, sentence, time_ms):
    """A main-list answer out of the list's order (the order rule is tested elsewhere)."""
    labels["items"].append({"kind": "main", "file": "b.mp3", "sentence": sentence,
                            "status": "marked", "time_ms": time_ms, "end_ms": None,
                            "at": T0.isoformat(), "repeat_of": None})


def test_estimate_goes_between_the_nearest_marked_sentences(book):
    labels = wl.new_labels(book, seed=1)
    label_boundaries(book, labels)
    b = ids_of_file(book, 1)
    middle = wl.boundaries(book, labels)[1]["middle_sentence"]
    first, mid, last = (b[0], 2_000), (middle, 600_000), (b[-1], 1_190_000)
    assert wl.estimate_start(book, labels, b[7], 1) == _line(book, b[7], first, mid)
    assert wl.estimate_start(book, labels, b[-5], 1) == _line(book, b[-5], mid, last)
    # a main-list answer becomes one more point; it is left out when its own sentence is asked
    wl.begin_main(book, labels)
    target = next(s for s in labels["main_order"] if b[0] + 5 < s < middle - 2)
    _put_main(labels, target, 300_000)
    marked = (target, 300_000)
    assert wl.estimate_start(book, labels, target - 1, 1) == _line(book, target - 1, first, marked)
    assert wl.estimate_start(book, labels, target + 1, 1) == _line(book, target + 1, marked, mid)
    assert wl.estimate_start(book, labels, target, 1) == _line(book, target, first, mid)
    # without the listener's own answers (the repeats): only the first and last
    assert wl.estimate_start(book, labels, target + 1, 1, own_answers=False) == _line(
        book, target + 1, first, last)


def test_an_answer_out_of_order_is_not_used_for_the_estimate(book):
    labels = wl.new_labels(book, seed=1)
    label_boundaries(book, labels)
    b = ids_of_file(book, 1)
    middle = wl.boundaries(book, labels)[1]["middle_sentence"]
    wl.begin_main(book, labels)
    target = next(s for s in labels["main_order"] if b[0] + 5 < s < middle - 2)
    # later in the text than the first, but marked after the middle: a slip, or a repeat read
    _put_main(labels, target, 900_000)
    assert wl.estimate_start(book, labels, target + 1, 1) == _line(
        book, target + 1, (b[0], 2_000), (middle, 600_000))


def test_estimate_uses_only_text_and_boundaries(book, tmp_path):
    """Timing, recognition and pack files must make no difference to anything the tool shows."""
    labels = wl.new_labels(book, seed=1)
    label_boundaries(book, labels)
    wl.begin_main(book, labels)
    before = json.dumps(wl.page_state(book, labels, T0), sort_keys=True)
    rec = tmp_path / "recordings" / "4242"
    for sub in ("timing", "recognition", "pack"):
        (rec / sub).mkdir()
        (rec / sub / "x.json").write_text('{"format": 1, "files": [{"sentences": []}]}')
    reloaded = wl.Book.load(tmp_path, 4242)
    assert json.dumps(wl.page_state(reloaded, labels, T0), sort_keys=True) == before
    source = Path(wl.__file__).read_text(encoding="utf-8")
    for word in ("timing", "recognition", "pack/", "edition-pack"):
        assert word not in source


# --- the main list --------------------------------------------------------------------------


def test_main_order_is_seeded_deterministic_and_from_labelled_text_only(book):
    def order(seed):
        labels = wl.new_labels(book, seed=seed)
        label_boundaries(book, labels)
        wl.begin_main(book, labels)
        return labels["main_order"]

    first, again, other = order(3), order(3), order(4)
    assert first == again
    assert first != other and sorted(first) == sorted(other)
    a, b, c = (ids_of_file(book, i) for i in range(3))
    allowed = set(a[1:-1]) | set(b[1:-1])  # between the boundaries, boundaries left out
    assert set(first) == allowed
    assert first != sorted(first)
    # The rule written down: sorted by sha256 of "libretto-labels/<id>/main/<seed>/<sentence>".
    key = lambda s: hashlib.sha256(f"libretto-labels/4242/main/3/{s}".encode()).hexdigest()
    assert first == sorted(allowed, key=key)


def test_main_order_is_kept_once_made_and_boundaries_lock(book):
    labels = wl.new_labels(book, seed=3)
    label_boundaries(book, labels)
    wl.begin_main(book, labels)
    order = list(labels["main_order"])
    wl.begin_main(book, labels)
    assert labels["main_order"] == order
    with pytest.raises(wl.LabelError):
        answer(book, labels, kind="file_first", file="a.mp3", sentence=1, time_ms=1)


def test_main_list_progress_until_30_marked(book):
    labels = wl.new_labels(book, seed=3)
    label_boundaries(book, labels)
    wl.begin_main(book, labels)
    order = labels["main_order"]
    state = wl.page_state(book, labels, T0)["main"]
    assert state["current"]["sentence"] == order[0]
    assert (state["marked"], state["passed"], state["needed"]) == (0, 0, 30)
    # Cannot answer ahead of the list.
    with pytest.raises(wl.LabelError):
        answer(book, labels, kind="main", file="a.mp3", sentence=order[1], time_ms=5)
    reasons = ["not_read_aloud", "cannot_tell", "not_found"]
    marked = passed = 0
    position = 0
    while marked < 30:
        sentence = order[position]
        file_index = wl.default_file(book, labels, sentence)
        name = book.files[file_index]["name"]
        if position % 7 == 3:
            answer(book, labels, kind="main", file=name, sentence=sentence,
                   status=reasons[passed % 3])
            passed += 1
        else:
            answer(book, labels, kind="main", file=name, sentence=sentence, time_ms=10_000)
            marked += 1
        position += 1
        state = wl.page_state(book, labels, T0)["main"]
        assert (state["marked"], state["passed"]) == (marked, passed)
    assert state["done"] and state["current"] is None
    with pytest.raises(wl.LabelError):
        answer(book, labels, kind="main", file="a.mp3", sentence=order[position], time_ms=5)
    # Going back to change an answer is allowed.
    answer(book, labels, kind="main", file="a.mp3", sentence=order[0], status="cannot_tell")
    state = wl.page_state(book, labels, T0)["main"]
    assert state["marked"] == 29 and not state["done"]
    assert state["current"]["sentence"] == order[position]


def test_main_current_has_its_starting_point(book):
    labels = wl.new_labels(book, seed=3)
    label_boundaries(book, labels)
    wl.begin_main(book, labels)
    current = wl.page_state(book, labels, T0)["main"]["current"]
    sentence = current["sentence"]
    file_index = wl.default_file(book, labels, sentence)
    assert current["file"] == book.files[file_index]["name"]
    assert current["start_ms"] == wl.estimate_start(book, labels, sentence, file_index)


# --- the passage ----------------------------------------------------------------------------


def finish_main(book, labels):
    wl.begin_main(book, labels)
    for sentence in labels["main_order"][:30]:
        name = book.files[wl.default_file(book, labels, sentence)]["name"]
        answer(book, labels, kind="main", file=name, sentence=sentence, time_ms=10_000)


def test_passage_is_seeded_and_inside_labelled_text(book):
    starts = set()
    for seed in range(12):
        labels = wl.new_labels(book, seed=seed)
        label_boundaries(book, labels)
        finish_main(book, labels)
        wl.begin_passage(book, labels)
        passage = labels["passage"]
        again = wl.choose_passage(book, labels)
        assert again == passage
        # only file b has 5 minutes of labelled text (2 s to 1190 s)
        assert passage["file"] == "b.mp3"
        assert passage["end_ms"] - passage["start_ms"] == 300_000
        assert 2_000 <= passage["start_ms"] and passage["end_ms"] <= 1_190_000
        assert (passage["start_ms"] - 2_000) % 1_000 == 0
        starts.add(passage["start_ms"])
    assert len(starts) > 6


def test_passage_needs_the_main_list_first(book):
    labels = wl.new_labels(book, seed=1)
    label_boundaries(book, labels)
    wl.begin_main(book, labels)
    with pytest.raises(wl.LabelError):
        wl.begin_passage(book, labels)


def test_passage_when_no_file_has_five_minutes(tmp_path):
    small_book(tmp_path, [("a.mp3", 200_000), ("b.mp3", 250_000)], sentences_per_file=40)
    book = wl.Book.load(tmp_path, 4242)
    labels = wl.new_labels(book, seed=1)
    answer(book, labels, kind="file_first", file="a.mp3", sentence=0, time_ms=1_000)
    answer(book, labels, kind="file_last", file="a.mp3", sentence=40, time_ms=190_000)
    answer(book, labels, kind="file_first", file="b.mp3", sentence=41, time_ms=3_000)
    answer(book, labels, kind="file_last", file="b.mp3", sentence=81, time_ms=240_000)
    passage = wl.choose_passage(book, labels)
    assert passage == {"file": "b.mp3", "start_ms": 3_000, "end_ms": 250_000}


def test_passage_answers_and_no_highlight(book):
    labels = wl.new_labels(book, seed=2)
    label_boundaries(book, labels)
    finish_main(book, labels)
    wl.begin_passage(book, labels)
    passage = labels["passage"]
    state = wl.page_state(book, labels, T0)["passage"]
    shown = state["sentences"]
    assert shown == sorted(shown) and shown == list(range(shown[0], shown[-1] + 1))
    first = state["start_sentence"]
    assert first in shown and shown[0] < first
    assert wl.estimate_start(book, labels, first, 1) <= passage["start_ms"]
    assert wl.estimate_start(book, labels, first + 1, 1) > passage["start_ms"]
    answer(book, labels, kind="passage", file="b.mp3", sentence=shown[2],
           time_ms=passage["start_ms"] + 1_500)
    answer(book, labels, kind="no_highlight", file="b.mp3", status="marked",
           time_ms=passage["start_ms"] + 9_000, end_ms=passage["start_ms"] + 12_000)
    with pytest.raises(wl.LabelError):
        answer(book, labels, kind="no_highlight", file="b.mp3", status="marked",
               time_ms=passage["start_ms"] + 9_000, end_ms=passage["start_ms"] + 9_000)
    with pytest.raises(wl.LabelError):
        answer(book, labels, kind="passage", file="a.mp3", sentence=3, time_ms=1)
    state = wl.page_state(book, labels, T0)["passage"]
    assert state["answers"][str(shown[2])]["time_ms"] == passage["start_ms"] + 1_500
    assert state["no_highlight"][0]["end_ms"] == passage["start_ms"] + 12_000
    wl.finish_passage(book, labels, T0)
    assert wl.page_state(book, labels, T0)["passage"]["done"]


# --- the repeats ------------------------------------------------------------------------------


def all_done(book, labels, seed_offset=0):
    label_boundaries(book, labels)
    finish_main(book, labels)
    wl.begin_passage(book, labels)
    p = labels["passage"]
    shown = wl.page_state(book, labels, T0)["passage"]["sentences"]
    for k, sentence in enumerate(shown[:15]):
        answer(book, labels, kind="passage", file="b.mp3", sentence=sentence,
               time_ms=p["start_ms"] + k * 1000)
    answer(book, labels, kind="no_highlight", file="b.mp3", time_ms=p["start_ms"],
           end_ms=p["start_ms"] + 500)
    wl.finish_passage(book, labels, T0)


def test_repeat_sample_is_a_seeded_tenth_of_the_current_answers(book):
    labels = wl.new_labels(book, seed=9)
    all_done(book, labels)
    # supersede one answer: the first of a.mp3 answered again
    answer(book, labels, kind="main", file="a.mp3", sentence=labels["main_order"][0],
           time_ms=11_000)
    pool = wl.repeat_pool(labels)
    kinds = {labels["items"][i]["kind"] for i in pool}
    assert "no_highlight" not in kinds
    main_first = [i for i, it in enumerate(labels["items"])
                  if it["kind"] == "main" and it["sentence"] == labels["main_order"][0]]
    assert main_first[0] not in pool and main_first[1] in pool
    sample = wl.repeat_sample(labels)
    assert len(sample) == math.ceil(len(pool) / 10)
    assert set(sample) <= set(pool)
    assert sample == wl.repeat_sample(json.loads(json.dumps(labels)))
    key = lambda i: hashlib.sha256(f"libretto-labels/4242/repeat/9/{i}".encode()).hexdigest()
    assert sample == sorted(pool, key=key)[: len(sample)]


def test_repeats_wait_a_week_unless_forced(book):
    labels = wl.new_labels(book, seed=9)
    all_done(book, labels)
    with pytest.raises(wl.LabelError):
        wl.begin_repeats(book, labels, T0 + timedelta(days=6))
    wl.begin_repeats(book, labels, T0 + timedelta(days=2), force=True)
    assert labels["repeats_early"] is True
    labels2 = wl.new_labels(book, seed=9)
    all_done(book, labels2)
    wl.begin_repeats(book, labels2, T0 + timedelta(days=7, minutes=1))
    assert labels2["repeats_early"] is False
    assert labels2["repeat_order"] == wl.repeat_sample(labels2)


def test_repeats_do_not_show_the_first_answer(book):
    labels = wl.new_labels(book, seed=9)
    all_done(book, labels)
    wl.begin_repeats(book, labels, T0 + timedelta(days=8))
    state = wl.page_state(book, labels, T0 + timedelta(days=8))
    assert state["stage"] == "repeats"
    text = json.dumps(state)
    for item in labels["items"]:
        assert item["at"] not in text
    assert "time_ms" not in json.dumps(state["main"]) and "answers" not in state["passage"]
    for entry in state["boundaries"]:
        assert entry["first"] is None and entry["last"] is None and entry["middle"] is None
    current = state["repeats"]["current"]
    original = labels["items"][current["index"]]
    assert current["kind"] == original["kind"] and current["file"] == original["file"]
    if original["kind"] in ("file_first", "file_last"):
        assert current["sentence"] is None and current["start_ms"] == 0
    else:
        assert current["sentence"] == original["sentence"]


def test_repeat_answers(book):
    labels = wl.new_labels(book, seed=9)
    all_done(book, labels)
    wl.begin_repeats(book, labels, T0 + timedelta(days=8))
    order = labels["repeat_order"]
    later = T0 + timedelta(days=8)
    for position, index in enumerate(order):
        state = wl.page_state(book, labels, later)["repeats"]
        assert state["current"]["index"] == index
        assert (state["answered"], state["total"]) == (position, len(order))
        original = labels["items"][index]
        with pytest.raises(wl.LabelError):  # the kind must match the original
            answer(book, labels, later, kind="no_highlight", file=original["file"],
                   time_ms=1, end_ms=2, repeat_of=index)
        sentence = original["sentence"]
        if original["status"] == "no_book_text":
            answer(book, labels, later, kind=original["kind"], file=original["file"],
                   status="no_book_text", repeat_of=index)
        else:
            answer(book, labels, later, kind=original["kind"], file=original["file"],
                   sentence=sentence, time_ms=(original["time_ms"] or 0) + 100,
                   repeat_of=index)
    state = wl.page_state(book, labels, later)
    assert state["repeats"]["current"] is None and state["stage"] == "finished"
    with pytest.raises(wl.LabelError):
        answer(book, labels, later, kind="main", file="a.mp3", sentence=1, time_ms=1,
               repeat_of=len(labels["items"]) + 5)
    repeats = [i for i in labels["items"] if i["repeat_of"] is not None]
    assert [i["repeat_of"] for i in repeats] == order
    # a repeat is not itself an answer that the main list counts
    assert wl.page_state(book, labels, later)["main"]["marked"] == 30


@pytest.mark.parametrize("link, number", [
    ("https://www.gutenberg.org/ebooks/40745", 40745),
    ("http://www.gutenberg.org/etext/11", 11),
    ("https://www.gutenberg.org/files/84/84-h/84-h.htm", 84),
    ("http://www.gutenberg.org/cache/epub/1661/pg1661.txt", 1661),
    ("http://www.gutenberg.net/etext/98", 98),
    ("https://example.org/ebooks/11", None),
    ("", None),
    (None, None),
])
def test_the_text_of_a_recording_is_read_from_its_link_as_the_test_set_rule_reads_it(link, number):
    # One reading of a catalog link for the whole of Phase 0: the labelling tool must find the
    # text of every recording the test-set rule (testset.gutenberg_number) lets in.
    assert wl.edition_id_of({"url_text_source": link}) == number
