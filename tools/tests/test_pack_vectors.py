"""The shared prepared-edition vectors of testdata/pack/, run through the Python validator.

The app's validator (core, `PackVectorsTest`) runs the same files against the same
`expected.json`, so the two validators are held to the same answers. The Python validator returns
sentences, not codes; the table below names each sentence by the code the vectors use. A problem
no pattern names fails the test, so a new kind of refusal must be given a code here and in core.
"""
from __future__ import annotations

import json
import re
from pathlib import Path

import pytest

from libretto_tools.pack_validate import PackJsonError, loads_pack, validate_pack

VECTORS = Path(__file__).resolve().parents[2] / "testdata" / "pack"

# In order: the first pattern that matches names the problem.
CODES = [
    ("highlights", r"^Invalid highlights:"),
    ("not_object", r"^The file is not a JSON object"),
    ("format", r"^Unknown format "),
    ("version", r"^`version` is "),
    ("tool", r"^`tool` must hold "),
    ("recording_missing", r"^The `recording` section is missing"),
    ("librivox_id", r"^`recording\.librivox_id` is missing"),
    ("ia_identifier", r"^`recording\.ia_identifier` is missing"),
    ("files_missing", r"^`recording\.files` must list "),
    ("file_name", r"^Recording file \d+ has no `name`"),
    ("file_twice", r"^The recording lists audio file '.*' twice"),
    ("sha1_missing", r"^Audio file '.*': the `sha1` checksum is missing"),
    ("sha1_malformed", r"^Audio file '.*': the `sha1` checksum .* is malformed"),
    ("size", r"^Audio file '.*': `size` is "),
    ("duration", r"^Audio file '.*': `duration_ms` is "),
    ("etag_missing", r"^Audio file '.*': `etag` is missing"),
    ("etag_type", r"^Audio file '.*': `etag` must be a string or null"),
    ("etag_weak", r"^Audio file '.*': the ETag .* is a weak one"),
    ("text_missing", r"^The `text` section is missing"),
    ("text_field", r"^`text\.(source_url|importer)` is missing"),
    ("checksum_missing", r"^`text\.(source_sha256|text_sha256)` checksum is missing"),
    ("checksum_malformed", r"^`text\.(source_sha256|text_sha256)` checksum .* is malformed"),
    ("sentence_count", r"^`text\.sentence_count` is "),
    ("included_flag", r"^`text\.included` must be true or false"),
    ("included_list_missing", r"^The text is marked as included but `text\.(blocks|chapters|sentences|notices)` is missing"),
    ("included_text_missing", r"^The text is marked as included but `text\.text` is missing"),
    ("included_sha256_mismatch", r"^`text\.included_sha256` is .* but the included text has checksum "),
    ("included_sha256_malformed", r"^`text\.included_sha256` is .*; it must be the 64-digit checksum"),
    ("text_start", r"^`text\.start` is "),
    ("text_end", r"^`text\.end` is "),
    ("row_id", r"^A row of `text\.\w+` has no whole-number `id`"),
    ("row_order", r"^`text\.\w+` identifiers must increase in text order"),
    ("row_outside", r"^\w+ \S+ runs from .* outside the included text"),
    ("block_chapter", r"^Block \S+ belongs to chapter .*, which is not included"),
    ("sentence_block", r"^Sentence \S+ lies in block .*, which is not included"),
    ("sentence_count_low", r"^Sentence \S+ is included, but `text\.sentence_count` is "),
    ("timing_missing", r"^The `timing` section is missing"),
    ("method", r"^`timing\.method` is missing"),
    ("timing_files_missing", r"^`timing\.files` is missing"),
    ("timing_file_name", r"^Timing file \d+ has no `name`"),
    ("timing_file_twice", r"^The timing names audio file '.*' twice"),
    ("timing_file_unlisted", r"^The timing names audio file '.*', which the recording does not list"),
    ("timing_file_lists", r"^Timing file '.*' needs `sentences` and `skips` lists"),
    ("sentence_id", r"^In '.*', a sentence has no whole-number `id`"),
    ("sentence_unknown", r"^In '.*', sentence \S+ does not exist in the text"),
    ("sentence_not_included", r"^In '.*', sentence \S+ is not in the included text"),
    ("sentence_twice_file", r"^In '.*', sentence \S+ appears twice in this file"),
    ("sentence_two_files", r"^In '.*', sentence \S+ also appears in '.*': a sentence appears in two files"),
    ("skip_not_object", r"^In '.*', skip \d+ is not an object"),
    ("time_not_whole", r"^In '.*', (sentence|skip) \S+ needs whole-number `start_ms` and `end_ms`"),
    ("time_reversed", r"^In '.*', (sentence|skip) \S+ ends before it starts"),
    ("time_outside", r"^In '.*', (sentence|skip) \S+ \(.*\) lies outside its audio file"),
    ("out_of_order", r"^In '.*', sentence \S+ starts at .* sentences are out of time order"),
    ("overlap", r"^In '.*', sentence \S+ starts at .* sentence times overlap"),
    ("skip_overlap", r"^In '.*', skip \d+ \(.*\) overlaps sentence "),
    ("timing_file_order", r"^The timing lists audio file '.*' after '.*', but the recording plays"),
    ("file_order", r"^The audio files are not in text order"),
    ("review_missing", r"^The `review` section is missing"),
    ("reviewed_flag", r"^`review\.reviewed` is "),
    ("checklist", r"^`review\.checklist` must name "),
    ("reviewed_at", r"^`review\.reviewed_at` must be "),
    ("minutes", r"^`review\.minutes` is "),
    ("not_reviewed", r"^The pack is marked as not reviewed"),
    ("included_text_not_unicode", r"^`text\.text` holds a lone surrogate"),
    ("gutenberg_id", r"^`text\.gutenberg_id` is "),
    ("timing_config", r"^`timing\.config` must be "),
    ("unread", r"^`timing\.unread` "),
    ("file_state", r"^Timing file '.*': `state` is "),
    ("skip_kind", r"^In '.*', skip \d+: `kind` is "),
    ("block_kind", r"^Block \S+: `kind` is "),
    ("chapter_title", r"^Chapter \S+ has no `title`"),
    ("chapter_level", r"^Chapter \S+: `level` is "),
    ("sentence_words", r"^Sentence \S+: `first_word` and `last_word` are "),
    ("notice_type", r"^`text\.notices` item \d+ is "),
    ("review_problems", r"^`review\.problems` must be "),
    ("verdict", r"^`review\.verdict` is "),
    ("record_sha256", r"^`review\.record_sha256` is "),
    ("refused_skips", r"^`review\.refused_skips` "),
    ("restored", r"^`review\.restored` "),
    ("work", r"^`work` must hold "),
]


def code_of(problem: str) -> str:
    for code, pattern in CODES:
        if re.search(pattern, problem):
            return code
    raise AssertionError(f"no code names this problem: {problem}")


def problems_of(path: Path, allow_unreviewed: bool) -> list[str]:
    try:
        value = loads_pack(path.read_bytes())
    except PackJsonError:
        return ["not_json"]
    return sorted(code_of(p) for p in validate_pack(value, allow_unreviewed=allow_unreviewed))


EXPECTED = json.loads((VECTORS / "expected.json").read_text(encoding="utf-8"))


def test_every_vector_file_has_an_expected_result():
    names = {p.stem for p in VECTORS.glob("*.json")} - {"expected"}
    assert names == set(EXPECTED)


@pytest.mark.parametrize("name", sorted(EXPECTED))
def test_vector(name):
    expected = EXPECTED[name]
    assert problems_of(VECTORS / f"{name}.json", expected["allow_unreviewed"]) == expected["problems"]


def test_the_codes_are_distinct():
    codes = [code for code, _ in CODES]
    assert len(codes) == len(set(codes))


def test_the_problems_stop_at_the_hundredth_in_check_order():
    # core's PackReader.MAX_PROBLEMS: enough to refuse a pack, and a bound on the work and memory a
    # malformed one can cost. 300 skips that each cover the three sentences of 'a.mp3' would be 900 overlaps.
    pack = json.loads((VECTORS / "valid.json").read_text(encoding="utf-8"))
    first = pack["timing"]["files"][0]
    assert [s["id"] for s in first["sentences"]] == [4, 5, 6]
    first["skips"] += [{"start_ms": 4000, "end_ms": 31000, "kind": "notice"} for _ in range(300)]
    problems = validate_pack(pack)
    assert len(problems) == 100
    assert all(code_of(p) == "skip_overlap" for p in problems)
    # per skip, in the file's sentence order: skip 1 with 4, 5 and 6, then skip 2 ...
    shown = [re.search(r"skip (\d+) .* sentence (\d+)", p).groups() for p in problems]
    assert shown[:4] == [("1", "4"), ("1", "5"), ("1", "6"), ("2", "4")]
    assert shown[-1] == ("34", "4")
    # A problem found earlier in the check order comes first and counts towards the hundred.
    pack["version"] = 0
    problems = validate_pack(pack)
    assert len(problems) == 100 and code_of(problems[0]) == "version"
    assert re.search(r"skip (\d+) .* sentence (\d+)", problems[-1]).groups() == shown[98]
