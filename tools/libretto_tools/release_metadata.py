"""Check a release's identity before an APK is signed or published (docs/releases.md).

    python -m libretto_tools.release_metadata [--tag v<version>]
    python -m libretto_tools.release_metadata --tag v<version> --apk <apk> --build-tools <dir>
        [--build-data release/build-data.json] [--verify-signature]

The version is `librettoVersionName` and `librettoVersionCode` in `gradle.properties`; the tag must be
exactly `v` followed by the version name. `release/release.json` pins the application ID, the SHA-256
of the signing certificate every published alpha carries, and the lowest version code the pipeline
may publish (alphas 1 to 4 were made by hand and are never published by it). With `--tag`, the version
code must also be higher than the code in `gradle.properties` at every other `v*` tag of the
repository, failed releases' tags included; the same tag may run again.

Given an APK, it checks the package name, version name and code and that the APK is not debuggable
(`aapt dump badging`); with `--build-data`, that it carries the prepared edition and the catalog of
the build-data bundle the manifest names, and a catalog store whose SHA-256 is the one the manifest
records for that bundle, beside a store manifest the phone would accept (`store_problem`); with `--verify-signature`, that `apksigner` verifies it and
that it has exactly one signer, whose certificate is the one pinned. It prints the checked facts as
JSON, which the release workflow publishes as `build-info.json`.

Adapted from DistillPod's scripts/release_metadata.py at commit
8b204f715d3d175b49089420c0f31e17b79effee (GPL-3.0-only).
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
VERSION = re.compile(r"\d+\.\d+\.\d+(?:-[A-Za-z0-9]+(?:[.-][A-Za-z0-9]+)*)?")


class ReleaseError(Exception):
    pass


def properties(root: Path) -> dict[str, str]:
    values = {}
    for line in (root / "gradle.properties").read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip()
    return values


def fingerprint(value) -> str:
    """A SHA-256 fingerprint in lower case without colons, or a ReleaseError."""
    text = value.replace(":", "").lower() if isinstance(value, str) else ""
    if not re.fullmatch(r"[0-9a-f]{64}", text):
        raise ReleaseError("release/release.json must pin the signing certificate's SHA-256 (64 hex digits)")
    return text


def metadata(root: Path = ROOT) -> dict:
    values = properties(root)
    version = values.get("librettoVersionName", "")
    if not VERSION.fullmatch(version):
        raise ReleaseError(f"librettoVersionName {version!r} is not a version such as 0.1.0-alpha.5")
    try:
        code = int(values.get("librettoVersionCode", ""))
    except ValueError:
        raise ReleaseError("librettoVersionCode is not a number") from None
    if not 0 < code <= 2_100_000_000:
        raise ReleaseError("librettoVersionCode is out of Android's range")
    release = json.loads((root / "release" / "release.json").read_text(encoding="utf-8"))
    floor = release.get("minimumVersionCode")
    if not isinstance(floor, int) or code < floor:
        raise ReleaseError(f"version code {code} is below {floor}, the lowest the pipeline publishes (release/release.json)")
    application = release.get("applicationId")
    if not isinstance(application, str) or not application:
        raise ReleaseError("release/release.json has no applicationId")
    return {"applicationId": application, "versionName": version, "versionCode": code,
            "tag": "v" + version, "certificateSha256": fingerprint(release.get("certificateSha256"))}


def check_tag(tag: str, expected: dict) -> None:
    if tag != expected["tag"]:
        raise ReleaseError(f"the tag {tag!r} does not match gradle.properties, which gives {expected['tag']}")


def _git(root: Path, *args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["git", "-C", str(root), *args], capture_output=True, text=True)


def earlier_codes(root: Path, tag: str) -> dict[str, int]:
    """The version code in `gradle.properties` at every `v*` tag but `tag`, for the tags that have one.
    Every tag counts, a failed release's too: its code is used up (docs/releases.md, "The policy")."""
    listed = _git(root, "tag", "--list", "v*")
    if listed.returncode != 0:
        raise ReleaseError(f"cannot list the repository's tags to compare version codes: {listed.stderr.strip()}")
    codes = {}
    for other in listed.stdout.split():
        if other == tag:
            continue
        shown = _git(root, "show", f"refs/tags/{other}:gradle.properties")
        if shown.returncode != 0:
            continue
        for line in shown.stdout.splitlines():
            key, _, value = line.partition("=")
            if key.strip() == "librettoVersionCode" and value.strip().isdigit():
                codes[other] = int(value.strip())
    return codes


def check_history(root: Path, tag: str, code: int) -> None:
    """`code` must be higher than the code of every other `v*` tag. The same tag may run again."""
    codes = earlier_codes(root, tag)
    if codes:
        highest = max(codes, key=lambda t: (codes[t], t))
        if code <= codes[highest]:
            raise ReleaseError(f"version code {code} is not above {highest}'s {codes[highest]}: every release, "
                               "even after a failed tag, needs a new, higher librettoVersionCode")


def validate_badging(text: str, expected: dict) -> None:
    match = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", text, re.M)
    if not match or match.groups() != (expected["applicationId"], str(expected["versionCode"]), expected["versionName"]):
        raise ReleaseError("the APK's package name or version does not match the tagged source")
    if re.search(r"^application-debuggable(?:\s|$)", text, re.M):
        raise ReleaseError("a release APK must not be debuggable")


def validate_certificate(text: str, expected: dict) -> str:
    """The one signer's certificate SHA-256, if it is the pinned one."""
    if not re.search(r"^Verifies\s*$", text, re.M):
        raise ReleaseError("apksigner does not verify the APK's signature, so its certificate cannot be trusted")
    digests = [d.lower() for d in re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]+)", text)]
    if digests != [expected["certificateSha256"]]:
        raise ReleaseError(f"the APK's signing certificates {digests} are not exactly the pinned one, "
                           f"{expected['certificateSha256']} (release/release.json)")
    return digests[0]


def _read(apk: zipfile.ZipFile, name: str) -> bytes:
    try:
        return apk.read(name)
    except KeyError:
        raise ReleaseError(f"the APK does not carry {name}: a release must carry the build data") from None


STORE_KIND = "libretto-catalog-store"
STORE_MAGIC = b"LBCAT\0\0"  # core's CompactCatalog: these 7 bytes, then the store's version


def _whole(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def store_problem(store: bytes, store_manifest) -> str | None:
    """What makes the phone refuse this catalog store and its manifest, or None. The phone reads the
    manifest first (core's BundledStore.readManifest and CatalogJson.readHeader), refuses a store of a
    version other than its own (CatalogKeeper.takeInStore), then checks the store's size and SHA-256.
    The version is the store's own last magic byte, so a manifest naming another version than its store
    is refused here; the store's bytes are pinned by the build data's catalogStoreSha256."""
    if not isinstance(store_manifest, dict) or store_manifest.get("kind") != STORE_KIND:
        return f"the catalog store manifest's kind is not {STORE_KIND}"
    version = store_manifest.get("store_version")
    if len(store) < 8 or store[:7] != STORE_MAGIC:
        return "the catalog store does not begin as a catalog store of any version"
    if not _whole(version) or version != store[7]:
        return f"the catalog store manifest names store_version {version!r}, the store is version {store[7]}"
    if store_manifest.get("bytes") != len(store) or store_manifest.get("sha256") != hashlib.sha256(store).hexdigest():
        return "the catalog store does not match its manifest"
    header = store_manifest.get("catalog")
    if not isinstance(header, dict):
        return "the catalog store manifest has no catalog header"
    # The header as core's CatalogJson.header writes it and readHeader needs it; the bundled store is the
    # catalog of every recording, made from the one-file catalog.
    wanted = {"kind": "libretto-catalog", "selection": "all"}
    for name, value in wanted.items():
        if header.get(name) != value:
            return f"the catalog store's header has {name} {header.get(name)!r}, not {value!r}"
    for name in ("catalog_date", "copy_sha256", "downloads_read_at"):
        if not isinstance(header.get(name), str):
            return f"the catalog store's header has no {name}"
    tool, rights, left = header.get("tool"), header.get("rights"), header.get("left_out")
    if not (isinstance(tool, dict) and isinstance(tool.get("name"), str) and isinstance(tool.get("version"), str)):
        return "the catalog store's header has no tool name and version"
    if not (isinstance(rights, dict) and isinstance(rights.get("rule"), str)
            and all(rights.get(k) is None or _whole(rights.get(k)) for k in ("term_years", "year"))):
        return "the catalog store's header has no readable rights rule"
    if not (isinstance(left, dict) and _whole(left.get("no_audio")) and _whole(left.get("rights"))):
        return "the catalog store's header has no left_out counts"
    if not _whole(header.get("recordings")):
        return "the catalog store's header has no whole number of recordings"
    return None


def validate_data(apk_path: Path, manifest: dict) -> dict:
    """Check that the APK carries the pack and the catalogs of the build-data bundle `manifest` describes."""
    files = manifest["files"]
    pack = manifest["pack"]
    pack_name = pack.rsplit("/", 1)[-1]
    recording = pack.rsplit("/", 2)[0] + "/recording.json"
    prepared = manifest["catalog"] + "/prepared/catalog.json"
    with zipfile.ZipFile(apk_path) as apk:
        for asset, source, what in ((f"assets/pack/{pack_name}", pack, "pack"),
                                    ("assets/pack/recording.json", recording, "pack's recording.json"),
                                    ("assets/catalog/prepared.json", prepared, "prepared catalog")):
            if hashlib.sha256(_read(apk, asset)).hexdigest() != files[source]["sha256"]:
                raise ReleaseError(f"the APK's {what} ({asset}) is not the bundle's {source}")
        store = _read(apk, "assets/catalog/all.lbcat")
        try:
            store_manifest = json.loads(_read(apk, "assets/catalog/all.lbcat.json"))
        except ValueError:
            raise ReleaseError("the APK's catalog store manifest is not JSON") from None
    digest = hashlib.sha256(store).hexdigest()
    problem = store_problem(store, store_manifest)
    if problem:
        raise ReleaseError(f"the APK's catalog store would be refused by the phone: {problem}")
    catalog = store_manifest["catalog"]
    if catalog.get("catalog_date") != manifest["catalogDate"]:
        raise ReleaseError(f"the APK's catalog has the date {catalog.get('catalog_date')}, the bundle {manifest['catalogDate']}")
    # The reference from outside the APK: the store a release build made from this bundle (build_data store).
    expected = manifest.get("catalogStoreSha256")
    if not isinstance(expected, str) or len(expected) != 64:
        raise ReleaseError("the build-data manifest records no catalogStoreSha256; "
                           "record it with `python -m libretto_tools.build_data store` (docs/releases.md)")
    if digest != expected:
        raise ReleaseError(f"the APK's catalog store {digest} is not the one recorded for the bundle, "
                           f"catalogStoreSha256 {expected}")
    if catalog.get("recordings") != manifest.get("catalogRecordings"):
        raise ReleaseError(f"the APK's catalog store has {catalog.get('recordings')} recordings, "
                           f"the manifest records {manifest.get('catalogRecordings')}")
    return {"pack": pack_name, "packSha256": files[pack]["sha256"], "catalogDate": manifest["catalogDate"],
            "catalogStoreSha256": digest, "catalogRecordings": catalog.get("recordings")}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=ROOT, help="the repository (default: this one)")
    parser.add_argument("--tag")
    parser.add_argument("--apk", type=Path)
    parser.add_argument("--build-tools", type=Path, help="the Android build-tools folder with aapt and apksigner")
    parser.add_argument("--build-data", type=Path, help="the build-data manifest the APK's data must match")
    parser.add_argument("--verify-signature", action="store_true")
    args = parser.parse_args(argv)
    try:
        expected = metadata(args.root)
        if args.tag is not None:
            check_tag(args.tag, expected)
            check_history(args.root, args.tag, expected["versionCode"])
        result = dict(expected)
        if args.apk:
            if not args.build_tools:
                parser.error("--apk needs --build-tools")
            badging = subprocess.run([str(args.build_tools / "aapt"), "dump", "badging", str(args.apk)],
                                     check=True, capture_output=True, text=True).stdout
            validate_badging(badging, expected)
            data = args.apk.read_bytes()
            result.update(apk=args.apk.name, apkSize=len(data), apkSha256=hashlib.sha256(data).hexdigest())
            if args.build_data:
                result["buildData"] = validate_data(args.apk, json.loads(args.build_data.read_text(encoding="utf-8")))
            if args.verify_signature:
                certs = subprocess.run([str(args.build_tools / "apksigner"), "verify", "--verbose", "--print-certs", str(args.apk)],
                                       capture_output=True, text=True)
                validate_certificate(certs.stdout if certs.returncode == 0 else "", expected)
                result["signatureVerified"] = True
            else:
                del result["certificateSha256"]
    except ReleaseError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
