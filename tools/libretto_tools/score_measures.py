"""The per-work measures of the Phase 0 score (proposal section 11, "What is measured").

Every function takes parsed JSON in the formats of docs/formats.md and returns a JSON-ready dict.
Labels are the truth (section 6); a ``Placement`` is what a timing file (section 4) or a prepared
edition (section 5) says. Repeated labels (``repeat_of`` set) count only for repeat agreement.
"""
from __future__ import annotations

import math
import statistics
from dataclasses import dataclass, field
from fractions import Fraction

from . import norm

MARKED = "marked"
BOUNDARY_KINDS = ("file_first", "file_last")


@dataclass
class Placement:
    """Where a timing or a pack puts each sentence, and the skips it proposes or carries."""

    files: list[str]
    sentences: dict[str, list[tuple[int, int, int]]]  # file -> [(id, start_ms, end_ms)] in time order
    skips: dict[str, list[tuple[int, int, str]]] = field(default_factory=dict)
    spans: dict[str, tuple[int, int]] = field(default_factory=dict)
    source: str = "timing"

    @classmethod
    def from_timing(cls, timing: dict) -> "Placement":
        files, sentences, skips, spans = [], {}, {}, {}
        for entry in timing.get("files") or []:
            name = entry["name"]
            files.append(name)
            sentences[name] = _rows(entry.get("sentences"))
            skips[name] = [(s["start_ms"], s["end_ms"], s.get("kind")) for s in entry.get("proposed_skips") or []]
            span = entry.get("span")
            if span:
                spans[name] = (span["first_sentence"], span["last_sentence"])
        return cls(files, sentences, skips, spans, "timing")

    @classmethod
    def from_pack(cls, pack: dict) -> "Placement":
        files, sentences, skips, spans = [], {}, {}, {}
        for entry in (pack.get("timing") or {}).get("files") or []:
            name = entry["name"]
            files.append(name)
            sentences[name] = _rows(entry.get("sentences"))
            skips[name] = [(s["start_ms"], s["end_ms"], s.get("kind")) for s in entry.get("skips") or []]
            ids = [row[0] for row in sentences[name]]
            if ids:
                spans[name] = (min(ids), max(ids))
        return cls(files, sentences, skips, spans, "pack")

    def where(self, sentence: int) -> tuple[str, int, int] | None:
        for name in self.files:
            for sid, start, end in self.sentences[name]:
                if sid == sentence:
                    return name, start, end
        return None


def _rows(sentences) -> list[tuple[int, int, int]]:
    rows = [(s["id"], s["start_ms"], s["end_ms"]) for s in sentences or []]
    return sorted(rows, key=lambda row: (row[1], row[2]))


def file_name(value, names: list[str] | None = None):
    """Label ``file`` fields are audio file names; an integer is read as an index into ``names``."""
    if isinstance(value, int) and not isinstance(value, bool) and names and 0 <= value < len(names):
        return names[value]
    return value


def _question(entry: dict):
    """What an answer answers (as the labelling tool counts it): a kind and a file for the file
    boundaries and the middle sentence, a kind and a sentence for the main list and the passage.
    None for a no-highlight stretch, which stands alone."""
    kind = entry.get("kind")
    if kind in ("file_first", "file_last", "file_middle"):
        return (kind, entry.get("file"))
    if kind in ("main", "passage"):
        return (kind, entry.get("sentence"))
    return None


def originals(labels: dict) -> list[dict]:
    """The answers in force, in the order given: the items that are not repeats, and of several
    first-time answers to one question only the last (docs/formats.md section 6)."""
    items = [i for i in labels.get("items") or [] if i.get("repeat_of") is None]
    last = {}
    for index, entry in enumerate(items):
        key = _question(entry)
        if key is not None:
            last[key] = index
    return [entry for index, entry in enumerate(items)
            if _question(entry) is None or last[_question(entry)] == index]


def main_answers(labels: dict) -> list[dict]:
    """The main-list answers in force, in the order of the main list (an answer to a sentence the
    list does not hold comes after, in the order given)."""
    position = {sentence: k for k, sentence in enumerate(labels.get("main_order") or [])}
    answers = [entry for entry in originals(labels) if entry.get("kind") == "main"]
    return sorted(answers, key=lambda entry: position.get(entry.get("sentence"), len(position)))


def nearest_rank(values, share: float = 0.95):
    """The value that ``share`` of ``values`` stay at or under (nearest rank); ``math.inf`` allowed."""
    if not values:
        return None
    ordered = sorted(values)
    return ordered[max(1, math.ceil(share * len(ordered))) - 1]


def _median(values):
    if not values:
        return None
    value = statistics.median(values)
    return int(value) if float(value).is_integer() else value


def main_items(labels: dict, needed: int = 30) -> tuple[list[dict], dict[str, int]]:
    """The first ``needed`` marked main items, and the count of every other status passed over."""
    chosen, passed = [], {}
    for entry in main_answers(labels):
        if entry.get("status") == MARKED:
            if len(chosen) < needed:
                chosen.append(entry)
        else:
            passed[entry.get("status")] = passed.get(entry.get("status"), 0) + 1
    return chosen, passed


# --- main score ----------------------------------------------------------------------------


def main_score(labels: dict, placement: Placement, *, within_ms: int = 1000, needed: int = 30) -> dict:
    """Share of the marked main sentences whose start is within ``within_ms`` of the labelled time.

    A sentence the placement leaves out, or puts in another audio file, is a miss with no error.
    """
    chosen, passed = main_items(labels, needed)
    hits, errors, absolute, misses, unplaced, other = 0, [], [], [], [], []
    for entry in chosen:
        sentence, name = entry["sentence"], file_name(entry.get("file"), placement.files)
        found = placement.where(sentence)
        if found is None:
            unplaced.append(sentence)
            absolute.append(math.inf)
            misses.append({"sentence": sentence, "file": name, "error_ms": None, "reason": "not placed"})
            continue
        if found[0] != name:
            other.append(sentence)
            absolute.append(math.inf)
            misses.append(
                {"sentence": sentence, "file": name, "error_ms": None, "reason": f"placed in {found[0]}"}
            )
            continue
        error = found[1] - entry["time_ms"]
        errors.append(error)
        absolute.append(abs(error))
        if abs(error) <= within_ms:
            hits += 1
        else:
            misses.append(
                {"sentence": sentence, "file": name, "error_ms": error, "reason": "late" if error > 0 else "early"}
            )
    p95 = nearest_rank(absolute)
    return {
        "valid": len(chosen) >= needed,
        "needed": needed,
        "within_ms": within_ms,
        "marked": len(chosen),
        "hits": hits,
        "share": hits / len(chosen) if chosen else None,
        "misses": misses,
        "unplaced": unplaced,
        "other_file": other,
        "median_error_ms": _median(errors),
        "p95_abs_error_ms": None if p95 is None or p95 == math.inf else p95,
        "passed_over": passed,
    }


# --- wrong-highlight stretch ---------------------------------------------------------------


def passage_wrong(labels: dict, placement: Placement) -> dict:
    """Longest run during which the simulated screen disagrees with the labels in the passage.

    The screen shows the latest-starting sentence whose start has passed and whose end has not, or
    nothing. The labels say: the sentence whose labelled start has passed, until the next one, and
    nothing during a ``no_highlight`` stretch. The comparison runs from the first labelled start in
    the passage to the passage's end, since what is being read before that is not labelled.
    """
    passage = labels.get("passage")
    empty = {"measured": False, "longest_wrong_ms": None, "wrong_total_ms": None, "runs": []}
    if not passage:
        return {**empty, "reason": "the labels have no passage"}
    name = file_name(passage.get("file"), placement.files)
    p_start, p_end = passage["start_ms"], passage["end_ms"]
    marks, quiet = [], []
    for entry in originals(labels):
        if file_name(entry.get("file"), placement.files) not in (name, None):
            continue
        if entry.get("kind") == "passage" and entry.get("status") == MARKED:
            if p_start <= entry["time_ms"] < p_end:
                marks.append((entry["time_ms"], entry["sentence"]))
        elif entry.get("kind") == "no_highlight":
            quiet.append((entry["time_ms"], entry["end_ms"]))
    if not marks:
        return {**empty, "reason": "no sentence start is marked in the passage"}
    marks.sort()
    begin, finish = marks[0][0], p_end
    timed = placement.sentences.get(name, [])

    def clip(t):
        return min(max(t, begin), finish)

    points = {begin, finish}
    points.update(clip(t) for t, _ in marks)
    for start, end in quiet:
        points.update((clip(start), clip(end)))
    for _, start, end in timed:
        points.update((clip(start), clip(end)))
    ordered = sorted(points)

    def screen(t):
        best = None
        for sid, start, end in timed:
            if start <= t < end and (best is None or start >= best[1]):
                best = (sid, start)
        return best[0] if best else None

    def expected(t):
        if any(start <= t < end for start, end in quiet):
            return None
        current = None
        for time, sid in marks:
            if time <= t:
                current = sid
        return current

    runs: list[dict] = []
    for t0, t1 in zip(ordered, ordered[1:]):
        shown, wanted = screen(t0), expected(t0)
        if shown == wanted:
            continue
        if runs and runs[-1]["end_ms"] == t0:
            runs[-1]["end_ms"] = t1
        else:
            runs.append({"start_ms": t0, "end_ms": t1, "screen": shown, "expected": wanted})
    lengths = [r["end_ms"] - r["start_ms"] for r in runs]
    return {
        "measured": True,
        "file": name,
        "from_ms": begin,
        "to_ms": finish,
        "longest_wrong_ms": max(lengths, default=0),
        "wrong_total_ms": sum(lengths),
        "runs": runs,
    }


# --- sampled placement ---------------------------------------------------------------------


def sampled_placement(labels: dict, placement: Placement, *, tolerance: int = 1) -> dict:
    """Whether each labelled file boundary and middle sentence falls on the right sentence.

    First and last: the first or last sentence the placement puts in that file, in time order.
    Middle: the latest sentence the placement has started in that file at the labelled time.
    Right when within ``tolerance`` sentences of the label. A "no book text" file is right when the
    placement puts no sentence in it.
    """
    rows, unchecked = [], 0
    for entry in originals(labels):
        kind = entry.get("kind")
        if kind not in ("file_first", "file_last", "file_middle"):
            continue
        name = file_name(entry.get("file"), placement.files)
        placed = placement.sentences.get(name, [])
        status = entry.get("status")
        if status == "no_book_text":
            found = placed[0][0] if placed else None
            rows.append({"kind": kind, "file": name, "sentence": None, "found": found, "right": not placed})
            continue
        if status != MARKED:
            unchecked += 1
            continue
        if kind == "file_first":
            found = placed[0][0] if placed else None
        elif kind == "file_last":
            found = placed[-1][0] if placed else None
        else:
            started = [row for row in placed if row[1] <= entry["time_ms"]]
            found = max(started, key=lambda row: row[1])[0] if started else None
        right = found is not None and abs(found - entry["sentence"]) <= tolerance
        rows.append({"kind": kind, "file": name, "sentence": entry["sentence"], "found": found, "right": right})
    right = sum(1 for r in rows if r["right"])
    return {
        "checked": len(rows),
        "right": right,
        "all_right": right == len(rows),
        "unchecked": unchecked,
        "items": rows,
    }


# --- skips ---------------------------------------------------------------------------------


def labelled_extents(labels: dict, names: list[str]) -> list[tuple[str, int, int | None, int]]:
    """(file, start_ms, end_ms or None, sentence) of every marked sentence in the labels.

    A passage sentence runs until the next labelled start, ``no_highlight`` stretch or the passage
    end. Any other label is a point (its ``end_ms`` when given). Only the answers in force count.
    """
    in_force = originals(labels)
    items = [i for i in in_force if i.get("status") == MARKED and i.get("kind") != "no_highlight"]
    passage = labels.get("passage") or {}
    passage_file = file_name(passage.get("file"), names)
    stops = sorted(
        [i["time_ms"] for i in items if i.get("kind") == "passage"]
        + [i["time_ms"] for i in in_force if i.get("kind") == "no_highlight"]
        + ([passage["end_ms"]] if passage else [])
    )
    result = []
    for entry in items:
        name, start = file_name(entry.get("file"), names), entry.get("time_ms")
        if start is None:
            continue
        end = entry.get("end_ms")
        if entry.get("kind") == "passage" and name == passage_file:
            end = next((t for t in stops if t > start), None)
        result.append((name, start, end if end is not None and end > start else None, entry["sentence"]))
    return result


def skip_overlaps(labels: dict, placement: Placement) -> dict:
    """Every skip (pack) or proposed skip (timing) that overlaps a labelled sentence."""
    extents = labelled_extents(labels, placement.files)
    overlapping, seen, checked = [], set(), 0
    for name in placement.files:
        for start, end, kind in sorted(placement.skips.get(name, [])):
            checked += 1
            for e_file, e_start, e_end, sentence in extents:
                if e_file != name:
                    continue
                hit = (start <= e_start < end) if e_end is None else (start < e_end and e_start < end)
                key = (name, start, end, sentence)
                if hit and key not in seen:
                    seen.add(key)
                    overlapping.append(
                        {"file": name, "start_ms": start, "end_ms": end, "kind": kind, "sentence": sentence, "label_ms": e_start}
                    )
    return {"checked": checked, "overlapping": overlapping}


# --- coarse placement ----------------------------------------------------------------------


def boundaries_from_labels(labels: dict) -> dict[str, dict[str, tuple[int, int]]]:
    """file -> {"file_first": (sentence, time_ms), "file_last": ...} from marked boundary labels."""
    result: dict[str, dict[str, tuple[int, int]]] = {}
    for entry in originals(labels):
        if entry.get("kind") in BOUNDARY_KINDS and entry.get("status") == MARKED:
            result.setdefault(entry.get("file"), {})[entry["kind"]] = (entry["sentence"], entry["time_ms"])
    return result


def spans_from_labels(labels: dict) -> dict[str, tuple[int, int]]:
    """file -> (first sentence, last sentence) where both boundaries are labelled."""
    return {
        name: (b["file_first"][0], b["file_last"][0])
        for name, b in boundaries_from_labels(labels).items()
        if "file_first" in b and "file_last" in b
    }


def coarse_placement(edition: dict, labels: dict, *, needed: int = 30) -> dict:
    """The AI companion's coarse map, from labelled file boundaries alone.

    Inside a file, the place is spread by word count between the labelled first and last sentence.
    ``error_ms`` is estimated minus true start time (early is negative); ``error_words`` is the
    estimated place at the true time minus the sentence's first word (positive: the estimate is
    ahead of the listener, which risks giving away what comes next).
    """
    first_word = [s["first_word"] for s in edition["sentences"]]
    bounds = boundaries_from_labels(labels)
    chosen, _ = main_items(labels, needed)
    rows, skipped = [], []
    for entry in chosen:
        name, sentence, true_ms = entry.get("file"), entry["sentence"], entry["time_ms"]
        b = bounds.get(name, {})
        if "file_first" not in b or "file_last" not in b:
            skipped.append({"sentence": sentence, "file": name, "reason": "file boundaries not labelled"})
            continue
        (s_a, t_a), (s_b, t_b) = b["file_first"], b["file_last"]
        w_a, w_b, w_s = first_word[s_a], first_word[s_b], first_word[sentence]
        if w_b == w_a or t_b == t_a:
            skipped.append({"sentence": sentence, "file": name, "reason": "boundaries give no span"})
            continue
        estimated_ms = round(t_a + (w_s - w_a) * (t_b - t_a) / (w_b - w_a))
        estimated_word = w_a + (true_ms - t_a) * (w_b - w_a) / (t_b - t_a)
        rows.append(
            {
                "sentence": sentence,
                "file": name,
                "true_ms": true_ms,
                "estimated_ms": estimated_ms,
                "error_ms": estimated_ms - true_ms,
                "error_words": round(estimated_word - w_s, 1),
            }
        )
    ms = [r["error_ms"] for r in rows]
    words = [r["error_words"] for r in rows]
    return {
        "estimated": len(rows),
        "not_estimated": len(skipped),
        "skipped": skipped,
        "median_error_ms": _median(ms),
        "median_error_words": _median(words),
        "p95_abs_error_ms": nearest_rank([abs(v) for v in ms]),
        "p95_abs_error_words": nearest_rank([abs(v) for v in words]),
        "max_ahead_ms": max((-v for v in ms), default=None),
        "max_ahead_words": max(words, default=None),
        "items": rows,
    }


# --- transcript difference -----------------------------------------------------------------


def word_error_rate(reference: list[str], hypothesis: list[str]) -> int:
    """The number of substitutions, deletions and insertions turning ``reference`` into ``hypothesis``."""
    start = 0
    while start < len(reference) and start < len(hypothesis) and reference[start] == hypothesis[start]:
        start += 1
    ref_end, hyp_end = len(reference), len(hypothesis)
    while ref_end > start and hyp_end > start and reference[ref_end - 1] == hypothesis[hyp_end - 1]:
        ref_end -= 1
        hyp_end -= 1
    ref, hyp = reference[start:ref_end], hypothesis[start:hyp_end]
    if not ref or not hyp:
        return len(ref) + len(hyp)
    previous = list(range(len(hyp) + 1))
    for i, word in enumerate(ref, 1):
        current = [i] + [0] * len(hyp)
        for j, other in enumerate(hyp, 1):
            current[j] = min(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + (word != other))
        previous = current
    return previous[-1]


def transcript_difference(edition: dict, recognitions: dict[str, dict], spans: dict[str, tuple[int, int]]) -> dict:
    """Word error rate of each file's recognised words against the book words of its span (rule N1)."""
    by_sentence: dict[int, list[str]] = {}
    for word in edition["words"]:
        by_sentence.setdefault(word["sentence"], []).append(word["norm"])
    rows, missing = [], []
    for name, recognition in recognitions.items():
        if name not in spans:
            missing.append(name)
            continue
        first, last = spans[name]
        reference = [w for s in range(first, last + 1) for w in by_sentence.get(s, [])]
        hypothesis = norm.words(" ".join(seg.get("text", "") for seg in recognition.get("segments") or []))
        edits = word_error_rate(reference, hypothesis)
        rows.append(
            {
                "file": name,
                "span": [first, last],
                "book_words": len(reference),
                "recognised_words": len(hypothesis),
                "edits": edits,
                "wer": edits / len(reference) if reference else None,
            }
        )
    total = sum(r["book_words"] for r in rows)
    return {
        "files": rows,
        "no_span": missing,
        "wer": sum(r["edits"] for r in rows) / total if total else None,
    }


# --- repeat agreement ----------------------------------------------------------------------


def _agrees(first: dict, second: dict, within_ms: int) -> tuple[bool, str]:
    if first.get("status") != second.get("status"):
        return False, f"status {first.get('status')} then {second.get('status')}"
    if first.get("kind") == "no_highlight":
        ok = all(
            first.get(k) is not None and second.get(k) is not None and abs(first[k] - second[k]) <= within_ms
            for k in ("time_ms", "end_ms")
        )
        return ok, "" if ok else "no_highlight stretch moved"
    if first.get("sentence") != second.get("sentence"):
        return False, f"sentence {first.get('sentence')} then {second.get('sentence')}"
    if first.get("kind") in BOUNDARY_KINDS or first.get("status") != MARKED:
        return True, ""
    gap = abs(first["time_ms"] - second["time_ms"])
    return gap <= within_ms, "" if gap <= within_ms else f"times {gap} ms apart"


def repeat_agreement(labels: dict, *, within_ms: int = 300, needed: float = 0.90) -> dict:
    """Agreement of the repeated labels with the first answers, as proposal section 11 defines it."""
    items = labels.get("items") or []
    repeats, agree, disagreements = 0, 0, []
    for index, entry in enumerate(items):
        target = entry.get("repeat_of")
        if target is None:
            continue
        repeats += 1
        if not isinstance(target, int) or not 0 <= target < len(items) or target == index:
            disagreements.append({"item": index, "repeat_of": target, "why": "repeats no earlier item"})
            continue
        ok, why = _agrees(items[target], entry, within_ms)
        if ok:
            agree += 1
        else:
            disagreements.append({"item": index, "repeat_of": target, "why": why})
    return {
        "repeats": repeats,
        "agree": agree,
        "share": agree / repeats if repeats else None,
        "needed": needed,
        "ok": bool(repeats) and Fraction(agree, repeats) >= Fraction(str(needed)),
        "disagreements": disagreements,
    }
