// The labelling tool. Every choice of what to ask and where to start comes from the server
// (libretto_tools/web_labels.py); this page shows it, plays the audio and sends the answers.
"use strict";

const E = Lib.el;
const App = {
  id: null, state: null, edition: null, player: null, view: null,
  folded: null, loadedKey: null, shownAt: performance.now(), enter: null, keyN: null,
  ui: { boundary: null, mainReview: null, passage: { selected: null, pendingStart: null },
        repeat: { chosen: null, query: "" } },
};

const STATUS_LABELS = {
  marked: "marked",
  not_read_aloud: "Not read aloud",
  cannot_tell: "Cannot tell",
  not_found: "Not found",
  no_book_text: "No book text",
};
const STATUS_HELP = {
  not_read_aloud: "You found the place, and the reader left this sentence out",
  cannot_tell: "You hear it but cannot say where its first word begins",
  not_found: "You looked and could not find it in the audio",
  no_book_text: "This file holds only a notice, no text of the book",
};
const KIND_LABELS = {
  file_first: "first sentence of the book in this file",
  file_last: "last sentence of the book in this file",
  file_middle: "a sentence from the middle of this file",
  main: "a sentence from the main list",
  passage: "a sentence of the passage",
};

// --- start-up ------------------------------------------------------------------------------

async function start() {
  App.id = Lib.param("id");
  if (!App.id) return renderHome();
  try {
    const [state, edition] = await Promise.all([
      Lib.api(`/api/label/${encodeURIComponent(App.id)}`),
      Lib.api(`/api/label/${encodeURIComponent(App.id)}/edition`),
    ]);
    App.state = state;
    App.edition = edition;
  } catch (error) {
    document.getElementById("app").replaceChildren(
      E("p", { class: "error" }, `Cannot open recording ${App.id}: ${error.message}`),
      E("p", {}, E("a", { href: "/label/" }, "Back to the list of recordings")));
    return;
  }
  document.title = `Labelling: ${App.state.title}`;
  document.getElementById("title").textContent = `Labelling: ${App.state.title}`;
  document.getElementById("subtitle").textContent = `LibriVox recording ${App.id}`;
  buildLayout();
  App.view = firstView();
  document.addEventListener("keydown", onKey);
  render();
}

function buildLayout() {
  const playerRoot = E("div", { id: "player" });
  const keys = E("ul", { class: "keys", id: "keys" });
  document.getElementById("app").replaceChildren(
    E("details", { class: "about" },
      E("summary", {}, "What this is, and how to mark well"),
      E("div", { class: "panel" },
        E("p", {}, "You are making the answer key. Later, the computer's ways of timing the text are " +
          "scored against what you mark here, so this page never shows what the computer thinks. " +
          "Your ears decide."),
        E("p", {}, "For each sentence you are asked about, mark the moment its first word begins: the " +
          "very start of the sound, not the middle of the word. When you are not sure, say so with " +
          "“Cannot tell”. That is a useful answer too."),
        E("p", {}, "To mark accurately: play until you hear the sentence start, pause just after it, " +
          "step back with , and . (50 ms) while watching the waveform, press M, then R to check. " +
          "Marking while the audio plays adds your reaction time, so it tends to be late."),
        E("p", {}, "Where playback starts is worked out only from where the sentence sits in the " +
          "text, so it can be some way off. Move freely. Every answer is saved the moment you give " +
          "it: you can close the page and carry on later."))),
    E("div", { class: "stages", id: "stages" }),
    E("div", { class: "layout" },
      E("section", { class: "panel", id: "task" }),
      E("section", { class: "panel player-panel" },
        E("h2", {}, "Listen"), playerRoot,
        E("h3", {}, "Keyboard"), keys)));
  App.player = new Player(playerRoot, App.id, App.state.files);
  App.player.onFileChange = () => { App.player.clearMark(); };
}

function renderKeys() {
  const extra = [];
  if (App.enter) extra.push(["Enter", "save the mark as the answer"]);
  if (App.keyN) extra.push(["N", "start or end a stretch with nothing to highlight"]);
  document.getElementById("keys").replaceChildren(...[...PLAYER_KEYS, ...extra].map(([key, what]) =>
    E("li", {}, ...key.split(" ").map((part) =>
      ["/", "+"].includes(part) ? ` ${part} ` : E("kbd", {}, part)), " ", what)));
}

function firstView() {
  const s = App.state;
  if (!s.has_labels) return "start";
  if (s.stage === "finished") return "repeats";
  return s.stage;
}

function onKey(event) {
  if (!App.player) return;
  if (Lib.typingInField(event)) {
    if (event.key === "Escape") event.target.blur();
    return;
  }
  if (event.code === "Enter" && App.enter) {
    event.preventDefault();
    App.enter();
    return;
  }
  if (event.code === "KeyN" && App.keyN && !event.ctrlKey && !event.metaKey) {
    event.preventDefault();
    App.keyN();
    return;
  }
  if (App.player.handleKey(event)) event.preventDefault();
}

// --- talking to the server ---------------------------------------------------------------

async function post(action, body = {}) {
  try {
    App.state = await Lib.api(`/api/label/${encodeURIComponent(App.id)}/${action}`, body);
    return true;
  } catch (error) {
    Lib.toast(error.message, true);
    return false;
  }
}

async function send(answer) {
  answer.spent_ms = Math.round(performance.now() - App.shownAt);
  const ok = await post("answer", answer);
  if (ok) Lib.toast("Saved");
  return ok;
}

async function estimate(sentence, fileName) {
  const index = App.state.files.findIndex((f) => f.name === fileName);
  const r = await Lib.api(`/api/label/${encodeURIComponent(App.id)}/estimate?sentence=${sentence}&file=${index}`);
  return r.start_ms;
}

function fileByName(name) {
  return App.state.files.find((f) => f.name === name);
}

// Load the player for a new question, once per question.
function present(key, fileName, startMs, mark = null) {
  if (App.loadedKey === key) return;
  App.loadedKey = key;
  App.player.pause();
  App.player.load(fileByName(fileName), startMs);
  App.player.mark = null;
  if (mark !== null && mark !== undefined) App.player.setMark(mark);
  App.player.update();
  App.shownAt = performance.now();
}

// --- pieces ----------------------------------------------------------------------------------

function text(id) { return Lib.sentenceText(App.edition, id); }

function chapterOf(id) {
  const block = App.edition.blocks[App.edition.sentences[id].block];
  return block.chapter === null ? "Before the first chapter" : App.edition.chapters[block.chapter].title;
}

function contextView(id, before = 2, after = 2) {
  const n = App.edition.sentences.length;
  const rows = [];
  for (let k = Math.max(0, id - before); k <= Math.min(n - 1, id + after); k++) {
    rows.push(E("div", { class: "sent" + (k === id ? " target" : "") },
      E("span", { class: "id" }, `#${k}`), text(k)));
  }
  return E("div", { class: "context" }, E("div", { class: "chapter" }, chapterOf(id)), rows);
}

function search(query) {
  if (!App.folded) App.folded = App.edition.sentences.map((s, i) => Lib.fold(text(i)));
  const q = Lib.fold(query.trim());
  if (q.length < 3) return [];
  const out = [];
  for (let i = 0; i < App.folded.length && out.length < 40; i++) {
    if (App.folded[i].includes(q)) out.push(i);
  }
  return out;
}

// Search the text and choose a sentence. ui: {chosen, query}; onChange() after a choice.
function picker(ui, suggestions, onChange) {
  const results = E("div", { class: "results hidden" });
  const showResults = () => {
    const found = search(ui.query || "");
    results.classList.toggle("hidden", !(ui.query || "").trim());
    results.replaceChildren(...(found.length ? found.map((i) => E("div", {
      class: i === ui.chosen ? "chosen" : "",
      onclick: () => { ui.chosen = i; onChange(); },
    }, E("span", { class: "id" }, `#${i}`), E("span", { class: "chapter" }, chapterOf(i), " · "), text(i)))
      : [E("div", { class: "muted" }, (ui.query || "").trim().length < 3
        ? "Type at least three letters." : "Nothing found. Try fewer or other words.")]));
  };
  const input = E("input", { type: "search", placeholder: "Search the book text: type a few words you hear",
    value: ui.query || "", oninput: () => { ui.query = input.value; showResults(); } });
  showResults();
  const pieces = [];
  if (suggestions.length) {
    pieces.push(E("div", { class: "row small" }, E("span", { class: "muted" }, "Likely: "),
      suggestions.map(([label, id]) => E("button", { onclick: () => { ui.chosen = id; onChange(); } },
        `${label}: #${id} “${text(id).slice(0, 50)}${text(id).length > 50 ? "…" : ""}”`))));
  }
  pieces.push(input, results);
  if (ui.chosen !== null && ui.chosen !== undefined) {
    const n = App.edition.sentences.length;
    pieces.push(E("h3", {}, "Chosen sentence"), contextView(ui.chosen),
      E("div", { class: "row" },
        E("button", { disabled: ui.chosen <= 0, onclick: () => { ui.chosen -= 1; onChange(); } },
          "◀ One sentence earlier"),
        E("button", { disabled: ui.chosen >= n - 1, onclick: () => { ui.chosen += 1; onChange(); } },
          "One sentence later ▶")));
  } else {
    pieces.push(E("p", { class: "muted small" }, "No sentence chosen yet."));
  }
  return E("div", {}, pieces);
}

// Buttons for an answer. canMark(): whether "Save" is possible. onAnswer(status, timeMs).
function answerButtons(statuses, canMark, onAnswer, saveLabel = "Save: the first word begins at the mark") {
  App.enter = () => {
    if (!canMark()) { Lib.toast("Choose the sentence first."); return; }
    if (App.player.mark === null) { Lib.toast("Set a mark first (M)."); return; }
    onAnswer("marked", App.player.mark);
  };
  return E("div", { class: "answers row" },
    E("button", { class: "primary", title: "Enter", disabled: !canMark(),
      onclick: () => App.enter() }, saveLabel),
    statuses.filter((s) => s !== "marked").map((status) => E("button", {
      title: STATUS_HELP[status], onclick: () => onAnswer(status, null) }, STATUS_LABELS[status])));
}

function describe(answer) {
  if (!answer) return "—";
  if (answer.status === "marked") {
    return answer.sentence === null ? Lib.fmt(answer.time_ms, 2) : `#${answer.sentence} at ${Lib.fmt(answer.time_ms, 2)}`;
  }
  return (answer.sentence !== null ? `#${answer.sentence}: ` : "") + STATUS_LABELS[answer.status];
}

// --- the stage bar ---------------------------------------------------------------------------

function stageInfo() {
  const s = App.state;
  const repeating = s.repeats && s.repeats.started;
  const doneFiles = (s.boundaries || []).filter((b) => b.done).length;
  const p = s.passage;
  return [
    ["boundaries", "1", "File boundaries", `${doneFiles} of ${s.files.length} files`,
      s.has_labels && !repeating],
    ["main", "2", "Main list", s.main ? `${s.main.marked} of ${s.main.needed} marked, ${s.main.passed} passed over` : "",
      s.has_labels && s.boundaries_done && !repeating],
    ["passage", "3", "Passage", !p ? "not started" : p.done ? "finished" : "in progress",
      s.has_labels && s.main && s.main.done && !repeating],
    ["repeats", "4", "Repeats", repeating ? `${s.repeats.answered} of ${s.repeats.total} answered` : "a week later",
      s.has_labels && ((p && p.done) || repeating)],
  ];
}

function renderStages() {
  const bar = document.getElementById("stages");
  if (!App.state.has_labels) { bar.replaceChildren(); return; }
  bar.replaceChildren(...stageInfo().map(([view, n, name, summary, open]) => E("button", {
    class: App.view === view ? "here" : "", disabled: !open,
    title: open ? "" : "Not yet: the stages go in order",
    onclick: () => { App.view = view; App.loadedKey = null; render(); },
  }, E("span", { class: "n" }, n), name, E("span", { class: "s" }, summary))));
}

function render() {
  App.enter = null;
  App.keyN = null;
  renderStages();
  const task = document.getElementById("task");
  const views = { start: viewStart, boundaries: viewBoundaries, main: viewMain,
                  passage: viewPassage, repeats: viewRepeats };
  if (App.view !== "passage") {
    App.player.bounds = null;
    App.player.extraLines = [];
  }
  task.replaceChildren(...[].concat(views[App.view]()));
  renderKeys();
}

// --- 0. starting ------------------------------------------------------------------------------

function viewStart() {
  const input = E("input", { type: "text", inputmode: "numeric", placeholder: "for example 20261130",
    style: "max-width: 14em" });
  const go = async () => {
    const seed = input.value.trim();
    if (!seed) { Lib.toast("Enter the seed first.", true); return; }
    if (!confirm(`Start labelling with the seed ${seed}? The seed cannot be changed afterwards.`)) return;
    if (await post("start", { seed })) { App.view = "boundaries"; render(); }
  };
  return [
    E("h2", {}, "Start labelling this recording"),
    E("p", {}, `${App.state.files.length} audio files. The labels will be saved in labels/${App.id}.json in the data directory.`),
    E("p", {}, "The seed is the number written down before the test for this book (proposal, section 11). " +
      "It decides which sentences you will be asked about and which five minutes you will label in full, " +
      "so it must be fixed in advance and not chosen after looking."),
    E("div", { class: "row" }, E("label", {}, "Seed ", input),
      E("button", { class: "primary", onclick: go }, "Start")),
  ];
}

// --- 1. file boundaries -------------------------------------------------------------------

function viewBoundaries() {
  const s = App.state;
  const locked = s.boundaries_locked;
  const rows = s.boundaries.map((b) => {
    const f = s.files[b.index];
    const act = (kind, label, disabled) => E("button", {
      disabled, class: App.ui.boundary && App.ui.boundary.file === b.file && App.ui.boundary.kind === kind ? "active" : "",
      onclick: () => chooseBoundary(b.file, kind) }, label);
    return E("tr", {},
      E("td", {}, E("div", { class: "mono" }, b.file), E("div", { class: "muted small" }, f.section_title || "")),
      E("td", { class: "mono" }, Lib.fmt(f.duration_ms, 0)),
      E("td", { class: b.first ? "done" : "" }, describe(b.first)),
      E("td", { class: b.last ? "done" : "" }, describe(b.last)),
      E("td", { class: b.middle ? "done" : "" }, b.needs_middle ? describe(b.middle) : E("span", { class: "muted small" }, "not needed")),
      E("td", {},
        act("file_first", "First", locked || b.no_book_text),
        act("file_last", "Last", locked || b.no_book_text),
        b.needs_middle ? act("file_middle", "Middle", b.middle_sentence === null) : null,
        E("button", { disabled: locked, title: STATUS_HELP.no_book_text,
          onclick: () => noBookText(b.file) }, "No book text")));
  });
  const out = [
    E("h2", {}, "1. File boundaries"),
    E("p", {}, "For each audio file, find the first and the last sentence of the book that is read in it, " +
      "and mark when its first word begins. A file longer than 10 minutes also gets one sentence from its " +
      "middle, which the tool chooses once the first and last are saved. A file with only a LibriVox notice " +
      "and no book text: press “No book text”."),
    E("table", { class: "files" },
      E("thead", {}, E("tr", {}, ["File", "Length", "First", "Last", "Middle", ""].map((h) => E("th", {}, h)))),
      E("tbody", {}, rows)),
  ];
  if (App.ui.boundary) out.push(boundaryWork());
  if (locked) {
    out.push(E("p", { class: "muted" }, "The first and last sentences are fixed now: the main list was drawn from them."));
  } else if (s.boundaries_done) {
    out.push(E("div", { class: "panel" },
      E("p", { class: "okay" }, "Every file is done."),
      E("p", {}, "Next, the tool draws the main list from the text between these boundaries. After that " +
        "the boundaries can no longer be changed, so check the table first."),
      E("button", { class: "primary", onclick: async () => {
        if (await post("begin-main")) { App.view = "main"; App.loadedKey = null; render(); }
      } }, "Make the main list")));
  } else {
    out.push(E("p", { class: "muted small" }, "Choose a file and what to mark with the buttons in the table."));
  }
  return out;
}

function boundaryEntry(file) {
  return App.state.boundaries.find((b) => b.file === file);
}

async function chooseBoundary(file, kind) {
  const b = boundaryEntry(file);
  const key = kind === "file_first" ? "first" : kind === "file_last" ? "last" : "middle";
  const previous = b[key];
  const chosen = kind === "file_middle" ? b.middle_sentence : (previous ? previous.sentence : null);
  App.ui.boundary = { file, kind, chosen, query: "" };
  let startMs = 0;
  if (previous && previous.time_ms !== null) startMs = previous.time_ms;
  else if (kind === "file_middle") startMs = await estimate(b.middle_sentence, file);
  App.loadedKey = null;
  present(`b:${file}:${kind}`, file, startMs, previous ? previous.time_ms : null);
  render();
}

function boundarySuggestions(file, kind) {
  const s = App.state;
  const i = s.boundaries.findIndex((b) => b.file === file);
  const out = [];
  if (kind === "file_first") {
    for (let j = i - 1; j >= 0; j--) {
      const last = s.boundaries[j].last;
      if (last && last.sentence !== null) {
        if (last.sentence + 1 < App.edition.sentences.length) out.push(["after the previous file's last", last.sentence + 1]);
        break;
      }
    }
    if (!out.length && i === 0) out.push(["start of the text", 0]);
  } else if (kind === "file_last") {
    for (let j = i + 1; j < s.boundaries.length; j++) {
      const first = s.boundaries[j].first;
      if (first && first.sentence !== null) {
        if (first.sentence > 0) out.push(["before the next file's first", first.sentence - 1]);
        break;
      }
    }
    if (!out.length && i === s.boundaries.length - 1) out.push(["end of the text", App.edition.sentences.length - 1]);
  }
  return out;
}

function boundaryWork() {
  const ui = App.ui.boundary;
  const b = boundaryEntry(ui.file);
  const head = E("h2", {}, `${ui.file}: the ${KIND_LABELS[ui.kind]}`);
  if (ui.kind === "file_middle") {
    const id = b.middle_sentence;
    return E("div", { class: "panel" }, head,
      E("p", {}, "The tool chose this sentence because it sits half way through this file's text. " +
        "Find it by ear and mark where its first word begins."),
      contextView(id),
      answerButtons(["marked", "not_read_aloud", "cannot_tell", "not_found"], () => true, async (status, time) => {
        if (await send({ kind: "file_middle", file: ui.file, sentence: id, status, time_ms: time })) {
          advanceBoundary(ui.file, ui.kind);
        }
      }));
  }
  const first = ui.kind === "file_first";
  return E("div", { class: "panel" }, head,
    E("p", {}, first
      ? "Listen from the start of the file (skip the LibriVox notice), find the first sentence of the book " +
        "you hear, search for it below and choose it. Then mark where its first word begins."
      : "Go to the end of the file, find the last sentence of the book you hear (before any closing notice), " +
        "search for it below and choose it. Then mark where its first word begins."),
    first ? null : E("div", { class: "row" }, E("button", {
      onclick: () => App.player.seek(App.player.durationMs() - 60000) }, "Go to the last minute of the file")),
    picker(ui, boundarySuggestions(ui.file, ui.kind), () => render()),
    answerButtons(["marked", "cannot_tell"], () => ui.chosen !== null, async (status, time) => {
      const answer = { kind: ui.kind, file: ui.file, sentence: ui.chosen, status, time_ms: time };
      if (status === "cannot_tell" && ui.chosen === null) {
        Lib.toast("Choose the sentence you could not place.", true);
        return;
      }
      if (await send(answer)) advanceBoundary(ui.file, ui.kind);
    }));
}

function advanceBoundary(file, kind) {
  const b = boundaryEntry(file);
  if (kind === "file_first") return chooseBoundary(file, "file_last");
  if (kind === "file_last" && b.needs_middle && b.middle_sentence !== null && !b.middle) {
    return chooseBoundary(file, "file_middle");
  }
  const next = App.state.boundaries.find((x) => !x.done);
  if (next) {
    const k = !next.first ? "file_first" : !next.last ? "file_last" : "file_middle";
    return chooseBoundary(next.file, k);
  }
  App.ui.boundary = null;
  render();
}

async function noBookText(file) {
  if (!confirm(`${file} holds no text of the book at all (only a notice)?`)) return;
  App.shownAt = performance.now();
  if (await send({ kind: "file_first", file, sentence: null, status: "no_book_text", time_ms: null }) &&
      await send({ kind: "file_last", file, sentence: null, status: "no_book_text", time_ms: null })) {
    if (App.ui.boundary && App.ui.boundary.file === file) App.ui.boundary = null;
    advanceBoundary(file, "no_book_text");
  }
}

// --- 2. the main list ------------------------------------------------------------------------

function viewMain() {
  const s = App.state;
  const m = s.main;
  const out = [E("h2", {}, "2. Main list")];
  if (!m.made) {
    out.push(E("p", {}, "The tool will now draw, with the seed, a random order of the sentences between " +
      "the file boundaries. You go down that list until 30 have a marked start."),
    E("button", { class: "primary", onclick: async () => { if (await post("begin-main")) render(); } },
      "Make the main list"));
    return out;
  }
  out.push(E("p", {}, "These sentences were picked at random. Find each one by ear and mark where its first " +
    "word begins. If you cannot, say why: that is recorded too. Do not pass over a sentence just because it " +
    "is hard; say “Cannot tell” only when you really cannot."),
  E("p", { class: "progress" }, E("b", {}, `${m.marked}`), ` of ${m.needed} marked · `,
    E("b", {}, `${m.passed}`), " passed over",
    m.position !== null ? ` · this is number ${m.position + 1} of the list` : ""));
  const review = App.ui.mainReview;
  if (review !== null) {
    out.push(mainQuestion(review.sentence, review.file, review.start_ms, review.mark, true));
  } else if (m.current) {
    out.push(mainQuestion(m.current.sentence, m.current.file, m.current.start_ms, null, false));
  } else {
    out.push(E("div", { class: "panel" },
      m.exhausted
        ? E("p", { class: "warn" }, "The list ran out before 30 sentences were marked. By the plan's rule " +
          "(proposal, section 11) the measurement for this work is then not valid.")
        : E("p", { class: "okay" }, "30 sentences are marked. The main list is done."),
      E("button", { class: "primary", onclick: () => { App.view = "passage"; App.loadedKey = null; render(); } },
        "Go on to the passage")));
  }
  if (m.history && m.history.length) {
    out.push(E("h3", {}, "Your earlier answers (newest first)"),
      E("div", { class: "list" }, m.history.slice().reverse().slice(0, 12).map((h) => E("div", { class: "item" },
        E("span", { class: "when" }, h.status === "marked" ? Lib.fmt(h.time_ms, 2) : STATUS_LABELS[h.status]),
        E("span", {}, E("span", { class: "id" }, `#${h.sentence}`), text(h.sentence).slice(0, 90), " ",
          E("button", { class: "small", onclick: async () => {
            const startMs = h.time_ms !== null ? h.time_ms : await estimate(h.sentence, h.file);
            App.ui.mainReview = { sentence: h.sentence, file: h.file, start_ms: startMs, mark: h.time_ms };
            App.loadedKey = null;
            render();
          } }, "Change"))))));
  }
  return out;
}

function mainQuestion(sentence, file, startMs, mark, isReview) {
  present(`main:${sentence}`, file, startMs, mark);
  return E("div", { class: "panel" },
    isReview ? E("p", { class: "warn" }, "You are changing an earlier answer. ",
      E("button", { onclick: () => { App.ui.mainReview = null; App.loadedKey = null; render(); } }, "Back to the list")) : null,
    contextView(sentence),
    E("p", { class: "small muted" }, `Starting point: ${Lib.fmt(startMs)} in ${file}, from where the sentence sits in the text. ` +
      "It can be off by a fair way. Press S to come back to it."),
    answerButtons(["marked", "not_read_aloud", "cannot_tell", "not_found"], () => true, async (status, time) => {
      const answer = { kind: "main", file: App.player.file.name, sentence, status, time_ms: time };
      if (await send(answer)) {
        App.ui.mainReview = null;
        render();
      }
    }));
}

// --- 3. the passage ----------------------------------------------------------------------------

function viewPassage() {
  const s = App.state;
  const p = s.passage;
  const out = [E("h2", {}, "3. Passage")];
  if (!p) {
    out.push(E("p", {}, "The tool will now choose, with the seed, five continuous minutes of one audio file. " +
      "You mark the start of every sentence in it."),
    E("button", { class: "primary", onclick: async () => {
      if (await post("begin-passage")) { App.loadedKey = null; render(); }
    } }, "Choose the passage"));
    return out;
  }
  App.player.bounds = { start_ms: p.start_ms, end_ms: p.end_ms };
  present("passage", p.file, p.start_ms);
  const ui = App.ui.passage;
  const answers = p.answers || {};
  if (ui.selected === null || !p.sentences.includes(ui.selected)) {
    const from = p.start_sentence ?? p.sentences[0];
    ui.selected = p.sentences.find((id) => id >= from && !answers[id]) ?? from;
  }
  out.push(E("p", {}, `${p.file}, from ${Lib.fmt(p.start_ms)} to ${Lib.fmt(p.end_ms)} (shaded outside on the waveform).`),
    E("p", {}, "Mark the start of every sentence you hear in these five minutes, in order. Begin with the " +
      "sentence being read at the start of the passage, even if it began a little earlier. The list shows the " +
      "sentences that are probably here; choose one by clicking it, or it moves on by itself after each save."),
    E("p", {}, "Also mark every stretch where no sentence should be lit up: a long pause, or the reader " +
      "talking about something that is not in the book. Press N where it begins and N again where it ends."));
  const list = E("div", { class: "list" }, p.sentences.map((id) => {
    const a = answers[id];
    return E("div", { class: "item" + (id === ui.selected ? " chosen" : ""), id: `p-${id}`,
      onclick: () => { ui.selected = id; render(); } },
      E("span", { class: "when" }, a ? (a.status === "marked" ? Lib.fmt(a.time_ms, 2) : STATUS_LABELS[a.status]) : ""),
      E("span", {}, E("span", { class: "id" }, `#${id}`), text(id)));
  }));
  out.push(list);
  if (!p.done) {
    out.push(E("div", { class: "row" }, E("b", {}, `Selected: #${ui.selected}`)),
      answerButtons(["marked", "not_read_aloud", "cannot_tell"], () => ui.selected !== null, async (status, time) => {
        const id = ui.selected;
        if (await send({ kind: "passage", file: p.file, sentence: id, status, time_ms: time })) {
          const k = p.sentences.indexOf(id);
          if (k + 1 < p.sentences.length) ui.selected = p.sentences[k + 1];
          App.player.clearMark();
          App.shownAt = performance.now();
          render();
        }
      }));
  }
  // stretches with nothing to highlight
  App.player.extraLines = ui.pendingStart !== null ? [{ ms: ui.pendingStart, label: "stretch starts" }] : [];
  App.keyN = p.done ? null : async () => {
    const here = App.player.positionMs();
    if (ui.pendingStart === null) {
      ui.pendingStart = here;
      Lib.toast(`Stretch starts at ${Lib.fmt(here, 2)}. Press N again where it ends.`);
      render();
      return;
    }
    if (here <= ui.pendingStart) { Lib.toast("The end must be after the start.", true); return; }
    const startMs = ui.pendingStart;
    if (await send({ kind: "no_highlight", file: p.file, status: "marked", time_ms: startMs, end_ms: here })) {
      ui.pendingStart = null;
      render();
    }
  };
  out.push(E("h3", {}, "Stretches with nothing to highlight"),
    (p.no_highlight || []).length
      ? E("ul", {}, p.no_highlight.map((n) => E("li", { class: "mono" }, `${Lib.fmt(n.time_ms, 2)} to ${Lib.fmt(n.end_ms, 2)}`)))
      : E("p", { class: "muted small" }, "None yet."),
    p.done ? null : E("div", { class: "row" },
      ui.pendingStart === null
        ? E("button", { onclick: () => App.keyN() }, "A stretch starts at the play position (N)")
        : [E("span", {}, `Started at ${Lib.fmt(ui.pendingStart, 2)}. `),
           E("button", { onclick: () => App.keyN() }, "It ends at the play position (N)"),
           E("button", { onclick: () => { ui.pendingStart = null; render(); } }, "Cancel")]));
  if (p.done) {
    out.push(E("p", { class: "okay" }, "The passage is finished."),
      E("button", { class: "primary", onclick: () => { App.view = "repeats"; App.loadedKey = null; render(); } },
        "Go on to the repeats"));
  } else {
    out.push(E("div", { class: "panel" },
      E("p", {}, "When every sentence of the five minutes has its answer, and every stretch is marked:"),
      E("button", { onclick: async () => {
        if (!confirm("Is the passage finished? You can still change answers afterwards until the repeats begin.")) return;
        if (await post("finish-passage")) render();
      } }, "The passage is finished")));
  }
  setTimeout(() => {
    const row = document.getElementById(`p-${ui.selected}`);
    if (row) row.scrollIntoView({ block: "nearest" });
  }, 0);
  return out;
}

// --- 4. repeats ------------------------------------------------------------------------------

function viewRepeats() {
  const s = App.state;
  const r = s.repeats;
  const out = [E("h2", {}, "4. Repeats")];
  if (!r.started) {
    const when = r.available_at ? new Date(r.available_at).toLocaleString() : "";
    out.push(E("p", {}, "A tenth of your answers, picked with the seed, are asked again in random order, without " +
      "showing your first answer. This checks that the labelling can be repeated. It is meant for a week " +
      "after your last answer, so that you do not remember them."),
    r.wait_over ? E("p", { class: "okay" }, "The week has passed. You can begin.")
      : E("p", { class: "warn" }, `Meant to begin on ${when} or later.`),
    E("div", { class: "row" },
      E("button", { class: "primary", disabled: !r.wait_over, onclick: async () => {
        if (await post("begin-repeats")) { App.loadedKey = null; render(); }
      } }, "Begin the repeats"),
      r.wait_over ? null : E("button", { onclick: async () => {
        if (!confirm("Begin before the week is over? It will be recorded in the labels that the repeats were early.")) return;
        if (await post("begin-repeats", { force: true })) { App.loadedKey = null; render(); }
      } }, "Begin now anyway (recorded as early)")),
    E("p", { class: "muted small" }, "Once the repeats begin, your earlier answers are hidden and can no longer be changed."));
    return out;
  }
  out.push(E("p", { class: "progress" }, E("b", {}, `${r.answered}`), ` of ${r.total} answered`,
    r.early ? E("span", { class: "warn small" }, " (begun before the week was over)") : ""));
  const q = r.current;
  if (!q) {
    out.push(E("p", { class: "okay" }, `All repeats are answered. Labelling of this recording is complete; ` +
      `everything is in labels/${App.id}.json.`));
    return out;
  }
  const rui = App.ui.repeat;
  if (rui.index !== q.index) { rui.index = q.index; rui.chosen = null; rui.query = ""; }
  present(`repeat:${q.index}`, q.file, q.start_ms);
  const done = async (answer) => {
    answer.repeat_of = q.index;
    if (await send(answer)) { App.loadedKey = null; render(); }
  };
  if (q.kind === "file_first" || q.kind === "file_last") {
    out.push(E("div", { class: "panel" },
      E("h2", {}, `${q.file}: the ${KIND_LABELS[q.kind]}`),
      E("p", {}, "Which sentence is it, and where does its first word begin? Search for it, choose it, and mark it. " +
        "If the file holds no book text, say so."),
      picker(rui, [], () => render()),
      answerButtons(["marked", "cannot_tell", "no_book_text"], () => rui.chosen !== null, (status, time) => {
        if (status === "cannot_tell" && rui.chosen === null) { Lib.toast("Choose the sentence first.", true); return; }
        done({ kind: q.kind, file: q.file, sentence: status === "no_book_text" ? null : rui.chosen,
               status, time_ms: time });
      })));
  } else {
    const statuses = q.kind === "passage" ? ["marked", "not_read_aloud", "cannot_tell"]
      : ["marked", "not_read_aloud", "cannot_tell", "not_found"];
    out.push(E("div", { class: "panel" },
      E("h2", {}, `In ${q.file}: ${KIND_LABELS[q.kind]}`),
      E("p", {}, "Mark where the first word of this sentence begins."),
      contextView(q.sentence),
      E("p", { class: "small muted" }, `Starting point: ${Lib.fmt(q.start_ms)}, from where the sentence sits in the text.`),
      answerButtons(statuses, () => true, (status, time) =>
        done({ kind: q.kind, file: q.file, sentence: q.sentence, status, time_ms: time }))));
  }
  return out;
}

// --- the list of recordings ------------------------------------------------------------------

async function renderHome() {
  const app = document.getElementById("app");
  let listing;
  try {
    listing = await Lib.api("/api/label");
  } catch (error) {
    app.replaceChildren(E("p", { class: "error" }, error.message));
    return;
  }
  const stageNames = { start: "not started", boundaries: "1. file boundaries", main: "2. main list",
    passage: "3. passage", repeats: "4. repeats", finished: "finished" };
  app.replaceChildren(
    E("div", { class: "panel" },
      E("h2", {}, "Choose a recording to label"),
      E("p", {}, "You will listen and mark where sentences begin. What you mark becomes the answer key that " +
        "the computer's timings are scored against."),
      listing.recordings.length ? E("table", {},
        E("thead", {}, E("tr", {}, ["Recording", "Title", "Where you are"].map((h) => E("th", {}, h)))),
        E("tbody", {}, listing.recordings.map((r) => E("tr", {},
          E("td", { class: "mono" }, r.edition
            ? E("a", { href: `/label/?id=${encodeURIComponent(r.librivox_id)}` }, String(r.librivox_id))
            : String(r.librivox_id)),
          E("td", {}, r.title),
          E("td", { class: r.error ? "error small" : "" }, r.error || stageNames[r.stage] || "")))))
        : E("p", { class: "muted" }, `No recordings in ${listing.data_dir}. Fetch one first, or start the ` +
          "server with --demo to try the tool on an invented recording.")));
}

start();
