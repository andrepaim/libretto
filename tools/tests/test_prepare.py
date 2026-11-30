"""The whole preparation chain in one command, with each tool replaced by a fake that writes the
file it would write."""
import hashlib
import json
import os
import time

import pytest

from libretto_tools import fetch, match, prepare, recognise

from support_score import write_json

LID, GID, CONFIG = 42, 999, "base-phone"
NAMES = ["a.mp3", "b.mp3"]


class Fakes:
    def __init__(self, root):
        self.root = root
        self.calls: list[tuple] = []

    def fetch_recording(self, librivox_id, log=lambda s: None):
        self.calls.append(("recording", librivox_id))
        folder = self.root / f"recordings/{librivox_id}"
        files = []
        for index, name in enumerate(NAMES):
            body = f"audio {name}".encode()
            (folder / "audio").mkdir(parents=True, exist_ok=True)
            (folder / "audio" / name).write_bytes(body)
            files.append({"index": index, "name": name, "size": len(body), "sha1": hashlib.sha1(body).hexdigest(),
                          "duration_ms": 1000})
        return write_json(folder / "recording.json", {
            "librivox_id": librivox_id, "language": "English",
            "url_text_source": f"https://www.gutenberg.org/ebooks/{GID}", "files": files})

    def fetch_text(self, gutenberg_id, log=lambda s: None):
        self.calls.append(("text", gutenberg_id))
        folder = self.root / f"texts/{gutenberg_id}"
        folder.mkdir(parents=True, exist_ok=True)
        body = b"The text."
        (folder / "source.txt").write_bytes(body)
        write_json(folder / "source.json", {"url": f"https://aleph.pglaf.org/{gutenberg_id}.txt",
                                            "sha256": hashlib.sha256(body).hexdigest()})
        return folder / "source.txt"

    def run_importer(self, source, url, out, log=lambda s: None):
        self.calls.append(("edition", str(source.name)))
        sha = hashlib.sha256(source.read_bytes()).hexdigest()
        write_json(out, {"importer": prepare.importer_version(), "source": {"url": url, "sha256": sha},
                         "text_sha256": hashlib.sha256(source.read_bytes() + b"!").hexdigest()})

    def recognise_recording(self, librivox_id, config, only=None, log=lambda s: None):
        self.calls.append(("recognition", tuple(only or ())))
        folder = self.root / f"recordings/{librivox_id}"
        record = json.loads((folder / "recording.json").read_text())
        out = []
        for f in record["files"]:
            if only and f["name"] not in only:
                continue
            path = folder / "recognition" / f"{f['name'].rsplit('.', 1)[0]}.{config}.json"
            write_json(path, {"config": config, "audio": {"name": f["name"], "sha1": f["sha1"]},
                              "engine": {"revision": recognise.PINNED_REVISION}, "segments": []})
            out.append(path)
        return out

    def match_run(self, librivox_id, method, recognition, edition_path=None, gutenberg_id=None, out=None, name=None):
        self.calls.append(("timing", method))
        edition = json.loads((self.root / f"texts/{GID}/edition.json").read_text())
        path = self.root / f"recordings/{librivox_id}/timing/{recognition}-{method}.json"
        write_json(path, {"method": method,
                          "config": {"version": match.VERSION, "recognition": recognition,
                                     "params": match.Params().as_dict()},
                          "edition": {"text_sha256": edition["text_sha256"], "importer": edition["importer"],
                                      "gutenberg_id": GID},
                          "accepted": True, "reasons": [], "files": []})
        return path


@pytest.fixture
def fakes(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    f = Fakes(tmp_path)
    monkeypatch.setattr(fetch, "fetch_recording", f.fetch_recording)
    monkeypatch.setattr(fetch, "fetch_text", f.fetch_text)
    monkeypatch.setattr(prepare, "run_importer", f.run_importer)
    monkeypatch.setattr(recognise, "recognise_recording", f.recognise_recording)
    monkeypatch.setattr(match, "run", f.match_run)
    return f


def run(*extra):
    return prepare.main([str(LID), "--config", CONFIG, "--method", "A", *extra])


def steps(calls):
    return [c[0] for c in calls]


def age(path, seconds=10):
    """Make ``path`` look older than the files written after it."""
    then = time.time() - seconds
    os.utime(path, (then, then))


def test_first_run_does_every_step_in_order(fakes, capsys):
    assert run() == 0
    assert steps(fakes.calls) == ["recording", "text", "edition", "recognition", "timing"]
    out = capsys.readouterr().out
    for step in ("recording", "text", "edition", "recognition", "timing"):
        assert f"{step}: ran" in out
    assert (fakes.root / f"recordings/{LID}/timing/{CONFIG}-A.json").exists()


def test_second_run_skips_every_step(fakes, capsys):
    run()
    fakes.calls.clear()
    capsys.readouterr()
    assert run() == 0
    assert fakes.calls == []
    out = capsys.readouterr().out
    assert out.count("skipped") == 5


def test_a_changed_source_reimports_and_rematches_but_does_not_recognise_again(fakes, capsys):
    run()
    fakes.calls.clear()
    source_json = fakes.root / f"texts/{GID}/source.json"
    meta = json.loads(source_json.read_text())
    (fakes.root / f"texts/{GID}/source.txt").write_bytes(b"Another text.")
    meta["sha256"] = hashlib.sha256(b"Another text.").hexdigest()
    write_json(source_json, meta)
    assert run() == 0
    assert steps(fakes.calls) == ["edition", "timing"]


def test_an_edition_from_another_importer_version_is_redone(fakes):
    run()
    fakes.calls.clear()
    path = fakes.root / f"texts/{GID}/edition.json"
    edition = json.loads(path.read_text())
    edition["importer"] = "0.0.1"
    write_json(path, edition)
    run()
    assert steps(fakes.calls) == ["edition", "timing"]


def test_only_missing_or_stale_recognition_is_redone(fakes, capsys):
    run()
    fakes.calls.clear()
    (fakes.root / f"recordings/{LID}/recognition/b.{CONFIG}.json").unlink()
    assert run() == 0
    assert fakes.calls[0] == ("recognition", ("b.mp3",))
    assert steps(fakes.calls) == ["recognition", "timing"]


def test_recognition_of_other_audio_bytes_is_stale(fakes):
    run()
    fakes.calls.clear()
    path = fakes.root / f"recordings/{LID}/recognition/a.{CONFIG}.json"
    doc = json.loads(path.read_text())
    doc["audio"]["sha1"] = "0" * 40
    write_json(path, doc)
    run()
    assert fakes.calls[0] == ("recognition", ("a.mp3",))


def test_a_timing_older_than_its_recognition_is_redone(fakes):
    run()
    fakes.calls.clear()
    age(fakes.root / f"recordings/{LID}/timing/{CONFIG}-A.json")
    run()
    assert steps(fakes.calls) == ["timing"]


def test_a_timing_made_with_other_thresholds_is_redone(fakes):
    run()
    fakes.calls.clear()
    path = fakes.root / f"recordings/{LID}/timing/{CONFIG}-A.json"
    timing = json.loads(path.read_text())
    timing["config"]["params"]["match"]["min_match_rate"] = 0.1
    write_json(path, timing)
    run()
    assert steps(fakes.calls) == ["timing"]


def test_a_missing_audio_file_fetches_the_recording_again(fakes):
    run()
    fakes.calls.clear()
    (fakes.root / f"recordings/{LID}/audio/a.mp3").unlink()
    run()
    assert steps(fakes.calls)[0] == "recording"


def test_redo_forces_a_step_and_everything_after_it(fakes):
    run()
    fakes.calls.clear()
    assert run("--redo", "recognition") == 0
    assert steps(fakes.calls) == ["recognition", "timing"]


def test_a_failing_step_stops_the_chain_with_a_message(fakes, monkeypatch, capsys):
    def broken(*args, **kwargs):
        raise prepare.PrepareError("the importer failed: missing argument")

    monkeypatch.setattr(prepare, "run_importer", broken)
    assert run() == 1
    assert steps(fakes.calls) == ["recording", "text"]
    assert "importer failed" in capsys.readouterr().err


def test_gutenberg_id_can_be_given(fakes):
    assert run("--gutenberg-id", "999") == 0
    assert ("text", 999) in fakes.calls


def test_importer_version_is_read_from_the_importer_source():
    assert prepare.importer_version() == "0.1.0"
