import json

import pytest

from libretto_tools import archive_check, fetch

IA = "croc_librivox"
NAME = "croc_01_64kb.mp3"
LV_URL = f"https://www.archive.org/download/{IA}/{NAME}"
MTIME, SIZE = 1469547928, 15581696  # 0x57978598, 0xedc200
ETAG = '"57978598-edc200"'
LM = "Tue, 26 Jul 2016 15:45:28 GMT"


def metadata(files=None) -> dict:
    return {
        "server": "dn1.us.archive.org", "d1": "dn1.us.archive.org", "dir": f"/0/items/{IA}",
        "workable_servers": ["dn1.us.archive.org"],
        "alternate_locations": {"servers": [{"server": "dn2.ca.archive.org", "dir": f"/0/items/{IA}"}],
                                "workable": [{"server": "dn2.ca.archive.org", "dir": f"/0/items/{IA}"}]},
        "metadata": {"identifier": IA, "publicdate": "2016-07-26 15:41:46"},
        "files": files if files is not None else [
            {"name": "croc_01_128kb.mp3", "source": "original", "mtime": "1469547717", "size": "31165633",
             "format": "128Kbps MP3"},
            {"name": NAME, "source": "derivative", "original": "croc_01_128kb.mp3", "mtime": str(MTIME),
             "size": str(SIZE), "format": "64Kbps MP3", "md5": "4a35"},
        ],
    }


def recording(tmp_path) -> None:
    folder = tmp_path / "recordings" / "11117"
    folder.mkdir(parents=True)
    (folder / "recording.json").write_text(json.dumps({
        "format": 1, "librivox_id": 11117, "ia_identifier": IA, "fetched_at": "2026-11-30T14:00:32Z",
        "files": [{"index": 0, "name": NAME, "url": LV_URL, "size": SIZE, "etag": ETAG, "last_modified": LM}],
    }))


class Heads:
    """Answers HEAD requests from a table; anything else is a 404. Records every request."""

    def __init__(self, table: dict[str, tuple[int, dict]], meta: dict | None = None):
        self.table = table
        self.meta = meta or metadata()
        self.requests: list[tuple[str, str, dict]] = []

    def request(self, method: str, url: str, headers: dict | None = None):
        self.requests.append((method, url, dict(headers or {})))
        if method == "GET" and url == f"https://archive.org/metadata/{IA}":
            return 200, {}, json.dumps(self.meta).encode()
        status, h = self.table.get(url, (404, {}))
        return status, h, b""


def file_headers(etag=ETAG, lm=LM, length=SIZE):
    return {"ETag": etag, "Last-Modified": lm, "Content-Length": str(length), "Accept-Ranges": "bytes"}


def table(dn2_etag=ETAG):
    return {
        LV_URL: (302, {"Location": f"https://archive.org/download/{IA}/{NAME}"}),
        f"https://archive.org/download/{IA}/{NAME}": (302, {"Location": f"https://dn1.us.archive.org/0/items/{IA}/{NAME}"}),
        f"https://dn1.us.archive.org/0/items/{IA}/{NAME}": (200, file_headers()),
        f"https://dn2.ca.archive.org/0/items/{IA}/{NAME}": (200, file_headers(etag=dn2_etag)),
    }


@pytest.fixture
def data(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    recording(tmp_path)
    return tmp_path


def test_parse_etag_reads_nginx_form():
    assert archive_check.parse_etag(ETAG) == {"strong": True, "mtime": MTIME, "size": SIZE}
    assert archive_check.parse_etag('W/"57978598-edc200"')["strong"] is False
    assert archive_check.parse_etag('"abc"') == {"strong": True, "mtime": None, "size": None}
    assert archive_check.parse_etag(None) is None


def test_servers_named_in_metadata_in_order_without_repeats():
    assert archive_check.servers_of(metadata()) == [("dn1.us.archive.org", f"/0/items/{IA}"),
                                                    ("dn2.ca.archive.org", f"/0/items/{IA}")]


def test_check_follows_redirects_asks_every_server_and_compares(data):
    heads = Heads(table())
    path = archive_check.check_recording(11117, client=heads, now="2026-11-30T19:00:00Z")
    assert path.parent == data / "validators" / "2026-11-30"
    assert path.name == "11117.190000Z.json"
    record = json.loads(path.read_text())
    assert record["format"] == 1 and record["ia_identifier"] == IA
    assert (data / "validators" / "2026-11-30" / record["metadata_path"]).exists()
    f = record["files"][0]
    assert [h["url"] for h in f["redirect"]["hops"]] == [
        LV_URL, f"https://archive.org/download/{IA}/{NAME}", f"https://dn1.us.archive.org/0/items/{IA}/{NAME}"]
    assert f["redirect"]["server"] == "dn1.us.archive.org"
    assert f["redirect"]["etag"] == ETAG and f["redirect"]["last_modified"] == LM
    assert f["redirect"]["length"] == SIZE
    assert [s["server"] for s in f["servers"]] == ["dn1.us.archive.org", "dn2.ca.archive.org"]
    assert f["metadata"] == {"size": SIZE, "mtime": MTIME, "source": "derivative", "original": "croc_01_128kb.mp3",
                             "md5": "4a35", "original_mtime": 1469547717}
    assert f["same_etag_on_all_servers"] is True
    assert f["same_as_recording"] is True
    assert f["etag_is_mtime_and_size"] is True
    assert record["summary"] == {"files": 1, "same_etag_on_all_servers": 1, "same_as_recording": 1,
                                 "etag_is_mtime_and_size": 1, "strong": 1, "servers_answering": 2}
    methods = {m for m, u, h in heads.requests if "metadata" not in u}
    assert methods == {"HEAD"}
    assert all(h["User-Agent"] == fetch.USER_AGENT for _, _, h in heads.requests)


@pytest.mark.parametrize("location", ["https://www.gutenberg.org/cache/epub/12/pg12.txt",
                                      "https://www.%67utenberg.org/x", "ftp://archive.org/x",
                                      f"http://dn1.us.archive.org/0/items/{IA}/{NAME}"])
def test_a_redirect_to_gutenberg_org_or_down_to_plain_http_is_not_followed(location):
    # fetch.Http refuses all of these (fetch.refusal); the Archive check follows its redirects by hand (#142).
    heads = Heads({LV_URL: (302, {"Location": location})})
    with pytest.raises(archive_check.CheckError, match="refused"):
        archive_check.follow(heads, LV_URL)
    assert [u for _, u, _ in heads.requests] == [LV_URL]


@pytest.mark.parametrize("url", ["https://www.gutenberg.org/x", "https://%67utenberg.org/x", "file:///etc/hostname"])
def test_the_head_client_never_asks_gutenberg_org_or_a_non_web_address(url, monkeypatch):
    import socket

    def no_connection(*args, **kwargs):
        raise AssertionError("a connection was opened")

    monkeypatch.setattr(socket, "create_connection", no_connection)
    with pytest.raises(fetch.RedirectRefused):
        archive_check.HeadClient(pause_s=0).request("HEAD", url)


def test_check_reports_a_difference_between_servers_and_with_the_first_fetch(data):
    other = '"5e000000-edc200"'
    heads = Heads(table(dn2_etag=other))
    record = json.loads(archive_check.check_recording(11117, client=heads, now="2026-11-30T19:00:00Z").read_text())
    f = record["files"][0]
    assert f["same_etag_on_all_servers"] is False
    assert f["same_as_recording"] is True  # the redirect target still sends the first ETag
    assert record["summary"]["same_etag_on_all_servers"] == 0


def test_check_falls_back_to_a_one_byte_range_when_head_is_refused(data):
    t = table()
    url = f"https://dn2.ca.archive.org/0/items/{IA}/{NAME}"
    t[url] = (405, {})

    class RangeHeads(Heads):
        def request(self, method, u, headers=None):
            if u == url and method == "GET" and (headers or {}).get("Range") == "bytes=0-0":
                self.requests.append((method, u, dict(headers or {})))
                h = file_headers()
                h["Content-Range"] = f"bytes 0-0/{SIZE}"
                h["Content-Length"] = "1"
                return 206, h, b"I"
            return super().request(method, u, headers)

    record = json.loads(archive_check.check_recording(11117, client=RangeHeads(t), now="2026-11-30T19:00:00Z").read_text())
    dn2 = record["files"][0]["servers"][1]
    assert dn2["method"] == "GET bytes=0-0" and dn2["status"] == 206
    assert dn2["length"] == SIZE and dn2["etag"] == ETAG


def test_derivative_ages_compare_each_64kb_file_with_its_original():
    files = metadata()["files"] + [
        {"name": "croc_02_128kb.mp3", "source": "original", "mtime": "1469547000"},
        {"name": "croc_02_64kb.mp3", "source": "derivative", "original": "croc_02_128kb.mp3",
         "mtime": str(1469547000 + 86400 * 400), "format": "64Kbps MP3"},
        {"name": "croc_02.ogg", "source": "derivative", "original": "croc_02_128kb.mp3", "mtime": "1", "format": "Ogg Vorbis"},
    ]
    ages = archive_check.derivative_ages(metadata(files))
    assert [a["name"] for a in ages] == [NAME, "croc_02_64kb.mp3"]
    assert ages[0]["seconds_after_original"] == MTIME - 1469547717
    assert ages[1]["seconds_after_original"] == 86400 * 400


def test_sample_is_seeded_and_leaves_out_what_it_is_told_to():
    ids = list(range(1, 101))
    a = archive_check.sample(ids, 30, seed="s", exclude={1, 2, 3})
    assert a == archive_check.sample(list(reversed(ids)), 30, seed="s", exclude={1, 2, 3})
    assert len(a) == 30 and not {1, 2, 3} & set(a)
    assert a != archive_check.sample(ids, 30, seed="t", exclude={1, 2, 3})
