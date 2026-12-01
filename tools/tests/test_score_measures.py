"""Each per-work measure of the Phase 0 score, on hand-computed synthetic cases."""
import pytest

from libretto_tools.score_measures import (
    Placement,
    coarse_placement,
    main_score,
    passage_wrong,
    repeat_agreement,
    sampled_placement,
    skip_overlaps,
    spans_from_labels,
    transcript_difference,
    word_error_rate,
)

from support_score import item, make_edition, make_labels, make_recording, make_timing, numbered_edition

A, B = "a.mp3", "b.mp3"


def truth(i):
    """Labelled start of sentence i: sentences 0-19 in a.mp3, 20-39 in b.mp3, 5 s apart."""
    return (A, 5_000 * i + 500) if i < 20 else (B, 5_000 * (i - 20) + 500)


def placement_with_errors(errors):
    """A timing where sentence i starts at its truth plus errors[i] (None: not placed, "other": in the
    other file)."""
    files = {A: [], B: []}
    for i, error in enumerate(errors):
        name, time = truth(i)
        if error is None:
            continue
        if error == "other":
            name = B if name == A else A
            time = 199_000 - i  # away from everything else
            error = 0
        files[name].append((i, time + error, time + error + 100))
    for name in files:
        files[name].sort(key=lambda row: row[1])
    return files


def main_labels(edition, count, statuses=None):
    items = []
    for i in range(count):
        status = (statuses or {}).get(i, "marked")
        name, time = truth(i)
        items.append(item("main", name, i, status, time if status == "marked" else None))
    return make_labels(edition, items)


@pytest.fixture
def edition():
    return numbered_edition(40)


@pytest.fixture
def recording():
    return make_recording({A: 200_000, B: 200_000, "c.mp3": 30_000})


def timing_placement(edition, recording, files, skips=None):
    return Placement.from_timing(make_timing(edition, recording, files, skips=skips))


# --- main score ----------------------------------------------------------------------------


def test_main_score_counts_misses_including_unplaced_and_other_file(edition, recording):
    errors = [10 * i for i in range(20)] + [100, -200, 300, -400, 1000, -1000, 1001, -1500, None, "other"]
    placement = timing_placement(edition, recording, placement_with_errors(errors))
    result = main_score(main_labels(edition, 30), placement)
    assert result["valid"] is True
    assert result["marked"] == 30
    assert result["hits"] == 26
    assert result["share"] == pytest.approx(26 / 30)
    assert result["unplaced"] == [28]
    assert result["other_file"] == [29]
    assert {m["sentence"]: m["error_ms"] for m in result["misses"]} == {26: 1001, 27: -1500, 28: None, 29: None}
    # Signed errors over the 28 sentences placed in their own file: the 14th and 15th are 90 and 100.
    assert result["median_error_ms"] == 95
    # Two sentences have no error at all, so the 29th of 30 absolute errors is unbounded.
    assert result["p95_abs_error_ms"] is None


def test_p95_is_the_29th_of_30_absolute_errors(edition, recording):
    errors = [0] * 28 + [2000, None]
    placement = timing_placement(edition, recording, placement_with_errors(errors))
    result = main_score(main_labels(edition, 30), placement)
    assert result["hits"] == 28
    assert result["p95_abs_error_ms"] == 2000
    assert result["median_error_ms"] == 0


def test_early_is_negative(edition, recording):
    placement = timing_placement(edition, recording, placement_with_errors([-300] * 30))
    assert main_score(main_labels(edition, 30), placement)["median_error_ms"] == -300


def test_fewer_than_30_marked_is_not_valid(edition, recording):
    placement = timing_placement(edition, recording, placement_with_errors([0] * 32))
    labels = main_labels(edition, 32, {3: "not_read_aloud", 9: "cannot_tell", 20: "not_found"})
    result = main_score(labels, placement)
    assert result["marked"] == 29
    assert result["valid"] is False
    assert result["passed_over"] == {"not_read_aloud": 1, "cannot_tell": 1, "not_found": 1}


def test_only_the_first_30_marked_count_and_repeats_are_left_out(edition, recording):
    errors = [0] * 30 + [5000, 5000]
    placement = timing_placement(edition, recording, placement_with_errors(errors))
    labels = main_labels(edition, 32)
    name, time = truth(0)
    labels["items"].append(item("main", name, 0, "marked", time + 4000, repeat_of=0))
    result = main_score(labels, placement)
    assert result["marked"] == 30 and result["hits"] == 30


def test_the_score_reads_a_pack_the_same_way(edition, recording):
    from libretto_tools.pack import build_pack

    files = placement_with_errors([0] * 29 + [None])
    timing = make_timing(edition, recording, files)
    built = build_pack(edition, recording, timing, reviewed=True, checklist="1", minutes=1)
    result = main_score(main_labels(edition, 30), Placement.from_pack(built))
    assert result["hits"] == 29 and result["unplaced"] == [29]


# --- wrong-highlight stretch ---------------------------------------------------------------


def passage_labels(edition):
    items = [
        item("passage", A, 2, time_ms=10_000),
        item("passage", A, 3, time_ms=15_000),
        item("passage", A, 4, time_ms=20_000),
        item("no_highlight", A, None, time_ms=25_000, end_ms=28_000),
        item("passage", A, 5, time_ms=28_000),
        item("passage", A, 6, time_ms=34_000),
    ]
    return make_labels(edition, items, passage={"file": A, "start_ms": 10_000, "end_ms": 40_000})


def test_longest_wrong_stretch_counts_nothing_highlighted_during_speech(edition, recording):
    placement = timing_placement(
        edition,
        recording,
        {A: [(2, 10_000, 14_800), (3, 15_200, 19_900), (4, 20_000, 27_000), (5, 28_000, 33_000), (6, 36_000, 39_000)]},
    )
    result = passage_wrong(passage_labels(edition), placement)
    assert result["measured"] is True
    # Wrong: 14.8-15.2 s (nothing shown), 19.9-20 s, 25-27 s (sentence 4 shown during a no_highlight
    # stretch), 33-36 s (nothing shown while 5 then 6 are read), 39-40 s.
    assert result["longest_wrong_ms"] == 3_000
    assert result["wrong_total_ms"] == 400 + 100 + 2_000 + 3_000 + 1_000
    assert [(r["start_ms"], r["end_ms"]) for r in result["runs"]] == [
        (14_800, 15_200), (19_900, 20_000), (25_000, 27_000), (33_000, 36_000), (39_000, 40_000)
    ]


def test_a_different_sentence_highlighted_is_wrong(edition, recording):
    placement = timing_placement(
        edition,
        recording,
        {A: [(2, 10_000, 15_000), (3, 15_000, 17_000), (4, 17_000, 25_000), (5, 28_000, 34_000), (6, 34_000, 40_000)]},
    )
    result = passage_wrong(passage_labels(edition), placement)
    assert result["longest_wrong_ms"] == 3_000
    assert result["runs"][0]["screen"] == 4 and result["runs"][0]["expected"] == 3
    assert result["wrong_total_ms"] == 3_000


def test_nothing_highlighted_during_a_no_highlight_stretch_is_right(edition, recording):
    placement = timing_placement(
        edition,
        recording,
        {A: [(2, 10_000, 15_000), (3, 15_000, 20_000), (4, 20_000, 25_000), (5, 28_000, 34_000), (6, 34_000, 40_000)]},
    )
    result = passage_wrong(passage_labels(edition), placement)
    assert result["longest_wrong_ms"] == 0 and result["runs"] == []


def test_passage_placed_in_another_file_is_wrong_throughout(edition, recording):
    placement = timing_placement(edition, recording, {B: [(i, 1_000 * i, 1_000 * i + 900) for i in range(2, 7)]})
    result = passage_wrong(passage_labels(edition), placement)
    assert result["longest_wrong_ms"] == 15_000  # 10-25 s; 25-28 s is right (nothing), then 28-40 s
    assert result["wrong_total_ms"] == 27_000


def test_no_passage_means_not_measured(edition, recording):
    placement = timing_placement(edition, recording, {A: [(0, 0, 100)]})
    result = passage_wrong(make_labels(edition, []), placement)
    assert result["measured"] is False and result["longest_wrong_ms"] is None


# --- sampled placement ---------------------------------------------------------------------


def boundary_labels(edition):
    return make_labels(
        edition,
        [
            item("file_first", A, 0, time_ms=500),
            item("file_last", A, 19, time_ms=95_500),
            item("file_middle", A, 10, time_ms=50_700),
            item("file_first", B, 20, time_ms=500),
            item("file_last", B, 39, time_ms=95_500),
            item("file_middle", B, 30, time_ms=50_700),
            item("file_first", "c.mp3", None, status="no_book_text"),
            item("file_last", "c.mp3", None, status="no_book_text"),
            item("file_middle", A, 5, status="cannot_tell"),
        ],
    )


def test_sampled_placement_within_one_sentence(edition, recording):
    files = {
        A: [(i, 5_000 * i + 500, 5_000 * i + 4_000) for i in range(1, 20)],  # first is 1: within one
        B: [(i, 5_000 * (i - 20) + 500, 5_000 * (i - 20) + 4_000) for i in range(22, 39)],  # first 22, last 38
    }
    # In b.mp3, move sentences 29-38 12 s later, so that the latest sentence started at 50.7 s is 28.
    files[B] = [(i, s + (12_000 if i >= 29 else 0), e + (12_000 if i >= 29 else 0)) for i, s, e in files[B]]
    result = sampled_placement(boundary_labels(edition), timing_placement(edition, recording, files))
    verdicts = {(r["kind"], r["file"]): (r["found"], r["right"]) for r in result["items"]}
    # a.mp3's middle was answered twice; the later answer, "cannot tell", is the one in force
    # (formats.md section 6), so that boundary is not checked.
    assert verdicts == {
        ("file_first", A): (1, True),
        ("file_last", A): (19, True),
        ("file_first", B): (22, False),
        ("file_last", B): (38, True),
        ("file_middle", B): (28, False),
        ("file_first", "c.mp3"): (None, True),
        ("file_last", "c.mp3"): (None, True),
    }
    assert result["checked"] == 7 and result["right"] == 5 and result["all_right"] is False
    assert result["unchecked"] == 1


def test_a_corrected_answer_counts_once_with_its_last_value(edition, recording):
    # The listener marked sentence 3 at a wrong time, went on, then came back and marked it again.
    errors = [0] * 32
    placement = timing_placement(edition, recording, placement_with_errors(errors))
    labels = main_labels(edition, 31)
    name, time = truth(3)
    labels["items"][3]["time_ms"] = time + 4_000
    labels["items"].append(item("main", name, 3, "marked", time))
    result = main_score(labels, placement)
    assert result["marked"] == 30 and result["hits"] == 30
    # in the order of the list: sentence 3 is still the fourth, so sentence 30 is left out
    assert result["misses"] == []
    labels["items"][-1]["time_ms"] = time + 4_000
    labels["items"][3]["time_ms"] = time
    assert main_score(labels, placement)["hits"] == 29


def test_a_corrected_boundary_counts_with_its_last_value(edition, recording):
    files = {A: [(i, 5_000 * i + 500, 5_000 * i + 4_000) for i in range(20)]}
    labels = make_labels(edition, [item("file_first", A, 5, time_ms=25_500), item("file_last", A, 19, time_ms=95_500),
                                   item("file_first", A, 0, time_ms=500)])
    result = sampled_placement(labels, timing_placement(edition, recording, files))
    assert result["checked"] == 2 and result["all_right"] is True
    assert spans_from_labels(labels) == {A: (0, 19)}


def test_a_notice_file_with_sentences_placed_in_it_is_wrong(edition, recording):
    files = {A: [(i, 5_000 * i + 500, 5_000 * i + 4_000) for i in range(20)], "c.mp3": [(20, 0, 1_000)]}
    labels = make_labels(edition, [item("file_first", "c.mp3", None, status="no_book_text")])
    result = sampled_placement(labels, timing_placement(edition, recording, files))
    assert result["all_right"] is False


def test_a_boundary_in_a_file_the_timing_leaves_empty_is_wrong(edition, recording):
    labels = make_labels(edition, [item("file_first", B, 20, time_ms=500)])
    result = sampled_placement(labels, timing_placement(edition, recording, {A: [(0, 500, 1_000)]}))
    assert result["items"][0]["found"] is None and result["all_right"] is False


# --- skips ---------------------------------------------------------------------------------


def test_skips_that_overlap_a_labelled_sentence(edition, recording):
    labels = passage_labels(edition)
    labels["items"].append(item("main", B, 30, time_ms=50_500))
    placement = timing_placement(
        edition,
        recording,
        {A: [(2, 10_000, 15_000)]},
        skips={
            A: [(0, 9_999, "notice"), (12_000, 13_000, "other")],  # the second is inside sentence 2
            B: [(50_000, 50_501, "notice"), (0, 400, "notice")],
        },
    )
    result = skip_overlaps(labels, placement)
    assert result["checked"] == 4
    assert [(o["file"], o["start_ms"], o["sentence"]) for o in result["overlapping"]] == [
        (A, 12_000, 2),
        (B, 50_000, 30),
    ]


# --- coarse placement ----------------------------------------------------------------------


def test_coarse_placement_by_word_count_between_labelled_boundaries():
    edition = make_edition(
        [["One two three four.", "Five six.", "Seven eight nine ten eleven twelve.", "Thirteen.", "Fourteen fifteen."]]
    )
    labels = make_labels(
        edition,
        [
            item("file_first", A, 0, time_ms=1_000),
            item("file_last", A, 4, time_ms=14_000),
            item("main", A, 2, time_ms=7_000),
            item("main", A, 1, time_ms=4_000),
            item("main", A, 3, time_ms=12_000),
            item("main", B, 0, time_ms=1_000),  # no boundaries for b.mp3 (another sentence: one answer each)
        ],
    )
    result = coarse_placement(edition, labels)
    rows = {r["sentence"]: r for r in result["items"]}
    # Words 0 to 13 between the boundaries, spread over 1 s to 14 s: one word per second.
    assert rows[2]["estimated_ms"] == 7_000 and rows[2]["error_ms"] == 0 and rows[2]["error_words"] == 0
    assert rows[1]["estimated_ms"] == 5_000 and rows[1]["error_ms"] == 1_000 and rows[1]["error_words"] == -1
    assert rows[3]["error_ms"] == 1_000 and rows[3]["error_words"] == -1
    assert result["estimated"] == 3 and result["not_estimated"] == 1
    assert result["median_error_ms"] == 1_000 and result["median_error_words"] == -1
    assert result["p95_abs_error_ms"] == 1_000 and result["p95_abs_error_words"] == 1
    # Ahead: the estimate puts the listener further on than the truth. Here it never does.
    assert result["max_ahead_ms"] == 0 and result["max_ahead_words"] == 0


# --- transcript difference -----------------------------------------------------------------


def test_word_error_rate_counts_substitutions_deletions_and_insertions():
    assert word_error_rate("a b c d".split(), "a x c d e".split()) == 2
    assert word_error_rate("a b c".split(), []) == 3
    assert word_error_rate([], "a b".split()) == 2
    assert word_error_rate("the cat sat".split(), "the cat sat".split()) == 0


def test_transcript_difference_over_each_files_span():
    edition = make_edition([["One two three four.", "Five six."], ["Seven, eight!"]])
    recognitions = {
        A: {"segments": [{"start_ms": 0, "end_ms": 1, "text": " One two tree"}, {"start_ms": 1, "end_ms": 2, "text": " four, five."}]},
        B: {"segments": [{"start_ms": 0, "end_ms": 1, "text": " Seven eight."}]},
    }
    result = transcript_difference(edition, recognitions, {A: (0, 1), B: (2, 2)})
    rows = {r["file"]: r for r in result["files"]}
    assert rows[A]["book_words"] == 6 and rows[A]["edits"] == 2
    assert rows[A]["wer"] == pytest.approx(2 / 6)
    assert rows[B]["wer"] == 0
    assert result["wer"] == pytest.approx(2 / 8)


def test_spans_come_from_labelled_boundaries():
    edition = numbered_edition(10)
    labels = make_labels(
        edition,
        [item("file_first", A, 0, time_ms=1), item("file_last", A, 4, time_ms=2), item("file_first", B, 5, time_ms=1)],
    )
    assert spans_from_labels(labels) == {A: (0, 4)}


# --- repeat agreement ----------------------------------------------------------------------


def test_repeat_agreement_follows_the_proposal():
    edition = numbered_edition(10)
    items = [
        item("main", A, 1, time_ms=1_000),  # 0
        item("main", A, 2, status="not_read_aloud"),  # 1
        item("file_first", A, 0, time_ms=500),  # 2
        item("main", A, 1, time_ms=1_250, repeat_of=0),  # agrees: 250 ms
        item("main", A, 2, status="not_read_aloud", repeat_of=1),  # agrees: same status
        item("file_first", A, 1, time_ms=900, repeat_of=2),  # disagrees: another sentence
        item("main", A, 1, time_ms=1_301, repeat_of=0),  # disagrees: 301 ms
        item("main", A, 2, time_ms=4_000, repeat_of=1),  # disagrees: status changed
    ]
    result = repeat_agreement(make_labels(edition, items))
    assert result["repeats"] == 5 and result["agree"] == 2
    assert result["share"] == pytest.approx(0.4)
    assert result["ok"] is False
    assert len(result["disagreements"]) == 3


def test_exactly_90_percent_agreement_is_enough():
    edition = numbered_edition(10)
    items = [item("main", A, 1, time_ms=1_000)]
    items += [item("main", A, 1, time_ms=1_000 + 300, repeat_of=0) for _ in range(9)]
    items += [item("main", A, 1, time_ms=2_000, repeat_of=0)]
    result = repeat_agreement(make_labels(edition, items))
    assert result["repeats"] == 10 and result["agree"] == 9 and result["ok"] is True


def test_no_repeats_shows_nothing():
    result = repeat_agreement(make_labels(numbered_edition(3), [item("main", A, 1, time_ms=1)]))
    assert result["repeats"] == 0 and result["share"] is None and result["ok"] is False
