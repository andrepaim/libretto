"""Method C with the pinned acoustic model, on the opening of a real LibriVox file. Skipped
unless the ``align`` dependencies, the model (python -m libretto_tools.forced fetch) and the
audio of recording 11117 are in the data directory."""
from __future__ import annotations

import json

import pytest

from libretto_tools import audio, forced, paths

AUDIO = "crocodile_01_dostoyevsky_64kb.mp3"


def _audio_path():
    return paths.recording_dir(11117) / "audio" / AUDIO


pytestmark = pytest.mark.skipif(not (forced.model_available() and _audio_path().exists()),
                                reason="needs the align dependencies, the pinned model and recording 11117")

NOTICE = "this is a librivox recording all librivox recordings are in the public domain"
WRONG = "the old clerk sat down by the window and wept for his lost umbrella in silence"


def edition_of(text):
    words, spans, at = text.split(), [], 0
    for w in words:
        spans.append((at, at + len(w)))
        at += len(w) + 1
    return {"text": text, "blocks": [{"kind": "paragraph", "start": 0, "end": len(text), "chapter": None}],
            "sentences": [{"start": 0, "end": len(text), "block": 0, "first_word": 0, "last_word": len(words) - 1}],
            "words": [{"start": a, "end": b, "norm": w, "sentence": 0} for w, (a, b) in zip(words, spans)]}


@pytest.fixture(scope="module")
def emitted():
    emitter = forced.Emitter()
    pcm = audio.slice_ms(audio.decode(_audio_path()).pcm, 0, 30_000)
    return emitter, emitter.emissions(pcm)


def test_the_model_gives_one_row_per_20_ms(emitted):
    emitter, rows = emitted
    assert rows.shape == (30_000 // emitter.frame_ms, len(emitter.vocab))
    identity = emitter.identity()
    assert identity["revision"] == forced.MODEL["revision"]
    assert identity["model_sha256"] == forced.MODEL["files"]["model.safetensors"]["sha256"]


def test_the_notice_aligns_and_wrong_text_does_not(emitted):
    emitter, rows = emitted
    p = forced.ForcedParams()
    confs = {}
    for label, text in (("right", NOTICE), ("wrong", WRONG)):
        edition = edition_of(text)
        n = len(edition["words"])
        stretch = forced.Stretch(0, n - 1, 0, n - 1, 0, 30_000)
        result = forced.align_stretch(stretch, list(range(n)), rows, forced.SpokenText(edition), emitter.vocab,
                                      emitter.blank, emitter.delimiter, emitter.frame_ms, p)
        words = [result.words[t] for t in range(n)]
        confs[label] = forced.sentence_conf(forced.sentence_score(words, p), p)
        if label == "right":
            starts = [w.start_ms for w in words]
            assert starts == sorted(starts)
            assert 2_000 < starts[0] < 12_000  # after the announcement of the chapter
    assert confs["right"] > 0.8
    assert confs["wrong"] < 0.1
