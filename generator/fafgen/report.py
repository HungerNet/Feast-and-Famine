"""Markdown reports and the console summary.

Reports are for the server owner and designer, not for players: they show chances and timings
plainly. Nothing here ever reaches the game.
"""
from __future__ import annotations

import math
from pathlib import Path

from .markov import WorldMetrics
from .model import NAMES, STATES, TIER_IDS, TIERED, Config, describe_duration, format_chance
from .simulate import StateSpread, WorldSpread
from .solve import Solution, Targets

REPO = Path(__file__).resolve().parents[2]


def _pct(p: float) -> str:
    return "-" if p is None or not math.isfinite(p) else format_chance(p)


def _num(x: float, digits: int = 2) -> str:
    return "-" if x is None or not math.isfinite(x) else f"{x:.{digits}f}"


def _dur(s: float) -> str:
    return describe_duration(s)


def _delta(achieved: float, target: float) -> str:
    if not (math.isfinite(achieved) and target):
        return "-"
    d = (achieved - target) / target
    return "on target" if abs(d) < 0.005 else f"{d:+.1%}"


def _shown(path) -> str:
    """The folder relative to the repository when it is inside it: reports name no local user paths."""
    try:
        return Path(path).resolve().relative_to(REPO).as_posix()
    except (TypeError, ValueError):
        return Path(path).name


def _ramp(config: Config, sid: str) -> str:
    b = config.balancing[sid]
    if b.rise <= 0:
        return f"{_pct(b.chance(0))} every time"
    return f"{_pct(b.start)}, +{_pct(b.rise)} per hold, up to {_pct(b.max)}"


def build(mode: str, config: Config, path, world: WorldMetrics, spread: dict[str, StateSpread] | None,
          world_spread: WorldSpread | None, targets: Targets | None, solution: Solution | None,
          warnings: list[str], changed: bool | None) -> str:
    out = [f"# Feast & Famine generator: {mode}", "",
           f"Configuration: `{_shown(path)}`", ""]
    if mode == "Generate":
        out += ["Generate solved the targets in `targets.yaml` and wrote `balancing.yaml`. Everything below was "
                "measured on the file **as written** (rounded values).", "",
                "balancing.yaml: " + ("written" if changed else "unchanged (already up to date)"), ""]
    else:
        out += ["Analyze read the configuration as it is and changed nothing.", ""]

    if world.problems:
        out += ["## Problems", ""] + [f"* {p}" for p in world.problems] + [""]

    notes = (solution.notes if solution else []) + warnings
    if notes:
        out += ["## Notes", ""] + [f"* {n}" for n in notes] + [""]

    if targets:
        out += ["## Targets", "", "| | Target | Achieved | |", "|---|---|---|---|"]
        for sid in STATES:
            t, m = targets.states.get(sid), world.states.get(sid)
            if not t or not m:
                continue
            out.append(f"| {m.name}: average visit | {_dur(t.average_duration)} | {_dur(m.duration)} | "
                       f"{_delta(m.duration, t.average_duration)} |")
        if world.ok:
            out.append(f"| Balance changes that go to Plenty | {_pct(targets.balance_to_plenty)} | "
                       f"{_pct(world.balance_to_plenty)} | {_delta(world.balance_to_plenty, targets.balance_to_plenty)} |")
            out.append(f"| Blights per day | {targets.blights_per_day:g} | {_num(world.blights_per_day, 3)} | "
                       f"{_delta(world.blights_per_day, targets.blights_per_day)} |")
        for sid in TIERED:
            m = world.states.get(sid)
            if m and m.tier_time:
                want = " / ".join(_pct(x) for x in targets.tier_shares())
                got = " / ".join(_pct(x) for x in m.tier_time)
                out.append(f"| {m.name}: time in tier_1 / tier_2 / tier_3 | {want} | {got} | "
                           f"{'on target' if max(abs(a - b) for a, b in zip(m.tier_time, targets.tier_shares())) < 0.01 else 'off'} |")
        out.append("")
        if solution:
            out += [f"Solved famine worsen share: {_pct(solution.worsen_share)} of each famine stage's changes go one "
                    "stage deeper (times `worsen-weight`); the rest recover to Balance.", ""]

    out += ["## States", "",
            "| State | Waits between evaluations | Chance of change | Average visit | p10 / median / p90 "
            "| Evaluations per visit | Share of time | Visits per day |",
            "|---|---|---|---|---|---|---|---|"]
    for sid in STATES:
        m = world.states.get(sid)
        if not m:
            continue
        s = spread.get(sid) if spread else None
        band = f"{_dur(s.p10)} / {_dur(s.median)} / {_dur(s.p90)}" if s else "-"
        out.append(f"| {m.name} | {config.balancing[sid].evaluation.describe()} | {_ramp(config, sid)} | {_dur(m.duration)} "
                   f"| {band} | {_num(m.evaluations)} | {_pct(world.time_share.get(sid, math.nan))} | "
                   f"{_num(world.visits_per_day.get(sid, math.nan))} |")
    out.append("")

    out += ["## Where each state goes", "", "| From | To (share of its changes) |", "|---|---|"]
    for sid in STATES:
        m = world.states.get(sid)
        if m:
            out.append(f"| {m.name} | " + ", ".join(f"{config.name(t)} {_pct(p)}" for t, p in m.leave.items()) + " |")
    out.append("")

    shares = targets.tier_shares() if targets else None
    out += ["## Tiers (Balance and Plenty)", "",
            "A tier begins at a fixed age (active time in the state, from `tiers` in balancing.yaml); evaluations "
            "do not move it. *Share of the time* is the share of all time spent in that state that it is in this "
            "tier, warning included; *simulated* is the same from the Monte Carlo.", "",
            "| State | Tier | Name | Begins at | Visits that reach it | Share of the time | Simulated |"
            + (" Target |" if shares else ""),
            "|---|---|---|---|---|---|---|" + ("---|" if shares else "")]
    for sid in TIERED:
        m = world.states.get(sid)
        if not m or not m.tier_time:
            continue
        s = spread.get(sid) if spread else None
        begins = [0.0, m.tier_ages[0], m.tier_ages[1]]
        for i, tid in enumerate(TIER_IDS):
            row = (f"| {m.name if i == 0 else ''} | {tid} | {config.tiers(sid)[i]} | "
                   f"{'start' if i == 0 else _dur(begins[i])} | {_pct(m.tier_reach[i])} | {_pct(m.tier_time[i])} | "
                   f"{_pct(s.tier_time[i]) if s else '-'} |")
            out.append(row + (f" {_pct(shares[i])} |" if shares else ""))
    out.append("")

    if world.ok:
        out += ["## World", "",
                f"* Blights per day: **{_num(world.blights_per_day, 3)}**"
                + (f" (simulated over {world_spread.days} days: {_num(world_spread.blights_per_day, 3)}; "
                   f"{_pct(world_spread.days_with_blight)} of days see one begin)" if world_spread else ""),
                f"* Famines per day: {_num(world.famine_episodes_per_day)}; a famine lasts {_dur(world.famine_episode_length)} "
                "on average (Famine I until Balance returns, Blight included)"
                + (f", one in ten lasts longer than {_dur(world_spread.famine_episode_p90)}" if world_spread else ""),
                f"* A famine reaches Blight: {_pct(world.famine_reaches_blight)}",
                f"* Tier changes announced per day (Balance and Plenty together): {_num(world.tier_changes_per_day, 1)}",
                "* Famine stages that worsen rather than recover: "
                + ", ".join(f"{config.name(f)} {_pct(w)}" for f, w in world.worsen.items()),
                ""]

    out += ["## Reading this", "",
            "* All time is **active server time**: a stopped or paused server does not move the world.",
            "* *Average visit* includes the transition warning delay at the end of the visit.",
            "* *Chance of change* is per evaluation. It rises with every evaluation the state holds (its memory) "
            "and never depends on where the change goes.",
            "* Tiers follow age only. A tier that begins during the warning before a change is shown but not "
            "announced, so a visit announces at most two tier changes and often fewer.",
            "* Exact values come from the semi-Markov model; p10/median/p90 and the simulated figures come from a "
            "seeded Monte Carlo of the mod's own loop, so they repeat run to run.",
            "* Players never see any of these numbers.", ""]
    return "\n".join(out)


def console(mode: str, world: WorldMetrics, targets: Targets | None, solution: Solution | None,
            warnings: list[str], changed: bool | None, report_file) -> str:
    lines = [f"Feast & Famine generator: {mode}"]
    if changed is not None:
        lines.append("  balancing.yaml: " + ("written" if changed else "unchanged (already up to date)"))
    for p in world.problems:
        lines.append(f"  PROBLEM: {p}")
    for n in (solution.notes if solution else []) + warnings:
        lines.append(f"  note: {n}")
    for sid in STATES:
        m = world.states.get(sid)
        if not m:
            continue
        t = targets.states.get(sid) if targets else None
        want = f"  (target {describe_duration(t.average_duration)})" if t else ""
        lines.append(f"  {m.name:<11} visit {describe_duration(m.duration):>8}, {m.evaluations:5.2f} evaluations, "
                     f"chance {_pct(m.first_chance):>5} -> {_pct(m.settled_chance):>5}{want}")
        if m.tier_time:
            lines.append(f"  {'':<11} tiers at {describe_duration(m.tier_ages[0])} / {describe_duration(m.tier_ages[1])}, "
                         "time " + " / ".join(_pct(x) for x in m.tier_time))
    if world.ok:
        want = f"  (target {targets.blights_per_day:g})" if targets else ""
        lines.append(f"  blights per day {world.blights_per_day:.3f}{want}; Balance to Plenty {_pct(world.balance_to_plenty)}"
                     + (f" (target {_pct(targets.balance_to_plenty)})" if targets else ""))
    lines.append(f"  report: {report_file}")
    return "\n".join(lines)
