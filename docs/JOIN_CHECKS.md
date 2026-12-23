# Join checks

A join check starts real dev clients and dev servers with no display, in a Linux container, and each cell reports PASS
or FAIL by itself. It proves that a client can join a server on each pair of loaders, and that Atlantis never stops a
vanilla peer from joining. The server GameTests do not cover this, because a mock player has no connection.

## What a cell is

A cell is a client and a server. Its name is `<client>-<server>`. The check addon `atlantis_joincheck`
(`common/src/gametest/fixtures/joincheck`) is the dev addon of every Atlantis process. Each side writes a verdict file.
Vanilla is Mojang's 1.21.1 server jar or client, started with no Atlantis, so only the Atlantis side judges.

| Cell | Client | Server | Verdicts |
|---|---|---|---|
| `neoforge-neoforge` | NeoForge + Atlantis | NeoForge + Atlantis | both |
| `fabric-fabric` | Fabric + Atlantis | Fabric + Atlantis | both |
| `fabric-neoforge` | Fabric + Atlantis | NeoForge + Atlantis | both |
| `neoforge-fabric` | NeoForge + Atlantis | Fabric + Atlantis | both |
| `vanilla-neoforge` | vanilla | NeoForge + Atlantis | server |
| `vanilla-fabric` | vanilla | Fabric + Atlantis | server |
| `neoforge-vanilla` | NeoForge + Atlantis | vanilla | client |
| `fabric-vanilla` | Fabric + Atlantis | vanilla | client |
| `neoforge-single` | NeoForge single player | integrated | both, one process |
| `fabric-single` | Fabric single player | integrated | both, one process |
| `neoforge-reconfigure` | NeoForge + Atlantis | NeoForge + Atlantis | both |
| `fabric-reconfigure` | Fabric + Atlantis | Fabric + Atlantis | both |
| `neoforge-crash` | NeoForge + Atlantis | NeoForge + Atlantis | both, after the crash |
| `fabric-crash` | Fabric + Atlantis | Fabric + Atlantis | both, after the crash |
| `neoforge-reopen` | NeoForge single player | integrated | both, one process, after the crash |
| `fabric-reopen` | Fabric single player | integrated | both, one process, after the crash |

## What each cell proves

The processes start as the loaders' run tasks start them, with the check's own additions. Clients run offline, and
servers run with `online-mode=false`.

**Atlantis on both sides** (the pairs, the single-player cells, the reconfigure cells and the second run of the crash and reopen cells):

| Side | Step | Passes when |
|---|---|---|
| server | `handshake` | the client has the addon, with the protocol and addon list of the handshake |
| client | `synced_default` | the first value of the per-player synced value from the server is its default, and it arrives before the first message |
| client | `to_client` | the message of the server arrives |
| server | `to_server` | the answer message arrives, with the same nonce |
| server | `request` | the request of the client arrives |
| client | `request_reply` | the reply arrives, and it belongs to the nonce |
| server | `synced_set` | the server sets the value, and it reads back |
| client | `synced_value` | the new value arrives |
| both | `held` | after `JoinDone`, the player stays connected for the hold time (10 seconds) |

The four pairs add a step before `held`: the server turns the messages of the addon off, as an unload does. The client
selects another hotbar slot when it sees that, and then the server turns them on again.

| Side | Step | Passes when |
|---|---|---|
| server | `addon_off` | no message goes out while the addon is off, the client selects another slot, and a message goes out after that |
| client | `addon_off` | while the addon is off, `Network.serverHasAddon` is `false` and the synced value is its default, and then the message and the value arrive |

The `*-single` cells turn on the static level `atlantis:example` (`create_default_atlantis_level: true`) and create the world through the screen of a new world, so the experimental settings warning fails them; their server records `static_level` first, when the integrated server has that level.

The client of the `*-single` cells first checks `trident_require_all_addons`. Its game folder has a broken addon jar and
the saved world `refused`. With the system property of the setting on, each of these steps must show the screen "This
World Cannot Open", and its button must go back to the title screen. Then the property is off, and the same client
creates its world.

| Side | Step | Passes when |
|---|---|---|
| client | `saved_world_refused` | the saved world does not open, and its folder has no new file |
| client | `new_world_refused` | the create button makes no world folder |
| client | `optimize_refused` | Optimize World does not start, `level.dat` is the same, and the folder is not locked |
| client | `loaded_world_refused` | a world that is loaded already starts no server, has no `level.dat`, and is not locked |
| client | `optimize_loaded_refused` | as `optimize_refused`, when the broken jar is deleted and only a `REGISTRY_INJECT` listener throws in the load of the registries |

The `*-reconfigure` cells add steps before `held`. The server creates a runtime level with a runtime dimension type and
moves the player into it, which reconfigures the connection. Then these steps run:

| Side | Step | Passes when |
|---|---|---|
| server | `reconfigure` | the player is in the new level |
| server | `client_kept` | `player.client()` still gives the client information |
| server | `synced_after_reconfigure` | the value of the player is still 7, `JoinReconfigured` goes out after the next tick, and the server sets 9 |
| client | `synced_after_reconfigure` | 7 arrived from the server again before `JoinReconfigured`, the client reads 7 then, and then 9 arrives |

The `*-crash` cells run twice in the same game folders. In the first run, the server puts the player and a second member,
who never comes, into the arena of an occasion with an `OccasionType` and saves, and its verdict ends. The runner then
kills the server and the client with `SIGKILL`, moves their verdicts and logs to `before-crash/`, and starts both again.
The second run must pass these steps and then the steps above. The client gets the name `JoinCheck`, so that it is the
same player in both runs.

| Run | Side | Step | Passes when |
|---|---|---|---|
| first | server | `arena` | the player is a member of the occasion and stands in the arena |
| first | server | `arena_saved` | after a save of the world, the player file has the arena and the mark of the occasion |
| second | server | `arena_kept` | at the login, the player file still has the arena and the mark |
| second | server | `recovered` | the player stands at the recovery position, and the occasion waits for the second member |
| second | server | `resumed` | the server removed the second member, `onResume` ran with the time that was saved, `onStart` did not run again, and the player is in the arena |

The `*-reopen` cells do the same in single player, but the occasion of the host has no type. So `recovered` passes when the
host stands at the recovery position and is in no occasion. An occasion with a type and without members runs next to it,
and `resumed` checks that it went on. The first run creates the world as a `*-single` cell does, and the second run opens
it from the disk. The host's data is then in `level.dat`, so `arena_saved` and `arena_kept` read that file. After
`resumed`, the second run gives the host items and experience and does the steps of a `*-reconfigure` cell, with one more:

| Side | Step | Passes when |
|---|---|---|
| server | `host_kept` | after the reconfiguration, the host has exactly these items and this experience, and is in the new level |

Without the last save of the host, Minecraft gives them the data from the time when the world was opened.

**A vanilla peer.** Atlantis sends nothing on `atlantis:main` to a peer without the channel, and the join does not fail.

| Side | Step | Passes when |
|---|---|---|
| server | `vanilla_joined` | the vanilla player joined and is on the player list |
| client | `joined` | the client is in the game, on a server with the brand `vanilla` |
| both | `nothing_sent` | Atlantis sent no frame on the connection |
| both | `held` | the peer stayed connected for the hold time (10 seconds) |

## Run a cell on the Mac

`scripts/headless` runs Gradle in the container. It builds the image when it is missing or changed, copies the working
tree to a volume, runs Gradle there, and copies `build/join-checks/` of that run back.

```sh
scripts/headless joinCheck -Pcells=fabric-neoforge     # one cell
scripts/headless joinCheck -Pcells=fabric-fabric,fabric-single   # some cells
scripts/headless joinCheck                              # all 16 cells
```

`joinCheck` refuses to run outside the container, because it downloads about 0.9 GB of vanilla files into the Gradle
home and starts games on the desktop. CI runs the same image.

- The first run builds the image and downloads the dependencies and the vanilla files into the volume
  `atlantis-headless-gradle`. Later runs reuse them.
- A cell takes 1 to 1.5 minutes, a crash cell about 3 minutes, a reopen cell about 2 minutes, and all 16 cells take about
  28 minutes, on an M-series Mac with Rosetta (see below). Without Rosetta they take much longer.
- `-Pjoincheck.timeout=<seconds>` sets the time a cell has before it times out (default 900, plus the hold time). Each of
  the two runs of a crash or reopen cell has this time.
- On the host, the script changes only `build/join-checks/` and `build/join-checks-failed/`. It replaces the first with the
  results of the run, or removes it when the run made none, such as after a compile error. Before that, it moves the
  folder of each cell that failed in the last run to `build/join-checks-failed/<time>-<cell>/`, with the failure in
  `summary.txt`. The newest 10 stay. It does not touch your dev run folders, your Gradle home or
  the Colima VM.
- Ctrl-C stops the container and every game in it.
- Only one run at a time is possible, because every run uses the same volumes. A second one stops with a message.

### The container is amd64

The script runs the image as `linux/amd64`, which Apple silicon emulates. The NeoForge client of Minecraft 1.21.1 has no
`linux-arm64` LWJGL natives, so it cannot start on `linux/arm64`. Set `HEADLESS_PLATFORM=linux/arm64` to run the
Fabric cells, the vanilla cells and the server work faster. A NeoForge client cell then fails.

QEMU emulation is slow. Rosetta makes the amd64 runs much faster. Colima needs the `vz` VM type for it. A VM that
uses another type cannot change it, so delete the VM and create it again (this removes its images and volumes):

```sh
colima delete && colima start --vm-type vz --vz-rosetta --memory 8 --cpu 4
```

If the VM already uses `vz`, `colima stop && colima start --vz-rosetta` is enough.

### Too little memory

A client and a server with software rendering need about 8 GiB. When the Docker host has less, the script stops before
it builds or copies anything and prints the command to raise it:

```sh
colima stop && colima start --memory 8 --cpu 4
```

For Docker Desktop, set Settings > Resources > Memory to 8 GB or more. `HEADLESS_MIN_MEMORY_GIB` changes the limit.

## Run in CI

The jobs run for a push whose commit message contains `[test]`.

- `joincheck-prepare` builds the image (with the GitHub Actions layer cache) and runs `./gradlew joinCheckPrepare` in it.
  That task resolves the dependencies of both loaders and downloads the vanilla files. When the job succeeds, it saves
  the Gradle home as one cache entry. Its key comes from the hashes of the Gradle files and `gradle.properties` files,
  so a change to them makes a new entry. The entry holds about 4 GB.
- `joincheck` has one matrix entry for each cell, so a failed job names its cell. Each entry waits for the prepare job,
  restores the cache entry (it never saves one), runs `./gradlew joinCheck -Pcells=<cell>` in the image, and uploads
  `build/join-checks/<cell>/` and `summary.txt` as the artifact `joincheck-<cell>`. Only the prepare job writes the
  layer cache of the image.
- The containers get `CI=true`, so Gradle turns off the build cache, parallel execution and configure on demand, as in
  the other jobs.

## Results

Everything of a run is in `build/join-checks/`.

```
build/join-checks/
  summary.txt                  one line for each cell
  <cell>/
    server/                    the game folder of the server
      joincheck/server.json    the verdict of the server
      console.log              the output of the process
      logs/                    latest.log and debug.log of the game
      crash-reports/           only after a crash
      before-crash/            only in a crash or reopen cell: the verdict and logs of the first run
    client/                    the same for the client
      joincheck/client.json
```

A single-player cell has only `client/`, and its one process writes `client.json` and `server.json`.
A vanilla process writes no verdict. For its logs, look at its `console.log` and `logs/`.

### The summary

`summary.txt` has one line for each cell, for example:

```
PASS fabric-fabric in 63 s.
FAIL fabric-neoforge after 910 s: timed out: the server waits for to_server; the client waits for synced_value.
FAIL neoforge-fabric after 12 s: the server exited with exit code 1 before the cell ended (no crash report).
```

A failed line gives the time and the reason. A step that failed gives its detail. A step that was still waiting when the
cell timed out is named. A failure in the first run of a crash or reopen cell starts with "before the crash:". A process
that exits before its verdict fails the cell at once, with the exit code and the newest crash report or `hs_err` file. The
task fails when a cell failed.

When a cell times out, each game process that still runs writes a thread dump before it is stopped. Search for
`Full thread dump` in its `console.log` to see where it hangs. A vanilla process writes one too.

### A verdict file

```json
{
  "cell": "fabric-fabric",
  "side": "server",
  "state": "pass",
  "waiting": null,
  "steps": [
    { "name": "handshake", "pass": true, "millis": 47991, "detail": "The client has the addon (...)" }
  ]
}
```

- `state` is `running`, `pass` or `fail`. A side that is still `running` names the step it waits for in `waiting`.
- Each step has its `name`, whether it passed, the time in milliseconds from the start of the side, and a `detail` that
  says what the side found.
- A side passes when all of its steps pass. The first step with `"pass": false` is the reason for a failure.
- A verdict from an earlier run is deleted before a cell starts, so a verdict file is always from this run.

## Add a cell

1. Add the cell to `JoinCell` (`buildSrc/src/main/kotlin/joincheck/JoinCell.kt`) and the steps of its sides to the
   check addon.
2. Add its name to the matrix of the job `joincheck`.
3. Add its row to the tables of this file.
