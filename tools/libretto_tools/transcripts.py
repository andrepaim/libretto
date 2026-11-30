"""How good a transcript made from the audio is, and what it costs (proposal section 7, "If the real
text does not work: transcripts").

    python -m libretto_tools.transcripts <librivox_id> --timing <config> --recognition <config> [<config> ...]
        [--passage FIRST-LAST ...] [--names N] [--json OUT]

For each recognition configuration, over every audio file the timing file pairs with book text:

- the word error rate of the recognised words against the book words of the file's span, both by
  rule N1. Recognised words inside the stretches the timing file calls a LibriVox notice or a
  closing are left out (a word is left out when its middle lies in one; words are timed by spreading
  each segment evenly, as method A does);
- the errors a reader notices: the distinct spellings of each main name, numbers, dropped and
  invented stretches, and repeats (an inserted run of words that copies the words beside it; in
  phone mode, whether it lies within 3 seconds of a window join);
- the computer time per hour of audio (wall clock, and processor time when recorded), and the GPU
  memory when recorded;
- the length of the phrases (segments) the recogniser returns, in seconds and words;
- for two passages (by default one of narration and one of dialogue, about 150 words each), the
  book text beside each transcript.

The alignment is a minimal word edit script: long exact matches (difflib) are fixed as anchors and
the gaps between them are aligned exactly. Its edit count is the word error rate's numerator; the
test suite checks it against score_measures.word_error_rate.

Main names are found in the edition: words written with a capital inside a sentence (not as its
first word, not in a heading), never written in lower case in the span, at least N times.
"""
from __future__ import annotations

import argparse
import difflib
import json
import re
import statistics
import sys
from collections import Counter
from dataclasses import dataclass
from pathlib import Path

from . import norm, paths, text16
from .score_measures import nearest_rank

ANCHOR_WORDS = 4
QUOTES = "\"“”‘’«»"
NUMBER_WORDS = frozenset(
    "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen "
    "sixteen seventeen eighteen nineteen twenty thirty forty fifty sixty seventy eighty ninety "
    "hundred thousand million first second third fourth fifth sixth seventh eighth ninth tenth "
    "eleventh twelfth thirteenth fourteenth fifteenth sixteenth seventeenth eighteenth nineteenth "
    "twentieth thirtieth hundredth thousandth".split()
)


class TranscriptError(Exception):
    pass


# --- recognised words ---------------------------------------------------------------------------

@dataclass(slots=True)
class Heard:
    norm: str
    start_ms: int
    end_ms: int
    segment: int
    display: str  # the recognised text shown for this word ("" for a second word of one chunk)


_CHUNK = re.compile(r"\S+")


def recognised_words(segments: list[dict]) -> list[Heard]:
    """The words of the segments by rule N1, each timed by spreading its segment evenly, and each
    carrying the whitespace-separated chunk of recognised text it starts (punctuation kept)."""
    out: list[Heard] = []
    for index, segment in enumerate(segments):
        text = segment.get("text") or ""
        found: list[tuple[str, str]] = []
        for chunk in _CHUNK.finditer(text):
            chunk_words = norm.words(chunk.group())
            if not chunk_words:
                if found:  # a lone dash or ellipsis: shown with the word before it
                    w, d = found[-1]
                    found[-1] = (w, (d + " " + chunk.group()).strip())
                continue
            for k, w in enumerate(chunk_words):
                found.append((w, chunk.group() if k == 0 else ""))
        start = int(segment["start_ms"])
        end = max(start, int(segment["end_ms"]))
        count = len(found)
        for q, (w, d) in enumerate(found):
            out.append(Heard(w, round(start + (end - start) * q / count),
                             round(start + (end - start) * (q + 1) / count), index, d))
    return out


def excluded_ranges(entry: dict) -> list[tuple[int, int, str]]:
    """The notices and closings a timing file's entry found in its audio file."""
    return [(int(a["start_ms"]), int(a["end_ms"]), a["kind"]) for a in entry.get("audio_without_text") or []
            if a.get("kind") in ("notice", "closing")]


def _inside(t: float, ranges) -> bool:
    return any(r[0] <= t < r[1] for r in ranges)


def drop_ranges(words: list[Heard], ranges) -> list[Heard]:
    return [w for w in words if not _inside((w.start_ms + w.end_ms) / 2, ranges)]


# --- alignment ----------------------------------------------------------------------------------

def _exact(ref: list[str], hyp: list[str], r0: int, h0: int) -> list[tuple]:
    """Levenshtein alignment; on ties the backtrace prefers a match, then an insertion, then a
    substitution, then a deletion (so insertions sit after the word they follow)."""
    n, m = len(ref), len(hyp)
    if n == 0:
        return [("ins", None, h0 + j) for j in range(m)]
    if m == 0:
        return [("del", r0 + i, None) for i in range(n)]
    d = [list(range(m + 1))]
    for i in range(1, n + 1):
        row = [i] + [0] * m
        prev = d[-1]
        word = ref[i - 1]
        for j in range(1, m + 1):
            row[j] = min(prev[j] + 1, row[j - 1] + 1, prev[j - 1] + (word != hyp[j - 1]))
        d.append(row)
    ops = []
    i, j = n, m
    while i or j:
        if i and j and ref[i - 1] == hyp[j - 1] and d[i][j] == d[i - 1][j - 1]:
            ops.append(("eq", r0 + i - 1, h0 + j - 1)); i -= 1; j -= 1
        elif j and d[i][j] == d[i][j - 1] + 1:
            ops.append(("ins", None, h0 + j - 1)); j -= 1
        elif i and j and d[i][j] == d[i - 1][j - 1] + 1:
            ops.append(("sub", r0 + i - 1, h0 + j - 1)); i -= 1; j -= 1
        else:
            ops.append(("del", r0 + i - 1, None)); i -= 1
    ops.reverse()
    return ops


def align(ref: list[str], hyp: list[str], anchor: int = ANCHOR_WORDS) -> list[tuple]:
    """A word edit script turning ``ref`` into ``hyp``: ("eq"|"sub", i, j), ("del", i, None),
    ("ins", None, j), in order."""
    matcher = difflib.SequenceMatcher(None, ref, hyp, autojunk=False)
    ops: list[tuple] = []
    i = j = 0
    for a, b, size in matcher.get_matching_blocks():
        if size < anchor and size:
            continue
        ops.extend(_exact(ref[i:a], hyp[j:b], i, j))
        ops.extend(("eq", a + k, b + k) for k in range(size))
        i, j = a + size, b + size
    return ops


def edit_count(ops) -> int:
    return sum(1 for o in ops if o[0] != "eq")


def wer_summary(rows: list[tuple[int, int]]) -> dict:
    """``rows`` of (book words, edits) -> totals and their word error rate."""
    words = sum(r[0] for r in rows)
    edits = sum(r[1] for r in rows)
    return {"book_words": words, "edits": edits, "wer": edits / words if words else None}


# --- names --------------------------------------------------------------------------------------

def name_candidates(edition: dict, first: int, last: int, min_count: int = 5) -> list[str]:
    """Normalised words that look like names in sentences first..last, most frequent first."""
    text, sentences, blocks = edition["text"], edition["sentences"], edition["blocks"]
    capital, lower = Counter(), set()
    order: dict[str, int] = {}
    for s in range(first, last + 1):
        sentence = sentences[s]
        if blocks[sentence["block"]]["kind"] == "heading" or sentence["first_word"] > sentence["last_word"]:
            continue
        for w in range(sentence["first_word"], sentence["last_word"] + 1):
            word = edition["words"][w]
            surface = text16.slice16(text, word["start"], word["end"])
            if surface[:1].islower():
                lower.add(word["norm"])
            elif surface[:1].isupper() and w != sentence["first_word"] and not surface.isupper():
                capital[word["norm"]] += 1
                order.setdefault(word["norm"], w)
    names = [n for n, c in capital.items() if c >= min_count and n not in lower]
    return sorted(names, key=lambda n: (-capital[n], order[n]))


def _ref_ops_with_insertions(ops) -> list[tuple[tuple, list[int]]]:
    """Each op that has a reference word, with the hypothesis words attributed to it: its own, and
    the insertions next to it. Insertions between two reference words go to the neighbour that is
    not a match, the one before if both are not."""
    refs = [k for k, o in enumerate(ops) if o[1] is not None]
    attributed = {k: ([ops[k][2]] if ops[k][2] is not None else []) for k in refs}
    bounds = [-1] + refs + [len(ops)]
    for left, right in zip(bounds, bounds[1:]):
        gap = [ops[k][2] for k in range(left + 1, right)]
        if not gap:
            continue
        left_bad = left >= 0 and ops[left][0] != "eq"
        right_bad = right < len(ops) and ops[right][0] != "eq"
        if left_bad:
            attributed[left].extend(gap)
        elif right_bad:
            attributed[right][:0] = gap
    return [(ops[k], attributed[k]) for k in refs]


def name_variants(ops, ref: list[str], hyp: list[str], names: list[str]) -> dict:
    wanted = set(names)
    spellings: dict[str, Counter] = {n: Counter() for n in names}
    for op, hyp_indexes in _ref_ops_with_insertions(ops):
        name = ref[op[1]]
        if name in wanted:
            spelled = " ".join(hyp[j] for j in hyp_indexes) or "(missing)"
            spellings[name][spelled] += 1
    out = {}
    for name in names:
        counts = spellings[name]
        total = sum(counts.values())
        out[name] = {
            "occurrences": total,
            "correct": counts.get(name, 0),
            "distinct": len(counts),
            "spellings": dict(counts.most_common()),
        }
    return out


# --- numbers ------------------------------------------------------------------------------------

def is_number(word: str) -> bool:
    return word.isdigit() or word in NUMBER_WORDS


def number_errors(ops, ref: list[str], hyp: list[str]) -> dict:
    book = correct = as_digits = 0
    subs: Counter = Counter()
    for op in ops:
        kind, i, j = op
        r = ref[i] if i is not None else None
        h = hyp[j] if j is not None else None
        if r is not None and is_number(r):
            book += 1
            if kind == "eq":
                correct += 1
        if kind == "sub" and (is_number(r) or any(c.isdigit() for c in h)):
            subs[f"{r} -> {h}"] += 1
            if not any(c.isdigit() for c in r) and any(c.isdigit() for c in h):
                as_digits += 1
    return {"book_numbers": book, "correct": correct, "as_digits": as_digits,
            "substitutions": dict(subs.most_common())}


# --- stretches and repeats ------------------------------------------------------------------------

def _error_runs(ops):
    run: list[tuple] = []
    for o in ops:
        if o[0] == "eq":
            if run:
                yield run
            run = []
        else:
            run.append(o)
    if run:
        yield run


def stretches(ops, ref: list[str], hyp: list[str], times: list[int], min_words: int = 5) -> dict:
    """Runs of errors in which at least ``min_words`` more book words are missing than were heard
    (dropped), or more words were heard than the book has (invented). ``times[j]`` is the start of
    hypothesis word j."""
    dropped, invented = [], []
    position = {id(o): k for k, o in enumerate(ops)}
    for run in _error_runs(ops):
        r = [o[1] for o in run if o[1] is not None]
        h = [o[2] for o in run if o[2] is not None]
        k = position[id(run[0])]
        before = next((ops[q][2] for q in range(k - 1, -1, -1) if ops[q][2] is not None), None)
        if len(r) - len(h) >= min_words:
            at = times[before] if before is not None else (times[h[0]] if h else 0)
            dropped.append({"words": len(r) - len(h), "at_ms": at, "book": " ".join(ref[i] for i in r)[:300],
                            "heard": " ".join(hyp[j] for j in h)[:300]})
        elif len(h) - len(r) >= min_words:
            invented.append({"words": len(h) - len(r), "at_ms": times[h[0]], "book": " ".join(ref[i] for i in r)[:300],
                             "heard": " ".join(hyp[j] for j in h)[:300]})
    return {"dropped": dropped, "invented": invented,
            "dropped_words": sum(s["words"] for s in dropped), "invented_words": sum(s["words"] for s in invented)}


def _loops(words: list[str], n: int = 3, times: int = 3) -> bool:
    grams = Counter(tuple(words[k:k + n]) for k in range(len(words) - n + 1))
    return bool(grams) and max(grams.values()) >= times


def wrong_stretches(ops, ref: list[str], hyp: list[str], starts: list[int], ends: list[int],
                    min_words: int = 8, bridge: int = 2) -> dict:
    """Stretches of recognised text that do not correspond to the book: runs of errors, joined
    across at most ``bridge`` matching words, that hold at least ``min_words`` recognised words.
    This catches what dropped/invented cannot: a loop or a made-up passage heard in place of about
    as many book words. ``loop`` is set when a three-word sequence occurs three times in it."""
    groups: list[list[int]] = []  # op positions of each stretch
    current: list[int] = []
    matched = 0
    for k, o in enumerate(ops):
        if o[0] == "eq":
            if current:
                matched += 1
                if matched > bridge:
                    groups.append(current)
                    current, matched = [], 0
            continue
        if current and matched:
            current.extend(range(current[-1] + 1, k))  # the bridged matches
        current.append(k)
        matched = 0
    if current:
        groups.append(current)
    items = []
    for group in groups:
        h = [ops[k][2] for k in group if ops[k][2] is not None]
        r = [ops[k][1] for k in group if ops[k][1] is not None]
        if len(h) < min_words:
            continue
        words = [hyp[j] for j in h]
        items.append({"at_ms": starts[h[0]], "seconds": round((ends[h[-1]] - starts[h[0]]) / 1000, 3),
                      "heard_words": len(h), "book_words": len(r), "loop": _loops(words),
                      "heard": " ".join(words)[:300], "book": " ".join(ref[i] for i in r)[:300]})
    return {"count": len(items), "seconds": round(sum(i["seconds"] for i in items), 3),
            "loops": sum(1 for i in items if i["loop"]), "items": items}


def repeats(ops, hyp: list[str], times: list[int], window_ms: int | None = None, near_ms: int = 3000,
            ends: list[int] | None = None) -> dict:
    """Runs of at least two inserted words that copy the words just before or just after them."""
    items = []
    run: list[int] = []

    def close():
        if len(run) >= 2:
            a, b = run[0], run[-1] + 1
            n = b - a
            if hyp[a - n:a] == hyp[a:b] or hyp[b:b + n] == hyp[a:b]:
                end = (ends[b - 1] if ends else times[b - 1])
                at_join = None
                if window_ms:
                    first = max(1, (times[a] - near_ms) // window_ms)
                    at_join = any(times[a] - near_ms <= k * window_ms <= end + near_ms
                                  for k in range(first, (end + near_ms) // window_ms + 1))
                items.append({"at_ms": times[a], "words": n, "text": " ".join(hyp[a:b]), "at_join": at_join})

    for o in ops:
        if o[0] == "ins":
            run.append(o[2])
        else:
            close()
            run = []
    close()
    return {"count": len(items), "words": sum(i["words"] for i in items),
            "at_joins": sum(1 for i in items if i["at_join"]) if window_ms else None, "items": items}


# --- phrases and cost ---------------------------------------------------------------------------

def phrase_stats(segments: list[dict]) -> dict:
    phrases = [s for s in segments if norm.words(s.get("text") or "")]
    seconds = [(s["end_ms"] - s["start_ms"]) / 1000 for s in phrases]
    words = [len(norm.words(s["text"])) for s in phrases]
    whole = sum(1 for s in phrases if s["start_ms"] % 1000 == 0 and s["end_ms"] % 1000 == 0)
    if not phrases:
        return {"count": 0, "seconds": None, "words": None, "whole_second_share": None}
    return {
        "count": len(phrases),
        "seconds": {"median": statistics.median(seconds), "p90": nearest_rank(seconds, 0.9), "max": max(seconds)},
        "words": {"median": statistics.median(words), "p90": nearest_rank(words, 0.9), "max": max(words)},
        "whole_second_share": whole / len(phrases),
    }


MARKS = ".,;:?!"


def writing_stats(segments: list[dict], min_words: int = 5) -> dict:
    """How much of the transcript is written as prose: punctuation marks per 100 words, and the
    share of phrases of at least ``min_words`` words with no capital letter and no mark at all."""
    words = marks = long = bare = 0
    for s in segments:
        text = s.get("text") or ""
        n = len(norm.words(text))
        words += n
        marks += sum(text.count(m) for m in MARKS)
        if n >= min_words:
            long += 1
            if not any(c.isupper() for c in text) and not any(m in text for m in MARKS):
                bare += 1
    return {"punctuation_per_100_words": 100 * marks / words if words else None,
            "bare_phrase_share": bare / long if long else None}


def cost(docs: list[dict]) -> dict:
    audio_ms = sum(d["audio"]["duration_ms"] for d in docs)
    elapsed = sum(d["run"]["elapsed_ms"] for d in docs)
    cpu = [d["run"].get("cpu_ms") for d in docs]
    gpu = [d["run"].get("gpu_memory_mib") for d in docs if d["run"].get("gpu_memory_mib") is not None]
    hours = audio_ms / 3_600_000
    params = docs[0]["engine"].get("params") or {}
    if params.get("device") == "cuda":
        ran_on = f"GPU (cuda, {params.get('compute_type')})"
    else:
        ran_on = f"CPU, {params.get('threads')} threads" if params.get("threads") else "CPU"
    return {
        "audio_hours": round(hours, 4),
        "seconds_per_audio_hour": round(elapsed / 1000 / hours, 1) if hours else None,
        "cpu_seconds_per_audio_hour": round(sum(cpu) / 1000 / hours, 1) if hours and None not in cpu else None,
        "gpu_memory_mib": max(gpu) if gpu else None,
        "ran_on": ran_on,
    }


# --- passages -----------------------------------------------------------------------------------

def _sentence_text(edition: dict, s: int) -> str:
    sentence = edition["sentences"][s]
    return text16.slice16(edition["text"], sentence["start"], sentence["end"])


def pick_passages(edition: dict, first: int, last: int, target_words: int = 150) -> tuple[tuple[int, int], tuple[int, int]]:
    """(narration, dialogue) as (first sentence, last sentence): runs of whole sentences of at least
    ``target_words`` words, without headings. Narration is the first run with no quotation mark;
    dialogue the run with the most quotation marks per word (the first such)."""
    sentences, blocks = edition["sentences"], edition["blocks"]
    count = lambda s: sentences[s]["last_word"] - sentences[s]["first_word"] + 1
    quotes = lambda s: sum(_sentence_text(edition, s).count(q) for q in QUOTES)
    narration = dialogue = None
    best = -1.0
    for a in range(first, last + 1):
        words = marks = 0
        b = a
        while b <= last and blocks[sentences[b]["block"]]["kind"] != "heading":
            words += count(b)
            marks += quotes(b)
            if words >= target_words:
                break
            b += 1
        if b > last or words < target_words or blocks[sentences[b]["block"]]["kind"] == "heading":
            continue
        if narration is None and marks == 0:
            narration = (a, b)
        if marks / words > best:
            best, dialogue = marks / words, (a, b)
    if narration is None or dialogue is None:
        raise TranscriptError("no passage of the requested length")
    return narration, dialogue


def passage_text(ops, heard: list[Heard], ref_first: int, ref_last: int) -> str:
    """The recognised text aligned with reference words ref_first..ref_last, insertions inside
    the range included."""
    hyp = [j for op, js in _ref_ops_with_insertions(ops) if ref_first <= op[1] <= ref_last for j in js]
    if not hyp:
        return ""
    return " ".join(heard[j].display for j in range(min(hyp), max(hyp) + 1) if heard[j].display)


# --- the report ---------------------------------------------------------------------------------

def _load(path: Path) -> dict:
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        raise TranscriptError(f"{path} is missing") from None


def report(librivox_id: int, timing_config: str, recognition_configs: list[str],
           passages: list[tuple[int, int]] | None = None, name_min_count: int = 5) -> dict:
    rec_dir = paths.recording_dir(librivox_id)
    timing = _load(rec_dir / "timing" / f"{timing_config}.json")
    gid = timing["edition"]["gutenberg_id"]
    edition = _load(paths.text_dir(gid) / "edition.json")
    if edition.get("text_sha256") != timing["edition"]["text_sha256"]:
        raise TranscriptError("the timing file was made from another edition of the text")
    by_sentence: dict[int, list[int]] = {}
    for k, w in enumerate(edition["words"]):
        by_sentence.setdefault(w["sentence"], []).append(k)
    files = [f for f in timing["files"] if f.get("span")]
    if not files:
        raise TranscriptError("the timing file pairs no audio file with book text")
    lo = min(f["span"]["first_sentence"] for f in files)
    hi = max(f["span"]["last_sentence"] for f in files)
    names = name_candidates(edition, lo, hi, name_min_count)
    if passages is None:
        try:
            passages = list(pick_passages(edition, lo, hi))
        except TranscriptError:
            passages = []
    shown = [{"sentences": [a, b], "book": " ".join(_sentence_text(edition, s) for s in range(a, b + 1)),
              "transcripts": {}} for a, b in passages]

    models = {}
    for config in recognition_configs:
        rows, docs, all_segments = [], [], []
        name_counts: dict[str, Counter] = {n: Counter() for n in names}
        numbers = {"book_numbers": 0, "correct": 0, "as_digits": 0, "substitutions": Counter()}
        drops = {"dropped": [], "invented": [], "dropped_words": 0, "invented_words": 0}
        reps = {"count": 0, "words": 0, "at_joins": None, "items": []}
        wrong = {"count": 0, "seconds": 0.0, "loops": 0, "items": []}
        for entry in files:
            stem = Path(entry["name"]).stem
            doc = _load(rec_dir / "recognition" / f"{stem}.{config}.json")
            docs.append(doc)
            first, last = entry["span"]["first_sentence"], entry["span"]["last_sentence"]
            ref_index = [k for s in range(first, last + 1) for k in by_sentence.get(s, [])]
            ref = [edition["words"][k]["norm"] for k in ref_index]
            excluded = excluded_ranges(entry)
            heard = drop_ranges(recognised_words(doc["segments"]), excluded)
            hyp = [w.norm for w in heard]
            ops = align(ref, hyp)
            rows.append({"file": entry["name"], "book_words": len(ref), "recognised_words": len(hyp),
                         "edits": edit_count(ops), "wer": edit_count(ops) / len(ref) if ref else None})
            for name, v in name_variants(ops, ref, hyp, names).items():
                name_counts[name].update(v["spellings"])
            n = number_errors(ops, ref, hyp)
            for key in ("book_numbers", "correct", "as_digits"):
                numbers[key] += n[key]
            numbers["substitutions"].update(n["substitutions"])
            times = [w.start_ms for w in heard]
            st = stretches(ops, ref, hyp, times)
            for key in ("dropped", "invented"):
                drops[key].extend(dict(s, file=entry["name"]) for s in st[key])
                drops[key + "_words"] += st[key + "_words"]
            window = doc["engine"].get("window_ms") if doc["engine"].get("mode") == "phone" else None
            rp = repeats(ops, hyp, times, window_ms=window, ends=[w.end_ms for w in heard])
            reps["count"] += rp["count"]
            reps["words"] += rp["words"]
            if rp["at_joins"] is not None:
                reps["at_joins"] = (reps["at_joins"] or 0) + rp["at_joins"]
            reps["items"].extend(dict(i, file=entry["name"]) for i in rp["items"])
            ws = wrong_stretches(ops, ref, hyp, times, [w.end_ms for w in heard])
            wrong["count"] += ws["count"]
            wrong["seconds"] = round(wrong["seconds"] + ws["seconds"], 3)
            wrong["loops"] += ws["loops"]
            wrong["items"].extend(dict(i, file=entry["name"]) for i in ws["items"])
            all_segments.extend(s for s in doc["segments"]
                                if not _inside((s["start_ms"] + s["end_ms"]) / 2, excluded))
            position = {k: q for q, k in enumerate(ref_index)}
            for view in shown:
                a, b = view["sentences"]
                inside = [position[k] for s in range(a, b + 1) for k in by_sentence.get(s, []) if k in position]
                if inside:
                    view["transcripts"][config] = passage_text(ops, heard, inside[0], inside[-1])
        total = wer_summary([(r["book_words"], r["edits"]) for r in rows])
        engine = docs[0]["engine"]
        models[config] = {
            **total,
            "engine": {"name": engine.get("name"), "model": engine.get("model"), "mode": engine.get("mode")},
            "files": rows,
            "names": {n: {"occurrences": sum(c.values()), "correct": c.get(n, 0), "distinct": len(c),
                          "spellings": dict(c.most_common())} for n, c in name_counts.items()},
            "numbers": dict(numbers, substitutions=dict(numbers["substitutions"].most_common())),
            "stretches": drops,
            "repeats": reps,
            "wrong_stretches": wrong,
            "phrases": phrase_stats(all_segments),
            "writing": writing_stats(all_segments),
            "cost": cost(docs),
        }
    return {"librivox_id": librivox_id, "timing": timing_config, "gutenberg_id": gid,
            "sentences": [lo, hi], "names": names, "models": models, "passages": shown}


def _fmt(value, digits=1):
    return "-" if value is None else (f"{value:.{digits}f}" if isinstance(value, float) else str(value))


def render(rep: dict) -> str:
    lines = [f"Recording {rep['librivox_id']}, timing {rep['timing']}, sentences {rep['sentences'][0]}-{rep['sentences'][1]}"
             f" of Gutenberg {rep['gutenberg_id']}", ""]
    lines.append("| model | WER | book words | s per audio hour | CPU s per audio hour | GPU MiB | phrase s median/p90 "
                 "| phrase words median/p90 | whole-second phrases | dropped / invented words "
                 "| wrong stretches: count, seconds (loops) | repeats | marks per 100 words | bare phrases | ran on |")
    lines.append("|" + "---|" * 15)
    for config, m in rep["models"].items():
        p, c = m["phrases"], m["cost"]
        lines.append(
            f"| {config} | {100 * m['wer']:.1f}% | {m['book_words']} | {_fmt(c['seconds_per_audio_hour'])} "
            f"| {_fmt(c['cpu_seconds_per_audio_hour'])} | {_fmt(c['gpu_memory_mib'])} "
            f"| {_fmt(p['seconds']['median'])} / {_fmt(p['seconds']['p90'])} "
            f"| {_fmt(p['words']['median'])} / {_fmt(p['words']['p90'])} | {100 * p['whole_second_share']:.0f}% "
            f"| {m['stretches']['dropped_words']} / {m['stretches']['invented_words']} "
            f"| {m['wrong_stretches']['count']}, {m['wrong_stretches']['seconds']:.0f} s ({m['wrong_stretches']['loops']}) "
            f"| {m['repeats']['count']} ({m['repeats']['words']} words"
            + (f", {m['repeats']['at_joins']} at joins)" if m['repeats']['at_joins'] is not None else ")")
            + f" | {_fmt(m['writing']['punctuation_per_100_words'])} "
            f"| {_fmt(None if m['writing']['bare_phrase_share'] is None else 100 * m['writing']['bare_phrase_share'], 0)}% "
            f"| {c['ran_on']} |")
    lines += ["", "Names: distinct spellings (correct / occurrences)"]
    for name in rep["names"]:
        cells = []
        for config, m in rep["models"].items():
            v = m["names"][name]
            top = ", ".join(f"{s} {k}" for s, k in list(v["spellings"].items())[:4] if s != name)
            cells.append(f"{config}: {v['distinct']} ({v['correct']}/{v['occurrences']})" + (f" [{top}]" if top else ""))
        lines.append(f"- {name.capitalize()}: " + "; ".join(cells))
    lines += ["", "Numbers (correct / book numbers; book words heard as digits)"]
    for config, m in rep["models"].items():
        n = m["numbers"]
        subs = ", ".join(f"{s} ({k})" for s, k in list(n["substitutions"].items())[:8])
        lines.append(f"- {config}: {n['correct']}/{n['book_numbers']}; as digits {n['as_digits']}; {subs}")
    lines += ["", "Stretches (at least 5 words) and repeats"]
    for config, m in rep["models"].items():
        s = m["stretches"]
        lines.append(f"- {config}: {len(s['dropped'])} dropped ({s['dropped_words']} words), "
                     f"{len(s['invented'])} invented ({s['invented_words']} words), {m['repeats']['count']} repeats")
        for kind in ("dropped", "invented"):
            for item in sorted(s[kind], key=lambda x: -x["words"])[:3]:
                lines.append(f"    {kind} {item['words']} words, {item['file']} at {item['at_ms'] / 1000:.0f} s: "
                             f"book «{item['book'][:120]}» heard «{item['heard'][:120]}»")
    lines += ["", "Wrong stretches (at least 8 recognised words not matching the book), longest first"]
    for config, m in rep["models"].items():
        w = m["wrong_stretches"]
        lines.append(f"- {config}: {w['count']} stretches, {w['seconds']:.0f} s, {w['loops']} loops")
        for item in sorted(w["items"], key=lambda x: -x["seconds"])[:4]:
            lines.append(f"    {item['seconds']:.0f} s{' LOOP' if item['loop'] else ''}, {item['file']} at "
                         f"{item['at_ms'] / 1000:.0f} s: heard «{item['heard'][:140]}» book «{item['book'][:100]}»")
    for view in rep["passages"]:
        a, b = view["sentences"]
        lines += ["", f"Passage, sentences {a}-{b}", "", f"BOOK: {view['book']}"]
        for config, text in view["transcripts"].items():
            lines += ["", f"{config}: {text}"]
    return "\n".join(lines) + "\n"


def _passage(value: str) -> tuple[int, int]:
    a, _, b = value.partition("-")
    return int(a), int(b or a)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.transcripts", description=__doc__.splitlines()[0])
    parser.add_argument("librivox_id", type=int)
    parser.add_argument("--timing", required=True, help="timing configuration that gives each file's span and notices")
    parser.add_argument("--recognition", required=True, nargs="+", help="recognition configurations to measure")
    parser.add_argument("--passage", action="append", type=_passage, help="FIRST-LAST sentence ids; repeatable")
    parser.add_argument("--names", type=int, default=5, help="least number of times a name must occur")
    parser.add_argument("--json", type=Path, help="also write the full report here")
    args = parser.parse_args(argv)
    try:
        rep = report(args.librivox_id, args.timing, args.recognition, args.passage, args.names)
    except TranscriptError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    if args.json:
        args.json.parent.mkdir(parents=True, exist_ok=True)
        args.json.write_text(json.dumps(rep, indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    sys.stdout.write(render(rep))
    return 0


if __name__ == "__main__":
    sys.exit(main())
