"""An invented recording for trying the labelling tool and the preview before real data exists.

``python -m libretto_tools.web --demo`` calls ``write_demo`` on a temporary directory. It writes,
by docs/formats.md: an edition (1), a recording (2) with synthesised WAV audio, a timing file (4)
and a prepared edition (5). The audio is not speech: each sentence starts with a sharp click,
each word is a short tone, and the notices are warbles. So the true start of every sentence is
known to the millisecond and can be heard and seen on the waveform.

What the demo contains, so each part of the tools has something to work on:
- demo_01.wav (about 3 minutes): a notice, the title, chapter I.
- demo_02.wav (about 12 minutes, so it needs a middle sentence): a notice, chapter II, a long
  pause, a stretch where the "reader" makes a remark (a warble), and one sentence never read.
- demo_03.wav (20 seconds): a notice only, so it has no book text.
"""
from __future__ import annotations

import array
import hashlib
import json
import math
import random
from datetime import datetime, timezone
from pathlib import Path

from .norm import normalize_word, word_spans
from .text16 import length16

DEMO_LIBRIVOX_ID = 900001
DEMO_GUTENBERG_ID = 900001
RATE = 8000
TOOL = {"name": "libretto_tools.web --demo", "version": "0.1.0"}


# --- an edition by formats.md section 1 ------------------------------------------------------


def build_edition(blocks, chapters, source_url, source_bytes: bytes | None = None,
                  importer: str = "demo-0.1.0") -> dict:
    """An edition from already split text.

    ``blocks``: list of (kind, chapter index or None, [sentence strings]); a heading has one.
    ``chapters``: list of (title, level). A chapter runs from its first block to the block
    before the next chapter of the same or a higher level (a lower or equal level number).
    """
    text_parts: list[str] = []
    out_blocks, out_sentences, out_words = [], [], []
    offset = 0  # UTF-16 code units
    for block_index, (kind, chapter, sentences) in enumerate(blocks):
        if block_index:
            text_parts.append("\n\n")
            offset += 2
        block_start = offset
        for sentence_index, sentence in enumerate(sentences):
            if sentence_index:
                text_parts.append(" ")
                offset += 1
            first_word = len(out_words)
            for start, end in word_spans(sentence):
                norm = normalize_word(sentence[start:end])
                if not norm:
                    continue
                out_words.append({
                    "start": offset + length16(sentence[:start]),
                    "end": offset + length16(sentence[:end]),
                    "norm": norm,
                    "sentence": len(out_sentences),
                })
            if len(out_words) == first_word:
                raise ValueError(f"a sentence without words: {sentence!r}")
            size = length16(sentence)
            out_sentences.append({
                "start": offset, "end": offset + size, "block": block_index,
                "first_word": first_word, "last_word": len(out_words) - 1,
            })
            text_parts.append(sentence)
            offset += size
        out_blocks.append({"kind": kind, "start": block_start, "end": offset, "chapter": chapter})
    text = "".join(text_parts)
    out_chapters = []
    for index, (title, level) in enumerate(chapters):
        mine = [b for b in out_blocks if b["chapter"] is not None and b["chapter"] >= index]
        first = next(b for b in out_blocks if b["chapter"] == index)
        stop = next((j for j in range(index + 1, len(chapters)) if chapters[j][1] <= level), None)
        inside = [b for b in mine if stop is None or b["chapter"] < stop]
        out_chapters.append({"title": title, "start": first["start"], "end": inside[-1]["end"],
                             "level": level})
    if source_bytes is None:
        source_bytes = text.encode("utf-8")
    return {
        "format": 1,
        "importer": importer,
        "source": {"url": source_url, "sha256": hashlib.sha256(source_bytes).hexdigest(),
                   "kind": "gutenberg-txt"},
        "text": text,
        "text_sha256": hashlib.sha256(text.encode("utf-8")).hexdigest(),
        "notices": ["This is an invented text written for the Libretto tools. It has no licence "
                    "of its own and is not from Project Gutenberg."],
        "blocks": out_blocks,
        "chapters": out_chapters,
        "sentences": out_sentences,
        "words": out_words,
    }


# --- the invented text -------------------------------------------------------------------------

_OPENING = [
    "The 𝔗ower stood above Hollow Bay, and nobody’s lantern burned brighter than old Maren’s.",
    "Every evening she climbed the ninety steps with a can of oil and a song she never finished.",
    "The fishermen said they could steer by her voice when the fog was too thick for the light.",
]
_NOUNS = ("harbour boat rope gull lantern window wind tide cliff net shell door kettle candle "
          "island stair storm wave map compass anchor sail bell road garden letter").split()
_ADJECTIVES = ("grey quiet narrow cold bright salty heavy patient crooked distant small "
               "silver tired steady").split()
_VERBS = ("watched carried found mended counted lifted followed remembered opened heard "
          "crossed waited").split()


def _sentence(rng: random.Random) -> str:
    who = rng.choice(["Maren", "Tobias", "the ferryman", "the baker", "young Ilse",
                      "the harbour master", "the children", "nobody"])
    shapes = [
        lambda: f"{who} {rng.choice(_VERBS)} the {rng.choice(_ADJECTIVES)} {rng.choice(_NOUNS)} "
                f"by the {rng.choice(_NOUNS)}.",
        lambda: f"When the {rng.choice(_NOUNS)} was {rng.choice(_ADJECTIVES)}, {who} "
                f"{rng.choice(_VERBS)} a {rng.choice(_NOUNS)} and said nothing at all.",
        lambda: f"There was a {rng.choice(_ADJECTIVES)} {rng.choice(_NOUNS)} near the "
                f"{rng.choice(_NOUNS)}, and {who} {rng.choice(_VERBS)} it twice.",
        lambda: f"{who} {rng.choice(_VERBS)} the {rng.choice(_NOUNS)}, then the "
                f"{rng.choice(_NOUNS)}, then the {rng.choice(_ADJECTIVES)} {rng.choice(_NOUNS)} "
                f"beyond the {rng.choice(_NOUNS)}.",
        lambda: f"“Is the {rng.choice(_NOUNS)} {rng.choice(_ADJECTIVES)} tonight?” asked {who}.",
    ]
    sentence = rng.choice(shapes)()
    return sentence[0].upper() + sentence[1:] if sentence[0] != "“" else (
        sentence[0] + sentence[1].upper() + sentence[2:])


def demo_text():
    """(blocks, chapters) of the invented story."""
    rng = random.Random(2026)
    blocks = [("heading", 0, ["THE LANTERN OF HOLLOW BAY"]),
              ("heading", 1, ["CHAPTER I. THE TOWER"]),
              ("paragraph", 1, list(_OPENING) + [_sentence(rng) for _ in range(3)])]
    for _ in range(4):
        blocks.append(("paragraph", 1, [_sentence(rng) for _ in range(6)]))
    blocks.append(("heading", 2, ["CHAPTER II. THE STORM"]))
    for _ in range(20):
        blocks.append(("paragraph", 2, [_sentence(rng) for _ in range(7)]))
    chapters = [("THE LANTERN OF HOLLOW BAY", 1), ("CHAPTER I. THE TOWER", 2),
                ("CHAPTER II. THE STORM", 2)]
    return blocks, chapters


# --- synthesised audio --------------------------------------------------------------------------


class _Track:
    """Mono 16-bit samples at RATE Hz, built in whole milliseconds."""

    def __init__(self):
        self.samples = array.array("h")
        self._cache: dict = {}

    @property
    def ms(self) -> int:
        return len(self.samples) * 1000 // RATE

    def silence(self, ms: int):
        self.samples.frombytes(bytes(2 * (ms * RATE // 1000)))

    def click(self):
        """5 ms: a sharp click, loud enough to see and hear."""
        n = 5 * RATE // 1000
        self.samples.extend(array.array("h", (int(28000 * (1 if k % 2 == 0 else -1) * (1 - k / n))
                                              for k in range(n))))

    def tone(self, freq: int, ms: int, amplitude: int = 9000):
        key = ("tone", freq, ms, amplitude)
        if key not in self._cache:
            n = ms * RATE // 1000
            ramp = 10 * RATE // 1000
            self._cache[key] = array.array("h", (
                int(amplitude * min(1.0, k / ramp, (n - k) / ramp)
                    * math.sin(2 * math.pi * freq * k / RATE)) for k in range(n)))
        self.samples.extend(self._cache[key])

    def warble(self, ms: int, amplitude: int = 6000):
        n = ms * RATE // 1000
        phase = 0.0
        out = array.array("h")
        for k in range(n):
            freq = 600 + 200 * math.sin(2 * math.pi * 3 * k / RATE)
            phase += 2 * math.pi * freq / RATE
            out.append(int(amplitude * min(1.0, k / 80, (n - k) / 80) * math.sin(phase)))
        self.samples.extend(out)

    def wav_bytes(self) -> bytes:
        import io
        import wave

        out = io.BytesIO()
        with wave.open(out, "wb") as target:
            target.setnchannels(1)
            target.setsampwidth(2)
            target.setframerate(RATE)
            target.writeframes(self.samples.tobytes())
        return out.getvalue()


def _speak(track: _Track, sentence: str) -> tuple[int, int]:
    """Synthesise one sentence. Returns (start_ms, end_ms): the click, and the last word's end."""
    start = track.ms
    track.click()
    track.silence(15)
    words = [sentence[a:b] for a, b in word_spans(sentence)]
    for index, word in enumerate(words):
        if index:
            track.silence(70)
        freq = 140 + (int(hashlib.md5(word.lower().encode()).hexdigest(), 16) % 12) * 10
        track.tone(freq, min(420, 120 + 40 * len(word)))
    return start, track.ms


def write_demo(data_dir: Path) -> dict:
    """Write the demo recording under ``data_dir``. Returns ids and file names."""
    data_dir = Path(data_dir)
    lid, gid = DEMO_LIBRIVOX_ID, DEMO_GUTENBERG_ID
    blocks, chapters = demo_text()
    source_url = f"https://example.invalid/demo/{gid}.txt"
    body = "\n\n".join(" ".join(s) for _, _, s in blocks)
    source = ("*** START OF THE INVENTED DEMO TEXT ***\n\n" + body +
              "\n\n*** END OF THE INVENTED DEMO TEXT ***\n").encode("utf-8")
    edition = build_edition(blocks, chapters, source_url, source)
    text_dir = data_dir / "texts" / str(gid)
    text_dir.mkdir(parents=True, exist_ok=True)
    (text_dir / "source.txt").write_bytes(source)
    _write_json(text_dir / "edition.json", edition)

    sentences = edition["sentences"]
    by_block: dict[int, list[int]] = {}
    for index, sentence in enumerate(sentences):
        by_block.setdefault(sentence["block"], []).append(index)
    chapter_two = next(i for i, b in enumerate(edition["blocks"]) if b["chapter"] == 2)
    plan = [list(range(0, chapter_two)), list(range(chapter_two, len(blocks))), []]
    text = edition["text"]

    def sentence_text(index):
        s = sentences[index]
        return text.encode("utf-16-le")[s["start"] * 2 : s["end"] * 2].decode("utf-16-le")

    files_out, timing_files, pack_files = [], [], []
    audio_dir = data_dir / "recordings" / str(lid) / "audio"
    audio_dir.mkdir(parents=True, exist_ok=True)
    all_ids_two = [i for b in plan[1] for i in by_block[b]]
    never_read = all_ids_two[37]
    pause_after = all_ids_two[50]
    remark_after = all_ids_two[80]
    for number, file_blocks in enumerate(plan, start=1):
        name = f"demo_{number:02d}.wav"
        track = _Track()
        track.silence(400)
        notice_start = track.ms
        track.warble(20_000 if not file_blocks else (4_000 if number == 1 else 3_000))
        notices = [{"start_ms": notice_start, "end_ms": track.ms, "kind": "notice"}]
        other = []
        timed = []
        track.silence(1_000)
        for block_index in file_blocks:
            for position, index in enumerate(by_block[block_index]):
                if index == never_read:
                    continue
                start, end = _speak(track, sentence_text(index))
                timed.append({"id": index, "start_ms": start, "end_ms": end})
                if index == pause_after:
                    track.silence(6_000)
                if index == remark_after:
                    track.silence(800)
                    remark = track.ms
                    track.warble(5_000, amplitude=4000)
                    other.append({"start_ms": remark, "end_ms": track.ms, "kind": "other"})
                track.silence(650)
            track.silence(1_500 if blocks[block_index][0] == "heading" else 700)
        track.silence(1_000)
        data = track.wav_bytes()
        (audio_dir / name).write_bytes(data)
        duration = track.ms
        files_out.append({
            "index": number - 1, "name": name, "url": f"https://example.invalid/demo/{name}",
            "section_title": ["Notice and chapter I", "Chapter II", "End notice"][number - 1],
            "readers": ["Invented Reader"], "size": len(data),
            "sha1": hashlib.sha1(data).hexdigest(), "md5": hashlib.md5(data).hexdigest(),
            "etag": f'"demo-{number}"', "last_modified": "Sun, 01 Nov 2026 00:00:00 GMT",
            "duration_ms": duration, "ia_source": "original",
        })
        span = ({"first_sentence": timed[0]["id"], "last_sentence": timed[-1]["id"]}
                if timed else None)
        timing_files.append({
            "name": name, "sha1": files_out[-1]["sha1"],
            "state": "matched" if timed else "no_book_text",
            "span": span, "runner_up": None,
            "sentences": [dict(s, conf=0.9) for s in timed],
            "audio_without_text": [dict(n, conf=0.9) for n in notices + other],
            "proposed_skips": notices,
        })
        pack_files.append({"name": name, "sentences": timed, "skips": notices})

    now = datetime.now(timezone.utc).replace(microsecond=0).isoformat()
    recording = {
        "format": 1, "librivox_id": lid, "title": "The Lantern of Hollow Bay (invented demo)",
        "language": "English", "url_text_source": f"https://www.gutenberg.org/ebooks/{gid}",
        "ia_identifier": "libretto_invented_demo", "fetched_at": now, "files": files_out,
    }
    rec_dir = data_dir / "recordings" / str(lid)
    _write_json(rec_dir / "recording.json", recording)
    timing = {
        "format": 1, "method": "A", "config": {"name": "demo", "note": "invented, exact"},
        "edition": {"text_sha256": edition["text_sha256"], "importer": edition["importer"],
                    "gutenberg_id": gid},
        "recording": {"librivox_id": lid}, "files": timing_files, "unread": [],
        "accepted": {"accepted": True, "reasons": []},
    }
    (rec_dir / "timing").mkdir(exist_ok=True)
    _write_json(rec_dir / "timing" / "demo.json", timing)
    pack = {
        "format": 1, "version": 1, "tool": TOOL,
        "recording": {"librivox_id": lid, "ia_identifier": recording["ia_identifier"],
                      "files": [{k: f[k] for k in ("name", "size", "sha1", "duration_ms", "etag")}
                                for f in files_out]},
        "text": {"source_url": source_url, "source_sha256": edition["source"]["sha256"],
                 "importer": edition["importer"], "text_sha256": edition["text_sha256"],
                 "included": True,
                 **{k: edition[k] for k in ("text", "blocks", "chapters", "sentences", "notices")}},
        "timing": {"method": "A", "files": pack_files},
        "review": {"checklist": ["Invented demo: nothing was checked by a person."],
                   "reviewed_at": now, "minutes": 0},
    }
    (rec_dir / "pack").mkdir(exist_ok=True)
    _write_json(rec_dir / "pack" / f"{lid}.edition-pack.json", pack)
    return {"librivox_id": lid, "gutenberg_id": gid, "files": [f["name"] for f in files_out],
            "never_read": never_read}


def _write_json(path: Path, value) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=1), encoding="utf-8")
