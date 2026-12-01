# Libretto palette

Written by `design/mockups/generate.py`; the mockups' `assets/tokens.css` is written from the same list, and `tools/tests/test_mockups.py` recomputes every ratio below.

## How it relates to DistillPod

DistillPod's Ember palette is warm-neutral chrome with one amber accent, kept for its main action. Libretto keeps the warm-neutral surfaces, the way the roles are used (one accent, one filled button per screen, warm grey text) and the same corner and spacing scale, so the two read as siblings. Its own colour is a lapis blue, the colour of ink, in place of amber, and its surfaces are a shade warmer in light (paper) and a shade lighter in dark. Apart from white, none of the values is one of DistillPod's.

The reader has its own three tokens: `read-bg`, `read-text` and `read-muted`. In dark, book text is a little softer than interface text (14:1 instead of 16:1), which is easier over hours. The lit sentence is a band of `lit-bg`, strong enough to be told from the text around it at 3:1, with the sentence in `lit-text` on it at 4.5:1 or more. A band that meets both has to be a middle tone in both themes; see README.md, which lists this as the first matter of taste.

Light and dark follow the phone's setting. Material You wallpaper colours are not used, as in DistillPod: they would replace the lit band's colour with one that has not been checked.

## Tokens

| Token | Light | Dark | Used for |
|---|---|---|---|
| `bg` | `#FAF6EE` | `#12110F` | The page behind every screen |
| `s1` | `#F3EEE4` | `#1B1A17` | Cards, the navigation bar, the reading dock |
| `s2` | `#EDE6D9` | `#24221F` | Sheets, banners, the search field |
| `s3` | `#E4DBCB` | `#2F2C28` | Mini player, pills, the Transcript label, pressed sentence |
| `s4` | `#D9CFBD` | `#3B3733` | Switch track when off |
| `text` | `#1D1915` | `#F1ECE4` | Interface text and icons; the play button's circle |
| `muted` | `#665D52` | `#ADA597` | Secondary text: authors, times, states |
| `outline` | `#857C70` | `#7F776B` | Borders that must be seen: chips, the Text available label, radio buttons |
| `divider` | `#D8CEBE` | `#38342F` | Dividers and empty progress tracks (decorative) |
| `accent` | `#2D55A0` | `#9DB8F2` | The one filled button per screen, links, progress, the current step |
| `on-accent` | `#FFFFFF` | `#0D1F44` | Text and icons on the accent |
| `accent-container` | `#DCE5F7` | `#22324F` | The Read-along ready label, tonal buttons, selected chips and tabs |
| `on-accent-container` | `#0F2650` | `#D7E2FB` | Text on accent-container |
| `read-bg` | `#FBF7EF` | `#12110F` | The page of the reader |
| `read-text` | `#211D18` | `#E4DED3` | Book text. In dark it is a little softer than the interface text, for long reading |
| `read-muted` | `#6E6559` | `#A39B8E` | Chapter numbers, passages not read aloud, markers in the text |
| `lit-bg` | `#7186AE` | `#4F6B9C` | The band behind the sentence being spoken |
| `lit-text` | `#120F0B` | `#FAF6EF` | The sentence being spoken |
| `place` | `#2D55A0` | `#9DB8F2` | The 'Your place' bar and underline where text and audio are not linked |
| `error` | `#A8281F` | `#FF8A80` | Errors and a part that lost its read-along |
| `success` | `#2E6B3A` | `#8FD9A0` | 'On this phone', a check passed |
| `inverse` | `#2E2A25` | `#EDE7DD` | The Undo chip |
| `on-inverse` | `#F3EEE6` | `#24211D` | Text on the Undo chip |
| `inverse-accent` | `#A9C2F5` | `#2D55A0` | The Undo action |
| `tile-1` | `#34466B` | `#3B4A6B` | Cover tile |
| `tile-2` | `#6B3434` | `#6B3B3B` | Cover tile |
| `tile-3` | `#36543F` | `#3E5A4A` | Cover tile |
| `tile-4` | `#5A4628` | `#5A4A32` | Cover tile |
| `tile-5` | `#463A5C` | `#4A3D5E` | Cover tile |
| `tile-6` | `#2A5055` | `#2F5458` | Cover tile |
| `tile-text` | `#FBF7EF` | `#F6F1E7` | Title and author on a cover tile |
| `lock-bg` | `#1E2633` | `#141A24` | Mockups only: a stand-in for the phone's lock screen |
| `lock-text` | `#F3EEE6` | `#F3EEE6` | Mockups only: lock screen clock |
| `desk` | `#E6E0D5` | `#050505` | Mockups only: the page around the phones |

Two values in the stylesheet are not colours of their own: the scrim behind a sheet and the shadow under a floating pill, both black or ink at partial opacity.

## Contrast

WCAG 2 contrast ratio, from the relative luminance of each colour. Body text needs 4.5:1; large text and the parts of the interface that must be seen (borders, the lit band against its neighbours, a progress line) need 3:1.

| Theme | Foreground | Background | Kind | Ratio | Needs | Where |
|---|---|---|---|---|---|---|
| light | `text` | `bg` | body | 16.21:1 | 4.5:1 | Interface text on the page |
| light | `text` | `s1` | body | 15.11:1 | 4.5:1 | Text on cards, the navigation bar and the dock |
| light | `text` | `s2` | body | 14.08:1 | 4.5:1 | Text on sheets and banners |
| light | `text` | `s3` | body | 12.72:1 | 4.5:1 | Mini player, pills, the Transcript label |
| light | `muted` | `bg` | body | 5.99:1 | 4.5:1 | Secondary text on the page |
| light | `muted` | `s1` | body | 5.58:1 | 4.5:1 | Secondary text on cards and the dock |
| light | `muted` | `s2` | body | 5.20:1 | 4.5:1 | Secondary text on sheets |
| light | `muted` | `s3` | body | 4.70:1 | 4.5:1 | Secondary text on the mini player |
| light | `read-text` | `read-bg` | body | 15.68:1 | 4.5:1 | Book text |
| light | `read-muted` | `read-bg` | body | 5.36:1 | 4.5:1 | Chapter numbers, passages not read aloud, markers |
| light | `read-muted` | `s1` | body | 4.95:1 | 4.5:1 | The skipped-notice line in the text |
| light | `lit-text` | `lit-bg` | body | 5.21:1 | 4.5:1 | The sentence being spoken |
| light | `accent` | `bg` | body | 6.68:1 | 4.5:1 | Links and text buttons on the page |
| light | `accent` | `s1` | body | 6.22:1 | 4.5:1 | Text buttons on cards and the dock; the dock's progress line |
| light | `accent` | `s2` | body | 5.80:1 | 4.5:1 | Text buttons on sheets |
| light | `accent` | `read-bg` | body | 6.73:1 | 4.5:1 | The current marker in the text |
| light | `on-accent` | `accent` | body | 7.20:1 | 4.5:1 | The filled button |
| light | `on-accent-container` | `accent-container` | body | 11.74:1 | 4.5:1 | Read-along ready label, tonal buttons, selected chips |
| light | `error` | `bg` | body | 6.52:1 | 4.5:1 | Errors on the page |
| light | `error` | `s3` | body | 5.12:1 | 4.5:1 | The label of a part without read-along |
| light | `success` | `bg` | body | 5.94:1 | 4.5:1 | 'On this phone' on the player |
| light | `success` | `s1` | body | 5.54:1 | 4.5:1 | 'On this phone' on cards |
| light | `on-inverse` | `inverse` | body | 12.34:1 | 4.5:1 | Undo chip text |
| light | `inverse-accent` | `inverse` | body | 7.95:1 | 4.5:1 | Undo action |
| light | `bg` | `text` | body | 16.21:1 | 4.5:1 | The play icon inside the play button |
| light | `tile-text` | `tile-1` | body | 8.80:1 | 4.5:1 | Cover tile |
| light | `tile-text` | `tile-2` | body | 9.07:1 | 4.5:1 | Cover tile |
| light | `tile-text` | `tile-3` | body | 7.87:1 | 4.5:1 | Cover tile |
| light | `tile-text` | `tile-4` | body | 8.39:1 | 4.5:1 | Cover tile |
| light | `tile-text` | `tile-5` | body | 9.73:1 | 4.5:1 | Cover tile |
| light | `tile-text` | `tile-6` | body | 8.27:1 | 4.5:1 | Cover tile |
| light | `lock-text` | `lock-bg` | large | 13.17:1 | 3:1 | Lock screen clock (mockups only) |
| light | `lit-bg` | `read-bg` | non-text | 3.43:1 | 3:1 | The lit band against the text around it |
| light | `place` | `read-bg` | non-text | 6.73:1 | 3:1 | The 'Your place' bar and underline |
| light | `outline` | `bg` | non-text | 3.81:1 | 3:1 | Chip and label borders on the page |
| light | `outline` | `s1` | non-text | 3.55:1 | 3:1 | Borders on cards |
| light | `outline` | `s2` | non-text | 3.31:1 | 3:1 | Sheet handle and borders on sheets |
| light | `text` | `s1` | non-text | 15.11:1 | 3:1 | The play button against the dock |
| light | `accent` | `divider` | non-text | 4.62:1 | 3:1 | Progress against its empty track |
| dark | `text` | `bg` | body | 16.05:1 | 4.5:1 | Interface text on the page |
| dark | `text` | `s1` | body | 14.80:1 | 4.5:1 | Text on cards, the navigation bar and the dock |
| dark | `text` | `s2` | body | 13.49:1 | 4.5:1 | Text on sheets and banners |
| dark | `text` | `s3` | body | 11.81:1 | 4.5:1 | Mini player, pills, the Transcript label |
| dark | `muted` | `bg` | body | 7.73:1 | 4.5:1 | Secondary text on the page |
| dark | `muted` | `s1` | body | 7.13:1 | 4.5:1 | Secondary text on cards and the dock |
| dark | `muted` | `s2` | body | 6.50:1 | 4.5:1 | Secondary text on sheets |
| dark | `muted` | `s3` | body | 5.69:1 | 4.5:1 | Secondary text on the mini player |
| dark | `read-text` | `read-bg` | body | 14.10:1 | 4.5:1 | Book text |
| dark | `read-muted` | `read-bg` | body | 6.86:1 | 4.5:1 | Chapter numbers, passages not read aloud, markers |
| dark | `read-muted` | `s1` | body | 6.33:1 | 4.5:1 | The skipped-notice line in the text |
| dark | `lit-text` | `lit-bg` | body | 4.98:1 | 4.5:1 | The sentence being spoken |
| dark | `accent` | `bg` | body | 9.50:1 | 4.5:1 | Links and text buttons on the page |
| dark | `accent` | `s1` | body | 8.76:1 | 4.5:1 | Text buttons on cards and the dock; the dock's progress line |
| dark | `accent` | `s2` | body | 7.99:1 | 4.5:1 | Text buttons on sheets |
| dark | `accent` | `read-bg` | body | 9.50:1 | 4.5:1 | The current marker in the text |
| dark | `on-accent` | `accent` | body | 8.15:1 | 4.5:1 | The filled button |
| dark | `on-accent-container` | `accent-container` | body | 9.87:1 | 4.5:1 | Read-along ready label, tonal buttons, selected chips |
| dark | `error` | `bg` | body | 8.27:1 | 4.5:1 | Errors on the page |
| dark | `error` | `s3` | body | 6.08:1 | 4.5:1 | The label of a part without read-along |
| dark | `success` | `bg` | body | 11.32:1 | 4.5:1 | 'On this phone' on the player |
| dark | `success` | `s1` | body | 10.44:1 | 4.5:1 | 'On this phone' on cards |
| dark | `on-inverse` | `inverse` | body | 13.03:1 | 4.5:1 | Undo chip text |
| dark | `inverse-accent` | `inverse` | body | 5.85:1 | 4.5:1 | Undo action |
| dark | `bg` | `text` | body | 16.05:1 | 4.5:1 | The play icon inside the play button |
| dark | `tile-text` | `tile-1` | body | 7.85:1 | 4.5:1 | Cover tile |
| dark | `tile-text` | `tile-2` | body | 8.06:1 | 4.5:1 | Cover tile |
| dark | `tile-text` | `tile-3` | body | 6.74:1 | 4.5:1 | Cover tile |
| dark | `tile-text` | `tile-4` | body | 7.58:1 | 4.5:1 | Cover tile |
| dark | `tile-text` | `tile-5` | body | 8.80:1 | 4.5:1 | Cover tile |
| dark | `tile-text` | `tile-6` | body | 7.37:1 | 4.5:1 | Cover tile |
| dark | `lock-text` | `lock-bg` | large | 15.12:1 | 3:1 | Lock screen clock (mockups only) |
| dark | `lit-bg` | `read-bg` | non-text | 3.52:1 | 3:1 | The lit band against the text around it |
| dark | `place` | `read-bg` | non-text | 9.50:1 | 3:1 | The 'Your place' bar and underline |
| dark | `outline` | `bg` | non-text | 4.27:1 | 3:1 | Chip and label borders on the page |
| dark | `outline` | `s1` | non-text | 3.94:1 | 3:1 | Borders on cards |
| dark | `outline` | `s2` | non-text | 3.59:1 | 3:1 | Sheet handle and borders on sheets |
| dark | `text` | `s1` | non-text | 14.80:1 | 3:1 | The play button against the dock |
| dark | `accent` | `divider` | non-text | 6.22:1 | 3:1 | Progress against its empty track |

## Not checked here

- Text drawn over a cover tile is always `tile-text`, and tiles never carry body text smaller than 9.5 sp (the author line, set in capitals with wide spacing). Real cover art, if it is ever used, needs its own scrim.
- Disabled controls are not used in the mockups; a control that cannot act is left out and the reason is said in words.
