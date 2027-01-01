# WorkTime

Personal Android app, sideloaded and on Google Play's internal testing track (package `us.alumino.worktime`; the `debug` and `fast` builds
share `us.alumino.worktime.debug`) that logs time at work by detecting the office's
hidden Wi-Fi BSSIDs in short scan windows around each half hour. Design and
work-package plan: `~/.claude/plans/in-a-new-directory-deep-pike.md`.

## Toolchain

- JDK: always export
  `JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home`
  (keg-only Homebrew JDK). `/usr/libexec/java_home` fails on this machine; do
  not rely on it, and do not add a `jvmToolchain` block.
- Gradle 9.5.0 (wrapper), AGP 9.3.1, compileSdk 36.1 (`release(36) { minorApiLevel = 1 }`;
  only android-36.1 is installed — do not bump), minSdk 34, targetSdk 36.
- AGP 9 has **built-in Kotlin** (2.2.10). Never apply
  `org.jetbrains.kotlin.android`. Plugins: `com.android.application`,
  `org.jetbrains.kotlin.plugin.compose` 2.2.10, `com.google.devtools.ksp`
  2.2.10-2.0.2. Versions live in `gradle/libs.versions.toml`.
- Compose BOM is pinned at 2026.05.01: Compose 1.12+ requires compileSdk 37.1.
- `gradle.properties` sets `android.disallowKotlinSourceSets=false` because
  KSP 2.2.10-2.0.2 adds its generated dirs through `kotlin.sourceSets`, which
  built-in Kotlin rejects otherwise. Drop it if KSP moves to 2.3.x.
- Sources live in `src/<set>/kotlin/` (AGP 9 picks these up with no config).
  `local.properties` (`sdk.dir=/Users/austin/Library/Android/sdk`) is gitignored.

## Commands

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
./gradlew assembleDebug                  # -> app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest              # JVM unit tests (SlotSchedule, Matcher, map, LocationStyle)
./gradlew installDebug                   # or: adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleFast                   # -> app/build/outputs/apk/fast/app-fast.apk
./gradlew installFast                    # installs on EVERY connected device; with a phone attached use
                                         # adb -s emulator-5554 install -r app/build/outputs/apk/fast/app-fast.apk
                                         # then AOT-compile it (otherwise ART starts on JIT + baseline profile):
adb shell cmd package compile -m speed -f us.alumino.worktime.debug
# Map pipeline benchmark on SyntheticWorld (skipped unless MAP_BENCH is set: real, year, or 1 for both);
# prints and writes app/build/reports/map-bench/<preset>.md
MAP_BENCH=1 ./gradlew testDebugUnitTest --tests '*MapBenchmark' --rerun
scripts/map-bench.sh real                # emulator only: seed, first open, tour + gfxinfo, reopen, background refresh
```

Build types. `debug` and `fast` share the application id `us.alumino.worktime.debug` and the debug
signing key, so `adb install -r` swaps between them in either direction and keeps the app's data;
both include the debug tools (`src/debug`: `DebugTriggerReceiver`, `SyntheticWorld`; `fast` adds
that source set and manifest in `app/build.gradle.kts`). `fast` is not debuggable and is R8-optimised
(full mode, `-dontobfuscate`, line numbers kept; rules in `app/proguard-rules.pro`, add one only for
a failure seen on the device, with a comment).
- `debug`: `run-as` (e.g. pulling the DB), Android Studio tooling, layout inspector, Compose previews.
- `fast`: daily use on the phone and **every performance number** (debuggable ART is several times
  slower: see `docs/map-perf.md`). Run `cmd package compile -m speed` after each install.
- `release`: what Google Play gets, R8-optimised like `fast`, without the debug tools, unsigned. Its id
  `us.alumino.worktime` makes it a separate app on the phone, with its own data.
- There are no `testFastUnitTest` / `testReleaseUnitTest` tasks: AGP 9 creates host unit tests only
  for the test build type (`debug`); `src/testDebug` covers the shared debug tools.

Releases: what is merged into `main` (docs aside) goes to the internal testers.
`.github/workflows/android.yml` tests and builds the APK and the bundle, then aluminous/actions'
`android-release.yml` signs both and rolls the bundle out; a run keeps them for 30 days as `signed`.
`release/keys/worktime.p12` has two keys: `worktime-signing` is the app's own, which phones know it by (Google
Play signs with it too, so an APK signed here installs over the one from Play), `worktime-upload` signs only
what is sent to Play. The keystore and its password file are in the repo encrypted with git-secret
(`git secret reveal`; never commit the plain files).

Map performance method and baseline numbers: `docs/map-perf.md` (start the AVD with `-gpu host` for
frame numbers; the default headless renderer is software).

## On-device checks (adb)

Full checklist: "Verification" section of the plan. Quick pointers:

- Alarm scheduled: `adb shell dumpsys alarm | grep -A3 worktime` (one
  RTC_WAKEUP at the next slot's first scan: hh:29 / hh:59 with the default
  −1/0/+1 pattern, hh:28 / hh:58 with −2/0/+2, hh:25 / hh:55 with −5/−1/0). Scan hours (default 8–22, Mon–Fri,
  slots at :00 and :30) and the pattern are set in Settings (gear on the main screen).
- Scan results seen by the OS: `adb shell cmd wifi list-scan-results`
  (hidden network shows an empty SSID).
- Trigger a compressed slot run (`debug` and `fast` builds):
  `adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver`
  Other extras on the same receiver: `--ez test true` (one test scan), `--ei bench 50` (aggregate
  upsert timing), `--es seed small|real|year` (**emulator only**, refuses elsewhere: replaces the map
  aggregates with a `debug/SyntheticWorld` preset, adds its last scan, points Home / Work at its
  BSSIDs, clears the stored layout), `--ez tour true` (camera tour of the open map, `ui/map/MapTour` along `map/TourPath`;
  logs `map: tour …` draw times and edge lines drawn). Map log lines: every computed snapshot logs `map: refresh … (query,
  load, graph, solve, align, pack, communities, scene, save) · … · <reason>` (first open, data changed,
  grouping changed, recompute, rebuild); an open with nothing new logs `map: up to date`; each open
  logs `map: first draw … ms after opening` and the first frame's `map: labels` measuring time. A test
  scan (`--ez test true`) with the map open triggers a background refresh.
- Doze: `adb shell dumpsys deviceidle force-idle` … `adb shell dumpsys deviceidle unforce`.
- Logs: `adb logcat -s WorkTime`.

## Code conventions

- Plain Kotlin: no DI, no DataStore. Singletons hang off `App.instance`
  (`db`, `prefs`, `mapStore`); log tag is the top-level `TAG` constant.
- Navigation is androidx `navigation-compose` 2.9.x with type-safe
  `@Serializable` routes (in `MainActivity.kt`); 2.10+ needs compileSdk 37, so
  stay on 2.9 while the SDK is pinned at 36.1.
- Icons are hand-drawn vector drawables (`res/drawable/ic_*.xml`, 24dp, 2px
  round strokes, black, tinted at use via `AppIcon`); no icon library.
- Notification channel `App.CHANNEL_SCAN` ("slot_scan") is created in `App.onCreate`.
- BSSIDs are stored and compared lowercase.
- `bssid_sighting` keeps every network seen by service scans for `Sightings.WINDOW_DAYS`.
- The map screen draws `App.instance.mapStore`'s `MapSnapshot` (`map/MapStore`, `map/MapPipeline`): kept
  for the process (released on `onTrimMemory` ≥ `TRIM_MEMORY_BACKGROUND`), refreshed in `appScope` when
  `AggregateDao.versions()` or the grouping differs from the snapshot's; "Recompute", the grouping toggle
  and "Rebuild map data" go through the store. Pairs are read in keyset-paged chunks into a `PairTable`.
- Map rendering: `MapPipeline` builds a `MapScene` (flat per-node / per-edge / per-community arrays,
  edges grouped by community and community pair, sorted by `EdgeLod` level) into each snapshot. The
  screen is `ui/map/`: `MapScreen` (scaffold, menu, dialogs), `MapCanvas` (camera, gestures, frame
  loop, tour), `MapRenderer` (draw passes, native `Paint`s, `NodeStyles`), `NodeSheet`, `LabelOcclusion`,
  `MapTour`. The pure per-frame logic is in `map/`: `EdgeLod` (edge levels, line budget
  `EDGE_BUDGET`, bundled-line widths, batching), `Bubbles` (collapse / expand, bubble radius and tap
  target), `FrameGeometry` (positions during a layout move, community circles). Draw code must not allocate, look anything up by BSSID or write
  state; MapBenchmark times the per-frame part. How it works and how to tune: `docs/map-perf.md`.
- Map filter ("Show only connected" in `NodeSheet`): `MapScreen` keeps the focused node's BSSID (`rememberSaveable`,
  found again with `nodeOf`, so it survives refreshes and grouping toggles) and draws `MapSnapshot.component(node)`
  (`map/MapFocus`, built on `Dispatchers.Default`): an ordinary snapshot of that connected component with its solved
  shape, so the canvas, bubbles and edge budget work unchanged. The bar above the canvas or system back clears it;
  `MapCanvas`'s `focus` parameter makes applying a filter end at the fit even when zoomed in.
- The map reads the long-term aggregates `bssid_node` / `bssid_pair` (`map/Aggregates`, upserted per scan in the sightings' transaction; at most once a day, in that transaction, nodes not seen for 365 days and pairs seen only once and not for 30 days are pruned, `Prefs.aggregatesPrunedAtMs`); `Aggregates.rebuild` recreates them from raw sightings (startup backfill, map ⋮ "Rebuild map data"); `--ei bench 50` on `DebugTriggerReceiver` times a 1 225-pair update.
- Settings' "Stored data" counts come from `DataStatsDao` (read-only aggregate `Flow`s; no entities).
- Locations are shown as `LocationChip` / `LocationDot` (colour + icon from
  `ui/LocationStyle`). Location icons are monotone Unicode symbols, never
  emoji (`Emoji=Yes` glyphs render in colour); check new ones on the emulator.
- `Location.tracked` ("Track time" in the editor): untracked locations still match
  and show in the day's slots, the log and the map, but not in Today, History
  (`ScanEventDao.daySummaries` filters `tracked = 1`) or the day's hours cards.
- Emulator screenshots on the Pixel 9 Pro Fold AVD need a display id
  (`adb exec-out screencap -d <id> -p`, ids from `adb shell dumpsys SurfaceFlinger --display-id`);
  without it a warning line is prepended to the PNG. `docs/screenshots/` uses the
  outer display (`adb shell cmd device_state state 0` folds it).
