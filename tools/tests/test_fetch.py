import hashlib
import json
from urllib.parse import urlparse

import pytest

from libretto_tools import fetch
from support_fetch import AUDIO_1, AUDIO_2, FakeHttp, FakeResponse, archive_response, librivox_response

LV_URL = "https://librivox.org/api/feed/audiobooks/?id=11117&format=json&extended=1"
IA_URL = "https://archive.org/metadata/crocodile_1607_librivox"
A1 = "https://www.archive.org/download/crocodile_1607_librivox/croc_01_64kb.mp3"
A2 = "https://www.archive.org/download/crocodile_1607_librivox/croc_02_64kb.mp3"


@pytest.fixture
def data(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    return tmp_path


def recording_http(**kwargs) -> FakeHttp:
    return FakeHttp(
        {
            LV_URL: json.dumps(librivox_response()).encode(),
            IA_URL: json.dumps(archive_response()).encode(),
            A1: AUDIO_1,
            A2: AUDIO_2,
        },
        **kwargs,
    )


def test_parse_librivox_orders_sections_and_converts_numbers():
    book = fetch.parse_librivox(librivox_response())
    assert book["librivox_id"] == 11117
    assert book["title"] == "Crocodile"
    assert book["language"] == "English"
    assert book["url_text_source"] == "https://www.gutenberg.org/ebooks/40745"
    assert book["ia_identifier"] == "crocodile_1607_librivox"
    assert [f["name"] for f in book["files"]] == ["croc_01_64kb.mp3", "croc_02_64kb.mp3"]
    first = book["files"][0]
    assert first["index"] == 0
    assert first["section_title"] == "Chapter One"
    assert first["readers"] == ["Tony Addison"]
    assert first["playtime_s"] == 1948
    assert first["url"] == A1


def test_parse_librivox_refuses_empty_or_inconsistent_responses():
    with pytest.raises(fetch.FetchError):
        fetch.parse_librivox({"books": []})
    broken = librivox_response()
    broken["books"][0]["sections"][1]["listen_url"] = "https://www.archive.org/download/other_item/x_64kb.mp3"
    with pytest.raises(fetch.FetchError, match="identifier"):
        fetch.parse_librivox(broken)


@pytest.mark.parametrize("number", [None, "", "x", "²", "٣", "1.5", "-1"])
def test_an_unreadable_section_number_is_refused_in_words_naming_the_section(number):
    # recording.json's section_number is a whole number (docs/formats.md section 2), so the fetcher
    # refuses a record it cannot give one, naming the section, instead of a ValueError or TypeError (#140).
    response = librivox_response()
    response["books"][0]["sections"][0]["section_number"] = number
    with pytest.raises(fetch.FetchError, match=r"Chapter Two.*no readable section number"):
        fetch.parse_librivox(response)


def test_a_missing_section_number_is_refused_in_words_too():
    response = librivox_response()
    del response["books"][0]["sections"][0]["section_number"]
    with pytest.raises(fetch.FetchError, match="Chapter Two"):
        fetch.parse_librivox(response)


def test_a_section_number_with_spaces_around_it_is_read():
    response = librivox_response()
    response["books"][0]["sections"][0]["section_number"] = " 2 "
    assert [f["section_number"] for f in fetch.parse_librivox(response)["files"]] == [1, 2]


def test_parse_librivox_says_so_when_a_section_has_no_audio_yet():
    # Recording 22985 (2026-11-30): a project still in progress lists its sections with listen_url null
    pending = librivox_response()
    for section in pending["books"][0]["sections"]:
        section["listen_url"] = None
    with pytest.raises(fetch.FetchError, match="no audio address"):
        fetch.parse_librivox(pending)


def test_listen_url_names_item_and_file():
    assert fetch.split_listen_url(A1) == ("crocodile_1607_librivox", "croc_01_64kb.mp3")
    with pytest.raises(fetch.FetchError):
        fetch.split_listen_url("https://example.org/croc.mp3")


def test_parse_archive_metadata_keys_files_by_name():
    files = fetch.parse_archive(archive_response())
    entry = files["croc_01_64kb.mp3"]
    assert entry["size"] == len(AUDIO_1)
    assert entry["sha1"] == hashlib.sha1(AUDIO_1).hexdigest()
    assert entry["md5"] == hashlib.md5(AUDIO_1).hexdigest()
    assert entry["source"] == "derivative"
    assert files["croc_01_128kb.mp3"]["source"] == "original"


def test_verify_accepts_matching_and_refuses_any_difference(tmp_path):
    path = tmp_path / "a.mp3"
    path.write_bytes(AUDIO_1)
    expected = fetch.parse_archive(archive_response())["croc_01_64kb.mp3"]
    digests = fetch.file_digests(path)
    fetch.verify(digests, expected, "a.mp3")  # no error
    for field, value in [("size", 1), ("sha1", "0" * 40), ("md5", "0" * 32)]:
        with pytest.raises(fetch.ChecksumMismatch, match=field):
            fetch.verify(digests, {**expected, field: value}, "a.mp3")


def test_verify_refuses_metadata_without_checksums():
    with pytest.raises(fetch.ChecksumMismatch):
        fetch.verify({"size": 3, "sha1": "a", "md5": "b"}, {"size": 3}, "x")


@pytest.mark.parametrize(
    "gid,path",
    [
        (40745, "4/0/7/4/40745/"),
        (12, "1/12/"),
        (5, "0/5/"),
    ],
)
def test_mirror_path_rule(gid, path):
    base = "https://mirror.example/gutenberg/"
    assert fetch.mirror_candidates(gid, "https://mirror.example/gutenberg") == [
        f"{base}{path}{gid}-0.txt", f"{base}{path}{gid}.txt", f"{base}{path}{gid}-8.txt"]


def test_mirrors_are_several_and_never_gutenberg_org_itself():
    hosts = [urlparse(m).hostname for m in fetch.MIRRORS]
    assert len(hosts) >= 3 and len(set(hosts)) == len(hosts)
    assert not any(h == "gutenberg.org" or h.endswith(".gutenberg.org") for h in hosts)
    assert all(m.startswith("https://") and not m.endswith("/") for m in fetch.MIRRORS)


M1, M2, M3 = "https://one.example/pg", "https://two.example/gutenberg", "https://three.example"


def test_fetch_text_falls_back_in_order_and_records_which(data):
    body = b"The Project Gutenberg EBook of The Crocodile\r\n"
    http = FakeHttp({f"{M1}/1/12/12.txt": body})
    fetch.fetch_text(12, http=http, mirrors=(M1, M2))
    out = data / "texts" / "12"
    assert (out / "source.txt").read_bytes() == body
    meta = json.loads((out / "source.json").read_text())
    assert meta["format"] == 1
    assert meta["url"] == f"{M1}/1/12/12.txt"
    assert meta["mirror"] == M1
    assert meta["sha256"] == hashlib.sha256(body).hexdigest()
    assert meta["size"] == len(body)
    assert [u for u, _ in http.requests] == [f"{M1}/1/12/12-0.txt", f"{M1}/1/12/12.txt"]
    assert [t["status"] for t in meta["tried"]] == [404, 200]
    # cached: a second run makes no request
    http.requests.clear()
    fetch.fetch_text(12, http=http, mirrors=(M1, M2))
    assert http.requests == []


class Clock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now


class SlowHttp(FakeHttp):
    """Answers from `slow` hosts deliver each small piece only after `step` seconds of the fake clock;
    `down` hosts cannot be reached at all."""

    def __init__(self, routes, clock, slow=(), down=(), step=10.0, status=None):
        super().__init__(routes)
        self.clock, self.slow, self.down, self.step, self.status = clock, slow, down, step, status or {}

    def open(self, url, headers=None):
        host = urlparse(url).hostname
        if host in self.down:
            self.requests.append((url, dict(headers or {})))
            raise OSError(f"cannot reach {host}")
        if host in self.status:
            self.requests.append((url, dict(headers or {})))
            return FakeResponse(self.status[host], b"", {})
        response = super().open(url, headers)
        if host in self.slow:
            chunks = list(response.iter_chunks())
            clock, step = self.clock, self.step

            def slow_chunks(size=1 << 16):
                for chunk in chunks:
                    clock.now += step
                    yield chunk
            response.iter_chunks = slow_chunks
        return response


def test_fetch_text_moves_to_the_next_mirror_when_one_is_too_slow_down_or_failing(data):
    body = b"The Project Gutenberg eBook of A Book\r\n" * 3
    clock = Clock()
    routes = {f"{m}/1/12/12-0.txt": body for m in (M1, M2, M3)}
    http = SlowHttp(routes, clock, slow={"one.example"}, status={"two.example": 503}, step=10.0)
    fetch.fetch_text(12, http=http, mirrors=(M1, M2, M3), time_limit_s=30, clock=clock)
    meta = json.loads((data / "texts" / "12" / "source.json").read_text())
    assert meta["mirror"] == M3 and meta["url"] == f"{M3}/1/12/12-0.txt"
    assert (data / "texts" / "12" / "source.txt").read_bytes() == body
    tried = meta["tried"]
    assert [t["url"] for t in tried] == [f"{M1}/1/12/12-0.txt", f"{M2}/1/12/12-0.txt", f"{M3}/1/12/12-0.txt"]
    assert "time limit" in tried[0]["error"]
    assert tried[1]["status"] == 503
    assert tried[2]["status"] == 200
    assert not (data / "texts" / "12" / "source.txt.part").exists()


def test_fetch_text_skips_a_mirror_that_cannot_be_reached(data):
    body = b"text"
    http = SlowHttp({f"{M2}/1/12/12-0.txt": body}, Clock(), down={"one.example"})
    fetch.fetch_text(12, http=http, mirrors=(M1, M2))
    meta = json.loads((data / "texts" / "12" / "source.json").read_text())
    assert meta["mirror"] == M2
    assert "cannot reach" in meta["tried"][0]["error"]
    # an unreachable mirror is not asked for the other names of the file
    assert [u for u, _ in http.requests] == [f"{M1}/1/12/12-0.txt", f"{M2}/1/12/12-0.txt"]


def test_fetch_text_fails_when_no_candidate_exists(data):
    with pytest.raises(fetch.FetchError, match="no text file"):
        fetch.fetch_text(12, http=FakeHttp({}), mirrors=(M1, M2))
    with pytest.raises(fetch.FetchError):
        fetch.fetch_text(12, http=SlowHttp({}, Clock(), down={"one.example", "two.example"}), mirrors=(M1, M2))


def test_fetch_recording_writes_recording_json(data):
    http = recording_http()
    fetch.fetch_recording(11117, http=http, measure=lambda path: 1234567)
    rec = json.loads((data / "recordings" / "11117" / "recording.json").read_text())
    assert rec["format"] == 1
    assert rec["librivox_id"] == 11117
    assert rec["ia_identifier"] == "crocodile_1607_librivox"
    assert rec["fetched_at"].endswith("Z")
    assert [f["name"] for f in rec["files"]] == ["croc_01_64kb.mp3", "croc_02_64kb.mp3"]
    f = rec["files"][0]
    for key in ["index", "name", "url", "section_title", "readers", "size", "sha1", "md5", "etag",
                "last_modified", "duration_ms", "ia_source"]:
        assert key in f, key
    assert f["size"] == len(AUDIO_1)
    assert f["sha1"] == hashlib.sha1(AUDIO_1).hexdigest()
    assert f["etag"] == '"' + hashlib.md5(AUDIO_1).hexdigest() + '"'
    assert f["last_modified"] == "Wed, 27 Jul 2016 05:15:28 GMT"
    assert f["duration_ms"] == 1234567
    assert f["ia_source"] == "derivative"
    assert (data / "recordings" / "11117" / "audio" / "croc_02_64kb.mp3").read_bytes() == AUDIO_2
    for url, headers in http.requests:
        assert headers.get("User-Agent") == fetch.USER_AGENT
        assert urlparse(url).hostname != "gutenberg.org"


def test_a_whole_fetch_records_that_nothing_was_left_out(data):
    fetch.fetch_recording(11117, http=recording_http(), measure=lambda path: 1)
    rec = json.loads((data / "recordings" / "11117" / "recording.json").read_text())
    assert rec["partial"] is False and rec["not_fetched"] == [] and rec["files_listed"] == 2


def test_fetch_recording_can_take_only_the_first_file_in_listening_order(data):
    """The survey needs only the first file; the record says which files were not fetched."""
    http = recording_http()
    fetch.fetch_recording(11117, http=http, measure=lambda path: 42, first_only=True)
    # croc_02 comes first in LibriVox's answer but is section 2: the first in listening order is croc_01
    assert [u for u, _ in http.requests] == [LV_URL, IA_URL, A1]
    audio = data / "recordings" / "11117" / "audio"
    assert (audio / "croc_01_64kb.mp3").read_bytes() == AUDIO_1
    assert not (audio / "croc_02_64kb.mp3").exists()
    rec = json.loads((data / "recordings" / "11117" / "recording.json").read_text())
    assert [f["name"] for f in rec["files"]] == ["croc_01_64kb.mp3"]
    assert rec["files"][0]["sha1"] == hashlib.sha1(AUDIO_1).hexdigest()
    assert rec["partial"] is True
    assert rec["files_listed"] == 2
    assert rec["not_fetched"] == [{
        "index": 1, "name": "croc_02_64kb.mp3", "url": A2, "section_number": 2,
        "section_title": "Chapter Two", "readers": ["Tony Addison"], "librivox_playtime_s": 1052}]


def test_a_whole_fetch_after_a_partial_one_completes_the_record(data):
    fetch.fetch_recording(11117, http=recording_http(), measure=lambda path: 1, first_only=True)
    again = recording_http()
    fetch.fetch_recording(11117, http=again, measure=lambda path: 1)
    assert [u for u, _ in again.requests] == [LV_URL, IA_URL, A2]  # the first file is already there
    rec = json.loads((data / "recordings" / "11117" / "recording.json").read_text())
    assert [f["name"] for f in rec["files"]] == ["croc_01_64kb.mp3", "croc_02_64kb.mp3"]
    assert rec["partial"] is False and rec["not_fetched"] == []


def test_the_command_line_takes_first_file(data, monkeypatch):
    seen = {}

    def fake(librivox_id, log=None, first_only=False):
        seen.update(librivox_id=librivox_id, first_only=first_only)
        return "x"

    monkeypatch.setattr(fetch, "fetch_recording", fake)
    assert fetch.main(["recording", "11117", "--first-file"]) == 0
    assert seen == {"librivox_id": 11117, "first_only": True}
    assert fetch.main(["recording", "11117"]) == 0
    assert seen == {"librivox_id": 11117, "first_only": False}


def test_fetch_recording_does_not_download_a_file_that_already_matches(data):
    fetch.fetch_recording(11117, http=recording_http(), measure=lambda path: 1)
    again = recording_http()
    fetch.fetch_recording(11117, http=again, measure=lambda path: 1)
    assert [u for u, _ in again.requests] == [LV_URL, IA_URL]
    rec = json.loads((data / "recordings" / "11117" / "recording.json").read_text())
    assert rec["files"][0]["etag"] == '"' + hashlib.md5(AUDIO_1).hexdigest() + '"'


def test_fetch_recording_fails_loudly_on_checksum_mismatch(data):
    http = recording_http()
    http.routes[A2] = AUDIO_2[:-1] + b"X"
    with pytest.raises(fetch.ChecksumMismatch):
        fetch.fetch_recording(11117, http=http, measure=lambda path: 1)
    audio = data / "recordings" / "11117" / "audio"
    assert not (audio / "croc_02_64kb.mp3").exists()
    assert not (data / "recordings" / "11117" / "recording.json").exists()


def test_download_resumes_a_partial_file(tmp_path):
    dest = tmp_path / "croc_01_64kb.mp3"
    (tmp_path / "croc_01_64kb.mp3.part").write_bytes(AUDIO_1[:50])
    expected = fetch.parse_archive(archive_response())["croc_01_64kb.mp3"]
    http = FakeHttp({A1: AUDIO_1})
    info = fetch.download(http, A1, dest, expected)
    assert dest.read_bytes() == AUDIO_1
    assert http.requests[0][1]["Range"] == "bytes=50-"
    assert info["sha1"] == expected["sha1"]


def test_download_restarts_when_server_ignores_range(tmp_path):
    dest = tmp_path / "croc_01_64kb.mp3"
    (tmp_path / "croc_01_64kb.mp3.part").write_bytes(b"garbage")
    expected = fetch.parse_archive(archive_response())["croc_01_64kb.mp3"]
    fetch.download(FakeHttp({A1: AUDIO_1}, ranges=False), A1, dest, expected)
    assert dest.read_bytes() == AUDIO_1


def test_model_download_is_verified_by_sha256(data):
    body = b"fake model"
    url = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-fake.bin"
    models = {"fake": {"size": len(body), "sha256": hashlib.sha256(body).hexdigest()}}
    path = fetch.fetch_model("fake", http=FakeHttp({url: body}), models=models)
    assert path == data / "models" / "ggml-fake.bin"
    assert path.read_bytes() == body
    bad = {"fake": {"size": len(body), "sha256": "0" * 64}}
    path.unlink()
    with pytest.raises(fetch.ChecksumMismatch):
        fetch.fetch_model("fake", http=FakeHttp({url: body}), models=bad)
    assert not path.exists()


def test_known_models_are_the_multilingual_ones():
    assert fetch.MODELS["tiny"] == {
        "size": 77_691_713, "sha256": "be07e048e1e599ad46341c8d2a135645097a538221678b7acdd1b1919c6e1b21"}
    assert fetch.MODELS["base"] == {
        "size": 147_951_465, "sha256": "60ed5bc3dd14eea856493d334349b405782ddcaf0028d4b5df4088345fba2efe"}


def test_parse_librivox_keeps_a_wrong_stated_section_count_on_record():
    # Recording 16158 states num_sections 6, lists 4 sections, and has 4 files at the Archive.
    response = librivox_response()
    response["books"][0]["num_sections"] = "6"
    book = fetch.parse_librivox(response)
    assert len(book["files"]) == 2
    assert book["librivox_num_sections"] == 6


def test_the_pause_is_counted_from_the_end_of_the_answer_not_from_its_headers(monkeypatch):
    """A large answer streams for seconds after its headers; the next request waits a full pause after it."""
    now = {"t": 100.0}
    slept = []

    class Raw:
        status = 200
        headers = {}

        def __init__(self):
            self.left = [b"x" * 10, b""]

        def read(self, size=-1):
            now["t"] += 8.0  # the body takes 8 s to arrive
            return self.left.pop(0) if self.left else b""

    def sleep(seconds):
        slept.append(seconds)
        now["t"] += seconds

    monkeypatch.setattr(fetch.time, "monotonic", lambda: now["t"])
    monkeypatch.setattr(fetch.time, "sleep", sleep)
    monkeypatch.setattr(fetch.urllib.request, "build_opener",
                        lambda *handlers: type("Opener", (), {"open": lambda self, request, timeout=None: Raw()})())

    http = fetch.Http(pause_s=5.0)
    assert list(http.open("https://one.example/a").iter_chunks()) == [b"x" * 10]
    http.open("https://one.example/b")
    assert slept == [5.0]


# --- the real fetch.Http against a server on 127.0.0.1 (nothing else can be reached) ---

class _LocalMirrors:
    """A server on 127.0.0.1 that plays the mirrors: `routes` maps a path to (status, headers, body).
    A header value may name the server's port as {port}."""

    def __init__(self, routes):
        import http.server
        import threading

        outer = self
        self.routes = routes

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                status, headers, body = outer.routes.get(self.path, (404, {}, b""))
                self.send_response(status)
                for key, value in headers.items():
                    self.send_header(key, value.format(port=outer.port))
                if "Content-Length" not in headers:
                    self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)  # HTTP/1.0: the connection is closed after this

            def log_message(self, *args):
                pass

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


@pytest.fixture
def offline(monkeypatch):
    """Fails closed: only 127.0.0.1 can be reached; a connection to a gutenberg.org host is recorded
    and sent to 127.0.0.1 instead. Returns the list of Gutenberg hosts that were asked for."""
    import socket

    for name in ("http_proxy", "https_proxy", "all_proxy", "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY"):
        monkeypatch.delenv(name, raising=False)
    real = socket.create_connection
    gutenberg = []

    def connect(address, *args, **kwargs):
        host, port = address[0], address[1]
        if host == "gutenberg.org" or host.endswith(".gutenberg.org"):
            gutenberg.append(host)
            return real(("127.0.0.1", port), *args, **kwargs)
        if host not in ("127.0.0.1", "localhost"):
            raise OSError(f"blocked in the test: {host}")
        return real(address, *args, **kwargs)

    monkeypatch.setattr(socket, "create_connection", connect)
    return gutenberg


FULL_TEXT = b"The Project Gutenberg EBook of The Crocodile\r\n" * 40


def test_a_text_cut_short_by_a_mirror_is_not_kept_and_the_next_mirror_is_tried(data, offline):
    server = _LocalMirrors({
        # the first mirror announces the whole text and closes the connection after 100 bytes
        "/one/1/12/12-0.txt": (200, {"Content-Length": str(len(FULL_TEXT))}, FULL_TEXT[:100]),
        "/two/1/12/12-0.txt": (200, {}, FULL_TEXT),
    })
    try:
        base = f"http://127.0.0.1:{server.port}"
        fetch.fetch_text(12, http=fetch.Http(pause_s=0, timeout_s=10), mirrors=(base + "/one", base + "/two"))
    finally:
        server.close()
    assert (data / "texts" / "12" / "source.txt").read_bytes() == FULL_TEXT
    meta = json.loads((data / "texts" / "12" / "source.json").read_text())
    assert meta["mirror"].endswith("/two")
    assert "cut short" in meta["tried"][0]["error"]


def test_a_download_cut_short_keeps_its_part_file_and_installs_nothing(tmp_path, offline):
    server = _LocalMirrors({"/a.mp3": (200, {"Content-Length": str(len(AUDIO_1))}, AUDIO_1[:50])})
    dest = tmp_path / "a.mp3"
    expected = {"size": len(AUDIO_1), "sha1": hashlib.sha1(AUDIO_1).hexdigest(), "md5": hashlib.md5(AUDIO_1).hexdigest()}
    try:
        with pytest.raises(fetch.FetchError, match="cut short"):
            fetch.download(fetch.Http(pause_s=0, timeout_s=10), f"http://127.0.0.1:{server.port}/a.mp3", dest, expected)
    finally:
        server.close()
    assert not dest.exists()
    assert (tmp_path / "a.mp3.part").read_bytes() == AUDIO_1[:50]  # the next run resumes from here


def test_a_mirror_redirect_to_gutenberg_org_is_not_followed(data, offline):
    server = _LocalMirrors({
        "/one/1/12/12-0.txt": (302, {"Location": "http://www.gutenberg.org:{port}/cache/epub/12/pg12.txt"}, b""),
        "/cache/epub/12/pg12.txt": (200, {}, b"served by the host the tools must never ask"),
        "/two/1/12/12-0.txt": (200, {}, FULL_TEXT),
    })
    try:
        base = f"http://127.0.0.1:{server.port}"
        fetch.fetch_text(12, http=fetch.Http(pause_s=0, timeout_s=10), mirrors=(base + "/one", base + "/two"))
    finally:
        server.close()
    assert offline == [], f"requests went to {offline}"
    assert (data / "texts" / "12" / "source.txt").read_bytes() == FULL_TEXT
    meta = json.loads((data / "texts" / "12" / "source.json").read_text())
    assert meta["mirror"].endswith("/two") and "gutenberg.org" in meta["tried"][0]["error"]


def test_a_redirect_elsewhere_is_followed_after_a_pause_and_the_serving_address_recorded(data, offline, monkeypatch):
    slept = []
    monkeypatch.setattr(fetch.time, "sleep", lambda s: slept.append(s))
    server = _LocalMirrors({
        "/one/1/12/12-0.txt": (301, {"Location": "http://localhost:{port}/moved/12-0.txt"}, b""),
        "/moved/12-0.txt": (200, {}, FULL_TEXT),
    })
    try:
        base = f"http://127.0.0.1:{server.port}"
        fetch.fetch_text(12, http=fetch.Http(pause_s=0.25, timeout_s=10), mirrors=(base + "/one",))
        port = server.port
    finally:
        server.close()
    meta = json.loads((data / "texts" / "12" / "source.json").read_text())
    assert meta["url"] == f"http://127.0.0.1:{port}/one/1/12/12-0.txt"
    assert meta["served_by"] == f"http://localhost:{port}/moved/12-0.txt"
    assert 0.25 in slept  # the hop waited like a request of its own


@pytest.mark.parametrize("url", ["https://%67utenberg.org/x", "https://www.%47UTENBERG.org/x",
                                 "https://www.gutenberg。org/x", "https://www.gutenberg%2Eorg/x",
                                 "https://xn--gutenberg-é.org/x"])
def test_a_host_name_written_in_escapes_or_outside_ascii_is_refused_before_any_request(url, offline):
    # urllib.request unquotes the host before it connects, and the IDNA codec turns U+3002 into a dot,
    # so the check must not judge a spelling the transport reads otherwise (#142).
    with pytest.raises(fetch.RedirectRefused):
        fetch.Http(pause_s=0).open(url)
    assert offline == []


def test_a_mirror_redirect_to_an_encoded_spelling_of_gutenberg_org_is_not_followed(data, offline):
    # urlparse() keeps "%67utenberg.org" as the host name; urllib.request.Request unquotes it to
    # "gutenberg.org" before it connects.
    server = _LocalMirrors({
        "/one/1/12/12-0.txt": (302, {"Location": "http://www.%67utenberg.org:{port}/cache/epub/12/pg12.txt"}, b""),
        "/cache/epub/12/pg12.txt": (200, {}, b"served by the host the tools must never ask"),
        "/two/1/12/12-0.txt": (200, {}, FULL_TEXT),
    })
    try:
        base = f"http://127.0.0.1:{server.port}"
        fetch.fetch_text(12, http=fetch.Http(pause_s=0, timeout_s=10), mirrors=(base + "/one", base + "/two"))
    finally:
        server.close()
    assert offline == [], f"requests went to {offline}"


@pytest.mark.parametrize("url", ["https://www.gutenberg.org/ebooks/12", "http://gutenberg.org/x", "https://GUTENBERG.ORG./x"])
def test_the_client_never_asks_gutenberg_org_itself(url):
    with pytest.raises(fetch.FetchError, match="gutenberg.org"):
        fetch.Http(pause_s=0).open(url)
