"""Literary selections are separate from timing review and never move sentence IDs."""
import json

import pytest

from libretto_tools import highlights, highlight_sources, pack
from support_score import make_edition, make_recording, make_timing, write_json
from support_web import post_json, request, running_server


@pytest.fixture
def book(tmp_path):
    edition = make_edition([
        ["Nothing was ever quite the same.", "A fox had stolen the moon.",
         "The sea had no more tides.", "Nothing was ever quite the same."],
        ["A passage in a different story."],
    ])
    rec = make_recording({"1.mp3": 20000})
    timing = make_timing(edition, rec, {"1.mp3": [(i, i*2000, i*2000+1500) for i in range(4)]})
    root = tmp_path / "recordings/42"
    write_json(tmp_path / "texts/999/edition.json", edition)
    write_json(root / "recording.json", rec)
    write_json(root / "timing/demo.json", timing)
    result = pack.build_pack(edition, rec, timing, force=True)
    write_json(root / "pack/42.edition-pack.json", result)
    return root, result


def test_candidates_use_full_timed_sentences(book):
    _, result = book
    edition = highlights.Edition.from_pack(result)
    assert edition.match("a fox HAD stolen the moon! The sea") == (1, 2)
    assert edition.match("nothing was ever quite the same") is None
    assert edition.match("a passage in a different story") is None
    assert edition.match("moon") is None
    assert edition.match("The sea had been drained") is None


def test_review_save_and_export_without_touching_source(book, tmp_path):
    root, original = book
    with running_server(tmp_path) as port:
        url = "/api/highlights/42/timing/demo"
        assert request(port, "GET", "/highlights/")[0] == 200
        status, state = post_json(port, url+"/generate", {"quotes": "A fox had stolen the moon."})
        assert status == 200, state
        assert state["items"][0]["text"] == "A fox had stolen the moon."
        assert state["selected"] == []
        assert not (root / "highlights.json").exists()
        save = {"revision": state["revision"], "selected": [0]}
        status, after = post_json(port, url+"/save", save)
        assert status == 200 and after["selected"] == [0]
        assert post_json(port, url+"/save", save)[0] == 400
        status, _, data = request(port, "GET", "/api/highlights/42/pack/42.edition-pack.json/export")
        assert status == 200
        enriched = json.loads(data)
        assert enriched["highlights"][0]["start_sentence"] == 1
        assert not pack.validate_pack(enriched, allow_unreviewed=True)
        del enriched["highlights"]
        assert enriched == original == json.loads((root / "pack/42.edition-pack.json").read_text())
        assert post_json(port, url+"/save", {"revision": after["revision"], "selected": [900]})[0] == 400


def test_invalid_optional_data_does_not_block_build(book, tmp_path, monkeypatch):
    root, _ = book
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    (root / "highlights.json").write_text("broken")
    assert pack.main(["build", "42", "--timing", "demo", "--force"]) == 0
    assert "highlights" not in json.loads((root / "pack/42.edition-pack.json").read_text())


def test_join_public_and_ai(book, monkeypatch):
    _, result = book
    edition = highlights.Edition.from_pack(result)
    monkeypatch.setattr(highlight_sources, "ask", lambda rows: [
        {"start_sentence": 1, "end_sentence": 1, "significance": 0.95},
        {"start_sentence": 999, "end_sentence": 999, "significance": 1},
        {"start_sentence": 4, "end_sentence": 4, "significance": 1},
    ])
    items = edition.generate([("wikiquote", "A fox had stolen the moon."),
                              ("wikipedia", "A fox had stolen the moon.")], ai=True)
    assert len(items) == 1
    assert set(items[0]["sources"]) == {"wikiquote", "wikipedia", "ai"}
    assert items[0]["significance"] == 0.95


def test_validate_spans(book):
    _, result = book
    item = {"start_sentence": 1, "end_sentence": 2, "sources": ["wikiquote"]}
    result["highlights"] = [item]
    assert not pack.validate_pack(result, allow_unreviewed=True)
    for change in ({"end_sentence": 4}, {"start_sentence": True}, {"end_sentence": 0},
                   {"sources": ["popularity"]}, {"significance": float("nan")}):
        result["highlights"] = [dict(item, **change)]
        assert pack.validate_pack(result, allow_unreviewed=True)


def test_public_lookup_cached_with_revision_and_no_nested_notes(tmp_path, monkeypatch):
    calls = []

    def read(request, *args):
        calls.append(request.full_url)
        return b'<li>A <i>fox</i> had stolen the moon.<ul><li>Chapter IV</li></ul></li>Retrieved from oldid=10'

    monkeypatch.setattr(highlight_sources, "_read", read)
    for _ in range(2):
        url, lines = highlight_sources.public_page(tmp_path, "wikiquote", "An author")
        assert url.endswith("oldid=10")
        assert lines == ["A fox had stolen the moon."]
    assert calls == ["https://en.wikiquote.org/wiki/An_author"]
    with pytest.raises(ValueError):
        highlight_sources.public_page(tmp_path, "elsewhere", "An author")


def test_failed_lookups_keep_manual_matches_and_failures_keep_existing_files(book, tmp_path, monkeypatch):
    from libretto_tools import web_highlights
    from libretto_tools.web_labels import LabelError

    def fail(*args):
        raise OSError("unavailable")

    monkeypatch.setattr(highlight_sources, "public_page", fail)
    monkeypatch.setattr(highlight_sources, "ask", fail)
    root, _ = book
    path = ["42", "timing", "demo"]
    state = web_highlights.handle(tmp_path, path + ["generate"], {
        "wikiquote": "Title", "ai": True, "quotes": "A fox had stolen the moon."})
    assert len(state["warnings"]) == 2
    assert state["items"][0]["sources"] == ["manual"]
    web_highlights.handle(tmp_path, path + ["save"], {"revision": state["revision"], "selected": [0]})
    before = {p: p.read_bytes() for p in root.glob("highlights*.json")}
    with pytest.raises(LabelError):
        web_highlights.handle(tmp_path, path + ["generate"], {"ai": True})
    assert len(before) == 2 and all(p.read_bytes() == data for p, data in before.items())


def test_pack_build_honors_approval_skip_flag_and_edition_change(book, tmp_path, monkeypatch):
    from libretto_tools import web_highlights

    root, _ = book
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    path = ["42", "timing", "demo"]
    state = web_highlights.handle(tmp_path, path + ["generate"], {"quotes": "The sea had no more tides."})
    web_highlights.handle(tmp_path, path + ["save"], {"revision": state["revision"], "selected": [0]})

    def build(*args):
        assert pack.main(["build", "42", "--timing", "demo", "--force", *args]) == 0
        return json.loads((root / "pack/42.edition-pack.json").read_text())

    assert build()["highlights"] == [{"start_sentence": 2, "end_sentence": 2, "sources": ["manual"]}]
    assert "highlights" not in build("--no-highlights")
    saved = json.loads((root / "highlights.json").read_bytes())
    saved["edition"]["importer"] = "a different importer"
    write_json(root / "highlights.json", saved)
    assert "highlights" not in build()


def test_nonzero_ids_and_utf16():
    text = {"text": "𝔄 bell rang at midnight.", "text_sha256": "fake", "importer": "test",
            "blocks": [{"id": 10, "kind": "paragraph"}],
            "sentences": [{"id": 101, "block": 10, "start": 0, "end": 25}]}
    ed = highlights.Edition(1, text, [{"sentences": [{"id": 101, "start_ms": 0, "end_ms": 100}]}])
    assert ed.match("A bell rang at midnight") == (101, 101)
    assert ed.lines[101] == text["text"]


@pytest.mark.parametrize("local", [True, False])
def test_model_payload_and_response(monkeypatch, local):
    monkeypatch.setenv("OPENAI_API_KEY", "test-secret")
    monkeypatch.setenv("LIBRETTO_OLLAMA_MODEL", "test" if local else "")
    result = {"items": [{"start_sentence": 2, "end_sentence": 2, "significance": 0.92}]}

    def read(request, *args):
        payload = json.loads(request.data)
        assert json.loads(payload["messages"][1]["content"]) == [[2, "A fox had stolen the moon."]]
        assert "test-secret" not in str(payload)
        msg = {"message": {"content": json.dumps(result)}}
        if local:
            assert request.full_url.startswith("http://127.0.0.1:")
            assert not request.get_header("Authorization")
            return json.dumps(msg).encode()
        assert request.full_url.startswith("https://api.openai.com/")
        assert request.get_header("Authorization") == "Bearer test-secret"
        return json.dumps({"choices": [msg]}).encode()

    monkeypatch.setattr(highlight_sources, "_read", read)
    assert highlight_sources.ask([[2, "A fox had stolen the moon."]]) == result["items"]


def test_prepare_is_optional_and_failures_leave_timing_ready(book, tmp_path, monkeypatch, capsys):
    from libretto_tools import prepare

    root, _ = book
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    monkeypatch.setattr(prepare, "prepare", lambda *a, **kw: root / "timing/demo.json")
    calls = []

    def lookup(cache, source, title):
        calls.append((source, title))
        raise OSError("Offline")

    monkeypatch.setattr(highlight_sources, "public_page", lookup)
    args = ["42", "--config", "tiny-phone", "--method", "A"]
    assert prepare.main(args) == 0 and not calls
    assert prepare.main(args + ["--highlights"]) == 0
    assert calls == [("wikiquote", "Test"), ("wikipedia", "Test")]
    assert "Skipping optional highlights" in capsys.readouterr().err
    monkeypatch.setattr(highlight_sources, "public_page", lambda *a: ("url", ["A fox had stolen the moon."]))
    assert prepare.main(args + ["--highlights"]) == 0
    assert (root / "highlights-draft.json").is_file()
    assert not (root / "highlights.json").exists()


def test_list_shows_recording_titles(book, tmp_path):
    from libretto_tools import web_highlights

    rows = web_highlights.listing(tmp_path)
    assert [row["title"] for row in rows] == ["Test", "Test"]


def test_updated_attribution_waits_for_explicit_save(book, tmp_path, monkeypatch):
    from libretto_tools import web_highlights

    root, _ = book
    path = ["42", "timing", "demo"]
    state = web_highlights.handle(tmp_path, path + ["generate"], {"quotes": "A fox had stolen the moon."})
    web_highlights.handle(tmp_path, path + ["save"], {"revision": state["revision"], "selected": [0]})
    monkeypatch.setattr(highlight_sources, "ask", lambda rows: [
        {"start_sentence": 1, "end_sentence": 1, "significance": 0.9}])
    state = web_highlights.handle(tmp_path, path + ["generate"], {"ai": True})
    assert state["selected"] == [0] and state["updated"]
    assert state["items"][0]["sources"] == ["manual", "ai"]
    assert "significance" not in json.loads((root / "highlights.json").read_text())["items"][0]
    after = web_highlights.handle(tmp_path, path + ["save"], {"revision": state["revision"], "selected": [0]})
    assert not after["updated"]
    assert json.loads((root / "highlights.json").read_text())["items"][0]["significance"] == 0.9
