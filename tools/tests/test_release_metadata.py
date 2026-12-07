import hashlib
import json
import zipfile

import pytest

from libretto_tools import release_metadata as rm
from libretto_tools.release_metadata import ReleaseError

CERT = "5f384697c782acfaba9db54bca0149b1a7f59bfb9b21fcef70360b3c392fc5c7"
APP = "io.github.andrepaim.libretto"


def repo(tmp_path, name="0.1.0-alpha.5", code=5, floor=5, cert=CERT):
    (tmp_path / "gradle.properties").write_text(
        "org.gradle.jvmargs=-Xmx3g\n# The app's version.\n"
        f"librettoVersionName={name}\nlibrettoVersionCode={code}\n"
    )
    (tmp_path / "release").mkdir(exist_ok=True)
    (tmp_path / "release" / "release.json").write_text(json.dumps(
        {"applicationId": APP, "certificateSha256": cert, "minimumVersionCode": floor}))
    return tmp_path


def badging(name=APP, code=5, version="0.1.0-alpha.5", debuggable=False):
    text = (f"package: name='{name}' versionCode='{code}' versionName='{version}' platformBuildVersionName='16'\n"
            "sdkVersion:'29'\ntargetSdkVersion:'35'\napplication-label:'Libretto'\n")
    if debuggable:
        text += "application-debuggable\n"
    return text


def test_metadata_reads_the_version_and_the_pinned_identity(tmp_path):
    meta = rm.metadata(repo(tmp_path))
    assert meta == {"applicationId": APP, "versionName": "0.1.0-alpha.5", "versionCode": 5,
                    "tag": "v0.1.0-alpha.5", "certificateSha256": CERT}


def test_the_tag_must_equal_the_version(tmp_path):
    meta = rm.metadata(repo(tmp_path))
    rm.check_tag("v0.1.0-alpha.5", meta)
    for wrong in ("0.1.0-alpha.5", "v0.1.0-alpha.4", "v0.1.0-alpha.5 ", "v0.1.0"):
        with pytest.raises(ReleaseError, match="tag"):
            rm.check_tag(wrong, meta)


def test_a_version_below_the_floor_is_refused(tmp_path):
    # Alphas 1 to 4 were made by hand; their tags must never publish a release.
    with pytest.raises(ReleaseError, match="below"):
        rm.metadata(repo(tmp_path, name="0.1.0-alpha.4", code=4, floor=5))


@pytest.mark.parametrize("name", ["0.1", "v0.1.0", "0.1.0-", "0.1.0-alpha..5", "0.1.0 alpha"])
def test_a_malformed_version_is_refused(tmp_path, name):
    with pytest.raises(ReleaseError, match="version"):
        rm.metadata(repo(tmp_path, name=name))


def test_an_unpinned_or_malformed_certificate_is_refused(tmp_path):
    for cert in (None, "", "5f38", CERT.upper() + "00"):
        with pytest.raises(ReleaseError, match="certificate"):
            rm.metadata(repo(tmp_path, cert=cert))


def test_colons_and_upper_case_in_the_pinned_certificate_are_accepted(tmp_path):
    spaced = ":".join(CERT[i:i + 2] for i in range(0, 64, 2)).upper()
    assert rm.metadata(repo(tmp_path, cert=spaced))["certificateSha256"] == CERT


# Version codes against the codes of the earlier v* tags (the tagged commits' gradle.properties).

def git(root, *args):
    import subprocess
    subprocess.run(["git", "-C", str(root), *args], check=True, capture_output=True,
                   env={"GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@example.invalid", "GIT_COMMITTER_NAME": "t",
                        "GIT_COMMITTER_EMAIL": "t@example.invalid", "HOME": str(root), "PATH": "/usr/bin:/bin"})


def history(tmp_path, *releases):
    """A Git repository with one commit and tag per (name, code), in order; the last one is checked out."""
    git(tmp_path, "init", "-q")
    for name, code in releases:
        repo(tmp_path, name=name, code=code)
        git(tmp_path, "add", "-A")
        git(tmp_path, "commit", "-q", "-m", name)
        git(tmp_path, "tag", "-a", "v" + name, "-m", name)
    return tmp_path


def candidate(root, name, code):
    """The candidate release: a new commit with this version, not tagged yet unless tagged by the caller."""
    repo(root, name=name, code=code)
    git(root, "add", "-A")
    git(root, "commit", "-q", "-m", name)
    return root


def test_a_code_not_above_every_earlier_tags_is_refused(tmp_path):
    root = history(tmp_path, ("0.1.0-alpha.5", 5), ("0.1.0-alpha.6", 7))
    for name, code in (("0.1.0-alpha.7", 7), ("0.1.0-alpha.7", 6)):
        candidate(root, name, code)
        with pytest.raises(ReleaseError, match=r"v0\.1\.0-alpha\.6.*7"):
            rm.check_history(root, "v" + name, code)
    candidate(root, "0.1.0-alpha.7", 8)
    rm.check_history(root, "v0.1.0-alpha.7", 8)


def test_a_failed_tags_code_is_used_up_but_that_tag_can_run_again(tmp_path):
    # alpha.6 failed and published nothing; its tag stays, and so does its code.
    root = history(tmp_path, ("0.1.0-alpha.5", 5), ("0.1.0-alpha.6", 6))
    rm.check_history(root, "v0.1.0-alpha.6", 6)  # the rerun of the same tag
    candidate(root, "0.1.0-alpha.7", 6)
    with pytest.raises(ReleaseError, match="alpha.6"):
        rm.check_history(root, "v0.1.0-alpha.7", 6)


def test_tags_without_a_version_code_and_other_tags_are_ignored(tmp_path):
    root = history(tmp_path, ("0.1.0-alpha.5", 5))
    git(root, "tag", "build-data-2026-11-30")
    (root / "gradle.properties").write_text("org.gradle.jvmargs=-Xmx3g\n")
    git(root, "commit", "-q", "-am", "no version")
    git(root, "tag", "v0.0.1")
    candidate(root, "0.1.0-alpha.6", 6)
    rm.check_history(root, "v0.1.0-alpha.6", 6)


def test_the_command_line_checks_the_history_with_the_tag(tmp_path, capsys):
    root = history(tmp_path, ("0.1.0-alpha.5", 5), ("0.1.0-alpha.6", 6))
    candidate(root, "0.1.0-alpha.7", 6)
    assert rm.main(["--root", str(root), "--tag", "v0.1.0-alpha.7"]) == 1
    assert "alpha.6" in capsys.readouterr().err
    candidate(root, "0.1.0-alpha.7", 7)
    assert rm.main(["--root", str(root), "--tag", "v0.1.0-alpha.7"]) == 0


def test_without_git_history_the_check_fails_rather_than_passing(tmp_path):
    with pytest.raises(ReleaseError, match="tags"):
        rm.check_history(repo(tmp_path), "v0.1.0-alpha.5", 5)


def test_badging_must_match_and_not_be_debuggable(tmp_path):
    meta = rm.metadata(repo(tmp_path))
    rm.validate_badging(badging(), meta)
    with pytest.raises(ReleaseError, match="debuggable"):
        rm.validate_badging(badging(debuggable=True), meta)
    for wrong in (badging(name="other.app"), badging(code=4), badging(version="0.1.0-alpha.4"), "nothing"):
        with pytest.raises(ReleaseError, match="package"):
            rm.validate_badging(wrong, meta)


def test_the_certificate_must_be_the_one_pinned(tmp_path):
    meta = rm.metadata(repo(tmp_path))
    good = f"Verifies\nSigner #1 certificate DN: CN=Android Debug\nSigner #1 certificate SHA-256 digest: {CERT}\n"
    assert rm.validate_certificate(good, meta) == CERT
    other = good.replace(CERT, "ab" * 32)
    with pytest.raises(ReleaseError, match="certificate"):
        rm.validate_certificate(other, meta)
    two = good + f"Signer #2 certificate SHA-256 digest: {CERT}\n"
    with pytest.raises(ReleaseError, match="certificate"):
        rm.validate_certificate(two, meta)
    with pytest.raises(ReleaseError, match="certificate"):
        rm.validate_certificate("DOES NOT VERIFY\n", meta)


# The data a release must carry (release/build-data.json, libretto_tools.build_data).

PACK = b'{"format": "libretto-edition-pack"}'
RECORDING = b'{"id": 11117}'
PREPARED = b'{"kind": "libretto-catalog", "selection": "prepared"}'
STORE = b"LBCAT\0\0\x01" + bytes(range(200))  # CompactCatalog's magic, version 1


def header(**changes):
    """The catalog header core's CatalogJson.header writes into the store's manifest."""
    return dict({"format": 1, "kind": "libretto-catalog", "catalog_date": "2026-11-30", "copy_sha256": "c" * 64,
                 "downloads_read_at": "2026-11-30T12:00:00Z",
                 "tool": {"name": "libretto_tools.catalog_build", "version": "1"},
                 "selection": "all", "rights": {"rule": "none"}, "left_out": {"no_audio": 2, "rights": 0},
                 "recordings": 3}, **changes)


def sidecar(store=None, **changes):
    """The store's manifest as core's BundledStore.make writes it."""
    store = STORE if store is None else store
    return dict({"kind": "libretto-catalog-store", "store_version": 1, "bytes": len(store), "sha256": sha(store),
                 "catalog": header()}, **changes)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def manifest():
    files = {
        "recordings/11117/recording.json": RECORDING,
        "recordings/11117/pack/11117.edition-pack.json": PACK,
        "published/2026-11-30/prepared/catalog.json": PREPARED,
        "published/2026-11-30/one-file/catalog.json": b"{}",
    }
    return {"pack": "recordings/11117/pack/11117.edition-pack.json", "catalog": "published/2026-11-30",
            "catalogDate": "2026-11-30", "catalogStoreSha256": sha(STORE), "catalogRecordings": 3,
            "files": {p: {"size": len(d), "sha256": sha(d)} for p, d in files.items()}}


def apk(path, *, pack=PACK, recording=RECORDING, prepared=PREPARED, store=STORE, store_manifest=None, leave_out=()):
    entries = {
        "assets/pack/11117.edition-pack.json": pack,
        "assets/pack/recording.json": recording,
        "assets/catalog/prepared.json": prepared,
        "assets/catalog/all.lbcat": store,
        "assets/catalog/all.lbcat.json": json.dumps(store_manifest or sidecar(store)).encode(),
        "classes.dex": b"dex",
    }
    with zipfile.ZipFile(path, "w") as z:
        for name, data in entries.items():
            if name not in leave_out:
                z.writestr(name, data)
    return path


def test_an_apk_with_the_bundles_data_passes(tmp_path):
    summary = rm.validate_data(apk(tmp_path / "a.apk"), manifest())
    assert summary == {"pack": "11117.edition-pack.json", "packSha256": sha(PACK), "catalogDate": "2026-11-30",
                       "catalogStoreSha256": sha(STORE), "catalogRecordings": 3}


@pytest.mark.parametrize("missing", ["assets/pack/11117.edition-pack.json", "assets/pack/recording.json",
                                     "assets/catalog/prepared.json", "assets/catalog/all.lbcat",
                                     "assets/catalog/all.lbcat.json"])
def test_an_apk_missing_any_of_the_data_fails(tmp_path, missing):
    with pytest.raises(ReleaseError, match="carry"):
        rm.validate_data(apk(tmp_path / "a.apk", leave_out=[missing]), manifest())


def test_an_apk_with_other_data_fails(tmp_path):
    with pytest.raises(ReleaseError, match="pack"):
        rm.validate_data(apk(tmp_path / "a.apk", pack=PACK + b" "), manifest())
    with pytest.raises(ReleaseError, match="prepared"):
        rm.validate_data(apk(tmp_path / "b.apk", prepared=b"{}"), manifest())
    wrong = sidecar(sha256="00" * 32)
    with pytest.raises(ReleaseError, match="store"):
        rm.validate_data(apk(tmp_path / "c.apk", store_manifest=wrong), manifest())
    dated = sidecar(catalog=header(catalog_date="2026-12-01"))
    with pytest.raises(ReleaseError, match="date"):
        rm.validate_data(apk(tmp_path / "d.apk", store_manifest=dated), manifest())


def test_a_store_other_than_the_recorded_one_fails_even_with_a_matching_manifest(tmp_path):
    # Another catalog of the same date (a corrections change, an older build), consistent with its manifest.
    other = b"LBCAT\0\0\x01" + bytes(reversed(range(200)))
    store_manifest = sidecar(other)
    with pytest.raises(ReleaseError, match="catalogStoreSha256"):
        rm.validate_data(apk(tmp_path / "a.apk", store=other, store_manifest=store_manifest), manifest())


def _without(name):
    h = header()
    del h[name]
    return h


@pytest.mark.parametrize("change,message", [
    ({"kind": "something-else"}, "kind"),  # BundledStore.readManifest: not a store's manifest
    ({"store_version": 2}, "version"),  # CatalogKeeper.takeInStore: "this app reads version 1"
    ({"store_version": "1"}, "version"),
    ({"store_version": True}, "version"),
    ({"catalog": _without("selection")}, "selection"),  # CatalogJson.readHeader fails
    ({"catalog": _without("copy_sha256")}, "copy_sha256"),
    ({"catalog": _without("tool")}, "tool"),
    ({"catalog": _without("left_out")}, "left_out"),
    ({"catalog": _without("rights")}, "rights"),
    ({"catalog": header(tool={"name": "x"})}, "tool"),
    ({"catalog": header(left_out={"no_audio": "2", "rights": 0})}, "left_out"),
    ({"catalog": header(rights={"rule": "death-year", "term_years": "70"})}, "rights"),
    ({"catalog": header(selection="prepared")}, "selection"),  # the store carries the catalog of every recording
    ({"catalog": header(kind="libretto-catalog-index")}, "kind"),
    ({"catalog": header(recordings=3.0)}, "recordings"),
    ({"catalog": "x"}, "header"),
], ids=["kind", "store-version", "store-version-string", "store-version-bool", "no-selection", "no-copy-sha256",
        "no-tool", "no-left-out", "no-rights", "tool-without-version", "left-out-string", "term-string",
        "prepared-selection", "index-kind", "recordings-float", "header-not-object"])
def test_a_store_manifest_the_phone_refuses_fails_even_with_the_recorded_store(tmp_path, change, message):
    with pytest.raises(ReleaseError, match=message):
        rm.validate_data(apk(tmp_path / "a.apk", store_manifest=sidecar(**change)), manifest())


@pytest.mark.parametrize("store", [b"NOTCAT\0\x01" + bytes(200), b"LBCAT\0\0\x02" + bytes(200), b"LBC"])
def test_a_store_whose_bytes_are_not_a_catalog_store_of_its_manifests_version_fails(tmp_path, store):
    with pytest.raises(ReleaseError, match="version"):
        rm.validate_data(apk(tmp_path / "a.apk", store=store), dict(manifest(), catalogStoreSha256=sha(store)))


def test_a_store_with_another_number_of_recordings_fails(tmp_path):
    with pytest.raises(ReleaseError, match="recordings"):
        rm.validate_data(apk(tmp_path / "a.apk"), dict(manifest(), catalogRecordings=4))


def test_a_manifest_without_the_store_reference_fails(tmp_path):
    bare = manifest()
    del bare["catalogStoreSha256"]
    with pytest.raises(ReleaseError, match="catalogStoreSha256"):
        rm.validate_data(apk(tmp_path / "a.apk"), bare)


def test_an_empty_apk_fails(tmp_path):
    path = tmp_path / "empty.apk"
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("classes.dex", b"dex")
    with pytest.raises(ReleaseError, match="carry"):
        rm.validate_data(path, manifest())


def test_the_committed_release_files_are_valid():
    # The repository's own release/release.json and gradle.properties.
    meta = rm.metadata(rm.ROOT)
    assert meta["applicationId"] == APP
    assert meta["versionCode"] >= json.loads((rm.ROOT / "release" / "release.json").read_text())["minimumVersionCode"]
