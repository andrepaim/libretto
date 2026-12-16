"""Stage one edition and merge it into the GitHub Releases read-along index."""
import argparse
import hashlib
import json
import re
from pathlib import Path

from .pack import NO_REVIEW, validate_pack

MAX_PACK = 32 * 1024 * 1024
MAX_INDEX = 512 * 1024


def entries(index: dict) -> tuple[dict, dict]:
    if not isinstance(index, dict) or index.get("format") != 1 or not isinstance(index.get("books"), list):
        raise ValueError("Unknown read-along index")
    previews = index.get("previews", [])
    if not isinstance(previews, list):
        raise ValueError("Invalid preview list")
    books, previews = _rows(index["books"]), _rows(previews)
    if books.keys() & previews.keys():
        raise ValueError("Recording listed as both reviewed and preview")
    return books, previews


def _rows(rows: list) -> dict:
    result = {}
    for row in rows:
        if not isinstance(row, dict) or set(row) != {"id", "size", "sha256"}:
            raise ValueError("Invalid read-along entry")
        key = row["id"]
        if (type(key) is not int or not 0 < key <= 2147483647 or key in result
                or type(row["size"]) is not int or not 0 < row["size"] <= MAX_PACK
                or not isinstance(row["sha256"], str) or not re.fullmatch("[a-f0-9]{64}", row["sha256"])):
            raise ValueError("Invalid or duplicate read-along entry")
        result[key] = row
    return result


def stage(source: Path, destination: Path, index: dict | None = None, *, preview: bool = False) -> Path:
    books, previews = entries(index) if index is not None else ({}, {})
    raw = source.read_bytes()
    pack = json.loads(raw)
    problems = validate_pack(pack, allow_unreviewed=preview)
    if problems:
        raise ValueError("Cannot release this edition: " + " ".join(problems))
    if not pack["text"].get("included"):
        raise ValueError("A downloadable pack needs its text")
    key = int(pack["recording"]["librivox_id"])
    if preview:
        review = pack["review"]
        if (review["reviewed"] or review["problems"] != [NO_REVIEW]
                or any(review.get(k) is not None for k in
                       ("checklist", "minutes", "reviewed_at", "record_sha256", "verdict"))
                or review["restored"] or review["refused_skips"]):
            raise ValueError("A listening preview must have no review record or matching problems")
        files = pack["timing"]["files"]
        if (len(files) != len(pack["recording"]["files"])
                or any(f["state"] != "matched" or not f["sentences"] or f["skips"] for f in files)):
            raise ValueError("Previews need every part matched, with no skips")
        if key in books:
            raise ValueError("Cannot replace a reviewed edition with a preview")
    else:
        previews.pop(key, None)
    rows = previews if preview else books
    digest = hashlib.sha256(raw).hexdigest()
    rows[key] = {"id": key, "size": len(raw), "sha256": digest}
    updated = {"format": 1, "books": [books[k] for k in sorted(books)]}
    if previews:
        updated["previews"] = [previews[k] for k in sorted(previews)]
    entries(updated)
    data = (json.dumps(updated, separators=(",", ":")) + "\n").encode()
    if len(data) > MAX_INDEX:
        raise ValueError("Index too large")
    destination.mkdir(parents=True, exist_ok=True)
    suffix = ".preview" if preview else ""
    asset = destination / f"{key}-{digest}{suffix}.edition-pack.json"
    asset.write_bytes(raw)
    (destination / "index.json").write_bytes(data)
    return asset


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", type=Path)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--preview", action="store_true", help="publish a matched listening preview without a review")
    previous = parser.add_mutually_exclusive_group(required=True)
    previous.add_argument("--index", type=Path)
    previous.add_argument("--first", action="store_true")
    args = parser.parse_args()
    try:
        index = json.loads(args.index.read_bytes()) if args.index else None
        if args.index and index is None:
            raise ValueError("Missing index")
        print(stage(args.pack, args.directory, index, preview=args.preview))
    except (OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
