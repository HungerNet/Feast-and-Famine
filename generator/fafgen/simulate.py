"""Monte Carlo of the mod's own loop (WorldEngine.evaluate): the spread the exact means hide.

Each visit draws every wait from its PERT timing, evaluates with the phase's chances, advances
the phase on a stay (the final phase is sticky) and ends with a warning delay on a change. A
fixed seed keeps reports reproducible; the mod itself never uses a fixed seed.
"""
from __future__ import annotations

import random
from dataclasses import dataclass

from .model import DAY, STATES, Config

SEED = 20_261_211


@dataclass
class Visit:
    duration: float
    evaluations: int
    final_phase: int
    target: str


@dataclass
class StateSpread:
    p10: float
    median: float
    p90: float
    mean: float
    evaluations_mean: float
    phase_reached: list[float]   # share of visits that got at least as far as phase k


@dataclass
class WorldSpread:
    days: int
    blights_per_day: float
    days_with_blight: float      # share of days on which Blight began at least once
    famine_episode_p90: float    # p90 length of simulated famine episodes, seconds


def visit(config: Config, sid: str, rng: random.Random) -> Visit:
    state = config.states[sid]
    last = len(state.phases) - 1
    warning = config.warning(sid)
    k = 0
    elapsed = 0.0
    evaluations = 0
    while True:
        elapsed += max(1.0, state.timing(k).sample(rng))
        evaluations += 1
        u = rng.random()
        cumulative = 0.0
        for target, chance in state.phases[k].chances.items():
            cumulative += chance
            if u < cumulative:
                if warning:
                    elapsed += warning.sample(rng)
                return Visit(elapsed, evaluations, k, target)
        k = min(k + 1, last)
        if evaluations > 1_000_000:
            raise RuntimeError(f"{sid}: a visit did not end after a million evaluations")


def _percentile(sorted_values, q):
    if not sorted_values:
        return float("nan")
    i = min(len(sorted_values) - 1, max(0, int(round(q * (len(sorted_values) - 1)))))
    return sorted_values[i]


def state_spread(config: Config, sid: str, visits: int = 20_000, seed: int = SEED) -> StateSpread:
    rng = random.Random(f"{seed}:{sid}")
    results = [visit(config, sid, rng) for _ in range(visits)]
    durations = sorted(v.duration for v in results)
    phases = len(config.states[sid].phases)
    reached = [sum(1 for v in results if v.final_phase >= k) / visits for k in range(phases)]
    return StateSpread(p10=_percentile(durations, 0.10), median=_percentile(durations, 0.5),
                       p90=_percentile(durations, 0.90), mean=sum(durations) / visits,
                       evaluations_mean=sum(v.evaluations for v in results) / visits, phase_reached=reached)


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
