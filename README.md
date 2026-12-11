# Feast and Famine

Feast and Famine is a server-side **Fabric** mod that gives the whole server one shared world
state: **Plenty**, **Balance**, a configurable sequence of **Famine I–XII**, or **Blight**. The
state changes on active server ticks, using probabilities from schema-v2 `generated_config.json`.
Each active state has independent gameplay effects and presentation, and can notify Discord through
the HungerNet Bot.

* The mod only reads balancing data from `generated_config.json`. It never computes,
  rebalances or normalizes probabilities.
* Runtime settings are split across `settings.yaml`, `states.yaml`, and `webhooks.yaml`; all reload with `/faf reload`.
* The state, roll counter and timer survive restarts. No roll is skipped, repeated or lost.

## Supported platforms

| Minecraft | Fabric Loader | Java | Boot-tested on a real server |
|---|---|---|---|
| 1.21.1 | ≥ 0.19.2 | 21+ | ✅ |
| 1.21.11 | ≥ 0.19.2 | 21+ | ✅ |
| 26.1.2 | ≥ 0.19.2 | 25+ | ✅ |
| 26.2 | ≥ 0.19.2 | 25+ | ✅ |
| 26.3 | ≥ 0.19.2 | 25+ | ✅ |

There is one jar per Minecraft version (`FeastAndFamine-fabric-<minecraft>-<version>.jar`). Fabric
API is not needed. The mod is server-side only, so players join with a vanilla client.

## Quick start

1. Put the jar for your Minecraft version into `mods/` and start the server once. This creates
   `config/FeastAndFamine/settings.yaml`, `states.yaml`, and `webhooks.yaml`.
2. Generate `config/FeastAndFamine/generated_config.json` with
   `python3 config_generator.py`. It runs the balancing optimizer and writes the schema-v2 file
   the mod expects. Until the file is present, the scheduler stays inactive (a warning is logged),
   so the state only changes with `/faf state set|advance|roll`.
3. Run `/faf reload` or restart. `/faf info` shows the state and the time to the next roll.

Set `FAMINE_STAGE_COUNT` (1–12) and `ROLL_INTERVAL_SECONDS` in the `CONFIG` section near the top of
`config_generator.py` to choose the number of famine tiers and roll interval. Its optimizer scores
exact expected values across independent searches, then
polishes the best candidate; final Monte Carlo runs are sanity checks only. Edit those constants
to change targets, search settings, validation length, worker count, seed, initial world state, or
output path, then run `python3 config_generator.py`.

To add Famine IV, set `FAMINE_STAGE_COUNT = 4`, regenerate `generated_config.json`, and add a
`famine_4:` block under `states:` in `states.yaml`. Configure each new tier independently there.
When lowering the count, remove settings for inactive tiers and move the world to Balance before
reloading. Missing active-state blocks use neutral defaults and produce a warning.

## World states

Famine stages escalate one at a time. Every famine stage and Blight can recover straight to
Balance; the final configured famine stage can escalate to Blight. These transitions are enforced
for both rolls and commands:

| From | To |
|---|---|
| Plenty | Balance |
| Balance | Plenty, Famine I |
| Famine i, where i < N | Balance, Famine i+1 |
| Famine N | Balance, Blight |
| Blight | Balance |

The state is global: there is one state for every dimension and every player.

## How rolls work

Every `roll_interval_seconds` of **active server time** (time the server is ticking), the mod
makes one roll. It looks up the current state's progression step in `generated_config.json`:
the entry with the greatest `from_roll` that is not above the number of rolls made in this
state. It draws one number in [0, 1) and walks that step's targets. The probability left over
means the state stays. See [docs/generated-config.md](docs/generated-config.md) for the file
format.

Each draw is fixed by the world's saved seed and the roll number. So if the server crashes
after a roll but before saving, the same roll replays with the same result after a restart.
After a restart the timer continues where it stopped. A paused or stopped server does not
advance the timer.

## Gameplay effects

Each active state has its own `effects` block in `states.yaml`:

| Key | Effect |
|---|---|
| `exhaustion-multiplier` | Scales all food exhaustion (sprinting, mining, jumping, healing). |
| `hunger-drain-per-minute` | Extra exhaustion per minute for every survival or adventure player (4.0 = 1 hunger point). |
| `nutrition-multiplier` | Scales the hunger points restored by eating. |
| `saturation-multiplier` | Scales the saturation restored by eating. |
| `regeneration-multiplier` | Scales natural, food-based health regeneration. `0` disables it. |
| `potion-effects` | Bonuses or penalties kept on every player while the state lasts, for example `{ effect: "minecraft:weakness", amplifier: 0, show-particles: false, show-icon: true }`. |

Effects apply only to survival and adventure players. Potion effects from the previous state
are removed when the state changes.

## What players see

For each state you can set the text, sound and boss bar look:

* **Announcements** when the state changes: chat, title, subtitle, actionbar and sound.
* **Join messages** when a player joins, after `join.delay-ticks`.
* **A boss bar** with the current state. It can fill up until the next roll.

Text supports `&` colour codes and these placeholders: `{prefix}`, `{state}`, `{state_plain}`,
`{state_id}`, `{previous_state}`, `{stage}`, `{player}` and `{next_roll}`. An empty string turns
that line off. Each channel can also be switched off globally under `announcements:` and `join:`.

## Commands

`/feastandfamine` and its alias `/faf`:

| Command | Permission node | Default op level | Does |
|---|---|---|---|
| `/faf state` | `state` | 0 | Shows the current and previous state and the time to the next roll. |
| `/faf state set <state>` | `state-set` | 2 | Changes to `<state>`, but only along a legal transition. |
| `/faf state advance` | `state-advance` | 2 | Moves one step along the configured escalation path. |
| `/faf state roll` | `state-roll` | 2 | Processes one normal probability roll immediately and restarts the roll timer. |
| `/faf info` | `info` | 0 | Shows the state, its effects, the scheduler and the mod version. |
| `/faf reload` | `reload` | 3 | Reloads the three YAML files and `generated_config.json`. |
| `/faf debug [roll\|webhook]` | `debug` | 3 | Shows scheduler internals. `roll` rolls now; `webhook` sends a test webhook. |

Levels are set under `permissions:` (0 = everyone, 1–4 = vanilla op levels). The server console
can always run every command. A manual state change resets the "rolls in this state" counter but
not the roll timer. `state roll` uses the next deterministic roll and restarts that timer.

## Files

| Path | Contents |
|---|---|
| `config/FeastAndFamine/settings.yaml` | Global settings, scheduler toggle, permissions, display controls, persistence. |
| `config/FeastAndFamine/states.yaml` | Per-state names, effects, announcements, join messages, boss-bar styles. |
| `config/FeastAndFamine/webhooks.yaml` | Webhook endpoints and retry settings. |
| `config/FeastAndFamine/generated_config.json` | Schema-v2 balancing data, roll interval, and famine-stage count. |
| `<world>/feastandfamine/state.json` | Saved state. Written atomically; the previous copy is kept as `state.json.bak`. |

`/faf reload` is all-or-nothing. If any YAML or generated file is invalid, the previous
configuration stays active and the problems are logged and shown to the sender. Reducing the
famine-stage count while the world is in a tier that would be removed is rejected; move to Balance
first. Existing `config.yaml` and schema-v1 generated files are intentionally unsupported: replace
them with the new files and regenerate balancing data. If split YAML is invalid at startup, the mod
uses neutral defaults for active states. If `state.json` is unreadable, the mod
uses `state.json.bak`. If both are unreadable, it moves the broken file aside as
`state.json.corrupt-<time>` and starts fresh, logging an error.

## Webhooks

When `webhooks.enabled: true`, each state change is POSTed as JSON to every endpoint listed
under `webhooks.endpoints`. Each request carries the header `x-webhook-token: <token>`, the
same scheme HungerCore's `WebhookServer` uses. Delivery runs on a background thread and
retries up to `max-attempts` times. Client errors other than 408 and 429 are not retried.

```json
{
  "event": "faf_state_changed",
  "schema_version": 1,
  "event_id": "3f0c…",
  "faf_id": "smp",
  "timestamp": "2026-12-11T03:41:09Z",
  "state": { "id": "famine_1", "name": "Famine I", "famine_stage": 1, "is_famine": true },
  "previous_state": { "id": "balance", "name": "Balance", "famine_stage": 0, "is_famine": false },
  "direction": "worsened",
  "cause": "roll",
  "actor": null,
  "roll": { "index": 12, "rolls_in_previous_state": 3, "interval_seconds": 1800,
            "next_roll_in_seconds": 1800, "scheduler_active": true },
  "effects": { "exhaustion_multiplier": 1.2, "hunger_drain_per_minute": 0.5, "nutrition_multiplier": 0.9,
               "saturation_multiplier": 0.8, "regeneration_multiplier": 0.9, "potion_effects": [] },
  "server": { "minecraft_version": "26.3", "mod_version": "1.0-dev.1", "players_online": 4 },
   "generated_config": { "loaded": true, "generator_version": "3.0.0", "sha256": "…" }
}
```

`cause` is `roll` or `command`. For a command, `actor` is the sender's name. Receivers should use
`event_id` to drop duplicates, because a retry after a lost response is delivered again.
`/faf debug webhook` sends a `faf_webhook_test` event.

### Discord via HungerNet Bot

The HungerNet Bot has an optional Feast and Famine integration that turns these webhooks
into Discord embeds:

1. In the bot's `data/config.yaml`, set `feast-and-famine: { enabled: true }`. The
   `webhook-secrets.hungercore` value there is the token to put in this mod's endpoint.
2. In the bot's `server.yaml`, set `faf-id:` to this mod's `webhooks.server-id`.
3. Point the endpoint at the bot: `url: "http://<bot host>:<port>/webhook"`, where the port is
   the bot's `WEBHOOK_PORT` environment variable (default 8000).
4. In Discord, run `/<bot-id> faf channel` in the channel that should receive the embeds.

## Building

See [BUILDING.md](BUILDING.md).
