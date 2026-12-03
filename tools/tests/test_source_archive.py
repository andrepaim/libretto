import os
import subprocess
import tarfile

import pytest

from libretto_tools import source_archive
from libretto_tools.source_archive import SourceError

ENV = dict(os.environ, GIT_AUTHOR_NAME="Test", GIT_AUTHOR_EMAIL="test@example.invalid",
           GIT_COMMITTER_NAME="Test", GIT_COMMITTER_EMAIL="test@example.invalid",
           GIT_AUTHOR_DATE="2026-12-01T12:00:00Z", GIT_COMMITTER_DATE="2026-12-01T12:00:00Z",
           GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_SYSTEM=os.devnull)


def git(cwd, *args):
    return subprocess.run(["git", *args], cwd=cwd, env=ENV, check=True, capture_output=True, text=True).stdout.strip()


@pytest.fixture
def repo(tmp_path):
    """A tiny repository with a submodule at third_party/whisper.cpp, tagged v0.1.0-alpha.5."""
    root = tmp_path / "libretto"
    sub = root / "third_party" / "whisper.cpp"
    sub.mkdir(parents=True)
    git(sub, "init", "-q", "-b", "master")
    (sub / "whisper.h").write_text("int whisper(void);\n")
    (sub / "LICENSE").write_text("MIT\n")
    git(sub, "add", ".")
    git(sub, "commit", "-q", "-m", "upstream")
    pinned = git(sub, "rev-parse", "HEAD")
    git(root, "init", "-q", "-b", "main")
    (root / "LICENSE").write_text("GPL-3.0\n")
    (root / "app").mkdir()
    (root / "app" / "Main.kt").write_text("fun main() {}\n")
    (root / ".gitignore").write_text("/data/\n")
    (root / "data").mkdir()
    (root / "data" / "book.txt").write_text("never in the archive\n")
    (root / "untracked.txt").write_text("nor this\n")
    git(root, "add", "LICENSE", "app", ".gitignore")
    git(root, "update-index", "--add", "--cacheinfo", f"160000,{pinned},third_party/whisper.cpp")
    git(root, "commit", "-q", "-m", "first")
    git(root, "tag", "v0.1.0-alpha.5")
    return root, pinned


def names(path):
    with tarfile.open(path) as tar:
        return sorted(m.name for m in tar.getmembers() if not m.isdir())


def test_the_archive_holds_the_tracked_tree_and_the_pinned_whisper_source(repo, tmp_path):
    root, pinned = repo
    out = tmp_path / "src.tar.gz"
    result = source_archive.package(root, "v0.1.0-alpha.5", "0.1.0-alpha.5", out)
    assert result["whisperCommit"] == pinned
    assert names(out) == [
        "libretto-0.1.0-alpha.5/.gitignore",
        "libretto-0.1.0-alpha.5/LICENSE",
        "libretto-0.1.0-alpha.5/SOURCE-REVISIONS.txt",
        "libretto-0.1.0-alpha.5/app/Main.kt",
        "libretto-0.1.0-alpha.5/third_party/whisper.cpp/LICENSE",
        "libretto-0.1.0-alpha.5/third_party/whisper.cpp/whisper.h",
    ]
    with tarfile.open(out) as tar:
        note = tar.extractfile("libretto-0.1.0-alpha.5/SOURCE-REVISIONS.txt").read().decode()
        for member in tar.getmembers():
            assert member.uid == 0 and member.uname == ""
    assert result["commit"] in note and pinned in note


def test_the_same_commit_gives_the_same_bytes(repo, tmp_path):
    root, _ = repo
    a, b = tmp_path / "a.tar.gz", tmp_path / "b.tar.gz"
    source_archive.package(root, "v0.1.0-alpha.5", "0.1.0-alpha.5", a)
    (root / "app" / "Main.kt").write_text("changed in the working tree, not committed\n")
    source_archive.package(root, "v0.1.0-alpha.5", "0.1.0-alpha.5", b)
    assert a.read_bytes() == b.read_bytes()


def test_the_tagged_tree_is_archived_not_the_working_tree(repo, tmp_path):
    root, _ = repo
    (root / "app" / "Later.kt").write_text("later\n")
    git(root, "add", "app/Later.kt")
    git(root, "commit", "-q", "-m", "later")
    out = tmp_path / "src.tar.gz"
    source_archive.package(root, "v0.1.0-alpha.5", "0.1.0-alpha.5", out)
    assert "libretto-0.1.0-alpha.5/app/Later.kt" not in names(out)


def test_a_missing_pinned_commit_is_refused(repo, tmp_path):
    root, pinned = repo
    sub = root / "third_party" / "whisper.cpp"
    (sub / "whisper.h").write_text("int whisper2(void);\n")
    git(sub, "commit", "-q", "-am", "upstream moves on")
    other = git(sub, "rev-parse", "HEAD")
    git(root, "update-index", "--cacheinfo", f"160000,{'1' * 40},third_party/whisper.cpp")
    git(root, "commit", "-q", "-m", "pin a commit that is not there")
    with pytest.raises(SourceError, match="lacks the pinned commit"):
        source_archive.package(root, "HEAD", "x", tmp_path / "x.tar.gz")
    # The pinned commit is archived even when the submodule's checkout is elsewhere.
    out = tmp_path / "old.tar.gz"
    assert source_archive.package(root, "v0.1.0-alpha.5", "0.1.0-alpha.5", out)["whisperCommit"] == pinned != other
    with tarfile.open(out) as tar:
        assert tar.extractfile("libretto-0.1.0-alpha.5/third_party/whisper.cpp/whisper.h").read() == b"int whisper(void);\n"


def test_an_unknown_revision_fails_on_the_command_line(repo, tmp_path, capsys):
    root, _ = repo
    assert source_archive.main(["--root", str(root), "--revision", "v9", "--version", "9", "--output", str(tmp_path / "o")]) == 1
    assert "error" in capsys.readouterr().err
