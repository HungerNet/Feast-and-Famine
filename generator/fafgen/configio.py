"""Reads and writes the mod's configuration folder, keeping every comment and every value the
generator does not own.

The generator owns exactly two things: each state's ``evaluation`` timing and each phase's
``chances``. Phase lists, names, flags, a phase's own ``evaluation`` override, effects, boss bar
settings and all comments stay as written.
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path

from . import bootstrap

bootstrap.ensure_ruamel()

from ruamel.yaml import YAML  # noqa: E402
from ruamel.yaml.comments import CommentedMap  # noqa: E402

from .model import (MIN_EVALUATION_SECONDS, NAMES, PHASE_ID, STATES, SUCCESSORS, Config, ConfigError, Phase,  # noqa: E402
                    State, Timing, format_chance, format_duration, parse_chance, parse_duration)

SETTINGS = "settings.yaml"


def state_file(state: str) -> str:
    return f"states/{state}.yaml"


def _yaml() -> YAML:
    y = YAML(typ="rt")
    y.preserve_quotes = True
    y.width = 4096
    y.indent(mapping=2, sequence=4, offset=2)
    return y


@dataclass
class Folder:
    """A loaded folder: the model plus the round-trip documents of the state files."""
    path: Path
    config: Config
    documents: dict[str, CommentedMap]
    texts: dict[str, str]
    warnings: list[str]


# --- reading ---------------------------------------------------------------------------------------

def load(path: Path) -> Folder:
    path = Path(path)
    if not path.is_dir():
        raise ConfigError([f"{path}: the configuration folder does not exist"])
    y = _yaml()
    problems: list[str] = []
    warnings: list[str] = []
    documents: dict[str, CommentedMap] = {}
    texts: dict[str, str] = {}

    settings = _read(y, path / SETTINGS, problems) or {}
    tw = settings.get("transition-warnings") or {}
    warnings_enabled = _bool(tw, "enabled", True, f"{SETTINGS}: transition-warnings", problems)
    delay = _timing(tw, "delay", 0, f"{SETTINGS}: transition-warnings", problems) or Timing(45, 60, 90)
    world = settings.get("world") or {}
    evaluations = _bool(world, "evaluations", True, f"{SETTINGS}: world", problems)

    states: dict[str, State] = {}
    for sid in STATES:
        name = state_file(sid)
        doc = _read(y, path / name, problems)
        if doc is None:
            continue
        documents[sid] = doc
        texts[sid] = (path / name).read_bytes().decode("utf-8")  # keeps CRLF
        state = _state(sid, doc, name, problems, warnings)
        if state is not None:
            states[sid] = state
    if problems:
        raise ConfigError(problems)
    config = Config(states=states, warnings_enabled=warnings_enabled, warning_delay=delay, evaluations_enabled=evaluations)
    return Folder(path=path, config=config, documents=documents, texts=texts, warnings=warnings)


def _read(y: YAML, file: Path, problems: list[str]):
    rel = file.name if file.parent.name != "states" else f"states/{file.name}"
    if not file.exists():
        problems.append(f"{rel}: is missing")
        return None
    try:
        doc = y.load(file.read_text(encoding="utf-8"))
    except Exception as e:  # ruamel raises several error types
        problems.append(f"{rel}: is not valid YAML: {e}")
        return None
    if doc is None:
        return CommentedMap()
    if not isinstance(doc, dict):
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
    at = where + key if where.endswith(" ") else f"{where}.{key}"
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


def _title(pid: str) -> str:
    return " ".join(p[:1].upper() + p[1:] for p in pid.replace("-", "_").split("_") if p)


def _state(sid: str, doc, file: str, problems: list[str], warnings: list[str]) -> State | None:
    where = file + ":"
    local: list[str] = []
    evaluation = _timing(doc, "evaluation", MIN_EVALUATION_SECONDS, file + ": ", local)
    if "evaluation" not in doc:
        local.append(f"{file}: evaluation is required")
    warning = _timing(doc, "transition-warning", 0, file + ": ", local)
    raw = doc.get("phases")
    if not isinstance(raw, list) or not raw:
        local.append(f"{file}: phases must be a list with at least one phase")
        raw = []
    phases: list[Phase] = []
    seen = set()
    for i, p in enumerate(raw):
        at = f"{file}: phases[{i}]"
        if not isinstance(p, dict):
            local.append(f"{at} must be a mapping")
            continue
        pid = str(p.get("id", "")).strip()
        if not PHASE_ID.match(pid):
            local.append(f"{at}.id must be 1-32 lowercase letters, digits, - or _ (got {pid or 'nothing'})")
            continue
        if pid in seen:
            local.append(f"{at}.id is used by another phase of this state: {pid}")
            continue
        seen.add(pid)
        chances = {}
        for target, value in (p.get("chances") or {}).items():
            target = str(target)
            if target not in SUCCESSORS[sid]:
                local.append(f"{at}.chances.{target} is not allowed: {NAMES[sid]} can change to "
                             + " or ".join(SUCCESSORS[sid]))
                continue
            c = parse_chance(value)
            if c is None:
                local.append(f"{at}.chances.{target} must be a percentage such as 6% (got {value})")
                continue
            chances[target] = c
        if sum(chances.values()) > 1 + 1e-9:
            local.append(f"{at}.chances add up to more than 100%")
        phases.append(Phase(id=pid, name=str(p.get("name") or _title(pid)), chances=chances,
                            evaluation=_timing(p, "evaluation", MIN_EVALUATION_SECONDS, at, local),
                            silent=bool(p.get("silent", False)), repeat=bool(p.get("repeat", False))))
    problems.extend(local)
    if local or evaluation is None:
        return None
    if phases and phases[-1].leave <= 0:
        warnings.append(f"{where} the final phase ({phases[-1].id}) has no chance to change: {NAMES[sid]} never ends once there")
    return State(id=sid, name=str(doc.get("name") or NAMES[sid]), evaluation=evaluation, warning=warning, phases=phases)


# --- writing ---------------------------------------------------------------------------------------

def flow(items) -> str:
    return "{ " + ", ".join(f"{k}: {v}" for k, v in items) + " }"


def timing_text(t: Timing) -> str:
    if t.min == t.max:
        return format_duration(t.min)
    return flow([("min", format_duration(t.min)), ("typical", format_duration(t.typical)), ("max", format_duration(t.max))])


def chances_text(sid: str, phase: Phase) -> str:
    return flow([(t, format_chance(phase.chances.get(t, 0.0))) for t in SUCCESSORS[sid]])


_COMMENT = re.compile(r"\s+#.*$")


def _span(lines: list[str], line: int, col: int) -> tuple[int, int, str]:
    """Lines [line, end) holding the value of the key at (line, col), and the trailing comment."""
    head = lines[line]
    after = head[col:].split(":", 1)[1]
    comment = ""
    m = _COMMENT.search(after)
    if m and "{" not in after[m.start():]:
        comment = after[m.start():]
        after = after[:m.start()]
    value = after.strip()
    end = line + 1
    if value.startswith("{") and "}" not in value:          # a flow mapping over several lines
        while end < len(lines):
            closed = "}" in lines[end]
            end += 1
            if closed:
                break
    elif value == "":                                         # a block mapping below the key
        while end < len(lines):
            text = lines[end]
            if text.strip() and (len(text) - len(text.lstrip())) <= col:
                break
            end += 1
        while end > line + 1 and (not lines[end - 1].strip() or lines[end - 1].lstrip().startswith("#")):
            end -= 1
    return line, end, comment


def render(folder: Folder, sid: str, state: State) -> str:
    """The state file's text with this state's timing and chances written in."""
    doc = folder.documents[sid]
    text = folder.texts[sid]
    crlf = "\r\n" in text
    lines = text.replace("\r\n", "\n").split("\n")
    edits = []   # (start, end, replacement lines); applied bottom-up
    line, col = doc.lc.key("evaluation")
    start, end, comment = _span(lines, line, col)
    edits.append((start, end, [" " * col + "evaluation: " + timing_text(state.evaluation) + comment]))
    by_id = {p.id: p for p in state.phases}
    for node in doc["phases"]:
        phase = by_id[str(node["id"])]
        new = chances_text(sid, phase)
        if "chances" in node:
            line, col = node.lc.key("chances")
            start, end, comment = _span(lines, line, col)
            edits.append((start, end, [" " * col + "chances: " + new + comment]))
        else:
            anchor = "name" if "name" in node else "id"
            line, col = node.lc.key(anchor)
            _, end, _ = _span(lines, line, col)
            edits.append((end, end, [" " * col + "chances: " + new]))
    for start, end, replacement in sorted(edits, key=lambda e: e[0], reverse=True):
        lines[start:end] = replacement
    out = "\n".join(lines)
    return out.replace("\n", "\r\n") if crlf else out


def apply(folder: Folder, solved: dict[str, State]) -> list[str]:
    """Renders the solved timing and chances into the folder's texts; returns the files that change."""
    changed = []
    for sid, state in solved.items():
        new = render(folder, sid, state)
        if new != folder.texts[sid]:
            folder.texts[sid] = new
            changed.append(state_file(sid))
    return changed


def save(folder: Folder, files: list[str]) -> None:
    for sid, text in folder.texts.items():
        name = state_file(sid)
        if name in files:
            (folder.path / name).write_text(text, encoding="utf-8", newline="")