"""Run the whole preparation chain for one recording, skipping what is already done.

    python -m libretto_tools.prepare <librivox_id> --config <recognition config> --method A|B|C \\
        [--first-pass A|B] [--gutenberg-id <id>] [--redo recording|text|edition|recognition|timing]

Steps, in order, each skipped when its output exists and is current:

1. recording    fetch the recording: current when recording.json exists and every audio file it
                lists is present with the listed size.
2. text         fetch the Project Gutenberg text: current when source.txt has the SHA-256 that
                source.json records.
3. edition      run the importer (Gradle, JDK 17 from JAVA_HOME): current when edition.json was made
                from this source.txt (its checksum) by the importer version in the source tree. File
                times are not used: a checkout gives every source file a new one, and the importer's
                version changes with any change that can move an offset (docs/formats.md section 1).
4. recognition  recognise each audio file: a file is current when its recognition file exists, was
                made from the audio bytes recording.json lists, by the configuration's engine: the
                pinned whisper.cpp revision, or for the GPU configurations the faster-whisper and
                CTranslate2 versions installed. Only the files that are not current are recognised.
5. timing       run the matcher: current when timing/<config>-<method>.json was made from this
                edition, by this matcher version with today's thresholds, and is newer than the
                edition and every recognition file it reads. For method C also with the pinned
                acoustic model, today's aligner thresholds and the same first pass. Method C starts
                from method B when the configuration has token times and from A otherwise;
                ``--first-pass`` chooses, and a first pass other than that default is written to
                timing/<config>-C-from-<first pass>.json. Its acoustic model's output is kept in
                cache/emissions/, so a second run on the same audio does not compute it again.

``--redo <step>`` runs that step and every later one whatever their state. The Gutenberg text is the
one the recording's catalog entry links, unless ``--gutenberg-id`` names another.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shlex
import subprocess
import sys
import time
from pathlib import Path
from typing import Callable

from . import audio, fetch, forced, match, paths, recognise

STEPS = ["recording", "text", "edition", "recognition", "timing"]
IMPORTER_DIR = paths.REPO_ROOT / "importer"


class PrepareError(Exception):
    pass


def importer_version() -> str:
    """The importer version in the source tree (``Importer.VERSION``)."""
    source = (IMPORTER_DIR / "src/main/kotlin/libretto/importer/Importer.kt").read_text(encoding="utf-8")
    found = re.search(r'const val VERSION = "([^"]+)"', source)
    if not found:
        raise PrepareError("cannot find Importer.VERSION in the importer source")
    return found.group(1)


def run_importer(source: Path, url: str, out: Path, log: Callable[[str], None] = lambda s: None) -> None:
    """Import ``source`` into ``out`` with the project's importer, through Gradle.

    The edition is written next to ``out`` first and moved into place only when the importer
    succeeds, so a failed run leaves no half-written edition behind."""
    out = Path(out)
    out.parent.mkdir(parents=True, exist_ok=True)
    partial = out.with_name(out.stem + ".part.json")
    arguments = " ".join(shlex.quote(str(a)) for a in (Path(source).resolve(), "--source-url", url,
                                                       "--out", partial.resolve()))
    command = [str(paths.REPO_ROOT / "gradlew"), "-q", "--console=plain", ":importer:run", f"--args={arguments}"]
    result = subprocess.run(command, cwd=paths.REPO_ROOT, capture_output=True, text=True)
    if result.returncode != 0 or not partial.exists():
        partial.unlink(missing_ok=True)
        hint = "" if os.environ.get("JAVA_HOME") else " (JAVA_HOME is not set; the importer needs JDK 17)"
        raise PrepareError(f"the importer failed on {source}{hint}: " + " | ".join(importer_message(result)))
    os.replace(partial, out)
    for line in result.stdout.strip().splitlines():
        log(f"  {line}")


def importer_message(result) -> list[str]:
    """The importer's own lines from a failed Gradle run: what it printed before Gradle's
    "FAILURE:" report, or Gradle's last lines when it printed nothing."""
    lines = [l for l in (result.stderr or "").splitlines() + (result.stdout or "").splitlines() if l.strip()]
    stop = next((i for i, l in enumerate(lines) if l.startswith("FAILURE:")), len(lines))
    own = lines[:stop][-10:]
    return own or lines[-5:]


def _read(path: Path):
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None


def _sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


# --- what is current ----------------------------------------------------------------------------


def recording_state(librivox_id, partial_ok: bool = False) -> str | None:
    """None when the recording is current, otherwise why not. A recording fetched in part
    (``fetch recording --first-file``) is not current unless ``partial_ok``."""
    folder = paths.recording_dir(librivox_id)
    record = _read(folder / "recording.json")
    if record is None:
        return "no recording.json"
    if record.get("partial") and not partial_ok:
        return (f"recording.json was fetched in part (fetch recording --first-file): "
                f"{len(record.get('not_fetched') or [])} audio files not fetched")
    for f in record.get("files") or []:
        path = folder / "audio" / f["name"]
        if not path.exists():
            return f"audio file {f['name']} is missing"
        if f.get("size") is not None and path.stat().st_size != f["size"]:
            return f"audio file {f['name']} is {path.stat().st_size} bytes, recording.json says {f['size']}"
    if not record.get("files"):
        return "recording.json lists no audio files"
    return None


def text_state(gutenberg_id) -> str | None:
    folder = paths.text_dir(gutenberg_id)
    meta = _read(folder / "source.json")
    if meta is None or not (folder / "source.txt").exists():
        return "no source.txt"
    if _sha256(folder / "source.txt") != meta.get("sha256"):
        return "source.txt does not have the checksum source.json records"
    return None


def edition_state(gutenberg_id) -> str | None:
    folder = paths.text_dir(gutenberg_id)
    edition = _read(folder / "edition.json")
    meta = _read(folder / "source.json") or {}
    if edition is None:
        return "no edition.json"
    if (edition.get("source") or {}).get("sha256") != meta.get("sha256"):
        return "edition.json was made from another source.txt"
    if edition.get("importer") != importer_version():
        return f"edition.json was made by importer {edition.get('importer')}, the source tree is {importer_version()}"
    return None


def _recognition_path(librivox_id, name: str, config: str) -> Path:
    return paths.recording_dir(librivox_id) / "recognition" / f"{Path(name).stem}.{config}.json"


def faster_revision() -> str | None:
    """The faster-whisper and CTranslate2 versions installed, written as recognise writes them in
    a recognition file's engine.revision; None when faster-whisper is not installed."""
    import importlib.metadata as metadata

    try:
        return f"faster-whisper {metadata.version('faster-whisper')}, ctranslate2 {metadata.version('ctranslate2')}"
    except metadata.PackageNotFoundError:
        return None


def engine_revision(config: str) -> str | None:
    """The engine revision a current recognition of ``config`` names (None: cannot be told)."""
    if recognise.CONFIGS[config].engine == recognise.FASTER:
        return faster_revision()
    return recognise.PINNED_REVISION


def stale_recognitions(librivox_id, config: str) -> dict[str, str]:
    """Audio file name -> why its recognition is not current, for every file that is not."""
    record = _read(paths.recording_dir(librivox_id) / "recording.json") or {}
    revision = engine_revision(config)
    stale = {}
    for f in record.get("files") or []:
        doc = _read(_recognition_path(librivox_id, f["name"], config))
        if doc is None:
            stale[f["name"]] = "missing"
        elif (doc.get("audio") or {}).get("sha1") != f.get("sha1"):
            stale[f["name"]] = "made from other audio bytes"
        elif doc.get("config") != config:
            stale[f["name"]] = f"made with config {doc.get('config')}"
        elif revision is not None and (doc.get("engine") or {}).get("revision") != revision:
            stale[f["name"]] = "made by another recogniser revision"
    return stale


def default_first_pass(config: str) -> str:
    return "B" if recognise.CONFIGS[config].tokens else "A"


def timing_path(librivox_id, config: str, method: str, first: str | None = None) -> Path:
    name = f"{config}-{method}"
    if method == "C" and first is not None and first != default_first_pass(config):
        name += f"-from-{first}"
    return paths.recording_dir(librivox_id) / "timing" / f"{name}.json"


def timing_state(librivox_id, gutenberg_id, config: str, method: str, first: str | None = None) -> str | None:
    path = timing_path(librivox_id, config, method, first)
    timing = _read(path)
    if timing is None:
        return "no timing file"
    edition_path = paths.text_dir(gutenberg_id) / "edition.json"
    edition = _read(edition_path) or {}
    made = timing.get("edition") or {}
    if made.get("text_sha256") != edition.get("text_sha256") or made.get("importer") != edition.get("importer"):
        return "the timing was made from another edition"
    settings = timing.get("config") or {}
    if settings.get("version") != match.VERSION:
        return f"the timing was made by matcher {settings.get('version')}, this is {match.VERSION}"
    if settings.get("params") != match.Params().as_dict():
        return "the timing was made with other matcher thresholds"
    if timing.get("method") != method or settings.get("recognition") != config:
        return "the timing was made with another method or recognition"
    if method == "C":
        aligner = settings.get("aligner") or {}
        if (aligner.get("model") or {}).get("revision") != forced.MODEL["revision"]:
            return "the timing was made with another acoustic model"
        if aligner.get("params") != forced.params_dict(forced.ForcedParams()):
            return "the timing was made with other aligner thresholds"
        if aligner.get("first_pass") != [first or default_first_pass(config)]:
            return "the timing was made from another first pass"
    inputs = [edition_path] + [
        _recognition_path(librivox_id, f["name"], config)
        for f in (_read(paths.recording_dir(librivox_id) / "recording.json") or {}).get("files") or []
    ]
    newest = max((p.stat().st_mtime for p in inputs if p.exists()), default=0.0)
    if path.stat().st_mtime < newest:
        return "an input changed after the timing was made"
    return None


# --- the chain ----------------------------------------------------------------------------------


def gutenberg_id_of(librivox_id) -> int:
    record = _read(paths.recording_dir(librivox_id) / "recording.json") or {}
    found = match._gutenberg_id(record.get("url_text_source"))
    if found is None:
        raise PrepareError("the recording's catalog entry links no Project Gutenberg text; give --gutenberg-id")
    return found


def prepare(librivox_id, config: str, method: str, *, gutenberg_id: int | None = None,
            redo: str | None = None, say: Callable[[str], None] = print, first: str | None = None) -> Path:
    """Run every step that is not current, in order. Returns the timing file. ``first`` is method
    C's first pass (default: B when the configuration has token times, otherwise A)."""
    if config not in recognise.CONFIGS:
        raise PrepareError(f"unknown recognition config {config}; known: {sorted(recognise.CONFIGS)}")
    if first is not None and method != "C":
        raise PrepareError("--first-pass is for method C")
    if (method == "B" or first == "B") and not recognise.CONFIGS[config].tokens:
        raise PrepareError(f"method B needs token times; {config} has none (use a -tokens config)")
    redoing = set(STEPS[STEPS.index(redo):]) if redo else set()
    log = lambda s: print(s, file=sys.stderr, flush=True)

    def step(name: str, why_not_current: str | None, action: Callable[[], str | None], current_note: str):
        if why_not_current is None and name not in redoing:
            say(f"{name}: skipped ({current_note})")
            return
        reason = "asked to redo" if name in redoing else why_not_current
        started = time.monotonic()
        detail = action()
        say(f"{name}: ran ({reason}) in {time.monotonic() - started:.1f} s" + (f": {detail}" if detail else ""))

    step("recording", recording_state(librivox_id),
         lambda: str(fetch.fetch_recording(int(librivox_id), log=log)), "recording.json and its audio files present")

    gid = gutenberg_id if gutenberg_id is not None else gutenberg_id_of(librivox_id)
    step("text", text_state(gid), lambda: str(fetch.fetch_text(gid, log=log)), f"texts/{gid}/source.txt present")

    def do_edition():
        folder = paths.text_dir(gid)
        meta = _read(folder / "source.json") or {}
        run_importer(folder / "source.txt", meta.get("url") or f"gutenberg:{gid}", folder / "edition.json", log=log)
        return str(folder / "edition.json")

    step("edition", edition_state(gid), do_edition, f"edition.json current, importer {importer_version()}")

    stale = stale_recognitions(librivox_id, config)
    if "recognition" in redoing:
        record = _read(paths.recording_dir(librivox_id) / "recording.json") or {}
        stale = {f["name"]: "asked to redo" for f in record.get("files") or []}

    def do_recognition():
        written = recognise.recognise_recording(int(librivox_id), config, only=sorted(stale), log=log)
        return f"{len(written)} file(s): " + ", ".join(f"{n} ({why})" for n, why in sorted(stale.items()))

    step("recognition", f"{len(stale)} file(s) not current" if stale else None, do_recognition,
         f"every audio file has a current {config} recognition")

    out = timing_path(librivox_id, config, method, first)
    first_note = f" (first pass {first or default_first_pass(config)})" if method == "C" else ""

    def do_timing():
        if method == "C":
            path = match.run(str(librivox_id), method, config, None, gid, out, None, first=first,
                             emissions_cache=forced.default_cache_dir())
        else:
            path = match.run(str(librivox_id), method, config, None, gid, None, None)
        timing = _read(path) or {}
        states = ", ".join(f"{f.get('name')}: {f.get('state')}" for f in timing.get("files") or [])
        return f"{path}{first_note}; accepted: {timing.get('accepted')}" + (f"; {states}" if states else "")

    step("timing", timing_state(librivox_id, gid, config, method, first), do_timing,
         f"{out.name} current{first_note}")
    return out


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.prepare", description=__doc__.split("\n")[0])
    parser.add_argument("librivox_id")
    parser.add_argument("--config", required=True, help="recognition config, as for libretto_tools.recognise")
    parser.add_argument("--method", required=True, choices=["A", "B", "C"])
    parser.add_argument("--first-pass", choices=["A", "B"],
                        help="method C: the pass it starts from (default B when the config has token times)")
    parser.add_argument("--gutenberg-id", type=int, help="the text to use (default: the one the catalog links)")
    parser.add_argument("--redo", choices=STEPS, help="run this step and every later one whatever their state")
    parser.add_argument("--highlights", action="store_true", help="draft public quotation matches for review")
    parser.add_argument("--highlight-ai", action="store_true", help="also send timed prose to the configured model")
    args = parser.parse_args(argv)
    try:
        out = prepare(args.librivox_id, args.config, args.method, gutenberg_id=args.gutenberg_id, redo=args.redo,
                      first=args.first_pass)
    except (PrepareError, fetch.FetchError, recognise.RecognitionError, match.MatchError, audio.AudioError) as error:
        print(f"prepare: {error}", file=sys.stderr)
        return 1
    print(f"timing: {out}")
    if args.highlights or args.highlight_ai:
        from . import web_highlights
        from .web_labels import LabelError

        try:
            session = web_highlights.Session(paths.data_dir(), args.librivox_id, "timing", out.stem)
            warnings = session.generate({"wikiquote": session.title, "wikipedia": session.title,
                                         "ai": args.highlight_ai})
            for warning in warnings:
                print(warning, file=sys.stderr)
            print(f"Review optional highlights at /highlights/?id={args.librivox_id}&timing={out.stem}")
        except (LabelError, OSError, ValueError, KeyError, TypeError, IndexError) as error:
            print(f"Skipping optional highlights: {error}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
