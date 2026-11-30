import hashlib
import json
from urllib.parse import urlparse

import pytest

from libretto_tools import fetch
from support_fetch import AUDIO_1, AUDIO_2, FakeHttp, archive_response, librivox_response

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
    "gid,base",
    [
        (40745, "https://aleph.pglaf.org/4/0/7/4/40745/"),
        (12, "https://aleph.pglaf.org/1/12/"),
        (5, "https://aleph.pglaf.org/0/5/"),
    ],
)
def test_mirror_path_rule(gid, base):
    assert fetch.mirror_candidates(gid) == [f"{base}{gid}-0.txt", f"{base}{gid}.txt", f"{base}{gid}-8.txt"]


def test_fetch_text_falls_back_in_order_and_records_which(data):
    body = b"The Project Gutenberg EBook of The Crocodile\r\n"
    http = FakeHttp({"https://aleph.pglaf.org/1/12/12.txt": body})
    fetch.fetch_text(12, http=http)
    out = data / "texts" / "12"
    assert (out / "source.txt").read_bytes() == body
    meta = json.loads((out / "source.json").read_text())
    assert meta["format"] == 1
    assert meta["url"] == "https://aleph.pglaf.org/1/12/12.txt"
    assert meta["sha256"] == hashlib.sha256(body).hexdigest()
    assert meta["size"] == len(body)
    assert [u for u, _ in http.requests] == ["https://aleph.pglaf.org/1/12/12-0.txt", "https://aleph.pglaf.org/1/12/12.txt"]
    # cached: a second run makes no request
    http.requests.clear()
    fetch.fetch_text(12, http=http)
    assert http.requests == []


def test_fetch_text_fails_when_no_candidate_exists(data):
    with pytest.raises(fetch.FetchError):
        fetch.fetch_text(12, http=FakeHttp({}))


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
