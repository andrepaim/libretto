"""The Phase 0 test set and the screening-survey draw, chosen by a written rule from a catalog copy.

    python -m libretto_tools.testset select [--catalog <date>]     -> testset/<date>/testset.json
    python -m libretto_tools.testset survey [--catalog <date>] [--seed S] [--size 60] [--top 50]
                                                                    -> testset/<date>/survey.json
    python -m libretto_tools.testset markdown [--catalog <date>]   the tables of docs/phase0-test-set.md

Both read only a catalog copy (`libretto_tools.catalog`), checked against its manifest, and the same
copy always gives the same output. Nothing is fetched.

The rule (version RULE_VERSION), applied to every recording of the copy in this order. A recording
leaves at the first condition it fails, and that condition is the reason recorded for it:

1. English: the catalog's `language` is exactly "English".
2. Project Gutenberg book link: `url_text_source` is on gutenberg.org or its old name gutenberg.net
   (any subdomain), and a book number can be read from the path: /ebooks/N, /etext/N, /files/N/,
   /cache/epub/N/, /dirs/.../N/ or the mirrors' form /d/d/.../N/ (every digit of N but the last). Gutenberg Australia, Projekt-Gutenberg and other sites are other
   projects and do not count, nor do Gutenberg links to an author, a search or a file with no number.
3. One reader: every section lists exactly one reader and it is the same reader (by LibriVox reader
   id) in all of them. A recording with no sections, or a section with no reader, fails.
4. Prose: none of its genres (by LibriVox genre id, so that "Plays > Romance" is not "Romance") is
   in POETRY_GENRES or DRAMA_GENRES, and it has at least one genre (with none, its form is unknown).
5. Not credited to Various: no author is the catalog's pseudo-author "Various" (a collection of
   several authors has no single author to count once).
6. At most 8 hours: `totaltimesecs` is at most 28,800.
7. Not an opened work: its Gutenberg number is not one of OPENED_GUTENBERG, and it is not by the
   author of an opened work with a title that contains one of that work's titles (OPENED_WORKS: the
   book's title, and for the story collections each story in them), compared as rule-N1 words.
8. Has an Archive download count: its Internet Archive identifier is in the copy of the
   `librivoxaudio` collection's counts.

The recordings left are taken in order of downloads, most first; equal counts go by the lower
LibriVox id. A recording is taken unless an author of it already has a recording taken ("author
already taken"). Two author entries are the same author when they have the same LibriVox author id,
or the same first and last name as rule-N1 words and the same birth and death years as the catalog
gives them (the catalog has two poets called James Thomson). The first ten taken are the list: ranks 1 to 6 are
the test, 7 to 10 the reserve. The next ten are recorded as those that just missed.

`choices` reruns the rule with one reading changed at a time and reports which works that lets in
or keeps out of the ten. `--set choice=reading` takes another reading of a choice (DEFAULTS and
ALTERNATIVES list them).

The survey (proposal, section 11, "Also in this phase"): the group is every recording that passes
conditions 1 to 3. Left out of the draw: every opened work (condition 7), the `top` most downloaded
recordings of the group, the twenty recordings of the selection, and every recording of the same work
as any of those (same Gutenberg number, or same author and title once a "version N" is removed). The
draw is `random.Random(seed).sample` of `size` from the rest, in increasing id order.
"""
from __future__ import annotations

import argparse
import json
import random
import re
import sys
from pathlib import Path
from urllib.parse import urlparse

from . import catalog, norm, paths

RULE_VERSION = "1"
MAX_SECONDS = 8 * 3600
TEST_SIZE, RESERVE_SIZE, NEXT_SIZE = 6, 4, 10
SURVEY_SEED = "libretto-phase0-survey-2026-11-30"

# LibriVox's genre tree, as its advanced search lists it (https://librivox.org/search, 2026-11-30).
POETRY_GENRES = {
    25: "Poetry", 43: "Children's Fiction > Poetry", 62: "Poetry > Anthologies", 63: "Poetry > Single author",
    64: "Poetry > Ballads", 65: "Poetry > Elegies & Odes", 66: "Poetry > Epics", 67: "Poetry > Free Verse",
    68: "Poetry > Lyric", 69: "Poetry > Narratives", 70: "Poetry > Sonnets",
    71: "Poetry > Multi-version (Weekly and Fortnightly poetry)",
}
DRAMA_GENRES = {
    7: "Dramatic Readings", 24: "Plays", 57: "Plays > Comedy", 58: "Plays > Drama", 59: "Plays > Romance",
    60: "Plays > Comedy > Satire", 61: "Plays > Drama > Tragedy",
}
# For the alternatives only.
NONFICTION_GENRES = {2, 36, 47, 48, 49, 50, 51, 56, 73, 74, 144, 145} | set(range(77, 144))
FICTION_GENRES = ({1, 3, 5, 6} | set(range(8, 24)) | set(range(26, 36)) | set(range(37, 47))
                  | {52, 53, 54, 55, 72, 75, 76}) - set(POETRY_GENRES) - set(DRAMA_GENRES)
COLLECTION_GENRES = {11: "Fantastic Fiction > Myths, Legends & Fairy Tales",
                     39: "Children's Fiction > Myths, Legends & Fairy Tales", 31: "Short Stories",
                     75: "Short Stories > Anthologies", 76: "Short Stories > Single Author Collections",
                     46: "Children's Fiction > Short works", 84: "*Non-fiction > Essays & Short Works",
                     120: "*Non-fiction > Literary Collections > Essays",
                     121: "*Non-fiction > Literary Collections > Short non-fiction"}
CHILDREN_GENRES = {1} | set(range(37, 47))

# Works used while building the tools. Every recording of them counts as opened.
OPENED_GUTENBERG = {40745, 36034, 11, 84, 98, 1342, 1661}
OPENED_WORKS = [
    # (author's last name as rule-N1 words, or a prefix ending in "*"; the book's own titles; the parts of it)
    ("dosto*", ["short stories", "white nights and other stories", "honest thief and other stories"],
     ["white nights", "notes from underground", "notes from the underground", "faint heart",
      "christmas tree and a wedding", "polzunkov", "little hero", "prohartchin", "honest thief",
      "novel in nine letters", "unpleasant predicament", "another mans wife", "heavenly christmas tree",
      "peasant marey", "crocodile", "bobok", "dream of a ridiculous man"]),
    ("carroll", ["alices adventures in wonderland", "alice in wonderland"], []),
    ("shelley", ["frankenstein"], []),
    ("dickens", ["tale of two cities"], []),
    ("austen", ["pride and prejudice"], []),
    ("doyle", ["adventures of sherlock holmes"],
     ["scandal in bohemia", "red headed league", "case of identity", "boscombe valley mystery",
      "five orange pips", "man with the twisted lip", "blue carbuncle", "speckled band", "engineers thumb",
      "noble bachelor", "beryl coronet", "copper beeches"]),
]

DEFAULTS = {
    "nonfiction": "included",
    "translations": "included",
    "collections": "included",
    "children": "included",
    "various": "excluded",
    "no_genre": "excluded",
    "versions": "each recording",
    "opened_parts": "excluded",
}
ALTERNATIVES = {
    "nonfiction": "excluded",
    "translations": "excluded",
    "collections": "excluded",
    "children": "excluded",
    "various": "one author",
    "no_genre": "included",
    "versions": "top recording of its work only",
    "opened_parts": "included",
}
CHOICE_TEXT = {
    "nonfiction": "Non-fiction is prose. Alternative: leave out a recording with a non-fiction genre and no fiction genre.",
    "translations": "A translation into English is English prose. Alternative: leave out a recording that lists a translator.",
    "collections": "A collection of stories, tales or essays by one author is one work. Alternative: leave out a recording "
                   "with a short-story, fairy-tale, short-works or essay genre (COLLECTION_GENRES).",
    "children": "Children's fiction is prose. Alternative: leave out a recording with a Children's Fiction genre.",
    "various": "A recording credited to Various has no single author and is left out. Alternative: count Various as "
               "one author, so at most one such recording is taken.",
    "no_genre": "A recording with no genre is not known to be prose and is left out. Alternative: count it as prose.",
    "versions": "Each recording is judged on its own, so the second recording of a work can be taken when the first "
                "fails a condition (several readers, too long). Alternative: only the most-downloaded English recording "
                "of each work (same Gutenberg number, or same author and title once a version number is removed) can be taken.",
    "opened_parts": "A recording of one story from an opened collection (The Crocodile, The Speckled Band) is an opened "
                    "work. Alternative: only recordings of the whole opened books are left out.",
}


# --- the parts of the rule ----------------------------------------------------------------------

_PG_PATH = [re.compile(p) for p in (r"^/ebooks/(\d+)(?:[./]|$)", r"^/etext/(\d+)(?:[./]|$)", r"^/files/(\d+)/",
                                    r"^/cache/epub/(\d+)/", r"^/dirs/(?:[^/]+/)*?(\d+)/[^/]*$")]


def gutenberg_number(url: str) -> int | None:
    """The Project Gutenberg book number a text link names, or None (condition 2)."""
    try:
        parsed = urlparse((url or "").strip())
    except ValueError:
        return None
    host = (parsed.hostname or "").lower()
    if not any(host == d or host.endswith("." + d) for d in ("gutenberg.org", "gutenberg.net")):
        return None
    for pattern in _PG_PATH:
        m = pattern.match(parsed.path)
        if m:
            return int(m.group(1))
    # The mirrors' directory form: every digit but the last, then the number (/2/5/6/2/25624/).
    m = re.match(r"^/((?:\d/)+)(\d+)(?:/|$)", parsed.path)
    if m and m.group(1).replace("/", "") == m.group(2)[:-1]:
        return int(m.group(2))
    return None


def title_words(text: str) -> str:
    return " ".join(norm.words(text or ""))


def _contains(haystack: str, phrase: str) -> bool:
    return f" {phrase} " in f" {haystack} "


def one_reader(rec: dict) -> bool:
    return rec["section_count"] > 0 and rec["sections_without_reader"] == 0 and len(rec["readers"]) == 1 \
        and rec["readers"][0]["sections"] == rec["section_count"]


def form(rec: dict) -> str:
    ids = set(rec.get("genre_ids") or [])
    if ids & set(POETRY_GENRES):
        return "poetry"
    if ids & set(DRAMA_GENRES):
        return "drama"
    if not ids:
        return "no genre"
    return "prose"


def _name(person: dict) -> str:
    return title_words(f"{person.get('first_name', '')} {person.get('last_name', '')}")


def author_keys(rec: dict) -> set:
    keys = set()
    for a in rec["authors"]:
        if a.get("id") is not None:
            keys.add(("id", a["id"]))
        keys.add(("name", _name(a), a.get("dob", ""), a.get("dod", "")))
    return keys


def various(rec: dict) -> bool:
    return any(_name(a) == "various" for a in rec["authors"])


def opened(rec: dict, parts: bool = True) -> bool:
    if gutenberg_number(rec["url_text_source"]) in OPENED_GUTENBERG:
        return True
    title = title_words(rec["title"])
    last_names = [title_words(a.get("last_name", "")) for a in rec["authors"]]
    for author, books, stories in OPENED_WORKS:
        if author.endswith("*"):
            match = any(n.startswith(author[:-1]) for n in last_names)
        else:
            match = author in last_names
        if match and any(_contains(title, t) for t in books + (stories if parts else [])):
            return True
    return False


def stripped_title(rec: dict) -> str:
    t = title_words(rec["title"])
    t = re.sub(r"\b(?:version|vers|v) \d+\b", " ", t)
    t = re.sub(r"\b(?:unabridged|abridged)\b", " ", t)
    return " ".join(t.split())


def works_of(records: list[dict]) -> dict[int, int]:
    """Recording id -> work id (the lowest recording id of the work). Same work: the same Gutenberg
    number, or an author in common and the same title once a version number is removed."""
    parent = {r["id"]: r["id"] for r in records}

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    def union(a, b):
        a, b = find(a), find(b)
        if a != b:
            parent[max(a, b)] = min(a, b)

    seen: dict = {}
    for r in sorted(records, key=lambda r: r["id"]):
        keys = []
        n = gutenberg_number(r["url_text_source"])
        if n is not None:
            keys.append(("pg", n))
        title = stripped_title(r)
        keys += [("title", k, title) for k in author_keys(r) if k[0] == "name"]
        for k in keys:
            if k in seen:
                union(seen[k], r["id"])
            else:
                seen[k] = r["id"]
    return {r["id"]: find(r["id"]) for r in records}


# --- the selection ------------------------------------------------------------------------------

def _order(downloads: dict, rec: dict):
    return (-downloads.get(rec["ia_identifier"], -1), rec["id"])


def _conditions(options: dict, downloads: dict, records: list[dict]):
    """The conditions in order: (step name, reason when failed, test)."""
    def prose(r):
        f = form(r)
        return f == "prose" or (f == "no genre" and options["no_genre"] == "included")

    def prose_reason(r):
        f = form(r)
        return "no genre given" if f == "no genre" else f"not prose: {f}"

    out = [
        ("English", lambda r: "not English", lambda r: r["language"] == "English"),
        ("Project Gutenberg book link", lambda r: "no Project Gutenberg book link",
         lambda r: gutenberg_number(r["url_text_source"]) is not None),
        ("one reader", lambda r: ("a section with no reader listed" if r["sections_without_reader"] or not r["section_count"]
                                  else "more than one reader"), one_reader),
        ("prose", prose_reason, prose),
    ]
    if options["nonfiction"] == "excluded":
        out.append(("not non-fiction", lambda r: "non-fiction",
                    lambda r: not (set(r["genre_ids"]) & NONFICTION_GENRES and not set(r["genre_ids"]) & FICTION_GENRES)))
    if options["translations"] == "excluded":
        out.append(("not a translation", lambda r: "a translation", lambda r: not r["translators"]))
    if options["collections"] == "excluded":
        out.append(("not a collection", lambda r: "a collection", lambda r: not set(r["genre_ids"]) & set(COLLECTION_GENRES)))
    if options["children"] == "excluded":
        out.append(("not children's fiction", lambda r: "children's fiction",
                    lambda r: not set(r["genre_ids"]) & CHILDREN_GENRES))
    if options["various"] == "excluded":
        out.append(("not credited to Various", lambda r: "credited to Various", lambda r: not various(r)))
    out += [
        ("at most 8 hours", lambda r: "longer than 8 hours" if r["seconds"] is not None else "no length given",
         lambda r: r["seconds"] is not None and r["seconds"] <= MAX_SECONDS),
        ("not an opened work", lambda r: "an opened work", lambda r: not opened(r, options["opened_parts"] == "excluded")),
        ("has an Archive download count", lambda r: "no Archive download count",
         lambda r: r["ia_identifier"] in downloads),
    ]
    if options["versions"] != "each recording":
        english = [r for r in records if r["language"] == "English" and r["ia_identifier"] in downloads]
        work = works_of(english)
        top: dict[int, dict] = {}
        for r in english:
            w = work[r["id"]]
            if w not in top or _order(downloads, r) < _order(downloads, top[w]):
                top[w] = r
        out.append(("top recording of its work", lambda r: "not the top recording of its work",
                    lambda r: r["id"] in work and top[work[r["id"]]]["id"] == r["id"]))
    return out


def _entry(rec: dict, downloads: dict) -> dict:
    reader = rec["readers"][0] if len(rec["readers"]) == 1 else None
    return {
        "librivox_id": rec["id"],
        "title": rec["title"],
        "authors": [{"name": f"{a['first_name']} {a['last_name']}".strip(), "dob": a["dob"], "dod": a["dod"]}
                    for a in rec["authors"]],
        "translators": [f"{t['first_name']} {t['last_name']}".strip() for t in rec["translators"]],
        "reader": {"id": reader["id"], "name": reader["name"]} if reader else None,
        "seconds": rec["seconds"],
        "sections": rec["section_count"],
        "downloads": downloads.get(rec["ia_identifier"]),
        "gutenberg_id": gutenberg_number(rec["url_text_source"]),
        "url_text_source": rec["url_text_source"],
        "ia_identifier": rec["ia_identifier"],
        "url_librivox": rec["url_librivox"],
        "genres": rec["genres"],
    }


def select(records: list[dict], downloads: dict[str, int], options: dict | None = None) -> dict:
    options = {**DEFAULTS, **(options or {})}
    records = sorted(records, key=lambda r: r["id"])
    conditions = _conditions(options, downloads, records)
    steps = [{"name": "in the catalog copy", "left": len(records)}]
    reason: dict[int, str] = {}
    left = records
    for name, why, test in conditions:
        keep = []
        for r in left:
            if test(r):
                keep.append(r)
            else:
                reason[r["id"]] = why(r)
        left = keep
        steps.append({"name": name, "left": len(left)})
    taken: list[dict] = []
    blocked: dict = {}
    for r in sorted(left, key=lambda r: _order(downloads, r)):
        clash = sorted({blocked[k] for k in author_keys(r) if k in blocked})
        if clash:
            reason[r["id"]] = f"author already taken by {clash[0]}"
            continue
        taken.append(r)
        for k in author_keys(r):
            blocked.setdefault(k, r["id"])
        if len(taken) == TEST_SIZE + RESERVE_SIZE + NEXT_SIZE:
            break
    works = []
    for rank, r in enumerate(taken, start=1):
        e = {"rank": rank, **_entry(r, downloads)}
        e["role"] = "test" if rank <= TEST_SIZE else "reserve" if rank <= TEST_SIZE + RESERVE_SIZE else "next"
        works.append(e)
    passed = []
    if taken:
        last = _order(downloads, taken[-1])
        chosen = {r["id"] for r in taken}
        ranked_all = sorted((r for r in records if r["ia_identifier"] in downloads), key=lambda r: _order(downloads, r))
        for position, r in enumerate(ranked_all, start=1):
            if _order(downloads, r) >= last:
                break
            if r["id"] in chosen:
                continue
            passed.append({"librivox_id": r["id"], "title": r["title"],
                           "authors": [f"{a['first_name']} {a['last_name']}".strip() for a in r["authors"]],
                           "downloads": downloads[r["ia_identifier"]], "position": position,
                           "reason": reason.get(r["id"], "?")})
    return {
        "options": options,
        "steps": steps,
        "works": [w for w in works if w["role"] != "next"],
        "next": [w for w in works if w["role"] == "next"],
        "passed_over": passed,
    }


def choices(records: list[dict], downloads: dict[str, int], options: dict | None = None) -> list[dict]:
    """For each open choice, what taking the other reading (with the rest as in `options`) does to the ten."""
    options = {**DEFAULTS, **(options or {})}
    base = select(records, downloads, options)
    ten = [w["librivox_id"] for w in base["works"]]
    out = []
    for name in DEFAULTS:
        other = ALTERNATIVES[name] if options[name] == DEFAULTS[name] else DEFAULTS[name]
        alt = select(records, downloads, {**options, name: other})
        alt_ten = [w["librivox_id"] for w in alt["works"]]
        titles = {w["librivox_id"]: w["title"] for w in base["works"] + alt["works"]}
        out.append({
            "name": name, "default": options[name], "alternative": other, "text": CHOICE_TEXT[name],
            "lets_in": [i for i in alt_ten if i not in ten],
            "keeps_out": [i for i in ten if i not in alt_ten],
            "alternative_ten": alt_ten,
            "titles": {str(k): v for k, v in titles.items()},
            "eligible_with_alternative": alt["steps"][-1]["left"],
        })
    return out


# --- the survey ---------------------------------------------------------------------------------

def survey(records: list[dict], downloads: dict[str, int], selection: dict, size: int = 60,
           seed=SURVEY_SEED, top: int = 50) -> dict:
    records = sorted(records, key=lambda r: r["id"])
    group = [r for r in records if r["language"] == "English" and gutenberg_number(r["url_text_source"]) is not None
             and one_reader(r)]
    ranked = sorted((r for r in group if r["ia_identifier"] in downloads), key=lambda r: _order(downloads, r))
    top_ids = [r["id"] for r in ranked[:top]]
    listed = [w["librivox_id"] for w in selection["works"] + selection["next"]]
    opened_ids = [r["id"] for r in group if opened(r)]
    seeds = set(top_ids) | set(listed) | set(opened_ids)
    work = works_of(records)
    seed_works = {work[i] for i in seeds}
    excluded = sorted(r["id"] for r in group if r["id"] in seeds or work[r["id"]] in seed_works)
    pool = sorted(set(r["id"] for r in group) - set(excluded))
    draw = sorted(random.Random(seed).sample(pool, min(size, len(pool))))
    return {
        "seed": seed, "size": size, "top": top,
        "population": [r["id"] for r in group],
        "top_ids": top_ids, "listed": listed, "opened": opened_ids,
        "excluded": excluded, "pool": len(pool), "draw": draw,
    }


# --- writing it down ----------------------------------------------------------------------------

def _load(date: str) -> catalog.CatalogCopy:
    return catalog.load(catalog.catalog_dir(date))


def _catalog_facts(copy: catalog.CatalogCopy) -> dict:
    return {"date": copy.date, "manifest_sha256": copy.manifest_sha256, "records": len(copy.records),
            "downloads_read_at": copy.downloads_read_at, "archive_items": len(copy.downloads)}


def _out_dir(date: str) -> Path:
    return paths.data_dir() / "testset" / date


def _write(path: Path, value) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    tmp.replace(path)
    return path


def build_selection(copy: catalog.CatalogCopy, options: dict | None = None) -> dict:
    result = select(copy.records, copy.downloads, options)
    return {
        "format": 1,
        "rule": {"version": RULE_VERSION, "text": __doc__, "max_seconds": MAX_SECONDS,
                 "poetry_genres": POETRY_GENRES, "drama_genres": DRAMA_GENRES,
                 "opened_gutenberg": sorted(OPENED_GUTENBERG), "opened_works": OPENED_WORKS},
        "catalog": _catalog_facts(copy),
        **result,
        "choices": choices(copy.records, copy.downloads, options),
    }


def write_selection(date: str, options: dict | None = None) -> Path:
    return _write(_out_dir(date) / "testset.json", build_selection(_load(date), options))


def write_survey(date: str, seed=SURVEY_SEED, size: int = 60, top: int = 50, options: dict | None = None) -> Path:
    copy = _load(date)
    selection = select(copy.records, copy.downloads, options)
    result = survey(copy.records, copy.downloads, selection, size=size, seed=seed, top=top)
    by_id = {r["id"]: r for r in copy.records}
    result["draw_details"] = [_entry(by_id[i], copy.downloads) for i in result["draw"]]
    return _write(_out_dir(date) / "survey.json", {"format": 1, "rule_version": RULE_VERSION,
                                                    "catalog": _catalog_facts(copy), **result})


def _hours(seconds) -> str:
    if seconds is None:
        return "?"
    return f"{seconds // 3600}:{seconds % 3600 // 60:02d}"


def _cell(text) -> str:
    return str(text).replace("|", "\\|")


def markdown(result: dict) -> str:
    lines = ["| Rank | Role | LibriVox | Title | Author | Reader | Length | Downloads | Gutenberg |",
             "|---|---|---|---|---|---|---|---|---|"]
    for w in result["works"] + result["next"]:
        if w["rank"] == TEST_SIZE + RESERVE_SIZE + 1:
            lines.append("| | | | *the next ten* | | | | | |")
        author = "; ".join(a["name"] for a in w["authors"])
        if w["translators"]:
            author += f" (tr. {'; '.join(w['translators'])})"
        lines.append(f"| {w['rank']} | {w['role']} | {w['librivox_id']} | {_cell(w['title'])} | {_cell(author)} | "
                     f"{_cell(w['reader']['name'] if w['reader'] else '?')} | {_hours(w['seconds'])} | "
                     f"{w['downloads']:,} | {w['gutenberg_id']} |")
    lines += ["", "| Condition | Recordings left |", "|---|---|"]
    lines += [f"| {s['name']} | {s['left']:,} |" for s in result["steps"]]
    lines += ["", "| Place in downloads | LibriVox | Title | Author | Downloads | Passed over because |",
              "|---|---|---|---|---|---|"]
    for p in result["passed_over"]:
        lines.append(f"| {p['position']} | {p['librivox_id']} | {_cell(p['title'])} | {_cell('; '.join(p['authors']))} | "
                     f"{p['downloads']:,} | {p['reason']} |")
    lines += [""]
    for c in result.get("choices", []):
        def names(ids):
            return ", ".join(f"{i} *{_cell(c['titles'][str(i)])}*" for i in ids) or "nothing"
        lines.append(f"- **{c['name']}** (fixed: {c['default']}; alternative: {c['alternative']}). {c['text']} "
                     f"The alternative lets in {names(c['lets_in'])} and keeps out {names(c['keeps_out'])}.")
    return "\n".join(lines) + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.testset", description=__doc__.splitlines()[0])
    sub = parser.add_subparsers(dest="what", required=True)
    for name in ("select", "markdown", "survey"):
        p = sub.add_parser(name)
        p.add_argument("--catalog")
        p.add_argument("--set", action="append", default=[], metavar="CHOICE=READING",
                       help="take another reading of an open choice, e.g. translations=excluded")
        if name == "survey":
            p.add_argument("--seed", default=SURVEY_SEED)
            p.add_argument("--size", type=int, default=60)
            p.add_argument("--top", type=int, default=50)
    args = parser.parse_args(argv)
    options = {}
    for item in args.set:
        name, _, reading = item.partition("=")
        if name not in DEFAULTS or reading not in (DEFAULTS[name], ALTERNATIVES[name]):
            print(f"error: {item!r}: choices are " + "; ".join(f"{k}={DEFAULTS[k]}|{ALTERNATIVES[k]}" for k in DEFAULTS),
                  file=sys.stderr)
            return 2
        options[name] = reading
    try:
        date = args.catalog or catalog.latest_date()
        if args.what == "select":
            print(write_selection(date, options))
        elif args.what == "survey":
            print(write_survey(date, args.seed, args.size, args.top, options))
        else:
            print(markdown(build_selection(_load(date), options)))
    except catalog.CatalogError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
