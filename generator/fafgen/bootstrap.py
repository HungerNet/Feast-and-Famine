"""Makes ``ruamel.yaml`` importable without a virtual environment or any setup step.

On first use it is installed into ``generator/.packages`` (ignored by git) with the current
interpreter's pip; later runs just add that folder to ``sys.path``. This is what lets
``generate.py`` and ``analyze.py`` run from VS Code's Run button with no arguments.
"""
from __future__ import annotations

import importlib
import subprocess
import sys
from pathlib import Path

PACKAGES = Path(__file__).resolve().parent.parent / ".packages"
REQUIREMENT = "ruamel.yaml>=0.18,<0.20"


def ensure_ruamel() -> None:
    if str(PACKAGES) not in sys.path:
        sys.path.insert(0, str(PACKAGES))
    try:
        importlib.import_module("ruamel.yaml")
        return
    except ImportError:
        pass
    print(f"First run: installing {REQUIREMENT} into {PACKAGES} ...", flush=True)
    PACKAGES.mkdir(parents=True, exist_ok=True)
    cmd = [sys.executable, "-m", "pip", "install", "--quiet", "--disable-pip-version-check", "--no-deps",
           "--target", str(PACKAGES), REQUIREMENT]
    try:
        subprocess.run(cmd, check=True)
    except (OSError, subprocess.CalledProcessError) as e:
        raise SystemExit(
            f"Could not install ruamel.yaml automatically ({e}).\n"
            f"Install it yourself, then run again:\n    {sys.executable} -m pip install \"{REQUIREMENT}\"") from None
    importlib.invalidate_caches()
    importlib.import_module("ruamel.yaml")
