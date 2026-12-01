"""The labelling tool's logic: what to ask, where to start playing, and the labels file.

The labels are the truth every matching method is scored against (proposal, section 11), so
nothing here may lean on a method. The only inputs are the edition, recording.json and the
listener's own answers. This module never opens anything a method wrote.

The seeded choices are written as rules that can be redone by hand or in any language:

- Main list: every sentence strictly between the labelled first and last sentence of a file
  (the boundary sentences themselves are left out), ordered by the SHA-256 hex digest of
  ``libretto-labels/<librivox_id>/main/<seed>/<sentence id>``.
- Passage: for each file whose labelled first and last starts are at least five minutes
  apart, every whole second from the first start up to five minutes before the last start is
  a candidate start. The candidates of all files are put in file order and the one at
  ``int(sha256("libretto-labels/<librivox_id>/passage/<seed>")) % count`` is taken. If no file
  has five minutes, the passage is the file with the longest labelled stretch, from its first
  start for five minutes or to the end of the file.
- Repeats: of the answers in force (the last answer to each question, no-highlight stretches
  left out), a tenth rounded up, the ones whose SHA-256 hex digest of
  ``libretto-labels/<librivox_id>/repeat/<seed>/<item index>`` is lowest, in that order.
- Starting point: a sentence's place by word count between the two nearest sentences of its
  file the listener has marked (the first, the last, the middle and the main-list answers, in
  text order; a main-list answer only where it fits between its neighbours in time), turned
  into a time between their marked starts. In the repeats only the first and last are used,
  so that the starting point cannot lead back to the answer being repeated.
"""
from __future__ import annotations

import hashlib
import json
import math
import os
import re
import tempfile
import threading
from datetime import datetime, timedelta, timezone
from pathlib import Path

from .label_ids import LabelMapError, map_labels, stamp
from .testset import gutenberg_number

FORMAT = 1
TOOL = "libretto_tools.web 0.1.0"
MAIN_NEEDED = 30
MIDDLE_MIN_MS = 10 * 60_000
PASSAGE_MS = 5 * 60_000
REPEAT_WAIT = timedelta(days=7)
REPEAT_SHARE = 10  # one in ten

KINDS = ("file_first", "file_last", "file_middle", "main", "passage", "no_highlight")
BOUNDARY_KINDS = ("file_first", "file_last")
PASS_STATUSES = ("not_read_aloud", "cannot_tell", "not_found")
STATUSES_BY_KIND = {
    "file_first": ("marked", "no_book_text", "cannot_tell"),
    "file_last": ("marked", "no_book_text", "cannot_tell"),
    "file_middle": ("marked",) + PASS_STATUSES,
    "main": ("marked",) + PASS_STATUSES,
    "passage": ("marked",) + PASS_STATUSES,
    "no_highlight": ("marked",),
}
_ID = re.compile(r"^[A-Za-z0-9_-]{1,64}$")


class LabelError(ValueError):
    """An answer or a step the labels cannot take, with a message for the listener."""


def _now() -> datetime:
    return datetime.now(timezone.utc)


def _iso(moment: datetime) -> str:
    return moment.astimezone(timezone.utc).replace(microsecond=0).isoformat()


def _digest(*parts) -> str:
    return hashlib.sha256("/".join(str(p) for p in ("libretto-labels",) + parts).encode()).hexdigest()


def valid_id(value) -> bool:
    return isinstance(value, (str, int)) and bool(_ID.match(str(value)))


# --- the book: edition and recording ----------------------------------------------------------


class Book:
    """One recording and the edition it is labelled against."""

    def __init__(self, edition: dict, recording: dict):
        self.edition = edition
        self.recording = recording
        self.librivox_id = recording["librivox_id"]
        self.files = [{"name": f["name"], "duration_ms": int(f["duration_ms"]),
                       "section_title": f.get("section_title", "")} for f in recording["files"]]
        self.sentences = edition["sentences"]
        self._file_index = {f["name"]: i for i, f in enumerate(self.files)}

    @classmethod
    def load(cls, data_dir: Path, librivox_id, gutenberg_id=None) -> "Book":
        if not valid_id(librivox_id):
            raise LabelError("not a recording identifier")
        recording_path = Path(data_dir) / "recordings" / str(librivox_id) / "recording.json"
        recording = json.loads(recording_path.read_text(encoding="utf-8"))
        gutenberg_id = gutenberg_id or edition_id_of(recording)
        if gutenberg_id is None:
            raise LabelError("recording.json does not say which Project Gutenberg text it reads")
        edition_path = Path(data_dir) / "texts" / str(gutenberg_id) / "edition.json"
        edition = json.loads(edition_path.read_text(encoding="utf-8"))
        return cls(edition, recording)

    def file_index(self, name) -> int:
        if name not in self._file_index:
            raise LabelError(f"no audio file called {name!r} in this recording")
        return self._file_index[name]

    def check_sentence(self, sentence) -> int:
        if not isinstance(sentence, int) or isinstance(sentence, bool) or not (
                0 <= sentence < len(self.sentences)):
            raise LabelError("no such sentence")
        return sentence


def edition_id_of(recording: dict):
    """The Project Gutenberg number in recording.json's url_text_source, or None."""
    return gutenberg_number(recording.get("url_text_source") or "")


# --- the labels file ------------------------------------------------------------------------


def new_labels(book: Book, seed) -> dict:
    if isinstance(seed, bool) or not isinstance(seed, (int, str)) or str(seed).strip() == "":
        raise LabelError("the seed must be a number or a word written down in advance")
    return {
        "format": FORMAT,
        "tool": TOOL,
        "librivox_id": book.librivox_id,
        "text_sha256": book.edition["text_sha256"],
        "importer": book.edition.get("importer"),
        "seed": seed,
        "main_order": None,
        "passage": None,
        "items": [],
    }


def save_labels(path: Path, labels: dict) -> None:
    """Write the labels atomically: a temporary file in the same directory, then a rename."""
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    handle, temporary = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=path.parent)
    try:
        with os.fdopen(handle, "w", encoding="utf-8") as out:
            json.dump(labels, out, ensure_ascii=False, indent=1)
            out.write("\n")
            out.flush()
            os.fsync(out.fileno())
        os.replace(temporary, path)
    except BaseException:
        try:
            os.unlink(temporary)
        except FileNotFoundError:
            pass
        raise


def load_labels(path: Path) -> dict | None:
    path = Path(path)
    if not path.exists():
        return None
    return json.loads(path.read_text(encoding="utf-8"))


class LabelStore:
    """labels/<librivox_id>.json for one book. Every change is saved before it is answered."""

    _locks: dict[str, threading.Lock] = {}

    def __init__(self, data_dir: Path, book: Book):
        self.book = book
        self.data_dir = Path(data_dir)
        self.path = Path(data_dir) / "labels" / f"{book.librivox_id}.json"
        self.lock = LabelStore._locks.setdefault(str(self.path), threading.Lock())
        self.remap = None  # what carrying the labels to this edition's importer did, if anything

    def load(self) -> dict | None:
        """The labels, on this edition's sentence identifiers (label_ids): labels made with another
        importer version are carried over by their sentences' start offsets."""
        labels = load_labels(self.path)
        if labels is None:
            return None
        if labels.get("format") != FORMAT:
            raise LabelError(f"{self.path.name} has an unknown format")
        if labels.get("text_sha256") != self.book.edition["text_sha256"]:
            raise LabelError(f"{self.path.name} was made for a different version of the text; "
                             "it cannot be continued with this edition")
        try:
            labels, report = map_labels(labels, self.book.edition)
        except LabelMapError as error:
            raise LabelError(str(error)) from None
        if report["remapped"]:
            self.remap = report
            if labels.get("main_order") is not None:
                force = answers_in_force(labels)
                for lost in report["unmapped"]:
                    if lost["kind"] in BOUNDARY_KINDS and (lost["kind"], lost["file"]) not in force:
                        which = "first" if lost["kind"] == "file_first" else "last"
                        raise LabelError(
                            f"The {which} sentence labelled in {lost['file']} starts no sentence with importer "
                            f"{report['to']}, and the main list was drawn from it, so these labels cannot be "
                            "continued. They can still be scored; to go on labelling, start a new labels file.")
        return labels

    def save(self, labels: dict) -> None:
        save_labels(self.path, stamp(labels, self.book.edition))

    def guard(self, **seed) -> None:
        """Refuse to write labels for a work of a Phase 0 test run before its batch is sealed, or
        with another seed than the run fixed (``testrun.label_guard``). A recording that belongs to
        no run, such as the pilot, is not held up."""
        from .testrun import label_guard

        why = label_guard(self.data_dir, self.book.librivox_id, **seed)
        if why:
            raise LabelError(why)

    def _change(self, action):
        with self.lock:
            self.guard()
            labels = self.load()
            if labels is None:
                raise LabelError("labelling has not been started for this recording")
            result = action(labels)
            self.save(labels)
            return labels, result

    def start(self, seed, now=None) -> dict:
        with self.lock:
            self.guard(seed=seed)
            labels = self.load()
            if labels is not None:
                if labels["seed"] != seed:
                    raise LabelError("labelling was already started with another seed")
                return labels
            labels = new_labels(self.book, seed)
            labels["started_at"] = _iso(now or _now())
            self.save(labels)
            return labels

    def answer(self, answer: dict, now=None) -> dict:
        return self._change(lambda labels: add_answer(self.book, labels, answer, now))[0]

    def begin_main(self) -> dict:
        return self._change(lambda labels: begin_main(self.book, labels))[0]

    def begin_passage(self) -> dict:
        return self._change(lambda labels: begin_passage(self.book, labels))[0]

    def finish_passage(self, now=None) -> dict:
        return self._change(lambda labels: finish_passage(self.book, labels, now))[0]

    def begin_repeats(self, now=None, force=False) -> dict:
        return self._change(lambda labels: begin_repeats(self.book, labels, now, force))[0]


# --- answers in force -----------------------------------------------------------------------


def _question(item: dict):
    """What an answer answers. A later answer to the same question replaces an earlier one."""
    kind = item["kind"]
    if kind in BOUNDARY_KINDS or kind == "file_middle":
        return (kind, item["file"])
    if kind in ("main", "passage"):
        return (kind, item["sentence"])
    return None  # no_highlight: each stretch stands alone


def answers_in_force(labels: dict) -> dict:
    """{question: item index} of the last first-time answer to each question."""
    result = {}
    for index, item in enumerate(labels["items"]):
        if item.get("repeat_of") is not None or item.get("unmapped"):
            continue  # an unmapped label answers nothing on this edition (label_ids)
        key = _question(item)
        if key is not None:
            result[key] = index
    return result


def _answer(labels, key):
    index = answers_in_force(labels).get(key)
    return None if index is None else labels["items"][index]


# --- boundaries -------------------------------------------------------------------------------


def middle_sentence(book: Book, first: dict, last: dict) -> int | None:
    """The sentence holding the word half way between a file's first and last sentence."""
    if not (first and last and first["status"] == "marked" and last["status"] == "marked"):
        return None
    lo = book.sentences[first["sentence"]]["first_word"]
    hi = book.sentences[last["sentence"]]["last_word"]
    if hi < lo:
        return None
    return book.edition["words"][(lo + hi) // 2]["sentence"]


def boundaries(book: Book, labels: dict) -> list[dict]:
    out = []
    for index, file in enumerate(book.files):
        name = file["name"]
        first = _answer(labels, ("file_first", name))
        last = _answer(labels, ("file_last", name))
        middle = _answer(labels, ("file_middle", name))
        no_text = bool(first and first["status"] == "no_book_text") or bool(
            last and last["status"] == "no_book_text")
        needs_middle = file["duration_ms"] > MIDDLE_MIN_MS and not no_text
        middle_id = middle_sentence(book, first, last) if needs_middle else None
        done = bool(first and last) and (not needs_middle or middle_id is None or middle is not None)
        out.append({
            "file": name, "index": index,
            "first": _brief(first), "last": _brief(last), "middle": _brief(middle),
            "needs_middle": needs_middle, "middle_sentence": middle_id,
            "no_book_text": no_text, "done": done,
        })
    return out


def _brief(item):
    if item is None:
        return None
    return {"sentence": item["sentence"], "status": item["status"], "time_ms": item["time_ms"]}


def _ranges(book: Book, labels: dict):
    """(file index, first sentence, last sentence, first ms, last ms) of each fully marked file."""
    out = []
    for entry in boundaries(book, labels):
        first, last = entry["first"], entry["last"]
        if first and last and first["status"] == "marked" and last["status"] == "marked" \
                and first["sentence"] <= last["sentence"]:
            out.append((entry["index"], first["sentence"], last["sentence"],
                        first["time_ms"], last["time_ms"]))
    return out


def boundaries_done(book: Book, labels: dict) -> bool:
    return all(entry["done"] for entry in boundaries(book, labels))


# --- the starting point -------------------------------------------------------------------


def default_file(book: Book, labels: dict, sentence: int) -> int | None:
    """The first file whose labelled text holds the sentence, or None."""
    for file_index, lo, hi, _, _ in _ranges(book, labels):
        if lo <= sentence <= hi:
            return file_index
    return None


ANCHOR_KINDS = ("file_middle", "main")


def _anchors(book: Book, labels: dict, file_index: int, w0: int, w1: int, t0: int, t1: int,
             leave_out=None) -> list[tuple[int, int]]:
    """(first word, time) of the listener's own marked sentences in a file, the first and last
    included, in text order. The middle comes first, then each main-list answer in text order,
    each used only where it lies strictly between its neighbours in both words and time."""
    name = book.files[file_index]["name"]
    points = {kind: [] for kind in ANCHOR_KINDS}
    for (kind, _), index in answers_in_force(labels).items():
        item = labels["items"][index]
        if kind not in ANCHOR_KINDS or item["file"] != name or item["status"] != "marked":
            continue
        if item["sentence"] == leave_out:
            continue
        points[kind].append((book.sentences[item["sentence"]]["first_word"], item["time_ms"]))
    kept = [(w0, t0), (w1, t1)]
    for kind in ANCHOR_KINDS:
        for w, t in sorted(points[kind]):
            if not w0 < w < w1:
                continue
            k = next(i for i, p in enumerate(kept) if p[0] >= w)
            if kept[k - 1][0] < w < kept[k][0] and kept[k - 1][1] < t < kept[k][1]:
                kept.insert(k, (w, t))
    return kept


def estimate_start(book: Book, labels: dict, sentence: int, file_index: int,
                   own_answers: bool = True) -> int:
    """Where to start playing ``sentence`` in file ``file_index``, worked out from the text and
    the listener's own answers only.

    Before the file has a labelled first sentence: its beginning. With only the first: there.
    With both: the sentence's place by word count between the two nearest of the listener's
    marked sentences of the file around it (the first, the last, the middle and the main-list
    answers), as a time between their starts, kept inside the file. Outside the first and last
    it goes on along the line from the first to the last. With ``own_answers`` false (the
    repeats, which must not lead back to the first answer) only the first and last are used.
    """
    book.check_sentence(sentence)
    name = book.files[file_index]["name"]
    duration = book.files[file_index]["duration_ms"]
    first = _answer(labels, ("file_first", name))
    last = _answer(labels, ("file_last", name))
    if not first or first["status"] != "marked":
        return 0
    if not last or last["status"] != "marked":
        return first["time_ms"]
    w0 = book.sentences[first["sentence"]]["first_word"]
    w1 = book.sentences[last["sentence"]]["first_word"]
    w = book.sentences[sentence]["first_word"]
    t0, t1 = first["time_ms"], last["time_ms"]
    if w1 <= w0:
        return t0
    points = [(w0, t0), (w1, t1)]
    if own_answers and w0 < w < w1:
        points = _anchors(book, labels, file_index, w0, w1, t0, t1, leave_out=sentence)
    (wa, ta), (wb, tb) = points[0], points[-1]
    for left, right in zip(points, points[1:]):
        if left[0] <= w <= right[0]:
            (wa, ta), (wb, tb) = left, right
            break
    estimate = round(ta + (w - wa) / (wb - wa) * (tb - ta))
    return max(0, min(duration, estimate))


# --- the main list ------------------------------------------------------------------------


def main_pool(book: Book, labels: dict) -> list[int]:
    pool = set()
    for _, lo, hi, _, _ in _ranges(book, labels):
        pool.update(range(lo + 1, hi))
    for _, lo, hi, _, _ in _ranges(book, labels):
        pool.discard(lo)
        pool.discard(hi)
    return sorted(pool)


def make_main_order(book: Book, labels: dict) -> list[int]:
    lid, seed = labels["librivox_id"], labels["seed"]
    return sorted(main_pool(book, labels), key=lambda s: _digest(lid, "main", seed, s))


def begin_main(book: Book, labels: dict) -> None:
    if labels["main_order"] is not None:
        return
    if not boundaries_done(book, labels):
        raise LabelError("first finish the file boundaries")
    labels["main_order"] = make_main_order(book, labels)


def _main_progress(labels: dict):
    """(position of the first unanswered sentence or None, marked, passed)."""
    order = labels["main_order"] or []
    force = answers_in_force(labels)
    marked = passed = 0
    position = None
    for k, sentence in enumerate(order):
        index = force.get(("main", sentence))
        if index is None:
            if position is None and marked < MAIN_NEEDED:
                position = k
            continue
        if labels["items"][index]["status"] == "marked":
            marked += 1
        else:
            passed += 1
    if marked >= MAIN_NEEDED:
        position = None
    return position, marked, passed


def main_done(labels: dict) -> bool:
    return labels["main_order"] is not None and _main_progress(labels)[0] is None


# --- the passage ----------------------------------------------------------------------------


def choose_passage(book: Book, labels: dict) -> dict:
    ranges = _ranges(book, labels)
    if not ranges:
        raise LabelError("no file has a labelled first and last sentence")
    candidates = []  # (file index, first start, count)
    for file_index, _, _, t0, t1 in ranges:
        if t1 - t0 >= PASSAGE_MS:
            candidates.append((file_index, t0, (t1 - t0 - PASSAGE_MS) // 1000 + 1))
    if candidates:
        total = sum(c for _, _, c in candidates)
        pick = int(_digest(labels["librivox_id"], "passage", labels["seed"]), 16) % total
        for file_index, t0, count in candidates:
            if pick < count:
                start = t0 + pick * 1000
                return {"file": book.files[file_index]["name"], "start_ms": start,
                        "end_ms": start + PASSAGE_MS}
            pick -= count
    file_index, _, _, t0, _ = max(ranges, key=lambda r: (r[4] - r[3], -r[0]))
    end = min(t0 + PASSAGE_MS, book.files[file_index]["duration_ms"])
    return {"file": book.files[file_index]["name"], "start_ms": t0, "end_ms": end}


def begin_passage(book: Book, labels: dict) -> None:
    if labels["passage"] is not None:
        return
    if not main_done(labels):
        raise LabelError("first finish the main list")
    labels["passage"] = choose_passage(book, labels)


def finish_passage(book: Book, labels: dict, now=None) -> None:
    if labels["passage"] is None:
        raise LabelError("the passage has not been started")
    labels["passage_done_at"] = _iso(now or _now())


def passage_sentences(book: Book, labels: dict, margin_ms: int = 30_000) -> list[int]:
    """The sentences to list for the passage: those whose estimated start falls in it, with a
    margin on each side and three more sentences before and after."""
    passage = labels["passage"]
    file_index = book.file_index(passage["file"])
    ids = []
    for f, lo, hi, _, _ in _ranges(book, labels):
        if f != file_index:
            continue
        for s in range(lo, hi + 1):
            t = estimate_start(book, labels, s, file_index)
            if passage["start_ms"] - margin_ms <= t <= passage["end_ms"] + margin_ms:
                ids.append(s)
    if not ids:
        return []
    lo, hi = max(0, ids[0] - 3), min(len(book.sentences) - 1, ids[-1] + 3)
    return list(range(lo, hi + 1))


def passage_start_sentence(book: Book, labels: dict) -> int | None:
    """The sentence estimated to be in progress when the passage begins (from the text only)."""
    passage = labels["passage"]
    file_index = book.file_index(passage["file"])
    best = None
    for f, lo, hi, _, _ in _ranges(book, labels):
        if f != file_index:
            continue
        for s in range(lo, hi + 1):
            if estimate_start(book, labels, s, file_index) <= passage["start_ms"]:
                best = s
        if best is None:
            best = lo
    return best


# --- repeats --------------------------------------------------------------------------------


def repeat_pool(labels: dict) -> list[int]:
    return sorted(i for key, i in answers_in_force(labels).items())


def repeat_sample(labels: dict) -> list[int]:
    pool = repeat_pool(labels)
    count = math.ceil(len(pool) / REPEAT_SHARE)
    lid, seed = labels["librivox_id"], labels["seed"]
    return sorted(pool, key=lambda i: _digest(lid, "repeat", seed, i))[:count]


def repeats_available_at(labels: dict) -> datetime | None:
    times = [datetime.fromisoformat(i["at"]) for i in labels["items"] if i.get("repeat_of") is None]
    return max(times) + REPEAT_WAIT if times else None


def begin_repeats(book: Book, labels: dict, now=None, force=False) -> None:
    if labels.get("repeat_order") is not None:
        return
    if not labels.get("passage_done_at"):
        raise LabelError("first finish the passage")
    now = now or _now()
    available = repeats_available_at(labels)
    early = available is not None and now < available
    if early and not force:
        raise LabelError(f"the repeats are meant for a week after the last answer, from "
                         f"{_iso(available)}")
    labels["repeat_order"] = repeat_sample(labels)
    labels["repeats_started_at"] = _iso(now)
    labels["repeats_early"] = early


def _repeat_progress(labels: dict):
    order = labels.get("repeat_order")
    if order is None:
        return None, 0
    answered = {i["repeat_of"] for i in labels["items"] if i.get("repeat_of") is not None}
    remaining = [i for i in order if i not in answered and not labels["items"][i].get("unmapped")]
    return (remaining[0] if remaining else None), len(order) - len(remaining)


# --- adding an answer -----------------------------------------------------------------------


def _int_or_none(value, what):
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, (int, float)) or value != int(value):
        raise LabelError(f"{what} must be whole milliseconds")
    return int(value)


def add_answer(book: Book, labels: dict, answer: dict, now=None) -> int:
    """Check one answer and append it to the labels. Returns its index."""
    kind = answer.get("kind")
    if kind not in KINDS:
        raise LabelError("unknown kind of answer")
    status = answer.get("status", "marked")
    if status not in STATUSES_BY_KIND[kind]:
        raise LabelError(f"{status!r} is not an answer for {kind}")
    file_index = book.file_index(answer.get("file"))
    duration = book.files[file_index]["duration_ms"]
    time_ms = _int_or_none(answer.get("time_ms"), "the time")
    end_ms = _int_or_none(answer.get("end_ms"), "the end time")
    sentence = answer.get("sentence")
    repeat_of = answer.get("repeat_of")

    if status == "marked":
        if time_ms is None or not 0 <= time_ms <= duration:
            raise LabelError("a marked answer needs a time inside the audio file")
    else:
        time_ms = None
    if kind == "no_highlight":
        if end_ms is None or not time_ms < end_ms <= duration:
            raise LabelError("a stretch needs an end after its start, inside the file")
        sentence = None
    else:
        end_ms = None
    if status == "no_book_text":
        sentence = None
    elif kind != "no_highlight":
        book.check_sentence(sentence)

    if repeat_of is not None:
        _check_repeat(labels, kind, answer.get("file"), sentence, repeat_of)
    else:
        if labels.get("repeat_order") is not None:
            raise LabelError("the repeats have begun; earlier answers can no longer change")
        _check_stage(book, labels, kind, answer.get("file"), sentence)

    item = {"kind": kind, "file": answer["file"], "sentence": sentence, "status": status,
            "time_ms": time_ms, "end_ms": end_ms, "at": _iso(now or _now()),
            "repeat_of": repeat_of}
    spent = answer.get("spent_ms")
    if isinstance(spent, (int, float)) and not isinstance(spent, bool) and spent >= 0:
        item["spent_ms"] = int(spent)
    labels["items"].append(item)
    return len(labels["items"]) - 1


def _check_stage(book, labels, kind, file, sentence):
    if kind in BOUNDARY_KINDS:
        if labels["main_order"] is not None:
            raise LabelError("the file boundaries are fixed once the main list is made, because "
                             "the list is drawn from them")
        return
    if kind == "file_middle":
        entry = boundaries(book, labels)[book.file_index(file)]
        if not entry["needs_middle"] or entry["middle_sentence"] is None:
            raise LabelError("first mark the first and last sentence of this file")
        if sentence != entry["middle_sentence"]:
            raise LabelError("that is not this file's middle sentence")
        return
    if kind == "main":
        order = labels["main_order"]
        if order is None:
            raise LabelError("the main list has not been made yet")
        if sentence not in order:
            raise LabelError("that sentence is not on the main list")
        position, _, _ = _main_progress(labels)
        answered = ("main", sentence) in answers_in_force(labels)
        if not answered and (position is None or order[position] != sentence):
            raise LabelError("the main list is answered in its order, one sentence at a time")
        return
    # passage and no_highlight
    passage = labels["passage"]
    if passage is None:
        raise LabelError("the passage has not been started")
    if file != passage["file"]:
        raise LabelError("that is not the passage's audio file")


def _check_repeat(labels, kind, file, sentence, repeat_of):
    order = labels.get("repeat_order")
    if order is None or repeat_of not in order:
        raise LabelError("that is not one of the repeats")
    original = labels["items"][repeat_of]
    if original.get("unmapped"):
        raise LabelError("that label starts no sentence of this edition, so it cannot be repeated")
    if kind != original["kind"] or file != original["file"]:
        raise LabelError("a repeat answers the same question as the original")
    if kind not in BOUNDARY_KINDS and sentence != original["sentence"]:
        raise LabelError("a repeat answers the same question as the original")


# --- what the page needs ------------------------------------------------------------------


def page_state(book: Book, labels: dict | None, now=None) -> dict:
    """Everything the labelling page shows, worked out here so the rules can be tested."""
    now = now or _now()
    state = {
        "librivox_id": book.librivox_id,
        "title": book.recording.get("title", ""),
        "text_sha256": book.edition["text_sha256"],
        "files": [dict(f, index=i, url=f"/audio/{book.librivox_id}/{_quote(f['name'])}")
                  for i, f in enumerate(book.files)],
        "has_labels": labels is not None,
        "needed": MAIN_NEEDED,
    }
    if labels is None:
        state["stage"] = "start"
        return state
    bounds = boundaries(book, labels)
    position, marked, passed = _main_progress(labels)
    order = labels["main_order"]
    repeating = labels.get("repeat_order") is not None
    state.update(seed=labels["seed"], boundaries=bounds,
                 boundaries_done=all(b["done"] for b in bounds),
                 boundaries_locked=order is not None)

    main = {"made": order is not None, "marked": marked, "passed": passed,
            "needed": MAIN_NEEDED, "length": len(order or []),
            "done": order is not None and position is None, "position": position,
            "current": None}
    if order is not None and position is not None:
        main["current"] = _sentence_question(book, labels, order[position])
    if order is not None and not repeating:
        force = answers_in_force(labels)
        history = []
        for sentence in order:
            index = force.get(("main", sentence))
            if index is None:
                break
            item = labels["items"][index]
            history.append({"sentence": sentence, "file": item["file"], "status": item["status"],
                            "time_ms": item["time_ms"]})
        main["history"] = history
        main["exhausted"] = position is None and marked < MAIN_NEEDED
    state["main"] = main

    passage = labels["passage"]
    if passage is not None:
        p = dict(passage, done=bool(labels.get("passage_done_at")),
                 sentences=passage_sentences(book, labels),
                 start_sentence=passage_start_sentence(book, labels))
        if not repeating:
            force = answers_in_force(labels)
            p["answers"] = {str(s): _brief(labels["items"][i]) for (k, s), i in force.items()
                            if k == "passage"}
            p["no_highlight"] = [{"index": i, "time_ms": it["time_ms"], "end_ms": it["end_ms"]}
                                 for i, it in enumerate(labels["items"])
                                 if it["kind"] == "no_highlight" and it["repeat_of"] is None]
        state["passage"] = p
    else:
        state["passage"] = None

    available = repeats_available_at(labels)
    current, answered = _repeat_progress(labels)
    repeats = {"started": repeating, "total": len(labels.get("repeat_order") or []),
               "answered": answered, "current": None,
               "available_at": _iso(available) if available else None,
               "wait_over": available is not None and now >= available,
               "early": labels.get("repeats_early", False)}
    if current is not None:
        original = labels["items"][current]
        if original["kind"] in BOUNDARY_KINDS:
            question = {"sentence": None, "file": original["file"], "start_ms": 0}
        else:
            question = _sentence_question(book, labels, original["sentence"],
                                          book.file_index(original["file"]), own_answers=False)
        question.update(index=current, kind=original["kind"])
        repeats["current"] = question
    state["repeats"] = repeats

    if repeating:
        for entry in bounds:
            entry["first"] = entry["last"] = entry["middle"] = None
        state["stage"] = "repeats" if current is not None else "finished"
    elif not state["boundaries_done"] or order is None:
        state["stage"] = "boundaries" if not state["boundaries_done"] else "main"
    elif not main["done"]:
        state["stage"] = "main"
    elif passage is None or not labels.get("passage_done_at"):
        state["stage"] = "passage"
    else:
        state["stage"] = "repeats"
    return state


def _sentence_question(book, labels, sentence, file_index=None, own_answers=True) -> dict:
    if file_index is None:
        file_index = default_file(book, labels, sentence)
    if file_index is None:
        file_index = 0
    return {"sentence": sentence, "file": book.files[file_index]["name"],
            "start_ms": estimate_start(book, labels, sentence, file_index, own_answers)}


def _quote(name: str) -> str:
    from urllib.parse import quote

    return quote(name, safe="")


def edition_for_page(book: Book) -> dict:
    """The parts of the edition the page shows. Words are left out: the page does not need
    them and they are most of the file."""
    e = book.edition
    return {"text": e["text"], "blocks": e["blocks"], "chapters": e["chapters"],
            "sentences": [{"start": s["start"], "end": s["end"], "block": s["block"],
                           "words": s["last_word"] - s["first_word"] + 1}
                          for s in e["sentences"]]}
