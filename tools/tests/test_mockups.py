"""Checks on the Phase 1 design files: design/ and docs/position-rules.md.

Standard library only. The mockups must open from the file system with no build
step and make no network request, every link must resolve, the seven screens and
five walk-throughs must exist in the shape the plan asks for, and every colour
pair in design/palette.md must meet the contrast it claims.
"""

from __future__ import annotations

import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import unquote, urlsplit

import pytest

REPO = Path(__file__).resolve().parents[2]
DESIGN = REPO / "design"
MOCKUPS = DESIGN / "mockups"
RULES = REPO / "docs" / "position-rules.md"

SCREENS = ["home", "search", "book", "player", "reader", "read-along", "companion"]
WALKTHROUGHS = [
    "1-play-read-resume",
    "2-switch-recording",
    "3-download-wait",
    "4-no-timings",
    "5-large-text",
]

URL_ATTRS = {"src", "href", "srcset", "poster", "data", "action", "xlink:href", "formaction"}
CSS_URL = re.compile(r"""url\(\s*(['"]?)(.*?)\1\s*\)""", re.I)
CSS_IMPORT = re.compile(r"""@import\s+(?:url\()?\s*['"]?([^'")\s;]+)""", re.I)
REMOTE = re.compile(r"^\s*(?:[a-z][a-z0-9+.-]*:|//)", re.I)
HEX = re.compile(r"#[0-9a-fA-F]{6}\b")


class _Page(HTMLParser):
    """Collects URL-bearing attributes, inline styles and element ids."""

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.urls: list[str] = []
        self.styles: list[str] = []
        self.ids: set[str] = set()
        self._in_style = False

    def handle_starttag(self, tag, attrs):
        for name, value in attrs:
            if value is None:
                continue
            if name == "id":
                self.ids.add(value)
            if name in URL_ATTRS:
                if name == "srcset":
                    self.urls += [part.strip().split(" ")[0] for part in value.split(",") if part.strip()]
                else:
                    self.urls.append(value)
            if name == "style":
                self.styles.append(value)
        if tag == "style":
            self._in_style = True

    handle_startendtag = handle_starttag

    def handle_endtag(self, tag):
        if tag == "style":
            self._in_style = False

    def handle_data(self, data):
        if self._in_style:
            self.styles.append(data)


def _parse(path: Path) -> _Page:
    page = _Page()
    page.feed(path.read_text(encoding="utf-8"))
    return page


def _files(*suffixes: str) -> list[Path]:
    return sorted(p for p in DESIGN.rglob("*") if p.suffix in suffixes and p.is_file())


def _css_refs(text: str) -> list[str]:
    return [m.group(2) for m in CSS_URL.finditer(text)] + [m.group(1) for m in CSS_IMPORT.finditer(text)]


def _refs(path: Path) -> list[str]:
    text = path.read_text(encoding="utf-8")
    if path.suffix == ".css":
        return _css_refs(text)
    if path.suffix in (".html", ".svg"):
        page = _parse(path)
        refs = list(page.urls)
        for style in page.styles:
            refs += _css_refs(style)
        return refs
    return []


# ---------------------------------------------------------------- the files exist


def test_design_files_exist():
    for rel in ["README.md", "palette.md", "icon.svg", "icon-monochrome.svg", "mockups/index.html"]:
        assert (DESIGN / rel).is_file(), rel
    assert RULES.is_file()


# ---------------------------------------------------------------- no network


def test_no_reference_leaves_the_repository():
    files = _files(".html", ".css", ".svg")
    assert files
    for path in files:
        for ref in _refs(path):
            if ref.startswith("#") or ref.startswith("data:"):
                continue
            assert not REMOTE.match(ref), f"{path.relative_to(REPO)}: {ref}"


def test_no_address_with_a_scheme_anywhere():
    # Namespace declarations are names, not requests; everything else is refused.
    for path in _files(".html", ".css", ".svg", ".js"):
        text = re.sub(r'\sxmlns(?::\w+)?="[^"]*"', "", path.read_text(encoding="utf-8"))
        for word in ("http://", "https://", "ftp://", "ws://", "wss://"):
            assert word not in text, f"{path.relative_to(REPO)} contains {word}"
        assert not re.search(r"""(?:src|href)\s*=\s*['"]//""", text), path


def test_scripts_make_no_request():
    scripts = _files(".js")
    assert scripts
    banned = ["fetch(", "XMLHttpRequest", "WebSocket", "EventSource", "sendBeacon", "import(", "importScripts",
              "new Image", "serviceWorker", "<link", "document.write"]
    for path in scripts:
        text = path.read_text(encoding="utf-8")
        for word in banned:
            assert word not in text, f"{path.relative_to(REPO)} uses {word}"
    for path in _files(".html"):
        text = path.read_text(encoding="utf-8")
        for word in ("fetch(", "XMLHttpRequest", "@font-face", "<iframe", "<object", "<embed"):
            assert word not in text, f"{path.relative_to(REPO)} uses {word}"


# ---------------------------------------------------------------- links resolve


def test_every_internal_link_and_asset_resolves():
    checked = 0
    for path in _files(".html", ".css", ".svg"):
        for ref in _refs(path):
            if ref.startswith("data:") or ref == "":
                continue
            parts = urlsplit(ref)
            target = path if not parts.path else (path.parent / unquote(parts.path)).resolve()
            assert target.is_file(), f"{path.relative_to(REPO)}: {ref} does not resolve"
            assert REPO in target.parents, f"{path.relative_to(REPO)}: {ref} leaves the repository"
            if parts.fragment and target.suffix == ".html":
                assert parts.fragment in _parse(target).ids, f"{path.relative_to(REPO)}: {ref} names no element"
            checked += 1
    assert checked > 20


# ---------------------------------------------------------------- screens and themes


def _index_hrefs() -> list[str]:
    return _parse(MOCKUPS / "index.html").urls


def _tokens(css: str, theme: str) -> dict[str, str]:
    block = re.search(r':root\[data-theme="%s"\]\s*\{(.*?)\}' % theme, css, re.S)
    assert block, f"no :root[data-theme=\"{theme}\"] block"
    return {name: value.strip().lower() for name, value in re.findall(r"(--[\w-]+)\s*:\s*([^;]+);", block.group(1))}


@pytest.mark.parametrize("name", SCREENS)
def test_screen_exists_in_both_themes(name):
    path = MOCKUPS / "screens" / f"{name}.html"
    assert path.is_file()
    hrefs = _index_hrefs()
    for theme in ("light", "dark"):
        assert any(urlsplit(h).path == f"screens/{name}.html" and f"theme={theme}" in urlsplit(h).query for h in hrefs), \
            f"index.html has no {theme} link to {name}"
    text = path.read_text(encoding="utf-8")
    assert "mockup.js" in text and "tokens.css" in text
    frames = re.findall(r'<section class="frame[^"]*"[^>]*data-frame="([^"]+)"', text)
    assert frames, f"{name} has no phone frame"
    assert len(frames) == len(set(frames))


def test_both_themes_define_the_same_tokens():
    css = (MOCKUPS / "assets" / "tokens.css").read_text(encoding="utf-8")
    light, dark = _tokens(css, "light"), _tokens(css, "dark")
    assert light and set(light) == set(dark)
    script = (MOCKUPS / "assets" / "mockup.js").read_text(encoding="utf-8")
    assert "theme" in script and "dataset.theme" in script


def test_component_styles_use_tokens_only():
    css = (MOCKUPS / "assets" / "libretto.css").read_text(encoding="utf-8")
    assert not HEX.search(css), "libretto.css must take its colours from tokens.css"


# ---------------------------------------------------------------- walk-throughs


class _Steps(HTMLParser):
    """Each walk-through step: its number, the rule it follows, what the person did and what the app did."""

    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.steps: list[dict] = []
        self._stack: list[str] = []
        self._capture: str | None = None
        self._depth = 0

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        classes = (a.get("class") or "").split()
        if tag in ("br", "img", "input", "meta", "link", "hr"):
            return
        self._stack.append(tag)
        if "step" in classes and "data-step" in a:
            self.steps.append({"n": a["data-step"], "rules": (a.get("data-rule") or "").split(), "did": "", "app": "",
                               "no": "", "frame": False, "place": False, "depth": len(self._stack)})
        if not self.steps:
            return
        step = self.steps[-1]
        if "frame" in classes and tag == "section":
            step["frame"] = True
        if "resume-place" in classes:
            step["place"] = True
        for key, cls in (("did", "did"), ("app", "app"), ("no", "step-no")):
            if cls in classes:
                self._capture, self._depth = key, len(self._stack)

    def handle_endtag(self, tag):
        if self._capture and len(self._stack) == self._depth:
            self._capture = None
        if self._stack:
            self._stack.pop()

    def handle_data(self, data):
        if self._capture and self.steps:
            self.steps[-1][self._capture] += data


def _rule_ids() -> set[str]:
    return set(re.findall(r"^### (P\d+)\b", RULES.read_text(encoding="utf-8"), re.M))


@pytest.mark.parametrize("name", WALKTHROUGHS)
def test_walkthrough_is_numbered_without_a_gap(name):
    path = MOCKUPS / "walkthroughs" / f"{name}.html"
    assert path.is_file()
    assert any(urlsplit(h).path == f"walkthroughs/{name}.html" for h in _index_hrefs()), f"index.html does not list {name}"
    parser = _Steps()
    parser.feed(path.read_text(encoding="utf-8"))
    steps = parser.steps
    assert len(steps) >= 4, f"{name} has {len(steps)} steps"
    assert [int(s["n"]) for s in steps] == list(range(1, len(steps) + 1)), f"{name}: steps are not 1..n"
    rules = _rule_ids()
    for s in steps:
        assert s["no"].strip().rstrip(".") == s["n"], f"{name} step {s['n']}: shown number {s['no']!r}"
        assert s["did"].strip(), f"{name} step {s['n']}: what the person did is missing"
        assert s["app"].strip(), f"{name} step {s['n']}: what the app did is missing"
        assert s["frame"], f"{name} step {s['n']}: no screen"
        if s["place"]:
            assert s["rules"], f"{name} step {s['n']} shows a resume place but names no position rule"
        for rule in s["rules"]:
            assert rule in rules, f"{name} step {s['n']}: rule {rule} is not in docs/position-rules.md"


# ---------------------------------------------------------------- position rules


def test_position_rules_are_testable():
    text = RULES.read_text(encoding="utf-8")
    assert "## For the owner to confirm" in text
    sections = re.split(r"^### (?=P\d+\b)", text, flags=re.M)[1:]
    assert len(sections) >= 20
    numbers = [int(re.match(r"P(\d+)", s).group(1)) for s in sections]
    assert numbers == list(range(1, len(numbers) + 1)), "rules are not numbered P1..Pn"
    for section in sections:
        head = section.splitlines()[0]
        for part in ("**Given**", "**When**", "**Then**", "**Screen**"):
            assert part in section, f"{head}: no {part}"


# ---------------------------------------------------------------- palette


def _luminance(hex_colour: str) -> float:
    h = hex_colour.lstrip("#")
    channels = []
    for i in (0, 2, 4):
        c = int(h[i:i + 2], 16) / 255
        channels.append(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4)
    r, g, b = channels
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def _ratio(a: str, b: str) -> float:
    la, lb = _luminance(a), _luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)


def _table(text: str, heading: str) -> list[list[str]]:
    section = re.search(r"^## %s\s*$(.*?)(?=^## |\Z)" % re.escape(heading), text, re.M | re.S)
    assert section, f"palette.md has no section {heading!r}"
    rows = [line.strip().strip("|").split("|") for line in section.group(1).splitlines() if line.strip().startswith("|")]
    return [[c.strip().strip("`") for c in row] for row in rows[2:]]


def _palette() -> tuple[dict[str, dict[str, str]], list[list[str]]]:
    text = (DESIGN / "palette.md").read_text(encoding="utf-8")
    tokens: dict[str, dict[str, str]] = {"light": {}, "dark": {}}
    for row in _table(text, "Tokens"):
        name, light, dark = row[0], row[1].lower(), row[2].lower()
        assert HEX.fullmatch(light) and HEX.fullmatch(dark), row
        tokens["light"][name], tokens["dark"][name] = light, dark
    return tokens, _table(text, "Contrast")


def test_every_palette_pair_meets_the_ratio_it_claims():
    tokens, pairs = _palette()
    assert len(pairs) >= 30
    need_for = {"body": 4.5, "large": 3.0, "non-text": 3.0}
    seen = set()
    for row in pairs:
        theme, fg, bg, kind, claimed, needs = row[:6]
        assert theme in tokens, row
        assert kind in need_for, row
        claimed_v = float(claimed.removesuffix(":1"))
        needs_v = float(needs.removesuffix(":1"))
        assert needs_v >= need_for[kind], f"{row}: a {kind} pair needs {need_for[kind]}:1"
        actual = _ratio(tokens[theme][fg], tokens[theme][bg])
        assert abs(actual - claimed_v) < 0.006, f"{row}: computed {actual:.3f}"
        assert actual >= needs_v, f"{row}: {actual:.2f} is below {needs_v}"
        seen.add((theme, fg, bg))
    for theme in ("light", "dark"):
        assert (theme, "lit-text", "lit-bg") in seen
        assert (theme, "lit-bg", "read-bg") in seen
        assert (theme, "read-text", "read-bg") in seen


def test_palette_tokens_are_the_mockup_tokens():
    tokens, _ = _palette()
    css = (MOCKUPS / "assets" / "tokens.css").read_text(encoding="utf-8")
    for theme in ("light", "dark"):
        defined = {k[2:]: v for k, v in _tokens(css, theme).items() if HEX.fullmatch(v)}
        assert defined == tokens[theme], f"{theme}: tokens.css and palette.md differ"


# ---------------------------------------------------------------- icon


def test_icons_are_adaptive_layers():
    ns = "{http://www.w3.org/2000/svg}"
    full = ET.parse(DESIGN / "icon.svg").getroot()
    mono = ET.parse(DESIGN / "icon-monochrome.svg").getroot()
    for root in (full, mono):
        assert root.tag == f"{ns}svg"
        assert root.get("viewBox") == "0 0 108 108"
    fills = {e.get("fill") for e in mono.iter() if e.get("fill") not in (None, "none")}
    assert fills and all(f.lower() in ("#ffffff", "#fff", "white") for f in fills), fills
    assert not any(e.tag.endswith("Gradient") for e in mono.iter())


# ---------------------------------------------------------------- generated pages are current


def test_generated_pages_match_the_generator():
    result = subprocess.run([sys.executable, str(MOCKUPS / "generate.py"), "--check"], capture_output=True, text=True)
    assert result.returncode == 0, result.stdout + result.stderr
