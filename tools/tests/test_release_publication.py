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
