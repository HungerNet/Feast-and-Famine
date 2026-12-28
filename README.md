# Feast and Famine

Feast and Famine is a server-side mod and plugin (**Fabric, Paper, Purpur and Folia**, one jar)
that gives the whole server one shared, living world. The world is always in one of six states:
**Plenty**, **Balance**, **Famine I**, **Famine II**, **Famine III** or **Blight**. Each state changes how hunger works. Balance and
Plenty also grow older through three **tiers**, so players can feel a calm or a good season
wearing on. The world tells players what it is like, but never what comes next. The HungerNet
Bot can relay all of this to Discord.

* **Nothing is decided in advance.** Every so often the world *evaluates*. It decides there
  and then whether to stay or change, and if it changes, to what. Players never see chances,
  timers or counters.
* **The longer a state lasts, the likelier a change.** Every state follows one rule: each
  evaluation it holds raises the chance that the next one ends it.
* **Changes are announced honestly.** When the world decides to change, players are warned
  first and the change follows after a short delay. A warning is only ever sent for a change
  that has really been decided, and it does not say where the world is going.
* **Everything is a plain YAML file** in the `FeastAndFamine/` configuration folder. Edit it and
  run `/faf reload`.
  How the world moves is one file, `balancing.yaml`: say how long states should last and how often
  Blight should come, and the mod works out the chances.

## Supported platforms

| Minecraft | Fabric | Paper | Purpur | Folia | Java |
|---|---|---|---|---|---|
| 1.21.1 | ✔ | | | | 21+ |
| 1.21.11 | ✔ | ✔ | ✔ | ✔ | 21+ |
| 26.1.2 | ✔ | ✔ | ✔ | ✔ | 25+ |
| 26.2 | ✔ | ✔ | ✔ | ✔ | 25+ |
| 26.3 | ✔ | ✔ | ✔ | ✔ | 25+ |
| 26.4 | ✔ | ✔ | ✔ | not released yet | 25+ |
| 26.4.1 | ✔ | ✔ | ✔ | not released yet | 25+ |

There is **one jar for all of them**: `FeastAndFamine-<version>.jar`. Fabric needs Fabric Loader
0.19.2 or newer, and not Fabric API. Everything runs on the server, so players join with a vanilla
client.

## Quick start

1. Put the jar into `mods/` (Fabric) or `plugins/` (Paper, Purpur, Folia) and start the server. It
   creates the configuration folder with balanced defaults, and the world starts in Balance:
   * Fabric: `config/FeastAndFamine/`
   * Paper, Purpur, Folia: `plugins/FeastAndFamine/`
2. Optionally, edit the files (see [Configuration](#configuration)) and run `/faf reload`.
3. `/faf state query` shows the world's state, its tier and how long it has lasted.

**Upgrading from a jar with a Minecraft version in its name** (`FeastAndFamine-fabric-<minecraft>-…`):
remove the old jar from `mods/`. The configuration and the saved world carry over unchanged.

**Moving between Fabric and Paper:** the world keeps its state (it is saved inside the world
folder). Copy the configuration folder to the new place.

**Upgrading from 1.0-dev.8:** nothing to do. Your `balancing.yaml` keeps working exactly as it is. The Python
generator is gone, because the mod now does its job. To balance with targets instead of exact
chances, delete `balancing.yaml` and restart, then edit the new file. If you had your own
`generator/targets.yaml`, its settings go into that file under the same names.

**Upgrading from 1.0-dev.5:** nothing is moved aside. A `balancing.yaml` without `tiers` still
loads, with a warning, and uses one and two mean waits as the tier ages. Add `tiers` by hand to
give each tier its share of the time.

**Upgrading from 1.0-dev.4:** the old `states/` and `messages/` folders, which held phases, are
moved aside as `states.1.0-dev.4/` and `messages.1.0-dev.4/`, and fresh files are written. Copy
over any text you want to keep. The saved world carries over: its state, age and memory stay,
and only the phase is dropped.

**Upgrading from 1.0-dev.3 or older:** `config.yaml` and `generated_config.json` are no longer
read, and a warning is logged if they are found. A `state.json` that old is set aside as
`state.json.v1`, and the world starts fresh.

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

A famine can always recover as well as deepen, at any age. Admins can still set any state
directly. The state is global: one state for every dimension and every player.

Each state has its own timing and chances in `balancing.yaml`:

```yaml
famine_1:
  evaluation: { min: 10m, typical: 15m, max: 20m }
  change: { start: 9.5%, rise: 2.4%, max: 23.8% }
  to: { balance: 43.9%, famine_2: 56.1% }
```

* **`evaluation`** sets the wait between evaluations. Each wait is drawn at random, usually
  close to `typical` and never outside `min` to `max`.
* **`change`** sets the chance that an evaluation ends the state. It is `start` at the first
  evaluation and grows by `rise` for every evaluation the state has already held, up to `max`.
  This is the state's memory.
* **`to`** is where a change goes. The split is fixed and does not depend on age. Plenty and
  Blight always return to Balance, so they have no `to`.

All time is **active** server time: a stopped or paused server does not move the world forward.
The state, its age, its memory and any pending change are saved and survive restarts. The next
outcome is never stored, because it does not exist until the world evaluates.

### Tiers

Balance and Plenty start in `tier_1` and grow older with time. `tier_2` and `tier_3` begin at
fixed ages, measured in active time in the state. With the defaults, Balance reaches them after
1h 4m and 2h 33m; `/faf balance` shows yours.

`tier_3` lasts until the state ends. Many visits end before they get there, which is part of
what makes a long calm feel worn. The mod picks the ages so each tier holds about a third
of the time players spend in the state; `tier-time` in `balancing.yaml` changes that split. A tier change happens on its own clock, so it never reveals when the world evaluated.
There are always exactly three tiers. They change what players see and hear, never what the
world does.

| State | tier_1 | tier_2 | tier_3 |
|---|---|---|---|
| Balance | Settled | Restless | Crossroads |
| Plenty | Bountiful | Waning | Fragile |

Famine I, II and III are already a progression of their own, and Blight is the end of it, so
these states have no tiers.

## Configuration

The configuration folder (`config/FeastAndFamine/` on Fabric, `plugins/FeastAndFamine/` on Paper,
Purpur and Folia) is created on first start. Existing files are never overwritten.

| File | Contents |
|---|---|
| `settings.yaml` | Initial state, transition warnings, autosave, command permissions, display channels and the message prefix, join messages, boss bar, player defaults. |
| `balancing.yaml` | How the world moves: how long each state lasts, how often it reconsiders and how often Blight comes. See [Balancing](#balancing). |
| `states/<state>.yaml` | What a state is **like**: name, colour, tiers (Balance and Plenty), arrival, join and warning messages, boss bar, gameplay effects. |
| `webhooks.yaml` | Discord / HungerNet Bot notifications. |

Every file explains its own keys in comments; `states/balance.yaml` has the full reference.
Durations always need units (`90s`, `20m`, `1h 30m`), and chances are percentages (`6%`,
`12.5%`).

`/faf reload` is all or nothing. If any file has a problem, nothing changes, and every problem
is listed with its file and key path. Misspelled keys are reported as warnings. If the folder is
unreadable at startup, the mod runs on neutral built-in values until it is fixed and reloaded. A
new world waits for that too: it then begins in its `initial-state`, unless an operator has already
changed it.

### Messages

A message is either text (shown in chat) or a mapping of `chat`, `actionbar`, `title`,
`subtitle` and `sound`. A **list** of messages means "pick one at random each time"; the same
one is never picked twice in a row.

```yaml
tiers:
  tier_2:
    name: "Restless"
    color: "&7"
    messages:
      - "{prefix}&7The weather is hard to read. Farmers glance at the sky more often."
warning:
  messages:
    - { chat: "{prefix}&eThe air turns strange. Something is about to change.", actionbar: "&eSomething is about to change" }
  toward: {}   # optional warnings for one destination, if you WANT players to sense it
```

A tier's messages are said when the state enters that tier. `tier_1` is entered together with
the state, so its list is usually left empty and the arrival message speaks alone.

The placeholders are `{prefix}`, `{state}`, `{state_plain}`, `{tier}`, `{tier_plain}`, `{age}`,
`{player}`, `{previous_state}` (arrival), `{stage}`, `{state_id}` and `{tier_id}`. `{tier}` is
empty in states without tiers. Text supports `&` colour codes.

Messages convey mood, age and tension, never a forecast. The shipped famine text describes
hardship without suggesting which way the famine will go, and warnings say that something is
coming, not what. A `toward:` warning is the one exception: it is empty by default, and it
gives the destination away if you fill it in.

### Gameplay effects

Each state's `effects` block in `states/<state>.yaml`:

| Key | Effect |
|---|---|
| `exhaustion-multiplier` | Scales all food exhaustion (sprinting, mining, jumping, healing). |
| `hunger-drain-per-minute` | Extra exhaustion per minute for survival and adventure players (4.0 = 1 hunger point). |
| `nutrition-multiplier` | Scales the hunger points restored by eating. |
| `saturation-multiplier` | Scales the saturation restored by eating. |
| `regeneration-multiplier` | Scales natural, food-based health regeneration. `0` disables it, and then healing costs no hunger either. |
| `potion-effects` | Kept on every player while the state lasts, e.g. `{ effect: "minecraft:weakness", amplifier: 0, show-particles: false, show-icon: true }`. |

Effects apply only to survival and adventure players. The previous state's potion effects are
removed on a change.

## Balancing

`balancing.yaml` says what the world should feel like, and the mod works out the chances when it
starts or reloads:

```yaml
blights-per-day: 0.5
balance-to-plenty: 40%
states:
  famine_1: { average-duration: 1h 30m, evaluation: { min: 10m, typical: 15m, max: 20m }, memory: 2.5 }
  ...
```

| Key | Meaning |
|---|---|
| `blights-per-day` | How often the world falls into Blight per 24 hours of active time. |
| `balance-to-plenty` | Of Balance's changes, the share that go to Plenty. The rest begin a famine. |
| `states.<state>.average-duration` | Average length of a visit, including the warning before it ends. |
| `states.<state>.evaluation` | How long the world waits before it reconsiders. |
| `states.<state>.memory` | How much likelier a change is late in a visit than at its start. 1 = no memory. |
| `worsen-weight` | Optional: makes some famine stages likelier to worsen than others. |
| `tier-time` | Optional: how the time in Balance and Plenty divides between their tiers. |

To tune it: edit the file, run `/faf balance check` to see what it adds up to, then `/faf reload`.
A target that cannot be met gives a warning, and the closest possible value is used.

### Exact chances

You can write the chances yourself instead. Put the states at the top level, without `states:`,
and the mod uses them exactly as written. Files from 1.0-dev.8 and older have this form.

```yaml
balance:
  evaluation: { min: 15m, typical: 20m, max: 25m }
  change: { start: 5.4%, rise: 1.2%, max: 16.1% }   # at the first evaluation, added per hold, never above
  to: { plenty: 40%, famine_1: 60% }                # where a change goes; Plenty and Blight need none
  tiers: { tier_2: 1h 4m, tier_3: 2h 33m }          # Balance and Plenty only
```

Every state must then be listed.

## Commands

`/feastandfamine` and its alias `/faf`:

| Command | Permission | Default level | Does |
|---|---|---|---|
| `/faf state [query]` | `state-query` | 0 | The world's state, its tier and how long it has lasted. |
| `/faf state set <state> [tier]` | `state-set` | 2 | Changes the state now, without a warning. For Balance and Plenty, `tier` is `tier_1`–`tier_3`, `1`–`3` or a tier name; without one, `tier_1`. A tier makes the state as old as that tier's start, also when it is the current state. |
| `/faf state next [query]` | `state-next` | 2 | Shows the pending change, if any. It never decides one; it points to the commands that do. |
| `/faf state next set <state>` | `state-next` | 2 | Decides the next state. Players get the normal warning, and the change follows after the delay. |
| `/faf state next roll` | `state-next` | 2 | Forces a change, but lets the world choose where to, by the state's `to` split. The warning and delay follow as usual. |
| `/faf state next clear` | `state-next` | 2 | Cancels the pending change. |
| `/faf settings [<setting> [true\|false]]` | `settings` | 0 | A player's own preferences: `join-messages`, `actionbar`, `bossbar`. Saved per player. |
| `/faf info` | `info` | 0 | What the current state does to hunger, and where it can lead. |
| `/faf reload` | `reload` | 3 | Reloads the configuration folder. |
| `/faf balance [check]` | `debug` | 3 | What the balancing adds up to: time per state, tier ages, Blights a day. `check` reads the files on disk without applying them. |
| `/faf debug [evaluate\|webhook]` | `debug` | 3 | Internals and timing. `evaluate` runs a real evaluation now; `webhook` sends a test webhook. |

Levels are set under `permissions:` in `settings.yaml` (0 = everyone, 1–4 = vanilla op levels).
The server console can always run every command. Command blocks and functions have the level
Minecraft gives them (2 by default), so they can change the state but not reload.

On Paper, Purpur and Folia, a command with level 0 is open to everyone, and any other level needs
the permission `feastandfamine.<permission>` (for example `feastandfamine.state-set`). Operators
have these by default, and a permission plugin can give or take them. Paper does not tell plugins
which operator level a player has, so there every operator can use every command unless you take
the permission away. Datapack functions can't use `/faf` there: a function that contains it doesn't
load. In a macro line (`$faf ...`) it works, but counts as the server console and can run every
command.

Players see the state, its tier and its age, and nothing else. Only senders with `state-next` see
the evaluations held, the timing, when the next tier begins and a pending change in
`/faf state query`. `/faf state advance` from 1.0-dev.3 and older is gone.

## Files

| Path | Contents |
|---|---|
| `config/FeastAndFamine/` or `plugins/FeastAndFamine/` | The configuration (see above). |
| `<world>/feastandfamine/state.json` | The saved world: state, age, evaluations held and any pending change. The tier is not stored: it follows from the age. Written atomically; the previous copy is kept as `state.json.bak`. |
| `<world>/feastandfamine/players.json` | Players' `/faf settings` choices. |

If `state.json` is unreadable, the mod uses `state.json.bak`. If both are unreadable, it moves
the broken file aside as `state.json.corrupt-<time>`, logs an error and starts fresh.

## Webhooks

With `enabled: true` in `webhooks.yaml`, world events are POSTed as JSON to each endpoint, with
the header `x-webhook-token: <token>`. This is the same scheme HungerCore's `WebhookServer`
uses. Delivery runs in the background and retries up to `max-attempts` times. Every URL has its
own queue, so an endpoint that is down never delays the others. Each endpoint can limit itself to
some events with `events: [...]`.

| Event | When |
|---|---|
| `faf_state_changed` | The world entered a new state. |
| `faf_tier_changed` | Balance or Plenty reached the age of its next tier (`tier_1` → `tier_2` → `tier_3`; at most two per visit, none while a change is pending), or an admin set a tier. |
| `faf_transition_warning` | A change has been decided and comes soon. |
| `faf_webhook_test` | `/faf debug webhook`. |

Every event (schema 3) carries a `world` block. `world.tier` is `null` for the famines and
Blight:

```json
{
  "event": "faf_tier_changed",
  "schema_version": 3,
  "event_id": "3f0c…",
  "faf_id": "smp",
  "timestamp": "2026-12-11T03:41:09Z",
  "world": {
    "state": { "id": "balance", "name": "Balance", "famine_stage": 0, "is_famine": false },
    "tier": { "id": "tier_2", "name": "Restless", "number": 2 },
    "state_age_seconds": 3840,
    "pending": false
  },
  "previous_tier": { "id": "tier_1", "name": "Settled", "number": 1 },
  "cause": "age",
  "actor": null,
  "message": "Prices waver at the market, and nobody can say why.",
  "server": { "minecraft_version": "26.3", "mod_version": "1.0-dev.7", "players_online": 4 }
}
```

`faf_state_changed` adds `previous_state`, `previous_state_lasted_seconds`, `direction`,
`message` and `effects`. A tier with no messages sends `message: null`. `cause` is `evaluation` (a state change), `age` (a tier change), `admin-set`, `admin-next` or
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
   shows the last state, tier and age the server reported.

The bot's `notify:` settings choose which events are posted. By default only state changes
are posted. Tier changes (`notify.tier-changes`) and warnings (`notify.warnings`) are off,
because a tier is age and mood only, and a warning is followed by the state change within a
minute or two. See the bot's README.

## Building

See [BUILDING.md](BUILDING.md).
