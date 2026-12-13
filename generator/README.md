# Feast & Famine generator

The generator balances the world. You describe what the world should feel like in
`targets.yaml`; it writes `balancing.yaml`, the one file that decides how long states last and
where they go. Everything else (names, tiers, messages, effects) is yours and is never touched.

It has two modes. Neither takes arguments: open the file in VS Code and press **Run** (or pick
"Generator: Generate" / "Generator: Analyze" in Run and Debug).

| File | What it does |
|---|---|
| `generate.py` | Reads `targets.yaml`, solves for the timing and chances, writes `balancing.yaml`, then analyzes the folder as written. Report: `reports/generate.md` |
| `analyze.py` | Reads the folder as it is and reports what it does. Changes nothing. Report: `reports/analyze.md` |

Requirements: Python 3.10 or newer. On the first run, `ruamel.yaml` is installed into
`generator/.packages` (ignored by git) with the interpreter's own pip. No virtual environment or
setup step is needed.

## The rule it balances

Every state follows the same rule (see the top of `balancing.yaml`):

1. The world waits (a fresh draw from `evaluation`: min to max, usually near typical), then
   evaluates.
2. It changes with chance `start + rise x held`, never above `max`, where `held` is the number
   of evaluations this visit has already held. That is the state's memory.
3. A change goes to a destination by the fixed split `to`, after a transition warning.

Nothing is decided in advance. Balance and Plenty show their age as tier_1, tier_2 and tier_3
(one tier older per evaluation held, tier_3 sticky); that is presentation only.

## Targets

`targets.yaml` names the folder to write (`config:`, relative to `targets.yaml`; by default the
mod's shipped defaults in `../autogen/FeastAndFamine`). To tune a server, point it at that
server's `config/FeastAndFamine`, run Generate, then run `/faf reload` in game.

Per state:

| Key | Meaning |
|---|---|
| `average-duration` | Mean length of one visit, including the warning before it ends |
| `evaluation` | How long the world waits between evaluations in this state, `{ min, typical, max }`. Copied to `balancing.yaml` as written |
| `memory` | How much likelier change is late in a visit than at its start. The chance climbs from `start` to `memory x start`, reaching it about when a typical visit would end. 1 = no memory |

World-wide:

| Key | Meaning |
|---|---|
| `balance-to-plenty` | Of Balance's changes, the share that go to Plenty. The rest begin a famine |
| `blights-per-day` | How often the world falls into Blight per 24 h of active time. The generator finds how often each famine stage worsens instead of recovering |
| `worsen-weight` | Optional: makes some famine stages more or less likely to worsen than others |

## How it solves

For one visit, let *q_n = min(max, start + rise x n)* and *R_n = prod_{j<n}(1 - q_j)*, the chance
that a visit holds its first *n* evaluations. Then:

* evaluations per visit *E = sum_n R_n* (once *q_n* stops rising the tail is geometric);
* mean visit = *E x mean wait + mean warning*;
* tier_2 is reached with chance *R_1* and tier_3 with chance *R_2*.

The solver:

1. **Evaluations.** *E = (average-duration - mean warning) / mean wait*.
2. **Memory.** For a start chance *s*: *rise = (memory - 1) x s / E*, *max = memory x s* (at most 95%).
   Bisect *s* until a visit makes *E* evaluations on average.
3. **Round.** rise and max are rounded to 0.1%, *s* is solved again for them and rounded to 0.1%.
4. **Destinations.** Balance splits by `balance-to-plenty`. Each famine stage splits into worsen
   and recover by a common worsen share, found by bisection on the semi-Markov chain's Blight
   rate.
5. **Check.** `balancing.yaml` is written whole (the same targets always give the same bytes),
   read back and analyzed, so the report shows what the file really does. Targets that cannot
   be met are reported as notes; they are never silently bent.

The reports add a seeded Monte Carlo of the mod's own evaluation loop: p10, median and p90 visit
lengths, how many visits reach each tier, and the share of days that see a Blight.

## Tests

```
cd generator
python -m unittest discover -s tests
```

They check that the grammar and the checks on `balancing.yaml` match the mod, that the exact
model matches the simulation, that Generate hits the targets, writes only `balancing.yaml`, is
idempotent and matches the shipped file, and that infeasible, invalid or retired targets are
reported.
