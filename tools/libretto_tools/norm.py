"""Word normalisation, rule N1 of docs/formats.md.

The Kotlin importer applies the same rule to the book text. Both implementations are checked
against testdata/normalization.tsv, so recognised speech and book text compare word for word.

The importer carries its own Unicode data for one pinned version (testdata/n1-unicode.txt), so
that a desktop and a phone agree; this module uses Python's ``unicodedata``. The tests check that
the two agree on every code point assigned in both versions.
"""
from __future__ import annotations

import unicodedata

_APOSTROPHES = "'’‘ʼ"
# MODIFIER LETTER APOSTROPHE is a letter (Lm), so it is a word character, but it is an apostrophe
# and the normalised form drops it like the others.
_DROPPED = "ʼ"


def _is_word_char(char: str) -> bool:
    category = unicodedata.category(char)
    return category[0] == "L" or category == "Nd"


def word_spans(text: str) -> list[tuple[int, int]]:
    """(start, end) of each word in ``text``, as Python string indexes (code points)."""
    spans: list[tuple[int, int]] = []
    start = -1
    size = len(text)
    for index, char in enumerate(text):
        inside = _is_word_char(char) or (
            char in _APOSTROPHES
            and start >= 0
            and index + 1 < size
            and _is_word_char(text[index + 1])
        )
        if inside:
            if start < 0:
                start = index
        elif start >= 0:
            spans.append((start, index))
            start = -1
    if start >= 0:
        spans.append((start, size))
    return spans


def normalize_word(word: str) -> str:
    """The comparable form of one word: decomposed, accents and apostrophes dropped, lower case.

    Character by character: a word character's NFKD decomposition, keeping only word characters
    other than U+02BC, each lower-cased on its own (so no context rule such as the final sigma).
    """
    out = []
    for char in word:
        if not _is_word_char(char):
            continue
        for part in unicodedata.normalize("NFKD", char):
            if _is_word_char(part) and part not in _DROPPED:
                out.append(part.lower())
    return "".join(out)


def words(text: str) -> list[str]:
    """The normalised words of ``text``, in order. Words that normalise to nothing are dropped."""
    result = []
    for start, end in word_spans(text):
        normalized = normalize_word(text[start:end])
        if normalized:
            result.append(normalized)
    return result
