# Checking a prepared edition: checklist version 2 (a candidate)

This is a candidate, not a decision. [Checklist version 1](checklist.md) stays the default and keeps working unchanged: the same items and the same review record. The owner chooses one of the two after his pilot and before the test set is opened; `testrun fix --checklist 1|2` then fixes it for the whole test (the run records the version and the checksum of its document, the check page checks the run's works with it and refuses the other, and `seal` refuses a review record of the other).

Version 2 asks the same questions about the same places as version 1, with less listening and fewer answers. It is meant for books of many short audio files, where version 1 does not fit the cost limit of 3 minutes per accepted hour of audio (proposal, section 11: "The cost limit is tight on purpose").

The rules are implemented in `tools/libretto_tools/check.py` (`make_plan(..., checklist="2")`). `python -m libretto_tools.check <librivox_id> --timing <config> --checklist 2` prints the items. The check page takes `?checklist=2` (its list offers "with checklist 2" for a timing that has no record yet).

## Why

On the four tuning recordings a program standing in for the person (it plays each excerpt once to its end and answers one second later; `testrun_standin`) was counted at 3.73 minutes on 11117 (limit 6.0), 3.88 on 16158 (limit 4.9), 8.22 on *Alice* 4139, 12 files (limit 8.4) and 17.09 on *Frankenstein* 5668, 25 files (limit 22.3). A person is slower, so with version 1 the test would most likely stop on cost whatever the accuracy. On the play 243 version 1 plays 956 s of audio for 3.03 hours, 5.3 minutes an hour of listening alone. Version 1's own account ("What it costs") says where the cost goes: steps 2 to 4 cost 30 to 40 s of audio per file whatever its length.

**The target of version 2**: a person who needs 1.5 times the stand-in's time still fits the limit on each of the four tuning recordings. It is met (below: 3.79, 3.80, 8.04 and 18.76 minutes against 6.0, 4.9, 8.4 and 22.3), with little room on *Alice*. It does not reach half of version 1's listening per file: it plays 62 to 72% of it, and the reasons for stopping there are given with each cut.

## The steps

As in version 1, the items come in this order: the report first, then each audio file in listening order, and inside a file in order of time; all times are on the tools' decoder's time line; "the first sentence" of a file is the placed sentence that starts earliest, "the last" the one that ends latest. How to do it, the keys, the clock and the rule for counting the time are those of version 1.

**The text runs on** into a file when its first sentence is the sentence after the last sentence of the file with book text before it (identifier plus one), and out of a file when the next file with book text begins with the sentence after its last. Nothing of the text is then missing at that change of file. The four tuning recordings run on at all 41 of their changes of file; the play 243 at none of its 4 (a stage direction or a scene heading between them is placed nowhere), 1484 at 9 of 15.

### Step 1. The automatic report (every recording)

As in version 1, and it also lists the runs of removed sentences that version 2 does not listen to (step 3), with the sentences' text and the evidence. Answer `1` "I have read the report". It rejects as in version 1.

### Step 2. The start and the end of every audio file with book text, with the skips next to them

- **Start**: from 2 s before the first sentence starts when the text runs on into the file; otherwise from where the audio before it begins (the end of a proposed skip before it, or the start of the file), but at most 10 s and at least 2 s before it. To 3 s after its start.
- **End**: from 2 s before the last sentence starts, but no more than 6 s before it ends (as in version 1), to 3 s after its end when the text runs on out of the file; otherwise to where the audio after it ends (the start of a proposed skip after it, or the end of the file), but at least 3 s and at most 8 s after its end.

**Proposed skips.** Each proposed skip is played at the edge or edges where it meets the rest of the audio: a skip of at most 6 s whole, from 1 s before to 1 s after; a longer one from 1 s before its start to 3 s into it, if it does not start the file, and from 3 s before its end to 1 s after it, if it does not end the file. When that excerpt overlaps the excerpt of the file's start, or comes within 3 s of it, the skip is heard with the start: one item, playing the two excerpts joined (parts within 3 s of each other are played through). Otherwise, the same with the end. A skip near neither is an item of its own, answered as in version 1's step 2 (`1` confirm, `2` refuse, `0` cannot tell). A notice at the start of a file is thus heard in the same few seconds as the first sentence lighting: on *Alice*, from 3 s before the notice ends to 3 s after the first sentence starts.

The question, here and in step 4, is version 1's: is the highlight right throughout the excerpt? Answers `1` right, `2` off at one point, `3` wrong, `0` cannot tell, with version 1's meanings. An item that holds a skip has one more:

- `4` book text inside the skip: book text, or part of a word of it, is heard inside the proposed skip, and the highlight is otherwise right. Book text in the skip and the highlight off at another point is two points: `3`.

`1`, `2` and `3` confirm the item's skips; `4` and `0` leave them out of the pack (**repair 1**, as in version 1). `3` **rejects**. `2`, `0` and `4` are faults: `4` because the book text in the skip is played with nothing lit, which is the highlight off at one point.

An audio file with no book text (`no_book_text`) is listened to as in version 1: its first 8 s and the 8 s around its middle.

### Step 3. Every sentence that is not placed

A run is found as in version 1: sentences one after the other, missing from the timing between the file's first and last placed sentence, either removed by the aligner (`forced.dropped_sentences`) or never placed.

**Not listened to.** A run is not listened to, and stays unlit as an answer `1` would leave it, when the aligner's record (`forced.checked`, formats.md section 4) holds all of this:

1. every sentence of the run was removed by the aligner and has its `checked` entry of kind `dropped`;
2. for each, the aligner heard no letter (`heard` is the empty text) in the audio it left between the neighbours' words (`gap_ms`), and that audio is at most 2.5 s;
3. for each, the gain of leaving it out is at least twice what the drop rule needed (`gain` ≥ 2 × `needed`);
4. the placed sentences either side of the run, in the same file, are both aligned (`aligned` true) with a confidence of at least 0.5.

**The excerpt** runs from 3 s before the gap the run left (no earlier than the start of the placed sentence before it) to 3 s after it, where the gap is the time between the end of the placed sentence before the run and the start of the placed sentence after it (at the file's start or end, the audio before or after, as in version 1), widened to cover the audio the aligner left between the neighbours' words when its record gives it. It is played whole when it is at most 45 s long, and otherwise as its two ends (each from 3 s outside the gap to 3 s inside it).

**Runs close together.** Consecutive runs of one file, in time order, that the rule below cannot restore and whose excerpts overlap or come within 3 s of each other are one item, played as one excerpt, when that excerpt is at most 45 s long.

**Answers.** A run that the rule can restore has version 1's answers: `1` not read, `2` read while nothing is lit and nothing else is said there, `3` read otherwise, `0` cannot tell. A run that the rule cannot restore, and a group of runs, have `1` not read, `3` read, `0` cannot tell. `1` changes nothing; `3` and `0` are faults; `2` is **repair 2**, by version 1's rule: the run lies between two placed sentences of the same file, the excerpt was played whole, and the gap is at least 300 ms for each sentence of the run and at most 2 s plus 0.5 s for each of its words; the gap is shared among the run's sentences in proportion to their words. (Version 1 offers `2` where the rule allows no repair and counts it as a fault; version 2 does not offer it there, which changes nothing in what the answers decide.)

### Step 4. Spot checks inside the files

As in version 1: `ceil(4 × hours)` of them, from the same five lists in the same order (not aligned, low-confidence stretch, stretch with nothing placed, unusual length, seeded draw), picked in turn with no excerpt within 30 s of one already chosen in the same file (the items of steps 2 and 3 count as chosen). Each plays from 2 s before a sentence's start to 3 s after it; a stretch with nothing placed is played whole with 2 s either side when it is at most 10 s long, and otherwise as its two ends with 2 s either side. The seeded draw orders the sentences by the SHA-256 hex digest of `libretto-check/2/<SHA-256 of the timing file>/<file name>/<sentence id>`, so it is not version 1's draw.

## The verdict

Version 1's, from the answers in force: **rejected** as soon as the report refuses (once read), any item is answered `3` wrong, or the faults are more than a quarter of the places looked at (rounded down); **accepted** when every item is answered and none of that happened. The places looked at are the items of steps 2, 3 and 4 that ask about the highlight or about sentences not placed (version 1's kinds `file_start`, `file_end`, `removed`, `spot`, `no_text_file`); a start or an end heard with a skip is one place, a group of runs is one place. A fault is `2` or `0` in steps 2 and 4, `4` in step 2, `3` or `0` in step 3, and `0` for a file with no book text. The repairs are version 1's two.

## What each cut gives up, and the evidence

There are no labels, so nothing here can show how many faults version 2 would miss that version 1 would catch. What the data can show is below; "the truth" is the rehearsal's made-up truth (method C on the `large-v3-turbo` recognitions, `data/testrun-rehearsal/truth/`), which shares the acoustic model with the checked timings and is therefore not an independent judge.

1. **A skip is heard with the start or end next to it**: of the 4, 3, 10 and 28 skip items version 1 asks on the four tuning recordings, version 2 keeps 0, 0, 0 and 1 as items of their own. *Given up*: a separate answer about the skip. The edge of the skip that faces the book is still heard, now in the same excerpt as the first or last sentence, and book text in it is still an answer (`4`), now counted as a fault as well as refused, which is stricter than version 1. *Evidence*: of the 77 skip edges that face book text on the nine recordings, 5 lie exactly at the matcher's 1.5 s margin from a placed sentence, 19 under 3 s, 49 between 3 and 10 s and 9 over 10 s. The automatic evidence therefore cannot say that an edge is clear of the book (the margin is there by construction, and a quarter of the edges are within 3 s of a sentence), so no skip goes unheard. The recognised wording does not help either: the matcher proposes a skip only where it found the LibriVox wording, so every skip already has it. Version 1's items overlap little in time (6 s on 11117, 15 s on 16158, 21 s on *Alice*, 33 s on *Frankenstein*, 4% of the audio played): the saving is answers and the shorter excerpts, not overlap.
2. **A short lead and tail where the text runs on** (start from 2 s before the first sentence, end 3 s after the last). *Given up*: hearing up to 10 s before the first sentence and 8 s after the last, which is where version 1 looks for book text read but placed nowhere. When the text runs on, every sentence at that change of file is placed, in one file or the other, so there is none to find; where it does not run on, version 1's lengths are kept. *Kept*: the end excerpt still starts 6 s before the last sentence ends: with 3 s (an earlier draft) the synthetic faults below showed a loss (7 of 44 late last sentences found instead of 18).
3. **Shorter excerpts elsewhere**: skips 3 s inside instead of 4, the start to 3 s after the first sentence instead of 5, spot checks 2 s before and 3 s after instead of 3 and 5, removed runs 3 s either side instead of 6 and 4. *Given up*: context around the place asked about. A spot check of 5 s still holds the sentence's first words and what comes before them; whether it lights within a second of its first word is decided in the first 3 s.
4. **Removed runs not listened to** on the aligner's evidence (step 3). *Given up*: the check of the aligner's drop rule on those runs, including repair 2 there. *Evidence*: on the seven recordings with method C the rule leaves out 20 of 93 runs (11117: 1 of 2, 16158: 1 of 3, *Frankenstein*: 4 of 7, the play 243: 14 of 76, the others none). On the four tuning recordings the truth places none of those six runs, and the stand-in answered all six "not read" under version 1. Whisper's own recognition near each of the 20 gaps (1.5 s either side; a witness the rule does not use) has a word of the run that is not also a word of its neighbours once: 243's "SERVANT.", a speaker's name that the reader may say while the next line lights. The one run on the tuning recordings that the truth does place (*Frankenstein*'s "To Mrs. Saville, England.", answered "read otherwise" by the stand-in in both versions) is listened to, because its neighbour's confidence is 0.17. *The damage is bounded*: a run left out wrongly is at most 2.5 s of unlit audio between two well-aligned sentences, below the 10-second limit of the rule.
5. **Runs close together heard as one** (only where no repair is possible). *Given up*: counting each run as its own fault place. On the play 243 it makes 5 items of 11 runs; on the tuning recordings it joins none.
6. **Not cut**: the number of spot checks (4 an hour), their lists and their spacing, and a start and an end item for every file. Spot checks are the only look inside a file, which is what the main score samples; the file starts and ends are what the rule's sampled placements label, and one wrong placement stops the test.

**Synthetic faults at the file edges.** One fault at a time was put into the checked timing of every file of the four tuning recordings, with the timing as made as the truth, and the stand-in's rule (a sentence starting in the excerpt in one of the two and not within 1 s in the other is a point off; a truth sentence overlapping a skip by more than 0.3 s is book text in it) answered both versions' items. A fault is found when any item is answered other than right, confirm or not read. Faults a shift clamps to 1 s or less are left out.

| Fault put in | Cases | Found by version 1 | Found by version 2 |
|---|---|---|---|
| first sentence lit 2 s late | 20 | 20 | 20 |
| first sentence lit 2 s early | 22 | 22 | 22 |
| last sentence lit 2 s late | 44 | 18 | 18 |
| last sentence never lit | 45 | 45 | 45 |
| first sentence never lit | 45 | 20 | 20 |
| notice skip eats 1 s of the first sentence | 14 | 13 | 13 |
| closing skip eats the last 1 s of the last sentence | 23 | 23 | 23 |

This only says that the shorter excerpts still hold the moments these faults change; the stand-in compares start times, cannot hear a highlight that stays on too long, and is not a person. A first sentence never lit is missed by both where it is a heading said before the LibriVox notice (*Frankenstein*), outside every excerpt.

## What it costs

Items, audio played, and the stand-in's time (the audio played plus 1 s an answer and 3 s for the report, which is what `testrun_standin` is counted at), with the timings `tiny-phone-C` (method C) and, for 14431 and 1484, `tiny-phone-A`:

| Recording | Files | Audio with text | Limit | v1 items | v1 played | per file | v1 stand-in | v2 items | v2 played | per file | v2 stand-in | v2 × 1.5 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 11117 *Crocodile* | 4 | 2.00 h | 6.0 min | 23 | 198 s | 49 s | 3.73 min | 18 | 130 s | 33 s | 2.52 min | 3.79 min |
| 16158 *Crocodile* | 4 | 1.62 h | 4.9 min | 22 | 208 s | 52 s | 3.88 min | 18 | 131 s | 33 s | 2.53 min | 3.80 min |
| 4139 *Alice* | 12 | 2.79 h | 8.4 min | 48 | 442 s | 37 s | 8.22 min | 38 | 280 s | 23 s | 5.36 min | 8.04 min |
| 5668 *Frankenstein* | 25 | 7.44 h | 22.3 min | 116 | 906 s | 36 s | 17.09 min | 93 | 655 s | 26 s | 12.51 min | 18.76 min |
| 243 *Romeo and Juliet* | 5 | 3.03 h | 9.1 min | 107 | 956 s | 191 s | 17.76 min | 82 | 697 s | 139 s | 13.04 min | 19.56 min |
| 158 | 6 | 3.40 h | 10.2 min | 37 | 340 s | 57 s | 6.34 min | 34 | 238 s | 40 s | 4.58 min | 6.87 min |
| 11738 (not accepted) | 9 | 1.37 h | 4.1 min | 36 | 346 s | 38 s | 6.42 min | 27 | 255 s | 28 s | 4.74 min | 7.12 min |
| 14431 (method A) | 4 | 1.41 h | 4.2 min | 15 | 165 s | 41 s | 3.05 min | 15 | 121 s | 30 s | 2.31 min | 3.47 min |
| 1484 (method A) | 16 | 3.61 h | 10.8 min | 53 | 638 s | 40 s | 11.57 min | 53 | 453 s | 28 s | 8.49 min | 12.74 min |

Over the four tuning recordings together (13.8 hours) the stand-in needs 2.38 minutes an hour with version 1 and 1.66 with version 2. The play 243 fits neither version: 56 of its 82 items are removed runs, mostly speakers' names (below).

**The stand-in's check of version 2.** `testrun_standin check --checklist 2` did the check of the four tuning recordings through the check page's API, in a data directory of its own (`data/checklist2-trial/`, copies of the rehearsal's timing and recording files and links to its texts; nothing in `data/` itself was written), with the rehearsal's truth. Version 1 was done again there on the same bytes and gave the rehearsal's figures exactly.

| Recording | Version 1 (counted) | Version 2 (counted) | Limit | Verdict, both | Same answers that matter |
|---|---|---|---|---|---|
| 11117 | 3.73 min, 23 items | 2.52 min, 18 items | 6.0 min | accepted | the never-placed sentence 4318 restored by repair 2 in both |
| 16158 | 3.88 min, 22 items | 2.53 min, 18 items | 4.9 min | accepted | no fault in either |
| 4139 | 8.22 min, 48 items | 5.36 min, 38 items | 8.4 min | accepted | no fault in either |
| 5668 | 17.09 min, 116 items | 12.51 min, 93 items | 22.3 min | accepted | one fault in both ("To Mrs. Saville, England." read otherwise) |

Every skip was confirmed in both versions; the runs version 2 did not listen to are the six of cut 4.

**A slower person.** The stand-in never hesitates, replays or reads. A person who replays a fifth of the audio and takes 4 s an answer and a minute for the report (1.2 × audio + 4 s an item + 60 s) would need, on 11117, 16158, *Alice* and *Frankenstein*: 6.49, 6.62, 13.05 and 26.86 minutes with version 1; 4.81, 4.82, 9.14 and 20.29 with version 2. *Alice* (12 files of about 14 minutes) would still not fit. With that person, the cost is in the answers as much as in the audio, which the variants below show:

| Variant (stand-in / × 1.5 / slower person, minutes) | 11117 (6.0) | 16158 (4.9) | 4139 *Alice* (8.4) | 5668 (22.3) |
|---|---|---|---|---|
| Version 1 | 3.73 / 5.59 / 6.49 | 3.88 / 5.82 / 6.62 | 8.22 / 12.33 / 13.05 | 17.09 / 25.64 / 26.86 |
| Version 2 | 2.52 / 3.79 / 4.81 | 2.53 / 3.80 / 4.82 | 5.36 / 8.04 / 9.14 | 12.51 / 18.76 / 20.29 |
| Version 2, listening to every removed run | 2.67 / 4.01 / 5.03 | 2.69 / 4.03 / 5.05 | 5.36 / 8.04 / 9.14 | 12.89 / 19.34 / 20.93 |
| Version 2 with 3 spot checks an hour | 2.32 / 3.49 / 4.48 | 2.33 / 3.50 / 4.49 | 5.06 / 7.59 / 8.64 | 11.81 / 17.71 / 19.12 |
| Version 2 with each change of file as one item (an estimate; not built) | 2.47 / 3.71 / 4.61 | 2.48 / 3.72 / 4.62 | 5.17 / 7.76 / 8.41 | 12.11 / 18.16 / 18.69 |

"Each change of file as one item" would play the end of one file and the start of the next as one excerpt with one answer: the same audio, one answer fewer per change of file. It is not built: the page would have to play one excerpt across two files, and an answer would no longer say which file a fault is in (two faults, one in each file, would be two points in one excerpt, so a rejection where version 1 counts two faults).

## Choices for the owner

1. **Version 1 or version 2** for the test, after the pilot and before the test set is opened (`testrun fix --checklist`). The pilot's own checking time, on a tuning recording, is the measurement that decides; the stand-in's is not.
2. **Removed runs not listened to** (cut 4): keep it, or listen to every run (the variant above; on the four it costs the stand-in 0.7 minutes in all).
3. **Book text inside a skip as a fault** (step 2, answer `4`): version 2 counts it; version 1 does not.
4. **Spot checks**: 4 an hour, as in version 1, or 3 (about 0.1 minutes an hour less of the stand-in's time, and a quarter fewer looks inside the files).
5. **Each change of file as one item**: worth building only if the pilot shows that a person's time goes on answering more than on listening.
6. **The numbers** of version 2 (the 2 s and 3 s around a place, the 3 s for joining, the 2.5 s, the factor 2 and the 0.5 of the rule for removed runs) are set on the tuning recordings, like version 1's, and are not changed during the test.

## What would save more, outside the checklist

- **The play 243.** The aligner removes the speakers' names (46 of its 76 runs; "FRIAR LAWRENCE." alone 43 times) and stage directions (16), and the reader says many of the names in part ("Friar"; the aligner heard "FRIAR" in the gap). The matcher's end fill extends the previous sentence's time over the pause, so the gap left is 0 ms and repair 2 can never apply: each is an item in both versions, and each "read" answer a fault. Treating a speaker's name read in part as read (the aligner's `read_words`), or leaving speakers' names out of what is matched, would remove most of these items. That is a change to the aligner or the matcher, not made here.
- **The rehearsal document.** `docs/phase0-test-run.md` (decision 1) names `docs/checklist.md` among the fixed trees; the run now fixes `docs/checklist-2.md` too.
