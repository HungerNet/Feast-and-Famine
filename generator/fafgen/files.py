"""Reads the mod's configuration folder and writes ``balancing.yaml``.

The generator owns one file, ``balancing.yaml``, and writes it whole (the same input always gives
the same bytes). It only reads ``settings.yaml`` (the warning delay; whether evaluations run) and
the names in ``states/<state>.yaml`` (for reports). It never writes anything else.

The checks on ``balancing.yaml`` are the mod's own (ConfigLoader.java), so a file the generator
accepts is a file the mod accepts.
"""
from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path

from . import bootstrap

bootstrap.ensure_ruamel()

from ruamel.yaml import YAML  # noqa: E402

from .model import (MIN_EVALUATION_SECONDS, NAMES, STATES, SUCCESSORS, TIER_IDS, TIERED, Balancing,  # noqa: E402
                    Config, ConfigError, Timing, describe_duration, format_chance, format_duration, parse_chance,
                    parse_duration)

SETTINGS = "settings.yaml"
BALANCING = "balancing.yaml"


def state_file(state: str) -> str:
    return f"states/{state}.yaml"


def yaml() -> YAML:
    return YAML(typ="safe", pure=True)


@dataclass
class Folder:
    path: Path
    config: Config
    warnings: list[str]


# --- reading ---------------------------------------------------------------------------------------

def load(path: Path, require_balancing: bool = True) -> Folder:
    """Loads the folder. Without ``require_balancing`` a missing balancing.yaml is allowed (Generate writes it)."""
    path = Path(path)
    if not path.is_dir():
        raise ConfigError([f"{path}: the configuration folder does not exist"])
    problems: list[str] = []
    warnings: list[str] = []

    settings = _read(path / SETTINGS, SETTINGS, problems) or {}
    tw = settings.get("transition-warnings") or {}
    warnings_enabled = _bool(tw, "enabled", True, f"{SETTINGS}: transition-warnings", problems)
    delay = _timing(tw, "delay", 0, f"{SETTINGS}: transition-warnings", problems) or Timing(45, 60, 90)
    world = settings.get("world") or {}
    evaluations = _bool(world, "evaluations", True, f"{SETTINGS}: world", problems)

    names, tier_names = {}, {}
    for sid in STATES:
        doc = _read(path / state_file(sid), state_file(sid), [], quiet=True) or {}
        names[sid] = str(doc.get("name") or NAMES[sid])
        if sid in TIERED:
            tiers = doc.get("tiers") if isinstance(doc.get("tiers"), dict) else {}
            found = []
            for i, t in enumerate(TIER_IDS):
                node = tiers.get(t)
                name = node.get("name") if isinstance(node, dict) else None
                found.append(str(name or ("Young", "Aging", "Old")[i]))
            tier_names[sid] = found

    balancing: dict[str, Balancing] = {}
    if (path / BALANCING).exists() or require_balancing:
        doc = _read(path / BALANCING, BALANCING, problems)
        if doc is not None:
            balancing = parse_balancing(doc, problems, warnings)
    if problems:
        raise ConfigError(problems)
    config = Config(balancing=balancing, names=names, tier_names=tier_names, warnings_enabled=warnings_enabled,
                    warning_delay=delay, evaluations_enabled=evaluations)
    return Folder(path=path, config=config, warnings=warnings)


def _read(file: Path, rel: str, problems: list[str], quiet: bool = False):
    if not file.exists():
        if not quiet:
            problems.append(f"{rel}: is missing")
        return None
    try:
        doc = yaml().load(file.read_text(encoding="utf-8"))
    except Exception as e:  # ruamel raises several error types
        if not quiet:
            problems.append(f"{rel}: is not valid YAML: {e}")
        return None
    if doc is None:
        return {}
    if not isinstance(doc, dict):
        if not quiet:
            problems.append(f"{rel}: must be a YAML mapping")
        return None
    return doc


def _bool(node, key, default, where, problems):
    if key not in node or node[key] is None:
        return default
    if isinstance(node[key], bool):
        return node[key]
    problems.append(f"{where}.{key} must be true or false")
    return default


def _timing(node, key, floor, where, problems) -> Timing | None:
    if key not in node or node[key] is None:
        return None
    value = node[key]
    at = f"{where}.{key}"
    if isinstance(value, str):
        s = parse_duration(value)
        if s is None:
            problems.append(f"{at} must be a duration with units, such as 90s, 20m or 1h 30m (got {value})")
            return None
        if s < floor:
            problems.append(f"{at} must be at least {format_duration(floor)}")
            return None
        return Timing(s, s, s)
    if not isinstance(value, dict):
        problems.append(f"{at} must be a duration or {{ min, typical, max }} (got {value})")
        return None
    parts = {}
    for part in ("min", "typical", "max"):
        if part not in value:
            problems.append(f"{at}.{part} is required")
            return None
        s = parse_duration(value[part])
        if s is None:
            problems.append(f"{at}.{part} must be a duration with units (got {value[part]})")
            return None
        parts[part] = s
    if parts["min"] < floor:
        problems.append(f"{at}.min must be at least {format_duration(floor)}")
        return None
    if not parts["min"] <= parts["typical"] <= parts["max"]:
        problems.append(f"{at} must have min <= typical <= max")
        return None
    return Timing(parts["min"], parts["typical"], parts["max"])


def _chance(node, key, at, problems) -> float | None:
    value = node.get(key)
    c = parse_chance(value) if isinstance(value, str) else None
    if c is None:
        problems.append(f"{at}.{key} must be a percentage from 0% to 100%, such as 6% (got {value})")
    return c


def parse_balancing(doc: dict, problems: list[str], warnings: list[str]) -> dict[str, Balancing]:
    """balancing.yaml, checked as the mod checks it."""
    out: dict[str, Balancing] = {}
    p = lambda m: problems.append(f"{BALANCING}: {m}")  # noqa: E731
    for key in doc:
        if str(key) not in STATES:
            warnings.append(f"{BALANCING}: {key} is not a known setting and is ignored")
    for sid in STATES:
        node = doc.get(sid)
        if not isinstance(node, dict):
            p(f"{sid} is missing (every state needs evaluation and change)")
            continue
        local: list[str] = []
        evaluation = _timing(node, "evaluation", MIN_EVALUATION_SECONDS, f"{BALANCING}: {sid}", local)
        if "evaluation" not in node:
            local.append(f"{BALANCING}: {sid}.evaluation is required, for example evaluation: {{ min: 15m, typical: 20m, max: 25m }}")
        change = node.get("change")
        start, rise, top = 0.0, 0.0, 1.0
        if not isinstance(change, dict):
            local.append(f"{BALANCING}: {sid}.change is required, for example change: {{ start: 5%, rise: 1.5%, max: 20% }}")
        else:
            at = f"{BALANCING}: {sid}.change"
            if "start" not in change:
                local.append(f"{at}.start is required: the chance of change at the first evaluation, such as 5%")
            else:
                start = _chance(change, "start", at, local) or 0.0
            if "rise" in change:
                rise = _chance(change, "rise", at, local) or 0.0
            if "max" in change:
                top = _chance(change, "max", at, local)
                top = 1.0 if top is None else top
            if start > top + 1e-9:
                local.append(f"{at}.start is more than max ({format_chance(top)})")
        to: dict[str, float] = {}
        succ = SUCCESSORS[sid]
        raw_to = node.get("to")
        if raw_to is None:
            if len(succ) == 1:
                to = {succ[0]: 1.0}
            else:
                local.append(f"{BALANCING}: {sid}.to is required: where a change goes, such as to: "
                             f"{{ {succ[0]}: 50%, {succ[1]}: 50% }}")
        elif not isinstance(raw_to, dict):
            local.append(f"{BALANCING}: {sid}.to must be a mapping of states to shares")
        else:
            for t, value in raw_to.items():
                t = str(t)
                if t not in STATES:
                    local.append(f"{BALANCING}: {sid}.to.{t} is not a state ({', '.join(STATES)})")
                    continue
                if t not in succ:
                    local.append(f"{BALANCING}: {sid}.to.{t} is not allowed: {NAMES[sid]} can only change to "
                                 + " or ".join(succ))
                    continue
                c = _chance(raw_to, t, f"{BALANCING}: {sid}.to", local)
                if c is not None:
                    to[t] = c
            if not raw_to:
                example = ", ".join(f"{t}: {100 // len(succ)}%" for t in succ)
                local.append(f"{BALANCING}: {sid}.to is empty: say where a change goes, such as to: {{ {example} }}")
            if to and abs(sum(to.values()) - 1.0) > 0.0005:
                local.append(f"{BALANCING}: {sid}.to adds up to {format_chance(sum(to.values()))}; the shares must add up to 100%")
        tiers = _tier_ages(sid, node, evaluation, local, warnings) if evaluation is not None else None
        problems.extend(local)
        if local or evaluation is None:
            continue
        b = Balancing(evaluation=evaluation, start=start, rise=rise, max=top, to=to, tiers=tiers)
        if b.never:
            warnings.append(f"{BALANCING}: {sid}: the chance of change is always 0%, so {NAMES[sid]} never changes on its own")
        out[sid] = b
    return out


def _tier_ages(sid: str, node: dict, evaluation: Timing, problems: list[str],
               warnings: list[str]) -> tuple[float, float] | None:
    """``tiers: { tier_2: 1h, tier_3: 2h 30m }``, checked as ConfigLoader.tierAges checks it."""
    at = f"{BALANCING}: {sid}.tiers"
    if sid not in TIERED:
        if "tiers" in node:
            problems.append(f"{at} is not used: {NAMES[sid]} has no tiers (only balance and plenty do). Remove it.")
        return None
    fallback = (evaluation.mean, 2 * evaluation.mean)
    if "tiers" not in node:
        warnings.append(f"{BALANCING}: {sid}.tiers is missing, so {NAMES[sid]} grows older after "
                        f"{describe_duration(fallback[0])} and {describe_duration(fallback[1])}. Run the generator, "
                        "or add tiers: { tier_2: <age>, tier_3: <age> }, to give each tier its share of a visit.")
        return fallback
    raw = node["tiers"]
    if not isinstance(raw, dict):
        problems.append(f"{at} must be a mapping, such as tiers: {{ tier_2: 1h, tier_3: 2h 30m }}")
        return fallback
    for key in map(str, raw):
        if key == "tier_1":
            problems.append(f"{at}.tier_1 is not needed: tier_1 always begins when the state begins")
        elif key not in ("tier_2", "tier_3"):
            problems.append(f"{at}.{key} is not a tier (tier_2, tier_3)")
    ages = []
    for tid in ("tier_2", "tier_3"):
        if tid not in raw:
            problems.append(f"{at}.{tid} is required: the age at which {NAMES[sid]} enters {tid}, such as 1h")
            ages.append(None)
            continue
        s = parse_duration(raw[tid])
        if s is None:
            problems.append(f"{at}.{tid} must be a duration with units, such as 90s, 20m or 1h 30m (got {raw[tid]})")
        ages.append(s)
    t2, t3 = ages
    if t2 is None or t3 is None:
        return fallback
    if t2 <= 0:
        problems.append(f"{at}.tier_2 must be longer than 0s")
        return fallback
    if t3 <= t2:
        problems.append(f"{at}.tier_3 must be later than tier_2 ({describe_duration(t2)})")
        return fallback
    return t2, t3


# --- writing ---------------------------------------------------------------------------------------

HEADER = """\
# Feast & Famine balancing: how long each state lasts and where it goes.
#
# Written by the generator (generator/generate.py) from generator/targets.yaml. Editing it by
# hand is fine, but the next Generate replaces the whole file: if you use the generator, change
# targets.yaml instead. generator/analyze.py reports what this file does without changing it.
#
# Every state has the same three keys:
#   evaluation   how long the world waits before it reconsiders. A new wait is drawn each time,
#                between min and max and most often near typical (active server time).
#   change       the chance that an evaluation changes the state: start at the first evaluation,
#                plus rise for every evaluation the state has already held, never above max.
#                This is the state's memory: the longer a state lasts, the likelier it ends.
#   to           where a change goes (the shares add up to 100%). The split does not depend on
#                age. Plenty and Blight always return to Balance, so they have none.
#
# Balance and Plenty also have tiers: the ages (active time in the state) at which tier_2 and
# tier_3 begin; tier_1 begins with the state. The generator picks them so each tier gets its share
# of the time players spend in the state (generator/targets.yaml tier-time, even by default).
# Tiers are presentation only (names and messages in states/<state>.yaml): they change no chance.
#
# Nothing about the future is decided in advance: each evaluation is a fresh draw at that moment.
#
# Players never see these numbers.
"""


def flow(items) -> str:
    return "{ " + ", ".join(f"{k}: {v}" for k, v in items) + " }"


def timing_text(t: Timing) -> str:
    if t.min == t.max:
        return format_duration(t.min)
    return flow([("min", format_duration(t.min)), ("typical", format_duration(t.typical)), ("max", format_duration(t.max))])


def _about(seconds: float) -> str:
    """A duration for a comment: to 5 minutes from an hour up, else to the minute."""
    grain = 300 if seconds >= 3_600 else 60
    return describe_duration(max(grain, round(seconds / grain) * grain))


def render(config: Config, durations: dict[str, float] | None = None) -> str:
    """The whole balancing.yaml for ``config.balancing``. ``durations`` adds an "about ..." line per state."""
    out = [HEADER]
    for sid in STATES:
        b = config.balancing[sid]
        about = f": about {_about(durations[sid])} per visit" if durations and sid in durations else ""
        out.append(f"# {config.name(sid)}{about}")
        out.append(f"{sid}:")
        out.append(f"  evaluation: {timing_text(b.evaluation)}")
        change = [("start", format_chance(b.start))]
        if b.rise > 0:
            change.append(("rise", format_chance(b.rise)))
        if b.max < 1.0:
            change.append(("max", format_chance(b.max)))
        out.append(f"  change: {flow(change)}")
        if len(SUCCESSORS[sid]) > 1:
            out.append(f"  to: {flow([(t, format_chance(b.to.get(t, 0.0))) for t in SUCCESSORS[sid]])}")
        if sid in TIERED and b.tiers:
            out.append(f"  tiers: {flow([('tier_2', format_duration(b.tiers[0])), ('tier_3', format_duration(b.tiers[1]))])}")
        out.append("")
    return "\n".join(out)


def write_balancing(path: Path, text: str) -> bool:
    """Writes balancing.yaml if it differs; True when the file changed."""
    file = Path(path) / BALANCING
    old = file.read_bytes().decode("utf-8") if file.exists() else None
    if old is not None and old.replace("\r\n", "\n") == text:
        return False
    file.write_text(text, encoding="utf-8", newline="\n")
    return True
