"""Helpers for the tests of libretto_tools.web and its web_* modules.

Kept here rather than in a shared conftest.py, so other tools' tests are not affected.
"""
from __future__ import annotations

import hashlib
import http.client
import json
import re
import threading
from contextlib import contextmanager
from pathlib import Path

from libretto_tools.norm import word_spans
from libretto_tools.text16 import length16, slice16
from libretto_tools.web_demo import build_edition

HEX40 = re.compile(r"^[0-9a-f]{40}$")
HEX64 = re.compile(r"^[0-9a-f]{64}$")


def small_book(data_dir: Path, files, librivox_id=4242, gutenberg_id=777, sentences_per_file=12):
    """Write an edition and a recording.json (no real audio) under ``data_dir``.

    ``files`` is a list of (name, duration_ms). Each file gets ``sentences_per_file``
    sentences of its own, and every sentence has a unique word so it can be searched for.
    Returns (edition, recording).
    """
    blocks = []
    serial = 0
    for index, _ in enumerate(files):
        sentences = []
        for _ in range(sentences_per_file):
            words = " ".join(["word"] * (serial % 5 + 3))
            sentences.append(f"Sentence s{serial} has {words}.")
            serial += 1
        blocks.append(("heading", index, [f"PART {index + 1}."]))
        blocks.append(("paragraph", index, sentences))
    chapters = [(f"PART {index + 1}.", 1) for index in range(len(files))]
    edition = build_edition(blocks, chapters, f"https://example.invalid/{gutenberg_id}.txt")
    text_dir = data_dir / "texts" / str(gutenberg_id)
    text_dir.mkdir(parents=True, exist_ok=True)
    (text_dir / "edition.json").write_text(json.dumps(edition), encoding="utf-8")
    recording = {
        "format": 1,
        "librivox_id": librivox_id,
        "title": "Small test book",
        "language": "English",
        "url_text_source": f"https://www.gutenberg.org/ebooks/{gutenberg_id}",
        "ia_identifier": "small_test_book",
        "fetched_at": "2026-11-01T10:00:00Z",
        "files": [
            {
                "index": index,
                "name": name,
                "url": f"https://example.invalid/{name}",
                "section_title": f"Part {index + 1}",
                "readers": ["Test Reader"],
                "size": 0,
                "sha1": "0" * 40,
                "md5": "0" * 32,
                "etag": "x",
                "last_modified": "Sat, 01 Nov 2026 10:00:00 GMT",
                "duration_ms": duration,
                "ia_source": "original",
            }
            for index, (name, duration) in enumerate(files)
        ],
    }
    rec_dir = data_dir / "recordings" / str(librivox_id)
    (rec_dir / "audio").mkdir(parents=True, exist_ok=True)
    (rec_dir / "recording.json").write_text(json.dumps(recording), encoding="utf-8")
    return edition, recording


def sentence_ids_of_block(edition, block_index):
    return [i for i, s in enumerate(edition["sentences"]) if s["block"] == block_index]


# --- format checks (docs/formats.md), used on the demo data -----------------------------


def check_edition(edition):
    """Assert the rules of formats.md section 1. Returns nothing; raises AssertionError."""
    assert edition["format"] == 1
    for key in ("importer", "source", "text", "text_sha256", "notices", "blocks", "chapters",
                "sentences", "words"):
        assert key in edition, key
    text = edition["text"]
    assert HEX64.match(edition["text_sha256"])
    assert hashlib.sha256(text.encode("utf-8")).hexdigest() == edition["text_sha256"]
    assert set(edition["source"]) >= {"url", "sha256", "kind"}
    assert HEX64.match(edition["source"]["sha256"])
    size = length16(text)
    previous_end = 0
    for block in edition["blocks"]:
        assert block["kind"] in ("heading", "paragraph", "verse", "other")
        assert previous_end <= block["start"] < block["end"] <= size
        previous_end = block["end"]
        assert block["chapter"] is None or 0 <= block["chapter"] < len(edition["chapters"])
    for chapter in edition["chapters"]:
        assert 0 <= chapter["start"] < chapter["end"] <= size
        assert chapter["level"] >= 1
    words = edition["words"]
    for index, sentence in enumerate(edition["sentences"]):
        block = edition["blocks"][sentence["block"]]
        assert block["start"] <= sentence["start"] < sentence["end"] <= block["end"]
        assert 0 <= sentence["first_word"] <= sentence["last_word"] < len(words)
        for word_index in range(sentence["first_word"], sentence["last_word"] + 1):
            assert words[word_index]["sentence"] == index
        if index:
            assert edition["sentences"][index - 1]["end"] <= sentence["start"]
    for block_index, block in enumerate(edition["blocks"]):
        ids = [i for i, s in enumerate(edition["sentences"]) if s["block"] == block_index]
        assert ids, "a block without sentences"
        if block["kind"] == "heading":
            assert len(ids) == 1
    from libretto_tools.norm import normalize_word
    previous = -1
    for word in words:
        sentence = edition["sentences"][word["sentence"]]
        assert sentence["start"] <= word["start"] < word["end"] <= sentence["end"]
        assert word["start"] >= previous
        previous = word["end"]
        assert word["norm"] == normalize_word(slice16(text, word["start"], word["end"]))
        assert word["norm"]
    # every word of the text is a word of the edition (rule N1)
    found = []
    for start, end in word_spans(text):
        if normalize_word(text[start:end]):
            found.append((length16(text[:start]), length16(text[:end])))
    assert found == [(w["start"], w["end"]) for w in words]


def check_recording(recording, audio_dir: Path):
    assert recording["format"] == 1
    for key in ("librivox_id", "title", "language", "url_text_source", "ia_identifier",
                "fetched_at", "files"):
        assert key in recording, key
    for entry in recording["files"]:
        for key in ("index", "name", "url", "section_title", "readers", "size", "sha1", "md5",
                    "etag", "last_modified", "duration_ms", "ia_source"):
            assert key in entry, key
        data = (audio_dir / entry["name"]).read_bytes()
        assert entry["size"] == len(data)
        assert entry["sha1"] == hashlib.sha1(data).hexdigest()
        assert entry["md5"] == hashlib.md5(data).hexdigest()
        assert entry["ia_source"] in ("original", "derivative")


def check_pack(pack, recording):
    """The refusals listed in formats.md section 5."""
    assert pack["format"] == 1
    assert pack["version"] >= 1
    durations = {f["name"]: f["duration_ms"] for f in recording["files"]}
    for entry in pack["recording"]["files"]:
        assert HEX40.match(entry["sha1"])
        assert entry["duration_ms"] == durations[entry["name"]]
    text = pack["text"]
    assert HEX64.match(text["source_sha256"]) and HEX64.match(text["text_sha256"])
    if text["included"]:
        assert hashlib.sha256(text["text"].encode("utf-8")).hexdigest() == text["text_sha256"]
        assert "words" not in text
    sentence_count = len(text["sentences"])
    seen = set()
    for entry in pack["timing"]["files"]:
        duration = durations[entry["name"]]
        previous_end = 0
        for sentence in entry["sentences"]:
            assert 0 <= sentence["id"] < sentence_count
            assert sentence["id"] not in seen
            seen.add(sentence["id"])
            assert previous_end <= sentence["start_ms"] < sentence["end_ms"] <= duration
            previous_end = sentence["end_ms"]
        for skip in entry["skips"]:
            assert 0 <= skip["start_ms"] < skip["end_ms"] <= duration
            for sentence in entry["sentences"]:
                assert skip["end_ms"] <= sentence["start_ms"] or skip["start_ms"] >= sentence["end_ms"]
    assert set(pack["review"]) >= {"checklist", "reviewed_at", "minutes"}


# --- a server in a thread ------------------------------------------------------------------


@contextmanager
def running_server(data_dir: Path, **options):
    from libretto_tools.web import make_server

    server = make_server(data_dir, port=0, **options)
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.02},
                              daemon=True)
    thread.start()
    try:
        yield server.server_address[1]
    finally:
        server.shutdown()
        server.server_close()
        thread.join(5)


def request(port, method, path, headers=None, body=None):
    """A raw request: http.client sends the path exactly as given, without normalising it."""
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
    all_headers = {"Host": f"127.0.0.1:{port}"}
    all_headers.update(headers or {})
    connection.putrequest(method, path, skip_host=True, skip_accept_encoding=True)
    for key, value in all_headers.items():
        connection.putheader(key, value)
    if body is not None:
        connection.putheader("Content-Length", str(len(body)))
    connection.endheaders()
    if body is not None:
        connection.send(body)
    response = connection.getresponse()
    data = response.read()
    connection.close()
    return response.status, {k.lower(): v for k, v in response.getheaders()}, data


def post_json(port, path, payload):
    status, headers, data = request(
        port, "POST", path, {"Content-Type": "application/json"}, json.dumps(payload).encode()
    )
    return status, json.loads(data) if data else None
