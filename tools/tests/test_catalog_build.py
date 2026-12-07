"""The catalog builder (docs/formats.md section 15), on a small invented catalog copy."""
import gzip
import json
import os
import shutil
from pathlib import Path

import pytest

from libretto_tools import catalog, catalog_build as cb, pack_validate
from support_catalog import book
from support_catalog_build import (DATE, READ_AT, REPO, books, items, pack_for, write_copy, write_pack)

FIXTURES = REPO / "testdata" / "catalog"
NO_CORRECTIONS = {"format": 1, "split": [], "join": []}


@pytest.fixture
def data(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    write_copy(tmp_path)
    write_pack(tmp_path, 1, "item1_librivox", ["file_01_64kb.mp3", "file_02_64kb.mp3", "file_03_64kb.mp3"])
    return tmp_path


def build(data, **options):
    options.setdefault("corrections", NO_CORRECTIONS)
    return cb.build(catalog.load(data / "catalog" / DATE), cb.load_packs(data), **options)


def by_id(cat):
    return {r["id"]: r for r in cat["recordings"]}


# --- the format -------------------------------------------------------------------------------------

def test_the_invented_pack_is_valid():
    assert pack_validate.validate_pack(pack_for(1, "x", ["a", "b", "c"])) == []


def test_the_main_file_names_its_input_and_its_rule(data):
    cat = build(data).catalog
    assert list(cat)[:2] == ["format", "kind"]
    assert cat["format"] == 1 and cat["kind"] == "libretto-catalog"
    assert cat["catalog_date"] == DATE
    manifest = (data / "catalog" / DATE / "manifest.json").read_bytes()
    assert cat["copy_sha256"] == catalog.hashlib.sha256(manifest).hexdigest()
    assert cat["downloads_read_at"] == READ_AT
    assert cat["tool"] == {"name": "libretto_tools.catalog_build", "version": cb.VERSION}
    assert cat["selection"] == "all"
    assert cat["rights"] == {"rule": "none"}
    assert cat["left_out"] == {"no_audio": 1, "rights": 0}
    assert [r["id"] for r in cat["recordings"]] == [1, 2, 3, 4, 5, 6, 7, 9]


def test_a_recording_has_what_the_screens_and_the_player_need(data):
    r = by_id(build(data).catalog)[1]
    assert list(r) == ["id", "title", "sort_title", "authors", "translators", "language", "readers", "one_reader",
                       "seconds", "file_count", "missing_files", "files", "genres", "description", "ia_identifier",
                       "downloads", "downloads_month", "rank", "work", "text_source", "offers", "librivox_url"]
    assert r["title"] == "The Quiet Garden" and r["sort_title"] == "Quiet Garden"
    assert r["authors"] == [{"id": r["authors"][0]["id"], "first_name": "Ann", "last_name": "Author",
                             "born": "1800", "died": "1870", "death_year": 1870}]
    assert isinstance(r["authors"][0]["id"], int)
    assert r["translators"] == []
    assert r["language"] == "English"
    assert r["readers"] == [{"id": 10, "name": "Reader 10"}] and r["one_reader"] is True
    assert r["seconds"] == 7200 and r["file_count"] == 3 and r["missing_files"] == 0
    assert r["genres"] == ["Children's Fiction"]
    assert r["description"] == "A girl finds a garden & a key.\n(Summary by a reader)"
    assert r["ia_identifier"] == "item1_librivox"
    assert r["downloads"] == 5000 and r["downloads_month"] == 40
    assert r["text_source"] == {"url": "https://www.gutenberg.org/ebooks/5001", "kind": "gutenberg", "gutenberg_id": 5001}
    assert r["offers"] == {"read_along": True, "transcript": False, "text": False}
    assert r["librivox_url"] == "https://librivox.org/the-quiet-garden-by-ann-author/"


def test_files_carry_their_address_length_readers_and_what_the_pack_knows(data):
    cat = by_id(build(data).catalog)
    pack = pack_for(1, "item1_librivox", ["file_01_64kb.mp3", "file_02_64kb.mp3", "file_03_64kb.mp3"])
    first = cat[1]["files"][0]
    assert first == {"title": "Chapter 1", "seconds": 2400, "readers": [10], "name": "file_01_64kb.mp3",
                     "size": pack["recording"]["files"][0]["size"], "sha1": pack["recording"]["files"][0]["sha1"]}
    two = cat[2]["files"]
    assert [f["readers"] for f in two] == [[11], [12]]
    assert all(f["size"] is None and f["sha1"] is None for f in two)
    assert cat[2]["one_reader"] is False
    # a file kept in another Archive item keeps LibriVox's whole address
    nine = cat[9]["files"]
    assert nine[0]["name"] == "file_01_64kb.mp3" and "url" not in nine[0]
    assert nine[1]["url"] == "https://www.archive.org/download/item9b_librivox/poem, part 2_64kb.mp3"
    assert "name" not in nine[1]
    assert cat[9]["description"] == "Songs of the sea.\nRead in one sitting."


def test_a_section_without_an_address_is_counted_not_listed_and_a_project_without_audio_is_left_out(data):
    cat = by_id(build(data).catalog)
    assert cat[6]["file_count"] == 2 and cat[6]["missing_files"] == 1 and len(cat[6]["files"]) == 2
    assert 8 not in cat


@pytest.mark.parametrize("title,expected", [
    ("Emma (Version 2)", "Emma"), ("Emma (version 12)", "Emma"), ("Emma (ver 3)", "Emma"), ("Emma (Ver. 3)", "Emma"),
    ("Pinocchio (versione 2)", "Pinocchio"), ("Quijote (versión 2)", "Quijote"), ("Os Lusíadas (versão 2)", "Os Lusíadas"),
    ("Sign of the Four (version 2 dramatic reading)", "Sign of the Four (Dramatic Reading)"),
    ("Sign of the Four (Version 3, Dramatic Reading)", "Sign of the Four (Dramatic Reading)"),
    ("Sign of the Four (version 4 - dramatic reading)", "Sign of the Four (Dramatic Reading)"),
    ("Sign of the Four (Dramatic Reading)", "Sign of the Four (Dramatic Reading)"),
    ("Emma (Abridged)", "Emma (Abridged)"), ("Version 2 of Nothing", "Version 2 of Nothing"),
])
def test_the_version_marker_goes_and_a_dramatic_reading_says_so_once(title, expected):
    assert cb.strip_version(title) == expected


def test_a_dramatic_reading_is_grouped_with_the_other_recordings_of_its_work(data):
    records = [book(1, "Sign of the Four", author=("A", "Doyle", "1859", "1930")),
               book(2, "Sign of the Four (version 2 dramatic reading)", author=("A", "Doyle", "1859", "1930")),
               book(3, "Sign of the Four (Abridged)", author=("A", "Doyle", "1859", "1930"))]
    write_copy(data, records, [])
    cat = by_id(build(data).catalog)
    assert [cat[i]["work"] for i in (1, 2, 3)] == [1, 1, 3]


def test_an_author_counts_as_translated_in_a_language_when_a_quarter_of_its_recordings_there_list_a_translator(data):
    james = ("Henry", "James", "1843", "1916")
    odd = book(1, "Odd One", author=james, translators=(("T", "Ranslator", "1850", "1900"),))
    others = [book(i, "Ambassadors" if i < 4 else f"Novel {i}", author=james, text=f"https://example.org/{i}")
              for i in range(2, 6)]
    various = [book(6, "Collection A", author=("", "Various", "", ""), translators=(("T", "Ranslator", "1850", "1900"),)),
               book(7, "Collection B", author=("", "Various", "", ""))]
    write_copy(data, [odd] + others + various, [])
    result = build(data)
    cat = by_id(result.catalog)
    assert cat[2]["work"] == cat[3]["work"] == 2  # 1 of 5 is not a quarter: James is read in the original
    reasons = {e["id"]: e["reasons"] for e in result.report["rights"]["sample"]}
    assert 7 in reasons and "translation_unresolved" not in reasons[7]  # Various says nothing of Various
    assert all(i not in reasons for i in (2, 3, 4, 5))


def test_the_same_gutenberg_book_at_two_addresses_is_the_same_text_for_grouping(data):
    wilde = ("Oscar", "Wilde", "1854", "1900")
    salome = book(1, "Salome", author=wilde, translators=(("Alfred", "Douglas", "1870", "1945"),))
    one = book(2, "Earnest", author=wilde, text="https://www.gutenberg.org/etext/844")
    two = book(3, "Earnest", author=wilde, text="https://www.gutenberg.org/ebooks/844")
    three = book(4, "Earnest", author=wilde, text="https://www.gutenberg.org/ebooks/845")
    write_copy(data, [salome, one, two, three], [])
    cat = by_id(build(data).catalog)
    assert [cat[i]["work"] for i in (2, 3, 4)] == [2, 2, 4]


def test_titles_lose_the_version_marker_and_regain_the_article(data):
    cat = by_id(build(data).catalog)
    assert (cat[7]["title"], cat[7]["sort_title"]) == ("The Quiet garden", "Quiet garden")
    assert (cat[4]["title"], cat[4]["sort_title"]) == ("The Crocodile Tale", "Crocodile Tale")
    assert (cat[5]["title"], cat[5]["sort_title"]) == ("Крокодил", "Крокодил")
    assert cat[6]["title"] == "Short Poetry Collection 001"


@pytest.mark.parametrize("title,address,expected", [
    ("Secret Garden", "https://librivox.org/the-secret-garden-by-frances-hodgson-burnett/", "The Secret Garden"),
    ("Tale of Two Cities", "https://librivox.org/a-tale-of-two-cities-by-charles-dickens/", "A Tale of Two Cities"),
    ("Ideal Husband", "https://librivox.org/an-ideal-husband-by-oscar-wilde/", "An Ideal Husband"),
    ("Theory of Moral Sentiments", "https://librivox.org/the-theory-of-moral-sentiments-by-adam-smith/",
     "The Theory of Moral Sentiments"),
    ("Theodore", "https://librivox.org/theodore-by-someone/", "Theodore"),
    ("Alice's Adventures", "https://librivox.org/the-alices-adventures/", "The Alice's Adventures"),
    ("Anne of Green Gables", "https://librivox.org/anne-of-green-gables-by-lucy-maud-montgomery/",
     "Anne of Green Gables"),
    ("The Raven", "https://librivox.org/the-raven-by-poe/", "The Raven"),
    ("Garden", "https://librivox.org/the-quiet-garden/", "Garden"),
    ("Garden", "", "Garden"),
])
def test_the_article_comes_back_only_when_the_address_has_it_before_the_title(title, address, expected):
    assert cb.display_title(title, address) == expected


@pytest.mark.parametrize("title,address,archive,expected", [
    # LibriVox's "Title, The" form in the address
    ("Getting of Wisdom", "https://librivox.org/getting-of-wisdom-the-version-2-by-henry-handel-richardson/", None,
     "The Getting of Wisdom"),
    ("Getting of Wisdom", "https://librivox.org/getting-of-wisdom-by-h/", None, "Getting of Wisdom"),
    # the Archive item's title
    ("Call of the Wild", "https://librivox.org/call-of-the-wild-by-jack-london/", "The Call of the Wild",
     "The Call of the Wild"),
    ("Last of the Mohicans", "https://librivox.org/x/", "The Last of the Mohicans (version 2)", "The Last of the Mohicans"),
    ("Voice of the Ancient Bard", "https://librivox.org/x/", "The Voice of the Ancient Bard, by William Blake",
     "The Voice of the Ancient Bard"),
    ("Man", "https://librivox.org/x/", "The Man Who Was Thursday", "Man"),
    ("Invisible Man", "https://librivox.org/x/", "Invisible Man", "Invisible Man"),
    ("Invisible Man", "https://librivox.org/x/", "", "Invisible Man"),
])
def test_the_article_also_comes_back_from_the_title_form_of_the_address_and_from_the_archive(title, address, archive,
                                                                                              expected):
    assert cb.display_title(title, address, archive) == expected


@pytest.mark.parametrize("text,year", [
    ("1924", 1924), (" c. 1850", 1850), ("ca. 1850", 1850), ("450 BCE", -450), ("c. 450 BCE", -450),
    ("1850/1851", 1851), ("c. 500/450 BCE", -450), ("c. 9th cen", 900), ("12th cen", 1200), ("fl.1890", None),
    ("fl. 1890", None), ("?", None), ("", None), (None, None), ("99", 99), ("5", 5),
])
def test_death_years_are_read_as_the_latest_year_the_text_allows(text, year):
    assert cb.death_year(text) == year


@pytest.mark.parametrize("text,year", [
    ("after 1940", None), ("After 1940", None), ("post 1940", None), ("1940 or later", None), ("living", None),
    ("1940+", None), (">1940", None), ("1940s", 1949), ("c. 1940s", 1949), ("1800s", 1899), ("1940's", 1949),
    ("before 1940", 1940),
])
def test_a_death_date_with_no_latest_year_or_a_decade_is_not_read_as_its_first_year(text, year):
    assert cb.death_year(text) == year


def test_an_open_ended_death_date_leaves_the_recording_out_under_the_death_year_rule(data):
    records = books()
    records[0]["authors"][0]["dod"] = "after 1940"  # recording 1, otherwise kept by the rule
    write_copy(data, records, items())
    cat = build(data, rights="death-year").catalog
    assert 1 not in by_id(cat)


@pytest.mark.parametrize("html,text", [
    ("Plain.", "Plain."),
    ("<p>One</p><p>Two  words</p>", "One\nTwo words"),
    ("a<br />b<br/>c", "a\nb\nc"),
    ("<ul><li>x</li><li>y &eacute; &#233; &quot;q&quot;</li></ul>", "x\ny é é \"q\""),
    ("<p> </p>\n<p>Kept</p>\n\n", "Kept"),
    ("Tom &amp; Jerry <a href='x'>link</a>", "Tom & Jerry link"),
    ("", ""), (None, ""),
])
def test_descriptions_become_plain_text(html, text):
    assert cb.plain_text(html) == text


@pytest.mark.parametrize("url,expected", [
    ("", None),
    ("https://www.gutenberg.org/ebooks/113", {"kind": "gutenberg", "gutenberg_id": 113}),
    ("http://www.gutenberg.org/etext/40745", {"kind": "gutenberg", "gutenberg_id": 40745}),
    ("https://gutenberg.org/files/11/11-h/11-h.htm", {"kind": "gutenberg", "gutenberg_id": 11}),
    ("https://www.gutenberg.org/cache/epub/1342/pg1342.txt", {"kind": "gutenberg", "gutenberg_id": 1342}),
    ("http://www.gutenberg.org/1/2/3/1234/", {"kind": "gutenberg", "gutenberg_id": None}),
    ("http://www.gutenberg.org/77", {"kind": "gutenberg", "gutenberg_id": 77}),
    ("https://www.gutenberg.org/browse/authors/a", {"kind": "gutenberg", "gutenberg_id": None}),
    ("https://archive.org/details/x", {"kind": "archive", "gutenberg_id": None}),
    ("http://www.archive.org/stream/x", {"kind": "archive", "gutenberg_id": None}),
    ("http://www.projekt-gutenberg.org/x", {"kind": "other", "gutenberg_id": None}),
])
def test_the_text_source_is_classified(url, expected):
    got = cb.text_source(url)
    assert got == (None if expected is None else dict(url=url, **expected))


# --- grouping ---------------------------------------------------------------------------------------

def test_recordings_are_grouped_only_when_the_rule_is_sure(data):
    cat = by_id(build(data).catalog)
    assert cat[1]["work"] == cat[7]["work"] == 1
    # other translations, an unresolved translation, another language, a collection: each alone
    for i in (2, 3, 4, 5, 6, 9):
        assert cat[i]["work"] == i


def test_untranslated_recordings_group_on_the_same_text_even_when_the_author_is_translated(data, tmp_path):
    records = books()
    twin = book(10, "Crocodile Tale", author=("Iván", "Novelist", "1821", "1881"), readers=("20",))
    twin["url_text_source"] = "https://example.org/same"
    records[3]["url_text_source"] = "https://example.org/same"  # recording 4
    write_copy(data, records + [twin], items())
    cat = by_id(build(data).catalog)
    assert cat[10]["work"] == 4 and cat[4]["work"] == 4


def test_multilingual_and_anonymous_recordings_are_never_grouped_by_the_rule(data):
    anon = ("", "Anonymous", "", "")
    records = [book(1, "Beowulf", author=anon), book(2, "Beowulf", author=anon),
               book(3, "Songs", language="Multilingual"), book(4, "Songs", language="Multilingual"),
               book(5, "Tale", authors=[("A", "B", "1", "2"), ("C", "D", "1", "2")]),
               book(6, "Tale", authors=[("C", "D", "1", "2"), ("A", "B", "1", "2")])]
    write_copy(data, records, [])
    cat = by_id(build(data).catalog)
    assert [cat[i]["work"] for i in range(1, 7)] == [1, 2, 3, 4, 5, 5]


def test_the_corrections_file_overrides_the_rule_both_ways(data):
    corrections = {"format": 1, "split": [{"recordings": [7], "why": "abridged"}],
                   "join": [{"recordings": [2, 3, 999], "why": "one work after all"}]}
    result = build(data, corrections=corrections)
    cat = by_id(result.catalog)
    assert cat[1]["work"] == 1 and cat[7]["work"] == 7
    assert cat[2]["work"] == cat[3]["work"] == 2
    assert result.report["grouping"]["corrections_unknown_ids"] == [999]


def test_a_split_then_join_of_the_same_recording_is_refused(data):
    corrections = {"format": 1, "split": [{"recordings": [7], "why": "a"}], "join": [{"recordings": [7, 2], "why": "b"}]}
    with pytest.raises(cb.BuildError, match="7"):
        build(data, corrections=corrections)


def test_the_corrections_file_in_the_repository_is_valid():
    corrections = cb.load_corrections(cb.CORRECTIONS)
    assert corrections["format"] == 1
    for entry in corrections["split"] + corrections["join"]:
        assert entry["why"].strip() and entry["recordings"]


def test_the_report_counts_works_and_samples_groups_and_near_misses(data):
    grouping = build(data).report["grouping"]
    assert grouping["recordings"] == 8 and grouping["works"] == 7 and grouping["works_with_several"] == 1
    assert [g["recordings"] for g in grouping["groups_sample"]] == [[1, 7]]
    misses = {tuple(m["recordings"]): m["why"] for m in grouping["near_misses_sample"]}
    assert set(misses) == {(2, 3, 4)}
    assert "translators" in misses[(2, 3, 4)]


# --- ranking ----------------------------------------------------------------------------------------

def test_ranking_is_by_download_count_with_no_count_last_and_ties_by_id(data):
    result = build(data)
    cat = by_id(result.catalog)
    order = sorted(cat, key=lambda i: cat[i]["rank"])
    assert order == [6, 2, 1, 7, 3, 4, 9, 5]
    assert [cat[i]["rank"] for i in order] == list(range(1, 9))
    assert cat[5]["downloads"] is None and cat[5]["downloads_month"] is None
    top = result.report["ranking"]["top"]
    assert [t["id"] for t in top] == order
    assert top[0]["publicdate"] == "2006-01-01T00:00:00Z"
    assert [t["id"] for t in result.report["ranking"]["top_english"]] == [6, 2, 1, 7, 3, 4, 9]


# --- rights -----------------------------------------------------------------------------------------

def test_by_default_no_rights_rule_is_applied_but_the_plan_rule_is_reported(data):
    result = build(data)
    assert len(result.catalog["recordings"]) == 8
    rights = result.report["rights"]
    assert rights["rule"] == {"rule": "death-year", "term_years": 70, "year": 2026}
    assert rights["would_leave_out"] == 4
    assert rights["by_reason"] == {"no_death_year": 2, "died_too_recently": 1, "translation_unresolved": 1}
    assert {e["id"]: e["reasons"] for e in rights["sample"]} == {
        3: ["died_too_recently"], 4: ["translation_unresolved"], 6: ["no_death_year"], 9: ["no_death_year"]}


def test_the_death_year_rule_leaves_recordings_out_when_asked(data):
    cat = build(data, rights="death-year").catalog
    assert cat["rights"] == {"rule": "death-year", "term_years": 70, "year": 2026}
    assert [r["id"] for r in cat["recordings"]] == [1, 2, 5, 7]
    assert cat["left_out"] == {"no_audio": 1, "rights": 4}
    assert cb.validate(cat) == []


def test_a_shorter_term_leaves_out_less(data):
    cat = build(data, rights="death-year", term_years=50).catalog
    assert [r["id"] for r in cat["recordings"]] == [1, 2, 3, 5, 7]


# --- shapes, sameness, validation -------------------------------------------------------------------

def test_a_rebuild_gives_the_same_bytes(data):
    one = build(data)
    two = build(data)
    assert cb.dumps(one.catalog) == cb.dumps(two.catalog)
    assert cb.dumps(one.catalog).endswith(b"}\n") and b"\n" not in cb.dumps(one.catalog)[:-1]
    assert b": " not in cb.dumps(one.catalog) and "é".encode() in cb.dumps({"a": "é"})


def test_the_two_shapes_hold_the_same_values(data):
    cat = build(data).catalog
    index, details = cb.split(cat)
    assert index["kind"] == "libretto-catalog-index"
    assert all("files" not in r for r in index["recordings"])
    assert sorted(details) == [r["id"] for r in cat["recordings"]]
    for r in cat["recordings"]:
        d = details[r["id"]]
        assert d == {"format": 1, "kind": "libretto-catalog-detail", "catalog_date": DATE, "id": r["id"],
                     "files": r["files"]}
    joined = cb.join(index, details)
    assert cb.dumps(joined) == cb.dumps(cat)
    assert cb.validate(index, details) == []


def test_the_prepared_catalog_holds_only_prepared_recordings_with_the_full_ranks(data):
    cat = build(data).catalog
    small = cb.prepared(cat)
    assert small["selection"] == "prepared"
    assert [r["id"] for r in small["recordings"]] == [1]
    assert small["recordings"][0] == by_id(cat)[1]
    assert cb.validate(small) == []


def test_validate_refuses_what_the_format_forbids(data):
    cat = build(data).catalog
    assert cb.validate(cat) == []

    def broken(change):
        c = json.loads(cb.dumps(cat))
        change(c)
        return cb.validate(c)

    assert broken(lambda c: c.update(format=2))
    assert broken(lambda c: c.update(kind="other"))
    assert broken(lambda c: c["recordings"].reverse())
    assert broken(lambda c: c["recordings"][1].update(rank=c["recordings"][0]["rank"]))
    assert broken(lambda c: c["recordings"][0].update(file_count=9))
    assert broken(lambda c: c["recordings"][0]["files"][0].update(url="https://x"))
    assert broken(lambda c: c["recordings"][0]["files"][0].pop("name"))
    assert broken(lambda c: c["recordings"][0]["files"][0].update(sha1="ABC"))
    assert broken(lambda c: c["recordings"][0]["files"][0].update(readers=[999]))
    assert broken(lambda c: c["recordings"][1].update(one_reader=True))
    assert broken(lambda c: c["recordings"][0].update(seconds=1.0))
    assert broken(lambda c: c["recordings"][0].update(id=True))
    assert broken(lambda c: c["recordings"][0].update(work=12345))
    assert broken(lambda c: c["recordings"][0].pop("offers"))
    assert broken(lambda c: c["recordings"][0]["text_source"].update(kind="web"))
    assert broken(lambda c: c["recordings"][0]["authors"][0].update(death_year="1870"))
    assert cb.validate_bytes(b'{"format": 1, "x": NaN}')
    assert cb.validate_bytes(b"\xff")


@pytest.mark.parametrize("bad", [0, -1, 2147483647, 2**40, True, 1.0, "7"])
@pytest.mark.parametrize("people", ["authors", "translators"])
def test_an_author_or_translator_id_outside_1_to_2147483646_is_refused_in_both_shapes(data, people, bad):
    # #109: the phone's store keeps the id as id + 1 (0 for none) in a signed 32-bit number, and core
    # refuses such an id as a `field` problem; the validator must refuse it too.
    cat = json.loads(cb.dumps(build(data).catalog))
    with_people = next(r for r in cat["recordings"] if r[people])
    with_people[people][0]["id"] = bad
    where = f"recording {with_people['id']}.{people}[0].id"
    assert where in cb.validate(cat)
    index, details = cb.split(cat)
    assert where in cb.validate(index, details)


def _compact(record) -> int:
    return len(json.dumps(record, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))


@pytest.mark.parametrize("shape", ["one-file", "index"])
def test_a_recording_whose_json_is_over_8_mib_is_refused_as_too_large(data, shape):
    # #102: core's store keeps a recording's JSON of at most 8,388,608 bytes and refuses a catalog with a
    # longer one. A stand-in record: an invented description, padded to the limit and one byte past it.
    cat = json.loads(cb.dumps(build(data).catalog))
    if shape == "index":
        cat, details = cb.split(cat)
    else:
        details = None
    record = cat["recordings"][0]
    record["description"] += "é" * ((cb.MAX_RECORD_BYTES - _compact(record)) // 2)  # two bytes each in UTF-8
    record["description"] += "x" * (cb.MAX_RECORD_BYTES - _compact(record))
    assert _compact(record) == cb.MAX_RECORD_BYTES == 8_388_608
    assert cb.validate(cat, details) == []
    record["description"] += "x"
    problems = cb.validate(cat, details)
    assert problems == [f"recording {record['id']}: too_large: its JSON is 8388609 bytes, over 8388608"]


def test_the_builder_refuses_a_copy_with_a_recording_too_large_for_the_phone(data):
    records = books()
    records[0]["description"] = "x" * 8_388_608
    write_copy(data, records, items())
    with pytest.raises(cb.BuildError, match=r"recording 1: too_large"):
        build(data)


@pytest.mark.parametrize("good", [None, 1, 2147483646])
def test_an_author_id_from_1_to_2147483646_or_null_is_valid(data, good):
    cat = json.loads(cb.dumps(build(data).catalog))
    cat["recordings"][0]["authors"][0]["id"] = good
    assert cb.validate(cat) == []


@pytest.mark.parametrize("bad", ["0", "-5", "2147483647", "99999999999"])
def test_the_builder_refuses_a_copy_with_an_author_or_translator_id_the_phone_cannot_keep(data, bad):
    records = books()
    records[0]["authors"][0]["id"] = bad
    write_copy(data, records, items())
    with pytest.raises(cb.BuildError, match=r"recording 1\.authors\[0\]\.id"):
        build(data)
    records = books()
    with_translator = next(b for b in records if b["translators"])
    with_translator["translators"][0]["id"] = bad
    write_copy(data, records, items())
    with pytest.raises(cb.BuildError, match=r"translators\[0\]\.id"):
        build(data)


@pytest.mark.parametrize("date", ["2026-12-01\n", "2026-12-1", "2026/12/01", "26-12-01", "2026-12-01 ", "",
                                  "２０２６-12-01", "2026-12-01T00:00Z"])
def test_a_catalog_date_that_is_not_yyyy_mm_dd_in_ascii_digits_is_refused(data, date):
    # The phone names its catalog files by the date and refuses such a date too (core's CatalogReader.isDate).
    cat = json.loads(cb.dumps(build(data).catalog))
    cat["catalog_date"] = date
    assert any("catalog_date" in p for p in cb.validate(cat))
    index, details = cb.split(json.loads(cb.dumps(build(data).catalog)))
    details[1]["catalog_date"] = date
    assert any("catalog_date" in p for p in cb.validate(index, details))


def test_the_builder_refuses_a_copy_whose_date_is_not_a_date(data):
    copy = catalog.load(data / "catalog" / DATE)
    copy.date = "2026-11-30\n"
    with pytest.raises(cb.BuildError, match="catalog_date"):
        cb.build(copy, cb.load_packs(data), corrections=NO_CORRECTIONS)


# --- writing, sizes, previous catalogs --------------------------------------------------------------

def test_write_puts_both_shapes_the_prepared_catalog_and_the_report_under_published(data):
    result = build(data)
    folder = cb.write(result, data / "published" / DATE)
    assert (folder / "one-file" / "catalog.json").read_bytes() == cb.dumps(result.catalog)
    assert json.loads((folder / "split" / "index.json").read_bytes())["kind"] == "libretto-catalog-index"
    assert len(list((folder / "split" / "recordings").glob("*.json"))) == 8
    assert json.loads((folder / "prepared" / "catalog.json").read_bytes())["selection"] == "prepared"
    report = json.loads((folder / "report.json").read_text())
    sizes = report["sizes"]
    one = sizes["one_file"]
    assert one["files"] == 1 and one["bytes"] == len(cb.dumps(result.catalog))
    assert one["gzip"] == len(gzip.compress(cb.dumps(result.catalog), 9, mtime=0))
    assert sizes["split"]["files"] == 9
    assert sizes["split"]["index_bytes"] < one["bytes"]
    assert sizes["search_text"]["bytes"] > 0 and "description_bytes" in sizes["search_text"]
    for name in ("groups-sample.txt", "near-misses-sample.txt", "ranking.txt", "rights.txt"):
        assert (folder / name).read_text().strip()
    # written twice, the same bytes
    before = (folder / "one-file" / "catalog.json").read_bytes()
    cb.write(build(data), data / "published" / DATE)
    assert (folder / "one-file" / "catalog.json").read_bytes() == before


def test_a_rebuild_stopped_half_way_leaves_the_published_files_of_one_build(data, monkeypatch):
    folder = cb.write(build(data), data / "published" / DATE)  # recording 1 has read-along
    again = cb.build(catalog.load(data / "catalog" / DATE), cb.Packs(), corrections=NO_CORRECTIONS)  # none has
    real = cb._write

    def stopped_at_the_prepared_catalog(path, body):
        if path.parts[-2:] == ("prepared", "catalog.json"):
            raise KeyboardInterrupt
        real(path, body)

    monkeypatch.setattr(cb, "_write", stopped_at_the_prepared_catalog)
    with pytest.raises(KeyboardInterrupt):
        cb.write(again, folder)
    one = json.loads((folder / "one-file" / "catalog.json").read_bytes())
    assert (folder / "prepared" / "catalog.json").read_bytes() == cb.dumps(cb.prepared(one))
    monkeypatch.setattr(cb, "_write", real)
    cb.write(again, folder)  # the next run finishes, and leaves nothing beside the folder
    one = json.loads((folder / "one-file" / "catalog.json").read_bytes())
    assert not one["recordings"][0]["offers"]["read_along"]
    assert (folder / "prepared" / "catalog.json").read_bytes() == cb.dumps(cb.prepared(one))
    assert sorted(p.name for p in folder.parent.iterdir()) == [DATE]


def test_the_fetcher_and_the_builder_order_sections_by_one_rule():
    from libretto_tools import fetch

    sections = [{"section_number": n, "title": t} for n, t in
                [("10", "a"), ("2", "b"), (None, "c"), ("2", "d"), ("x", "e"), (" 1 ", "f")]]
    # by number; a repeated number keeps LibriVox's order; no readable number goes last, in LibriVox's order
    assert [s["title"] for s in fetch.section_order(sections)] == ["f", "b", "d", "a", "c", "e"]


def test_sections_listed_out_of_order_are_published_in_section_order_and_keep_the_pack(data):
    records = books()
    records[0]["sections"] = list(reversed(records[0]["sections"]))  # recording 1: sections 3, 2, 1
    write_copy(data, records, items())
    one = by_id(build(data).catalog)[1]
    assert [f["name"] for f in one["files"]] == ["file_01_64kb.mp3", "file_02_64kb.mp3", "file_03_64kb.mp3"]
    assert one["offers"]["read_along"] is True


def test_a_rebuild_removes_detail_files_of_recordings_that_went(data):
    folder = cb.write(build(data), data / "published" / DATE)
    write_copy(data, [b for b in books() if int(b["id"]) != 9], items())
    cb.write(build(data), folder)
    assert not (folder / "split" / "recordings" / "9.json").exists()


def test_a_catalog_that_lost_too_many_recordings_is_refused_unless_allowed(data):
    previous = build(data).catalog
    write_copy(data, [b for b in books() if int(b["id"]) not in (2, 3)], items())
    with pytest.raises(cb.BuildError, match="lost 2"):
        build(data, previous=previous)
    result = build(data, previous=previous, allow_loss=True)
    assert result.report["previous"]["removed"] == [2, 3]


def test_the_command_line_builds_from_the_copy_in_the_data_directory(data, capsys):
    assert cb.main(["build", "--catalog", DATE]) == 0
    folder = data / "published" / DATE
    assert cb.main(["validate", str(folder / "one-file" / "catalog.json")]) == 0
    assert cb.main(["validate", str(folder / "split" / "index.json")]) == 0
    (folder / "split" / "recordings" / "1.json").write_text("{}")
    assert cb.main(["validate", str(folder / "split" / "index.json")]) == 1


@pytest.mark.parametrize("given", ["absolute", f"../catalog/{DATE}", f"{DATE}/", "latest"])
def test_a_catalog_given_as_a_path_is_refused_and_the_copy_is_left_as_it_was(data, capsys, given):
    # A maintainer passes the copy's folder instead of its date: catalog_dir() and published_dir()
    # would both become that folder, and write() would replace it with the published set (#129).
    copy = data / "catalog" / DATE
    before = {p.relative_to(copy): p.read_bytes() for p in copy.rglob("*") if p.is_file()}
    assert cb.main(["build", "--catalog", str(copy) if given == "absolute" else given]) == 1
    assert "YYYY-MM-DD" in capsys.readouterr().err
    assert {p.relative_to(copy): p.read_bytes() for p in copy.rglob("*") if p.is_file()} == before
    assert not (data / "published").exists()


def test_the_builder_never_writes_into_or_around_the_copy_it_read(data):
    copy = catalog.load(data / "catalog" / DATE)
    result = cb.build(copy, cb.load_packs(data), corrections=NO_CORRECTIONS)
    for target in (data / "catalog" / DATE, data / "catalog", data / "catalog" / DATE / "inside"):
        with pytest.raises(cb.BuildError, match="catalog copy"):
            cb.write(result, target, source=copy.folder)
    assert catalog.load(data / "catalog" / DATE).records


def test_a_rebuild_stopped_between_its_two_renames_still_leaves_a_published_folder(data, monkeypatch):
    folder = cb.write(build(data), data / "published" / DATE)  # recording 1 has read-along
    before = (folder / "one-file" / "catalog.json").read_bytes()
    again = cb.build(catalog.load(data / "catalog" / DATE), cb.Packs(), corrections=NO_CORRECTIONS)  # none has
    real = os.replace

    def stopped_after_the_first_rename(src, dst):
        if ".building" in Path(src).name:  # the old folder is already aside; the new one is not in place yet
            raise KeyboardInterrupt
        real(src, dst)

    monkeypatch.setattr(cb.os, "replace", stopped_after_the_first_rename)
    with pytest.raises(KeyboardInterrupt):
        cb.write(again, folder)
    # "folder holds either the old build or the new one" (#132): here the old one, put back
    assert (folder / "one-file" / "catalog.json").read_bytes() == before
    assert sorted(p.name for p in folder.parent.iterdir()) == [DATE]


def _dead_pid() -> int:
    import subprocess
    import sys

    child = subprocess.Popen([sys.executable, "-c", "pass"])
    child.wait()
    return child.pid


def test_a_run_killed_between_its_two_renames_is_put_right_by_the_next_one(data):
    folder = cb.write(build(data), data / "published" / DATE)
    before = (folder / "one-file" / "catalog.json").read_bytes()
    pid = _dead_pid()
    os.replace(folder, folder.with_name(f"{DATE}.previous-{pid}"))  # as a run killed outright would leave it
    (folder.parent / f"{DATE}.building-{pid}").mkdir()
    real = cb._write_set

    def failing(result, staging):
        raise cb.BuildError("stopped while writing")

    cb._write_set = failing
    try:
        with pytest.raises(cb.BuildError):
            cb.write(build(data), folder)
    finally:
        cb._write_set = real
    # the old build is back, and the dead run's leftovers are gone
    assert (folder / "one-file" / "catalog.json").read_bytes() == before
    assert sorted(p.name for p in folder.parent.iterdir()) == [DATE]


def test_each_builder_stages_under_its_own_name_and_leaves_a_running_builders_alone(data):
    running = data / "published" / f"{DATE}.building-1"  # process 1 is always running
    running.mkdir(parents=True)
    (running / "half-written").write_text("x")
    cb.write(build(data), data / "published" / DATE)
    assert (running / "half-written").exists()
    assert sorted(p.name for p in (data / "published").iterdir()) == [DATE, f"{DATE}.building-1"]


@pytest.mark.parametrize("text,year", [("1940s–1960s", 1969), ("1940s-1960s", 1969), ("1940s or 1950", 1950),
                                       ("1950 or 1940s", 1950), ("1890s-1910", 1910), ("1930s/1940s", 1949),
                                       ("c. 1920s – 1930s", 1939), ("19th cen - 1905", 1905),
                                       ("1880-1890s", 1899)])
def test_a_range_that_starts_with_a_decade_is_read_as_its_latest_year(text, year):
    assert cb.death_year(text) == year  # #135


def test_a_decade_range_ending_inside_the_term_leaves_the_recording_out_under_the_death_year_rule(data):
    records = books()
    records[0]["authors"][0]["dod"] = "1940s–1960s"  # recording 1, otherwise kept by the rule
    write_copy(data, records, items())
    assert 1 not in by_id(build(data, rights="death-year").catalog)


def test_a_section_number_that_is_a_digit_but_not_a_number_goes_last_without_stopping_the_build(data):
    from libretto_tools import fetch

    # "²".isdigit() is true and int("²") raised ValueError, stopping the whole build (#140). The catalog's
    # rule (docs/formats.md section 15) puts a section without a readable number last.
    sections = [{"section_number": "²", "title": "a"}, {"section_number": "1", "title": "b"},
                {"section_number": "٣", "title": "c"}, {"section_number": 2, "title": "d"}]
    assert [s["title"] for s in fetch.section_order(sections)] == ["b", "d", "a", "c"]
    records = books()
    records[0]["sections"][0]["section_number"] = "²"  # recording 1: sections ², 2, 3
    write_copy(data, records, items())
    one = by_id(build(data).catalog)[1]
    assert [f["name"] for f in one["files"]] == ["file_02_64kb.mp3", "file_03_64kb.mp3", "file_01_64kb.mp3"]


# --- the shared fixtures ----------------------------------------------------------------------------

def test_the_fixtures_in_testdata_are_what_the_builder_makes_of_the_invented_copy(data):
    """Set LIBRETTO_WRITE_FIXTURES=1 to write them again after a deliberate change."""
    result = build(data, corrections=cb.load_corrections(cb.CORRECTIONS))
    index, details = cb.split(result.catalog)
    want = {"one-file/catalog.json": cb.dumps(result.catalog), "split/index.json": cb.dumps(index),
            "prepared/catalog.json": cb.dumps(cb.prepared(result.catalog))}
    for i, d in details.items():
        want[f"split/recordings/{i}.json"] = cb.dumps(d)
    if os.environ.get("LIBRETTO_WRITE_FIXTURES"):
        shutil.rmtree(FIXTURES, ignore_errors=True)
        for name, body in want.items():
            (FIXTURES / name).parent.mkdir(parents=True, exist_ok=True)
            (FIXTURES / name).write_bytes(body)
    have = {str(p.relative_to(FIXTURES)): p.read_bytes() for p in FIXTURES.rglob("*.json")}
    assert have == want
    for name in ("one-file/catalog.json", "prepared/catalog.json", "split/index.json"):
        assert cb.validate_file(FIXTURES / name) == []
