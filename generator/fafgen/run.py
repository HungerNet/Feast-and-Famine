"""The two modes behind generate.py and analyze.py. Neither takes arguments."""
from __future__ import annotations

from pathlib import Path

from . import configio, report
from .markov import analyze
from .model import ConfigError
from .simulate import spreads, world_spread
from .solve import read_targets, solve

HERE = Path(__file__).resolve().parent.parent
TARGETS = HERE / "targets.yaml"
REPORTS = HERE / "reports"


def _write_report(name: str, text: str) -> Path:
    REPORTS.mkdir(exist_ok=True)
    file = REPORTS / f"{name}.md"
    file.write_text(text, encoding="utf-8", newline="\n")
    return file


def _fail(e: ConfigError) -> int:
    print("Nothing was changed. Fix these problems and run again:")
    for p in e.problems:
        print(f"  {p}")
    return 1


def generate(targets_file: Path = TARGETS, write: bool = True, reports: bool = True) -> int:
    """Solve the targets, write the configuration, analyze the files as written."""
    try:
        targets = read_targets(targets_file)
        folder = configio.load(targets.config)
    except ConfigError as e:
        return _fail(e)
    solution = solve(folder.config, targets)
    changed = configio.apply(folder, solution.states)
    if write:
        configio.save(folder, changed)
    # Re-read what was written so the report describes the real files.
    try:
        written = configio.load(targets.config) if write else folder
    except ConfigError as e:
        return _fail(e)
    if not write:
        written.config.states.update(solution.states)
    world = analyze(written.config)
    spread = spreads(written.config) if world.ok else None
    ws = world_spread(written.config) if world.ok else None
    text = report.build("Generate", written.config, targets.config, world, spread, ws, targets, solution,
                        written.warnings, changed)
    file = _write_report("generate", text) if reports else None
    print(report.console("Generate", world, targets, solution, written.warnings, changed, file))
    return 0 if world.ok else 1


def analyze_folder(targets_file: Path = TARGETS, reports: bool = True) -> int:
    """Report on the configuration as it is. targets.yaml only says where it is (and what was wanted)."""
    targets = None
    config_dir = HERE.parent / "autogen" / "FeastAndFamine"
    if targets_file.exists():
        try:
            targets = read_targets(targets_file)
            config_dir = targets.config
        except ConfigError as e:
            print("targets.yaml has problems; analyzing without targets:")
            for p in e.problems:
                print(f"  {p}")
    try:
        folder = configio.load(config_dir)
    except ConfigError as e:
        return _fail(e)
    world = analyze(folder.config)
    spread = spreads(folder.config) if world.ok else None
    ws = world_spread(folder.config) if world.ok else None
    text = report.build("Analyze", folder.config, config_dir, world, spread, ws, targets, None, folder.warnings, None)
    file = _write_report("analyze", text) if reports else None
    print(report.console("Analyze", world, targets, None, folder.warnings, None, file))
    return 0 if world.ok else 1
