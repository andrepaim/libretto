# Libretto for Android

This guide covers the Android module, how it gets its data, and how to test it. For a signed APK and a first read-along, see [Install](../README.md#install) and [Try read-along](../README.md#try-read-along). See the [release notes](../docs/releases/current.md) for the latest published changes.

Libretto uses Kotlin, Jetpack Compose, Material 3, and Media3. The application ID is `io.github.andrepaim.libretto`; debug builds are `io.github.andrepaim.libretto.debug`, so they install beside a published alpha and never over it. The [Android build](build.gradle.kts) targets API 35 and supports API 29 and later on `arm64-v8a` and `x86_64`. [gradle.properties](../gradle.properties) sets the version name and code.

## Build

Run commands from the repository root. Use JDK 17 and set `ANDROID_HOME` to the Android SDK directory. The commands below assume the SDK command-line tools are on your path.

```sh
git submodule update --init --recursive
sdkmanager 'platforms;android-36' 'build-tools;35.0.0' 'ndk;27.2.12479018' 'cmake;3.22.1'
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

The APKs are `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`. The native bridge requires the pinned whisper.cpp submodule even when you only plan to stream audio. CMake compiles `liblibretto_whisper.so` for both supported ABIs with 16 KB page alignment. Debug builds keep native inference optimized.

### Build with a book and catalog

A plain debug build includes **neither a book nor a searchable catalog**. This is the expected configuration for CI and fixture-based tests. To reproduce the library in the published app, [download and verify the public data bundle](../README.md#include-the-release-catalog-and-book). After unpacking it into `data/release/`, use these inputs for each build that needs them.

```sh
LIBRETTO_PACK=data/release/recordings/11117/pack/11117.edition-pack.json \
LIBRETTO_CATALOG=data/release/published/2026-11-30 \
  ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

| Input | What the build does |
| --- | --- |
| `LIBRETTO_PACK` or `-PlibrettoPack` | Validates one reviewed edition with `PackCheck`. Copies it to `assets/pack/` with the recording metadata when present two directories above the pack. |
| `LIBRETTO_CATALOG` or `-PlibrettoCatalog` | Reads a published directory containing `prepared/catalog.json` and `one-file/catalog.json`. Validates the small catalog and builds the compact catalog and its manifest under `assets/catalog/`. |
| `LIBRETTO_CATALOG_JSON=true` | Also bundles the large JSON catalog for device benchmarks. Leave this unset for normal builds. |

Paths are relative to the repository root unless absolute. Gradle properties take precedence over environment variables. The [build logic](../gradle/build-logic/) writes generated assets under `app/build/`. A release includes Tony Addison’s edition of *The Crocodile* and the catalog specified in the [manifest](../release/build-data.json). Audio and speech models download separately.

## Install

For development, use a dedicated `Libretto_api29` or `Libretto_api35` emulator. The following examples assume an existing API 35 AVD, a free port 5580, and a single shell. If it is already running, set `serial` to its actual emulator serial and skip the launch command.

```sh
serial=emulator-5580
adb="$ANDROID_HOME/platform-tools/adb"
"$ANDROID_HOME/emulator/emulator" -avd Libretto_api35 -port 5580 -no-audio -no-boot-anim &
"$adb" -s "$serial" wait-for-device
"$adb" -s "$serial" emu avd name
```

Confirm the name and wait for Android to finish booting. Install the builds you just made.

```sh
"$adb" -s "$serial" install -r app/build/outputs/apk/debug/app-debug.apk
"$adb" -s "$serial" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

A local debug build normally has a different signing key from a published alpha. If Android reports a signature conflict, use a separate emulator. Uninstalling deletes the app’s private data. See [Releases](../docs/releases.md) for signing and update checks.

## Test

### Local checks

```sh
./gradlew :importer:test :core:test :build-logic:test :app:testDebugUnitTest :app:lintDebug
```

The [CI workflow](../.github/workflows/ci.yml) also runs the Python tests and assembles both debug APKs. Instrumented tests require an emulator and run separately.

### Device tests

Use the serial set above. Gradle builds and installs the debug APKs again, so include the data variables if you need a populated library. Use a disposable AVD because tests can change app storage.

```sh
ANDROID_SERIAL="$serial" ./gradlew :app:connectedDebugAndroidTest
```

For a slow emulator or a single test, install both APKs as above and call the runner directly.

```sh
app=io.github.andrepaim.libretto.debug   # the debug build's application ID
package=io.github.andrepaim.libretto     # the test classes' package
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
"$adb" -s "$serial" shell am instrument -w -e class "$package.playback.PlaybackServiceTest" "$runner"
```

[Device tests](src/androidTest/java/io/github/andrepaim/libretto/) include the following checks.

| Test | Coverage and requirements |
| --- | --- |
| `AppLaunchTest`, `LargeTextTest`, `TranscriptScreensTest` | Navigation, accessibility at large font sizes, and transcript states using fixtures. |
| `ChapterNavigationTest`, `LibrarySettingsTest` | Chapter controls and the library settings UI. |
| `RealCompanionDeviceTest` | Builds requests from a test edition and checks the reading limit using a stand-in gateway. No ChatGPT account is needed. |
| `playback.StreamingPlaybackTest` | Uses a loopback HTTP server to exercise redirects, range requests, dropped connections, and network policy. |
| `catalog.CatalogDeviceTest`, `catalog.KeptCatalogDeviceTest` | Compare the fixture store across desktop and Android. The latter test needs an installed full catalog. |
| `catalog.CatalogStagesBenchmark` | Measures catalog processing. For JSON stages, build with the catalog and `LIBRETTO_CATALOG_JSON=true`. Select stages with `-e stages check,build,takein,store` and inspect the `LibrettoBench` log tag. |

### Speech and restart tests

Activate the [tools environment](../docs/formats.md#commands) in the same shell. The next commands use the default `data/` directory and fetch the Tiny model for the emulator. The recognition tests skip without a readable model. Use the same serial, `app`, `package`, and runner throughout.

```sh
python -m libretto_tools.fetch model tiny
"$adb" -s "$serial" shell mkdir -p /data/local/tmp/libretto-speech
"$adb" -s "$serial" push data/models/ggml-tiny.bin /data/local/tmp/libretto-speech/ggml-tiny.bin
"$adb" -s "$serial" shell am instrument -w -e class "$package.speech.SpeechDeviceTest" "$runner"
```

`SpeechDeviceTest` uses the submodule’s JFK samples. The end-to-end test uses a local archive, the real player, and the transcript service. Run these methods in order without rebuilding or clearing data between them.

```sh
test_class="$package.transcripts.TranscriptEndToEndTest"
"$adb" -s "$serial" shell am instrument -w -e class "$test_class#aMadeTranscriptFollowsTheVoice" "$runner"
"$adb" -s "$serial" shell am force-stop "$app"
"$adb" -s "$serial" shell am instrument -w -e class "$test_class#theTranscriptGoesOnAfterTheAppWasKilled" "$runner"
```

### Screenshots

`ScreenshotTour` exercises the basic book flow. The `screenshots` argument sets the filename prefix. It does not select a theme or recreate the [Mark Twain gallery](../docs/demos/README.md).

```sh
"$adb" -s "$serial" shell am instrument -w -e class "$package.ScreenshotTour" -e screenshots smoke "$runner"
"$adb" -s "$serial" pull "/sdcard/Android/data/$app/files/screens" app/build/screens
```

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Search is empty after a local build | Check `LIBRETTO_CATALOG` and the Gradle invocation that last installed the APK. The full store is installed in the background on first launch. Check logcat under `Libretto` for import errors. |
| A read-along is missing | Check the exact narrator and recording ID, then **Settings → Library → Refresh available books**. A catalog update and an edition refresh use separate sources. |
| Audio plays without a highlight | Confirm the edition is installed and the current audio part has downloaded and passed verification. Narrator introductions and pauses can have no matching text. |
| A download is waiting | Check **Wi-Fi only downloads**, the recording’s mobile data permission, available space, and whether the catalog still lists the recording. |
| A transcript stops after Android ends the service | Reopen Libretto. Progress resumes from the last saved window. Check the chosen model, downloaded parts, and any failure shown under **My books**. |
| A saved place cannot be read | The position store preserves a rejected file as `<id>.json.refused`. Check the `Libretto` log and retain the file for diagnosis. |

## How the app works

Paths below are relative to the [Kotlin package](src/main/java/io/github/andrepaim/libretto/). [AppContainer](src/main/java/io/github/andrepaim/libretto/AppContainer.kt) connects the screens to the open recording, playback service, downloads, transcription, and companion. [Core](../core/src/main/kotlin/libretto/core/) implements the platform-independent rules. The [importer](../importer/) supplies the text and word normalization shared with the desktop tools.

### Library and editions

The catalog groups recordings of a work for display. The shelf, downloads, bookmarks, and saved places use the **LibriVox recording ID**. A different narrator can have different files, timings, and progress.

- `catalog/AppCatalog` makes the small prepared catalog available while installing the full compact store. A failed import keeps the usable catalog. Search runs locally. A newer catalog comes with an app update.
- `data/BookPacks.kt` fetches a separate [read-along index](../docs/book-packs.md). Home’s **Refresh** checks that index. **Settings → Library** controls automatic refresh, Wi-Fi downloads, and storage. **Settings → About Libretto → Check for updates** checks for APK releases.
- **Read-along ready** means the synchronized text is installed. **Available for read-along** lists additional downloads. **Download complete book** installs the matching text and queues missing audio. **Download read-along** installs just the text. A preview has automatic timings without a listening review and skips no audio.
- `recordings/RecordingLibrary` switches the open recording and saves its place. If a full catalog drops a recording, its local audio stays playable. Libretto withholds remote addresses for unlisted recordings. The smaller catalog alone cannot establish removal.

### Downloads and playback

`download/DownloadQueue` runs audio downloads one recording at a time with WorkManager. Transfers resume using HTTP ranges and validators. The worker checks the [recording’s listing](../docs/formats.md#19-the-catalogs-word-for-downloads-filesdownload-listingtxt) before downloading. Canceling preserves completed parts. **Delete audio** removes the recording’s local audio but preserves the saved place.

`playback/PlaybackService` uses Media3 for app, notification, lock-screen, and headset controls. A missing part can stream when permitted. Streaming is audio only. The synchronized highlight and checked notice skips require a local file that matches the edition. A checksum recorded locally for a download without a published hash can detect later changes but cannot establish a match to a prepared recording.

`data/SavingPlayer.kt` applies the [position rules](../docs/position-rules.md) to playback events. It saves on seeks, part changes, interruptions, backgrounding, and periodically during playback. A reader-initiated seek preserves the position already chosen in the reader. Restarting restores the position paused.

### Reading, bookmarks, and characters

Browse chapters or search results in the reader without changing your place. Selecting Play on a timed passage moves playback. The player’s chapter controls jump directly and offer **Return**. Reader jumps offer **Undo**. Chapter navigation uses verified text timings where possible and recording parts otherwise.

`ui/bookmarks/` stores exact audio times and edition-specific sentences separately. A bookmark can acquire a matching text or audio target after a download. The note stays private even when asking about the passage.

`ui/characters/` builds a local index up to the current place. Rewinding shortens the index. Scrolling ahead does not extend it. Tap a dotted name in the reader or transcript for the first mention and aliases. **More → Characters** also works with underlines disabled. Tap elsewhere in a timed sentence or phrase to play it.

**Settings → Playback & reading** controls speed, checked notice skips, name highlighting, text size, theme, and following the voice. During playback the reader and transcript keep the screen awake. Pausing or leaving those screens restores normal timeout behavior.

### Companion and privacy

`ai/` handles ChatGPT sign-in, encrypted token storage, and requests. `companion/` connects the book and the current position to the companion logic in core. The app limits submitted book text to the saved place or transcript phrases completed by the listening position. Requests can include questions and prior exchanges. The model may know later events independently.

**Settings → ChatGPT** manages the connection. Signing out clears local conversations and keeps recaps. Answer reports stay on the device. See [Your data](../README.md#your-data) and the [companion file formats](../docs/formats.md#14-companion-stores-on-the-phone).

### Speech and transcripts

`speech/` decodes downloaded audio on the device, mixes it to 16 kHz mono, and passes windows to whisper.cpp through the [native bridge](src/main/cpp/). The first window is 30 seconds, then two minutes. A phrase cut by a window boundary can be recognized again in the next window. Resuming decodes from the beginning and discards samples up to the saved checkpoint to avoid imprecise MP3 seeks.

**Make transcript** needs downloaded audio and a speech model. Tiny (78 MB) is faster. Base (148 MB) generally makes fewer mistakes. The phone downloads the chosen model from Hugging Face and checks its SHA-256. Audio stays local. The optional companion can send transcript text up to your place.

`transcripts/AppTranscripts.kt` shares the queue across the app and service. The current part takes priority. Completed phrases are readable during recognition. `TranscriptService` uses the `mediaProcessing` foreground service type for recognition on Android 15+, and `dataSync` on older versions and during model downloads. After a timeout or process death, reopening the app lets queued work resume from the last saved window.

For a desktop check of the bridge, use CMake 3.22.1 or later and a C++17 compiler.

```sh
cmake -S app/src/main/cpp -B app/build/host-bridge -DCMAKE_BUILD_TYPE=Release
cmake --build app/build/host-bridge --target bridge_test -j 4
app/build/host-bridge/bridge_test
# Optional recognition test after fetching Tiny
app/build/host-bridge/bridge_test data/models/ggml-tiny.bin third_party/whisper.cpp/samples/jfk.wav
```

## Storage

Paths below are relative to Android’s private `filesDir`. See [File formats](../docs/formats.md) for schemas and validation.

| Path | Contents |
| --- | --- |
| `library/shelf.json`, `catalog/` | Shelf metadata and local catalog store |
| `editions/` | Cached index and downloaded edition packs |
| `places/<id>.json`, `bookmarks/<id>.json` | Resume and view positions, separate bookmark targets and notes |
| `audio/<id>/` | Audio parts and `verified.tsv` |
| `download-queue.txt`, `download-answers.properties`, `download-listing.txt` | Pending downloads, mobile data permissions, and listing status |
| `transcripts/`, `speech/models/` | Transcript data, queue, and speech models |
| `companion/<id>/`, `companion/reports.jsonl` | Recaps, conversations, and local reports |
| `settings.properties` | Library, playback, reader, companion, and speech preferences |

## Recording covers

The APK includes a separate [cover index](src/main/assets/covers.tsv) for the released catalog. Each line pairs a numeric LibriVox recording ID with a tab and an Internet Archive download path. The app can use the reviewed catalog unchanged. It never searches the web by title or sends search terms to a cover service.

When preparing a new catalog, use a fresh [LibriVox snapshot](https://librivox.org/api/info) with `coverart=1` and regenerate the index from the repository root. Check the reported coverage and commit the updated table with the catalog manifest.

```sh
PYTHONPATH=tools python3 -m libretto_tools.covers \
  "data/catalog/$date/librivox" "data/published/$date/one-file/catalog.json"
```

The library, player and media session share one JPEG per recording across display sizes. On an unmetered connection, visible covers load from the Internet Archive. Wi-Fi only downloads also require Wi-Fi. Recent images occupy up to 64 MiB under `cache/covers/`, separate from saved audio. Android may reclaim this space. A title tile takes the same space as a loaded cover.
