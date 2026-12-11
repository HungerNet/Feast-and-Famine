# Changelog

## Unreleased

* Split customization into `settings.yaml`, `states.yaml`, and `webhooks.yaml`; existing
  `config.yaml` files are not migrated.
* Generated balancing schema v2 supports one to twelve configured famine stages.

## 1.0-dev.1: first development build

### Added
* `config_generator.py` emits schema-v1 transition tables and uses deterministic expected-value
  scoring with seeded differential evolution. It supports configurable targets, runtime interval,
  initial state, search/validation sizes, process workers, output path and reproducible seeds.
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
