# Libretto: proposal and plan

> **Historical proposal.** This document records plans, measurements, and decisions at the dates given. Some proposed features shipped in a different order. The app now supports downloadable editions, on-device transcripts, chapter and passage navigation, bookmarks, and a local character index. See the [current guides](README.md) for behavior and [release notes](releases/current.md) for the latest changes.

Proposal, revision 3, 30 November 2026. On 1 December 2026 the owner ended Phase 0 without running its test (what it did and did not show is under [Phase 0](#phase-0-feasibility-medium-to-large) in section 11) and approved the Phase 1 design. Phase 2's build, alpha 1, went onto the owner's phone on 2 December 2026. The owner started Phase 3, the AI companion, the same day, with the rest of the Phase 2 check running alongside it. Phase 3's build, alpha 2, went onto the phone that evening, and the owner started Phase 4, the catalog and full player.

This revision follows three rounds of review against the DistillPod code (commit `8b204f7`, version 0.39.0-alpha.1) and the speech library it pins (whisper.cpp `482279b`). What changed is listed in [appendix B](#appendix-b-what-changed-since-the-first-version). The owner's first decisions, made the same day, are recorded in [section 12](#12-decisions-for-the-owner).

## 1. Summary

Libretto is an Android app for free public-domain audiobooks where **you can read the book while you listen to it**. The audio comes from LibriVox. Where an edition has been prepared, the text is the real edition the narrator read from. Every other recording follows a transcript made from its own audio (the owner's decision of 1 December 2026). The sentence being spoken is highlighted, tapping a sentence moves the audio there, and you can switch between reading and listening without losing your place.

It is a sibling of DistillPod, in a separate repository with its own store listing. It reuses DistillPod's playback parts, downloader, ChatGPT connection and release tooling. The part that makes Libretto, matching one particular recording to one particular edition of the text, does not exist in DistillPod and is new work.

The primary audience, chosen by the owner, is people who like audiobooks and AI features. That makes the AI companion a main part of the product, not an extra.

The plan has three ideas:

1. **Measure first.** A feasibility phase with a fixed test, before any app code. Its rule decides whether read-along uses the real text of the book or, if that is not good enough, a transcript made from the audio.
2. **Prepared editions first.** The first releases only offer read-along for books matched ahead of time on a computer and checked. They contain no speech recognition at all. Matching on the phone, for the long tail of the catalog, is a later and separate decision with its own test.
3. **The distinguishing feature early.** The first build on a phone is one prepared book, read and listened to end to end. The catalog and search come after that.

What I need from the owner is listed in [section 12](#12-decisions-for-the-owner).

## 2. The product

### The promise

> Thousands of classic audiobooks, free, with an AI companion that knows where you are in the book. For a growing set of them, the book is open in front of you as it is read.

At launch the set with read-along is small: the recordings that have been prepared and checked. Every other recording plays as an audiobook. The AI companion needs to know the listener's place in the text, so how many books it works on depends on the same preparation, or on the coarser map described in section 7.

### Who it is for

1. **People who like audiobooks and AI features.** They listen first. They want a recap after a week away, an answer about a character, an old word explained, without the ending being given away.
2. **Readers of classics who switch between eyes and ears.** Listen on the walk, read on the sofa, keep one place in the book.
3. **Language learners.** Hearing a native reader while seeing the words is a known study method, and classic texts are full of words worth looking up. Portuguese speakers learning English are an obvious first group.
4. **People who follow better with text in front of them**, for focus or accessibility reasons.

The owner chose group 1 as the primary audience. The design is for them, and nothing should block the other three.

### One session, start to finish

1. Open the app and search "dostoevsky", or browse "Short reads under 2 hours".
2. Open *The Crocodile*. The book page shows two recordings, their readers and lengths. One of them carries the badge "Read-along ready".
3. Tap Play on that recording. Chapter one starts, and the reader view shows the text and follows the voice.
4. Put the phone in a pocket and keep listening. Later, open the app: the text is at the sentence being spoken.
5. Pause, read two pages by eye, tap a sentence: the audio continues from there.
6. A week later, tap "The story so far" for a recap that stops at the current place in the book.

### What it is not

- Not a store. There is nothing to buy and no accounts are required.
- Not a general e-book reader or a player for the user's own audio files (version 1).
- Not a text-to-speech app. Every voice is a human LibriVox volunteer.
- Not a summariser. The product is the full book. AI features support reading; they do not replace it.

## 3. What exists today

This is from store listings and web pages on 30 November 2026, not from using the apps. A hands-on look is part of Phase 0.

| Product | What it does | Gap Libretto fills |
|---|---|---|
| Audible "Read & Listen" | Synced text and audio | Both the e-book and the audiobook must be bought |
| HushBook (iPhone, Android) | Shows machine-generated text in sync with audiobook files | The text is a transcript, with a transcript's mistakes |
| "Librivox" for iOS | Lists a read-along mode for a collection of books | No Android version found; coverage unclear |
| LibriVox player apps on Android | Browse and play the catalog | Listening only, as far as I know; today's search returned no Android listing to confirm it |
| Storyteller (self-hosted) | Matches the user's own e-book and audiobook | Needs a server and the user's own files |
| Lectern (Android) | Reads e-books aloud with sentence highlighting | Synthetic voice, not human narration |

The Phase 0 desk check ([phase0-desk-checks.md](phase0-desk-checks.md), section 4) found this table incomplete. Mimesa, on Android, lists LibriVox recordings with "synced text highlighting", and HushBook can now follow a real e-book the user adds. Whether either shows the real text for the free catalog with no setup is not known from their listings. The hands-on look settles it.

Read-along is therefore **not new**. What appears to be open on Android is the combination: the free catalog, the real text, no setup, no ads, open source, and an AI companion that runs on the user's own ChatGPT account. If the hands-on look in Phase 0 finds an Android app that already does all of that well, the proposal should be reconsidered.

## 4. Where the books come from

### Audio: LibriVox

- LibriVox states that all its recordings are in the public domain in the USA and that anyone "may do whatever you like with our recordings", including selling them. Book summaries and cover art in its catalog are public domain too.
- It has a public catalog service that returns, per book: title, authors with birth and death years, translators, language, genres, total length, chapters with titles, lengths, readers and audio links, cover art, and a link to the text the reader used.
- The audio files are hosted by the Internet Archive, which also publishes a download count per recording. That count is a candidate popularity signal for ranking.
- The catalog service asks heavy users to be considerate and caps a request at 500 books.

Libretto streams and downloads the audio from the Internet Archive. It does not host copies.

### Text: Project Gutenberg

- For *The Crocodile* the catalog links to Project Gutenberg book 40745. Both LibriVox recordings of it point to the same text.
- Project Gutenberg's main site is for people, not programs: its policy says automated access can get an address blocked, and it directs programs to its mirrors and offline catalogs.
- The main site was down for maintenance while this was written. A mirror served the same book. Libretto must not depend on the main site.

### Rights

- "Public domain in the USA" does not mean public domain everywhere. A work whose author or translator died less than 70 years ago can still be protected in Brazil and the EU.
- The catalog gives death years for authors and lists translators, so the app can filter by country rule where the data exists. A death-year filter is a rule of thumb. It does not prove the status of one particular translation.
- A prepared edition that includes the book text is a copy of that text published at a public address, and so is a catalog with summaries and covers. The rights rule therefore has to be decided before the first of these files is published, which happens in Phase 4 for the catalog and Phase 5 for prepared editions, not at the Play release. Where the rights for a text are unresolved, the text is left out.
- Project Gutenberg's name is a trademark with its own terms. How Libretto credits the text source, and whether a cleaned copy of a text may be republished, must be checked against those terms in Phase 0. I could not read them today because the site was down.

## 5. What I measured

Measured on 30 November 2026 from the public catalog. Method is in [appendix A](#appendix-a-how-the-numbers-were-obtained).

| Question | Result |
|---|---|
| Recordings in the LibriVox catalog | Between 22,500 and 23,000 |
| Recordings whose text link points to Project Gutenberg | 57% of a 1,200-recording sample |
| Text link points to an Internet Archive scan | 20% |
| Text link points to another site | 14% |
| No text link | 9% |
| English | 89% of the sample |
| German, Spanish, French | 4%, 2.5%, 1.3% |
| Portuguese recordings | 107 in the Internet Archive collection |
| Median recording length | 4.8 hours |
| Recordings under 2 hours | 26% |
| Recordings over 10 hours | 18% |
| Median audio files per recording | 19 |
| Audio size at the standard 64 kbit/s | About 29 MB per hour, so about 140 MB for a median recording |

What these numbers do and do not say:

- **Roughly 13,000 recordings link to a Project Gutenberg text, by projection.** That is 57% of the catalog size. It counts recordings, not works, and a link is not proof that the linked text is the edition that was read. The sample is six blocks of 200 neighbouring catalog entries, not a random draw, so the 57% itself is rough. How many recordings can really have read-along is known only for recordings checked end to end.
- **The catalog is probably small enough to search on the phone, but that is not measured.** The first version estimated under 20 MB from about 800 bytes per recording. That figure covers the listing fields only. It leaves out chapters, readers, audio links and the search index. The real file is built and measured at the start of Phase 4.

Speech recognition speed, from DistillPod's own benchmark on a Galaxy S22 Ultra. This matters only for matching on the phone (Phase 6):

| Model | Time to process one hour of audio | A 15-minute chapter | Sampled peak process memory (PSS) |
|---|---|---|---|
| Tiny | 5.8 to 6.1 minutes, from two 90-second clips (one English, one Portuguese); 8.8 minutes in the one complete episode measured (11 minutes long) | 1.4 to 2.2 minutes | 447 to 473 MiB |
| Base | 13.5 to 15 minutes, from the same two clips | 3.4 to 3.8 minutes | 547 to 582 MiB |

The arithmetic says a chapter can be prepared faster than it is played. What has not been measured is a long Base run while audio is playing, with the screen locked and the phone on battery. The first chapter of a book also has no earlier chapter to hide its preparation behind.

## 6. The experience

Search and reader screens are taste-driven. They get mockups that the owner approves before any screen of the app is built (Phase 1).

### Find

- One search field over title, author and description, working offline and instantly.
- Filters: language, length, genre, "read-along ready".
- Shelves on the home screen: Continue, Read-along ready, Short reads under 2 hours, Popular, by author, by genre, by language.
- **One work, several recordings.** Many works have more than one recording. The book page groups them and shows reader, length and whether one person reads the whole book. Grouping is cautious: same work, same language, same translation. Read-along status belongs to a recording, not to the work.
- Ranking by Internet Archive download count, so well-loved recordings come first. Whether that count ranks well is checked when the catalog is built.

The LibriVox site's own search is not reused. Its catalog service looks up titles and authors and does not search descriptions, and the site cannot be embedded well in an app. Libretto searches its own copy of the catalog on the phone.

### Listen

Everything a book player needs: background playback, lock-screen controls, speed, sleep timer including "end of chapter", streaming or download per book, resume across chapters, and one progress line for the whole book.

- **Skip LibriVox intros.** Every chapter opens with a spoken notice. At first the app skips only ranges that were identified and checked when an edition was prepared. A range the app merely failed to match to the text is never skipped: it could be a passage the reader really spoke.

### Read

- A clean reader: chapters, font size, light and dark, the position remembered.
- Bookmarks and highlights with notes.
- Where a book has timings, tapping a sentence moves the audio there, and the audio moves the text.

### Read along

- The sentence being spoken is highlighted and the page follows.
- Scrolling away by hand stops the following until the reader asks for it again.
- Tap a sentence to play from there.
- Each recording says up front which experience it offers (section 7).

### AI companion (on the user's ChatGPT account)

This is a main feature for the primary audience. Listening and reading still work fully for someone who never signs in. With a connected ChatGPT account:

- **The story so far.** A recap up to the current place in the book.
- **Ask about the book.** Answers are built only from the part of the book before the current place.
- **Who is this?** Tap a character's name for who they are so far. Useful in Russian novels.
- **Explain this passage.** Old words, references, long sentences. Optionally in the user's language.

Because the true text is on the phone, these features do not need a transcript.

Asking the companion something while the book plays pauses the audio, and leaving the answer plays it again, unless the person pressed Play or Pause meanwhile (decided by the owner on 3 December 2026).

The limit is the current place, not the furthest place ever reached. Someone who goes back to chapter 2 to listen again gets a recap of chapters 1 and 2. Someone who jumps ahead has chosen to move the limit. These features need a known place in the text, so they are available when reading by eye, when the recording has timings, and from a transcript, where the place is the transcript up to the current time (section 7). They are off for a recording that has neither a text nor a transcript yet. Section 7 describes a coarser map that could bring them to many more recordings.

The promise has a limit that the app should state plainly. The app controls what text it sends. It cannot control what the model already knows, and the model has read most classics. "Built only from the part before your place" is the promise; "can never reveal the ending" is not.

Google Play requires a way to report an AI result from inside the app. Section 9 covers what that means for a project with no server.

## 7. How read-along works

### The unit is a recording paired with an edition

A timing only makes sense for one particular set of audio files and one particular text. Two recordings of the same work need two timings. Two translations of the same work are two different texts. Everything below is about one such pair.

### Matching text to audio

1. **Import the text.** Get the book from a mirror. Remove the Project Gutenberg header and licence. Keep two forms: the text as displayed, with its chapters and paragraphs, and a simplified form for matching (lower case, no punctuation), with a map from one to the other. Split into sentences. The importer has a version number, because a change to it changes every position.
2. **Recognise the speech** in each audio file, to get words with approximate times.
3. **Locate each audio file in the text.** Search for distinctive word sequences, compare the best candidate with the runner-up, and accept only a clear winner. One audio file can cover several chapters, part of a chapter, or text in a different order from the book.
4. **Line the words up** in order against the true words, allowing for recognition mistakes, words the reader added or left out, and restarts. Carry the times over to the true sentences. Record how sure the match is for each stretch.
5. **Mark what does not correspond**: audio with no text (the LibriVox notice, "end of chapter", a reader's remark) and text that was never read (a contents page, footnotes).
6. **Score the result.** Below a threshold, do not pretend: the recording does not get read-along.

Recognition mistakes matter much less here than in DistillPod. The transcript is never shown; it is only used to find where the known text is being spoken.

### What DistillPod's speech code gives, and what is missing

DistillPod's bridge returns phrases, each with a start time, an end time and its text. A phrase is whatever the recogniser grouped, typically a few seconds, and does not line up with sentences. That is enough for steps 2 and 3. Step 4 needs to know where inside a phrase a sentence starts, and there are three ways to get that. Phase 0 compares them on the same recordings:

| Method | How | Where it can run |
|---|---|---|
| A. Phrase times | Spread the words of a phrase evenly between its start and end | Phone and desktop, with today's bridge |
| B. Token times from the recogniser | Turn on the recogniser's timing for each token (a word or a piece of one), which the pinned library has but marks as experimental. The bridge must be extended to return it, the pieces joined into words, and the times carried across the two-minute windows the audio is processed in | Phone and desktop |
| C. Forced alignment | Give a purpose-built aligner the audio and the stretch of text found in step 3, and let it place every word. The tool is chosen and pinned while tuning; candidates include WhisperX and Montreal Forced Aligner. It must also be tested on text that does not belong to the audio, because an aligner will place any text it is given | Desktop, in this plan |

Method C is likely to be the most accurate, because it starts from the known text instead of guessing the words. It is what the Storyteller project moved to. Keeping it on the desktop is a choice of scope, and one more reason to start with prepared editions.

### Two ways to get the timings

| Route | How | Good for |
|---|---|---|
| **Prepared editions** | Matching is run ahead of time on a desktop with the best method available, checked, and published as a small static download | The most popular books: instant read-along, verified quality, no speech model and no processing on the phone |
| **On the phone** | The steps above run on the phone with method A or B, section by section, ahead of the listener | The long tail of the catalog |

I recommend building prepared editions first and treating the phone route as a separate decision (Phase 6). The first releases then do no speech recognition on the phone and contain no speech model and no native code. The feasibility question becomes "can it be done well on a desktop, at a checking cost one person can afford".

How many books can be prepared depends on that checking cost, which Phase 0 measures. At 3 minutes of human checking per hour of audio, a book of the median length (4.8 hours) costs about 15 minutes, and 200 books of that average length cost about 50 hours. The real figure for a chosen set of books comes from their summed lengths. "A few hundred books" is a hope until the cost has been measured.

### Checking a prepared edition

The checking procedure is a written checklist, fixed while tuning in Phase 0 and then used unchanged. It covers: the automatic validation report, listening to every proposed skip against the audio, listening at the start and end of every audio file, and spot checks inside the files the report marks as least sure. A recording gets "Read-along ready" only if every audio file that contains book text is matched. A recording that fails the checklist is rejected, not repaired by hand, unless the repair is itself a step on the checklist.

The cost that counts is all the human time, including time spent on recordings that end up rejected, divided by the hours of audio that were accepted.

### What a prepared edition contains

One file per recording-and-edition pair, never changed after it is published (a correction is a new version):

- Which recording it is for, and for each audio file: its size, its length, a checksum computed from the exact bytes the timings were made from, and the validator the server sent with those bytes (the ETag header, which names one version of a file), if it sent a strong one.
- Which text it is for: source address, checksum of the source file, importer version, and a checksum of the cleaned text.
- The text itself, cleaned, with its sentence boundaries, if the rights rule allows it (decision in section 12). The source and licence notices that had to be kept are recorded with it, even where the reader does not show them.
- The timing map: stretches of audio paired with stretches of text, plus the stretches on either side that have no partner.
- The checked skippable ranges.
- A format version and the version of the tool that made it.

The phone validates a file before using it (ranges in order and inside the audio, checksums present, format understood), installs it in one step and keeps the previous working version.

Timings and skips are applied only to audio whose identity is established:

- **Downloaded audio**: the file's checksum equals the one in the prepared edition.
- **Streamed audio**: only if the server gave a strong validator when the edition was prepared, and the app's requests, including requests for a part of the file, can be tied to that same validator. A first check found that the Internet Archive sends one and honours requests for part of a file. It appears to be built from the file's date and size, not its content, so it shows the file was not replaced, not that the bytes are identical. Phase 0 checks whether it is stable enough to rely on.
- **Otherwise**: the recording streams as audio only, and read-along starts once the file has been downloaded and checked. A 15-minute chapter is about 7 MB.

When a prepared edition does not carry its text, the phone fetches the text from a mirror and runs the importer. The edition is used only if the phone's importer version is the one the edition names and the cleaned text has the expected checksum. Otherwise the text and the audio are offered separately, without read-along.

The text importer is one piece of code, written in Kotlin without Android dependencies, used both by the preparation tools and by the phone. Otherwise the same book could split into different sentences in the two places. It does its own sentence splitting, because the text routines built into a desktop Java and into Android do not always agree, and a test runs the same books through both and compares the sentence boundaries.

### A coarser map, for the AI companion

The AI companion needs to know roughly where the listener is, not which sentence is being spoken. Knowing which stretch of text each audio file covers is enough for that: the place inside a file is estimated from how far through the file the audio is. This is step 3 alone, without steps 4 and 5, and it only needs the first and last minute of each audio file to be recognised. It could be made automatically, on a desktop, for many more recordings than can be prepared and checked by hand.

Phase 0 measures how good that estimate is, from the labels it already collects. If it is good enough, the AI companion could work on far more of the catalog than read-along does. A wrong estimate has a cost: a recap that stops too late can give away what comes next. So the place used for the AI would be set earlier than the estimate, by a margin that Phase 0 measures. Whether to build this is decided after Phase 0 (section 12).

### If the real text does not work: transcripts

The owner's decision for the case where Phase 0 ends in "stop": show a transcript of the audio instead of the book's text, as DistillPod does for podcasts.

- A transcript cannot be out of step with the audio or belong to the wrong edition, because it is made from that audio. Every recording can have one, including those with no linked text.
- It follows the voice phrase by phrase, which is what DistillPod's transcript page already does.
- The AI companion works from it directly: "what has been heard so far" is the transcript up to the current time.
- Its weakness is the words. A transcript misspells names, drops old words, and has no chapters or paragraphs of its own. It can be followed; it is not a clean copy of the book.

The same split applies as for the real text: transcripts made ahead of time on a desktop with a large model are much better than what a phone can make, and need no human checking. Transcripts made on the phone are the phone route of Phase 6.

### What each recording offers

Before anything is downloaded, the catalog can say one of four things. There were three until the owner made transcripts the base for every recording (1 December 2026):

| Label | When |
|---|---|
| Read-along ready | A prepared edition exists for this recording |
| Text available | The catalog links a usable text and the installed app can open it (from Phase 5). The text is read on its own; read-along may follow if the phone route ships |
| Transcript | A transcript of this recording's audio exists. It follows the voice phrase by phrase and the AI companion works from it |
| Audio only | No transcript exists yet. Everything else |

If the phone route ships, each audio file gets its own state after processing: preparing, matched, partly matched, or not matched. A text that fails to match can still be read by eye. For recordings with no usable text there would be a "transcript" state, in which the recognised text is shown, as in DistillPod.

## 8. Architecture

### Shape

- **The app.** Kotlin and Compose, in the same style as DistillPod: Room for storage, Media3 for playback, WorkManager for downloads and catalog refresh. In the first releases there is no speech recognition and no native code. Downloads still run in the background; whether they also use a foreground service with a notification, as DistillPod's do, is settled in Phase 2 and declared for Play.
- **The preparation tools.** Run on a desktop. They import a text, run a matching method, produce a prepared edition and a review report.
- **The catalog job.** A scheduled GitHub job that builds the catalog file.
- **Static files.** The catalog and the prepared editions are published as static downloads. Libretto runs no server for the catalog, the text or playback. The one exception is an endpoint that receives AI result reports, needed for the AI companion to ship on Play (section 9).

If the phone route is adopted, speech recognition runs in a dedicated foreground service, as DistillPod learned to do, not as ordinary background jobs. DistillPod's notes describe why: Android can refuse or delay each job, and the work stopped when the screen locked.

### Data

| Thing | Holds |
|---|---|
| Work | Title, authors, original language |
| Edition | One text of a work: translation, source address, source checksum, importer version; display text with structure, matching text, and the map between them |
| Recording | One LibriVox recording of a work: language, readers, total length, popularity, Internet Archive identifier, link to its edition if any |
| Audio file | One file of a recording, in order: address, size, checksum, measured length |
| Timing map | For one recording and one edition: paired stretches of audio and text, how sure each is, checked skippable ranges, whether prepared or built on the phone, tool versions |
| Shelf | The user's recordings, download state, finished files |
| Position | See below |
| Marks | Bookmarks, highlights and notes, each tied to a range of an edition version and keeping the quoted words and the words around them. After an edition update a mark is moved only if that context is found in exactly one place; otherwise it is kept and shown as unplaced |
| AI results | Recaps and conversations, tied to an edition version and to the place in the text they stop at |

### Position

The reader sees one place to resume. The app stores more than that, because a single value loses information:

- The exact audio place: recording, audio file, the checksum of that file, milliseconds. A sentence alone would lose a pause in the middle of a sentence, and a position in a file that has since changed must not be trusted.
- The text place, when there is one: edition version and sentence.
- Which of the two was set last, and by what: listening or reading.

Where a timing map exists, each place can be worked out from the other. Where it does not, reading and listening are separate: the app keeps a text place and an audio place and does not claim that one follows from the other. Going from a chapter of the text to its audio file is offered only where that pairing has been checked.

Phase 1 writes down the rules that the mockups must answer: when reading by eye changes the resume place (my recommendation: only on an explicit action, such as tapping a sentence, not by scrolling); what happens when the reader resumes in a passage that was never read aloud; and what carries over when the reader switches to another recording of the same work.

### Catalog pipeline

A scheduled GitHub job, not the app, talks to LibriVox:

1. Page through the catalog politely, 500 recordings per request with pauses. That is about 46 requests for the listing. Chapter details and download counts are further requests and are counted when the job is built.
2. Add Internet Archive download counts, with the date they were read.
3. Group recordings of the same work, cautiously, with a hand-kept corrections file for the cases the rule gets wrong.
4. Apply the rights rule that is decided, and keep the author and translator years in the file either way.
5. Publish the catalog as a static download with a format version.

Rules for the job: keep LibriVox's own identifiers so a shelf entry survives a rebuild; make a rebuild from the same input give the same output; rebuild in full, because the service's "since" filter returns "only the projects cataloged since that date", so it does not report edits or removals; handle recordings that disappear. The published files are release assets or pages, not files in the Git history.

Rules for the phone: download a new catalog, verify it, then switch to it in one step. The shelf and positions are stored separately and survive a failed or missing refresh. A small catalog of the prepared recordings ships inside the app, so the first launch shows books even without a connection. The screen then makes clear which books are only listed and which are downloaded and can play offline.

Whether the catalog is one file or a small search index plus per-recording detail files is decided by measurement at the start of Phase 4: transfer size, size on the phone, import time, and search time on the S22.

### Reuse from DistillPod

DistillPod has about 27,000 lines of app code and about 40,000 lines of tests. Those totals are a poor guide to effort, because much of that code serves podcasts, sync, voice and YouTube. This is what carries over, part by part:

| Part | In DistillPod | Carries over as |
|---|---|---|
| Speed rules, sleep-timer logic, skip-range logic | Small pure classes with tests | **Copy.** "End of chapter" pauses at the end of the current audio file, so it is right when a chapter is one file and needs work when a file holds several chapters. The timer lives in memory and is lost if the service dies. |
| Progress checkpoints | Writes the position exactly at pause, seek and file change, and at most every 10 seconds while playing | **Adapt** to recording, audio file and position. The writes are queued, so the 10 seconds is how often a write is attempted, not a promise about how old the saved place can be after an abrupt kill. |
| Playback service | 573 lines that also own Android Auto, voice, the cloud queue, YouTube video and the widget | **Rebuild** around the same Media3 pattern: a playlist of audio files, book-aware restore, whole-book progress. Copy the audio-focus, headphone-unplug and wake settings. |
| Downloader | Resumable HTTP transfer with checksums and space limits; the layer above it works per podcast episode | **Copy** the transfer together with the address check it calls, which lives in the podcast code, and reword its storage message, which points to DistillPod's settings. **Rebuild** the layer above for books: several files per book, partial success, protection of files in use. |
| Background-network handling | Tells Android's network block apart from a missing network | **Copy.** |
| Transcript page | A paragraph list with selectable text that follows playback by paragraph, seeks from a timestamp beside each paragraph, and searches | **Adapt** as a starting point for the reader. Its unit is a paragraph of recognised phrases, not a sentence of an edition. Sentence highlighting, tap on a sentence, and marks that last are new. |
| ChatGPT sign-in and requests | About 700 lines, largely independent of the rest | **Copy** with new names, its own consent screen and its own grant. The book features need new prompts and new retrieval. |
| Report-this-result | A dialog that opens the user's email app | **Adapt.** Opening an email app leaves Libretto, which Play's rule does not accept (section 9). |
| Theme | Dark palette, spacing, shapes, Inter and Newsreader fonts in Latin subsets | **Adapt.** Light mode, reader typography, large text and non-Latin fallback are new. |
| Secrets and personal-data guard | Workflow and scripts | **Copy** with Libretto's own list of reviewed assets. |
| CI workflow | 554 lines covering Firebase, voice, Play, native and emulator jobs | **Rebuild** a small one from the same checks. |
| Play bundle workflow and checks | Signing, certificate, bundle and alignment verification | **Adapt**: new package, keys and inputs. The verifier fails when the build has no native library, which will be the normal case for Libretto's first releases. The check becomes: the build contains exactly the native libraries it is meant to, which may be none, and every one that is present passes the alignment check. |
| Build switches | Remove YouTube, the update check and sync from the Play build | **Not needed at first.** Libretto has none of the three. The pattern is there if a feature must be left out of the Play build later. |
| Speech bridge and audio decoder | About 350 lines: one clip in, phrases out; reloads the model for every clip | **Phone route only. Copy and extend** for token times; rename the native entry points, which contain DistillPod's package name. |
| Transcription queue and service | About 900 lines tied to episodes, publisher transcripts, saved moments and YouTube | **Phone route only. Rebuild** around audio files of a recording, keeping the service, checkpoint and recovery design. |
| Diagnostics | Opt-in Sentry reporting with podcast-specific event lists | **Adapt or leave out.** Needs its own project and disclosures. |
| Not reused | Feeds, subscriptions, OPML, episode queue, YouTube, share cards, voice, Android Auto, cross-device sync | |

### How the code is shared

The owner chose a separate repository. That leaves two ways to share code:

- **Copy** the needed parts into Libretto. Fast. Fixes must then be made twice.
- **Extract** shared modules in DistillPod and include them in Libretto as a Git submodule, the same way DistillPod includes whisper.cpp. One fix reaches both apps. It needs a restructuring of DistillPod first.

I recommend copying, recording for each copied part the DistillPod commit it came from, and bringing its tests along. The decision on shared modules comes with the phone route (Phase 6), because the speech bridge is the part most likely to need the same fix in both apps. The ChatGPT sign-in is the other candidate.

### Licence

DistillPod's own app code, core and build scripts are GPL-3.0-only, and its third-party parts keep their own licences and notices. Code copied from it keeps those terms. This applies from the first build given to anyone other than the owner, including alpha testers, not from the day the repository becomes public: whoever receives the app must be able to get the exact matching source and the notices. I recommend GPL-3.0-only for Libretto's own code as well.

### Working rules

From Phase 2 the repository adopts DistillPod's rules: issues claimed before work, a branch per change, tests first, CI on every pull request, releases only on request, no keys or personal content in Git.

## 9. Distribution

Libretto is planned for Google Play from the first public version, so the lessons from DistillPod apply from day one instead of being retrofitted:

- Target the current Android version, ship a bundle, use a separate upload key.
- No self-update code and no extractors.
- Ask for as little as possible: no microphone permission, and no unencrypted traffic if every source can be reached over HTTPS (checked when the catalog is built). The first releases need the media-playback kind of foreground service, and a data-transfer one if downloads use it. The phone route would add a media-processing one, which DistillPod's Play notes flag as likely to be questioned.
- A privacy policy page and the data safety answers are part of the first release.
- Listing texts and images are prepared the same way as DistillPod's, with real captures only.
- The LibriVox and Project Gutenberg names appear as plain credits with a non-affiliation line, never in the title or icon.
- The matching source for each build is published, as the licence requires.

Three points are open and belong to the owner:

- **Reporting an AI result.** Google Play's policy asks that users can report AI-generated content "without needing to exit the app". DistillPod's control opens the user's email app, which leaves the app. The rule for Libretto: the AI companion is enabled in the Play build only once a user can send a report from inside Libretto and the maintainer can be shown to receive it. That needs a small hosted endpoint, the one thing in this plan that is not a static file. Without it, the AI companion is left out of the Play build. It could still be offered in a build published on GitHub, as DistillPod's is. How DistillPod's own review goes is useful to know but does not settle it. With the audience the owner chose, a Play build without the AI companion would lack a main feature, so I recommend planning for the endpoint. It is built for the Play release, in Phase 7.
- **ChatGPT plan use in a second app.** DistillPod's Play notes record that OpenAI documents this kind of sign-in for open-source, locally run apps on a computer and does not mention phones. Libretto would be a second app relying on the same reading. Because the product now leans on the AI companion, this is looked into in Phase 0, not left for later.
- **The closed test.** DistillPod's Play notes say new personal accounts need 12 testers for 14 days before production. Whether that applies again to a second app on the same account is checked in Play Console.

## 10. Risks

| Risk | Why it matters | Answer |
|---|---|---|
| Text and audio do not match well enough | The real text is what sets Libretto apart from transcript apps | Phase 0 measures it on books kept aside for the test, with a fixed rule; if it fails, the product uses transcripts instead |
| Checking a prepared edition costs too much time | It limits how many books get read-along | Phase 0 measures minutes of checking per hour of audio; the size of the prepared set follows from it |
| Editions differ | The linked text may not be the exact edition read | Wrong-edition test in Phase 0; confidence per stretch; no read-along when low |
| A skip removes part of the book | Worse than no skip | Only checked ranges are skipped; "not matched" never means "skip" |
| Audio files change after an edition is prepared, which can happen because the files LibriVox links to are derived copies the Internet Archive can regenerate | Timings would be wrong | Checksum of the prepared bytes in the edition; timings only on audio whose identity is established; otherwise audio only |
| Streamed audio cannot be tied to the prepared bytes | Read-along would have to wait for a download | Checked in Phase 0; a 15-minute file is about 7 MB, so the wait depends on the file and the connection |
| The phone cannot keep up, or Android stops the work | The long tail gets no read-along | Phone route is a separate decision with its own device test; the app is complete without it |
| The phone route is tested on one phone only | It may fail on slower phones | A pass on the S22 alone ships it as an opt-in trial; wider use needs a pass on a slower phone |
| Readers vary in quality | First impressions | Rank by popularity; show the reader; prefer single-reader recordings |
| Rights outside the USA | Play distributes worldwide; prepared editions and the catalog are public files | Rule decided before the first file is published and applied to each one; text left out where unresolved; filter by author and translator death year per country |
| Project Gutenberg blocks or is down | No text, no read-along | Mirrors; prepared editions carry their text where allowed; never the main site |
| Project Gutenberg's name and redistribution terms | Credit wording; whether cleaned text may be republished | Read the terms in Phase 0 |
| Play requires AI reports to be sent from inside the app | Email does not meet it, and a static-files project has nowhere to receive reports | A small report endpoint, built in Phase 7 |
| OpenAI does not allow plan use in this app | The AI companion is a main feature for the chosen audience and could not ship | Looked into in Phase 0; if it cannot be settled, the owner decides whether the product is still worth building |
| The AI companion only works where the place in the text is known | At launch that is the small prepared set | The coarser map of section 7, measured in Phase 0 |
| The AI reveals the plot from its own knowledge | Breaks the "no spoilers" expectation | Promise only what the app controls; measure leakage on famous books |
| The field is not empty | Others do read-along | Hands-on comparison in Phase 0; compete on real text, free catalog and polish |
| Two apps for one maintainer | Each fix twice | Record where copied code came from; shared-modules decision at Phase 6 |
| GPL obligations are missed | Copied code carries them from the first shared build | Publish matching source with every build given to others |
| The name | "Libretto" is a common word, and the name is taken in this category: Google Play lists a reading and study app called "Libretto" under Books & Reference, and the App Store an e-book reader called "Libretto: Read & Study" (found on 30 November 2026, see [phase0-desk-checks.md](phase0-desk-checks.md), section 3) | The owner decides on the name before anything is published. The trademark registers still have to be searched by hand |

## 11. Plan

Each phase ends with something that can be checked, and a phase starts only when the check before it has passed. Phase 6 is optional: it can be skipped or dropped, and the later phases do not wait for it. No dates are given; sizes are relative.

### Phase 0: Feasibility (medium to large)

**How it ended (1 December 2026).** The owner decided not to run the test described below and to go on to Phase 1, and accepted the risk of doing so. So the rule was never applied and there is no outcome of go, extend, stop or not decided. What exists instead:

- No sentence was marked by a person on any book, the pilot included. There is no measured accuracy of the highlight, on the tuning works or on new ones. The figures that exist come from the tools judging themselves and from a rehearsal with made-up labels.
- The owner did the check on three tuning recordings, each on the timing `tiny-phone-C`, and accepted all three: *The Crocodile* (LibriVox 11117) with checklist 1 in 4.4 minutes against a limit of 6.0, with one fault of four allowed and one removed sentence put back; *The Crocodile*, version 2 (16158) with checklist 1 in 2.5 minutes against 4.9, though many clips were answered before they had played to the end; *Alice's Adventures in Wonderland* (4139) with checklist 2 in 5.0 minutes against 8.4, with three removed sentences put back. Checklist 2 is the one to use from here on: checklist 1 on *Alice* was estimated at 8.2 minutes, at the limit.
- On the four tuning recordings every control gave its stated result (13 of 13 in the rehearsal), and the exploration set, the screening survey and the comparison on Android were run ([phase0-exploration.md](phase0-exploration.md), [phase0-survey.md](phase0-survey.md), appendix B).
- The ten test works were never opened: no audio or text of any of them was fetched. The list, the rule, the controls and the procedure stand as confirmed, so the test can still be run later with nothing changed ([phase0-test-run.md](phase0-test-run.md)). Until it is, no test work should be opened for any other purpose.
- Handed to the next phases: the importer (version 0.3.0), the three checked editions above with their sentence times, and the desktop preview.

What this leaves open: whether the highlight is right on books the tools were not built on. Phase 2's check, the owner listening to and reading a whole book on the phone and reporting where the highlight was wrong, is now the first measurement by a person. Matching on the phone (Phase 6) has no decision from Phase 0 either way; it stays optional.

The purpose is two decisions: whether prepared read-along is good enough and affordable, and whether matching on the phone stays in the plan as a candidate.

**Scope of the test.** The first product is English prose read by a single reader, with a Project Gutenberg text. The decision is made on that kind of book only.

**What is built.**

- The text importer, already in its final form: Kotlin that runs on a desktop and later on the phone. Building it once means sentence numbering does not change after the test.
- The matching tools for methods A, B and C from section 7.
- The prepared-edition file format and its validator.
- A desktop preview: a page that plays a prepared edition with its highlight. It is used for checking editions and for the listening test.
- A labelling tool (below).

**Books.**

- *Tuning set*, used freely while building the tools: *The Crocodile* (both recordings) and two more recordings.
- *Test set*: ten works, listed in order before any of them is opened. The first six are the test and the last four are held in reserve. They are chosen by a written rule from a dated copy of the catalog. My proposal: the most-downloaded English prose recordings read by one reader, with a Project Gutenberg link, one per author, leaving out the tuning works and any recording longer than 8 hours, taken in order of downloads.
- *Exploration set*, reported separately and not part of the decision: a play, a poetry collection, a many-reader novel, a Portuguese book, a German or Spanish book, and one whose only text is an Internet Archive scan.
- *Controls*, each with the result the tools must give:
  - A different translation of a test work: no prepared edition is accepted.
  - The right text with one chapter removed: the tools report that chapter's audio as having no text, pair nothing across the gap, and the recording is not accepted.
  - The audio files in the wrong order: each file is still paired with its own part of the text, and the validator reports the order before anything is published.

**Fixed before the test set is opened**, and written down with the results:

- The ten works in order, and the catalog copy they were chosen from.
- One configuration for the prepared route and one for the phone route: method, model, tool versions and thresholds, chosen on the tuning set. The other configurations are also run on the test set, for information, but only these two decide.
- The importer version, and the checking checklist from section 7 with the spot checks it makes and the repairs it allows.
- The random seeds and rules that pick the sentences and the five-minute passages, and the exact changes made for the controls (which translation, which chapter, which order).
- The numbers in the rule below.

**Order of work.** First the tools produce an edition for each of the six test works. Then all six are checked with the checklist, timed, and accepted or rejected, and the accepted files are fixed by their checksums. Only after that are any labels made, so no check can lean on a label. The reserve works, if used, go through the same order as a second batch. A tool that fails on a valid book counts as a rejected work.

**The truth to compare against.** A person has to listen: the owner, or someone he asks. The labelling tool plays the audio and lets the listener move freely. Its starting point for a sentence is worked out only from where the sentence sits in the text, never from a method's answer. For each sentence the listener marks where the first word is heard, or records one of: not read aloud, cannot tell, not found. For each test work:

- For every audio file: the first and the last sentence of the book in it, or "no book text" for a file that holds only a notice. For every file longer than 10 minutes, one sentence from its middle as well.
- 30 sentences for the main score. The tool makes a random ordered list of sentences for the work, and the listener goes down it until 30 have a marked start. Every sentence passed over is recorded with its reason. The pilot sets how long to search for one sentence and how many may be passed over; if 30 cannot be reached within those limits, the measurement for that work is not valid.
- One continuous five-minute passage, picked by the tool's rule. The listener marks the start of every sentence, and any stretch where no sentence should be highlighted, such as a long pause or the reader's own remark.

A tenth of the labels are repeated a week later, in random order and without showing the first answer. A repeated time agrees if it is within 0.3 seconds of the first; a repeated "not read aloud" or "cannot tell" agrees if it is the same; a repeated file boundary agrees if it names the same sentence. If fewer than 90% agree, the labels are redone. This shows whether the labelling is repeatable. It cannot show a steady habit of marking early or late.

One tuning work is labelled first, as a pilot, and the time for six and for ten works is budgeted from it. My guess is five to nine hours of listening for the six test works, and more if the reserve is used. The pilot replaces that guess.

**What is measured.**

- *Main score*: of the 30 marked sentences of a work, the share whose start is within one second of the truth. A sentence the method did not place, or placed in the wrong part of the book, is a miss. For the prepared route the edition is scored as it stood after the check; for the phone route the output is scored as the tools produced it.
- How early or late the misses are, the median error, and the error that 95% of sentences stay under.
- In the five-minute passages, the longest run of seconds during which the screen would be wrong: a different sentence highlighted from the one being read, or nothing highlighted while a sentence of the book is being read.
- *Sampled placement*: whether each labelled file boundary and middle sentence falls on the right sentence, within one sentence.
- Whether any proposed skip overlaps book content, checked by listening to each one.
- What each control produced.
- *Checking cost*: all the human minutes spent checking, including on rejected works, divided by the hours of audio accepted. Labelling is a cost of the experiment and is not counted here. The accepted works, their hours and the checking minutes for each work are reported next to the combined figure.
- Computer time per hour of audio.
- *Coarse placement*, for the AI companion: using only the file boundaries and how far through a file the audio is, how far the estimated place is from the true place for the 30 marked sentences, in seconds and in words of text. This needs no extra labels. It is reported and is not part of the rule.
- The main score both over all test works as the tools produced them, and over the accepted works.
- A listening test with the desktop preview: the owner follows one accepted work for 30 minutes at normal speed and at 1.5 times, and notes each time the highlight is visibly wrong. This informs the decision; it is not part of the rule.

**The rule.** The owner confirmed these numbers on 1 December 2026, before the test set was opened. The steps are applied in order.

1. *Is the measurement valid?* If the labels were not repeatable, 30 sentences could not be marked for a work, or the tools did not run as fixed, the measurement is repeated once with nothing changed. If it fails again the result is "not decided", and nothing is concluded about the product.
2. *Conditions the prepared route must meet.* If any fails, stop.
   - At least four of the six test works are accepted by the check.
   - No accepted work has a skip that overlaps book content.
   - Every control gave its stated result.
   - Every sampled placement in the accepted works is right.
   - No accepted work scores below 80% on its own 30 sentences. The check has to catch a bad edition.
   - In the five-minute passages of accepted works, the screen is never wrong for longer than 10 seconds at a stretch. The 10 seconds is tried on the tuning works and confirmed before the test.
   - Checking costs at most 3 minutes per accepted hour of audio.
3. *The score over all accepted works together.*
   - 95% or more: go.
   - 90% or more but under 95%: if a perfect score on the four reserve works could still bring the total to 95%, run them, once, with nothing changed. Step 2 is applied again to all ten works, with at least seven accepted. Then 95% or more over the accepted works is go, and anything else is stop. If even a perfect reserve could not reach 95%, stop.
   - Under 90%: stop.
4. *The phone route*, considered only if step 3 ended in go. Its fixed configuration runs on the six test works with no human checking or repair, and its own threshold decides which works it accepts. It stays a candidate if it accepts at least four of the six, scores 95% or more over those, and meets the same conditions as the prepared route on each accepted work: the 80% floor, every sampled placement right, the 10-second limit, and every control giving its stated result. Otherwise Phase 6 is removed from the plan. Staying a candidate only keeps Phase 6; Phase 6 has its own test on a phone.

What a go means: books like the ones on the list, up to 8 hours long, can be prepared at the measured accuracy and cost. It says nothing yet about longer novels.

The floor for a single work is 80% and not 90% because it rests on 30 sentences. With 30 sentences, a 90% floor would fail at least one of six works about one time in three, by chance alone, for a method that truly places 95% of sentences. The 80% floor catches a badly wrong edition. It does not certify a single book: a book that is truly right only 80% of the time would still pass it more often than not. The limit on wrong stretches and the check of each edition are what guard a single book.

The cost limit is tight on purpose. For a book of 4.8 hours in 19 audio files it allows about 14 minutes, or 45 seconds a file. If the checklist cannot be done in that time, either the checklist relies more on the automatic report or fewer books are prepared. The pilot shows which.

"Stop" ends the work on matching the real text. It does not end the project. The owner decided that the product then uses transcripts made from the audio, as DistillPod does: the text on screen is what was recognised, phrase by phrase, so it is always in step with the voice, and the AI companion works from it. What that product looks like is in section 7. On 1 December 2026 the owner went further and made transcripts the base for every recording (section 12), so a stop removes the upgrade to the real text and leaves the base as it is.

**How the tools read the rule.** Building the scoring tools showed places where the wording above can be read two ways. The tools (`libretto_tools.score`) take the readings below. The owner confirmed them together with the numbers on 1 December 2026.

- *Main score.* The first 30 marked sentences count, in the order of the list. "Within one second" includes exactly 1.000 seconds. Repeated labels are used only for the repeat agreement.
- *The error that 95% stay under.* Taken over all 30 sentences, with a sentence that was not placed, or placed in another file, counted as an error without limit. If such a sentence falls at the 95% mark, the figure is reported as "more than 5% not placed".
- *Wrong screen in the passage.* Measured from the first marked sentence start in the passage to the end of the passage, because what is being read before the first mark is not known. A sentence highlighted during a stretch marked "nothing should be highlighted" counts as wrong. A run of exactly 10 seconds passes.
- *Sampled placement.* A file's first and last sentence are the first and last, in time order, that the edition places in that file. The middle sentence is right if it is the one on screen at the marked time, within one sentence. A file marked as holding only a notice is right only if nothing is placed in it. A boundary the listener marked "cannot tell" or "not found" is counted as not checked, not as wrong.
- *Repeat agreement.* The 90% is taken over all repeated labels of the batch together, not work by work. A batch with no repeats is not valid.
- *Step 1.* Applied to every test work, accepted or not. A work with no five-minute passage or no file-boundary labels makes the measurement not valid.
- *Step 2.* A control with no result counts as failed. A checking cost of exactly 3.0 minutes per hour passes.
- *Step 3.* "A perfect score on the four reserve works" means all four accepted with 30 of 30. When the reserve is run, step 1 is applied to the reserve works and step 2 to all ten.
- *Step 4.* The phone route has no skip and no cost condition, because nobody checks it. Its controls are run with its own configuration; the prepared route's control results do not count for it.
- *Coarse placement.* The place is estimated by word count, in a straight line between the marked starts of the first and last sentence of the file. A positive error means the estimate is ahead of the listener, which is the direction that can give the story away.
- *Labelling.* A title spoken only inside the LibriVox announcement is not the book's first sentence in that file. The first sentence is where the reading itself begins.

**Also in this phase.**

- *Screening survey*, with no listening. Take 60 recordings at random from a stated group: English, with a Project Gutenberg link, one reader according to the catalog. Report how many texts import and how many first audio files find a place with a clear winner. This screens the tools on books nobody chose. It is not a measure of how much of the catalog can have read-along: a clear winner can be wrong, and only the first file is tried.
- Check the facts the plan rests on. A first pass on *The Crocodile* is in appendix A. Still to do on more recordings: whether the Internet Archive's validator stays the same across its servers and over time, and how often the 64 kbit/s files are regenerated.
- Read Project Gutenberg's terms and settle the credit wording and whether cleaned text may be republished.
- Find out whether OpenAI's terms cover ChatGPT plan use in this app, starting from what DistillPod's Play notes recorded.
- Use three Android read-along apps for an hour each. The question to answer: does any of them already give a reader of classics the free catalog with the real text and no setup?
- Check the name against trademark registers and the Play Store.

**Check:** a written result with the measurements, examples of failures, and the outcome according to the rule. If the outcome is go, the phase also hands over the importer, the prepared editions of the accepted works with their expected sentence times, and the desktop preview.

### Phase 1: Design (small)

- Mockups of: home and shelves, search and filters, book page with recordings and labels, player, reader, read-along, and the AI companion.
- The position rules from section 8, written down.
- App icon and palette, light and dark. Related to DistillPod, not identical.

**Check:** the owner approves the mockups, and each of these can be walked through on them without a gap: play, read by eye, resume; switch to another recording; a recording that waits for its download before read-along starts; a text with no timings; large text.

**Done (1 December 2026).** The owner approved the mockups as drawn (`design/mockups/`, with the palette and icon in `design/`) and with them the position rules and the fifteen choices listed at their end ([position-rules.md](position-rules.md)). The five walk-throughs are in the mockups, each step naming the rules it follows.

### Phase 2: One prepared book on the phone (medium)

The first build exists to test the feature that makes the product, before the catalog is built around it. It takes the importer and a checked prepared edition from Phase 0 and the rules from Phase 1.

- Repository scaffolding, a small CI, working rules, licence files.
- A minimal app with one prepared book and nothing else: download with checksum verification, player, reader, highlight, follow, tap to play, checked intro skip, resume.
- The audio is downloaded before it plays. Streaming comes in Phase 4.
- The prepared edition is installed from a file that comes with the build, not from a public address.
- No catalog, no search, no AI, no speech model.

The other accepted editions from Phase 0 can be loaded the same way, to confirm that nothing is tied to the one book. If streaming with timings or a published edition service is pulled into this phase, it is large, not medium.

**Check:** alpha 1 on the owner's phone. The owner listens to and reads the whole book and reports where the highlight was wrong. In addition, each of these is tested and written down:

- After a pause or a seek has been saved, and then a kill, the app reopens at the exact audio file and position.
- After a kill during playback, the app reopens at the last saved place. How far that is behind the place it stopped is measured at normal and at double speed and written down. DistillPod aims to save every 10 seconds of elapsed time, which is 20 seconds of audio at double speed.
- Lock-screen controls work.
- The sleep timer set to "end of chapter" stops at a known chapter boundary.
- A prepared edition that does not fit the audio is refused.
- The downloaded book plays offline.
- For 20 stored sentence times, tapping the sentence moves the player to within 0.2 seconds of the stored time. Whether the stored time is right is what Phase 0 measured.

**Built (2 December 2026).** The build is ready for this check and has not yet been on a phone. On the Android 15 emulator, offline, with the audio of *The Crocodile* copied in by hand, the app verified the four files against the prepared edition, played them, lit the sentence the stored times name at each of the six positions looked at, moved to a tapped sentence's stored start exactly, reopened at the exact place after a pause and a kill, and 2.4 seconds behind after a kill during playback. The emulator has no sound and plays at about 0.4 of real speed, so none of this says whether the highlight matches what is heard. Not yet tried anywhere: a real download, the sleep timer at the end of a chapter, the lock screen itself, double speed.

**On the phone (2 December 2026).** Alpha 1 was installed on the owner's Galaxy S22 Ultra. A few minutes later the owner reported that all worked, without saying which items were tried. The whole book cannot have been heard in that time, and none of the items listed above has a written result yet. The owner decided to start Phase 3 and to do the remaining checks alongside it. A wrong highlight found later is corrected in the prepared edition, not in anything Phase 3 builds.

### Phase 3: AI companion (medium)

Built on the one-book app of Phase 2, before the catalog, because it is one of the two features that make the product. Listening and reading must keep working fully for someone who never signs in.

- ChatGPT sign-in, carried over from DistillPod, with Libretto's own consent screen.
- The story so far, Ask about the book, Who is this, Explain this passage.
- The text that may be sent is cut at the current place before anything else happens: before search, before neighbouring passages are added, before earlier conversation or stored recaps are reused. The features are off where the place in the text is not known.
- Long books do not fit in one request. Recaps are built chapter by chapter and stored, each tied to the edition version and the place it stops at; a chapter too long for one request is split the same way. A stored recap is reused only if it stops at or before the current place.
- Reporting of results from inside the app. The small endpoint that receives the reports (section 9) can wait until Phase 7, since it is Play that requires it.

**Check:** alpha 2. Later-chapter facts are planted in a test book. Nothing the app adds to a request (book text, earlier conversation, stored recaps) contains them, including after going back to an earlier chapter with an older conversation. What the user types is checked separately, since the user can type anything. What appears on screen while an answer is still arriving is checked the same way. Declined sign-in, an exhausted allowance and no network each leave listening and reading working. Separately, on three famous books, how often the model reveals later events from its own knowledge is measured and reported, and the wording in the app matches what was found.

**Built (2 December 2026).** Alpha 2 is ready for this check and has not yet been on a phone. No real sign-in has been made and no request has been sent to OpenAI: everything below ran against stand-ins for the account and the model.

- On a made-up book of six chapters with thirteen planted facts (`testdata/companion/`), nothing the app adds to a request holds a later fact: for each of the four features, with the place at each of the 61 sentences, with recaps and conversation stored at a later place and read back after a restart, and after going back to an earlier chapter with an older conversation. This is tested in `core/` and again through the whole app.
- What the screen is given while an answer arrives comes only from the final request, never from a recap being built. A passage or a name past the place sends nothing.
- With a declined sign-in, the allowance used up, and no network, the player still plays, the reader still opens and the place is still saved. Starting the app and playing the book never makes the account, the gateway or the companion's files.
- On the Android 15 emulator, the ten device test classes pass (44 tests), among them the real companion on the installed book over a stand-in model.

Not done: the measurement on three famous books of how often the model reveals later events from its own knowledge, which needs a real account. Not yet tried anywhere: the real sign-in and the return from the browser, real answers and real errors, the keyboard over the question box, "Who is this?" on a name by hand. Reports of an answer are kept on the phone and sent nowhere until the endpoint of Phase 7 exists; the screen says so.

**On the phone (2 December 2026).** Alpha 2 was installed on the owner's Galaxy S22 Ultra over alpha 1. The owner reported the same evening: "Tested all features, all worked well". That covers the real sign-in and the companion's features as the owner used them on *The Crocodile*; no item-by-item result was given. The planted-facts part of the check is covered by the tests above. The measurement on three famous books has not been done.

### Phase 4: Catalog and full player (large)

- The rights rule is decided and applied before the catalog is published.
- Catalog job and the published catalog, with the measurements from section 8 deciding its shape.
- On-phone catalog with search, filters and shelves; grouping of recordings; book page with the labels "Read-along ready", "Transcript" and "Audio only".
- Streaming and downloads per book, storage management, whole-book progress. Read-along on streamed audio only if Phase 0 found that a stream can be tied to the prepared bytes.

**Check:** alpha 3. A book without read-along can be found, played over several days and finished. Tested and written down: search answers within a time limit set at the start of the phase, on the S22, including names with accents; an interrupted download resumes; the app reopens offline with its shelf and positions; a failed catalog refresh changes nothing.

**Readings taken at the start (2 December 2026), where the owner gave no answer; each can be overruled.**

- The label "Transcript" is shown only for a recording that has a transcript. Nothing makes transcripts yet, and making them is not part of this phase.
- No diagnostics are built in.
- Cancel during a download keeps the parts already downloaded and checked. "Not now" on the companion's consent is remembered until the person asks for the companion again.
- The measurement that decides the catalog's shape is made on a desktop and on the emulator first. The figures for the S22 are taken when the owner allows a run on the phone, and the shape is confirmed then.
- The time limits the check asks to be set at the start, for the catalog of every recording on the S22: a search shows its results within 200 milliseconds of the last key, with or without accents in the name; a new catalog is taken in within 60 seconds, in the background, while the old one stays in use; the app opens no slower than alpha 2, and search is ready within one second of opening.
- The scheduled job that publishes the catalog is written last, after the rights rule is decided. Until then alpha 3 carries its catalog inside the build, as alpha 1 carried its book.

**Built (3 December 2026).** Alpha 3 is ready for this check and has not yet been on a phone. Nothing is published: the build carries the catalog as a ready-made store, made on a desktop from the catalog copy of 30 November 2026 (21,941 recordings in 20,759 works, 49 languages, no rights rule applied), and the phone checks and copies it on first launch. Refreshing from an address is built and switched off.

- Tested on a desktop against a stand-in for the Internet Archive, through four launches of the app: a recording found by a name typed without its accent, added, streamed, downloaded while playing and played on from the phone; reopened offline at the same place; kept and playable, but neither streamed nor downloaded, after a newer catalog no longer lists it; nothing changed by a damaged catalog.
- On the Android 15 emulator, without hardware acceleration: alpha 3 installed over alpha 2 keeps the book, the place, the downloaded audio, the text size and the theme, and the catalog of every recording was in use about half a minute after the app started. Every device test class has run; all pass except three large-text tests of the library that object to less than a pixel in the bottom bar, where nothing is cut by eye. Looking at the installed app found ten faults, one of them a crash on Home with the real catalog; all are fixed.
- The limits set at the start are met on a desktop with wide margins (a search under 3 milliseconds). The figures for the S22 have not been taken.

Not yet tried anywhere: a real stream or download of a catalog recording from the Internet Archive, the switch from a stream to the downloaded file as heard, and the check itself (a book without read-along found, played over several days and finished). Left open: the rights rule; file sizes and checksums for recordings without a prepared edition, which the catalog copy lacks; LibriVox's project types showing as genres.

Added on the way, by the owner's decision of 3 December 2026: asking the companion pauses the book, and leaving the answer plays it again (section 6).

**On the phone (3 December 2026).** Alpha 3 was installed over alpha 2 on the owner's S22. The owner downloaded a book and found no transcript and no action to make one. That is what this phase built, and it does not meet the owner's decision of 1 December that transcripts are the base for every recording: the plan made them only in Phase 6. The owner was offered the choice and answered "transcripts first".

### Transcripts on the phone, brought forward (large)

Decided by the owner on 3 December 2026, ahead of Phase 5. This is the part of Phase 6 that makes a transcript from the audio. Matching the audio to the book's real text on the phone stays in Phase 6.

- Speech code copied from DistillPod (the bridge to whisper.cpp, at the same pinned commit) and a speech model downloaded once.
- "Make transcript" on a downloaded book. The work runs in the background with a notification, the part being played first, and goes on after the app is killed.
- A transcript page that follows the voice phrase by phrase, with a tap on a phrase to jump there.
- The AI companion works from the transcript up to the place heard, and from nothing after it.

**Readings taken at the start, where the owner gave no answer; each can be overruled.**

- A transcript is made when the person asks for it, per book, from audio that is on the phone. Nothing is made automatically yet.
- The models are the two DistillPod offers (Tiny, 78 MB, and Base, 148 MB), from the same address, checked against a fixed SHA-256. The download is asked for first and waits for Wi-Fi unless the person says otherwise.
- A recording with a prepared edition keeps it, and no transcript is offered there.
- Transcripts stay on the phone. Nothing is uploaded or published.
- The language is the one the catalog gives for the recording.
- No test and no agent contacts the model's address; the emulator gets the model from a file. The first real model download is the owner's, on the phone.

**Built (3 December 2026).** Alpha 4 is ready for this check and has not yet been on a phone. Nothing is published and nothing was downloaded from the model's address.

- The speech code is DistillPod's bridge to whisper.cpp at the same pinned commit, built for the phone and the emulator; it adds about 6 MB to the app. Audio is decoded and recognised in windows, the first of 30 seconds so that text comes early, then of 2 minutes. A part half made goes on from its last window after the app is killed.
- "Make transcript" is on the book page and in the player for a recording without a prepared edition. The work runs in a foreground service (type `mediaProcessing` on Android 15 and later, `dataSync` before, and while the model downloads). Android 15 allows it six hours a day in the background; at the limit it stops at its last window and asks for the app to be opened.
- The transcript page follows the voice, jumps on a tap, shows parts not yet made as such, and offers the companion. The companion cuts the transcript at the last phrase that had ended at the place heard, names the parts it does not cover, and does not send the recogniser's tags or the LibriVox notice.
- On the Android 15 emulator, with hardware acceleration: alpha 4 installed over alpha 3 keeps the book, the place, the audio, the text size, the theme and My books. A real recording (LibriVox 16158, four parts, 97 minutes) was transcribed whole with the Tiny model in 18 minutes 35 seconds, 5.5 to 6 times faster than it plays, the same while playing; the app used 280 to 440 MB while recognising. Against a desktop transcript by a large model, 84 to 90% of the words agree and 90% of phrase starts are within 1.4 seconds; names are the weak point and are spelled differently each time ("Ivan Mottvage", "Ivan Muddvech" for Ivan Matveitch). Every device test class passes except the three large-text tests of the library noted under Phase 4.

Not yet tried anywhere: a real model download; the sound while the phone recognises (the emulator has none); the Base model on a device; Android 15's time limit; speed, battery and heat on the S22; the companion's answers from a transcript with a real account. Left open, found in the check: the player has no list of parts, so a recording without read-along changes part only from the lock screen's buttons (so since alpha 3); the first two and a half minutes of each part have whole-second phrase times, so the highlight there is coarse; the transcripts' size in storage is stale until My books is reopened; the companion's consent says "the book's text" where a transcript is sent; the transcript page's top bar sometimes names the part above the one in view.

**On the phone (3 December 2026).** Alpha 4 was installed over alpha 3 on the owner's S22 the same evening. No report of the check yet. The owner's first remark from using it: a book's audio is split into chapters, so the app should say more while a transcript is made and be useful as soon as the first chapter is done, "like some games where you can already play after X% is downloaded". The app already works part by part underneath; what it shows of it (one percent for the whole book, and no list of parts in the player) is being changed for the next alpha.

**Alpha 5 (3 December 2026)** is alpha 4 as a release build made by the pipeline (`docs/releases.md`), with the player's list of parts and the transcript's progress said part by part, as the owner asked. Both were checked on emulators: every device test class named for them passes on Android 10, the first time the device tests ran on that version, and a real four-part transcript was watched from start to end. The estimate for the part being made ran low while the book played (recognition goes about half as fast then) and now follows the last six minutes of audio. CI ran on GitHub for the first time; two tests of the ChatGPT sign-in that depended on thread timing failed there and were made to wait for the state they check.

**Check:** alpha 4. On the S22, the owner makes a transcript of one whole book while listening to it and reads along. Measured there: time per hour of audio, whether the transcript stays ahead of the voice, battery, heat and gaps in the audio. A killed app, low storage and lost Wi-Fi during the model download each recover.

### Phase 5: Reading and the prepared set (medium)

- Reading by eye for any recording with a usable text, imported on the phone by the shared importer. The label "Text available" appears with this.
- Bookmarks, highlights and notes that survive a font change, a restart and an updated edition.
- Light and dark, large text, a pass with TalkBack.
- The first 20 prepared editions, then more in order of popularity, as far as the measured checking cost allows. The rights rule is applied to each one before it is published.
- Publishing and updating prepared editions.

**Check:** alpha 4. Twenty prepared recordings pass validation and the checklist. Marks survive the three changes above, and a mark that cannot be placed again is kept and shown as unplaced. One book without timings whose chapters have been paired with audio files by hand leads from each chapter to the right file. One book where that pairing is not known offers reading and listening separately and claims nothing more.

### Phase 6: Matching on the phone (large, optional, only if Phase 0 kept it)

- Speech bridge copied from DistillPod and extended as Phase 0 found necessary; model download.
- A queue and foreground service rebuilt around the audio files of a recording: the current and next file first. After a jump or a change of recording, queued work that is no longer needed is cancelled and finished results are kept.
- A first highlight that does not wait for a whole chapter. The bridge returns its result only when a whole window of audio is done, and DistillPod's windows are two minutes long, so this needs shorter first windows or partial results, tried and measured.
- A visible "audio ready, text preparing" state.
- "Transcript" for recordings with no usable text.
- Decision on shared modules with DistillPod.

**Check:** a device test, with limits set at the start of the phase. Whole consecutive audio files are prepared while playing at the highest speed, on battery, with the screen locked. Measured: on a fresh install, the time to get the model and the audio, and then the time from having the audio to the first match that passes its threshold; whether preparation stays ahead of playback; memory, battery per hour, heat, and gaps in the audio. Pause, a killed app, low storage and lost Wi-Fi each recover. The phone build meets the Phase 0 conditions for the phone route on the Phase 0 test set. Then alpha 5: the owner listens to and reads one book prepared on the phone.

A pass on the S22 alone ships the phone route as a trial the user turns on, described as tested on that phone. Offering it to everyone needs a pass on a slower phone. If the device test fails, the phone route is dropped and the app keeps its three labels.

### Phase 7: Google Play (medium)

- Listing, images, privacy policy, data safety, foreground-service declarations.
- The endpoint that receives AI result reports, and a test that a report sent from the app arrives.
- Bundle workflow, published source for the build, a way for the reviewer to try the AI companion if it is included.
- Closed test, then the production request.

**Check:** two separate things. First, what the project controls: a signed bundle from which installable packages are generated and installed; the build contains exactly the native libraries it is meant to, and each one present passes the alignment check; matching source is published; the catalog, the prepared editions and any text inside the build are checked against the rights rule; declarations and disclosures match what the app does; the closed test is completed. Second, Google's approval, which is an outcome to track, not a task.

### Later, not planned in detail

Tablets and landscape reading, Android Auto, cross-device sync, exporting highlights, the user's own audiobook files, word-level highlighting, more languages in the interface, read-along for plays and poetry.

## 12. Decisions for the owner

The decisions are grouped by when they are needed.

**Decided by the owner, 30 November 2026**

| Decision | Outcome |
|---|---|
| Primary audience | People who like audiobooks and AI features |
| Start with Phase 0 before any app code | Yes |
| First product limited to English single-reader prose | Yes |
| Prepared editions first; phone route decided separately | Yes |
| Licence | GPL-3.0, written as GPL-3.0-only to match the DistillPod code that is copied |
| A pilot on one tuning book | Approved. The listener is taken to be the owner unless he names someone else |
| Sharing code with DistillPod | The owner asked for a recommendation. Mine is to copy, record the source commit of each copied part, and look again at Phase 6 |
| Build the AI companion before the catalog, right after the one-book build | Yes |
| If sentence-level read-along with the real text is not good enough | Use transcripts made from the audio, as DistillPod does. On an audiobook the focus is the audio, and a transcript serves it |

**Decided by the owner, 1 December 2026**

| Decision | Outcome |
|---|---|
| Make transcripts the base for every recording, and the real text an upgrade where it has been prepared, instead of using transcripts only if the real text fails | Yes |
| The ten test works and the rule that chose them ([phase0-test-set.md](phase0-test-set.md)) | Confirmed as drawn, with the plain reading of every open choice. *Anthem* stays: the test publishes nothing |
| The Phase 0 rule and its numbers, and how the tools read them | Confirmed as in section 11, including that a title spoken only inside the LibriVox announcement is not the book's first sentence |
| Whether the product is worth building if four of the six listed books pass | Yes. Agreed before any result exists |
| The controls for the ten test works, and the readings that make the test procedure mechanical ([phase0-test-run.md](phase0-test-run.md)) | Confirmed as written there |

| The Phase 1 mockups, palette, icon and position rules ([position-rules.md](position-rules.md)) | Approved as drawn and as written, including the fifteen choices at the end of the rules |
| The pilot: checking | Done by the owner on three tuning recordings, all accepted (section 11, "How it ended"). Checklist version 2 from here on |
| The pilot: marking sentences | Not done. The owner declined it |
| The Phase 0 test on the ten works | Not run. The owner chose to go on to Phase 1 without it and accepted the risk. The ten works stay unopened so that it can be run later unchanged |

**Decided by the owner, 2 December 2026**

| Decision | Outcome |
|---|---|
| Start Phase 3 before the Phase 2 check is complete | Yes. The remaining checks on the phone are done alongside |
| ChatGPT plan use in Libretto | The same approach as DistillPod: the documented sign-in for open-source apps, with listening and reading independent of it. OpenAI has not been asked whether a phone app is covered |
| The small faults found in alpha 1 | Fix them at the start of Phase 3 |
| Title and author as the LibriVox catalog gives them, or as the title page does | No preference. They stay as the catalog gives them |
| Start Phase 4 | Yes, after alpha 2 on the phone ("Tested all features, all worked well"). The rights rule is not decided yet, so nothing is published at a public address: the catalog is built and used locally and comes with the build |
| Transcripts made on the phone before Phase 5 (3 December 2026) | Yes: "transcripts first" |
| Merge everything to `main`, a README in DistillPod's format with a video, and a release pipeline like DistillPod's so the phone installs from Releases (3 December 2026) | Yes. `main` was fast-forwarded and pushed; the repository stays private |
| The key that signs published alphas (3 December 2026) | Keep the development key that signed alphas 1 to 4, so releases install over them. It is the same certificate DistillPod's releases carry |
| How the pipeline gets the book and the catalog (3 December 2026) | As a private release asset of the same repository, checked against a manifest in the repository |
| Make the repository public (by 7 December 2026) | Yes. The repository, published releases and build-data bundle are public. This supersedes the private distribution described on 3 December. The rights rule remains open. |

**Only if the Phase 0 test is run later, before the test books are opened**

| Decision | My recommendation |
|---|---|
| The configuration that decides for the prepared route, and the one for the phone route | Prepared: `tiny-phone` recognition with method C. Phone: `base-phone-tokens-noprev` with method B. The pilot's labels give the first real accuracy figures for both |
| Checklist version 1 or version 2 ([checklist.md](checklist.md), [checklist-2.md](checklist-2.md)) | Version 2 unless the pilot shows version 1 fits the cost limit with room to spare. The owner's timed minutes on each decide |
| Time for checking, labelling, the repeats a week later and the listening test, and the extra time if the four reserve books are needed; how long to search for one sentence and how many may be passed over | Budgets and limits taken from the pilot. My guess for labelling the six test books alone is five to nine hours |

**After Phase 0, before the app is built**

| Decision | My recommendation |
|---|---|
| What to do if an Android app already offers the same thing well | Reconsider the product, even if the technical test passed |
| Build the coarser map for the AI companion | Decide from the Phase 0 measurement |
| ChatGPT plan use in Libretto | Phase 0 reports what OpenAI's terms say. If it cannot be settled, decide whether the product is still worth building |
| Application ID (permanent once on Play) | `io.github.andrepaim.libretto`, a namespace that is provably the owner's |
| Oldest Android version supported | Android 10, as DistillPod |
| Price | Free, no ads, open source |
| Diagnostics as in DistillPod | DistillPod's are opt-in and pseudonymous: they carry a random installation identifier. Decide before alpha 3; leaving them out is a reasonable choice |

**Before anything is published at a public address (Phase 4)**

| Decision | My recommendation |
|---|---|
| Rights rule: which countries, and what to do where the rights in a recording, a translation, a summary or a cover are unresolved | Filter by death year where data exists and leave out what is unresolved; needs the owner's view on risk |
| Prepared editions hosted as static files | Yes |
| Prepared editions include the book text | Yes, where the rights rule allows it, if Project Gutenberg's terms permit republishing cleaned text |

**Before the phone route and the Play release**

| Decision | My recommendation |
|---|---|
| Phone route tested on the S22 only | Ship it as a trial the user turns on; offer it to everyone only after a slower phone passes |
| What limits the AI companion | The current place in the book, not the furthest place reached |
| AI result reporting on Play | Build the small report endpoint in Phase 7 |
| Play's closed test | Check in Play Console whether it applies to this app. If it does, plan for finding 12 testers |

## 13. Out of scope for version 1

- iOS.
- Books that are not in LibriVox.
- Commercial audiobooks or anything with copy protection.
- Synthetic voices.
- A server for the catalog, the text or playback. Everything is static files and the phone. The exception is an endpoint that receives AI result reports, needed for the AI companion to ship on Play (section 9).

## Appendix A: how the numbers were obtained

- **Catalog size.** Asked the LibriVox catalog service for one recording at increasing offsets. Offset 22,500 returned one; offset 23,000 returned none. The Internet Archive's LibriVox collection reported 21,984 items.
- **Sample.** Six requests of 200 recordings each at offsets 500, 4,000, 9,000, 14,000, 19,000 and 21,500, with the fields title, language, text link, total seconds, number of sections, authors. These are blocks of neighbouring entries, not a random sample.
- **Portuguese count.** Internet Archive search of the LibriVox collection for language Portuguese: 107.
- **Popularity signal.** The Internet Archive reported 140,420 downloads for the first recording of *The Crocodile*.
- **Speech recognition speed.** `docs/android/evidence/s22-podcast-benchmark.json`, `docs/android/evidence/s22-full-episode.json` and `docs/android/podcast-benchmark.md` in the DistillPod repository. Four runs: one English and one Portuguese 90-second clip, each with the Tiny and the Base model. Also one complete episode of 646 seconds processed in 94 seconds with the Tiny model. The benchmark notes say short clips must not be extrapolated to multi-hour runs.
- **DistillPod code size.** Line counts of Kotlin and C++ files at commit `8b204f7`: about 26,600 in the main source sets, about 1,600 more in build-switch variants, about 40,000 in tests.
- **What the speech code returns.** Read in `app/src/main/cpp/WhisperBridge.cpp` and `include/whisper.h` of the pinned library: one result per recognised phrase with start, end and text, returned when the whole clip is done; per-token timing exists in the library, is off, and is marked experimental.
- **The chance figure for the 90% floor.** If each sentence is placed with probability 0.95, a work has four or more misses in 30 with probability 0.061, and at least one of six works does with probability 0.31.
- **Play's AI reporting requirement.** Google's AI-Generated Content policy page, read through a web search on 30 November 2026.
- **Upstream facts checked on 30 November 2026, on *The Crocodile*.** The LibriVox catalog service returned both recordings with the same text link (Project Gutenberg 40745). Both have 4 audio files. For the second one the service's own section count says 6, which is wrong: it lists 4 sections and the Internet Archive has 4 files. The section counts in section 5, including the median of 19, come from that same field and should be read with that in mind. The linked text is a collection of nine stories, of which *The Crocodile* is one. Its documentation says the "since" filter "returns only the projects cataloged since that date" and that "^" anchors the beginning of a search term. The Internet Archive's metadata service gave, for every audio file, its size, MD5 and SHA-1 checksums and length. The 64 kbit/s files that LibriVox links to are marked there as derived from the 128 kbit/s originals. The audio address redirected over HTTPS to a storage server, which sent a strong ETag and a Last-Modified date and answered a request for part of the file. The first file is 15.6 MB for 32 minutes. A Project Gutenberg mirror (aleph.pglaf.org) offered the book as plain text and as HTML.
- **Raw data.** The catalog responses behind the figures in section 5 were not kept. Phase 0 keeps a dated copy of what it reads.
- **Not verified.** Project Gutenberg's own policy pages (site down; the policy is quoted from a search result of its robot access page); whether the linked texts are the editions read; whether cleaned text may be republished; what the Internet Archive exposes per audio file; whether the Internet Archive's validator is stable across servers and over time; competitor features (listings only); trademark status of the name; OpenAI's position on ChatGPT plan use in a phone app; whether Play's closed test applies to a second app.

## Appendix B: what changed since the first version

After the first review:

- Read-along is planned around a recording paired with an edition, with a map between stretches of audio and stretches of text, instead of timings per chapter.
- Prepared editions are the first product. Matching on the phone moved to its own later phase with its own device test, and the first releases contain no speech recognition.
- Phase 0 has a test set kept apart from tuning, hand-labelled truth, controls, a fixed rule, and a measurement of checking cost. It grew from small to medium or more.
- A new Phase 2 puts one prepared book on a phone before the catalog and search are built.
- The reuse table lists parts as copy, adapt or rebuild. The playback service and the transcription queue are rebuilds; the speech code returns phrases, not sentence or word times.
- Position stores an exact audio place and a text place, not one value.
- Labels are per recording.
- Intro skipping is limited to checked ranges.
- The claims "roughly half the catalog" and "under 20 MB" became measurements to make.
- The licence applies from the first shared build. Play's in-app AI reporting requirement, OpenAI's terms for a second app and the closed test are listed as open points.
- Each phase check lists things that can be tested, not only that the owner used the app.

After the second review:

- The Phase 0 rule is a sequence of steps that classifies every result. The configurations that decide are chosen before the test set is opened, the ten test works are listed in advance, and the main score is the 30 random sentences per work.
- Checking an edition is a fixed checklist, done before the labels are made, and its cost includes rejected recordings.
- Each control has a stated expected result, and file placement is called what it is: a sampled check.
- The labelling time is a guess to be replaced by a pilot, and the labelling tool does not depend on any method's answer.
- Phase 0 hands over the importer in its final form, checked editions and a desktop preview. Phase 2 is one book, from downloaded audio, with restore and tap tests that can actually be met.
- Timings apply only to audio whose identity is established; streaming with timings depends on what the Internet Archive offers.
- The promise says read-along covers a growing set, not the whole catalog, and the 60-recording survey is described as a screen of the tools.
- The phone route, if tested on one phone only, ships as a trial.
- The AI companion is limited by the current place in the book; reporting on Play has its own rule and does not wait for DistillPod's review.
- Corrected: the benchmark description, what the transcript page and the downloader already do, the Play bundle check for a build without native code, and two statements about DistillPod's authorship and diagnostics that the evidence did not support.

After the third review:

- The main score is defined so that it can always be computed: 30 marked sentences per work from a random ordered list, with every sentence passed over recorded.
- All six test works are checked and fixed before any label is made. The five-minute passages, the controls and the allowed repairs are fixed in advance, and "wrong highlight" includes showing nothing while the book is being read.
- The phone route must meet the same per-work conditions as the prepared route. The reserve works are run only if they could still change the outcome.
- The text says what the 80% floor and the cost limit can and cannot show, and what a go covers.
- The restore test promises only what DistillPod's checkpoint code can deliver, and the Play check keeps the alignment test for any native library present.
- The owner's decisions are grouped by when they are needed, and three that the body implied were added.

After the owner's second set of decisions:

- The AI companion is built right after the one-book app and before the catalog. The phases were renumbered: AI companion is Phase 3, catalog and player Phase 4, reading and the prepared set Phase 5, the phone route Phase 6.
- A "stop" in Phase 0 no longer ends the project. The product then uses transcripts made from the audio.

During Phase 0:

- The rule's readings that the scoring tools had to choose are written out in section 11, for the owner to confirm with the numbers.
- Appendix A notes that LibriVox's own section count is not reliable.
- The test is carried out by one command that keeps the order of work and records what is fixed ([phase0-test-run.md](phase0-test-run.md)). The readings it had to choose, and the proposed controls for the ten works, are listed there for the owner to confirm. It was rehearsed on the tuning set with a program in place of the person and made-up labels.
- The exploration set was chosen by a written rule and run with no listening ([phase0-exploration.md](phase0-exploration.md)). A text that is only an Internet Archive scan cannot be imported at all; Portuguese and Spanish are placed by methods A and B but have no method C and no notice skipping; a reader's own remarks can refuse a whole recording.
- The importer was run on Android (API 29 and 35, emulators) and gives the same bytes as on the desktop for all 71 inputs tried. The one difference was memory: the largest text did not fit the default heap until the output was written in pieces. The script is `importer/scripts/android_compare.sh`.
- On 1 December 2026 the owner confirmed the test set, the rule with its numbers and readings, the controls and the procedure's readings, and made transcripts the base for every recording (section 12).
- Section 7's labels are four, not three, since transcripts became the base: "Transcript" where one exists, and "Audio only" where none does yet. The AI companion works from a transcript too.
- Later the same day the owner checked three tuning recordings, declined to mark sentences, and ended Phase 0 without running its test, accepting the risk (section 11, "How it ended"). The plan's first sentence about phases, that one starts only when the check before it has passed, does not hold for Phase 0.
- The recogniser's use of its own previous text inside a run is what caused the loops and the whole-second times seen on the tuning set with whisper.cpp. Configurations without it (`-noprev`) remove them. DistillPod's phone code does use the previous text inside each window, so a phone configuration without it needs a change there (`n_max_text_ctx = 0`) before Phase 6.

After the owner's first decisions:

- The primary audience is people who like audiobooks and AI features. The AI companion is a main feature and its phase is no longer optional.
- OpenAI's terms are looked into in Phase 0, and the report endpoint is planned for, not left as a choice.
- A coarser map, enough for the AI companion to know roughly where a listener is, is described and measured in Phase 0 at no extra labelling cost.
- Two questions the audience choice raises are listed as open in section 12.

## Sources

- LibriVox, public domain statement: https://librivox.org/pages/public-domain/
- LibriVox catalog service: https://librivox.org/api/info
- Project Gutenberg, robot access policy: https://gutenberg.org/policy/robot_access.html
- Project Gutenberg, mirroring: https://gutenberg.org/help/mirroring.html
- Project Gutenberg, terms of use: https://gutenberg.org/policy/terms_of_use.html
- *The Crocodile*, LibriVox recording: https://archive.org/details/crocodile_1607_librivox
- Audible Read & Listen: https://www.audible.com/ep/read-listen
- HushBook listing: https://index.dodopayments.com/hushbook-read-while-listening
- Librivox for iOS: https://apps.apple.com/us/app/librivox/id663993233
- Storyteller, alignment write-up: https://runtimewire.com/article/storyteller-v3-ctc-aligner-immersive-reading
- Lectern for Android: https://apkpure.com/lectern-epub-pdf-reader/nl.hofstack.lectern
- Google Play, AI-Generated Content policy: https://support.google.com/googleplay/android-developer/answer/13985936
- Google Play, testing requirements for new personal accounts: https://support.google.com/googleplay/android-developer/answer/14151465
