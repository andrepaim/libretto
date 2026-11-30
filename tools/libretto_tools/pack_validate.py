"""The prepared-edition validator, docs/formats.md section 5.

``validate_pack`` returns every problem it finds as a sentence a person can act on; an empty list
means the pack is valid. It never raises on bad input.
"""
from __future__ import annotations

import hashlib
import re

FORMAT = 1
_HEX40 = re.compile(r"^[0-9a-f]{40}$")
_HEX64 = re.compile(r"^[0-9a-f]{64}$")
_REBUILD = "Rebuild the pack with `pack build`; do not edit a pack by hand."


def _is_int(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_number(value) -> bool:
    return (isinstance(value, (int, float))) and not isinstance(value, bool)


def validate_pack(pack, *, allow_unreviewed: bool = False) -> list[str]:
    """Every reason to refuse ``pack`` (a parsed JSON value). Empty when it is valid.

    ``allow_unreviewed`` accepts a pack built anyway for inspection (``review.reviewed`` false),
    for the desktop preview. A phone must never pass it.
    """
    problems: list[str] = []
    if not isinstance(pack, dict):
        return ["The file is not a JSON object, so it is not a prepared edition."]
    if pack.get("format") != FORMAT:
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

    durations = _check_recording(pack.get("recording"), problems)
    sentence_count = _check_text(pack.get("text"), problems)
    _check_timing(pack.get("timing"), durations, sentence_count, problems)
    _check_review(pack.get("review"), allow_unreviewed, problems)
    return problems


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
        elif not isinstance(sha1, str) or not _HEX40.match(sha1):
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


def _check_text(text, problems: list[str]) -> int | None:
    if not isinstance(text, dict):
        problems.append(f"The `text` section is missing. {_REBUILD}")
        return None
    for field in ("source_url", "importer"):
        if not isinstance(text.get(field), str) or not text.get(field):
            problems.append(f"`text.{field}` is missing. {_REBUILD}")
    for field in ("source_sha256", "text_sha256"):
        value = text.get(field)
        if value is None:
            problems.append(f"`text.{field}` checksum is missing. {_REBUILD}")
        elif not isinstance(value, str) or not _HEX64.match(value):
            problems.append(
                f"`text.{field}` checksum {value!r} is malformed; it must be 64 lower-case hex digits. {_REBUILD}"
            )
    count = text.get("sentence_count")
    if not _is_int(count) or count < 0:
        problems.append(f"`text.sentence_count` is {count!r}; it must be a whole number. {_REBUILD}")
        count = None
    included = text.get("included")
    if not isinstance(included, bool):
        problems.append(f"`text.included` must be true or false. {_REBUILD}")
    elif included:
        body = text.get("text")
        for field in ("blocks", "chapters", "sentences", "notices"):
            if not isinstance(text.get(field), list):
                problems.append(f"The text is marked as included but `text.{field}` is missing. {_REBUILD}")
        if not isinstance(body, str):
            problems.append(f"The text is marked as included but `text.text` is missing. {_REBUILD}")
        elif isinstance(text.get("text_sha256"), str):
            actual = hashlib.sha256(body.encode("utf-8")).hexdigest()
            if actual != text["text_sha256"]:
                problems.append(
                    f"`text.text_sha256` is {text['text_sha256']} but the included text has checksum {actual}: "
                    f"the text was changed after the pack was built. {_REBUILD}"
                )
        sentences = text.get("sentences")
        if isinstance(sentences, list) and count is not None and len(sentences) != count:
            problems.append(
                f"`text.sentence_count` is {count} but the included text has {len(sentences)} sentences. {_REBUILD}"
            )
    return count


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


def _check_timing(timing, durations, sentence_count, problems: list[str]) -> None:
    if not isinstance(timing, dict):
        problems.append(f"The `timing` section is missing. {_REBUILD}")
        return
    if not isinstance(timing.get("method"), str):
        problems.append(f"`timing.method` is missing. {_REBUILD}")
    files = timing.get("files")
    if not isinstance(files, list):
        problems.append(f"`timing.files` is missing. {_REBUILD}")
        return
    seen_files: set[str] = set()
    owner: dict[int, str] = {}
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
        for number, row in enumerate(skips):
            where = f"In '{name}', skip {number}"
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


def _check_review(review, allow_unreviewed: bool, problems: list[str]) -> None:
    if not isinstance(review, dict):
        problems.append(f"The `review` section is missing. {_REBUILD}")
        return
    if not isinstance(review.get("checklist"), str) or not review.get("checklist"):
        problems.append("`review.checklist` must name the checklist version used.")
    if not isinstance(review.get("reviewed_at"), str):
        problems.append("`review.reviewed_at` must be the date and time of the check.")
    minutes = review.get("minutes")
    if not _is_number(minutes) or minutes < 0:
        problems.append(f"`review.minutes` is {minutes!r}; it must be the minutes spent checking.")
    reviewed = review.get("reviewed")
    if reviewed is not True and not allow_unreviewed:
        why = "; ".join(str(p) for p in review.get("problems") or []) or "no reason recorded"
        problems.append(
            f"The pack is marked as not reviewed (built anyway for inspection: {why}). "
            "It may be previewed but not published or installed."
        )
