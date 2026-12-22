"""Generator tests: python -m unittest discover -s tests   (from generator/)."""
from __future__ import annotations

import math
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

GENERATOR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(GENERATOR))

from fafgen import files, run  # noqa: E402
from fafgen.markov import analyze, survival  # noqa: E402
from fafgen.model import (STATES, TIERED, Balancing, ConfigError, Timing, format_chance,  # noqa: E402
                          format_duration, parse_chance, parse_duration)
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

    def balancing(self) -> str:
        return (self.config / files.BALANCING).read_text(encoding="utf-8")

    def close(self):
        shutil.rmtree(self.tmp, ignore_errors=True)


def targets_text(old: str, new: str) -> str:
    text = (GENERATOR / "targets.yaml").read_text(encoding="utf-8")
    assert old in text, old
    return text.replace(old, new, 1)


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


class ModelTest(unittest.TestCase):
    """The exact model agrees with a simulation of the mod's own loop."""

    @classmethod
    def setUpClass(cls):
        cls.config = files.load(SHIPPED).config
        cls.world = analyze(cls.config)

    def test_the_shipped_folder_is_valid(self):
        self.assertTrue(self.world.ok, self.world.problems)
        self.assertEqual(files.load(SHIPPED).warnings, [])

    def test_exact_means_match_simulation(self):
        for sid in STATES:
            exact = self.world.states[sid]
            sim = state_spread(self.config, sid, visits=40_000, seed=7)
            self.assertLess(abs(sim.mean - exact.duration) / exact.duration, 0.02, sid)
            self.assertLess(abs(sim.evaluations_mean - exact.evaluations) / exact.evaluations, 0.02, sid)
            if sid in TIERED:
                for i in range(3):
                    self.assertAlmostEqual(sim.tier_reached[i], exact.tier_reach[i], delta=0.01, msg=sid)
                    self.assertAlmostEqual(sim.tier_time[i], exact.tier_time[i], delta=0.01, msg=sid)
            self.assertLessEqual(sim.p10, sim.median)
            self.assertLessEqual(sim.median, sim.p90)

    def test_world_rates_match_simulation(self):
        sim = world_spread(self.config, days=4_000, seed=3)
        self.assertLess(abs(sim.blights_per_day - self.world.blights_per_day) / self.world.blights_per_day, 0.08)

    def test_shares_add_up(self):
        self.assertAlmostEqual(sum(self.world.time_share.values()), 1.0)
        for m in self.world.states.values():
            self.assertAlmostEqual(sum(m.leave.values()), 1.0, msg=m.id)
        for sid in TIERED:
            m = self.world.states[sid]
            self.assertAlmostEqual(sum(m.tier_time), 1.0, msg=sid)
            self.assertGreaterEqual(m.tier_reach[1], m.tier_reach[2], sid)
            self.assertGreaterEqual(m.tier_reach[1], m.tier_announced[0], f"{sid}: the warning hides some tier changes")
        self.assertEqual(self.world.states["famine_1"].tier_time, [], "famines have no tiers")

    def test_no_tier_holds_most_of_the_time(self):
        for sid in TIERED:
            m = self.world.states[sid]
            for i, share in enumerate(m.tier_time):
                self.assertAlmostEqual(share, 1 / 3, delta=0.01, msg=f"{sid} tier_{i + 1}")
        self.assertTrue(math.isfinite(self.world.tier_changes_per_day))
        self.assertGreater(self.world.tier_changes_per_day, 0)

    def test_the_visit_length_distribution_has_the_right_mean(self):
        from fafgen import ages
        for sid in TIERED:
            visit = ages.visit_length(self.config.balancing[sid], self.config.warning)
            self.assertLess(abs(visit.mean - self.world.states[sid].duration) / self.world.states[sid].duration, 0.002, sid)
        b = Balancing(evaluation=Timing(60, 60, 60), start=0.5, rise=0, max=0.5)
        visit = ages.visit_length(b, None)   # geometric: P(T > 60k) = 0.5^k
        self.assertAlmostEqual(visit.survives(60), 0.5)
        self.assertAlmostEqual(visit.survives(120), 0.25)
        self.assertAlmostEqual(visit.expected_min(60), 60)
        self.assertAlmostEqual(visit.mean, 120, places=6)

    def test_survival_matches_closed_forms(self):
        # No memory: geometric, E = 1/q.
        self.assertAlmostEqual(mean_evaluations(0.25, 0, 0.25), 4.0)
        # q = 50%, 75%, then 100%: E = 1 + 0.5 + 0.5 * 0.25.
        self.assertAlmostEqual(mean_evaluations(0.5, 0.25, 1.0), 1 + 0.5 + 0.5 * 0.25)
        e, rs = survival(Balancing(evaluation=Timing(1, 1, 1), start=0.1, rise=0.1, max=0.3))
        self.assertAlmostEqual(rs[1], 0.9)
        self.assertAlmostEqual(rs[2], 0.9 * 0.8)
        self.assertAlmostEqual(e, 1 + 0.9 + 0.72 + 0.72 * 0.7 / 0.3)

    def test_memory_makes_long_visits_restless(self):
        self.assertGreater(mean_evaluations(0.1, 0, 0.1), mean_evaluations(0.1, 0.02, 0.3))

    def test_a_state_that_never_changes_is_reported(self):
        config = files.load(SHIPPED).config
        config.balancing["blight"] = Balancing(evaluation=Timing(60, 60, 60), start=0, rise=0, max=0.5,
                                               to={"balance": 1.0})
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
        world = analyze(files.load(self.ws.config).config)
        self.assertTrue(world.ok, world.problems)
        for sid in STATES:
            t, m = targets.states[sid], world.states[sid]
            self.assertLess(abs(m.duration - t.average_duration) / t.average_duration, 0.02, sid)
        self.assertAlmostEqual(world.balance_to_plenty, targets.balance_to_plenty, delta=0.0005)
        self.assertLess(abs(world.blights_per_day - targets.blights_per_day) / targets.blights_per_day, 0.03)

    def test_memory_timing_and_uncertainty_are_written(self):
        run.generate(self.ws.targets, reports=False)
        config = files.load(self.ws.config).config
        targets = read_targets(self.ws.targets)
        for sid in STATES:
            b = config.balancing[sid]
            self.assertEqual(b.evaluation, targets.states[sid].evaluation, f"{sid}: timing is copied as written")
            self.assertGreater(b.rise, 0, sid)
            self.assertGreater(b.max, b.start, sid)
            self.assertAlmostEqual(b.max / b.start, targets.states[sid].memory, delta=0.35, msg=sid)
            self.assertLess(b.max, 1.0, f"{sid}: no evaluation is ever certain to change")
            self.assertTrue(all(v > 0 for v in b.to.values()), f"{sid}: every destination stays possible")

    def test_only_balancing_is_written(self):
        before = {f: f.read_bytes() for f in self.ws.config.rglob("*.yaml") if f.name != files.BALANCING}
        run.generate(self.ws.targets, reports=False)
        after = {f: f.read_bytes() for f in self.ws.config.rglob("*.yaml") if f.name != files.BALANCING}
        self.assertEqual(before, after)
        text = self.ws.balancing()
        self.assertIn("balance:\n  evaluation: { min: 15m, typical: 20m, max: 25m }\n", text)
        self.assertIn("# Balance: about 3h", text)
        self.assertNotIn("plenty:\n  evaluation: { min: 15m, typical: 20m, max: 25m }\n  change: { start: 0%", text)
        self.assertNotIn("to:", text.split("plenty:")[1].split("\n\n")[0], "Plenty always returns to Balance: no split")

    def test_generate_is_idempotent_and_the_shipped_file_is_current(self):
        run.generate(self.ws.targets, reports=False)
        first = self.ws.balancing()
        self.assertEqual(first, (SHIPPED / files.BALANCING).read_text(encoding="utf-8"),
                         "the shipped balancing.yaml is what targets.yaml generates: run generate.py")
        folder = files.load(self.ws.config)
        solution = solve(folder.config, read_targets(self.ws.targets))
        folder.config.balancing = solution.balancing
        self.assertEqual(files.render(folder.config, {s: m.duration for s, m in analyze(folder.config).states.items()}), first)
        run.generate(self.ws.targets, reports=False)
        self.assertEqual(first, self.ws.balancing())

    def test_generate_balances_the_tiers(self):
        run.generate(self.ws.targets, reports=False)
        folder = files.load(self.ws.config)
        self.assertEqual(folder.warnings, [])
        world = analyze(folder.config)
        for sid in TIERED:
            b = folder.config.balancing[sid]
            self.assertIsNotNone(b.tiers, sid)
            self.assertLess(b.tiers[0], b.tiers[1], sid)
            self.assertEqual(b.tiers[0] % 60, 0, f"{sid}: ages are written to the minute")
            for share in world.states[sid].tier_time:
                self.assertAlmostEqual(share, 1 / 3, delta=0.01, msg=sid)
        text = self.ws.balancing()
        for sid in STATES:
            block = text.split(f"\n{sid}:\n")[1].split("\n\n")[0]
            self.assertEqual("  tiers: { tier_2: " in block, sid in TIERED, sid)

    def test_tier_time_weights_move_the_ages(self):
        ws = Workspace(targets_text("tier-time: { tier_1: 1, tier_2: 1, tier_3: 1 }",
                                    "tier-time: { tier_1: 2, tier_2: 1, tier_3: 1 }"))
        try:
            run.generate(ws.targets, reports=False)
            world = analyze(files.load(ws.config).config)
            for sid in TIERED:
                time = world.states[sid].tier_time
                self.assertAlmostEqual(time[0], 0.5, delta=0.01, msg=sid)
                self.assertAlmostEqual(time[1], 0.25, delta=0.01, msg=sid)
        finally:
            ws.close()

    def test_bad_tier_time_is_refused(self):
        ws = Workspace(targets_text("tier-time: { tier_1: 1, tier_2: 1, tier_3: 1 }",
                                    "tier-time: { tier_0: 1, tier_2: 0 }"))
        try:
            with self.assertRaises(ConfigError) as e:
                read_targets(ws.targets)
            problems = "\n".join(e.exception.problems)
            self.assertIn("tier-time.tier_0 must be one of", problems)
            self.assertIn("tier-time.tier_2 must be a number above 0", problems)
        finally:
            ws.close()

    def test_generate_works_without_a_balancing_file(self):
        (self.ws.config / files.BALANCING).unlink()
        self.assertEqual(run.generate(self.ws.targets, reports=False), 0)
        self.assertTrue((self.ws.config / files.BALANCING).exists())

    def test_no_memory_means_a_constant_chance(self):
        ws = Workspace(targets_text("famine_3: { average-duration: 45m,    evaluation: { min: 5m,  typical: 7m,  max: 10m }, memory: 2.5 }",
                                    "famine_3: { average-duration: 45m,    evaluation: { min: 5m,  typical: 7m,  max: 10m }, memory: 1 }"))
        try:
            run.generate(ws.targets, reports=False)
            b = files.load(ws.config).config.balancing["famine_3"]
            self.assertEqual(b.rise, 0)
            self.assertEqual(b.start, b.max)
            self.assertIn("famine_3:\n  evaluation: { min: 5m, typical: 7m, max: 10m }\n  change: { start: ", ws.balancing())
        finally:
            ws.close()

    def test_infeasible_targets_are_reported_not_hidden(self):
        ws = Workspace(targets_text("blights-per-day: 0.5", "blights-per-day: 40"))
        try:
            folder = files.load(ws.config)
            solution = solve(folder.config, read_targets(ws.targets))
            self.assertTrue(any("cannot be reached" in n for n in solution.notes), solution.notes)
        finally:
            ws.close()

    def test_bad_and_retired_targets_name_their_keys(self):
        text = targets_text("memory: 3 }", "memory: 0.5, phases-seen: 6 }").replace("balance-to-plenty: 40%", "plenty-share: 40%")
        ws = Workspace(text)
        try:
            with self.assertRaises(ConfigError) as e:
                read_targets(ws.targets)
            problems = "\n".join(e.exception.problems)
            self.assertIn("states.balance.memory", problems)
            self.assertIn("states.balance.phases-seen is no longer used", problems)
            self.assertIn("plenty-share is now called balance-to-plenty", problems)
            self.assertEqual(run.generate(ws.targets, reports=False), 1)
        finally:
            ws.close()


class ConfigCheckTest(unittest.TestCase):
    """balancing.yaml mistakes are refused the way the mod refuses them."""

    def check(self, old: str, new: str) -> str:
        ws = Workspace()
        try:
            f = ws.config / files.BALANCING
            text = f.read_text(encoding="utf-8")
            self.assertIn(old, text)
            f.write_text(text.replace(old, new, 1), encoding="utf-8")
            with self.assertRaises(ConfigError) as e:
                files.load(ws.config)
            return "\n".join(e.exception.problems)
        finally:
            ws.close()

    def test_off_graph_destinations(self):
        self.assertIn("balancing.yaml: balance.to.blight is not allowed", self.check("to: { plenty:", "to: { blight: 5%, plenty:"))

    def test_shares_must_add_up(self):
        self.assertIn("balance.to adds up to", self.check("to: { plenty: 40%", "to: { plenty: 50%"))

    def test_an_empty_split_is_refused(self):
        self.assertIn("balance.to is empty", self.check("to: { plenty: 40%, famine_1: 60% }", "to: {}"))

    def test_start_above_max(self):
        self.assertIn("is more than max", self.check("change: { start: ", "change: { start: 99%, ignored: "))

    def test_tier_age_mistakes(self):
        tiers = "\n  tiers: { tier_2: "
        self.assertIn("plenty.tiers.tier_3 must be later than tier_2 (9h)",
                      self.check(tiers, "\n  tiers: { tier_2: 9h, tier_9_old: "))
        self.assertIn("plenty.tiers.tier_1 is not needed", self.check(tiers, "\n  tiers: { tier_1: 0s, tier_2: "))
        self.assertIn("plenty.tiers.tier_2 must be a duration", self.check(tiers, "\n  tiers: { tier_9: 1h, tier_2: x"))
        self.assertIn("famine_1.tiers is not used: Famine I has no tiers",
                      self.check("famine_1:\n", "famine_1:\n  tiers: { tier_2: 1h, tier_3: 2h }\n"))

    def test_missing_tier_ages_are_a_warning_with_the_mods_fallback(self):
        ws = Workspace()
        try:
            f = ws.config / files.BALANCING
            lines = [l for l in f.read_text(encoding="utf-8").split("\n") if not l.startswith("  tiers:")]
            f.write_text("\n".join(lines), encoding="utf-8")
            folder = files.load(ws.config)
            self.assertEqual(len(folder.warnings), 2, folder.warnings)
            self.assertIn("balance.tiers is missing, so Balance grows older after 20m and 40m", "\n".join(folder.warnings))
            self.assertEqual(folder.config.balancing["balance"].tiers, (1200.0, 2400.0))
        finally:
            ws.close()


if __name__ == "__main__":
    unittest.main()
