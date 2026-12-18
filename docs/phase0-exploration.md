# Phase 0 exploration set

> **Research archive.** These automated observations cover selected recordings. They do not certify a downloadable edition. See the [documentation index](README.md) for current guides.

The exploration set of the proposal (section 11, "Books"): "a play, a poetry collection, a many-reader novel, a Portuguese book, a German or Spanish book, and one whose only text is an Internet Archive scan", reported separately and **not part of the decision**. The first product is English prose read by one reader with a Project Gutenberg text; this shows what the tools do outside that.

**Nobody listened.** Everything below is what the tools say about their own output, and what reading the recognised words against the text shows. Nothing here says that a highlight is right, that a proposed skip holds no book text, or how far a sentence start is from the truth. Where this report says "placed", it means the tools gave the sentence a time, not that the time is right.

In short, as the tools report it:

| Kind | Recording | What happened |
|---|---|---|
| Play | 243, *Romeo and Juliet*, one reader | The linked text (Gutenberg 1777) does not import: an old header the importer does not know. On the improved edition the file itself names (1513), accepted, 96.9% of sentences placed by method C, but the check would play 956 s of audio for 3 hours, mostly for sentences C took out |
| Poetry collection | 11738, Rilke, *Poems* | Not accepted: a section announcement and the reader's farewell make two files `partly_matched`. The poems themselves are found, 99.1% placed |
| Many-reader novel | 158, *The Call of the Wild*, four readers | Accepted, 99.8% placed; each file has one reader, so it behaves like the first product |
| Portuguese | 14431, Eça de Queirós, *O Defunto* | Accepted with methods A and B, 99.8% and 100% placed, the right story found in a collection of twelve; no skip proposed, because the Portuguese notices are not recognised |
| Spanish | 1484, Alarcón, *Novelas Cortas* | Accepted with A and B, 98.6% and 99.1% placed; no skips; the fetched text is a 7-bit transliteration though the mirror has the accented one |
| Only an Archive scan | 16938, *Gentlemen Prefer Blondes* | The OCR text does not import: the importer reads Gutenberg files only. Nothing else could run |

## The rule and the six

The six were chosen by a written rule, `libretto_tools.exploration` (rule version 1, tests in `tools/tests/test_exploration.py`), from the catalog copy of 2026-11-30 (`data/catalog/2026-11-30/`, manifest SHA-256 `82360350…355d`, the copy the test set was drawn from), committed before any of the six was fetched. The choice is in `data/exploration/2026-11-30/exploration.json`.

**Common conditions**, in order; a recording leaves at the first it fails:

1. At most 5 hours: `totaltimesecs` from 1 to 18,000 (to limit downloading; 0 means not published).
2. Has an Archive download count, so it can be ranked.
3. Not credited to Various.
4. **Not a test-set work.** Its LibriVox id is not one of the ten test works (119, 448, 1557, 767, 426, 332, 819, 599, 64, 2694) or the ten that just missed; its Gutenberg number is not one of their texts (17405, 74, 120, 1250, 5230, 55, 7439, 1874, 219, 113, and the next ten's); its title, as rule-N1 words with a version number removed, does not contain a test title ("treasure island" also catches *Treasure Island (Dramatic Reading)*, "invisible man" *The Invisible Man* with an Archive link); and it is not the same work as any of the twenty (the test-set rule's `works_of`: the same Gutenberg number, or an author in common and the same title). The ten that just missed are left out too, because changing one of the test set's open choices would bring one of them in. The tests check each of these ways in. One gap is known and tested: a translated title (*La isla del tesoro*) is not caught by title, only by a Gutenberg number or a shared author entry. The run also refuses to start on a catalog copy on which the test-set rule does not give exactly these ten, and `commands` refuses a test-set id.
5. Not an opened work (the tuning works).

| Common condition | Recordings left |
|---|---|
| in the catalog copy | 22,530 |
| at most 5 hours | 11,824 |
| has an Archive download count | 11,818 |
| not credited to Various | 10,595 |
| not a test-set work | 10,550 |
| not an opened work | 10,526 |

**Each kind** changes what defines it and keeps the first product's other conditions (English, a Gutenberg book link, one reader, prose) where the kind allows. Genres are read by LibriVox genre id, as in the test-set rule. In each kind the recordings left are ranked by Internet Archive downloads, most first, equal counts by the lower id, and the first is taken.

| Kind | How it is recognised from the catalog | Left |
|---|---|---|
| play | English, Gutenberg link, one reader, a Plays genre (24 Plays, 57 Comedy, 58 Drama, 59 Romance, 60 Satire, 61 Tragedy), no poetry genre | 27 |
| poetry | English, Gutenberg link, one reader, 62 Poetry > Anthologies or 63 Poetry > Single author, no drama genre | 82 |
| many_readers | English, Gutenberg link, more than one reader and every section with one, no poetry, drama or collection genre, a fiction genre | 573 |
| portuguese | language Portuguese, Gutenberg link, one reader, prose | 6 |
| german_spanish | language German or Spanish (one ranking), Gutenberg link, one reader, prose | 49 |
| archive_scan | English, the text link names an Internet Archive item, one reader, prose, no recording of the same work links a Gutenberg book, and the item has a public OCR text | 827, then the first with OCR |

The last condition of `archive_scan` is not in the catalog: the Archive's metadata service is asked about the candidates in order (at most 10), and the first whose item exists, is not dark or access-restricted (a lending-library scan), and lists a `_djvu.txt` file that is not private is taken. One request was needed. The answer is kept in `data/exploration/2026-11-30/archive/`, so the choice is redone offline.

| Kind | LibriVox | Title | Author | Language | Readers | Length | Downloads | Text |
|---|---|---|---|---|---|---|---|---|
| play | 243 | Romeo and Juliet | William Shakespeare | English | Becky Miller | 3:02 | 3,672,303 | Gutenberg 1777 |
| poetry | 11738 | Poems | Rainer Maria Rilke (tr. Jessie Lemont) | English | Eva Davis (d. 2025) | 1:21 | 225,001 | Gutenberg 38594 |
| many_readers | 158 | Call of the Wild | Jack London | English | 4 readers | 3:23 | 2,479,065 | Gutenberg 215 |
| portuguese | 14431 | Defunto | José Maria de Eça de Queirós | Portuguese | Leni | 1:24 | 119,883 | Gutenberg 31347 |
| german_spanish | 1484 | Novelas Cortas de Alarcón | Pedro Antonio de Alarcón y Ariza | Spanish | Karen Savage | 3:36 | 1,672,527 | Gutenberg 15532 |
| archive_scan | 16938 | "Gentlemen Prefer Blondes" | Anita Loos | English | Jenn Broda | 3:34 | 669,766 | Archive scan `gentlemenpreferb0000unse` |

The next in order were: play 2026 *Romeo and Juliet (version 3)*, 11105 *Measure for Measure*; poetry 1399 *Passionate Pilgrim*, 2496 *Amoretti and Epithalamion*; many_readers 90 *Importance of Being Earnest*, 817 *Time Machine*; portuguese 13842 *Como e porque sou romancista*, 3680 *Saudades*; german_spanish 1795 a Spanish Gospel of John, 3275 *Trafalgar*; archive_scan 11160 *Life of Jesse Harding Pomeroy*, 12162 a memoir of John Wesley Powell.

### What the catalog reading gets wrong

- **Play.** The catalog has Plays genres, so a play can be told apart, but not reliably. *The Importance of Being Earnest* (90) carries only "Humorous Fiction" and is the second candidate for a *many-reader novel*. "Dramatic Readings" (genre 7, 270 recordings) is a way of recording, often of a novel (*Dracula*, version 2), and is not counted. Requiring one reader keeps the reader constant but leaves only 27 plays: most LibriVox plays are cast recordings, so the play chosen (one reader doing every part) is not the usual play.
- **Poetry collection.** "Single author" and "Anthologies" mean a collection; the rule leaves out recordings tagged only "Poetry" (25), which can be one long poem or a collection, and the weekly poetry project (71, one poem by many readers). The genre does not say whether a collection is verse: *The Prophet* (third candidate, 13708) is prose poetry, and *The Ballad of the White Horse* (5381) is one long poem tagged "Single author".
- **Many-reader novel.** "A fiction genre and no collection genre" is not "a novel": it lets in a mis-tagged play (90, above), *The Foolish Dictionary* (78, a joke dictionary tagged "Humorous Fiction"), and any short-story collection that carries no collection genre. Readers are counted from the sections' reader lists; a recording whose sections all name one coordinator would look like one reader.
- **Portuguese, German or Spanish.** The language field is reliable enough here; "prose" is the genre reading. Both chosen are collections or parts of one: *Defunto* is one story, linked to Gutenberg 31347, *Contos* (twelve stories, 70,625 words); *Novelas Cortas* is a collection. Of the 55 Portuguese recordings that pass the common conditions, only 6 also have a Gutenberg link and one reader.
- **Only text is a scan.** The catalog can say that the link is an Archive item and that no other recording of the same work links a Gutenberg book. It cannot say that Project Gutenberg has no text of the book, and I did not check (that would need Gutenberg's own catalog; gutenberg.org is not asked). *Flatland* (2505), for example, links a scan although Gutenberg has the book; the rule leaves it out only because another recording of the same work links a Gutenberg text. *Gentlemen Prefer Blondes* is a 1925 book; whether Gutenberg has it now is not known here. The kind needs the Archive's metadata, which the catalog does not have.

## What was run

For each recording, `python -m libretto_tools.exploration run <kind> --catalog 2026-11-30` runs the commands `exploration commands` prints, and keeps their output in `data/exploration/2026-11-30/logs/`:

- **English** (play, poetry, many-reader novel): `prepare <id> --config tiny-phone --method C`, the configuration recommended for prepared editions, and `prepare <id> --config tiny-phone --method A` (its first pass, written separately, as a second witness); `check <id> --timing tiny-phone-C` and `tiny-phone-A`; `evidence summary` with both timings; `evidence checked` on the C timing.
- **Portuguese and Spanish**: `prepare <id> --config tiny-phone --method A` and `--config base-phone-tokens --method B`; `check` on each; `evidence summary` with both. The recogniser was told the language (`pt`, `es`: both were already in `recognise.LANGUAGES`, so nothing was added). Method C was not run: its acoustic model, wav2vec2-base-960h, knows English letters only (below, "What each kind would need").
- **The scan**: `exploration scan-text`, which fetches the OCR text once from the Archive (`https://archive.org/download/gentlemenpreferb0000unse/gentlemenpreferb0000unse_djvu.txt`, 247,017 bytes, one request) and runs the importer on it as it is. Its audio was not fetched: with no edition there is nothing to match it to.

Importer 0.3.0, matcher and aligner as on branch `phase-0` at commit `5195767`, whisper.cpp at the pinned revision. Requests: one at a time, with the fetch tool's own client and pause; the runs were started so that no two downloads overlapped. Every text came from `mirrors.xmission.com`; nothing was asked of gutenberg.org.

## Results

| Kind | Text imports? `checks` | Timing | Accepted? | Files | Sentences placed | Longest reading with nothing placed | Proposed skips | Check would ask |
|---|---|---|---|---|---|---|---|---|
| play, 243 | Gutenberg 1777 (linked): **no**, "no Project Gutenberg start marker found". Gutenberg 1513 (second attempt): yes; `contents_unmatched` | tiny-phone-C, on 1513 | yes | 5 matched | 3,048 of 3,145 (96.9%) | 24.3 s | 7 (68 s) | 107 items, 956 s, for 3.03 h |
| | | tiny-phone-A, on 1513 | yes | 5 matched | 3,126 (99.4%) | 13.0 s | 7 (68 s) | 35 items, 350 s |
| poetry, 11738 | yes; none | tiny-phone-C | **no**: 2 files `partly_matched` | 7 matched, 2 partly | 420 of 424 (99.1%) | 6.9 s | 9 (53 s) | refused at step 1 (else 36 items, 346 s, for 1.37 h) |
| | | tiny-phone-A | **no**, the same | 7 matched, 2 partly | 420 (99.1%) | 0.9 s | 9 (53 s) | refused at step 1 |
| many readers, 158 | yes; none | tiny-phone-C | yes | 6 matched | 1,673 of 1,677 (99.8%) | 4.3 s | 8 (68 s) | 37 items, 340 s, for 3.40 h |
| | | tiny-phone-A | yes | 6 matched | 1,673 (99.8%) | 4.3 s | 8 (74 s) | 37 items, 327 s |
| Portuguese, 14431 | yes; `source_not_utf8`, `publisher_matter`, `markup_left` | tiny-phone-A | yes | 4 matched | 473 of 474 (99.8%) | 5.9 s | **none** | 15 items, 165 s, for 1.41 h |
| | | base-phone-tokens-B | yes | 4 matched | 474 (100%) | 7.5 s | **none** | 15 items, 161 s |
| Spanish, 1484 | yes; `headings_not_chapters`, `repeated_title`, `contents_unmatched` | tiny-phone-A | yes | 16 matched | 1,924 of 1,951 (98.6%) | 12.6 s | **none** | 53 items, 638 s, for 3.61 h |
| | | base-phone-tokens-B | yes | 16 matched | 1,935 of 1,953 (99.1%) | 13.1 s | **none** | 50 items, 615 s |
| scan, 16938 | **no**, "no Project Gutenberg start marker found" | not run | | | | | | |

"Sentences placed" counts the sentences between the first and the last placed, leaving out `other` blocks (contents, notes). "Longest reading with nothing placed" is `evidence summary`'s measure: the longest stretch with no sentence placed in which one of the timings' recognitions heard book text. "Check would ask" is `check`'s plan: items, and seconds of audio a person would play, for the hours of audio with book text; a check whose step 1 refuses ends there, so for a refused timing only the report would be read.

### Play: 243, *Romeo and Juliet*, one reader

- **The linked text does not import.** The catalog links Gutenberg 1777, one of the World Library Shakespeare files of 1993. The importer refuses it: "no Project Gutenberg start marker found". Its licence ends with `****   SMALL PRINT! FOR __ COMPLETE SHAKESPEARE ****` and `["Small Print" V.12.08.93]` (lines 208 and 209), which the importer does not know, and the World Library notice `<<THIS ELECTRONIC VERSION OF THE COMPLETE WORKS OF WILLIAM SHAKESPEARE IS COPYRIGHT 1990-1993 ...>>` stands eight times inside the play, between acts and scenes. So under the rule the play gives no edition and no timing.
- **Second attempt, outside the rule**: the file's own first lines say it is an early file and name the improved edition, Gutenberg 1513, so the play was run again on 1513 (`prepare --gutenberg-id 1513`). Everything below is on 1513.
- **Import of 1513**: 6 chapters (the prologue and five acts), 3,191 sentences. `checks`: `contents_unmatched` (3 of 15 contents entries name a chapter), because scenes are not chapters: `SCENE I. A public place.` is a paragraph. Three of the five act entries of the contents (acts III to V) are paragraphs or a verse block instead of `other` (blocks 6 to 8). Each speaker's name becomes a sentence of its own (`SAMPSON.`, 852 such sentences), and stage directions are sentences (`[Exeunt.]`, `Enter Romeo.`).
- **Matching**: accepted, all five files `matched`, clear winners (runner-up at most 0.002 of the winner). The reader reads everything: speaker names (804 of the 852 speaker-name sentences are placed by C), stage directions (112 of the 120 in brackets) and scene headings ("Exit. Scene three, room in Capulet's house. Enter Lady Capulet and nurse"). A cast recording, where the names are not read, would look different: in the screening survey the dramatised *Lysistrata* (5001) had an exact-match rate of only 0.72, the speakers' names being sentences that were not read.
- **Placed**: method C 3,048 of the 3,145 sentences of the play (96.9%), method A 3,126 (99.4%). C took out 78 sentences as not read; most are unread lines of the cast list, speaker names and stage directions. The reader reads a cast list ("Persons represented") in another order and wording than 1513's "Dramatis Personæ", so C placed two of its lines with confidence 0 ("ROMEO, son to Montague." at 27.8 s, where "Kinsman to the Prince, Montague, and Capulet" is heard), and C's timing has 79 placed sentences with confidence under 0.05 (34 of them speaker names), against 7 in *Call of the Wild*.
- **Longest reading with nothing placed**: 24.3 s (C, act 1 at 33.7 s, the cast list); 13.0 s (A). In act 3, sentence 2242, seven lines of Capulet's speech ("Day, night, hour, ride, time, work, play, / Alone, in company, ..."), is placed by neither method: the recogniser lost its first lines, and 31 s of reading at 2,508 s have no highlight.
- **Skips**: 7 proposed (5 notices, 2 closings, 68 s).
- **Evidence**: C puts 75.2% of sentence starts at a speech onset, against 15.1% for evenly spaced times; A 35.5%. C and A agree within 1 s on 85.7% of the sentences both place.
- **Check**: C: 107 items, of them 76 for removed sentences, 956 s of audio to play for 3.03 h of audio with book text (13 spot checks); A: 35 items, 350 s. For C that is 5.3 minutes of listening per hour of audio before any answer, above the 3 minutes per hour the rule allows for checking.

### Poetry: 11738, Rilke, *Poems*, translated by Jessie Lemont

- **Import**: Gutenberg 38594, 43 chapters (the introduction and each poem a level-1 chapter), 505 sentences, 144 verse blocks; `checks` empty. The three books of poems (`FIRST POEMS`, `THE BOOK OF PICTURES`, `THE BOOK OF HOURS`) are headings but not chapters, so their poems are not grouped under them. In verse a sentence runs to its full stop, so the unit of the highlight is often a stanza: the median placed sentence lasts 9.4 s, the longest 49.6 s (in *Call of the Wild*, 6.1 s and 45.1 s).
- **Matching**: **not accepted.** Seven of nine files `matched`, two `partly_matched`, and that refuses the recording: in the 95-second file 01, the section announcement ("Section 1 of poems by Rainer Maria Rilke, translated by Jessie Lemont, 1862 to 1947", 9.6 s) is 19 of its 123 recognised words and is `other`, not a notice; in file 08, the reader's farewell after "End of Section 8" ("Hello, this is Eva Davis, and thank you for listening to my recording ...", 32 s) is `other` too. Neither is book text; the poems themselves were found with exact-match rates of 0.89 to 0.96 and clear winners (runner-up at most 0.18 of the winner, in the short file 01).
- **Placed**: 420 of 424 sentences (99.1%), both methods. Not placed: two book headings the reader did not read (`FIRST POEMS`, `THE BOOK OF HOURS`; where she names a book, it is in LibriVox's announcement, "The book of pictures, part 2 of 3"), the poem title "MADNESS", which she did not read, and "Oh!", which the recogniser ran into the next line ("O'all things are long passed away").
- **Longest reading with nothing placed**: 6.9 s (C), 0.9 s (A).
- **Skips**: 9 proposed (3 notices, 6 closings, 53 s).
- **Evidence**: onsets C 73.8% (chance 7.6%), A 35.5%; C and A within 1 s for 83.1%.
- **Check**: 36 items, 346 s of audio for 1.37 h; but step 1 refuses (the matcher did not accept, two files `partly_matched`), so a check would end at the report.

### Many-reader novel: 158, *The Call of the Wild*, four readers

- **Import**: Gutenberg 215, 7 chapters, 1,688 sentences; `checks` empty.
- **Matching**: accepted, all six files `matched`, runner-up at most 0.003 of the winner. In this recording each audio file has one reader (Gord Mackenzie files 1 and 2, Kristen McQuillin 3 and 4, Jean O'Sullivan 5-6, miette 7), so to the tools each file is a one-reader file; the change of voice falls at a file boundary. One sentence was placed in two files (kept in the surer).
- **Placed**: 1,673 of 1,677 (99.8%), both methods.
- **Longest reading with nothing placed**: 4.3 s. The longest gap between placed sentences, 12.7 s in file 2 at 343 s, is dialect: the text spells François's speech "Dat Buck, heem pool lak hell. I tich heem queek as anyt'ing.", the reader and the recogniser say "Buck him pull like hell ... teaching quick as anything", and the two sentences there are not placed.
- **Skips**: 8 proposed (6 notices, 2 closings, 68 s).
- **Evidence**: onsets C 77.8% (chance 11.5%), A 48.2%; C and A within 1 s for 90.2%. `evidence checked`: nothing taken out or kept in part.
- **Check**: 37 items, 340 s of audio for 3.40 h (14 spot checks); step 1 refuses nothing. Of the six, this is the one closest to the first product.

### Portuguese: 14431, Eça de Queirós, *O Defunto*

- **Import**: Gutenberg 31347 is *Contos*, twelve stories (70,625 words), of which the recording reads one; the mirror served `31347-8.txt`, read as Windows-1252 as its header allows. 38 chapters. `checks`: `source_not_utf8`; `publisher_matter` (the first chapter, "EÇA DE QUEIROZ", is the publisher's list "Obras de EÇA DE QUEIROZ", with prices such as `1$200`); `markup_left` (18 blocks of that list keep `*...*`). Signs the importer does not see in Portuguese: "FIM" (the end) is a paragraph, not `other` (block 1067); the transcriber's note "Notas de transcrição:" is a paragraph (block 1082); the closing contents "ÍNDICE" is made a chapter (its entries are `other`).
- **Matching**: accepted with both methods, all four files `matched`, the right story found in a twelve-story book with runner-up ratios of 0.003 to 0.007, exact-match rates 0.72 to 0.77 with the tiny model.
- **Placed**: A 473 of 474 (99.8%), B 474 (100%). The one sentence A leaves out is the section heading "III", said inside the announcement and written "3." by the recogniser; B places it.
- **Longest reading with nothing placed**: 5.9 s (A), 7.5 s (B).
- **Skips: none.** The LibriVox notices are in Portuguese ("esta é uma gravação LibriVox, todas as gravações LibriVox estão em domínio público ...", "fim da secção 3") and are found as audio without text of kind `other`, never `notice`, so nothing is proposed as skippable. A phone would play them, unlit.
- **Evidence**: onsets A 29.6%, B 50.0% (chance 15.4%); A and B within 1 s for 86.1%.
- **Check**: 15 items, about 163 s of audio for 1.41 h; step 1 refuses nothing.
- **Words the recogniser never produced** (tiny model: 1,314 of the story's 10,429 text words, 12.6%, are words it never wrote anywhere in the recording): mostly the 1913 spelling, not accents. `D.` (135 times, said "Dom"), `tam` (56, now "tão"), `dum`, `emquanto`, `quási`, `cousas`. Accents themselves normalise away on both sides as rule N1 says (`êsse` and `esse` are both `esse`). Read against the heard words, the places are right: "O enforcado seguia ao seu lado, com passos tam ligeiros ..." is heard as "O enforcado seguiu ao seu lado, com passos tão ligeros ...".

### Spanish: 1484, Alarcón, *Novelas Cortas*

- **Import**: Gutenberg 15532, an American school edition ("edited with notes and vocabulary" by W. F. Giese, Ginn and Company), served as `15532.txt`, a 7-bit transliteration (F1): "EL ANO EN SPITZBERG", "iVIVA EL PAPA!". 92 chapters, 4,372 sentences. `checks`: `headings_not_chapters` (the story titles, "LA CORNETA DE LLAVES (p14)"), `repeated_title`, `contents_unmatched`. The nine stories are not chapters; their numbered chapters sit at level 2 under one chapter "NOVELAS CORTAS", and the English commentary, notes, exercises and vocabulary are inside the closing chapter "EPILOGO.--DEDICATORIA" (E4). Inside the stories, 773 note references (`aprendan[44-5]`) and 125 page markers (`(p7)`) stay in the text as words (E3).
- **Matching**: accepted with method A, all 16 files `matched`, runner-up ratios 0.002 to 0.022; and with method B, all 16 `matched`.
- **Placed**: A 1,924 of 1,951 sentences (98.6%), B 1,935 of 1,953 (99.1%). Not placed: the story titles (the reader says them inside the announcement: "La corneta de llaves, querer es poder. Capítulo 1"), a few headings, and French and Latin phrases ("--Oui, monsieur." "Le Pape!" "Pie sept.", sentences 862 to 865, 11.2 s with nothing placed), which the recogniser, told the language is Spanish, heard as "We missió el papá, pícech".
- **Longest reading with nothing placed**: A 12.6 s, in file 11 at 518 s: four lines of shouted dialogue in the 7-bit text, `--iQue si!`, `--iTio ladron![71-3]`, `--iTio tunante!`, `--iHablen Vds. con mas educacion,[71-4] so indecentes![71-5] ...`, where the `i` for `¡` and the note references make words nobody says. B 13.1 s, in file 14 at 1,094 s: the heading "XIV" and the sentence after it ("Pensando estaba asi la sena Torcuata, ..."), heard as "Capítulo 14. Pensando esta vacila señátor cuata, ...", are not placed by B, though A places them.
- **Skips: none**, as for the Portuguese book (M2): all 51 stretches of audio without text, announcements and "fin del capítulo" among them, are `other`.
- **Evidence**: onsets A 39.0%, B 46.1% (chance 14.3%); A and B within 1 s for 89.5% of the 1,919 sentences both place.
- **Check**: A 53 items, 638 s of audio for 3.61 h (15 spot checks, 5 removed-sentence items); B 50 items, 615 s; step 1 refuses nothing.

### Only an Internet Archive scan: 16938, Anita Loos, *Gentlemen Prefer Blondes*

- **Text**: the OCR text of the scan the catalog links (`gentlemenpreferb0000unse_djvu.txt`, 247,017 bytes, UTF-8, 40,891 words separated by white space).
- **Import: fails**, "no Project Gutenberg start marker found". The importer knows one source kind, a Gutenberg plain-text file, and stops at its first step.
- **What the text holds**, for whoever writes an importer for it: the scan's front matter as OCR noise (`£Rafpl>  &>a'itan.`, `Jttti f stff ttfff? •: tffftf{f?tf?f`), the Archive's own line "Digitized by the Internet Archive in 2019 with funding from Kahle/Austin Foundation", twelve printing dates; a contents in which titles and page numbers are on separate lines; 158 lines that are only a page number; running heads at the top of pages, misread differently each time (`QENTLEMEN  TREFER  BLONDES`, `QENTLEMEN  VREFER  BLONDES`, `'BRAINS  zARE  REALLY  EVERYTHING`); 389 words broken at the end of a line with `¬` ("gentle¬ / man", which rule N1 reads as two words); two spaces between words throughout; and the book's own deliberate misspellings ("encyclopediacs", "acomplish"), which no correction should touch.
- Nothing after the import was run: no audio fetched, no recognition, no matching.

## The kinds of failure seen

| Failure | Where | Example |
|---|---|---|
| The linked text does not import: an old header the importer does not know | 243 (Gutenberg 1777) | `****   SMALL PRINT! FOR __ COMPLETE SHAKESPEARE ****` / `["Small Print" V.12.08.93]` |
| The linked text is not a Gutenberg file at all | 16938 | an Archive OCR text: "no Project Gutenberg start marker found" |
| LibriVox's own speech not recognised as a notice outside English: no skips | 14431, 1484 | "esta é uma gravação LibriVox ...", "leído para LibriVox.org por Karen Savage" |
| An announcement or a reader's farewell counted against the book | 11738 | "Section 1 of poems by ... 1862 to 1947"; "thank you for listening to my recording" (32 s): the recording is refused |
| The text says it one way, the reader another | 158, 14431, 243 | dialect "heem pool lak hell"; `D.` said "Dom"; 1913 spelling `tam`; another edition's cast list |
| A long verse sentence lost | 243 | seven lines of Capulet's speech, 31 s with no highlight |
| A whole stanza is one highlight | 11738 | median sentence 9.4 s, longest 49.6 s |
| Speaker names and stage directions are sentences | 243 | `SAMPSON.`; works for a solo reader who says them; method C dropped 78 sentences there, which the check then plays one by one |
| A collection behind one link | 14431, 1484 | one story of the twelve in *Contos*; the right one was found |
| Words the text has and nobody says | 1484 | note references `aprendan[44-5]`; `¡` written `i` in the 7-bit file (`iQue`) |
| Apparatus of a school edition inside the book's last chapter | 1484 | English notes and exercises under "EPILOGO.--DEDICATORIA" |

## Faults found in existing tools

None was fixed here: the importer is frozen at 0.3.0, and `norm`, `match` and `forced` were not to be changed. The matcher's faults are numbered on from the screening survey's M1; the importer's are E1 to E7, apart from the survey's I1 to I7. Block and sentence numbers are those of importer 0.3.0 on the files as fetched on 2026-12-01.

### Importer 0.3.0

- **E1. The World Library Shakespeare header is not known.** Gutenberg 1777: the licence ends at lines 208 and 209 with `****   SMALL PRINT! FOR __ COMPLETE SHAKESPEARE ****` and `["Small Print" V.12.08.93]`; the import fails with "no Project Gutenberg start marker found". Expected: the book starts after line 209. The same file also carries the notice `<<THIS ELECTRONIC VERSION OF THE COMPLETE WORKS OF WILLIAM SHAKESPEARE IS COPYRIGHT 1990-1993 BY WORLD LIBRARY, INC. ...>>` eight times inside the text (first after line 209), and ends with "End of this Etext of The Complete Works of William Shakespeare"; both would need to go to `notices`. Other early Shakespeare files of the same series are likely to have the same header (not checked).
- **E2. Section words in English only.** Gutenberg 31347 (Portuguese): "FIM" (block 1067) is a paragraph where "THE END" would be `other`; "Notas de transcrição:" (block 1082) is a paragraph where a transcriber's note would be `other`; the closing contents "ÍNDICE" (block 1068) is made a chapter, though its entries are `other`.
- **E3. Inline note references and page markers kept as words, not flagged.** Gutenberg 15532: 773 note references such as "Los ninos... que aprendan[44-5]" (sentence 829) and "--iTio ladron![71-3]" (sentence 1189), and 125 page markers of the printed edition such as `(p7)`, inside the stories. Rule N1 makes `44`, `5`, `p7` words that nobody reads, and `markup_left` does not fire for them. A page marker on a line of its own also turns the paragraph above it into verse: block 107 is the verse block `--iEstas en poder de Parron!` / `(p7)`; 57 of the 116 verse blocks of the stories hold a page marker.
- **E4. Story titles with a page marker are not headings.** Gutenberg 15532: "LA BUENAVENTURA (p1)" and the eight other story titles are paragraphs, so the stories' own chapters (`I`, `II`, ...) are level 2 under one chapter "NOVELAS CORTAS", and the English notes, exercises and vocabulary of this school edition end up as level-2 chapters inside the author's closing "EPILOGO.--DEDICATORIA" (chapter 62). `headings_not_chapters` and `repeated_title` do flag the edition.
- **E5. Scenes of a play are not chapters.** Gutenberg 1513: "SCENE I. A public place." is a paragraph; only acts are chapters. `contents_unmatched` flags it.
- **E6. Part headings of a poetry book are not chapters.** Gutenberg 38594: `FIRST POEMS`, `THE BOOK OF PICTURES`, `THE BOOK OF HOURS` are headings; every poem is a level-1 chapter beside them. No sign fires.
- **E7. A source that is not a Gutenberg file cannot be read at all.** The Archive's OCR text fails at the first step. This is the importer as designed (`source.kind` is only `gutenberg-txt`), recorded here because the catalog links such texts for 4,594 recordings (archive.org and www.archive.org).

### Fetch

- **F1. A 7-bit file is preferred to the 8-bit one.** `fetch text` tries `<n>-0.txt`, `<n>.txt`, `<n>-8.txt` in that order. For Gutenberg 15532 the mirror has no `-0` file, and `15532.txt` (declared ASCII) is a transliteration of `15532-8.txt` (Latin-1), which the mirror also has: accents and `ñ` are gone ("EL ANO EN SPITZBERG"), and `¡` and `¿` became `i` and `?` ("iEntonces", "iVIVA EL PAPA!"). Rule N1 drops accents anyway, so most words still compare, but `iEntonces` is the word `ientonces`, and the displayed text is wrong. Expected: for a book whose language is not English, or always, prefer `-8.txt` to the plain file when there is no `-0.txt`; that changes which bytes are imported, so it changes editions. For Gutenberg 31347 there was no plain file and `-8` was taken.

### Matcher

- **M2. LibriVox notices are recognised in English only.** 14431 (Portuguese) and 1484 (Spanish): every notice and every "end of section" is audio without text of kind `other`, and no skip is proposed. Examples, as the recogniser heard them: "este é uma gravação librevox, todas as gravações librevox estão em domínio público, para mais informações ou para ser um voluntário por favor visite librivox.org"; "Capítulo 1 de la buena aventura, por Pedro Antonio de Larkon, leído para Libri Box.org por Karen Savage, en septiembre del 2007"; "fin del capítulo 9. fin de la corneta de llaves". Expected: the notice in each LibriVox language, or at least the words `librivox` and the language's "end of" phrase, recognised as `notice` and `closing`.
- **M3. A section announcement and a reader's farewell refuse a recording.** 11738: file 01 (95 s) is `partly_matched` because of the 9.6-second announcement "Section 1 of poems by Rainer Maria Rilke, translated by Jessie Lemont, 1862 to 1947" (kind `other`, 19 of 123 recognised words); file 08 because of 32 s after "End of Section 8", in which the reader closes the book and thanks the listener and her proof-listener ("End of poems by ... Hello, this is Eva Davis, and thank you for listening to my recording ..."). Neither is book text, yet the recording is refused. The same announcement in the longer files does no harm. Expected: the announcement before the notice and the reader's words after the closing counted as LibriVox matter, not as unpaired speech.
- **M4. A long verse sentence whose first lines the recogniser lost is not placed.** 243 with Gutenberg 1513, sentence 2242 (seven lines, "Day, night, hour, ride, time, work, play, ..."): neither A nor C places it; 31.2 s of reading at 2,508.5 s in act 3 have no highlight. The recogniser heard "parentage, a fair domain, youthful and nobly trained, stuffed as they say with honorable parts, ...", which is the end of that sentence.

### Method C

- **C1. Many sentences placed with confidence near 0 where the text differs from the reading.** 243: 79 sentences with `conf` below 0.05 kept as placed and `aligned`, among them "ROMEO, son to Montague." at 27.8 s and "BENVOLIO, nephew to Montague, and friend to Romeo." at 30.6 s, both with confidence 0.0, where the reader is reading another edition's cast list. A phone would light them. In *Call of the Wild* there are 7 such sentences, in the poems none.
- **C2. Each sentence taken out is a check item.** 243: 78 sentences taken out (most of them cast-list lines and speaker names not read), so the check has 76 `removed` items and 956 s of audio to play for 3.03 h. Not a fault of the aligner, but the listening alone is 5.3 minutes per hour of audio, nearly twice the 3 minutes per hour the rule allows for the whole check.

### Normalisation (rule N1)

Rule N1 handles accents as written: `êsse`, `esse`, `año`, `ano` compare equal, and so would German `ü` and `u`. What it does not handle, and the tools do not claim to:

- `ß` is its own letter: `daß` and `dass`, `Straße` and `Strasse` are different words. A German Gutenberg text in the old spelling (`daß`) against a recogniser that writes `dass` loses those words. Not measured here (no German book was run).
- Old spellings (Portuguese of 1913: `tam` for "tão", `emquanto`, `quási`, `cousas`, `dum`) and abbreviations said in full (`D.` said "Dom", 135 times in one story) are different words. The matcher still found the story; the aligner would need them in its spoken form.

### Other

- `exploration run` ran the commands after a failed `prepare` anyway (they then failed too, harmlessly), and the first chain of runs, joined with `&&`, stopped after the play's failure; the poetry and many-reader runs were then started on their own. The play's second attempt was run by hand with the commands listed under "Redoing it".

## What each kind would need

- **Play.** An edition the importer reads (E1, or a rule for picking the improved edition a file names); scenes as chapters (E5); and a decision about speaker names and stage directions. A solo reader reads them, as here; a cast does not read the names. The importer could mark a speaker's name as a sentence of its own kind, so the matcher and the aligner neither need it nor count it as missing, and the check does not play each one (C2). The cast list should be treated like a contents table. The catalog's Plays genre is not enough to find plays (the *Importance of Being Earnest* is tagged fiction), and most plays are cast recordings, which this one is not.
- **Poetry collection.** LibriVox's section announcements and the reader's own closing words recognised as such (M3), so a file of one short poem is not refused for its announcement. A highlight unit for verse: a sentence is often a whole stanza (up to 50 s here), so a reader would want lines lit; that needs line boundaries in the edition (they are already line breaks inside verse blocks) and a timing per line. Part headings as chapters (E6).
- **Many-reader novel.** Nothing more than the first product, for a recording like this one, in which each file has one reader. A recording in which readers change inside a file (dramatic readings) was not tried. Dialect spelt in the text is a limit of matching, not of the many readers.
- **Portuguese, German or Spanish.** For the matcher: the notices in each language (M2). For the text: the 8-bit file, not the 7-bit transliteration (F1); section words in the language (E2); note references removed (E3). For normalisation: a stated rule for `ß` (a new rule N1, so a new importer version) and, if wanted, lists of old spellings per language. For **method C**: an acoustic model for the language (a CTC model fine-tuned on Portuguese or Spanish, or a multilingual one such as MMS with the text romanised to its alphabet), its own pinned revision and checksums; a spoken form of numbers and abbreviations in that language (`D.` "Dom", `Sr.` "señor", `1857` in words); and the confidence and drop thresholds tuned again on that model, since they were set on English. Method A and B ran and were accepted on both recordings with the tiny model, so the first pass is not what is missing.
- **Only an Internet Archive scan.** A second source kind: an importer for OCR text that removes page numbers, running heads (misread differently on each page) and the Archive's own lines, joins words broken at line ends (`¬`), finds chapters without a Gutenberg layout, and keeps the book's own spellings; perhaps from the Archive's `_djvu.xml`, which has the page structure, rather than the plain text. A check of the OCR's quality before anything is matched to it. A way to know that no Gutenberg text exists, which the catalog cannot give. And a rights reading of its own: an Archive scan is not under Project Gutenberg's terms.

## Time and requests

- **Audio**: 40 files, 369 MB, 12.8 hours (243: 3.03 h, 11738: 1.37 h, 158: 3.40 h, 14431: 1.41 h, 1484: 3.61 h), each checked against the Archive's size, SHA-1 and MD5. Nothing was fetched in part.
- **Recognition**, on the processor, at most 4 threads each and at most two at once, on a machine shared with other work (so the times are high): tiny-phone 357 to 1,197 s per recording, 4,013 s for 12.8 h (about 310 s per audio hour); base-phone-tokens 1,093 s for 1.41 h and 2,116 s for 3.61 h (about 640 s per audio hour). Method C's alignment on the GPU: 114 s (1.37 h), 292 s (3.40 h), 303 s (3.03 h).
- **Requests**, one at a time: `librivox.org` 5 (one record per recording fetched); `archive.org` 6 metadata requests (5 recordings and the one scan lookup), 40 audio downloads through `www.archive.org`, and the OCR text; `mirrors.xmission.com` 10 for six texts (4 answered 404 before the file that exists), and one listing of the folder of 15532 to see which files it has (F1). Nothing was asked of gutenberg.org. The User-Agent was `libretto-phase0/0.1`.
- **Nothing of the test set was touched.** No recording, text or recognition of the ten test works or the next ten was fetched, read or made; the folders added under `data/recordings/` are 243, 11738, 158, 14431 and 1484, and under `data/texts/` 1777, 1513, 38594, 215, 31347 and 15532.

## What was not measured

- **Nobody listened.** No sentence start, file boundary, skip or "not read" was checked against the audio. "Placed" is the tools' word, and a sentence can be placed at the wrong time. The only reading done was of the recogniser's words against the text at the times the tools gave, for a few sentences per recording, as in the screening survey.
- The evidence measures are not accuracy. The speech-onset share says how many sentence starts fall within 0.2 s of a start of sound after a pause, beside the share for evenly spaced times; agreement between two timings says they agree, not that either is right.
- One recording per kind. Nothing here says how often a play, a poem, a Portuguese or Spanish book or a scan would work; each is one example, chosen as the most downloaded of its kind under the rule.
- No German book was run: the German-or-Spanish kind ranked a Spanish book first. What German would do to the normalisation (`ß`, old spellings) is said from the rule, not from a run.
- Method C was not run on the Portuguese or Spanish recording, and no recognition was run on the scan's audio.
- Whether Project Gutenberg has a text of *Gentlemen Prefer Blondes* was not checked.

## Redoing it

```sh
cd tools
export JAVA_HOME=$HOME/.local/share/distillpod-tools/jdk-17.0.21+9
export LIBRETTO_DATA=/path/to/the/shared/data            # holding catalog/2026-11-30, models/, build/
python -m libretto_tools.exploration select --catalog 2026-11-30     # exploration.json; the Archive answer is kept
python -m libretto_tools.exploration markdown --catalog 2026-11-30   # the tables of the rule above
python -m libretto_tools.exploration commands --catalog 2026-11-30   # what is run on each
python -m libretto_tools.exploration run play --catalog 2026-11-30   # and poetry, many_readers, portuguese, german_spanish
python -m libretto_tools.exploration scan-text --catalog 2026-11-30
# the play's second attempt, on the edition its linked file names (below):
python -m libretto_tools.prepare 243 --config tiny-phone --method C --gutenberg-id 1513
python -m libretto_tools.prepare 243 --config tiny-phone --method A --gutenberg-id 1513
```

A rerun with the same tools makes no request: the recordings, texts, the OCR text and the Archive's answer are reused.
