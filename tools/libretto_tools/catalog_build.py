"""Build the published catalog (docs/formats.md section 15) from a dated catalog copy.

    python -m libretto_tools.catalog_build build [--catalog YYYY-MM-DD] [--rights none|death-year]
        [--term-years 70] [--previous <catalog.json>] [--allow-loss]
    python -m libretto_tools.catalog_build validate <catalog.json | index.json>

`build` reads the copy (8) through `catalog.load`, the prepared editions (5) under
`recordings/*/pack/` and the hand-kept `tools/catalog-corrections.json`, and writes under
`published/<date>/`: the catalog in both shapes (one file; an index plus a detail file per
recording), the small catalog of the prepared recordings, and `report.json` with the counts, the
sizes of both shapes, the ranking, samples of the grouping and what the rights rule would leave
out. It sends no request anywhere. The same inputs always give the same bytes.
"""
from __future__ import annotations

import argparse
import bz2
import gzip
import json
import lzma
import os
import random
import re
import shutil
import statistics
import sys
import unicodedata
from dataclasses import dataclass, field
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlparse

from . import catalog, fetch, norm, pack_validate, paths

VERSION = "1"
TOOL = {"name": "libretto_tools.catalog_build", "version": VERSION}
CORRECTIONS = paths.REPO_ROOT / "tools" / "catalog-corrections.json"
KIND_ONE = "libretto-catalog"
KIND_INDEX = "libretto-catalog-index"
KIND_DETAIL = "libretto-catalog-detail"
# Authors that stand for many people: a shared name says nothing about a shared work.
NOT_A_PERSON = {"various", "anonymous", "unknown"}
NOT_GROUPED_LANGUAGES = {"multilingual"}
TERM_YEARS = 70
TRANSLATED_SHARE = 0.25
MAX_LOSS = 0.02
SAMPLE = 30
SAMPLE_SEED = 20261202
TOP = 50
TOP_ENGLISH = 20

_VERSION_WORD = r"(?:version|versione|versión|versão|ver\.?)\s*\d+"
_VERSION_MARK = re.compile(r"\s*\(\s*" + _VERSION_WORD + r"\s*\)\s*$", re.IGNORECASE)
_DRAMATIC_MARK = re.compile(r"\s*\(\s*(?:" + _VERSION_WORD + r"\s*[,-]?\s*)?dramatic reading\s*\)\s*$", re.IGNORECASE)
_ARCHIVE_FILE = re.compile(r"^https?://(?:www\.)?archive\.org/download/([^/]+)/(.+)$")
_HEX40 = re.compile(r"^[0-9a-f]{40}$")
_HEX64 = re.compile(r"^[0-9a-f]{64}$")


class BuildError(Exception):
    pass


# --- reading the copy's fields ----------------------------------------------------------------------

def _int(value):
    return catalog._int(value)


def _clean(value) -> str:
    return catalog._clean(value)


def _or_none(value) -> str | None:
    text = _clean(value)
    return text or None


def strip_version(title: str) -> str:
    """LibriVox's title without a final `(Version N)`; a final `(Version N Dramatic Reading)` becomes
    `(Dramatic Reading)`."""
    title = _clean(title)
    if _DRAMATIC_MARK.search(title):
        return _DRAMATIC_MARK.sub("", title).strip() + " (Dramatic Reading)"
    return _VERSION_MARK.sub("", title).strip()


def _slug_words(text: str) -> list[str]:
    """Words as LibriVox's page addresses spell them: ASCII, lower case, apostrophes dropped."""
    folded = unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode("ascii").lower()
    folded = re.sub(r"['’‘]", "", folded)
    return [w for w in re.split(r"[^a-z0-9]+", folded) if w]


_ARTICLES = ("the", "a", "an")


def display_title(sort_title: str, address: str, archive_title: str | None = None) -> str:
    """The title with the leading article LibriVox leaves out put back, when the recording's page
    address has that article right before or right after the title's own words (`the-title-...`,
    `title-the-...`), or the Archive item's title is that article, the title, and then nothing, a
    version marker or a comma, colon, dash or bracket."""
    title = _clean(sort_title)
    if not title or any(title.lower().startswith(a + " ") for a in _ARTICLES):
        return title
    path = [p for p in urlparse(address or "").path.split("/") if p]
    words = _slug_words(title)
    if path and words:
        slug = path[-1].lower().split("-")
        n = len(words)
        if len(slug) > n and slug[0] in _ARTICLES and slug[1:1 + n] == words:
            return slug[0].capitalize() + " " + title
        if len(slug) > n and slug[:n] == words and slug[n] in _ARTICLES:
            return slug[n].capitalize() + " " + title
    other = strip_version(archive_title or "")
    for article in _ARTICLES:
        head = article + " " + title.lower()
        if other.lower().startswith(head):
            rest = other[len(head):]
            if not rest or rest[0] in ",:;([" or rest.startswith(" -") or rest.startswith(" ("):
                return other[:len(article)].capitalize() + " " + title
    return title


# A death date that gives no latest year: a lower bound or a person still living.
_OPEN_ENDED = re.compile(r"\b(?:after|post|aft|since|living|alive|present|or later|and later)\b|\d\s*\+|>")


_YEARS = re.compile(r"(?P<century>\d+)\s*(?:st|nd|rd|th)\s*cen|\b(?P<decade>\d+?)(?P<zeros>0{1,2})'?s\b|(?P<year>\d+)")


def death_year(text) -> int | None:
    """The latest year a LibriVox death year allows, BCE negative; None for none, `fl.`, or a date with
    no latest year (`after 1940`, `1940 or later`, `1940+`, `living`). A decade or a century written
    with an `s` gives its last year (`1940s` 1949, `1800s` 1899)."""
    t = _clean(text).lower()
    if not t or t.startswith("fl"):
        return None
    if _OPEN_ENDED.search(t):
        return None
    bce = bool(re.search(r"\bb\.?\s*c", t))
    if bce:
        century = re.search(r"(\d+)\s*(?:st|nd|rd|th)\s*cen", t)
        if century:
            return -((int(century.group(1)) - 1) * 100 + 1)
        numbers = [int(x) for x in re.findall(r"\d+", t)]
        return -min(numbers) if numbers else None
    # Every year the text names, each read as the latest it allows (a century its last year, 12th cen
    # 1200; a decade its last year, 1940s 1949), and of those the latest: a range ends where its last
    # part ends, whatever form each part takes (1940s–1960s 1969, not 1949; #135).
    latest = []
    for m in _YEARS.finditer(t):
        if m.group("century"):
            latest.append(int(m.group("century")) * 100)
        elif m.group("decade"):
            latest.append(int(m.group("decade") + m.group("zeros")) + 10 ** len(m.group("zeros")) - 1)
        else:
            latest.append(int(m.group("year")))
    return max(latest) if latest else None


class _Text(HTMLParser):
    BREAKS = {"br", "p", "div", "li", "ul", "ol", "tr", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "dd", "dt"}

    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.parts: list[str] = []

    def handle_starttag(self, tag, attrs):
        if tag in self.BREAKS:
            self.parts.append("\n")

    def handle_startendtag(self, tag, attrs):
        self.handle_starttag(tag, attrs)

    def handle_endtag(self, tag):
        if tag in self.BREAKS:
            self.parts.append("\n")

    def handle_data(self, data):
        self.parts.append(data)


def plain_text(html) -> str:
    """LibriVox's HTML summary as plain text: a line per paragraph, spaces collapsed."""
    parser = _Text()
    parser.feed(str(html or ""))
    parser.close()
    lines = (" ".join(line.split()) for line in "".join(parser.parts).split("\n"))
    return "\n".join(line for line in lines if line)


_GUTENBERG_PATHS = [re.compile(p) for p in (r"^/(?:ebooks|etext)/(\d+)(?:\D|$)", r"^/files/(\d+)(?:/|$)",
                                            r"^/cache/epub/(\d+)(?:/|$)", r"^/(\d+)/?$")]


def _host_is(host: str, domain: str) -> bool:
    return host == domain or host.endswith("." + domain)


def text_source(url) -> dict | None:
    url = _clean(url)
    if not url:
        return None
    parsed = urlparse(url)
    host = (parsed.hostname or "").lower()
    if _host_is(host, "gutenberg.org"):
        number = None
        for pattern in _GUTENBERG_PATHS:
            m = pattern.match(parsed.path)
            if m:
                number = int(m.group(1))
                break
        return {"url": url, "kind": "gutenberg", "gutenberg_id": number}
    kind = "archive" if _host_is(host, "archive.org") else "other"
    return {"url": url, "kind": kind, "gutenberg_id": None}


def _person(p: dict) -> dict:
    return {"id": _int(p.get("id")), "first_name": _clean(p.get("first_name")), "last_name": _clean(p.get("last_name")),
            "born": _or_none(p.get("dob")), "died": _or_none(p.get("dod")), "death_year": death_year(p.get("dod"))}


def _name(p: dict) -> str:
    return " ".join(x for x in (p["first_name"], p["last_name"]) if x)


def _recording(raw: dict, rec: dict, copy: catalog.CatalogCopy) -> dict | None:
    """One recording in the published form, or None when LibriVox lists no audio for it."""
    ia = rec["ia_identifier"] or ""
    files, readers, missing = [], {}, 0
    for s in fetch.section_order(raw.get("sections") or []):  # listening order, as the fetcher has it
        url = str(s.get("listen_url") or "").strip()
        if not url:
            missing += 1
            continue
        ids = []
        for r in s.get("readers") or []:
            rid = _int(r.get("reader_id"))
            if rid is None or rid in ids:
                continue
            ids.append(rid)
            readers.setdefault(rid, {"id": rid, "name": _clean(r.get("display_name"))})
        entry = {"title": _clean(s.get("title")), "seconds": _int(s.get("playtime")) or 0, "readers": ids}
        m = _ARCHIVE_FILE.match(url)
        if m and m.group(1) == ia:
            entry["name"] = m.group(2)
        else:
            entry["url"] = url
        entry["size"] = None
        entry["sha1"] = None
        files.append(entry)
    if not files:
        return None
    first = files[0]["readers"]
    one = len(first) == 1 and all(f["readers"] == first for f in files)
    item = copy.archive_items.get(ia)
    sort_title = strip_version(raw.get("title"))
    return {
        "id": rec["id"],
        "title": display_title(sort_title, raw.get("url_librivox"), (item or {}).get("title")),
        "sort_title": sort_title,
        "authors": [_person(a) for a in raw.get("authors") or []],
        "translators": [_person(t) for t in raw.get("translators") or []],
        "language": rec["language"],
        "readers": list(readers.values()),
        "one_reader": one,
        "seconds": rec["seconds"] or 0,
        "file_count": len(files),
        "missing_files": missing,
        "files": files,
        "genres": [g for g in rec["genres"] if g],
        "description": plain_text(raw.get("description")),
        "ia_identifier": ia,
        "downloads": _int(item.get("downloads")) if item else None,
        "downloads_month": _int(item.get("month")) if item else None,
        "rank": 0,
        "work": 0,
        "text_source": text_source(raw.get("url_text_source")),
        "offers": {"read_along": False, "transcript": False, "text": False},
        "librivox_url": _clean(raw.get("url_librivox")),
    }


# --- prepared editions and corrections --------------------------------------------------------------

class Packs(dict):
    """Valid prepared editions by LibriVox id; `problems` says why others were passed over."""

    def __init__(self):
        super().__init__()
        self.problems: list[str] = []


def load_packs(data: Path | None = None) -> Packs:
    data = Path(data) if data else paths.data_dir()
    packs = Packs()
    for path in sorted((data / "recordings").glob("*/pack/*.edition-pack.json")):
        folder_id = _int(path.parent.parent.name)
        try:
            pack = pack_validate.loads_pack(path.read_bytes())
        except pack_validate.PackJsonError as error:
            packs.problems.append(f"{path.name}: not JSON ({error})")
            continue
        problems = pack_validate.validate_pack(pack)
        if problems:
            packs.problems.append(f"{path.name}: {'; '.join(problems)}")
            continue
        if _int(pack["recording"]["librivox_id"]) != folder_id:
            packs.problems.append(f"{path.name}: names recording {pack['recording']['librivox_id']}, not {folder_id}")
            continue
        packs[folder_id] = pack
    return packs


def load_corrections(path: Path | str = CORRECTIONS) -> dict:
    corrections = json.loads(Path(path).read_text(encoding="utf-8"))
    if corrections.get("format") != 1:
        raise BuildError(f"{path}: format is not 1")
    for kind in ("split", "join"):
        for entry in corrections.get(kind, []):
            ids = entry.get("recordings")
            if not isinstance(ids, list) or not ids or not all(isinstance(i, int) and not isinstance(i, bool) for i in ids):
                raise BuildError(f"{path}: a {kind} entry needs a list of recording ids")
            if not str(entry.get("why") or "").strip():
                raise BuildError(f"{path}: the {kind} entry {ids} says not why")
    corrections.setdefault("split", [])
    corrections.setdefault("join", [])
    return corrections


# --- grouping ---------------------------------------------------------------------------------------

def _title_key(title: str) -> str:
    """The title as the grouping rule compares it: N1 words, without a final `(Dramatic Reading)`."""
    return " ".join(norm.words(_DRAMATIC_MARK.sub("", title)))


def _text_key(rec: dict) -> str | None:
    """The text a recording links, as the grouping rule compares it: a Project Gutenberg book by its
    number, anything else by its address."""
    source = rec["text_source"]
    if not source:
        return None
    if source["gutenberg_id"]:
        return f"gutenberg:{source['gutenberg_id']}"
    return source["url"]


def _loose_title_key(title: str) -> str:
    """The title without bracketed parts or a subtitle, for finding near-misses only."""
    title = re.sub(r"\([^)]*\)|\[[^\]]*\]", " ", title)
    title = re.split(r"[:;]", title)[0]
    return _title_key(title)


def _people_ids(people: list[dict]) -> frozenset | None:
    ids = [p["id"] for p in people]
    if any(i is None for i in ids):
        return None
    return frozenset(ids)


def _not_a_person(rec: dict) -> bool:
    return any(_name(a).lower() in NOT_A_PERSON for a in rec["authors"])


def translated_pairs(recordings: list[dict]) -> set[tuple[int, str]]:
    """(author id, language) for every author read in that language mostly enough in translation: at
    least a quarter (TRANSLATED_SHARE) of the author's recordings in it list a translator. Recordings
    by Various, Anonymous or Unknown say nothing about anyone and are not counted."""
    total: dict = {}
    translated: dict = {}
    for r in recordings:
        if _not_a_person(r):
            continue
        for a in r["authors"]:
            if a["id"] is None:
                continue
            key = (a["id"], r["language"])
            total[key] = total.get(key, 0) + 1
            if r["translators"]:
                translated[key] = translated.get(key, 0) + 1
    return {k for k, n in translated.items() if n >= TRANSLATED_SHARE * total[k]}


def _translation_unresolved(rec: dict, pairs: set) -> bool:
    return not rec["translators"] and any((a["id"], rec["language"]) in pairs for a in rec["authors"])


class _Union:
    def __init__(self, ids):
        self.parent = {i: i for i in ids}

    def find(self, i):
        while self.parent[i] != i:
            self.parent[i] = self.parent[self.parent[i]]
            i = self.parent[i]
        return i

    def join(self, a, b):
        a, b = self.find(a), self.find(b)
        if a != b:
            self.parent[max(a, b)] = min(a, b)


def _rule_key(rec: dict):
    """The key two recordings must share to be one work, or None when the rule never groups it."""
    authors = _people_ids(rec["authors"])
    translators = _people_ids(rec["translators"])
    title = _title_key(rec["sort_title"])
    if not title or not authors or translators is None or _not_a_person(rec):
        return None
    if rec["language"].lower() in NOT_GROUPED_LANGUAGES:
        return None
    return (title, authors, rec["language"], translators)


def group(recordings: list[dict], corrections: dict) -> tuple[dict[int, int], dict]:
    """The work of each recording: {id: smallest id of its group}, and what the corrections did."""
    ids = [r["id"] for r in recordings]
    known = set(ids)
    union = _Union(ids)
    pairs = translated_pairs(recordings)
    buckets: dict = {}
    for r in recordings:
        key = _rule_key(r)
        if key is not None:
            buckets.setdefault(key, []).append(r)
    for key, members in buckets.items():
        if len(members) < 2:
            continue
        if key[3] or not _translation_unresolved(members[0], pairs):
            for r in members[1:]:
                union.join(members[0]["id"], r["id"])
        else:
            by_text: dict[str, int] = {}
            for r in members:
                url = _text_key(r)
                if url:
                    if url in by_text:
                        union.join(by_text[url], r["id"])
                    else:
                        by_text[url] = r["id"]
    # corrections: splits first, then joins
    seen: dict[int, str] = {}
    unknown = set()
    for kind in ("split", "join"):
        for entry in corrections.get(kind, []):
            for i in entry["recordings"]:
                if i in seen:
                    raise BuildError(f"recording {i} is named twice in the corrections ({seen[i]} and {kind})")
                seen[i] = kind
                if i not in known:
                    unknown.add(i)
    work = {i: union.find(i) for i in ids}
    for entry in corrections.get("split", []):
        listed = [i for i in entry["recordings"] if i in known]
        if listed:
            new = min(listed)
            for i in listed:
                work[i] = ("split", new)
    for entry in corrections.get("join", []):
        listed = [i for i in entry["recordings"] if i in known]
        if len(listed) < 2:
            continue
        targets = {work[i] for i in listed}
        anchor = work[listed[0]]
        for i in ids:
            if work[i] in targets:
                work[i] = anchor
    # name each work by its smallest member
    members: dict = {}
    for i in ids:
        members.setdefault(work[i], []).append(i)
    named = {i: min(group_ids) for group_ids in members.values() for i in group_ids}
    applied = {"split": len(corrections.get("split", [])), "join": len(corrections.get("join", [])),
               "corrections_unknown_ids": sorted(unknown)}
    return named, applied


def _near_miss_reasons(a: dict, b: dict, pairs: set) -> list[str]:
    why = []
    if _title_key(a["sort_title"]) != _title_key(b["sort_title"]):
        why.append("titles differ beyond case, accents and punctuation")
    if _people_ids(a["authors"]) != _people_ids(b["authors"]):
        why.append("authors differ")
    if _not_a_person(a) or _not_a_person(b):
        why.append("an author is Various, Anonymous or Unknown")
    if a["language"].lower() in NOT_GROUPED_LANGUAGES:
        why.append("multilingual")
    if _people_ids(a["translators"]) != _people_ids(b["translators"]):
        why.append("translators differ")
    elif not a["translators"] and _translation_unresolved(a, pairs):
        why.append("no translator listed while the author is translated in this language, and the texts differ")
    return why or ["corrected by hand"]


def near_misses(recordings: list[dict], works: dict[int, int]) -> list[dict]:
    """Recordings in one language whose titles agree once brackets and subtitles are dropped, but
    which are not all one work."""
    pairs = translated_pairs(recordings)
    buckets: dict = {}
    for r in recordings:
        key = _loose_title_key(r["sort_title"])
        if key:
            buckets.setdefault((key, r["language"]), []).append(r)
    out = []
    for (key, language), members in sorted(buckets.items(), key=lambda kv: kv[1][0]["id"]):
        distinct = sorted({works[r["id"]] for r in members})
        if len(distinct) < 2:
            continue
        reasons = set()
        by_work = {w: [r for r in members if works[r["id"]] == w] for w in distinct}
        heads = [by_work[w][0] for w in distinct]
        for i, a in enumerate(heads):
            for b in heads[i + 1:]:
                reasons.update(_near_miss_reasons(a, b, pairs))
        out.append({"recordings": sorted(r["id"] for r in members),
                    "works": [[r["id"] for r in by_work[w]] for w in distinct],
                    "language": language, "why": "; ".join(sorted(reasons))})
    return out


# --- rights -----------------------------------------------------------------------------------------

def rights_reasons(rec: dict, pairs: set, term_years: int, year: int) -> list[str]:
    limit = year - term_years - 1
    people = rec["authors"] + rec["translators"]
    reasons = []
    if not people or any(p["death_year"] is None for p in people):
        reasons.append("no_death_year")
    if any(p["death_year"] is not None and p["death_year"] > limit for p in people):
        reasons.append("died_too_recently")
    if _translation_unresolved(rec, pairs):
        reasons.append("translation_unresolved")
    return reasons


# --- the build --------------------------------------------------------------------------------------

@dataclass
class Build:
    catalog: dict
    report: dict
    all_recordings: list[dict] = field(default_factory=list)


def _rank_key(r: dict):
    return (r["downloads"] is None, -(r["downloads"] or 0), r["id"])


def _brief(r: dict, copy: catalog.CatalogCopy | None = None) -> dict:
    out = {"id": r["id"], "title": r["title"], "authors": [_name(a) for a in r["authors"]],
           "translators": [_name(t) for t in r["translators"]], "language": r["language"],
           "readers": len(r["readers"]), "one_reader": r["one_reader"], "hours": round(r["seconds"] / 3600, 1),
           "files": r["file_count"], "downloads": r["downloads"], "downloads_month": r["downloads_month"],
           "rank": r["rank"], "work": r["work"], "text": (r["text_source"] or {}).get("url")}
    if copy is not None:
        out["publicdate"] = (copy.archive_items.get(r["ia_identifier"]) or {}).get("publicdate")
    return out


def _ranking_report(recordings: list[dict], copy) -> dict:
    ranked = sorted(recordings, key=lambda r: r["rank"])

    def flagged(rows):
        seen_works, out = set(), []
        for r in rows:
            b = _brief(r, copy)
            flags = []
            if _not_a_person(r) or re.search(r"\b(collection|anthology)\b", r["title"], re.I):
                flags.append("collection")
            if re.search(r"\bbible\b", r["title"], re.I):
                flags.append("bible")
            if r["work"] in seen_works:
                flags.append("another recording of a work ranked higher")
            seen_works.add(r["work"])
            b["flags"] = flags
            out.append(b)
        return out

    top = flagged(ranked[:TOP])
    english = flagged([r for r in ranked if r["language"] == "English"][:TOP_ENGLISH])
    by_month = sorted(recordings, key=lambda r: (r["downloads_month"] is None, -(r["downloads_month"] or 0), r["id"]))
    years: dict = {}
    for b in top:
        y = (b.get("publicdate") or "")[:4] or "unknown"
        years[y] = years.get(y, 0) + 1
    counted = [r["downloads"] for r in recordings if r["downloads"] is not None]
    return {"top": top, "top_english": english, "top_by_month": [_brief(r, copy) for r in by_month[:TOP]],
            "top_upload_years": dict(sorted(years.items())), "without_count": len(recordings) - len(counted),
            "median_downloads": statistics.median(counted) if counted else None}


def build(copy: catalog.CatalogCopy, packs: dict | None = None, corrections: dict | None = None,
          rights: str = "none", term_years: int = TERM_YEARS, year: int | None = None,
          previous: dict | None = None, allow_loss: bool = False) -> Build:
    packs = packs if packs is not None else {}
    corrections = corrections if corrections is not None else load_corrections()
    year = year or int(copy.date[:4])
    if rights not in ("none", "death-year"):
        raise BuildError(f"unknown rights rule {rights!r}")
    everything, no_audio = [], 0
    for raw, rec in zip(copy.raw_records, copy.records):
        r = _recording(raw, rec, copy)
        if r is None:
            no_audio += 1
        else:
            everything.append(r)
    # prepared editions
    pack_problems = list(getattr(packs, "problems", []))
    by_id = {r["id"]: r for r in everything}
    for pid, pack in sorted(packs.items()):
        r = by_id.get(pid)
        if r is None:
            pack_problems.append(f"{pid}: a pack for a recording the catalog does not list")
            continue
        names = [f["name"] for f in pack["recording"]["files"]]
        if pack["recording"]["ia_identifier"] != r["ia_identifier"] or names != [f.get("name") for f in r["files"]]:
            pack_problems.append(f"{pid}: the pack's files are not the catalog's files")
            continue
        for f, p in zip(r["files"], pack["recording"]["files"]):
            f["size"], f["sha1"] = p["size"], p["sha1"]
        r["offers"]["read_along"] = True
    # rights, reported whatever is applied
    pairs = translated_pairs(everything)
    reasons = {r["id"]: rights_reasons(r, pairs, term_years, year) for r in everything}
    out_ids = {i for i, why in reasons.items() if why}
    kept = [r for r in everything if rights == "none" or r["id"] not in out_ids]
    # grouping and ranking on what is published
    works, applied = group(kept, corrections)
    for r in kept:
        r["work"] = works[r["id"]]
    for n, r in enumerate(sorted(kept, key=_rank_key), 1):
        r["rank"] = n
    rule = {"rule": "death-year", "term_years": term_years, "year": year}
    if not is_date(copy.date):
        raise BuildError(f"the copy's date {copy.date!r} is not a catalog_date YYYY-MM-DD")
    cat = {"format": 1, "kind": KIND_ONE, "catalog_date": copy.date, "copy_sha256": copy.manifest_sha256,
           "downloads_read_at": copy.downloads_read_at, "tool": dict(TOOL), "selection": "all",
           "rights": rule if rights == "death-year" else {"rule": "none"},
           "left_out": {"no_audio": no_audio, "rights": len(everything) - len(kept)},
           "recordings": kept}
    # The builder never writes what the validator, and so the phone, refuses: an author id the store
    # cannot keep (#109), a recording too large for the store (#102), or any other fault of the input.
    refused = validate(cat)
    if refused:
        shown = "; ".join(refused[:20]) + (f"; and {len(refused) - 20} more" if len(refused) > 20 else "")
        raise BuildError(f"the catalog copy {copy.date} gives a catalog the phone would refuse: {shown}")
    report: dict = {"catalog_date": copy.date, "copy_sha256": copy.manifest_sha256}
    if previous is not None:
        before = {r["id"] for r in previous.get("recordings", [])}
        removed = sorted(before - {r["id"] for r in kept})
        report["previous"] = {"catalog_date": previous.get("catalog_date"), "recordings": len(before),
                              "removed": removed, "added": len({r["id"] for r in kept} - before)}
        if before and len(removed) > MAX_LOSS * len(before) and not allow_loss:
            raise BuildError(f"the catalog lost {len(removed)} of the {len(before)} recordings of the previous one "
                             f"(more than {MAX_LOSS:.0%}); pass --allow-loss if that is right")
    languages: dict = {}
    for r in kept:
        languages[r["language"]] = languages.get(r["language"], 0) + 1
    members: dict = {}
    for r in kept:
        members.setdefault(r["work"], []).append(r)
    several = sorted((m for m in members.values() if len(m) > 1), key=lambda m: m[0]["id"])
    rng = random.Random(SAMPLE_SEED)
    groups_sample = sorted(rng.sample(several, min(SAMPLE, len(several))), key=lambda m: m[0]["id"])
    misses = near_misses(kept, works)
    miss_reasons: dict = {}
    for m in misses:
        for why in m["why"].split("; "):
            miss_reasons[why] = miss_reasons.get(why, 0) + 1
    rng = random.Random(SAMPLE_SEED)
    misses_sample = sorted(rng.sample(misses, min(SAMPLE, len(misses))), key=lambda m: m["recordings"][0])
    kept_by_id = {r["id"]: r for r in kept}
    report["counts"] = {"recordings_in_copy": len(copy.records), "no_audio": no_audio, "published": len(kept),
                        "languages": dict(sorted(languages.items(), key=lambda kv: (-kv[1], kv[0]))),
                        "read_along": sorted(r["id"] for r in kept if r["offers"]["read_along"]),
                        "missing_files": sum(r["missing_files"] for r in kept),
                        "recordings_with_missing_files": sum(1 for r in kept if r["missing_files"]),
                        "files": sum(r["file_count"] for r in kept),
                        "files_by_full_url": sum(1 for r in kept for f in r["files"] if "url" in f),
                        "files_without_size": sum(1 for r in kept for f in r["files"] if f["size"] is None),
                        "archive_items_holding_audio": len({r["ia_identifier"] for r in kept} |
                                                           {_ARCHIVE_FILE.match(f["url"]).group(1) for r in kept
                                                            for f in r["files"]
                                                            if "url" in f and _ARCHIVE_FILE.match(f["url"])}),
                        "without_text_source": sum(1 for r in kept if r["text_source"] is None),
                        "text_source_kinds": _count(r["text_source"]["kind"] for r in kept if r["text_source"]),
                        "gutenberg_ids": sum(1 for r in kept if (r["text_source"] or {}).get("gutenberg_id")),
                        "titles_with_article_restored": sum(1 for r in kept if r["title"] != r["sort_title"]),
                        "authors_without_death_year": sum(1 for r in kept for a in r["authors"] if a["death_year"] is None),
                        "translators": sum(1 for r in kept for t in r["translators"]),
                        "translators_without_death_year": sum(1 for r in kept for t in r["translators"]
                                                              if t["death_year"] is None)}
    report["packs"] = {"read_along": sorted(r["id"] for r in kept if r["offers"]["read_along"]),
                       "problems": pack_problems}
    report["grouping"] = {
        "recordings": len(kept), "works": len(members), "works_with_several": len(several),
        "recordings_in_works_with_several": sum(len(m) for m in several),
        "largest": [{"work": m[0]["work"], "title": m[0]["title"], "recordings": len(m)}
                    for m in sorted(several, key=lambda m: (-len(m), m[0]["id"]))[:15]],
        "groups_sample": [{"work": m[0]["work"], "recordings": [r["id"] for r in m],
                           "detail": [_brief(r) for r in m]} for m in groups_sample],
        "near_misses": len(misses), "near_misses_by_reason": dict(sorted(miss_reasons.items())),
        "near_misses_sample": [dict(m, detail=[_brief(kept_by_id[i]) for i in m["recordings"]]) for m in misses_sample],
        **applied,
    }
    report["ranking"] = _ranking_report(kept, copy)
    left = sorted((r for r in everything if reasons[r["id"]]), key=_rank_key)
    by_reason: dict = {}
    for r in left:
        for why in reasons[r["id"]]:
            by_reason[why] = by_reason.get(why, 0) + 1
    report["rights"] = {"applied": cat["rights"], "rule": rule, "would_leave_out": len(left),
                        "of": len(everything), "by_reason": by_reason,
                        "by_language": _count(r["language"] for r in left),
                        "sample": [dict(_brief(r), reasons=reasons[r["id"]]) for r in left[:TOP]],
                        "all": [[r["id"], reasons[r["id"]]] for r in sorted(left, key=lambda r: r["id"])]}
    return Build(cat, report, everything)


def _count(values) -> dict:
    out: dict = {}
    for v in values:
        out[v] = out.get(v, 0) + 1
    return dict(sorted(out.items(), key=lambda kv: (-kv[1], str(kv[0]))))


# --- shapes -----------------------------------------------------------------------------------------

def dumps(value) -> bytes:
    return (json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False) + "\n").encode("utf-8")


def split(cat: dict) -> tuple[dict, dict[int, dict]]:
    """Shape 2: the index (every field but `files`) and a detail file per recording."""
    index = dict(cat, kind=KIND_INDEX, recordings=[{k: v for k, v in r.items() if k != "files"}
                                                   for r in cat["recordings"]])
    details = {r["id"]: {"format": 1, "kind": KIND_DETAIL, "catalog_date": cat["catalog_date"], "id": r["id"],
                         "files": r["files"]} for r in cat["recordings"]}
    return index, details


def join(index: dict, details: dict[int, dict]) -> dict:
    """Shape 1 again from shape 2: `files` goes back in its place, after `missing_files`."""
    recordings = []
    for r in index["recordings"]:
        out = {}
        for k, v in r.items():
            out[k] = v
            if k == "missing_files":
                out["files"] = details[r["id"]]["files"]
        recordings.append(out)
    return dict(index, kind=KIND_ONE, recordings=recordings)


def prepared(cat: dict) -> dict:
    """The small catalog of the prepared recordings, with the full catalog's ranks and works."""
    return dict(cat, selection="prepared", recordings=[r for r in cat["recordings"] if r["offers"]["read_along"]])


# --- validation -------------------------------------------------------------------------------------

def _is_int(v) -> bool:
    return isinstance(v, int) and not isinstance(v, bool)


def _is_count(v, least: int = 0) -> bool:
    return _is_int(v) and v >= least


def _is_str(v) -> bool:
    return isinstance(v, str)


MAX_PERSON_ID = 2_147_483_646  # core's CatalogReader: 2^31 - 2
# core's CompactCatalog: a recording's JSON, compact, as the store keeps it, is at most 8 MiB (`too_large`).
MAX_RECORD_BYTES = 8 << 20


def _json_bytes(record: dict) -> int:
    """The length of a recording's compact JSON in UTF-8, as the phone's store keeps it."""
    try:
        return len(json.dumps(record, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
    except (TypeError, ValueError):
        return 0  # not JSON at all: the field checks say what is wrong


def _check_person(p, where: str, problems: list[str]) -> None:
    if not isinstance(p, dict):
        problems.append(f"{where}: not an object")
        return
    # 1 to 2147483646 or null: the phone's store keeps it as id + 1, 0 for none, in a signed 32-bit
    # number, and core refuses anything else (`field`, #109).
    if "id" not in p or not (p["id"] is None or (_is_int(p["id"]) and 1 <= p["id"] <= MAX_PERSON_ID)):
        problems.append(f"{where}.id")
    for k in ("first_name", "last_name"):
        if not _is_str(p.get(k)):
            problems.append(f"{where}.{k}")
    for k in ("born", "died"):
        if k not in p or not (p[k] is None or _is_str(p[k])):
            problems.append(f"{where}.{k}")
    if "death_year" not in p or not (p["death_year"] is None or _is_int(p["death_year"])):
        problems.append(f"{where}.death_year")


def _check_files(files, reader_ids: set, where: str, problems: list[str]) -> None:
    if not isinstance(files, list):
        problems.append(f"{where}.files: not a list")
        return
    for n, f in enumerate(files):
        w = f"{where}.files[{n}]"
        if not isinstance(f, dict):
            problems.append(f"{w}: not an object")
            continue
        if not _is_str(f.get("title")):
            problems.append(f"{w}.title")
        if not _is_count(f.get("seconds")):
            problems.append(f"{w}.seconds")
        readers = f.get("readers")
        if not isinstance(readers, list) or not all(_is_int(i) for i in readers):
            problems.append(f"{w}.readers")
        elif not set(readers) <= reader_ids:
            problems.append(f"{w}.readers: a reader not among the recording's readers")
        has_name, has_url = "name" in f, "url" in f
        if has_name == has_url:
            problems.append(f"{w}: needs exactly one of name and url")
        elif not (_is_str(f.get("name") or f.get("url")) and (f.get("name") or f.get("url"))):
            problems.append(f"{w}: an empty address")
        if "size" not in f or not (f["size"] is None or _is_count(f["size"])):
            problems.append(f"{w}.size")
        if "sha1" not in f or not (f["sha1"] is None or (_is_str(f["sha1"]) and _HEX40.match(f["sha1"]))):
            problems.append(f"{w}.sha1")


def _check_recording(r, kind: str, details, problems: list[str]) -> None:
    where = f"recording {r.get('id') if isinstance(r, dict) else '?'}"
    if not isinstance(r, dict):
        problems.append(f"{where}: not an object")
        return
    for k in ("title", "sort_title", "language", "description", "ia_identifier", "librivox_url"):
        if not _is_str(r.get(k)):
            problems.append(f"{where}.{k}")
    for k in ("authors", "translators"):
        people = r.get(k)
        if not isinstance(people, list):
            problems.append(f"{where}.{k}: not a list")
        else:
            for n, p in enumerate(people):
                _check_person(p, f"{where}.{k}[{n}]", problems)
    readers = r.get("readers")
    reader_ids = set()
    if not isinstance(readers, list) or not all(isinstance(x, dict) and _is_int(x.get("id")) and _is_str(x.get("name"))
                                                for x in readers):
        problems.append(f"{where}.readers")
    else:
        reader_ids = {x["id"] for x in readers}
    if not isinstance(r.get("one_reader"), bool):
        problems.append(f"{where}.one_reader")
    for k in ("seconds", "file_count", "missing_files"):
        if not _is_count(r.get(k)):
            problems.append(f"{where}.{k}")
    for k in ("downloads", "downloads_month"):
        if k not in r or not (r[k] is None or _is_count(r[k])):
            problems.append(f"{where}.{k}")
    for k in ("rank", "work"):
        if not _is_count(r.get(k), 1):
            problems.append(f"{where}.{k}")
    genres = r.get("genres")
    if not isinstance(genres, list) or not all(_is_str(g) for g in genres):
        problems.append(f"{where}.genres")
    ts = r.get("text_source", "missing")
    if ts == "missing" or not (ts is None or (isinstance(ts, dict) and _is_str(ts.get("url"))
                                              and ts.get("kind") in ("gutenberg", "archive", "other")
                                              and "gutenberg_id" in ts
                                              and (ts["gutenberg_id"] is None or _is_count(ts["gutenberg_id"], 1)))):
        problems.append(f"{where}.text_source")
    offers = r.get("offers")
    if not isinstance(offers, dict) or not all(isinstance(offers.get(k), bool) for k in ("read_along", "transcript", "text")):
        problems.append(f"{where}.offers")
    files = None
    if kind == KIND_ONE:
        files = r.get("files")
        _check_files(files, reader_ids, where, problems)
    else:
        if "files" in r:
            problems.append(f"{where}: an index holds no files")
        if details is not None:
            d = details.get(r.get("id"))
            if d is None:
                problems.append(f"{where}: no detail file")
            else:
                before = len(problems)
                if not isinstance(d, dict) or d.get("format") != 1 or d.get("kind") != KIND_DETAIL:
                    problems.append(f"{where}: the detail file is not a detail file of format 1")
                elif d.get("id") != r.get("id"):
                    problems.append(f"{where}: the detail file names recording {d.get('id')}")
                elif not is_date(d.get("catalog_date")):
                    problems.append(f"{where}: the detail file's catalog_date {d.get('catalog_date')!r} is not a date YYYY-MM-DD")
                else:
                    files = d.get("files")
                    _check_files(files, reader_ids, f"{where} detail", problems)
                if len(problems) > before:
                    files = None
    if isinstance(files, list):
        if r.get("file_count") != len(files):
            problems.append(f"{where}.file_count is not the number of files")
        if r.get("one_reader") is True:
            firsts = [f.get("readers") for f in files if isinstance(f, dict)]
            if not firsts or not (isinstance(firsts[0], list) and len(firsts[0]) == 1) or any(x != firsts[0] for x in firsts):
                problems.append(f"{where}.one_reader is true but the files do not all name one reader")


_DATE = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}")


def is_date(value) -> bool:
    """A catalog date: YYYY-MM-DD in ASCII digits, nothing else (docs/formats.md section 15). The same
    rule as core's CatalogReader.isDate: the phone names its catalog files by it."""
    return isinstance(value, str) and _DATE.fullmatch(value) is not None


def validate(cat, details: dict | None = None) -> list[str]:
    """What is wrong with a published catalog file (and, for an index, its detail files)."""
    problems: list[str] = []
    if not isinstance(cat, dict):
        return ["not a JSON object"]
    if not (_is_int(cat.get("format")) and cat.get("format") == 1):
        return ["format is not 1"]
    kind = cat.get("kind")
    if kind not in (KIND_ONE, KIND_INDEX):
        return [f"kind {kind!r} is not a catalog"]
    if not is_date(cat.get("catalog_date")):
        problems.append(f"catalog_date: {cat.get('catalog_date')!r} is not a date YYYY-MM-DD")
    if not _is_str(cat.get("downloads_read_at")):
        problems.append("downloads_read_at")
    if not (_is_str(cat.get("copy_sha256")) and _HEX64.match(cat["copy_sha256"])):
        problems.append("copy_sha256")
    tool = cat.get("tool")
    if not (isinstance(tool, dict) and _is_str(tool.get("name")) and _is_str(tool.get("version"))):
        problems.append("tool")
    if cat.get("selection") not in ("all", "prepared"):
        problems.append("selection")
    rights = cat.get("rights")
    if not (isinstance(rights, dict) and (rights.get("rule") == "none" or (
            rights.get("rule") == "death-year" and _is_count(rights.get("term_years")) and _is_int(rights.get("year"))))):
        problems.append("rights")
    left = cat.get("left_out")
    if not (isinstance(left, dict) and _is_count(left.get("no_audio")) and _is_count(left.get("rights"))):
        problems.append("left_out")
    recordings = cat.get("recordings")
    if not isinstance(recordings, list):
        return problems + ["recordings: not a list"]
    last, ranks, ids = 0, set(), set()
    for r in recordings:
        rid = r.get("id") if isinstance(r, dict) else None
        if not _is_count(rid, 1) or rid <= last:
            problems.append(f"recording ids are not whole numbers in increasing order at {rid!r}")
        else:
            last = rid
            ids.add(rid)
        _check_recording(r, kind, details, problems)
        if isinstance(r, dict):
            size = _json_bytes(r)
            if size > MAX_RECORD_BYTES:
                problems.append(f"recording {rid}: too_large: its JSON is {size} bytes, over {MAX_RECORD_BYTES}")
        if isinstance(r, dict) and _is_int(r.get("rank")):
            if r["rank"] in ranks:
                problems.append(f"recording {rid}: rank {r['rank']} is repeated")
            ranks.add(r["rank"])
    if cat.get("selection") == "all":
        for r in recordings:
            if isinstance(r, dict) and _is_int(r.get("work")) and r["work"] not in ids:
                problems.append(f"recording {r.get('id')}: work {r['work']} is not a recording of the catalog")
    return problems


def loads(data: bytes):
    return pack_validate.loads_pack(data)


def validate_bytes(data: bytes, details: dict | None = None) -> list[str]:
    try:
        value = loads(data)
    except pack_validate.PackJsonError as error:
        return [f"not JSON: {error}"]
    return validate(value, details)


def validate_file(path: Path | str) -> list[str]:
    path = Path(path)
    try:
        value = loads(path.read_bytes())
    except pack_validate.PackJsonError as error:
        return [f"not JSON: {error}"]
    details = None
    if isinstance(value, dict) and value.get("kind") == KIND_INDEX:
        details = {}
        for p in sorted((path.parent / "recordings").glob("*.json")):
            try:
                d = loads(p.read_bytes())
            except pack_validate.PackJsonError as error:
                return [f"{p.name}: not JSON: {error}"]
            details[_int(p.stem)] = d
    return validate(value, details)


# --- writing and measuring --------------------------------------------------------------------------

def _gz(body: bytes) -> int:
    return len(gzip.compress(body, 9, mtime=0))


def _xz(body: bytes) -> int:
    return len(lzma.compress(body, preset=9))


def _bz2(body: bytes) -> int:
    return len(bz2.compress(body, 9))


def _write(path: Path, body: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists() and path.read_bytes() == body:
        return
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_bytes(body)
    tmp.replace(path)


def sizes(cat: dict, index_body: bytes, detail_bodies: dict[int, bytes], one_body: bytes, small_body: bytes) -> dict:
    files_part = b"".join(dumps(r["files"]) for r in cat["recordings"])
    search = "\n".join("\n".join([r["title"], ", ".join(_name(a) for a in r["authors"]), r["description"]])
                       for r in cat["recordings"]).encode("utf-8")
    titles_authors = "\n".join(r["title"] + "\n" + ", ".join(_name(a) for a in r["authors"])
                               for r in cat["recordings"]).encode("utf-8")
    descriptions = "\n".join(r["description"] for r in cat["recordings"]).encode("utf-8")
    no_description = dumps(dict(cat, recordings=[{k: v for k, v in r.items() if k not in ("files", "description")}
                                                 for r in cat["recordings"]]))
    detail_sizes = sorted(len(b) for b in detail_bodies.values())
    detail_gz = [_gz(b) for b in detail_bodies.values()]
    return {
        "one_file": {"files": 1, "bytes": len(one_body), "gzip": _gz(one_body), "xz": _xz(one_body),
                     "bz2": _bz2(one_body), "audio_files_part_bytes": len(files_part)},
        "split": {"files": 1 + len(detail_bodies), "index_bytes": len(index_body), "index_gzip": _gz(index_body),
                  "index_xz": _xz(index_body), "details_bytes": sum(detail_sizes),
                  "details_gzip_each_summed": sum(detail_gz),
                  "detail_median_bytes": statistics.median(detail_sizes) if detail_sizes else 0,
                  "detail_largest_bytes": detail_sizes[-1] if detail_sizes else 0,
                  "detail_median_gzip": statistics.median(detail_gz) if detail_gz else 0,
                  "total_bytes": len(index_body) + sum(detail_sizes)},
        "index_without_description": {"bytes": len(no_description), "gzip": _gz(no_description)},
        "prepared": {"bytes": len(small_body), "gzip": _gz(small_body)},
        "search_text": {"bytes": len(search), "gzip": _gz(search), "title_author_bytes": len(titles_authors),
                        "description_bytes": len(descriptions)},
    }


def _lines_for(r: dict) -> str:
    b = _brief(r)
    people = ", ".join(b["authors"]) + (f" (tr. {', '.join(b['translators'])})" if b["translators"] else "")
    return (f"  {b['id']:>6}  {b['title']} | {people} | {b['language']} | {b['hours']} h, {b['files']} files, "
            f"{'one reader' if b['one_reader'] else str(b['readers']) + ' readers'} | downloads {b['downloads']} | "
            f"text {b['text'] or '-'}")


def _text_reports(result: Build) -> dict[str, str]:
    by_id = {r["id"]: r for r in result.catalog["recordings"]}
    g = result.report["grouping"]
    groups = [f"{g['works_with_several']} works have more than one recording; {g['works']} works in all, from "
              f"{g['recordings']} recordings. A sample of {len(g['groups_sample'])} groups the rule made:\n"]
    for s in g["groups_sample"]:
        groups.append(f"work {s['work']}:")
        groups.extend(_lines_for(by_id[i]) for i in s["recordings"])
        groups.append("")
    misses = [f"{g['near_misses']} sets of recordings in one language whose titles agree once brackets and "
              f"subtitles are dropped but which the rule did not make one work. By reason: "
              f"{json.dumps(g['near_misses_by_reason'], ensure_ascii=False)}. A sample of {len(g['near_misses_sample'])}:\n"]
    for m in g["near_misses_sample"]:
        misses.append(f"works {m['works']} — {m['why']}")
        misses.extend(_lines_for(by_id[i]) for i in m["recordings"])
        misses.append("")
    rk = result.report["ranking"]

    def table(rows):
        return [f"  {n:>3}. {str(b['downloads']):>9}  {b['downloads_month'] or 0:>6}/30d  {(b.get('publicdate') or '')[:10]}  "
                f"{b['id']:>6}  {b['title']} — {', '.join(b['authors'])} [{b['language']}]"
                f"{'  <' + ', '.join(b['flags']) + '>' if b.get('flags') else ''}" for n, b in enumerate(rows, 1)]

    ranking = ["Top 50 by all-time download count (count, last 30 days, uploaded, id, title):"] + table(rk["top"])
    ranking += ["", "Top 20 English:"] + table(rk["top_english"])
    ranking += ["", "For comparison, top 50 by downloads in the last 30 days:"] + table(rk["top_by_month"])
    ranking += ["", f"Upload years in the top 50: {rk['top_upload_years']}",
                f"Recordings without a count: {rk['without_count']}; median count {rk['median_downloads']}"]
    rt = result.report["rights"]
    rights = [f"Rule {rt['rule']}, applied: {rt['applied']}. It would leave out {rt['would_leave_out']} of "
              f"{rt['of']} recordings. By reason (a recording can have several): {rt['by_reason']}",
              f"By language: {json.dumps(rt['by_language'], ensure_ascii=False)}", "",
              "The 50 most downloaded it would leave out:"]
    rights += [f"  {b['id']:>6}  {b['title']} — {', '.join(b['authors'])}"
               f"{' (tr. ' + ', '.join(b['translators']) + ')' if b['translators'] else ''} [{b['language']}] "
               f"downloads {b['downloads']}: {', '.join(b['reasons'])}" for b in rt["sample"]]
    return {"groups-sample.txt": "\n".join(groups) + "\n", "near-misses-sample.txt": "\n".join(misses) + "\n",
            "ranking.txt": "\n".join(ranking) + "\n", "rights.txt": "\n".join(rights) + "\n"}


def write(result: Build, folder: Path, source: Path | None = None) -> Path:
    """Write both shapes, the prepared catalog, the report and its text samples under `folder`.

    The whole set is written into `<folder>.building-<pid>` first and only then put in place of
    `folder` (the old one is moved aside to `<folder>.previous-<pid>` and removed), so a run stopped
    part-way never leaves the files of two builds side by side: `folder` holds either the old build or
    the new one. A run stopped between the two renames puts the old one back; one killed outright there
    leaves it under `.previous-<pid>`, and the next run puts it back before it starts. Each run stages
    under its own process id, so two builders never share a folder, and a run removes only the
    leftovers of runs that are no longer running.
    `source`, the catalog copy the build was read from, is never replaced: a `folder` that is that
    copy, lies inside it or holds it is refused before anything is written."""
    folder = Path(folder)
    if source is not None:
        target, copy = folder.resolve(), Path(source).resolve()
        if target == copy or copy in target.parents or target in copy.parents:
            raise BuildError(f"refusing to write the published catalog to {folder}: that is, or holds, or lies inside "
                             f"the catalog copy {source} it was built from")
    _put_right(folder)
    staging = folder.with_name(f"{folder.name}.building-{os.getpid()}")
    previous = folder.with_name(f"{folder.name}.previous-{os.getpid()}")
    try:
        _write_set(result, staging)
        if folder.exists():
            os.replace(folder, previous)
        try:
            os.replace(staging, folder)
        except BaseException:
            if previous.exists() and not folder.exists():
                os.replace(previous, folder)  # the old build back in place (#132)
            raise
    finally:
        shutil.rmtree(staging, ignore_errors=True)
    shutil.rmtree(previous, ignore_errors=True)
    return folder


def _running(pid: int) -> bool:
    try:
        os.kill(pid, 0)
    except ProcessLookupError:
        return False
    except PermissionError:
        return True
    return True


def _put_right(folder: Path) -> None:
    """Undo what runs that are no longer running left beside `folder`: an old build moved aside by a run
    killed between its two renames goes back in place (when `folder` is missing), and staging folders
    and old builds that are no longer needed are removed. Folders of a running builder are left alone.
    (`.building` and `.previous` without a process id are the names before #132.)"""
    pattern = re.compile(re.escape(folder.name) + r"\.(building|previous)(?:-([0-9]+))?")
    leftovers = []
    for path in sorted(folder.parent.glob(folder.name + ".*")) if folder.parent.is_dir() else []:
        m = pattern.fullmatch(path.name)
        if m and path.is_dir() and not (m.group(2) and _running(int(m.group(2)))):
            leftovers.append((m.group(1), path))
    for kind, path in leftovers:
        if kind == "previous" and not folder.exists():
            os.replace(path, folder)
        else:
            shutil.rmtree(path)


def _write_set(result: Build, folder: Path) -> None:
    cat = result.catalog
    one_body = dumps(cat)
    index, details = split(cat)
    index_body = dumps(index)
    detail_bodies = {i: dumps(d) for i, d in details.items()}
    small_body = dumps(prepared(cat))
    _write(folder / "one-file" / "catalog.json", one_body)
    _write(folder / "split" / "index.json", index_body)
    detail_dir = folder / "split" / "recordings"
    wanted = {f"{i}.json" for i in detail_bodies}
    if detail_dir.exists():
        for old in detail_dir.glob("*.json"):
            if old.name not in wanted:
                old.unlink()
    for i, body in detail_bodies.items():
        _write(detail_dir / f"{i}.json", body)
    _write(folder / "prepared" / "catalog.json", small_body)
    result.report["sizes"] = sizes(cat, index_body, detail_bodies, one_body, small_body)
    _write(folder / "report.json", (json.dumps(result.report, ensure_ascii=False, indent=1) + "\n").encode("utf-8"))
    for name, text in _text_reports(result).items():
        _write(folder / name, text.encode("utf-8"))


def published_dir(date: str) -> Path:
    return paths.data_dir() / "published" / date


def _summary(result: Build, folder: Path) -> str:
    r = result.report
    s = r["sizes"]
    mb = lambda n: f"{n / 1e6:.1f} MB"
    return "\n".join([
        f"wrote {folder}",
        f"recordings: {r['counts']['published']} published of {r['counts']['recordings_in_copy']} "
        f"({r['counts']['no_audio']} without audio); {len(r['counts']['languages'])} languages",
        f"works: {r['grouping']['works']}, with more than one recording: {r['grouping']['works_with_several']}",
        f"one file: {mb(s['one_file']['bytes'])}, gzip {mb(s['one_file']['gzip'])}",
        f"split: index {mb(s['split']['index_bytes'])}, gzip {mb(s['split']['index_gzip'])}; "
        f"{s['split']['files'] - 1} detail files, {mb(s['split']['details_bytes'])}",
        f"search text: {mb(s['search_text']['bytes'])}, of which descriptions {mb(s['search_text']['description_bytes'])}",
        f"rights rule would leave out {r['rights']['would_leave_out']}: {r['rights']['by_reason']}",
    ])


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.catalog_build", description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="what", required=True)
    b = sub.add_parser("build", help="build the published catalog from a catalog copy")
    b.add_argument("--catalog", help="the copy's date, YYYY-MM-DD, never a path (default: the latest)")
    b.add_argument("--rights", choices=("none", "death-year"), default="none")
    b.add_argument("--term-years", type=int, default=TERM_YEARS)
    b.add_argument("--corrections", default=str(CORRECTIONS))
    b.add_argument("--previous", help="the previous published catalog.json, to refuse a large loss")
    b.add_argument("--allow-loss", action="store_true")
    v = sub.add_parser("validate", help="check a published catalog file")
    v.add_argument("file")
    args = parser.parse_args(argv)
    try:
        if args.what == "validate":
            problems = validate_file(args.file)
            for p in problems[:50]:
                print(p)
            print("valid" if not problems else f"{len(problems)} problems")
            return 0 if not problems else 1
        date = args.catalog or catalog.latest_date()
        if not is_date(date):
            # A path here would make the copy's folder and the published folder one and the same (#129).
            raise BuildError(f"--catalog takes the copy's date, YYYY-MM-DD (as under data/catalog/), not {date!r}")
        copy = catalog.load(catalog.catalog_dir(date))
        previous = loads(Path(args.previous).read_bytes()) if args.previous else None
        result = build(copy, load_packs(), load_corrections(args.corrections), rights=args.rights,
                       term_years=args.term_years, previous=previous, allow_loss=args.allow_loss)
        folder = write(result, published_dir(date), source=copy.folder)
        print(_summary(result, folder))
    except (BuildError, catalog.CatalogError, pack_validate.PackJsonError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
