"""Publish one verified Faust I preview. Never replace an existing edition of this recording."""

import hashlib
import json
import subprocess
from pathlib import Path

from libretto_tools import book_release

REPO = "github.com/andrepaim/libretto"
TAG = "read-along-v1"
FILENAME = Path("data/855.edition-pack.json")
NAME = (
    "855-"
    + hashlib.sha256(FILENAME.read_bytes()).hexdigest()
    + ".preview.edition-pack.json"
)


def gh(operation, *args):
    return subprocess.run(
        ["gh", "release", operation, TAG, "--repo", REPO, *args],
        check=True,
        stdout=subprocess.PIPE,
    ).stdout


def check(folder, index=None):
    data = FILENAME.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    if NAME != f"855-{digest}.preview.edition-pack.json":
        raise ValueError("Faust I does not match its expected content hash.")
    p = json.loads(data)
    if (
        p["recording"]["librivox_id"] != 855
        or p["text"]["gutenberg_id"] != 14591
        or len(p["recording"]["files"]) != 8
        or p["text"]["included_sha256"]
        != "81388877b98d405a49ae9afc2035dd22237a806d3ddad3829f64b79853a628b6"
        or len(p["highlights"]) != 17
        or len(p["text"]["chapters"]) != 28
    ):
        raise ValueError("Unexpected recording or text.")
    src = folder / "input.json"
    src.write_bytes(data)
    result = book_release.stage(src, folder, index, preview=True)
    if result.name != NAME:
        raise ValueError("Wrong recording identifier.")
    print(
        "Verified Faust I, 8 audio files,",
        len(p["text"]["chapters"]),
        "sections,",
        len(p["highlights"]),
        "notable passages. Preview SHA-256",
        digest,
    )
    return result


def publish(folder, run=gh):
    def download(name):
        return run("download", "--pattern", name, "--output", "-")

    old = download("index.json")
    if len(old) > book_release.MAX_INDEX:
        raise ValueError("Unexpected index size.")
    index = json.loads(old)
    books, previews = book_release.entries(index)
    if not books and not previews or set(index) - {"books", "previews", "format"}:
        raise ValueError("Unexpected release index. Stopping.")
    asset = check(folder, index)
    staged = folder / "index.json"
    updated = staged.read_bytes()
    if (
        855 in previews
        and previews[855] != book_release.entries(json.loads(updated))[1][855]
    ):
        raise ValueError("A different Faust I preview is already live. Stopping.")
    assets = json.loads(run("view", "--json", "assets"))["assets"]
    if not any(a["name"] == NAME for a in assets):
        if 855 in previews:
            raise ValueError(
                "Faust I is already listed but its asset is missing. Check the release."
            )
        run("upload", str(asset))
    if download(NAME) != asset.read_bytes():
        raise ValueError("Uploaded edition did not verify. Index unchanged.")
    if download("index.json") != old:
        raise ValueError("Index changed during staging. Re-run against the new index.")
    if 855 in previews:
        print("This preview is already published.")
        return
    backup = folder / "previous" / "index.json"
    backup.parent.mkdir(exist_ok=True)
    backup.write_bytes(old)
    print("Previous verified index saved to", backup, flush=True)
    run("upload", str(staged), "--clobber")
    if download("index.json") != updated:
        raise ValueError(
            "Could not verify the live index. Inspect the release before retrying."
        )
    print(
        "Published and verified. On Libretto Home tap Refresh, then Faust I → Download complete book."
    )


if __name__ == "__main__":
    folder = Path("data/stage")
    folder.mkdir(exist_ok=True)
    publish(folder)
