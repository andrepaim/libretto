import hashlib
import json
from pathlib import Path

from libretto_tools import fetch, highlights, pack, paths

from scenes import read

d = paths.recording_dir(855)
e = read(paths.text_dir(14591) / "scenes.json")
recording = read(d / "recording.json")
catalog = read("data/release/published/2026-11-30/one-file/catalog.json")
cat = next(item for item in catalog["recordings"] if item["id"] == 855)
del catalog
assert cat["id"] == recording["librivox_id"] == 855
assert cat["title"] == recording["title"] == "Faust I"
assert cat["text_source"]["url"] == recording["url_text_source"]
assert cat["authors"][0]["id"] == 63
assert cat["translators"][0]["id"] == 1744
assert (
    e["text_sha256"]
    == "fe91d640cbe5cf965a174f8e0ea117d3989f7bd754187ea30cce2fff6c225f7a"
)
assert not recording["partial"] and len(recording["files"]) == len(cat["files"]) == 8
for f, shipped in zip(recording["files"], cat["files"]):
    assert f["name"] == shipped["name"] and f["section_title"] == shipped["title"]
    fetch.verify(fetch.file_digests(d / "audio" / f["name"]), f, f["name"])
    assert all(shipped[k] is None or f[k] == shipped[k] for k in ("sha1", "size"))
method = "A"
timing_path = d / f"timing/tiny-phone-{method}.json"
timing = read(timing_path)
assert timing["accepted"], timing["reasons"]
assert not list((d / "review").glob("*.json"))
p = pack.build_from_review(
    e,
    recording,
    timing,
    None,
    timing_sha256=hashlib.sha256(timing_path.read_bytes()).hexdigest(),
    force=True,
    work=pack.work_of(recording, cat),
)
he = highlights.Edition.from_pack(p)
selections = [
    (245, 245, 0.88),
    (264, 264, 0.91),
    (388, 388, 0.97),
    (418, 419, 0.96),
    (610, 610, 0.89),
    (797, 797, 0.99),
    (877, 877, 0.91),
    (943, 943, 1.0),
    (947, 948, 0.96),
    (1148, 1149, 1.0),
    (1181, 1181, 0.93),
    (1353, 1353, 0.98),
    (2658, 2658, 0.94),
    (2746, 2746, 0.96),
    (2803, 2803, 0.97),
    (2929, 2929, 0.84),
    (3662, 3662, 0.89),
]
items = []
for a, b, score in selections:
    if not he.eligible(a, b):
        print("Not eligible", a, b)
        continue
    items.append(
        dict(start_sentence=a, end_sentence=b, sources=["ai"], significance=score)
    )
    print(a, he.times[a], he.lines[a][:38].replace("\n", " "))
he.validate(items)
p["highlights"] = items
assert len(items) == 17 and any(r["start_sentence"] == 1148 for r in items)
assert len(p["text"]["chapters"]) == 28
tids = {s["id"] for f in p["timing"]["files"] for s in f["sentences"]}
assert len(tids) >= 3400 and 555 not in tids and 601 in tids
assert all(
    any(
        b["chapter"] == c["id"] and s["id"] in tids
        for b in p["text"]["blocks"]
        if b["chapter"] == c["id"]
        for s in p["text"]["sentences"]
        if s["block"] == b["id"]
    )
    for c in p["text"]["chapters"]
)
print(
    "timings",
    len(tids),
    "highlights",
    len(items),
    "audio",
    sum(f["duration_ms"] for f in recording["files"]),
)
out = Path("data/855.edition-pack.json")
out.write_text(
    json.dumps(p, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf8"
)
