"""How long a visit lasts, as a distribution, and the tier ages that split it.

A visit ends at T = S_N + W: the N-th evaluation is the one that changes the state, S_n is the sum
of n waits (each drawn from the state's PERT timing) and W is the warning delay. N depends only on
the chances, never on the waits, so

    P(T = t) = sum_n P(N = n) * P(S_n + W = t),      P(N = n) = R_{n-1} * q_{n-1}

Waits are put on a lattice of 1/40 of the mean wait (about 30 s for Balance) and convolved, which
makes the distribution exact up to that grain. Everything about tiers follows from it:

* a tier begins at a fixed age, so a visit reaches tier_k when T > age_k;
* the time a visit spends in tier_k is min(T, age_{k+1}) - min(T, age_k);
* Generate chooses the ages so that each tier gets its share of the time (equal thirds by
  default): E[min(T, age_2)] = w1 * E[T], E[min(T, age_3)] = (w1 + w2) * E[T].
"""
from __future__ import annotations

import math
from dataclasses import dataclass

from .model import Balancing, Timing

GRAIN = 40          # lattice points per mean wait
TAIL = 1e-12        # stop once a visit this unlikely is still running
TRIM = 1e-18        # drop lattice points with less mass than this


@dataclass
class VisitLength:
    """P(T = k * step) for k = 0, 1, ...: how long one visit lasts, warning included."""
    step: float
    mass: list[float]

    @property
    def mean(self) -> float:
        return sum(p * k for k, p in enumerate(self.mass)) * self.step

    def expected_min(self, t: float) -> float:
        """E[min(T, t)]: the time a visit spends before age t."""
        return sum(p * min(k * self.step, t) for k, p in enumerate(self.mass))

    def survives(self, t: float) -> float:
        """P(T > t): the share of visits still running at age t."""
        return sum(p for k, p in enumerate(self.mass) if k * self.step > t)

    def quantile(self, q: float) -> float:
        total = 0.0
        for k, p in enumerate(self.mass):
            total += p
            if total >= q:
                return k * self.step
        return (len(self.mass) - 1) * self.step


def _beta_pdf(x: float, a: float, b: float) -> float:
    if x <= 0.0:
        return 1.0 if a == 1.0 else 0.0
    if x >= 1.0:
        return 1.0 if b == 1.0 else 0.0
    return x ** (a - 1.0) * (1.0 - x) ** (b - 1.0)


def lattice(t: Timing, step: float) -> tuple[int, list[float]]:
    """(first index, masses): the PERT timing with the mass of [(k-1/2) step, (k+1/2) step) at k * step."""
    if t.max <= t.min:
        return int(round(t.min / step)), [1.0]
    r = t.max - t.min
    a = 1.0 + 4.0 * (t.typical - t.min) / r
    b = 1.0 + 4.0 * (t.max - t.typical) / r
    first = int(math.floor(t.min / step + 0.5))
    last = int(math.floor(t.max / step + 0.5))
    masses = []
    for k in range(first, last + 1):
        lo, hi = max(t.min, (k - 0.5) * step), min(t.max, (k + 0.5) * step)
        if hi <= lo:
            masses.append(0.0)
            continue
        n = 16  # Simpson's rule on the Beta density
        h = (hi - lo) / n
        s = 0.0
        for i in range(n + 1):
            w = 1 if i in (0, n) else (4 if i % 2 else 2)
            s += w * _beta_pdf((lo + i * h - t.min) / r, a, b)
        masses.append(s * h / 3.0)
    total = sum(masses)
    return first, [m / total for m in masses]


def _convolve(off_a: int, a: list[float], off_b: int, b: list[float]) -> tuple[int, list[float]]:
    out = [0.0] * (len(a) + len(b) - 1)
    for i, x in enumerate(a):
        if x:
            for j, y in enumerate(b):
                out[i + j] += x * y
    start, end = 0, len(out)
    while start < end - 1 and out[start] < TRIM:
        start += 1
    while end > start + 1 and out[end - 1] < TRIM:
        end -= 1
    return off_a + off_b + start, out[start:end]


def visit_length(b: Balancing, warning: Timing | None) -> VisitLength | None:
    """The distribution of one visit's length, or None when the state never ends."""
    if b.never:
        return None
    _, q_end = b.settles()
    if q_end <= 0:
        return None
    wait = b.evaluation
    step = max(1e-3, max(1.0, wait.mean) / GRAIN)
    w_off, w_mass = lattice(Timing(max(1.0, wait.min), max(1.0, wait.typical), max(1.0, wait.max)), step)

    ends: dict[int, float] = {}
    s_off, s_mass = 0, [1.0]          # S_0 = 0
    still = 1.0                       # R_n: the visit has held its first n evaluations
    n = 0
    while still > TAIL:
        s_off, s_mass = _convolve(s_off, s_mass, w_off, w_mass)     # S_{n+1}
        p = still * b.chance(n)                                     # it changes at evaluation n + 1
        if p > 0:
            for i, m in enumerate(s_mass):
                ends[s_off + i] = ends.get(s_off + i, 0.0) + p * m
        still *= 1.0 - b.chance(n)
        n += 1
    size = max(ends) + 1
    mass = [ends.get(k, 0.0) for k in range(size)]
    if warning is not None and warning.max > 0:
        v_off, v_mass = lattice(warning, step)
        off, mass = _convolve(0, mass, v_off, v_mass)
        mass = [0.0] * off + mass
    total = sum(mass)
    return VisitLength(step=step, mass=[m / total for m in mass])


def _solve_age(visit: VisitLength, goal: float) -> float:
    """The age t at which E[min(T, t)] = goal (it rises with t)."""
    low, high = 0.0, len(visit.mass) * visit.step
    for _ in range(60):
        mid = (low + high) / 2.0
        if visit.expected_min(mid) < goal:
            low = mid
        else:
            high = mid
    return (low + high) / 2.0


def tier_ages(visit: VisitLength, weights: tuple[float, float, float]) -> tuple[float, float]:
    """Ages (seconds) at which tier_2 and tier_3 begin so the tiers share visit time by ``weights``."""
    total = sum(weights)
    mean = visit.mean
    t2 = _solve_age(visit, mean * weights[0] / total)
    t3 = _solve_age(visit, mean * (weights[0] + weights[1]) / total)
    return t2, t3


def round_age(seconds: float) -> float:
    """Ages are written to the minute (to the second below ten minutes)."""
    grain = 60.0 if seconds >= 600 else 1.0
    return max(grain, round(seconds / grain) * grain)


def tier_split(visit: VisitLength, ages: tuple[float, float]) -> tuple[list[float], list[float]]:
    """([share of visit time in tier_1, tier_2, tier_3], [share of visits that reach each tier])."""
    t2, t3 = ages
    mean = visit.mean
    a, b = visit.expected_min(t2), visit.expected_min(t3)
    time = [a / mean, (b - a) / mean, (mean - b) / mean]
    reach = [1.0, visit.survives(t2), visit.survives(t3)]
    return time, reach
