# REPORT 3: Simplification pass (one rule, three tiers)

Plan: `claude/PLAN_3.md`. Round-2 context: `claude/PLAN_2.md`, `claude/REPORT_2.md`.
Version: `1.0-dev.5`. **Nothing has been committed or pushed** in either repository.

---

# Summary

Round 2 made the world feel alive, but it was too complex. There were unlimited named phases
per state, each with its own chances, timing, `silent`, `repeat` and message pool, and
famines had both sub-phases and stages. That came to 26 phases to name, write and balance,
spread across 15 config files. The generator edited YAML line by line, and Discord got dozens
of phase posts a day.

This round replaces all of that with **one rule for every state** and **one visible sign of
age**:

* **Chance of change** = `min(max, start + rise × held)`. Here `held` is the number of
  evaluations the current visit has already held. That is the state's memory.
* **Where a change goes** is a fixed split per state (`to`), independent of age. Age makes a
  change *likelier*, never *more likely to be bad*.
* **Tiers.** Balance and Plenty have exactly three, `tier_1`, `tier_2` and `tier_3`, and
  `tier = min(held, 2) + 1`. A tier is derived, never stored, and has no mechanics of its own:
  only a name, a colour and messages. `tier_3` lasts until the state ends.
* **Famine I → II → III → Blight** is a progression of its own, made of ordinary state changes.
  Famines and Blight have no tiers. Their age still raises the chance of change, but it is not
  named.

The other round-2 guarantees still hold:

* **Uncertainty.** The next state is drawn only at an evaluation, and nothing about the
  future is stored.
* **Timing.** Waits are variable, state-aware and PERT-weighted, and count active ticks only.
* **Warnings.** They stay honest: the decided change is saved, then the warning goes out,
  then the delay passes, then the change happens.
* **Generator.** Generate and Analyze both run from VS Code's Run button.

Configuration went from 15 files to 9. The generator owns exactly one file, `balancing.yaml`,
and writes it whole.

HungerNet Bot moved to webhook schema 3:

* tier embeds replace phase embeds;
* only state changes are posted by default;
* the stored world holds the tier.

Status, verified locally:

| Check | Result |
|---|---|
| Java `:common:test` | 79/79 |
| Fabric builds (1.21.11, 26.3) | both green |
| Generator tests | 22/22; Generate hits every target and is idempotent |
| Bot `pytest` | 87 passed. The 1 failure is pre-existing and unrelated (see Testing Performed) |
| Real-server boot tests | 26.3 (functional, with the real bot app receiving the webhooks): all 46 checks passed. 1.21.11: all 38 checks passed. |

# Architecture Decisions

| # | Decision | Why |
|---|---|---|
| A1 | **One progression concept per axis.** Age applies to every state; severity applies to famines only. | Round 2 had age (phases), severity (stages) and famine sub-phases all at once. Each extra axis multiplied the content and balancing work, and it confused players. |
| A2 | **Tiers are presentation only**, derived from `held`, never persisted. | A stored tier could disagree with memory. A derived one cannot. `/faf state set balance tier_3` simply sets `held = 2`. |
| A3 | **Exactly three fixed tier ids**, hard-coded (`Tier.COUNT = 3`). Display names are configurable, with built-in defaults Young, Aging and Old. | The brief requires exactly three. Fixed ids keep commands, webhooks and the bot stable whatever names a server chooses. |
| A4 | **Memory is linear, with a cap:** `start + rise·held ≤ max`. | Three readable numbers per state replace 26 chance tables, and the generator can solve them exactly. |
| A5 | **Fixed destination split (`to`)**, not age-dependent. | Famine messages can then honestly say "could go either way" at any age. An old famine is closer to turning, not closer to doom. |
| A6 | **The generator owns `balancing.yaml` and writes it whole**, byte-stable. | This removes the round-2 line-surgery writer (`configio.py`) and its comment-preservation problems. The file header says plainly that Generate replaces it, and a second run is a no-op. |
| A7 | **Everything about one state is in one file** (`states/<state>.yaml`): name, colour, tiers, messages, boss bar and effects. `messages/` is gone, and the prefix moved to `settings.yaml display.prefix`. | A writer opens one file and sees the whole state. |
| A8 | **1.0-dev.4 data is moved aside, never deleted.** Folders become `*.1.0-dev.4/`. A `state.json` in format 2 is read and converted to format 3; the state, age, held count, wait and pending change survive. | This is a dev line, but owners may have written text. Losing a saved world would be worse than a one-time warning. |
| A9 | **Discord posts only state changes by default.** `tier-changes` and `warnings` are opt-in. | A tier is mood, not news. A warning is followed by the actual change within a minute or two. |
| A10 | **The bot's `faf_world` table is a cache.** A table with the round-2 shape (`phase_id`) is dropped and recreated on connect. | It only ever holds the last report, so rebuilding it loses nothing that the next event will not restore. |
| A11 | **No per-evaluation "the world holds" messages.** | They would reveal when evaluations happen. Tier messages appear at most twice per visit, and only Balance and Plenty have them. |

Deviations from PLAN_3:

* `max` is rounded to 0.1%, not 0.5%. That keeps the rounding error in visit length well
  under a minute; every target is achieved within 2 s.
* The bot's state embed shows **After** ("Balance, for 3h 12m") instead of the planned
  **Previous**.
* `/faf debug` shows **Chance now** and **Leads to**.

# Files Modified

### Feast-and-Famine (`git status` against HEAD, which is the committed round 2)

**New**
* `autogen/FeastAndFamine/balancing.yaml`
* `common/.../config/Balancing.java`
* `common/.../config/Tier.java`
* `common/.../engine/TierChange.java`
* `generator/fafgen/files.py`
* `claude/PLAN_3.md`
* `claude/REPORT_3.md`

**Deleted**
* `autogen/FeastAndFamine/messages/` (7 files)
* `common/.../config/Phase.java`
* `common/.../config/StateMessages.java`
* `common/.../engine/PhaseChange.java`
* `generator/fafgen/configio.py`

**Rewritten or modified**
* Engine and persistence: `WorldEngine`, `Evaluator`, `Evaluation`, `StateChange`,
  `TransitionWarning`, `EngineListener`, `PersistedState`, `StateStore`.
* Config: `ConfigLoader`, `FafConfig`, `StateDefinition` (absorbs `StateMessages`), `Settings`,
  `WorldState`.
* Commands, display and webhooks: `FafCommandHandler`, `FafMessage`, `DisplayText`,
  `WebhookPayloads`, `WebhookPublisher`.
* Fabric: `PlayerDisplay`, `FeastAndFamineFabric`, `FabricCommandRegistrar`.
* Every JUnit test class (`ConfigLoaderTest`, `WorldEngineTest`, `FafCommandHandlerTest`,
  `StateStoreTest`, `DisplayTextTest`, `WebhookPublisherTest`, `TestWorld`), plus
  `testing/SendTestWebhook`.
* `common/build.gradle`: only the task description changed.
* `autogen/FeastAndFamine/settings.yaml`, `webhooks.yaml` and all six `states/*.yaml`.
* Generator: `fafgen/model.py`, `markov.py`, `simulate.py`, `solve.py`, `report.py`, `run.py`,
  `generate.py`, `analyze.py`, `targets.yaml`, `README.md`, `tests/test_generator.py`,
  `reports/generate.md`, `reports/analyze.md`.
* CI: `ci/boot_test.py`, `ci/bot_receiver.py`.
* Docs: `.vscode/launch.json` (one label), `README.md`, `BUILDING.md`, `CHANGELOG.md`,
  `version.yaml`.

**Left alone** (round-2 restorations already present, uncommitted):
* `.github/workflows/build-and-test.yml`: checked, and no change is needed.
* `LICENSE`
* `claude/REVIEW_BRIEF_2.md`

### HungerNet Bot (round-2 and round-3 work, both uncommitted)

* `src/hungernetbot/feastandfamine.py`
* `src/hungernetbot/database.py`
* `src/hungernetbot/commands/server.py`
* `src/hungernetbot/defaultconfigs/config.yaml`
* `src/hungernetbot/defaultconfigs/server.yaml`
* `README.md`
* `tests/test_feastandfamine.py`

HungerCore and HungerBridge: no changes. The transport and the `x-webhook-token` auth are
unchanged.

# Config Changes

```
config/FeastAndFamine/                 9 files (was 15)
  settings.yaml        how the mod runs; display.prefix moved here from messages/general.yaml
  balancing.yaml       NEW: per state evaluation {min,typical,max}, change {start,rise,max}, to {...}
  states/<state>.yaml  ×6: name, color, tiers (Balance/Plenty), arrival, join, warning, bossbar, effects
  webhooks.yaml        unchanged apart from the event list in its comments
```

**Shipped balancing**, from the generator:

| State | Wait (min/typical/max) | start / rise / max | to | Avg visit |
|---|---|---|---|---|
| Plenty | 15m / 20m / 25m | 11.4% / 5.2% / 34.5% | Balance | 1h 30m |
| Balance | 15m / 20m / 25m | 5.4% / 1.2% / 16.1% | Plenty 40%, Famine I 60% | 3h |
| Famine I | 10m / 15m / 20m | 9.5% / 2.4% / 23.8% | Balance 43.9%, Famine II 56.1% | 1h 30m |
| Famine II | 8m / 11m / 15m | 10.7% / 3.1% / 27% | Balance 43.9%, Famine III 56.1% | 1h |
| Famine III | 5m / 7m / 10m | 9.3% / 2.2% / 22.9% | Balance 43.9%, Blight 56.1% | 45m |
| Blight | 10m / 15m / 20m | 17.2% / 4.4% / 34.4% | Balance | 1h |

**Tiers:**

| State | tier_1 | tier_2 | tier_3 |
|---|---|---|---|
| Balance | Settled `&f` | Restless `&7` | Crossroads `&e` |
| Plenty | Bountiful `&a` | Waning `&2` | Fragile `&e` |

tier_1 has no messages, because the arrival message speaks alone. tier_2 and tier_3 have three
each.

**Validation** is all-or-nothing, with the file and key path in every message:
* `tiers` in a famine or Blight file is an error;
* unknown tier ids are errors;
* `to` keys must be successors of the state and add up to 100%;
* `start ≤ max`, and every percentage is between 0% and 100%.

**Placeholders.** These are new: `{tier}`, `{tier_plain}` and `{tier_id}`. `{tier}` is empty in
states without tiers. These are removed: `{phase}`, `{phase_plain}`, `{phase_id}` and
`{phase_message}`.

**Boss bar:**
* `progress: progression` fills one third per tier in Balance and Plenty, and by severity in
  famines. Blight is always full.
* `progress: phase` still loads, with a warning, and means `progression`.

**Text.** Famine and Blight text was rewritten to be neutral: it describes hardship and
tension and never predicts decline. Warnings say that something is coming, not what.

# Generator Changes

* **Model** (`markov.py`). This is an exact semi-Markov survival model of the new rule.
  * The chance at the n-th evaluation is `q_n = min(max, start + rise·n)`.
  * The chance a visit is still running after n evaluations is `R_n = Π_{j<n}(1−q_j)`.
  * `E[evaluations] = Σ R_n`, with a closed geometric tail once `q` hits `max`.
  * A visit lasts `E[evaluations] × mean(wait) + E[warning]` on average.
  * Tier reach is `R_1` for tier_2 and `R_2` for tier_3.
  * From these come the stationary shares, visits per day, Blights per day, famine episodes,
    and the chance that a famine reaches Blight.
* **Simulation** (`simulate.py`). A seeded Monte Carlo of the mod's own loop. It adds
  p10/median/p90 and the tier reached, and the tests use it to check the exact model.
* **Targets** (`targets.yaml`).
  * Per state: `average-duration`, `evaluation` (copied as is) and `memory`. Memory is how
    much likelier a change is at the average age than at the first evaluation.
  * For the world: `balance-to-plenty`, `blights-per-day` and `worsen-weight`.
  * The retired keys `phases-seen`, `spread` and `plenty-share` are refused with a hint.
* **Solve** (`solve.py`).
  1. Find the evaluations needed per visit: `E* = (D − warning) / mean(wait)`.
  2. Set the shape from `memory`: `rise = (m−1)·start/E*` and `max = min(95%, m·start)`.
  3. Bisect `start` until the expected number of evaluations per visit equals `E*`.
  4. Round `rise` and `max` to 0.1% and bisect `start` again.
  5. Pick the floor or ceiling of `start` at 0.1%, whichever lands closer.
  6. Bisect one common famine worsen share to hit `blights-per-day`.

  Infeasible targets are reported, never silently bent.
* **Writing** (`files.py`, replacing `configio.py`). Renders `balancing.yaml` with an
  explanatory header and an "about Xh per visit" line per state, and writes it only if the
  bytes differ.
* **Report.** Sections: Targets, States, Where each state goes, Tiers (how many visits reach
  each tier and their share of the visit), World, Reading this.
* **Run.** Generate and Analyze have no arguments and run from VS Code's Run button. The
  launch label is now "Generator: Generate (writes balancing.yaml)".

# Command Changes

| Command | Change |
|---|---|
| `/faf state [query]` | Players see the state with its tier ("Balance · Restless") and how long it has **Lasted**, plus "A change is imminent" while a change is pending. Admins (`state-next`) also see the evaluations held, the next evaluation and the pending change. |
| `/faf state set <state> [tier]` | `[phase]` became `[tier]`, for Balance and Plenty only. It accepts `tier_2`, `2`, `tier2` or the display name. The same state with a tier moves the tier and keeps the age. A famine with a tier is refused: "Famine II has no tiers". |
| `/faf state next set <state>` | It no longer takes a `[phase]`: a new state always begins at tier_1. |
| `/faf state next roll` | It draws the destination from the state's `to` split. The reply is "Rolled X from where Y leads". |
| `/faf debug` | It shows the state id and tier id, the evaluations held, `Chance now` (with start/rise/max) and `Leads to` (the split). |
| `/faf debug evaluate` | It reports "after holding N time(s)", the chance and the draw. A hold reports the new tier feeling. |
| `next query`, `next clear`, `settings`, `info`, `reload`, `debug webhook` | Unchanged. |

Players never see chances, counters, draws or evaluation timing.

# HungerNet Bot Changes

* **Schema 3 parsing.** `worldOf` returns `tier_id`, `tier_name` and `tier_number`, which are
  None for states without tiers.
* **Events.** `faf_tier_changed` replaces `faf_phase_changed`. The tier handler skips events
  that carry no message.
* **Notify switches.**
  * Defaults: `state-changes: true`, `tier-changes: false`, `warnings: false`.
  * `phase-changes` and `phase-repeats` are refused with an explanation.
* **State embed.**
  * The description is the mod's arrival line. The default per-state descriptions are now
    empty, so the text is not duplicated.
  * Fields: Server, **After** ("Balance, for 3h 12m"), **Cause** (admin changes only) and
    Effects (optional).
  * Blight still mentions the alert owner.
* **Tier embed.** Title ":clock_blue: Balance on SMP: Restless", the tier message, and the
  fields Server, Lasted and Cause (admin only).
* **Warning embed.** It shows only the state the world is in **Now**, never the destination.
* **Status** (`/<bot-id> faf status`). Shows State ("Balance · Restless"), Lasted, Outlook
  (only while a change is pending) and As of.
* **Database.** `faf_world` stores `tier_id`, `tier_name` and `tier_number`. A round-2 table
  (with a `phase_id` column) is dropped and recreated on connect.
* **Docs and tests.** The default `config.yaml` comments, the README section and
  `tests/test_feastandfamine.py` were rewritten for schema 3.

# Breaking Changes

1. **Config folder.**
   * A 1.0-dev.4 `states/` (with `phases:`) and `messages/` are moved aside as
     `states.1.0-dev.4/` and `messages.1.0-dev.4/`, and fresh templates are written.
   * Owners must re-apply custom text by hand.
   * A missing `balancing.yaml` is created from the shipped one.
2. **Placeholders.** `{phase}`, `{phase_plain}`, `{phase_id}` and `{phase_message}` no longer
   exist. Use `{tier}`, `{tier_plain}` and `{tier_id}`.
3. **`state.json` is now format 3.** 1.0-dev.5 reads format 2. A 1.0-dev.4 jar cannot read
   format 3, so downgrading loses the saved world.
4. **Webhooks are now schema 3.**
   * `faf_phase_changed` is gone, replaced by `faf_tier_changed`.
   * `world.phase` became `world.tier`, which is `null` for famines and Blight.
   * `previous_phase`, `repeat`, `silent` and `phase_message` are removed.
   * Endpoint `events:` filters that list `faf_phase_changed` will never match.
5. **Commands.**
   * `/faf state set <state> [phase]` became `[tier]`: phase ids and 0-based indexes are not
     accepted.
   * `/faf state next set` no longer takes a phase.
6. **Bot config.**
   * `notify.phase-changes` and `notify.phase-repeats` now make the config invalid, so a
     deployed bot whose `data/config.yaml` still has them will not start until they are
     removed.
   * Warnings are no longer posted by default.
7. **Mod and bot versions must match.** A schema-2 mod and a schema-3 bot, or the reverse,
   produce embeds without tier or phase details. They do not crash, because unknown fields are
   ignored.
8. **Generator targets.** `phases-seen`, `spread` and `plenty-share` are refused, and
   `balance-to-plenty` replaces `plenty-share`. Generate now rewrites `balancing.yaml`
   whole; it no longer edits `states/*.yaml`.

# Testing Performed

All commands were run on Windows 11. Gradle ran on JDK 25 with Temurin 21 for the Java 21
modules, building from a scratchpad copy because OneDrive locks `build/`. Python was 3.14.

| What | Command | Result |
|---|---|---|
| Java unit tests | `:common:test` | **79 tests, 0 failures, 0 errors, 0 skipped**. By class: ConfigLoader 17, WorldEngine 22, FafCommandHandler 11, StateStore 6, WebhookPublisher 6, UnitsAndTiming 6, DisplayText 4, WorldState 4, PlayerSettings 3. Rerun after the final `balancing.yaml` was generated. |
| Fabric 1.21.11 | `FAF_TARGET=1.21.11-fabric :fabric:versions:1.21.11-fabric:build` | BUILD SUCCESSFUL |
| Fabric 26.3 | `FAF_TARGET=26.3-fabric :fabric:versions:26.3-fabric:build` | BUILD SUCCESSFUL |
| Generator tests | `python -m unittest discover -s tests` | **22 tests OK** (≈33 s). They cover the exact model against the simulation, the targets, monotonic memory, a byte-stable rewrite, and that the shipped `balancing.yaml` equals what Generate writes. |
| Generate | `generator/generate.py` | Every target is met (Blights per day 0.500). A second run reports "unchanged (already up to date)". |
| Analyze | `generator/analyze.py` | OK. Report in `generator/reports/analyze.md`. |
| Bot suite | `uv run --extra dev pytest -q` | **87 passed, 1 failed.** The failure, `tests/test_posts.py::testResolvesBotEmojisInMarkdownAndYaml` (MissingKeyError `'gear'`), is in emoji resolution for posts, which this work did not touch. |
| Receiver smoke test | `ci/bot_receiver.py` with hand-built schema-3 payloads | The state, tier and warning embeds were built and classified correctly, and the world was stored. |
| Boot test 26.3 | `ci/boot_test.py --minecraft 26.3 --functional` with `--receiver-python` (HungerNet Bot's real webhook app) | **ALL PASSED: 46 checks.** These cover a fresh start in Balance / Settled; FoodData hooks in four states; tier set by id and by number; famines refusing a tier; warning, then the 3 s delay, then the change; roll and clear; a refused bad reload; 11 evaluations on real ticks with 1 s `balancing.yaml`; `state.json` format 3 with no tier or outcome stored; the bot building the state, tier ("Plenty on SMP: Waning") and warning embeds, with the warning embed showing only "Now = Balance · Crossroads"; and a restart resuming the exact state and held count. |
| Boot test 1.21.11 | `ci/boot_test.py --minecraft 1.21.11 --fooddata net.minecraft.class_1702` (JDK 21) | **ALL PASSED: 38 checks.** The same run without the gameplay hooks (obfuscated at runtime) and without the receiver. |

Not run locally:
* the 1.21.1, 26.1.2 and 26.2 builds and boot tests (the CI matrix runs all five);
* any playtest with real players.

The local jars still carry the `1.0-dev.4` name, because they were built before `version.yaml`
was bumped. CI builds them fresh.

# Remaining Risks

| Risk | Notes |
|---|---|
| **tier_3 dominates** | Balance spends **78.2%** of its waiting time in tier_3, "Crossroads", which 88.4% of visits reach. Plenty spends 57.7% in tier_3, "Fragile". This follows directly from "advance on every evaluation that holds", with about 9 evaluations per Balance visit. Players will mostly see Crossroads, so the name stops meaning tension. The shipped tier_3 text is written to last ("restless", not climactic), but this is the biggest feel risk. See Future Recommendations. |
| Famines worsen more often than they recover | 56.1% at every stage, solved for 0.5 Blights a day. The messages say "could go either way", and 56/44 is close to even, so this is honest, but attentive players may learn that famines usually deepen. 17.7% of famines reach Blight. |
| Discord volume | About 12.4 state posts a day by default. Turning on `tier-changes` adds about 11.7, and turning on `warnings` adds about 12.4. |
| A deployed bot with `phase-changes` in its config will not start | The error message names the key and the fix, but it is still a hard stop. |
| Downgrading to 1.0-dev.4 loses the saved world | 1.0-dev.4 reads only format 2. |
| `toward:` warnings | If an owner fills them in, they deliberately reveal the destination. They are empty by default and documented as such. |
| Pre-existing bot test failure | Unrelated (`'gear'` emoji), but it keeps the suite red. |
| Uncommitted work in both repositories | Round 2 for the bot and round 3 for both. Nothing is pushed, so CI has not run. |
| Two `balancing.yaml` parsers (Java and Python) | Both load the shipped file in their tests, but there is no shared table of test cases for edge-case grammar. |

# Future Recommendations

These challenge the design, including parts the brief required.

### Gameplay

1. **Revisit "a tier advances on every held evaluation".** This is the brief's rule and it was
   implemented as written. But with Balance making about 9 evaluations a visit, tier_3 takes
   78% of its waiting time, and the three tiers collapse into "briefly young, then old".
   Better options, roughly from simplest to most flexible:
   * Advance tiers on **age thresholds tied to the expected visit**, for example tier_2 at a
     third of the average visit and tier_3 at two thirds. Ages stay roughly even and tiers
     still carry no mechanics.
   * Advance on every *k*-th held evaluation, with a per-state `k`. The generator could solve
     for it.

   Either way, the generator should report and target "share of time in each tier".
2. **Mid-famine texture.** A Famine I that runs to its 90th percentile (2h 48m) says nothing
   after it arrives, apart from join messages. Add *ambient* lines on their own random timer
   that is independent of evaluations, so they cannot reveal when the world reconsiders.
3. **Pause the world when nobody is online.** Time is counted in active ticks, but an empty,
   running server still evaluates, so a famine can begin and end unseen. Add a
   `world.pause-when-empty` setting. It is cheap, and changes nothing else.
4. **Decide what the hardship balance should be.** By default the world spends 59% of its
   time in Balance, 27% in Famine I–III and Blight, and 12% in Plenty. More than twice as
   much time in hardship as in abundance may be intended (a survival server) or not. This is
   a design choice that should be made on purpose and written into `targets.yaml` as a share
   target, not left to fall out of `balance-to-plenty`.
5. **Player agency is absent.** The world ignores what players do. The obvious next feature is
   small, bounded influence that never reveals a number. For example, a communal granary
   could lower famine `rise`, or overhunting during Plenty could raise its `start`. It must
   stay probabilistic, or uncertainty is lost.

### Balancing

6. **The `memory` knob is hard to reason about.** It is "how much likelier a change is at the
   average age than at the first evaluation". Owners think in terms like "a Balance rarely
   lasts more than 6 hours". Offer a percentile target (`p90-duration`) as an alternative and
   derive `rise` and `max` from it.
7. **Spread is not controlled.** A Balance visit runs from 43 minutes (p10) to 5h 45m (p90). That
   spread is good for uncertainty, but a 43-minute Balance between two famines can feel
   abrupt. The generator could add a floor such as "at least N evaluations before change is
   possible" (`start: 0%` with a ramp) without breaking the single-rule model.
8. **A single worsen share for every famine stage** is the simplest choice that meets
   Blights per day. A gentler Famine I and a harsher Famine III (via `worsen-weight`) would
   make early famines feel survivable and late ones tense, without any doom text.

### Messaging

9. **Remove `toward:` or rename it** to `reveal-destination:`. It is the one way the
   configuration can break the "never predict" rule. Its name should make that obvious.
10. **Localisation.** All text is one language in YAML. A `lang/<code>/states/*.yaml` overlay
    would be the least disruptive way to add more.
11. **tier_3 text has to last.** If tiers stay as they are, write tier_3 lines as
    *atmosphere*, not *events*. The shipped "The realm stands at a crossroads" works once, but
    not as the default mood for two hours of join messages.

### Discord

12. **Edit one status message in place** instead of posting new embeds. It would show the state
    and tier, and be updated on every event. This is the real cure for spam: tier changes and
    warnings could then always be *shown* without being *posted*.
13. **Coalesce bursts.** Admin commands can produce several posts within seconds; the boot test
    shows three state embeds in under 5 s. Debounce posts per server for a few seconds and
    post only the final state.
14. **Optional digest mode.** For busy servers, offer an hourly or daily summary ("Famine
    struck twice; one deepened to Famine III and recovered") instead of live posts.
15. **Deduplicate by `event_id`.** The mod retries deliveries, and the README tells receivers
    to drop duplicates, but the bot does not. A lost HTTP response can therefore post the same
    embed twice. A small LRU of recent `event_id`s per server would fix it.

### HungerNet

16. **Version handshake.** The mod and the bot must move schemas together. Either the bot
    should accept schema 2 and 3 for one release, or the mod should send a
    `faf_world_snapshot` on start and hourly, carrying `schema_version`. The bot could then
    warn about a mismatch and fill `/faf status` without waiting for the next state change.
    Today, status stays empty until the first event after the bot restarts.
17. **Keep HungerCore's webhook server schema-agnostic.** It is today. Keep F&F specifics in
    `feastandfamine.py`, and resist adding F&F routing to HungerCore.

### Generator

18. **Use shared test vectors.** Add one `balancing-cases.yaml` of valid and invalid snippets,
    loaded by both the JUnit and the Python tests, so the two parsers cannot drift.
19. **Drop the runtime bootstrap of `ruamel.yaml`.** The generator downloads it into
    `.packages/` on first run. Now that the generator only reads YAML and writes a template,
    a small built-in reader for the targets, or PyYAML vendored into the repo, would remove
    that network dependency.
20. **Add a CI check mode.** `generate.py --check` would fail if `balancing.yaml` differs from
    what the targets produce. The unit test does this today, but a named command is clearer
    for owners who edit by hand.

### Configuration

21. **Make the remaining split explicit:** `settings.yaml` (how the mod runs), `balancing.yaml`
    (numbers) and `states/` (words and effects). `settings.yaml` is still the longest file; its
    display, join and boss bar sections could move into a `display.yaml` if it grows again.
22. **Make the effects schema per state, but optional.** Most servers will only change the
    words. Defaults could live in code, and a state file could then omit `effects` entirely.

### Intentionally not implemented

| Feature | Why not |
|---|---|
| "The world holds" message at each evaluation | It would reveal when evaluations happen. |
| Destination split that drifts with age ("old famines recover") | It would make age predictive and complicate the honest-uncertainty messaging. If designers want it, it is the one knob to add. |
| Tier mechanics (effects or chances per tier) | Tiers are presentation by brief and by A2. Adding mechanics would bring phases back. |
| Tiers for famines or Blight | Their progression is severity (the brief). |
| Per-dimension or per-biome world state | Out of the "one shared world" model. |
| Wall-clock (real-time) mode | Active ticks are what keeps a stopped server from skipping history. A wall-clock option would need its own catch-up rules. |
| Ports to NeoForge or Paper | No request; the `common` module keeps that possible. |
| An evaluation webhook | It would hand Discord the timing that players are not allowed to see. |
