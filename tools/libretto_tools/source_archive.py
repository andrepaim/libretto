"""The corresponding source of a release, as one archive (GPL-3.0, docs/releases.md).

    python -m libretto_tools.source_archive --revision v<version> --version <version> --output <file.tar.gz>

The archive holds, under `libretto-<version>/`, every file Git tracks in the given commit (`git
archive`, so nothing ignored, untracked or local enters it: no data/, no build output, no key), the
pinned whisper.cpp source at the commit the tagged tree names for `third_party/whisper.cpp` (from
the submodule's own checkout), and `SOURCE-REVISIONS.txt` naming both commits. The licence and
notices are part of the tracked tree (`LICENSE`, `THIRD_PARTY_NOTICES.md`, `app/src/main/assets/licenses/`).

The same commit gives the same bytes: members keep the times Git gives them (the commit's), owners
are cleared, and the gzip stream has no name or time.
"""
from __future__ import annotations

import argparse
import gzip
import io
import subprocess
import sys
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SUBMODULE = "third_party/whisper.cpp"


class SourceError(Exception):
    pass


def _git(cwd: Path, *args: str) -> str:
    result = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True)
    if result.returncode != 0:
        raise SourceError(f"git {' '.join(args)} failed: {result.stderr.strip()}")
    return result.stdout.strip()


def _copy(cwd: Path, commit: str, prefix: str, out: tarfile.TarFile, seen: set[str]) -> None:
    process = subprocess.Popen(["git", "archive", "--format=tar", f"--prefix={prefix}", commit],
                               cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    try:
        with tarfile.open(fileobj=process.stdout, mode="r|") as source:
            for member in source:
                if member.name.rstrip("/") in seen:
                    if member.isdir():
                        continue
                    raise SourceError(f"{member.name} is in the archive twice")
                seen.add(member.name.rstrip("/"))
                member.uid = member.gid = 0
                member.uname = member.gname = ""
                member.pax_headers = {}
                out.addfile(member, source.extractfile(member) if member.isfile() else None)
    finally:
        process.stdout.close()
        errors = process.stderr.read().decode(errors="replace")
        process.stderr.close()
    if process.wait() != 0:
        raise SourceError(f"git archive {commit} failed: {errors.strip()}")


def package(root: Path, revision: str, version: str, output: Path) -> dict:
    commit = _git(root, "rev-parse", "--verify", f"{revision}^{{commit}}")
    entry = _git(root, "ls-tree", commit, SUBMODULE).split()
    if len(entry) < 3 or entry[0] != "160000":
        raise SourceError(f"{revision} does not pin {SUBMODULE} as a submodule")
    pinned = entry[2]
    submodule = root / SUBMODULE
    if not (submodule / ".git").exists():
        raise SourceError(f"{SUBMODULE} is not checked out: git submodule update --init {SUBMODULE}")
    try:
        _git(submodule, "cat-file", "-e", f"{pinned}^{{commit}}")
    except SourceError:
        raise SourceError(f"{SUBMODULE} lacks the pinned commit {pinned}: git submodule update --init {SUBMODULE}") from None
    when = int(_git(root, "show", "-s", "--format=%ct", commit))
    prefix = f"libretto-{version}/"
    output.parent.mkdir(parents=True, exist_ok=True)
    seen: set[str] = set()
    with output.open("wb") as raw, gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0, compresslevel=9) as gz, \
            tarfile.open(fileobj=gz, mode="w", format=tarfile.PAX_FORMAT) as out:
        _copy(root, commit, prefix, out, seen)
        _copy(submodule, pinned, f"{prefix}{SUBMODULE}/", out, seen)
        note = (f"Libretto {version}\nsource commit {commit}\n{SUBMODULE} commit {pinned}\n").encode()
        info = tarfile.TarInfo(prefix + "SOURCE-REVISIONS.txt")
        info.size, info.mtime, info.mode = len(note), when, 0o644
        out.addfile(info, io.BytesIO(note))
    return {"commit": commit, "whisperCommit": pinned, "output": str(output)}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--revision", default="HEAD", help="the tag or commit to archive")
    parser.add_argument("--version", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        result = package(args.root, args.revision, args.version, args.output)
    except SourceError as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    print(f"Source of {result['commit']} with {SUBMODULE} {result['whisperCommit']}: {result['output']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
