"""Build and validate prepared editions, docs/formats.md section 5.

    python -m libretto_tools.pack build <librivox_id> --timing <config> --reviewed --checklist <version> \
        --minutes <minutes> [--confirm-skip <file>:<index> | <file>:<start_ms>-<end_ms>]...
    python -m libretto_tools.pack build <librivox_id> --timing <config> --force   (for inspection)
    python -m libretto_tools.pack validate <file> [--allow-unreviewed]

A pack is built only from a timing file whose recording the matcher accepted and in which every audio
file that contains book text is matched, and only when the person who did the checklist says so with
``--reviewed``, naming the checklist version and the minutes spent. ``--force`` builds one anyway for
inspection; it is then marked as not reviewed and the validator refuses it unless asked to accept one.

The pack carries only the part of the text the recording covers: the smallest run of whole top-level
chapters that holds every placed sentence (docs/formats.md section 5).
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import sys
from pathlib import Path

from . import paths
from .pack_validate import FORMAT, validate_pack
from .text16 import length16, slice16

__all__ = ["PackError", "build_pack", "included_text", "validate_pack", "timing_acceptance", "main"]

TOOL_NAME = "libretto_tools.pack"


def tool_version() -> str:
    try:
        from importlib.metadata import version

        return version("libretto-tools")
    except Exception:  # not installed, for example when run from a source tree
        return "0.1.0"


class PackError(Exception):
    """The pack was refused. ``problems`` holds every reason, each a sentence a person can act on."""

    def __init__(self, problems: list[str]):
        self.problems = list(problems)
        super().__init__("\n".join(self.problems))


def timing_acceptance(timing: dict) -> tuple[bool, list[str]]:
    """Whether the matcher accepted the recording, and its reasons when it did not.

    formats.md section 4 does not fix the shape of ``accepted``; both a boolean (with ``reasons``
    beside it) and an object ``{"accepted": bool, "reasons": [...]}`` are read.
    """
    value = timing.get("accepted")
    reasons = timing.get("reasons") or []
    if isinstance(value, dict):
        reasons = value.get("reasons") or reasons
        value = value.get("accepted", value.get("value"))
    return value is True, [str(r) for r in reasons]


def _strong_etag(etag):
    if isinstance(etag, str) and etag and not etag.startswith("W/"):
        return etag
    return None


def _top_level(chapters: list[dict]) -> list[int]:
    """For each chapter, the top-level chapter it belongs to: the one of lowest level whose range
    holds it (itself when no other does)."""
    tops = []
    for index, chapter in enumerate(chapters):
        best = index
        for other, outer in enumerate(chapters):
            if (
                outer["start"] <= chapter["start"]
                and chapter["end"] <= outer["end"]
                and outer["level"] < chapters[best]["level"]
            ):
                best = other
        tops.append(best)
    return tops


def included_text(edition: dict, placed) -> dict:
    """The part of ``edition`` a pack carries for the placed sentence identifiers ``placed``.

    The text is cut into parts: each top-level chapter with everything inside it, and each stretch of
    blocks outside every chapter (front matter, say). The pack carries the smallest run of whole parts
    that holds every placed sentence; with no chapters, or nothing placed, that is the whole text.
    Identifiers stay the edition's; offsets count UTF-16 code units from the start of the included
    text, which lies at ``start`` in the edition's text.
    """
    text = edition.get("text") or ""
    blocks = edition.get("blocks") or []
    chapters = edition.get("chapters") or []
    sentences = edition.get("sentences") or []
    tops = _top_level(chapters)

    part_of_block, part, previous = [], -1, object()
    for block in blocks:
        key = ("chapter", tops[block["chapter"]]) if block.get("chapter") is not None else ("outside",)
        if key != previous:
            part += 1
            previous = key
        part_of_block.append(part)

    parts = sorted({part_of_block[sentences[sid]["block"]] for sid in placed if 0 <= sid < len(sentences)})
    if parts and blocks:
        first_block = part_of_block.index(parts[0])
        last_block = len(part_of_block) - 1 - part_of_block[::-1].index(parts[-1])
    else:
        first_block, last_block = 0, len(blocks) - 1
    start = blocks[first_block]["start"] if first_block > 0 else 0
    end = blocks[last_block]["end"] if 0 <= last_block < len(blocks) - 1 else length16(text)
    body = slice16(text, start, end)

    def shifted(row: dict, index: int) -> dict:
        return {"id": index, **row, "start": row["start"] - start, "end": row["end"] - start}

    return {
        "start": start,
        "end": end,
        "included_sha256": hashlib.sha256(body.encode("utf-8")).hexdigest(),
        "text": body,
        "blocks": [shifted(b, i) for i, b in enumerate(blocks) if first_block <= i <= last_block],
        "chapters": [shifted(c, i) for i, c in enumerate(chapters) if start <= c["start"] and c["end"] <= end],
        "sentences": [shifted(s, i) for i, s in enumerate(sentences) if first_block <= s["block"] <= last_block],
        "notices": edition.get("notices"),
    }


def build_pack(
    edition: dict,
    recording: dict,
    timing: dict,
    *,
    reviewed: bool = False,
    checklist: str | None = None,
    minutes: float | None = None,
    confirmed_skips=(),
    reviewed_at: str | None = None,
    version: int = 1,
    include_text: bool = True,
    force: bool = False,
) -> dict:
    """The prepared edition for ``timing``, or ``PackError``.

    ``reviewed`` is the word of the person who did the checklist; it needs ``checklist`` (the
    checklist version) and ``minutes`` (the time spent checking). Without it a pack is built only
    with ``force``, for inspection, and is marked not reviewed. ``confirmed_skips`` are ``(file name, start_ms, end_ms)`` of proposed skips a person listened to
    and confirmed; only those go into the pack. ``force`` builds despite a refused recording or an
    unmatched file and marks the pack as not reviewed. Inputs that belong to another edition or other
    audio are refused even with ``force``, and so is a pack the validator would refuse.
    """
    fatal: list[str] = []
    review_problems: list[str] = []
    if reviewed:
        if not checklist:
            fatal.append("A reviewed pack must name the version of the checklist used (--checklist).")
        if minutes is None:
            fatal.append("A reviewed pack must give the minutes spent checking (--minutes).")
    else:
        review_problems.append(
            "No person has said this recording was checked: after doing the checklist, build with "
            "--reviewed, --checklist <version> and --minutes <minutes>."
        )

    expected = timing.get("edition") or {}
    if expected.get("text_sha256") != edition.get("text_sha256"):
        fatal.append(
            "The timing was made for a different edition: its text checksum is "
            f"{expected.get('text_sha256')}, the edition's is {edition.get('text_sha256')}. "
            "Re-run the matcher on this edition."
        )
    if expected.get("importer") != edition.get("importer"):
        fatal.append(
            f"The timing was made with importer {expected.get('importer')}, the edition with "
            f"{edition.get('importer')}. Re-run the matcher on this edition."
        )
    if str((timing.get("recording") or {}).get("librivox_id")) != str(recording.get("librivox_id")):
        fatal.append(
            f"The timing is for recording {(timing.get('recording') or {}).get('librivox_id')}, "
            f"not {recording.get('librivox_id')}."
        )

    by_name = {row.get("name"): row for row in recording.get("files") or []}
    for entry in timing.get("files") or []:
        name = entry.get("name")
        row = by_name.get(name)
        if row is None:
            fatal.append(f"The timing names audio file '{name}', which recording.json does not list.")
        elif entry.get("sha1") != row.get("sha1"):
            fatal.append(
                f"Audio file '{name}': the timing was made from bytes with checksum {entry.get('sha1')}, "
                f"but recording.json has {row.get('sha1')}. Fetch the audio again and re-run recognition "
                "and matching."
            )

    accepted, reasons = timing_acceptance(timing)
    if not accepted:
        detail = "; ".join(reasons) if reasons else "no reason given"
        review_problems.append(f"The matcher did not accept this recording ({detail}).")
    for entry in timing.get("files") or []:
        state = entry.get("state")
        if state not in ("matched", "no_book_text"):
            review_problems.append(
                f"Audio file '{entry.get('name')}' contains book text but is {state}, not matched."
            )

    proposed = {
        (entry.get("name"), s.get("start_ms"), s.get("end_ms")): s
        for entry in timing.get("files") or []
        for s in entry.get("proposed_skips") or []
    }
    confirmed: dict[str, list[dict]] = {}
    for name, start, end in confirmed_skips:
        skip = proposed.get((name, start, end))
        if skip is None:
            offered = [f"{n}:{s}-{e}" for n, s, e in proposed if n == name] or ["none"]
            fatal.append(
                f"'{name}' {start}-{end} ms is not a proposed skip of this timing; proposed in that file: "
                f"{', '.join(offered)}."
            )
            continue
        confirmed.setdefault(name, []).append({"start_ms": start, "end_ms": end, "kind": skip.get("kind")})

    if fatal:
        raise PackError(fatal)
    if review_problems and not force:
        raise PackError(
            review_problems
            + ["The recording is not ready for read-along. Use --force only to build a pack for inspection."]
        )

    text = {
        "source_url": (edition.get("source") or {}).get("url"),
        "source_sha256": (edition.get("source") or {}).get("sha256"),
        "importer": edition.get("importer"),
        "text_sha256": edition.get("text_sha256"),
        "gutenberg_id": expected.get("gutenberg_id"),
        "sentence_count": len(edition.get("sentences") or []),
        "included": bool(include_text),
    }
    if include_text:
        placed = [s["id"] for entry in timing.get("files") or [] for s in entry.get("sentences") or []]
        text.update(included_text(edition, placed))

    files = []
    for entry in timing.get("files") or []:
        name = entry.get("name")
        files.append(
            {
                "name": name,
                "state": entry.get("state"),
                "sentences": [
                    {"id": s["id"], "start_ms": s["start_ms"], "end_ms": s["end_ms"]}
                    for s in entry.get("sentences") or []
                ],
                "skips": sorted(confirmed.get(name, []), key=lambda s: s["start_ms"]),
            }
        )

    result = {
        "format": FORMAT,
        "version": version,
        "tool": {"name": TOOL_NAME, "version": tool_version()},
        "recording": {
            "librivox_id": recording.get("librivox_id"),
            "ia_identifier": recording.get("ia_identifier"),
            "files": [
                {
                    "name": row.get("name"),
                    "size": row.get("size"),
                    "sha1": row.get("sha1"),
                    "duration_ms": row.get("duration_ms"),
                    "etag": _strong_etag(row.get("etag")),
                }
                for row in recording.get("files") or []
            ],
        },
        "text": text,
        "timing": {
            "method": timing.get("method"),
            "config": timing.get("config"),
            "files": files,
            "unread": timing.get("unread") or [],
        },
        "review": {
            "reviewed": reviewed and not review_problems,
            "checklist": checklist or None,
            "reviewed_at": (
                reviewed_at or dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat()
                if reviewed
                else reviewed_at
            ),
            "minutes": minutes,
            "problems": review_problems,
        },
    }
    problems = validate_pack(result, allow_unreviewed=True)
    if problems:
        raise PackError(problems + ["The pack was not written."])
    return result


# --- command line --------------------------------------------------------------------------


def _read_json(path: Path, what: str):
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        raise PackError([f"The {what} file {path} does not exist."]) from None
    except (json.JSONDecodeError, UnicodeDecodeError) as error:
        raise PackError([f"The {what} file {path} is not valid JSON: {error}."]) from None


def _parse_skip(value: str, timing: dict) -> tuple[str, int, int]:
    name, sep, where = value.rpartition(":")
    if not sep or not name:
        raise PackError([f"--confirm-skip {value!r}: write <file>:<index> or <file>:<start_ms>-<end_ms>."])
    entry = next((f for f in timing.get("files") or [] if f.get("name") == name), None)
    if entry is None:
        raise PackError([f"--confirm-skip {value!r}: the timing has no audio file '{name}'."])
    skips = entry.get("proposed_skips") or []
    try:
        if "-" in where:
            start, end = (int(part) for part in where.split("-", 1))
            return name, start, end
        index = int(where)
    except ValueError:
        raise PackError([f"--confirm-skip {value!r}: write <file>:<index> or <file>:<start_ms>-<end_ms>."]) from None
    if not 0 <= index < len(skips):
        raise PackError([f"--confirm-skip {value!r}: '{name}' has {len(skips)} proposed skips (index from 0)."])
    return name, skips[index]["start_ms"], skips[index]["end_ms"]


def _build(args) -> int:
    folder = paths.recording_dir(args.librivox_id)
    timing = _read_json(Path(args.timing_file) if args.timing_file else folder / "timing" / f"{args.timing}.json", "timing")
    recording = _read_json(folder / "recording.json", "recording")
    if args.edition:
        edition_path = Path(args.edition)
    else:
        gutenberg_id = (timing.get("edition") or {}).get("gutenberg_id")
        if gutenberg_id is None:
            raise PackError(["The timing does not name its Gutenberg id; pass --edition <edition.json>."])
        edition_path = paths.text_dir(gutenberg_id) / "edition.json"
    edition = _read_json(edition_path, "edition")
    skips = [_parse_skip(value, timing) for value in args.confirm_skip]
    result = build_pack(
        edition,
        recording,
        timing,
        reviewed=args.reviewed,
        checklist=args.checklist,
        minutes=args.minutes,
        confirmed_skips=skips,
        reviewed_at=args.reviewed_at,
        version=args.version,
        include_text=not args.no_text,
        force=args.force,
    )
    out = Path(args.out) if args.out else folder / "pack" / f"{args.librivox_id}.edition-pack.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    # Compact: this is what a phone downloads. `python -m json.tool` shows it laid out.
    out.write_text(json.dumps(result, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
    if result["review"]["reviewed"]:
        print(f"Wrote {out}")
    else:
        print(f"Wrote {out}, marked NOT REVIEWED (for inspection only):")
        for problem in result["review"]["problems"]:
            print(f"  - {problem}")
    return 0


def _validate(args) -> int:
    path = Path(args.file)
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        print(f"{path}: no such file.")
        return 1
    except (json.JSONDecodeError, UnicodeDecodeError) as error:
        print(f"{path}: not valid JSON ({error}). The file is damaged or not a prepared edition.")
        return 1
    problems = validate_pack(value, allow_unreviewed=args.allow_unreviewed)
    if problems:
        print(f"{path}: refused, {len(problems)} problem(s):")
        for problem in problems:
            print(f"  - {problem}")
        return 1
    print(f"{path}: valid.")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.pack", description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)

    build = commands.add_parser("build", help="build a prepared edition from a checked timing file")
    build.add_argument("librivox_id")
    source = build.add_mutually_exclusive_group(required=True)
    source.add_argument("--timing", help="timing config name: recordings/<id>/timing/<config>.json")
    source.add_argument("--timing-file", help="path of a timing file, instead of --timing")
    build.add_argument(
        "--reviewed",
        action="store_true",
        help="a person did the checklist and accepts this recording; needs --checklist and --minutes",
    )
    build.add_argument("--checklist", help="version of the checking checklist used")
    build.add_argument("--minutes", type=float, help="human minutes spent checking")
    build.add_argument(
        "--confirm-skip",
        action="append",
        default=[],
        metavar="FILE:INDEX|FILE:START-END",
        help="a proposed skip confirmed by listening; repeat for each. Unconfirmed skips are left out",
    )
    build.add_argument("--reviewed-at", help="ISO 8601 time of the check (default: now)")
    build.add_argument("--version", type=int, default=1, help="pack version (default 1)")
    build.add_argument("--edition", help="edition.json (default: from the timing's gutenberg_id)")
    build.add_argument("--out", help="output path (default: recordings/<id>/pack/<id>.edition-pack.json)")
    build.add_argument("--no-text", action="store_true", help="leave the book text out of the pack")
    build.add_argument(
        "--force", action="store_true", help="build anyway for inspection; the pack is marked not reviewed"
    )

    check = commands.add_parser("validate", help="check a prepared edition; exits 1 if it is refused")
    check.add_argument("file")
    check.add_argument("--allow-unreviewed", action="store_true", help="accept a pack built for inspection")

    args = parser.parse_args(argv)
    if args.command == "validate":
        return _validate(args)
    try:
        return _build(args)
    except PackError as error:
        print("Refused:", file=sys.stderr)
        for problem in error.problems:
            print(f"  - {problem}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
