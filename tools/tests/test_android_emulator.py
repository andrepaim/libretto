"""The emulator steps of importer/scripts/android_compare.sh, with a stand-in adb and emulator: which
emulator it may use, that it never wipes an AVD, and that it shuts down only what it started. No real
emulator, adb or device is involved."""
import subprocess
from pathlib import Path

import pytest

SCRIPT = Path(__file__).resolve().parents[2] / "importer" / "scripts" / "android_emulator.sh"

ADB = """#!/bin/bash
# stand-in adb: emulators are files state/running-<serial> holding their AVD name; like the real adb,
# a question to an emulator that is not there fails ("device 'emulator-5670' not found", exit 1)
echo "adb $*" >> "$STATE/calls"
serial=$2; shift 2
running="$STATE/running-$serial"
case "$*" in
  get-state) [ -f "$running" ] && echo device ;;
  "emu avd name") [ -f "$running" ] || exit 1; printf '%s\\r\\nOK\\r\\n' "$(cat "$running")" ;;
  "emu kill") rm -f "$running" ;;
esac
[ "$1" = get-state ] && [ ! -f "$running" ] && exit 1
exit 0
"""

EMULATOR = """#!/bin/bash
echo "emulator $*" >> "$STATE/calls"
while [ $# -gt 0 ]; do
  case "$1" in -avd) name=$2; shift ;; -port) port=$2; shift ;; esac; shift
done
echo "$name" > "$STATE/running-emulator-$port"
"""


@pytest.fixture
def sdk(tmp_path):
    for folder, body, name in (("platform-tools", ADB, "adb"), ("emulator", EMULATOR, "emulator")):
        (tmp_path / "sdk" / folder).mkdir(parents=True)
        (tmp_path / "sdk" / folder / name).write_text(body)
        (tmp_path / "sdk" / folder / name).chmod(0o755)
    (tmp_path / "state").mkdir()
    (tmp_path / "out" / "logs").mkdir(parents=True)
    (tmp_path / "avd").mkdir()
    return tmp_path


def run(sdk, steps):
    script = ("set -euo pipefail\n"
              f'SDK="{sdk / "sdk"}"; ADB="$SDK/platform-tools/adb"; ACCEL=off; OUT="{sdk / "out"}"\n'
              'say() { echo "$*"; }\n'
              f'source "{SCRIPT}"\n' + steps)
    env = {"PATH": "/usr/bin:/bin", "HOME": str(sdk), "STATE": str(sdk / "state"), "ANDROID_AVD_HOME": str(sdk / "avd"),
           "BOOT_WAIT": "0", "POLL_WAIT": "0.01", "ROOT_WAIT": "0"}
    result = subprocess.run(["bash", "-c", script], capture_output=True, text=True, env=env)
    calls_file = sdk / "state" / "calls"
    return result, calls_file.read_text().splitlines() if calls_file.exists() else []


def running(sdk, port, avd):
    (sdk / "state" / f"running-emulator-{port}").write_text(avd + "\n")


@pytest.mark.parametrize("avd", ["DistillPod_api35", "Libretto_api29", ""])
def test_another_avd_on_the_port_is_refused_untouched(sdk, avd):
    running(sdk, 5670, avd)
    result, calls = run(sdk, "avd 35; boot 35 5670")
    assert result.returncode != 0 and "refusing emulator-5670" in result.stdout
    assert [c for c in calls if " get-state" not in c and " emu avd name" not in c] == []
    assert (sdk / "state" / "running-emulator-5670").read_text().strip() == avd  # still running


def test_the_right_avd_already_running_is_used_and_left_running(sdk):
    running(sdk, 5670, "Libretto_api35")
    result, calls = run(sdk, "avd 35; boot 35 5670; shut_down 35 5670")
    assert result.returncode == 0, result.stdout + result.stderr
    assert not [c for c in calls if c.startswith("emulator ")]
    assert "adb -s emulator-5670 shell stop" in calls and "adb -s emulator-5670 shell start" in calls
    assert "adb -s emulator-5670 emu kill" not in calls
    assert (sdk / "state" / "running-emulator-5670").exists()


def test_a_stopped_avd_is_booted_without_wiping_it_and_shut_down_after(sdk):
    run(sdk, "avd 35")  # the AVD exists, with its data
    result, calls = run(sdk, "avd 35; boot 35 5670; shut_down 35 5670")
    assert result.returncode == 0, result.stdout + result.stderr
    [started] = [c for c in calls if c.startswith("emulator ")]
    assert "-avd Libretto_api35" in started and "-port 5670" in started
    assert "-wipe-data" not in started
    assert "adb -s emulator-5670 emu kill" in calls
    assert not (sdk / "state" / "running-emulator-5670").exists()


def test_an_emulator_slow_to_answer_is_waited_for_not_refused(sdk):
    # The stand-in emulator writes its state only after a moment, as a real one answers adb only
    # after a while. (On a slow machine this happened by itself and the start was refused.)
    emulator = sdk / "sdk" / "emulator" / "emulator"
    emulator.write_text(emulator.read_text().replace('echo "$name" >', 'sleep 0.5; echo "$name" >'))
    result, calls = run(sdk, "avd 35; boot 35 5670; shut_down 35 5670")
    assert result.returncode == 0, result.stdout + result.stderr
    assert "refusing" not in result.stdout
    assert "adb -s emulator-5670 emu kill" in calls


def test_an_emulator_whose_console_is_not_up_yet_is_waited_for_when_adb_fails(sdk):
    # The real adb exits 1 ("device 'emulator-5670' not found") while the emulator has not registered.
    # Here the first two name questions fail even though the emulator is there, the third names the
    # AVD: no timed sleep involved (#141).
    adb = sdk / "sdk" / "platform-tools" / "adb"
    adb.write_text(adb.read_text().replace(
        '''  "emu avd name") [ -f "$running" ] || exit 1;''',
        '''  "emu avd name") n=$(( $(cat "$STATE/asked" 2>/dev/null || echo 0) + 1 )); echo $n > "$STATE/asked"
                  [ $n -ge 3 ] || exit 1
                  [ -f "$running" ] || exit 1;'''))
    result, calls = run(sdk, "avd 35; boot 35 5670; shut_down 35 5670")
    assert result.returncode == 0, result.stdout + result.stderr
    assert [c for c in calls if c.endswith("emu avd name")] == ["adb -s emulator-5670 emu avd name"] * 3
    assert "adb -s emulator-5670 emu kill" in calls


def test_an_emulator_that_never_answers_is_refused_after_the_bounded_wait(sdk):
    emulator = sdk / "sdk" / "emulator" / "emulator"
    emulator.write_text("#!/bin/bash\necho \"emulator $*\" >> \"$STATE/calls\"\n")  # starts, never registers
    result, calls = run(sdk, "avd 35; boot 35 5670")
    assert result.returncode != 0
    assert "refusing emulator-5670: after starting Libretto_api35 it answers as 'unknown'" in result.stdout
    assert len([c for c in calls if c.endswith("emu avd name")]) == 121
    assert not (sdk / "out" / "logs" / "started-5670").exists()


def test_a_comparison_that_fails_still_shuts_down_the_emulator_it_started(sdk):
    # #136: under set -e a failing run_on skipped shut_down, leaving the emulator up and its marker behind.
    result, calls = run(sdk, "failing() { echo \"ran on $1 $2\"; return 3; }; on_emulator 35 5670 failing")
    assert result.returncode == 3
    assert "ran on 35 5670" in result.stdout
    assert "adb -s emulator-5670 emu kill" in calls
    assert not (sdk / "out" / "logs" / "started-5670").exists()


def test_a_comparison_that_fails_on_an_emulator_found_running_gives_it_back_its_framework(sdk):
    running(sdk, 5670, "Libretto_api35")
    result, calls = run(sdk, "failing() { return 3; }; on_emulator 35 5670 failing")
    assert result.returncode == 3
    assert "adb -s emulator-5670 emu kill" not in calls and "adb -s emulator-5670 shell start" in calls


def test_an_emulator_refused_at_boot_is_neither_shut_down_nor_restarted(sdk):
    running(sdk, 5670, "DistillPod_api35")
    result, calls = run(sdk, "fine() { echo ran; }; on_emulator 35 5670 fine")
    assert result.returncode != 0 and "ran" not in result.stdout
    assert [c for c in calls if " get-state" not in c and " emu avd name" not in c] == []


def test_the_comparison_runs_each_level_through_on_emulator():
    compare = (SCRIPT.parent / "android_compare.sh").read_text()
    assert "on_emulator \"$1\" \"$2\" run_on" in compare


def test_a_marker_left_by_an_interrupted_run_does_not_shut_down_an_emulator_this_run_found_running(sdk):
    (sdk / "out" / "logs" / "started-5670").write_text("Libretto_api35\n")  # left by a run stopped part-way
    running(sdk, 5670, "Libretto_api35")  # started since by hand, e.g. for device tests
    result, calls = run(sdk, "avd 35; boot 35 5670; shut_down 35 5670")
    assert result.returncode == 0, result.stdout + result.stderr
    assert "leaving it running" in result.stdout
    assert "adb -s emulator-5670 emu kill" not in calls
    assert (sdk / "state" / "running-emulator-5670").exists()


def test_a_missing_avd_is_created(sdk):
    result, _ = run(sdk, "avd 29")
    assert result.returncode == 0
    assert "target=android-29" in (sdk / "avd" / "Libretto_api29.ini").read_text()
    assert "avd.name=Libretto_api29" in (sdk / "avd" / "Libretto_api29.avd" / "config.ini").read_text()


def test_the_comparison_script_uses_these_steps_and_never_wipes():
    compare = (SCRIPT.parent / "android_compare.sh").read_text()
    assert "android_emulator.sh" in compare and "-wipe-data" not in compare
    assert "emu kill" not in compare  # only shut_down stops an emulator
