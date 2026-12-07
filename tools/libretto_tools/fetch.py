"""Fetch a LibriVox recording, a Project Gutenberg text, or a speech model, recording every input.

    python -m libretto_tools.fetch recording <librivox_id> [--first-file]
                                                             -> recordings/<id>/recording.json and audio/
    python -m libretto_tools.fetch text <gutenberg_id>       -> texts/<id>/source.txt and source.json
                                                                (from the first of MIRRORS that serves it in time)
    python -m libretto_tools.fetch model <tiny|base>         -> models/ggml-<id>.bin

Audio files are the ones LibriVox's `listen_url` names. Their size, SHA-1 and MD5 must equal what the
Internet Archive's metadata service states; any difference is an error. Downloads resume from a
`.part` file, and a file whose checksums already match is never downloaded again.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Callable, Iterator
from urllib.parse import urlparse

from . import paths

USER_AGENT = "libretto-phase0/0.1"
PAUSE_S = 1.0
# Project Gutenberg mirrors, tried in this order; never gutenberg.org itself. Each was checked on
# 2026-11-30 to serve book 40745 (40745-0.txt) with the SHA-256 recorded when it was first fetched
# (abd682b5...5165) and the same Last-Modified; aleph.pglaf.org, the first mirror used, served it at
# about 1.7 KB/s that day and is last. A mirror that does not answer, answers with an error, or does not
# deliver the whole file within TEXT_TIME_LIMIT_S is passed over for the next.
MIRRORS = (
    "https://mirrors.xmission.com/gutenberg",
    "https://mirror.csclub.uwaterloo.ca/gutenberg",
    "https://www.mirrorservice.org/sites/ftp.ibiblio.org/pub/docs/books/gutenberg",
    "https://aleph.pglaf.org",
)
TEXT_TIME_LIMIT_S = 60.0
LIBRIVOX_API = "https://librivox.org/api/feed/audiobooks/?id={id}&format=json&extended=1"
ARCHIVE_METADATA = "https://archive.org/metadata/{identifier}"
MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-{id}.bin"

# The multilingual models DistillPod's phone uses.
MODELS = {
    "tiny": {"size": 77_691_713, "sha256": "be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21"},
    "base": {"size": 147_951_465, "sha256": "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe"},
}


class FetchError(Exception):
    pass


class ChecksumMismatch(FetchError):
    pass


class IncompleteBody(FetchError, OSError):
    """The connection closed before the body was as long as its Content-Length said. Python's
    `http.client` returns an empty read in that case instead of raising, so it is checked here. An
    OSError too, so that `fetch_text` treats it like any other failed transfer and tries the next mirror."""


# --- HTTP ---------------------------------------------------------------------------------------

class _Response:
    def __init__(self, status: int, headers: dict[str, str], raw, done=None, url: str | None = None):
        self.status = status
        self.headers = headers
        self._raw = raw
        self._done = done
        self.url = url  # the address that answered, after any redirect

    def _finished(self) -> None:
        if self._done:
            self._done()

    @property
    def body(self) -> bytes:
        data = self._raw.read() if self._raw else b""
        self._finished()
        return data

    def iter_chunks(self, size: int = 1 << 16) -> Iterator[bytes]:
        """The body in pieces; IncompleteBody at the end if it is shorter than its Content-Length."""
        if not self._raw:
            return
        announced = _header(self, "Content-Length")
        announced = int(announced) if announced and announced.strip().isdigit() else None
        received = 0
        try:
            while chunk := self._raw.read(size):
                received += len(chunk)
                yield chunk
        finally:
            self._finished()
        if announced is not None and received != announced:
            raise IncompleteBody(f"the answer was cut short: {received} of the {announced} bytes announced")


class RedirectRefused(FetchError, OSError):
    """A redirect the tools must not follow. An OSError too, so that `fetch_text` passes over the mirror."""


def forbidden_host(host: str | None) -> bool:
    """gutenberg.org itself, which the tools never ask (CLAUDE.md); its mirrors are elsewhere."""
    host = (host or "").lower().rstrip(".")
    return host == "gutenberg.org" or host.endswith(".gutenberg.org")


_PLAIN_HOST = re.compile(r"[A-Za-z0-9.:-]*")


def refusal(url: str, previous: str | None = None) -> str | None:
    """Why the tools must not ask `url` (reached by a redirect from `previous`), or None. Every client of
    the tools asks this before each request and each redirect.

    The host is judged as written only when that is how the transport will read it: urllib.request
    unquotes `%67utenberg.org` to `gutenberg.org` before it connects, and the IDNA codec reads `。` as a
    dot, so a host name with an escape or a character outside plain ASCII letters, digits, dots, hyphens
    (and an IPv6 address's colons) is refused."""
    target = urlparse(url)
    if target.scheme not in ("http", "https"):
        return f"only http and https are followed, not {url}"
    if not _PLAIN_HOST.fullmatch(target.hostname or ""):
        return f"the host name of {url} is written with escapes or characters outside plain ASCII"
    if forbidden_host(target.hostname):
        return f"{target.hostname} is gutenberg.org itself, which the tools never ask"
    if previous and urlparse(previous).scheme == "https" and target.scheme == "http":
        return f"a redirect from https to plain http is not followed ({url})"
    return None


class _CheckedRedirects(urllib.request.HTTPRedirectHandler):
    """Checks every hop before it is asked for, and makes it wait the client's pause like any request."""

    def __init__(self, client: "Http"):
        self.client = client

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        why = refusal(newurl, req.full_url)
        if why:
            fp.close()
            raise RedirectRefused(f"redirect from {req.full_url} refused: {why}")
        new = super().redirect_request(req, fp, code, msg, headers, newurl)
        if new is not None and self.client.pause_s > 0:
            time.sleep(self.client.pause_s)
        return new


class Http:
    """A polite client: fixed User-Agent, a pause between requests, redirects followed after a check.

    The pause is counted from the end of the previous answer: from its last byte when the body was
    read, otherwise from its headers. A large answer can stream for many seconds after its headers,
    and counting from them would send the next request with no gap at all. A redirect is a request
    too: it waits the pause, and it is followed only to http or https, never from https down to http,
    and never to gutenberg.org itself; the response's `url` is the address that finally answered."""

    def __init__(self, pause_s: float = PAUSE_S, timeout_s: float = 60.0):
        self.pause_s = pause_s
        self.timeout_s = timeout_s
        self._last = 0.0
        self._opener = urllib.request.build_opener(_CheckedRedirects(self))

    def open(self, url: str, headers: dict[str, str] | None = None) -> _Response:
        why = refusal(url)
        if why:
            raise RedirectRefused(f"refused: {why}")
        wait = self._last + self.pause_s - time.monotonic()
        if wait > 0:
            time.sleep(wait)
        request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, **(headers or {})})
        try:
            raw = self._opener.open(request, timeout=self.timeout_s)
            status = raw.status
        except urllib.error.HTTPError as error:
            raw, status = error, error.code
        finally:
            self._last = time.monotonic()
        served = raw.geturl() if hasattr(raw, "geturl") else url
        return _Response(status, dict(raw.headers.items()), raw, done=self._mark, url=served or url)

    def _mark(self) -> None:
        self._last = time.monotonic()


def _header(response, name: str) -> str | None:
    for key, value in response.headers.items():
        if key.lower() == name.lower():
            return value
    return None


def _now() -> str:
    return dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _write_json(path: Path, value) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    os.replace(tmp, path)


def _with_ua(http, url: str, headers: dict[str, str] | None = None):
    return http.open(url, {"User-Agent": USER_AGENT, **(headers or {})})


def _get(http, url: str) -> bytes:
    response = _with_ua(http, url)
    if response.status != 200:
        raise FetchError(f"HTTP {response.status} for {url}")
    return response.body


# --- LibriVox and the Internet Archive ----------------------------------------------------------

def split_listen_url(url: str) -> tuple[str, str]:
    """`https://www.archive.org/download/<identifier>/<name>` -> (identifier, name)."""
    parts = urlparse(url).path.split("/")
    if len(parts) != 4 or parts[1] != "download" or not parts[2] or not parts[3]:
        raise FetchError(f"not an Internet Archive download address: {url}")
    return parts[2], parts[3]


_SECTION_NUMBER = re.compile(r"[0-9]+")


def section_number(section: dict) -> int | None:
    """A section's `section_number` as a whole number: ASCII digits, spaces around them allowed; None
    when there is none to read. (`str.isdigit` is not the test: it is true for `²`, which `int` refuses.)"""
    value = section.get("section_number")
    text = "" if value is None or isinstance(value, bool) else str(value).strip()
    return int(text) if _SECTION_NUMBER.fullmatch(text) else None


def section_order(sections: list) -> list:
    """A recording's sections in listening order, the one rule the fetcher and the catalog builder share:
    by `section_number`; sections with the same number keep LibriVox's order; sections without a
    readable number (`section_number`) come last, in LibriVox's order."""
    def key(section):
        number = section_number(section)
        return (0, number) if number is not None else (1, 0)
    return sorted(sections, key=key)


def parse_librivox(response: dict) -> dict:
    books = response.get("books") or []
    if len(books) != 1:
        raise FetchError(f"expected one book from LibriVox, got {len(books)}")
    book = books[0]
    sections = section_order(book.get("sections") or [])
    if not sections:
        raise FetchError("the LibriVox record lists no sections")
    # LibriVox's own count is not reliable: recording 16158 states 6 sections and lists 4, and the
    # Internet Archive has 4 files. The listed sections are what gets fetched; the stated count is
    # kept on record so a difference can be seen.
    stated = book.get("num_sections")
    stated = int(stated) if str(stated or "").isdigit() else None
    files, identifiers = [], set()
    for index, section in enumerate(sections):
        number = section_number(section)
        if number is None:
            # recording.json gives each file its section number as a whole number (docs/formats.md section 2)
            raise FetchError(f"the section {section.get('title', '')!r} has no readable section number "
                             f"(section_number is {section.get('section_number')!r}): the record cannot be put "
                             "in listening order")
        if not section.get("listen_url"):
            # a project still in progress lists its sections before their audio exists (22985)
            raise FetchError(f"section {number} has no audio address (listen_url is "
                             f"{section.get('listen_url')!r}): the recording is not published yet")
        identifier, name = split_listen_url(section["listen_url"])
        identifiers.add(identifier)
        files.append({
            "index": index,
            "name": name,
            "url": section["listen_url"],
            "section_number": number,
            "section_title": section.get("title", ""),
            "readers": [r.get("display_name", "") for r in section.get("readers") or []],
            "playtime_s": int(section["playtime"]) if str(section.get("playtime", "")).isdigit() else None,
        })
    if len(identifiers) != 1:
        raise FetchError(f"sections come from more than one Archive identifier: {sorted(identifiers)}")
    return {
        "librivox_id": int(book["id"]),
        "title": book.get("title", ""),
        "language": book.get("language", ""),
        "url_text_source": book.get("url_text_source", ""),
        "url_iarchive": book.get("url_iarchive", ""),
        "ia_identifier": identifiers.pop(),
        "librivox_num_sections": stated,
        "files": files,
    }


def parse_archive(response: dict) -> dict[str, dict]:
    out = {}
    for f in response.get("files") or []:
        entry = {"source": f.get("source"), "length": f.get("length"), "format": f.get("format")}
        if "size" in f:
            entry["size"] = int(f["size"])
        for key in ("md5", "sha1"):
            if key in f:
                entry[key] = f[key].lower()
        out[f["name"]] = entry
    return out


# --- checksums and downloads --------------------------------------------------------------------

def file_digests(path: Path) -> dict:
    sha1, md5, sha256, size = hashlib.sha1(), hashlib.md5(), hashlib.sha256(), 0
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            sha1.update(chunk)
            md5.update(chunk)
            sha256.update(chunk)
            size += len(chunk)
    return {"size": size, "sha1": sha1.hexdigest(), "md5": md5.hexdigest(), "sha256": sha256.hexdigest()}


def verify(digests: dict, expected: dict, name: str, fields=("size", "sha1", "md5")) -> None:
    """Raise ChecksumMismatch unless every field in `fields` is stated and equal."""
    for field in fields:
        if field not in expected:
            raise ChecksumMismatch(f"{name}: the metadata states no {field}")
        if digests[field] != expected[field]:
            raise ChecksumMismatch(f"{name}: {field} is {digests[field]}, the metadata says {expected[field]}")


def _sidecar(dest: Path) -> Path:
    return dest.with_name(dest.name + ".headers.json")


def _matches(dest: Path, expected: dict, fields) -> dict | None:
    if not dest.exists():
        return None
    digests = file_digests(dest)
    try:
        verify(digests, expected, dest.name, fields)
    except ChecksumMismatch:
        return None
    return digests


def download(http, url: str, dest: Path, expected: dict, fields=("size", "sha1", "md5"),
             log: Callable[[str], None] = lambda s: None) -> dict:
    """Download `url` to `dest` unless it is already there with the expected checksums.

    Resumes from `<dest>.part` with a Range request. Returns the digests plus the `etag` and
    `last_modified` headers of the response that delivered the file (kept in a sidecar file, so a
    cached file still reports them)."""
    dest.parent.mkdir(parents=True, exist_ok=True)
    digests = _matches(dest, expected, fields)
    if digests is not None:
        headers = json.loads(_sidecar(dest).read_text()) if _sidecar(dest).exists() else {}
        log(f"cached  {dest.name}")
        return {**digests, "etag": headers.get("etag"), "last_modified": headers.get("last_modified"), "downloaded": False}

    part = dest.with_name(dest.name + ".part")
    have = part.stat().st_size if part.exists() else 0
    if "size" in expected and have > expected["size"]:
        part.unlink()
        have = 0
    response = _with_ua(http, url, {"Range": f"bytes={have}-"} if have else None)
    if response.status == 206 and have:
        mode = "ab"
        log(f"resume  {dest.name} from byte {have}")
    elif response.status == 200:
        mode = "wb"
        log(f"fetch   {dest.name}")
    else:
        raise FetchError(f"HTTP {response.status} for {url}")
    with open(part, mode) as f:
        for chunk in response.iter_chunks():
            f.write(chunk)
    digests = file_digests(part)
    try:
        verify(digests, expected, dest.name, fields)
    except ChecksumMismatch:
        part.unlink()
        raise
    headers = {"etag": _header(response, "ETag"), "last_modified": _header(response, "Last-Modified"), "url": url}
    _write_json(_sidecar(dest), headers)
    os.replace(part, dest)
    return {**digests, "etag": headers["etag"], "last_modified": headers["last_modified"], "downloaded": True}


# --- commands -----------------------------------------------------------------------------------

def fetch_recording(librivox_id: int, http=None, measure: Callable[[Path], int] | None = None,
                    log: Callable[[str], None] = lambda s: None, first_only: bool = False) -> Path:
    """Write recordings/<id>/recording.json and download the audio files it lists.

    With ``first_only`` only the first file in listening order is downloaded. ``files`` then holds
    that one file, ``partial`` is true, and ``not_fetched`` lists every other file the catalog lists,
    as LibriVox gives it (nothing about them was downloaded or measured)."""
    http = http or Http()
    if measure is None:
        from .audio import duration_ms as measure
    api_url = LIBRIVOX_API.format(id=librivox_id)
    book = parse_librivox(json.loads(_get(http, api_url)))
    if book["librivox_id"] != int(librivox_id):
        raise FetchError(f"asked LibriVox for {librivox_id}, got {book['librivox_id']}")
    meta_url = ARCHIVE_METADATA.format(identifier=book["ia_identifier"])
    archive = parse_archive(json.loads(_get(http, meta_url)))

    out_dir = paths.recording_dir(librivox_id)
    audio_dir = out_dir / "audio"
    files = []
    wanted = book["files"][:1] if first_only else book["files"]
    left_out = [{
        "index": f["index"],
        "name": f["name"],
        "url": f["url"],
        "section_number": f["section_number"],
        "section_title": f["section_title"],
        "readers": f["readers"],
        "librivox_playtime_s": f["playtime_s"],
    } for f in book["files"][len(wanted):]]
    for f in wanted:
        expected = archive.get(f["name"])
        if expected is None:
            raise FetchError(f"{f['name']} is not in the Archive metadata of {book['ia_identifier']}")
        got = download(http, f["url"], audio_dir / f["name"], expected, log=log)
        files.append({
            "index": f["index"],
            "name": f["name"],
            "url": f["url"],
            "section_number": f["section_number"],
            "section_title": f["section_title"],
            "readers": f["readers"],
            "size": got["size"],
            "sha1": got["sha1"],
            "md5": got["md5"],
            "etag": got["etag"],
            "last_modified": got["last_modified"],
            "duration_ms": measure(audio_dir / f["name"]),
            "ia_source": expected.get("source"),
            "ia_length": expected.get("length"),
            "librivox_playtime_s": f["playtime_s"],
        })
    record = {
        "format": 1,
        "librivox_id": book["librivox_id"],
        "title": book["title"],
        "language": book["language"],
        "url_text_source": book["url_text_source"],
        "ia_identifier": book["ia_identifier"],
        "fetched_at": _now(),
        "sources": {"librivox": api_url, "archive_metadata": meta_url},
        "librivox_num_sections": book["librivox_num_sections"],
        "files_listed": len(book["files"]),
        "partial": bool(left_out),
        "files": files,
        "not_fetched": left_out,
    }
    listed = len(book["files"])
    if book["librivox_num_sections"] not in (None, listed):
        print(f"note: LibriVox states {book['librivox_num_sections']} sections but lists {listed}; "
              f"fetched {len(files)} of the {listed} listed", file=sys.stderr)
    path = out_dir / "recording.json"
    _write_json(path, record)
    return path


def mirror_candidates(gutenberg_id: int, mirror: str) -> list[str]:
    """Addresses to try on one mirror, in order. The directory is every digit but the last, then the id
    (40745 -> 4/0/7/4/40745); an id of one digit lives under 0/."""
    digits = str(int(gutenberg_id))
    head = "/".join(digits[:-1]) or "0"
    base = f"{mirror}/{head}/{digits}/"
    return [f"{base}{digits}-0.txt", f"{base}{digits}.txt", f"{base}{digits}-8.txt"]


def _read_within(response, deadline: float, clock) -> bytes | None:
    """The whole body, or None if it is not all there by `deadline`."""
    parts = []
    for chunk in response.iter_chunks():
        parts.append(chunk)
        if clock() > deadline:
            return None
    return b"".join(parts)


def fetch_text(gutenberg_id: int, http=None, mirrors=MIRRORS, time_limit_s: float = TEXT_TIME_LIMIT_S,
               clock: Callable[[], float] = time.monotonic, log: Callable[[str], None] = lambda s: None) -> Path:
    """Write texts/<id>/source.txt (bytes as fetched) and source.json (address, mirror, size, SHA-256).

    Mirrors are tried in order. On each, the file names are tried in order while the mirror answers
    404; any other answer, a failure to connect, or a file not delivered within `time_limit_s` moves
    on to the next mirror. Every attempt is recorded in `tried`."""
    out_dir = paths.text_dir(gutenberg_id)
    source, meta_path = out_dir / "source.txt", out_dir / "source.json"
    if source.exists() and meta_path.exists():
        meta = json.loads(meta_path.read_text())
        if file_digests(source)["sha256"] == meta.get("sha256"):
            log(f"cached  {source}")
            return source
    http = http or Http(timeout_s=time_limit_s)
    tried = []
    for mirror in mirrors:
        for url in mirror_candidates(gutenberg_id, mirror):
            start = clock()
            attempt = {"url": url, "status": None, "error": None}
            tried.append(attempt)
            try:
                response = _with_ua(http, url)
                attempt["status"] = response.status
                body = _read_within(response, start + time_limit_s, clock) if response.status == 200 else None
            except OSError as error:  # includes failures to connect and socket time-outs
                attempt["error"] = f"{type(error).__name__}: {error}"
                body = None
            attempt["elapsed_ms"] = round((clock() - start) * 1000)
            if attempt["status"] == 404:
                continue
            if attempt["status"] == 200 and body is None and attempt["error"] is None:
                attempt["error"] = f"time limit of {time_limit_s:g} s passed before the file was complete"
            if body is None:
                log(f"skip    {mirror}: {attempt['error'] or 'HTTP ' + str(attempt['status'])}")
                break
            out_dir.mkdir(parents=True, exist_ok=True)
            tmp = source.with_suffix(".txt.part")
            tmp.write_bytes(body)
            os.replace(tmp, source)
            _write_json(meta_path, {
                "format": 1,
                "gutenberg_id": int(gutenberg_id),
                "url": url,
                "served_by": getattr(response, "url", None) or url,
                "mirror": mirror,
                "variant": url.rsplit("/", 1)[1].removeprefix(str(int(gutenberg_id))),
                "size": len(body),
                "sha256": hashlib.sha256(body).hexdigest(),
                "etag": _header(response, "ETag"),
                "last_modified": _header(response, "Last-Modified"),
                "fetched_at": _now(),
                "tried": tried,
            })
            log(f"fetched {url}")
            return source
    raise FetchError(f"no text file for Gutenberg {gutenberg_id} on any mirror: "
                     + "; ".join(f"{t['url']} -> {t['error'] or t['status']}" for t in tried))


def model_path(model_id: str) -> Path:
    return paths.models_dir() / f"ggml-{model_id}.bin"


def fetch_model(model_id: str, http=None, models: dict = MODELS, log: Callable[[str], None] = lambda s: None) -> Path:
    if model_id not in models:
        raise FetchError(f"unknown model {model_id}; known: {sorted(models)}")
    dest = model_path(model_id)
    download(http or Http(), MODEL_URL.format(id=model_id), dest, models[model_id], fields=("size", "sha256"), log=log)
    return dest


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.fetch", description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="what", required=True)
    recording = sub.add_parser("recording")
    recording.add_argument("librivox_id", type=int)
    recording.add_argument("--first-file", action="store_true",
                           help="download only the first audio file in listening order (recording.json says so)")
    sub.add_parser("text").add_argument("gutenberg_id", type=int)
    sub.add_parser("model").add_argument("model_id", choices=sorted(MODELS))
    args = parser.parse_args(argv)
    log = lambda s: print(s, file=sys.stderr)
    try:
        if args.what == "recording":
            print(fetch_recording(args.librivox_id, log=log, first_only=args.first_file))
        elif args.what == "text":
            print(fetch_text(args.gutenberg_id, log=log))
        else:
            print(fetch_model(args.model_id, log=log))
    except FetchError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
