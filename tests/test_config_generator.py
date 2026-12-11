import contextlib
import io
import json
import random
import tempfile
import unittest
from dataclasses import replace
from pathlib import Path
from unittest.mock import patch

import config_generator as generator


class ConfigGeneratorTests(unittest.TestCase):
    def setUp(self):
        self.config = generator.Config(
            balance_stay_start=90.0,
            balance_stay_decay=5.0,
            plenty_stay_start=85.0,
            plenty_stay_decay=6.0,
            famine_weight=25.0,
            famine_stay_start=70.0,
            famine_stay_decay=10.0,
            famine_escalation_start=10.0,
            famine_escalation_growth=8.0,
        )
        self.options = replace(generator.options_from_config(), seed=123, workers=1)

    def test_curves_map_to_schema_probabilities_and_legal_edges(self):
        document = generator.build_generated_config(
            self.config,
            self.options,
            generated_at="2026-12-10T00:00:00Z",
        )

        self.assertEqual(2, document["schema_version"])
        self.assertEqual(set(generator.state_ids(self.options.famine_stage_count)), set(document["states"]))
        balance_transitions = document["states"]["balance"]["progression"][0]["transitions"]
        famine_transitions = document["states"]["famine_1"]["progression"][0]["transitions"]
        blight_transitions = document["states"]["blight"]["progression"][0]["transitions"]
        self.assertAlmostEqual(0.075, balance_transitions["plenty"])
        self.assertAlmostEqual(0.025, balance_transitions["famine_1"])
        self.assertAlmostEqual(0.2, famine_transitions["balance"])
        self.assertAlmostEqual(0.1, famine_transitions["famine_2"])
        self.assertAlmostEqual(1.0 / 3.0, blight_transitions["balance"])

        legal_transitions = generator.legal_transitions(self.options.famine_stage_count)
        for state_id, state_data in document["states"].items():
            progression = state_data["progression"]
            self.assertEqual(0, progression[0]["from_roll"])
            roll_indexes = [step["from_roll"] for step in progression]
            self.assertEqual(sorted(roll_indexes), roll_indexes)
            for step in progression:
                transitions = step["transitions"]
                self.assertLessEqual(set(transitions), legal_transitions[state_id])
                self.assertLessEqual(sum(transitions.values()), 1.0 + 1e-9)

        generator.validate_generated_config(document)

    def test_stage_count_changes_active_states_and_terminal_transition(self):
        for stage_count, final_state in ((2, "famine_2"), (4, "famine_4")):
            options = replace(self.options, famine_stage_count=stage_count)
            document = generator.build_generated_config(self.config, options)

            self.assertEqual(stage_count, document["scheduler"]["famine_stage_count"])
            self.assertEqual(set(generator.state_ids(stage_count)), set(document["states"]))
            self.assertIn("blight", document["states"][final_state]["progression"][0]["transitions"])
            self.assertNotIn(f"famine_{stage_count + 1}", document["states"])

    def test_stage_count_is_bounded(self):
        for stage_count in (0, 13):
            with self.assertRaisesRegex(ValueError, "between 1 and 12"):
                generator.famine_state_ids(stage_count)

    def test_validator_rejects_illegal_or_overfull_steps(self):
        document = generator.build_generated_config(self.config, self.options)
        document["states"]["plenty"]["progression"][0]["transitions"]["famine_1"] = 0.1
        with self.assertRaisesRegex(ValueError, "illegal transition"):
            generator.validate_generated_config(document)

        document = generator.build_generated_config(self.config, self.options)
        document["states"]["balance"]["progression"][0]["transitions"]["famine_1"] = 1.0
        with self.assertRaisesRegex(ValueError, "probabilities exceed 1"):
            generator.validate_generated_config(document)

    def test_exact_exit_profile_handles_a_geometric_tail(self):
        profile = generator.expected_state_profile([
            {"from_roll": 0, "transitions": {"balance": 0.25}},
            {"from_roll": 1, "transitions": {"balance": 0.5}},
        ])

        self.assertAlmostEqual(2.5, profile.expected_rolls)
        self.assertAlmostEqual(1.0, profile.target_probabilities["balance"])

    def test_extreme_famine_genes_still_make_valid_probabilities(self):
        extreme_config = generator.Config(
            balance_stay_start=90.0,
            balance_stay_decay=5.0,
            plenty_stay_start=85.0,
            plenty_stay_decay=6.0,
            famine_weight=100.0,
            famine_stay_start=95.0,
            famine_stay_decay=-25.0,
            famine_escalation_start=70.0,
            famine_escalation_growth=25.0,
        )

        document = generator.build_generated_config(extreme_config, self.options)
        generator.validate_generated_config(document)
        for state_id in generator.FAMINE_STATES:
            for step in document["states"][state_id]["progression"]:
                self.assertGreaterEqual(min(step["transitions"].values()), 0.0)
                self.assertLessEqual(sum(step["transitions"].values()), 1.0)

    def test_simulation_is_seed_reproducible(self):
        first = generator.simulate(self.config, 3, random.Random(9), self.options)
        second = generator.simulate(self.config, 3, random.Random(9), self.options)
        self.assertEqual(first, second)
        self.assertTrue(all(value >= 0.0 for value in first.values()))

    def test_exact_metrics_match_a_long_simulation(self):
        expected = generator.expected_metrics(self.config, self.options)
        sampled = generator.simulate(self.config, 5000, random.Random(19), self.options)
        for metric, value in expected.items():
            self.assertAlmostEqual(value, sampled[metric], delta=max(0.1, value * 0.12))

    def test_direct_evaluator_matches_profiles_from_emitted_schema(self):
        document = generator.build_generated_config(self.config, self.options)
        states = document["states"]
        balance = generator.expected_state_profile(states["balance"]["progression"])
        plenty = generator.expected_state_profile(states["plenty"]["progression"])
        famine_states = ("famine_1", "famine_2", "famine_3")
        famine_profiles = [
            generator.expected_state_profile(states[state]["progression"])
            for state in famine_states
        ]
        famine_targets = ("famine_2", "famine_3", "blight")
        famine_advances = [
            profile.target_probabilities[target]
            for profile, target in zip(famine_profiles, famine_targets)
        ]
        blight = generator.expected_state_profile(states["blight"]["progression"])
        schema_metrics = generator._metrics_from_profiles(
            balance,
            plenty,
            famine_profiles,
            famine_advances,
            blight,
            self.options.roll_interval_seconds / 60.0,
        )
        direct_metrics = generator.expected_metrics(self.config, self.options)

        for metric, value in schema_metrics.items():
            self.assertAlmostEqual(value, direct_metrics[metric], places=12)

    def test_independent_restarts_and_polish_keep_the_best_score(self):
        options = replace(
            self.options,
            population_size=6,
            generations=3,
            search_restarts=2,
            generation_patience=2,
            local_polish_iterations=4,
            workers=1,
        )

        _, best_score, _, runs, polish_iterations, polish_evaluations = generator.optimize(options)

        self.assertEqual(2, len(runs))
        self.assertNotEqual(runs[0].seed, runs[1].seed)
        self.assertLessEqual(best_score, min(run.score for run in runs))
        self.assertGreaterEqual(polish_iterations, 0)
        self.assertGreaterEqual(polish_evaluations, 1)

    def test_validation_intervals_use_sample_variance(self):
        intervals = generator._validation_intervals([
            {"balance_avg": 1.0},
            {"balance_avg": 3.0},
        ])

        mean, half_width = intervals["balance_avg"]
        self.assertEqual(2.0, mean)
        self.assertAlmostEqual(12.706, half_width)

    def test_main_uses_config_and_writes_schema_v1_json(self):
        with tempfile.TemporaryDirectory() as temporary_directory:
            output = Path(temporary_directory) / "config" / "generated_config.json"
            options = replace(
                generator.options_from_config(),
                seed=42,
                population_size=6,
                generations=1,
                final_sim_days=2,
                validation_runs=1,
                workers=2,
            )
            with contextlib.redirect_stdout(io.StringIO()):
                with patch.object(generator, "options_from_config", return_value=options):
                    with patch.object(generator, "OUTPUT_PATH", output):
                        generator.main()

            document = json.loads(output.read_text(encoding="utf-8"))
            generator.validate_generated_config(document)
            self.assertEqual(42, document["generator"]["seed"])
            self.assertEqual(6, document["generator"]["settings"]["population_size"])
            self.assertEqual(600, document["scheduler"]["roll_interval_seconds"])

    def test_initial_population_uses_original_gene_ranges(self):
        candidate = generator.Config.random(random.Random(3))
        for name, (minimum, maximum) in generator.GENE_RANGES.items():
            self.assertGreaterEqual(getattr(candidate, name), minimum)
            self.assertLessEqual(getattr(candidate, name), maximum)

    def test_generator_options_are_populated_from_config(self):
        options = generator.options_from_config()
        self.assertEqual(generator.POPULATION_SIZE, options.population_size)
        self.assertEqual(generator.GENERATIONS, options.generations)
        self.assertEqual(generator.SEARCH_RESTARTS, options.search_restarts)
        self.assertEqual(generator.GENERATION_PATIENCE, options.generation_patience)
        self.assertEqual(generator.LOCAL_POLISH_ITERATIONS, options.local_polish_iterations)
        self.assertEqual(generator.LOCAL_POLISH_TOLERANCE, options.local_polish_tolerance)
        self.assertEqual(generator.WORKERS, options.workers)
        self.assertEqual(
            generator.OUTPUT_PATH,
            Path("config/FeastAndFamine/generated_config.json"),
        )


if __name__ == "__main__":
    unittest.main()