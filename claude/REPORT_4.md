# REPORT 4: Tiers by age

Plan: [PLAN_4.md](PLAN_4.md). This round makes one targeted fix and is not a redesign. Nothing
was committed in either repository. This round's work sits on top of the uncommitted round-3
work, as in earlier rounds.

## Summary

**The problem.** In round 3 the tier came from memory: `tier = min(held, 2) + 1`. Every held
evaluation made Balance or Plenty one tier older. After two holds a visit stayed in `tier_3`
until it ended. So "Old" covered most of every visit:

| Share of time in the state | tier_1 | tier_2 | tier_3 |
|---|---|---|---|
| Balance, before | 11% | 11% | **78%** |
| Plenty, before | 22% | 20% | **58%** |
| Balance, now | 33.3% | 33.3% | 33.3% |
| Plenty, now | 33.1% | 33.3% | 33.6% |

The old rule also leaked timing. Each tier message went out at the exact moment of an
evaluation, so it told players when the world had reconsidered.

**The fix.** A tier is now a name for the state's age. `tier_2` and `tier_3` begin at fixed
ages, measured in active time in the state. The ages are set per state in `balancing.yaml`:

```yaml
balance:
  evaluation: { min: 15m, typical: 20m, max: 25m }
  change: { start: 5.4%, rise: 1.2%, max: 16.1% }
  to: { plenty: 40%, famine_1: 60% }
  tiers: { tier_2: 1h 4m, tier_3: 2h 33m }
```

The generator picks the ages so each tier gets an even share of the time spent in that state.
The share can be weighted with `tier-time`.

| State (shipped balancing) | tier_2 begins | tier_3 begins | Visits reaching tier_2 / tier_3 |
|---|---|---|---|
| Balance (about 3h per visit) | 1h 4m | 2h 33m | 82.6% / 51.1% |
| Plenty (about 1h 30m per visit) | 31m | 1h 12m | 88.6% / 57.6% |

Every visit starts Young. Most become Aging. About half become Old, and only visits that are
really old get there.

**What stays the same:**
* Memory: the chance of change still rises with each evaluation held.
* Evaluation timing, uncertainty and transition warnings.
* Exactly three tiers (`tier_1`, `tier_2`, `tier_3`) with names the owner can change.
* Famine I/II/III as severity, and no tiers for Blight.
* The generator's Generate and Analyze modes.
* `state.json` format 3 and webhook schema 3.

## Architecture Decisions

| # | Decision | Why |
|---|---|---|
| A1 | **The tier is derived from age, not from evaluations held**, and is still never stored. | Age is already saved (`total_active_ticks − state_entered_tick`). The tier only names it, so tiers still have no game effect. |
| A2 | **The tier ages are set so each tier gets an equal share of time.** | I compared thresholds at ⅓ and ⅔ of the *average* visit, but they give Balance 32/25/44%: the long tail of long visits still lands in tier_3. Equal *reach* (terciles of visit length) gives Young 53–59% instead. Splitting by time gives 33/33/33%. |
| A3 | **The ages are written in `balancing.yaml`** (`tiers: { tier_2, tier_3 }`), not in `states/<state>.yaml`. | They are numbers derived from the balancing and must move when durations change. The generator owns that file. `states/` keeps the words. |
| A4 | **A new cause, `age`**, for tier changes. | `evaluation` would now be wrong. A new value is additive, so the webhook schema stays 3. The bot shows a Cause field only for admin causes, so it needs no code change. |
| A5 | **A tier change fires on the exact tick the age reaches a tier's start.** It is not announced while a change is pending. Restarts neither repeat nor skip one. | One exact tick per crossing means a restart has nothing to replay. While a change is pending, the warning is already speaking and the state is about to end. |
| A6 | **A reload that moves the ages moves the tier silently.** | A reload is not a world event. The boss bar refreshes every second from the current age. |
| A7 | **`/faf state set <state> <tier>` makes the state as old as that tier's start.** It also sets held to `⌊age ÷ mean wait⌋`. | The tier stays true to age, and the chance of change matches what a visit that old usually has. |
| A8 | **A `balancing.yaml` without `tiers` (a 1.0-dev.5 file) is a warning, not an error.** Tiers then begin at one and two mean waits. | A 1.0-dev.5 server keeps running after the upgrade. The warning says to run the generator. |
| A9 | **Tier ages are not random.** | Randomizing them would add complexity with no benefit to players. Players already see the age (`{age}`, "Lasted"), and tiers predict nothing about when or where the state changes. |
| A10 | **With evaluations off, tiers keep aging.** | The tier names the age, and the age keeps running. This is documented. |

## Files Modified

### Feast-and-Famine

**Java (common):**
* `config/Balancing.java`: rewritten as a record. Adds the nested `TierAges(tier2Seconds, tier3Seconds)` with validation, `fallback(timing)`, `tierAt(ageTicks)` and `startTicks(n)`. Also adds `typicalHeld(ageTicks)`.
* `config/ConfigLoader.java`: adds `tiers` to the known balancing keys and a new `tierAges(...)` check. Its messages are listed under Config Changes.
* `config/FafConfig.java`: `tierNumber(state, age)`, `tier(state, age)` and `tierStartTicks(state, n)`.
* `config/Tier.java`, `config/StateDefinition.java`: the mapping from held count to tier is removed.
* `engine/WorldEngine.java`: a new `checkTierAge()` runs on every active tick. An admin tier now sets the age (`ageTo`). Holding no longer fires tiers. Adds `nextTierAgeTicks()`.
* `engine/Cause.java`: `AGE("age")`. `engine/TierChange.java`: documentation.
* `display/DisplayText.java`: `{tier}` now comes from the age.
* `command/FafCommandHandler.java`:
  * The admin query shows "Held: N evaluation(s)" and "Tier: tier_2, tier_3 at 2h 33m of age (in …)".
  * `/faf debug` shows "Tier ages".
  * `debug evaluate` says that holding never changes the tier.
* `persistence/StateStore.java`, `persistence/PersistedState.java`: `state_entered_tick` may be negative. This happens when an admin gives a young world an old tier.

**Java (tests):**
* `TestWorld.java`
* `WorldEngineTest.java`: 26 tests, rewritten for the age rule.
* `ConfigLoaderTest.java`
* `DisplayTextTest.java`
* `FafCommandHandlerTest.java`
* `WebhookPublisherTest.java`

**Fabric:** none. `PlayerDisplay` already used `currentTierNumber()` and the engine overload of `DisplayText.values`.

**Config:**
* `autogen/FeastAndFamine/balancing.yaml`: regenerated with `tiers`.
* `autogen/FeastAndFamine/states/balance.yaml`: the tier comment now explains ages.

**Generator:**
* `fafgen/ages.py`: new.
* `fafgen/model.py`, `markov.py`, `solve.py`, `simulate.py`, `files.py`, `report.py`
* `targets.yaml`, `README.md`
* `tests/test_generator.py`
* `reports/generate.md`, `reports/analyze.md`

**CI:** `ci/boot_test.py`: updated wording, and a new check that the tier follows age (see Testing Performed).

**Docs:** `README.md`, `BUILDING.md`, `CHANGELOG.md` (a new 1.0-dev.6 entry), `version.yaml` (1.0-dev.6).

**Plan and report:** `claude/PLAN_4.md`, `claude/REPORT_4.md`.

### HungerNet Bot

* `src/hungernetbot/feastandfamine.py`: docstring only.
* `README.md`: the `faf_tier_changed` line.
* `tests/test_feastandfamine.py`: tier payloads now default to cause `age`. The test asserts that neither `age` nor the 1.0-dev.5 `evaluation` cause shows a Cause field.

## Config Changes

* **`balancing.yaml`, Balance and Plenty:** new `tiers: { tier_2: <age>, tier_3: <age> }`.
  * Durations need units.
  * Both keys are required, and `0 < tier_2 < tier_3`.
* **Error messages**, each with the file and key path:
  * `tier_1`: "is not needed: tier_1 always begins when the state begins".
  * Any other key: "is not a tier (tier_2, tier_3)".
  * A missing key: "is required: the age at which Balance enters tier_2, such as 1h".
  * Out of order: "tier_3 must be later than tier_2 (1h 4m)".
  * Not a mapping: "must be a mapping, such as tiers: { tier_2: 1h, tier_3: 2h 30m }".
* **Missing `tiers`:** a warning, "balance.tiers is missing, so Balance grows older after 20m and 40m. Run the generator, or add tiers: …". The mod then uses those fallback ages.
* **`tiers` on a famine or Blight:** an error, "is not used: Famine I has no tiers (only balance and plenty do). Remove it."
* **`balancing.yaml` header:** now explains tier ages and drops "grow one tier older each time they hold".
* **`states/balance.yaml` tier comment:** ages from `balancing.yaml`, about a third of the time each, and many visits end before tier_3. The tier names, colours and messages are unchanged.
* **`generator/targets.yaml`:** new optional `tier-time: { tier_1: 1, tier_2: 1, tier_3: 1 }`. These are relative weights. `2 / 1 / 1` gives tier_1 half the time.
* **Unchanged:** `state.json` stays format 3, and webhook schema stays 3.

## Generator Changes

* **Visit-length model** (`ages.py`). A visit lasts `T = S_N + W`:
  * `N` is the evaluation that changes the state. It depends only on the chances, never on the waits.
  * `S_n` is the sum of `n` PERT waits, and `W` is the warning.
  * Waits are placed on a lattice of 1/40 of the mean wait. Each point holds the probability of its interval, integrated with Simpson's rule on the Beta density. The waits are then convolved.
  * The result is the exact distribution of `T`, up to a grain of about 30 s for Balance. Its mean matches the semi-Markov mean within 0.2% (tested).
* **Generate** solves the ages after the chances are rounded:
  * `E[min(T, a2)] = w1·E[T]` and `E[min(T, a3)] = (w1+w2)·E[T]`, by bisection.
  * The ages are rounded to the minute (to the second below 10 minutes).
  * The solver's Blight bisection skips the tier figures (`analyze(..., tiers=False)`).
* **Analyze and Generate reports** have a new *Tiers* section. For each tier it lists:
  * the tier and its name;
  * when it begins;
  * the share of visits that reach it;
  * its exact share of the time, its simulated share, and the target (Generate).
* **Other report additions:**
  * *Targets* gets a row per state: "time in tier_1 / tier_2 / tier_3".
  * *World* gets "tier changes announced per day". This counts only tiers that begin before a change is decided, because one that begins during the warning is shown but not announced. With the shipped balancing it is 9.0 a day for Balance and Plenty together.
  * The console prints a line for each tiered state: "tiers at 1h 4m / 2h 33m, time 33.3% / 33.3% / 33.3%".
* **Simulation** places each visit's tiers by age and measures time per tier. Tests compare it with the exact figures (within 1%).
* **`files.py`** reads `tiers` with the mod's own checks and messages, including the fallback warning. It writes `tiers` after `to`.
* **Volume:** the change leaves memory and durations alone. All six average durations, Blights per day (0.500) and Balance→Plenty (40%) still hit their targets.

## HungerNet Bot Changes

* **No code change needed.**
  * `_cause()` returns a Cause only for `admin-set`, `admin-next` and `admin-roll`, so `age` posts without a Cause field.
  * Schema 3 is unchanged, and the bot ignores unknown values.
* **Discord volume:** tier posts stay off by default (`notify.tier-changes: false`), and each visit still produces at most two. With them on, the shipped world produces about 9 tier changes a day. That is fewer than before, because only about half of visits now reach tier_3.
* **Docs and tests:**
  * The docstring and README say that tiers follow age, at most twice per visit and never while a change is pending.
  * A test covers an `age` tier event and a 1.0-dev.5 `evaluation` tier event: neither shows a Cause.

## Testing Performed

| What | Result |
|---|---|
| Generator: `py -3.14 -m unittest discover -s tests` (from `generator/`) | **29 passed**. New tests: <ul><li>exact vs simulated time per tier and reach</li><li>each tier within 1 point of a third</li><li>the lattice mean and a geometric closed form</li><li>Generate balances the tiers and writes `tiers` only for Balance and Plenty</li><li>`tier-time: 2/1/1` gives 50/25/25%</li><li>bad `tier-time` is refused</li><li>`tiers` mistakes are refused with the mod's messages</li><li>missing `tiers` gives the mod's warning and fallback</li></ul> |
| Generate, then Analyze, on the shipped folder | Written once, then "unchanged" (idempotent). Figures as in Summary. Reports regenerated. |
| Java `:common:test` | **86 tests, 0 failures**, in 9 classes. |
| Fabric builds, all five targets (`1.21.1`, `1.21.11`, `26.1.2`, `26.2`, `26.3`) | **All BUILD SUCCESSFUL** (offline). |
| HungerNet Bot: `uv run --extra dev pytest -q` | **87 passed, 1 failed**. The failure is the existing `tests/test_posts.py::testResolvesBotEmojisInMarkdownAndYaml` (`:gear:` emoji; unrelated, and present before this round). `tests/test_feastandfamine.py`: 40 passed. |
| Real-server boot test, 26.3 (`ci/boot_test.py --functional`, with HungerNet Bot's real webhook app as receiver) | **ALL PASSED: 47 checks**. Among them: <ul><li>the shipped folder loads without warnings, so the generated `tiers` are accepted;</li><li>the new check, "the tier follows age": `state set plenty tier_2` makes Plenty 31m old, and the admin query reports tier_3 at 1h 12m from `balancing.yaml`;</li><li>the bot built the state, tier ("Plenty on SMP: Waning") and warning embeds;</li><li>live evaluations on real ticks;</li><li>a restart resumes state and memory.</li></ul> |

**How these were run, and what differs from CI:**
* **No JDK 21 on this machine.** Gradle ran on JDK 25 with `--release 21`, from a copy outside OneDrive (BUILDING.md says to). Only the copy was patched: `common/build.gradle` and the two 1.21.x build files used toolchain 25 plus `options.release = 21`. The repository's build files were not changed. The 1.21.x jars therefore have Java 21 bytecode but were compiled by JDK 25's javac. CI, with a real JDK 21, is the authority.
* **Network.** Maven and GitHub were unreachable earlier in the session, so all builds used `--offline` and the Gradle cache. Fabric's meta server became reachable later, but `launchermeta.mojang.com` still did not resolve. For the boot test I seeded the cached Minecraft 26.3 server and the Fabric loader 0.20.1 server jar from an earlier session's throwaway server folder. That seeding was a scratch-only patch to the copy of `boot_test.py`; the repository's script downloads as usual.
* The 1.21.x boot tests were not run.

## Remaining Risks

| Risk | Note |
|---|---|
| Tier ages go stale after hand edits to `evaluation` or `change` | Analyze shows the time per tier, so a lopsided split is visible. The header says to re-run Generate. |
| Tiers keep aging while `world.evaluations: false` | Intended (A10) and documented. An owner who freezes the world for an event can set long ages. |
| A tier that begins during the warning delay is not announced | Intended. The boss bar and `{tier}` still show it within a second. |
| Players can learn the exact tier ages | Harmless. The age is already visible, and tiers say nothing about when or where the state changes. |
| A negative `state_entered_tick` | Written only when an admin gives a young world an old tier. 1.0-dev.6 reads it. A 1.0-dev.5 jar given that file would refuse it and fall back to `.bak` or a fresh start. Downgrades within dev builds are not supported. |
| The lattice is approximate at about 1/40 of a wait | Tests compare it with the simulation of the mod's loop: shares within 1%, mean within 0.2%. |
| Builds and tests used JDK 25 with `--release 21`; the 1.21.x targets were not boot-tested | Compilation and bytecode level are covered. Running on a real JDK 21 is left to CI. |

## Future Recommendations

1. **Run CI with real JDKs.** Run `build-and-test.yml` on a machine with JDK 21 and 25 and network access: all five boot tests, including 1.21.x.
2. **Commit the work.** Rounds 2–4 are still uncommitted in both repositories. Commit them as separate commits so each round can be reviewed and reverted on its own.
3. **Warn about stale tier ages.** Analyze could warn when one tier's share drifts above, say, 45%. That would happen when someone hand-edits `balancing.yaml` without regenerating.
4. **Late-visit text for tier_3.** It now means "genuinely old": about half of visits, in their last third. The shipped `tier_3` messages ("The calm has worn thin…") already fit, but owners may want text that leans more into weariness.
5. **Leave tier posts off in Discord.** About 9 a day is reasonable but not news. Keep `notify.tier-changes: false` as the default.
