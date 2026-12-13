# Feast & Famine generator: Generate

Configuration: `autogen/FeastAndFamine`

Generate solved the targets in `targets.yaml` and wrote `balancing.yaml`. Everything below was measured on the file **as written** (rounded values).

balancing.yaml: unchanged (already up to date)

## Targets

| | Target | Achieved | |
|---|---|---|---|
| Plenty: average visit | 1h 30m | 1h 30m | on target |
| Balance: average visit | 3h | 2h 59m | on target |
| Famine I: average visit | 1h 30m | 1h 30m | on target |
| Famine II: average visit | 1h | 1h | on target |
| Famine III: average visit | 45m | 44m 58s | on target |
| Blight: average visit | 1h | 59m 59s | on target |
| Balance changes that go to Plenty | 40% | 40% | on target |
| Blights per day | 0.5 | 0.500 | on target |

Solved famine worsen share: 56.1% of each famine stage's changes go one stage deeper (times `worsen-weight`); the rest recover to Balance.

## States

| State | Waits between evaluations | Chance of change | Average visit | p10 / median / p90 | Evaluations per visit | Share of time | Visits per day |
|---|---|---|---|---|---|---|---|
| Plenty | 15m to 25m, usually about 20m | 11.4%, +5.2% per hold, up to 34.5% | 1h 30m | 23m 13s / 1h 20m / 2h 42m | 4.45 | 11.8% | 1.89 |
| Balance | 15m to 25m, usually about 20m | 5.4%, +1.2% per hold, up to 16.1% | 2h 59m | 42m 56s / 2h 36m / 5h 45m | 8.95 | 59% | 4.72 |
| Famine I | 10m to 20m, usually about 15m | 9.5%, +2.4% per hold, up to 23.8% | 1h 30m | 26m 32s / 1h 17m / 2h 48m | 5.93 | 17.7% | 2.83 |
| Famine II | 8m to 15m, usually about 11m | 10.7%, +3.1% per hold, up to 27% | 1h | 14m 29s / 52m 26s / 1h 52m | 5.28 | 6.6% | 1.59 |
| Famine III | 5m to 10m, usually about 7m | 9.3%, +2.2% per hold, up to 22.9% | 44m 58s | 13m 34s / 38m 31s / 1h 24m | 6.13 | 2.8% | 0.89 |
| Blight | 10m to 20m, usually about 15m | 17.2%, +4.4% per hold, up to 34.4% | 59m 59s | 16m 32s / 50m 31s / 1h 52m | 3.93 | 2.1% | 0.50 |

## Where each state goes

| From | To (share of its changes) |
|---|---|
| Plenty | Balance 100% |
| Balance | Plenty 40%, Famine I 60% |
| Famine I | Balance 43.9%, Famine II 56.1% |
| Famine II | Balance 43.9%, Famine III 56.1% |
| Famine III | Balance 43.9%, Blight 56.1% |
| Blight | Balance 100% |

## Tiers (Balance and Plenty)

How old visits get. A visit is in tier_1 until its first evaluation, tier_2 until its second, then tier_3 until it ends. *Share of the visit* counts waits, not the warning at the end.

| State | Tier | Name | Visits that reach it | Share of the visit |
|---|---|---|---|---|
| Plenty | tier_1 | Bountiful | 100% | 22.5% |
|  | tier_2 | Waning | 88.6% | 19.9% |
|  | tier_3 | Fragile | 73.9% | 57.7% |
| Balance | tier_1 | Settled | 100% | 11.2% |
|  | tier_2 | Restless | 94.6% | 10.6% |
|  | tier_3 | Crossroads | 88.4% | 78.2% |

## World

* Blights per day: **0.500** (simulated over 3650 days: 0.513; 43.1% of days see one begin)
* Famines per day: 2.83; a famine lasts 2h 28m on average (Famine I until Balance returns, Blight included), one in ten lasts longer than 4h 34m
* A famine reaches Blight: 17.7%
* Famine stages that worsen rather than recover: Famine I 56.1%, Famine II 56.1%, Famine III 56.1%

## Reading this

* All time is **active server time**: a stopped or paused server does not move the world.
* *Average visit* includes the transition warning delay at the end of the visit.
* *Chance of change* is per evaluation. It rises with every evaluation the state holds (its memory) and never depends on where the change goes.
* Exact values come from the semi-Markov model; p10/median/p90 and the simulated figures come from a seeded Monte Carlo of the mod's own loop, so they repeat run to run.
* Players never see any of these numbers.
