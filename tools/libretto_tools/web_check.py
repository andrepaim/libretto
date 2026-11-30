"""The check page's records: one review record per recording and timing file (docs/formats.md 7).

The rules (which items, what the answers decide, how the time is counted) are in ``check``; this
module keeps the record on disk and gives the page what it shows. Like the labelling tool, it
never opens a labels file.

The record is ``recordings/<librivox_id>/review/<timing config>.json``. It is fixed to the timing
file by its SHA-256: when the timing changes, the record cannot be continued, and a new check
needs the old record moved away.
"""
from __future__ import annotations

import json
import threading
from datetime import datetime, timezone
from pathlib import Path

from . import check
from .check import CheckError
from .web_labels import LabelError, save_labels, valid_id

FORMAT = 1
TOOL = "libretto_tools.web_check 0.1.0"
COST_LIMIT_MINUTES_PER_HOUR = 3


def _iso(moment: datetime | None = None) -> str:
    return (moment or datetime.now(timezone.utc)).astimezone(timezone.utc).replace(microsecond=0).isoformat()


class ReviewError(LabelError):
    """A step the check cannot take; the server answers it with 400 and the message."""


def record_path(data_dir: Path, librivox_id, config: str) -> Path:
    return Path(data_dir) / "recordings" / str(librivox_id) / "review" / f"{config}.json"


def recompute(record: dict) -> dict:
    """Fill in everything that follows from the answers and the events: the verdict and what it
    keeps, the time of each item and the total. Called before every save."""
    plan = {"items": record["items"], "report": record["report"]}
    answers = [item.get("answer") for item in record["items"]]
    result = check.outcome(plan, answers)
    for key in ("verdict", "reasons", "faults", "faults_allowed", "answered", "total",
                "confirmed_skips", "refused_skips", "restored"):
        record[key] = result[key]
    counted = away = idle = 0
    per_item: dict[int, int] = {}
    for session in record["sessions"]:
        part = check.account(session["events"])
        counted += part["counted_ms"]
        away += part["away_ms"]
        idle += part["idle_ms"]
        for index, ms in part["items"].items():
            per_item[index] = per_item.get(index, 0) + ms
    for item in record["items"]:
        item["ms"] = per_item.get(item["index"], 0)
    record["counted_ms"] = counted
    record["away_ms"] = away
    record["idle_ms"] = idle
    record["minutes"] = round(counted / 60_000, 2)
    if record["verdict"] is None:
        record["finished_at"] = None
    elif not record.get("finished_at"):
        record["finished_at"] = record["updated_at"]
    return record


class CheckStore:
    _locks: dict[str, threading.Lock] = {}

    def __init__(self, data_dir: Path, librivox_id, config: str):
        if not valid_id(librivox_id) or not valid_id(config):
            raise ReviewError("not a recording or timing name")
        self.data_dir = Path(data_dir)
        self.librivox_id = librivox_id
        self.config = config
        self.path = record_path(self.data_dir, librivox_id, config)
        self.lock = CheckStore._locks.setdefault(str(self.path), threading.Lock())
        try:
            self.timing, self.timing_sha256, self.edition, self.recording = check.load_inputs(
                librivox_id, config, self.data_dir)
        except CheckError as error:
            raise ReviewError(str(error)) from None
        except (OSError, ValueError) as error:
            raise ReviewError(f"cannot read the inputs of the check: {error}") from None

    # --- the record -------------------------------------------------------------------------

    def plan(self) -> dict:
        return check.make_plan(self.timing, self.edition, self.recording, timing_sha256=self.timing_sha256)

    def load(self) -> dict | None:
        if not self.path.exists():
            return None
        record = json.loads(self.path.read_text(encoding="utf-8"))
        if record.get("format") != FORMAT:
            raise ReviewError(f"{self.path.name} has an unknown format")
        if record.get("checklist") != check.CHECKLIST_VERSION:
            raise ReviewError(f"{self.path} was made with checklist {record.get('checklist')}; this tool "
                              f"has checklist {check.CHECKLIST_VERSION}. Move it away to check again.")
        if (record.get("timing") or {}).get("sha256") != self.timing_sha256:
            raise ReviewError(f"The timing file has changed since this check began ({self.path} was made on "
                              f"timing {record['timing'].get('sha256')}, the file is now {self.timing_sha256}). "
                              "Move the record away to check the new timing.")
        return record

    def _save(self, record: dict, now=None) -> dict:
        record["updated_at"] = _iso(now)
        recompute(record)
        save_labels(self.path, record)
        return record

    def start(self, now=None) -> dict:
        with self.lock:
            record = self.load()
            if record is not None:
                return record
            plan = self.plan()
            items = []
            for item in plan["items"]:
                items.append(dict(item, answer=None, answered_at=None, ms=0, history=[]))
            record = {
                "format": FORMAT,
                "checklist": plan["checklist"],
                "tool": TOOL,
                "librivox_id": self.recording.get("librivox_id"),
                "timing": {"config": self.config, "sha256": self.timing_sha256,
                           "method": self.timing.get("method")},
                "edition": dict(self.timing.get("edition") or {}),
                "started_at": _iso(now),
                "updated_at": _iso(now),
                "finished_at": None,
                "audio_ms": plan["audio_ms"],
                "spots_wanted": plan["spots_wanted"],
                "play_ms": plan["play_ms"],
                "report": plan["report"],
                "items": items,
                "sessions": [],
            }
            return self._save(record, now)

    def _session(self, record, session_id, now):
        if not isinstance(session_id, str) or not valid_id(session_id):
            raise ReviewError("the page must name its session")
        for session in record["sessions"]:
            if session["id"] == session_id:
                return session
        session = {"id": session_id, "started_at": _iso(now), "events": []}
        record["sessions"].append(session)
        return session

    def _add_events(self, record, session_id, events, now):
        session = self._session(record, session_id, now)
        try:
            joined = check.check_events(session["events"] + list(events or []))
        except ValueError as error:
            raise ReviewError(f"bad events: {error}") from None
        session["events"] = joined

    def events(self, session_id, events, now=None) -> dict:
        with self.lock:
            record = self._require()
            self._add_events(record, session_id, events, now)
            return self._save(record, now)

    def answer(self, index, answer, session_id, events=(), now=None) -> dict:
        with self.lock:
            record = self._require()
            items = record["items"]
            if isinstance(index, bool) or not isinstance(index, int) or not 0 <= index < len(items):
                raise ReviewError("no such item")
            item = items[index]
            if answer not in item["answers"]:
                raise ReviewError(f"{answer!r} is not an answer to this item")
            if index > 0 and items[0].get("answer") is None:
                raise ReviewError("read the automatic report first")
            self._add_events(record, session_id, events, now)
            item["answer"] = answer
            item["answered_at"] = _iso(now)
            item["history"].append({"answer": answer, "at": item["answered_at"], "session": session_id})
            return self._save(record, now)

    def _require(self) -> dict:
        record = self.load()
        if record is None:
            raise ReviewError("the check has not been started for this timing file")
        return record

    # --- what the page shows ----------------------------------------------------------------

    def files(self) -> list[dict]:
        titles = {f["name"]: f.get("section_title", "") for f in self.recording.get("files") or []}
        durations = {f["name"]: f.get("duration_ms") for f in self.recording.get("files") or []}
        out = []
        for entry in self.timing.get("files") or []:
            out.append({
                "name": entry["name"],
                "section_title": titles.get(entry["name"], ""),
                "duration_ms": durations.get(entry["name"]),
                "state": entry.get("state"),
                "sentences": sorted([[s["id"], s["start_ms"], s["end_ms"]] for s in entry.get("sentences") or []],
                                    key=lambda row: row[1]),
                "skips": [dict(s) for s in entry.get("proposed_skips") or []],
            })
        return out

    def state(self) -> dict:
        record = self.load()
        if record is None:
            plan = self.plan()
            items = [dict(item, answer=None, ms=0) for item in plan["items"]]
            summary = {"report": plan["report"], "items": items, "audio_ms": plan["audio_ms"],
                       "play_ms": plan["play_ms"], "verdict": None, "reasons": [], "counted_ms": 0,
                       "minutes": 0, "answered": 0, "total": len(items), "faults": 0,
                       "faults_allowed": sum(1 for i in items if i["kind"] in check.FAULT_KINDS) // 4,
                       "started_at": None, "finished_at": None, "restored": [],
                       "confirmed_skips": [], "refused_skips": [], "sessions_ms": {}}
        else:
            summary = {key: record.get(key) for key in (
                "report", "items", "audio_ms", "play_ms", "verdict", "reasons", "counted_ms", "minutes",
                "answered", "total", "faults", "faults_allowed", "started_at", "finished_at", "restored",
                "confirmed_skips", "refused_skips")}
            summary["items"] = [{k: v for k, v in item.items() if k != "history"} for item in record["items"]]
            summary["sessions_ms"] = {s["id"]: check.account(s["events"])["counted_ms"] for s in record["sessions"]}
        hours = summary["audio_ms"] / 3_600_000
        return dict(
            summary,
            librivox_id=self.recording.get("librivox_id"),
            title=self.recording.get("title", ""),
            config=self.config,
            method=self.timing.get("method"),
            checklist=check.CHECKLIST_VERSION,
            timing_sha256=self.timing_sha256,
            started=record is not None,
            record_path=str(self.path),
            idle_cap_ms=check.IDLE_CAP_MS,
            budget_minutes=round(COST_LIMIT_MINUTES_PER_HOUR * hours, 2),
            files=self.files(),
            pack_command=(f"python -m libretto_tools.pack build {self.librivox_id} --timing {self.config} --review"),
        )

    def text(self) -> dict:
        """The edition's text for the page, without words (most of the file)."""
        e = self.edition
        return {"text": e["text"], "blocks": [[b["start"], b["end"], b["kind"]] for b in e["blocks"]],
                "sentences": [[s["start"], s["end"], s["block"]] for s in e["sentences"]]}


def list_checks(data_dir: Path) -> list[dict]:
    """Every timing file under the data directory, with the state of its review record."""
    out = []
    recordings = Path(data_dir) / "recordings"
    if not recordings.is_dir():
        return out
    for rec_dir in sorted(recordings.iterdir()):
        if not rec_dir.is_dir() or not valid_id(rec_dir.name) or not (rec_dir / "recording.json").is_file():
            continue
        try:
            title = json.loads((rec_dir / "recording.json").read_text(encoding="utf-8")).get("title", "")
        except (OSError, ValueError):
            title = ""
        for timing in sorted((rec_dir / "timing").glob("*.json")):
            if not valid_id(timing.stem):
                continue
            row = {"librivox_id": rec_dir.name, "title": title, "config": timing.stem, "record": None}
            path = record_path(data_dir, rec_dir.name, timing.stem)
            if path.exists():
                try:
                    record = json.loads(path.read_text(encoding="utf-8"))
                    current = check.sha256_bytes(timing.read_bytes()) == (record.get("timing") or {}).get("sha256")
                    row["record"] = {"verdict": record.get("verdict"), "answered": record.get("answered"),
                                     "total": record.get("total"), "minutes": record.get("minutes"),
                                     "current": current}
                except (OSError, ValueError):
                    row["record"] = {"error": "unreadable"}
            out.append(row)
    return out
