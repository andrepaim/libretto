# The Libretto app

The Android app of Phase 2 (docs/proposal.md, section 11): one prepared book on the phone. This is the scaffold: Home, the book page, the player and the reader as the approved mockups draw them (`design/mockups/`), fed by view models over a few interfaces (`data/Seams.kt`). The book is the bundled prepared edition, read and validated by the `core` module, and the place is core's `Position`, kept in app storage across restarts. Download and playback are still fakes: nothing plays and nothing is downloaded yet.

Kotlin, Jetpack Compose and Material 3; Android 10 (API 29) and later, target API 35. Application ID `io.github.andrepaim.libretto`. GPL-3.0-only, like the rest of the repository; see `LICENSE` and `THIRD_PARTY_NOTICES.md` at the root.

## Build

JDK 17 and an Android SDK with `platforms;android-36` and `build-tools;35.0.0`. On the owner's machine:

```sh
export JAVA_HOME=$HOME/.local/share/distillpod-tools/jdk-17.0.21+9
export ANDROID_HOME=$HOME/.local/share/distillpod-tools/sdk

./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk, without a book
```

### With the prepared book

The prepared edition is installed from a file that comes with the build, never from a public address and never from the repository. Name one pack (docs/formats.md, section 5) with the environment variable `LIBRETTO_PACK` or the Gradle property `librettoPack`:

```sh
LIBRETTO_PACK=/home/andrepaim/src/libretto/data/recordings/11117/pack/11117.edition-pack.json ./gradlew :app:assembleDebug
# or: ./gradlew :app:assembleDebug -PlibrettoPack=data/recordings/11117/pack/11117.edition-pack.json
```

The `bundlePack` task (`gradle/build-logic`) copies it to `app/build/generated/libretto/pack-assets/pack/`, which becomes the app's `assets/pack/`. When the pack sits in the data layout, the recording's `recording.json` two folders up is copied beside it, for the readers' names and the parts' titles. A relative path is read from the repository root. The property wins over the environment variable. Without either, the build succeeds and Home says that no book is installed; a path that is not a `*.edition-pack.json` file fails the build. Nothing is ever written to `data/` or to the source tree.

At start the app reads the pack once, off the main thread, with core's `PackReader` (`data/BundledPack.kt`). A pack that is not valid, or not reviewed (built with `--force` for inspection), is not installed: Home says why, in core's words. The installed book (`data/InstalledBook.kt`) holds the validated `Pack`, its `Timeline` and `EditionText`, and the recording's files with their addresses from `recording.json`. The title and author are the pack's `work` (docs/formats.md section 5); a pack built before `work` existed falls back on the included text's own top-level chapter (*The Crocodile*), else LibriVox's title from `recording.json`, and on the source's closing notice for the author.

### The stored place

The place is core's `Position`, encoded by `PositionCodec`, in `files/position.json` (`data/FilePositionStore.kt`): read once at start, written on the IO dispatcher to a temporary file that is flushed and renamed over the old one. A file that cannot be used (damaged, torn, another version) is refused: the app starts with no place, says so once in the log (`Libretto`), and keeps the file as `position.json.refused`.

The save points of position-rules.md P4 all go through `data/SavingPlayer.kt`, the player the screens use, each through `PositionRules.listen`: a pause, a seek and a part chosen (from the screens), a change of part while playing and every 10 seconds of playback (from the player's state, so any player that reports its state while playing gets them; the fake never plays), and going to the background (`MainActivity.onStop`). Nothing is saved before something was played or moved. At start the place is reopened by `PositionRules.reopen` (P16) and the player waits there, paused. The Continue card and the book page show what `PositionRules.resumeView` gives (P1 to P3).

## Test

```sh
./gradlew :app:testDebugUnitTest    # JVM: theme = tokens.css, the pack reader, view models, navigation
./gradlew :build-logic:test         # the bundlePack step with and without a pack (Gradle TestKit)
```

The instrumented tests need an emulator. Address it explicitly; a phone may be attached too:

```sh
$ANDROID_HOME/emulator/emulator -avd Libretto_api35 -port 5580 -no-window -no-audio -no-boot-anim &
ANDROID_SERIAL=emulator-5580 ./gradlew :app:connectedDebugAndroidTest
$ANDROID_HOME/platform-tools/adb -s emulator-5580 emu kill
```

`AppLaunchTest` starts the app on the tiny test pack (`src/test/resources/pack/`, also an asset of the test APK) and walks Home, the book page, the player and the reader and back. `LargeTextTest` draws each screen in dark theme at twice the font size and fails when a control leaves the screen, is smaller than 48 dp or has its label cut. `ScreenshotTour` takes a screenshot of each screen when asked, for comparing with the mockups:

```sh
adb -s emulator-5580 shell am instrument -w -e class io.github.andrepaim.libretto.ScreenshotTour \
    -e screenshots light io.github.andrepaim.libretto.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5580 pull /sdcard/Android/data/io.github.andrepaim.libretto/files/screens .
```

## Install

```sh
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds only; no signing key is in the repository.

## Layout

| Path | What |
|---|---|
| `data/Seams.kt` | The interfaces the screens are fed by: `BookRepository`, `Downloads`, `Player`, `PositionStore`, `SavePoints` |
| `data/BundledPack.kt`, `data/BundledBookRepository.kt`, `data/InstalledBook.kt` | Finding the bundled pack, installing it through core, and the installed book |
| `data/FilePositionStore.kt`, `data/SavingPlayer.kt` | The stored place and the save points of P4 |
| `fake/Fakes.kt` | `FakePlayer`, `InMemoryPositionStore`, `SimulatedDownloads`: this build's stand-ins |
| `AppContainer.kt` | Wires them together; the real download and player replace the fakes here and nowhere else |
| `ui/` | The screens, their view models, the back stack and the theme |
| `res/drawable/ic_*.xml` | The mockups' icons and the launcher icon, transcribed from `design/` |
