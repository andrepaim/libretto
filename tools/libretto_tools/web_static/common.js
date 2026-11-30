// Small helpers shared by the labelling tool and the preview. Plain JavaScript, no libraries.
"use strict";

const Lib = (() => {
  async function api(path, body) {
    const options = body === undefined ? {} : {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
    };
    const response = await fetch(path, options);
    let data = null;
    try { data = await response.json(); } catch (e) { data = null; }
    if (!response.ok) {
      throw new Error((data && data.error) || `the server answered ${response.status}`);
    }
    return data;
  }

  // 754321 -> "12:34.3"; with hours "1:02:34.3". digits: decimals of a second.
  function fmt(ms, digits = 1) {
    if (ms === null || ms === undefined || Number.isNaN(ms)) return "–";
    const negative = ms < 0;
    const unit = Math.pow(10, 3 - digits);
    ms = Math.round(Math.abs(ms) / unit) * unit;
    const h = Math.floor(ms / 3600000);
    const m = Math.floor((ms % 3600000) / 60000);
    const s = ((ms % 60000) / 1000).toFixed(digits);
    const ss = (Number(s) < 10 ? "0" : "") + s;
    const body = h ? `${h}:${String(m).padStart(2, "0")}:${ss}` : `${m}:${ss}`;
    return (negative ? "−" : "") + body;
  }

  // el("p", {class: "x", onclick: f}, "text", child, ...)
  function el(tag, attrs, ...children) {
    const node = document.createElement(tag);
    for (const [key, value] of Object.entries(attrs || {})) {
      if (value === null || value === undefined || value === false) continue;
      if (key.startsWith("on")) node.addEventListener(key.slice(2), value);
      else if (key === "class") node.className = value;
      else if (key === "text") node.textContent = value;
      else node.setAttribute(key, value === true ? "" : value);
    }
    for (const child of children.flat()) {
      if (child === null || child === undefined || child === false) continue;
      node.append(child instanceof Node ? child : document.createTextNode(String(child)));
    }
    return node;
  }

  // Edition offsets are UTF-16 code units, which is exactly what JavaScript strings index.
  function sentenceText(edition, id) {
    const s = edition.sentences[id];
    return s ? edition.text.slice(s.start ?? s[0], s.end ?? s[1]) : "";
  }

  // For searching: lower case, accents dropped, curly quotes made straight, spaces collapsed.
  function fold(text) {
    return text.normalize("NFKD").replace(/[̀-ͯ]/g, "")
      .replace(/[‘’ʼ]/g, "'").replace(/[“”]/g, '"')
      .replace(/\s+/g, " ").toLowerCase();
  }

  let toastTimer = null;
  function toast(message, isError) {
    let node = document.getElementById("toast");
    if (!node) {
      node = el("div", { id: "toast", class: "toast", role: "status" });
      document.body.append(node);
    }
    node.textContent = message;
    node.className = "toast" + (isError ? " error" : "");
    node.classList.remove("hidden");
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => node.classList.add("hidden"), isError ? 6000 : 2200);
  }

  function typingInField(event) {
    const t = event.target;
    return t && (t.tagName === "INPUT" || t.tagName === "TEXTAREA" || t.tagName === "SELECT" ||
      t.isContentEditable);
  }

  function param(name) {
    return new URLSearchParams(location.search).get(name);
  }

  return { api, fmt, el, sentenceText, fold, toast, typingInField, param };
})();
