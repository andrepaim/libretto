"""The screening survey: its classification rules, its record of each recording, and resuming.

Every input here is invented; nothing touches the network, the importer or the recogniser."""
import json

import pytest

from libretto_tools import fetch, survey


# --- a tiny invented edition --------------------------------------------------------------------

def make_edition(chapters, blocks, sentences_per_block=1, words_per_sentence=5):
    """Blocks are (kind, chapter index or None); each block holds sentences of words. Offsets are
    made up but consistent: every word is 5 code units long with one space after it."""
    words, sentences, out_blocks = [], [], []
    pos = 0
    for b, (kind, chapter) in enumerate(blocks):
        start = pos
        for _ in range(sentences_per_block):
            first = len(words)
            s_start = pos
            for _ in range(words_per_sentence):
                words.append({"start": pos, "end": pos + 5, "norm": f"w{len(words)}", "sentence": len(sentences)})
                pos += 6
            sentences.append({"start": s_start, "end": pos - 1, "block": b, "first_word": first,
                              "last_word": len(words) - 1})
        out_blocks.append({"kind": kind, "start": start, "end": pos - 1, "chapter": chapter})
        pos += 1
    chs = []
    for title, level, first_block, last_block in chapters:
        chs.append({"title": title, "level": level, "start": out_blocks[first_block]["start"],
                    "end": out_blocks[last_block]["end"]})
    return {"importer": "0.2.0", "text": "", "blocks": out_blocks, "chapters": chs,
            "sentences": sentences, "words": words}


def collection():
    # block 0: title page (front matter); story one = blocks 1-3 (chapter I = 2, chapter II = 3);
    # story two = blocks 4-5
    return make_edition(
        chapters=[("STORY ONE", 1, 1, 3), ("I", 2, 2, 2), ("II", 2, 3, 3), ("STORY TWO", 1, 4, 5)],
        blocks=[("heading", None), ("heading", 0), ("paragraph", 1), ("paragraph", 2),
                ("heading", 3), ("paragraph", 3)])


def test_place_front_matter_first_chapter_elsewhere():
    ed = collection()
    assert survey.place_of(ed, 0)["place"] == "front_matter"
    first = survey.place_of(ed, 2)
    assert first["place"] == "first_chapter"
    assert first["chapter"] == "I" and first["top_chapter"] == "STORY ONE"
    assert first["top_index"] == 1 and first["top_count"] == 2
    assert survey.place_of(ed, 3)["place"] == "first_chapter"  # chapter II is still inside story one
    later = survey.place_of(ed, 5)
    assert later["place"] == "elsewhere" and later["top_chapter"] == "STORY TWO" and later["top_index"] == 2
    assert later["depth"] == pytest.approx(25 / 30, abs=1e-4)
    assert survey.place_of(ed, None) == {"place": None}


def test_place_in_a_text_without_chapters():
    ed = make_edition(chapters=[], blocks=[("paragraph", None)] * 3)
    assert survey.place_of(ed, 1)["place"] == "no_chapters"


def test_a_level_two_chapter_outside_any_level_one_is_top_level():
    ed = make_edition(chapters=[("PREFACE", 2, 0, 0), ("PART I", 1, 1, 2)],
                      blocks=[("paragraph", 0), ("heading", 1), ("paragraph", 1)])
    assert survey.place_of(ed, 0)["place"] == "first_chapter"
    assert survey.place_of(ed, 0)["top_chapter"] == "PREFACE"
    assert survey.place_of(ed, 2)["place"] == "elsewhere"


# --- edition measures and the signs that an import looks wrong --------------------------------

def test_measures_of_an_edition():
    ed = make_edition(chapters=[("I", 1, 0, 2)],
                      blocks=[("heading", 0), ("paragraph", 0), ("other", 0), ("other", 0)])
    m = survey.edition_measures(ed, b"one two three four")
    assert m["words"] == 20 and m["chapters"] == 1 and m["source_words"] == 4
    assert m["other_share"] == pytest.approx(0.5)
    assert m["longest_sentence_words"] == 5


def signs(**measures):
    base = {"words": 50_000, "source_words": 53_000, "chapters": 20, "other_share": 0.01,
            "longest_sentence_words": 120}
    return survey.edition_signs({**base, **measures}, catalog_seconds=20_000)


def test_no_sign_for_an_ordinary_book():
    assert signs() == []


def test_each_sign_on_its_own():
    # 20,000 s at 2.5 words a second is 50,000 words expected; a fifth is 10,000
    assert signs(source_words=9_999, words=9_000) == ["source_short"]
    assert signs(source_words=10_000, words=9_000) == []
    assert signs(chapters=0) == ["no_chapters"]
    assert signs(chapters=0, words=14_999, source_words=15_500) == []  # not a long book
    assert signs(other_share=0.11) == ["other_share"]
    assert signs(longest_sentence_words=401) == ["long_sentence"]
    assert signs(longest_sentence_words=400) == []
    # lost: more than 5,000 words plus a tenth of the source went missing in the import
    assert signs(source_words=53_000, words=53_000 - 10_301) == ["lost_text"]
    assert signs(source_words=53_000, words=53_000 - 10_300) == []


# --- what the matcher found, and the outcome ------------------------------------------------------

def timing_with(regions, state="matched"):
    return {"accepted": state == "matched", "reasons": [], "files": [{
        "name": "a_01.mp3", "state": state, "detail": "", "span": None,
        "runner_up": {"score": 100.0, "second": 10.0, "ratio": 0.1, "second_sentence": 3},
        "regions": regions, "stats": {"recognised_words": 900}}]}


def region(accepted, score=200.0, runner_up=20.0, match_rate=0.9, anchor_rate=0.5, first=2, last=3):
    return {"accepted": accepted, "first_sentence": first, "last_sentence": last, "score": score,
            "runner_up": runner_up, "match_rate": match_rate, "anchor_rate": anchor_rate}


def test_location_with_a_clear_winner():
    loc = survey.summarise_location(timing_with([region(True)]), collection())
    assert loc["regions"] == 1 and loc["accepted_regions"] == 1
    assert loc["main"]["place"] == "first_chapter"
    assert loc["main"]["ratio"] == pytest.approx(0.1)
    assert survey.location_outcome(loc)[0] == "clear_winner"


def test_location_without_a_clear_winner_says_which_threshold_failed():
    loc = survey.summarise_location(timing_with([region(False, runner_up=150.0)], "not_matched"), collection())
    outcome, reason = survey.location_outcome(loc)
    assert outcome == "no_clear_winner" and "runner-up" in reason and "0.75" in reason
    loc = survey.summarise_location(timing_with([region(False, match_rate=0.4)], "not_matched"), collection())
    outcome, reason = survey.location_outcome(loc)
    assert outcome == "no_clear_winner" and "match rate 0.40" in reason


def test_not_located_when_no_region_is_found():
    loc = survey.summarise_location(timing_with([], "not_matched"), collection())
    assert survey.location_outcome(loc)[0] == "not_located"
    assert loc["main"] is None


def record(**parts):
    """An invented survey record: every step ran unless a part says otherwise."""
    steps = parts.pop("failed", {})
    names = ["text", "import", "audio", "recognise", "locate"]
    rec = {"steps": [], "text": {}, "edition": {"signs": []}, "recognition": {"words": 900},
           "location": survey.summarise_location(timing_with([region(True)]), collection())}
    for name in names:
        if name in steps:
            rec["steps"].append({"name": name, "status": "failed", "error": steps[name]})
            break
        rec["steps"].append({"name": name, "status": "ran", "error": None})
    rec.update(parts)
    return rec


@pytest.mark.parametrize("rec,outcome", [
    (record(failed={"text": "FetchError: no text file"}), "text_unavailable"),
    (record(failed={"text": "FetchError: no text file"}, text={"listing": {"url": "u", "files": ["9-h/", "9.zip"]}}),
     "not_plain_text"),
    (record(failed={"import": "PrepareError: invalid UTF-8"}), "import_failed"),
    (record(edition={"signs": ["source_short"]}), "not_plain_text"),
    (record(edition={"signs": ["no_chapters"]}), "import_suspect"),
    (record(failed={"audio": "ChecksumMismatch: x"}), "audio_failed"),
    (record(failed={"recognise": "RecognitionError: x"}), "recognition_failed"),
    (record(recognition={"words": 0}), "recognition_failed"),
    (record(failed={"locate": "KeyError: 3"}), "locate_failed"),
    (record(), "clear_winner"),
])
def test_classification(rec, outcome):
    assert survey.classify(rec)[0] == outcome


def test_an_import_that_looks_wrong_still_reports_where_the_file_was_located():
    rec = record(edition={"signs": ["other_share"]})
    outcome, reason = survey.classify(rec)
    assert outcome == "import_suspect" and "other_share" in reason
    assert survey.location_outcome(rec["location"])[0] == "clear_winner"


def test_an_empty_listing_means_the_book_is_not_there():
    rec = record(failed={"text": "FetchError: no text file"}, text={"listing": None})
    assert survey.classify(rec)[0] == "text_unavailable"


def test_an_import_failure_keeps_the_importers_own_message(tmp_path, monkeypatch):
    import subprocess

    class Done:
        returncode = 1
        stdout = ""
        stderr = ("importer: /x/source.txt: the source is not valid UTF-8\n\nFAILURE: Build failed with an exception.\n"
                  "* What went wrong:\n> Process 'java' finished with non-zero exit value 1\n\n* Try:\n> Run with --scan\n"
                  "BUILD FAILED in 803ms\n")

    monkeypatch.setattr(subprocess, "run", lambda *a, **k: Done())
    out = tmp_path / "edition.json"
    with pytest.raises(survey.ImportFailed, match="the source is not valid UTF-8") as caught:
        survey.run_importer(tmp_path / "source.txt", "https://mirror.example/1.txt", out)
    assert "BUILD FAILED" not in str(caught.value)
    assert not out.exists()


# --- the mirror's folder listing ------------------------------------------------------------------

def test_parse_listing_keeps_the_files_and_folders_of_the_book():
    html = (b'<a href="?C=N;O=D">Name</a> <a href="/gutenberg/1/2/">Parent Directory</a>'
            b'<a href="../">..</a><a href="123-h/">123-h/</a> <a href="123.zip">123.zip</a>'
            b'<a href="123-h.zip">x</a>')
    assert survey.parse_listing(html) == ["123-h.zip", "123-h/", "123.zip"]


def test_mirror_listing_tries_each_mirror_until_one_has_the_folder():
    from support_fetch import FakeHttp
    http = FakeHttp({"https://two.example/1/12/": b'<a href="12-h/">12-h/</a>'})
    found = survey.mirror_listing(12, http, mirrors=("https://one.example", "https://two.example"))
    assert found == {"url": "https://two.example/1/12/", "files": ["12-h/"]}
    assert [u for u, _ in http.requests] == ["https://one.example/1/12/", "https://two.example/1/12/"]
    assert survey.mirror_listing(12, FakeHttp({}), mirrors=("https://one.example",)) is None


# --- running, failing and resuming ------------------------------------------------------------------

def entry(lid, gid):
    return {"librivox_id": lid, "title": f"Book {lid}", "authors": [{"name": "A. Author"}],
            "reader": {"name": "R"}, "gutenberg_id": gid, "url_text_source": f"https://www.gutenberg.org/etext/{gid}",
            "ia_identifier": f"item{lid}", "seconds": 10, "sections": 10}


class FakeSteps:
    """Records each call; a recording in `audio_fails` fails to fetch its audio."""

    def __init__(self, audio_fails=(), stop_at=None):
        self.calls = []
        self.audio_fails = set(audio_fails)
        self.stop_at = stop_at
        self.requests = None

    def begin(self, requests):
        self.requests = requests

    def text(self, gid):
        self.calls.append(("text", gid))
        self.requests.append({"url": f"https://mirror.example/{gid}.txt", "host": "mirror.example", "status": 200})
        return False, {"url": f"https://mirror.example/{gid}.txt", "mirror": "https://mirror.example", "size": 10}

    def listing(self, gid):
        raise AssertionError("not asked when the text is there")

    def edition(self, gid):
        self.calls.append(("import", gid))
        return False, collection(), b"w " * 31

    def audio(self, lid):
        self.calls.append(("audio", lid))
        if lid == self.stop_at:
            raise KeyboardInterrupt
        if lid in self.audio_fails:
            raise fetch.FetchError(f"HTTP 503 for https://www.archive.org/download/item{lid}/a_01.mp3")
        return False, {"files": [{"name": "a_01.mp3", "size": 5, "duration_ms": 60_000, "section_title": "Ch 1",
                                  "ia_source": "derivative"}], "files_listed": 10, "partial": True,
                       "not_fetched": [{}] * 9}

    def recognise(self, lid):
        self.calls.append(("recognise", lid))
        return False, {"segments": [{"text": "one two three"}], "run": {"elapsed_ms": 1000, "cpu_ms": 900},
                       "audio": {"duration_ms": 60_000}}

    def locate(self, lid, gid):
        self.calls.append(("locate", lid))
        return timing_with([region(True)])


def test_a_failure_is_recorded_with_its_reason_and_the_survey_goes_on(tmp_path):
    steps = FakeSteps(audio_fails={2})
    entries = [entry(1, 11), entry(2, 12), entry(3, 13)]
    survey.run_survey(entries, tmp_path, steps)
    failed = json.loads((tmp_path / "results" / "2.json").read_text())
    assert failed["done"] is True
    assert failed["outcome"] == "audio_failed"
    assert "HTTP 503" in failed["reason"]
    audio_step = [s for s in failed["steps"] if s["name"] == "audio"][0]
    assert audio_step["status"] == "failed" and "FetchError" in audio_step["error"]
    assert audio_step["seconds"] >= 0
    assert [s["name"] for s in failed["steps"]] == ["text", "import", "audio"]
    assert ("recognise", 2) not in steps.calls
    after = json.loads((tmp_path / "results" / "3.json").read_text())
    assert after["outcome"] == "clear_winner"
    assert [s["name"] for s in after["steps"]] == ["text", "import", "audio", "recognise", "locate"]
    assert all(s["status"] == "ran" and s["seconds"] >= 0 for s in after["steps"])
    assert after["requests"][0]["host"] == "mirror.example"
    assert after["audio"]["name"] == "a_01.mp3" and after["audio"]["files_listed"] == 10
    assert after["recognition"]["words"] == 3
    assert after["location"]["main"]["place"] == "first_chapter"


def test_the_survey_resumes_where_it_stopped(tmp_path):
    entries = [entry(1, 11), entry(2, 12), entry(3, 13)]
    with pytest.raises(KeyboardInterrupt):
        survey.run_survey(entries, tmp_path, FakeSteps(stop_at=2))
    assert json.loads((tmp_path / "results" / "1.json").read_text())["done"] is True
    assert not (tmp_path / "results" / "2.json").exists()
    again = FakeSteps()
    survey.run_survey(entries, tmp_path, again)
    assert {lid for _, lid in again.calls} == {12, 13, 2, 3}  # recording 1 is not touched
    assert ("audio", 1) not in again.calls and ("text", 11) not in again.calls
    assert json.loads((tmp_path / "results" / "2.json").read_text())["outcome"] == "clear_winner"
    # a third run does nothing at all
    third = FakeSteps()
    survey.run_survey(entries, tmp_path, third)
    assert third.calls == []


def test_retry_runs_again_only_the_outcomes_named(tmp_path):
    entries = [entry(1, 11), entry(2, 12)]
    survey.run_survey(entries, tmp_path, FakeSteps(audio_fails={2}))
    again = FakeSteps()
    survey.run_survey(entries, tmp_path, again, retry={"audio_failed"})
    assert {lid for _, lid in again.calls} == {12, 2}
    assert json.loads((tmp_path / "results" / "2.json").read_text())["outcome"] == "clear_winner"


class OverlapSteps(FakeSteps):
    """Fails the test if two network steps, or an import, ever run at the same time; recognition is slow."""

    def __init__(self):
        super().__init__()
        import threading
        self.busy = threading.Lock()
        self.overlaps = 0
        self.recognising = 0
        self.most_recognising = 0
        self.guard = threading.Lock()

    def _exclusive(self, call):
        import time as _time
        if not self.busy.acquire(blocking=False):
            self.overlaps += 1
            self.busy.acquire()
        try:
            _time.sleep(0.05)  # long enough for another worker to start recognising meanwhile
            return call()
        finally:
            self.busy.release()

    def text(self, gid):
        requests = self.requests
        out = self._exclusive(lambda: FakeSteps.text(self, gid))
        assert requests is self.requests  # the request log is this recording's own
        return out

    def edition(self, gid):
        return self._exclusive(lambda: FakeSteps.edition(self, gid))

    def audio(self, lid):
        return self._exclusive(lambda: FakeSteps.audio(self, lid))

    def recognise(self, lid):
        import time as _time
        with self.guard:
            self.recognising += 1
            self.most_recognising = max(self.most_recognising, self.recognising)
        _time.sleep(0.4)  # longer than one recording's three locked steps
        with self.guard:
            self.recognising -= 1
        return FakeSteps.recognise(self, lid)


def test_only_the_locked_steps_point_the_request_log(tmp_path):
    """Recognition and locating run outside the lock: if they pointed the shared request log at their
    own record, another recording's download running meanwhile would be logged in the wrong record."""
    begun = []

    class Steps(FakeSteps):
        def begin(self, requests):
            begun.append(len(self.calls))  # how many actions had run when the log was pointed
            super().begin(requests)

    steps = Steps()
    survey.run_survey([entry(1, 11)], tmp_path, steps)
    assert [name for name, _ in steps.calls] == ["text", "import", "audio", "recognise", "locate"]
    assert begun == [0, 1, 2]  # before text, import and audio only


def test_workers_overlap_recognition_but_never_two_requests(tmp_path):
    entries = [entry(n, 10 + n) for n in range(1, 7)]
    steps = OverlapSteps()
    records = survey.run_survey(entries, tmp_path, steps, workers=3)
    assert steps.overlaps == 0
    assert steps.most_recognising >= 2
    assert [r["librivox_id"] for r in records] == [1, 2, 3, 4, 5, 6]
    for n in range(1, 7):
        rec = json.loads((tmp_path / "results" / f"{n}.json").read_text())
        assert rec["outcome"] == "clear_winner"
        assert [r["url"] for r in rec["requests"]] == [f"https://mirror.example/{10 + n}.txt"]


def test_only_the_draw_is_ever_surveyed():
    draw = {"size": 2, "draw": [1, 2], "draw_details": [entry(1, 11), entry(2, 12)]}
    assert [e["librivox_id"] for e in survey.entries_of(draw)] == [1, 2]
    assert [e["librivox_id"] for e in survey.entries_of(draw, only=[2])] == [2]
    with pytest.raises(survey.SurveyError, match="not in the draw"):
        survey.entries_of(draw, only=[3])
    with pytest.raises(survey.SurveyError):
        survey.entries_of({"size": 3, "draw": [1, 2], "draw_details": draw["draw_details"]})
    with pytest.raises(survey.SurveyError):
        survey.entries_of({"size": 2, "draw": [1, 2], "draw_details": [entry(2, 12), entry(1, 11)]})


def test_counting_http_records_each_request_by_host():
    from support_fetch import FakeHttp
    log = []
    http = survey.CountingHttp(FakeHttp({"https://archive.org/metadata/x": b"{}"}))
    http.log = log
    http.open("https://archive.org/metadata/x")
    http.open("https://mirror.example/nothing")
    assert [(e["host"], e["status"]) for e in log] == [("archive.org", 200), ("mirror.example", 404)]
    assert survey.requests_by_host([{"requests": log}, {"requests": log[:1]}]) == {"archive.org": 2, "mirror.example": 1}


def test_the_survey_root_links_the_shared_models_and_build(tmp_path):
    shared = tmp_path / "data"
    (shared / "models").mkdir(parents=True)
    (shared / "build").mkdir()
    root = shared / "survey" / "2026-11-30"
    survey.link_shared(root, shared)
    assert (root / "models").is_symlink() and (root / "models").resolve() == (shared / "models").resolve()
    assert (root / "build").resolve() == (shared / "build").resolve()
    survey.link_shared(root, shared)  # a second time is fine
    (root / "models").unlink()
    (root / "models").mkdir()
    with pytest.raises(survey.SurveyError):
        survey.link_shared(root, shared)


# --- the live steps work on a recording fetched in part ----------------------------------------

def test_the_live_steps_say_that_the_recording_is_fetched_in_part(tmp_path, monkeypatch):
    """The survey fetches only the first file, and `prepare` and `match` refuse such a recording
    unless they are told it is meant."""
    from libretto_tools import match, paths, prepare

    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    folder = paths.recording_dir(7)
    folder.mkdir(parents=True)
    (folder / "recording.json").write_text(json.dumps({"partial": True, "files": []}))
    timing = folder / "timing.json"
    timing.write_text(json.dumps({"format": 1}))
    seen = {}

    def recording_state(lid, partial_ok=False):
        seen["partial_ok"] = partial_ok
        return None

    def run(*args, **kwargs):
        seen["partial"] = kwargs.get("partial", False)
        return timing

    monkeypatch.setattr(prepare, "recording_state", recording_state)
    monkeypatch.setattr(match, "run", run)
    steps = survey.LiveSteps(http=object())
    steps.audio(7)
    steps.locate(7, 11)
    assert seen == {"partial_ok": True, "partial": True}
