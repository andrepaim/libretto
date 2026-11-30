"""The words of a recognition file (docs/formats.md section 3), normalised by rule N1, with a time
for each.

Method A has only segment times: the words of a segment are spread evenly over its duration.
Method B uses token times: tokens are joined into words (a token whose text starts with a space
starts a word, and so does the first token of a segment) and a word takes the start time of the
token holding its first character and the end time of the token holding its last.
"""
from __future__ import annotations

from dataclasses import dataclass

from . import norm


@dataclass(slots=True)
class HeardWord:
    norm: str
    start_ms: int
    end_ms: int
    segment: int
    from_tokens: bool  # the time comes from token times (method B), not from spreading


def has_tokens(segments: list[dict]) -> bool:
    return any(segment.get("tokens") for segment in segments)


def spread_segment(segment: dict, index: int) -> list[HeardWord]:
    """Method A for one segment: its words spread evenly between its start and end."""
    found = norm.words(segment.get("text") or "")
    start = int(segment["start_ms"])
    end = max(start, int(segment["end_ms"]))
    count = len(found)
    return [
        HeardWord(word, round(start + (end - start) * q / count), round(start + (end - start) * (q + 1) / count),
                  index, False)
        for q, word in enumerate(found)
    ]


def token_words(segment: dict, index: int) -> list[HeardWord]:
    """Method B for one segment: tokens joined into words, each word timed by its tokens."""
    tokens = segment.get("tokens") or []
    groups: list[list[dict]] = []
    for token in tokens:
        text = token.get("text") or ""
        if not groups or text.startswith(" "):
            groups.append([token])
        else:
            groups[-1].append(token)
    out: list[HeardWord] = []
    for group in groups:
        joined = ""
        owner: list[int] = []  # for each character of ``joined``, the token it came from
        for t, token in enumerate(group):
            text = token.get("text") or ""
            joined += text
            owner.extend([t] * len(text))
        for a, b in norm.word_spans(joined):
            word = norm.normalize_word(joined[a:b])
            if not word:
                continue
            first, last = group[owner[a]], group[owner[b - 1]]
            start = int(first["start_ms"])
            out.append(HeardWord(word, start, max(start, int(last["end_ms"])), index, True))
    return out


def heard_words(segments: list[dict], method: str) -> list[HeardWord]:
    """Every recognised word of a file, in order, timed as ``method`` ("A" or "B") says. Under
    method B a segment without tokens falls back to method A."""
    out: list[HeardWord] = []
    for index, segment in enumerate(segments):
        if method == "B" and segment.get("tokens"):
            out.extend(token_words(segment, index))
        else:
            out.extend(spread_segment(segment, index))
    return out
