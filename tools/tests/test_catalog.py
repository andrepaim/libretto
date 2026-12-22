import hashlib
import json
from urllib.parse import parse_qs, urlparse

import pytest

from libretto_tools import catalog, fetch
from support_catalog import CatalogHttp, FakeResponse, book, person_id, section


@pytest.fixture
def data(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    monkeypatch.setattr(catalog.time, "sleep", lambda s: None)  # the pauses are tested on their own
    return tmp_path


def items(n):
    return [{"identifier": f"item{i}_librivox", "downloads": 1000 - i} for i in range(1, n + 1)]


def test_librivox_copy_pages_until_a_short_page_and_keeps_every_response(data):
    http = CatalogHttp([book(i) for i in range(1, 8)])
    folder = catalog.copy_librivox("2026-11-30", http=http, page_size=3)
    assert folder == data / "catalog" / "2026-11-30"
    urls = [u for u, _ in http.requests]
    offsets = [int(parse_qs(urlparse(u).query)["offset"][0]) for u in urls]
    assert offsets == [0, 3, 6]
    for url, headers in http.requests:
        q = parse_qs(urlparse(url).query)
        assert q["limit"] == ["3"] and q["extended"] == ["1"] and q["format"] == ["json"]
        assert q["coverart"] == ["1"]
        assert headers["User-Agent"] == fetch.USER_AGENT
    manifest = json.loads((folder / "manifest.json").read_text())
    assert manifest["format"] == 1
    assert manifest["date"] == "2026-11-30"
    assert manifest["user_agent"] == fetch.USER_AGENT
    part = manifest["librivox"]
    assert part["complete"] is True and part["page_size"] == 3 and part["records"] == 7
    assert [p["records"] for p in part["pages"]] == [3, 3, 1]
    for page in part["pages"]:
        body = (folder / page["path"]).read_bytes()
        assert hashlib.sha256(body).hexdigest() == page["sha256"]
        assert page["size"] == len(body)
        assert page["status"] == 200
        assert page["requested_at"].endswith("Z") and page["received_at"].endswith("Z")
        assert page["url"] in urls


def test_librivox_copy_ends_on_the_not_found_answer_after_a_full_page(data):
    http = CatalogHttp([book(i) for i in range(1, 7)])
    folder = catalog.copy_librivox("2026-11-30", http=http, page_size=3)
    pages = json.loads((folder / "manifest.json").read_text())["librivox"]["pages"]
    assert [p["status"] for p in pages] == [200, 200, 404]
    assert [p["records"] for p in pages] == [3, 3, 0]


def test_librivox_copy_never_asks_again_for_what_it_has(data):
    books = [book(i) for i in range(1, 8)]
    catalog.copy_librivox("2026-11-30", http=CatalogHttp(books), page_size=3)
    before = (data / "catalog" / "2026-11-30" / "manifest.json").read_bytes()
    again = CatalogHttp(books)
    catalog.copy_librivox("2026-11-30", http=again, page_size=3)
    assert again.requests == []
    assert (data / "catalog" / "2026-11-30" / "manifest.json").read_bytes() == before


def test_librivox_copy_resumes_after_a_failure_and_retries_a_busy_answer(data):
    books = [book(i) for i in range(1, 8)]
    third = catalog.librivox_page_url(6, 3)
    with pytest.raises(catalog.CatalogError):
        catalog.copy_librivox("2026-11-30", http=CatalogHttp(books, fail={third: 99}), page_size=3,
                              retries=2, backoff_s=0)
    manifest = json.loads((data / "catalog" / "2026-11-30" / "manifest.json").read_text())
    assert manifest["librivox"]["complete"] is False
    assert len(manifest["librivox"]["pages"]) == 2
    assert manifest["librivox"]["errors"][0]["status"] == 503
    again = CatalogHttp(books, fail={third: 1})
    catalog.copy_librivox("2026-11-30", http=again, page_size=3, retries=2, backoff_s=0)
    assert [u for u, _ in again.requests] == [third, third]
    manifest = json.loads((data / "catalog" / "2026-11-30" / "manifest.json").read_text())
    assert manifest["librivox"]["complete"] is True and manifest["librivox"]["records"] == 7


def test_librivox_copy_refuses_a_different_page_size_for_an_existing_copy(data):
    books = [book(i) for i in range(1, 8)]
    catalog.copy_librivox("2026-11-30", http=CatalogHttp(books), page_size=3)
    with pytest.raises(catalog.CatalogError, match="page size"):
        catalog.copy_librivox("2026-11-30", http=CatalogHttp(books), page_size=4)


def test_librivox_copy_refuses_more_than_500_a_request(data):
    with pytest.raises(catalog.CatalogError):
        catalog.copy_librivox("2026-11-30", http=CatalogHttp([]), page_size=501)


def test_download_counts_follow_the_cursor_and_are_dated(data):
    http = CatalogHttp([book(i) for i in range(1, 4)], items=items(5), scrape_count=2)
    catalog.copy_librivox("2026-11-30", http=http, page_size=10)
    http.requests.clear()
    catalog.copy_downloads("2026-11-30", http=http, count=2)
    urls = [u for u, _ in http.requests]
    assert len(urls) == 3
    first = parse_qs(urlparse(urls[0]).query)
    assert first["q"] == ["collection:librivoxaudio"]
    assert "downloads" in first["fields"][0] and "identifier" in first["fields"][0]
    assert "cursor" not in first
    assert parse_qs(urlparse(urls[1]).query)["cursor"] == ["2"]
    manifest = json.loads((data / "catalog" / "2026-11-30" / "manifest.json").read_text())
    part = manifest["archive"]
    assert part["complete"] is True and part["items"] == 5 and part["total"] == 5
    assert part["read_at"].endswith("Z")
    assert manifest["librivox"]["complete"] is True  # untouched
    again = CatalogHttp([], items=items(5))
    catalog.copy_downloads("2026-11-30", http=again, count=2)
    assert again.requests == []


def test_load_verifies_every_response_against_the_manifest(data):
    http = CatalogHttp([book(i) for i in range(1, 4)], items=items(3), scrape_count=10)
    folder = catalog.copy_librivox("2026-11-30", http=http, page_size=10)
    catalog.copy_downloads("2026-11-30", http=http)
    copy = catalog.load(folder)
    assert [r["id"] for r in copy.records] == [1, 2, 3]
    assert copy.downloads["item1_librivox"] == 999
    assert copy.manifest_sha256 == hashlib.sha256((folder / "manifest.json").read_bytes()).hexdigest()
    page = folder / json.loads((folder / "manifest.json").read_text())["librivox"]["pages"][0]["path"]
    page.write_bytes(page.read_bytes().replace(b"Book 1", b"Book X"))
    with pytest.raises(catalog.CatalogError, match="SHA-256"):
        catalog.load(folder)


def test_load_refuses_an_incomplete_copy(data):
    books = [book(i) for i in range(1, 8)]
    with pytest.raises(catalog.CatalogError):
        catalog.copy_librivox("2026-11-30", http=CatalogHttp(books, fail={catalog.librivox_page_url(3, 3): 9}),
                              page_size=3, retries=0, backoff_s=0)
    with pytest.raises(catalog.CatalogError, match="incomplete"):
        catalog.load(data / "catalog" / "2026-11-30")


def test_load_refuses_ids_out_of_order_or_twice(data):
    books = [book(1), book(3), book(2)]
    folder = catalog.copy_librivox("2026-11-30", http=CatalogHttp(books, items=[]), page_size=10)
    catalog.copy_downloads("2026-11-30", http=CatalogHttp([], items=[]))
    with pytest.raises(catalog.CatalogError, match="order"):
        catalog.load(folder)


def test_normalise_a_record():
    raw = book(7, "  The  Book ", authors=[("Anton", "Chekhov", "1860", "1904")],
               translators=[("Constance", "Garnett", "1861", "1946")], genres=("Short Stories", "Humor"),
               readers=("5", "5", "6"), secs=5400, ia="the_book_librivox")
    raw["sections"][2]["readers"].append({"reader_id": "5", "display_name": "Reader 5"})
    rec = catalog.normalise(raw)
    assert rec["id"] == 7
    assert rec["title"] == "The Book"
    assert rec["authors"] == [{"id": int(person_id(("Anton", "Chekhov"))), "first_name": "Anton", "last_name": "Chekhov",
                               "dob": "1860", "dod": "1904"}]
    assert rec["translators"][0]["last_name"] == "Garnett"
    assert rec["genres"] == ["Short Stories", "Humor"]
    assert rec["genre_ids"] == [0, 1]
    assert rec["seconds"] == 5400
    assert rec["ia_identifier"] == "the_book_librivox"
    assert rec["section_count"] == 3
    assert rec["readers"] == [{"id": 5, "name": "Reader 5", "sections": 3}, {"id": 6, "name": "Reader 6", "sections": 1}]
    assert rec["sections_without_reader"] == 0


def test_normalise_takes_the_archive_identifier_from_the_files_when_the_link_is_missing():
    raw = book(8, ia="x_librivox")
    raw["url_iarchive"] = ""
    assert catalog.normalise(raw)["ia_identifier"] == "x_librivox"
    raw["sections"] = []
    assert catalog.normalise(raw)["ia_identifier"] is None


def test_the_pause_falls_after_each_whole_answer_and_before_the_next_request(data):
    events = []

    class Logged(CatalogHttp):
        def open(self, url, headers=None):
            events.append("request")
            return super().open(url, headers)

    sleep = lambda s: events.append(("pause", s))
    http = Logged([book(i) for i in range(1, 8)], items=items(5), scrape_count=2)
    catalog.copy_librivox("2026-11-30", http=http, page_size=3, pause_s=4.0, sleep=sleep)
    assert events == ["request", ("pause", 4.0), "request", ("pause", 4.0), "request"]
    events.clear()
    catalog.copy_downloads("2026-11-30", http=http, count=2, pause_s=2.0, sleep=sleep)
    assert events == ["request", ("pause", 2.0), "request", ("pause", 2.0), "request"]


def test_the_two_parts_can_be_copied_at_the_same_time_without_losing_each_other(data):
    books = [book(i) for i in range(1, 8)]

    class Meanwhile(CatalogHttp):
        def open(self, url, headers=None):
            if len(self.requests) == 1:  # while the LibriVox copy is under way, the counts are read
                catalog.copy_downloads("2026-11-30", http=CatalogHttp([], items=items(3), scrape_count=10))
            return super().open(url, headers)

    catalog.copy_librivox("2026-11-30", http=Meanwhile(books), page_size=3)
    manifest = json.loads((data / "catalog" / "2026-11-30" / "manifest.json").read_text())
    assert manifest["librivox"]["complete"] and manifest["archive"]["complete"]
    assert catalog.load(data / "catalog" / "2026-11-30").downloads["item1_librivox"] == 999


def test_two_parts_saved_at_the_same_moment_are_both_kept(data, monkeypatch):
    """Two processes saving their part at once: both read the manifest before either writes it."""
    import threading

    folder = data / "catalog" / "2026-11-30"
    folder.mkdir(parents=True)
    together = threading.Barrier(2)
    read = catalog._read_manifest

    def read_then_wait(*args):
        manifest = read(*args)
        try:
            together.wait(timeout=2)  # a lock around the whole update makes the other side time out here
        except threading.BrokenBarrierError:
            pass
        return manifest

    monkeypatch.setattr(catalog, "_read_manifest", read_then_wait)
    errors = []

    def save(name, part):
        try:
            catalog._save_part(folder, "2026-11-30", name, part)
        except Exception as error:  # noqa: BLE001 - the test reports any failure of either side
            errors.append(error)

    sides = [threading.Thread(target=save, args=("librivox", {"complete": True, "pages": []})),
             threading.Thread(target=save, args=("archive", {"complete": True, "pages": []}))]
    for side in sides:
        side.start()
    for side in sides:
        side.join()
    manifest = json.loads((folder / "manifest.json").read_text())
    assert errors == []
    assert "librivox" in manifest and "archive" in manifest


class _ProxyNotFound(CatalogHttp):
    """Answers one page with a proxy's HTML 404 the first time it is asked for, then as the service does."""

    def __init__(self, books, offset):
        super().__init__(books)
        self.broken = f"offset={offset}"

    def open(self, url, headers=None):
        if self.broken and self.broken in url:
            self.broken = None
            self.requests.append((url, dict(headers or {})))
            return FakeResponse(404, b"<html><body><h1>404 Not Found</h1>nginx</body></html>")
        return super().open(url, headers)


def test_a_404_that_is_not_the_services_end_of_list_leaves_the_copy_to_be_resumed(data):
    books = [book(i) for i in range(1, 8)]
    http = _ProxyNotFound(books, offset=3)
    try:
        catalog.copy_librivox("2026-11-30", http=http, page_size=3, retries=0, sleep=lambda s: None)
    except catalog.CatalogError:
        pass  # stopping is fine; marking the copy complete is not
    manifest = json.loads((data / "catalog" / "2026-11-30" / "manifest.json").read_text())
    assert manifest["librivox"]["complete"] is False
    catalog.copy_librivox("2026-11-30", http=http, page_size=3)  # the retry
    manifest = json.loads((data / "catalog" / "2026-11-30" / "manifest.json").read_text())
    assert manifest["librivox"]["complete"] is True and manifest["librivox"]["records"] == 7


def test_a_foreign_404_is_retried_like_any_other_error(data):
    books = [book(i) for i in range(1, 8)]
    http = _ProxyNotFound(books, offset=3)
    catalog.copy_librivox("2026-11-30", http=http, page_size=3, retries=2, sleep=lambda s: None)
    part = json.loads((data / "catalog" / "2026-11-30" / "manifest.json").read_text())["librivox"]
    assert part["complete"] is True and part["records"] == 7
    assert [e["status"] for e in part["errors"]] == [404]
    assert [p["status"] for p in part["pages"]] == [200, 200, 200]


PROXY_404 = b"<html><body><h1>404 Not Found</h1>nginx</body></html>"


def _as_the_old_copy_left_it(folder, kept_pages, body=PROXY_404):
    """A copy marked complete by the code before the service's end-of-list check (#20): after
    `kept_pages` good pages, a 404 with `body` (by default a proxy's HTML page) ended the listing and the
    copy was marked complete."""
    manifest = json.loads((folder / "manifest.json").read_text())
    part = manifest["librivox"]
    pages = part["pages"][:kept_pages]
    path = f"librivox/offset-{kept_pages * part['page_size']:06d}.json"
    for page in part["pages"][kept_pages:]:
        (folder / page["path"]).unlink()
    (folder / path).write_bytes(body)
    pages.append(dict(pages[-1], status=404, size=len(body), sha256=hashlib.sha256(body).hexdigest(), records=0,
                      path=path))
    part.update(pages=pages, complete=True, records=sum(p["records"] for p in pages))
    (folder / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")


def test_a_copy_ended_by_a_foreign_404_before_the_check_is_neither_loaded_nor_left_short(data):
    books = [book(i) for i in range(1, 8)]
    folder = catalog.copy_librivox("2026-11-30", http=CatalogHttp(books), page_size=3)
    catalog.copy_downloads("2026-11-30", http=CatalogHttp(books, items(7)))
    _as_the_old_copy_left_it(folder, kept_pages=1)
    with pytest.raises(catalog.CatalogError, match="offset-000003.json.*not the catalog service's end of the list"):
        catalog.load(folder)  # before #134: 3 of the 7 recordings, as if the listing had ended there
    http = CatalogHttp(books)
    catalog.copy_librivox("2026-11-30", http=http, page_size=3)  # resumes at the bad page
    assert [int(parse_qs(urlparse(u).query)["offset"][0]) for u, _ in http.requests] == [3, 6]
    assert len(catalog.load(folder).records) == 7


def test_a_copy_ended_by_the_services_own_404_before_the_check_stays_complete(data):
    books = [book(i) for i in range(1, 7)]
    folder = catalog.copy_librivox("2026-11-30", http=CatalogHttp(books), page_size=3)
    catalog.copy_downloads("2026-11-30", http=CatalogHttp(books, items(6)))
    _as_the_old_copy_left_it(folder, kept_pages=2, body=b'{"error":"Audiobooks could not be found"}')
    assert len(catalog.load(folder).records) == 6
    http = CatalogHttp(books)
    catalog.copy_librivox("2026-11-30", http=http, page_size=3)
    assert http.requests == []


def test_a_non_200_answer_before_the_last_page_is_refused(data):
    books = [book(i) for i in range(1, 8)]
    folder = catalog.copy_librivox("2026-11-30", http=CatalogHttp(books), page_size=3)
    catalog.copy_downloads("2026-11-30", http=CatalogHttp(books, items(7)))
    manifest = json.loads((folder / "manifest.json").read_text())
    pages = manifest["librivox"]["pages"]
    body = b'{"error":"Audiobooks could not be found"}'
    (folder / pages[0]["path"]).write_bytes(body)
    pages[0].update(status=404, size=len(body), sha256=hashlib.sha256(body).hexdigest(), records=0)
    (folder / "manifest.json").write_text(json.dumps(manifest))
    with pytest.raises(catalog.CatalogError, match="offset-000000.json"):
        catalog.load(folder)
