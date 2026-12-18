# Phase 0 screening survey

> **Research archive.** These screening results describe the sampled catalog copy. They do not count the editions available in the app. See the [documentation index](README.md) for current guides.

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

How it was run on 30 November 2026, between 19:56 and 20:56 UTC: recording 355 alone first, to try the chain; then the draw in order, one recording at a time, for eleven more; then, stopped during the recognition of 5001 and resumed with `--workers 3`, so that up to three recognitions ran side by side while requests and imports still went one at a time; then 2718 (`--retry import_failed`, to record the importer's own message) and 22985 (`--retry audio_failed`, after the fix to `fetch` described below) again. A rerun skips every step whose output is there, so nothing was fetched twice except the LibriVox record of 22985.

## Definitions

Fixed before the survey was run, and committed before it (commit `50a9ad9`). Each recording gets the **first** of these outcomes that applies.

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

## Results

| Outcome | Recordings |
|---|---|
| `text_unavailable` | 0 |
| `not_plain_text` | 0 |
| `import_failed` | 2 |
| `import_suspect` | 8 (all 8 first files located with a clear winner) |
| `audio_failed` | 1 |
| `recognition_failed` | 0 |
| `locate_failed` | 0 |
| `clear_winner` | 48 |
| `no_clear_winner` | 0 |
| `not_located` | 1 |
| **All** | **60** |

In the proposal's two terms:

- **Texts that import: 58 of 60.** Every one of the 60 texts was on the first mirror tried (`mirrors.xmission.com`), 34 as `<n>-0.txt` and 26 as `<n>.txt`. Two imports failed. Of the 58, eight raised an automatic sign, and reading them showed that only three of those signs point at a real fault, while at least eleven imports without any sign are wrong in their chapters or blocks (below).
- **First audio files located with a clear winner: 56 of 57** that were recognised (48 plus the 8 under `import_suspect`); 56 of the 60 drawn. The one not located is a correct refusal: the file is a preface the linked text does not have. No first file got a place without a clear winner. Among the clear winners the runner-up never scored more than 0.061 of the winner (14938); the next highest are 0.048, 0.032 and 0.030. 51 files are `matched` and 5 `partly_matched`.

Where the clear winners were placed, by the rule: `front_matter` 25, `first_chapter` 19, `elsewhere` 6, `no_chapters` 6. Read by hand, all 56 places are the start of what the first file reads: a title page, preface, introduction, dedication or prologue, or the first chapter or story. Only one lies deep in its text: 11631, *Urbain Grandier*, placed in part 9 of 22 at 45% of the words, because the catalog links Gutenberg 2760, the complete *Celebrated Crimes*, for a recording of one of its parts; the place is right. The other five `elsewhere` are importer faults that put a chapter before the real first one (a book title, a publisher's notice or entries of the contents made chapters). Several `front_matter` places are really the first chapter: the matcher placed a contents line or a title before it (431, 6199, 17777), the first chapter has no heading in the text (4088, 11389), or the importer lost the part heading (8514).

### The ten clear winners checked

The sample (seed `libretto-phase0-survey-check-2026-11-30`): 5001, 6331, 6964, 7391, 8514, 10468, 11392, 14938, 17841, 18984. For each, the first three, the middle and the last two sentences the matcher placed were read against the recognised words at their times. **All ten places are right**: the words heard are the words of the text at that place, apart from recognition errors ("no more cherries" for "no more juries" in the dramatised *Lysistrata*, 5001; "My nose gays our for captives" for "My nosegays are for captives", 6964). The only wrong placements seen are single lines placed at the start of a region that were never read (fault M1 below), for example "Frontispiece." placed on the heard "Fly. Fly." in 18984 and the date "1877." on "Part 1" in 17841.

Outside the sample, the first placed sentences of every other clear winner were read the same way, with the same result: right places, and the same kind of stray line at the start.

### The 60

"Place (rule)" is the automatic place, with the number of the top-level chapter among them and the depth when it is 2% or more. "What it is" is what reading the recognised words against the text showed. Titles and lengths are from the catalog and the first audio file.

| # | LibriVox | Title | Gutenberg | First file | Outcome | Place (rule) | What it is |
|---|---|---|---|---|---|---|---|
| 1 | 355 | Marvelous Land of Oz | 54 | 2.9 min | import suspect (no chapters); clear winner | no chapters | Right: author's note and dedication. Importer: no chapter found (bare title headings) |
| 2 | 431 | Turn of the Screw | 209 | 17.9 min | clear winner | front matter | Right: the prologue. Three contents numerals placed at the announcement |
| 3 | 1789 | Mirror of the Sea | 1058 | 32.5 min | clear winner | front matter | Right: contents and chapters I-III; a 1919 author's note read that the 1907 text lacks |
| 4 | 2615 | Eight Strokes of the Clock | 7896 | 26.5 min | clear winner | first chapter (1/8) | Right: chapter I |
| 5 | 2718 | Brazilian Tales | 21040 |  | import failed |  | The file declares ASCII and holds two Latin-1 bytes; the importer refuses it |
| 6 | 3309 | Bunner Sisters | 311 | 16.5 min | clear winner | elsewhere (2/3) | Right: Part I, chapter I. The book title is made a chapter |
| 7 | 3656 | Pair of Blue Eyes | 224 | 3.8 min | clear winner | front matter | Right: title and preface |
| 8 | 3705 | Sir Dominick Ferrand | 2716 | 18.2 min | clear winner | first chapter (1/8) | Right: chapter I |
| 9 | 3877 | Old Curiosity Shop (version 2) | 700 | 4.6 min | not located |  | Correct refusal: the file is Dickens's preface, which Gutenberg 700 lacks |
| 10 | 4073 | Essays on Political Economy | 15962 | 35.0 min | import suspect (no chapters); clear winner | no chapters | Right: first essay. Importer: no chapter found (essay titles) |
| 11 | 4088 | Dueling Machine | 30796 | 50.2 min | clear winner | front matter | Right: opening (unnumbered first section) |
| 12 | 4761 | Americans and Others | 16722 | 28.5 min | clear winner | first chapter (1/1) | Right: first essay. Essay titles not found as chapters |
| 13 | 5001 | Lysistrata | 7700 | 50.2 min | clear winner | first chapter (1/1), depth 18% | Right: start of the play (a drama, read by one reader); poor recognition of voices |
| 14 | 5182 | Dawn of a To-morrow | 460 | 18.8 min | clear winner | front matter | Right: title page, chapter I |
| 15 | 5595 | House of the Whispering Pines | 10083 | 22.5 min | clear winner | first chapter (1/4) | Right: Book One, chapter I |
| 16 | 5603 | Little Sister Snow | 5960 | 20.2 min | clear winner | first chapter (1/7) | Right: chapter I |
| 17 | 5615 | Wessex Tales | 3056 | 3.6 min | clear winner | front matter | Right: preface |
| 18 | 6199 | Mr. Justice Raffles | 9806 | 12.8 min | clear winner | front matter | Right: chapter I. The book title placed on the heard "Chapter I" |
| 19 | 6331 | Jimmyjohn Boss and Other Stories | 1390 | 1.8 min | clear winner | front matter | Right: dedication and preface |
| 20 | 6762 | Legend of Sleepy Hollow (Version 2) | 41 | 43.4 min | clear winner | front matter | Right: opening |
| 21 | 6921 | Kipps | 39162 | 50.7 min | clear winner | first chapter (1/2) | Right: Book I, chapter 1 |
| 22 | 6964 | Poems: Series Two | 2679 | 6.7 min | clear winner | first chapter (1/167) | Right: preface (poetry) |
| 23 | 7128 | Ashton-Kirk, Secret Agent | 39940 | 3.0 min | clear winner | front matter | Right: introduction |
| 24 | 7391 | Lady Baltimore | 1386 | 5.1 min | clear winner | front matter | Right: "To the Reader" |
| 25 | 7646 | Jewels of Gwahlur | 42236 | 34.2 min | import suspect (no chapters); clear winner | no chapters | Right: section 1. Importer: no chapter found ("1 Paths of Intrigue") |
| 26 | 7714 | Peasant Tales of Russia | 32755 | 12.2 min | clear winner | first chapter (1/4) | Right: first story of the collection |
| 27 | 8280 | Chessmen of Mars (version 2) | 1153 | 6.1 min | clear winner | first chapter (1/24) | Right: prelude |
| 28 | 8299 | Aunt Jane's Nieces On The Ranch | 35859 | 16.5 min | clear winner | first chapter (1/22) | Right: chapter I |
| 29 | 8487 | History and Records of the Elephant Club | 32274 | 27.9 min | import suspect (long sentence); clear winner | front matter | Right: title page and first chapter. The long sentence is genuine; the chapters are not found |
| 30 | 8514 | First Christmas Tree | 16134 | 16.5 min | clear winner | front matter, depth 2% | Right: part I. The two-line part heading is lost |
| 31 | 8601 | Doctor, his Wife, and the Clock | 32439 | 24.7 min | clear winner | elsewhere (2/6) | Right: chapter I. A publisher's series notice is made the first chapter |
| 32 | 8783 | Blind Brother | 45232 | 19.7 min | clear winner | first chapter (1/9) | Right: chapter I |
| 33 | 9068 | Landleaguers | 30606 | 18.7 min | clear winner | first chapter (1/6) | Right: editor's note, chapter I |
| 34 | 9164 | Benefactress | 30302 | 21.9 min | clear winner | first chapter (1/35) | Right: chapter I |
| 35 | 10009 | No Animal Food and Nutrition and Diet with Vegetable Recipes | 22829 | 3.9 min | clear winner | front matter | Right: title page, preface |
| 36 | 10465 | Airplane Boys in the Black Woods | 45494 | 24.0 min | clear winner | front matter | Right: chapter I |
| 37 | 10468 | Valley of Decision | 4327 | 0.7 min | clear winner | front matter | Right: a 45-second file with title, epigraph and dedication |
| 38 | 11075 | Deal in Wheat and other Stories of the New and Old West | 9905 | 25.0 min | clear winner | first chapter (1/10) | Right: first story, part I |
| 39 | 11389 | Preferred Risk | 51814 | 30.9 min | clear winner | front matter | Right: chapter I (unheaded in the text) |
| 40 | 11392 | Tale of Buster Bumblebee (version 2) | 18662 | 4.8 min | clear winner | first chapter (1/23), depth 2% | Right: chapter I |
| 41 | 11631 | Celebrated Crimes, Vol. 4: Part 2: Urbain Grandier (version 2) | 2760 | 26.3 min | import suspect (long sentence); clear winner | elsewhere (9/22), depth 45% | Right: Urbain Grandier, part 9 of 22 of the complete Celebrated Crimes. Long sentence genuine |
| 42 | 12924 | Box with the Broken Seals | 9923 | 17.6 min | clear winner | front matter | Right: chapter I |
| 43 | 14938 | Americans All, Immigrants All | 61635 | 7.4 min | clear winner | front matter | Right: the programme summaries, spread across the pamphlet between reading lists |
| 44 | 15084 | Beau Brocade | 39786 | 23.7 min | clear winner | elsewhere (4/4) | Right: Part I, chapter I. Three contents entries made chapters |
| 45 | 15550 | Ticonderoga; A Story of Early Frontier Life in the Mohawk Valley | 50853 | 17.7 min | clear winner | first chapter (1/37) | Right: chapter I |
| 46 | 15609 | Astoria; Or, Anecdotes of an Enterprise Beyond the Rocky Mountains | 1371 | 7.2 min | clear winner | front matter | Right: author's introduction |
| 47 | 15825 | Peter Patter Book of Nursery Rhymes (Version 2) | 22014 | 4.7 min | clear winner | first chapter (1/74), depth 9% | Right: first rhymes (poetry) |
| 48 | 16068 | Marie Antoinette Romances, Vol 5: The Countess of Charny | 42757 | 28.7 min | clear winner | elsewhere (2/36) | Right: chapter I. The book title is made a chapter |
| 49 | 16972 | Sand Doom | 22467 | 27.3 min | import suspect (no chapters); clear winner | no chapters | Right: opening. No chapters is correct (scene breaks only) |
| 50 | 17777 | Piazza Tales | 15859 | 41.4 min | import suspect (long sentence); clear winner | front matter | Right: first story. The long sentence is genuine |
| 51 | 17841 | Eleven Years in the Rocky Mountains and Life on the Frontier | 39465 | 7.1 min | clear winner | front matter | Right: Part I, introduction |
| 52 | 17984 | Prairie Wife | 18875 | 18.7 min | clear winner | first chapter (1/1) | Right: first diary entry |
| 53 | 18009 | Chemical Constituents of the Active Principle of the Ava Root | 67736 | 8.2 min | clear winner | front matter, depth 3% | Right: title page and thesis |
| 54 | 18984 | Key to the Science of Theology (Version 2) | 35470 | 7.9 min | clear winner | elsewhere (5/23) | Right: frontispiece poem, preface. Four contents entries made chapters |
| 55 | 19432 | What Dreams May Come | 12833 | 18.7 min | clear winner | front matter | Right: title and dedication |
| 56 | 19446 | Memoirs of Napoleon Bonaparte, Volume 05 | 3555 |  | import failed |  | The importer does not know this 2001 header's end marker |
| 57 | 20261 | Ye of Little Faith | 32663 | 27.4 min | import suspect (no chapters); clear winner | no chapters | Right: opening. No chapters is correct (scene breaks only) |
| 58 | 21198 | Weird Tales Double Feature: The Haunter in the Dark and The Thing on the Door-Step | 73233 | 55.8 min | clear winner | no chapters | Right: first story. The text holds only the first of the two stories |
| 59 | 21473 | Condemned as a Nihilist: A Story of Escape from Siberia | 26090 | 1.8 min | clear winner | front matter | Right: preface |
| 60 | 22985 | In and Out | 33392 |  | audio failed |  | Not published yet: the catalog lists no audio address |

### The failures and the odd ones

- **2718, *Brazilian Tales* (Gutenberg 21040): import failed.** The mirror has no `21040-0.txt`; `21040.txt` declares "Character set encoding: ASCII" but has two bytes `0xE9` (a Latin-1 "é" in "José Medeiros e Albuquerque", at bytes 88 and 146,991). The importer refuses the whole book because the file is not valid UTF-8 (importer fault I7).
- **19446, *Memoirs of Napoleon Bonaparte, Volume 05* (Gutenberg 3555): import failed**, "no Project Gutenberg start marker found". The file of 2001 has the old "small print" header, which ends at line 362 with `*END THE SMALL PRINT! FOR PUBLIC DOMAIN ETEXTS*Ver.12.12.00*END*`; the importer only knows the form `END*THE SMALL PRINT` (I7).
- **22985, *In and Out*: audio failed.** Not a fault of the matching tools: the recording is not published. In the catalog copy it has `totaltimesecs` 0, no Archive item, and every section's `listen_url` is null. The fetch tool first failed on it with a `TypeError`; it now says so (fixed here, see "Other tools").
- **3877, *The Old Curiosity Shop*, version 2 (Gutenberg 700): not located, correctly.** The first file (4.6 minutes) is Dickens's preface ("In April 1840, I issued the first number of a new weekly publication"), which Gutenberg 700 does not contain. The matcher found no chain scoring more than 7 and placed nothing: a preface read that the text lacks.
- **1789, *The Mirror of the Sea* (Gutenberg 1058): clear winner, partly matched.** The reader first reads Conrad's Author's Note of 1919 (7.5 minutes); Gutenberg 1058 is the third edition of 1907 and does not have it. The matcher left that stretch without text and placed the contents (read aloud) and chapters I to III. Another preface read that the text lacks; the tools handled it correctly.
- **21198, *Weird Tales Double Feature* (Gutenberg 73233).** The link is a text of *The Haunter of the Dark* alone (9,429 words); *The Thing on the Doorstep*, the recording's second file, is not in it. The first file is placed right; the second would have no text. Trying only the first file cannot see this.
- **11631, *Celebrated Crimes*, Vol. 4, Part 2 (Gutenberg 2760).** A text that is a collection: 2760 is the whole of *Celebrated Crimes* (626,647 words). The first file is placed right, in part 9 of 22.
- **5001, *Lysistrata* (Gutenberg 7700).** A dramatised reading of a play by one reader, in the group because the survey's group does not leave out drama. Placed right but with an exact-match rate of only 0.72: the speakers' names are sentences of their own in the text that are not read, and the recognition of the voices is poor.
- **14938, *Americans All, Immigrants All*.** The reader reads the 26 programme summaries and skips the reading list after each; the list continues on a later page of the pamphlet. The matcher found 12 short regions spread from sentence 15 to 784, all in the right places, and left the rest of the file unpaired (partly matched).
- **The eight `import_suspect`.** `no_chapters` is a real fault for 355 (Gutenberg 54), 4073 (15962) and 7646 (42236), and a false alarm for 16972 (22467) and 20261 (32663), stories that have only scene breaks. `long_sentence` is a false alarm all three times: 8487 (32274, an 879-word comic run-on of the author's), 11631 (2760, a 734-word court judgment quoted whole) and 17777 (15859, a 1,725-word paragraph of the deposition in "Benito Cereno", clauses joined by semicolons). 8487 is nevertheless a wrong import, for other reasons (I1, I2, I3).

## Faults found in the tools

Nothing below was fixed here except where stated; each is meant to be precise enough to fix. Block, sentence and line numbers are those of the editions made by importer 0.2.0 and of the source files as fetched on 2026-11-30.

### Importer (0.2.0)

- **I1. Chapter headings not found.**
  - Titles standing alone between blank lines: Gutenberg 54, "Tip Manufactures a Pumpkinhead" and the other 23 titles listed under "LIST OF CHAPTERS" (four blank lines before, two after) become paragraphs; the edition has no chapter. Expected: 24 chapters.
  - Mixed-case titles ending in a full stop: Gutenberg 15962, "Capital and Interest." (source line 86) and the other essays: no chapter. Gutenberg 16722, "A Question of Politeness" (block 26) and the other essays: the only chapter is the repeated book title "AMERICANS AND OTHERS" (block 25).
  - A number and a title on one line: Gutenberg 42236, "1 Paths of Intrigue" (block 3): no chapter.
  - Headings found but not made chapters: Gutenberg 32274, "HOW THEY MET." (block 47) and the headings after it; Gutenberg 7700, the play's title "LYSISTRATA" after the foreword, so the whole play lies inside the chapter "FOREWORD" (depth 18% for its first line); Gutenberg 15859, "SKETCH FIRST." (block 866) and "SKETCH SECOND." of *The Encantadas* are headings inside "THE ENCANTADAS", while "SKETCH THIRD." to "SKETCH TENTH." are level-1 chapters beside the stories (expected: all ten at level 2 inside "THE ENCANTADAS"); Gutenberg 32439, "I." (block 23), right after the story's title, is a paragraph while "II." and "III." are chapters.
  - A heading of two lines: Gutenberg 16134, "I" / "THE CALL OF THE WOODSMAN" (source lines 98 and 99) becomes a paragraph (sentence 22), and the section numeral "I" after it (line 102) is the chapter. Expected: a level-1 part containing a level-2 section I.
- **I2. Front and back matter made chapters**, so the first chapter is not the book's first:
  - The book's title: Gutenberg 311, "BUNNER SISTERS" (block 1), holding the byline and a magazine citation; Gutenberg 42757, "THE COUNTESS OF CHARNY.".
  - Publisher's matter: Gutenberg 32439, the series notice "THE AUTONYM LIBRARY." (block 1, before the title page) and the advertisements at the end ("THE INCOGNITO LIBRARY.", "WORKS BY ANNA KATHARINE GREEN"); Gutenberg 32274, whose only two chapters are the advertisements "DOESTICKS' BOOKS." and "A BOOK THAT WILL MAKE ITS MARK!".
  - Entries of the contents: Gutenberg 39786, "PART II.—THE HEATH.", "PART III.—BRASSINGTON." and "PART IV.—H.R.H. THE DUKE OF CUMBERLAND." are the first three chapters, before the title; Gutenberg 35470, "CHAPTER IV.", "CHAPTER IX.", "CHAPTER XV." and "CHAPTER XVI." come before "PREFACE.".
- **I3. Contents not marked `other`**: Gutenberg 32274, blocks 34 to 45 (each chapter title as a heading and its synopsis with a page number as a paragraph); Gutenberg 15962, blocks 7 and 8 (wrapped entries of the contents as paragraphs).
- **I4. A transcriber's note takes in what follows it**: Gutenberg 30796, the opening "Transcriber's Note:" (block 0) puts the title, an editorial blurb ("The trouble with great ideas is that someone is sure to ..."), the byline and the illustration credit (blocks 2 to 5) into `other`, though the title and the blurb are read aloud.
- **I5. Lines made headings that are not**: Gutenberg 54, the signature "L. FRANK BAUM." (block 6); Gutenberg 4327, the five lines of the dedication (blocks 6 to 10). Minor.
- **I6. Markup and decoration left in the text**: Gutenberg 61635, bold `=...=` ("=4." becomes a sentence of its own, sentence 45, and the `=` signs stay in the text); Gutenberg 2760, chapter titles keep `*...*` ("*URBAIN GRANDIER—1634*"); Gutenberg 22467, a boxed blurb drawn with `+---+` and `|` (source lines 43 to 47) is a paragraph with the frame in it (block 5).
- **I7. Imports that fail**: Gutenberg 3555, the end marker `*END THE SMALL PRINT! FOR PUBLIC DOMAIN ETEXTS*Ver.12.12.00*END*` (line 362) is not recognised (`Gutenberg.kt`, `isOldStart`, looks for `END*THE SMALL PRINT`); expected, the book starts after line 362. Gutenberg 21040, two Latin-1 bytes in a file declared ASCII make the whole import fail; expected, a decided rule for such files (for example, decode a file that is not valid UTF-8 as ISO-8859-1 when its header declares ASCII or ISO-8859-1, which is deterministic and would be a new importer version), or a fetch that prefers a file that is UTF-8.

### Matcher (0.1.0)

- **M1. Lines placed before a region without being heard.** `_place_sentences` places a sentence whose first word lies up to `extrapolate_max_words` (3) words before the region's first paired word. When the lines there are one or two words long, it places several of them, at the time of the announcement and with a confidence of 0.18 to 0.36, although nobody reads them: contents lines, captions, a dedication, a title or a date. Examples: Gutenberg 209, sentences 25 to 27 ("XXII", "XXIII", "XXIV", `other` block 3, the contents) at 21.8 to 22.4 s; 7896, sentence 3 ("mysterious telescope.]", the second line of the frontispiece's caption) at 18.4 s; 15962, sentence 14 ("The Law 173", the contents) at 28.7 s; 39940, sentence 11 ("To Helen Ray") at 35.0 s; 9806, sentence 24 (the book title, before "CHAPTER I") at 5.1 s; 15859, sentence 13 ("The Bell-Tower", the last line of the contents) at 17.6 s; 39465, sentence 14 ("1877.", from the title page) at 21.8 s; 32663, sentence 10 ("universe....]", the end of a bracketed blurb) at 22.3 s. Each would put a highlight on text that is not being read, and it moves the region's first sentence and so the place reported. Expected: extrapolate only within the sentence that holds the first paired word, or never into an `other` block or across a block boundary.
- No other fault was found: no crash, no wrong clear winner, and the one file whose text is missing was refused.

### Other tools

- **fetch, fixed here.** `parse_librivox` failed with a `TypeError` on a recording whose sections have no `listen_url` yet (22985); it now raises a `FetchError` that says the recording is not published. `fetch recording --first-file` is new: it takes only the first audio file and records in `recording.json` what was left out (`partial`, `not_fetched`).
- **prepare.** `run_importer` keeps only Gradle's last five lines when the importer fails, which lose the importer's own message (for 21040, "the source is not valid UTF-8"); the survey runs the importer itself to keep it. `recording_state` counts a recording fetched with `--first-file` as current, and `match.run` would match its one file as the whole recording: neither reads `partial`. Expected: refuse, or say so, when `recording.json` has `partial: true`.
- **The automatic signs of this survey** are a weak screen. Of the eight imports they flagged, three are real faults; the five others are false alarms (three genuinely long sentences, two stories with only scene breaks). They missed at least eleven wrong imports (311, 16722, 7700, 16134, 32439, 39786, 42757, 35470, 30796, 61635, and 32274 beyond its sign), because none of them looks at whether the first chapter is the book's first. A better sign would be a chapter that starts before the book's title or holds only front or back matter.
- **The survey itself.** With several workers, the steps that run outside the lock also pointed the shared request log at their own record, so some downloads were logged in another recording's record, and one was lost; fixed in `b595177` with a test. The per-recording request lists of this run are therefore not reliable; the totals below are counted from the files on disk.

## Time and requests

- **Wall clock**: 60 minutes, 19:56 to 20:56 UTC, including the stop and restart. Summed over the steps: recognition 6,484 s (18.5 hours of first files, at 348 s per audio hour with up to three files at once, 16.7 processor hours), audio fetching 640 s, text fetching 117 s, imports 108 s (about 2 s each through a running Gradle daemon), locating 16 s. The first files run from 0.7 to 55.8 minutes, median 18.7.
- **Requests, 259 in all, one at a time**, counted from the files on disk:
  - `mirrors.xmission.com`: 86, for 60 texts (26 answered 404 for `<n>-0.txt` before `<n>.txt`). No other mirror was needed, and nothing was asked of gutenberg.org.
  - `librivox.org`: 59, one catalog record for each of the 57 recordings fetched and two for 22985.
  - `archive.org`: 57 metadata requests.
  - `www.archive.org`: 57 audio downloads, 534 MB, each redirected by the Archive to a storage server (the redirect is followed inside the same request and not counted).
- **Nothing outside the 60 was fetched.** Every folder under `data/survey/2026-11-30/texts/` and `recordings/` belongs to a recording of the draw, and every recorded request names a Gutenberg number, a LibriVox id or an Archive item of the draw.

## What the survey shows and what it does not

It shows that on 60 recordings nobody chose, from English one-reader recordings with a Gutenberg link, the chain from catalog to a located first file runs without a crash: every text was on a mirror, 58 imported, and the first file of 56 of the 57 recognised recordings was located with a clear winner, every one of them in the right place as far as reading the recognised words against the text can tell. It also shows where the tools are weak: the importer's chapters are wrong for about one text in five (13 of the 58, I1 and I2), in ways the automatic signs mostly miss, and the matcher places a few unread lines before some regions (M1, eight of the 56).

It does not show how much of the catalog can have read-along. A clear winner can be wrong, and the right place for a first file says nothing about the files after it: the second file of 21198 has no text at all, and texts with a preface the edition lacks (1789, 3877) or a whole collection behind one link (11631) would need the right edition chosen. Only the first file was tried; no timing was checked against a listener, and nothing here measures how well sentences are timed, only whether the file was put in the right part of the text. The group includes drama and poetry (5001, 6964, 15825), which the Phase 0 test leaves out. And 60 is a small sample: 56 clear winners of 57 is consistent with a true share anywhere from about 91% to over 99% (95% Wilson interval) for the first files of this group.

## Redoing it

```sh
cd tools
export JAVA_HOME=$HOME/.local/share/distillpod-tools/jdk-17.0.21+9
export LIBRETTO_DATA=/path/to/the/shared/data            # the folder holding testset/, models/, build/
python -m libretto_tools.survey run --date 2026-11-30 --workers 3   # resumes; only the drawn 60
python -m libretto_tools.survey report --date 2026-11-30 --markdown # counts, summary.json and the table
python -m libretto_tools.survey show 431 --date 2026-11-30          # what was heard at the place found
```

A rerun with the same tools makes no request: every text, audio file and recognition is reused from `data/survey/2026-11-30/`.
