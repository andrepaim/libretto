Libretto 0.1.0-alpha.6 has the same features as alpha 5 and the fixes from two full reviews of the code: 162 problems found and fixed, each with a test. Most are invisible until something goes wrong (a damaged file, a lost connection, an account change); the few you can see are listed below. It is private: for the owner's phone only.

## Install

Download `libretto-0.1.0-alpha.6.apk` on the phone, open it and choose **Update**. It is signed with the same key as alphas 1 to 5, so it installs over alpha 5 and keeps your shelf, places, downloaded audio, transcripts, settings and ChatGPT connection. If Android says the app is not installed or conflicts with an existing package, stop: do not uninstall, because that deletes the app's data.

## What it has

- **One book with read-along.** *The Crocodile* by Fyodor Dostoyevsky, read by Tony Addison: the text follows the voice sentence by sentence, a tap on a sentence moves the audio there, and the place is kept across restarts.
- **The catalog of every LibriVox recording**, as of 30 November 2026, searched on the phone, offline. Any recording can be streamed or downloaded and played as audio only, with its own place and a list of its parts.
- **Transcripts made on the phone**, part by part, in the background, with a speech model downloaded once (Tiny, 78 MB, or Base, 148 MB).
- **The AI companion**, on your own ChatGPT account, given only the text before your place.

## What changed since alpha 5

- **A part that was waiting now plays.** In alpha 5, a part that was not yet on the phone and then arrived (its download finished, or streaming was allowed) could play as silence of the part's length while the player said "Streaming". It now opens the real audio.
- **The companion never goes past your place.** Several narrow paths that could send or show text after your place are closed: chapter subtitles, part titles not yet heard, a move back before reopening the Ask page, and the place used is where the audio actually stopped, not the last save.
- **Your conversation belongs to your ChatGPT account.** It is never shown to or sent for another account, and Sign out deletes it from the phone. Older conversations change in two ways. Questions about *The Crocodile* asked in alphas 2 to 5 are no longer shown or sent: they were made under rules that could include a chapter's subtitle. A conversation saved before this alpha has no recorded owner, so it is deleted at your next sign-in.
- **Damaged files are kept, not overwritten.** A shelf, place, download queue or transcript file the app cannot read is set aside or left alone instead of being replaced by an empty one, and an unreadable audio file no longer stops the app at launch.
- **Downloads.** "Wi-Fi only" is respected for every download, and a recording that has left the catalog is never downloaded, even in the background. A download resumed after a change on the server starts again instead of joining two versions of the file.
- **Screens.** Tapping a phrase in a transcript moves the audio there with an Undo. TalkBack reaches each sentence of the reader and the companion's "Who is this?". The companion's consent says "the transcript" when a transcript is what is sent.
- **The release pipeline** checks more: the version code must be above every earlier tag's, and the catalogs the build carries are checked more strictly.

## Known limits

- Not yet tried on a phone: a real download of a speech model, recognition's speed, battery and heat, the Base model, and Android 15's limit of six hours a day of background work. The speech model is loaded again for every window of recognition, which may cost time on the phone.
- All these fixes have run on emulators only (Android 10 and 15), not on a phone.
- At twice the normal font size, the bottom bar's "Home" and "My books" labels are flagged by a test as one pixel too large for their box; nothing has been seen on screen.
- Names come out of the recogniser spelled differently each time, and the first two and a half minutes of each part have whole-second times, so the highlight there is coarse.
- A recording on a shelf keeps the parts it was added with if the catalog later changes them. A recording whose file list changed resumes at the old millisecond, which may now be in another part.
- The catalog comes with the app; it is not refreshed from anywhere, because nothing is published yet. No rights rule has been applied to it.
- Reports of a companion answer stay on the phone; nothing receives them yet.
