"""The one-minute tour video of docs/demos/: capture it on an emulator, then render it.

    python -m libretto_tools.docs_tour capture --serial emulator-<port> --apk APP.apk --test-apk TEST.apk \\
        --book-audio DIR --other-audio DIR --model ggml-tiny.bin --out RAW
    python -m libretto_tools.docs_tour render --raw RAW --out docs/demos [--ffmpeg PATH]

``capture`` refuses anything but the emulators ``Libretto_api29`` and ``Libretto_api35``: it asks the
emulator for its AVD name before it touches it. At the end it turns airplane mode and stay-awake off. It clears the app's data, installs the two APKs
(a debug build with the prepared book and the catalog, and its test APK), turns on airplane mode
and Android's demo status bar (a fixed clock, a full battery, no notifications),
copies the prepared recording's audio, the other reader's audio and the tiny speech model into the
app's storage (the app checks them as it does a download), and runs the instrumented walkthrough
``DocsTourWalkthrough``, which records each shot with ``screenrecord`` and takes the screenshots.
Then it pulls the raw shots, the screenshots and ``marks.json`` (the moments to cut at) into RAW.
Nothing is downloaded and nothing is sent anywhere: the emulator is offline throughout, and the
walkthrough's companion answers through a stand-in gateway with a supplied example.

``render`` cuts the shots at the marks by :data:`PLAN`, puts them one after the other in a
phone-shaped frame with a caption band on top (captions are burnt in; the app's frames are not
changed), and writes a silent H.264 MP4 with fast start, plus the screenshots at half size.
It needs an FFmpeg with libx264 and libass (the ``subtitles`` filter). The captions use the app's
own Inter font from ``app/src/main/res/font``.

Change the wording or the timing of the video in :data:`PLAN`; change what happens on the screen in
``app/src/androidTest/.../DocsTourWalkthrough.kt``, whose marks the plan names.
"""
from __future__ import annotations

import argparse
import json
import os
import shlex
import shutil
import subprocess
import sys
import tempfile
import time
from dataclasses import dataclass
from pathlib import Path

# The debug build's application ID (app/build.gradle.kts); its classes keep the source package.
PACKAGE = "io.github.andrepaim.libretto.debug"
RUNNER = PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"
WALKTHROUGH = "io.github.andrepaim.libretto.DocsTourWalkthrough"
BOOK, OTHER = "11117", "16158"
DEVICE_RAW = "/sdcard/Download/libretto-tour"
DEVICE_MARKS = f"/sdcard/Android/data/{PACKAGE}/files/tour"
DEVICE_TMP = "/data/local/tmp/libretto-tour"
SCREENSHOTS = ["home", "search", "book", "reader", "transcript", "companion"]

# The frame: the phone's screen as recorded (720x1600, from 1080x2400) under a caption band.
WIDTH, SCREEN_HEIGHT, BAND = 720, 1600, 176
HEIGHT = SCREEN_HEIGHT + BAND
FPS = 30
# How long screenrecord takes from being started to its first frame, in seconds; the marks are
# timed from the start. Measured on Libretto_api35 (KVM) by matching a tap's frame to its mark.
LAG = 0.35

TITLE_SECONDS = 2.4


class TourError(Exception):
    pass


@dataclass(frozen=True)
class Step:
    """One cut of a shot: from mark ``a`` plus ``da`` seconds to mark ``b`` plus ``db``."""
    shot: str
    a: str
    da: float
    b: str
    db: float
    caption: str


@dataclass(frozen=True)
class Scene:
    title: str
    note: str
    steps: tuple[Step, ...]


@dataclass(frozen=True)
class Segment:
    shot: str
    start: float
    end: float
    caption: str
    title: str
    note: str

    @property
    def duration(self) -> float:
        return self.end - self.start


# The opening card, then the four scenes in the order of the tour. Marks are those the walkthrough
# writes; each step is cut from its shot's recording, so waiting is left out between steps.
OPENING = ("Libretto", "Free LibriVox audiobooks, with the book’s text following the voice",
           "The real app on an Android emulator · silent · captions added")
PLAN: tuple[Scene, ...] = (
    Scene("Find a book", "Every LibriVox recording, in a catalog on the phone", (
        Step("find", "home", -0.2, "search", 0.2, "Home: shelves from the whole catalog"),
        Step("find", "search", 0.6, "results", 1.0, "Search works offline, on the phone"),
        Step("find", "results", 1.4, "book", 1.4, "The book’s page"),
        Step("find", "recordings", -0.7, "recordings-end", 0.0, "Two readers: one is read-along ready"),
    )),
    Scene("Read along", "Dostoyevsky’s The Crocodile, read by Tony Addison", (
        Step("read", "start", -0.2, "reader", 1.3, "Read opens the book’s real text"),
        Step("read", "reader", 1.3, "playing", 3.5, "Play: the sentence being read is lit"),
        Step("read", "playing", 3.5, "playing", 8.5, "The text follows the voice"),
    )),
    Scene("Make a transcript", "Phillip Cryan’s recording has no prepared text", (
        Step("transcript", "card", 0.6, "sheet", 0.0, "This recording is audio only"),
        Step("transcript", "sheet", 0.0, "making", 0.0, "Make transcript: made from the audio"),
        Step("transcript", "making", 0.0, "making", 1.6, "Made part by part, in the background"),
        Step("transcript", "player-transcript", -0.2, "player-transcript", 2.2, "Part 1 can be read while it is made"),
        Step("transcript", "parts", -0.4, "parts", 2.3, "Contents: the parts, with transcripts"),
        Step("transcript", "parts-closed", -0.1, "page", 1.5, "Open the transcript"),
        Step("transcript", "story", -0.3, "story", 4.9, "The lit phrase follows the voice"),
    )),
    Scene("Ask the companion", "Example answer, supplied · no account, nothing sent", (
        Step("ask", "start", -0.2, "sheet", 2.4, "The companion knows your place"),
        Step("ask", "page", -0.1, "page", 1.4, "Ask about the book"),
        Step("ask", "typed", -1.2, "sent", 0.2, "Ask about the book"),
        Step("ask", "sent", 0.9, "answered", 2.2, "The answer stops at your place"),
    )),
)


def segments(marks: dict, lag: float = LAG, plan: tuple[Scene, ...] = PLAN) -> list[Segment]:
    """The cuts of the video in order, with their times in each shot's recording."""
    out = [Segment("title", 0.0, TITLE_SECONDS, OPENING[1], OPENING[0], OPENING[2])]
    for scene in plan:
        for step in scene.steps:
            shot = marks.get(step.shot)
            if not isinstance(shot, dict):
                raise TourError(f"marks.json has no shot {step.shot!r}")
            for name in (step.a, step.b):
                if name not in shot:
                    raise TourError(f"marks.json has no mark {step.shot}/{name}")
            start = max(0.0, shot[step.a] + step.da - lag)
            end = shot[step.b] + step.db - lag
            if end <= start:
                raise TourError(f"{step.shot}/{step.a}..{step.b} is empty")
            out.append(Segment(step.shot, start, end, step.caption, scene.title, scene.note))
    return out


def stamp(seconds: float) -> str:
    cs = round(seconds * 100)
    return f"{cs // 360000}:{cs // 6000 % 60:02}:{cs // 100 % 60:02}.{cs % 100:02}"


def ass_text(text: str) -> str:
    return text.replace("\\", "\\\\").replace("{", "\\{").replace("}", "\\}").replace("\n", "\\N")


# Colours are ASS's &HAABBGGRR. The band is the palette's dark page (#12110F) with the dark
# theme's accent (#9DB8F2) for titles and its text (#F1ECE4) and muted grey (#ADA597).
BAND_COLOUR = "0x12110F"
STYLES = f"""[Script Info]
ScriptType: v4.00+
PlayResX: {WIDTH}
PlayResY: {HEIGHT}
WrapStyle: 0
ScaledBorderAndShadow: yes

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Title,Inter SemiBold,31,&H00F2B89D,&H00FFFFFF,&H000F1112,&H000F1112,0,0,0,0,100,100,0.5,0,1,0,0,8,24,24,18,1
Style: Step,Inter Medium,35,&H00E4ECF1,&H00FFFFFF,&H000F1112,&H000F1112,0,0,0,0,100,100,0,0,1,0,0,8,24,24,62,1
Style: Note,Inter,24,&H0097A5AD,&H00FFFFFF,&H000F1112,&H000F1112,0,0,0,0,100,100,0,0,1,0,0,8,24,24,126,1
Style: Card,Inter Bold,76,&H00E4ECF1,&H00FFFFFF,&H000F1112,&H000F1112,0,0,0,0,100,100,0,0,1,0,0,5,48,48,0,1
Style: CardSub,Inter,34,&H00E4ECF1,&H00FFFFFF,&H000F1112,&H000F1112,0,0,0,0,100,100,0,0,1,0,0,5,64,64,0,1
Style: CardNote,Inter,28,&H0097A5AD,&H00FFFFFF,&H000F1112,&H000F1112,0,0,0,0,100,100,0,0,1,0,0,5,64,64,0,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
"""


def captions(segs: list[Segment]) -> str:
    """The ASS file: the opening card, then a caption per cut, back to back, and a title and note per scene."""
    lines = []

    def event(start: float, end: float, style: str, text: str, pos: tuple[int, int] | None = None):
        at = f"{{\\pos({pos[0]},{pos[1]})}}" if pos else ""
        lines.append(f"Dialogue: 0,{stamp(start)},{stamp(end)},{style},,0,0,0,,{at}{ass_text(text)}")

    t = scene_start = 0.0
    for i, s in enumerate(segs):
        end = t + s.duration
        last_of_scene = i + 1 == len(segs) or segs[i + 1].title != s.title
        if s.shot == "title":
            mid = HEIGHT // 2
            event(t, end, "Card", s.title, (WIDTH // 2, mid - 130))
            event(t, end, "CardSub", s.caption, (WIDTH // 2, mid))
            event(t, end, "CardNote", s.note, (WIDTH // 2, mid + 120))
        else:
            event(t, end, "Step", s.caption)
            if last_of_scene:
                event(scene_start, end, "Title", s.title)
                event(scene_start, end, "Note", s.note)
        t = end
        if last_of_scene:
            scene_start = t
    return STYLES + "\n".join(lines) + "\n"


# --- render ---------------------------------------------------------------------------------


def run(command: list[str], timeout: float = 600) -> subprocess.CompletedProcess:
    result = subprocess.run(command, capture_output=True, timeout=timeout)
    if result.returncode:
        raise TourError(f"{Path(command[0]).name} failed: " + result.stderr.decode(errors="replace")[-3000:])
    return result


def render(raw: Path, out: Path, ffmpeg: str, fonts: Path, lag: float = LAG, crf: int = 27) -> Path:
    marks = json.loads((raw / "marks.json").read_text())
    segs = segments(marks, lag)
    out.mkdir(parents=True, exist_ok=True)
    inputs: list[str] = []
    chains: list[str] = []
    n = 0
    for s in segs:
        if s.shot == "title":
            inputs += ["-f", "lavfi", "-t", f"{s.duration:.3f}", "-i", f"color=c={BAND_COLOUR}:s={WIDTH}x{SCREEN_HEIGHT}:r={FPS}"]
            chains.append(f"[{n}:v]setsar=1,format=yuv420p[s{n}]")
        else:
            video = raw / f"{s.shot}.mp4"
            if not video.is_file():
                raise TourError(f"no recording {video}")
            inputs += ["-i", str(video)]
            # Frames come only when the screen changes: pad the end, make the rate constant, then cut.
            chains.append(
                f"[{n}:v]tpad=stop_mode=clone:stop_duration=10,fps={FPS},"
                f"trim=start={s.start:.3f}:end={s.end:.3f},setpts=PTS-STARTPTS,"
                f"scale={WIDTH}:{SCREEN_HEIGHT}:flags=lanczos,setsar=1,format=yuv420p[s{n}]")
        n += 1
    total = sum(s.duration for s in segs)
    with tempfile.TemporaryDirectory() as tmp:
        ass = Path(tmp) / "captions.ass"
        ass.write_text(captions(segs), encoding="utf-8")
        graph = ";".join(chains) + ";" + "".join(f"[s{i}]" for i in range(n)) + f"concat=n={n}:v=1:a=0[cat];" + \
            f"[cat]pad={WIDTH}:{HEIGHT}:0:{BAND}:color={BAND_COLOUR}," + \
            f"subtitles=filename={ass}:fontsdir={fonts},fade=t=out:st={total - 0.4:.2f}:d=0.4,format=yuv420p[v]"
        target = out / "tour.mp4"
        run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", *inputs, "-filter_complex", graph, "-map", "[v]",
             "-an", "-r", str(FPS), "-c:v", "libx264", "-profile:v", "high", "-preset", "slow", "-crf", str(crf),
             "-pix_fmt", "yuv420p", "-movflags", "+faststart", "-metadata", "title=Libretto tour", str(target)])
    for name in SCREENSHOTS:
        source = raw / f"{name}.png"
        if source.is_file():
            run([ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-i", str(source), "-vf", "scale=540:-1:flags=lanczos",
                 "-pred", "mixed", str(out / f"{name}.png")])
    print(f"Rendered {target} ({total:.1f} s, {target.stat().st_size / 1e6:.2f} MB). Look at its frames before publishing.")
    return target


# --- capture --------------------------------------------------------------------------------


def check_serial(serial: str) -> None:
    if not serial.startswith("emulator-"):
        raise TourError("the tour is captured on an emulator only (a serial emulator-<port>)")


def audio_names(folder: Path) -> list[tuple[Path, str]]:
    """Each MP3 of a recording, in name order, with the name the app stores its part under (AudioStore.fileName)."""
    files = sorted(p for p in folder.iterdir() if p.suffix == ".mp3")
    return [(p, f"{i:03d}-{p.name}") for i, p in enumerate(files)]


class Device:
    def __init__(self, adb: str, serial: str):
        check_serial(serial)
        self.base = [adb, "-s", serial]

    def __call__(self, *args: str, timeout: float = 120, check: bool = True) -> str:
        result = subprocess.run(self.base + list(args), capture_output=True, timeout=timeout)
        if check and result.returncode:
            raise TourError("adb " + " ".join(args[:3]) + " failed: " + result.stderr.decode(errors="replace").strip())
        return result.stdout.decode(errors="replace")

    def shell(self, *args: str, timeout: float = 120, check: bool = True) -> str:
        """Runs one command on the device. adb joins its words with spaces and the device's shell splits
        the line again, so each word is quoted for that shell: a file name with a space, a quote or `;`
        arrives as it is and runs nothing (#130)."""
        return self("shell", *(shlex.quote(a) for a in args), timeout=timeout, check=check)


def demo_mode(device: Device, on: bool) -> None:
    if not on:
        device.shell("am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command", "exit", check=False)
        return
    device.shell("settings", "put", "global", "sysui_demo_allowed", "1")
    for extras in (["command", "enter"], ["command", "clock", "-e", "hhmm", "0941"],
                   ["command", "battery", "-e", "level", "100", "-e", "plugged", "false"],
                   ["command", "network", "-e", "wifi", "hide", "-e", "mobile", "hide", "-e", "airplane", "show"],
                   ["command", "notifications", "-e", "visible", "false"]):
        device.shell("am", "broadcast", "-a", "com.android.systemui.demo", "-e", *extras)


def place(device: Device, source: Path, target: str) -> None:
    """Copies a file into the app's private storage: pushed to a temporary folder, copied as the app."""
    temporary = f"{DEVICE_TMP}/{source.name}"
    device("push", str(source), temporary, timeout=600)
    device.shell("chmod", "644", temporary)
    device.shell("run-as", PACKAGE, "mkdir", "-p", str(Path(target).parent))
    device.shell("run-as", PACKAGE, "cp", temporary, target, timeout=300)
    device.shell("rm", "-f", temporary)


AVDS = ("Libretto_api29", "Libretto_api35")  # the only emulators this project may use (CLAUDE.md)


def check_avd(device: Device) -> str:
    """The emulator's AVD name, if it is one of AVDS; anything else is refused before it is touched."""
    if device.shell("getprop", "ro.kernel.qemu").strip() != "1":
        raise TourError("refusing: this device is not an emulator")
    answer = device("emu", "avd", "name", check=False).replace("\r", "").splitlines()
    name = answer[0].strip() if answer else ""
    if name not in AVDS:
        raise TourError(f"refusing: this emulator runs the AVD {name or '(unknown)'!r}, not {' or '.join(AVDS)}")
    return name


def capture(args) -> None:
    device = Device(args.adb, args.serial)
    check_avd(device)
    out: Path = args.out
    out.mkdir(parents=True, exist_ok=True)
    device("install", "-r", str(args.apk), timeout=600)
    device("install", "-r", str(args.test_apk), timeout=600)
    device.shell("pm", "clear", PACKAGE)
    device.shell("cmd", "connectivity", "airplane-mode", "enable")
    device.shell("svc", "bluetooth", "disable", check=False)
    device.shell("svc", "power", "stayon", "true")
    device.shell("input", "keyevent", "KEYCODE_WAKEUP")
    device.shell("wm", "dismiss-keyguard", check=False)
    device.shell("mkdir", "-p", DEVICE_TMP)
    device.shell("rm", "-rf", DEVICE_RAW)
    for folder, recording in ((args.book_audio, BOOK), (args.other_audio, OTHER)):
        for source, name in audio_names(folder):
            place(device, source, f"files/audio/{recording}/{name}")
    place(device, args.model, "files/speech/models/000-ggml-tiny.bin")
    demo_mode(device, True)
    try:
        started = time.monotonic()
        receipt = device.shell("am", "instrument", "-w", "-r", "-e", "class", WALKTHROUGH, "-e", "docsTour", "true", RUNNER,
                               timeout=1800, check=False)
        (out / "instrumentation.txt").write_text(receipt)
        print(f"Walkthrough ran for {time.monotonic() - started:.0f} s")
    finally:
        for pid in device.shell("pidof", "screenrecord", check=False).split():
            if pid.isdigit():
                device.shell("kill", "-INT", pid, check=False)
        demo_mode(device, False)
        device.shell("cmd", "connectivity", "airplane-mode", "disable", check=False)
        device.shell("svc", "power", "stayon", "false", check=False)
    for remote in (DEVICE_RAW, DEVICE_MARKS):
        for name in device.shell("ls", remote, check=False).split():
            device("pull", f"{remote}/{name}", str(out / name), timeout=300)
    device.shell("rm", "-rf", DEVICE_RAW, DEVICE_TMP, check=False)
    if "OK (1 test)" not in receipt:
        raise TourError(f"the walkthrough failed; see {out / 'instrumentation.txt'} (what it made is pulled beside it)")
    print(f"Captured into {out}: " + ", ".join(sorted(p.name for p in out.iterdir())))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m libretto_tools.docs_tour", description=__doc__.split("\n\n")[0])
    sub = parser.add_subparsers(dest="command", required=True)
    c = sub.add_parser("capture", help="record the walkthrough on an emulator")
    android = os.environ.get("ANDROID_HOME")
    c.add_argument("--adb", default=str(Path(android) / "platform-tools" / "adb") if android else "adb")
    c.add_argument("--serial", required=True, help="emulator-<port>")
    c.add_argument("--apk", type=Path, required=True, help="the debug APK built with LIBRETTO_PACK and LIBRETTO_CATALOG")
    c.add_argument("--test-apk", type=Path, required=True, help="its androidTest APK")
    c.add_argument("--book-audio", type=Path, required=True, help=f"the MP3s of recording {BOOK}, the prepared one")
    c.add_argument("--other-audio", type=Path, required=True, help=f"the MP3s of recording {OTHER}, the other reader")
    c.add_argument("--model", type=Path, required=True, help="ggml-tiny.bin, the speech model")
    c.add_argument("--out", type=Path, required=True, help="where the raw shots, screenshots and marks go (not the repository)")
    r = sub.add_parser("render", help="cut, caption and encode the tour")
    r.add_argument("--raw", type=Path, required=True)
    r.add_argument("--out", type=Path, required=True, help="docs/demos")
    r.add_argument("--ffmpeg", default=shutil.which("ffmpeg") or "ffmpeg", help="an FFmpeg with libx264 and libass")
    r.add_argument("--fonts", type=Path, default=Path(__file__).resolve().parents[2] / "app" / "src" / "main" / "res" / "font")
    r.add_argument("--lag", type=float, default=LAG, help="seconds from starting screenrecord to its first frame")
    args = parser.parse_args(argv)
    try:
        if args.command == "capture":
            capture(args)
        else:
            render(args.raw, args.out, args.ffmpeg, args.fonts, args.lag)
    except TourError as e:
        print(f"docs_tour: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
