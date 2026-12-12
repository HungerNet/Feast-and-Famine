"""Generate Mode: turns designer targets into evaluation timing and phase chances.

Per state the designer sets how long a visit lasts on average, how many evaluations a typical
visit sees (narrative pacing: how far through its phases it gets), how strongly a state's age
raises the chance of change (memory) and how much each wait varies (spread). World-wide targets
are the share of Balance's changes that go to Plenty and the number of Blights per day.

1. Leave chance of phase k: q_k = min(95%, q_0 * memory^k). q_0 is found by bisection so that
   the mean number of evaluations per visit equals ``phases-seen`` (it falls as q_0 grows).
2. The typical wait follows from the mean duration: the evaluations' waits plus the warning
   delay must add up to ``average-duration``. A phase's own ``evaluation`` override is kept and
   counted. min/max = typical -/+ spread, so the mean wait equals the typical wait.
3. q_k is split over destinations: Balance by ``plenty-share``; each famine stage into "worsen"
   and "recover" by a common worsen share w (times an optional per-stage ``worsen-weight``),
   found by bisection to hit ``blights-per-day``.
4. Chances are rounded to 0.1% and waits to whole seconds. The caller writes the rounded values
   and analyzes the files as written, so the report shows what the configuration really does.
"""
from __future__ import annotations

import copy
import math
from dataclasses import dataclass, field
from pathlib import Path

from .markov import analyze
from .model import (FAMINES, MIN_EVALUATION_SECONDS, NAMES, STATES, SUCCESSORS, WORSENS_TO, Config, ConfigError,
                    Phase, State, Timing, format_duration, parse_chance, parse_duration)

MAX_LEAVE = 0.95
MIN_CHANCE = 0.001   # 0.1%: the smallest step written


@dataclass
class StateTarget:
    average_duration: float
    phases_seen: float
    memory: float
    spread: float


@dataclass
class Targets:
    config: Path
    states: dict[str, StateTarget]
    plenty_share: float
    blights_per_day: float
    worsen_weight: dict[str, float] = field(default_factory=lambda: {f: 1.0 for f in FAMINES})


@dataclass
class Solution:
    states: dict[str, State]
    worsen_share: float
    notes: list[str]          # infeasible or clamped targets, said plainly


# --- targets.yaml ----------------------------------------------------------------------------------

def read_targets(file: Path) -> Targets:
    from .configio import _yaml  # ruamel is bootstrapped there

    file = Path(file)
    doc = _yaml().load(file.read_text(encoding="utf-8")) or {}
    problems = []
    name = file.name

    def number(node, key, where, low, high):
        v = node.get(key)
        if isinstance(v, bool) or not isinstance(v, (int, float)) or not (low <= v <= high):
            problems.append(f"{name}: {where}.{key} must be a number from {low} to {high} (got {v})")
            return None
        return float(v)

    def percent(node, key, where, high=1.0):
        v = node.get(key)
        p = parse_chance(v) if isinstance(v, str) else None
        if p is None or p > high:
            problems.append(f"{name}: {where}.{key} must be a percentage up to {high * 100:g}% (got {v})")
        return p

    config = doc.get("config", "../autogen/FeastAndFamine")
    states = {}
    for sid in STATES:
        node = (doc.get("states") or {}).get(sid)
        where = f"states.{sid}"
        if not isinstance(node, dict):
            problems.append(f"{name}: {where} is required")
            continue
        unknown = set(map(str, node)) - {"average-duration", "phases-seen", "memory", "spread"}
        if unknown:
            problems.append(f"{name}: {where} has unknown keys: {', '.join(sorted(unknown))}")
        duration = parse_duration(node.get("average-duration"))
        if duration is None or duration < 60:
            problems.append(f"{name}: {where}.average-duration must be a duration of at least 1m (got {node.get('average-duration')})")
        seen = number(node, "phases-seen", where, 1.06, 10_000)
        memory = number(node, "memory", where, 1.0, 10.0)
        spread = percent(node, "spread", where, high=0.9)
        if None not in (duration, seen, memory, spread):
            states[sid] = StateTarget(duration, seen, memory, spread)
    plenty = percent(doc, "plenty-share", "world")
    blights = number(doc, "blights-per-day", "world", 0.0, 1_000)
    weights = {f: 1.0 for f in FAMINES}
    for f, v in (doc.get("worsen-weight") or {}).items():
        if f not in weights:
            problems.append(f"{name}: worsen-weight.{f} must be one of {', '.join(FAMINES)}")
        elif isinstance(v, bool) or not isinstance(v, (int, float)) or v < 0:
            problems.append(f"{name}: worsen-weight.{f} must be a number of at least 0")
        else:
            weights[str(f)] = float(v)
    if problems:
        raise ConfigError(problems)
    return Targets(config=(file.parent / str(config)).resolve(), states=states, plenty_share=plenty,
                   blights_per_day=blights, worsen_weight=weights)


# --- solving ---------------------------------------------------------------------------------------

def leave_chances(q0: float, memory: float, phases: int) -> list[float]:
    return [min(MAX_LEAVE, q0 * memory ** k) for k in range(phases)]


def weights(leaves: list[float]) -> list[float]:
    """Mean number of evaluations made in each phase per visit (the final phase repeats)."""
    out, r = [], 1.0
    for k, q in enumerate(leaves):
        if k < len(leaves) - 1:
            out.append(r)
            r *= 1.0 - q
        else:
            out.append(r / q)
    return out


def mean_evaluations(q0: float, memory: float, phases: int) -> float:
    return sum(weights(leave_chances(q0, memory, phases)))


def solve_q0(target: StateTarget, phases: int) -> tuple[float, str | None]:
    low, high = 1e-7, MAX_LEAVE
    fewest = mean_evaluations(high, target.memory, phases)
    if target.phases_seen <= fewest:
        return high, (f"phases-seen {target.phases_seen:g} is fewer than the minimum of {fewest:.2f} "
                      f"(a {MAX_LEAVE:.0%} chance to change at every evaluation); using the minimum")
    for _ in range(200):
        mid = math.sqrt(low * high)   # geometric: q0 spans orders of magnitude
        if mean_evaluations(mid, target.memory, phases) > target.phases_seen:
            low = mid
        else:
            high = mid
    return high, None


def _split(sid: str, q: float, plenty_share: float, worsen: dict[str, float]) -> dict[str, float]:
    if sid == "balance":
        return {"plenty": q * plenty_share, "famine_1": q * (1 - plenty_share)}
    if sid in FAMINES:
        w = worsen[sid]
        return {"balance": q * (1 - w), WORSENS_TO[sid]: q * w}
    return {"balance": q}


def _round_chance(c: float) -> float:
    return round(c * 1000) / 1000


def _round_split(split: dict[str, float], q: float) -> dict[str, float]:
    """Rounds to 0.1%, keeping the phase's total leave chance at least 0.1%."""
    out = {t: _round_chance(c) for t, c in split.items()}
    if sum(out.values()) < MIN_CHANCE and q > 0:
        biggest = max(split, key=split.get)
        out[biggest] = MIN_CHANCE
    return out


def _timing(typical: float, spread: float) -> Timing:
    typical = max(MIN_EVALUATION_SECONDS, round(typical))
    low = max(MIN_EVALUATION_SECONDS, round(typical * (1 - spread)))
    high = max(typical, round(typical * (1 + spread)))
    return Timing(low, typical, high)


def solve(config: Config, targets: Targets) -> Solution:
    notes: list[str] = []
    leaves: dict[str, list[float]] = {}
    timings: dict[str, Timing] = {}

    for sid in STATES:
        state, target = config.states[sid], targets.states[sid]
        q0, note = solve_q0(target, len(state.phases))
        if note:
            notes.append(f"{NAMES[sid]}: {note}")
        qs = leave_chances(q0, target.memory, len(state.phases))
        leaves[sid] = qs
        w = weights(qs)
        warning = config.warning(sid)
        budget = target.average_duration - (warning.mean if warning else 0.0)
        fixed = sum(wk * p.evaluation.mean for wk, p in zip(w, state.phases) if p.evaluation)
        free = sum(wk for wk, p in zip(w, state.phases) if not p.evaluation)
        if free <= 0:
            notes.append(f"{NAMES[sid]}: every phase sets its own evaluation timing, so average-duration cannot be "
                         "applied; the state timing is left as it is")
            timings[sid] = state.evaluation
            continue
        typical = (budget - fixed) / free
        if typical < MIN_EVALUATION_SECONDS:
            notes.append(f"{NAMES[sid]}: average-duration {format_duration(target.average_duration)} is too short for "
                         f"{target.phases_seen:g} evaluations plus the warning delay; using 1s waits")
            typical = MIN_EVALUATION_SECONDS
        timings[sid] = _timing(typical, target.spread)

    def build(worsen_share: float, rounded: bool) -> dict[str, State]:
        worsen = {f: min(1.0, worsen_share * targets.worsen_weight[f]) for f in FAMINES}
        out = {}
        for sid in STATES:
            state = config.states[sid]
            phases = []
            for p, q in zip(state.phases, leaves[sid]):
                split = _split(sid, q, targets.plenty_share, worsen)
                if rounded:
                    split = _round_split(split, q)
                phases.append(Phase(id=p.id, name=p.name, chances=split, evaluation=p.evaluation,
                                    silent=p.silent, repeat=p.repeat))
            out[sid] = State(id=sid, name=state.name, evaluation=timings[sid], warning=state.warning, phases=phases)
        return out

    def blights(w: float) -> float:
        trial = copy.copy(config)
        trial.states = build(w, rounded=False)
        return analyze(trial).blights_per_day

    grid = [i / 200 for i in range(201)]
    values = [blights(w) for w in grid]
    goal = targets.blights_per_day
    share = None
    for i in range(1, len(grid)):
        if (values[i - 1] - goal) * (values[i] - goal) <= 0:
            low, high = grid[i - 1], grid[i]
            for _ in range(60):
                mid = (low + high) / 2
                if (blights(low) - goal) * (blights(mid) - goal) <= 0:
                    high = mid
                else:
                    low = mid
            share = (low + high) / 2
            break
    if share is None:
        best = max(range(len(grid)), key=lambda i: values[i]) if goal > max(values) else 0
        share = grid[best]
        notes.append(f"blights-per-day {goal:g} cannot be reached with these durations (possible: "
                     f"{min(values):.3g} to {max(values):.3g}); using the closest ({values[best]:.3g})")
    return Solution(states=build(share, rounded=True), worsen_share=share, notes=notes)
