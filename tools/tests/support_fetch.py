"""Synthetic LibriVox and Internet Archive responses, and a fake HTTP client, for the fetch tests."""
from __future__ import annotations

import hashlib

AUDIO_1 = b"ID3fake-mp3-bytes-one" * 10
AUDIO_2 = b"ID3fake-mp3-bytes-two" * 7


def librivox_response() -> dict:
    # Shape as returned by https://librivox.org/api/feed/audiobooks/?id=..&format=json&extended=1:
    # numbers arrive as strings.
    return {
        "books": [
            {
                "id": "11117",
                "title": "Crocodile",
                "url_text_source": "https://www.gutenberg.org/ebooks/40745",
                "language": "English",
                "num_sections": "2",
                "url_iarchive": "https://archive.org/details/crocodile_1607_librivox",
                "totaltimesecs": 3000,
                "sections": [
                    {
                        "id": "2",
                        "section_number": "2",
                        "title": "Chapter Two",
                        "listen_url": "https://www.archive.org/download/crocodile_1607_librivox/croc_02_64kb.mp3",
                        "playtime": "1052",
                        "readers": [{"reader_id": "10289", "display_name": "Tony Addison"}],
                    },
                    {
                        "id": "1",
                        "section_number": "1",
                        "title": "Chapter One",
                        "listen_url": "https://www.archive.org/download/crocodile_1607_librivox/croc_01_64kb.mp3",
                        "playtime": "1948",
                        "readers": [{"reader_id": "10289", "display_name": "Tony Addison"}],
                    },
                ],
            }
        ]
    }


def _entry(name: str, data: bytes, source: str = "derivative") -> dict:
    return {
        "name": name,
        "source": source,
        "size": str(len(data)),
        "md5": hashlib.md5(data).hexdigest(),
        "sha1": hashlib.sha1(data).hexdigest(),
        "length": "32:27",
        "format": "64Kbps MP3",
    }


def archive_response() -> dict:
    return {
        "files": [
            _entry("croc_01_128kb.mp3", b"other", source="original"),
            _entry("croc_01_64kb.mp3", AUDIO_1),
            _entry("croc_02_64kb.mp3", AUDIO_2),
            {"name": "crocodile_1607_librivox_meta.xml", "source": "original", "size": "900"},
        ]
    }


class FakeResponse:
    def __init__(self, status: int, body: bytes, headers: dict[str, str]):
        self.status = status
        self.body = body
        self.headers = headers

    def iter_chunks(self, size: int = 1 << 16):
        for i in range(0, len(self.body), 7):  # small pieces, to exercise streaming writes
            yield self.body[i : i + 7]


class FakeHttp:
    """Serves fixed bodies by URL and records every request, including Range headers."""

    def __init__(self, routes: dict[str, bytes], etags: dict[str, str] | None = None, ranges: bool = True):
        self.routes = routes
        self.etags = etags or {}
        self.ranges = ranges
        self.requests: list[tuple[str, dict[str, str]]] = []

    def open(self, url: str, headers: dict[str, str] | None = None) -> FakeResponse:
        headers = dict(headers or {})
        self.requests.append((url, headers))
        if url not in self.routes:
            return FakeResponse(404, b"", {})
        body = self.routes[url]
        info = {
            "ETag": self.etags.get(url, '"' + hashlib.md5(body).hexdigest() + '"'),
            "Last-Modified": "Wed, 27 Jul 2016 05:15:28 GMT",
            "Content-Length": str(len(body)),
        }
        rng = headers.get("Range")
        if rng and self.ranges:
            start = int(rng.removeprefix("bytes=").rstrip("-"))
            part = body[start:]
            info["Content-Length"] = str(len(part))
            info["Content-Range"] = f"bytes {start}-{len(body) - 1}/{len(body)}"
            return FakeResponse(206, part, info)
        return FakeResponse(200, body, info)

    def get(self, url: str) -> bytes:
        response = self.open(url)
        if response.status != 200:
            raise RuntimeError(f"HTTP {response.status} for {url}")
        return response.body
