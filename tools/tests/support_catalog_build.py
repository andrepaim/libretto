"""A small invented catalog copy (8) written straight to disk with a fixed manifest, for the catalog
builder's tests and for the fixtures under testdata/catalog/. Every recording, person and number in
it is made up. No network."""
from __future__ import annotations

import copy as _copy
import hashlib
import json
from pathlib import Path

from support_catalog import book, section

REPO = Path(__file__).resolve().parents[2]
VALID_PACK = REPO / "testdata" / "pack" / "valid.json"

DATE = "2026-11-30"
READ_AT = "2026-11-30T19:33:26Z"

AUTHOR = ("Ann", "Author", "1800", "1870")
RUSSIAN = ("Iván", "Novelist", "1821", "1881")
TRANSLATOR = ("Tess", "Translator", "1861", "1946")
OTHER_TRANSLATOR = ("Otto", "Overseter", "1870", "1960")
POET = ("Paula", "Poet", "c. 1890", "")
VARIOUS = ("", "Various", "", "")


def _set(record: dict, **fields) -> dict:
    record.update(fields)
    return record


def books() -> list[dict]:
    """The invented recordings, in LibriVox's order (id ascending)."""
    out = []
    # 1 and 7: one work read twice in English, the second marked as a version.
    out.append(_set(book(1, "Quiet Garden", author=AUTHOR, secs=7200, readers=("10", "10", "10"),
                         genres=("Children's Fiction",)),
                    description="<p>A <b>girl</b> finds a garden &amp; a key.</p><p>(Summary by a reader)</p>",
                    url_librivox="https://librivox.org/the-quiet-garden-by-ann-author/",
                    url_text_source="https://www.gutenberg.org/ebooks/5001"))
    # 2: a Russian novel in an English translation, with a translator.
    out.append(_set(book(2, "Crocodile Tale", author=RUSSIAN, secs=5400, readers=("11", "12"),
                         translators=(TRANSLATOR,), genres=("Satire", "Short Stories")),
                    url_librivox="https://librivox.org/the-crocodile-tale-by-ivan-novelist/",
                    url_text_source="http://www.gutenberg.org/etext/40001"))
    # 3: the same novel, another translation: not grouped with 2.
    out.append(_set(book(3, "Crocodile Tale", author=RUSSIAN, secs=5000, readers=("13",),
                         translators=(OTHER_TRANSLATOR,), genres=("Satire",)),
                    url_librivox="https://librivox.org/the-crocodile-tale-by-ivan-novelist-2/",
                    url_text_source="https://archive.org/details/crocodiletale00novel"))
    # 4: the same novel, no translator listed: unresolved, not grouped.
    out.append(_set(book(4, "Crocodile Tale (version 2)", author=RUSSIAN, secs=4800, readers=("14",),
                         genres=("Satire",)),
                    url_librivox="https://librivox.org/the-crocodile-tale-version-2-by-ivan-novelist/",
                    url_text_source=""))
    # 5: the novel in its own language.
    out.append(_set(book(5, "Крокодил", author=RUSSIAN, language="Russian", secs=4000, readers=("15",),
                         genres=("Satire",)),
                    url_librivox="https://librivox.org/krokodil-by-ivan-novelist/",
                    url_text_source="https://www.example.org/krokodil.html"))
    # 6: a collection by Various, never grouped by the rule; one section without an address.
    sections = [section(1, "16", ia="item6_librivox", playtime=300), section(2, "17", ia="item6_librivox", playtime=420)]
    sections.append(_set(section(3, "16", ia="item6_librivox", playtime=0), listen_url=""))
    out.append(_set(book(6, "Short Poetry Collection 001", author=VARIOUS, secs=720, sections=sections,
                         genres=("Poetry",)),
                    url_librivox="https://librivox.org/short-poetry-collection-001/",
                    url_text_source=""))
    # 7: the second English recording of 1 (title differs in case and marker only).
    out.append(_set(book(7, "Quiet garden (Version 2)", author=AUTHOR, secs=6900, readers=("18",),
                         genres=("Children's Fiction",)),
                    url_librivox="https://librivox.org/the-quiet-garden-version-2-by-ann-author/",
                    url_text_source="https://www.gutenberg.org/files/5001/5001-h/5001-h.htm"))
    # 8: a project never finished: no audio at all, so left out.
    out.append(_set(book(8, "Unfinished Book", author=AUTHOR, secs=0, sections=[_set(section(1, "10"), listen_url="")]),
                    totaltimesecs=0, url_iarchive="", url_librivox="https://librivox.org/unfinished-book-by-ann-author/"))
    # 9: a poem by a poet who died recently (no death year): a rights case; one file kept in another item.
    sections = [section(1, "19", ia="item9_librivox", playtime=95),
                _set(section(2, "19", ia="item9_librivox", playtime=100),
                     listen_url="https://www.archive.org/download/item9b_librivox/poem, part 2_64kb.mp3")]
    out.append(_set(book(9, "Sea Songs", author=POET, secs=195, sections=sections, genres=("Poetry",)),
                    description="Songs of the sea.<br>Read in one sitting.",
                    url_librivox="https://librivox.org/sea-songs-by-paula-poet/",
                    url_text_source="https://www.gutenberg.org/ebooks/5009"))
    return out


def items() -> list[dict]:
    """The Archive's collection listing for the invented items; item 5 has no count."""
    counts = {1: (5000, 40, "2007-03-30T06:03:05Z"), 2: (9000, 300, "2015-01-01T00:00:00Z"),
              3: (700, 9, "2016-01-01T00:00:00Z"), 4: (700, 2, "2017-01-01T00:00:00Z"),
              6: (12000, 80, "2006-01-01T00:00:00Z"), 7: (800, 12, "2018-01-01T00:00:00Z"),
              9: (20, 1, "2020-01-01T00:00:00Z")}
    return [{"identifier": f"item{i}_librivox", "downloads": d, "month": m, "week": m // 4, "publicdate": p,
             "title": f"Item {i}", "language": "eng"} for i, (d, m, p) in sorted(counts.items())]


def _sha(body: bytes) -> str:
    return hashlib.sha256(body).hexdigest()


def write_copy(data: Path, records: list[dict] | None = None, archive: list[dict] | None = None,
               date: str = DATE) -> Path:
    """Write a complete catalog copy under <data>/catalog/<date>/ with a fixed manifest."""
    records = books() if records is None else records
    archive = items() if archive is None else archive
    folder = data / "catalog" / date
    (folder / "librivox").mkdir(parents=True, exist_ok=True)
    (folder / "archive").mkdir(parents=True, exist_ok=True)
    page = json.dumps({"books": records}).encode()
    scrape = json.dumps({"items": archive, "count": len(archive), "total": len(archive)}).encode()
    (folder / "librivox" / "offset-000000.json").write_bytes(page)
    (folder / "archive" / "scrape-000.json").write_bytes(scrape)
    entry = {"requested_at": READ_AT, "received_at": READ_AT, "elapsed_ms": 1, "status": 200}
    manifest = {
        "format": 1, "date": date, "user_agent": "libretto-test",
        "librivox": {"page_size": 500, "complete": True, "records": len(records), "pages": [
            dict(entry, url="https://librivox.org/api/feed/audiobooks/?offset=0", size=len(page), sha256=_sha(page),
                 records=len(records), path="librivox/offset-000000.json")]},
        "archive": {"collection": "librivoxaudio", "fields": "identifier,downloads,month", "count": 10000,
                    "complete": True, "items": len(archive), "total": len(archive), "read_at": READ_AT, "pages": [
                        dict(entry, url="https://archive.org/services/search/v1/scrape", size=len(scrape),
                             sha256=_sha(scrape), items=len(archive), total=len(archive),
                             path="archive/scrape-000.json")]},
    }
    (folder / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    return folder


def pack_for(librivox_id: int, ia: str, names: list[str]) -> dict:
    """A valid prepared edition (5) for an invented recording: testdata/pack/valid.json with the
    recording's id, item and file names put in."""
    pack = json.loads(VALID_PACK.read_text())
    pack = _copy.deepcopy(pack)
    pack["recording"]["librivox_id"] = librivox_id
    pack["recording"]["ia_identifier"] = ia
    old = [f["name"] for f in pack["recording"]["files"]]
    assert len(names) == len(old), f"the valid pack has {len(old)} files"
    rename = dict(zip(old, names))
    pack["recording"]["files"] = [dict(f, name=rename[f["name"]]) for f in pack["recording"]["files"]]
    pack["timing"]["files"] = [dict(f, name=rename[f["name"]]) for f in pack["timing"]["files"]]
    for row in pack["review"].get("refused_skips", []) + pack["review"].get("restored", []):
        row["file"] = rename.get(row["file"], row["file"])
    return pack


def write_pack(data: Path, librivox_id: int, ia: str, names: list[str]) -> Path:
    path = data / "recordings" / str(librivox_id) / "pack" / f"{librivox_id}.edition-pack.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(pack_for(librivox_id, ia, names), ensure_ascii=False, indent=1))
    return path
