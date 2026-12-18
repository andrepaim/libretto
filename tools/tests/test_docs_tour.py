"""The tour video's capture and render steps that run without a device or FFmpeg."""
from __future__ import annotations

import pytest

from libretto_tools import docs_tour


def sample_marks():
    """Marks as the walkthrough wrote them in a real capture: seconds from the start of each shot's recording."""
    return {
        "find": {"start": 1.501, "home": 1.501, "search": 3.913, "results": 7.529, "book": 10.23, "recordings": 29.93,
                 "recordings-end": 32.336, "stop": 32.936},
        "read": {"start": 1.501, "reader": 2.344, "playing": 4.085, "read-end": 17.343, "stop": 18.195},
        "ask": {"start": 1.5, "sheet": 2.81, "page": 5.678, "typed": 10.775, "sent": 11.859, "answered": 18.33,
                "ask-end": 22.231, "stop": 22.832},
        "companion_requests": 2,
        "transcript": {"start": 1.501, "card": 1.501, "sheet": 4.321, "making": 7.596, "chooser": 13.561, "player": 16.072,
                       "player-transcript": 16.645, "parts": 21.523, "parts-closed": 25.984, "page": 27.19,
                       "story": 34.66, "transcript-end": 43.947, "stop": 44.549},
    }


def test_the_segments_follow_the_plan_in_order_and_add_up_to_about_a_minute():
    segments = docs_tour.segments(sample_marks(), lag=0.0)
    assert [s.shot for s in segments][:1] == ["title"]
    shots = [s.shot for s in segments if s.shot != "title"]
    # The scenes in the order the owner asked for: find, read along, transcript, companion.
    order = [shot for i, shot in enumerate(shots) if i == 0 or shots[i - 1] != shot]
    assert order == ["find", "read", "transcript", "ask"]
    total = sum(s.duration for s in segments)
    assert 56 <= total <= 64, total
    assert all(s.duration > 0.5 for s in segments)
    assert all(s.caption for s in segments)


def test_a_segment_is_cut_at_its_marks_less_the_recorders_lag():
    marks = sample_marks()
    first = next(s for s in docs_tour.segments(marks, lag=0.0) if s.shot == "find")
    late = next(s for s in docs_tour.segments(marks, lag=0.4) if s.shot == "find")
    assert late.start == pytest.approx(first.start - 0.4)
    assert late.end == pytest.approx(first.end - 0.4)
    assert first.start >= 0


def test_a_missing_mark_is_named():
    marks = sample_marks()
    del marks["transcript"]["story"]
    with pytest.raises(docs_tour.TourError, match="transcript.*story"):
        docs_tour.segments(marks, lag=0.0)


def test_the_captions_run_back_to_back_with_one_title_per_scene():
    segments = docs_tour.segments(sample_marks(), lag=0.0)
    ass = docs_tour.captions(segments)
    assert ass.startswith("[Script Info]")
    lines = [line for line in ass.splitlines() if line.startswith("Dialogue:")]
    steps = [line for line in lines if ",Step," in line]
    assert len(steps) == len(segments) - 1
    assert steps[0].split(",")[1] == docs_tour.stamp(docs_tour.TITLE_SECONDS)
    assert [line.split(",")[2] for line in steps] == [line.split(",")[1] for line in steps[1:]] + [steps[-1].split(",")[2]]
    assert any(",Card," in line and line.endswith("Libretto") for line in lines)
    titles = [line.split(",,0,0,0,,")[1] for line in lines if ",Title," in line]
    assert titles == ["Find a book", "Read along", "Make a transcript", "Ask the companion"]
    notes = " ".join(line for line in lines if ",Note," in line)
    assert "nothing sent" in notes


def test_a_caption_with_a_comma_or_brace_survives_the_ass_format():
    assert docs_tour.ass_text("Who, {why}?\nNext") == "Who, \\{why\\}?\\NNext"


def test_the_stamps_are_ass_centiseconds():
    assert docs_tour.stamp(0) == "0:00:00.00"
    assert docs_tour.stamp(61.256) == "0:01:01.26"


def test_only_an_emulator_is_accepted():
    with pytest.raises(docs_tour.TourError, match="emulator"):
        docs_tour.check_serial("R5CT1234567")
    docs_tour.check_serial("emulator-5584")


def stand_in(tmp_path, avd):
    """A stand-in adb for an emulator (ro.kernel.qemu is 1) running the AVD `avd`; it logs every call."""
    import argparse

    log = tmp_path / "adb-calls.txt"
    adb = tmp_path / "adb"
    adb.write_text("#!/bin/bash\n"
                   f'echo "$*" >> "{log}"\n'
                   'case "$*" in\n'
                   '  *"getprop ro.kernel.qemu"*) echo 1 ;;\n'
                   f'  *"emu avd name"*) printf "{avd}\\r\\nOK\\r\\n" ;;\n'
                   'esac\n')
    adb.chmod(0o755)
    for folder in ("book", "other"):
        (tmp_path / folder).mkdir()
        (tmp_path / folder / "part_01.mp3").write_bytes(b"x")
    for name in ("app.apk", "test.apk", "model.bin"):
        (tmp_path / name).write_bytes(b"x")
    args = argparse.Namespace(adb=str(adb), serial="emulator-5560", apk=tmp_path / "app.apk",
                              test_apk=tmp_path / "test.apk", book_audio=tmp_path / "book",
                              other_audio=tmp_path / "other", model=tmp_path / "model.bin", out=tmp_path / "raw")
    return args, log


@pytest.mark.parametrize("avd", ["DistillPod_api35", "Pixel_9", ""])
def test_the_capture_touches_nothing_on_an_emulator_that_is_not_a_libretto_avd(tmp_path, avd):
    args, log = stand_in(tmp_path, avd)
    with pytest.raises(docs_tour.TourError, match="Libretto_api29 or Libretto_api35"):
        docs_tour.capture(args)
    calls = log.read_text().splitlines()
    assert not [c for c in calls if " install " in f" {c} " or " clear " in f" {c} " or "airplane" in c], calls


def test_the_capture_goes_on_on_a_libretto_avd_and_gives_back_the_settings_it_changed(tmp_path):
    args, log = stand_in(tmp_path, "Libretto_api35")
    with pytest.raises(docs_tour.TourError, match="walkthrough failed"):  # the stand-in runs no walkthrough
        docs_tour.capture(args)
    calls = log.read_text().splitlines()
    assert any(" install -r " in f" {c} " for c in calls)
    assert calls.index("-s emulator-5560 shell cmd connectivity airplane-mode enable") < \
        calls.index("-s emulator-5560 shell cmd connectivity airplane-mode disable")
    assert "-s emulator-5560 shell svc power stayon false" in calls


REMOTE_SHELL_ADB = r"""#!/bin/bash
# stand-in adb: the emulator's files are under ROOT; `push` copies, and `shell` joins its words with
# spaces and hands the line to a shell, as adb does (run-as runs it in the app's folder)
shift 2
if [ "$1" = push ]; then mkdir -p "$(dirname "ROOT$3")"; cp "$2" "ROOT$3"; exit; fi
[ "$1" = shell ] || exit 0
mkdir -p ROOT && cd ROOT || exit 1
shift
line="$*"
line=${line//\/data\/local\/tmp/ROOT\/data\/local\/tmp}
prefix="run-as PACKAGE "
if [[ "$line" == "$prefix"* ]]; then mkdir -p "ROOT/app"; cd "ROOT/app" || exit 1; line=${line#"$prefix"}; fi
exec sh -c "$line"
"""


@pytest.mark.parametrize("name", ["part one.mp3", "o'clock.mp3", "a;touch PWNED.mp3", "$(touch PWNED).mp3", "a&b.mp3"])
def test_an_audio_file_whose_name_has_a_space_or_a_quote_is_placed_as_it_is(tmp_path, name):
    root = tmp_path / "device"
    adb = tmp_path / "adb"
    adb.write_text(REMOTE_SHELL_ADB.replace("ROOT", str(root)).replace("PACKAGE", docs_tour.PACKAGE))
    adb.chmod(0o755)
    source = tmp_path / name
    source.write_bytes(b"audio")
    docs_tour.place(docs_tour.Device(str(adb), "emulator-5560"), source, f"files/audio/11117/000-{name}")
    assert (root / "app" / "files" / "audio" / "11117" / f"000-{name}").read_bytes() == b"audio"
    assert not list(tmp_path.rglob("PWNED*"))  # nothing in a name runs as a command (#130)


def test_a_plain_audio_file_name_is_placed_by_the_remote_shell_stand_in(tmp_path):
    root = tmp_path / "device"
    adb = tmp_path / "adb"
    adb.write_text(REMOTE_SHELL_ADB.replace("ROOT", str(root)).replace("PACKAGE", docs_tour.PACKAGE))
    adb.chmod(0o755)
    source = tmp_path / "part_01.mp3"
    source.write_bytes(b"audio")
    docs_tour.place(docs_tour.Device(str(adb), "emulator-5560"), source, "files/audio/11117/000-part_01.mp3")
    assert (root / "app" / "files" / "audio" / "11117" / "000-part_01.mp3").read_bytes() == b"audio"


def test_the_audio_goes_where_the_app_keeps_each_part(tmp_path):
    for name in ["crocodile_02_dostoyevsky_64kb.mp3", "crocodile_01_dostoyevsky_64kb.mp3", "crocodile_01_dostoyevsky_64kb.mp3.headers.json"]:
        (tmp_path / name).write_bytes(b"x")
    placed = docs_tour.audio_names(tmp_path)
    assert [(p.name, n) for p, n in placed] == [
        ("crocodile_01_dostoyevsky_64kb.mp3", "000-crocodile_01_dostoyevsky_64kb.mp3"),
        ("crocodile_02_dostoyevsky_64kb.mp3", "001-crocodile_02_dostoyevsky_64kb.mp3"),
    ]
