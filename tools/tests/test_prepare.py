"""The whole preparation chain in one command, with each tool replaced by a fake that writes the
file it would write."""
import hashlib
import json
import os
import time

import pytest

from libretto_tools import fetch, forced, match, prepare, recognise

from support_score import write_json

LID, GID, CONFIG = 42, 999, "base-phone"
FASTER_REVISION = "faster-whisper 9.9, ctranslate2 9.9"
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
        faster = recognise.CONFIGS[config].engine == recognise.FASTER
        folder = self.root / f"recordings/{librivox_id}"
        record = json.loads((folder / "recording.json").read_text())
        out = []
        for f in record["files"]:
            if only and f["name"] not in only:
                continue
            path = folder / "recognition" / f"{f['name'].rsplit('.', 1)[0]}.{config}.json"
            write_json(path, {"config": config, "audio": {"name": f["name"], "sha1": f["sha1"]},
                              "engine": {"name": "faster-whisper" if faster else "whisper.cpp",
                                         "revision": FASTER_REVISION if faster else recognise.PINNED_REVISION},
                              "segments": []})
            out.append(path)
        return out

    def match_run(self, librivox_id, method, recognition, edition_path=None, gutenberg_id=None, out=None, name=None,
                  first=None, emissions_cache=None):
        self.calls.append(("timing", method) if method != "C" else ("timing", method, first))
        edition = json.loads((self.root / f"texts/{GID}/edition.json").read_text())
        path = out or self.root / f"recordings/{librivox_id}/timing/{name or f'{recognition}-{method}'}.json"
        config = {"version": match.VERSION, "recognition": recognition, "params": match.Params().as_dict()}
        if method == "C":
            tokens = recognise.CONFIGS[recognition].tokens
            config["aligner"] = {"module": "libretto_tools.forced", "model": {"revision": forced.MODEL["revision"]},
                                 "first_pass": [first or ("B" if tokens else "A")],
                                 "params": forced.params_dict(forced.ForcedParams())}
        write_json(path, {"method": method,
                          "config": config,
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
    monkeypatch.setattr(prepare, "faster_revision", lambda: FASTER_REVISION)
    return f


def run(*extra, config=CONFIG, method="A"):
    return prepare.main([str(LID), "--config", config, "--method", method, *extra])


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


def test_a_recording_fetched_in_part_is_not_current(fakes):
    run()
    path = fakes.root / f"recordings/{LID}/recording.json"
    record = json.loads(path.read_text())
    record.update(files=record["files"][:1], partial=True, not_fetched=[{"name": "b.mp3"}])
    write_json(path, record)
    assert "fetched in part" in prepare.recording_state(LID)
    assert prepare.recording_state(LID, partial_ok=True) is None  # the survey wants only the first file
    fakes.calls.clear()
    run()
    assert steps(fakes.calls)[0] == "recording"


def test_a_failing_import_keeps_the_importer_s_own_message(tmp_path, monkeypatch):
    import subprocess

    stderr = "\n".join(["importer: the source is not valid UTF-8 at byte 1234", "", "FAILURE: Build failed with an exception.",
                        "", "* What went wrong:", "Execution failed for task ':importer:run'.",
                        "> Process 'command java' finished with non-zero exit value 1", "", "* Try:",
                        "> Run with --stacktrace option to get the stack trace.", "BUILD FAILED in 2s"])
    monkeypatch.setattr(subprocess, "run", lambda *a, **k: subprocess.CompletedProcess(a, 1, "", stderr))
    with pytest.raises(prepare.PrepareError) as error:
        prepare.run_importer(tmp_path / "source.txt", "https://example.org/1.txt", tmp_path / "edition.json")
    assert "not valid UTF-8 at byte 1234" in str(error.value)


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
    assert prepare.importer_version() == "0.3.0"


# --- method C and the GPU configurations ------------------------------------------------------


def test_method_c_runs_after_the_recognition_with_the_first_pass_the_config_gives(fakes, capsys):
    assert run(config="base-whole-tokens", method="C") == 0
    assert fakes.calls[-1] == ("timing", "C", None)
    out = capsys.readouterr().out
    assert "first pass B" in out
    assert (fakes.root / f"recordings/{LID}/timing/base-whole-tokens-C.json").exists()
    fakes.calls.clear()
    assert run(config="base-whole-tokens", method="C") == 0
    assert fakes.calls == []


def test_method_c_can_be_given_another_first_pass(fakes, capsys):
    assert run("--first-pass", "A", config="base-whole-tokens", method="C") == 0
    assert fakes.calls[-1] == ("timing", "C", "A")
    assert (fakes.root / f"recordings/{LID}/timing/base-whole-tokens-C-from-A.json").exists()
    assert "first pass A" in capsys.readouterr().out
    fakes.calls.clear()
    run("--first-pass", "A", config="base-whole-tokens", method="C")
    assert fakes.calls == []


def test_a_first_pass_needs_what_it_runs_on(fakes, capsys):
    assert run("--first-pass", "B", config="tiny-phone", method="C") == 1
    assert "token times" in capsys.readouterr().err
    assert run("--first-pass", "A", config="tiny-phone", method="B") == 1


def test_a_method_c_timing_made_with_other_aligner_settings_is_redone(fakes):
    run(config="base-whole-tokens", method="C")
    fakes.calls.clear()
    path = fakes.root / f"recordings/{LID}/timing/base-whole-tokens-C.json"
    timing = json.loads(path.read_text())
    timing["config"]["aligner"]["params"]["drop_conf"] = 0.9
    write_json(path, timing)
    run(config="base-whole-tokens", method="C")
    assert steps(fakes.calls) == ["timing"]
    fakes.calls.clear()
    timing = json.loads(path.read_text())
    timing["config"]["aligner"]["model"]["revision"] = "0" * 40
    write_json(path, timing)
    run(config="base-whole-tokens", method="C")
    assert steps(fakes.calls) == ["timing"]


def test_a_gpu_configuration_is_recognised_once_and_then_current(fakes):
    assert run(config="medium-gpu", method="C") == 0
    assert steps(fakes.calls) == ["recording", "text", "edition", "recognition", "timing"]
    fakes.calls.clear()
    assert run(config="medium-gpu", method="C") == 0
    assert fakes.calls == []


def test_a_gpu_recognition_by_other_faster_whisper_versions_is_redone(fakes, monkeypatch):
    run(config="medium-gpu", method="A")
    fakes.calls.clear()
    monkeypatch.setattr(prepare, "faster_revision", lambda: "faster-whisper 10.0, ctranslate2 10.0")
    run(config="medium-gpu", method="A")
    assert steps(fakes.calls) == ["recognition", "timing"]
