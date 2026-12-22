<div align="center">
  <img src="design/icon.svg" width="96" height="96" alt="An open book with the spoken line highlighted">
  <h1>Libretto</h1>
  <p><strong>Free audiobooks for Android</strong></p>
  <p>Read along with the narrator, sentence by sentence. Tap a line to hear it again.</p>
  <p>
    <a href="https://github.com/andrepaim/libretto/actions/workflows/ci.yml"><img src="https://github.com/andrepaim/libretto/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
    <img src="https://img.shields.io/badge/Android-10%2B-1D1915" alt="Android 10 or later">
    <img src="https://img.shields.io/badge/status-alpha-2D55A0" alt="Alpha release">
  </p>
  <p><a href="https://github.com/andrepaim/libretto/releases"><strong>Download&nbsp;APK</strong></a> · <a href="#install">Install</a> · <a href="#try-read-along">Read&nbsp;along</a> · <a href="#build-from-source">Build</a></p>
</div>

Libretto is an open-source player for LibriVox audiobooks. Search **21,941 recordings in 49 languages** offline, choose a narrator, then stream or download the audio. Listen, read and save bookmarks without an account.

<p align="center">
  <a href="docs/demos/library.png"><img src="docs/demos/library.png" width="46%" alt="Home with a saved place in The Mysterious Stranger and shelves of installed and downloadable read-alongs."></a>&emsp;<a href="docs/demos/player.png"><img src="docs/demos/player.png" width="46%" alt="John Greenman reading Chapter 2. The book is 8% complete, with 3 hours 26 minutes left. The slider controls the chapter."></a>
</p>
<p align="center"><sub>Home and Now playing · Sample library · Mark Twain’s <em>The Mysterious Stranger</em>, read by John Greenman</sub></p>

## Install

Libretto is in **alpha** for Android 10 and later (ARM64 and x86_64). See the [release notes](docs/releases/current.md) for recent changes.

1. Open [Releases](https://github.com/andrepaim/libretto/releases) and select the newest **Libretto** version. Under **Assets**, download `libretto-<version>.apk`. No GitHub account is required.
2. Open the APK on your device. If Android asks, allow your browser or file manager to install apps from this source.
3. Choose **Install** for a new installation or **Update** if you already have a published build. **Uninstalling erases local data**, including bookmarks, listening positions and downloads.

To check for a newer APK, go to **Settings → About Libretto → Check for updates**.

## Try read-along

Selected recordings come with synchronized book text. For other recordings, you can [make a transcript on your phone](#which-text-will-i-see).

Start with Dostoevsky’s *The Crocodile*, read by Tony Addison. The synchronized text comes with the app. Open the book under **Read-along ready** on Home and download the audio. Tap **Read**, then **Play**. The page follows the narrator once Libretto verifies the matching audio file.

Tap a sentence to play from there. Tap a name with a dotted underline to see its first mention offline. For a recap or an explanation, open the optional [ChatGPT companion](#chatgpt-companion).

<p align="center">
  <a href="docs/demos/read-along.png"><img src="docs/demos/read-along.png" width="46%" alt="The reader highlights the sentence being spoken in Chapter 2. Seppi, Nikolaus and Satan have dotted underlines."></a>&emsp;<a href="docs/demos/notable-passages.png"><img src="docs/demos/notable-passages.png" width="46%" alt="Notable passages lists three earlier selections from Chapters 1 and 2, with the most recent first."></a>
</p>
<p align="center"><sub>The blue highlight follows the voice. The three editor selections on the right are included in the updated Twain preview.</sub></p>

### Follow the passage in the screenshots

1. On Home, tap **Refresh** and look under **Available for read-along** for Mark Twain’s *Mysterious Stranger and Other Stories*.
2. Choose **John Greenman** and tap **Download complete book**. If you already have the audio, choose **Download read-along** to get just the text.
3. Tap **Read** and go to **Chapter 2**. Around **11:39** in Part 2, the stranger says “It is a good family”. Tap the sentence to hear it.

Greenman reads the first story in the collection. This download is a **Read-along preview**. Its automatic timing may drift from the narration.

### Revisit notable passages

In editions with saved selections, open **More options → Notable passages** in the reader. The list shows passages you’ve reached, most recent first. Tap one to read it in context without changing where the audio resumes.

All [ten published editions](https://github.com/andrepaim/libretto/releases/tag/read-along-v1) include notable passages. If you already have the book, tap **Refresh** on Home, open it under **Read-along ready** and choose **Update read-along** for your narrator. This also works for the bundled copy of *The Crocodile*. Your place and downloaded audio stay on the phone.

To [prepare highlights on your computer](docs/book-packs.md#optional-literary-highlights), open **Check** or **Preview** and choose **Highlights** beside a timing file or edition pack. Use Wikiquote, Wikipedia or pasted quotations. AI suggestions are optional. Click **Generate highlights**, review the sentences in this edition and choose **Save selection**. [View the desktop screen](docs/demos/prepare-highlights.png).

### Which text will I see?

| Feature | Read-along | Transcript |
| --- | --- | --- |
| Source | Project Gutenberg text matched to a particular recording | Speech recognition on your phone |
| Highlighted text | The spoken sentence | The spoken phrase |
| Availability | Selected recordings with synchronized text | Recordings without an installed read-along edition |
| Limits | Highlighting needs downloaded, verified audio | Names may be misspelled and timing can be approximate |

To make a transcript, download the audio and tap **Make transcript**. Choose **Tiny** (78 MB, faster) or **Base** (148 MB, usually more accurate). Libretto downloads the model once and transcribes in the background. Open **Transcript** in the player to read while it works. Tap a phrase to play from there.

## Listening and reading

- **Find a recording.** Search by title, author or description. Filter by language, length or genre. The catalog shipped with the app covers recordings as of 30 November 2026. New catalogs arrive with app updates. **Refresh** on Home checks for new synchronized editions.
- **Check the time left.** The bar under the title tracks the whole book. The slider below the chapter title moves within the chapter. Both the player and reader show the time left in the book at your playback speed when all remaining durations are known.
- **Control playback.** Change speed, set a sleep timer or use lock-screen and headset controls. **Switch recording** lets you change narrators. Libretto remembers your place in each recording.
- **Find a passage.** Search the book for a word or phrase. Tap the current chapter in the player to jump, or browse chapters in the reader without moving playback. Use **Return** after a player jump or **Undo** in the reader.
- **Save a bookmark.** Open **Bookmarks** in the player or reader, or long-press a sentence. Save an audio position or passage and add a private note.
- **Look up a character.** Open **More options → Characters** in the player, reader or transcript. Search by name or nickname. The offline index follows your place, even when you rewind. It can miss people or mistake other words for names, especially outside English.
- **Adjust the page.** In **Settings → Playback & reading**, change the theme, text size, character underlines or **Follow the voice**. The screen stays awake while audio plays with the reader or transcript open.

## ChatGPT companion

Tap **✦** in the player or reader, choose **Continue with ChatGPT** and finish signing in through your browser. Libretto charges no fee and requires no API key for the companion. Availability and usage limits depend on your ChatGPT account.

- **The story so far** recaps the book up to your place.
- **Ask about the book** answers questions about the story. You can also start a question from a bookmarked passage.
- **Who is this?** Tap an underlined name for an explanation, or long-press a name the index missed.
- **Explain this passage** helps with unfamiliar words, references or sentence structure. Long-press a sentence to ask.

Libretto pauses playback while you read an answer and resumes when you close it. The companion shows the last sentence or transcript position it can use. The model may already know the story, so **answers can contain mistakes or spoilers**.

[See sample replies for Chapter 2](docs/demos/README.md#companion-examples). The replies were written for the demo.

## Your data

Libretto has no server of its own. Your shelf, listening positions, bookmarks and notes stay on your device. Search and transcription run locally. Libretto never uploads the audio.

| Service | When the Android app connects |
| --- | --- |
| Internet Archive | To stream or download a recording, or fetch cover art for visible recordings |
| GitHub | To check for app updates, refresh the read-along list or download synchronized text |
| Hugging Face | To download the speech model you choose |
| OpenAI | To sign in and use the optional companion. Requests can include your question, previous answers you ask about, and book or transcript text up to your place. Bookmark notes are excluded. |

**Downloads and covers.** In **Settings → Library**, manage storage, disable **Automatic refresh** or enable **Wi-Fi only downloads**. This setting applies to audio downloads, covers, synchronized text and speech models. Streaming has separate controls. Covers load on unmetered connections, and Libretto caches up to 64 MiB for offline use. If artwork is unavailable, you’ll see a colored title tile.

**Companion.** Libretto encrypts ChatGPT sign-in tokens on the device. Signing out under **Settings → ChatGPT** removes local conversations and keeps your books, positions and recaps. Answer reports stay on your device.

**Desktop preparation.** AI selection is optional and off by default. You can run Ollama locally or use a separate OpenAI API key. Hosted selection sends timed book text to OpenAI and may incur API charges.

## Build from source

Use JDK 17, Android SDK Platform 36, Build Tools 35.0.0, NDK 27.2.12479018, and CMake 3.22.1. Set `ANDROID_HOME` to the SDK directory or set `sdk.dir` in `local.properties`.

```sh
git clone --recurse-submodules https://github.com/andrepaim/libretto.git
cd libretto
./gradlew :importer:test :core:test :build-logic:test :app:testDebugUnitTest :app:assembleDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. The debug app has its own application ID and signing key. It installs alongside the published app and keeps separate data. **The default build has no bundled book or catalog.**

### Include the release catalog and book

From the repository root, use curl and Python 3.11+ to download the public [build data](release/build-data.json). The unpacker verifies the archive and its files against the manifest. Run this step once with an empty or new destination directory.

```sh
mkdir -p data
curl -fL -o data/build-data.tar.gz \
  https://github.com/andrepaim/libretto/releases/download/build-data-2026-11-30/libretto-build-data-2026-11-30.tar.gz
PYTHONPATH=tools python3 -m libretto_tools.build_data unpack \
  --manifest release/build-data.json --archive data/build-data.tar.gz --dest data/release
```

Use the extracted paths for each build that needs the catalog and book.

```sh
LIBRETTO_PACK=data/release/recordings/11117/pack/11117.edition-pack.json \
LIBRETTO_CATALOG=data/release/published/2026-11-30 \
  ./gradlew :app:assembleDebug
```

## Project documentation

The [documentation index](docs/README.md) separates current guides from design history and research.

- [Screenshots and capture details](docs/demos/README.md) · [Android build and device tests](app/README.md) · [Release process](docs/releases.md)
- [Preparing read-along editions](docs/book-packs.md) · [Tool commands](docs/formats.md#commands) · [File formats](docs/formats.md)
- [Position rules](docs/position-rules.md) · [Design and mockups](design/README.md) · [Original proposal](docs/proposal.md)

## License and credits

Libretto is licensed under the [GNU General Public License v3.0 only](LICENSE). It shares code with [DistillPod](https://github.com/andrepaim/distillpod). The app includes the license and [third-party notices](THIRD_PARTY_NOTICES.md).

LibriVox volunteers narrate the recordings. Project Gutenberg supplies the source texts for read-along editions. Public-domain status can vary by country. On-device transcription uses Whisper through [whisper.cpp](https://github.com/ggml-org/whisper.cpp).

Libretto is an independent project. It is not affiliated with or endorsed by OpenAI, LibriVox, Project Gutenberg, or the Internet Archive. ChatGPT is a trademark of OpenAI. Project Gutenberg is a registered trademark of the Project Gutenberg Literary Archive Foundation.
