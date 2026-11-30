from pathlib import Path

import pytest

from libretto_tools.norm import normalize_word, word_spans, words
from libretto_tools.text16 import length16, slice16

VECTORS = Path(__file__).resolve().parents[2] / "testdata" / "normalization.tsv"


def cases():
    for line in VECTORS.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        source, _, expected = line.partition("\t")
        yield source, expected.split()


@pytest.mark.parametrize("source,expected", list(cases()))
def test_shared_vectors(source, expected):
    assert words(source) == expected


def test_spans_index_the_original_text():
    text = "Don't stop, Élise."
    assert [text[a:b] for a, b in word_spans(text)] == ["Don't", "stop", "Élise"]


def test_a_trailing_apostrophe_is_not_part_of_the_word():
    assert [("dogs' bones")[a:b] for a, b in word_spans("dogs' bones")] == ["dogs", "bones"]


def test_normalize_word_drops_accents_and_apostrophes():
    assert normalize_word("L’Été") == "lete"


def test_utf16_offsets_cover_characters_outside_the_bmp():
    text = "a\U0001d11eb"  # the musical G clef takes two UTF-16 code units
    assert length16(text) == 4
    assert slice16(text, 3, 4) == "b"
