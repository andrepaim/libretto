"""Literary highlights reference global edition IDs, never generated or borrowed text."""
from __future__ import annotations

import hashlib
import json
import re
import tempfile
import unicodedata
from collections import defaultdict
from pathlib import Path

from . import highlight_sources

SOURCES = ("wikiquote", "wikipedia", "manual", "ai")
MAX_ITEMS = 50


def _words(text):
    return re.findall(r"[^\W_]+", unicodedata.normalize("NFKC", text).casefold())


def _score(value):
    return type(value) in (float, int) and 0 <= value <= 1


def key(item):
    return item["start_sentence"], item["end_sentence"]


class Edition:
    def __init__(self, recording_id, text, files):
        self.identity = {"recording": str(recording_id), "text_sha256": text["text_sha256"],
                         "importer": text["importer"]}
        self.times = {}
        for index, file in enumerate(files):
            for row in file["sentences"]:
                self.times[row["id"]] = (index, row["start_ms"], row["end_ms"])
        blocks = {b.get("id", i): b for i, b in enumerate(text["blocks"])}
        self.lines = {}
        self.blocks = {}
        self.index = None
        raw = text["text"].encode("utf-16-le")
        for i, row in enumerate(text["sentences"]):
            sid = row.get("id", i)
            block = blocks[row["block"]]
            if sid not in self.times or block["kind"] not in ("paragraph", "verse"):
                continue
            line = raw[2 * row["start"]:2 * row["end"]].decode("utf-16-le")
            self.lines[sid] = line
            self.blocks[sid] = row["block"]

    def _index_words(self):
        # A simple pack validation or preview does not need a full concordance.
        self.tokens = []
        self.owners = []
        self.index = defaultdict(list)
        for sid, line in self.lines.items():
            for word in _words(line):
                self.index[word].append(len(self.tokens))
                self.tokens.append(word)
                self.owners.append(sid)

    @classmethod
    def from_pack(cls, pack):
        if not pack["text"].get("included"):
            raise ValueError("Highlights require a pack with included text.")
        return cls(pack["recording"]["librivox_id"], pack["text"], pack["timing"]["files"])

    def eligible(self, start, end):
        if type(start) is not int or type(end) is not int or not 0 <= end - start <= 2:
            return False
        for sid in range(start, end + 1):
            if (sid not in self.lines or self.blocks[sid] != self.blocks[start]
                    or self.times[sid][0] != self.times[start][0]):
                return False
        return True

    def match(self, quote):
        """Require a unique contiguous token sequence in this recording's timed prose."""
        words = _words(quote)
        if len(words) < 4:
            return None
        if self.index is None:
            self._index_words()
        anchor = min(range(len(words)), key=lambda i: len(self.index.get(words[i], ())))
        match = None
        for at in self.index.get(words[anchor], ()):
            i = at - anchor
            if i < 0 or self.tokens[i:i+len(words)] != words:
                continue
            pair = (self.owners[i], self.owners[i+len(words)-1])
            if match is not None:
                return None
            match = pair
        return match if match and self.eligible(*match) else None

    def batches(self):
        batch, size = [], 0
        for sid, line in self.lines.items():
            if len(line) > 12000:
                continue
            if batch and size + len(line) + 12 > 12000:
                yield batch
                batch, size = [], 0
            batch.append([sid, line])
            size += len(line) + 12
        if batch:
            yield batch

    def generate(self, leads, ai=False):
        found = {}

        def add(pair, source, score=None):
            row = found.setdefault(pair, {"start_sentence": pair[0], "end_sentence": pair[1], "sources": []})
            if source not in row["sources"]:
                row["sources"].append(source)
            if score is not None:
                row["significance"] = score

        for source, quote in leads:
            pair = self.match(quote)
            if pair:
                add(pair, source)
        if ai:
            for batch in self.batches():
                ids = {sid for sid, _ in batch}
                for row in highlight_sources.ask(batch):
                    if not isinstance(row, dict):
                        continue
                    a, b, score = row.get("start_sentence"), row.get("end_sentence"), row.get("significance")
                    if (self.eligible(a, b) and all(s in ids for s in range(a, b+1)) and _score(score)):
                        add((a, b), "ai", score)

        def rank(item):
            public = len(set(item["sources"]) - {"ai"})
            return (public > 0, public, item.get("significance", 0), -item["start_sentence"])

        result, used, seen = [], set(), set()
        for item in sorted(found.values(), key=rank, reverse=True):
            a, b = key(item)
            ids = set(range(a, b+1))
            words = tuple(_words(self.excerpt(item)))
            if not used.intersection(ids) and words not in seen:
                result.append(item)
                used.update(ids)
                seen.add(words)
                if len(result) == MAX_ITEMS:
                    break
        return result

    def excerpt(self, item):
        a, b = key(item)
        return " ".join(self.lines[i] for i in range(a, b+1))

    def validate(self, items):
        if not isinstance(items, list) or len(items) > MAX_ITEMS:
            raise ValueError("Invalid highlights list.")
        used = set()
        for row in items:
            if not isinstance(row, dict) or set(row) - {"start_sentence", "end_sentence", "sources", "significance"}:
                raise ValueError("Invalid highlight fields.")
            a, b = row.get("start_sentence"), row.get("end_sentence")
            if not self.eligible(a, b) or used.intersection(range(a, b+1)):
                raise ValueError("Missing, overlapping or untimed highlight sentences.")
            used.update(range(a, b+1))
            sources = row.get("sources")
            if (not isinstance(sources, list) or not sources or any(s not in SOURCES for s in sources)
                    or len(set(sources)) != len(sources)):
                raise ValueError("Invalid highlight sources.")
            if ("ai" in sources) != ("significance" in row) or not _score(row.get("significance", 0)):
                raise ValueError("Invalid highlight significance.")


def atomic_json(path: Path, value):
    tmp = tempfile.NamedTemporaryFile(dir=path.parent, delete=False)
    try:
        with tmp:
            tmp.write(json.dumps(value, ensure_ascii=False, allow_nan=False).encode())
        Path(tmp.name).replace(path)
    finally:
        Path(tmp.name).unlink(missing_ok=True)


def digest(data: bytes):
    return hashlib.sha256(data).hexdigest()


def read_items(path, edition):
    data = json.loads(path.read_bytes())
    if not isinstance(data, dict) or data.get("format") != 1 or data.get("edition") != edition.identity:
        raise ValueError("Selections belong to another edition or recording.")
    edition.validate(data.get("items"))
    return data["items"]
