# The Libretto app

The Android app of Phase 2 (docs/proposal.md, section 11): one prepared book on the phone. This is the scaffold: Home, the book page, the player and the reader as the approved mockups draw them (`design/mockups/`), fed by view models over four interfaces with fakes behind them. Nothing plays and nothing is downloaded yet.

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

The app reads only the pack's title, author, audio files and review state (`data/BundledPack.kt`). The title is the included text's own top-level chapter when there is one (*The Crocodile*), else LibriVox's title from `recording.json`; the author comes from the source's closing notice, since a pack has no author field.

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
| `data/Seams.kt` | The interfaces the screens are fed by: `BookRepository`, `Player`, `PositionStore` (and `Downloads` under the repository) |
| `data/BundledPack.kt`, `data/BundledBookRepository.kt` | Finding the bundled pack and reading what the screens show of it |
| `fake/Fakes.kt` | `FakePlayer`, `InMemoryPositionStore`, `SimulatedDownloads`: this build's stand-ins |
| `AppContainer.kt` | Wires them together; the next step replaces the fakes here and nowhere else |
| `ui/` | The screens, their view models, the back stack and the theme |
| `res/drawable/ic_*.xml` | The mockups' icons and the launcher icon, transcribed from `design/` |
