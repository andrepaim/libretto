"""Builders for small synthetic files in the formats of docs/formats.md, for the pack and score tests.

Texts are ASCII, so Python string indexes equal UTF-16 offsets.
"""
from __future__ import annotations

import copy
import hashlib
import json
from pathlib import Path

from libretto_tools.norm import normalize_word, word_spans


def sha1(value: str) -> str:
    return hashlib.sha1(value.encode("utf-8")).hexdigest()


def sha256(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def make_edition(blocks: list, gutenberg_id: int = 999, chapters: list[dict] | None = None) -> dict:
    """An edition whose blocks are each a list of sentences joined by single spaces.

    A block is a list of sentences (a paragraph of chapter 0), or ``{"kind", "sentences", "chapter"}``.
    ``chapters`` is ``[{"title", "level", "parent"}]`` (``parent`` an index or absent); each chapter
    runs from the first to the last block of it or of its parts. By default one chapter covers all.
    """
    text_parts: list[str] = []
    block_rows = []
    sentence_rows = []
    offset = 0
    for block_index, spec in enumerate(blocks):
        if not isinstance(spec, dict):
            spec = {"kind": "paragraph", "sentences": spec, "chapter": 0}
        if block_index:
            text_parts.append("\n\n")
            offset += 2
        block_start = offset
        for sentence_index, sentence in enumerate(spec["sentences"]):
            if sentence_index:
                text_parts.append(" ")
                offset += 1
            text_parts.append(sentence)
            sentence_rows.append({"start": offset, "end": offset + len(sentence), "block": block_index})
            offset += len(sentence)
        block_rows.append({"kind": spec["kind"], "start": block_start, "end": offset, "chapter": spec["chapter"]})
    text = "".join(text_parts)
    if chapters is None:
        chapter_rows = [{"title": "One", "start": 0, "end": len(text), "level": 1}]
    else:
        def family(index):
            return {index} | {i for i, c in enumerate(chapters) if c.get("parent") == index}

        chapter_rows = []
        for index, spec in enumerate(chapters):
            own = [b for b in block_rows if b["chapter"] in family(index)]
            chapter_rows.append(
                {"title": spec["title"], "start": own[0]["start"], "end": own[-1]["end"], "level": spec["level"]}
            )
    word_rows = []
    for start, end in word_spans(text):
        norm = normalize_word(text[start:end])
        if not norm:
            continue
        owner = next(i for i, row in enumerate(sentence_rows) if row["start"] <= start < row["end"])
        word_rows.append({"start": start, "end": end, "norm": norm, "sentence": owner})
    for index, row in enumerate(sentence_rows):
        own = [w for w, word in enumerate(word_rows) if word["sentence"] == index]
        row["first_word"] = own[0]
        row["last_word"] = own[-1]
    return {
        "format": 1,
        "importer": "0.1.0",
        "source": {
            "url": f"https://aleph.pglaf.org/{gutenberg_id}.txt",
            "sha256": sha256("source " + text),
            "kind": "gutenberg-txt",
        },
        "text": text,
        "text_sha256": sha256(text),
        "notices": ["This eBook is for the use of anyone anywhere."],
        "blocks": block_rows,
        "chapters": chapter_rows,
        "sentences": sentence_rows,
        "words": word_rows,
    }


def numbered_edition(count: int, gutenberg_id: int = 999) -> dict:
    """``count`` sentences of four words each, ten to a paragraph: "Sentence number 7 here." """
    sentences = [f"Sentence number {i} here." for i in range(count)]
    return make_edition([sentences[i : i + 10] for i in range(0, count, 10)], gutenberg_id)


def chaptered_edition(gutenberg_id: int = 999) -> dict:
    """Front matter, then three stories; the second has two parts. Sentence numbers:

    0 front matter heading; story A: 1 heading, 2-3, 4-5; story B: 6 heading, 7 part I heading,
    8-9, 10 part II heading, 11-12; story C: 13 heading, 14-15.
    """
    def block(kind, chapter, *sentences):
        return {"kind": kind, "chapter": chapter, "sentences": list(sentences)}

    s = lambda i: f"Sentence number {i} here."
    blocks = [
        block("heading", None, "Front matter title."),
        block("heading", 0, "Story A."),
        block("paragraph", 0, s(2), s(3)),
        block("paragraph", 0, s(4), s(5)),
        block("heading", 1, "Story B."),
        block("heading", 2, "Part I."),
        block("paragraph", 2, s(8), s(9)),
        block("heading", 3, "Part II."),
        block("paragraph", 3, s(11), s(12)),
        block("heading", 4, "Story C."),
        block("paragraph", 4, s(14), s(15)),
    ]
    chapters = [
        {"title": "Story A", "level": 1},
        {"title": "Story B", "level": 1},
        {"title": "I", "level": 2, "parent": 1},
        {"title": "II", "level": 2, "parent": 1},
        {"title": "Story C", "level": 1},
    ]
    return make_edition(blocks, gutenberg_id, chapters)


def make_recording(durations: dict[str, int], librivox_id: int = 42) -> dict:
    files = []
    for index, (name, duration) in enumerate(durations.items()):
        files.append(
            {
                "index": index,
                "name": name,
                "url": f"https://archive.org/download/test/{name}",
                "section_title": f"Section {index + 1}",
                "readers": ["Reader"],
                "size": 1000 + index,
                "sha1": sha1(name),
                "md5": hashlib.md5(name.encode()).hexdigest(),
                "etag": f'"{index:08x}-strong"',
                "last_modified": "Mon, 01 Jan 2024 00:00:00 GMT",
                "duration_ms": duration,
                "ia_source": "derivative",
            }
        )
    return {
        "format": 1,
        "librivox_id": librivox_id,
        "title": "Test",
        "language": "English",
        "url_text_source": "https://www.gutenberg.org/ebooks/999",
        "ia_identifier": "test_librivox",
        "fetched_at": "2026-11-30T10:00:00Z",
        "files": files,
    }


def make_timing(
    edition: dict,
    recording: dict,
    placements: dict[str, list[tuple[int, int, int]]],
    *,
    skips: dict[str, list[tuple[int, int, str]]] | None = None,
    states: dict[str, str] | None = None,
    accepted: bool = True,
    reasons: list[str] | None = None,
    gutenberg_id: int = 999,
) -> dict:
    files = []
    for row in recording["files"]:
        name = row["name"]
        sentences = [
            {"id": sid, "start_ms": start, "end_ms": end, "conf": 0.9}
            for sid, start, end in placements.get(name, [])
        ]
        ids = [s["id"] for s in sentences]
        files.append(
            {
                "name": name,
                "sha1": row["sha1"],
                "state": (states or {}).get(name, "matched" if sentences else "no_book_text"),
                "span": {"first_sentence": min(ids), "last_sentence": max(ids)} if ids else None,
                "runner_up": {"ratio": 0.1},
                "sentences": sentences,
                "audio_without_text": [],
                "proposed_skips": [
                    {"start_ms": start, "end_ms": end, "kind": kind}
                    for start, end, kind in (skips or {}).get(name, [])
                ],
            }
        )
    return {
        "format": 1,
        "method": "C",
        "config": {"name": "test", "recognition": "base-whole-tokens"},
        "edition": {
            "text_sha256": edition["text_sha256"],
            "importer": edition["importer"],
            "gutenberg_id": gutenberg_id,
        },
        "recording": {"librivox_id": recording["librivox_id"]},
        "files": files,
        "unread": [],
        "accepted": {"accepted": accepted, "reasons": reasons or []},
    }


def item(kind, file, sentence, status="marked", time_ms=None, end_ms=None, repeat_of=None) -> dict:
    return {
        "kind": kind,
        "file": file,
        "sentence": sentence,
        "status": status,
        "time_ms": time_ms,
        "end_ms": end_ms,
        "at": "2026-12-01T10:00:00Z",
        "repeat_of": repeat_of,
    }


def make_labels(edition: dict, items: list[dict], passage=None, librivox_id: int = 42) -> dict:
    return {
        "format": 1,
        "librivox_id": librivox_id,
        "text_sha256": edition["text_sha256"],
        "seed": 7,
        "main_order": [i["sentence"] for i in items if i["kind"] == "main"],
        "passage": passage,
        "items": items,
    }


def write_json(path: Path, value) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=1), encoding="utf-8")
    return path


def clone(value):
    return copy.deepcopy(value)
