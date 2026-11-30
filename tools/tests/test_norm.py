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


def test_lower_case_has_no_context_rule():
    # A capital sigma at the end of a word becomes σ, as anywhere else: no final-sigma rule,
    # because the platforms apply that rule differently (Java through its word breaker).
    assert normalize_word("ΟΔΟΣ") == "οδοσ"


def test_a_character_that_is_not_a_word_character_contributes_nothing():
    assert normalize_word("½") == ""


TABLE = Path(__file__).resolve().parents[2] / "testdata" / "n1-unicode.txt"


def pinned_table():
    """testdata/n1-unicode.txt: the importer's own Unicode data for rule N1."""
    version, classes, forms, unassigned, hangul = None, {}, {}, set(), range(0)
    for line in TABLE.read_text(encoding="utf-8").splitlines():
        part = line.split()
        if not part or part[0].startswith("#"):
            continue
        if part[0] == "version":
            version = part[1]
        elif part[0] == "C":
            for c in range(int(part[1], 16), int(part[2], 16) + 1):
                classes[c] = part[3]
        elif part[0] == "F":
            forms[int(part[1], 16)] = "".join(chr(int(x, 16)) for x in part[2:])
        elif part[0] == "H":
            hangul = range(int(part[1], 16), int(part[2], 16) + 1)
        elif part[0] == "X":
            unassigned.update(range(int(part[1], 16), int(part[2], 16) + 1))
    return version, classes, forms, unassigned, hangul


def test_python_agrees_with_the_importer_on_every_code_point_assigned_in_both():
    """The importer uses one pinned Unicode version; Python uses its own. On every code point
    both versions assign, the two must give the same word characters and the same forms."""
    import unicodedata

    version, classes, forms, unassigned, hangul = pinned_table()
    assert version and len(classes) > 100_000
    checked = 0
    for c in range(0x110000):
        if 0xD800 <= c <= 0xDFFF or c in unassigned:
            continue
        char = chr(c)
        if unicodedata.category(char) == "Cn":
            continue
        where = f"U+{c:04X} (importer {version}, Python {unicodedata.unidata_version})"
        assert bool(word_spans(char)) == (c in classes), where
        if c in classes:
            expected = forms.get(c)
            if expected is None:
                expected = unicodedata.normalize("NFKD", char) if c in hangul else char
            assert normalize_word(char) == expected, where
        checked += 1
    assert checked > 280_000
