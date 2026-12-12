# Feast & Famine generator: Generate

Configuration: `autogen/FeastAndFamine`

Generate solved the targets in `targets.yaml` and wrote each state's `evaluation` timing and every phase's `chances`. Everything below was measured on the files **as written** (rounded values).

Files changed: none (already up to date)

## Targets

| | Target | Achieved | |
|---|---|---|---|
| Plenty: average visit | 30m | 29m 59s | on target |
| Plenty: evaluations per visit | 4.5 | 4.50 | on target |
| Balance: average visit | 55m | 55m 4s | on target |
| Balance: evaluations per visit | 5 | 5.00 | on target |
| Famine I: average visit | 25m | 24m 59s | on target |
| Famine I: evaluations per visit | 3 | 3.00 | on target |
| Famine II: average visit | 15m | 15m 1s | on target |
| Famine II: evaluations per visit | 2 | 2.00 | on target |
| Famine III: average visit | 10m | 10m 1s | on target |
| Famine III: evaluations per visit | 2 | 2.00 | on target |
| Blight: average visit | 25m | 24m 58s | on target |
| Blight: evaluations per visit | 4 | 4.00 | on target |
| Balance changes that go to Plenty | 45% | 45% | on target |
| Blights per day | 0.5 | 0.500 | on target |

Solved famine worsen share: 38% of each famine stage's changes go one stage deeper (times `worsen-weight`).

## States

| State | Phases | Waits between evaluations | Average visit | p10 / median / p90 | Evaluations per visit | Reaches final phase | Share of time | Visits per day |
|---|---|---|---|---|---|---|---|---|
| Plenty | 5 | 4m 50s to 8m 2s, usually about 6m 26s | 29m 59s | 8m 42s / 27m 25s / 50m 52s | 4.50 | 45.5% | 15.5% | 7.45 |
| Balance | 5 | 8m 38s to 12m 58s, usually about 10m 48s | 55m 4s | 20m 51s / 52m 20s / 1h 37m | 5.00 | 50.8% | 63.3% | 16.55 |
| Famine I | 4 | 5m 35s to 10m 23s, usually about 7m 59s | 24m 59s | 8m 52s / 23m 46s / 43m 3s | 3.00 | 33.8% | 15.8% | 9.10 |
| Famine II | 4 | 4m 53s to 9m 5s, usually about 6m 59s | 15m 1s | 7m 27s / 14m 30s / 23m 56s | 2.00 | 8.7% | 3.6% | 3.46 |
| Famine III | 3 | 3m 8s to 5m 50s, usually about 4m 29s | 10m 1s | 5m 9s / 9m 44s / 15m 32s | 2.00 | 28.7% | 0.9% | 1.32 |
| Blight | 4 | 4m 29s to 7m 29s, usually about 5m 59s | 24m 58s | 7m 42s / 24m 1s / 42m 53s | 4.00 | 54% | 0.9% | 0.50 |

## Where each state goes

| From | To (share of its visits) |
|---|---|
| Plenty | Balance 100% |
| Balance | Plenty 45%, Famine I 55% |
| Famine I | Balance 62%, Famine II 38% |
| Famine II | Balance 62%, Famine III 38% |
| Famine III | Balance 62%, Blight 38% |
| Blight | Balance 100% |

## Phases

How far visits get. *Chance to change* is per evaluation in that phase; the final phase repeats until the world changes.

### Plenty

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Abundant | 9.9% | 100% | 4m 50s to 8m 2s, usually about 6m 26s |
| 1 | Prosperous | 13.9% | 90.1% | 4m 50s to 8m 2s, usually about 6m 26s |
| 2 | Waning | 19.4% | 77.6% | 4m 50s to 8m 2s, usually about 6m 26s |
| 3 | Fading | 27.2% | 62.5% | 4m 50s to 8m 2s, usually about 6m 26s |
| 4 | Fragile (repeat, final) | 38% | 45.5% | 4m 50s to 8m 2s, usually about 6m 26s |

### Balance

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Settled | 9.3% | 100% | 8m 38s to 12m 58s, usually about 10m 48s |
| 1 | Stable | 12.6% | 90.7% | 8m 38s to 12m 58s, usually about 10m 48s |
| 2 | Restless | 16.9% | 79.3% | 8m 38s to 12m 58s, usually about 10m 48s |
| 3 | Uncertain | 22.9% | 65.9% | 8m 38s to 12m 58s, usually about 10m 48s |
| 4 | Crossroads (repeat, final) | 30.9% | 50.8% | 8m 38s to 12m 58s, usually about 10m 48s |

### Famine I

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Lean | 22.6% | 100% | 5m 35s to 10m 23s, usually about 7m 59s |
| 1 | Strained | 29.4% | 77.4% | 5m 35s to 10m 23s, usually about 7m 59s |
| 2 | Uneasy | 38.2% | 54.6% | 5m 35s to 10m 23s, usually about 7m 59s |
| 3 | Precarious (repeat, final) | 49.7% | 33.8% | 5m 35s to 10m 23s, usually about 7m 59s |

### Famine II

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Scarce | 38.6% | 100% | 4m 53s to 9m 5s, usually about 6m 59s |
| 1 | Gaunt | 52.1% | 61.4% | 4m 53s to 9m 5s, usually about 6m 59s |
| 2 | Desperate | 70.3% | 29.4% | 4m 53s to 9m 5s, usually about 6m 59s |
| 3 | Teetering (repeat, final) | 95% | 8.7% | 4m 53s to 9m 5s, usually about 6m 59s |

### Famine III

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Starving | 38.2% | 100% | 3m 8s to 5m 50s, usually about 4m 29s |
| 1 | Haggard | 53.6% | 61.8% | 3m 8s to 5m 50s, usually about 4m 29s |
| 2 | Knife's Edge (repeat, final) | 75% | 28.7% | 3m 8s to 5m 50s, usually about 4m 29s |

### Blight

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Withered | 11.6% | 100% | 4m 29s to 7m 29s, usually about 5m 59s |
| 1 | Barren | 17.4% | 88.4% | 4m 29s to 7m 29s, usually about 5m 59s |
| 2 | Ashen | 26% | 73% | 4m 29s to 7m 29s, usually about 5m 59s |
| 3 | Stirring (repeat, final) | 39% | 54% | 4m 29s to 7m 29s, usually about 5m 59s |

## World

* Blights per day: **0.500** (simulated over 3650 days: 0.470; 38.6% of days see one begin)
* Famines per day: 9.10; a famine lasts 33m 31s on average (Famine I until Balance returns, Blight included), one in ten lasts longer than 1h
* A famine reaches Blight: 5.5%
* Famine stages that worsen rather than recover: Famine I 38%, Famine II 38%, Famine III 38%

## Reading this

* All time is **active server time**: a stopped or paused server does not move the world.
* *Average visit* includes the transition warning delay at the end of the visit.
* Exact values come from the semi-Markov model; p10/median/p90 and the simulated figures come from a seeded Monte Carlo of the mod's own loop, so they repeat run to run.
* Players never see any of these numbers.
