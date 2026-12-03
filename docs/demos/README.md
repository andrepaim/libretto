# Watch Libretto

A short, silent video with captions shows the real Android interface. It was recorded on an
Android emulator from a debug build of Libretto 0.1.0-alpha.4 (source `@SOURCE@`), and the captions
were added afterwards. The book is LibriVox's recording of Dostoyevsky's *The Crocodile*; the
companion's answer is a supplied example, not a ChatGPT answer. No account was signed in and no
request was made to OpenAI.

## The tour

[Watch the tour](tour.mp4) (@LENGTH@ s, silent).

1. **Find a book.** Home shows shelves from the catalog of every LibriVox recording, which is on
   the phone. Tap **Search** and type *crocodile*; *The Crocodile* is the first result, labelled
   **Read-along ready**. Its page lists **Recordings · 2**: Tony Addison's, **Read-along ready**,
   and Phillip Cryan's, **Audio only**.
2. **Listen while the text follows the voice.** With Tony Addison's recording chosen, tap
   **Read**. The reader opens at your place in chapter I. Tap **Play** in the dock: the sentence
   being read is lit, and the page keeps it in view.
3. **Make a transcript for a recording with no text.** On Phillip Cryan's recording, tap
   **Make transcript**. The sheet **Make a transcript** says what will happen and offers the
   **Tiny** and **Base** speech models; tap **Make transcript**. The line under the recording
   changes to **Making the transcript · 0%**. Choose that recording, tap **Play** and, when asked
   **Where should Phillip Cryan start?**, **From the beginning**. In the player tap
   **Transcript**: the transcript made so far is there, and the phrase being spoken is lit as it
   is read.
4. **Ask the companion.** Back in *The Crocodile*'s reader, tap **✦**. The companion's sheet
   says where it stops: **Up to your place: I, “On the thirteenth of January of…”**. Tap
   **Ask about the book**, type *Who is Ivan Matveitch?* and send it. While it waits it says
   **Reading the book up to your place…**; the answer then arrives, and it keeps to what the book
   has said before your place.

### What was real and what was staged

The interface is the real app, wired as it ships, running on the emulator `Libretto_api35`
(Android 15) in airplane mode, so nothing was streamed or downloaded. What was put on the
emulator by hand: the build carries the prepared edition of *The Crocodile* and the catalog of
30 November 2026; the four MP3 files of each recording (LibriVox 11117, read by Tony Addison,
and 16158, read by Phillip Cryan) and the tiny speech model were copied into the app's storage
before the recording, where the app checked them as it checks a download. The read-along timing
is the prepared edition's. The transcript in scene 3 was made on the emulator by the app, from
the audio, during the recording; the text shown is what the tiny model heard, misspellings
included. The places were set beforehand: *The Crocodile* at the first sentence of chapter I
(with **Play from here**), Phillip Cryan's recording at its start.

The companion scene is staged. The ChatGPT account and the requests to it were the app's own
stand-ins (`fake/FakeAccount` and `fake/FakeGateway`), so the sheet shows the account as
connected (**Using ChatGPT plan**) although no account exists, and **Continue with ChatGPT** was
never pressed. The real companion built the request from the book's text up to the place, and
the walkthrough checked that nothing past the place was in it (the text sent ends
“@REQUEST_ENDS@”). The stand-in gateway sent nothing anywhere and answered with a fixed example
written for this video from that first sentence. A real answer comes from ChatGPT on the
person's own account, takes longer, may differ and may be wrong; see the companion in
[the proposal](../proposal.md).

The video is silent: the emulator has no sound, so you cannot hear the voice the highlight
follows. The recording is cut: waiting is left out between steps, so the transcript appears
sooner than it does (on this emulator the tiny model hears about six minutes of audio a minute),
and the scenes were recorded one after another in the order find, read along, companion,
transcript. Taps are shown by Android's **Show taps**. The status bar is Android's demonstration
mode: a fixed clock, a full battery, no notifications.

## Screenshots

Select an image for its full-size view. These are unretouched emulator captures from the same
session, in the light theme, with Android's demonstration clock and battery.

| Home | Search |
| --- | --- |
| <img src="home.png" width="260" alt="Home with the Continue card for The Crocodile and the Read-along ready and Short reads shelves"> | <img src="search.png" width="260" alt="Search for crocodile: 12 books, The Crocodile first with the Read-along ready label"> |

| The book's page | Read along |
| --- | --- |
| <img src="book.png" width="260" alt="The Crocodile's page with its two recordings: Tony Addison, Read-along ready, and Phillip Cryan, Audio only, with Make transcript"> | <img src="reader.png" width="260" alt="The reader at chapter I, the sentence being read lit in blue, the dock playing Part 1"> |

| Transcript | Companion |
| --- | --- |
| <img src="transcript.png" width="260" alt="The transcript page of Phillip Cryan's recording, made on the phone, with the phrase being spoken lit"> | <img src="companion.png" width="260" alt="Ask about the book: the question Who is Ivan Matveitch? and the supplied example answer, up to the place in chapter I"> |

## Make it again

After a change to the interface, record and render the tour again. Use an emulator with nothing
of yours on it: the capture clears Libretto's data on it, and it refuses a device that is not an
emulator. The walkthrough is
[`DocsTourWalkthrough`](../../app/src/androidTest/java/io/github/andrepaim/libretto/DocsTourWalkthrough.kt);
it runs only when asked, so the ordinary device tests skip it. The command is
[`libretto_tools.docs_tour`](../../tools/libretto_tools/docs_tour.py).

```sh
# The build with the prepared book and the catalog, and its test APK
LIBRETTO_PACK=data/recordings/11117/pack/11117.edition-pack.json LIBRETTO_CATALOG=data/published/2026-11-30 \
    ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest

# Record (an emulator started as in app/README.md; its serial below)
cd tools
.venv/bin/python -m libretto_tools.docs_tour capture --serial emulator-5584 \
    --apk ../app/build/outputs/apk/debug/app-debug.apk \
    --test-apk ../app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    --book-audio ../data/recordings/11117/audio --other-audio ../data/recordings/16158/audio \
    --model ../data/models/ggml-tiny.bin --out /tmp/libretto-tour

# Cut, caption and encode (an FFmpeg with libx264 and libass)
.venv/bin/python -m libretto_tools.docs_tour render --raw /tmp/libretto-tour --out ../docs/demos --ffmpeg ffmpeg
```

The capture takes about @CAPTURE@ minutes, most of it the first take-in of the catalog. The
captions, their timing and the cuts are in `PLAN` at the top of the command's file; the marks
it cuts at are written by the walkthrough. Look at the frames of a new video before you commit
it: the captions must not cover what they describe, the lit sentence must be the one being read,
and nothing personal may be on the screen. Keep the raw recordings out of Git.
