# The Libretto app

The Android app, at alpha 7 (docs/proposal.md, section 11): one bundled edition and downloadable books with read-along (Phase 2), the AI companion on the person's ChatGPT account (Phase 3), the catalog of every LibriVox recording with streaming and downloads (Phase 4), and transcripts made on the phone. Home, the book page, the player and the reader as the approved mockups draw them (`design/mockups/`), fed by view models over a few interfaces (`data/Seams.kt`). The book is the bundled prepared edition, read and validated by the `core` module; its audio is downloaded from the addresses in the bundled `recording.json`, each file checked against the pack's SHA-1 (`download/`); it plays in a Media3 service with the lock screen, headset and notification controls (`playback/`); and the place is core's `Position`, kept in app storage across restarts. Since Phase 4 a part that is not on the phone is streamed from its address when the network and the person allow it (`playback/StreamRule.kt`), as audio only; read-along waits for its checked file.

Kotlin, Jetpack Compose and Material 3; Android 10 (API 29) and later, target API 35. Application ID `io.github.andrepaim.libretto`. GPL-3.0-only, like the rest of the repository; see `LICENSE` and `THIRD_PARTY_NOTICES.md` at the root.

## Build

JDK 17 and an Android SDK with `platforms;android-36` and `build-tools;35.0.0`. On the owner's machine:

```sh
export JAVA_HOME=$HOME/.local/share/distillpod-tools/jdk-17.0.21+9
export ANDROID_HOME=$HOME/.local/share/distillpod-tools/sdk

./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk, without a book
```

### With the prepared book

The bundled edition is installed from a file that comes with the build. [Additional editions](../docs/book-packs.md) are installed from GitHub Releases. Name one pack (docs/formats.md, section 5) with the environment variable `LIBRETTO_PACK` or the Gradle property `librettoPack`:

```sh
LIBRETTO_PACK=data/recordings/11117/pack/11117.edition-pack.json ./gradlew :app:assembleDebug
# or: ./gradlew :app:assembleDebug -PlibrettoPack=data/recordings/11117/pack/11117.edition-pack.json
```

### Alpha 3: the prepared book and the catalog of every recording

```sh
LIBRETTO_PACK=data/recordings/11117/pack/11117.edition-pack.json LIBRETTO_CATALOG=data/published/2026-11-30 ./gradlew :app:assembleDebug
```

`LIBRETTO_CATALOG` names a published folder (docs/formats.md section 15). `bundleCatalog` copies its `prepared/catalog.json` as `assets/catalog/prepared.json`, and makes the phone's own store of its `one-file/catalog.json` on the desktop (core's `BundledStore`, a few seconds): `assets/catalog/all.lbcat` with its manifest `all.lbcat.json` (docs/formats.md section 16, "Made beforehand"). The 105 MB JSON is not carried; the store is 37 MB (35 MB compressed in the APK, which is about 78 MB). A catalog the tool refuses fails the build. `LIBRETTO_CATALOG_JSON=true` also carries the JSON as `all.json`, only for the device benchmarks of a take-in from JSON (`CatalogStagesBenchmark`). The one-file shape is the one that works today: the audio-file lists must come with the build, because nothing is published, so the split shape's per-recording detail files could not be fetched. Without `LIBRETTO_CATALOG` the build has no catalog at all and Search finds nothing.

The `bundlePack` task (`gradle/build-logic`) copies it to `app/build/generated/libretto/pack-assets/pack/`, which becomes the app's `assets/pack/`. When the pack sits in the data layout, the recording's `recording.json` two folders up is copied beside it, for the readers' names and the parts' titles. A relative path is read from the repository root. The property wins over the environment variable. Without either, the build succeeds and Home says that no book is installed; a path that is not a `*.edition-pack.json` file fails the build. The build checks what it carries with core's own readers, as the app will read it: a pack `PackReader` refuses (`PackCheck`), a small catalog `CatalogReader` refuses (`BundledStore --check`), or a published folder without both its catalogs fails the build. Nothing is ever written to `data/` or to the source tree.

At start the app reads the pack and `recording.json` once per process, off the main thread, with core's `PackReader` and JSON reader (`data/BundledPack.kt`, `BookSource`, `AppBook`): the screens and the download, also in the download worker's fresh process, take the same `InstalledBook`. A pack that does not fit the listed audio (another recording, another number of files, no file in common) is refused before any request. A pack that is not valid, or not reviewed (built with `--force` for inspection), is not installed: Home says why, in core's words. The installed book (`data/InstalledBook.kt`) holds the validated `Pack`, its `Timeline` and `EditionText`, and the recording's files with their addresses from `recording.json`. The title and author are the pack's `work` (docs/formats.md section 5); a pack built before `work` existed falls back on the included text's own top-level chapter (*The Crocodile*), else LibriVox's title from `recording.json`, and on the source's closing notice for the author.

### The download

`download/AudioDownloads` downloads the parts one at a time, in order, resuming a partial file with `Range`/`If-Range`, and links a part only when its bytes have the pack's checksum; WorkManager runs it in the background (`DownloadWorker`). On Wi-Fi it starts by itself; on mobile data the work page asks once per recording (position-rules.md, confirm 13). The seam's `DownloadState` is `Checking` (at launch, never shown as "Download"), `NotDownloaded`, `Downloading`, `Waiting` (for Wi-Fi, a network, or Android), `AskMobileData`, `Downloaded`, `Partly` (some parts checked, the rest not: paused or stopped by a problem, P23) and `Failed`; a problem is `DownloadProblem` data (whether trying again can help, which parts), worded from `strings.xml`. `BookRepository.parts` gives each part's state. The work page offers, for each recording, Pause, Continue, Try again, Cancel, Delete audio (both with a confirmation), and Use mobile data or Wait for Wi-Fi, as each state allows; the notification names the recording being downloaded. Android 13+ asks for the notification permission the first time a download or playback needs it; declining stops neither.

### Playback

`playback/ServicePlayer` drives `PlaybackService` (Media3) through its own session commands. The container (`AppContainer.kt`) gives it a `Recording` built from the installed book and what the downloader has on the phone (`Recording.of(installed, onPhone, pathOf)`), and a new one (`update`, without stopping playback) whenever a part is checked or the audio deleted, so a part becomes playable and linked without a restart; a part waited for plays as soon as it is checked. Deleting the audio pauses playback first. A headset's play after the process died resumes at the stored place (`MediaButtonReceiver`, `onPlaybackResumption`). The player screen shows a part that is not on the phone (with Download), one that cannot be decoded, the end of the book, the checked notice skipped with Play it, what the rules said at Play (P17, P18, P24, P25), the sleep timer, the speed, sleep and notices sheet, and behind its Contents button the list of parts (`ui/player/PartList.kt`, `PartsSheet.kt`: each part's number, title and length, the one playing with where in it, its audio and its text; a tap goes to that part, playing or paused as it was; it opens at the part playing); "Skip checked LibriVox notices" is stored in `files/settings.properties`.

### The library (alpha 3)

The app keeps many recordings (`recordings/`). A recording is described by the app's own `RecordingInfo` (LibriVox id, title, authors, readers, language, and its parts in order with address and length, and size and SHA-1 where known); the catalog's entries are mapped onto it. It is **prepared** when a prepared edition for it is on the phone (today only the bundled one) and plays with read-along; otherwise it is **audio only**: it opens as `BookState.Ready` with `ReadAlong.AUDIO_ONLY` and no installed edition, its rules book has no timing map and no text, so it plays, saves and resumes by the rules for a recording without timings, with no reader text, no highlight and no companion.

`RecordingLibrary` (the `Recordings` interface, `AppContainer.recordings`) holds the shelf, each recording's place and download, and which recording is open. `AppContainer.books`, `positions` and `player` always speak of the open recording (`data/OpenViews.kt`), so the screens written for one book work for it unchanged. `Recordings.open(id)` stores the open recording's place from the player first, then loads the other, paused, at its own stored place; the service, lock screen and notification follow the new playlist.

The screens of the library (Search, Home's shelves, the work page, My books, Switch recording) speak to two seams in `library/`: `Catalog` and `Library`. `recordings/ShelfLibrary` is the app's `Library` over `RecordingLibrary` and the catalog: the real shelf, download states, sizes and whole-book progress. The shelf keeps LibriVox ids and each recording's `RecordingInfo`, never the catalog's `work` id or `rank`; the work an entry belongs to is looked up in the catalog when shown (`Catalog.workOf`), and an entry the catalog no longer has shows as a work of its own and plays what is downloaded. A recording is put on the shelf from the catalog's description of it (`Catalog.recording`). In the app `Catalog` is `catalog/PhoneCatalog`, over the catalog on the phone (below); fake/'s made-up `FakeCatalog` stays for the tests of the screens.

One player and one book page: whatever recording is open plays through the app's player and playback service; for an audio-only one the player and the Continue card have no Read along and no companion and say why, and show "Streaming" for a part played from its address (`BookRepository.streaming`, set by the container from the `Recording` it gives the player). The work page is the book page of every recording, the build's included: Play or Resume, Read for a read-along recording, and each recording's download.

Switching to another recording of the same work (P31 to P35) goes through `PositionRules.switchRecording`: the open recording's stored place, with the target's own stored audio place as its recording memory, and the result is stored under the target (`RecordingLibrary.open(id, Arrival)`). The place is kept per recording, so switching back (P34) finds the target's own latest audio place in its own store, and a text place carried across gives audio(t) in a recording with a timing map.

Files, all in the app's `files/`, each written atomically (a temporary file, synced, renamed over the old one):

| File | Holds |
|---|---|
| `library/shelf.json` | The shelf (`ShelfCodec`, `"libretto_shelf": 1`): each recording's `RecordingInfo`, when added, last played, finished; the recording open. Survives a missing or failed catalog |
| `places/<id>.json` | Each recording's place, core's `Position` (`FilePositionStores`) |
| `audio/<id>/` | Each recording's audio and `verified.tsv`, as alpha 2 kept it |
| `download-queue.txt` | The recordings queued for download, in order (`DownloadQueue`) |
| `download-answers.properties` | The mobile-data answer per recording |
| `companion/<id>/` | Each recording's recaps and conversation; `companion/reports.jsonl` for the installation |
| `settings.properties` | The settings, now also the companion's "Not now" and the speech model chosen for transcripts (`speechModel`, `speechModelMobileData`) |
| `transcripts/` | Transcripts made on the phone and their queue (docs/formats.md section 17) |
| `speech/models/` | The speech models (`PhoneSpeechModels`) |

At its first start alpha 3 moves alpha 2's `position.json` to `places/<id>.json` and its companion recaps and conversation to `companion/<id>/` (`Alpha2Migration`, before the shelf is first read); everything else is read where alpha 2 wrote it, including the ChatGPT connection. The bundled recording is put on the shelf and opened.

Downloads: one `AudioDownloads` per recording, all behind one `DownloadQueue` that runs them one at a time in the order asked, and is run by the one WorkManager work (`DownloadWorker`). Pausing one lets the next go on. Cancel keeps the parts already downloaded and checked, and deletes only the part under way. A part whose size or checksum the catalog does not know still downloads and resumes: the body is held to `Content-Length`, a resumed answer to the total first served and to the same validator, and the SHA-1 of the bytes is recorded, so a later change on the phone is found; whether the bytes are the ones LibriVox published cannot be known then.

### The catalog on the phone

`catalog/AppCatalog` takes in the catalogs the build carries (from `LIBRETTO_CATALOG`) into the phone's own compact store (`files/catalog/`, docs/formats.md section 16, `core/…/catalog/`): on the first launch the small catalog of the prepared recordings at once (`prepared.json`, read and indexed), then, in the background, the catalog of every recording, by copying the store the build made (`all.lbcat`) and checking its size, SHA-256 and header against its manifest (`CatalogKeeper.takeInStore`). A damaged store, one of another store version, or a copy cut short changes nothing: the small catalog stays in use and the next launch tries again. A later launch opens the one kept and reads only the manifest to tell that the store is already in use. A build that carries only `all.json` (none does today) reads and indexes it at the lowest thread priority instead. The end of each take-in is logged in one line (tag `Libretto`, e.g. `Catalog: the store taken in in 45967 ms; in use: all of 2026-11-30, 21941 recordings`), so a first launch can be timed with `adb -s emulator-<port> logcat -s Libretto`. `catalog/PhoneCatalog` is the screens' `Catalog` over whichever is in use, and the screens change over when it changes (Search runs the query again, the work page looks its work up again). Nothing waits for it: Home, playing and reading work with no catalog, a damaged one, or one still being taken in.

- **Works.** Results and shelves list works, each once, placed by its best-ranked matching recording. A work's id is `work:<id>`, the id of its best-ranked recording in the catalog in use; it is never stored, nor is the catalog's `work` or `rank`. Names are found with or without accents.
- **Home's shelves**: Read-along ready, Short reads under 2 hours, Popular, then by author (the two authors with at least three works whose best recording ranks highest), by genre (the two genres with the most works) and by language (the two languages with the most works after the first, English, which Popular already shows); 12 works each, an empty one left out.
- **Read-along ready** means a prepared edition for the recording is on this phone (bundled or installed through `PackStore`). The catalog's `offers.read_along` says an edition exists somewhere; a recording prepared elsewhere but not on this phone is labelled "Audio only", plays as audio only, and is not on the read-along shelf or in "Read-along ready only".
- **A recording on the shelf** (`Catalog.recording`): its title, authors, readers, language, and its parts in listening order with section title, length, size and SHA-1 where the catalog knows them, and the address `https://archive.org/download/<ia_identifier>/<name>` (percent-encoded) or the file's full `url`.
- **No longer listed** (formats.md section 15): when the catalog in use is the catalog of every recording and lacks a shelf recording's id, the container puts it in `RecordingLibrary.unlisted`. It stays on the shelf, shows "No longer in the catalog", plays what is downloaded, and its parts' addresses are withheld: nothing of it streams or downloads. The small catalog cannot tell, so it marks nothing; the build's own recording is described by the build and is never withheld.
- **The state** (`CatalogState`): the small catalog that came with the app, or the catalog of every recording and its date, or none; being taken in; a take-in that failed and changed nothing. No address is configured to refresh from (nothing is published), so Search offers no Refresh: it says that a newer catalog comes with an update of the app, or that the catalog of every recording is being prepared, or that taking it in failed and is tried again at the next start. A build without a catalog says that search finds nothing; the shelf and the build's book are there as usual.

My books' storage line counts the downloaded audio (what Delete audio gives back), with the catalog's size on its own line and the space left on the phone.

**One name and one cover per recording.** Once the catalog in use knows a shelf recording, its title (LibriVox's, with the article it drops restored: *The Crocodile*) becomes the recording's name, kept in `shelf.json` (`RecordingLibrary.retitle`); the open book is renamed at once, the player's notification at the next launch. Without a catalog the stored name, at first the pack's (*Crocodile*), stays. Home's Continue card, the player, the reader and My books' row show that name, and every cover is coloured by a LibriVox id: a recording's own, a work's that of its leading recording.

**No stream before the catalog has said.** In the first moments of a launch, until the kept catalog is open and has answered whether each shelf recording is still listed (`Listing`), only the build's own recording may stream; downloads already under way are not held back.

### The stored place

The place is core's `Position`, encoded by `PositionCodec`, one per recording in `files/places/<id>.json` (`data/FilePositionStore.kt`; alpha 2 kept one in `files/position.json`): read once at start, written on the IO dispatcher to a temporary file that is flushed and renamed over the old one. A file that cannot be used (damaged, torn, another version) is refused: the app starts with no place, says so once on Home and in the log (`Libretto`), and keeps the file as `<id>.json.refused`.

One path saves the place. The playback service emits every save point of P4, whoever caused it: the app's commands, the lock screen, a headset, a call taking audio focus, the next part starting, a checked skip, every 10 s of playing time, the app going to the background (`MainActivity.onStop` asks for it), the service stopping. `data/SavingPlayer.kt`, on the process's main-thread scope, takes each one once through `PositionRules.listen` and into the store; a save that changes no place is not written, and a passive one (background, service stopped) while paused at the place already saved is dropped, so a place set meanwhile in the reader stays. A move the reader decided with the rules (`Player.willMoveTo`, then the seek) is stored as the rule said, and its seek stores nothing over it. Nothing is saved before something was played or moved. Play and Resume go through `PositionRules.play` (P17, P18, P24, P25); at the end of the book Play starts it again from the beginning. At start the place is reopened by `PositionRules.reopen` (P16) and the player waits there, paused. The Continue card and the book page show what `PositionRules.resumeView` gives (P1 to P3).

### Speech: the native build and the models

Transcripts are made on the phone (proposal.md, "Transcripts on the phone, brought forward"). The package `speech/` turns one audio file into timed phrases and knows nothing of recordings, books or screens.

**The native build.** `app/src/main/cpp/` is DistillPod's bridge to whisper.cpp (commit `8b204f7`), renamed for Libretto: `WhisperBridge.cpp` recognises one clip of 16 kHz mono samples (at most ten minutes) and returns its phrases as JSON; `JniBridge.cpp` is the JNI layer, with a cancellation flag that whisper.cpp's abort callback reads. CMake builds them with whisper.cpp from the submodule `third_party/whisper.cpp` (run `git submodule update --init third_party/whisper.cpp` once; without it the app does not build) into `liblibretto_whisper.so`, for `arm64-v8a` (phones) and `x86_64` (the emulators), at `-O2` even in a debug build, linked for 16 KB pages, and stored uncompressed and 16 KB-aligned in the APK (AGP's default). It needs the NDK 27.2.12479018 and CMake 3.22.1 from the SDK (`sdkmanager "ndk;27.2.12479018" "cmake;3.22.1"`). The two libraries add about 5.8 MB to the APK. The same bridge builds on the desktop with a test, as DistillPod's `native-tests`:

```sh
cmake=$ANDROID_HOME/cmake/3.22.1/bin/cmake
$cmake -S app/src/main/cpp -B /tmp/libretto-bridge -DCMAKE_BUILD_TYPE=Release && $cmake --build /tmp/libretto-bridge --target bridge_test -j
/tmp/libretto-bridge/bridge_test                                               # input checks and cancellation
/tmp/libretto-bridge/bridge_test data/models/ggml-tiny.bin third_party/whisper.cpp/samples/jfk.wav   # and a real recognition
```

**The models** (`SpeechModels`, `PhoneSpeechModels`): DistillPod's two, Tiny (77,691,713 bytes) and Base (147,951,465 bytes), from `https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-<id>.bin`, each checked against its fixed SHA-256. They live in `files/speech/models/` (`000-ggml-tiny.bin`, `001-ggml-base.bin`), downloaded by the audio download's `FileTransfer` (resumed with `Range`/`If-Range`, also after the app was killed, the User-Agent `Libretto/<version> (Android)`), then read once for the SHA-256; `checked.properties` remembers a checked file by its size and time, so it is not read again at each start. A file that is not the model is deleted. `takeIn` copies a model in from a file, checked the same way: that is how the emulator gets one. No test and no build step contacts the model's address.

**Recognition** (`Recogniser`, `WindowedRecogniser`, `Recognisers.phone()`): Android's own decoders (`MediaCodecAudio`: MediaExtractor and MediaCodec, as DistillPod) decode the file once, in order; a start past 0 decodes from the beginning and drops the samples before it, instead of seeking, because an MP3 seek lands only roughly and after any jump the encoder's delay is no longer removed (88 ms off in the test MP3), so a resumed run would get other times than a run from the start (reaching 3 minutes in costs about 1.5 s on the emulator); `To16k` averages the channels and resamples to 16 kHz (DistillPod's area averaging). The engine hears one window at a time, 30 seconds first so the first text comes early, then two minutes as DistillPod, so memory holds one window whatever the file's length. A window's last phrase may be cut by the window's end, so unless the window reached the end of the file it is not given: the next window starts where that phrase starts and hears it whole (`PhraseCut`). Each phrase thus comes once, in the window it starts in, and times only go forward. Each window is delivered as soon as it is heard, with the point up to which everything is done; a caller saves that as its checkpoint and resumes from it. One recognition runs at a time, on one daemon thread of normal priority, with whisper.cpp's threads at min(4, cores), as DistillPod.

```kotlin
val models = PhoneSpeechModels.inApp(context.filesDir, LibrettoHttp.client(versionName))
val model = models.ready(SpeechModel.TINY) ?: models.download(SpeechModel.TINY) { bytes -> /* progress */ }
Recognisers.phone().recognise(SpeechRequest(audioFile, model, language = "en", startMs = savedEndMs),
    onProgress = { p -> /* p.doneMs of p.durationMs */ }) { window -> save(window.phrases, window.endMs) }
```

`fake/FakeSpeech.kt` has `FakeRecogniser` and `FakeSpeechModels`, with the same contract and no native code, for the tests of the queue and the screens.

### Transcripts made on the phone (alpha 4)

The person asks per recording: **Make transcript** on the book page (each recording without a prepared edition), in the player and in its ⋮ menu. With no audio of it on the phone, the app says the audio must be downloaded first and offers the download. The first time, a sheet says what will happen (made on this phone from the downloaded audio, takes a while, names may be misspelled, nothing leaves the phone) and offers Tiny (78 MB, faster) and Base (148 MB, fewer mistakes), Tiny chosen unless a model is already on the phone; the model is downloaded once and waits for Wi-Fi unless "Use mobile data" is switched on there (the audio download's rule, `NetworkRule`). The choice is kept in `settings.properties` (`speechModel`, `speechModelMobileData`); deleting the chosen model forgets it, so the next Make transcript asks again.

**The join** (`transcripts/SpeechJoin.kt`): `SpeechPartRecogniser` gives the queue's `PartRecogniser` the speech `Recogniser`'s windows, each window's end as the checkpoint, the end as decoded as the length on the last window (the header's length only while it is ahead), and the recogniser's tags left out with core's `RecogniserTags` (`[BLANK_AUDIO]`, `[MUSIC]`, a phrase that is only `(music)` or `*sighs*`, `♪`, `>>`); `SpeechFailure` AUDIO becomes `DAMAGED_AUDIO`, MODEL `NO_MODEL` (the queue waits for a model), LANGUAGE and RECOGNITION `RECOGNISER`. `ChosenModelGate` is the queue's `ModelGate`: the chosen model when it is on the phone and checked, another never standing in for it; with none chosen, any model on the phone (the emulator's, taken in from a file).

**The work** (`transcripts/TranscriptWork.kt`, pure, tested on a desktop) is the queue's `TranscriptRunner` and the screens' `SpeechSetup`. Each wake counts a generation; while the work is served a wake makes it go round once more, otherwise it starts `TranscriptService`. `serve()` runs, on a background thread whatever thread calls it (the service calls it on the main thread), the queue, then downloads the chosen model when the queue waited for one (on Wi-Fi, or mobile data when allowed; it stops when no transcript is asked for any more, keeping the partial file; it stops and waits as soon as the network no longer allows it, for example when Wi-Fi goes and mobile data is not allowed, rather than letting a retry go on over mobile data; a connection lost with the network waits for a network and goes on by itself; any other failure waits for Try again), and returns when nothing more can be done now. When Android refuses to start the service (Android 12+, an app in the background) the work is served in the process, without a notification, while it lives.

**The service** (`transcripts/TranscriptService.kt`): a foreground service of type `mediaProcessing` on Android 15 and later (recognising audio is processing media, and its daily allowance is apart from the audio download's `dataSync`), `dataSync` before Android 15, and `dataSync` on every version while the model downloads. It holds a partial wake lock while it serves, so recognition goes on with the screen off; its notification names the book, the part being made and its percent, and from the first part ready that it can be read ("Part 1 is ready to read · making Part 2 of 18 · 40%"; or the model's megabytes) and has Cancel, which stops the recording being made (while the speech model downloads, it stops the download and cancels the recordings that were waiting for it; a recording already made stays queued). It stops itself when the work returns (`stopSelfResult`, so a start that came meanwhile overtakes the stop). **Android 15's limit**: six hours in 24 for each of these types while the app is in the background. At the limit Android calls `onTimeout`: the work is cancelled at once (what the windows delivered is kept, so at most the window under way is heard again), a notification says the transcript goes on when Libretto is opened, and the service stops within Android's few seconds. Nothing is started again until the activity comes to the front (`AppContainer.inFront`), which also resets Android's count. **After a kill or a restart** nothing is started by Android (`START_NOT_STICKY`; Android 15 forbids these types from a boot receiver): the queue is read back when the app next starts (`AppTranscripts` is made with the container) and goes on from the last window of the part it was on.

**The process's one** (`transcripts/AppTranscripts.kt`): the queue over the library's audio (`files/transcripts/`, docs/formats.md section 17), the models (`files/speech/models/`) and the work, shared by the container and the service; the settings are the process's one `FileSettings` (`data/AppSettings.kt`), since two would undo each other's writes. The container makes the queue follow the player (`followPlayer`, the recording the player has and its part), so the part being listened to is recognised first.

**Status** (`ui/transcript/TranscriptStatus.kt`, from `TranscriptProgress`, the model's download and the model chosen): not made; waiting for the model (downloading it with its megabytes, waiting for Wi-Fi with Use mobile data, failed with the reason and Try again, or none chosen with Choose a model); waiting for the audio, for room (Try again) or for its turn; being made, with the part and its percent ("Making the transcript · Part 2 of 18 · 40%"; under it, where there is room, the part's title and how long it will take, and what can be read now and how many parts are ready: "Part 1 can be read now · 1 of 18 parts ready"; the words are `ui/transcript/StatusWords.kt`, and the estimate is the part's audio left at the pace measured between windows in this run, `transcripts/TranscriptPace.kt`, shown once a minute of audio is measured); stopped at a percent (Go on, Remove); made (Remove); failed with the part and the reason (Try again). Stop and Remove ask first. The line shows on the book page, in the player and in My books (with its actions on Downloaded), and the label "Transcript" appears once some of a recording's text is on the phone. My books' storage line shows the speech model with its size and Delete, and the transcripts' size.

**The transcript page** (`ui/transcript/TranscriptScreen.kt`, `TranscriptViewModel`), opened from the player's Transcript as the reader is from Read along: the parts in order, each with its title, its paragraphs (core's `TranscriptParagraphs`), and a line for what it lacks ("Part 3 has no transcript yet", "being made, 40%", "waits for its audio", "made from other audio, so not shown"). Rows are keyed by their first phrase, so text added while it is made, above or below, does not move the page. The phrase being spoken is lit (from the player's part and place, where recognition has heard it) and followed, gliding when it leaves the reading band; a drag stops following and "Back to the voice" returns; a tap on a phrase plays from it, with "Moved from Part 1, 1:41 · Undo" for five seconds (P7, P12, through core's `PositionRules.tapPhrase`); a long-press opens Play from here and the companion's Who is this? (a capitalised name under the finger) and Explain this passage, which call `whoIsInPhrase` and `explainPhrase`; ✦ in the dock opens the companion. The text sheet (size, theme, Follow the voice) is the reader's.

## Test

```sh
./gradlew :app:testDebugUnitTest    # JVM: the pack reader, the download against a local server, the container and its save path, view models, theme, navigation
./gradlew :build-logic:test         # the bundlePack step with and without a pack (Gradle TestKit)
```

The instrumented tests need an emulator. Address it explicitly; a phone may be attached too:

```sh
$ANDROID_HOME/emulator/emulator -avd Libretto_api35 -port 5580 -no-window -no-audio -no-boot-anim &
ANDROID_SERIAL=emulator-5580 ./gradlew :app:connectedDebugAndroidTest
$ANDROID_HOME/platform-tools/adb -s emulator-5580 emu kill
```

On a machine without hardware acceleration (`-accel off -gpu swiftshader_indirect`), Gradle's run times out; install both APKs, precompile them and run `am instrument` directly:

```sh
adb -s emulator-5580 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5580 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5580 shell cmd package compile -m speed -f io.github.andrepaim.libretto
adb -s emulator-5580 shell am instrument -w -e class io.github.andrepaim.libretto.playback.PlaybackServiceTest \
    io.github.andrepaim.libretto.test/androidx.test.runner.AndroidJUnitRunner
```

`playback.StreamingPlaybackTest` streams a silent MP3 made in the test from a local server on the emulator's loopback interface (MockWebServer; nothing reaches the network): redirects, the User-Agent, seeks as range requests, a dropped connection, a 404, a server error, a slow server, the network going and coming back, mobile data not allowed. The debug build allows plain HTTP to `localhost` and `127.0.0.1` only, for that server (`src/debug/`).

`catalog.CatalogDeviceTest` takes in, searches and switches the shared catalog fixtures with the platform's own zlib and memory map, and checks that the store Android makes of the fixture has the bytes the desktop makes. `catalog.KeptCatalogDeviceTest` reads the catalog the app keeps after its first launch from an alpha 3 build and finds a known title (skipped when the app keeps no catalog of every recording). `catalog.CatalogStagesBenchmark` times each stage of a take-in, in a build with `LIBRETTO_CATALOG_JSON=true` and best on a cut-down catalog; pick stages with `-e stages check,build,takein,store` (logcat tag `LibrettoBench`).

`speech.SpeechDeviceTest` recognises whisper.cpp's 11-second public-domain sample (`third_party/whisper.cpp/samples/jfk.wav` and `jfk.mp3`, assets of the test APK only) with the real tiny model, checks the words and the times, decodes the MP3 against the WAV (also from 5 s in: the same samples), hears it in 4-second windows with nothing lost or doubled, hears a 177-second MP3 the test makes by repeating `jfk.mp3`'s frames in the default windows and again resumed from its second window, and cancels a recognition. It logs the speed (tag `LibrettoSpeechTest`; on the x86_64 emulator with KVM, tiny hears about 5 to 7 times faster than real time). The model is taken in from a file pushed beforehand (the test is skipped without it):

```sh
adb -s emulator-5580 push data/models/ggml-tiny.bin /data/local/tmp/libretto-speech/ggml-tiny.bin
adb -s emulator-5580 shell am instrument -w -e class io.github.andrepaim.libretto.speech.SpeechDeviceTest \
    io.github.andrepaim.libretto.test/androidx.test.runner.AndroidJUnitRunner
```

`TranscriptScreensTest` walks the transcript screens over the stand-ins (`fake/FakeTranscripts`, `fake/FakeSpeechSetup`): Make transcript with the download first and the sheet once, every status with its actions and confirmations, the player's way in, and the transcript page (parts, gaps, the lit phrase as the audio moves, a tap, Back to the voice, the long-press menu). `TranscriptLargeTextTest` checks those screens in dark theme at twice the font size. `transcripts.TranscriptEndToEndTest` is the whole path with the real recogniser, queue, service and player, over the catalog fixture's recording 2 served from a local stand-in archive (part 1 is `jfk.mp3`, part 2 its frames repeated, 443 s), with the tiny model taken in from the file pushed as for `SpeechDeviceTest`. It runs in two steps with a kill between them:

```sh
adb -s emulator-5584 shell am instrument -w -e class io.github.andrepaim.libretto.transcripts.TranscriptEndToEndTest#aMadeTranscriptFollowsTheVoice \
    io.github.andrepaim.libretto.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5584 shell am force-stop io.github.andrepaim.libretto
adb -s emulator-5584 shell am instrument -w -e class io.github.andrepaim.libretto.transcripts.TranscriptEndToEndTest#theTranscriptGoesOnAfterTheAppWasKilled \
    io.github.andrepaim.libretto.test/androidx.test.runner.AndroidJUnitRunner
```

`AppLaunchTest` starts the app on the tiny test pack (`src/test/resources/pack/`, also an asset of the test APK) and walks Home, the work page of the bundled recording, the player and the reader and back. `LargeTextTest` draws each screen in dark theme at twice the font size and fails when a control leaves the screen, is smaller than 48 dp or has its label cut. `ScreenshotTour` takes a screenshot of each screen when asked, for comparing with the mockups:

```sh
adb -s emulator-5580 shell am instrument -w -e class io.github.andrepaim.libretto.ScreenshotTour \
    -e screenshots light io.github.andrepaim.libretto.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5580 pull /sdcard/Android/data/io.github.andrepaim.libretto/files/screens .
```

## Install

```sh
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

No signing key is in the repository.

### Releases

From 0.1.0-alpha.5 the alphas are release builds published by GitHub Actions: pushing a tag `v<version>` on `main` builds the APK with the book and the catalog from the build-data bundle, an asset of a release in this repository, signs it with the key of alphas 1 to 4 and publishes it in the repository's Releases. The release build type is not debuggable, not minified, and does not get `src/debug/`. See [docs/releases.md](../docs/releases.md) for the pipeline, the signing key, the build data and the checklist.

## Layout

| Path | What |
|---|---|
| `data/Seams.kt` | The interfaces the screens are fed by: `BookRepository`, `Downloads`, `Player`, `PositionStore`, `SavePoints` |
| `data/BundledPack.kt`, `data/BundledBookRepository.kt`, `data/InstalledBook.kt` | Finding the bundled pack, installing it through core, and the installed book; a one-book `BookRepository` for tests |
| `data/OpenViews.kt` | `OpenBook` and `OpenPlace`: the open recording's book, download and place, as the screens' seams |
| `recordings/` | `RecordingInfo`, the shelf and its store, the places per recording, `RecordingLibrary`, `AppLibrary` (the process's one), `Alpha2Migration`, `ShelfLibrary` (the screens' `Library` over them) |
| `library/` | The seams of the library's screens: `Catalog`, `Library` and what they speak of (`ShelfEntry`, `WorkSummary`, `RecordingSummary`, `Offers`, …) |
| `catalog/` | `AppCatalog` (taking in the bundled catalogs), `PhoneCatalog` (the screens' `Catalog` over the catalog on the phone), `CatalogRefresher` (not used: nothing is published) |
| `fake/FakeCatalog.kt`, `fake/FakeLibrary.kt` | A made-up catalog and a made-up shelf for the tests of the screens |
| `data/FilePositionStore.kt`, `data/SavingPlayer.kt`, `data/Settings.kt` | The stored place, the one path of the save points, Play through the rules; the stored settings |
| `download/` | The audio download: `AudioDownloads` (one recording), `DownloadTarget`, `DownloadQueue`, its store, transfer, network rule and WorkManager worker |
| `speech/`, `../cpp/` | Speech on the phone: `SpeechModels` (`PhoneSpeechModels`), `Recogniser` (`WindowedRecogniser` over `WhisperEngine` and `MediaCodecAudio`), the native bridge to whisper.cpp |
| `fake/FakeSpeech.kt` | `FakeRecogniser` and `FakeSpeechModels`: speech without native code, for tests |
| `playback/` | The Media3 service, `ServicePlayer`, checked skips, sleep timer, save cadence |
| `fake/Fakes.kt` | `FakePlayer` (at the `AudiobookPlayer` level), `InMemoryPositionStore`, `InMemorySettings`, `SimulatedDownloads`: the tests' stand-ins |
| `transcripts/` | Transcripts made on the phone: the queue and its store, the join to speech/ (`SpeechJoin.kt`), the work and its foreground service, the process's one (`AppTranscripts`) |
| `ui/transcript/` | Make transcript, its sheet and status, the transcript page |
| `AppContainer.kt` | Wires them together: `forApp` uses the real download, player and transcripts |
| `ui/` | The screens, their view models, the back stack and the theme |
| `res/drawable/ic_*.xml` | The mockups' icons and the launcher icon, transcribed from `design/` |
