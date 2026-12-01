"""The Phase 0 exploration set: six recordings outside the first product, chosen by a written rule.

    python -m libretto_tools.exploration select [--catalog <date>]    -> exploration/<date>/exploration.json
    python -m libretto_tools.exploration markdown [--catalog <date>]  the tables of docs/phase0-exploration.md
    python -m libretto_tools.exploration commands [--catalog <date>]  the tool commands run on each recording
    python -m libretto_tools.exploration run <kind> [--catalog <date>] run them, logs in exploration/<date>/logs/
    python -m libretto_tools.exploration scan-text [--catalog <date>]  fetch the scan's OCR text, try the importer

The proposal (section 11, "Books") asks for "a play, a poetry collection, a many-reader novel, a
Portuguese book, a German or Spanish book, and one whose only text is an Internet Archive scan",
reported separately and not part of the decision. Nobody listens to them.

The rule (version RULE_VERSION) reads only a catalog copy (`libretto_tools.catalog`), except for the
last kind, which also reads the Internet Archive's metadata of its candidates (below). Each kind
varies what defines it and keeps the rest of the first product's conditions (English, a Project
Gutenberg book link, one reader, prose) where the kind allows. A recording leaves at the first
condition it fails, and that condition is recorded as the reason.

Common conditions, in this order:

1. A length of at most 5 hours: `totaltimesecs` from 1 to 18,000 (0 or none: not published).
2. Has an Archive download count (it can then be ranked).
3. Not credited to the pseudo-author Various.
4. Not a test-set work: its LibriVox id is not one of TEST_LIBRIVOX or NEXT_LIBRIVOX (the ten test
   works and the ten that just missed, docs/phase0-test-set.md), its Gutenberg number is not one of
   TEST_GUTENBERG or NEXT_GUTENBERG, its title (rule-N1 words, a version number removed) does not
   contain one of TEST_TITLES, and it is not the same work as one of those twenty recordings
   (`testset.works_of`: the same Gutenberg number, or an author in common and the same title).
5. Not an opened work (`testset.opened`: the tuning works).

The kinds, each with its own conditions in order (genres by LibriVox genre id, as in `testset`):

- play: English; a Gutenberg book link; one reader; a Plays genre (24 Plays, 57 Comedy, 58
  Drama, 59 Romance, 60 Satire, 61 Tragedy); no poetry genre. 7 Dramatic Readings is a way of
  recording (a cast reads a novel's dialogue), not a play, and does not count.
- poetry: English; a Gutenberg book link; one reader; a poetry collection genre (62 Anthologies,
  63 Single author); no drama genre. 25 Poetry alone, 66 Epics, 69 Narratives and the others can
  be one long poem, and 71 is the weekly poetry project (one poem, many readers).
- many_readers: English; a Gutenberg book link; more than one reader, every section with one; no
  poetry or drama genre; no collection genre (`testset.COLLECTION_GENRES`); a fiction genre
  (`testset.FICTION_GENRES`).
- portuguese: language Portuguese; a Gutenberg book link; one reader; prose (`testset.form`).
- german_spanish: language German or Spanish (one ranking for both); a Gutenberg book link; one
  reader; prose.
- archive_scan: English; the text link names an Internet Archive item (archive.org/details/<id>,
  /stream/<id>/..., /download/<id>/...); one reader; prose; no recording of the same work in the
  copy (`testset.works_of`) links a Gutenberg book; and its item has a public OCR text. The last is
  read from the Archive's metadata service, candidates in order, at most MAX_SCAN_LOOKUPS of them:
  an item that exists, is not dark or access-restricted (a lending-library scan), and lists a file
  ending in `_djvu.txt` that is not private. When the link names a file of the item, the OCR text
  of that file; otherwise the first by name. Every answer is kept in
  `exploration/<date>/archive/<id>.metadata.json` and never asked again.

In each kind the recordings left are ranked by downloads, most first, equal counts by the lower
LibriVox id, and the first is chosen. A kind with no candidate is reported empty, not filled from
another. A recording is chosen for one kind at most (the kinds exclude each other as written).
"""
from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
import sys
import time
from pathlib import Path
from typing import Callable
from urllib.parse import urlparse

from . import catalog, fetch, paths, testset

RULE_VERSION = "1"
MAX_SECONDS = 5 * 3600
MAX_SCAN_LOOKUPS = 10
KINDS = ("play", "poetry", "many_readers", "portuguese", "german_spanish", "archive_scan")
ARCHIVE_METADATA = "https://archive.org/metadata/{identifier}"
ARCHIVE_DOWNLOAD = "https://archive.org/download/{identifier}/{name}"

# The test set of docs/phase0-test-set.md (catalog copy 2026-11-30), in rank order, and the next ten.
TEST_LIBRIVOX = (119, 448, 1557, 767, 426, 332, 819, 599, 64, 2694)
TEST_GUTENBERG = (17405, 74, 120, 1250, 5230, 55, 7439, 1874, 219, 113)
TEST_TITLES = ("art of war", "adventures of tom sawyer", "treasure island", "anthem", "invisible man",
               "wonderful wizard of oz", "english fairy tales", "railway children", "heart of darkness",
               "secret garden")
NEXT_LIBRIVOX = (1435, 1968, 242, 123, 1143, 382, 5567, 1730, 3067, 884)
NEXT_GUTENBERG = (1212, 4507, 270, 706, 20203, 64, 20717, 1570, 9911, 2397)

PLAY_GENRES = {24, 57, 58, 59, 60, 61}
POETRY_COLLECTION_GENRES = {62: "Poetry > Anthologies", 63: "Poetry > Single author"}

ENGLISH_CONFIGS = [("tiny-phone", "C"), ("tiny-phone", "A")]
OTHER_CONFIGS = [("tiny-phone", "A"), ("base-phone-tokens", "B")]


class ExplorationError(Exception):
    pass


# --- the parts of the rule ----------------------------------------------------------------------

def archive_item(url: str) -> tuple[str, str | None] | None:
    """(identifier, file name or None) of the Internet Archive item a text link names, or None."""
    try:
        parsed = urlparse((url or "").strip())
    except ValueError:
        return None
    if (parsed.hostname or "").lower() not in ("archive.org", "www.archive.org"):
        return None
    bits = [b for b in parsed.path.split("/") if b]
    if len(bits) < 2 or bits[0] not in ("details", "stream", "download"):
        return None
    name = bits[2] if bits[0] in ("stream", "download") and len(bits) >= 3 else None
    return bits[1], name


def ocr_file(item: dict, named: str | None) -> tuple[str | None, str | None]:
    """(the OCR text file of an Archive item's metadata answer, None) or (None, why there is none)."""
    if not item or not item.get("files") and not item.get("metadata") and not item.get("is_dark"):
        return None, "the Archive has no such item"
    if item.get("is_dark"):
        return None, "the item is dark (withdrawn)"
    meta = item.get("metadata") or {}
    if str(meta.get("access-restricted-item", "")).lower() == "true":
        return None, "the item is access-restricted (a lending-library scan)"
    texts = sorted(f["name"] for f in item.get("files") or []
                   if f.get("name", "").endswith("_djvu.txt") and str(f.get("private", "")).lower() != "true")
    if not texts:
        return None, "no OCR text (_djvu.txt) in the item"
    if named:
        stem = named[: -len("_djvu.txt")] if named.endswith("_djvu.txt") else named.rsplit(".", 1)[0]
        if f"{stem}_djvu.txt" in texts:
            return f"{stem}_djvu.txt", None
    return texts[0], None


def _ids(r: dict) -> set:
    return set(r.get("genre_ids") or [])


def _one_reader(r: dict) -> bool:
    return testset.one_reader(r)


def _several_readers(r: dict) -> bool:
    return r["section_count"] > 0 and r["sections_without_reader"] == 0 and len(r["readers"]) > 1


def _gutenberg(r: dict) -> bool:
    return testset.gutenberg_number(r["url_text_source"]) is not None


def _kind_conditions(kind: str) -> list[tuple[str, Callable[[dict], bool]]]:
    """(the reason when failed, the test) for one kind, in order."""
    english = ("not English", lambda r: r["language"] == "English")
    link = ("no Project Gutenberg book link", _gutenberg)
    one = ("more than one reader", _one_reader)
    if kind == "play":
        return [english, link, one,
                ("no Plays genre", lambda r: bool(_ids(r) & PLAY_GENRES)),
                ("a poetry genre", lambda r: not _ids(r) & set(testset.POETRY_GENRES))]
    if kind == "poetry":
        return [english, link, one,
                ("no poetry collection genre", lambda r: bool(_ids(r) & set(POETRY_COLLECTION_GENRES))),
                ("a drama genre", lambda r: not _ids(r) & set(testset.DRAMA_GENRES))]
    if kind == "many_readers":
        return [english, link,
                ("one reader", lambda r: not _one_reader(r)),
                ("a section with no reader listed", _several_readers),
                ("a poetry genre", lambda r: not _ids(r) & set(testset.POETRY_GENRES)),
                ("a drama genre", lambda r: not _ids(r) & set(testset.DRAMA_GENRES)),
                ("a collection genre", lambda r: not _ids(r) & set(testset.COLLECTION_GENRES)),
                ("no fiction genre", lambda r: bool(_ids(r) & testset.FICTION_GENRES))]
    prose = [(None, lambda r: testset.form(r) == "prose")]  # reason worked out by _reason
    if kind == "portuguese":
        return [("not Portuguese", lambda r: r["language"] == "Portuguese"), link, one, *prose]
    if kind == "german_spanish":
        return [("not German or Spanish", lambda r: r["language"] in ("German", "Spanish")), link, one, *prose]
    if kind == "archive_scan":
        return [english,
                ("the text link is not an Internet Archive item", lambda r: archive_item(r["url_text_source"]) is not None),
                one, *prose]
    raise ExplorationError(f"unknown kind {kind}; kinds: {', '.join(KINDS)}")


# The name of each kind condition as a step (what is left after it), by its reason.
STEP_NAMES = {
    "not English": "English", "no Project Gutenberg book link": "Project Gutenberg book link",
    "more than one reader": "one reader", "one reader": "more than one reader",
    "a section with no reader listed": "every section with a reader", "no Plays genre": "a Plays genre",
    "a poetry genre": "no poetry genre", "a drama genre": "no drama genre",
    "no poetry collection genre": "a poetry collection genre", "a collection genre": "no collection genre",
    "no fiction genre": "a fiction genre", "not Portuguese": "Portuguese",
    "not German or Spanish": "German or Spanish",
    "the text link is not an Internet Archive item": "an Internet Archive text link", None: "prose",
}


def _reason(why: str | None, r: dict) -> str:
    if why is not None:
        return why
    f = testset.form(r)
    return "no genre given" if f == "no genre" else f"not prose: {f}"


def kind_reason(kind: str, r: dict) -> str | None:
    """The first condition of ``kind`` that ``r`` fails, or None. The common conditions, the
    catalog test of an only text and the Archive lookup are not part of this."""
    for why, test in _kind_conditions(kind):
        if not test(r):
            return _reason(why, r)
    return None


def test_set_reason(r: dict, test_works: set | None = None, work: dict | None = None) -> str | None:
    """"a test-set work" when ``r`` is one of the twenty listed recordings, links one of their
    texts, has a title containing a test title, or is the same work as one of them; else None."""
    if r["id"] in TEST_LIBRIVOX or r["id"] in NEXT_LIBRIVOX:
        return "a test-set work"
    if testset.gutenberg_number(r["url_text_source"]) in set(TEST_GUTENBERG) | set(NEXT_GUTENBERG):
        return "a test-set work"
    title = testset.stripped_title(r)
    if any(f" {t} " in f" {title} " for t in TEST_TITLES):
        return "a test-set work"
    if work is not None and test_works and work.get(r["id"]) in test_works:
        return "a test-set work"
    return None


def _common(downloads: dict, test_works: set, work: dict) -> list[tuple[str, Callable[[dict], str | None]]]:
    def length(r):
        if not r["seconds"]:
            return "no length given"
        return "longer than 5 hours" if r["seconds"] > MAX_SECONDS else None

    return [
        ("at most 5 hours", length),
        ("has an Archive download count", lambda r: None if r["ia_identifier"] in downloads else "no Archive download count"),
        ("not credited to Various", lambda r: "credited to Various" if testset.various(r) else None),
        ("not a test-set work", lambda r: test_set_reason(r, test_works, work)),
        ("not an opened work", lambda r: "an opened work" if testset.opened(r) else None),
    ]


def _entry(r: dict, downloads: dict) -> dict:
    return {
        "librivox_id": r["id"],
        "title": r["title"],
        "language": r["language"],
        "authors": [f"{a['first_name']} {a['last_name']}".strip() for a in r["authors"]],
        "translators": [f"{t['first_name']} {t['last_name']}".strip() for t in r["translators"]],
        "readers": [{"id": x["id"], "name": x["name"], "sections": x["sections"]} for x in r["readers"]],
        "seconds": r["seconds"],
        "sections": r["section_count"],
        "downloads": downloads.get(r["ia_identifier"]),
        "gutenberg_id": testset.gutenberg_number(r["url_text_source"]),
        "url_text_source": r["url_text_source"],
        "ia_identifier": r["ia_identifier"],
        "url_librivox": r["url_librivox"],
        "genres": r["genres"],
    }


def select(records: list[dict], downloads: dict[str, int], lookup: Callable[[str], dict]) -> dict:
    """The six, from catalog records and download counts. ``lookup(identifier)`` answers the
    Archive's metadata for the scan kind's candidates (an empty dict when there is no such item)."""
    records = sorted(records, key=lambda r: r["id"])
    work = testset.works_of(records)
    listed = set(TEST_LIBRIVOX) | set(NEXT_LIBRIVOX)
    test_works = {work[r["id"]] for r in records if r["id"] in listed}
    reasons: dict[str, str] = {}
    left = records
    steps = [{"name": "in the catalog copy", "left": len(records)}]
    for name, why in _common(downloads, test_works, work):
        keep = []
        for r in left:
            reason = why(r)
            if reason is None:
                keep.append(r)
            else:
                reasons[str(r["id"])] = reason
        left = keep
        steps.append({"name": name, "left": len(left)})

    gutenberg_works = {work[r["id"]] for r in records if _gutenberg(r)}
    order = lambda r: (-downloads.get(r["ia_identifier"], -1), r["id"])
    kinds, chosen, kind_reasons, taken = [], [], {}, set()
    for kind in KINDS:
        pool = list(left)
        kind_steps = [{"name": "the common conditions", "left": len(pool)}]
        out: dict[str, str] = {}
        for why, test in _kind_conditions(kind):
            keep = []
            for r in pool:
                if test(r):
                    keep.append(r)
                else:
                    out[str(r["id"])] = _reason(why, r)
            pool = keep
            kind_steps.append({"name": STEP_NAMES[why], "left": len(pool)})
        if kind == "archive_scan":
            keep = []
            for r in pool:
                if work[r["id"]] in gutenberg_works:
                    out[str(r["id"])] = "another recording of the work links a Gutenberg text"
                else:
                    keep.append(r)
            pool = keep
            kind_steps.append({"name": "no Gutenberg text of the work in the catalog", "left": len(pool)})
        pool = sorted((r for r in pool if r["id"] not in taken), key=order)
        entry = {"kind": kind, "steps": kind_steps, "candidates": [_entry(r, downloads) for r in pool[:10]],
                 "count": len(pool), "chosen": None}
        pick = None
        if kind == "archive_scan":
            entry["lookups"] = []
            for r in pool[:MAX_SCAN_LOOKUPS]:
                ident, named = archive_item(r["url_text_source"])
                name, why = ocr_file(lookup(ident) or {}, named)
                entry["lookups"].append({"librivox_id": r["id"], "identifier": ident, "ocr": name, "why": why})
                if name:
                    pick = {**_entry(r, downloads), "scan_identifier": ident, "ocr_file": name,
                            "ocr_url": ARCHIVE_DOWNLOAD.format(identifier=ident, name=name)}
                    break
        elif pool:
            pick = _entry(pool[0], downloads)
        if pick:
            entry["chosen"] = pick["librivox_id"]
            taken.add(pick["librivox_id"])
            chosen.append({"kind": kind, **pick})
        kinds.append(entry)
        kind_reasons[kind] = out
    return {"steps": steps, "kinds": kinds, "chosen": chosen, "reasons": reasons, "kind_reasons": kind_reasons}


# --- the commands run on each recording ---------------------------------------------------------

def _out_dir(date: str) -> Path:
    return paths.data_dir() / "exploration" / date


def commands(choice: dict, date: str) -> list[list[str]]:
    """The tool commands for one chosen recording, as arguments after the Python interpreter."""
    lid = int(choice["librivox_id"])
    if lid in TEST_LIBRIVOX or lid in NEXT_LIBRIVOX:
        raise ExplorationError(f"{lid} is a test-set recording; the exploration never touches it")
    if choice["kind"] == "archive_scan":
        return [["-m", "libretto_tools.exploration", "scan-text", "--catalog", date]]
    configs = ENGLISH_CONFIGS if choice["language"] == "English" else OTHER_CONFIGS
    out = [["-m", "libretto_tools.prepare", str(lid), "--config", c, "--method", m] for c, m in configs]
    timings = [f"{c}-{m}" for c, m in configs]
    out += [["-m", "libretto_tools.check", str(lid), "--timing", t] for t in timings]
    evidence = _out_dir(date) / "evidence"
    summary = ["-m", "libretto_tools.evidence", "summary", str(lid)]
    for t in timings:
        summary += ["--timing", t]
    out.append(summary + ["--json", str(evidence / f"{lid}.summary.json")])
    if ("tiny-phone", "C") in configs:
        out.append(["-m", "libretto_tools.evidence", "checked", str(lid), "--timing", "tiny-phone-C",
                    "--witness", "tiny-phone-A", "--json", str(evidence / f"{lid}.checked.json")])
    return out


def run(kind: str, date: str, dry_run: bool = False, say: Callable[[str], None] = print) -> int:
    doc = _read_selection(date)
    choice = next((c for c in doc["chosen"] if c["kind"] == kind), None)
    if choice is None:
        raise ExplorationError(f"no recording chosen for {kind}")
    logs = _out_dir(date) / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    worst = 0
    for n, args in enumerate(commands(choice, date)):
        say(" ".join(["python"] + args))
        if dry_run:
            continue
        name = f"{choice['librivox_id']}.{n:02d}.{args[1].rsplit('.', 1)[1]}.log"
        started = time.monotonic()
        with open(logs / name, "w", encoding="utf-8") as log:
            log.write(" ".join(["python"] + args) + "\n\n")
            log.flush()
            result = subprocess.run([sys.executable] + args, stdout=log, stderr=subprocess.STDOUT,
                                    cwd=paths.REPO_ROOT / "tools")
            log.write(f"\nexit {result.returncode} after {time.monotonic() - started:.1f} s\n")
        say(f"  exit {result.returncode} ({logs / name})")
        worst = worst or result.returncode
        if result.returncode and args[1] == "libretto_tools.prepare":
            say("  the preparation failed; the later steps of this configuration cannot run")
    return worst


# --- the scan's text ----------------------------------------------------------------------------

def scan_text(date: str, http=None, say: Callable[[str], None] = print) -> Path:
    """Fetch the chosen scan's OCR text into exploration/<date>/scan/<identifier>/ (once) and try
    the importer on it as it is. Writes import.json with what happened."""
    from . import prepare

    doc = _read_selection(date)
    choice = next((c for c in doc["chosen"] if c["kind"] == "archive_scan"), None)
    if choice is None:
        raise ExplorationError("no scan was chosen")
    folder = _out_dir(date) / "scan" / choice["scan_identifier"]
    source, meta_path = folder / "source.txt", folder / "source.json"
    meta = _read(meta_path)
    if not (source.exists() and meta and fetch.file_digests(source)["sha256"] == meta.get("sha256")):
        http = http or fetch.Http(timeout_s=300.0)
        response = http.open(choice["ocr_url"], {"User-Agent": fetch.USER_AGENT})
        if response.status != 200:
            raise ExplorationError(f"HTTP {response.status} for {choice['ocr_url']}")
        body = response.body
        folder.mkdir(parents=True, exist_ok=True)
        source.write_bytes(body)
        meta = {"format": 1, "url": choice["ocr_url"], "identifier": choice["scan_identifier"],
                "size": len(body), "sha256": hashlib.sha256(body).hexdigest(),
                "etag": fetch._header(response, "ETag"), "last_modified": fetch._header(response, "Last-Modified"),
                "fetched_at": fetch._now()}
        _write(meta_path, meta)
        say(f"fetched {choice['ocr_url']} ({len(body)} bytes)")
    else:
        say(f"cached  {source}")
    out = folder / "edition.json"
    result = {"format": 1, "source": meta, "importer": prepare.importer_version(), "imported": False, "error": None}
    try:
        prepare.run_importer(source, choice["ocr_url"], out, log=say)
        result["imported"] = True
        edition = _read(out) or {}
        result["edition"] = {k: len(edition.get(k) or []) for k in ("blocks", "chapters", "sentences", "words")}
        result["checks"] = edition.get("checks")
    except prepare.PrepareError as error:
        result["error"] = str(error)
    say(f"importer: {'imported' if result['imported'] else result['error']}")
    return _write(folder / "import.json", result)


# --- writing it down ----------------------------------------------------------------------------

def _read(path: Path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _write(path: Path, value) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    tmp.replace(path)
    return path


def archive_lookup(date: str, http=None, log: Callable[[str], None] = lambda s: None) -> Callable[[str], dict]:
    """The Archive's metadata answer for an identifier, kept under exploration/<date>/archive/ and
    asked at most once, politely (the fetch tool's client: its User-Agent and pause)."""
    folder = _out_dir(date) / "archive"
    state = {"http": http}

    def lookup(identifier: str) -> dict:
        path = folder / f"{identifier}.metadata.json"
        if path.exists():
            return json.loads(path.read_bytes() or b"{}")
        state["http"] = state["http"] or fetch.Http()
        url = ARCHIVE_METADATA.format(identifier=identifier)
        response = state["http"].open(url, {"User-Agent": fetch.USER_AGENT})
        if response.status != 200:
            raise ExplorationError(f"HTTP {response.status} for {url}")
        body = response.body
        folder.mkdir(parents=True, exist_ok=True)
        path.write_bytes(body)
        log(f"asked {url}")
        return json.loads(body or b"{}")

    return lookup


def check_test_set(copy: catalog.CatalogCopy) -> None:
    """Refuse a copy on which the test-set rule does not give the fixed test set: the exclusions
    above were written for the list of catalog copy 2026-11-30."""
    listed = testset.select(copy.records, copy.downloads)
    ten = tuple(w["librivox_id"] for w in listed["works"])
    if ten != TEST_LIBRIVOX or tuple(w["gutenberg_id"] for w in listed["works"]) != TEST_GUTENBERG \
            or tuple(w["librivox_id"] for w in listed["next"]) != NEXT_LIBRIVOX:
        raise ExplorationError(f"the test-set rule gives {ten} on this copy, not the fixed test set; "
                               "the exploration's exclusions were written for catalog copy 2026-11-30")


def build_selection(copy: catalog.CatalogCopy, lookup: Callable[[str], dict], verify: bool = True) -> dict:
    if verify:
        check_test_set(copy)
    result = select(copy.records, copy.downloads, lookup)
    return {
        "format": 1,
        "rule": {"version": RULE_VERSION, "text": __doc__, "max_seconds": MAX_SECONDS,
                 "max_scan_lookups": MAX_SCAN_LOOKUPS, "kinds": list(KINDS),
                 "test_librivox": list(TEST_LIBRIVOX), "test_gutenberg": list(TEST_GUTENBERG),
                 "test_titles": list(TEST_TITLES), "next_librivox": list(NEXT_LIBRIVOX),
                 "next_gutenberg": list(NEXT_GUTENBERG), "play_genres": sorted(PLAY_GENRES),
                 "poetry_collection_genres": POETRY_COLLECTION_GENRES},
        "catalog": {"date": copy.date, "manifest_sha256": copy.manifest_sha256, "records": len(copy.records),
                    "downloads_read_at": copy.downloads_read_at},
        **result,
    }


def write_selection(date: str, http=None, log: Callable[[str], None] = lambda s: None, verify: bool = True) -> Path:
    copy = catalog.load(catalog.catalog_dir(date))
    doc = build_selection(copy, archive_lookup(date, http, log), verify)
    return _write(_out_dir(date) / "exploration.json", doc)


def _read_selection(date: str) -> dict:
    doc = _read(_out_dir(date) / "exploration.json")
    if doc is None:
        raise ExplorationError(f"no exploration/{date}/exploration.json; run `select` first")
    return doc


def _hours(seconds) -> str:
    if not seconds:
        return "?"
    return f"{seconds // 3600}:{seconds % 3600 // 60:02d}"


def _cell(text) -> str:
    return str(text).replace("|", "\\|")


def _readers(c: dict) -> str:
    if len(c["readers"]) == 1:
        return c["readers"][0]["name"]
    return f"{len(c['readers'])} readers"


def markdown(doc: dict) -> str:
    lines = ["| Kind | LibriVox | Title | Author | Language | Readers | Length | Downloads | Text |",
             "|---|---|---|---|---|---|---|---|---|"]
    for c in doc["chosen"]:
        author = "; ".join(c["authors"])
        if c["translators"]:
            author += f" (tr. {'; '.join(c['translators'])})"
        text = f"Gutenberg {c['gutenberg_id']}" if c.get("gutenberg_id") else f"Archive scan {c.get('scan_identifier')}"
        lines.append(f"| {c['kind']} | {c['librivox_id']} | {_cell(c['title'])} | {_cell(author)} | {c['language']} | "
                     f"{_cell(_readers(c))} | {_hours(c['seconds'])} | {c['downloads']:,} | {_cell(text)} |")
    lines += ["", "| Common condition | Recordings left |", "|---|---|"]
    lines += [f"| {s['name']} | {s['left']:,} |" for s in doc["steps"]]
    for k in doc["kinds"]:
        lines += ["", f"**{k['kind']}**: " + "; ".join(f"{s['name']} {s['left']:,}" for s in k["steps"][1:])
                  + f". Next in order: " + (", ".join(f"{c['librivox_id']} *{_cell(c['title'])}*"
                                                       for c in k["candidates"][1:4]) or "none") + "."]
        for l in k.get("lookups") or []:
            lines.append(f"- {l['librivox_id']} ({l['identifier']}): " + (f"OCR text {l['ocr']}" if l["ocr"] else l["why"]))
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.exploration", description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="what", required=True)
    for name in ("select", "markdown", "commands", "run", "scan-text"):
        p = sub.add_parser(name)
        p.add_argument("--catalog")
        if name == "run":
            p.add_argument("kind", choices=KINDS)
            p.add_argument("--dry-run", action="store_true")
    args = parser.parse_args(argv)
    log = lambda s: print(s, file=sys.stderr)
    try:
        date = args.catalog or catalog.latest_date()
        if args.what == "select":
            print(write_selection(date, log=log))
        elif args.what == "markdown":
            print(markdown(_read_selection(date)))
        elif args.what == "commands":
            for c in _read_selection(date)["chosen"]:
                print(f"# {c['kind']}: {c['librivox_id']} {c['title']}")
                for args_ in commands(c, date):
                    print(" ".join(["python"] + args_))
        elif args.what == "run":
            return run(args.kind, date, args.dry_run)
        else:
            print(scan_text(date))
    except (catalog.CatalogError, ExplorationError, fetch.FetchError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
