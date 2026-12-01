"""The Phase 0 decision rule, proposal section 11 "The rule", as a pure function.

``decide`` takes the per-work results of a batch and applies the steps in order:

1. Is the measurement valid? Otherwise ``not_decided`` (repeat once, then final).
2. The conditions the prepared route must meet. Any failure: ``stop``.
3. The pooled score over accepted works: ``go``, ``extend`` (run the reserve once) or ``stop``.
4. The phone route, only after ``go``: ``candidate`` or ``removed``.

Shares are compared as exact fractions, so 171 of 180 is exactly 95%.
"""
from __future__ import annotations

from dataclasses import dataclass, field, fields
from fractions import Fraction


@dataclass(frozen=True)
class Thresholds:
    """The rule's numbers. The defaults are the proposal's; the owner confirms them."""

    marked_per_work: int = 30
    repeat_agreement: float = 0.90
    min_accepted: int = 4
    min_accepted_with_reserve: int = 7
    work_floor: float = 0.80
    max_wrong_ms: int = 10_000
    max_minutes_per_hour: float = 3.0
    go: float = 0.95
    extend_from: float = 0.90
    reserve_works: int = 4
    phone_min_accepted: int = 4
    phone_go: float = 0.95


@dataclass
class WorkResult:
    """What the rule needs to know about one work.

    ``accepted`` is the check's verdict (prepared route) or the phone configuration's own threshold
    (phone route); a tool that failed on a valid book is not accepted. ``marked`` and ``hits`` are the
    main score; ``longest_wrong_ms`` is None when the passage was not measured. ``labellable`` is
    False only for a work whose tools failed before there was an edition to label (the import
    failed): it counts as rejected and is left out of step 1, which is about the labels.
    """

    work: str
    accepted: bool
    marked: int
    hits: int
    longest_wrong_ms: int | None = None
    placements_checked: int = 0
    placements_right: int = 0
    skips_into_book: int = 0
    repeats: int = 0
    repeats_agree: int = 0
    checking_minutes: float = 0.0
    audio_hours: float = 0.0
    labellable: bool = True

    @classmethod
    def from_report(cls, report: dict, **extra) -> "WorkResult":
        """From a ``score`` report, with what the report cannot know (``accepted``,
        ``checking_minutes``, ``audio_hours``) given as keywords."""
        main = report.get("main") or {}
        passage = report.get("passage") or {}
        placement = report.get("placement") or {}
        repeats = report.get("repeats") or {}
        values = dict(
            work=str(report.get("work") or report.get("librivox_id") or "?"),
            accepted=False,
            marked=main.get("marked") or 0,
            hits=main.get("hits") or 0,
            longest_wrong_ms=passage.get("longest_wrong_ms") if passage.get("measured") else None,
            placements_checked=placement.get("checked") or 0,
            placements_right=placement.get("right") or 0,
            skips_into_book=len((report.get("skips") or {}).get("overlapping") or []),
            repeats=repeats.get("repeats") or 0,
            repeats_agree=repeats.get("agree") or 0,
        )
        values.update(extra)
        return cls(**values)

    @classmethod
    def from_dict(cls, value: dict) -> "WorkResult":
        names = {f.name for f in fields(cls)}
        return cls(**{k: v for k, v in value.items() if k in names})


@dataclass
class Batch:
    """One run of the test. ``reserve`` is given only once the four reserve works have been run.

    ``controls`` maps each control to whether it gave its stated result. ``attempt`` is 2 when the
    measurement is being repeated after an invalid first one.
    """

    test: list[WorkResult]
    reserve: list[WorkResult] | None = None
    controls: dict[str, bool] = field(default_factory=dict)
    phone: list[WorkResult] | None = None
    phone_controls: dict[str, bool] | None = None
    tools_ran_as_fixed: bool = True
    attempt: int = 1


def _share(hits: int, marked: int) -> Fraction | None:
    return Fraction(hits, marked) if marked else None


def _at_least(share: Fraction | None, threshold: float) -> bool:
    return share is not None and share >= Fraction(str(threshold))


def _percent(share: Fraction | None) -> str:
    return "no score" if share is None else f"{float(share) * 100:.1f}%"


def _pool(works: list[WorkResult]) -> dict:
    hits = sum(w.hits for w in works)
    marked = sum(w.marked for w in works)
    share = _share(hits, marked)
    return {"hits": hits, "marked": marked, "share": None if share is None else float(share)}


def _validity(works: list[WorkResult], batch: Batch, t: Thresholds) -> list[str]:
    reasons = []
    repeats = sum(w.repeats for w in works)
    agree = sum(w.repeats_agree for w in works)
    if repeats == 0:
        reasons.append("No labels were repeated, so it is not shown that the labelling is repeatable.")
    elif not _at_least(Fraction(agree, repeats), t.repeat_agreement):
        reasons.append(
            f"Only {agree} of {repeats} repeated labels agree ({_percent(Fraction(agree, repeats))}); "
            f"at least {t.repeat_agreement:.0%} must. The labels must be redone."
        )
    for w in works:
        if not w.labellable:
            continue
        if w.marked < t.marked_per_work:
            reasons.append(f"{w.work}: only {w.marked} sentences could be marked, not {t.marked_per_work}.")
        if w.longest_wrong_ms is None:
            reasons.append(f"{w.work}: the five-minute passage was not labelled.")
        if w.placements_checked == 0:
            reasons.append(f"{w.work}: no file boundary was labelled.")
    if not batch.tools_ran_as_fixed:
        reasons.append("The tools did not run as fixed before the test.")
    return reasons


def _work_conditions(w: WorkResult, t: Thresholds, *, skips: bool) -> list[str]:
    reasons = []
    if skips and w.skips_into_book:
        reasons.append(f"{w.work}: {w.skips_into_book} skip(s) overlap book content.")
    if w.placements_right != w.placements_checked:
        reasons.append(
            f"{w.work}: {w.placements_checked - w.placements_right} of {w.placements_checked} sampled "
            "placements are wrong."
        )
    share = _share(w.hits, w.marked)
    if not _at_least(share, t.work_floor):
        reasons.append(
            f"{w.work}: scores {w.hits} of {w.marked} ({_percent(share)}), below the {t.work_floor:.0%} floor."
        )
    if w.longest_wrong_ms is not None and w.longest_wrong_ms > t.max_wrong_ms:
        reasons.append(
            f"{w.work}: the screen is wrong for {w.longest_wrong_ms / 1000:.1f} s at a stretch, "
            f"more than {t.max_wrong_ms / 1000:g} s."
        )
    return reasons


def _controls(controls: dict[str, bool] | None, label: str) -> list[str]:
    if not controls:
        return [f"No {label}control results were recorded."]
    return [f"The {label}control '{name}' did not give its stated result." for name, ok in controls.items() if not ok]


def _prepared_conditions(works: list[WorkResult], batch: Batch, t: Thresholds, minimum: int) -> tuple[list[str], float | None]:
    accepted = [w for w in works if w.accepted]
    reasons = []
    if len(accepted) < minimum:
        reasons.append(f"Only {len(accepted)} of {len(works)} works were accepted by the check; at least {minimum} must be.")
    for w in accepted:
        reasons.extend(_work_conditions(w, t, skips=True))
    reasons.extend(_controls(batch.controls, ""))
    hours = sum(w.audio_hours for w in accepted)
    minutes = sum(w.checking_minutes for w in works)
    cost = minutes / hours if hours else None
    if cost is None or cost > t.max_minutes_per_hour:
        shown = "no accepted audio" if cost is None else f"{cost:.2f} minutes"
        reasons.append(
            f"Checking cost {shown} per accepted hour of audio ({minutes:g} minutes over {hours:g} hours); "
            f"the limit is {t.max_minutes_per_hour:g}."
        )
    return reasons, cost


def _phone(batch: Batch, t: Thresholds) -> dict:
    works = batch.phone or []
    accepted = [w for w in works if w.accepted]
    reasons = []
    if len(accepted) < t.phone_min_accepted:
        reasons.append(
            f"The phone configuration accepted {len(accepted)} of {len(works)} works; at least "
            f"{t.phone_min_accepted} must be."
        )
    pooled = _pool(accepted)
    share = _share(pooled["hits"], pooled["marked"])
    if not _at_least(share, t.phone_go):
        reasons.append(f"The phone route scores {_percent(share)} over its accepted works, under {t.phone_go:.0%}.")
    for w in accepted:
        reasons.extend(_work_conditions(w, t, skips=False))
    reasons.extend(_controls(batch.phone_controls, "phone-route "))
    return {
        "outcome": "removed" if reasons else "candidate",
        "reasons": reasons or ["The phone route met every condition; Phase 6 stays a candidate."],
        "accepted": len(accepted),
        "pooled": pooled,
    }


def decide(batch: Batch, thresholds: Thresholds | None = None) -> dict:
    """The outcome of the rule for ``batch``: ``go``, ``extend``, ``stop`` or ``not_decided``."""
    t = thresholds or Thresholds()
    result = {
        "outcome": None,
        "reasons": [],
        "step": None,
        "repeat_measurement": False,
        "pooled": None,
        "pooled_all_works": _pool(batch.test),
        "checking_minutes_per_hour": None,
        "phone": None,
    }

    def finish(outcome, step, reasons, **extra):
        result.update(outcome=outcome, step=step, reasons=reasons, **extra)
        return result

    def invalid(reasons):
        again = batch.attempt < 2
        tail = (
            "Repeat the measurement once with nothing changed."
            if again
            else "The repeated measurement failed too: nothing is concluded about the product."
        )
        return finish("not_decided", 1, reasons + [tail], repeat_measurement=again)

    # Step 1, on the six test works.
    reasons = _validity(batch.test, batch, t)
    if reasons:
        return invalid(reasons)

    result["pooled"] = _pool([w for w in batch.test if w.accepted])

    # Step 2.
    reasons, cost = _prepared_conditions(batch.test, batch, t, t.min_accepted)
    result["checking_minutes_per_hour"] = cost
    if reasons:
        return finish("stop", 2, reasons)

    # Step 3.
    accepted = [w for w in batch.test if w.accepted]
    pooled = _pool(accepted)
    result["pooled"] = pooled
    share = _share(pooled["hits"], pooled["marked"])
    said = f"{pooled['hits']} of {pooled['marked']} sentences ({_percent(share)}) over the accepted works"
    if _at_least(share, t.go):
        return _with_phone(finish("go", 3, [f"Go: {said}, at least {t.go:.0%}."]), batch, t)
    if not _at_least(share, t.extend_from):
        return finish("stop", 3, [f"Stop: {said}, under {t.extend_from:.0%}."])
    extra = t.reserve_works * t.marked_per_work
    best = Fraction(pooled["hits"] + extra, pooled["marked"] + extra)
    if not _at_least(best, t.go):
        return finish(
            "stop",
            3,
            [f"Stop: {said}; even a perfect score on the {t.reserve_works} reserve works would give "
             f"{_percent(best)}, under {t.go:.0%}."],
        )
    if batch.reserve is None:
        return finish(
            "extend",
            3,
            [f"Extend: {said}. A perfect reserve could reach {_percent(best)}, so run the {t.reserve_works} "
             "reserve works once, with nothing changed."],
        )

    # Step 3 with the reserve: steps 1 and 2 again on all ten works, then go only at 95% or more.
    everything = batch.test + batch.reserve
    reasons = _validity(batch.reserve, batch, t)
    if reasons:
        return invalid([f"Reserve: {r}" for r in reasons])
    reasons, cost = _prepared_conditions(everything, batch, t, t.min_accepted_with_reserve)
    result["checking_minutes_per_hour"] = cost
    result["pooled_all_works"] = _pool(everything)
    if reasons:
        return finish("stop", 2, [f"With the reserve: {r}" for r in reasons])
    pooled = _pool([w for w in everything if w.accepted])
    result["pooled"] = pooled
    share = _share(pooled["hits"], pooled["marked"])
    said = f"{pooled['hits']} of {pooled['marked']} sentences ({_percent(share)}) over the accepted works of all ten"
    if _at_least(share, t.go):
        return _with_phone(finish("go", 3, [f"Go after the reserve: {said}."]), batch, t)
    return finish("stop", 3, [f"Stop after the reserve: {said}, under {t.go:.0%}."])


def _with_phone(result: dict, batch: Batch, t: Thresholds) -> dict:
    if batch.phone is not None:
        result["phone"] = _phone(batch, t)
    return result
