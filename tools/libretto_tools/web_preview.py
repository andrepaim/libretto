"""Data for the preview page: a prepared edition (formats.md 5), or a timing file (4) with its
edition (1), turned into one shape the page plays.

This module is used only by the preview. The labelling tool does not import it.
"""
from __future__ import annotations

import json
from pathlib import Path
from urllib.parse import quote

from .web_labels import LabelError, valid_id


class PreviewError(LabelError):
    pass


def _load(path: Path):
    return json.loads(path.read_text(encoding="utf-8"))


def list_previews(data_dir: Path) -> list[dict]:
    """Every pack and timing file under the data directory."""
    out = []
    recordings = Path(data_dir) / "recordings"
    if not recordings.is_dir():
        return out
    for rec_dir in sorted(recordings.iterdir()):
        if not rec_dir.is_dir() or not valid_id(rec_dir.name):
            continue
        title = ""
        try:
            title = _load(rec_dir / "recording.json").get("title", "")
        except (OSError, ValueError):
            pass
        lid = int(rec_dir.name) if rec_dir.name.isdigit() else rec_dir.name
        for pack in sorted((rec_dir / "pack").glob("*.edition-pack.json")):
            out.append({"librivox_id": lid, "title": title, "kind": "pack", "name": pack.name,
                        "url": f"/preview/?id={quote(rec_dir.name)}&pack=1"})
        for timing in sorted((rec_dir / "timing").glob("*.json")):
            if valid_id(timing.stem):
                out.append({"librivox_id": lid, "title": title, "kind": "timing",
                            "name": timing.stem,
                            "url": f"/preview/?id={quote(rec_dir.name)}&timing={quote(timing.stem)}"})
    return out


def _recording(data_dir: Path, librivox_id) -> dict:
    path = Path(data_dir) / "recordings" / str(librivox_id) / "recording.json"
    return _load(path) if path.exists() else {}


def _durations(recording: dict) -> dict:
    return {f["name"]: f.get("duration_ms") for f in recording.get("files", [])}


def _find_edition(data_dir: Path, text_sha256: str, gutenberg_id=None) -> dict:
    texts = Path(data_dir) / "texts"
    candidates = []
    if gutenberg_id is not None and valid_id(gutenberg_id):
        candidates.append(texts / str(gutenberg_id) / "edition.json")
    if texts.is_dir():
        candidates.extend(sorted(texts.glob("*/edition.json")))
    for path in candidates:
        if path.exists():
            edition = _load(path)
            if edition.get("text_sha256") == text_sha256:
                return edition
    raise PreviewError("the edition this file was made for is not in the data directory")


def _view(librivox_id, title, source, text_part, files) -> dict:
    return {
        "librivox_id": librivox_id, "title": title, "source": source,
        "text": text_part["text"], "blocks": text_part["blocks"],
        "chapters": text_part.get("chapters", []),
        "sentences": [[s["start"], s["end"], s["block"]] for s in text_part["sentences"]],
        "files": files,
    }


def pack_view(data_dir: Path, librivox_id) -> dict:
    if not valid_id(librivox_id):
        raise PreviewError("not a recording identifier")
    rec_dir = Path(data_dir) / "recordings" / str(librivox_id)
    path = rec_dir / "pack" / f"{librivox_id}.edition-pack.json"
    if not path.exists():
        packs = sorted((rec_dir / "pack").glob("*.edition-pack.json"))
        if not packs:
            raise PreviewError("no prepared edition for this recording")
        path = packs[0]
    pack = _load(path)
    text = pack["text"]
    if not text.get("included"):
        text = _find_edition(data_dir, text["text_sha256"])
    text, local = _local_text(text)
    durations = {f["name"]: f.get("duration_ms") for f in pack["recording"]["files"]}
    files = []
    for entry in pack["timing"]["files"]:
        files.append({
            "name": entry["name"], "url": f"/audio/{quote(str(librivox_id))}/{quote(entry['name'], safe='')}",
            "duration_ms": durations.get(entry["name"]),
            "sentences": [[local[s["id"]], s["start_ms"], s["end_ms"]] for s in entry["sentences"]
                          if s["id"] in local],
            "skips": [dict(s) for s in entry.get("skips", [])],
        })
    title = _recording(data_dir, librivox_id).get("title", "")
    view = _view(librivox_id, title, f"prepared edition {path.name}, version {pack.get('version')}",
                 text, files)
    view["pack_name"] = path.name
    view["sentence_ids"] = sorted(local, key=local.get)
    return view


def _local_text(text: dict) -> tuple[dict, dict[int, int]]:
    """The page finds sentences and blocks by their position in their arrays. A pack names them by
    the edition's identifiers and may carry only part of the text (formats.md section 5), so number
    them from 0 here; offsets already count from the start of the included text. Returns the text
    and a map from edition sentence identifier to position. Rows with no ``id`` (a whole edition, or
    a pack written before identifiers were explicit) are numbered by position."""
    block_at = {b.get("id", i): i for i, b in enumerate(text["blocks"])}
    local = {s.get("id", i): i for i, s in enumerate(text["sentences"])}
    sentences = [dict(s, block=block_at.get(s["block"], s["block"])) for s in text["sentences"]]
    return dict(text, sentences=sentences), local


def timing_view(data_dir: Path, librivox_id, config: str) -> dict:
    if not valid_id(librivox_id) or not valid_id(config):
        raise PreviewError("not a recording or timing name")
    path = Path(data_dir) / "recordings" / str(librivox_id) / "timing" / f"{config}.json"
    if not path.exists():
        raise PreviewError("no such timing file")
    timing = _load(path)
    edition_ref = timing["edition"]
    edition = _find_edition(data_dir, edition_ref["text_sha256"], edition_ref.get("gutenberg_id"))
    recording = _recording(data_dir, librivox_id)
    durations = _durations(recording)
    files = []
    for entry in timing["files"]:
        files.append({
            "name": entry["name"], "url": f"/audio/{quote(str(librivox_id))}/{quote(entry['name'], safe='')}",
            "duration_ms": durations.get(entry["name"]),
            "sentences": [[s["id"], s["start_ms"], s["end_ms"]] for s in entry["sentences"]],
            "skips": [dict(s, proposed=True) for s in entry.get("proposed_skips", [])],
            "state": entry.get("state"),
        })
    return _view(librivox_id, recording.get("title", ""),
                 f"timing file {config}.json (method {timing.get('method')}, not checked by a person)",
                 edition, files)
