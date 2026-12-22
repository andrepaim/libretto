// The check page: walks a person through the checklist (docs/checklist.md) for one recording and
// one timing file. What to ask, what the answers decide and how the time is counted are worked out
// by the server (libretto_tools/check.py); this page shows each item, plays its excerpt with the
// text lit as a phone would light it, sends one answer per key press and the events the time is
// counted from. It never sees a hand-made label.
"use strict";

const E = Lib.el;
const C = {
  id: null, config: null, state: null, text: null, index: -1,
  audio: new Audio(), file: null, segments: [], seg: 0, playing: false, pending: null,
  session: Math.random().toString(36).slice(2, 12), t0: performance.now(),
  events: [], sent: 0, paused: false, hidden: document.visibilityState === "hidden",
  spans: new Map(), lit: null, ui: {},
};
const KEY_OF = { right: "1", confirm: "1", not_read: "1", read: "1", off: "2", refuse: "2",
  read_in_gap: "2", wrong: "3", read_otherwise: "3", skip_text: "4", cannot_tell: "0" };
const WORDS = {
  read: "I have read the report",
  confirm: "No book text inside the skip: confirm it",
  refuse: "Book text inside the skip: refuse it",
  right: "Right",
  off: "Off at one point",
  wrong: "Wrong",
  skip_text: "Book text inside the skip: refuse it",
  cannot_tell: "Cannot tell",
  not_read: "Not read",
  read_in_gap: "Read while nothing is lit, and nothing else is said there",
  read_otherwise: "Read otherwise",
};
const HIGHLIGHT_HELP = {
  right: "every sentence lights within about a second of its first word, nothing stays lit " +
    "while no book text is read, and no book text is read with nothing lit (pauses aside)",
  off: "at one point it is not right, and it is right again before the excerpt ends",
  wrong: "not right at more than one point, or still not right when the excerpt ends",
  skip_text: "book text, or part of a word of it, is heard inside the skip; the skip is left out, " +
    "and this counts as off at one point",
  cannot_tell: "noise, music or speech too unclear to say",
};

// The words of an answer on this item (checklist 2 offers "read" without a repair where none is possible).
function wordsOf(item, value) {
  if (item.kind === "removed" && value === "read_otherwise" && !item.answers.includes("read_in_gap")) {
    return "Read (no repair is possible here)";
  }
  return WORDS[value];
}
const TITLES = {
  report: "Step 1. The automatic report",
  skip: "Proposed skip",
  file_start: "Start of the file",
  file_end: "End of the file",
  removed: "Sentences not placed",
  spot: "Spot check",
  no_text_file: "A file with no book text",
};

function now() { return Math.round(performance.now() - C.t0); }
function ev(type, extra) {
  const t = Math.max(now(), C.events.length ? C.events[C.events.length - 1][0] : 0);
  C.events.push(extra === undefined ? [t, type] : [t, type, extra]);
}

// --- start-up ----------------------------------------------------------------------------------

async function start() {
  C.id = Lib.param("id");
  C.config = Lib.param("timing");
  C.checklist = Lib.param("checklist");  // a version asked for by name; otherwise the server chooses
  if (!C.id || !C.config) return renderHome();
  const base = `/api/check/${encodeURIComponent(C.id)}/${encodeURIComponent(C.config)}`;
  const asked = C.checklist ? `?checklist=${encodeURIComponent(C.checklist)}` : "";
  try {
    [C.state, C.text] = await Promise.all([Lib.api(base + asked), Lib.api(`${base}/text`)]);
  } catch (error) {
    document.getElementById("app").replaceChildren(E("p", { class: "error" }, error.message),
      E("p", {}, E("a", { href: "/check/" }, "Back to the list")));
    return;
  }
  C.base = base;
  document.title = `Check: ${C.state.title}`;
  document.getElementById("title").textContent = `Check: ${C.state.title || C.id}`;
  document.getElementById("subtitle").textContent =
    `timing ${C.config} (method ${C.state.method}), checklist ${C.state.checklist}`;
  ev("begin");
  setupAudio();
  document.addEventListener("keydown", onKey);
  document.addEventListener("pointerdown", () => { if (!C.paused) ev("input"); });
  document.addEventListener("visibilitychange", () => {
    if (document.visibilityState === "hidden") {
      if (C.playing) stopPlaying();
      C.hidden = true; ev("hidden"); flush(true);
    } else { C.hidden = false; ev("visible"); }
  });
  window.addEventListener("focus", () => ev("focus"));
  window.addEventListener("blur", () => ev("blur"));
  setInterval(() => { if (C.events.length > C.sent && C.state.started) flush(false); }, 20000);
  requestAnimationFrame(tick);
  if (!C.state.started) return renderIntro();
  goTo(C.state.verdict ? C.state.items.length : firstOpen());
}

function firstOpen() {
  const items = C.state.items;
  const open = items.findIndex((i) => i.answer === null || i.answer === undefined);
  return open < 0 ? items.length : open;
}

async function flush(leaving) {
  if (!C.state.started || C.events.length === C.sent) return;
  const events = C.events.slice(C.sent);
  const upto = C.events.length;
  try {
    const response = await fetch(`${C.base}/events`, {
      method: "POST", keepalive: !!leaving, headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ session: C.session, events }),
    });
    if (response.ok) { C.sent = upto; if (!leaving) C.state = await response.json(); }
  } catch (e) { /* tried again with the next answer */ }
}

// --- the time --------------------------------------------------------------------------------

// The same rule as libretto_tools.check.account, for the clock on screen; the record's figure is
// worked out by the server from the same events.
function account(events, cap) {
  let counted = 0, hidden = false, paused = false, playing = false;
  let last = events.length ? events[0][0] : 0;
  const ACT = new Set(["begin", "show", "play", "stop", "input", "answer", "visible", "focus", "resume"]);
  for (let i = 0; i < events.length - 1; i++) {
    const [t, kind] = events[i];
    if (ACT.has(kind)) last = t;
    if (kind === "hidden") hidden = true; else if (kind === "visible") hidden = false;
    else if (kind === "pause") paused = true; else if (kind === "resume") paused = false;
    else if (kind === "play") playing = true; else if (kind === "stop") playing = false;
    const dt = events[i + 1][0] - t;
    if (hidden || paused) continue;
    counted += playing ? dt : Math.min(dt, Math.max(0, cap - (t - last)));
  }
  return counted;
}

function countedMs() {
  const others = Object.entries(C.state.sessions_ms || {})
    .filter(([id]) => id !== C.session).reduce((sum, [, ms]) => sum + ms, 0);
  return others + account([...C.events, [now(), "tick"]], C.state.idle_cap_ms);
}

function fmtClock(ms) {
  const s = Math.floor(ms / 1000);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

// --- playing ---------------------------------------------------------------------------------

function setupAudio() {
  const a = C.audio;
  a.preload = "auto";
  a.addEventListener("loadedmetadata", () => {
    if (C.pending !== null) { a.currentTime = C.pending / 1000; C.pending = null; a.play().catch(playFailed); }
  });
  a.addEventListener("error", () => Lib.toast("This audio file could not be played.", true));
}

function playFailed(e) {
  C.playing = false; ev("stop");
  Lib.toast("Cannot play: " + e.message + " (press Space to try again)", true);
}

function fileOf(item) { return C.state.files.find((f) => f.name === item.file); }

function playItem() {
  const item = C.state.items[C.index];
  if (!item || !item.segments.length) return;
  C.segments = item.segments;
  C.seg = 0;
  startSegment(fileOf(item));
}

function startSegment(file) {
  const [a] = C.segments[C.seg];
  if (!C.playing) { C.playing = true; ev("play"); }
  if (C.file !== file.name) {
    C.file = file.name;
    C.pending = a;
    C.audio.src = file.url;
    C.audio.load();
  } else if (C.audio.readyState >= 1) {
    C.audio.currentTime = a / 1000;
    C.audio.play().catch(playFailed);
  } else {
    C.pending = a;
  }
}

function stopPlaying() {
  C.audio.pause();
  if (C.playing) { C.playing = false; ev("stop"); }
}

function tick() {
  requestAnimationFrame(tick);
  document.getElementById("clock").textContent = C.state
    ? `Checking time ${fmtClock(countedMs())}` + (C.paused ? " (paused)" : "") : "";
  document.getElementById("clock").classList.toggle("paused", C.paused);
  const item = C.state && C.state.items[C.index];
  if (!item || !item.segments.length || !C.ui.where) return;
  const t = C.audio.currentTime * 1000;
  if (C.playing && C.pending === null && !C.audio.seeking) {
    const [, b] = C.segments[C.seg];
    if (t >= b) {
      if (C.seg + 1 < C.segments.length) { C.seg += 1; C.audio.currentTime = C.segments[C.seg][0] / 1000; }
      else stopPlaying();
    }
  }
  const total = item.segments.reduce((sum, [a, b]) => sum + b - a, 0);
  let done = 0;
  for (let k = 0; k < item.segments.length; k++) {
    const [a, b] = item.segments[k];
    if (k < C.seg) done += b - a; else if (k === C.seg) done += Math.max(0, Math.min(b, t) - a);
  }
  C.ui.bar.style.width = `${Math.min(100, (100 * done) / total)}%`;
  const file = fileOf(item);
  const inSkip = file.skips.find((s) => t >= s.start_ms && t < s.end_ms);
  C.ui.where.replaceChildren(`${fileLabel(file)} · ${Lib.fmt(t, 1)}`,
    C.playing ? " · playing" : " · stopped (Space plays it again)",
    inSkip ? E("span", { class: "inskip" }, ` · inside the proposed skip`) : "");
  const lit = sentenceAt(file, t);
  if (lit !== C.lit) {
    if (C.lit !== null) C.spans.get(C.lit)?.classList.remove("now");
    C.lit = lit;
    if (lit !== null) C.spans.get(lit)?.classList.add("now");
  }
}

function sentenceAt(file, t) {
  let found = null;
  for (const [id, s, e] of file.sentences) {
    if (s > t) break;
    if (t < e) found = id;
  }
  return found;
}

function fileLabel(file) {
  const index = C.state.files.indexOf(file);
  return `File ${index + 1}${file.section_title ? ` (${file.section_title})` : ""}`;
}

// --- the items -------------------------------------------------------------------------------

function goTo(index) {
  stopPlaying();
  // The server takes no answer before the report has been read, so no later item is shown before
  // then: a person who clicked ahead would listen and answer for nothing.
  const first = C.state.items[0];
  if (index > 0 && first && first.kind === "report" && (first.answer === null || first.answer === undefined)) {
    Lib.toast("Read the report and press 1 first.", true);
    index = 0;
  }
  C.index = index;
  C.lit = null;
  if (index >= C.state.items.length) { ev("show", -1); return renderResult(); }
  ev("show", index);
  render();
  if (C.state.items[index].segments.length) playItem();
}

async function answer(value) {
  const item = C.state.items[C.index];
  if (!item || !item.answers.includes(value)) return;
  ev("answer");
  const events = C.events.slice(C.sent);
  const upto = C.events.length;
  try {
    C.state = await Lib.api(`${C.base}/answer`, { index: C.index, answer: value, session: C.session, events });
    C.sent = upto;
  } catch (error) {
    Lib.toast(error.message, true);
    return;
  }
  if (C.state.verdict) return goTo(C.state.items.length);
  const next = C.state.items.findIndex((i, k) => k > C.index && (i.answer === null || i.answer === undefined));
  goTo(next < 0 ? firstOpen() : next);
}

function render() {
  const s = C.state;
  const item = s.items[C.index];
  const panel = E("section", { class: "panel" });
  C.ui = {};
  panel.append(
    E("p", { class: "small muted" }, `Item ${C.index + 1} of ${s.items.length} · ${s.answered} answered · ` +
      `faults ${s.faults} of at most ${s.faults_allowed}`),
    E("h2", {}, TITLES[item.kind] + (item.signal ? ` (${item.signal.replace("_", " ")})` : "") +
      (item.skips && item.skips.length ? ", with the proposed skip" : "")),
    E("p", { class: "small muted" }, item.why));
  if (item.kind === "report") {
    panel.append(...reportView(s.report));
  } else {
    C.ui.bar = E("div");
    C.ui.where = E("p", { class: "where" });
    panel.append(C.ui.where, E("div", { class: "progress" }, C.ui.bar),
      E("p", { class: "small muted" }, "Excerpt: " +
        item.segments.map(([a, b]) => `${Lib.fmt(a, 1)}–${Lib.fmt(b, 1)}`).join(", ") +
        (item.skip ? ` · the skip is ${Lib.fmt(item.skip.start_ms, 1)}–${Lib.fmt(item.skip.end_ms, 1)}` : "") +
        (item.skips || []).map((k) => ` · the skip is ${Lib.fmt(k.start_ms, 1)}–${Lib.fmt(k.end_ms, 1)}`).join("")));
    if (fileOf(item).exact === false) {
      panel.append(E("p", { class: "warn small" }, "The audio decoder is missing: positions after a jump can " +
        "be off by a tenth of a second. Build it with tools/scripts/build_whisper.sh."));
    }
  }
  panel.append(E("p", { class: "question" }, question(item)));
  const list = E("ul", { class: "answers" }, item.answers.map((value) => E("li", {},
    E("button", { class: item.answer === value ? "given" : "", onclick: () => answer(value) },
      E("kbd", {}, KEY_OF[value]), E("span", {}, E("b", {}, wordsOf(item, value)),
        HIGHLIGHT_HELP[value] && ["file_start", "file_end", "spot"].includes(item.kind)
          ? E("span", { class: "small muted" }, `: ${HIGHLIGHT_HELP[value]}`) : "")))));
  panel.append(list, E("p", { class: "small muted" },
    E("kbd", {}, "Space"), " play again or stop · ", E("kbd", {}, "Backspace"), " back one item · ",
    E("kbd", {}, "P"), " pause the clock"), statusList());
  const text = E("section", { class: "panel" }, item.kind === "report"
    ? E("p", { class: "muted" }, "Nothing to listen to in this step.")
    : phoneView(item));
  document.getElementById("app").replaceChildren(E("div", { class: "check" }, panel, text));
  if (C.lit !== null) C.spans.get(C.lit)?.classList.add("now");
}

function question(item) {
  switch (item.kind) {
    case "report": return C.state.report.refuses
      ? "The report refuses this recording. Read it; your answer ends the check with “rejected”."
      : "Read the report, then press 1. It refuses nothing, so the listening steps follow.";
    case "skip": return "Is any book text, or part of a word of it, heard inside the proposed skip?";
    case "file_start": case "file_end": case "spot":
      if (item.skips && item.skips.length) {
        return "Watch the lit sentence while you listen. Is any book text, or part of a word of it, heard " +
          "inside the proposed skip? If not, is the highlight right throughout the excerpt?";
      }
      return "Watch the lit sentence while you listen. Is the highlight right throughout the excerpt?";
    case "removed": return "The marked text was not placed, so a phone lights nothing for it. Is it read in this excerpt?";
    case "no_text_file": return "Is any book text heard?";
    default: return "";
  }
}

function reportView(report) {
  const out = [];
  out.push(E("p", {}, report.accepted ? E("span", { class: "okay" }, "The matcher accepted the recording.")
    : E("span", { class: "error" }, "The matcher did not accept the recording.")));
  if (report.refusals.length) {
    out.push(E("p", { class: "error" }, "Refusals:"), E("ul", {}, report.refusals.map((r) => E("li", { class: "error" }, r))));
  } else {
    out.push(E("p", { class: "okay" }, "Nothing in the report refuses it: the validator accepts the pack, every file with book text is matched and the files are in text order."));
  }
  if (report.warnings.length) out.push(E("p", { class: "small" }, "Warnings: " + report.warnings.join("; ")));
  out.push(E("table", { class: "small" }, E("thead", {}, E("tr", {},
    ["File", "State", "Placed", "conf < 0.5", "Not aligned", "Removed", "Longest gap", "Skips"].map((h) => E("th", {}, h)))),
    E("tbody", {}, report.files.map((f, i) => E("tr", {},
      E("td", {}, String(i + 1)), E("td", {}, f.state), E("td", { class: "num" }, String(f.placed)),
      E("td", { class: "num" }, String(f.low_conf)), E("td", { class: "num" }, String(f.not_aligned)),
      E("td", { class: "num" }, String(f.removed)),
      E("td", { class: "num" }, f.longest_gap_ms === null ? "–" : `${(f.longest_gap_ms / 1000).toFixed(1)} s`),
      E("td", { class: "num" }, String(f.proposed_skips)))))));
  const unheard = C.state.removed_not_heard || [];
  if (unheard.length) {
    out.push(E("p", { class: "small" }, `Not listened to (checklist ${C.state.checklist}): ${unheard.length} run(s) of ` +
      "sentences removed by the aligner, which heard no letter in the audio between their neighbours' words " +
      "and gained at least twice what its rule needs by leaving them out; both neighbours are aligned with " +
      "confidence 0.5 or more. They stay unlit, as a “not read” answer would leave them."),
    E("ul", { class: "small" }, unheard.map((r) => E("li", {},
      `File ${C.state.files.findIndex((f) => f.name === r.file) + 1}, ` +
      `${((Math.max(...r.heard_gap_ms.map((g) => g[1])) - Math.min(...r.heard_gap_ms.map((g) => g[0]))) / 1000).toFixed(1)} s ` +
      `heard as nothing at ${Lib.fmt(Math.min(...r.heard_gap_ms.map((g) => g[0])), 1)}: `,
      E("i", {}, r.sentences.map((id) => C.text.text.slice(C.text.sentences[id][0], C.text.sentences[id][1])).join(" "))))));
  }
  return out;
}

// The text around the excerpt, lit as a phone lights it: the sentence whose time holds the play
// position. Sentences the timing does not place are grey; the item's own are underlined, and
// sentences not placed that the item asks about are outlined.
function phoneView(item) {
  const file = fileOf(item);
  const lo = item.segments[0][0], hi = item.segments[item.segments.length - 1][1];
  const ids = new Set(item.sentences);
  for (const [id, s, e] of file.sentences) if (e > lo && s < hi) ids.add(id);
  if (!ids.size) {
    let best = null;
    for (const [id, s] of file.sentences) if (best === null || Math.abs(s - lo) < Math.abs(best[1] - lo)) best = [id, s];
    if (best) ids.add(best[0]);
  }
  const placed = new Set(file.sentences.map((r) => r[0]));
  const first = Math.max(0, Math.min(...ids) - 2);
  const last = Math.min(C.text.sentences.length - 1, Math.max(...ids) + 2);
  const page = E("div", { class: "phone" });
  C.spans = new Map();
  let block = null, node = null;
  for (let id = first; id <= last; id++) {
    const [s, e, b] = C.text.sentences[id];
    if (b !== block) {
      block = b;
      node = E(C.text.blocks[b][2] === "heading" ? "h2" : "p");
      page.append(node);
    } else node.append(" ");
    const classes = ["s"];
    if (!placed.has(id)) classes.push("untimed");
    if (item.kind === "removed" && item.sentences.includes(id)) classes.push("removed");
    else if (item.sentences.includes(id)) classes.push("focus");
    const span = E("span", { class: classes.join(" "), title: placed.has(id) ? "" : "Not placed by the timing" },
      C.text.text.slice(s, e));
    C.spans.set(id, span);
    node.append(span);
  }
  return page;
}

function statusList() {
  return E("div", { class: "status-list" }, C.state.items.map((item, k) => E("span", {
    class: [item.answer ? "done" : "", ["wrong", "off", "cannot_tell", "read_otherwise", "refuse", "skip_text"].includes(item.answer) ? "bad" : "",
      k === C.index ? "current" : ""].join(" "),
    title: `${TITLES[item.kind]}${item.answer ? ": " + wordsOf(item, item.answer) : ""}`,
    onclick: () => goTo(k) }, String(k + 1))));
}

// --- before and after --------------------------------------------------------------------------

function renderIntro() {
  const s = C.state;
  const minutes = (ms) => `${(ms / 60000).toFixed(1)} min`;
  document.getElementById("app").replaceChildren(E("section", { class: "panel" },
    E("h2", {}, "Before you start"),
    E("p", {}, `This check follows checklist ${s.checklist} (${s.checklist_document}). It has ${s.items.length} items ` +
      `and plays ${minutes(s.play_ms)} of audio; the cost limit for ${(s.audio_ms / 3600000).toFixed(2)} hours ` +
      `of audio is ${s.budget_minutes} minutes.`),
    E("p", {}, "Each item plays a few seconds of the recording with the text lit as a phone would light it. " +
      "Answer each with one key. The time counts while the page is shown; it stops while you pause with P " +
      `or the page is hidden, and silence of more than ${s.idle_cap_ms / 1000} s without a key, a click or ` +
      "audio playing is not counted."),
    E("p", {}, "Every answer is saved at once. You can close the page and carry on later."),
    E("button", { class: "primary", onclick: begin }, "Start the check (Enter)")));
  C.ui = { begin };
}

async function begin() {
  try {
    C.state = await Lib.api(`${C.base}/start`, C.checklist ? { checklist: C.checklist } : {});
  } catch (error) { Lib.toast(error.message, true); return; }
  C.ui = {};
  goTo(firstOpen());
}

function renderResult() {
  const s = C.state;
  const verdict = s.verdict;
  const panel = E("section", { class: "panel" },
    E("h2", { class: verdict ? `verdict-${verdict}` : "" }, verdict ? `Verdict: ${verdict.toUpperCase()}` : "Not finished"),
    s.reasons.length ? E("ul", {}, s.reasons.map((r) => E("li", {}, r))) : null,
    E("p", {}, `Checking time ${s.minutes} minutes (the limit for this recording is ${s.budget_minutes}). ` +
      `${s.answered} of ${s.total} items answered; ${s.faults} fault(s), at most ${s.faults_allowed} allowed.`),
    E("p", {}, `Skips confirmed: ${s.confirmed_skips.length}; refused: ${s.refused_skips.length}. ` +
      `Sentences restored: ${s.restored.length}.`),
    E("p", { class: "small muted" }, `Review record: ${s.record_path}`),
    verdict === "accepted" ? E("p", {}, E("a", {
      href: "/highlights/?" + new URLSearchParams({id:C.id, timing:C.config})
    }, "Prepare literary highlights (optional)")) : null,
    verdict === "accepted"
      ? E("p", {}, "Build the prepared edition from this record: ", E("code", { class: "mono" }, s.pack_command))
      : E("p", { class: "small" }, "A rejected recording builds no pack (pack build --review --force builds one for inspection only)."),
    E("p", { class: "small" }, "Backspace goes back to the last item to change an answer; every answer stays on record."),
    statusList());
  document.getElementById("app").replaceChildren(panel);
  C.ui = {};
}

// A begun check opens with its own checklist and a work of a test run with the run's; otherwise
// version 1 (the default) or the candidate version 2 can be chosen.
function openLinks(c) {
  const href = (checklist) => `/check/?id=${encodeURIComponent(c.librivox_id)}&timing=${encodeURIComponent(c.config)}` +
    (checklist ? `&checklist=${encodeURIComponent(checklist)}` : "");
  if (c.record !== null) return [E("a", { href: href(null) }, "Open")];
  if (c.run) return [E("a", { href: href(null) }, `Open (checklist ${c.run.checklist}, fixed by run ${c.run.run})`)];
  return [E("a", { href: href(null) }, "Open"), " · ", E("a", { href: href("2") }, "with checklist 2")];
}

async function renderHome() {
  const app = document.getElementById("app");
  try {
    const listing = await Lib.api("/api/check");
    app.replaceChildren(E("div", { class: "panel" },
      E("h2", {}, "Choose a timing file to check"),
      listing.checks.length ? E("table", {}, E("tbody", {}, listing.checks.map((c) => E("tr", {},
        E("td", { class: "mono" }, c.librivox_id), E("td", {}, c.title), E("td", { class: "mono" }, c.config),
        E("td", {}, c.record === null ? "not checked" : c.record.error ? c.record.error
          : `checklist ${c.record.checklist}: ${c.record.verdict || "in progress"}, ${c.record.answered}/${c.record.total}, ` +
            `${c.record.minutes} min` + (c.record.current ? "" : " (timing changed since)")),
        E("td", {}, ...openLinks(c), " · ", E("a", {
          href: "/highlights/?" + new URLSearchParams({id:c.librivox_id, timing:c.config})
        }, "Highlights"))))))
        : E("p", { class: "muted" }, "No timing files in the data directory.")));
  } catch (error) {
    app.replaceChildren(E("p", { class: "error" }, error.message));
  }
}

// --- keys ------------------------------------------------------------------------------------

function onKey(event) {
  if (Lib.typingInField(event) || event.ctrlKey || event.metaKey || event.altKey) return;
  if (C.paused) {
    event.preventDefault();
    C.paused = false; ev("resume");
    document.getElementById("pause-overlay")?.remove();
    return;
  }
  ev("input");
  if (!C.state.started) {
    if (event.code === "Enter" && C.ui.begin) { event.preventDefault(); C.ui.begin(); }
    return;
  }
  if (event.code === "KeyP") {
    event.preventDefault();
    stopPlaying();
    C.paused = true; ev("pause");
    document.body.append(E("div", { class: "overlay", id: "pause-overlay" }, E("div", { class: "panel" },
      E("h2", {}, "Paused"), E("p", {}, "The clock is stopped. Press any key to go on."))));
    return;
  }
  if (event.code === "Backspace") {
    event.preventDefault();
    if (C.index > 0) goTo(Math.min(C.index, C.state.items.length) - 1);
    return;
  }
  const item = C.state.items[C.index];
  if (!item || C.index >= C.state.items.length) return;
  if (event.code === "Space") {
    event.preventDefault();
    if (C.playing) stopPlaying(); else playItem();
    return;
  }
  const digit = /^Digit(\d)$/.exec(event.code) || /^Numpad(\d)$/.exec(event.code);
  if (digit) {
    const value = item.answers.find((a) => KEY_OF[a] === digit[1]);
    if (value) { event.preventDefault(); answer(value); }
  }
}

start();
