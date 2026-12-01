# Checking a prepared edition: checklist version 1

This is the fixed procedure by which a person accepts or rejects one timing file of one recording before it can become a prepared edition marked "Read-along ready" (proposal, section 7, "Checking a prepared edition", and section 11, "Order of work"). In the Phase 0 test it is done on every test work before any label is made. Its human time is part of the rule: at most 3 minutes per accepted hour of audio.

The check page does the bookkeeping: it chooses the items by the rules below, plays each one, takes the answers, counts the time and writes the review record (formats.md section 7). The rules are implemented in `tools/libretto_tools/check.py`; `python -m libretto_tools.check <librivox_id> --timing <config>` prints the items of a timing file without starting a check.

## How to do it

1. Start the server: `cd tools && .venv/bin/python -m libretto_tools.web` (with the audio decoder built, `tools/scripts/build_whisper.sh`; without it the page warns that positions after a jump are not exact, and the check must not be done).
2. Open `http://localhost:8765/check/`, pick the recording and the timing file, and press Enter to start.
3. The page shows one item at a time. An item that has audio plays its excerpt once, at once, with the book's text beside it, lit as a phone would light it: the sentence whose time holds the play position is lit, and nothing is lit between sentences or in audio with no text. Watch the text while you listen. Then press one key.
4. Keys: `1`, `2`, `3`, `0` answer (each item lists what they mean); `Space` plays the excerpt again, or stops it; `Backspace` goes back one item to change an answer (every answer stays on record; the last one counts); `P` pauses the clock.
5. When the verdict is reached the page says so and gives the command that builds the pack: `python -m libretto_tools.pack build <librivox_id> --timing <config> --review`.

Nothing is repaired by hand. The only changes the check can make to what the tools produced are the two repairs listed below, and the page makes them, not the person.

## The steps

The items come in this order: the report first, then each audio file in listening order, and inside a file in order of time. So a person goes through each file from its start to its end. All times are on the tools' decoder's time line; "the first sentence" of a file is the placed sentence that starts earliest, "the last" the one that ends latest.

### Step 1. The automatic report (every recording)

Nothing to listen to. The page shows what the tools say: whether the matcher accepted the recording and why not, its warnings, and for each audio file its state, how many sentences are placed, how many have a confidence below 0.5, how many were not aligned, how many were removed, the longest stretch with nothing placed, and the number of proposed skips. It also builds the pack for inspection and runs the validator on it.

- Answer: `1` "I have read the report".
- **Rejects** when the report refuses: the matcher did not accept the recording; an audio file is anything but `matched` or `no_book_text`; the audio files are not in text order; or the pack build or the validator refuses (another edition, other audio bytes, a time outside a file, overlapping sentences, and the rest of formats.md section 5). Then the check ends there; the time spent still counts.

### Step 2. Every proposed skip

A proposed skip is audio the tools identified as a LibriVox notice, which a phone would jump over. Each one is listened to at the edge or edges where it meets the rest of the audio, because that is where a skip can cut into the book:

- a skip of at most 6 s: the whole of it, from 1 s before to 1 s after;
- a longer skip: from 1 s before its start to 4 s into it, if it does not start the file; and from 4 s before its end to 1 s after it, if it does not end the file.

The page says when the play position is inside the skip.

- `1` confirm: no book text, and no part of a word of it, is heard inside the skip.
- `2` refuse: book text, or part of a word of it, is heard inside the skip.
- `0` cannot tell.

`2` and `0` leave the skip out of the pack, so the audio is played. **This is repair 1, and it is not a rejection.**

### Step 3. The start and the end of every audio file with book text

- **Start**: from where the audio before the first sentence begins (the end of a proposed skip before it, or the start of the file), but at most 10 s and at least 3 s before the first sentence, to 5 s after its start.
- **End**: from 2 s before the last sentence starts (but no more than 6 s before it ends) to where the audio after it ends (the start of a proposed skip after it, or the end of the file), but at least 3 s and at most 8 s after its end.

The question, here and in step 5: is the highlight right throughout the excerpt?

- `1` right: every sentence lights within about a second of its first word being heard; nothing stays lit while no book text is read; and no book text is read while nothing is lit (the pauses between sentences aside).
- `2` off at one point: at one point it is not right, and it is right again before the excerpt ends.
- `3` wrong: it is not right at more than one point, or it is still not right when the excerpt ends.
- `0` cannot tell: noise, music or speech too unclear to say.

`3` **rejects**. `2` and `0` are faults (below).

An audio file in which the tools found no book text (`no_book_text`) is listened to instead for its first 8 s and the 8 s around its middle: `1` no book text heard; `3` book text heard (**rejects**); `0` cannot tell (a fault).

### Step 4. Every sentence that is not placed

Inside a file, a sentence can be missing from the timing: removed by the aligner (method C's `forced.dropped_sentences`: placed by the first pass, judged not read by the aligner) or never placed, between the file's first and last placed sentence. A run of such sentences one after the other is one item. A wrongly removed sentence means nothing is lit while it is read, so each run is listened to.

The excerpt runs from up to 6 s before the gap the run left (no earlier than the start of the placed sentence before it) to 4 s after the gap, where the gap is the time between the end of the placed sentence before the run and the start of the placed sentence after it (at the file's start or end, the audio before or after, as in step 3). It is played whole when it is at most 45 s long, and otherwise as its two ends. The sentences of the run are outlined in the text.

- `1` not read: the outlined text is not read in the excerpt.
- `2` read while nothing is lit, and nothing else is said there: the outlined text is read in the gap, and the gap holds nothing else that lasts more than about a second (no remark, no other text).
- `3` read otherwise: it is read, but not as in `2` (while another sentence is lit, or with other speech in the gap).
- `0` cannot tell.

`1` changes nothing. `3` and `0` are faults. `2` triggers **repair 2, restoring the run into its gap**, when the rule allows it, and is a fault when it does not. The rule: the run lies between two placed sentences of the same file, the excerpt was played whole, and the gap is at least 300 ms for each sentence of the run and at most 2 s plus 0.5 s for each of its words. The gap is then shared among the run's sentences in proportion to their words, in text order, and those times go into the pack. The times are worked out when the check begins and kept in the record (`restore`), so that the repair is mechanical.

Why restore rather than reject: a wrongly removed sentence is a short, local fault; the times either side of it come from the aligner and are sound, so the gap is where the sentence is read, and the person's answer `2` says just that. Rejecting the whole recording for it would throw away good work; leaving it unlit would leave a known fault in a checked edition. The limits keep the repair from lighting a sentence over a long stretch of something else: a gap much longer than its words take to read means the gap holds more than the sentence.

### Step 5. Spot checks inside the files

Short excerpts at the places the timing file's own signals mark as least sure, plus a seeded draw. Each spot check plays from 3 s before a sentence's start to 5 s after it (for a stretch with nothing placed, see below), with the same question and answers as step 3.

**How many.** `ceil(4 × hours)`, where hours is the summed length of the audio files that have a placed sentence. The number is per hour of audio, not per file, so that the cost follows the cost limit.

**Which.** The candidates come in five lists, all worked out from the timing file alone:

1. *not aligned*: every placed sentence whose `aligned` is false, lowest confidence first;
2. *low-confidence stretch*: every placed sentence whose stretch (it and its neighbours in time in the same file) has a mean confidence below 0.5, lowest mean first;
3. *stretch with nothing placed*: every stretch of at least 3 s between two placed sentences of a file, longest first, leaving out those that hold a proposed skip or that step 4 already plays; the excerpt is the stretch with 3 s either side, or, when the stretch is longer than 10 s, its two ends with 3 s either side;
4. *unusual length*: every placed sentence of at least three words whose milliseconds per word are more than 1.6 times above or below the median of the recording, farthest first;
5. *seeded draw*: every placed sentence, in the order of the SHA-256 hex digest of `libretto-check/1/<SHA-256 of the timing file>/<file name>/<sentence id>`.

Ties are broken by that same digest. The seed is the timing file's own checksum, so nobody chooses it and anyone can redo the choice.

**Picking.** The lists are taken in turn, 1 to 5 and round again: each turn takes the first candidate of the list whose excerpt does not come within 30 s of an excerpt already chosen in the same file (the items of steps 2 to 4 count as chosen). A list with nothing left is passed over. It stops at the number wanted. So the least sure places are looked at first, wherever they are, and the seeded draw keeps some of the checks where the signals see nothing.

## The verdict

The page works it out from the answers in force; the person gives no verdict of their own.

- **Rejected** as soon as: the report refuses (once it has been read); or any item is answered `3` wrong (a stretch is wrong for longer than one sentence change, which is what the 10-second limit of the rule is about); or the faults are more than a quarter of the items of steps 3, 4 and 5 (rounded down).
- **Accepted** when every item is answered and none of that happened.

A fault is an answer `2` (off at one point) or `0` (cannot tell) in steps 3 and 5, an answer `3` or `0` in step 4, `2` in step 4 where the gap rule allows no repair, and `0` for a file with no book text. A quarter is allowed because the spot checks go to the least sure places on purpose, where a single sentence change a second off is expected now and then even in an edition that is right 95% of the time; a quarter of the least sure places being off means the unsure places are commonly wrong. These numbers (a quarter, the 1.6, the 0.5, 4 an hour) are version 1, set on the tuning works before the test, and are not changed during the test.

A rejected recording is not repaired. The only repairs are: (1) a refused skip is left out, and (2) a removed sentence heard in its gap is restored by the rule of step 4. Neither is a rejection.

## The time

The human time is counted from what the page records, by this rule:

- it counts from the page's opening to its last event, over every opening (session) of the page for this check;
- it does not count while the page is hidden (another tab, the window minimised or the page closed), nor while the person has paused with `P`;
- while an excerpt plays, it all counts;
- otherwise it counts for at most 20 s after the last sign of the person: a key, a click, the window taking focus, an item shown, or playing starting or ending. Silence beyond that is idle and is not counted.

The total is on screen all the time, and the record keeps every event, so the figure can be redone. Time spent on a recording that ends up rejected counts in the checking cost like any other (proposal, section 7).

## What it costs

On *The Crocodile* with method C (`base-whole-tokens-C`), checklist 1 asks:

| Recording | Audio with text | Files | Items | Audio played | Items per file | Played per file | Cost limit |
|---|---|---|---|---|---|---|---|
| 11117 | 2.00 h | 4 | 26 (8 spot checks) | 221 s | 6.5 | 55 s | 6.0 min |
| 16158 | 1.62 h | 4 | 25 (7 spot checks) | 215 s | 6.0 | 54 s | 4.9 min |

The audio played is about 1.8 minutes per hour of audio on 11117 and 2.2 on 16158, against a limit of 3 minutes. What is left (about 70 s an hour) has to cover reading the report and pressing a key for each item; at 1 to 2 s an answer that fits on these recordings, whose files are long (20 to 38 minutes).

A first trial drove the check page in a headless browser on both recordings, listening to every excerpt once to its end and answering one second later, with no replays: the page counted 4.39 minutes on 11117 (limit 6.0) and 4.27 on 16158 (limit 4.9), about 65 s a file, of which about 1 s an item went on loading a new file. That was a program, not a person: it does not hesitate, replay or read the text, so a person's time will be longer, and only a person's time counts.

It does not fit a median book. A book of 4.8 hours in 19 files gets about 14 minutes, 45 s a file. Steps 2 to 4 cost about 30 to 40 s of audio per file whatever the file's length (a notice at each end, a start and an end, and on these recordings about one run of removed sentences per file), and step 5 adds about 8 s a file at 4 an hour. With answers, that is about 50 to 60 s a file, over the limit by a quarter or more. As the proposal foresaw, either the checklist leans more on the automatic report for books of many short files (for example by not listening to a notice whose recognised text is the standard LibriVox wording, or by checking the end of a file and the start of the next as one), or fewer books are prepared. The pilot shows which; version 1 is not changed for it during the test.

## Version 2

A candidate version 2, for books of many short files, is in [checklist-2.md](checklist-2.md). The text above is version 1, unchanged; it stays the default until the owner chooses one of the two for the test.
