# Summary

Feast and Famine 1.0-dev.4 replaces the round-1 roll scheduler with a living world. The world
**evaluates** at variable, state-aware intervals and decides only at that moment. Staying moves
the state to its next **phase**, and later phases carry higher chances, so a state wears on. A
decided change is announced **honestly**: evaluation, warning, delay, change. Players never see
chances, timers or counters.

The configuration is now a human-editable folder: `settings.yaml`, `webhooks.yaml`,
`states/<state>.yaml` and `messages/<state>.yaml`. A permanent Python **generator** writes the
balancing straight into it ("run generator, configuration updates, done"). It has a Generate
mode and an Analyze mode, and runs from VS Code's Run button without arguments.

The command set is rebuilt around `state query`, `state set <state> [phase]` and
`state next query|set|roll|clear`, plus per-player `settings`. `state advance` is removed.
HungerNet Bot moves to webhook schema 2 with phase and warning embeds, `notify:` switches, a
stored world per server and `/<bot-id> faf status`.

Validation:

* All five targets build.
* The common tests pass (75), as do the generator tests (18).
* The HungerNet Bot tests pass (82), except for one failure that predates this work and is
  unrelated.
* Real-server boot tests pass on all five targets. On 26.3 that includes the round trip through
  HungerNet Bot's real webhook app.

# Architecture Decisions

| # | Decision | Why |
|---|---|---|
| D1 | **Evaluate-then-decide.** `WorldEngine` schedules the next evaluation as a wait drawn from the state's (or phase's) `{ min, typical, max }`. A PERT-shaped draw (Beta via Marsaglia–Tsang gamma) is centred on `typical` and bounded by min/max. At the evaluation, `Evaluator` draws once against the current phase's chances. | "The next state is selected only at evaluation." There is no stored future and no seed-per-roll replay. `SplittableRandom` is seeded from `SecureRandom` at start, so there is nothing to read ahead. |
| D2 | **A phase advances only on a staying evaluation; the final phase is sticky.** A phase lasts exactly one evaluation (PLAN_2 B4). | State memory lives in the data: later phases have higher chances. No hidden counters drive the odds. |
| D3 | **Phases are data.** An ordered list per state with no maximum. Each phase has `id`, `name`, `chances`, optional `evaluation`, `silent` and `repeat`. Commands accept an id, a name (case-insensitive) or a 0-based index. | "Treat phases as a core gameplay concept." |
| D4 | **Pending change as a first-class persisted object.** `beginTransition` saves the pending target **before** the warning is broadcast, then applies it after the delay. It survives restarts. `next set` and `next roll` use the same path. | Warnings are honest: a warning always means a real change. A crash between warning and change cannot turn a warning into a lie. |
| D5 | **Two event streams.** Arrival (state) and phase messages are separate from transition warnings. Warnings have their own pool, sound, boss bar text and optional `toward:` destinations. | The brief separates the two systems. The default warnings never name the destination. |
| D6 | **Split config, two concerns per state.** `states/` holds behaviour; `messages/` holds what is said. The generator only touches `states/`, and only the `evaluation` and `chances` lines. | Writers and balancers edit different files, and regeneration cannot clobber prose. |
| D7 | **Generator writes by line surgery, not by YAML dump.** ruamel locates keys, then only those lines are replaced. Comments, key order, flow style, quoting and CRLF are preserved, and a second run is byte-identical. | A ruamel round-trip dump reformatted flow maps. The files must stay human-owned. |
| D8 | **The generator solves an exact model.** A semi-Markov chain gives stationary shares, visit lengths and Blights per day. A seeded Monte Carlo is reported alongside for spread (p10/median/p90). Chances follow `q_k = min(0.95, q0·memory^k)`, with `q0` found by bisection to hit "phases seen". | The targets are met by construction rather than by trial and error, and the model is checked against simulation in tests. |
| D9 | **All-or-nothing reload with file and key paths.** Problems are collected across every file before anything is applied. A shorter new timing clamps the current wait. | Human-edited files will contain mistakes. One bad file must never half-apply. |
| D10 | **Admin overrides are allowed off-graph and labelled.** Organic evaluations stay on the transition graph. | PLAN_2 B8. Admins need recovery tools, and logs and Discord say "admin override". |
| D11 | **Information hiding is enforced at the output layer.** Players' `/faf state query` shows state, phase and age only. Timing and pending details need the `state-next` permission. Webhooks never carry chances, timers or a pending destination, so Discord is as uncertain as the players. | "Do not expose raw probabilities / roll counters." The tests assert the absence of numbers and machine terms in shipped prose. |
| D12 | **Bot is read-only.** It stores the last world per server (`faf_world`) and offers `faf status`. Nothing in Discord changes the world. | PLAN_2 B13. World control from Discord is a recommendation, not built. |
| D13 | **Per-player settings are stored sparsely** (`players.json`, explicit choices only). | Changing `player-defaults` still affects everyone who never chose. |

# Files Modified

Feast-and-Famine (the repository has no commits yet; everything below is new or rewritten this round):

* **Common: config** (`common/src/main/java/com/feastandfamine/common/config/`): `ConfigLoader`, `FafConfig`, `StateDefinition`, `Phase`, `Timing`, `Units`, `Settings`, `WebhookSettings`, `StateMessages`, `MessageVariant`, `Sound`, `Effects`, `ConfigException`, `YamlNode`.
* **Common: engine** (`engine/`): `WorldEngine`, `Evaluator`, `Evaluation`, `StateChange`, `PhaseChange`, `TransitionWarning`, `Cause`, `EngineListener`.
* **Common: other packages**: `state/WorldState`, `persistence/{PersistedState, StateStore, AtomicJsonFile}`, `player/{PlayerSettings, PlayerSetting}`, `webhook/{WebhookPayloads, WebhookPublisher}`, `command/{FafCommandHandler, CommandSender}`, `display/{DisplayText, MessagePicker}`, `message/FafMessage`, `Logger`.
* **Common tests**: `TestWorld`, `UnitsAndTimingTest`, `ConfigLoaderTest`, `WorldEngineTest`, `WorldStateTest`, `StateStoreTest`, `PlayerSettingsTest`, `FafCommandHandlerTest`, `DisplayTextTest`, `WebhookPublisherTest`, `testing/SendTestWebhook`.
* **Fabric** (`fabric/src/main/java/com/feastandfamine/fabric/`): `PlayerDisplay`, `FabricCommandRegistrar`, `FeastAndFamineFabric`, `EffectApplier`, `GameplayModifiers`.
* **Shipped config** (`autogen/FeastAndFamine/`): `settings.yaml`, `webhooks.yaml`, `states/*.yaml` (6) and `messages/{general,*}.yaml` (7).
* **Generator** (`generator/`): `generate.py`, `analyze.py`, `targets.yaml`, `README.md`, `fafgen/{__init__, bootstrap, model, configio, markov, simulate, solve, report, run}.py` and `tests/test_generator.py`.
* **CI**: `ci/boot_test.py`, `ci/bot_receiver.py`.
* **Repo**: `README.md`, `BUILDING.md`, `CHANGELOG.md`, `version.yaml` (1.0-dev.4), `common/build.gradle` (the `sendTestWebhook` description), `.gitignore`, `.vscode/launch.json`, `claude/PLAN_2.md` and this report.
* **Removed**:
  * `common/.../scheduler/` (`RollScheduler`), `config/GeneratedConfig`, `engine/WorldStateEngine` and `WorldStateEngineTest`;
  * `autogen/FeastAndFamine/config.yaml`;
  * `docs/generated-config.md` and `docs/generated_config.example.json`.

HungerNet Bot (`HungerBot/Bot`):

* `src/hungernetbot/feastandfamine.py` (new or rewritten for schema 2), `database.py` (`faf_world` table), `commands/server.py` (`faf status`).
* `defaultconfigs/config.yaml` and `defaultconfigs/server.yaml` (comments), `README.md`, `tests/test_feastandfamine.py`.
* Other files in that working tree show as modified (`configclasses/*`, `configmanager.py`, `settings.py`, `webhooks.py`). Those come from the round-1 Feast and Famine integration, which is not committed yet.

HungerBridge and HungerCore: reviewed, with no changes needed. HungerBridge has no Feast and Famine code, and the HungerCore `WebhookServer` scheme (`x-webhook-token`, `{"event": ...}`) is unchanged.

# Config Changes

* **One folder replaces two files.** `config.yaml` and `generated_config.json` are gone. Their presence is detected and logged as a leftover of 1.0-dev.3 or older.
* `settings.yaml` holds:
  * `world.initial-state` and `world.evaluations` (on/off);
  * `transition-warnings.{enabled, delay}`;
  * `persistence.autosave-seconds`;
  * `permissions.{state-query, state-set, state-next, settings, info, reload, debug}`;
  * `display.{chat, titles, actionbar, sounds, title-*-ticks}`;
  * `join.{enabled, delay-ticks}`;
  * `bossbar.{enabled, progress: phase|full}`;
  * `effects.apply-interval-seconds`;
  * `player-defaults.{join-messages, actionbar, bossbar}`.
* `webhooks.yaml` holds `enabled`, `server-id`, `timeout-seconds`, `max-attempts`, `retry-delay-seconds`, and `endpoints[] { url, token, events[] }` (per-endpoint event filter).
* `states/<state>.yaml` holds:
  * `name`, `color`, `evaluation`, optional `transition-warning`, `effects` and `bossbar { color, overlay }`;
  * `phases[] { id, name, chances, evaluation?, silent?, repeat? }`.
* `messages/<state>.yaml` holds `arrival`, `join`, `bossbar { text, pending }`, `phases { <id>: [variants] }` and `warning { messages[], sound, toward { <state>: [...] } }`. `messages/general.yaml` holds `prefix`.
* **Grammar.** Durations need units (`90s`, `20m`, `1h 30m`, `1.5h`), and chances are percentages. A bare number gets an explicit error that says so.
* **New placeholders**: `{phase}`, `{phase_plain}`, `{phase_id}`, `{age}` and `{phase_message}` (join). `{next_roll}` is removed.

# Generator Changes

The generator did not exist before this round (PLAN_2 B2); it is new and permanent.

* **Generate** (`generator/generate.py`) reads `targets.yaml`. Per state: average duration, phases seen, memory and spread. World-wide: Plenty share and Blights per day, plus a worsen weight for each famine stage. It solves exactly, rounds to 0.1% and to whole seconds, and re-measures the rounded result. It writes only the `evaluation` and `chances` lines, then writes `generator/reports/generate.md`.
* **Analyze** (`generator/analyze.py`) loads any folder with the mod's validation rules and reports what it does. It writes nothing except `reports/analyze.md`. The reports cover:
  * time share, visits per day, visit-length spread and phase reach;
  * where each state goes;
  * famine episode length and how often a famine reaches Blight.
* **Running it.** Both modes run from the Run button with no arguments, and `.vscode/launch.json` has entries for Generate, Analyze and the tests. `ruamel.yaml` installs itself into `generator/.packages/` (git-ignored) on first run.
* **Shipped config result.** Every target was met:

  | | Achieved |
  |---|---|
  | Plenty | 1h 29m |
  | Balance | 3h |
  | Famine I | 1h 30m |
  | Famine II | 1h |
  | Famine III | 44m 59s |
  | Blight | 59m 58s |
  | Blights per day | 0.499 |
  | Plenty share | 40.1% |

  The solved famine worsen share is 56.1%.
* **Report paths.** Reports name the folder relative to the repository (`autogen/FeastAndFamine`), never an absolute local path.

# Command Changes

| Command | Change |
|---|---|
| `/faf state [query]` | New form. Shows state, phase and age; timing and pending details appear only with `state-next`. |
| `/faf state set <state> [phase]` | Takes a phase as id, name or 0-based index. With the current state it moves the phase and keeps the age. Off-graph targets are allowed and labelled an admin override. |
| `/faf state next [query]` | New. Shows the pending change, if any. It never creates or rolls one, and hints at the commands that do. |
| `/faf state next set <state> [phase]` | New. Decides the next state through the normal warning → delay → change. |
| `/faf state next roll` | New. Forces a change, with the destination weighted by the current phase's chances (B7). |
| `/faf state next clear` | New. Cancels the pending change. Players already saw the warning, so the log and the sender are told. |
| `/faf settings [join-messages\|actionbar\|bossbar [true\|false]]` | New. Per player, saved to `players.json`. `bossbar` was added alongside the two requested settings because the boss bar is the most persistent display. |
| `/faf debug [evaluate\|webhook]` | `debug roll` became `debug evaluate`, a real evaluation that may stay. |
| `/faf state advance` | Removed. |

Brigadier suggests state ids, plus the phase ids and indexes of the typed state.

# HungerNet Changes

* **Events.** The bot handles schema 2 events: `faf_state_changed`, `faf_phase_changed`, `faf_transition_warning` and `faf_webhook_test`. It reads the `world` block and ignores unknown fields.
* **Embeds.**
  * State embed: state, phase "(n of m)", previous state "held for X", cause, optional effects, and the in-game lines as quotes.
  * Compact phase embed in the state's colour.
  * Warning embed that names no destination.
  * Test embed.
* **`notify:`** has the keys `state-changes`, `phase-changes`, `phase-repeats` (default off) and `warnings`. Silent phases are never posted, and unknown keys are rejected.
* **`faf_world` table.** Every event, posted or not, updates the last world for its server. Each update uses the event's own timestamp, and a late retry of an older event cannot overwrite a newer world.
* **`/<bot-id> faf status`** shows that world, with "As of" as a Discord relative timestamp.
* **Escaping.** Game-supplied text (server, state, phase and actor names) is escaped before the bot's `:emoji:` resolver sees it. A name like `Dawn: Early` prints as written, where before it raised `MissingKeyError`. The undefined `:hourglass:` token became `:clock_blue:`.
* **Docs.** The README section is rewritten, and the config comments point at `webhooks.yaml`'s `server-id`.

# Breaking Changes

* No migration. A `config.yaml` or `generated_config.json` from 1.0-dev.3 or older is ignored with a warning. A `state.json` that old is set aside as `state.json.v1`, and the world starts fresh in `initial-state`.
* `/faf state advance` and `/faf debug roll` are removed, and `/faf state` output changed. Permission nodes were renamed: `state` became `state-query`, `state-advance` is gone, and `state-next` and `settings` are new.
* Webhook schema 1 → 2. `roll` and `generated_config` blocks are removed. A `world` block, two new events, and `cause` values `evaluation|admin-set|admin-next|admin-roll` are added; `roll` and `command` are gone. The old bot integration will not understand these events, so update the bot together with the mod.
* The `{next_roll}` placeholder is gone, and the boss bar no longer counts down.
* The jars are now `…-1.0-dev.4.jar`.

# Testing Performed

| Suite | Result |
|---|---|
| `:common:test` (JUnit, 75 tests in 9 classes) | All pass |
| Generator (`python -m unittest discover -s tests`, 18 tests) | All OK. Generate is idempotent on the shipped folder: the config hashes are unchanged after a re-run. |
| Builds `:fabric:versions:<t>-fabric:build` for 1.21.1, 1.21.11, 26.1.2, 26.2 and 26.3 | All succeed |
| HungerNet Bot `uv run --extra dev pytest -q` | 82 passed, 1 failed |
| `ci/boot_test.py` 26.3 `--functional` + `bot_receiver.py` (JDK 25) | **ALL PASSED** (41 checks) |
| `ci/boot_test.py` 1.21.1, `--fooddata net.minecraft.class_1702` (JDK 21) | **ALL PASSED** (33 checks) |
| `ci/boot_test.py` 1.21.11, `--fooddata net.minecraft.class_1702` (JDK 21) | **ALL PASSED** (33 checks) |
| `ci/boot_test.py` 26.1.2 `--functional` (JDK 25) | **ALL PASSED** (36 checks) |
| `ci/boot_test.py` 26.2 `--functional` (JDK 25) | **ALL PASSED** (36 checks) |

The one bot failure is `test_posts.py::testResolvesBotEmojisInMarkdownAndYaml` (`:gear:`). It predates this work: it fails the same way with my changes stashed, and it involves `posts.py`, which this round does not touch.

What the 26.3 boot run proved on a real server:

* A fresh start in Balance / Settled, with the mixins applied.
* FoodData nutrition and exhaustion match each state's multipliers.
* Phase by name and by index; an off-graph admin override.
* `next query` decides nothing. `next set` warns and then changes after 2.8 s (delay 3 s). `next roll` and `next clear` work, and a cleared change does not happen.
* `advance` is rejected.
* A bad reload is refused, and a good reload applies new timing.
* 14 evaluations happened on real ticks in about 15 s. `state.json` is format 2 with no future stored, and a restart resumes the exact state and phase.
* HungerNet Bot's real app built state, phase and warning embeds and stored the world. The warning embed contains no destination.

Not tested: a long soak (hours of organic evaluation on a live server), multi-player display on a real client, and Discord itself. The embeds were built and inspected, but not posted to a real guild.

# Remaining Risks

1. **The balance leans toward decline, and the numbers contradict the prose.** With the Blights-per-day target at 0.5, the solver needs a 56.1% worsen share. Every famine stage is more likely to deepen than to recover. The messages are carefully neutral, but experienced players will learn that "famine means worse" more often than not. This is the most important balancing issue left.
2. **Discord volume.** About 64 evaluations a day, of which about 51 stay. Every non-final staying evaluation produces a `faf_phase_changed` post. With the shipped defaults (`phase-changes: true`) that is several dozen phase posts a day per server, on top of about 12 state changes and their warnings. That will feel spammy in a shared channel.
3. **"Plenty share" is easy to misread.** The target is the share of Balance's exits that go to Plenty (40%), not the time spent in Plenty, which is 11.8%. A designer who raises it expecting "40% of the time in Plenty" will be surprised. The report shows both, but the target's name invites the mistake.
4. **Regenerating overwrites hand-tuned chances.** By design, Generate replaces every phase's `chances` and every state's `evaluation`. An owner who hand-tunes one phase and later runs Generate loses that change silently, apart from the report's list of changed files.
5. **Unfriendly rounding.** Waits like `{ min: 7m 41s, typical: 10m 59s, max: 14m 17s }` and chances like 7.6% are exact but read like machine output in a file meant for humans.
6. **1.21.x gameplay hooks are only checked at mixin level.** The game is obfuscated at runtime there, so FoodData multipliers are verified functionally only on 26.x.
7. **Webhook delivery is in memory.** Events queued at shutdown or during a long receiver outage are lost after `max-attempts`. The bot's status can lag until the next event.
8. **Boss bar refresh cost.** `PlayerDisplay` rebuilds the bar's text and progress from a world snapshot on each update. This is cheap at current player counts, but it was not profiled on a busy server.
9. **The bot's state embed repeats itself.** With the default per-state `description` plus the mod's arrival line, embeds read "The harvest is bountiful. Food restores more." followed by "The harvest is bountiful. The world enters Plenty." This was seen in the boot run.
10. **Uncommitted work across two repositories.** Nothing is committed: Feast-and-Famine has no commits yet, and HungerBot has round-1 and round-2 changes uncommitted. The mod and the bot must ship together because of schema 2.

# Future Recommendations

**Gameplay**
* **Per-phase effects.** Phases change the odds and the text today, but not the hunger. Letting a phase override or scale `effects` (e.g. Famine II "Gaunt" is harsher than "Scarce") would make phases felt, not only read. This is the most valuable next feature.
* **Custom states** (more than six, or a different graph). The engine and generator assume the fixed six (B3). Generalising `WorldState` to config-defined states is a large but natural step.
* **Scheduled pendings**, e.g. "Blight at the weekend event", decided by an admin with a date rather than a delay.
* **Player-facing narrative history**: e.g. `/faf history` as prose ("Two famines this week; the last one broke after a day"). It would give memory without numbers.

**Balancing**
* Lower `worsen-weight` for Famine I (e.g. 0.6), or lower Blights per day, so early famines more often recover. This makes the "could go either way" prose honest. The generator already supports per-stage weights; only the defaults need deciding, ideally after a play session.
* Rename the `plenty-share` target to `balance-to-plenty`, and add an optional "time in Plenty" target.
* Add a "hardship time share" target (Famine I–III plus Blight together). It is about 29% today, and it is probably the number designers actually care about.

**Messaging**
* More variants per phase. Two or three lines per phase will repeat within a day, so aim for 5–8 for long-lived phases like Balance.
* Optional "the world feels…" hints in the final phase of each state, so veteran players can sense ripeness without numbers.
* Localization: message files per language, picked by the client locale.

**Discord**
* Default `notify.phase-changes` to **false**, or post phases as a **digest** (one edited message per state visit that grows as phases pass). This fixes risk 2.
* Edit the warning message into the state-change embed when the change lands, instead of posting twice.
* Drop the default per-state `description` when the mod supplies an arrival line (risk 9).

**HungerNet**
* World control from Discord (`/<bot-id> faf set|next`) through HungerBridge's authenticated `admin run`, with Discord permission nodes. This is intentionally not built (B13).
* A persisted webhook queue in the mod (spool to disk, replay on start) with `event_id` de-duplication in the bot, to remove risk 7.

**Generator**
* Round waits to 10 s (or 30 s for waits over 10 minutes) and chances to 0.5%. Then show the resulting drift in the report; it should stay within a percent of each target.
* A `locked: true` flag per phase or state that Generate leaves alone, solving the rest around it (risk 4).
* Warn in the console, not only the report, when a run changes files that were hand-edited since the last run. Keeping a hash in the report would make this detectable.

**Configuration**
* Hex colours (`#C8A040`) alongside `&` codes on 1.21.11+ and 26.x.
* `/faf reload --check`: validate without applying, for editing a live server.
* A JSON Schema for the folder, for editor completion and validation in VS Code.

**Intentionally not implemented**
* Migration from 1.0-dev.3 and older (the brief allowed a new schema).
* Custom states, per-phase effects, scheduled pendings, Discord world control, a persisted webhook queue and localization (all above).
* Exposing any probability, timer or counter to players or Discord.
