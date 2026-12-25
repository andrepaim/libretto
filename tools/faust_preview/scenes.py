"""Prepare scene navigation for Taylor's Faust I without changing any source words or sentence IDs."""

import bisect
import json
import re
from pathlib import Path


def read(path):
    return json.loads(Path(path).read_bytes())


def scenes(e):
    assert (
        e["source"]["sha256"]
        == "840e94c5694ce6b66ad6e2ebd2ffabea845297bc0cd50604d2587b5c6079791b"
    )
    assert e["importer"] == "0.3.0"
    blocks = e["blocks"]
    assert len(e["text"].encode("utf-16-le")) == 2 * len(e["text"])

    def label(i):
        b = blocks[i]
        return e["text"][b["start"] : b["end"]]

    sections = [
        (64, "Dedication"),
        (71, "Prelude at the Theatre"),
        (95, "Prologue in Heaven"),
    ]
    assert all(
        s in label(i).lower()
        for i, s in [(64, "dedication"), (71, "prelude"), (95, "prologue")]
    )
    titles = [
        "Night",
        "Before the City-Gate",
        "The Study (The Exorcism)",
        "The Study (The Compact)",
        "Auerbach’s Cellar in Leipzig",
        "Witches’ Kitchen",
        "A Street",
        "Evening",
        "Promenade",
        "The Neighbor’s House",
        "A Street",
        "Garden",
        "A Garden-Arbor",
        "Forest and Cavern",
        "Margaret’s Room",
        "Martha’s Garden",
        "At the Fountain",
        "Donjon (Margaret’s Prayer)",
        "Night (Valentine’s Death)",
        "Cathedral",
        "Walpurgis-Night",
        "Walpurgis-Night’s Dream",
        "Dreary Day, a Field",
        "Night, Open Field",
        "Dungeon",
    ]
    roman = "I II III IV V VI VII VIII IX X XI XII XIII XIV XV XVI XVII XVIII XIX XX XXI XXII XXIII XXIV XXV".split()
    heads = [
        i
        for i, b in enumerate(blocks)
        if i >= 138 and b["kind"] == "heading" and re.fullmatch("[XVI]+", label(i))
    ]
    assert [label(i) for i in heads] == roman
    sections += [
        (137 if n == 0 else i, roman[n] + ". " + titles[n]) for n, i in enumerate(heads)
    ]
    starts = [i for i, _ in sections]
    chapters = e["chapters"][:4]
    for c in chapters:
        c["end"] = min(c["end"], blocks[63]["end"])
    for (index, title), end in zip(sections, starts[1:] + [len(blocks)]):
        chapters.append(
            dict(
                title=title,
                level=1,
                start=blocks[index]["start"],
                end=blocks[end - 1]["end"],
            )
        )
    for i, b in enumerate(blocks):
        if i >= 64:
            b["chapter"] = 3 + bisect.bisect_right(starts, i)
    e["chapters"] = chapters
    e["importer"] += "+faust-scenes.1"
    return e


if __name__ == "__main__":
    d = Path("data/texts/14591")
    (d / "scenes.json").write_text(
        json.dumps(scenes(read(d / "edition.json")), ensure_ascii=False)
    )
