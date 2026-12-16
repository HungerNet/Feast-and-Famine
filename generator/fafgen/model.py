"""The configuration model and value grammar, mirroring the mod (common/config/*.java).

Durations always carry units (``90s``, ``20m``, ``1h 30m``, ``1.5h``); chances are percentages
(``6%``, ``12.5%``). The transition graph is a game rule and is fixed, exactly as in
``WorldState.java``.

One rule moves the world, the same for every state (``balancing.yaml``):

* the world waits (a fresh draw from ``evaluation``), then evaluates;
* it changes with chance ``min(max, start + rise * held)``, where ``held`` is the number of
  evaluations this visit has already held: the state's memory;
* a change goes to a destination by the fixed split ``to``, then follows a warning delay.

Balance and Plenty show their age as tier_1, tier_2, tier_3: a tier begins at a fixed age
(``tiers: { tier_2: 1h, tier_3: 2h 30m }``). That is presentation only: it changes nothing above.
"""
from __future__ import annotations

import math
import re
from dataclasses import dataclass, field

STATES = ("plenty", "balance", "famine_1", "famine_2", "famine_3", "blight")
NAMES = {"plenty": "Plenty", "balance": "Balance", "famine_1": "Famine I", "famine_2": "Famine II",
         "famine_3": "Famine III", "blight": "Blight"}
SUCCESSORS = {
    "plenty": ("balance",),
    "balance": ("plenty", "famine_1"),
    "famine_1": ("balance", "famine_2"),
    "famine_2": ("balance", "famine_3"),
    "famine_3": ("balance", "blight"),
    "blight": ("balance",),
}
#: Where each famine stage worsens to.
WORSENS_TO = {"famine_1": "famine_2", "famine_2": "famine_3", "famine_3": "blight"}
FAMINES = ("famine_1", "famine_2", "famine_3")
#: States that show their age as three tiers.
TIERED = ("plenty", "balance")
TIER_IDS = ("tier_1", "tier_2", "tier_3")

DAY = 86_400.0
MIN_EVALUATION_SECONDS = 1.0

_DURATION = re.compile(r"^\s*(?:\d+(?:\.\d+)?\s*[dhms]\s*)+$")
_DURATION_PART = re.compile(r"(\d+(?:\.\d+)?)\s*([dhms])")
_PERCENT = re.compile(r"^\s*(\d+(?:\.\d+)?)\s*%\s*$")
_UNIT = {"d": 86_400, "h": 3_600, "m": 60, "s": 1}


class ConfigError(ValueError):
    """One or more problems, each naming its file and key path."""

    def __init__(self, problems):
        self.problems = list(problems)
        super().__init__("\n".join(self.problems))


# --- grammar -------------------------------------------------------------------------------------

def parse_duration(text) -> float | None:
    """Seconds in ``1h 30m``; None when it does not follow the grammar (a bare number is rejected)."""
    if not isinstance(text, str):
        return None
    value = text.lower()
    if not _DURATION.match(value):
        return None
    return float(sum(float(n) * _UNIT[u] for n, u in _DURATION_PART.findall(value)))


def parse_chance(text) -> float | None:
    """``6%`` as 0.06; None when it is not a percentage from 0% to 100%."""
    if not isinstance(text, str):
        return None
    m = _PERCENT.match(text)
    if not m:
        return None
    percent = float(m.group(1))
    return None if percent > 100.0 else percent / 100.0


def format_duration(seconds: float) -> str:
    """Whole seconds written for people: ``15m``, ``17m 30s``, ``2h 5m``, ``1d 2h``."""
    s = max(0, int(round(seconds)))
    parts = []
    for unit, size in (("d", 86_400), ("h", 3_600), ("m", 60), ("s", 1)):
        if s >= size:
            parts.append(f"{s // size}{unit}")
            s %= size
    return " ".join(parts) or "0s"


def describe_duration(seconds: float) -> str:
    """Rounded for reports (two units at most), like ``Units.describeSeconds``."""
    if not math.isfinite(seconds):
        return "never"
    s = max(0, int(round(seconds)))
    d, h, m, sec = s // 86_400, (s % 86_400) // 3_600, (s % 3_600) // 60, s % 60
    if d:
        return f"{d}d" if h == 0 else f"{d}d {h}h"
    if h:
        return f"{h}h" if m == 0 else f"{h}h {m}m"
    if m:
        return f"{m}m" if sec == 0 else f"{m}m {sec}s"
    return f"{sec}s"


def format_chance(probability: float) -> str:
    """A probability as a percentage with at most one decimal: ``6%``, ``12.5%``."""
    text = f"{probability * 100.0:.1f}".rstrip("0").rstrip(".")
    return text + "%"


# --- model ---------------------------------------------------------------------------------------

@dataclass(frozen=True)
class Timing:
    """A wait drawn from a PERT distribution on [min, max] with its mode at ``typical``."""
    min: float
    typical: float
    max: float

    def __post_init__(self):
        if not (0 <= self.min <= self.typical <= self.max):
            raise ValueError("min <= typical <= max is required")

    @property
    def mean(self) -> float:
        return (self.min + 4 * self.typical + self.max) / 6.0

    def sample(self, rng) -> float:
        r = self.max - self.min
        if r <= 0:
            return self.min
        a = 1 + 4 * (self.typical - self.min) / r
        b = 1 + 4 * (self.max - self.typical) / r
        return self.min + rng.betavariate(a, b) * r

    def describe(self) -> str:
        if self.min == self.max:
            return describe_duration(self.min)
        return f"{describe_duration(self.min)} to {describe_duration(self.max)}, usually about {describe_duration(self.typical)}"


@dataclass
class Balancing:
    """One state's entry in balancing.yaml.

    ``tiers`` (Balance and Plenty): the ages in seconds at which tier_2 and tier_3 begin.
    """
    evaluation: Timing
    start: float
    rise: float = 0.0
    max: float = 1.0
    to: dict[str, float] = field(default_factory=dict)
    tiers: tuple[float, float] | None = None

    def tier_ages(self) -> tuple[float, float]:
        """The tier ages, or the mod's fallback when none are written: one and two mean waits."""
        if self.tiers:
            return self.tiers
        wait = max(1.0, self.evaluation.mean)
        return wait, 2 * wait

    def chance(self, held: int) -> float:
        return max(0.0, min(self.max, self.start + self.rise * max(0, held)))

    @property
    def never(self) -> bool:
        return self.max <= 0 or (self.start <= 0 and self.rise <= 0)

    def settles(self) -> tuple[int, float]:
        """(N, q): from evaluation N on, the chance of change no longer moves and is q."""
        if self.rise <= 0:
            return 0, self.chance(0)
        n = max(0, math.ceil((self.max - self.start) / self.rise - 1e-12))
        return n, self.chance(n)


@dataclass
class Config:
    balancing: dict[str, Balancing]
    names: dict[str, str] = field(default_factory=lambda: dict(NAMES))
    tier_names: dict[str, list[str]] = field(default_factory=dict)
    warnings_enabled: bool = True
    warning_delay: Timing = Timing(45, 60, 90)
    evaluations_enabled: bool = True

    @property
    def warning(self) -> Timing | None:
        """The warning delay before a change, or None when warnings are off."""
        return self.warning_delay if self.warnings_enabled else None

    def name(self, sid: str) -> str:
        return self.names.get(sid, NAMES[sid])

    def tiers(self, sid: str) -> list[str]:
        return self.tier_names.get(sid) or ["Young", "Aging", "Old"]
