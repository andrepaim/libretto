# Phase 0 file formats

These are the files the Phase 0 tools pass to each other. The plan they serve is in [proposal.md](proposal.md), sections 7 and 11. A tool may add fields; it must not change the meaning of the ones listed here without changing this document in the same commit.

## Conventions

- JSON, UTF-8, with a top-level `"format": 1`.
- **Text offsets** count UTF-16 code units into the edition's `text`, as Kotlin and JavaScript string indexes do. Python tools convert with `libretto_tools.text16`.
- **Times** are whole milliseconds from the start of one audio file.
- **Checksums** are lower-case hex.
- **Identifiers** of blocks, sentences and words are their index in their array. They are stable for one source file and one importer version, and for nothing else.
- An **audio file** is one file of a recording. It is not a chapter: a file can hold part of a chapter or several, and the text of a recording can be one story inside a larger book, as *The Crocodile* is inside Project Gutenberg 40745, a collection of nine stories.

## Where files live

Everything below sits under the data directory (`$LIBRETTO_DATA`, by default `data/` in the repository), which is never committed.

```
data/
  texts/<gutenberg_id>/source.txt          the file as fetched from a mirror
  texts/<gutenberg_id>/source.json         where it came from, and its SHA-256
  texts/<gutenberg_id>/edition.json        importer output (1)
  recordings/<librivox_id>/recording.json  what was fetched, and from where (2)
  recordings/<librivox_id>/audio/<name>    the audio files
  recordings/<librivox_id>/recognition/<stem>.<config>.json   (3)
  recordings/<librivox_id>/timing/<config>.json               (4)
  recordings/<librivox_id>/pack/<librivox_id>.edition-pack.json  (5)
  labels/<librivox_id>.json                (6)
  models/                                  speech models, checked against known checksums
  build/whisper.cpp/                       the recogniser and the audio decoder, built by tools/scripts/build_whisper.sh
```

`<stem>` is the audio file name without its extension. `<config>` is a short name for a set of settings, for example `base-phone` or `base-whole-tokens`.

## Word normalisation (rule N1)

Book text and recognised speech are compared word by word, so both sides use one rule. The Python implementation is `libretto_tools.norm`; the importer has its own in Kotlin. Both are tested against `testdata/normalization.tsv`.

1. A **word character** is a Unicode letter (general category `L*`) or a decimal digit (`Nd`).
2. A **word** is a maximal run of word characters. An apostrophe (`'`, `’`, `‘`, `ʼ`) belongs to the word only when it has a word character directly before it in the same word and a word character directly after it. Hyphens, dashes, underscores and everything else separate words.
3. The **normalised form** of a word is its NFKD decomposition with everything that is not a word character removed (this drops accents and apostrophes), in lower case.
4. A word whose normalised form is empty is not a word.

## 1. Edition: `edition.json`

Written by the importer from one source file.

| Field | Meaning |
|---|---|
| `importer` | Importer version, for example `"0.1.0"`. Any change that can move an offset or a sentence boundary changes it |
| `source` | `{ "url", "sha256", "kind" }`. `kind` is `"gutenberg-txt"` for now |
| `text` | The cleaned text as displayed: no Project Gutenberg header, footer or licence; paragraphs unwrapped to single lines; blocks separated by one blank line. Verse, `other` blocks and headings of several lines keep a line break between their lines |
| `text_sha256` | Checksum of `text` encoded as UTF-8 |
| `notices` | Text the importer removed but that must stay on record (source and licence lines), as an array of strings |
| `blocks` | In order: `{ "kind", "start", "end", "chapter" }`. `kind` is `"heading"`, `"paragraph"`, `"verse"` or `"other"`. `chapter` is an index into `chapters`, or `null` for front matter |
| `chapters` | In order: `{ "title", "start", "end", "level" }`. A chapter is whatever the source marks as a division: a story in a collection (`level` 1), a chapter inside it (`level` 2). A level-1 chapter's `end` covers its level-2 parts, and a block's `chapter` is the innermost one |
| `emphasis` | `{ "start", "end" }` for each stretch the source marked as emphasised (`_like this_`); the markers themselves are not in `text` |
| `sentences` | In order: `{ "start", "end", "block", "first_word", "last_word" }` |
| `words` | In order: `{ "start", "end", "norm", "sentence" }`, by rule N1 |

Rules:

- Blocks do not overlap and are in text order. Every sentence lies inside one block. Every word lies inside one sentence.
- Sentences of a block, in order, cover all of its words. A heading is one sentence. An `other` block has one sentence per line, and a block with no words has no sentences.
- Text that is never read aloud (a contents table, a footnote) still has words and sentences; its block kind `other` is how a reader of the file can tell.
- The source must be valid UTF-8; otherwise the import fails.
- The same source bytes and the same importer version always give the same file, on a desktop JVM and on Android.

## 2. Recording: `recording.json`

Written by the fetch tool. It records exactly what was downloaded, so that every later result can name its inputs.

| Field | Meaning |
|---|---|
| `librivox_id`, `title`, `language`, `url_text_source`, `ia_identifier` | From the LibriVox catalog service |
| `fetched_at` | ISO 8601 date and time |
| `files` | In listening order: `{ "index", "name", "url", "section_number", "section_title", "readers", "size", "sha1", "md5", "etag", "last_modified", "duration_ms", "ia_source", "ia_length", "librivox_playtime_s" }` |
| `sources` | The addresses the catalog and file information were read from |
| `librivox_num_sections` | The number of sections LibriVox states. It is not reliable (recording 16158 states 6 and has 4), so the files actually listed are what counts |

`url` is the address LibriVox gives, before any redirect. `size`, `sha1` and `md5` are computed from the downloaded bytes and must equal what the Internet Archive's metadata service states; a difference is an error. `etag` and `last_modified` are the response headers of the download. `duration_ms` is measured from the samples the tools' own decoder produces, which can differ by a few milliseconds from what a phone's decoder reports. `ia_source` is the Archive's `"original"` or `"derivative"`.

## 3. Recognition: `recognition/<stem>.<config>.json`

Written by the recognition tool for one audio file.

| Field | Meaning |
|---|---|
| `audio` | `{ "name", "sha1", "duration_ms" }` |
| `config` | The name of the configuration, as in the file name |
| `engine` | `{ "name", "revision", "model", "model_sha256", "language", "mode", "window_ms", "lead_in_ms", "params" }`. `mode` is `"phone"` (the audio is cut into windows as DistillPod's app does: 120-second windows, each decoded with 2 seconds of lead-in) or `"whole"` (the file in one run, with `window_ms` and `lead_in_ms` `null`). `name` is `"whisper.cpp"` or `"faster-whisper"`; for the latter `revision` names the faster-whisper and CTranslate2 versions, `model` the model's repository and `params.model_revision` its snapshot |
| `run` | How long the recognition took: `elapsed_ms` (wall clock), `cpu_ms` (processor time of the tool and the programs it ran), and for the GPU configurations `gpu_memory_mib` (peak device memory above what was in use before the model was loaded), `gpu_memory_baseline_mib` and `model_load_ms` |
| `segments` | In time order: `{ "start_ms", "end_ms", "text", "tokens" }` |

`tokens` is present only when token times were asked for: `{ "text", "start_ms", "end_ms", "p", "dtw_ms" }` in order, with the recogniser's special tokens left out. Token text keeps its leading space when it starts a word, as the recogniser gives it; pieces that only together form one character are merged into one token. `start_ms` and `end_ms` are the recogniser's own token times and can be `null`. `dtw_ms` is a second estimate of when the token was spoken, from the recogniser's attention alignment. `engine.params.token_times` says how both were produced. In phone mode a segment's tokens are clipped and trimmed with their segment.

## 4. Timing: `timing/<config>.json`

Written by the matching tool for one recording and one edition. Nothing in it has been checked by a person.

| Field | Meaning |
|---|---|
| `method` | `"A"`, `"B"` or `"C"` (proposal, section 7) |
| `config` | Every setting and tool version that can change the result: the recognition `<config>` used, its `engines`, and every threshold in `params` |
| `edition` | `{ "text_sha256", "importer", "gutenberg_id" }` |
| `recording` | `{ "librivox_id" }` |
| `files` | One entry per audio file, in order (below) |
| `unread` | Stretches of the edition no audio file was paired with, as `[first_sentence, last_sentence]` pairs |
| `accepted` | `true` or `false`: whether the tool's own threshold accepts the recording |
| `reasons` | Always present: an array of strings saying why the recording was not accepted, empty when it was. Audio files given out of order are reported here too |
| `warnings` | Things worth a look that do not stop acceptance |
| `order` | `{ "in_text_order", "text_order", "problems" }`: whether the audio files follow the order of the text |

Each entry of `files`:

| Field | Meaning |
|---|---|
| `name`, `sha1` | The audio file; `name` is the file name as in the recording (2) |
| `state` | `"matched"`, `"partly_matched"`, `"not_matched"` or `"no_book_text"` (a file that holds only a notice) |
| `span` | `{ "first_sentence", "last_sentence" }`, the lowest and highest sentence placed in the file, or `null`. A file read out of book order is described by `regions` |
| `regions` | One entry per stretch of text found in the file, with its score, match rate and whether it was accepted |
| `runner_up` | `{ "score", "second", "ratio", "second_sentence" }`: how the best place in the text compares with the second best for the same audio. A small `ratio` means a clear winner |
| `sentences` | In time order: `{ "id", "start_ms", "end_ms", "conf" }`. `conf` is between 0 and 1. A sentence the tool could not place is left out |
| `audio_without_text` | `{ "start_ms", "end_ms", "kind", "conf" }`. `kind` is `"notice"`, `"closing"` or `"other"` |
| `proposed_skips` | `{ "start_ms", "end_ms", "kind" }`. Only audio positively identified as a LibriVox notice. Audio that merely failed to match is never proposed |

Rules: within a file, sentence times do not overlap and are in order. A sentence appears in at most one file. A sentence's `end_ms` reaches the next sentence's start when the pause between them is short. A proposed skip stops short of book text by a margin.

Method C (forced alignment, `libretto_tools.forced`) adds:

- `config.aligner`: `{ "module", "model", "first_pass", "params" }`. `model` pins the acoustic model: `name`, `repo`, `revision` (a Hugging Face commit), `model_sha256` and `files_sha256`, `frame_ms`, the window used to compute it, `device`, and the `torch` and `transformers` versions. `first_pass` is the recognition-based method (`"A"` or `"B"`) whose pass located the files and chose the sentences read: B when the recognition has token times, unless `--first-pass` chose.
- On each sentence, `aligned`: `true` when its times come from the alignment, `false` when no stretch could be aligned and it keeps the first pass's times (its `conf` is then halved). `conf` of an aligned sentence is `exp` of the mean, over its model tokens, of how far each token's best log-probability falls below the best the model gave any token in that frame; wrong text scores near 0.
- On a sentence the reader read only in part, `read_words`: `[first, last]`, the edition words that were read (from its first word, or up to its last). Its `start_ms` is where the first of those is heard and its `conf` is theirs.
- On each file, `forced`: what the alignment did there, including `dropped_sentences`, sentences the first pass placed but the aligner showed were not read. They are left out of `sentences` and listed in `unread`. `partly_read_sentences` lists those kept with `read_words`, `read_apart_sentences` those the drop rule took out but that were then found read apart from their neighbours (a heading said before the LibriVox notice, aligned alone in the audio between them). `checked` has one entry per sentence of these kinds: `kind` (`"dropped"`, `"partly_read"` or `"read_apart"`, the last with `apart_conf` and the audio searched, `apart_ms`), `sentence`, its `conf` and `tokens` before, `gain` (how much the log-probability of the stretch's path rose) and `needed` (the gain the rule asked for); for a dropped sentence `gap_ms`, the audio left between its neighbours' words, and `heard`, what the model heard best there (letters, `null` when the sentence had no aligned neighbour on one side); for a partly read one `read_words`, `read_conf` and `read_gain` (the gain over leaving the whole sentence out).
- `run`: wall-clock seconds, for the record. It is not a setting.

The default file name is `timing/<recognition config>-<method>.json`. The matcher takes `--edition`, `--gutenberg-id`, `--out` and `--name`, so a control can be run against an altered edition without overwriting anything. With `--emissions-cache` method C keeps the acoustic model's output for each audio file under `cache/emissions/<audio sha1>.<model digest>.npy` in the data directory (a cache: deleting it only costs the time to compute it again).

## 5. Prepared edition: `pack/<librivox_id>.edition-pack.json`

One file per recording-and-edition pair, built by `pack build` from a timing file after it has been checked. This is what a phone will install. It is never changed after it is published; a correction is a new `version`.

| Field | Meaning |
|---|---|
| `format` | `1` |
| `version` | A whole number, starting at 1 |
| `tool` | `{ "name", "version" }` of the tool that built it |
| `recording` | `{ "librivox_id", "ia_identifier", "files": [{ "name", "size", "sha1", "duration_ms", "etag" }] }`, in listening order, copied from the recording (2). `etag` is the ETag the server sent with the bytes the timings were made from if it was a strong one, otherwise `null` |
| `text` | `{ "source_url", "source_sha256", "importer", "text_sha256", "gutenberg_id", "sentence_count", "included" }`. These name the whole edition: `text_sha256` is the checksum of the edition's whole `text`, and `sentence_count` the length of its `sentences`, so that sentence identifiers can be checked when the text is not included. When `included` is true the pack also carries the part of the text the recording covers, described below, as `start`, `end`, `included_sha256`, `text`, `blocks`, `chapters`, `sentences` and `notices`. Words are not included |
| `timing` | `{ "method", "config", "files", "unread" }`. `config` and `unread` are copied from the timing file (4). `files` has one entry per audio file of the timing, in order: `{ "name", "state", "sentences": [{ "id", "start_ms", "end_ms" }], "skips": [{ "start_ms", "end_ms", "kind" }] }`. `state` is copied from the timing file. `skips` holds only proposed skips a person has listened to and confirmed |
| `review` | `{ "reviewed", "checklist", "reviewed_at", "minutes", "problems" }`. `reviewed` is `true` only when the person who did the checklist said so (`pack build --reviewed`), and then `checklist` names the version of the checklist used, `reviewed_at` the time of the check and `minutes` the human checking time for this recording. `reviewed` is `false` for a pack built anyway for inspection (`--force`), from a timing the checks refused or with no one's word that it was checked; `problems` then says why, and is empty otherwise. In such a pack `checklist`, `reviewed_at` and `minutes` may be `null` |

**The included text.** A recording often covers only part of its edition (one story of a collection), so the pack carries only the smallest run of whole parts of the text that holds every sentence placed in `timing`. The parts are the top-level chapters, each with every chapter inside it (a chapter is top-level when no chapter of a lower `level` contains it), and each stretch of blocks that lies outside every chapter (front matter, for example). When the edition has no chapters, or nothing is placed, the whole text is included.

- `start` and `end` are the offsets in the edition's `text` (UTF-16 code units, as everywhere) where the included text begins and ends: the start of its first block, or 0 when that is the edition's first block; the end of its last block, or the end of the edition's text when that is the last block. `text` is exactly the edition's `text` from `start` to `end`, and `end - start` is its length.
- `included_sha256` is the checksum of the included `text` encoded as UTF-8.
- `blocks`, `chapters` and `sentences` are the edition's rows that lie inside the included text, in order, each with an explicit `id`: its index in the edition's array. Every other field keeps its value from the edition, so a sentence's `block`, a block's `chapter` and a sentence's `first_word` and `last_word` are still edition identifiers. Their `start` and `end` count from the start of the included text: an offset in the pack plus `text.start` is the offset in the edition. A chapter is included when it lies wholly inside the included text.
- `notices` is the edition's `notices`, whole.
- Sentence identifiers in `timing` are the edition's identifiers, and each one must be among the included `sentences`.

Checksums: `sha1` is 40 lower-case hex digits; `source_sha256`, `text_sha256` and `included_sha256` are 64.

A validator must refuse a pack when:

- the format is unknown, or a field listed above is missing or of the wrong kind;
- a checksum is missing or malformed, or an `etag` is a weak one;
- the timing names an audio file the recording does not list, or names one twice;
- a time lies outside its audio file (below 0 or above `duration_ms`), or a sentence or skip ends before it starts;
- sentence times overlap or are out of order within a file;
- a sentence identifier does not exist in the text;
- a sentence appears in two files, or twice in one;
- a skip overlaps a sentence of the same file (sharing an end point is not an overlap);
- an included text does not have the checksum `included_sha256`, or `end - start` is not its length;
- an included block, chapter or sentence has no whole-number `id`, the identifiers do not increase, or its offsets lie outside the included text;
- an included sentence's `block`, or a block's `chapter`, is not among the included rows, or an included sentence's `id` is not below `sentence_count`;
- a sentence of `timing` is not among the included sentences, when the text is included;
- the audio files are not in text order: a file's lowest placed sentence comes before the lowest placed sentence of a file listed earlier;
- `review.reviewed` is true and `checklist`, `reviewed_at` or `minutes` is missing;
- `review.reviewed` is not true, unless the caller asked to accept a pack built for inspection.

## 6. Labels: `labels/<librivox_id>.json`

Written by the labelling tool. This is the truth the methods are scored against, made by a person listening.

| Field | Meaning |
|---|---|
| `librivox_id`, `text_sha256` | What was labelled |
| `seed` | The seed that picked the sentences and the passage: a number or a string, typed in when labelling starts and never changed |
| `main_order` | The random ordered list of sentence identifiers the listener goes down for the main score; `null` until that stage begins. It leaves out the first and last sentence of each file |
| `passage` | `{ "file", "start_ms", "end_ms" }` of the continuous five-minute passage; `null` until that stage begins |
| `repeat_order` | The indexes of the items asked again a week later, fixed when the repeats begin |
| `tool`, `started_at`, `passage_done_at`, `repeats_started_at`, `repeats_early` | Kept by the labelling tool. `repeats_early` is true when the repeats were begun before a week had passed |
| `items` | Every answer, in the order given (below) |

Each item: `{ "kind", "file", "sentence", "status", "time_ms", "end_ms", "at", "repeat_of" }`. `file` is the audio file name as in the recording (2), here and in `passage`. `end_ms` is set only on `no_highlight` items and is `null` on all others.

- `kind`: `"file_first"` and `"file_last"` (the first and last sentence of the book in a file), `"file_middle"`, `"main"`, `"passage"`, or `"no_highlight"` (a stretch of the passage where nothing should be highlighted; it has `time_ms` and `end_ms` and no sentence).
- `status`: `"marked"`, `"not_read_aloud"`, `"cannot_tell"`, `"not_found"`, or `"no_book_text"` for a file that holds only a notice.
- `time_ms`: where the first word of the sentence is heard, for `"marked"` items. It is on the time line of the tools' own decoder (`decode16k`, the same as `duration_ms` and the recognition): the labelling tool plays the audio decoded by it, because a browser's position in an MP3 after a jump is only an estimate.
- `repeat_of`: the index of the earlier item this one repeats, for the repeats made a week later; otherwise `null`.
- `spent_ms`: the time from showing the question to the answer, used to budget the listening.

When a question has several first-time answers (`repeat_of` is `null`), the last one counts. A question is a kind and a file for the three file kinds, and a kind and a sentence for `main` and `passage`. A file that holds only a notice is written as a `file_first` and a `file_last` item, both with status `no_book_text` and no sentence or time. A file boundary can also be `cannot_tell`; such a file gives no sentences to the main list.

The seeded rules that pick the order, the passage, the middle sentence and the repeats are written out in the docstring of `libretto_tools/web_labels.py`, so they can be redone by hand.

The labelling tool must never show a method's answer. Its starting point for a sentence comes only from the text and the listener's own answers: the position of the sentence between the sentences of its file the listener has already marked (in the repeats, only the file boundaries).

## Commands

Each tool is one module, run from `tools/` with the project's virtual environment.

| Command | Reads | Writes |
|---|---|---|
| `python -m libretto_tools.fetch recording <librivox_id>` | LibriVox, Internet Archive | (2) and the audio |
| `python -m libretto_tools.fetch text <gutenberg_id>` | A Project Gutenberg mirror | `source.txt`, `source.json` |
| `python -m libretto_tools.fetch model <tiny\|base>` | The model's public address | the model, checked |
| `tools/scripts/build_whisper.sh` | `third_party/whisper.cpp` | the recogniser and decoder under `build/` |
| `./gradlew :importer:run --args="<source.txt> --source-url <url> --out <edition.json>"` | `source.txt` | (1) |
| `python -m libretto_tools.recognise <librivox_id> --config <name>` | audio | (3) |
| `python -m libretto_tools.match <librivox_id> --method A --recognition <config>` | (1), (3) | (4) |
| `python -m libretto_tools.forced fetch` | Hugging Face, the pinned revision | the acoustic model of method C, checked |
| `python -m libretto_tools.match <librivox_id> --method C --recognition <config> [--first-pass A\|B] [--emissions-cache]` | (1), (2), (3), audio, the model | (4) |
| `python -m libretto_tools.pack build <librivox_id> --timing <config> --reviewed --checklist <version> --minutes <minutes>` (or `--force` for a pack for inspection) and `pack validate <file>` | (1), (2), (4) | (5) |
| `python -m libretto_tools.web` | (1), (2), (5), audio | (6); serves the labelling tool and the preview |
| `python -m libretto_tools.score <librivox_id> --timing <config>` | (1), (4), (6) | a report |
| `python -m libretto_tools.score <librivox_id> --pack` | (1), (5), (6) | a report |
| `python -m libretto_tools.score <librivox_id> --timing <config> --recognition <config>` with no labels | (1), (3), (4) | a report with only the transcript difference, over the stretch of text the timing gives each audio file |
| `python -m libretto_tools.score decide <batch.json>` | the reports of a batch | the outcome of the rule |
| `python -m libretto_tools.prepare <librivox_id> --config <recognition config> --method A\|B\|C [--first-pass A\|B]` | as each step | fetch, text, importer, recognition and matching in order, each skipped when its output exists and is current; `--redo <step>` forces a step and those after it. Any recognition config, the GPU ones included. Method C also needs the model and is current only with the same aligner settings and first pass; a first pass other than the default goes to `timing/<config>-C-from-<A\|B>.json` |
| `python -m libretto_tools.controls <librivox_id> --recognition <config> --method A\|B\|C --other-text <gutenberg_id> [--within-file]` | (1), (2), (3), `source.txt`, for C audio and the model | the three controls of proposal section 11 and whether each gave its required result, all under `controls/<librivox_id>/<config>-<method>/` (never in the recording's own folders); a different text is fetched and imported into `texts/<id>/` as usual. `--within-file` removes a chapter from inside one audio file's stretch of text (written to `chapter-removed-within-file/`) |
| `python -m libretto_tools.evidence summary <librivox_id> --timing <file> ...` and `evidence checked <librivox_id> --timing <C file> [--witness <file> ...]` | (2), (3), (4), audio | evidence without labels: acceptance, sentences placed, sentence starts at speech onsets, the longest stretch of reading with nothing placed, agreement between timings; and every sentence method C took out or kept in part, with what each witness heard there |
| `tools/scripts/tuning.sh <librivox_id> [config ...]` | (3), audio, the model | the tuning timings of methods A, B and C under `timing/tuning/`, and the evidence on them |
| `python -m libretto_tools.transcripts <librivox_id> --timing <config> --recognition <config> ...` | (1), (3), (4) | a report on transcript quality and cost |
