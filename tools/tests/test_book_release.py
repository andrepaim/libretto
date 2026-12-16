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
