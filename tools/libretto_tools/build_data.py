"""The build-data bundle: what a release build reads from data/, packed for the release workflow.

    python -m libretto_tools.build_data make --pack <pack> --catalog <published folder> --output-dir <dir> --tag <tag>
    python -m libretto_tools.build_data unpack --manifest release/build-data.json --archive <file> --dest <new dir>
        [--github-env <file>]
    python -m libretto_tools.build_data store --manifest release/build-data.json --apk <release APK built from it>

A useful build needs one prepared edition (`LIBRETTO_PACK`) and a published catalog
(`LIBRETTO_CATALOG`, docs/formats.md sections 5 and 15), and both live under data/, which is never
committed (app/README.md). `make` packs exactly what the app's build step reads, in the data layout
it expects, into one `.tar.gz`:

    recordings/<id>/recording.json                    copied beside the pack by bundlePack
    recordings/<id>/pack/<name>.edition-pack.json     LIBRETTO_PACK
    published/<date>/one-file/catalog.json            LIBRETTO_CATALOG: made into the phone's store
    published/<date>/prepared/catalog.json            LIBRETTO_CATALOG: copied as prepared.json

Before packing, `make` refuses a pack that fails the publication check (`pack_validate`, the same
check the catalog builder and the app make, so an unreviewed pack is refused) or that the prepared
catalog does not offer: its recording must be listed there with read-along, the same Archive item and
the same files in order. So a bundle never carries a book its catalog left out. It also refuses a
`recording.json` the phone could not download the book from: one it cannot read (RecordingList.parse
in the app: a partial fetch, no files, a file without an address, size or SHA-1) or whose files are
not the pack's, by name, size and SHA-1 in order.

The same inputs give the same bytes (sorted members, no times, owners or modes from the disk, gzip
without a name or time). It prints the manifest that is committed as `release/build-data.json`:
the release tag and asset name the bundle is uploaded under, its size and SHA-256, the two paths,
and each file's size and SHA-256. Nothing is written to data/ or the repository.

`store` records in the manifest the SHA-256 and recording count of the catalog store
(`assets/catalog/all.lbcat`) that a release build made from the bundle carries: the reference every
release APK's store is checked against (`release_metadata --build-data`). Run it after `make`, on a
release APK built from the bundle, and again whenever core's store format changes.

`unpack` first checks the manifest's two paths: the pack must be one of the listed files, in
recordings/<id>/pack/, and the catalog published/<catalogDate>, the folder of the two listed catalog
files, each a plain relative path without a control character. It then checks the archive's size
and SHA-256 against the committed manifest, refuses any member
that is not one of the listed regular files, writes them into a new folder, checks each file and
prints (and with `--github-env` appends) `LIBRETTO_PACK=...` and `LIBRETTO_CATALOG=...`. Anything
that does not verify fails, so a release build never goes on without its data.
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import re
import sys
import tarfile
import unicodedata
from pathlib import Path, PurePosixPath

from . import pack_validate

ROOT = Path(__file__).resolve().parents[2]
KIND = "libretto-build-data"
PACK_SUFFIX = ".edition-pack.json"


class BuildDataError(Exception):
    pass


def _digest(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def _control(text: str) -> bool:
    """Whether `text` holds a control character or a line or paragraph separator: what would break a line
    of $GITHUB_ENV, which `unpack` writes these names into."""
    return any(unicodedata.category(c) in ("Cc", "Zl", "Zp") for c in text)


def _sources(pack: Path, catalog: Path) -> tuple[dict[str, Path], str, str, str]:
    pack, catalog = pack.resolve(), catalog.resolve()
    for name in (pack.name, pack.parent.parent.name, catalog.name):
        if _control(name):
            raise BuildDataError(f"the name {name!r} holds a control character; rename it before bundling")
    if not pack.is_file() or not pack.name.endswith(PACK_SUFFIX):
        raise BuildDataError(f"the pack must be a *{PACK_SUFFIX} file: {pack}")
    if pack.parent.name != "pack":
        raise BuildDataError(f"the pack must sit in the data layout recordings/<id>/pack/: {pack}")
    recording_dir = pack.parent.parent
    recording = recording_dir / "recording.json"
    if not recording.is_file():
        raise BuildDataError(f"the pack's recording.json is missing: {recording}")
    one_file, prepared = catalog / "one-file" / "catalog.json", catalog / "prepared" / "catalog.json"
    if not one_file.is_file():
        raise BuildDataError(f"the catalog folder lacks one-file/catalog.json: {catalog}")
    if not prepared.is_file():
        raise BuildDataError(f"the catalog folder lacks prepared/catalog.json: {catalog}")
    _check_recording(recording, _check_pack(pack, prepared))
    rec = f"recordings/{recording_dir.name}"
    date = catalog.name
    files = {
        f"{rec}/recording.json": recording,
        f"{rec}/pack/{pack.name}": pack,
        f"published/{date}/one-file/catalog.json": one_file,
        f"published/{date}/prepared/catalog.json": prepared,
    }
    return files, f"{rec}/pack/{pack.name}", f"published/{date}", date


def _check_pack(pack: Path, prepared: Path) -> None:
    """The pack passes the publication check (pack_validate, as the app's validator) and the prepared
    catalog offers it: its recording with read-along, the same Archive item and the same files in order,
    as catalog_build requires before it offers read-along."""
    try:
        value = pack_validate.loads_pack(pack.read_bytes())
    except pack_validate.PackJsonError as error:
        raise BuildDataError(f"{pack.name} is not a valid prepared edition: not JSON ({error})") from None
    problems = pack_validate.validate_pack(value)
    if problems:
        raise BuildDataError(f"{pack.name} is not a valid prepared edition: {'; '.join(problems)}")
    recording = value["recording"]
    rid = recording["librivox_id"]
    if str(rid) != pack.parent.parent.name:
        raise BuildDataError(f"{pack.name} names recording {rid}, but sits in the folder of {pack.parent.parent.name}")
    try:
        listed = json.loads(prepared.read_text(encoding="utf-8"))
        entries = [r for r in listed.get("recordings", []) if isinstance(r, dict) and r.get("id") == rid]
    except (ValueError, AttributeError) as error:
        raise BuildDataError(f"the prepared catalog {prepared} cannot be read: {error}") from None
    if listed.get("selection") != "prepared":
        raise BuildDataError(f"{prepared} is not a catalog of the prepared recordings")
    if len(entries) != 1:
        raise BuildDataError(f"the prepared catalog does not list recording {rid}, the pack's")
    entry = entries[0]
    if (entry.get("offers") or {}).get("read_along") is not True:
        raise BuildDataError(f"the prepared catalog does not offer read-along for recording {rid}")
    names = [f.get("name") for f in entry.get("files") or [] if isinstance(f, dict)]
    if entry.get("ia_identifier") != recording["ia_identifier"] or names != [f["name"] for f in recording["files"]]:
        raise BuildDataError(f"the pack's files are not the prepared catalog's files for recording {rid}")
    return value


_SHA1 = re.compile(r"[0-9a-f]{40}")


def _text(value) -> str | None:
    """A string that is not blank, as the phone reads one (RecordingList's `text()`), else None."""
    return value if isinstance(value, str) and value.strip() else None


def _whole(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _check_recording(path: Path, pack: dict) -> None:
    """recording.json read as the phone reads it (RecordingList.parse in the app) and fitted to the pack
    as the phone fits it (core's Fit.recording): not a partial fetch, the pack's recording, and every
    file of the pack in order with its address, size and SHA-1. The phone takes the parts' addresses from
    this file only, so a list it refuses, or one that does not fit, leaves the prepared book without audio."""
    where = f"the pack's recording.json ({path})"
    try:
        root = json.loads(path.read_text(encoding="utf-8"))
    except (ValueError, UnicodeDecodeError) as error:
        raise BuildDataError(f"{where}: recording.json is not JSON ({error})") from None
    if not isinstance(root, dict):
        raise BuildDataError(f"{where}: recording.json is not a JSON object")
    if root.get("partial") is True:
        raise BuildDataError(f"{where}: recording.json lists a partial fetch, not the whole recording "
                             "(fetch the recording again without --first-file)")
    rid = root.get("librivox_id")
    rid = str(rid) if _whole(rid) else _text(rid)
    if rid is None:
        raise BuildDataError(f"{where}: recording.json is incomplete: it has no librivox_id")
    wanted = pack["recording"]
    if rid != str(wanted["librivox_id"]):
        raise BuildDataError(f"{where}: recording.json is of recording {rid}, the pack of {wanted['librivox_id']}")
    files = root.get("files")
    if not isinstance(files, list):
        raise BuildDataError(f"{where}: recording.json is incomplete: it has no list of files")
    if not files:
        raise BuildDataError(f"{where}: recording.json lists no audio files")
    listed = []
    for i, f in enumerate(files):
        if not isinstance(f, dict):
            raise BuildDataError(f"{where}: file {i} of recording.json is not an object")
        name = _text(f.get("name"))
        if name is None:
            raise BuildDataError(f"{where}: file {i} of recording.json has no name")
        url = _text(f.get("url"))
        if url is None or not url.startswith(("https://", "http://")):
            raise BuildDataError(f"{where}: {name} in recording.json has no web address")
        size = f.get("size")
        if not _whole(size) or size <= 0:
            raise BuildDataError(f"{where}: {name} in recording.json has no size")
        sha1 = _text(f.get("sha1"))
        sha1 = sha1.lower() if sha1 else None
        if sha1 is None or not _SHA1.fullmatch(sha1):
            raise BuildDataError(f"{where}: {name} in recording.json has no SHA-1")
        listed.append((name, size, sha1))
    expected = [(f["name"], f["size"], f["sha1"]) for f in wanted["files"]]
    if len(listed) != len(expected):
        raise BuildDataError(f"{where}: recording.json lists {len(listed)} files, the pack {len(expected)}")
    if listed != expected:
        differ = [listed[i][0] for i in range(len(listed)) if listed[i] != expected[i]]
        raise BuildDataError(f"{where}: recording.json's files are not the pack's (name, size and SHA-1, in "
                             f"order): {', '.join(differ)}")


def make(pack: Path, catalog: Path, output_dir: Path, tag: str) -> dict:
    files, pack_path, catalog_path, date = _sources(pack, catalog)
    asset = f"libretto-build-data-{date}.tar.gz"
    output_dir.mkdir(parents=True, exist_ok=True)
    archive = output_dir / asset
    listed = {}
    with archive.open("wb") as raw, gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0, compresslevel=9) as gz, \
            tarfile.open(fileobj=gz, mode="w", format=tarfile.USTAR_FORMAT) as tar:
        for name in sorted(files):
            source = files[name]
            info = tarfile.TarInfo(name)
            info.size = source.stat().st_size
            info.mtime, info.mode, info.uid, info.gid, info.uname, info.gname = 0, 0o644, 0, 0, "", ""
            with source.open("rb") as f:
                tar.addfile(info, f)
            listed[name] = {"size": info.size, "sha256": _digest(source)}
    return {"kind": KIND, "format": 1, "tag": tag, "asset": asset, "size": archive.stat().st_size,
            "sha256": _digest(archive), "pack": pack_path, "catalog": catalog_path, "catalogDate": date,
            "files": listed}


def _plain_relative(path) -> bool:
    """A relative POSIX path with no empty, `.` or `..` part, no backslash and no control character."""
    if not isinstance(path, str) or not path or path.startswith("/") or "\\" in path or _control(path):
        return False
    return all(part not in ("", ".", "..") for part in path.split("/"))


def _check_paths(manifest: dict) -> None:
    """The two paths `unpack` hands to the build name verified files of the bundle and nothing else: the
    pack is one of the listed files, in recordings/<id>/pack/, and the catalog is published/<catalogDate>,
    the folder of the two listed catalog files. Each is a plain relative path without a control character,
    so it can neither leave the unpacked folder nor add a line to $GITHUB_ENV."""
    expected = manifest["files"]
    pack, catalog, date = manifest.get("pack"), manifest.get("catalog"), manifest.get("catalogDate")
    for field, path in (("pack", pack), ("catalog", catalog)):
        if not _plain_relative(path):
            raise BuildDataError(f"the manifest's {field} {path!r} is not a plain relative path inside the bundle")
    parts = pack.split("/")
    if (pack not in expected or len(parts) != 4 or parts[0] != "recordings" or parts[2] != "pack"
            or not pack.endswith(PACK_SUFFIX)):
        raise BuildDataError(f"the manifest's pack {pack!r} is not a pack the bundle lists, "
                             f"recordings/<id>/pack/<name>{PACK_SUFFIX}")
    if (not isinstance(date, str) or catalog != f"published/{date}"
            or any(f"{catalog}/{shape}/catalog.json" not in expected for shape in ("one-file", "prepared"))):
        raise BuildDataError(f"the manifest's catalog {catalog!r} is not the folder of the catalog files the bundle "
                             "lists, published/<catalogDate>")


def unpack(manifest: dict, archive: Path, dest: Path) -> tuple[Path, Path]:
    _check_paths(manifest)
    if not archive.is_file():
        raise BuildDataError(f"the build-data archive is missing: {archive}")
    if archive.stat().st_size != manifest["size"]:
        raise BuildDataError(f"the build-data archive has size {archive.stat().st_size}, the manifest says {manifest['size']}")
    if _digest(archive) != manifest["sha256"]:
        raise BuildDataError("the build-data archive's SHA-256 does not match the manifest")
    if dest.exists() and any(dest.iterdir()):
        raise BuildDataError(f"the destination must be a new or empty folder: {dest}")
    expected = manifest["files"]
    dest.mkdir(parents=True, exist_ok=True)
    seen = set()
    with tarfile.open(archive, mode="r:gz") as tar:
        for member in tar:
            name = member.name
            parts = PurePosixPath(name).parts
            if name not in expected or name in seen or name.startswith("/") or ".." in parts:
                raise BuildDataError(f"the build-data archive holds an unexpected member: {name}")
            if not member.isfile():
                raise BuildDataError(f"the build-data archive's {name} is not a regular file")
            target = dest.joinpath(*parts)
            target.parent.mkdir(parents=True, exist_ok=True)
            source = tar.extractfile(member)
            h = hashlib.sha256()
            with target.open("wb") as out:
                while chunk := source.read(1 << 20):
                    h.update(chunk)
                    out.write(chunk)
            if member.size != expected[name]["size"] or h.hexdigest() != expected[name]["sha256"]:
                raise BuildDataError(f"the build-data archive's {name} does not match the manifest")
            seen.add(name)
    missing = sorted(set(expected) - seen)
    if missing:
        raise BuildDataError(f"the build-data archive is missing {', '.join(missing)}")
    return (dest / manifest["pack"]).resolve(), (dest / manifest["catalog"]).resolve()


STORE, STORE_MANIFEST = "assets/catalog/all.lbcat", "assets/catalog/all.lbcat.json"


def record_store(manifest_path: Path, apk: Path) -> dict:
    """Record in the manifest the SHA-256 and recording count of the catalog store a release build made
    from this bundle (core's BundledStore, run by bundleCatalog), the reference `release_metadata`
    checks every release APK's store against. The store depends only on the catalog it is made from and
    on core's store format, so the value changes only with the bundle or that format."""
    import zipfile

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if manifest.get("kind") != KIND:
        raise BuildDataError(f"{manifest_path} is not a build-data manifest")
    try:
        with zipfile.ZipFile(apk) as z:
            store = z.read(STORE)
            store_manifest = json.loads(z.read(STORE_MANIFEST))
    except (OSError, KeyError, ValueError, zipfile.BadZipFile) as error:
        raise BuildDataError(f"{apk} does not carry a catalog store and its manifest: {error}") from None
    from .release_metadata import store_problem

    digest = hashlib.sha256(store).hexdigest()
    problem = store_problem(store, store_manifest)
    if problem:
        raise BuildDataError(f"{apk}'s catalog store would be refused by the phone: {problem}")
    header = store_manifest["catalog"]
    if header.get("catalog_date") != manifest["catalogDate"]:
        raise BuildDataError(f"{apk}'s catalog has the date {header.get('catalog_date')}, the bundle {manifest['catalogDate']}")
    recordings = header.get("recordings")
    if not isinstance(recordings, int) or isinstance(recordings, bool) or recordings <= 0:
        raise BuildDataError(f"{apk}'s catalog store names no number of recordings")
    files = manifest.pop("files")
    manifest.update(catalogStoreSha256=digest, catalogRecordings=recordings, files=files)
    manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return manifest


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    m = commands.add_parser("make", help="pack the build data and print the manifest")
    m.add_argument("--pack", type=Path, required=True)
    m.add_argument("--catalog", type=Path, required=True)
    m.add_argument("--output-dir", type=Path, required=True)
    m.add_argument("--tag", required=True, help="the release tag the bundle will be uploaded under")
    u = commands.add_parser("unpack", help="verify the bundle against the manifest and unpack it")
    u.add_argument("--manifest", type=Path, required=True)
    u.add_argument("--archive", type=Path, required=True)
    u.add_argument("--dest", type=Path, required=True)
    u.add_argument("--github-env", type=Path, help="append the two variables to this file ($GITHUB_ENV)")
    s = commands.add_parser("store", help="record the catalog store a release build made from this bundle")
    s.add_argument("--manifest", type=Path, required=True, help="release/build-data.json, rewritten in place")
    s.add_argument("--apk", type=Path, required=True, help="a release APK built from the unpacked bundle")
    args = parser.parse_args(argv)
    try:
        if args.command == "make":
            print(json.dumps(make(args.pack, args.catalog, args.output_dir, args.tag), indent=2))
            return 0
        if args.command == "store":
            written = record_store(args.manifest, args.apk)
            print(f"catalogStoreSha256 {written['catalogStoreSha256']}, {written['catalogRecordings']} recordings")
            return 0
        manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
        if manifest.get("kind") != KIND:
            raise BuildDataError(f"{args.manifest} is not a build-data manifest")
        pack, catalog = unpack(manifest, args.archive, args.dest)
    except BuildDataError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    lines = f"LIBRETTO_PACK={pack}\nLIBRETTO_CATALOG={catalog}\n"
    if args.github_env:
        with args.github_env.open("a", encoding="utf-8") as env:
            env.write(lines)
    print(lines, end="")
    return 0


if __name__ == "__main__":
    sys.exit(main())
