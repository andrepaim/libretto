"""The fixed procedure of the Phase 0 test (libretto_tools.testrun).

The real tools are replaced by ``FakeTools``: its ``prepare`` writes a timing file as the matcher
would, its ``controls`` returns what the controls would give. The check and the labels are done by
the stand-in programs of ``testrun_standin``, through the web server, from a "truth" timing.
"""
from __future__ import annotations

import json
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import pytest

import support_catalog
from libretto_tools import catalog, match, testrun, testrun_standin, web_check, web_labels
from libretto_tools.score_rule import Thresholds
from support_web import small_book

COMMIT = "1" * 40
ENGINE = {"name": "whisper.cpp", "revision": "r1", "model": "ggml-tiny.bin", "model_sha256": "a" * 64,
          "language": "en", "mode": "phone", "window_ms": 120000, "lead_in_ms": 2000, "params": {"x": 1}}
ALIGNER_MODEL = {"name": "wav2vec2", "repo": "facebook/wav2vec2", "revision": "rev", "model_sha256": "b" * 64,
                 "files_sha256": {"model.safetensors": "b" * 64}}
FILES = [("a.mp3", 3_600_000), ("b.mp3", 3_600_000), ("c.mp3", 3_600_000)]  # long, for the cost limit
PER_FILE = 25


class FakeTools(testrun.Tools):
    """The tools as the test wants them: nothing is fetched, recognised or matched."""

    def __init__(self, commit=COMMIT, clean=True, tools_tree="t" * 40, tools_clean=None):
        self.commit = commit
        self.clean = clean
        self.tools_tree = tools_tree
        self.tools_clean = clean if tools_clean is None else tools_clean
        self.prepared = []
        self.fail = {}            # (librivox_id, timing name) -> message
        self.matcher_version = match.VERSION
        self.accepted = {}        # (librivox_id, timing name) -> bool
        self.control_results = {}  # route -> list of results

    def git_state(self):
        return {"commit": self.commit, "clean": self.clean, "changes": [] if self.clean else [" M x.py"],
                "trees": {"tools": self.tools_tree, "importer": "i" * 40, "third_party": "w" * 40,
                          "docs/checklist.md": "c" * 40, "docs/checklist-2.md": "d" * 40},
                "tools_clean": self.tools_clean,
                "tools_changes": [] if self.tools_clean else [" M tools/libretto_tools/x.py"]}

    def versions(self, checklist="1"):
        return {"tools": "0.1.0", "matcher": match.VERSION, "importer": "demo-0.1.0", "checklist": checklist,
                "checklist_sha256": "c" * 64, "recogniser": "r1", "label_tool": "t", "check_tool": "t",
                "score_tool": "0.1.0"}

    def describe_route(self, route):
        return {
            "engine": dict(ENGINE),
            "matcher": {"version": match.VERSION, "params": {"p": 1}},
            "aligner": ({"model": dict(ALIGNER_MODEL), "params": {"q": 2},
                         "first_pass": route.first_pass or "A"} if route.method == "C" else None),
        }

    def prepare(self, librivox_id, route, say):
        name = route.timing_name
        self.prepared.append((str(librivox_id), name))
        if (str(librivox_id), name) in self.fail:
            raise RuntimeError(self.fail[(str(librivox_id), name)])
        data = testrun.paths.data_dir()
        timing = truth_timing(data, librivox_id)
        timing["method"] = route.method
        timing["config"] = {"tool": "libretto_tools.match", "version": self.matcher_version,
                            "recognition": route.recognition, "engines": [dict(ENGINE)], "params": {"p": 1}}
        if route.method == "C":
            timing["config"]["aligner"] = {"model": dict(ALIGNER_MODEL, device="cpu"), "params": {"q": 2},
                                           "first_pass": [route.first_pass or "A"]}
        ok = self.accepted.get((str(librivox_id), name), True)
        timing["accepted"] = ok
        timing["reasons"] = [] if ok else ["not accepted by the fake"]
        path = data / "recordings" / str(librivox_id) / "timing" / f"{name}.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(timing), encoding="utf-8")
        for f, _ in FILES:
            recognition = path.parent.parent / "recognition" / f"{Path(f).stem}.{route.recognition}.json"
            recognition.parent.mkdir(parents=True, exist_ok=True)
            recognition.write_text(json.dumps({"engine": dict(ENGINE), "segments": []}), encoding="utf-8")
        say(f"timing: ran: {path}")
        return path

    def run_controls(self, librivox_id, route, plan, out_dir, chapters=None):
        out_dir.mkdir(parents=True, exist_ok=True)
        results = self.control_results.get(route.timing_name) or [
            {"control": "chapter removed", "change": "chapter 1 cut", "passed": True, "chapter": 1},
            {"control": "wrong order", "change": "reversed", "passed": True},
        ] + [{"control": f"different text {g}", "change": "other", "passed": True} for g in plan["different_text"]]
        timings = []
        return {"chapter": 1, "results": results, "timings": timings}


def truth_timing(data: Path, librivox_id) -> dict:
    """Every sentence of file i's chapter placed in file i, 12 s apart, as a timing file."""
    edition = json.loads((data / "texts" / "777" / "edition.json").read_text(encoding="utf-8"))
    recording = json.loads((data / "recordings" / str(librivox_id) / "recording.json").read_text(encoding="utf-8"))
    files = []
    by_chapter = {}
    for sid, s in enumerate(edition["sentences"]):
        block = edition["blocks"][s["block"]]
        if block["chapter"] is not None:
            by_chapter.setdefault(block["chapter"], []).append(sid)
    for index, f in enumerate(recording["files"]):
        ids = by_chapter.get(index, [])
        sentences = [{"id": sid, "start_ms": 5_000 + 12_000 * k, "end_ms": 5_000 + 12_000 * k + 11_000,
                      "conf": 0.95, "aligned": True} for k, sid in enumerate(ids)]
        files.append({"name": f["name"], "sha1": f["sha1"], "state": "matched",
                      "span": {"first_sentence": ids[0], "last_sentence": ids[-1]},
                      "regions": [], "runner_up": {"ratio": 0.1}, "sentences": sentences,
                      "audio_without_text": [{"start_ms": 0, "end_ms": 4_000, "kind": "notice", "conf": 0.9}],
                      "proposed_skips": [], "forced": {"dropped_sentences": []}})
    return {"format": 1, "method": "C", "config": {},
            "edition": {"text_sha256": edition["text_sha256"], "importer": edition["importer"], "gutenberg_id": 777},
            "recording": {"librivox_id": int(librivox_id)}, "files": files, "unread": [], "accepted": True,
            "reasons": [], "warnings": [], "order": {"in_text_order": True, "text_order": [], "problems": []}}


class SteadyClock:
    """The time of day that never goes back: the wall clock read once, plus the monotonic time since.
    The procedure compares stamps (a check must begin after the run was fixed, labels after the seal),
    and a host whose wall clock is set back while a test runs (WSL2 resyncs it by seconds) made a
    check begun after the fix look begun before it."""

    def __init__(self):
        self.start, self.base = time.monotonic(), datetime.now(timezone.utc)

    def now(self, tz=None):
        moment = self.base + timedelta(seconds=time.monotonic() - self.start)
        return moment.astimezone(tz) if tz is not None else moment.replace(tzinfo=None)


@pytest.fixture(autouse=True)
def steady_clock(monkeypatch):
    """Every stamp of the procedure, the check page's and the labels page's (in the same process, through
    the stand-ins' server thread) from one SteadyClock."""
    clock = SteadyClock()

    class SteadyDatetime(datetime):
        @classmethod
        def now(cls, tz=None):
            return clock.now(tz)

    monkeypatch.setattr(testrun, "datetime", SteadyDatetime)
    monkeypatch.setattr(web_check, "datetime", SteadyDatetime)
    monkeypatch.setattr(web_labels, "datetime", SteadyDatetime)
    return clock


def test_the_steady_clock_never_goes_back_and_follows_the_wall_clock(steady_clock):
    stamps = [testrun._now() for _ in range(200)]
    assert stamps == sorted(stamps)
    assert abs((steady_clock.now(timezone.utc) - datetime.now(timezone.utc)).total_seconds()) < 3600


@pytest.fixture
def data(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    for lid in (11, 12, 13, 14):
        small_book(tmp_path, FILES, librivox_id=lid, gutenberg_id=777, sentences_per_file=PER_FILE)
        path = tmp_path / "recordings" / str(lid) / "recording.json"
        recording = json.loads(path.read_text(encoding="utf-8"))
        for f in recording["files"]:
            f["size"] = 1_000_000
        path.write_text(json.dumps(recording), encoding="utf-8")
    write_catalog(monkeypatch, [support_catalog.book(lid, f"Book {lid}", author=("Ann", f"Author{lid}", "", ""))
                                for lid in (11, 12, 13, 14)])
    return tmp_path


def write_catalog(monkeypatch, books, date="2026-11-30"):
    """A catalog copy (formats.md section 8) in $LIBRETTO_DATA, made through the catalog tool itself
    from invented answers: the pack of a sealed work names its work from it."""
    monkeypatch.setattr(catalog.time, "sleep", lambda s: None)
    items = [{"identifier": b["url_iarchive"].rsplit("/", 1)[1], "downloads": 10} for b in books]
    http = support_catalog.CatalogHttp(books, items=items, scrape_count=100)
    catalog.copy_librivox(date, http=http, page_size=100)
    catalog.copy_downloads(date, http=http)


def fix_rehearsal(tools, run="r1", works=(11, 12, 13, 14), reserve=(), **extra):
    texts = {lid: [888] for lid in list(works) + list(reserve)}
    return testrun.fix(run, "rehearsal", works=list(works), reserve=list(reserve), other_texts=texts,
                       tools=tools, **extra)


def write_testset(data: Path) -> Path:
    works = []
    for rank in range(1, 11):
        works.append({"rank": rank, "role": "test" if rank <= 6 else "reserve", "librivox_id": 100 + rank,
                      "title": f"Work {rank}", "gutenberg_id": 500 + rank, "authors": [], "translators": []})
    manifest = data / "catalog" / "2026-11-30" / "manifest.json"
    manifest.parent.mkdir(parents=True, exist_ok=True)
    manifest.write_text('{"date": "2026-11-30"}\n', encoding="utf-8")
    sha = testrun.sha256_file(manifest)
    path = data / "testset" / "2026-11-30" / "testset.json"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps({"catalog": {"date": "2026-11-30", "manifest_sha256": sha}, "works": works}),
                    encoding="utf-8")
    return path


# --- fix ------------------------------------------------------------------------------------


def test_fix_writes_the_record_of_what_is_fixed(data):
    fixed = fix_rehearsal(FakeTools())
    path = data / "testrun" / "r1" / "fixed.json"
    assert json.loads(path.read_text()) == fixed
    assert fixed["kind"] == "rehearsal"
    assert fixed["git"]["commit"] == COMMIT and fixed["git"]["clean"] is True
    assert fixed["git"]["trees"]["tools"] == "t" * 40 and set(fixed["git"]["trees"]) == set(testrun.TOOL_PATHS)
    assert [w["librivox_id"] for w in fixed["works"]] == [11, 12, 13, 14]
    assert {w["batch"] for w in fixed["works"]} == {"test"}
    assert fixed["routes"]["prepared"]["recognition"] == "tiny-phone"
    assert fixed["routes"]["prepared"]["method"] == "C"
    assert fixed["routes"]["prepared"]["first_pass"] == "A"
    assert fixed["routes"]["prepared"]["timing"] == "tiny-phone-C"
    assert fixed["routes"]["phone"]["timing"] == "base-phone-tokens-B"
    assert fixed["routes"]["prepared"]["engine"] == ENGINE
    assert fixed["thresholds"] == testrun.asdict(Thresholds())
    assert fixed["controls"]["11"]["different_text"] == [888]
    assert fixed["controls"]["11"]["wrong_order"]["order"] == "reversed"
    assert "inner_chapter" in fixed["controls"]["11"]["chapter_removed"]["rule"]
    seeds = fixed["labelling"]["seeds"]
    assert set(seeds) == {"11", "12", "13", "14"} and len(set(seeds.values())) == 4
    names = [i["timing"] for i in fixed["information"]]
    assert "tiny-phone-C" not in names and "base-phone-tokens-B" not in names and "medium-gpu-C" in names


def test_fix_refuses_a_dirty_tree_and_a_second_fix(data):
    with pytest.raises(testrun.TestRunError, match="uncommitted"):
        fix_rehearsal(FakeTools(clean=False))
    fix_rehearsal(FakeTools())
    with pytest.raises(testrun.TestRunError, match="already fixed"):
        fix_rehearsal(FakeTools())


def test_fix_needs_a_different_text_for_every_work(data):
    with pytest.raises(testrun.TestRunError, match="12"):
        testrun.fix("r1", "rehearsal", works=[11, 12], other_texts={11: [888]}, tools=FakeTools())


def test_a_test_run_needs_the_owners_confirmation_and_the_pilots_limits(data):
    testset = write_testset(data)
    texts = {100 + rank: [900 + rank] for rank in range(1, 11)}
    with pytest.raises(testrun.TestRunError, match="confirmed"):
        testrun.fix("t1", "test", testset=testset, other_texts=texts, search_limit_s=90, max_passed_over=10,
                    tools=FakeTools())
    with pytest.raises(testrun.TestRunError, match="pilot"):
        testrun.fix("t1", "test", testset=testset, other_texts=texts, confirmed="2026-12-02", tools=FakeTools())
    fixed = testrun.fix("t1", "test", testset=testset, other_texts=texts, confirmed="2026-12-02",
                        search_limit_s=90, max_passed_over=10, tools=FakeTools())
    assert fixed["confirmed"] == "2026-12-02"
    assert [w["librivox_id"] for w in fixed["works"]] == list(range(101, 111))
    assert [w["batch"] for w in fixed["works"]] == ["test"] * 6 + ["reserve"] * 4
    assert fixed["catalog"]["manifest_sha256"] == json.loads(testset.read_text())["catalog"]["manifest_sha256"]
    assert fixed["catalog"]["testset_sha256"] == testrun.sha256_file(testset)
    assert fixed["labelling"]["search_limit_s"] == 90 and fixed["labelling"]["max_passed_over"] == 10


def test_a_test_run_refuses_a_catalog_copy_that_changed(data):
    testset = write_testset(data)
    (data / "catalog" / "2026-11-30" / "manifest.json").write_text("{}\n")
    texts = {100 + rank: [900 + rank] for rank in range(1, 11)}
    with pytest.raises(testrun.TestRunError, match="manifest"):
        testrun.fix("t1", "test", testset=testset, other_texts=texts, confirmed="2026-12-02",
                    search_limit_s=90, max_passed_over=10, tools=FakeTools())


def test_a_test_run_refuses_works_other_than_the_list(data):
    testset = write_testset(data)
    texts = {100 + rank: [900 + rank] for rank in range(1, 11)}
    with pytest.raises(testrun.TestRunError, match="list"):
        testrun.fix("t1", "test", testset=testset, works=[11], other_texts=texts, confirmed="2026-12-02",
                    search_limit_s=90, max_passed_over=10, tools=FakeTools())


# --- produce --------------------------------------------------------------------------------


def test_produce_before_fix_is_refused(data):
    with pytest.raises(testrun.TestRunError, match="fix"):
        testrun.produce("r1", tools=FakeTools(), say=lambda s: None)


def test_produce_runs_both_routes_the_information_ones_and_the_controls(data):
    tools = FakeTools()
    fix_rehearsal(tools)
    state = testrun.produce("r1", tools=tools, say=lambda s: None)
    assert ("11", "tiny-phone-C") in tools.prepared and ("11", "base-phone-tokens-B") in tools.prepared
    assert ("11", "medium-gpu-C") in tools.prepared
    record = json.loads((data / "testrun" / "r1" / "test" / "produce" / "11.json").read_text())
    assert record["status"] == "produced"
    assert record["ran_as_fixed"] is True, record["not_as_fixed"]
    assert record["routes"]["prepared"]["accepted"] is True
    assert record["routes"]["prepared"]["sha256"] == testrun.sha256_file(
        data / "recordings" / "11" / "timing" / "tiny-phone-C.json")
    assert record["controls"]["prepared"]["results"][0]["passed"] is True
    assert state["batches"]["test"]["produced"] == 4


def test_produce_refuses_other_tools_but_not_another_commit_of_documents(data):
    fix_rehearsal(FakeTools())
    with pytest.raises(testrun.TestRunError, match="tools/"):
        testrun.produce("r1", tools=FakeTools(commit="2" * 40, tools_tree="u" * 40), say=lambda s: None)
    with pytest.raises(testrun.TestRunError, match="uncommitted"):
        testrun.produce("r1", tools=FakeTools(clean=False), say=lambda s: None)
    # a commit that changed only documents, and a document not committed yet, are not the tools
    state = testrun.produce("r1", tools=FakeTools(commit="2" * 40, clean=False, tools_clean=True),
                            say=lambda s: None)
    assert state["batches"]["test"]["produced"] == 4
    record = json.loads((data / "testrun" / "r1" / "test" / "produce" / "11.json").read_text())
    assert record["commit"] == "2" * 40


def test_a_tool_that_fails_rejects_the_work_not_the_run(data):
    tools = FakeTools()
    tools.fail[("12", "tiny-phone-C")] = "the importer failed on source.txt"
    fix_rehearsal(tools)
    testrun.produce("r1", tools=tools, say=lambda s: None)
    record = json.loads((data / "testrun" / "r1" / "test" / "produce" / "12.json").read_text())
    assert record["status"] == "tool_failed"
    assert "importer failed" in record["routes"]["prepared"]["error"]
    assert record["routes"]["phone"]["timing"] == "base-phone-tokens-B"
    other = json.loads((data / "testrun" / "r1" / "test" / "produce" / "13.json").read_text())
    assert other["status"] == "produced"


def test_a_timing_made_by_another_matcher_did_not_run_as_fixed(data):
    tools = FakeTools()
    fix_rehearsal(tools)
    tools.matcher_version = "9.9.9"
    testrun.produce("r1", tools=tools, say=lambda s: None)
    record = json.loads((data / "testrun" / "r1" / "test" / "produce" / "11.json").read_text())
    assert record["ran_as_fixed"] is False
    assert any("9.9.9" in p for p in record["not_as_fixed"])


def test_the_reserve_is_refused_until_the_rule_says_extend(data):
    tools = FakeTools()
    fix_rehearsal(tools, works=(11, 12, 13), reserve=(14,))
    with pytest.raises(testrun.TestRunError, match="extend"):
        testrun.produce("r1", batch="reserve", tools=tools, say=lambda s: None)


# --- check, seal and the label guard --------------------------------------------------------


def produced(data, tools=None, **extra):
    tools = tools or FakeTools()
    fix_rehearsal(tools, **extra)
    testrun.produce("r1", tools=tools, say=lambda s: None)
    return tools


def check_all(data, works=(11, 12, 13, 14)):
    for lid in works:
        testrun_standin.check(data, lid, "tiny-phone-C", truth_timing(data, lid))


def test_seal_is_refused_while_a_check_is_missing(data):
    tools = produced(data)
    check_all(data, works=(11, 12, 13))
    with pytest.raises(testrun.TestRunError, match="14"):
        testrun.seal("r1", tools=tools)


def test_labels_of_a_run_are_refused_until_its_batch_is_sealed(data):
    tools = produced(data)
    book = web_labels.Book.load(data, 11)
    store = web_labels.LabelStore(data, book)
    seed = json.loads((data / "testrun" / "r1" / "fixed.json").read_text())["labelling"]["seeds"]["11"]
    with pytest.raises(web_labels.LabelError, match="sealed"):
        store.start(seed)
    assert not (data / "labels" / "11.json").exists()
    check_all(data)
    testrun.seal("r1", tools=tools)
    with pytest.raises(web_labels.LabelError, match="seed"):
        store.start("another seed")
    store.start(seed)
    assert (data / "labels" / "11.json").exists()


def test_the_label_guard_keeps_out_of_the_way_of_a_recording_in_no_run(data):
    produced(data, works=(11, 12, 13))
    book = web_labels.Book.load(data, 14)
    web_labels.LabelStore(data, book).start("pilot seed")
    assert (data / "labels" / "14.json").exists()


def test_an_abandoned_run_no_longer_guards_its_works(data):
    produced(data)
    testrun.abandon("r1", "a rehearsal of the tools, left")
    assert testrun.label_guard(data, 11, "anything") is None
    with pytest.raises(testrun.TestRunError, match="abandoned"):
        testrun.produce("r1", tools=FakeTools(), say=lambda s: None)


def test_the_label_page_refuses_a_work_of_an_unsealed_batch(data):
    from support_web import post_json, request, running_server

    produced(data, works=(11, 12, 13))
    with running_server(data) as port:
        status, body = post_json(port, "/api/label/11/start", {"seed": "x"})
        assert status == 400 and "not sealed" in body["error"]
        status, body = post_json(port, "/api/label/14/start", {"seed": "pilot"})
        assert status == 200 and body["stage"] == "boundaries"
        status, _, raw = request(port, "GET", "/api/label")
        rows = {r["librivox_id"]: r for r in json.loads(raw)["recordings"]}
        assert "not sealed" in rows[11]["error"] and rows[14]["error"] is None


def test_seal_fixes_the_accepted_files_by_their_checksums(data):
    tools = produced(data)
    check_all(data)
    sealed = testrun.seal("r1", tools=tools)
    work = sealed["works"]["11"]
    assert work["verdict"] == "accepted"
    pack = data / "testrun" / "r1" / "test" / "packs" / "11.edition-pack.json"
    assert work["pack"]["sha256"] == testrun.sha256_file(pack)
    assert work["review"]["sha256"] == testrun.sha256_file(data / "recordings" / "11" / "review" / "tiny-phone-C.json")
    assert work["timing"]["sha256"] == testrun.sha256_file(data / "recordings" / "11" / "timing" / "tiny-phone-C.json")
    assert work["audio_ms"] == sum(d for _, d in FILES)
    with pytest.raises(testrun.TestRunError, match="sealed"):
        testrun.seal("r1", tools=tools)


def test_a_sealed_pack_names_its_work_as_pack_build_does(data):
    # formats.md section 5, `work`: the title from recording.json, the authors from the catalog copy.
    tools = produced(data)
    check_all(data)
    testrun.seal("r1", tools=tools)
    built = json.loads((data / "testrun" / "r1" / "test" / "packs" / "11.edition-pack.json").read_text())
    title = json.loads((data / "recordings" / "11" / "recording.json").read_text())["title"]
    assert built["work"] == {"title": title, "authors": ["Ann Author11"]}


def test_seal_is_refused_when_the_catalog_copy_does_not_name_a_work(data, monkeypatch):
    tools = produced(data)
    check_all(data)
    write_catalog(monkeypatch, [support_catalog.book(11, "Book 11")], date="2026-12-01")
    with pytest.raises(testrun.TestRunError, match=r"12.*catalog copy 2026-12-01"):
        testrun.seal("r1", tools=tools)
    assert not (data / "testrun" / "r1" / "test" / "sealed.json").exists()


def test_seal_refuses_labels_made_before_it(data):
    tools = produced(data, works=(11, 12, 13))
    check_all(data, works=(11, 12, 13))
    (data / "labels").mkdir()
    (data / "labels" / "12.json").write_text("{}")
    with pytest.raises(testrun.TestRunError, match="labels"):
        testrun.seal("r1", tools=tools)


# --- decide and report ----------------------------------------------------------------------


def label_all(data, works=(11, 12, 13, 14)):
    seeds = json.loads((data / "testrun" / "r1" / "fixed.json").read_text())["labelling"]["seeds"]
    for lid in works:
        testrun_standin.label(data, lid, truth_timing(data, lid), seeds[str(lid)])


def test_decide_is_refused_before_the_labels_are_finished(data):
    tools = produced(data)
    check_all(data)
    testrun.seal("r1", tools=tools)
    with pytest.raises(testrun.TestRunError, match="labels"):
        testrun.decide("r1", tools=tools)


def test_decide_applies_the_rule_and_writes_the_report(data):
    tools = produced(data)
    check_all(data)
    testrun.seal("r1", tools=tools)
    label_all(data)
    result = testrun.decide("r1", tools=tools)
    batch = json.loads((data / "testrun" / "r1" / "decide" / "batch.json").read_text())
    assert [w["accepted"] for w in batch["test"]] == [True] * 4
    assert batch["tools_ran_as_fixed"] is True
    assert set(batch["controls"]) and all(batch["controls"].values())
    assert result["decision"]["outcome"] == "go", result["decision"]["reasons"]
    assert result["decision"]["phone"]["outcome"] == "candidate", result["decision"]["phone"]["reasons"]
    report = (data / "testrun" / "r1" / "report.md").read_text()
    assert "REHEARSAL" in report
    assert "| 11 |" in report
    assert "Checking cost" in report and "Failure examples" in report
    with pytest.raises(testrun.TestRunError, match="already decided"):
        testrun.decide("r1", tools=tools)
    again = testrun.report("r1")
    assert again.read_text() == report


def test_decide_refuses_a_file_changed_after_the_seal(data):
    tools = produced(data)
    check_all(data)
    testrun.seal("r1", tools=tools)
    label_all(data)
    pack = data / "testrun" / "r1" / "test" / "packs" / "11.edition-pack.json"
    pack.write_text(pack.read_text() + " ")
    with pytest.raises(testrun.TestRunError, match="changed after the seal"):
        testrun.decide("r1", tools=tools)


def test_a_work_whose_tool_failed_counts_as_rejected(data):
    tools = FakeTools()
    tools.fail[("12", "tiny-phone-C")] = "the matcher failed"
    produced(data, tools)
    check_all(data, works=(11, 13, 14))
    sealed = testrun.seal("r1", tools=tools)
    assert sealed["works"]["12"]["verdict"] == "rejected"
    assert sealed["works"]["12"]["tool_failed"]
    label_all(data)
    result = testrun.decide("r1", tools=tools)
    batch = json.loads((data / "testrun" / "r1" / "decide" / "batch.json").read_text())
    rejected = next(w for w in batch["test"] if w["work"] == "12")
    assert rejected["accepted"] is False and rejected["checking_minutes"] == 0
    assert result["decision"]["outcome"] == "stop"  # only 3 of 4 accepted


def test_passed_over_beyond_the_pilots_limit_makes_the_work_not_valid():
    labels = {"items": [{"kind": "main", "status": "not_found", "sentence": s, "repeat_of": None} for s in range(3)]
              + [{"kind": "main", "status": "marked", "sentence": s, "time_ms": 1, "repeat_of": None}
                 for s in range(3, 40)]}
    report = {"main": {"marked": 30, "hits": 30, "misses": []}}
    assert testrun.within_limits(labels, report, max_passed_over=5) == (30, 30)
    assert testrun.within_limits(labels, report, max_passed_over=2) == (0, 0)


def test_the_pilots_limit_counts_the_answers_in_force_in_list_order():
    main = lambda s, status="marked": {"kind": "main", "status": status, "sentence": s, "time_ms": 1, "repeat_of": None}
    # sentence 0 passed over, then answered again (marked): it is not a pass any more
    labels = {"main_order": list(range(40)),
              "items": [main(0, "not_found")] + [main(s) for s in range(1, 31)] + [main(0)]}
    report = {"main": {"marked": 30, "hits": 30, "misses": []}}
    assert testrun.within_limits(labels, report, max_passed_over=0) == (30, 30)


def test_status_shows_the_seeds_once_the_batch_is_sealed(data):
    tools = produced(data)
    check_all(data)
    assert "seed" not in testrun.status_text(testrun.status("r1"))
    testrun.seal("r1", tools=tools)
    assert "r1/11/rehearsal-labels-made-up-by-a-program" in testrun.status_text(testrun.status("r1"))


def test_seal_refuses_a_check_begun_before_the_run_was_fixed(data):
    tools = produced(data)
    check_all(data)
    path = data / "recordings" / "11" / "review" / "tiny-phone-C.json"
    record = json.loads(path.read_text())
    record["started_at"] = "2020-01-01T00:00:00+00:00"
    path.write_text(json.dumps(record))
    with pytest.raises(testrun.TestRunError, match="before the run was fixed"):
        testrun.seal("r1", tools=tools)


def test_status_does_not_count_a_check_or_labels_from_before_the_run(data):
    tools = produced(data)
    check_all(data)
    path = data / "recordings" / "11" / "review" / "tiny-phone-C.json"
    record = json.loads(path.read_text())
    record["started_at"] = "2020-01-01T00:00:00+00:00"
    path.write_text(json.dumps(record))
    (data / "labels").mkdir()
    (data / "labels" / "12.json").write_text("{}")
    state = testrun.status("r1")
    rows = {r["librivox_id"]: r for r in state["batches"]["test"]["works"]}
    assert "before the run" in rows[11]["check"]
    assert "12" in state["next"] and "labels" in state["next"]
    (data / "labels" / "12.json").unlink()
    state = testrun.status("r1")
    assert "11" in state["next"] and "review records" in state["next"]


def test_the_seal_fixes_the_edition_the_work_was_checked_on(data):
    tools = produced(data)
    check_all(data)
    sealed = testrun.seal("r1", tools=tools)
    assert sealed["works"]["11"]["edition"]["sha256"] == testrun.sha256_file(data / "texts" / "777" / "edition.json")


def test_status_says_what_comes_next(data):
    tools = FakeTools()
    fix_rehearsal(tools)
    state = testrun.status("r1")
    assert "produce" in state["next"]
    testrun.produce("r1", tools=tools, say=lambda s: None)
    state = testrun.status("r1")
    assert "check" in state["next"]
    text = testrun.status_text(state)
    assert "tiny-phone-C" in text


# --- the checklist version ------------------------------------------------------------------------


def test_a_run_fixes_checklist_1_unless_told_otherwise(data):
    fixed = fix_rehearsal(FakeTools())
    assert fixed["versions"]["checklist"] == "1"
    assert fixed["checking"]["checklist"] == "1" and fixed["checking"]["document"] == "docs/checklist.md"


def test_a_run_can_fix_checklist_2_and_its_works_are_checked_with_it(data):
    tools = produced(data, checklist="2")
    fixed = json.loads((data / "testrun" / "r1" / "fixed.json").read_text())
    assert fixed["versions"]["checklist"] == "2" and fixed["checking"]["checklist"] == "2"
    assert fixed["checking"]["document"] == "docs/checklist-2.md"
    check_all(data)  # the check page takes the run's version without being told
    record = json.loads((data / "recordings" / "11" / "review" / "tiny-phone-C.json").read_text())
    assert record["checklist"] == "2"
    sealed = testrun.seal("r1", tools=tools)
    assert sealed["works"]["11"]["verdict"] == "accepted"


def test_seal_refuses_a_check_made_with_another_checklist(data):
    tools = produced(data, checklist="2")
    path = data / "recordings" / "11" / "review" / "tiny-phone-C.json"
    check_all(data)
    record = json.loads(path.read_text())
    record["checklist"] = "1"
    path.write_text(json.dumps(record))
    with pytest.raises(testrun.TestRunError, match="checklist 1"):
        testrun.seal("r1", tools=tools)


def test_fix_refuses_a_checklist_that_does_not_exist(data):
    with pytest.raises(testrun.TestRunError, match="checklist"):
        fix_rehearsal(FakeTools(), checklist="7")


def test_the_checksum_fixed_is_that_of_the_chosen_checklists_document():
    for version, name in (("1", "checklist.md"), ("2", "checklist-2.md")):
        path = testrun.CHECKLIST_DOCS[version]
        assert path == testrun.paths.REPO_ROOT / "docs" / name and path.is_file()
        assert f"docs/{name}" in testrun.TOOL_PATHS
    assert testrun.Tools().checklist_sha256("2") == testrun.sha256_file(testrun.CHECKLIST_DOCS["2"])


def test_the_standin_answers_the_items_of_checklist_2():
    start = {"kind": "file_start", "segments": [[5_000, 13_000]], "sentences": [0],
             "skips": [{"start_ms": 0, "end_ms": 8_000, "kind": "notice"}],
             "answers": ["right", "off", "wrong", "skip_text", "cannot_tell"]}
    placed = {0: (10_000, 14_000)}
    assert testrun_standin.check_answer(start, placed, {0: (10_000, 14_000)}) == "right"
    assert testrun_standin.check_answer(start, placed, {0: (7_000, 14_000)}) == "skip_text"
    removed = {"kind": "removed", "segments": [[31_000, 43_000]], "sentences": [5], "gap": [34_000, 40_000],
               "answers": ["not_read", "read_otherwise", "cannot_tell"]}
    assert testrun_standin.check_answer(removed, {}, {}) == "not_read"
    assert testrun_standin.check_answer(removed, {}, {5: (35_000, 38_000)}) == "read_otherwise"


def test_the_standin_can_ask_for_a_checklist(data):
    produced(data)
    testrun.abandon("r1", "a test of the stand-in")
    state = testrun_standin.check(data, 11, "tiny-phone-C", truth_timing(data, 11), checklist="2")
    assert state["checklist"] == "2" and state["verdict"] == "accepted"


def test_the_rule_conditions_agree_with_the_rule():
    from libretto_tools.score_rule import Batch, WorkResult, decide

    works = [WorkResult(work=str(i), accepted=i != 3, marked=30, hits=29 if i else 20, longest_wrong_ms=4000,
                        placements_checked=5, placements_right=5, repeats=10, repeats_agree=10,
                        checking_minutes=5, audio_hours=2) for i in range(6)]
    batch = Batch(test=works, controls={"a": True, "b": False})
    rows = testrun.rule_conditions(batch, Thresholds())
    failed = [r for r in rows if r["passes"] is False]
    result = decide(batch)
    assert result["outcome"] == "stop"
    assert any("control" in r["condition"] for r in failed)
    assert any("floor" in r["condition"] and r["work"] == "0" for r in failed)
