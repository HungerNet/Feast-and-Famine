# Feast and Famine

Feast and Famine is a server-side **Fabric** mod that gives the whole server one shared, living
world. The world is always in one of six states: **Plenty**, **Balance**, **Famine I**,
**Famine II**, **Famine III** or **Blight**. Each state changes how hunger works. Each state also
moves through **phases** of its own, so players can feel a state wearing on. The world tells
players what it is like, but never what comes next. The HungerNet Bot can relay all of this to
Discord.

* **Nothing is decided in advance.** Every so often the world *evaluates*: it looks at the
  chances of its current phase and decides there and then whether to stay or change. Players
  never see chances, timers or counters.
* **The longer a state lasts, the likelier a change.** Staying moves the state into its next
  phase, and later phases carry higher chances. The final phase is kept until the state ends.
* **Changes are announced honestly.** When the world decides to change, players are warned
  first and the change follows after a short delay. A warning is only ever sent for a change
  that has really been decided, and it does not say where the world is going.
* **Everything is a plain YAML file** in `config/FeastAndFamine/`. Edit it and run `/faf reload`.
  The balancing generator (`generator/`) writes into the same files.

## Supported platforms

| Minecraft | Fabric Loader | Java |
|---|---|---|
| 1.21.1 | ≥ 0.19.2 | 21+ |
| 1.21.11 | ≥ 0.19.2 | 21+ |
| 26.1.2 | ≥ 0.19.2 | 25+ |
| 26.2 | ≥ 0.19.2 | 25+ |
| 26.3 | ≥ 0.19.2 | 25+ |

There is one jar per Minecraft version: `FeastAndFamine-fabric-<minecraft>-<version>.jar`. Fabric
API is not needed. The mod is server-side only, so players join with a vanilla client.

## Quick start

1. Put the jar for your Minecraft version into `mods/` and start the server. The mod creates
   `config/FeastAndFamine/` with balanced defaults, and the world starts in Balance.
2. Optionally, edit the files (see [Configuration](#configuration)) and run `/faf reload`.
3. `/faf state query` shows the world's state, phase and age.

2.0 is a new design. A 1.x `config.yaml` or `generated_config.json` is no longer read; the mod
logs a warning if it finds one. A 1.x `state.json` is set aside as `state.json.v1`, and the
world starts fresh.

## How the world moves

These are the states each state can change to:

| From | Can become |
|---|---|
| Plenty | Balance |
| Balance | Plenty, Famine I |
| Famine I | Balance, Famine II |
| Famine II | Balance, Famine III |
| Famine III | Balance, Blight |
| Blight | Balance |

A famine can always recover as well as deepen, in every phase. Admins can still set any state
directly. The state is global: one state for every dimension and every player.

The time between evaluations is set per state as a range, for example
`{ min: 12m, typical: 18m, max: 24m }`. Each wait is drawn at random, usually close to
`typical`, and never outside `min` to `max`. All time is **active** server time: a stopped or
paused server does not move the world forward. The state, phase, age and any pending change
are saved and survive restarts. The next outcome is never stored, because it does not exist
until the world evaluates.

## Configuration

`config/FeastAndFamine/` is created on first start. Existing files are never overwritten.

| File | Contents |
|---|---|
| `settings.yaml` | Initial state, transition-warning delay, autosave, command permissions, display channels, join messages, boss bar, player defaults. |
| `webhooks.yaml` | Discord / HungerNet Bot notifications. |
| `states/<state>.yaml` | How a state **behaves**: name, colour, evaluation timing, phases with their chances, gameplay effects, boss bar look. |
| `messages/<state>.yaml` | What a state **says**: arrival, join, boss bar text, per-phase messages, transition warnings. |
| `messages/general.yaml` | The prefix, plus the message format and placeholders. |

Every file explains its own keys in comments. Durations always need units (`90s`, `20m`,
`1h 30m`), and chances are percentages (`6%`, `12.5%`).

`/faf reload` is all or nothing. If any file has a problem, nothing changes, and every problem
is listed with its file and key path. If the folder is unreadable at startup, the mod runs on
neutral built-in values until it is fixed and reloaded.

### Phases

Phases are listed in order in `states/<state>.yaml`. You can have as many as you like. Each
phase has an `id` (used by messages and commands), a `name` (what players see) and its
`chances`. Optional keys:

* `evaluation`: the phase's own timing;
* `silent: true`: no message when the world enters the phase;
* `repeat: true`: announce the phase again each time the world stays in it. Use this on a final
  phase.

```yaml
phases:
  - id: lean
    name: "Lean"
    chances: { balance: 5.1%, famine_2: 6.5% }
  - id: precarious
    name: "Precarious"
    chances: { balance: 11.2%, famine_2: 14.3% }
    repeat: true
```

Whatever is left over after the chances is the chance of staying, which moves the world to the
next phase.

### Messages

In `messages/<state>.yaml`, a message is either text (shown in chat) or a mapping of `chat`,
`actionbar`, `title`, `subtitle` and `sound`. A **list** of messages means "pick one at random
each time"; the same one is never picked twice in a row. Each phase has its own list.

```yaml
phases:
  uneasy:
    - "{prefix}&eThe land is uneasy. It could recover. It could get worse."
    - "{prefix}&eEvery cloud is watched with hope and with dread."
warning:
  messages:
    - { chat: "{prefix}&eA strange wind rises. Whatever comes next, it comes soon.", actionbar: "&eWhatever comes next, it comes soon" }
  toward: {}   # optional warnings for one destination, if you WANT players to sense it
```

The placeholders are `{prefix}`, `{state}`, `{state_plain}`, `{phase}`, `{phase_plain}`,
`{age}`, `{player}`, `{previous_state}` (arrival), `{phase_message}` (join), `{state_id}`,
`{phase_id}` and `{stage}`. Text supports `&` colour codes. The shipped famine messages describe
hardship and risk without implying which way the famine will go.

### Gameplay effects

Each state's `effects` block in `states/<state>.yaml`:

| Key | Effect |
|---|---|
| `exhaustion-multiplier` | Scales all food exhaustion (sprinting, mining, jumping, healing). |
| `hunger-drain-per-minute` | Extra exhaustion per minute for survival and adventure players (4.0 = 1 hunger point). |
| `nutrition-multiplier` | Scales the hunger points restored by eating. |
| `saturation-multiplier` | Scales the saturation restored by eating. |
| `regeneration-multiplier` | Scales natural, food-based health regeneration. `0` disables it. |
| `potion-effects` | Kept on every player while the state lasts, e.g. `{ effect: "minecraft:weakness", amplifier: 0, show-particles: false, show-icon: true }`. |

Effects apply only to survival and adventure players. The previous state's potion effects are
removed on a change.

## Balancing: the generator

`generator/` is part of the project. It reads plain-language targets from
`generator/targets.yaml`: how long each state should last on average, how many phases players
should usually see, how quickly change should become likelier, how much of the time should be
Plenty, and how many Blights a day. It then rewrites only the `evaluation` and `chances` lines
in `states/*.yaml`. Everything else, including your comments and phases, is kept.

* **Generate**: solve the targets and update the configuration (`generator/generate.py`).
* **Analyze**: report what a configuration folder actually does, without changing it
  (`generator/analyze.py`).

Both run without arguments, from VS Code's Run button (configurations are in
`.vscode/launch.json`) or `python generator/generate.py`. Reports go to `generator/reports/`. See
[generator/README.md](generator/README.md).

## Commands

`/feastandfamine` and its alias `/faf`:

| Command | Permission | Default level | Does |
|---|---|---|---|
| `/faf state [query]` | `state-query` | 0 | The world's state, phase and how long it has lasted. |
| `/faf state set <state> [phase]` | `state-set` | 2 | Changes the state now. `phase` is a phase id, name or 0-based index; without one, the state's first phase. Setting the current state with a phase moves the phase and keeps the age. |
| `/faf state next [query]` | `state-next` | 2 | Shows the pending change, if any. It never decides one; it points to the commands that do. |
| `/faf state next set <state> [phase]` | `state-next` | 2 | Decides the next state. Players get the normal warning, and the change follows after the delay. |
| `/faf state next roll` | `state-next` | 2 | Forces a change, but lets the world choose where to, weighted by the current phase's chances. The warning and delay follow as usual. |
| `/faf state next clear` | `state-next` | 2 | Cancels the pending change. |
| `/faf settings [<setting> [true\|false]]` | `settings` | 0 | A player's own preferences: `join-messages`, `actionbar`, `bossbar`. Saved per player. |
| `/faf info` | `info` | 0 | What the current state does to hunger, and where it can lead. |
| `/faf reload` | `reload` | 3 | Reloads the configuration folder. |
| `/faf debug [evaluate\|webhook]` | `debug` | 3 | Internals and timing. `evaluate` runs a real evaluation now; `webhook` sends a test webhook. |

Levels are set under `permissions:` in `settings.yaml` (0 = everyone, 1–4 = vanilla op levels).
The server console can always run every command. Only senders with `state-next` see timing or
a pending change in `/faf state query`. `/faf state advance` from 1.x is gone.

## Files

| Path | Contents |
|---|---|
| `config/FeastAndFamine/` | The configuration (see above). |
| `<world>/feastandfamine/state.json` | The saved world: state, phase, age and any pending change. Written atomically; the previous copy is kept as `state.json.bak`. |
| `<world>/feastandfamine/players.json` | Players' `/faf settings` choices. |

If `state.json` is unreadable, the mod uses `state.json.bak`. If both are unreadable, it moves
the broken file aside as `state.json.corrupt-<time>`, logs an error and starts fresh.

## Webhooks

With `enabled: true` in `webhooks.yaml`, world events are POSTed as JSON to each endpoint, with
the header `x-webhook-token: <token>`. This is the same scheme HungerCore's `WebhookServer`
uses. Delivery runs on a background thread and retries up to `max-attempts` times. Each
endpoint can limit itself to some events with `events: [...]`.

| Event | When |
|---|---|
| `faf_state_changed` | The world entered a new state. |
| `faf_phase_changed` | The state moved into its next phase (`silent` and `repeat` are flagged). |
| `faf_transition_warning` | A change has been decided and comes soon. |
| `faf_webhook_test` | `/faf debug webhook`. |

Every event (schema 2) carries a `world` block:

```json
{
  "event": "faf_phase_changed",
  "schema_version": 2,
  "event_id": "3f0c…",
  "faf_id": "smp",
  "timestamp": "2026-12-11T03:41:09Z",
  "world": {
    "state": { "id": "famine_2", "name": "Famine II", "famine_stage": 2, "is_famine": true },
    "phase": { "id": "gaunt", "name": "Gaunt", "index": 1, "count": 4, "is_final": false },
    "state_age_seconds": 1500,
    "pending": false
  },
  "previous_phase": { "id": "scarce", "name": "Scarce", "index": 0, "count": 4, "is_final": false },
  "repeat": false,
  "silent": false,
  "cause": "evaluation",
  "actor": null,
  "message": "The granaries echo.",
  "server": { "minecraft_version": "26.3", "mod_version": "2.0-dev.1", "players_online": 4 }
}
```

`faf_state_changed` adds `previous_state`, `previous_state_lasted_seconds`, `direction`,
`message`, `phase_message` and `effects`. `cause` is `evaluation`, `admin-set`, `admin-next` or
`admin-roll`; for an admin, `actor` is the sender's name. Webhooks share the players'
uncertainty: they never include chances, timers or where a pending change leads. Receivers
should ignore unknown fields, and should use `event_id` to drop duplicates, because a retry
after a lost response is delivered again.

### Discord via HungerNet Bot

The HungerNet Bot's optional Feast and Famine integration turns these webhooks into Discord
embeds:

1. In the bot's `data/config.yaml`, enable `feast-and-famine`. The bot's
   `webhook-secrets.hungercore` is the token for this mod's endpoint.
2. In the bot's `server.yaml`, set `faf-id:` to this mod's `server-id` in `webhooks.yaml`.
3. Point the endpoint at the bot: `url: "http://<bot host>:<port>/webhook"`. The port is the
   bot's `WEBHOOK_PORT` (default 8000).
4. In Discord, run `/<bot-id> faf channel` in the channel for the embeds. `/<bot-id> faf status`
   shows the last state, phase and age the server reported.

The bot's `notify:` settings choose which events are posted. See the bot's README.

## Building

See [BUILDING.md](BUILDING.md).
