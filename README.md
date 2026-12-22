<div align="center">
  <img src="design/icon.svg" width="96" height="96" alt="An open book with the spoken line highlighted">
  <h1>Libretto</h1>
  <p><strong>Free classic audiobooks, with the book open in front of you.</strong></p>
  <p>Follow the narrator sentence by sentence. Tap a line to hear it again.</p>
  <p>
    <a href="https://github.com/andrepaim/libretto/actions/workflows/ci.yml"><img src="https://github.com/andrepaim/libretto/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
    <img src="https://img.shields.io/badge/Android-10%2B-1D1915" alt="Android 10 or later">
    <img src="https://img.shields.io/badge/status-alpha-2D55A0" alt="Alpha release">
  </p>
  <p><a href="https://github.com/andrepaim/libretto/releases"><strong>Download&nbsp;APK</strong></a> · <a href="#install">Install</a> · <a href="#build-from-source">Build&nbsp;from&nbsp;source</a></p>
</div>

Libretto is an open-source audiobook player for Android. Search the LibriVox catalog offline, choose a narrator, and stream or download a recording. Listening, reading, character lookup, and bookmarks work without an account.

With the optional [ChatGPT companion](#chatgpt-companion), you can ask about a passage or catch up on the story so far. Libretto limits the text it shares to your place in the book.

<p align="center">
  <a href="docs/demos/read-along.png"><img src="docs/demos/read-along.png" width="46%" align="middle" alt="Read along — the spoken sentence is highlighted and the names Seppi, Nikolaus and Satan are underlined."></a>&emsp;<a href="docs/demos/who-is-satan.png"><img src="docs/demos/who-is-satan.png" width="46%" align="middle" alt="Who is Satan? Tapping the name shows its first mention and explains who the stranger is."></a>
</p>
<p align="center">
  <a href="docs/demos/story-so-far.png"><img src="docs/demos/story-so-far.png" width="46%" align="middle" alt="The story so far — a recap of the boys’ meeting with the stranger in the woods."></a>&emsp;<a href="docs/demos/ask-about-the-book.png"><img src="docs/demos/ask-about-the-book.png" width="46%" align="middle" alt="Ask about the book — the companion answers “Why do the boys trust Satan so easily?”"></a>
</p>
<p align="center">
  <em>The Mysterious Stranger</em> by Mark Twain<br>
  <sub>Chapter 2 · Companion replies written for this demo</sub>
</p>

## Install

Libretto is in **alpha** for Android 10 and later (ARM64 and x86_64). See the [release notes](docs/releases/current.md) for recent changes.

1. Open [Releases](https://github.com/andrepaim/libretto/releases) and select the newest **Libretto** version. Under **Assets**, download `libretto-<version>.apk`. No GitHub account is required.
2. Open the APK on your device. If Android asks, allow your browser or file manager to install apps from this source.
3. Choose **Install** for a new installation or **Update** if you already have a published build. **Uninstalling erases local data**, including bookmarks, listening positions, and downloads.

To check for a newer APK, go to **Settings → About Libretto → Check for updates**.

## Try read-along

The APK includes synchronized text for Tony Addison’s recording of Dostoevsky’s *The Crocodile*. Open it under **Read-along ready** on Home, download the audio, then tap **Read** and **Play**. The page follows the narrator. Tap another sentence to play from there, or tap a name with a dotted underline to see its first mention.

### Follow the passage in the screenshots

1. On Home, look under **Available for read-along** for Mark Twain’s *Mysterious Stranger and Other Stories*. Tap **Refresh** if the list is empty.
2. Choose John Greenman’s recording and tap **Download complete book**. If you already have the audio, choose **Download read-along**.
3. Tap **Read** and select **Chapter 2**. Look for the passage where Satan tells the boys about his family.

Greenman reads the first story in the collection. This edition is a **Read-along preview**. Its timings are automatic and may drift from the narration.

### Which text will I see?

| Feature | Read-along | Transcript |
| --- | --- | --- |
| Source | Project Gutenberg text matched to a particular recording | Speech recognition on your device |
| Highlight | The spoken sentence | The spoken phrase |
| Availability | Selected recordings with synchronized text | Recordings without an installed read-along edition |
| Limits | Highlighting needs downloaded, verified audio | Names may be misspelled and timing can be approximate |

To make a transcript, download the audio and tap **Make transcript**. Choose **Tiny** (78 MB, faster) or **Base** (148 MB, usually more accurate). Libretto downloads the model once and transcribes in the background. Open **Transcript** in the player to read while it works. Tap a phrase to play from there.

## Listening and reading

- **Find a recording.** Search by title, author, or description. The bundled catalog covers 21,941 recordings in 49 languages as of 30 November 2026. App updates supply newer catalogs. **Refresh** on Home checks for additional read-along editions.
- **Control playback.** Change speed, set a sleep timer, or use lock-screen and headset controls. Libretto saves your place for each recording. **Switch recording** lets you change narrators.
- **Find a passage.** Tap the current chapter in the player to jump, or browse chapters in the reader without moving playback. Search a read-along book for a word or phrase. Use **Return** after a player jump or **Undo** in the reader.
- **Revisit notable passages.** In a read-along edition with [selected passages](docs/book-packs.md#optional-literary-highlights), open **More → Notable passages** to browse selections up to your place.
- **Save a bookmark.** Open **Bookmarks** in the player or reader, or long-press a sentence. You can save an audio position or a passage and add a private note.
- **Look up a character.** Open **More → Characters** in the player, reader, or transcript. Search by name or nickname. The list only shows names up to your place, even when you rewind. Libretto can miss names, especially outside English.
- **Adjust the page.** In **Settings → Playback & reading**, change the theme, text size, character underlines, or **Follow the voice**. The screen stays awake during playback while the reader or transcript is open.

## ChatGPT companion

Tap **✦** in the player or reader, choose **Continue with ChatGPT**, and finish signing in through your browser. Libretto charges no fee and requires no API key. Availability and usage limits depend on your ChatGPT account.

- **The story so far** recaps the book up to your place.
- **Ask about the book** answers questions about the story. You can also start a question from a bookmarked passage.
- **Who is this?** Tap an underlined name for an explanation, or long-press a name the index missed.
- **Explain this passage** helps with unfamiliar words, references, or sentence structure. Long-press a sentence to ask.

Libretto pauses playback while you read an answer and resumes when you close it. The companion shows the last sentence or transcript position it can use. The model may already know the story, so **answers can contain mistakes or spoilers**.

## Your data

Libretto has no server of its own. Your shelf, listening positions, bookmarks, and notes stay on your device. Search and transcription run locally. Libretto never uploads the audio.

| Service | When Libretto connects |
| --- | --- |
| Internet Archive | To stream or download a recording, or fetch artwork for visible recordings |
| GitHub | To check for app updates, refresh the read-along list, or download synchronized text |
| Hugging Face | To download the speech model you choose |
| OpenAI | To sign in and use the optional companion. Requests can include your question, previous answers you ask about, and book or transcript text up to your place. Bookmark notes are excluded. |

In **Settings → Library**, you can disable **Automatic refresh**, restrict downloads to Wi-Fi, and manage storage. The Wi-Fi setting does not restrict streaming.

Libretto downloads LibriVox covers on unmetered connections and keeps up to 64 MiB of artwork in the app cache for offline use. Wi-Fi only downloads also restrict covers to Wi-Fi. When a cover is missing or the cache has been cleared, the title appears on a colored tile.

Libretto encrypts your ChatGPT sign-in tokens on the device. Signing out under **Settings → ChatGPT** removes local companion conversations and keeps your books, positions, and recaps. If you report an answer, Libretto saves the report locally. It does not send it to the developer.

## Build from source

Use JDK 17, Android SDK Platform 36, Build Tools 35.0.0, NDK 27.2.12479018, and CMake 3.22.1. Set `ANDROID_HOME` to the SDK directory or set `sdk.dir` in `local.properties`.

```sh
git clone --recurse-submodules https://github.com/andrepaim/libretto.git
cd libretto
./gradlew :importer:test :core:test :build-logic:test :app:testDebugUnitTest :app:assembleDebug
```

The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. It uses a different signing key from published releases and cannot update them in place. **The default build has no bundled book or catalog.**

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

- [Android build and device tests](app/README.md) · [Release process](docs/releases.md)
- [Preparing read-along editions](docs/book-packs.md) · [Tool commands](docs/formats.md#commands) · [File formats](docs/formats.md)
- [Position rules](docs/position-rules.md) · [Design and mockups](design/README.md) · [Original proposal](docs/proposal.md)

## License and credits

Libretto is licensed under the [GNU General Public License v3.0 only](LICENSE). It shares code with [DistillPod](https://github.com/andrepaim/distillpod). The app includes the license and [third-party notices](THIRD_PARTY_NOTICES.md).

LibriVox volunteers narrate the recordings. Project Gutenberg supplies the source texts for read-along editions. Public-domain status can vary by country. On-device transcription uses Whisper through [whisper.cpp](https://github.com/ggml-org/whisper.cpp).

Libretto is an independent project. It is not affiliated with or endorsed by OpenAI, LibriVox, Project Gutenberg, or the Internet Archive. ChatGPT is a trademark of OpenAI. Project Gutenberg is a registered trademark of the Project Gutenberg Literary Archive Foundation.
