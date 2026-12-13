"""Generate Mode: press Run.

Reads targets.yaml, solves the timing and chances that meet it, writes balancing.yaml into the
configuration folder it names (by default the mod's shipped defaults, ../autogen/FeastAndFamine)
and writes reports/generate.md. Only balancing.yaml is written; it is replaced whole.
"""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from fafgen.run import generate  # noqa: E402

if __name__ == "__main__":
    sys.exit(generate())
