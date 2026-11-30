"""The checklist a person follows to accept or reject a prepared edition (docs/checklist.md).

    python -m libretto_tools.check <librivox_id> --timing <config>     the items, and what they cost

This module holds the rules, so that they can be tested and redone by hand: which items the
checklist asks for one timing file (``make_plan``), what the answers decide (``outcome``) and how
the human time is counted from the page's events (``account``). The check page
(``web_check``) shows the items, plays them and writes the review record. Nothing here reads a
labels file: the check must never lean on a hand-made label.

The spot-check rule (docs/checklist.md, step 5), so it can be redone by hand:

- How many: ``ceil(SPOTS_PER_HOUR * hours)``, where hours is the summed length of the audio files
  that have a placed sentence.
- Candidates, each a place to listen to, in five lists:
  1. ``not_aligned``: every placed sentence with ``aligned`` false, lowest ``conf`` first.
  2. ``low_conf``: every placed sentence whose stretch (it and its neighbours in time in the same
     file) has a mean ``conf`` below ``LOW_CONF_BELOW``, lowest mean first.
  3. ``gap``: every stretch of at least ``GAP_MIN_MS`` between two placed sentences of a file in
     which no sentence is placed, longest first; stretches that hold a proposed skip or that a
     removed-sentence item already plays are left out.
  4. ``length``: every placed sentence of at least three words whose milliseconds per word lie
     more than ``LENGTH_FACTOR`` times above or below the median of the recording, farthest
     (``abs(log(ratio))``) first.
  5. ``random``: every placed sentence, by the SHA-256 hex digest of
     ``libretto-check/<checklist>/<timing sha256>/<file name>/<sentence id>``.
  Ties inside a list are broken by that same digest.
- Picking: the lists are taken in turn, 1 to 5 and again, each time the first candidate of the
  list whose excerpt does not come within ``SPOT_SPACING`` of an excerpt already chosen in the
  same file (the fixed items of steps 2 to 4 count as chosen). A list with nothing left is passed
  over. It stops at the number wanted.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import statistics
import sys
from pathlib import Path

CHECKLIST_VERSION = "1"
SPOTS_PER_HOUR = 4
SPOT_SPACING = 30_000
IDLE_CAP_MS = 20_000
GAP_MIN_MS = 3_000
LOW_CONF_BELOW = 0.5
LENGTH_FACTOR = 1.6

# excerpt lengths, all in milliseconds
SPOT_BEFORE, SPOT_AFTER = 3_000, 5_000
START_LOOKBACK, START_MIN_LEAD, START_AFTER = 10_000, 3_000, 5_000
END_BEFORE, END_LAST_PART, END_MIN_AFTER, END_MAX_AFTER = 2_000, 6_000, 3_000, 8_000
SKIP_WHOLE_MAX, SKIP_AROUND, SKIP_INSIDE = 6_000, 1_000, 4_000
REMOVED_BEFORE, REMOVED_AFTER, REMOVED_WHOLE_MAX, REMOVED_EDGE = 6_000, 4_000, 45_000, 4_000
GAP_AROUND, GAP_WHOLE_MAX = 3_000, 10_000
NO_TEXT_PART = 8_000
# restoring a removed sentence into the gap left for it
RESTORE_MIN_PER_SENTENCE, RESTORE_BASE, RESTORE_PER_WORD = 300, 2_000, 500
MIN_SEGMENT = 200

ANSWERS = {
    "report": ("read",),
    "skip": ("confirm", "refuse", "cannot_tell"),
    "file_start": ("right", "off", "wrong", "cannot_tell"),
    "file_end": ("right", "off", "wrong", "cannot_tell"),
    "spot": ("right", "off", "wrong", "cannot_tell"),
    "removed": ("not_read", "read_in_gap", "read_otherwise", "cannot_tell"),
    "no_text_file": ("right", "wrong", "cannot_tell"),
}
FAULT_KINDS = ("file_start", "file_end", "spot", "removed", "no_text_file")
SIGNALS = ("not_aligned", "low_conf", "gap", "length", "random")
EVENT_TYPES = {"begin", "show", "play", "stop", "input", "answer", "hidden", "visible", "blur",
               "focus", "pause", "resume"}
ACTIVITY = {"begin", "show", "play", "stop", "input", "answer", "visible", "focus", "resume"}
MATCHED_STATES = ("matched", "no_book_text")


class CheckError(ValueError):
    """Something the check cannot do, with a message for the person."""


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _digest(*parts) -> str:
    return hashlib.sha256("/".join(str(p) for p in ("libretto-check",) + parts).encode()).hexdigest()


def _clip(segments, duration):
    out = []
    for a, b in segments:
        a, b = max(0, int(a)), min(int(duration), int(b))
        if b - a >= MIN_SEGMENT:
            out.append([a, b])
    return out


def _overlaps(segments, taken, margin=0) -> bool:
    return any(a < d + margin and c - margin < b for a, b in segments for c, d in taken)


def _words(edition, sid) -> int:
    s = edition["sentences"][sid]
    return s["last_word"] - s["first_word"] + 1


# --- the automatic report ------------------------------------------------------------------


def automatic_report(timing: dict, edition: dict, recording: dict) -> dict:
    """Step 1 of the checklist: what the tools say, before anyone listens."""
    from .pack import PackError, build_pack, timing_acceptance

    refusals: list[str] = []
    accepted, reasons = timing_acceptance(timing)
    if not accepted:
        refusals.append("The matcher did not accept this recording: " + ("; ".join(reasons) or "no reason given") + ".")
    durations = {f["name"]: f.get("duration_ms") for f in recording.get("files") or []}
    files = []
    for entry in timing.get("files") or []:
        state = entry.get("state")
        if state not in MATCHED_STATES:
            refusals.append(f"Audio file {entry.get('name')} is {state}, not matched.")
        placed = sorted(entry.get("sentences") or [], key=lambda s: s["start_ms"])
        gaps = [b["start_ms"] - a["end_ms"] for a, b in zip(placed, placed[1:])]
        files.append({
            "name": entry.get("name"),
            "state": state,
            "duration_ms": durations.get(entry.get("name")),
            "placed": len(placed),
            "first_sentence": placed[0]["id"] if placed else None,
            "last_sentence": placed[-1]["id"] if placed else None,
            "low_conf": sum(1 for s in placed if (s.get("conf") is not None and s["conf"] < 0.5)),
            "not_aligned": sum(1 for s in placed if s.get("aligned") is False),
            "removed": len((entry.get("forced") or {}).get("dropped_sentences") or []),
            "longest_gap_ms": max(gaps) if gaps else None,
            "proposed_skips": len(entry.get("proposed_skips") or []),
        })
    order = timing.get("order") or {}
    if order.get("in_text_order") is False:
        refusals.append("The audio files are not in the order of the text: "
                        + "; ".join(str(p) for p in order.get("problems") or []) + ".")
    try:
        build_pack(edition, recording, timing, force=True)
    except PackError as error:
        refusals.extend(p for p in error.problems if p not in refusals)
    return {
        "method": timing.get("method"),
        "accepted": accepted,
        "reasons": reasons,
        "warnings": [str(w) for w in timing.get("warnings") or []],
        "files": files,
        "refusals": refusals,
        "refuses": bool(refusals),
    }


# --- the items -------------------------------------------------------------------------------


def _placed(entry) -> list[dict]:
    return sorted(entry.get("sentences") or [], key=lambda s: (s["start_ms"], s["end_ms"]))


def _skips(entry) -> list[dict]:
    return sorted(entry.get("proposed_skips") or [], key=lambda s: s["start_ms"])


def _start_anchor(skips, before_ms) -> int:
    ends = [s["end_ms"] for s in skips if s["end_ms"] <= before_ms]
    return max(ends) if ends else 0


def _end_anchor(skips, after_ms, duration) -> int:
    starts = [s["start_ms"] for s in skips if s["start_ms"] >= after_ms]
    return min(starts) if starts else duration


def _skip_item(name, skip, duration):
    a, b = skip["start_ms"], skip["end_ms"]
    if b - a <= SKIP_WHOLE_MAX:
        segments = [[a - SKIP_AROUND, b + SKIP_AROUND]]
    else:
        segments = []
        if a > 0:
            segments.append([a - SKIP_AROUND, a + SKIP_INSIDE])
        if b < duration:
            segments.append([b - SKIP_INSIDE, b + SKIP_AROUND])
        if not segments:
            segments = [[0, SKIP_INSIDE + SKIP_AROUND], [duration - SKIP_INSIDE - SKIP_AROUND, duration]]
    return {"kind": "skip", "file": name, "segments": _clip(segments, duration),
            "skip": {"start_ms": a, "end_ms": b, "kind": skip.get("kind")}, "sentences": [],
            "why": f"proposed skip ({skip.get('kind')}), {(b - a) / 1000:.1f} s"}


def _removed_runs(entry, placed) -> list[list[int]]:
    ids = {s["id"] for s in placed}
    missing = set((entry.get("forced") or {}).get("dropped_sentences") or [])
    if ids:
        missing |= set(range(min(ids), max(ids) + 1)) - ids
    runs: list[list[int]] = []
    for sid in sorted(missing - ids):
        if runs and sid == runs[-1][-1] + 1:
            runs[-1].append(sid)
        else:
            runs.append([sid])
    return runs


def _removed_item(name, run, placed, skips, duration, edition):
    before = [s for s in placed if s["id"] < run[0]]
    after = [s for s in placed if s["id"] > run[-1]]
    prev = max(before, key=lambda s: s["id"]) if before else None
    nxt = min(after, key=lambda s: s["id"]) if after else None
    gap_a = prev["end_ms"] if prev else _start_anchor(skips, nxt["start_ms"] if nxt else duration)
    gap_b = nxt["start_ms"] if nxt else _end_anchor(skips, gap_a, duration)
    gap_b = max(gap_a, gap_b)
    a = max(prev["start_ms"] if prev else gap_a, gap_a - REMOVED_BEFORE)
    b = gap_b + REMOVED_AFTER
    whole = b - a <= REMOVED_WHOLE_MAX
    if whole:
        segments = [[a, b]]
    else:
        segments = [[a, gap_a + REMOVED_EDGE], [gap_b - REMOVED_EDGE, b]]
    words = sum(_words(edition, sid) for sid in run)
    limit = RESTORE_BASE + RESTORE_PER_WORD * words
    least = RESTORE_MIN_PER_SENTENCE * len(run)
    gap = gap_b - gap_a
    rule = (f"restored only between two placed sentences, into a gap of {least} to {limit} ms "
            f"({len(run)} sentence(s), {words} words); this gap is {gap} ms")
    restore = None
    if not whole:
        rule += ", too long to be played whole"
    if whole and prev is not None and nxt is not None and least <= gap <= limit:
        restore, at, done = [], gap_a, 0
        for sid in run:
            done += _words(edition, sid)
            end = gap_a + round(gap * done / words)
            restore.append({"id": sid, "start_ms": at, "end_ms": end})
            at = end
    return {"kind": "removed", "file": name, "segments": _clip(segments, duration), "sentences": run,
            "gap": [gap_a, gap_b], "neighbours": [prev["id"] if prev else None, nxt["id"] if nxt else None],
            "restore": restore, "restore_rule": rule}


def make_plan(timing: dict, edition: dict, recording: dict, *, timing_sha256: str) -> dict:
    """Every item of the checklist for one timing file, in the order the person does them."""
    durations = {f["name"]: int(f["duration_ms"]) for f in recording.get("files") or []}
    fixed: list[dict] = []
    removed_pairs = set()
    candidates = {signal: [] for signal in SIGNALS}
    all_placed = []
    audio_ms = 0
    for file_index, entry in enumerate(timing.get("files") or []):
        name = entry["name"]
        duration = durations.get(name) or 0
        placed = _placed(entry)
        skips = _skips(entry)
        for skip in skips:
            fixed.append(_skip_item(name, skip, duration))
        if not placed:
            if entry.get("state") == "no_book_text":
                middle = duration // 2
                fixed.append({"kind": "no_text_file", "file": name, "sentences": [],
                              "segments": _clip([[0, NO_TEXT_PART],
                                                 [middle - NO_TEXT_PART // 2, middle + NO_TEXT_PART // 2]], duration),
                              "why": "the tools found no book text in this file"})
            continue
        audio_ms += duration
        first, last = placed[0], placed[-1]
        lead_from = max(_start_anchor(skips, first["start_ms"]), first["start_ms"] - START_LOOKBACK)
        lead_from = min(lead_from, first["start_ms"] - START_MIN_LEAD)
        fixed.append({"kind": "file_start", "file": name, "sentences": [first["id"]],
                      "segments": _clip([[lead_from, first["start_ms"] + START_AFTER]], duration),
                      "why": "the first sentence of the book in this file"})
        tail_to = min(_end_anchor(skips, last["end_ms"], duration), last["end_ms"] + END_MAX_AFTER)
        tail_to = max(tail_to, last["end_ms"] + END_MIN_AFTER)
        fixed.append({"kind": "file_end", "file": name, "sentences": [last["id"]],
                      "segments": _clip([[max(last["start_ms"] - END_BEFORE, last["end_ms"] - END_LAST_PART),
                                          tail_to]], duration),
                      "why": "the last sentence of the book in this file"})
        dropped = set((entry.get("forced") or {}).get("dropped_sentences") or [])
        for run in _removed_runs(entry, placed):
            item = _removed_item(name, run, placed, skips, duration, edition)
            item["why"] = (f"{len(run)} sentence(s) not placed here: "
                           + ("removed by the aligner" if set(run) <= dropped else "never placed"))
            fixed.append(item)
            removed_pairs.add((name, item["neighbours"][0], item["neighbours"][1]))
        # spot-check candidates
        for k, s in enumerate(placed):
            seg = _clip([[s["start_ms"] - SPOT_BEFORE, s["start_ms"] + SPOT_AFTER]], duration)
            tie = _digest(CHECKLIST_VERSION, timing_sha256, name, s["id"])
            base = {"kind": "spot", "file": name, "sentences": [s["id"]], "segments": seg, "tie": tie}
            all_placed.append((s, base))
            if s.get("aligned") is False:
                candidates["not_aligned"].append(((s.get("conf") or 0.0, tie), dict(
                    base, signal="not_aligned", why=f"not aligned (confidence {s.get('conf')})")))
            if s.get("conf") is not None:
                window = [p.get("conf") for p in placed[max(0, k - 1):k + 2] if p.get("conf") is not None]
                mean = sum(window) / len(window)
                if mean < LOW_CONF_BELOW:
                    candidates["low_conf"].append(((mean, tie), dict(
                        base, signal="low_conf",
                        why=f"low-confidence stretch (mean {mean:.3f} over {len(window)} sentences)")))
            candidates["random"].append(((tie,), dict(base, signal="random", why="seeded draw")))
        for prev, nxt in zip(placed, placed[1:]):
            gap = nxt["start_ms"] - prev["end_ms"]
            if gap < GAP_MIN_MS or (name, prev["id"], nxt["id"]) in removed_pairs:
                continue
            if any(prev["end_ms"] <= sk["start_ms"] and sk["end_ms"] <= nxt["start_ms"] for sk in skips):
                continue
            if gap <= GAP_WHOLE_MAX:
                seg = [[prev["end_ms"] - GAP_AROUND, nxt["start_ms"] + GAP_AROUND]]
            else:
                seg = [[prev["end_ms"] - GAP_AROUND, prev["end_ms"] + GAP_AROUND],
                       [nxt["start_ms"] - GAP_AROUND, nxt["start_ms"] + GAP_AROUND]]
            tie = _digest(CHECKLIST_VERSION, timing_sha256, name, "gap", prev["id"])
            candidates["gap"].append(((-gap, tie), {
                "kind": "spot", "signal": "gap", "file": name, "sentences": [prev["id"], nxt["id"]],
                "segments": _clip(seg, duration), "gap": [prev["end_ms"], nxt["start_ms"]], "tie": tie,
                "why": f"{gap / 1000:.1f} s with no sentence placed"}))
    ratios = []
    for s, base in all_placed:
        words = _words(edition, s["id"])
        if words >= 3 and s["end_ms"] > s["start_ms"]:
            ratios.append((s, base, (s["end_ms"] - s["start_ms"]) / words))
    if ratios:
        median = statistics.median(r for _, _, r in ratios)
        for s, base, r in ratios:
            score = abs(math.log(r / median))
            if score < math.log(LENGTH_FACTOR):
                continue
            candidates["length"].append(((-score, base["tie"]), dict(
                base, signal="length", why=f"{r:.0f} ms a word, the median is {median:.0f}")))

    wanted = math.ceil(SPOTS_PER_HOUR * audio_ms / 3_600_000)
    queues = {signal: [c for _, c in sorted(candidates[signal], key=lambda pair: pair[0])] for signal in SIGNALS}
    taken: dict[str, list] = {}
    for item in fixed:
        taken.setdefault(item["file"], []).extend(item["segments"])
    spots: list[dict] = []
    while len(spots) < wanted and any(queues.values()):
        for signal in SIGNALS:
            if len(spots) >= wanted:
                break
            queue = queues[signal]
            while queue:
                candidate = queue.pop(0)
                mine = taken.setdefault(candidate["file"], [])
                if candidate["segments"] and not _overlaps(candidate["segments"], mine, SPOT_SPACING):
                    candidate = dict(candidate, pick=len(spots))
                    spots.append(candidate)
                    mine.extend(candidate["segments"])
                    break
    file_order = {entry["name"]: i for i, entry in enumerate(timing.get("files") or [])}
    body = sorted(fixed + spots, key=lambda item: (file_order[item["file"]],
                                                    item["segments"][0][0] if item["segments"] else 0))
    report = automatic_report(timing, edition, recording)
    items = [{"kind": "report", "file": None, "segments": [], "sentences": [],
              "why": "the automatic report"}] + body
    for index, item in enumerate(items):
        item.pop("tie", None)
        item["index"] = index
        item["answers"] = list(ANSWERS[item["kind"]])
        item["file_index"] = file_order.get(item["file"])
        if item["sentences"]:
            item["sentence_starts"] = [edition["sentences"][sid]["start"] for sid in item["sentences"]]
    return {
        "checklist": CHECKLIST_VERSION,
        "timing_sha256": timing_sha256,
        "audio_ms": audio_ms,
        "spots_wanted": wanted,
        "play_ms": sum(b - a for item in items for a, b in item["segments"]),
        "report": report,
        "items": items,
    }


# --- what the answers decide -------------------------------------------------------------


def _where(item) -> str:
    names = {"file_start": "the start of", "file_end": "the end of", "spot": "a spot check in",
             "removed": "removed sentence(s) in", "no_text_file": "the file with no book text",
             "skip": "a skip in"}
    first = item["segments"][0][0] if item["segments"] else 0
    return f"item {item['index']} ({names.get(item['kind'], item['kind'])} {item['file']} at {first / 1000:.1f} s)"


def outcome(plan: dict, answers: list) -> dict:
    """What the answers in force (one per item, None when not yet answered) decide."""
    items = plan["items"]
    if len(answers) != len(items):
        raise ValueError("one answer per item")
    reasons, confirmed, refused, restored = [], [], [], []
    faults = 0
    fault_places = sum(1 for item in items if item["kind"] in FAULT_KINDS)
    allowed = fault_places // 4
    for item, answer in zip(items, answers):
        if answer is None:
            continue
        if answer not in ANSWERS[item["kind"]]:
            raise ValueError(f"{answer!r} is not an answer to a {item['kind']} item")
        kind = item["kind"]
        if kind == "report":
            if plan["report"]["refuses"]:
                reasons.extend("The automatic report refuses it: " + r for r in plan["report"]["refusals"])
        elif kind == "skip":
            row = dict(file=item["file"], **item["skip"])
            (confirmed if answer == "confirm" else refused).append(row)
        elif answer == "wrong":
            reasons.append(f"The highlight is wrong at {_where(item)}.")
        elif kind == "removed":
            if answer == "read_in_gap" and item.get("restore"):
                restored.extend(dict(file=item["file"], **row) for row in item["restore"])
            elif answer != "not_read":
                faults += 1
        elif answer != "right":
            faults += 1
    if faults > allowed:
        reasons.append(f"{faults} places are off or cannot be told; at most {allowed} of the "
                       f"{fault_places} looked at may be.")
    complete = all(a is not None for a in answers)
    verdict = "rejected" if reasons else ("accepted" if complete else None)
    return {
        "verdict": verdict,
        "reasons": reasons,
        "faults": faults,
        "faults_allowed": allowed,
        "answered": sum(1 for a in answers if a is not None),
        "total": len(items),
        "confirmed_skips": confirmed,
        "refused_skips": refused,
        "restored": restored,
    }


# --- the time --------------------------------------------------------------------------------


def check_events(events) -> list:
    """The events as sent by the page, refused if malformed: ``[t_ms, type]`` or ``[t_ms, "show",
    item index]``, in time order."""
    if not isinstance(events, list) or len(events) > 20_000:
        raise ValueError("events must be a list")
    previous = 0
    out = []
    for event in events:
        if not isinstance(event, list) or len(event) not in (2, 3):
            raise ValueError("an event is [time, type] or [time, 'show', item]")
        t, kind = event[0], event[1]
        if isinstance(t, bool) or not isinstance(t, (int, float)) or t < previous or t > 10 ** 9:
            raise ValueError("event times must be milliseconds in order")
        if kind not in EVENT_TYPES:
            raise ValueError(f"unknown event {kind!r}")
        if kind == "show":
            if len(event) != 3 or isinstance(event[2], bool) or not isinstance(event[2], int):
                raise ValueError("a show event names its item")
            out.append([int(t), kind, event[2]])
        else:
            out.append([int(t), kind])
        previous = t
    return out


def account(events, idle_cap_ms: int = IDLE_CAP_MS) -> dict:
    """The human time in one session of the check page, by the rule of docs/checklist.md:

    - time counts from the first event to the last;
    - it does not count while the page is hidden (``hidden`` until ``visible``) or the person has
      paused the check (``pause`` until ``resume``);
    - while an excerpt plays (``play`` until ``stop``) it all counts;
    - otherwise, it counts for at most ``idle_cap_ms`` after the last sign of the person (a key, a
      click, the window taking focus, an item shown, playing starting or ending); the rest is idle.

    Counted time is given to the item last shown. Returns ``counted_ms``, ``away_ms``,
    ``idle_ms`` and ``items`` ({index: ms})."""
    events = check_events(events)
    counted = away = idle = 0
    per_item: dict[int, int] = {}
    hidden = paused = playing = False
    current = None
    last_act = events[0][0] if events else 0
    for i, event in enumerate(events):
        t, kind = event[0], event[1]
        if kind in ACTIVITY:
            last_act = t
        if kind == "show":
            current = event[2]
        elif kind == "hidden":
            hidden = True
        elif kind == "visible":
            hidden = False
        elif kind == "pause":
            paused = True
        elif kind == "resume":
            paused = False
        elif kind == "play":
            playing = True
        elif kind == "stop":
            playing = False
        if i + 1 == len(events):
            break
        dt = events[i + 1][0] - t
        if hidden or paused:
            away += dt
            continue
        if playing:
            got = dt
        else:
            got = min(dt, max(0, idle_cap_ms - (t - last_act)))
            idle += dt - got
        counted += got
        if current is not None and got:
            per_item[current] = per_item.get(current, 0) + got
    return {"counted_ms": counted, "away_ms": away, "idle_ms": idle, "items": per_item}


# --- command line ------------------------------------------------------------------------------


def load_inputs(librivox_id, config: str, data_dir: Path | None = None):
    """(timing, timing sha256, edition, recording) for a recording and a timing config."""
    from . import paths

    base = Path(data_dir) if data_dir else paths.data_dir()
    folder = base / "recordings" / str(librivox_id)
    timing_path = folder / "timing" / f"{config}.json"
    try:
        raw = timing_path.read_bytes()
    except FileNotFoundError:
        raise CheckError(f"There is no timing file {timing_path}.") from None
    timing = json.loads(raw.decode("utf-8"))
    recording = json.loads((folder / "recording.json").read_text(encoding="utf-8"))
    ref = timing.get("edition") or {}
    edition_path = base / "texts" / str(ref.get("gutenberg_id")) / "edition.json"
    try:
        edition = json.loads(edition_path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        raise CheckError(f"The edition {edition_path} the timing names is not there.") from None
    if edition.get("text_sha256") != ref.get("text_sha256"):
        raise CheckError("The edition in the data directory is not the one the timing was made for "
                         f"(text {edition.get('text_sha256')}, the timing names {ref.get('text_sha256')}).")
    return timing, sha256_bytes(raw), edition, recording


def describe(plan: dict) -> str:
    lines = [f"Checklist {plan['checklist']}: {len(plan['items'])} items, "
             f"{plan['play_ms'] / 1000:.0f} s of audio to play, over {plan['audio_ms'] / 3_600_000:.2f} h "
             f"of audio with book text ({plan['spots_wanted']} spot checks)."]
    report = plan["report"]
    lines.append("Report: " + ("REFUSES: " + " ".join(report["refusals"]) if report["refuses"] else "refuses nothing."))
    by_file: dict = {}
    for item in plan["items"][1:]:
        by_file.setdefault(item["file"], []).append(item)
    for name, items in by_file.items():
        play = sum(b - a for i in items for a, b in i["segments"])
        lines.append(f"{name}: {len(items)} items, {play / 1000:.0f} s")
        for item in items:
            segs = ", ".join(f"{a / 1000:.1f}-{b / 1000:.1f}" for a, b in item["segments"])
            extra = f" [{item['signal']}]" if item.get("signal") else ""
            lines.append(f"  {item['index']:3d} {item['kind']:<12}{extra} {segs} s; sentences "
                         f"{item['sentences']}; {item['why']}")
    return "\n".join(lines)


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.check",
                                     description="List the checklist's items for one timing file.")
    parser.add_argument("librivox_id")
    parser.add_argument("--timing", required=True, help="timing config: recordings/<id>/timing/<config>.json")
    parser.add_argument("--json", action="store_true", help="print the plan as JSON")
    args = parser.parse_args(argv)
    try:
        timing, sha, edition, recording = load_inputs(args.librivox_id, args.timing)
    except CheckError as error:
        print(error, file=sys.stderr)
        return 1
    plan = make_plan(timing, edition, recording, timing_sha256=sha)
    print(json.dumps(plan, indent=1) if args.json else describe(plan))
    return 0


if __name__ == "__main__":
    sys.exit(main())
