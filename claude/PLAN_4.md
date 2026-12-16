# PLAN 4: Tiers by age (a targeted correction)

Written after reading `claude/PLAN_1.md` … `claude/REPORT_3.md`, the engine, config, display,
command and webhook code, the generator, the CI boot test and the HungerNet Bot integration.
**No code was changed before this file was written.** The round-3 work is still uncommitted in
both repositories; this round builds on it.

---

## 1. The problem, restated

Round 3 derives the tier from memory: `tier = min(held, 2) + 1`. A tier therefore lasts exactly
one evaluation, and `tier_3` lasts the rest of the visit. With about 9 evaluations per Balance
visit and 4.5 per Plenty visit:

| State | tier_1 | tier_2 | tier_3 | visits reaching tier_3 |
|---|---|---|---|---|
| Balance | 11% | 11% | **78%** | 92% |
| Plenty | 22% | 20% | **58%** | 82% |

(share of visit time; recomputed for this plan with the age-distribution prototype below)

"Old" is what players see almost all the time, so it stops meaning anything.

There is a second, quieter problem with the same rule: **tier messages reveal evaluation
timing.** "The land has grown restless" is posted at the exact moment the world first
reconsidered and held. Round 3 rejected "the world holds" messages for this reason (A11), but
the first two holds of every Balance and Plenty visit are announced anyway.

## 2. Options considered

| Option | Evens out the tiers? | Leaks evaluation timing? | Owner can reason about it? | Verdict |
|---|---|---|---|---|
| Keep "one tier per held evaluation" | No (78% tier_3) | Yes | Yes | The problem |
| Every *k*-th held evaluation (`k` per state) | Coarsely (integer k; Plenty has only ~4.5 evaluations to split) | Yes | Hardly ("k = 3") | Rejected |
| Held-count thresholds (`tier_2` after *a* holds, `tier_3` after *b*) | Roughly | Yes | Hardly | Rejected |
| Age thresholds at ⅓ and ⅔ of the **average** visit | Partly (Balance 32 / 25 / **44%**) | No | Yes | Close, but tier_3 still dominates: the long tail of long visits lands in it |
| **Age thresholds that split visit time evenly** | **Yes (33 / 33 / 33%)** | **No** | **Yes** ("Balance turns Restless after about an hour") | **Chosen** |
| Visit-length terciles (equal *reach*) | No (tier_1 53–59%) | No | Yes | Rejected: Young dominates instead |

Prototype figures for the shipped balancing (lattice model, checked against a 60 000-visit
simulation):

| | tier_2 begins | tier_3 begins | time in tier 1 / 2 / 3 | visits reaching 2 / 3 |
|---|---|---|---|---|
| Balance (3h average) | 1h 3m | 2h 31m | 33 / 33 / 33% | 83% / 51% |
| Plenty (1h 30m average) | 30m | 1h 11m | 33 / 33 / 33% | 89% / 58% |

Every visit starts Young. Most get to Aging. About half get Old, and only those that are
genuinely old do. Old Balance is also where the chance of change is near its peak (at 2h 31m it
has held about 7 times: 13.8% of a possible 16.1%), so "Old" still honestly means "ripe for
change". It just no longer means "any visit older than 40 minutes".

## 3. The design

**A tier is a name for the state's age, and it begins at a fixed age.**

```yaml
# balancing.yaml (generator-written, hand-editable)
balance:
  evaluation: { min: 15m, typical: 20m, max: 25m }
  change: { start: 5.4%, rise: 1.2%, max: 16.1% }
  to: { plenty: 40%, famine_1: 60% }
  tiers: { tier_2: 1h 3m, tier_3: 2h 31m }      # NEW: the ages at which tier_2 and tier_3 begin
```

* `tier = 1`, `2` or `3` depending on whether the state's age has reached `tier_2` or `tier_3`.
  Age is active server time, already persisted (`totalActiveTicks − stateEnteredTick`). The tier
  is still **derived, never stored**, and `state.json` stays format 3, unchanged.
* **Tiers still have no mechanics.** Memory (the chance of change) still rises with every
  evaluation held, exactly as in round 3. Only the *label* moves from "evaluations held" to
  "age".
* **Evaluation timing is no longer visible.** A tier begins at an age that has nothing to do with
  when the world evaluates.
* **Uncertainty is untouched.** Players may learn that Balance turns Restless after about an hour,
  but they could already read the age (`{age}`, `/faf state` "Lasted"). When and where the state
  changes is still decided only by evaluations. Tier ages are deliberately not randomised: that
  would be cleverness with no player benefit.
* The ages live in `balancing.yaml` because they are numbers derived from the balancing (they
  move when durations move), and the generator owns that file. `states/<state>.yaml` keeps the
  words (names, colours, messages), as in round 3.

### Engine rules

| Situation | Behaviour |
|---|---|
| A tick on which the age reaches a tier's start | `onTierChanged` with the new cause **`age`**, unless a change is pending (the warning is already speaking; the state is about to end) |
| Evaluation holds | `held + 1`; no tier event (the age-based tier did not move) |
| Restart | No event: a tier begins on one exact tick, so nothing is replayed or skipped |
| Reload that moves the ages | The tier silently follows the new ages (no event, forward or back); the boss bar refreshes |
| `/faf state set <state> <tier>` | The state's **age becomes the start of that tier**, and its memory becomes what a visit of that age has typically held: `held = ⌊age ÷ mean wait⌋`. One sentence for admins: "it is now as old as that tier". Same state: the tier moves and the age is set. Other state: it begins at that tier's age |
| Evaluations off (`world.evaluations: false`) | Age still runs, so tiers still advance. Age is what the tier names; documented |
| `tiers` missing in `balancing.yaml` (a 2.0-dev.2 file) | **Warning**, not an error. Fallback: `tier_2` at one mean wait, `tier_3` at two (about the round-3 feel), and the warning says to run the generator. A dev.2 server keeps running |
| `tiers` on a famine or Blight | Error: "Famine I has no tiers" (as in `states/`) |
| Validation | `tier_2` and `tier_3` both required, durations with units, `0 < tier_2 < tier_3`; `tier_1` is refused ("tier_1 always begins with the state") |

## 4. Generator

* **New model of visit length** (`fafgen/ages.py`). `N` (the evaluation that changes) does not
  depend on the waits, so `T = S_N + W`, where `S_n` is a sum of `n` PERT waits and `W` the
  warning. Waits are put on a lattice of 1/40 of the mean wait and convolved, so the distribution
  of `T` is exact up to that grain (about 30 s for Balance). From it:
  `E[min(T, t)]`, the share of visit time in each tier, and the share of visits that reach each
  tier.
* **Generate** solves the tier ages after the change shape is rounded: bisect `t` so that
  `E[min(T, t₂)] = w₁·E[T]` and `E[min(T, t₃)] = (w₁ + w₂)·E[T]`, then round to the minute.
* **Target** (`targets.yaml`, world-level, optional): `tier-time: { tier_1: 1, tier_2: 1,
  tier_3: 1 }`, relative weights like `worsen-weight`; the default is even thirds.
* **Analyze** reports, per tier: name, begins at, visits that reach it, share of visit time, and
  (Generate) the target share. The World section adds tier changes per day (Discord volume
  with `tier-changes` on).
* **Simulation** measures time per tier by age, and tests compare it with the exact figures.
* `balancing.yaml` header and the generator README explain tier ages; `files.py` parses and
  writes `tiers` with the mod's own checks.

## 5. HungerNet Bot

* The bot already shows **Cause** only for admin causes, so the new `age` cause needs no code
  change. The webhook schema stays **3**: a new cause value is additive, and no field changes.
* Update the docstring, default config comments, README and tests: tiers change with age
  ("after about an hour"), not at evaluations; a test for an `age` tier event.
* Discord volume drops slightly (fewer visits reach tier_3), and the `tier-changes: false`
  default stays.

## 6. Commands and display

* Players: unchanged (state · tier, Lasted).
* Admins (`/faf state`, `state-next`): "Held: N evaluation(s)" and "Next tier: tier_3 at 2h 31m".
* `/faf debug`: "Tiers: tier_2 at 1h 3m, tier_3 at 2h 31m". `debug evaluate` no longer says "it
  now feels …" (holding does not change the tier).
* `DisplayText` derives `{tier}` from age. The boss bar keeps filling one third per tier.

## 7. Files expected to change

* **Java common**: `Balancing` (tier ages), `Tier` (drop held mapping), `StateDefinition`,
  `FafConfig`, `ConfigLoader`, `WorldEngine`, `Cause`, `TierChange`, `DisplayText`,
  `FafCommandHandler`, `WebhookPayloads` (cause only), tests.
* **Fabric**: `PlayerDisplay` only if the tier API changes.
* **Config**: `autogen/FeastAndFamine/balancing.yaml` (regenerated), `states/balance.yaml` and
  `states/plenty.yaml` (tier comments; tier_3 text can now be late-visit text).
* **Generator**: `model.py`, `ages.py` (new), `markov.py`, `solve.py`, `simulate.py`,
  `files.py`, `report.py`, `targets.yaml`, `README.md`, tests, reports.
* **CI**: `ci/boot_test.py` (a deterministic tier-by-age check).
* **Docs**: `README.md`, `BUILDING.md`, `CHANGELOG.md`, `version.yaml` (2.0-dev.3).
* **Bot**: `feastandfamine.py` (docstring), `defaultconfigs/config.yaml`, `README.md`,
  `tests/test_feastandfamine.py`.

## 8. Risks

| Risk | Mitigation |
|---|---|
| Tier ages go stale when an owner hand-edits `evaluation` or `change` | Analyze reports time per tier, so a lopsided split is visible; the header says to re-run Generate |
| The lattice model drifts from the mod | Tests compare it with the seeded simulation of the mod's loop (shares within ~1%) |
| A dev.2 `balancing.yaml` without `tiers` | Loads with a warning and a fallback (§3) |
| Players learn the exact tier ages | Harmless: age is already shown, and tiers predict nothing about where or when the state changes |
| Tiers keep aging while evaluations are off | Documented; an owner freezing the world for an event can also set long tier ages |
| A tier crossing during the warning delay is not announced | Intended; the change is moments away and the warning is speaking |

## 9. Assumptions

| # | Assumption |
|---|---|
| D1 | "Meaningful portions of the lifecycle" means each tier gets about a third of the time players spend in that state. Owners can weight it (`tier-time`) |
| D2 | Version becomes 2.0-dev.3 (a new `balancing.yaml` key and changed behaviour within the unreleased 2.0 line) |
| D3 | Nothing is committed in either repository, as in rounds 2 and 3 |

## 10. Implementation order

1. Java config (`Balancing.TierAges`, loader, validation, fallback warning) and engine (age
   crossing, admin tier = age, cause `age`), display and commands; JUnit.
2. Generator (`ages.py`, solve, report, simulate, files, targets); tests; run Generate, then
   Analyze; copy the new `balancing.yaml` into the mod's tests via the shipped-file test.
3. Shipped state text and comments; docs; version.
4. Bot docs and tests; run the suite.
5. Builds (1.21.11 and 26.3) and boot tests where the environment allows.
6. `claude/REPORT_4.md`.
