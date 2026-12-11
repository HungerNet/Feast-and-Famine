# `generated_config.json` (schema version 2)

This file is the balancing authority: roll interval, initial state, configured famine-stage count,
and transition probabilities. It belongs in `config/FeastAndFamine/`. The mod reads these values
without recalculating or normalizing probabilities.

Generate it with `python3 config_generator.py`. Edit the constants near the top of the script:
`ROLL_INTERVAL_SECONDS` controls the active-tick interval (300 = 5 minutes, 900 = 15 minutes),
`FAMINE_STAGE_COUNT` selects 1–12 famine tiers, and the target constants set average durations and
Blights per 1,440 simulated active minutes. Durations and frequency are averages, not guarantees.
The current optimizer does not target total famine-plus-Blight occupancy.

## Progression Model

The active graph is Plenty → Balance → Famine I → … → Famine N → Blight. Plenty returns to
Balance; every famine tier and Blight can return to Balance. The same optimized famine curve is
used for every tier. Each state has its own roll counter, reset on entry. The final configured
famine tier escalates to Blight.

The optimizer's Famine duration target measures the complete Famine I–N episode, whether it ends
by recovering to Balance or escalating to Blight. `TARGET_BLIGHT_MINUTES` controls expected Blight
duration; `TARGET_BLIGHTS_PER_DAY` is a long-run frequency target, not a quota. The simulated day
is 1,440 active minutes.

## Format

```json
{
  "schema_version": 2,
  "generator": {
    "name": "config_generator.py",
    "version": "4.0.0",
    "generated_at": "2026-12-11T12:00:00Z"
  },
  "scheduler": {
    "roll_interval_seconds": 900,
    "initial_state": "balance",
    "famine_stage_count": 2
  },
  "states": {
    "plenty": {
      "progression": [
        { "from_roll": 0, "transitions": { "balance": 0.1 } }
      ]
    },
    "balance": {
      "progression": [
        { "from_roll": 0, "transitions": { "plenty": 0.1, "famine_1": 0.1 } }
      ]
    },
    "famine_1": {
      "progression": [
        { "from_roll": 0, "transitions": { "balance": 0.2, "famine_2": 0.1 } }
      ]
    },
    "famine_2": {
      "progression": [
        { "from_roll": 0, "transitions": { "balance": 0.2, "blight": 0.1 } }
      ]
    },
    "blight": {
      "progression": [
        { "from_roll": 0, "transitions": { "balance": 0.2 } }
      ]
    }
  }
}
```

The generator emits the core states (`plenty`, `balance`, `blight`) and every famine tier from
`famine_1` through `famine_N`. Targets must follow the graph above. Probabilities for a step may
sum to less than one; the remainder is the chance to stay in the current state. The mod accepts a
missing state's progression with a warning; that state then never changes automatically.

| Field | Requirement | Meaning |
|---|---|---|
| `schema_version` | Required, exactly `2` | Rejects incompatible balancing formats. |
| `scheduler.roll_interval_seconds` | Required positive integer | Active server time between rolls. |
| `scheduler.initial_state` | Optional, defaults to `balance` | Must be active for the configured tier count. |
| `scheduler.famine_stage_count` | Required integer, 1–12 | Number of sequential famine tiers. |
| `states.<id>.progression` | Generated for each state | Ordered roll-count steps for transition probabilities. |
| `progression[].from_roll` | Required; first is `0`, then strictly increasing | Selects the step after this many completed rolls in the state. |
| `progression[].transitions` | Required object | Target state to probability for one roll. `{}` means always stay. |

## Roll Semantics

1. The roll counter is the number of completed rolls in the current state; it resets on every
   transition, including manual changes.
2. The selected step has the greatest `from_roll` not greater than that counter.
3. A deterministic draw is derived from the world's saved random seed and global roll index.
4. Targets are considered in canonical order: Plenty, Balance, Famine I through N, Blight. The
   first target whose cumulative probability exceeds the draw is selected.
5. If the draw exceeds the sum of listed probabilities, the current state stays.

## Validation and Reload

The whole balancing file is rejected for an unsupported schema version, missing/invalid stage
count or interval, inactive state IDs, illegal transitions, invalid probabilities, probabilities
over 1, or unordered progression steps. Missing active-state progression is allowed but warns that
the state will never change automatically.

`/faf reload` validates `generated_config.json` and all three YAML files as one transaction. If a
reload fails, the previously loaded files remain active. Reducing the stage count while currently
in a tier that would be removed is rejected; move the world to Balance first. On startup, a saved
state whose stage is no longer active is reset to Balance and logged.

Schema-v1 generated files and the old monolithic `config.yaml` are intentionally unsupported.
Regenerate balancing data and create `settings.yaml`, `states.yaml`, and `webhooks.yaml` before
upgrading the mod.