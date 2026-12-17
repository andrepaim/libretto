# Libretto

Read-along audiobooks for Android: free LibriVox recordings with the book's text following the voice, and an AI companion. The plan and the decisions made so far are in `docs/proposal.md`. Phase 0 (feasibility) ended on 1 December 2026 without its test being run (proposal, section 11). Phase 1 (design) was approved the same day: the mockups are in `design/mockups/` and the position rules in `docs/position-rules.md`. Phase 2 (the first Android build, one prepared book) produced alpha 1, which is on the owner's phone; its check continues there. Phase 3 (the AI companion, on the user's own ChatGPT account) produced alpha 2, also on the phone. Phase 4 (the catalog and the full player) produced alpha 3, also on the phone. The owner then brought transcripts made on the phone forward, ahead of Phase 5 (proposal, section 11, "Transcripts on the phone, brought forward"); that work produced alpha 4, also on the phone. Since 3 December 2026 `main` holds all of it, and releases are made by the pipeline from a version tag (`docs/releases.md`), signed with the same development key as the hand-built alphas; the first is alpha 5. The repository, published alphas and build-data bundle are public. See `docs/releases.md` and `docs/book-packs.md` for distribution and publication checks.

## Layout

- `docs/proposal.md`: the plan. Section 7 describes how matching works, section 11 the Phase 0 test.
- `docs/formats.md`: the files the tools pass to each other. This is the contract between tools. Do not change the meaning of a field without changing the document in the same commit.
- `importer/`: the text importer, Kotlin on the JVM with no Android dependencies. It later ships inside the app, so the same bytes must always give the same output on a desktop and on Android.
- `core/`: the app's logic that needs no Android (reading and validating a prepared edition, timing lookups, the position rules), Kotlin on the JVM, tested on a desktop.
- `app/`: the Android app. `gradle/build-logic/`: its build step that copies one prepared edition into the build.
- `design/`: the approved mockups, palette and icon.
- `tools/`: Python package `libretto_tools`, the desktop preparation tools. One module per command.
- `testdata/`: small fixtures shared by the Kotlin and Python tests.
- `release/`: the signing certificate releases must carry and the manifest of the build data; `docs/releases.md`: how a release is cut.
- `third_party/`: pinned upstream sources as Git submodules.
- `data/`: ignored. Audio, book texts, models, recognition output and labels live here and nowhere else.

## Commands

```sh
# Python tools
cd tools && uv venv .venv && uv pip install -e '.[dev]'
.venv/bin/python -m pytest -q

# Recogniser (once): the pinned whisper.cpp and the audio decoder, built into data/build/
git submodule update --init third_party/whisper.cpp && tools/scripts/build_whisper.sh

# Importer (JDK 17; on this machine: export JAVA_HOME=$HOME/.local/share/distillpod-tools/jdk-17.0.21+9)
./gradlew :importer:test :core:test

# App (also: export ANDROID_HOME=$HOME/.local/share/distillpod-tools/sdk)
./gradlew :app:testDebugUnitTest :build-logic:test
LIBRETTO_PACK=data/recordings/11117/pack/11117.edition-pack.json ./gradlew :app:assembleDebug   # without it: no book
LIBRETTO_PACK=data/recordings/11117/pack/11117.edition-pack.json LIBRETTO_CATALOG=data/published/2026-11-30 ./gradlew :app:assembleDebug   # alpha 3 and 4: the book and the catalog of every recording; without LIBRETTO_CATALOG: no catalog
ANDROID_SERIAL=emulator-<port> ./gradlew :app:connectedDebugAndroidTest   # emulators only; see app/README.md

# Release (docs/releases.md): pushing tag v<version> on main publishes a signed alpha in the repository's Releases, which are public
PYTHONPATH=tools python3 -m libretto_tools.release_metadata --tag v<version>   # tag, version and floor
LIBRETTO_PACK=data/recordings/11117/pack/11117.edition-pack.json LIBRETTO_CATALOG=data/published/2026-11-30 ./gradlew :app:lintRelease :app:assembleRelease   # unsigned release APK
```

## Rules

- Never commit audio, book texts, models, recognition output, labels or anything else from `data/`. Tests use small fixtures written for the purpose; a few sentences of a public-domain book are fine, a whole book is not.
- Write the test first for behaviour that can be tested, see it fail, then make it pass. Run the tests before saying something works, and report what you ran.
- Python: standard library first. A new dependency goes into `tools/pyproject.toml` with a reason in the commit message.
- Be polite to upstream services: identify the tool in the User-Agent without any personal detail, pause between requests, never fetch from `gutenberg.org` itself (use a mirror such as `aleph.pglaf.org`), and cache what you download.
- Code copied from DistillPod is GPL-3.0-only; record the DistillPod commit it came from next to it.
- Devices: use only the emulators `Libretto_api29` and `Libretto_api35`, always addressed as `-s emulator-<port>`. Never address an attached phone, never run `adb kill-server`, and leave the DistillPod emulators alone.
- Commit on the branch you were given. Do not push, tag or open pull requests unless asked.
