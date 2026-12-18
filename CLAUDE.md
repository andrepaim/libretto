# Libretto

Libretto is an Android audiobook player with synchronized text, local transcription, and an optional ChatGPT companion. Start with [the documentation index](docs/README.md), the [Android guide](app/README.md), and the [current release notes](docs/releases/current.md). The proposal and mockups preserve earlier decisions. The public APK, release build data, and downloadable editions use separate GitHub releases.

## Layout

- `docs/proposal.md`: the plan. Section 7 describes how matching works, section 11 the Phase 0 test.
- `docs/formats.md`: the files the tools pass to each other. This is the contract between tools. Do not change the meaning of a field without changing the document in the same commit.
- `importer/`: the text importer, Kotlin on the JVM with no Android dependencies. It also ships inside the app, so the same bytes must always give the same output on a desktop and on Android.
- `core/`: the app's logic that needs no Android (reading and validating a prepared edition, timing lookups, the position rules), Kotlin on the JVM, tested on a desktop.
- `app/`: the Android app. `gradle/build-logic/`: the build tasks for the bundled edition, catalog, and license files.
- `design/`: the approved mockups, palette and icon.
- `tools/`: Python package `libretto_tools`, the desktop preparation tools. One module per command.
- `testdata/`: small fixtures shared by the Kotlin and Python tests.
- `release/`: the signing certificate releases must carry and the manifest of the build data; `docs/releases.md`: how a release is cut.
- `third_party/`: pinned upstream sources as Git submodules.
- `data/`: ignored. Audio, book texts, models, recognition output and labels live here and nowhere else.

## Commands

Run from the repository root with Python 3.11+, JDK 17, and the [Android build prerequisites](app/README.md#build). Set `ANDROID_HOME` to your SDK.

```sh
git submodule update --init --recursive
python3 -m venv tools/.venv
tools/.venv/bin/python -m pip install -e 'tools[dev]'
(cd tools && .venv/bin/python -m pytest -q)
./gradlew :importer:test :core:test :app:testDebugUnitTest :build-logic:test
./gradlew :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

The default build has no catalog or prepared edition. See [building with data](README.md#include-the-release-catalog-and-book) and [device tests](app/README.md#device-tests). For the desktop recognizer, run `tools/scripts/build_whisper.sh` after initializing the submodule. See [release checks](docs/releases.md#cutting-a-release) before publishing a version.

## Rules

- Never commit audio, book texts, models, recognition output, labels or anything else from `data/`. Tests use small fixtures written for the purpose; a few sentences of a public-domain book are fine, a whole book is not.
- Write the test first for behaviour that can be tested, see it fail, then make it pass. Run the tests before saying something works, and report what you ran.
- Python: standard library first. A new dependency goes into `tools/pyproject.toml` with a reason in the commit message.
- Be polite to upstream services: identify the tool in the User-Agent without any personal detail, pause between requests, never fetch from `gutenberg.org` itself (use a mirror such as `aleph.pglaf.org`), and cache what you download.
- Code copied from DistillPod is GPL-3.0-only; record the DistillPod commit it came from next to it.
- Devices: use only the emulators `Libretto_api29` and `Libretto_api35`, always addressed as `-s emulator-<port>`. Never address an attached phone, never run `adb kill-server`, and leave the DistillPod emulators alone.
- Commit on the branch you were given. Do not push, tag or open pull requests unless asked.
