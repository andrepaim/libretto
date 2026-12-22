"""The prepared-edition validator, docs/formats.md section 5.

``validate_pack`` returns every problem it finds as a sentence a person can act on; an empty list
means the pack is valid. It never raises on bad input. ``loads_pack`` reads a pack's bytes as JSON
the way the app does: strictly, without the ``NaN`` and ``Infinity`` Python's ``json`` accepts.

The app's validator (``core``, ``PackReader.kt``) makes the same checks; the shared vectors in
``testdata/pack/`` hold the two to the same answers.
"""
from __future__ import annotations

import hashlib
import json
import math
import re

FORMAT = 1
# fullmatch, not match: "$" also matches before a final line break.
_HEX40 = re.compile(r"[0-9a-f]{40}")
_HEX64 = re.compile(r"[0-9a-f]{64}")
_REBUILD = "Rebuild the pack with `pack build`; do not edit a pack by hand."

FILE_STATES = ("matched", "partly_matched", "not_matched", "no_book_text")
SKIP_KINDS = ("notice", "closing", "other")
BLOCK_KINDS = ("heading", "paragraph", "verse", "other")
VERDICTS = ("accepted", "rejected")


class PackJsonError(ValueError):
    """The bytes are not a JSON document (or not UTF-8)."""


def _no_constant(name: str):
    raise ValueError(f"{name} is not a JSON number")


def loads_pack(data: bytes | str):
    """The JSON value in ``data``, read as strictly as the app reads it, or ``PackJsonError``."""
    try:
        text = data.decode("utf-8") if isinstance(data, bytes) else data
        return json.loads(text, parse_constant=_no_constant)
    except (ValueError, UnicodeDecodeError) as error:  # JSONDecodeError is a ValueError
        raise PackJsonError(str(error)) from None


def _is_int(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_number(value) -> bool:
    return _is_int(value) or (isinstance(value, float) and math.isfinite(value))


def _is_hex(pattern: re.Pattern, value) -> bool:
    return isinstance(value, str) and pattern.fullmatch(value) is not None


def _named(value) -> bool:
    """A string with something besides spaces, tabs and line breaks (the same test as Kotlin's)."""
    return isinstance(value, str) and value.strip(" \t\n\r") != ""


def _lone_surrogate(text: str) -> int | None:
    """The index of the first lone surrogate in ``text``, or None. JSON's ``\\ud800`` escapes can
    make one; a pair written as two escapes is joined into one character by the JSON reader."""
    for index, char in enumerate(text):
        if "\ud800" <= char <= "\udfff":
            return index
    return None


def _length16(text: str) -> int:
    """The length in UTF-16 code units, counting a lone surrogate as one, as Kotlin does."""
    return len(text.encode("utf-16-le", "surrogatepass")) // 2


MAX_PROBLEMS = 100  # as core's PackReader.MAX_PROBLEMS


class _Enough(Exception):
    """MAX_PROBLEMS problems are kept: enough to refuse the pack."""


class _Problems(list):
    """The problems found so far; the check stops at the MAX_PROBLEMS-th."""

    def append(self, problem) -> None:
        super().append(problem)
        if len(self) >= MAX_PROBLEMS:
            raise _Enough


def validate_pack(pack, *, allow_unreviewed: bool = False) -> list[str]:
    """Every reason to refuse ``pack`` (a parsed JSON value), up to MAX_PROBLEMS of them, in the order
    the checks find them. Empty when it is valid.

    ``allow_unreviewed`` accepts a pack built anyway for inspection (``review.reviewed`` false),
    for inspection. Listening previews require additional checks in book_release and on the phone.
    """
    problems = _Problems()
    try:
        _validate(pack, allow_unreviewed, problems)
    except _Enough:
        pass  # a malformed pack costs no more work or memory than this
    return list(problems)


def _validate(pack, allow_unreviewed: bool, problems: list[str]) -> None:
    if not isinstance(pack, dict):
        problems.append("The file is not a JSON object, so it is not a prepared edition.")
        return
    if not (_is_int(pack.get("format")) and pack.get("format") == FORMAT):
        problems.append(
            f"Unknown format {pack.get('format')!r}: this validator understands format {FORMAT}. "
            "Use a tool that knows this format, or rebuild the pack."
        )
    version = pack.get("version")
    if not _is_int(version) or version < 1:
        problems.append(f"`version` is {version!r}; it must be a whole number of at least 1. {_REBUILD}")
    tool = pack.get("tool")
    if not isinstance(tool, dict) or not isinstance(tool.get("name"), str) or not isinstance(tool.get("version"), str):
        problems.append(f"`tool` must hold the `name` and `version` of the tool that built the pack. {_REBUILD}")
    if "work" in pack:  # optional: packs built before 2 December 2026 have none
        work = pack["work"]
        if not (
            isinstance(work, dict) and _named(work.get("title"))
            and isinstance(work.get("authors"), list) and all(_named(a) for a in work["authors"])
        ):
            problems.append(
                f"`work` must hold the work's `title` (a string that is not empty) and its `authors` (a list of "
                f"names). {_REBUILD}"
            )

    durations = _check_recording(pack.get("recording"), problems)
    sentence_count, included = _check_text(pack.get("text"), problems)
    _check_timing(pack.get("timing"), durations, sentence_count, included, problems)
    _check_review(pack.get("review"), allow_unreviewed, problems)
    if not problems and "highlights" in pack:
        from .highlights import Edition

        try:
            Edition.from_pack(pack).validate(pack["highlights"])
        except (KeyError, TypeError, ValueError, IndexError) as error:
            problems.append(f"Invalid highlights: {error}")


def _check_recording(recording, problems: list[str]) -> dict[str, int | None]:
    durations: dict[str, int | None] = {}
    if not isinstance(recording, dict):
        problems.append(f"The `recording` section is missing. {_REBUILD}")
        return durations
    if recording.get("librivox_id") in (None, ""):
        problems.append(f"`recording.librivox_id` is missing. {_REBUILD}")
    if not isinstance(recording.get("ia_identifier"), str):
        problems.append(f"`recording.ia_identifier` is missing. {_REBUILD}")
    files = recording.get("files")
    if not isinstance(files, list) or not files:
        problems.append(f"`recording.files` must list the audio files. {_REBUILD}")
        return durations
    for index, row in enumerate(files):
        if not isinstance(row, dict) or not isinstance(row.get("name"), str):
            problems.append(f"Recording file {index} has no `name`. {_REBUILD}")
            continue
        name = row["name"]
        if name in durations:
            problems.append(f"The recording lists audio file '{name}' twice. {_REBUILD}")
        sha1 = row.get("sha1")
        if sha1 is None:
            problems.append(f"Audio file '{name}': the `sha1` checksum is missing. {_REBUILD}")
        elif not _is_hex(_HEX40, sha1):
            problems.append(
                f"Audio file '{name}': the `sha1` checksum {sha1!r} is malformed; it must be 40 lower-case "
                f"hex digits. {_REBUILD}"
            )
        size = row.get("size")
        if not _is_int(size) or size <= 0:
            problems.append(f"Audio file '{name}': `size` is {size!r}; it must be a positive number of bytes.")
        duration = row.get("duration_ms")
        if not _is_int(duration) or duration <= 0:
            problems.append(f"Audio file '{name}': `duration_ms` is {duration!r}; it must be a positive whole number.")
            duration = None
        if "etag" not in row:
            problems.append(f"Audio file '{name}': `etag` is missing (use null when there was no strong ETag).")
        else:
            etag = row["etag"]
            if etag is not None and not isinstance(etag, str):
                problems.append(f"Audio file '{name}': `etag` must be a string or null.")
            elif isinstance(etag, str) and etag.startswith("W/"):
                problems.append(
                    f"Audio file '{name}': the ETag {etag} is a weak one, which does not name one version of "
                    "the file. Store null instead."
                )
        durations[name] = duration
    return durations


def _check_text(text, problems: list[str]) -> tuple[int | None, set[int] | None]:
    """The edition's sentence count, and the identifiers of the included sentences (None when the
    text is not included or could not be read)."""
    if not isinstance(text, dict):
        problems.append(f"The `text` section is missing. {_REBUILD}")
        return None, None
    for field in ("source_url", "importer"):
        if not isinstance(text.get(field), str) or not text.get(field):
            problems.append(f"`text.{field}` is missing. {_REBUILD}")
    for field in ("source_sha256", "text_sha256"):
        value = text.get(field)
        if value is None:
            problems.append(f"`text.{field}` checksum is missing. {_REBUILD}")
        elif not _is_hex(_HEX64, value):
            problems.append(
                f"`text.{field}` checksum {value!r} is malformed; it must be 64 lower-case hex digits. {_REBUILD}"
            )
    gutenberg_id = text.get("gutenberg_id")
    if not _is_int(gutenberg_id) or gutenberg_id < 1:
        problems.append(
            f"`text.gutenberg_id` is {gutenberg_id!r}; it must be the book's Project Gutenberg number. {_REBUILD}"
        )
    count = text.get("sentence_count")
    if not _is_int(count) or count < 0:
        problems.append(f"`text.sentence_count` is {count!r}; it must be a whole number. {_REBUILD}")
        count = None
    included = text.get("included")
    if not isinstance(included, bool):
        problems.append(f"`text.included` must be true or false. {_REBUILD}")
        return count, None
    if not included:
        return count, None
    return count, _check_included(text, count, problems)


def _check_included(text: dict, count: int | None, problems: list[str]) -> set[int] | None:
    body = text.get("text")
    missing = [f for f in ("blocks", "chapters", "sentences", "notices") if not isinstance(text.get(f), list)]
    for field in missing:
        problems.append(f"The text is marked as included but `text.{field}` is missing. {_REBUILD}")
    if not isinstance(body, str):
        problems.append(f"The text is marked as included but `text.text` is missing. {_REBUILD}")
        return None
    length = _length16(body)
    lone = _lone_surrogate(body)
    if lone is not None:
        problems.append(
            f"`text.text` holds a lone surrogate (at character {lone}), so it is not Unicode text and has "
            f"no checksum. {_REBUILD}"
        )
    digest = text.get("included_sha256")
    if not _is_hex(_HEX64, digest):
        problems.append(
            f"`text.included_sha256` is {digest!r}; it must be the 64-digit checksum of the included text. {_REBUILD}"
        )
    elif lone is None:
        actual = hashlib.sha256(body.encode("utf-8")).hexdigest()
        if actual != digest:
            problems.append(
                f"`text.included_sha256` is {digest} but the included text has checksum {actual}: "
                f"the text was changed after the pack was built. {_REBUILD}"
            )
    start, end = text.get("start"), text.get("end")
    if not _is_int(start) or start < 0:
        problems.append(f"`text.start` is {start!r}; it must be the edition offset of the included text. {_REBUILD}")
    elif not _is_int(end) or end - start != length:
        problems.append(
            f"`text.end` is {end!r}, but the included text starts at {start} and is {length} code units long, "
            f"so it must be {start + length}. {_REBUILD}"
        )
    for number, notice in enumerate(text.get("notices") if isinstance(text.get("notices"), list) else []):
        if not isinstance(notice, str):
            problems.append(f"`text.notices` item {number} is {notice!r}; every notice must be a string. {_REBUILD}")
    if missing:
        return None

    def rows(field: str, what: str, check_row) -> dict[int, dict]:
        found: dict[int, dict] = {}
        previous = None
        for row in text[field]:
            rid = row.get("id") if isinstance(row, dict) else None
            if not _is_int(rid) or rid < 0:
                problems.append(f"A row of `text.{field}` has no whole-number `id`. {_REBUILD}")
                continue
            if previous is not None and rid <= previous:
                problems.append(
                    f"`text.{field}` identifiers must increase in text order; {what} {rid} follows {previous}. {_REBUILD}"
                )
            previous = rid
            a, b = row.get("start"), row.get("end")
            if not _is_int(a) or not _is_int(b) or not 0 <= a <= b <= length:
                problems.append(
                    f"{what.capitalize()} {rid} runs from {a!r} to {b!r}, outside the included text (0 to {length}). "
                    f"{_REBUILD}"
                )
            check_row(rid, row)
            found[rid] = row
        return found

    def block_row(bid: int, row: dict) -> None:
        if row.get("kind") not in BLOCK_KINDS:
            problems.append(
                f"Block {bid}: `kind` is {row.get('kind')!r}; it must be one of {', '.join(BLOCK_KINDS)}. {_REBUILD}"
            )

    def chapter_row(cid: int, row: dict) -> None:
        if not isinstance(row.get("title"), str):
            problems.append(f"Chapter {cid} has no `title` string. {_REBUILD}")
        level = row.get("level")
        if not _is_int(level) or level < 1:
            problems.append(f"Chapter {cid}: `level` is {level!r}; it must be a whole number of at least 1. {_REBUILD}")

    def sentence_row(sid: int, row: dict) -> None:
        first, last = row.get("first_word"), row.get("last_word")
        if not _is_int(first) or not _is_int(last) or not 0 <= first <= last:
            problems.append(
                f"Sentence {sid}: `first_word` and `last_word` are {first!r} and {last!r}; they must be the "
                f"edition's word numbers, whole numbers from 0, the first not after the last. {_REBUILD}"
            )

    blocks = rows("blocks", "block", block_row)
    chapters = rows("chapters", "chapter", chapter_row)
    sentences = rows("sentences", "sentence", sentence_row)
    for bid, block in blocks.items():
        chapter = block.get("chapter")
        # _is_int: Python's dict lookup would find 0.0 or True among whole-number keys.
        if chapter is not None and (not _is_int(chapter) or chapter not in chapters):
            problems.append(f"Block {bid} belongs to chapter {chapter!r}, which is not included. {_REBUILD}")
    for sid, sentence in sentences.items():
        block = sentence.get("block")
        if not _is_int(block) or block not in blocks:
            problems.append(f"Sentence {sid} lies in block {block!r}, which is not included. {_REBUILD}")
        if count is not None and sid >= count:
            problems.append(
                f"Sentence {sid} is included, but `text.sentence_count` is {count}: the count must be the "
                f"edition's number of sentences. {_REBUILD}"
            )
    return set(sentences)


def _interval_problem(where: str, row, duration: int | None) -> tuple[str | None, int | None, int | None]:
    if not isinstance(row, dict):
        return f"{where} is not an object.", None, None
    start, end = row.get("start_ms"), row.get("end_ms")
    if not _is_int(start) or not _is_int(end):
        return f"{where} needs whole-number `start_ms` and `end_ms`, has {start!r} and {end!r}.", None, None
    if end < start:
        return f"{where} ends before it starts ({start} ms to {end} ms). Fix the timing and rebuild.", None, None
    if start < 0 or (duration is not None and end > duration):
        limit = f"0 to {duration} ms" if duration is not None else "from 0 ms"
        return (
            f"{where} ({start} ms to {end} ms) lies outside its audio file, which runs {limit}. "
            "Check that the timing was made from these audio files, then rebuild.",
            None,
            None,
        )
    return None, start, end


def _check_unread(unread, sentence_count: int | None, problems: list[str]) -> None:
    if not isinstance(unread, list):
        problems.append(f"`timing.unread` is {unread!r}; it must be a list of `[first, last]` sentence pairs. {_REBUILD}")
        return
    for number, pair in enumerate(unread):
        ok = (
            isinstance(pair, list) and len(pair) == 2 and _is_int(pair[0]) and _is_int(pair[1])
            and 0 <= pair[0] <= pair[1] and (sentence_count is None or pair[1] < sentence_count)
        )
        if not ok:
            problems.append(
                f"`timing.unread` entry {number} is {pair!r}; it must be a pair `[first, last]` of sentence "
                f"identifiers of the text, the first not after the last. {_REBUILD}"
            )


def _check_timing(timing, durations, sentence_count, included, problems: list[str]) -> None:
    if not isinstance(timing, dict):
        problems.append(f"The `timing` section is missing. {_REBUILD}")
        return
    if not isinstance(timing.get("method"), str):
        problems.append(f"`timing.method` is missing. {_REBUILD}")
    if not isinstance(timing.get("config"), dict):
        problems.append(f"`timing.config` must be an object: the settings the timing was made with. {_REBUILD}")
    _check_unread(timing.get("unread"), sentence_count, problems)
    files = timing.get("files")
    if not isinstance(files, list):
        problems.append(f"`timing.files` is missing. {_REBUILD}")
        return
    seen_files: set[str] = set()
    owner: dict[int, str] = {}
    first_of_file: list[tuple[str, int]] = []
    for index, entry in enumerate(files):
        if not isinstance(entry, dict) or not isinstance(entry.get("name"), str):
            problems.append(f"Timing file {index} has no `name`. {_REBUILD}")
            continue
        name = entry["name"]
        if name in seen_files:
            problems.append(f"The timing names audio file '{name}' twice. {_REBUILD}")
        seen_files.add(name)
        if name not in durations:
            problems.append(
                f"The timing names audio file '{name}', which the recording does not list. "
                "The timing belongs to another recording or the file list is wrong."
            )
        if entry.get("state") not in FILE_STATES:
            problems.append(
                f"Timing file '{name}': `state` is {entry.get('state')!r}; it must be one of "
                f"{', '.join(FILE_STATES)}. {_REBUILD}"
            )
        duration = durations.get(name)
        sentences = entry.get("sentences")
        skips = entry.get("skips")
        if not isinstance(sentences, list) or not isinstance(skips, list):
            problems.append(f"Timing file '{name}' needs `sentences` and `skips` lists. {_REBUILD}")
            continue
        placed: list[tuple[int, int, int]] = []
        previous = None
        for row in sentences:
            sid = row.get("id") if isinstance(row, dict) else None
            where = f"In '{name}', sentence {sid}"
            if not _is_int(sid):
                problems.append(f"In '{name}', a sentence has no whole-number `id`. {_REBUILD}")
                continue
            if sentence_count is not None and not 0 <= sid < sentence_count:
                problems.append(
                    f"{where} does not exist in the text, which has {sentence_count} sentences "
                    f"(0 to {sentence_count - 1}). The timing was made for another edition or importer version."
                )
            elif included is not None and sid not in included:
                problems.append(
                    f"{where} is not in the included text, which holds sentences {min(included, default=None)} "
                    f"to {max(included, default=None)}. {_REBUILD}"
                )
            if sid in owner:
                if owner[sid] == name:
                    problems.append(f"{where} appears twice in this file. Fix the timing and rebuild.")
                else:
                    problems.append(
                        f"{where} also appears in '{owner[sid]}': a sentence appears in two files. "
                        "Fix the timing and rebuild."
                    )
            else:
                owner[sid] = name
            problem, start, end = _interval_problem(where, row, duration)
            if problem:
                problems.append(problem)
                continue
            if previous is not None:
                prev_id, prev_start, prev_end = previous
                if start < prev_start:
                    problems.append(
                        f"{where} starts at {start} ms, before sentence {prev_id} at {prev_start} ms: sentences "
                        "are out of time order. Fix the timing and rebuild."
                    )
                elif start < prev_end:
                    problems.append(
                        f"{where} starts at {start} ms, before sentence {prev_id} ends at {prev_end} ms: "
                        "sentence times overlap. Fix the timing and rebuild."
                    )
            previous = (sid, start, end)
            placed.append((sid, start, end))
        if placed:
            first_of_file.append((name, min(row[0] for row in placed)))
        for number, row in enumerate(skips):
            where = f"In '{name}', skip {number}"
            if isinstance(row, dict) and row.get("kind") not in SKIP_KINDS:
                problems.append(
                    f"{where}: `kind` is {row.get('kind')!r}; it must be one of {', '.join(SKIP_KINDS)}. {_REBUILD}"
                )
            problem, start, end = _interval_problem(where, row, duration)
            if problem:
                problems.append(problem)
                continue
            for sid, s_start, s_end in placed:
                if start < s_end and s_start < end:
                    problems.append(
                        f"{where} ({start} ms to {end} ms) overlaps sentence {sid} ({s_start} ms to {s_end} ms): "
                        "a listener would miss book text. Do not confirm this skip, or fix the timing."
                    )
    # `timing.files` follows the recording's listening order, which is the order playback uses
    # (the app places each entry by its file's name).
    listening = {name: i for i, name in enumerate(durations)}
    timed = list(dict.fromkeys(
        entry["name"] for entry in files
        if isinstance(entry, dict) and isinstance(entry.get("name"), str) and entry["name"] in listening
    ))
    for earlier, later in zip(timed, timed[1:]):
        if listening[later] < listening[earlier]:
            problems.append(
                f"The timing lists audio file '{later}' after '{earlier}', but the recording plays '{later}' "
                f"first: `timing.files` must be in the recording's listening order. {_REBUILD}"
            )
            break
    # The text of the files, in listening order, must not go back.
    heard = sorted((item for item in first_of_file if item[0] in listening), key=lambda item: listening[item[0]])
    for (before, first_before), (after, first_after) in zip(heard, heard[1:]):
        if first_after < first_before:
            problems.append(
                f"The audio files are not in text order: '{after}' comes after '{before}' but its text "
                f"(from sentence {first_after}) comes before (from sentence {first_before}). Put the files in "
                "listening order as the recording lists them, or reject the recording."
            )


def _times_ok(row: dict) -> bool:
    start, end = row.get("start_ms"), row.get("end_ms")
    return _is_int(start) and _is_int(end) and 0 <= start <= end


def _check_review(review, allow_unreviewed: bool, problems: list[str]) -> None:
    if not isinstance(review, dict):
        problems.append(f"The `review` section is missing. {_REBUILD}")
        return
    reviewed = review.get("reviewed")
    if not isinstance(reviewed, bool):
        problems.append(f"`review.reviewed` is {reviewed!r}; it must be true or false. {_REBUILD}")
    # A pack built for inspection was not checked, so it may have no checklist, time or minutes.
    checked = reviewed is True
    checklist = review.get("checklist")
    if (checked or checklist is not None) and (not isinstance(checklist, str) or not checklist):
        problems.append("`review.checklist` must name the checklist version used.")
    reviewed_at = review.get("reviewed_at")
    if (checked or reviewed_at is not None) and not isinstance(reviewed_at, str):
        problems.append("`review.reviewed_at` must be the date and time of the check.")
    minutes = review.get("minutes")
    if (checked or minutes is not None) and (not _is_number(minutes) or minutes < 0):
        problems.append(f"`review.minutes` is {minutes!r}; it must be the minutes spent checking.")
    review_problems = review.get("problems")
    if not isinstance(review_problems, list) or not all(isinstance(p, str) for p in review_problems):
        problems.append(f"`review.problems` must be a list of sentences (empty when there is none). {_REBUILD}")
    verdict = review.get("verdict", ...)
    if verdict is not None and verdict not in VERDICTS:
        shown = "missing" if verdict is ... else repr(verdict)
        problems.append(f"`review.verdict` is {shown}; it must be \"accepted\", \"rejected\" or null. {_REBUILD}")
    record = review.get("record_sha256", ...)
    if record is not None and not _is_hex(_HEX64, record):
        shown = "missing" if record is ... else repr(record)
        problems.append(
            f"`review.record_sha256` is {shown}; it must be the 64-digit checksum of the review record, or null. "
            f"{_REBUILD}"
        )
    refused = review.get("refused_skips")
    if not isinstance(refused, list):
        problems.append(f"`review.refused_skips` must be a list of the skips the person refused. {_REBUILD}")
    else:
        for number, row in enumerate(refused):
            if not (isinstance(row, dict) and isinstance(row.get("file"), str) and _times_ok(row)
                    and row.get("kind") in SKIP_KINDS):
                problems.append(
                    f"`review.refused_skips` entry {number} must be `{{file, start_ms, end_ms, kind}}` with "
                    f"whole-number times. {_REBUILD}"
                )
    restored = review.get("restored")
    if not isinstance(restored, list):
        problems.append(f"`review.restored` must be a list of the sentences the check restored. {_REBUILD}")
    else:
        for number, row in enumerate(restored):
            if not (isinstance(row, dict) and isinstance(row.get("file"), str) and _is_int(row.get("id"))
                    and row["id"] >= 0 and _times_ok(row)):
                problems.append(
                    f"`review.restored` entry {number} must be `{{file, id, start_ms, end_ms}}` with whole numbers. "
                    f"{_REBUILD}"
                )
    if reviewed is not True and not allow_unreviewed:
        listed = review_problems if isinstance(review_problems, list) else []
        why = "; ".join(str(p) for p in listed) or "no reason recorded"
        problems.append(
            f"The pack is marked as not reviewed (built anyway for inspection: {why}). "
            "It may be previewed but not published or installed."
        )
