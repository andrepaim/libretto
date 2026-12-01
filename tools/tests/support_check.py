"""Small invented recordings for the checklist tests (docs/checklist.md).

Sentences of ``numbered_edition`` have four words each ("Sentence number 7 here.").
"""
from __future__ import annotations

from support_score import make_recording, make_timing, numbered_edition


def checked_book(count=40, durations=None, placements=None, skips=None, dropped=None, conf=None,
                 aligned=None):
    """(edition, recording, timing) of method C with per-sentence ``conf`` and ``aligned`` overrides
    and ``dropped`` sentences per file (``forced.dropped_sentences``)."""
    edition = numbered_edition(count)
    durations = durations or {"a.mp3": 120_000, "b.mp3": 120_000}
    recording = make_recording(durations)
    if placements is None:
        half = count // 2
        placements = {
            "a.mp3": [(i, 10_000 + 5_000 * i, 14_000 + 5_000 * i) for i in range(half)],
            "b.mp3": [(i, 10_000 + 5_000 * (i - half), 14_000 + 5_000 * (i - half)) for i in range(half, count)],
        }
    timing = make_timing(edition, recording, placements, skips=skips)
    for entry in timing["files"]:
        for s in entry["sentences"]:
            s["conf"] = (conf or {}).get(s["id"], 0.95)
            s["aligned"] = (aligned or {}).get(s["id"], True)
        entry["forced"] = {"dropped_sentences": list((dropped or {}).get(entry["name"], []))}
    return edition, recording, timing


def drop(timing, name, ids):
    """Take sentences out of a file's placed list, as the aligner's removals do."""
    entry = next(f for f in timing["files"] if f["name"] == name)
    entry["sentences"] = [s for s in entry["sentences"] if s["id"] not in ids]
    entry["forced"]["dropped_sentences"] = sorted(set(entry["forced"]["dropped_sentences"]) | set(ids))
    return timing


def aligner_says(timing, name, sid, *, heard="", gap_ms=None, gain=300.0, needed=100.0):
    """The aligner's own record of a removed sentence (``forced.checked``, docs/formats.md 4):
    what it heard between the neighbours' words, the audio left there, and its gain."""
    entry = next(f for f in timing["files"] if f["name"] == name)
    entry["forced"].setdefault("checked", []).append({
        "kind": "dropped", "sentence": sid, "conf": 0.0, "tokens": 10, "gain": gain, "needed": needed,
        "gap_ms": list(gap_ms) if gap_ms is not None else None, "heard": heard})
    return timing


def placed(timing, name, sid):
    entry = next(f for f in timing["files"] if f["name"] == name)
    return next(s for s in entry["sentences"] if s["id"] == sid)
