// Draft and approval are separate operations. No network lookups until Generate is pressed.
"use strict";
const $ = id => document.getElementById(id);
const E = Lib.el;
const id = Lib.param("id");
const kind = Lib.param("timing") ? "timing" : Lib.param("preview") ? "preview" : "pack";
const name = Lib.param(kind) || (id + ".edition-pack.json");
const api = "/api/highlights/" + [id, kind, name].map(encodeURIComponent).join("/");
let state, busy = false;

function message(text, error = false) {
  $("status").className = error ? "error" : "okay";
  $("status").textContent = text;
}

function selected() {
  return [...$("rows").querySelectorAll("input:checked")].map(el => Number(el.value));
}

function update() {
  const ids = selected();
  const changed = state.updated || JSON.stringify(ids) !== JSON.stringify(state.selected);
  $("count").textContent = ids.length + " selected" + (changed ? " · Unsaved" : "");
  $("save").disabled = busy || !changed;
  $("export").hidden = !state.can_export || changed || busy;
  document.querySelector("fieldset").disabled = busy;
  $("ai").disabled = !state.model;
  for (const el of $("rows").querySelectorAll("input")) el.disabled = busy;
}

function render(data) {
  state = data;
  $("editor").hidden = false;
  $("title").textContent = data.title || "Recording " + id;
  $("source").textContent = id + " · " + kind + " · " + name;
  $("provider").textContent = data.model
    ? data.model + " receives the timed book text in " + data.requests + " requests. " +
      (data.model.startsWith("OpenAI") ? "API charges may apply." : "Runs locally.")
    : "Optional. Set LIBRETTO_OLLAMA_MODEL or OPENAI_API_KEY before starting the tool.";
  $("warnings").replaceChildren(...data.warnings.map(w => E("p", {}, w)));
  $("pages").replaceChildren(...data.pages.filter(url => /^https:\/\/en\.wiki(quote|pedia)\.org\//.test(url))
    .map(url => E("a", {href: url, target: "_blank", rel: "noreferrer"}, new URL(url).hostname + " ↗ ")));
  $("rows").replaceChildren(...data.items.map((item, i) => {
    const label = item.sources.map(s => ({wikiquote:"Wikiquote", wikipedia:"Wikipedia",
      manual:"Pasted quote", ai:"AI selection"})[s]).join(" · ");
    const score = item.significance === undefined ? "" : " · AI significance " + item.significance.toFixed(2) + "/1";
    const location = "Part " + item.part + " · " + Lib.fmt(item.start_ms) + "–" + Lib.fmt(item.end_ms) +
      " · #" + item.start_sentence + (item.end_sentence !== item.start_sentence ? "–" + item.end_sentence : "");
    return E("div", {class:"panel"}, E("label", {},
      E("input", {type:"checkbox", value:String(i), checked:data.selected.includes(i), onchange:update}),
      E("strong", {}, label + score),
      E("span", {class:"passage"}, item.text), E("span", {class:"small muted"}, location)),
      item.before || item.after ? E("details", {},
        E("summary", {}, "Read in context"),
        item.before, " ", E("strong", {}, item.text), " ", item.after) : null);
  }));
  if (!data.items.length) $("rows").append(E("p", {class:"panel"}, "No suggestions yet. Choose sources and generate a draft."));
  $("export").href = api + "/export";
  $("hint").textContent = data.can_export
    ? "Download a new copy with saved selections. The original pack stays unchanged."
    : "The next pack build includes saved highlights automatically.";
  update();
}

async function run(action, body) {
  if (busy) return;
  busy = true;
  update();
  message(action === "save" ? "Saving…" : "Matching passages… You can leave this tab open while processing.");
  try {
    render(await Lib.api(api + "/" + action, {...body, revision:state.revision}));
    message(action === "save" ? "Selection saved." : "Draft ready. Review the passages and save your selection.");
  } catch (error) {
    message(error.message, true);
  } finally {
    busy = false;
    update();
    $("status").scrollIntoView({block:"nearest"});
  }
}

$("save").onclick = () => {
  const ids = selected();
  if (!ids.length && !confirm("Remove all saved highlights for this recording?")) return;
  run("save", {selected:ids});
};
document.querySelector("form").onsubmit = event => {
  event.preventDefault();
  if (!$("save").disabled && !confirm("Discard unsaved changes and generate a new draft?")) return;
  const body = {quotes:$("quotes").value, ai:$("ai").checked};
  for (const source of ["wikiquote", "wikipedia"]) {
    if ($("use-" + source).checked) body[source] = $(source).value.trim();
  }
  run("generate", body);
};

async function openEditor() {
  if (!id) {
    const {inputs} = await Lib.api("/api/highlights");
    message(inputs.length ? "Choose a timing file or edition pack." : "Prepare a recording first.");
    for (const row of inputs) {
      const query = new URLSearchParams({id:row.id, [row.kind]:row.name});
      $("list").append(E("p", {class:"panel"}, E("a", {href:"?" + query},
        (row.title ? row.title + " · " : "") + row.id + " · " + row.kind + " · " + row.name)));
    }
    return;
  }
  const data = await Lib.api(api);
  for (const site of ["wikiquote", "wikipedia"]) $(site).value = data.title;
  render(data);
  message("Optional step · Only saved selections go into the edition.");
}
openEditor().catch(error => message(error.message, true));
