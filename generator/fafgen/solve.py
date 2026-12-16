"""Generate Mode: turns designer targets into balancing.yaml.

Per state the designer sets how long a visit lasts on average, how long the world waits between
evaluations (copied as written), and how strongly age raises the chance of change (memory). World
targets are the share of Balance's changes that go to Plenty and the number of Blights per day.

1. Evaluations per visit follow from the durations: E = (average-duration - mean warning) / mean wait.
2. Memory m sets the ramp: the chance starts at s, rises by (m - 1) * s / E per evaluation held,
   and stops at max = m * s (at most 95%), which it reaches about when a typical visit would end.
   s is found by bisection so that a visit makes E evaluations on average (fewer as s grows).
3. rise and max are rounded to 0.1%, s is solved again for them and rounded to 0.1%.
4. Balance splits by ``balance-to-plenty``. Each famine stage splits into "worsen" and "recover"
   by a common worsen share w (times an optional per-stage ``worsen-weight``), found by bisection
   to hit ``blights-per-day``. Splits are rounded to 0.1%.
5. Balance and Plenty get tier ages: tier_2 and tier_3 begin at the ages that give each tier its
   share of the time players spend in that state (``tier-time``, equal thirds by default), from
   the distribution of a visit's length for the rounded chances (ages.py). Ages are rounded to the
   minute.

The caller writes the rounded values and analyzes the file as written, so the report shows what
the configuration really does.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from pathlib import Path

from . import ages
from .markov import analyze, survival
from .model import (FAMINES, MIN_EVALUATION_SECONDS, NAMES, STATES, SUCCESSORS, TIER_IDS, TIERED, WORSENS_TO, Balancing,
                    Config, ConfigError, Timing, format_duration, parse_chance, parse_duration)

MAX_CHANCE = 0.95
STEP = 0.001   # 0.1%: the grain of every written chance


@dataclass
class StateTarget:
    average_duration: float
    evaluation: Timing
    memory: float


@dataclass
class Targets:
    config: Path
    states: dict[str, StateTarget]
    balance_to_plenty: float
    blights_per_day: float
    worsen_weight: dict[str, float] = field(default_factory=lambda: {f: 1.0 for f in FAMINES})
    tier_time: dict[str, float] = field(default_factory=lambda: {t: 1.0 for t in TIER_IDS})

    def tier_shares(self) -> list[float]:
        """``tier-time`` as shares of visit time adding up to 1."""
        total = sum(self.tier_time.values())
        return [self.tier_time[t] / total for t in TIER_IDS]


@dataclass
class Solution:
    balancing: dict[str, Balancing]
    worsen_share: float
    notes: list[str]          # infeasible or clamped targets, said plainly


# --- targets.yaml ----------------------------------------------------------------------------------

_RETIRED = {
    "phases-seen": "phases are gone; set evaluation (the wait between evaluations) instead",
    "spread": "set evaluation { min, typical, max } directly instead",
}


def read_targets(file: Path) -> Targets:
    from .files import _timing, yaml  # ruamel is bootstrapped there

    file = Path(file)
    try:
        doc = yaml().load(file.read_text(encoding="utf-8")) or {}
    except Exception as e:
        raise ConfigError([f"{file.name}: is not valid YAML: {e}"]) from None
    problems = []
    name = file.name

    def number(node, key, where, low, high):
        v = node.get(key)
        if isinstance(v, bool) or not isinstance(v, (int, float)) or not (low <= v <= high):
            problems.append(f"{name}: {where}.{key} must be a number from {low:g} to {high:g} (got {v})")
            return None
        return float(v)

    def percent(node, key, where):
        v = node.get(key)
        p = parse_chance(v) if isinstance(v, str) else None
        if p is None:
            problems.append(f"{name}: {where}.{key} must be a percentage such as 40% (got {v})")
        return p

    known = {"config", "states", "balance-to-plenty", "blights-per-day", "worsen-weight", "tier-time"}
    for key in doc:
        if key == "plenty-share":
            problems.append(f"{name}: plenty-share is now called balance-to-plenty")
        elif key not in known:
            problems.append(f"{name}: {key} is not a target ({', '.join(sorted(known))})")
    config = doc.get("config", "../autogen/FeastAndFamine")
    states = {}
    for sid in STATES:
        node = (doc.get("states") or {}).get(sid)
        where = f"states.{sid}"
        if not isinstance(node, dict):
            problems.append(f"{name}: {where} is required")
            continue
        for key in map(str, node):
            if key in _RETIRED:
                problems.append(f"{name}: {where}.{key} is no longer used: {_RETIRED[key]}")
            elif key not in ("average-duration", "evaluation", "memory"):
                problems.append(f"{name}: {where}.{key} is not a target (average-duration, evaluation, memory)")
        duration = parse_duration(node.get("average-duration"))
        if duration is None or duration < 60:
            problems.append(f"{name}: {where}.average-duration must be a duration of at least 1m (got {node.get('average-duration')})")
        local: list[str] = []
        evaluation = _timing(node, "evaluation", MIN_EVALUATION_SECONDS, f"{name}: {where}", local)
        if "evaluation" not in node:
            local.append(f"{name}: {where}.evaluation is required, for example {{ min: 15m, typical: 20m, max: 25m }}")
        problems.extend(local)
        memory = number(node, "memory", where, 1.0, 20.0)
        if None not in (duration, evaluation, memory):
            states[sid] = StateTarget(duration, evaluation, memory)
    plenty = percent(doc, "balance-to-plenty", "world")
    blights = number(doc, "blights-per-day", "world", 0.0, 1_000)
    weights = {f: 1.0 for f in FAMINES}
    for f, v in (doc.get("worsen-weight") or {}).items():
        if f not in weights:
            problems.append(f"{name}: worsen-weight.{f} must be one of {', '.join(FAMINES)}")
        elif isinstance(v, bool) or not isinstance(v, (int, float)) or v < 0:
            problems.append(f"{name}: worsen-weight.{f} must be a number of at least 0")
        else:
            weights[str(f)] = float(v)
    tier_time = {t: 1.0 for t in TIER_IDS}
    raw_tiers = doc.get("tier-time")
    if raw_tiers is not None and not isinstance(raw_tiers, dict):
        problems.append(f"{name}: tier-time must be a mapping such as {{ tier_1: 1, tier_2: 1, tier_3: 1 }}")
    for t, v in (raw_tiers if isinstance(raw_tiers, dict) else {}).items():
        if t not in tier_time:
            problems.append(f"{name}: tier-time.{t} must be one of {', '.join(TIER_IDS)}")
        elif isinstance(v, bool) or not isinstance(v, (int, float)) or v <= 0:
            problems.append(f"{name}: tier-time.{t} must be a number above 0 (each tier needs some of the time)")
        else:
            tier_time[str(t)] = float(v)
    if problems:
        raise ConfigError(problems)
    return Targets(config=(file.parent / str(config)).resolve(), states=states, balance_to_plenty=plenty,
                   blights_per_day=blights, worsen_weight=weights, tier_time=tier_time)


# --- solving ---------------------------------------------------------------------------------------

def mean_evaluations(start: float, rise: float, top: float) -> float:
    return survival(Balancing(evaluation=Timing(1, 1, 1), start=start, rise=rise, max=top))[0]


def ramp(start: float, memory: float, evaluations: float) -> tuple[float, float]:
    """(rise, max) for a start chance: the chance reaches memory * start after ``evaluations`` holds."""
    top = min(MAX_CHANCE, memory * start)
    rise = (memory - 1.0) * start / max(1.0, evaluations)
    return rise, top


def _bisect_start(goal: float, f, high: float) -> float:
    """The start chance in (0, high] where f(start) (mean evaluations, falling) equals goal."""
    low = 1e-7
    if f(high) >= goal:
        return high
    for _ in range(200):
        mid = math.sqrt(low * high)   # geometric: chances span orders of magnitude
        if f(mid) > goal:
            low = mid
        else:
            high = mid
    return high


def _round(c: float) -> float:
    return round(c / STEP) * STEP


def solve_state(sid: str, target: StateTarget, warning: Timing | None, notes: list[str]) -> Balancing:
    wait = max(1.0, target.evaluation.mean)
    warn = warning.mean if warning else 0.0
    goal = (target.average_duration - warn) / wait
    fewest = 1.0 / MAX_CHANCE
    if goal < fewest:
        notes.append(f"{NAMES[sid]}: average-duration {format_duration(target.average_duration)} is shorter than one wait "
                     f"({format_duration(wait)}) plus the warning; it changes at almost every evaluation instead")
        goal = fewest
    m = target.memory

    # Continuous solution, then round the ramp and solve the start again for the rounded ramp.
    s = _bisect_start(goal, lambda x: mean_evaluations(x, *ramp(x, m, goal)), MAX_CHANCE / m)
    rise, top = ramp(s, m, goal)
    rise = 0.0 if m <= 1.0 else max(STEP, _round(rise))
    top = min(MAX_CHANCE, max(STEP, _round(top)))
    s = _bisect_start(goal, lambda x: mean_evaluations(x, rise, top), top)
    candidates = {max(STEP, min(top, math.floor(s / STEP) * STEP)), max(STEP, min(top, math.ceil(s / STEP) * STEP))}
    start = min(sorted(candidates), key=lambda x: abs(mean_evaluations(x, rise, top) - goal))
    if m <= 1.0:
        top = start
    to = {SUCCESSORS[sid][0]: 1.0} if len(SUCCESSORS[sid]) == 1 else {}
    return Balancing(evaluation=target.evaluation, start=round(start, 6), rise=round(rise, 6), max=round(top, 6), to=to)


def _split(sid: str, plenty: float, worsen: dict[str, float], rounded: bool) -> dict[str, float]:
    r = _round if rounded else (lambda x: x)
    if sid == "balance":
        p = r(plenty)
        return {"plenty": round(p, 6), "famine_1": round(1.0 - p, 6)}
    if sid in FAMINES:
        w = r(worsen[sid])
        return {"balance": round(1.0 - w, 6), WORSENS_TO[sid]: round(w, 6)}
    return {SUCCESSORS[sid][0]: 1.0}


def solve_tiers(sid: str, b: Balancing, warning: Timing | None, shares: list[float],
                notes: list[str]) -> tuple[float, float] | None:
    """Rounded ages at which tier_2 and tier_3 begin, so each tier gets its share of visit time."""
    visit = ages.visit_length(b, warning)
    if visit is None:
        notes.append(f"{NAMES[sid]} never ends, so its tiers cannot be balanced")
        return None
    t2, t3 = (ages.round_age(t) for t in ages.tier_ages(visit, (shares[0], shares[1], shares[2])))
    if t3 <= t2:
        t3 = t2 + (60.0 if t2 >= 600 else 1.0)
    return t2, t3


def solve(config: Config, targets: Targets) -> Solution:
    notes: list[str] = []
    base = {sid: solve_state(sid, targets.states[sid], config.warning, notes) for sid in STATES}
    for sid in TIERED:
        base[sid].tiers = solve_tiers(sid, base[sid], config.warning, targets.tier_shares(), notes)

    def build(worsen_share: float, rounded: bool) -> dict[str, Balancing]:
        worsen = {f: min(1.0, worsen_share * targets.worsen_weight[f]) for f in FAMINES}
        out = {}
        for sid, b in base.items():
            out[sid] = Balancing(evaluation=b.evaluation, start=b.start, rise=b.rise, max=b.max,
                                 to=_split(sid, targets.balance_to_plenty, worsen, rounded), tiers=b.tiers)
        return out

    def blights(w: float) -> float:
        trial = Config(balancing=build(w, rounded=False), warnings_enabled=config.warnings_enabled,
                       warning_delay=config.warning_delay)
        return analyze(trial, tiers=False).blights_per_day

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
    return Solution(balancing=build(share, rounded=True), worsen_share=share, notes=notes)
