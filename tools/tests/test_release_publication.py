import json
import subprocess

import pytest

from libretto_tools import release_publication as rp
from libretto_tools.release_publication import PublicationError

ASSETS = ["dist/libretto-0.1.0-alpha.5.apk", "dist/SHA256SUMS"]


def release(tag, draft, *names):
    return {"tag_name": tag, "draft": draft, "assets": [{"name": n} for n in names]}


def test_no_release_for_the_tag_creates_one():
    assert rp.decide("v0.1.0-alpha.5", [release("v0.1.0-alpha.6", False)], ASSETS) == "create"
    assert rp.decide("v0.1.0-alpha.5", [], ASSETS) == "create"


def test_one_draft_with_the_same_assets_is_resumed():
    assert rp.decide("v0.1.0-alpha.5", [release("v0.1.0-alpha.5", True, "SHA256SUMS")], ASSETS) == "resume"
    assert rp.decide("v0.1.0-alpha.5", [release("v0.1.0-alpha.5", True)], ASSETS) == "resume"


def test_a_published_release_is_never_changed():
    with pytest.raises(PublicationError, match="already published"):
        rp.decide("v0.1.0-alpha.5", [release("v0.1.0-alpha.5", False, "SHA256SUMS")], ASSETS)


def test_two_drafts_or_foreign_assets_stop_it():
    with pytest.raises(PublicationError, match="2 draft"):
        rp.decide("v1", [release("v1", True), release("v1", True)], ASSETS)
    with pytest.raises(PublicationError, match="would not replace"):
        rp.decide("v1", [release("v1", True, "other.apk")], ASSETS)
    with pytest.raises(PublicationError, match="unexpected record"):
        rp.decide("v1", [{"tag_name": "v1"}], ASSETS)


def test_pages_are_joined_and_garbage_refused():
    assert rp.parse_pages('[{"a": 1}]\n[{"b": 2}]\n') == [{"a": 1}, {"b": 2}]
    for text in ("", "not json", '{"a": 1}'):
        with pytest.raises(PublicationError):
            rp.parse_pages(text)


def test_lookup_calls_gh_with_drafts_and_fails_closed():
    calls = []

    def run(command, **kwargs):
        calls.append(command)
        return subprocess.CompletedProcess(command, 0, stdout=json.dumps([release("v1", True)]))

    assert rp.lookup("owner/libretto", run=run) == [release("v1", True)]
    assert calls == [["gh", "api", "--paginate", "repos/owner/libretto/releases?per_page=100"]]
    with pytest.raises(PublicationError, match="exit 1"):
        rp.lookup("owner/libretto", run=lambda c, **k: subprocess.CompletedProcess(c, 1, stdout=""))
    with pytest.raises(PublicationError, match="owner/name"):
        rp.lookup("../x", run=run)


# --- the draft a rerun resumes is confirmed again, by its id, just before anything is uploaded ---

def draft(tag, id, draft=True, *names):
    return dict(release(tag, draft, *names), id=id)


def test_a_resume_names_the_draft_it_found():
    assert rp.draft_id("v1", [draft("v0", 6), draft("v1", 7, True, "SHA256SUMS")]) == 7


def test_the_draft_is_confirmed_while_it_is_still_the_tags_only_release_and_a_draft():
    rp.confirm_draft("v1", [draft("v0", 6, False), draft("v1", 7)], 7)


@pytest.mark.parametrize("releases,message", [
    ([draft("v1", 7, False)], "published"),           # published by hand since the decision
    ([draft("v1", 8)], "not the draft"),              # another draft took its place
    ([draft("v1", 7), draft("v1", 8)], "2 releases"),
    ([], "no release"),
    ([{"tag_name": "v1", "draft": True}], "unexpected record"),
])
def test_anything_else_stops_before_the_upload(releases, message):
    with pytest.raises(PublicationError, match=message):
        rp.confirm_draft("v1", releases, 7)


def test_the_command_line_prints_the_drafts_id_and_confirms_it(monkeypatch, capsys):
    releases = [draft("v1", 7)]
    monkeypatch.setattr(rp, "lookup", lambda repo: releases)
    assert rp.main(["--repo", "o/r", "--tag", "v1", *ASSETS]) == 0
    assert capsys.readouterr().out.split() == ["resume", "7"]
    assert rp.main(["--repo", "o/r", "--tag", "v1", "--confirm-draft", "7"]) == 0
    assert capsys.readouterr().out.split() == ["draft", "7"]
    releases[0]["draft"] = False
    assert rp.main(["--repo", "o/r", "--tag", "v1", "--confirm-draft", "7"]) == 1
    assert capsys.readouterr().out == ""
    monkeypatch.setattr(rp, "lookup", lambda repo: [])
    assert rp.main(["--repo", "o/r", "--tag", "v1", *ASSETS]) == 0
    assert capsys.readouterr().out.split() == ["create"]
