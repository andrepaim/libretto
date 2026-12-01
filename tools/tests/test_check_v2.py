"""Checklist version 2 (docs/checklist-2.md), a candidate beside version 1: which items it asks
and what its answers decide. Version 1 stays the default and is not changed by it."""
from __future__ import annotations

import math

import pytest

from libretto_tools import check
from libretto_tools.check import CheckError, make_plan, outcome

from support_check import aligner_says, checked_book, drop, placed

SHA = "ab" * 32


def plan2(edition, recording, timing, sha=SHA):
    return make_plan(timing, edition, recording, timing_sha256=sha, checklist="2")


def of_kind(plan, kind, file=None):
    return [i for i in plan["items"] if i["kind"] == kind and (file is None or i["file"] == file)]


def one(plan, kind, file):
    found = of_kind(plan, kind, file)
    assert len(found) == 1, found
    return found[0]


# --- the version -------------------------------------------------------------------------------


def test_version_1_stays_the_default_and_version_2_is_asked_for_by_name():
    edition, recording, timing = checked_book(skips={"a.mp3": [(0, 8_000, "notice")]})
    assert check.CHECKLIST_VERSION == "1" and check.CHECKLISTS == ("1", "2")
    default = make_plan(timing, edition, recording, timing_sha256=SHA)
    assert default == make_plan(timing, edition, recording, timing_sha256=SHA, checklist="1")
    assert default["checklist"] == "1" and "removed_not_heard" not in default
    assert plan2(edition, recording, timing)["checklist"] == "2"
    with pytest.raises(CheckError, match="3"):
        make_plan(timing, edition, recording, timing_sha256=SHA, checklist="3")


# --- the start and the end of a file -------------------------------------------------------


def test_the_start_of_a_file_whose_text_follows_the_previous_file_has_a_short_lead():
    edition, recording, timing = checked_book()
    plan = plan2(edition, recording, timing)
    # a.mp3 is the first file: up to 10 s before its first sentence (10 s), to 3 s after its start.
    assert one(plan, "file_start", "a.mp3")["segments"] == [[0, 13_000]]
    # b.mp3 begins with sentence 20, the one after a.mp3's last: 2 s of lead.
    assert one(plan, "file_start", "b.mp3")["segments"] == [[8_000, 13_000]]
    # a.mp3's last sentence (19, 105-109 s) is followed by b.mp3's first: from 2 s before its start
    # (as in version 1) to 3 s after its end. b.mp3 is the last file: up to 8 s after.
    assert one(plan, "file_end", "a.mp3")["segments"] == [[103_000, 112_000]]
    assert one(plan, "file_end", "b.mp3")["segments"] == [[103_000, 117_000]]


def test_the_end_of_a_long_last_sentence_is_heard_from_6_s_before_its_end():
    edition, recording, timing = checked_book()
    placed(timing, "a.mp3", 19)["end_ms"] = 119_000
    assert one(plan2(edition, recording, timing), "file_end", "a.mp3")["segments"] == [[113_000, 120_000]]


def test_a_break_in_the_text_between_two_files_keeps_the_long_lead_and_tail():
    placements = {
        "a.mp3": [(i, 10_000 + 5_000 * i, 14_000 + 5_000 * i) for i in range(20)],
        "b.mp3": [(i, 10_000 + 5_000 * (i - 20), 14_000 + 5_000 * (i - 20)) for i in range(22, 40)],
    }
    edition, recording, timing = checked_book(placements=placements)
    plan = plan2(edition, recording, timing)
    # Sentences 20 and 21 are placed nowhere: b.mp3's start (sentence 22 at 20 s) gets 10 s of lead
    # and a.mp3's end up to 8 s after.
    assert one(plan, "file_start", "b.mp3")["segments"] == [[10_000, 23_000]]
    assert one(plan, "file_end", "a.mp3")["segments"] == [[103_000, 117_000]]


def test_a_notice_is_heard_with_the_start_of_its_file_and_a_closing_with_the_end():
    edition, recording, timing = checked_book(
        skips={"a.mp3": [(0, 8_000, "notice"), (112_000, 120_000, "closing")]})
    plan = plan2(edition, recording, timing)
    assert of_kind(plan, "skip", "a.mp3") == []
    start = one(plan, "file_start", "a.mp3")
    # The notice's last 3 s and 1 s after it, joined to the start (8-13 s): 5-13 s, one item.
    assert start["segments"] == [[5_000, 13_000]]
    assert start["skips"] == [{"start_ms": 0, "end_ms": 8_000, "kind": "notice"}]
    assert start["answers"] == ["right", "off", "wrong", "skip_text", "cannot_tell"]
    end = one(plan, "file_end", "a.mp3")
    # The end (103-112 s) and the closing's first 3 s with 1 s before it (111-115 s).
    assert end["segments"] == [[103_000, 115_000]]
    assert end["skips"] == [{"start_ms": 112_000, "end_ms": 120_000, "kind": "closing"}]
    # A file with no skip has the four answers of version 1.
    assert one(plan, "file_start", "b.mp3")["answers"] == ["right", "off", "wrong", "cannot_tell"]


def test_a_skip_away_from_the_start_and_the_end_is_its_own_item_heard_3_s_into_it():
    placements = {
        "a.mp3": [(i, 10_000 + 5_000 * i, 14_000 + 5_000 * i) for i in range(10)]
        + [(i, 80_000 + 5_000 * (i - 10), 84_000 + 5_000 * (i - 10)) for i in range(10, 16)],
        "b.mp3": [(i, 10_000 + 5_000 * (i - 16), 14_000 + 5_000 * (i - 16)) for i in range(16, 40)],
    }
    edition, recording, timing = checked_book(placements=placements, skips={"a.mp3": [(62_000, 72_000, "notice")]})
    plan = plan2(edition, recording, timing)
    skip = one(plan, "skip", "a.mp3")
    assert skip["segments"] == [[61_000, 65_000], [69_000, 73_000]]
    assert skip["answers"] == ["confirm", "refuse", "cannot_tell"]
    assert "skips" not in one(plan, "file_start", "a.mp3")


# --- sentences not placed --------------------------------------------------------------------


def test_a_removed_run_is_heard_3_s_either_side_of_its_gap_and_has_no_restore_answer_when_none_is_possible():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5])
    item = one(plan2(edition, recording, timing), "removed", "a.mp3")
    # gap 34-40 s (sentence 4 ends at 34 s, 6 starts at 40 s): 31-43 s.
    assert item["gap"] == [34_000, 40_000] and item["segments"] == [[31_000, 43_000]]
    assert item["restore"] is None
    assert item["answers"] == ["not_read", "read_otherwise", "cannot_tell"]


def test_a_removed_run_that_can_be_restored_keeps_the_answer_and_the_rule_of_version_1():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5])
    placed(timing, "a.mp3", 4)["end_ms"] = 37_000
    item = one(plan2(edition, recording, timing), "removed", "a.mp3")
    assert item["restore"] == [{"id": 5, "start_ms": 37_000, "end_ms": 40_000}]
    assert item["answers"] == ["not_read", "read_in_gap", "read_otherwise", "cannot_tell"]
    assert item["segments"] == [[34_000, 43_000]]


def test_the_excerpt_covers_the_audio_the_aligner_left_between_the_neighbours_words():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5])
    aligner_says(timing, "a.mp3", 5, heard="SENTENCE", gap_ms=(32_500, 40_000))
    item = one(plan2(edition, recording, timing), "removed", "a.mp3")
    assert item["segments"] == [[30_000, 43_000]]  # from 3 s before 32.5 s, but not before sentence 4


def test_removed_runs_close_together_that_cannot_be_restored_are_one_item():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5])   # gap 34-40 s, heard 31-43 s
    drop(timing, "a.mp3", [8])   # gap 49-55 s, heard 46-58 s: 3 s after the first
    drop(timing, "a.mp3", [16])  # far away: its own item
    items = of_kind(plan2(edition, recording, timing), "removed", "a.mp3")
    assert [i["sentences"] for i in items] == [[5, 8], [16]]
    assert items[0]["segments"] == [[31_000, 58_000]]
    assert items[0]["restore"] is None and items[0]["answers"] == ["not_read", "read_otherwise", "cannot_tell"]


def test_a_removed_run_that_can_be_restored_is_not_grouped():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5])
    placed(timing, "a.mp3", 4)["end_ms"] = 37_000  # restorable
    drop(timing, "a.mp3", [8])
    items = of_kind(plan2(edition, recording, timing), "removed", "a.mp3")
    assert [i["sentences"] for i in items] == [[5], [8]]


def unheard_book(**book):
    edition, recording, timing = checked_book(**book)
    drop(timing, "a.mp3", [5])
    placed(timing, "a.mp3", 4)["end_ms"] = 38_000
    return edition, recording, timing


def test_a_removed_sentence_the_aligner_heard_nothing_of_is_not_listened_to():
    edition, recording, timing = unheard_book()
    aligner_says(timing, "a.mp3", 5, heard="", gap_ms=(38_100, 40_000), gain=250.0, needed=100.0)
    plan = plan2(edition, recording, timing)
    assert of_kind(plan, "removed") == []
    assert plan["removed_not_heard"] == [{
        "file": "a.mp3", "sentences": [5], "sentence_starts": [edition["sentences"][5]["start"]],
        "neighbours": [4, 6], "gap": [38_000, 40_000], "heard_gap_ms": [[38_100, 40_000]],
        "gain": [250.0], "needed": [100.0]}]
    # It is in the report, so the person sees what was not listened to.
    assert plan["report"]["removed_not_heard"] == plan["removed_not_heard"]


@pytest.mark.parametrize("change", [
    {"heard": "SENTENCE"},                  # the aligner heard letters there
    {"gap_ms": (37_000, 40_000)},           # more than 2.5 s of audio between the neighbours' words
    {"gap_ms": None},                       # a neighbour was not aligned: nothing measured
    {"gain": 150.0},                        # less than twice the gain the drop rule needed
    {"conf": {4: 0.3}},                     # a neighbour of low confidence
    {"aligned": {6: False}},                # a neighbour not aligned
    {"not_dropped": True},                  # never placed, not removed by the aligner
])
def test_a_removed_sentence_is_listened_to_without_all_of_the_evidence(change):
    book = {k: v for k, v in change.items() if k in ("conf", "aligned")}
    edition, recording, timing = unheard_book(**book)
    if change.get("not_dropped"):
        timing["files"][0]["forced"]["dropped_sentences"] = []
    else:
        said = {"heard": "", "gap_ms": (38_100, 40_000), "gain": 250.0, "needed": 100.0}
        said.update({k: v for k, v in change.items() if k in said})
        aligner_says(timing, "a.mp3", 5, **said)
    plan = plan2(edition, recording, timing)
    assert plan["removed_not_heard"] == []
    assert [i["sentences"] for i in of_kind(plan, "removed")] == [[5]]


# --- spot checks ---------------------------------------------------------------------------


def test_spot_checks_are_four_an_hour_of_5_s_each():
    edition, recording, timing = checked_book(
        durations={"a.mp3": 1_800_000, "b.mp3": 1_800_000}, count=200,
        placements={"a.mp3": [(i, 10_000 + 8_000 * i, 16_000 + 8_000 * i) for i in range(100)],
                    "b.mp3": [(i, 10_000 + 8_000 * (i - 100), 16_000 + 8_000 * (i - 100)) for i in range(100, 200)]})
    plan = plan2(edition, recording, timing)
    spots = of_kind(plan, "spot")
    assert len(spots) == math.ceil(check.SPOTS_PER_HOUR * 1.0)
    for spot in spots:
        entry = next(f for f in timing["files"] if f["name"] == spot["file"])
        start = next(s["start_ms"] for s in entry["sentences"] if s["id"] == spot["sentences"][0])
        assert spot["segments"] == [[start - 2_000, start + 3_000]]


def test_the_seeded_draw_of_version_2_is_its_own():
    edition, recording, timing = checked_book(
        count=200, durations={"a.mp3": 1_100_000, "b.mp3": 1_100_000},
        placements={"a.mp3": [(i, 10_000 + 10_000 * i, 18_000 + 10_000 * i) for i in range(100)],
                    "b.mp3": [(i, 10_000 + 10_000 * (i - 100), 18_000 + 10_000 * (i - 100)) for i in range(100, 200)]})
    v1 = [s["sentences"] for s in of_kind(make_plan(timing, edition, recording, timing_sha256=SHA), "spot")]
    v2 = [s["sentences"] for s in of_kind(plan2(edition, recording, timing), "spot")]
    assert v2 == [s["sentences"] for s in of_kind(plan2(edition, recording, timing), "spot")]
    assert v1 != v2


def test_version_2_plays_less_than_version_1():
    edition, recording, timing = checked_book(
        skips={"a.mp3": [(0, 8_000, "notice"), (112_000, 120_000, "closing")], "b.mp3": [(0, 8_000, "notice")]})
    drop(timing, "a.mp3", [5])
    v1 = make_plan(timing, edition, recording, timing_sha256=SHA)
    v2 = plan2(edition, recording, timing)
    assert len(v2["items"]) < len(v1["items"]) and v2["play_ms"] < v1["play_ms"]
    assert v2["play_ms"] == sum(b - a for i in v2["items"] for a, b in i["segments"])


# --- what the answers decide ------------------------------------------------------------------


GOOD = {"report": "read", "skip": "confirm", "file_start": "right", "file_end": "right", "spot": "right",
        "removed": "not_read", "no_text_file": "right"}


@pytest.fixture
def plan():
    edition, recording, timing = checked_book(skips={"a.mp3": [(0, 8_000, "notice")]})
    drop(timing, "a.mp3", [5])
    return plan2(edition, recording, timing)


def answers(plan, overrides=None):
    return [(overrides or {}).get(i["index"], GOOD[i["kind"]]) for i in plan["items"]]


NOTICE = {"file": "a.mp3", "start_ms": 0, "end_ms": 8_000, "kind": "notice"}


def test_a_right_start_confirms_the_notice_heard_with_it(plan):
    result = outcome(plan, answers(plan))
    assert result["verdict"] == "accepted" and result["confirmed_skips"] == [NOTICE]
    start = one(plan, "file_start", "a.mp3")["index"]
    result = outcome(plan, answers(plan, {start: "off"}))
    assert result["confirmed_skips"] == [NOTICE] and result["faults"] == 1


def test_book_text_inside_the_notice_refuses_it_and_is_a_fault(plan):
    start = one(plan, "file_start", "a.mp3")["index"]
    result = outcome(plan, answers(plan, {start: "skip_text"}))
    assert result["refused_skips"] == [NOTICE] and result["confirmed_skips"] == []
    assert result["faults"] == 1
    result = outcome(plan, answers(plan, {start: "cannot_tell"}))
    assert result["refused_skips"] == [NOTICE] and result["faults"] == 1


def test_a_wrong_start_still_rejects(plan):
    start = one(plan, "file_start", "a.mp3")["index"]
    assert outcome(plan, answers(plan, {start: "wrong"}))["verdict"] == "rejected"


def test_an_answer_the_item_does_not_offer_is_refused(plan):
    removed = one(plan, "removed", "a.mp3")
    assert "read_in_gap" not in removed["answers"]
    with pytest.raises(ValueError):
        outcome(plan, answers(plan, {removed["index"]: "read_in_gap"}))
    result = outcome(plan, answers(plan, {removed["index"]: "read_otherwise"}))
    assert result["faults"] == 1


# --- the command line ------------------------------------------------------------------------


def test_the_command_line_lists_the_items_of_either_version(tmp_path, monkeypatch, capsys):
    from support_score import write_json

    edition, recording, timing = unheard_book(skips={"a.mp3": [(0, 8_000, "notice")]})
    aligner_says(timing, "a.mp3", 5, heard="", gap_ms=(38_100, 40_000))
    write_json(tmp_path / "texts" / str(timing["edition"]["gutenberg_id"]) / "edition.json", edition)
    write_json(tmp_path / "recordings" / "42" / "recording.json", recording)
    write_json(tmp_path / "recordings" / "42" / "timing" / "c.json", timing)
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    assert check.main(["42", "--timing", "c"]) == 0
    assert capsys.readouterr().out.startswith("Checklist 1:")
    assert check.main(["42", "--timing", "c", "--checklist", "2"]) == 0
    out = capsys.readouterr().out
    assert out.startswith("Checklist 2:") and "not listened to" in out and "[5]" in out
    assert "skips 0.0-8.0 s" in out
