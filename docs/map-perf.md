# BSSID map performance

All numbers here are on **simulated data** (`SyntheticWorld`), not Austin's real database.
Plan: `~/.claude/plans/worktime-map-perf.md`.

## Method

### Simulated world

`app/src/debug/kotlin/us/alumino/worktime/debug/SyntheticWorld.kt` generates the sightings of
an owner's weekdays (slots 08:00–22:30, three scans a minute apart) in a 2-D world in metres:
home (150 APs within 60 m), office (60 enterprise APs × 2 radios × 2–4 BSSIDs in one address
block, plus 150 neighbours behind floors), a 2.5 km commute street per route (0.4 APs/m, one slot
each way, 80 m walked between scans), one-off places (lunch, a site visit, evenings; 20–90 APs,
a new place each time) and passing phone hotspots. RSSI uses `map/Radio`'s log-distance constants
with per-AP shadowing, per-scan fading shared by the radios of one box, a soft detection limit
around −88 dBm, the strongest 100 results kept, and occasional stale (> 30 s) cached results.
Deterministic by preset and seed.

| preset | days | scans | aggregates (`Aggregates.fromRows`) | graph (grouping off / on) | shape |
|---|---:|---:|---|---|---|
| `real` | 20 | 1 800 | 5 512 nodes, 256 942 pairs (207 315 with count ≥ 2) | 5 131 / 5 034 nodes, 207 315 / 183 131 edges | 80 components: commute streets 759 and 499, office 374, home 154, 61 one-off near-cliques of 10–90 nodes (edge density ≥ 0.96), 16 singletons |
| `year` | 80 | 7 200 | 22 832 nodes, 902 088 pairs (714 501 with count ≥ 2) | 21 343 / 21 252 nodes, 714 501 / 688 743 edges | 357 components: largest 787, 756, 700, 687, 614, 565, 515, 427, 365, 258 (eight streets, office, …), 287 of 10–199 nodes, 60 singletons |

Targets were real data after three weeks: 5 551 APs, 228 427 pairs, ~2 100 scan events
(`real` is +12 % pairs, `year` is 4.1× nodes and 3.5× pairs of `real`).

### JVM benchmark

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
MAP_BENCH=1 ./gradlew testDebugUnitTest --tests '*MapBenchmark' --rerun   # or MAP_BENCH=real / year
```

`app/src/testDebug/kotlin/us/alumino/worktime/map/MapBenchmark.kt` is skipped unless `MAP_BENCH`
is set; it prints its report and writes `app/build/reports/map-bench/<preset>.md`. Per stage: the
median of 5 runs after 2 warm-up runs, wall time and allocated bytes
(`com.sun.management.ThreadMXBean`). Solves run on the ungrouped graph; the warm solve starts from
the packed layout of the same world without its last two days; `pack` uses aspect 1.

### Emulator

```sh
~/Library/Android/sdk/emulator/emulator -avd Pixel_9_Pro_Fold -no-window -no-snapshot-save &   # see "GPU" below
export ANDROID_SERIAL=emulator-5554
./gradlew installFast                                                    # or installDebug
adb shell cmd package compile -m speed -f us.alumino.worktime.debug     # fast build: AOT-compile first
scripts/map-bench.sh real
```

`scripts/map-bench.sh [preset]` refuses anything but an emulator, seeds the preset
(`DebugTriggerReceiver --es seed`, which also refuses on non-emulators; it replaces the map
aggregates, adds the world's last scan, points Home / Work at its BSSIDs and clears the stored
layout), force-stops and starts the app, taps the map button found by a uiautomator dump, and
collects the log lines the app writes on every map open:

- `map: refresh <total> ms (query, graph, load, solve, align, pack, save) · …` — the
  `LaunchedEffect` pipeline (query on the DB, the rest on `Dispatchers.Default`).
- `map: communities … ms` and `map: labels … ms` — Louvain and the per-node `TextMeasurer`
  calls, which currently run **on the main thread** in composition, after the refresh.

Then it resets `dumpsys gfxinfo`, runs the camera tour (`--ez tour true`, `ui/MapTour`: fit 60
frames → zoom to the community with most internal edges 90 → orbit 120 → 3× deeper 60 → orbit 120
→ back to fit 60 → sweep at 2× fit 120; indexed by frame, so every run draws the same 630 views),
reads gfxinfo, goes back and reopens the map (warm start from the stored layout). The tour's draw
times cover the Compose draw lambda only (recording the display list on the UI thread);
rasterisation is in the gfxinfo frame times.

Caveats: the app's own slot alarms keep firing on the emulator during scan hours (a scan
takes a few seconds of CPU and adds a few emulator APs); grouping was on in the emulator's
prefs, so device solves are on the grouped graph (5 034 nodes) and JVM solves on the
ungrouped one (5 131).

## Baseline (WP1 code; debug build, and fast build from WP2)

Machine: Mac with Apple M5 (10 cores, 32 GB), Darwin 27; JDK 21.0.13. Baseline code is 478b01a plus the
WP1 instrumentation (timing log lines, tour hook).
Emulator: AVD Pixel_9_Pro_Fold (`sdk_gphone16k_arm64`, Android 17, inner display 2076×2152,
heap growth limit 192 MB).

### JVM (median of 5, ms / allocated MB)

| stage | real ms | real MB | year ms | year MB |
|---|---:|---:|---:|---:|
| graph build, grouping off | 65 | 146 | 320 | 591 |
| graph build, grouping on | 93 | 168 | 355 | 686 |
| cold solve | 1 505 | 488 | 5 879 | 4 287 |
| warm solve | 626 | 465 | 2 123 | 4 197 |
| align | 0.8 | 0.2 | 2.5 | 0.8 |
| pack | 0.4 | 0.0 | 0.3 | 0.2 |
| communities | 38 | 158 | 158 | 585 |
| *(setup)* `Aggregates.fromRows` | 596 | 1 193 | 1 666 | 4 602 |

### Emulator, `real`, debug and fast builds

Two GPU modes: the plan's headless command gives software rendering (`gles swangle`,
`vulkan lavapipe`); `-gpu host` (also headless) uses the Mac's GPU. Software rendering also
slows the CPU-only stages (they compete with the renderer for host cores), so **`-gpu host`
is the better baseline**; both are given. Software-GPU numbers: two runs, both shown where they differ.

| | software GPU (plan command) | `-gpu host` | baseline code, **fast build**, `-gpu host` |
|---|---|---|---|
| cold open: refresh total | 10 774 / 10 440 ms | 6 001 ms | 1 687 ms |
| — query | 762 / 941 | 447 | 306 |
| — graph | 855 / 800 | 473 | 114 |
| — load | 0 | 0 | 0 |
| — solve (cold) | 9 147 / 8 690 | 5 074 | 1 264 |
| — align / pack / save | 0 / 2 / 5 | 0 / 1 / 4 | 0 / 0 / 2 |
| cold open: main thread communities + labels | 258 + 522 ms / 260 + 501 ms | 255 + 495 ms | 120 + 82 ms |
| warm reopen: refresh total | 3 323 / 3 185 ms | 1 793 ms | 974 ms |
| — query / graph / load / solve / align | 735 / 522 / 30 / 2 006 / 20 | 343 / 294 / 21 / 1 118 / 10 | 312 / 95 / 6 / 557 / 0 |
| warm reopen: main thread communities + labels | 165 + 325 ms / 176 + 335 ms | 136 + 315 ms | 119 + 81 ms |
| tour: draw lambda p50 / p90 / p99 / max | 283 / 357 / 483 / 886 ms | 237 / 303 / 460 / 847 ms | 47 / 60 / 254 / 598 ms |
| tour: wall time for 630 frames | 158 s | 131 s | 32 s |
| gfxinfo frames, janky | 631, 100 % | 631, 100 % | 631, 76 % |
| gfxinfo p50 / p90 / p95 / p99 | 650 / 800 / 800 / 1 000 ms | 450 / 600 / 600 / 900 ms | 117 / 150 / 200 / 600 ms |

The build type alone (WP2: R8 full mode, not debuggable, AOT-compiled with `cmd package compile -m
speed`; same code) makes the cold open 3.6× and the warm reopen 1.8× faster, the main-thread work
3.7× and the tour's draw lambda 5× faster (p50) — but frames are still far over budget (76 % janky,
gfxinfo p50 117 ms), so the rendering work of WP4 is still needed.
The fast column is one run (WP2, same machine); a debug-build re-run in the same session gave
cold 6 040 ms (solve 5 158), warm 1 799 ms, main thread 251 + 496 / 137 + 315 ms, tour p50 229 ms,
gfxinfo p50 450 ms — within a few percent of the debug column, so the two are comparable.

Tour draw lambda by phase, p50 (p90), ms:

| phase | software GPU | `-gpu host` | fast build, `-gpu host` |
|---|---:|---:|---:|
| fit | 53 (64) | 38 (41) | 9 (11) |
| zoom | 207 (361) | 166 (322) | 50 (136) |
| orbit | 284 (310) | 237 (243) | 46 (48) |
| deeper (3×) | 350 (467) | 296 (424) | 54 (184) |
| orbit-deep | 347 (365) | 300 (306) | 56 (58) |
| back | 332 (362) | 295 (303) | 54 (60) |
| sweep (2× fit) | 140 (160) | 98 (100) | 22 (24) |

`year` on the emulator: seeding works (15 s), but opening the map dies with
`OutOfMemoryError` (192 MB heap) before the refresh line, so there are no `year` device numbers.
