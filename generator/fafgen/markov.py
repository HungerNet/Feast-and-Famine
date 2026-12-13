"""Exact long-run behaviour of a configuration.

One visit to a state: wait (mean w), evaluate; change with chance q_n = min(max, start + rise*n)
where n is the number of evaluations already held, else hold (n + 1) and wait again. With
R_n = prod_{j<n} (1 - q_j), the chance that a visit holds its first n evaluations:

    E[evaluations] = sum_n R_n          (from N on q_n is constant, so the tail is R_N / q_N)
    E[duration]    = E[evaluations] * w + E[warning]
    P(s -> t)      = to[t]               (the split does not depend on age)

Balance and Plenty are in tier_1 for the first wait, tier_2 for the second (reached with chance
R_1) and tier_3 from then on (reached with chance R_2).

The visits form a semi-Markov chain: the stationary distribution of the jump chain, weighted by
the mean visit lengths, gives each state's share of time and visits per day.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field

from .model import DAY, FAMINES, STATES, SUCCESSORS, TIERED, WORSENS_TO, Balancing, Config


@dataclass
class StateMetrics:
    id: str
    name: str
    evaluations: float           # mean evaluations per visit
    duration: float              # mean visit length in seconds, including the warning
    wait: float                  # mean wait between evaluations
    warning: float               # mean warning delay at the end of a visit
    first_chance: float          # chance of change at the first evaluation
    settled_chance: float        # the chance once it stops rising
    settles_after: int           # evaluations held before the chance stops rising
    reach: list[float]           # R_1, R_2: chance that a visit holds 1 / 2 evaluations (reaches tier_2 / tier_3)
    tier_time: list[float]       # tiered states: share of a visit's evaluations spent in tier_1, tier_2, tier_3
    leave: dict[str, float]      # P(next state = t)

    @property
    def endless(self) -> bool:
        return not math.isfinite(self.duration)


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
    balance_to_plenty: float = math.nan
    worsen: dict[str, float] = field(default_factory=dict)

    @property
    def ok(self) -> bool:
        return not self.problems


def survival(b: Balancing) -> tuple[float, list[float]]:
    """(E[evaluations], [R_0, R_1, R_2, ...up to the point the chance settles]) for one visit."""
    if b.never:
        return math.inf, [1.0, 1.0, 1.0]
    settle, q_end = b.settles()
    if q_end <= 0:
        return math.inf, [1.0, 1.0, 1.0]
    r, total, rs = 1.0, 0.0, []
    for n in range(settle):
        rs.append(r)
        total += r
        r *= 1.0 - b.chance(n)
    # From `settle` on the chance is q_end: a geometric tail.
    total += r / q_end
    tail = r
    while len(rs) < 3:
        rs.append(tail)
        tail *= 1.0 - q_end
    return total, rs


def state_metrics(config: Config, sid: str) -> StateMetrics:
    b: Balancing = config.balancing[sid]
    warning = config.warning
    warn = warning.mean if warning else 0.0
    wait = max(1.0, b.evaluation.mean)
    evaluations, rs = survival(b)
    duration = evaluations * wait + warn if math.isfinite(evaluations) else math.inf
    settle, q_end = b.settles()
    tier_time = []
    if sid in TIERED and math.isfinite(evaluations):
        tier_time = [rs[0] / evaluations, rs[1] / evaluations, (evaluations - rs[0] - rs[1]) / evaluations]
    leave = {t: 0.0 for t in SUCCESSORS[sid]}
    total = sum(v for t, v in b.to.items() if t in leave and v > 0)
    for t in leave:
        leave[t] = (b.to.get(t, 0.0) / total) if total > 0 else 1.0 / len(leave)
    return StateMetrics(id=sid, name=config.name(sid), evaluations=evaluations, duration=duration, wait=wait,
                        warning=warn, first_chance=b.chance(0), settled_chance=q_end, settles_after=settle,
                        reach=[rs[1], rs[2]], tier_time=tier_time, leave=leave)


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
    states = {sid: state_metrics(config, sid) for sid in STATES if sid in config.balancing}
    world = WorldMetrics(states=states)
    missing = [s for s in STATES if s not in config.balancing]
    if missing:
        world.problems.append("missing states: " + ", ".join(missing))
        return world
    endless = [m.name for m in states.values() if m.endless]
    if endless:
        world.problems.append(", ".join(endless) + " never end (the chance of change never rises above 0%)")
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
    world.balance_to_plenty = p["balance"]["plenty"]
    world.worsen = {f: p[f][WORSENS_TO[f]] for f in FAMINES}

    w1, w2, w3 = (world.worsen[f] for f in FAMINES)
    t = {s: states[s].duration for s in STATES}
    world.famine_reaches_blight = w1 * w2 * w3
    world.famine_episode_length = t["famine_1"] + w1 * (t["famine_2"] + w2 * (t["famine_3"] + w3 * t["blight"]))
    return world
