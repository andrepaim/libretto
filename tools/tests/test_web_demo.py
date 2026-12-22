"""The demo recording must be valid by docs/formats.md, and its audio must match its timing."""
from __future__ import annotations

import json
import wave
from datetime import datetime, timezone

import pytest

from libretto_tools import web_demo, web_labels, web_preview
from support_web import check_edition, check_pack, check_recording, request, running_server


@pytest.fixture(scope="module")
def demo(tmp_path_factory):
    data_dir = tmp_path_factory.mktemp("demo")
    info = web_demo.write_demo(data_dir)
    return data_dir, info


def load(path):
    return json.loads(path.read_text(encoding="utf-8"))


def test_demo_files_are_valid(demo):
    data_dir, info = demo
    lid, gid = info["librivox_id"], info["gutenberg_id"]
    edition = load(data_dir / "texts" / str(gid) / "edition.json")
    check_edition(edition)
    rec_dir = data_dir / "recordings" / str(lid)
    recording = load(rec_dir / "recording.json")
    check_recording(recording, rec_dir / "audio")
    pack = load(rec_dir / "pack" / f"{lid}.edition-pack.json")
    check_pack(pack, recording)
    for key in ("text", "notices"):
        assert pack["text"][key] == edition[key]
    for key in ("blocks", "chapters", "sentences"):
        assert pack["text"][key] == [dict(row, id=i) for i, row in enumerate(edition[key])]
    from libretto_tools.pack import validate_pack
    assert validate_pack(pack, allow_unreviewed=True) == []
    assert pack["text"]["text_sha256"] == edition["text_sha256"]
    timing = load(rec_dir / "timing" / "demo.json")
    assert timing["edition"]["text_sha256"] == edition["text_sha256"]
    assert [f["name"] for f in timing["files"]] == [f["name"] for f in recording["files"]]


def test_demo_has_what_the_labelling_tool_needs(demo):
    data_dir, info = demo
    recording = load(data_dir / "recordings" / str(info["librivox_id"]) / "recording.json")
    durations = [f["duration_ms"] for f in recording["files"]]
    assert any(d > 10 * 60_000 for d in durations)  # a middle sentence
    assert any(d < 60_000 for d in durations)  # a notice-only file
    assert sum(1 for d in durations if d > 5 * 60_000) >= 1  # room for a passage
    edition = load(data_dir / "texts" / str(info["gutenberg_id"]) / "edition.json")
    assert any(ord(c) > 0xFFFF for c in edition["text"])  # UTF-16 offsets matter
    book = web_labels.Book.load(data_dir, info["librivox_id"])
    labels = web_labels.new_labels(book, seed=1)
    state = web_labels.page_state(book, labels, datetime.now(timezone.utc))
    assert state["stage"] == "boundaries"


def test_demo_audio_has_a_click_at_every_sentence_start(demo):
    data_dir, info = demo
    rec_dir = data_dir / "recordings" / str(info["librivox_id"])
    pack = load(rec_dir / "pack" / f"{info['librivox_id']}.edition-pack.json")
    recording = load(rec_dir / "recording.json")
    for entry, meta in zip(pack["timing"]["files"], recording["files"]):
        with wave.open(str(rec_dir / "audio" / entry["name"])) as audio:
            rate = audio.getframerate()
            frames = audio.readframes(audio.getnframes())
            assert round(audio.getnframes() * 1000 / rate) == meta["duration_ms"]
        samples = memoryview(frames).cast("h")
        for sentence in entry["sentences"]:
            at = sentence["start_ms"] * rate // 1000
            before = max(abs(v) for v in samples[at - rate // 20 : at - 2])
            click = max(abs(v) for v in samples[at : at + rate // 200])
            assert before < 2_000 and click > 20_000


def test_demo_preview_views(demo):
    data_dir, info = demo
    lid = info["librivox_id"]
    listing = web_preview.list_previews(data_dir)
    assert {"librivox_id": lid, "kind": "pack", "name": f"{lid}.edition-pack.json"} in [
        {k: v for k, v in e.items() if k in ("librivox_id", "kind", "name")} for e in listing]
    pack_view = web_preview.pack_view(data_dir, lid)
    timing_view = web_preview.timing_view(data_dir, lid, "demo")
    for view in (pack_view, timing_view):
        assert view["text"] and view["sentences"] and view["blocks"]
        assert [f["name"] for f in view["files"]] == ["demo_01.wav", "demo_02.wav", "demo_03.wav"]
        assert view["files"][0]["url"] == f"/audio/{lid}/demo_01.wav"
        assert all(len(s) == 3 for f in view["files"] for s in f["sentences"])
    assert pack_view["files"][0]["skips"]
    assert all(s.get("proposed") for f in timing_view["files"] for s in f["skips"])


def test_demo_is_served(demo):
    data_dir, info = demo
    with running_server(data_dir) as port:
        status, _, body = request(port, "GET", f"/api/preview/{info['librivox_id']}/pack")
        assert status == 200 and json.loads(body)["files"]
        status, _, body = request(port, "GET", f"/api/preview/{info['librivox_id']}/timing/demo")
        assert status == 200
        status, _, body = request(port, "GET", "/api/preview")
        assert status == 200 and json.loads(body)["previews"]
        status, headers, body = request(
            port, "GET", f"/chunk/{info['librivox_id']}/demo_01.wav?start_ms=1000&end_ms=3000")
        assert status == 200 and headers["content-type"] == "audio/wav"
        assert headers["x-start-ms"] == "1000"
        assert body[:4] == b"RIFF"
