# Releases

A Libretto alpha is published by pushing a version tag. Pushing `v<version>` for a commit on `main` makes GitHub Actions build the app with its book and catalog, sign it, and publish it as a prerelease in this repository's Releases. The owner downloads the APK on the phone and installs it over the previous alpha. The repository and its releases are private.

The version is `librettoVersionName` and `librettoVersionCode` in `gradle.properties`. The tag is exactly `v` followed by the version name, for example `v0.1.0-alpha.5`. The notes are `docs/releases/current.md`; what has been merged since the last release and is not in its notes yet goes in `docs/releases/unreleased.md`.

## The policy

- A release is cut when there is a build worth installing. Merging to `main` publishes nothing; only a version tag does.
- Every release has a new, higher version code. A code is never reused, even when a tag failed and published nothing. The pipeline enforces it: the code must be higher than the one in `gradle.properties` at every other `v*` tag, checked when the run starts and again just before signing, against every tag pushed by then.
- Tags are published one at a time, in the order they were pushed: every run of the release workflow is in one concurrency group (`publish-alpha`), so a second tag's run waits until the first has finished, and a slower run can never publish a lower version code after a higher one. GitHub keeps only one waiting run per group: a third tag pushed while one run is going and another is waiting cancels the waiting one. Rerunning that cancelled run later fails the version-code check if a higher tag has been published since, which is the policy; tag a new, higher version instead.
- A published release is never changed and its tag never moved. A mistake is fixed by the next version.
- The pipeline publishes nothing below the floor in `release/release.json` (`minimumVersionCode`, today 5). Alphas 1 to 4 were debug builds made by hand on the owner's machine and installed over USB; their tags (`v0.1.0-alpha.1` to `v0.1.0-alpha.4`) mark the commits they were built from and have no pipeline release.
- Installing on the owner's phone is the owner's step, or an agent's only when the owner asks, each time.

## What the pipeline does

`.github/workflows/release.yml` runs on a pushed tag `v*`. GitHub reads the workflow from the tagged commit, so a tag on a commit older than this file starts nothing at all; that is why the four historical tags are safe whenever they are pushed. It also means every check below is only as good as the tagged commit's copy of the file: see "Who can reach the signing key".

1. **Verify tagged source.** The tagged commit is on `main`; the tag equals the version in `gradle.properties`; the version code is not below the floor and is higher than the code at every other `v*` tag (read from the tagged commits, so a failed tag's code counts as used and the same tag can run again); `docs/releases/current.md` names the version (`python -m libretto_tools.release_metadata --tag`).
2. **Validation.** The whole of `.github/workflows/ci.yml`, called with `build_release: true`: the Python tools' tests, the importer, core, build-logic and app unit tests, `lintDebug`, the debug build without data, and the **unsigned release build**. That job downloads the build-data bundle (below), checks its size and SHA-256 against `release/build-data.json`, unpacks it outside the checkout and points `LIBRETTO_PACK` and `LIBRETTO_CATALOG` at it, runs `:app:lintRelease :app:assembleRelease`, checks the APK's package, version, that it is not debuggable and that it carries exactly the bundle's pack, `recording.json` and prepared catalog, and a catalog store that matches its manifest and whose SHA-256 and number of recordings are the ones `release/build-data.json` records for the bundle (`catalogStoreSha256`, `catalogRecordings`), and keeps the APK as an artifact for one day. A missing bundle, a bundle that does not verify, or an APK without its data fails the run: it never ships an empty app.
3. **Sign and publish** (GitHub environment `alpha-release`). The keystore is decoded from the environment's secrets into a private temporary file, deleted when the step ends. The APK is aligned for 16 KB pages (`zipalign -P 16 -f 4`), signed with `apksigner`, and checked again: alignment, identity, data, and that it has exactly one signer whose certificate SHA-256 is the one pinned in `release/release.json`. A different key fails here, before anything is published. Then the corresponding source is packed (`python -m libretto_tools.source_archive`: every tracked file of the tagged commit and the pinned whisper.cpp source), `SHA256SUMS` is written, and a prerelease named `Libretto v<version>` is published with the notes from `docs/releases/current.md` and five assets:
   - `libretto-<version>.apk`, the app;
   - `libretto-<version>-source.tar.gz`, the corresponding source (GPL-3.0);
   - `build-info.json`: version, application ID, certificate, APK size and SHA-256, the build data used, commit and workflow run;
   - `THIRD_PARTY_NOTICES.md`;
   - `SHA256SUMS`, the SHA-256 of the other four.

   The release is created as a draft with its assets, then published. A rerun first looks at the tag's release (`python -m libretto_tools.release_publication`): with none it creates it; with exactly one draft holding no other assets it looks once more, immediately before the upload, that the tag's one release is still that draft (`--confirm-draft`), then replaces that draft's assets and publishes it; with a published release, two drafts, foreign assets or a failed lookup it stops and changes nothing. Whichever way it went, the release is published as a prerelease with this run's title and notes, so a resumed draft made by hand (perhaps not marked prerelease) does not become a full release.

   **Recommended on GitHub: immutable releases**, a repository setting (`gh api "repos/$repo/immutable-releases"` shows it; off as of 4 December 2026). The workflow's checks leave a window of about a second between the last look and the upload in which a draft published by hand would still have its assets replaced; with immutable releases GitHub itself refuses any change to a published release, which is the policy above. Drafts stay editable, so this pipeline works unchanged. A change on GitHub for the owner.

The scripts are modules of `tools/libretto_tools/` (standard library only), tested in `tools/tests/test_release_*.py`, `test_build_data.py`, `test_source_archive.py` and `test_workflows.py` (the workflow's publication rules, read as text). The workflow runs them with `PYTHONPATH=tools python3 -m ...`; nothing is installed.

## The signing key

<!-- ORCHESTRATOR: the owner decided on 3 December 2026 to keep the debug key ("Keep the debug key"). This section is written for that answer. If the owner ever moves to a dedicated key, follow "Changing the key" below (a rotation, not an uninstall) and change certificateSha256 in release/release.json in the same commit; never delete the debug keystore, which DistillPod's releases need. -->

**Published alphas are signed with the development key that signed alphas 1 to 4.** That is the Android debug keystore of the owner's machine, which Android Studio and Gradle create by themselves (alias `androiddebugkey`). Its certificate SHA-256 is:

```text
5f384697c782acfaba9db54bca0149b1a7f59bfb9b21fcef70360b3c392fc5c7
```

The owner chose it for continuity: Android installs an update only when it is signed with the same key as the app on the phone, or with a newer key the old one has vouched for (below), so a release signed with this key installs over alpha 4 and keeps the book, the place, the downloaded audio, the transcripts and the ChatGPT connection.

It is a development key, a weaker identity than a dedicated one: it was made without a chosen password (Android's default, `android`), it lives as an ordinary file on a development machine, and the same file signs every debug build made there, DistillPod's too, which has the same certificate. **DistillPod's published releases are signed with this same key**, so it is DistillPod's release key as much as Libretto's. Anyone holding a copy can sign an APK that installs over Libretto, and over DistillPod, on any phone that has them. That is acceptable for private alphas installed by their owner and for nothing more.

The fingerprint above is pinned in `release/release.json` (`certificateSha256`). The publish job compares the signed APK's certificate with it and fails if they differ, so a wrong secret can never publish an APK that would not install over the last one.

The four secrets of the `alpha-release` environment hold the keystore: `ALPHA_KEYSTORE_BASE64` (the file, base64), `ALPHA_KEYSTORE_PASSWORD`, `ALPHA_KEY_ALIAS` and `ALPHA_KEY_PASSWORD`. Keep a private backup of the keystore outside the repository. **Never delete this keystore or its backups**, whatever Libretto is later signed with: DistillPod needs it for every update, and Libretto needs it to vouch for any newer key.

### Changing the key

Libretto must move to a key of its own before it is offered to anyone else, and in any case before Google Play (proposal, section 9, plans a separate upload key there). Three different cases; only the last one costs an uninstall.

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

## Before the first release (once)

These change GitHub and are done by the owner or the orchestrator, not by an agent on its own. `gh secret set` without `--body` reads the value from standard input or asks for it without echoing it. `base64 -w0` is GNU coreutils.

```sh
repo="$(gh repo view --json nameWithOwner --jq .nameWithOwner)"

# 1. The environment, which only tags v* may use.
gh api --method PUT "repos/$repo/environments/alpha-release" --input - <<'EOF'
{"deployment_branch_policy": {"protected_branches": false, "custom_branch_policies": true}}
EOF
gh api --method POST "repos/$repo/environments/alpha-release/deployment-branch-policies" -f name='v*' -f type=tag

# 2. The four secrets. For the debug key: the keystore Gradle uses, alias androiddebugkey, password android.
keystore=~/.android/debug.keystore
keytool -list -v -keystore "$keystore" -storepass android | grep 'SHA256:'   # must be the pinned fingerprint
base64 -w0 "$keystore" | gh secret set ALPHA_KEYSTORE_BASE64 --env alpha-release --repo "$repo"
gh secret set ALPHA_KEYSTORE_PASSWORD --env alpha-release --repo "$repo"      # android
gh secret set ALPHA_KEY_ALIAS --env alpha-release --repo "$repo" --body androiddebugkey
gh secret set ALPHA_KEY_PASSWORD --env alpha-release --repo "$repo"           # android
gh secret list --env alpha-release --repo "$repo"                             # the four names, no values

# 3. The build data (below), uploaded once under its own tag; main must already be on GitHub.
gh release create build-data-2026-11-30 --repo "$repo" --target main --prerelease --latest=false \
  --title "Build data 2026-11-30 (not an app release)" \
  --notes "The prepared edition and the catalog the release builds read. Not for installing. See docs/releases.md." \
  <folder>/libretto-build-data-2026-11-30.tar.gz        # the file build_data make wrote; its SHA-256 must be the manifest's
```

`keytool` prints the fingerprint with colons and in capitals; it is the same value. After step 3, `gh release view build-data-2026-11-30 --repo "$repo" --json assets --jq '.assets[] | [.name, .size]'` must show the asset name and the size in `release/build-data.json`.

Observed on 4 December 2026 in this private repository: the environment `alpha-release` with its tag policy `v*` and its four secrets was created by the commands above and used by the release of alpha 5, while rulesets and branch protection were refused (HTTP 403, "Upgrade to GitHub Pro or make this repository public"). Whether GitHub enforces the environment's tag policy on this plan has not been tested. Keep the secrets in the environment only: never as repository secrets, which every workflow on every branch could read.

### Who can reach the signing key

**Write access to this repository is access to the signing key.** GitHub runs the `release.yml` of the tagged commit, and the check that the commit is on `main` is a step of that same file; the environment checks only that the tag's name matches `v*`. So whoever can push a tag can push a commit whose `release.yml` leaves the check out and hands the secrets to anything, tag it `v<something>`, and receive the key that signs Libretto and DistillPod. A mistaken tag on an unmerged commit is safe: that commit's own workflow still checks and stops before the publish job.

Today only the owner can push (the one collaborator, no deploy keys), and the owner already holds the key. Therefore:

- Give no one else write access (a collaborator, a deploy key with write, an app or token with `contents: write`) while this key signs DistillPod's releases.
- When the plan or a public repository allows them, add a tag ruleset that lets only the owner create, move or delete `v*` tags, and a required reviewer (the owner) on the `alpha-release` environment, so a tag run waits for approval before it gets the secrets. Both are changes on GitHub for the owner.

## Cutting a release

1. **Scope.** Look at what changed since the last published release (`git log --oneline <last tag>..main`). Unmerged work is not in it.
2. **Version.** In a branch, set `librettoVersionName` and a higher `librettoVersionCode` in `gradle.properties`.
3. **Notes.** Move what is ready from `docs/releases/unreleased.md` into `docs/releases/current.md`, rewritten for the person installing it: what is new, what it keeps, how to update, the honest limits. It must name the new version; the workflow checks. Empty `unreleased.md` back to its heading.
4. **Check locally.** `PYTHONPATH=tools python3 -m libretto_tools.release_metadata --tag v<version>` must print the version, and the usual tests must pass (`CLAUDE.md`, Commands).
5. **Merge to `main`** and push it. Wait for CI on that commit to pass.
6. **Tag and push the tag**, only the tag:

   ```sh
   git tag -a v<version> <commit on main> -m "Libretto v<version>"
   git push origin refs/tags/v<version>
   ```

7. **Watch the run**: `gh run watch --repo "$repo" "$(gh run list --repo "$repo" --workflow release.yml --limit 1 --json databaseId --jq '.[0].databaseId')"`. It takes about as long as CI twice over (the release build compiles whisper.cpp again).
8. **Download into a new, empty folder and check**:

   ```sh
   gh release download v<version> --repo "$repo" --dir "$dir"
   (cd "$dir" && sha256sum --check SHA256SUMS)       # OK for all four files
   PYTHONPATH=tools python3 -m libretto_tools.release_metadata --tag v<version> \
     --apk "$dir/libretto-<version>.apk" --build-tools "$ANDROID_HOME/build-tools/35.0.0" \
     --build-data release/build-data.json --verify-signature
   ```

9. **Install on the phone.** On the phone: open the release page in the GitHub app or a browser signed in to GitHub (the repository is private), download `libretto-<version>.apk`, open it, allow the browser to install apps if Android asks, and choose **Update**. Android says "App not installed" or "conflicts with an existing package" if the APK is signed by another key: stop there and do not uninstall without the owner's decision, since that deletes the app's data. Or, only when the owner asks, over USB: `adb -s <the phone's serial> install -r libretto-<version>.apk`.
10. **Verify on the phone**: Settings, Apps, Libretto shows the new version; the shelf, the place and the downloaded audio are still there; Search finds a book.

## When a run fails half-way

- **Before publish** (source or validation failed): nothing was created on GitHub except the run and, for the release build, a one-day artifact. Read the log. If the fault is in the code, fix it on `main` with a **new version code and tag**; do not move the tag. If it was GitHub's own trouble (a download that broke, a runner lost), rerun the run on the same tag: it builds the same source again.
- **During publish**, before the release exists: rerun all jobs. Rerunning only the failed job works within a day, while the unsigned APK artifact is kept.
- **A draft release exists** (the publish job stopped after `gh release create` and before `gh release edit --draft=false`): rerun; the job finds exactly one draft, replaces its assets with newly built ones and publishes it. If it says the draft holds other assets or there are two drafts, look at them on GitHub and delete the stray draft by hand (`gh release delete v<version> --repo "$repo"` on a **draft** only), then rerun.
- **The release is published**: a rerun stops at once and changes nothing. A fault in it is fixed by the next version.
- **The certificate check failed**: the secrets hold another key than the one pinned. Fix the secrets, never the pin, unless the owner decided to change keys.
- **The build data did not verify**: the uploaded bundle is not the one `release/build-data.json` names. Upload the right one under the tag the manifest names (below), or commit the manifest of the bundle that is there, and rerun.
- **The catalog store is not the recorded one** (`catalogStoreSha256`): either the build step made another store from the same bundle, which is a fault to find, or core's store format changed on purpose. Only in the second case record the new value (below, "The catalog store's reference") in a new commit and tag.

## The build data

A useful build needs one prepared edition and the catalog, and both live in `data/`, which is never committed. The release build gets them from one archive, the **build-data bundle**, kept as an asset of a release in this same private repository and named in the committed manifest `release/build-data.json` (its tag, asset name, size and SHA-256, the two paths, and each file's size and SHA-256).

The bundle holds exactly what the build step reads, in the layout it expects:

| In the bundle | Read by |
|---|---|
| `recordings/11117/recording.json` | `bundlePack`, copied beside the pack |
| `recordings/11117/pack/11117.edition-pack.json` | `LIBRETTO_PACK` |
| `published/2026-11-30/one-file/catalog.json` | `LIBRETTO_CATALOG`: `bundleCatalog` makes the phone's store from it |
| `published/2026-11-30/prepared/catalog.json` | `LIBRETTO_CATALOG`: copied as `prepared.json` |

The catalog JSON is not gzipped inside, because the build step reads it plain; the archive itself is gzipped, 22 MB for 105 MB of catalog. The release of 3 December 2026 was checked locally: a release build from the unpacked bundle and one from `data/` directly gave byte-identical unsigned APKs, with the same `assets/catalog/all.lbcat` (`2513aeb5…`, the store alpha 4 carries) and the same pack (`adac6f54…`).

**Refreshing it** when the catalog is published again or the prepared set changes:

```sh
cd tools
.venv/bin/python -m libretto_tools.build_data make \
  --pack ../data/recordings/<id>/pack/<id>.edition-pack.json --catalog ../data/published/<date> \
  --output-dir <a folder outside the repository> --tag build-data-<date> > ../release/build-data.json
gh release create build-data-<date> --repo "$repo" --target main --prerelease --latest=false \
  --title "Build data <date> (not an app release)" --notes "See docs/releases.md." \
  <that folder>/libretto-build-data-<date>.tar.gz
```

Then record the catalog store's reference (below) before committing the manifest: `make` writes a manifest without it, and a release build refuses such a manifest.

`make` refuses a pack that does not pass the publication check (an unreviewed or damaged pack) or that the folder's prepared catalog does not offer with read-along and the same files, so rebuild the catalog after changing the prepared set, and bundle the pack together with that catalog. It also refuses a `recording.json` beside the pack that the phone could not download the book from: a partial fetch (`fetch recording --first-file` writes one over the whole list), one without files or with a file that has no address, size or SHA-1, or one whose files are not the pack's by name, size and SHA-1 in order; fetch the recording again in full. Commit the new `release/build-data.json` in the release commit; the next tag builds with it. The same inputs always give the same bytes, so making it again from the same `data/` gives the same manifest. A new tag per bundle keeps older release commits buildable: never replace the asset of a tag a manifest on `main` names. Today the bundle carries one pack; more prepared books need `bundlePack` to take more than one first.

**The catalog store's reference.** The phone's catalog store (`assets/catalog/all.lbcat`) is made during the build by core's `BundledStore` from the bundle's `one-file/catalog.json`. It depends only on that catalog and on core's store format (docs/formats.md section 16, "Made beforehand"), so its SHA-256 is fixed for a bundle, and `release/build-data.json` records it as `catalogStoreSha256`, with `catalogRecordings`. Every release APK's store is checked against it, an outside reference the APK cannot supply for itself. Record it after `make`, and again whenever core's store format changes (`CompactCatalog.VERSION` or the way `CompactCatalog` and `BundledStore` write the file): build a release APK from the unpacked bundle as in "Building and checking locally" below, then

```sh
PYTHONPATH=tools python3 -m libretto_tools.build_data store --manifest release/build-data.json \
  --apk app/build/outputs/apk/release/app-release-unsigned.apk
```

which checks the store against its own manifest and the bundle's date and writes both values into the manifest. Today's value, `2513aeb5…`, is the store alpha 5 was published with (its `build-info.json`, built at 97eb3a3 from bundle `4ad59985…`) and the one the local check above found.

## Building and checking locally

```sh
LIBRETTO_PACK=data/recordings/11117/pack/11117.edition-pack.json LIBRETTO_CATALOG=data/published/2026-11-30 \
  ./gradlew :app:lintRelease :app:assembleRelease      # app/build/outputs/apk/release/app-release-unsigned.apk
PYTHONPATH=tools python3 -m libretto_tools.release_metadata --apk app/build/outputs/apk/release/app-release-unsigned.apk \
  --build-tools "$ANDROID_HOME/build-tools/35.0.0" --build-data release/build-data.json
```

The release build type (`app/build.gradle.kts`) is not debuggable, not minified (no R8 rules have been written or tested; the APK is about 76 MB, of which the catalog store is 37 MB), has no signing configuration in Gradle, and does not get `src/debug/`, whose network security config allows plain HTTP to `localhost` for the device tests. It must be signed before it installs. To try it on an emulator, sign it with a throwaway key made in a scratch folder, never committed:

```sh
keytool -genkeypair -keystore throwaway.p12 -storetype PKCS12 -alias throwaway -keyalg RSA -keysize 2048 \
  -validity 30 -dname "CN=Libretto throwaway test key" -storepass throwaway-only
zipalign -P 16 -f 4 app-release-unsigned.apk aligned.apk
apksigner sign --ks throwaway.p12 --ks-key-alias throwaway --ks-pass pass:throwaway-only --out signed.apk aligned.apk
adb -s emulator-<port> uninstall io.github.andrepaim.libretto   # a debug build has another key: Android refuses the update
adb -s emulator-<port> install signed.apk
```

`--verify-signature` on such an APK fails, as it should: its certificate is not the pinned one.

## Rights

The repository and its releases are private, and must stay so until the owner decides the rights rule (proposal, section 4). A release carries the catalog of every recording, with LibriVox's summaries, and the full prepared text of one book, so a public release would publish both at a public address, which section 4 says must not happen before the rule is decided and applied. Making the repository public, or moving releases anywhere public, waits for that decision; the build-data bundle's release counts too.
