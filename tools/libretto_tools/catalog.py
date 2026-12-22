"""Keep a dated copy of the LibriVox catalog and of the Internet Archive's download counts.

    python -m libretto_tools.catalog librivox [--date YYYY-MM-DD] [--page-size 100] [--pause 3]
    python -m libretto_tools.catalog downloads [--date YYYY-MM-DD] [--pause 3]
    python -m libretto_tools.catalog summary [--date YYYY-MM-DD]

Everything goes under `catalog/<date>/` in the data directory:

    manifest.json                 every request: address, times, status, size and SHA-256 of the answer
    manifest.json.lock            empty; held while either copy saves its part of the manifest
    librivox/offset-NNNNNN.json   the catalog service's answers, byte for byte
    archive/scrape-NNN.json       the Archive's scrape service over the `librivoxaudio` collection

The catalog service is asked for `extended=1` (the only way to get sections, readers, genres,
translators and the Archive link; `fields=` can only remove fields from that answer) at most 500
recordings a request, in its own order (project id, ascending), with a pause between requests and the
tools' User-Agent. A page with fewer records than asked for, or the service's "could not be found"
answer (HTTP 404 with a JSON `error` saying so), ends the listing; any other 404 is retried like any
other error and, if it persists, leaves the copy incomplete for the next run. A copy marked complete
on a 404 of another kind (as copies made before that rule were) is treated as incomplete from that
page: `load` refuses it and the next copy run resumes there. An answer already on disk and in the manifest is never asked for again, so
an interrupted copy resumes where it stopped. A copy is read only through `load`, which checks every
file against the SHA-256 the manifest states and refuses an incomplete copy.
"""
from __future__ import annotations

import argparse
import datetime as dt
import fcntl
import hashlib
import json
import os
import sys
import tempfile
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Callable
from urllib.parse import urlencode, urlparse

from . import fetch, paths

LIBRIVOX_FEED = "https://librivox.org/api/feed/audiobooks/"
ARCHIVE_SCRAPE = "https://archive.org/services/search/v1/scrape"
ARCHIVE_COLLECTION = "librivoxaudio"
ARCHIVE_FIELDS = "identifier,downloads,month,week,publicdate,title,language"
MAX_PAGE = 500
PAGE_SIZE = 100
SCRAPE_COUNT = 10_000
PAUSE_S = 3.0


class CatalogError(Exception):
    pass


def catalog_dir(date: str) -> Path:
    return paths.data_dir() / "catalog" / date


def librivox_page_url(offset: int, limit: int) -> str:
    return LIBRIVOX_FEED + "?" + urlencode({"format": "json", "extended": 1, "coverart": 1, "limit": limit, "offset": offset})


def scrape_url(count: int, cursor: str | None = None) -> str:
    query = {"q": f"collection:{ARCHIVE_COLLECTION}", "fields": ARCHIVE_FIELDS, "count": count}
    if cursor:
        query["cursor"] = cursor
    return ARCHIVE_SCRAPE + "?" + urlencode(query)


# --- the manifest -------------------------------------------------------------------------------

def _now() -> str:
    return dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _write_bytes(path: Path, body: bytes) -> None:
    """Replaces `path` at once, through a temporary file of its own (two writers never share one)."""
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=path.parent, prefix=path.name + ".", suffix=".tmp")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(body)
        os.replace(tmp, path)
    except BaseException:
        Path(tmp).unlink(missing_ok=True)
        raise


def _manifest_bytes(manifest: dict) -> bytes:
    return (json.dumps(manifest, indent=2, ensure_ascii=False) + "\n").encode("utf-8")


def _read_manifest(folder: Path, date: str) -> dict:
    path = folder / "manifest.json"
    if path.exists():
        return json.loads(path.read_text(encoding="utf-8"))
    return {"format": 1, "date": date, "user_agent": fetch.USER_AGENT}


def _save_part(folder: Path, date: str, name: str, part: dict) -> None:
    """Write one part of the manifest, keeping the other as it is on disk now, so the two copies can
    run at the same time: the whole read, change and write holds an exclusive lock on
    `manifest.json.lock`, so two processes saving at once take turns."""
    folder.mkdir(parents=True, exist_ok=True)
    with open(folder / "manifest.json.lock", "a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        try:
            manifest = _read_manifest(folder, date)
            manifest[name] = part
            _write_bytes(folder / "manifest.json", _manifest_bytes(manifest))
        finally:
            fcntl.flock(lock, fcntl.LOCK_UN)


def _kept(folder: Path, entry: dict) -> bool:
    path = folder / entry["path"]
    return path.exists() and hashlib.sha256(path.read_bytes()).hexdigest() == entry["sha256"]


def end_of_list(body: bytes) -> bool:
    """The catalog service's own answer past the last recording: HTTP 404 with a JSON object whose
    `error` says the audiobooks "could not be found". Any other 404 (a proxy's or a web server's page)
    is an error like any other."""
    try:
        answer = json.loads(body)
    except (ValueError, UnicodeDecodeError):
        return False
    error = answer.get("error") if isinstance(answer, dict) else None
    return isinstance(error, str) and "could not be found" in error.lower()


def _rests_on(folder: Path, pages: list[dict], index: int) -> bool:
    """Whether the listing can rest on page `index`: an answer of 200, or, as its last page only, the
    service's own end of the list. A copy made before that rule (#20) may have been marked complete on
    a proxy's or web server's 404; such a page is where the listing really stopped (#134)."""
    entry = pages[index]
    if entry["status"] == 200:
        return True
    return index == len(pages) - 1 and end_of_list((folder / entry["path"]).read_bytes())


def _ask(http, url: str, part: dict, retries: int, backoff_s: float, log, sleep,
         final_404=lambda body: False) -> tuple[dict, bytes]:
    """One request, retried on an answer other than 200 or a 404 that `final_404` accepts. Returns the
    manifest entry and body."""
    for attempt in range(retries + 1):
        requested = _now()
        start = time.monotonic()
        response = http.open(url, {"User-Agent": fetch.USER_AGENT})
        body = response.body
        entry = {"url": url, "requested_at": requested, "received_at": _now(),
                 "elapsed_ms": round((time.monotonic() - start) * 1000), "status": response.status,
                 "size": len(body), "sha256": hashlib.sha256(body).hexdigest()}
        if response.status == 200 or (response.status == 404 and final_404(body)):
            return entry, body
        part.setdefault("errors", []).append(entry)
        log(f"HTTP {response.status} for {url} (attempt {attempt + 1} of {retries + 1})")
        if attempt < retries:
            sleep(backoff_s * 2 ** attempt)
    raise CatalogError(f"HTTP {response.status} for {url} after {retries + 1} attempts")


# --- the LibriVox catalog -----------------------------------------------------------------------

def copy_librivox(date: str, http=None, page_size: int = PAGE_SIZE, pause_s: float = PAUSE_S,
                  retries: int = 3, backoff_s: float = 30.0, log: Callable[[str], None] = lambda s: None,
                  sleep: Callable[[float], None] | None = None) -> Path:
    """Page through the catalog service into catalog/<date>/librivox/, resuming what is there.
    `pause_s` is waited after each whole answer has been read, before the next request."""
    if not 1 <= page_size <= MAX_PAGE:
        raise CatalogError(f"the catalog service allows at most {MAX_PAGE} recordings a request")
    sleep = sleep or time.sleep
    folder = catalog_dir(date)
    manifest = _read_manifest(folder, date)
    part = manifest.setdefault("librivox", {"page_size": page_size, "complete": False, "records": 0, "pages": []})
    if part["page_size"] != page_size:
        raise CatalogError(f"this copy was made with page size {part['page_size']}, not {page_size}")
    # Keep the pages that are on disk and intact, in order, up to one the listing cannot rest on (a
    # non-200 answer that is not the service's end of the list); ask again from the first that is not.
    good = []
    for index, entry in enumerate(part["pages"]):
        if not _kept(folder, entry) or not _rests_on(folder, part["pages"], index):
            break
        good.append(entry)
    if part["complete"] and len(good) == len(part["pages"]):
        log(f"complete: {part['records']} records in {len(part['pages'])} requests")
        return folder
    if part["complete"]:
        log(f"marked complete, but {part['pages'][len(good)]['path']} is missing, changed or not the service's "
            "end of the list: resuming there")
    part["pages"], part["complete"] = good, False
    # The pause is kept here, after the whole answer has been read and stored.
    http = http or fetch.Http(pause_s=0, timeout_s=300.0)
    offset = len(good) * page_size
    first = True
    try:
        while True:
            url = librivox_page_url(offset, page_size)
            if not first:
                sleep(pause_s)
            first = False
            entry, body = _ask(http, url, part, retries, backoff_s, log, sleep, final_404=end_of_list)
            if entry["status"] == 200:
                try:
                    books = json.loads(body)["books"]
                except (ValueError, KeyError, TypeError) as error:
                    raise CatalogError(f"not a catalog answer from {url}: {error}") from None
                entry["records"] = len(books)
            else:
                entry["records"] = 0
            entry["path"] = f"librivox/offset-{offset:06d}.json"
            _write_bytes(folder / entry["path"], body)
            part["pages"].append(entry)
            part["records"] = sum(p["records"] for p in part["pages"])
            log(f"offset {offset}: {entry['records']} records, {entry['size']} bytes, {entry['elapsed_ms']} ms")
            if entry["records"] < page_size:
                part["complete"] = True
                break
            _save_part(folder, date, "librivox", part)
            offset += page_size
    finally:
        _save_part(folder, date, "librivox", part)
    return folder


# --- Internet Archive download counts -----------------------------------------------------------

def copy_downloads(date: str, http=None, count: int = SCRAPE_COUNT, pause_s: float = PAUSE_S, retries: int = 3,
                   backoff_s: float = 30.0, log: Callable[[str], None] = lambda s: None,
                   sleep: Callable[[float], None] | None = None) -> Path:
    """Read the download count of every item in the Archive's LibriVox collection, by its scrape
    service (a cursor over the whole collection, `count` items a request)."""
    sleep = sleep or time.sleep
    folder = catalog_dir(date)
    manifest = _read_manifest(folder, date)
    part = manifest.get("archive")
    if part and part["complete"] and all(_kept(folder, p) for p in part["pages"]):
        log(f"complete: {part['items']} items in {len(part['pages'])} requests")
        return folder
    # A cursor is only good for a short while, so an unfinished read starts again from the beginning.
    part = manifest["archive"] = {"collection": ARCHIVE_COLLECTION, "fields": ARCHIVE_FIELDS, "count": count,
                                  "complete": False, "items": 0, "total": None, "read_at": None, "pages": []}
    http = http or fetch.Http(pause_s=0, timeout_s=300.0)
    cursor = None
    try:
        while True:
            url = scrape_url(count, cursor)
            if cursor:
                sleep(pause_s)
            entry, body = _ask(http, url, part, retries, backoff_s, log, sleep)
            if entry["status"] != 200:
                raise CatalogError(f"HTTP {entry['status']} for {url}")
            try:
                answer = json.loads(body)
                got = answer["items"]
            except (ValueError, KeyError, TypeError) as error:
                raise CatalogError(f"not a scrape answer from {url}: {error}") from None
            entry["items"] = len(got)
            entry["total"] = answer.get("total")
            entry["path"] = f"archive/scrape-{len(part['pages']):03d}.json"
            _write_bytes(folder / entry["path"], body)
            part["pages"].append(entry)
            part["read_at"] = part["read_at"] or entry["requested_at"]
            part["items"] = sum(p["items"] for p in part["pages"])
            # The service's `total` counts the items from the cursor on, so the first answer's is the collection's.
            if part["total"] is None:
                part["total"] = answer.get("total")
            log(f"scrape {len(part['pages'])}: {len(got)} items, {entry['size']} bytes")
            cursor = answer.get("cursor")
            if not cursor or not got:
                part["complete"] = True
                break
    finally:
        _save_part(folder, date, "archive", part)
    return folder


# --- reading a copy -----------------------------------------------------------------------------

def _int(value) -> int | None:
    try:
        return int(str(value).strip())
    except (TypeError, ValueError):
        return None


def _clean(value) -> str:
    return " ".join(str(value or "").split())


def _person(p: dict) -> dict:
    return {"id": _int(p.get("id")), "first_name": _clean(p.get("first_name")), "last_name": _clean(p.get("last_name")),
            "dob": _clean(p.get("dob")), "dod": _clean(p.get("dod"))}


def _identifier_from(url: str, part: str) -> str | None:
    bits = [b for b in urlparse(url or "").path.split("/") if b]
    if len(bits) >= 2 and bits[0] == part:
        return bits[1]
    return None


def normalise(raw: dict) -> dict:
    """One catalog record in the form the selection reads. Nothing is dropped from the raw answer;
    this only gathers what the rules use."""
    sections = raw.get("sections") or []
    readers: dict[int, dict] = {}
    without = 0
    for s in sections:
        ids = []
        for r in s.get("readers") or []:
            rid = _int(r.get("reader_id"))
            if rid is None or rid in ids:
                continue
            ids.append(rid)
            entry = readers.setdefault(rid, {"id": rid, "name": _clean(r.get("display_name")), "sections": 0})
            entry["sections"] += 1
        if not ids:
            without += 1
    ia = _identifier_from(raw.get("url_iarchive", ""), "details")
    if ia is None:
        from_files = [_identifier_from(s.get("listen_url", ""), "download") for s in sections]
        from_files = [i for i in from_files if i]
        ia = from_files[0] if from_files else None
    return {
        "id": int(raw["id"]),
        "title": _clean(raw.get("title")),
        "language": _clean(raw.get("language")),
        "authors": [_person(a) for a in raw.get("authors") or []],
        "translators": [_person(t) for t in raw.get("translators") or []],
        "genres": [_clean(g.get("name")) for g in raw.get("genres") or []],
        "genre_ids": [_int(g.get("id")) for g in raw.get("genres") or []],
        "seconds": _int(raw.get("totaltimesecs")),
        "url_text_source": _clean(raw.get("url_text_source")),
        "ia_identifier": ia,
        "url_librivox": _clean(raw.get("url_librivox")),
        "copyright_year": _clean(raw.get("copyright_year")),
        "num_sections": _int(raw.get("num_sections")),
        "section_count": len(sections),
        "readers": [readers[k] for k in sorted(readers)],
        "sections_without_reader": without,
    }


@dataclass
class CatalogCopy:
    folder: Path
    date: str
    manifest_sha256: str
    manifest: dict
    records: list[dict]
    downloads: dict[str, int]
    archive_items: dict[str, dict] = field(default_factory=dict)
    # The catalog service's records as it gave them, in the same order as `records`.
    raw_records: list[dict] = field(default_factory=list)

    @property
    def downloads_read_at(self) -> str:
        return self.manifest["archive"]["read_at"]


def load(folder: Path | str) -> CatalogCopy:
    """Read a complete copy, checking every file against the manifest."""
    folder = Path(folder)
    manifest_path = folder / "manifest.json"
    if not manifest_path.exists():
        raise CatalogError(f"no manifest in {folder}")
    manifest_bytes = manifest_path.read_bytes()
    manifest = json.loads(manifest_bytes)
    for name in ("librivox", "archive"):
        if not (manifest.get(name) or {}).get("complete"):
            raise CatalogError(f"the {name} part of {folder} is incomplete; run the copy again")

    def body(entry: dict) -> bytes:
        data = (folder / entry["path"]).read_bytes()
        if hashlib.sha256(data).hexdigest() != entry["sha256"]:
            raise CatalogError(f"{entry['path']} does not have the SHA-256 the manifest states")
        return data

    records, raws, last = [], [], None
    pages = manifest["librivox"]["pages"]
    for index, entry in enumerate(pages):
        data = body(entry)
        if not _rests_on(folder, pages, index):
            raise CatalogError(
                f"{entry['path']} is an HTTP {entry['status']} answer that is not the catalog service's end of the "
                f"list, so the listing stopped short there (a copy made before that check); run "
                f"`catalog librivox --date {manifest.get('date')} --page-size {manifest['librivox'].get('page_size')}` "
                "again to resume from it")
        if entry["status"] != 200:
            continue
        for raw in json.loads(data)["books"]:
            rec = normalise(raw)
            if last is not None and rec["id"] <= last:
                raise CatalogError(f"record {rec['id']} after {last}: the listing is out of order or repeats")
            last = rec["id"]
            records.append(rec)
            raws.append(raw)
    downloads, items = {}, {}
    for entry in manifest["archive"]["pages"]:
        for item in json.loads(body(entry))["items"]:
            ident = item.get("identifier")
            if ident is None:
                continue
            items[ident] = item
            downloads[ident] = _int(item.get("downloads")) or 0
    return CatalogCopy(folder, manifest["date"], hashlib.sha256(manifest_bytes).hexdigest(), manifest,
                       records, downloads, items, raws)


def latest_date() -> str:
    folders = sorted(p.name for p in (paths.data_dir() / "catalog").glob("????-??-??") if (p / "manifest.json").exists())
    if not folders:
        raise CatalogError("no catalog copy in the data directory; run `catalog librivox` first")
    return folders[-1]


def summary(copy: CatalogCopy) -> dict:
    lv, ia = copy.manifest["librivox"], copy.manifest["archive"]

    def span(pages):
        return pages[0]["requested_at"], pages[-1]["received_at"]

    return {
        "date": copy.date, "manifest_sha256": copy.manifest_sha256,
        "librivox": {"records": len(copy.records), "requests": len(lv["pages"]), "page_size": lv["page_size"],
                     "bytes": sum(p["size"] for p in lv["pages"]), "span": span(lv["pages"]),
                     "errors": len(lv.get("errors", []))},
        "archive": {"items": len(copy.downloads), "total_stated": ia["total"], "requests": len(ia["pages"]),
                    "read_at": ia["read_at"], "bytes": sum(p["size"] for p in ia["pages"])},
        "recordings_without_archive_count": sum(1 for r in copy.records if r["ia_identifier"] not in copy.downloads),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.catalog", description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="what", required=True)
    today = dt.datetime.now(dt.timezone.utc).date().isoformat()
    lv = sub.add_parser("librivox", help="copy the LibriVox catalog")
    lv.add_argument("--date", default=today)
    lv.add_argument("--page-size", type=int, default=PAGE_SIZE)
    lv.add_argument("--pause", type=float, default=PAUSE_S)
    ia = sub.add_parser("downloads", help="copy the Internet Archive download counts")
    ia.add_argument("--date", default=today)
    ia.add_argument("--pause", type=float, default=PAUSE_S)
    sm = sub.add_parser("summary", help="check a copy and say what is in it")
    sm.add_argument("--date")
    args = parser.parse_args(argv)
    log = lambda s: print(s, file=sys.stderr)
    try:
        if args.what == "librivox":
            print(copy_librivox(args.date, page_size=args.page_size, pause_s=args.pause, log=log))
        elif args.what == "downloads":
            print(copy_downloads(args.date, pause_s=args.pause, log=log))
        else:
            print(json.dumps(summary(load(catalog_dir(args.date or latest_date()))), indent=2))
    except CatalogError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
