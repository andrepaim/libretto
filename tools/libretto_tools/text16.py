"""Offsets in docs/formats.md count UTF-16 code units, as Kotlin and JavaScript strings do.

Python strings index by code point, so text outside the Basic Multilingual Plane needs converting.
"""
from __future__ import annotations


def slice16(text: str, start: int, end: int) -> str:
    """``text[start:end]`` where start and end are UTF-16 code unit offsets."""
    return text.encode("utf-16-le")[start * 2 : end * 2].decode("utf-16-le")


def length16(text: str) -> int:
    """The length of ``text`` in UTF-16 code units."""
    return len(text.encode("utf-16-le")) // 2
