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
STORE = b"LBCAT" + bytes(range(200))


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
            "catalogDate": "2026-11-30",
            "files": {p: {"size": len(d), "sha256": sha(d)} for p, d in files.items()}}


def apk(path, *, pack=PACK, recording=RECORDING, prepared=PREPARED, store=STORE, store_manifest=None, leave_out=()):
    entries = {
        "assets/pack/11117.edition-pack.json": pack,
        "assets/pack/recording.json": recording,
        "assets/catalog/prepared.json": prepared,
        "assets/catalog/all.lbcat": store,
        "assets/catalog/all.lbcat.json": json.dumps(store_manifest or {
            "kind": "libretto-catalog-store", "store_version": 1, "bytes": len(store), "sha256": sha(store),
            "catalog": {"catalog_date": "2026-11-30", "selection": "all", "recordings": 3}}).encode(),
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
    wrong = {"kind": "libretto-catalog-store", "bytes": len(STORE), "sha256": "00" * 32,
             "catalog": {"catalog_date": "2026-11-30", "recordings": 3}}
    with pytest.raises(ReleaseError, match="store"):
        rm.validate_data(apk(tmp_path / "c.apk", store_manifest=wrong), manifest())
    dated = {"kind": "libretto-catalog-store", "bytes": len(STORE), "sha256": sha(STORE),
             "catalog": {"catalog_date": "2026-12-01", "recordings": 3}}
    with pytest.raises(ReleaseError, match="date"):
        rm.validate_data(apk(tmp_path / "d.apk", store_manifest=dated), manifest())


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
