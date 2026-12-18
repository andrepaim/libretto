# Position rules

These rules began with the [Phase 1 design](../design/README.md), approved on 1 December 2026. The rule numbers are stable references for the [core implementation](../core/src/main/kotlin/libretto/core/PositionRules.kt), tests, and mockups. Screen quotations illustrate the intended feedback. Exact wording varies by screen and release.

## Using the rules in the Android app

- **Browse or play.** Reader chapter selection and passage search move the view. Selecting Play or tapping a timed sentence moves playback. In the player, chapter jumps preserve the current playing or paused state. Choosing a chapter from the book page starts playback.
- **Return or undo.** The player’s **Return** action restores the previous audio position when it still applies to that recording and file. Reader and transcript taps use **Undo** (P12). See [AudioReturn](../app/src/main/java/io/github/andrepaim/libretto/ui/AudioReturn.kt).
- **Names.** A dotted underline takes precedence over the sentence or phrase tap. It opens the character card and pauses active playback until dismissal. The local character index follows the current place, including rewinds. Looking ahead by scrolling does not add names.
- **Bookmarks.** Saving or editing a bookmark does not move the resume place. Opening its text browses the passage. Playing it uses the resolved audio target. [Bookmark targets](formats.md#20-bookmarks-on-the-phone) preserve the exact audio time independently of the sentence start.
- **Companion.** P36 limits the text submitted to the model. A bookmark or an open page does not grant access to later text. The model may still know the story and reveal later events.

## What is stored

The app saves [one Position per recording](formats.md#18-places-on-the-phone-filesplaces), keyed by LibriVox ID. A work groups recordings for display. When the listener changes narrator, the switching rules use the target recording’s own saved audio place when available (P31–P35).

| Value | Holds | Source |
|---|---|---|
| Audio place | Recording, audio file (its index in the recording), the checksum of that file, milliseconds. Or none | Proposal §8 |
| Text place | Edition version (the text checksum and the importer version, as in `formats.md` §1), sentence identifier, and a quote: the sentence's first twelve words with the twelve words before and after it. Or none | Proposal §8; the quote is added here (confirm 1) |
| Last set | Which of the two was set last (audio or text), by what (listening, reading, switching recording, an update) and when | Proposal §8 |
| Recording memory | Audio places for other recordings used in the switching rules. The app also retains each recording’s own position file | Added here (confirm 2) |
| View place | For each edition and each transcript: the sentence at the reading line when the reader was last left, and when. It is a view setting, like a scroll position. It never decides where Play starts, what the Continue card says, or where the AI companion stops | Added here (confirm 3) |

The transcript place is never stored on its own. A transcript is made from the audio of one file, so its place is always worked out from the audio place.

## Words used

- **Timing map**: a prepared edition (`formats.md` §5) for one recording and one edition, installed and validated.
- **Identity established** for an audio file means that the downloaded file matches the edition’s expected size and SHA-1. A stream alone never qualifies for read-along or checked skips.
- **Linked file**: a file of the current recording that has a timing map and whose identity is established. A text place and an audio place are converted into each other only inside linked files.
- **Timed sentence**: a sentence with a time in the timing map.
- **Never read aloud**: a sentence of the text with no time in the timing map. This is the map's `unread` (a contents page, a footnote, a passage the reader left out) and any text outside the stretch the recording covers.
- **Audio without text**: audio of a linked file that lies between timed sentences: a LibriVox notice, "end of chapter", a reader's remark, a long pause.
- **Checked skip**: a skip a person listened to and confirmed when the edition was prepared (the pack's `skips`).
- **text(a)**, the text place worked out from audio place *a* in a linked file: the timed sentence whose time span holds *a*; if none does (audio without text), the first timed sentence that starts after *a* in that file; if none, the first timed sentence of the next file; if none, the last timed sentence of the recording.
- **audio(s)**, the audio place worked out from sentence *s*: if *s* is timed in a linked file, that file at the start of *s*. If *s* was never read aloud, audio(*u*) for the first timed sentence *u* after *s* in text order. If there is no such *u*, none.
- **Reading line**: the first sentence whose first line lies wholly below the reader's top bar.
- **Resume place**: the one place the app offers to continue from, on the Continue card, on the book page, and where Play and Read start.
- **Explicit action**: a tap on a sentence or a transcript phrase, "Mark my place here", "Move my place here", a seek, a skip button, a chapter chosen in the player, a recording switched. Scrolling, flinging, dragging the scroll handle and choosing a chapter in the reader's contents are not explicit actions: they move the view only.

## A. The place shown to resume

### P1. With a timing map there is one place

**Given** an audio place *a* in a linked file and the text place *t* = text(*a*).
**When** the app shows where to resume.
**Then** the resume place is that one place; nothing changes.
**Screen**: the Continue card and the book page show one line, the chapter, the time and the opening words of *t* ("Chapter II · 14:05 · ‘A capital idea!’…"), with one Resume button.

### P2. Without a timing map, the place set last leads

**Given** an audio place *a* and a text place *t* that cannot be converted into each other (no timing map for this recording and edition, or *a*'s file is not linked).
**When** the app shows where to resume.
**Then** the resume place is the one set last; the other is kept unchanged. Nothing is worked out from one for the other.
**Screen**: the Continue card shows the leading place first and the other second ("Listening: Letter 2 · 4:10" then "Reading: Letter 2 · ‘You will rejoice…’"). Its main button follows the leader ("Continue listening" or "Continue reading"); a second button opens the other.

### P3. Only one place, or none

**Given** only an audio place, or only a text place, or neither.
**When** the app shows where to resume.
**Then** the one that exists is the resume place. With only a text place and no timing map, Play opens the section chooser (P30, P32), because the audio cannot start at the sentence. With neither, Play starts at the first file at 0 ms (subject to P20) and Read opens at the first heading of the text, or at the view place if there is one (P14).
**Screen**: the Continue card shows the one place and one button. With neither, the book is not on the Continue shelf; it is listed under My books, In progress, if it was opened, and the book page shows "Play" and "Read". The reader's controls say "No place yet".

## B. Listening

### P4. Listening in a linked file moves both places

**Given** a linked file is playing.
**When** playback runs, or the person seeks, skips or pauses.
**Then** the audio place is the playing position and the text place is text(*a*); last set is audio, by listening. The Position is saved on pause, seek, a change of file, every 10 seconds of elapsed playback, and when the app goes to the background.
**Screen**: the sentence text(*a*) is lit, except during audio without text (P19).

### P5. Listening without a link moves only the audio place

**Given** the playing file is not linked.
**When** playback runs, or the person seeks, skips or pauses.
**Then** the audio place moves as in P4. The text place does not change. Last set is audio, by listening.
**Screen**: the reader lights no sentence of the book text. If a transcript exists, the transcript view follows (P6).

### P6. A transcript follows the audio

**Given** a transcript of the playing file, made from bytes with the checksum of the audio place.
**When** playback runs.
**Then** the lit phrase is the one whose time span holds *a*. In a gap between two phrases shorter than one second, the phrase before it stays lit, so that the highlight does not blink; in a longer silence, and after the file's last phrase, no phrase is lit. Nothing is stored besides the audio place.
**Screen**: the Transcript view lights that phrase and follows it as P15 says for sentences. If the file's checksum differs from the transcript's, the view says "This part has no transcript yet" and lights nothing.

### P7. A tap on a transcript phrase plays from it

**Given** the Transcript view is shown.
**When** the person taps a phrase outside a linked character name.
**Then** the audio place is that file at the start of the phrase and playback runs from there. Last set is audio, by reading. The text place does not change unless the file is linked (then P4).
**Screen**: the phrase is lit, the view respects the follow setting, and an Undo chip shows for 5 seconds (P12).

## C. Reading by eye

### P8. Scrolling changes no place

**Given** any state.
**When** the person scrolls, flings or drags the scroll handle in the reader.
**Then** the audio place, the text place and last set do not change. If audio is playing, follow turns off (P15).
**Screen**: when the place is off screen, a pill above the controls reads "Back to the voice" while playing, or "Back to your place" while paused. While paused and more than one screen away from the place, the controls also offer "Move my place here" (P13).

### P9. Choosing a chapter in the reader's contents moves only the view

**Given** any state.
**When** the person opens the chapter list in the reader and picks a chapter.
**Then** the view moves to that chapter's heading. No place changes.
**Screen**: as P8.

### P10. A tap on a timed sentence plays from it

**Given** the book text is shown and sentence *s* is timed in a linked file of the current recording.
**When** the person taps *s* outside a linked character name, playing or paused.
**Then** the audio place is audio(*s*), the text place is *s*, last set is text, by reading, and playback runs from the start of *s*.
**Screen**: *s* is lit, the view respects the follow setting, and a chip reads "Moved from Chapter II, 14:05 · Undo" for 5 seconds.

### P11. A tap on a sentence without timings changes nothing

**Given** the book text is shown and the tapped sentence is not timed in a linked file of the current recording (a text with no timing map, a file not yet linked, or a passage never read aloud).
**When** the person taps a sentence.
**Then** no place changes.
**Screen**: the reader's top bar and controls show or hide, as in any e-book reader. A passage never read aloud in a linked recording shows its "Not read aloud" label (P17).

### P12. Undo puts the place back

**Given** the Undo chip of P7, P10 or P13 is showing.
**When** the person taps Undo.
**Then** the audio place, the text place and last set return to their values just before the action, and playback returns to its state then (playing at the old place, or paused).
**Screen**: the earlier sentence is lit or marked again.

### P13. "Mark my place here" and "Move my place here"

**Given** the book text is shown, and audio is paused or the text is not linked to the current recording.
**When** the person long-presses sentence *s* and chooses "Mark my place here", or taps "Move my place here" (then *s* is the reading line).
**Then** the text place is *s* and last set is text, by reading. If *s* is in the stretch of a linked file (timed, or never read aloud with a timed sentence after it), the audio place is audio(*s*). Otherwise the audio place does not change. Playback does not start.
**Screen**: the place mark moves to *s* (in a linked recording the paused sentence is lit; otherwise a margin bar labelled "Your place"), with an Undo chip. While a linked file is playing, the long-press menu offers "Play from here" (P10) instead.

### P14. The reader reopens where it was left; the place does not move

**Given** the reader was left (back, home, screen off) with its view away from the resume place, and a view place was saved.
**When** the person opens the reader of the same edition again with Read or "Continue reading".
**Then** the reader opens at the view place if no place has changed since the view place was saved; otherwise at the text place. No place changes. Play, Resume and "Continue listening" always start from the audio place, and a reader opened while playing opens at the lit sentence.
**Screen**: the reader opens at the view place, with the "Back to your place" pill and, while paused, "Move my place here".

### P15. Follow

**Given** a linked file is playing.
**When** playback starts from Play, Resume, a tap on a sentence or "Back to the voice".
**Then** with **Follow the voice** enabled, the reader moves the page when the highlighted sentence leaves the reading band. Scrolling by hand suspends following (P8). Pausing does not change the preference. The preference lives in `settings.properties`, separately from the Position. With the preference off, reader playback can continue without moving the page.
**Screen**: with follow off, the "Back to the voice" pill; with it on, no pill.

## D. Resuming

### P16. Reopening after the app was stopped

**Given** the app was killed or the phone restarted, during playback or not.
**When** the app opens.
**Then** nothing plays. The Position is the last one saved, so during playback the audio place is at most 10 seconds of elapsed time behind where it stopped (P4). The text place is text(*a*) if the file is linked, unchanged otherwise.
**Screen**: the Continue card per P1 to P3, and the mini player paused at the audio place.

### P17. Resuming in a passage that was never read aloud

**Given** the text place *t* was never read aloud in the current recording, which has a timing map, and a timed sentence comes after *t*.
**When** the person taps Play or Resume.
**Then** the audio place is audio(*t*), the start of the first timed sentence *u* after *t*, and playback runs from there; P4 applies from then on, so the text place becomes *u*.
**Screen**: for 5 seconds the player and the reader say "This passage is not in the recording. Playing from Chapter III, ‘…’". In the reader, passages never read aloud have a muted "Not read aloud" label in the margin and are never lit.

### P18. Nothing is read aloud after the place

**Given** the text place *t* was never read aloud and no timed sentence comes after it (the recording ends before *t*).
**When** the person taps Play or Resume.
**Then** nothing plays and no place changes.
**Screen**: "The recording ends before this passage", with a button "Play the last part read aloud", which acts as P10 on the last timed sentence before *t*.

### P19. Audio without text lights nothing

**Given** a linked file is playing.
**When** playback reaches audio without text that is not a checked skip, or the skip setting is off.
**Then** nothing is lit. The text place is text(*a*), the next timed sentence.
**Screen**: no sentence is lit; a thin marker between the sentences says "LibriVox notice" or "Not in the text" while that audio plays.

### P20. The checked intro skip

**Given** a linked file and the setting "Skip checked LibriVox notices" on (the default).
**When** playback reaches the start of a checked skip, or starts inside one.
**Then** playback jumps to the end of the skip, and the audio place is there. A skip is applied only in linked files: in a file that is not linked, nothing is skipped. With the setting off, nothing is ever skipped.
**Screen**: a line at the skipped spot, "Skipped the LibriVox notice (0:18) · Play it". "Play it" sets the audio place to the start of the skip and plays it; that skip is not applied again until another file has played.

## E. Waiting for a download

### P21. Read-along waits for the file

**Given** a recording has a timing map but the current audio file has not downloaded.
**When** the person plays it.
**Then** playback streams audio only when permitted (P5). Otherwise it waits. Starting a stream for a prepared recording with no download started also requests a download. The app respects Wi-Fi and mobile data settings and does not repeatedly restart a paused or canceled transfer. The text place does not change. When playback starts from a text place (P3, P17, P31), it starts at the time the timing map gives the sentence if the checksum the recording lists for the stream is the timing map's (not yet checked, but expected to match); if the listed checksum is another one, the map's times are for other bytes, so the file starts at 0 ms and P23's line is shown instead.
**Screen**: the player says "Read-along starts when this part has downloaded · 3.1 of 15.6 MB". The reader opens at the first sentence of the stretch the timing map gives this file (a checked pairing), lights nothing and shows the same line.

### P22. The download is checked and read-along starts

**Given** P21, and the file's download finishes with the checksum the timing map gives.
**When** the check passes.
**Then** the file is linked. Playback switches to the local file at the same position. The text place becomes text(*a*) and listening sets the audio place. Only skips approved during review can apply.
**Screen**: the spoken sentence is lit. If the reader was following, it moves to it; if the person had scrolled away, follow stays off and "Back to the voice" shows. A line says "Read-along is on".

### P23. The download does not match

**Given** P21, and the downloaded file's checksum differs from the timing map's.
**When** the check fails.
**Then** the file stays not linked and plays as audio only; the text place does not change. The timing map is kept for the other files.
**Screen**: "This part of the recording has changed since its read-along was made. It plays without read-along." The book page shows the recording as "Read-along ready" with "Part 2: audio only".

## F. The audio file changed

### P24. A changed file is not trusted at the millisecond

**Given** an audio place in file *f* with checksum *c*.
**When** the person resumes and the file now available has another checksum (the downloaded file, or the checksum the catalog now lists for a streamed file).
**Then** the millisecond is not used. If a timing map valid for the new file exists and there is a text place *t*, the audio place is audio(*t*). Otherwise it is file *f* at 0 ms, with the new checksum. The text place does not change. Last set is audio, by an update.
**Screen**: "This part of the recording has changed since you last listened. It starts again from its beginning." (or "…from your place in the text" when the timing map was used).

### P25. The recording's files no longer match its list

**Given** an audio place in file *f*.
**When** the recording no longer has a file at that index, or its file list has changed.
**Then** the audio place is the first file at 0 ms; with a timing map for the new list and a text place *t*, it is audio(*t*). The text place does not change.
**Screen**: "This recording has changed since you last listened. It starts again from the beginning." (or "…from your place in the text").

## G. Updates to an edition

### P26. A corrected timing map for the same text

**Given** a Position, and a new version of the timing map for the same recording and the same edition is installed.
**When** the Position is next used.
**Then** if last set is audio, the audio place stays and the text place is text(*a*) under the new map; if last set is text, the text place stays and the audio place is audio(*t*) under the new map, unless it already lies inside *t* under the new map (*t* = text(*a*)): then it stays, as in P28. So applying the same map again changes nothing.
**Screen**: nothing is announced.

### P27. The edition is updated

**Given** a text place *t* in edition *E*, and an edition *E′* of the same text with another text checksum or importer version replaces it.
**When** the Position is next used.
**Then** the new text place is the first of these that applies:
1. last set is audio and the audio place is in a file linked under *E′*: text(*a*);
2. *t*'s quote is found in exactly one place in *E′*: that sentence;
3. the audio place is in a file linked under *E′*: text(*a*);
4. exactly one chapter of *E′* has the title and number of *t*'s chapter: the first sentence of that chapter. The number is the chapter's position in its edition's list of chapters, kept with the text place. When the chapter of that number in *E′* has another title (a chapter was added or removed before it), or the place was stored before chapters had numbers, a title that only one chapter of *E′* has will do; if several chapters of *E′* have that title, the one of them with the heading level of *t*'s chapter, if only one has it. The heading level is never required otherwise: an importer may give a chapter another level;
5. none: the text place is empty and the old quote is kept for the screen.

The audio place does not change: it belongs to the audio, not the text.
**Screen**: cases 1 to 3 announce nothing. Case 4: "The text of this book was updated. Your place is now the start of Chapter III." Case 5: "The text of this book was updated and your place could not be found. It was in Chapter III: ‘…’", and the reader opens at the start.

## H. When the text place and the audio place disagree

### P28. When both become convertible, the newer one wins

**Given** a text place *t* and an audio place *a* with *t* ≠ text(*a*), which can happen when one was set while the file was not linked (P5, P13, P21).
**When** they become convertible (a download is checked, a timing map is installed).
**Then** the one set last wins: if last set is audio, *t* becomes text(*a*); if text, *a* becomes audio(*t*).
**Screen**: a chip offers the overwritten place once: "You had also read up to Chapter IV · Go there" (or "listened up to"). "Go there" acts as P10 on that place. The chip goes when either place next changes.

### P29. Without a link, both are kept and each has its own button

**Given** P2: both places exist and cannot be converted.
**When** the person taps "Continue reading" or "Continue listening".
**Then** "Continue reading" opens the reader as P14; "Continue listening" plays from the audio place. Opening a view does not change last set.
**Screen**: the reader shows the text place with a margin bar "Your place"; the player shows the audio place.

### P30. A chapter paired with its file by hand

**Given** a text with no timing map whose chapters have been paired with the recording's files and checked (proposal §11, Phase 5), and a text place *t*.
**When** the person taps "Listen from Chapter VII" in the reader.
**Then** the audio place is the start of the file paired with *t*'s chapter, playback runs, and last set is audio, by reading. The text place does not change.
**Screen**: the reader's controls offer "Listen from Chapter VII" only where that pairing exists. Without it, Play opens the section chooser of P32.

## I. Switching to another recording of the same work

### P31. To a recording with a timing map for the same text

**Given** the current recording *R1*, a text place *t* in edition *E*, and a recording *R2* of the same work with a timing map for *E*.
**When** the person switches to *R2*.
**Then** *R1*'s audio place goes into the recording memory; *R2* becomes the current recording; the audio place is audio(*t*) in *R2* (with P17 when *t* was never read aloud in *R2*). Last set is text, by switching. If *R2*'s file is not linked yet, P21 applies.
**Screen**: before the switch, the sheet says "Reader B will start at your place: ‘…’"; after it, the player and the reader are at that sentence.

### P32. To a recording without timings for the text

**Given** the current recording *R1*, and a recording *R2* of the same work with no timing map for the text.
**When** the person switches to *R2*.
**Then** *R1*'s audio place goes into the recording memory; *R2* becomes the current recording. If *R2* is in the recording memory, its audio place is offered; otherwise there is no audio place until the person chooses. Nothing is worked out from section titles. When the person picks a section, the audio place is the start of that file and playback runs; last set is audio, by switching. The text place does not change.
**Screen**: a chooser lists *R2*'s sections by their LibriVox titles, with "Your reading place: Chapter II" for reference, and "Continue Reader B from Part 3, 12:40" when *R2* was played before.

### P33. From a recording with no text place

**Given** there is no text place (the work was only listened to, as audio or with a transcript).
**When** the person switches to *R2*.
**Then** as P32: nothing carries over, because two readers' times do not correspond.
**Screen**: the chooser of P32 without the reading-place line.

### P34. Switching back

**Given** *R1* is in the recording memory.
**When** the person switches back to *R1*.
**Then** if *R1* has a timing map and there is a text place *t*, the audio place is audio(*t*) in *R1*, so a place read or played since is kept; otherwise it is *R1*'s remembered audio place.
**Screen**: the sheet says where *R1* will start before the switch ("Reader A will start at your place: ‘…’" or "Reader A will continue from Part 2, 14:05").

### P35. To a recording timed against another edition of the same text

**Given** a text place *t* in edition *E*, and *R2*'s timing map is for edition *E2* of the same work and translation.
**When** the person switches to *R2*.
**Then** *t* is carried into *E2* by steps 2, 4 and 5 of P27, then P31 applies. If *t* is not found, P32 applies.
**Screen**: as P31, or as P32 with the note of P27 case 5.

## J. The AI companion's limit

### P36. The companion stops at the resume place

**Given** a Position.
**When** the person uses any companion feature.
**Then** the limit is: with a timing map, the text place (P1); without one, the leading place (P2): the text place if it leads, or, if the audio place leads, the transcript of the current recording up to the audio place (or the text place when there is no transcript). With neither a text place nor a transcript, the companion is off for this recording. The view place is never the limit.
The transcript up to the audio place is every phrase that ended at or before it; a phrase still being spoken there is not in it. As in P24, an audio place whose checksum is known and differs from the one its file has now is not trusted at the millisecond: the transcript of that part is taken up to 0 ms, as Play would start it again, even before Play is pressed; the same when the checksum is known and differs from that of the audio the part's transcript was made from (the file may be gone, and the catalog may not know its checksum). Parts before the place may have no transcript yet, or only some of it (recognition does the part being heard first): the companion uses what there is up to the place and names what it lacks. When no phrase is heard up to the place, there is no limit and the companion is off for now. A part's title from the catalog is not text the listener has heard: what is sent names a part by its number, and adds its title only for a part before the place's, or, for the place's own part, once the title's words, in order, are in its phrases heard (the sheets may show the title). A recording with a prepared edition is always followed from its text, never from a transcript.
**Screen** The companion shows the applicable chapter or listening limit. Missing transcript sections can leave gaps in the answer. If no usable place exists, the companion explains what is missing. The offline character card can still show the first mention without asking the companion.

## Coverage

| Case the stored values allow | Rules |
|---|---|
| Timing map present, files linked | P1, P4, P10, P15, P17, P19, P20 |
| Timing map present, a file not yet linked | P5, P21, P22, P23 |
| No timing map, text read by eye | P2, P5, P11, P13, P14, P29, P30 |
| A transcript only | P3, P6, P7, P33, P36 |
| Neither place yet | P3 |
| The audio file changed since the place was saved | P23, P24, P25 |
| The timing map was corrected | P26 |
| The edition was updated | P27, P35 |
| Text place and audio place disagree | P2, P28, P29 |
| Resuming in a passage never read aloud | P17, P18 |
| Switching recording | P31, P32, P33, P34, P35 |
| App killed or phone restarted | P16 |
| Undoing a tap | P12 |

## For the owner to confirm

The owner confirmed these original recommendations with the mockups on 1 December 2026. The numbered references above refer to this list. Current download settings can further restrict mobile data.

1. **A quote stored with the text place.** Recommendation: store the sentence's first words with the words around it, as marks already do, so a place survives an edition update (P27).
2. **Each recording remembers its own audio place.** Recommendation: yes, so switching back to a recording that has no timing map does not lose where it was (P32, P34).
3. **The reader reopens where it was left, without moving the place.** Recommendation: keep the view place as a view setting only, so a person who reads ahead by eye loses nothing, while Play, the Continue card and the companion keep the place set by an explicit action (P14).
4. **Reading by eye with no audio at all follows the same rule.** Recommendation: yes, one rule everywhere; the "Move my place here" button is one tap, and letting a skim move the place would also move the companion's limit (P8, P13).
5. **A tap on a sentence plays even when paused.** The plan's session (§2, step 5) says so. Recommendation: keep it, with a 5-second Undo for a tap made by mistake (P10, P12).
6. **A tap where there are no timings shows or hides the controls.** Recommendation: yes, the usual e-book behaviour, with "Mark my place here" in the long-press menu (P11, P13).
7. **The reader's contents move the view, not the place.** Recommendation: yes; choosing a chapter in the player's chapter list is the explicit way to move the audio there (P9).
8. **Resuming in a passage never read aloud plays from the next part that was.** Recommendation: go forward, not back, because the person has read up to there by eye (P17).
9. **A changed audio file starts again from its beginning.** Recommendation: start the file again rather than trust the millisecond, unless a timing map for the new file can place the text place (P24).
10. **When places disagree and become convertible, the newer one wins.** Recommendation: the newer wins, and the older is offered once in a chip (P28).
11. **Switching to a recording with no timings asks where to start.** Recommendation: show that recording's sections and let the person choose, rather than guess from section titles (P32).
12. **The companion's limit when two places exist.** Recommendation: use the leading place and name it on the sheet, with a link to the other (P36).
13. **Downloading the playing file so that read-along can start.** Recommendation: on Wi-Fi automatically; on mobile data ask once per book (P21).
14. **Moving from the stream to the checked download at the same millisecond.** Recommendation: yes, since both are the same address and the check is on the downloaded bytes (P22).
15. **"Skip checked LibriVox notices" on by default.** Recommendation: on, with "Play it" at every skip (P20).

## Notes on the plan

Things in the plan these rules had to read one way or found unsettled:

- The decision of 1 December 2026 makes a transcript the base for every recording, but section 7's label table still has three labels and lists "transcript" only as a state of the phone route, and Phase 4's check names only "Read-along ready" and "Audio only". The mockups show four labels: "Read-along ready", "Text available", "Transcript" and "Audio only", where "Audio only" means no transcript has been made yet. Section 1 still says the text is "not a machine transcript".
- Section 6 says the companion is off "for a recording that plays as audio only", and section 7 says it works from a transcript. P36 follows section 7 for recordings with a transcript.
- Section 8 lists what the Position stores but not the quote, the recording memory or the view place, which these rules need (confirm 1 to 3).
- The proposal considered verifying a stream against the prepared bytes. Android currently requires a matching local file (P21–P23).
