import hashlib
import json

import pytest

from libretto_tools import recognise
from libretto_tools.recognise import Window, plan_windows, trim_repeated_overlap


# --- window plan (DistillPod TranscriptionRepository: CHUNK_MS = 120 s, decode from start - 2 s) ---

def test_window_plan_with_lead_in_and_short_last_window():
    assert plan_windows(250_000) == [
        Window(start=0, end=120_000, decode_start=0, decode_end=120_000),
        Window(start=120_000, end=240_000, decode_start=118_000, decode_end=240_000),
        Window(start=240_000, end=250_000, decode_start=238_000, decode_end=250_000),
    ]


def test_window_plan_exact_multiple_and_tiny_files():
    assert [w.start for w in plan_windows(240_000)] == [0, 120_000]
    assert plan_windows(500) == [Window(0, 500, 0, 500)]
    assert plan_windows(0) == []


# --- trimRepeatedOverlap, the cases of DistillPod's ChunkJoinTest ---

def test_repeated_overlap_is_removed_including_portuguese():
    assert trim_repeated_overlap("Praticar todos os dias desenvolve", "DIAS desenvolve novas habilidades.") == "novas habilidades."
    assert trim_repeated_overlap("small daily routines help", "routines help build lasting skills.") == "build lasting skills."


def test_single_repeated_words_are_retained():
    assert trim_repeated_overlap("that is very", "very useful") == "very useful"
    assert trim_repeated_overlap("some prior content", "different content") == "different content"


def test_overlap_trim_edge_cases():
    assert trim_repeated_overlap("", "a b c") == "a b c"
    assert trim_repeated_overlap("x y", "  x   y  ") == ""
    # punctuation-only words normalise to empty and never count as agreement on their own
    assert trim_repeated_overlap("well - -", "- - then") == "- - then"
    # the longest agreeing run wins; the rest of the text is re-joined with single spaces
    assert trim_repeated_overlap("a b a b", "a b a b  c\td") == "c d"
    assert recognise.overlap_word_count("one two three", "two three four") == 2


# --- joining one window's raw segments, as TranscriptionRepository does ---

def seg(a, b, text, tokens=None):
    s = {"start_ms": a, "end_ms": b, "text": text}
    if tokens is not None:
        s["tokens"] = tokens
    return s


def test_join_offsets_clips_and_drops_segments():
    w = Window(start=120_000, end=240_000, decode_start=118_000, decode_end=240_000)
    raw = [
        seg(0, 1_500, " entirely in the lead-in."),      # 118.0-119.5 s: before start, dropped
        seg(1_500, 4_000, " crosses the start"),           # 119.5-122.0 s: kept, clipped to 120.0
        seg(4_000, 9_000, "  middle  "),                   # text trimmed
        seg(9_000, 9_500, "   "),                          # blank, dropped
        seg(119_000, 125_000, " runs past the end"),       # 237-243 s: clipped to 240
        seg(122_000, 123_000, " after the end"),           # starts at 240 s = end: dropped
    ]
    out = recognise.join_window(raw, w, previous=[])
    assert [(s["start_ms"], s["end_ms"], s["text"]) for s in out] == [
        (120_000, 122_000, "crosses the start"),
        (122_000, 127_000, "middle"),
        (237_000, 240_000, "runs past the end"),
    ]


def test_join_trims_overlap_against_the_previous_six_seconds():
    w = Window(start=120_000, end=240_000, decode_start=118_000, decode_end=240_000)
    previous = [
        seg(100_000, 113_000, "far too early to count."),   # ends before start - 6 s: not used
        seg(113_000, 118_500, "and the crocodile"),
        seg(118_500, 120_000, "swallowed him whole"),
    ]
    raw = [seg(800, 3_000, " swallowed him whole, and then"), seg(3_000, 5_000, " swallowed him whole")]
    out = recognise.join_window(raw, w, previous)
    assert [s["text"] for s in out] == ["and then", "swallowed him whole"]
    assert out[0]["start_ms"] == 120_000


def test_join_trims_only_the_first_kept_segment_and_only_when_it_starts_early():
    w = Window(start=120_000, end=240_000, decode_start=118_000, decode_end=240_000)
    previous = [seg(115_000, 120_000, "swallowed him whole")]
    # first kept segment starts at the window start: no trimming
    out = recognise.join_window([seg(2_000, 3_000, " swallowed him whole")], w, previous)
    assert out[0]["text"] == "swallowed him whole"
    # a dropped first segment does not consume the "first" flag...
    out = recognise.join_window([seg(0, 1_000, " x"), seg(1_000, 3_000, " swallowed him whole again")], w, previous)
    assert out[0]["text"] == "again"
    # ...but a kept one that becomes blank does
    out = recognise.join_window(
        [seg(1_000, 2_500, " swallowed him whole"), seg(1_500, 3_000, " swallowed him whole")], w, previous)
    assert [s["text"] for s in out] == ["swallowed him whole"]


def test_join_first_window_has_no_lead_in():
    w = plan_windows(250_000)[0]
    out = recognise.join_window([seg(0, 2_000, " It was"), seg(2_000, 4_000, " a crocodile.")], w, [])
    assert [(s["start_ms"], s["text"]) for s in out] == [(0, "It was"), (2_000, "a crocodile.")]


def tok(text, a, b, p=0.9, dtw=None):
    t = {"text": text, "start_ms": a, "end_ms": b, "p": p}
    if dtw is not None:
        t["dtw_ms"] = dtw
    return t


def test_join_moves_token_times_and_drops_the_tokens_of_trimmed_words():
    w = Window(start=120_000, end=240_000, decode_start=118_000, decode_end=240_000)
    previous = [seg(115_000, 120_000, "the crocodile swallowed")]
    raw = [seg(1_000, 4_000, " crocodile swallowed, him", tokens=[
        tok(" crocodile", 1_000, 1_600, dtw=1_100),
        tok(" swallowed", 1_600, 2_200, dtw=1_700),
        tok(",", 2_200, 2_300, dtw=2_200),
        tok(" him", 2_300, 4_000, dtw=2_400),
    ])]
    out = recognise.join_window(raw, w, previous)
    assert out[0]["text"] == "him"
    assert out[0]["tokens"] == [tok(" him", 120_300, 122_000, dtw=120_400)]


def test_join_clamps_token_times_into_the_kept_segment():
    w = Window(start=120_000, end=240_000, decode_start=118_000, decode_end=240_000)
    raw = [seg(1_000, 3_000, " new words", tokens=[tok(" new", 1_000, 2_500, dtw=1_200), tok(" words", 2_500, 3_000, dtw=2_600)])]
    out = recognise.join_window(raw, w, [])
    assert out[0]["start_ms"] == 120_000
    assert out[0]["tokens"][0] == tok(" new", 120_000, 120_500, dtw=120_000)
    assert out[0]["tokens"][1] == tok(" words", 120_500, 121_000, dtw=120_600)


# --- a fake engine through the whole phone path ---

class FakeEngine:
    """Returns scripted segments for each clip, keyed by the clip's length; records the clips it saw."""

    name = "fake"

    def __init__(self, script):
        self.script = script
        self.clips = []

    def transcribe(self, pcm, language, tokens):
        self.clips.append((len(pcm) // 32, language, tokens))
        return self.script[len(self.clips) - 1]


def test_phone_mode_cuts_windows_and_reports_file_times():
    pcm = b"\0\0" * 16 * 250_000  # 250 s of silence
    engine = FakeEngine([
        [seg(0, 60_000, " One."), seg(60_000, 119_000, " Two, three four")],
        [seg(500, 3_000, " three four five"), seg(3_000, 100_000, " Six.")],
        [seg(1_000, 12_000, " Seven.")],
    ])
    out = recognise.run_phone(engine, pcm, 250_000, "en", tokens=False)
    assert engine.clips == [(120_000, "en", False), (122_000, "en", False), (12_000, "en", False)]
    assert [(s["start_ms"], s["end_ms"], s["text"]) for s in out] == [
        (0, 60_000, "One."),
        (60_000, 119_000, "Two, three four"),
        (120_000, 121_000, "five"),
        (121_000, 218_000, "Six."),
        (240_000, 250_000, "Seven."),  # nothing to trim against, but still clipped to the window start
    ]


def test_whole_mode_runs_once_and_clips_to_the_file():
    pcm = b"\0\0" * 16 * 10_000
    engine = FakeEngine([[seg(0, 4_000, " Hello."), seg(4_000, 10_500, " World."), seg(10_000, 11_000, " ")]])
    out = recognise.run_whole(engine, pcm, 10_000, "en", tokens=False)
    assert engine.clips == [(10_000, "en", False)]
    assert out == [seg(0, 4_000, "Hello."), seg(4_000, 10_000, "World.")]


# --- reading whisper-cli's JSON ---

CLI_JSON = {
    "model": {"multilingual": True, "vocab": 51865},
    "transcription": [
        {
            "offsets": {"from": 0, "to": 2500},
            "text": " It was a crocodile.",
            "tokens": [
                {"text": "[_BEG_]", "offsets": {"from": 0, "to": 0}, "id": 50364, "p": 0.98, "t_dtw": -1},
                {"text": " It", "offsets": {"from": 0, "to": 300}, "id": 467, "p": 0.91, "t_dtw": 12},
                {"text": " was", "offsets": {"from": 300, "to": 600}, "id": 390, "p": 0.95, "t_dtw": 40},
                {"text": " a", "offsets": {"from": 600, "to": 700}, "id": 257, "p": 0.97, "t_dtw": 62},
                {"text": " crocodile", "offsets": {"from": 700, "to": 1900}, "id": 41544, "p": 0.6, "t_dtw": 80},
                {"text": ".", "offsets": {"from": 1900, "to": 2000}, "id": 13, "p": 0.99, "t_dtw": 190},
                {"text": "[_TT_125]", "offsets": {"from": 2500, "to": 2500}, "id": 50489, "p": 0.3, "t_dtw": -1},
            ],
        }
    ],
}


def test_parse_cli_json_drops_special_tokens_and_converts_dtw_to_ms():
    segments = recognise.parse_cli_json(CLI_JSON, tokens=True, dtw=True)
    assert segments[0]["start_ms"] == 0 and segments[0]["end_ms"] == 2500
    assert segments[0]["text"] == " It was a crocodile."
    toks = segments[0]["tokens"]
    assert [t["text"] for t in toks] == [" It", " was", " a", " crocodile", "."]
    assert toks[3] == {"text": " crocodile", "start_ms": 700, "end_ms": 1900, "p": 0.6, "dtw_ms": 800}


def test_parse_cli_json_without_tokens():
    segments = recognise.parse_cli_json(CLI_JSON, tokens=False, dtw=False)
    assert segments == [{"start_ms": 0, "end_ms": 2500, "text": " It was a crocodile."}]


def test_configs_are_the_named_ones():
    assert set(recognise.CONFIGS) == {"tiny-phone", "base-phone", "base-phone-tokens", "base-whole", "base-whole-tokens",
                                      "small-gpu", "medium-gpu", "large-v3-turbo-gpu", "large-v3-gpu",
                                      "large-v3-turbo-gpu-noprev", "large-v3-gpu-noprev",
                                      "tiny-phone-noprev", "base-phone-tokens-noprev", "base-whole-tokens-noprev",
                                      "medium-gpu-noprev"}
    c = recognise.CONFIGS["base-whole-tokens"]
    assert (c.model, c.mode, c.tokens) == ("base", "whole", True)
    assert recognise.CONFIGS["tiny-phone"].model == "tiny"


def test_noprev_configs_are_their_parents_without_the_previous_text():
    for name in ["tiny-phone", "base-phone-tokens", "base-whole-tokens", "medium-gpu", "large-v3-turbo-gpu", "large-v3-gpu"]:
        parent, child = recognise.CONFIGS[name], recognise.CONFIGS[name + "-noprev"]
        assert parent.previous_text is True and child.previous_text is False
        assert (child.model, child.mode, child.tokens, child.engine) == (parent.model, parent.mode, parent.tokens, parent.engine)


def test_cli_arguments_of_the_existing_configs_are_unchanged(tmp_path):
    cli = recognise.WhisperCli(binary=tmp_path / "whisper-cli", model=tmp_path / "ggml-base.bin", model_id="base", threads=4)
    common = [str(tmp_path / "whisper-cli"), "-m", str(tmp_path / "ggml-base.bin"), "-f", str(tmp_path / "clip.wav"),
              "-of", str(tmp_path / "out"), "-l", "en", "-t", "4", "-bs", "1", "-bo", "5", "-ng", "-np", "-oj"]
    assert cli.arguments(tmp_path / "clip.wav", tmp_path / "out", "en", tokens=False) == common
    assert cli.arguments(tmp_path / "clip.wav", tmp_path / "out", "en", tokens=True) == common + ["-ojf", "-dtw", "base", "-nfa"]


def test_cli_without_the_previous_text_passes_max_context_zero(tmp_path):
    cli = recognise.WhisperCli(binary=tmp_path / "whisper-cli", model=tmp_path / "ggml-base.bin", model_id="base",
                               threads=4, previous_text=False)
    old = recognise.WhisperCli(binary=tmp_path / "whisper-cli", model=tmp_path / "ggml-base.bin", model_id="base", threads=4)
    for tokens in (False, True):
        args = cli.arguments(tmp_path / "clip.wav", tmp_path / "out", "en", tokens=tokens)
        assert args == old.arguments(tmp_path / "clip.wav", tmp_path / "out", "en", tokens=tokens) + ["-mc", "0"]


def _described(cli, monkeypatch):
    monkeypatch.setattr(recognise, "built_revision", lambda: recognise.PINNED_REVISION)
    cli._sha256 = "ab" * 32
    return cli.describe


def test_cli_description_of_the_existing_configs_is_unchanged(tmp_path, monkeypatch):
    cli = recognise.WhisperCli(binary=tmp_path / "whisper-cli", model=tmp_path / "ggml-base.bin", model_id="base", threads=4)
    describe = _described(cli, monkeypatch)
    expected = {
        "program": "whisper-cli", "strategy": "greedy", "best_of": 5, "beam_size": 1, "temperature": 0.0,
        "temperature_inc": 0.2, "entropy_thold": 2.4, "logprob_thold": -1.0, "no_speech_thold": 0.6,
        "no_context": True, "n_max_text_ctx": 16384, "suppress_blank": True, "suppress_nst": False,
        "translate": False, "threads": 4, "use_gpu": False, "flash_attn": True, "token_timestamps": False,
        "dtw": None, "cli_flags": ["-l", "<language>", "-t", "4", "-bs", "1", "-bo", "5", "-ng", "-np", "-oj"],
        "audio_decoder": "decode16k: miniaudio (whisper.cpp examples/miniaudio.h) at the file's rate, "
                         "channel mean, area-average resampling to 16 kHz as DistillPod's PcmWaveWriter",
    }
    assert json.dumps(describe(False)["params"]) == json.dumps(expected)
    expected_tokens = dict(expected, flash_attn=False, token_timestamps=True, dtw="base",
                           cli_flags=expected["cli_flags"] + ["-ojf", "-dtw", "base", "-nfa"])
    assert json.dumps(describe(True)["params"]) == json.dumps(expected_tokens)


def test_cli_description_without_the_previous_text(tmp_path, monkeypatch):
    cli = recognise.WhisperCli(binary=tmp_path / "whisper-cli", model=tmp_path / "ggml-base.bin", model_id="base",
                               threads=4, previous_text=False)
    for tokens in (False, True):
        params = _described(cli, monkeypatch)(tokens)["params"]
        assert params["n_max_text_ctx"] == 0 and params["no_context"] is True
        assert params["cli_flags"][-2:] == ["-mc", "0"]


def test_whisper_cpp_noprev_config_makes_an_engine_without_the_previous_text(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    rec_dir = tmp_path / "recordings" / "9"
    (rec_dir / "audio").mkdir(parents=True)
    (rec_dir / "audio" / "a.mp3").write_bytes(b"x")
    (rec_dir / "recording.json").write_text(json.dumps({
        "format": 1, "librivox_id": 9, "language": "English",
        "files": [{"index": 0, "name": "a.mp3", "sha1": hashlib.sha1(b"x").hexdigest(), "duration_ms": 1000}]}))
    seen = {}

    def for_model(model_id, log=None, previous_text=True):
        seen["model"], seen["previous_text"] = model_id, previous_text
        engine = FakeEngine([[]])
        engine.describe = lambda tokens=False: {"name": "whisper.cpp", "revision": "r", "model": "m",
                                                "model_sha256": "s", "params": {}}
        return engine

    monkeypatch.setattr(recognise.WhisperCli, "for_model", staticmethod(for_model))
    recognise.recognise_recording(9, "base-whole-tokens-noprev",
                                  decode=lambda p: recognise.audio.Decoded(b"\0\0" * 16_000, 16000, 1, 16_000))
    assert seen == {"model": "base", "previous_text": False}
    recognise.recognise_recording(9, "base-whole-tokens",
                                  decode=lambda p: recognise.audio.Decoded(b"\0\0" * 16_000, 16000, 1, 16_000))
    assert seen == {"model": "base", "previous_text": True}


def test_an_engine_given_for_another_previous_text_setting_is_refused(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    rec_dir = tmp_path / "recordings" / "9"
    (rec_dir / "audio").mkdir(parents=True)
    (rec_dir / "audio" / "a.mp3").write_bytes(b"x")
    (rec_dir / "recording.json").write_text(json.dumps({
        "format": 1, "librivox_id": 9, "language": "English",
        "files": [{"index": 0, "name": "a.mp3", "sha1": hashlib.sha1(b"x").hexdigest(), "duration_ms": 1000}]}))
    engine = recognise.WhisperCli(binary=tmp_path / "whisper-cli", model=tmp_path / "m.bin", model_id="base")
    with pytest.raises(recognise.RecognitionError, match="previous text"):
        recognise.recognise_recording(9, "base-whole-tokens-noprev", engine=engine,
                                      decode=lambda p: recognise.audio.Decoded(b"\0\0" * 16_000, 16000, 1, 16_000))


def test_cli_arguments_reproduce_the_phone_settings(tmp_path):
    cli = recognise.WhisperCli(binary=tmp_path / "whisper-cli", model=tmp_path / "ggml-base.bin", model_id="base", threads=4)
    args = cli.arguments(tmp_path / "clip.wav", tmp_path / "out", "en", tokens=False)
    joined = " ".join(map(str, args))
    for flag in ["-l en", "-t 4", "-bs 1", "-bo 5", "-ng", "-oj", "-np"]:
        assert flag in joined
    assert "-ojf" not in joined and "-dtw" not in joined and "-nfa" not in joined
    targs = " ".join(map(str, cli.arguments(tmp_path / "clip.wav", tmp_path / "out", "en", tokens=True)))
    for flag in ["-ojf", "-dtw base", "-nfa"]:
        assert flag in targs


# --- the recognition file ---

def test_recognition_file_shape(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    rec_dir = tmp_path / "recordings" / "11117"
    (rec_dir / "audio").mkdir(parents=True)
    audio_bytes = b"fake mp3"
    (rec_dir / "audio" / "croc_01_64kb.mp3").write_bytes(audio_bytes)
    (rec_dir / "recording.json").write_text(json.dumps({
        "format": 1, "librivox_id": 11117, "language": "English",
        "files": [{"index": 0, "name": "croc_01_64kb.mp3", "sha1": hashlib.sha1(audio_bytes).hexdigest(),
                   "duration_ms": 250_000}],
    }))
    pcm = b"\0\0" * 16 * 250_000
    engine = FakeEngine([
        [seg(0, 60_000, " One.", tokens=[tok(" One", 0, 50_000), tok(".", 50_000, 60_000)])],
        [seg(3_000, 4_000, " Two.", tokens=[tok(" Two", 3_000, 3_500), tok(".", 3_500, 4_000)])],
        [],
    ])
    engine.describe = lambda tokens=False: {"name": "whisper.cpp", "revision": "482279b8a18855ba741d7b88c30fcb3874691f59",
                               "model": "ggml-base.bin", "model_sha256": "ab" * 32, "params": {"threads": 4}}
    paths = recognise.recognise_recording(11117, "base-phone-tokens", engine=engine,
                                          decode=lambda path: recognise.audio.Decoded(pcm, 44100, 1, 44100 * 250))
    assert paths == [rec_dir / "recognition" / "croc_01_64kb.base-phone-tokens.json"]
    doc = json.loads(paths[0].read_text())
    assert doc["format"] == 1
    assert doc["config"] == "base-phone-tokens"
    assert doc["audio"] == {"name": "croc_01_64kb.mp3", "sha1": hashlib.sha1(audio_bytes).hexdigest(), "duration_ms": 250_000}
    e = doc["engine"]
    assert e["name"] == "whisper.cpp" and e["revision"] == "482279b8a18855ba741d7b88c30fcb3874691f59"
    assert e["model"] == "ggml-base.bin" and e["model_sha256"] == "ab" * 32
    assert e["language"] == "en" and e["mode"] == "phone"
    assert e["window_ms"] == 120_000 and e["lead_in_ms"] == 2_000
    assert e["params"]["threads"] == 4
    assert e["params"]["token_times"]
    assert [(s["start_ms"], s["end_ms"], s["text"]) for s in doc["segments"]] == [(0, 60_000, "One."), (121_000, 122_000, "Two.")]
    assert doc["segments"][1]["tokens"][0] == {"text": " Two", "start_ms": 121_000, "end_ms": 121_500, "p": 0.9}


def test_recognition_refuses_audio_whose_checksum_changed(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    rec_dir = tmp_path / "recordings" / "1"
    (rec_dir / "audio").mkdir(parents=True)
    (rec_dir / "audio" / "a.mp3").write_bytes(b"changed")
    (rec_dir / "recording.json").write_text(json.dumps({
        "format": 1, "librivox_id": 1, "language": "English",
        "files": [{"index": 0, "name": "a.mp3", "sha1": "0" * 40, "duration_ms": 1000}]}))
    with pytest.raises(recognise.RecognitionError, match="sha1"):
        recognise.recognise_recording(1, "base-whole", engine=FakeEngine([[]]),
                                      decode=lambda p: recognise.audio.Decoded(b"", 16000, 1, 0))


# --- tools/scripts/tuning.sh, with a stand-in interpreter that logs what it is asked to run ---

TUNING = recognise.paths.REPO_ROOT / "tools" / "scripts" / "tuning.sh"


def run_tuning(tmp_path, *args):
    import subprocess
    import sys
    log = tmp_path / "calls.txt"
    stub = tmp_path / "python"
    stub.write_text(f'#!/bin/bash\nif [ "$1" = -c ]; then exec {sys.executable} "$@"; fi\necho "$@" >> {log}\n')
    stub.chmod(0o755)
    out = tmp_path / "data" / "recordings" / "7" / "timing" / "tuning"
    out.mkdir(parents=True, exist_ok=True)
    result = subprocess.run(["bash", str(TUNING), "7", *args], capture_output=True, text=True,
                            env={"PATH": "/usr/bin:/bin", "LIBRETTO_DATA": str(tmp_path / "data"),
                                 "LIBRETTO_PYTHON": str(stub)})
    calls = log.read_text().splitlines() if log.exists() else []
    return result, calls, out


def test_tuning_matches_the_configs_given_and_adds_existing_timings_with_with(tmp_path):
    out = tmp_path / "data" / "recordings" / "7" / "timing" / "tuning"
    out.mkdir(parents=True)
    for name in ["tiny-phone-A", "tiny-phone-C", "base-whole-tokens-A", "base-whole-tokens-B", "base-whole-tokens-C"]:
        (out / f"{name}.json").write_text("{}")
    result, calls, out = run_tuning(tmp_path, "tiny-phone-noprev", "--with", "tiny-phone", "base-whole-tokens")
    assert result.returncode == 0, result.stderr
    matched = [c for c in calls if c.startswith("-m libretto_tools.match")]
    assert matched == [f"-m libretto_tools.match 7 --method {m} --recognition tiny-phone-noprev "
                       f"--out {out}/tiny-phone-noprev-{m}.json --emissions-cache" for m in "AC"]
    [summary] = [c for c in calls if c.startswith("-m libretto_tools.evidence summary")]
    timings = [f"{out}/{n}.json" for n in ["tiny-phone-A", "tiny-phone-C", "base-whole-tokens-A", "base-whole-tokens-B",
                                           "base-whole-tokens-C", "tiny-phone-noprev-A", "tiny-phone-noprev-C"]]
    assert summary == ("-m libretto_tools.evidence summary 7 " + " ".join(f"--timing {t}" for t in timings)
                       + f" --json {out}/evidence-summary.json")
    [checked] = [c for c in calls if c.startswith("-m libretto_tools.evidence checked")]
    cs = [f"{out}/{n}-C.json" for n in ["tiny-phone", "base-whole-tokens", "tiny-phone-noprev"]]
    assert checked == ("-m libretto_tools.evidence checked 7 " + " ".join(f"--timing {t}" for t in cs) + " "
                       + " ".join(f"--witness {t}" for t in timings) + f" --json {out}/evidence-checked.json")


def test_tuning_refuses_a_with_config_without_its_timings(tmp_path):
    result, calls, _ = run_tuning(tmp_path, "tiny-phone-noprev", "--with", "tiny-phone")
    assert result.returncode != 0 and "tiny-phone-A.json" in result.stderr
    assert calls == []


def test_tuning_refuses_an_unknown_config(tmp_path):
    result, calls, _ = run_tuning(tmp_path, "no-such-config")
    assert result.returncode != 0 and "no-such-config" in result.stderr
    assert calls == []


def test_tuning_takes_a_config_name_as_a_name_never_as_python(tmp_path):
    marker = tmp_path / "evaluated"
    name = f"tiny-phone'].tokens or __import__('pathlib').Path('{marker}').touch() or recognise.CONFIGS['tiny-phone"
    result, calls, _ = run_tuning(tmp_path, name)
    assert not marker.exists()
    assert result.returncode != 0 and calls == [] and "unknown configuration" in result.stderr
    result, calls, _ = run_tuning(tmp_path, "it's")
    assert result.returncode != 0 and calls == [] and "unknown configuration \"it's\"" in result.stderr


def test_tuning_without_configs_matches_the_usual_four(tmp_path):
    result, calls, out = run_tuning(tmp_path)
    assert result.returncode == 0, result.stderr
    matched = [c.split()[6] for c in calls if c.startswith("-m libretto_tools.match")]
    assert matched == ["tiny-phone"] * 2 + ["base-phone-tokens"] * 3 + ["base-whole-tokens"] * 3 + ["medium-gpu"] * 2


def test_language_names_map_to_codes():
    assert recognise.language_code("English") == "en"
    assert recognise.language_code("Portuguese") == "pt"
    with pytest.raises(recognise.RecognitionError):
        recognise.language_code("Klingon")


# --- faster-whisper on the GPU, with a fake model ---

class FakeSegment:
    def __init__(self, start, end, text):
        self.start, self.end, self.text = start, end, text


class FakeFasterModel:
    def __init__(self, segments):
        self.segments = segments
        self.calls = []

    def transcribe(self, samples, **options):
        self.calls.append((samples, options))
        return iter(self.segments), object()


def test_gpu_configs_use_faster_whisper_on_whole_files():
    for name, model in [("small-gpu", "small"), ("medium-gpu", "medium"),
                        ("large-v3-turbo-gpu", "large-v3-turbo"), ("large-v3-gpu", "large-v3")]:
        c = recognise.CONFIGS[name]
        assert (c.model, c.mode, c.tokens, c.engine) == (model, "whole", False, "faster-whisper")
    assert recognise.CONFIGS["base-phone"].engine == "whisper.cpp"
    assert recognise.CONFIGS["large-v3-gpu"].previous_text is True
    assert recognise.CONFIGS["large-v3-turbo-gpu-noprev"].previous_text is False


def test_noprev_config_turns_off_conditioning_on_previous_text(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    rec_dir = tmp_path / "recordings" / "8"
    (rec_dir / "audio").mkdir(parents=True)
    (rec_dir / "audio" / "a.mp3").write_bytes(b"x")
    (rec_dir / "recording.json").write_text(json.dumps({
        "format": 1, "librivox_id": 8, "language": "English",
        "files": [{"index": 0, "name": "a.mp3", "sha1": hashlib.sha1(b"x").hexdigest(), "duration_ms": 1000}]}))
    model = FakeFasterModel([])
    seen = {}

    def for_model(model_id, log=None, options=None):
        seen["model"], seen["options"] = model_id, options
        return recognise.FasterWhisper(model, model_id, "repo", None, options=options)

    monkeypatch.setattr(recognise.FasterWhisper, "for_model", staticmethod(for_model))
    [path] = recognise.recognise_recording(8, "large-v3-turbo-gpu-noprev",
                                           decode=lambda p: recognise.audio.Decoded(b"\0\0" * 16_000, 16000, 1, 16_000))
    assert seen["model"] == "large-v3-turbo"
    assert model.calls[0][1]["condition_on_previous_text"] is False
    assert json.loads(path.read_text())["engine"]["params"]["condition_on_previous_text"] is False


def test_faster_segments_convert_seconds_to_milliseconds():
    segments = recognise.faster_segments([FakeSegment(0.0, 4.32, " One."), FakeSegment(4.32, 9.9996, " Two")])
    assert segments == [{"start_ms": 0, "end_ms": 4320, "text": " One."},
                        {"start_ms": 4320, "end_ms": 10000, "text": " Two"}]


def test_faster_engine_passes_samples_language_and_recorded_options():
    model = FakeFasterModel([FakeSegment(0.5, 1.25, " Hello.")])
    engine = recognise.FasterWhisper(model, "small", "Systran/faster-whisper-small", None)
    pcm = b"\x00\x80" + b"\xff\x7f" + b"\x00\x00"
    assert engine.transcribe(pcm, "en", False) == [{"start_ms": 500, "end_ms": 1250, "text": " Hello."}]
    samples, options = model.calls[0]
    assert list(samples) == [-1.0, 32767 / 32768, 0.0]
    assert options["language"] == "en" and options["task"] == "transcribe"
    assert options["beam_size"] == 5 and options["word_timestamps"] is False
    described = engine.describe()
    assert described["name"] == "faster-whisper" and described["model"] == "Systran/faster-whisper-small"
    for key, value in recognise.FASTER_OPTIONS.items():
        assert described["params"][key] == value
    assert described["params"]["device"] == "cuda" and described["params"]["compute_type"] == "float16"
    with pytest.raises(recognise.RecognitionError, match="token"):
        engine.transcribe(pcm, "en", True)


def test_gpu_memory_is_the_peak_above_the_baseline():
    readings = iter([2000, 2100, 5200, 4000])
    memory = recognise.GpuMemory(read=lambda: next(readings))
    for _ in range(3):
        memory.sample()
    assert memory.baseline == 2000 and memory.used_mib() == 3200
    assert recognise.GpuMemory(read=lambda: None).used_mib() is None


def test_gpu_recognition_file_records_engine_and_run(tmp_path, monkeypatch):
    monkeypatch.setenv("LIBRETTO_DATA", str(tmp_path))
    rec_dir = tmp_path / "recordings" / "7"
    (rec_dir / "audio").mkdir(parents=True)
    (rec_dir / "audio" / "a.mp3").write_bytes(b"x")
    (rec_dir / "recording.json").write_text(json.dumps({
        "format": 1, "librivox_id": 7, "language": "English",
        "files": [{"index": 0, "name": "a.mp3", "sha1": hashlib.sha1(b"x").hexdigest(), "duration_ms": 10_000}]}))
    model = FakeFasterModel([FakeSegment(0.0, 6.0, " One two."), FakeSegment(6.0, 12.0, " Three.")])
    readings = iter([1000, 4000])
    engine = recognise.FasterWhisper(model, "large-v3", "Systran/faster-whisper-large-v3", None,
                                     memory=recognise.GpuMemory(read=lambda: next(readings, 4000), every_s=60),
                                     load_ms=1234)
    [path] = recognise.recognise_recording(7, "large-v3-gpu", engine=engine,
                                           decode=lambda p: recognise.audio.Decoded(b"\0\0" * 160_000, 16000, 1, 160_000))
    doc = json.loads(path.read_text())
    assert path.name == "a.large-v3-gpu.json"
    assert doc["engine"]["name"] == "faster-whisper" and doc["engine"]["mode"] == "whole"
    assert doc["engine"]["window_ms"] is None and doc["engine"]["lead_in_ms"] is None
    assert doc["engine"]["language"] == "en"
    assert doc["segments"] == [{"start_ms": 0, "end_ms": 6000, "text": "One two."},
                               {"start_ms": 6000, "end_ms": 10_000, "text": "Three."}]
    run = doc["run"]
    assert run["gpu_memory_mib"] == 3000 and run["gpu_memory_baseline_mib"] == 1000 and run["model_load_ms"] == 1234
    assert run["cpu_ms"] >= 0 and run["elapsed_ms"] >= 0
