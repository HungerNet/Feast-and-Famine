"""Optimize balancing values and write Feast and Famine's schema-v2 config."""

from __future__ import annotations

import json
import math
import random
import time
from concurrent.futures import ProcessPoolExecutor
from dataclasses import dataclass
from datetime import datetime, timezone
from multiprocessing import cpu_count
from pathlib import Path
from typing import Any

GENERATOR_VERSION = "4.0.0"
# =====================================================
# CONFIG
# =====================================================

TARGET_BALANCE_MINUTES = 60.0
TARGET_PLENTY_MINUTES = 45.0
TARGET_FAMINE_MINUTES = 30.0
TARGET_BLIGHTS_PER_DAY = 1.0
TARGET_BLIGHT_MINUTES = 30.0

ROLL_INTERVAL_SECONDS = 600
INITIAL_STATE = "balance"
FAMINE_STAGE_COUNT = 3

POPULATION_SIZE = 2000
GENERATIONS = 500
SEARCH_RESTARTS = 10
GENERATION_PATIENCE = 50

DIFFERENTIAL_WEIGHT = 0.8
CROSSOVER_RATE = 0.7
LOCAL_POLISH_ITERATIONS = 80
LOCAL_POLISH_TOLERANCE = 1e-4

FINAL_SIM_DAYS = 5000
VALIDATION_RUNS = 5

SEED = 0
WORKERS = min(cpu_count(), 2)
OUTPUT_PATH = Path("config/FeastAndFamine/generated_config.json")

# Initial candidate ranges retain the original optimizer's useful search focus.
GENE_RANGES = {
    "balance_stay_start": (90.0, 100.0),
    "balance_stay_decay": (5.0, 12.0),
    "plenty_stay_start": (85.0, 95.0),
    "plenty_stay_decay": (6.0, 15.0),
    "famine_weight": (15.0, 40.0),
    "famine_stay_start": (60.0, 80.0),
    "famine_stay_decay": (6.0, 15.0),
    "famine_escalation_start": (5.0, 15.0),
    "famine_escalation_growth": (5.0, 12.0),
}

# Differential evolution may explore beyond initial ranges, but remains valid.
SEARCH_BOUNDS = {
    "balance_stay_start": (75.0, 100.0),
    "balance_stay_decay": (1.0, 25.0),
    "plenty_stay_start": (70.0, 100.0),
    "plenty_stay_decay": (1.0, 25.0),
    "famine_weight": (0.0, 100.0),
    "famine_stay_start": (30.0, 90.0),
    "famine_stay_decay": (1.0, 25.0),
    "famine_escalation_start": (0.0, 40.0),
    "famine_escalation_growth": (0.0, 20.0),
}

GENE_NAMES = tuple(GENE_RANGES)

CURVE_STEPS = 5

def famine_state_ids(stage_count: int) -> tuple[str, ...]:
    if not 1 <= stage_count <= 12:
        raise ValueError("famine_stage_count must be between 1 and 12")
    return tuple(f"famine_{stage}" for stage in range(1, stage_count + 1))


def state_ids(stage_count: int) -> tuple[str, ...]:
    return ("plenty", "balance", *famine_state_ids(stage_count), "blight")


def legal_transitions(stage_count: int) -> dict[str, set[str]]:
    famine_states = famine_state_ids(stage_count)
    edges = {"plenty": {"balance"}, "balance": {"plenty", famine_states[0]}, "blight": {"balance"}}
    for index, state_id in enumerate(famine_states):
        next_state = famine_states[index + 1] if index + 1 < stage_count else "blight"
        edges[state_id] = {"balance", next_state}
    return edges


STATE_IDS = state_ids(FAMINE_STAGE_COUNT)
FAMINE_STATES = famine_state_ids(FAMINE_STAGE_COUNT)


@dataclass(frozen=True)
class Config:
    """One parameter vector for the optimizer's probability curves."""

    balance_stay_start: float
    balance_stay_decay: float
    plenty_stay_start: float
    plenty_stay_decay: float
    famine_weight: float
    famine_stay_start: float
    famine_stay_decay: float
    famine_escalation_start: float
    famine_escalation_growth: float

    def as_vector(self) -> tuple[float, ...]:
        return tuple(getattr(self, name) for name in GENE_NAMES)

    @classmethod
    def from_vector(cls, vector: tuple[float, ...]) -> Config:
        return cls(**dict(zip(GENE_NAMES, vector)))

    @classmethod
    def random(cls, rng: random.Random) -> Config:
        return cls.from_vector(tuple(rng.uniform(*GENE_RANGES[name]) for name in GENE_NAMES))


@dataclass(frozen=True)
class GeneratorOptions:
    roll_interval_seconds: int
    initial_state: str
    famine_stage_count: int
    target_balance_minutes: float
    target_plenty_minutes: float
    target_famine_minutes: float
    target_blights_per_day: float
    target_blight_minutes: float
    population_size: int
    generations: int
    search_restarts: int
    generation_patience: int
    differential_weight: float
    crossover_rate: float
    local_polish_iterations: int
    local_polish_tolerance: float
    final_sim_days: int
    validation_runs: int
    workers: int
    seed: int


def options_from_config() -> GeneratorOptions:
    """Build optimizer options from the single editable CONFIG section."""
    return GeneratorOptions(
        roll_interval_seconds=ROLL_INTERVAL_SECONDS,
        initial_state=INITIAL_STATE,
        famine_stage_count=FAMINE_STAGE_COUNT,
        target_balance_minutes=TARGET_BALANCE_MINUTES,
        target_plenty_minutes=TARGET_PLENTY_MINUTES,
        target_famine_minutes=TARGET_FAMINE_MINUTES,
        target_blights_per_day=TARGET_BLIGHTS_PER_DAY,
        target_blight_minutes=TARGET_BLIGHT_MINUTES,
        population_size=POPULATION_SIZE,
        generations=GENERATIONS,
        search_restarts=SEARCH_RESTARTS,
        generation_patience=GENERATION_PATIENCE,
        differential_weight=DIFFERENTIAL_WEIGHT,
        crossover_rate=CROSSOVER_RATE,
        local_polish_iterations=LOCAL_POLISH_ITERATIONS,
        local_polish_tolerance=LOCAL_POLISH_TOLERANCE,
        final_sim_days=FINAL_SIM_DAYS,
        validation_runs=VALIDATION_RUNS,
        workers=WORKERS,
        seed=SEED,
    )


@dataclass(frozen=True)
class ExitProfile:
    expected_rolls: float
    target_probabilities: dict[str, float]


@dataclass(frozen=True)
class SearchRunSummary:
    seed: int
    score: float
    generations: int
    stagnant_generations: int


def build_balance_curve(config: Config) -> list[float]:
    """Return Balance's percentage chance to remain at each local roll."""
    return [
        _clamp(config.balance_stay_start - config.balance_stay_decay * roll, 0.0, 100.0)
        for roll in range(CURVE_STEPS)
    ]


def build_plenty_curve(config: Config) -> list[float]:
    """Return Plenty's percentage chance to remain at each local roll."""
    return [
        _clamp(config.plenty_stay_start - config.plenty_stay_decay * roll, 0.0, 100.0)
        for roll in range(CURVE_STEPS)
    ]


def build_famine_curve(config: Config) -> list[dict[str, float]]:
    """Return stay, recovery, and escalation percentages for each local roll."""
    curve = []
    for roll in range(CURVE_STEPS):
        stay = _clamp(config.famine_stay_start - config.famine_stay_decay * roll, 5.0, 95.0)
        escalation = _clamp(
            config.famine_escalation_start + config.famine_escalation_growth * roll,
            0.0,
            min(70.0, 95.0 - stay),
        )
        curve.append({
            "stay": stay,
            "balance": 100.0 - stay - escalation,
            "escalation": escalation,
        })
    return curve


def build_generated_config(
    config: Config,
    options: GeneratorOptions,
    *,
    generated_at: str | None = None,
) -> dict[str, Any]:
    """Translate the optimized curves into the exact schema consumed by the mod."""
    balance_curve = build_balance_curve(config)
    plenty_curve = build_plenty_curve(config)
    famine_curve = build_famine_curve(config)
    famine_weight = config.famine_weight / 100.0

    balance_progression = []
    for roll, stay_percent in enumerate(balance_curve):
        leave_probability = 1.0 - stay_percent / 100.0
        famine_probability = leave_probability * famine_weight
        balance_progression.append({
            "from_roll": roll,
            "transitions": {
                "plenty": leave_probability - famine_probability,
                "famine_1": famine_probability,
            },
        })

    plenty_progression = [
        {
            "from_roll": roll,
            "transitions": {"balance": 1.0 - stay_percent / 100.0},
        }
        for roll, stay_percent in enumerate(plenty_curve)
    ]

    states: dict[str, Any] = {
        "plenty": {"progression": plenty_progression},
        "balance": {"progression": balance_progression},
    }
    famine_states = famine_state_ids(options.famine_stage_count)
    for stage_index, state_id in enumerate(famine_states):
        next_state = (
            famine_states[stage_index + 1]
            if stage_index + 1 < len(famine_states)
            else "blight"
        )
        states[state_id] = {
            "progression": [
                {
                    "from_roll": roll,
                    "transitions": {
                        "balance": row["balance"] / 100.0,
                        next_state: row["escalation"] / 100.0,
                    },
                }
                for roll, row in enumerate(famine_curve)
            ]
        }

    interval_minutes = options.roll_interval_seconds / 60.0
    expected_blight_rolls = max(1.0, options.target_blight_minutes / interval_minutes)
    states["blight"] = {
        "progression": [{
            "from_roll": 0,
            "transitions": {"balance": 1.0 / expected_blight_rolls},
        }]
    }

    document = {
        "schema_version": 2,
        "generator": {
            "name": "config_generator.py",
            "version": GENERATOR_VERSION,
            "generated_at": generated_at or _utc_timestamp(),
            "seed": options.seed,
            "settings": {
                "algorithm": "differential_evolution_rand_1_bin",
                "target_balance_minutes": options.target_balance_minutes,
                "target_plenty_minutes": options.target_plenty_minutes,
                "target_famine_minutes": options.target_famine_minutes,
                "target_blights_per_day": options.target_blights_per_day,
                "target_blight_minutes": options.target_blight_minutes,
                "population_size": options.population_size,
                "generations": options.generations,
                "search_restarts": options.search_restarts,
                "generation_patience": options.generation_patience,
                "differential_weight": options.differential_weight,
                "crossover_rate": options.crossover_rate,
                "local_polish_iterations": options.local_polish_iterations,
                "local_polish_tolerance": options.local_polish_tolerance,
                "final_sim_days": options.final_sim_days,
                "validation_runs": options.validation_runs,
                "workers": options.workers,
            },
        },
        "scheduler": {
            "roll_interval_seconds": options.roll_interval_seconds,
            "initial_state": options.initial_state,
            "famine_stage_count": options.famine_stage_count,
        },
        "states": states,
    }
    validate_generated_config(document)
    return document


def validate_generated_config(document: dict[str, Any]) -> None:
    """Check schema-v2 structure, legal edges, progression order, and probabilities."""
    if document.get("schema_version") != 2:
        raise ValueError("schema_version must be 2")

    scheduler = document.get("scheduler", {})
    stage_count = scheduler.get("famine_stage_count")
    if type(stage_count) is not int or not 1 <= stage_count <= 12:
        raise ValueError("scheduler.famine_stage_count must be an integer from 1 to 12")
    active_state_ids = state_ids(stage_count)
    edges = legal_transitions(stage_count)
    interval = scheduler.get("roll_interval_seconds")
    if type(interval) is not int or interval <= 0:
        raise ValueError("scheduler.roll_interval_seconds must be a positive integer")
    if scheduler.get("initial_state") not in active_state_ids:
        raise ValueError("scheduler.initial_state must be a known state id")

    states = document.get("states", {})
    if not isinstance(states, dict) or set(states) != set(active_state_ids):
        raise ValueError("states must contain every active state id for famine_stage_count")

    for state_id, state_data in states.items():
        progression = state_data.get("progression")
        if not isinstance(progression, list) or not progression:
            raise ValueError("states.{}.progression must be a non-empty list".format(state_id))
        previous_roll = -1
        for index, step in enumerate(progression):
            from_roll = step.get("from_roll")
            if type(from_roll) is not int or from_roll < 0 or from_roll <= previous_roll:
                raise ValueError(
                    f"states.{state_id}.progression[{index}].from_roll must increase"
                )
            if index == 0 and from_roll != 0:
                raise ValueError(
                    f"states.{state_id}.progression must start at from_roll 0"
                )
            previous_roll = from_roll

            transitions = step.get("transitions")
            if not isinstance(transitions, dict):
                raise ValueError(
                    f"states.{state_id}.progression[{index}].transitions must be an object"
                )
            if not set(transitions) <= edges[state_id]:
                raise ValueError(
                    f"states.{state_id}.progression[{index}] has an illegal transition"
                )
            probabilities = list(transitions.values())
            if any(
                isinstance(probability, bool)
                or not isinstance(probability, (int, float))
                or not math.isfinite(probability)
                or not 0.0 <= probability <= 1.0
                for probability in probabilities
            ):
                raise ValueError(
                    f"states.{state_id}.progression[{index}] has an invalid probability"
                )
            if sum(probabilities) > 1.0 + 1e-9:
                raise ValueError(
                    f"states.{state_id}.progression[{index}] probabilities exceed 1"
                )


def expected_state_profile(progression: list[dict[str, Any]]) -> ExitProfile:
    """Calculate exact expected rolls and target-exit probabilities for one state."""
    if not progression:
        raise ValueError("progression must contain at least one step")
    targets = tuple(dict.fromkeys(
        target
        for step in progression
        for target in step["transitions"]
    ))
    return _expected_profile(
        [step["from_roll"] for step in progression],
        targets,
        [
            tuple(step["transitions"].get(target, 0.0) for target in targets)
            for step in progression
        ],
    )


def _expected_profile(
    from_rolls: list[int],
    targets: tuple[str, ...],
    probability_rows: list[tuple[float, ...]],
) -> ExitProfile:
    survival = 1.0
    roll_contributions = []
    exit_contributions = [[] for _ in targets]

    for index, probabilities in enumerate(probability_rows):
        exit_probability = math.fsum(probabilities)
        stay_probability = max(0.0, 1.0 - exit_probability)
        next_from = from_rolls[index + 1] if index + 1 < len(from_rolls) else None

        if next_from is None:
            if exit_probability <= 0.0:
                return ExitProfile(
                    math.inf,
                    {
                        target: math.fsum(contributions)
                        for target, contributions in zip(targets, exit_contributions)
                    },
                )
            roll_sum = 1.0 / exit_probability
        else:
            block_length = next_from - from_rolls[index]
            if exit_probability <= 0.0:
                roll_contributions.append(survival * block_length)
                continue
            roll_sum = _geometric_roll_sum(stay_probability, exit_probability, block_length)

        roll_contributions.append(survival * roll_sum)
        for target_index, probability in enumerate(probabilities):
            exit_contributions[target_index].append(survival * probability * roll_sum)

        survival = (
            0.0
            if next_from is None
            else survival * stay_probability**block_length
        )

    return ExitProfile(
        math.fsum(roll_contributions),
        {
            target: math.fsum(contributions)
            for target, contributions in zip(targets, exit_contributions)
        },
    )


def expected_metrics(config: Config, options: GeneratorOptions) -> dict[str, float]:
    """Compute exact metrics directly from curves, without building/validating JSON."""
    interval_minutes = options.roll_interval_seconds / 60.0
    balance_curve = build_balance_curve(config)
    plenty_curve = build_plenty_curve(config)
    famine_curve = build_famine_curve(config)
    famine_states = famine_state_ids(options.famine_stage_count)
    famine_weight = config.famine_weight / 100.0

    balance_profile = _expected_profile(
        list(range(CURVE_STEPS)),
        ("plenty", "famine_1"),
        [
            (
                (1.0 - stay / 100.0) * (1.0 - famine_weight),
                (1.0 - stay / 100.0) * famine_weight,
            )
            for stay in balance_curve
        ],
    )
    plenty_profile = _expected_profile(
        list(range(CURVE_STEPS)),
        ("balance",),
        [(1.0 - stay / 100.0,) for stay in plenty_curve],
    )
    famine_profile = _expected_profile(
        list(range(CURVE_STEPS)),
        ("balance", "next"),
        [
            (row["balance"] / 100.0, row["escalation"] / 100.0)
            for row in famine_curve
        ],
    )
    expected_blight_rolls = max(
        1.0,
        options.target_blight_minutes / interval_minutes,
    )
    blight_profile = ExitProfile(expected_blight_rolls, {"balance": 1.0})

    return _metrics_from_profiles(
        balance_profile,
        plenty_profile,
        [famine_profile] * len(famine_states),
        [famine_profile.target_probabilities["next"]] * len(famine_states),
        blight_profile,
        interval_minutes,
    )


def _metrics_from_profiles(
    balance: ExitProfile,
    plenty: ExitProfile,
    famine_stages: list[ExitProfile],
    famine_advance_probabilities: list[float],
    blight: ExitProfile,
    interval_minutes: float,
) -> dict[str, float]:
    famine_duration_parts = []
    famine_survival = 1.0
    for profile, advance_probability in zip(famine_stages, famine_advance_probabilities):
        famine_duration_parts.append(
            famine_survival * profile.expected_rolls * interval_minutes
        )
        famine_survival *= advance_probability
    famine_duration = math.fsum(famine_duration_parts)

    balance_to_plenty = balance.target_probabilities.get("plenty", 0.0)
    balance_to_famine = balance.target_probabilities.get("famine_1", 0.0)
    blights_per_cycle = balance_to_famine * famine_survival
    cycle_minutes = math.fsum((
        balance.expected_rolls * interval_minutes,
        balance_to_plenty * plenty.expected_rolls * interval_minutes,
        balance_to_famine * famine_duration,
        blights_per_cycle * blight.expected_rolls * interval_minutes,
    ))
    if not math.isfinite(cycle_minutes) or cycle_minutes <= 0.0:
        raise ValueError("candidate has no finite return cycle to Balance")

    return {
        "balance_avg": balance.expected_rolls * interval_minutes,
        "plenty_avg": plenty.expected_rolls * interval_minutes,
        "famine_avg": famine_duration,
        "blight_avg": blight.expected_rolls * interval_minutes,
        "blights_per_day": blights_per_cycle * 1440.0 / cycle_minutes,
    }


def score(results: dict[str, float], options: GeneratorOptions) -> float:
    """Keep the original objective weights, now applied to exact expectations."""
    return math.fsum((
        abs(results["balance_avg"] - options.target_balance_minutes) * 5.0,
        abs(results["plenty_avg"] - options.target_plenty_minutes) * 5.0,
        abs(results["famine_avg"] - options.target_famine_minutes) * 10.0,
        abs(results["blights_per_day"] - options.target_blights_per_day) * 150.0,
    ))


def simulate(
    config: Config,
    sim_days: int,
    rng: random.Random,
    options: GeneratorOptions,
) -> dict[str, float]:
    """Run one independent Monte Carlo world for final sanity-check reporting."""
    document = build_generated_config(config, options, generated_at="2000-01-01T00:00:00Z")
    famine_states = famine_state_ids(options.famine_stage_count)
    active_state_ids = state_ids(options.famine_stage_count)
    interval_minutes = options.roll_interval_seconds / 60.0
    target_minutes = sim_days * 1440.0
    state = options.initial_state
    rolls_in_state = 0
    world_minutes = 0.0
    state_minutes = {state_id: 0.0 for state_id in active_state_ids}
    state_visits = {state_id: 0 for state_id in active_state_ids}
    famine_minutes = 0.0
    famine_episodes = 0
    blight_entries = int(state == "blight")

    while not (world_minutes >= target_minutes and state == "balance" and rolls_in_state == 0):
        world_minutes += interval_minutes
        state_minutes[state] += interval_minutes
        if state in famine_states:
            famine_minutes += interval_minutes

        progression = document["states"][state]["progression"]
        step = progression[0]
        for candidate_step in progression:
            if candidate_step["from_roll"] <= rolls_in_state:
                step = candidate_step
            else:
                break

        draw = rng.random()
        cumulative = 0.0
        next_state = state
        for target in active_state_ids:
            cumulative += step["transitions"].get(target, 0.0)
            if draw < cumulative:
                next_state = target
                break

        if next_state == state:
            rolls_in_state += 1
            continue

        state_visits[state] += 1
        if state in famine_states and next_state in ("balance", "blight"):
            famine_episodes += 1
        if next_state == "blight":
            blight_entries += 1
        state = next_state
        rolls_in_state = 0

    elapsed_days = world_minutes / 1440.0
    return {
        "balance_avg": state_minutes["balance"] / max(state_visits["balance"], 1),
        "plenty_avg": state_minutes["plenty"] / max(state_visits["plenty"], 1),
        "famine_avg": famine_minutes / max(famine_episodes, 1),
        "blight_avg": state_minutes["blight"] / max(state_visits["blight"], 1),
        "blights_per_day": blight_entries / elapsed_days,
    }


def optimize(
    options: GeneratorOptions,
) -> tuple[Config, float, dict[str, float], list[SearchRunSummary], int, int]:
    """Run independent seeded searches, then locally polish the best candidate."""
    worker_count = min(options.workers, options.population_size)
    executor_context = (
        ProcessPoolExecutor(
            max_workers=worker_count,
            initializer=_initialize_worker,
            initargs=(options,),
        )
        if worker_count > 1
        else None
    )
    started_at = time.perf_counter()
    best_config = None
    best_score = math.inf
    best_metrics = None
    run_summaries = []

    try:
        for restart in range(options.search_restarts):
            run_seed = options.seed + restart * 1_000_003
            config, score_value, metrics, generations, stagnant = _differential_evolution(
                options,
                run_seed,
                executor_context,
                restart + 1,
            )
            run_summaries.append(
                SearchRunSummary(run_seed, score_value, generations, stagnant)
            )
            print(
                f"Search {restart + 1}/{options.search_restarts} "
                f"seed={run_seed} score={score_value:.6f} "
                f"generations={generations} stagnant={stagnant}",
                flush=True,
            )
            if score_value < best_score:
                best_config, best_score, best_metrics = config, score_value, metrics

        if best_config is None or best_metrics is None:
            raise RuntimeError("no search restart produced a candidate")
        best_config, best_score, best_metrics, polish_iterations, polish_evaluations = (
            _polish_candidate(best_config, options, executor_context)
        )
    finally:
        if executor_context is not None:
            executor_context.shutdown(wait=True, cancel_futures=True)

    print(
        f"Local polish: {polish_iterations} iterations, "
        f"{polish_evaluations} candidate evaluations, score={best_score:.6f}"
    )
    print(f"Optimization runtime: {time.perf_counter() - started_at:.2f} seconds")
    return (
        best_config,
        best_score,
        best_metrics,
        run_summaries,
        polish_iterations,
        polish_evaluations,
    )


def _differential_evolution(
    options: GeneratorOptions,
    seed: int,
    executor: ProcessPoolExecutor | None,
    restart_number: int,
) -> tuple[Config, float, dict[str, float], int, int]:
    rng = random.Random(seed)
    population = [Config.random(rng).as_vector() for _ in range(options.population_size)]
    scores_and_metrics = _evaluate_population(population, options, executor)
    best_score = min(result[0] for result in scores_and_metrics)
    last_improvement = 0
    completed_generations = 0

    for generation in range(options.generations):
        trials = []
        for index, target in enumerate(population):
            choices = [candidate for candidate in range(len(population)) if candidate != index]
            first, second, third = rng.sample(choices, 3)
            mutant = [
                _clamp(
                    population[first][gene]
                    + options.differential_weight
                    * (population[second][gene] - population[third][gene]),
                    *SEARCH_BOUNDS[GENE_NAMES[gene]],
                )
                for gene in range(len(GENE_NAMES))
            ]
            forced_gene = rng.randrange(len(GENE_NAMES))
            trial = tuple(
                mutant[gene]
                if gene == forced_gene or rng.random() < options.crossover_rate
                else target[gene]
                for gene in range(len(GENE_NAMES))
            )
            trials.append(trial)

        trial_results = _evaluate_population(trials, options, executor)
        for index, (trial_score, trial_metrics) in enumerate(trial_results):
            if trial_score <= scores_and_metrics[index][0]:
                population[index] = trials[index]
                scores_and_metrics[index] = (trial_score, trial_metrics)

        generation_best = min(result[0] for result in scores_and_metrics)
        completed_generations = generation + 1
        if generation_best < best_score - 1e-12:
            best_score = generation_best
            last_improvement = completed_generations
            print(
                f"Search {restart_number}: generation {completed_generations:03d} "
                f"score {best_score:.6f}",
                flush=True,
            )
        if completed_generations - last_improvement >= options.generation_patience:
            break

    best_index = min(range(len(population)), key=lambda index: scores_and_metrics[index][0])
    best_score, best_metrics = scores_and_metrics[best_index]
    stagnant_generations = completed_generations - last_improvement
    return (
        Config.from_vector(population[best_index]),
        best_score,
        best_metrics,
        completed_generations,
        stagnant_generations,
    )


def _polish_candidate(
    config: Config,
    options: GeneratorOptions,
    executor: ProcessPoolExecutor | None,
) -> tuple[Config, float, dict[str, float], int, int]:
    """Refine a DE result with deterministic bounded coordinate search."""
    vector = config.as_vector()
    current_score, current_metrics = _evaluate_population([vector], options, executor)[0]
    evaluations = 1
    steps = [
        (SEARCH_BOUNDS[name][1] - SEARCH_BOUNDS[name][0]) * 0.05
        for name in GENE_NAMES
    ]
    completed_iterations = 0

    for iteration in range(options.local_polish_iterations):
        if max(
            step / (SEARCH_BOUNDS[name][1] - SEARCH_BOUNDS[name][0])
            for name, step in zip(GENE_NAMES, steps)
        ) <= options.local_polish_tolerance:
            break

        trials = []
        for gene, name in enumerate(GENE_NAMES):
            lower, upper = SEARCH_BOUNDS[name]
            for direction in (-1.0, 1.0):
                candidate = list(vector)
                candidate[gene] = _clamp(
                    candidate[gene] + direction * steps[gene],
                    lower,
                    upper,
                )
                candidate_vector = tuple(candidate)
                if candidate_vector != vector:
                    trials.append(candidate_vector)

        if not trials:
            break
        trial_results = _evaluate_population(trials, options, executor)
        evaluations += len(trials)
        trial_index = min(range(len(trials)), key=lambda index: trial_results[index][0])
        trial_score, trial_metrics = trial_results[trial_index]
        if trial_score < current_score - 1e-12:
            vector = trials[trial_index]
            current_score = trial_score
            current_metrics = trial_metrics
        else:
            steps = [step * 0.5 for step in steps]
        completed_iterations = iteration + 1

    return (
        Config.from_vector(vector),
        current_score,
        current_metrics,
        completed_iterations,
        evaluations,
    )


_WORKER_OPTIONS: GeneratorOptions | None = None


def _initialize_worker(options: GeneratorOptions) -> None:
    global _WORKER_OPTIONS
    _WORKER_OPTIONS = options


def _evaluate_candidate(
    vector: tuple[float, ...],
    options: GeneratorOptions,
) -> tuple[float, dict[str, float]]:
    config = Config.from_vector(vector)
    metrics = expected_metrics(config, options)
    return score(metrics, options), metrics


def _evaluate_worker(vector: tuple[float, ...]) -> tuple[float, dict[str, float]]:
    if _WORKER_OPTIONS is None:
        raise RuntimeError("worker options were not initialized")
    return _evaluate_candidate(vector, _WORKER_OPTIONS)


def _evaluate_population(
    population: list[tuple[float, ...]],
    options: GeneratorOptions,
    executor: ProcessPoolExecutor | None,
) -> list[tuple[float, dict[str, float]]]:
    if executor is None:
        return [_evaluate_candidate(candidate, options) for candidate in population]
    chunksize = max(1, len(population) // (options.workers * 4))
    return list(executor.map(_evaluate_worker, population, chunksize=chunksize))


def generate_config(options: GeneratorOptions, output_path: Path) -> dict[str, Any]:
    """Optimize, report, and write one config; callable by IDEs, tests, and CI."""
    started_at = time.perf_counter()
    (
        best_config,
        best_score,
        exact_metrics,
        search_runs,
        polish_iterations,
        polish_evaluations,
    ) = optimize(options)
    generated = build_generated_config(best_config, options)
    _write_json(output_path, generated)

    print("\nSearch convergence:")
    for run_number, run in enumerate(search_runs, start=1):
        print(
            f"Run {run_number}: seed={run.seed}, score={run.score:.6f}, "
            f"generations={run.generations}, stagnant={run.stagnant_generations}"
        )
    print(
        f"Local polish summary: {polish_iterations} iterations, "
        f"{polish_evaluations} evaluations"
    )

    validation_runs = [
        simulate(
            best_config,
            options.final_sim_days,
            random.Random(options.seed + run_index + 1),
            options,
        )
        for run_index in range(options.validation_runs)
    ]
    validation_average = _average_metrics(validation_runs)

    print("\nExact expected metrics:")
    print(_format_metrics("Expected", exact_metrics))
    target_deltas = {
        "Balance": exact_metrics["balance_avg"] - options.target_balance_minutes,
        "Plenty": exact_metrics["plenty_avg"] - options.target_plenty_minutes,
        "Famine": exact_metrics["famine_avg"] - options.target_famine_minutes,
        "Blights/day": exact_metrics["blights_per_day"] - options.target_blights_per_day,
    }
    print(
        "Target deltas: "
        + ", ".join(f"{name}={delta:+.4f}" for name, delta in target_deltas.items())
    )
    print("\nMonte Carlo sanity checks:")
    for run_index, metrics in enumerate(validation_runs, start=1):
        print(_format_metrics("Run {}".format(run_index), metrics))
    print(_format_metrics("Average", validation_average))
    print("Monte Carlo approximate 95% t-intervals:")
    for metric, (mean, half_width) in _validation_intervals(validation_runs).items():
        if half_width is None:
            print(f"  {metric}: {mean:.4f} (need at least two runs for an interval)")
        else:
            print(f"  {metric}: {mean:.4f} +/- {half_width:.4f}")
    print(f"Best score: {best_score:.4f}")
    print(f"Seed: {options.seed}")
    print(f"Total runtime: {time.perf_counter() - started_at:.2f} seconds")
    print(f"Workers: {min(options.workers, options.population_size)}")
    print(f"Config saved to {output_path}")
    return generated


def main() -> None:
    """Run using the editable CONFIG constants above."""
    generate_config(options_from_config(), OUTPUT_PATH)


def _geometric_roll_sum(stay_probability: float, exit_probability: float, count: int) -> float:
    if stay_probability == 0.0:
        return 1.0
    return -math.expm1(count * math.log(stay_probability)) / exit_probability


def _average_metrics(runs: list[dict[str, float]]) -> dict[str, float]:
    return {
        name: math.fsum(run[name] for run in runs) / len(runs)
        for name in runs[0]
    }


def _validation_intervals(
    runs: list[dict[str, float]],
) -> dict[str, tuple[float, float | None]]:
    degrees_of_freedom_critical = {
        1: 12.706,
        2: 4.303,
        3: 3.182,
        4: 2.776,
        5: 2.571,
        6: 2.447,
        7: 2.365,
        8: 2.306,
        9: 2.262,
        10: 2.228,
        11: 2.201,
        12: 2.179,
        13: 2.160,
        14: 2.145,
        15: 2.131,
        16: 2.120,
        17: 2.110,
        18: 2.101,
        19: 2.093,
        20: 2.086,
        21: 2.080,
        22: 2.074,
        23: 2.069,
        24: 2.064,
        25: 2.060,
        26: 2.056,
        27: 2.052,
        28: 2.048,
        29: 2.045,
        30: 2.042,
    }
    run_count = len(runs)
    means = _average_metrics(runs)
    intervals = {}
    for metric, mean in means.items():
        if run_count < 2:
            intervals[metric] = (mean, None)
            continue
        squared_deviations = math.fsum((run[metric] - mean) ** 2 for run in runs)
        sample_deviation = math.sqrt(squared_deviations / (run_count - 1))
        standard_error = sample_deviation / math.sqrt(run_count)
        critical = degrees_of_freedom_critical.get(run_count - 1, 1.96)
        intervals[metric] = (mean, critical * standard_error)
    return intervals


def _format_metrics(label: str, metrics: dict[str, float]) -> str:
    return (
        f"{label}: Balance={metrics['balance_avg']:.2f} min, "
        f"Plenty={metrics['plenty_avg']:.2f} min, "
        f"Famine={metrics['famine_avg']:.2f} min, "
        f"Blight={metrics['blight_avg']:.2f} min, "
        f"Blights={metrics['blights_per_day']:.3f}/day"
    )


def _clamp(value: float, minimum: float, maximum: float) -> float:
    return max(minimum, min(maximum, value))


def _utc_timestamp() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds").replace("+00:00", "Z")


def _write_json(output: Path, data: dict[str, Any]) -> None:
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = output.with_name("." + output.name + ".tmp")
    payload = json.dumps(data, indent=2, allow_nan=False) + "\n"
    temporary.write_text(payload, encoding="utf-8")
    temporary.replace(output)


if __name__ == "__main__":
    main()