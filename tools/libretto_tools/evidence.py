"""What can be said about timing files before anyone has listened: evidence without labels.

    python -m libretto_tools.evidence summary <librivox_id> --timing <path or name> ... [--json OUT]
    python -m libretto_tools.evidence checked <librivox_id> --timing <path or name> [--json OUT]

``--timing`` takes timing files (docs/formats.md section 4) of one recording: a path, or a name
under ``recordings/<id>/timing/`` (``base-whole-tokens-C``, ``tuning/tiny-phone-A``). Every
timing given is also a *witness*: the words its recognition file heard, where its own timing
places book text, show where book text was read.

``summary`` gives, for each timing:

- whether the recording was accepted, and the reasons when not; the sentences placed;
- the *speech-onset measure*: the share of sentence starts within ``ONSET_TOLERANCE_MS`` of a
  speech onset in the audio (a start of sound after a pause of at least ``ONSET_PAUSE_MS``), next
  to the share of evenly spaced times over the same audio (chance). Sentences mostly begin after a
  pause, so a method that places starts well puts many at onsets; it says nothing about which
  sentence starts there;
- the *longest unplaced reading*, per file: the longest stretch with no sentence placed in which a
  witness heard book text (a word timed by tokens or in a phrase of at most ``MAX_SPREAD_MS``,
  inside a sentence the witness's own timing places), in voiced audio (the time from the first to the last such moment, gaps
  included, within one stretch between placed sentences);
- agreement with every other timing given: over the sentences both place in the same file, the
  median difference of their starts and the share within 1 s and within 0.2 s; and the sentences
  only one of them places.

``checked`` (``--heard <config>`` adds a recognition without a timing as a witness) lists every sentence method C took out as not read, or kept only in part
(``forced.checked`` in the timing file), with the evidence for and against its having been read:
the aligner's numbers, what each witness heard around it, and how much of the audio left there
is voiced. ``read_unhighlighted_ms`` estimates the read book text that would have no highlight
there, for a sentence taken out: the voiced audio, between the neighbouring sentences, of the
words of that sentence any witness heard there.

Audio is decoded with the tools' own decoder; numpy is used when installed (the ``align`` group).
"""
from __future__ import annotations

import argparse
import json
import math
import statistics
import sys
from dataclasses import dataclass
from pathlib import Path

from . import audio, paths
from .heard import has_tokens, heard_words
from .text16 import slice16

FRAME_MS = 10
VOICED_DB = 12.0           # a frame is voiced this far above the file's quiet level ...
QUIET_PERCENTILE = 10      # ... the level that this share of its frames stays under
ONSET_PAUSE_MS = 150       # an onset follows at least this much unvoiced audio ...
ONSET_VOICE_MS = 50        # ... and starts at least this much voiced audio
ONSET_TOLERANCE_MS = 200
WITNESS_MARGIN_MS = 1000   # what a witness heard this close to a checked stretch is shown
MAX_SPREAD_MS = 10_000     # a word spread over a longer phrase does not say where it was heard
MAX_WORD_MS = 3_000        # nor does a word said for longer than this


class EvidenceError(Exception):
    pass


# --- audio energy -----------------------------------------------------------------------------


def frame_db(pcm: bytes, frame_ms: int = FRAME_MS) -> list[float]:
    """The level of each frame of 16 kHz 16-bit PCM, in dB of its RMS."""
    n = 16 * frame_ms
    try:
        import numpy as np
    except ImportError:
        import array

        samples = array.array("h")
        samples.frombytes(pcm[: len(pcm) // 2 * 2])
        if sys.byteorder == "big":
            samples.byteswap()
        out = []
        for f in range(len(samples) // n):
            chunk = samples[f * n : (f + 1) * n]
            out.append(10 * math.log10(sum(x * x for x in chunk) / n + 1e-9))
        return out
    x = np.frombuffer(pcm[: len(pcm) // 2 * 2], dtype="<i2").astype(np.float64)
    frames = len(x) // n
    power = (x[: frames * n].reshape(frames, n) ** 2).mean(axis=1)
    return (10 * np.log10(power + 1e-9)).tolist()


def voiced_frames(db: list[float], above_db: float = VOICED_DB, percentile: int = QUIET_PERCENTILE) -> list[bool]:
    if not db:
        return []
    quiet = sorted(db)[min(len(db) - 1, len(db) * percentile // 100)]
    return [v > quiet + above_db for v in db]


def onsets(voiced: list[bool], frame_ms: int = FRAME_MS, pause_ms: int = ONSET_PAUSE_MS,
           voice_ms: int = ONSET_VOICE_MS) -> list[int]:
    """Times (ms) where sound starts after a pause."""
    pause, voice = pause_ms // frame_ms, voice_ms // frame_ms
    out, quiet = [], pause  # the start of the file counts as following a pause
    f = 0
    while f < len(voiced):
        if voiced[f]:
            g = f
            while g < len(voiced) and voiced[g]:
                g += 1
            if quiet >= pause and g - f >= voice:
                out.append(f * frame_ms)
            quiet = 0
            f = g
        else:
            quiet += 1
            f += 1
    return out


def near_share(times: list[int], marks: list[int], tolerance_ms: int = ONSET_TOLERANCE_MS) -> float | None:
    """The share of ``times`` within ``tolerance_ms`` of one of the sorted ``marks``."""
    if not times:
        return None
    from bisect import bisect_left

    hits = 0
    for t in times:
        q = bisect_left(marks, t - tolerance_ms)
        hits += q < len(marks) and marks[q] <= t + tolerance_ms
    return hits / len(times)


def chance_times(start_ms: int, end_ms: int, step_ms: int = 100) -> list[int]:
    return list(range(start_ms, end_ms, step_ms))


# --- intervals --------------------------------------------------------------------------------


def merge(intervals, join_ms: int = 0) -> list[tuple[int, int]]:
    out: list[list[int]] = []
    for a, b in sorted(intervals):
        if out and a <= out[-1][1] + join_ms:
            out[-1][1] = max(out[-1][1], b)
        else:
            out.append([a, b])
    return [(a, b) for a, b in out]


def longest_unplaced(reading: list[tuple[int, int]], placed: list[tuple[int, int]], voiced: list[bool] | None,
                     duration_ms: int, frame_ms: int = FRAME_MS) -> tuple[int, int] | None:
    """The longest stretch (start, end) of audio with no sentence placed in which ``reading``
    (book text heard by a witness) falls on voiced audio: from the first to the last such
    moment between two placed sentences. None when there is none."""
    n = max(1, -(-duration_ms // frame_ms))
    covered = bytearray(n)
    for a, b in placed:
        for f in range(max(0, a // frame_ms), min(n, -(-b // frame_ms))):
            covered[f] = 1
    heard = bytearray(n)
    for a, b in reading:
        for f in range(max(0, a // frame_ms), min(n, -(-b // frame_ms))):
            if not covered[f] and (voiced is None or (f < len(voiced) and voiced[f])):
                heard[f] = 1
    best = None
    f = 0
    while f < n:
        if covered[f]:
            f += 1
            continue
        g = f
        first = last = None
        while g < n and not covered[g]:
            if heard[g]:
                first = g if first is None else first
                last = g
            g += 1
        if first is not None:
            span = (first * frame_ms, (last + 1) * frame_ms)
            if best is None or span[1] - span[0] > best[1] - best[0]:
                best = span
        f = g
    return best


def start_agreement(a: dict, b: dict) -> dict:
    """How two timings of the same recording agree on sentence starts, file by file."""
    diffs, only_a, only_b = [], 0, 0
    files_b = {f["name"]: f for f in b["files"]}
    for fa in a["files"]:
        fb = files_b.get(fa["name"], {"sentences": []})
        sa = {s["id"]: s["start_ms"] for s in fa["sentences"]}
        sb = {s["id"]: s["start_ms"] for s in fb["sentences"]}
        diffs += [abs(sa[i] - sb[i]) for i in sa.keys() & sb.keys()]
        only_a += len(sa.keys() - sb.keys())
        only_b += len(sb.keys() - sa.keys())
    n = len(diffs)
    return {
        "common": n,
        "median_ms": statistics.median(diffs) if diffs else None,
        "within_1s": round(sum(d <= 1000 for d in diffs) / n, 4) if n else None,
        "within_200ms": round(sum(d <= 200 for d in diffs) / n, 4) if n else None,
        "same": round(sum(d <= 20 for d in diffs) / n, 4) if n else None,
        "only_first": only_a,
        "only_second": only_b,
    }


def precise_words(segments: list[dict], max_spread_ms: int = MAX_SPREAD_MS):
    """The recognised words whose time says where they were heard: timed by tokens, or spread
    over a phrase no longer than ``max_spread_ms`` (a whole-file model can return one phrase of
    30 seconds that covers a notice it did not write down), and never a word said for longer than
    ``MAX_WORD_MS`` (Base writes "CHAPTER VI." for 25 s of announcement and notice, its tokens
    stretched over all of it)."""
    method = "B" if has_tokens(segments) else "A"
    return [w for w in heard_words(segments, method)
            if (w.from_tokens or segments[w.segment]["end_ms"] - segments[w.segment]["start_ms"] <= max_spread_ms)
            and w.end_ms - w.start_ms <= MAX_WORD_MS]


# --- the inputs -------------------------------------------------------------------------------


@dataclass
class Timing:
    name: str
    path: Path
    data: dict

    @property
    def recognition(self) -> str:
        return self.data["config"]["recognition"]

    @property
    def method(self) -> str:
        return self.data["method"]


def load_timing(librivox_id, spec: str) -> Timing:
    path = Path(spec)
    if not path.exists():
        path = paths.recording_dir(librivox_id) / "timing" / f"{spec}.json"
    if not path.exists():
        raise EvidenceError(f"no timing file {spec}")
    data = json.loads(path.read_text(encoding="utf-8"))
    name = spec if not spec.endswith(".json") else path.stem
    return Timing(name, path, data)


class Recording:
    """The recording's files, their recognitions, and their decoded audio, read when needed."""

    def __init__(self, librivox_id, decode=audio.decode):
        self.librivox_id = str(librivox_id)
        self.dir = paths.recording_dir(librivox_id)
        self.record = json.loads((self.dir / "recording.json").read_text(encoding="utf-8"))
        self.decode = decode
        self._db: dict[str, list[float]] = {}
        self._words: dict[tuple[str, str], list] = {}
        self._precise: dict[tuple[str, str], list] = {}

    def duration(self, name: str) -> int:
        entry = next(f for f in self.record["files"] if f["name"] == name)
        return int(entry.get("duration_ms") or 0)

    def db(self, name: str) -> list[float]:
        if name not in self._db:
            self._db[name] = frame_db(self.decode(self.dir / "audio" / name).pcm)
        return self._db[name]

    def words(self, name: str, config: str):
        """The words a recognition config heard in a file, timed by tokens when it has them."""
        key = (name, config)
        if key not in self._words:
            path = self.dir / "recognition" / f"{Path(name).stem}.{config}.json"
            if not path.exists():
                self._words[key] = None
            else:
                segments = json.loads(path.read_text(encoding="utf-8")).get("segments") or []
                self._words[key] = heard_words(segments, "B" if has_tokens(segments) else "A")
                self._precise[key] = precise_words(segments)
        return self._words[key]

    def precise(self, name: str, config: str):
        """``words``, leaving out those spread over a long phrase (``precise_words``)."""
        return self._precise.get((name, config)) if self.words(name, config) is not None else None


def notice_spans(rec: Recording, name: str, config: str) -> list[tuple[int, int]]:
    """(start, end) ms of the LibriVox notices and closings found in the words a recognition heard."""
    from .notices import find_closings, find_notices

    every = rec.words(name, config) or []
    norms = [w.norm for w in every]
    return [(every[f.first].start_ms, every[f.last].end_ms) for f in find_notices(norms) + find_closings(norms)]


def book_reading(rec: Recording, witness: Timing, name: str) -> list[tuple[int, int]]:
    """Where in a file the witness heard book text: its recognised words (``precise_words``) whose
    middle lies in a sentence its own timing places there."""
    entry = next((f for f in witness.data["files"] if f["name"] == name), None)
    words = rec.precise(name, witness.recognition)
    if entry is None or not words:
        return []
    spans = sorted((s["start_ms"], s["end_ms"]) for s in entry["sentences"])
    from bisect import bisect_right

    # a witness's sentence can stretch over a LibriVox notice ("Chapter 20" up to the chapter's
    # first words): the notice and closings its words hold are not book reading
    notices = notice_spans(rec, name, witness.recognition)
    starts = [a for a, _ in spans]
    out = []
    for w in words:
        mid = (w.start_ms + w.end_ms) // 2
        if any(a <= mid < b for a, b in notices):
            continue
        q = bisect_right(starts, mid) - 1
        if q >= 0 and spans[q][0] <= mid < spans[q][1]:
            out.append((w.start_ms, max(w.start_ms + 1, w.end_ms)))
    return out


# --- summary ----------------------------------------------------------------------------------


def summarise(rec: Recording, timings: list[Timing], use_audio: bool = True) -> list[dict]:
    out = []
    voiced_cache: dict[str, list[bool]] = {}

    def voiced(name):
        if name not in voiced_cache:
            voiced_cache[name] = voiced_frames(rec.db(name))
        return voiced_cache[name]

    for t in timings:
        d = t.data
        row = {
            "timing": t.name, "recognition": t.recognition, "method": t.method,
            "first_pass": (d["config"].get("aligner") or {}).get("first_pass"),
            "accepted": d["accepted"], "reasons": d["reasons"],
            "placed": sum(len(f["sentences"]) for f in d["files"]),
            "states": {f["name"]: f["state"] for f in d["files"]},
            "files": [],
        }
        starts_all, chance_all, onset_hits = [], 0, []
        for f in d["files"]:
            name = f["name"]
            duration = rec.duration(name)
            v = voiced(name) if use_audio else None
            placed = [(s["start_ms"], s["end_ms"]) for s in f["sentences"]]
            reading = merge([iv for w in timings for iv in book_reading(rec, w, name)], 0)
            # a notice ends a stretch: what is heard on its two sides is not one reading
            notices = [iv for w in timings for iv in notice_spans(rec, name, w.recognition)]
            stretch = longest_unplaced(reading, placed + notices, v, duration)
            entry = {"name": name, "state": f["state"], "placed": len(placed),
                     "longest_unplaced_ms": (stretch[1] - stretch[0]) if stretch else 0,
                     "longest_unplaced_at": list(stretch) if stretch else None}
            if use_audio:
                marks = onsets(v)
                starts = [s["start_ms"] for s in f["sentences"]]
                entry["onset_share"] = near_share(starts, marks)
                if placed:
                    lo, hi = min(a for a, _ in placed), max(b for _, b in placed)
                    chance = near_share(chance_times(lo, hi), marks)
                    entry["chance_share"] = chance
                    chance_all += (chance or 0) * len(starts)
                onset_hits += [near_share([s], marks) for s in starts]
                starts_all += starts
            row["files"].append(entry)
        row["longest_unplaced_ms"] = max((e["longest_unplaced_ms"] for e in row["files"]), default=0)
        if use_audio and starts_all:
            row["onset_share"] = round(sum(onset_hits) / len(onset_hits), 4)
            row["chance_share"] = round(chance_all / len(starts_all), 4)
        row["agreement"] = {u.name: start_agreement(d, u.data) for u in timings if u is not t}
        out.append(row)
    return out


def summary_table(rows: list[dict]) -> str:
    lines = [f"{'timing':34} {'acc':>3} {'placed':>6} {'onset':>6} {'chance':>6} {'unplaced s':>10}  reasons"]
    for r in rows:
        onset = f"{r['onset_share'] * 100:5.1f}%" if r.get("onset_share") is not None else "    -"
        chance = f"{r['chance_share'] * 100:5.1f}%" if r.get("chance_share") is not None else "    -"
        reasons = "; ".join(x[:90] for x in r["reasons"]) or "-"
        lines.append(f"{r['timing']:34} {'yes' if r['accepted'] else 'no':>3} {r['placed']:6d} {onset:>6} {chance:>6} "
                     f"{r['longest_unplaced_ms'] / 1000:10.1f}  {reasons}")
    lines.append("")
    lines.append("agreement of sentence starts (median ms / within 1 s / within 0.2 s / same within 20 ms / common)")
    seen = set()
    for r in rows:
        for other, a in r["agreement"].items():
            key = tuple(sorted((r["timing"], other)))
            if key in seen or not a["common"]:
                continue
            seen.add(key)
            lines.append(f"  {r['timing']:30} ~ {other:30} {a['median_ms']:7.0f} {a['within_1s'] * 100:6.1f}% "
                         f"{a['within_200ms'] * 100:6.1f}% {a['same'] * 100:6.1f}% {a['common']:6d}"
                         f"  only one: {a['only_first']}/{a['only_second']}")
    return "\n".join(lines)


# --- what method C took out -------------------------------------------------------------------


def checked(rec: Recording, timing: Timing, witnesses: list, edition: dict, use_audio: bool = True) -> list[dict]:
    """``witnesses`` are timings or recognition configs: what their recognition heard is shown."""
    out = []
    text = edition["text"]
    for f in timing.data["files"]:
        notes = (f.get("forced") or {}).get("checked") or []
        if not notes:
            continue
        name = f["name"]
        placed = sorted(f["sentences"], key=lambda s: s["start_ms"])
        for note in notes:
            sid = note["sentence"]
            s = edition["sentences"][sid]
            before = max((p for p in placed if p["id"] < sid), key=lambda p: p["id"], default=None)
            after = min((p for p in placed if p["id"] > sid), key=lambda p: p["id"], default=None)
            here = next((p for p in placed if p["id"] == sid), None)
            a = before["end_ms"] if before else 0
            b = (here or after or {"start_ms": rec.duration(name)})["start_ms"]
            if here and note["kind"] == "partly_read":
                b = here["start_ms"]  # the words left out would be before the words read ...
                if note["read_words"][0] == s["first_word"]:
                    a, b = here["end_ms"], after["start_ms"] if after else rec.duration(name)  # ... or after
            if note["kind"] == "dropped" and note.get("gap_ms"):
                a, b = note["gap_ms"]  # the aligner's own: from its neighbours' words, not their sentences
            words = {w["norm"] for w in edition["words"][s["first_word"] : s["last_word"] + 1]}
            heard, matched, spans = {}, False, []
            for w in witnesses:
                config = w if isinstance(w, str) else w.recognition
                got = rec.words(name, config)
                if got is None or config in heard:
                    continue
                near = [h for h in got if h.end_ms > a - WITNESS_MARGIN_MS and h.start_ms < b + WITNESS_MARGIN_MS]
                heard[config] = " ".join(h.norm for h in near)
                own = [(max(a, h.start_ms), min(b, h.end_ms)) for h in near
                       if h.norm in words and h.end_ms > a and h.start_ms < b and h.end_ms - h.start_ms <= MAX_WORD_MS]
                matched |= bool(own)
                spans += own
            entry = {**note, "file": name, "text": slice16(text, s["start"], s["end"]),
                     "between_ms": [a, b], "witnesses": heard, "witness_heard_its_words": matched}
            if use_audio:
                v = voiced_frames(rec.db(name))
                frames = v[a // FRAME_MS : b // FRAME_MS]
                entry["voiced_ms"] = sum(frames) * FRAME_MS
                entry["voiced_share"] = round(sum(frames) / len(frames), 3) if frames else 0.0
                read = sum(sum(v[f] for f in range(x // FRAME_MS, min(len(v), y // FRAME_MS)))
                           for x, y in merge(spans)) * FRAME_MS
                entry["read_unhighlighted_ms"] = read if note["kind"] == "dropped" else 0
            out.append(entry)
    return out


def checked_table(rows: list[dict]) -> str:
    lines = []
    for r in rows:
        lines.append(f"{r.get('timing', '')} {r['kind']:11} {r['file']} sentence {r['sentence']}: {r['text'][:100]!r}")
        lines.append(f"    aligner: conf {r['conf']} gain {r['gain']} needed {r['needed']} tokens {r['tokens']}"
                     + (f"; read words {r['read_words']} conf {r['read_conf']} gain over none {r['read_gain']}"
                        if r["kind"] == "partly_read" else f"; found alone with conf {r['apart_conf']} in {r['apart_ms']}"
                        if r["kind"] == "read_apart" else f"; model heard in the gap: {r.get('heard')!r}"))
        a, b = r["between_ms"]
        lines.append(f"    between neighbours {a / 1000:.2f}-{b / 1000:.2f} s"
                     + (f", voiced {r['voiced_ms'] / 1000:.2f} s ({r['voiced_share'] * 100:.0f}%)" if "voiced_ms" in r else "")
                     + f"; a witness heard its words there: {r['witness_heard_its_words']}"
                     + (f"; read with no highlight: {r['read_unhighlighted_ms'] / 1000:.2f} s" if "voiced_ms" in r else ""))
        for config, words in r["witnesses"].items():
            lines.append(f"      {config:26} {words[:160]}")
    return "\n".join(lines)


# --- command line -----------------------------------------------------------------------------


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.evidence", description=__doc__.split("\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    for command in ("summary", "checked"):
        p = sub.add_parser(command)
        p.add_argument("librivox_id")
        p.add_argument("--timing", action="append", required=True, help="a timing file or name; repeatable")
        p.add_argument("--witness", action="append", default=[], help="checked: more timings to use as witnesses")
        p.add_argument("--heard", action="append", default=[], metavar="CONFIG",
                       help="checked: a recognition config whose words to show, without a timing")
        p.add_argument("--no-audio", action="store_true", help="leave out the measures that need the audio")
        p.add_argument("--json", type=Path, help="also write the rows as JSON")
    args = parser.parse_args(argv)
    try:
        rec = Recording(args.librivox_id)
        timings = [load_timing(args.librivox_id, t) for t in args.timing]
        if args.command == "summary":
            rows = summarise(rec, timings, not args.no_audio)
            print(summary_table(rows))
        else:
            witnesses = timings + [load_timing(args.librivox_id, t) for t in args.witness] + args.heard
            rows = []
            for t in timings:
                gid = t.data["edition"]["gutenberg_id"]
                edition = json.loads((paths.text_dir(gid) / "edition.json").read_text(encoding="utf-8"))
                made = t.data["edition"]
                if (edition.get("text_sha256"), edition.get("importer")) != (made["text_sha256"], made.get("importer")):
                    # the same text cut into other sentences by another importer has other identifiers
                    raise EvidenceError(f"{t.name} was made from another edition of Gutenberg {gid} "
                                        f"(importer {made.get('importer')}, the edition is {edition.get('importer')})")
                for row in checked(rec, t, witnesses, edition, not args.no_audio):
                    rows.append({"timing": t.name, **row})
            print(checked_table(rows))
    except (EvidenceError, OSError, audio.AudioError) as error:
        print(f"evidence: {error}", file=sys.stderr)
        return 2
    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(rows, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
