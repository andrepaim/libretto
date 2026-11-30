"""The local server: audio with byte ranges, refusing paths, and the labelling API."""
from __future__ import annotations

import json
import os
from pathlib import Path

import pytest

from support_web import post_json, request, running_server, small_book

AUDIO = bytes(range(256)) * 4  # 1024 bytes


@pytest.fixture
def data(tmp_path):
    data_dir = tmp_path / "data"
    small_book(data_dir, [("a.mp3", 5 * 60_000), ("b.mp3", 20 * 60_000)], sentences_per_file=40)
    (data_dir / "recordings" / "4242" / "audio" / "a.mp3").write_bytes(AUDIO)
    (tmp_path / "secret.txt").write_text("SECRET OUTSIDE")
    (data_dir / "recordings" / "4242" / "timing").mkdir()
    (data_dir / "recordings" / "4242" / "timing" / "A.json").write_text('{"secret": "TIMING"}')
    return data_dir


@pytest.fixture
def port(data):
    with running_server(data) as port:
        yield port


# --- range requests ---------------------------------------------------------------------------


def test_whole_file(port):
    status, headers, body = request(port, "GET", "/audio/4242/a.mp3")
    assert status == 200 and body == AUDIO
    assert headers["accept-ranges"] == "bytes"
    assert headers["content-length"] == str(len(AUDIO))
    assert headers["content-type"] == "audio/mpeg"


@pytest.mark.parametrize(
    "header,start,end",
    [("bytes=0-9", 0, 9), ("bytes=1000-", 1000, 1023), ("bytes=-24", 1000, 1023),
     ("bytes=500-99999", 500, 1023), ("bytes=1023-1023", 1023, 1023)],
)
def test_partial_content(port, header, start, end):
    status, headers, body = request(port, "GET", "/audio/4242/a.mp3", {"Range": header})
    assert status == 206
    assert headers["content-range"] == f"bytes {start}-{end}/1024"
    assert headers["content-length"] == str(end - start + 1)
    assert body == AUDIO[start : end + 1]


@pytest.mark.parametrize("header", ["bytes=1024-", "bytes=5000-6000", "bytes=-0"])
def test_unsatisfiable(port, header):
    status, headers, body = request(port, "GET", "/audio/4242/a.mp3", {"Range": header})
    assert status == 416
    assert headers["content-range"] == "bytes */1024"
    assert AUDIO not in body


@pytest.mark.parametrize("header", ["bytes=9-2", "lines=0-1", "bytes=0-1,4-5", "nonsense"])
def test_ignored_range_sends_everything(port, header):
    status, headers, body = request(port, "GET", "/audio/4242/a.mp3", {"Range": header})
    assert status == 200 and body == AUDIO


def test_head(port):
    status, headers, body = request(port, "HEAD", "/audio/4242/a.mp3", {"Range": "bytes=0-9"})
    assert status == 206 and body == b""
    assert headers["content-length"] == "10"


def test_missing_audio(port):
    status, _, _ = request(port, "GET", "/audio/4242/b.mp3")
    assert status == 404


# --- playing decoded audio ---------------------------------------------------------------------


@pytest.fixture
def decoder(tmp_path, monkeypatch):
    """A stand-in for decode16k: 3 s of a ramp, 16 kHz mono."""
    import struct

    from libretto_tools import audio

    binary = tmp_path / "decode16k"
    binary.write_text("")
    monkeypatch.setenv("LIBRETTO_DECODE16K", str(binary))
    pcm = b"".join(struct.pack("<h", k % 20000) for k in range(48_000))
    calls = []

    def fake(path):
        calls.append(path.name)
        return audio.Decoded(pcm, 22_050, 1, 66_150)

    monkeypatch.setattr(audio, "decode", fake)
    return pcm, calls


def test_an_mp3_is_played_as_the_decoded_wav(data, decoder):
    import io
    import wave

    pcm, calls = decoder
    with running_server(data) as port:
        status, headers, body = request(port, "GET", "/play/4242/a.mp3")
        assert status == 200 and headers["content-type"] == "audio/wav"
        with wave.open(io.BytesIO(body)) as w:
            assert w.getframerate() == 16_000 and w.readframes(w.getnframes()) == pcm
        status, headers, part = request(port, "GET", "/play/4242/a.mp3", {"Range": "bytes=44-53"})
        assert status == 206 and part == pcm[:10]
        assert headers["content-range"] == f"bytes 44-53/{len(body)}"
        status, headers, chunk = request(port, "GET", "/chunk/4242/a.mp3?start_ms=1000&end_ms=2000")
        assert status == 200 and headers["x-start-ms"] == "1000"
        with wave.open(io.BytesIO(chunk)) as w:
            assert w.readframes(w.getnframes()) == pcm[32_000:64_000]
        state = json.loads(request(port, "GET", "/api/label/4242")[2])
        assert state["files"][0]["url"] == "/play/4242/a.mp3" and state["files"][0]["exact"] is True
    assert calls == ["a.mp3"]  # decoded once, then kept


def test_without_the_decoder_the_file_is_played_as_it_is(data, tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DECODE16K", str(tmp_path / "not-built"))
    with running_server(data) as port:
        status, headers, body = request(port, "GET", "/play/4242/a.mp3")
        assert status == 200 and body == AUDIO and headers["content-type"] == "audio/mpeg"
        state = json.loads(request(port, "GET", "/api/label/4242")[2])
        assert state["files"][0]["exact"] is False


def test_a_wav_is_played_as_it_is(data, decoder):
    _, calls = decoder
    wav_path = data / "recordings" / "4242" / "audio" / "c.wav"
    wav_path.write_bytes(b"RIFF....WAVE")
    with running_server(data) as port:
        status, _, body = request(port, "GET", "/play/4242/c.wav")
        assert status == 200 and body == b"RIFF....WAVE"
    assert calls == []


# --- what may be served -----------------------------------------------------------------------

EVIL = [
    "/static/../../secret.txt",
    "/static/..%2f..%2fsecret.txt",
    "/static/%2e%2e/%2e%2e/secret.txt",
    "/static/..\\..\\secret.txt",
    "/static//etc/passwd",
    "/static/%2fetc%2fpasswd",
    "/audio/4242/../recording.json",
    "/audio/4242/..%2frecording.json",
    "/audio/4242/..%2ftiming%2fA.json",
    "/audio/4242/%2e%2e%2f%2e%2e%2f%2e%2e%2f%2e%2e%2fsecret.txt",
    "/audio/../texts/777/edition.json",
    "/audio/..%2f..%2f/x",
    "/audio/4242/a.mp3%00.txt",
    "/audio/%2e%2e/audio/a.mp3",
    "/audio/4242/....//....//secret.txt",
    "/chunk/4242/..%2frecording.json?start_ms=0&end_ms=10",
    "/../secret.txt",
    "/data/recordings/4242/timing/A.json",
    "/recordings/4242/timing/A.json",
    "/api/label/..%2f..%2fsecret",
    "/api/preview/4242/timing/..%2f..%2frecording",
    "/api/preview/..%2f4242/pack",
    "//etc/passwd",
    "/etc/passwd",
]


@pytest.mark.parametrize("path", EVIL)
def test_paths_outside_are_refused(port, path):
    status, _, body = request(port, "GET", path)
    assert status in (400, 403, 404)
    for secret in (b"SECRET OUTSIDE", b"TIMING", b"root:", b"url_text_source", b"words"):
        assert secret not in body


def test_symlink_out_of_the_audio_directory_is_refused(data, port, tmp_path):
    link = data / "recordings" / "4242" / "audio" / "link.mp3"
    os.symlink(tmp_path / "secret.txt", link)
    status, _, body = request(port, "GET", "/audio/4242/link.mp3")
    assert status in (403, 404) and b"SECRET" not in body


def test_symlink_out_of_the_static_directory_is_refused(tmp_path, data):
    static = tmp_path / "static"
    static.mkdir()
    (static / "ok.css").write_text("body{}")
    os.symlink(tmp_path / "secret.txt", static / "bad.css")
    with running_server(data, static_dir=static) as port:
        assert request(port, "GET", "/static/ok.css")[0] == 200
        status, _, body = request(port, "GET", "/static/bad.css")
        assert status in (403, 404) and b"SECRET" not in body


def test_static_pages_are_served(port):
    for path in ("/label/", "/preview/", "/static/label.js", "/static/preview.js",
                 "/static/common.css"):
        status, headers, body = request(port, "GET", path)
        assert status == 200, path
        assert body
    status, headers, _ = request(port, "GET", "/")
    assert status in (301, 302, 303) and headers["location"] == "/label/"


def test_other_hosts_are_refused(port):
    status, _, _ = request(port, "GET", "/label/", {"Host": "evil.example:80"})
    assert status == 403


def test_binds_to_loopback_only(data):
    from libretto_tools.web import make_server

    server = make_server(data, port=0)
    try:
        assert server.server_address[0] == "127.0.0.1"
    finally:
        server.server_close()


# --- the labelling API ------------------------------------------------------------------------


def test_label_api_flow(port, data):
    status, _, body = request(port, "GET", "/api/label/4242")
    state = json.loads(body)
    assert status == 200 and state["has_labels"] is False
    status, state = post_json(port, "/api/label/4242/start", {"seed": 11})
    assert status == 200 and state["seed"] == 11 and state["stage"] == "boundaries"
    status, state = post_json(port, "/api/label/4242/answer", {
        "kind": "file_first", "file": "a.mp3", "sentence": 0, "status": "marked",
        "time_ms": 1500, "spent_ms": 4000})
    assert status == 200
    assert state["boundaries"][0]["first"]["time_ms"] == 1500
    saved = json.loads((data / "labels" / "4242.json").read_text(encoding="utf-8"))
    assert saved["items"][0]["time_ms"] == 1500 and saved["items"][0]["spent_ms"] == 4000
    status, error = post_json(port, "/api/label/4242/answer", {
        "kind": "file_first", "file": "zzz.mp3", "sentence": 0, "status": "marked",
        "time_ms": 1500})
    assert status == 400 and "error" in error
    status, _, body = request(port, "GET", "/api/label/4242/estimate?sentence=5&file=0")
    assert status == 200 and json.loads(body) == {"start_ms": 1500}
    status, _, body = request(port, "GET", "/api/label/4242/edition")
    edition = json.loads(body)
    assert "words" not in edition and edition["sentences"][0]["start"] == 0


def test_post_needs_json(port):
    status, _, _ = request(port, "POST", "/api/label/4242/start",
                           {"Content-Type": "text/plain"}, b'{"seed": 1}')
    assert status == 415


def test_label_list(port):
    status, _, body = request(port, "GET", "/api/label")
    listing = json.loads(body)
    assert status == 200
    assert listing["recordings"][0]["librivox_id"] == 4242
    assert listing["recordings"][0]["edition"] is True
