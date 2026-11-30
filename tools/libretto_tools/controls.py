"""The three controls of proposal section 11, run on one recording without touching its real files.

    python -m libretto_tools.controls <librivox_id> --recognition <config> --method A|B|C [--first-pass A|B] \\
        [--other-text <gutenberg_id>]... [--chapter <index>] [--within-file] [--order 3,2,1,0] \\
        [--only chapter|order|text]...

Each control builds its altered input, runs the matcher on it and says whether the result is the one
the proposal requires. Method C runs with the pinned acoustic model, its output kept in
``cache/emissions/`` so that the runs after the first do not compute it again:

- **chapter removed**: one inner chapter of the stretch the recording reads (by default the middle
  one of the deepest chapters lying wholly inside it, leaving out the first and the last) is cut from
  a copy of ``source.txt``, the copy is imported, and the recording is matched against it. Required:
  the tools report that chapter's audio as having no text, pair nothing across the gap, and the
  recording is not accepted. ``--within-file`` chooses among the chapters that one audio file reads
  with text of other chapters on both sides, so the gap lies inside the file's stretch of text.
- **wrong order**: the recording's audio files are listed in another order (reversed by default) in
  a copy of ``recording.json``, under a separate data directory whose recognition files are links to
  the real ones. Required: each file is still paired with its own part of the text, and the validator
  reports the order before anything is published.
- **different text**: the recording is matched against another Project Gutenberg text, fetched and
  imported as usual into ``texts/<id>/`` (``--other-text``, repeatable). Required: no prepared edition
  is accepted.

The real recording is first matched as it stands, as the reference. Everything is written under
``controls/<librivox_id>/<recognition>-<method>/`` in the data directory, ending with ``report.json``;
nothing under ``recordings/`` or the recording's own ``texts/`` is changed. The command exits 0 when
every control run gave its required result, 1 when one did not, 2 when a control could not be run.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
from contextlib import contextmanager
from pathlib import Path
from typing import Callable

from . import fetch, match, paths, prepare
from .pack import PackError, build_pack
from .text16 import slice16

GAP_MARGIN_MS = 1_500      # a sentence may start this close to either edge of the removed chapter's audio
GAP_COVERED_SHARE = 0.9    # share of the removed chapter's audio that must be reported as having no text
OWN_TEXT_SHARE = 0.95      # overlap with the reference span each reordered file must keep


class ControlError(Exception):
    pass


def _read(path: Path) -> dict:
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except FileNotFoundError:
        raise ControlError(f"missing file: {path}") from None


def _write(path: Path, value) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    return path


@contextmanager
def _data_dir(path: Path):
    old = os.environ.get("LIBRETTO_DATA")
    os.environ["LIBRETTO_DATA"] = str(path)
    try:
        yield
    finally:
        if old is None:
            os.environ.pop("LIBRETTO_DATA", None)
        else:
            os.environ["LIBRETTO_DATA"] = old


def _check(name: str, ok: bool, detail: str, value=None) -> dict:
    return {"name": name, "ok": bool(ok), "detail": detail, "value": value}


def _overlap(a0: int, a1: int, b0: int, b1: int) -> int:
    return max(0, min(a1, b1) - max(a0, b0))


def _states(timing: dict) -> str:
    return ", ".join(f"{f['name']}: {f['state']}" for f in timing.get("files") or [])


def _pack_refusal(edition: dict, recording: dict, timing: dict, **options) -> list[str] | None:
    """The problems ``pack build`` gives, or None when it would build the pack."""
    try:
        build_pack(edition, recording, timing, **options)
    except PackError as error:
        return error.problems
    return None


# --- the chapter to remove ---------------------------------------------------------------------


def _placed(timing: dict) -> list[int]:
    return sorted(s["id"] for f in timing.get("files") or [] for s in f.get("sentences") or [])


def _within_one_file(edition: dict, reference: dict, index: int) -> str | None:
    """The audio file that reads all of chapter ``index`` and places sentences both before and after
    it, or None."""
    c = edition["chapters"][index]
    sentences = edition["sentences"]
    for f in reference.get("files") or []:
        ids = [s["id"] for s in f.get("sentences") or []]
        inside = [i for i in ids if c["start"] <= sentences[i]["start"] < c["end"]]
        if not inside:
            continue
        everywhere = [i for g in reference["files"] for i in (s["id"] for s in g["sentences"])
                      if c["start"] <= sentences[i]["start"] < c["end"]]
        before = any(sentences[i]["end"] <= c["start"] for i in ids)
        after = any(sentences[i]["start"] >= c["end"] for i in ids)
        return f["name"] if len(inside) == len(everywhere) and before and after else None
    return None


def inner_chapter(edition: dict, reference: dict, within_file: bool = False) -> int:
    """The chapter the "chapter removed" control takes out: among the chapters lying wholly inside the
    stretch of text the reference timing places, holding neither its first nor its last sentence,
    those of the deepest level; leaving out the first and the last of them when there are three or
    more; the middle one of the rest (the earlier of two). With ``within_file``, only chapters one
    audio file reads whole, with sentences of its own before and after them, are candidates."""
    placed = _placed(reference)
    if not placed:
        raise ControlError("the reference timing places no sentence, so no chapter can be chosen")
    sentences = edition["sentences"]
    lo, hi = sentences[placed[0]], sentences[placed[-1]]
    candidates = [
        i for i, c in enumerate(edition["chapters"])
        if lo["start"] <= c["start"] and c["end"] <= hi["end"]
        and not c["start"] <= lo["start"] < c["end"] and not c["start"] <= hi["start"] < c["end"]
    ]
    if within_file:
        candidates = [i for i in candidates if _within_one_file(edition, reference, i)]
    if not candidates:
        what = "inside one audio file's text" if within_file else "wholly inside the text the recording reads"
        raise ControlError(f"no chapter lies {what}; give --chapter")
    deepest = max(edition["chapters"][i]["level"] for i in candidates)
    candidates = sorted((i for i in candidates if edition["chapters"][i]["level"] == deepest),
                        key=lambda i: edition["chapters"][i]["start"])
    if len(candidates) >= 3:
        candidates = candidates[1:-1]
    return candidates[(len(candidates) - 1) // 2]


def _anchor(source: str, edition: dict, at: int, what: str) -> int:
    """Where the edition text starting at offset ``at`` begins in ``source``: the start of its line."""
    words = re.findall(r"\w+", slice16(edition["text"], at, at + 600))[:25]
    if not words:
        raise ControlError(f"{what} has no words to look for")
    pattern = re.compile(r"(?<!\w)" + r"[\W_]+".join(re.escape(w) for w in words))
    found = [m.start() for m in pattern.finditer(source)]
    if len(found) != 1:
        raise ControlError(f"cannot find {what} in the source exactly once (found {len(found)} times)")
    return source.rfind("\n", 0, found[0]) + 1


def cut_chapter(source: str, edition: dict, index: int) -> tuple[str, dict]:
    """``source`` without chapter ``index`` of ``edition``: from the line of its heading to the line
    where the next chapter (or the Project Gutenberg end marker) begins."""
    chapters = edition["chapters"]
    chapter = chapters[index]
    start = _anchor(source, edition, chapter["start"], f"chapter {index} ({chapter['title']!r})")
    following = sorted((c for c in chapters if c["start"] >= chapter["end"]), key=lambda c: c["start"])
    if following:
        end = _anchor(source, edition, following[0]["start"], f"the chapter after {chapter['title']!r}")
    else:
        marker = re.search(r"^\*\*\* ?END OF (THE|THIS) PROJECT GUTENBERG", source, re.M | re.I)
        end = marker.start() if marker else len(source)
    if end <= start:
        raise ControlError(f"chapter {index} ({chapter['title']!r}) is not followed by the next one in the source")
    first_line = source.count("\n", 0, start) + 1
    last_line = source.count("\n", 0, end)
    return source[:start] + source[end:], {
        "chapter": index,
        "title": chapter["title"],
        "level": chapter["level"],
        "source_lines": [first_line, last_line],
        "removed_chars": end - start,
    }


def chapter_edition(gutenberg_id: int, edition: dict, chapter_index: int, out_dir: Path) -> tuple[Path, dict]:
    """Cut the chapter from a copy of the real ``source.txt`` and import the copy into ``out_dir``.
    The import is skipped when ``out_dir`` already holds an edition of this very copy."""
    folder = paths.text_dir(gutenberg_id)
    meta = _read(folder / "source.json")
    source = (folder / "source.txt").read_bytes().decode("utf-8")
    cut, info = cut_chapter(source, edition, chapter_index)
    copy = out_dir / "source.txt"
    copy.parent.mkdir(parents=True, exist_ok=True)
    body = cut.encode("utf-8")
    copy.write_bytes(body)
    out = out_dir / "edition.json"
    current = out.exists() and _read(out).get("source", {}).get("sha256") == hashlib.sha256(body).hexdigest() \
        and _read(out).get("importer") == prepare.importer_version()
    if not current:
        url = f"{meta.get('url')}#libretto-control-without-chapter-{chapter_index}"
        try:
            prepare.run_importer(copy, url, out)
        except prepare.PrepareError as error:
            raise ControlError(str(error)) from None
    return out, info


def text_edition(gutenberg_id: int) -> Path:
    """The edition of another Gutenberg text, fetched and imported as ``prepare`` does."""
    try:
        if prepare.text_state(gutenberg_id) is not None:
            fetch.fetch_text(gutenberg_id)
        folder = paths.text_dir(gutenberg_id)
        if prepare.edition_state(gutenberg_id) is not None:
            meta = _read(folder / "source.json")
            prepare.run_importer(folder / "source.txt", meta["url"], folder / "edition.json")
    except (fetch.FetchError, prepare.PrepareError, OSError) as error:
        raise ControlError(f"Gutenberg {gutenberg_id}: {error}") from None
    return folder / "edition.json"


# --- the controls ------------------------------------------------------------------------------


class Controls:
    """The controls for one recording, one recognition config and one method."""

    def __init__(self, librivox_id, recognition: str, method: str, *, gutenberg_id: int | None = None,
                 out_dir: Path | None = None, first: str | None = None, source=None):
        self.librivox_id = str(librivox_id)
        self.recognition = recognition
        self.method = method
        self.first = first
        self.source = source
        self.cache = None
        if method == "C" and source is None:
            from . import forced

            self.cache = forced.default_cache_dir()
        self.rec_dir = paths.recording_dir(self.librivox_id)
        self.recording = _read(self.rec_dir / "recording.json")
        if gutenberg_id is None:
            gutenberg_id = match._gutenberg_id(self.recording.get("url_text_source"))
            if gutenberg_id is None:
                raise ControlError("the recording links no Project Gutenberg text; give --gutenberg-id")
        self.gutenberg_id = int(gutenberg_id)
        self.edition_path = paths.text_dir(self.gutenberg_id) / "edition.json"
        self.edition = _read(self.edition_path)
        name = f"{recognition}-{method}" + (f"-from-{first}" if first else "")
        self.out_dir = Path(out_dir) if out_dir else paths.data_dir() / "controls" / self.librivox_id / name
        self._reference = None

    def _match(self, out: Path, edition_path: Path, gutenberg_id: int, data_dir: Path | None = None) -> dict:
        options = {}
        if self.method == "C":
            if self.source is None:
                # made once, here, so the model and the audio come from the real data directory
                # also when a control runs the matcher under another one
                from . import forced

                if not forced.dependencies_available():
                    raise ControlError("method C needs the optional dependencies: uv pip install -e '.[align]'")
                try:
                    self.source = forced.AudioSource(self.rec_dir / "audio", forced.Emitter(), cache_dir=self.cache)
                except forced.ForcedError as error:
                    raise ControlError(str(error)) from None
            options = {"first": self.first, "source": self.source}
        try:
            if data_dir is None:
                path = match.run(self.librivox_id, self.method, self.recognition, edition_path, gutenberg_id, out,
                                 **options)
            else:
                with _data_dir(data_dir):
                    path = match.run(self.librivox_id, self.method, self.recognition, edition_path,
                                     gutenberg_id, out, **options)
        except match.MatchError as error:
            raise ControlError(f"the matcher failed: {error}") from None
        return _read(path)

    def reference(self) -> dict:
        """The recording matched as it stands, written in the controls folder."""
        if self._reference is None:
            self._reference = self._match(self.out_dir / "reference.json", self.edition_path, self.gutenberg_id)
        return self._reference

    # chapter removed

    def chapter_removed(self, chapter: int | None = None,
                        make_edition: Callable[..., tuple[Path, dict]] | None = None, within_file: bool = False) -> dict:
        make_edition = make_edition or chapter_edition
        reference = self.reference()
        index = inner_chapter(self.edition, reference, within_file) if chapter is None else chapter
        title = self.edition["chapters"][index]["title"]
        within = _within_one_file(self.edition, reference, index)
        folder = self.out_dir / ("chapter-removed-within-file" if within_file else "chapter-removed")
        edition_path, info = make_edition(self.gutenberg_id, self.edition, index, folder)
        cut = _read(edition_path)
        timing = self._match(folder / "timing.json", edition_path, self.gutenberg_id)

        ch = self.edition["chapters"][index]
        removed = {i for i, s in enumerate(self.edition["sentences"]) if ch["start"] <= s["start"] and s["end"] <= ch["end"]}
        by_file: dict[str, list[dict]] = {}
        for f in reference["files"]:
            for s in f["sentences"]:
                if s["id"] in removed:
                    by_file.setdefault(f["name"], []).append(s)
        if not by_file:
            raise ControlError(f"the reference places no sentence of chapter {index} ({title!r})")
        name = max(by_file, key=lambda n: len(by_file[n]))
        gap_start = min(s["start_ms"] for s in by_file[name])
        gap_end = max(s["end_ms"] for s in by_file[name])
        entry = next(f for f in timing["files"] if f["name"] == name)

        covered = sum(_overlap(g["start_ms"], g["end_ms"], gap_start, gap_end) for g in entry["audio_without_text"])
        share = covered / (gap_end - gap_start) if gap_end > gap_start else 0.0
        inside = [s for s in entry["sentences"]
                  if _overlap(s["start_ms"], s["end_ms"], gap_start + GAP_MARGIN_MS, gap_end - GAP_MARGIN_MS) > 0]
        gaps = [f"{g['kind']} {g['start_ms'] / 1000:.1f}-{g['end_ms'] / 1000:.1f} s" for g in entry["audio_without_text"]]
        refusal = _pack_refusal(cut, self.recording, timing, reviewed=True, checklist="control", minutes=0)
        checks = [
            _check("not accepted", not timing["accepted"], f"accepted: {timing['accepted']}; reasons: "
                   + ("; ".join(timing["reasons"]) or "none")),
            _check("the file is not matched", entry["state"] != "matched"
                   and any(name in r for r in timing["reasons"]), f"{name} is {entry['state']}"),
            _check("audio reported without text", share >= GAP_COVERED_SHARE,
                   f"{share * 100:.0f}% of the chapter's audio in {name} ({gap_start / 1000:.1f}-{gap_end / 1000:.1f} s) "
                   f"is reported as having no text (required {GAP_COVERED_SHARE * 100:.0f}%); reported: "
                   + (", ".join(gaps) or "nothing"), round(share, 3)),
            _check("nothing paired across the gap", not inside,
                   f"{len(inside)} sentence(s) of the altered text placed inside that stretch"
                   + (": " + ", ".join(f"{s['id']} at {s['start_ms'] / 1000:.1f} s" for s in inside[:8]) if inside else ""),
                   len(inside)),
            _check("no pack can be built", refusal is not None,
                   "pack build refuses: " + refusal[0] if refusal else "pack build would build a pack"),
        ]
        change = (f"chapter {index} ({title!r}, level {ch['level']}, sentences {min(removed)}-{max(removed)}, "
                  f"source lines {info.get('source_lines')}"
                  + (f", inside {within} at {gap_start / 1000:.1f}-{gap_end / 1000:.1f} s" if within else
                     f", {name} at {gap_start / 1000:.1f}-{gap_end / 1000:.1f} s")
                  + f") cut from a copy of source.txt and imported: "
                  f"{len(cut['sentences'])} sentences instead of {len(self.edition['sentences'])}")
        return self._result("chapter removed", change,
                            "that chapter's audio is reported as having no text, nothing is paired across the "
                            "gap, and the recording is not accepted", timing, checks, folder)

    # wrong order

    def wrong_order(self, order: list[int] | None = None) -> dict:
        files = self.recording["files"]
        order = list(order) if order is not None else list(range(len(files)))[::-1]
        if sorted(order) != list(range(len(files))):
            raise ControlError(f"--order must list each of the {len(files)} files once, from 0")
        if order == list(range(len(files))):
            raise ControlError("the order given is the recording's own order")
        reference = self.reference()
        folder = self.out_dir / "wrong-order"
        data = folder / "data"
        rec_dir = data / "recordings" / self.librivox_id
        recording = dict(self.recording, files=[files[i] for i in order])
        _write(rec_dir / "recording.json", recording)
        (rec_dir / "recognition").mkdir(parents=True, exist_ok=True)
        (rec_dir / "audio").mkdir(parents=True, exist_ok=True)
        for f in files:
            name = f"{Path(f['name']).stem}.{self.recognition}.json"
            pairs = [(rec_dir / "recognition" / name, self.rec_dir / "recognition" / name)]
            if (self.rec_dir / "audio" / f["name"]).exists():  # method C reads the audio
                pairs.append((rec_dir / "audio" / f["name"], self.rec_dir / "audio" / f["name"]))
            for link, target in pairs:
                if link.is_symlink() or link.exists():
                    link.unlink()
                link.symlink_to(target.resolve())
        timing = self._match(folder / "timing.json", self.edition_path.resolve(), self.gutenberg_id, data)

        own, worst = [], 1.0
        ref = {f["name"]: f for f in reference["files"]}
        for entry in timing["files"]:
            r = ref[entry["name"]]
            a, b = entry["span"], r["span"]
            if a is None or b is None:
                share = 1.0 if a == b else 0.0
            else:
                lo, hi = max(a["first_sentence"], b["first_sentence"]), min(a["last_sentence"], b["last_sentence"])
                union = max(a["last_sentence"], b["last_sentence"]) - min(a["first_sentence"], b["first_sentence"]) + 1
                share = max(0, hi - lo + 1) / union
            share = share if entry["state"] == r["state"] else 0.0
            worst = min(worst, share)
            span = f"{a['first_sentence']}-{a['last_sentence']}" if a else "none"
            own.append(f"{entry['name']}: {entry['state']}, sentences {span}"
                       + ("" if a == b else f" (reference {b['first_sentence']}-{b['last_sentence']})" if b else ""))
        order_info = timing.get("order") or {}
        refusal = _pack_refusal(self.edition, recording, timing, force=True)
        checks = [
            _check("each file paired with its own text", worst >= OWN_TEXT_SHARE,
                   "; ".join(own) + f". Least overlap with the reference: {worst * 100:.1f}%", round(worst, 4)),
            _check("the order is reported", order_info.get("in_text_order") is False
                   and any("order" in r for r in timing["reasons"]),
                   "; ".join(order_info.get("problems") or ["the matcher reports no order problem"])),
            _check("not accepted", not timing["accepted"], f"accepted: {timing['accepted']}"),
            _check("the validator reports the order", bool(refusal) and any("text order" in p for p in refusal),
                   "pack build --force refuses: " + next((p for p in refusal if "text order" in p), refusal[0])
                   if refusal else "pack build --force would build a pack"),
        ]
        change = "audio files listed as " + ", ".join(files[i]["name"] for i in order)
        return self._result("wrong order", change, "each file is still paired with its own part of the text, "
                            "and the validator reports the order before anything is published", timing, checks,
                            folder)

    # different text

    def different_text(self, gutenberg_id: int, make_edition: Callable[[int], Path] | None = None) -> dict:
        edition_path = (make_edition or text_edition)(int(gutenberg_id))
        other = _read(edition_path)
        folder = self.out_dir / f"different-text-{gutenberg_id}"
        timing = self._match(folder / "timing.json", edition_path, int(gutenberg_id))
        refusal = _pack_refusal(other, self.recording, timing, reviewed=True, checklist="control", minutes=0)
        ratios = ", ".join(f"{f['name']}: {f['state']}, runner-up ratio {(f.get('runner_up') or {}).get('ratio')}"
                           for f in timing["files"])
        checks = [
            _check("not accepted", not timing["accepted"], f"accepted: {timing['accepted']}; {ratios}"),
            _check("no pack can be built", refusal is not None,
                   "pack build --reviewed refuses: " + refusal[0] if refusal else "pack build would build a pack"),
        ]
        change = (f"matched against Gutenberg {gutenberg_id} ({len(other['sentences'])} sentences, "
                  f"{(other.get('chapters') or [{}])[0].get('title', 'no chapters')!r} first)")
        return self._result(f"different text {gutenberg_id}", change, "no prepared edition is accepted", timing,
                            checks, folder)

    def _result(self, control: str, change: str, required: str, timing: dict, checks: list[dict], folder: Path):
        return {
            "control": control,
            "change": change,
            "required": required,
            "produced": {"accepted": timing["accepted"], "states": _states(timing), "reasons": timing["reasons"],
                         "timing": str(folder / "timing.json")},
            "checks": checks,
            "passed": all(c["ok"] for c in checks),
        }


def summary(results: list[dict]) -> str:
    lines = []
    for r in results:
        lines.append(f"{'PASS' if r['passed'] else 'FAIL'}  {r['control']}: {r['change']}")
        lines.append(f"      required: {r['required']}")
        lines.append(f"      produced: accepted {r['produced']['accepted']}; {r['produced']['states']}")
        for c in r["checks"]:
            lines.append(f"      [{'ok' if c['ok'] else 'NO'}] {c['name']}: {c['detail']}")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.controls", description=__doc__.split("\n")[0])
    parser.add_argument("librivox_id")
    parser.add_argument("--recognition", required=True, help="the recognition <config> the matcher reads")
    parser.add_argument("--method", required=True, choices=["A", "B", "C"])
    parser.add_argument("--first-pass", choices=["A", "B"], help="method C: the pass it starts from")
    parser.add_argument("--gutenberg-id", type=int, help="the recording's own text (default: the one the catalog links)")
    parser.add_argument("--other-text", type=int, action="append", default=[], metavar="GUTENBERG_ID",
                        help="a different text to match against; repeatable")
    parser.add_argument("--chapter", type=int, help="index in the edition's chapters of the chapter to remove")
    parser.add_argument("--within-file", action="store_true",
                        help="remove a chapter from inside one audio file's stretch of text")
    parser.add_argument("--order", help="listening order to give the files, as indexes from 0 (default: reversed)")
    parser.add_argument("--only", action="append", choices=["chapter", "order", "text"], help="run only these")
    parser.add_argument("--out-dir", type=Path, help="default: controls/<id>/<recognition>-<method>/")
    args = parser.parse_args(argv)
    only = set(args.only or ["chapter", "order", "text"])
    if "text" in only and not args.other_text and args.only:
        parser.error("the different-text control needs --other-text <gutenberg_id>")
    try:
        c = Controls(args.librivox_id, args.recognition, args.method, gutenberg_id=args.gutenberg_id,
                     out_dir=args.out_dir, first=args.first_pass)
        results = []
        if "chapter" in only:
            results.append(c.chapter_removed(args.chapter, within_file=args.within_file))
        if "order" in only:
            order = [int(x) for x in args.order.split(",")] if args.order else None
            results.append(c.wrong_order(order))
        if "text" in only:
            for gid in args.other_text:
                results.append(c.different_text(gid))
    except (ControlError, ValueError) as error:
        print(f"controls: {error}", file=sys.stderr)
        return 2
    report = {"format": 1, "librivox_id": c.recording.get("librivox_id"), "gutenberg_id": c.gutenberg_id,
              "recognition": args.recognition, "method": args.method, "first_pass": args.first_pass,
              "reference": str(c.out_dir / "reference.json"), "controls": results}
    path = _write(c.out_dir / "report.json", report)
    print(summary(results))
    if "text" in only and not args.other_text:
        print("NOT RUN  different text: give --other-text <gutenberg_id>")
    print(f"\nReport: {path}")
    return 0 if all(r["passed"] for r in results) else 1


if __name__ == "__main__":
    sys.exit(main())
