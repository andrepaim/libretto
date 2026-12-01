"""The review record the check page writes (docs/formats.md section 7) and the check API."""
from __future__ import annotations

import hashlib
import json

import pytest

from libretto_tools import check, web_check
from libretto_tools.web_check import CheckStore, ReviewError

from support_check import checked_book, drop
from support_score import write_json
from support_web import post_json, request, running_server

CONFIG = "c-test"


def write_book(data_dir, timing=None):
    edition, recording, made = checked_book(skips={"a.mp3": [(0, 8_000, "notice")]})
    drop(made, "a.mp3", [5])
    made["files"][0]["sentences"][4]["end_ms"] = 37_000
    timing = timing or made
    write_json(data_dir / "texts" / "999" / "edition.json", edition)
    write_json(data_dir / "recordings" / "42" / "recording.json", recording)
    path = write_json(data_dir / "recordings" / "42" / "timing" / f"{CONFIG}.json", timing)
    return edition, recording, timing, path


@pytest.fixture
def data(tmp_path):
    data_dir = tmp_path / "data"
    write_book(data_dir)
    return data_dir


def store(data):
    return CheckStore(data, "42", CONFIG)


def answer_everything(s, value=None, session="s1"):
    record = s.load()
    t = 0
    for item in record["items"]:
        events = [[t, "show", item["index"]], [t, "play"], [t + 5_000, "stop"], [t + 6_000, "answer"]]
        answer = (value or {}).get(item["index"]) or {
            "report": "read", "skip": "confirm", "removed": "not_read"}.get(item["kind"], "right")
        record = s.answer(item["index"], answer, session, events)
        t += 6_000
    return record


def test_starting_writes_a_record_fixed_to_the_timing_file(data):
    s = store(data)
    assert s.load() is None
    record = s.start()
    path = data / "recordings" / "42" / "review" / f"{CONFIG}.json"
    assert path.exists() and json.loads(path.read_text()) == record
    timing_bytes = (data / "recordings" / "42" / "timing" / f"{CONFIG}.json").read_bytes()
    assert record["timing"] == {"config": CONFIG, "sha256": hashlib.sha256(timing_bytes).hexdigest(), "method": "C"}
    assert record["checklist"] == check.CHECKLIST_VERSION
    assert record["edition"]["text_sha256"] and record["verdict"] is None
    assert [i["kind"] for i in record["items"]] == [i["kind"] for i in s.plan()["items"]]
    assert all(i["answer"] is None for i in record["items"])
    assert s.start() == record  # starting again resumes


def test_every_answer_and_its_time_are_recorded(data):
    s = store(data)
    s.start()
    record = s.answer(0, "read", "s1", [[0, "begin"], [0, "show", 0], [3_000, "input"], [4_000, "answer"]])
    item = record["items"][0]
    assert item["answer"] == "read" and item["ms"] == 4_000 and item["answered_at"]
    assert item["history"][0]["answer"] == "read"
    assert record["counted_ms"] == 4_000 and record["minutes"] == round(4_000 / 60_000, 2)
    assert record["sessions"][0]["id"] == "s1"


def test_a_later_answer_replaces_an_earlier_one_and_both_stay_on_record(data):
    s = store(data)
    s.start()
    s.answer(0, "read", "s1", [[0, "show", 0], [1_000, "answer"]])
    s.answer(1, "refuse", "s1", [[1_000, "show", 1], [2_000, "answer"]])
    record = s.answer(1, "confirm", "s1", [[2_000, "show", 1], [3_000, "answer"]])
    assert record["items"][1]["answer"] == "confirm"
    assert [h["answer"] for h in record["items"][1]["history"]] == ["refuse", "confirm"]


def test_the_report_comes_before_any_listening(data):
    s = store(data)
    s.start()
    with pytest.raises(ReviewError, match="report"):
        s.answer(1, "confirm", "s1", [])


def test_an_answer_the_item_does_not_allow_is_refused(data):
    s = store(data)
    s.start()
    with pytest.raises(ReviewError):
        s.answer(0, "right", "s1", [])


def test_events_out_of_order_are_refused(data):
    s = store(data)
    s.start()
    s.events("s1", [[0, "begin"], [5_000, "input"]])
    with pytest.raises(ReviewError, match="events"):
        s.events("s1", [[4_000, "input"]])


def test_a_finished_check_holds_the_verdict_and_what_it_keeps(data):
    s = store(data)
    s.start()
    removed = next(i["index"] for i in s.load()["items"] if i["kind"] == "removed")
    record = answer_everything(s, {removed: "read_in_gap"})
    assert record["verdict"] == "accepted" and record["finished_at"]
    assert record["confirmed_skips"] == [{"file": "a.mp3", "start_ms": 0, "end_ms": 8_000, "kind": "notice"}]
    assert record["restored"] == [{"file": "a.mp3", "id": 5, "start_ms": 37_000, "end_ms": 40_000}]
    assert record["counted_ms"] == 6_000 * len(record["items"])
    assert all(i["ms"] == 6_000 for i in record["items"])


def test_a_rejecting_answer_gives_the_verdict_at_once(data):
    s = store(data)
    s.start()
    s.answer(0, "read", "s1", [])
    start = next(i["index"] for i in s.load()["items"] if i["kind"] == "file_start")
    record = s.answer(start, "wrong", "s1", [])
    assert record["verdict"] == "rejected" and record["finished_at"] and record["reasons"]


def test_a_changed_timing_file_cannot_continue_the_record(data):
    store(data).start()
    path = data / "recordings" / "42" / "timing" / f"{CONFIG}.json"
    timing = json.loads(path.read_text())
    timing["files"][0]["sentences"][0]["start_ms"] += 10
    path.write_text(json.dumps(timing))
    with pytest.raises(ReviewError, match="changed"):
        store(data).load()


def test_the_check_never_reads_a_labels_file(data, monkeypatch):
    write_json(data / "labels" / "42.json", {"secret": "LABEL"})
    opened = []
    real_open = open

    def spy(path, *args, **kwargs):
        opened.append(str(path))
        return real_open(path, *args, **kwargs)

    import builtins
    monkeypatch.setattr(builtins, "open", spy)
    from pathlib import Path
    real_read = Path.read_text
    real_bytes = Path.read_bytes
    monkeypatch.setattr(Path, "read_text", lambda self, *a, **k: (opened.append(str(self)), real_read(self, *a, **k))[1])
    monkeypatch.setattr(Path, "read_bytes", lambda self, *a, **k: (opened.append(str(self)), real_bytes(self, *a, **k))[1])
    s = store(data)
    s.start()
    state = s.state()
    assert "LABEL" not in json.dumps(state)
    assert not any("labels" in p for p in opened)


# --- the API -----------------------------------------------------------------------------------


def test_the_check_api(data):
    with running_server(data) as port:
        status, _, body = request(port, "GET", "/api/check")
        listing = json.loads(body)
        assert status == 200 and listing["checks"][0]["config"] == CONFIG and listing["checks"][0]["record"] is None
        status, _, body = request(port, "GET", f"/api/check/42/{CONFIG}")
        state = json.loads(body)
        assert status == 200 and state["started"] is False and state["items"][0]["kind"] == "report"
        assert state["files"][0]["url"].startswith("/play/42/")
        status, _, body = request(port, "GET", f"/api/check/42/{CONFIG}/text")
        assert status == 200 and json.loads(body)["sentences"]
        status, state = post_json(port, f"/api/check/42/{CONFIG}/start", {})
        assert status == 200 and state["started"] is True
        status, state = post_json(port, f"/api/check/42/{CONFIG}/answer",
                                  {"index": 0, "answer": "read", "session": "abc",
                                   "events": [[0, "begin"], [0, "show", 0], [2_000, "answer"]]})
        assert status == 200 and state["items"][0]["answer"] == "read" and state["counted_ms"] == 2_000
        status, state = post_json(port, f"/api/check/42/{CONFIG}/answer", {"index": 0, "answer": "nonsense",
                                                                            "session": "abc", "events": []})
        assert status == 400
        status, state = post_json(port, f"/api/check/42/{CONFIG}/events",
                                  {"session": "abc", "events": [[3_000, "input"]]})
        assert status == 200
        status, _, body = request(port, "GET", "/check/")
        assert status == 200 and b"check.js" in body
        status, _, body = request(port, "GET", "/api/check")
        assert json.loads(body)["checks"][0]["record"]["answered"] == 1


# --- the checklist version -----------------------------------------------------------------------

V1_RECORD = {"format", "checklist", "tool", "librivox_id", "timing", "edition", "started_at", "updated_at",
             "finished_at", "audio_ms", "spots_wanted", "play_ms", "report", "items", "sessions", "verdict",
             "reasons", "faults", "faults_allowed", "answered", "total", "confirmed_skips", "refused_skips",
             "restored", "counted_ms", "away_ms", "idle_ms", "minutes"}


def test_a_check_is_of_checklist_1_unless_another_is_asked_for(data):
    record = store(data).start()
    assert record["checklist"] == "1" and set(record) == V1_RECORD
    assert store(data).state()["checklist"] == "1"


def test_a_check_of_checklist_2_keeps_its_version_in_the_record(data):
    s = CheckStore(data, "42", CONFIG, checklist="2")
    assert s.state()["checklist"] == "2" and s.state()["started"] is False
    record = s.start()
    assert record["checklist"] == "2" and set(record) == V1_RECORD | {"removed_not_heard"}
    assert [i["kind"] for i in record["items"]] == [i["kind"] for i in s.plan()["items"]]
    start = next(i for i in record["items"] if i["kind"] == "file_start" and i["file"] == "a.mp3")
    assert start["skips"] == [{"start_ms": 0, "end_ms": 8_000, "kind": "notice"}]
    # Opened again without a version, the record's own is used.
    again = store(data)
    assert again.state()["checklist"] == "2"
    record = answer_everything(again, {start["index"]: "skip_text"})
    assert record["verdict"] == "accepted" and record["refused_skips"][0]["start_ms"] == 0
    assert record["faults"] == 1


def test_a_record_of_one_version_is_not_continued_as_another(data):
    CheckStore(data, "42", CONFIG, checklist="2").start()
    with pytest.raises(ReviewError, match="checklist 2"):
        CheckStore(data, "42", CONFIG, checklist="1").load()
    with pytest.raises(ReviewError, match="no checklist"):
        CheckStore(data, "42", CONFIG, checklist="7")


def write_run(data, checklist, abandoned=False):
    folder = data / "testrun" / "r9"
    write_json(folder / "fixed.json", {"run": "r9", "works": [{"librivox_id": 42, "batch": "test"}],
                                       "routes": {"prepared": {"timing": CONFIG}},
                                       "checking": {"checklist": checklist}})
    if abandoned:
        write_json(folder / "abandoned.json", {"reason": "x"})


def test_a_work_of_a_test_run_is_checked_with_the_checklist_the_run_fixed(data):
    write_run(data, "2")
    assert store(data).state()["checklist"] == "2"
    with pytest.raises(ReviewError, match="r9"):
        CheckStore(data, "42", CONFIG, checklist="1").start()
    assert store(data).start()["checklist"] == "2"


def test_an_abandoned_run_fixes_nothing(data):
    write_run(data, "2", abandoned=True)
    assert store(data).state()["checklist"] == "1"


def test_the_api_takes_the_checklist_version(data):
    with running_server(data) as port:
        status, _, body = request(port, "GET", f"/api/check/42/{CONFIG}?checklist=2")
        assert status == 200 and json.loads(body)["checklist"] == "2"
        status, _, body = request(port, "GET", f"/api/check/42/{CONFIG}?checklist=9")
        assert status == 400
        status, state = post_json(port, f"/api/check/42/{CONFIG}/start", {"checklist": "2"})
        assert status == 200 and state["started"] and state["checklist"] == "2"
        status, _, body = request(port, "GET", f"/api/check/42/{CONFIG}")
        assert json.loads(body)["checklist"] == "2"
        status, _, body = request(port, "GET", "/api/check")
        assert json.loads(body)["checks"][0]["record"]["checklist"] == "2"
