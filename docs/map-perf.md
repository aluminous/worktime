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
the packed layout of the same world without its last two days; `pack` uses aspect 1. From WP3 on it
also times the pair ingestion (`PairTable`, pages of 8 192 rows as the app reads them), sequential
solves, and the whole `MapPipeline` (grouping on) cold and warm (warm: stored layout and snapshot on
screen from the world without its last two days), and reports the heap a snapshot and a pair table
keep. Allocation is counted on the calling thread only, so parallel stages (solve, communities)
show less than they allocate; the sequential solve rows show the solver's full share.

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
collects the log lines the app writes on every map open. Baseline (WP1 / WP2) code:

- `map: refresh <total> ms (query, graph, load, solve, align, pack, save) · …` — the
  `LaunchedEffect` pipeline (query on the DB, the rest on `Dispatchers.Default`).
- `map: communities … ms` and `map: labels … ms` — Louvain and the per-node `TextMeasurer`
  calls, which ran **on the main thread** in composition, after the refresh.

From WP3 on (`MapStore`):

- `map: refresh <total> ms (query, load, graph, solve, align, pack, communities, save) · … · <reason>`
  — a snapshot computed in the background (query on the DB, the pipeline on `Dispatchers.Default`
  with the solve and Louvain on the fork-join pool). The total is wall time from the start of the
  query; it excludes the version check.
- `map: up to date · …` — an open (or data notification) that found the snapshot current: no work.
- `map: first draw … ms after opening` — from the map screen's first composition to its first
  drawn map: what the user waits for.
- `map: labels … ms on the main thread in the first frame · K of N nodes measured` — labels are now
  measured when first drawn and cached per node, so this is only the first frame's share.

Then it resets `dumpsys gfxinfo`, runs the camera tour (`--ez tour true`, `ui/MapTour`: fit 60
frames → zoom to the community with most internal edges 90 → orbit 120 → 3× deeper 60 → orbit 120
→ back to fit 60 → sweep at 2× fit 120; indexed by frame, so every run draws the same 630 views),
reads gfxinfo, goes back and reopens the map (baseline: warm start from the stored layout; WP3: the
cached snapshot), and (WP3) lands a test scan (`--ez test true`) while the map is open and waits for
the background refresh it causes, then reads the Java heap (`dumpsys meminfo`). The tour's draw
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

## After WP3 (snapshot store, background refresh, pipeline speed)

Same machine and AVD as the baseline, `-gpu host`. Code: WP3 working tree on be1323e.

### Structure

- `MapSnapshot` (immutable: graph, aligned per-component layouts, the aspect-1 packing that
  `LayoutStore` keeps, communities, horizon, data version, grouping) is built by `MapPipeline.run`
  (pure: graph → solve → align → pack → communities) and kept by `MapStore` (`App.instance.mapStore`).
- The screen draws the store's snapshot at once and, while started, collects
  `AggregateDao.versions()` (`COUNT(*)`, `SUM(scans)`, `MAX(lastSeenMs)` of `bssid_node`, a Room
  `Flow`); every emission asks the store to refresh, which does nothing when the version and the
  grouping match the snapshot's. Refreshes run one at a time in `appScope`; requests that arrive
  meanwhile merge into one follow-up. A failed refresh keeps the old snapshot. `onTrimMemory`
  ≥ `TRIM_MEMORY_BACKGROUND` drops it.
- Pairs are read with keyset paging (8 192 rows a page, `a >= :afterA AND (a > :afterA OR b > :afterB)
  ORDER BY a, b`) into a `PairTable` (node indices, count, bound: ~20 B a pair instead of ~200 B for a
  `PairAgg`); `Cooccurrence.build` merges them per node pair with a counting sort instead of a boxed map.

### Where the solve's time went (JVM, `real`, ungrouped, sequential, ms cold / warm)

Profiled by timing the old solver's set-up and iteration parts (the profile, not guesses, picked the
changes). The old warm solve was mostly **set-up** (≈ 400 of 604 ms): each of the 64 components
scanned all 207 k edges through a boxed map (63 ms), and Dijkstra with a `PriorityQueue<Pair>` from
every node of the 374-node office (dense: one-off places and offices are near-cliques) took 297 ms.
The cold solve was mostly **iterations** (1 031 ms; 7 403 sweeps over 84.7 M term visits plus one
full stress evaluation per sweep), dominated by `hypot`.

| step (cumulative) | cold | warm | what changed |
|---|---:|---:|---|
| baseline (old solver) | 1 494 | 604 | adjacency 63, Dijkstra 297, terms 35, MDS start 68, iterations 1 031 / 205 |
| CSR adjacency built once, binary-heap Dijkstra on primitive arrays, flat CSR term arrays (count, then fill), `sqrt(dx² + dy²)` | 270 | 111 | adjacency 1, Dijkstra 81, terms 2, iterations 118 / 23 |
| — of which `hypot` → `sqrt` | −563 | −113 | measured by putting `hypot` back |
| — of which stress fused into the sweep | −61 | −11 | measured by adding the separate evaluation back |
| Floyd–Warshall instead of Dijkstra for components ≤ `MAX_FULL` | 219 | 61 | shortest paths 81 → 31 |
| components in parallel (fork-join pool, 10 cores) | 93 | 28 | |

The stress fusion: when a sweep reaches node i, i and all j > i have not moved yet, so its terms with
j > i are exactly the previous positions' stress terms; the sweep therefore returns the stress of the
positions it started from, and the positions before each sweep are kept to step back when they
already met the tolerance. Same stopping iteration, same positions, half the distance evaluations.

All of these keep the algorithms (localized SMACOF on the same terms in the same order, classical /
pivot MDS, Louvain) and the results: on `small`, `real` and `year` the solver gives the same
iterations and stress (to 1e-12) as the old one, on `small` and `real` (cold and warm) also the same
packed positions (equal as floats; `year` positions were not compared), and graph, components and
communities are identical (a one-off comparison against the solver of be1323e, kept as a test until
this change was committed, on all three worlds). Parallel and sequential solves are bit-identical
(`LayoutParallelTest`).

### JVM (median of 5, ms / allocated MB on the calling thread)

| stage | real before | real after | year before | year after |
|---|---:|---:|---:|---:|
| pair ingestion (`PairTable`, pages of 8 192) | — | 17 / 39 | — | 66 / 141 |
| graph build, grouping off | 66 / 146 | 18–57 / 23 | 319 / 592 | 25 / 85 |
| graph build, grouping on | 85 / 169 | 56–60 / 25 | 389 / 686 | 32 / 91 |
| cold solve | 1 507 / 488 | 100 / (18) | 7 192 / 4 287 | 319 / (44) |
| warm solve | 616 / 465 | 28 / (15) | 3 125 / 4 197 | 87 / (36) |
| cold solve, sequential | 1 507 / 488 | 221 / 57 | 7 192 / 4 287 | 726 / 209 |
| warm solve, sequential | 616 / 465 | 55 / 34 | 3 125 / 4 197 | 151 / 119 |
| communities | 39 / 158 | 24–33 / (3) | 172 / 585 | 14 / (11) |
| pipeline, cold (graph + solve + align + pack + communities, grouping on) | ≈ 1 630 | 110 / (40) | ≈ 7 750 | 382 / (166) |
| pipeline, warm | ≈ 740 | 40 / (38) | ≈ 3 690 | 134 / (143) |
| heap kept by a snapshot / a pair table | | 10.3 / 4.6 MB | | 44.4 / 18.9 MB |

"Before" is a re-run of the baseline code in the same session (the WP1 table above is an earlier run;
`year` solves varied by ±20 % between the two). Values in parentheses miss the worker threads'
allocations. The `real` graph-build medians varied between runs (18 and 57 ms, grouping off) while
`year`'s were stable at 25 ms: the stage runs first, right after a 1.2 GB set-up, so GC and JIT noise
land on it.

### Emulator (`-gpu host`)

| | `real`, debug before | `real`, debug after | `real`, fast before | `real`, fast after | `year`, fast after |
|---|---|---|---|---|---|
| first open in a process: refresh total | 6 001 ms | 2 635 ms | 1 687 ms | 391 ms | 1 506 ms |
| — query (+ load) | 447 | 378 | 306 | 138 | 511 |
| — graph | 473 | 84 | 114 | 14 | 50 |
| — solve (cold) | 5 074 | 2 009 | 1 264 | 226 | 889 |
| — communities | 255 (main thread) | 153 | 120 (main thread) | 9 | 38 |
| — align / pack / save | 0 / 1 / 4 | 0 / 1 / 6 | 0 / 0 / 2 | 0 / 0 / 2 | 0 / 0 / 16 |
| first open: main-thread labels | 495 ms | 36 ms (first frame) | 82 ms | 2 ms (first frame) | 0 ms (first frame) |
| first open: first draw after opening | ≈ 6.8 s | 2 764 ms | ≈ 1.9 s | 417 ms | 1 542 ms |
| reopen | warm refresh 1 793 ms + 451 ms main thread | **up to date, first draw 45 ms** | 974 + 200 ms | **up to date, first draw 21 ms** | **up to date, first draw 18 ms** |
| scan lands with the map open: background refresh | — | 499 ms | — | 236 ms | 959 ms |
| — query / load / graph / solve / communities / save | | 331 / 19 / 35 / 72 / 21 / 4 | | 167 / 5 / 13 / 36 / 9 / 2 | 576 / 25 / 49 / 223 / 65 / 13 |
| Java heap allocated after first open / after background refresh | | 18.5 / 29.8 MB | | 17.5 / 29.2 MB | 51.8 / 95.8 MB (limit 192) |
| tour: draw lambda p50 / p90 / p99 / max | 237 / 303 / 460 / 847 ms | 209 / 270 / 425 / 806 ms | 47 / 60 / 254 / 598 ms | 40 / 53 / 247 / 584 ms | 176 / 186 / 4 725 / 7 663 ms |
| tour: wall time for 630 frames | 131 s | 117 s | 32 s | 28 s | 170 s |
| gfxinfo janky; p50 / p90 / p95 / p99 | 100 %; 450 / 600 / 600 / 900 ms | 99 %; 400 / 550 / 550 / 800 ms | 76 %; 117 / 150 / 200 / 600 ms | 72 %; 101 / 150 / 200 / 600 ms | 70 %; 400 / 400 / 1 000 / 4 950 ms |

Baseline "first draw" values are estimates (refresh plus main-thread work; WP1 did not log it).
Device first opens are cold solves on the grouped graph after a seed; the background refresh is warm.

`year` on the emulator: no longer runs out of memory. The first try of WP3 still did, during the
background refresh: with the map open the heap held one snapshot (≈ 25–45 MB) plus **90 MB of
`TextLayoutResult`s** — the screen measured both labels of all 21 k nodes up front — so a second
snapshot did not fit. Labels are now measured when first drawn and cached per node (the whole tour
measures ≈ 1 500 of them in 22 ms); with that, the heap after a background refresh is 96 MB allocated
of 192. The `year` tour's multi-second frames (zoom phase) are not label measuring (measured): they
come from the draw lambda drawing every cross-community edge individually while communities are
mid-transition, which is WP4's work.

Checked on the emulator by screen recording (fast build, `real`): the first open in a process shows the
spinner, then the map; reopening shows the map during the navigation transition, without spinner; a
test scan landing with a node's sheet open shows the progress bar and greys "Recompute" for the
refresh while the sheet stays open on the same node; "Recompute" and the grouping toggle show the
progress bar, then move to the new layout with the existing animation.

