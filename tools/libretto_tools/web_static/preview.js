// The preview: plays a prepared edition (or a timing file with its edition) with the text on
// screen. The sentence being spoken is lit and the page follows it.
"use strict";

const E = Lib.el;
const P = {
  view: null, fileIndex: -1, audio: new Audio(), spans: new Map(), timed: new Map(),
  now: null, was: null, follow: true, autoScrolling: false, autoTimer: null,
  skipsOn: true, pendingSeek: null, notes: [], notesKey: null, reader: null,
};
const SPEEDS = [0.75, 1, 1.25, 1.5, 1.75, 2];

async function start() {
  const id = Lib.param("id");
  if (!id) return renderHome();
  const timing = Lib.param("timing");
  const url = timing
    ? `/api/preview/${encodeURIComponent(id)}/timing/${encodeURIComponent(timing)}`
    : `/api/preview/${encodeURIComponent(id)}/pack`;
  try {
    P.view = await Lib.api(url);
  } catch (error) {
    document.getElementById("app").replaceChildren(E("p", { class: "error" }, error.message),
      E("p", {}, E("a", { href: "/preview/" }, "Back to the list")));
    return;
  }
  P.notesKey = `libretto-preview-notes:${id}:${timing || "pack"}`;
  try { P.notes = JSON.parse(localStorage.getItem(P.notesKey) || "[]"); } catch (e) { P.notes = []; }
  document.title = `Preview: ${P.view.title || id}`;
  document.getElementById("title").textContent = P.view.title || `Recording ${id}`;
  document.getElementById("subtitle").textContent = P.view.source;
  P.view.files.forEach((f, fi) => {
    f.sentences.sort((a, b) => a[1] - b[1]);
    for (const [sid, s, e] of f.sentences) if (!P.timed.has(sid)) P.timed.set(sid, { file: fi, start: s, end: e });
  });
  build();
  setupAudio();
  // open at the first sentence the recording reads, not at the top of a whole collection
  const firstTimed = Math.min(...P.timed.keys());
  if (Number.isFinite(firstTimed)) {
    P.autoScrolling = true;
    P.spans.get(firstTimed)?.scrollIntoView({ block: "start" });
    setTimeout(() => { P.autoScrolling = false; }, 300);
  }
  document.addEventListener("keydown", onKey);
  requestAnimationFrame(tick);
}

// --- building the page -------------------------------------------------------------------

function build() {
  document.body.classList.add("reading");
  const v = P.view;
  P.timeLabel = E("div", { class: "time" });
  P.playButton = E("button", { class: "primary", onclick: toggle, title: "Space" }, "Play");
  P.speed = E("select", { "aria-label": "Speed", onchange: () => setRate(Number(P.speed.value)) },
    SPEEDS.map((r) => E("option", { value: r, selected: r === 1 }, `${r}×`)));
  P.skipBox = E("input", { type: "checkbox", checked: true, onchange: () => { P.skipsOn = P.skipBox.checked; } });
  P.fileList = E("ul", { class: "files" }, v.files.map((f, fi) => E("li", {
    onclick: () => playAt(fi, 0), title: `${f.name}: play this file from its start` },
    E("span", {}, fileName(fi)),
    E("span", { class: "state" }, [f.duration_ms ? Lib.fmt(f.duration_ms, 0) : "",
      f.state && f.state !== "matched" ? ` · ${f.state.replace(/_/g, " ")}` : "",
      f.skips.length ? ` · ${f.skips.length} skip${f.skips.length > 1 ? "s" : ""}` : ""].join("")))));
  P.followButton = E("button", { class: "primary follow hidden", onclick: () => setFollow(true) },
    "Follow the voice again (F)");
  P.noteList = E("ol", { class: "notes" });
  const proposed = v.files.some((f) => f.skips.some((s) => s.proposed));
  const side = E("aside", { class: "side" },
    E("a", {href:"/highlights/?" + new URLSearchParams({id:v.librivox_id,
      [Lib.param("timing") ? "timing" : "pack"]:Lib.param("timing") || v.pack_name})}, "Literary highlights"),
    P.timeLabel,
    E("div", { class: "row" },
      E("button", { onclick: () => jump(-5000), title: "←" }, "−5 s"), P.playButton,
      E("button", { onclick: () => jump(5000), title: "→" }, "+5 s"),
      E("label", {}, " Speed ", P.speed)),
    E("div", { class: "row" }, E("label", {}, P.skipBox,
      proposed ? " Skip the proposed notices (not checked by a person)" : " Skip notices")),
    E("h3", {}, "Audio files"), P.fileList,
    E("h3", {}, "Listening test notes"),
    E("p", { class: "small muted" }, "Press X (or the button) each time the highlight is visibly wrong."),
    E("div", { class: "row" },
      E("button", { onclick: addNote }, "Wrong here (X)"),
      E("button", { onclick: downloadNotes }, "Download notes"),
      E("button", { onclick: () => { if (confirm("Clear all notes?")) { P.notes = []; saveNotes(); } } }, "Clear")),
    P.noteList,
    E("h3", {}, "Keyboard"),
    E("ul", { class: "small", style: "padding-left: 18px" },
      [["Space", "play or pause"], ["← →", "back or forward 5 seconds"], ["[ ]", "slower or faster"],
       ["F", "follow the voice again"], ["K", "skips on or off"], ["X", "note: the highlight is wrong here"]]
        .map(([k, w]) => E("li", {}, E("kbd", {}, k), " ", w))),
    E("p", { class: "small muted" }, "Click any sentence to play from there. Scrolling by hand stops the page " +
      "following the voice until you ask for it again."));
  P.reader = E("div", { class: "reader", tabindex: "-1" }, P.followButton, renderText());
  document.getElementById("app").replaceChildren(side, P.reader);
  renderNotes();
  for (const name of ["wheel", "touchmove"]) P.reader.addEventListener(name, () => setFollow(false), { passive: true });
  P.reader.addEventListener("pointerdown", (event) => {
    if (event.offsetX > P.reader.clientWidth) setFollow(false); // on the scroll bar
  });
  P.reader.addEventListener("scroll", () => { if (!P.autoScrolling) setFollow(false); });
  P.reader.addEventListener("scrollend", () => { P.autoScrolling = false; });
}

// "1. Chapter One", or the file name when the recording gives no title.
function fileName(fi) {
  const f = P.view.files[fi];
  return `${fi + 1}. ${f.section_title || f.name}`;
}

function renderText() {
  const v = P.view;
  const page = E("div", { class: "page" });
  const byBlock = new Map();
  v.sentences.forEach(([s, e, b], id) => {
    if (!byBlock.has(b)) byBlock.set(b, []);
    byBlock.get(b).push([id, s, e]);
  });
  v.blocks.forEach((block, bi) => {
    const node = E(block.kind === "heading" ? "h2" : "p", { class: block.kind === "verse" ? "verse" : "" });
    let at = block.start;
    for (const [id, s, e] of byBlock.get(bi) || []) {
      if (s > at) node.append(v.text.slice(at, s));
      const span = E("span", { class: "s" + (P.timed.has(id) ? "" : " untimed"), "data-s": id,
        title: P.timed.has(id) ? "" : "No time for this sentence" }, v.text.slice(s, e));
      span.addEventListener("click", () => clickSentence(id));
      P.spans.set(id, span);
      node.append(span);
      at = e;
    }
    if (block.end > at) node.append(v.text.slice(at, block.end));
    page.append(node);
  });
  return page;
}

// --- playing ---------------------------------------------------------------------------------

function setupAudio() {
  const a = P.audio;
  a.preload = "auto";
  a.preservesPitch = true;
  a.addEventListener("loadedmetadata", () => {
    if (P.pendingSeek !== null) { a.currentTime = P.pendingSeek / 1000; P.pendingSeek = null; }
  });
  a.addEventListener("ended", () => {
    if (P.fileIndex + 1 < P.view.files.length) playAt(P.fileIndex + 1, 0);
  });
  a.addEventListener("error", () => Lib.toast("This audio file could not be played.", true));
  for (const name of ["play", "pause"]) a.addEventListener(name, () => {
    P.playButton.textContent = a.paused ? "Play" : "Pause";
  });
}

function loadFile(fi, ms) {
  const f = P.view.files[fi];
  if (fi !== P.fileIndex) {
    P.fileIndex = fi;
    P.pendingSeek = ms;
    P.audio.src = f.url;
    P.audio.playbackRate = Number(P.speed.value);
    P.audio.defaultPlaybackRate = Number(P.speed.value);
    [...P.fileList.children].forEach((li, i) => li.classList.toggle("playing", i === fi));
  } else if (P.audio.readyState >= 1) {
    P.audio.currentTime = ms / 1000;
  } else {
    P.pendingSeek = ms;
  }
}

function playAt(fi, ms) {
  loadFile(fi, ms);
  P.audio.play().catch((e) => Lib.toast("Cannot play: " + e.message, true));
}

function toggle() {
  if (P.fileIndex < 0) return playAt(0, 0);
  if (P.audio.paused) P.audio.play().catch((e) => Lib.toast("Cannot play: " + e.message, true));
  else P.audio.pause();
}

function jump(delta) {
  if (P.fileIndex < 0) return;
  P.audio.currentTime = Math.max(0, P.audio.currentTime + delta / 1000);
}

function setRate(rate) {
  P.audio.playbackRate = rate;
  P.audio.defaultPlaybackRate = rate;
  P.speed.value = String(rate);
}

function clickSentence(id) {
  const t = P.timed.get(id);
  if (!t) { Lib.toast("This sentence has no time, so it cannot be played from here."); return; }
  setFollow(true);
  playAt(t.file, t.start);
}

// The sentence at time t (ms) in file fi: [id, inside?] or null.
function sentenceAt(fi, t) {
  const list = P.view.files[fi].sentences;
  let lo = 0, hi = list.length - 1, found = -1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    if (list[mid][1] <= t) { found = mid; lo = mid + 1; } else hi = mid - 1;
  }
  if (found < 0) return null;
  return [list[found][0], t < list[found][2]];
}

function tick() {
  requestAnimationFrame(tick);
  if (P.fileIndex < 0) { P.timeLabel.textContent = "Press Play or click a sentence."; return; }
  const f = P.view.files[P.fileIndex];
  const t = P.audio.currentTime * 1000;
  P.timeLabel.textContent = `${fileName(P.fileIndex)} · ${Lib.fmt(t, 1)}` +
    (f.duration_ms ? ` of ${Lib.fmt(f.duration_ms, 0)}` : "");
  if (P.skipsOn && !P.audio.paused && P.pendingSeek === null) {
    const skip = f.skips.find((s) => t >= s.start_ms && t < s.end_ms - 20);
    if (skip) {
      const duration = (P.audio.duration || 0) * 1000;
      if (duration && skip.end_ms >= duration - 250) {
        if (P.fileIndex + 1 < P.view.files.length) playAt(P.fileIndex + 1, 0);
        else P.audio.currentTime = duration / 1000;
      } else {
        P.audio.currentTime = skip.end_ms / 1000;
      }
      return;
    }
  }
  const at = sentenceAt(P.fileIndex, t);
  const now = at && at[1] ? at[0] : null;
  const was = at && !at[1] ? at[0] : null;
  if (now !== P.now || was !== P.was) {
    if (P.now !== null) P.spans.get(P.now)?.classList.remove("now");
    if (P.was !== null) P.spans.get(P.was)?.classList.remove("was");
    P.now = now;
    P.was = was;
    if (now !== null) P.spans.get(now)?.classList.add("now");
    if (was !== null) P.spans.get(was)?.classList.add("was");
    if (now !== null && P.follow) scrollTo(now);
  }
}

// --- following -------------------------------------------------------------------------------

function scrollTo(id, always = false) {
  const span = P.spans.get(id);
  if (!span) return;
  const box = P.reader.getBoundingClientRect();
  const r = span.getBoundingClientRect();
  const inBand = r.top >= box.top + box.height * 0.2 && r.bottom <= box.top + box.height * 0.7;
  if (inBand && !always) return;
  P.autoScrolling = true;
  clearTimeout(P.autoTimer);
  P.autoTimer = setTimeout(() => { P.autoScrolling = false; }, 1500);
  span.scrollIntoView({ block: "center", behavior: "smooth" });
}

function setFollow(on) {
  if (P.follow === on) return;
  P.follow = on;
  P.followButton.classList.toggle("hidden", on);
  if (on) {
    const id = P.now ?? P.was;
    if (id !== null) scrollTo(id, true);
  }
}

// --- notes for the listening test -------------------------------------------------------------

function addNote() {
  if (P.fileIndex < 0) return;
  P.notes.push({ file: P.view.files[P.fileIndex].name, time_ms: Math.round(P.audio.currentTime * 1000),
    lit: P.now, speed: P.audio.playbackRate, at: new Date().toISOString() });
  saveNotes();
  Lib.toast("Noted");
}

function saveNotes() {
  try { localStorage.setItem(P.notesKey, JSON.stringify(P.notes)); } catch (e) { /* private window */ }
  renderNotes();
}

function renderNotes() {
  P.noteList.replaceChildren(...P.notes.slice(-12).map((n) => E("li", { class: "mono" },
    `${n.file} ${Lib.fmt(n.time_ms)} · ${n.lit === null ? "nothing lit" : "#" + n.lit} · ${n.speed}×`)));
}

function downloadNotes() {
  const blob = new Blob([JSON.stringify({ source: P.view.source, notes: P.notes }, null, 1)],
    { type: "application/json" });
  const a = E("a", { href: URL.createObjectURL(blob), download: `preview-notes-${Lib.param("id")}.json` });
  document.body.append(a);
  a.click();
  a.remove();
}

// --- keys ------------------------------------------------------------------------------------

function onKey(event) {
  if (Lib.typingInField(event) || event.ctrlKey || event.metaKey || event.altKey) return;
  const handled = {
    Space: toggle,
    ArrowLeft: () => jump(-5000),
    ArrowRight: () => jump(5000),
    BracketLeft: () => setRate(SPEEDS[Math.max(0, SPEEDS.indexOf(P.audio.playbackRate) - 1)] ?? 1),
    BracketRight: () => setRate(SPEEDS[Math.min(SPEEDS.length - 1, SPEEDS.indexOf(P.audio.playbackRate) + 1)] ?? 1),
    KeyF: () => setFollow(true),
    KeyK: () => { P.skipBox.checked = !P.skipBox.checked; P.skipsOn = P.skipBox.checked;
                  Lib.toast(P.skipsOn ? "Skips on" : "Skips off"); },
    KeyX: addNote,
  }[event.code];
  if (handled) { event.preventDefault(); handled(); return; }
  if (["PageUp", "PageDown", "ArrowUp", "ArrowDown", "Home", "End"].includes(event.code)) setFollow(false);
}

// --- the list ---------------------------------------------------------------------------------

async function renderHome() {
  const app = document.getElementById("app");
  try {
    const listing = await Lib.api("/api/preview");
    app.replaceChildren(E("div", { class: "panel" },
      E("h2", {}, "Choose what to play"),
      E("p", {}, "A prepared edition is what a phone would install. A timing file is a matching tool's " +
        "output that no person has checked yet."),
      listing.previews.length
        ? E("table", {}, E("tbody", {}, listing.previews.map((p) => E("tr", {},
            E("td", { class: "mono" }, String(p.librivox_id)), E("td", {}, p.title),
            E("td", {}, p.kind === "pack" ? "prepared edition" : `timing file ${p.name}`),
            E("td", {}, E("a", { href: p.url }, "Play"), " · ",
              E("a", {href:"/highlights/?" + new URLSearchParams({id:p.librivox_id, [p.kind]:p.name})}, "Highlights"))))))
        : E("p", { class: "muted" }, "Nothing to play yet: no prepared editions or timing files in the data directory.")));
  } catch (error) {
    app.replaceChildren(E("p", { class: "error" }, error.message));
  }
}

start();
