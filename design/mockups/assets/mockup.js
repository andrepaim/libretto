/* Libretto mockups: theme, text size, one frame alone, and stepping through a walk-through.
   No network, no storage. Parameters: ?theme=light|dark  ?text=200  ?solo=<frame id>  ?step=<n> */
(function () {
  "use strict";
  var root = document.documentElement;
  var params = new URLSearchParams(window.location.search);

  function systemTheme() {
    try { return window.matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light"; } catch (e) { return "light"; }
  }
  var theme = params.get("theme");
  root.dataset.theme = theme === "dark" || theme === "light" ? theme : systemTheme();
  if (params.get("text") === "200") root.dataset.text = "200";
  if (params.get("solo")) root.classList.add("solo");

  function remember(key, value) {
    if (value === null) params.delete(key); else params.set(key, value);
    try { window.history.replaceState(null, "", "?" + params.toString() + window.location.hash); } catch (e) { /* file: URLs may refuse */ }
  }

  function pressed() {
    document.querySelectorAll("[data-set-theme]").forEach(function (b) {
      b.setAttribute("aria-pressed", String(b.dataset.setTheme === root.dataset.theme));
    });
    document.querySelectorAll("[data-set-text]").forEach(function (b) {
      b.setAttribute("aria-pressed", String(b.dataset.setText === (root.dataset.text || "100")));
    });
  }

  document.addEventListener("DOMContentLoaded", function () {
    var solo = params.get("solo");
    if (solo) {
      var target = document.getElementById(solo);
      if (target) {
        target.classList.add("solo-on");
        var step = target.closest(".step");
        if (step) step.classList.add("solo-on");
      }
    }

    var wt = document.querySelector(".wt");
    var steps = wt ? Array.prototype.slice.call(wt.querySelectorAll(".step")) : [];
    var current = 0;
    var count = document.querySelector(".wt-bar .count");
    function show(i) {
      current = Math.max(0, Math.min(steps.length - 1, i));
      steps.forEach(function (s, n) { s.classList.toggle("current", n === current); });
      if (count) count.textContent = (current + 1) + " of " + steps.length;
    }
    function oneAtATime(on) {
      if (!wt) return;
      wt.classList.toggle("one", on);
      document.querySelectorAll("[data-mode]").forEach(function (b) {
        b.setAttribute("aria-pressed", String((b.dataset.mode === "one") === on));
      });
      if (on) show(current);
    }
    if (wt) {
      var start = parseInt(params.get("step") || "", 10);
      if (start > 0) current = start - 1;
      oneAtATime(start > 0 || window.innerWidth < 760);
      show(current);
    }

    document.addEventListener("click", function (ev) {
      var b = ev.target.closest("[data-set-theme],[data-set-text],[data-go],[data-mode]");
      if (!b) return;
      if (b.dataset.setTheme) { root.dataset.theme = b.dataset.setTheme; remember("theme", b.dataset.setTheme); }
      if (b.dataset.setText) {
        if (b.dataset.setText === "200") root.dataset.text = "200"; else delete root.dataset.text;
        remember("text", b.dataset.setText === "200" ? "200" : null);
      }
      if (b.dataset.go) { oneAtATime(true); show(current + (b.dataset.go === "next" ? 1 : -1)); remember("step", String(current + 1)); }
      if (b.dataset.mode) oneAtATime(b.dataset.mode === "one");
      pressed();
    });
    document.addEventListener("keydown", function (ev) {
      if (!wt || !wt.classList.contains("one")) return;
      if (ev.key === "ArrowRight") { show(current + 1); remember("step", String(current + 1)); }
      if (ev.key === "ArrowLeft") { show(current - 1); remember("step", String(current + 1)); }
    });
    pressed();
  });
})();
