"""Create the APK's recording ID → Internet Archive download path table from LibriVox pages."""
import argparse
import json
import re
from pathlib import Path
from urllib.parse import quote, urlsplit


def download_path(address: str | None) -> str | None:
    try:
        url = urlsplit((address or "").strip())
    except ValueError:
        return None
    if url.scheme not in {"http", "https"} or not re.fullmatch(r"([a-z0-9-]+\.)*archive\.org", url.netloc):
        return None
    # Older records sometimes point at a specific Archive mirror's /N/items/ directory.
    match = re.fullmatch(r"/(?:download|\d+/items)/+([^/]+/.+)", url.path)
    if not match or any(part in {"", ".", ".."} for part in match[1].split("/")):
        return None
    return quote(match[1], safe="/%")


def index(books, ids: set[int]) -> str:
    paths = {}
    for book in books:
        key = int(book["id"])
        if key in ids:
            path = download_path(book.get("coverart_jpg")) or download_path(book.get("coverart_thumbnail"))
            if path:
                paths[key] = path
    return "".join(f"{key}\t{paths[key]}\n" for key in sorted(paths))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pages", type=Path, help="catalog/<date>/librivox directory")
    parser.add_argument("catalog", type=Path, help="published/<date>/one-file/catalog.json")
    args = parser.parse_args()
    ids = {book["id"] for book in json.loads(args.catalog.read_bytes())["recordings"]}
    books = (book for page in sorted(args.pages.glob("offset-*.json"))
             for book in json.loads(page.read_bytes())["books"])
    table = index(books, ids)
    if not table:
        parser.error("No covers found. Use a LibriVox snapshot with coverart=1.")
    target = Path(__file__).resolve().parents[2] / "app/src/main/assets/covers.tsv"
    target.write_text(table, encoding="utf-8")
    print(f"{len(table.splitlines())} covers for {len(ids)} recordings in {target}")
