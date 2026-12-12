# PLAN: Feast and Famine

Scope: two target repositories and two reference repositories.

| Repo | Path (local) | Role |
|---|---|---|
| Feast-and-Famine | `FeastAndFamine/Feast-and-Famine/` (this repo) | **Target.** Fabric mod: the global world-state system |
| HungerNet Bot | `HungerBot/Bot/` | **Target.** Discord bot: optional Feast and Famine notifications |
| HungerBridge | `HungerBridge-1/` | Reference: build layout, Fabric glue, config, commands, logging |
| HungerCore | `HungerCore/HungerCore/` | Reference: webhook transport and authentication |

This file was written after reading the four repositories and **before** any code change.
It is updated as work progresses (see [§12 Status log](#12-status-log)).

---

## 1. What the references establish

### HungerBridge (structure and conventions)

* **No Stonecutter Gradle plugin.** HungerBridge's "Stonecutter layout" is its own pattern:
  `settings.gradle.kts` includes exactly one Minecraft target per invocation, selected with the
  `HB_TARGET=<mc>-<loader>` environment variable. Without a target only `:common` is configured.
* `common/`: loader-independent Java 21 code with JUnit 5 tests (`./gradlew :common:test`).
* `fabric/src/main/java`: shared Fabric glue. `fabric/compat/<era>/java`: a small per-era
  `FabricCompat` class for Minecraft API differences. `fabric/versions/<mc>-fabric/`: one Loom
  project per Minecraft version (`build.gradle.kts` + `fabric.mod.json`), which compiles the
  shared sources and one compat seam.
* Fabric Loader only, **no Fabric API**. Lifecycle comes from a mixin on
  `MinecraftServer#tickChildren` (first tick = started), `stopServer` and `reloadResources`.
* Mojang mappings everywhere. 1.21.x is obfuscated (`fabric-loom`, `modImplementation`);
  26.x is unobfuscated (`net.fabricmc.fabric-loom`, `implementation`).
* Config: YAML (SnakeYAML, shaded into the mod jar) in `config/<Mod>/`, seeded from templates
  in `autogen/<Mod>/` bundled at `/autogen/*`; existing files are never overwritten. Reload
  re-reads and **keeps the previous values if a file is invalid**.
* Commands: `/hungerbridge` + alias `/hb`. Platforms only parse Brigadier arguments; a common
  `CommonCommandHandler` returns `BridgeMessage` lines that each loader renders.
* Logging: a `Logger` interface; on Fabric the logger name is embedded as `[HungerBridge] msg`.
  `debug: true` in `config.yaml` enables extra diagnostics.
* `version.yaml` (`run`, `version`, `description`) drives the version and the release workflow.
  Jars are `HungerBridge-<loader>-<mc>-<version>.jar`.

### HungerCore (webhooks and authentication)

* `hungercore.webhook.WebhookClient.send(event, **ctx)` POSTs JSON `{"event": event, **ctx}`
  with header `x-webhook-token: <token>`.
* `WebhookServer` rejects a wrong token with 401, lowercases `event`, calls the endpoint
  handler and then the handler registered for that event name.
* **This is the authentication scheme to reuse.** The mod's Java webhook client sends the
  same body shape and header, so HungerNet Bot (which uses `WebhookServer`) accepts it unchanged.

### HungerNet Bot (integration point)

* `config.yaml` (MapRes `ApplicationConfig`): an optional integration is either `false` or a
  mapping, see `calagoapi: false | {panel-url, panel-api-key}` and its validation in
  `settings.py`. Keys are kebab-case.
* `server.yaml`: per-server routing ids, e.g. `oxide-id`. Webhook events carry `oxide_id`;
  `webhooks.py` resolves the configured server and posts `brandedEmbed(...)` to channels stored
  per guild in `guild_server_oxide_channels`, configured with `/<bot-id> oxide channel|clear`.
* One shared FastAPI app: HungerCore events at `/webhook` (token `webhook-secrets.hungercore`),
  GitHub at `/github/webhook`.
* Embeds: `brandedEmbed(title, fields, description, color)`; MapRes `:emoji:` tokens; footer
  `HungerNet · Automated system`. Code style: single quotes, camelCase functions, pytest tests
  with `SimpleNamespace` fakes and FastAPI `TestClient`.

### Feast-and-Famine (target)

* At plan time the repository had no commits and `config_generator.py` was not available. The
  generator has since been adapted to emit the schema-v1 contract below; see the status log.

---

## 2. Assumptions

| # | Assumption | Why / consequence |
|---|---|---|
| A1 | **The `generated_config.json` schema is defined here** (§5), and `config_generator.py` now emits it. The mod ships an example file in `docs/`, not a seeded runtime file. | The mod must not invent balancing. Without a generated `generated_config.json` the scheduler stays inactive (manual commands still work) and a warning is logged. |
| A2 | "1.26.1.2, 1.26.2, 1.26.3" are Minecraft **26.1.2, 26.2, 26.3** (the post-1.21 version scheme HungerBridge already targets). | Matches HungerBridge's targets and the Loom cache. |
| A3 | "Stonecutter structure" means HungerBridge's `HB_TARGET` multi-project layout (§1). The selector is `FAF_TARGET`. | HungerBridge contains no Stonecutter plugin. |
| A4 | The runtime customization file is `config/FeastAndFamine/config.yaml` (`.yaml`, not `.yml`). | Every YAML file in the ecosystem uses `.yaml` (HungerBridge, HungerNet Bot, `version.yaml`). Consistency over the spec's spelling. |
| A5 | Progression runs on **active server time** (server ticks, 20 per second), not wall-clock time. | Downtime neither triggers a burst of catch-up rolls nor skips rolls; a restart resumes the exact tick count. Lag slows progression like it slows the rest of the game. A server paused while empty (1.21.2+ `pause-when-empty-seconds`) pauses progression. |
| A6 | Admin transitions (`/faf state set`) are **restricted to the valid transition graph**. `/faf state advance` moves one step along the escalation path (Plenty→Balance→Famine I→II→III→Blight). | The spec says no other transitions may occur. |
| A7 | Permissions use vanilla operator levels configured per command in `config.yaml`. The console is always allowed. | HungerBridge has no permission dependency and uses Fabric Loader only; adding fabric-permissions-api would add a dependency HungerBridge avoids. |
| A8 | Webhook delivery is at-least-once, best-effort (retries in memory, not persisted across restarts). Each event has a unique `event_id` for de-duplication. | Webhooks are notifications; the authoritative state is the persisted world state. |
| A9 | Gameplay effects are global (one world state) and apply to every player in every dimension. | Spec: one active state for the whole server. |
| A10 | In HungerNet Bot, Feast and Famine events reuse the shared `/webhook` endpoint and `webhook-secrets.hungercore` token; servers are matched by a new optional `faf-id` in `server.yaml`, mirroring `oxide-id`. | Follows existing bot conventions exactly; no new endpoint or secret. |
| A11 | The bot integration is enabled with `feast-and-famine:` in `config.yaml` (`false`, or a mapping with `enabled:`), mirroring `calagoapi: false`. | Bot convention for optional integrations; the spec allows the structure to follow bot conventions. |

---

## 3. Architecture

```
            generated_config.json (balancing, machine-generated)      config.yaml (customization)
                          │                                                 │
                          ▼                                                 ▼
 ┌──────────────── common (pure Java 21, unit tested) ─────────────────────────────────────┐
 │ WorldState (enum + legal transition graph)                                               │
 │ GeneratedConfig (parse + validate)   FafConfig (parse + validate, seeded from autogen)   │
 │ RollScheduler (tick-based timer, deterministic per-roll RNG, at most one roll per tick)  │
 │ StateStore (atomic JSON persistence in <world>/feastandfamine/state.json)                │
 │ WorldStateEngine (owns state; transitions; save; listeners)                              │
 │ WebhookPublisher (async HttpClient, x-webhook-token, retries)                            │
 │ FafCommandHandler (+ FafMessage)                                                         │
 └──────────────────────────────────────────────────────────────────────────────────────────┘
                          │ listeners (transition, tick)
                          ▼
 ┌──────────────── fabric (shared glue) ──────────────────┐    ┌── compat/<era> ───────────┐
 │ FeastAndFamineFabric (lifecycle, tick → engine)        │───►│ FabricCompat: identifiers,│
 │ MinecraftServerMixin, PlayerListMixin (join)           │    │ permission check, bossbar │
 │ FoodDataMixin (exhaustion, nutrition, saturation, regen)│   │ constructor, mob effects, │
 │ PlayerDisplay (chat, actionbar, title, subtitle,       │    │ heal() mixin target       │
 │   bossbar, sound)  EffectApplier (potion effects,      │    └───────────────────────────┘
 │   passive hunger drain)  FabricCommandRegistrar        │
 └────────────────────────────────────────────────────────┘
                          │ POST /webhook  {"event": "faf_state_changed", ...}
                          │ header x-webhook-token (HungerCore scheme)
                          ▼
 HungerNet Bot: hungercore WebhookServer → feastandfamine.py handlers (registered only when
 enabled) → faf-id → server.yaml entry → guild_server_faf_channels → brandedEmbed per state
```

Threading: the engine is only touched on the server thread (ticks, commands, joins, reload).
Webhooks are serialized to JSON on the server thread and sent from a single daemon executor.

---

## 4. World-state rules (hard-coded game rules, not balancing)

States: `plenty`, `balance`, `famine_1`, `famine_2`, `famine_3`, `blight`.
Famine stage: 0 for Plenty/Balance, 1–3 for Famine I–III, 4 for Blight.

Valid transitions (anything else is rejected everywhere, including generated data):

```
balance  → plenty, famine_1          famine_2 → balance, famine_3
plenty   → balance                   famine_3 → balance, blight
famine_1 → balance, famine_2         blight   → balance
```

---

## 5. `generated_config.json` contract (A1)

```json
{
  "schema_version": 1,
  "generator": { "name": "config_generator.py", "version": "3.0.0", "generated_at": "..." },
  "scheduler": { "roll_interval_seconds": 1800, "initial_state": "balance" },
  "states": {
    "balance": {
      "progression": [
        { "from_roll": 0, "transitions": { "plenty": 0.05, "famine_1": 0.10 } },
        { "from_roll": 6, "transitions": { "plenty": 0.05, "famine_1": 0.25 } }
      ]
    }
  }
}
```

* Each roll, the engine looks up the progression step with the greatest `from_roll` ≤
  `rolls_in_state` (completed rolls in the current state). That is the escalation and
  progression data. It draws one number and walks the targets in canonical state order. The
  remaining probability means stay. **The mod only looks values up; it never computes or
  normalizes probabilities.**
* Validation (the whole file is rejected on any error): `schema_version` 1; interval > 0;
  every target is a valid transition; each probability in [0, 1]; the sum per step ≤ 1;
  `from_roll` ≥ 0 and strictly increasing. Unknown keys are ignored (forward compatibility).
* A state without an entry never leaves by roll (logged as a warning).

---

## 6. Persistence and scheduler

`<world>/feastandfamine/state.json`, written atomically (temp file + `ATOMIC_MOVE`, previous
file kept as `state.json.bak`):

`format, state, famine_stage, previous_state, rng_seed, roll_index, rolls_in_state,
ticks_since_last_roll, total_active_ticks, state_entered_at, state_entered_tick,
last_roll_at, last_transition_cause, updated_at`.

Guarantees:

* **No double processing.** The outcome of roll *n* is a pure function of
  (`rng_seed`, `roll_index`, state, `rolls_in_state`, generated data). `roll_index`
  advances in the same atomic write as the state. If the server dies after a roll and before
  the write, the same roll replays with the same result.
* **No skipping.** Time only accumulates while ticking. At most one roll happens per tick, and
  the timer resets to 0 after each roll. So an interval shortened by reload fires one roll at
  once (if the timer has already passed it), never a burst. *(Changed during implementation: the
  first design clamped the remainder; the reset is simpler and has no burst case.)*
* **No loss.** Saves happen after every roll and transition, every `persistence.autosave-seconds`,
  and on stop. A crash loses at most the timer progress since the last autosave, never a roll or
  a transition. A corrupt `state.json` falls back to `.bak`, and the corrupt primary is moved
  aside as `state.json.corrupt-<ms>` so the next save cannot copy it over the good `.bak`. If
  both are unreadable, the primary is moved aside the same way and the engine starts fresh,
  logging an error. The unreadable `.bak` is replaced by later saves. *(Corrected: an earlier draft said the engine would refuse to overwrite the
  files; moving the file aside keeps it for inspection and still lets the server run.)*
* Manual transitions reset `rolls_in_state` but keep the roll timer running.

---

## 7. Implementation phases

1. **Scaffold** the mod: Gradle (`FAF_TARGET`), wrapper, `version.yaml`, five version projects,
   compat eras `mc1_21_1`, `mc1_21_11`, `mc26`.
2. **common**: state model, both config parsers, scheduler, store, engine, webhooks, commands,
   tests.
3. **fabric**: lifecycle, mixins, display, effects, commands, per-era compat.
4. **Docs**: README, BUILDING, CHANGELOG, generated config schema and example, CI workflow.
5. **HungerNet Bot**: config parsing, `faf-id`, DB table, `/<bot-id> faf channel|clear`,
   webhook handlers and embeds, tests, README.
6. **Validate**: `:common:test`; build all five Fabric targets; bot `pytest`; an end-to-end
   test in which the Java webhook client posts to the bot's real FastAPI app.

## 8. Risks

| Risk | Mitigation |
|---|---|
| Generator output drifts from the runtime schema | `config_generator.py` validates output before writing, and CI parses a generated sample with the Java runtime parser. |
| Mixin targets differ per version | Signatures checked with `javap` against all five versions; version-specific targets are compat constants; `defaultRequire: 1` makes a mismatch fail at startup, not silently. **Resolved:** all five boot on a real server with every mixin applied. |
| No JDK 21 installed locally (only the JDK 25 bundled with VS Code) | **Resolved:** a portable Temurin 21 in the session scratchpad built and booted the 1.21.x targets. |
| Repos live in OneDrive (HungerBridge's BUILDING.md warns it locks `build/`) | **Occurred:** OneDrive and the VS Code Java language server locked `build/`. Final builds ran from a copy outside OneDrive; documented in BUILDING.md. |
| No in-game test with a real client | **Mostly resolved:** `ci/boot_test.py` boots real dedicated servers. Player-facing output (titles, boss bar, sounds, join messages, potion effects, passive drain) still needs a client to see; see §12. |
| A webhook endpoint is down | Async delivery with bounded retries; never blocks the server thread; failures are logged. |

## 9. Repository patterns being followed

Only-Loader Fabric with lifecycle mixins; `FabricCompat` seams; `autogen/` templates seeded at
first start; reload keeps the last good config; `CommandConstants.ROOT/ALIAS`; message-model
command output (`FafMessage` ≈ `BridgeMessage`); `version.yaml` versioning and jar naming;
SnakeYAML shaded, Gson from Minecraft. In the bot: MapRes config classes, false-or-mapping
optional integration, `oxide-id`-style routing, `brandedEmbed`, and per-server subgroup commands.

## 10. Non-goals

No balancing, probability generation or normalization; no economy, quests, achievements,
dashboards or extra APIs; no Forge/NeoForge/Paper/Spigot/Bukkit/Velocity/Sponge.

## 11. Validation plan

| Requirement | How |
|---|---|
| State transitions | `WorldStateTest`, `WorldStateEngineTest` (legal or illegal, set/advance, listeners) |
| Persistence | `StateStoreTest` (round trip, atomic write, `.bak` fallback, corrupt file) |
| Scheduler recovery | `RollSchedulerTest` (restart mid-interval, replay determinism, no burst, crash between roll and save) |
| Config loading / reload | `FafConfigTest`, `GeneratedConfigTest`, engine reload keeps the previous config on error |
| Webhook generation | `WebhookPublisherTest` (payload, header, retry) against a local `HttpServer` |
| Webhook consumption | Bot `test_feastandfamine.py` via FastAPI `TestClient`, plus a cross-language run: the Java publisher posts to the bot's real app over HTTP |
| Builds | `:common:test` + five `FAF_TARGET` builds; bot `pytest` |
| Runtime (added) | `ci/boot_test.py` on a real Fabric dedicated server per target: mixins, commands, graph, effects hooks, reload, live rolls, webhook → bot embed, restart resume |

## 12. Status log

* Plan written after inspection; implementation followed.
* `common` implemented: 51 JUnit tests, all passing.
* Fabric implemented for three compat eras; all five targets build.
  * Loom remaps the mixin annotation targets to intermediary names inside the 1.21.x jars
    (e.g. `method_3813`, `class_1657;method_6025(F)V`), so no refmap is needed.
  * 26.x keeps Mojang names.
* HungerNet Bot integration implemented: 21 new tests. The full suite has 68 passed and 1
  failed. The failure, `test_posts.py::testResolvesBotEmojisInMarkdownAndYaml` (MapRes
  `MissingKeyError 'gear'`), was failing before any change.
* Cross-language check: Java `WebhookPublisher` → the bot's real FastAPI app → embed. Passed.
  * uvicorn logged "Unsupported upgrade request", because Java's `HttpClient` offers h2c by
    default. The client is now pinned to HTTP/1.1, and the warning is gone.
* Real-server boot test (`ci/boot_test.py`; Fabric Loader 0.20.1 as served by Fabric meta):
  **all checks passed on 1.21.1, 1.21.11, 26.1.2, 26.2 and 26.3.**
  * On 26.x, `FoodData` measured nutrition 10+4 → 14/15/14 and exhaustion 1.0 → 1.0/0.8/1.2
    in Balance/Plenty/Famine I, matching the template's multipliers.
  * Each run made 8 rolls in about 300 ticks at a 40-tick interval, including one immediate
    roll on reload. Restart resumed the same state, roll index and timer.
* Not verified (needs a player client): titles, subtitles, actionbar, boss bar rendering,
  sounds, join messages, potion effects, passive drain, and the regeneration hook
  (`FoodData.tick` heal `@ModifyArg`). These are compiled and applied (their mixin target
  resolved at boot) but not observed.
* Docs written: README, BUILDING, CHANGELOG, `docs/generated-config.md`, and a Feast and Famine
  section in the bot README.
  * The bot's own PLAN.md (its rewrite plan) was left unchanged. The bot integration is planned
    and recorded here.
* Pre-push updates: added `.github/workflows/build-and-test.yml` for generator tests, common tests,
  all five builds and real-server boots; added GPL-3.0-only metadata to each Fabric target.
* `config_generator.py` uses direct exact-profile evaluation, three seeded differential-evolution
  restarts, stagnation stopping, bounded local polishing, and a reusable process pool. It reports
  target deltas and approximate Monte Carlo intervals. A full default run took 114.23 seconds on
  two workers in this environment; Java parser integration remains for JDK-enabled CI.
* No commits were made.
