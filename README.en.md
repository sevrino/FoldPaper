<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/banner-dark.svg">
  <img alt="Foldpaper" src="docs/banner-light.svg" width="100%">
</picture>

[한국어](README.md) | **English**

**A Minecraft server based on [Paper](https://github.com/PaperMC/Paper) 26.4.1 (build 90), changed to tick on several threads**

Unlike Folia, it aims to **run existing Paper plugins without any changes to them**.

</div>

> [!WARNING]
> **This is experimental.** Of the publicly available plugins, only Skript 2.17.2 and Kite 1.7.2 have been checked, on 26.3 and without players, and none on 26.4.1 yet. Always try it on a copy before using it on a live world.

> [!NOTE]
> **This is an unofficial fork of [PaperMC/Paper](https://github.com/PaperMC/Paper).** It was cloned from the original repository and changed from commit [`2f41c8a`](https://github.com/PaperMC/Paper/commit/2f41c8a75997fae4a1195aed684acedab2a017c4) (26.4.1 build 90) onwards. It is not an official PaperMC project. The code was written with the help of AI (Claude).

Each Minecraft version has its own branch.

| Branch | Based on Paper | State |
|---|---|---|
| [`26.4.1`](https://github.com/sevrino/FoldPaper/tree/26.4.1) | 26.4.1 build 90 (beta) | New. Went through the automatic tests, the block, mob and world loading checks, and testing with real players. Publicly available plugins have not been checked yet |
| [`26.3`](https://github.com/sevrino/FoldPaper/tree/26.3) | 26.3 build 277 | The version on which all performance numbers in this document were measured |

## Contents

- [At a glance](#at-a-glance)
- [How it works](#how-it-works)
  - [Plugin compatibility](#plugin-compatibility)
  - [Optimisations on top of region threading](#optimisations-on-top-of-region-threading)
- [Performance](#performance)
  - [Compared with Folia](#compared-with-folia)
  - [Script plugins (Skript, Kite)](#script-plugins-skript-kite)
  - [Where it helps little or not at all](#where-it-helps-little-or-not-at-all)
- [What has and has not been checked](#what-has-and-has-not-been-checked)
- [Building](#building)
  - [Comparing a change quickly](#comparing-a-change-quickly)
- [Performance testing tool](#performance-testing-tool)
- [Running](#running)
- [Options](#options)
- [Folders](#folders)
- [License](#license)
- [Thanks to](#thanks-to)

## At a glance

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-speedup-en-dark.svg">
  <img alt="Speedup by workload with the original Paper as 1x: spread villagers 2.4x, mixed mobs 1.7x, hoppers 2.1x, redstone 4.1x, pistons 1.8x, water flow 4.5x, crops 2.4x, crowded villagers 1.4x" src="docs/performance-speedup-en-light.svg">
</picture>

- **When the work is spread over several areas, it is about 1.7 to 4.5 times as fast as the original Paper.**
- **It handles about 2.3 times as many mobs without lag** (from about 10,500 to 23,700).
- When everything is crowded in one place, the area cannot be split and the gain is small (1.4x for villagers).

Measured on an Apple M2 (8 cores) with 4 ticking threads (the default at that time) and without players. All CPU threads are used now. Chunk sending and network load are not included, so the gain on a real server may be smaller.

## How it works

| Feature | Default | Description |
|---|---|---|
| World threading | On | Ticks several worlds at the same time |
| Region threading | On | Within one world, processes mobs, hoppers, redstone, pistons, fluids, crop growth and explosions of areas far from each other at the same time |
| Compute threading | On | Computes searches for nearby entities ahead of time on several threads |

### Plugin compatibility

Foldpaper keeps to the following, so that plugins that work on the original Paper give the same results.

- **Events run strictly one at a time.** Plugin code never runs concurrently, so plugins do not have to be made thread-safe.
- **Synchronous APIs act right where they are called.** This holds for `teleport`, loading and unloading worlds, scoreboards, and access to blocks and entities in other regions. Unlike Folia, it does not hide entities of other regions or postpone the work.
- **Plugins that use server internals (NMS) or reflection are detected automatically.** Other worlds and regions are paused while that code runs. This is safe, but slower.

### Optimisations on top of region threading

Apart from splitting the work into regions, the time threads spend waiting for each other and needless lookups were reduced. Game results do not change.

| Target | Change | Effect |
|---|---|---|
| All mobs | Creates fewer temporary objects when checking touched blocks, and skips handling empty lists when there is no effect. The order of the checks is unchanged | Together with the next row, about 6% less with 20,000 mobs (49.1 → 46.4 ms) |
| Zombies | Does not search block by block when there are no turtle eggs nearby at all | Included above |
| Mobs with complex AI, such as villagers | The list of behaviours, which was three nested maps walked every tick, is now an array. Helps even when mobs are crowded | 19% less for villagers (quick comparison) |
| Mobs with complex AI, such as villagers | Remembers only the running behaviours, and does not look up every time whether the mob shows as a waypoint | 5 to 7% less for villagers (quick comparison) |
| Mobs with complex AI, such as villagers | Finds memories by number instead of in a hash map, and checks the conditions and lists of grouped behaviours in arrays | With the block tags below, about 7% less for spread-out villagers and 2% for crowded ones (quick comparison) |
| All mobs, water, crops | Keeps the block tags asked for most, such as fences and water, as bits. They change along with the tags on `/reload` | Included above. About 4% less for crops and grass (quick comparison); water is within the measuring error |
| Water, lava | The hash maps used to find the flow direction are now small arrays | 30% less for water (quick comparison) |
| Water, lava | Finds slopes by visiting each block once, nearest first, instead of following every path | 50% less for water (quick comparison), 8.3 → 5.2 ms at 20 TPS |
| Crops, grass | Does not repeat the same lookups when searching for water near farmland and for dirt under grass | 9% less (quick comparison) |
| Redstone, pistons, fluids | Collecting scheduled ticks is also split by region, and a shared lock taken on every tick is gone | 11% less for redstone, 11% for pistons, 17% for water |
| Redstone wire | Reuses the computed wire strength while neighbour updates continue and nothing has changed | 37% less for redstone (quick comparison), 4.1 → 3.3 ms at 20 TPS |
| Pistons | Looks up the chunk only once when checking for a signal, and skips empty blocks | 6% less (quick comparison) |
| Hoppers | Does not look up the state of the same chunk again for each hopper | About 4% less (about the size of the measuring error) |
| Hoppers | Fewer chunk checks while waiting, and fewer checks for full slots | 7% less (quick comparison) |
| Hoppers | A lighter search for comparators each time an item moves | 9% less (quick comparison), no visible difference at 20 TPS |
| Hoppers | Goes through fewer objects to check a waiting hopper | About 10% less (quick comparison) |
| Plugins that receive many events | When waiting for its turn to run an event, a thread waits very briefly (up to 3 microseconds) before going to sleep | With Kite scripts, 18% less for pistons (quick comparison), 11.1 → 8.8 ms for redstone |

Skript does not gain much from this. With scripts that listen to every block event, more than half of the time goes into Skript running the scripts, and events have to run one at a time.

## Performance

> [!NOTE]
> All numbers below were **measured on 26.3**. 26.4.1 has not been measured against the original Paper. Blocks on the same 26.4.1 build with threading off and on (one run each): hoppers 9.4 → 4.8 ms, redstone 7.3 → 3.4 ms, pistons 13.7 → 8.3 ms, water 11.9 → 5.6 ms, crops 12.2 → 5.4 ms.

Mean of two runs. For the number of mobs, the original was run once and Foldpaper three times.

| Situation | Original Paper | Foldpaper | Gain |
|---|---|---|---|
| Mobs handled without lag | about 10,500 | **about 23,700** | about 2.3x |
| Water flow in 256 places | 24.4 ms | **5.4 ms** | 4.5x |
| 2,304 redstone clocks | 13.0 ms | **3.2 ms** | 4.1x |
| 2,000 villagers, 4 areas of one world | 29.3 ms | **12.0 ms** | 2.4x |
| Crop growth | 12.7 ms | **5.2 ms** | 2.4x |
| 2,000 villagers, spread over 4 worlds | 28.1 ms | **11.9 ms** | 2.4x |
| 16,384 hoppers | 13.3 ms | **6.5 ms** | 2.1x |
| 2,304 pistons | 14.3 ms | **7.9 ms** | 1.8x |
| Mixed mobs | 16.1 ms | **9.4 ms** | 1.7x |
| 2,000 villagers, crowded in one place | 30.9 ms | **22.1 ms** | 1.4x |

Times are average tick times; lower is better. Above 50 ms the server lags. The Foldpaper values were measured on 2026-12-26 and those of the original Paper on 12-24. All Foldpaper values are from the current build, and they vary by about 1 ms between runs. The number of mobs was measured with mobs only and does not say how many players can join.

<details>
<summary><b>Show in ms: number of mobs, mob workloads, block workloads</b></summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-capacity-en-dark.svg">
  <img alt="Average tick time against the number of mobs. The original crosses 50 ms at about 105 simulated players, Foldpaper at about 237" src="docs/performance-capacity-en-light.svg">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-mobs-en-dark.svg">
  <img alt="Average tick times of the original and Foldpaper for mob workloads" src="docs/performance-mobs-en-light.svg">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-blocks-en-dark.svg">
  <img alt="Average tick times of the original and Foldpaper for block workloads" src="docs/performance-blocks-en-light.svg">
</picture>

</details>

The conditions of each workload and further numbers are in the [benchmark results](docs/benchmarks.md) (in Korean).

### Compared with Folia

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-folia-capacity-en-dark.svg">
  <img alt="Number of mobs Paper, Foldpaper and Folia handled without lag" src="docs/performance-folia-capacity-en-light.svg">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-folia-en-dark.svg">
  <img alt="Speed of Foldpaper and Folia by workload with the original Paper as 1x" src="docs/performance-folia-en-light.svg">
</picture>

| | Foldpaper | Folia |
|---|---|---|
| Mobs handled with areas far apart (2,048 blocks) | 200 players (original: 80) | **280 players** |
| Mobs handled with areas close together (384 blocks) | **160 players** (original: 80) | 80 players |
| Plugin events | Run one at a time | Run at the same time in each region |
| Existing plugins | Meant to work unchanged | Only those that support Folia |

One player stands for 100 mobs, and the table shows how many were handled without lag. Folia handles more mobs when the areas are far apart. If you need your existing plugins to work as they are, Foldpaper is the one to use.

<details>
<summary><b>Show in ms: tick time by workload</b></summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-folia-ms-en-dark.svg">
  <img alt="Average tick times of Paper, Foldpaper and Folia by workload" src="docs/performance-folia-ms-en-light.svg">
</picture>

| Workload (4 areas, 2,048 blocks apart) | Paper | Foldpaper | Folia |
|---|---|---|---|
| 2,000 villagers, spread | 29.3 ms | **12.1 ms** | 12.6 ms |
| 2,000 villagers, crowded | 30.6 ms | **22.5 ms** | 30.5 ms |
| Mixed mobs | 13.6 ms | 9.8 ms | **6.4 ms** |
| Hoppers | 11.4 ms | 7.3 ms | **4.2 ms** |
| Redstone | 11.9 ms | **3.2 ms** | 4.1 ms |
| Pistons | 15.6 ms | 9.5 ms | **8.3 ms** |
| Water flow | 23.6 ms | **5.8 ms** | 9.7 ms |
| Crop growth | 16.2 ms | 8.5 ms | **7.7 ms** |

</details>

The tick times by workload are from one run each. Paper and Folia were measured on 2026-12-25 and Foldpaper on 12-26, after further optimisation, so treat differences of about 1 ms as measuring error. The numbers of mobs in the first table are from a build before the event, hopper and AI optimisations. They were raised in steps of 40 players, so they are coarse, and all three servers did better the day before (close together: Paper 120, Foldpaper 240, Folia 120 players).

### Script plugins (Skript, Kite)

Both plugins worked without any changes.

| Scripts | Kite | Skript |
|---|---|---|
| Ordinary scripts (kills, damage, commands, a 1-second loop) | 1.6 to 4.1 times as fast as the original (1.3 when crowded in one place) | 1.5 to 4.1 times as fast |
| Scripts that listen to every block event | 1.2 to 3.3 times as fast | Depends on the workload (from 1.6 times as fast for water flow to about 13% slower for redstone) |

The Foldpaper values were measured with the current build on 2026-12-26, those of the original Paper and Folia before that. The Kite values compared with Folia are from two runs, the others from one.

Kite scripts that are known to use only the API run without pausing other regions. Skript uses reflection, so it pauses the other regions on every event.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-skript-en-dark.svg">
  <img alt="Speed of Foldpaper with Skript by workload with the original Paper as 1x" src="docs/performance-skript-en-light.svg">
</picture>

<details>
<summary><b>Show in ms: Skript</b></summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-skript-ms-en-dark.svg">
  <img alt="Average tick times of the original and Foldpaper with Skript" src="docs/performance-skript-ms-en-light.svg">
</picture>

</details>

Kite was also compared with Folia. With scripts that listen to every event, Folia was ahead for hoppers, redstone and pistons, and Foldpaper for water and crops. With ordinary scripts, Folia was ahead only for mixed mobs and hoppers. The 2 existing scripts that were tried could not be used on Folia as they were. [Full table and conditions](docs/benchmarks.md#폴리아까지-비교-kite) (in Korean)

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-kite-folia-en-dark.svg">
  <img alt="Speed of Foldpaper and Folia with Kite by workload with the original Paper as 1x" src="docs/performance-kite-folia-en-light.svg">
</picture>

<details>
<summary><b>Show in ms: Kite and Folia</b></summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/performance-kite-folia-ms-en-dark.svg">
  <img alt="Average tick times of Paper, Foldpaper and Folia with Kite" src="docs/performance-kite-folia-ms-en-light.svg">
</picture>

</details>

### Where it helps little or not at all

- When mobs or machines are **crowded in one place** (villagers still reach 1.4x thanks to the AI optimisations)
- When a **plugin that has to pause other regions, such as Skript, receives very many block events** (up to about 13% slower than the original)
- When **plugins that use internals (NMS)** handle events often
- Work that is **still done one after another**, such as players, plugin events, creating new mobs and weather

## What has and has not been checked

| Checked | Result |
|---|---|
| Whole server test suite | 0 of 10,607 failed (22 skipped) |
| Threading tests | 109 passed |
| Duplicated or lost entities, overlapping events and missing scoreboard updates during benchmarks | 0 |
| Block results (hoppers, redstone, pistons, water) | Same as with threading turned off (on 26.3 also the same as the original Paper) |
| Lighting error that the original Paper also has (`MissingPaletteEntryException`) | Fixed. Servers that logged it went from 3 of 6 to 0 of 6 (checked on 26.3) |
| Loading and unloading worlds 150 times | 0 worlds left in memory, 0 failures |
| Real players joining, portals, command blocks | Tested by hand by [@Shai0717](https://github.com/Shai0717) |

Not checked yet:

- Running for more than a few hours
- Anything other than an Apple M2 (ARM). It has not been run on x86.
- Plugins that clear or query scheduled ticks of another region while scheduled ticks are running (only covered by unit tests)
- Publicly available plugins on 26.4.1 (Skript and Kite were only checked on 26.3)
- Adding and removing entities that players are watching, and computing Alternate Current redstone by region

Details of the changes and the remaining risks are in [CHANGES-world-threading.md](CHANGES-world-threading.md) (in Korean).

## Building

The tests run first, and the server jar is only built if all of them pass. You need JDK 25. The one in `.tools/jdk25` is used if it is there, otherwise the one in `JAVA_HOME`.

```bash
./build.sh        # tests of the threading features → build
./build.sh full   # whole server test suite → build (about 1 min 15 s)
```

Result: `Paper-mt/paper-server/build/libs/paper-paperclip-26.4.1.local-SNAPSHOT.jar`

> [!NOTE]
> In a fresh clone, run `cd Paper-mt && ./gradlew applyPatches` once before building. The Minecraft sources are not in this repository; this step downloads them and applies the patches. Running it again in a folder you have been working in can discard changes that were not turned into patches.

### Comparing a change quickly

You do not have to run the full benchmarks after every change. Two builds can be compared within a few minutes.

```bash
./build.sh dev before                                       # before the change: tests and a development jar, about 20 s
./build.sh dev after                                        # after the change
python3 bench/quick.py run before after                     # compare 5 block workloads
python3 bench/quick.py run before after -s kite -p pistons -n 4   # Kite scripts, pistons only, 4 servers each
python3 bench/quick.py run before after -s mobs             # spread and crowded villagers
```

- Ticks run without pauses between them, so one server takes about 30 seconds (instead of 90). `-s skript` and `-s mobs` take about 70 seconds.
- It prints `RESULTS DIFFER` if the block results of the builds differ, and `unclear` if the difference cannot be told apart from measuring error.
- Tick times differ from those at 20 TPS, so use this **only to compare builds**. The performance numbers in this document were measured at 20 TPS, as `bench/run-*.sh` does. Where the quick method was used, it says "quick comparison".

## Performance testing tool

Puts the same load on several server jars and compares them in a table and a chart.

```bash
python3 tools/foldbench/foldbench.py run paper.jar foldpaper.jar --eula
```

`--eula` means that you accept the [Minecraft EULA](https://aka.ms/MinecraftEULA). The tool can also be built as a plugin to measure a running server. Its output and the [full description](tools/foldbench/README.md) are in Korean.

## Running

```bash
./start.sh /path/to/server                               # all features, 4 GB heap
HEAP=6G ./start.sh /path/to/server                       # 6 GB heap
GC=g1 ./start.sh /path/to/server                         # G1 instead of ZGC
REGIONS=false COMPUTE=false ./start.sh /path/to/server   # world threading only
```

On the first run the server stops and creates `eula.txt`. Read the [Minecraft EULA](https://aka.ms/MinecraftEULA), and if you agree, change it to `eula=true` and start the server again.

`start.sh` contains settings for running a server long-term: ZGC with short pauses, a fixed heap size, a GC log (`logs/gc.log`), and a heap dump and exit when memory runs out. It does not restart the server after running out of memory, so use it together with a tool such as systemd. ZGC uses more memory than G1, so use `GC=g1` if the heap is tight.

## Options

The defaults are ready to use.

<details>
<summary><b>Show all options</b></summary>

If you start the server yourself, put them before `-jar`.

| Option | Default | Description |
|---|---|---|
| `-Dpaper.world-threading` | `true` | `false` turns all multithreading off |
| `-Dpaper.world-threading.threads` | All CPU threads (at least 2) | Number of ticking threads, including the main thread. A tick is only split into as many parts as there are distant regions or worlds, so more threads help little if everything is in one place |
| `-Dpaper.world-threading.defer-poi-searches` | `true` | When villagers and others look for beds or workstations and that data was not read yet, they look once it is, instead of stopping the server to read it. With `false` the server stops for it like the original Paper |
| `-Dpaper.region-threading` | `true` | Region threading. `false` turns it off |
| `-Dpaper.region-threading.min-entities` | `100` | A world with fewer entities is not split |
| `-Dpaper.region-threading.min-blocks` | `128` | Not split with fewer chunks or block entities (such as hoppers) than this |
| `-Dpaper.region-threading.min-ticks` | `16` | Not split with fewer scheduled ticks (redstone, fluids) or block events (pistons) at once than this |
| `-Dpaper.region-threading.max-wait` | `50` | If regions keep waiting for each other for more than this share (%) of the time, that work is not split for a while. At most 35 while plugins that pause other regions are running |
| `-Dpaper.compute-threading` | `true` | Compute threading. `false` turns it off |
| `-Dpaper.compute-threading.verify` | `false` | Computes every precomputed value again and compares it (for checking, slow) |
| `-Dpaper.redstone.verify` | `false` | Computes every reused wire strength again and compares it (for checking, slow) |
| `-Dpaper.world-threading.trusted-plugins` | None | Names of plugins (comma-separated) that do not pause other worlds even though they use NMS. Only list plugins you know to be safe. Listing Skript did not make it faster. |
| `-Dpaper.world-threading.brief-spin-nanos` | `3000` | How long to wait (in nanoseconds) for the turn to run an event before going to sleep. `0` turns it off |
| `-Dpaper.world-threading.debug` | `false` | Logs which code paused other worlds or regions, and how often |

</details>

> [!TIP]
> If something goes wrong, first check whether it also happens with `-Dpaper.world-threading=false`.

## Folders

| Path | Contents |
|---|---|
| `Paper-mt/` | The changed server sources. The changes to Minecraft code are in `paper-server/patches/features/0038-World-and-region-threading.patch` |
| `tools/foldbench/` | Performance testing tool for any Paper server |
| `bench/` | Benchmarks and stability checks, quick comparison (`bench/quick.py`), results (`bench/results`) |
| `docs/` | [Benchmark results](docs/benchmarks.md) (in Korean) and graphs (drawn by `bench/chart.py`) |
| `CHANGES-world-threading.md` | Changes, measurements and remaining risks (in Korean) |
| `LICENSE` | Full text of the GPL v3 |

## License

Foldpaper is distributed under the [GNU GPL v3](LICENSE). This follows the license of the original [Paper](https://github.com/PaperMC/Paper), and the newly added code is under the same license.

| What | License |
|---|---|
| Code changed or added by Foldpaper, benchmarks, documents | [GPL v3](LICENSE) |
| Original Paper code (`Paper-mt/`) | GPL v3. Code by some contributors may also be used under MIT ([list and explanation](Paper-mt/LICENSE.md)) |
| `bench/skript/config.sk` | Default configuration file of [Skript](https://github.com/SkriptLang/Skript) (GPL v3) |

The Minecraft sources and server files belong to Mojang and are not included in full in this repository. The patch files contain only the changed parts and the code around them. To run the server you have to agree to the [Minecraft EULA](https://aka.ms/MinecraftEULA).

## Thanks to

| Who | Tested |
|:---:|---|
| <a href="https://github.com/Shai0717"><img src="https://github.com/Shai0717.png?size=160" width="80" alt="Shai0717"><br><b>@Shai0717</b></a> | ✅ Real players joining<br>✅ Portals<br>✅ Command blocks |
