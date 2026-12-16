import hashlib
import json
from pathlib import Path

import pytest

from libretto_tools import book_release as books

FIXTURE = Path(__file__).resolve().parents[2] / "app/src/test/resources/pack/90001.edition-pack.json"


def test_stage_preserves_existing_assets_and_hashes_exact_bytes(tmp_path):
    old = {"id": 1, "size": 123, "sha256": "a" * 64}
    index = {"format": 1, "books": [old]}
    asset = books.stage(FIXTURE, tmp_path, index)
    digest = hashlib.sha256(FIXTURE.read_bytes()).hexdigest()
    assert asset.name == f"90001-{digest}.edition-pack.json"
    assert asset.read_bytes() == FIXTURE.read_bytes()
    out = json.loads((tmp_path / "index.json").read_bytes())
    assert out == {"format": 1, "books": [old, {"id": 90001, "size": asset.stat().st_size, "sha256": digest}]}
    books.stage(FIXTURE, tmp_path, out)
    assert json.loads((tmp_path / "index.json").read_bytes()) == out


def test_inspection_pack_cannot_be_staged(tmp_path):
    pack = json.loads(FIXTURE.read_bytes())
    pack["review"]["reviewed"] = False
    source = tmp_path / "input"
    source.write_text(json.dumps(pack))
    with pytest.raises(ValueError, match="review"):
        books.stage(source, tmp_path)
    assert not (tmp_path / "index.json").exists()


def test_refuse_to_overwrite_bad_index(tmp_path):
    for books_list in [[{}], [{"id": 2, "size": -1, "sha256": "b" * 64}]]:
        with pytest.raises(ValueError):
            books.stage(FIXTURE, tmp_path, {"format": 1, "books": books_list})


def preview_pack(tmp_path):
    pack = json.loads(FIXTURE.read_bytes())
    pack["review"].update(reviewed=False, checklist=None, reviewed_at=None, minutes=None,
                          verdict=None, record_sha256=None,
                          problems=["No check was done: there is no review record for this timing file."])
    for f in pack["timing"]["files"]:
        f["skips"] = []
    source = tmp_path / "preview"
    source.write_text(json.dumps(pack))
    return source


def test_listening_preview_is_explicit_and_invisible_to_alpha7(tmp_path):
    source = preview_pack(tmp_path)
    with pytest.raises(ValueError):
        books.stage(source, tmp_path)
    old = {"id": 1, "size": 123, "sha256": "a" * 64}
    asset = books.stage(source, tmp_path, {"format": 1, "books": [old]}, preview=True)
    index = json.loads((tmp_path / "index.json").read_bytes())
    assert index["books"] == [old]
    assert asset.name == f"90001-{index['previews'][0]['sha256']}.preview.edition-pack.json"
    assert asset.read_bytes() == source.read_bytes()
    books.stage(FIXTURE, tmp_path, index)
    updated = json.loads((tmp_path / "index.json").read_bytes())
    assert not updated.get("previews")
    assert [b["id"] for b in updated["books"]] == [1, 90001]
    with pytest.raises(ValueError):
        books.stage(source, tmp_path, updated, preview=True)


def test_preview_refuses_review_records_unmatched_files_and_skips(tmp_path):
    for modify in (
        lambda p: p["review"].update(verdict="rejected"),
        lambda p: p["review"].update(record_sha256="a" * 64),
        lambda p: p["review"]["problems"].append("Matching failed"),
        lambda p: p["timing"]["files"][0].update(state="partly_matched"),
        lambda p: p["timing"]["files"][0].update(skips=[dict(start_ms=0, end_ms=300, kind="notice")]),
    ):
        source = preview_pack(tmp_path)
        pack = json.loads(source.read_bytes())
        modify(pack)
        source.write_text(json.dumps(pack))
        with pytest.raises(ValueError):
            books.stage(source, tmp_path, preview=True)
    assert not (tmp_path / "index.json").exists()
