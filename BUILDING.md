# Building and validating Feast and Famine

## Layout

```
common/                          loader-independent core (Java 21) + JUnit tests
  state/       WorldState: core states and configurable famine-stage transitions
  config/      FafConfig (settings.yaml, states.yaml, webhooks.yaml), GeneratedConfig (generated_config.json)
  scheduler/   RollScheduler: deterministic per-roll draw and table lookup
  persistence/ PersistedState, StateStore (atomic state.json + .bak)
  engine/      WorldStateEngine: ticks, rolls, transitions, reload, listeners
  webhook/     WebhookPayloads, WebhookPublisher (async, x-webhook-token, retries)
  command/     FafCommandHandler: /faf output as FafMessage lines
  display/     DisplayText: placeholders and & colour codes
fabric/src/main/java             Fabric mod: lifecycle/food/join mixins, PlayerDisplay,
                                 EffectApplier, GameplayModifiers, Brigadier registration
fabric/compat/mc1_21_1|mc1_21_11|mc26/java
                                 per-era seam (FabricCompat) for API differences
fabric/versions/<mc>-fabric/     per-version build (Loom) + fabric.mod.json
autogen/FeastAndFamine/          split YAML templates, bundled into the jar, copied only when missing
docs/                            generated_config.json contract and example
ci/                              boot_test.py (real servers) and its helpers
```

The targets are `1.21.1`, `1.21.11`, `26.1.2`, `26.2` and `26.3`, all Fabric (5 jars). Jars are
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
* Keep the checkout **out of OneDrive**, or build from a copy. OneDrive, and an IDE's Java
  language server, lock files in `build/`, so Gradle fails with "Unable to delete directory".

## Selecting a target

Gradle configures one Minecraft target per run (Loom is heavy). Pick it with
`FAF_TARGET=<mc>-fabric`. Without it, only `:common` is configured.

```bash
./gradlew :common:test                                                 # unit tests

FAF_TARGET=26.3-fabric    ./gradlew :fabric:versions:26.3-fabric:build      # → fabric/versions/26.3-fabric/build/libs/
FAF_TARGET=1.21.1-fabric  ./gradlew :fabric:versions:1.21.1-fabric:build
```

On Windows PowerShell, use `$env:FAF_TARGET="26.3-fabric"; .\gradlew.bat ...`.

## Tests

`:common:test` covers:
* the transition graph and configured famine-stage limits;
* split YAML and schema-v2 balancing parsing, including shipped templates and the docs example;
* the deterministic scheduler: draw distribution, no bursts, crash replay;
* atomic persistence with `.bak` fallback and corrupt-file handling;
* engine restart, resume and all-or-nothing reload;
* webhook payloads, the auth header and retries against a local HTTP server;
* command permissions and output.

To send one real `faf_state_changed` webhook to any receiver:

```bash
./gradlew :common:sendTestWebhook -Pfaf.url=http://127.0.0.1:8000/webhook -Pfaf.token=<secret> -Pfaf.id=smp
```

## Runtime validation

`ci/boot_test.py` downloads a real Fabric dedicated server, installs the jar and a small
test-only helper mod, and boots it. On the real console it then checks:

* a fresh start in the generated `initial_state`, with all mixins applied. The helper force-loads
  `FoodData`, and `defaultRequire: 1` makes a bad injection target fail right there;
* `/faf state`, `state set`, `state advance`, `info`, `debug` and `debug webhook`;
* an illegal `state set` is refused;
* on 26.x, `FoodData` nutrition and exhaustion follow each state's multipliers;
* an invalid split YAML file is rejected by `/faf reload`, and a valid reload applies a new roll
  interval;
* rolls happen on real server ticks;
* with `--receiver-python`, the HungerNet Bot's real webhook app receives the in-game webhook
  and builds the Discord embed (`ci/bot_receiver.py`; needs the bot installed in that Python);
* a restart resumes the exact saved state, roll index and timer.

Build the helper once with a JDK 21 (it needs only the Fabric Loader jar):

```bash
javac --release 21 -cp <fabric-loader-0.19.x.jar> -d ci/boottest-mod/out ci/boottest-mod/src/fafboottest/BootTest.java
cp ci/boottest-mod/src/fabric.mod.json ci/boottest-mod/out/
jar --create --file ci/boottest-mod/faf-boottest.jar -C ci/boottest-mod/out .
```

Run it for a target:

```bash
python ci/boot_test.py --minecraft 26.3 --functional \
    --jar fabric/versions/26.3-fabric/build/libs/FeastAndFamine-fabric-26.3-1.0-dev.1.jar \
    --helper ci/boottest-mod/faf-boottest.jar --java /path/to/jdk25/bin/java \
    --workdir boot-server --templates autogen/FeastAndFamine \
    --generated docs/generated_config.example.json \
    [--receiver-python ../HungerBot/Bot/.venv/bin/python --receiver ci/bot_receiver.py]
```

For 1.21.x, use a JDK 21 and `--fooddata net.minecraft.class_1702`, and omit `--functional`.
The game is obfuscated at runtime there, so the helper only checks that the mixin applies.

The test accepts the Minecraft EULA in its throwaway server folder. It runs offline-mode,
bound to 127.0.0.1, on port 25599, and the receiver uses port 18765.

## Versioning

`version.yaml` holds the version (`version: "1.0-dev.1"`) and a `run` flag for the release
pipeline, as in HungerBridge. GitHub Actions runs common tests, all five builds and real-server
boot tests on pushes to `main`, pull requests and manual dispatch. When `run: true`, a passing push
or manual run creates a GitHub Release tagged `v<version>` and attaches the five
`FeastAndFamine-fabric-<minecraft>-<version>.jar` artifacts. Modrinth publishing is not configured.
