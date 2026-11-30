# Phase 0 screening survey

The screening survey of the proposal (section 11, "Also in this phase"): the tools run, with no listening, on 60 recordings nobody chose. It screens the tools on books picked at random. **It is not a measure of how much of the catalog can have read-along**: a clear winner can be wrong, and only the first audio file of each recording is tried.

## The group and the draw

The group is every recording of the catalog copy of 2026-11-30 that is in English, links a Project Gutenberg book, and has one reader according to the catalog (conditions 1 to 3 of [phase0-test-set.md](phase0-test-set.md)): 6,034 recordings. Left out before the draw: the recordings of the works opened while building the tools, the 50 most downloaded of the group, the twenty works listed in the test set, and every recording of the same work as any of these, 142 in all, leaving 5,892. The draw is 60 of them, `random.Random("libretto-phase0-survey-2026-11-30").sample` of the sorted identifiers, in `data/testset/2026-11-30/survey.json` (`draw`, `draw_details`). The survey runs on exactly those 60, in the draw's order; `libretto_tools.survey` refuses any other identifier.

## What is run

For each recording (`python -m libretto_tools.survey run --date 2026-11-30`):

1. **Text.** The Gutenberg number the catalog links (`draw_details.gutenberg_id`), from the mirrors of `fetch.MIRRORS` in order, never gutenberg.org. When no mirror serves a plain-text file (`<n>-0.txt`, `<n>.txt`, `<n>-8.txt`), the book's folder is listed on the mirrors, once each until one has it.
2. **Import.** The importer of this branch, version 0.2.0, through Gradle.
3. **Audio.** The first audio file in listening order (`fetch recording --first-file`), checked against the Internet Archive's size, SHA-1 and MD5.
4. **Recognition.** `base-whole-tokens`: whisper.cpp at the pinned revision, the multilingual base model, the file in one run, on the processor.
5. **Locate.** The matcher (`libretto_tools.match`, version 0.1.0, method B) with its own thresholds, on that one file. Its timing file is written to the survey's own folders.

One request at a time, with the fetch tool's pause of 1 second after the end of each answer. Everything fetched or made is kept under `data/survey/2026-11-30/` (never committed).

## Definitions

Fixed before the survey was run. Each recording gets the **first** of these outcomes that applies.

| Outcome | Definition |
|---|---|
| `text_unavailable` | No mirror serves a plain-text file of the book, and no mirror has a folder for it (or every mirror failed) |
| `not_plain_text` | Either no mirror serves a plain-text file but a mirror has the book's folder (for example an HTML-only book, or one with only a zip file), or the source file has fewer words (rule N1, header and licence included) than a fifth of what the recording's catalog length implies at 150 words a minute (for example a multi-volume index) |
| `import_failed` | The importer exits with an error |
| `import_suspect` | The import succeeded but at least one sign below applies. The later steps still run, and where the file was located is reported beside it |
| `audio_failed` | The first audio file cannot be fetched, or its checksums differ from the Archive's |
| `recognition_failed` | The recogniser fails, or recognises no word |
| `locate_failed` | The matcher stops with an error |
| `clear_winner` | The matcher accepts at least one region of the file: a place whose runner-up scores at most 0.5 of it (`max_rival_ratio`), with at least 60% of its text words matched exactly (`min_match_rate`) and an anchor rate of at least 0.12 (`min_anchor_rate`). These are the matcher's own thresholds; the survey adds none |
| `no_clear_winner` | The matcher finds a region (a chain of anchors scoring at least 16) but accepts none. The reason names each threshold the best region fails |
| `not_located` | The matcher finds no region at all, including a file it judges to hold only a LibriVox notice |

**Signs that an import looks wrong**, each a fixed automatic test of the edition:

| Sign | Test |
|---|---|
| `no_chapters` | No chapter found in a text of at least 15,000 words |
| `other_share` | More than 10% of the words lie in `other` blocks |
| `long_sentence` | A sentence of more than 400 words |
| `lost_text` | The source has more words than the edition by more than 5,000 plus a tenth of the source's words |

The numbers were set on the seven tuning texts imported with importer 0.2.0, none of which they flag: there the longest sentence has 223 words, `other` blocks hold at most 1.0% of the words, and the import drops at most 3,174 of the source's words (the licence of 1661).

**Where a located file was placed**, from the first sentence of the matcher's main region (the accepted region with the highest score, or for `no_clear_winner` the best region):

| Place | Definition |
|---|---|
| `front_matter` | Before the start of the first top-level chapter |
| `first_chapter` | Inside the first top-level chapter, including the chapters it contains. A top-level chapter is one no chapter of a lower level contains: a story of a collection, or a chapter of a novel |
| `elsewhere` | Anywhere after that: a later chapter or story, or text between or after the chapters |
| `no_chapters` | The edition has no chapters |

The place is reported with the title of the top-level chapter, its number among them, and the share of the edition's words that come before it ("depth"). A first file that lands deep in a book, or in another story of a collection, is worth a look.

**The check of the clear winners.** Ten recordings with outcome `clear_winner` (or `import_suspect` with a clear winner) are drawn with `random.Random("libretto-phase0-survey-check-2026-11-30").sample` of their sorted identifiers. For each, the recognised words are read against the text at the place found (`python -m libretto_tools.survey show <id> --date 2026-11-30` prints the first, middle and last sentences placed with what was heard there), and the place is judged right or wrong. Every recording whose outcome is not a clear winner, and every clear winner placed `elsewhere`, is also looked at by hand.
