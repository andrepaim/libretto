"""A small local server for the labelling tool and the preview.

    python -m libretto_tools.web [--port 8765] [--data DIR] [--edition LIBRIVOX_ID=GUTENBERG_ID]
    python -m libretto_tools.web --demo

It listens on 127.0.0.1 only. Pages:

- /label/    the labelling tool (formats.md section 6). It reads the edition, recording.json
             and the audio, and nothing a matching method wrote.
- /preview/  plays a prepared edition, or a timing file with its edition, with the text.
- /check/    the checklist (docs/checklist.md) for one recording and one timing file; it writes
             the review record (formats.md section 7). Like the labelling tool, it never reads
             a labels file.

What it serves, and nothing else: the files in web_static/, the audio files of a recording
(with byte ranges, so the browser can seek), the same files decoded to WAV for playing (see
web_audio: a browser's position in an MP3 is not exact after a jump), short excerpts for the
waveform, and the JSON the pages ask for. Every file path is resolved and must lie inside the
static directory or a recording's audio directory.
"""
from __future__ import annotations

import argparse
import io
import json
import mimetypes
import os
import shutil
import sys
import tempfile
import threading
import traceback
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, unquote, urlsplit

from . import paths, web_audio, web_check, web_highlights, web_labels, web_preview
from .web_labels import LabelError, valid_id

STATIC_DIR = Path(__file__).resolve().parent / "web_static"
ALLOWED_HOSTS = {"127.0.0.1", "localhost", "[::1]", "::1"}
CONTENT_TYPES = {
    ".mp3": "audio/mpeg", ".wav": "audio/wav", ".ogg": "audio/ogg", ".opus": "audio/ogg",
    ".m4a": "audio/mp4", ".m4b": "audio/mp4", ".flac": "audio/flac",
    ".html": "text/html; charset=utf-8", ".js": "text/javascript; charset=utf-8",
    ".css": "text/css; charset=utf-8", ".svg": "image/svg+xml", ".json": "application/json",
}
PAGES = {"label": "label.html", "preview": "preview.html", "check": "check.html", "highlights": "highlights.html"}
CHUNK = 64 * 1024


class NotFound(Exception):
    pass


class App:
    def __init__(self, data_dir: Path, static_dir: Path = STATIC_DIR, editions=None):
        self.data_dir = Path(data_dir).resolve()
        self.static_dir = Path(static_dir).resolve()
        self.editions = dict(editions or {})
        self.decoded = web_audio.DecodedAudio()
        self._books: dict = {}
        self._checks: dict = {}
        self._lock = threading.Lock()
        self._decode_failed: set[str] = set()

    # files ---------------------------------------------------------------------------------

    @staticmethod
    def inside(base: Path, parts: list[str]) -> Path:
        """``base/parts...`` if it is an existing file inside ``base`` after resolving links."""
        base = base.resolve()
        candidate = base.joinpath(*parts).resolve()
        if not candidate.is_relative_to(base) or candidate == base or not candidate.is_file():
            raise NotFound
        return candidate

    def audio_path(self, librivox_id: str, name: str) -> Path:
        if not valid_id(librivox_id):
            raise NotFound
        base = self.data_dir / "recordings" / librivox_id / "audio"
        path = self.inside(base, [name])
        if not path.is_relative_to(self.data_dir):
            raise NotFound
        return path

    def decoded_wav(self, path: Path) -> bytes | None:
        """The file decoded to WAV for playing, or None when it is to be played as it is (a WAV
        already, or the decoder is missing or fails, which is then reported once)."""
        if not self.decoded.needed(path) or str(path) in self._decode_failed:
            return None
        try:
            return self.decoded.wav(path)
        except web_audio.AudioError as error:
            if str(path) not in self._decode_failed:
                self._decode_failed.add(str(path))
                sys.stderr.write(f"Playing {path.name} undecoded, so times after a jump can be "
                                 f"off by up to a tenth of a second: {error}\n")
            return None

    def exact(self, path_name: str, librivox_id: str) -> bool:
        """Whether the browser will be at the right time after a jump in this file."""
        if not web_audio.DecodedAudio.needed(Path(path_name)):
            return True
        return web_audio.DecodedAudio.available() and str(
            self.data_dir / "recordings" / librivox_id / "audio" / path_name) not in self._decode_failed

    def play_url(self, librivox_id: str, name: str) -> str:
        return f"/play/{quote(str(librivox_id), safe='')}/{quote(name, safe='')}"

    def check_store(self, librivox_id: str, config: str, checklist: str | None = None) -> web_check.CheckStore:
        if not valid_id(librivox_id) or not valid_id(config):
            raise NotFound
        timing = self.data_dir / "recordings" / librivox_id / "timing" / f"{config}.json"
        recording = self.data_dir / "recordings" / librivox_id / "recording.json"
        if not timing.is_file() or not recording.is_file():
            raise NotFound
        # Reading the edition is slow; keep the store while its inputs are unchanged. A checklist
        # version asked for by name (or none) has a store of its own.
        key = (timing.stat().st_mtime_ns, timing.stat().st_size, recording.stat().st_mtime_ns)
        with self._lock:
            cached = self._checks.get((librivox_id, config, checklist))
        if cached and cached[0] == key:
            store = cached[1]
            edition = self.data_dir / "texts" / str((store.timing.get("edition") or {}).get("gutenberg_id")) / "edition.json"
            if edition.is_file() and edition.stat().st_mtime_ns == cached[2]:
                return store
        store = web_check.CheckStore(self.data_dir, librivox_id, config, checklist=checklist)
        edition = self.data_dir / "texts" / str((store.timing.get("edition") or {}).get("gutenberg_id")) / "edition.json"
        with self._lock:
            self._checks[(librivox_id, config, checklist)] = (key, store, edition.stat().st_mtime_ns)
        return store

    def check_state(self, store) -> dict:
        state = store.state()
        lid = str(store.librivox_id)
        for f in state["files"]:
            f["url"] = self.play_url(lid, f["name"])
            f["exact"] = self.exact(f["name"], lid)
        return state

    def label_state(self, store) -> dict:
        state = web_labels.page_state(store.book, store.load())
        state["remap"] = store.remap
        lid = str(store.book.librivox_id)
        for f in state["files"]:
            f["url"] = self.play_url(lid, f["name"])
            f["exact"] = self.exact(f["name"], lid)
        return state

    def for_playing(self, view: dict) -> dict:
        """A preview with its audio played as the labelling tool plays it."""
        lid = str(view["librivox_id"])
        titles = {}
        try:
            recording = json.loads((self.data_dir / "recordings" / lid / "recording.json")
                                   .read_text(encoding="utf-8"))
            titles = {f["name"]: f.get("section_title", "") for f in recording.get("files", [])}
        except (OSError, ValueError, KeyError, TypeError):
            pass
        for f in view["files"]:
            f["url"] = self.play_url(lid, f["name"])
            f["exact"] = self.exact(f["name"], lid)
            f.setdefault("section_title", titles.get(f["name"], ""))
        return view

    # books ---------------------------------------------------------------------------------

    def book(self, librivox_id: str) -> web_labels.Book:
        if not valid_id(librivox_id):
            raise NotFound
        rec = self.data_dir / "recordings" / librivox_id / "recording.json"
        if not rec.is_file():
            raise NotFound
        override = self.editions.get(str(librivox_id))
        key = (librivox_id, override, rec.stat().st_mtime)
        with self._lock:
            cached = self._books.get(librivox_id)
            if cached and cached[0] == key:
                book, edition_path, mtime = cached[1]
                if edition_path.is_file() and edition_path.stat().st_mtime == mtime:
                    return book
        try:
            book = web_labels.Book.load(self.data_dir, librivox_id, override)
        except FileNotFoundError:
            raise LabelError("the edition for this recording has not been imported yet")
        gid = override or web_labels.edition_id_of(book.recording)
        edition_path = self.data_dir / "texts" / str(gid) / "edition.json"
        with self._lock:
            self._books[librivox_id] = (key, (book, edition_path, edition_path.stat().st_mtime))
        return book

    def store(self, librivox_id: str) -> web_labels.LabelStore:
        return web_labels.LabelStore(self.data_dir, self.book(librivox_id))

    def label_list(self) -> dict:
        out = []
        recordings = self.data_dir / "recordings"
        if recordings.is_dir():
            for rec_dir in sorted(recordings.iterdir()):
                if not (rec_dir / "recording.json").is_file() or not valid_id(rec_dir.name):
                    continue
                entry = {"librivox_id": int(rec_dir.name) if rec_dir.name.isdigit() else rec_dir.name,
                         "title": "", "edition": False, "stage": None, "error": None}
                try:
                    recording = json.loads((rec_dir / "recording.json").read_text("utf-8"))
                    entry["title"] = recording.get("title", "")
                    store = self.store(rec_dir.name)
                    entry["edition"] = True
                    labels = store.load()
                    entry["stage"] = web_labels.page_state(store.book, labels)["stage"]
                    store.guard()  # a work of a test run is held until its batch is sealed
                except (LabelError, ValueError, KeyError, OSError) as error:
                    entry["error"] = str(error)
                out.append(entry)
        return {"recordings": out, "data_dir": str(self.data_dir)}


class Handler(BaseHTTPRequestHandler):
    server_version = "libretto-web/0.1"
    protocol_version = "HTTP/1.1"
    app: App  # set on the subclass made by make_server

    # plumbing ------------------------------------------------------------------------------

    def log_message(self, format, *args):  # noqa: A002 - signature of the base class
        if getattr(self, "_status", 200) >= 400:
            sys.stderr.write("%s %s\n" % (self.requestline, format % args))

    def send_response(self, code, message=None):
        self._status = int(code)
        super().send_response(code, message)

    def _host_ok(self) -> bool:
        host = (self.headers.get("Host") or "").strip().lower()
        if host.startswith("["):
            name = host.split("]")[0] + "]"
        else:
            name = host.rsplit(":", 1)[0] if ":" in host else host
        return name in ALLOWED_HOSTS

    def _segments(self):
        split = urlsplit(self.path)
        raw = split.path
        if not raw.startswith("/"):
            raise NotFound
        parts = raw[1:].split("/")
        trailing = len(parts) > 1 and parts[-1] == ""
        if trailing:
            parts = parts[:-1]
        decoded = []
        for part in parts:
            value = unquote(part, errors="strict")
            if (value in (".", "..") or "/" in value or "\\" in value or "\x00" in value
                    or (value == "" and parts != [""])):
                raise NotFound
            decoded.append(value)
        return [p for p in decoded if p != ""], trailing, parse_qs(split.query)

    def _send_bytes(self, status, body: bytes, content_type: str, extra=None, head=False):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        for key, value in (extra or {}).items():
            self.send_header(key, value)
        self.end_headers()
        if not head:
            self.wfile.write(body)

    def _json(self, value, status=200, head=False):
        body = json.dumps(value, ensure_ascii=False).encode("utf-8")
        self._send_bytes(status, body, "application/json; charset=utf-8", head=head)

    def _error(self, status, message, head=False):
        self._json({"error": message}, status, head)

    def _redirect(self, location):
        self.send_response(HTTPStatus.FOUND)
        self.send_header("Location", location)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def _send_file(self, path: Path, head=False):
        content_type = CONTENT_TYPES.get(path.suffix.lower()) or (
            mimetypes.guess_type(path.name)[0] or "application/octet-stream")
        with open(path, "rb") as handle:
            size = os.fstat(handle.fileno()).st_size
            self._send_ranged(handle, size, content_type, head)

    def _send_ranged(self, handle, size, content_type, head=False):
        """Send ``handle`` (a file or BytesIO of ``size`` bytes), honouring a Range header."""
        try:
            wanted = web_audio.parse_range(self.headers.get("Range", ""), size)
        except web_audio.RangeNotSatisfiable:
            self.send_response(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
            self.send_header("Content-Range", f"bytes */{size}")
            self.send_header("Content-Length", "0")
            self.send_header("Accept-Ranges", "bytes")
            self.end_headers()
            return
        start, end = wanted if wanted else (0, size - 1)
        length = max(0, end - start + 1)
        self.send_response(HTTPStatus.PARTIAL_CONTENT if wanted else HTTPStatus.OK)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(length))
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("X-Content-Type-Options", "nosniff")
        if wanted:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if head:
            return
        handle.seek(start)
        remaining = length
        while remaining > 0:
            block = handle.read(min(CHUNK, remaining))
            if not block:
                break
            self.wfile.write(block)
            remaining -= len(block)

    # requests ------------------------------------------------------------------------------

    def do_HEAD(self):
        self._handle("GET", head=True)

    def do_GET(self):
        self._handle("GET")

    def do_POST(self):
        self._handle("POST")

    def _handle(self, method, head=False):
        try:
            if not self._host_ok():
                return self._error(HTTPStatus.FORBIDDEN, "this server answers only on localhost",
                                   head)
            try:
                parts, trailing, query = self._segments()
            except (NotFound, UnicodeDecodeError):
                return self._error(HTTPStatus.NOT_FOUND, "not found", head)
            if method == "POST":
                return self._post(parts)
            return self._get(parts, trailing, query, head)
        except NotFound:
            return self._error(HTTPStatus.NOT_FOUND, "not found", head)
        except LabelError as error:
            return self._error(HTTPStatus.BAD_REQUEST, str(error), head)
        except (BrokenPipeError, ConnectionResetError):
            self.close_connection = True
        except Exception as error:  # noqa: BLE001 - report every failure to the page
            traceback.print_exc()
            try:
                return self._error(HTTPStatus.INTERNAL_SERVER_ERROR, f"server error: {error}", head)
            except OSError:
                self.close_connection = True

    def _get(self, parts, trailing, query, head):
        app = self.app
        if not parts:
            return self._redirect("/label/")
        first = parts[0]
        if first in PAGES and len(parts) == 1:
            if not trailing:
                return self._redirect(f"/{first}/")
            return self._send_file(app.inside(app.static_dir, [PAGES[first]]), head)
        if first == "static" and len(parts) >= 2:
            return self._send_file(app.inside(app.static_dir, parts[1:]), head)
        if first == "audio" and len(parts) == 3:
            return self._send_file(app.audio_path(parts[1], parts[2]), head)
        if first == "play" and len(parts) == 3:
            path = app.audio_path(parts[1], parts[2])
            wav = app.decoded_wav(path)
            if wav is None:
                return self._send_file(path, head)
            return self._send_ranged(io.BytesIO(wav), len(wav), "audio/wav", head)
        if first == "chunk" and len(parts) == 3:
            path = app.audio_path(parts[1], parts[2])
            start = _int_arg(query, "start_ms")
            end = _int_arg(query, "end_ms")
            try:
                wav = app.decoded_wav(path)
                if wav is not None:
                    data, start_ms, kind = web_audio.wav_excerpt(wav, start, end)
                else:
                    data, start_ms, kind = web_audio.excerpt(path, start, end)
            except web_audio.NoExcerpt:
                return self._error(HTTPStatus.UNSUPPORTED_MEDIA_TYPE,
                                   "no waveform for this kind of audio file", head)
            shown = str(int(start_ms)) if float(start_ms).is_integer() else f"{start_ms:.3f}"
            return self._send_bytes(200, data, kind, {"X-Start-Ms": shown}, head)
        if first == "api":
            return self._api_get(parts[1:], query, head)
        raise NotFound

    def _api_get(self, parts, query, head):
        app = self.app
        if parts and parts[0] == "highlights":
            result = web_highlights.handle(app.data_dir, parts[1:])
            if len(parts) == 5 and parts[-1] == "export":
                body = (json.dumps(result, ensure_ascii=False, separators=(",", ":")) + "\n").encode()
                return self._send_bytes(200, body, CONTENT_TYPES[".json"], {
                    "Content-Disposition": f'attachment; filename="{parts[1]}.edition-pack.json"'
                }, head)
            return self._json(result, head=head)
        if parts == ["label"]:
            return self._json(app.label_list(), head=head)
        if len(parts) >= 2 and parts[0] == "label":
            store = app.store(parts[1])
            if len(parts) == 2:
                return self._json(app.label_state(store), head=head)
            if parts[2:] == ["edition"]:
                return self._json(web_labels.edition_for_page(store.book), head=head)
            if parts[2:] == ["estimate"]:
                labels = store.load() or web_labels.new_labels(store.book, 0)
                sentence = store.book.check_sentence(_int_arg(query, "sentence"))
                file_index = _int_arg(query, "file")
                if not 0 <= file_index < len(store.book.files):
                    raise LabelError("no such audio file")
                if labels.get("repeat_order") is not None:
                    raise LabelError("during the repeats the starting point comes with the question")
                return self._json({"start_ms": web_labels.estimate_start(
                    store.book, labels, sentence, file_index)}, head=head)
            raise NotFound
        if parts == ["check"]:
            return self._json({"checks": web_check.list_checks(app.data_dir)}, head=head)
        if len(parts) in (3, 4) and parts[0] == "check":
            store = app.check_store(parts[1], parts[2], (query.get("checklist") or [None])[0])
            if len(parts) == 3:
                return self._json(app.check_state(store), head=head)
            if parts[3] == "text":
                return self._json(store.text(), head=head)
            raise NotFound
        if parts == ["preview"]:
            return self._json({"previews": web_preview.list_previews(app.data_dir)}, head=head)
        if len(parts) == 3 and parts[0] == "preview" and parts[2] == "pack":
            return self._json(app.for_playing(web_preview.pack_view(app.data_dir, parts[1])),
                              head=head)
        if len(parts) == 4 and parts[0] == "preview" and parts[2] == "timing":
            return self._json(app.for_playing(
                web_preview.timing_view(app.data_dir, parts[1], parts[3])), head=head)
        raise NotFound

    def _post(self, parts):
        content_type = (self.headers.get("Content-Type") or "").split(";")[0].strip().lower()
        length = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(length) if 0 < length <= 1_000_000 else b""
        if content_type != "application/json":
            return self._error(HTTPStatus.UNSUPPORTED_MEDIA_TYPE, "send JSON")
        try:
            payload = json.loads(body or b"{}")
        except ValueError:
            raise LabelError("the request is not valid JSON")
        if not isinstance(payload, dict):
            raise LabelError("the request is not a JSON object")
        if parts[:2] == ["api", "highlights"]:
            return self._json(web_highlights.handle(self.app.data_dir, parts[2:], payload))
        if len(parts) == 5 and parts[:2] == ["api", "check"]:
            return self._post_check(parts[2], parts[3], parts[4], payload)
        if len(parts) != 4 or parts[:1] != ["api"] or parts[1] != "label":
            raise NotFound
        store = self.app.store(parts[2])
        action = parts[3]
        if action == "start":
            seed = payload.get("seed")
            if isinstance(seed, str) and seed.strip().lstrip("-").isdigit():
                seed = int(seed.strip())
            store.start(seed)
        elif action == "answer":
            store.answer(payload)
        elif action == "begin-main":
            store.begin_main()
        elif action == "begin-passage":
            store.begin_passage()
        elif action == "finish-passage":
            store.finish_passage()
        elif action == "begin-repeats":
            store.begin_repeats(force=bool(payload.get("force")))
        else:
            raise NotFound
        return self._json(self.app.label_state(store))


    def _post_check(self, librivox_id, config, action, payload):
        asked = payload.get("checklist") if action == "start" else None
        if asked is not None and not isinstance(asked, str):
            raise LabelError("the checklist version is a string")
        store = self.app.check_store(librivox_id, config, asked)
        if action == "start":
            store.start()
        elif action == "answer":
            store.answer(payload.get("index"), payload.get("answer"), payload.get("session"),
                         payload.get("events") or [])
        elif action == "events":
            store.events(payload.get("session"), payload.get("events") or [])
        else:
            raise NotFound
        return self._json(self.app.check_state(store))


def _int_arg(query, name) -> int:
    try:
        return int(query[name][0])
    except (KeyError, IndexError, ValueError):
        raise LabelError(f"missing or bad {name}")


def make_server(data_dir: Path, port: int = 8765, static_dir: Path = STATIC_DIR,
                editions=None) -> ThreadingHTTPServer:
    app = App(data_dir, static_dir, editions)
    handler = type("BoundHandler", (Handler,), {"app": app})
    server = ThreadingHTTPServer(("127.0.0.1", port), handler)
    server.daemon_threads = True
    server.app = app
    return server


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(
        prog="python -m libretto_tools.web",
        description="Serve the labelling tool, the preview and the check page on this computer only.")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--data", type=Path, help="the data directory (default: $LIBRETTO_DATA "
                                                   "or data/ in the repository)")
    parser.add_argument("--edition", action="append", default=[], metavar="LIBRIVOX=GUTENBERG",
                        help="which edition a recording is labelled against, when "
                             "recording.json does not say")
    parser.add_argument("--demo", action="store_true",
                        help="write an invented recording to a temporary directory and serve it")
    args = parser.parse_args(argv)
    editions = {}
    for pair in args.edition:
        lid, _, gid = pair.partition("=")
        if not (valid_id(lid) and gid.isdigit()):
            parser.error(f"--edition wants LIBRIVOX_ID=GUTENBERG_ID, not {pair!r}")
        editions[lid] = int(gid)
    temporary = None
    if args.demo:
        from . import web_demo

        temporary = Path(tempfile.mkdtemp(prefix="libretto-demo-"))
        print(f"Writing the demo recording to {temporary} ...", flush=True)
        web_demo.write_demo(temporary)
        data_dir = temporary
    else:
        data_dir = args.data or paths.data_dir()
        decoder = Path(data_dir) / "build" / "whisper.cpp" / "bin" / "decode16k"
        if "LIBRETTO_DECODE16K" not in os.environ and decoder.is_file():
            os.environ["LIBRETTO_DECODE16K"] = str(decoder.resolve())
    server = make_server(data_dir, args.port, editions=editions)
    port = server.server_address[1]
    print(f"Data directory: {Path(data_dir).resolve()}")
    if not web_audio.DecodedAudio.available():
        print("Warning: the audio decoder is not built (tools/scripts/build_whisper.sh), so MP3 "
              "files are played as they are, and a browser's position in them can be off by up "
              "to a tenth of a second after a jump. Do not label like this.")
    print(f"Labelling tool: http://localhost:{port}/label/")
    print(f"Preview:        http://localhost:{port}/preview/")
    print(f"Check:          http://localhost:{port}/check/")
    print(f"Highlights:     http://localhost:{port}/highlights/")
    print("Stop with Ctrl+C.", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        if temporary is not None:
            shutil.rmtree(temporary, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
