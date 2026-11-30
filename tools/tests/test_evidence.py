"""Evidence without labels: speech onsets, stretches of reading with nothing placed, agreement
between timings, and the report on what method C took out. Small invented inputs, no audio."""
from __future__ import annotations

import json
import math
import struct

from libretto_tools import evidence
from libretto_tools.heard import HeardWord


def pcm(levels: list[tuple[int, int]]) -> bytes:
    """16 kHz PCM: for each (ms, amplitude) a square wave of that amplitude (0: silence)."""
    out = bytearray()
    for ms, amp in levels:
        for i in range(16 * ms):
            out += struct.pack("<h", amp if (i // 8) % 2 else -amp)
    return bytes(out)


def test_frames_are_voiced_well_above_the_quiet_level_and_onsets_follow_pauses():
    audio = pcm([(500, 0), (300, 3000), (100, 0), (300, 3000), (400, 0), (200, 3000)])
    db = evidence.frame_db(audio)
    assert len(db) == 180
    voiced = evidence.voiced_frames(db)
    assert voiced[50] and not voiced[10]
    # a 100 ms pause is too short to start anything; 400 ms is not
    assert evidence.onsets(voiced) == [500, 1600]


def test_near_share_counts_times_within_the_tolerance():
    assert evidence.near_share([0, 450, 1000, 2000], [400, 1150], 200) == 0.5
    assert evidence.near_share([], [1]) is None


def test_the_longest_unplaced_reading_is_the_widest_stretch_heard_between_placed_sentences():
    placed = [(0, 1000), (3000, 4000)]
    reading = [(500, 800), (1200, 1500), (2500, 2800), (4200, 4300)]
    assert evidence.longest_unplaced(reading, placed, None, 5000) == (1200, 2800)
    # reading heard where the audio is silent does not count
    voiced = [f < 150 for f in range(500)]
    assert evidence.longest_unplaced(reading, placed, voiced, 5000) == (1200, 1500)
    assert evidence.longest_unplaced([(500, 800)], placed, None, 5000) is None


def test_agreement_compares_the_starts_both_timings_place_in_the_same_file():
    a = {"files": [{"name": "1", "sentences": [{"id": 1, "start_ms": 1000}, {"id": 2, "start_ms": 5000},
                                                {"id": 3, "start_ms": 9000}]}]}
    b = {"files": [{"name": "1", "sentences": [{"id": 1, "start_ms": 1010}, {"id": 2, "start_ms": 6500},
                                                {"id": 4, "start_ms": 12000}]}]}
    got = evidence.start_agreement(a, b)
    assert got["common"] == 2 and got["median_ms"] == 755
    assert got["within_1s"] == 0.5 and got["same"] == 0.5
    assert (got["only_first"], got["only_second"]) == (1, 1)


class FakeRecording:
    def __init__(self, words, db=None):
        self._words, self._db = words, db

    def words(self, name, config):
        return self._words.get(config)

    def db(self, name):
        return self._db

    def duration(self, name):
        return 20_000


def edition():
    text = "One two three. Is poison is ruin. Four five six."
    words, sentences = [], []
    pos = 0
    for sid, sentence in enumerate(["One two three.", "Is poison is ruin.", "Four five six."]):
        start = text.index(sentence, pos)
        first = len(words)
        for w in sentence.rstrip(".").split():
            ws = text.index(w, pos)
            words.append({"start": ws, "end": ws + len(w), "norm": w.lower(), "sentence": sid})
            pos = ws + len(w)
        sentences.append({"start": start, "end": start + len(sentence), "block": 0, "first_word": first,
                          "last_word": len(words) - 1})
    return {"text": text, "words": words, "sentences": sentences}


def test_a_dropped_sentence_is_shown_with_what_the_witnesses_heard_and_the_voiced_audio_left():
    timing = evidence.Timing("x-C", None, {"config": {"recognition": "base"}, "method": "C", "files": [{
        "name": "1", "sentences": [{"id": 0, "start_ms": 1000, "end_ms": 3000},
                                   {"id": 2, "start_ms": 6000, "end_ms": 8000}],
        "forced": {"checked": [{"kind": "dropped", "sentence": 1, "conf": 0.0, "gain": 200.0, "needed": 90.0,
                                "tokens": 18, "gap_ms": [3000, 6000], "heard": "IS POISON"}]}}]})
    witness = evidence.Timing("y-A", None, {"config": {"recognition": "large"}, "method": "A", "files": []})
    words = {"base": [HeardWord("his", 3500, 3800, 0, True), HeardWord("point", 3800, 4200, 0, True)],
             "large": [HeardWord("his", 3500, 3800, 0, False), HeardWord("poison", 3800, 4200, 0, False),
                       HeardWord("is", 4200, 4400, 0, False), HeardWord("ruin", 4400, 5000, 0, False)]}
    db = [0.0] * 2000
    for f in range(350, 500):
        db[f] = 60.0
    [row] = evidence.checked(FakeRecording(words, db), timing, [timing, witness], edition())
    assert row["text"] == "Is poison is ruin."
    assert row["between_ms"] == [3000, 6000]
    assert row["witnesses"] == {"base": "his point", "large": "his poison is ruin"}
    assert row["witness_heard_its_words"] is True
    assert row["voiced_ms"] == 1500
    assert row["read_unhighlighted_ms"] == 1200  # "poison is ruin", as the witnesses heard it


def test_a_skipped_sentence_with_nothing_heard_costs_no_highlight():
    timing = evidence.Timing("x-C", None, {"config": {"recognition": "base"}, "method": "C", "files": [{
        "name": "1", "sentences": [{"id": 0, "start_ms": 1000, "end_ms": 3000},
                                   {"id": 2, "start_ms": 4000, "end_ms": 8000}],
        "forced": {"checked": [{"kind": "dropped", "sentence": 1, "conf": 0.0, "gain": 200.0, "needed": 90.0,
                                "tokens": 18, "gap_ms": [3200, 3900], "heard": ""}]}}]})
    [row] = evidence.checked(FakeRecording({"base": []}, [0.0] * 2000), timing, [timing], edition())
    assert row["between_ms"] == [3200, 3900]  # the aligner's gap between words, not between sentences
    assert row["witness_heard_its_words"] is False and row["read_unhighlighted_ms"] == 0


def test_a_notice_inside_a_witness_sentence_is_not_book_reading():
    # B stretches "Chapter 20" over the announcement and notice that follow it
    said = ("chapter twenty of frankenstein this is a librivox recording all librivox recordings are in the "
            "public domain for more information or to volunteer please visit librivox org").split()
    words = [HeardWord(w, 500 + 600 * i, 900 + 600 * i, 0, True) for i, w in enumerate(said)]
    words += [HeardWord(w, 24_000 + 400 * i, 24_300 + 400 * i, 1, True) for i, w in enumerate("i sat one evening".split())]

    class Rec:
        def precise(self, name, config):
            return words

        def words(self, name, config):
            return words

    witness = evidence.Timing("w-B", None, {"config": {"recognition": "base"}, "method": "B", "files": [
        {"name": "1", "sentences": [{"id": 0, "start_ms": 500, "end_ms": 24_000}, {"id": 1, "start_ms": 24_000,
                                                                                  "end_ms": 26_000}]}]})
    reading = evidence.book_reading(Rec(), witness, "1")
    assert reading[0] == (500, 900) and reading[1] == (1100, 1500)  # "chapter twenty": read
    notice = (words[4].start_ms, words[len(said) - 1].end_ms)  # "this is a librivox recording ... org"
    assert not [iv for iv in reading if notice[0] <= iv[0] < notice[1]]
    assert reading[-4:] == [(w.start_ms, w.end_ms) for w in words[-4:]]


def test_words_spread_over_a_long_phrase_are_not_evidence_of_where_reading_was():
    segments = [{"start_ms": 0, "end_ms": 30_000, "text": " the notice and then the book"},
                {"start_ms": 30_000, "end_ms": 33_000, "text": " three more words"},
                {"start_ms": 33_000, "end_ms": 60_000, "text": " long",
                 "tokens": [{"text": " long", "start_ms": 33_100, "end_ms": 33_400}]},
                {"start_ms": 60_000, "end_ms": 85_000, "text": " CHAPTER VI.",  # the notice swallowed
                 "tokens": [{"text": " CH", "start_ms": 60_600, "end_ms": 63_700},
                            {"text": "APTER", "start_ms": 63_700, "end_ms": 73_000},
                            {"text": " VI", "start_ms": 73_000, "end_ms": 84_800}]}]
    words = evidence.precise_words(segments)
    assert [w.norm for w in words] == ["three", "more", "words", "long"]
