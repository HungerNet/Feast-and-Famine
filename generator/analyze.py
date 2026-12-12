"""Analyze Mode: press Run.

Reads the configuration folder as it is (the one named in targets.yaml, by default the mod's
shipped defaults) and writes reports/analyze.md: how long each state lasts, how far through its
phases a visit gets, how often the world reaches Blight. Changes nothing.
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from fafgen.run import analyze_folder  # noqa: E402

if __name__ == "__main__":
    sys.exit(analyze_folder())