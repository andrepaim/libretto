"""Small invented LibriVox catalog and Internet Archive responses, and a fake HTTP client that
serves them by address, for the catalog, test-set and validator tests. No network."""
from __future__ import annotations

import json
import zlib
from urllib.parse import parse_qs, urlparse


def section(number: int, reader_id: str, name: str = "", ia: str = "item_librivox", playtime: int = 600) -> dict:
    return {
        "id": str(1000 + number),
        "section_number": str(number),
        "title": f"Chapter {number}",
        "listen_url": f"https://www.archive.org/download/{ia}/file_{number:02d}_64kb.mp3",
        "language": "English",
        "playtime": str(playtime),
        "file_name": None,
        "readers": [{"reader_id": reader_id, "display_name": name or f"Reader {reader_id}"}],
    }


def person_id(person) -> str:
    """A stable invented author id: the same name always gets the same id."""
    return str(zlib.crc32(f"{person[0]} {person[1]}".encode()) % 1_000_000)


def book(id: int, title: str = "", *, author=("Ann", "Author", "1800", "1870"), language: str = "English",
         genres=("Literary Fiction",), text: str | None = "https://www.gutenberg.org/ebooks/{n}", secs: int = 3600,
         readers=("10",), ia: str | None = None, translators=(), authors=None, sections=None) -> dict:
    """A record as the catalog service returns it with extended=1: numbers mostly as strings."""
    ia = ia or f"item{id}_librivox"
    if authors is None:
        authors = [author]
    return {
        "id": str(id),
        "title": title or f"Book {id}",
        "description": "A blurb.",
        "url_text_source": text.format(n=5000 + id) if text else "",
        "language": language,
        "copyright_year": "1850",
        "num_sections": str(len(readers)),
        "url_rss": f"https://librivox.org/rss/{id}",
        "url_zip_file": "",
        "url_project": "",
        "url_librivox": f"https://librivox.org/book-{id}/",
        "url_other": "",
        "totaltime": "1:00:00",
        "totaltimesecs": secs,
        "authors": [{"id": person_id(a), "first_name": a[0], "last_name": a[1], "dob": a[2], "dod": a[3]}
                    for a in authors],
        "url_iarchive": f"https://www.archive.org/details/{ia}",
        "sections": sections if sections is not None else
        [section(n + 1, r, ia=ia, playtime=secs // max(1, len(readers))) for n, r in enumerate(readers)],
        "genres": [{"id": str(i), "name": g} for i, g in enumerate(genres)],
        "translators": [{"id": person_id(t), "first_name": t[0], "last_name": t[1], "dob": t[2], "dod": t[3]}
                        for t in translators],
    }


class FakeResponse:
    def __init__(self, status: int, body: bytes, headers: dict[str, str] | None = None):
        self.status = status
        self.body = body
        self.headers = headers or {}


class CatalogHttp:
    """Serves a list of LibriVox records page by page, like the real service (404 past the end),
    and the Archive's scrape service from a list of items with a cursor."""

    def __init__(self, books: list[dict], items: list[dict] | None = None, scrape_count: int = 2,
                 fail: dict[str, int] | None = None):
        self.books = books
        self.items = items or []
        self.scrape_count = scrape_count
        self.fail = dict(fail or {})  # url -> number of times to answer 503 before answering
        self.requests: list[tuple[str, dict]] = []

    def open(self, url: str, headers: dict | None = None):
        self.requests.append((url, dict(headers or {})))
        if self.fail.get(url):
            self.fail[url] -= 1
            return FakeResponse(503, b"busy")
        parsed = urlparse(url)
        q = {k: v[0] for k, v in parse_qs(parsed.query).items()}
        if parsed.hostname == "librivox.org":
            offset, limit = int(q.get("offset", 0)), int(q.get("limit", 50))
            page = self.books[offset: offset + limit]
            if not page:
                return FakeResponse(404, b'{"error":"Audiobooks could not be found"}')
            return FakeResponse(200, json.dumps({"books": page}).encode())
        if parsed.path == "/services/search/v1/scrape":
            start = int(q["cursor"]) if "cursor" in q else 0
            count = min(int(q.get("count", 100)), self.scrape_count)
            chunk = self.items[start: start + count]
            # like the real service, `total` counts the items from the cursor on, not the collection
            body = {"items": chunk, "count": len(chunk), "total": len(self.items) - start}
            if start + count < len(self.items):
                body["cursor"] = str(start + count)
            return FakeResponse(200, json.dumps(body).encode())
        return FakeResponse(404, b"")
