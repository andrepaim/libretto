// The labelling tool's player: one audio element, a waveform of the seconds around the play
// position, a mark, and keyboard shortcuts. It knows nothing about sentences.
"use strict";

class Player {
  constructor(root, recordingId, files) {
    this.root = root;
    this.recordingId = recordingId;
    this.files = files;
    this.file = null;
    this.mark = null;
    this.startPoint = null;   // where the current question said to start
    this.bounds = null;       // {start_ms, end_ms} shaded on the waveform (the passage)
    this.extraLines = [];     // [{ms, label}] drawn on the waveform (e.g. a stretch start)
    this.windowMs = 5000;
    this.pendingSeek = null;
    this.excerpts = new Map();
    this.lastDraw = "";
    this.onFileChange = null;
    this.audio = new Audio();
    this.audio.preload = "auto";
    this.audio.preservesPitch = true;
    this.build();
    this.audio.addEventListener("loadedmetadata", () => {
      if (this.pendingSeek !== null) {
        this.audio.currentTime = this.pendingSeek / 1000;
        this.pendingSeek = null;
      }
      this.update();
    });
    for (const name of ["play", "pause", "seeked", "ratechange", "timeupdate", "ended"]) {
      this.audio.addEventListener(name, () => this.update());
    }
    this.audio.addEventListener("error", () => {
      this.status.textContent = "This audio file could not be played. Is it in the data directory?";
      this.status.className = "error small";
    });
    const loop = () => { this.draw(); requestAnimationFrame(loop); };
    requestAnimationFrame(loop);
  }

  build() {
    const E = Lib.el;
    this.fileSelect = E("select", { "aria-label": "Audio file", onchange: () => {
      const file = this.files.find((f) => f.name === this.fileSelect.value);
      this.load(file, 0);
      if (this.onFileChange) this.onFileChange(file);
    } }, this.files.map((f, i) => E("option", { value: f.name },
      `File ${i + 1}${f.section_title ? ` (${f.section_title})` : ""}, ${Lib.fmt(f.duration_ms, 0)}`)));
    this.timeLabel = E("span", { class: "mono time" });
    this.playButton = E("button", { class: "primary", title: "Play or pause (Space)",
      onclick: () => this.toggle() }, "Play");
    const B = (label, title, action) => E("button", { title, onclick: action }, label);
    this.speedButtons = [1, 0.75, 0.5].map((rate, i) => E("button", {
      title: `Speed ${rate} (${i + 1})`, onclick: () => this.setRate(rate) },
      rate === 1 ? "1×" : rate === 0.75 ? "¾×" : "½×"));
    this.canvas = E("canvas", { class: "wave", height: "120",
      title: "Click to move the play position here" });
    this.canvas.addEventListener("click", (event) => {
      const box = this.canvas.getBoundingClientRect();
      const fraction = (event.clientX - box.left) / box.width;
      this.seek(this.positionMs() + (fraction - 0.5) * this.windowMs);
    });
    this.markLabel = E("span", { class: "mono" });
    this.status = E("p", { class: "muted small" });
    this.root.append(
      E("div", { class: "row" }, this.fileSelect, this.timeLabel),
      E("div", { class: "row" },
        B("−5 s", "Back 5 seconds (Shift+←)", () => this.jump(-5000)),
        B("−1 s", "Back 1 second (←)", () => this.jump(-1000)),
        B("−50 ms", "Back 50 milliseconds (,)", () => this.jump(-50)),
        this.playButton,
        B("+50 ms", "Forward 50 milliseconds (.)", () => this.jump(50)),
        B("+1 s", "Forward 1 second (→)", () => this.jump(1000)),
        B("+5 s", "Forward 5 seconds (Shift+→)", () => this.jump(5000)),
        E("span", { class: "gap" }), ...this.speedButtons),
      this.canvas,
      E("div", { class: "row" },
        E("button", { class: "primary", title: "Mark here (M)", onclick: () => this.setMark() },
          "Mark here"),
        E("span", {}, "Mark: "), this.markLabel,
        B("‹", "Move the mark 50 ms earlier (Shift+,)", () => this.moveMark(-50)),
        B("›", "Move the mark 50 ms later (Shift+.)", () => this.moveMark(50)),
        B("Replay from the mark", "Play from the mark (R)", () => this.replay(0)),
        B("…from 2 s before", "Play from 2 seconds before the mark (Shift+R)",
          () => this.replay(-2000)),
        B("Back to the starting point", "Where this sentence should be, from the text (S)",
          () => this.goToStart())),
      this.status);
  }

  // While a file is still loading, the position is where it will start, not the element's 0.
  positionMs() {
    if (this.pendingSeek !== null) return Math.round(this.pendingSeek);
    return Math.round(this.audio.currentTime * 1000);
  }

  durationMs() {
    return this.file ? this.file.duration_ms : 0;
  }

  load(file, startMs) {
    if (!file) return;
    const same = this.file && this.file.name === file.name;
    this.file = file;
    this.fileSelect.value = file.name;
    this.startPoint = startMs;
    this.status.textContent = "";
    if (same && this.audio.readyState >= 1) {
      this.seek(startMs);
    } else {
      this.pendingSeek = startMs;
      this.audio.src = file.url;
      this.audio.load();
    }
    this.update();
  }

  seek(ms) {
    if (!this.file) return;
    const clamped = Math.max(0, Math.min(this.durationMs(), Math.round(ms)));
    if (this.audio.readyState >= 1) this.audio.currentTime = clamped / 1000;
    else this.pendingSeek = clamped;
    this.update();
  }

  jump(delta) { this.seek(this.positionMs() + delta); }

  toggle() {
    if (!this.file) return;
    if (this.audio.paused) this.audio.play().catch((e) => Lib.toast("Cannot play: " + e.message, true));
    else this.audio.pause();
  }

  pause() { this.audio.pause(); }

  setRate(rate) {
    this.audio.playbackRate = rate;
    this.audio.defaultPlaybackRate = rate;
    this.update();
  }

  setMark(ms) {
    this.mark = Math.max(0, Math.min(this.durationMs(), Math.round(ms ?? this.positionMs())));
    this.update();
  }

  clearMark() { this.mark = null; this.update(); }

  moveMark(delta) {
    if (this.mark === null) return;
    this.setMark(this.mark + delta);
  }

  replay(offset) {
    if (this.mark === null) { Lib.toast("Set a mark first (M)."); return; }
    this.seek(this.mark + offset);
    this.audio.play().catch(() => {});
  }

  goToStart() {
    if (this.startPoint === null || this.startPoint === undefined) return;
    this.seek(this.startPoint);
  }

  update() {
    this.playButton.textContent = this.audio.paused ? "Play" : "Pause";
    this.timeLabel.textContent = this.file
      ? `${Lib.fmt(this.positionMs(), 2)} of ${Lib.fmt(this.durationMs(), 0)}` +
        (this.audio.readyState < 1 ? " (loading the file…)" : "") : "";
    this.markLabel.textContent = this.mark === null ? "none" : Lib.fmt(this.mark, 3);
    const rate = this.audio.playbackRate;
    [1, 0.75, 0.5].forEach((r, i) => this.speedButtons[i].classList.toggle("active", r === rate));
  }

  // Keys shared by every stage. Returns true when the key was used.
  handleKey(event) {
    const code = event.code;
    const shift = event.shiftKey;
    if (event.ctrlKey || event.metaKey || event.altKey) return false;
    switch (code) {
      case "Space": this.toggle(); return true;
      case "ArrowLeft": this.jump(shift ? -5000 : -1000); return true;
      case "ArrowRight": this.jump(shift ? 5000 : 1000); return true;
      case "Comma": shift ? this.moveMark(-50) : this.jump(-50); return true;
      case "Period": shift ? this.moveMark(50) : this.jump(50); return true;
      case "KeyM": this.setMark(); return true;
      case "KeyR": this.replay(shift ? -2000 : 0); return true;
      case "KeyS": this.goToStart(); return true;
      case "Digit1": this.setRate(1); return true;
      case "Digit2": this.setRate(0.75); return true;
      case "Digit3": this.setRate(0.5); return true;
      case "KeyW": this.windowMs = this.windowMs === 5000 ? 2000 : 5000; return true;
      default: return false;
    }
  }

  // --- the waveform --------------------------------------------------------------------

  excerpt(k) {
    const key = `${this.file.name}:${k}`;
    let entry = this.excerpts.get(key);
    if (entry) return entry;
    entry = { state: "loading" };
    this.excerpts.set(key, entry);
    const url = `/chunk/${encodeURIComponent(this.recordingId)}/${encodeURIComponent(this.file.name)}` +
      `?start_ms=${k * 10000}&end_ms=${(k + 1) * 10000}`;
    fetch(url).then(async (response) => {
      if (!response.ok) throw new Error((await response.json()).error);
      const start = Number(response.headers.get("X-Start-Ms"));
      const buffer = await response.arrayBuffer();
      const Offline = window.OfflineAudioContext || window.webkitOfflineAudioContext;
      const context = new Offline(1, 1, 16000);
      const audio = await context.decodeAudioData(buffer);
      entry.data = audio.getChannelData(0);
      entry.rate = audio.sampleRate;
      entry.start = start;
      entry.state = "ok";
      this.lastDraw = "";
    }).catch((error) => {
      entry.state = "error";
      entry.message = error.message;
      this.lastDraw = "";
    });
    return entry;
  }

  // Largest absolute sample between t0 and t1 (ms), or null if not loaded yet.
  peak(t0, t1) {
    const k = Math.floor(t0 / 10000);
    for (const j of [k, k + 1, k - 1]) {
      if (j < 0) continue;
      const e = this.excerpts.get(`${this.file.name}:${j}`);
      if (!e || e.state !== "ok") continue;
      const i0 = Math.floor((t0 - e.start) * e.rate / 1000);
      const i1 = Math.ceil((t1 - e.start) * e.rate / 1000);
      if (i0 < 0 || i0 >= e.data.length) continue;
      let peak = 0;
      for (let i = i0; i < Math.min(i1, e.data.length); i++) {
        const v = Math.abs(e.data[i]);
        if (v > peak) peak = v;
      }
      return peak;
    }
    return null;
  }

  draw() {
    const canvas = this.canvas;
    const dpr = window.devicePixelRatio || 1;
    const width = Math.max(100, Math.floor(canvas.clientWidth * dpr));
    const height = Math.floor(120 * dpr);
    const now = this.pendingSeek !== null ? this.pendingSeek : this.audio.currentTime * 1000;
    const loadingCount = [...this.excerpts.values()].filter((e) => e.state === "loading").length;
    const key = [width, now, this.mark, this.windowMs, this.file && this.file.name,
      loadingCount, this.lastDraw === "" ? Math.random() : "", JSON.stringify(this.bounds),
      JSON.stringify(this.extraLines)].join("|");
    if (key === this.lastDraw) return;
    this.lastDraw = key;
    if (canvas.width !== width) canvas.width = width;
    if (canvas.height !== height) canvas.height = height;
    const g = canvas.getContext("2d");
    const css = getComputedStyle(document.documentElement);
    const color = (name) => css.getPropertyValue(name).trim();
    g.fillStyle = color("--wave-bg");
    g.fillRect(0, 0, width, height);
    if (!this.file) return;
    const t0 = now - this.windowMs / 2;
    const msPerPx = this.windowMs / width;
    const x = (ms) => (ms - t0) / msPerPx;
    let missing = false;
    let failed = null;
    for (let k = Math.max(0, Math.floor(t0 / 10000)); k * 10000 < t0 + this.windowMs && k * 10000 < this.durationMs(); k++) {
      const e = this.excerpt(k);
      if (e.state === "loading") missing = true;
      if (e.state === "error") failed = e.message;
    }
    // outside the file, and outside the passage
    g.fillStyle = color("--shade");
    if (t0 < 0) g.fillRect(0, 0, x(0), height);
    if (t0 + this.windowMs > this.durationMs()) g.fillRect(x(this.durationMs()), 0, width, height);
    if (this.bounds) {
      g.fillRect(0, 0, Math.max(0, x(this.bounds.start_ms)), height);
      g.fillRect(x(this.bounds.end_ms), 0, width, height);
    }
    // ticks every half second, labels every second
    g.fillStyle = color("--muted");
    g.font = `${11 * dpr}px system-ui, sans-serif`;
    for (let t = Math.ceil(t0 / 500) * 500; t < t0 + this.windowMs; t += 500) {
      if (t < 0) continue;
      const px = Math.round(x(t));
      const whole = t % 1000 === 0;
      g.fillRect(px, height - (whole ? 10 : 5) * dpr, Math.max(1, dpr), (whole ? 10 : 5) * dpr);
      if (whole) g.fillText(Lib.fmt(t, 0), px + 3 * dpr, height - 2 * dpr);
    }
    // the envelope, scaled so that the loudest moment in view fills the height (quiet readers
    // and soft first sounds stay visible; at most 30 times louder than the samples)
    g.fillStyle = color("--wave");
    const mid = (height - 14 * dpr) / 2;
    const peaks = new Array(width).fill(null);
    let loudest = 0;
    for (let px = 0; px < width; px++) {
      const a = t0 + px * msPerPx;
      if (a < 0 || a > this.durationMs()) continue;
      peaks[px] = this.peak(a, a + msPerPx);
      if (peaks[px] !== null && peaks[px] > loudest) loudest = peaks[px];
    }
    const gain = 0.95 / Math.max(loudest, 1 / 30);
    for (let px = 0; px < width; px++) {
      if (peaks[px] === null) continue;
      const h = Math.max(1, Math.min(1, peaks[px] * gain) * mid);
      g.fillRect(px, mid - h, 1, 2 * h);
    }
    if (failed) {
      g.fillStyle = color("--muted");
      g.fillText(`No waveform: ${failed}`, 8 * dpr, 16 * dpr);
    } else if (missing) {
      g.fillStyle = color("--muted");
      g.fillText("loading the waveform…", 8 * dpr, 16 * dpr);
    }
    for (const line of this.extraLines) {
      g.fillStyle = color("--warn");
      g.fillRect(Math.round(x(line.ms)), 0, 2 * dpr, height);
      g.fillText(line.label, x(line.ms) + 4 * dpr, 28 * dpr);
    }
    if (this.mark !== null) {
      g.fillStyle = color("--mark");
      g.fillRect(Math.round(x(this.mark)) - dpr, 0, 2 * dpr, height);
      g.fillText("mark", x(this.mark) + 4 * dpr, 14 * dpr);
    }
    // the play position, always in the middle
    g.fillStyle = color("--ink");
    g.fillRect(Math.round(width / 2), 0, Math.max(1, dpr), height);
  }
}

const PLAYER_KEYS = [
  ["Space", "play or pause"],
  ["← / →", "back or forward 1 second"],
  ["Shift + ← / →", "back or forward 5 seconds"],
  [", / .", "back or forward 50 milliseconds"],
  ["1 / 2 / 3", "normal, three-quarter, half speed"],
  ["M", "mark here (at the play position)"],
  ["Shift + , / .", "move the mark 50 ms earlier or later"],
  ["R", "replay from the mark"],
  ["Shift + R", "replay from 2 seconds before the mark"],
  ["S", "back to the starting point for this sentence"],
  ["W", "waveform 5 seconds wide or 2 seconds wide"],
];
