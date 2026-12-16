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
  webhook/     WebhookPayloads (schema 3), WebhookPublisher (async, x-webhook-token, retries)
  command/     FafCommandHandler: /faf output as FafMessage lines
  display/     DisplayText (placeholders, & colours), MessagePicker (random, no repeats)
fabric/src/main/java             Fabric mod: lifecycle/food/join mixins, PlayerDisplay,
                                 EffectApplier, GameplayModifiers, Brigadier registration
fabric/compat/mc1_21_1|mc1_21_11|mc26/java
                                 per-era seam (FabricCompat) for API differences
fabric/versions/<mc>-fabric/     per-version build (Loom) + fabric.mod.json
autogen/FeastAndFamine/          the shipped config folder: bundled into the jar, copied file
                                 by file only when missing; the generator writes into it
generator/                       the balancing generator (Python): Generate and Analyze modes
ci/                              boot_test.py (real servers) and its helpers
.github/workflows/               build-and-test.yml: tests, 5 builds, 5 boot tests, release
```

There are five targets, `1.21.1`, `1.21.11`, `26.1.2`, `26.2` and `26.3`, all Fabric. Jars are
named `FeastAndFamine-fabric-<minecraft>-<version>.jar`, with the version from `version.yaml`.

Here is what differs between the eras, and how `FabricCompat` handles it:

| Era | Targets | Differences handled |
|---|---|---|
| `mc1_21_1` | 1.21.1 | `ResourceLocation`, `hasPermission(int)`, `Player.heal` in `FoodData.tick` |
| `mc1_21_11` | 1.21.11 | `Identifier`, `PermissionSet`, `ServerPlayer.heal` |
| `mc26` | 26.1.2, 26.2, 26.3 | as 1.21.11, plus `ServerBossEvent(UUID, …)`; Minecraft is not obfuscated |

## Requirements

* JDK 25 to run Gradle (wrapper 9.7.0) and to compile the 26.x targets.
* JDK 21 for `common` and the 1.21.x targets. Gradle must find both JDKs: either in standard
  locations or with `-Porg.gradle.java.installations.paths=<jdk21>,<jdk25>`.
* Keep the checkout **out of OneDrive**, or build from a copy. OneDrive and an IDE's Java
  language server lock files in `build/`, so Gradle fails with "Unable to delete directory".
* Python 3.10+ for the generator and the boot test. The generator installs its one dependency,
  `ruamel.yaml`, into `generator/.packages/` on first run.

## Selecting a target

Gradle configures one Minecraft target per run, because Loom is heavy. Pick it with
`FAF_TARGET=<mc>-fabric`. Without it, only `:common` is configured. Always build the target's
own task: a bare `build` also tries to compile the shared `fabric` sources on their own, and
fails.

```bash
./gradlew :common:test                                                 # unit tests

FAF_TARGET=26.3-fabric    ./gradlew :fabric:versions:26.3-fabric:build      # → fabric/versions/26.3-fabric/build/libs/
FAF_TARGET=1.21.1-fabric  ./gradlew :fabric:versions:1.21.1-fabric:build
```

On Windows PowerShell, use `$env:FAF_TARGET="26.3-fabric"; .\gradlew.bat ...`.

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
* atomic persistence with `.bak` fallback, corrupt-file handling, 2.0-dev.1 saves carried over
  and 1.x saves set aside;
* per-player settings;
* command permissions and output, including what players are never shown;
* webhook payloads, the auth header and retries against a local HTTP server.

To send one real state, tier and warning webhook to any receiver:

```bash
./gradlew :common:sendTestWebhook -Pfaf.url=http://127.0.0.1:8000/webhook -Pfaf.token=<secret> -Pfaf.id=smp
```

### Generator

```bash
cd generator && python -m unittest discover -s tests
```

The tests check:

* the duration and chance grammar;
* the exact model against a seeded simulation;
* that the targets are met and state memory holds (later evaluations are likelier to change);
* that `balancing.yaml` is written whole, a second run is a no-op, and the shipped file is what
  Generate writes;
* hand-edited balancing, retired targets, infeasible targets and bad inputs. In VS Code, the "Generator: Tests" Run configuration does
the same.

## Runtime validation

`ci/boot_test.py` downloads a real Fabric dedicated server, installs the jar and a small
test-only helper mod, and boots it twice. On the real console it checks:

* a fresh start in Balance, `tier_1`, with all mixins applied. The helper force-loads
  `FoodData`, and `defaultRequire: 1` makes a bad injection target fail right there;
* the shipped config folder loads without warnings;
* `/faf state query`, and `state set <state> [tier]` (by id and by number). It also checks an
  off-graph set and that famines refuse a tier;
* `state next query` decides nothing; `state next set` warns first and changes after the delay;
  `state next roll` and `state next clear`; `state advance` is gone;
* `/faf settings`, `info`, `debug`, `debug evaluate` and `debug webhook`;
* on 26.x, `FoodData` nutrition and exhaustion follow each state's multipliers;
* an invalid `settings.yaml` is refused by `/faf reload`, and a valid reload applies new timing
  (`balancing.yaml` with 1s evaluations);
* evaluations happen on real server ticks, and `state.json` stores no future outcome;
* with `--receiver-python`, HungerNet Bot's real webhook app receives the state, tier and
  warning webhooks, builds the embeds (the warning does not reveal the destination) and stores
  the world. This uses `ci/bot_receiver.py`, which turns on the bot's tier and warning posts
  (off by default) and needs the bot installed in that Python;
* a restart resumes the exact saved state, its memory (evaluations held) and its age (and so the
  tier).

Build the helper once with a JDK 21 (it needs only the Fabric Loader jar):

```bash
javac --release 21 -cp <fabric-loader-0.19.x.jar> -d ci/boottest-mod/out ci/boottest-mod/src/fafboottest/BootTest.java
cp ci/boottest-mod/src/fabric.mod.json ci/boottest-mod/out/
jar --create --file ci/boottest-mod/faf-boottest.jar -C ci/boottest-mod/out .
```

Run it for a target:

```bash
python ci/boot_test.py --minecraft 26.3 --functional \
    --jar fabric/versions/26.3-fabric/build/libs/FeastAndFamine-fabric-26.3-2.0-dev.3.jar \
    --helper ci/boottest-mod/faf-boottest.jar --java /path/to/jdk25/bin/java \
    --workdir boot-server --config autogen/FeastAndFamine \
    [--receiver-python ../HungerBot/Bot/.venv/bin/python --receiver ci/bot_receiver.py]
```

For 1.21.x, use a JDK 21 and `--fooddata net.minecraft.class_1702`, and omit `--functional`.
The game is obfuscated at runtime there, so the helper only checks that the mixin applies.

The test accepts the Minecraft EULA in its throwaway server folder. It runs offline-mode,
bound to 127.0.0.1, on port 25599. The receiver uses port 18765 and exits after its three
embeds, so later deliveries in the same run fail by design.

## Versioning

`version.yaml` holds the version (`version: "2.0-dev.3"`), a `run` flag and a release
description, as in HungerBridge.

`.github/workflows/build-and-test.yml` runs on every push to `main` and on pull requests:

* the generator tests and `:common:test`;
* a build of all five jars;
* a boot test of each jar on a real server (`ci/boot_test.py --config autogen/FeastAndFamine`).

If everything passes on a push and `run: true`, it publishes a GitHub release `v<version>` with
the five jars and the description. Set `run: false` to push without releasing, and bump the version
for each new release: the tag and release are named after it.
