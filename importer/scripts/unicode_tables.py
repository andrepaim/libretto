"""Generate the importer's own Unicode data for one pinned Unicode version.

The importer must give the same output from the same bytes on a desktop JVM and on Android, but
`Character.getType`, `java.text.Normalizer` and `String.lowercase()` follow the Unicode version
of the runtime, which differs between JDK 17 (Unicode 13) and each Android release. So the
importer carries the little it needs, derived here from the Unicode Character Database:

- the class of each word character of rule N1 (docs/formats.md): upper case (Lu, Lt), lower case
  (Ll), other letter (Lm, Lo) or decimal digit (Nd); everything else is not a word character;
- the normalised form (rule N1, item 3) of every word character whose form is not the character
  itself: its full compatibility decomposition (NFKD), keeping only word characters other than the
  apostrophe U+02BC, each mapped to lower case by its own simple lowercase mapping. Hangul
  syllables decompose by the algorithm of the Unicode standard and are left out of the table.

Nothing else is needed from NFKD: no word character has a non-zero canonical combining class (the
script checks this), so canonical reordering never moves a word character, and the normalised form
of a word is the concatenation of the forms of its characters.

Outputs (both written, and committed):
- importer/src/main/kotlin/libretto/importer/UnicodeTables.kt, read by `Chars` and `Norm`;
- testdata/n1-unicode.txt, the same data as text, which the Kotlin tests compare with the
  generated source and the Python tests compare with `libretto_tools.norm`.

usage: python3 importer/scripts/unicode_tables.py [--ucd UnicodeData.txt] [--download]

The source file is `$LIBRETTO_DATA/unicode/<version>/UnicodeData.txt` (default data/), checked
against the SHA-256 below; `--download` fetches it from unicode.org once if it is missing. When the
Python running this script has the same Unicode version, every result is also checked against
Python's own `unicodedata`.
"""
from __future__ import annotations

import argparse
import hashlib
import os
import sys
import unicodedata
import urllib.request
from pathlib import Path

VERSION = "15.0.0"
UCD_SHA256 = "806e9aed65037197f1ec85e12be6e8cd870fc5608b4de0fffd990f689f376a73"
UCD_URL = f"https://www.unicode.org/Public/{VERSION}/ucd/UnicodeData.txt"
USER_AGENT = "libretto-tools/0.1 (importer unicode tables)"

ROOT = Path(__file__).resolve().parents[2]
KOTLIN_OUT = ROOT / "importer/src/main/kotlin/libretto/importer/UnicodeTables.kt"
TEXT_OUT = ROOT / "testdata/n1-unicode.txt"

CLASSES = {"Lu": "U", "Lt": "U", "Ll": "L", "Lm": "O", "Lo": "O", "Nd": "D"}
DROPPED_WORD_CHARS = {0x02BC}  # MODIFIER LETTER APOSTROPHE: a letter (Lm), but an apostrophe in N1

S_BASE, L_BASE, V_BASE, T_BASE = 0xAC00, 0x1100, 0x1161, 0x11A7
L_COUNT, V_COUNT, T_COUNT = 19, 21, 28
N_COUNT = V_COUNT * T_COUNT
S_COUNT = L_COUNT * N_COUNT
MAX = 0x110000


def hangul(cp: int) -> list[int]:
    s = cp - S_BASE
    out = [L_BASE + s // N_COUNT, V_BASE + (s % N_COUNT) // T_COUNT]
    if s % T_COUNT:
        out.append(T_BASE + s % T_COUNT)
    return out


def source_path(arg: str | None) -> Path:
    if arg:
        return Path(arg)
    data = Path(os.environ.get("LIBRETTO_DATA", ROOT / "data"))
    return data / "unicode" / VERSION / "UnicodeData.txt"


def read_ucd(path: Path, download: bool) -> bytes:
    if not path.exists():
        if not download:
            sys.exit(f"{path} is missing; run with --download to fetch it from unicode.org")
        path.parent.mkdir(parents=True, exist_ok=True)
        request = urllib.request.Request(UCD_URL, headers={"User-Agent": USER_AGENT})
        with urllib.request.urlopen(request, timeout=120) as response:
            path.write_bytes(response.read())
    data = path.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    if digest != UCD_SHA256:
        sys.exit(f"{path}: SHA-256 {digest}, expected {UCD_SHA256}")
    return data


def parse(data: bytes):
    """category, combining class, decomposition and simple lowercase for every assigned code point."""
    category: dict[int, str] = {}
    ccc: dict[int, int] = {}
    decomposition: dict[int, list[int]] = {}
    lower: dict[int, int] = {}
    first = None
    for line in data.decode("ascii").splitlines():
        f = line.split(";")
        cp = int(f[0], 16)
        name = f[1]
        if name.endswith(", First>"):
            first = cp
            continue
        span = range(first, cp + 1) if name.endswith(", Last>") else range(cp, cp + 1)
        first = None
        for c in span:
            category[c] = f[2]
            ccc[c] = int(f[3])
            if f[5] and span.stop - span.start == 1:
                parts = f[5].split()
                if parts[0].startswith("<"):
                    parts = parts[1:]
                decomposition[c] = [int(p, 16) for p in parts]
            if f[13]:
                lower[c] = int(f[13], 16)
    return category, ccc, decomposition, lower


def build(data: bytes):
    category, ccc, decomposition, lower = parse(data)

    def cls(c: int) -> str | None:
        return CLASSES.get(category.get(c, "Cn"))

    def full(c: int) -> list[int]:
        if S_BASE <= c < S_BASE + S_COUNT:
            return hangul(c)
        if c not in decomposition:
            return [c]
        return [x for d in decomposition[c] for x in full(d)]

    for c, k in category.items():
        if cls(c) and ccc[c] != 0:
            sys.exit(f"U+{c:04X} is a word character with combining class {ccc[c]}")

    def form(c: int) -> list[int]:
        out = []
        for d in full(c):
            if cls(d) and d not in DROPPED_WORD_CHARS:
                out.append(lower.get(d, d))
        return out

    ranges: list[list] = []
    for c in range(MAX):
        k = cls(c)
        if k is None:
            continue
        if ranges and ranges[-1][1] == c - 1 and ranges[-1][2] == k:
            ranges[-1][1] = c
        else:
            ranges.append([c, c, k])
    forms = {}
    for c in range(MAX):
        if cls(c) is None or S_BASE <= c < S_BASE + S_COUNT:
            continue
        f = form(c)
        if f != [c]:
            forms[c] = f
    for f in forms.values():
        for x in f:
            if cls(x) is None:
                sys.exit(f"a normalised form contains U+{x:04X}, which is not a word character")
    unassigned: list[list[int]] = []
    for c in range(MAX):
        if c in category:
            continue
        if unassigned and unassigned[-1][1] == c - 1:
            unassigned[-1][1] = c
        else:
            unassigned.append([c, c])
    return ranges, forms, unassigned


def check_against_python(ranges, forms) -> None:
    """With the same Unicode version, Python's unicodedata must give exactly the same tables."""
    if unicodedata.unidata_version != VERSION:
        print(f"python has Unicode {unicodedata.unidata_version}, not {VERSION}: cross-check skipped")
        return
    cls_of = {}
    for a, b, k in ranges:
        for c in range(a, b + 1):
            cls_of[c] = k
    for c in range(MAX):
        if 0xD800 <= c <= 0xDFFF:
            continue
        ch = chr(c)
        k = CLASSES.get(unicodedata.category(ch))
        if k != cls_of.get(c):
            sys.exit(f"U+{c:04X}: class {cls_of.get(c)} here, {k} in Python")
        if k is None:
            continue
        expected = "".join(
            x.lower() for x in unicodedata.normalize("NFKD", ch)
            if CLASSES.get(unicodedata.category(x)) and ord(x) not in DROPPED_WORD_CHARS
        )
        if S_BASE <= c < S_BASE + S_COUNT:
            got = "".join(chr(x) for x in hangul(c))
        else:
            got = "".join(chr(x) for x in forms.get(c, [c]))
        if got != expected:
            sys.exit(f"U+{c:04X}: form {got!r} here, {expected!r} in Python")
    print(f"cross-checked against Python's unicodedata {unicodedata.unidata_version}")


def hexes(values) -> str:
    return " ".join(f"{v:04X}" for v in values)


def write_text(ranges, forms, unassigned) -> str:
    lines = [
        "# Rule N1 (docs/formats.md) over one pinned Unicode version. Generated by",
        "# importer/scripts/unicode_tables.py; do not edit by hand.",
        f"version {VERSION}",
        f"source UnicodeData.txt sha256 {UCD_SHA256}",
        "# C first last class: word characters. class U upper (Lu Lt), L lower (Ll), O other letter (Lm Lo), D digit (Nd)",
        "# F code form...: the normalised form of a word character when it is not the character itself",
        "# H first last: Hangul syllables, whose form is their algorithmic decomposition into jamo",
        "# X first last: code points not assigned in this version",
    ]
    lines += [f"C {a:04X} {b:04X} {k}" for a, b, k in ranges]
    lines += [f"F {c:04X} {hexes(f)}" for c, f in sorted(forms.items())]
    lines.append(f"H {S_BASE:04X} {S_BASE + S_COUNT - 1:04X}")
    lines += [f"X {a:04X} {b:04X}" for a, b in unassigned]
    return "\n".join(lines) + "\n"


def chunks(items: list[str], size: int = 2000) -> list[str]:
    out, current = [], ""
    for item in items:
        if len(current) + len(item) > size:
            out.append(current)
            current = ""
        current += item
    if current:
        out.append(current)
    return out


def write_kotlin(ranges, forms) -> str:
    range_items = [f"{a:X},{b:X},{k};" for a, b, k in ranges]
    form_items = [f"{c:X}:{' '.join(f'{x:X}' for x in f)};" for c, f in sorted(forms.items())]

    def literal(name: str, items: list[str]) -> str:
        body = ",\n".join(f'        "{chunk}"' for chunk in chunks(items))
        return f"    val {name}: List<String> = listOf(\n{body},\n    )\n"

    return (
        "// Generated by importer/scripts/unicode_tables.py from the Unicode Character Database\n"
        f"// {VERSION} (UnicodeData.txt, SHA-256 {UCD_SHA256}).\n"
        "// Do not edit by hand: change the script and run it again.\n"
        "package libretto.importer\n"
        "\n"
        "/** Raw data for [Chars] and [Norm]: see importer/scripts/unicode_tables.py for what it holds. */\n"
        "internal object UnicodeTables {\n"
        f'    const val VERSION = "{VERSION}"\n'
        "\n"
        "    /** `first,last,class;` in hex: the word characters of rule N1 by class (U, L, O, D). */\n"
        + literal("RANGES", range_items)
        + "\n"
        "    /** `code:form;` in hex: the normalised form of a word character that is not itself. */\n"
        + literal("FORMS", form_items)
        + "}\n"
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--ucd", help="path of UnicodeData.txt")
    parser.add_argument("--download", action="store_true", help="fetch UnicodeData.txt if it is missing")
    args = parser.parse_args()
    ranges, forms, unassigned = build(read_ucd(source_path(args.ucd), args.download))
    check_against_python(ranges, forms)
    TEXT_OUT.write_text(write_text(ranges, forms, unassigned), encoding="utf-8")
    KOTLIN_OUT.write_text(write_kotlin(ranges, forms), encoding="utf-8")
    print(f"{len(ranges)} ranges, {len(forms)} forms, {len(unassigned)} unassigned ranges -> {TEXT_OUT.name}, {KOTLIN_OUT.name}")


if __name__ == "__main__":
    main()
