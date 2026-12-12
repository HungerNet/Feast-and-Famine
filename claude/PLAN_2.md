# PLAN 2: Living-world redesign of Feast & Famine

Written after reading `claude/PLAN_1.md`, `claude/REPORT_1.md` (moved here from the repo root, where
they were `PLAN.md` and `IMPLEMENTATION_REPORT.md`), all of the mod's sources, tests, CI script and
docs, and the HungerNet Bot integration (`feastandfamine.py`, its tests, and the uncommitted
first-round changes). **No code was changed before this file was written.**

---

## 1. Understanding of the requested redesign

Round 1 built a *hidden probability machine*: one global state, a fixed 30-minute metronome, a
`from_roll` table, and a boss bar that counted down to the next roll. The redesign turns it into a
*living world* that players read as narrative:

| Round 1 | Round 2 |
|---|---|
| Fixed global roll interval | **Per-state (and optionally per-phase) evaluation timing**, drawn from a bounded distribution centred on a typical value |
| `rolls_in_state` counter, `from_roll` steps | **Phases**: named, ordered, per state, unlimited count, each with its own chances and messages |
| Outcome fixed by world seed + roll index | **Nothing about the future is stored**. Each evaluation draws fresh randomness at the moment it happens |
| A roll changes the state at once | **Evaluation → transition chosen → warning → short delay → state changes**. A warning is only sent for a real, already-decided change |
| `/faf state advance` | Removed. `state set <state> [phase]`, `state query`, `state next set/roll/query` added |
| One `config.yaml` + an external `generated_config.json` | A **config folder**: settings, one behaviour file per state, one message file per state, webhooks |
| Generator assumed to exist elsewhere | **Generator lives in this repo**, writes the runtime files directly, and has Generate and Analyze modes runnable with VS Code's Run button |
| Boss bar fills toward the next roll, `{next_roll}` placeholder | No timing is shown to players. The boss bar shows **state · phase**, and can fill as phases advance |
| Per-server text only | **Per-player settings** (join messages, actionbar, boss bar), persisted with the world |

Non-negotiables from the brief, restated as design constraints:

1. **World uncertainty**: entering a state must not select the next state. Selection happens only
   inside an evaluation, at evaluation time.
2. **State memory**: the longer a state survives, the more likely change becomes. This is carried
   by phases: later phases have higher chances (and may evaluate sooner).
3. **Phase advancement**: a phase advances only when an evaluation **keeps** the state. Time alone
   never advances a phase. A transition does not advance the phase. The final phase is sticky.
4. **No exposed internals**: players never see chances, counters or timers. They see state, phase,
   age, and narrative text.
5. **Honest warnings**: a warning is emitted only after a transition has been selected and
   persisted. It never names the destination unless the server owner chooses to.
6. **Human-editable runtime config**; the generator writes that same format in place.

## 2. Affected systems

| System | Change |
|---|---|
| `common/config` | Replaced. New folder loader, state definitions, phases, timing, chances, messages, settings, webhooks |
| `common/scheduler` (`RollScheduler`) | Replaced by `engine/Evaluator` (choose outcome) and `engine/Timing` (draw waits) |
| `common/engine` | Rewritten: evaluations, phases, pending transitions, warnings, new listener events |
| `common/persistence` | `state.json` format 2 (no seed, phase, pending, waits); new `players.json` store |
| `common/command` | New command tree; audience-aware output (players vs admins) |
| `common/display` | New placeholders (`{phase}`, `{age}`, …), random message selection without immediate repeats |
| `common/webhook` | Payload schema 2; new `faf_phase_changed` and `faf_transition_warning` events |
| `fabric` | `PlayerDisplay` (arrival, phase, warning, join, per-player boss bar), command registrar (`[phase]`, bool args, dynamic suggestions), player-settings wiring |
| `autogen/FeastAndFamine` | Replaced by the folder layout (§5) |
| `generator/` | **New**. Python, stdlib plus `ruamel.yaml` |
| `ci/boot_test.py` | Updated to the new commands and folder layout |
| Docs | README, BUILDING, CHANGELOG, `docs/` rewritten; `docs/generated-config.md` removed |
| HungerNet Bot | `feastandfamine.py` (three events, schema 2, phase/warning embeds, status cache), DB table, `/<bot-id> faf status`, config keys, tests, README |

Unchanged: the six states and the transition graph (a game rule), gameplay effects and the
`FoodData` mixins, the lifecycle mixins, the build layout (`FAF_TARGET`), atomic file writes, the
HungerCore `x-webhook-token` scheme, bot routing by `faf-id`.

## 3. Risks

| Risk | Impact | Mitigation |
|---|---|---|
| The generator's YAML round-trip reformats human files | Server owners lose formatting or comments | The generator only rewrites `states/*.yaml`, which hold behaviour and short comments. All prose lives in `messages/`, which the generator never opens for writing. `ruamel.yaml` round-trip keeps comments and flow style. Tested by round-tripping the shipped files |
| Python and Java parse the same files differently | Analyze reports numbers the server does not use | One documented grammar (durations, percentages). Both sides have tests against the shipped files, and the Java suite loads the generator's output |
| `ruamel.yaml` missing when the user presses Run | Generator fails on first run | On first run, the generator installs it into `generator/.packages/` (git-ignored) with the running interpreter's `pip`, and prints what it did. It does not touch the global site-packages |
| Unquoted YAML text (`{prefix}…`, `&7…`) | A cryptic SnakeYAML error | Templates quote everything. Load errors add a hint about quoting text that starts with `{` or `&` |
| Pending transition across a crash | The warning would lie | The pending transition is persisted *before* the warning is broadcast, then applied after restart |
| Reload changes phases under a live state | Phase index out of range | Phase is stored by id **and** index; resolved by id, else clamped to the last phase |
| Reload shortens timing | Burst of evaluations | The scheduled wait is clamped into the new `[min, max]` window, measured from when it started. At most one evaluation per tick |
| Message volume (chat spam) | Players mute the mod | Phase messages fire only on phase change (final phase optional `repeat`). Phases can be `silent`. Per-player toggles. Boss bar/actionbar are off-switchable per player |
| Breaking change for round-1 installs | Old `config.yaml` silently ignored | Startup detects `config.yaml`/`generated_config.json` and logs a clear warning. No migration (brief says none needed) |
| Building and booting five targets on OneDrive | File locks | As round 1: build from a copy outside OneDrive |

## 4. Proposed architecture

```
 generator/ (Python, designer tool)                    config/FeastAndFamine/ (human-editable)
   generate.py ▶  targets.yaml ─► solve ─► writes ──►    settings.yaml
   analyze.py  ▶  reads ◄──────────────────────────────  states/<state>.yaml   (behaviour: phases, chances, timing, effects)
                                                         messages/<state>.yaml (text: arrival, join, phases, warnings)
                                                         messages/general.yaml, webhooks.yaml
                                                                 │
 ┌──────────────────── common (pure Java 21) ────────────────────▼──────────────────────────────┐
 │ ConfigLoader → FafConfig { Settings, StateDefinition×6 { Phase…, Timing }, Messages, Webhooks }│
 │ WorldEngine (server thread):                                                                   │
 │   tick → wait elapsed? → Evaluator.evaluate(phase.chances, fresh random)                       │
 │        → stay:  phase = min(phase+1, last); draw next wait               → onPhaseEntered       │
 │        → leave: persist Pending{target, delay}; broadcast warning         → onTransitionWarning │
 │   tick → pending delay elapsed → enter target at phase 0; draw wait       → onStateEntered      │
 │ StateStore (state.json v2)   PlayerSettingsStore (players.json)                                │
 │ FafCommandHandler   DisplayText/MessagePicker   WebhookPayloads v2 / WebhookPublisher           │
 └────────────────────────────────────────────────────────────────────────────────────────────────┘
                 │ listeners                                         │ POST /webhook (x-webhook-token)
 fabric: PlayerDisplay (arrival · phase · warning · join · boss bar, per-player prefs)
         EffectApplier, FoodDataMixin (unchanged), FabricCommandRegistrar
                                                                     ▼
 HungerNet Bot: faf_state_changed · faf_phase_changed · faf_transition_warning · faf_webhook_test
                → embeds per guild channel, last-known world cached for /<bot-id> faf status
```

### 4.1 Evaluation timing

Each wait is drawn from a **PERT distribution** given by `min`, `typical`, `max`: a Beta
distribution scaled to `[min, max]` with its mode at `typical`. It is bounded, so admins get hard
guarantees ("never sooner than 15 minutes"). It is weighted toward `typical`, and its mean is
`(min + 4·typical + max) / 6`. It is smoother than triangular and far from uniform. Timing is set
per state, with an optional per-phase override. That lets a famine's late phases tighten.

The wait is drawn **when an interval starts**: on entering a state, on a phase advance, and after
a final-phase stay. Only `wait_elapsed` and `wait_total` (active ticks) are stored. *When* the world
will next reconsider is stored; *what* it will decide is never stored. While evaluations are
disabled, `wait_elapsed` pauses.

### 4.2 Evaluation

`Evaluator.evaluate(phase, random)` draws one uniform number and walks the phase's chances in
canonical state order. Whatever probability is left over means stay. Randomness comes from a
`SplittableRandom` seeded from `SecureRandom` at startup. The seed is **not** persisted. This drops
round 1's replay-by-seed: nothing visible happens before the result is saved, so a crash in that
window is unobservable. The only visible commitment, a warning, is persisted first.

### 4.3 Phases

`phase_index ∈ [0, last]`. On an evaluation that **stays**: `phase_index = min(phase_index + 1, last)`,
and the new phase's message is broadcast. On the sticky final phase, it is broadcast only if the
phase has `repeat: true`. On a transition, the phase does not advance. On entering a state, the
phase is 0, or the phase an admin chose. `evaluations_in_state` is kept for analytics only.

### 4.4 Pending transitions and warnings

```
evaluation selects target ─► save Pending{target, phase 0, delay drawn from warning timing, cause}
                          ─► broadcast warning (current state's warning messages; never names the target
                             unless the owner configured destination-specific "toward" messages)
           delay elapses   ─► enter target, phase 0 ─► arrival announcement + phase-0 message
```

While a transition is pending, no evaluation runs and the phase does not advance. A pending
transition survives restarts and reloads. `state set` cancels it (an explicit admin override).
`state next clear` cancels it. When `transition-warnings.enabled: false`, the change applies at
the evaluation itself.

### 4.5 What players see

* **Arrival** (state entered): chat, title, subtitle, actionbar, sound, per state.
* **Phase message** (phase entered): one variant picked at random per broadcast (the whole server
  sees the same line), never the same variant twice in a row. Silent phases send nothing.
* **Transition warning**: as above.
* **Join**: state, phase and age, plus an optional random line from the current phase.
* **Boss bar**: `state · phase`. Progress is `phase` (fills as the state ages) or `full`. While a
  transition is pending it can switch to separate pending text.
* **`/faf state query`**: state, phase, age, and "change is imminent" while pending. Admins also
  see the pending destination and the evaluation window.

No chances, counters or countdowns appear in any player-facing text. `{next_roll}` and the
roll-timer boss bar are removed.

## 5. Config restructure proposal

```
config/FeastAndFamine/
  settings.yaml          # global: debug, evaluations on/off, initial state, persistence, permissions,
                         #   display channels, title timings, join, boss bar, warnings, player defaults
  webhooks.yaml          # endpoints and delivery (moved out of the main config)
  states/                # how the world BEHAVES; the generator updates numbers here
    plenty.yaml  balance.yaml  famine_1.yaml  famine_2.yaml  famine_3.yaml  blight.yaml
  messages/              # what the world SAYS; never written by the generator
    general.yaml         # prefix
    plenty.yaml  balance.yaml  famine_1.yaml  famine_2.yaml  famine_3.yaml  blight.yaml
<world>/feastandfamine/
  state.json             # world state (format 2), atomic + .bak
  players.json           # per-player settings (only values players chose), atomic + .bak
```

Reasons: behaviour and prose change for different reasons and at different rates, often by
different people. Keeping prose out of the generator's files removes the main risk of in-place
generation. One file per state keeps each file short as phases and messages grow. Player data
belongs with the world, like vanilla `playerdata`.

**`states/balance.yaml`** (behaviour):

```yaml
name: "Balance"
color: "&f"
evaluation: { min: 15m, typical: 20m, max: 25m }      # time between evaluations
transition-warning: { min: 45s, typical: 60s, max: 90s }   # optional; default in settings.yaml
phases:                                                # in order; add as many as you like
  - id: settled
    name: "Settled"
    chances: { plenty: 2%, famine_1: 3% }              # left over = stays (and moves to the next phase)
  - id: crossroads
    name: "Crossroads"
    chances: { plenty: 9%, famine_1: 21% }
    evaluation: { min: 8m, typical: 12m, max: 16m }    # optional per-phase override
    repeat: true                                       # re-announce while the world stays here
    silent: false
effects: { exhaustion-multiplier: 1.0, ... , potion-effects: [] }
bossbar: { color: white, overlay: progress }
```

**`messages/balance.yaml`** (prose):

```yaml
arrival:  { chat: "...", title: "{state}", subtitle: "...", sound: { id: ..., volume: 1.0, pitch: 1.0 } }
join:     { chat: "{prefix}&7The world is in {state}&7 · {phase}&7 ({age}).", actionbar: "{state} &8· {phase}" }
bossbar:  { text: "{state} &8· &7{phase}", pending: "{state} &8· &eChange is coming" }
phases:
  settled:    [ "{prefix}&7The realm is settled.", "{prefix}&7Life proceeds without disruption." ]
  crossroads: [ "{prefix}&7The realm stands at a crossroads.", { chat: "...", actionbar: "..." } ]
warning:
  messages: [ "{prefix}&eThe air turns strange. Something is about to change." ]
  sound: { id: minecraft:block.bell.resonate, volume: 0.8, pitch: 0.9 }
  toward: {}            # optional destination-specific warnings, e.g. famine_1: [ ... ]
```

A message variant is a string (chat) or a mapping with any of `chat`, `actionbar`, `title`,
`subtitle`, `sound`. Placeholders: `{prefix} {state} {state_plain} {state_id} {phase} {phase_plain}
{phase_id} {age} {player} {previous_state} {phase_message}` (`{phase_message}` in join only).
`&` colour codes as before.

**Grammar** (shared by Java and the generator): durations are `90s`, `20m`, `1h 30m`, `1.5h`;
units are required. Chances are percentages with `%`: `6%`, `12.5%`. A bare number is rejected
with a hint. Phase ids are `[a-z0-9_-]{1,32}`, unique per state. Message phase keys must match a
phase id; an unknown key is an error, because it is likely a typo.

**Validation** stays all-or-nothing across every file. Errors carry file and path:
`states/balance.yaml: phases[2].chances.blight: Balance cannot change to Blight`. Warnings (load
continues): a final phase with no chance to leave ("Balance never changes on its own"), a phase
with no messages (it is silent), and leftover round-1 files.

## 6. Generator redesign proposal

`generator/` in the mod repository. Python 3.10+, stdlib plus `ruamel.yaml` (comment-preserving
round-trip).

```
generator/
  generate.py      ▶ Run: read targets.yaml + the config's phase lists → solve → update states/*.yaml → report
  analyze.py       ▶ Run: read the config as it is → report
  targets.yaml     designer targets; `config:` points at ../autogen/FeastAndFamine by default
  fafgen/          model.py (grammar + validation, mirrors Java), configio.py (ruamel round-trip),
                   math.py (exact semi-Markov metrics), simulate.py (Monte Carlo percentiles),
                   solve.py, report.py, bootstrap.py
  tests/           unittest: grammar, exact vs simulated metrics, solver hits targets, round-trip keeps text
  README.md
```

Both entry files run with **no arguments**: open the file and press Run. Each prints a summary and
writes `generator/reports/<mode>.md`. VS Code launch configurations ("Generate", "Analyze") are added
as a convenience, not a requirement.

**Exact model.** A visit to state *s* with phases 0…P−1, leave chance *q_k* and mean wait *w_k*:
*R_k = Π_{j<k}(1 − q_j)*. Then *E[T_s] = Σ_{k<P−1} R_k·w_k + R_{P−1}·w_{P−1}/q_{P−1} + E[warning]*,
and *P(s→t) = Σ_{k<P−1} R_k·c_{k,t} + R_{P−1}·c_{P−1,t}/q_{P−1}*. The embedded chain's stationary
distribution, combined with *E[T]*, gives the time share per state, visits/day, blights/day, famine
episodes/day, mean famine-episode length (Famine I until Balance, including Blight), and the chance
that a famine reaches Blight. Monte Carlo adds p10/median/p90 visit lengths and phase-reached
distributions.

**Designer inputs** (`targets.yaml`), all readable:

```yaml
config: ../autogen/FeastAndFamine
states:
  balance:  { average-duration: 4h,  phases-seen: 4.0, memory: 1.5, spread: 25% }
  ...
plenty-share: 35%        # of Balance's changes, how many go to Plenty (the rest: Famine I)
blights-per-day: 0.5     # per 24 h of active server time
```

* `average-duration`: mean visit length, including the warning.
* `phases-seen`: the mean number of evaluations per visit. This sets narrative pacing: how far
  through its phases a typical visit gets.
* `memory`: each later phase's leave chance is ×`memory` of the one before (1 = no memory), capped
  at 95%.
* `spread`: timing variability; min/max = typical ∓ spread.

**Solve.** For each state, a bisection on *q₀* hits `phases-seen` (monotone). The typical wait
follows as *(average-duration − E[warning]) / phases-seen*. **Timing is an output of the balancing,
not an input.** Then a bisection on the common famine-worsen share hits `blights-per-day`. Chances
are rounded to 0.1% and waits to whole seconds. The **rounded** config is re-analyzed and the
achieved metrics are reported next to the targets. Infeasible targets are reported, not hidden.

**Writing.** Only `evaluation` (state level) and each phase's `chances` are replaced. Phase lists,
names, ids, flags, overrides, effects and comments stay as written. A phase-level `evaluation`
override the designer added is respected by the solver and kept.

## 7. Command changes

| Command | Node (default op) | Behaviour |
|---|---|---|
| `/faf` · `/faf help` | (none) | Grouped, described command list; shows only what the sender may run |
| `/faf state` · `/faf state query` | `state-query` (0) | State, phase (name and index of count), age; "a change is imminent" if pending. Admins (`state-next`) also see the destination, the evaluation window and the phase's chances |
| `/faf state set <state> [phase]` | `state-set` (2) | Immediate. Any state (an admin override; a note if it is not a natural transition). Phase by id/name or 0-based index. Same state with a phase = change phase, keep age. Cancels a pending transition |
| `/faf state next query` | `state-next` (2) | Pending details, or "no pending state" plus hints. Never creates or rolls |
| `/faf state next set <state> [phase]` | `state-next` (2) | Creates/replaces a pending transition: warning now, change after the warning delay |
| `/faf state next roll` | `state-next` (2) | Picks the destination organically from the current phase's chances, given that a change happens; starts at phase 0; warning and delay as usual. If the phase has no chances, falls back to the transition graph's successors equally |
| `/faf state next clear` | `state-next` (2) | **Added**: cancels a pending transition |
| `/faf settings join-messages [bool]` | `settings` (0) | Query or set; per player, persisted |
| `/faf settings actionbar [bool]` | `settings` (0) | Query or set; suppresses all Feast & Famine actionbar text for that player |
| `/faf settings bossbar [bool]` | `settings` (0) | **Added**: hide/show the boss bar for that player |
| `/faf info` | `info` (0) | Current state's gameplay effects and the mod version |
| `/faf reload` | `reload` (3) | All-or-nothing reload of the config folder |
| `/faf debug` | `debug` (3) | Internals: phase, chances, wait elapsed/total, pending, files, webhooks |
| `/faf debug evaluate` | `debug` (3) | Runs a real evaluation now (may stay; replaces `debug roll`) |
| `/faf debug webhook` | `debug` (3) | Test webhook |

Removed: `/faf state advance`, `/faf debug roll`.

## 8. HungerNet Bot changes

* Payload **schema 2** with a shared `world` block (`state`, `phase`, `state_age_seconds`,
  `pending`). No roll index, no next-roll time, no chances, and no pending destination: Discord is
  as uncertain as the game.
* Events:
  * `faf_state_changed`: new and previous state, phase, how long the previous state lasted, cause,
    actor, effects.
  * `faf_phase_changed`: new and previous phase, the in-game line (plain text), and `silent`.
  * `faf_transition_warning`: the warning line.
  * `faf_webhook_test`.
* Bot config: `notify: { state-changes, phase-changes, warnings }` (defaults true, true, true;
  silent phases are never posted), and per-state embed overrides as before. Phase and warning
  embeds are compact and use the state's colour. The previous state's duration is shown ("Balance
  held for 3h 12m").
* New `faf_world` table: the last known state/phase per server, updated from every event.
  `/<bot-id> faf status` shows it with a relative "as of" timestamp.
* Tests for the parsers, every event and the status command.

## 9. Assumptions

| # | Assumption |
|---|---|
| B1 | PLAN_1/REPORT_1 are the round-1 `PLAN.md`/`IMPLEMENTATION_REPORT.md`, now moved into `claude/`. |
| B2 | No `config_generator.py` exists anywhere (searched again). "Keep the generator" means **build it here**, as the permanent generator. It is Python, as round 1's name implied, so it fits VS Code's Python Run button. |
| B3 | States and the transition graph stay fixed (six states). Phases are fully data-driven. Custom states are a future recommendation. |
| B4 | A phase lasts exactly one evaluation, except the sticky final phase. This is what "advance after each staying evaluation" means. |
| B5 | Phase indexes in commands are **0-based**, as in the brief's "Phase 0, Phase 1…". Phase names are matched case-insensitively against the id or the display name. |
| B6 | "Pending state" means a transition already decided and announced by a warning, waiting for its delay. `next set` and `next roll` create one; it goes through the normal warning flow. |
| B7 | `next roll` is "organic given a change": the destination is weighted by the current phase's chances. A real evaluation that may stay is `/faf debug evaluate`. |
| B8 | Admin `state set`/`next set` may target any state (an override). Organic evaluations stay on the graph. |
| B9 | State age is active server time, like all timing (round-1 A5). A paused or stopped server does not age the world. |
| B10 | Player settings live in `<world>/feastandfamine/players.json`; only explicit choices are stored, so changing server defaults affects players who never chose. |
| B11 | No migration from round-1 files; their presence is detected and warned about. |
| B12 | The generator's default target is the repo's `autogen/FeastAndFamine/` (the shipped defaults). `targets.yaml` `config:` can point at a live server's folder. |
| B13 | Bot: no Discord command changes the world (read-only status). Changing the world from Discord is a future recommendation (via HungerBridge `admin run`). |

## 10. Implementation plan

1. **Config model** (`common/config`): grammar (`Durations`, `Chances`), `Timing`, `Phase`,
   `StateDefinition`, `MessageVariant`/`StateMessages`, `Settings`, `Webhooks`, `ConfigLoader`
   (seed per file, all-or-nothing, legacy-file warning). New `autogen/FeastAndFamine/**` templates.
2. **Engine**: `Pert`, `Evaluator`, `PendingTransition`, `WorldEngine` (tick, evaluate,
   phase advance, pending apply, set/next set/roll/clear, reload clamping), events.
3. **Persistence**: `state.json` v2, generic atomic `JsonStore`, `PlayerSettingsStore`.
4. **Commands, display text, webhooks** in `common`.
5. **Tests** (JUnit): grammar, loader (shipped templates valid), PERT bounds and centre,
   phase advance and sticky final, no phase advance on transition, honest warnings (pending
   persisted before broadcast, applied after restart), no future stored, reload clamp, commands,
   player settings, payloads.
6. **Fabric**: display, registrar, settings, join; build all five targets.
7. **Generator** + tests; run Generate on the shipped config, then Analyze.
8. **HungerNet Bot** changes + tests (full suite).
9. **Boot test** update; run on all five targets if time allows (at minimum 26.3 and 1.21.1).
10. **Docs**, CHANGELOG, `version.yaml` (2.0-dev.1), then `claude/REPORT_2.md`.
