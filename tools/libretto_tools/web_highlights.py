"""Optional preparation step shared by the desktop web page and prepare command."""
from __future__ import annotations

import json
import re
import threading
from http.client import HTTPException
from pathlib import Path

from . import highlights, highlight_sources, pack_validate
from .web_labels import LabelError, valid_id

_lock = threading.Lock()
_SOURCE_ERRORS = (OSError, HTTPException, ValueError, KeyError, TypeError, IndexError)


def _inside(root, path):
    if not path.resolve().is_relative_to(root.resolve()):
        raise LabelError("Outside the data directory.")
    return path


def _json(path):
    return json.loads(path.read_bytes())


def listing(data_dir):
    rows = []
    for folder in sorted((data_dir / "recordings").glob("*")):
        if not valid_id(folder.name):
            continue
        try:
            title = _json(_inside(data_dir, folder / "recording.json")).get("title", "")
        except (LabelError, OSError, ValueError, AttributeError):
            title = ""
        for kind in ("timing", "pack", "preview"):
            for path in sorted((folder / kind).glob("*.json")):
                name = path.stem if kind == "timing" else path.name
                if _valid(kind, name):
                    rows.append({"id": folder.name, "title": title, "kind": kind, "name": name})
    return rows


def _valid(kind, name):
    if kind == "timing":
        return valid_id(name)
    return kind in ("pack", "preview") and re.fullmatch(r"[\w.-]{1,160}\.edition-pack\.json", name)


class Session:
    def __init__(self, data_dir: Path, lid: str, kind: str, name: str):
        if not valid_id(lid) or not _valid(kind, name):
            raise LabelError("Invalid recording or highlight input.")
        root = _inside(data_dir, data_dir / "recordings" / lid)
        self.draft = _inside(root, root / "highlights-draft.json")
        self.saved = _inside(root, root / "highlights.json")
        self.cache = _inside(data_dir, data_dir / "cache" / "highlights")
        self.pack = None
        self.urls = []
        self.warnings = []
        self.title = ""
        if kind == "timing":
            path = _inside(root, root / "timing" / f"{name}.json")
            raw = path.read_bytes()
            timing = json.loads(raw)
            ref = timing["edition"]
            gid = str(ref["gutenberg_id"])
            if not gid.isdigit():
                raise LabelError("Invalid Gutenberg ID.")
            text = _json(_inside(data_dir, data_dir / "texts" / gid / "edition.json"))
            if (ref["text_sha256"] != text["text_sha256"] or ref["importer"] != text["importer"]
                    or highlights.digest(text["text"].encode()) != ref["text_sha256"]):
                raise LabelError("Timing belongs to a different text or importer.")
            rid = timing["recording"]["librivox_id"]
            self.edition = highlights.Edition(rid, text, timing["files"])
        else:
            raw = _inside(root, root / kind / name).read_bytes()
            self.pack = pack_validate.loads_pack(raw)
            problems = pack_validate.validate_pack(self.pack, allow_unreviewed=True)
            if problems:
                raise LabelError(problems[0])
            self.edition = highlights.Edition.from_pack(self.pack)
            self.title = self.pack.get("work", {}).get("title", "")
        if self.edition.identity["recording"] != lid:
            raise LabelError("Recording ID mismatch.")
        if not self.title and (root / "recording.json").exists():
            self.title = _json(_inside(root, root / "recording.json")).get("title", "")
        self.revision = highlights.digest(raw + b"".join(
            highlights.digest(p.read_bytes()).encode() if p.exists() else b"-"
            for p in (self.saved, self.draft)))
        self.approved = (self.pack or {}).get("highlights", [])
        self.candidates = []
        for p in (self.saved, self.draft):
            if not p.exists():
                continue
            try:
                items = highlights.read_items(p, self.edition)
                if p == self.saved:
                    self.approved = items
                else:
                    self.candidates = items
                    self.urls = _json(p).get("pages", [])
            except (ValueError, KeyError, TypeError):
                self.warnings.append(f"Ignored stale or invalid {p.name}. Saving replaces this recording’s selections.")
        # Keep previous approvals visible until the user explicitly changes them.
        proposed = {highlights.key(i): i for i in self.candidates}
        self.items = []
        for item in self.approved:
            extra = proposed.pop(highlights.key(item), {})
            sources = list(dict.fromkeys(item["sources"] + extra.get("sources", [])))
            self.items.append({**item, **extra, "sources": sources})
        self.updated = self.items != self.approved
        self.items.extend(proposed.values())

    def state(self):
        rows = []
        for item in self.items:
            a, b = highlights.key(item)
            part, start, _ = self.edition.times[a]
            before = self.edition.lines.get(a - 1, "") if self.edition.blocks.get(a - 1) == self.edition.blocks[a] else ""
            after = self.edition.lines.get(b + 1, "") if self.edition.blocks.get(b + 1) == self.edition.blocks[b] else ""
            rows.append(dict(item, text=self.edition.excerpt(item), before=before, after=after,
                             part=part+1, start_ms=start,
                             end_ms=self.edition.times[b][2]))
        return {"title": self.title, "items": rows, "revision": self.revision,
                "selected": list(range(len(self.approved))), "warnings": self.warnings, "updated": self.updated,
                "model": highlight_sources.model(), "requests": sum(1 for _ in self.edition.batches()),
                "pages": self.urls, "can_export": self.pack is not None}

    def generate(self, payload):
        quotes = payload.get("quotes", "")
        if not isinstance(quotes, str) or len(quotes) > 50000:
            raise LabelError("Paste at most 50,000 characters.")
        leads = [("manual", line) for line in quotes.splitlines() if line.strip()]
        warnings, pages = [], []
        for source in ("wikiquote", "wikipedia"):
            title = payload.get(source)
            if not title:
                continue
            if not isinstance(title, str):
                raise LabelError("Enter a page title.")
            try:
                url, lines = highlight_sources.public_page(self.cache, source, title)
                pages.append(url)
                leads.extend((source, line) for line in lines)
            except _SOURCE_ERRORS:
                warnings.append(f"Could not read {source}. Check the title or paste quotations instead.")
        ai = payload.get("ai") is True
        if not leads and not ai and not pages:
            raise LabelError(" ".join(warnings) or "Choose a source or paste one quotation per line.")
        try:
            items = self.edition.generate(leads, ai=ai)
        except _SOURCE_ERRORS:
            if not ai:
                raise
            warnings.append("AI selection failed. Check the model and connection. Only quotation matches are shown.")
            items = self.edition.generate(leads)
        if not items:
            raise LabelError(" ".join(warnings + ["No unique timed matches. Previous selections are unchanged."]))
        self.edition.validate(items)
        highlights.atomic_json(self.draft, {"format": 1, "edition": self.edition.identity,
                                           "items": items, "pages": pages,
                                           "model": highlight_sources.model() if ai else None})
        return warnings

    def save(self, payload):
        indices = payload.get("selected")
        if (not isinstance(indices, list) or len(indices) > highlights.MAX_ITEMS or
                any(type(i) is not int or not 0 <= i < len(self.items) for i in indices)):
            raise LabelError("Choose up to 50 items from this list.")
        items = [self.items[i] for i in indices]
        self.edition.validate(items)
        highlights.atomic_json(self.saved, {"format": 1, "edition": self.edition.identity, "items": items})

    def export(self):
        if not self.pack:
            raise LabelError("Build the pack before exporting.")
        result = self.pack.copy()
        if self.approved:
            result["highlights"] = self.approved
        else:
            result.pop("highlights", None)
        problems = pack_validate.validate_pack(result, allow_unreviewed=True)
        if problems:
            raise LabelError(problems[0])
        return result


def handle(data_dir, parts, payload=None):
    """The local operator can save only indices from a current, server-generated list."""
    if not parts and payload is None:
        return {"inputs": listing(data_dir)}
    if len(parts) not in (3, 4):
        raise LabelError("Choose a recording and a timing or pack file.")
    if not _lock.acquire(blocking=False):
        raise LabelError("Highlight preparation is busy. Try again when it finishes.")
    try:
        args = (data_dir, *parts[:3])
        session = Session(*args)
        action = parts[3] if len(parts) == 4 else None
        if payload is None:
            if action == "export":
                return session.export()
            if not action:
                return session.state()
        elif action in ("generate", "save"):
            if (action == "save" or "revision" in payload) and payload.get("revision") != session.revision:
                raise LabelError("The inputs changed. Reload before editing.")
            warnings = session.generate(payload) if action == "generate" else session.save(payload)
            state = Session(*args).state()
            state["warnings"].extend(warnings or [])
            return state
        raise LabelError("Unknown highlights action.")
    except (OSError, ValueError, KeyError, TypeError, IndexError) as error:
        raise LabelError(f"Could not prepare highlights: {error}") from None
    finally:
        _lock.release()
