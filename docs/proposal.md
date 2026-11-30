# Libretto: proposal and plan

Status: proposal, written 30 November 2026. Nothing is built yet.

## 1. Summary

Libretto is an Android app for free public-domain audiobooks where **you can read the book while you listen to it**. The audio comes from LibriVox. The text is the real edition the narrator read from, not a machine transcript. The sentence being spoken is highlighted, tapping a sentence moves the audio there, and you can switch between reading and listening without losing your place.

It is a sibling of DistillPod and reuses its hard parts: the player, on-device speech recognition and the ChatGPT connection. It is a separate app in a separate repository with its own store listing.

The one thing that is not known is how well the book text can be matched to the audio on a phone. The plan therefore starts with a short feasibility phase on a small set of books, with a go or no-go decision before any app code is written.

What I need from the owner is listed in [section 12](#12-decisions-for-the-owner).

## 2. The product

### The promise

> Thousands of classic audiobooks, free, with the book open in front of you as it is read.

### Who it is for

1. **Readers of classics who switch between eyes and ears.** Listen on the walk, read on the sofa, keep one place in the book.
2. **Language learners.** Hearing a native reader while seeing the words is a known study method, and classic texts are full of words worth looking up. Portuguese speakers learning English are an obvious first group.
3. **People who follow better with text in front of them**, for focus or accessibility reasons.

I recommend designing for group 1 and making sure nothing blocks group 2. This is a decision for the owner.

### One session, start to finish

1. Open the app and search "dostoevsky", or browse "Short reads under 2 hours".
2. Open *The Crocodile*. The book page shows two recordings, their readers and lengths, and a badge saying read-along is available.
3. Tap Play. Chapter one starts streaming. The reader view shows the text and follows the voice.
4. Put the phone in a pocket and keep listening. Later, open the app: the text is at the sentence being spoken.
5. Pause, read two pages by eye, tap Play: the audio continues from where the reading stopped.
6. A week later, tap "The story so far" for a recap that covers only what has been heard.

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

Read-along is therefore **not new**. What appears to be open on Android is the combination: the free catalog, the real text, no setup, no ads, open source, and an optional AI companion that runs on the user's own ChatGPT account. If the hands-on look in Phase 0 finds an Android app that already does all of that well, the proposal should be reconsidered.

## 4. Where the books come from

### Audio: LibriVox

- LibriVox states that all its recordings are in the public domain in the USA and that anyone "may do whatever you like with our recordings", including selling them. Book summaries and cover art in its catalog are public domain too.
- It has a public catalog service that returns, per book: title, authors with birth and death years, translators, language, genres, total length, chapters with titles, lengths, readers and audio links, cover art, and a link to the text the reader used.
- The audio files are hosted by the Internet Archive, which also publishes a download count per recording. That count is a usable popularity signal for ranking.
- The catalog service asks heavy users to be considerate and caps a request at 500 books.

### Text: Project Gutenberg

- For *The Crocodile* the catalog links to Project Gutenberg book 40745. Both LibriVox recordings of it point to the same text.
- Project Gutenberg's main site is for people, not programs: its policy says automated access can get an address blocked, and it directs programs to its mirrors and offline catalogs.
- The main site was down for maintenance while this was written. A mirror served the same book. Libretto must not depend on the main site.

### Rights

- "Public domain in the USA" does not mean public domain everywhere. A work whose author or translator died less than 70 years ago can still be protected in Brazil and the EU.
- The catalog gives death years for authors and lists translators, so the app can filter by country rule where the data exists. This needs a decision and is in the plan as an explicit task.
- Project Gutenberg's name is a trademark with its own terms. How Libretto credits the text source must be checked against those terms before release. I could not read them today because the site was down.

## 5. What I measured

Measured on 30 November 2026 from the public catalog. Method is in the [appendix](#appendix-how-the-numbers-were-obtained).

| Question | Result |
|---|---|
| Books in the LibriVox catalog | Between 22,500 and 23,000 |
| Books whose text link points to Project Gutenberg | 57% of a 1,200-book sample |
| Text link points to an Internet Archive scan | 20% |
| Text link points to another site | 14% |
| No text link | 9% |
| English | 89% of the sample |
| German, Spanish, French | 4%, 2.5%, 1.3% |
| Portuguese recordings | 107 in the Internet Archive collection |
| Median book length | 4.8 hours |
| Books under 2 hours | 26% |
| Books over 10 hours | 18% |
| Median chapters per book | 19 |
| Audio size at the standard 64 kbit/s | About 29 MB per hour, so about 140 MB for a median book |

Two consequences:

- **Roughly half the catalog can have true read-along.** That is still more than 12,000 books. The rest need a fallback (section 7).
- **The whole catalog is small.** At about 300 bytes per book without descriptions and about 800 with them, the full index is under 20 MB before compression. Search can run on the phone.

Speech recognition speed, from DistillPod's own benchmark on the Galaxy S22 (90-second clips):

| Model | Time to process one hour of audio | A 15-minute chapter |
|---|---|---|
| Tiny | About 6 minutes (9 minutes in long real-world runs) | About 2 minutes |
| Base | About 14 minutes | About 3.5 minutes |

A chapter can be prepared in the time it takes to listen to the first few minutes of the previous one.

## 6. The experience

Search and reader screens are taste-driven. They get mockups that the owner approves before any code (Phase 1).

### Find

- One search field over title, author and description, working offline and instantly.
- Filters: language, length, genre, "read-along available".
- Shelves on the home screen: Continue, Short reads under 2 hours, Most listened, by author, by genre, by language.
- **One work, several recordings.** Many works have more than one recording. The book page groups them and shows reader, length and whether one person reads the whole book.
- Ranking by Internet Archive download count, so well-loved recordings come first.

The LibriVox site's own search is not reused. Its catalog service only matches the start of a title or an author's name, and the site cannot be embedded well in an app.

### Listen

Everything a book player needs, most of it already in DistillPod: background playback, lock-screen controls, speed, sleep timer including "end of chapter", streaming or download per book, resume across chapters, and one progress line for the whole book.

- **Skip LibriVox intros.** Every chapter opens with a spoken notice. Once the audio is matched to the text, the app knows where the book itself starts and can skip to it. DistillPod's reviewed-skip logic is the model.

### Read

- A clean reader: chapters, font size, light and dark, the position remembered.
- Bookmarks and highlights with notes.
- Reading by eye moves the listening position, and the reverse.

### Read along

- The sentence being spoken is highlighted and the page follows.
- Tap a sentence to play from there.
- Each book says up front which experience it offers (section 7).

### AI companion (optional, on the user's ChatGPT account)

The app is complete without it. With a connected ChatGPT account:

- **The story so far.** A recap up to the current position.
- **Ask about the book.** Answers use only what has been read, so there are no spoilers.
- **Who is this?** Tap a character's name for who they are so far. Useful in Russian novels.
- **Explain this passage.** Old words, references, long sentences. Optionally in the user's language.

Because the true text is on the phone, these features do not need a transcript. Every AI result carries the "Report this result" control that Play requires and DistillPod already has.

## 7. How read-along works

### Matching text to audio

1. Get the book text from a mirror or a prepared copy. Remove the Project Gutenberg header and licence, and split into chapters, paragraphs and sentences.
2. Run on-device speech recognition on a chapter. DistillPod's bridge already returns timed phrases.
3. Find where that chapter sits in the book text by searching for distinctive word sequences. Chapters arrive in order, which narrows the search.
4. Line up the recognised words against the true words, tolerating recognition mistakes, and carry the timings over to the true sentences.
5. Mark audio that is not in the book (the LibriVox notice, "end of chapter") as skippable.
6. Score the match. Below a threshold, do not pretend: fall back.

Recognition mistakes matter much less here than in DistillPod. The transcript is never shown; it is only used to find where the known text is being spoken.

### Two ways to get the timings

| Route | How | Good for |
|---|---|---|
| **Prepared editions** | Matching is run ahead of time on a desktop, checked, and the small timing file is published as a static download | The most popular few hundred books: instant read-along, verified quality, no work on the phone |
| **On the phone** | The steps above run chapter by chapter, ahead of the listener | The long tail of the catalog |

A timing file is tens of kilobytes per book. Prepared editions need no server, only static files, which GitHub can host.

I recommend building prepared editions first. They make the first release good for the books most people will pick, and they reduce the feasibility risk to "can it be done on a desktop", which is far more likely than "can it be done well on every phone".

### What each book offers

The book page shows one of four labels before anything is downloaded:

| Label | When |
|---|---|
| Read-along ready | A prepared edition exists |
| Read-along, prepared on this phone | A Project Gutenberg text exists and the match passes |
| Listen with transcript | No usable text; the recognised text is shown, as in DistillPod |
| Listen only | The user has no speech model installed, or the language is unsupported |

## 8. Architecture

### Shape

One Android app, Kotlin and Compose, in the same style as DistillPod: Room for storage, Media3 for playback, WorkManager for background preparation, whisper.cpp through a native bridge for speech recognition.

### Data

| Thing | Holds |
|---|---|
| Catalog | Books, authors, translators, genres, recordings, chapters, popularity, text link; full-text index |
| Shelf | The user's books, download state, position, finished chapters |
| Text edition | Cleaned book text with chapter, paragraph and sentence boundaries, and its source and checksum |
| Timing | Per chapter: sentence to time, match score, skippable ranges, and whether it is prepared or built on the phone |
| Marks | Bookmarks, highlights, notes |
| AI results | Recaps and conversations, tied to a position |

The position in a book is one value. Where a timing exists it is a place in the text; otherwise it is a chapter and a time.

### Catalog pipeline

A scheduled GitHub job, not the app, talks to LibriVox:

1. Page through the catalog politely, 500 books per request with pauses. That is about 46 requests for a full build; later runs ask only for what changed.
2. Add Internet Archive download counts.
3. Group recordings of the same work.
4. Apply the rights rules that are decided.
5. Publish one compressed catalog file as a static download.

The app downloads that file on first run and refreshes it occasionally. No user's search ever reaches LibriVox.

### Reuse from DistillPod

DistillPod has about 29,000 lines of app code and 40,000 lines of tests.

| Reused | Not reused |
|---|---|
| Player service, speed, sleep timer | Feeds, subscriptions, OPML |
| Speech recognition bridge and background queue | Episode queue and home screen |
| ChatGPT sign-in and requests | YouTube sources |
| Report-this-result, privacy link, diagnostics | Share cards and social posts |
| Theme, release and CI scripts, secrets guard | Cross-device sync (later, if wanted) |
| Play build switches and bundle workflow | |

### How the code is shared

The owner chose a separate repository. That leaves two ways to share code:

- **Copy** the needed parts into Libretto. Fast. Fixes must then be made twice.
- **Extract** shared modules in DistillPod and include them in Libretto as a Git submodule, the same way DistillPod includes whisper.cpp. One fix reaches both apps. It needs a restructuring of DistillPod first.

I recommend copying for the prototype and the first alpha, then deciding at the end of Phase 4, when it is clear which parts really stayed the same. The ChatGPT sign-in and the speech bridge are the first candidates for extraction, because fixes there are security or correctness fixes that both apps need.

### Working rules

From Phase 2 the repository adopts DistillPod's rules: issues claimed before work, a branch per change, tests first, CI on every pull request, releases only on request, no keys or personal content in Git.

## 9. Distribution

Libretto is planned for Google Play from the first public version, so the lessons from DistillPod apply from day one instead of being retrofitted:

- Target the current Android version, ship a bundle, use a separate upload key.
- No self-update code and no extractors in the Play build.
- A privacy policy page, the data safety answers and the AI-result reporting control are part of the first release.
- Listing texts and images are prepared the same way as DistillPod's, with real captures only.
- The LibriVox and Project Gutenberg names appear as plain credits with a non-affiliation line, never in the title or icon.

Whether Play asks for a new 12-tester closed test for a second app on the same developer account needs checking.

## 10. Risks

| Risk | Why it matters | Answer |
|---|---|---|
| Text and audio do not match well enough | It is the product | Phase 0 measures it before anything is built; prepared editions; honest labels and fallback |
| Editions differ | The linked text may not be the exact edition read | Match score per chapter; fall back when low |
| Readers vary in quality | First impressions | Rank by popularity; show the reader; prefer single-reader recordings |
| Rights outside the USA | Play distributes worldwide | Filter by author and translator death year per country; decide before release |
| Project Gutenberg blocks or is down | No text, no read-along | Mirrors and prepared copies; never the main site |
| Project Gutenberg's name terms | Credit wording | Read the terms and settle the wording in Phase 0 |
| Long books on slow phones | Preparation time and battery | Chapter by chapter, ahead of the listener; charging and Wi-Fi rules as in DistillPod |
| The field is not empty | Others do read-along | Hands-on comparison in Phase 0; compete on real text, free catalog and polish |
| Two apps for one maintainer | Each fix twice | Shared modules decision at Phase 4 |
| The name | "Libretto" is a common word | Web search found no current app in this category; trademark registers not checked yet |

## 11. Plan

Each phase ends with something that can be checked. No phase starts before the previous one's check passes. No dates are given; sizes are relative.

### Phase 0: Feasibility (small)

The purpose is the go or no-go decision.

- Build a desktop prototype of the matching steps in section 7, using the same speech models the phone uses.
- Run it on ten recordings chosen to be different: a short story (*The Crocodile*, both recordings), a long single-reader novel, a many-reader novel, a play, a poetry collection, a non-fiction book, a Portuguese book, a German or Spanish book, and one with an Internet Archive scan as its text.
- For each, measure how much of the text was placed and, on hand-checked samples, how far sentence starts are from the truth.
- Use three Android read-along apps for an hour each and write down what they do well and badly.
- Read Project Gutenberg's terms and settle the credit wording.
- Check the name against trademark registers and the Play Store.

**Check:** a written result. Proposed bar: on single-reader prose with the Base model, at least 95% of sentences start within one second of the truth, and every chapter is located correctly. If the bar is missed on the phone models but met with a larger desktop model, the project continues with prepared editions only. If it is missed everywhere, the project stops or becomes "listen with transcript".

### Phase 1: Design (small)

- Mockups of: home and shelves, search and filters, book page with recordings, player, reader, read-along, and the AI companion.
- App icon and palette. Related to DistillPod, not identical.

**Check:** the owner approves the mockups.

### Phase 2: A good LibriVox player (medium)

- Repository scaffolding, CI, working rules.
- Catalog pipeline and the published catalog file.
- On-phone catalog with search, filters and shelves.
- Book page, streaming and downloads, playback with whole-book progress, sleep timer, speed.

**Check:** alpha 1 installed on the owner's phone. A book can be found, played over several days and finished, with no AI and no text.

### Phase 3: Reading (medium)

- Text download from mirrors, cleaning and chapter splitting.
- Reader view, bookmarks, highlights.
- "Listen with transcript" for books without a text.

**Check:** alpha 2. A book can be read by eye in the app, and chapter positions line up with the audio chapters.

### Phase 4: Read-along (large)

- Prepared-edition pipeline and the first set of books, chosen by popularity.
- Highlighting, follow mode, tap to play, intro skipping.
- Matching on the phone for books outside the prepared set.
- The four labels.
- Decision on shared modules with DistillPod.

**Check:** alpha 3. The owner listens to and reads one whole prepared book and one book prepared on the phone, and reports where the highlight was wrong.

### Phase 5: AI companion (medium)

- ChatGPT sign-in, carried over from DistillPod.
- The story so far, Ask about the book, Who is this, Explain this passage.
- Reporting control and position limits that prevent spoilers.

**Check:** alpha 4. Spoiler test: questions about later chapters are not answered from later text.

### Phase 6: Google Play (medium)

- Rights filter by country.
- Listing, images, privacy policy, data safety.
- Bundle workflow, closed test, production request.

**Check:** the app is live on Play.

### Later, not planned in detail

Tablets and landscape reading, Android Auto, cross-device sync, exporting highlights, the user's own audiobook files, word-level highlighting, more languages in the interface.

## 12. Decisions for the owner

| Decision | My recommendation |
|---|---|
| Primary audience | Readers of classics; keep language learners unblocked |
| Start with Phase 0 before any app code | Yes |
| Prepared editions hosted as static files | Yes |
| Price | Free, no ads, open source |
| Licence when the repository goes public | GPL-3.0, the same as DistillPod, since code is carried over |
| Application ID (permanent once on Play) | `io.github.andrepaim.libretto`, a namespace that is provably the owner's |
| Sharing code with DistillPod | Copy now, decide on shared modules at Phase 4 |
| Anonymous diagnostics as in DistillPod | Yes, opt-in, decided before alpha 1 |
| Rights rule outside the USA | Filter by death year where data exists; needs the owner's view on risk |

## 13. Out of scope for version 1

- iOS.
- Books that are not in LibriVox.
- Commercial audiobooks or anything with copy protection.
- Synthetic voices.
- A server of any kind. Everything is static files and the phone.

## Appendix: how the numbers were obtained

- **Catalog size.** Asked the LibriVox catalog service for one book at increasing offsets. Offset 22,500 returned a book; offset 23,000 returned none. The Internet Archive's LibriVox collection reported 21,984 items.
- **Sample.** Six requests of 200 books each at offsets 500, 4,000, 9,000, 14,000, 19,000 and 21,500, with the fields title, language, text link, total seconds, number of sections, authors.
- **Portuguese count.** Internet Archive search of the LibriVox collection for language Portuguese: 107.
- **Popularity signal.** The Internet Archive reported 140,420 downloads for the first recording of *The Crocodile*.
- **Speech recognition speed.** `docs/android/evidence/s22-podcast-benchmark.json` and `docs/android/background-transcription.md` in the DistillPod repository.
- **DistillPod code size.** Line counts of Kotlin and C++ files on DistillPod's `main` branch.
- **Not verified.** Project Gutenberg's own policy pages (site down; the policy is quoted from a search result of its robot access page), competitor features (listings only), trademark status of the name.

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
