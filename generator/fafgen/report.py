"""Markdown reports and the console summary.

Reports are for the server owner and designer, not for players: they show chances and timings
plainly. Nothing here ever reaches the game.
"""
from __future__ import annotations

import math
from pathlib import Path

from .markov import WorldMetrics
from .model import NAMES, STATES, Config, describe_duration, format_chance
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


def build(mode: str, config: Config, path, world: WorldMetrics, spread: dict[str, StateSpread] | None,
          world_spread: WorldSpread | None, targets: Targets | None, solution: Solution | None,
          warnings: list[str], changed: list[str] | None) -> str:
    out = [f"# Feast & Famine generator: {mode}", "",
           f"Configuration: `{_shown(path)}`", ""]
    if mode == "Generate":
        out += ["Generate solved the targets in `targets.yaml` and wrote each state's `evaluation` timing and every "
                "phase's `chances`. Everything below was measured on the files **as written** (rounded values).", ""]
        out.append("Files changed: " + (", ".join(f"`{f}`" for f in changed) if changed else "none (already up to date)"))
        out.append("")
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
            out.append(f"| {NAMES[sid]}: average visit | {_dur(t.average_duration)} | {_dur(m.duration)} | "
                       f"{_delta(m.duration, t.average_duration)} |")
            out.append(f"| {NAMES[sid]}: evaluations per visit | {t.phases_seen:g} | {_num(m.evaluations)} | "
                       f"{_delta(m.evaluations, t.phases_seen)} |")
        if world.ok:
            out.append(f"| Balance changes that go to Plenty | {_pct(targets.plenty_share)} | {_pct(world.plenty_share)} | "
                       f"{_delta(world.plenty_share, targets.plenty_share)} |")
            out.append(f"| Blights per day | {targets.blights_per_day:g} | {_num(world.blights_per_day, 3)} | "
                       f"{_delta(world.blights_per_day, targets.blights_per_day)} |")
        out.append("")
        if solution:
            out += [f"Solved famine worsen share: {_pct(solution.worsen_share)} of each famine stage's changes go one "
                    "stage deeper (times `worsen-weight`).", ""]

    out += ["## States", "",
            "| State | Phases | Waits between evaluations | Average visit | p10 / median / p90 | Evaluations per visit "
            "| Reaches final phase | Share of time | Visits per day |",
            "|---|---|---|---|---|---|---|---|---|"]
    for sid in STATES:
        m = world.states.get(sid)
        if not m:
            continue
        s = spread.get(sid) if spread else None
        band = f"{_dur(s.p10)} / {_dur(s.median)} / {_dur(s.p90)}" if s else "-"
        out.append(f"| {m.name} | {m.phases} | {config.states[sid].evaluation.describe()} | {_dur(m.duration)} | {band} | "
                   f"{_num(m.evaluations)} | {_pct(m.reach_final)} | {_pct(world.time_share.get(sid, math.nan))} | "
                   f"{_num(world.visits_per_day.get(sid, math.nan))} |")
    out.append("")

    out += ["## Where each state goes", "", "| From | To (share of its visits) |", "|---|---|"]
    for sid in STATES:
        m = world.states.get(sid)
        if m:
            out.append(f"| {m.name} | " + ", ".join(f"{NAMES[t]} {_pct(p)}" for t, p in m.leave.items()) + " |")
    out.append("")

    out += ["## Phases", "", "How far visits get. *Chance to change* is per evaluation in that phase; the final phase "
            "repeats until the world changes.", ""]
    for sid in STATES:
        m = world.states.get(sid)
        if not m:
            continue
        state = config.states[sid]
        out += [f"### {m.name}", "", "| # | Phase | Chance to change | Reached by | Wait |", "|---|---|---|---|---|"]
        for k, p in enumerate(state.phases):
            flags = [f for f, on in (("silent", p.silent), ("repeat", p.repeat), ("final", k == len(state.phases) - 1)) if on]
            label = p.name + (f" ({', '.join(flags)})" if flags else "")
            wait = state.timing(k).describe() + (" (own timing)" if p.evaluation else "")
            out.append(f"| {k} | {label} | {_pct(p.leave)} | {_pct(m.reach[k])} | {wait} |")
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
                "* Famine stages that worsen rather than recover: "
                + ", ".join(f"{NAMES[f]} {_pct(w)}" for f, w in world.worsen.items()),
                ""]

    out += ["## Reading this", "",
            "* All time is **active server time**: a stopped or paused server does not move the world.",
            "* *Average visit* includes the transition warning delay at the end of the visit.",
            "* Exact values come from the semi-Markov model; p10/median/p90 and the simulated figures come from a "
            "seeded Monte Carlo of the mod's own loop, so they repeat run to run.",
            "* Players never see any of these numbers.", ""]
    return "\n".join(out)


def console(mode: str, world: WorldMetrics, targets: Targets | None, solution: Solution | None,
            warnings: list[str], changed: list[str] | None, report_file) -> str:
    lines = [f"Feast & Famine generator: {mode}"]
    if changed is not None:
        lines.append("  wrote: " + (", ".join(changed) if changed else "nothing (already up to date)"))
    for p in world.problems:
        lines.append(f"  PROBLEM: {p}")
    for n in (solution.notes if solution else []) + warnings:
        lines.append(f"  note: {n}")
    for sid in STATES:
        m = world.states.get(sid)
        if not m:
            continue
        t = targets.states.get(sid) if targets else None
        want = f"  (target {describe_duration(t.average_duration)}, {t.phases_seen:g} evaluations)" if t else ""
        lines.append(f"  {m.name:<11} visit {describe_duration(m.duration):>8}, {m.evaluations:5.2f} evaluations, "
                     f"final phase reached {_pct(m.reach_final):>6}{want}")
    if world.ok:
        want = f"  (target {targets.blights_per_day:g})" if targets else ""
        lines.append(f"  blights per day {world.blights_per_day:.3f}{want}; plenty share {_pct(world.plenty_share)}"
                     + (f" (target {_pct(targets.plenty_share)})" if targets else ""))
    lines.append(f"  report: {report_file}")
    return "\n".join(lines)
