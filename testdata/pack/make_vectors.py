"""Writes the shared prepared-edition test vectors of testdata/pack/.

    PYTHONPATH=tools python testdata/pack/make_vectors.py

Each vector is a small pack written for the purpose: `valid.json` is built by the Python tools'
own `build_pack` from a made-up edition of a few sentences of *Alice's Adventures in Wonderland*
(public domain), and every other vector changes it in one way. `expected.json` says, for each
vector, whether the validator is given `allow_unreviewed` and which problems it must report, by
code. The Kotlin validator (core's PackVectorsTest) and the Python one
(tools/tests/test_pack_vectors.py) are both held to these answers. Rerunning this script
rewrites every file; the vectors are committed, so a change shows in review.
"""
from __future__ import annotations

import copy
import hashlib
import json
from pathlib import Path

from libretto_tools.pack import build_pack

HERE = Path(__file__).resolve().parent

# Blocks of the edition: (kind, chapter, sentences). The edition has front matter before its two
# chapters and "THE END" after them, so the pack includes only the middle, starting at an offset
# past a character outside the Basic Multilingual Plane (offsets count UTF-16 code units).
BLOCKS = [
    ("heading", None, ["ALICE’S ADVENTURES IN WONDERLAND"]),
    ("other", None, ["Contents 𝔄"]),
    ("other", None, ["CHAPTER I. Down the Rabbit-Hole"]),
    ("other", None, ["CHAPTER II. The Pool of Tears"]),
    ("heading", 0, ["CHAPTER I. Down the Rabbit-Hole"]),
    ("paragraph", 0, [
        "Alice was beginning to get very tired of sitting by her sister on the bank, and of having nothing "
        "to do: once or twice she had peeped into the book her sister was reading, but it had no pictures "
        "or conversations in it, “and what is the use of a book,” thought Alice “without pictures or "
        "conversations?”",
    ]),
    ("paragraph", 0, [
        "So she was considering in her own mind (as well as she could, for the hot day made her feel very "
        "sleepy and stupid), whether the pleasure of making a daisy-chain would be worth the trouble of "
        "getting up and picking the daisies, when suddenly a White Rabbit with pink eyes ran close by her.",
        "There was nothing so very remarkable in that.",
    ]),
    ("heading", 1, ["CHAPTER II. The Pool of Tears"]),
    ("paragraph", 1, [
        "“Curiouser and curiouser!” cried Alice (she was so much surprised, that for the moment she quite "
        "forgot how to speak good English).",
        "“Now I’m opening out like the largest telescope that ever was!",
        "Good-bye, feet!”",
    ]),
    ("paragraph", 1, ["The letter 𝔄 was painted on the little door."]),
    ("other", None, ["THE END"]),
]
CHAPTER_TITLES = ["CHAPTER I. Down the Rabbit-Hole", "CHAPTER II. The Pool of Tears"]


def length16(s: str) -> int:
    return len(s.encode("utf-16-le")) // 2


def make_edition() -> dict:
    text, blocks, sentences, chapters = "", [], [], []
    for index, (kind, chapter, parts) in enumerate(BLOCKS):
        if index:
            text += "\n\n"
        start = length16(text)
        for number, sentence in enumerate(parts):
            if number:
                text += " "
            s = length16(text)
            text += sentence
            sentences.append({"start": s, "end": length16(text), "block": index, "first_word": 0, "last_word": 0})
        blocks.append({"kind": kind, "start": start, "end": length16(text), "chapter": chapter})
    for number, title in enumerate(CHAPTER_TITLES):
        own = [b for b in blocks if b["chapter"] == number]
        chapters.append({"title": title, "start": own[0]["start"], "end": own[-1]["end"], "level": 1})
    return {
        "importer": "0.3.0",
        "source": {"url": "https://aleph.pglaf.org/1/11/11-0.txt", "sha256": "ab" * 32, "kind": "gutenberg-txt"},
        "text": text,
        "text_sha256": hashlib.sha256(text.encode("utf-8")).hexdigest(),
        "notices": ["*** START OF THE PROJECT GUTENBERG EBOOK 11 ***"],
        "blocks": blocks,
        "chapters": chapters,
        "sentences": sentences,
    }


RECORDING = {
    "librivox_id": 9001,
    "ia_identifier": "alice_fixture_librivox",
    "files": [
        {"name": "a.mp3", "size": 480_000, "sha1": "1" * 40, "duration_ms": 60_000, "etag": '"5f00-75300"'},
        {"name": "b.mp3", "size": 400_000, "sha1": "2" * 40, "duration_ms": 50_000, "etag": None},
        {"name": "notice.mp3", "size": 160_000, "sha1": "3" * 40, "duration_ms": 20_000, "etag": "W/\"weak\""},
    ],
}

# Sentence 7 is in the text but the reader left it out; 0 to 3 and 13 lie outside what was read.
TIMING_FILES = {
    "a.mp3": ([(4, 4_500, 6_000), (5, 6_500, 20_000), (6, 20_000, 30_000)], [(0, 4_000, "notice")], [(55_000, 60_000, "closing")]),
    "b.mp3": ([(8, 3_500, 5_000), (9, 5_200, 15_000), (10, 15_500, 25_000), (11, 25_000, 27_000), (12, 28_000, 33_000)],
              [(0, 3_500, "notice")], []),
    "notice.mp3": ([], [(0, 20_000, "notice")], []),
}


def make_timing(edition: dict) -> dict:
    files = []
    for name, (sentences, confirmed, refused) in TIMING_FILES.items():
        sha1 = next(f["sha1"] for f in RECORDING["files"] if f["name"] == name)
        files.append({
            "name": name,
            "sha1": sha1,
            "state": "matched" if sentences else "no_book_text",
            "sentences": [{"id": i, "start_ms": a, "end_ms": b, "conf": 0.9} for i, a, b in sentences],
            "proposed_skips": [{"start_ms": a, "end_ms": b, "kind": k} for a, b, k in confirmed + refused],
        })
    return {
        "method": "C",
        "config": {"recognition": "fixture", "params": {}},
        "edition": {"text_sha256": edition["text_sha256"], "importer": edition["importer"], "gutenberg_id": 11},
        "recording": {"librivox_id": RECORDING["librivox_id"]},
        "files": files,
        "unread": [[0, 3], [7, 7], [13, 13]],
        "accepted": True,
        "reasons": [],
    }


def base() -> dict:
    edition = make_edition()
    confirmed = [(name, a, b) for name, (_, skips, _) in TIMING_FILES.items() for a, b, _ in skips]
    refused = [{"file": name, "start_ms": a, "end_ms": b, "kind": k}
               for name, (_, _, skips) in TIMING_FILES.items() for a, b, k in skips]
    record = {"verdict": "accepted", "record_sha256": "d" * 64, "refused_skips": refused}
    pack = build_pack(edition, RECORDING, make_timing(edition), reviewed=True, checklist="1", minutes=3.5,
                      confirmed_skips=confirmed, reviewed_at="2026-12-01T12:00:00+00:00", review_extra=record,
                      work={"title": "Alice’s Adventures in Wonderland", "authors": ["Lewis Carroll"]})
    pack["tool"]["version"] = "0.1.0"
    return pack


def files(p):
    return {f["name"]: f for f in p["timing"]["files"]}


def rec(p, name):
    return next(f for f in p["recording"]["files"] if f["name"] == name)


def sentence(p, sid):
    return next(s for s in p["text"]["sentences"] if s["id"] == sid)


def timed(p, name, sid):
    return next(s for s in files(p)[name]["sentences"] if s["id"] == sid)


def vectors():
    """(name, allow_unreviewed, expected problem codes, change)."""
    out = []

    def v(name, codes, allow=False):
        def add(change):
            out.append((name, allow, codes, change))
            return change
        return add

    @v("valid", [])
    def _(p): pass

    @v("valid-unreviewed-allowed", [], allow=True)
    def _(p):
        p["review"].update(reviewed=False, problems=["Built for inspection."])

    @v("valid-without-text", [])
    def _(p):
        t = p["text"]
        for key in ("start", "end", "included_sha256", "text", "blocks", "chapters", "sentences", "notices"):
            del t[key]
        t["included"] = False

    # Packs built before 2 December 2026 name no work.
    @v("valid-without-work", [])
    def _(p): del p["work"]

    @v("valid-highlights", [])
    def _(p):
        p["highlights"] = [
            {"start_sentence": 5, "end_sentence": 5, "sources": ["wikiquote"]},
            {"start_sentence": 9, "end_sentence": 11, "sources": ["manual", "ai"], "significance": 0.85},
        ]

    @v("highlights-untimed", ["highlights"])
    def _(p):
        p["highlights"] = [{"start_sentence": 6, "end_sentence": 7, "sources": ["manual"]}]

    @v("valid-work-without-authors", [])
    def _(p): p["work"]["authors"] = []

    @v("work-not-an-object", ["work"])
    def _(p): p["work"] = "Alice’s Adventures in Wonderland"

    @v("work-title-missing", ["work"])
    def _(p): del p["work"]["title"]

    @v("work-title-blank", ["work"])
    def _(p): p["work"]["title"] = " "

    @v("work-authors-a-string", ["work"])
    def _(p): p["work"]["authors"] = "Lewis Carroll"

    @v("work-author-empty", ["work"])
    def _(p): p["work"]["authors"] = ["Lewis Carroll", ""]

    @v("work-null", ["work"])
    def _(p): p["work"] = None

    @v("valid-restored-listed", [])
    def _(p):
        p["review"]["restored"] = [{"file": "a.mp3", "id": 7, "start_ms": 30_000, "end_ms": 32_000}]

    # Python's 1.0 == 1 and True == 1 once let these through.
    @v("format-float", ["format"])
    def _(p): p["format"] = 1.0

    @v("format-true", ["format"])
    def _(p): p["format"] = True

    @v("not-json", ["not_json"])
    def _(p): return "truncated"

    @v("not-object", ["not_object"])
    def _(p): return "array"

    @v("format-2", ["format"])
    def _(p): p["format"] = 2

    @v("version-0", ["version"])
    def _(p): p["version"] = 0

    @v("version-float", ["version"])
    def _(p): p["version"] = 1.5

    @v("tool-missing", ["tool"])
    def _(p): del p["tool"]

    @v("recording-missing", ["recording_missing", "timing_file_unlisted", "timing_file_unlisted", "timing_file_unlisted"])
    def _(p): del p["recording"]

    @v("librivox-id-empty", ["librivox_id"])
    def _(p): p["recording"]["librivox_id"] = ""

    @v("ia-identifier-missing", ["ia_identifier"])
    def _(p): del p["recording"]["ia_identifier"]

    @v("recording-files-empty", ["files_missing", "timing_file_unlisted", "timing_file_unlisted", "timing_file_unlisted"])
    def _(p): p["recording"]["files"] = []

    @v("recording-file-no-name", ["file_name", "timing_file_unlisted"])
    def _(p): del rec(p, "notice.mp3")["name"]

    @v("recording-file-twice", ["file_twice"])
    def _(p): p["recording"]["files"].append(copy.deepcopy(rec(p, "notice.mp3")))

    @v("sha1-missing", ["sha1_missing"])
    def _(p): del rec(p, "a.mp3")["sha1"]

    @v("sha1-upper-case", ["sha1_malformed"])
    def _(p): rec(p, "a.mp3")["sha1"] = "A" * 40

    @v("sha1-too-short", ["sha1_malformed"])
    def _(p): rec(p, "b.mp3")["sha1"] = "2" * 39

    @v("size-zero", ["size"])
    def _(p): rec(p, "a.mp3")["size"] = 0

    @v("duration-missing", ["duration"])
    def _(p): del rec(p, "b.mp3")["duration_ms"]

    @v("duration-shorter-than-timing", ["time_outside"])
    def _(p): rec(p, "a.mp3")["duration_ms"] = 25_000

    @v("etag-missing", ["etag_missing"])
    def _(p): del rec(p, "a.mp3")["etag"]

    @v("etag-weak", ["etag_weak"])
    def _(p): rec(p, "a.mp3")["etag"] = 'W/"5f00-75300"'

    @v("etag-number", ["etag_type"])
    def _(p): rec(p, "a.mp3")["etag"] = 5

    @v("text-missing", ["text_missing"])
    def _(p): del p["text"]

    @v("source-url-missing", ["text_field"])
    def _(p): del p["text"]["source_url"]

    @v("importer-empty", ["text_field"])
    def _(p): p["text"]["importer"] = ""

    @v("text-sha256-malformed", ["checksum_malformed"])
    def _(p): p["text"]["text_sha256"] = "xyz"

    @v("source-sha256-missing", ["checksum_missing"])
    def _(p): del p["text"]["source_sha256"]

    @v("sentence-count-string", ["sentence_count"])
    def _(p): p["text"]["sentence_count"] = "14"

    # The unread stretch [13, 13] then lies beyond the text too.
    @v("sentence-count-too-low", ["sentence_count_low"] * 3 + ["sentence_unknown"] * 3 + ["unread"])
    def _(p): p["text"]["sentence_count"] = 10

    @v("included-not-boolean", ["included_flag"])
    def _(p): p["text"]["included"] = "yes"

    @v("included-text-changed", ["included_sha256_mismatch"])
    def _(p): p["text"]["text"] = p["text"]["text"].replace("Alice", "Alicf", 1)

    @v("included-sha256-malformed", ["included_sha256_malformed"])
    def _(p): p["text"]["included_sha256"] = "0" * 63

    @v("text-end-wrong", ["text_end"])
    def _(p): p["text"]["end"] += 1

    @v("text-start-negative", ["text_start"])
    def _(p): p["text"]["start"] = -1

    @v("blocks-missing", ["included_list_missing"])
    def _(p): del p["text"]["blocks"]

    @v("included-text-body-missing", ["included_text_missing"])
    def _(p): del p["text"]["text"]

    @v("block-without-id", ["row_id", "sentence_block"])
    def _(p): del next(b for b in p["text"]["blocks"] if b["id"] == 9)["id"]

    @v("sentence-ids-decrease", ["row_order"])
    def _(p):
        rows = p["text"]["sentences"]
        i = next(n for n, s in enumerate(rows) if s["id"] == 9)
        rows[i], rows[i + 1] = rows[i + 1], rows[i]

    @v("chapter-outside-included-text", ["row_outside"])
    def _(p): p["text"]["chapters"][-1]["end"] = len(p["text"]["text"].encode("utf-16-le")) // 2 + 1

    @v("block-chapter-not-included", ["block_chapter"])
    def _(p): next(b for b in p["text"]["blocks"] if b["id"] == 5)["chapter"] = 7

    @v("sentence-block-not-included", ["sentence_block"])
    def _(p): sentence(p, 5)["block"] = 99

    @v("timing-missing", ["timing_missing"])
    def _(p): del p["timing"]

    @v("method-missing", ["method"])
    def _(p): del p["timing"]["method"]

    @v("timing-files-not-a-list", ["timing_files_missing"])
    def _(p): p["timing"]["files"] = {}

    @v("timing-file-unlisted", ["timing_file_unlisted"])
    def _(p): files(p)["b.mp3"]["name"] = "c.mp3"

    @v("timing-file-twice", ["timing_file_twice"])
    def _(p): p["timing"]["files"].append(copy.deepcopy(files(p)["notice.mp3"]))

    @v("timing-file-without-skips", ["timing_file_lists"])
    def _(p): del files(p)["b.mp3"]["skips"]

    @v("sentence-id-float", ["sentence_id"])
    def _(p): timed(p, "a.mp3", 5)["id"] = 5.0

    @v("sentence-not-in-text", ["sentence_unknown"])
    def _(p): files(p)["b.mp3"]["sentences"].append({"id": 14, "start_ms": 40_000, "end_ms": 41_000})

    @v("sentence-not-included", ["sentence_not_included"])
    def _(p): files(p)["b.mp3"]["sentences"].append({"id": 13, "start_ms": 40_000, "end_ms": 41_000})

    @v("sentence-twice-in-a-file", ["sentence_twice_file"])
    def _(p): files(p)["b.mp3"]["sentences"].append({"id": 12, "start_ms": 40_000, "end_ms": 41_000})

    @v("sentence-in-two-files", ["sentence_two_files"])
    def _(p): files(p)["b.mp3"]["sentences"].append({"id": 4, "start_ms": 40_000, "end_ms": 41_000})

    @v("sentence-ends-before-it-starts", ["time_reversed"])
    def _(p): timed(p, "b.mp3", 12)["end_ms"] = 27_999

    @v("skip-starts-below-zero", ["time_outside"])
    def _(p): files(p)["a.mp3"]["skips"][0]["start_ms"] = -1

    @v("skip-beyond-the-file", ["time_outside"])
    def _(p): files(p)["notice.mp3"]["skips"][0]["end_ms"] = 20_001

    @v("time-not-a-whole-number", ["time_not_whole"])
    def _(p): timed(p, "b.mp3", 9)["start_ms"] = "5200"

    @v("skip-not-an-object", ["skip_not_object"])
    def _(p): files(p)["notice.mp3"]["skips"] = [5]

    @v("sentences-out-of-time-order", ["out_of_order"])
    def _(p):
        rows = files(p)["b.mp3"]["sentences"]
        rows[1], rows[2] = rows[2], rows[1]

    @v("sentence-times-overlap", ["overlap"])
    def _(p): timed(p, "b.mp3", 10)["start_ms"] = 14_000

    @v("skip-overlaps-a-sentence", ["skip_overlap"])
    def _(p): files(p)["a.mp3"]["skips"][0]["end_ms"] = 5_000

    @v("files-not-in-text-order", ["file_order"])
    def _(p):
        for section in ("recording", "timing"):
            rows = p[section]["files"]
            rows[0], rows[1] = rows[1], rows[0]

    @v("timing-files-not-in-recording-order", ["timing_file_order"])
    def _(p):
        rows = p["timing"]["files"]
        rows[0], rows[1] = rows[1], rows[0]

    @v("review-missing", ["review_missing"])
    def _(p): del p["review"]

    @v("reviewed-not-boolean", ["reviewed_flag", "not_reviewed"])
    def _(p): p["review"]["reviewed"] = "true"

    @v("reviewed-without-checklist", ["checklist"])
    def _(p): p["review"]["checklist"] = None

    @v("reviewed-without-minutes", ["minutes"])
    def _(p): del p["review"]["minutes"]

    @v("reviewed-at-a-number", ["reviewed_at"])
    def _(p): p["review"]["reviewed_at"] = 20261201

    @v("minutes-negative", ["minutes"])
    def _(p): p["review"]["minutes"] = -1

    @v("not-reviewed", ["not_reviewed"])
    def _(p): p["review"].update(reviewed=False, problems=["The check rejected this recording."])

    # --- where the two validators once differed (2 December 2026) ---------------------------

    # A checksum followed by a line break: Python's re.match("^...$") let it through.
    @v("sha1-line-break", ["sha1_malformed"])
    def _(p): rec(p, "a.mp3")["sha1"] += "\n"

    @v("text-sha256-line-break", ["checksum_malformed"])
    def _(p): p["text"]["text_sha256"] += "\n"

    @v("included-sha256-line-break", ["included_sha256_malformed"])
    def _(p): p["text"]["included_sha256"] += "\n"

    # A lone surrogate is not Unicode text: Python raised on it, Kotlin saw a changed text.
    @v("included-text-lone-surrogate", ["included_text_not_unicode"])
    def _(p): return ("replace", "Alice was beginning", "\\ud800lice was beginning")

    # NaN and Infinity are not JSON; Python's json module reads them unless told not to.
    @v("minutes-nan", ["not_json"])
    def _(p): return ("replace", '"minutes": 3.5', '"minutes": NaN')

    @v("minutes-infinity", ["not_json"])
    def _(p): return ("replace", '"minutes": 3.5', '"minutes": Infinity')

    # 1e400 is JSON, but no number of minutes: both read it as infinity.
    @v("minutes-too-large", ["minutes"])
    def _(p): return ("replace", '"minutes": 3.5', '"minutes": 1e400')

    # Python's dict lookup found 0.0 and True among whole-number identifiers.
    @v("block-chapter-float", ["block_chapter"])
    def _(p): next(b for b in p["text"]["blocks"] if b["id"] == 5)["chapter"] = 0.0

    @v("sentence-block-float", ["sentence_block"])
    def _(p): sentence(p, 5)["block"] = 5.0

    # Fields formats.md lists that neither validator looked at.
    @v("gutenberg-id-missing", ["gutenberg_id"])
    def _(p): del p["text"]["gutenberg_id"]

    @v("gutenberg-id-string", ["gutenberg_id"])
    def _(p): p["text"]["gutenberg_id"] = "11"

    @v("timing-config-missing", ["timing_config"])
    def _(p): del p["timing"]["config"]

    @v("timing-config-string", ["timing_config"])
    def _(p): p["timing"]["config"] = "fixture"

    @v("unread-missing", ["unread"])
    def _(p): del p["timing"]["unread"]

    @v("unread-not-a-list", ["unread"])
    def _(p): p["timing"]["unread"] = "anything"

    @v("unread-pair-reversed", ["unread"])
    def _(p): p["timing"]["unread"][1] = [7, 6]

    @v("unread-beyond-the-text", ["unread"])
    def _(p): p["timing"]["unread"][2] = [13, 14]

    @v("unread-pair-of-three", ["unread"])
    def _(p): p["timing"]["unread"][0] = [0, 1, 3]

    @v("file-state-missing", ["file_state"])
    def _(p): del files(p)["a.mp3"]["state"]

    @v("file-state-unknown", ["file_state"])
    def _(p): files(p)["b.mp3"]["state"] = "done"

    @v("skip-kind-missing", ["skip_kind"])
    def _(p): del files(p)["a.mp3"]["skips"][0]["kind"]

    @v("skip-kind-unknown", ["skip_kind"])
    def _(p): files(p)["notice.mp3"]["skips"][0]["kind"] = "intro"

    @v("block-kind-unknown", ["block_kind"])
    def _(p): next(b for b in p["text"]["blocks"] if b["id"] == 6)["kind"] = "chapter"

    @v("block-kind-missing", ["block_kind"])
    def _(p): del next(b for b in p["text"]["blocks"] if b["id"] == 6)["kind"]

    @v("chapter-title-missing", ["chapter_title"])
    def _(p): del p["text"]["chapters"][0]["title"]

    @v("chapter-title-null", ["chapter_title"])
    def _(p): p["text"]["chapters"][1]["title"] = None

    @v("chapter-level-string", ["chapter_level"])
    def _(p): p["text"]["chapters"][0]["level"] = "1"

    @v("chapter-level-zero", ["chapter_level"])
    def _(p): p["text"]["chapters"][1]["level"] = 0

    @v("sentence-first-word-missing", ["sentence_words"])
    def _(p): del sentence(p, 9)["first_word"]

    @v("sentence-words-reversed", ["sentence_words"])
    def _(p): sentence(p, 9).update(first_word=3, last_word=2)

    @v("sentence-last-word-float", ["sentence_words"])
    def _(p): sentence(p, 10)["last_word"] = 0.5

    @v("notice-not-a-string", ["notice_type"])
    def _(p): p["text"]["notices"].append(5)

    @v("review-problems-missing", ["review_problems"])
    def _(p): del p["review"]["problems"]

    @v("review-problems-not-sentences", ["review_problems"])
    def _(p): p["review"]["problems"] = [1]

    @v("verdict-missing", ["verdict"])
    def _(p): del p["review"]["verdict"]

    @v("verdict-unknown", ["verdict"])
    def _(p): p["review"]["verdict"] = "maybe"

    @v("record-sha256-missing", ["record_sha256"])
    def _(p): del p["review"]["record_sha256"]

    @v("record-sha256-malformed", ["record_sha256"])
    def _(p): p["review"]["record_sha256"] = "D" * 64

    @v("refused-skips-missing", ["refused_skips"])
    def _(p): del p["review"]["refused_skips"]

    @v("refused-skip-without-file", ["refused_skips"])
    def _(p): del p["review"]["refused_skips"][0]["file"]

    @v("restored-missing", ["restored"])
    def _(p): del p["review"]["restored"]

    @v("restored-id-string", ["restored"])
    def _(p): p["review"]["restored"] = [{"file": "a.mp3", "id": "7", "start_ms": 30_000, "end_ms": 32_000}]

    return out


def main() -> None:
    expected = {}
    good = base()
    # Vectors no longer made are removed, so the folder holds exactly what expected.json lists.
    for old in HERE.glob("*.json"):
        old.unlink()
    for name, allow, codes, change in vectors():
        p = copy.deepcopy(good)
        result = change(p)
        path = HERE / f"{name}.json"
        if result == "truncated":
            body = json.dumps(p, ensure_ascii=False, indent=1)
            path.write_text(body[: len(body) // 2], encoding="utf-8")
        elif result == "array":
            path.write_text(json.dumps([p], ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
        elif isinstance(result, tuple):
            # A change JSON itself cannot express, made in the written text: once, and it must apply.
            _, old, new = result
            body = json.dumps(p, ensure_ascii=False, indent=1) + "\n"
            assert body.count(old) == 1, (name, old)
            path.write_text(body.replace(old, new), encoding="utf-8")
        else:
            path.write_text(json.dumps(p, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
        expected[name] = {"allow_unreviewed": allow, "problems": sorted(codes)}
    (HERE / "expected.json").write_text(json.dumps(expected, indent=1) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
