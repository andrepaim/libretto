from libretto_tools.covers import index


def test_only_catalog_recordings_with_archive_art_in_id_order():
    books = [
        {"id": "10", "coverart_jpg": " http://www.archive.org/download//a/file name.jpg "},
        {"id": "2", "coverart_jpg": "https://archive.org/download/b/ok%20name.jpg"},
        {"id": "3", "coverart_jpg": "https://archive.org/download/c/not-listed.jpg"},
        {"id": "4", "coverart_jpg": "https://archive.org.example.com/download/oops.jpg"},
        {"id": "5", "coverart_thumbnail": "https://archive.org/download/c/small.jpg"},
        {"id": "6"},
    ]
    assert index(books, {2, 4, 5, 6, 10}) == (
        "2\tb/ok%20name.jpg\n"
        "5\tc/small.jpg\n"
        "10\ta/file%20name.jpg\n"
    )


def test_normalizes_archive_mirrors_and_rejects_unsafe_urls():
    from libretto_tools.covers import download_path
    assert download_path("https://ia601403.us.archive.org/4/items/a/b.jpg") == "a/b.jpg"
    for address in ("https://evil.test/a/b.jpg", "http://user@archive.org/download/a/b.jpg",
                    "https://archive.org/download/a/../b.jpg", "https://archive.org/details/a/b.jpg",
                    "ftp://archive.org/download/a/b.jpg", "https://[broken", None):
        assert download_path(address) is None


def test_shipped_table_is_sorted_unique_and_has_the_bundled_recording():
    from pathlib import Path
    table = Path(__file__).resolve().parents[2] / "app/src/main/assets/covers.tsv"
    rows = [row.split("\t") for row in table.read_text().splitlines()]
    ids = [int(key) for key, _ in rows]
    assert ids == sorted(set(ids))
    assert all("/" in path and not path.startswith("/") and ":" not in path for _, path in rows)
    assert dict(rows)["11117"] == "crocodile_1607_librivox/thecrocodile_1607.jpg"
