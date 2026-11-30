"""The screening survey of proposal section 11: the tools on 60 recordings nobody chose.

    python -m libretto_tools.survey run --date <date> [--only <librivox_id> ...] [--retry <outcome> ...] [--workers N]
    python -m libretto_tools.survey report --date <date> [--markdown]
    python -m libretto_tools.survey show <librivox_id> --date <date>

The recordings are exactly the draw in ``testset/<date>/survey.json`` (``draw_details``), in its
order; an identifier outside the draw is refused. Everything the survey fetches and makes lives in
its own data root, ``survey/<date>/`` under the data directory, laid out as the data directory
itself (``texts/``, ``recordings/``), with ``models`` and ``build`` linked to the shared ones. The
library tools are pointed at that root through ``LIBRETTO_DATA``.

For each recording, in order, each step skipped when its output is already there and current:

1. text       the Gutenberg text the catalog links, from the mirrors (``fetch.fetch_text``), never
              gutenberg.org. When no mirror has a plain-text file, the book's folder on the mirrors
              is listed once, to tell a book that is not there from one with no plain text.
2. import     the importer of this source tree through Gradle (``run_importer``), then the
              measures of ``edition_measures`` and the signs of ``edition_signs``.
3. audio      the first audio file in listening order only (``fetch.fetch_recording(first_only=True)``).
4. recognise  that file with the ``base-whole-tokens`` configuration, whisper.cpp on the processor.
5. locate     the matcher's own code and thresholds (``match.run``, method B) on that one file.

One request at a time, with ``fetch.Http``'s pause between requests, through one client for the
whole survey. A step that fails is recorded with its error and the recording's remaining steps are
not run; the survey goes on with the next recording. Each recording's record is written to
``results/<librivox_id>.json`` when it is finished; a recording with a finished record is not run
again (``--retry <outcome>`` runs again those with that outcome), so an interrupted survey resumes
where it stopped.

The outcome of a recording is the first of OUTCOMES that applies (``classify``); the definitions
are written out in docs/phase0-survey.md, and the numbers below are the ones it states.
"""
from __future__ import annotations

import argparse
import bisect
import contextlib
import datetime as dt
import json
import os
import random
import re
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Callable
from urllib.parse import unquote, urlparse

from . import fetch, norm, paths

CONFIG = "base-whole-tokens"
METHOD = "B"
SAMPLE_SEED = "libretto-phase0-survey-check-2026-11-30"
SAMPLE_SIZE = 10

# The automatic signs (docs/phase0-survey.md, "Definitions"). Set on the tuning texts with importer
# 0.2.0 before the survey was run: there, the longest sentence has 223 words, `other` blocks hold at
# most 1.0% of the words, and the import drops at most 3,174 words (a licence) of the source's.
WORDS_PER_SECOND = 2.5          # 150 words a minute: the words a recording's length implies
SHORT_SOURCE_SHARE = 0.2        # a source file with fewer words than this share of them is too short
LONG_BOOK_WORDS = 15_000        # a book this long with no chapter at all looks wrong
MAX_OTHER_SHARE = 0.10          # more of the words in `other` blocks looks wrong
MAX_SENTENCE_WORDS = 400        # a longer sentence looks wrong
LOST_WORDS = 5_000              # the import may drop this many of the source's words ...
LOST_SHARE = 0.10               # ... plus this share of them; more looks wrong

OUTCOMES = [
    "text_unavailable",    # no mirror has the book
    "not_plain_text",      # the mirrors have the book but no usable plain-text file of it
    "import_failed",       # the importer refused or crashed
    "import_suspect",      # imported, but an automatic sign says it looks wrong
    "audio_failed",        # the first audio file could not be fetched and verified
    "recognition_failed",  # the recogniser failed or heard no word
    "locate_failed",       # the matcher raised an error
    "clear_winner",        # the matcher accepted a place for the first file
    "no_clear_winner",     # it found a place but did not accept it
    "not_located",         # it found no place
]
LOCATION_OUTCOMES = ("clear_winner", "no_clear_winner", "not_located")
STEPS = ["text", "import", "audio", "recognise", "locate"]


class SurveyError(Exception):
    pass


def _now() -> str:
    return dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _read(path: Path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _write(path: Path, value) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(value, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    os.replace(tmp, path)


# --- the draw and the data root -------------------------------------------------------------------

def entries_of(draw: dict, only: list[int] | None = None) -> list[dict]:
    """The draw's recordings in its order, or the ones of ``only`` among them."""
    details = draw.get("draw_details") or []
    ids = [d["librivox_id"] for d in details]
    if ids != list(draw.get("draw") or []) or len(ids) != draw.get("size"):
        raise SurveyError("survey.json: draw_details does not match draw and size")
    if only:
        missing = [i for i in only if i not in ids]
        if missing:
            raise SurveyError(f"not in the draw: {missing}; the survey runs only on the drawn recordings")
        return [d for d in details if d["librivox_id"] in set(only)]
    return details


def link_shared(root: Path, shared: Path) -> None:
    """Make ``root/models`` and ``root/build`` links to the shared ones, so nothing is copied or rebuilt."""
    root.mkdir(parents=True, exist_ok=True)
    for name in ("models", "build"):
        link, target = root / name, (shared / name).resolve()
        if link.is_symlink():
            if link.resolve() != target:
                raise SurveyError(f"{link} points to {link.resolve()}, not {target}")
            continue
        if link.exists():
            raise SurveyError(f"{link} exists and is not a link to {target}")
        link.symlink_to(target, target_is_directory=True)


# --- requests -------------------------------------------------------------------------------------

class CountingHttp:
    """Passes each request to ``inner`` and appends it to ``log``: url, host, status or error, time."""

    def __init__(self, inner):
        self.inner = inner
        self.log: list[dict] = []

    def open(self, url: str, headers: dict[str, str] | None = None):
        item = {"url": url, "host": urlparse(url).hostname, "at": _now(), "status": None, "error": None}
        self.log.append(item)
        try:
            response = self.inner.open(url, headers)
        except Exception as error:
            item["error"] = f"{type(error).__name__}: {error}"
            raise
        item["status"] = response.status
        return response


def requests_by_host(records: list[dict]) -> dict[str, int]:
    counts: dict[str, int] = {}
    for record in records:
        for item in record.get("requests") or []:
            counts[item["host"]] = counts.get(item["host"], 0) + 1
    return dict(sorted(counts.items()))


_HREF = re.compile(rb'href="([^"]+)"', re.IGNORECASE)


def parse_listing(html: bytes) -> list[str]:
    """The names a mirror's folder listing links to, without sorting links and parent folders."""
    names = set()
    for raw in _HREF.findall(html):
        href = unquote(raw.decode("utf-8", "replace"))
        if href.startswith(("?", "/", "#", "..")) or "://" in href:
            continue
        names.add(href)
    return sorted(names)


def mirror_listing(gutenberg_id: int, http, mirrors=fetch.MIRRORS) -> dict | None:
    """The book's folder on the first mirror that has it: ``{url, files}``; None when none has it."""
    for mirror in mirrors:
        url = fetch.mirror_candidates(gutenberg_id, mirror)[0].rsplit("/", 1)[0] + "/"
        try:
            response = http.open(url, {"User-Agent": fetch.USER_AGENT})
            if response.status == 200:
                return {"url": url, "files": parse_listing(response.body)}
        except OSError:
            continue
    return None


# --- the edition ----------------------------------------------------------------------------------

def edition_measures(edition: dict, source: bytes) -> dict:
    words, sentences, blocks = edition["words"], edition["sentences"], edition["blocks"]
    other = sum(1 for w in words if blocks[sentences[w["sentence"]]["block"]]["kind"] == "other")
    longest, longest_id = 0, None
    for sid, s in enumerate(sentences):
        n = s["last_word"] - s["first_word"] + 1
        if n > longest:
            longest, longest_id = n, sid
    return {
        "importer": edition.get("importer"),
        "words": len(words),
        "sentences": len(sentences),
        "blocks": len(blocks),
        "chapters": len(edition.get("chapters") or []),
        "top_chapters": len(_top_chapters(edition.get("chapters") or [])),
        "other_share": round(other / len(words), 4) if words else 0.0,
        "longest_sentence_words": longest,
        "longest_sentence": longest_id,
        "source_words": len(norm.words(source.decode("utf-8", "replace"))),
    }


def edition_signs(measures: dict, catalog_seconds: int | float | None) -> list[str]:
    """The fixed automatic signs that a text is not usable (``source_short``) or that its import
    looks wrong (the others), in this order."""
    signs = []
    expected = (catalog_seconds or 0) * WORDS_PER_SECOND
    if measures["source_words"] < SHORT_SOURCE_SHARE * expected:
        signs.append("source_short")
    if measures["chapters"] == 0 and measures["words"] >= LONG_BOOK_WORDS:
        signs.append("no_chapters")
    if measures["other_share"] > MAX_OTHER_SHARE:
        signs.append("other_share")
    if measures["longest_sentence_words"] > MAX_SENTENCE_WORDS:
        signs.append("long_sentence")
    if measures["source_words"] - measures["words"] > LOST_WORDS + LOST_SHARE * measures["source_words"]:
        signs.append("lost_text")
    return signs


SIGN_TEXT = {
    "source_short": "the source file has {source_words} words; the recording's length implies about {expected}",
    "no_chapters": "no chapter found in {words} words",
    "other_share": "{other_pct}% of the words are in `other` blocks",
    "long_sentence": "a sentence of {longest_sentence_words} words (sentence {longest_sentence})",
    "lost_text": "the import kept {words} of the source's {source_words} words",
}


def describe_signs(edition: dict, catalog_seconds) -> str:
    class Values(dict):
        def __missing__(self, key):
            return "?"

    values = Values(edition, expected=round((catalog_seconds or 0) * WORDS_PER_SECOND),
                    other_pct=round(100 * edition.get("other_share", 0), 1))
    return "; ".join(f"{s}: " + SIGN_TEXT[s].format_map(values) for s in edition.get("signs") or [])


# --- where a sentence lies --------------------------------------------------------------------------

def _top_chapters(chapters: list[dict]) -> list[dict]:
    """Chapters that no chapter of a lower level contains, in text order."""
    tops = [c for c in chapters if not any(
        o is not c and o["level"] < c["level"] and o["start"] <= c["start"] and c["end"] <= o["end"] for o in chapters)]
    return sorted(tops, key=lambda c: c["start"])


def place_of(edition: dict, sentence_id: int | None) -> dict:
    """Where a sentence lies: ``front_matter`` (before the first top-level chapter), ``first_chapter``
    (inside the first top-level chapter, with the chapters it contains), ``elsewhere``, or
    ``no_chapters`` when the edition has none; with the chapter titles and the share of the
    edition's words before it (``depth``)."""
    if sentence_id is None:
        return {"place": None}
    sentence = edition["sentences"][sentence_id]
    start = sentence["start"]
    words = edition["words"]
    out = {"sentence": sentence_id, "depth": round(sentence["first_word"] / len(words), 4) if words else 0.0}
    chapters = edition.get("chapters") or []
    if not chapters:
        return {"place": "no_chapters", **out, "chapter": None, "top_chapter": None, "top_index": None, "top_count": 0}
    tops = _top_chapters(chapters)
    inner = edition["blocks"][sentence["block"]]["chapter"]
    top_index = next((x for x, c in enumerate(tops) if c["start"] <= start < c["end"]), None)
    if top_index == 0:
        place = "first_chapter"
    elif start < tops[0]["start"]:
        place = "front_matter"
    else:
        place = "elsewhere"
    return {"place": place, **out,
            "chapter": chapters[inner]["title"] if inner is not None else None,
            "top_chapter": tops[top_index]["title"] if top_index is not None else None,
            "top_index": top_index + 1 if top_index is not None else None,
            "top_count": len(tops)}


# --- what the matcher found -------------------------------------------------------------------------

def summarise_location(timing: dict, edition: dict) -> dict:
    """The first (only) file of a timing file: its regions and where the main one lies."""
    f = timing["files"][0]
    regions = f.get("regions") or []
    accepted = [r for r in regions if r["accepted"]]
    main = max(accepted or regions, key=lambda r: r["score"]) if regions else None
    summary = {
        "state": f["state"],
        "detail": f.get("detail", ""),
        "runner_up": f.get("runner_up"),
        "regions": len(regions),
        "accepted_regions": len(accepted),
        "stats": f.get("stats"),
        "span": f.get("span"),
        "placed_sentences": len(f.get("sentences") or []),
        "main": None,
    }
    if main is not None:
        summary["main"] = {
            "accepted": main["accepted"],
            "score": main["score"],
            "runner_up": main["runner_up"],
            "ratio": round(main["runner_up"] / main["score"], 3) if main["score"] else None,
            "match_rate": main["match_rate"],
            "anchor_rate": main["anchor_rate"],
            "first_sentence": main["first_sentence"],
            "last_sentence": main["last_sentence"],
            **place_of(edition, main["first_sentence"]),
            "last_place": place_of(edition, main["last_sentence"]).get("place"),
        }
    return summary


def location_outcome(location: dict | None) -> tuple[str, str]:
    from .match import MatchParams

    mp = MatchParams()
    if not location or not location.get("regions"):
        why = (location or {}).get("detail") or "no region"
        return "not_located", f"{(location or {}).get('state')}: {why}"
    main = location["main"]
    where = f"{main['place']}, {main.get('top_chapter') or '-'}, depth {main.get('depth', 0):.0%}"
    if location["accepted_regions"]:
        return "clear_winner", f"{location['state']}; runner-up ratio {main['ratio']:.2f}; {where}"
    failed = []
    if main["ratio"] is not None and main["ratio"] > mp.max_rival_ratio:
        failed.append(f"runner-up ratio {main['ratio']:.2f} > {mp.max_rival_ratio}")
    if main["match_rate"] < mp.min_match_rate:
        failed.append(f"match rate {main['match_rate']:.2f} < {mp.min_match_rate}")
    if main["anchor_rate"] < mp.min_anchor_rate:
        failed.append(f"anchor rate {main['anchor_rate']:.2f} < {mp.min_anchor_rate}")
    return "no_clear_winner", ("; ".join(failed) or "not accepted") + f"; best place {where}"


def classify(record: dict) -> tuple[str, str]:
    """The outcome of a recording, the first of OUTCOMES that applies, with a one-line reason."""
    steps = {s["name"]: s for s in record.get("steps") or []}

    def failed(name):
        return steps.get(name, {}).get("status") == "failed"

    if failed("text"):
        listing = (record.get("text") or {}).get("listing")
        if listing and listing.get("files"):
            return "not_plain_text", ("no plain-text file on the mirrors; the book's folder holds "
                                      + ", ".join(listing["files"][:8]))
        return "text_unavailable", steps["text"]["error"]
    if failed("import"):
        return "import_failed", steps["import"]["error"]
    edition = record.get("edition") or {}
    signs = edition.get("signs") or []
    if "source_short" in signs:
        return "not_plain_text", describe_signs(edition, record.get("catalog_seconds"))
    if signs:
        return "import_suspect", describe_signs(edition, record.get("catalog_seconds"))
    if failed("audio"):
        return "audio_failed", steps["audio"]["error"]
    if failed("recognise"):
        return "recognition_failed", steps["recognise"]["error"]
    if (record.get("recognition") or {}).get("words") == 0:
        return "recognition_failed", "no word recognised"
    if failed("locate"):
        return "locate_failed", steps["locate"]["error"]
    return location_outcome(record.get("location"))


# --- the steps, for real -----------------------------------------------------------------------------

class ImportFailed(Exception):
    pass


def run_importer(source: Path, url: str, out: Path, log: Callable[[str], None] = lambda s: None) -> None:
    """The importer through Gradle, as ``prepare.run_importer`` runs it, but a failure keeps the
    importer's own message (its lines that start with ``importer:``) instead of Gradle's last lines."""
    import shlex
    import subprocess

    out = Path(out)
    out.parent.mkdir(parents=True, exist_ok=True)
    partial = out.with_name(out.stem + ".part.json")
    arguments = " ".join(shlex.quote(str(a)) for a in (Path(source).resolve(), "--source-url", url,
                                                       "--out", partial.resolve()))
    command = [str(paths.REPO_ROOT / "gradlew"), "-q", "--console=plain", ":importer:run", f"--args={arguments}"]
    result = subprocess.run(command, cwd=paths.REPO_ROOT, capture_output=True, text=True)
    if result.returncode != 0 or not partial.exists():
        partial.unlink(missing_ok=True)
        lines = (result.stderr or "").splitlines() + (result.stdout or "").splitlines()
        own = [line.strip() for line in lines if line.startswith("importer")]
        detail = own or [line.strip() for line in lines if line.strip()][-5:]
        hint = "" if os.environ.get("JAVA_HOME") else " (JAVA_HOME is not set; the importer needs JDK 17)"
        raise ImportFailed("; ".join(detail) + hint)
    os.replace(partial, out)
    for line in (result.stdout or "").strip().splitlines():
        log(f"  {line}")


class LiveSteps:
    """The real actions. Each returns (cached, result). Library tools read the data root from
    LIBRETTO_DATA, which ``main`` sets to the survey's root."""

    def __init__(self, http=None, log: Callable[[str], None] = lambda s: None):
        self.http = CountingHttp(http or fetch.Http())
        self.log = log
        self.engine = None
        self._engine_lock = threading.Lock()

    def begin(self, requests: list) -> None:
        self.http.log = requests

    def text(self, gid: int):
        before = len(self.http.log)
        fetch.fetch_text(gid, http=self.http, log=self.log)  # makes no request when the file is cached
        return len(self.http.log) == before, _read(paths.text_dir(gid) / "source.json")

    def listing(self, gid: int):
        return mirror_listing(gid, self.http)

    def edition(self, gid: int):
        from . import prepare

        folder = paths.text_dir(gid)
        cached = prepare.edition_state(gid) is None
        if not cached:
            meta = _read(folder / "source.json") or {}
            run_importer(folder / "source.txt", meta.get("url") or f"gutenberg:{gid}", folder / "edition.json", log=self.log)
        return cached, _read(folder / "edition.json"), (folder / "source.txt").read_bytes()

    def audio(self, lid: int):
        from . import prepare

        cached = prepare.recording_state(lid, partial_ok=True) is None
        if not cached:
            fetch.fetch_recording(lid, http=self.http, log=self.log, first_only=True)
        return cached, _read(paths.recording_dir(lid) / "recording.json")

    def recognise(self, lid: int):
        from . import prepare, recognise

        stale = prepare.stale_recognitions(lid, CONFIG)
        if stale:
            with self._engine_lock:
                if self.engine is None:  # one whisper-cli wrapper; each file runs in its own process
                    self.engine = recognise.WhisperCli.for_model(recognise.CONFIGS[CONFIG].model, log=self.log)
            recognise.recognise_recording(lid, CONFIG, engine=self.engine, log=self.log)
        record = _read(paths.recording_dir(lid) / "recording.json")
        name = Path(record["files"][0]["name"]).stem
        return not stale, _read(paths.recording_dir(lid) / "recognition" / f"{name}.{CONFIG}.json")

    def locate(self, lid: int, gid: int):
        from . import match

        return _read(match.run(str(lid), METHOD, CONFIG, None, gid, partial=True))


# --- one recording, and the survey ---------------------------------------------------------------------

def survey_one(entry: dict, steps, log: Callable[[str], None] = lambda s: None, lock=None) -> dict:
    """Run the steps for one recording. ``lock`` is held for the steps that send requests (text,
    audio) and for the import (Gradle builds the importer in one shared folder), so that with several
    workers there is still one request at a time; recognition and locating run outside it."""
    lock = lock or contextlib.nullcontext()
    lid, gid = entry["librivox_id"], entry["gutenberg_id"]
    record = {
        "format": 1,
        "librivox_id": lid,
        "title": entry.get("title"),
        "authors": [a.get("name") for a in entry.get("authors") or []],
        "reader": (entry.get("reader") or {}).get("name"),
        "gutenberg_id": gid,
        "url_text_source": entry.get("url_text_source"),
        "ia_identifier": entry.get("ia_identifier"),
        "catalog_seconds": entry.get("seconds"),
        "catalog_sections": entry.get("sections"),
        "config": {"recognition": CONFIG, "method": METHOD},
        "started_at": _now(),
        "finished_at": None,
        "done": False,
        "steps": [],
        "requests": [],
        "text": {},
        "edition": {},
        "audio": {},
        "recognition": {},
        "location": None,
    }
    state = {}

    def step(name: str, action: Callable[[], bool], exclusive: bool = False) -> bool:
        item = {"name": name, "status": None, "seconds": None, "error": None}
        record["steps"].append(item)
        with lock if exclusive else contextlib.nullcontext():
            if exclusive:  # only a step holding the lock may point the shared request log at this record
                steps.begin(record["requests"])
            started = time.monotonic()
            try:
                cached = action()
                item["status"] = "cached" if cached else "ran"
            except Exception as error:  # a failure on one recording must not stop the survey
                item["status"] = "failed"
                item["error"] = f"{type(error).__name__}: {error}"
            item["seconds"] = round(time.monotonic() - started, 2)
        log(f"  {lid} {name}: {item['status']} in {item['seconds']:.1f} s"
            + (f": {item['error'][:300]}" if item["error"] else ""))
        return item["status"] != "failed"

    def do_text():
        try:
            cached, meta = steps.text(gid)
        except fetch.FetchError:
            record["text"]["listing"] = steps.listing(gid)
            raise
        record["text"] = {k: meta.get(k) for k in ("url", "mirror", "variant", "size", "sha256", "tried")} if meta else {}
        return cached

    def do_import():
        cached, edition, source = steps.edition(gid)
        state["edition"] = edition
        measures = edition_measures(edition, source)
        record["edition"] = {**measures, "signs": edition_signs(measures, entry.get("seconds"))}
        return cached

    def do_audio():
        cached, rec = steps.audio(lid)
        first = rec["files"][0]
        record["audio"] = {"name": first["name"], "size": first.get("size"), "duration_ms": first.get("duration_ms"),
                           "section_title": first.get("section_title"), "ia_source": first.get("ia_source"),
                           "files_listed": rec.get("files_listed"), "partial": rec.get("partial"),
                           "not_fetched": len(rec.get("not_fetched") or [])}
        return cached

    def do_recognise():
        cached, doc = steps.recognise(lid)
        segments = doc.get("segments") or []
        record["recognition"] = {"segments": len(segments),
                                 "words": sum(len(norm.words(s.get("text") or "")) for s in segments),
                                 "duration_ms": (doc.get("audio") or {}).get("duration_ms"),
                                 "elapsed_ms": (doc.get("run") or {}).get("elapsed_ms"),
                                 "cpu_ms": (doc.get("run") or {}).get("cpu_ms")}
        return cached

    def do_locate():
        timing = steps.locate(lid, gid)
        record["location"] = summarise_location(timing, state["edition"])
        return False

    ok = step("text", do_text, True) and step("import", do_import, True)
    if ok and "source_short" not in record["edition"]["signs"]:
        ok = step("audio", do_audio, True) and step("recognise", do_recognise)
        if ok and record["recognition"]["words"] > 0:
            step("locate", do_locate)
    record["outcome"], record["reason"] = classify(record)
    if record["location"] is not None:
        record["location_outcome"] = location_outcome(record["location"])[0]
    record["seconds"] = round(sum(s["seconds"] or 0 for s in record["steps"]), 2)
    record["finished_at"] = _now()
    record["done"] = True
    return record


def run_survey(entries: list[dict], root: Path, steps, log: Callable[[str], None] = lambda s: None,
               retry: set[str] | frozenset[str] = frozenset(), workers: int = 1) -> list[dict]:
    """Survey ``entries`` in order. With ``workers`` > 1 several recordings are in hand at once,
    started in the draw's order; their requests and imports still go one at a time."""
    lock = threading.Lock()

    def one(n: int, entry: dict) -> dict:
        lid = entry["librivox_id"]
        path = Path(root) / "results" / f"{lid}.json"
        old = _read(path)
        if old and old.get("done") and old.get("outcome") not in retry:
            log(f"[{n}/{len(entries)}] {lid}: done before ({old.get('outcome')})")
            return old
        log(f"[{n}/{len(entries)}] {lid} {entry.get('title')!r}, Gutenberg {entry['gutenberg_id']}")
        record = survey_one(entry, steps, log, lock)
        _write(path, record)
        log(f"  -> {lid} {record['outcome']}: {record['reason'][:300]}")
        return record

    if workers <= 1:
        return [one(n, entry) for n, entry in enumerate(entries, 1)]
    with ThreadPoolExecutor(max_workers=workers) as pool:
        futures = [pool.submit(one, n, entry) for n, entry in enumerate(entries, 1)]
        return [future.result() for future in futures]


# --- the report ------------------------------------------------------------------------------------------

def load_results(root: Path, entries: list[dict]) -> list[dict]:
    out = []
    for entry in entries:
        record = _read(Path(root) / "results" / f"{entry['librivox_id']}.json")
        if record and record.get("done"):
            out.append(record)
    return out


def sample_clear_winners(records: list[dict], seed: str = SAMPLE_SEED, size: int = SAMPLE_SIZE) -> list[int]:
    ids = sorted(r["librivox_id"] for r in records if r.get("location_outcome") == "clear_winner")
    return sorted(random.Random(seed).sample(ids, min(size, len(ids))))


def summary(records: list[dict], entries: list[dict]) -> dict:
    outcomes = {o: 0 for o in OUTCOMES}
    located = {o: 0 for o in LOCATION_OUTCOMES}
    places: dict[str, int] = {}
    seconds: dict[str, float] = {}
    for r in records:
        outcomes[r["outcome"]] += 1
        if r.get("location_outcome"):
            located[r["location_outcome"]] += 1
            if r["location_outcome"] == "clear_winner":
                place = r["location"]["main"]["place"]
                places[place] = places.get(place, 0) + 1
        for s in r["steps"]:
            seconds[s["name"]] = round(seconds.get(s["name"], 0) + (s["seconds"] or 0), 1)
    imported = sum(1 for r in records if any(s["name"] == "import" and s["status"] != "failed" for s in r["steps"]))
    audio_s = sum((r.get("recognition") or {}).get("duration_ms") or 0 for r in records) / 1000
    return {
        "drawn": len(entries),
        "finished": len(records),
        "outcomes": outcomes,
        "imported": imported,
        "located": located,
        "clear_winner_places": places,
        "step_seconds": seconds,
        "first_file_audio_seconds": round(audio_s, 1),
        "requests": requests_by_host(records),
        "started_at": min((r["started_at"] for r in records), default=None),
        "finished_at": max((r["finished_at"] for r in records), default=None),
        "sample": sample_clear_winners(records),
    }


def _cell(text) -> str:
    return str(text if text is not None else "").replace("|", "/").replace("\n", " ")


def markdown_table(records: list[dict]) -> str:
    lines = ["| # | LibriVox | Title | Gutenberg | First file | Outcome | Where | Reason |",
             "|---|---|---|---|---|---|---|---|"]
    for n, r in enumerate(records, 1):
        duration = (r.get("audio") or {}).get("duration_ms")
        length = f"{duration // 60000}:{duration // 1000 % 60:02d}" if duration else ""
        main = (r.get("location") or {}).get("main") or {}
        where = ""
        if main.get("place"):
            where = f"{main['place']} ({main.get('top_index') or '-'}/{main.get('top_count')}, {main.get('depth', 0):.0%})"
        outcome = r["outcome"]
        if outcome == "import_suspect" and r.get("location_outcome"):
            outcome += f", {r['location_outcome']}"
        lines.append(f"| {n} | {r['librivox_id']} | {_cell(r['title'])} | {r['gutenberg_id']} | {length} | "
                     f"{outcome} | {where} | {_cell(r['reason'])[:160]} |")
    return "\n".join(lines)


# --- looking at one recording ----------------------------------------------------------------------------

def show(lid: int, out=print) -> None:
    """Print the recognised words against the text at the place found, for reading by a person."""
    from . import text16

    record = _read(paths.recording_dir(lid) / "recording.json")
    gid = _read(paths.data_dir() / "results" / f"{lid}.json")["gutenberg_id"]
    edition = _read(paths.text_dir(gid) / "edition.json")
    name = Path(record["files"][0]["name"]).stem
    recognition = _read(paths.recording_dir(lid) / "recognition" / f"{name}.{CONFIG}.json")
    timing = _read(paths.recording_dir(lid) / "timing" / f"{CONFIG}-{METHOD}.json")
    segments = recognition["segments"]
    text = edition["text"]
    out(f"recognised, first 80 words: {' '.join(' '.join(s['text'] for s in segments).split()[:80])}")
    f = timing["files"][0]
    out(f"state {f['state']}; regions {json.dumps(f['regions'])}")
    placed = f.get("sentences") or []
    picks = placed[:3] + placed[len(placed) // 2: len(placed) // 2 + 1] + placed[-2:] if placed else []
    starts = [s["start_ms"] for s in segments]
    for p in picks:
        s = edition["sentences"][p["id"]]
        q = max(0, bisect.bisect_right(starts, p["start_ms"]) - 1)
        heard = " ".join(seg["text"] for seg in segments[q:q + 2])
        out(f"\n[{p['id']}] at {p['start_ms'] / 1000:.1f} s, conf {p['conf']}")
        out(f"  text:  {' '.join(text16.slice16(text, s['start'], s['end']).split()[:30])}")
        out(f"  heard: {' '.join(heard.split()[:40])}")


# --- command line ------------------------------------------------------------------------------------------

def _roots(date: str) -> tuple[Path, Path]:
    shared = paths.data_dir()
    return shared, shared / "survey" / date


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.survey", description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="command", required=True)
    run_p = sub.add_parser("run")
    run_p.add_argument("--date", required=True, help="the catalog copy and draw: testset/<date>/survey.json")
    run_p.add_argument("--only", type=int, action="append", help="only this recording of the draw; repeatable")
    run_p.add_argument("--retry", action="append", default=[], choices=OUTCOMES,
                       help="run again the finished recordings with this outcome; repeatable")
    run_p.add_argument("--workers", type=int, default=1,
                       help="recordings in hand at once; requests and imports still go one at a time (default 1)")
    report_p = sub.add_parser("report")
    report_p.add_argument("--date", required=True)
    report_p.add_argument("--markdown", action="store_true", help="print the table of the 60")
    show_p = sub.add_parser("show")
    show_p.add_argument("librivox_id", type=int)
    show_p.add_argument("--date", required=True)
    args = parser.parse_args(argv)

    shared, root = _roots(args.date)
    draw_path = shared / "testset" / args.date / "survey.json"
    draw = _read(draw_path)
    if draw is None:
        print(f"survey: cannot read {draw_path}", file=sys.stderr)
        return 1
    log = lambda s: print(s, file=sys.stderr, flush=True)
    try:
        entries = entries_of(draw, getattr(args, "only", None))
        if args.command == "run":
            link_shared(root, shared)
            os.environ["LIBRETTO_DATA"] = str(root)
            started = time.monotonic()
            records = run_survey(entries, root, LiveSteps(log=log), log=log, retry=set(args.retry),
                                 workers=args.workers)
            log(f"survey: {len(records)} recordings in {time.monotonic() - started:.0f} s")
            args.command = "report"
            entries = entries_of(draw)
        if args.command == "report":
            records = load_results(root, entries)
            result = {"format": 1, "date": args.date, "seed": draw.get("seed"), "draw": draw.get("draw"),
                      "catalog": draw.get("catalog"), **summary(records, entries),
                      "recordings": [{k: r.get(k) for k in ("librivox_id", "title", "gutenberg_id", "outcome",
                                                              "location_outcome", "reason", "seconds")}
                                     for r in records]}
            _write(root / "summary.json", result)
            print(json.dumps({k: v for k, v in result.items() if k not in ("recordings", "draw", "catalog")}, indent=1))
            if getattr(args, "markdown", False):
                print(markdown_table(records))
        elif args.command == "show":
            os.environ["LIBRETTO_DATA"] = str(root)
            if args.librivox_id not in draw["draw"]:
                raise SurveyError(f"{args.librivox_id} is not in the draw")
            show(args.librivox_id)
    except SurveyError as error:
        print(f"survey: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
