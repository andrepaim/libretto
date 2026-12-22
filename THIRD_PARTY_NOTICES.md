# Third-party notices

Libretto's own code (the app in `app/`, the shared modules `importer/` and `core/`, the build logic in `gradle/build-logic/`, and the tools in `tools/`) is licensed under the **GNU General Public License, version 3 only** (GPL-3.0-only). The full text is in [LICENSE](LICENSE). Third-party components keep their own licences, listed below; their original copyright and licence notices remain authoritative.

The Android app ships this file and `LICENSE` in its assets (`assets/licenses/`), copied from the repository root when it is built, so whoever receives the app also receives the notices.

## Code and assets copied from DistillPod

[DistillPod](https://github.com/andrepaim/distillpod) is Libretto's sibling app, by the same owner. Its app code, core and build scripts are GPL-3.0-only, and what is copied from it keeps those terms. Each copied or adapted part names its DistillPod commit in a header comment as well as here.

| Part in Libretto | From DistillPod | Commit | How |
|---|---|---|---|
| `app/build.gradle.kts`, root `build.gradle.kts` | `app/build.gradle.kts`, `build.gradle.kts` | `8b204f715d3d175b49089420c0f31e17b79effee` (0.39.0-alpha.1) | Adapted: the same plugins, SDK levels, Java 17 and library versions, without the parts Libretto does not use |
| `app/src/main/java/io/github/andrepaim/libretto/ui/theme/LibrettoTheme.kt` | `app/src/main/java/dev/distillpod/android/ui/theme/DistillTheme.kt`, `DistillColors.kt`, `DistillType.kt` | `8b204f715d3d175b49089420c0f31e17b79effee` | Adapted: every Material 3 role set explicitly, the shape scale, the type pair; Libretto's palette, light mode and reading type are new |
| `app/src/main/res/drawable/ic_launcher_background.xml` | `app/src/main/res/drawable/ic_launcher_background.xml` | `8b204f715d3d175b49089420c0f31e17b79effee` | Adapted: the same radial ink plate, with the stops of `design/icon.svg` |
| `app/src/main/res/font/*.ttf` | `app/src/main/res/font/*.ttf` | `8b204f715d3d175b49089420c0f31e17b79effee` | Copied unchanged. The fonts themselves are under the SIL Open Font License, below |
| `.github/workflows/ci.yml` | `.github/workflows/ci.yml` | `8b204f715d3d175b49089420c0f31e17b79effee` | Rebuilt small: the same pinned actions and the JDK and SDK set-up |
| `app/src/main/java/io/github/andrepaim/libretto/download/FileTransfer.kt` | `app/src/main/java/dev/distillpod/android/data/ResumableDownloader.kt` | `8b204f715d3d175b49089420c0f31e17b79effee` | Adapted: the resumable transfer with If-Range and its checks on a 206 answer; the SHA-1 computed while writing, the pack's check, kept validators and the back-off are new |
| `app/src/main/java/io/github/andrepaim/libretto/download/SystemNetwork.kt` | `app/src/main/java/dev/distillpod/android/work/DownloadNetwork.kt` | `8b204f715d3d175b49089420c0f31e17b79effee` | Copied: the default-network callback that tells a blocked network from a missing one |
| `app/src/main/java/io/github/andrepaim/libretto/download/DownloadWorker.kt` | `app/src/main/java/dev/distillpod/android/work/AppJobs.kt` | `8b204f715d3d175b49089420c0f31e17b79effee` | Adapted: unique WorkManager work, the dataSync foreground notification with its Pause action, the refused foreground start tolerated |
| `app/src/main/java/io/github/andrepaim/libretto/download/LibrettoHttp.kt` | `app/src/main/java/dev/distillpod/android/DistillPodApplication.kt` | `8b204f715d3d175b49089420c0f31e17b79effee` | Adapted: the User-Agent interceptor on an OkHttp client |
| `app/src/main/java/io/github/andrepaim/libretto/ai/` (`OAuth.kt`, `LoopbackCallbackServer.kt`, `TokenEnvelope.kt`, `TokenVault.kt`, `IdentityVerifier.kt`, `AuthSession.kt`, `SubscriptionProvider.kt`, `ResponseStream.kt`, `AiGateway.kt`, `ChatGptAccount.kt`) and their tests | `core/.../OAuth.kt`, `core/.../LoopbackCallbackServer.kt`, `core/.../TokenEnvelope.kt`, `app/.../TokenVault.kt`, `app/.../IdentityVerifier.kt`, `app/.../AuthSession.kt`, `app/.../SubscriptionProvider.kt`, `app/.../ResponseStream.kt`, `app/.../ai/AiGateway.kt`, `app/.../ai/AccountRepository.kt` | `8b204f715d3d175b49089420c0f31e17b79effee` | Copied: the ChatGPT sign-in (loopback callback on 127.0.0.1, PKCE, identity check, token refresh), the Keystore-protected token vault, the Responses client and the model choice. Adapted: Libretto's name and Keystore aliases, its own account states and error kinds, no Context, Room, DataStore or diagnostics |
| `app/src/main/cpp/` (`CMakeLists.txt`, `WhisperBridge.h`, `WhisperBridge.cpp`, `JniBridge.cpp`, `host-test/bridge_test.cpp`) | `app/src/main/cpp/` (the same files), `native-tests/transcriber_test.cpp` | `8b204f715d3d175b49089420c0f31e17b79effee` | Copied: the speech bridge to whisper.cpp and its build. Adapted: Libretto's names, the result as UTF-8 bytes, the thread count passed in, more checks in the desktop test |
| `app/src/main/java/io/github/andrepaim/libretto/speech/` (`NativeWhisper.kt`, `MediaCodecAudio.kt`, `To16k.kt`, `WindowedRecogniser.kt`, `SpeechModels.kt`) | `app/.../NativeWhisper.kt`, `app/.../AudioClipDecoder.kt`, `core/.../PcmWaveWriter.kt`, `app/.../data/TranscriptionRepository.kt`, `app/.../data/MediaRepository.kt` | `8b204f715d3d175b49089420c0f31e17b79effee` | Copied: the JNI wrapper, the MediaCodec decoding, the downmix and resampling to 16 kHz, the two models with their sizes, SHA-256 and address. Adapted: decoding the file once in order into windows; the window edge rule and the short first window are new |
| `app/src/main/java/io/github/andrepaim/libretto/playback/` (`SleepTimer.kt`, `SaveCadence.kt`, `NoticeSkips.kt`, `PlaybackService.kt`, `PlaybackDirector.kt`) | `core/.../SleepTimer.kt`, `app/.../playback/ProgressPersistence.kt`, `core/.../ReviewedAdSkipping.kt`, `app/.../PlaybackService.kt`, `app/.../playback/SleepTimerController.kt` | `8b204f715d3d175b49089420c0f31e17b79effee` | Adapted: the sleep timer's countdown and fade, the 10-second save cadence, sparing a skip the person sought into, the player's audio focus, unplug and wake settings; end of chapter, linked files and the book playlist are new |

## Fonts

- **Inter** and **Newsreader**: the interface and reading typefaces, bundled in `app/src/main/res/font/` under the SIL Open Font License 1.1. They are DistillPod's static instances (Inter 400/500/600/700, Newsreader 400/500/400 italic) subset to Latin, cut from the variable fonts in https://github.com/google/fonts (`ofl/inter`, `ofl/newsreader`). The licences ship in the app as `assets/licenses/Inter-OFL.txt` and `assets/licenses/Newsreader-OFL.txt`.

## Libraries

- **AndroidX and Jetpack Compose** (Activity, Lifecycle, Compose UI, Foundation and Material 3): Apache License 2.0, from their upstream Maven publications.
- **AndroidX Media3** (ExoPlayer and Session, 1.5.1) and **Guava**, which it brings: Apache License 2.0, from their upstream Maven publications.
- **Kotlin standard library and Kotlin coroutines**: Apache License 2.0, upstream JetBrains distributions.
- **OkHttp** and **Okio** (Square): Apache License 2.0, for downloading the audio. **AndroidX WorkManager**: Apache License 2.0, for running the download in the background. **MockWebServer** (tests only, does not ship): Apache License 2.0.
- **Nimbus JOSE + JWT** (Connect2id, 10.0.1): Apache License 2.0, for checking the signature and claims of the identity token in the ChatGPT sign-in. It carries shaded copies of **Gson** (Google) and **JCIP Annotations**, both Apache License 2.0.
- **JSON-java** (`org.json`, tests only): public domain. The app uses the copy that is part of Android; this one does not ship.
- **whisper.cpp and ggml** (Georgi Gerganov and the ggml authors), at the commit pinned in `third_party/whisper.cpp` (482279b): MIT License, compiled into the app's native library `liblibretto_whisper.so` for speech recognition on the phone. The licence ships in the app as `assets/licenses/whisper.cpp-MIT.txt`. The speech models (`ggml-tiny.bin`, `ggml-base.bin`, converted from OpenAI's Whisper, MIT License) are not part of the app or the repository; the phone downloads one when the person asks.
- **JUnit 4** (tests only): Eclipse Public License 1.0. It does not ship in the app.

## Design

The icon (`design/icon.svg`, `design/icon-monochrome.svg`), the palette and the mockups in `design/` were made for Libretto and are part of the project under the same licence. The mockups quote a few sentences of public-domain books.

## Books and recordings

The source includes short excerpts in examples and screenshots. The pinned whisper.cpp submodule includes sample audio used by tests. The [release build](docs/releases.md#the-build-data) bundles the catalog and one prepared edition from a separate public archive. Additional [read-along editions](docs/book-packs.md) and audiobook recordings download separately.

The prepared text comes from Project Gutenberg. Recordings and cover art come from [LibriVox](https://librivox.org/pages/public-domain/), which places its catalog artwork in the U.S. public domain. The Internet Archive hosts the images. Public-domain status in the United States does not determine the status in other countries.
