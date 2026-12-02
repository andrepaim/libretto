"""pack build from a review record (docs/formats.md sections 5 and 7)."""
from __future__ import annotations

import hashlib
import json

import pytest

from libretto_tools import pack
from libretto_tools.pack import PackError, build_from_review, validate_pack
from libretto_tools.web_check import CheckStore

from test_pack import write_catalog
from test_web_check import CONFIG, answer_everything, write_book


@pytest.fixture
def data(tmp_path, monkeypatch):
    data_dir = tmp_path / "data"
    write_book(data_dir)
    monkeypatch.setenv("LIBRETTO_DATA", str(data_dir))
    write_catalog(monkeypatch)
    return data_dir


def inputs(data):
    folder = data / "recordings" / "42"
    raw = (folder / "timing" / f"{CONFIG}.json").read_bytes()
    edition = json.loads((data / "texts" / "999" / "edition.json").read_text())
    recording = json.loads((folder / "recording.json").read_text())
    return edition, recording, json.loads(raw), hashlib.sha256(raw).hexdigest()


def finished(data, answers=None):
    store = CheckStore(data, "42", CONFIG)
    store.start()
    return answer_everything(store, answers)


def removed_index(record):
    return next(i["index"] for i in record["items"] if i["kind"] == "removed")


def skip_index(record):
    return next(i["index"] for i in record["items"] if i["kind"] == "skip")


def test_an_accepted_record_builds_a_reviewed_pack(data):
    record = finished(data)
    edition, recording, timing, sha = inputs(data)
    result = build_from_review(edition, recording, timing, record, timing_sha256=sha)
    assert validate_pack(result) == []
    review = result["review"]
    assert review["reviewed"] is True and review["verdict"] == "accepted"
    assert review["checklist"] == record["checklist"] and review["minutes"] == record["minutes"]
    assert review["reviewed_at"] == record["finished_at"]
    assert review["record_sha256"] == pack.record_checksum(record)
    a = result["timing"]["files"][0]
    assert a["skips"] == [{"start_ms": 0, "end_ms": 8_000, "kind": "notice"}]


def test_a_refused_skip_stays_out_of_the_pack(data):
    record = finished(data)
    record = CheckStore(data, "42", CONFIG).answer(skip_index(record), "refuse", "s2", [])
    edition, recording, timing, sha = inputs(data)
    result = build_from_review(edition, recording, timing, record, timing_sha256=sha)
    assert result["review"]["reviewed"] is True
    assert result["timing"]["files"][0]["skips"] == []
    assert result["review"]["refused_skips"] == [{"file": "a.mp3", "start_ms": 0, "end_ms": 8_000, "kind": "notice"}]


def test_a_restored_sentence_is_placed_in_the_pack_and_no_longer_unread(data):
    record = finished(data)
    record = CheckStore(data, "42", CONFIG).answer(removed_index(record), "read_in_gap", "s2", [])
    assert record["verdict"] == "accepted"
    edition, recording, timing, sha = inputs(data)
    timing["unread"] = [[5, 5]]
    result = build_from_review(edition, recording, timing, record, timing_sha256=sha)
    assert validate_pack(result) == []
    rows = result["timing"]["files"][0]["sentences"]
    assert {"id": 5, "start_ms": 37_000, "end_ms": 40_000} in rows
    assert [r["id"] for r in rows] == sorted(r["id"] for r in rows)
    assert result["timing"]["unread"] == []
    assert result["review"]["restored"] == [{"file": "a.mp3", "id": 5, "start_ms": 37_000, "end_ms": 40_000}]


def test_a_record_made_on_another_timing_is_refused_even_when_forced(data):
    record = finished(data)
    edition, recording, timing, _ = inputs(data)
    with pytest.raises(PackError, match="timing"):
        build_from_review(edition, recording, timing, record, timing_sha256="0" * 64, force=True)


def test_a_rejected_record_builds_nothing_unless_forced(data):
    store = CheckStore(data, "42", CONFIG)
    store.start()
    store.answer(0, "read", "s1", [])
    start = next(i["index"] for i in store.load()["items"] if i["kind"] == "file_start")
    record = store.answer(start, "wrong", "s1", [])
    edition, recording, timing, sha = inputs(data)
    with pytest.raises(PackError, match="rejected"):
        build_from_review(edition, recording, timing, record, timing_sha256=sha)
    result = build_from_review(edition, recording, timing, record, timing_sha256=sha, force=True)
    assert result["review"]["reviewed"] is False and result["review"]["verdict"] == "rejected"
    assert any("rejected" in p for p in result["review"]["problems"])
    assert validate_pack(result, allow_unreviewed=True) == []
    assert validate_pack(result)  # a phone refuses it


def test_an_unfinished_record_builds_nothing_unless_forced(data):
    store = CheckStore(data, "42", CONFIG)
    store.start()
    record = store.answer(0, "read", "s1", [])
    edition, recording, timing, sha = inputs(data)
    with pytest.raises(PackError, match="not finished"):
        build_from_review(edition, recording, timing, record, timing_sha256=sha)
    assert build_from_review(edition, recording, timing, record, timing_sha256=sha, force=True)["review"]["reviewed"] is False


def test_cli_builds_from_the_record_next_to_the_timing(data, capsys):
    finished(data)
    assert pack.main(["build", "42", "--timing", CONFIG, "--review"]) == 0
    out = data / "recordings" / "42" / "pack" / "42.edition-pack.json"
    written = json.loads(out.read_text())
    assert written["review"]["reviewed"] is True and written["review"]["verdict"] == "accepted"
    assert pack.main(["validate", str(out)]) == 0


def test_cli_without_a_record_is_refused(data, capsys):
    assert pack.main(["build", "42", "--timing", CONFIG, "--review"]) == 1
    assert "review record" in capsys.readouterr().err


def test_a_check_of_checklist_2_builds_a_pack_that_names_it(data):
    store = CheckStore(data, "42", CONFIG, checklist="2")
    store.start()
    record = answer_everything(store)
    edition, recording, timing, sha = inputs(data)
    result = build_from_review(edition, recording, timing, record, timing_sha256=sha)
    assert validate_pack(result) == []
    assert result["review"]["reviewed"] is True and result["review"]["checklist"] == "2"
    # The notice was heard with the start of a.mp3 and confirmed there.
    assert result["timing"]["files"][0]["skips"] == [{"start_ms": 0, "end_ms": 8_000, "kind": "notice"}]
    start = next(i["index"] for i in record["items"] if i.get("skips"))
    record = CheckStore(data, "42", CONFIG).answer(start, "skip_text", "s2", [])
    result = build_from_review(edition, recording, timing, record, timing_sha256=sha)
    assert result["timing"]["files"][0]["skips"] == []


def test_a_record_of_a_checklist_this_tool_does_not_know_builds_nothing(data):
    record = dict(finished(data), checklist="9")
    edition, recording, timing, sha = inputs(data)
    with pytest.raises(PackError, match="checklist 9"):
        build_from_review(edition, recording, timing, record, timing_sha256=sha, force=True)


def test_cli_no_longer_takes_a_review_typed_by_hand(data):
    with pytest.raises(SystemExit):
        pack.main(["build", "42", "--timing", CONFIG, "--reviewed", "--checklist", "1", "--minutes", "3"])
