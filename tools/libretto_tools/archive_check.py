"""Check the Internet Archive's validators and derivative files, with header requests only.

    python -m libretto_tools.archive_check servers <librivox_id> [<librivox_id> ...]
    python -m libretto_tools.archive_check derivatives [--catalog <date>] [--sample 30] [--seed S]
                                                       [--exclude <testset.json>]

`servers` reads recordings/<id>/recording.json, asks the Archive's metadata service which storage
servers hold the item (`server`, `d1`, `d2`, `workable_servers` and `alternate_locations`), and for
every audio file asks, with HEAD (or, if HEAD is refused, a GET of the single byte 0):

- the address LibriVox gives, following each redirect by hand and recording every hop, to the storage
  server the Archive sends a player to;
- the same file on every server the metadata names, at https://<server><dir>/<name>.

It records the status, ETag, Last-Modified and length of each answer and compares them with each other,
with what recording.json saw when the audio was fetched, and with the file's `mtime` and `size` in the
metadata (the storage servers run nginx, whose ETag is the hexadecimal modification time and length).
No audio is downloaded. The record is `validators/<date>/<librivox_id>.<HHMMSS>Z.json`, beside the raw
metadata answer, so the check can be repeated later and compared.

`derivatives` draws a seeded sample of recordings from a catalog copy (leaving out the works of the
test set, when given), reads the metadata of each item, and reports, for every 64 kbit/s MP3, how long
after its original it was made: the available evidence on how often the derivatives are regenerated.
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import random
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import urljoin, urlparse

from . import catalog, fetch, paths

ARCHIVE_METADATA = fetch.ARCHIVE_METADATA
DERIVATIVE_FORMAT = "64Kbps MP3"
MAX_HOPS = 8


class CheckError(Exception):
    pass


# --- HTTP without automatic redirects -----------------------------------------------------------

class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class HeadClient:
    """One request at a time, a pause between them, the tools' User-Agent, redirects not followed."""

    def __init__(self, pause_s: float = 1.0, timeout_s: float = 60.0):
        self.pause_s, self.timeout_s, self._last = pause_s, timeout_s, 0.0
        self._opener = urllib.request.build_opener(_NoRedirect)

    def request(self, method: str, url: str, headers: dict | None = None) -> tuple[int, dict, bytes]:
        why = fetch.refusal(url)  # the tools' one rule: never gutenberg.org, only http and https
        if why:
            raise fetch.RedirectRefused(f"refused: {why}")
        wait = self._last + self.pause_s - time.monotonic()
        if wait > 0:
            time.sleep(wait)
        req = urllib.request.Request(url, method=method, headers={"User-Agent": fetch.USER_AGENT, **(headers or {})})
        try:
            with self._opener.open(req, timeout=self.timeout_s) as response:
                return response.status, dict(response.headers.items()), response.read() if method == "GET" else b""
        except urllib.error.HTTPError as error:
            return error.code, dict(error.headers.items()), b""
        finally:
            self._last = time.monotonic()


def _h(headers: dict, name: str) -> str | None:
    for key, value in headers.items():
        if key.lower() == name.lower():
            return value
    return None


def _ask(client, method: str, url: str, headers: dict | None = None):
    return client.request(method, url, {"User-Agent": fetch.USER_AGENT, **(headers or {})})


def probe(client, url: str) -> dict:
    """Headers of one address: HEAD, or a one-byte range when HEAD is refused."""
    status, headers, _ = _ask(client, "HEAD", url)
    method = "HEAD"
    if status in (405, 501):
        status, headers, _ = _ask(client, "GET", url, {"Range": "bytes=0-0"})
        method = "GET bytes=0-0"
    length = None
    content_range = _h(headers, "Content-Range")
    if status == 206 and content_range and "/" in content_range:
        length = int(content_range.rsplit("/", 1)[1]) if content_range.rsplit("/", 1)[1].isdigit() else None
    elif _h(headers, "Content-Length") and _h(headers, "Content-Length").isdigit():
        length = int(_h(headers, "Content-Length"))
    return {"url": url, "server": urlparse(url).hostname, "method": method, "status": status,
            "etag": _h(headers, "ETag"), "last_modified": _h(headers, "Last-Modified"), "length": length,
            "location": _h(headers, "Location"), "accept_ranges": _h(headers, "Accept-Ranges")}


def follow(client, url: str) -> dict:
    """Follow redirects by hand from `url`; the last answer is the storage server's. Each hop is checked
    as `fetch.Http` checks its redirects (`fetch.refusal`): never to gutenberg.org, only to http or
    https, never from https down to http; a hop that fails it stops the check before it is asked."""
    hops = []
    for _ in range(MAX_HOPS):
        answer = probe(client, url)
        hops.append({k: answer[k] for k in ("url", "status", "location")})
        if 300 <= answer["status"] < 400 and answer["location"]:
            target = urljoin(url, answer["location"])
            why = fetch.refusal(target, url)
            if why:
                raise CheckError(f"redirect from {url} refused: {why}")
            url = target
            continue
        break
    else:
        raise CheckError(f"more than {MAX_HOPS} redirects from {hops[0]['url']}")
    return {"hops": hops, **{k: answer[k] for k in ("server", "status", "method", "etag", "last_modified", "length")}}


# --- what the metadata says ---------------------------------------------------------------------

def parse_etag(etag: str | None) -> dict | None:
    """nginx sends `"<mtime hex>-<length hex>"`. Returns whether it is strong and, when it has that
    form, the time and length it encodes."""
    if etag is None:
        return None
    strong = not etag.startswith("W/")
    m = re.fullmatch(r'(?:W/)?"([0-9a-f]+)-([0-9a-f]+)"', etag.strip())
    if not m:
        return {"strong": strong, "mtime": None, "size": None}
    return {"strong": strong, "mtime": int(m.group(1), 16), "size": int(m.group(2), 16)}


def servers_of(meta: dict) -> list[tuple[str, str]]:
    """Every (server, directory) the metadata names for the item, in a fixed order, once each."""
    out: list[tuple[str, str]] = []
    base_dir = meta.get("dir")

    def add(server, folder):
        if server and folder and (server, folder) not in out:
            out.append((server, folder))

    for key in ("server", "d1", "d2"):
        add(meta.get(key), base_dir)
    for server in meta.get("workable_servers") or []:
        add(server, base_dir)
    alt = meta.get("alternate_locations") or {}
    for key in ("servers", "workable"):
        for entry in alt.get(key) or []:
            add(entry.get("server"), entry.get("dir"))
    return out


def _int(value):
    try:
        return int(value)
    except (TypeError, ValueError):
        return None


def _file_facts(meta: dict, name: str) -> dict | None:
    files = {f.get("name"): f for f in meta.get("files") or []}
    f = files.get(name)
    if f is None:
        return None
    original = f.get("original")
    return {"size": _int(f.get("size")), "mtime": _int(f.get("mtime")), "source": f.get("source"),
            "original": original, "md5": f.get("md5"),
            "original_mtime": _int((files.get(original) or {}).get("mtime")) if original else None}


def derivative_ages(meta: dict) -> list[dict]:
    """For each 64 kbit/s MP3 derived from another file: when it was made, relative to its original."""
    files = {f.get("name"): f for f in meta.get("files") or []}
    out = []
    for f in meta.get("files") or []:
        if f.get("format") != DERIVATIVE_FORMAT or f.get("source") != "derivative":
            continue
        original = files.get(f.get("original")) or {}
        mtime, omtime = _int(f.get("mtime")), _int(original.get("mtime"))
        out.append({"name": f["name"], "mtime": mtime, "original": f.get("original"), "original_mtime": omtime,
                    "seconds_after_original": mtime - omtime if mtime is not None and omtime is not None else None})
    return out


def sample(ids, n: int, seed, exclude=()) -> list[int]:
    """`n` identifiers drawn with `random.Random(seed)` from the sorted identifiers not excluded."""
    pool = sorted(set(ids) - set(exclude))
    return sorted(random.Random(seed).sample(pool, min(n, len(pool))))


# --- the commands -------------------------------------------------------------------------------

def _now() -> str:
    return dt.datetime.now(dt.timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def _metadata(client, identifier: str) -> tuple[dict, bytes]:
    url = ARCHIVE_METADATA.format(identifier=identifier)
    status, _, body = _ask(client, "GET", url)
    if status != 200:
        raise CheckError(f"HTTP {status} for {url}")
    return json.loads(body), body


def _write(path: Path, body: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_bytes(body)
    tmp.replace(path)


def check_recording(librivox_id: int, client=None, now: str | None = None, log=lambda s: None) -> Path:
    client = client or HeadClient()
    now = now or _now()
    rec_path = paths.recording_dir(librivox_id) / "recording.json"
    if not rec_path.exists():
        raise CheckError(f"{rec_path} does not exist; fetch the recording first")
    rec = json.loads(rec_path.read_text())
    folder = paths.data_dir() / "validators" / now[:10]
    stamp = now[11:19].replace(":", "") + "Z"
    meta, raw = _metadata(client, rec["ia_identifier"])
    meta_name = f"{librivox_id}.{stamp}.metadata.json"
    _write(folder / meta_name, raw)
    servers = servers_of(meta)
    files = []
    for f in rec["files"]:
        facts = _file_facts(meta, f["name"])
        redirect = follow(client, f["url"])
        asked = [probe(client, f"https://{server}{folder_}/{f['name']}") for server, folder_ in servers]
        answering = [a for a in asked if a["status"] in (200, 206)]
        etags = {a["etag"] for a in answering} | ({redirect["etag"]} if redirect["status"] in (200, 206) else set())
        parsed = parse_etag(redirect["etag"])
        files.append({
            "name": f["name"],
            "metadata": facts,
            "recording": {"etag": f.get("etag"), "last_modified": f.get("last_modified"), "size": f.get("size"),
                          "fetched_at": rec.get("fetched_at")},
            "redirect": redirect,
            "servers": [{k: a[k] for k in ("server", "url", "method", "status", "etag", "last_modified", "length")}
                        for a in asked],
            "same_etag_on_all_servers": len(etags) == 1 and bool(answering),
            "same_as_recording": redirect["etag"] == f.get("etag") and redirect["last_modified"] == f.get("last_modified"),
            "etag_is_mtime_and_size": bool(parsed and facts and parsed["mtime"] == facts["mtime"]
                                           and parsed["size"] == facts["size"]),
            "strong": bool(parsed and parsed["strong"]),
        })
        log(f"{f['name']}: {redirect['server']} {redirect['etag']}; "
            + ", ".join(f"{a['server']} {a['status']} {a['etag']}" for a in asked))
    record = {
        "format": 1, "librivox_id": int(librivox_id), "ia_identifier": rec["ia_identifier"], "checked_at": now,
        "metadata_url": ARCHIVE_METADATA.format(identifier=rec["ia_identifier"]), "metadata_path": meta_name,
        "servers_named": [{"server": s, "dir": d} for s, d in servers],
        "files": files,
        "summary": {
            "files": len(files),
            "same_etag_on_all_servers": sum(f["same_etag_on_all_servers"] for f in files),
            "same_as_recording": sum(f["same_as_recording"] for f in files),
            "etag_is_mtime_and_size": sum(f["etag_is_mtime_and_size"] for f in files),
            "strong": sum(f["strong"] for f in files),
            "servers_answering": len({s["server"] for f in files for s in f["servers"] if s["status"] in (200, 206)}),
        },
    }
    out = folder / f"{librivox_id}.{stamp}.json"
    _write(out, (json.dumps(record, indent=2) + "\n").encode())
    return out


def check_derivatives(catalog_date: str, n: int = 30, seed="derivatives-2026-11-30", exclude: set[int] = frozenset(),
                      client=None, now: str | None = None, log=lambda s: None) -> Path:
    client = client or HeadClient()
    now = now or _now()
    copy = catalog.load(catalog.catalog_dir(catalog_date))
    by_id = {r["id"]: r for r in copy.records if r["ia_identifier"]}
    chosen = sample(by_id, n, seed, exclude)
    folder = paths.data_dir() / "validators" / now[:10] / "derivatives"
    items = []
    for lid in chosen:
        ident = by_id[lid]["ia_identifier"]
        try:
            meta, raw = _metadata(client, ident)
        except (CheckError, ValueError) as error:
            items.append({"librivox_id": lid, "ia_identifier": ident, "error": str(error)})
            continue
        _write(folder / f"{ident}.json", raw)
        ages = derivative_ages(meta)
        secs = [a["seconds_after_original"] for a in ages if a["seconds_after_original"] is not None]
        mtimes = [a["mtime"] for a in ages if a["mtime"] is not None]
        items.append({
            "librivox_id": lid, "ia_identifier": ident,
            "publicdate": (meta.get("metadata") or {}).get("publicdate"),
            "item_last_updated": meta.get("item_last_updated"),
            "derivatives": len(ages),
            "min_seconds_after_original": min(secs) if secs else None,
            "max_seconds_after_original": max(secs) if secs else None,
            "newest_derivative": dt.datetime.fromtimestamp(max(mtimes), dt.timezone.utc).isoformat() if mtimes else None,
            "oldest_derivative": dt.datetime.fromtimestamp(min(mtimes), dt.timezone.utc).isoformat() if mtimes else None,
            "files": ages,
        })
        log(f"{lid} {ident}: {len(ages)} files, {min(secs) if secs else '-'}..{max(secs) if secs else '-'} s after original")
    ok = [i for i in items if "error" not in i and i["derivatives"]]
    day = 86400
    report = {
        "format": 1, "catalog": {"date": copy.date, "manifest_sha256": copy.manifest_sha256}, "seed": seed,
        "sample_size": n, "excluded": sorted(exclude), "checked_at": now, "items": items,
        "summary": {
            "items": len(items), "with_64kb_derivatives": len(ok),
            "all_within_a_day_of_original": sum(1 for i in ok if i["max_seconds_after_original"] <= day),
            "any_more_than_30_days_after_original": sum(1 for i in ok if i["max_seconds_after_original"] > 30 * day),
            "any_more_than_a_year_after_original": sum(1 for i in ok if i["max_seconds_after_original"] > 365 * day),
            "any_before_original": sum(1 for i in ok if i["min_seconds_after_original"] < 0),
            "files": sum(i["derivatives"] for i in ok),
        },
    }
    out = folder.parent / f"derivatives.{now[11:19].replace(':', '')}Z.json"
    _write(out, (json.dumps(report, indent=2) + "\n").encode())
    return out


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.archive_check", description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="what", required=True)
    sv = sub.add_parser("servers")
    sv.add_argument("librivox_ids", type=int, nargs="+")
    dv = sub.add_parser("derivatives")
    dv.add_argument("--catalog")
    dv.add_argument("--sample", type=int, default=30)
    dv.add_argument("--seed", default="derivatives-2026-11-30")
    dv.add_argument("--exclude", type=Path, help="a testset.json whose ten works are left out")
    args = parser.parse_args(argv)
    log = lambda s: print(s, file=sys.stderr)
    try:
        if args.what == "servers":
            client = HeadClient()
            for lid in args.librivox_ids:
                print(check_recording(lid, client=client, log=log))
        else:
            exclude = set()
            if args.exclude:
                exclude = {w["librivox_id"] for w in json.loads(args.exclude.read_text())["works"]}
            print(check_derivatives(args.catalog or catalog.latest_date(), args.sample, args.seed, exclude, log=log))
    except (CheckError, catalog.CatalogError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
