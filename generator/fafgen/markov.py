"""Exact long-run behaviour of a configuration.

One visit to a state walks its phases: phase k waits (mean w_k), then evaluates and leaves with
chance q_k (split over destinations by the phase's chances), or stays and moves to phase k+1. The
final phase repeats until the world leaves. With R_k = prod_{j<k} (1 - q_j), the chance of reaching
phase k:

    E[evaluations] = sum_{k<P-1} R_k            + R_{P-1} / q_{P-1}
    E[duration]    = sum_{k<P-1} R_k * w_k      + R_{P-1} * w_{P-1} / q_{P-1}   + E[warning]
    P(s -> t)      = sum_{k<P-1} R_k * c_{k,t}  + R_{P-1} * c_{P-1,t} / q_{P-1}

The visits form a semi-Markov chain: the stationary distribution of the embedded jump chain,
weighted by the mean visit lengths, gives each state's share of time and visits per day.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field

from .model import DAY, FAMINES, STATES, SUCCESSORS, WORSENS_TO, Config, State


@dataclass
class StateMetrics:
    id: str
    name: str
    phases: int
    evaluations: float           # mean evaluations per visit
    duration: float              # mean visit length in seconds, including the warning
    warning: float               # mean warning delay at the end of a visit
    reach: list[float]           # chance that a visit reaches phase k
    leave: dict[str, float]      # P(next state = t)

    @property
    def endless(self) -> bool:
        return not math.isfinite(self.duration)

    @property
    def reach_final(self) -> float:
        return self.reach[-1]


@dataclass
class WorldMetrics:
    states: dict[str, StateMetrics]
    problems: list[str] = field(default_factory=list)
    stationary: dict[str, float] = field(default_factory=dict)
    time_share: dict[str, float] = field(default_factory=dict)
    visits_per_day: dict[str, float] = field(default_factory=dict)
    blights_per_day: float = math.nan
    famine_episodes_per_day: float = math.nan
    famine_episode_length: float = math.nan
    famine_reaches_blight: float = math.nan
    plenty_share: float = math.nan
    worsen: dict[str, float] = field(default_factory=dict)

    @property
    def ok(self) -> bool:
        return not self.problems


def state_metrics(config: Config, sid: str) -> StateMetrics:
    state: State = config.states[sid]
    warning = config.warning(sid)
    warn = warning.mean if warning else 0.0
    count = len(state.phases)
    reach = []
    leave = {t: 0.0 for t in SUCCESSORS[sid]}
    r = 1.0
    evaluations = waited = 0.0
    for k, phase in enumerate(state.phases):
        w = max(1.0, state.timing(k).mean)
        q = phase.leave
        reach.append(r)
        if k < count - 1:
            evaluations += r
            waited += r * w
            for t, c in phase.chances.items():
                leave[t] += r * c
            r *= 1.0 - q
        elif q <= 0:
            evaluations = waited = math.inf
        else:
            evaluations += r / q
            waited += r * w / q
            for t, c in phase.chances.items():
                leave[t] += r * c / q
    duration = waited + warn if math.isfinite(waited) else math.inf
    return StateMetrics(id=sid, name=state.name, phases=count, evaluations=evaluations, duration=duration,
                        warning=warn, reach=reach, leave=leave)


def _stationary(p: dict[str, dict[str, float]]) -> dict[str, float]:
    """Solves pi = pi P, sum(pi) = 1 by Gaussian elimination (six states)."""
    n = len(STATES)
    index = {s: i for i, s in enumerate(STATES)}
    a = [[0.0] * (n + 1) for _ in range(n)]
    for j, target in enumerate(STATES):          # row j: sum_i pi_i P(i -> j) - pi_j = 0
        for source in STATES:
            a[j][index[source]] += p[source].get(target, 0.0)
        a[j][j] -= 1.0
    a[n - 1] = [1.0] * n + [1.0]                 # replace one equation by normalisation
    for col in range(n):
        pivot = max(range(col, n), key=lambda r: abs(a[r][col]))
        if abs(a[pivot][col]) < 1e-15:
            raise ArithmeticError("the transition chain has no unique stationary distribution")
        a[col], a[pivot] = a[pivot], a[col]
        for r in range(n):
            if r != col and a[r][col] != 0.0:
                f = a[r][col] / a[col][col]
                for c in range(col, n + 1):
                    a[r][c] -= f * a[col][c]
    return {s: a[index[s]][n] / a[index[s]][index[s]] for s in STATES}


def analyze(config: Config) -> WorldMetrics:
    states = {sid: state_metrics(config, sid) for sid in STATES if sid in config.states}
    world = WorldMetrics(states=states)
    missing = [s for s in STATES if s not in config.states]
    if missing:
        world.problems.append("missing states: " + ", ".join(missing))
        return world
    endless = [m.name for m in states.values() if m.endless]
    if endless:
        world.problems.append(", ".join(endless) + " never end once the final phase is reached "
                              "(the final phase has no chance to change)")
        return world
    if not config.evaluations_enabled:
        world.problems.append("evaluations are off in settings.yaml (world.evaluations: false): the world never changes")

    p = {sid: m.leave for sid, m in states.items()}
    try:
        pi = _stationary(p)
    except ArithmeticError as e:
        world.problems.append(str(e))
        return world
    cycle = sum(pi[s] * states[s].duration for s in STATES)
    world.stationary = pi
    world.time_share = {s: pi[s] * states[s].duration / cycle for s in STATES}
    world.visits_per_day = {s: pi[s] * DAY / cycle for s in STATES}
    world.blights_per_day = world.visits_per_day["blight"]
    world.famine_episodes_per_day = world.visits_per_day["balance"] * p["balance"]["famine_1"]
    world.plenty_share = p["balance"]["plenty"] / max(1e-300, p["balance"]["plenty"] + p["balance"]["famine_1"])
    world.worsen = {f: p[f][WORSENS_TO[f]] for f in FAMINES}

    w1, w2, w3 = (world.worsen[f] for f in FAMINES)
    t = {s: states[s].duration for s in STATES}
    world.famine_reaches_blight = w1 * w2 * w3
    world.famine_episode_length = t["famine_1"] + w1 * (t["famine_2"] + w2 * (t["famine_3"] + w3 * t["blight"]))
    return world
