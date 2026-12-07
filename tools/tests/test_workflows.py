"""The release workflow's publication rules, read from .github/workflows/release.yml as text (the tools
use no YAML library; the workflow cannot run here). docs/releases.md describes the same rules."""
import re
from pathlib import Path

import pytest

WORKFLOWS = Path(__file__).resolve().parents[2] / ".github" / "workflows"
RELEASE = (WORKFLOWS / "release.yml").read_text()


def job(text: str, name: str) -> str:
    """The lines of one job: from `  <name>:` to the next job or the end."""
    m = re.search(rf"^  {name}:\n(.*?)(?=^  [a-z_]+:\n|\Z)", text, re.M | re.S)
    assert m, f"no job {name}"
    return m.group(1)


def test_every_route_publishes_a_prerelease():
    # #139: the resume branch and the final edit set no prerelease flag, so a draft that was not a
    # prerelease was published as a full release.
    publish = job(RELEASE, "publish")
    edits = [line for line in publish.splitlines() if "gh release edit" in line]
    assert edits and all("--draft=false" in e and "--prerelease" in e for e in edits), edits
    assert all("--prerelease" in line for line in publish.splitlines() if "gh release create" in line)


@pytest.mark.xfail(reason="issue pending: #137", strict=True)
def test_publications_run_one_at_a_time_in_one_group_for_every_tag():
    # #137: a group per tag let a slower run for a lower version code publish after a higher one.
    m = re.search(r"^concurrency:\n  group: (.+)\n  cancel-in-progress: (\w+)", RELEASE, re.M)
    assert m, "the workflow has no concurrency group"
    group, cancel = m.groups()
    assert "github.ref" not in group and "${{" not in group, group
    assert cancel == "false"  # a queued tag waits; it is never cancelled


@pytest.mark.xfail(reason="issue pending: #137", strict=True)
def test_the_publish_job_checks_the_version_code_against_every_tag():
    # #137: a shallow checkout has no other tag, so the publish-time history check saw none.
    publish = job(RELEASE, "publish")
    checkout = publish.split("- uses: actions/checkout@", 1)[1].split("- uses:", 1)[0]
    assert re.search(r"^\s+fetch-depth: 0$", checkout, re.M), checkout
    assert "release_metadata --tag" in publish


def test_every_action_is_pinned_to_a_full_commit():
    for path in WORKFLOWS.glob("*.yml"):
        for line in path.read_text().splitlines():
            m = re.match(r"\s*-?\s*uses: (\S+)", line)
            if m and not m.group(1).startswith("./"):
                assert re.fullmatch(r"[\w.-]+/[\w./-]+@[0-9a-f]{40}", m.group(1)), f"{path.name}: {line.strip()}"
