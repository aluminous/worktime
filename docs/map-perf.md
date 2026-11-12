# BSSID map performance

Numbers here are on **simulated data** (`SyntheticWorld`) except the "Real data" section, which
uses a copy of Austin's real database.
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

From WP4 on, the refresh line has a `scene` stage (`MapScene.build`, after communities) and the tour
lines end with `lines p50 … / max …`, the edge lines drawn per frame.

Then it resets `dumpsys gfxinfo`, runs the camera tour (`--ez tour true`, `ui/map/MapTour` along `map/TourPath`: fit 60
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


## After WP4 (rendering)

Same machine and AVD, `-gpu host`. Code: WP4 working tree on ef203ea. Structure and tuning: "How
rendering works" below.

### JVM: scene build and per frame (median of 5, ms)

`scene build` is the new pipeline stage (levels, groups, bundles; on the snapshot's thread). The
per-frame rows are the pure part of a frame (`Bubbles.update` + `EdgeLod.Planner.plan`, not the
node and label passes or the draw calls) along the tour on the emulator's canvas size; "in view" is
the lines in view before the budget, "drawn" after it.

| | `real` | `year` |
|---|---:|---:|
| scene build / of which edge levels | 38 / 27 ms (15 MB) | 130 / 100 ms (53 MB) |
| pipeline cold / warm (now including the scene) | 180 / 79 ms | 514 / 274 ms |
| heap kept by a snapshot (WP3: 10.3 / 44.4 MB) | 13.7 MB | 63.3 MB |
| per frame p50 / p90 / p99 / max | 0.14 / 0.24 / 0.38 / 0.47 ms | 0.22 / 0.29 / 0.48 / 0.79 ms |
| allocated per frame | 0.1 B | 0.1 B |

| phase | `real` ms p50 (max) | in view p50 (max) | drawn p50 (max) | `year` ms p50 (max) | in view p50 (max) | drawn p50 (max) |
|---|---:|---:|---:|---:|---:|---:|
| fit | 0.06 (0.07) | 25 191 | 8 085 | 0.00 (0.00) | 237 | 237 |
| zoom | 0.21 (0.43) | 36 019 (60 997) | 8 085 (8 528) | 0.12 (0.39) | 8 243 (45 340) | 6 854 (8 254) |
| orbit | 0.20 (0.26) | 24 067 (32 588) | 8 132 (8 338) | 0.28 (0.30) | 45 224 (45 512) | 8 198 (8 302) |
| deeper | 0.13 (0.17) | 13 216 (20 310) | 8 039 (8 210) | 0.27 (0.29) | 44 777 (45 340) | 8 184 (8 249) |
| orbit-deep | 0.13 (0.16) | 9 191 (10 494) | 8 013 (8 066) | 0.27 (0.30) | 42 652 (43 925) | 8 170 (8 248) |
| back | 0.15 (0.47) | 10 416 (183 128) | 8 020 (9 747) | 0.13 (0.79) | 7 391 (688 743) | 7 391 (19 243) |
| sweep | 0.15 (0.27) | 17 577 (43 803) | 8 031 (8 441) | 0.00 (0.50) | 132 (216 787) | 132 (10 901) |

The `back` maxima are the frames where the camera zooms out faster than the communities collapse:
everything is in view and mid-transition, so every edge is a candidate and is culled one by one
(0.8 ms for 689 k edges), and the drawn count overshoots by the visible part of level 0 (the
cutoff's documented one-level overshoot).

### Emulator

| | `real`, debug before | `real`, debug after | `real`, fast before | `real`, fast after | `year`, fast before | `year`, fast after |
|---|---|---|---|---|---|---|
| tour: draw lambda p50 / p90 / p99 / max | 209 / 270 / 425 / 806 ms | 1.6 / 2.4 / 5.9 / 11.7 ms | 37.5 / 49.9 / 236 / 573 ms | 0.8 / 1.6 / 2.7 / 3.2 ms (run 2: 0.7 / 1.1 / 2.0 / 3.3) | 176 / 186 / 4 725 / 7 663 ms | 1.0 / 1.3 / 5.5 / 29.4 ms |
| tour: wall time for 630 frames | 117 s | 10.6 s | 27.5 s | 10.5 s | 170 s | 10.6 s |
| tour: lines drawn p50 / max | all edges | 8 042 / 9 697 | all edges | 8 042 / 9 697 | all edges | 8 034 / 16 101 |
| gfxinfo janky; p50 / p90 / p95 / p99 | 99 %; 400 / 550 / 550 / 800 ms | 0.6 %; 25 / 28 / 29 / 32 ms | 70.5 %; 101 / 133 / 200 / 550 ms | 0.6 %; 25 / 29 / 31 / 34 ms (run 2: 1.9 %; 21 / 32 / 42 / 46) | 70 %; 400 / 400 / 1 000 / 4 950 ms | 1.1 %; 18 / 25 / 26 / 36 ms |
| refresh: `scene` stage, first open / background | — | 123 / 64 ms | — | 51 / 29 ms (run 2: 38 / 31) | — | 115 / 113 ms |
| first open: refresh total; first draw | 2 635; 2 764 ms | 2 708; 2 806 ms | 385; 416 ms | 616; 649 ms (run 2: 447; 483) | 1 506; 1 542 ms | 1 445; 1 483 ms |
| background refresh total | 499 ms | 551 ms | 249 ms | 267 ms (run 2: 248) | 959 ms | 1 005 ms |
| Java heap allocated after first open / after background refresh | 18.5 / 29.8 MB | 21.1 / 21.2 MB | 17.5 / 29.3 MB | 20.0 / 20.1 MB | 51.8 / 95.8 MB | 62.7 / 62.9 MB |

"Before" `real` fast is a re-run of ef203ea in this session; the other "before" columns are WP3's.
The first-open times vary by ±30 % between runs on the emulator (the solve dominates them; WP4 did
not change it). The `real` draw lambda by phase, fast build, p50 (p90) ms, before → after: fit 6.7 (7.6)
→ 0.7 (0.9); zoom 42.7 (127) → 1.4 (2.3); orbit 37.0 (37.9) → 1.3 (1.7); deeper 45.3 (173) → 1.1 (1.5);
orbit-deep 46.6 (47.7) → 0.7 (0.9); back 45.3 (50.1) → 0.7 (2.0); sweep 17.0 (18.2) → 0.7 (0.8).
`year`, after: fit 0.7 (0.8), zoom 0.9 (1.3), orbit 1.1 (1.2), deeper 1.0 (1.1), orbit-deep 1.1 (1.3),
back 1.0 (5.5), sweep 0.6 (1.1).

### Draw time against lines

`real`, fast build, the same tour with `EDGE_BUDGET` changed (no budget = every edge in view):

| budget | lines p50 / max | draw lambda p50 / p90 / max | gfxinfo janky; p50 / p90 / p99 |
|---:|---:|---:|---|
| 1 000 | 1 075 / 3 526 | 0.6 / 1.1 / 3.2 ms | 0.3 %; 17 / 19 / 22 ms |
| 2 000 | 2 072 / 3 934 | 0.6 / 1.1 / 3.1 ms | 0.5 %; 20 / 23 / 26 ms |
| 4 000 | 4 057 / 6 165 | 0.7 / 1.1 / 3.2 ms | 0.6 %; 18 / 23 / 26 ms |
| **8 000** | 8 042 / 9 697 | 0.7–0.8 / 1.1–1.6 / 3.3 ms | 0.6–1.9 %; 21–25 / 29–32 / 34–46 ms |
| 16 000 | 13 997 / 18 170 | 0.8 / 1.3 / 3.7 ms | 3.8 %; 28 / 40 / 53 ms |
| 32 000 | 15 459 / 33 627 | 1.0 / 1.8 / 6.9 ms | 14 %; 34 / 53 / 65 ms |
| none | 14 995 / 124 965 | 0.9 / 2.2 / 20.8 ms | 19 %; 30 / 65 / 105 ms |

Recording the lines (the draw lambda) is cheap at any count (batched `drawLines`: ~0.15 ms per
10 000 lines); the cost is on the render thread and GPU, roughly +0.5 ms of frame time per 1 000
lines on this emulator (gfxinfo p50 17 → 34 ms from 1 000 to 32 000). 8 000 keeps the tour at
1–2 % janky frames. The phone's GPU should take more: raise the budget there if `map: tour` and
gfxinfo allow it (at 16 000, the tour's deepest `real` views would be drawn whole).

### Visual comparison

Screenshots of the seeded `real` world, before (ef203ea) and after, at the same tour frames (fit,
the bubble-tap view of the densest community, 3× deeper, the sweep at 2× fit) and with a node's sheet
open: labels, nodes, bubbles, rings, location dots and the sheet are pixel-identical apart from
anti-aliasing (0.04–0.1 % of the canvas differs at fit, sweep and with the sheet). Intended
differences: at mid and deep zoom the densest place draws 8 000 of its 9 000–36 000 edges in view, so
it looks somewhat lighter (1.2–1.6 % of the canvas differs); the canvas now clips to its bounds
(before, edges and nodes near the top were drawn over the summary and the legend).

## Real data (owner's database, 2026-11-11)

Not simulated: a copy of the owner's real database from 2026-11-11 (three weeks of scans) loaded
into the emulator's app. Same machine and AVD, `-gpu host`, fast build of c774826. One run.

| | real data |
|---|---|
| aggregates | 5 553 nodes (2 970 seen in one scan only, 975 in two), 228 583 pairs (68 229 with count ≥ 2) |
| map graph, grouping on | 2 275 nodes (2 582 BSSIDs before grouping), 38 042 edges, 72 components, 132 communities |
| first open in a process: refresh total | 224 ms |
| — query / load / graph / solve / align / pack / communities / scene / save | 71 / 3 / 14 / 120 / 0 / 0 / 4 / 8 / 0 |
| first open: first draw after opening; labels | 250 ms; 1 ms |
| reopen | up to date, first draw 17 ms |
| scan lands with the map open: background refresh | 153 ms |
| — query / load / graph / solve / communities / scene / save | 80 / 2 / 9 / 49 / 3 / 6 / 1 |
| tour: wall time for 630 frames | 10.5 s |
| tour: draw lambda p50 / p90 / p99 / max | 0.5 / 0.7 / 1.4 / 8.7 ms |
| tour: lines drawn p50 / max | 7 984 / 8 348 |
| gfxinfo frames, janky; p50 / p90 / p95 / p99 | 631, 4 (0.63 %); 19 / 24 / 25 / 28 ms |
| Java heap PSS after the first open | 31 MB |

- The simulated `real` world (5 034 nodes, 183 131 edges grouped) is about 2× the nodes and 3–5×
  the edges of the real map: the simulated numbers above are conservative.
- The 8 000-line budget (`EdgeLod.EDGE_BUDGET`) is binding in every phase of the tour, including
  fit and the deepest view.
- Not yet measured: anything on the phone itself.

### Repeating with a newer copy

Keep copies outside the repo (e.g. `~/dev/worktime-data/<date>/`), and always name the device
(`adb -s …` or `ANDROID_SERIAL`): a phone and the emulator are usually both attached.

1. From the phone, with the `debug` build installed there (`run-as` needs a debuggable app), pull
   `databases/worktime.db*` (the db and its `-wal` / `-shm`) and `shared_prefs/bssid_map.xml`, e.g.
   `adb -s <phone> exec-out run-as us.alumino.worktime.debug cat databases/worktime.db > …/worktime.db`.
2. On the emulator (`-s emulator-5554`): install the `debug` build, `am force-stop` the app, push
   the files to `/data/local/tmp`, then copy them into the app with
   `run-as us.alumino.worktime.debug cp /data/local/tmp/<file> databases/` (and `shared_prefs/`).
3. Install `fast` over it (`adb -s emulator-5554 install -r app/build/outputs/apk/fast/app-fast.apk`;
   same app id and key, data kept), then `cmd package compile -m speed -f us.alumino.worktime.debug`.
4. `ANDROID_SERIAL=emulator-5554 scripts/map-bench.sh` with **no preset**: a preset would seed
   `SyntheticWorld` over the real data.

### Decisions

- **Integer node ids in `bssid_pair`** (instead of two BSSID strings per row) were considered and
  not done: on real data the query is 71–80 ms of a 150–225 ms refresh that runs in the background,
  which does not justify a schema migration. The pair table's growth is addressed instead by pruning
  once-seen pairs (`Aggregates.PAIR_ONCE_TTL_DAYS`, 30 days; at most daily): 70 % of the real pairs
  have count 1 and arrive at ≈ 35–66 k a week.

## How rendering works (WP4)

Where to look: *which edges are drawn* — `map/EdgeLod.kt`; *what a frame draws and in which order* —
`ui/map/MapRenderer.kt`; *how bubbles collapse* — `map/Bubbles.kt`; per-snapshot arrays —
`map/MapScene.kt` (built in `MapPipeline`, the `scene` stage of the refresh line); positions during a
layout move and community circles — `map/FrameGeometry.kt`; camera, gestures and the frame loop —
`ui/map/MapCanvas.kt`.

- **Edge levels.** Every node ranks its edges by weight (ties: shorter distance, then the other
  endpoint); an edge's level is the better of its two ranks. Level < K is the union of every node's
  K strongest edges (local-rank sparsification, Satuluri et al., SIGMOD 2011): the levels are nested
  and add at most one edge per node each, so dense groups thin out evenly while chains and sparse
  places keep all their edges. Computed once per snapshot (`EdgeLod.levels`).
- **Line budget.** Each frame counts the lines in view by level and draws the strongest whole
  levels that fit `EdgeLod.EDGE_BUDGET` (8 000) plus the fitting fraction of the next level, faded
  by that fraction (`Kf − level`), so the alpha drawn equals the budget and panning fades the marginal
  level instead of popping it. When everything in view fits (zoomed in), every edge is drawn. The
  overshoot is at most the part of one level that is drawn (≤ visible nodes). A community or
  community pair entirely in view is counted from its precomputed level histogram without touching
  its edges, and its edges are stored sorted by level, so drawing stops at the cutoff; only groups
  cut by the screen edge are culled edge by edge (segment bounding box against the view).
- **Bundles.** Edges between two communities are one group. If one side is a bubble, they are drawn
  as one line per node of the other side (both bubbles: one line), at the strongest member edge's
  alpha and the lowest member level, and count against the budget like edges. A bundled line ends
  2 dp short of each bubble's rim (a node's line starts at the node's centre); if two bubbles touch
  or overlap, or a node lies inside the bubble, there is no line and nothing is counted. Its width
  says how many edges it stands for (`MapScene.bundleEdges` / `sideEdges`): 1 dp for one, + 0.75 dp
  per doubling, up to 4 dp at 16 (`EdgeLod.widthClass`, rounded to five classes); its alpha says how
  strong the strongest is. Individual edges are 1 dp. While either side is mid-transition its edges
  are drawn individually between the animated positions, also under the budget.
- **Bubbles.** Radius `(3 + 1.6·√members)` dp, clamped to 6–18 dp (`Bubbles.radiusDp`, read by the
  planner for rim trimming and by the renderer), at the community's centroid. A translucent fill
  (55 % of the theme's) with a 1 dp outline, or a 2.5 dp rim in the colours of up to four locations
  among its members (equal arcs clockwise from 12 o'clock, most members first); the member count only
  from two digits up and where it fits with 3 dp to spare on each side (from about 18 members); the last-scan ring outside. Tap target `max(radius + 4, 20)` dp, nearest bubble first.
- **Batching.** Lines go into 5 width classes × 16 alpha buckets (alpha rounded to 1/16) of reusable
  `FloatArray`s, one `Canvas.drawLines` per non-empty batch: same-colour translucent lines blend the
  same in any order. Nearly every line is a 1 dp edge, so a frame makes about 16–30 calls.
- **Everything else per frame** reads per-index arrays (`NodeStyles`: colours, icons, radii, orders;
  `MapScene`: fades, communities) and reusable scratch (`SceneScratch`, `LabelOcclusion` on primitive
  arrays); labels and counts are drawn with native `Paint`s built from the Material text styles and
  measured once per node on first use. Bubble transitions and layout moves are advanced by one frame
  loop that runs only while something animates; the draw lambda only reads state. Nothing allocates
  per frame (MapBenchmark: 0.1 bytes per frame for bubbles + edge planning).
- **Tuning.** On the emulator (`-gpu host`, fast build) the draw lambda's time is about linear in
  the lines drawn, and so is rasterisation (gfxinfo); see "Draw time against lines" below for the
  numbers. On the phone, run the tour (`--ez tour true`) and read the `lines` and `draw ms` columns
  of `map: tour` to pick a budget; the visual cost of a smaller budget is that mid-zoom views of
  dense places look lighter.
