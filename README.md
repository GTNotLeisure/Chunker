# Chunker

**English** | [简体中文](README_zh_CN.md)

Chunker is a backport of [Chunky](https://github.com/pop4959/Chunky) for Minecraft Forge 1.7.10, combining chunk pregeneration with optional distant terrain streaming. It supports both single-player worlds and dedicated servers, with client-side distant terrain delivery to Roxy (with Voxy) or Distant Horizons.

## Getting Started

- [Installation](#installation)
- [Pre-generating Chunks](#pre-generating-chunks)
- [Map Mods](#map-mods)
- [Distant Terrain](#distant-terrain)
- [Command Reference](#command-reference)
- [Offline Trimming](#offline-trimming)
- [Lossless Region Compaction](#lossless-region-compaction)

### Installation

Chunker requires Minecraft Forge `10.13.4.1614`, GTNHLib `0.11.58` or newer, and UniMixins. In GT New Horizons 2.9.2, the bundled dependency set can be retained as-is; the Java 17–26 edition was validated on Java 25.

| Environment | Required JARs in `mods/` |
| --- | --- |
| Single-player | `chunker-1.0.0.jar` |
| Dedicated server | `chunker-1.0.0.jar` |
| Multiplayer client | Optional; install `chunker-1.0.0.jar` for the in-game control panel and distant terrain reception. |
| Client renderer: Roxy + Voxy | `roxy-0.4.4-gtnh-alpha.jar` + [`voxy-0.2.16-beta+1.21.11.jar`](https://modrinth.com/mod/voxy/version/H3w2nVdU) |
| Client renderer: Distant Horizons | [`DistantHorizons-3.4.1.1-GTNH.jar`](https://github.com/GTNewHorizons/DistantHorizons/releases/tag/3.4.1.1-GTNH) |

Select at most one client distant-terrain renderer:

- **Roxy + Voxy** requires Java 21 or newer, LWJGL3ify, and Angelica configured with the **OpenGL** backend. Download the original Voxy JAR separately and preserve its original filename.
- **Distant Horizons (GTNH)** requires LWJGL3ify `3.0.15` or newer.
- **Dedicated servers** require only Chunker and its mandatory library dependencies; no client renderer mods should be installed on the server.

Configuration is stored in `config/chunker.cfg` and can be edited in-game via **Mods → Chunker → Config**. After modifying `config/chunker.cfg` externally on a host or dedicated server, run `/chunker reload` to apply the updated values. On multiplayer servers, each client manages its own terrain reception preference independently.

### Pre-generating Chunks

> **Note:** Manual pregeneration tasks always execute full world generation and persist new chunks to disk. Back up the world save before starting a large task.

In single-player worlds, the save owner may manage pregeneration tasks even when cheats are disabled. On dedicated servers, commands may be issued from the server console or by players with command permission level 2.

Open the control panel with `/chunkerpanel` or `/chunkerlod panel`, or assign a key in **Controls → Open Chunker Panel**. Alternatively, the following commands configure and start a 9 × 9 chunk square centered on the Overworld spawn point:

```text
/chunker world 0
/chunker spawn
/chunker shape square
/chunker radius 4c
/chunker pattern ring
/chunker selection
/chunker start
/chunker progress 0
```

Each dimension supports one active task at a time. Tasks that were running when the world closed resume automatically on startup by default, whereas manually paused tasks remain paused. Run `/chunker continue 0` to resume a paused Overworld task. Note that Forge chunk population may also generate adjacent border chunks around the selected targets.

### Map Mods

Install the same Chunker build on both ends. Clients can use any of the map mods below. Multiple maps share one surface stream. Configure access, reception, overwrite and rate limits under **Mods → Chunker → Config → Map Mods** or the `maps` section of `config/chunker.cfg`. When upgrading from the JourneyMap-only configuration, Chunker keeps sharing, reception and live updates disabled if you turned them off. It also preserves operator-only access. Explicit `maps` values take precedence. Review rate limits and overwrite settings separately.

- **JourneyMap 5 or 6** uses the matching native surface renderer. Install one major version. Day and night tiles are protected separately by default.
- **Wayfarer's Map** uses its native 2D surface and biome scanner. Cave and 3D layers stay untouched.
- **Xaero's World Map** imports tiles into the active writable surface map. **Xaero's Minimap** reuses World Map data when enabled. Standalone Minimap fills nearby blank areas with map colors and keeps a local window in memory.

Map sharing runs independently of distant terrain. The host scans saved, populated chunks in the current dimension, including old saves and pregenerated areas. Newly saved chunks and surface changes in loaded areas follow automatically. Sharing never generates or force-loads chunks. Missing neighbors, deep transparent layers and tile entity textures can affect the result.

> **Privacy note:** Map sharing and reception are **enabled by default**. Connected players can see the entire mapped surface of their current dimension, including other players' builds and unsaved surface changes. Before opening a private world to other players, set `maps.enabled=false` or `maps.operatorsOnly=true` in `config/chunker.cfg`. Disabling sharing stops future transfers, while maps already received remain on clients.

| Who | Command | Effect |
| --- | --- | --- |
| Host or operator | `/chunker map status`, `/chunker map on`, `/chunker map off` | View subscriber and transfer counts, enable map sharing, or disable it. |
| Host or operator | `/chunker map operatorsOnly on` | Restrict map reception to players permitted to run `/chunker`. Use `off` to allow everyone again. |
| Host or operator | `/chunker map sendPerTick 32`, `/chunker map bytesPerTick 65536` | Set per-player server tick limits: 1–128 chunks and 4,096–1,048,576 payload bytes (examples show defaults). |
| Host or operator | `/chunker map refreshSeconds 10`, `/chunker map refreshPerTick 8` | Set the target interval between loaded-area scans (1–3,600 s; `0` disables live updates) and the shared sampling cap (1–64 chunks/tick). Block placement and breaking take priority; TPS protection may delay a scan. |
| Client | `/chunkermap status`, `/chunkermap off`, `/chunkermap on` | Inspect sync progress or toggle map reception across all worlds (`maps.receiveMap`). |
| Client | `/chunkermap refresh off`, `/chunkermap refresh on` | Toggle live updates while keeping saved chunk synchronization enabled (`maps.refreshMap`). |
| Client | `/chunkermap renderPerTick 32` | Set the client processing limit to 1–128 chunks per tick (`maps.renderPerTick`). |
| Client | `/chunkermap rescan`, `/chunkermap overwrite on` | Rescan the current dimension. Already-mapped tiles are preserved per layer by default; enabling overwrite triggers a fresh scan. Restore protection with `/chunkermap overwrite off` (`maps.overwriteMap`). |

### Distant Terrain

In single-player worlds, Chunker attaches automatically once a supported renderer is active. On compatible multiplayer servers, any player may opt in with `/chunkerlod on`, inspect delivery metrics with `/chunkerlod status`, or unsubscribe with `/chunkerlod off`. These commands affect only the current session. To opt in automatically on compatible servers, enable **Mods → Chunker → Config → Client → Receive Multiplayer Terrain**.

> **Real generation increases save size and server load.** The host saves terrain, vegetation and structures around subscribed players. Existing configurations retain their selected mode. Run `/chunker auto real` to enable real generation for all saves in this instance.

| Host / Operator Command | Behavior |
| --- | --- |
| `/chunker auto` | Shows the current mode, radius limit, average tick time (MSPT) and delivery statistics without changing any settings. |
| `/chunker auto real` | **Real Generation (default).** Runs the world's full generation and decoration routines around subscribed players and saves new chunks. |
| `/chunker auto preview` | Reads saved chunks and samples missing terrain without writing new chunks to disk. |
| `/chunker auto off` | Disables automatic distant terrain delivery while leaving manual pregeneration tasks unaffected. |
| `/chunker auto radius 64` | Sets the server-side maximum radius in chunks (`1`–`512`, default `128`). Effective range is also bounded by the client renderer's distance setting. |

Preview sampling supports RWG2, vanilla Overworld, Superflat, Nether, and End terrain. Structures, vegetation, and modded decoration may differ from the preview once chunks are fully generated. World generators without a dedicated preview provider stream existing saved chunks only.

To view distant terrain out to a 256-chunk radius, execute `/chunker auto radius 256` on the host and `/roxy distance 256` on the client (or set the render distance to `256` in Distant Horizons). A circle of radius 256 spans 205,861 chunks. When operating in `real` mode, begin with a smaller radius and expand incrementally, as full world generation and decoration also trigger neighboring chunk loads.

In single-player worlds with Distant Horizons installed, Chunker coordinates terrain generation and keeps Distant Horizons' built-in generator idle so that preview terrain does not trigger unintended disk writes. Behind proxy networks, Chunker assigns each server save an identifier stored in `<world>/chunker/world.id` so client renderer caches remain isolated per backend. Retain this file when restoring backups; if duplicating a save to operate as an independent backend server, delete `world.id` from the offline copy prior to its initial startup.

### Command Reference

Prefix all commands below with `/chunker` (or the alias `/chunky`). Omit the leading slash when entering commands in the server console. Coordinates and manual task radii default to blocks; append `c` (16 blocks), `r` (512 blocks), or `k` (1,000 blocks) as unit suffixes.

| Command | Description |
| --- | --- |
| `world <id>`, `spawn`, `center [x z]` | Select the target dimension and set the selection center to spawn, explicit coordinates, or your current position. |
| `radius <x> [z]`, `corners <x1> <z1> <x2> <z2>` | Define the selection by radii or opposing corner coordinates. |
| `worldborder` | Select the full 1.7.10 coordinate bounds. Inspect the selection size before starting. |
| `shape <name>`, `pattern <name>`, `selection` | Configure the selection geometry and traversal pattern, or display the current selection. |
| `start [id [shape [x z [r [rz]]]]]` | Start the current selection or supply parameters inline. `start *` targets all currently loaded dimensions. |
| `progress [id]`, `pause [id]`, `continue [id]`, `cancel [id]` | Inspect, pause, resume, or cancel tasks. Omitting the dimension applies to **all active tasks**. |
| `confirm` | Confirm a pending cancellation or large-selection start within 30 seconds. Cancelling preserves already generated chunks. |
| `limit <chunks/s>` | Cap the throughput of the selected dimension's task. `0` removes the per-task rate limit; server tick budgets remain enforced. |
| `tps [key [value]]`, `performance [key [value]]` | Display measured TPS and performance settings, inspect a specific key, or apply and save a new value immediately (press Tab to autocomplete keys; e.g., `/chunker tps minTPS 16`). |
| `quiet <seconds>`, `silent [true/false]` | Configure the periodic progress reporting interval or toggle periodic reports. |
| `debug`, `reload`, `help` | Display terrain and tick diagnostics, reload `config/chunker.cfg`, or show command summaries. |

- **Supported shapes:** `square`, `rectangle`, `circle`, `ellipse` (`oval`), `diamond`, `triangle`, `pentagon`, `hexagon`, `star`
- **Supported patterns:** `ring`, `spiral`, `concentric`, `strip`, `loop`, `region`, `world`, `csv`

`pattern world` targets existing saved chunks within the selection. `pattern csv <name>` reads **chunk coordinates** from `config/chunker/data/<name>.csv` (UTF-8 encoded, one `x,z` pair per line) and bypasses geometric filtering. Switch back to `pattern ring` to resume area-based generation.

### Offline Trimming

To keep Chunker from regenerating trimmed chunks on restart, pause any manual task in the target dimension before shutdown (for example, `/chunker pause 0` for the Overworld). If automatic terrain is set to `real`, also run `/chunker auto preview` or `/chunker auto off`. The mode applies to all saves in this instance.

> **Warning:** Shut down the Minecraft client or server completely before running the offline trimming utility.

Execute the standalone trim JAR with Java 25 outside the `mods/` directory, replacing `World` with the Overworld save root directory containing `level.dat`. The example below performs a dry run evaluating chunks outside a square extending 2,048 blocks from the Overworld origin in each direction:

```text
java -jar chunker-1.0.0-trim.jar "World" --dimension 0 --center 0 0 --radius 2048
```

Pass `--inside` to invert the selection and target chunks inside the specified region. Verify the dry-run summary before adding `--apply` to commit changes. Before replacing any region file, the tool backs up every affected `.mca` file to `<world>/chunker/backups/`. Execute with `--help` to inspect age (`--older-than-days`) and inhabited-time (`--inhabited`) filtering options.

### Lossless Region Compaction

With the client and server fully stopped, use the same Java 25 utility to estimate lossless space savings for a dimension (replace the JAR filename with the version you downloaded):

```text
java -jar chunker-1.1.1-journeymap-trim.jar "World" --dimension 0 --compact
```

Add `--apply` to rewrite only region files that shrink. Compaction preserves every chunk and timestamp, reclaims unused sectors, and retries zlib compression near sector boundaries. Every recompressed record is verified to decompress to the exact original NBT bytes, and oversized chunks are copied verbatim. Selection and deletion flags cannot be combined with `--compact`.

Ensure sufficient free disk space for staging files and backups. Reported savings reflect the active region files only; backups stored under `<world>/chunker/backups/` consume additional space until moved or removed. Online chunk generation continues to use the server's normal compression settings.

## Troubleshooting & Support

- If **distant terrain is missing**, run `/chunkerlod status` on the client and ask the host to check the mode and radius with `/chunker auto`.
  - With **Roxy**, run `/roxy status` and use `/roxy on` if rendering is disabled. Keep the vanilla render distance below Roxy's distance.
  - With **Distant Horizons**, check that rendering is enabled, the current dimension is outside the ignore list and the LOD render distance exceeds the vanilla render distance.
- If **pregeneration stalls**, run `/chunker progress` and `/chunker tps`. With `tpsProtection` enabled, new steps pause when measured TPS drops below `minTPS` or average MSPT reaches `msptLimit`. Lower `minTPS` before reducing `targetTPS` below it. Disabling `tpsProtection` may cause server lag, though `workMillis` and `chunksPerTick` limits still apply.
- **Bug reports:** Include software versions (Java, Forge, GTNHLib, Chunker, and renderer), target dimension, executed commands, and relevant log excerpts.

## Acknowledgements

Chunker’s pregeneration builds on the work of pop4959 and the [Chunky](https://github.com/pop4959/Chunky) contributors. We thank RasaNovum and fenflow for [Roxy](https://github.com/fenflow/Roxy), Cortex for [Voxy](https://modrinth.com/mod/voxy), the [Distant Horizons](https://github.com/GTNewHorizons/DistantHorizons) contributors, and the GT New Horizons community for maintaining the 1.7.10 ecosystem and toolchain.

## License

Chunker is licensed under the [GNU General Public License v3.0](LICENSE), matching Chunky. External mods retain their respective licenses and are distributed separately.
