# `generated_config.json` (schema version 1)

`generated_config.json` holds all of Feast and Famine's balancing: the roll interval, the
starting state, and the transition probabilities for each state and each stage of
escalation. A schema-v1 file belongs in `config/FeastAndFamine/`.

`config_generator.py` emits this schema directly. It evaluates expected state durations and
Blight frequency deterministically from the progression tables, then searches the bounded
parameter space with differential evolution. Seeded Monte Carlo worlds are run only after
optimization as an independent sanity check. Both calculations follow the mod's per-state roll
counter and transition graph.

The mod **reads** this file and nothing else. It never computes, adjusts or normalizes a
probability. To generate a fresh file, run `python3 config_generator.py`; to apply changed data,
run `/faf reload` or restart the server.

This document defines the schema accepted by the mod. The checked-in example is in
[generated_config.example.json](generated_config.example.json).

## Generator

The generator uses only the Python standard library and supports Python 3.9 or newer.

By default, the script runs three independent searches, each with 500 generations of 2,000
candidates, and validates the winner over five 5,000-day Monte Carlo runs. Each search can stop
after 75 generations without improvement, then the best candidate is locally polished for up to
80 iterations. Candidate scoring uses exact expected values, not sampled estimates. A benchmark
of 100,000 evaluations found two workers fastest in this environment; set `WORKERS = 1` in the
`CONFIG` section to run serially. Output defaults to
`config/FeastAndFamine/generated_config.json`, which is ignored by Git as runtime balancing data.
Set `SEED` in the `CONFIG` section to reproduce a run across worker counts:

With the checked-in defaults on the current two-worker environment, a full run completed in
114.23 seconds. Its exact expected values were Balance 59.9912 minutes, Plenty 44.9990 minutes,
Famine 29.9992 minutes, Blight 30.0000 minutes, and 1.0000 Blights per day. This is a timing and
model check, not a guarantee of matching balance in live gameplay.

```bash
python3 config_generator.py
```

Edit the constants in the `CONFIG` section to change the output path, roll interval, initial state,
target average minutes in Balance/Plenty/Famine, target Blight duration and frequency, population
size, generations, number of independent restarts, stagnation patience, differential weight,
crossover rate, local-polish iterations/tolerance, final validation length and count, workers, or
seed. Then run the script directly from a terminal or use Run in an IDE.

The original percentage curves retain their roles but now map to legal mod transitions:

* Balance's chance to leave is split between Plenty and Famine I using `famine_weight`.
* Plenty can only transition to Balance.
* Each Famine stage uses the stay, recovery-to-Balance, and escalation probabilities. Escalation
  moves Famine I → II → III → Blight; the same optimized famine curve is used at each stage, and
  its roll index resets when the mod enters the next state.
* Blight returns to Balance with a constant per-roll recovery probability chosen for the target
  duration. The expected duration is at least one roll interval.

The optimizer's Famine duration target measures the complete Famine I-III episode, ending on
recovery to Balance or escalation to Blight. Blight frequency counts entries into Blight per
simulated world day.

For a progression block with per-roll stay probability $s$ and $n$ rolls before the next block,
the expected rolls contributed by that block are $1+s+\ldots+s^{n-1}$. The final block uses the
infinite geometric tail $1/(1-s)$. Exit probabilities are accumulated over those same survival
weights. Balance-to-Balance cycles then give the long-run Blight rate by expected Blight entries
divided by expected cycle duration. Results are exact for the encoded probabilities up to floating-
point arithmetic; the optimizer itself is numerical and does not claim a proven global optimum.
Search output includes each restart's seed, best score, completed generations and stagnation count,
then the local-polish work. It also prints signed target deltas and approximate 95% Student-t
intervals across the independent Monte Carlo sanity runs; those intervals describe simulation
noise, not uncertainty in the analytic expectation.

## Format

```json
{
  "schema_version": 1,
  "generator": { "name": "config_generator.py", "version": "3.0.0", "generated_at": "2026-12-01T12:00:00Z" },
  "scheduler": { "roll_interval_seconds": 1800, "initial_state": "balance" },
  "states": {
    "balance": {
      "progression": [
        { "from_roll": 0, "transitions": { "plenty": 0.05, "famine_1": 0.10 } },
        { "from_roll": 6, "transitions": { "plenty": 0.05, "famine_1": 0.25 } }
      ]
    },
    "famine_1": {
      "progression": [
        { "from_roll": 0, "transitions": { "balance": 0.30, "famine_2": 0.10 } }
      ]
    }
  }
}
```

| Key | Required | Meaning |
|---|---|---|
| `schema_version` | yes | Must be `1`. |
| `generator.name`, `.version`, `.generated_at`, `.seed`, `.settings` | no | Generator identity, timestamp, reproducibility seed, and optimizer settings. Name/version/time are shown in `/faf info` and webhooks. |
| `scheduler.roll_interval_seconds` | yes | Active server time between rolls, a whole number greater than 0. |
| `scheduler.initial_state` | no | The state of a new world. Default `balance`. |
| `states.<state>.progression` | per state | A list of steps, used to escalate the longer a state lasts (below). |
| `…progression[i].from_roll` | yes | The step applies once at least this many rolls have been made in the state. |
| `…progression[i].transitions` | yes | Target state → probability for one roll. May be `{}` (never leave). |

State ids are `plenty`, `balance`, `famine_1`, `famine_2`, `famine_3` and `blight`. Any key the
mod does not know is ignored, so later generator versions can add fields.

## How a roll uses it

1. `n` = the number of rolls already made in the current state. It resets to 0 on every
   transition, including manual ones.
2. The step used is the one with the greatest `from_roll` ≤ `n`.
3. The mod draws one number `d` in [0, 1). The draw is fixed by the world's saved seed and the
   global roll number.
4. The mod goes through the step's targets in this order: Plenty, Balance, Famine I, II,
   III, Blight. It adds up their probabilities and moves to the first target where `d` is below
   the running total.
5. If `d` is above every target's total, the state stays. That leftover probability is the
   chance of staying.

## Validation

The mod rejects the whole file if any of these is true:

* `schema_version` is not 1, or `roll_interval_seconds` is missing, not a whole number, or ≤ 0;
* `initial_state` or any state or target key is not a known state, or a state is listed twice;
* a target is not a legal transition from its state (see the README's transition table);
* a probability is not a number in [0, 1], or a target is listed twice in one step;
* a step's probabilities add up to more than 1 (with 1e-9 tolerance for rounding);
* `from_roll` is negative, the steps are not in strictly increasing `from_roll` order, or the
  first step's `from_roll` is not 0;
* `progression` is not a list, or a step or `transitions` is not an object.

All problems are reported together, with their JSON paths, in the server log and to the
sender of `/faf reload`.

A state with no entry under `states` never changes by roll. This is only logged as a warning.

What happens when the file is missing or invalid:

| When | Missing | Invalid |
|---|---|---|
| Startup | The scheduler is inactive; commands still work. | The scheduler is inactive; the problems are logged. |
| `/faf reload` | The file loaded earlier stays in use. | The reload is rejected; the earlier file and `config.yaml` stay in use. |
