"""Labels that survive an importer change (docs/formats.md section 6).

A label names its sentence by identifier, and identifiers hold only for one importer version. So a
labels file also records the importer it was made with (``importer``) and, on every item that names
a sentence, the sentence's start offset in the edition's text (``sentence_start``), and on the main
list the start of each of its sentences (``main_order_starts``). The text itself must not change
(``text_sha256``): offsets mean nothing in another text.

When the edition at hand has another importer version, each label is carried to the sentence that
starts at the same offset. A label whose offset starts no sentence any more is not guessed at: its
``sentence`` becomes null, the old identifier and offset are kept under ``unmapped``, and the
change is reported, so that it is neither scored nor continued against the wrong sentence.
"""
from __future__ import annotations

import copy


class LabelMapError(ValueError):
    """The labels cannot be read against this edition at all."""


def stamp(labels: dict, edition: dict) -> dict:
    """Write the importer and the start offsets of ``edition`` into ``labels``, whose sentence
    identifiers must already be the edition's. Changes ``labels`` and returns it."""
    starts = [s["start"] for s in edition["sentences"]]
    labels["importer"] = edition.get("importer")
    for item in labels.get("items") or []:
        sentence = item.get("sentence")
        if sentence is not None and 0 <= sentence < len(starts):
            item["sentence_start"] = starts[sentence]
    if labels.get("main_order") is not None:
        labels["main_order_starts"] = [starts[s] for s in labels["main_order"] if 0 <= s < len(starts)]
    return labels


def map_labels(labels: dict, edition: dict) -> tuple[dict, dict]:
    """A copy of ``labels`` with every sentence identifier on ``edition``'s importer, and a report.

    Labels without ``importer`` were written before it was recorded and are read as made with the
    edition's importer. Raises ``LabelMapError`` when the labels were made on another text.
    """
    if labels.get("text_sha256") != edition.get("text_sha256"):
        raise LabelMapError(
            f"The labels were made on text {labels.get('text_sha256')}, the edition is "
            f"{edition.get('text_sha256')}: they do not belong together, and offsets cannot carry them over.")
    out = copy.deepcopy(labels)
    old, new = labels.get("importer"), edition.get("importer")
    report = {"remapped": False, "from": old, "to": new, "unmapped": [], "dropped_from_main_order": []}
    if old is None or old == new:
        return out, report
    by_start = {s["start"]: i for i, s in enumerate(edition["sentences"])}
    for index, item in enumerate(out.get("items") or []):
        sentence = item.get("sentence")
        if sentence is None:
            continue
        start = item.get("sentence_start")
        found = by_start.get(start) if start is not None else None
        if found is None:
            why = ("no start offset was recorded for it" if start is None
                   else f"offset {start} starts no sentence with importer {new}")
            item["sentence"] = None
            item["unmapped"] = {"importer": old, "sentence": sentence, "sentence_start": start}
            report["unmapped"].append({"item": index, "kind": item.get("kind"), "file": item.get("file"),
                                       "sentence": sentence, "sentence_start": start, "why": why})
        else:
            item["sentence"] = found
    if out.get("main_order") is not None:
        starts = out.get("main_order_starts")
        if starts is None or len(starts) != len(out["main_order"]):
            starts = [None] * len(out["main_order"])
        kept = []
        for sentence, start in zip(out["main_order"], starts):
            if start in by_start:
                kept.append(by_start[start])
            else:
                report["dropped_from_main_order"].append(sentence)
        out["main_order"] = kept
        out["main_order_starts"] = [edition["sentences"][s]["start"] for s in kept]
    out["importer"] = new
    out.setdefault("remapped", []).append({
        "from": old, "to": new, "unmapped_items": [u["item"] for u in report["unmapped"]],
        "dropped_from_main_order": list(report["dropped_from_main_order"]),
    })
    report["remapped"] = True
    return out, report


def is_unmapped(item: dict) -> bool:
    return bool(item.get("unmapped"))


def for_scoring(labels: dict) -> dict:
    """``labels`` with every unmapped item, and every repeat of one, replaced by a placeholder that
    no measure counts (kind and status ``unmapped``), so that item indexes stay as they are."""
    out = copy.deepcopy(labels)
    items = out.get("items") or []
    gone = {i for i, item in enumerate(items) if is_unmapped(item)}
    for index, item in enumerate(items):
        target = item.get("repeat_of")
        if index in gone or (isinstance(target, int) and target in gone):
            items[index] = {"kind": "unmapped", "status": "unmapped", "file": item.get("file"),
                            "sentence": None, "time_ms": None, "end_ms": None, "at": item.get("at"),
                            "repeat_of": None, "unmapped": item.get("unmapped") or {"repeat_of": target}}
    return out
