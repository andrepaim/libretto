"""Score one work against its labels, and apply the Phase 0 rule to a batch.

    python -m libretto_tools.score <librivox_id> --timing <config> [--recognition <config>]
    python -m libretto_tools.score <librivox_id> --pack [<file>]  [--recognition <config>]
    python -m libretto_tools.score <librivox_id> --edition <edition.json>   (label-only measures)
    python -m libretto_tools.score decide <batch.json>

Without a labels file, ``--timing`` (or ``--pack``) with ``--recognition`` still measures the
transcript difference, taking the stretch of text each audio file covers from the timing.

The per-work command writes a JSON report (default ``recordings/<id>/score/<source>.json``) and
prints a short summary. ``decide`` reads a batch file listing the reports of the test works with
what the reports cannot know (accepted by the check, checking minutes, hours of audio) and prints
the outcome of the rule. The measures are in ``score_measures``, the rule in ``score_rule``.
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from . import paths
from .label_ids import LabelMapError, for_scoring, map_labels
from .pack import tool_version
from .score_measures import (
    Placement,
    coarse_placement,
    main_score,
    passage_wrong,
    repeat_agreement,
    sampled_placement,
    skip_overlaps,
    spans_from_labels,
    transcript_difference,
)
from .score_rule import Batch, Thresholds, WorkResult, decide

__all__ = ["ScoreError", "score_work", "summary", "decision_summary", "load_batch", "main"]


class ScoreError(Exception):
    pass


def score_work(
    edition: dict,
    labels: dict | None,
    placement: Placement | None = None,
    *,
    recognitions: dict[str, dict] | None = None,
    work: str | None = None,
    source: dict | None = None,
    thresholds: Thresholds | None = None,
) -> dict:
    """The JSON report for one work. Measures that need a placement are null without one, and
    measures that need labels are null without labels (``labels`` None): then only the transcript
    difference is measured, over the spans the placement gives."""
    t = thresholds or Thresholds()
    if labels is None:
        if placement is None or recognitions is None:
            raise ScoreError("Without labels only the transcript difference can be measured; it needs a "
                             "placement and recognitions.")
        return {
            "format": 1,
            "tool": {"name": "libretto_tools.score", "version": tool_version()},
            "work": work or "unnamed",
            "librivox_id": None,
            "text_sha256": edition.get("text_sha256"),
            "source": source or {"kind": placement.source},
            "labels": None,
            "main": None,
            "passage": None,
            "placement": None,
            "skips": None,
            "coarse": None,
            "transcript": transcript_difference(edition, recognitions, dict(placement.spans)),
            "repeats": None,
        }
    # Labels name sentences of the importer they were made with; carry them to this edition's
    # identifiers by their start offsets, and leave out those that start no sentence any more.
    try:
        mapped, remap = map_labels(labels, edition)
    except LabelMapError as error:
        raise ScoreError(str(error)) from None
    labels = for_scoring(mapped)
    report = {
        "format": 1,
        "tool": {"name": "libretto_tools.score", "version": tool_version()},
        "work": work or str(labels.get("librivox_id")),
        "librivox_id": labels.get("librivox_id"),
        "text_sha256": edition.get("text_sha256"),
        "source": source or {"kind": placement.source if placement else "labels only"},
        "labels": {"items": len(labels.get("items") or []), "importer": remap["from"],
                   "remapped": remap["remapped"], "unmapped": remap["unmapped"]},
        "main": None,
        "passage": None,
        "placement": None,
        "skips": None,
        "coarse": coarse_placement(edition, labels, needed=t.marked_per_work),
        "transcript": None,
        "repeats": repeat_agreement(labels, needed=t.repeat_agreement),
    }
    if placement is not None:
        report["main"] = main_score(labels, placement, needed=t.marked_per_work)
        report["passage"] = passage_wrong(labels, placement)
        report["placement"] = sampled_placement(labels, placement)
        report["skips"] = skip_overlaps(labels, placement)
    if recognitions is not None:
        spans = dict(placement.spans) if placement else {}
        spans.update(spans_from_labels(labels))
        report["transcript"] = transcript_difference(edition, recognitions, spans)
    return report


# --- plain-text summaries ------------------------------------------------------------------


def _seconds(ms) -> str:
    return f"{ms / 1000:.2f} s"


def summary(report: dict) -> str:
    """A short summary a person who has not read the code can follow."""
    lines = [f"Score for {report['work']} ({report['source'].get('kind')}"
             + (f" {report['source'].get('name')}" if report["source"].get("name") else "") + ")"]
    main = report.get("main")
    if main:
        share = f"{main['share'] * 100:.1f}%" if main["share"] is not None else "no score"
        lines.append(
            f"Main score: {main['hits']} of {main['marked']} sentences ({share}) start within "
            f"{main['within_ms'] / 1000:g} second of where the listener heard them."
        )
        if not main["valid"]:
            lines.append(
                f"  NOT A VALID MEASUREMENT: only {main['marked']} sentences were marked; {main['needed']} are needed."
            )
        far = [m for m in main["misses"] if m["error_ms"] is not None]
        lines.append(
            f"  Misses: {len(main['unplaced'])} not placed at all, {len(main['other_file'])} placed in the "
            f"wrong audio file, {len(far)} too early or too late"
            + (" (" + ", ".join(f"{m['error_ms'] / 1000:+.1f} s" for m in far) + ")" if far else "")
            + "."
        )
        if main["median_error_ms"] is not None:
            p95 = main["p95_abs_error_ms"]
            lines.append(
                f"  Median error {main['median_error_ms'] / 1000:+.2f} s (minus is early); "
                + (f"95% of sentences start within {_seconds(p95)} of the truth." if p95 is not None
                   else "more than 5% of sentences were not placed in their file.")
            )
    passage = report.get("passage")
    if passage:
        if passage["measured"]:
            lines.append(
                f"Five-minute passage: the screen is wrong for at most {passage['longest_wrong_ms'] / 1000:.1f} s "
                f"at a stretch ({passage['wrong_total_ms'] / 1000:.1f} s wrong in all)."
            )
        else:
            lines.append(f"Five-minute passage: not measured ({passage.get('reason')}).")
    placement = report.get("placement")
    if placement:
        wrong = [r for r in placement["items"] if not r["right"]]
        lines.append(
            f"Sampled placement: {placement['right']} of {placement['checked']} file boundaries and middle "
            "sentences fall on the right sentence (within one)"
            + ("; wrong: " + ", ".join(f"{r['kind']} of {r['file']} (labelled {r['sentence']}, timing {r['found']})" for r in wrong) if wrong else "")
            + "."
        )
    skips = report.get("skips")
    if skips:
        if skips["overlapping"]:
            lines.append(
                f"Skips: {len(skips['overlapping'])} skip(s) cut into labelled book text: "
                + ", ".join(f"{o['file']} {o['start_ms'] / 1000:.1f}-{o['end_ms'] / 1000:.1f} s over sentence {o['sentence']}" for o in skips["overlapping"])
                + "."
            )
        else:
            lines.append(f"Skips: none of the {skips['checked']} skip(s) cuts into a labelled sentence.")
    coarse = report.get("coarse")
    if coarse and coarse["estimated"]:
        lines.append(
            f"Coarse placement (for the AI companion, from file boundaries only): over {coarse['estimated']} "
            f"sentences the estimate is typically {abs(coarse['median_error_ms']) / 1000:.1f} s off, 95% within "
            f"{coarse['p95_abs_error_ms'] / 1000:.1f} s or {coarse['p95_abs_error_words']:g} words; at worst it runs "
            f"{max(coarse['max_ahead_words'], 0):g} words ahead of the listener."
        )
    transcript = report.get("transcript")
    if transcript:
        if transcript["wer"] is not None:
            lines.append(
                f"Transcript difference: {transcript['wer'] * 100:.1f}% of the book's words differ in the "
                f"recognised speech, over {len(transcript['files'])} file(s)."
            )
        if transcript["no_span"]:
            lines.append(f"  No known text span for: {', '.join(transcript['no_span'])}.")
    if report.get("labels", True) is None:
        lines.append("No labels: only the transcript difference was measured.")
        return "\n".join(lines)
    remap = report.get("labels") or {}
    if remap.get("remapped"):
        lines.append(
            f"The labels were made with importer {remap.get('importer')} and were carried to this edition's "
            "sentences by their start offsets"
            + (f"; {len(remap['unmapped'])} label(s) no longer start a sentence and are not scored: "
               + ", ".join(f"item {u['item']} ({u['kind']}, sentence {u['sentence']})" for u in remap["unmapped"])
               if remap.get("unmapped") else "")
            + "."
        )
    repeats = report["repeats"]
    if repeats["repeats"]:
        lines.append(
            f"Repeat agreement: {repeats['agree']} of {repeats['repeats']} repeated labels agree "
            f"({repeats['share'] * 100:.0f}%); " + ("enough." if repeats["ok"] else "NOT enough, the labels must be redone.")
        )
    else:
        lines.append("Repeat agreement: no labels have been repeated yet.")
    return "\n".join(lines)


def decision_summary(result: dict) -> str:
    words = {
        "go": "GO: prepared read-along is good enough and affordable.",
        "extend": "EXTEND: run the four reserve works once, then apply the rule again.",
        "stop": "STOP: matching the real text ends here; the product uses transcripts.",
        "not_decided": "NOT DECIDED: the measurement is not valid, so nothing is concluded.",
    }
    lines = [words[result["outcome"]], *("  " + r for r in result["reasons"])]
    pooled = result.get("pooled")
    if pooled and pooled["marked"]:
        lines.append(f"Accepted works: {pooled['hits']} of {pooled['marked']} sentences right ({pooled['share'] * 100:.1f}%).")
    every = result.get("pooled_all_works")
    if every and every["marked"]:
        lines.append(f"All works as produced: {every['hits']} of {every['marked']} ({every['share'] * 100:.1f}%).")
    if result.get("checking_minutes_per_hour") is not None:
        lines.append(f"Checking cost: {result['checking_minutes_per_hour']:.2f} minutes per accepted hour of audio.")
    phone = result.get("phone")
    if phone:
        lines.append(f"Phone route: {phone['outcome'].upper()}.")
        lines.extend("  " + r for r in phone["reasons"])
    elif result["outcome"] == "go":
        lines.append("Phone route: no phone-route results were given.")
    return "\n".join(lines)


# --- files ---------------------------------------------------------------------------------


def _read(path: Path, what: str):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except FileNotFoundError:
        raise ScoreError(f"The {what} file {path} does not exist.") from None
    except (json.JSONDecodeError, UnicodeDecodeError) as error:
        raise ScoreError(f"The {what} file {path} is not valid JSON: {error}.") from None


def _load_recognitions(folder: Path, names: list[str], config: str) -> tuple[dict[str, dict], list[str]]:
    found, missing = {}, []
    for name in names:
        path = folder / "recognition" / f"{Path(name).stem}.{config}.json"
        if path.exists():
            found[name] = _read(path, "recognition")
        else:
            missing.append(name)
    return found, missing


def _score_command(args) -> int:
    folder = paths.recording_dir(args.librivox_id)
    placement, source, gutenberg_id, expected_sha = None, {"kind": "labels only"}, None, None
    if args.timing or args.timing_file:
        path = Path(args.timing_file) if args.timing_file else folder / "timing" / f"{args.timing}.json"
        timing = _read(path, "timing")
        placement = Placement.from_timing(timing)
        gutenberg_id = (timing.get("edition") or {}).get("gutenberg_id")
        expected_sha = (timing.get("edition") or {}).get("text_sha256")
        source = {"kind": "timing", "name": args.timing or path.stem, "path": str(path), "method": timing.get("method")}
    elif args.pack is not None:
        path = Path(args.pack) if args.pack else folder / "pack" / f"{args.librivox_id}.edition-pack.json"
        pack = _read(path, "pack")
        placement = Placement.from_pack(pack)
        gutenberg_id = (pack.get("text") or {}).get("gutenberg_id")
        expected_sha = (pack.get("text") or {}).get("text_sha256")
        source = {
            "kind": "pack",
            "name": f"version {pack.get('version')}",
            "path": str(path),
            "method": (pack.get("timing") or {}).get("method"),
            "reviewed": (pack.get("review") or {}).get("reviewed"),
        }
    if args.edition:
        edition_path = Path(args.edition)
    elif gutenberg_id is not None:
        edition_path = paths.text_dir(gutenberg_id) / "edition.json"
    else:
        raise ScoreError("Cannot tell which edition to use; pass --edition <edition.json>.")
    edition = _read(edition_path, "edition")
    if expected_sha is not None and expected_sha != edition.get("text_sha256"):
        raise ScoreError(
            f"The {source['kind']} was made for text {expected_sha}, but {edition_path} has "
            f"{edition.get('text_sha256')}."
        )
    labels_path = Path(args.labels) if args.labels else paths.labels_dir() / f"{args.librivox_id}.json"
    if labels_path.exists() or args.labels:
        labels = _read(labels_path, "labels")
    elif not args.recognition:
        raise ScoreError(
            f"There is no labels file {labels_path}. Without labels only the transcript difference can be "
            "measured: give --recognition <config> with --timing or --pack."
        )
    elif placement is None:
        raise ScoreError(
            f"There is no labels file {labels_path}, so the stretch of text each audio file covers must come "
            "from a timing file or a pack: give --timing <config> or --pack."
        )
    else:
        labels = None

    recognitions = None
    if args.recognition:
        if placement is not None:
            names = placement.files
        else:
            recording = _read(folder / "recording.json", "recording")
            names = [f["name"] for f in recording.get("files") or []]
        recognitions, missing = _load_recognitions(folder, names, args.recognition)
        if missing:
            print(f"No recognition output with config {args.recognition} for: {', '.join(missing)}", file=sys.stderr)

    report = score_work(edition, labels, placement, recognitions=recognitions, work=args.work or args.librivox_id,
                        source=source)
    if report["librivox_id"] is None:
        report["librivox_id"] = int(args.librivox_id) if args.librivox_id.isdigit() else args.librivox_id
    out = Path(args.out) if args.out else folder / "score" / f"{source['kind'].replace(' ', '-')}-{source.get('name', 'labels').replace(' ', '-')}.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(report, indent=1) + "\n", encoding="utf-8")
    print(summary(report))
    print(f"\nFull report: {out}")
    return 0


def load_batch(value: dict, base: Path) -> tuple[Batch, Thresholds]:
    """A ``Batch`` from a batch file. Each work is either the fields of ``WorkResult``, or
    ``{"report": <path to a score report>, "accepted", "checking_minutes", "audio_hours"}``."""

    def works(rows):
        if rows is None:
            return None
        result = []
        for row in rows:
            extra = {k: v for k, v in row.items() if k != "report"}
            if "report" in row:
                report_path = Path(row["report"])
                report = _read(report_path if report_path.is_absolute() else base / report_path, "score report")
                result.append(WorkResult.from_report(report, **extra))
            else:
                result.append(WorkResult.from_dict(extra))
        return result

    batch = Batch(
        test=works(value.get("test") or []),
        reserve=works(value.get("reserve")),
        controls=value.get("controls") or {},
        phone=works(value.get("phone")),
        phone_controls=value.get("phone_controls"),
        tools_ran_as_fixed=value.get("tools_ran_as_fixed", True),
        attempt=value.get("attempt", 1),
    )
    return batch, Thresholds(**(value.get("thresholds") or {}))


def _decide_command(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.score decide")
    parser.add_argument("batch", help="batch file: the test works' reports and what the check found")
    parser.add_argument("--out", help="write the decision as JSON here")
    args = parser.parse_args(argv)
    path = Path(args.batch)
    batch, thresholds = load_batch(_read(path, "batch"), path.parent)
    result = decide(batch, thresholds)
    if args.out:
        Path(args.out).write_text(json.dumps(result, indent=1) + "\n", encoding="utf-8")
    print(decision_summary(result))
    return 0


def main(argv: list[str] | None = None) -> int:
    argv = list(sys.argv[1:] if argv is None else argv)
    try:
        if argv and argv[0] == "decide":
            return _decide_command(argv[1:])
        parser = argparse.ArgumentParser(prog="python -m libretto_tools.score", description=__doc__.split("\n\n")[0])
        parser.add_argument("librivox_id")
        source = parser.add_mutually_exclusive_group()
        source.add_argument("--timing", help="timing config name: recordings/<id>/timing/<config>.json")
        source.add_argument("--timing-file", help="path of a timing file")
        source.add_argument("--pack", nargs="?", const="", help="score a prepared edition (default path if none given)")
        parser.add_argument("--labels", help="labels file (default: labels/<id>.json)")
        parser.add_argument("--edition", help="edition.json (default: from the timing or pack)")
        parser.add_argument("--recognition", help="recognition config, to measure the transcript difference")
        parser.add_argument("--work", help="name of the work in the report (default: the LibriVox id)")
        parser.add_argument("--out", help="report path (default: recordings/<id>/score/<source>.json)")
        return _score_command(parser.parse_args(argv))
    except ScoreError as error:
        print(f"Cannot score: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
