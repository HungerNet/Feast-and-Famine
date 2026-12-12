"""Generator tests: python -m unittest discover -s tests   (from generator/)."""
from __future__ import annotations

import math
import re
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

GENERATOR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(GENERATOR))

from fafgen import configio, run  # noqa: E402
from fafgen.markov import analyze  # noqa: E402
from fafgen.model import (STATES, Timing, format_chance, format_duration, parse_chance,  # noqa: E402
                          parse_duration)
from fafgen.simulate import state_spread, world_spread  # noqa: E402
from fafgen.solve import mean_evaluations, read_targets, solve  # noqa: E402

SHIPPED = GENERATOR.parent / "autogen" / "FeastAndFamine"


class Workspace:
    """A copy of the shipped folder and targets.yaml pointing at it."""

    def __init__(self, targets_text: str | None = None):
        self.tmp = Path(tempfile.mkdtemp(prefix="fafgen-"))
        self.config = self.tmp / "config"
        shutil.copytree(SHIPPED, self.config)
        text = targets_text or (GENERATOR / "targets.yaml").read_text(encoding="utf-8")
        text = text.replace("config: ../autogen/FeastAndFamine", "config: config")
        self.targets = self.tmp / "targets.yaml"
        self.targets.write_text(text, encoding="utf-8")

    def close(self):
        shutil.rmtree(self.tmp, ignore_errors=True)


class GrammarTest(unittest.TestCase):
    """The same rules as UnitsAndTimingTest.java."""

    def test_durations_need_units(self):
        self.assertEqual(parse_duration("90s"), 90)
        self.assertEqual(parse_duration("1h 30m"), 5400)
        self.assertEqual(parse_duration("1.5h"), 5400)
        self.assertEqual(parse_duration("1d 2h"), 93600)
        self.assertEqual(parse_duration(" 1M 5S "), 65)
        for bad in ("90", "10 minutes", "", None, "-5m", 5):
            self.assertIsNone(parse_duration(bad), bad)

    def test_chances_are_percentages(self):
        self.assertAlmostEqual(parse_chance("12.5%"), 0.125)
        self.assertEqual(parse_chance("0%"), 0.0)
        for bad in ("0.06", "101%", "-1%", 6, None):
            self.assertIsNone(parse_chance(bad), bad)

    def test_writing_reads_back(self):
        for s in (1, 59, 60, 61, 1110, 3600, 3661, 93600, 90061):
            self.assertEqual(parse_duration(format_duration(s)), s)
        self.assertEqual(format_duration(1110), "18m 30s")
        for p in (0.001, 0.06, 0.125, 0.333, 1.0):
            self.assertAlmostEqual(parse_chance(format_chance(p)), round(p * 1000) / 1000)
        self.assertEqual(format_chance(0.06), "6%")

    def test_pert_mean(self):
        self.assertAlmostEqual(Timing(10, 15, 30).mean, (10 + 60 + 30) / 6)
        self.assertEqual(Timing(20, 20, 20).variance, 0)


class ModelTest(unittest.TestCase):
    """The exact model agrees with a simulation of the mod's own loop."""

    @classmethod
    def setUpClass(cls):
        cls.config = configio.load(SHIPPED).config
        cls.world = analyze(cls.config)

    def test_exact_means_match_simulation(self):
        for sid in STATES:
            exact = self.world.states[sid]
            sim = state_spread(self.config, sid, visits=40_000, seed=7)
            self.assertLess(abs(sim.mean - exact.duration) / exact.duration, 0.02, sid)
            self.assertLess(abs(sim.evaluations_mean - exact.evaluations) / exact.evaluations, 0.02, sid)
            self.assertAlmostEqual(sim.phase_reached[-1], exact.reach_final, delta=0.01, msg=sid)
            self.assertLessEqual(sim.p10, sim.median)
            self.assertLessEqual(sim.median, sim.p90)

    def test_world_rates_match_simulation(self):
        sim = world_spread(self.config, days=4_000, seed=3)
        self.assertLess(abs(sim.blights_per_day - self.world.blights_per_day) / self.world.blights_per_day, 0.08)

    def test_shares_add_up(self):
        self.assertAlmostEqual(sum(self.world.time_share.values()), 1.0)
        for m in self.world.states.values():
            self.assertAlmostEqual(sum(m.leave.values()), 1.0, msg=m.id)
            self.assertEqual(m.reach[0], 1.0)
            self.assertTrue(all(a >= b for a, b in zip(m.reach, m.reach[1:])), m.id)

    def test_memory_makes_long_visits_restless(self):
        # More memory: fewer evaluations for the same first-phase chance.
        self.assertGreater(mean_evaluations(0.1, 1.0, 5), mean_evaluations(0.1, 1.5, 5))
        self.assertAlmostEqual(mean_evaluations(0.25, 1.0, 1), 4.0)

    def test_an_endless_state_is_reported(self):
        config = configio.load(SHIPPED).config
        config.states["blight"].phases[-1].chances = {}
        world = analyze(config)
        self.assertFalse(world.ok)
        self.assertIn("Blight", world.problems[0])
        self.assertTrue(math.isinf(world.states["blight"].duration))


class GenerateTest(unittest.TestCase):

    def setUp(self):
        self.ws = Workspace()

    def tearDown(self):
        self.ws.close()

    def test_generate_hits_the_targets(self):
        self.assertEqual(run.generate(self.ws.targets, reports=False), 0)
        targets = read_targets(self.ws.targets)
        world = analyze(configio.load(self.ws.config).config)
        self.assertTrue(world.ok, world.problems)
        for sid in STATES:
            t, m = targets.states[sid], world.states[sid]
            self.assertLess(abs(m.duration - t.average_duration) / t.average_duration, 0.01, sid)
            self.assertLess(abs(m.evaluations - t.phases_seen) / t.phases_seen, 0.02, sid)
        self.assertAlmostEqual(world.plenty_share, targets.plenty_share, delta=0.005)
        self.assertLess(abs(world.blights_per_day - targets.blights_per_day) / targets.blights_per_day, 0.03)

    def test_state_memory_and_variable_waits_are_written(self):
        run.generate(self.ws.targets, reports=False)
        config = configio.load(self.ws.config).config
        for sid in STATES:
            state = config.states[sid]
            leaves = [p.leave for p in state.phases]
            self.assertTrue(all(a <= b for a, b in zip(leaves, leaves[1:])), f"{sid}: {leaves}")
            self.assertGreater(leaves[-1], leaves[0], sid)
            self.assertLess(state.evaluation.min, state.evaluation.typical, sid)
            self.assertLess(state.evaluation.typical, state.evaluation.max, sid)
            for p in state.phases:
                self.assertTrue(all(c > 0 for c in p.chances.values()) or sid in ("plenty", "blight"), (sid, p.id))

    def test_only_timing_and_chances_change(self):
        before = {f: (self.ws.config / f).read_text(encoding="utf-8") for f in (f"states/{s}.yaml" for s in STATES)}
        run.generate(self.ws.targets, reports=False)
        for f, old in before.items():
            new = (self.ws.config / f).read_text(encoding="utf-8")
            old_lines = [l for l in old.splitlines() if not l.lstrip().startswith(("evaluation:", "chances:"))]
            new_lines = [l for l in new.splitlines() if not l.lstrip().startswith(("evaluation:", "chances:"))]
            self.assertEqual(old_lines, new_lines, f)
            self.assertIn("evaluation: { min:", new)
        messages = (self.ws.config / "messages" / "balance.yaml").read_text(encoding="utf-8")
        self.assertEqual(messages, (SHIPPED / "messages" / "balance.yaml").read_text(encoding="utf-8"))

    def test_generate_is_idempotent(self):
        run.generate(self.ws.targets, reports=False)
        snapshot = {f: f.read_text(encoding="utf-8") for f in self.ws.config.rglob("*.yaml")}
        folder = configio.load(self.ws.config)
        solution = solve(folder.config, read_targets(self.ws.targets))
        self.assertEqual(configio.apply(folder, solution.states), [])
        run.generate(self.ws.targets, reports=False)
        self.assertEqual(snapshot, {f: f.read_text(encoding="utf-8") for f in self.ws.config.rglob("*.yaml")})

    def test_a_phase_timing_override_is_respected(self):
        f = self.ws.config / "states" / "famine_2.yaml"
        f.write_text(f.read_text(encoding="utf-8").replace("  - id: gaunt\n", "  - id: gaunt\n    evaluation: 30m\n", 1),
                     encoding="utf-8")
        run.generate(self.ws.targets, reports=False)
        state = configio.load(self.ws.config).config.states["famine_2"]
        gaunt = next(p for p in state.phases if p.id == "gaunt")
        self.assertEqual(gaunt.evaluation, Timing(1800, 1800, 1800))
        world = analyze(configio.load(self.ws.config).config)
        self.assertLess(abs(world.states["famine_2"].duration - 3600) / 3600, 0.01)

    def test_hand_written_layouts_survive(self):
        f = self.ws.config / "states" / "plenty.yaml"
        text = f.read_text(encoding="utf-8")
        text = re.sub(r"(?m)^evaluation: .*$", "evaluation:   # my note\n  min: 10m\n  typical: 20m\n  max: 30m\n", text, count=1)
        text = re.sub(r"(?m)^(    chances: .*)$", "", text, count=1)   # the first phase loses its chances line
        f.write_bytes(text.replace("\n", "\r\n").encode("utf-8"))
        self.assertEqual(run.generate(self.ws.targets, reports=False), 0)
        raw = f.read_bytes().decode("utf-8")
        self.assertNotIn("\n", raw.replace("\r\n", ""), "line endings are kept")
        self.assertIn("evaluation: { min:", raw)
        self.assertIn("# my note", raw)
        self.assertNotIn("typical: 20m\r\n", raw, "the block form is replaced, not left behind")
        state = configio.load(self.ws.config).config.states["plenty"]
        self.assertTrue(all(p.leave > 0 for p in state.phases))

    def test_infeasible_targets_are_reported_not_hidden(self):
        text = (GENERATOR / "targets.yaml").read_text(encoding="utf-8").replace("blights-per-day: 0.5", "blights-per-day: 40")
        ws = Workspace(text)
        try:
            folder = configio.load(ws.config)
            solution = solve(folder.config, read_targets(ws.targets))
            self.assertTrue(any("cannot be reached" in n for n in solution.notes), solution.notes)
        finally:
            ws.close()

    def test_bad_targets_name_their_keys(self):
        text = (GENERATOR / "targets.yaml").read_text(encoding="utf-8").replace("memory: 1.35", "memory: 0.5") \
            .replace("spread: 25% }", "spread: 25 }", 1)
        ws = Workspace(text)
        try:
            with self.assertRaises(Exception) as e:
                read_targets(ws.targets)
            problems = "\n".join(e.exception.problems)
            self.assertIn("states.balance.memory", problems)
            self.assertIn("states.balance.spread", problems)
            self.assertEqual(run.generate(ws.targets, reports=False), 1)
        finally:
            ws.close()


class ConfigCheckTest(unittest.TestCase):

    def test_the_same_mistakes_as_the_mod_are_refused(self):
        ws = Workspace()
        try:
            f = ws.config / "states" / "balance.yaml"
            text = f.read_text(encoding="utf-8")
            f.write_text(text.replace("chances: { plenty:", "chances: { blight: 5%, plenty:", 1), encoding="utf-8")
            with self.assertRaises(Exception) as e:
                configio.load(ws.config)
            self.assertIn("chances.blight is not allowed", "\n".join(e.exception.problems))
        finally:
            ws.close()


if __name__ == "__main__":
    unittest.main()
