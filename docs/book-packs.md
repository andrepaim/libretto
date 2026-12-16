# Downloadable read-along editions

Alpha 7 keeps the bundled edition and catalog. It checks the public release
[`read-along-v1`](https://github.com/andrepaim/libretto/releases/tag/read-along-v1)
when the app comes to the foreground. The app uses no GitHub credentials.
After success it waits six hours within that process, after failure at least one minute.
The network request contains no shelf or position. The next request for a pack
identifies the recording the listener chose.

In alpha 9, **Settings → Library** controls automatic checks and shows the
last successful refresh from the cached index. **Refresh** on Home and
**Refresh available books** in Settings bypass the timer. **Available for
read-along** stays visible even when empty. A recording’s New badge compares
its asset hash with the last one viewed on this device. **Download complete
book** installs and verifies the matching text first, then hands the recording
to the existing audio queue. If audio is already downloaded, only the text
action is needed.

## Prepare and check

For John Greenman's *The Mysterious Stranger* use LibriVox **6581** and
Gutenberg **3186**. Only the first story of the collection is recorded, in 11 files.
From the repository root with the preparation environment in [formats.md](formats.md#commands),
the two models, recognizer and a catalog copy installed, run

```sh
export PYTHONPATH=tools
python -m libretto_tools.prepare 6581 --config tiny-phone --method C
python -m libretto_tools.web
```

Open [checklist 2](http://localhost:8765/check/?id=6581&timing=tiny-phone-C&checklist=2).
Listen to each excerpt and record the answers. After an accepted check, build the
edition with its text and validate it. Reviewed publication remains the default.

```sh
python -m libretto_tools.pack build 6581 --timing tiny-phone-C --review
pack=data/recordings/6581/pack/6581.edition-pack.json
python -m libretto_tools.pack validate "$pack"
```

## Listening previews (alpha 8 and later)

For a listening test before a human check, build a separate inspection copy.
Do this only when the timing has no review record. Never omit a failed or incomplete
review to publish a preview.

```sh
pack=data/recordings/6581/preview/6581.edition-pack.json
python -m libretto_tools.pack build 6581 --timing tiny-phone-C --force --out "$pack"
```

Add `--preview` to the `book_release` command below for that file. This option
requires a match for every part and no skips, review edits or matching problems.
The pack keeps `reviewed: false`. The index lists it under `previews`, which
alpha 7 ignores. Only that list allows this opt-in installation. The player
labels the edition as a preview. Staging a reviewed edition moves the listing
to `books`. A preview cannot replace a reviewed listing.

## Publish to GitHub Releases

Publish only editions cleared for public distribution. Keep audio, book text,
reviews and generated assets out of Git. Run one publication at a time.
The tag below is reserved for the book index. It does not trigger the APK workflow.
For the first edition only, create a prerelease with both assets together.

```sh
stage=$(mktemp -d data/release.XXXXXX)
asset=$(python -m libretto_tools.book_release "$pack" "$stage" --first) &&
gh release create read-along-v1 "$asset" "$stage/index.json" --target main \
  --prerelease --title 'Read-along editions' --notes 'Synchronized public-domain texts for Libretto alpha 7 and later. Audio downloads separately.'
```

For another recording, set `pack` to its reviewed file. Merge into the current index.
Stop on any error. Never start over with `--first` after a failed fetch.

```sh
set -e
stage=$(mktemp -d data/release.XXXXXX)
gh release download read-along-v1 -p index.json -D "$stage/previous"
asset=$(python -m libretto_tools.book_release "$pack" "$stage" --index "$stage/previous/index.json")
gh release upload read-along-v1 "$asset"
gh release download read-along-v1 -p "$(basename "$asset")" -D "$stage/verify"
cmp "$asset" "$stage/verify/$(basename "$asset")"
gh release upload read-along-v1 "$stage/index.json" --clobber
```

Keep older hashed assets for phones with cached indexes. If replacing the index
fails, retry the last upload from the same staging folder or restore the previous
index. The release must allow asset updates. Enabling immutable releases requires
a different index publication mechanism. Replacing a pack in the index only
affects new installs. Existing local copies remain in use.

## Files and trust

The HTTPS address is fixed to
`https://github.com/andrepaim/libretto/releases/download/read-along-v1/`.
The phone reads `index.json` (up to 512 KiB). Format 1 is a JSON object with
`format` equal to 1 and `books` an array. The optional `previews` array uses the same entry shape. An ID can occur only once across both lists. Each entry has a unique positive integer
`id` (LibriVox recording), positive integer `size` in bytes (up to 32 MiB), and
`sha256` (64 lowercase hex digits). The asset is
`<id>-<sha256>.edition-pack.json` for a reviewed book or `<id>-<sha256>.preview.edition-pack.json` for a preview, the unmodified [edition pack](formats.md).
GitHub repository maintainers are trusted to publish this index. The digest
guards against corruption and mixed versions. It is not a separate signature.

The app uses private storage under `files/editions/`. It verifies size, digest,
pack structure, review status, text, recording ID, ordered filenames and known
catalog checksums and sizes before an atomic rename. Audio addresses always come
from the existing catalog. At startup it checks local file hashes. The app keeps
its last readable index offline. Home and Search distinguish downloads from
read-along editions already on the phone, regardless of the bundled catalog's
original availability flags.
