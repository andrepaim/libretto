import json

import pytest

from libretto_tools import pack
from libretto_tools.pack import PackError, build_pack, validate_pack

from support_score import clone, make_recording, make_timing, numbered_edition, write_json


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
    options = {"checklist": "1", "minutes": 4.5, "confirmed_skips": [("a.mp3", 0, 4_000)]}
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
    assert text["sentences"] == edition["sentences"] and "words" not in text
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
    refused(good, "text_sha256")


def test_sentence_count_does_not_match_included_sentences(good):
    good["text"]["sentence_count"] = 11
    refused(good, "sentence_count")


def test_every_problem_is_reported_not_just_the_first(good):
    good["format"] = 3
    good["timing"]["files"][1]["sentences"][-1]["id"] = 99
    assert len(validate_pack(good)) >= 2


# --- command line --------------------------------------------------------------------------


@pytest.fixture
def data(tmp_path, monkeypatch, inputs):
    edition, recording, timing = inputs
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    write_json(tmp_path / "texts/999/edition.json", edition)
    write_json(tmp_path / "recordings/42/recording.json", recording)
    write_json(tmp_path / "recordings/42/timing/c-test.json", timing)
    return tmp_path


def test_cli_build_writes_the_pack_and_validate_accepts_it(data, capsys):
    code = pack.main(
        ["build", "42", "--timing", "c-test", "--checklist", "1", "--minutes", "3",
         "--confirm-skip", "a.mp3:0", "--confirm-skip", "b.mp3:0-1500"]
    )
    assert code == 0, capsys.readouterr()
    out = data / "recordings/42/pack/42.edition-pack.json"
    written = json.loads(out.read_text())
    assert [len(f["skips"]) for f in written["timing"]["files"]] == [1, 1, 0]
    assert pack.main(["validate", str(out)]) == 0


def test_cli_build_refuses_with_a_message_and_nonzero_exit(data, capsys):
    timing_path = data / "recordings/42/timing/c-test.json"
    timing = json.loads(timing_path.read_text())
    timing["accepted"] = {"accepted": False, "reasons": ["file b.mp3 has no clear winner"]}
    write_json(timing_path, timing)
    code = pack.main(["build", "42", "--timing", "c-test", "--checklist", "1", "--minutes", "3"])
    assert code != 0
    err = capsys.readouterr().err
    assert "no clear winner" in err and "--force" in err
    assert not (data / "recordings/42/pack/42.edition-pack.json").exists()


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
