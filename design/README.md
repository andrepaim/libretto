# Libretto design

The [Phase 1 mockups](mockups/index.html) were approved on 1 December 2026. They illustrate the original design and the [position rules](../docs/position-rules.md). See the [current Android screenshots](../docs/demos/README.md) for the implemented reader and companion.

The Android app has since added a **Continue listening** shelf, downloadable editions, on-device transcripts, Settings, chapter navigation, passage search, bookmarks with notes, and a character index. Tap a dotted name to open its character card. Tap elsewhere in a timed sentence to play it. The screen descriptions below refer to the original mockups.

## What is here

| Path | What |
|---|---|
| [`mockups/index.html`](mockups/index.html) | Start here: every screen and walk-through, in light and dark |
| `mockups/screens/*.html` | The seven screens, several states each, drawn at 360 by 800 dp |
| `mockups/walkthroughs/*.html` | The five walk-throughs of the Phase 1 check, numbered, one line under each step |
| `mockups/assets/` | `libretto.css` (components), `tokens.css` (colours, written from the palette), `mockup.js` (theme, text size, stepping) |
| `mockups/generate.py` | Writes the pages, `tokens.css` and `palette.md`, so that about eighty phone frames stay consistent. Run `python3 design/mockups/generate.py` after editing it; `--check` fails if a page is out of date |
| [`palette.md`](palette.md) | Every colour in both themes, what it is for, and the contrast of every pair used |
| `icon.svg`, `icon-monochrome.svg` | The adaptive icon at 108 dp, and its one-colour layer for Android's themed icons |

The pages open from the file system with no build and make no request: no web fonts, no remote images, no script beyond `mockup.js`. On a phone, each frame fills the screen and a walk-through steps with Next and Previous. Useful parameters: `?theme=light|dark`, `?text=200` (Android's largest font size), `?solo=<frame id>` (one frame alone, for screenshots), `?step=<n>`.

## What the mockups are drawn with

Both Android apps use Jetpack Compose and Material 3. The mockups use familiar components including top app bars, a navigation bar, cards, list items, filter chips, segmented tabs, modal bottom sheets, a snackbar with an action, sliders, switches and a `LazyColumn` of text. The two things that need custom drawing are named where they appear: the lit band (rounded rectangles drawn behind the sentence's lines from the `TextLayoutResult`) and the place bar in the margin. Nothing relies on blur, backdrop filters or CSS-only effects.

The mockups use system fonts. The Android app bundles [Inter and Newsreader](../app/src/main/res/font/) for the interface and book text respectively.

## How it relates to DistillPod

A person who has both should see siblings: the same warm ink and paper surfaces, the same rule of one accent and one filled button per screen, the same type pair, corner radii and 4 dp grid, the same player layout (art, title, scrubber, a transport row with a round play button in the text colour, one wide filled action) and the same icon construction (a gradient mark with cut-outs on a radial ink plate). What differs is the colour, lapis blue instead of ember amber, and the mark, an open book with its spoken line lit instead of a drop with a play opening. No colour value is shared apart from white.

## Each screen

**Home and shelves.** One Continue card at the top, because the common case is one book in progress, with the place to resume written out (part, time and the opening words of the sentence) so the person can tell before tapping whether it is where they think. Shelves follow in the plan's order; a tick on a cover means one of the work's recordings is read-along ready, and the label proper stays on the recording. My books shows a book without timings with both its places, listening and reading, since neither follows from the other (P2).

**Search and filters.** One field, searched on the phone, with the four filters of §6 as chips for a quick choice and a sheet for all of them, as DistillPod does. A result shows the best its recordings offer; the book page shows each recording's own label.

**Book page.** The work at the top, then its recordings as selectable cards, each with reader, length, number of parts, whether one person reads it, and its labels. A recording whose label could mislead says in one plain line what you get ("The text does not follow this voice"). The ⓘ next to Recordings explains the four labels once. Your place is per work and shown above the buttons.

**Player.** DistillPod's player, with Read along as the one filled action and the companion beside it. The scrubber is the current part (a LibriVox file), with ticks where chapters fall; the thin line under it is the whole book, as §6 asks. The status line says what the app is doing with the audio: on the phone, notices skipped, or read-along waiting for a download. Speed, sleep ("End of chapter") and the notice skip share one sheet.

**Reader.** A single scrolling column, not pages, because the voice moves continuously and pages would flip under the listener; Compose builds this as a `LazyColumn` of paragraphs. Book text is 18 sp serif with a line height of 1.6, ragged right with hyphenation, paragraphs indented and not spaced, which is how a printed novel reads. The side margins are 22 dp, which leaves a measure of about 38 to 42 characters on a 360 dp phone: short, but wider margins would make it shorter still. Everything the thumb needs is in the dock at the bottom (transport, Move my place here, the companion); the top bar holds the chapter, which opens the contents when tapped, the text sheet and the overflow menu. A tap on a sentence plays from it where there are timings (P10) and shows or hides the controls where there are none (P11); everything else on a sentence is in the long-press menu.

**Read-along.** The spoken sentence sits in a band of `lit-bg`. The band fades from one sentence to the next in about 180 ms instead of jumping, and the page does not move with every sentence: it stays still while the lit sentence moves down through the upper two thirds, and when the sentence passes two thirds of the way down, the page glides (about 350 ms) to put it back at the top third. So the text is still for most of a minute at a time, and when it moves it moves once. A sentence taller than the screen, which happens at large text, scrolls through at a steady pace over its own duration. At a chapter's end the heading of the next chapter comes to the top third with its first sentence; a checked notice that was skipped leaves a line at the spot ("Skipped the LibriVox notice (0:18) · Play it"), and while the reader says something that is not in the text, nothing is lit and a marker shows where the audio is. Passages never read aloud are muted with a label and never lit. A scroll by hand stops following and offers "Back to the voice" just above the thumb.

**AI companion.** One sheet from the ✦ in the dock or the player, with the four features of §6 as list items, and the limit written at the top of every sheet and answer ("Up to your place: Chapter II, ‘Curiouser and curiouser!’"). Answers are set in the reading serif. Every answer can be reported from inside the app. The sign-in is Libretto's own consent, listing what is sent; declining leaves a calm "The companion is off" and everything else working. On a recording with no place in the text, the sheet says why and offers a recording where it works.

## Large text

At Android's largest font size (200%) text grows the way Android 14 grows it, less for large sizes than for small (the sizes in `libretto.css` are interpolated from the platform's table as I recall it; to be confirmed on the phone). Icons and touch targets stay 48 dp. Book text becomes 30 sp. The top bar of the reader drops the book title and lets the chapter take two lines; the player scrolls; the Continue card drops its cover; pills and chips wrap instead of cutting their words. Libretto's own text size adds to the phone's.

## Original design review questions

1. **How strong the lit band is.** The brief asks for 3:1 between the band and the text around it, and 4.5:1 for the sentence on the band. Only a middle tone meets both, so the band is a clear lapis block in both themes, and at the largest text a long sentence turns most of the page blue. A softer tint with a 3 dp lapis bar in the margin would meet 3:1 through the bar instead and be quieter over hours; it would need the rule to be read that way.
2. **The colour.** Lapis blue for ink and evening reading, against DistillPod's amber. A blue band can be mistaken for text selection, so selection in the app should use a neutral colour.
3. **Scroll, not pages**, and the follow step (still for two thirds of a screen, then one glide). A paged reader is the other choice; it would need its own rule for when a page turns under the voice.
4. **Book typography**: indented paragraphs without space between, ragged right with hyphenation, 18 sp at 1.6. Many phone readers space paragraphs instead.
5. **Tap a sentence plays it, even when paused**, with Undo for five seconds, as the plan's session says. It makes a stray tap start the audio.
6. **One Continue card, not a carousel.**
7. **The icon's mark**: an open book with its lit line, at the same weight as DistillPod's drop.

## What these mockups are not

- The sample text of *Alice's Adventures in Wonderland* and *Frankenstein* is quoted from the public-domain editions; that of *The Crocodile* (Constance Garnett's translation) was written from memory and should be checked against the edition before it is used anywhere but here. Lengths, times, sizes and the transcript are illustrative; readers are "Reader A" and so on.
- The lock screen in walk-through 1 is Android's own and is drawn roughly.
- Animations are described, not shown.
- The mockups do not exercise TalkBack or the app’s bookmark and note editor. Check those on Android.
