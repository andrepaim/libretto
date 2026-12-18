<div align="center">
  <img src="design/icon.svg" width="96" height="96" alt="Libretto icon: an open book with the spoken line lit">
  <h1>Libretto</h1>
  <p><strong>Free classic audiobooks, with the book open in front of you.</strong></p>
  <p>LibriVox recordings, the text following the voice, and an AI companion that never tells you what comes next.</p>
  <p>
    <a href="https://github.com/andrepaim/libretto/actions/workflows/ci.yml"><img src="https://github.com/andrepaim/libretto/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
    <img src="https://img.shields.io/badge/Android-10%2B-1D1915" alt="Android 10 or later">
    <img src="https://img.shields.io/badge/status-personal%20alpha-2D55A0" alt="Personal alpha">
  </p>
  <p><a href="https://github.com/andrepaim/libretto/releases"><strong>Download the APK</strong></a> · <a href="docs/demos/README.md">Watch the tour</a> · <a href="#build-from-source">Build from source</a></p>
</div>

Libretto plays the free public-domain audiobooks of LibriVox, read by human volunteers. For a prepared book, the real text from Project Gutenberg follows the voice sentence by sentence. For any other book, a transcript made on your phone follows it phrase by phrase. Sign in with ChatGPT, and an AI companion answers questions about the book using only the part you have reached.

<table>
  <tr>
    <td align="center" width="50%">
      <strong>Read along</strong><br>
      <a href="docs/demos/read-along.png"><img src="docs/demos/read-along.png" width="320" alt="Seppi, Nikolaus and Satan are underlined as the reader highlights the sentence being spoken"></a>
    </td>
    <td align="center" width="50%">
      <strong>Who is Satan?</strong><br>
      <a href="docs/demos/who-is-satan.png"><img src="docs/demos/who-is-satan.png" width="320" alt="Satan’s first mention and a character explanation up to Chapter 2"></a>
    </td>
  </tr>
  <tr>
    <td align="center" width="50%">
      <strong>The story so far</strong><br>
      <a href="docs/demos/story-so-far.png"><img src="docs/demos/story-so-far.png" width="320" alt="A recap of the boys’ meeting with the stranger in the woods"></a>
    </td>
    <td align="center" width="50%">
      <strong>Ask about the book</strong><br>
      <a href="docs/demos/ask-about-the-book.png"><img src="docs/demos/ask-about-the-book.png" width="320" alt="The companion answers “Why do the boys trust Satan so easily?”"></a>
    </td>
  </tr>
</table>

All four screens show the same point in Chapter 2 of Mark Twain’s *The Mysterious Stranger*. The companion replies are examples written for these screenshots.

For example: open *The Crocodile* by Dostoevsky, tap **Play**, then **Read along**. The sentence being spoken is lit and the page follows it. Tap another sentence and the audio moves there. Close the app, and it reopens at the same sentence.

[Watch the one-minute tour](docs/demos/tour.mp4)

A one-minute tour: find a book, listen while the real text follows the voice, make a transcript for a book that has no prepared text, and ask the companion without being told what comes next.

## What your ChatGPT account adds

Sign in with ChatGPT inside Libretto, and the companion runs on the ChatGPT plan you already have. There is nothing to buy from Libretto and no API key to create. Requests count against your plan's usage allowance.

- **The story so far.** A recap up to your place.
- **Ask about the book.** Type a question. Answers use only the text before your place.
- **Who is this?** Tap an underlined name in the text or a row in **Characters**. When the companion is on, it explains who that person is up to your place. You can also long-press a name the index missed.
- **Explain this passage.** Long-press a sentence to have old words, references and long sentences explained, in English or your language.

Each feature stops at your place: the sentence you have reached in a prepared book, or what you have heard so far in a transcript. Every sheet says where that limit is. Asking pauses the book, and closing the answer plays it again. **Report this answer** is on every answer; for now the report is kept on the phone and sent nowhere.

## How it works

1. **Find a book.** Search by title, author or words from the description, or browse the shelves on **Home**. A book page lists its recordings, each with its reader, its length and a label: **Read-along ready**, **Transcript** or **Audio only**.
2. **Listen and read.** Tap **Play**. On a read-along ready recording, tap **Read along**. For a recording with **Download read-along**, tap it to install the synchronized text. For other recordings, tap **Download**, then **Make transcript**, and open **Transcript** in the player.
3. **Ask the companion.** Tap ✦ in the player or the reader, then **Continue with ChatGPT**. Sign in in your browser and return to the app.

## What works without ChatGPT

Libretto is a complete audiobook player on its own. Listening and reading never need an account.

- Search about 22,000 LibriVox recordings in 49 languages, on the phone and offline. Names are found with or without accents. Filter by language, length, genre and what a recording offers. Shelves: Read-along ready, Short reads under 2 hours, Popular, and by author, genre and language.
- Choose between recordings of the same book, and change reader later with **Switch recording**.
- Stream a book, or download it. Downloads resume and are checked; on mobile data Libretto asks first. **My books** shows the space the audio takes; **Delete audio** gives it back.
- The player: speed, a sleep timer (minutes or **End of chapter**), a list of the recording's parts to move between them, lock-screen and headset controls, and it resumes at your place.
- Read-along for prepared books: the lit sentence, a page that follows the voice, a tap on a sentence to play from there, text size and light or dark.
- **More → Characters** in the player, reader or transcript lists names in order of appearance up to your place. Search by name or nickname and tap to see the first mention. The index is built on your phone and works best with capitalized names in English. You can turn off **Highlight character names** in the text settings and still use the list.
- Transcripts made on the phone. Choose the Tiny model (78 MB, faster) or Base (148 MB, fewer mistakes), downloaded once. The work runs in the background, the part you are hearing first, says which parts are ready as it goes, and goes on from where it stopped if the app is killed. A part can be read while it is still being made. The transcript page follows the voice; tap a phrase to play from it.

## Limits to know first

- **Read-along editions.** *The Crocodile* comes with the app. Home lists additional editions under **Read-along downloads** when available. Audio downloads separately.
- **A transcript is not the book.** It misspells names, often differently each time, and has no chapters of its own, only the recording's parts. Its first two and a half minutes in each part are coarsely timed.
- **The catalog is a copy.** It comes inside the app and is LibriVox's catalog as of 30 November 2026. A newer one comes only with an update.
- **AI can be wrong.** Answers can miss context or make mistakes. Libretto controls the text it sends, not what the model already knows, and the model has read most classics. It can still give away what comes next.
- **Text goes to OpenAI.** The companion sends the book's text or the transcript up to your place, and what you ask. Nothing is sent unless you use the companion.
- **Your plan's allowance.** OpenAI decides which accounts may be used. Only the owner's ChatGPT account has been tried.
- **Personal alpha.** Tested only on the owner's Galaxy S22 Ultra and an Android 15 emulator.

Libretto is an independent open-source project. It is not affiliated with or endorsed by OpenAI, LibriVox, Project Gutenberg or the Internet Archive. ChatGPT is a trademark of OpenAI. Project Gutenberg is a registered trademark of the Project Gutenberg Literary Archive Foundation.

## Install

1. Download `libretto-<version>.apk` from the newest published alpha in [Releases](https://github.com/andrepaim/libretto/releases).
2. Open the APK on your phone and allow installation from your browser or file manager when Android asks. For an update, install over the existing app; **do not uninstall first**, or your places and downloads are lost.
3. Follow the steps in [How it works](#how-it-works).

Requires **Android 10+**; the APK includes ARM64 and x86_64. Published alphas keep one signing identity, so each update installs in place. CI debug builds use other keys and cannot update a published alpha.

A release includes the LibriVox catalog of 30 November 2026 and one prepared edition. [Additional editions](docs/book-packs.md) come from GitHub Releases.

## Your data

Your shelf, places, downloads, transcripts and the companion's answers stay on your phone. There is no Libretto server.

| Connection | Used for |
| --- | --- |
| GitHub Releases | Checking the read-along index and downloading editions you choose |
| Internet Archive | Streaming and downloading the audio |
| Hugging Face | The speech model, once, the first time you make a transcript |
| ChatGPT account, optional | The companion only: the text up to your place and what you ask |

The ChatGPT sign-in is kept encrypted on the phone. Transcripts are made from the downloaded audio on the phone and never leave it; audio is never uploaded. The catalog comes with the app, so searching contacts no one.

## Personal alpha status

Alpha 7 adds downloadable editions. The app is still in testing. See the [release notes](docs/releases/current.md) for installation instructions and known limits.

## Build from source

```sh
git clone --recurse-submodules https://github.com/andrepaim/libretto.git
cd libretto
./gradlew :importer:test :core:test :app:testDebugUnitTest :build-logic:test :app:assembleDebug
```

Use JDK 17, Android SDK 36, Build Tools 35.0.0, NDK 27.2.12479018 and CMake 3.22.1. Set `ANDROID_HOME` or create an ignored `local.properties`.

A build from source has no book and no catalog: Home says that no book is installed and Search finds nothing. To include them, point `LIBRETTO_PACK` at a prepared book (`*.edition-pack.json`) and `LIBRETTO_CATALOG` at a published catalog folder. The desktop tools in [`tools/`](tools/) make both from LibriVox, the Internet Archive and a Project Gutenberg mirror, and keep everything under the ignored `data/` folder; a prepared book also needs a person to check it.

```sh
LIBRETTO_PACK=data/recordings/11117/pack/11117.edition-pack.json LIBRETTO_CATALOG=data/published/2026-11-30 ./gradlew :app:assembleDebug
```

The tools' commands are listed in [docs/formats.md](docs/formats.md#commands); the app's build, tests and emulator checks in [app/README.md](app/README.md).

## Project references

- [Proposal and plan](docs/proposal.md)
- [Position rules](docs/position-rules.md)
- [File formats](docs/formats.md)
- [The Android app](app/README.md)
- [Release process](docs/releases.md)
- [Design: mockups, palette and icon](design/README.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md)

Libretto is a sibling of [DistillPod](https://github.com/andrepaim/distillpod), the AI podcast player by the same owner, and reuses some of its code.

## License and source

Libretto's own code (the app, `core/`, `importer/`, the build logic and the tools) is distributed under the **GNU General Public License, version 3 only** (GPL-3.0-only); see [LICENSE](LICENSE). Code copied from DistillPod keeps DistillPod's GPL-3.0-only terms and names the commit it came from. Third-party components keep their own licences: see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The app carries both files.

No audio, book text or speech model is part of the repository. The recordings are LibriVox's and the texts Project Gutenberg's, in the public domain in the USA; the speech models are converted from OpenAI's Whisper under the MIT License.
