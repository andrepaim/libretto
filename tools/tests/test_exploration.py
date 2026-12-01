import json

import pytest

from libretto_tools import catalog, exploration
from support_catalog import CatalogHttp, FakeResponse, book


GENRE_IDS = {"General Fiction": 15, "Short Stories": 31, "Romance": 27, "Plays": 24, "Tragedy": 61, "Comedy": 57,
             "Dramatic Readings": 7, "Poetry": 25, "Anthologies": 62, "Single author": 63, "Epics": 66,
             "Multi-version": 71, "*Non-fiction": 36, "History": 87, "Humorous Fiction": 19, "Memoirs": 111}


def raw(id, genres=("General Fiction",), **kw):
    r = book(id, **kw)
    r["genres"] = [{"id": str(GENRE_IDS[g]), "name": g} for g in genres]
    return r


def rec(id, genres=("General Fiction",), **kw):
    return catalog.normalise(raw(id, genres, **kw))


def solo(id, **kw):
    kw.setdefault("author", (f"F{id}", f"L{id}", "", ""))
    return rec(id, **kw)


def scan_link(ident):
    return f"https://archive.org/details/{ident}/page/n7/mode/2up"


def downloads_of(records, counts=None):
    counts = counts or {}
    return {r["ia_identifier"]: counts.get(r["id"], 1000 - r["id"]) for r in records}


def one_of_each():
    """One eligible recording of each kind, ids 1 to 6, and more after them."""
    return [
        solo(1, genres=("Plays", "Tragedy")),
        solo(2, genres=("Single author",)),
        solo(3, readers=("1", "2", "3")),
        solo(4, language="Portuguese"),
        solo(5, language="Spanish"),
        solo(6, text=scan_link("item6scan")),
        solo(7),  # English one-reader prose with a Gutenberg link: the first product, no kind
    ]


def public_scan(ident, files=None):
    files = files if files is not None else [f"{ident}.pdf", f"{ident}_djvu.txt", f"{ident}_djvu.xml"]
    return {"metadata": {"identifier": ident, "mediatype": "texts"}, "files": [{"name": n} for n in files]}


def no_lookup(ident):
    raise AssertionError(f"looked up {ident}")


# --- the kinds ----------------------------------------------------------------------------------

def test_each_kind_takes_the_recording_made_for_it():
    records = one_of_each()
    result = exploration.select(records, downloads_of(records), lookup=lambda i: public_scan(i))
    chosen = {c["kind"]: c["librivox_id"] for c in result["chosen"]}
    assert chosen == {"play": 1, "poetry": 2, "many_readers": 3, "portuguese": 4, "german_spanish": 5,
                      "archive_scan": 6}
    assert [c["kind"] for c in result["chosen"]] == list(exploration.KINDS)


def test_kinds_follow_downloads_most_first_and_ties_go_to_the_lower_id():
    records = [solo(10, genres=("Plays",)), solo(11, genres=("Comedy",)), solo(12, genres=("Tragedy",))]
    downloads = downloads_of(records, {10: 5, 11: 9, 12: 9})
    result = exploration.select(records, downloads, lookup=no_lookup)
    play = next(k for k in result["kinds"] if k["kind"] == "play")
    assert [c["librivox_id"] for c in play["candidates"]] == [11, 12, 10]
    assert play["chosen"] == 11


@pytest.mark.parametrize("record,kind,why", [
    (solo(1, genres=("Dramatic Readings",)), "play", "no Plays genre"),        # a performance style, not a play
    (solo(1, genres=("Plays", "Poetry")), "play", "a poetry genre"),
    (solo(1, genres=("Plays",), readers=("1", "2")), "play", "more than one reader"),
    (solo(1, genres=("Plays",), language="German"), "play", "not English"),
    (solo(1, genres=("Poetry",)), "poetry", "no poetry collection genre"),        # Poetry alone may be one poem
    (solo(1, genres=("Epics",)), "poetry", "no poetry collection genre"),
    (solo(1, genres=("Multi-version",)), "poetry", "no poetry collection genre"),
    (solo(1, genres=("Single author", "Comedy")), "poetry", "a drama genre"),
    (solo(1, readers=("1",)), "many_readers", "one reader"),
    (solo(1, readers=("1", "2"), genres=("Short Stories",)), "many_readers", "a collection genre"),
    (solo(1, readers=("1", "2"), genres=("*Non-fiction", "History")), "many_readers", "no fiction genre"),
    (solo(1, readers=("1", "2"), genres=("Plays", "Humorous Fiction")), "many_readers", "a drama genre"),
    (solo(1, language="Portuguese", genres=("Single author",)), "portuguese", "not prose: poetry"),
    (solo(1, language="Portuguese", readers=("1", "2")), "portuguese", "more than one reader"),
    (solo(1, language="Portuguese", text="http://www.dominiopublico.gov.br/x.pdf"), "portuguese",
     "no Project Gutenberg book link"),
    (solo(1, language="French"), "german_spanish", "not German or Spanish"),
    (solo(1), "archive_scan", "the text link is not an Internet Archive item"),
    (solo(1, text=scan_link("x"), genres=("Plays",)), "archive_scan", "not prose: drama"),
])
def test_what_keeps_a_recording_out_of_a_kind(record, kind, why):
    assert exploration.kind_reason(kind, record) == why


def test_common_conditions_apply_to_every_kind_with_the_first_reason():
    records = [
        solo(1, genres=("Plays",)),
        solo(2, genres=("Plays",), secs=0),                       # not published: no length
        solo(3, genres=("Plays",), author=("", "Various", "", "")),
        solo(4, genres=("Plays",), title="Pride and Prejudice", author=("Jane", "Austen", "1775", "1817")),
        solo(5, genres=("Plays",), secs=5 * 3600),                # exactly 5 hours is allowed
        solo(7, genres=("Plays",), secs=5 * 3600 + 1),
    ]
    downloads = downloads_of(records)
    del downloads[records[0]["ia_identifier"]]
    records.append(solo(6, genres=("Plays",)))
    downloads[records[-1]["ia_identifier"]] = 1
    result = exploration.select(records, downloads, lookup=no_lookup)
    reasons = result["reasons"]
    assert reasons["1"] == "no Archive download count"
    assert reasons["2"] == "no length given"
    assert reasons["7"] == "longer than 5 hours"
    assert reasons["3"] == "credited to Various"
    assert reasons["4"] == "an opened work"
    play = next(k for k in result["kinds"] if k["kind"] == "play")
    assert play["chosen"] == 5
    assert [c["librivox_id"] for c in play["candidates"]] == [5, 6]


def test_a_kind_with_no_candidate_is_reported_not_filled_from_another():
    records = [solo(1, genres=("Plays",))]
    result = exploration.select(records, downloads_of(records), lookup=no_lookup)
    assert [c["kind"] for c in result["chosen"]] == ["play"]
    poetry = next(k for k in result["kinds"] if k["kind"] == "poetry")
    assert poetry["chosen"] is None and poetry["candidates"] == []
    assert poetry["steps"][0] == {"name": "the common conditions", "left": 1}
    assert [s["name"] for s in poetry["steps"][1:]] == ["English", "Project Gutenberg book link", "one reader",
                                                         "a poetry collection genre", "no drama genre"]
    assert poetry["steps"][-1]["left"] == 0


# --- the test set is left alone ------------------------------------------------------------------

def test_the_fixed_test_set_is_the_one_the_brief_names():
    assert exploration.TEST_LIBRIVOX == (119, 448, 1557, 767, 426, 332, 819, 599, 64, 2694)
    assert exploration.TEST_GUTENBERG == (17405, 74, 120, 1250, 5230, 55, 7439, 1874, 219, 113)


@pytest.mark.parametrize("record", [
    solo(426, genres=("Plays",)),                                                      # a test recording itself
    solo(30, genres=("Plays",), text="https://www.gutenberg.org/ebooks/5230"),        # its text
    solo(31, genres=("Plays",), text="http://www.gutenberg.org/etext/120", readers=("1", "2")),
    solo(32, genres=("Plays",), title="Treasure Island (Dramatic Reading)",
         text="https://www.gutenberg.org/ebooks/27780"),                               # the same title, another text
    solo(33, genres=("Plays",), title="The Invisible Man", text="https://archive.org/details/invisibleman00well"),
    solo(34, language="Spanish", title="Isla del tesoro"),  # not caught by title: only translated titles differ
])
def test_no_recording_of_a_test_text_or_title_is_ever_a_candidate(record):
    records = [record, solo(99, genres=("Plays",))]
    result = exploration.select(records, downloads_of(records), lookup=lambda i: public_scan(i))
    candidates = {c["librivox_id"] for k in result["kinds"] for c in k["candidates"]}
    if record["id"] == 34:
        assert 34 in candidates  # a known gap of reading titles, stated in the report
        return
    assert record["id"] not in candidates
    assert result["reasons"][str(record["id"])] == "a test-set work"


def test_the_same_work_as_a_test_recording_is_left_out_whatever_its_link():
    # recording 64 is Heart of Darkness (Gutenberg 219); another of its recordings links another edition
    test = solo(64, title="Heart of Darkness", author=("Joseph", "Conrad", "1857", "1924"),
                text="https://www.gutenberg.org/ebooks/219")
    other = solo(40, title="Heart of Darkness (version 3)", author=("Joseph", "Conrad", "1857", "1924"),
                 readers=("1", "2", "3"), text="https://www.gutenberg.org/ebooks/526")
    records = [test, other]
    result = exploration.select(records, downloads_of(records), lookup=no_lookup)
    assert result["reasons"]["40"] == "a test-set work"
    assert not any(k["candidates"] for k in result["kinds"])


def test_a_gutenberg_number_equal_to_a_test_librivox_id_is_not_mistaken_for_it():
    # LibriVox 64 is a test recording; Gutenberg 64 (The Gods of Mars) is one of the next ten, also left out
    r = solo(41, readers=("1", "2"), text="https://www.gutenberg.org/ebooks/64")
    assert exploration.test_set_reason(r) == "a test-set work"
    r2 = solo(42, readers=("1", "2"), text="https://www.gutenberg.org/ebooks/65")
    assert exploration.test_set_reason(r2) is None


# --- the Internet Archive scan --------------------------------------------------------------------

@pytest.mark.parametrize("url,ident,name", [
    ("https://archive.org/details/gentlemenpreferb0000unse/page/n7/mode/2up", "gentlemenpreferb0000unse", None),
    ("https://www.archive.org/details/flatlandromanceo00abbouoft", "flatlandromanceo00abbouoft", None),
    ("https://www.archive.org/stream/minordialoguesto00seneuoft#page/288/mode/2up", "minordialoguesto00seneuoft", None),
    ("https://archive.org/stream/x00/x00_djvu.txt", "x00", "x00_djvu.txt"),
    ("https://archive.org/download/y11/y11.pdf", "y11", "y11.pdf"),
    ("https://archive.org/details/", None, None),
    ("https://archive.org/search.php?query=x", None, None),
    ("https://www.gutenberg.org/ebooks/5", None, None),
])
def test_archive_item_of_a_text_link(url, ident, name):
    assert exploration.archive_item(url) == ((ident, name) if ident else None)


def test_a_scan_with_a_gutenberg_text_elsewhere_in_the_catalog_is_not_an_only_text():
    scan = solo(50, text=scan_link("flatland00"), title="Flatland", author=("Edwin", "Abbott", "1838", "1926"))
    other = solo(51, title="Flatland (version 2)", author=("Edwin", "Abbott", "1838", "1926"),
                 readers=("1", "2"), text="https://www.gutenberg.org/ebooks/97")
    records = [scan, other]
    result = exploration.select(records, downloads_of(records), lookup=no_lookup)
    scan_kind = next(k for k in result["kinds"] if k["kind"] == "archive_scan")
    assert scan_kind["candidates"] == []
    assert result["kind_reasons"]["archive_scan"]["50"] == "another recording of the work links a Gutenberg text"


def test_the_scan_is_the_first_candidate_whose_item_has_a_public_ocr_text():
    records = [solo(60, text=scan_link("lent0000unse")), solo(61, text=scan_link("notext")),
               solo(62, text=scan_link("good00")), solo(63, text=scan_link("later00"))]
    answers = {
        "lent0000unse": {"metadata": {"identifier": "lent0000unse", "access-restricted-item": "true"},
                         "files": [{"name": "lent0000unse_djvu.txt", "private": "true"}]},
        "notext": public_scan("notext", files=["notext.mp3"]),
        "good00": public_scan("good00"),
    }
    asked = []

    def lookup(ident):
        asked.append(ident)
        return answers[ident]

    result = exploration.select(records, downloads_of(records), lookup=lookup)
    scan_kind = next(k for k in result["kinds"] if k["kind"] == "archive_scan")
    assert scan_kind["chosen"] == 62
    assert asked == ["lent0000unse", "notext", "good00"]  # in order, and no further
    looked = {l["identifier"]: l for l in scan_kind["lookups"]}
    assert looked["lent0000unse"]["ocr"] is None and "restricted" in looked["lent0000unse"]["why"]
    assert looked["notext"]["why"] == "no OCR text (_djvu.txt) in the item"
    assert looked["good00"]["ocr"] == "good00_djvu.txt"
    chosen = next(c for c in result["chosen"] if c["kind"] == "archive_scan")
    assert chosen["ocr_url"] == "https://archive.org/download/good00/good00_djvu.txt"


def test_ocr_file_named_by_the_link_or_the_first_by_name():
    item = public_scan("vol", files=["vol2_djvu.txt", "vol1_djvu.txt", "vol1.pdf"])
    assert exploration.ocr_file(item, None) == ("vol1_djvu.txt", None)
    assert exploration.ocr_file(item, "vol2.pdf") == ("vol2_djvu.txt", None)
    assert exploration.ocr_file({"is_dark": True, "files": []}, None)[0] is None
    assert exploration.ocr_file({}, None) == (None, "the Archive has no such item")


def test_scan_lookups_stop_after_a_limit():
    records = [solo(70 + i, text=scan_link(f"none{i}")) for i in range(15)]
    asked = []
    result = exploration.select(records, downloads_of(records),
                                lookup=lambda i: asked.append(i) or public_scan(i, files=[]))
    assert len(asked) == exploration.MAX_SCAN_LOOKUPS
    assert next(k for k in result["kinds"] if k["kind"] == "archive_scan")["chosen"] is None


# --- what is run on each -----------------------------------------------------------------------

def test_commands_english_get_the_prepared_configuration_and_the_rest_methods_a_and_b():
    english = exploration.commands({"kind": "play", "librivox_id": 243, "language": "English"}, "2026-11-30")
    preps = [c for c in english if c[:3] == ["-m", "libretto_tools.prepare", "243"]]
    assert ["-m", "libretto_tools.prepare", "243", "--config", "tiny-phone", "--method", "C"] in preps
    assert any(c[:3] == ["-m", "libretto_tools.check", "243"] and "tiny-phone-C" in c for c in english)
    assert any(c[:3] == ["-m", "libretto_tools.evidence", "summary"] for c in english)
    other = exploration.commands({"kind": "portuguese", "librivox_id": 14431, "language": "Portuguese"}, "2026-11-30")
    preps = [c for c in other if c[1] == "libretto_tools.prepare"]
    assert ["-m", "libretto_tools.prepare", "14431", "--config", "tiny-phone", "--method", "A"] in preps
    assert ["-m", "libretto_tools.prepare", "14431", "--config", "base-phone-tokens", "--method", "B"] in preps
    assert not any("C" == c[-1] for c in preps)


def test_the_scan_is_fetched_and_imported_by_the_exploration_itself():
    cmds = exploration.commands({"kind": "archive_scan", "librivox_id": 9, "language": "English"}, "2026-11-30")
    assert cmds == [["-m", "libretto_tools.exploration", "scan-text", "--catalog", "2026-11-30"]]


def test_commands_refuse_a_test_recording():
    with pytest.raises(exploration.ExplorationError):
        exploration.commands({"kind": "play", "librivox_id": 1557, "language": "English"}, "2026-11-30")


# --- the command, on a copy on disk -------------------------------------------------------------

def _copy_on_disk(tmp_path, monkeypatch, books):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    monkeypatch.setattr(catalog.time, "sleep", lambda s: None)
    items = [{"identifier": b["url_iarchive"].rsplit("/", 1)[1], "downloads": 1000 - int(b["id"])} for b in books]
    http = CatalogHttp(books, items=items, scrape_count=100)
    catalog.copy_librivox("2026-11-30", http=http, page_size=100)
    catalog.copy_downloads("2026-11-30", http=http)


class ArchiveHttp:
    def __init__(self, answers):
        self.answers = answers
        self.requests = []

    def open(self, url, headers=None):
        self.requests.append((url, dict(headers or {})))
        ident = url.rsplit("/", 1)[1]
        if ident in self.answers:
            return FakeResponse(200, json.dumps(self.answers[ident]).encode())
        return FakeResponse(200, b"{}")


def test_select_writes_the_choice_and_keeps_the_archive_answers(tmp_path, monkeypatch):
    books = [raw(1, ("Plays",), author=("A", "A", "", "")),
             raw(6, text="https://archive.org/details/item6scan", author=("B", "B", "", ""))]
    _copy_on_disk(tmp_path, monkeypatch, books)
    http = ArchiveHttp({"item6scan": public_scan("item6scan")})
    # this invented copy does not give the fixed test set, so the guard refuses it ...
    with pytest.raises(exploration.ExplorationError, match="not the fixed test set"):
        exploration.write_selection("2026-11-30", http=http)
    assert http.requests == []  # ... before asking anything
    out = exploration.write_selection("2026-11-30", http=http, verify=False)
    assert out == tmp_path / "exploration" / "2026-11-30" / "exploration.json"
    doc = json.loads(out.read_text())
    assert doc["rule"]["version"] == exploration.RULE_VERSION
    assert len(doc["catalog"]["manifest_sha256"]) == 64
    assert {c["kind"]: c["librivox_id"] for c in doc["chosen"]} == {"play": 1, "archive_scan": 6}
    saved = tmp_path / "exploration" / "2026-11-30" / "archive" / "item6scan.metadata.json"
    assert json.loads(saved.read_text())["files"][1]["name"] == "item6scan_djvu.txt"
    ua = http.requests[0][1]["User-Agent"]
    assert ua.startswith("libretto") and "@" not in ua
    # a second run asks nothing: the answer is kept
    again = ArchiveHttp({})
    exploration.write_selection("2026-11-30", http=again, verify=False)
    assert again.requests == []
    assert json.loads(out.read_text())["chosen"] == doc["chosen"]
    md = exploration.markdown(doc)
    assert "| play |" in md and "item6scan" in md


def test_scan_text_fetches_the_ocr_once_and_records_what_the_importer_said(tmp_path, monkeypatch):
    from libretto_tools import prepare

    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    exploration._write(tmp_path / "exploration" / "d" / "exploration.json", {"chosen": [
        {"kind": "archive_scan", "librivox_id": 6, "scan_identifier": "s00",
         "ocr_url": "https://archive.org/download/s00/s00_djvu.txt"}]})

    class TextHttp:
        def __init__(self):
            self.requests = []

        def open(self, url, headers=None):
            self.requests.append((url, headers))
            return FakeResponse(200, b"THE BOOK\n\nIt was a dark night.\n", {"ETag": '"abc"'})

    def refuse(source, url, out, log=None):
        raise prepare.PrepareError("the importer failed: no Project Gutenberg start marker found")

    monkeypatch.setattr(prepare, "run_importer", refuse)
    http = TextHttp()
    out = exploration.scan_text("d", http=http, say=lambda s: None)
    result = json.loads(out.read_text())
    assert result["imported"] is False and "start marker" in result["error"]
    assert result["source"]["url"] == "https://archive.org/download/s00/s00_djvu.txt"
    assert (tmp_path / "exploration" / "d" / "scan" / "s00" / "source.txt").read_bytes().startswith(b"THE BOOK")
    assert http.requests[0][1]["User-Agent"] == exploration.fetch.USER_AGENT
    exploration.scan_text("d", http=http, say=lambda s: None)
    assert len(http.requests) == 1  # kept, not fetched again
