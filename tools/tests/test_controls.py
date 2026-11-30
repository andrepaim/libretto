"""The three controls of proposal section 11, on synthetic recordings whose truth is known."""
from __future__ import annotations

import json
import os

import pytest

from libretto_tools import controls, paths

from support_match import Noise, edition_json, make_book, remove_chapter, translate_book, write_scenario
from support_score import make_edition

RECOGNITION = "test"


@pytest.fixture
def scenario(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    book = make_book(7)
    return write_scenario(tmp_path, seed=7, book=book, noise=Noise(wer=0.1), config=RECOGNITION)


def write_edition(scenario, edition: dict, name: str):
    path = scenario.data_dir / "made" / name / "edition.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(edition), encoding="utf-8")
    return path


def fake_chapter_edition(scenario):
    """Stands in for cutting source.txt and importing it: the same book without that chapter."""

    def make(gutenberg_id, edition, chapter_index, out_dir):
        chapter = scenario.book.chapters[chapter_index]
        cut = remove_chapter(scenario.book, chapter.story, chapter.number)
        return write_edition(scenario, edition_json(cut)[0], "cut"), {"chapter": chapter_index}

    return make


def fake_text_edition(scenario):
    def make(gutenberg_id):
        other = translate_book(scenario.book, 99)
        return write_edition(scenario, edition_json(other)[0], f"text-{gutenberg_id}")

    return make


def runner(scenario, tmp_path):
    return controls.Controls(scenario.librivox_id, RECOGNITION, "A", gutenberg_id=scenario.gutenberg_id,
                             out_dir=tmp_path / "out")


# --- choosing and cutting the chapter --------------------------------------------------------


def test_the_chapter_removed_is_an_inner_part_of_what_the_recording_reads(scenario, tmp_path):
    c = runner(scenario, tmp_path)
    index = controls.inner_chapter(scenario.edition, c.reference())
    chapter = scenario.book.chapters[index]
    assert (chapter.story, chapter.number) == (1, 3)  # the recording reads story 1, chapters 1 to 6


SOURCE = """The Project Gutenberg eBook of Stories

*** START OF THE PROJECT GUTENBERG EBOOK 1 ***

THE STORY

I

The first chapter begins
here and goes on.

II

The second chapter
begins _here_.

III

The third chapter is the last.

*** END OF THE PROJECT GUTENBERG EBOOK 1 ***
"""


def story_edition():
    def block(kind, chapter, sentence):
        return {"kind": kind, "chapter": chapter, "sentences": [sentence]}

    return make_edition(
        [
            block("heading", 0, "THE STORY"),
            block("heading", 1, "I"),
            block("paragraph", 1, "The first chapter begins here and goes on."),
            block("heading", 2, "II"),
            block("paragraph", 2, "The second chapter begins here."),
            block("heading", 3, "III"),
            block("paragraph", 3, "The third chapter is the last."),
        ],
        chapters=[{"title": "THE STORY", "level": 1}, {"title": "I", "level": 2, "parent": 0},
                  {"title": "II", "level": 2, "parent": 0}, {"title": "III", "level": 2, "parent": 0}],
    )


def test_cut_chapter_removes_its_heading_and_text_from_the_source():
    cut, info = controls.cut_chapter(SOURCE, story_edition(), 2)
    assert cut == SOURCE.replace("II\n\nThe second chapter\nbegins _here_.\n\n", "")
    assert info["title"] == "II" and info["source_lines"] == [12, 16]


def test_cut_the_last_chapter_stops_at_the_end_marker():
    cut, _ = controls.cut_chapter(SOURCE, story_edition(), 3)
    assert cut == SOURCE.replace("III\n\nThe third chapter is the last.\n\n", "")


def test_cut_chapter_refuses_when_the_chapter_cannot_be_found():
    with pytest.raises(controls.ControlError, match="cannot find"):
        controls.cut_chapter(SOURCE.replace("second", "other"), story_edition(), 2)


# --- the three controls ------------------------------------------------------------------------


def test_chapter_removed(scenario, tmp_path):
    result = runner(scenario, tmp_path).chapter_removed(make_edition=fake_chapter_edition(scenario))
    assert result["passed"], result
    checks = {c["name"]: c for c in result["checks"]}
    assert set(checks) == {"not accepted", "the file is not matched", "audio reported without text",
                           "nothing paired across the gap", "no pack can be built"}
    assert checks["audio reported without text"]["value"] >= 0.9


def test_wrong_order(scenario, tmp_path):
    result = runner(scenario, tmp_path).wrong_order()
    assert result["passed"], result
    names = {c["name"] for c in result["checks"]}
    assert names == {"each file paired with its own text", "the order is reported", "not accepted",
                     "the validator reports the order"}
    # the real recording is untouched
    record = json.loads((paths.recording_dir(scenario.librivox_id) / "recording.json").read_text())
    assert [f["name"] for f in record["files"]] == scenario.listed


def test_wrong_order_with_a_given_order(scenario, tmp_path):
    result = runner(scenario, tmp_path).wrong_order(order=[1, 0, 2, 3, 4])
    assert result["passed"], result
    assert result["change"].startswith("audio files listed as 02_crocodile.mp3, 01_crocodile.mp3")


def test_wrong_order_refuses_the_true_order(scenario, tmp_path):
    with pytest.raises(controls.ControlError, match="order"):
        runner(scenario, tmp_path).wrong_order(order=[0, 1, 2, 3, 4])


def test_different_text(scenario, tmp_path):
    result = runner(scenario, tmp_path).different_text(123, make_edition=fake_text_edition(scenario))
    assert result["passed"], result
    assert {c["name"] for c in result["checks"]} == {"not accepted", "no pack can be built"}


def test_the_right_text_does_not_pass_as_a_different_text(scenario, tmp_path):
    """The control can fail: given the recording's own text, it must say so."""
    own = lambda gid: paths.text_dir(scenario.gutenberg_id) / "edition.json"
    result = runner(scenario, tmp_path).different_text(scenario.gutenberg_id, make_edition=own)
    assert not result["passed"]


def test_command_runs_the_controls_and_writes_a_report_without_touching_the_real_files(
        scenario, tmp_path, monkeypatch, capsys):
    monkeypatch.setattr(controls, "chapter_edition", fake_chapter_edition(scenario))
    monkeypatch.setattr(controls, "text_edition", fake_text_edition(scenario))
    rec_dir = paths.recording_dir(scenario.librivox_id)
    before = sorted(p.relative_to(scenario.data_dir) for p in scenario.data_dir.rglob("*")
                    if "controls" not in p.parts and "made" not in p.parts)
    code = controls.main([str(scenario.librivox_id), "--recognition", RECOGNITION, "--method", "A",
                          "--gutenberg-id", str(scenario.gutenberg_id), "--other-text", "123"])
    out = capsys.readouterr().out
    assert code == 0, out
    after = sorted(p.relative_to(scenario.data_dir) for p in scenario.data_dir.rglob("*")
                   if "controls" not in p.parts and "made" not in p.parts)
    assert before == after
    assert not (rec_dir / "timing").exists()
    report = json.loads((paths.data_dir() / f"controls/{scenario.librivox_id}/{RECOGNITION}-A/report.json").read_text())
    assert [c["control"] for c in report["controls"]] == ["chapter removed", "wrong order", "different text 123"]
    assert all(c["passed"] for c in report["controls"])
    assert out.count("PASS") == 3


# --- a chapter inside one audio file, and method C ---------------------------------------------


def test_a_chapter_can_be_chosen_from_inside_one_audio_file(scenario, tmp_path):
    c = runner(scenario, tmp_path)
    index = controls.inner_chapter(scenario.edition, c.reference(), within_file=True)
    chapter = scenario.book.chapters[index]
    # file 01 reads chapters 0, 1 and 2 of story 1: chapter 1 has text of its own file on both sides
    assert (chapter.story, chapter.number) == (1, 1)


def test_chapter_removed_from_inside_a_file(scenario, tmp_path):
    result = runner(scenario, tmp_path).chapter_removed(within_file=True, make_edition=fake_chapter_edition(scenario))
    assert result["passed"], result
    assert "inside 01_crocodile.mp3" in result["change"]


def c_runner(scenario, tmp_path):
    pytest.importorskip("numpy")
    from support_forced import SyntheticSource

    source = SyntheticSource({t.name: t for t in scenario.files}, as_array=True)
    return controls.Controls(scenario.librivox_id, RECOGNITION, "C", gutenberg_id=scenario.gutenberg_id,
                             out_dir=tmp_path / "out-c", source=source)


def test_the_controls_run_with_method_c(scenario, tmp_path):
    c = c_runner(scenario, tmp_path)
    assert c.reference()["method"] == "C"
    for result in (c.chapter_removed(make_edition=fake_chapter_edition(scenario)),
                   c.chapter_removed(within_file=True, make_edition=fake_chapter_edition(scenario)),
                   c.wrong_order(),
                   c.different_text(123, make_edition=fake_text_edition(scenario))):
        assert result["passed"], result


def test_method_c_reads_the_model_and_the_audio_from_the_real_data_directory(scenario, tmp_path, monkeypatch):
    # the wrong-order control runs the matcher under another data directory, which has no model
    pytest.importorskip("numpy")
    from libretto_tools import forced
    from support_forced import SyntheticSource

    made = []

    class Source(SyntheticSource):
        def __init__(self, audio_dir, emitter, cache_dir=None):
            made.append((audio_dir, os.environ["LIBRETTO_DATA"]))
            super().__init__({t.name: t for t in scenario.files}, as_array=True)

    monkeypatch.setattr(forced, "AudioSource", Source)
    monkeypatch.setattr(forced, "Emitter", lambda **kw: None)
    monkeypatch.setattr(forced, "dependencies_available", lambda: True)
    c = controls.Controls(scenario.librivox_id, RECOGNITION, "C", gutenberg_id=scenario.gutenberg_id,
                          out_dir=tmp_path / "out-c")
    assert c.wrong_order()["passed"]
    assert made == [(paths.recording_dir(scenario.librivox_id) / "audio", str(scenario.data_dir))]


def test_wrong_order_gives_method_c_the_audio_files(scenario, tmp_path):
    audio = paths.recording_dir(scenario.librivox_id) / "audio"
    audio.mkdir(parents=True, exist_ok=True)
    for name in scenario.listed:
        (audio / name).write_bytes(b"audio")
    c = c_runner(scenario, tmp_path)
    c.wrong_order()
    linked = tmp_path / "out-c" / "wrong-order" / "data" / "recordings" / str(scenario.librivox_id) / "audio"
    assert sorted(p.name for p in linked.iterdir()) == sorted(scenario.listed)
    assert all((linked / n).resolve() == (audio / n).resolve() for n in scenario.listed)
