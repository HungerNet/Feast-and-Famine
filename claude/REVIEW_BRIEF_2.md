# Feast and Famine 1.0-dev.4: review brief

A summary of the round-2 work for review. The full write-up is
[REPORT_2.md](REPORT_2.md), and the plan it followed is [PLAN_2.md](PLAN_2.md).

## 1. What was asked

The round-2 prompt asked for a redesign of the Feast and Famine mod and its HungerNet Bot
integration:

* **A living world.** The next state is chosen only when the world evaluates. Evaluation intervals
  are variable and state-aware. Change gets likelier the longer a state lasts (state memory).
  Players never see probabilities, roll counters or calculations.
* **Phases as a core concept.** Each state has named phases with their own messages and behaviour,
  with no maximum. A phase advances on each evaluation that stays, and the final phase is sticky.
  Commands can address phases by name or index.
* **Messages and warnings.** Phases get multiple random, coloured messages and can be silent. A
  separate transition warning system works as evaluation → warning → delay → change, and fires
  only for real changes. Famine messages must not imply decline.
* **Configuration.** Human-editable config split into files. A **permanent generator** writes the
  runtime config directly ("run generator, configuration updates, done"). It runs from the VS
  Code Run button with no arguments, in a Generate mode and an Analyze mode. A new schema with no
  migration was acceptable.
* **Commands.**
  * `/faf state advance` is removed.
  * `/faf state set <state> [phase]` is updated.
  * New: `state query`, `state next set|roll|query`, and per-player
    `/faf settings join-messages|actionbar`.
* **HungerNet.** Review and update all HungerNet integrations.

## 2. Important: how this round relates to your commits

This round started from a local copy that **did not have your commits** from 07:51 to 19:08 on
the 11th: the workflow fixes, the settings/states/webhooks split, the famine-stage removal and
the docs move. The 22:21 "Full update" was copied from that folder, so it accidentally deleted
`LICENSE`, `.github/workflows/build-and-test.yml` and `config_generator.py` with its tests.

Since then:

* **Superseded on purpose by the 1.0-dev.4 design.** These went in the same direction as your changes:
  * the single `states.yaml` (now `states/` and `messages/`);
  * famine-stage configurability (still fixed at three stages);
  * `GeneratedConfig`, `RollScheduler`, `WorldStateEngine` and their tests;
  * `docs/`.
* **Restored, but not pushed yet:**
  * `LICENSE`, unchanged from `c6a3ec0`.
  * The workflow, updated for 1.0-dev.4:
    * the generator tests job now runs `generator/tests`;
    * `:common:test` no longer takes `-Pfaf.generatedConfig`;
    * the boot test now takes `--config autogen/FeastAndFamine`;
    * publish now strips a BOM from `version.yaml`. Your `version.yaml` began with a BOM, so
      `grep '^run:'` would never match.
* **Still retired: `config_generator.py`.** The prompt said "keep the generator". Round 2 could not
  see the file and built a new one in `generator/` that meets the brief (it writes the YAML
  directly and has both modes). **The targets differ, and the new ones were chosen without your
  input. Please review them:**

  | | Old generator (v4.0.0) | New `generator/targets.yaml` |
  |---|---|---|
  | Balance | 45 min | 3 h |
  | Plenty | 30 min | 1 h 30 m |
  | Famine stages | 30 min | 1 h 30 m / 1 h / 45 m |
  | Blight | 45 min | 1 h |
  | Blights per day | 1 | 0.5 |

  The old generator is still in git history at `c6a3ec0` if you want to bring it back or reuse
  its targets.
* **Version.** `version.yaml` is now `1.0-dev.4`, matching the CHANGELOG and docs. Your
  `run: true` is kept, so **the next push publishes release v1.0-dev.4** once CI passes. Set
  `run: false` if that's not wanted yet.

## 3. To push (from your own clone, as before)

1. `git pull` in both clones first.
2. Make sure OneDrive has finished syncing, then copy the folders over your clones as before.
3. `git status` should show **only** these changes. Stop and check if it shows anything else,
   especially deletions.

   **Feast-and-Famine:**
   * `LICENSE` (new: restored)
   * `.github/workflows/build-and-test.yml` (new: restored and updated)
   * `version.yaml`
   * `BUILDING.md`
   * `claude/REVIEW_BRIEF_2.md` (this file)

   **HungerBot/Bot** (round 2 was never pushed there; GitHub still has the round-1 integration):
   * `README.md`
   * `src/hungernetbot/feastandfamine.py`
   * `src/hungernetbot/database.py`
   * `src/hungernetbot/commands/server.py`
   * `src/hungernetbot/defaultconfigs/config.yaml`
   * `src/hungernetbot/defaultconfigs/server.yaml`
   * `tests/test_feastandfamine.py`
4. **Push the mod and the bot together.** The mod now sends webhook schema 2, and the bot on
   GitHub only understands schema 1.

## 4. What was built

**World engine** (`common/.../engine/WorldEngine.java`, `Evaluator.java`)

* **Evaluations.** Each state, or phase, has a wait range such as
  `evaluation: { min: 12m, typical: 18m, max: 24m }`. Each wait is drawn PERT-style, centred on
  `typical` and never outside the range.
* **Deciding.** At an evaluation, one draw against the current phase's `chances` decides: stay
  (move to the next phase) or change. Nothing about the future is stored. The random source is
  seeded from `SecureRandom`, so there is no seed-and-roll-number replay.
* **State memory** is in the data: later phases carry higher chances. The final phase repeats
  until the state ends.
* **Warnings.** A decided change is saved as *pending* before players are warned. It applies after
  the warning delay and survives restarts. Warnings never name the destination unless a
  `toward:` warning is configured.
* **Timing.** All time is active server time.

**Config folder** (`autogen/FeastAndFamine/`, loaded by `common/.../config/ConfigLoader.java`)

| File | Contents |
|---|---|
| `settings.yaml` | initial state, evaluations on/off, warning delay, autosave, permissions, display channels, join, boss bar, player defaults |
| `webhooks.yaml` | server-id, retries, endpoints with a per-endpoint event filter |
| `states/<state>.yaml` | behaviour: name, colour, `evaluation`, `phases[] {id, name, chances, evaluation?, silent?, repeat?}`, effects, boss bar |
| `messages/<state>.yaml` | text: arrival, join, boss bar text and pending text, per-phase message lists, warnings |
| `messages/general.yaml` | prefix and placeholder docs |

* **Grammar.** Durations need units (`90s`, `1h 30m`) and chances are percentages (`6%`).
* **Reload** is all-or-nothing, with file and key paths in the errors. Missing files are created
  from the bundled templates.
* **Leftovers of 1.0-dev.3 and older.** Those files are detected and warned about. A `state.json` that old is set aside as
  `state.json.v1`.

**Generator** (`generator/`, Python, from VS Code's Run button)

* `generate.py` solves `targets.yaml` with an exact semi-Markov model, cross-checked by a seeded
  simulation. It rewrites **only** the `evaluation` and `chances` lines in `states/*.yaml` by
  line-level edits, so comments, layout and CRLF survive and a second run changes nothing.
* `analyze.py` reports on any config folder without changing it.
* Reports go to `generator/reports/`. `ruamel.yaml` installs itself into `generator/.packages/`,
  which is git-ignored.

**Commands**

| Command | Default level | Notes |
|---|---|---|
| `/faf state [query]` | 0 | state, phase, age; timing only for `state-next` holders |
| `/faf state set <state> [phase]` | 2 | phase by id, name or 0-based index; off-graph = "admin override" |
| `/faf state next [query]` | 2 | shows the pending change; never creates one |
| `/faf state next set <state> [phase]` | 2 | goes through warning → delay → change |
| `/faf state next roll` | 2 | forces a change, destination weighted by the phase's chances |
| `/faf state next clear` | 2 | cancels a pending change |
| `/faf settings [join-messages\|actionbar\|bossbar [bool]]` | 0 | per player, `players.json` |
| `/faf info`, `/faf reload`, `/faf debug [evaluate\|webhook]` | 0 / 3 / 3 | `debug roll` became `debug evaluate` |

**Webhooks, schema 2** (`common/.../webhook/WebhookPayloads.java`)

* **Events:** `faf_state_changed`, `faf_phase_changed`, `faf_transition_warning` and
  `faf_webhook_test`.
* **World block.** Every event carries
  `world { state, phase {id, name, index, count, is_final}, state_age_seconds, pending }`.
* **Hidden from receivers:** chances, timers and the pending destination.
* **`cause`** is one of `evaluation`, `admin-set`, `admin-next` or `admin-roll`.

**HungerNet Bot** (`src/hungernetbot/feastandfamine.py`, `database.py`, `commands/server.py`)

* **Embeds:** state, compact phase (in the state's colour), warning (no destination), and test.
* **`notify:`** switches: `state-changes`, `phase-changes`, `phase-repeats` (default off) and
  `warnings`. Silent phases are never posted.
* **`faf_world` table and `/<bot-id> faf status`.** The table stores the last reported world per
  server, and the command shows it. Older events arriving late (retries) can't overwrite newer
  ones.
* **Escaping.** Game text is escaped before the bot's `:emoji:` resolver. A state named
  `Dawn: Early` used to crash embed building.
* **HungerBridge and HungerCore:** reviewed, no changes needed.

## 5. Judgment calls to review

These were my decisions where the prompt left room. Each is easy to change.

1. **The new generator and its targets** replace `config_generator.py` (section 2).
2. **A phase lasts exactly one evaluation.** It advances on each evaluation that stays.
3. **Phase indexes are 0-based** in commands. Names match id or display name, ignoring case.
4. **`next roll` always produces a change**, choosing where by the phase's chances. A real
   evaluation that may stay is `/faf debug evaluate`.
5. **Admins can set any state**, including off the transition graph. Organic changes stay on it.
6. **A `bossbar` setting was added** to `/faf settings`. The prompt asked for join-messages and
   actionbar only.
7. **Admins see timing.** `state query` shows timing and pending details to holders of the
   `state-next` permission (op 2 and the console). Players never see them.
8. **The bot can't change the world.** It is read-only. Control from Discord is left as a
   recommendation.
9. **The release flag.** `version.yaml` is `1.0-dev.4` with your `run: true`.

## 6. Known issues and risks

* **The balance leans toward decline.** Hitting 0.5 Blights a day needs a 56% "worsen" share, so
  each famine stage deepens more often than it recovers. That contradicts the neutral famine
  messages. This is the main balancing question; `worsen-weight` per stage in `targets.yaml` is
  the knob.
* **Discord volume.** There are about 64 evaluations a day. With `phase-changes: true` that means
  several dozen phase posts per server per day. Consider defaulting it off, or a digest.
* **Plenty share is easy to misread.** The "Plenty share" target (40%) means the share of
  Balance's exits that go to Plenty, not time in Plenty (about 12%).
* **Regenerating overwrites hand edits.** Running Generate replaces any hand-edited
  `chances`/`evaluation` lines.
* **Generated values read like machine output** (e.g. `7m 41s`, `7.6%`). Rounding to 10 s or 0.5%
  is recommended.
* **1.21.x hooks are checked less deeply.** FoodData hooks there are verified at mixin level only
  (obfuscated runtime). They are tested functionally on 26.x.
* **Webhook retries are in memory.** Events are lost if the server stops during an outage.
* **The bot's state embed repeats itself.** It shows the default description and then the mod's
  arrival line, which say nearly the same thing.
* **One unrelated bot test fails.** `tests/test_posts.py` (`:gear:`) fails the same way without
  these changes.

## 7. Test evidence (on the final code)

| Check | Result |
|---|---|
| `:common:test` | 75 / 75 pass |
| Generator `python -m unittest discover -s tests` (in `generator/`) | 18 / 18 pass; Generate is a no-op on the shipped folder |
| Gradle builds, all five targets | all succeed (`…-1.0-dev.4.jar`) |
| `ci/boot_test.py` on real servers | **all passed** on 1.21.1 (33 checks), 1.21.11 (33), 26.1.2 (36), 26.2 (36), and 26.3 (41, including the HungerNet Bot receiver) |
| HungerNet Bot `pytest` | 82 pass, 1 fails (`test_posts`, which predates this work) |

* **What the 26.3 run covered:**
  * fresh start, mixins and FoodData multipliers;
  * phase by name and index;
  * warning before change (2.8 s against a 3 s delay), roll, clear, and `advance` rejected;
  * bad and good reloads;
  * 14 real evaluations in about 15 s;
  * restart resumes the exact state and phase;
  * HungerNet Bot built state, phase and warning embeds and stored the world, and the warning
    named no destination.
* **Not tested:** a long soak on a live server, real clients with several players, and posting
  to a real Discord guild.

## 8. Suggested review order

1. Section 2: the generator targets, and whether to keep `config_generator.py` retired.
2. `autogen/FeastAndFamine/` (the player-facing design: phases and messages) and
   `generator/targets.yaml`.
3. `common/.../engine/WorldEngine.java` and `Evaluator.java`.
4. `common/.../command/FafCommandHandler.java` (what players can and can't see).
5. The bot's `feastandfamine.py`.
6. `.github/workflows/build-and-test.yml` and `version.yaml` (`run: true` publishes).
