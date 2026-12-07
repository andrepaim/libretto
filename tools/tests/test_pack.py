import hashlib
import json

import pytest

import support_catalog
from libretto_tools import catalog, pack
from libretto_tools.pack import PackError, build_pack, validate_pack, work_of

from support_score import (
    chaptered_edition,
    clone,
    make_edition,
    make_recording,
    make_timing,
    numbered_edition,
    write_json,
)


@pytest.fixture
def inputs():
    edition = numbered_edition(12)
    recording = make_recording({"a.mp3": 60_000, "b.mp3": 60_000, "notice.mp3": 20_000})
    timing = make_timing(
        edition,
        recording,
        {
            "a.mp3": [(i, 5_000 + 4_000 * i, 8_000 + 4_000 * i) for i in range(6)],
            "b.mp3": [(i, 2_000 + 4_000 * (i - 6), 5_000 + 4_000 * (i - 6)) for i in range(6, 12)],
        },
        skips={"a.mp3": [(0, 4_000, "notice")], "b.mp3": [(0, 1_500, "notice")]},
    )
    return edition, recording, timing


def build(inputs, **overrides):
    edition, recording, timing = inputs
    options = {"reviewed": True, "checklist": "1", "minutes": 4.5, "confirmed_skips": [("a.mp3", 0, 4_000)]}
    options.update(overrides)
    return build_pack(edition, recording, timing, **options)


@pytest.fixture
def good(inputs):
    return build(inputs)


def refused(value, fragment, **kwargs):
    problems = validate_pack(value, **kwargs)
    assert problems, "the validator accepted the pack"
    assert any(fragment in p for p in problems), problems
    return problems


# --- build ---------------------------------------------------------------------------------


def test_built_pack_is_valid_and_carries_what_section_5_lists(good, inputs):
    edition, recording, _ = inputs
    assert validate_pack(good) == []
    assert good["format"] == 1 and good["version"] == 1
    assert good["tool"]["name"] == "libretto_tools.pack"
    assert good["recording"]["librivox_id"] == 42
    assert good["recording"]["ia_identifier"] == "test_librivox"
    assert good["recording"]["files"][0] == {
        "name": "a.mp3",
        "size": 1000,
        "sha1": recording["files"][0]["sha1"],
        "duration_ms": 60_000,
        "etag": recording["files"][0]["etag"],
    }
    text = good["text"]
    assert text["text_sha256"] == edition["text_sha256"]
    assert text["source_sha256"] == edition["source"]["sha256"]
    assert text["source_url"] == edition["source"]["url"]
    assert text["importer"] == "0.1.0" and text["gutenberg_id"] == 999
    assert text["sentence_count"] == 12 and text["included"] is True
    # One chapter covers the whole edition, so the whole text is included, from offset 0.
    assert text["start"] == 0 and text["end"] == len(edition["text"]) and text["text"] == edition["text"]
    assert text["sentences"] == [dict(s, id=i) for i, s in enumerate(edition["sentences"])]
    assert text["blocks"] == [dict(b, id=i) for i, b in enumerate(edition["blocks"])]
    assert "words" not in text
    assert good["timing"]["method"] == "C"
    assert good["timing"]["files"][0]["sentences"][0] == {"id": 0, "start_ms": 5_000, "end_ms": 8_000}
    assert good["review"]["reviewed"] is True
    assert good["review"]["checklist"] == "1" and good["review"]["minutes"] == 4.5
    assert good["review"]["problems"] == []


def test_only_confirmed_skips_go_into_the_pack(good):
    skips = {f["name"]: f["skips"] for f in good["timing"]["files"]}
    assert skips == {
        "a.mp3": [{"start_ms": 0, "end_ms": 4_000, "kind": "notice"}],
        "b.mp3": [],
        "notice.mp3": [],
    }


def test_a_confirmed_skip_must_be_one_that_was_proposed(inputs):
    with pytest.raises(PackError, match="not a proposed skip"):
        build(inputs, confirmed_skips=[("a.mp3", 0, 3_000)])


def test_refuses_a_recording_the_matcher_did_not_accept(inputs):
    edition, recording, timing = inputs
    timing["accepted"] = {"accepted": False, "reasons": ["runner-up too close in b.mp3"]}
    with pytest.raises(PackError, match="runner-up too close"):
        build((edition, recording, timing))


def test_accepts_a_plain_boolean_accepted_field(inputs):
    edition, recording, timing = inputs
    timing["accepted"] = True
    assert validate_pack(build((edition, recording, timing))) == []
    timing["accepted"] = False
    with pytest.raises(PackError, match="did not accept"):
        build((edition, recording, timing))


@pytest.mark.parametrize("state", ["partly_matched", "not_matched"])
def test_refuses_a_file_with_book_text_that_is_not_matched(inputs, state):
    edition, recording, timing = inputs
    timing["files"][1]["state"] = state
    with pytest.raises(PackError, match=f"b.mp3.*{state}"):
        build((edition, recording, timing))


def test_build_anyway_marks_the_pack_not_reviewed(inputs):
    edition, recording, timing = inputs
    timing["accepted"] = {"accepted": False, "reasons": ["too unsure"]}
    timing["files"][1]["state"] = "partly_matched"
    result = build((edition, recording, timing), force=True)
    assert result["review"]["reviewed"] is False
    assert len(result["review"]["problems"]) == 2
    assert validate_pack(result, allow_unreviewed=True) == []
    refused(result, "not reviewed")


def test_refuses_a_timing_for_another_edition_even_when_forced(inputs):
    edition, recording, timing = inputs
    timing["edition"]["text_sha256"] = "0" * 64
    with pytest.raises(PackError, match="different edition"):
        build((edition, recording, timing), force=True)


def test_refuses_a_timing_made_from_other_audio_bytes(inputs):
    edition, recording, timing = inputs
    timing["files"][0]["sha1"] = "f" * 40
    with pytest.raises(PackError, match="a.mp3.*checksum"):
        build((edition, recording, timing), force=True)


def test_a_weak_etag_is_not_carried(inputs):
    edition, recording, timing = inputs
    recording["files"][0]["etag"] = 'W/"abc"'
    result = build((edition, recording, timing))
    assert result["recording"]["files"][0]["etag"] is None
    assert validate_pack(result) == []


# --- the included text: only the chapters the recording covers ------------------------------


def chaptered(placed: dict[str, list[int]]):
    edition = chaptered_edition()
    recording = make_recording({name: 60_000 for name in placed})
    timing = make_timing(
        edition,
        recording,
        {name: [(sid, 1_000 * k, 1_000 * k + 900) for k, sid in enumerate(ids)] for name, ids in placed.items()},
    )
    return edition, recording, timing


def check_excerpt(text: dict, edition: dict, sentence_ids, block_ids, chapter_ids):
    """The included text is a slice of the edition; every row keeps its identifier and its offsets
    count from the start of the included text."""
    start = text["start"]
    assert text["text"] == edition["text"][start : text["end"]]
    assert [s["id"] for s in text["sentences"]] == list(sentence_ids)
    assert [b["id"] for b in text["blocks"]] == list(block_ids)
    assert [c["id"] for c in text["chapters"]] == list(chapter_ids)
    for rows, originals in (
        (text["sentences"], edition["sentences"]),
        (text["blocks"], edition["blocks"]),
        (text["chapters"], edition["chapters"]),
    ):
        for row in rows:
            original = originals[row["id"]]
            assert row["start"] + start == original["start"] and row["end"] + start == original["end"]
            assert text["text"][row["start"] : row["end"]] == edition["text"][original["start"] : original["end"]]
            assert {k: v for k, v in row.items() if k not in ("id", "start", "end")} == {
                k: v for k, v in original.items() if k not in ("start", "end")
            }
    assert text["sentence_count"] == len(edition["sentences"])


def test_included_text_is_the_one_story_the_recording_reads():
    edition, recording, timing = chaptered({"a.mp3": [8, 9], "b.mp3": [11, 12]})  # parts of story B
    result = build((edition, recording, timing), confirmed_skips=[])
    assert validate_pack(result) == []
    text = result["text"]
    assert text["start"] == edition["chapters"][1]["start"]
    check_excerpt(text, edition, range(6, 13), range(4, 9), range(1, 4))
    assert text["included_sha256"] == hashlib.sha256(text["text"].encode()).hexdigest()
    assert text["text_sha256"] == edition["text_sha256"]  # still names the whole edition
    assert text["notices"] == edition["notices"]


def test_included_text_is_the_smallest_run_of_whole_stories():
    edition, recording, timing = chaptered({"a.mp3": [5], "b.mp3": [7]})  # end of A, start of B
    text = build((edition, recording, timing), confirmed_skips=[])["text"]
    check_excerpt(text, edition, range(1, 13), range(1, 9), range(0, 4))


def test_a_placed_sentence_outside_every_chapter_brings_that_text_in():
    edition, recording, timing = chaptered({"a.mp3": [0, 2]})  # front matter, then story A
    text = build((edition, recording, timing), confirmed_skips=[])["text"]
    check_excerpt(text, edition, range(0, 6), range(0, 4), [0])
    assert text["start"] == 0


def test_an_edition_without_chapters_is_included_whole():
    edition = make_edition(
        [
            {"kind": "paragraph", "chapter": None, "sentences": ["One here.", "Two here."]},
            {"kind": "paragraph", "chapter": None, "sentences": ["Three here."]},
        ],
        chapters=[],
    )
    recording = make_recording({"a.mp3": 60_000})
    timing = make_timing(edition, recording, {"a.mp3": [(1, 0, 900)]})
    text = build((edition, recording, timing), confirmed_skips=[])["text"]
    check_excerpt(text, edition, range(0, 3), range(0, 2), [])
    assert text["start"] == 0 and text["end"] == len(edition["text"])


def test_offsets_count_utf16_code_units():
    edition = chaptered_edition()
    # A character outside the Basic Multilingual Plane before the excerpt: two UTF-16 code units
    # for one Python character, in place of two ASCII characters, so the edition offsets stand.
    edition["text"] = edition["text"].replace("Front matter title.", "Front matter tit\U0001F40A.")
    edition["text_sha256"] = hashlib.sha256(edition["text"].encode()).hexdigest()
    recording = make_recording({"a.mp3": 60_000})
    timing = make_timing(edition, recording, {"a.mp3": [(14, 0, 900)]})
    result = build((edition, recording, timing), confirmed_skips=[])
    text = result["text"]
    assert text["start"] == edition["chapters"][4]["start"]
    assert text["text"] == "Story C.\n\nSentence number 14 here. Sentence number 15 here."
    assert validate_pack(result) == []


def excerpt_pack():
    edition, recording, timing = chaptered({"a.mp3": [8, 9], "b.mp3": [11, 12]})
    return build((edition, recording, timing), confirmed_skips=[])


def test_validator_refuses_a_placed_sentence_outside_the_included_text():
    pack_ = excerpt_pack()
    pack_["timing"]["files"][1]["sentences"][1]["id"] = 14  # exists in the edition, not in the excerpt
    refused(pack_, "not in the included text")


def test_validator_refuses_an_included_text_that_was_changed():
    pack_ = excerpt_pack()
    pack_["text"]["text"] = pack_["text"]["text"].replace("Part", "Pert")
    refused(pack_, "included_sha256")


def test_validator_refuses_offsets_outside_the_included_text():
    pack_ = excerpt_pack()
    pack_["text"]["sentences"][-1]["end"] = len(pack_["text"]["text"]) + 1
    refused(pack_, "outside the included text")


def test_validator_refuses_an_end_that_does_not_match_the_included_length():
    pack_ = excerpt_pack()
    pack_["text"]["end"] += 1
    refused(pack_, "text.end")


def test_validator_refuses_identifiers_out_of_order():
    pack_ = excerpt_pack()
    rows = pack_["text"]["sentences"]
    rows[0]["id"], rows[1]["id"] = rows[1]["id"], rows[0]["id"]
    refused(pack_, "identifiers")


def test_validator_refuses_a_sentence_whose_block_is_not_included():
    pack_ = excerpt_pack()
    pack_["text"]["sentences"][0]["block"] = 0
    refused(pack_, "block 0")


def test_pack_of_one_story_is_much_smaller_than_the_collection():
    stories = [
        {"kind": "paragraph", "chapter": c, "sentences": [f"Story {c} sentence {i} here." for i in range(200)]}
        for c in range(9)
    ]
    edition = make_edition(stories, chapters=[{"title": f"S{c}", "level": 1} for c in range(9)])
    recording = make_recording({"a.mp3": 600_000})
    timing = make_timing(
        edition, recording, {"a.mp3": [(1000 + i, 1_000 * i, 1_000 * i + 900) for i in range(200)]}
    )
    whole = len(edition["text"])
    included = len(build((edition, recording, timing), confirmed_skips=[])["text"]["text"])
    assert included < whole / 8


# --- review: only a person says a pack is reviewed -----------------------------------------


def test_a_pack_is_not_reviewed_unless_a_person_says_so(inputs):
    with pytest.raises(PackError, match="--review"):
        build(inputs, reviewed=False)


def test_reviewed_needs_the_checklist_and_the_minutes(inputs):
    with pytest.raises(PackError, match="checklist"):
        build(inputs, checklist=None)
    with pytest.raises(PackError, match="minutes"):
        build(inputs, minutes=None)


def test_a_pack_for_inspection_needs_no_review(inputs):
    result = build(inputs, reviewed=False, checklist=None, minutes=None, force=True)
    assert result["review"]["reviewed"] is False
    assert result["review"]["checklist"] is None and result["review"]["minutes"] is None
    assert any("No person" in p for p in result["review"]["problems"])
    assert validate_pack(result, allow_unreviewed=True) == []
    refused(result, "not reviewed")


def test_validator_wants_checklist_and_minutes_on_a_reviewed_pack(good):
    good["review"]["checklist"] = None
    refused(good, "checklist")


# --- the order of the audio files -----------------------------------------------------------


def test_validator_refuses_audio_files_out_of_text_order(inputs):
    edition, recording, timing = inputs
    recording["files"][0], recording["files"][1] = recording["files"][1], recording["files"][0]
    timing["files"][0], timing["files"][1] = timing["files"][1], timing["files"][0]
    with pytest.raises(PackError, match="text order"):
        build((edition, recording, timing), force=True)


def test_validator_reports_the_order_even_for_a_pack_for_inspection(good):
    # Listened to as b.mp3 then a.mp3, in both lists: the text goes back.
    for files in (good["recording"]["files"], good["timing"]["files"]):
        files[0], files[1] = files[1], files[0]
    problems = refused(good, "text order", allow_unreviewed=True)
    assert any("'a.mp3' comes after 'b.mp3'" in p for p in problems)


def test_the_timing_must_list_its_files_in_the_recordings_order(good):
    # The recording plays a.mp3 first; the timing lists b.mp3 first. The app places each entry by
    # its name, so the text order is fine, but the pack is not as `pack build` writes it.
    files = good["timing"]["files"]
    files[0], files[1] = files[1], files[0]
    problems = refused(good, "listening order", allow_unreviewed=True)
    assert not any("text order" in p for p in problems)
    # The other way round, the text goes back in listening order: both are reported.
    files[0], files[1] = files[1], files[0]
    rec = good["recording"]["files"]
    rec[0], rec[1] = rec[1], rec[0]
    problems = refused(good, "listening order", allow_unreviewed=True)
    assert any("'a.mp3' comes after 'b.mp3'" in p for p in problems)


def test_text_can_be_left_out(inputs):
    result = build(inputs, include_text=False)
    assert result["text"]["included"] is False
    assert "text" not in result["text"] and "sentences" not in result["text"]
    assert validate_pack(result) == []


def test_build_refuses_rather_than_write_an_invalid_pack(inputs):
    edition, recording, timing = inputs
    timing["files"][0]["sentences"][1]["start_ms"] = 7_000  # overlaps sentence 0
    with pytest.raises(PackError, match="overlap"):
        build((edition, recording, timing))


# --- validate: every refusal of section 5 --------------------------------------------------


def test_unknown_format(good):
    good["format"] = 2
    refused(good, "format")


def test_missing_format(good):
    del good["format"]
    refused(good, "format")


def test_missing_field(good):
    del good["review"]
    refused(good, "review")


def test_version_must_be_a_positive_whole_number(good):
    good["version"] = 0
    refused(good, "version")


def test_missing_checksum(good):
    del good["recording"]["files"][1]["sha1"]
    refused(good, "sha1")


@pytest.mark.parametrize("value", ["ABC", "a" * 39, "A" * 40, "g" * 40, None, 12])
def test_malformed_file_checksum(good, value):
    good["recording"]["files"][1]["sha1"] = value
    refused(good, "sha1")


@pytest.mark.parametrize("field", ["text_sha256", "source_sha256"])
def test_malformed_text_checksums(good, field):
    good["text"][field] = "1234"
    refused(good, field)


def test_weak_etag(good):
    good["recording"]["files"][0]["etag"] = 'W/"x"'
    refused(good, "weak")


def test_timing_file_not_in_recording(good):
    good["timing"]["files"][2]["name"] = "other.mp3"
    refused(good, "other.mp3")


def test_timing_file_named_twice(good):
    good["timing"]["files"][2] = clone(good["timing"]["files"][1])
    refused(good, "twice")


def test_time_beyond_the_end_of_the_file(good):
    good["timing"]["files"][1]["sentences"][-1]["end_ms"] = 60_001
    refused(good, "60001")


def test_negative_time(good):
    good["timing"]["files"][0]["skips"][0]["start_ms"] = -1
    refused(good, "outside")


def test_sentence_ending_before_it_starts(good):
    s = good["timing"]["files"][0]["sentences"][2]
    s["end_ms"] = s["start_ms"] - 1
    refused(good, "ends before it starts")


def test_overlapping_sentences(good):
    good["timing"]["files"][0]["sentences"][1]["start_ms"] = 7_999
    refused(good, "overlap")


def test_sentences_out_of_order(good):
    files = good["timing"]["files"][0]["sentences"]
    files[0], files[1] = files[1], files[0]
    refused(good, "order")


def test_unknown_sentence_identifier(good):
    good["timing"]["files"][1]["sentences"][-1]["id"] = 12
    refused(good, "12")


def test_sentence_in_two_files(good):
    good["timing"]["files"][2]["sentences"] = [{"id": 3, "start_ms": 0, "end_ms": 100}]
    refused(good, "two files")


def test_sentence_twice_in_one_file(good):
    good["timing"]["files"][0]["sentences"][5]["id"] = 4
    refused(good, "twice")


def test_skip_overlapping_a_sentence(good):
    good["timing"]["files"][0]["skips"][0]["end_ms"] = 5_001
    refused(good, "overlaps sentence 0")


def test_skip_touching_a_sentence_is_allowed(good):
    good["timing"]["files"][0]["skips"][0]["end_ms"] = 5_000
    assert validate_pack(good) == []


def test_text_checksum_does_not_match_included_text(good):
    good["text"]["text"] += " "
    refused(good, "included_sha256")


def test_sentence_count_does_not_match_included_sentences(good):
    good["text"]["sentence_count"] = 11
    refused(good, "sentence_count")


def test_every_problem_is_reported_not_just_the_first(good):
    good["format"] = 3
    good["timing"]["files"][1]["sentences"][-1]["id"] = 99
    assert len(validate_pack(good)) >= 2


# --- command line --------------------------------------------------------------------------


def write_catalog(monkeypatch, date="2026-11-30", books=None):
    """A catalog copy (formats.md section 8) in $LIBRETTO_DATA naming recording 42, made through the
    catalog tool itself from invented answers."""
    monkeypatch.setattr(catalog.time, "sleep", lambda s: None)
    books = books if books is not None else [
        support_catalog.book(41, "Another Book"),
        support_catalog.book(42, "The Test Book (Version 2)", authors=[("Ann", "Author", "", ""), ("Bo", "Writer", "", "")]),
    ]
    items = [{"identifier": b["url_iarchive"].rsplit("/", 1)[1], "downloads": 10} for b in books]
    http = support_catalog.CatalogHttp(books, items=items, scrape_count=100)
    catalog.copy_librivox(date, http=http, page_size=100)
    catalog.copy_downloads(date, http=http)


@pytest.fixture
def data(tmp_path, monkeypatch, inputs):
    edition, recording, timing = inputs
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    write_json(tmp_path / "texts/999/edition.json", edition)
    write_json(tmp_path / "recordings/42/recording.json", recording)
    write_json(tmp_path / "recordings/42/timing/c-test.json", timing)
    write_catalog(monkeypatch)
    return tmp_path


def write_record(data, **fields):
    """A review record (formats.md section 7) for the timing file as it is on disk now."""
    timing_bytes = (data / "recordings/42/timing/c-test.json").read_bytes()
    record = {"format": 1, "checklist": "1", "items": [], "verdict": "accepted", "minutes": 3,
              "finished_at": "2026-12-01T10:00:00+00:00", "reasons": [], "confirmed_skips": [],
              "refused_skips": [], "restored": [],
              "timing": {"config": "c-test", "sha256": hashlib.sha256(timing_bytes).hexdigest()}}
    record.update(fields)
    return write_json(data / "recordings/42/review/c-test.json", record)


def test_cli_build_writes_the_pack_and_validate_accepts_it(data, capsys):
    write_record(data, confirmed_skips=[{"file": "a.mp3", "start_ms": 0, "end_ms": 4_000, "kind": "notice"},
                                        {"file": "b.mp3", "start_ms": 0, "end_ms": 1_500, "kind": "notice"}])
    code = pack.main(["build", "42", "--timing", "c-test", "--review"])
    assert code == 0, capsys.readouterr()
    out = data / "recordings/42/pack/42.edition-pack.json"
    written = json.loads(out.read_text())
    assert [len(f["skips"]) for f in written["timing"]["files"]] == [1, 1, 0]
    assert written["review"]["minutes"] == 3 and written["review"]["checklist"] == "1"
    # The work, from recording.json's title and the catalog copy's authors.
    assert written["work"] == {"title": "Test", "authors": ["Ann Author", "Bo Writer"]}
    assert pack.main(["validate", str(out)]) == 0


def test_cli_build_without_the_recording_in_the_catalog_is_refused(data, monkeypatch, capsys):
    write_catalog(monkeypatch, date="2026-12-01", books=[support_catalog.book(41, "Another Book")])
    write_record(data)
    assert pack.main(["build", "42", "--timing", "c-test", "--review"]) == 1
    err = capsys.readouterr().err
    assert "catalog copy 2026-12-01" in err and "--catalog" in err
    # An older copy that names it can be chosen.
    assert pack.main(["build", "42", "--timing", "c-test", "--review", "--catalog", "2026-11-30"]) == 0


def test_cli_force_without_a_catalog_record_builds_a_pack_without_its_work(data, monkeypatch, capsys):
    write_catalog(monkeypatch, date="2026-12-01", books=[support_catalog.book(41, "Another Book")])
    assert pack.main(["build", "42", "--timing", "c-test", "--force"]) == 0
    written = json.loads((data / "recordings/42/pack/42.edition-pack.json").read_text())
    assert "work" not in written
    assert "catalog" in capsys.readouterr().out


def test_cli_build_refuses_with_a_message_and_nonzero_exit(data, capsys):
    timing_path = data / "recordings/42/timing/c-test.json"
    timing = json.loads(timing_path.read_text())
    timing["accepted"] = {"accepted": False, "reasons": ["file b.mp3 has no clear winner"]}
    write_json(timing_path, timing)
    write_record(data)
    code = pack.main(["build", "42", "--timing", "c-test", "--review"])
    assert code != 0
    err = capsys.readouterr().err
    assert "no clear winner" in err and "--force" in err
    assert not (data / "recordings/42/pack/42.edition-pack.json").exists()


def test_cli_build_without_a_review_is_refused(data, capsys):
    code = pack.main(["build", "42", "--timing", "c-test"])
    assert code != 0
    assert "--review" in capsys.readouterr().err
    assert not (data / "recordings/42/pack/42.edition-pack.json").exists()


def test_cli_a_record_without_minutes_is_refused(data, capsys):
    write_record(data, minutes=None)
    code = pack.main(["build", "42", "--timing", "c-test", "--review"])
    assert code != 0
    assert "minutes" in capsys.readouterr().err


def test_cli_force_builds_for_inspection_without_a_review(data, capsys):
    code = pack.main(["build", "42", "--timing", "c-test", "--force"])
    assert code == 0
    written = json.loads((data / "recordings/42/pack/42.edition-pack.json").read_text())
    assert written["review"]["reviewed"] is False
    assert "NOT REVIEWED" in capsys.readouterr().out


def test_cli_validate_lists_problems_and_exits_nonzero(data, good, capsys):
    good["timing"]["files"][0]["sentences"][1]["start_ms"] = 7_999
    path = write_json(data / "bad.json", good)
    assert pack.main(["validate", str(path)]) == 1
    assert "overlap" in capsys.readouterr().out


def test_cli_validate_reports_unreadable_json(data, capsys):
    path = data / "broken.json"
    path.write_text("{not json")
    assert pack.main(["validate", str(path)]) == 1
    assert "JSON" in capsys.readouterr().out


def test_the_work_is_the_recordings_title_without_its_version_and_the_catalogs_authors():
    record = catalog.normalise(support_catalog.book(16158, "Crocodile (Version 2)", author=("Fyodor", " Dostoyevsky ", "", "")))
    assert work_of({"title": "Crocodile (Version 2)"}, record) == {"title": "Crocodile", "authors": ["Fyodor Dostoyevsky"]}
    assert work_of({"title": "Alice's Adventures in Wonderland (version 2)"}, record)["title"] == "Alice's Adventures in Wonderland"
    # Only LibriVox's own marker goes; other brackets are part of the title.
    assert work_of({"title": "Poems (Selection)"}, record)["title"] == "Poems (Selection)"
    # Without a title in recording.json, the catalog's.
    assert work_of({}, record)["title"] == "Crocodile"
    # An author with one name only.
    one = catalog.normalise(support_catalog.book(5, "Beowulf", author=("", "Anonymous", "", "")))
    assert work_of({"title": "Beowulf"}, one)["authors"] == ["Anonymous"]


def test_the_work_goes_into_the_pack_and_a_pack_without_it_is_still_valid(inputs):
    work = {"title": "The Test Book", "authors": ["Ann Author"]}
    result = build(inputs, work=work)
    assert result["work"] == work
    assert validate_pack(result) == []
    assert "work" not in build(inputs)


@pytest.mark.parametrize("work", [
    "The Test Book", {"authors": ["Ann Author"]}, {"title": "", "authors": []}, {"title": "T", "authors": "Ann"},
    {"title": "T", "authors": [""]}, {"title": "T", "authors": [5]}, None,
])
def test_a_work_without_a_title_or_a_list_of_authors_is_refused(good, work):
    good["work"] = work
    refused(good, "`work` must hold")


def test_cli_validate_refuses_nan_as_the_app_does(data, good, capsys):
    path = data / "nan.json"
    path.write_text(json.dumps(good).replace('"minutes": 4.5', '"minutes": NaN'))
    assert "NaN" in path.read_text()
    assert pack.main(["validate", str(path)]) == 1
    assert "not valid JSON" in capsys.readouterr().out


def test_a_pack_built_without_a_record_says_so_in_its_review(good):
    review = good["review"]
    assert (review["verdict"], review["record_sha256"], review["refused_skips"], review["restored"]) == (None, None, [], [])
