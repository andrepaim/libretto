"""Synthetic books, readings and recognition files for the matcher tests.

Everything here follows docs/formats.md (sections 1 to 3) and is deterministic for a seed. The
generator knows the truth: when every sentence starts in which audio file, and where the LibriVox
notices are. The recognition files are made from that truth with controlled noise: substituted,
dropped and inserted words, phrases repeated during pauses, segments of 2 to 10 seconds whose
times are jittered, and token times that are jittered too.
"""
from __future__ import annotations

import hashlib
import json
import random
from dataclasses import dataclass, field
from pathlib import Path

from libretto_tools import norm
from libretto_tools.text16 import length16

# --- vocabulary -------------------------------------------------------------------------------

NOUNS = sorted(set("""
house door window garden river street city country morning evening night day year hand face eye
voice heart head letter book table chair room wall fire light shadow tree field road bridge church
market office clerk master servant officer doctor lady gentleman child mother father brother
sister friend stranger crowd crocodile beast cage keeper coat hat boot glass bottle candle lantern
box trunk carriage horse dog bird bell clock picture paper pen ink money coin price question
answer reason matter affair business story moment hour minute week month summer winter spring
autumn snow rain wind storm sea shore ship island mountain valley forest village town station
train ticket journey dinner supper breakfast bread wine tea coffee soup meat apple cheese sugar
salt spoon plate cup knife fork bed blanket pillow mirror stair corner hall kitchen cellar roof
chimney gate fence path stone sand dust smoke noise silence whisper laugh song dream thought idea
plan promise secret truth lie law court judge newspaper editor article opinion society progress
science nature spirit soul arcade exhibition proprietor colleague salary department passport
uniform umbrella sleeve pocket button stomach tooth jaw tail scale belly wife husband widow guest
""".split()))

VERBS = sorted(set("""
looked walked said asked answered thought knew felt saw heard took gave came went turned stood sat
lay ran fell rose opened closed held kept left found lost brought carried pulled pushed watched
waited called cried laughed smiled whispered shouted wrote read began ended seemed appeared
remained returned followed noticed remembered forgot believed wondered decided refused agreed
promised explained described declared observed replied continued swallowed examined demanded
insisted complained admitted suggested pretended trembled sighed hurried paused listened
""".split()))

ADJECTIVES = sorted(set("""
old young little great small large long short dark bright cold warm quiet loud strange curious
ordinary extraordinary poor rich happy sad angry gentle cruel kind proud humble clever foolish
honest wretched splendid terrible dreadful beautiful ugly pale red black white grey green heavy
narrow wide deep empty full silent sudden enormous respectable economic foreign scientific
""".split()))

ADVERBS = sorted(set("""
slowly quickly suddenly quietly gently softly loudly carefully hardly almost never always often
perhaps indeed certainly already again still once soon presently immediately
""".split()))

NAMES = [
    "Ivan Matveitch", "Elena Ivanovna", "Semyon Semyonitch", "Timofey", "Pyotr", "Élise",
    "Andreï", "Zoë", "Karl", "Mrs Wilkins", "Herr Schmidt", "Mr Bartholomew",
]
PREPOSITIONS = "in on at by with from into upon over under near behind before after through across along beside".split()
DETERMINERS = ["the", "the", "the", "a", "a", "his", "her", "their", "this", "that", "my", "our", "every", "some"]
PRONOUNS = ["he", "she", "they", "we", "I", "it"]
CONJUNCTIONS = ["and", "but", "while", "for", "so", "yet"]
# sorted, so that choices from it do not depend on the hash seed
FUNCTION_WORDS = sorted(set(PREPOSITIONS + DETERMINERS + PRONOUNS + CONJUNCTIONS + ["i", "said"]))

_UNITS = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen "
          "fifteen sixteen seventeen eighteen nineteen").split()
_TENS = "_ _ twenty thirty forty fifty sixty seventy eighty ninety".split()
NUMBER_WORDS = _UNITS + [_TENS[n // 10] + ("" if n % 10 == 0 else " " + _UNITS[n % 10]) for n in range(20, 100)]


def _roman(n: int) -> str:
    out = ""
    for value, letters in ((90, "XC"), (50, "L"), (40, "XL"), (10, "X"), (9, "IX"), (5, "V"), (4, "IV"), (1, "I")):
        while n >= value:
            out += letters
            n -= value
    return out


ROMAN = [_roman(n) for n in range(100)]

AUTHOR = "Fyodor Testovsky"
READER = "Jane Reader"
COLLECTION = "Tales of the Test"

OPENING = (
    "This is a LibriVox recording. All LibriVox recordings are in the public domain. "
    "For more information, or to volunteer, please visit librivox.org."
)


# --- sentences --------------------------------------------------------------------------------


def _np(rng: random.Random, subject: bool = False) -> list[str]:
    r = rng.random()
    if r < 0.18:
        return rng.choice(NAMES).split()
    if subject and r < 0.40:
        return [rng.choice(PRONOUNS)]
    words = [rng.choice(DETERMINERS)]
    if rng.random() < 0.45:
        words.append(rng.choice(ADJECTIVES))
    words.append(rng.choice(NOUNS))
    return words


def _clause(rng: random.Random) -> list[str]:
    words = _np(rng, subject=True) + [rng.choice(VERBS)]
    if rng.random() < 0.6:
        words += _np(rng)
    if rng.random() < 0.5:
        words += [rng.choice(PREPOSITIONS)] + _np(rng)
    if rng.random() < 0.25:
        words.append(rng.choice(ADVERBS))
    return words


def make_sentence(rng: random.Random) -> str:
    """One sentence of invented prose, with punctuation, quotes and the odd contraction."""
    pattern = rng.random()
    if pattern < 0.15:
        inner = _clause(rng)
        if rng.random() < 0.4:
            inner = ["I", "don't", "know", "whether"] + inner
        speaker = rng.choice(NAMES)
        return f"“{_cap(' '.join(inner))},” {speaker} said, “{' '.join(_clause(rng))}.”"
    words = []
    if pattern < 0.30:
        words += [rng.choice(ADVERBS).capitalize() + ","]
    words += _clause(rng)
    if rng.random() < 0.45:
        words[-1] += ","
        words += [rng.choice(CONJUNCTIONS)] + _clause(rng)
    end = rng.choices([".", "!", "?", ";"], weights=[80, 7, 8, 0])[0]
    sentence = " ".join(words)
    sentence = sentence.replace("it is", "it's")
    return _cap(sentence) + end


def _cap(text: str) -> str:
    return text[:1].upper() + text[1:]


# --- book -------------------------------------------------------------------------------------


@dataclass
class Block:
    kind: str                     # heading, paragraph, verse, other
    sentences: list[str]
    chapter: int | None           # index into Book.chapters
    uids: list[int] = field(default_factory=list)   # stable sentence identities


@dataclass
class Chapter:
    title: str
    level: int
    story: int
    number: int                   # chapter number within its story, 0 for a story title


@dataclass
class Book:
    blocks: list[Block]
    chapters: list[Chapter]
    gutenberg_id: int = 99001

    def sentences(self) -> dict[int, str]:
        out = {}
        for block in self.blocks:
            for uid, sentence in zip(block.uids, block.sentences):
                out[uid] = sentence
        return out

    def chapter_uids(self, story: int, number: int) -> list[int]:
        """Sentence uids of one chapter (number 0: the story's title heading)."""
        out = []
        for block in self.blocks:
            if block.chapter is None:
                continue
            chapter = self.chapters[block.chapter]
            if chapter.story == story and chapter.number == number:
                out += block.uids
        return out

    def chapter_blocks(self, story: int, number: int) -> list[Block]:
        return [
            b for b in self.blocks
            if b.chapter is not None
            and self.chapters[b.chapter].story == story
            and self.chapters[b.chapter].number == number
        ]


STORIES = ("The Glass Lantern", "The Crocodile Affair", "A Winter Journey")


def make_book(
    seed: int,
    chapters_per_story: tuple[int, ...] = (8, 6, 8),
    sentences_per_chapter: tuple[int, int] = (34, 44),
    repeat_passage: bool = True,
) -> Book:
    """A collection of stories with front matter. With ``repeat_passage``, one paragraph of story 1
    chapter 2 appears again, word for word, in story 2 chapter 1."""
    rng = random.Random(seed)
    blocks: list[Block] = []
    chapters: list[Chapter] = []
    blocks.append(Block("heading", [COLLECTION.upper()], None))
    blocks.append(Block("other", [f"By {AUTHOR}"], None))
    blocks.append(Block("heading", ["CONTENTS"], None))
    for title in STORIES[: len(chapters_per_story)]:
        blocks.append(Block("other", [title.upper()], None))
    repeated: list[str] | None = None
    for story, count in enumerate(chapters_per_story):
        chapters.append(Chapter(STORIES[story], 1, story, 0))
        blocks.append(Block("heading", [STORIES[story].upper()], len(chapters) - 1))
        for number in range(1, count + 1):
            chapters.append(Chapter(f"CHAPTER {ROMAN[number]}", 2, story, number))
            index = len(chapters) - 1
            blocks.append(Block("heading", [f"CHAPTER {ROMAN[number]}"], index))
            remaining = rng.randint(*sentences_per_chapter)
            first_paragraph = True
            while remaining > 0:
                size = min(remaining, rng.randint(2, 6))
                paragraph = [make_sentence(rng) for _ in range(size)]
                if repeat_passage and story == 1 and number == 2 and not first_paragraph and repeated is None:
                    paragraph = [make_sentence(rng) for _ in range(6)]
                    repeated = paragraph
                if repeat_passage and story == 2 and number == 1 and not first_paragraph and repeated is not None:
                    blocks.append(Block("paragraph", list(repeated), index))
                    repeated = []  # used
                blocks.append(Block("paragraph", paragraph, index))
                remaining -= size
                first_paragraph = False
    uid = 0
    for block in blocks:
        block.uids = list(range(uid, uid + len(block.sentences)))
        uid += len(block.sentences)
    return Book(blocks, chapters)


def translate_book(book: Book, seed: int, keep_function: float = 0.8) -> Book:
    """A "different translation" of ``book``: same structure, names and many function words, but
    the content words and much of the word order differ, as between two translations."""
    rng = random.Random(seed)
    lexicon: dict[str, str] = {}
    for group in (NOUNS, VERBS, ADJECTIVES, ADVERBS):
        shuffled = list(group)
        rng.shuffle(shuffled)
        lexicon.update(zip(group, shuffled))

    def translate(sentence: str) -> str:
        out = []
        for token in sentence.split():
            core = token.strip("“”,.!?;").lower()
            if core in lexicon:
                out.append(token.replace(core, lexicon[core]) if token.islower() else lexicon[core])
            elif core in FUNCTION_WORDS and rng.random() > keep_function:
                out.append(rng.choice(FUNCTION_WORDS))
            else:
                out.append(token)
            if rng.random() < 0.08:
                out.append(rng.choice(["indeed", "then", "however", "quite", "rather"]))
        # translators reorder clauses: swap a few neighbouring words
        for _ in range(len(out) // 6):
            i = rng.randrange(len(out) - 1)
            out[i], out[i + 1] = out[i + 1], out[i]
        return _cap(" ".join(out))

    blocks = []
    for block in book.blocks:
        if block.kind == "paragraph":
            sentences = [translate(s) for s in block.sentences]
        else:
            sentences = list(block.sentences)
        blocks.append(Block(block.kind, sentences, block.chapter, list(block.uids)))
    return Book(blocks, list(book.chapters), book.gutenberg_id + 1)


def remove_chapter(book: Book, story: int, number: int) -> Book:
    """The same text with one chapter (its heading and its paragraphs) taken out."""
    chapters = []
    remap = {}
    for index, chapter in enumerate(book.chapters):
        if chapter.story == story and chapter.number == number:
            continue
        remap[index] = len(chapters)
        chapters.append(chapter)
    blocks = []
    for block in book.blocks:
        if block.chapter is not None and block.chapter not in remap:
            continue
        chapter = None if block.chapter is None else remap[block.chapter]
        blocks.append(Block(block.kind, list(block.sentences), chapter, list(block.uids)))
    return Book(blocks, chapters, book.gutenberg_id)


def edition_json(book: Book) -> tuple[dict, list[int]]:
    """The edition (formats.md section 1) and the uid of each of its sentences."""
    text_parts: list[str] = []
    offset = 0
    blocks_out, sentences_out, words_out, uids = [], [], [], []
    chapter_bounds: dict[int, list[int]] = {}
    for b_index, block in enumerate(book.blocks):
        if text_parts:
            text_parts.append("\n\n")
            offset += 2
        block_start = offset
        for s_index, sentence in enumerate(block.sentences):
            if s_index:
                text_parts.append(" ")
                offset += 1
            first_word = len(words_out)
            for a, b in norm.word_spans(sentence):
                normalized = norm.normalize_word(sentence[a:b])
                if not normalized:
                    continue
                words_out.append({
                    "start": offset + length16(sentence[:a]),
                    "end": offset + length16(sentence[:b]),
                    "norm": normalized,
                    "sentence": len(sentences_out),
                })
            sentences_out.append({
                "start": offset,
                "end": offset + length16(sentence),
                "block": b_index,
                "first_word": first_word,
                "last_word": len(words_out) - 1,
            })
            uids.append(block.uids[s_index])
            text_parts.append(sentence)
            offset += length16(sentence)
        blocks_out.append({"kind": block.kind, "start": block_start, "end": offset, "chapter": block.chapter})
        if block.chapter is not None:
            chapter = book.chapters[block.chapter]
            targets = [block.chapter]
            if chapter.level == 2:  # the story contains its chapters
                story_index = next(
                    i for i, c in enumerate(book.chapters) if c.level == 1 and c.story == chapter.story
                )
                targets.append(story_index)
            for target in targets:
                bounds = chapter_bounds.setdefault(target, [block_start, offset])
                bounds[1] = offset
    text = "".join(text_parts)
    chapters_out = [
        {"title": c.title, "start": chapter_bounds[i][0], "end": chapter_bounds[i][1], "level": c.level}
        for i, c in enumerate(book.chapters)
    ]
    edition = {
        "format": 1,
        "importer": "test-0",
        "source": {
            "url": f"https://aleph.pglaf.org/cache/epub/{book.gutenberg_id}/pg{book.gutenberg_id}.txt",
            "sha256": hashlib.sha256(text.encode() + b"source").hexdigest(),
            "kind": "gutenberg-txt",
        },
        "text": text,
        "text_sha256": hashlib.sha256(text.encode("utf-8")).hexdigest(),
        "notices": [],
        "blocks": blocks_out,
        "chapters": chapters_out,
        "sentences": sentences_out,
        "words": words_out,
    }
    return edition, uids


# --- reading ----------------------------------------------------------------------------------


@dataclass
class Spoken:
    text: str           # what the reader says, as a word with its punctuation
    start: int
    end: int
    kind: str           # "text", "notice", "closing", "other"
    uid: int | None     # the sentence, for kind "text"


@dataclass
class AudioTruth:
    name: str
    duration_ms: int
    words: list[Spoken]
    sentence_starts: dict[int, int]                 # uid -> ms
    notices: list[tuple[str, int, int]]             # (kind, start, end), kind notice/closing
    others: list[tuple[int, int]]                   # audio with no text that is not a notice


# A file plan is a list of items:
#   ("notice", section_number)        the LibriVox opening with its announcement
#   ("text", [uids])                  book sentences, read in order
#   ("closing", "End of chapter two.")
#   ("other", "words the reader says that are in no text")
#   ("notice_only_tail",)             the short public-domain notice


def _say_heading(sentence: str) -> str:
    words = sentence.split()
    if len(words) == 2 and words[0] == "CHAPTER" and words[1] in ROMAN:
        return f"Chapter {NUMBER_WORDS[ROMAN.index(words[1])]}."
    return sentence.title() + "."


def _word_ms(rng: random.Random, word: str, rate: float) -> int:
    letters = sum(ch.isalpha() for ch in word)
    return int((90 + 62 * max(1, letters)) * rate * rng.uniform(0.85, 1.15))


def read_file(rng: random.Random, name: str, plan: list, book: Book) -> AudioTruth:
    """Speak one audio file: a timeline of words with true times."""
    sentences = book.sentences()
    heading_uids = {uid for b in book.blocks if b.kind == "heading" for uid in b.uids}
    paragraph_end_uids = {b.uids[-1] for b in book.blocks if b.uids}
    t = rng.randint(400, 1500)
    words: list[Spoken] = []
    starts: dict[int, int] = {}
    notices: list[tuple[str, int, int]] = []
    others: list[tuple[int, int]] = []

    def say(text: str, kind: str, uid: int | None, pause_after: int) -> tuple[int, int]:
        nonlocal t
        rate = rng.uniform(0.88, 1.12)
        first = t
        pieces = text.split()
        for index, piece in enumerate(pieces):
            duration = _word_ms(rng, piece, rate)
            words.append(Spoken(piece, t, t + duration, kind, uid))
            t += duration
            if index + 1 < len(pieces):
                if piece[-1:] in ",;:":
                    t += rng.randint(150, 350)
                else:
                    t += rng.randint(0, 40)
        last = t
        t += pause_after
        return first, last

    for item in plan:
        kind = item[0]
        if kind == "notice":
            section = item[1]
            start, _ = say(f"Section {NUMBER_WORDS[section]} of {STORIES[1]}.", "notice", None, 500)
            say(OPENING, "notice", None, 600)
            say(f"Recording by {READER}.", "notice", None, 500)
            _, end = say(f"{STORIES[1]}, by {AUTHOR}.", "notice", None, rng.randint(900, 1400))
            notices.append(("notice", start, end))
        elif kind == "notice_only_tail":
            start, end = say("This LibriVox recording is in the public domain.", "notice", None, 800)
            notices.append(("notice", start, end))
        elif kind == "closing":
            start, end = say(item[1], "closing", None, rng.randint(800, 1300))
            notices.append(("closing", start, end))
        elif kind == "other":
            start, end = say(item[1], "other", None, rng.randint(600, 1000))
            others.append((start, end))
        elif kind == "text":
            for uid in item[1]:
                sentence = sentences[uid]
                if uid in heading_uids:
                    spoken = _say_heading(sentence)
                    pause = rng.randint(1200, 2000)
                elif uid in paragraph_end_uids:
                    spoken = sentence
                    pause = rng.randint(900, 1600)
                else:
                    spoken = sentence
                    pause = rng.randint(400, 900)
                start, _ = say(spoken, "text", uid, pause)
                starts[uid] = start
        else:
            raise ValueError(kind)
    duration = t + rng.randint(800, 2000)
    return AudioTruth(name, duration, words, starts, notices, others)


# --- recognition ------------------------------------------------------------------------------


@dataclass
class Noise:
    wer: float = 0.10            # share of spoken words that come out wrong
    sub_share: float = 0.6       # of the errors: substituted
    del_share: float = 0.25      # dropped
    ins_share: float = 0.15      # an extra word inserted
    hallucination: float = 0.02  # chance of a repeated phrase in a pause of a second or more
    seg_jitter_ms: float = 250   # standard deviation of segment start and end errors
    seg_outlier: float = 0.04    # share of segment bounds off by 0.8 to 1.6 seconds
    window_offset_ms: int = 250  # each 120 s window shifted by up to this much
    token_jitter_ms: float = 80
    token_outlier: float = 0.03


def _misspell(rng: random.Random, word: str) -> str:
    letters = "abcdefghijklmnopqrstuvwxyz"
    core = word.strip("“”,.!?;:")
    if len(core) < 3 or rng.random() < 0.4:
        return rng.choice(NOUNS + VERBS + ADJECTIVES + FUNCTION_WORDS)
    i = rng.randrange(len(core))
    op = rng.random()
    if op < 0.4:
        core = core[:i] + rng.choice(letters) + core[i + 1:]
    elif op < 0.7:
        core = core[:i] + core[i + 1:]
    else:
        core = core[:i] + rng.choice(letters) + core[i:]
    return core


def recognise(rng: random.Random, truth: AudioTruth, noise: Noise) -> list[Spoken]:
    """The words a recogniser would give: errors applied, true times kept for the words heard."""
    p_sub = noise.wer * noise.sub_share
    p_del = noise.wer * noise.del_share
    p_ins = noise.wer * noise.ins_share
    out: list[Spoken] = []
    for index, word in enumerate(truth.words):
        r = rng.random()
        if r < p_del:
            pass
        elif r < p_del + p_sub:
            out.append(Spoken(_misspell(rng, word.text), word.start, word.end, word.kind, word.uid))
        else:
            out.append(word)
        if rng.random() < p_ins:
            extra = rng.choice(["the", "and", "a", "uh", "of", "that", "in", "he"])
            out.append(Spoken(extra, word.end, word.end + 120, "inserted", None))
        nxt = truth.words[index + 1].start if index + 1 < len(truth.words) else truth.duration_ms
        if nxt - word.end >= 1000 and rng.random() < noise.hallucination and len(out) >= 4:
            phrase = out[-rng.randint(3, 4):]
            t = word.end + 100
            for p in phrase:
                d = min(300, p.end - p.start)
                out.append(Spoken(p.text, t, t + d, "inserted", None))
                t += d + 20
    out.sort(key=lambda w: w.start)
    return out


def segments_json(rng: random.Random, heard: list[Spoken], duration: int, noise: Noise, tokens: bool) -> list[dict]:
    """Group words into segments of 2 to 10 seconds, jitter their times, and give tokens."""
    groups: list[list[Spoken]] = []
    current: list[Spoken] = []
    target = rng.uniform(2000, 8000)
    for index, word in enumerate(heard):
        current.append(word)
        length = word.end - current[0].start
        nxt = heard[index + 1].start if index + 1 < len(heard) else None
        gap = (nxt - word.end) if nxt is not None else 10_000
        if (length >= target and gap >= 250) or length >= 10_000 or (gap >= 1500 and length >= 1500):
            groups.append(current)
            current = []
            target = rng.uniform(2000, 8000)
    if current:
        groups.append(current)

    windows: dict[int, int] = {}

    def shift(t: float) -> float:
        w = int(t // 120_000)
        if w not in windows:
            windows[w] = rng.randint(-noise.window_offset_ms, noise.window_offset_ms)
        return t + windows[w]

    def bound(t: float) -> int:
        t = shift(t) + rng.gauss(0, noise.seg_jitter_ms)
        if rng.random() < noise.seg_outlier:
            t += rng.choice((-1, 1)) * rng.uniform(800, 1600)
        return int(t)

    segments = []
    last_start = 0
    for group in groups:
        start = max(0, bound(group[0].start), last_start)
        end = min(duration, max(start + 200, bound(group[-1].end)))
        last_start = start
        text = " ".join(w.text for w in group)
        segment = {"start_ms": start, "end_ms": end, "text": " " + text}
        if tokens:
            segment["tokens"] = _tokens(rng, group, noise)
        segments.append(segment)
    return segments


def _tokens(rng: random.Random, group: list[Spoken], noise: Noise) -> list[dict]:
    out = []
    last = 0
    for word in group:
        core = word.text.rstrip("“”,.!?;:")
        punct = word.text[len(core):]
        pieces = []
        rest = core
        while rest:
            size = rng.randint(2, 6)
            pieces.append(rest[:size])
            rest = rest[size:]
        span = max(1, word.end - word.start)
        for i, piece in enumerate(pieces):
            t0 = word.start + span * i / len(pieces)
            t1 = word.start + span * (i + 1) / len(pieces)
            err = rng.gauss(0, noise.token_jitter_ms)
            if rng.random() < noise.token_outlier:
                err += rng.choice((-1, 1)) * rng.uniform(300, 900)
            start = max(last, int(t0 + err))
            end = max(start, int(t1 + err))
            last = start
            out.append({"text": (" " if i == 0 else "") + piece, "start_ms": start, "end_ms": end, "p": 0.9})
        if punct:
            out.append({"text": punct, "start_ms": max(last, word.end), "end_ms": max(last, word.end), "p": 0.8})
    return out


# --- scenario on disk -------------------------------------------------------------------------


@dataclass
class Scenario:
    data_dir: Path
    librivox_id: int
    gutenberg_id: int
    book: Book                       # the book the recording was read from
    files: list[AudioTruth]          # in the true listening order
    listed: list[str]                # names in the order recording.json gives them
    edition: dict                    # the edition written to disk
    edition_uids: list[int]          # uid of each sentence of that edition

    def uid_of(self, sentence_id: int) -> int:
        return self.edition_uids[sentence_id]

    def truth(self, name: str) -> AudioTruth:
        return next(f for f in self.files if f.name == name)


def standard_plan(book: Book) -> list[tuple[str, list]]:
    """The recording of story 1 (six chapters) in five files: two chapters, one and a half, one
    and a half, one, and a file holding only a notice."""
    c = {n: book.chapter_uids(1, n) for n in range(0, 7)}
    half4 = len(c[4]) // 2
    return [
        ("01_crocodile", [("notice", 1), ("text", c[0] + c[1]), ("closing", "End of chapter one."),
                          ("text", c[2]), ("closing", "End of section one.")]),
        ("02_crocodile", [("notice", 2), ("text", c[3] + c[4][:half4])]),
        ("03_crocodile", [("notice", 3), ("text", c[4][half4:] + c[5]), ("closing", "End of section three.")]),
        ("04_crocodile", [("notice", 4), ("text", c[6]),
                          ("closing", f"End of {STORIES[1]}, by {AUTHOR}. Recording by {READER}.")]),
        ("05_crocodile", [("notice", 5), ("notice_only_tail",)]),
    ]


def write_scenario(
    root: Path,
    *,
    seed: int = 7,
    noise: Noise | None = None,
    tokens: bool = True,
    config: str = "test",
    edition_book: Book | None = None,
    book: Book | None = None,
    plan: list | None = None,
    listed_order: list[int] | None = None,
) -> Scenario:
    """Write edition, recording and recognition files under ``root`` (a data directory).

    ``edition_book`` is the text given to the matcher (default: the book that was read);
    ``listed_order`` permutes the files in recording.json."""
    noise = noise or Noise()
    book = book or make_book(seed)
    edition_book = edition_book or book
    plan = plan or standard_plan(book)
    librivox_id = 5000 + seed
    files = []
    for index, (stem, items) in enumerate(plan):
        rng = random.Random(seed * 1000 + index)
        files.append(read_file(rng, stem + ".mp3", items, book))

    edition, uids = edition_json(edition_book)
    text_dir = root / "texts" / str(edition_book.gutenberg_id)
    text_dir.mkdir(parents=True, exist_ok=True)
    (text_dir / "edition.json").write_text(json.dumps(edition), encoding="utf-8")

    rec_dir = root / "recordings" / str(librivox_id)
    (rec_dir / "recognition").mkdir(parents=True, exist_ok=True)
    order = listed_order or list(range(len(files)))
    listed = [files[i].name for i in order]
    entries = []
    for position, i in enumerate(order):
        truth = files[i]
        entries.append({
            "index": position, "name": truth.name,
            "url": f"https://archive.org/download/test/{truth.name}",
            "section_title": truth.name, "readers": [READER], "size": 1000, "sha1": _sha1(truth.name),
            "md5": hashlib.md5(truth.name.encode()).hexdigest(), "etag": '"x"',
            "last_modified": "Mon, 01 Jan 2024 00:00:00 GMT", "duration_ms": truth.duration_ms,
            "ia_source": "derivative",
        })
    recording = {
        "format": 1, "librivox_id": librivox_id, "title": STORIES[1], "language": "English",
        "url_text_source": f"http://www.gutenberg.org/ebooks/{edition_book.gutenberg_id}",
        "ia_identifier": "test", "fetched_at": "2026-01-01T00:00:00Z", "files": entries,
    }
    (rec_dir / "recording.json").write_text(json.dumps(recording), encoding="utf-8")

    for index, truth in enumerate(files):
        rng = random.Random(seed * 7919 + index)
        heard = recognise(rng, truth, noise)
        segments = segments_json(rng, heard, truth.duration_ms, noise, tokens)
        recognition = {
            "format": 1,
            "audio": {"name": truth.name, "sha1": _sha1(truth.name), "duration_ms": truth.duration_ms},
            "engine": {"name": "synthetic", "revision": "0", "model": "none", "model_sha256": "0" * 64,
                       "language": "en", "mode": "phone", "window_ms": 120000, "lead_in_ms": 2000,
                       "params": {"wer": noise.wer}},
            "segments": segments,
        }
        path = rec_dir / "recognition" / f"{Path(truth.name).stem}.{config}.json"
        path.write_text(json.dumps(recognition), encoding="utf-8")

    return Scenario(root, librivox_id, edition_book.gutenberg_id, book, files, listed, edition, uids)


def _sha1(name: str) -> str:
    return hashlib.sha1(name.encode()).hexdigest()


# --- scoring against the truth ----------------------------------------------------------------


def sentence_errors(scenario: Scenario, timing: dict) -> tuple[list[float], int]:
    """Absolute start errors in seconds, over every sentence that was truly read, and the number
    of those sentences. A sentence left out, or placed in the wrong file, counts as an error of
    infinity."""
    placed: dict[int, tuple[str, int]] = {}
    for entry in timing["files"]:
        for s in entry["sentences"]:
            placed[scenario.uid_of(s["id"])] = (entry["name"], s["start_ms"])
    errors = []
    in_edition = set(scenario.edition_uids)
    for truth in scenario.files:
        for uid, start in truth.sentence_starts.items():
            if uid not in in_edition:
                continue
            got = placed.get(uid)
            if got is None or got[0] != truth.name:
                errors.append(float("inf"))
            else:
                errors.append(abs(got[1] - start) / 1000)
    return errors, len(errors)


def share_within(errors: list[float], seconds: float) -> float:
    return sum(e <= seconds for e in errors) / max(1, len(errors))
