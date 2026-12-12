# Feast & Famine generator: Generate

Configuration: `autogen/FeastAndFamine`

Generate solved the targets in `targets.yaml` and wrote each state's `evaluation` timing and every phase's `chances`. Everything below was measured on the files **as written** (rounded values).

Files changed: none (already up to date)

## Targets

| | Target | Achieved | |
|---|---|---|---|
| Plenty: average visit | 1h 30m | 1h 29m | on target |
| Plenty: evaluations per visit | 4.5 | 4.50 | on target |
| Balance: average visit | 3h | 3h | on target |
| Balance: evaluations per visit | 6 | 6.00 | on target |
| Famine I: average visit | 1h 30m | 1h 30m | on target |
| Famine I: evaluations per visit | 5 | 5.00 | on target |
| Famine II: average visit | 1h | 1h | on target |
| Famine II: evaluations per visit | 4.5 | 4.50 | on target |
| Famine III: average visit | 45m | 44m 59s | on target |
| Famine III: evaluations per visit | 4 | 4.00 | on target |
| Blight: average visit | 1h | 59m 58s | on target |
| Blight: evaluations per visit | 4 | 4.00 | on target |
| Balance changes that go to Plenty | 40% | 40.1% | on target |
| Blights per day | 0.5 | 0.499 | on target |

Solved famine worsen share: 56.1% of each famine stage's changes go one stage deeper (times `worsen-weight`).

## States

| State | Phases | Waits between evaluations | Average visit | p10 / median / p90 | Evaluations per visit | Reaches final phase | Share of time | Visits per day |
|---|---|---|---|---|---|---|---|---|
| Plenty | 5 | 14m 50s to 24m 42s, usually about 19m 46s | 1h 29m | 24m 29s / 1h 22m / 2h 34m | 4.50 | 45.5% | 11.8% | 1.89 |
| Balance | 5 | 22m 22s to 37m 18s, usually about 29m 50s | 3h | 58m 54s / 2h 34m / 5h 30m | 6.00 | 59.9% | 59% | 4.72 |
| Famine I | 4 | 12m 28s to 23m 8s, usually about 17m 48s | 1h 30m | 21m 8s / 1h 13m / 2h 50m | 5.00 | 60.3% | 17.7% | 2.83 |
| Famine II | 4 | 9m 10s to 17m 2s, usually about 13m 6s | 1h | 15m 24s / 52m 8s / 1h 52m | 4.50 | 55.7% | 6.6% | 1.59 |
| Famine III | 3 | 7m 41s to 14m 17s, usually about 10m 59s | 44m 59s | 12m 15s / 35m 20s / 1h 27m | 4.00 | 63.9% | 2.8% | 0.89 |
| Blight | 4 | 11m 3s to 18m 25s, usually about 14m 44s | 59m 58s | 17m 25s / 57m 37s / 1h 44m | 4.00 | 54% | 2.1% | 0.50 |

## Where each state goes

| From | To (share of its visits) |
|---|---|
| Plenty | Balance 100% |
| Balance | Plenty 40.1%, Famine I 59.9% |
| Famine I | Balance 43.9%, Famine II 56.1% |
| Famine II | Balance 43.9%, Famine III 56.1% |
| Famine III | Balance 43.8%, Blight 56.2% |
| Blight | Balance 100% |

## Phases

How far visits get. *Chance to change* is per evaluation in that phase; the final phase repeats until the world changes.

### Plenty

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Abundant | 9.9% | 100% | 14m 50s to 24m 42s, usually about 19m 46s |
| 1 | Prosperous | 13.9% | 90.1% | 14m 50s to 24m 42s, usually about 19m 46s |
| 2 | Waning | 19.4% | 77.6% | 14m 50s to 24m 42s, usually about 19m 46s |
| 3 | Fading | 27.2% | 62.5% | 14m 50s to 24m 42s, usually about 19m 46s |
| 4 | Fragile (repeat, final) | 38% | 45.5% | 14m 50s to 24m 42s, usually about 19m 46s |

### Balance

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Settled | 7.2% | 100% | 22m 22s to 37m 18s, usually about 29m 50s |
| 1 | Stable | 9.7% | 92.8% | 22m 22s to 37m 18s, usually about 29m 50s |
| 2 | Restless | 13.1% | 83.8% | 22m 22s to 37m 18s, usually about 29m 50s |
| 3 | Uncertain | 17.7% | 72.8% | 22m 22s to 37m 18s, usually about 29m 50s |
| 4 | Crossroads (repeat, final) | 23.9% | 59.9% | 22m 22s to 37m 18s, usually about 29m 50s |

### Famine I

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Lean | 11.6% | 100% | 12m 28s to 23m 8s, usually about 17m 48s |
| 1 | Strained | 15.1% | 88.4% | 12m 28s to 23m 8s, usually about 17m 48s |
| 2 | Uneasy | 19.6% | 75.1% | 12m 28s to 23m 8s, usually about 17m 48s |
| 3 | Precarious (repeat, final) | 25.5% | 60.3% | 12m 28s to 23m 8s, usually about 17m 48s |

### Famine II

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Scarce | 13.2% | 100% | 9m 10s to 17m 2s, usually about 13m 6s |
| 1 | Gaunt | 17.3% | 86.8% | 9m 10s to 17m 2s, usually about 13m 6s |
| 2 | Desperate | 22.4% | 71.8% | 9m 10s to 17m 2s, usually about 13m 6s |
| 3 | Teetering (repeat, final) | 29.1% | 55.7% | 9m 10s to 17m 2s, usually about 13m 6s |

### Famine III

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Starving | 17.4% | 100% | 7m 41s to 14m 17s, usually about 10m 59s |
| 1 | Haggard | 22.6% | 82.6% | 7m 41s to 14m 17s, usually about 10m 59s |
| 2 | Knife's Edge (repeat, final) | 29.4% | 63.9% | 7m 41s to 14m 17s, usually about 10m 59s |

### Blight

| # | Phase | Chance to change | Reached by | Wait |
|---|---|---|---|---|
| 0 | Withered | 11.6% | 100% | 11m 3s to 18m 25s, usually about 14m 44s |
| 1 | Barren | 17.4% | 88.4% | 11m 3s to 18m 25s, usually about 14m 44s |
| 2 | Ashen | 26% | 73% | 11m 3s to 18m 25s, usually about 14m 44s |
| 3 | Stirring (repeat, final) | 39% | 54% | 11m 3s to 18m 25s, usually about 14m 44s |

## World

* Blights per day: **0.499** (simulated over 3650 days: 0.492; 41.5% of days see one begin)
* Famines per day: 2.83; a famine lasts 2h 28m on average (Famine I until Balance returns, Blight included), one in ten lasts longer than 4h 41m
* A famine reaches Blight: 17.7%
* Famine stages that worsen rather than recover: Famine I 56.1%, Famine II 56.1%, Famine III 56.2%

## Reading this

* All time is **active server time**: a stopped or paused server does not move the world.
* *Average visit* includes the transition warning delay at the end of the visit.
* Exact values come from the semi-Markov model; p10/median/p90 and the simulated figures come from a seeded Monte Carlo of the mod's own loop, so they repeat run to run.
* Players never see any of these numbers.
