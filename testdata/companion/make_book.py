"""Writes the companion's planted-facts test book, testdata/companion/90003.edition-pack.json.

    python3 testdata/companion/make_book.py

*The Salt Road* is made up for the purpose (proposal section 11, Phase 3 check): six chapters of
my own sentences, with facts planted in every chapter. Each planted fact is carried by an invented
word that appears nowhere earlier in the book, so a search for it cannot match by chance, and a
test can tell, for any place in the book, which facts lie after it. FACTS below lists them with
the chapter they are planted in; core's PlantedFactsTest finds where each one first appears in
the text and checks that it is in that chapter. Chapter III is longer than the tests' size budget,
so that splitting a chapter is exercised, and its three facts lie in different parts of it.

The pack is a prepared edition (docs/formats.md section 5) for a made-up recording 90003 of six
files, one per chapter, with every sentence timed, reviewed, so that core's PackReader and the
app's BundledPack accept it. Standard library only. Rerunning this script rewrites the file; it
is committed, so a change shows in review.
"""
from __future__ import annotations

import hashlib
import json
import re
from pathlib import Path

HERE = Path(__file__).resolve().parent

# Invented word -> the chapter (1 to 6) it is planted in.
FACTS = {
    "quenneth": 1, "vellisandre": 1,
    "morvagh": 2, "tarrowind": 2,
    "skellumbrae": 3, "ossrinel": 3, "plintavoc": 3,
    "draventhol": 4, "brisquarrow": 4,
    "ylvessary": 5, "cormuldine": 5,
    "hathermoor": 6, "zentravel": 6,
}

TITLES = [
    "CHAPTER I. The Ferry",
    "CHAPTER II. The Inn at the Crossing",
    "CHAPTER III. The Bridge",
    "CHAPTER IV. The Ring",
    "CHAPTER V. The White City",
    "CHAPTER VI. The Bell under the Water",
]

# Blocks: (kind, chapter index or None, sentences).
BLOCKS = [
    ("heading", None, ["THE SALT ROAD"]),
    ("other", None, ["Contents: The Ferry; The Inn at the Crossing; The Bridge; The Ring; The White City; The Bell under the Water."]),

    ("heading", 0, [TITLES[0]]),
    ("paragraph", 0, [
        "The ferry crossed the brown river twice a day, once at dawn and once at dusk.",
        "The ferryman was old and said very little to anyone.",
        "His daughter Quenneth worked the ropes, and she was quicker at them than he had ever been.",
    ]),
    ("paragraph", 0, [
        "On the last crossing of the autumn a traveller left a brass compass on the bench.",
        "It was engraved with one word, Vellisandre, and its needle did not point north.",
        "Quenneth kept it in her coat and told nobody, not even her father.",
    ]),

    ("heading", 1, [TITLES[1]]),
    ("paragraph", 1, [
        "Two days along the salt road stood an inn where the road met the old drovers' track.",
        "The innkeeper was a broad, slow man called Morvagh, who remembered every face he had served.",
        "Quenneth stopped there to sleep and paid with the last of her coins.",
    ]),
    ("paragraph", 1, [
        "In the night she saw Morvagh climb down to the cellar with a lamp.",
        "He hid a folded map inside a jar of Tarrowind pickles and set the jar back on its shelf.",
        "In the morning he served her breakfast as if nothing had happened.",
    ]),

    ("heading", 2, [TITLES[2]]),
    ("paragraph", 2, [
        "The road climbed for a whole day after the inn, through fields of grey stones and thin grass.",
        "There were no farms on that stretch, only the posts that marked the road and the crows that sat on them.",
        "Quenneth walked from first light and rested only when the compass in her pocket grew warm.",
        "By evening she came to a gorge with a river running fast and white at the bottom of it.",
    ]),
    ("paragraph", 2, [
        "Across the gorge hung an old rope bridge, and the people of the valley called it Skellumbrae.",
        "Its planks were black with age and some of them were missing altogether.",
        "A boy minding goats told her that nobody had crossed it since the spring floods.",
        "She thanked him, tightened the straps of her pack and set her foot on the first plank.",
    ]),
    ("paragraph", 2, [
        "The bridge swayed with every step, and the river roared so loudly beneath it that she could not hear her own breath.",
        "Halfway across she stopped, because a man was standing on the far side, waiting for her.",
        "He wore a long green coat and held a lantern although it was not yet dark.",
        "When she reached solid ground he bowed and asked whether she had found anything on the ferry.",
        "She said that she had found nothing, and he smiled as if he did not believe her.",
    ]),
    ("paragraph", 2, [
        "They walked together to a shepherd's hut, where he lit a fire and shared his bread.",
        "He said that his name was Ossrinel and that he had been following the compass for many years.",
        "He did not ask to see it, and she did not offer it.",
        "Outside, the wind moved over the stones all night, and twice she heard the goats calling to each other in the dark.",
        "Before she slept she watched him write something in a small book by the light of the fire.",
    ]),
    ("paragraph", 2, [
        "In the morning he was gone, but he had left the small book open on the table.",
        "On the open page he had written a single word in careful capitals, plintavoc, and underlined it twice.",
        "Quenneth did not know what the word meant, but she copied it on the back of her hand.",
        "Then she closed the book, left it where it was and went back to the road.",
    ]),

    ("heading", 3, [TITLES[3]]),
    ("paragraph", 3, [
        "A week later a rider overtook her on the road and pressed a small parcel into her hands.",
        "Inside was a silver ring, and inside the ring was engraved the word Draventhol.",
        "A note with it said that the ring had belonged to her mother.",
    ]),
    ("paragraph", 3, [
        "That night at a farm the farmer's wife looked at the ring and went pale.",
        "She said that it was the sign of the Brisquarrow family, who had kept the road long ago.",
        "Quenneth slept badly and dreamed of the cellar at the inn.",
    ]),

    ("heading", 4, [TITLES[4]]),
    ("paragraph", 4, [
        "At the end of the salt road lay a white city built on a hill above the sea.",
        "Its people called it Ylvessary, and its gates were open to anyone who came on foot.",
        "Quenneth went in with a crowd of salt carters and nobody stopped her.",
    ]),
    ("paragraph", 4, [
        "In the market a woman sold her a cup of hot milk and asked where she had come from.",
        "When Quenneth showed her the ring, the woman took her to the harbour master, an old man named Cormuldine.",
        "He told her that the compass would lead her out to sea.",
    ]),

    ("heading", 5, [TITLES[5]]),
    ("paragraph", 5, [
        "Cormuldine lent her a small boat with a red sail, and she followed the needle out of the harbour.",
        "After an hour the needle turned straight down, and through the clear water she saw the roofs of a drowned village.",
        "The fishermen of the coast called the village Hathermoor and would not sail over it.",
    ]),
    ("paragraph", 5, [
        "In the tower of the drowned church hung a great bell, green with weed.",
        "When the tide turned, the bell rang once, and the sound was the word written on the back of her hand.",
        "Then the water grew calm, and on the floor of the boat lay a key of blue glass marked Zentravel.",
    ]),
    ("other", None, ["THE END"]),
]

RECORDING_FILES = [
    {"name": f"saltroad_{n:02d}_example_64kb.mp3", "size": 400_000 + 1000 * n,
     "sha1": hashlib.sha1(f"saltroad {n}".encode()).hexdigest(), "duration_ms": 0, "etag": None}
    for n in range(1, 7)
]

WORD = re.compile(r"[^\W_]+(?:['’][^\W_]+)*")


def length16(s: str) -> int:
    return len(s.encode("utf-16-le")) // 2


def build() -> dict:
    text, blocks, sentences = "", [], []
    words = 0
    for index, (kind, chapter, parts) in enumerate(BLOCKS):
        if index:
            text += "\n\n"
        start = length16(text)
        for number, sentence in enumerate(parts):
            if number:
                text += " "
            s = length16(text)
            text += sentence
            n = len(WORD.findall(sentence))
            sentences.append({"id": len(sentences), "start": s, "end": length16(text), "block": index,
                              "first_word": words, "last_word": words + max(n, 1) - 1})
            words += max(n, 1)
        blocks.append({"id": index, "kind": kind, "start": start, "end": length16(text),
                       "chapter": None if chapter is None else chapter + 1})
    # Chapter 0 is the whole book, as an importer gives a title heading; 1 to 6 are the chapters.
    chapters = [{"id": 0, "title": "THE SALT ROAD", "start": 0, "end": length16(text), "level": 1}]
    for number, title in enumerate(TITLES):
        own = [b for b in blocks if b["chapter"] == number + 1]
        chapters.append({"id": number + 1, "title": title, "start": own[0]["start"], "end": own[-1]["end"], "level": 2})
    # Front matter and THE END belong to the whole-book chapter.
    for b in blocks:
        if b["chapter"] is None:
            b["chapter"] = 0

    # One file per chapter: the title, the contents and the chapter I in file 1, THE END in file 6.
    def file_of(block_index: int) -> int:
        chapter = BLOCKS[block_index][1]
        if chapter is None:
            return 0 if block_index < 2 else 5
        return chapter

    timing_files = []
    for f, rec in enumerate(RECORDING_FILES):
        ms = 20_000  # an intro notice before
        rows = []
        for s in sentences:
            if file_of(s["block"]) != f:
                continue
            length = 1500 + 60 * (s["end"] - s["start"])
            rows.append({"id": s["id"], "start_ms": ms, "end_ms": ms + length})
            ms += length + 300
        rec["duration_ms"] = ms + 10_000
        timing_files.append({"name": rec["name"], "state": "matched", "sentences": rows,
                             "skips": [{"start_ms": 0, "end_ms": 18_000, "kind": "notice"}]})

    sha = hashlib.sha256(text.encode("utf-8")).hexdigest()
    return {
        "format": 1,
        "version": 1,
        "tool": {"name": "libretto_tools.pack", "version": "0.1.0"},
        "work": {"title": "The Salt Road", "authors": ["A Made-up Author"]},
        "recording": {"librivox_id": 90003, "ia_identifier": "saltroad_example_librivox", "files": RECORDING_FILES},
        "text": {
            "source_url": "https://aleph.pglaf.org/example/saltroad.txt",
            "source_sha256": "0" * 64,
            "importer": "0.3.0",
            "text_sha256": sha,
            "gutenberg_id": 90003,
            "sentence_count": len(sentences),
            "included": True,
            "start": 0,
            "end": length16(text),
            "included_sha256": sha,
            "text": text,
            "blocks": blocks,
            "chapters": chapters,
            "sentences": sentences,
            "notices": [],
        },
        "timing": {"method": "C", "config": {"recognition": "made-up"}, "files": timing_files, "unread": []},
        "review": {"reviewed": True, "checklist": "2", "reviewed_at": "2026-12-02T12:00:00+00:00", "minutes": 2.0,
                   "problems": [], "verdict": "accepted", "record_sha256": None, "refused_skips": [], "restored": []},
    }


def main() -> None:
    pack = build()
    text = pack["text"]["text"].lower()
    for word, chapter in FACTS.items():
        assert word in text, word
    (HERE / "90003.edition-pack.json").write_text(json.dumps(pack, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    (HERE / "facts.json").write_text(json.dumps({"facts": FACTS}, indent=1) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
