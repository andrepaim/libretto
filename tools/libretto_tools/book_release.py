"""Stage one reviewed edition and merge it into the GitHub Releases read-along index."""
import argparse
import hashlib
import json
import re
from pathlib import Path

from .pack_validate import validate_pack

MAX_PACK = 32 * 1024 * 1024
MAX_INDEX = 512 * 1024


def entries(index: dict) -> dict:
    if not isinstance(index, dict) or index.get("format") != 1 or not isinstance(index.get("books"), list):
        raise ValueError("Unknown read-along index")
    result = {}
    for row in index["books"]:
        if not isinstance(row, dict) or set(row) != {"id", "size", "sha256"}:
            raise ValueError("Invalid read-along entry")
        key = row["id"]
        if (type(key) is not int or not 0 < key <= 2147483647 or key in result
                or type(row["size"]) is not int or not 0 < row["size"] <= MAX_PACK
                or not isinstance(row["sha256"], str) or not re.fullmatch("[a-f0-9]{64}", row["sha256"])):
            raise ValueError("Invalid or duplicate read-along entry")
        result[key] = row
    return result


def stage(source: Path, destination: Path, index: dict | None = None) -> Path:
    rows = entries(index) if index is not None else {}
    raw = source.read_bytes()
    pack = json.loads(raw)
    problems = validate_pack(pack)
    if problems:
        raise ValueError("Cannot release this edition: " + " ".join(problems))
    if not pack["text"].get("included"):
        raise ValueError("A downloadable pack needs its text")
    key = int(pack["recording"]["librivox_id"])
    digest = hashlib.sha256(raw).hexdigest()
    rows[key] = {"id": key, "size": len(raw), "sha256": digest}
    updated = {"format": 1, "books": [rows[k] for k in sorted(rows)]}
    entries(updated)
    data = (json.dumps(updated, separators=(",", ":")) + "\n").encode()
    if len(data) > MAX_INDEX:
        raise ValueError("Index too large")
    destination.mkdir(parents=True, exist_ok=True)
    asset = destination / f"{key}-{digest}.edition-pack.json"
    asset.write_bytes(raw)
    (destination / "index.json").write_bytes(data)
    return asset


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pack", type=Path)
    parser.add_argument("directory", type=Path)
    previous = parser.add_mutually_exclusive_group(required=True)
    previous.add_argument("--index", type=Path)
    previous.add_argument("--first", action="store_true")
    args = parser.parse_args()
    try:
        index = json.loads(args.index.read_bytes()) if args.index else None
        if args.index and index is None:
            raise ValueError("Missing index")
        print(stage(args.pack, args.directory, index))
    except (OSError, ValueError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
