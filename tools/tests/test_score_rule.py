"""The Phase 0 decision rule (proposal section 11, "The rule") on a table of batches."""
import pytest

from libretto_tools.score_rule import Batch, Thresholds, WorkResult, decide

CONTROLS = {"other translation": True, "chapter removed": True, "files reordered": True}


def work(name, hits=30, marked=30, accepted=True, **kw):
    values = dict(
        work=name,
        accepted=accepted,
        marked=marked,
        hits=hits,
        longest_wrong_ms=2_000,
        placements_checked=8,
        placements_right=8,
        skips_into_book=0,
        repeats=3,
        repeats_agree=3,
        checking_minutes=10.0,
        audio_hours=4.0,
    )
    values.update(kw)
    return WorkResult(**values)


def six(*hits, **kw):
    """Six accepted works with these hits out of 30 (30 when not given)."""
    hits = list(hits) + [30] * (6 - len(hits))
    return [work(f"w{i}", h, **kw) for i, h in enumerate(hits)]


def batch(test, **kw):
    kw.setdefault("controls", CONTROLS)
    return Batch(test=test, **kw)


def test_all_perfect_is_go():
    result = decide(batch(six()))
    assert result["outcome"] == "go"
    assert result["pooled"] == {"hits": 180, "marked": 180, "share": 1.0}


def test_exactly_95_percent_is_go():
    result = decide(batch(six(28, 28, 28, 29, 29, 29)))  # 171 of 180
    assert result["pooled"]["hits"] == 171
    assert result["outcome"] == "go"


def test_96_percent_with_one_accepted_work_at_79_percent_is_stop():
    test = [work(f"w{i}", 100, 100) for i in range(5)] + [work("w5", 79, 100)]
    result = decide(batch(test))
    assert result["pooled"]["share"] == pytest.approx(579 / 600)
    assert result["outcome"] == "stop"
    assert any("w5" in r and "80%" in r for r in result["reasons"])


def test_a_rejected_work_below_the_floor_does_not_count():
    result = decide(batch(six(10, accepted=True)[1:] + [work("bad", 10, accepted=False)]))
    assert result["outcome"] == "go"


def test_94_percent_where_a_perfect_reserve_could_reach_95_is_extend():
    result = decide(batch(six(28, 28, 28, 28, 28, 29)))  # 169 of 180 = 93.9%
    assert result["outcome"] == "extend"
    assert any("reserve" in r for r in result["reasons"])


def test_94_percent_where_the_reserve_could_not_reach_95_is_stop():
    # With one reserve work: (169 + 30) / 210 = 94.8%.
    result = decide(batch(six(28, 28, 28, 28, 28, 29)), Thresholds(reserve_works=1))
    assert result["outcome"] == "stop"


def test_90_percent_over_six_works_cannot_reach_95_and_stops():
    result = decide(batch(six(27, 27, 27, 27, 27, 27)))  # (162 + 120) / 300 = 94%
    assert result["outcome"] == "stop"


def test_under_90_percent_is_stop():
    result = decide(batch(six(26, 26, 26, 26, 26, 26)))
    assert result["outcome"] == "stop"


def test_the_reserve_brings_the_total_to_95_and_is_go():
    reserve = [work(f"r{i}") for i in range(4)]
    result = decide(batch(six(28, 28, 28, 28, 28, 29), reserve=reserve))  # (169 + 120) / 300
    assert result["outcome"] == "go"
    assert result["pooled"]["marked"] == 300


def test_the_reserve_falling_short_is_stop():
    reserve = [work(f"r{i}", 27) for i in range(4)]
    result = decide(batch(six(28, 28, 28, 28, 28, 29), reserve=reserve))  # 277 / 300
    assert result["outcome"] == "stop"


def test_with_the_reserve_at_least_seven_of_ten_must_be_accepted():
    reserve = [work(f"r{i}", accepted=False) for i in range(4)]
    test = six(28, 28, 28, 28, 28, 29)[:5] + [work("w5", 30, accepted=False)]
    # Five accepted test works at 140 of 150 = 93.3%: a perfect reserve could reach 260/270 = 96.3%.
    assert decide(batch(test))["outcome"] == "extend"
    result = decide(batch(test, reserve=reserve))
    assert result["outcome"] == "stop"
    assert any("7" in r for r in result["reasons"])


def test_the_reserve_is_not_used_twice():
    # After the reserve, 281 of 300 = 93.7% is in the band that would otherwise extend.
    reserve = [work(f"r{i}", 28) for i in range(4)]
    result = decide(batch(six(28, 28, 28, 28, 28, 29), reserve=reserve))
    assert result["outcome"] == "stop"


def test_a_skip_into_book_content_is_stop_whatever_the_score():
    test = six()
    test[2].skips_into_book = 1
    result = decide(batch(test))
    assert result["outcome"] == "stop"
    assert any("skip" in r for r in result["reasons"])


def test_three_of_six_accepted_is_stop():
    test = six()
    for w in test[:3]:
        w.accepted = False
    assert decide(batch(test))["outcome"] == "stop"


def test_four_of_six_accepted_is_enough():
    test = six(checking_minutes=5)  # 30 minutes over 16 accepted hours
    for w in test[:2]:
        w.accepted = False
    assert decide(batch(test))["outcome"] == "go"


def test_a_control_that_failed_is_stop():
    result = decide(batch(six(), controls={**CONTROLS, "chapter removed": False}))
    assert result["outcome"] == "stop"
    assert any("chapter removed" in r for r in result["reasons"])


def test_no_control_results_is_stop():
    assert decide(batch(six(), controls={}))["outcome"] == "stop"


def test_a_wrong_sampled_placement_in_an_accepted_work_is_stop():
    test = six()
    test[0].placements_right = 7
    assert decide(batch(test))["outcome"] == "stop"


def test_a_wrong_stretch_over_10_seconds_is_stop_and_exactly_10_is_not():
    test = six()
    test[0].longest_wrong_ms = 10_000
    assert decide(batch(test))["outcome"] == "go"
    test[0].longest_wrong_ms = 10_001
    assert decide(batch(test))["outcome"] == "stop"


def test_checking_cost_counts_rejected_works_against_accepted_hours():
    test = six()
    test[0].accepted = False
    test[0].checking_minutes = 31  # 81 minutes over 20 accepted hours = 4.05 min/h
    result = decide(batch(test))
    assert result["outcome"] == "stop"
    assert result["checking_minutes_per_hour"] == pytest.approx(81 / 20)
    test[0].checking_minutes = 10  # 60 / 20 = 3.0
    assert decide(batch(test))["outcome"] == "go"


def test_all_failed_conditions_are_reported():
    test = six()
    test[0].skips_into_book = 2
    test[1].longest_wrong_ms = 30_000
    result = decide(batch(test, controls={"x": False}))
    assert len(result["reasons"]) >= 3


def test_unrepeatable_labels_are_not_decided_and_ask_for_one_repeat():
    test = six(repeats_agree=2)  # 12 of 18 agree
    result = decide(batch(test))
    assert result["outcome"] == "not_decided"
    assert result["repeat_measurement"] is True
    second = decide(batch(test, attempt=2))
    assert second["outcome"] == "not_decided" and second["repeat_measurement"] is False


def test_no_repeats_at_all_is_not_decided():
    assert decide(batch(six(repeats=0, repeats_agree=0)))["outcome"] == "not_decided"


def test_fewer_than_30_marked_in_any_work_is_not_decided():
    test = six()
    test[4] = work("w4", 29, 29, accepted=False)
    assert decide(batch(test))["outcome"] == "not_decided"


def test_a_work_that_could_not_be_labelled_is_rejected_and_left_out_of_step_1():
    # The importer failed on it: there is no edition, so there is nothing to label. It counts as a
    # rejected work (step 2), not as an invalid measurement (step 1).
    test = six()
    test[5] = WorkResult(work="w5", accepted=False, marked=0, hits=0, labellable=False)
    result = decide(batch(test))
    assert result["outcome"] == "go", result["reasons"]
    assert result["pooled_all_works"]["marked"] == 150
    test[0] = work("w0", accepted=False)
    test[1] = work("w1", accepted=False)
    assert decide(batch(test))["outcome"] == "stop"


def test_tools_not_run_as_fixed_is_not_decided():
    assert decide(batch(six(), tools_ran_as_fixed=False))["outcome"] == "not_decided"


def test_validity_comes_before_everything_else():
    test = six(repeats_agree=0)
    test[0].skips_into_book = 3
    assert decide(batch(test))["outcome"] == "not_decided"


# --- the phone route -----------------------------------------------------------------------


def test_phone_route_candidate():
    result = decide(batch(six(), phone=six(29, 29, 29, 29, 29, 30), phone_controls=CONTROLS))
    assert result["outcome"] == "go"
    assert result["phone"]["outcome"] == "candidate"


def test_phone_route_171_of_180_with_one_work_at_21_of_30_is_removed():
    phone = six(21)  # 21 + 5 * 30 = 171 of 180 = 95%
    result = decide(batch(six(), phone=phone, phone_controls=CONTROLS))
    assert result["phone"]["pooled"]["hits"] == 171
    assert result["phone"]["outcome"] == "removed"
    assert any("w0" in r for r in result["phone"]["reasons"])


def test_phone_route_needs_four_accepted():
    phone = six()
    for w in phone[:3]:
        w.accepted = False
    result = decide(batch(six(), phone=phone, phone_controls=CONTROLS))
    assert result["phone"]["outcome"] == "removed"


def test_phone_route_under_95_is_removed():
    result = decide(batch(six(), phone=six(28, 28, 28, 28, 28, 29), phone_controls=CONTROLS))
    assert result["phone"]["outcome"] == "removed"


def test_phone_route_needs_its_controls():
    result = decide(batch(six(), phone=six(), phone_controls={"chapter removed": False}))
    assert result["phone"]["outcome"] == "removed"


def test_phone_route_is_not_considered_unless_go():
    result = decide(batch(six(26, 26, 26, 26, 26, 26), phone=six(), phone_controls=CONTROLS))
    assert result["outcome"] == "stop"
    assert result["phone"] is None


def test_thresholds_are_parameters():
    result = decide(batch(six(28, 28, 28, 28, 28, 29)), Thresholds(go=0.93))
    assert result["outcome"] == "go"


def test_work_result_from_a_score_report():
    report = {
        "work": "Crocodile",
        "main": {"marked": 30, "hits": 29},
        "passage": {"measured": True, "longest_wrong_ms": 1_500},
        "placement": {"checked": 9, "right": 9},
        "skips": {"overlapping": []},
        "repeats": {"repeats": 4, "agree": 4},
    }
    result = WorkResult.from_report(report, accepted=True, checking_minutes=12, audio_hours=4.5)
    assert (result.marked, result.hits, result.longest_wrong_ms) == (30, 29, 1_500)
    assert (result.placements_checked, result.placements_right, result.skips_into_book) == (9, 9, 0)
    assert (result.repeats, result.repeats_agree, result.audio_hours) == (4, 4, 4.5)
