"""Monte Carlo of the mod's own loop (WorldEngine.evaluate): the spread the exact means hide.

Each visit draws every wait from its PERT timing, evaluates with the chance for the evaluations
held so far, holds or changes by the fixed split, and ends with a warning delay on a change. Balance
and Plenty are in tier_1, tier_2 or tier_3 by the visit's age (their `tiers` ages). A fixed seed
keeps reports reproducible; the mod itself never uses a fixed seed.
"""
from __future__ import annotations

import random
from dataclasses import dataclass

from .model import DAY, STATES, SUCCESSORS, Config, Balancing

SEED = 20_261_211


@dataclass
class Visit:
    duration: float
    evaluations: int
    tier: int          # 1-3: the last tier the visit reached by age (meaningful for Balance and Plenty)
    target: str


@dataclass
class StateSpread:
    p10: float
    median: float
    p90: float
    mean: float
    evaluations_mean: float
    tier_reached: list[float]   # share of visits that reached tier_1, tier_2, tier_3
    tier_time: list[float]      # share of the time in the state spent in tier_1, tier_2, tier_3


@dataclass
class WorldSpread:
    days: int
    blights_per_day: float
    days_with_blight: float      # share of days on which Blight began at least once
    famine_episode_p90: float    # p90 length of simulated famine episodes, seconds


def _destination(config: Config, sid: str, u: float) -> str:
    b = config.balancing[sid]
    options = [(t, b.to.get(t, 0.0)) for t in SUCCESSORS[sid] if b.to.get(t, 0.0) > 0]
    if not options:
        options = [(t, 1.0) for t in SUCCESSORS[sid]]
    total = sum(v for _, v in options)
    cumulative = 0.0
    for t, v in options:
        cumulative += v / total
        if u < cumulative:
            return t
    return options[-1][0]


def visit(config: Config, sid: str, rng: random.Random) -> Visit:
    b = config.balancing[sid]
    warning = config.warning
    held = 0
    elapsed = 0.0
    while True:
        elapsed += max(1.0, b.evaluation.sample(rng))
        chance = b.chance(held)
        u = rng.random()
        if u < chance:
            if warning:
                elapsed += warning.sample(rng)
            return Visit(elapsed, held + 1, _tier(b, elapsed), _destination(config, sid, u / chance))
        held += 1
        if held > 1_000_000:
            raise RuntimeError(f"{sid}: a visit did not end after a million evaluations")


def _tier(b: Balancing, age: float) -> int:
    t2, t3 = b.tier_ages()
    return 1 + (age >= t2) + (age >= t3)


def _tier_time(b: Balancing, duration: float) -> list[float]:
    t2, t3 = b.tier_ages()
    return [min(duration, t2), max(0.0, min(duration, t3) - t2), max(0.0, duration - t3)]


def _percentile(sorted_values, q):
    if not sorted_values:
        return float("nan")
    i = min(len(sorted_values) - 1, max(0, int(round(q * (len(sorted_values) - 1)))))
    return sorted_values[i]


def state_spread(config: Config, sid: str, visits: int = 20_000, seed: int = SEED) -> StateSpread:
    rng = random.Random(f"{seed}:{sid}")
    results = [visit(config, sid, rng) for _ in range(visits)]
    durations = sorted(v.duration for v in results)
    reached = [sum(1 for v in results if v.tier >= k) / visits for k in (1, 2, 3)]
    b = config.balancing[sid]
    spent = [0.0, 0.0, 0.0]
    for v in results:
        for i, s in enumerate(_tier_time(b, v.duration)):
            spent[i] += s
    total = sum(spent) or 1.0
    return StateSpread(p10=_percentile(durations, 0.10), median=_percentile(durations, 0.5),
                       p90=_percentile(durations, 0.90), mean=sum(durations) / visits,
                       evaluations_mean=sum(v.evaluations for v in results) / visits, tier_reached=reached,
                       tier_time=[s / total for s in spent])


def world_spread(config: Config, days: int = 3_650, seed: int = SEED) -> WorldSpread:
    """Runs the whole world for ``days`` of active time, starting in Balance."""
    rng = random.Random(f"{seed}:world")
    horizon = days * DAY
    t = 0.0
    sid = "balance"
    blight_days = set()
    blights = 0
    famine_start = None
    famine_lengths = []
    while t < horizon:
        v = visit(config, sid, rng)
        t += v.duration
        if v.target == "famine_1":
            famine_start = t
        if v.target == "balance" and famine_start is not None:
            famine_lengths.append(t - famine_start)
            famine_start = None
        if v.target == "blight" and t < horizon:
            blights += 1
            blight_days.add(int(t // DAY))
        sid = v.target
    famine_lengths.sort()
    return WorldSpread(days=days, blights_per_day=blights / days, days_with_blight=len(blight_days) / days,
                       famine_episode_p90=_percentile(famine_lengths, 0.9))


def spreads(config: Config, visits: int = 20_000) -> dict[str, StateSpread]:
    return {sid: state_spread(config, sid, visits) for sid in STATES}
