"""Finding the LibriVox notices in recognised words (proposal section 7, step 5).

Only what is positively identified is reported here: the fixed wording LibriVox asks readers to
say, found by a local alignment that tolerates misrecognised words, and the "End of chapter ..."
closings. Audio that merely failed to match the text is never called a notice.
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from functools import lru_cache

from . import norm

OPENING = tuple(norm.words(
    "This is a LibriVox recording. All LibriVox recordings are in the public domain. "
    "For more information, or to volunteer, please visit librivox.org."
))
SHORT = tuple(norm.words("This LibriVox recording is in the public domain."))

# Words of the opening that a book is unlikely to have close together.
KEYWORDS = frozenset({"librivox", "recording", "recordings", "public", "domain", "volunteer", "information", "visit"})
SEEDS = ("librivox", "domain", "volunteer", "recordings")

# A closing is "end of" followed, within three words, by one of these or by a word of a title.
CLOSING_WORDS = frozenset({
    "chapter", "section", "part", "book", "volume", "story", "stories", "act", "scene", "canto",
    "letter", "introduction", "preface", "prologue", "epilogue", "appendix", "recording", "reading",
    "poem", "chapters", "sections",
})


@dataclass(frozen=True)
class NoticeParams:
    opening_min_share: float = 0.5    # share of the opening's words that must be found
    opening_min_keywords: int = 2     # and how many of them must be KEYWORDS
    short_min_words: int = 5          # words of SHORT that must be found, "public" and "domain" among them
    window: int = 60                  # words searched on each side of a seed word
    similar: float = 0.7              # word similarity (1 - edit distance / length) that counts as a match


@dataclass(frozen=True)
class Found:
    first: int     # index of the first word of the notice
    last: int      # index of the last word, inclusive
    kind: str      # "notice" or "closing"
    conf: float    # share of the template's words found


def _edit_distance(a: str, b: str) -> int:
    if len(a) < len(b):
        a, b = b, a
    previous = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        current = [i]
        for j, cb in enumerate(b, 1):
            current.append(min(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + (ca != cb)))
        previous = current
    return previous[-1]


@lru_cache(maxsize=65536)
def similarity(a: str, b: str) -> float:
    if a == b:
        return 1.0
    if min(len(a), len(b)) < 4:
        return 0.0
    return 1 - _edit_distance(a, b) / max(len(a), len(b))


def _local_alignment(words: list[str], lo: int, hi: int, template: tuple[str, ...], similar: float):
    """Smith-Waterman of ``template`` inside ``words[lo:hi]``: returns (first, last, matched
    template indices) of the best local match, or None."""
    n, m = hi - lo, len(template)
    if n <= 0:
        return None
    score = [[0] * (m + 1) for _ in range(n + 1)]
    best, best_cell = 0, None
    for i in range(1, n + 1):
        w = words[lo + i - 1]
        row, above = score[i], score[i - 1]
        for j in range(1, m + 1):
            hit = similarity(w, template[j - 1]) >= similar
            value = max(0, above[j - 1] + (2 if hit else -1), above[j] - 1, row[j - 1] - 1)
            row[j] = value
            if value > best:
                best, best_cell = value, (i, j)
    if best_cell is None:
        return None
    i, j = best_cell
    matched: list[tuple[int, int]] = []
    while i > 0 and j > 0 and score[i][j] > 0:
        w = words[lo + i - 1]
        hit = similarity(w, template[j - 1]) >= similar
        if score[i][j] == score[i - 1][j - 1] + (2 if hit else -1):
            if hit:
                matched.append((lo + i - 1, j - 1))
            i, j = i - 1, j - 1
        elif score[i][j] == score[i - 1][j] - 1:
            i -= 1
        else:
            j -= 1
    if not matched:
        return None
    matched.reverse()
    return matched[0][0], matched[-1][0], {t for _, t in matched}


def find_notices(words: list[str], params: NoticeParams = NoticeParams()) -> list[Found]:
    """The LibriVox notices in ``words`` (normalised recognised words), in order."""
    seeds = [i for i, w in enumerate(words) if any(similarity(w, s) >= params.similar for s in SEEDS)]
    windows: list[list[int]] = []
    for i in seeds:
        lo, hi = max(0, i - params.window), min(len(words), i + params.window)
        if windows and lo <= windows[-1][1]:
            windows[-1][1] = hi
        else:
            windows.append([lo, hi])
    found: list[Found] = []
    for lo, hi in windows:
        found.extend(_in_window(words, lo, hi, params))
    found.sort(key=lambda f: f.first)
    return found


def _in_window(words: list[str], lo: int, hi: int, params: NoticeParams) -> list[Found]:
    out: list[Found] = []
    masked = list(words)
    for template in (OPENING, SHORT):
        while True:
            hit = _local_alignment(masked, lo, hi, template, params.similar)
            if hit is None:
                break
            first, last, matched = hit
            names = {template[t] for t in matched}
            if template is OPENING:
                ok = (len(matched) >= params.opening_min_share * len(template)
                      and len(names & KEYWORDS) >= params.opening_min_keywords)
            else:
                ok = len(matched) >= params.short_min_words and {"public", "domain"} <= names
            if not ok:
                break
            out.append(Found(first, last, "notice", round(len(matched) / len(template), 3)))
            for i in range(first, last + 1):
                masked[i] = "\x00"
    return out


STRICT_CLOSING = frozenset({"chapter", "section", "part", "book", "volume", "act", "canto"})
NUMBER_WORDS = frozenset(
    "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen "
    "sixteen seventeen eighteen nineteen twenty thirty forty fifty sixty seventy eighty ninety "
    "hundred first second third fourth fifth sixth seventh eighth ninth tenth".split()
)
_ROMAN = re.compile(r"[ivxlc]+")


def _is_number(word: str) -> bool:
    return word.isdigit() or word in NUMBER_WORDS or bool(_ROMAN.fullmatch(word))


def find_closings(words: list[str], params: NoticeParams = NoticeParams()) -> list[Found]:
    """"End of chapter|section|part ... <number>": wording no book says without "the", so it can
    be taken out before the words are aligned with the text. The keyword may be misrecognised
    ("chater")."""
    out = []
    for i in range(len(words) - 2):
        if words[i] == "end" and words[i + 1] == "of" and any(
            similarity(words[i + 2], key) >= params.similar for key in STRICT_CLOSING
        ):
            last = i + 2
            while last + 1 < len(words) and last - i < 5 and _is_number(words[last + 1]):
                last += 1
            if last == i + 2 and last + 1 < len(words) and not any(
                similarity(words[last + 1], key) >= params.similar for key in STRICT_CLOSING
            ):
                last += 1  # the number, misheard ("end of chapter ane"), unless a heading follows at once
            out.append(Found(i, last, "closing", 1.0))
    return out


def closing_at(words: list[str], i: int, title_words: frozenset[str] = frozenset()) -> bool:
    """Whether a closing ("End of chapter three", "End of The Crocodile") starts at ``words[i]``."""
    if i + 2 >= len(words) or words[i] != "end" or words[i + 1] != "of":
        return False
    following = words[i + 2 : i + 5]
    return any(w in CLOSING_WORDS or w in title_words for w in following)
