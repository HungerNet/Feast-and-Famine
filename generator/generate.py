"""Generate Mode: press Run.

Reads targets.yaml, solves the evaluation timing and phase chances that meet it, writes them into
the configuration folder it names (by default the mod's shipped defaults, ../autogen/FeastAndFamine)
and writes reports/generate.md. Only each state's `evaluation` and each phase's `chances` change;
comments, phases, messages and effects stay as you wrote them.
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from fafgen.run import generate  # noqa: E402

if __name__ == "__main__":
    sys.exit(generate())