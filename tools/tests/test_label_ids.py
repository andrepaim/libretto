"""Labels that survive an importer change (docs/formats.md section 6): a label names its sentence by
identifier and by start offset, and is carried to a new importer's identifiers by the offset."""
from __future__ import annotations

import json

import pytest

from libretto_tools import label_ids, web_labels
from libretto_tools.label_ids import LabelMapError, map_labels, stamp
from libretto_tools.score import score_work
from libretto_tools.score_measures import Placement

from support_score import item, make_edition, make_labels, make_recording, make_timing, numbered_edition, write_json


def s(i):
    return f"Sentence number {i} here."


def resplit():
    """The text of ``numbered_edition(12)`` split by another importer: sentences 3 and 4 are one
    sentence, and sentence 7 is two. Same text, other identifiers from 4 on."""
    blocks = [[s(0), s(1), s(2), s(3) + " " + s(4), s(5), s(6), "Sentence number 7", "here.", s(8), s(9)],
              [s(10), s(11)]]
    edition = make_edition(blocks)
    edition["importer"] = "0.2.0"
    return edition


def test_the_resplit_edition_has_the_same_text():
    old, new = numbered_edition(12), resplit()
    assert old["text"] == new["text"] and old["text_sha256"] == new["text_sha256"]
    assert len(new["sentences"]) == 12


def test_stamping_records_the_importer_and_each_sentence_start():
    edition = numbered_edition(12)
    labels = make_labels(edition, [item("main", "a.mp3", 5, time_ms=1_000), item("file_first", "a.mp3", 0, time_ms=0),
                                   item("no_highlight", "a.mp3", None, time_ms=5, end_ms=9)])
    stamp(labels, edition)
    assert labels["importer"] == "0.1.0"
    assert [i.get("sentence_start") for i in labels["items"]] == [edition["sentences"][5]["start"], 0, None]
    assert labels["main_order_starts"] == [edition["sentences"][5]["start"]]


def labels_on_the_old_edition():
    old = numbered_edition(12)
    labels = make_labels(old, [
        item("file_first", "a.mp3", 0, time_ms=1_000),
        item("main", "a.mp3", 4, time_ms=17_000),      # starts no sentence in the new edition
        item("main", "a.mp3", 5, time_ms=21_000),      # is 4 there
        item("main", "a.mp3", 8, time_ms=33_000),      # is 8 there too
        item("main", "a.mp3", 4, time_ms=17_100, repeat_of=1),
        item("file_last", "a.mp3", 11, time_ms=45_000),
    ])
    stamp(labels, old)
    return old, labels


def test_same_importer_changes_nothing():
    old, labels = labels_on_the_old_edition()
    mapped, report = map_labels(labels, old)
    assert mapped == labels and report["remapped"] is False and report["unmapped"] == []


def test_another_importer_maps_each_label_by_its_start_offset():
    _, labels = labels_on_the_old_edition()
    new = resplit()
    mapped, report = map_labels(labels, new)
    assert report["remapped"] is True and report["from"] == "0.1.0" and report["to"] == "0.2.0"
    assert [i["sentence"] for i in mapped["items"]] == [0, None, 4, 8, None, 11]
    assert mapped["importer"] == "0.2.0"
    assert mapped["main_order"] == [4, 8]
    lost = mapped["items"][1]
    assert lost["unmapped"] == {"importer": "0.1.0", "sentence": 4, "sentence_start": labels["items"][1]["sentence_start"]}
    assert [u["item"] for u in report["unmapped"]] == [1, 4]
    assert labels["items"][1]["sentence"] == 4  # the labels given are not changed


def test_a_label_without_a_recorded_offset_cannot_be_carried_over():
    _, labels = labels_on_the_old_edition()
    del labels["items"][2]["sentence_start"]
    mapped, report = map_labels(labels, resplit())
    assert mapped["items"][2]["sentence"] is None
    assert any(u["item"] == 2 and "offset" in u["why"] for u in report["unmapped"])


def test_another_text_is_refused():
    _, labels = labels_on_the_old_edition()
    other = numbered_edition(13)
    other["importer"] = "0.2.0"
    with pytest.raises(LabelMapError, match="text"):
        map_labels(labels, other)


# --- score ---------------------------------------------------------------------------------


def test_score_maps_the_labels_and_does_not_score_those_that_no_longer_start_a_sentence():
    _, labels = labels_on_the_old_edition()
    new = resplit()
    recording = make_recording({"a.mp3": 60_000})
    # the timing places the new edition's sentences exactly where the listener heard them
    heard = {0: 1_000, 4: 21_000, 8: 33_000, 11: 45_000}
    placements = [(i, heard.get(i, 2_000 + 4_000 * i), heard.get(i, 2_000 + 4_000 * i) + 900) for i in sorted(heard)]
    timing = make_timing(new, recording, {"a.mp3": placements})
    report = score_work(new, labels, Placement.from_timing(timing))
    assert report["labels"]["remapped"] is True
    assert [u["item"] for u in report["labels"]["unmapped"]] == [1, 4]
    assert report["main"]["marked"] == 2 and report["main"]["hits"] == 2  # 4 is not scored as the old 4
    assert report["repeats"]["repeats"] == 0  # the repeat of a label that is gone is not counted


# --- the labelling tool, on resume ------------------------------------------------------------


def write_labelled(data_dir, edition, labels):
    recording = make_recording({"a.mp3": 60_000})
    recording["url_text_source"] = "https://www.gutenberg.org/ebooks/999"
    write_json(data_dir / "recordings" / "42" / "recording.json", recording)
    write_json(data_dir / "texts" / "999" / "edition.json", edition)
    write_json(data_dir / "labels" / "42.json", labels)


def test_the_labelling_tool_resumes_on_the_new_identifiers(tmp_path):
    _, labels = labels_on_the_old_edition()
    labels["main_order"] = None  # still at the boundaries
    labels["items"] = [labels["items"][0], labels["items"][5]]
    stamp(labels, numbered_edition(12))
    write_labelled(tmp_path, resplit(), labels)
    store = web_labels.LabelStore(tmp_path, web_labels.Book.load(tmp_path, 42))
    loaded = store.load()
    assert [i["sentence"] for i in loaded["items"]] == [0, 11] and loaded["importer"] == "0.2.0"
    # the next answer saves the file on the new identifiers, with a note of the change
    store.answer({"kind": "file_first", "file": "a.mp3", "sentence": 1, "status": "marked", "time_ms": 900})
    saved = json.loads((tmp_path / "labels" / "42.json").read_text())
    assert saved["importer"] == "0.2.0"
    assert saved["remapped"][0]["from"] == "0.1.0" and saved["remapped"][0]["to"] == "0.2.0"
    assert saved["items"][-1]["sentence_start"] == resplit()["sentences"][1]["start"]


def test_the_labelling_tool_sets_aside_a_main_label_that_no_longer_starts_a_sentence(tmp_path):
    _, labels = labels_on_the_old_edition()
    write_labelled(tmp_path, resplit(), labels)
    store = web_labels.LabelStore(tmp_path, web_labels.Book.load(tmp_path, 42))
    loaded = store.load()
    assert loaded["items"][1]["sentence"] is None and loaded["items"][1]["unmapped"]
    force = web_labels.answers_in_force(loaded)
    assert ("main", None) not in force and ("main", 4) in force
    assert loaded["main_order"] == [4, 8]


def test_the_labelling_tool_refuses_when_a_boundary_the_main_list_came_from_is_lost(tmp_path):
    old = numbered_edition(12)
    labels = make_labels(old, [item("file_first", "a.mp3", 4, time_ms=1_000), item("file_last", "a.mp3", 11, time_ms=45_000),
                               item("main", "a.mp3", 6, time_ms=20_000)])
    stamp(labels, old)
    write_labelled(tmp_path, resplit(), labels)
    store = web_labels.LabelStore(tmp_path, web_labels.Book.load(tmp_path, 42))
    with pytest.raises(web_labels.LabelError, match="first sentence"):
        store.load()
