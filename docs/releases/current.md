Libretto 0.1.0-alpha.5 is the first alpha built and published by the release pipeline. It is alpha 4 built as a release instead of a debug build, with a list of parts in the player and a transcript's progress said part by part. It is private: for the owner's phone only.

## Install

Download `libretto-0.1.0-alpha.5.apk` on the phone, open it and choose **Update**. It is signed with the same key as alphas 1 to 4, so it installs over alpha 4 and keeps your shelf, places, downloaded audio, transcripts, settings and ChatGPT connection. If Android says the app is not installed or conflicts with an existing package, stop: do not uninstall, because that deletes the app's data.

## What it has

- **One book with read-along.** *The Crocodile* by Fyodor Dostoyevsky, read by Tony Addison: the text follows the voice sentence by sentence, a tap on a sentence moves the audio there, and the place is kept across restarts.
- **The catalog of every LibriVox recording**, as of 30 November 2026: 21,941 recordings in 20,759 works and 49 languages, searched on the phone, offline, with or without accents. Home has shelves (read-along ready, short reads, popular, by author, genre and language). Any recording can be streamed or downloaded and played as audio only, with its own place.
- **Transcripts made on the phone.** For a recording without a prepared text, **Make transcript** on its page or in the player turns its downloaded audio into text, on the phone, with a speech model downloaded once (Tiny, 78 MB, or Base, 148 MB, waiting for Wi-Fi unless you allow mobile data). The work goes on in the background with a notification, and after the app is killed, from where it stopped. The transcript page follows the voice phrase by phrase, and a tap jumps there.
- **The AI companion**, on your own ChatGPT account: the story so far, questions about the book, Who is this?, Explain this passage. It is given only the text before your place, from the book or from the transcript.

## What changed since alpha 4

- **Parts.** The player's Contents button opens **Parts**: every part of the recording with its title and length, whether its audio is on the phone, and whether its transcript is ready, being made or waiting. A tap goes to that part.
- **A transcript says where it stands.** Instead of one percent for the whole book: "Making the transcript · Part 2 of 18 · 40%", the part's title, an estimate for the part being made once the pace has been measured, and "Part 1 can be read now · 1 of 18 parts ready". The part you are listening to can be read as soon as its first text exists, about half a minute of audio in. The notification says the same.
- It is a release build: not debuggable, and without the debug-only permission for plain HTTP to the phone's own address that the device tests use. Nothing you see should differ.
- It is built, signed and checked by GitHub Actions from the tagged source, and the release carries the corresponding source.

## Known limits

- Not yet tried on a phone: a real download of a speech model, recognition's speed, battery and heat on the phone, the Base model, and Android 15's limit of six hours a day of background work.
- Names come out of the recogniser spelled differently each time ("Ivan Mottvage" for Ivan Matveitch), and the first two and a half minutes of each part have whole-second times, so the highlight there is coarse.
- The list of parts and the new progress lines have run only on emulators (Android 10 and 15). The estimate was not watched on a device while the book was playing after its last correction.
- The transcripts' size in My books is stale until My books is opened again; the companion's consent says "the book's text" when a transcript is sent; the transcript page's top bar sometimes names the part above the one in view.
- The catalog comes with the app; it is not refreshed from anywhere, because nothing is published yet. No rights rule has been applied to it.
- Reports of a companion answer stay on the phone; nothing receives them yet.
