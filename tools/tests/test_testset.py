import json

import pytest

from libretto_tools import catalog, testset
from support_catalog import CatalogHttp, book, section


def rec(id, **kw):
    return catalog.normalise(book(id, **kw))


def ranked(records, counts):
    """Downloads by Archive identifier, from {librivox_id: downloads}."""
    by_id = {r["id"]: r for r in records}
    return {by_id[i]["ia_identifier"]: n for i, n in counts.items()}


# --- the parts of the rule ----------------------------------------------------------------------

@pytest.mark.parametrize("url,number", [
    ("https://www.gutenberg.org/ebooks/40745", 40745),
    ("http://www.gutenberg.org/etext/1184", 1184),
    ("https://gutenberg.org/ebooks/11.txt.utf-8", 11),
    ("http://www.gutenberg.org/files/1342/1342-h/1342-h.htm", 1342),
    ("https://www.gutenberg.org/cache/epub/84/pg84.txt", 84),
    ("http://www.gutenberg.org/dirs/1/6/6/1661/1661.txt", 1661),
    ("http://www.gutenberg.org/catalog/world/readfile?fk_files=1&pageno=1", None),
    ("https://www.gutenberg.org/ebooks/author/68", None),
    ("http://www.gutenberg.net/etext/98", 98),
    ("https://www.gutenberg.org/2/5/6/2/25624", 25624),  # the mirrors' directory form
    ("https://www.gutenberg.org/2/5/6/2/25624/25624-h/25624-h.htm", 25624),
    ("https://www.gutenberg.org/2/5/25624", None),  # directories that do not spell the number
    ("https://www.gutenberg.org/catalog/world/mirror-redirect?file=etext96/wwhit10.txt", None),
    ("http://gutenberg.net.au/ebooks/0100011.txt", None),  # Project Gutenberg Australia, another project
    ("http://www.projekt-gutenberg.org/kafka/verwandl/", None),
    ("https://archive.org/details/x", None),
    ("", None),
])
def test_gutenberg_number(url, number):
    assert testset.gutenberg_number(url) == number


def test_one_reader_means_every_section_read_by_the_same_single_reader():
    assert testset.one_reader(rec(1, readers=("5", "5", "5")))
    assert not testset.one_reader(rec(2, readers=("5", "6")))
    two_on_one = book(3, readers=("5",))
    two_on_one["sections"][0]["readers"].append({"reader_id": "6", "display_name": "B"})
    assert not testset.one_reader(catalog.normalise(two_on_one))
    nobody = book(4, readers=("5",))
    nobody["sections"].append({**section(2, "5"), "readers": []})
    assert not testset.one_reader(catalog.normalise(nobody))
    assert not testset.one_reader(rec(5, sections=[]))


@pytest.mark.parametrize("genres,kind", [
    (("General Fiction",), "prose"),
    (("*Non-fiction", "History"), "prose"),
    (("Poetry",), "poetry"),
    (("Children's Fiction", "Poetry"), "poetry"),  # Children's Fiction > Poetry, id 43 in the catalog
    (("Plays", "Tragedy"), "drama"),
    (("Dramatic Readings",), "drama"),
    ((), "no genre"),
])
def test_prose_by_genre_ids(genres, kind):
    raw = book(1, genres=genres)
    ids = {"General Fiction": 15, "*Non-fiction": 36, "History": 87, "Poetry": 25, "Children's Fiction": 1,
           "Plays": 24, "Tragedy": 61, "Dramatic Readings": 7}
    raw["genres"] = [{"id": str(ids[g]), "name": g} for g in genres]
    if genres == ("Children's Fiction", "Poetry"):
        raw["genres"][1]["id"] = "43"
    assert testset.form(catalog.normalise(raw)) == kind


def test_a_genre_name_is_not_enough_the_id_decides():
    raw = book(1)
    raw["genres"] = [{"id": "27", "name": "Romance"}]  # the fiction genre, not Plays > Romance (59)
    assert testset.form(catalog.normalise(raw)) == "prose"
    raw["genres"] = [{"id": "59", "name": "Romance"}]
    assert testset.form(catalog.normalise(raw)) == "drama"


def test_opened_works_by_number_and_by_author_and_title():
    assert testset.opened(rec(1, text="https://www.gutenberg.org/ebooks/1342"))
    assert testset.opened(rec(2, title="Pride and Prejudice (version 4)", author=("Jane", "Austen", "1775", "1817"),
                              text="https://www.gutenberg.org/ebooks/42671"))
    assert testset.opened(rec(3, title="The Crocodile", author=("Fyodor", "Dostoyevsky", "1821", "1881"), text=""))
    assert testset.opened(rec(4, title="Notes from Underground", author=("Fyodor", "Dostoevsky", "1821", "1881")))
    assert testset.opened(rec(5, title="The Adventure of the Speckled Band", author=("Arthur Conan", "Doyle", "1859", "1930")))
    assert testset.opened(rec(6, title="Alice's Adventures in Wonderland and Through the Looking-Glass",
                              author=("Lewis", "Carroll", "1832", "1898")))
    assert not testset.opened(rec(7, title="Through the Looking-Glass", author=("Lewis", "Carroll", "1832", "1898")))
    assert not testset.opened(rec(8, title="A Christmas Carol", author=("Charles", "Dickens", "1812", "1870")))
    assert not testset.opened(rec(9, title="Pride and Prejudice", author=("Someone", "Else", "", "")))


# --- the selection ------------------------------------------------------------------------------

def catalog_of(n=30):
    """n eligible recordings by n authors, with downloads falling with the id."""
    records = [rec(i, author=(f"First{i}", f"Last{i}", "1800", "1870")) for i in range(1, n + 1)]
    return records, ranked(records, {i: 10_000 - i for i in range(1, n + 1)})


def test_selection_takes_ten_in_order_of_downloads_and_the_next_ten():
    records, downloads = catalog_of()
    result = testset.select(records, downloads)
    assert [w["librivox_id"] for w in result["works"]] == list(range(1, 11))
    assert [w["rank"] for w in result["works"]] == list(range(1, 11))
    assert [w["role"] for w in result["works"]] == ["test"] * 6 + ["reserve"] * 4
    assert [w["librivox_id"] for w in result["next"]] == list(range(11, 21))
    w = result["works"][0]
    for key in ("title", "authors", "reader", "seconds", "downloads", "gutenberg_id", "ia_identifier", "url_librivox"):
        assert key in w, key


def test_selection_passes_over_with_the_first_reason_that_applies():
    records, downloads = catalog_of()
    by = {r["id"]: r for r in records}
    by[1]["language"] = "German"
    by[2] = rec(2, author=("First2", "Last2", "", ""), text=None)
    by[3] = rec(3, author=("First3", "Last3", "", ""), readers=("1", "2"))
    by[4] = rec(4, author=("First4", "Last4", "", ""), secs=8 * 3600 + 1)
    by[5] = rec(5, author=("First1", "Last1", "1800", "1870"), title="Second by author 1")  # author 1 is German-only above
    by[6] = rec(6, author=("First1", "Last1", "1800", "1870"))  # the same author as 5
    by[7] = rec(7, author=("", "Various", "", ""))
    by[8] = rec(8, author=("Jane", "Austen", "1775", "1817"), title="Pride and Prejudice")
    by[9] = rec(9, author=("First9", "Last9", "", ""), secs=8 * 3600)  # exactly 8 hours is allowed
    records = [by[i] for i in sorted(by)]
    downloads = ranked(records, {i: 10_000 - i for i in by})
    result = testset.select(records, downloads)
    chosen = [w["librivox_id"] for w in result["works"]]
    assert chosen[:2] == [5, 9]
    reasons = {p["librivox_id"]: p["reason"] for p in result["passed_over"]}
    assert reasons[1] == "not English"
    assert reasons[2] == "no Project Gutenberg book link"
    assert reasons[3] == "more than one reader"
    assert reasons[4] == "longer than 8 hours"
    assert reasons[6].startswith("author already taken") and "5" in reasons[6]
    assert reasons[7] == "credited to Various"
    assert reasons[8] == "an opened work"
    assert 5 not in reasons and 9 not in reasons


def test_recordings_without_a_download_count_cannot_be_ranked():
    records, downloads = catalog_of(25)
    del downloads[records[0]["ia_identifier"]]
    result = testset.select(records, downloads)
    assert 1 not in [w["librivox_id"] for w in result["works"]]
    assert result["steps"][-1]["name"] == "has an Archive download count"


def test_ties_are_broken_by_the_lower_librivox_id():
    records, _ = catalog_of(25)
    downloads = ranked(records, {i: 500 for i in range(1, 26)})
    assert [w["librivox_id"] for w in testset.select(records, downloads)["works"]] == list(range(1, 11))


def test_a_multi_author_recording_blocks_each_of_its_authors():
    records, downloads = catalog_of(25)
    joint = rec(26, authors=[("First3", "Last3", "1800", "1870"), ("First4", "Last4", "1800", "1870")])
    records.append(joint)
    downloads[joint["ia_identifier"]] = 99_999
    result = testset.select(records, downloads)
    chosen = [w["librivox_id"] for w in result["works"]]
    assert chosen[0] == 26 and 3 not in chosen and 4 not in chosen


def test_same_author_by_id_or_by_name():
    a = rec(1, author=("Mark", "Twain", "1835", "1910"))
    b = rec(2, author=("Mark", "Twain", "1835", "1910"))
    b["authors"][0]["id"] = 12345  # a second entry for the same person
    assert testset.author_keys(a) & testset.author_keys(b)
    # two people of the same name: the catalog has two James Thomsons, poets born in 1700 and 1834
    c = rec(3, author=("James", "Thomson", "1700", "1748"))
    d = rec(4, author=("James", "Thomson", "1834", "1882"))
    d["authors"][0]["id"] = 54321
    assert not testset.author_keys(c) & testset.author_keys(d)


def test_steps_count_what_each_condition_leaves():
    records, downloads = catalog_of(25)
    records[0]["language"] = "French"
    steps = testset.select(records, downloads)["steps"]
    assert steps[0] == {"name": "in the catalog copy", "left": 25}
    assert steps[1] == {"name": "English", "left": 24}


def test_the_same_copy_always_gives_the_same_list():
    records, downloads = catalog_of()
    a = testset.select(records, downloads)
    b = testset.select(list(reversed(records)), dict(reversed(list(downloads.items()))))
    assert json.dumps(a, sort_keys=True) == json.dumps(b, sort_keys=True)


def test_alternatives_show_what_each_choice_lets_in_or_keeps_out():
    records, downloads = catalog_of()
    by = {r["id"]: r for r in records}
    by[2] = rec(2, author=("First2", "Last2", "", ""), translators=[("T", "Translator", "", "")])
    records = [by[i] for i in sorted(by)]
    choices = testset.choices(records, downloads)
    tr = next(c for c in choices if c["name"] == "translations")
    assert tr["default"] == "included"
    assert 2 in tr["keeps_out"] and 11 in tr["lets_in"]


def test_a_second_version_is_taken_unless_only_the_top_recording_of_a_work_counts():
    records, downloads = catalog_of()
    group = rec(100, title="Treasure Island", author=("Robert Louis", "Stevenson", "1850", "1894"), readers=("1", "2"))
    solo = rec(101, title="Treasure Island (version 2)", author=("Robert Louis", "Stevenson", "1850", "1894"))
    solo["url_text_source"] = group["url_text_source"] = "https://www.gutenberg.org/ebooks/120"
    records += [group, solo]
    downloads[group["ia_identifier"]], downloads[solo["ia_identifier"]] = 50_000, 40_000
    assert testset.select(records, downloads)["works"][0]["librivox_id"] == 101
    alt = testset.select(records, downloads, {"versions": "top recording of its work only"})
    assert 101 not in [w["librivox_id"] for w in alt["works"]]
    reasons = {p["librivox_id"]: p["reason"] for p in alt["passed_over"]}
    assert reasons[101] == "not the top recording of its work"


def test_works_are_grouped_by_gutenberg_number_or_by_author_and_title():
    a = rec(1, title="Treasure Island", author=("R", "S", "1850", "1894"))
    b = rec(2, title="Treasure Island (Version 3)", author=("R", "S", "1850", "1894"), text=None)
    c = rec(3, title="Kidnapped", author=("R", "S", "1850", "1894"))
    d = rec(4, title="Something else", author=("Q", "T", "", ""))
    d["url_text_source"] = a["url_text_source"]
    w = testset.works_of([a, b, c, d])
    assert w[1] == w[2] == w[4] == 1 and w[3] == 3


# --- the survey ---------------------------------------------------------------------------------

def test_survey_population_and_seeded_draw():
    records = [rec(i, author=(f"F{i}", f"L{i}", "", "")) for i in range(1, 201)]
    records.append(rec(201, language="German"))
    records.append(rec(202, readers=("1", "2")))
    records.append(rec(203, text="https://www.gutenberg.org/ebooks/1342"))  # opened by number
    records.append(rec(204, author=("x", "y", "", ""), genres=("Poetry",), secs=20 * 3600))  # still in the group
    downloads = ranked(records, {r["id"]: 1000 - r["id"] for r in records})
    selection = testset.select(records, downloads)
    s = testset.survey(records, downloads, selection, size=60, seed="s", top=50)
    population = set(s["population"])
    assert 201 not in population and 202 not in population
    assert 203 in population and 204 in population
    excluded = s["excluded"]
    assert set(range(1, 51)) <= set(excluded)  # the 50 most downloaded of the group
    assert 203 in excluded
    draw = s["draw"]
    assert len(draw) == 60 and not set(draw) & set(excluded) and set(draw) <= population
    assert draw == testset.survey(records, downloads, selection, size=60, seed="s", top=50)["draw"]
    assert draw != testset.survey(records, downloads, selection, size=60, seed="t", top=50)["draw"]


def test_survey_leaves_out_every_recording_that_shares_a_text_with_a_listed_or_top_recording():
    records = [rec(i, author=(f"F{i}", f"L{i}", "", "")) for i in range(1, 120)]
    twin = rec(500, author=("F1", "L1", "", ""), text="https://www.gutenberg.org/ebooks/{n}")
    twin["url_text_source"] = records[0]["url_text_source"]  # the same Gutenberg book as recording 1
    records.append(twin)
    downloads = ranked(records, {r["id"]: 1000 - r["id"] for r in records if r["id"] != 500})
    selection = testset.select(records, downloads)
    s = testset.survey(records, downloads, selection, size=60, seed="s", top=50)
    assert 500 in s["excluded"]


# --- the command, on a copy on disk -------------------------------------------------------------

def test_command_reads_only_the_copy_and_writes_the_list(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    monkeypatch.setattr(catalog.time, "sleep", lambda s: None)
    records = [book(i, author=(f"F{i}", f"L{i}", "", "")) for i in range(1, 26)]
    items = [{"identifier": f"item{i}_librivox", "downloads": 1000 - i} for i in range(1, 26)]
    http = CatalogHttp(records, items=items, scrape_count=100)
    catalog.copy_librivox("2026-11-30", http=http, page_size=100)
    catalog.copy_downloads("2026-11-30", http=http)
    out = testset.write_selection("2026-11-30")
    result = json.loads(out.read_text())
    assert out == tmp_path / "testset" / "2026-11-30" / "testset.json"
    assert result["catalog"]["date"] == "2026-11-30"
    assert len(result["catalog"]["manifest_sha256"]) == 64
    assert result["rule"]["version"] == testset.RULE_VERSION
    assert [w["librivox_id"] for w in result["works"]] == list(range(1, 11))
    md = testset.markdown(result)
    assert "| 1 |" in md and "Book 1" in md
    # a choice changed on the command line
    assert testset.main(["select", "--catalog", "2026-11-30", "--set", "translations=excluded"]) == 0
    assert json.loads(out.read_text())["options"]["translations"] == "excluded"
    assert testset.main(["select", "--catalog", "2026-11-30", "--set", "translations=maybe"]) == 2
