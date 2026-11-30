"""The checklist, docs/checklist.md: which items it asks, the spot-check rule, the verdict, the time."""
from __future__ import annotations

import math

import pytest

from libretto_tools import check
from libretto_tools.check import account, make_plan, outcome

from support_check import checked_book, drop

SHA = "ab" * 32


def plan_of(edition, recording, timing, sha=SHA):
    return make_plan(timing, edition, recording, timing_sha256=sha)


def kinds(plan):
    return [i["kind"] for i in plan["items"]]


def of_kind(plan, kind):
    return [i for i in plan["items"] if i["kind"] == kind]


# --- the fixed items ---------------------------------------------------------------------------


def test_the_report_comes_first_then_each_file_in_time_order():
    edition, recording, timing = checked_book(skips={"a.mp3": [(0, 8_000, "notice")]})
    plan = plan_of(edition, recording, timing)
    assert plan["checklist"] == check.CHECKLIST_VERSION == "1"
    assert plan["items"][0]["kind"] == "report"
    rest = plan["items"][1:]
    assert [i["index"] for i in plan["items"]] == list(range(len(plan["items"])))
    files = [i["file"] for i in rest]
    assert files == sorted(files, key=["a.mp3", "b.mp3"].index)
    for name in ("a.mp3", "b.mp3"):
        starts = [i["segments"][0][0] for i in rest if i["file"] == name]
        assert starts == sorted(starts)
    a = [i["kind"] for i in rest if i["file"] == "a.mp3"]
    assert a[0] == "skip" and a[1] == "file_start" and a[-1] == "file_end"


def test_every_proposed_skip_is_listened_to():
    edition, recording, timing = checked_book(
        skips={"a.mp3": [(0, 8_000, "notice")], "b.mp3": [(0, 20_000, "notice"), (110_000, 120_000, "closing")]},
        placements={
            "a.mp3": [(i, 10_000 + 5_000 * i, 14_000 + 5_000 * i) for i in range(20)],
            "b.mp3": [(i, 22_000 + 4_000 * (i - 20), 25_000 + 4_000 * (i - 20)) for i in range(20, 40)],
        },
    )
    skips = of_kind(plan_of(edition, recording, timing), "skip")
    assert [(s["file"], s["skip"]["start_ms"], s["skip"]["end_ms"]) for s in skips] == [
        ("a.mp3", 0, 8_000), ("b.mp3", 0, 20_000), ("b.mp3", 110_000, 120_000)]
    # A long skip is played at the edge that faces the book: its last (or first) 4 s and 1 s beyond.
    assert skips[0]["segments"] == [[4_000, 9_000]]
    assert skips[1]["segments"] == [[16_000, 21_000]]
    assert skips[2]["segments"] == [[109_000, 114_000]]
    # A short one is played whole, with 1 s either side.
    edition, recording, timing = checked_book(skips={"a.mp3": [(3_000, 7_000, "other")]})
    assert of_kind(plan_of(edition, recording, timing), "skip")[0]["segments"] == [[2_000, 8_000]]


def test_file_start_plays_from_the_end_of_the_notice_and_file_end_into_the_closing():
    edition, recording, timing = checked_book(skips={"a.mp3": [(0, 4_000, "notice"), (112_000, 120_000, "closing")]})
    plan = plan_of(edition, recording, timing)
    start = next(i for i in plan["items"] if i["kind"] == "file_start" and i["file"] == "a.mp3")
    end = next(i for i in plan["items"] if i["kind"] == "file_end" and i["file"] == "a.mp3")
    # First sentence at 10 s: from the notice's end (6 s of lead, within the 10 s limit) to 5 s in.
    assert start["segments"] == [[4_000, 15_000]] and start["sentences"] == [0]
    # Last sentence 19: 105-109 s; from 2 s before its start to the closing at 112 s.
    assert end["segments"] == [[103_000, 112_000]] and end["sentences"] == [19]
    # b.mp3 has no skips: at most 10 s before the first sentence, 8 s after the last.
    start_b = next(i for i in plan["items"] if i["kind"] == "file_start" and i["file"] == "b.mp3")
    end_b = next(i for i in plan["items"] if i["kind"] == "file_end" and i["file"] == "b.mp3")
    assert start_b["segments"] == [[0, 15_000]]
    assert end_b["segments"] == [[103_000, 117_000]]


def test_a_file_with_no_book_text_is_listened_to_at_its_start_and_middle():
    edition, recording, timing = checked_book(
        durations={"a.mp3": 120_000, "notice.mp3": 30_000, "b.mp3": 120_000})
    items = of_kind(plan_of(edition, recording, timing), "no_text_file")
    assert len(items) == 1 and items[0]["file"] == "notice.mp3"
    assert items[0]["segments"] == [[0, 8_000], [11_000, 19_000]]


def test_each_run_of_removed_or_unplaced_sentences_is_one_item():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5, 6])                       # two removed in a row: one item
    entry = timing["files"][0]
    entry["sentences"] = [s for s in entry["sentences"] if s["id"] != 12]  # never placed, not "dropped"
    items = of_kind(plan_of(edition, recording, timing), "removed")
    assert [i["sentences"] for i in items] == [[5, 6], [12]]
    first = items[0]
    # Between sentence 4 (30-34 s) and sentence 7 (45-49 s): the whole gap 34-45 s, with up to 6 s of
    # the sentence before and 4 s after.
    assert first["gap"] == [34_000, 45_000]
    assert first["segments"] == [[30_000, 49_000]]


def test_a_removed_sentence_can_be_restored_only_into_a_gap_that_fits_its_words():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5])
    # sentence 4 ends at 34 s, sentence 6 starts at 40 s: 6 s for one sentence of 4 words is too
    # much (2 s + 0.5 s a word = 4 s).
    item = of_kind(plan_of(edition, recording, timing), "removed")[0]
    assert item["restore"] is None and "4000" in item["restore_rule"]
    # Make room for exactly 3 s: sentence 4 ends later.
    timing["files"][0]["sentences"][4]["end_ms"] = 37_000
    item = of_kind(plan_of(edition, recording, timing), "removed")[0]
    assert item["restore"] == [{"id": 5, "start_ms": 37_000, "end_ms": 40_000}]


def test_restoring_two_sentences_shares_the_gap_by_their_words():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5, 6])
    timing["files"][0]["sentences"][4]["end_ms"] = 39_000  # gap 39-45 s for 8 words: allowed up to 6 s
    item = of_kind(plan_of(edition, recording, timing), "removed")[0]
    assert item["restore"] == [{"id": 5, "start_ms": 39_000, "end_ms": 42_000},
                               {"id": 6, "start_ms": 42_000, "end_ms": 45_000}]


def test_a_removed_sentence_before_the_first_placed_one_has_no_neighbour_and_cannot_be_restored():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [0])
    item = of_kind(plan_of(edition, recording, timing), "removed")[0]
    assert item["sentences"] == [0] and item["restore"] is None


# --- spot checks -----------------------------------------------------------------------------


def test_the_number_of_spot_checks_follows_the_hours_of_audio():
    edition, recording, timing = checked_book(durations={"a.mp3": 1_800_000, "b.mp3": 1_800_000},
                                              count=200,
                                              placements={
                                                  "a.mp3": [(i, 10_000 + 8_000 * i, 16_000 + 8_000 * i) for i in range(100)],
                                                  "b.mp3": [(i, 10_000 + 8_000 * (i - 100), 16_000 + 8_000 * (i - 100)) for i in range(100, 200)],
                                              })
    plan = plan_of(edition, recording, timing)
    assert plan["audio_ms"] == 3_600_000
    assert len(of_kind(plan, "spot")) == math.ceil(check.SPOTS_PER_HOUR * 1.0)


def test_spot_checks_take_each_signal_in_turn():
    count = 200
    placements = {"a.mp3": [], "b.mp3": []}
    t = 10_000
    for i in range(100):
        length = 20_000 if i == 70 else 6_000   # sentence 70 is far too long for its four words
        placements["a.mp3"].append((i, t, t + length))
        t += length + (9_000 if i == 40 else 1_000)  # a 9 s stretch with nothing lit after 40
    t = 10_000
    for i in range(100, 200):
        placements["b.mp3"].append((i, t, t + 6_000))
        t += 7_000
    edition, recording, timing = checked_book(
        count=count, durations={"a.mp3": 3_600_000, "b.mp3": 3_600_000}, placements=placements,
        conf={150: 0.05, 151: 0.10, 149: 0.10, 20: 0.30}, aligned={120: False})
    spots = of_kind(plan_of(edition, recording, timing), "spot")
    assert len(spots) == 2 * check.SPOTS_PER_HOUR >= 5
    by_signal = {}
    for s in sorted(spots, key=lambda s: s["pick"]):
        by_signal.setdefault(s["signal"], []).append(s)
    # Taken in this order: not aligned, lowest-confidence stretch, longest stretch with nothing lit,
    # most unusual length, then a seeded draw.
    order = [s["signal"] for s in sorted(spots, key=lambda s: s["pick"])]
    assert order[:5] == ["not_aligned", "low_conf", "gap", "length", "random"]
    assert by_signal["not_aligned"][0]["sentences"] == [120]
    assert by_signal["low_conf"][0]["sentences"] == [150]
    gap = by_signal["gap"][0]
    assert gap["file"] == "a.mp3" and gap["gap"] == [placements["a.mp3"][40][2], placements["a.mp3"][41][1]]
    assert by_signal["length"][0]["sentences"] == [70]


def test_spot_checks_do_not_repeat_what_another_item_already_plays():
    edition, recording, timing = checked_book(conf={0: 0.01, 1: 0.01, 2: 0.01})
    plan = plan_of(edition, recording, timing)
    spots = of_kind(plan, "spot")
    assert spots and all(s["sentences"] != [0] for s in spots)  # sentence 0 is the file start item
    for spot in spots:
        for other in plan["items"]:
            if other is spot or other["file"] != spot["file"]:
                continue
            for a, b in spot["segments"]:
                for c, d in other["segments"]:
                    assert b <= c or d <= a, (spot, other)


def test_the_spot_rule_is_fixed_by_the_timing_files_checksum():
    edition, recording, timing = checked_book(count=200, durations={"a.mp3": 1_100_000, "b.mp3": 1_100_000},
                                              placements={
                                                  "a.mp3": [(i, 10_000 + 10_000 * i, 18_000 + 10_000 * i) for i in range(100)],
                                                  "b.mp3": [(i, 10_000 + 10_000 * (i - 100), 18_000 + 10_000 * (i - 100)) for i in range(100, 200)],
                                              })
    one = [s["sentences"] for s in of_kind(plan_of(edition, recording, timing, "11" * 32), "spot")]
    again = [s["sentences"] for s in of_kind(plan_of(edition, recording, timing, "11" * 32), "spot")]
    other = [s["sentences"] for s in of_kind(plan_of(edition, recording, timing, "22" * 32), "spot")]
    assert one == again
    assert one != other  # with every confidence equal, only the seeded draws decide


def test_the_plan_says_how_much_it_plays():
    edition, recording, timing = checked_book()
    plan = plan_of(edition, recording, timing)
    assert plan["play_ms"] == sum(b - a for i in plan["items"] for a, b in i.get("segments") or [])


# --- the report ------------------------------------------------------------------------------


def test_the_report_refuses_what_the_matcher_refused():
    edition, recording, timing = checked_book()
    timing["accepted"] = {"accepted": False, "reasons": ["too few words matched"]}
    plan = plan_of(edition, recording, timing)
    assert plan["report"]["refuses"]
    assert any("too few words matched" in r for r in plan["report"]["refusals"])


def test_the_report_refuses_a_file_that_is_not_matched():
    edition, recording, timing = checked_book()
    timing["files"][1]["state"] = "partly_matched"
    assert any("b.mp3" in r for r in plan_of(edition, recording, timing)["report"]["refusals"])


def test_the_report_of_a_good_timing_refuses_nothing_and_describes_each_file():
    edition, recording, timing = checked_book(conf={3: 0.2})
    report = plan_of(edition, recording, timing)["report"]
    assert report["refuses"] is False and report["refusals"] == []
    a = report["files"][0]
    assert a["name"] == "a.mp3" and a["placed"] == 20 and a["low_conf"] == 1 and a["not_aligned"] == 0


# --- the verdict -----------------------------------------------------------------------------


def answer_all(plan, value_by_kind, overrides=None):
    answers = []
    for item in plan["items"]:
        answers.append((overrides or {}).get(item["index"], value_by_kind[item["kind"]]))
    return answers


GOOD = {"report": "read", "skip": "confirm", "file_start": "right", "file_end": "right", "spot": "right",
        "removed": "not_read", "no_text_file": "right"}


@pytest.fixture
def plan():
    edition, recording, timing = checked_book(skips={"a.mp3": [(0, 8_000, "notice")]})
    drop(timing, "a.mp3", [5])
    timing["files"][0]["sentences"][4]["end_ms"] = 37_000
    return plan_of(edition, recording, timing)


def test_all_right_is_accepted(plan):
    result = outcome(plan, answer_all(plan, GOOD))
    assert result["verdict"] == "accepted" and result["reasons"] == []
    assert result["confirmed_skips"] == [{"file": "a.mp3", "start_ms": 0, "end_ms": 8_000, "kind": "notice"}]
    assert result["refused_skips"] == [] and result["restored"] == []


def test_unfinished_has_no_verdict(plan):
    answers = answer_all(plan, GOOD)
    answers[-1] = None
    assert outcome(plan, answers)["verdict"] is None


def test_a_refused_skip_keeps_the_audio_and_is_not_a_rejection(plan):
    skip = of_kind(plan, "skip")[0]["index"]
    result = outcome(plan, answer_all(plan, GOOD, {skip: "refuse"}))
    assert result["verdict"] == "accepted"
    assert result["confirmed_skips"] == []
    assert result["refused_skips"] == [{"file": "a.mp3", "start_ms": 0, "end_ms": 8_000, "kind": "notice"}]


def test_a_skip_that_cannot_be_told_is_refused(plan):
    skip = of_kind(plan, "skip")[0]["index"]
    result = outcome(plan, answer_all(plan, GOOD, {skip: "cannot_tell"}))
    assert result["verdict"] == "accepted" and result["confirmed_skips"] == []


def test_a_wrong_highlight_rejects_at_once(plan):
    start = of_kind(plan, "file_start")[0]["index"]
    answers = [None] * len(plan["items"])
    answers[0] = "read"
    answers[start] = "wrong"
    result = outcome(plan, answers)
    assert result["verdict"] == "rejected"
    assert any("a.mp3" in r and "wrong" in r for r in result["reasons"])


def test_a_report_that_refuses_rejects_once_it_is_read():
    edition, recording, timing = checked_book()
    timing["accepted"] = {"accepted": False, "reasons": ["no"]}
    plan = plan_of(edition, recording, timing)
    answers = [None] * len(plan["items"])
    assert outcome(plan, answers)["verdict"] is None
    answers[0] = "read"
    assert outcome(plan, answers)["verdict"] == "rejected"


def test_faults_are_allowed_up_to_a_quarter_of_the_places_looked_at(plan):
    places = [i["index"] for i in plan["items"] if i["kind"] in check.FAULT_KINDS]
    allowed = len(places) // 4
    assert allowed >= 1
    some = {index: "off" for index in places[:allowed]}
    result = outcome(plan, answer_all(plan, GOOD, some))
    assert result["verdict"] == "accepted" and result["faults"] == allowed
    one_more = {index: "cannot_tell" for index in places[: allowed + 1]}
    result = outcome(plan, answer_all(plan, GOOD, one_more))
    assert result["verdict"] == "rejected" and result["faults"] == allowed + 1


def test_a_removed_sentence_heard_in_the_gap_is_restored(plan):
    removed = of_kind(plan, "removed")[0]
    result = outcome(plan, answer_all(plan, GOOD, {removed["index"]: "read_in_gap"}))
    assert result["verdict"] == "accepted" and result["faults"] == 0
    assert result["restored"] == [{"file": "a.mp3", "id": 5, "start_ms": 37_000, "end_ms": 40_000}]


def test_a_removed_sentence_heard_otherwise_is_a_fault(plan):
    removed = of_kind(plan, "removed")[0]
    result = outcome(plan, answer_all(plan, GOOD, {removed["index"]: "read_otherwise"}))
    assert result["faults"] == 1 and result["restored"] == []


def test_a_removed_sentence_heard_in_a_gap_too_large_is_a_fault_not_a_repair():
    edition, recording, timing = checked_book()
    drop(timing, "a.mp3", [5])
    plan = plan_of(edition, recording, timing)
    removed = of_kind(plan, "removed")[0]
    assert removed["restore"] is None
    result = outcome(plan, answer_all(plan, GOOD, {removed["index"]: "read_in_gap"}))
    assert result["faults"] == 1 and result["restored"] == []


def test_an_answer_must_be_one_the_item_allows(plan):
    with pytest.raises(ValueError):
        outcome(plan, answer_all(plan, GOOD, {0: "right"}))


# --- the time ----------------------------------------------------------------------------------


def test_time_counts_while_playing_and_shortly_after_each_key():
    events = [[0, "begin"], [0, "show", 0], [4_000, "answer"], [4_000, "show", 1], [4_000, "play"],
              [14_000, "stop"], [16_000, "answer"], [16_000, "show", 2]]
    result = account(events)
    assert result["counted_ms"] == 16_000
    assert result["items"] == {0: 4_000, 1: 12_000}


def test_silence_beyond_the_idle_limit_is_not_counted():
    cap = check.IDLE_CAP_MS
    events = [[0, "begin"], [0, "show", 0], [cap + 100_000, "answer"]]
    result = account(events)
    assert result["counted_ms"] == cap and result["idle_ms"] == 100_000


def test_playing_is_counted_however_long():
    events = [[0, "show", 1], [0, "play"], [90_000, "stop"], [91_000, "answer"]]
    assert account(events)["counted_ms"] == 91_000


def test_a_hidden_page_and_a_pause_are_not_counted():
    events = [[0, "show", 1], [2_000, "hidden"], [600_000, "visible"], [601_000, "pause"],
              [900_000, "resume"], [903_000, "answer"]]
    result = account(events)
    assert result["counted_ms"] == 2_000 + 1_000 + 3_000
    assert result["away_ms"] == 598_000 + 299_000


def test_a_key_press_restarts_the_idle_allowance():
    cap = check.IDLE_CAP_MS
    events = [[0, "show", 1], [cap - 1_000, "input"], [2 * cap - 2_000, "answer"]]
    assert account(events)["counted_ms"] == 2 * cap - 2_000


@pytest.mark.parametrize("events", [
    [[5, "show", 1], [3, "answer"]],          # time goes backwards
    [[0, "dance"]],                            # unknown event
    [["x", "show", 1]],                        # not a number
])
def test_bad_events_are_refused(events):
    with pytest.raises(ValueError):
        check.check_events(events)
