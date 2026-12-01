#!/usr/bin/env python3
"""Writes the Libretto Phase 1 mockups, their colour tokens and design/palette.md.

The pages are plain HTML that open from the file system: nothing is fetched and nothing needs
building to view them. This script only keeps the many phone frames consistent with each other.
Edit it, then run it again:

    python3 design/mockups/generate.py           # write the files
    python3 design/mockups/generate.py --check   # fail if a written file is out of date

Standard library only.
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
DESIGN = HERE.parent

# =====================================================================================  palette
# (token, light, dark, use). Every colour on the phone screens is one of these.
PALETTE = [
    ("bg", "#FAF6EE", "#12110F", "The page behind every screen"),
    ("s1", "#F3EEE4", "#1B1A17", "Cards, the navigation bar, the reading dock"),
    ("s2", "#EDE6D9", "#24221F", "Sheets, banners, the search field"),
    ("s3", "#E4DBCB", "#2F2C28", "Mini player, pills, the Transcript label, pressed sentence"),
    ("s4", "#D9CFBD", "#3B3733", "Switch track when off"),
    ("text", "#1D1915", "#F1ECE4", "Interface text and icons; the play button's circle"),
    ("muted", "#665D52", "#ADA597", "Secondary text: authors, times, states"),
    ("outline", "#857C70", "#7F776B", "Borders that must be seen: chips, the Text available label, radio buttons"),
    ("divider", "#D8CEBE", "#38342F", "Dividers and empty progress tracks (decorative)"),
    ("accent", "#2D55A0", "#9DB8F2", "The one filled button per screen, links, progress, the current step"),
    ("on-accent", "#FFFFFF", "#0D1F44", "Text and icons on the accent"),
    ("accent-container", "#DCE5F7", "#22324F", "The Read-along ready label, tonal buttons, selected chips and tabs"),
    ("on-accent-container", "#0F2650", "#D7E2FB", "Text on accent-container"),
    ("read-bg", "#FBF7EF", "#12110F", "The page of the reader"),
    ("read-text", "#211D18", "#E4DED3", "Book text. In dark it is a little softer than the interface text, for long reading"),
    ("read-muted", "#6E6559", "#A39B8E", "Chapter numbers, passages not read aloud, markers in the text"),
    ("lit-bg", "#7186AE", "#4F6B9C", "The band behind the sentence being spoken"),
    ("lit-text", "#120F0B", "#FAF6EF", "The sentence being spoken"),
    ("place", "#2D55A0", "#9DB8F2", "The 'Your place' bar and underline where text and audio are not linked"),
    ("error", "#A8281F", "#FF8A80", "Errors and a part that lost its read-along"),
    ("success", "#2E6B3A", "#8FD9A0", "'On this phone', a check passed"),
    ("inverse", "#2E2A25", "#EDE7DD", "The Undo chip"),
    ("on-inverse", "#F3EEE6", "#24211D", "Text on the Undo chip"),
    ("inverse-accent", "#A9C2F5", "#2D55A0", "The Undo action"),
    ("tile-1", "#34466B", "#3B4A6B", "Cover tile"),
    ("tile-2", "#6B3434", "#6B3B3B", "Cover tile"),
    ("tile-3", "#36543F", "#3E5A4A", "Cover tile"),
    ("tile-4", "#5A4628", "#5A4A32", "Cover tile"),
    ("tile-5", "#463A5C", "#4A3D5E", "Cover tile"),
    ("tile-6", "#2A5055", "#2F5458", "Cover tile"),
    ("tile-text", "#FBF7EF", "#F6F1E7", "Title and author on a cover tile"),
    ("lock-bg", "#1E2633", "#141A24", "Mockups only: a stand-in for the phone's lock screen"),
    ("lock-text", "#F3EEE6", "#F3EEE6", "Mockups only: lock screen clock"),
    ("desk", "#E6E0D5", "#050505", "Mockups only: the page around the phones"),
]

# (foreground, background, kind, where). Each pair is checked in both themes.
PAIRS = [
    ("text", "bg", "body", "Interface text on the page"),
    ("text", "s1", "body", "Text on cards, the navigation bar and the dock"),
    ("text", "s2", "body", "Text on sheets and banners"),
    ("text", "s3", "body", "Mini player, pills, the Transcript label"),
    ("muted", "bg", "body", "Secondary text on the page"),
    ("muted", "s1", "body", "Secondary text on cards and the dock"),
    ("muted", "s2", "body", "Secondary text on sheets"),
    ("muted", "s3", "body", "Secondary text on the mini player"),
    ("read-text", "read-bg", "body", "Book text"),
    ("read-muted", "read-bg", "body", "Chapter numbers, passages not read aloud, markers"),
    ("read-muted", "s1", "body", "The skipped-notice line in the text"),
    ("lit-text", "lit-bg", "body", "The sentence being spoken"),
    ("accent", "bg", "body", "Links and text buttons on the page"),
    ("accent", "s1", "body", "Text buttons on cards and the dock; the dock's progress line"),
    ("accent", "s2", "body", "Text buttons on sheets"),
    ("accent", "read-bg", "body", "The current marker in the text"),
    ("on-accent", "accent", "body", "The filled button"),
    ("on-accent-container", "accent-container", "body", "Read-along ready label, tonal buttons, selected chips"),
    ("error", "bg", "body", "Errors on the page"),
    ("error", "s3", "body", "The label of a part without read-along"),
    ("success", "bg", "body", "'On this phone' on the player"),
    ("success", "s1", "body", "'On this phone' on cards"),
    ("on-inverse", "inverse", "body", "Undo chip text"),
    ("inverse-accent", "inverse", "body", "Undo action"),
    ("bg", "text", "body", "The play icon inside the play button"),
    ("tile-text", "tile-1", "body", "Cover tile"),
    ("tile-text", "tile-2", "body", "Cover tile"),
    ("tile-text", "tile-3", "body", "Cover tile"),
    ("tile-text", "tile-4", "body", "Cover tile"),
    ("tile-text", "tile-5", "body", "Cover tile"),
    ("tile-text", "tile-6", "body", "Cover tile"),
    ("lock-text", "lock-bg", "large", "Lock screen clock (mockups only)"),
    ("lit-bg", "read-bg", "non-text", "The lit band against the text around it"),
    ("place", "read-bg", "non-text", "The 'Your place' bar and underline"),
    ("outline", "bg", "non-text", "Chip and label borders on the page"),
    ("outline", "s1", "non-text", "Borders on cards"),
    ("outline", "s2", "non-text", "Sheet handle and borders on sheets"),
    ("text", "s1", "non-text", "The play button against the dock"),
    ("accent", "divider", "non-text", "Progress against its empty track"),
]
NEEDS = {"body": 4.5, "large": 3.0, "non-text": 3.0}


def luminance(colour: str) -> float:
    channels = []
    for i in (1, 3, 5):
        c = int(colour[i:i + 2], 16) / 255
        channels.append(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4)
    return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]


def ratio(a: str, b: str) -> float:
    la, lb = luminance(a), luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)


def theme_colours() -> dict[str, dict[str, str]]:
    return {"light": {t: l for t, l, _, _ in PALETTE}, "dark": {t: d for t, _, d, _ in PALETTE}}


def tokens_css() -> str:
    colours = theme_colours()

    def block(theme: str) -> str:
        lines = [f"  --{t}: {v.lower()};" for t, v in colours[theme].items()]
        extra = {"light": ["  --scrim: rgba(29, 25, 21, .42);", "  --shadow: rgba(29, 25, 21, .18);", "  color-scheme: light;"],
                 "dark": ["  --scrim: rgba(0, 0, 0, .6);", "  --shadow: rgba(0, 0, 0, .55);", "  color-scheme: dark;"]}[theme]
        return "\n".join(lines + extra)

    return (
        "/* Written by generate.py from its PALETTE; design/palette.md lists the same values and their contrast. */\n"
        f':root[data-theme="dark"] {{\n{block("dark")}\n}}\n'
        f':root, :root[data-theme="light"] {{\n{block("light")}\n}}\n'
        f'@media (prefers-color-scheme: dark) {{\n:root:not([data-theme]) {{\n{block("dark")}\n}}\n}}\n'
    )


def palette_md() -> str:
    colours = theme_colours()
    out = [
        "# Libretto palette",
        "",
        "Written by `design/mockups/generate.py`; the mockups' `assets/tokens.css` is written from the same list, and `tools/tests/test_mockups.py` recomputes every ratio below.",
        "",
        "## How it relates to DistillPod",
        "",
        "DistillPod's Ember palette is warm-neutral chrome with one amber accent, kept for its main action. Libretto keeps the warm-neutral surfaces, the way the roles are used (one accent, one filled button per screen, warm grey text) and the same corner and spacing scale, so the two read as siblings. Its own colour is a lapis blue, the colour of ink, in place of amber, and its surfaces are a shade warmer in light (paper) and a shade lighter in dark. Apart from white, none of the values is one of DistillPod's.",
        "",
        "The reader has its own three tokens: `read-bg`, `read-text` and `read-muted`. In dark, book text is a little softer than interface text (14:1 instead of 16:1), which is easier over hours. The lit sentence is a band of `lit-bg`, strong enough to be told from the text around it at 3:1, with the sentence in `lit-text` on it at 4.5:1 or more. A band that meets both has to be a middle tone in both themes; see README.md, which lists this as the first matter of taste.",
        "",
        "Light and dark follow the phone's setting. Material You wallpaper colours are not used, as in DistillPod: they would replace the lit band's colour with one that has not been checked.",
        "",
        "## Tokens",
        "",
        "| Token | Light | Dark | Used for |",
        "|---|---|---|---|",
    ]
    for t, light, dark, use in PALETTE:
        out.append(f"| `{t}` | `{light}` | `{dark}` | {use} |")
    out += [
        "",
        "Two values in the stylesheet are not colours of their own: the scrim behind a sheet and the shadow under a floating pill, both black or ink at partial opacity.",
        "",
        "## Contrast",
        "",
        "WCAG 2 contrast ratio, from the relative luminance of each colour. Body text needs 4.5:1; large text and the parts of the interface that must be seen (borders, the lit band against its neighbours, a progress line) need 3:1.",
        "",
        "| Theme | Foreground | Background | Kind | Ratio | Needs | Where |",
        "|---|---|---|---|---|---|---|",
    ]
    for theme in ("light", "dark"):
        for fg, bg, kind, where in PAIRS:
            r = ratio(colours[theme][fg], colours[theme][bg])
            need = NEEDS[kind]
            if r < need:
                raise SystemExit(f"{theme} {fg} on {bg}: {r:.2f} is below {need}")
            out.append(f"| {theme} | `{fg}` | `{bg}` | {kind} | {r:.2f}:1 | {need:g}:1 | {where} |")
    out += [
        "",
        "## Not checked here",
        "",
        "- Text drawn over a cover tile is always `tile-text`, and tiles never carry body text smaller than 9.5 sp (the author line, set in capitals with wide spacing). Real cover art, if it is ever used, needs its own scrim.",
        "- Disabled controls are not used in the mockups; a control that cannot act is left out and the reason is said in words.",
        "",
    ]
    return "\n".join(out)


# =====================================================================================  icons
ICONS = {
    "back": '<path d="M15 5l-7 7 7 7" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>',
    "down": '<path d="M6 9l6 6 6-6" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>',
    "close": '<path d="M6 6l12 12M18 6L6 18" stroke-width="2" stroke-linecap="round"/>',
    "more": '<g fill="currentColor" stroke="none"><circle cx="12" cy="5" r="1.8"/><circle cx="12" cy="12" r="1.8"/><circle cx="12" cy="19" r="1.8"/></g>',
    "search": '<circle cx="11" cy="11" r="6.5" stroke-width="2"/><path d="M16 16l4.5 4.5" stroke-width="2" stroke-linecap="round"/>',
    "home": '<path d="M4 11l8-6.5 8 6.5V20h-5v-5.5h-6V20H4z" stroke-width="1.8" stroke-linejoin="round"/>',
    "books": '<path d="M5 4h3v16H5zM10 4h3v16h-3zM15.2 5.2l2.9-.8 3.6 14.6-2.9.8z" stroke-width="1.7" stroke-linejoin="round"/>',
    "play": '<path d="M8 5.5v13l10.5-6.5z" fill="currentColor" stroke="none"/>',
    "pause": '<path d="M7 5h3.5v14H7zM13.5 5H17v14h-3.5z" fill="currentColor" stroke="none"/>',
    "replay": '<path d="M12 3.2a8.8 8.8 0 1 1-8.3 5.9" stroke-width="1.7" stroke-linecap="round"/><path d="M3.2 3.8l.5 5.3 5.2-1" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>',
    "back15": '<path d="M12 3.2a8.8 8.8 0 1 1-8.3 5.9" stroke-width="1.7" stroke-linecap="round"/><path d="M3.2 3.8l.5 5.3 5.2-1" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/><text x="12.4" y="15.6" font-size="8" font-weight="700" text-anchor="middle" fill="currentColor" stroke="none" font-family="sans-serif">15</text>',
    "fwd30": '<path d="M12 3.2a8.8 8.8 0 1 0 8.3 5.9" stroke-width="1.7" stroke-linecap="round"/><path d="M20.8 3.8l-.5 5.3-5.2-1" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/><text x="11.6" y="15.6" font-size="8" font-weight="700" text-anchor="middle" fill="currentColor" stroke="none" font-family="sans-serif">30</text>',
    "forward": '<path d="M12 4.5a7.5 7.5 0 1 0 7.1 5.1" stroke-width="1.8" stroke-linecap="round"/><path d="M19.8 4.8l-.7 4.9-4.8-.9" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/>',
    "prev-s": '<path d="M6 5v14" stroke-width="2" stroke-linecap="round"/><path d="M18 5.5v13L8.5 12z" fill="currentColor" stroke="none"/>',
    "next-s": '<path d="M18 5v14" stroke-width="2" stroke-linecap="round"/><path d="M6 5.5v13L15.5 12z" fill="currentColor" stroke="none"/>',
    "moon": '<path d="M19 14.5A7.5 7.5 0 0 1 9.5 5a7.5 7.5 0 1 0 9.5 9.5z" stroke-width="1.8" stroke-linejoin="round"/>',
    "download": '<path d="M12 4v11M7.5 10.5L12 15l4.5-4.5M5 19.5h14" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"/>',
    "check": '<path d="M5 12.5l4.5 4.5L19 7.5" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/>',
    "chev": '<path d="M9 6l6 6-6 6" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>',
    "contents": '<path d="M5 7h14M5 12h14M5 17h9" stroke-width="2" stroke-linecap="round"/>',
    "textsize": '<path d="M3 18l4.5-12L12 18M4.6 14h5.8M14 18l3-8 3 8M15 15.5h4" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>',
    "spark": '<path d="M11 3c.8 4.6 2.4 6.2 7 7-4.6.8-6.2 2.4-7 7-.8-4.6-2.4-6.2-7-7 4.6-.8 6.2-2.4 7-7z" fill="currentColor" stroke="none"/><path d="M18.5 15c.3 1.8.9 2.4 2.7 2.7-1.8.3-2.4.9-2.7 2.7-.3-1.8-.9-2.4-2.7-2.7 1.8-.3 2.4-.9 2.7-2.7z" fill="currentColor" stroke="none"/>',
    "follow": '<circle cx="12" cy="12" r="2.6" fill="currentColor" stroke="none"/><circle cx="12" cy="12" r="6.5" stroke-width="1.8"/><path d="M12 2.5v3M12 18.5v3M2.5 12h3M18.5 12h3" stroke-width="2" stroke-linecap="round"/>',
    "up": '<path d="M12 19V6M6.5 11.5L12 6l5.5 5.5" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/>',
    "bookmark": '<path d="M7 4h10v16l-5-3.5L7 20z" stroke-width="1.8" stroke-linejoin="round"/>',
    "headphones": '<path d="M4 15v-3a8 8 0 0 1 16 0v3" stroke-width="1.8"/><path d="M4 14h3v6H5a1 1 0 0 1-1-1zM20 14h-3v6h2a1 1 0 0 0 1-1z" stroke-width="1.8" stroke-linejoin="round"/>',
    "book": '<path d="M12 7c-2-1.6-4.7-2.2-8-2v13c3.3-.2 6 .4 8 2 2-1.6 4.7-2.2 8-2V5c-3.3-.2-6 .4-8 2zM12 7v13" stroke-width="1.7" stroke-linejoin="round"/>',
    "wave": '<path d="M4 11v2M8 8v8M12 5v14M16 9v6M20 11v2" stroke-width="2" stroke-linecap="round"/>',
    "info": '<circle cx="12" cy="12" r="8.5" stroke-width="1.8"/><path d="M12 11v5.5" stroke-width="2" stroke-linecap="round"/><circle cx="12" cy="7.8" r="1.2" fill="currentColor" stroke="none"/>',
    "history": '<path d="M4.5 12a7.5 7.5 0 1 0 2.2-5.3" stroke-width="1.8" stroke-linecap="round"/><path d="M4.2 4.2v3.6h3.6" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/><path d="M12 8v4.5l3 2" stroke-width="1.8" stroke-linecap="round"/>',
    "chat": '<path d="M5 5h14v10H10l-4 4v-4H5z" stroke-width="1.8" stroke-linejoin="round"/>',
    "person": '<circle cx="12" cy="8.5" r="3.5" stroke-width="1.8"/><path d="M5 20c.8-4 3.5-6 7-6s6.2 2 7 6" stroke-width="1.8" stroke-linecap="round"/>',
    "explain": '<path d="M9 18h6M10 21h4M12 3a6 6 0 0 0-3.5 10.9c.6.5 1 1.2 1 2.1h5c0-.9.4-1.6 1-2.1A6 6 0 0 0 12 3z" stroke-width="1.7" stroke-linejoin="round"/>',
    "flag": '<path d="M6 21V4M6 4h11l-2 4 2 4H6" stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round"/>',
    "filter": '<path d="M4 7h10M18 7h2M4 17h4M12 17h8" stroke-width="2" stroke-linecap="round"/><circle cx="16" cy="7" r="2" stroke-width="1.8"/><circle cx="10" cy="17" r="2" stroke-width="1.8"/>',
    "globe": '<circle cx="12" cy="12" r="8.5" stroke-width="1.7"/><path d="M3.5 12h17M12 3.5c2.5 2.6 3.5 5.4 3.5 8.5s-1 5.9-3.5 8.5c-2.5-2.6-3.5-5.4-3.5-8.5s1-5.9 3.5-8.5z" stroke-width="1.5"/>',
    "highlight": '<path d="M14 4l6 6-8 8H6v-6z" stroke-width="1.8" stroke-linejoin="round"/><path d="M4 21h16" stroke-width="1.8" stroke-linecap="round"/>',
    "skip": '<path d="M5 6v12l7-6zM12 6v12l7-6z" fill="currentColor" stroke="none"/>',
    "swap": '<path d="M7 7.5h12l-3.5-3.5M17 16.5H5l3.5 3.5" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/>',
    "pin": '<path d="M12 21s-6-5.5-6-11a6 6 0 0 1 12 0c0 5.5-6 11-6 11z" stroke-width="1.8"/><circle cx="12" cy="10" r="2.2" stroke-width="1.8"/>',
    "copy": '<rect x="8" y="8" width="11" height="12" rx="2" stroke-width="1.8"/><path d="M5 16V5a1 1 0 0 1 1-1h9" stroke-width="1.8" stroke-linecap="round"/>',
    "send": '<path d="M4 12l16-8-6 16-2.5-6.5z" stroke-width="1.8" stroke-linejoin="round"/>',
    "settings": '<circle cx="12" cy="12" r="3" stroke-width="1.8"/><path d="M12 3v2.5M12 18.5V21M3 12h2.5M18.5 12H21M5.6 5.6l1.8 1.8M16.6 16.6l1.8 1.8M5.6 18.4l1.8-1.8M16.6 7.4l1.8-1.8" stroke-width="1.8" stroke-linecap="round"/>',
}


def icon(name: str, cls: str = "i") -> str:
    assert name in ICONS, name
    return f'<svg class="{cls}" aria-hidden="true"><use href="#i-{name}"/></svg>'


SPRITE = ('<svg class="sprite" aria-hidden="true" width="0" height="0"><defs>'
          + "".join(f'<symbol id="i-{k}" viewBox="0 0 24 24">{v}</symbol>' for k, v in ICONS.items())
          + "</defs></svg>")

# =====================================================================================  books
# Sample text from public-domain editions, a few sentences each. The Crocodile is Constance
# Garnett's translation (1918), quoted from memory: check it against the edition before it is
# used anywhere but a mockup.
TEXT = {
    # Alice's Adventures in Wonderland, Chapter I
    "a1": "Alice was beginning to get very tired of sitting by her sister on the bank, and of having nothing to do: once or twice she had peeped into the book her sister was reading, but it had no pictures or conversations in it, “and what is the use of a book,” thought Alice “without pictures or conversations?”",
    "a2": "So she was considering in her own mind (as well as she could, for the hot day made her feel very sleepy and stupid), whether the pleasure of making a daisy-chain would be worth the trouble of getting up and picking the daisies, when suddenly a White Rabbit with pink eyes ran close by her.",
    "a3": "There was nothing so very remarkable in that; nor did Alice think it so very much out of the way to hear the Rabbit say to itself, “Oh dear! Oh dear! I shall be late!” (when she thought it over afterwards, it occurred to her that she ought to have wondered at this, but at the time it all seemed quite natural); but when the Rabbit actually took a watch out of its waistcoat-pocket, and looked at it, and then hurried on, Alice started to her feet, for it flashed across her mind that she had never before seen a rabbit with either a waistcoat-pocket, or a watch to take out of it, and burning with curiosity, she ran across the field after it, and fortunately was just in time to see it pop down a large rabbit-hole under the hedge.",
    "a4": "In another moment down went Alice after it, never once considering how in the world she was to get out again.",
    "a5": "The rabbit-hole went straight on like a tunnel for some way, and then dipped suddenly down, so suddenly that Alice had not a moment to think about stopping herself before she found herself falling down a very deep well.",
    "a6": "Either the well was very deep, or she fell very slowly, for she had plenty of time as she went down to look about her and to wonder what was going to happen next.",
    "a7": "First, she tried to look down and make out what she was coming to, but it was too dark to see anything; then she looked at the sides of the well, and noticed that they were filled with cupboards and book-shelves; here and there she saw maps and pictures hung upon pegs.",
    "a8": "She took down a jar from one of the shelves as she passed; it was labelled “ORANGE MARMALADE”, but to her great disappointment it was empty: she did not like to drop the jar for fear of killing somebody underneath, so managed to put it into one of the cupboards as she fell past it.",
    "a9": "“Well!” thought Alice to herself, “after such a fall as this, I shall think nothing of tumbling down stairs!",
    "a10": "How brave they’ll all think me at home!",
    "a11": "Why, I wouldn’t say anything about it, even if I fell off the top of the house!”",
    "a12": "(Which was very likely true.)",
    "a13": "Down, down, down.",
    "a14": "Would the fall never come to an end?",
    "a15": "“I wonder how many miles I’ve fallen by this time?” she said aloud.",
    # Chapter II
    "b1": "“Curiouser and curiouser!” cried Alice (she was so much surprised, that for the moment she quite forgot how to speak good English); “now I’m opening out like the largest telescope that ever was!",
    "b2": "Good-bye, feet!” (for when she looked down at her feet, they seemed to be almost out of sight, they were getting so far off).",
    "b3": "“Oh, my poor little feet, I wonder who will put on your shoes and stockings for you now, dears?",
    "b4": "I’m sure I shan’t be able!",
    "b5": "I shall be a great deal too far off to trouble myself about you: you must manage the best way you can;—but I must be kind to them,” thought Alice, “or perhaps they won’t walk the way I want to go!",
    "b6": "Let me see: I’ll give them a new pair of boots every Christmas.”",
    "b7": "And she went on planning to herself how she would manage it.",
    "b8": "“They must go by the carrier,” she thought; “and how funny it’ll seem, sending presents to one’s own feet!",
    "b9": "And how odd the directions will look!",
    # Frankenstein, Letters 1 and 2
    "f0": "St. Petersburgh, Dec. 11th, 17—.",
    "f00": "TO Mrs. Saville, England.",
    "f1": "You will rejoice to hear that no disaster has accompanied the commencement of an enterprise which you have regarded with such evil forebodings.",
    "f2": "I arrived here yesterday, and my first task is to assure my dear sister of my welfare and increasing confidence in the success of my undertaking.",
    "f3": "I am already far north of London, and as I walk in the streets of Petersburgh, I feel a cold northern breeze play upon my cheeks, which braces my nerves and fills me with delight.",
    "f4": "Do you understand this feeling?",
    "f5": "This breeze, which has travelled from the regions towards which I am advancing, gives me a foretaste of those icy climes.",
    "f6": "Inspirited by this wind of promise, my daydreams become more fervent and vivid.",
    "f7": "I try in vain to be persuaded that the pole is the seat of frost and desolation; it ever presents itself to my imagination as the region of beauty and delight.",
    "f20": "Archangel, 28th March, 17—.",
    "f8": "How slowly the time passes here, encompassed as I am by frost and snow!",
    "f9": "Yet a second step is taken towards my enterprise.",
    "f10": "I have hired a vessel and am occupied in collecting my sailors; those whom I have already engaged appear to be men on whom I can depend and are certainly possessed of dauntless courage.",
    # The Crocodile, I
    "c1": "On the thirteenth of January of this present year, 1865, at half-past twelve in the day, Elena Ivanovna, the wife of Ivan Matveitch, my cultured friend, a colleague in the same department, and to some extent a distant relation, too, expressed the desire to see the crocodile now on view at a fixed charge in the Arcade.",
    "c2": "As Ivan Matveitch had already in his pocket his ticket for a tour abroad (not so much for the sake of his health as for the improvement of his mind), and was consequently free from his official duties and had nothing whatever to do that morning, he offered no objection to his wife’s irresistible fancy, but was positively aflame with curiosity himself.",
    "c3": "“A capital idea!” he said, with the utmost satisfaction.",
    "c4": "“We’ll have a look at the crocodile!",
    "c5": "On the eve of visiting Europe it is as well to acquaint ourselves on the spot with its indigenous inhabitants.”",
    "c6": "And with these words, taking his wife’s arm, he set off with her at once for the Arcade.",
    "c7": "I joined them, as I usually do, being an intimate friend of the family.",
    "c8": "I have never seen Ivan Matveitch in a more agreeable frame of mind than he was on that memorable morning—how true it is that we know not beforehand the fate that awaits us!",
    "c9": "On entering the Arcade he was at once full of admiration for the splendours of the building, and when we reached the shop in which the monster lately brought to Petersburg was being exhibited, he volunteered to pay the quarter-rouble for me to the crocodile owner—a thing which has never happened before.",
    "c10": "Walking into a little room, we observed that besides the crocodile there were in it parrots of the species known as cockatoos, and also a group of monkeys in a special case in a recess.",
    "c11": "Near the entrance, along the left wall stood a big tin tank that looked like a bath covered with a thin iron grating, filled with water to the depth of two inches.",
    "c12": "In this shallow pool was kept a huge crocodile, which lay like a log absolutely motionless and apparently deprived of all its faculties by our damp climate, so inhospitable to foreign visitors.",
}

ALICE_CONTENTS = ("other", "Contents · not read aloud", ["CHAPTER I. Down the Rabbit-Hole", "CHAPTER II. The Pool of Tears",
                                                         "CHAPTER III. A Caucus-Race and a Long Tale", "CHAPTER IV. The Rabbit Sends in a Little Bill", "…"])
ALICE_1 = [("h", "Chapter I", "Down the Rabbit-Hole"), ("p", ["a1"]), ("p", ["a2"]), ("p", ["a3"]), ("p", ["a4"]),
           ("p", ["a5"]), ("p", ["a6", "a7", "a8"]), ("p", ["a9", "a10", "a11", "a12"]), ("p", ["a13", "a14", "a15"])]
ALICE_2 = [("h", "Chapter II", "The Pool of Tears"), ("p", ["b1", "b2", "b3", "b4", "b5", "b6"]), ("p", ["b7", "b8", "b9"])]
FRANK_1 = [("h", "Letter 1", ""), ("p", ["f0"]), ("p", ["f00"]), ("p", ["f1", "f2"]), ("p", ["f3", "f4", "f5", "f6", "f7"])]
FRANK_2 = [("h", "Letter 2", ""), ("p", ["f20"]), ("p", ["f8", "f9", "f10"])]
CROC_1 = [("h", "Chapter I", ""), ("p", ["c1", "c2"]), ("p", ["c3", "c4", "c5", "c6"]), ("p", ["c7", "c8", "c9"]),
          ("p", ["c10", "c11", "c12"])]

# A transcript of Frankenstein, Letter 2, as a recogniser hears it, mistakes included ("Savile", "17" for "17—").
# Illustrative: no recognition was run for these mockups.
FRANK_TRANSCRIPT = [
    ("0:00", "Letter two of Frankenstein, or the Modern Prometheus. This is a LibriVox recording. All LibriVox recordings are in the public domain."),
    ("0:12", "Archangel, 28th March, 17. To Mrs. Savile, England."),
    ("0:19", "How slowly the time passes here, encompassed as I am by frost and snow. Yet a second step is taken towards my enterprise."),
    ("0:29", "I have hired a vessel and am occupied in collecting my sailors. Those whom I have already engaged appear to be men on whom I can depend"),
    ("0:40", "and are certainly possessed of dauntless courage. But I have one want which I have never yet been able to satisfy,"),
    ("0:49", "and the absence of the object of which I now feel as a most severe evil. I have no friend, Margaret."),
]


def esc(s: str) -> str:
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def book(blocks, lit=None, place=None, press=None, names=None) -> str:
    """The book text: headings, paragraphs of sentences, passages not read aloud, markers."""
    names = names or {}
    out = []
    for b in blocks:
        kind = b[0]
        if kind == "h":
            title = f'<div class="ch-title">{esc(b[2])}</div>' if b[2] else ""
            out.append(f'<div class="ch"><div class="ch-no">{esc(b[1])}</div>{title}</div>')
        elif kind == "p":
            spans, has_place = [], False
            for sid in b[1]:
                text = esc(TEXT[sid])
                if sid in names:
                    phrase, cls = names[sid]
                    text = text.replace(esc(phrase), f'<span class="{cls}">{esc(phrase)}</span>', 1)
                cls = "s" + (" lit" if sid == lit else "") + (" place" if sid == place else "") + (" press" if sid == press else "")
                has_place = has_place or sid == place
                spans.append(f'<span class="{cls}">{text}</span>')
            p_attr = ' class="has-place"' if has_place else ""
            out.append(f'<p{p_attr}>{" ".join(spans)}</p>')
        elif kind == "other":
            out.append(f'<div class="other"><span class="o-label">{esc(b[1])}</span>{"<br>".join(esc(x) for x in b[2])}</div>')
        elif kind == "marker":
            now = " now" if len(b) > 2 and b[2] else ""
            out.append(f'<div class="marker{now}">{esc(b[1])}</div>')
        elif kind == "skip":
            out.append(f'<div class="skipline"><span>{icon("skip", "i xs")} {esc(b[1])}</span><button type="button" class="btn text">{esc(b[2])}</button></div>')
        elif kind == "raw":
            out.append(b[1])
        else:
            raise ValueError(kind)
    return f'<div class="book" lang="en">{"".join(out)}</div>'


# =====================================================================================  components
STATUS = ('<div class="statusbar" aria-hidden="true"><span>9:41</span>'
          '<span class="sb-icons"><span>▲</span><span>●</span><span class="sb-dot"></span></span></div>')


def frame(fid: str, title: str, inner: str, note: str = "", text: str | None = None, cls: str = "") -> str:
    attr = f' data-text="{text}"' if text else ""
    note_html = f'<p class="frame-note">{note}</p>' if note else ""
    return (f'<section class="frame{(" " + cls) if cls else ""}" data-frame="{fid}" id="{fid}">'
            f'<h3 class="frame-title">{title}</h3>'
            f'<div class="phone{(" " + cls) if cls else ""}"{attr}>{STATUS}{inner}<div class="gesture" aria-hidden="true"></div></div>'
            f'{note_html}</section>')


def ibtn(name: str, label: str, cls: str = "icon-btn", extra: str = "") -> str:
    return f'<button type="button" class="{cls}" aria-label="{label}">{icon(name)}{extra}</button>'


def topbar(title: str = "", sub: str = "", left: str | None = "back", actions=(), small=False, wordmark=False) -> str:
    left_html = ibtn(left, {"back": "Back", "down": "Close", "close": "Close"}.get(left, left)) if left else ""
    if wordmark:
        mid = f'<div class="tb-title"><span class="wordmark">{title}</span></div>'
    else:
        sub_html = f'<div class="tb-sub">{sub}</div>' if sub else ""
        mid = f'<div class="tb-title"><div class="tb-main{" small" if small else ""}">{title}</div>{sub_html}</div>'
    acts = "".join(ibtn(n, l) for n, l in actions)
    return f'<header class="topbar">{left_html}{mid}<div class="tb-actions">{acts}</div></header>'


LABELS = {"ready": ("Read-along ready", "check"), "text": ("Text available", "book"),
          "transcript": ("Transcript", "wave"), "audio": ("Audio only", "headphones")}


def label(kind: str, text: str | None = None) -> str:
    if kind == "warn":
        return f'<span class="label warn">{icon("info")}<span>{text}</span></span>'
    name, ic = LABELS[kind]
    return f'<span class="label {kind}">{icon(ic)}<span>{text or name}</span></span>'


def labels(*kinds) -> str:
    return '<div class="labels">' + "".join(label(k) if isinstance(k, str) else label(*k) for k in kinds) + "</div>"


def cover(title: str, author: str, tone: int, size: str = "", mark: bool = False) -> str:
    mark_html = f'<span class="cv-mark" title="A recording of this book is read-along ready">{icon("check", "i xs")}</span>' if mark else ""
    return (f'<div class="cover {size} t{tone}" aria-hidden="true"><span class="cv-title">{title}</span>'
            f'<span class="cv-author">{author}</span>{mark_html}</div>')


def navbar(active: str) -> str:
    items = [("home", "Home", "home"), ("search", "Search", "search"), ("books", "My books", "books")]
    return '<nav class="navbar">' + "".join(
        f'<button type="button" class="nav{" on" if k == active else ""}"><span class="pill">{icon(ic)}</span>{name}</button>'
        for k, name, ic in items) + "</nav>"


def mini(title: str, sub: str, tone: int, short: str, playing: bool = True, p: int = 30) -> str:
    return (f'<div class="mini" style="--p: {p}%">{cover(short, "", tone, "s")}'
            f'<div class="m-body"><div class="m-title">{title}</div><div class="m-sub">{sub}</div></div>'
            f'{ibtn("pause" if playing else "play", "Pause" if playing else "Play")}</div>')


def btn(text: str, kind: str = "filled", ic: str | None = None, cls: str = "") -> str:
    return f'<button type="button" class="btn {kind}{(" " + cls) if cls else ""}">{icon(ic) if ic else ""}{text}</button>'


def li(ic: str, title: str, sub: str = "", trail: str = "", lead_cls: str = "") -> str:
    sub_html = f'<div class="li-sub">{sub}</div>' if sub else ""
    trail_html = f'<span class="li-trail">{trail}</span>' if trail else ""
    return (f'<div class="li"><span class="li-lead{(" " + lead_cls) if lead_cls else ""}">{icon(ic)}</span>'
            f'<div class="li-body"><div class="li-title">{title}</div>{sub_html}</div>{trail_html}</div>')


def sheet(title: str, body: str, sub: str = "", tall: bool = False) -> str:
    sub_html = f'<p class="s-sub">{sub}</p>' if sub else ""
    return (f'<div class="scrim"></div><div class="sheet{" tall" if tall else ""}" role="dialog"><div class="handle"></div>'
            f'<h4>{title}</h4>{sub_html}{body}</div>')


def pill(text: str, ic: str = "up", accent: bool = False, place: bool = False) -> str:
    cls = "pill-btn" + (" accent" if accent else "") + (" resume-place" if place else "")
    return f'<button type="button" class="{cls}">{icon(ic, "i sm")}{text}</button>'


def toast(text: str, action: str = "Undo") -> str:
    return f'<div class="toast"><span class="t-text">{text}</span><button type="button" class="btn text">{action}</button></div>'


def floating(pills=(), toast_html: str = "") -> str:
    if not pills and not toast_html:
        return ""
    pills_html = f'<div class="pills">{"".join(pills)}</div>' if pills else ""
    return f'<div class="float">{toast_html}{pills_html}</div>'


def dock(meta: str, playing: bool, progress: int, linked: bool = True, float_html: str = "", companion: bool = True, move: bool = False) -> str:
    comp = (btn("Move my place here", "text", "pin") if move else "") + (ibtn("spark", "Companion") if companion else "")
    if move:
        meta = meta.replace("paused at ", "")
    play = f'<button type="button" class="play" aria-label="{"Pause" if playing else "Play"}">{icon("pause" if playing else "play")}</button>'
    back = ibtn("back15", "Back 15 seconds")
    fwd = ibtn("fwd30", "Forward 30 seconds")
    if linked:
        row = (f'<div class="transport">{back}{ibtn("prev-s", "Previous sentence")}{play}'
               f'{ibtn("next-s", "Next sentence")}{fwd}</div>')
    else:
        row = f'<div class="transport three">{back}{play}{fwd}</div>'
    return (f'<div class="dock">{float_html}<div class="dock-line"><i style="width: {progress}%"></i></div>'
            f'<div class="dock-meta"><span class="dm-text">{meta}</span>{comp}</div>{row}</div>')


def dock_reading(place_html: str, button: str = "Listen", float_html: str = "", companion: bool = True, move: bool = False) -> str:
    comp = ibtn("spark", "Companion") if companion else ""
    move_row = f'<div class="dock-meta">{btn("Move my place here", "text", "pin")}</div>' if move else ""
    return (f'<div class="dock">{float_html}{move_row}<div class="read-only"><span class="ro-text resume-place">{place_html}</span>'
            f'{btn(button, "tonal", "play")}{comp}</div></div>')


def reader(fid, title, *, book_title, chapter, blocks, lit=None, place=None, press=None, names=None, dock_html="",
           banner="", tabs="", sheet_html="", text=None, note="", content_html=None, top_actions=None) -> str:
    acts = top_actions if top_actions is not None else [("textsize", "Text size and theme"), ("more", "More")]
    body = content_html if content_html is not None else banner + book(blocks, lit=lit, place=place, press=press, names=names)
    inner = (topbar(chapter, book_title, "back", acts, small=True) + tabs
             + f'<main class="content read">{body}</main>' + dock_html + sheet_html)
    return frame(fid, title, inner, note, text)


def banner(text: str, ic: str = "info", progress: int | None = None) -> str:
    bar = f'<div class="progress"><i style="width: {progress}%"></i></div>' if progress is not None else ""
    return f'<div class="banner">{icon(ic, "i sm")}<div class="b-body">{text}{bar}</div></div>'


def tabs(on: str) -> str:
    return ('<div class="tabs">' + "".join(f'<button type="button" class="tab{" on" if k == on else ""}">{name}</button>'
                                           for k, name in (("book", "Book text"), ("transcript", "Transcript"))) + "</div>")


def transcript(segments, now: int | None = None) -> str:
    out = []
    for i, (ts, tx) in enumerate(segments):
        cls = "seg now" if i == now else "seg"
        out.append(f'<div class="{cls}"><span class="ts">{ts}</span><span class="tx"><span class="ph">{esc(tx)}</span></span></div>')
    return '<div class="tscript" lang="en">' + "".join(out) + "</div>"


def player(fid, title, *, short, author, tone, book_title, reader_name, label_html, chapter, elapsed, remaining, pos,
           book_line, playing, status, actions, sheet_html="", text=None, note="", ticks=(25, 50, 75), speed="1.0×") -> str:
    tick_html = "".join(f'<u style="left: {t}%"></u>' for t in ticks)
    play = f'<button type="button" class="play big" aria-label="{"Pause" if playing else "Play"}">{icon("pause" if playing else "play")}</button>'
    back = ibtn("back15", "Back 15 seconds")
    fwd = ibtn("fwd30", "Forward 30 seconds")
    inner = (topbar(book_title, "Now playing", "down", [("contents", "Chapters"), ("more", "More")], small=True)
             + '<main class="content">'
             + f'<div class="player-art">{cover(short, author, tone, "l")}</div>'
             + f'<div class="player-title"><h2>{book_title}</h2><div class="by">{author} · read by {reader_name}</div>{label_html}</div>'
             + f'<div class="scrub"><div class="chap"><span>{chapter}</span></div>'
               f'<div class="track"><i style="width: {pos}%"></i>{tick_html}<b style="left: {pos}%"></b></div>'
               f'<div class="times"><span>{elapsed}</span><span>{remaining}</span></div></div>'
             + f'<div class="bookline">{book_line}</div>'
             + f'<div class="transport-row"><button type="button" class="speed" aria-label="Speed">{speed}</button>{back}{play}{fwd}'
               f'{ibtn("moon", "Sleep timer")}</div>'
             + f'<div class="status-line">{status}</div>'
             + f'<div class="player-actions">{actions}</div>'
             + "</main>" + sheet_html)
    return frame(fid, title, inner, note, text)


def continue_card(cv: str, title: str, lines: list[str], buttons: str, quote: str = "") -> str:
    q = f'<div class="c-quote">{quote}</div>' if quote else ""
    ls = "".join(f'<div class="c-line">{x}</div>' for x in lines)
    return (f'<div class="card continue"><div class="c-top">{cv}<div class="c-body"><div class="c-title">{title}</div>'
            f'<div class="resume-place">{ls}{q}</div></div></div><div class="btn-row">{buttons}</div></div>')


def tile(title: str, author: str, tone: int, sub: str = "", mark: bool = False) -> str:
    short = title
    return (f'<div class="tile">{cover(short, author.split()[-1], tone, mark=mark)}<div class="t-title">{title}</div>'
            f'<div class="t-sub">{sub or author.split()[-1]}</div></div>')


def shelf(name: str, tiles: list[str]) -> str:
    return (f'<div class="shelf-head"><h4>{name}</h4><button type="button" class="more">See all</button></div>'
            f'<div class="shelf">{"".join(tiles)}</div>')


SHELF_READALONG = [tile("Alice’s Adventures in Wonderland", "Lewis Carroll", 1, mark=True),
                   tile("The Crocodile", "Fyodor Dostoevsky", 3, mark=True)]
SHELF_SHORT = [tile("The Crocodile", "Fyodor Dostoevsky", 3, "1 h 31 min", mark=True), tile("The Yellow Wallpaper", "Charlotte Perkins Gilman", 4, "45 min"),
               tile("Bartleby, the Scrivener", "Herman Melville", 6, "1 h 35 min")]
SHELF_POPULAR = [tile("Pride and Prejudice", "Jane Austen", 2), tile("Frankenstein", "Mary Shelley", 5),
                 tile("Dracula", "Bram Stoker", 2)]


def home(fid, title, *, cont: str, shelves: list[str], mini_html: str, text=None, note="") -> str:
    inner = (topbar("Libretto", left=None, actions=[("settings", "Settings")], wordmark=True)
             + f'<main class="content">{cont}{"".join(shelves)}<div style="height: 12px"></div></main>'
             + mini_html + navbar("home"))
    return frame(fid, title, inner, note, text)


def rec(name: str, sub: str, lbl: str, sel: bool = False, note: str = "") -> str:
    note_html = f'<div class="r-note">{note}</div>' if note else ""
    return (f'<div class="rec{" sel" if sel else ""}"><span class="radio{" on" if sel else ""}"></span>'
            f'<div class="r-body"><div class="r-title">{name}</div><div class="r-sub">{sub}</div>{lbl}{note_html}</div></div>')


def book_page(fid, title, *, work, author, by, tone, desc, recs, primary, resume="", sheet_html="", text=None, note="", count="") -> str:
    resume_html = f'<div class="resume-line resume-place">{resume}</div>' if resume else ""
    inner = (topbar("", left="back", actions=[("search", "Search"), ("more", "More")])
             + '<main class="content">'
             + f'<div class="hero">{cover(work, author, tone, "m2")}<div><h2>{work}</h2><div class="h-by">{by}</div></div></div>'
             + resume_html + f'<div class="pad"><div class="btn-row">{primary}</div></div>'
             + f'<p class="desc">{desc}</p>'
             + f'<div class="shelf-head"><h4>Recordings{count}</h4><button type="button" class="more">{icon("info", "i sm")}&nbsp;Labels</button></div>'
             + "".join(recs) + '<div style="height: 16px"></div></main>' + sheet_html)
    return frame(fid, title, inner, note, text)


# ----------------------------------------------------------------------------- shared states
CROC_BY = "Fyodor Dostoevsky · translated by Constance Garnett"
CROC_DESC = "A civil servant visiting the Arcade with his wife is swallowed whole by a crocodile on show, and finds he rather likes it in there. A satire, about an hour and a half."
ALICE_BY = "Lewis Carroll"
FRANK_BY = "Mary Shelley"
FRANK_DESC = "Letters from an explorer bound for the pole open the story of Victor Frankenstein and the being he made."

croc_recs = lambda sel_a=True, note_a="", note_b="", lbl_b=None: [
    rec("Reader A", "1 h 31 min · 4 parts · one reader · most listened", labels("ready"), sel_a, note_a),
    rec("Reader B", "1 h 24 min · 4 parts · one reader", lbl_b or labels("ready"), not sel_a, note_b),
]


def alice_reader(fid, title, *, blocks=None, lit=None, playing=True, meta="", progress=27, float_html="", place=None, press=None,
                 names=None, sheet_html="", text=None, note="", chapter="Chapter I · Down the Rabbit-Hole", banner_html="", linked=True,
                 dock_html=None, move=False) -> str:
    d = dock_html if dock_html is not None else dock(meta or "<b>Chapter I</b> · 3:12 of 11:56", playing, progress, linked, float_html, move=move)
    return reader(fid, title, book_title="Alice’s Adventures in Wonderland", chapter=chapter, blocks=blocks or ALICE_1, lit=lit,
                  place=place, press=press, names=names, dock_html=d, banner=banner_html, sheet_html=sheet_html, text=text, note=note)


def croc_reader(fid, title, *, blocks=None, lit=None, playing=True, meta="", progress=40, float_html="", place=None, press=None,
                sheet_html="", text=None, note="", banner_html="", linked=True, dock_html=None, chapter="Chapter I", move=False) -> str:
    d = dock_html if dock_html is not None else dock(meta or "<b>Part 1</b> · 6:12 of 32:05", playing, progress, linked, float_html, move=move)
    return reader(fid, title, book_title="The Crocodile", chapter=chapter, blocks=blocks or CROC_1, lit=lit, place=place, press=press,
                  dock_html=d, banner=banner_html, sheet_html=sheet_html, text=text, note=note)


def frank_reader(fid, title, *, blocks=None, tab="book", place=None, dock_html="", banner_html="", text=None, note="",
                 now=None, sheet_html="", chapter="Letter 1") -> str:
    if tab == "transcript":
        content = banner_html + transcript(FRANK_TRANSCRIPT, now)
    else:
        content = banner_html + book(blocks or (FRANK_1 + FRANK_2), place=place)
    inner = (topbar(chapter, "Frankenstein", "back", [("textsize", "Text size and theme"), ("more", "More")], small=True)
             + tabs(tab) + f'<main class="content read">{content}</main>' + dock_html + sheet_html)
    return frame(fid, title, inner, note, text)


def companion_sheet(limit: str, rows: str, foot: str) -> str:
    return sheet("Companion", f'<div class="limit resume-place">{icon("pin", "i xs")}<span>{limit}</span></div>'
                 f'<div class="group">{rows}</div><p class="fine">{foot}</p>')


COMPANION_ROWS = (li("history", "The story so far", "A recap up to your place")
                  + li("chat", "Ask about the book", "Answers use only the text before your place")
                  + li("person", "Who is this?", "Long-press a name in the text")
                  + li("explain", "Explain this passage", "Long-press a sentence; in English or your language"))
COMPANION_FOOT = ("Built only from the book up to your place. The model may already know this book from elsewhere, "
                  "so this cannot promise that nothing later slips in. Uses your ChatGPT account · signed in.")

# =====================================================================================  screens
SCREENS: dict[str, tuple[str, str, list[str]]] = {}

SCREENS["home"] = ("Home and shelves", "The first screen: where you left off, then shelves to browse. Search and My books are the other two tabs.", [
    home("home-1", "Home, with a book in progress",
         cont=continue_card(cover("The Crocodile", "Dostoevsky", 3, "m2"), "The Crocodile",
                            ["Read by Reader A", "<b>Part 1 · 1:41</b>"], btn("Resume", "filled", "play") + btn("Read", "neutral", "book"),
                            quote="“‘A capital idea!’ he said…”"),
         shelves=[shelf("Read-along ready", SHELF_READALONG), shelf("Short reads under 2 hours", SHELF_SHORT), shelf("Popular", SHELF_POPULAR)],
         mini_html=mini("The Crocodile", "Part 1 · paused", 3, "The Croc.", playing=False, p=5),
         note="Continue shows one place to resume (rule P1): the text and the audio agree because this recording has timings. A tick on a cover means one of its recordings is read-along ready; the label itself belongs to a recording, on the book page."),
    frame("home-2", "My books",
          topbar("My books", left=None, actions=[("search", "Search in my books")])
          + '<main class="content"><div class="chips">' + "".join(
              f'<button type="button" class="chip{" on" if i == 0 else ""}">{x}</button>' for i, x in enumerate(["In progress", "Downloaded", "Finished"]))
          + '</div>'
          + f'<div class="row">{cover("The Crocodile", "", 3, "s")}<div class="r-body"><div class="r-title">The Crocodile</div>'
            f'<div class="r-sub">Reader A · Part 1 · 1:41 · 1 h 29 min left</div><div class="r-sub" style="color: var(--success)">On this phone · 41 MB</div>'
            f'{labels("ready")}<div class="progress"><i style="width: 18%"></i></div></div></div>'
          + f'<div class="row">{cover("Frankenstein", "", 5, "s")}<div class="r-body"><div class="r-title">Frankenstein</div>'
            f'<div class="r-sub">Listening: Reader D · Letter 2 · 4:10</div><div class="r-sub">Reading: Letter 2</div>'
            f'{labels("text", "transcript")}<div class="progress"><i style="width: 3%"></i></div></div></div>'
          + f'<div class="row">{cover("Alice", "", 1, "s")}<div class="r-body"><div class="r-title">Alice’s Adventures in Wonderland</div>'
            f'<div class="r-sub">Reader A · Chapter II · 0:41</div><div class="r-sub">Streams · part 2 of 12 downloaded</div>'
            f'{labels("ready")}<div class="progress"><i style="width: 9%"></i></div></div></div>'
          + "</main>" + mini("The Crocodile", "Part 1 · paused", 3, "The Croc.", playing=False, p=5)
          + navbar("books"),
          "A book without timings shows its two places, listening and reading, because neither follows from the other (P2)."),
])

SCREENS["search"] = ("Search and filters", "One field over title, author and description, searched on the phone, with filters for language, length, genre and read-along.", [
    frame("search-1", "Results for “dostoevsky”",
          topbar("Search", left=None)
          + f'<div class="search-field">{icon("search")}<span class="q">dostoevsky<span class="caret"></span></span>{ibtn("close", "Clear")}</div>'
          + '<div class="chips scroll">' + f'<button type="button" class="chip">{icon("filter", "i sm")}Filters</button>'
          + '<button type="button" class="chip on">English</button><button type="button" class="chip">Read-along ready</button><button type="button" class="chip">Under 2 h</button></div>'
          + '<main class="content">'
          + "".join(f'<div class="row">{cover(t, "", tone, "s")}<div class="r-body"><div class="r-title">{t}</div>'
                    f'<div class="r-sub">{sub}</div>{lb}</div></div>'
                    for t, tone, sub, lb in [
                        ("The Crocodile", 3, "Dostoevsky · 2 recordings · from 1 h 24 min", labels("ready")),
                        ("Notes from Underground", 6, "Dostoevsky · 3 recordings · from 4 h 10 min", labels("transcript")),
                        ("Crime and Punishment", 2, "Dostoevsky · 2 recordings · from 22 h", labels("text", "transcript")),
                        ("White Nights", 4, "Dostoevsky · 1 recording · 1 h 52 min", labels("audio")),
                        ("The Brothers Karamazov", 5, "Dostoevsky · 1 recording · 37 h", labels("text", "transcript"))])
          + '<p class="meta pad">Searched on this phone, offline. A work shows the best its recordings offer; each recording has its own label.</p></main>'
          + navbar("search"),
          "Results rank by downloads. The labels on a result summarise its recordings; the book page shows each one."),
    frame("search-2", "Filters",
          topbar("Search", left=None)
          + f'<div class="search-field">{icon("search")}<span class="q">dostoevsky</span>{ibtn("close", "Clear")}</div>'
          + '<main class="content"></main>' + navbar("search")
          + sheet("Filters", '<div class="section-label">Language</div><div class="chips">'
                  + "".join(f'<button type="button" class="chip{" on" if x == "English" else ""}">{x}</button>' for x in ["English", "German", "Spanish", "French", "Portuguese", "Any"])
                  + '</div><div class="section-label">Length</div><div class="chips">'
                  + "".join(f'<button type="button" class="chip{" on" if x == "Under 2 h" else ""}">{x}</button>' for x in ["Under 2 h", "2–5 h", "5–10 h", "Over 10 h"])
                  + '</div><div class="section-label">Genre</div><div class="chips">'
                  + "".join(f'<button type="button" class="chip">{x}</button>' for x in ["Satire", "Novel", "Short stories", "Gothic", "Children"])
                  + '</div><div class="section-label">What a recording offers</div><div class="group">'
                  + li("check", "Read-along ready only", "The book’s text follows the voice", '<span class="switch off"></span>')
                  + li("wave", "Has a transcript", "Text made from the audio follows the voice", '<span class="switch off"></span>')
                  + f'</div><div class="btn-row">{btn("Show 2 results", "filled", cls="wide")}</div>'),
          "Filters are chips for a quick choice and a sheet for all of them, as DistillPod does. One filled button per screen."),
])

SCREENS["book"] = ("Book page, recordings and labels", "One work, its recordings, and what each recording offers, said up front.", [
    book_page("book-1", "The Crocodile: two recordings, both read-along ready",
              work="The Crocodile", author="Dostoevsky", by=CROC_BY, tone=3, desc=CROC_DESC,
              recs=croc_recs(note_a=f'<span style="color: var(--success)">{icon("check", "i xs")} On this phone · 41 MB</span>'),
              primary=btn("Resume", "filled", "play") + btn("Read", "neutral", "book"), count=" · 2",
              resume="Your place: <b>Part 1 · 1:41</b> · “‘A capital idea!’ he said…”",
              note="Both recordings were prepared and checked in Phase 0, so both carry the label. Your place is per work; switching recording carries it over by the text (P31)."),
    book_page("book-2", "Frankenstein: what each recording offers",
              work="Frankenstein", author="Mary Shelley", by=FRANK_BY, tone=5, desc=FRANK_DESC,
              recs=[rec("Reader D", "8 h 30 min · 28 parts · one reader", labels("text", "transcript"), True,
                        "The book’s text can be read, and a transcript follows the voice. The text does not follow this voice."),
                    rec("Reader E", "9 h 10 min · 29 parts · one reader", labels("transcript"), False,
                        "No linked text. A transcript made from the audio follows the voice, with a transcript’s mistakes."),
                    rec("Reader F", "8 h 2 min · 24 parts · several readers", labels("audio"), False, "No transcript yet.")],
              primary=btn("Play", "filled", "play") + btn("Read", "neutral", "book"), count=" · 3",
              note="Labels say what you get, in the plan's words. Audio only now means that no transcript has been made yet (see the notes in docs/position-rules.md)."),
    book_page("book-3", "What the labels mean",
              work="Frankenstein", author="Mary Shelley", by=FRANK_BY, tone=5, desc=FRANK_DESC, recs=[],
              primary=btn("Play", "filled", "play") + btn("Read", "neutral", "book"),
              sheet_html=sheet("What a recording offers",
                               '<div class="group">'
                               + li("check", "Read-along ready", "The book’s own text follows the voice sentence by sentence, checked by a person. Tap a sentence to play from it.")
                               + li("book", "Text available", "The book’s text can be read by eye. It keeps its own place; it does not follow this recording.")
                               + li("wave", "Transcript", "Text made from the audio follows the voice phrase by phrase. Names and old words may be misspelled.")
                               + li("headphones", "Audio only", "Listening only, for now.")
                               + "</div>"),
              note="The ⓘ next to Recordings opens this sheet. It explains the four labels once, in plain words."),
])

SCREENS["player"] = ("Player", "Full-screen player: book, chapter, the whole book's progress, and the way into reading.", [
    player("player-1", "Playing, read-along ready", short="Alice’s Adventures", author="Lewis Carroll", tone=1,
           book_title="Alice’s Adventures in Wonderland", reader_name="Reader A", label_html=labels("ready"),
           chapter="Chapter I · Down the Rabbit-Hole", elapsed="3:12", remaining="−8:44", pos=27,
           book_line='Whole book · 2% · 2 h 24 min left<div class="progress"><i style="width: 2%"></i></div>', playing=True,
           status=f'<span class="ok">{icon("check", "i xs")} On this phone</span> · LibriVox notices skipped',
           actions=btn("Read along", "filled", "book") + ibtn("spark", "Companion", "icon-btn tonal"),
           note="Laid out like DistillPod's player (art, title, scrubber, transport, one filled action). The filled action here is Read along. The scrubber is the current part; the thin line under it is the whole book."),
    player("player-2", "Streaming, read-along waits for the download", short="The Crocodile", author="Dostoevsky", tone=3,
           book_title="The Crocodile", reader_name="Reader B", label_html=labels("ready"),
           chapter="Part 1", elapsed="0:09", remaining="−29:51", pos=1,
           book_line='Whole book · 0% · 1 h 24 min left<div class="progress"><i style="width: 0%"></i></div>', playing=True,
           status=f'{icon("download", "i xs")} Read-along starts when this part has downloaded · 3.1 of 14.4 MB<div class="progress" style="width: 100%"><i style="width: 22%"></i></div>',
           actions=btn("Read along", "filled", "book") + ibtn("spark", "Companion", "icon-btn tonal"),
           note="P21: a stream that cannot be tied to the prepared bytes plays as audio only, and nothing is skipped, so the LibriVox notice is heard."),
    player("player-3", "A transcript recording", short="Frankenstein", author="Mary Shelley", tone=5,
           book_title="Frankenstein", reader_name="Reader E", label_html=labels("transcript"),
           chapter="Part 2 · Letter 2", elapsed="4:10", remaining="−9:02", pos=32,
           book_line='Whole book · 3% · 8 h 52 min left<div class="progress"><i style="width: 3%"></i></div>', playing=True,
           status="Streaming",
           actions=btn("Transcript", "filled", "wave") + ibtn("spark", "Companion", "icon-btn tonal"),
           note="Without the book's text, the way in is the transcript, which follows the voice."),
    player("player-4", "Speed, sleep and notices", short="Alice’s Adventures", author="Lewis Carroll", tone=1,
           book_title="Alice’s Adventures in Wonderland", reader_name="Reader A", label_html=labels("ready"),
           chapter="Chapter I · Down the Rabbit-Hole", elapsed="3:12", remaining="−8:44", pos=27,
           book_line="", playing=True, status="", actions="",
           sheet_html=sheet("Playback", '<div class="s-body"><div class="big-number">1.2×</div><div class="slider"><i style="width: 28%"></i><b style="left: 28%"></b></div>'
                            '<div class="chips" style="padding: 0">' + "".join(f'<button type="button" class="chip{" on" if x == "1.2×" else ""}">{x}</button>' for x in ["0.8×", "1×", "1.2×", "1.5×", "2×"])
                            + '</div></div><div class="section-label">Sleep</div><div class="chips">'
                            + "".join(f'<button type="button" class="chip{" on" if x == "End of chapter" else ""}">{x}</button>' for x in ["15 min", "30 min", "60 min", "End of chapter"])
                            + '</div><div class="section-label">Notices</div><div class="group">'
                            + li("skip", "Skip checked LibriVox notices", "Only notices a person checked when the read-along was prepared", '<span class="switch"></span>')
                            + "</div>"),
           note="Speed and sleep in one sheet, as in DistillPod. The skip is on by default and says which notices it skips (P20)."),
    player("player-5", "A part that lost its read-along", short="The Crocodile", author="Dostoevsky", tone=3,
           book_title="The Crocodile", reader_name="Reader A", label_html=labels("ready", ("warn", "Part 2: audio only")),
           chapter="Part 2", elapsed="0:00", remaining="−24:40", pos=0,
           book_line='Whole book · 36% · 58 min left<div class="progress"><i style="width: 36%"></i></div>', playing=False,
           status="This part of the recording has changed since you last listened. It starts again from its beginning.",
           actions=btn("Read along", "filled", "book") + ibtn("spark", "Companion", "icon-btn tonal"),
           note="P24: the file no longer has the checksum the place was saved with, so the millisecond is not trusted. P23: it plays without read-along until a timing for the new file exists."),
])


SCREENS["reader"] = ("Reader", "Reading by eye. The book is a continuous column; the controls sit at the bottom under the thumb.", [
    alice_reader("reader-1", "Read ahead by eye, paused", blocks=ALICE_1[6:] + ALICE_2, playing=False,
                 meta="<b>Chapter I</b> · paused at 3:12", progress=27,
                 float_html=floating([pill("Back to your place", "up", place=True)]), move=True,
                 note="P8: scrolling moves no place. The place is two pages up; one tap goes back, one tap moves it here. Tapping a sentence would play from it (P10)."),
    alice_reader("reader-2", "Long-press a sentence", blocks=ALICE_1[5:], playing=False, press="a7",
                 meta="<b>Chapter I</b> · paused at 3:12",
                 sheet_html=sheet("“First, she tried to look down…”", '<div class="group">'
                                  + li("play", "Play from here") + li("pin", "Mark my place here", "Without playing")
                                  + li("explain", "Explain this passage") + li("bookmark", "Bookmark")
                                  + li("highlight", "Highlight and note") + li("copy", "Copy") + "</div>"),
                 note="The long-press menu holds every action on a sentence. While audio plays, Mark my place is replaced by Play from here (P13)."),
    frank_reader("reader-3", "A text with no timings for this recording", place="f3",
                 banner_html=banner("Reader D’s recording has no sentence timings. The text keeps its own place; the audio keeps another."),
                 dock_html=dock("<b>Part 2</b> · Letter 2 · 4:10 of 13:12", False, 32, linked=False),
                 note="P2, P11: a tap shows or hides the controls; the place is the blue bar, set by Mark my place or Move my place here. The dock plays Reader D from its own audio place."),
    alice_reader("reader-4", "Contents", blocks=ALICE_1, playing=False, meta="<b>Chapter I</b> · paused at 3:12",
                 sheet_html=sheet("Contents", '<div class="group">'
                                  + li("pin", "Chapter I · Down the Rabbit-Hole", "Your place · 3:12", lead_cls="")
                                  + li("book", "Chapter II · The Pool of Tears") + li("book", "Chapter III · A Caucus-Race and a Long Tale")
                                  + li("book", "Chapter IV · The Rabbit Sends in a Little Bill") + "</div>"
                                  + '<p class="fine">Choosing a chapter here moves the page only. To play from a chapter, use the player’s chapter list.</p>'),
                 note="P9: contents move the view, not the place."),
    alice_reader("reader-5", "Text size and theme", blocks=ALICE_1, playing=False, meta="<b>Chapter I</b> · paused at 3:12",
                 sheet_html=sheet("Text", '<div class="s-body"><div class="meta">Size</div><div class="slider"><i style="width: 40%"></i><b style="left: 40%"></b></div>'
                                  '<p class="meta">Libretto’s size is added to your phone’s font size. Your phone is at its default.</p></div>'
                                  '<div class="section-label">Theme</div><div class="chips">'
                                  + "".join(f'<button type="button" class="chip{" on" if x == "System" else ""}">{x}</button>' for x in ["System", "Light", "Dark"])
                                  + '</div><div class="section-label">Read-along</div><div class="group">'
                                  + li("follow", "Follow the voice", "The page moves with the spoken sentence", '<span class="switch"></span>')
                                  + "</div>"),
                 note="Size, theme and follow. No font, margin or spacing pickers in version 1: one well-set page."),
    alice_reader("reader-6", "The text was updated", blocks=ALICE_2, playing=False, place=None,
                 banner_html=banner("The text of this book was updated. Your place is now the start of Chapter II."),
                 meta="<b>Chapter II</b> · paused at 0:00", chapter="Chapter II · The Pool of Tears",
                 note="P27, case 4: the quote of the old place was not found once in the new text, so the place moved to the start of its chapter, and the reader says so."),
])

SCREENS["read-along"] = ("Read-along", "The spoken sentence lit, the page following, tap to play from a sentence, and the checked intro skip.", [
    alice_reader("ra-1", "Following the voice", lit="a7", blocks=ALICE_1[5:], meta="<b>Chapter I</b> · 3:12 of 11:56",
                 note="The band moves sentence to sentence with a short fade. The page does not scroll with every sentence: it moves only when the lit sentence passes two thirds of the way down, then glides it back to the top third."),
    alice_reader("ra-2", "The checked intro skip", lit="b1", blocks=[ALICE_2[0], ("skip", "Skipped the LibriVox notice (0:18)", "Play it")] + ALICE_2[1:],
                 meta="<b>Chapter II</b> · 0:19 of 12:40", progress=2, chapter="Chapter II · The Pool of Tears",
                 note="P20: a notice checked when the edition was prepared is skipped and said so in the text, with Play it. An unmatched stretch is never skipped."),
    alice_reader("ra-3", "Scrolled away while playing", lit=None, blocks=ALICE_2, meta="<b>Chapter I</b> · 3:20 of 11:56",
                 float_html=floating([pill("Back to the voice", "follow", accent=True)]), chapter="Chapter II · The Pool of Tears",
                 note="P8, P15: a scroll by hand stops following; nothing else changes. The pill brings the page back to the lit sentence."),
    alice_reader("ra-4", "Tap a sentence to play from it", lit="a13", blocks=ALICE_1[6:], meta="<b>Chapter I</b> · 5:02 of 11:56", progress=42,
                 float_html=floating(toast_html=toast("Moved from Chapter I, 3:20")),
                 note="P10, P12: the tap moves the audio to the start of the sentence and plays; Undo puts both places back for 5 seconds."),
    alice_reader("ra-5", "A passage never read aloud", lit="a1", blocks=[ALICE_CONTENTS] + ALICE_1[:3], meta="<b>Chapter I</b> · 0:21 of 11:56", progress=3,
                 banner_html=banner("This passage is not in the recording. Playing from Chapter I."),
                 note="P17: resuming from the contents, which nobody reads aloud, plays from the next sentence that was. Such passages are muted and never lit."),
    alice_reader("ra-6", "Audio without text, at a chapter's end", lit=None,
                 blocks=ALICE_1[7:] + [("marker", "End of chapter · not in the text", True)] + ALICE_2[:2],
                 meta="<b>Chapter I</b> · 11:52 of 11:56", progress=99,
                 note="P19: while the reader says “end of chapter one”, nothing is lit; a marker shows where in the text the audio is. The next sentence lights when it is spoken."),
])

def alice_with_sheet(fid, title, sheet_html, note, names=None, press=None, lit="b1", playing=True, blocks=None, chapter="Chapter II · The Pool of Tears"):
    return alice_reader(fid, title, blocks=blocks or ALICE_2, lit=lit, meta="<b>Chapter II</b> · 0:19 of 12:40", chapter=chapter,
                        sheet_html=sheet_html, note=note, names=names, press=press, playing=playing)


def answer_page(fid, title, top: str, body: str, note: str, composer: bool = False) -> str:
    comp = (f'<div class="composer"><span class="field">Ask about the book…</span>{ibtn("send", "Send", "icon-btn tonal")}</div>'
            if composer else "")
    inner = topbar(top, "Alice’s Adventures in Wonderland", "back", [("more", "More")], small=True) \
        + f'<main class="content">{body}</main>' + comp
    return frame(fid, title, inner, note)


LIMIT = f'<div class="limit resume-place">{icon("pin", "i xs")}<span>Up to your place: Chapter II, “Curiouser and curiouser!”</span></div>'
SCREENS["companion"] = ("AI companion", "Four features on the person's own ChatGPT account, each stopping at the place in the book. Listening and reading never need it.", [
    alice_with_sheet("co-1", "The companion sheet", companion_sheet("Up to your place: Chapter II, “Curiouser and curiouser!”", COMPANION_ROWS, COMPANION_FOOT),
                     "Opened from ✦ in the dock or the player. The limit is named at the top (P36)."),
    answer_page("co-2", "The story so far", "The story so far",
                f'<div style="padding-top: 4px">{LIMIT}</div><div class="pad answer">'
                "<p>Alice, bored on a riverbank, sees a White Rabbit with a waistcoat and a watch, and follows it down a rabbit-hole.</p>"
                "<p>She falls slowly past cupboards and shelves into a long hall of locked doors. A tiny golden key opens a little door to a lovely garden, but she is far too big to go through.</p>"
                "<p>A bottle labelled “DRINK ME” shrinks her, but she has left the key on the table, out of reach. A cake marked “EAT ME” makes her grow, and at your place she is shooting up “like the largest telescope that ever was”.</p></div>"
                f'<div class="pad btn-row" style="margin-top: 8px">{btn("Report this answer", "neutral", "flag")}</div>'
                '<p class="meta pad">Recaps are kept chapter by chapter and reused only if they stop at or before your place.</p>',
                "The recap is cut at the place before anything is sent. Report is inside the app, as Play requires."),
    answer_page("co-3", "Ask about the book", "Ask about the book",
                f'<div style="padding-top: 4px">{LIMIT}</div><div class="pad">'
                '<div class="bubble me">Why does Alice keep changing size?</div>'
                '<div class="bubble ai">So far, because of what she drinks and eats: the bottle labelled “DRINK ME” shrank her to ten inches, and the cake marked “EAT ME” is making her grow. Up to your place the book has not explained more than that.</div>'
                '</div>',
                "Answers use only the text before the place, and say so when the book has not told yet.", composer=True),
    alice_with_sheet("co-4", "Who is this?",
                     sheet("The White Rabbit", f'<div class="limit resume-place">{icon("pin", "i xs")}<span>So far, up to Chapter II</span></div>'
                           '<div class="s-body answer"><p>A white rabbit with pink eyes, in a waistcoat with a pocket watch, always in a hurry and worried about being late. Alice followed him down the rabbit-hole and saw him vanish round a corner of a long passage. He has not spoken to her yet.</p></div>'
                           f'<div class="btn-row">{btn("Ask more", "tonal", "chat")}{btn("Report", "neutral", "flag")}</div>'),
                     "Long-press a name, then Who is this?. Useful in Russian novels, where one person has three names. Here the reader has gone back to Chapter I; the limit is still the place in Chapter II.",
                     names={"a2": ("White Rabbit", "name press")}, blocks=ALICE_1[1:], chapter="Chapter I · Down the Rabbit-Hole", lit=None, playing=False),
    alice_with_sheet("co-5", "Explain this passage",
                     sheet("Explain this passage", '<div class="s-body"><div class="quote">“Curiouser and curiouser!” cried Alice (she was so much surprised, that for the moment she quite forgot how to speak good English)</div>'
                           '<div class="answer"><p>“Curiouser” is not a real word: the correct form is “more and more curious”. Carroll has Alice make the slip on purpose, and the narrator points it out: she is so surprised that she forgets how to speak good English.</p></div></div>'
                           '<div class="chips"><button type="button" class="chip on">English</button><button type="button" class="chip">Português</button></div>'
                           f'<div class="btn-row">{btn("Report", "neutral", "flag")}</div>'),
                     "Old words, references, long sentences; optionally in the person's language.", press="b1", lit=None, playing=False),
    alice_with_sheet("co-6", "Sign in", sheet("Use the companion with your ChatGPT account",
                                              '<div class="s-body"><p class="meta">Libretto sends to ChatGPT, on your account:</p></div><div class="group">'
                                              + li("book", "The book’s text up to your place", "Never past it")
                                              + li("chat", "What you ask", "And the answers you ask about")
                                              + "</div><p class=\"fine\">Nothing else: not your other books, not your listening history. Listening and reading never need an account.</p>"
                                              + f'<div class="btn-row">{btn("Sign in with ChatGPT", "filled", cls="wide")}</div><div class="btn-row">{btn("Not now", "text", cls="wide")}</div>'),
                     "Shown the first time ✦ is tapped. Libretto's own consent, carried over from DistillPod's sign-in."),
    alice_with_sheet("co-7", "After declining", sheet("Companion", '<div class="s-body"><p class="answer" style="margin: 0 0 8px">The companion is off.</p>'
                                                      '<p class="meta">Listening, reading and read-along work as before. You can sign in at any time.</p></div>'
                                                      f'<div class="btn-row">{btn("Sign in", "tonal")}</div>'),
                     "Declining, or a failed or exhausted sign-in, leaves everything else working (Phase 3 check)."),
    frame("co-8", "A recording with no place in the text",
          topbar("Reader F · Part 3", "Frankenstein", "back", [("more", "More")], small=True) + '<main class="content read"></main>'
          + sheet("Companion", '<div class="s-body"><p class="answer" style="margin: 0 0 8px">The companion needs a place in the text.</p>'
                  '<p class="meta">This recording has no linked text and no transcript yet, so Libretto cannot tell where you are in the book. Reader D’s recording has a text and a transcript.</p></div>'
                  f'<div class="btn-row">{btn("Switch to Reader D", "tonal", "swap")}</div>'),
          "P36: off where the place is not known, with the way to a recording where it is."),
])

# =====================================================================================  walk-throughs
WALKS: list[tuple[str, str, str, list[tuple[str, str, str, str]]]] = []

# ---- 1. play, read by eye, resume
CROC_CONT = continue_card(cover("The Crocodile", "Dostoevsky", 3, "m2"), "The Crocodile", ["Read by Reader A", "<b>Part 1 · 1:41</b>"],
                          btn("Resume", "filled", "play") + btn("Read", "neutral", "book"), quote="“‘A capital idea!’ he said…”")
w1 = [
    (home("w1-1", "Home", cont='<div class="card continue"><div class="c-body"><div class="c-title">Start a book</div><div class="c-line">Books you play appear here.</div></div></div>',
          shelves=[shelf("Short reads under 2 hours", SHELF_SHORT), shelf("Read-along ready", SHELF_READALONG), shelf("Popular", SHELF_POPULAR)],
          mini_html=""),
     "You open Libretto and look at Short reads under 2 hours.", "Libretto shows the shelves; nothing is in progress yet.", ""),
    (book_page("w1-2", "Book page", work="The Crocodile", author="Dostoevsky", by=CROC_BY, tone=3, desc=CROC_DESC, recs=croc_recs(),
               primary=btn("Download", "filled", "download") + btn("Read", "neutral", "book"), count=" · 2"),
     "You tap The Crocodile.", "Libretto shows its two recordings, both read-along ready, with Reader A chosen.", ""),
    (book_page("w1-3", "Downloading", work="The Crocodile", author="Dostoevsky", by=CROC_BY, tone=3, desc=CROC_DESC,
               recs=croc_recs(note_a=f'{icon("download", "i xs")} Downloading part 2 of 4 · part 1 checked<div class="progress"><i style="width: 38%"></i></div>'),
               primary=btn("Play", "filled", "play") + btn("Read", "neutral", "book"), count=" · 2"),
     "You tap Download.", "Libretto downloads the four parts and checks each against the prepared edition; Play is ready once part 1 has passed.", ""),
    (player("w1-4", "Player", short="The Crocodile", author="Dostoevsky", tone=3, book_title="The Crocodile", reader_name="Reader A",
            label_html=labels("ready"), chapter="Part 1", elapsed="0:21", remaining="−31:44", pos=1,
            book_line='Whole book · 0% · 1 h 31 min left<div class="progress"><i style="width: 0%"></i></div>', playing=True,
            status=f'<span class="ok">{icon("check", "i xs")} On this phone</span> · Skipped the LibriVox notice (0:20)',
            actions=btn("Read along", "filled", "book") + ibtn("spark", "Companion", "icon-btn tonal")),
     "You tap Play.", "Libretto skips the checked LibriVox notice and starts at the first sentence; the place begins to save.", "P4 P20"),
    (croc_reader("w1-5", "Read-along", lit="c1", meta="<b>Part 1</b> · 0:24 of 32:05", progress=1),
     "You tap Read along.", "Libretto opens the text at the sentence being spoken, lit, and follows the voice.", "P4 P15"),
    (frame("w1-6", "Lock screen (Android's, drawn roughly)",
           '<main class="content lock"><div class="clock">9:58</div><div class="date">Tuesday 1 December</div>'
           f'<div class="media"><div class="m-top">{cover("The Croc.", "", 3, "s")}<div><div style="font-weight: 600">The Crocodile</div><div class="meta">Part 1 · Reader A</div></div></div>'
           f'<div class="m-ctrl">{ibtn("back15", "Back 15 seconds")}<button type="button" class="play" aria-label="Pause">{icon("pause")}</button>{ibtn("fwd30", "Forward 30 seconds")}</div></div></main>', cls="lock"),
     "You lock the phone, put it in a pocket and keep listening.", "Libretto keeps playing and saves the place every 10 seconds and on every pause.", "P4"),
    (croc_reader("w1-7", "Read-along, later", blocks=CROC_1[1:], lit="c3", meta="<b>Part 1</b> · 1:38 of 32:05", progress=5),
     "You unlock the phone and open Libretto.", "Libretto shows the sentence being spoken now, lit; the page has followed.", "P4 P15"),
    (croc_reader("w1-8", "Paused", blocks=CROC_1[1:], lit="c3", playing=False, meta="<b>Part 1</b> · paused at 1:41", progress=5),
     "You tap pause.", "Libretto pauses; the sentence stays lit as your place: Part 1, 1:41, “‘A capital idea!’ he said…”.", "P4"),
    (croc_reader("w1-9", "Reading ahead by eye", blocks=CROC_1[3:], lit=None, playing=False, meta="<b>Part 1</b> · paused at 1:41", progress=5,
                 float_html=floating([pill("Back to your place", "up", place=True)]), move=True),
     "You scroll down and read two pages by eye.", "Libretto changes no place; it offers Back to your place and Move my place here.", "P8"),
    (home("w1-10", "Home, next morning", cont=CROC_CONT, shelves=[shelf("Read-along ready", SHELF_READALONG)],
          mini_html=mini("The Crocodile", "Part 1 · paused", 3, "The Croc.", playing=False, p=5)),
     "You leave the app without tapping either, and open it the next morning.", "Libretto’s Continue card shows Part 1, 1:41, the place you paused at, not the pages you skimmed.", "P1 P8 P16"),
    (croc_reader("w1-11", "Read, at the page you left", blocks=CROC_1[3:], lit=None, playing=False, meta="<b>Part 1</b> · paused at 1:41", progress=5,
                 float_html=floating([pill("Back to your place", "up", place=True)]), move=True),
     "You tap Read on the card.", "Libretto opens the text where your eyes were, two pages on, and still offers the way back to your place.", "P14"),
    (croc_reader("w1-12", "Tapped a sentence", blocks=[("p", ["c9"]), CROC_1[4]], lit="c11", playing=True, meta="<b>Part 1</b> · 4:05 of 32:05", progress=13,
                 float_html=floating(toast_html=toast("Moved from Part 1, 1:41"))),
     "You tap “Near the entrance, along the left wall…”.", "Libretto moves the audio to the start of that sentence and plays; Undo is offered for 5 seconds.", "P10 P12"),
    (home("w1-13", "Home, the day after",
          cont=continue_card(cover("The Crocodile", "Dostoevsky", 3, "m2"), "The Crocodile", ["Read by Reader A", "<b>Part 1 · 4:31</b>"],
                             btn("Resume", "filled", "play") + btn("Read", "neutral", "book"), quote="“In this shallow pool was kept…”"),
          shelves=[shelf("Read-along ready", SHELF_READALONG)], mini_html=mini("The Crocodile", "Part 1 · paused", 3, "The Croc.", playing=False, p=14)),
     "You listen a little longer, pause, and come back the next day.", "Libretto’s Continue card shows the new place, set by listening after your tap.", "P1 P4"),
    (croc_reader("w1-14", "Resumed", blocks=[("p", ["c9"]), CROC_1[4]], lit="c12", playing=True, meta="<b>Part 1</b> · 4:31 of 32:05", progress=14),
     "You tap Resume.", "Libretto plays from Part 1, 4:31 and the reader opens at the lit sentence, following.", "P1 P14 P15"),
]
WALKS.append(("1-play-read-resume", "Play, read by eye, resume",
              "The plan's own session (section 2) on The Crocodile, read by Reader A, a recording with timings.", w1))

# ---- 2. switch to another recording of the same work
ALICE_SWITCH_SHEET = sheet("Switch recording", '<div class="group">'
                           + li("headphones", "Reader A · now playing", "Read-along ready · 2 h 27 min")
                           + li("swap", "Reader B", "Text available · Transcript · 2 h 41 min<br>Your reading place stays. This recording has no sentence timings, so you choose where it starts.")
                           + li("swap", "Reader C", "Audio only · 2 h 19 min · several readers")
                           + "</div>")
B_SECTIONS = sheet("Where should Reader B start?",
                   f'<div class="limit resume-place">{icon("pin", "i xs")}<span>Your reading place: Chapter II, “Curiouser and curiouser!”</span></div>'
                   '<div class="group">'
                   + li("play", "From the beginning", "Part 1")
                   + li("play", "Part 2 · Chapter 2: The Pool of Tears", "LibriVox’s title for this part · 12:58")
                   + li("play", "Part 3 · Chapter 3: A Caucus-Race and a Long Tale", "11:20")
                   + li("play", "Part 4 · Chapter 4: The Rabbit Sends in a Little Bill", "14:02")
                   + "</div><p class=\"fine\">Libretto does not guess which part holds your sentence: these titles were not checked against the text.</p>")
w2 = [
    (alice_reader("w2-1", "Read-along, Reader A", blocks=ALICE_2, lit="b1", meta="<b>Chapter II</b> · 0:19 of 12:40", chapter="Chapter II · The Pool of Tears", progress=2),
     "You are listening to Reader A, reading along in Chapter II.", "Libretto lights “Curiouser and curiouser!”; that sentence is your place.", "P1 P4"),
    (alice_reader("w2-2", "More menu", blocks=ALICE_2, lit="b1", playing=False, meta="<b>Chapter II</b> · paused at 0:19", chapter="Chapter II · The Pool of Tears",
                  sheet_html=ALICE_SWITCH_SHEET),
     "You pause, tap ⋮ and Switch recording.", "Libretto lists the other recordings and says what will carry over to each.", "P32"),
    (alice_reader("w2-3", "Choose where Reader B starts", blocks=ALICE_2, lit=None, playing=False, place="b1", linked=False,
                  meta="<b>Reader B</b> · not started", chapter="Chapter II · The Pool of Tears", sheet_html=B_SECTIONS),
     "You choose Reader B.", "Libretto keeps Reader A’s place in memory, keeps your reading place, and asks where Reader B should start.", "P32"),
    (player("w2-4", "Player, Reader B", short="Alice’s Adventures", author="Lewis Carroll", tone=1, book_title="Alice’s Adventures in Wonderland",
            reader_name="Reader B", label_html=labels("text", "transcript"), chapter="Part 2 · Chapter 2: The Pool of Tears", elapsed="0:03", remaining="−12:55", pos=0,
            book_line='Whole book · 9% · 2 h 28 min left<div class="progress"><i style="width: 9%"></i></div>', playing=True,
            status="Streaming · LibriVox notices are not skipped for this recording",
            actions=btn("Transcript", "filled", "wave") + btn("Text", "neutral", "book")),
     "You tap Part 2.", "Libretto plays Reader B from the start of Part 2, notice included; the audio place is now Reader B’s.", "P32 P5"),
    (frame("w2-5", "Book text, Reader B playing",
           topbar("Chapter II · The Pool of Tears", "Alice’s Adventures in Wonderland", "back", [("textsize", "Text size and theme"), ("more", "More")], small=True)
           + tabs("book") + '<main class="content read">'
           + banner("Reader B’s recording has no sentence timings. The text stays at your reading place; it does not follow this voice.")
           + book(ALICE_2, place="b1") + "</main>" + dock("<b>Reader B</b> · Part 2 · 0:31 of 12:58", True, 4, linked=False)),
     "You tap Text.", "Libretto opens the text at your reading place, marked by the bar, and lights nothing.", "P2 P5"),
    (frame("w2-6", "Transcript, Reader B playing",
           topbar("Transcript · Reader B · Part 2", "Alice’s Adventures in Wonderland", "back", [("more", "More")], small=True)
           + tabs("transcript") + '<main class="content read">'
           + transcript([("0:00", "Chapter two of Alice's Adventures in Wonderland. This is a LibriVox recording. All LibriVox recordings are in the public domain."),
                         ("0:14", "Chapter two, the pool of tears."),
                         ("0:18", "Curiouser and curiouser cried Alice. She was so much surprised that for the moment she quite forgot how to speak good English."),
                         ("0:27", "Now I'm opening out like the largest telescope that ever was. Goodbye feet."),
                         ("0:33", "For when she looked down at her feet they seemed to be almost out of sight, they were getting so far off.")], now=2)
           + "</main>" + dock("<b>Reader B</b> · Part 2 · 0:20 of 12:58", True, 3, linked=False)),
     "You switch to Transcript.", "Libretto shows the transcript of Reader B’s audio, following the voice phrase by phrase.", "P6"),
    (alice_reader("w2-7", "Switch back to Reader A", blocks=ALICE_2, lit=None, playing=False, place="b1", linked=False,
                  meta="<b>Reader B</b> · paused at Part 2, 2:10", chapter="Chapter II · The Pool of Tears",
                  sheet_html=sheet("Switch recording", '<div class="group">'
                                   + f'<div class="li resume-place"><span class="li-lead">{icon("swap")}</span><div class="li-body"><div class="li-title">Reader A</div><div class="li-sub">Read-along ready · will start at your place: Chapter II, “Curiouser and curiouser!”</div></div></div>'
                                   + li("headphones", "Reader B · now playing", "Paused at Part 2, 2:10 · kept if you come back")
                                   + "</div>")),
     "You pause, and switch back to Reader A.", "Libretto says Reader A will start at your reading place, which has not moved, and keeps Reader B’s 2:10.", "P34 P2"),
    (alice_reader("w2-8", "Read-along, Reader A again", blocks=ALICE_2, lit="b1", meta="<b>Chapter II</b> · 0:19 of 12:40", chapter="Chapter II · The Pool of Tears", progress=2),
     "You tap Reader A.", "Libretto plays Reader A from the start of “Curiouser and curiouser!”, lit, following.", "P34 P1"),
]
WALKS.append(("2-switch-recording", "Switch to another recording of the same work",
              "Alice's Adventures in Wonderland: from Reader A, who has timings, to Reader B, who has none, and back. Between two recordings that both have timings, the sentence carries over directly (P31).", w2))

# ---- 3. waiting for a download
w3 = [
    (book_page("w3-1", "Book page", work="The Crocodile", author="Dostoevsky", by=CROC_BY, tone=3, desc=CROC_DESC,
               recs=croc_recs(sel_a=False, note_b="Not downloaded · streams"),
               primary=btn("Play", "filled", "play") + btn("Read", "neutral", "book"), count=" · 2"),
     "You choose Reader B, not downloaded, and tap Play.", "Libretto starts streaming part 1; a stream cannot be tied to the prepared bytes, so it starts downloading the part too.", "P21"),
    (player("w3-2", "Player, streaming", short="The Crocodile", author="Dostoevsky", tone=3, book_title="The Crocodile", reader_name="Reader B",
            label_html=labels("ready"), chapter="Part 1", elapsed="0:09", remaining="−29:51", pos=1,
            book_line='Whole book · 0% · 1 h 24 min left<div class="progress"><i style="width: 0%"></i></div>', playing=True,
            status=f'{icon("download", "i xs")} Read-along starts when this part has downloaded · 3.1 of 14.4 MB<div class="progress" style="width: 100%"><i style="width: 22%"></i></div>',
            actions=btn("Read along", "filled", "book") + ibtn("spark", "Companion", "icon-btn tonal")),
     "You hear the LibriVox notice.", "Libretto plays it: skips apply only to checked files. The player says read-along is waiting for the download.", "P21 P20"),
    (croc_reader("w3-3", "Reader, waiting", lit=None, linked=False, meta="<b>Part 1</b> · 0:40 of 30:00 · audio only", progress=2,
                 banner_html=banner("Read-along starts when this part has downloaded.", "download", 41)),
     "You tap Read along.", "Libretto opens the text where part 1 begins (a checked pairing), lights nothing and shows the download.", "P21"),
    (croc_reader("w3-4", "Reading while waiting", blocks=CROC_1[1:], lit=None, linked=False, meta="<b>Part 1</b> · 1:30 of 30:00 · audio only", progress=5,
                 banner_html=banner("Read-along starts when this part has downloaded.", "download", 83)),
     "You read along by eye while it downloads.", "Libretto changes no text place: listening without a link moves only the audio place.", "P5 P8"),
    (croc_reader("w3-5", "Read-along starts", blocks=CROC_1[1:], lit="c2", meta="<b>Part 1</b> · 1:52 of 30:00", progress=6,
                 banner_html=banner("Read-along is on. Part 1 downloaded and checked.", "check")),
     "You keep listening.", "Libretto finishes the download, checks it, moves to the local file at the same moment without a gap and lights the sentence being spoken.", "P22 P4"),
    (croc_reader("w3-6", "Next part ready ahead", blocks=CROC_1[2:], lit="c3", meta="<b>Part 1</b> · 2:30 of 30:00 · part 2 downloading", progress=8),
     "You keep reading along.", "Libretto downloads part 2 ahead, so the next part starts with read-along.", "P21"),
    (croc_reader("w3-7", "Part 2 begins", blocks=[("skip", "Skipped the LibriVox notice (0:17)", "Play it"), ("p", ["c10", "c11", "c12"])], lit="c10",
                 meta="<b>Part 2</b> · 0:18 of 24:10", progress=1, chapter="Chapter I"),
     "You reach the end of part 1.", "Libretto starts part 2, already checked, skips its checked notice and lights the first sentence; this part begins inside Chapter I, since a part is not a chapter.", "P20 P22"),
]
WALKS.append(("3-download-wait", "A recording that waits for its download",
              "The Crocodile, Reader B, played before anything was downloaded. Where its parts begin in the text is illustrative.", w3))

# ---- 4. a text with no timings
FRANK_D_SHEET = sheet("Where should the audio start?",
                      f'<div class="limit resume-place">{icon("pin", "i xs")}<span>Your reading place: Letter 2, “How slowly the time passes here…”</span></div>'
                      '<div class="group">'
                      + li("play", "From the beginning", "Part 1 · Letter 1")
                      + li("play", "Part 2 · Letter 2", "LibriVox’s title for this part · 13:12")
                      + li("play", "Part 3 · Letter 3 and 4", "28:40")
                      + "</div><p class=\"fine\">This recording has no sentence timings, so the audio cannot start at your sentence. Choose a part.</p>")
w4 = [
    (book_page("w4-1", "Book page", work="Frankenstein", author="Mary Shelley", by=FRANK_BY, tone=5, desc=FRANK_DESC,
               recs=[rec("Reader D", "8 h 30 min · 28 parts · one reader", labels("text", "transcript"), True,
                         "The book’s text can be read, and a transcript follows the voice. The text does not follow this voice."),
                     rec("Reader E", "9 h 10 min · 29 parts · one reader", labels("transcript"), False)],
               primary=btn("Play", "filled", "play") + btn("Read", "neutral", "book"), count=" · 3"),
     "You open Frankenstein and tap Read.", "Libretto has no place yet for this book; the labels say the text will not follow Reader D.", "P3"),
    (frank_reader("w4-2", "Reader, Letter 1", dock_html=dock_reading("<b>No place yet</b>Tap Listen to play Reader D"),
                  banner_html=banner("This text has no sentence timings for Reader D. It keeps its own place.")),
     "You start reading Letter 1.", "Libretto opens at the first heading; the text has no place until you set one.", "P3"),
    (frank_reader("w4-3", "Read on by eye", blocks=FRANK_1[3:] + FRANK_2, chapter="Letter 2",
                  dock_html=dock_reading("<b>No place yet</b>Tap Listen to play Reader D", move=True)),
     "You read on into Letter 2.", "Libretto changes no place as you scroll and offers Move my place here.", "P8"),
    (frank_reader("w4-4", "Place moved", blocks=FRANK_2, place="f8", chapter="Letter 2",
                  dock_html=dock_reading("<b>Your place: Letter 2</b>“How slowly the time passes…”", float_html=floating(toast_html=toast("Your place is Letter 2")))),
     "You tap Move my place here.", "Libretto sets your reading place to “How slowly the time passes here…”, marked by the bar.", "P13"),
    (frank_reader("w4-5", "Where should the audio start?", blocks=FRANK_2, place="f8", chapter="Letter 2",
                  dock_html=dock_reading("<b>Your place: Letter 2</b>“How slowly the time passes…”"), sheet_html=FRANK_D_SHEET),
     "You tap Listen.", "Libretto cannot start Reader D at your sentence, so it lists Reader D’s parts by their LibriVox titles.", "P3 P30 P32"),
    (frank_reader("w4-6", "Listening, text stays", blocks=FRANK_2, place="f8", chapter="Letter 2",
                  banner_html=banner("Reader D’s recording has no sentence timings. The text keeps its own place."),
                  dock_html=dock("<b>Part 2</b> · Letter 2 · 0:21 of 13:12", True, 2, linked=False)),
     "You choose Part 2.", "Libretto plays Reader D from the start of Part 2; the text keeps your place and lights nothing.", "P5 P29"),
    (frank_reader("w4-7", "Transcript", tab="transcript", now=2, chapter="Reader D · Part 2",
                  dock_html=dock("<b>Part 2</b> · Letter 2 · 0:21 of 13:12", True, 2, linked=False)),
     "You switch to Transcript.", "Libretto shows Reader D’s transcript, following the voice phrase by phrase, misspellings and all.", "P6"),
    (frank_reader("w4-8", "The story so far", tab="transcript", now=5, chapter="Reader D · Part 2",
                  dock_html=dock("<b>Part 2</b> · Letter 2 · 4:10 of 13:12", True, 32, linked=False),
                  sheet_html=companion_sheet("Up to what you have heard: Part 2, 4:10, from the transcript", COMPANION_ROWS
                                             + li("book", "Use where you read instead", "Letter 2, “How slowly the time passes…”"), COMPANION_FOOT)),
     "You listen to 4:10 and tap ✦.", "Libretto names its limit: what you have heard, from the transcript, since listening was set last; your reading place is offered instead.", "P36 P2"),
    (home("w4-9", "Home, next day",
          cont=continue_card(cover("Frankenstein", "Shelley", 5, "m2"), "Frankenstein",
                             ["Listening: <b>Reader D · Part 2 · 4:10</b>", "Reading: <b>Letter 2</b>"],
                             btn("Continue listening", "filled", "play") + btn("Continue reading", "neutral", "book")),
          shelves=[shelf("Popular", SHELF_POPULAR)], mini_html=mini("Frankenstein", "Part 2 · paused", 5, "Frank.", playing=False, p=32)),
     "You pause, close Libretto and open it the next day.", "Libretto shows both places, listening first because it was set last, each with its own button.", "P2 P29"),
]
WALKS.append(("4-no-timings", "A text with no timings",
              "Frankenstein, read by Reader D: the text can be read and the audio has a transcript, but no timings join them.", w4))

# ---- 5. large text
w5 = [
    (home("w5-1", "Home at the largest font size",
          cont=continue_card(cover("Alice’s Adventures", "Carroll", 1, "m2"), "Alice’s Adventures in Wonderland", ["Read by Reader A", "<b>Chapter I · 0:52</b>"],
                             btn("Resume", "filled", "play") + btn("Read", "neutral", "book"), quote="“So she was considering in her own mind…”"),
          shelves=[shelf("Read-along ready", SHELF_READALONG)],
          mini_html=mini("Alice’s Adventures in Wonderland", "Chapter I · paused", 1, "Alice", playing=False, p=7), text="200"),
     "You set Android’s font size to the largest and open Libretto.", "Libretto lays the screen out again: text grows (less for large text, as Android does), icons and touch targets stay 48 dp.", "P1"),
    (player("w5-2", "Player at the largest font size", short="Alice’s Adventures", author="Lewis Carroll", tone=1,
            book_title="Alice’s Adventures in Wonderland", reader_name="Reader A", label_html=labels("ready"),
            chapter="Chapter I · Down the Rabbit-Hole", elapsed="0:52", remaining="−11:04", pos=7,
            book_line='Whole book · 1% · 2 h 26 min left<div class="progress"><i style="width: 1%"></i></div>', playing=False,
            status=f'<span class="ok">{icon("check", "i xs")} On this phone</span>',
            actions=btn("Read along", "filled", "book") + ibtn("spark", "Companion", "icon-btn tonal"), text="200"),
     "You tap the mini player.", "Libretto’s player scrolls at this size; the title wraps instead of being cut, and the transport row stays one row.", ""),
    (alice_reader("w5-3", "Read-along at the largest font size", lit="a2", blocks=ALICE_1[2:], meta="<b>Chapter I</b> · 0:58 of 11:56", progress=8, text="200"),
     "You tap Play, then Read along.", "Libretto sets the book at 30 sp; the lit sentence and the controls under the thumb stay where they were.", "P4 P15"),
    (alice_reader("w5-4", "A sentence taller than the screen", lit="a3", blocks=[("p", ["a3"])], meta="<b>Chapter I</b> · 1:40 of 11:56", progress=14, text="200"),
     "You keep listening into a long sentence.", "Libretto, when one sentence is taller than the page, scrolls through it at a steady pace over its time, so the spoken part stays in view.", "P15"),
    (alice_reader("w5-5", "Tap a sentence at the largest size", lit="a4", blocks=[("p", ["a4"]), ("p", ["a5"])], meta="<b>Chapter I</b> · 2:31 of 11:56", progress=21, text="200",
                  float_html=floating(toast_html=toast("Moved from Chapter I, 1:52"))),
     "You tap “In another moment down went Alice…”.", "Libretto plays from it; the Undo chip wraps onto two lines instead of cutting its text.", "P10 P12"),
    (alice_reader("w5-6", "Paused, read ahead", blocks=[("p", ["a6"])], playing=False, meta="<b>Chapter I</b> · paused at 2:40", progress=22, text="200",
                  float_html=floating([pill("Back to your place", "up", place=True)]), move=True),
     "You pause and scroll ahead.", "Libretto stacks the two pills when they do not fit side by side; the place stays at 2:40.", "P8"),
    (alice_reader("w5-7", "Text size at the largest font size", blocks=[("p", ["a6"])], playing=False, meta="<b>Chapter I</b> · paused at 2:40", progress=22, text="200",
                  sheet_html=sheet("Text", '<div class="s-body"><div class="meta">Size</div><div class="slider"><i style="width: 20%"></i><b style="left: 20%"></b></div>'
                                   '<p class="meta">Your phone’s font size is at its largest. Libretto’s size is added to it.</p></div>')),
     "You open the text size sheet.", "Libretto says the phone’s size is at its largest and lets you make the book smaller or larger on top of it.", ""),
]
WALKS.append(("5-large-text", "Large text",
              "Android's largest font size (200%), on the home screen, the player, the reader and read-along of Alice's Adventures in Wonderland.", w5))


# =====================================================================================  pages
def toolbar() -> str:
    return ('<div class="toolbar"><span class="seg" role="group" aria-label="Theme">'
            '<button type="button" data-set-theme="light">Light</button><button type="button" data-set-theme="dark">Dark</button></span>'
            '<span class="seg" role="group" aria-label="Text size">'
            '<button type="button" data-set-text="100">Default text</button><button type="button" data-set-text="200">Largest text</button></span></div>')


def page(title: str, desc: str, body: str, depth: int = 1, tools: bool = True) -> str:
    p = "../" * depth
    back = f'<p><a href="{p}index.html">← All mockups</a></p>' if depth else ""
    return ("<!doctype html>\n"
            '<html lang="en"><head><meta charset="utf-8">'
            '<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">'
            f"<title>{title} · Libretto mockups</title>"
            f'<link rel="stylesheet" href="{p}assets/tokens.css"><link rel="stylesheet" href="{p}assets/libretto.css">'
            f'<script src="{p}assets/mockup.js"></script></head>\n<body>{SPRITE}\n'
            f'<header class="page-head">{back}<h1>{title}</h1><p>{desc}</p>{toolbar() if tools else ""}</header>\n'
            f"{body}\n</body></html>\n")


def screen_page(name: str) -> str:
    title, desc, frames = SCREENS[name]
    return page(title, desc, '<div class="frames">' + "\n".join(frames) + "</div>")


def walk_page(slug: str, title: str, desc: str, steps) -> str:
    items = []
    for n, (fr, did, app, rules) in enumerate(steps, 1):
        rule_attr = f' data-rule="{rules}"' if rules else ""
        rule_txt = f'<span class="rules">Rules {", ".join(rules.split())}</span>' if rules else ""
        items.append(f'<li class="step" data-step="{n}"{rule_attr}><div class="step-head"><span class="step-no">{n}</span>{rule_txt}</div>'
                     f'{fr}<p class="caption"><span class="did">{did}</span> <span class="app">{app}</span></p></li>')
    bar = ('<div class="wt-bar toolbar"><span class="seg" role="group" aria-label="Show">'
           '<button type="button" data-mode="all">All steps</button><button type="button" data-mode="one">One at a time</button></span>'
           '<button type="button" class="btn neutral" data-go="prev">Previous</button>'
           f'<span class="count">1 of {len(steps)}</span>'
           '<button type="button" class="btn tonal" data-go="next">Next</button></div>')
    rules_link = '<p class="wt-intro">The places shown follow <a href="../../../docs/position-rules.md">docs/position-rules.md</a>; each step names its rules.</p>'
    return page(f"Walk-through: {title}", desc, rules_link + bar + f'<ol class="wt-steps wt">{"".join(items)}</ol>')


def index_page() -> str:
    rows = []
    for name, (title, desc, frames) in SCREENS.items():
        rows.append(f'<tr><td><b>{title}</b><br><span class="muted">{desc}</span></td><td>{len(frames)}</td>'
                    f'<td><a href="screens/{name}.html?theme=light">Light</a><a href="screens/{name}.html?theme=dark">Dark</a>'
                    f'<a href="screens/{name}.html?theme=light&amp;text=200">Largest text</a></td></tr>')
    walks = []
    for slug, title, desc, steps in WALKS:
        walks.append(f'<tr><td><b>{title}</b><br><span class="muted">{desc}</span></td><td>{len(steps)}</td>'
                     f'<td><a href="walkthroughs/{slug}.html?theme=light">Light</a><a href="walkthroughs/{slug}.html?theme=dark">Dark</a></td></tr>')
    body = ('<main class="index">'
            '<p>Static pages: open them from the file system or on a phone. Nothing is fetched. On a phone each frame fills the screen; '
            'on a walk-through, Next and Previous step through it. The design choices are explained in <a href="../README.md">design/README.md</a>.</p>'
            '<h2>Screens</h2><table><thead><tr><th>Screen</th><th>Frames</th><th>Open</th></tr></thead><tbody>' + "".join(rows) + "</tbody></table>"
            '<h2>Walk-throughs</h2><p>The five checks of Phase 1. Each step says what the person did and what Libretto did.</p>'
            '<table><thead><tr><th>Walk-through</th><th>Steps</th><th>Open</th></tr></thead><tbody>' + "".join(walks) + "</tbody></table>"
            '<h2>Rules, palette and icon</h2><ul>'
            '<li><a href="../../docs/position-rules.md">Position rules</a> (docs/position-rules.md)</li>'
            '<li><a href="../palette.md">Palette and contrast</a> (design/palette.md)</li>'
            '<li><a href="../README.md">What was chosen and why</a> (design/README.md)</li></ul>'
            '<div class="icons"><img src="../icon.svg" alt="Libretto icon"><img class="mono" src="../icon-monochrome.svg" alt="Monochrome icon for themed icons"></div>'
            "</main>")
    return page("Libretto mockups, Phase 1", "Screens and walk-throughs for the owner's approval, light and dark, drawn at 360 by 800 dp.", body, depth=0)


def outputs() -> dict[Path, str]:
    files = {HERE / "assets" / "tokens.css": tokens_css(), DESIGN / "palette.md": palette_md(), HERE / "index.html": index_page()}
    for name in SCREENS:
        files[HERE / "screens" / f"{name}.html"] = screen_page(name)
    for slug, title, desc, steps in WALKS:
        files[HERE / "walkthroughs" / f"{slug}.html"] = walk_page(slug, title, desc, steps)
    return files


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--check", action="store_true", help="fail if a written file differs from what this script would write")
    args = ap.parse_args()
    stale = []
    for path, text in outputs().items():
        if args.check:
            if not path.is_file() or path.read_text(encoding="utf-8") != text:
                stale.append(str(path.relative_to(DESIGN.parent)))
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
    if stale:
        print("out of date, run design/mockups/generate.py:\n  " + "\n  ".join(stale))
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
