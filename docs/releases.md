# Releases

Pushing a version tag `v<version>` for a commit on `main` makes GitHub Actions build the app with its book and catalog, sign it, and publish it as a prerelease. **The repository and its [published releases](https://github.com/andrepaim/libretto/releases) are public.** Anyone can download the APK without a GitHub account.

For installation, use the [Android instructions](../README.md#install). For release engineering, distinguish three types of assets.

| Tag | Purpose | Update policy |
| --- | --- | --- |
| `v<version>` | Signed APK, source archive, notices, checksums, and build information | Publish a new version for each correction |
| `build-data-…` | The reviewed edition and catalog used to build an APK | Publish a new bundle under a fresh tag and update the manifest |
| [`read-along-v1`](book-packs.md) | Downloadable text and sentence timings | Replace the index after verifying new assets. Retain earlier hash-named packs. |

The tag must match `librettoVersionName` in [gradle.properties](../gradle.properties) with a leading `v`. Android uses `librettoVersionCode` to order updates. [Current notes](releases/current.md) describe the published version. Collect pending user-visible changes in [unreleased notes](releases/unreleased.md).

## Verify a published APK

Use the checkout corresponding to the release, with GitHub CLI, Python 3.11+, `sha256sum`, JDK 17, and Android Build Tools 35.0.0. Run from the repository root. The following commands read the version from the checkout and download the assets into a fresh directory. They do not publish anything or install the app.

```sh
set -e
repo=andrepaim/libretto
version=$(sed -n 's/^librettoVersionName=//p' gradle.properties)
dir=$(mktemp -d)
gh release download "v$version" --repo "$repo" --dir "$dir"
(cd "$dir" && sha256sum --check SHA256SUMS)
PYTHONPATH=tools python3 -m libretto_tools.release_metadata \
  --apk "$dir/libretto-$version.apk" --build-tools "$ANDROID_HOME/build-tools/35.0.0" \
  --build-data release/build-data.json --verify-signature
```

Expect four successful checksum checks and `"signatureVerified": true`. The verifier checks the APK identity, the pinned certificate, and the bundled data. The separate `--tag` check enforces a **new release’s** version ordering against other local tags, so it can reject a historical version even if that APK is authentic.

## The policy

- A release is cut when there is a build worth installing. Merging to `main` publishes nothing; only a version tag does.
- Every release has a new, higher version code. A code is never reused, even when a tag failed and published nothing. The pipeline enforces it: the code must be higher than the one in `gradle.properties` at every other `v*` tag, checked when the run starts and again just before signing, against every tag pushed by then.
- Push one version tag at a time and wait for publication. The `publish-alpha` concurrency group serializes the runs. GitHub keeps only one waiting run per group: a third tag pushed while one run is going and another is waiting cancels the waiting one. Rerunning that cancelled run later fails the version-code check if a higher tag has been published since, which is the policy; tag a new, higher version instead.
- Keep published app releases and their tags unchanged. A mistake is fixed by the next version.
- The pipeline publishes nothing below the floor in `release/release.json` (`minimumVersionCode`, today 5). Alphas 1 to 4 were debug builds made by hand on the owner's machine and installed over USB; their tags (`v0.1.0-alpha.1` to `v0.1.0-alpha.4`) mark the commits they were built from and have no pipeline release.
- Installing on the owner's phone is the owner's step, or an agent's only when the owner asks, each time.

## What the pipeline does

`.github/workflows/release.yml` runs on a pushed tag `v*`. GitHub reads the workflow from the tagged commit, so a tag on a commit older than this file starts nothing at all; that is why the four historical tags are safe whenever they are pushed. It also means every check below is only as good as the tagged commit's copy of the file: see "Who can reach the signing key".

1. **Verify tagged source.** The tagged commit is on `main`; the tag equals the version in `gradle.properties`; the version code is not below the floor and is higher than the code at every other `v*` tag (read from the tagged commits, so a failed tag's code counts as used and the same tag can run again); `docs/releases/current.md` names the version (`python -m libretto_tools.release_metadata --tag`).
2. **Validation.** The whole of `.github/workflows/ci.yml`, called with `build_release: true`: the Python tools' tests, the importer, core, build-logic and app unit tests, `lintDebug`, the debug build without data, and the **unsigned release build**. That job downloads the build-data bundle (below), checks its size and SHA-256 against `release/build-data.json`, unpacks it outside the checkout and points `LIBRETTO_PACK` and `LIBRETTO_CATALOG` at it, runs `:app:lintRelease :app:assembleRelease`, checks the APK's package, version, that it is not debuggable and that it carries exactly the bundle's pack, `recording.json` and prepared catalog, and a catalog store that matches its manifest and whose SHA-256 and number of recordings are the ones `release/build-data.json` records for the bundle (`catalogStoreSha256`, `catalogRecordings`), and keeps the APK as an artifact for one day. A missing bundle, a bundle that does not verify, or an APK without its data fails the run: it never ships an empty app.
3. **Sign and publish** (GitHub environment `alpha-release`). The keystore is decoded from the environment's secrets into a private temporary file, deleted when the step ends. The APK is aligned for 16 KB pages (`zipalign -P 16 -f 4`), signed with `apksigner`, and checked again: alignment, identity, data, and that it has exactly one signer whose certificate SHA-256 is the one pinned in `release/release.json`. A different key fails here, before anything is published. Then the corresponding source is packed (`python -m libretto_tools.source_archive`: every tracked file of the tagged commit and the pinned whisper.cpp source), `SHA256SUMS` is written, and a prerelease named `Libretto v<version>` is published with the notes from `docs/releases/current.md` and five assets:
   - `libretto-<version>.apk`, the app;
   - `libretto-<version>-source.tar.gz`, the corresponding source (GPL-3.0-only);
   - `build-info.json`: version, application ID, certificate, APK size and SHA-256, the build data used, commit and workflow run;
   - `THIRD_PARTY_NOTICES.md`;
   - `SHA256SUMS`, the SHA-256 of the other four.

   The release is created as a draft with its assets, then published. A rerun first looks at the tag's release (`python -m libretto_tools.release_publication`): with none it creates it; with exactly one draft holding no other assets it looks once more, immediately before the upload, that the tag's one release is still that draft (`--confirm-draft`), then replaces that draft's assets and publishes it; with a published release, two drafts, foreign assets or a failed lookup it stops and changes nothing. Whichever way it went, the release is published as a prerelease with this run's title and notes, so a resumed draft made by hand (perhaps not marked prerelease) does not become a full release.

   **Release immutability.** A manual publication between the final draft check and asset upload can race with the workflow. Repository-wide immutability could protect APK releases, but the current read-along publisher replaces `index.json` on an existing release. Migrate that index before enabling immutability for the repository.

The scripts are modules of `tools/libretto_tools/` (standard library only), tested in `tools/tests/test_release_*.py`, `test_build_data.py`, `test_source_archive.py` and `test_workflows.py` (the workflow's publication rules, read as text). The workflow runs them with `PYTHONPATH=tools python3 -m ...`; nothing is installed.

## The signing key

<!-- ORCHESTRATOR: the owner decided on 3 December 2026 to keep the debug key ("Keep the debug key"). This section is written for that answer. If the owner ever moves to a dedicated key, follow "Changing the key" below (a rotation, not an uninstall) and change certificateSha256 in release/release.json in the same commit; never delete the debug keystore, which DistillPod's releases need. -->

**Published alphas are signed with the development key that signed alphas 1 to 4.** That is the Android debug keystore of the owner's machine, which Android Studio and Gradle create by themselves (alias `androiddebugkey`). Its certificate SHA-256 is:

```text
5f384697c782acfaba9db54bca0149b1a7f59bfb9b21fcef70360b3c392fc5c7
```

The owner chose it for continuity: Android installs an update only when it is signed with the same key as the app on the phone, or with a newer key the old one has vouched for (below), so a release signed with this key installs over alpha 4 and keeps the book, the place, the downloaded audio, the transcripts and the ChatGPT connection.

It is a development key, a weaker identity than a dedicated one: it was made without a chosen password (Android's default, `android`), it lives as an ordinary file on a development machine, and the same file signs every debug build made there, DistillPod's too, which has the same certificate. **DistillPod's published releases are signed with this same key**, so it is DistillPod's release key as much as Libretto's. Anyone holding a copy can sign an APK that installs over Libretto, and over DistillPod, on any phone that has them. The alphas are public, so this risk extends to everyone who installs them. See “Changing the key” below for how to rotate it without losing app data.

The fingerprint above is pinned in `release/release.json` (`certificateSha256`). The publish job compares the signed APK's certificate with it and fails if they differ, so a wrong secret can never publish an APK that would not install over the last one.

The four secrets of the `alpha-release` environment hold the keystore: `ALPHA_KEYSTORE_BASE64` (the file, base64), `ALPHA_KEYSTORE_PASSWORD`, `ALPHA_KEY_ALIAS` and `ALPHA_KEY_PASSWORD`. Keep a private backup of the keystore outside the repository. **Never delete this keystore or its backups**, whatever Libretto is later signed with: DistillPod needs it for every update, and Libretto needs it to vouch for any newer key.

### Changing the key

The alphas are already public and still use the shared development key. A dedicated signing key remains a migration task before Google Play distribution. Preserve the existing signing history for installed users. Work outside the repository and keep all private keys out of Git.

**A planned move, the old key at hand: rotate.** Since Android 9 (API 28), APK Signature Scheme v3 carries a *lineage*: a record, signed by the old key, that the new key succeeds it. An update signed with the new key and carrying that lineage installs over the old one and keeps all of the app's data. Libretto's `minSdk` is 29, so this holds on every phone it supports; no uninstall. In a private folder outside the repository (`keytool` asks for a password; a PKCS12 keystore uses the same one for the store and the key):

```sh
keytool -genkeypair -keystore libretto-alpha.p12 -storetype PKCS12 \
  -alias libretto-alpha -keyalg RSA -keysize 4096 -sigalg SHA256withRSA \
  -validity 10000 -dname "CN=Libretto alpha"
keytool -list -v -keystore libretto-alpha.p12 -alias libretto-alpha \
  | sed -n 's/^[[:space:]]*SHA256: //p' | tr -d : | tr A-F a-f      # the new fingerprint
apksigner rotate --out libretto.lineage \
  --old-signer --ks ~/.android/debug.keystore --ks-key-alias androiddebugkey \
  --new-signer --ks libretto-alpha.p12 --ks-key-alias libretto-alpha
apksigner sign --ks ~/.android/debug.keystore --ks-key-alias androiddebugkey \
  --next-signer --ks libretto-alpha.p12 --ks-key-alias libretto-alpha \
  --lineage libretto.lineage --rotation-min-sdk-version 28 --out signed.apk aligned.apk
apksigner verify --verbose --print-certs signed.apk   # v3 signer: the new key, with the lineage
```

`--rotation-min-sdk-version 28` makes the new key apply on every supported level; without it recent `apksigner` applies it only from Android 13. Before the first release with the new key:

1. Change the publish job and `release_metadata` together: the job signs as above (the old key and the lineage also become secrets), and the certificate check accepts exactly this lineage, the new key last, instead of one certificate. Put the new fingerprint in `release/release.json` in the same commit.
2. Prove it on both emulators, with throwaway keys made the same way: install a build signed with the "old" throwaway key on `Libretto_api29` and `Libretto_api35`, save a place and download a part, install the rotated build with `adb -s emulator-<port> install -r`, and check the place and the part are still there. Only then sign a release.
3. Keep the old keystore and its backups (above). DistillPod goes on with it unchanged.

**The key is exposed** (someone else may hold a copy). The old key still exists, so rotate as above; there is no uninstall. Check with `apksigner lineage --in libretto.lineage --print-certs` that the old signer is not allowed to roll back, so a phone that has taken the rotated update refuses a later update signed with the old key alone. An exposed debug key is exposed for DistillPod too: it needs the same rotation in its own repository. Keep the old keystore: it is still the only key that can sign the lineage.

**The key is lost** (no copy anywhere). Nothing can vouch for a new key, so this is the one case that costs an uninstall. Make the new key as above, set the four secrets as in "Before the first release" below, put its fingerprint in `release/release.json` in the release commit, and say in that release's notes that the app must be uninstalled first (Settings, Apps, Libretto, Uninstall; this deletes the downloaded audio, places, transcripts and the ChatGPT connection). DistillPod has lost its key too and needs the same.

## Initial repository setup

The repository is already configured. Skip setup for routine releases. The owner or authorized operator should verify these settings when migrating the workflow.

1. Restrict the `alpha-release` environment to version tags matching `v*`. Review tag permissions and environment protection before granting anyone write access.
2. Confirm that the keystore certificate matches the fingerprint in [release.json](../release/release.json). Store the four signing secrets listed above in the environment. Keep backups outside the repository.
3. Confirm that the release named by the [build manifest](../release/build-data.json) contains the expected archive. Follow [the bundle procedure](#refresh-the-bundle) for a new catalog.

The repository was private at initial setup and is now public. The following commands inspect the current configuration without changing it. GitHub CLI access to environment metadata requires the appropriate repository permissions.

```sh
repo=andrepaim/libretto
gh api "repos/$repo/environments/alpha-release/deployment-branch-policies"
gh secret list --env alpha-release --repo "$repo"
gh release view build-data-2026-11-30 --repo "$repo" --json assets --jq '.assets[] | [.name, .size]'
```

### Who can reach the signing key

GitHub runs the workflow from the tagged commit. Its check for membership in `main` cannot replace protection of the tag and signing environment. Treat permission to push matching tags and change the workflow as sensitive access to both apps’ signing identity.

Keep write access restricted while this key also signs DistillPod. Protect creation, movement, and deletion of `v*` tags and consider requiring approval for the signing environment.

## Cutting a release

Start in the repository root with a full checkout and current tags. These steps assume a clean working tree and the release operator’s authorization. Use `repo=andrepaim/libretto` and replace placeholders with the chosen version and commit.

1. **Scope.** Look at what changed since the last published release (`git log --oneline <last tag>..main`). Unmerged work is not in it.
2. **Version.** In a branch, set `librettoVersionName` and a higher `librettoVersionCode` in `gradle.properties`.
3. **Notes.** Move what is ready from `docs/releases/unreleased.md` into `docs/releases/current.md`, rewritten for the person installing it: what is new, what it keeps, how to update, the honest limits. It must name the new version; the workflow checks. Keep the explanatory text in `unreleased.md` and reset the pending list to “Nothing yet.”
4. **Check locally.** Fetch the remote tags with `git fetch origin --tags`. `PYTHONPATH=tools python3 -m libretto_tools.release_metadata --tag v<version>` must print the version, and the [usual tests](../CLAUDE.md#commands) must pass.
5. **Merge to `main`** and push it. Wait for CI on that commit to pass.
6. **Confirm the release commit** before tagging it.

   ```sh
   git fetch origin main --tags
   commit=$(git rev-parse origin/main)
   version=$(git show "$commit:gradle.properties" | sed -n 's/^librettoVersionName=//p')
   echo "$commit $version"
   ```

   Check that the printed commit and version are the reviewed ones and that CI passed for this exact commit. Then publish only the new tag.

   ```sh
   git tag -a "v$version" "$commit" -m "Libretto v$version" &&
     git push origin "refs/tags/v$version"
   ```

7. **Watch the matching run.** In [Publish APK](https://github.com/andrepaim/libretto/actions/workflows/release.yml), check the tag and source commit before selecting a run. Use `gh run watch <run-id> --repo "$repo" --exit-status`.
8. [Verify the published APK](#verify-a-published-apk) from the tagged checkout. Compare the commit in `build-info.json` with the commit selected in step 6.
9. **Install on the phone.** Open [Releases](https://github.com/andrepaim/libretto/releases) in a browser and choose the new Libretto alpha. Download `libretto-<version>.apk`, open it, allow installation from that browser if Android asks, and choose **Update**. If installation fails or Android reports a conflict, check the signing certificate. Do not uninstall without the owner’s decision, since uninstalling deletes the app’s data. For USB installation, only when the owner asks, run `adb -s <the phone’s serial> install -r libretto-<version>.apk`.
10. **Verify on the phone**: Settings, Apps, Libretto shows the new version; the shelf, the place and the downloaded audio are still there; Search finds a book.

## When a run fails half-way

- **Before publish** (source or validation failed): nothing was created on GitHub except the run and, for the release build, a one-day artifact. Read the log. If the fault is in the code, fix it on `main` with a **new version code and tag**; do not move the tag. If it was GitHub's own trouble (a download that broke, a runner lost), rerun the run on the same tag: it builds the same source again.
- **During publish**, before the release exists: rerun all jobs. Rerunning only the failed job works within a day, while the unsigned APK artifact is kept.
- **A draft release exists** (the publish job stopped after `gh release create` and before `gh release edit --draft=false`): rerun; the job finds exactly one draft, replaces its assets with newly built ones and publishes it. If it says the draft holds other assets or there are two drafts, look at them on GitHub and delete the stray draft by hand (`gh release delete v<version> --repo "$repo"` on a **draft** only), then rerun.
- **The release is published**: a rerun stops at once and changes nothing. A fault in it is fixed by the next version.
- **The certificate check failed**: the secrets hold another key than the one pinned. Fix the secrets, never the pin, unless the owner decided to change keys.
- **The build data did not verify**: the uploaded bundle is not the one `release/build-data.json` names. Upload the right one under the tag the manifest names (below), if the original asset is missing. If the committed manifest is wrong, correct it on a new commit and use a higher version code and a new tag. Rerunning an existing tag cannot pick up changes on `main`.
- **The catalog store is not the recorded one** (`catalogStoreSha256`): either the build step made another store from the same bundle, which is a fault to find, or core's store format changed on purpose. Only in the second case record the new value (below, "The catalog store's reference") in a new commit and tag.

## The build data

The release build downloads one prepared edition and the catalog as a **public build-data bundle** from a separate GitHub release. The committed manifest `release/build-data.json` identifies the release tag, asset name, size, SHA-256 and paths, plus the size and SHA-256 of each file. Local copies in `data/` stay out of Git.

The bundle holds exactly what the build step reads, in the layout it expects:

| In the bundle | Read by |
|---|---|
| `recordings/11117/recording.json` | `bundlePack`, copied beside the pack |
| `recordings/11117/pack/11117.edition-pack.json` | `LIBRETTO_PACK` |
| `published/2026-11-30/one-file/catalog.json` | `LIBRETTO_CATALOG`: `bundleCatalog` makes the phone's store from it |
| `published/2026-11-30/prepared/catalog.json` | `LIBRETTO_CATALOG`: copied as `prepared.json` |

The catalog JSON is not gzipped inside, because the build step reads it plain; the archive itself is gzipped, 22 MB for 105 MB of catalog. The release of 3 December 2026 was checked locally: a release build from the unpacked bundle and one from `data/` directly gave byte-identical unsigned APKs, with the same `assets/catalog/all.lbcat` (`2513aeb5…`, the store alpha 4 carries) and the same pack (`adac6f54…`).

### Refresh the bundle

When the catalog or bundled edition changes, use a new build-data tag. A change to downloadable editions alone needs only the [read-along index](book-packs.md). Run the following from the root after preparing the pack and publishing the matching local catalog. The values below illustrate the existing inputs. For a new bundle set the appropriate date, recording ID, and **unused** tag.

```sh
set -e
day=2026-11-30
id=11117
bundle_tag="build-data-$day"
out=$(mktemp -d)
PYTHONPATH=tools python3 -m libretto_tools.build_data make \
  --pack "data/recordings/$id/pack/$id.edition-pack.json" --catalog "data/published/$day" \
  --output-dir "$out" --tag "$bundle_tag" > "$out/manifest.json"
```

`make` checks the reviewed pack, catalog, and complete `recording.json`. The prepared catalog must offer the same recording with matching files. If metadata came from a partial fetch, fetch the full recording before building. The archive contains one pack. Other synchronized texts use the separate download index.

Build the unsigned APK with these inputs. Record its compact catalog SHA-256 and recording count in the staged manifest. Repeat this step if the compact store format changes.

```sh
LIBRETTO_PACK="data/recordings/$id/pack/$id.edition-pack.json" \
LIBRETTO_CATALOG="data/published/$day" ./gradlew :app:assembleRelease
PYTHONPATH=tools python3 -m libretto_tools.build_data store --manifest "$out/manifest.json" \
  --apk app/build/outputs/apk/release/app-release-unsigned.apk
```

Inspect the staged manifest and confirm distribution rights. For publication, set `repo` to the target repository. Choose a unique `bundle_tag` before running `make`, even if the catalog date is unchanged. Only copy the staged manifest after a successful upload. Never replace an archive referenced by an existing release.

```sh
gh release create "$bundle_tag" --repo "$repo" --target main --prerelease --latest=false \
  --title "Libretto build data $day" --notes "Build inputs only. See docs/releases.md." \
  "$out/libretto-build-data-$day.tar.gz" &&
  cp "$out/manifest.json" release/build-data.json
```

Commit the new manifest with the release changes. Update the bundle URL, example paths, and catalog figures in the [main README](../README.md), [Android guide](../app/README.md), and this guide. Verify a clean download before tagging the app.

## Building and checking locally

Use the [public bundle instructions](../README.md#include-the-release-catalog-and-book) to unpack the current inputs into `data/release/`. Adjust the paths to match the checked-out manifest if testing a different bundle.

```sh
LIBRETTO_PACK=data/release/recordings/11117/pack/11117.edition-pack.json \
LIBRETTO_CATALOG=data/release/published/2026-11-30 \
  ./gradlew :app:lintRelease :app:assembleRelease
PYTHONPATH=tools python3 -m libretto_tools.release_metadata \
  --apk app/build/outputs/apk/release/app-release-unsigned.apk \
  --build-tools "$ANDROID_HOME/build-tools/35.0.0" --build-data release/build-data.json
```

The unsigned APK is non-debuggable and excludes the debug-only loopback HTTP configuration. It cannot be installed until signed. For ordinary emulator testing, use the [debug build](../app/README.md#install). Never uninstall a published build to test a differently signed APK on a device containing user data.

## Rights

The APK and the public build-data bundle both include the LibriVox catalog with its summaries and the full text of one prepared edition. The distribution rule in [the proposal](proposal.md) (section 4) remains open. Check clearance before adding material to the bundle. [Downloadable editions](book-packs.md) have a separate public release and their own publication checks.
