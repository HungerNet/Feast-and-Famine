# Changelog

## 2.0-dev.2: one rule, three tiers

A simplification pass. A 2.0-dev.1 config folder is not deleted: its `states/` and `messages/`
folders are moved aside as `states.2.0-dev.1` and `messages.2.0-dev.1`, and fresh files are
written. A 2.0-dev.1 `state.json` (format 2) carries over: the state, its age, its memory, the
scheduled wait and any pending change are kept. Only the phase is dropped.

### Changed
* **Phases are gone.** Every state follows one rule. At each evaluation, the chance of change
  is `start + rise × evaluations held`, capped at `max`. A change goes by a fixed split (`to`).
  The next state is still decided only when an evaluation happens, and nothing about the
  future is stored.
* **Tiers.** Balance and Plenty have exactly three tiers, `tier_1`, `tier_2` and `tier_3`.
  Each evaluation that holds moves them one tier older, and `tier_3` is kept until the state
  ends. Tiers express age and mood only and change no numbers. The defaults are:
  * Balance: Settled, Restless and Crossroads.
  * Plenty: Bountiful, Waning and Fragile.

  Each tier has a configurable name, colour and messages. Famine I–III is its own
  progression, and Blight has no tiers.
* **Configuration.** All the numbers are in one `balancing.yaml`, which the generator writes
  whole: `evaluation`, `change { start, rise, max }` and `to`. `states/<state>.yaml` holds
  everything else: name, colour, tiers, arrival, join, warning, boss bar text and effects. The
  `messages/` folder is gone.
* **Messages.** Famine and Blight text is neutral; it describes the mood and never predicts
  decline. The `{phase}` placeholders are now `{tier}`, `{tier_plain}` and `{tier_id}`.
* **Commands.**
  * `/faf state set <state> [tier]` takes a tier by id (`tier_2`), number (`2`) or name.
  * `/faf state query` shows players the state, its tier and how long it has lasted (`Lasted`).
  * `/faf debug` shows `Chance now` and `Leads to`.
* **Webhooks, schema 3.** `faf_tier_changed` replaces `faf_phase_changed`. `world.tier` is
  `{ id, name, number }`, or `null` for states without tiers.
* **Boss bar.** `progress: progression` fills one third per tier, and one third per famine
  level. The old `progress: phase` still loads, with a warning.
* **Generator.** It was rebuilt around the new rule, and is solved exactly with a semi-Markov
  model.
  * Targets: per-state average length, evaluation window and memory, plus how often Balance
    goes to Plenty and Blights per day.
  * The old `phases-seen`, `spread` and `plenty-share` targets are refused with a hint.
  * Generate and Analyze still run from VS Code's Run button.
* **HungerNet Bot.**
  * Tier embeds replace phase embeds.
  * Only state changes are posted by default. `notify.tier-changes` and `notify.warnings` are
    off.
  * The old `phase-changes` and `phase-repeats` switches are refused with an explanation.

### Removed
* Phases, `messages/`, `Phase`, `PhaseChange` and per-phase chances, timing, `silent` and
  `repeat`.

## 2.0-dev.1: a living world

A new design. 1.x configuration (`config.yaml`, `generated_config.json`) is no longer read, and
a 1.x `state.json` is set aside as `state.json.v1`. There is no migration.

### Changed
* **Evaluations replace rolls.** At variable, state-aware intervals (`{ min, typical, max }`,
  usually close to `typical`), the world looks at its current phase's chances and decides
  there and then. Nothing about the future is stored, and the random source is no longer seeded
  per world.
* **Phases.** Each state has an ordered list of phases, with no maximum. Each phase has its own
  name, chances, optional timing, messages, `silent` and `repeat`. Staying moves the state to
  its next phase, and later phases carry higher chances (state memory). The final phase is
  kept until the state ends.
* **Transition warnings.** A decided change is announced first: evaluation, then warning, then
  delay, then change. Warnings only follow real decisions and do not name the destination,
  unless a `toward:` warning is configured. The pending change is saved, so it survives a
  restart.
* **Configuration is a folder:** `settings.yaml`, `webhooks.yaml`, `states/<state>.yaml`
  (behaviour) and `messages/<state>.yaml` (text). Durations have units and chances are
  percentages. Missing files are created from the bundled templates.
* **Messages:** lists pick at random without immediate repeats. There are per-phase messages,
  join messages with `{phase}`, `{age}` and `{phase_message}`, and boss bar text for a pending
  change. Famine messages no longer imply decline.
* **Commands:** `/faf state [query]`, `/faf state set <state> [phase]` (phase by id, name or
  index), `/faf state next [query|set <state> [phase]|roll|clear]`,
  `/faf settings [join-messages|actionbar|bossbar [true|false]]` (per player, saved in
  `players.json`), and `/faf debug [evaluate|webhook]`. Players never see chances, timers or
  counters.
* **Webhooks, schema 2:** `faf_state_changed`, `faf_phase_changed`, `faf_transition_warning`
  and `faf_webhook_test`. Each carries a `world` block (state, phase, age, pending). Webhooks
  never carry chances, timers or a pending destination. Endpoints can filter events.
* The boss bar can fill with the state's phases (`progress: phase`).

### Added
* `generator/`: the permanent balancing generator. **Generate** solves `targets.yaml`
  (average state length, phases seen, memory, spread, Plenty share, Blights per day) and
  rewrites only the `evaluation` and `chances` lines of `states/*.yaml`, keeping comments and
  layout. **Analyze** reports what any config folder does. Both run without arguments, from
  VS Code's Run button.
* HungerNet Bot: phase and warning embeds, `notify:` switches, a stored world per server and
  `/<bot-id> faf status`.

### Removed
* `/faf state advance`, `generated_config.json`, `config.yaml` and the roll scheduler.
## 1.0-dev.1: first development build

### Added
* One global world state (Plenty, Balance, Famine I–III, Blight) with a fixed transition graph.
  Rolls and commands both follow the graph.
* Scheduled rolls driven by `generated_config.json` (schema 1; see `docs/generated-config.md`).
  Escalation is set per state by `from_roll` steps. Rolls are deterministic per world and roll
  number, so a crash replays the same roll instead of re-rolling it.
* Atomic persistence in `<world>/feastandfamine/state.json`, with a `.bak` fallback. Saves
  happen on every roll and transition, on autosave and on stop.
* `config.yaml` with per-state settings, all reloadable:
  * gameplay effects: exhaustion, passive hunger drain, nutrition, saturation, regeneration and
    potion effects;
  * announcements and join messages: chat, title, subtitle, actionbar and sound;
  * the boss bar;
  * permissions and webhooks.
* `/faf` (alias of `/feastandfamine`): `state`, `state set <state>`, `state advance`, `info`,
  `reload` and `debug [roll|webhook]`, each with a configurable op level.
* `faf_state_changed` and `faf_webhook_test` webhooks with HungerCore's `x-webhook-token` header,
  delivered asynchronously with retries. Each carries an `event_id` so receivers can drop
  duplicates.
* Fabric builds for 1.21.1, 1.21.11, 26.1.2, 26.2 and 26.3. Fabric Loader only; no Fabric API needed.
* `ci/boot_test.py`: a real-server acceptance test, including delivery to HungerNet Bot.
