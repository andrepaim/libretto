import hashlib
import io
import json
import tarfile

import pytest

from libretto_tools import build_data
from libretto_tools.build_data import BuildDataError
from support_catalog_build import pack_for

IA = "item11117_librivox"
NAMES = ["part_01_64kb.mp3", "part_02_64kb.mp3", "part_03_64kb.mp3"]


def prepared_catalog(recordings):
    return json.dumps({"kind": "libretto-catalog", "selection": "prepared", "recordings": recordings})


def prepared_entry(id=11117, ia=IA, names=NAMES, read_along=True):
    return {"id": id, "ia_identifier": ia, "files": [{"name": n} for n in names],
            "offers": {"read_along": read_along, "transcript": False, "text": False}}


def usable_recording(pack: dict, **changes) -> dict:
    """A recording.json the phone can download from (RecordingList.parse) that fits `pack`: every file of
    the pack, in order, with its address, size and SHA-1."""
    files = [{"index": i, "name": f["name"], "url": f"https://www.archive.org/download/{IA}/{f['name']}",
              "size": f["size"], "sha1": f["sha1"]} for i, f in enumerate(pack["recording"]["files"])]
    return dict({"format": 1, "librivox_id": 11117, "ia_identifier": IA, "partial": False, "files": files}, **changes)


def data_dir(root):
    """A made-up data/ layout: one valid pack with its recording.json, one published catalog folder whose
    prepared catalog lists that recording."""
    rec = root / "recordings" / "11117"
    (rec / "pack").mkdir(parents=True)
    pack = pack_for(11117, IA, NAMES)
    (rec / "recording.json").write_text(json.dumps(usable_recording(pack)))
    (rec / "pack" / "11117.edition-pack.json").write_text(json.dumps(pack))
    (rec / "audio").mkdir()
    (rec / "audio" / "part1.mp3").write_bytes(b"not taken")
    pub = root / "published" / "2026-11-30"
    (pub / "one-file").mkdir(parents=True)
    (pub / "prepared").mkdir()
    (pub / "split").mkdir()
    (pub / "one-file" / "catalog.json").write_text('{"kind": "libretto-catalog", "selection": "all"}' + " " * 5000)
    (pub / "prepared" / "catalog.json").write_text(prepared_catalog([prepared_entry()]))
    (pub / "split" / "index.json").write_text("{}")
    (pub / "report.json").write_text("{}")
    return rec / "pack" / "11117.edition-pack.json", pub


def make(tmp_path, out="out"):
    pack, catalog = data_dir(tmp_path / "data") if not (tmp_path / "data").exists() else (
        tmp_path / "data/recordings/11117/pack/11117.edition-pack.json", tmp_path / "data/published/2026-11-30")
    return build_data.make(pack, catalog, tmp_path / out, tag="build-data-2026-11-30")


def test_the_bundle_holds_exactly_what_the_build_reads(tmp_path):
    manifest = make(tmp_path)
    archive = tmp_path / "out" / manifest["asset"]
    assert manifest["asset"] == "libretto-build-data-2026-11-30.tar.gz"
    assert manifest["tag"] == "build-data-2026-11-30"
    assert manifest["size"] == archive.stat().st_size
    assert manifest["sha256"] == hashlib.sha256(archive.read_bytes()).hexdigest()
    assert manifest["pack"] == "recordings/11117/pack/11117.edition-pack.json"
    assert manifest["catalog"] == "published/2026-11-30"
    assert manifest["catalogDate"] == "2026-11-30"
    with tarfile.open(archive) as tar:
        names = tar.getnames()
        for member in tar.getmembers():
            assert member.isfile() and member.mtime == 0 and member.uid == 0 and member.uname == ""
    assert names == sorted(manifest["files"]) == [
        "published/2026-11-30/one-file/catalog.json",
        "published/2026-11-30/prepared/catalog.json",
        "recordings/11117/pack/11117.edition-pack.json",
        "recordings/11117/recording.json",
    ]


def test_the_bundle_is_the_same_bytes_every_time(tmp_path):
    first = make(tmp_path, "one")
    (tmp_path / "data/recordings/11117/recording.json").touch()  # a new mtime changes nothing
    second = make(tmp_path, "two")
    assert first == second
    assert (tmp_path / "one" / first["asset"]).read_bytes() == (tmp_path / "two" / second["asset"]).read_bytes()


def test_a_pack_outside_the_data_layout_or_an_incomplete_catalog_is_refused(tmp_path):
    pack, catalog = data_dir(tmp_path / "data")
    (pack.parent.parent / "recording.json").unlink()
    with pytest.raises(BuildDataError, match="recording.json"):
        build_data.make(pack, catalog, tmp_path / "out", tag="t")
    pack2, _ = data_dir(tmp_path / "data2")
    (catalog / "prepared" / "catalog.json").unlink()
    with pytest.raises(BuildDataError, match="prepared"):
        build_data.make(pack2, catalog, tmp_path / "out", tag="t")
    with pytest.raises(BuildDataError, match="edition-pack"):
        build_data.make(pack2.parent.parent / "recording.json", tmp_path / "data2/published/2026-11-30", tmp_path / "out", tag="t")


def test_unpack_verifies_and_gives_the_two_paths(tmp_path):
    manifest = make(tmp_path)
    pack, catalog = build_data.unpack(manifest, tmp_path / "out" / manifest["asset"], tmp_path / "unpacked")
    assert pack == (tmp_path / "unpacked/recordings/11117/pack/11117.edition-pack.json").resolve()
    assert catalog == (tmp_path / "unpacked/published/2026-11-30").resolve()
    assert json.loads((pack.parent.parent / "recording.json").read_text())["librivox_id"] == 11117
    assert (catalog / "prepared/catalog.json").is_file()


def test_unpack_refuses_an_archive_that_does_not_match(tmp_path):
    manifest = make(tmp_path)
    archive = tmp_path / "out" / manifest["asset"]
    with pytest.raises(BuildDataError, match="size"):
        build_data.unpack(dict(manifest, size=manifest["size"] + 1), archive, tmp_path / "u1")
    with pytest.raises(BuildDataError, match="SHA-256"):
        build_data.unpack(dict(manifest, sha256="0" * 64), archive, tmp_path / "u2")
    with pytest.raises(BuildDataError, match="missing"):
        build_data.unpack(manifest, tmp_path / "out" / "nothing.tar.gz", tmp_path / "u3")
    assert not (tmp_path / "u1").exists() and not (tmp_path / "u2").exists()


def tar_of(entries):
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w:gz") as tar:
        for name, data, kind in entries:
            info = tarfile.TarInfo(name)
            if kind == "link":
                info.type, info.linkname = tarfile.SYMTYPE, "/etc/passwd"
                tar.addfile(info)
            else:
                info.size = len(data)
                tar.addfile(info, io.BytesIO(data))
    return buffer.getvalue()


@pytest.mark.parametrize("entries,message", [
    ([("../escape.json", b"x", "file")], "unexpected"),
    ([("recordings/11117/recording.json", b"", "link")], "regular file"),
    ([("recordings/11117/recording.json", b"other", "file")], "unexpected|does not match|missing"),
])
def test_unpack_refuses_an_archive_whose_members_are_not_the_listed_files(tmp_path, entries, message):
    data = tar_of(entries)
    archive = tmp_path / "bad.tar.gz"
    archive.write_bytes(data)
    listed = {name: {"size": 13, "sha256": hashlib.sha256(b'{"id": 11117}').hexdigest()} for name in (
        "recordings/11117/recording.json", "recordings/11117/pack/11117.edition-pack.json",
        "published/2026-11-30/one-file/catalog.json", "published/2026-11-30/prepared/catalog.json")}
    manifest = {"size": len(data), "sha256": hashlib.sha256(data).hexdigest(),
                "pack": "recordings/11117/pack/11117.edition-pack.json", "catalog": "published/2026-11-30",
                "catalogDate": "2026-11-30", "files": listed}
    with pytest.raises(BuildDataError, match=message):
        build_data.unpack(manifest, archive, tmp_path / "u")


def test_unpack_wants_a_new_folder(tmp_path):
    manifest = make(tmp_path)
    (tmp_path / "busy").mkdir()
    (tmp_path / "busy" / "x").write_text("")
    with pytest.raises(BuildDataError, match="empty"):
        build_data.unpack(manifest, tmp_path / "out" / manifest["asset"], tmp_path / "busy")


def test_the_command_line_makes_then_unpacks_into_the_github_env_file(tmp_path, capsys):
    pack, catalog = data_dir(tmp_path / "data")
    assert build_data.main(["make", "--pack", str(pack), "--catalog", str(catalog), "--output-dir", str(tmp_path / "out"),
                            "--tag", "build-data-2026-11-30"]) == 0
    manifest = json.loads(capsys.readouterr().out)
    (tmp_path / "manifest.json").write_text(json.dumps(manifest))
    env = tmp_path / "github_env"
    assert build_data.main(["unpack", "--manifest", str(tmp_path / "manifest.json"), "--archive",
                            str(tmp_path / "out" / manifest["asset"]), "--dest", str(tmp_path / "u"),
                            "--github-env", str(env)]) == 0
    lines = env.read_text().splitlines()
    assert lines == [f"LIBRETTO_PACK={(tmp_path / 'u' / manifest['pack']).resolve()}",
                     f"LIBRETTO_CATALOG={(tmp_path / 'u' / manifest['catalog']).resolve()}"]
    bad = dict(manifest, sha256="1" * 64)
    (tmp_path / "bad.json").write_text(json.dumps(bad))
    assert build_data.main(["unpack", "--manifest", str(tmp_path / "bad.json"), "--archive",
                            str(tmp_path / "out" / manifest["asset"]), "--dest", str(tmp_path / "u2")]) == 1


@pytest.mark.parametrize("body,message", [
    ('{"format": "libretto-edition-pack"}', "not a valid prepared edition"),
    ("{not json", "not a valid prepared edition"),
])
def test_a_pack_that_does_not_pass_the_publication_check_is_refused(tmp_path, body, message):
    pack, catalog = data_dir(tmp_path / "data")
    pack.write_text(body)
    with pytest.raises(BuildDataError, match=message):
        build_data.make(pack, catalog, tmp_path / "out", tag="t")
    assert not (tmp_path / "out").exists()


def test_an_unreviewed_pack_is_refused(tmp_path):
    pack, catalog = data_dir(tmp_path / "data")
    value = json.loads(pack.read_text())
    value["review"].update(reviewed=False, checklist=None, reviewed_at=None, minutes=None, verdict=None)
    pack.write_text(json.dumps(value))
    with pytest.raises(BuildDataError, match="not a valid prepared edition"):
        build_data.make(pack, catalog, tmp_path / "out", tag="t")


@pytest.mark.parametrize("recordings,message", [
    ([], "does not list recording 11117"),
    ([prepared_entry(id=16158)], "does not list recording 11117"),
    ([prepared_entry(read_along=False)], "does not offer read-along"),
    ([prepared_entry(ia="another_item")], "files are not the prepared catalog's"),
    ([prepared_entry(names=list(reversed(NAMES)))], "files are not the prepared catalog's"),
])
def test_a_valid_pack_the_prepared_catalog_does_not_offer_is_refused(tmp_path, recordings, message):
    pack, catalog = data_dir(tmp_path / "data")
    (catalog / "prepared" / "catalog.json").write_text(prepared_catalog(recordings))
    with pytest.raises(BuildDataError, match=message):
        build_data.make(pack, catalog, tmp_path / "out", tag="t")


def test_a_pack_in_the_folder_of_another_recording_is_refused(tmp_path):
    pack, catalog = data_dir(tmp_path / "data")
    pack.write_text(json.dumps(pack_for(16158, IA, NAMES)))
    with pytest.raises(BuildDataError, match="16158"):
        build_data.make(pack, catalog, tmp_path / "out", tag="t")


@pytest.mark.parametrize("field,value", [
    ("pack", "/elsewhere/recordings/11117/pack/11117.edition-pack.json"),
    ("pack", "../elsewhere/11117.edition-pack.json"),
    ("pack", "recordings/11117/pack/../pack/11117.edition-pack.json"),
    ("pack", "recordings/11117/pack/11117.edition-pack.json\nLIBRETTO_EXTRA=1"),
    ("pack", "recordings/11117/pack/11117.edition-pack.json\t"),
    ("pack", "recordings/11117/recording.json"),  # verified, but not a pack
    ("pack", "recordings/11117/pack/other.edition-pack.json"),  # a pack, but not in the bundle
    ("pack", None),
    ("catalog", "/elsewhere/published/2026-11-30"),
    ("catalog", "published/2026-11-30\rLIBRETTO_EXTRA=1"),
    ("catalog", "published/2026-11-30/"),
    ("catalog", "published/2026-12-01"),  # not the folder of the verified catalog files
    ("catalog", "published"),
], ids=["pack-absolute", "pack-parent", "pack-parent-inside", "pack-lf", "pack-tab", "pack-not-a-pack",
        "pack-not-listed", "pack-null", "catalog-absolute", "catalog-cr", "catalog-slash", "catalog-other-date",
        "catalog-parent"])
def test_unpack_refuses_a_pack_or_catalog_path_outside_the_verified_files_before_writing_the_env(
        tmp_path, capsys, field, value):
    manifest = make(tmp_path)
    (tmp_path / "manifest.json").write_text(json.dumps(dict(manifest, **{field: value})))
    env = tmp_path / "github_env"
    assert build_data.main(["unpack", "--manifest", str(tmp_path / "manifest.json"), "--archive",
                            str(tmp_path / "out" / manifest["asset"]), "--dest", str(tmp_path / "u"),
                            "--github-env", str(env)]) == 1
    assert "error:" in capsys.readouterr().err
    assert not env.exists()
    assert not (tmp_path / "u").exists()  # refused before anything is unpacked


@pytest.mark.parametrize("name", ["11117\n.edition-pack.json", "11117\r.edition-pack.json", "1\x1b.edition-pack.json"])
def test_make_refuses_a_pack_name_with_a_control_character(tmp_path, name):
    pack, catalog = data_dir(tmp_path / "data")
    odd = pack.with_name(name)
    pack.rename(odd)
    with pytest.raises(BuildDataError, match="control character"):
        build_data.make(odd, catalog, tmp_path / "out", tag="t")


def test_a_recording_json_the_phone_can_use_is_bundled(tmp_path):
    pack, catalog = data_dir(tmp_path / "data")
    value = json.loads(pack.read_text())
    (pack.parent.parent / "recording.json").write_text(json.dumps(usable_recording(value, librivox_id="11117")))
    build_data.make(pack, catalog, tmp_path / "out", tag="t")


def _files(value):
    return usable_recording(value)["files"]


def _with_file(value, i, **changes):
    files = _files(value)
    files[i] = dict(files[i], **changes)
    return usable_recording(value, files=files)


@pytest.mark.parametrize("recording,message", [
    (lambda v: {"id": 11117}, "librivox_id"),  # the old fixture: no librivox_id, no files
    (lambda v: [], "not a JSON object"),
    (lambda v: usable_recording(v, librivox_id=16158), "16158"),
    (lambda v: usable_recording(v, librivox_id=" "), "librivox_id"),
    (lambda v: usable_recording(v, files=[]), "no audio files"),
    (lambda v: usable_recording(v, files=None), "list of files"),
    # what `fetch recording --first-file` writes over the whole list
    (lambda v: usable_recording(v, partial=True, files=_files(v)[:1]), "partial"),
    (lambda v: usable_recording(v, files=_files(v)[:2]), "2 files"),
    (lambda v: usable_recording(v, files=list(reversed(_files(v)))), "not the pack's"),
    (lambda v: _with_file(v, 1, sha1="0" * 40), "not the pack's"),  # the files of another fetch
    (lambda v: _with_file(v, 1, size=1), "not the pack's"),
    (lambda v: _with_file(v, 1, sha1="abc"), "SHA-1"),
    (lambda v: _with_file(v, 1, size=0), "size"),
    (lambda v: _with_file(v, 1, size=1.5), "size"),
    (lambda v: _with_file(v, 1, url="ftp://x/y"), "web address"),
    (lambda v: _with_file(v, 1, url=None), "web address"),
    (lambda v: _with_file(v, 1, name=""), "no name"),
    (lambda v: usable_recording(v, files=[*_files(v)[:2], "x"]), "not an object"),
], ids=["no-files", "not-an-object", "other-recording", "blank-id", "empty-list", "no-list", "partial",
        "one-short", "out-of-order", "other-sha1", "other-size", "bad-sha1", "size-zero", "size-float",
        "ftp-url", "no-url", "no-name", "file-not-an-object"])
def test_a_recording_json_the_phone_cannot_use_or_that_does_not_fit_the_pack_is_refused(tmp_path, recording,
                                                                                       message):
    pack, catalog = data_dir(tmp_path / "data")
    (pack.parent.parent / "recording.json").write_text(json.dumps(recording(json.loads(pack.read_text()))))
    with pytest.raises(BuildDataError, match="recording.json") as refused:
        build_data.make(pack, catalog, tmp_path / "out", tag="t")
    assert message in str(refused.value)
    assert not (tmp_path / "out").exists()


def test_a_recording_json_that_is_not_json_is_refused(tmp_path):
    pack, catalog = data_dir(tmp_path / "data")
    (pack.parent.parent / "recording.json").write_text("{not json")
    with pytest.raises(BuildDataError, match="recording.json is not JSON"):
        build_data.make(pack, catalog, tmp_path / "out", tag="t")


def test_the_committed_manifest_is_well_formed():
    manifest = json.loads((build_data.ROOT / "release" / "build-data.json").read_text())
    assert manifest["kind"] == "libretto-build-data"
    assert manifest["asset"] == f"libretto-build-data-{manifest['catalogDate']}.tar.gz"
    assert manifest["pack"] in manifest["files"] and len(manifest["sha256"]) == 64
    assert manifest["catalog"] + "/one-file/catalog.json" in manifest["files"]
    assert manifest["catalog"] + "/prepared/catalog.json" in manifest["files"]
    assert len(manifest["catalogStoreSha256"]) == 64 and manifest["catalogRecordings"] > 0
    build_data._check_paths(manifest)  # what unpack hands to the release build passes its own check


# --- the catalog store's reference: recorded from a release build ---

def built_apk(path, store=b"LBCAT\0\0\x01" + bytes(range(100)), date="2026-11-30", recordings=21, sha=None, size=None,
              version=1):
    import zipfile
    header = {"format": 1, "kind": "libretto-catalog", "catalog_date": date, "copy_sha256": "c" * 64,
              "downloads_read_at": "2026-11-30T12:00:00Z", "tool": {"name": "catalog_build", "version": "1"},
              "selection": "all", "rights": {"rule": "none"}, "left_out": {"no_audio": 0, "rights": 0},
              "recordings": recordings}
    store_manifest = {"kind": "libretto-catalog-store", "store_version": version, "bytes": size or len(store),
                      "sha256": sha or hashlib.sha256(store).hexdigest(), "catalog": header}
    with zipfile.ZipFile(path, "w") as z:
        z.writestr("assets/catalog/all.lbcat", store)
        z.writestr("assets/catalog/all.lbcat.json", json.dumps(store_manifest))
    return path, store


def test_store_records_the_built_stores_sha256_and_count_in_the_manifest(tmp_path):
    manifest = make(tmp_path)
    (tmp_path / "build-data.json").write_text(json.dumps(manifest, indent=2) + "\n")
    apk, store = built_apk(tmp_path / "app.apk")
    assert build_data.main(["store", "--manifest", str(tmp_path / "build-data.json"), "--apk", str(apk)]) == 0
    written = json.loads((tmp_path / "build-data.json").read_text())
    assert written == dict(manifest, catalogStoreSha256=hashlib.sha256(store).hexdigest(), catalogRecordings=21)
    assert list(written)[-1] == "files"  # the reference sits with the catalog's other facts, before the files


@pytest.mark.parametrize("change,message", [
    ({"date": "2026-12-01"}, "date"),
    ({"sha": "0" * 64}, "does not match its manifest"),
    ({"size": 3}, "does not match its manifest"),
    ({"version": 2}, "store_version"),  # the phone would refuse it (#138)
    ({"recordings": "21"}, "recordings"),
])
def test_store_refuses_a_build_whose_store_does_not_hold_together(tmp_path, change, message):
    manifest = make(tmp_path)
    (tmp_path / "build-data.json").write_text(json.dumps(manifest))
    apk, _ = built_apk(tmp_path / "app.apk", **change)
    with pytest.raises(BuildDataError, match=message):
        build_data.record_store(tmp_path / "build-data.json", apk)
    assert json.loads((tmp_path / "build-data.json").read_text()) == manifest
