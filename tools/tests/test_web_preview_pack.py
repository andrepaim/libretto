"""The preview reads a prepared edition that carries only part of its text (formats.md section 5)."""
from libretto_tools import web_preview
from libretto_tools.pack import build_pack

from support_score import chaptered_edition, make_recording, make_timing, write_json


def written_pack(tmp_path, include_text=True):
    edition = chaptered_edition()
    recording = make_recording({"a.mp3": 60_000, "b.mp3": 60_000})
    timing = make_timing(edition, recording, {"a.mp3": [(8, 1_000, 2_000), (9, 2_000, 3_000)],
                                              "b.mp3": [(11, 1_000, 2_000), (12, 2_000, 3_000)]})
    pack = build_pack(edition, recording, timing, reviewed=True, checklist="1", minutes=1,
                      include_text=include_text)
    write_json(tmp_path / "recordings/42/recording.json", recording)
    write_json(tmp_path / "recordings/42/pack/42.edition-pack.json", pack)
    write_json(tmp_path / "texts/999/edition.json", edition)
    return edition, pack


def shown(view):
    """Sentence text as the page shows it: the page indexes sentences and blocks by position."""
    return [view["text"][s:e] for s, e, _ in view["sentences"]]


def test_pack_view_shows_the_included_story_and_maps_sentence_ids(tmp_path):
    edition, pack = written_pack(tmp_path)
    view = web_preview.pack_view(tmp_path, 42)
    assert view["text"] == pack["text"]["text"]
    assert shown(view)[0] == "Story B." and len(view["sentences"]) == 7  # sentences 6 to 12
    assert view["sentence_ids"] == list(range(6, 13))
    for s, e, b in view["sentences"]:
        block = view["blocks"][b]
        assert block["start"] <= s and e <= block["end"]
    by_local = {local: view["sentence_ids"][local] for local in range(len(view["sentence_ids"]))}
    for f in view["files"]:
        for local, _, _ in f["sentences"]:
            sid = by_local[local]
            original = edition["sentences"][sid]
            assert shown(view)[local] == edition["text"][original["start"]:original["end"]]
    assert [s[0] for s in view["files"][0]["sentences"]] == [2, 3]


def test_pack_view_without_text_reads_the_whole_edition(tmp_path):
    edition, _ = written_pack(tmp_path, include_text=False)
    view = web_preview.pack_view(tmp_path, 42)
    assert view["text"] == edition["text"] and len(view["sentences"]) == len(edition["sentences"])
    assert [s[0] for s in view["files"][0]["sentences"]] == [8, 9]
