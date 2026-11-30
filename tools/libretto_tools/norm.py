"""Word normalisation, rule N1 of docs/formats.md.

The Kotlin importer applies the same rule to the book text. Both implementations are checked
against testdata/normalization.tsv, so recognised speech and book text compare word for word.
"""
from __future__ import annotations

import unicodedata

_APOSTROPHES = "'’‘ʼ"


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
    """The comparable form of one word: decomposed, accents and apostrophes dropped, lower case."""
    decomposed = unicodedata.normalize("NFKD", word)
    return "".join(char for char in decomposed if _is_word_char(char)).lower()


def words(text: str) -> list[str]:
    """The normalised words of ``text``, in order. Words that normalise to nothing are dropped."""
    result = []
    for start, end in word_spans(text):
        normalized = normalize_word(text[start:end])
        if normalized:
            result.append(normalized)
    return result
