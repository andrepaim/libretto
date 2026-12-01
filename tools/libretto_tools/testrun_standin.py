"""Programs that stand in for the person in a REHEARSAL of the test procedure. Never in a test.

    python -m libretto_tools.testrun_standin check <librivox_id> --timing <config> --truth <timing.json>
    python -m libretto_tools.testrun_standin label <librivox_id> --seed <seed> --truth <timing.json>

Both drive the web server's own API (``python -m libretto_tools.web``), started here on a free port
of 127.0.0.1, exactly as the pages do, so that the server, its record keeping and its guards run as
they would for a person. Neither can listen: they answer from a "truth" timing, a timing file made
by a configuration the scored ones are not. What they produce means nothing about the product.

- ``check`` goes through the checklist items in order. An item with audio "plays" for the length
  of its excerpts (a ``play`` and a ``stop`` event that far apart) and is answered one second later;
  the report is "read" for three seconds. The answer compares the checked timing with the truth in
  the excerpt: each sentence that starts in it in either, and does not start within one second in
  the other, is one point where the highlight is off (0 points: right, 1: off at one point, more:
  wrong). A skip is refused when a truth sentence overlaps it by more than 0.3 s. A run of removed
  sentences is "not read" when the truth places none of them in the file, "read in the gap" when
  the truth places them all inside the gap (or "read otherwise" where checklist 2 offers no
  repair), otherwise "read otherwise". A start or an end heard with a skip (checklist 2) is
  "book text inside the skip" when a truth sentence overlaps the skip by more than 0.3 s.
- ``label`` makes the labels through the labelling tool's API: the first and last sentence of each
  file and the middle one are the truth's, the main list is answered down its order (a sentence the
  truth does not place in any file is "not found"), every truth sentence of the passage is marked,
  and the truth's audio without text in the passage is marked as no-highlight stretches. Every time
  is the truth's start plus a seeded error of about 0.12 s. The repeats are begun at once (the week
  is not waited for, so the labels say ``repeats_early``) and answered from the first answers with
  another seeded error of about 0.1 s.
"""
from __future__ import annotations

import argparse
import http.client
import json
import random
import sys
import threading
from contextlib import contextmanager
from pathlib import Path

ANSWER_MS = 1_000
READ_MS = 3_000
WITHIN_MS = 1_000
SKIP_OVERLAP_MS = 300
SESSION = "standin-program"


class StandinError(Exception):
    pass


@contextmanager
def _server(data_dir: Path):
    from . import web

    server = web.make_server(Path(data_dir), port=0)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield server.server_address[1]
    finally:
        server.shutdown()
        server.server_close()


def _call(port: int, method: str, path: str, payload: dict | None = None) -> dict:
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=600)
    body = None if payload is None else json.dumps(payload).encode("utf-8")
    headers = {"Host": f"localhost:{port}"}
    if body is not None:
        headers["Content-Type"] = "application/json"
    connection.request(method, path, body=body, headers=headers)
    response = connection.getresponse()
    data = response.read()
    connection.close()
    value = json.loads(data or b"{}")
    if response.status >= 400:
        raise StandinError(f"{method} {path}: {response.status} {value.get('error')}")
    return value


def _truth_by_file(truth: dict) -> dict[str, dict[int, tuple[int, int]]]:
    return {f["name"]: {s["id"]: (s["start_ms"], s["end_ms"]) for s in f.get("sentences") or []}
            for f in truth.get("files") or []}


# --- the check -------------------------------------------------------------------------------


def check_answer(item: dict, placed: dict[int, tuple[int, int]], true: dict[int, tuple[int, int]]) -> str:
    """The stand-in's answer to one checklist item. ``placed``: the checked timing's sentences of the
    item's file, ``true``: the truth's, both {id: (start_ms, end_ms)}."""
    answer = _check_answer(item, placed, true)
    if answer == "read_in_gap" and answer not in (item.get("answers") or [answer]):
        answer = "read_otherwise"  # checklist 2 offers no restoring answer where no repair is possible
    return answer


def _check_answer(item, placed, true) -> str:
    kind = item["kind"]
    if kind == "report":
        return "read"
    for skip in item.get("skips") or []:  # checklist 2: a start or an end heard with a skip
        a, b = skip["start_ms"], skip["end_ms"]
        if max((min(b, e) - max(a, s) for s, e in true.values()), default=0) > SKIP_OVERLAP_MS:
            return "skip_text"
    if kind == "skip":
        a, b = item["skip"]["start_ms"], item["skip"]["end_ms"]
        overlap = max((min(b, e) - max(a, s) for s, e in true.values()), default=0)
        return "refuse" if overlap > SKIP_OVERLAP_MS else "confirm"
    if kind == "no_text_file":
        return "wrong" if true else "right"
    if kind == "removed":
        found = [true[s][0] for s in item["sentences"] if s in true]
        if not found:
            return "not_read"
        g0, g1 = item["gap"]
        if len(found) == len(item["sentences"]) and all(g0 - WITHIN_MS <= t <= g1 + WITHIN_MS for t in found):
            return "read_in_gap"
        return "read_otherwise"
    off = 0
    for a, b in item["segments"]:
        ids = {s for s, (start, _) in placed.items() if a <= start <= b}
        ids |= {s for s, (start, _) in true.items() if a <= start <= b}
        for s in ids:
            if s not in placed or s not in true or abs(placed[s][0] - true[s][0]) > WITHIN_MS:
                off += 1
    return "right" if off == 0 else "off" if off == 1 else "wrong"


def check(data_dir: Path, librivox_id, config: str, truth: dict, checklist: str | None = None) -> dict:
    """Do the check of ``timing/<config>.json`` through the check page's API; returns its last state.
    ``checklist`` asks for a checklist version, as the page's ``?checklist=`` does; without it the
    page's own choice holds (the record's, a run's, or the default)."""
    truth_files = _truth_by_file(truth)
    with _server(data_dir) as port:
        base = f"/api/check/{librivox_id}/{config}"
        state = _call(port, "POST", f"{base}/start", {} if checklist is None else {"checklist": checklist})
        placed = {f["name"]: {row[0]: (row[1], row[2]) for row in f["sentences"]} for f in state["files"]}
        t, events = 0, [[0, "begin"]]
        for item in list(state["items"]):
            if state.get("verdict") is not None:
                break
            if item.get("answer") is not None:
                continue
            events.append([t, "show", item["index"]])
            play = sum(b - a for a, b in item["segments"])
            if play:
                events += [[t, "play"], [t + play, "stop"]]
                t += play
            else:
                t += READ_MS
            t += ANSWER_MS
            events.append([t, "answer"])
            answer = check_answer(item, placed.get(item["file"], {}), truth_files.get(item["file"], {}))
            state = _call(port, "POST", f"{base}/answer",
                          {"index": item["index"], "answer": answer, "session": SESSION, "events": events})
            events = []
    return state


# --- the labels ------------------------------------------------------------------------------


class _Labeller:
    def __init__(self, port, librivox_id, truth, seed):
        self.port = port
        self.base = f"/api/label/{librivox_id}"
        self.truth = _truth_by_file(truth)
        self.truth_quiet = {f["name"]: f.get("audio_without_text") or [] for f in truth.get("files") or []}
        self.rng = random.Random(f"libretto-standin/{librivox_id}/{seed}")
        self.given: list[dict] = []  # every answer, in the order of the labels file's items

    def jitter(self, t, spread=120):
        return max(0, int(round(t + self.rng.gauss(0, spread))))

    def answer(self, **answer) -> dict:
        answer.setdefault("status", "marked")
        answer.setdefault("time_ms", None)
        answer.setdefault("end_ms", None)
        answer.setdefault("repeat_of", None)
        answer.setdefault("spent_ms", 15_000 + self.rng.randrange(20_000))
        state = _call(self.port, "POST", f"{self.base}/answer", answer)
        self.given.append(answer)
        return state

    def where(self, sentence):
        for name, rows in self.truth.items():
            if sentence in rows:
                return name, rows[sentence][0]
        return None


def label(data_dir: Path, librivox_id, truth: dict, seed) -> dict:
    """Make the labels of one work through the labelling tool's API; returns its last state."""
    with _server(data_dir) as port:
        me = _Labeller(port, librivox_id, truth, seed)
        state = _call(port, "POST", f"{me.base}/start", {"seed": seed})
        if state.get("stage") not in ("boundaries", "start"):
            raise StandinError(f"labels of {librivox_id} already begun (stage {state.get('stage')}); move them away")
        for b in state["boundaries"]:
            rows = sorted(me.truth.get(b["file"], {}).items(), key=lambda kv: kv[1][0])
            if not rows:
                for kind in ("file_first", "file_last"):
                    state = me.answer(kind=kind, file=b["file"], sentence=None, status="no_book_text")
                continue
            first, last = rows[0], max(rows, key=lambda kv: kv[1][0])
            state = me.answer(kind="file_first", file=b["file"], sentence=first[0], time_ms=me.jitter(first[1][0]))
            state = me.answer(kind="file_last", file=b["file"], sentence=last[0], time_ms=me.jitter(last[1][0]))
        for b in state["boundaries"]:
            if b["needs_middle"] and b["middle_sentence"] is not None and b["middle"] is None:
                found = me.truth.get(b["file"], {}).get(b["middle_sentence"])
                if found:
                    state = me.answer(kind="file_middle", file=b["file"], sentence=b["middle_sentence"],
                                      time_ms=me.jitter(found[0]))
                else:
                    state = me.answer(kind="file_middle", file=b["file"], sentence=b["middle_sentence"],
                                      status="not_found")
        state = _call(port, "POST", f"{me.base}/begin-main", {})
        while state["main"]["current"] is not None:
            current = state["main"]["current"]
            found = me.where(current["sentence"])
            if found:
                state = me.answer(kind="main", file=found[0], sentence=current["sentence"], time_ms=me.jitter(found[1]))
            else:
                state = me.answer(kind="main", file=current["file"], sentence=current["sentence"], status="not_found")
        state = _call(port, "POST", f"{me.base}/begin-passage", {})
        passage = state["passage"]
        name, p0, p1 = passage["file"], passage["start_ms"], passage["end_ms"]
        for sid, (start, _) in sorted(me.truth.get(name, {}).items(), key=lambda kv: kv[1][0]):
            if p0 <= start < p1:
                state = me.answer(kind="passage", file=name, sentence=sid, time_ms=me.jitter(start))
        for quiet in me.truth_quiet.get(name, []):
            a, b = max(p0, quiet["start_ms"]), min(p1, quiet["end_ms"])
            if b - a >= 1_000:
                state = me.answer(kind="no_highlight", file=name, sentence=None, time_ms=a, end_ms=b)
        _call(port, "POST", f"{me.base}/finish-passage", {})
        state = _call(port, "POST", f"{me.base}/begin-repeats", {"force": True})
        while state["repeats"]["current"] is not None:
            current = state["repeats"]["current"]
            first = me.given[current["index"]]
            time_ms = None if first["time_ms"] is None else me.jitter(first["time_ms"], 100)
            state = me.answer(kind=first["kind"], file=first["file"], sentence=first["sentence"],
                              status=first["status"], time_ms=time_ms, end_ms=first["end_ms"],
                              repeat_of=current["index"])
    return state


def main(argv: list[str] | None = None) -> int:
    from . import paths

    parser = argparse.ArgumentParser(prog="python -m libretto_tools.testrun_standin",
                                     description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command", required=True)
    c = commands.add_parser("check", help="do the check of a timing file as a program")
    c.add_argument("librivox_id")
    c.add_argument("--timing", required=True, help="the timing config that is checked")
    c.add_argument("--truth", required=True, type=Path, help="the timing file the answers come from")
    c.add_argument("--checklist", default=None, help="the checklist version to ask for (default: the page's choice)")
    lab = commands.add_parser("label", help="make up labels as a program")
    lab.add_argument("librivox_id")
    lab.add_argument("--seed", required=True)
    lab.add_argument("--truth", required=True, type=Path)
    args = parser.parse_args(argv)
    truth = json.loads(args.truth.read_text(encoding="utf-8"))
    try:
        if args.command == "check":
            state = check(paths.data_dir(), args.librivox_id, args.timing, truth, checklist=args.checklist)
            print(f"{args.librivox_id}: checklist {state.get('checklist')}, verdict {state.get('verdict')}, "
                  f"{state.get('answered')} of {state.get('total')} "
                  f"answered, {state.get('minutes')} minutes counted; {'; '.join(state.get('reasons') or [])}")
        else:
            state = label(paths.data_dir(), args.librivox_id, truth, args.seed)
            print(f"{args.librivox_id}: labels {state.get('stage')}, {state['main']['marked']} marked on the main list, "
                  f"{state['main']['passed']} passed over")
    except StandinError as error:
        print(f"standin: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
