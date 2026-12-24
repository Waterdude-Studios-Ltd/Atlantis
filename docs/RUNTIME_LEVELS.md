# Runtime levels

Atlantis can add levels (dimensions) to a running server and remove them again, without a restart. This guide is for mod
and addon authors and for server admins. Levels that must exist from startup still go in `config/atlantis/levels.json`.

## Contents

1. [Quick start](#1-quick-start)
2. [Storage modes](#2-storage-modes)
3. [Sources](#3-sources)
4. [Dimension types](#4-dimension-types)
5. [Creating and removing](#5-creating-and-removing)
6. [Players](#6-players)
7. [Restarts and crashes](#7-restarts-and-crashes)
8. [addons](#8-addons)
9. [In-memory levels](#9-in-memory-levels)
10. [Hybrid servers](#10-hybrid-servers)
11. [Events](#11-events)
12. [Commands](#12-commands)
13. [Settings](#13-settings)
14. [Files](#14-files)
15. [Failure reasons](#15-failure-reasons)
16. [Known limits](#16-known-limits)

## 1. Quick start

```java
var spec = RuntimeLevelSpec.builder("mymod", "arena_1")
        .generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone")
        .dimensionType(BuiltinDimensionTypes.OVERWORLD)
        .storage(StorageMode.TRANSIENT)
        .expireAfter(Duration.ofMinutes(30))
        .exit(player -> LevelPosition.of("minecraft:overworld", 0.5, 64, 0.5))
        .build();

RuntimeLevels.create(spec).whenComplete((level, error) -> {
    if (error != null) {
        // error is a RuntimeLevelException, see reason()
        return;
    }
    // level.level() is the ServerLevel
});

RuntimeLevels.remove(spec.key());
```

`create` and `remove` return futures that complete on the server thread. **Do not call `join()` or `get()` on them on
the server thread**: the work runs on the server thread too, so that blocks the server for good.

The checks run before anything changes. A failed creation leaves nothing behind: no level, no folder, no listener.

## 2. Storage modes

| Mode | Files | After a restart |
| --- | --- | --- |
| `TRANSIENT` (default) | A temporary folder under `world/atlantis/transient/`, deleted when the level is removed. | Gone. Removed when the server stops; the folder is deleted again at the next start after a crash. |
| `PERSISTENT` | The normal dimension folder, `world/dimensions/<namespace>/<path>`. | Created again by Atlantis before the first player joins, with its files. |
| `MEMORY` | No chunk, entity, POI or saved data files. See [§9](#9-in-memory-levels). | Gone. Removed when the server stops. |

## 3. Sources

A spec has exactly one source of chunks.

| Builder method | Source |
| --- | --- |
| `generator(key, args...)` | A chunk generator registered with `AtlantisLevelRegistry.registerChunkGenerator`. |
| `generator(registries -> chunkGenerator)` | A function that builds the generator. Not for persistent levels, because a function cannot be stored. |
| `copyOf(levelKey)`, `copyOf(levelKey, options)` | A copy of another level, loaded or not. |
| `copyOfArchive(path, dimension, options)` | A copy of a dimension from a `.zip` archive. |

Built-in generators:

| Key | Arguments | Chunks |
| --- | --- | --- |
| `atlantis:superflat` | Block id (default stone) | Five layers of the block in the void biome, no structures. |
| `atlantis:void` | None | Empty chunks in the void biome. |
| `atlantis:structure_grid` | Distance in chunks, structure id | Void with one structure on a grid. |

### Copies

A copy takes only the region files in `region`, `entities` and `poi`, plus `data` if `CopyOptions.withIncludeData(true)`, but never
`data/chunks.dat`, so no forced chunks are copied. Chunks that the copy does not contain come from the generator of the
options (default `atlantis:void`).

- **A level that is not loaded** (for example a persistent level that was removed with its files kept) is copied from
  its folder.
- **A loaded level** is saved first on the server thread, like `/save-all flush`, which blocks the server for a moment
  on a large level. Its chunks are then read through its own file workers off the server thread. Each chunk is whole,
  but the level keeps running during the copy, so an entity that crosses a chunk border can end up in the copy twice or
  not at all. For an exact copy, copy a level that is not loaded.
- **A persistent copy** copies only once. After a restart, or when its addon creates it again, it uses its own folder,
  even if the source is gone.
- **An in-memory level** cannot be copied (`SOURCE_INVALID`), because its chunks are never written to disk.

Every copy is staged in `world/atlantis/staging/<random>`, checked, and only then moved into place. The staging folder
is emptied at startup.

- The game version of the chunks (`DataVersion`): newer than the server is refused; older is upgraded as chunks load.
- The height: up to 16 fully generated chunks are read, and the copy is refused if a section with blocks is outside the
  height of the dimension type of the new level. `CopyOptions.withAllowHeightMismatch(true)` copies anyway; those blocks
  are lost. Chunks from before 1.18 cannot be checked and give a warning.

### Archives

An archive is either:

- **A dimension folder**: `region/` (and `entities/`, `poi/`) at the root of the zip or in one top-level folder.
- **A world save**: `level.dat` at the root or in one top-level folder. The `dimension` argument picks the dimension:
  `minecraft:overworld` (default), `minecraft:the_nether`, `minecraft:the_end`, or a custom one from
  `dimensions/<namespace>/<path>`.

More than one candidate is refused. Archives are checked for safety before anything is extracted: entry names with
`..`, absolute paths, backslashes, colons or control characters refuse the whole archive, and the number of entries
and the extracted size (counted while writing) are limited ([§13](#13-settings)).

An optional `atlantis_level.json` in the dimension folder of the archive is checked when present:

```json
{
  "data_version": 3955,
  "min_y": -64,
  "height": 384
}
```

Commands only read archives from `config/atlantis/levels/archives/`, by file name.

## 4. Dimension types

The client receives the dimension type registry when it joins. So a runtime level normally uses a dimension type that
existed at startup:

1. **Vanilla and data pack types**, by key: `dimensionType(BuiltinDimensionTypes.OVERWORLD)` or
   `dimensionType("minecraft:the_nether")`.
2. **Types declared at startup:**
   - From code, during mod initialization:
     `AtlantisLevelRegistry.declareDimensionType("mymod", "tall", new DimensionType(...))`. It throws while a server
     runs. You can declare one instance under more than one key; Atlantis registers a copy for each later key.
   - From `config/atlantis/dimension_types.json`, a map from key to a dimension type in the format of data packs:

     ```json
     {
       "atlantis:tall": {
         "ultrawarm": false, "natural": true, "coordinate_scale": 1.0, "has_skylight": true, "has_ceiling": false,
         "ambient_light": 0.0, "monster_spawn_light_level": 0, "monster_spawn_block_light_limit": 0, "piglin_safe": false,
         "bed_works": true, "respawn_anchor_works": false, "has_raids": true,
         "logical_height": 384, "min_y": -64, "height": 384,
         "infiniburn": "#minecraft:infiniburn_overworld", "effects": "minecraft:overworld"
       }
     }
     ```

     An entry that cannot be read is skipped with an error; a key that exists already is not replaced.
3. **Runtime types** (off by default, `runtime_dimension_types_enabled`): `RuntimeDimensionTypes.add(key, type)`, or
   `newDimensionType(key, type)` on the spec builder. The type is added to the running server and stored in
   `dimension_types.json` with `"atlantis:source": "runtime"`, so it is declared at the next start. A player whose
   client does not have the type yet is **reconfigured** before it enters a level with it: the client shows a
   "reconfiguring" screen, the player entity is replaced (the loader and Atlantis logout and login events fire, but no
   join or leave message is shown), and the player is placed in the level. Packets sent to the old player object after
   its logout event are dropped, so do not keep the object. For addons with a client part, the open
   requests of the client fail with `UNKNOWN`, because the server possibly handled them, and its synced values go back to
   their defaults until the server sends them again, about one tick after the login (see "Networking" in
   `ADDON_STYLE_GUIDE.md`). Players who never enter such a level are never reconfigured. A type cannot be removed until
   a restart, even if the creation of its level fails.

A level cannot use `AtlantisLevelRegistry.UNIQUE_OVERWORLD_DIMENSION_TYPE` (a new type per level key); declare a type
instead.

## 5. Creating and removing

### Creating

`RuntimeLevels.create(spec)` checks the spec on the server thread between two ticks, prepares the files on a separate
file thread, and adds the level on the server thread between two ticks. The level is then `LIVE`. Its loader level-load
event fires (NeoForge `LevelEvent.Load`, Fabric `ServerWorldEvents.LOAD`), then `RUNTIME_LEVEL_CREATED`.

Other spec options:

| Option | Effect |
| --- | --- |
| `worldBorder(size)` | Own world border centered on 0, 0, which the players in the level see. A size above 59,999,970 blocks counts as that size. Without it, the border follows the overworld. |
| `expireAfter(duration)`, `expireAt(instant)` | Removes the level when the time runs out (wall-clock time, also while the server is stopped). |
| `deleteFilesOnExpiry()` | Moves the files of a persistent level to the trash when it expires. |
| `exit(player -> position)` | Where players go when the level is removed. Default: the world spawn. |
| `owner(id)` | The owner shown in commands. Default: the calling addon, or `atlantis`. |
| `tiedToOwner(boolean)` | See [§8](#8-addons). |
| `chunkCap(n)` | See [§9](#9-in-memory-levels). |
| `replaceStoredSpec()` | Replaces a different stored spec of a persistent level ([§7](#7-restarts-and-crashes)). |
| `reuseExistingFolder()` | Lets a persistent level use a dimension folder that has data but no stored spec. |

### Removing

`RuntimeLevels.remove(key)` or `remove(key, RemoveOptions.deletingFiles())`:

1. `RUNTIME_LEVEL_REMOVING` fires. A removal cannot be cancelled.
2. Players are moved out ([§6](#6-players)).
3. The chunks unload over a few ticks, so that mods see their entities leave. After
   `runtime_levels_drain_timeout_ticks`, the remaining entities are unloaded by hand.
4. Players who are still inside (for example because a plugin cancelled their teleport) are disconnected; they log in
   again at the world spawn.
5. The loader level-unload event fires, the level is saved (persistent only) and closed.
6. Files: a transient folder is deleted; the files of a persistent level are kept, or moved to
   `world/atlantis/trash/<namespace>/<path>-<time>-<random>` with `deletingFiles()`. `RuntimeLevels.purgeTrash()`
   empties the trash. If the move fails, the files go back to where they were and the error is logged; the removal
   still completes.
7. `RUNTIME_LEVEL_REMOVED` fires.

`RuntimeLevels.evacuate(key)` moves the players out without removing the level.

### Levels below another level

A key can have `/` in its path, so the folder of `test:a/b` is inside the folder of `test:a`. Each level keeps its own
files, in whichever order the two are made or deleted. Deleting a level takes only these files of its folder: the region
files in `region`, `entities` and `poi`, the content of `data`, `uid.dat` and `atlantis_level.json`. The folders of other
levels and files that Atlantis does not know stay. The log and the reply of the command name them.

## 6. Players

- **Evacuation:** each player's menu is closed, it is dismounted, its Pokémon battle ends, its sent-out Pokémon are
  recalled, and it is teleported to the exit of the level, or to a safe position at the world spawn. A player on the
  death screen respawns there; when the server stops, it does not respawn, but is saved at the world spawn. Respawn points in
  a removed level are cleared (an evacuation without removal keeps them). An exit in a level whose runtime dimension
  type the player's client does not know yet is not used; the player goes to the world spawn.
- **Entering:** players cannot enter a level that is being created or removed; they are sent to its exit instead.
  Other entities are kept out, also when a command teleports them.
- **Logging in:** a player who logged out in a runtime level that has since been removed logs in at the world spawn,
  not at its old coordinates in the overworld, and without the vehicle it rode. Atlantis remembers removed levels for
  `runtime_levels_removed_key_retention_days`. A player who logged out in a persistent level that is stored but not
  loaded, for example because its generator is missing, also logs in at the world spawn, with its vehicle, and keeps its
  respawn point in the level.

## 7. Restarts and crashes

- **Shutdown:** transient and in-memory levels are removed before the server saves its players, so the players are
  saved at their new position. Persistent levels are saved with the other levels.
- **Startup:** Atlantis deletes `world/atlantis/transient/` and `world/atlantis/staging/`, then creates the persistent
  levels again on the server thread before the first tick. A level whose generator or dimension type is missing is
  skipped with a warning; its stored spec and files are kept. A stored key that is not valid is skipped with an error
  and kept in the file.
- **Expiry while stopped:** a persistent level that expired while the server was stopped is not created again, also
  if an addon owns it. Its stored spec is removed, and its files are kept (or moved to the trash with
  `deleteFilesOnExpiry()`). A later `create` with the same key then needs `reuseExistingFolder()` to use the kept
  folder (`FOLDER_IN_USE` otherwise). If a startup level (`levels.json` or a data pack) uses the key when it expires, only
  the stored spec is removed: the level and its files stay.
- **Expiry and the same spec:** when an addon creates a persistent level again with a spec that matches the stored one,
  the level keeps the stored expiry time, so a restart or a reload does not extend it.
- **Pending creations, removals and evacuations** fail with `SERVER_STOPPING` when the server stops. A move to the trash
  that still waits is finished first.
- **Crash:** players who were in transient levels log in at the world spawn, and the next start cleans up.
- **Stored specs:** creating a persistent level with a key that is stored must use the same generator, arguments,
  dimension type and border (`SPEC_MISMATCH` otherwise, unless `replaceStoredSpec()`). A matching spec uses the stored
  folder.

## 8. Addons

A level belongs to the addon that calls `create`. With `tiedToOwner(true)` (the default), the level is removed when the
addon is torn down by reinit, reload or unload. The removal finishes inside the teardown, so the addon can create the
level again in its setup at once. Create levels in a `SERVER_STARTED` listener, not in `@Addon.Setup`: at startup the
server does not exist yet when `@Addon.Setup` runs, and Trident replays `SERVER_STARTED` after a reinit or reload.

- A tied **persistent** level keeps its files and stored spec. Atlantis does not create it again at startup; the
  addon's next `create` with the same spec uses its folder. Its stored spec is not marked removed at startup, so players
  who logged out in it log in there again once the addon creates it.
- A creation that is still running when its addon is torn down is cancelled and fails with `OWNER_TORN_DOWN`. A new
  creation of the same level waits until the cancelled one has ended.
- An untied level (`tiedToOwner(false)`) stays when its addon is torn down. If its generator comes from a class of the
  addon, the addon is marked `restartRequired`, and Trident refuses to reload or unload it.
- Unlike levels in `levels.json`, runtime levels do not mark an addon `restartRequired`. Registering a chunk generator
  or dimension type function still does.

## 9. In-memory levels

`StorageMode.MEMORY` blocks every chunk, entity, POI and saved data read and write of the level (reads too, because a
read creates its region file). A temporary folder still holds the lock of the level (and `uid.dat` on a hybrid server);
a copied in-memory level reads its copy from there.

- Every chunk that becomes fully loaded is pinned with a ticket at the next tick boundary, so its entities stay in
  memory.
- The level needs a world border. The chunks inside it plus the view distance around it,
  `(ceil(border / 16) + 2 × (viewDistance + 2) + 1)²`, must fit the chunk cap (`chunkCap(n)`, default
  `runtime_levels_memory_default_chunk_cap`). If the level goes over the cap anyway, Atlantis logs an error once,
  fires `RUNTIME_LEVEL_CAP_REACHED` and keeps the chunks; the owner decides what to do.
- An entity added to a chunk that is not loaded is lost (a normal level would write it to disk). A chunk that becomes
  fully loaded and unloads again within one tick can lose its entities.

## 10. Hybrid servers

Only **Arclight** (NeoForge and Fabric) is supported. On other hybrids, creation fails with `HYBRID`.

- A runtime level is a Bukkit world, named `<world>/<namespace>/<path>`. Atlantis fires `WorldInitEvent` and
  `WorldLoadEvent` when it is created and `WorldUnloadEvent` when it is removed. A plugin cannot cancel the removal.
- `Bukkit.unloadWorld` on a runtime level returns `false`. Use `RuntimeLevels.remove` or `/atlantis level remove`.
- Runtime dimension types are not supported on hybrid servers.

## 11. Events

| Key | Payload | When |
| --- | --- | --- |
| `UEvent.RUNTIME_LEVEL_CREATED` | `RuntimeLevelEventPayload.Created` | The level is live. |
| `UEvent.RUNTIME_LEVEL_REMOVING` | `RuntimeLevelEventPayload.Removing` (`reason()`) | The removal starts, before players are moved out. |
| `UEvent.RUNTIME_LEVEL_REMOVED` | `RuntimeLevelEventPayload.Removed` (`reason()`) | The level is closed. |
| `UEvent.RUNTIME_LEVEL_CAP_REACHED` | `RuntimeLevelEventPayload.CapReached` | An in-memory level went over its chunk cap. |
| `UEvent.RUNTIME_LEVEL_RECONFIGURE_PRE` | `DimensionTypeReconfigureEventPayload.Pre` (cancellable) | A player is about to be reconfigured. |
| `UEvent.RUNTIME_LEVEL_RECONFIGURE_POST` | `DimensionTypeReconfigureEventPayload.Post` | A reconfigured player is placed in the level. |

Removal reasons: `REQUESTED`, `EXPIRED`, `OWNER_TEARDOWN`, `SHUTDOWN`.

## 12. Commands

All need the permission `atlantis.level.manage` (default: op level 4). They only act on runtime levels, except `trust`.

| Command | Effect |
| --- | --- |
| `/atlantis level` or `/atlantis level list` | Lists the runtime levels. |
| `/atlantis level info <level>` | Shows a runtime level. |
| `/atlantis level create <key> <generator> <dimensionType> <transient\|persistent\|memory> [args...]` | Creates a level from a registered generator. `memory` uses a border of 512 blocks. |
| `/atlantis level create <key> copy <source> <dimensionType> <storage>` | Creates a copy of a level. |
| `/atlantis level create <key> archive <file> <dimensionType> <storage> [dimension]` | Creates a copy from an archive in `config/atlantis/levels/archives/`. |
| `/atlantis level remove <level> [--delete-files --confirm]` | Removes a level; the files of a persistent level are kept unless deleted (to the trash). |
| `/atlantis level purge --confirm` | Empties the trash. |
| `/atlantis level tp <level> [player]` | Teleports to 0, 0 of a level. |
| `/atlantis level evacuate <level>` | Moves every player out of a level. |
| `/atlantis level gc` | Lists removed levels that are still in memory, which shows a leak. |
| `/atlantis level trust <level>` | Ends the warning about experimental settings for a static level that the world lost. See below. |

`/atlantis goto <dimension>` suggests every loaded level, including runtime levels.

**The warning about experimental settings.** Minecraft shows it for a world that saves a level of another source.
Atlantis records the static levels of each world, so that they do not cause it, also after they are gone. A world that
lost a static level before Atlantis kept this record (before 10.0.0) still shows it. Atlantis cannot know who made such
a level, so name it: `/atlantis level trust <level>` adds it to the record, and the warning ends from the next time the
world opens. The command suggests the levels that it accepts: the world saves them, no installed mod, addon or data pack
provides them, and they are not on record. Atlantis does not see a mod that adds its levels only after the registries
load, so the command also accepts a level of such a mod. Trust only a level that you know. If another level, a data pack
or an experimental feature also causes the warning, it stays.

To keep a world closed while an addon that makes its levels is missing or failed, see "Worlds and incomplete addons" in
the [hotswapping guide](TRIDENT_HOTSWAPPING.md#worlds-and-incomplete-addons). If `atlantis.aon` cannot be read, that
check does not run, and the world opens with one error in the log. The system property
`atlantis.trident.requireAllAddons` needs no file.

## 13. Settings

In `config/atlantis/atlantis.aon`:

| Setting | Default | Effect |
| --- | --- | --- |
| `runtime_levels_enabled` | `true` | Runtime levels can be created. |
| `runtime_levels_max` | `32` | The maximum number of runtime levels at the same time. |
| `runtime_levels_removed_key_retention_days` | `90` | How long removed levels are remembered for logins. |
| `runtime_levels_drain_timeout_ticks` | `200` | How long a removed level may take to unload its chunks. |
| `runtime_levels_archive_max_entries` | `200000` | The maximum number of entries in an archive. |
| `runtime_levels_archive_max_bytes` | `8589934592` | The maximum extracted size of an archive (8 GiB). |
| `runtime_levels_memory_default_chunk_cap` | `4096` | The default chunk cap of an in-memory level. |
| `runtime_dimension_types_enabled` | `false` | Dimension types can be added while the server runs. |
| `runtime_dimension_types_cooldown_seconds` | `10` | The time between two reconfigurations of a player. |
| `runtime_dimension_types_configuration_timeout_seconds` | `30` | How long Atlantis waits for a reconfiguration to finish. |

## 14. Files

| Path | Content |
| --- | --- |
| `world/atlantis/runtime_levels.json` | Live levels, stored specs of persistent levels and removed levels. Written at once on each change. A file that cannot be read, or that is empty, is renamed to `.broken-<time>`, never deleted. If the rename fails, nothing is saved until it works. |
| `world/atlantis/level_stems.json` | The static levels that this world ever had, and those that `trust` added. They cause no warning about experimental settings. Atlantis never removes a level from it. |
| `world/atlantis/transient/` | Folders of transient and in-memory levels. Deleted at startup. |
| `world/atlantis/staging/` | Copies that are not checked yet. Deleted at startup. |
| `world/atlantis/trash/` | Files of removed persistent levels whose files were deleted. Emptied by `purge`, except the files of another level that an older version moved there, and folders that Atlantis did not make. The reply gives their number. |
| `world/dimensions/<namespace>/<path>` | Folders of persistent levels. |
| `config/atlantis/dimension_types.json` | Dimension types declared at startup. |
| `config/atlantis/levels/archives/` | Archives that commands can copy from. |

## 15. Failure reasons

`RuntimeLevelException.reason()`:

| Reason | Meaning |
| --- | --- |
| `SERVER_NOT_RUNNING`, `SERVER_STOPPING` | No server runs, or it stops. |
| `DISABLED` | Runtime levels, or runtime dimension types, are turned off in the settings. |
| `HYBRID` | A hybrid server other than Arclight, or a feature that hybrids do not support. |
| `KEY_IN_USE` | A loaded level, a level in `levels.json` or another runtime level uses the key. |
| `BUSY` | Another operation for the key is in progress, or the level is not live. |
| `UNKNOWN_DIMENSION_TYPE`, `UNKNOWN_GENERATOR` | The dimension type or generator is not registered. |
| `GENERATOR_FAILED` | The generator function failed or gave nothing. |
| `NOT_SERIALIZABLE` | A persistent level with a generator function. |
| `NOT_SUPPORTED` | A source that this version does not support. |
| `LIMIT_REACHED` | `runtime_levels_max` is reached. |
| `NOT_RUNTIME` | The level is not a runtime level. |
| `FOLDER_IN_USE` | The folder of a persistent level has data that no stored spec owns. The folders of levels below its key and empty folders do not count. The message names the files. |
| `SPEC_MISMATCH` | A persistent level with this key is stored with a different spec. |
| `INVALID_SPEC` | For example an in-memory level without a fitting border, a different dimension type with the same key, or a key with an empty, `.` or `..` path segment. |
| `SOURCE_LOADED`, `SOURCE_INVALID` | The level to copy is being created or removed, or the source does not exist or cannot be used. |
| `ARCHIVE_INVALID` | An unsafe entry, no usable layout, or over a limit. |
| `HEIGHT_MISMATCH`, `DATA_VERSION_NEWER` | The copied chunks do not fit the dimension type, or come from a newer game. |
| `LOAD_FAILED`, `IO_FAILED` | Building the level, or file work, failed. Everything is rolled back, and the files of a persistent level are deleted only if this creation made them. |
| `OWNER_TORN_DOWN` | The addon that creates the level was torn down before the level was live. |

## 16. Known limits

- Mods that find dimensions by iterating the `LEVEL_STEM` registry do not see runtime levels.
- Clients that joined before a level was created do not get it in the suggestions of vanilla commands such as
  `/execute in`. `/atlantis goto` and `/atlantis level` suggest it.
- A live copy is not a snapshot (see [§3](#copies)).
- NeoForge keeps one small array of tick times per removed level key until a restart.
