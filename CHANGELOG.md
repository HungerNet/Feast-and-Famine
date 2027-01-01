# Changelog

## 1.0-dev.18: The hunt

### Added
* **Blighted Creatures draw out more Scourges.** When a Blight's first Scourge is defeated, or when none came by itself, a bar
  counts down the Blighted Creatures players defeat (12, and 6 more per further player). Then another Scourge comes. At most
  three in a Blight, never two at once. Later ones are stronger and leave more loot, but a weapon half as often. Set it under
  `hunt:` in `hardship.yaml`. With `chance: 0%` for the first one, the hunt is off unless you turn it on.
* **Defeating a Blighted Creature in a Blight feeds you**, and its hunger does not touch you for a minute, or up to 5 minutes
  with more of them. Farms are worth less and less, and mobs from spawners nothing.
* **Grave Bread**, a food that some Blighted Creatures carry. Eaten in a Blight, it gives 3 minutes without its hunger.
* **Six bounties, of which each Blight draws three**: The Long Hunt, Four Afflictions, Unbroken, The Last Crown, Storm Chaser
  and Until the Dawn. Any bounty can do that with `rotates: true`, and `deathless: true` loses its progress on death.
* **`/faf config reset <config>`** gives one file its default again, keeps yours in `storage/backups/reset/` and reloads.

### Changed
* **Scourges are much stronger**: 180 to 260 health instead of 60 to 100, and 400 instead of 250 for the Mirage, about a
  quarter more damage, and 70% more health per further player instead of 30% (`health-per-player`).
* **All of them fight harder as they weaken**, below 60% and 30% of their health.
* **Better loot**: rare drops and treasure come more often, treasure is worth more, and a Scourge leaves 6 items instead of 4,
  from a better list.

### Fixed
* The message of a Scourge's first phase is shown when that phase begins below full health.

### Upgrading
* **What is new is added to files you changed**, with its comments. A value you had left at the old default becomes the new
  one, such as a Scourge's damage if you only changed its health. What you changed, added or took out stays. If you changed a
  Scourge's abilities or phases, it keeps fighting your way. Copies are in `storage/backups/before-1.0-dev.18/`.

## 1.0-dev.17: Every option is written out

### Changed
* **The Scourge files have every option in them**, such as `totems`, `follow-range`, `scale` and `knockback-resistance`, and for
  weapons `weight`, `locked`, `merge` and `reach`. Before, some were left out and had to be looked up. Nothing in the game changes.
* Bounties have `enabled`, and every famine in `hardship.yaml` has `illusioners`.

### Upgrading
* **Missing options are added to your files too**, also to Scourges you made, with the values they had anyway. Your values,
  comments and order stay. The files as they were are in `storage/backups/before-1.0-dev.17/`. An option you take out again
  stays out.

## 1.0-dev.16: Every file is there

### Changed
* **Every configuration file is created by itself**, ready to edit. The four that most servers change are in the main folder,
  and states, Scourges, Blighted Creatures and bounties are in `advanced/`.
* **`/faf reload` writes a file you deleted again**, with its default.

### Removed
* `/faf config`. No command is needed to get a file.
* `storage/defaults/`, because the files themselves are there now.

### Upgrading
* **Your files are moved at the next start.** What was in `states/`, `scourges/`, `blighted.yaml` and `bounties.yaml` goes to
  `advanced/` as you left it. Your own Scourges go to `advanced/scourges/`.

## 1.0-dev.15: Four files

### Changed
* **The configuration folder has only the files most servers change**: `settings.yaml`, `balancing.yaml`, `hardship.yaml` and
  `loot.yaml`. States, Scourges, Blighted Creatures and bounties keep their defaults until you ask for a file:
  `/faf config` lists them, and `/faf config edit states/blight` puts one into the folder. All defaults can be read in
  `storage/defaults/`.
* **Files you never changed get the defaults of each new version**, and the console says which. Files you changed keep your
  values.
* **Webhooks are set in `settings.yaml`**, under `webhooks:`.

### Added
* **Other mods on the same server can read the world and hear its events**, without webhooks. See "For other mods" in the
  README.

### Removed
* `/faf link`, `link.yaml` and the token. The mod no longer sends anything to a website; another mod on the server can.

### Fixed
* `/faf` names the right permission for Scourges in the plugin's own list: `feastandfamine.scourge`.

### Upgrading
* **Your files are updated at the next start.** `webhooks.yaml` moves into `settings.yaml`. Files you never changed leave the
  folder or get the new defaults, and `link.yaml` and the token go. Everything that is replaced and had changes of yours is
  kept in `storage/backups/before-1.0-dev.15/`.

## 1.0-dev.14: The website says when the world is paused

### Added
* **A linked server tells the website when it is paused** because nobody is on it, and when it goes on. The world's time stands
  still then, so its age did not move without a reason. The website needs its update as well.

### Fixed
* What an admin changes from the console of a paused server is on the website at once, not when somebody joins.

## 1.0-dev.13: Scourges everywhere

### Changed
* **Champions are called Scourges everywhere**, no longer only in messages. The old names are gone:

  | Before | Now |
  |---|---|
  | `/faf champion` | `/faf scourge` |
  | permission `feastandfamine.champion` | `feastandfamine.scourge` |
  | `champions/` | `scourges/` |
  | `champion:` in `hardship.yaml`, `settings.yaml` and `bounties.yaml` | `scourge:` |
  | `champion-loot:` in `loot.yaml` | `scourge-loot:` |
  | `kill_champions`, `kill_different_champions` in `bounties.yaml` | `kill_scourges`, `kill_different_scourges` |
  | `{champion}` in messages | `{scourge}` |
  | webhooks `faf_champion_warning`, `_appeared`, `_defeated` with `champion` | `faf_scourge_warning`, `_appeared`, `_defeated` with `scourge` |

* **`/faf state` says when the server is paused** because nobody is on it. The world's time stands still then.

### Upgrading
* **Your files are updated at the next start**, from 1.0-dev.9 and later. Files you never changed become the current defaults,
  also with the weapons and The Mirage of 1.0-dev.11 and 1.0-dev.12. In files you changed, only the names above are replaced,
  a `weapon` becomes one of `weapons`, and an illusioner makes copies instead of turning invisible; your values and comments
  stay. The old files are kept in `before-1.0-dev.13/`.
* Give `feastandfamine.scourge` to whoever had `feastandfamine.champion` in a permissions plugin.
* HungerNet Bot has to know the new webhooks, or it posts nothing about Scourges. So does anything else that receives them.

## 1.0-dev.12: Illusioners stay out of walls

### Fixed
* **The Mirage and every other Illusioner no longer appear inside walls.** An invisible Illusioner is drawn by the game as four
  images around it, also inside blocks, and hitting them does nothing. Neither its own spell nor the Mirage's abilities make
  one invisible anymore. 1.0-dev.11 only fixed this for the Mirage's copies.
* **The Mirage glows during the whole fight.**

### Changed
* **The Mirage makes two copies of itself from the start**, instead of turning invisible. They are real and break when hit.

### Upgrading
* Delete `champions/mirage.yaml`, and the new one is written at the next start. With the old file it no longer turns
  invisible either, but it only makes copies below 66% health.

## 1.0-dev.11: Scourges and their weapons

### Changed
* **Champions are called Scourges** in every message. Commands, files, settings and webhooks still say `champion`.
* **Every weapon is new or rebalanced**:
  * Famine's Fang is an iron sword with Sharpness VI, Looting V and Unbreaking V.
  * Bow of Decay has Power V (was VII) and no Mending, like any bow with Infinity.
  * Voidrender has Sharpness VII and Sweeping Edge III. It lost its extra reach and takes no other enchantments.
  * Tidebreaker has no Impaling, and Windfall no Density: players choose what to add.
  * Shatterglass, a crossbow with Multishot III and Piercing IV, replaces the Mirage Bow. It takes no other enchantments, but
    two of them in an anvil make one with one more level of Multishot, up to X.
* **`weapons` and `weapon-chance` replace `weapon`** in `champions/`. A Scourge can have any number of weapons and leaves
  one of them. `starved.yaml` explains them, with the new `weight`, `locked`, `merge` and `lightning`.
* **`/faf champion weapon`** takes the weapon's id: `/faf champion weapon stormcaller`.
* The website link sends `weapons` instead of `weapon`. The website needs the matching version of HungerNet/Platform.

### Added
* **Stormcaller**, the Drowned King's second weapon: a trident that calls lightning wherever it lands in rain and
  thunderstorms. It starts no fires and spares whoever threw it. In a thunderstorm it goes on to others. Two of them in an
  anvil make one with Channeling III, whose bolts go on from target to target.

### Fixed
* **The Mirage could stand inside walls** where nobody could hit it. Its copies now only appear where it can see, and it only
  trades places with a copy that sees who it fights. It is invisible for 6 seconds at a time instead of 12, and sheds more
  ash meanwhile, so the real one can be found among its images.

### Upgrading
* Existing files in `champions/` are never overwritten. Delete them, and the new ones are written at the next start;
  otherwise the console says which settings it does not know. Weapons players already have stay as they are.

## 1.0-dev.10: timings and drops on the website

### Added
* **An optional link to the server's website.** It shows the timings, drops, Blighted Creatures and champions this server is
  configured with, and the state of the world right now, and follows every `/faf reload`. Nothing is sent until you run
  `faf link setup <token>` in the console. See Website link in the README.
* **`link.yaml`**, written at the next start, chooses what a linked server shares: `timings`, `drops`, `creatures` and `world`.
* **`faf link`** (console only): `status`, `setup <token>`, `send` and `remove`.

## 1.0-dev.9: greater danger, greater reward

### Changed
* **Balancing happens inside the mod.** `balancing.yaml` now says what the world should feel like (average
  durations, Blights a day) and the mod works out the chances at startup and `/faf reload`. The Python
  generator is gone. Existing files, with exact chances, keep working exactly as they are.
* **New servers have one Blight a day** (it was one in two days). Existing `balancing.yaml` files are not touched.

### Added
* **Hardship: greater danger, greater reward.** All of it is in new configuration files (`hardship.yaml`,
  `blighted.yaml`, `champions/`, `loot.yaml`, `bounties.yaml`), which are written at the next start.
  `enabled: false` in `hardship.yaml` turns it off. See Hardship in the README.
  * **Blighted Creatures**: natural monsters that are stronger and hunt players from 64 blocks away.
  * **A champion for a Blight**: at most one, with a 75% chance, at the world spawn, and everyone is told two minutes
    before. Six ship: The Starved, The Withered Archer, The Hollow, The Drowned King, The Barren Gale and The
    Mirage. Each has its own color, abilities and weapon, and a Totem of Undying. A new one is just a file.
  * **Endless night** during a Blight, easing to midnight and, once it is over, to morning.
  * **Blight Surges**, Illusioners, better rare drops and extra treasure, with protection against mob farms.
  * **Bounties** with rewards (`/faf bounties`).
  * **Golden apples** from leaves in Plenty.
* **`/faf champion`** (query, set, roll, spawn, weapon), **`/faf surge`** and `/faf debug hardship`.
* **Webhooks** for champions, surges and bounties. The schema is still 3.
* **`/faf balance`** shows what the balancing adds up to: time per state, tier ages and Blights a day.
  **`/faf balance check`** does the same for the files on disk without applying them. Both use the `debug` permission.

## 1.0-dev.8

### Fixed
* **Rich food gave too little saturation on Paper, Purpur and Folia** while a state scales it: a golden
  carrot in a famine with `saturation-multiplier: 0.5` gave about 4 instead of Fabric's 7.2. The
  multiplier was applied to what fit under the food level, not to the food's own value.
* **A webhook that is retried no longer arrives after newer events** for the same URL.

### Documentation
* Datapack functions can't use `/faf` on Paper, Purpur and Folia; see Commands in the README. The
  notes on functions below apply to Fabric.

## 1.0-dev.7: one jar for Fabric, Paper, Purpur and Folia

Configuration folders and saved worlds carry over unchanged.

### Added
* **Paper, Purpur and Folia.** The same features as on Fabric, configured in `plugins/FeastAndFamine/`.
  Commands use the permissions `feastandfamine.<name>`, which operators have by default.
* **Minecraft 26.4 and 26.4.1** (Fabric, Paper and Purpur; Folia has not released them yet).
* **One jar for every loader and version**, `FeastAndFamine-<version>.jar`, built the way HungerBridge
  is. It replaces the five `FeastAndFamine-fabric-<minecraft>-…` jars.
* Warnings for misspelled keys inside the sections of `settings.yaml` and `webhooks.yaml`, in potion
  effects, and for unknown webhook event names. They used to be ignored silently.
* The boot test covers every loader and joins with a real player.

### Changed
* **Webhooks: every URL has its own queue.** An endpoint that is down or hangs no longer delays
  deliveries to the others. Events for one URL are still sent one after another.
* **Version numbers.** The docs, log messages and this changelog called some releases `2.0-dev.1` to
  `2.0-dev.3`. They were released as 1.0-dev.4 to 1.0-dev.6 and are now called that everywhere. A
  folder that was already moved aside as `states.2.0-dev.1/` keeps its name.

### Fixed
* **Command blocks and functions counted as the server console** and could run every command, also
  `/faf reload` and `/faf debug`. They now have their own operator level (2 by default).
* **`regeneration-multiplier: 0` still used up hunger** for the healing it prevented, so a hurt player
  with a full food bar kept getting hungrier. Healing that is off now costs nothing.
* The Fabric 1.21.1 build also accepted 1.21.11, which has a build of its own.
* `/faf` answers are shown to players even when the game rule for command feedback is off.
* After `/faf reload` changes a permission level, players see the right commands without rejoining.
* `/faf info` showed small multipliers such as 1.001 as `1.`.
* An empty `to: {}` in `balancing.yaml` was accepted; it is now an error, as in the generator.
* A configuration file that is not saved as UTF-8 is reported by name.
* **`initial-state` was ignored if the configuration was broken at the very first start**: the world
  was saved in Balance and stayed there. It now begins in its `initial-state` once the files are
  fixed (`/faf reload` or a restart), unless an operator has already changed the world.

## 1.0-dev.6: tiers follow age

A targeted fix to how Balance and Plenty grow older. A 1.0-dev.5 config folder and
`state.json` carry over unchanged; nothing is moved aside.

### Changed
* **Tiers follow age.** In 1.0-dev.5, each evaluation that held made Balance or Plenty one tier
  older, so after two holds a visit was in `tier_3` for the rest of its life: `tier_3` took 78%
  of the time spent in Balance and 58% in Plenty. Now `tier_2` and `tier_3` begin at fixed ages,
  measured in active time in the state, which are set per state in `balancing.yaml`:

  ```yaml
  balance:
    ...
    tiers: { tier_2: 1h 4m, tier_3: 2h 33m }
  ```

  With the shipped balancing, each tier holds about a third of the time (33% / 33% / 33%).
  83% of Balance visits reach `tier_2` and 51% reach `tier_3`. For Plenty it is 89% and 58%.
* **Tier changes reveal nothing about the world's timing.** A tier change used to happen at the
  exact moment of an evaluation, which showed players when the world had reconsidered. A tier
  now changes on the tick its age is reached. Memory (`start + rise × evaluations held`) is
  unchanged.
* **Rules.**
  * No tier change is announced while a change is pending, as before.
  * A restart neither repeats nor skips a tier.
  * If a reload moves the ages, the tier moves silently.
  * With evaluations off, tiers still grow with age.
* **`/faf state set <state> <tier>`** makes the state as old as that tier's start. It also sets
  the evaluations held to what a typical visit of that age would have, so the chance matches
  the tier.
* **`/faf state query`** (admin) and **`/faf debug`** show the tier ages and when the next tier
  begins. Players still see only the state, its tier and its age.
* **Webhooks.** The schema stays at 3. `faf_tier_changed` has a new `cause` value, `age`, for
  the normal case. Admin causes are unchanged. HungerNet Bot needs no update: it shows a cause
  only for admin changes.
* **Generator.**
  * Generate writes `tiers` for Balance and Plenty. It builds the exact distribution of a
    visit's length and picks the ages that give each tier its share of the time.
  * The share is set by `tier-time` in `targets.yaml`. It defaults to even thirds.
  * The reports show, for each tier, when it begins, how many visits reach it, its share of the
    time (exact and simulated), and how many tier changes are announced per day.

### Compatibility
* A `balancing.yaml` without `tiers` still loads, with a warning. Its tiers then begin at one
  and two mean waits. Run the generator to write balanced ages.
* `tiers` on a famine or Blight is an error, because they have no tiers.

## 1.0-dev.5: one rule, three tiers

A simplification pass. A 1.0-dev.4 config folder is not deleted: its `states/` and `messages/`
folders are moved aside as `states.1.0-dev.4` and `messages.1.0-dev.4`, and fresh files are
written. A 1.0-dev.4 `state.json` (format 2) carries over: the state, its age, its memory, the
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

## 1.0-dev.4: a living world

A new design. The configuration of 1.0-dev.3 and older (`config.yaml`, `generated_config.json`) is
no longer read, and a `state.json` that old is set aside as `state.json.v1`. There is no migration.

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
