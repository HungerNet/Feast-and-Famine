# Building and validating Feast and Famine

## Layout

```
common/                          loader-independent core (Java 21) + JUnit tests
  config/      ConfigLoader (the config folder), FafConfig, Balancing (balancing.yaml),
               StateDefinition (states/<state>.yaml), Tier, Timing, Settings, WebhookSettings,
               Units (durations, chances), YamlNode
  engine/      WorldEngine (ticks, evaluations, tiers, pending changes, warnings, reload),
               Evaluator, StateChange / TierChange / TransitionWarning events, EngineListener
  state/       WorldState: the six states and which states each can become
  persistence/ PersistedState, StateStore, AtomicJsonFile (atomic write + .bak)
  player/      PlayerSettings (players.json): per-player /faf settings
  webhook/     WebhookPayloads (schema 3), WebhookPublisher (async, one queue per URL, retries)
  link/        LinkSnapshot (what the website gets), LinkPublisher (sends it), LinkToken
  command/     FafCommandHandler: /faf output as FafMessage lines
  display/     DisplayText (placeholders, & colours), MessagePicker (random, no repeats),
               WorldDisplay (who sees which message and boss bar), Announcement, BossbarView
  balance/     BalanceSolver (targets to chances), WorldForecast (long-run averages for /faf balance)
  gameplay/    GameplayModifiers (food multipliers), WorldEffects (drain, potion effects)
  hardship/    Hardship (coordinator), ChampionPlan, ChampionBrain, Ability / Abilities, Roster, SpawnDirector,
               LootDirector, WeaponAnvil, Stormcaller, FarmDamping, Surges, BountyBoard, NightSky.
               HardshipPlatform, MobBody, Foe and Stormcaller.Storm are what each loader implements
  runtime/     FafRuntime: all of the above on a running server; each loader creates one
fabric/src/main/java             shared Fabric sources: lifecycle/food/join mixins, FabricDisplay,
                                 FabricEffects, Brigadier registration, FabricHardship (spawns, damage, loot, anvil)
fabric/mc1_21_1|mc1_21_11|mc26|mc26_4/
                                 one Fabric runtime per Minecraft era: build script,
                                 fabric.mod.json, FabricCompat (the version seam), extra mixins
fabric/fabric.mod.json           the root Fabric mod: no code, nests the runtimes
fabric/variant.gradle            what the runtimes' build scripts share
paper/                           Paper / Purpur / Folia plugin; scheduler/ hides Folia's threads
autogen/FeastAndFamine/          the shipped config folder: bundled into the jar, copied file
                                 by file only when missing
ci/                              boot_test.py and hardship_test.py (real servers) and their helpers
.github/workflows/               build-and-test.yml: tests, one build, boot tests, release
```

The build makes one jar, `FeastAndFamine-<version>.jar`, with the version from `version.yaml`.

## How one jar serves every loader and version

The layout is HungerBridge's. The root task `universalJar` (part of `build`) assembles:

* **At the top level:** `common`, SnakeYAML, the Paper plugin's classes and `plugin.yml`.
  Paper, Purpur and Folia load these and never look at the Fabric files. The plugin is compiled
  once, against the *oldest* supported Paper API, because newer servers stay compatible with older
  API and not the reverse. The manifest's `paperweight-mappings-namespace: mojang` stops Paper from
  remapping the jar.
* **`fabric.mod.json` and `META-INF/jars/`:** the root Fabric mod has no code. It nests one runtime
  per Minecraft era. Each runtime `provides` `feastandfamine_runtime` and accepts its own
  range of Minecraft versions; the root mod depends on `feastandfamine_runtime`, so Fabric
  Loader loads exactly the runtime that fits, and refuses to start on an unsupported version.
* All bytecode is Java 21, so Minecraft 1.21.x can read it. The 26.x runtimes are compiled with a
  JDK 25, which is needed to read Minecraft's own classes.

| Fabric runtime | Minecraft | Compiled against | Differences handled by `FabricCompat` |
|---|---|---|---|
| `mc1_21_1` | 1.21.1 | 1.21.1 | `ResourceLocation`, `hasPermission(int)`, `Player.heal` in `FoodData.tick` |
| `mc1_21_11` | 1.21.11 | 1.21.11 | `Identifier`, `PermissionSet`, `ServerPlayer.heal` |
| `mc26` | 26.1.2 – 26.3 | 26.1.2 | as 1.21.11, plus `ServerBossEvent(UUID, …)`; `PlayerTeam.setColor` changed in 26.2; Minecraft is not obfuscated |
| `mc26_4` | 26.4.x | 26.4 | commands can only be added while Minecraft builds its tree (`CommandsMixin`); Minecraft's own argument, suggestion and permission types; `healNaturally` |

On Paper, `PlatformScheduler` decides where code runs. On Paper and Purpur that is the main thread.
On Folia, the world state belongs to the global region and everything that touches a player runs in
that player's region.

### Adding a Minecraft version

1. Add it to `feastandfamine.minecraftVersions` (`gradle.properties`) and to the `boot` matrix in
   the workflow.
2. **Paper**: nothing, as long as the Paper API stays compatible (the boot test checks).
   `api-version` stays the oldest supported version.
3. **Fabric**, if the newest runtime still works: widen the `minecraft` range in
   `fabric/<runtime>/src/main/resources/fabric.mod.json`. The root mod picks it up.
4. **Fabric**, if compiled code or a mixin target changed: copy the newest runtime to
   `fabric/<new>` with its own Minecraft version, `FabricCompat` and a range that does not
   overlap, and `include` it in `settings.gradle.kts`. The root jar nests it automatically.
5. Run the boot tests with a player. A broken mixin or a changed packet only shows at runtime.

## Requirements

* JDK 25 to run Gradle (wrapper 9.9.0; Loom needs it) and to compile the 26.x runtimes.
* JDK 21 for `common`, `paper` and the 1.21.x runtimes. Gradle must find both JDKs: either in standard
  locations or with `-Porg.gradle.java.installations.paths=<jdk21>,<jdk25>`.
* Keep the checkout **out of OneDrive**, or build from a copy. OneDrive and an IDE's Java
  language server lock files in `build/`, so Gradle fails with "Unable to delete directory".
* Python 3.10+ for the boot test (standard library only).

## Building

```bash
./gradlew build                                 # tests + build/libs/FeastAndFamine-<version>.jar
./gradlew :common:test -Pfaf.commonOnly         # unit tests only, without downloading Minecraft
```

`build/libs/target.json` lists the loaders and game versions of the jar.

## Tests

`:common:test` covers:

* durations, chances and the evaluation timing distribution;
* the config folder: every file, error paths with file and key, all-or-nothing reload, and the
  shipped templates (valid, and their messages never expose numbers or machine terms);
* the engine: evaluations decided only when they happen, the chance rising with evaluations
  held, tiers following age (from `balancing.yaml`) only for Balance and Plenty, a tier change
  never announced during a pending change or repeated after a restart, warning → delay →
  change, pending changes across restarts, every `/faf state next` path, and no future outcome
  in `state.json`;
* the balancing maths: 30 target sets give exactly what the Python generator of 1.0-dev.8 gave
  (`balancing-golden.json`), and the averages match a simulation of the engine's own rule;
* atomic persistence with `.bak` fallback, corrupt-file handling, 1.0-dev.4 saves carried over
  and saves of 1.0-dev.3 and older set aside;
* per-player settings;
* command permissions, tab completion and output, including what players are never shown;
* the whole runtime on a fake server: who is sent which message, boss bar, effects, food multipliers;
* webhook payloads, the auth header, retries and an endpoint that hangs, against a local HTTP server.

To send one real state, tier and warning webhook to any receiver:

```bash
./gradlew :common:sendTestWebhook -Pfaf.url=http://127.0.0.1:8000/webhook -Pfaf.token=<secret> -Pfaf.id=smp
```

## Runtime validation

`ci/boot_test.py --loader fabric|paper|purpur|folia` downloads a real server, installs the jar (and
on Fabric a small test-only helper mod) and boots it twice. On the real console it checks:

* a fresh start in Balance, `tier_1`. On Fabric, all mixins are applied: the helper force-loads
  `FoodData`, and `defaultRequire: 1` makes a bad injection target fail right there;
* the shipped config folder loads without warnings;
* `/faf state query`, and `state set <state> [tier]` (by id and by number). It also checks an
  off-graph set and that famines refuse a tier;
* `state next query` decides nothing; `state next set` warns first and changes after the delay;
  `state next roll` and `state next clear`; `state advance` is gone;
* `/faf settings`, `info`, `debug`, `debug evaluate` and `debug webhook`;
* a command block can use `/faf state set` (level 2) but not `/faf reload` (level 3), and `/faf` still
  works after `/reload` (neither exists on Folia);
* on Fabric 26.x, `FoodData` nutrition and exhaustion follow each state's multipliers;
* an invalid `settings.yaml` is refused by `/faf reload`, and a valid reload applies new timing
  (`balancing.yaml` with 1s evaluations);
* evaluations happen on real server ticks, and `state.json` stores no future outcome;
* with `--receiver-python`, HungerNet Bot's real webhook app receives the state, tier and
  warning webhooks, builds the embeds (the warning does not reveal the destination) and stores
  the world. This uses `ci/bot_receiver.py`, which turns on the bot's tier and warning posts
  (off by default) and needs the bot installed in that Python;
* a restart resumes the exact saved state, its memory (evaluations held) and its age (and so the
  tier);
* **with a real player online** (`ci/test_client.py`, a minimal client that takes the packet ids from
  Mojang's own data generator): the join message, chat, title, subtitle, action bar and sound of an
  arrival; the boss bar, also after a reconnect; `/faf settings` and tab completion; potion effects
  starting and ending with their state; what a loaf of bread restores in Balance and in a famine;
  and that `regeneration-multiplier: 0` stops healing without costing hunger.

Build the helper (Fabric only) once with a JDK 21 (it needs only the Fabric Loader jar):

```bash
javac --release 21 -cp <fabric-loader-0.19.x.jar> -d ci/boottest-mod/out ci/boottest-mod/src/fafboottest/BootTest.java
cp ci/boottest-mod/src/fabric.mod.json ci/boottest-mod/out/
jar --create --file ci/boottest-mod/faf-boottest.jar -C ci/boottest-mod/out .
```

Run it for a server:

```bash
python ci/boot_test.py --loader paper --minecraft 26.4.1 --jar build/libs/FeastAndFamine-<version>.jar \
    --java /path/to/jdk25/bin/java --workdir boot-server --config autogen/FeastAndFamine

python ci/boot_test.py --loader fabric --minecraft 26.4.1 --functional \
    --jar build/libs/FeastAndFamine-<version>.jar \
    --helper ci/boottest-mod/faf-boottest.jar --java /path/to/jdk25/bin/java \
    --workdir boot-server --config autogen/FeastAndFamine \
    [--receiver-python ../HungerBot/Bot/.venv/bin/python --receiver ci/bot_receiver.py]
```

For 1.21.x, use a JDK 21. On Fabric, also pass `--fooddata net.minecraft.class_1702` and omit
`--functional`. The game is obfuscated at runtime there, so the helper only checks that the mixin applies.

`ci/hardship_test.py` takes the same `--loader`, `--minecraft`, `--jar`, `--java`, `--workdir` and `--config` and needs no
helper mod. With a real player it checks the champion of a Blight (set, query, roll, warning, arrival, color, totem,
damage limit, loot), midnight and morning, Blighted Creatures, surges, unique weapons, golden apples, spawners, a champion
that is only a file, and a restart while a champion is there. Folia lacks `/data`, `/team` and `/damage`, so less is
checked there. Not covered by any test: anvils, and how the fights feel.

Both tests accept the Minecraft EULA in their throwaway server folders. They run offline-mode,
bound to 127.0.0.1, on ports 25599 and 25598 (`--port` changes it). The receiver uses port 18765 and exits after its three
embeds, so later deliveries in the same run fail by design.

## Versioning

`version.yaml` holds the version (`version: 1.0-dev.11`), a `run` flag and a release
description, as in HungerBridge.

`.github/workflows/build-and-test.yml` runs on every push to `main` and on pull requests:

* `:common:test`;
* one build of the universal jar;
* a boot test and a hardship test of that jar on every server and version in the table in the README.

If everything passes on `main` and `run: true`, it publishes a GitHub release `v<version>` with
the jar and the description. A version that is already released is never replaced, so bump the
version for each new release: the tag and release are named after it.
