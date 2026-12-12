# Final Implementation Report: Feast and Famine

## Executive Summary

Feast and Famine is built and validated.

**The mod** is Fabric-only and server-side, with builds for 1.21.1, 1.21.11, 26.1.2, 26.2 and
26.3:
* It keeps one global world state with the required transition graph, rolled from
  `generated_config.json`.
* `config.yaml` sets everything players see and feel, and can be reloaded.
* State persists atomically, and a crash replays a roll deterministically instead of skipping or
  repeating it.
* It has the six `/faf` commands with configurable permissions.
* It sends webhooks with HungerCore's `x-webhook-token` authentication.

**The HungerNet Bot** has an optional integration. It is off by default, and when off it
registers nothing. When on, it turns those webhooks into configurable Discord embeds.

**Validation:**
* Mod unit tests: 51/51 pass.
* Bot suite: 68 pass. The 1 failure was already failing before any change.
* Every Fabric target was booted on a **real dedicated server** and passed every check. The
  checks covered the mixins, commands, transition graph, food hooks, reloads, live rolls, delivery
  to the bot's real webhook app, and exact resume after restart.

**Still open:**
1. Tune the optimized target values against live gameplay. The full default run completed in
   114.23 seconds and hit its exact expected targets closely, but this does not replace observing
   the real server balance.
2. Observe the player-facing output (titles, boss bar, sounds, potion effects) with a real
   client.
3. Run the new generated-config Java parser integration in CI's JDK-enabled environment.

Nothing was committed.

## Objective

Build Feast and Famine, a Fabric mod with one server-wide world state (Plenty, Balance,
Famine I–III, Blight):
* driven by pre-generated balancing data;
* customizable without code changes;
* durable across restarts;
* announced to players;
* reported by webhook.

Then add an optional HungerNet Bot integration that posts those webhooks to Discord. Both had to
reuse the HungerBridge, HungerCore and HungerNet Bot patterns. The non-goals in the prompt
(balancing algorithms, economy, quests, dashboards and others) were respected.

## Context Reviewed

* **HungerBridge** (reference) supplied the build and mod structure:
  * `HB_TARGET` single-target Gradle, `common/` + `fabric/compat/<era>` + `fabric/versions/<mc>-fabric`;
  * Fabric Loader only, with lifecycle mixins on `MinecraftServer`;
  * Loom 1.18 with Mojang mappings, and shaded SnakeYAML;
  * `autogen/` templates seeded when missing, and reload that keeps the last good config;
  * the `CommandConstants` and `BridgeMessage` output model, `version.yaml` versioning, and
    `ci/boot_test.py`.
* **HungerCore** (reference) supplied the webhook auth: `WebhookClient` POSTs
  `{"event": …, **ctx}` with an `x-webhook-token` header, and `WebhookServer` (FastAPI) returns
  401 on a bad token and dispatches by lower-cased event name.
* **HungerNet Bot** (target) supplied the integration conventions:
  * MapRes config classes with `fallbacks`, and optional integrations written as `false | mapping`;
  * `oxide-id`-style per-server routing, per-guild channel tables in aiosqlite, and `brandedEmbed`;
  * per-server subgroup commands, the shared `/webhook` route with `webhook-secrets.hungercore`,
    and pytest with SimpleNamespace fakes and FastAPI `TestClient`.
* **Minecraft APIs** for all five versions were checked with `javap`. The differences are
  `ResourceLocation` vs `Identifier`, permission level vs `PermissionSet`, the `heal` owner inside
  `FoodData.tick`, and the `ServerBossEvent` constructor.
* **Feast-and-Famine** was an empty repository.

## Assumptions Made

All are recorded in PLAN.md §2.

| # | Assumption |
|---|---|
| A1 | At implementation time the generator was unavailable, so the schema was defined here (`docs/generated-config.md`, with an example). It has since been adapted to emit that schema; without generated data the scheduler is inactive, but commands work. |
| A2 | "1.26.1.2, 1.26.2, 1.26.3" means Minecraft **26.1.2, 26.2, 26.3**, the versions HungerBridge targets. |
| A3 | The target selector is `FAF_TARGET`, mirroring `HB_TARGET`. |
| A4 | The file is named `config.yaml`, not `.yml`, matching HungerBridge's files. |
| A5 | The roll interval counts **active server time** (ticks), so a stopped or paused server does not roll. This is what makes "no skip, no burst" possible. |
| A6 | `/faf state set` and `advance` also obey the transition graph. They cannot jump, for example from Plenty to Blight. |
| A7 | Permissions are vanilla op levels per command node, configurable. The console is always allowed. |
| A8 | Webhooks are delivered at least once, with retries. Receivers drop duplicates by `event_id`. |
| A9 | Effects are global: every survival or adventure player in every dimension. |
| A10 | The bot reuses its existing `/webhook` route and `hungercore` secret, and routes by a new `faf-id`. |
| A11 | In the bot config, `feast-and-famine` is `false` or a mapping. |

## Actions Performed

1. Inspected the three reference and target repositories, then wrote **PLAN.md**: architecture,
   assumptions, rules, data contract, persistence design, phases, risks, patterns and validation.
   This was done before any code.
2. Implemented **`common`** (pure Java 21):
   * the state graph, both config parsers, the deterministic roll scheduler and atomic
     `StateStore`;
   * `WorldStateEngine`, webhook payloads and the async publisher, and the command handler;
   * display text, and 51 JUnit tests.
3. Implemented **Fabric**:
   * mixins on `MinecraftServer` (lifecycle), `PlayerList` (join) and `FoodData` (exhaustion,
     nutrition, saturation, regeneration);
   * `GameplayModifiers`, `EffectApplier` (passive drain, potion effects), `PlayerDisplay`
     (chat, title, subtitle, actionbar, sound, boss bar, join messages), and Brigadier
     `/feastandfamine` and `/faf`;
   * three `FabricCompat` eras (`mc1_21_1`, `mc1_21_11`, `mc26`) and five version projects.
4. Implemented the **HungerNet Bot** integration:
   * `feastandfamine.py` (config parsing, embeds, handlers), with `faf-id` in `server.yaml`;
   * the `guild_server_faf_channels` table, and `/<bot-id> faf channel|clear`;
   * conditional registration, default config comments, and 21 tests.
5. Validated (results below). This included a real-server boot test for every target, which is
   now in the repo as `ci/boot_test.py`.
6. Fixed what validation found:
   * pinned the webhook client to HTTP/1.1, because uvicorn rejected Java's h2c upgrade offer;
   * the scheduler resets the timer instead of clamping it, so a shortened interval no longer
     bursts;
   * a corrupt `state.json` is moved aside so it cannot overwrite a good `.bak`;
   * an empty potion-effect id is reported as an error.
7. Wrote the documentation: README, BUILDING, CHANGELOG and `docs/generated-config.md` for the
   mod; a README section and a `faf-id` example for the bot. PLAN.md's status log was updated.

## Decisions and Rationale

| Decision | Rationale |
|---|---|
| Deterministic draw: `SplittableRandom(seed + rollIndex·φ)` | The outcome depends only on saved data, so a crash between a roll and its save replays the **same** roll. This is the only way to guarantee no skip and no double processing without a write-ahead log. |
| The timer counts active ticks, at most one roll per tick, and resets after a roll | No catch-up bursts after downtime or after a reload shortens the interval. |
| Save after every roll and transition, plus autosave and on stop; temp file + fsync + `ATOMIC_MOVE`, with `.bak` | A crash loses at most autosave-seconds of timer progress, never a roll or a transition. |
| Reload is all-or-nothing | Matches HungerBridge. A typo never leaves a half-applied config. |
| Fabric Loader only, with mixins; no Fabric API | Matches HungerBridge. Server owners install one jar. |
| `FoodData` hooks via `@ModifyVariable` / `@ModifyArg`; passive drain bypasses the multiplier | The effects are exact and composable, and vanilla logic is left alone. |
| The mod never normalizes probabilities; whatever is left over means "stay" | This is a hard requirement. Invalid files are rejected loudly instead of being "fixed". |
| Webhooks: async, bounded retries, no retry on 4xx except 408/429, with `event_id` | The server thread never blocks, and a bad token does not cause retry storms. |
| Bot routing via `faf-id` + per-guild channel table | Mirrors the existing Oxide integration, so the bot is not redesigned. |
| License metadata | The repository now includes GPL-3.0 text; the mod metadata should identify it as GPL-3.0-only. |
| The bot's PLAN.md was left unchanged | It is the bot's rewrite plan. The integration is planned and recorded in the mod's PLAN.md. |

## Validation

| Area | Result |
|---|---|
| Mod unit tests (`:common:test`) | **51/51 pass**: graph, parsers (including the shipped template and docs example), scheduler distribution, crash replay, no burst, restart resume, atomic store and `.bak`, reload, webhooks against a local HTTP server, command permissions. |
| Builds | **5/5 targets build**. Mixin targets are remapped to intermediary names in the 1.21.x jars (no refmap needed), and kept as Mojang names in 26.x. |
| Real-server boot test (`ci/boot_test.py`, Fabric Loader 0.20.1) | **All checks pass on 1.21.1, 1.21.11, 26.1.2, 26.2 and 26.3** (details below). |
| Bot tests | **68 pass, 1 fails.** All 21 new tests pass. The failure, `test_posts.py::testResolvesBotEmojisInMarkdownAndYaml` (MapRes `MissingKeyError 'gear'`), was failing before any change. |
| Cross-language | The Java `WebhookPublisher` posted to the bot's real FastAPI app, which built the embed. Also passed in game on all five targets. |

The boot test checked, on each target:
* fresh start, and every mixin applied;
* the `/faf` commands, and an illegal `state set` refused;
* an invalid reload rejected and a valid reload applied;
* about 8 live rolls on real ticks;
* an in-game state change delivered to the bot, which built the embed
  "Plenty on SMP" with its effects;
* restart resuming the same state, roll index and timer;
* clean shutdown, with no errors.

On 26.x the test also measured the `FoodData` multipliers. Nutrition (10 + 4) gave 14, 15
and 14, and an exhaustion of 1.0 became 1.0, 0.8 and 1.2, in Balance, Plenty and Famine I.

## Artifacts Produced

**Feast-and-Famine** (new; no commits yet):
* Docs: `PLAN.md`, `README.md`, `BUILDING.md`, `CHANGELOG.md` and this report.
* Build: `settings.gradle.kts`, `build.gradle`, `gradle.properties`, `version.yaml` and the
  Gradle wrapper.
* `common/` with 51 tests.
* `fabric/`: shared code, `compat/{mc1_21_1,mc1_21_11,mc26}`, and `versions/{1.21.1,1.21.11,26.1.2,26.2,26.3}-fabric`.
* `autogen/FeastAndFamine/config.yaml`, the fully commented template.
* `docs/generated-config.md` and `docs/generated_config.example.json`.
* `ci/`: `boot_test.py`, `bot_receiver.py` and `boottest-mod/`, a test-only helper mod.

**HungerNet Bot** (uncommitted changes):
* New: `src/hungernetbot/feastandfamine.py` and `tests/test_feastandfamine.py`.
* Changed: `configclasses/application.py`, `configclasses/server.py`, `configmanager.py`,
  `settings.py`, `database.py`, `webhooks.py`, `commands/server.py`,
  `defaultconfigs/config.yaml`, `defaultconfigs/server.yaml` and `README.md`.

The built jars are not kept in the repository. Rebuild them with BUILDING.md.

## Risks and Open Issues

1. **Generator integration added.** `config_generator.py` emits schema-v1 tables, validates its
   own output, and CI feeds a deterministic generated file through the Java parser.
2. **Player-facing output has not been seen by a client.** Titles, subtitles, actionbar, boss
   bar, sounds, join messages, potion effects, passive drain and the regeneration hook are
   compiled and applied (their mixin targets resolved at boot) but were not observed.
3. **License metadata.** The root license is GPL-3.0-only; all five `fabric.mod.json` files need
   to declare it.
4. **Webhooks are not persisted.** A delivery still retrying when the server stops is dropped
   after a 2-second grace period. Receivers also need to drop duplicates by `event_id`.
5. **A paused server pauses progression.** This is by design (A5). With the 26.x default
   `pause-when-empty-seconds`, an empty server does not roll.
6. **CI added.** `.github/workflows/build-and-test.yml` runs common tests, all five target builds
   and real-server boots. When `run: true`, passing push or manual runs also create a GitHub Release
   and attach all five JARs. Modrinth publishing is not configured.
7. **Bot version not bumped.** `version.yaml` was left for the maintainers.
8. **One pre-existing bot test fails** (`test_posts.py`, an emoji key), unrelated to this work.
9. **OneDrive and IDE file locks** break in-place Gradle builds. Build from a copy outside OneDrive.

## Recommendations

1. Review the optimizer's target values against live gameplay; its output is now schema-validated
   and parser-tested, but playtesting is still needed to tune balance.
2. Join a test server with a client in each state and check the messages, boss bar, sounds,
   potion effects and drain. Most of this is configuration, so it is cheap to tune.
3. Confirm the GPL-3.0-only metadata remains consistent when preparing a release.
4. CI and GitHub Release publishing are in `.github/workflows/build-and-test.yml`; keep
   `run: true` in `version.yaml` only for versions that should receive a release tag.
5. Review and commit both repositories, and bump the bot's version when releasing.
6. Optionally, fix the pre-existing `test_posts.py` emoji test in the bot.
