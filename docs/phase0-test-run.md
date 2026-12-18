# Phase 0 test run: the procedure

> **Research archive.** This procedure was rehearsed on tuning material. Phase 0 ended before the planned test ran. See the [documentation index](README.md) for current guides.

The Phase 0 test (proposal, section 11) as one fixed procedure, run by `python -m libretto_tools.testrun`. Each step refuses to run before the one it depends on and says what is missing, so the test cannot go out of order: nothing is opened before the configuration is fixed, no label is made before the check of every work of its batch is finished and sealed, and the rule is applied only to sealed, labelled batches whose files still have the checksums of the seal. The files it writes are in [formats.md](formats.md), section 13.

This document has four parts: the commands in order, the decisions taken to make the procedure mechanical, the controls for the ten test works, and what a rehearsal on the tuning recordings showed. The owner confirmed the decisions and the controls on 1 December 2026, with the rule.

## Before the test set is opened

**Not run.** On 1 December 2026 the owner ended Phase 0 without running this test (proposal, section 11, "How it ended"). Nothing of the ten works was fetched, so the procedure can still be run later as written.

The owner confirms the following. Items 1, 2, 4 and 5 were confirmed on 1 December 2026 (the date to give `fix --confirmed`). Still open if the test is run: item 3, and the two labelling limits, which the pilot was to give and did not (the owner checked three tuning recordings but marked no sentences). The checklist is version 2 (`--checklist 2`), from the owner's timed checks.

1. The rule and its numbers (proposal, "The rule"), and the readings in "How the tools read the rule".
2. The list of ten works and the open choices of [phase0-test-set.md](phase0-test-set.md).
3. The two configurations that decide. Recommended, not yet fixed: prepared route `tiny-phone`, method C with first pass A (`timing/tiny-phone-C.json`); phone route `base-phone-tokens-noprev`, method B (`timing/base-phone-tokens-noprev-B.json`), which the tuning set favoured over `base-phone-tokens` after the rehearsal below was run. The others run for information are, by default, those of `tools/scripts/tuning.sh`: `tiny-phone-A`, `base-phone-tokens-A`, `base-phone-tokens-C`, `base-whole-tokens-A`, `-B`, `-C`, `medium-gpu-A`, `-C` (`medium-gpu` needs the GPU).
4. The controls proposed below.
5. The decisions listed below.

and the pilot (one tuning work labelled by the owner) has given the two labelling limits the proposal leaves to it: how long to search for one sentence, and how many sentences of the main list may be passed over.

Everything must be committed: `fix` refuses a tree with any uncommitted change, and records the commit and the Git trees of `tools/`, `importer/`, `third_party/`, `docs/checklist.md` and `docs/checklist-2.md`. Every later step refuses tools whose trees differ or have uncommitted changes. A commit that changes only documents (this file, the written result) does not change the tools.

## The commands, in order

Run from `tools/` with the project's environment (`.venv/bin/python`), with `JAVA_HOME` set for the importer and the recogniser built (`tools/scripts/build_whisper.sh`). The data directory is the usual one (`LIBRETTO_DATA` or `data/`).

**1. Fix.** Write `testrun/<run>/fixed.json` before anything of the ten is fetched:

```sh
python -m libretto_tools.testrun fix --run phase0-test --kind test \
  --testset ../data/testset/2026-11-30/testset.json --confirmed <date the owner confirmed> \
  --search-limit-s <from the pilot> --max-passed-over <from the pilot> \
  --other-text 119=44024 --other-text 448=91 --other-text 1557=421 --other-text 767=61963 \
  --other-text 426=36 --other-text 332=54 --other-text 819=17034 --other-text 599=778 \
  --other-text 64=525 --other-text 2694=146
```

It reads only the list and the catalog copy's manifest (whose checksum must be the one the list names), the code and the models. `--prepared`, `--phone` and `--info` change the configurations (written `recognition:method[:first pass]`); the defaults are the ones above. `python -m libretto_tools.testrun status --run phase0-test` shows, at any time, where each work stands and the next step.

**2. Produce the six.** Step 1 of the order of work:

```sh
python -m libretto_tools.testrun produce --run phase0-test
```

For each test work in order: `prepare` with the prepared route (fetch the recording and the text, import, recognise, match), then with the phone route, then the controls of both routes, then the configurations for information. The controls' files go to `testrun/<run>/test/controls/`. What ran is recorded in `testrun/<run>/test/produce/<id>.json`, and every timing (the controls' too) and every recognition file it read is compared with `fixed.json`: another matcher version or threshold, another recogniser revision, model or setting, another acoustic model or first pass, or another importer is written down as "not as fixed" (rule step 1). A tool that fails on a work makes that work rejected (`tool_failed`); the others go on. A work whose tools failed for a passing reason (the network) may be run again with `--retry <id>`, only before any work of the batch has been checked; the earlier try stays in the record. This is the long step: recognising some 26 hours of audio, and method C for the prepared route, its four or five controls and the information configurations.

**3. Check the six.** Start the server (`python -m libretto_tools.web`), open `/check/`, and do the checklist ([checklist.md](checklist.md)) on the timing `tiny-phone-C` of every test work that was produced, to its verdict. Do not open the labelling tool. The check page writes `recordings/<id>/review/tiny-phone-C.json`.

**4. Seal.**

```sh
python -m libretto_tools.testrun seal --run phase0-test
```

Refused until every work is produced and every produced work has a finished review record made on its timing as produced, and while any work has labels. It builds the pack of each accepted work into `testrun/<run>/test/packs/`, validates it, and writes `sealed.json` with the checksums of the review records, timings, packs, phone-route timings, information timings and control reports. From here on these files are fixed: `decide` refuses to go on if any has changed.

**5. Label the six.** Only now does the labelling tool (`/label/`) accept the six works. Start each with the seed the run fixed, `phase0-test/<librivox_id>` (the tool refuses any other; `fixed.json`, `labelling.seeds`). Label every test work, accepted or rejected, through the file boundaries, the main list, the passage and, a week after the last answer, the repeats. Recordings that belong to no run, such as the pilot, are labelled as before.

**6. Decide.**

```sh
python -m libretto_tools.testrun decide --run phase0-test
```

Refused until every labellable work's labels are finished (repeats done), started with the fixed seed after the seal, with repeats begun a week after the first answers. It scores the prepared route (the sealed pack of an accepted work, the timing of a rejected one), the phone route and each information configuration against the labels (`testrun/<run>/decide/scores/`), writes the batch file `testrun/<run>/decide/batch.json` and applies the rule to it (the same as `python -m libretto_tools.score decide testrun/<run>/decide/batch.json`). It records the result in `decision.json` and writes the written result `testrun/<run>/report.md`: every condition of the rule with its value, the measurements per work and together, the controls, the information configurations, computer time, and places for the failure examples and the listening test, which the person writes in. `python -m libretto_tools.testrun report --run phase0-test` writes it again.

**7. Then, by the outcome:**

- *go* or *stop*: final. The report is the written result of the "Check".
- *extend*: run the reserve once, with nothing changed: `produce --batch reserve`, check the four, `seal --batch reserve`, label them (seeds `phase0-test/<id>`), `decide` again. Producing the reserve is refused unless the decision says extend. The second decision applies step 1 to the reserve and step 2 to all ten, and is final.
- *not decided*: repeat the measurement once, with nothing changed. If the labels were not repeatable or 30 could not be marked: move every labels file of the batch away (to keep it), label again with the same seeds, and `decide` again (attempt 2, final). If the tools did not run as fixed, the production itself must be repeated: abandon the run (`abandon --run phase0-test --reason ...`), restore the fixed tools, and do steps 1 to 6 under a new run name, recording why.

A run that has to be left (a rehearsal, or a run fixed by mistake) is abandoned with `abandon`; nothing more runs in it, and its works are no longer held by the label guard.

## Decisions taken to make the procedure mechanical

The proposal leaves these open; each is how the tools read it. Confirmed by the owner on 1 December 2026.

1. **The fixed tools are Git trees.** "Tool versions" are fixed as the commit at `fix` and the Git trees of `tools/`, `importer/`, `third_party/` (the pinned whisper.cpp), `docs/checklist.md` and `docs/checklist-2.md` (the checklist version is chosen at `fix` with `--checklist 1|2`, version 1 unless said). Later commits that change only documents are allowed; any change to those paths stops the run.
2. **A tool failure.** "A tool that fails on a valid book counts as a rejected work": any error of fetching, importing, recognising or matching on the prepared route rejects the work; its checking time is 0. On the phone route it means "not accepted" by the phone route. If no edition was imported, the work cannot be labelled: it counts as rejected and is left out of step 1 (it cannot make the measurement "not valid", which is about labels; `WorkResult.labellable`). Otherwise it is labelled and scored with nothing placed (every sentence a miss). The controls of a route that failed on a work are not run and not counted: the work is already rejected on that route. A retry is allowed only before any check of the batch and is recorded.
3. **The checking cost** is the review records' counted time (`counted_ms`, not the rounded `minutes`) of every work of the batch, rejected ones included, over the whole length of the audio files of the accepted recordings (`duration_ms` summed). The check page's own budget uses the audio that holds book text, a few seconds shorter per file; the report's figure uses the whole length, as "hours of audio accepted" reads.
4. **What is scored.** Prepared route: an accepted work as its sealed pack (as it stood after the check), a rejected work as its timing as produced, a work whose tools failed as nothing placed. Phone route: its timing as produced, on the six test works only, accepted by the matcher's own `accepted`.
5. **Controls are per work and per route.** Each of the three controls is run on every work, with each route's own configuration; the rule's "every control gave its stated result" covers all of them. Two cases are "not applicable" rather than failed: the wrong order of a recording of one audio file (none of the ten has one), and a second chapter-removed run inside one file when the rule finds no such chapter. A control that could not be run (an error) has no result and counts as failed.
6. **The chapter removed** is chosen by `controls.inner_chapter` from the edition and the prepared route's reference timing, and the phone route removes the same chapter. In addition, when `inner_chapter(within_file=True)` finds a different chapter, one that a single audio file reads whole with text of its own before and after, that chapter is removed in a second run of the control: LibriVox files usually hold one chapter each, so the first run mostly removes a whole file's text, and the second is the harder case of a gap inside a file.
7. **The labelling seeds** are fixed per work as `<run>/<librivox_id>`, and the labelling tool refuses another. The order, passage, middle sentence and repeats follow from the seed by the rules in `web_labels.py`.
8. **The pilot's limits.** `--max-passed-over N`: if more than N sentences of the main list are passed over before the 30th is marked, the work's main score is not valid (its marked count is cut to what was reached within the limit, so step 1 fails). `--search-limit-s S`: answers whose recorded `spent_ms` exceeds S are listed in the report; the tool cannot tell a long search from a pause.
9. **The repeats a week later.** In a test run, `decide` refuses labels whose repeats were begun early (`repeats_early`); a rehearsal only notes it.
10. **Order checks.** `seal` refuses while any work of the batch has labels; `decide` refuses labels started before the seal or with another seed, and any sealed file whose checksum changed.
11. **Attempts.** `decide` applies the rule once per state: after extend it adds the reserve; after not decided a second decision is attempt 2 and final; go and stop are final. It does not judge whether the repeated measurement changed anything.
12. **Audio in no run.** The label guard looks only at runs in the same data directory that are not abandoned; a recording in none of them is never held up. A recording listed by two live runs is refused until one is abandoned.

## Controls for the ten test works (confirmed by the owner, 1 December 2026)

Made without opening any of the ten: from the catalog metadata in `testset.json` and Project Gutenberg's own index `GUTINDEX.ALL`, fetched once from the mirror `aleph.pglaf.org` (dated 13 November 2026, SHA-256 `fe2897cd2509b085bcdae49b5d10f13e2da5c8996e7715d7015bf9589d781014`, kept in `data/mirrors/2026-12-01/`), plus the first 3 KB of PG 44024 to read its translator. The tool's User-Agent (`libretto-phase0/0.1`), no personal detail, one request at a time.

### The chapter and the order

- **Chapter removed**, for every work: the chapter `controls.inner_chapter` chooses on the work's imported edition and its prepared-route reference timing (rule in decision 6 above and in `CHAPTER_RULE` of `testrun.py`): the middle one, of the deepest level, of the chapters lying wholly inside the text the recording reads, the first and last left out. Plus, when there is one, a chapter inside one audio file. The chapter depends on the imported text, so the rule is fixed, not the chapter; `produce` writes the chapter it chose in each work's record and in the controls' report.
- **Wrong order**, for every work: the audio files listed in reverse order. All ten have between 6 and 44 sections.
- Required results, as in the proposal: the removed chapter's audio reported as having no text, nothing paired across the gap, the recording not accepted, no pack; in the wrong order each file still paired with its own text, the order reported by the matcher and by the pack validator.

### A different translation

Only one of the ten is a translation: *Art of War* (LibriVox 119, Gutenberg 17405, Lionel Giles; the catalog lists the translator). The other nine are English originals; *English Fairy Tales* is Joseph Jacobs's own retelling. For a work with no other translation, the control keeps its purpose, a text close to the right one that must still be refused: a different retelling of the same stories where Gutenberg has one, otherwise another book by the same author of the same kind (same names, style and vocabulary, the nearest thing to a wrong text that could be taken for the right one). Another Gutenberg file of the same text (an illustrated edition, an older transcription) is not a control: it is the right text and should match.

| Rank | LibriVox | Work (Gutenberg) | Translation? | Different text for the control | Why that one |
|---|---|---|---|---|---|
| 1 | 119 | Art of War (17405, tr. Giles) | yes | **44024** *The Book of War: The Military Classic of the Far East*, "The Articles of Suntzu; The Sayings of Wutzu", translated by E. F. Calthrop (1908) | The only other English translation on Gutenberg. Not 132 or 66706 (*Sun Tzŭ on the Art of War*), which are Giles's own translation with his notes, and not 12407 (Chinese) |
| 2 | 448 | Adventures of Tom Sawyer (74) | no | **91** *Tom Sawyer Abroad* | Same author, same characters and voice. Not 7193 to 7200 (the same text in parts), 45333 (Finnish), 64417 and 65346 (German) |
| 3 | 1557 | Treasure Island (120) | no | **421** *Kidnapped* | Same author, an adventure of the same kind. Not 27780 (an illustrated edition of the same text) |
| 4 | 767 | Anthem (1250) | no | **61963** *We*, Yevgeny Zamyatin (tr. Gregory Zilboorg) | Gutenberg has no other book by Rand; *We* is the closest work of the same kind, a dystopia told in the first person. Not 1249 (another transcription of *Anthem*) |
| 5 | 426 | Invisible Man (5230) | no | **36** *The War of the Worlds* | Same author, same period and kind |
| 6 | 332 | Wonderful Wizard of Oz (55) | no | **54** *The Marvellous Land of Oz* | Same author, same world and characters. Not 43936 (the illustrated edition of the same text) |
| 7 | 819 | English Fairy Tales (7439, Jacobs) | no (a retelling) | **17034** *English Fairy Tales* retold by Flora Annie Steel | The same tales (Tom Tit Tot, Jack and the Beanstalk, ...) in other words: the closest thing to a different translation any of the ten has. 14241 (*More English Fairy Tales*, Jacobs) would be the same-author alternative |
| 8 | 599 | Railway Children (1874) | no | **778** *Five Children and It* | Same author, children's novel of the same years |
| 9 | 64 | Heart of Darkness (219) | no | **525** *Youth* | Same author, also told by Marlow. Not 526 (another edition of *Heart of Darkness*) |
| 10 | 2694 | Secret Garden (113) | no | **146** *A Little Princess* | Same author, same kind. Not 17396 (an illustrated edition of the same text) |

The numbers and titles are read from the index; the translators of 44024 (from its own header) and of 61963 (Zilboorg, from general knowledge, not in the index) should be confirmed when `produce` fetches them. If the importer fails on a different text, that control has no result and counts as failed (decision 5): the owner may prefer to name a second text for each work now (`--other-text` takes several, `119=44024,132` would also add a same-translation control that should match, which is not what the proposal asks).

### What `controls.py` did on the tuning works

From `data/controls/` (before this procedure existed; every control gave its stated result):

| Recording | Configurations | Chapter removed | Different texts | Wrong order |
|---|---|---|---|---|
| 11117 *Crocodile* | base-phone-A, base-whole-tokens-B | chapter 19 ("II", level 2, sentences 3848-4088) | 36034, 11 | reversed |
| 4139 *Alice* (version 2) | base-phone-tokens A, B, C | chapter 5 ("CHAPTER VI. Pig and Pepper", the whole of file 06) | 84, 40745 | reversed |
| 5668 *Frankenstein* (version 3) | base-phone-tokens A, B, C | chapter 13 ("Chapter 10", the whole of file 10); within a file: chapter 1 ("Letter 2", inside file 00 at 443-907 s) | 11, 40745 | reversed |
| 16158 *Crocodile* (version 2) | none | | | |

No control had been run with the recommended configurations (`tiny-phone-C`, `base-phone-tokens-B`); the rehearsal below runs them.

## The rehearsal (1 December 2026)

The whole procedure, kind `rehearsal`, on the four tuning recordings 11117, 16158, 4139 and 5668 (13.8 hours of audio), with the recommended configurations: prepared `tiny-phone-C` (first pass A), phone `base-phone-tokens-B`, and for information `tiny-phone-A`, `base-phone-tokens-A`, `base-whole-tokens-B` and `base-phone-tokens-C` (a smaller set than the default, to save time on a shared machine). Different texts for the controls: 36034 for both *Crocodile* recordings, 84 for *Alice*, 11 for *Frankenstein*. It ran in a data directory of its own, `data/testrun-rehearsal/`, holding links to the real audio files, models, build and emissions cache and copies of `recording.json`, the recognition files and the texts, so that nothing in `data/` itself was written (the owner is labelling the pilot there).

**Nothing in it means anything about the product.** The check was done by `testrun_standin check`, a program that drives the check page's API and answers each item by comparing the checked timing with a "truth"; the labels were made up by `testrun_standin label` through the labelling tool's API from the same truth, with a seeded error of about 0.12 s on every time, the repeats begun at once. The truth is a timing no configuration of the run produces: method C from the `large-v3-turbo-gpu-noprev` recognitions (`data/testrun-rehearsal/truth/`). Because it uses the same acoustic model as the prepared route, the prepared route agrees with it almost everywhere, and its 100% says nothing; the seeds say "rehearsal-labels-made-up-by-a-program".

What each step did, in order (run `rehearsal-2`, fixed at commit `595ab3d`):

| Step | What happened |
|---|---|
| before `fix` | `produce`, `seal`, `decide`, the reserve, a second `fix` and labelling were each refused with what was missing; `fix` without a different text for every work, and a `test` run without its list, were refused |
| `fix` | `fixed.json` with the two routes (engine exactly as the recognition files have it, matcher thresholds, the pinned acoustic model), seeds, controls, thresholds and the Git trees |
| `produce` | 64 minutes for the four works on a machine with a load average of 17 to 27 (recognition was already there; the method C alignments were three to four times slower than in the tuning runs). Every timing, every control's timing and every recognition file read matched `fixed.json`: all four ran as fixed. Controls, both routes: chapter removed (11117 and 16158: chapter 19 "II"; 4139: chapter 5 "Pig and Pepper"; 5668: chapter 13 "Chapter 10"), a chapter inside one file only for 5668 (chapter 1 "Letter 2" inside file 00; for the others the rule finds none, recorded as not applicable), the files reversed, the different text: every one gave its stated result. The phone route's own threshold refused 16158 (file 03 partly matched) |
| check | The stand-in checked all four, through the server: 23, 22, 48 and 116 items, every one accepted; one removed sentence of 11117 restored by repair 2. Counted 3.73, 3.88, 8.22 and 17.09 minutes against budgets of 6.0, 4.9, 8.4 and 22.3: a program that never hesitates used 98% of the budget on *Alice* (12 files), as checklist.md foresaw for books of many short files |
| `seal` | Refused while two works were not produced; then built and validated the four packs and wrote the checksums; a second `seal` and any further `produce` were refused |
| labels | Before the seal the label tool refused the works (through the page's API); after it, a wrong seed was refused; with the fixed seeds the stand-in finished all four (30 marked each, none passed over, 8 to 14 repeats, all agreeing) |
| `decide` | Scored the four packs, the phone timings and the four information configurations, wrote `decide/batch.json`, applied the rule: prepared route go (120 of 120, checking cost 2.38 minutes per accepted hour), phone route removed (3 of 4 accepted, 91.1% over them, two wrong sampled placements in 5668). `score decide` on the batch file by itself gives the same outcome; a second `decide` is refused; `report` renders the written result again |

### Faults found, and what was done

1. **testrun: a commit of documents stopped the run** (found before production began). The first version fixed the whole commit and refused a dirty tree; a document edited during the test would stop it. Fixed: the tools are the Git trees of `tools/`, `importer/`, `third_party/` and `docs/checklist.md` (decision 1). Rehearsal-1, fixed by the first version, was refused by the second and abandoned.
2. **score: a corrected answer counted twice** (found reading the scorer against the labels while the rehearsal ran; the stand-in never corrects an answer, so the rehearsal itself could not show it). formats.md says the last first-time answer to a question counts, and the labelling tool lets the listener change an answer, but `score_measures` counted every first-time answer: a corrected main sentence twice among the 30, a corrected boundary sampled twice, and `boundaries_from_labels` kept the first, superseded, boundary (so the coarse placement used the wrong one). Fixed test first (`originals` gives the answers in force; the main list is read in its own order). Two existing tests had answered one question twice without meaning to; their expectations now follow the rule.
3. **testrun: the seal did not fix everything it relied on.** It now also fixes the edition by its checksum, and refuses a review record begun before the run was fixed or made with another checklist (a tuning check of the same timing bytes would otherwise have counted). `status` now shows the seeds once a batch is sealed, and the label page's list says why a work is held.
4. **testrun: `status` counted a check made before the run** (found by rehearsal-3, below). It showed rehearsal-2's review records as rehearsal-3's checks and said "seal", which `seal` then refused. Fixed: it now says which labels and review records to move away first.

### Rehearsal-3: the fixes on real data

With faults 2 and 3 fixed, `rehearsal-3` was fixed at commit `d2a7635` with the same works and configurations, while `rehearsal-2` was still live. `produce` took 20 minutes (the timings were current, so `prepare` skipped them; the controls ran again), all four ran as fixed. `seal` refused: every work had labels (rehearsal-2's) and a review record begun before the run was fixed. Those were moved to `data/testrun-rehearsal/kept-from-rehearsal-2/`, the stand-in checked all four again (same verdicts and minutes), and `seal` went through. Labelling was then refused because the works belonged to two live runs; after `abandon --run rehearsal-2` the stand-in labelled the four, and `decide` ran, after a commit that changed only this document (`c493f3f`), which the run accepted: prepared route go (120 of 120), phone route removed (3 of 4 accepted, 93.3% over them; the labels differ from rehearsal-2's because the seeds do). The written result is `data/testrun-rehearsal/testrun/rehearsal-3/report.md`.

### Not faults of the tools, but worth a change (in files this work does not own)

- `forced.py`: every method C run prints the `transformers` load report ("`wav2vec2.masked_spec_embed` MISSING"), several times per work; it buries `produce`'s own lines. It could be silenced when the model is loaded.
- `web_check` / the check page: the list shows every timing file of a recording, the information configurations' among them, and nothing marks the one a run fixed. A person could check the wrong one; `seal` would then say the fixed one is not checked. The list could mark timings named by a live run.
- `controls.py`: when no chapter lies inside one file, its message ends "give --chapter", advice for its own command line that reads oddly in a report.
- Production time is dominated by the controls of method C (four to five alignments of the whole recording per work). For the six test works, about 26 hours of audio, expect on this machine several hours for the alignments alone, plus recognition of all of it with each configuration.
