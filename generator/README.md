# Feast & Famine generator

The generator balances the world. You describe what the world should feel like, and it writes
the timing and chances that produce it into the mod's normal configuration files. There is no
separate generated format: run it, and the configuration is updated.

It has two modes. Neither takes arguments: open the file in VS Code and press **Run** (or pick
"Generator: Generate" / "Generator: Analyze" in Run and Debug).

| File | What it does |
|---|---|
| `generate.py` | Reads `targets.yaml`, solves for the timing and chances, writes them into the config folder, then analyzes the files as written. Report: `reports/generate.md` |
| `analyze.py` | Reads the config folder as it is and reports what it does. Changes nothing. Report: `reports/analyze.md` |

Requirements: Python 3.10 or newer. On the first run, `ruamel.yaml` is installed into
`generator/.packages` (ignored by git) with the interpreter's own pip. No virtual environment or
setup step is needed.

## Targets

`targets.yaml` names the folder to write (`config:`, relative to `targets.yaml`; by default the
mod's shipped defaults in `../autogen/FeastAndFamine`). To tune a server, point it at that
server's `config/FeastAndFamine`, run Generate, then run `/faf reload` in game.

Per state:

| Key | Meaning |
|---|---|
| `average-duration` | Mean length of one visit, including the warning before it ends |
| `phases-seen` | Mean evaluations per visit: how far through its phases a typical visit gets. This sets narrative pacing |
| `memory` | Each phase's chance to change is this many times the one before (1 = no memory). This is what makes a long-lived state restless |
| `spread` | How much each wait varies around its typical length (min/max = typical ∓ spread). Waits are drawn from a PERT distribution, so most fall near the typical wait |

World-wide:

| Key | Meaning |
|---|---|
| `plenty-share` | Of Balance's changes, the share that go to Plenty. The rest begin a famine |
| `blights-per-day` | How often the world falls into Blight per 24 h of active time. The generator finds how often each famine stage worsens instead of recovering |
| `worsen-weight` | Optional: makes some famine stages more or less likely to worsen than others |

## What it writes, and what it leaves alone

It writes exactly two things:

* each state's `evaluation` (in `states/<state>.yaml`);
* each phase's `chances`.

They are replaced line by line, so everything else in the file stays exactly as written:

* phase lists, ids, names, `silent` and `repeat`;
* effects and boss bar settings;
* comments and spacing.

It never touches `messages/`, `settings.yaml` or `webhooks.yaml`.

**Phases are yours.** Add, remove, rename or reorder phases in `states/<state>.yaml`, then run
Generate: it spreads the chances over whatever phases exist. It always writes a chance for every
phase, so hand-tuned chances are replaced. A phase's own `evaluation:` override is respected:
the generator counts it and fits the rest of the state's timing around it.

## How it solves

For one visit to a state with phases 0…P−1, leave chance *q_k* and mean wait *w_k*, define
*R_k = ∏_{j<k}(1 − q_j)*, the chance of reaching phase *k*. Then:

* evaluations per visit = *Σ_{k<P−1} R_k + R_{P−1}/q_{P−1}*;
* mean visit = *Σ_{k<P−1} R_k·w_k + R_{P−1}·w_{P−1}/q_{P−1} + E[warning]*.

The solver works in five steps:

1. **Leave chances.** Set *q_k = min(95%, q₀·memory^k)* and bisect *q₀* until the evaluations per
   visit equal `phases-seen`.
2. **Typical wait.** Choose it so the mean visit equals `average-duration`. Phases with their own
   timing are counted at their own mean.
3. **Destinations.** Split each *q_k* over destinations. Balance splits by `plenty-share`. Each
   famine stage splits by a common worsen share, found by bisection on the semi-Markov chain's
   Blight rate.
4. **Round.** Chances are rounded to 0.1% and waits to whole seconds.
5. **Check.** The written files are read back and analyzed, so the report shows what the
   configuration really does. Targets that cannot be met are reported as notes; they are never
   silently bent.

The reports add a seeded Monte Carlo of the mod's own evaluation loop. It gives:

* p10, median and p90 visit lengths;
* how far visits get through their phases;
* the share of days that see a Blight.

## Tests

```
cd generator
python -m unittest discover -s tests
```

The tests check four things:

* The grammar matches the mod.
* The exact model matches the simulation.
* Generate hits the targets.
* Only `evaluation` and `chances` lines change. This includes CRLF files, block-style timings and
  missing `chances` keys.

Generate is idempotent, and infeasible or invalid targets are reported.
