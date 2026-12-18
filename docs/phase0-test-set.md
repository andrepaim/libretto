# Phase 0 test set

> **Research archive.** This selection was fixed for a planned evaluation. The ten-work listening test did not run. See the [documentation index](README.md) for current guides.

The ten works the Phase 0 decision is made on (proposal, section 11, "Books"), chosen by a written rule from a dated copy of the LibriVox catalog before any of them was opened. Ranks 1 to 6 are the test and ranks 7 to 10 the reserve. Nothing but catalog metadata was read to make this list: no audio, no text and no recognition of any candidate.

The rule below is version 1 as implemented by `libretto_tools.testset`. **The owner confirmed it and the ten works on 1 December 2026**, with the plain reading of every open choice listed at the end, before the test set was opened. Until then the owner could change one of those choices. The test itself was not run: the owner ended Phase 0 without it the same day (proposal, section 11, "How it ended"), and the ten works remain unopened. Changing a choice and rerunning the command on the same copy gives the new list; the section "Open choices" says what each one changes.

## The catalog copy

| | |
|---|---|
| Date | 2026-11-30 (`data/catalog/2026-11-30/`, not committed) |
| SHA-256 of `manifest.json` | `82360350924e566e8057b7142621e1c9f375e41b66354c608635b8b42d33355d` |
| LibriVox catalog | 22,530 recordings, in 226 requests of 100 with `extended=1`, 213 MB, sent between 18:53:05 and 19:30:20 UTC |
| Download counts | 21,985 items of the Internet Archive's `librivoxaudio` collection, read at 19:33:26 UTC in 3 scrape requests |
| Recordings with no count | 597, whose Archive item is not in the collection; they cannot be ranked (condition 8) |

`python -m libretto_tools.catalog summary --date 2026-11-30` checks every file of the copy against the manifest and prints these figures.

The copy was meant to pause 5 seconds between requests. It did not: the pause was counted from the arrival of the headers, and each answer took 6 to 10 seconds to stream, so the requests followed one another with no gap (one at a time, never in parallel). This is fixed in `catalog` for later copies; it does not change what the copy holds. A first run was stopped after three pages when the service answered HTTP 525 twice; those error answers were not recorded because the process was stopped.

## The rule

Every recording of the copy goes through these conditions in order. A recording leaves at the first one it fails, and that condition is recorded as the reason.

1. **English.** The catalog's `language` is exactly `English`.
2. **A Project Gutenberg book link.** `url_text_source` is on `gutenberg.org` or its former name `gutenberg.net` (any subdomain), and a book number can be read from its path: `/ebooks/N`, `/etext/N`, `/files/N/`, `/cache/epub/N/`, `/dirs/.../N/`, or the mirrors' directory form `/d/d/.../N/` where the directories spell every digit of N but the last. Project Gutenberg Australia, Projekt-Gutenberg (German), Gutenberg Canada and links to a Gutenberg author page, search or numberless file do not count: they are other projects, or name no book the mirrors carry.
3. **One reader.** Every section of the recording lists exactly one reader, and it is the same reader (by LibriVox reader id) in all of them. A recording with no sections, or with a section that lists no reader, fails. The catalog service has no project-type field (the website's search knows "solo" and "group", the service does not return it), so the section readers are what "one reader according to the catalog" means.
4. **Prose.** None of the recording's genres is a poetry or drama genre, and it has at least one genre. Genres are compared by their LibriVox id, because names repeat in the tree ("Plays > Romance" is not the fiction genre "Romance"). Poetry: 25 Poetry, 43 Children's Fiction > Poetry, 62 to 71 (the subgenres of Poetry, among them 71 Multi-version weekly and fortnightly poetry). Drama: 7 Dramatic Readings, 24 Plays, 57 Comedy, 58 Drama, 59 Romance, 60 Satire, 61 Tragedy (the subgenres of Plays). The tree is the one LibriVox's advanced search lists.
5. **Not credited to Various.** No author is the catalog's pseudo-author "Various". A collection of several authors has no single author to count once.
6. **At most 8 hours.** `totaltimesecs` is at most 28,800.
7. **Not an opened work.** Its Gutenberg number is not 40745, 36034, 11, 84, 98, 1342 or 1661, and it is not by the author of one of those works with a title that contains one of that work's titles, compared as rule-N1 words. The titles are the books' own (*Alice's Adventures in Wonderland* or *Alice in Wonderland*, *Frankenstein*, *A Tale of Two Cities*, *Pride and Prejudice*, *The Adventures of Sherlock Holmes*, and for Dostoevsky *Short Stories*, *White Nights and Other Stories*, *An Honest Thief and Other Stories*) and every story in the three collections (the twelve Sherlock Holmes adventures; *White Nights*, *Notes from Underground*, *A Faint Heart*, *A Christmas Tree and a Wedding*, *Polzunkov*, *A Little Hero*, *Mr. Prohartchin*, *An Honest Thief*, *A Novel in Nine Letters*, *An Unpleasant Predicament*, *Another Man's Wife*, *The Heavenly Christmas Tree*, *The Peasant Marey*, *The Crocodile*, *Bobok*, *The Dream of a Ridiculous Man*). The author is matched on the last name: `Dosto...` (any spelling), Carroll, Shelley, Dickens, Austen, Doyle. The full list is `OPENED_WORKS` in the module.
8. **Has an Archive download count.** The recording's Internet Archive identifier (from `url_iarchive`, or the audio links when that is empty) is among the items of the `librivoxaudio` collection in the copy.

The recordings left are taken in order of Internet Archive downloads, most first; equal counts go by the lower LibriVox id. A recording is taken unless one of its authors already has a recording taken. Two author entries are the same author when they have the same LibriVox author id, or the same first and last name as rule-N1 words and the same birth and death years as the catalog gives them (the catalog has two poets called James Thomson). A recording with several authors is taken only if none of them is taken yet, and then counts for each of them. The first ten taken are the list; the next ten are recorded as the ones that just missed.

Only the recordings of the opened works are left out, not their authors: Dickens, Austen, Doyle and the others can still appear with another work.

## The ten works

Ranks 1 to 6 are the test, 7 to 10 the reserve, in this order. Downloads are the Archive's all-time count for the recording's item, as read on the date above. Length is the catalog's `totaltimesecs`, in hours and minutes. Below the ten are the next ten, the ones that just missed.

| Rank | Role | LibriVox | Title | Author | Reader | Length | Downloads | Gutenberg |
|---|---|---|---|---|---|---|---|---|
| 1 | test | 119 | Art of War | Sun Tzu 孙武 (tr. Lionel Giles) | Moira Fogarty | 1:12 | 24,492,504 | 17405 |
| 2 | test | 448 | Adventures of Tom Sawyer | Mark Twain | John Greenman | 6:46 | 18,394,430 | 74 |
| 3 | test | 1557 | Treasure Island (version 2) | Robert Louis Stevenson | Adrian Praetzellis | 7:32 | 4,945,453 | 120 |
| 4 | test | 767 | Anthem | Ayn Rand | Chere Theriot | 2:11 | 3,796,211 | 1250 |
| 5 | test | 426 | Invisible Man | H. G. Wells | Alex Foster | 4:54 | 3,643,889 | 5230 |
| 6 | test | 332 | Wonderful Wizard of Oz | L. Frank Baum | J. Hall | 3:44 | 3,531,809 | 55 |
| 7 | reserve | 819 | English Fairy Tales | Joseph Jacobs | Joy Chan | 5:35 | 3,454,034 | 7439 |
| 8 | reserve | 599 | Railway Children | E. Nesbit | Karen Savage | 5:01 | 3,212,118 | 1874 |
| 9 | reserve | 64 | Heart of Darkness | Joseph Conrad | Kristin LeMoine | 4:10 | 3,132,062 | 219 |
| 10 | reserve | 2694 | Secret Garden (version 2) | Frances Hodgson Burnett | Karen Savage | 6:57 | 2,770,040 | 113 |
| | | | *the next ten* | | | | | |
| 11 | next | 1435 | Love and Freindship | Jane Austen | Cori Samuel | 1:09 | 2,478,318 | 1212 |
| 12 | next | 1968 | As a Man Thinketh | James Allen | Mark Cawley | 0:54 | 2,333,446 | 4507 |
| 13 | next | 242 | Reluctant Dragon | Kenneth Grahame | Mark F. Smith | 0:56 | 2,244,670 | 270 |
| 14 | next | 123 | Amateur Cracksman | E. W. Hornung | Kristin Hughes (1974-2021) | 5:25 | 2,228,406 | 706 |
| 15 | next | 1143 | Autobiography of Benjamin Franklin | Benjamin Franklin | Gary Gilberd | 7:30 | 2,020,296 | 20203 |
| 16 | next | 382 | Gods of Mars | Edgar Rice Burroughs | JD Weber | 7:41 | 1,983,372 | 64 |
| 17 | next | 5567 | Girl on the Boat | P. G. Wodehouse | Kara Shallenberg (1969-2023) | 7:12 | 1,838,350 | 20717 |
| 18 | next | 1730 | Power of Concentration | William Walker Atkinson | Audio Andrea | 4:13 | 1,791,870 | 1570 |
| 19 | next | 3067 | First Love | Ivan Turgenev (tr. Constance Garnett) | Martin Geeson | 3:03 | 1,710,517 | 9911 |
| 20 | next | 884 | Story of My Life | Helen Keller | Maria | 3:51 | 1,680,437 | 2397 |

## How many recordings each condition leaves

| Condition | Recordings left |
|---|---|
| in the catalog copy | 22,530 |
| English | 19,683 |
| Project Gutenberg book link | 11,675 |
| one reader | 6,034 |
| prose | 5,714 |
| not credited to Various | 5,691 |
| at most 8 hours | 4,012 |
| not an opened work | 3,994 |
| has an Archive download count | 3,889 |

The survey group of the proposal (English, a Gutenberg book link, one reader) is the 6,034 left after the third condition.

## Why each recording above them was passed over

Every recording of the copy with more downloads than rank 20 that was not taken, with the first condition it fails. A recording can fail several; only the first is given. "Place" is its place among all 21,933 recordings of the copy that have a download count.

| Place in downloads | LibriVox | Title | Author | Downloads | Passed over because |
|---|---|---|---|---|---|
| 2 | 200 | Alice's Adventures in Wonderland | Lewis Carroll | 24,136,567 | more than one reader |
| 4 | 314 | Adventures of Sherlock Holmes | Sir Arthur Conan Doyle | 17,681,423 | more than one reader |
| 5 | 753 | Moby Dick, or the Whale | Herman Melville | 12,557,097 | longer than 8 hours |
| 6 | 59 | Adventures of Huckleberry Finn | Mark Twain | 11,642,010 | longer than 8 hours |
| 7 | 253 | Pride and Prejudice | Jane Austen | 10,327,224 | more than one reader |
| 8 | 271 | Dracula | Bram Stoker | 9,610,788 | more than one reader |
| 9 | 4469 | Adventures of Sherlock Holmes (version 3) | Sir Arthur Conan Doyle | 8,768,752 | longer than 8 hours |
| 10 | 47 | Count of Monte Cristo | Alexandre Dumas | 7,947,719 | more than one reader |
| 11 | 1480 | Pride and Prejudice (version 3) | Jane Austen | 7,375,287 | longer than 8 hours |
| 12 | 816 | Peter Pan | J. M. Barrie | 6,861,402 | more than one reader |
| 13 | 56 | Secret Garden | Frances Hodgson Burnett | 6,762,869 | longer than 8 hours |
| 14 | 254 | Pride and Prejudice (version 2) | Jane Austen | 6,271,694 | longer than 8 hours |
| 15 | 65 | Odyssey | Homer | 6,143,852 | more than one reader |
| 16 | 375 | Grimms' Fairy Tales | Jacob & Wilhelm Grimm | 5,637,041 | more than one reader |
| 17 | 7648 | 1891 Collection | Various | 5,539,302 | no Project Gutenberg book link |
| 18 | 4023 | Pride and Prejudice (version 4) | Jane Austen | 5,492,377 | longer than 8 hours |
| 19 | 4139 | Alice's Adventures in Wonderland (version 2) | Lewis Carroll | 5,375,382 | an opened work |
| 20 | 75 | Uncle Tom's Cabin | Harriet Beecher Stowe | 5,127,003 | longer than 8 hours |
| 21 | 510 | Tale of Two Cities | Charles Dickens | 5,089,378 | more than one reader |
| 22 | 4135 | Adventures of Sherlock Holmes (version 2) | Sir Arthur Conan Doyle | 5,089,102 | longer than 8 hours |
| 23 | 351 | Adventures of Pinocchio | Carlo Collodi | 4,966,543 | more than one reader |
| 25 | 86 | Emma | Jane Austen | 4,903,000 | longer than 8 hours |
| 26 | 1135 | Adventures of Huckleberry Finn (version 2) | Mark Twain | 4,838,249 | longer than 8 hours |
| 27 | 804 | Memoirs of Sherlock Holmes | Sir Arthur Conan Doyle | 4,827,432 | more than one reader |
| 28 | 353 | Aesop's Fables, Volume 01 (Fables 1-25) | Aesop | 4,753,697 | more than one reader |
| 29 | 7883 | Andersen's Fairy Tales (Version 2) | Hans Christian Andersen | 4,712,343 | more than one reader |
| 30 | 2192 | Jane Eyre (version 2) | Charlotte Brontë | 4,651,369 | longer than 8 hours |
| 31 | 418 | Swiss Family Robinson | Johann David Wyss; Johann Rudolf Wyss | 4,352,437 | longer than 8 hours |
| 32 | 144 | Andersen's Fairy Tales | Hans Christian Andersen | 4,271,964 | more than one reader |
| 33 | 1209 | Return of Sherlock Holmes | Sir Arthur Conan Doyle | 4,223,496 | more than one reader |
| 34 | 2591 | Great Expectations | Charles Dickens | 3,981,491 | longer than 8 hours |
| 35 | 696 | Robinson Crusoe | Daniel Defoe | 3,974,629 | longer than 8 hours |
| 36 | 3442 | Game of Life and How to Play It | Florence Scovel Shinn | 3,875,087 | no Project Gutenberg book link |
| 37 | 53 | Bleak House | Charles Dickens | 3,827,180 | longer than 8 hours |
| 39 | 1168 | Anne of Green Gables (version 3) | Lucy Maud Montgomery | 3,691,651 | longer than 8 hours |
| 40 | 243 | Romeo and Juliet | William Shakespeare | 3,672,303 | not prose: drama |
| 42 | 6103 | Grimms' Fairy Tales (version 2) | Jacob & Wilhelm Grimm | 3,628,167 | longer than 8 hours |
| 43 | 549 | Walden | Henry David Thoreau | 3,592,505 | longer than 8 hours |
| 44 | 5618 | Time Machine (Version 3) | H. G. Wells | 3,568,233 | author already taken by 426 |
| 46 | 133 | Jane Eyre | Charlotte Brontë | 3,522,961 | more than one reader |
| 47 | 567 | Don Quijote 1 | Miguel de Cervantes Saavedra | 3,477,023 | not English |
| 48 | 73 | Fábulas de Esopo, Vol. 1 | Aesop | 3,476,574 | not English |
| 50 | 146 | Anne of Green Gables | Lucy Maud Montgomery | 3,445,019 | more than one reader |
| 51 | 54 | Penguin Island | Anatole France | 3,376,412 | longer than 8 hours |
| 52 | 152 | Beyond Good and Evil | Friedrich Nietzsche | 3,299,331 | more than one reader |
| 53 | 2026 | Romeo and Juliet (version 3) | William Shakespeare | 3,280,770 | not prose: drama |
| 54 | 2469 | 1601: Conversation, as it was by the Social Fireside, in the Time of the Tudors | Mark Twain | 3,228,096 | more than one reader |
| 56 | 67 | Divine Comedy | Dante Alighieri | 3,153,090 | more than one reader |
| 57 | 381 | Frankenstein, or The Modern Prometheus | Mary Wollstonecraft Shelley | 3,143,278 | more than one reader |
| 59 | 9481 | Adventures of Sherlock Holmes (version 4) | Sir Arthur Conan Doyle | 3,130,981 | longer than 8 hours |
| 60 | 52 | Letters of Two Brides | Honoré de Balzac | 3,121,531 | more than one reader |
| 61 | 8103 | Beowulf (version 2) | Unknown | 2,985,022 | not prose: poetry |
| 62 | 6569 | Your Invisible Power | Genevieve Behrend | 2,938,601 | no Project Gutenberg book link |
| 63 | 1179 | Alexander the Great | Jacob Abbott | 2,884,830 | no Project Gutenberg book link |
| 65 | 6121 | City at World's End | Edmond Hamilton | 2,730,107 | no Project Gutenberg book link |
| 66 | 544 | King Solomon's Mines | H. Rider Haggard | 2,678,434 | longer than 8 hours |
| 67 | 7693 | LibriVox 8th Anniversary Collection | Various | 2,659,060 | not English |
| 68 | 6697 | Count of Monte Cristo (version 3) | Alexandre Dumas | 2,596,772 | longer than 8 hours |
| 69 | 6547 | 12 Creepy Tales | Edgar Allan Poe | 2,559,558 | more than one reader |
| 70 | 4091 | Dracula (version 2 dramatic reading) | Bram Stoker | 2,540,593 | more than one reader |
| 71 | 925 | Tales of Terror and Mystery | Sir Arthur Conan Doyle | 2,533,094 | more than one reader |
| 72 | 261 | Ghost Story Collection 001 | Various | 2,527,813 | no Project Gutenberg book link |
| 73 | 151 | Beowulf | Unknown | 2,523,721 | more than one reader |
| 74 | 5587 | $30,000 Bequest and Other Stories (Version 2) | Mark Twain | 2,518,501 | longer than 8 hours |
| 75 | 158 | Call of the Wild | Jack London | 2,479,065 | more than one reader |
| 77 | 1445 | Little Princess (version 2) | Frances Hodgson Burnett | 2,439,113 | author already taken by 2694 |
| 78 | 894 | Misérables, Volume 1 | Victor Hugo | 2,392,244 | more than one reader |
| 80 | 368 | Prince | Niccolò Machiavelli | 2,310,948 | more than one reader |
| 82 | 376 | Fanny Hill: Memoirs of a Woman of Pleasure | John Cleland | 2,237,738 | no Project Gutenberg book link |
| 84 | 1775 | 2 B R 0 2 B (Dramatic Reading) | Kurt Vonnegut, Jr. | 2,226,435 | more than one reader |
| 85 | 1184 | Art of War (version 2) | Sun Tzu 孙武 | 2,214,165 | author already taken by 119 |
| 86 | 2637 | Sense and Sensibility (version 3) | Jane Austen | 2,186,077 | longer than 8 hours |
| 87 | 4511 | Alice's Adventures in Wonderland (Dramatic Reading) | Lewis Carroll | 2,154,115 | more than one reader |
| 88 | 783 | Mysterious Island | Jules Verne | 2,096,523 | longer than 8 hours |
| 89 | 142 | American Indian Fairy Tales | William Trowbridge Larned; Henry R. Schoolcraft | 2,036,295 | no Project Gutenberg book link |
| 91 | 620 | Sense and Sensibility | Jane Austen | 2,019,112 | more than one reader |
| 92 | 89 | Fábulas de Esopo, Vol. 2 | Aesop | 2,005,605 | not English |
| 94 | 3582 | Science of Getting Rich | Wallace D. Wattles | 1,964,107 | no Project Gutenberg book link |
| 95 | 90 | Importance of Being Earnest | Oscar Wilde | 1,951,328 | more than one reader |
| 96 | 2994 | Wuthering Heights (Version 2) | Emily Brontë | 1,950,613 | longer than 8 hours |
| 97 | 552 | War of the Worlds (version 2) | H. G. Wells | 1,947,555 | author already taken by 426 |
| 98 | 900 | Alice's Adventures in Wonderland (version 3) | Lewis Carroll | 1,861,657 | an opened work |
| 99 | 693 | Gulliver's Travels | Jonathan Swift | 1,852,452 | longer than 8 hours |
| 100 | 9557 | Memoirs of Sherlock Holmes (Version 3) | Sir Arthur Conan Doyle | 1,841,695 | longer than 8 hours |
| 102 | 628 | Little Women | Louisa May Alcott | 1,812,295 | more than one reader |
| 103 | 6831 | Day With Great Poets | May Gillington Byron | 1,794,701 | no Project Gutenberg book link |
| 104 | 449 | Treasure Island | Robert Louis Stevenson | 1,793,019 | more than one reader |
| 105 | 7545 | Adventures of Tom Sawyer (Dramatic Reading) | Mark Twain | 1,792,888 | more than one reader |
| 106 | 205 | Princess of Mars | Edgar Rice Burroughs | 1,792,556 | more than one reader |
| 108 | 578 | Oliver Twist | Charles Dickens | 1,786,966 | more than one reader |
| 109 | 120 | Three Musketeers | Alexandre Dumas | 1,775,009 | more than one reader |
| 111 | 829 | Five Sci-Fi Short Stories by H. Beam Piper | H. Beam Piper | 1,710,248 | no Project Gutenberg book link |

## Open choices

The words of the proposal's rule leave these choices. The plain reading is the one fixed above; each line says what the other reading would do to the ten, from a rerun of the rule on the same copy with that one choice changed (`testset.json`, `choices`). A choice that removes one of the first six moves every later work up by one, so the first reserve work (English Fairy Tales) joins the test.

- **nonfiction** (fixed: included; alternative: excluded). Non-fiction is prose. Alternative: leave out a recording with a non-fiction genre and no fiction genre. The alternative lets in 1435 *Love and Freindship* and keeps out 119 *Art of War*.
- **translations** (fixed: included; alternative: excluded). A translation into English is English prose. Alternative: leave out a recording that lists a translator. The alternative lets in 1435 *Love and Freindship* and keeps out 119 *Art of War*.
- **collections** (fixed: included; alternative: excluded). A collection of stories, tales or essays by one author is one work. Alternative: leave out a recording with a short-story, fairy-tale, short-works or essay genre (COLLECTION_GENRES). The alternative lets in 1435 *Love and Freindship* and keeps out 819 *English Fairy Tales*.
- **children** (fixed: included; alternative: excluded). Children's fiction is prose. Alternative: leave out a recording with a Children's Fiction genre. The alternative lets in 1435 *Love and Freindship*, 1968 *As a Man Thinketh*, 123 *Amateur Cracksman*, 1143 *Autobiography of Benjamin Franklin*, 382 *Gods of Mars*, 5567 *Girl on the Boat* and keeps out 448 *Adventures of Tom Sawyer*, 1557 *Treasure Island (version 2)*, 332 *Wonderful Wizard of Oz*, 819 *English Fairy Tales*, 599 *Railway Children*, 2694 *Secret Garden (version 2)*.
- **various** (fixed: excluded; alternative: one author). A recording credited to Various has no single author and is left out. Alternative: count Various as one author, so at most one such recording is taken. The alternative lets in nothing and keeps out nothing.
- **no_genre** (fixed: excluded; alternative: included). A recording with no genre is not known to be prose and is left out. Alternative: count it as prose. The alternative lets in nothing and keeps out nothing.
- **versions** (fixed: each recording; alternative: top recording of its work only). Each recording is judged on its own, so the second recording of a work can be taken when the first fails a condition (several readers, too long). Alternative: only the most-downloaded English recording of each work (same Gutenberg number, or same author and title once a version number is removed) can be taken. The alternative lets in 1435 *Love and Freindship* and keeps out 2694 *Secret Garden (version 2)*.
- **opened_parts** (fixed: excluded; alternative: included). A recording of one story from an opened collection (The Crocodile, The Speckled Band) is an opened work. Alternative: only recordings of the whole opened books are left out. The alternative lets in nothing and keeps out nothing.

Not choices, but worth the owner's eye before confirming:

- **Art of War** (rank 1) has 24.5 million downloads, far ahead of the rest, and is a translated military treatise of 72 minutes. It turns on two choices at once (non-fiction and translations).
- **Anthem** (rank 4): Ayn Rand died in 1982. The work is public domain in the USA and on Project Gutenberg, but not in Brazil or the EU (proposal, section 4, "Rights"). The test does not publish anything, so the rule does not look at rights.
- Two of the ten are read by the same reader (Karen Savage, ranks 8 and 10). The rule has no condition on readers. A "one per reader" condition would replace rank 10 with rank 11, *Love and Freindship*.
- Three of the six test works and six of the ten carry a Children's Fiction genre (by id: *Wonderful Wizard of Oz* is "Children's Fiction > General", *Railway Children* "Children's Fiction > Action & Adventure"). Leaving children's fiction out changes six of the ten (above).
- Two works of the ten are a second recording of their book (*Treasure Island* and *The Secret Garden*, version 2), taken because the first recording has several readers or is longer than 8 hours.
- One-reader recordings are judged from the catalog's section readers. A reader who is credited for every section but had help with an introduction, or a reader listed by a second account, would not be seen.
- The length limit uses the catalog's total. The sum of the section lengths is not checked against it.

## The screening survey

The group is every recording that passes conditions 1 to 3: 6,034 recordings. Left out of the draw: the 34 recordings of opened works in the group, the 50 most downloaded of the group, the twenty listed above (four of them are not among the 50: ranks 17 to 20), and every recording of the same work as any of these (same Gutenberg number, or same author and title once a version number is removed): 142 in all, leaving 5,892. The draw is 60 recordings, `random.Random("libretto-phase0-survey-2026-11-30").sample` of the sorted identifiers left, written to `data/testset/2026-11-30/survey.json`. Nothing has been fetched for them.

## Redoing it

```sh
cd tools
python -m libretto_tools.catalog summary --date 2026-11-30      # checks the copy
python -m libretto_tools.testset select --catalog 2026-11-30    # data/testset/2026-11-30/testset.json
python -m libretto_tools.testset markdown --catalog 2026-11-30  # the tables above
python -m libretto_tools.testset survey --catalog 2026-11-30    # data/testset/2026-11-30/survey.json
```

`--set choice=reading` (for example `--set translations=excluded`) takes the other reading of one of the open choices; the choices are named in the list above. The same copy always gives the same list. By hand: take the catalog pages of the copy, apply the conditions above to each record, sort what is left by the download count of its `url_iarchive` item, and walk down the list keeping one recording per author.
