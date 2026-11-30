"""Match a book's text to a recording of it: proposal section 7, steps 3 to 6.

    python -m libretto_tools.match <librivox_id> --method A|B|C --recognition <config>

Reads the edition (docs/formats.md section 1) and the recognition file (section 3) of every
audio file of the recording, and writes a timing file (section 4). For each audio file:

3. locate it in the text (``locate``): one or more regions, each compared with its runner-up;
4. align recognised words with the true words inside each region (``align``) and carry the
   times over to sentence starts, with a confidence for each;
5. mark audio with no text: LibriVox notices and closings (``notices``), which are proposed as
   skips, and anything else, which never is; text that no file read goes into ``unread``;
6. decide the file's state, and accept the recording only when every file holding book text is
   matched and the files are in text order.

Method C runs the same pass (with token times when the recognition file has them, as method B,
and otherwise as method A), then replaces the sentence times and confidences of every accepted
region by those of a forced alignment of the known text to the audio (``forced``), between
points the recognition pass is sure of. Locating, the choice of sentences read and the notices
stay as the recognition pass found them.
"""
from __future__ import annotations

import argparse
import dataclasses
import json
import re
import sys
import time
from bisect import bisect_left
from dataclasses import dataclass, field
from pathlib import Path

from . import paths
from .align import EXACT, AlignParams, align_region
from .heard import HeardWord, has_tokens, heard_words
from .locate import Chain, LocateParams, Region, TextIndex, locate
from .notices import Found, NoticeParams, closing_at, find_closings, find_notices
from .norm import words as norm_words

VERSION = "0.2.0"

STOP_WORDS = frozenset("the a an of and in on at by to for with from".split())
# Words of the announcement after a notice ("Recording by Jane Doe. The Crocodile, by ...").
# Not "chapter" or "section": a heading read right after the notice is book text.
ANNOUNCEMENT_WORDS = frozenset("read reading reader recording recorded recordings by translated".split())


@dataclass(frozen=True)
class MatchParams:
    # region acceptance (step 3 and 4)
    max_rival_ratio: float = 0.5        # runner-up score / best score above which a place is not clear
    min_match_rate: float = 0.6         # share of a region's text words matched exactly, before trimming
    min_anchor_rate: float = 0.12       # chain score / recognised words the region spans
    # carrying times to sentences (step 4)
    interpolate_max_words: int = 12     # a sentence's first word may lie this far between two paired words
    extrapolate_max_words: int = 3      # or this far before the first paired word of a region
    word_ms: int = 350                  # assumed length of one word, for extrapolating
    edge_sentence_share: float = 0.5    # beyond a region's anchors, a sentence needs this share ...
    edge_sentence_words: int = 2        # ... and this many of its words matched exactly
    end_fill_ms: int = 2000             # a sentence ends at the next start when the pause is shorter
    # what does not correspond (step 5)
    notice_pre_words: int = 12          # an announcement before the notice, at the very start
    notice_post_words: int = 30         # an announcement after it (title, author, reader)
    closing_tail_words: int = 20        # words after "End of ..." that belong to the closing
    other_min_words: int = 5            # shorter unexplained runs are recognition noise
    unread_hole_words: int = 20         # unpaired text inside a region at least this long is unread
    hole_warn_ms: int = 10_000          # warn of this much audio between two placed sentences when the text between is unplaced
    # file state (step 6)
    skip_margin_ms: int = 1500          # proposed skips stop this far short of book text
    min_skip_ms: int = 1000             # a shorter proposed skip is dropped (it stays in audio_without_text)
    other_max_ms: int = 30_000          # a longer stretch of audio without text: partly matched
    max_unexplained_share: float = 0.15 # more recognised words unexplained: partly matched
    notice_only_max_words: int = 25     # a file with no region and at most this many other words holds only a notice


@dataclass
class Params:
    locate: LocateParams = field(default_factory=LocateParams)
    align: AlignParams = field(default_factory=AlignParams)
    notices: NoticeParams = field(default_factory=NoticeParams)
    match: MatchParams = field(default_factory=MatchParams)

    def as_dict(self) -> dict:
        return {name: dataclasses.asdict(getattr(self, name)) for name in ("locate", "align", "notices", "match")}


class MatchError(Exception):
    pass


class Edition:
    def __init__(self, data: dict, k: int):
        self.data = data
        self.words = [w["norm"] for w in data["words"]]
        self.word_sentence = [w["sentence"] for w in data["words"]]
        self.sentences = data["sentences"]
        self.index = TextIndex(self.words, k)
        titles = set()
        for chapter in data.get("chapters", []):
            titles.update(w for w in norm_words(chapter.get("title") or "") if len(w) >= 4)
        self.title_words = frozenset(titles - STOP_WORDS)


@dataclass
class Placed:
    sid: int
    start: int
    conf: float
    est_end: int
    end: int = 0
    aligned: bool | None = None  # method C: True when the time comes from the forced alignment
    read_words: tuple[int, int] | None = None  # method C: a sentence read only in part, the words read


@dataclass
class RegionResult:
    region: Region
    pairs: dict[int, tuple[int, int]]
    match_rate: float
    anchor_rate: float
    accepted: bool
    placed: list[Placed]
    covered: list[tuple[int, int]]   # text word intervals [a, b] read in this region


@dataclass
class FileResult:
    name: str
    sha1: str
    duration: int
    heard: list[HeardWord] = field(default_factory=list)
    words: list[str] = field(default_factory=list)
    role: list[str | None] = field(default_factory=list)  # per heard word: notice, closing, book or None
    book_idx: list[int] = field(default_factory=list)     # heard index of each word given to locate
    found: list[Found] = field(default_factory=list)      # notices and closings found before aligning
    strongest: Chain | None = None
    state: str = "not_matched"
    detail: str = ""
    regions: list[RegionResult] = field(default_factory=list)
    placed: list[Placed] = field(default_factory=list)
    gaps: list[dict] = field(default_factory=list)
    skips: list[dict] = field(default_factory=list)
    runner_up: dict = field(default_factory=dict)
    text_start: int | None = None
    stats: dict = field(default_factory=dict)
    forced: dict | None = None  # method C: what the forced alignment did in this file


# --- one audio file ---------------------------------------------------------------------------


def align_file(name: str, sha1: str, duration: int, heard: list[HeardWord], edition: Edition,
               params: Params) -> FileResult:
    """Steps 3 and 4 for one file: notices out, locate, align, place sentences."""
    mp = params.match
    result = FileResult(name, sha1, duration, heard, [h.norm for h in heard])
    words = result.words
    role: list[str | None] = [None] * len(heard)
    result.found = sorted(find_notices(words, params.notices) + find_closings(words, params.notices), key=lambda f: f.first)
    for found in result.found:
        for i in range(found.first, found.last + 1):
            role[i] = found.kind
    result.role = role
    book_idx = [i for i in range(len(heard)) if role[i] is None]
    rec = [words[i] for i in book_idx]
    result.book_idx = book_idx

    regions, result.strongest = locate(rec, edition.index, params.locate)
    k = params.locate.k
    n_text = len(edition.words)
    for x, region in enumerate(regions):
        chain = region.chain
        rec_lo = (regions[x - 1].chain.i1 + chain.i0) // 2 if x else 0
        rec_hi = (chain.i1 + regions[x + 1].chain.i0) // 2 if x + 1 < len(regions) else len(rec)
        raw, pairs = align_region(rec, edition.words, chain.anchors, k, rec_lo, rec_hi, 0, n_text, params.align)
        pairs = _confirm_edges(pairs, chain.j0, chain.j1 - 1, edition, mp)
        if raw:
            first, last = min(raw), max(raw)
            exact = sum(1 for _, kind in raw.values() if kind == EXACT)
            match_rate = exact / (last - first + 1)
        else:
            match_rate = 0.0
        anchor_rate = chain.score / max(1, chain.i1 - chain.i0)
        accepted = (bool(pairs) and region.ratio <= mp.max_rival_ratio and match_rate >= mp.min_match_rate
                    and anchor_rate >= mp.min_anchor_rate)
        rr = RegionResult(region, pairs, round(match_rate, 3), round(anchor_rate, 3), accepted, [], [])
        if accepted:
            rr.placed = _place_sentences(pairs, book_idx, heard, edition, params)
            rr.covered = _covered(pairs, mp.unread_hole_words)
        result.regions.append(rr)
    return result


def _confirm_edges(pairs, j_first: int, j_last: int, edition: Edition, mp: MatchParams):
    """Beyond a region's outermost anchors (text words j_first..j_last), keep a sentence's pairs
    only when enough of its words match exactly, walking outwards and stopping at the first
    sentence that fails. Chance matches of common words must not carry a region across a gap."""
    if not pairs:
        return pairs
    ws, sentences = edition.word_sentence, edition.sentences

    def confirmed(sid):
        fw, lw = sentences[sid]["first_word"], sentences[sid]["last_word"]
        n = lw - fw + 1
        exact = sum(1 for t in range(fw, lw + 1) if t in pairs and pairs[t][1] == EXACT)
        # "CHAPTER IV" heard as "chapter four" has one exact word of two: enough for so short a sentence
        return exact >= mp.edge_sentence_share * n and (n <= 2 or exact >= mp.edge_sentence_words)

    def has_pairs(sid):
        fw, lw = sentences[sid]["first_word"], sentences[sid]["last_word"]
        return any(t in pairs for t in range(fw, lw + 1))

    lo_sid, hi_sid = ws[j_first], ws[j_last]
    first_kept = lo_sid
    while first_kept - 1 >= 0 and has_pairs(first_kept - 1) and confirmed(first_kept - 1):
        first_kept -= 1
    last_kept = hi_sid
    while last_kept + 1 < len(sentences) and has_pairs(last_kept + 1) and confirmed(last_kept + 1):
        last_kept += 1
    lo, hi = sentences[first_kept]["first_word"], sentences[last_kept]["last_word"]
    return {t: v for t, v in pairs.items() if lo <= t <= hi}


def judge_file(result: FileResult, lost: set[int], edition: Edition, params: Params,
               readers: frozenset[str] = frozenset()) -> None:
    """Steps 5 and 6 for one file, once every file is aligned. ``lost`` are sentences this file
    placed but another file placed more surely: their audio counts as unexplained here."""
    mp = params.match
    role = result.role
    for region in result.regions:
        if not region.accepted:
            continue
        region.placed = [p for p in region.placed if p.sid not in lost]
        region.pairs = {t: v for t, v in region.pairs.items() if edition.word_sentence[t] not in lost}
        for r, _ in region.pairs.values():
            role[result.book_idx[r]] = "book"
    accepted_regions = [r for r in result.regions if r.accepted and r.pairs]
    result.placed = [p for r in accepted_regions for p in r.placed]
    if accepted_regions:
        result.text_start = min(min(r.pairs) for r in accepted_regions)

    gaps = _audio_without_text(result, edition, params, readers)
    unexplained = sum(1 for r in role if r is None)
    spoken = sum(1 for r in role if r not in ("notice", "closing"))
    others = [g for g in gaps if g["kind"] == "other"]
    longest_other = max((g["end_ms"] - g["start_ms"] for g in others), default=0)
    share = unexplained / spoken if spoken else 0.0
    has_notice = any(f.kind == "notice" for f in result.found)
    if not accepted_regions:
        if has_notice and unexplained <= mp.notice_only_max_words:
            result.state = "no_book_text"
        else:
            result.state = "not_matched"
            result.detail = _why_not(result)
    elif longest_other > mp.other_max_ms or share > mp.max_unexplained_share:
        result.state = "partly_matched"
        result.detail = (f"{unexplained} of {spoken} recognised words not paired with text; "
                         f"longest stretch without text {longest_other / 1000:.1f} s")
    else:
        result.state = "matched"

    main = max(result.regions, key=lambda r: (r.accepted, r.region.chain.score), default=None)
    if main is not None:
        rival = main.region.rival
        result.runner_up = {
            "score": round(main.region.chain.score, 1),
            "second": round(main.region.rival_score, 1),
            "ratio": round(main.region.ratio, 3),
            "second_sentence": edition.word_sentence[rival.j0] if rival else None,
        }
    else:
        strongest = result.strongest
        result.runner_up = {"score": round(strongest.score, 1) if strongest else 0.0, "second": None,
                            "ratio": None, "second_sentence": None}
    result.stats = {
        "recognised_words": len(result.heard),
        "notice_words": sum(1 for r in role if r in ("notice", "closing")),
        "paired_words": sum(1 for r in role if r == "book"),
        "unexplained_words": unexplained,
    }


def _why_not(result: FileResult) -> str:
    if not result.heard:
        return "no recognised words"
    if not result.regions:
        best = result.strongest.score if result.strongest else 0
        return f"no place in the text found (best chain score {best:.0f})"
    r = max(result.regions, key=lambda r: r.region.chain.score)
    return (f"best place not accepted: runner-up ratio {r.region.ratio:.2f}, "
            f"exact match rate {r.match_rate:.2f}, anchor rate {r.anchor_rate:.2f}")


def _place_sentences(pairs, book_idx, heard, edition: Edition, params: Params) -> list[Placed]:
    mp = params.match
    times = {}
    for t, (r, kind) in pairs.items():
        h = heard[book_idx[r]]
        times[t] = (h.start_ms, h.end_ms, kind)
    paired = sorted(pairs)
    lo, hi = paired[0], paired[-1] + 1
    exact_prefix = [0]
    for t in range(lo, hi):
        exact_prefix.append(exact_prefix[-1] + (1 if t in pairs and pairs[t][1] == EXACT else 0))

    def exact_between(a, b):  # exact matches among text words a..b-1, clipped to the region
        a, b = max(a, lo), min(b, hi)
        return exact_prefix[b - lo] - exact_prefix[a - lo] if b > a else 0

    # Before the first paired word, a sentence is placed only when it is the one holding that word,
    # or a heading of its chapter or of one holding it ("CHAPTER III" misheard): short lines there
    # (a contents line, a caption, a date, the book's title) would otherwise be placed at the
    # announcement although nobody reads them (survey fault M1).
    first_sid = edition.word_sentence[lo]
    blocks = edition.data.get("blocks") or []
    chapters = edition.data.get("chapters") or []

    def heading_of(sid, chapter):
        block = edition.sentences[sid].get("block")
        b = blocks[block] if block is not None and block < len(blocks) else None
        if b is None or b["kind"] != "heading" or chapter is None or b.get("chapter") is None:
            return False
        outer, inner = chapters[b["chapter"]], chapters[chapter]
        return outer["start"] <= inner["start"] and inner["end"] <= outer["end"]

    own = edition.sentences[first_sid].get("block")
    chapter = blocks[own].get("chapter") if own is not None and own < len(blocks) else None
    while first_sid > 0 and lo - edition.sentences[first_sid - 1]["first_word"] <= mp.extrapolate_max_words \
            and heading_of(first_sid - 1, chapter):
        first_sid -= 1
    last_sid = edition.word_sentence[hi - 1]
    out = []
    for sid in range(first_sid, last_sid + 1):
        sentence = edition.sentences[sid]
        fw, lw = sentence["first_word"], sentence["last_word"]
        if lw < fw:
            continue
        estimate = _start_of(fw, times, paired, mp)
        if estimate is None:
            continue
        start, factor = estimate
        density = exact_between(fw - 4, fw + 9) / 13
        conf = round(max(0.0, min(1.0, factor * min(1.0, density / 0.85))), 3)
        last = times.get(lw)
        est_end = last[1] if last else start + (lw - fw + 1) * mp.word_ms
        out.append(Placed(sid, int(start), conf, int(est_end)))
    return _monotone(out)


def _start_of(t, times, paired, mp: MatchParams):
    """(start time, confidence factor) of text word ``t``, or None when it cannot be placed."""
    if t in times:
        return times[t][0], (1.0 if times[t][2] == EXACT else 0.8)
    p = bisect_left(paired, t)
    before = paired[p - 1] if p > 0 else None
    after = paired[p] if p < len(paired) else None
    if before is not None and after is not None and after - before <= mp.interpolate_max_words:
        t0, t1 = times[before][0], times[after][0]
        if 0 <= t1 - t0 <= (after - before) * 1500:
            return t0 + (t1 - t0) * (t - before) / (after - before), 0.6
    if after is not None and (before is None or after - before > mp.interpolate_max_words) \
            and after - t <= mp.extrapolate_max_words:
        return max(0, times[after][0] - (after - t) * mp.word_ms), 0.5
    return None


def _monotone(placed: list[Placed]) -> list[Placed]:
    """Sentences in text order must start in time order: where two disagree, keep the surer. Two
    that start at the same instant do not disagree: the recogniser often gives several words one
    time ("My dear! I will fly ..."), and the later sentence is kept a millisecond after."""
    kept: list[Placed] = []
    for p in sorted(placed, key=lambda p: p.sid):
        if kept and p.start == kept[-1].start:
            p.start += 1
            if p.est_end < p.start:
                p.est_end = p.start
        while kept and p.start <= kept[-1].start and p.conf > kept[-1].conf:
            kept.pop()
        if kept and p.start <= kept[-1].start:
            continue
        kept.append(p)
    return kept


def _covered(pairs, hole: int) -> list[tuple[int, int]]:
    paired = sorted(pairs)
    out = [[paired[0], paired[0]]]
    for t in paired[1:]:
        if t - out[-1][1] <= hole:
            out[-1][1] = t
        else:
            out.append([t, t])
    return [tuple(x) for x in out]


def _runs(role: list[str | None]) -> list[tuple[int, int]]:
    """Maximal stretches (first, last) of words that nothing explains."""
    out = []
    i = 0
    while i < len(role):
        if role[i] is None:
            j = i
            while j + 1 < len(role) and role[j + 1] is None:
                j += 1
            out.append((i, j))
            i = j + 1
        else:
            i += 1
    return out


def _announcement_end(words, a: int, b: int, limit: int, vocabulary: frozenset[str]) -> int | None:
    """The last word of an announcement starting at ``words[a]`` ("Recording by Jane Doe. The
    Crocodile, by Fyodor Dostoevsky."): announcement words with at most two others between them,
    and the two words of a name after "by". None when ``words[a]`` starts no announcement."""
    end, misses = None, 0
    for i in range(a, min(b, a + limit - 1) + 1):
        if words[i] in vocabulary:
            end, misses = i, 0
        else:
            misses += 1
            if misses > 2:
                break
    if end is None:
        return None
    if words[end] == "by":
        end = min(b, a + limit - 1, end + 2)
    return end


def _audio_without_text(result: FileResult, edition: Edition, params: Params,
                        readers: frozenset[str]) -> list[dict]:
    mp = params.match
    heard, words, role = result.heard, result.words, result.role
    vocabulary = ANNOUNCEMENT_WORDS | edition.title_words | readers
    confs = {f.first: f.conf for f in result.found}
    # the announcement around a notice or a closing: "Section one of ...", title, author, reader
    for found in result.found:
        for a, b in _runs(role):
            if found.kind == "notice" and a == 0 and b == found.first - 1 and b - a + 1 <= mp.notice_pre_words:
                end = b
            elif a == found.last + 1:
                end = _announcement_end(words, a, b, mp.notice_post_words, vocabulary)
                if end is None:
                    continue
            else:
                continue
            for i in range(a, end + 1):
                role[i] = found.kind
    # closings the wording alone does not show ("End of the Crocodile"), and anything else
    others: list[tuple[int, int]] = []
    for a, b in _runs(role):
        p = next((i for i in range(a, b + 1) if closing_at(words, i, edition.title_words)), None)
        if p is not None:
            end = b if b - p + 1 <= mp.closing_tail_words else min(b, p + 5)
            for i in range(p, end + 1):
                role[i] = "closing"
            if p - a >= mp.other_min_words:
                others.append((a, p - 1))
            if b - end >= mp.other_min_words:
                others.append((end + 1, b))
        elif b - a + 1 >= mp.other_min_words:
            others.append((a, b))

    def span(a, b):
        start = 0 if a == 0 else heard[a].start_ms
        end = result.duration if b == len(heard) - 1 else heard[b].end_ms
        start = max(0, min(start, result.duration))
        return start, max(start + 1, min(end, result.duration))

    gaps = []
    i = 0
    while i < len(role):
        kind = role[i]
        if kind in ("notice", "closing"):
            j = i
            while j + 1 < len(role) and role[j + 1] == kind:
                j += 1
            start, end = span(i, j)
            conf = max((c for first, c in confs.items() if i <= first <= j), default=0.9)
            gaps.append({"start_ms": start, "end_ms": end, "kind": kind, "conf": conf})
            i = j + 1
        else:
            i += 1
    for a, b in others:
        start, end = span(a, b)
        gaps.append({"start_ms": start, "end_ms": end, "kind": "other",
                     "conf": round(min(1.0, (b - a + 1) / 20), 3)})
    gaps.sort(key=lambda g: g["start_ms"])
    result.gaps = gaps
    result.skips = [{"start_ms": g["start_ms"], "end_ms": g["end_ms"], "kind": g["kind"]}
                    for g in gaps if g["kind"] in ("notice", "closing")]
    return gaps


# --- the recording ----------------------------------------------------------------------------


def _finish_file(result: FileResult, params: Params) -> None:
    """Order the file's sentences in time, give them end times, and keep skips and gaps clear of them."""
    mp = params.match
    placed = sorted(result.placed, key=lambda p: p.start)
    kept: list[Placed] = []
    for p in placed:
        if kept and p.start <= kept[-1].start:
            if p.conf > kept[-1].conf:
                kept[-1] = p
            continue
        kept.append(p)
    placed = [p for p in kept if p.start < result.duration]
    bounds = sorted(g["start_ms"] for g in result.skips)
    for x, p in enumerate(placed):
        nxt = placed[x + 1].start if x + 1 < len(placed) else result.duration
        end = max(p.est_end, p.start + 1)
        if nxt - end <= mp.end_fill_ms:
            end = nxt
        end = min(end, nxt, result.duration)
        q = bisect_left(bounds, p.start + 1)
        if q < len(bounds) and bounds[q] < end:
            end = bounds[q]
        p.end = max(p.start + 1, end) if p.start + 1 <= nxt else nxt
    result.placed = [p for p in placed if p.end > p.start]
    intervals = [(p.start, p.end) for p in result.placed]
    starts = [a for a, _ in intervals]

    def clear(item):
        a, b = item["start_ms"], item["end_ms"]
        q = bisect_left(starts, a)
        if q > 0 and intervals[q - 1][1] > a:
            a = intervals[q - 1][1]
        if q < len(starts) and starts[q] < b:
            b = starts[q]
        if b <= a:
            return None
        return {**item, "start_ms": a, "end_ms": b}

    def keep_off_text(skip):
        """A proposed skip stops short of book text by a margin, on every side that is not the
        start or the end of the file: a skip cut a second short costs the listener nothing, one
        that eats the first word of a sentence removes book text."""
        a, b = skip["start_ms"], skip["end_ms"]
        if a > 0:
            a += mp.skip_margin_ms
        if b < result.duration:
            b -= mp.skip_margin_ms
        if b - a < mp.min_skip_ms:
            return None
        return {**skip, "start_ms": a, "end_ms": b}

    result.skips = [s for s in (clear(s) for s in result.skips) if s]
    result.skips = [s for s in (keep_off_text(s) for s in result.skips) if s]
    result.gaps = [g for g in (clear(g) for g in result.gaps) if g]


def first_pass(method: str, segments: list[dict], chosen: str | None = None) -> str:
    """The recognition-based method whose word times a method runs on: C uses token times when
    there are any, unless ``chosen`` names the first pass."""
    if method == "C":
        if chosen is not None:
            return chosen
        return "B" if has_tokens(segments) else "A"
    return method


def match_recording(recording: dict, recognitions: list[dict], edition_data: dict, method: str,
                    params: Params | None = None, refine=None, first: str | None = None) -> dict:
    """``refine(entry, recognition, result, edition)``, required for method C, replaces the
    times of the sentences placed in each file's accepted regions. ``first`` chooses method C's
    first pass ("A" or "B"); by default B when the recognition has token times."""
    params = params or Params()
    if method == "C" and refine is None:
        raise MatchError("method C needs an aligner")
    if first is not None and (method != "C" or first not in ("A", "B")):
        raise MatchError("a first pass (A or B) is chosen only for method C")
    edition = Edition(edition_data, params.locate.k)
    results: list[FileResult] = []
    readers: list[frozenset[str]] = []
    for entry, recognition in zip(recording["files"], recognitions):
        segments = recognition.get("segments") or []
        if (method == "B" or first == "B") and not has_tokens(segments):
            raise MatchError(f"{entry['name']}: the recognition file has no token times; method B needs them")
        heard = heard_words(segments, first_pass(method, segments, first))
        duration = int(entry.get("duration_ms") or recognition.get("audio", {}).get("duration_ms") or 0)
        if not duration:
            duration = max((h.end_ms for h in heard), default=0) + 1
        readers.append(frozenset(w for r in entry.get("readers") or [] for w in norm_words(r) if len(w) >= 3))
        result = align_file(entry["name"], entry.get("sha1", ""), duration, heard, edition, params)
        if refine is not None:
            refine(entry, recognition, result, edition)
        results.append(result)

    warnings: list[str] = []
    # a sentence appears in at most one file: the surer placement wins
    best: dict[int, tuple[float, int]] = {}
    for f, result in enumerate(results):
        for region in result.regions:
            for p in region.placed:
                if p.sid not in best or p.conf > best[p.sid][0]:
                    best[p.sid] = (p.conf, f)
    dropped = 0
    for f, result in enumerate(results):
        lost = {p.sid for region in result.regions for p in region.placed if best[p.sid][1] != f}
        dropped += len(lost)
        judge_file(result, lost, edition, params, readers[f])
        _finish_file(result, params)
    if dropped:
        warnings.append(f"{dropped} sentences were placed in more than one file and kept only in the surest")

    unread = _unread(results, edition)
    placed_ids = sorted(p.sid for r in results for p in r.placed)
    if placed_ids:
        inside = [(a, b) for a, b in unread if placed_ids[0] < a and b < placed_ids[-1]]
        if inside:
            warnings.append(f"text inside the recording's span was never read: {inside[:10]}")

    unread_ids = {sid for a, b in unread for sid in range(a, b + 1)}
    for result in results:
        for a, b, start, end in unplaced_holes(result.placed, params.match.hole_warn_ms, unread_ids):
            warnings.append(f"{result.name}: sentences {a}-{b} are not placed, in {(end - start) / 1000:.1f} s "
                            f"of audio at {start / 1000:.1f} s")

    order = _order(results)
    for result in results:
        starts = [min(r.pairs) for r in result.regions if r.accepted and r.pairs]
        if starts != sorted(starts):
            warnings.append(f"{result.name}: the file reads text out of book order")

    reasons = []
    for result in results:
        if result.state in ("not_matched", "partly_matched"):
            reasons.append(f"{result.name}: {result.state}: {result.detail}")
    if not any(r.state == "matched" for r in results):
        reasons.append("no audio file is matched")
    if not order["in_text_order"]:
        reasons.append("the audio files are not in text order: " + "; ".join(order["problems"]))

    return {
        "format": 1,
        "method": method,
        "edition": {"text_sha256": edition_data.get("text_sha256"), "importer": edition_data.get("importer")},
        "recording": {"librivox_id": recording.get("librivox_id")},
        "files": [_file_json(r, edition) for r in results],
        "unread": unread,
        "accepted": not reasons,
        "reasons": reasons,
        "warnings": warnings,
        "order": order,
    }


def unplaced_holes(placed: list[Placed], max_ms: int, unread: set[int] = frozenset()) -> list[tuple[int, int, int, int]]:
    """(first, last sentence, start, end ms) of each stretch of more than ``max_ms`` between two
    sentences placed one after the other in time whose text has unplaced sentences between them
    that were not found unread: read text nothing would highlight for that long."""
    out = []
    ordered = sorted(placed, key=lambda p: p.start)
    for p, q in zip(ordered, ordered[1:]):
        between = range(p.sid + 1, q.sid)
        if between and any(sid not in unread for sid in between) and q.start - p.end > max_ms:
            out.append((p.sid + 1, q.sid - 1, p.end, q.start))
    return out


def _unread(results: list[FileResult], edition: Edition) -> list[list[int]]:
    n = len(edition.sentences)
    read = [False] * n
    for result in results:
        for p in result.placed:
            read[p.sid] = True
        for region in result.regions:
            if not region.accepted:
                continue
            for a, b in region.covered:
                for sid in range(edition.word_sentence[a], edition.word_sentence[b] + 1):
                    read[sid] = True
    out = []
    sid = 0
    while sid < n:
        if not read[sid]:
            end = sid
            while end + 1 < n and not read[end + 1]:
                end += 1
            out.append([sid, end])
            sid = end + 1
        else:
            sid += 1
    return out


def _order(results: list[FileResult]) -> dict:
    located = [r for r in results if r.text_start is not None]
    problems = []
    for a, b in zip(located, located[1:]):
        if b.text_start < a.text_start:
            problems.append(f"{b.name} comes after {a.name} but its text comes before")
    text_order = [r.name for r in sorted(located, key=lambda r: r.text_start)]
    return {"in_text_order": not problems, "text_order": text_order, "problems": problems}


def _file_json(result: FileResult, edition: Edition) -> dict:
    ids = [p.sid for p in result.placed]
    regions = []
    for r in result.regions:
        sids = [p.sid for p in result.placed if any(p is q for q in r.placed)]
        paired = sorted(r.pairs)
        regions.append({
            "accepted": r.accepted,
            "first_sentence": min(sids) if sids else (edition.word_sentence[paired[0]] if paired else None),
            "last_sentence": max(sids) if sids else (edition.word_sentence[paired[-1]] if paired else None),
            "score": round(r.region.chain.score, 1),
            "runner_up": round(r.region.rival_score, 1),
            "match_rate": r.match_rate,
            "anchor_rate": r.anchor_rate,
        })
    return {
        "name": result.name,
        "sha1": result.sha1,
        "state": result.state,
        "span": {"first_sentence": min(ids), "last_sentence": max(ids)} if ids else None,
        "runner_up": result.runner_up,
        "sentences": [_sentence_json(p) for p in result.placed],
        "audio_without_text": result.gaps,
        "proposed_skips": result.skips,
        "detail": result.detail,
        "regions": regions,
        "stats": result.stats,
        **({"forced": result.forced} if result.forced is not None else {}),
    }


def _sentence_json(p: Placed) -> dict:
    out = {"id": p.sid, "start_ms": p.start, "end_ms": p.end, "conf": p.conf}
    if p.aligned is not None:
        out["aligned"] = p.aligned
    if p.read_words is not None:
        out["read_words"] = list(p.read_words)
    return out


# --- command line -----------------------------------------------------------------------------


def _gutenberg_id(*urls: str | None) -> int | None:
    for url in urls:
        if not url:
            continue
        found = re.search(r"/ebooks/(\d+)", url) or re.search(r"/epub/(\d+)/", url) or re.search(r"(\d+)(?!.*\d)", url)
        if found:
            return int(found.group(1))
    return None


def _read_json(path: Path) -> dict:
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        raise MatchError(f"missing file: {path}") from None


def _refiner(method: str, rec_dir: Path, source, device: str | None, cache: Path | None = None):
    """Method C's aligner, and the identity of its acoustic model; (None, None) otherwise."""
    if method != "C":
        return None, None
    from . import forced

    if source is None:
        if not forced.dependencies_available():
            raise MatchError("method C needs the optional dependencies: uv pip install -e '.[align]'")
        try:
            source = forced.AudioSource(rec_dir / "audio", forced.Emitter(device=device), cache_dir=cache)
        except forced.ForcedError as error:
            raise MatchError(str(error)) from None
    return forced.Refiner(source), source.identity()


def run(librivox_id: str, method: str, recognition: str, edition_path: Path | None = None,
        gutenberg_id: int | None = None, out: Path | None = None, name: str | None = None,
        source=None, device: str | None = None, emissions_cache: Path | None = None,
        first: str | None = None, partial: bool = False) -> Path:
    """Write a timing file. For method C, ``source`` gives the frame log-probabilities of each
    audio file (by default the pinned acoustic model run on the decoded audio, kept in
    ``emissions_cache`` when one is given)."""
    rec_dir = paths.recording_dir(librivox_id)
    recording = _read_json(rec_dir / "recording.json")
    left_out = len(recording.get("not_fetched") or [])
    if recording.get("partial") and not partial:
        raise MatchError(f"recording.json was fetched in part (fetch recording --first-file; {left_out} audio "
                         "files not fetched): fetch the whole recording, or give --partial to match the files there")
    if gutenberg_id is None and edition_path is None:
        gutenberg_id = _gutenberg_id(recording.get("url_text_source"))
        if gutenberg_id is None:
            raise MatchError("recording.json names no Project Gutenberg text; give --edition or --gutenberg-id")
    if edition_path is None:
        edition_path = paths.text_dir(gutenberg_id) / "edition.json"
    edition = _read_json(edition_path)
    if gutenberg_id is None:
        gutenberg_id = _gutenberg_id(edition.get("source", {}).get("url"))

    recognitions = []
    engines = []
    for entry in recording["files"]:
        path = rec_dir / "recognition" / f"{Path(entry['name']).stem}.{recognition}.json"
        data = _read_json(path)
        sha1 = data.get("audio", {}).get("sha1")
        if sha1 and entry.get("sha1") and sha1 != entry["sha1"]:
            raise MatchError(f"{path}: made from audio {sha1}, but recording.json has {entry['sha1']}")
        recognitions.append(data)
        engine = data.get("engine")
        if engine not in engines:
            engines.append(engine)

    params = Params()
    refiner, model = _refiner(method, rec_dir, source, device, emissions_cache)
    started = time.monotonic()
    try:
        timing = match_recording(recording, recognitions, edition, method, params, refine=refiner, first=first)
    except Exception as error:
        if type(error).__name__ in ("ForcedError", "AudioError"):
            raise MatchError(str(error)) from None
        raise
    timing["edition"]["gutenberg_id"] = gutenberg_id
    if recording.get("partial"):
        # matched only because asked: the files there are not the recording
        timing["partial"] = True
        timing["accepted"] = False
        timing["reasons"].append(f"the recording was fetched in part: {left_out} audio files were not fetched "
                                 "and are not in this timing")
    timing["recording"]["librivox_id"] = recording.get("librivox_id", librivox_id)
    config = {
        "tool": "libretto_tools.match",
        "version": VERSION,
        "recognition": recognition,
        "engines": engines,
        "params": params.as_dict(),
    }
    extra = {}
    if refiner is not None:
        from . import forced

        passes = sorted({first_pass(method, r.get("segments") or [], first) for r in recognitions})
        config["aligner"] = {"module": "libretto_tools.forced", "model": model, "first_pass": passes,
                             "params": forced.params_dict(refiner.params)}
        audio_s = sum(int(e.get("duration_ms") or 0) for e in recording["files"]) / 1000
        seconds = {k: round(v, 1) for k, v in getattr(refiner.source, "seconds", {}).items()}
        extra["run"] = {"seconds": round(time.monotonic() - started, 1), "align_seconds": round(refiner.seconds_aligning, 1),
                        **{f"{k}_seconds": v for k, v in seconds.items()}, "audio_seconds": round(audio_s, 1)}
    timing = {
        "format": 1,
        "method": method,
        "config": config,
        **{k: v for k, v in timing.items() if k not in ("format", "method")},
        **extra,
    }
    if out is None:
        out = rec_dir / "timing" / f"{name or f'{recognition}-{method}'}.json"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(timing, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    return out


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.match", description=__doc__.split("\n")[0])
    parser.add_argument("librivox_id")
    parser.add_argument("--method", choices=["A", "B", "C"], required=True)
    parser.add_argument("--recognition", required=True, help="the recognition <config> to read")
    parser.add_argument("--edition", type=Path, help="edition.json to use instead of the recording's own text")
    parser.add_argument("--gutenberg-id", type=int)
    parser.add_argument("--out", type=Path, help="where to write the timing file")
    parser.add_argument("--name", help="timing <config> name; default <recognition>-<method>")
    parser.add_argument("--device", help="method C: torch device for the acoustic model (default cuda if available)")
    parser.add_argument("--partial", action="store_true",
                        help="match a recording fetched in part (fetch --first-file); it is never accepted")
    parser.add_argument("--first-pass", choices=["A", "B"],
                        help="method C: the pass it starts from (default B when the recognition has token times)")
    parser.add_argument("--emissions-cache", nargs="?", type=Path, const=True, default=None, metavar="DIR",
                        help="method C: keep the acoustic model's output per audio file (default cache/emissions/)")
    args = parser.parse_args(argv)
    cache = args.emissions_cache
    if cache is True:
        from . import forced

        cache = forced.default_cache_dir()
    try:
        out = run(args.librivox_id, args.method, args.recognition, args.edition, args.gutenberg_id, args.out, args.name,
                  device=args.device, emissions_cache=cache, first=args.first_pass, partial=args.partial)
    except MatchError as error:
        print(f"match: {error}", file=sys.stderr)
        return 2
    with open(out, encoding="utf-8") as handle:
        timing = json.load(handle)
    states = ", ".join(f"{f['name']}: {f['state']}" for f in timing["files"])
    print(f"wrote {out}\naccepted: {timing['accepted']}\n{states}")
    for reason in timing["reasons"]:
        print(f"  reason: {reason}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
