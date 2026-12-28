# PLAN 5: Gameplay expansion (danger creates opportunity)

Status: **approved (revision 2), in progress.** Implementation started on 28 December 2026; the changelog says what is
done so far.

**Changed by the owner during implementation (this overrides everything below):**

* A champion belongs to a Blight, not to a player: at most one per Blight, with a chance (75%), at the world spawn, with
  a "get ready" message a configurable time before. The per-player clock, surge-only champions and `appears:` are gone.
  The Mirage is in the same draw with twice the weight.
* One Blight a day by default.
* Every champion has its own color (outline and boss bar) and a Totem of Undying. The limit of a fifth of its health per
  hit stays as well.
* `/faf champion query|set|roll` (and `spawn`, `weapon`).
* Blighted Creatures hunt from 64 blocks away.
* It is midnight for as long as a Blight lasts, with an eased transition there and to morning afterwards.

**Changed in revision 2**, from the owner's answers: the Mirage is about twice as common; golden apples are set to 10%; a
fifth champion based on the Breeze (4.2, 4.4); adding mobs and champions needs only a config file (2.1); the
generator moves into the server (2.2); the bot update is part of this work (1.4); the anvil guard and Weakness II are confirmed.

Written after reading the engine, configuration, persistence, display, effects, command and webhook
code, both loader layers, the generator, the CI boot test, and the current HungerNet Bot. Minecraft
behaviour was checked in the server code itself (section 7).

How to read it. Every design statement has one of three labels:

* **[C] Confirmed**: required by the brief.
* **[R] Recommended**: my proposal. It is what gets built unless you object.
* **[D1]…[D12] Decision**: collected in section 11, answered or with a default.

---

## Summary

1. **The engine does not change.** The new gameplay reads the world state and never influences it.
   `state.json` and webhook schema 3 stay as they are. The Python generator is replaced by the same maths
   inside the server; existing `balancing.yaml` files keep working unchanged.
2. **One idea keeps this fair: danger is given to players, not to spawns.** Champions come from a
   per-player clock that only runs while somebody is really playing. A mob farm that spawns 10,000 zombies
   an hour meets no more champions than a player walking through a forest.
3. **New mobs take the place of natural spawns.** Light levels, peaceful mode, spawn game rules and
   region-protection plugins keep working without extra code.
4. **Unique weapons are plain vanilla items** with a name, lore and enchantments. They need no client
   mod and survive removing the plugin. Riptide V and Wind Burst V work on every supported version.
5. **The Mirage only comes with a Blight Surge.** With the proposed defaults that is about one every 3
   active days.
6. **Two things need attention first:** the public HungerNet Bot does not understand the webhooks this mod
   already sends (section 1.4), and an anvil can silently turn Riptide V into Riptide III (section 4.6).

---

## 1. Repository assessment

### 1.1 What exists and how the expansion attaches

| System | Today | How the expansion uses it |
|---|---|---|
| `WorldEngine` | Owns the state. Runs on the server thread (Folia: global region). Saves before notifying. | Listens through `EngineListener`. **No change.** |
| `FafRuntime` | Builds everything, ticks it, contains failures | Gets one new member, `Hardship`, ticked after `effects` |
| `GameplayModifiers` | A `volatile` snapshot read on hot paths and Folia region threads | Same pattern for a new `HardshipView` |
| `WorldEffects`, `WorldDisplay` | Abstract logic in `common`, thin platform subclasses | Same split for mobs, items and drops |
| `ConfigLoader` | Collects all problems; reload is all or nothing | Four more files and a `champions/` folder, same validation style |
| `AtomicJsonFile` | Atomic write, `.bak`, keeps corrupt files | Two new save files |
| `FafCommandHandler` | One handler for both loaders | New subcommands. Fabric's Brigadier tree is written by hand and needs matching nodes |
| `WebhookPublisher` | One queue per URL, retries | New event names, schema stays 3 |
| `PlatformScheduler` | Global, per-entity and next-tick tasks | Needs two additions: repeat for an entity, and run at a location |
| `FabricCompat` | One version seam per Minecraft era (4) | Grows most: mob class locations, ids, attributes, items |

### 1.2 Baseline, run for this plan

* `:common:test`: 101 tests, 0 failures. Generator: 30 tests, OK.
* Not run: loader builds and boot tests. They are the first step of implementation.

### 1.3 Facts about this mod that shape the design

* **Famine III and Blight keep Weakness I on every player**, and Blight also keeps Hunger I and heals at ×0.25.
  So "The Hollow inflicts Weakness" does nothing at level I, and champion health must assume weakened melee.
* **Blight is short and rare:** about 1h per visit, 0.5 visits per active day. Per-hour rates must be generous
  there or nobody will ever notice them.
* **The mod never reveals the future.** Surges must not hint at when Blight ends.
* **Existing config files are never overwritten.** A new key in `states/*.yaml` would be invisible to every
  existing server. New *files* are created automatically with their comments. This decides section 6.
* **Fabric has no Fabric API here.** Its biome-spawn helpers are unavailable, and adding the dependency
  would break the "Fabric Loader only" promise.

### 1.4 Existing problem: the bot and this mod disagree

HungerNet Bot's `master` (`ba35339`, 24 December) reads `data['state']` at the top level. This mod sends
schema 3, where it is `world.state`. State embeds would show **"Unknown"**. The bot also has no handlers for
tier or warning events, and no `notify:` settings, although this mod's README describes both.

**[C]** There is no newer bot code, so updating it is part of this work, in two steps:

1. **Repair, early (stage 2).** Read schema 3; add tier and warning embeds, the `notify:` settings and `/<bot-id> faf status`,
   all of which this mod's README already describes. Independent of the expansion. `ci/bot_receiver.py` already
   defines what the mod's boot test expects, so that is the acceptance test.
2. **New events, last (stage 11).** Embeds and `notify:` switches for surges, champions, the Mirage and bounties.

The bot is a separate repository (`HungerNet/Bot`) and gets its own branch.

---

## 2. Proposed architecture [R]

```
WorldEngine ──(EngineListener, read only)──► Hardship  (engine thread / Folia global region)
                                              ├─ SurgeClock       when a surge starts and ends
                                              ├─ EncounterClock   which player is due a champion
                                              ├─ BountyBoard      progress, rewards
                                              └─ publishes HardshipView (immutable, volatile)
                                                        │ read on any thread
   natural spawn hook ──► SpawnDirector ◄───────────────┤
   mob death hook     ──► LootDirector + KillLedger ◄───┤
   leaf drop hook     ──► AppleSwap ◄───────────────────┘
   champion tick      ──► ChampionBrain (one per champion, on the thread that owns the mob)
```

* **Decisions live in `common`; platforms only carry them out.** `SpawnDirector` returns "leave it", "make it
  Blighted", "replace with an Illusioner" or "replace with champion X". This makes probabilities, caps and
  anti-farm rules testable without Minecraft.
* **`ChampionBrain`** holds abilities, cooldowns and phases. It acts through a small interface, `ChampionBody`
  (about 15 actions: teleport, leap, shoot, apply effect, particles, sound, read distance and health). Each
  loader implements it once. No custom pathfinding: vanilla AI keeps moving the mob, so nothing depends on
  server internals on Paper.
* **`HardshipView`** holds the state's rates, already multiplied by any surge. On Folia, region threads never
  touch the engine.
* **Marking mobs and items.** Mobs carry scoreboard tags (`faf.champion.starved`, `faf.blighted`), which both
  loaders can read, so a world can still move between them. Items carry a marker inside `minecraft:custom_data`
  under `PublicBukkitValues`, where Paper keeps plugin data. Fabric writes the same shape.

### 2.1 Adding Blighted mobs and champions later [C]

**A new champion is one new file** in `champions/`, and a new Blighted mob is one line in `blighted.yaml`. Neither needs code,
as long as it uses abilities that already exist.

* **Champions are data.** A file names the base mob, health, damage, where it may appear (`land` or `water`), its weight, abilities,
  loot and weapon. The shipped champions use the same format and get no special treatment. The Mirage only adds
  `arrival: surge` and a list of phases.
* **Abilities are a shared library** with settings: `on_hit_effect`, `leap`, `volley`, `backstep`, `blink_strike`, `swap_places`,
  `pull`, `dash`, `devour`, `updraft`, `invisibility`, `decoys`. A new *kind* of ability is one Java class in `common`, and then every
  champion on every loader can use it.
* **Validation catches mistakes at load**: an unknown ability, a mob id this version lacks, or an ability the mob cannot use
  (such as `volley` without a bow) is reported with file and key. Only that champion is turned off.
* **Adding champions does not add danger.** The per-player rate decides how often one comes; the files only decide which.
* Bounties, commands, boss bars, webhooks and bot embeds use the champion's id and name, so new ones appear there by themselves.
* One file each also solves updates: existing files are never overwritten, but a champion added in a later release arrives as a
  *new* file. Turn one off with `enabled: false`; a deleted shipped file comes back.
* A boot test adds a made-up champion and Blighted mob by config alone, so this promise stays true.

### 2.2 The generator: move it into the server [R] [D10]

**It is not necessary as a separate program.** The server has never run it; it only turns targets such as "a Blight every
other day" into the chances in `balancing.yaml`. The maths is worth keeping, because those chances are hard to guess by hand.
The Python tool around it is not: it needs Python, a second configuration file and an extra step before every reload.

| | Today | Proposed |
|---|---|---|
| Owner edits | `generator/targets.yaml`, runs Python, then `/faf reload` | `balancing.yaml`, then `/faf reload` |
| `balancing.yaml` holds | Derived chances | The targets themselves |
| Report | `generator/reports/*.md` | `/faf balance`: expected time per state, Blights per day, tiers, surges, days per Mirage |
| Preview | `analyze.py` | `/faf balance check`: reads the files without applying them |
| Needs | Python 3.10 and `ruamel.yaml` | Nothing |

```yaml
# balancing.yaml (excerpt, new form)
blights-per-day: 0.5
balance-to-plenty: 40%
states:
  famine_1: { average-duration: 1h 30m, evaluation: { min: 10m, typical: 15m, max: 20m }, memory: 2.5 }
```

* **Existing files keep working.** The current form (`change`, `to`, `tiers`) stays valid and is used exactly as written. Nobody is migrated.
* **Players notice nothing.** The world still gets the same chances and draws every evaluation at that moment.
* The solver takes 0.2 s in Python for the shipped targets, and it runs only at startup and reload.
* An unreachable target uses the closest possible value and warns, as the generator does now.
* The Python tool is deleted only after the Java version gives the same rounded values for the shipped targets and a spread of others. A seeded
  simulation moves to the Java tests.
* **The new features need no generator.** Their timings are plain settings; `/faf balance` shows what they add up to.

### 2.3 Persistence

| File (in `<world>/feastandfamine/`) | Contents |
|---|---|
| `hardship.json` (new) | Running surge and time left, surge cooldown, hardship number, champion lifetimes |
| `bounties.json` (new) | Per player: progress, completions, unclaimed rewards |
| `state.json`, `players.json` | Unchanged formats, so going back to 1.0 stays possible |

`hardship.json` never stores a future surge, only one that has begun. This keeps the "nothing about the
future is stored" rule. Bounty progress is saved with the autosave and immediately on completion.

---

## 3. Feature specifications

### 3.1 Severity

Every number is set per state: `famine_1`, `famine_2`, `famine_3`, `blight`. Balance and Plenty have no hardship
features **[C]**. A surge multiplies Blight's numbers.

### 3.2 Blighted Creatures

* **[C]** Rare, enhanced, visually distinct, more common as famine deepens.
* **[R]** A natural spawn of a listed type becomes Blighted in place. It keeps its species.
* **[R]** ×2 health, +40% damage, +10% speed, and one random trait: *Ravenous* (inflicts Hunger II), *Ashen*
  (fire-proof, burns attackers), *Swift*, or *Bulwark* (knockback-proof, slower).
* **[R]** Look: dark red name shown when aimed at, sparse ash particles, slightly larger (`scale` attribute).
  No permanent glow, because it would reveal every mob through walls.
* **[R]** Creepers are excluded by default: an enhanced creeper mostly means more destroyed builds.

### 3.3 Ordinary Illusioners

* **[C]** Spawn naturally in Blight only, uncommon, normal identity.
* **[R]** 2% of natural hostile spawns on land in the Overworld are *replaced* by an Illusioner. Vanilla already has
  a spawn rule for them (same as other monsters) but no biome lists them, which is why they never appear.
* **[R]** Two corrections: a naturally finalized illager has a 6% chance to become a raid captain with an ominous
  banner, and may join raids. Both are turned off for these spawns.
* **[R]** The vanilla Illusioner has an **empty loot table**, so killing one gives only XP. The bonus pool gives them
  a modest drop (arrows, emeralds, sometimes an enchanted bow).

### 3.4 Loot from ordinary hostile mobs

**Better existing rare drops [C].** After a mob dies normally, the mod makes one extra roll with chance
`vanilla chance × (multiplier − 1)`. The expected total is exactly `multiplier ×` vanilla, the looting bonus is included,
and datapack loot tables are left alone.

The vanilla rare drops, read from the game data:

| Mob | Drop | Vanilla chance (per Looting level) |
|---|---|---|
| Zombie, Husk, Zombie Villager | iron, carrot or potato | 2.5% (+1%) |
| Drowned | copper ingot | 11% (+2%) |
| Wither Skeleton | skull | 2.5% (+1%) |
| Zombified Piglin | gold ingot | 2.5% (+1%) |
| Guardian, Elder Guardian | random fish | 2.5% (+1%) |
| Shulker | shell | 50% (+6.25%) |
| Any mob with vanilla gear (tridents, bows) | its equipment | 8.5% (+1%) |

Skeletons, creepers, spiders and endermen have **no** rare drop in vanilla. For them only the next mechanism applies.

**Additional rare drops [C].** A separate chance to drop one item from a weighted pool (section 5.3).

Rules for both **[R]**: the player must have hurt the mob recently (vanilla's own rule for rare drops); mobs from
spawners, trial spawners, spawn eggs and slime splits give nothing extra; the `mob_drops` game rule is respected; farm
damping applies (section 8.1).

### 3.5 Blight Surges

* **[C]** Unpredictable, configurable duration and frequency, cooldown, clearly announced, clean end.
* **[R]** Each minute of Blight, after the first 5 minutes, has a 6% chance to start one. A surge lasts 6 to 10
  minutes, then rests for at least 20. It has its own clock and never touches evaluations.
* **[R]** During a surge: Blighted share ×2, champion rate ×3, rare-drop multiplier ×1.4, bonus loot ×1.5, and some natural
  spawns arrive with one companion of the same kind.
* **[R]** Players see a title, sound, a second boss bar that drains with the time left, and ash particles. It uses
  the existing channels, so `/faf settings bossbar` applies.
* **[R]** No surge starts while a change is pending, the same rule tiers follow. If Blight ends mid-surge, the
  surge closes first with its own message, then the arrival message follows.
* **[R] Not in Famine III.** Blight should be the only place this happens. The setting exists per state, so an owner
  can turn it on. **[D3]**

### 3.6 Bounties of the Blight

* **[C]** Optional, per player, persistent, configurable, rewarded, with a command and notifications.
* **[R] A bounty can be completed once per hardship.** A hardship runs from Balance ending in famine until
  Balance returns. This ties rewards to the world's rhythm, so no farm can multiply them.
* **[R]** Progress counts only in the states a bounty lists. Unfinished progress is **kept** for the next hardship,
  because Blight is rare and losing 9 of 10 kills to bad luck feels terrible.
* **[R]** Shared fights: everyone who dealt at least 10% of a champion's health gets credit.
* **[R]** Rewards go to the inventory. If it is full or the player is offline, they wait for `/faf bounties claim`.
  Nothing is dropped on the ground.

| Bounty | Objective | Counts in | Reward |
|---|---|---|---|
| Cull the Blighted | 10 Blighted Creatures | Famine I+ | 3 diamonds, 1 golden apple |
| Named Prey | 1 champion | Famine I+ | 5 diamonds, 1 enchanted book |
| Ride the Surge | 8 eligible kills in one surge | Blight | 2 golden apples, 16 XP bottles |
| Three Crowns | 3 *different* champions | Famine II+ | 1 netherite scrap, 8 diamonds |
| Shatter the Mirage | Defeat The Mirage | Blight | 1 enchanted golden apple, 1 netherite ingot |

"Ride the Surge" needs kills, so standing in a safe room for 8 minutes earns nothing.

### 3.7 Golden apples in Plenty

* **[C]** Plenty only; replaces an apple that already dropped; configurable.
* **[R]** The swap happens **after** vanilla has rolled its drops. Fortune therefore helps through the apple chance,
  and shears or Silk Touch give leaves and no apple, all without special handling.
* **[R] Include dark oak.** Its loot table is identical to oak's except for the leaf and sapling. The list is configurable.
* **The 5% starting point is very rare in practice.** An oak leaf drops an apple 0.5% of the time, so:

| Replacement chance | Golden apples per leaf | With Fortune III |
|---|---|---|
| 5% | 1 in 4,000 | 1 in 2,400 |
| 10% | 1 in 2,000 | 1 in 1,200 |

  At roughly 50 leaves per oak, 5% means about 80 trees each. The default is therefore 10% **[C]**.
* Covers breaking by hand and natural decay on every platform. Leaves destroyed by explosions or pistons also count on
  Fabric but not on Paper, which has no event that exposes those drops. Harmless, and documented.

---

## 4. Champion designs

### 4.1 Rules for all champions [R]

* **Arrival.** The encounter clock marks a player as "due". The next natural monster spawn near them, within
  10 minutes, becomes the champion: water gives The Drowned King, land gives one of the other four. If nothing
  spawns (a lit base, daylight), the encounter lapses. Staying safe is allowed and simply earns nothing.
* **"Really playing"** means survival mode and movement or combat within 5 minutes. AFK players are never due.
* **Presence.** Named boss bar within 48 blocks, arrival sound and message for players within 64. No server-wide
  message, except for The Mirage.
* **Scaling.** +30% health per extra nearby player, up to 5.
* **No cheap kills.** One hit removes at most 20% of maximum health. The unique weapon only rolls if players dealt at
  least half the damage. Champions ignore boats and minecarts, cannot suffocate or drown, and helmets stop daylight burning.
* **No safe perch.** If it cannot reach its target for 8 seconds it relocates next to them. After 30 seconds without a
  fight it heals.
* **Lifetime.** 20 minutes, then it leaves without loot. At most 4 alive on the server and 1 per player.
* **Their gear never drops** through vanilla's equipment roll. The unique weapon is a separate, single roll.
* **Every kill pays something**: a guaranteed drop from the champion pool, so bad luck is never an empty fight.

### 4.2 The five champions

| | The Starved | The Withered Archer | The Hollow | The Drowned King |
|---|---|---|---|---|
| Base **[C]** | Zombie | Skeleton | Enderman | Drowned |
| Health / melee | 80 / 7 | 60 / ranged 6 | 100 / 9 | 100 / 8, trident 9 |
| Signature **[C]** | Hunger II, 8s, per hit | Arrows inflict Wither II, 5s | Weakness **II**, 4s | Stronger in water |
| Ability 1 **[R]** | *Lunge*: leaps when 5–12 blocks away | *Volley*: 3 arrows after a 1s draw | *Blink strike*: appears behind you, 0.75s tell | *Undertow*: pulls swimmers towards him |
| Ability 2 **[R]** | *Devour*: hits on hungry players (food ≤ 6) heal him | *Backstep*: leaps away in melee | *Unravel*: swaps places with you once at 50% | *Tidal rush*: dashes in water |
| Counterplay | Eat before the fight | Break line of sight, close in | Step aside on the sound; Weakness II is short | Fight him on land |
| Unique weapon **[C]** | Famine's Fang | Bow of Decay | Voidrender | Tidebreaker |

**The Barren Gale** (Breeze **[C]**, name **[R]** **[D11]**): the wind that crosses empty fields once the harvest is gone.

| | |
|---|---|
| Health / damage | 90 / wind charges hit for 6 |
| Signature | **Arrows and other projectiles bounce back**, which every Breeze does in vanilla. It must be fought up close |
| *Updraft* **[R]** | After a 1s swirl of dust, throws nearby players about 8 blocks up |
| *Dust Devil* **[R]** | Pulls players in for 3s, then bursts outwards |
| Counterplay | Step out of the swirl, or **ride the Updraft with a mace** and strike on the way down |
| Unique weapon **[C]** | **Windfall**, a mace with Wind Burst V |

Breezes normally appear only in trial chambers, so this one takes the place of a natural land spawn. Its wind charges can flip levers and open
doors, as in vanilla, but break nothing.

*Names.* "Windfall" is both a strike from the wind and an unexpected fortune, which is this expansion's whole idea. Alternatives:
The Last Breath, The Dust Sovereign; Skyfall, Dustfall.

The Hollow uses Weakness **II** **[C]** because level I is already on everyone in Famine III and Blight. It attacks without being
looked at. Every ability has a visible or audible warning.

### 4.3 The Mirage (Blight only) [C]

**Arrival [R].** When a surge begins, there is a 60% chance that The Mirage comes with it, at most once per Blight.
That is about one every 3 active days.
It is announced to the whole server without coordinates; its boss bar appears within 96 blocks. **[D2]**

250 health, +30% per extra nearby player. Three phases:

| Phase | Health | Behaviour |
|---|---|---|
| *Reflection* | 100–66% | Turns invisible. The vanilla client then draws several shifting copies by itself. Fires Mirage volleys. |
| *Deception* | 66–33% | Summons 3 decoys that look and act like it. They have 1 health, deal little damage and drop nothing. Every 12s it trades places with one. |
| *Shattered* | 33–0% | 4 decoys, faster volleys, and brief Blindness (3s, with a tell). Its death breaks every decoy. |

* **Fair deception.** Only the real one leaves drifting ash and casts a full-volume spell sound. A watchful player can
  always tell, a careless one cannot.
* Vanilla's own blindness spell lasts 20 seconds, works once per target, and only where regional difficulty is high. The
  Mirage uses its own shorter one.
* **When Blight ends,** a Mirage in combat stays for up to 3 minutes, then fades without loot. One not in combat fades at once.

### 4.4 Unique weapons

**[C]** Unique names, descriptions, strong enchantments, rare configurable drops, Riptide V.
**[R]** exact enchantments. All also have Unbreaking V and Mending.

| Weapon | Item | Enchantments | What it feels like |
|---|---|---|---|
| Famine's Fang | Netherite sword | Sharpness VII, Looting IV | The hunter's sword: best loot |
| Bow of Decay | Bow | Power VII, Punch III, Infinity | One heavy, accurate arrow |
| Voidrender | Netherite sword | Sharpness VI, Sweeping Edge V, Knockback II, +1 block reach | Holds a crowd at a distance |
| Tidebreaker | Trident | **Riptide V**, Impaling VII | Movement: 1.5× the launch of Riptide III |
| Windfall | Mace | **Wind Burst V**, Density V | Strike, fly about 38 blocks up, strike again |
| Mirage Bow | Bow | **Multishot**, Power VI, Piercing II, Infinity | One shot becomes three |

Lore names the champion and gives one line of story. There is no resource pack and no custom code behind the weapons. **[D4]**

### 4.5 Do enchantments above the vanilla limit work?

Yes, on every supported version. The game stores levels 1–255 and the effects are formulas:

| Enchantment | Vanilla max | Proposed | Real effect |
|---|---|---|---|
| Riptide | III: launch 3.0 | V: launch **4.5** | Client and server compute it alike. Far below the server's "moved too quickly" limit |
| Sharpness | V: +3.0 | VII: +4.0 | Modest |
| Power | V | VII | About +20% arrow damage |
| Impaling | V: +12.5 | VII: +17.5 | Strong, but only against aquatic mobs |
| Sweeping Edge | III: 75% | V: 83% | Modest |
| Wind Burst | III: launch 2.2 | V: launch **2.9** | See below |
| Unbreaking | III: 75% | V: 83% of uses free | Useful |

* **Wind Burst V** launches at 2.9 instead of 2.2: about 38 blocks up instead of 24, by calculation. Vanilla's formula already covers levels
  above III. If you miss, landing no lower than where you last struck does no fall damage; landing lower does.
* Windfall keeps Density at its vanilla maximum on purpose. A strike after a full bounce already does about 150 damage before armour
  (vanilla's best mace: about 100). Champions are protected by the 20% limit per hit; other players are not.
* Riptide has three sounds. The game picks the last for higher levels, so V is safe.
* The client has level names up to X. The configuration therefore accepts 1–10.
* **Multishot works on an ordinary bow**: the bow and crossbow share that code in every version checked.
* Infinity with Mending, and Multishot with Piercing, normally exclude each other. Setting them directly works; only
  anvils and tables enforce it.
* A trident with Riptide cannot be thrown. Tidebreaker is for movement and melee. That is vanilla behaviour.
* Third-party anti-cheat plugins may dislike Riptide V. The README will say so.

### 4.6 The anvil problem

If a player combines Tidebreaker with another Riptide trident, vanilla clamps the result to the normal maximum:
**Riptide V becomes III.** The same happens to Windfall's Wind Burst V, or a Power VII bow with a Power V book.

**[C]** A small guard for all the unique weapons: the anvil result keeps the original level when it was higher. It never
raises a level. A grindstone still removes everything, as it does for any item.

---

## 5. Balancing proposal

### 5.1 Rates per state

| | Famine I | Famine II | Famine III | Blight | During a surge |
|---|---|---|---|---|---|
| Blighted share of natural hostile spawns | 2% | 4% | 7% | 12% | 24% |
| Champions per player-hour | 0.10 | 0.20 | 0.40 | 0.80 | 2.4 |
| Existing rare drops | ×1.25 | ×1.5 | ×2.0 | ×2.5 | ×3.5 |
| Bonus drop chance per kill | 0.4% | 0.8% | 1.5% | 3% | 4.5% |
| Unique weapon chance per champion | 16% | 20% | 24% | 30% | 30% |
| Illusioners | – | – | – | 2% | 2% |

The Mirage drops the Mirage Bow 50% of the time.

The weapon chances are double those of revision 1 **[D12]**. With a fifth weapon and a more common Mirage, a small server would otherwise
see the ultimate boss's bow far more often than any ordinary champion's weapon.

### 5.2 What that means in play

From 6,000 simulated days of the shipped `balancing.yaml`, using the generator's own model:

* 86% of Blights have at least one surge; the average is 1.5. The first typically starts 14 minutes in.
* Surges fill 18% of Blight.
* The Mirage comes in 62% of Blights, about **once every 3 active days** (revision 1: every 6).

| Constantly playing | Champions per day | Unique weapons per day | Each of the five weapons |
|---|---|---|---|
| 1 player | 1.6 | 0.2 | one per 23 days |
| 4 players | 6 | 0.9 | one per 6 days |
| 10 players | 16 | 2.2 | one per 2 days |

A Mirage Bow appears about every 10 active days (revision 1: every 27), regardless of player count.

To make the Mirage more common still, raise `mirage:`. At 100% it comes about every 2.3 days. Beyond that it needs more Blights or
an appearance outside surges.

These use **assumptions, not measurements**: 60% of champions and Mirages are defeated, the five champions are equally likely, and a "day" is 24 hours
of active time with that many players engaged throughout. Most servers will see fewer. **[D5]**

At an assumed 90 kills an hour, a player finds a bonus item about once per 3 hours in Famine I, 3 per hour in Blight,
and 4 per hour in a surge.

### 5.3 Bonus loot pool (weights)

| Weight | Items | From |
|---|---|---|
| 50 | 2–5 iron, 2–4 gold, 1–3 emeralds, 4 XP bottles | Famine I |
| 30 | 1 diamond, 1 golden apple, enchanted book (levels 15–25) | Famine II |
| 15 | 2 diamonds, enchanted book (level 30), enchanted diamond tool, worn | Famine III |
| 4 | Netherite scrap, totem of undying | Blight |
| 1 | Enchanted golden apple | Blight |

### 5.4 Keeping Plenty worthwhile

* Nothing dangerous or rewarding from this plan happens in Balance or Plenty, except golden apples.
* The bonus pool contains **no building blocks, no crops and no bulk resources**. Blight pays in treasure, Plenty in supply.
* Food effects are untouched: in Blight a meal restores half, in Plenty a quarter more. Preparing in Plenty is what makes
  hunting in Blight possible, and golden apples link the two directly.
* Hardship is 29% of active time, Blight alone 2%.

---

## 6. Configuration proposal [R]

Four new files and one new folder. Existing servers get them automatically, with comments, on first start.

| File | Contents |
|---|---|
| `hardship.yaml` | Blighted share, Illusioners, champion rate per state, surges, caps |
| `blighted.yaml` | Which mobs can be Blighted, their traits and strength |
| `champions/<id>.yaml` | One file per champion: base mob, health, damage, abilities, weapon, messages |
| `loot.yaml` | Rare-drop multipliers, bonus pool, golden apples, farm damping |
| `bounties.yaml` | Objectives, states, rewards, messages |

```yaml
# hardship.yaml (excerpt)
enabled: true
worlds: [ "minecraft:overworld" ]
states:
  famine_3: { blighted: 7%,  champions-per-hour: 0.4 }
  blight:   { blighted: 12%, champions-per-hour: 0.8, illusioners: 2% }
surge:
  states: [ blight ]
  quiet-start: 5m
  chance-per-minute: 6%
  duration: { min: 6m, typical: 8m, max: 10m }
  cooldown: 20m
  multipliers: { blighted: 2, champions: 3, rare-drops: 1.4, bonus-drops: 1.5 }
  mirage: 60%
  start: { chat: "{prefix}&4The Blight surges!", title: "&4Blight Surge" }
limits: { champions: 4, blighted-per-player: 10, blighted: 60 }
```
```yaml
# champions/barren_gale.yaml: a complete champion
enabled: true
name: "&eThe Barren Gale"
mob: "minecraft:breeze"
appears: land
weight: 1
health: 90
damage: 6
abilities:
  updraft: { cooldown: 14s, warning: 1s, height: 8 }
  pull:    { cooldown: 20s, duration: 3s, range: 8, burst: true }
weapon:
  name: "&eWindfall"
  item: "minecraft:mace"
  lore: [ "&7What the wind takes, it may return." ]
  enchantments: { wind_burst: 5, density: 5, unbreaking: 5, mending: 1 }
  chance: { famine_1: 16%, famine_2: 20%, famine_3: 24%, blight: 30% }
```
```yaml
# blighted.yaml (excerpt): add a mob by adding a line
strength: { health: 2.0, damage: 1.4, speed: 1.1 }
mobs:
  "minecraft:zombie": {}
  "minecraft:spider": { traits: [ swift, ravenous ] }
  "minecraft:witch":  { health: 1.5 }
```
```yaml
# loot.yaml (excerpt)
golden-apples: { chance: 10%, leaves: [ "minecraft:oak_leaves", "minecraft:dark_oak_leaves" ] }
rare-drops:    { famine_1: 1.25, famine_2: 1.5, famine_3: 2.0, blight: 2.5 }
farm-damping:  { window: 10m, full-value-kills: 25, no-value-kills: 60 }
```

* Durations need units, chances are percentages, messages use the existing format. Mistakes are reported with file and key.
* **Unknown ids are a warning, not an error**, as with potion effects today. Shipped defaults use only ids that exist in every
  supported version, because CI checks that they load without warnings.
* **A broken gameplay file must not stop the world.** Today any invalid file at *startup* freezes the world on neutral values.
  For the new files I propose: that feature turns off with an error, and the world runs on. `/faf reload` stays all or nothing.
* Each feature has its own `enabled` switch.

### Commands and permissions

| Command | Permission | Default |
|---|---|---|
| `/faf bounties [claim]` | `bounties` | 0 (everyone) |
| `/faf surge [query \| start \| stop]` | `surge` | 2 |
| `/faf champion spawn <champion>`, `/faf champion weapon <champion> [player]` | `champion` | 3 |
| `/faf balance [check]` | `debug` | 3 |
| `/faf debug hardship` | `debug` | 3 |

`/faf info` gains a line on what the current state makes possible, without numbers. Rates appear only in debug.

### Webhooks

New events, additive in schema 3, each with the usual `world` block: `faf_surge_started`, `faf_surge_ended`,
`faf_champion_defeated`, `faf_mirage_appeared`, `faf_bounty_completed`. No coordinates and no chances. Old receivers accept and
ignore unknown events; I checked HungerCore's server. An endpoint with an empty `events:` list will start receiving them.

---

## 7. Compatibility assessment

### 7.1 Checked in the real code

Server code of **1.21.1, 1.21.11, 26.1.2 and 26.4**, vanilla data of these and 26.3, and Paper, Folia and Purpur sources.
Not inspected: 26.2 and 26.4.1 code, and 26.3 code. Nothing was run in a live server.

| Finding | Consequence |
|---|---|
| Loot-table JSON changed between 1.21.11 and 26.3 (`conditions` → `condition`, `functions` → `modifier`) | **No datapack overrides.** Drops are adjusted in code |
| Mob classes moved (`monster.Illusioner` → `monster.illager.Illusioner`; `EnderMan` → `Enderman`) | Shared Fabric code cannot name them; they go through `FabricCompat` |
| `Mob.dropCustomDeathLoot(level, source, killedByPlayer)` is the same in all four | One Fabric hook for all loot. It already respects `mob_drops` |
| All leaf drops pass through `state.getDrops(...)` | One Fabric hook for golden apples |
| Natural spawning finalizes a mob, then calls `addFreshEntityWithPassengers` in all four | One Fabric hook point. The spawn-reason type was renamed after 1.21.1 |
| The spin launch, multishot and piercing formulas agree in all four | One weapon design for every version |
| Attribute ids lost their prefix after 1.21.1 | Config uses plain words (`health`, `damage`), not ids |

### 7.2 By platform

| Need | Fabric | Paper / Purpur / Folia |
|---|---|---|
| Natural spawns | Mixin in `NaturalSpawner` | `CreatureSpawnEvent`, reason `NATURAL` |
| Drops | Mixin in `Mob` | `EntityDeathEvent` |
| Apples, broken by hand | Mixin on block drops | `BlockDropItemEvent` |
| Apples, decay | Same mixin | `LeavesDecayEvent` paired with the item spawn that follows it in the same call |
| Champions | Per-tick hook on tagged mobs | Entity scheduler |
| Breeze, mace, Wind Burst | In every supported version | In every supported version |
| Anvil guard | Mixin in `AnvilMenu` | `PrepareAnvilEvent` |

* **Paper mob cap.** By default Paper does not count plugin-spawned mobs. Replacements therefore spawn with reason `NATURAL`, and
  the mod keeps its own caps.
* **Folia.** A champion, its decoys and its abilities run on the region that owns it. Targets in another region are ignored that
  tick. Deaths hand bounty credit to the global region. Counters used by several regions are concurrent.
* **Purpur** can override mob attributes in its own config. Champion values are applied after that and win.
* **1.21.1** stays Fabric only, as today.
* **Other plugins.** Hooks run late and skip cancelled events, so region protection wins. Mob-stacking plugins are the likeliest
  conflict: a stacked Blighted mob counts once. Documented.

---

## 8. Performance and exploit analysis

### 8.1 Exploits

| Abuse | Answer |
|---|---|
| Mob farm for champions | Champions follow players' time, not spawn counts |
| Mob farm for bonus loot | *Farm damping*: per player and 32-block area, the first 25 kills in 10 minutes count fully, fading to nothing at 60. Vanilla drops are never reduced |
| Spawner grinding | Spawner, trial-spawner and egg mobs give nothing extra |
| AFK players | Not due for champions; bounties need kills |
| Lava, fall or golem kills | Need a recent player hit; unique weapons need half the damage from players |
| Trapping or pillaring | Relocation, no boats, healing out of combat, damage cap per hit |
| Second accounts for bounties | Once per hardship per account, 10% damage for credit. Multiple real accounts cannot be fully prevented |
| Reconnecting or restarting to reroll | The encounter clock has no memory, so there is nothing to reroll. Surge cooldowns and champion lifetimes persist |
| Admin `/faf state set` toggling to repeat bounties | An admin-made hardship does not reset bounties unless it lasts 10 minutes |
| Riptide V for travel | Intended reward; still needs water or rain |

### 8.2 Performance

* Spawn hook: one snapshot read and one random number for most spawns. In Balance and Plenty it returns immediately.
* Champions think every 5 ticks. With caps, at most 4 champions, 1 Mirage and 4 decoys are active.
* Blighted mobs have no per-tick logic beyond sparse particles for nearby players.
* Surge companions respect the mob cap and stop when the server's tick time exceeds 45 ms.
* **Target:** under 0.5 ms per tick in a surge with 20 players. To be measured, not assumed.

---

## 9. Testing strategy

| Level | What |
|---|---|
| **Balancing** | The Java solver gives the same rounded values as the Python one before that is deleted; old-form files behave exactly as before |
| **Extension** | A made-up champion and Blighted mob, added by config alone, spawn on every loader |
| **Unit** (`common`, no Minecraft) | Every rate against a seeded run; caps; farm damping; surge start, cooldown, save and resume; no surge while a change is pending; bounty credit, once per hardship, unclaimed rewards; every config error message; shipped files valid; each ability's timing with a fake `ChampionBody` |
| **Concurrency** | Many threads claiming the same due champion: exactly one wins |
| **Boot test** (every loader and version in CI) | Shipped files load without warnings; each champion spawns with the right health; each weapon has the exact enchantments, **including Riptide V and Wind Burst V after a restart**; a surge starts, shows its boss bar and ends; a surge survives a restart |
| **With the test player** | Kill credit through vanilla `/damage … by <player>`; loot at 100% configured chance; golden apple only in Plenty and never with shears; bounty progress after a reconnect; anvil keeps Riptide V and Wind Burst V |
| **Load** | 200 mobs and a surge on Paper and Folia, comparing tick time with the feature on and off |
| **By hand** | The feel of each fight, the Mirage's fairness, the launches of Riptide V and Wind Burst V. Automation cannot judge these |

---

## 10. Implementation roadmap

Each stage ends releasable, with its tests, docs and changelog. Later features stay disabled until their stage lands.

| # | Stage | Needs | Accepted when |
|---|---|---|---|
| 0 | Baseline: build and boot-test the current jar | – | CI matrix green before any change |
| 1 | Balancing inside the server; remove the Python generator | 0, D10 | Same values as Python; old files unchanged; `/faf balance` works |
| 2 | HungerNet Bot repair for schema 3 (`HungerNet/Bot`) | – | The boot test's bot check passes: state, tier and warning embeds |
| 3 | Foundation: new files, `HardshipView`, saves, commands, failure isolation | 0 | Old folder upgrades cleanly; a broken `loot.yaml` does not stop the world |
| 4 | Loot and golden apples | 3 | Correct on every loader; damping proven |
| 5 | Unique weapons and anvil guard | 3 | All six correct on every version, also after a restart and an anvil |
| 6 | Blighted Creatures and Illusioners | 3, 4 | Rates within tolerance; none in Balance or Plenty; caps hold; a mob added by config works |
| 7 | Ability library and five champions | 5, 6 | Every ability works on every loader; no Folia thread errors; a champion added by config works |
| 8 | Blight Surges | 6, 7 | Start, end, restart and state change all clean; load target met |
| 9 | The Mirage | 8 | Three phases; decoys never drop loot or outlive it |
| 10 | Bounties | 7, 8, 9 | Progress survives restarts; no double rewards |
| 11 | New webhooks and their bot embeds, final balance report | 2, 10 | The real bot shows each event |

Stage 4 comes early on purpose: it is small, useful alone, and proves every hook on all versions before the hard parts.
Stage 7 carries the most risk.

### Main risks

| Risk | Mitigation |
|---|---|
| Champion behaviour differs between Paper and Fabric | One `ChampionBrain`; loaders only carry out actions |
| Fabric hooks differ in uninspected versions (26.2, 26.3, 26.4.1) | `defaultRequire: 1` fails at boot; CI covers every version |
| Numbers feel wrong with real players | Everything is configurable; `/faf debug hardship` shows live counts |
| Blight becomes "log on for loot" and drowns out the survival theme | Treasure only, no supplies; hunger effects untouched |

---

## 11. Decisions

**Answered:** D6, golden apples at 10%. D9, there is no newer bot code; the update is part of this work.

**Open.** If you approve without comment, the defaults apply.

| # | Question | Default |
|---|---|---|
| **D1** | Where can champions and Blighted Creatures appear? | Overworld only. The Nether and End have strong farms and their own danger |
| **D2** | Can The Mirage appear without a surge? | No. The surge is its entrance |
| **D3** | Weaker surges in Famine III? | No, but available in the config |
| **D4** | Should weapons have special powers beyond enchantments (such as Bow of Decay applying Wither)? | No. Plain items are reliable and survive uninstalling. Powers can be added later without replacing them |
| **D5** | You asked for a more common Mirage. Is about every 3 active days, with its bow about every 10, right? | Yes |
| **D7** | May champions break or place blocks? | Never |
| **D8** | Do Blighted Creatures and champions still alive when famine ends stay? | They stay, but Blighted Creatures no longer give extra loot. A champion already in a fight keeps its loot; any other leaves |
| **D10** | Move the generator's maths into the server and delete the Python tool? | Yes |
| **D11** | Names for the Breeze champion and its mace? | The Barren Gale and Windfall |
| **D12** | Double the other champions' weapon chances, to 16–30%? | Yes |

---

## 12. Not included

Custom models or textures, new blocks or dimensions, changes to the state graph, world-state effects on crops, and
NeoForge support.
