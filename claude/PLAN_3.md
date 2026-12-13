# PLAN 3: Simplification pass (ages, not phases)

Written after reading `claude/PLAN_1.md`, `claude/REPORT_1.md`, `claude/PLAN_2.md`,
`claude/REPORT_2.md` and `claude/REVIEW_BRIEF_2.md`, the current mod (common, fabric, autogen,
generator, ci) and the HungerNet Bot integration (uncommitted round-2 changes in `HungerBot/Bot`).
**No code was changed before this file was written.**

---

## 1. Understanding of the requested redesign

### How we got here

| Round | Model | What worked | What went wrong |
|---|---|---|---|
| 1 | One global roll every 30 min; `from_roll` probability table; boss bar counted down | Durable, deterministic, simple | A visible metronome; future fixed by seed + roll index; no narrative |
| 2 | Evaluations at variable PERT-drawn intervals; **unlimited named phases per state**, each with its own chances, timing, `silent`, `repeat` and message pool; honest warnings; split config folder (15 files); permanent generator writing `chances` lines in place | Uncertainty, variable timing, state memory, honest warnings, generator with exact model and Analyze mode | Phases became a second (and third) progression system. Famine had sub-phases *and* stages. 26 phases to name, write and balance. Generator needed line-level YAML surgery. Discord got dozens of phase posts a day. Config spread over 15 files |

### What this round keeps (non-negotiable)

1. **World uncertainty.** Entering a state selects nothing. The destination exists only once an
   evaluation has drawn it.
2. **Variable, state-aware evaluation timing.** `{ min, typical, max }` per state, PERT-weighted.
3. **State memory.** The chance of change rises the longer a state holds.
4. **Honest transition warnings.** Saved pending change → warning → delay → change.
5. **Generator** with Generate and Analyze modes, runnable from VS Code's Run button.
6. **Configurable messaging**; information hiding (no chances, counters or timers for players).

### What this round changes

**One progression concept per axis, no more:**

| Axis | Who has it | Visible as | Mechanics |
|---|---|---|---|
| **Age** (memory) | every state | state age; **tiers** for Balance and Plenty | the chance of change rises with each evaluation the state holds |
| **Severity** | Famine I → II → III → Blight | the state itself | ordinary state transitions (unchanged graph) |

* **Tiers are the visible face of age, nothing more.** Balance and Plenty have exactly three:
  `tier_1`, `tier_2`, `tier_3` (fixed ids, fixed count, hard-coded). A tier advances on each
  evaluation that holds the state; `tier_3` is kept until the state ends. A tier has a display
  name, a colour and a message pool, and **no mechanics of its own**: no chances, timing or
  effects.
* **Famine I–III and Blight have no tiers.** Their age is still tracked (and still raises the
  chance of change), but it is not named. Their progression is severity.
* **Memory is one formula for every state:** `chance = min(max, start + rise × evaluations held)`.
  Three readable numbers per state replace 26 phase chance tables.
* **Where a change goes is a fixed split per state** (`to: { plenty: 40%, famine_1: 60% }`). Age
  makes change *likelier*, never *more likely to be bad*. That is what lets famine messages be
  honestly uncertain: an old famine is closer to turning, not closer to doom.

The player mental model becomes: *"The world is in Balance. It has been settled for a while; it
feels restless now. Something will change, I don't know when or which way."*

## 2. Architecture changes

```
 generator/  targets.yaml ─► Generate ─► writes balancing.yaml (whole file, generator-owned)
             Analyze ◄──── reads balancing.yaml + settings.yaml
                                        │
 config/FeastAndFamine/                 ▼
   settings.yaml   balancing.yaml   states/<state>.yaml ×6   webhooks.yaml
                                        │
 common ─ ConfigLoader → FafConfig { Settings, Balancing×6, StateDefinition×6 (incl. Tier×3 for
 │        Balance/Plenty), WebhookSettings }
 │        WorldEngine (server thread):
 │          tick → wait elapsed → evaluate: q = chance(held); fresh draw
 │             hold  → held++ → (Balance/Plenty) tier = min(held, 2): if it changed → onTierChanged
 │             change→ destination from `to` → save pending → onTransitionWarning → delay → enter
 │        StateStore (state.json format 3; reads format 2)
 │        DisplayText ({tier}…), FafCommandHandler, WebhookPayloads (schema 3)
 fabric ─ PlayerDisplay (arrival, tier, warning, join, boss bar), FabricCommandRegistrar
 bot    ─ faf_state_changed · faf_tier_changed · faf_transition_warning · faf_webhook_test
```

### Removed concepts

`Phase`, `PhaseChange`, `StateMessages` (merged into `StateDefinition`), phase ids/indexes,
per-phase timing, `silent`, `repeat`, per-state warning delay override, `{phase*}` and
`{phase_message}` placeholders, `faf_phase_changed`, the generator's line-surgery writer
(`configio.py`).

### Kept as is

Six states and the transition graph, gameplay effects and `FoodData` mixins, lifecycle mixins,
PERT timing, `MessagePicker` (random, no immediate repeat), atomic JSON persistence, per-player
settings (`players.json`), webhook transport and auth, all-or-nothing reload, build layout.

### Engine details

* `held` = evaluations the current state has held (persisted; reset to 0 on entering a state).
* `tier` (Balance/Plenty only) = `min(held, 2)` → `tier_1|tier_2|tier_3`. Derived, never stored
  separately, so it cannot disagree with memory.
* Evaluation: `q = min(max, start + rise·held)`; one uniform draw `u`; `u < q` → change, destination
  by walking `to` (canonical order) with `u / q`; otherwise hold.
* `/faf state set balance tier_3` sets `held = 2` (memory follows the tier, by definition).
* Nothing about the future is stored: only *when* the next evaluation happens (`wait`) and a
  change that is already decided and announced (`pending`).

## 3. Config changes

```
config/FeastAndFamine/                 (9 files, was 15)
  settings.yaml      how the mod runs: initial state, evaluations on/off, warnings, permissions,
                     display (now including the prefix), join, boss bar, player defaults
  balancing.yaml     how the world moves: per state evaluation timing, change {start, rise, max}
                     and destinations `to`. Written whole by the generator; hand-editable.
  states/<state>.yaml  what each state is: name, colour, effects, boss bar, arrival, join,
                     warning messages, and (Balance/Plenty) tiers {name, color, messages}
  webhooks.yaml      unchanged
```

Why this split:

* **The generator owns exactly one file and rewrites it whole.** No in-place surgery, no
  comment-preservation problem, idempotent output. Round-2 risk "regenerating overwrites hand
  edits" becomes explicit and documented in the file header instead of hidden.
* **Everything about one state is in one file** (prose, effects, tiers): a writer opens
  `states/famine_2.yaml` and sees the whole state. `messages/` disappears.
* `messages/general.yaml` (only `prefix`) folds into `settings.yaml display.prefix`.

`balancing.yaml` example:

```yaml
balance:
  evaluation: { min: 15m, typical: 20m, max: 25m }
  change: { start: 5%, rise: 1.5%, max: 18% }   # chance per evaluation; rises each time it holds
  to: { plenty: 40%, famine_1: 60% }             # where a change goes; adds up to 100%
plenty:
  evaluation: { min: 15m, typical: 20m, max: 25m }
  change: { start: 10%, rise: 4%, max: 35% }     # Plenty always returns to Balance: no `to`
```

`states/balance.yaml` tiers example:

```yaml
tiers:            # exactly tier_1, tier_2, tier_3; presentation only
  tier_1: { name: "Settled",    color: "&f", messages: [] }   # said as Balance begins (after arrival)
  tier_2: { name: "Restless",   color: "&7", messages: [ "..." ] }
  tier_3: { name: "Crossroads", color: "&e", messages: [ "..." ] }
```

Validation (all-or-nothing, file + key path as today): `tiers` on a famine/Blight file is an error
("its progression is famine severity"); unknown tier ids are errors; missing tiers fall back to
built-in names ("Young", "Aging", "Old"); `to` keys must be successors and add up to 100%;
`start ≤ max`; percentages 0–100%. A round-2 folder (`messages/`, or `phases:` in a state file) is
moved aside to `*.2.0-dev.1/` and fresh templates are seeded, with a log warning.

Placeholders: `{prefix} {state} {state_plain} {state_id} {stage} {tier} {tier_plain} {tier_id}
{age} {player} {previous_state}`. `{tier}` is empty for states without tiers.

Boss bar `progress: progression | full`: *progression* fills by tier (⅓, ⅔, full) in
Balance/Plenty and by severity in famines (Famine I ⅓, II ⅔, III full); Blight is full.

## 4. Generator changes

```
generator/  generate.py  analyze.py  targets.yaml  README.md
  fafgen/   bootstrap.py (ruamel, unchanged)  model.py  files.py (read targets/settings/balancing,
            write balancing.yaml)  markov.py  simulate.py  solve.py  report.py  run.py
  tests/test_generator.py
```

`targets.yaml`, per state:

| Key | Meaning |
|---|---|
| `average-duration` | mean visit length, including the warning |
| `evaluation` | `{ min, typical, max }`: how often the state reconsiders (copied to `balancing.yaml`) |
| `memory` | how much likelier change is for a state that has lasted its average length than for a fresh one (1 = no memory) |

World: `balance-to-plenty` (renamed from the misread `plenty-share`), `blights-per-day`,
`worsen-weight` per famine stage.

**Exact model.** `q_n = min(max, start + rise·n)`, `R_n = Π_{j<n}(1−q_j)`,
`E[evaluations] = Σ R_n` (closed geometric tail once `q` reaches `max`),
`E[visit] = E[evaluations]·mean(wait) + E[warning]`, and the jump chain is simply `to`. Tier reach
for Balance/Plenty is `R_1` (tier 2) and `R_2` (tier 3). Stationary shares, visits/day,
Blights/day, famine episodes, episode length and "a famine reaches Blight" are computed as before.
A seeded Monte Carlo of the mod's loop adds p10/median/p90 and checks the exact model in tests.

**Solve.** `E* = (average-duration − E[warning]) / mean(wait)`. Shape: `rise = (memory−1)·start/E*`,
`max = min(95%, memory·start)`; bisect `start` so `E[evaluations] = E*`. Round `rise` (0.1%) and
`max` (0.5%), re-solve `start` against the rounded shape, round it (0.1%). Then
`to` for Balance from `balance-to-plenty`, and a common famine worsen share (× weight) bisected to
hit `blights-per-day`. The written file is read back and analyzed. Infeasible targets are
reported as notes, never silently bent.

**Writing.** `balancing.yaml` is rendered from a template with an explanatory header; byte-stable
(no timestamps), so a second Generate is a no-op.

## 5. Command changes

| Command | Change |
|---|---|
| `/faf state [query]` | State, tier (Balance/Plenty), age; "a change is imminent" while pending. Admins (`state-next`) also see evaluations held, next evaluation window and the pending change |
| `/faf state set <state> [tier]` | `[phase]` → `[tier]` (Balance/Plenty only): `tier_2`, `2` or the display name. Same state + tier moves the tier and keeps the age |
| `/faf state next set <state>` | No `[phase]`: a new state always begins fresh |
| `/faf state next roll` | Destination weighted by the current state's `to` |
| `/faf state next query\|clear`, `/faf settings`, `/faf info`, `/faf reload`, `/faf debug [evaluate\|webhook]` | Kept; output simplified (`debug` shows held, chance now, `start/rise/max`, `to`) |

## 6. HungerNet Bot changes

* Webhook **schema 3**: `world { state, tier {id, name, number} | null, state_age_seconds, pending }`.
  Events: `faf_state_changed`, **`faf_tier_changed`** (replaces `faf_phase_changed`; at most two
  per Balance/Plenty visit), `faf_transition_warning`, `faf_webhook_test`.
* **Less Discord noise.** `notify` defaults: `state-changes: true`, `tier-changes: false`,
  `warnings: false` (a 1-minute warning is useless in Discord and is followed by the change
  anyway). `phase-changes`/`phase-repeats` are rejected with a hint.
* State embed: description is the mod's arrival line (no duplicated default description); fields
  State, Previous (held for X), Cause only for admin changes, optional Effects. Blight still
  mentions the alert owner.
* `faf_world` stores tier instead of phase; an old-shape table is dropped and recreated (it is a
  cache of the last report). `/<bot-id> faf status` shows state, tier, age, outlook, as-of.
* Tests, default config comments and README rewritten for schema 3.

HungerBridge and HungerCore: no changes (transport and auth unchanged).

## 7. Risks

| Risk | Mitigation |
|---|---|
| Removing phases loses narrative texture in long famines (no mid-famine lines) | Severity changes every ~1 h; arrival, join, boss bar and warnings carry tension. A per-evaluation "holds" message was rejected on purpose: it would expose evaluation timing. Recorded as a future option |
| Tier 3 is reached after two holds and lasts most of a long Balance | By spec. Messages for tier 3 are written to be sustainable ("restless"), not climactic. Reported in Analyze ("reaches tier 3: X% of visits") |
| Upgrading a 2.0-dev.1 server: `states/*.yaml` keep their old shape | Detected (`phases:` or `messages/`), moved aside to `*.2.0-dev.1/`, templates seeded, warning logged. `state.json` format 2 is read and converted |
| Python and Java parse `balancing.yaml` differently | One grammar (units, `%`), tests on both sides load the shipped file |
| Bot DB from round 2 has `phase_*` columns | Detected on connect; the cache table is recreated |
| Fixed `to` split means age never biases direction | Intentional (honest uncertainty). If designers want "old famines recover", a future `to` drift is the one knob to add |
| Builds on OneDrive / no network for Loom | Build from a copy in the scratchpad; report exactly what could and could not be run |
| Mod and bot schema 3 must ship together | Bot logs and tolerates other schemas; README and report say so |

## 8. Assumptions

| # | Assumption |
|---|---|
| C1 | "State memory" applies to all six states; for famines/Blight it is unnamed age, for Balance/Plenty it is shown as tiers. This is the only reading that keeps memory everywhere without a second progression system |
| C2 | A tier advances on **each** evaluation that holds (tier_1 → tier_2 → tier_3 over two holds), exactly as the brief's example |
| C3 | Tier colour is the `&` colour of the tier name in text (`{tier}`); the boss bar keeps the state's colour |
| C4 | tier_1's message pool is said when the state begins (chat, after the arrival). Shipped tier_1 pools are empty because the arrival already speaks |
| C5 | Generator targets keep round-2 durations (3h / 1h30 / 1h30 / 1h / 45m / 1h, 0.5 Blights/day) since no other numbers were given; evaluation windows follow the brief's examples (Blight 10–20 m) |
| C6 | Version becomes `2.0-dev.2` (new config schema within the unreleased 2.0 line); `run:` in `version.yaml` is left as the owner set it |
| C7 | The uncommitted bot changes are round-2 work and may be rewritten freely; nothing is committed in either repo |

## 9. Implementation plan

1. **common/config**: `Tier`, `Balancing`, `StateDefinition` (merged), `Settings` (prefix, progress),
   `FafConfig`, `ConfigLoader` (4 kinds of file, legacy move-aside), `WorldState.hasTiers()`.
   Delete `Phase`, `StateMessages`.
2. **autogen**: new `settings.yaml`, `balancing.yaml`, `states/*.yaml`; delete `messages/`.
3. **engine**: `WorldEngine` (held/tier), `Evaluator`, `TierChange`, `StateChange`,
   `EngineListener`; delete `PhaseChange`.
4. **persistence**: `state.json` format 3, format 2 read.
5. **display / commands / webhooks** in common.
6. **JUnit** tests rewritten; run `:common:test`.
7. **fabric**: `PlayerDisplay`, `FabricCommandRegistrar`, entry point; build at least one target.
8. **generator**: rewrite `model/files/markov/simulate/solve/report/run`, delete `configio`;
   tests; run Generate on the shipped folder (writes `autogen/.../balancing.yaml`), then Analyze.
9. **HungerNet Bot**: `feastandfamine.py`, `database.py`, `commands/server.py`, default configs,
   README, tests; run the full suite.
10. **ci**: `boot_test.py` / `bot_receiver.py` for tiers; run if a server can be booted.
11. **docs**: README, CHANGELOG, generator README, `version.yaml`; then `claude/REPORT_3.md`.
