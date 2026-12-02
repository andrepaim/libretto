"""The Phase 0 test as one fixed procedure (proposal section 11), run step by step and in order.

    python -m libretto_tools.testrun fix     --run <name> --kind test|rehearsal ...
    python -m libretto_tools.testrun produce --run <name> [--batch test|reserve] [--retry <librivox_id>]
    python -m libretto_tools.testrun status  --run <name>
    python -m libretto_tools.testrun seal    --run <name> [--batch test|reserve]
    python -m libretto_tools.testrun decide  --run <name>
    python -m libretto_tools.testrun report  --run <name>
    python -m libretto_tools.testrun abandon --run <name> --reason <text>

Everything is written under ``testrun/<run>/`` in the data directory (docs/formats.md section 13),
except what the tools write in their usual places (texts, recordings, timings, review records,
labels).

- ``fix`` writes ``fixed.json``: what the proposal lists under "Fixed before the test set is
  opened", from the code and data as they are, at a commit with no uncommitted change. A ``test``
  run takes its works from ``testset.json`` (six test, four reserve, in order) and needs the date on
  which the owner confirmed the rule and the list, and the pilot's labelling limits.
- ``produce`` is step 1 of the order of work for one batch: for each work, ``prepare`` with the
  prepared route's configuration, then the phone route's, the controls of both routes, then the
  configurations run for information. What ran is recorded and checked against ``fixed.json``. A
  tool that fails makes that work rejected; the run goes on.
- The check (``/check/`` of ``python -m libretto_tools.web``) is done on the prepared route's
  timing of every work. ``seal`` is allowed only when every work produced has a finished review
  record; it builds the packs of the accepted works, and fixes them, the review records and the
  timings by their checksums. The labelling tool refuses a work of a run until its batch is sealed
  (``label_guard``).
- ``decide`` scores every work against its labels (the prepared route from the pack of an accepted
  work, or from its timing; the phone route and the information configurations from their timings),
  writes the batch for ``score decide``, applies the rule and writes ``report.md``.

Every step refuses to run out of order and says what is missing.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import subprocess
import sys
import time
import traceback
from dataclasses import asdict, dataclass
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Callable

from . import paths
from .score_rule import Batch, Thresholds, WorkResult

FORMAT = 1
TOOL = "libretto_tools.testrun 0.1.0"
KINDS = ("test", "rehearsal")
BATCHES = ("test", "reserve")
CHECKLIST_DOC = paths.REPO_ROOT / "docs" / "checklist.md"
# The document of each checklist version (libretto_tools.check.CHECKLISTS); a run fixes one.
CHECKLIST_DOCS = {"1": CHECKLIST_DOC, "2": paths.REPO_ROOT / "docs" / "checklist-2.md"}
CHAPTER_RULE = (
    "controls.inner_chapter on the edition and the prepared route's reference timing: among the "
    "chapters lying wholly inside the stretch of text the reference places, holding neither its first "
    "nor its last sentence, those of the deepest level; the first and the last of them left out when "
    "there are three or more; the middle one of the rest (the earlier of two). The phone route removes "
    "the same chapter. Also, when inner_chapter(within_file=True) finds another chapter (one that a "
    "single audio file reads whole with text of its own before and after it), that chapter is removed "
    "in a second run of the control.")
ORDER_RULE = "the audio files listed in reverse order (not applicable to a recording of one file)"
# The code that runs, and the checklist the person follows. After `fix`, a commit that changes
# none of these (a document, the written result) is the same tools; any change to them is not.
TOOL_PATHS = ("tools", "importer", "third_party", "docs/checklist.md", "docs/checklist-2.md")
def _relative_doc(checklist: str) -> str:
    return CHECKLIST_DOCS[checklist].relative_to(paths.REPO_ROOT).as_posix()


_RUN_NAME = re.compile(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")


class TestRunError(Exception):
    """A step that cannot be taken now, with what is missing."""

    __test__ = False  # not a pytest test class


@dataclass(frozen=True)
class Route:
    """A recognition configuration, a method and, for method C, its first pass."""

    recognition: str
    method: str
    first_pass: str | None = None

    @classmethod
    def parse(cls, text: str) -> "Route":
        parts = text.split(":")
        if len(parts) not in (2, 3) or parts[1] not in ("A", "B", "C"):
            raise TestRunError(f"a configuration is <recognition>:<method>[:<first pass>], not {text!r}")
        first = parts[2] if len(parts) == 3 else None
        if first is not None and (parts[1] != "C" or first not in ("A", "B")):
            raise TestRunError(f"only method C has a first pass, A or B: {text!r}")
        return cls(parts[0], parts[1], first)

    def resolved(self) -> "Route":
        """With method C's first pass made explicit (B when the configuration has token times)."""
        from . import prepare, recognise

        if self.recognition not in recognise.CONFIGS:
            raise TestRunError(f"unknown recognition configuration {self.recognition}")
        if self.method == "B" and not recognise.CONFIGS[self.recognition].tokens:
            raise TestRunError(f"method B needs token times; {self.recognition} has none")
        if self.method == "C" and self.first_pass is None:
            return Route(self.recognition, "C", prepare.default_first_pass(self.recognition))
        return self

    @property
    def timing_name(self) -> str:
        """The timing file's name as ``prepare`` writes it (``timing/<name>.json``)."""
        from . import prepare

        name = f"{self.recognition}-{self.method}"
        if self.method == "C" and self.first_pass and self.first_pass != prepare.default_first_pass(self.recognition):
            name += f"-from-{self.first_pass}"
        return name

    def as_dict(self) -> dict:
        return {"recognition": self.recognition, "method": self.method, "first_pass": self.first_pass,
                "timing": self.timing_name}

    @classmethod
    def from_dict(cls, value: dict) -> "Route":
        return cls(value["recognition"], value["method"], value.get("first_pass"))


# The configurations currently recommended from the tuning set, and the others run for information
# (tools/scripts/tuning.sh's set).
DEFAULT_PREPARED = Route("tiny-phone", "C", "A")
DEFAULT_PHONE = Route("base-phone-tokens", "B")
DEFAULT_INFORMATION = [Route("tiny-phone", "A"), Route("base-phone-tokens", "A"), Route("base-phone-tokens", "C"),
                       Route("base-whole-tokens", "A"), Route("base-whole-tokens", "B"),
                       Route("base-whole-tokens", "C"), Route("medium-gpu", "A"), Route("medium-gpu", "C")]


# --- small helpers ---------------------------------------------------------------------------


def _now() -> str:
    return datetime.now(timezone.utc).replace(microsecond=0).isoformat()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()


def _read(path: Path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def _read_or_none(path: Path):
    try:
        return _read(path)
    except FileNotFoundError:
        return None


def _write(path: Path, value) -> Path:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(json.dumps(value, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    tmp.replace(path)
    return path


def _data(data_dir: Path | None) -> Path:
    return Path(data_dir) if data_dir else paths.data_dir()


def run_dir(run: str, data_dir: Path | None = None) -> Path:
    if not _RUN_NAME.match(run or ""):
        raise TestRunError(f"a run is named with letters, digits, '.', '_' and '-': not {run!r}")
    return _data(data_dir) / "testrun" / run


def _file_ref(path: Path, data: Path) -> dict:
    path = Path(path)
    try:
        shown = str(path.relative_to(data))
    except ValueError:
        shown = str(path)
    return {"path": shown, "sha256": sha256_file(path)}


# --- the tools, as one object the tests can replace ---------------------------------------------


class Tools:
    """What the procedure asks of the rest of the tools. Tests replace it."""

    def git_state(self) -> dict:
        """The commit, whether the whole tree is clean, and the Git trees of the code that runs
        (``TOOL_PATHS``) with whether they are clean."""

        def git(*args):
            return subprocess.run(["git", "-C", str(paths.REPO_ROOT), *args], capture_output=True, text=True)

        head = git("rev-parse", "HEAD")
        if head.returncode != 0:
            raise TestRunError(f"cannot read the Git commit of the tools: {head.stderr.strip()}")
        changes = [line for line in git("status", "--porcelain").stdout.splitlines() if line.strip()]
        tool_changes = [line for line in git("status", "--porcelain", "--", *TOOL_PATHS).stdout.splitlines()
                        if line.strip()]
        trees = {p: git("rev-parse", f"HEAD:{p}").stdout.strip() or None for p in TOOL_PATHS}
        return {"commit": head.stdout.strip(), "clean": not changes, "changes": changes, "trees": trees,
                "tools_clean": not tool_changes, "tools_changes": tool_changes}

    def checklist_sha256(self, checklist: str) -> str:
        return sha256_file(CHECKLIST_DOCS[checklist])

    def versions(self, checklist: str | None = None) -> dict:
        from . import check, match, pack, prepare, recognise, web_check, web_labels

        checklist = checklist or check.CHECKLIST_VERSION
        return {
            "tools": pack.tool_version(),
            "matcher": match.VERSION,
            "importer": prepare.importer_version(),
            "checklist": checklist,
            "checklist_sha256": self.checklist_sha256(checklist),
            "recogniser": recognise.PINNED_REVISION,
            "label_tool": web_labels.TOOL,
            "check_tool": web_check.TOOL,
            "score_tool": pack.tool_version(),
        }

    def describe_route(self, route: Route) -> dict:
        """What a timing of ``route`` must name: the recognition engine as ``recognise`` writes it,
        the matcher's version and thresholds, and for method C the pinned acoustic model."""
        from . import fetch, forced, match, recognise
        from . import audio as audio_module

        config = recognise.CONFIGS[route.recognition]
        if config.engine == recognise.FASTER:
            from .prepare import faster_revision

            engine = {"name": recognise.FASTER, "revision": faster_revision(), "mode": config.mode}
        else:
            binary = audio_module.build_dir() / "bin" / "whisper-cli"
            model = fetch.model_path(config.model)
            if not model.exists():
                raise TestRunError(f"the model {model} is not there: python -m libretto_tools.fetch model {config.model}")
            described = recognise.WhisperCli(binary, model, config.model).describe(config.tokens)
            pinned = fetch.MODELS.get(config.model, {}).get("sha256")
            if pinned and described["model_sha256"] != pinned:
                raise TestRunError(f"{model} has checksum {described['model_sha256']}, the pin is {pinned}")
            params = dict(described.get("params") or {})
            params["token_times"] = recognise.TOKEN_TIMES.replace("<model>", config.model) if config.tokens else None
            phone = config.mode == "phone"
            engine = {"name": described["name"], "revision": described["revision"], "model": described["model"],
                      "model_sha256": described["model_sha256"], "language": "en", "mode": config.mode,
                      "window_ms": recognise.CHUNK_MS if phone else None,
                      "lead_in_ms": recognise.LEAD_IN_MS if phone else None, "params": params}
        aligner = None
        if route.method == "C":
            m = forced.MODEL
            aligner = {"model": {"name": m["name"], "repo": m["repo"], "revision": m["revision"],
                                 "model_sha256": m["files"]["model.safetensors"]["sha256"],
                                 "files_sha256": {k: v["sha256"] for k, v in m["files"].items()}},
                       "params": forced.params_dict(forced.ForcedParams()), "first_pass": route.first_pass}
        return {"engine": engine, "matcher": {"version": match.VERSION, "params": match.Params().as_dict()},
                "aligner": aligner}

    def prepare(self, librivox_id, route: Route, say: Callable[[str], None]) -> Path:
        from . import prepare

        return prepare.prepare(str(librivox_id), route.recognition, route.method, say=say,
                               first=route.first_pass if route.method == "C" else None)

    def run_controls(self, librivox_id, route: Route, plan: dict, out_dir: Path, chapters: dict | None = None) -> dict:
        """The controls of ``plan`` (fixed.json ``controls[<id>]``) for one route. ``chapters``: the
        chapters the prepared route removed (``chapter``, ``chapter_within_file``), for the phone
        route; otherwise they are chosen by the rule."""
        from . import controls

        c = controls.Controls(librivox_id, route.recognition, route.method, out_dir=out_dir,
                              first=route.first_pass if route.method == "C" else None)
        results, timings = [], []

        def attempt(name, action):
            try:
                result = action()
            except Exception as error:  # noqa: BLE001 - a control with no result counts as failed
                results.append({"control": name, "passed": False, "error": f"{type(error).__name__}: {error}",
                                "change": None, "required": None, "checks": []})
                return None
            result = dict(result, control=name)
            results.append(result)
            if result.get("produced", {}).get("timing"):
                timings.append(result["produced"]["timing"])
            return result

        reference = None
        try:
            reference = c.reference()
            timings.append(str(c.out_dir / "reference.json"))
        except Exception as error:  # noqa: BLE001
            results.append({"control": "reference", "passed": False, "error": f"{type(error).__name__}: {error}",
                            "change": None, "required": "the recording matched as it stands", "checks": []})
        given = chapters or {}
        chosen, inside = given.get("chapter"), given.get("chapter_within_file")
        if reference is not None:
            if chosen is None:
                try:
                    chosen = controls.inner_chapter(c.edition, reference)
                except controls.ControlError as error:
                    results.append({"control": "chapter removed", "passed": False, "error": str(error),
                                    "change": None, "required": None, "checks": []})
            if chosen is not None:
                attempt("chapter removed", lambda: c.chapter_removed(chosen))
            if inside is None and not given:
                try:
                    inside = controls.inner_chapter(c.edition, reference, within_file=True)
                except controls.ControlError as error:
                    results.append({"control": "chapter removed within file", "applicable": False,
                                    "passed": None, "error": None, "change": None, "required": None,
                                    "checks": [], "detail": str(error)})
            elif inside is None:
                results.append({"control": "chapter removed within file", "applicable": False, "passed": None,
                                "error": None, "change": None, "required": None, "checks": [],
                                "detail": "not applicable on the prepared route"})
            if inside is not None and inside == chosen:
                results.append({"control": "chapter removed within file", "applicable": False, "passed": None,
                                "change": None, "required": None, "checks": [],
                                "detail": f"the rule chooses the same chapter, {inside}"})
            elif inside is not None:
                attempt("chapter removed within file", lambda: c.chapter_removed(inside, within_file=True))
            if len(c.recording.get("files") or []) < 2:
                results.append({"control": "wrong order", "applicable": False, "passed": None, "change": None,
                                "required": None, "checks": [], "detail": "the recording has one audio file"})
            else:
                attempt("wrong order", lambda: c.wrong_order(None))
            for gid in plan["different_text"]:
                attempt(f"different text {gid}", lambda gid=gid: c.different_text(int(gid)))
        report = {"format": 1, "librivox_id": librivox_id, "route": route.as_dict(), "chapter": chosen,
                  "chapter_within_file": inside,
                  "reference": str(c.out_dir / "reference.json") if reference is not None else None,
                  "controls": results}
        _write(Path(out_dir) / "report.json", report)
        return {"chapter": chosen, "chapter_within_file": inside, "results": results, "timings": timings}


# --- fix ---------------------------------------------------------------------------------------


def _works_from_testset(testset: Path, data: Path) -> tuple[list[dict], dict]:
    value = _read(testset)
    works = value.get("works") or []
    roles = [w.get("role") for w in works]
    if roles != ["test"] * 6 + ["reserve"] * 4:
        raise TestRunError(f"{testset} must list six test works and then four reserve works, in order")
    catalog = value.get("catalog") or {}
    manifest = data / "catalog" / str(catalog.get("date")) / "manifest.json"
    if not manifest.exists():
        raise TestRunError(f"the catalog copy {manifest} the list was chosen from is not there")
    actual = sha256_file(manifest)
    if actual != catalog.get("manifest_sha256"):
        raise TestRunError(f"the catalog copy's manifest {manifest} has checksum {actual}, but the list was "
                           f"chosen from {catalog.get('manifest_sha256')}")
    out = [{"rank": w["rank"], "batch": "test" if w["role"] == "test" else "reserve",
            "librivox_id": int(w["librivox_id"]), "gutenberg_id": w.get("gutenberg_id"), "title": w.get("title"),
            "authors": [a.get("name") if isinstance(a, dict) else a for a in w.get("authors") or []],
            "translators": w.get("translators") or []} for w in works]
    return out, {"date": catalog.get("date"), "manifest_sha256": actual, "testset": str(testset),
                 "testset_sha256": sha256_file(testset)}


def _works_given(works: list, reserve: list, data: Path) -> list[dict]:
    from . import match

    out = []
    for rank, (lid, batch) in enumerate([(w, "test") for w in works] + [(w, "reserve") for w in reserve], 1):
        recording = _read_or_none(data / "recordings" / str(lid) / "recording.json") or {}
        out.append({"rank": rank, "batch": batch, "librivox_id": int(lid),
                    "gutenberg_id": match._gutenberg_id(recording.get("url_text_source")),
                    "title": recording.get("title"), "authors": [], "translators": []})
    return out


def fix(run: str, kind: str, *, tools: Tools, works: list | None = None, reserve: list | None = None,
        testset: Path | None = None, other_texts: dict | None = None, prepared: Route = DEFAULT_PREPARED,
        phone: Route = DEFAULT_PHONE, information: list[Route] | None = None, confirmed: str | None = None,
        search_limit_s: int | None = None, max_passed_over: int | None = None,
        data_dir: Path | None = None, checklist: str | None = None) -> dict:
    """Write ``testrun/<run>/fixed.json`` and return it. ``checklist`` is the checklist version every
    work of the run is checked with (default: version 1)."""
    from . import check

    data = _data(data_dir)
    folder = run_dir(run, data)
    if kind not in KINDS:
        raise TestRunError(f"a run is of kind test or rehearsal, not {kind!r}")
    checklist = checklist or check.CHECKLIST_VERSION
    if checklist not in check.CHECKLISTS or checklist not in CHECKLIST_DOCS:
        raise TestRunError(f"there is no checklist {checklist!r}; the versions are {', '.join(check.CHECKLISTS)}")
    if (folder / "fixed.json").exists():
        raise TestRunError(f"run {run} is already fixed ({folder / 'fixed.json'}); a fixed record is never "
                           "changed. Abandon it and fix a new run.")
    git = tools.git_state()
    if not git["clean"]:
        raise TestRunError("the tools have uncommitted changes; commit them so that the fixed commit names the "
                           "code that runs: " + "; ".join(git.get("changes") or [])[:500])
    if kind == "test":
        if works or reserve:
            raise TestRunError("a test run takes its works from the list in testset.json, not from --work")
        if testset is None:
            raise TestRunError("a test run needs --testset <testset.json>")
        if not confirmed:
            raise TestRunError("a test run needs --confirmed <date>: the day the owner confirmed the rule, its "
                               "readings and the list of works")
        try:
            date.fromisoformat(confirmed)
        except ValueError:
            raise TestRunError(f"--confirmed wants a date like 2026-12-02, not {confirmed!r}") from None
        if search_limit_s is None or max_passed_over is None:
            raise TestRunError("a test run needs the pilot's labelling limits: --search-limit-s (how long to search "
                               "for one sentence) and --max-passed-over (how many sentences may be passed over)")
        chosen, catalog = _works_from_testset(Path(testset), data)
    else:
        if not works:
            raise TestRunError("a rehearsal needs its works: --work <librivox_id> (and --reserve <librivox_id>)")
        chosen, catalog = _works_given(list(works), list(reserve or []), data), None
        search_limit_s = 120 if search_limit_s is None else search_limit_s
        max_passed_over = 20 if max_passed_over is None else max_passed_over
    other_texts = {str(k): [int(g) for g in v] for k, v in (other_texts or {}).items()}
    missing = [str(w["librivox_id"]) for w in chosen if not other_texts.get(str(w["librivox_id"]))]
    if missing:
        raise TestRunError("every work needs a different text for its control (--other-text <librivox_id>=<gutenberg_id>): "
                           "missing for " + ", ".join(missing))
    same = [str(w["librivox_id"]) for w in chosen if w["gutenberg_id"] in other_texts[str(w["librivox_id"])]]
    if same:
        raise TestRunError("the different text of a work must not be its own text: " + ", ".join(same))
    unknown = sorted(set(other_texts) - {str(w["librivox_id"]) for w in chosen})
    if unknown:
        raise TestRunError("--other-text names works that are not in the run: " + ", ".join(unknown))
    prepared, phone = prepared.resolved(), phone.resolved()
    information = [r.resolved() for r in (DEFAULT_INFORMATION if information is None else information)]
    information = [r for r in information if r.timing_name not in (prepared.timing_name, phone.timing_name)]
    versions = tools.versions(checklist)

    def route(r: Route, accepts_by: str) -> dict:
        return dict(r.as_dict(), accepts_by=accepts_by, importer=versions["importer"], **tools.describe_route(r))

    seeds = {str(w["librivox_id"]): (f"{run}/{w['librivox_id']}" if kind == "test"
                                     else f"{run}/{w['librivox_id']}/rehearsal-labels-made-up-by-a-program")
             for w in chosen}
    from . import web_labels

    fixed = {
        "format": FORMAT,
        "tool": TOOL,
        "run": run,
        "kind": kind,
        "fixed_at": _now(),
        "confirmed": confirmed,
        "git": {"commit": git["commit"], "clean": True, "trees": git["trees"]},
        "works": chosen,
        "catalog": catalog,
        "versions": versions,
        "routes": {"prepared": route(prepared, "the check (checklist " + versions["checklist"] + ")"),
                   "phone": route(phone, "the matcher's own threshold, no human checking")},
        "information": [r.as_dict() for r in information],
        "labelling": {
            "seeds": seeds,
            "rules": "the seeded rules in the docstring of libretto_tools/web_labels.py, at the fixed commit",
            "tool": web_labels.TOOL,
            "main_needed": web_labels.MAIN_NEEDED,
            "passage_ms": web_labels.PASSAGE_MS,
            "middle_min_ms": web_labels.MIDDLE_MIN_MS,
            "repeat_share": f"1 in {web_labels.REPEAT_SHARE}",
            "repeat_wait_days": web_labels.REPEAT_WAIT.days,
            "search_limit_s": search_limit_s,
            "max_passed_over": max_passed_over,
        },
        "controls": {str(w["librivox_id"]): {
            "different_text": other_texts[str(w["librivox_id"])],
            "chapter_removed": {"rule": CHAPTER_RULE, "chapter": None},
            "wrong_order": {"rule": ORDER_RULE, "order": "reversed"},
        } for w in chosen},
        "thresholds": asdict(Thresholds()),
        "rule_readings": "docs/proposal.md section 11, 'How the tools read the rule', as implemented by "
                         "libretto_tools.score at the fixed commit",
        "checking": {"checklist": versions["checklist"], "checklist_sha256": versions["checklist_sha256"],
                     "document": _relative_doc(checklist),
                     "spot_checks_and_repairs": f"{_relative_doc(checklist)} version {versions['checklist']}"},
    }
    _write(folder / "fixed.json", fixed)
    return fixed


# --- reading a run -----------------------------------------------------------------------------


def load_fixed(run: str, data_dir: Path | None = None, *, live: bool = True) -> dict:
    folder = run_dir(run, data_dir)
    fixed = _read_or_none(folder / "fixed.json")
    if fixed is None:
        raise TestRunError(f"run {run} has not been fixed: python -m libretto_tools.testrun fix --run {run} ...")
    if live and (folder / "abandoned.json").exists():
        why = (_read(folder / "abandoned.json") or {}).get("reason")
        raise TestRunError(f"run {run} was abandoned ({why}); fix a new run")
    return fixed


def _batch_works(fixed: dict, batch: str) -> list[dict]:
    if batch not in BATCHES:
        raise TestRunError(f"a batch is test or reserve, not {batch!r}")
    return [w for w in fixed["works"] if w["batch"] == batch]


def _require_commit(fixed: dict, tools: Tools, step: str) -> dict:
    """The tools must be the fixed ones: the same Git trees of ``TOOL_PATHS``, with no uncommitted
    change in them. Another commit that changed only documents is the same tools."""
    git = tools.git_state()
    if not git["tools_clean"]:
        raise TestRunError(f"{step}: the tools have uncommitted changes ("
                           + "; ".join(git.get("tools_changes") or [])[:300]
                           + f"); the run is fixed at commit {fixed['git']['commit']}")
    differ = [p for p in TOOL_PATHS if (git.get("trees") or {}).get(p) != (fixed["git"].get("trees") or {}).get(p)]
    if differ:
        raise TestRunError(f"{step}: {', '.join(p + '/' if '.' not in p else p for p in differ)} at commit "
                           f"{git['commit']} differ from the run's fixed commit {fixed['git']['commit']}; check "
                           "that commit out (or fix a new run)")
    return git


def _decision(folder: Path) -> dict | None:
    return _read_or_none(folder / "decision.json")


def _review_path(data: Path, librivox_id, timing: str) -> Path:
    return data / "recordings" / str(librivox_id) / "review" / f"{timing}.json"


def _timing_path(data: Path, librivox_id, timing: str) -> Path:
    return data / "recordings" / str(librivox_id) / "timing" / f"{timing}.json"


# --- produce -----------------------------------------------------------------------------------


def _accepted(timing: dict) -> tuple[bool, list[str]]:
    from .pack import timing_acceptance

    return timing_acceptance(timing)


def verify_timing(route: dict, timing: dict) -> list[str]:
    """Every way ``timing`` was not made with the fixed ``route`` (fixed.json ``routes.<name>``)."""
    problems = []
    config = timing.get("config") or {}
    if timing.get("method") != route["method"]:
        problems.append(f"method {timing.get('method')}, fixed {route['method']}")
    if config.get("recognition") != route["recognition"]:
        problems.append(f"recognition {config.get('recognition')}, fixed {route['recognition']}")
    if config.get("version") != route["matcher"]["version"]:
        problems.append(f"matcher {config.get('version')}, fixed {route['matcher']['version']}")
    if config.get("params") != route["matcher"]["params"]:
        problems.append("the matcher's thresholds are not the fixed ones")
    engine = route.get("engine") or {}
    engines = config.get("engines") or []
    if len(engines) != 1 or any(engines[0].get(k) != v for k, v in engine.items()):
        problems.append("the recognition engine is not the fixed one: "
                        + "; ".join(f"{k} {e.get(k)!r}" for e in engines for k, v in engine.items() if e.get(k) != v)[:400])
    if (timing.get("edition") or {}).get("importer") != route.get("importer"):
        problems.append(f"importer {(timing.get('edition') or {}).get('importer')}, fixed {route.get('importer')}")
    if route["method"] == "C":
        aligner = config.get("aligner") or {}
        fixed_aligner = route.get("aligner") or {}
        model = aligner.get("model") or {}
        for key, value in (fixed_aligner.get("model") or {}).items():
            if model.get(key) != value:
                problems.append(f"acoustic model {key} {model.get(key)!r}, fixed {value!r}")
        if aligner.get("params") != fixed_aligner.get("params"):
            problems.append("the aligner's thresholds are not the fixed ones")
        if aligner.get("first_pass") != [route.get("first_pass")]:
            problems.append(f"first pass {aligner.get('first_pass')}, fixed {route.get('first_pass')}")
    return problems


def verify_recognitions(route: dict, data: Path, librivox_id) -> list[str]:
    """The recognition files a route read, against the fixed engine."""
    recording = _read_or_none(data / "recordings" / str(librivox_id) / "recording.json") or {}
    engine = route.get("engine") or {}
    problems = []
    for f in recording.get("files") or []:
        path = data / "recordings" / str(librivox_id) / "recognition" / f"{Path(f['name']).stem}.{route['recognition']}.json"
        doc = _read_or_none(path)
        if doc is None:
            problems.append(f"no recognition {path.name}")
            continue
        made = doc.get("engine") or {}
        wrong = [k for k, v in engine.items() if made.get(k) != v]
        if wrong:
            problems.append(f"{path.name}: {', '.join(wrong)} not the fixed ones")
    return problems


def _cpu_seconds() -> float:
    import resource

    own = resource.getrusage(resource.RUSAGE_SELF)
    children = resource.getrusage(resource.RUSAGE_CHILDREN)
    return own.ru_utime + own.ru_stime + children.ru_utime + children.ru_stime


def _run_route(tools: Tools, data: Path, librivox_id, route: dict, say) -> dict:
    lines: list[str] = []

    def tell(text):
        lines.append(text)
        say(f"  {text}")

    r = Route.from_dict(route)
    started, cpu = time.monotonic(), _cpu_seconds()
    out = {"timing": route["timing"], "steps": lines, "error": None, "accepted": None, "reasons": [],
           "sha256": None, "path": None}
    try:
        path = tools.prepare(librivox_id, r, tell)
        timing = _read(path)
        out["accepted"], out["reasons"] = _accepted(timing)
        out.update(path=str(Path(path).relative_to(data)) if Path(path).is_relative_to(data) else str(path),
                   sha256=sha256_file(path), not_as_fixed=verify_timing(route, timing)
                   + verify_recognitions(route, data, librivox_id) if "matcher" in route else [])
    except Exception as error:  # noqa: BLE001 - a tool that fails rejects the work, it does not stop the run
        out["error"] = f"{type(error).__name__}: {error}"
        out["traceback"] = traceback.format_exc(limit=6)
        tell(f"FAILED: {out['error']}")
    out["wall_s"] = round(time.monotonic() - started, 1)
    out["cpu_s"] = round(_cpu_seconds() - cpu, 1)
    return out


def _produce_work(fixed: dict, work: dict, tools: Tools, data: Path, folder: Path, say, commit: str) -> dict:
    lid = work["librivox_id"]
    routes = fixed["routes"]
    record = {"format": FORMAT, "librivox_id": lid, "gutenberg_id": work["gutenberg_id"], "started_at": _now(),
              "commit": commit, "routes": {}, "information": [], "controls": {}}
    say(f"{lid} {work.get('title') or ''}: prepared route {routes['prepared']['timing']}")
    record["routes"]["prepared"] = _run_route(tools, data, lid, routes["prepared"], say)
    say(f"{lid}: phone route {routes['phone']['timing']}")
    record["routes"]["phone"] = _run_route(tools, data, lid, routes["phone"], say)
    plan = fixed["controls"][str(lid)]
    chapters = None
    for name in ("prepared", "phone"):
        if record["routes"][name]["error"]:
            record["controls"][name] = {"results": [], "chapter": None,
                                        "error": "no timing: the route failed, so its controls have no result"}
            continue
        say(f"{lid}: controls of the {name} route")
        out = folder / "controls" / str(lid) / name
        try:
            result = tools.run_controls(lid, Route.from_dict(routes[name]), plan, out, chapters)
        except Exception as error:  # noqa: BLE001
            result = {"results": [], "chapter": None, "timings": [], "error": f"{type(error).__name__}: {error}"}
        problems = []
        for path in result.get("timings") or []:
            timing = _read_or_none(Path(path))
            if timing is not None:
                problems += [f"control {Path(path).parent.name}/{Path(path).name}: {p}"
                             for p in verify_timing(routes[name], timing)]
        result["not_as_fixed"] = problems
        report = out / "report.json"
        result["report"] = _file_ref(report, data) if report.exists() else None
        record["controls"][name] = result
        if name == "prepared" and result.get("chapter") is not None:
            chapters = {"chapter": result.get("chapter"), "chapter_within_file": result.get("chapter_within_file")}
    for info in fixed["information"]:
        say(f"{lid}: for information {info['timing']}")
        record["information"].append(_run_route(tools, data, lid, info, say))
    not_fixed = []
    for name in ("prepared", "phone"):
        not_fixed += [f"{name} route: {p}" for p in record["routes"][name].get("not_as_fixed") or []]
        not_fixed += [f"{name} route: {p}" for p in record["controls"][name].get("not_as_fixed") or []]
    record["not_as_fixed"] = not_fixed
    record["ran_as_fixed"] = not not_fixed
    record["status"] = "tool_failed" if record["routes"]["prepared"]["error"] else "produced"
    record["finished_at"] = _now()
    return record


def produce(run: str, batch: str = "test", *, tools: Tools, retry=None, data_dir: Path | None = None,
            say: Callable[[str], None] = print) -> dict:
    """Step 1 of the order of work for ``batch``. Returns the run's status."""
    data = _data(data_dir)
    fixed = load_fixed(run, data)
    folder = run_dir(run, data) / batch
    works = _batch_works(fixed, batch)
    if not works:
        raise TestRunError(f"run {run} has no {batch} works")
    git = _require_commit(fixed, tools, "produce")
    if (folder / "sealed.json").exists():
        raise TestRunError(f"the {batch} batch of run {run} is sealed; nothing more is produced for it")
    if batch == "reserve":
        decision = _decision(run_dir(run, data))
        last = (decision or {}).get("attempts", [{}])[-1].get("decision", {}).get("outcome") if decision else None
        if last != "extend":
            raise TestRunError("the reserve works are run only when the rule says extend after the test batch "
                               f"(the decision is {last or 'not made yet'})")
    started = [w["librivox_id"] for w in works
               if _review_path(data, w["librivox_id"], fixed["routes"]["prepared"]["timing"]).exists()]
    for work in works:
        lid = work["librivox_id"]
        path = folder / "produce" / f"{lid}.json"
        old = _read_or_none(path)
        if old is not None:
            if retry is None or str(retry) != str(lid):
                continue
            if old["status"] != "tool_failed":
                raise TestRunError(f"{lid} was produced; only a work whose tools failed is retried")
            if started:
                raise TestRunError(f"the check has begun ({', '.join(map(str, started))}); a failed work can be "
                                   "retried only before any work of the batch is checked")
        record = _produce_work(fixed, work, tools, data, folder, say, git["commit"])
        if old is not None:
            record["earlier_attempts"] = (old.get("earlier_attempts") or []) + [
                {k: old.get(k) for k in ("started_at", "finished_at", "status")}
                | {"error": old["routes"]["prepared"].get("error")}]
        _write(path, record)
        say(f"{lid}: {record['status']}" + ("" if record["ran_as_fixed"] else
                                             " (NOT as fixed: " + "; ".join(record["not_as_fixed"])[:300] + ")"))
    return status(run, data)


# --- status ------------------------------------------------------------------------------------


def _labels_stage(data: Path, librivox_id) -> str | None:
    from . import web_labels

    labels = _read_or_none(data / "labels" / f"{librivox_id}.json")
    if labels is None:
        return None
    try:
        book = web_labels.Book.load(data, librivox_id)
        return web_labels.page_state(book, web_labels.LabelStore(data, book).load())["stage"]
    except (web_labels.LabelError, OSError, ValueError, KeyError) as error:
        return f"unreadable: {error}"


def status(run: str, data_dir: Path | None = None) -> dict:
    """Where each work of the run stands, and the next step."""
    data = _data(data_dir)
    fixed = load_fixed(run, data, live=False)
    folder = run_dir(run, data)
    timing = fixed["routes"]["prepared"]["timing"]
    out = {"run": run, "kind": fixed["kind"], "abandoned": (folder / "abandoned.json").exists(), "batches": {},
           "decision": None, "next": None}
    decision = _decision(folder)
    if decision:
        out["decision"] = decision["attempts"][-1]["decision"]["outcome"]
        out["attempts"] = decision["attempts"][-1]["attempt"]
    for batch in BATCHES:
        works = _batch_works(fixed, batch)
        if not works:
            continue
        sealed = (folder / batch / "sealed.json").exists()
        rows = []
        for w in works:
            lid = w["librivox_id"]
            record = _read_or_none(folder / batch / "produce" / f"{lid}.json")
            review = _read_or_none(_review_path(data, lid, timing))
            if review is not None and (review.get("started_at") or "") < fixed["fixed_at"]:
                review = {"verdict": "begun before the run was fixed", "minutes": None}
            rows.append({
                "librivox_id": lid, "title": w.get("title"),
                "produced": record["status"] if record else None,
                "ran_as_fixed": record["ran_as_fixed"] if record else None,
                "check": (review.get("verdict") or f"{review.get('answered')}/{review.get('total')} answered")
                if review else None,
                "minutes": review.get("minutes") if review else None,
                "labels": _labels_stage(data, lid),
            })
        if sealed:
            for row in rows:
                row["seed"] = fixed["labelling"]["seeds"].get(str(row["librivox_id"]))
        out["batches"][batch] = {"works": rows, "sealed": sealed,
                                 "produced": sum(1 for r in rows if r["produced"]), "total": len(rows)}
    out["next"] = _next_step(fixed, out, run)
    return out


def _next_step(fixed: dict, state: dict, run: str) -> str:
    if state["abandoned"]:
        return "nothing: the run was abandoned"
    timing = fixed["routes"]["prepared"]["timing"]
    decision = state["decision"]
    if decision in ("go", "stop") or decision == "not_decided" and state.get("attempts", 1) >= 2:
        return f"read the written result: testrun/{run}/report.md"
    batches = ["test"]
    if decision == "extend" and "reserve" in state["batches"]:
        batches.append("reserve")
    for batch in batches:
        info = state["batches"].get(batch)
        if not info:
            continue
        if any(not r["produced"] for r in info["works"]):
            return f"produce the {batch} batch: python -m libretto_tools.testrun produce --run {run} --batch {batch}"
        if not info["sealed"]:
            early = [str(r["librivox_id"]) for r in info["works"] if r["labels"]]
            if early:
                return (f"move the labels of {', '.join(early)} away (labels/<id>.json): labels are made only after "
                        "the batch is sealed")
            old = [str(r["librivox_id"]) for r in info["works"] if "before the run" in str(r["check"])]
            if old:
                return (f"move the review records of {', '.join(old)} away (recordings/<id>/review/{timing}.json): "
                        "they were begun before the run was fixed; then check again")
            unchecked = [str(r["librivox_id"]) for r in info["works"]
                         if r["produced"] == "produced" and r["check"] not in ("accepted", "rejected")]
            if unchecked:
                return (f"check {', '.join(unchecked)} on the check page (python -m libretto_tools.web, /check/, "
                        f"timing {timing}), then seal")
            return f"seal: python -m libretto_tools.testrun seal --run {run} --batch {batch}"
        unlabelled = [str(r["librivox_id"]) for r in info["works"] if r["labels"] != "finished"]
        if unlabelled and decision != "not_decided":
            return f"label {', '.join(unlabelled)} (python -m libretto_tools.web, /label/), then decide"
    if decision == "not_decided":
        return f"repeat the measurement once, then decide again: python -m libretto_tools.testrun decide --run {run}"
    return f"decide: python -m libretto_tools.testrun decide --run {run}"


def status_text(state: dict) -> str:
    lines = [f"Run {state['run']} ({state['kind']})" + (" ABANDONED" if state["abandoned"] else "")]
    for batch, info in state["batches"].items():
        lines.append(f"\n{batch} batch: {info['produced']} of {info['total']} produced"
                     + (", sealed" if info["sealed"] else ""))
        lines.append(f"  {'work':>8}  {'produced':<12} {'as fixed':<9} {'check':<20} {'minutes':>7}  labels")
        for r in info["works"]:
            lines.append(f"  {r['librivox_id']:>8}  {str(r['produced'] or '-'):<12} "
                         f"{('yes' if r['ran_as_fixed'] else 'NO') if r['ran_as_fixed'] is not None else '-':<9} "
                         f"{str(r['check'] or '-'):<20} {str(r['minutes'] if r['minutes'] is not None else '-'):>7}  "
                         f"{r['labels'] or '-'}")
        if info["sealed"]:
            lines.append("  Labels are started with the seed the run fixed:")
            lines += [f"    {r['librivox_id']}: seed {r['seed']}" for r in info["works"]]
    if state["decision"]:
        lines.append(f"\nDecision so far: {state['decision']}")
    lines.append(f"\nNext: {state['next']}")
    return "\n".join(lines)


# --- seal --------------------------------------------------------------------------------------


def seal(run: str, batch: str = "test", *, tools: Tools, data_dir: Path | None = None) -> dict:
    """Fix the checked batch by its checksums and build the packs of its accepted works."""
    from . import pack as pack_module

    data = _data(data_dir)
    fixed = load_fixed(run, data)
    folder = run_dir(run, data) / batch
    works = _batch_works(fixed, batch)
    if (folder / "sealed.json").exists():
        raise TestRunError(f"the {batch} batch of run {run} is already sealed")
    git = _require_commit(fixed, tools, "seal")
    timing_name = fixed["routes"]["prepared"]["timing"]
    missing, unfinished, problems = [], [], []
    records = {}
    named = {}  # librivox_id -> the pack's `work` (formats.md section 5), named as `pack build` names it
    # A test run names its works from the catalog copy its list was chosen from; a rehearsal from the latest.
    catalog_date = (fixed.get("catalog") or {}).get("date")
    for w in works:
        lid = w["librivox_id"]
        record = _read_or_none(folder / "produce" / f"{lid}.json")
        if record is None:
            missing.append(str(lid))
            continue
        records[lid] = record
        if (data / "labels" / f"{lid}.json").exists():
            problems.append(f"{lid} has labels (labels/{lid}.json) before its batch is sealed; the check could have "
                            "leant on them")
        if record["status"] != "produced":
            continue
        review = _read_or_none(_review_path(data, lid, timing_name))
        if review is None or not review.get("finished_at") or review.get("verdict") not in ("accepted", "rejected"):
            unfinished.append(f"{lid} ({'not begun' if review is None else str(review.get('answered')) + ' of ' + str(review.get('total')) + ' answered'})")
            continue
        timing_sha = sha256_file(_timing_path(data, lid, timing_name))
        if (review.get("timing") or {}).get("sha256") != timing_sha or timing_sha != record["routes"]["prepared"]["sha256"]:
            problems.append(f"{lid}: the review record, the timing file and what produce recorded do not have one "
                            "checksum; the timing changed after it was produced or checked")
        if (review.get("started_at") or "") < fixed["fixed_at"]:
            problems.append(f"{lid}: its check was begun before the run was fixed ({review.get('started_at')}); move "
                            "the review record away and check again")
        if review.get("checklist") != fixed["checking"]["checklist"]:
            problems.append(f"{lid}: checked with checklist {review.get('checklist')}, the run fixed checklist "
                            f"{fixed['checking']['checklist']}")
        if review.get("verdict") == "accepted":
            try:
                found, date = pack_module.catalog_record(lid, catalog_date)
            except pack_module.PackError as error:
                problems.append(f"{lid}: {error.problems[0]}")
                continue
            if found is None:
                problems.append(f"{lid}: the catalog copy {date} has no record of it, so its pack cannot name its "
                                "work (title and authors)")
                continue
            recording = _read_or_none(data / "recordings" / str(lid) / "recording.json") or {}
            named[lid] = pack_module.work_of(recording, found)
    if missing:
        raise TestRunError("these works have not been produced: " + ", ".join(missing)
                           + f" (python -m libretto_tools.testrun produce --run {run} --batch {batch})")
    if unfinished:
        raise TestRunError("these works have no finished check of timing " + timing_name + ": " + ", ".join(unfinished)
                           + " (python -m libretto_tools.web, page /check/)")
    if problems:
        raise TestRunError("cannot seal: " + "; ".join(problems))
    sealed = {"format": FORMAT, "run": run, "batch": batch, "sealed_at": _now(), "commit": git["commit"],
              "works": {}}
    for w in works:
        lid = w["librivox_id"]
        record = records[lid]
        recording_path = data / "recordings" / str(lid) / "recording.json"
        recording = _read_or_none(recording_path) or {}
        edition_path = data / "texts" / str(w.get("gutenberg_id")) / "edition.json"
        entry = {"title": w.get("title"), "tool_failed": record["status"] == "tool_failed",
                 "error": record["routes"]["prepared"].get("error"), "verdict": "rejected", "reasons": [],
                 "review": None, "timing": None, "pack": None, "phone_timing": None, "information": {},
                 "controls": {}, "audio_ms": sum(int(f.get("duration_ms") or 0) for f in recording.get("files") or []),
                 "recording": _file_ref(recording_path, data) if recording_path.exists() else None,
                 "edition": _file_ref(edition_path, data) if edition_path.exists() else None}
        if entry["tool_failed"]:
            entry["reasons"] = ["a tool failed: " + str(entry["error"])]
        else:
            review_path = _review_path(data, lid, timing_name)
            review = _read(review_path)
            timing_path = _timing_path(data, lid, timing_name)
            entry["review"] = dict(_file_ref(review_path, data), record_sha256=pack_module.record_checksum(review),
                                   minutes=review.get("minutes"), counted_ms=review.get("counted_ms"),
                                   audio_ms=review.get("audio_ms"), started_at=review.get("started_at"),
                                   finished_at=review.get("finished_at"))
            entry["timing"] = _file_ref(timing_path, data)
            entry["verdict"] = review["verdict"]
            entry["reasons"] = list(review.get("reasons") or [])
            if review["verdict"] == "accepted":
                timing = _read(timing_path)
                edition_path = data / "texts" / str((timing.get("edition") or {}).get("gutenberg_id")) / "edition.json"
                try:
                    built = pack_module.build_from_review(_read(edition_path), recording, timing, review,
                                                          timing_sha256=sha256_file(timing_path), work=named[lid])
                    refused = pack_module.validate_pack(built)
                except pack_module.PackError as error:
                    refused = error.problems
                if refused:
                    entry["verdict"] = "rejected"
                    entry["reasons"] = ["the check accepted it, but the pack is refused: " + "; ".join(refused)]
                else:
                    out = folder / "packs" / f"{lid}.edition-pack.json"
                    out.parent.mkdir(parents=True, exist_ok=True)
                    out.write_text(json.dumps(built, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
                    entry["pack"] = _file_ref(out, data)
        phone = record["routes"]["phone"]
        if phone.get("path"):
            entry["phone_timing"] = _file_ref(data / phone["path"], data)
        for info in record["information"]:
            if info.get("path"):
                entry["information"][info["timing"]] = _file_ref(data / info["path"], data)
        for name, result in record["controls"].items():
            if result.get("report"):
                entry["controls"][name] = result["report"]
        sealed["works"][str(lid)] = entry
    _write(folder / "sealed.json", sealed)
    return sealed


def _changed_after_seal(sealed: dict, data: Path) -> list[str]:
    changed = []
    for lid, entry in sealed["works"].items():
        refs = [entry.get(k) for k in ("review", "timing", "pack", "phone_timing", "recording", "edition")]
        refs += list((entry.get("information") or {}).values()) + list((entry.get("controls") or {}).values())
        for ref in refs:
            if not ref:
                continue
            path = Path(ref["path"])
            path = path if path.is_absolute() else data / path
            if not path.exists() or sha256_file(path) != ref["sha256"]:
                changed.append(f"{lid}: {ref['path']}")
    return changed


# --- the label guard ---------------------------------------------------------------------------

_UNSET = object()


def label_guard(data_dir: Path, librivox_id, seed=_UNSET) -> str | None:
    """None when the labelling tool may write labels for ``librivox_id``; otherwise why not.

    A recording that belongs to no run (the pilot) is never held up. A work of a run that is not
    abandoned may be labelled only once its batch is sealed, and only with the seed the run fixed."""
    base = Path(data_dir) / "testrun"
    if not base.is_dir():
        return None
    holding = []
    for folder in sorted(p for p in base.iterdir() if p.is_dir()):
        fixed = _read_or_none(folder / "fixed.json")
        if fixed is None or (folder / "abandoned.json").exists():
            continue
        for w in fixed.get("works") or []:
            if str(w.get("librivox_id")) == str(librivox_id):
                holding.append((folder, fixed, w))
    if not holding:
        return None
    if len(holding) > 1:
        return (f"recording {librivox_id} belongs to the runs {', '.join(f.name for f, _, _ in holding)}; abandon all "
                "but one (python -m libretto_tools.testrun abandon) before labelling it")
    folder, fixed, work = holding[0]
    if not (folder / work["batch"] / "sealed.json").exists():
        return (f"recording {librivox_id} belongs to the {work['batch']} batch of test run {folder.name}, which is not "
                "sealed yet: labels are made only after every work of the batch has been checked and the batch "
                f"sealed (python -m libretto_tools.testrun seal --run {folder.name} --batch {work['batch']}), so that "
                "no check can lean on a label")
    wanted = (fixed.get("labelling") or {}).get("seeds", {}).get(str(librivox_id))
    if seed is not _UNSET and wanted is not None and seed != wanted:
        return f"test run {folder.name} fixed the seed of recording {librivox_id} as {wanted!r}; start with that seed"
    return None


def fixed_checklist(data_dir: Path, librivox_id, timing: str) -> tuple[str, str] | None:
    """(run, checklist version) when a run that is not abandoned lists ``librivox_id`` and checks the
    timing ``timing`` (its prepared route's); None otherwise. The check page then uses that version,
    so that a work of a run is checked with the checklist the run fixed."""
    base = Path(data_dir) / "testrun"
    if not base.is_dir():
        return None
    for folder in sorted(p for p in base.iterdir() if p.is_dir()):
        fixed = _read_or_none(folder / "fixed.json")
        if fixed is None or (folder / "abandoned.json").exists():
            continue
        if ((fixed.get("routes") or {}).get("prepared") or {}).get("timing") != timing:
            continue
        if any(str(w.get("librivox_id")) == str(librivox_id) for w in fixed.get("works") or []):
            return folder.name, str((fixed.get("checking") or {}).get("checklist") or "1")
    return None


def abandon(run: str, reason: str, data_dir: Path | None = None) -> Path:
    load_fixed(run, data_dir)
    if not (reason or "").strip():
        raise TestRunError("say why the run is abandoned (--reason)")
    return _write(run_dir(run, data_dir) / "abandoned.json", {"abandoned_at": _now(), "reason": reason})


# --- decide ------------------------------------------------------------------------------------


def within_limits(labels: dict, report: dict, *, max_passed_over: int) -> tuple[int, int]:
    """(marked, hits) of the main score counting only the sentences marked before more than
    ``max_passed_over`` sentences of the main list had been passed over (the pilot's limit)."""
    from .score_measures import main_answers

    main = report.get("main") or {}
    missed = {m.get("sentence") for m in main.get("misses") or []}
    needed = main.get("marked") or 0
    marked = hits = passed = 0
    for item in main_answers(labels):
        if item.get("status") == "marked":
            if marked >= needed:
                break
            marked += 1
            hits += item.get("sentence") not in missed
        else:
            passed += 1
            if passed > max_passed_over:
                return 0, 0
    return min(marked, main.get("marked") or 0), min(hits, main.get("hits") or 0)


def _empty_placement(recording: dict):
    from .score_measures import Placement

    names = [f["name"] for f in recording.get("files") or []]
    return Placement(names, {n: [] for n in names}, {n: [] for n in names}, {}, "nothing produced")


def _score(edition, labels, placement, work, source, out: Path) -> Path:
    from .score import score_work

    report = score_work(edition, labels, placement, work=work, source=source)
    return _write(out, report)


def decide(run: str, *, tools: Tools, data_dir: Path | None = None) -> dict:
    """Score the sealed batches, apply the rule and write the report."""
    from . import score as score_module
    from . import web_labels
    from .score_measures import Placement
    from .score_rule import decide as apply_rule

    data = _data(data_dir)
    fixed = load_fixed(run, data)
    folder = run_dir(run, data)
    _require_commit(fixed, tools, "decide")
    previous = _decision(folder) or {"format": FORMAT, "run": run, "attempts": []}
    batches = ["test"]
    last = previous["attempts"][-1] if previous["attempts"] else None
    attempt = 1
    if last is not None:
        outcome = last["decision"]["outcome"]
        if outcome == "extend":
            if not (folder / "reserve" / "sealed.json").exists():
                raise TestRunError("the rule said extend: produce, check and seal the reserve batch first "
                                   f"(python -m libretto_tools.testrun produce --run {run} --batch reserve)")
            batches = ["test", "reserve"]
            attempt = last["attempt"]
        elif outcome == "not_decided" and last["attempt"] < 2:
            attempt = 2
        else:
            raise TestRunError(f"run {run} is already decided ({outcome}); "
                               f"python -m libretto_tools.testrun report --run {run} renders the report again")
    seal_records = {}
    for batch in batches:
        sealed = _read_or_none(folder / batch / "sealed.json")
        if sealed is None:
            raise TestRunError(f"the {batch} batch is not sealed (python -m libretto_tools.testrun seal --run {run} "
                               f"--batch {batch})")
        changed = _changed_after_seal(sealed, data)
        if changed:
            raise TestRunError("these files changed after the seal: " + "; ".join(changed))
        seal_records[batch] = sealed
    limits = fixed["labelling"]
    seeds = limits["seeds"]
    problems, notes = [], []
    labels_by_work = {}
    for batch in batches:
        for w in _batch_works(fixed, batch):
            lid = str(w["librivox_id"])
            edition = _work_edition(data, w)
            if edition is None:
                notes.append(f"{lid}: no edition was imported, so the work cannot be labelled; it counts as rejected "
                             "and is left out of step 1")
                continue
            labels = _read_or_none(data / "labels" / f"{lid}.json")
            if labels is None:
                problems.append(f"{lid} has no labels")
                continue
            stage = _labels_stage(data, lid)
            if stage != "finished":
                problems.append(f"the labels of {lid} are not finished (stage {stage})")
            if labels.get("seed") != seeds.get(lid):
                problems.append(f"the labels of {lid} were started with seed {labels.get('seed')!r}, the run fixed "
                                f"{seeds.get(lid)!r}")
            if (labels.get("started_at") or "") < seal_records[batch]["sealed_at"]:
                problems.append(f"the labels of {lid} were started before the batch was sealed")
            if labels.get("repeats_early"):
                (problems if fixed["kind"] == "test" else notes).append(
                    f"the repeats of {lid} were begun before a week had passed")
            long = [i for i, item in enumerate(labels.get("items") or [])
                    if (item.get("spent_ms") or 0) > limits["search_limit_s"] * 1000]
            if long:
                notes.append(f"{lid}: {len(long)} answer(s) took longer than the search limit of "
                             f"{limits['search_limit_s']} s (items {', '.join(map(str, long[:10]))})")
            labels_by_work[lid] = (labels, edition)
    if problems:
        raise TestRunError("the labels are not ready: " + "; ".join(problems))

    out = folder / "decide"
    rows: dict[str, list] = {"test": [], "reserve": [], "phone": []}
    controls, phone_controls = {}, {}
    ran_as_fixed, not_fixed = True, []
    scored = {}
    for batch in batches:
        sealed = seal_records[batch]
        for w in _batch_works(fixed, batch):
            lid = str(w["librivox_id"])
            record = _read(folder / batch / "produce" / f"{lid}.json")
            entry = sealed["works"][lid]
            if not record["ran_as_fixed"]:
                ran_as_fixed = False
                not_fixed += [f"{lid}: {p}" for p in record["not_as_fixed"]]
            for route in ("prepared", "phone") if batch == "test" else ("prepared",):
                target = controls if route == "prepared" else phone_controls
                if record["routes"][route].get("error"):
                    notes.append(f"{lid}: the {route} route failed, so the work is rejected on it and its controls "
                                 "were not run")
                    continue
                results = (record["controls"].get(route) or {}).get("results") or []
                if not results:
                    target[f"{lid} controls"] = False  # a control with no result counts as failed
                for result in results:
                    if result.get("applicable") is False:
                        continue
                    target[f"{lid} {result['control']}"] = bool(result.get("passed"))
            if lid not in labels_by_work:
                row = {"work": lid, "accepted": False, "marked": 0, "hits": 0, "labellable": False,
                       "checking_minutes": 0, "audio_hours": 0}
                rows[batch].append(row)
                if batch == "test":
                    rows["phone"].append(dict(row))
                continue
            labels, edition = labels_by_work[lid]
            recording = _read(data / "recordings" / lid / "recording.json")
            accepted = entry["verdict"] == "accepted" and entry.get("pack") is not None
            if accepted:
                pack_path = data / entry["pack"]["path"]
                placement = Placement.from_pack(_read(pack_path))
                source = {"kind": "pack", "name": "sealed", "path": str(pack_path), "route": "prepared"}
            elif entry.get("timing"):
                placement = Placement.from_timing(_read(data / entry["timing"]["path"]))
                source = {"kind": "timing", "name": fixed["routes"]["prepared"]["timing"], "route": "prepared"}
            else:
                placement = _empty_placement(recording)
                source = {"kind": "nothing produced", "name": "tool failed", "route": "prepared"}
            reports = {"prepared": _score(edition, labels, placement, lid, source, out / "scores" / lid / "prepared.json")}
            phone_ref = entry.get("phone_timing")
            if batch == "test":
                if phone_ref:
                    phone_timing = _read(data / phone_ref["path"])
                    phone_placement = Placement.from_timing(phone_timing)
                    phone_accepted = _accepted(phone_timing)[0]
                else:
                    phone_placement, phone_accepted = _empty_placement(recording), False
                reports["phone"] = _score(edition, labels, phone_placement, lid,
                                          {"kind": "timing", "name": fixed["routes"]["phone"]["timing"], "route": "phone"},
                                          out / "scores" / lid / "phone.json")
            for name, ref in (entry.get("information") or {}).items():
                reports[name] = _score(edition, labels, Placement.from_timing(_read(data / ref["path"])), lid,
                                       {"kind": "timing", "name": name, "route": "information"},
                                       out / "scores" / lid / f"{name}.json")
            scored[lid] = {k: str(v.relative_to(out)) for k, v in reports.items()}
            review = entry.get("review") or {}
            prepared_report = _read(reports["prepared"])
            marked, hits = within_limits(labels, prepared_report, max_passed_over=limits["max_passed_over"])
            row = {"report": str(reports["prepared"].relative_to(out)), "work": lid, "accepted": accepted,
                   "checking_minutes": round((review.get("counted_ms") or 0) / 60_000, 4),
                   "audio_hours": round(entry["audio_ms"] / 3_600_000, 6) if accepted else 0}
            if (marked, hits) != ((prepared_report.get("main") or {}).get("marked"),
                                  (prepared_report.get("main") or {}).get("hits")):
                row.update(marked=marked, hits=hits)
                notes.append(f"{lid}: more than {limits['max_passed_over']} sentences of the main list were passed "
                             "over before 30 were marked, so the work's main score is not valid")
            rows[batch].append(row)
            if batch == "test":
                phone_report = _read(reports["phone"])
                p_marked, p_hits = within_limits(labels, phone_report, max_passed_over=limits["max_passed_over"])
                prow = {"report": str(reports["phone"].relative_to(out)), "work": lid, "accepted": phone_accepted}
                if (p_marked, p_hits) != ((phone_report.get("main") or {}).get("marked"),
                                          (phone_report.get("main") or {}).get("hits")):
                    prow.update(marked=p_marked, hits=p_hits)
                rows["phone"].append(prow)
    batch_file = {
        "run": run,
        "attempt": attempt,
        "test": rows["test"],
        "reserve": rows["reserve"] if "reserve" in batches else None,
        "controls": controls,
        "phone": rows["phone"],
        "phone_controls": phone_controls,
        "tools_ran_as_fixed": ran_as_fixed,
        "thresholds": fixed["thresholds"],
    }
    batch_path = _write(out / "batch.json", batch_file)
    batch_obj, thresholds = score_module.load_batch(batch_file, out)
    result = apply_rule(batch_obj, thresholds)
    entry = {"attempt": attempt, "batches": batches, "decided_at": _now(), "batch": str(batch_path.relative_to(folder)),
             "batch_sha256": sha256_file(batch_path), "decision": result, "notes": notes,
             "not_as_fixed": not_fixed, "scores": scored,
             "conditions": rule_conditions(batch_obj, thresholds)}
    previous["attempts"].append(entry)
    _write(folder / "decision.json", previous)
    report(run, data)
    return entry


def _work_edition(data: Path, work: dict) -> dict | None:
    gid = work.get("gutenberg_id")
    if gid is None:
        recording = _read_or_none(data / "recordings" / str(work["librivox_id"]) / "recording.json") or {}
        from . import match

        gid = match._gutenberg_id(recording.get("url_text_source"))
    return _read_or_none(data / "texts" / str(gid) / "edition.json") if gid is not None else None


# --- the conditions of the rule, each with its value (for the written result) -------------------


def rule_conditions(batch: Batch, t: Thresholds) -> list[dict]:
    """Every condition of the rule with its value, in the order of the steps. The outcome is
    ``score_rule.decide``'s; this is the table of the written result."""
    from fractions import Fraction

    rows = []

    def add(step, condition, value, passes, work=None):
        rows.append({"step": step, "condition": condition, "value": value, "passes": passes, "work": work})

    def share(h, m):
        return Fraction(h, m) if m else None

    def pct(s):
        return "no score" if s is None else f"{float(s) * 100:.1f}%"

    def at_least(s, threshold):
        return s is not None and s >= Fraction(str(threshold))

    def controls_row(step, condition, results):
        if not results:
            add(step, condition, "no control results", False)
            return
        failed = [name for name, ok in results.items() if not ok]
        value = f"{len(results) - len(failed)} of {len(results)}" + (
            "; not: " + ", ".join(failed) if failed else "")
        add(step, condition, value, not failed)

    def validity(works, label):
        reps = sum(w.repeats for w in works)
        agree = sum(w.repeats_agree for w in works)
        add(1, f"{label}repeated labels agree (at least {t.repeat_agreement:.0%}, and some repeated)",
            f"{agree} of {reps}", reps > 0 and at_least(share(agree, reps), t.repeat_agreement))
        for w in works:
            if not getattr(w, "labellable", True):
                continue
            add(1, f"{t.marked_per_work} sentences marked", w.marked, w.marked >= t.marked_per_work, w.work)
            add(1, "five-minute passage labelled", "yes" if w.longest_wrong_ms is not None else "no",
                w.longest_wrong_ms is not None, w.work)
            add(1, "file boundaries labelled", w.placements_checked, w.placements_checked > 0, w.work)

    def prepared(works, minimum, label):
        accepted = [w for w in works if w.accepted]
        add(2, f"{label}at least {minimum} works accepted by the check", f"{len(accepted)} of {len(works)}",
            len(accepted) >= minimum)
        for w in accepted:
            add(2, "no skip overlaps book content", w.skips_into_book, w.skips_into_book == 0, w.work)
            add(2, "every sampled placement right", f"{w.placements_right} of {w.placements_checked}",
                w.placements_right == w.placements_checked, w.work)
            add(2, f"at least the {t.work_floor:.0%} floor", pct(share(w.hits, w.marked)),
                at_least(share(w.hits, w.marked), t.work_floor), w.work)
            add(2, f"screen wrong at most {t.max_wrong_ms / 1000:g} s at a stretch",
                None if w.longest_wrong_ms is None else f"{w.longest_wrong_ms / 1000:.1f} s",
                w.longest_wrong_ms is None or w.longest_wrong_ms <= t.max_wrong_ms, w.work)
        controls_row(2, "every control gave its stated result", batch.controls)
        hours = sum(w.audio_hours for w in accepted)
        minutes = sum(w.checking_minutes for w in works)
        cost = minutes / hours if hours else None
        add(2, f"checking cost at most {t.max_minutes_per_hour:g} minutes per accepted hour",
            "no accepted audio" if cost is None else f"{cost:.2f} ({minutes:.2f} min over {hours:.2f} h)",
            cost is not None and cost <= t.max_minutes_per_hour)

    validity(batch.test, "")
    if not batch.tools_ran_as_fixed:
        add(1, "the tools ran as fixed", "no", False)
    else:
        add(1, "the tools ran as fixed", "yes", True)
    prepared(batch.test, t.min_accepted, "")
    accepted = [w for w in batch.test if w.accepted]
    s = share(sum(w.hits for w in accepted), sum(w.marked for w in accepted))
    add(3, f"score over the accepted works: go at {t.go:.0%}, extend from {t.extend_from:.0%}", pct(s),
        at_least(s, t.go))
    if batch.reserve is not None:
        validity(batch.reserve, "reserve: ")
        prepared(batch.test + batch.reserve, t.min_accepted_with_reserve, "all ten: ")
        both = [w for w in batch.test + batch.reserve if w.accepted]
        s = share(sum(w.hits for w in both), sum(w.marked for w in both))
        add(3, f"score over the accepted works of all ten: go at {t.go:.0%}", pct(s), at_least(s, t.go))
    if batch.phone is not None:
        phone = [w for w in batch.phone if w.accepted]
        add(4, f"phone route: at least {t.phone_min_accepted} works accepted by its threshold",
            f"{len(phone)} of {len(batch.phone)}", len(phone) >= t.phone_min_accepted)
        s = share(sum(w.hits for w in phone), sum(w.marked for w in phone))
        add(4, f"phone route: score over its accepted works at least {t.phone_go:.0%}", pct(s), at_least(s, t.phone_go))
        for w in phone:
            add(4, "phone: every sampled placement right", f"{w.placements_right} of {w.placements_checked}",
                w.placements_right == w.placements_checked, w.work)
            add(4, f"phone: at least the {t.work_floor:.0%} floor", pct(share(w.hits, w.marked)),
                at_least(share(w.hits, w.marked), t.work_floor), w.work)
            add(4, f"phone: screen wrong at most {t.max_wrong_ms / 1000:g} s",
                None if w.longest_wrong_ms is None else f"{w.longest_wrong_ms / 1000:.1f} s",
                w.longest_wrong_ms is None or w.longest_wrong_ms <= t.max_wrong_ms, w.work)
        controls_row(4, "phone: every control gave its stated result", batch.phone_controls)
    return rows


# --- the written result ------------------------------------------------------------------------


def _fmt_s(ms):
    return "-" if ms is None else f"{ms / 1000:+.2f} s" if ms < 0 else f"{ms / 1000:.2f} s"


def _pct(main):
    if not main or not main.get("marked"):
        return "-"
    return f"{main['hits']}/{main['marked']} ({main['hits'] / main['marked'] * 100:.0f}%)"


def report(run: str, data_dir: Path | None = None) -> Path:
    """Write ``testrun/<run>/report.md`` from the decision and the score reports; returns its path."""
    data = _data(data_dir)
    fixed = load_fixed(run, data, live=False)
    folder = run_dir(run, data)
    decision = _decision(folder)
    if decision is None:
        raise TestRunError(f"run {run} has not been decided: python -m libretto_tools.testrun decide --run {run}")
    last = decision["attempts"][-1]
    result = last["decision"]
    out = folder / "decide"
    lines = []
    title = "Phase 0 test: written result" if fixed["kind"] == "test" else "Phase 0 test procedure: REHEARSAL"
    lines.append(f"# {title} (run {run})")
    lines.append("")
    if fixed["kind"] == "rehearsal":
        lines.append("**REHEARSAL.** This run rehearses the procedure on tuning recordings. The check was done by a "
                     "program standing in for the person and the labels were made up by a program from a timing "
                     "that the scored configurations did not produce. The scores, the checking cost and the outcome "
                     "below mean nothing about the product; only that every step ran.")
        lines.append("")
    lines.append(f"- Fixed at {fixed['fixed_at']}, tools at commit `{fixed['git']['commit']}`"
                 + (f"; rule and list confirmed by the owner on {fixed['confirmed']}" if fixed.get("confirmed") else ""))
    if fixed.get("catalog"):
        lines.append(f"- Works chosen from catalog copy {fixed['catalog']['date']} (manifest SHA-256 "
                     f"`{fixed['catalog']['manifest_sha256']}`), list `{fixed['catalog']['testset_sha256']}`")
    for name in ("prepared", "phone"):
        r = fixed["routes"][name]
        lines.append(f"- {name.capitalize()} route: recognition `{r['recognition']}`, method {r['method']}"
                     + (f" (first pass {r['first_pass']})" if r.get("first_pass") else "")
                     + f", timing `{r['timing']}`; accepted by {r['accepts_by']}")
    lines.append(f"- Decided at {last['decided_at']}, attempt {last['attempt']}, batches: {', '.join(last['batches'])}")
    lines.append("")
    words = {"go": "GO", "extend": "EXTEND (run the reserve once)", "stop": "STOP", "not_decided": "NOT DECIDED"}
    lines.append("## Outcome")
    lines.append("")
    lines.append(f"**Prepared route: {words.get(result['outcome'], result['outcome'])}** (step {result['step']}).")
    lines.append("")
    lines += [f"- {r}" for r in result["reasons"]]
    phone = result.get("phone")
    lines.append("")
    if phone:
        lines.append(f"**Phone route: {phone['outcome'].upper()}.**")
        lines.append("")
        lines += [f"- {r}" for r in phone["reasons"]]
    else:
        lines.append("**Phone route:** not considered (it is considered only after a go).")
    lines.append("")
    lines.append("## The rule, condition by condition")
    lines.append("")
    lines.append("| Step | Condition | Work | Value | Met |")
    lines.append("|---|---|---|---|---|")
    for c in last["conditions"]:
        lines.append(f"| {c['step']} | {c['condition']} | {c['work'] or 'all'} | {c['value']} | "
                     f"{'yes' if c['passes'] else 'NO'} |")
    lines.append("")
    batch = _read(folder / last["batch"])
    lines.append("## Measurements per work")
    lines.append("")
    lines.append("Prepared route: an accepted work is scored as its sealed pack, a rejected one as its timing as the "
                 "tools produced it. Errors are the timing's start minus the listener's mark.")
    lines.append("")
    lines.append("| Work | Title | Check | Minutes | Hours | Main score | Median error | 95% within | Longest wrong | "
                 "Placements | Skips into text | Coarse 95% (s / words) | Phone accepted | Phone score |")
    lines.append("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
    titles = {str(w["librivox_id"]): w.get("title") or "" for w in fixed["works"]}
    sealed = {b: _read_or_none(folder / b / "sealed.json") or {"works": {}} for b in BATCHES}
    phone_rows = {r["work"]: r for r in batch.get("phone") or []}
    every = [("test", r) for r in batch["test"]] + [("reserve", r) for r in batch.get("reserve") or []]
    for which, row in every:
        lid = row["work"]
        entry = sealed[which]["works"].get(lid, {})
        rep = _read_or_none(out / row["report"]) if row.get("report") else None
        main = (rep or {}).get("main") or {}
        passage = (rep or {}).get("passage") or {}
        placement = (rep or {}).get("placement") or {}
        coarse = (rep or {}).get("coarse") or {}
        skips = (rep or {}).get("skips") or {}
        prow = phone_rows.get(lid)
        prep = _read_or_none(out / prow["report"]) if prow and prow.get("report") else None
        minutes = ((entry.get("review") or {}).get("counted_ms") or 0) / 60_000
        lines.append(
            f"| {lid} | {titles.get(lid, '')}{' (reserve)' if which == 'reserve' else ''} | "
            f"{entry.get('verdict', '-')}{' (tool failed)' if entry.get('tool_failed') else ''} | {minutes:.2f} | "
            f"{entry.get('audio_ms', 0) / 3_600_000:.2f} | {_pct(main)} | {_fmt_s(main.get('median_error_ms'))} | "
            f"{_fmt_s(main.get('p95_abs_error_ms')) if main.get('p95_abs_error_ms') is not None else ('more than 5% not placed' if main else '-')} | "
            f"{_fmt_s(passage.get('longest_wrong_ms')) if passage.get('measured') else '-'} | "
            f"{placement.get('right', '-')}/{placement.get('checked', '-')} | {len(skips.get('overlapping') or []) if skips else '-'} | "
            f"{_fmt_s(coarse.get('p95_abs_error_ms'))} / {coarse.get('p95_abs_error_words', '-')} | "
            f"{('yes' if prow.get('accepted') else 'no') if prow else '-'} | {_pct((prep or {}).get('main'))} |")
    lines.append("")
    lines.append("## Together")
    lines.append("")
    pooled, every_work = result.get("pooled"), result.get("pooled_all_works")
    if pooled and pooled.get("marked"):
        lines.append(f"- Main score over the accepted works: {pooled['hits']} of {pooled['marked']} "
                     f"({pooled['share'] * 100:.1f}%).")
    if every_work and every_work.get("marked"):
        lines.append(f"- Main score over all works as the tools produced them: {every_work['hits']} of "
                     f"{every_work['marked']} ({every_work['share'] * 100:.1f}%).")
    accepted_rows = [r for _, r in every if r.get("accepted")]
    hours = sum(r.get("audio_hours") or 0 for r in accepted_rows)
    minutes = sum(r.get("checking_minutes") or 0 for _, r in every)
    lines.append(f"- Checking cost: {minutes:.2f} minutes of checking over {hours:.2f} accepted hours of audio"
                 + (f" = {minutes / hours:.2f} minutes per accepted hour" if hours else "") + " (all checking time, "
                 "rejected works included; hours are the whole length of each accepted recording's audio files).")
    if phone:
        pp = phone.get("pooled") or {}
        if pp.get("marked"):
            lines.append(f"- Phone route over its accepted works: {pp['hits']} of {pp['marked']} "
                         f"({pp['share'] * 100:.1f}%).")
    lines.append("")
    lines.append("## Controls")
    lines.append("")
    lines.append("| Work | Route | Control | Change | Result |")
    lines.append("|---|---|---|---|---|")
    for which in BATCHES:
        for w in _batch_works(fixed, which):
            record = _read_or_none(folder / which / "produce" / f"{w['librivox_id']}.json")
            if not record:
                continue
            for route in ("prepared", "phone"):
                res = record["controls"].get(route) or {}
                if res.get("error") and not res.get("results"):
                    lines.append(f"| {w['librivox_id']} | {route} | all | - | NO RESULT: {res['error']} |")
                for c in res.get("results") or []:
                    if c.get("applicable") is False:
                        verdict = f"not applicable ({c.get('detail')})"
                    elif c.get("error"):
                        verdict = f"NO RESULT: {c['error']}"
                    else:
                        verdict = "gave its stated result" if c.get("passed") else "DID NOT give its stated result"
                    change = (c.get("change") or "-").replace("|", "/")
                    lines.append(f"| {w['librivox_id']} | {route} | {c['control']} | {change[:160]} | {verdict} |")
    lines.append("")
    lines.append("## For information: the other configurations")
    lines.append("")
    names = [i["timing"] for i in fixed["information"]]
    lines.append("| Work | " + " | ".join(names) + " |")
    lines.append("|---|" + "---|" * len(names))
    for lid, reports in (last.get("scores") or {}).items():
        cells = []
        for name in names:
            rep = _read_or_none(out / reports[name]) if name in reports else None
            cells.append(_pct((rep or {}).get("main")))
        lines.append(f"| {lid} | " + " | ".join(cells) + " |")
    lines.append("")
    lines.append("## Computer time per hour of audio")
    lines.append("")
    lines.append(_computer_time(fixed, folder, data))
    lines.append("")
    if last.get("notes") or last.get("not_as_fixed"):
        lines.append("## Notes")
        lines.append("")
        lines += [f"- {n}" for n in last.get("notes") or []]
        lines += [f"- Not as fixed: {n}" for n in last.get("not_as_fixed") or []]
        lines.append("")
    lines.append("## Failure examples")
    lines.append("")
    lines.append("The misses of the prepared route, as candidates. The person writes up a few of them, with what "
                 "was heard and what the screen showed:")
    lines.append("")
    for _, row in every:
        rep = _read_or_none(out / row["report"]) if row.get("report") else None
        misses = ((rep or {}).get("main") or {}).get("misses") or []
        if misses:
            shown = ", ".join(f"sentence {m['sentence']} in {m['file']} ({m['reason']}"
                              + (f", {m['error_ms'] / 1000:+.1f} s" if m.get("error_ms") is not None else "") + ")"
                              for m in misses[:6])
            lines.append(f"- {row['work']}: {shown}")
    lines.append("")
    lines.append("_Examples written up by the person:_ (to be filled in)")
    lines.append("")
    lines.append("## Listening test")
    lines.append("")
    lines.append("_The owner follows one accepted work for 30 minutes at normal speed and at 1.5 times with the "
                 "desktop preview, and notes each time the highlight is visibly wrong._ (to be filled in; it informs "
                 "the decision and is not part of the rule)")
    lines.append("")
    path = folder / "report.md"
    path.write_text("\n".join(lines), encoding="utf-8")
    return path


def _computer_time(fixed: dict, folder: Path, data: Path) -> str:
    rows = ["| Work | Route | Recognition (s) | Matching (s) | Audio (h) | Seconds per audio hour |", "|---|---|---|---|---|---|"]
    for which in BATCHES:
        for w in _batch_works(fixed, which):
            lid = w["librivox_id"]
            record = _read_or_none(folder / which / "produce" / f"{lid}.json")
            recording = _read_or_none(data / "recordings" / str(lid) / "recording.json")
            if not record or not recording:
                continue
            hours = sum(int(f.get("duration_ms") or 0) for f in recording["files"]) / 3_600_000
            for name in ("prepared", "phone"):
                route = fixed["routes"][name]
                recog = 0.0
                for f in recording["files"]:
                    doc = _read_or_none(data / "recordings" / str(lid) / "recognition"
                                        / f"{Path(f['name']).stem}.{route['recognition']}.json") or {}
                    recog += ((doc.get("run") or {}).get("elapsed_ms") or 0) / 1000
                timing = _read_or_none(_timing_path(data, lid, route["timing"])) or {}
                matching = (timing.get("run") or {}).get("seconds")
                if matching is None:
                    matching = record["routes"][name].get("wall_s") or 0
                per_hour = (recog + matching) / hours if hours else None
                rows.append(f"| {lid} | {name} | {recog:.0f} | {matching:.0f} | {hours:.2f} | "
                            f"{per_hour:.0f} |" if per_hour is not None else f"| {lid} | {name} | - | - | - | - |")
    return "\n".join(rows) + ("\n\nRecognition from each recognition file's own `run.elapsed_ms` (made once, possibly "
                              "before this run); matching from the timing's `run.seconds` (method C) or the wall time "
                              "of the step in this run.")


# --- command line ------------------------------------------------------------------------------


def _other_texts(values: list[str]) -> dict:
    out: dict[str, list[int]] = {}
    for value in values:
        lid, _, gids = value.partition("=")
        if not lid.isdigit() or not gids:
            raise TestRunError(f"--other-text wants <librivox_id>=<gutenberg_id>[,<gutenberg_id>], not {value!r}")
        out.setdefault(lid, []).extend(int(g) for g in gids.split(","))
    return out


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.testrun", description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)

    p = commands.add_parser("fix", help="write fixed.json, before any work is opened")
    p.add_argument("--run", required=True)
    p.add_argument("--kind", required=True, choices=KINDS)
    p.add_argument("--testset", type=Path, help="test: the list of works (testset/<date>/testset.json)")
    p.add_argument("--work", action="append", default=[], help="rehearsal: a work of the test batch, in order")
    p.add_argument("--reserve", action="append", default=[], help="rehearsal: a work of the reserve batch")
    p.add_argument("--other-text", action="append", default=[], metavar="LIBRIVOX=GUTENBERG",
                   help="the different text of a work's control; required for every work")
    p.add_argument("--prepared", default=None, help="recognition:method[:first pass] (default tiny-phone:C:A)")
    p.add_argument("--phone", default=None, help="recognition:method (default base-phone-tokens:B)")
    p.add_argument("--info", action="append", default=None, help="a configuration run for information; repeatable")
    p.add_argument("--confirmed", help="test: the date the owner confirmed the rule and the list")
    p.add_argument("--search-limit-s", type=int, help="the pilot's limit on searching for one sentence")
    p.add_argument("--max-passed-over", type=int, help="the pilot's limit on sentences passed over")
    p.add_argument("--checklist", default=None, choices=sorted(CHECKLIST_DOCS),
                   help="the checklist version every work is checked with (default 1; 2 is docs/checklist-2.md)")

    for name, help_text in (("produce", "step 1 of the order of work for a batch"),
                            ("seal", "fix the checked batch by its checksums and build its packs"),
                            ("status", "where each work stands"), ("decide", "score, apply the rule, write the report"),
                            ("report", "write report.md again"), ("abandon", "leave a run")):
        q = commands.add_parser(name, help=help_text)
        q.add_argument("--run", required=True)
        if name in ("produce", "seal"):
            q.add_argument("--batch", default="test", choices=BATCHES)
        if name == "produce":
            q.add_argument("--retry", help="run again a work whose tools failed, before any check of the batch")
        if name == "abandon":
            q.add_argument("--reason", required=True)
    args = parser.parse_args(argv)
    tools = Tools()
    try:
        if args.command == "fix":
            fixed = fix(args.run, args.kind, tools=tools, works=args.work, reserve=args.reserve, testset=args.testset,
                        other_texts=_other_texts(args.other_text),
                        prepared=Route.parse(args.prepared) if args.prepared else DEFAULT_PREPARED,
                        phone=Route.parse(args.phone) if args.phone else DEFAULT_PHONE,
                        information=[Route.parse(i) for i in args.info] if args.info is not None else None,
                        confirmed=args.confirmed, search_limit_s=args.search_limit_s,
                        max_passed_over=args.max_passed_over, checklist=args.checklist)
            print(f"Fixed run {args.run} ({fixed['kind']}) at commit {fixed['git']['commit']}: "
                  f"{run_dir(args.run) / 'fixed.json'}")
        elif args.command == "produce":
            print(status_text(produce(args.run, args.batch, tools=tools, retry=args.retry)))
        elif args.command == "status":
            print(status_text(status(args.run)))
        elif args.command == "seal":
            sealed = seal(args.run, args.batch, tools=tools)
            for lid, entry in sealed["works"].items():
                print(f"{lid}: {entry['verdict']}" + (f", pack {entry['pack']['sha256']}" if entry.get("pack") else ""))
            print(f"Sealed: {run_dir(args.run) / args.batch / 'sealed.json'}")
        elif args.command == "decide":
            entry = decide(args.run, tools=tools)
            from .score import decision_summary

            print(decision_summary(entry["decision"]))
            print(f"\nWritten result: {run_dir(args.run) / 'report.md'}")
        elif args.command == "report":
            print(report(args.run))
        elif args.command == "abandon":
            print(abandon(args.run, args.reason))
    except TestRunError as error:
        print(f"testrun: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
