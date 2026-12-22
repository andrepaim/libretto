# Downloadable read-along editions

The Android app ships with one reviewed edition. Other synchronized texts come from the public [read-along release](https://github.com/andrepaim/libretto/releases/tag/read-along-v1). Its index is independent of the [full catalog bundled with the app](releases.md#the-build-data).

## On the phone

- **Read-along ready** lists installed text. **Available for read-along** lists editions the phone can download, including listening previews. A **New** badge compares the offered hash with the last one viewed on this device.
- Select the right narrator. **Download complete book** verifies the text and queues missing audio. **Download read-along** installs the text alone. A part can stream as audio only while the matching local file is missing.
- To update installed text, refresh the list, open the book under **Read-along ready** and choose **Update read-along** for your recording. Libretto keeps your audio and position. It also checks for updates to the bundled edition.
- A **Read-along preview** uses automatic timing without a listening review. The highlight can drift. Previews skip no audio. See [the Mark Twain example](../README.md#follow-the-passage-in-the-screenshots).
- **Settings → Library** controls automatic refresh and Wi-Fi downloads. With automatic refresh on, the app checks on foreground entry. Within a process it waits six hours after success or at least one minute after failure. **Refresh** on Home and **Refresh available books** in Settings bypass that timer.

Index checks need no GitHub account and send no shelf or position. A request for a pack identifies the selected recording. The last readable index remains available offline.

## Prepare and check

Start with the [desktop tools](formats.md#commands), including the native recognizer, decoder, and Tiny model. Use the activated virtual environment from the repository root. These examples assume the default `data/` directory. Method C needs the alignment dependencies and a separate acoustic model.

```sh
python -m pip install -e 'tools[align]'
python -m libretto_tools.forced fetch
python -m libretto_tools.forced check
```

The pack builder reads the original catalog copy under `data/catalog/<date>/` for titles and authors. The compact catalog supplied to the APK build cannot substitute for it. Reuse a complete copy when possible. If you need to create one, use the same date for both sources and allow time for the rate-limited requests.

```sh
day=$(date -u +%F)
python -m libretto_tools.catalog librivox --date "$day"
python -m libretto_tools.catalog downloads --date "$day"
python -m libretto_tools.catalog summary --date "$day"
```

John Greenman’s recording of *The Mysterious Stranger* (LibriVox 6581) covers the first story of Gutenberg 3186 in eleven files. To prepare the timings and start the local review server, run the following.

```sh
python -m libretto_tools.prepare 6581 --gutenberg-id 3186 --config tiny-phone --method C
python -m libretto_tools.web --edition 6581=3186
```

Open `http://127.0.0.1:8765/check/` while the server is running. Select recording 6581 and timing `tiny-phone-C`. [Checklist 1](checklist.md) is the default. Select [checklist 2](checklist-2.md) before starting if you want that procedure. Listen to each excerpt and record the answers. Once the verdict is accepted, stop the server or use another activated shell.

```sh
python -m libretto_tools.pack build 6581 --timing tiny-phone-C --review
pack=data/recordings/6581/pack/6581.edition-pack.json
python -m libretto_tools.pack validate "$pack"
```

## Optional literary highlights

Once timing exists, run `python -m libretto_tools.web`. In **Check** or **Preview**, choose **Highlights** beside the recording. You can also open [the local highlights page](http://127.0.0.1:8765/highlights/) and select a timing file or an existing pack that includes text. An existing pack can be placed under `data/recordings/<id>/pack/<id>.edition-pack.json` without the audio or recognition files.

1. Enter an English Wikiquote or Wikipedia page title for each checked source. For *Ward No. 6*, try **Anton Chekhov** on Wikiquote. You can also paste one quotation per line. Uncheck both sites for offline matching.
2. Optionally enable **Include AI selections**. The page identifies the model and shows how many requests the book needs. Choose **Generate highlights**. This replaces the draft on success. A failed search leaves your selections intact.
3. Use **Read in context** where available. Check the passages to keep, then choose **Save selection**. Saved selections apply to that recording and edition across compatible timing files. Generating a draft alone never approves a passage.
4. For a new book, build the pack as usual. Pass `--no-highlights` to `pack build` to omit the selections. For an existing pack, choose **Download saved pack** to get a separate copy. Verify and stage the new file with its new checksum as usual. The listening review, preview status and alignment stay unchanged.

[See the Twain example](demos/README.md#preparing-the-sample-edition) for three quotations you can match offline and the resulting passages on Android.

The matcher looks for a unique run of at least four words in timed text, ignoring case and punctuation. It expands a match to full sentences, collapses duplicates and prioritizes quotation matches. A different translation may yield no match. Public pages are cached locally for seven days. A page citation means the wording was found there. It makes no claim about how many people marked a passage.

AI is off by default. Before starting the server, set `LIBRETTO_OLLAMA_MODEL` to an installed model served by Ollama at `127.0.0.1:11434` for local selection. This takes precedence over `OPENAI_API_KEY`, which enables the hosted OpenAI API (default `gpt-4.1-mini`, override with `LIBRETTO_HIGHLIGHT_MODEL`). Enabling hosted selection sends batches of timed book text and sentence IDs to that provider and can incur API charges. The model proposes sentence ranges and significance scores. The desktop tool validates every range and uses the edition’s wording. The pack contains no keys or model prompts.

For batch preparation, append `--highlights` to the `prepare` command above to try both public sites using the recording title. Use `--highlight-ai` to also run the configured model. Both options leave a draft for review. A failed optional step does not invalidate timing.

For a quick offline trial, run `python -m libretto_tools.web --demo`, choose the invented Hollow Bay recording, uncheck Wikiquote and paste `The Tower stood above Hollow Bay`. The demo uses temporary storage. Download a copy before stopping the server if you want to keep it.

On Android, open **Read Along → More → Notable passages** in an edition with saved selections. The list follows your place to avoid showing future passages. Tap a passage to browse it without moving playback.

## Listening previews

Only prepare a preview when no review has started for the timing file. Never omit a failed or incomplete record. The following alternative creates an inspection file without overwriting the reviewed-pack directory.

```sh
pack=data/recordings/6581/preview/6581.edition-pack.json
python -m libretto_tools.pack build 6581 --timing tiny-phone-C --force --out "$pack"
python -m libretto_tools.pack validate "$pack" --allow-unreviewed
```

Inspection validation alone does not authorize publication. The staging command’s `--preview` flag requires every file to be matched with timed sentences, no skips or review edits, and no problem except the absence of a review. Staging a reviewed pack moves the listing from `previews` to `books`. The reverse is refused.

## Publish to GitHub Releases

Check distribution rights before publishing. Keep books, audio, review records, and generated packs out of Git. The existing `read-along-v1` release uses a replaceable index and immutable hash-named assets. Updating it does not trigger the APK workflow. Coordinate with other publishers so only one update runs at a time.

### Stage and inspect locally

With the validated `pack` path from above, download the current index using GitHub CLI. Stop on any error. For a listening preview, add `--preview` immediately after `libretto_tools.book_release` in the command below. Omit it for a reviewed edition.

```sh
set -e
stage=$(mktemp -d data/release.XXXXXX)
gh release download read-along-v1 -p index.json -D "$stage/previous"
asset=$(python -m libretto_tools.book_release "$pack" "$stage" --index "$stage/previous/index.json")
python -m json.tool "$stage/index.json"
```

Confirm the recording ID, list, size, and SHA-256. If the release exists but the index cannot be downloaded, stop. The `--first` option creates a new index only for initial setup in a repository with no read-along release.

### Publish the staged files

Use the same shell. Upload the asset first, check the downloaded bytes, and confirm that the remote index still matches the one used for staging. If it changed, rebuild from the new index before publishing. A retry can reuse an existing hash-named asset after the same byte comparison.

```sh
gh release upload read-along-v1 "$asset"
gh release download read-along-v1 -p "$(basename "$asset")" -D "$stage/verify"
cmp "$asset" "$stage/verify/$(basename "$asset")"
gh release download read-along-v1 -p index.json -D "$stage/latest"
cmp "$stage/previous/index.json" "$stage/latest/index.json"
gh release upload read-along-v1 "$stage/index.json" --clobber
gh release download read-along-v1 -p index.json -D "$stage/published"
cmp "$stage/index.json" "$stage/published/index.json"
```

Keep old assets for devices with cached indexes. If index replacement fails, check the remote state before retrying. Recover a missing index from the verified staging copy or the previous copy. Refreshing the list does not silently replace an installed edition. Repository-wide release immutability would require a new index distribution method.

## Files and trust

The HTTPS address is fixed to
`https://github.com/andrepaim/libretto/releases/download/read-along-v1/`.
The phone reads `index.json` (up to 512 KiB). Format 1 is a JSON object with
`format` equal to 1 and `books` an array. The optional `previews` array uses the same entry shape. An ID can occur only once across both lists. Each entry has a unique positive integer
`id` (LibriVox recording, at most 2,147,483,647), positive integer `size` in bytes (up to 32 MiB), and
`sha256` (64 lowercase hex digits). The asset is
`<id>-<sha256>.edition-pack.json` for a reviewed book or `<id>-<sha256>.preview.edition-pack.json` for a preview, the unmodified [edition pack](formats.md#5-prepared-edition-packlibrivox_idedition-packjson).
GitHub repository maintainers are trusted to publish this index. The digest
guards against corruption and mixed versions. It is not a separate signature.

The app uses private storage under `files/editions/`. It verifies size, digest,
pack structure, review status, text, recording ID, ordered filenames and known
catalog checksums and sizes before an atomic rename. Audio addresses always come
from the existing catalog. At startup it checks local file hashes. The app keeps
its last readable index offline. Home and Search distinguish downloads from
read-along editions already on the phone, regardless of the bundled catalog's
original availability flags.

The app compares the offered SHA-256 with the installed file or, for the bundled book, the asset in the APK. A different hash enables a manual update. A preview cannot replace a reviewed edition. Libretto opens the verified download first and falls back to the bundled edition if the download is missing or damaged.
