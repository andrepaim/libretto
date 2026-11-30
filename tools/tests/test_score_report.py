"""The score command end to end, on a synthetic data directory."""
import json

import pytest

from libretto_tools import score
from libretto_tools.pack import build_pack
from libretto_tools.score import decision_summary, score_work, summary
from libretto_tools.score_measures import Placement
from libretto_tools.score_rule import decide

from support_score import item, make_labels, make_recording, make_timing, numbered_edition, write_json

A, B = "a.mp3", "b.mp3"


def start(i):
    return 5_000 * (i % 20) + 500


@pytest.fixture
def world(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    edition = numbered_edition(40)
    recording = make_recording({A: 200_000, B: 200_000})
    files = {A: [], B: []}
    for i in range(40):
        error = 1_500 if i == 7 else 0
        files[A if i < 20 else B].append((i, start(i) + error, start(i) + 5_000))
    timing = make_timing(edition, recording, files, skips={A: [(0, 400, "notice")]})
    items = [item("main", A if i < 20 else B, i, time_ms=start(i)) for i in range(32)]
    items += [
        item("file_first", A, 0, time_ms=start(0)),
        item("file_last", A, 19, time_ms=start(19)),
        item("file_first", B, 20, time_ms=start(20)),
        item("file_last", B, 39, time_ms=start(39)),
        item("file_middle", A, 10, time_ms=start(10) + 100),
    ]
    items += [item("passage", A, i, time_ms=start(i)) for i in range(2, 8)]
    items.append(item("main", A, 1, time_ms=start(1) + 100, repeat_of=1))
    labels = make_labels(edition, items, passage={"file": A, "start_ms": 10_000, "end_ms": 40_000})
    write_json(tmp_path / "texts/999/edition.json", edition)
    write_json(tmp_path / "recordings/42/recording.json", recording)
    write_json(tmp_path / "recordings/42/timing/c-test.json", timing)
    write_json(tmp_path / "labels/42.json", labels)
    sentence_words = lambda first, last: " ".join(f"sentence number {i} here" for i in range(first, last + 1))
    write_json(
        tmp_path / "recordings/42/recognition/a.base.json",
        {"segments": [{"start_ms": 0, "end_ms": 1, "text": sentence_words(0, 19)}]},
    )
    write_json(
        tmp_path / "recordings/42/recognition/b.base.json",
        {"segments": [{"start_ms": 0, "end_ms": 1, "text": sentence_words(20, 38)}]},  # 39 not heard
    )
    return tmp_path, edition, recording, timing, labels


def test_cli_scores_a_timing_and_writes_a_report(world, capsys):
    root = world[0]
    assert score.main(["42", "--timing", "c-test", "--recognition", "base"]) == 0
    out = capsys.readouterr().out
    report = json.loads((root / "recordings/42/score/timing-c-test.json").read_text())
    assert report["main"]["marked"] == 30 and report["main"]["hits"] == 29
    assert report["main"]["valid"] is True
    # Sentence 7 is 1.5 s late from 35.5 s: wrong 35.5-37 s, while sentence 6 has already ended.
    assert report["passage"]["longest_wrong_ms"] == 1_500
    assert report["placement"]["all_right"] is True
    assert report["skips"]["overlapping"] == []
    assert report["repeats"] == {**report["repeats"], "repeats": 1, "agree": 1}
    assert report["transcript"]["files"][1]["edits"] == 4  # the four words of sentence 39
    assert report["coarse"]["estimated"] == 30
    assert "Main score: 29 of 30 sentences (96.7%)" in out
    assert "Full report:" in out


def test_cli_scores_a_pack(world, capsys):
    root, edition, recording, timing, _ = world
    built = build_pack(edition, recording, timing, reviewed=True, checklist="1", minutes=2)
    write_json(root / "recordings/42/pack/42.edition-pack.json", built)
    assert score.main(["42", "--pack", "--out", str(root / "p.json")]) == 0
    report = json.loads((root / "p.json").read_text())
    assert report["source"]["kind"] == "pack" and report["main"]["hits"] == 29
    assert report["skips"]["checked"] == 0  # the proposed skip was not confirmed


def test_cli_refuses_labels_for_another_text(world, capsys):
    root, edition, *_ = world
    labels = json.loads((root / "labels/42.json").read_text())
    labels["text_sha256"] = "0" * 64
    write_json(root / "labels/42.json", labels)
    assert score.main(["42", "--timing", "c-test"]) == 1
    assert "do not belong together" in capsys.readouterr().err


def test_label_only_measures_need_no_timing(world, capsys):
    root = world[0]
    assert score.main(["42", "--edition", str(root / "texts/999/edition.json"), "--out", str(root / "l.json")]) == 0
    report = json.loads((root / "l.json").read_text())
    assert report["main"] is None and report["coarse"]["estimated"] == 30


def test_transcript_difference_needs_no_labels(world, capsys):
    root = world[0]
    (root / "labels/42.json").unlink()
    assert score.main(["42", "--timing", "c-test", "--recognition", "base", "--out", str(root / "t.json")]) == 0
    out = capsys.readouterr().out
    report = json.loads((root / "t.json").read_text())
    transcript = report["transcript"]
    # The stretch of text of each file comes from the timing: a.mp3 0-19, b.mp3 20-39.
    assert [(f["file"], f["span"], f["edits"]) for f in transcript["files"]] == [
        ("a.mp3", [0, 19], 0), ("b.mp3", [20, 39], 4)]
    assert transcript["wer"] == 4 / 160
    assert report["labels"] is None
    assert report["main"] is None and report["coarse"] is None and report["repeats"] is None
    assert "Transcript difference: 2.5%" in out
    assert "No labels" in out


def test_without_labels_and_without_recognition_there_is_nothing_to_score(world, capsys):
    root = world[0]
    (root / "labels/42.json").unlink()
    assert score.main(["42", "--timing", "c-test"]) == 1
    err = capsys.readouterr().err
    assert "labels" in err and "--recognition" in err


def test_transcript_difference_without_labels_needs_a_timing_or_pack(world, capsys):
    root = world[0]
    (root / "labels/42.json").unlink()
    edition = str(root / "texts/999/edition.json")
    assert score.main(["42", "--edition", edition, "--recognition", "base"]) == 1
    assert "--timing" in capsys.readouterr().err


def test_summary_mentions_an_invalid_measurement(world):
    _, edition, _, timing, labels = world
    labels["items"] = [i for i in labels["items"] if not (i["kind"] == "main" and i["sentence"] > 25)]
    text = summary(score_work(edition, labels, Placement.from_timing(timing)))
    assert "NOT A VALID MEASUREMENT" in text


def test_decide_command_reads_reports_and_prints_the_outcome(world, capsys):
    root = world[0]
    score.main(["42", "--timing", "c-test", "--out", str(root / "w.json")])
    entry = {"report": "w.json", "accepted": True, "checking_minutes": 5, "audio_hours": 4}
    batch = {
        "controls": {"other translation": True, "chapter removed": True, "files reordered": True},
        "test": [dict(entry, work=f"w{i}") for i in range(6)],
    }
    write_json(root / "batch.json", batch)
    capsys.readouterr()
    assert score.main(["decide", str(root / "batch.json"), "--out", str(root / "d.json")]) == 0
    out = capsys.readouterr().out
    decision = json.loads((root / "d.json").read_text())
    # 29 of 30 in every work: 174 of 180 = 96.7%.
    assert decision["outcome"] == "go"
    assert out.startswith("GO")
    assert "174 of 180" in out


def test_decision_summary_for_each_outcome():
    from libretto_tools.score_rule import Batch, WorkResult

    def w(hits):
        return WorkResult("w", True, 30, hits, 1_000, 5, 5, 0, 2, 2, 5, 4)

    text = decision_summary(decide(Batch([w(30)] * 6, controls={"c": True})))
    assert text.startswith("GO") and "no phone-route results" in text
    assert decision_summary(decide(Batch([w(20)] * 6, controls={"c": True}))).startswith("STOP")
    assert decision_summary(decide(Batch([w(28)] * 6, controls={"c": True}))).startswith("EXTEND")
    assert decision_summary(decide(Batch([w(30)] * 6))).startswith("STOP")
