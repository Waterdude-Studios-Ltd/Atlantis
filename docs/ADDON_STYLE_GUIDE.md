# Addon style guide

This guide gives the rules for the code of an **addon**: a jar that Atlantis loads on Minecraft 1.21.1 under NeoForge or
Fabric, with Pixelmon or Cobblemon. Use it for each new addon and for each change to an addon. To move an old Forge mod
to an addon, also read [Porting a legacy Atlantis mod to an addon](PORTING_TO_ADDON.md). That guide tells how to change
old code until it obeys these rules.

Read the [`tine-example`](../../tine-example) README for the basics of an addon project. The examples come from
AquaGyms, the first addon.

## Contents

1. [Limits of an addon](#1-limits-of-an-addon)
2. [Project](#2-project)
3. [Lifecycle](#3-lifecycle)
4. [Configs and data](#4-configs-and-data)
5. [Java](#5-java)
6. [UI pages](#6-ui-pages)
7. [Text](#7-text)
8. [Permissions](#8-permissions)
9. [Commands](#9-commands)
10. [Events](#10-events)
11. [Networking](#11-networking)
12. [Pokémon mods](#12-pokémon-mods)
13. [Minecraft 1.21.1](#13-minecraft-1211)
14. [Mixins](#14-mixins)
15. [Testing](#15-testing)
16. [Review checklist](#16-review-checklist)

## 1. Limits of an addon

An addon compiles against `atlantis-common` and vanilla Minecraft only. It never sees NeoForge, Fabric, Pixelmon or
Cobblemon classes. Because of this, one jar runs on all of them, and these limits apply:

- **A client needs neither the addon nor Atlantis.** All that a player sees must come from vanilla packets: chest
  menus (Atlantis pages), chat, items with vanilla data components, sounds and particles of Minecraft, and entities
  that the Pokémon mod already syncs. Atlantis on a client loads only the addons in the client's own folders. A client
  with Atlantis and the addon also runs the client part of the addon (see [Client part](#client-part)), and gets its
  messages and synced values (see [§11](#11-networking)). Use them for extras: the addon must still work for a client
  without them.
- **No access transformers or access wideners.** Use `@Accessor` and `@Invoker` mixins.
- **No direct calls to a Pokémon mod.** Use `Mods.pokemon()` (see [§12](#12-pokémon-mods)). If a feature is missing,
  add it to Atlantis (see [When a feature is missing](#when-a-feature-is-missing)).
- **No registries.** An addon cannot register blocks, items, entities or menus, because clients do not know them.

A mod that needs one of these cannot be an addon. Keep it as a mod for each loader.

### Clients of every loader

A server with Atlantis and addons takes vanilla clients, NeoForge clients and Fabric clients, each with or without
Atlantis, on NeoForge and on Fabric. Atlantis and its addons must never be the reason that a client cannot join. At a
join, the loaders check:

- **Network channels.** NeoForge refuses a client that does not have a channel that is not optional. Fabric sends on a
  channel only if the client has it. Atlantis has one channel, `atlantis:main`, which is optional on both loaders: a
  client without it joins, and Atlantis sends on it only to a client that has it. An addon adds no channel of its own:
  it sends its messages on `atlantis:main` (see [§11](#11-networking)). Apart from these, send only vanilla packets
  (see [§10](#10-events)).
- **Registries.** An entry of a built-in registry (an item, block, entity, menu, argument type or data component)
  exists only on clients with the mod that adds it. An addon adds none. Data-driven registries are safe: the server
  sends their entries in full, as for a data pack, so dimension types and levels of runtime levels reach every client.
- **Commands.** The server sends the command tree with the type of each argument. Use only the argument types of
  Brigadier and Minecraft (see [§9](#9-commands)).

A mod with content on the server, such as Cobblemon or Pixelmon, or any mod that adds items, blocks or entities,
decides for itself which clients can join. Such a mod usually needs itself on the client, and it decides if a client
of another loader works. Atlantis cannot change that.

## 2. Project

Describe the addon in `src/main/resources/addon.json`. List `mixins` only if the addon has mixins.

```json
{
  "$schema": "https://waterdu.de/atlantis/schemas/addon.schema.json",
  "id": "aquagyms",
  "version": "${version}",
  "name": "AquaGyms",
  "authors": ["Atlantis Development"],
  "atlantis": ">=${atlantisVersion}",
  "reloadable": true
}
```

`$schema` lets the editor check the file. `addon.schema.json` is the schema of the highest release of Atlantis. If the
addon builds against a beta or a snapshot, use the schema of that version, for example
`https://waterdu.de/atlantis/schemas/addon-10.1.0-beta1.schema.json`, so that the editor knows its new keys. The build
warns if `$schema` names another version than the one that the addon builds against. Write the version as text, because
the editor does not fill in tokens.

The build fills in `${version}` and `${atlantisVersion}`. It fills in nothing else in the jar, so constants in Java
are literals. `reloadable` lets an admin tear the addon down and set it up again while the server runs (see
[Teardown](#teardown) and [Trident hotswapping](TRIDENT_HOTSWAPPING.md)).

Give the jar one `@Addon` class with an `@Addon.Setup` entrypoint:

```java
@Addon
public final class AquaGyms {

    public static final String ID = "aquagyms";
    public static final AtlantisConfigProxy.Impl CONFIG = AtlantisConfigProxy.of(AquaGyms.ID);

    private AquaGyms() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    @Addon.Setup
    static void setup() {
        ...
        new Events();
        ...
        AquaGyms.command = new AquaGymsCommand();
        AquaGyms.command.register();

        AtlantisPlaceholderProxy.register(AquaGyms.ID, AquaGyms.NAME, new BadgeCount(), ServerPlayer.class);
        ...
    }
}
```

- Do not add a check that Atlantis is installed. The `atlantis` range in `addon.json` does this.
- Log with `TridentLogger` (`info`, `warn`, `error`, `debug`, with `{}` placeholders). It puts `♆` and the `name` of
  the addon in front of each line: `TridentLogger.info("Loaded {} gyms", 12)` logs `♆ [AquaGyms] Loaded 12 gyms`. The
  name comes from the class that calls the logger, so a log helper of the addon works too. Do not put the name of the
  addon in the message.
- To show the version of the addon, read it at runtime:
  ```java
  Mods.modLoader().mods().stream().filter(mod -> mod.id().equals(ID)).map(ModInfo::version).findFirst().orElse("unknown");
  ```
- Do not use Lombok or Guava collection factories (see [§5](#5-java)).

**Where the addon file goes.** An addon file is the jar that the build makes. Its name ends with `.addon` or `.jar`; the
content is the same. A server owner puts it in `mods/`, next to Atlantis, or in `config/atlantis/trident/`. Trident
loads it from either folder, and works the same for both: remap on Fabric, mixins, commands, reload, watcher and update
check.

To get the `*.addon` file from the build, run `./gradlew addonFile`, or set this in `build.gradle.kts` so that
`./gradlew build` writes it too:

```kotlin
addon {
    addonFile = true
}
```

The plugin then writes `build/libs/<name>-<version>.addon` beside the jar, with the same bytes. Ship the `*.addon` file
to server owners. The jar stays the artifact of the build: publish the jar to Maven, because other addons and Gradle
resolve the jar. The Fabric × Cobblemon runs, the Arclight Fabric servers and the Arclight Fabric × Cobblemon client
load the jar. The other runs use neither file: they load the addon from its class and resource folders, so that
hotswap and the watcher of a server see each compile.

- **In `mods/`, use `<name>-<version>.addon`.** The loaders only read `*.jar` files in `mods/`, so a `*.addon` file is
  silent on every loader and with each Atlantis jar. It needs an `addon.json`, or Trident reports it and skips it.
- **A `*.jar` file in `mods/` works too,** but the loaders see it. It is an addon only if it has an `addon.json` and no
  loader metadata (`fabric.mod.json`, `META-INF/neoforge.mods.toml`, `META-INF/mods.toml` or `FMLModType` in the
  manifest). Do not give an addon loader metadata: the loader then loads its classes, and Trident does not. What each
  loader does with an addon `*.jar` file in `mods/`:
  - **NeoForge with the universal Atlantis jar:** FML skips the jar without a warning. Its log shows
    `Found addon file "<jar>" [locator: Atlantis addon locator]. Atlantis loads it.`
  - **NeoForge with `atlantis-neoforge`:** FML skips the jar, but warns: `Skipping jar. File <jar> is not a valid mod
    file` and `Mods loaded with 1 issues`. A client shows a warning screen.
  - **Fabric:** Fabric Loader skips the jar and logs one warning, `Found 1 non-fabric mod: - <jar>`. Fabric Loader has
    no way to turn this line off.
- **In `config/atlantis/trident/`,** the extension does not matter, because no loader reads that folder.

For one addon ID in more than one file, the file that comes first wins, and Trident logs a warning that names both
files: `config/atlantis/trident/` comes before `mods/`, and in one folder a `*.addon` file comes before a `*.jar` file.
Two files with the same ID in the same place, such as two `*.addon` files in `mods/`, both fail to load. Reload, hotswap
and the watcher follow the same rule.

The system property `-Datlantis.trident.mods=false` stops the search in `mods/`.

### Update checks

Atlantis tells server owners when a newer version of an addon exists. It reads a file in the format of NeoForge from the
`updates_url` of `addon.json`. Set the URL in `build.gradle.kts`, and `"updates_url": "${updatesUrl}"` in `addon.json`:

```kotlin
addon {
    updates {
        url = "https://example.com/updates/example.json"
        changelogFile = layout.projectDirectory.file("CHANGELOG.md")
    }
}
```

- `./gradlew generateUpdateJson` reads the file at the URL, adds this version, and writes the result to
  `build/addon/updates/<id>.json`. For the first version, when the URL gives 404, add `-PnewUpdateJson`.
- `./gradlew uploadUpdateJson` uploads the file over SFTP, with the Gradle properties `addon.updates.sftp.host`,
  `.port`, `.user`, `.password` and `.path`. Keep them in `~/.gradle/gradle.properties`, never in the project. If the
  host is another server than `waterdude.sftp.host`, set the user and the password too.
- If an upload is interrupted, run `uploadUpdateJson` again. It first runs `restoreUpdateJson`, which restores the file
  on the server.
- Both tasks take `-PdryRun` (read, but write nothing to the server) and `-Pforce` (replace a version that the file
  already has).
- `updates { }` also sets `homepage`, `changelog` (the text, before `changelogFile`), `recommended` (default: `true`
  for a version without `-`) and `minecraft` (default: the Minecraft version of the build).
- Without an `updates_url`, Atlantis does not check. Do not put a URL in `addon.json` that has no file: Atlantis logs a
  warning at each start.

### Client part

An addon can have a client part: code that runs only on a client with Atlantis and the addon, such as a HUD or a key
binding. Set `client` in `addon.json`:

| `client` | The addon |
|---|---|
| `none` (default) | has no client part. |
| `optional` | has a client part. A client without it can join. |
| `required` | has a client part, which each client must have. Atlantis does not check this at the join yet. |

`client_versions` gives the versions of the addon that a client may have, as a version range such as
`">=1.2.0 <2.0.0"`. The default is the version of the addon.

**Source sets.** Each addon has two source sets. `main` compiles against the classes of Minecraft that a server has.
`client` (`src/client/java` or `src/client/kotlin`) also sees the client classes of Minecraft and the classes of `main`.
The jar holds both, and the build lists the classes of `client` in `META-INF/atlantis/client-classes.txt`. A dedicated
server does not scan, define or bootstrap these classes. The build fails if:

- `client` is `none`, or not set, and the `client` source set has classes;
- the `client` source set has the `@Addon` class, an `@Addon.Setup`, `Teardown`, `Persist` or `Restore` method, a
  message record or a synced value. Put these in `main`;
- the `client` source set has more than one `@Addon.Client` method, or one that is not `static void` without
  parameters. In Kotlin, add `@JvmStatic` to it, in an `object` or in a companion object with any name;
- a class of `client` names a Fabric type (`net.fabricmc`) outside the annotation `@Environment(EnvType.CLIENT)`.
  NeoForge does not have these types, so the class would fail there with `NoClassDefFoundError`;
- a class of `main` names a type of `de.waterdu.atlantis.client`, such as `ClientMods`. A dedicated server never loads
  that package. Put this code in `client`. Trident also skips or refuses such an addon at runtime, on both sides;
- a class of `client` calls `get` or `set` of a synced value, or a class of `main` declares one that Atlantis cannot
  read (see [Synced values](#synced-values)).

These checks run with `clientClasses`, so a build of the client classes, the jar and each run fail at once.

**Client entry point.** Mark one method in the `client` source set with `@Addon.Client`:

```java
public final class ExampleClient {

    private ExampleClient() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    @Addon.Client
    static void client() {
        KeyBindings.register("open_menu", GLFW.GLFW_KEY_K)
                .onPress(payload -> ExampleClient.openMenu(payload.minecraft()));
        ClientMods.client().event(UClientEvent.RENDER_HUD).listen(payload -> {
            ExampleClient.drawHud(payload.graphics());
            return InteractionResult.PASS;
        });
    }
}
```

- Atlantis calls it once on a client, when the game starts, as the addon, after each `@Addon.Setup` method. It runs
  only if `client` is `optional` or `required`.
- On NeoForge it runs on a mod loading worker thread while other mods are constructed. On Fabric it runs on the main
  thread, in the constructor of `Minecraft`. Register key bindings and listeners there, and change no game state that
  is not thread-safe.
- `ClientMods.client()` throws `IllegalStateException` on a dedicated server and on a client before Atlantis' client
  setup, thus also in `@Addon.Setup`. `ClientMods` is in `de.waterdu.atlantis.client`, which a dedicated server never
  loads, so call it only from the `client` source set.

**Client events.** Listen with `ClientMods.client().event(UClientEvent.KEY).listen(...)`. The events behave as those of
[§10](#10-events), fire on the client main thread, and the teardown removes the listeners of the addon.

| Event | Key |
|---|---|
| Client tick | `UClientEvent.CLIENT_TICK_PRE`, `CLIENT_TICK_POST` (`minecraft()`), also without a level |
| HUD | `RENDER_HUD` (`graphics()`, `deltaTracker()`, `hidden()`) |
| Level | `RENDER_LEVEL_AFTER` (`camera()`, `deltaTracker()`, `modelView()`, `projection()`, `poseStack()`), before the hand |
| Screen | `SCREEN_OPEN` (cancellable; `current()`, `next()`, `setNext(screen)`) |
| Join and leave a server | `JOIN_SERVER`, `LEAVE_SERVER` (`connection()`, `player()`), also in single player |
| Resources | `RESOURCES_RELOADED` (`resourceManager()`), also at the first reload |

- On NeoForge, the ticks and screens of the loading screen do not fire.
- To change the screen that opens, call `setNext` or cancel. Do not call `Minecraft.setScreen` in a listener.
- `LEAVE_SERVER` fires once for each `JOIN_SERVER`. When the server sends the player back into the configuration,
  `LEAVE_SERVER` fires at its start, while the old level and player exist, and `JOIN_SERVER` fires at the next login.
  The server fires `LOG_OUT` and `LOG_IN` at the same points.

**Key bindings.** Register them in the `@Addon.Client` method with `KeyBindings.register(name, defaultKey)` or
`register(name, defaultKey, category)`. A registration at another time or on another thread throws
`IllegalStateException`, and so does one that the loader refuses.

- The name has only lowercase letters, digits and `_`, and starts with a letter (`[a-z][a-z0-9_]*`). The mapping is
  `key.<addon id>.<name>`, in the category `key.categories.<addon id>` if you give none. The Controls screen shows
  these translation keys as they are, because addons cannot give texts to the client yet.
- `onPress` runs once for each click, on the client main thread, at the end of the tick, after the listeners of
  `CLIENT_TICK_POST`. The key of the press event is `<addon id>:key/<name>` (`binding.event()`).
- The game keeps the key that the player sets in `options.txt`. If two mappings have the same key, Fabric gives a
  press to only one of them, and NeoForge to each of them.
- `binding.mapping()` is `null` on NeoForge in the `@Addon.Client` method, because NeoForge makes the mapping later.
  Use `onPress`.

**Restart.** A client part runs once, so on a client an addon whose `@Addon.Client` method ran cannot change until
the game restarts. A change of the `client` value always needs a restart. [Trident
hotswapping](TRIDENT_HOTSWAPPING.md#client-parts) lists each refused change.

**A client without the addon** sees only what the server part sends with vanilla packets.
`player.client().hasAddon(id)` is `false` for it, and a send to it returns `false`. A client part also runs when the
server does not have the addon: `Network.toServer` then returns `false`.

**Dev runs.** Each client run loads the addon, also with `client: "none"`, so its `@Addon.Setup` method runs in the
client too. A dev client loads the class and resource folders of `main` and `client`; the Fabric × Cobblemon and
Arclight Fabric × Cobblemon clients load the jar. A server run loads only `main`. Each client run also gets the
`addonRuntime` jars, so that the client loads the addons that the addon `depends` on. Client runs do not watch the
addon for changes, because of the restart rule. At the first IDE sync, the Fabric client runs move to the module
`<root>.addonRunClient`; a client run that you changed stays, and the sync logs its name.

### Dev runs

The addon plugin gives a server run and a client run for each selected cell. A cell is a server platform with one
integration:

| Platform | None | Pixelmon | Cobblemon | Vault |
|---|---|---|---|---|
| NeoForge | ✓ | ✓ | ✓ | refused |
| Fabric | ✓ | refused | ✓ | refused |
| Arclight NeoForge | ✓ | ✓ | ✓ | ✓ |
| Arclight Fabric | ✓ | refused | ✓ | ✓ |

Pixelmon has no Fabric build, and Vault is a Bukkit plugin, which only Arclight loads. Select the cells in
`settings.gradle.kts` with the settings plugin:

```kotlin
import de.waterdu.atlantis.addon.gradle.runs.Integration
import de.waterdu.atlantis.addon.gradle.runs.Platform

pluginManagement {
    repositories {
        maven("https://waterdu.de/maven") {
            content { includeGroupAndSubgroups("de.waterdu") }
        }
        maven("https://maven.fabricmc.net/")
        gradlePluginPortal()
    }
}

plugins {
    id("de.waterdu.atlantis.addon.settings") version "10.0.0"
}

addonRuns {
    cell(Platform.FABRIC, Integration.NONE)
    cell(Platform.NEOFORGE, Integration.COBBLEMON)
}
```

- `allCells()` selects each cell that can run. A refused cell stops the build at once and gives the reason. Without a
  selection, the addon gets Fabric × None.
- The settings plugin sets the version of the addon plugin. Apply `id("de.waterdu.atlantis.addon")` without a version
  in `build.gradle.kts`. Gradle refuses a version for a plugin that is already on the class path. This applies to each
  plugin that the addon plugin brings: `fabric-loom`, `net.neoforged.moddev` and `org.jetbrains.gradle.plugin.idea-ext`.
- The addon plugin brings ModDevGradle and idea-ext, also without the settings plugin, and Gradle gets them from the
  Gradle Plugin Portal. If `pluginManagement.repositories` lists repositories without it, add `gradlePluginPortal()`,
  as above.

**Tasks and IDE runs.**

- The run tasks are `runAddonServer<Cell>` and `runAddonClient<Cell>`, such as `runAddonServerNeoforgeCobblemon`.
  IntelliJ shows them after a Gradle sync as "Addon Server (NeoForge, Cobblemon)" and "Addon Client (NeoForge,
  Cobblemon)". `./gradlew tasks --group addon` lists them.
- An IntelliJ start of a server or client run prepares its cell first, as the Gradle task does.
- `./gradlew runServer` and `./gradlew runClient` fail and name the runs of a selected cell. The first IDE sync deletes
  the old run configurations in `.idea/runConfigurations` once: `Tine_Server.xml`, `Tine_Client.xml`,
  `Addon_Server.xml`, `Addon_Client.xml`, and those that earlier 10.0.0 builds wrote with a lowercase "addon", such
  as `addon_Server__Fabric__None_.xml`.
- When you remove a cell from the selection, the next IDE sync deletes the run configurations that the plugin and Loom
  wrote for it, if you did not change them. A run configuration that you changed in IntelliJ, or made yourself, stays.
  One thing always comes back: the Gradle step before launch that prepares the cell. The run needs it, so the sync adds
  it again if you delete it.
  The plugin keeps its record in `.gradle/addon-runs/`, so `clean` does not reset it.
- Before 10.0.0, the Fabric runs used `run/server` and `run/client`. To keep that world and its configs, move
  `run/server` to `run/fabric-none/server` and `run/client` to `run/fabric-none/client` before the first run.
- Each cell has its own game folders, `run/<cell>/server` and `run/<cell>/client`, such as `run/neoforge-cobblemon/`.
  Cells with the same client share its folder: Arclight NeoForge × Cobblemon uses `run/neoforge-cobblemon/client`, and
  the Vault cells use the client folder of their loader with no integration. If your `extraMods` differ between two such
  cells, do not prepare or start one while the client of the other runs: the prepare changes the shared `mods/`.
- `prepareAddonRun<Cell>` runs before each run. It writes `eula.txt`, the ports, offline mode and RCON in
  `server.properties`, the jars of the cell in `mods/` and `plugins/`, and the first-run keys in the client's
  `options.txt`, so that no accessibility screen stops the client. Your own lines in the two files stay. It removes only
  the jars that it put there.
- The prepare keeps `onboardAccessibility:false` in `options.txt` at each run. It sets `narrator:0`, `tutorialStep`,
  `skipMultiplayerWarning` and `joinedFirstServer` only if the file does not set them, so your own narrator setting
  stays.
- Only you can read and write `server.properties` (mode 0600), because it holds the RCON password.
- Each cell has its own ports, so two cells can run at the same time. The server port is `25600 + 10 × p + 2 × i`,
  where `p` is the platform (NeoForge 0, Fabric 1, Arclight NeoForge 2, Arclight Fabric 3) and `i` the integration
  (None 0, Pixelmon 1, Cobblemon 2, Vault 3). The RCON port is the server port plus 1. A client run joins the server of
  its own cell.
- The Gradle property `addon.runs.basePort` (default `25600`, from 1024 to 65498) moves all ports, for example so that
  two addon projects can run the same cell at the same time. Put it in the `gradle.properties` of one of them.
- The servers bind `127.0.0.1`, so only this computer can join them. The Gradle property `addon.runs.serverIp` sets
  another address. Empty (`addon.runs.serverIp=`), the servers bind all addresses, so that a second device on the
  network can join. The client runs then join `127.0.0.1`; with a set address, they join that address. Minecraft binds
  RCON to the same address, and the plugin cannot keep RCON on `127.0.0.1` while the server binds another one. Each
  device that reaches the server port then also reaches RCON, which only its generated password protects. Set the
  property only on a network that you trust.
- After you change `addon.runs.basePort` or `addon.runs.serverIp`, sync the IDE. The sync deletes each IntelliJ client
  run that Loom wrote and that joins the old address, so that Loom writes it again with the new one. A client run that
  you changed stays: the sync logs its name and the old address, so delete it and sync again, or change its program
  arguments.
- The NeoForge runs are in a hidden project, `:addon-runs-neoforge` in `.gradle/addon-runs/neoforge`. The settings
  plugin adds it only if a selected cell runs NeoForge, as server or as client. Its IntelliJ module is
  `<root>.addon-runs-neoforge.runs`. `build`, `jar`, `test` and `clean` of the addon do not set up NeoForge. The first
  NeoForge run does, in about a minute. The first IDE sync with such a cell sets up NeoForge too: it downloads
  NeoForge and Minecraft and can take several minutes.
- The NeoForge cells need the addon as the root project of its build: the hidden project runs the addon of the root
  project, and the build fails with a message if the root project does not apply the addon plugin. A `subprojects { }`
  or `allprojects { }` block in the root build script also reaches the hidden project. Leave it out by its path:
  ```kotlin
  subprojects {
      if (path != ":addon-runs-neoforge") {
          // ...
      }
  }
  ```
- `run/` holds the game folders, with the downloaded jars of the runs, such as Pixelmon, whose license does not allow
  others to share it. Keep `run/` out of git: put `run/` in `.gitignore`.

**How each run loads the addon.**

| Cells | Server | Addon |
|---|---|---|
| Fabric × None | Loom dev run, Mojang names | from the class and resource folders |
| Fabric × Cobblemon | Loom production run, intermediary names | as its jar |
| NeoForge | ModDevGradle run | from the folders |
| Arclight NeoForge | Arclight server | from the folders |
| Arclight Fabric | Arclight server | as its jar |

- Each server run but Fabric × None loads the universal Atlantis jar from `mods/`. The mods of the integration are in
  `mods/` of the server and the client: Pixelmon, or Cobblemon (with Kotlin for Forge on NeoForge). Fabric servers get
  Fabric API there too. Vault cells get Vault and EssentialsX in `plugins/`. EssentialsX logs errors about the
  unsupported server; Vault still finds its economy.
- Fabric × Cobblemon runs are Loom production runs, an API that Loom marks experimental. The addon loads as its jar, so
  the watcher does not see a compile, and `addonReload` builds the jar first. Mods on the run class path of the addon,
  such as `modLocalRuntime`, do not reach these runs: use `extraMods`. IntelliJ starts them as Gradle tasks, and a
  debugger probably does not attach to them.
- Arclight Fabric runs load the addon as its jar too: no watcher, and `addonReload` builds the jar first.
- On Arclight Fabric × Cobblemon, the prepare writes `config/fabric_loader_dependencies.json`. It overrides the Fabric
  Loader version that Cobblemon 1.8.3 needs (0.17.2), because Arclight has 0.16.14. Cobblemon and its Showdown start;
  no battle was tested.
- Pixelmon (401 MB), the Arclight jars, Vault and EssentialsX download once into
  `~/.gradle/caches/atlantis/addon-runs/`. The Gradle property `addon.pixelmon.jar` names a local Pixelmon jar to use
  instead, and `addon.arclight.jar` a local Arclight server jar, for example when GitHub does not answer. Both paths are
  relative to the root project. `addon.arclight.jar` applies to each Arclight cell, and the jars for NeoForge and Fabric
  differ, so run only the cells of its loader while it is set. `addon.vault.jar` and `addon.essentialsx.jar` do the same
  for the two plugins. `addon.arclightRelease` and `addon.arclightBuild` select another release.
- Atlantis pins the SHA-256 of these files for its default versions. The prepare checks each download and each file in the
  cache, and downloads a wrong file once more. If it is wrong again, the prepare fails and names both hashes. A local
  file, or a file whose version you set with a Gradle property, is not checked, and the log says so.
- The runs set no heap limit, so each JVM gets the default of the JVM, a quarter of the memory. Pixelmon can need more,
  for example on a computer with 8 GB. Set it in `build.gradle.kts`:
  ```kotlin
  allprojects {
      tasks.withType<JavaExec>().matching { it.name.startsWith("runAddonServer") }.configureEach {
          maxHeapSize = "4G"
      }
  }

  tasks.withType<net.fabricmc.loom.task.prod.ServerProductionRunTask>().configureEach {
      jvmArgs.add("-Xmx4G")
  }

  project(":addon-runs-neoforge") {
      pluginManager.withPlugin("net.neoforged.moddev") {
          extensions.getByType<net.neoforged.moddevgradle.dsl.NeoForgeExtension>().runs.configureEach {
              jvmArgument("-Xmx4G")
          }
      }
  }
  ```
  - The first block sets the Gradle task of each server run but Fabric × Cobblemon. The second sets Fabric × Cobblemon.
  - The third block needs a selected cell that runs NeoForge. It puts `-Xmx4G` in the NeoForge runs, server and
    client, for their Gradle tasks and their IntelliJ runs. ModDevGradle makes these IntelliJ runs again at each sync,
    so a change to their VM options in IntelliJ lasts only until the next sync.
  - The IntelliJ runs that Loom writes (Fabric × None, and the clients of Arclight Fabric × None and × Vault) keep a
    change to their VM options, such as `-Xmx4G`: Loom does not write over a run configuration that exists. The IntelliJ
    runs that start a Gradle task use the settings of that task.
- Stop a server with `./gradlew addonStop`. It saves the worlds (see
  [Trident hotswapping](TRIDENT_HOTSWAPPING.md#8-development-with-the-addon-plugin)). `./gradlew addonStop --all`
  stops each running server of the addon, also of a cell that is no longer selected. If a server refuses the login, such
  as the server of another project on the same port, the task stops the others and then fails. If you cancel a Gradle run,
  Gradle ends the game JVM, and a Fabric server does not save.

**Mods and addons that you add.**

- `extraMods` installs a mod in the server and client `mods/` of each cell that its filter selects. `extraPlugins`
  installs a Bukkit plugin in the `plugins/` of the Arclight servers that its filter selects. Each takes a dependency
  notation or a `File`. A string is always a dependency notation, `group:name:version`, so pass a local jar as a
  `File`; the build fails at once for a string that looks like a path:
  ```kotlin
  addonRuns {
      extraMods({ it.platform.loader == Platform.FABRIC }, "com.example:my-mod:1.0.0")
      extraPlugins({ it.platform.isArclight }, file("libs/MyPlugin.jar"))
  }
  ```
- A cell does not install an extra mod whose module it installs itself, such as Cobblemon in a Cobblemon cell, and the
  build logs a warning that names the Gradle property that sets the version of that module, such as
  `addon.cobblemon`. It does not see a mod that is there only as a dependency of another one, so do not add such a mod: it
  would load twice.
- On Fabric × None, the server and the client are separate: an extra mod that the addon has only on `modClient…`
  goes into the `mods/` of the server.
- On Fabric × None, a mod on the run class path of the addon (`modLocalRuntime`) reaches the runs as before, and the
  plugin does not install that module again. Use the Fabric × Cobblemon cell for Cobblemon: on the Loom dev runtime,
  Cobblemon needs the Kotlin plugin, its transitive dependencies and an icu4j 71.1 pin in the build of the addon.
- Put the jars of the addons that this addon `depends` on in the `addonRuntime` configuration. Each server run and
  each client run gets them in `config/atlantis/trident/`:
  ```kotlin
  dependencies {
      addonRuntime(files("libs/other-addon-1.0.0.jar"))
  }
  ```
- The Gradle properties `addon.neoforge`, `addon.pixelmon`, `addon.cobblemon`, `addon.kotlinForForge`,
  `addon.arclightRelease`, `addon.arclightBuild`, `addon.vault` and `addon.essentialsx` change the versions of the runs.
- After a new local publish of the same Atlantis version, delete `.gradle/loom-cache/remapped_mods/remapped/de/waterdu`
  and build with `--refresh-dependencies`, so that Loom remaps Atlantis again.

## 3. Lifecycle

| When | Use |
|---|---|
| Set-up of the addon | `@Addon.Setup`. It runs while mods are constructed, after `Mods` is ready. |
| Set-up of the client part | `@Addon.Client`, on a client only (see [Client part](#client-part)) |
| Set-up that needs other mods | `UEvent.SERVER_STARTING`. On NeoForge it fires before the server object exists, so `server()` is `null`. |
| Work that needs the configs | `CONFIG.loaded().thenAccept(...)` (see [§4](#loading-and-reloading)) |
| Stop | `UEvent.SERVER_STOPPING` and `UEvent.SERVER_STOPPED` |
| Commands | `new MyCommand().register()` for an `AddonCommand`, or `CommandRegistry.register(dispatcher -> ...)`, from the setup method |

**Configs load after commands are first built.** Commands register while the server is constructed, before
`onServerStarting` loads the configs. Do not call `CONFIG.get(...)` while commands register, because it forces an
early read. Use `CONFIG.orElse(Settings.class, new Settings())`, and register again after the configs load.
`AddonCommand` does this (see [§9](#9-commands)).

### Teardown

`/atlantis trident reinit` (and `reload`, `unload`) tears an addon down and sets it up again in the same server.
Atlantis closes the pages of the addon and calls its `@Addon.Teardown` method. Then it undoes what the addon registered:
listeners, commands, configs, placeholders, permission nodes, lang texts and chat prompts. So the listeners of the addon
still get events while the teardown method runs. The state that the addon keeps itself must go too:

- **Make state in the setup method, not in static initializers.** A static initializer runs once per class, so a reinit
  keeps the old object. Keep the state in static fields that are not `final`, set them in the setup method, and clear
  them in the Teardown.
- **Let Atlantis own threads.** `AddonContext.of(ID).executor("AquaGyms-PokePaste", 1)` gives a thread pool that stops
  on teardown. When a server stopped, its tasks end too. On a client the pool stays usable for the next world, so make it
  once, in the setup method.
  `scheduler()` gives tasks that are cancelled on teardown, `thread(...)` a
  thread that is interrupted, and `onTeardown(action)` any other cleanup.
- **Clear static maps and queues in the teardown method.** To keep data across a reload, use `@Addon.Persist` and
  `@Addon.Restore`.
- **End what the addon runs.** After the teardown, no listener of the addon sees the battles and other flows that it
  started, so nothing teleports the players back, removes an NPC or gives a fee back. In the teardown method, end the
  battles of the addon, and stop each flow that holds a fee or a reservation, with a refund.
- **The teardown method does not run when the server stops.** Do the stop work in a `SERVER_STOPPING` listener (see
  [Battles](#battles) for battles). A stop ends the process only on a dedicated server. In single player, the game goes
  on and the next world uses the same setup, because the setup method runs once: clear the state of a world in a
  `SERVER_STOPPED` listener, and make it in a `SERVER_STARTING` listener.

```java
@Addon.Setup
static void setup() {
    Pokepaste.start();
    new Events();
    var queue = new Queue();
    AquaGyms.queue = queue;
    AquaGyms.battleWatcher = new BattleWatcher();
    ...
}

@Addon.Teardown
static void teardown() {
    var watcher = AquaGyms.battleWatcher;
    if (watcher != null) {
        AquaGyms.teardownStep("end the gym battles", watcher::endAll);
    }

    var queue = AquaGyms.queue;
    if (queue != null) {
        AquaGyms.teardownStep("stop the battle starts and clear the queue", queue::clear);
    }

    AquaGyms.teardownStep("forget the gym battles", GymBattles::clear);
    AquaGyms.teardownStep("stop the PokePaste client", Pokepaste::stop);
    ...
}
```

`BattleWatcher.endAll()` calls `Mods.pokemon().endBattles(battle -> GymBattles.isActive(battle.id()),
BattleEndReason.SERVER_STOP)`. The end event of each battle reaches AquaGyms' listener, which gives the fee back and
teleports the players back. `Queue.clear()` stops each battle start in the same way. `teardownStep` logs an error of
one step, so that the next steps still run.

### Threads

| Code | Runs on |
|---|---|
| Listeners, commands, `PlayerData.onLogin`, `.sync()` click handlers, the callbacks of chat prompts | the server thread |
| Page builds (`addButtons`), click handlers without `.sync()`, clicks outside the screen | the Atlantis thread pool |
| The callbacks of a future, such as a future of the economy | the thread that completes the future, unless you give an executor |

- **A page build only reads.** It runs on the pool, and again at each refresh. It does not change or save data.
- **Data that the pool reads and the server thread changes is in a concurrent collection,** such as
  `CopyOnWriteArrayList`. Else a page that lists it can throw `ConcurrentModificationException`.
- **Do not block the server thread.** Do not download or read files on it, and do not wait for a future with
  `join()`, `get()` or `CONFIG.now(...)`. Do the work on `AddonContext.of(ID).scheduler()` or an executor, with a time
  limit and a size limit, and continue on `serverExecutor()`. AquaGyms' `Pokepaste` reads a team from the web so:

  ```java
  public static CompletableFuture<@Nullable List<PokemonData>> read(String rawUrl) {
      return Pokepaste.download(rawUrl)
              .thenApplyAsync(text -> text == null ? null : Pokepaste.sets(rawUrl, text), AddonContext.of(AquaGyms.ID).serverExecutor());
  }
  ```

  `download` sends the request with Java's `HttpClient`, which runs on a pool from `AddonContext.executor`. It sets a
  connect and a response time limit of 10 seconds, stops after 30 seconds, and reads at most 1 MB.
- **The data of an online player can be missing.** `CONFIG.loadedData(Player.class, uuid)` gives `null` until the
  data is in memory. Handle `null`: tell the player that the data loads, and close the page or skip the tick.
- **A schedule that must last through a restart stores the wall-clock time.** A tick counter starts at 0 again at
  each restart, so a weekly payout never comes on a server that restarts each day. AquaGyms keeps the time of the
  last payout of leader rewards in a file of its own, `payouts.json`, and compares it with the clock each minute. Keep
  such state out of the settings, so that a reload or a save of the settings does not reset it.

## 4. Configs and data

Mark each config class with `@FileBackedObject(mod = ..., path = ...)`. Get configs through the proxy of the addon:

| Call | Gives |
|---|---|
| `CONFIG.get(Settings.class)` | the configuration |
| `CONFIG.get(Player.class, key)` | a `CompletableFuture` of the data for a UUID, a name or a player |
| `CONFIG.now(Player.class, key)` | the data, and blocks until it is read |
| `CONFIG.loadedData(Player.class, uuid)` | the data in memory, without a read, or `null`. Use it for online players, not `get(...).getNow(null)`. |
| `CONFIG.all(Gym.class)` | all data in memory |
| `CONFIG.byIdentifier(Gym.class, "rock")` | the data in memory whose `identifier()` is `rock`, or `null` |
| `CONFIG.orElse(Settings.class, fallback)` | the configuration, or the fallback if the configs are not ready |

- `PlayerData.onLogin(player)` runs on the server thread after the data of the player is in memory, for every
  storage. With database storage this is a later task than `LOG_IN`, so put work that needs the data of a joining
  player in `onLogin`, not in a `LOG_IN` listener. New data that code puts before that gives way to the stored data.
- **New data never replaces stored data that the server did not read.** `put` and `save` of a new object for a UUID only
  add it. If a file or a row exists that this server did not read, the save is refused, and the log names the data once.
  This also applies to a player who left, after the data left the memory. Read the data first, with
  `CONFIG.get(Player.class, uuid)`, and make new data only if it gives `null`. `CONFIG.loadedData(...)` does not read.
  To replace stored data, delete it first with `CONFIG.remove(...)`. Data in files that is not player data must be in
  memory for that, so reload it first. Put new data in memory before you save it: without a `put`, only the object that
  made the file or the row can save again.
- A `LOG_OUT` listener can change the data of the player: the data is in memory, after `PlayerData.onLogout(player)`,
  and the change is in the write of the logout.
- A save in a `SERVER_STOPPING` or `SERVER_STOPPED` listener, also of a whole type (`CONFIG.save(Gym.class)`), is written
  before the storages close, within the `shutdown_save_timeout` setting. Prefer `SERVER_STOPPING`.
- Data classes override `uuid()` and `identifier()`. Player data overrides `NamedData.name()`: the default returns the
  UUID.
- With database storage, a data class can change after its table exists. When the table opens, Atlantis adds the
  columns of new fields, lets a column hold `NULL` when its field has `notNull = false`, lets a column that no field
  uses hold `NULL` (it keeps the column and its data), and drops a unique index whose field no longer has
  `uniqueKey`. It logs each change. It does not change the type of a column or drop a column. Rows that exist read a
  new field as its default value. In a column with `notNull = false` and `uniqueKey`, they read `null`.
- Several servers can share a database, but Atlantis does not move the data of a player who changes servers through a proxy.
  The new server can read the data before the old one saved it at the logout. Its next save then replaces what the player did
  on the old server since the last save there. Do not keep one inventory, balance or progress for several servers in this data.
- If a server reads that a UUID has no data, and another server on the same database then stores data for that UUID, the
  next save of new data on the first server replaces it.
- A save to a database never changes the row of another UUID. If another row already has the value of a `uniqueKey`
  column, the save fails and is logged. Do not set `uniqueKey` on the name of player data: Atlantis ignores it, because
  a player can take the old name of another player. `CONFIG.get(Player.class, name)` finds the player in the name cache
  of the server. `CONFIG.config(Player.class).readNamedData(name)` does this too, and for a name that the cache does not
  know it gives the stored data with the name and the lowest UUID, in files and in a database. The case of the name does
  not matter, unless the database has a case-sensitive collation. The cache learns a name when a player joins the
  server, and from stored data only a name and a player that it does not know: if several servers share a database, a
  server that the new owner of a name never joined can still find the old owner. Atlantis adds a plain index on the name
  to each player table, if the type of the column allows it (`VARCHAR`, not the default `JSON`).
- For the Atlantis record of a player, use `AtlantisData.get(uuid)`. For the head of a player, use
  `AtlantisData.headItem(uuid)`.
- The economy is optional and asynchronous. `Mods.economy()` throws if there is no economy (for example, Cobblemon
  without Impactor). Check `Mods.isDelegatePresent(EconomyDelegate.class)` first. `withdraw`, `deposit` and `balance`
  return futures. Finish the work in `Concurrency.sync(...)`. A future of the economy can fail: handle the failure
  (`handle(...)`), else the work after it never runs. AquaGyms' `helper/EconomyHelper` does this, and makes fees free
  when there is no economy.
- A page cannot wait for a balance. It asks once, at its first build, keeps the answer, and uses it at each refresh
  (AquaGyms' `ui/players/PageBalance`). A new page asks again. The real check occurs when the money is taken.

### Loading and reloading

Do not keep a loading flag of your own. The proxy tracks each load of the configs of the addon: the reads at server
start, and each reload.

| Call | Gives |
|---|---|
| `CONFIG.loaded()` | a `CompletableFuture<Boolean>` of the newest load. It completes on the server thread when the reads are done, with `false` if a file failed to read or the data of a config is [not available](#a-storage-that-the-settings-choose). |
| `CONFIG.isLoading()` | `true` before the first load starts, and while a load is in progress. Then data can be missing for a moment. |
| `CONFIG.reload(Gym.class, EliteFour.class)` | reads the configs again as one load, and gives its future. With no classes, it reads all configs except player data, and first the lang file of the addon; if the lang file fails to read, the load fails. With classes, it does not read the lang file: also call `LangRegistry.reload(Strings.MOD)`, and if it gives `false`, report a failure. |
| `CONFIG.config(Gym.class).readFailures()` | the files (and database rows, as `<table>/<uuid>`) that failed to read in the last full read and in later reads of one instance, such as the file of a player at login, with the error of each |
| `CONFIG.readFailures()` | the same, for all configs of the addon, and `lang.toml` if the last read of the lang file failed |

```java
var tidied = AquaGyms.CONFIG.loaded().thenAccept(success -> {
    if (!queue.isCleared()) {
        FileHelper.tidyGyms();
        FileHelper.logReadFailures();
    }
});
```

AquaGyms' Setup does this. The check of `queue.isCleared()` skips a load that completes after a teardown, so that the
tidy of a torn-down addon does not change the files of the next setup.

- **Repair after each load, on the server thread.** `UEvent.READ_CONFIG` fires after each read of a file, on the
  thread that read it, while the server thread can use the same objects. Repair the configs in `loaded()`, as
  `FileHelper.tidyGyms()` does. Use `READ_CONFIG` only for the one object that it gives, such as the data of one
  player.

- **A file that fails to read stays as it is.** Atlantis never renames, moves or replaces it. It logs the file and the
  error once for each read, lists it in `readFailures()` (so the reload of an `AddonCommand` reports it, and
  `/atlantis reload` reports the files of Atlantis), and refuses every save of it, with a log line, until a read of it is successful or a person removes it.
  Only data in memory that was read or stored before, such as that of an online player, still saves, and its next save
  replaces the file.
  A database row with a column that does not decode is kept the same way. For a read of one instance, such as the
  data of a player:
  - `CONFIG.get(Player.class, uuid)` completes with a `ReadFailureException` (`path()` names the file), not with
    `null`. A failed database query completes with its `SQLException`. `CONFIG.now(...)` gives `null`.
  - At login, the player gets no data of that config until the next login, and Atlantis logs one line.
    `CONFIG.loadedData(Player.class, uuid)` gives `null`, as it can for any player whose data is not in memory yet,
    so code that handles `null` there needs nothing new. Do not make new data for the player after a failed read,
    also not after a failed database query: if the player has stored data, the save of it is refused anyway, and the
    progress of that session is lost. After a failed query, the next login of the player drops the new data and uses the
    stored data again.
  - A reload of data in a database whose query fails changes nothing. The objects in memory stay and save as before.
  - A stale copy of an instance, such as the old file after a rename, goes to `config/atlantis/bin/`.
- **A start writes only what changed.** After the reads at server start, Atlantis writes each file whose bytes would
  change: a file that lacks a new field, or that is not in the form that Atlantis writes (other white space, key
  order or line ends), is written once in that form. A file that is up to date is not written and keeps its
  modification time, and a file that failed to read is never written. Database storage writes no row at start. So do
  not save your configs yourself at start; save after a change.
- **A lookup that gives nothing is not a delete.** A file can have failed to read, and data is missing for a moment
  while it loads. Do not remove a reference, a role or a reward because its target is missing, and while
  `CONFIG.isLoading()`, do not remove an entity whose data you cannot find. Only the action that deletes a thing
  removes the references to it (see [Adds and deletes](#adds-and-deletes)), and not while `readFailures()` is not
  empty.
- **A reload makes new objects.** Code that holds data across ticks or calls, such as a running battle, a queue entry
  or a download, keeps the ID of the data, not the object. It finds the object again when it needs it, and ends its
  work with a message if the object is gone. A change to an old object is lost, and a save of it writes old data over
  the file.
  - Data in files or in a database stays in memory until the reload has read all of it. Then the reload replaces the
    objects on the server thread, but not those of online players, those with a save that waits or runs, and those that
    were put or saved during the reload. Do not edit the database while a server uses it. To edit the file of a player,
    do it while the player is offline, then reload.
- `CONFIG.enqueue(...)` runs when the configs register, which is before their reads complete. Use `loaded()` for work
  that needs the data.

### A storage that the settings choose

Player data can live in files or in a database that the settings of the addon choose:
`@FileBackedObject(mod = ID, path = "players", providerClass = Settings.class, providerMethod = "playerStorage")`.
Atlantis reads `Settings` first and calls `playerStorage(String modId)` (or `playerStorage()`). It never moves the data
to another storage without the admin, because the next start would read it from the other place:

| Case | Storage |
|---|---|
| No settings file yet, as on a new server | the choice of the defaults, such as files |
| The settings file fails to read | none: the data is not available |
| The method throws or gives `null` | none: the data is not available |
| The storage does not open, for example because the database cannot be reached or its table cannot be made | none: the data is not available |
| The method does not exist, or does not give a `Storage` | files, with an error (a fault of the code) |

While the data is not available, Atlantis logs why, reads and writes nothing, and gives a joining player no data:
`CONFIG.loadedData(Player.class, uuid)` stays `null`, so handle `null` as for data that loads. The admin fixes the cause
and restarts the server, or runs `/atlantis trident reinit <id>`. Atlantis also gives a player no new data when the
read of the data fails, so that default data never replaces the stored data.

### How Gson reads and writes data

Atlantis reads and writes configs and data with Gson, with `FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES`:

- The key in the file comes from the name of the field: `allowedDifficultyIds` is `allowed_difficulty_ids`. When you
  rename a field, the key changes, and Gson reads the field as missing from old files. If old files must load, add
  `@SerializedName(value = ..., alternate = ...)` or a migration.
- Gson makes an object with the constructor without parameters, then sets the fields that the file has. A class with
  another constructor needs `public Category() {}`, or the field defaults are not set.
- Gson writes the fields of superclasses too. It does not write `transient` fields. Make back references `transient`,
  such as the `venue` of a `GymData`. The object that holds the data sets them after each load and each copy:
  AquaGyms' `FileHelper.tidyGyms()` calls `Facility.attachData()` for each gym and Elite Four. Do not find the holder
  with a search of `CONFIG.all(...)` when you need it, because the search fails for a holder that left the configs.
- Gson makes the type that a field declares. Declare a collection that threads share with its concrete type, such as
  `CopyOnWriteArrayList<Leader> leaders`, so that the collection from the file is concurrent too.
- Gson 2.10.1 (in Minecraft 1.21.1) reads and writes records. For a missing component, Gson gives `null` or `0`. Set
  defaults in the compact constructor: `ability = ability == null ? "" : ability;`.
- An enum key in a map is written as its name: `Map<Menu, MenuLayout>` is `{"MAIN_MENU": {...}}`.

### Lang files

The texts of an addon are in one TOML file, `src/main/resources/META-INF/atlantis/lang.toml`. The build generates a
class from it, with one `LangEntry` constant for each text and one nested class for each group. The class is
`Strings`, in the package that the `group` of the project names. To change this, set
`addon { lang { packageName = ...; className = ... } }`.
Another mod applies the `de.waterdu.atlantis.lang` plugin and sets `atlantisLang { modId, packageName, className }`.
The artifact of the plugin also brings ModDevGradle and idea-ext from the Gradle Plugin Portal: if the
`pluginManagement.repositories` of the mod list repositories without it, add `gradlePluginPortal()`.
`modId` must be the mod ID that the loader gives the mod: if it is different, the entries give their defaults and
Atlantis ignores `config/<id>/lang.toml`, with no error.

```toml
not_a_player = "Only players can use this command!"

[prefixes]
prefix = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<gray> "
success = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<green> "
warning = "<black>[<gradient:#55FFFF:#00AAAA>AquaGyms</gradient><black>]<red> "

[gym]
doesnt_exist = "%facility% Gym does not exist!"

[time]
day = { message = "%count% day", plural = "s" }
```

The path of a text is its keys joined with `.`, such as `gym.doesnt_exist`. Its constant is
`Strings.Gym.DoesntExist`.

Group the texts by the page, command or feature that uses them, and do not repeat the name of the group in the keys:
the buttons of the players page are `page.previous` and `page.next` (`Strings.Page.Previous`), not `previous_page` and
`next_page` at the top level. Put a group inside another for a part of a page or a sub-command, such as
`[gym.editor]`. Keep a text at the top level only if many places use it, such as `not_a_player`.

The build fails on each of these errors:

- **`[prefixes]` is missing**, or does not hold exactly the three strings `prefix`, `success` and `warning`.
- **A key** does not match `[a-z][a-z0-9_]*`.
- **A value** is not a text or a group. A text is a string, or a table with a string `message` and optional strings
  `article` and `plural`. Any other table is a group. So a group cannot hold the keys `message`, `article` and
  `plural`. A group holds at least one text or group, and groups nest, such as `[menu.buttons]`. Texts at the top
  level come before the first table, as TOML requires.
- **A name clashes.** The generated name is the key in PascalCase: `doesnt_exist` is `DoesntExist`. Two keys of one
  group must give names that differ in more than case. A name cannot be the name of a group that holds it, the name of
  the class, `MOD` or `PREFIXES`. So `gym.gym` is refused.
- **A placeholder has no name**, such as `%1` or `%p` (see [Text](#7-text)). A legacy code, such as `&c`, gives a
  warning.

A string can be of any TOML kind. A multi-line string (`"""..."""`) gives a text with line breaks.

Each entry has four methods. Each takes `Placeholder.Value...` and gives a new `Text`:

| Method | Gives | Use it for |
|---|---|---|
| `format(values...)` | the text | buttons, lore, page titles, hover texts, and texts that go into other texts |
| `prefixed(values...)` | `prefixes.prefix`, then the text | information messages |
| `success(values...)` | `prefixes.success`, then the text | positive results |
| `warning(values...)` | `prefixes.warning`, then the text | errors and refusals |

- The values do not fill the prefix.
- The prefix sets the color of a message. Do not start the text with a color, such as `<red>`, for that.
- `article()` gives a form with the article in front of the text. `plural(count)` gives a form with the plural after
  the text when `count` is not 1, and `plural(boolean)` when the value is `true`. A form has the same four methods, and
  the two calls chain: `Strings.Shop.Item.article().plural(count).format(Placeholders.COUNT.with(count))`.
- An entry is a value. Code can pick an entry and pass it on, such as one entry for each kind of venue.
- Before Atlantis reads the lang file, and in unit tests, an entry gives its default.
- `placeholders()` gives the names of the placeholders of the default text. A test that checks one text uses it.

Owners change the texts in `config/<id>/lang.toml`. Atlantis writes that file each time that it loads the texts, with
every text, a `Placeholders:` comment above each text that has placeholders, and a `Default:` comment above each text
that the owner changed. This comment is the default as a TOML value, with its article and plural, so the owner can copy
it. A text that the owner did not change gets the new default after an update.

A hotswap or a reload that adds or removes a text is refused: restart the server. A changed default applies at once
(see [Trident hotswapping](TRIDENT_HOTSWAPPING.md)). A change of the order of the texts also changes the order of the
fields of the generated class, so AddonDiff refuses it on a JVM without enhanced redefinition.

To convert the lang classes of an old addon, follow
[Lang classes to lang files](PORTING_TO_ADDON.md#lang-classes-to-lang-files) in the porting guide, or ask Claude Code
to use the `convert-lang-class` skill.

### Fields that editors set by name

Editor pages set a config field by its name, through a `Binding` of the editor kit (see [Editors](#editors)).
`Binding.target(object, save).field(name)` finds the field when the page builds, also in a superclass, and makes it
accessible. So the field can be private. Do not make it `final` or `static`: the binding refuses these fields. The
name is the name of the Java field, such as `checkIntervalTicks`, not the key in the file.

`ReflectionUtils.field(type, name)` is the lookup that the binding uses. `ReflectionUtils.declaredField` finds only the
fields that the class itself declares, and does not make them accessible.

### The shape of the data

Keep the data that an addon writes to files small and direct:

- **Store objects, not text that the code parses.** AquaGyms keeps a list of `Badge` records in the player data, not
  strings that hold the values with `\n` between them.
- **Refer to other data by a stable ID.** Do not refer to it by the index in a list, which changes when the list
  changes, or by its display name, which changes when an admin renames it.
  - A thing that an admin defines and names, such as a category, a difficulty, a gym or a kit, has a `String` ID that
    the admin chooses. Use only lower case letters, digits and `_`. Set the ID when the thing is made, and do not
    change it when the thing is renamed. Each ID is unique in its kind. Use the ID in files, in commands, and as the
    file name of a `Data` instance (`identifier()`).
  - An ID that is a file name is short (AquaGyms allows 32 characters), and is not a name that Windows keeps for
    devices: `con`, `prn`, `aux`, `nul`, `com1` to `com9`, `lpt1` to `lpt9`. AquaGyms' `helper/Ids` makes an ID from
    a name, and `fire_2` when `fire` is taken.
  - A thing that the code makes, such as a player or a record made at run time, has a UUID.
  - Atlantis `Data` needs `uuid()` as its key. That UUID stays in the file, but other data does not refer to it.
  - To give a `Data` class an ID that the admin chooses, keep the ID in a field and return it from `identifier()`.
    Find an instance with `CONFIG.byIdentifier(Gym.class, id)`, not with a loop over `CONFIG.all(...)`. Before you
    make an instance, make sure that `byIdentifier` gives `null` for its ID: tell the admin that the ID is taken, or
    make a free ID. AquaGyms' `Facility` and `Gyms`:
    ```java
    @Override
    public String identifier() {
        return Ids.isValid(this.id) ? this.id : this.uuid().toString();
    }

    private static <T extends Facility> @Nullable T withId(Class<T> type, @Nullable String id) {
        if (id == null) {
            return null;
        }

        var facility = AquaGyms.CONFIG.byIdentifier(type, id);
        return facility != null && id.equals(facility.id()) ? facility : null;
    }
    ```
    Two instances with different UUIDs cannot use one file. If a second instance gets the ID of another, Atlantis
    logs an error, keeps the file of the first instance, and does not save the second instance until its ID is free.
    If an ID changes, the next save moves the instance to its new file and removes the old file.
  - **Repair IDs after each load.** A file that an admin wrote by hand can have no ID, an ID that is not valid, or
    the ID of another instance. When the load completes (see [Loading and reloading](#loading-and-reloading)), give
    each of these a free ID from its name, log it, and save. Until then, AquaGyms' `identifier()` above gives the
    UUID.
- **Put fields that come in pairs into one class.** AquaGyms' `GymData` has one `Versus` object for player leaders and
  one for NPC leaders. Each holds the rules, the commands and the `BattleStats`. `versus(npc)` replaces each
  `npc ? a : b`.
- **Put fields that two classes share into a superclass.** AquaGyms' `Gym` and `EliteFour` extend `Facility`, which
  holds the ID, the name, the category, the allowed difficulties, the NPC flags and the warp.
- **Group settings into small sections,** one class for each concern, with field defaults and a constructor without
  parameters. AquaGyms' `Settings` holds `QueueSettings`, `GymBattleSettings`, `ChampionSettings` and others, and a
  reader calls `Config.settings().queue().teleportDelay()`. A file without a section, or a section without a key, then
  gets the defaults. The getter of a section gives a new default section when the file sets it to `null`.
- **Put the unit in the name of a field that holds a time:** `checkIntervalTicks`, `teleportDelayMillis`,
  `demoteAfterHours`. The getter is the one place that converts: `teleportDelay()` gives milliseconds.
- **Keep what must outlast its source.** When stored data points at a thing that an admin can delete, also store a
  copy of what you show of the thing. An AquaGyms `Badge` holds a `BadgeSnapshot`: the names, the item and the colors
  of the gym when the badge was given. A badge of a deleted gym still shows. Refresh the copy from the live data at
  set times, such as a login, not in a getter, and save only when it changed.
- **Use a map with enum keys for a set of similar things,** not one field for each and a `switch` on a number.
  AquaGyms' `Menus` config holds a `MenuLayout` for each constant of its `Menu` enum (the rows, the slots of the list,
  a map from `MenuButton` to slot, and the decorations), and a `ButtonStyle` (item and colour) for each constant of its
  `MenuButton` enum. The defaults are in the enum constants, and `fillMissing()` adds the entries that a file does not
  have after each read. A new menu or button is then one enum constant, and old files still load.
- **Remove fields that no code reads,** and fields that only convert old data after the old data is gone.

### Changes and saves

- **A getter and a constructor only read.** They do not remove, change or save stored data, also not to tidy it. A
  page calls a getter for each button, and data can be missing while it loads or because its file does not read, so a
  getter that tidies deletes data that comes back later. A getter can give a default for a value that a file sets to
  `null`. AquaGyms' `Cooldown.remaining(player)` only reads; `Cooldown.start(player)` removes the cooldowns that ended.
- **Each data object has one save path.** Call it once for each change, after all the fields of the change, not once
  for each field, button or tick. A change that is not saved is lost at the next reload, and a save for each button
  writes the whole file again and again. AquaGyms' gym data saves the gym or Elite Four that holds it:

  ```java
  public void changed() {
      var venue = this.venue();
      if (venue != null) {
          venue.save();
      }
  }
  ```

### Adds and deletes

A thing that other data refers to, such as a category, a difficulty or a gym, needs rules for its add and its delete:

- **An add makes what depends on it.** When an admin allows a difficulty for a gym, the gym gets its data for that
  difficulty in the same action. Do the same step after each load. AquaGyms' `Facility.ensureData()` does both.
- **Hide data, do not delete it.** To hide data, such as the data of a difficulty that a gym no longer allows, leave
  it out where you show it, and keep it stored. Only the delete of the thing that owns the data removes it.
- **A delete is refused while the thing is in use, and says why.** In use means that a battle runs there, a battle
  start or a reservation holds it, or another thing needs it, such as a gym whose only allowed difficulty it is. Name
  what uses it.
- **A delete cleans up what refers to it, in the same action.** Remove each leader through the one remove path, so
  that the events fire and the player data changes. Remove the NPC, end the queue entries and challenges with a
  message and a refund, and remove the references in other data. AquaGyms' `Gyms.release(data)` does this before the
  removal, and `Gyms.dropMissingReferences()` after it.
- **Keep what players own.** A reward stays when its source is deleted, and shows from its copy (see
  [The shape of the data](#the-shape-of-the-data)). AquaGyms shows a badge of a deleted gym with the lang text
  `vintageBadge`, `"<gray>Vintage %badge%"`.
- **Continue after the removal completes.** `CONFIG.remove(...)` gives a future, and `CONFIG.all(...)` can still give
  the instance until it completes. Clean up the references and open the next page in its callback, on the server
  thread.

## 5. Java

Write Java that converts to Kotlin easily. The converter cannot see members that an annotation processor makes, so do
not use Lombok. Write the members by hand.

### Names

- Name an accessor after its field, without `get`: `displayIndex()`. For a `boolean`, use `isGym()`. Name a setter
  `setLastPayout(long lastPayout)`.
- Name every other method without `get` too, also a method that calculates a value: `Category.name()`. Keep the name
  of a method that overrides a method of Atlantis, Minecraft or Java, such as `setUUID`.
- When the name is taken by a final method, pick another name. An enum cannot have `name()` for its display name, so
  AquaGyms' `TypeHelper` has `displayName()`.
- Write an acronym in the name of a field, local variable, parameter or method as a word: `isNpc`, `rawUrl`,
  `maxPp`, `hasNpcLeaders`. Constants stay in upper case: `PERMANENT_NPC_ID`.
  - Keep the names of methods that you call on Atlantis, Minecraft or a Pokémon mod: `getUUID()`, `trainerAIs()`.
  - Keep text that is stored in the world, such as NBT keys (`"IsGymNPC"`). Entities that exist keep the old key.
  - The article "a" is not an acronym: `isALeaderOnline` and `notAPlayer` stay.
- Do not give two classes of the addon the same simple name. With two `Player` classes,
  `leaders.contains(player)` compiles and is always `false`.

### Fields

- Make every instance field `private`. Use `protected` only for a field that a subclass uses.
- Write only the accessors that code calls.
- Make a field `final` when only the constructor sets it. These fields are not `final`:
  - Fields of classes that Gson reads from a file: configs, data, and the objects that they hold. Gson sets these
    fields after the constructor. Also, the compiler copies a `final` field with a constant value, such as
    `final int cooldown = 60`, into the code that reads it. That code then ignores the value from the file.
  - Fields that an editor sets by name.

### Records

Use a record for a class that holds values that do not change after construction. AquaGyms' records include `Badge`,
`LastFought`, `QueueData`, `ItemBan` and most of its event payloads.

- A record has value equality. Before you change a class to a record, check `equals`, `remove`, `contains` and map
  keys that used identity.
- A record does not copy a list that it holds. Where code changes the list of one copy, give the record a `copy()`
  method. AquaGyms' `Allowance` does this.
- Do not override `equals` to compare with other types. Use a named method, such as `Badge.isFor(data)`.
- Do not use `clone()` or `Cloneable`. Write a `copy()` method or a copy constructor.
- Keep a class when its constructor must not be public, such as a type that a factory method makes. Pages stay
  classes.

### Classes

Make each class `final`, unless it is abstract or another class extends it. Records and enums are already final.
Before you remove `final` from a class, make sure that the class is made to be extended.

Make a utility class, and each other class that has only static members, `final`. Give it a private constructor that
throws:

```java
public final class Gyms {

    private Gyms() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    public static List<GymData> everything() { ... }
}
```

- `ExceptionUtils` is in `de.waterdu.atlantis.util.java`. Do not write the `throw` yourself.
- This includes the `@Addon` class. Atlantis does not make an instance of it.

### Kinds and codes

- **Do not find the kind of an object with a chain of `instanceof`.** Give the common type a method that gives the
  kind, or a method for each thing that differs. AquaGyms' `Venue.kind()` gives `VenueKind.GYM`, `ELITE_FOUR` or
  `CHAMPION`, and code switches on it. A new kind then changes one enum, not each chain.
- **Use an enum, not an `int` or `boolean` code** whose meaning is in a comment.
- **Give a number that means something a name:** `MenuLayout.HIDDEN` (`-1`) for a hidden slot,
  `EliteFourStage.CHAMPION` for the stage of the champion.
- **Calculate milliseconds with `long`:** `hours * 3_600_000L`. With `int`, 597 hours is a negative number.

### Local variables

Declare a local variable with `var` when its initializer gives the type:

```java
var sender = context.getSource();
for (var i = 0; i < colors.size(); i++) { ... }
for (var gate : gates) { ... }
```

Keep the type when the initializer is `null`, uses the diamond (`List<String> names = new ArrayList<>();`), or is a
lambda or a method reference. With `var`, these give no type or the wrong type. Keep it also where `var` gives
another type than the declaration. The code then compiles, but it does a different thing:

| Declaration | Type with `var` |
|---|---|
| `long total = 0;` | `int` |
| `int slot = slots.get(i);` | `Integer` |
| `List<Gym> gyms = new CopyOnWriteArrayList<>(...);` | `CopyOnWriteArrayList<Gym>` |

### Collections

Use the constructors of `java.util`: `new ArrayList<>()`, `new HashMap<>()`, `new CopyOnWriteArrayList<>(list)`.

- `List.of` makes a list that cannot change. Put `new ArrayList<>(...)` around it where code can change the list,
  such as a config default.
- `List.of` does not accept `null` elements. Use `Arrays.asList` for an array.

### Values that can be absent

Methods and fields do not use `java.util.Optional`. A value that can be absent is a `@Nullable`
(`org.jspecify.annotations.Nullable`) return, parameter or field. Atlantis does the same: its methods return `null`
for an absent value, such as `ServerUtils.player(uuid)` for a player who is not online. When Minecraft or another
library gives an `Optional`, unwrap it where you get it, with `orElse(null)`, and do not pass it on.

- Check a `@Nullable` value with an `if`, a guard clause or one conditional expression:
  `var player = reference.entity(); if (player == null) { return; }`. For a default, use
  `Objects.requireNonNullElse(ItemUtils.item(id), Items.AIR)`.
- When a lookup has two forms, `get` never returns `null` (it throws or gives a stand-in) and `find` returns
  `@Nullable`: `PlayerReference.get(uuid)` and `PlayerReference.find(uuid)`.

A value that is absent is `null`, not a stand-in value such as `Util.NIL_UUID` or `""`. With two values for "absent",
one check misses the other.

### Exceptions

- A lambda cannot throw a checked exception. For reflection, use `ReflectionUtils.declaredField(type, name)`,
  `read(field, target)` and `write(field, target, value)`. They throw unchecked exceptions. Move other bodies that
  throw into a private method that catches the exception.
- An exception of the addon that callers cannot recover from extends `RuntimeException`.
- Log an exception with `TridentLogger.error(message, exception)`. Do not call `printStackTrace()`, and do not catch an
  exception and do nothing. Where a player or an admin waits for the result, also tell them that it failed.
- Atlantis catches and logs an exception that a listener throws, and the other listeners still run. So a listener
  needs no `try` only to log. Use `try` where cleanup must run (`finally`), or where you tell a player.

### Code style

- Put a space between `if`, `for`, `while`, `switch` or `catch` and its opening parenthesis.
- When a chain of calls continues over more than one line, put the closing parenthesis of the enclosing call on a new
  line, at the indent of the parent.
- Put a blank line after a guard clause. There is no blank line when nothing or only variable declarations come before
  it and the final `return` comes after it, or when the method has only the guard and one other statement. A block
  statement, such as `try` or `for`, is a section, so a blank line still comes before it.
- Put a blank line between the logical sections of a method. Variable declarations can be part of a section.
- Use the arrow form of `switch`.
- Write a record, class or interface with an empty body on one line, with `{}` right after the header:
  `record JoinedServer(ClientPacketListener connection, LocalPlayer player) {}`.
- Write Javadoc in Simplified Technical English. Do not put comments in method bodies, except where the code cannot be
  clear without one.

## 6. UI pages

A page implements `Page`. `options(player)` gives the `PageOptions`
(`PageOptions.builder().title(...).rows(...).inventoryNavigation()`), and `addButtons(player, buttons)` collects the
buttons with `buttons.collect(...)`. `AtlantisUI.currentContainer(player)` returns the open container, or `null`.

### Navigation

The chest rows of a page hold its content. How the player moves, and the actions of the page, go in the inventory
section below the chest, in the same places on every page, whatever the number of rows. Hide the inventory with
`PageOptions.builder().inventoryNavigation()`, and get each place from `de.waterdu.atlantis.ui.api.page.Navigation`. Do not
count slots.

```
chest rows          content: settings, entries, values
inventory row 1     action row       [Add] ...                      [Delete]
inventory rows 2-3  empty
hotbar row          navigation bar   [◀]  ...  [Go Back]  ...  [▶]
```

- **The navigation bar** is the hotbar row: `previousPage()` at the left, `back()` in the middle, `nextPage()` at the
  right. "Go Back" is always in the middle; a page without a parent puts its close button there. More navigation, such
  as "Categories" or "Home", goes next to it: `bar(3)` and `bar(5)` first, then `bar(2)` and `bar(6)`. Mark each
  navigation button with `.navigation()`; `prevPage()`, `nextPage()` and `closePage()` mark it.
- **The action row** is the first inventory row. Put the action that makes something, such as "Add" or "Clone", at
  `action(0)`, the other actions after it, such as "Search", and a destructive action, such as "Delete" or "Reset",
  last at `action(8)`, with a confirmation. An action that more than one page has, such as "Join" or "Forfeit", is
  in the same column on each of these pages. Keep the columns in named constants, and leave a column empty on a page
  that does not have its action.
- `contentSlots()` is the number of slots for content, from slot 0.
- `PageOptions.navigation()` gives the places for the options of a page. `Navigation.of(rows)` gives them for a chest
  page whose rows come from a config.
- **A page that shows the inventory** is the exception: use it only where the player must see or use the items of
  their inventory, such as a page where the player clicks one of their items. A page that reads the item in the hand
  does not need it. Such a page calls `showInventory()`. Its navigation bar is its last chest row, with the same
  columns (`Navigation.withInventory(rows)`, or `PageOptions.navigation()`), its actions take the free columns of the
  bar (`action(0)` to `action(2)` and `action(6)` to `action(8)`; the middle columns have no slot), and its content
  the rows above. A draggable page is such a page.
- The real items are safe. A page that hides the inventory only shows buttons in its place, no click moves a real
  item, the client gets the real items back when the page ends, and Atlantis ignores what a creative client sends for
  its inventory until it has the real items again.

AquaGyms' `BadgesUI` is a list for players, whose rows come from a config:

```java
@Override
public PageOptions options(PlayerReference player) {
    var own = player.is(this.player);
    return PageOptions.builder()
            .inventoryNavigation()
            .rows(Config.menus().rows(Menu.BADGES))
            .pageTitle(page -> own
                    ? Strings.Badges.Page.format(Placeholders.PAGE.with(page + 1))
                    : Strings.Badges.PageOf.format(Placeholders.PLAYER.with(this.player.name()), Placeholders.PAGE.with(page + 1)))
            .build();
}

@Override
public void addButtons(PlayerReference player, ButtonCollector buttons) {
    var gp = Config.loadedPlayer(this.player.uuid());
    if (gp == null) {
        MessageUtils.send(Strings.Player.DataLoading.warning(Placeholders.PLAYER.with(this.player.name())), player);
        AtlantisUI.close(player);
        return;
    }

    var navigation = this.options(player).navigation();
    var pages = EditorButtons.paged(buttons, gp.badges(), EditorButtons.slots(navigation.contentSlots()), GymViews::button);
    if (gp.badges().isEmpty()) {
        buttons.collect(Buttons.noBadges(navigation));
    }

    Buttons.pageButtons(buttons, pages, navigation);
    ...
}
```

`Buttons.pageButtons` gives the page buttons their names from the lang file (see
[Lists on more than one page](#lists-on-more-than-one-page)):

```java
public static void pageButtons(ButtonCollector buttons, int pages, Navigation navigation) {
    EditorButtons.pageButtons(buttons, pages, navigation, Buttons::previousPage, Buttons::nextPage);
}

public static Button.Builder previousPage() {
    return Button.builder()
            .name(Strings.PrevPage.format().prepend(Config.menus().colour(MenuButton.PREVIOUS_PAGE)))
            .item(Config.menus().item(MenuButton.PREVIOUS_PAGE));
}
```

AquaGyms' `ui/Pages` names the columns that its pages for players and leaders share: `MAIN_ACTION_COLUMN` (0),
`SETTING_COLUMN` (1), `TRAVEL_COLUMN` (2) and `LEAVE_COLUMN` (8). `EliteFourChallengeUI` has no setting, so its
column 1 stays empty:

```java
var navigation = Config.menus().navigation(Menu.ELITE_FOUR);
...
buttons.collect(join.button(player, navigation.action(Pages.MAIN_ACTION_COLUMN))
        ...
);
...
buttons.collect(ConfirmedButtons.shiftConfirmed(Button.builder()
                .name(Strings.Forfeit.format().prepend(Tags.DARK_RED))
                .item(Blocks.TNT)
                .index(navigation.action(Pages.LEAVE_COLUMN)),
        Strings.ForfeitE4Lore.format().prepend(Tags.DARK_GRAY),
        click -> this.forfeit(player)
));
...
buttons.collect(Buttons.warpE4(data, run.player(), navigation.action(Pages.TRAVEL_COLUMN)).sync().onClick(click -> this.warp(player)));
```

### Players on pages

A page takes each player that it shows or changes, such as the target of a "give badges" page, as a
`PlayerReference`, never as a `ServerPlayer`. Pages get their viewer as a `PlayerReference` too. A `ServerPlayer`
exists only on a running server, so a page that needs one cannot build in a unit test, and it keeps an object that a
respawn or a logout makes stale. Use `name()` and `uuid()`, `skull()` for the head, and `entity() == null` where the
page must know if the player is online, such as before a click changes the player. A command that opens the page
passes `PlayerReference.get(serverPlayer)`.

### Buttons

Make each button with `Button.builder()`. Give each line of the lore its own call, and pick the method for each line:

| Method | Does | Use it for |
|---|---|---|
| `lore(text)` | replaces the lore with the text, split at each `\n` | the only lore of a new builder that the same chain builds or collects |
| `loreLine(text)` | adds the text as one line | a line that can never hold a `\n`: literals, constants and numbers |
| `loreLines(text)` | adds the text, split at each `\n` | lang text, names, other text from configs, multi-line values, and builders that a method returns |
| `blankLoreLine()` | adds an empty line | an empty line |

```java
var rules = Button.builder()
        .name(this.difficulty.name().prepend(this.difficulty.color()))
        .blankLoreLine()
        .loreLines(TextHelper.START + data.ruleString())
        .item(Config.menus().item(MenuButton.RULES))
        .index(navigation.action(Pages.SETTING_COLUMN))
        .sync()
        .onClick(click -> this.cycleDifficulty(player));
```

- A second `lore(...)` removes the lines before it.
- Give `.item(...)` the item, the block, an item ID or a `ConfigurableItemStack`. The builder makes a stack of one, so
  `new ItemStack(...)` is necessary only where the other branch of a conditional is already a stack.
- A method that makes a button for more than one page returns a `Button.Builder`, so that each page adds its own
  handler. `ButtonCollector.collect` takes a builder. AquaGyms keeps these methods in `helper/Buttons`.
- In a loop, copy the counter into an effectively final local before `index(i++)` changes it: `int slot = i;`.
- Do not hide an option that a Pokémon mod does not support, because then the slots after it move. Show a gray "Not
  supported by this Pokémon mod" button in the same slot, and ignore its clicks.

### Clicks

- Put the click logic on the button with `onClick(...)`. Override `Page.onButtonClick` only for clicks in slots
  without a button, such as a canvas.
- A click runs its handlers only while its page is the open page of the player. After a click, the page takes no click
  until the handlers ended and the display was updated, so two clicks of one player never run at the same time on a
  page. A slow handler thus blocks its page: open the next page, or start the slow work and return. After 30 seconds,
  Atlantis logs a warning and the page takes clicks again.
- The lock is for one page object. If the player closes the page and opens it again while a slow handler still runs, the
  new page takes clicks. A handler that gives or takes something thus checks the live state (see [Live state](#live-state)).
- Each press gives one click. The second click of a double click with the same mouse button is `DOUBLE`, and a third quick
  click is `SINGLE` again, also when the page shows itself again with `AtlantisUI.update` after each click.
  `onLeftClick(...)` runs only for `SINGLE` clicks, so a "Buy one" button buys one with a double click. A button that
  counts, such as "+1", needs `onClick(...)`, or it loses every second one of very quick clicks.
- A shift double click is different: at the release, the client sends more shift clicks, for each slot that shows the
  same item as the clicked slot. Check `click.rate()` or the live state in a handler for shift clicks.
- `singlePress()` and `presses(n)` count for each open page of each player, also if players share the `Button`.
- `onClick(...)` runs for each click on the button. Check `click.style().isShift()` and `isNormal()` in the handler.
- Do not give an action only to a middle click. A client in survival mode sends no middle click in a container. Use a
  shift click, or the drop key (`Click.Style.THROW`).
- A handler runs on the Atlantis thread pool. Put `.sync()` before `.onClick(...)` when the handler changes the game or
  the configs.
- A click outside the screen (slot `-999`) has no button. Give its handler to
  `PageOptions.builder().outsideScreenClick(...)`. It runs off the server thread, so put the work in
  `Concurrency.sync(...)`. `Page.onButtonClick` gets the click too, with the index `-999`: check the index before you read
  a list with it.
- For a check before each click of any page, use one `UEvent.PRESS_PAGE` listener. It runs before the handlers. A
  result other than `InteractionResult.PASS` stops the click. For permission gates in an editor, use `requires(...)`
  of the editor kit (see [Editors](#editors)).
- A destructive button, such as "Delete", needs a confirmation. Use `ConfirmedButtons.confirmed(builder, action)` (a
  second click within three seconds, but not a double click) or `ConfirmedButtons.shiftConfirmed(builder, action)` (a
  shift click), from `de.waterdu.atlantis.ui.api`. Give the confirm buttons of a list different names, or refresh the page in
  the action, so that a shift double click on one cannot reach another. Both add the rule to the lore with the texts of the lang file of Atlantis (see
  [Text](#7-text)). To give the texts from the lang file of the addon, as AquaGyms does:
  `confirmed(builder, Strings.Click.TwiceToConfirm.format(), Strings.Click.AgainToConfirm.format(), action)` and
  `shiftConfirmed(builder, Strings.ForfeitE4Lore.format().prepend(Tags.DARK_GRAY), action)`. A `null` lore adds no
  line.

### Live state

A page builds its buttons when it opens and at each refresh. Between two builds, what it shows can change: a player
leaves the queue, a leader declines, an admin deletes a gym.

- **Each click checks the live state.** Before the handler acts, it finds the thing again by its identity, such as
  the same challenge object or the same queue entry. If the thing is gone or changed, the handler does nothing, tells
  the player, and refreshes the page. Do not act through a method that finds the thing by another key, such as "cancel
  each challenge of this player".
- **The button and its click use one rule.** Put the decision in one method that both the build and the handler
  call, and give it a unit test. AquaGyms' `Join` decides if a join button lets the player join, and why not, through
  the pure `JoinState.of(...)`:

  ```java
  var navigation = Config.menus().navigation(Menu.LEADERS);
  ...
  var join = Join.queue(player, data, this.balance.get(player));
  this.shown = Shown.of(join, data);
  buttons.collect(join.button(player, navigation.action(Pages.MAIN_ACTION_COLUMN))
          .updateTask(GymLeadersUI.REFRESH_UPDATES, (button, tick, task) -> this.refreshIfChanged(player))
          .sync()
          .onClick(click -> this.joinQueue(player))
  );
  ```

  `joinQueue` calls `Join.queue(...).check(player)` again, which sends the reason of a refusal.
- **A refused click says why.** Send the reason in chat, and keep the page open. A button that does nothing on a
  click looks broken.
- **A page that shows changing state refreshes itself.** Give a button an update task, as above. The task compares
  what the page shows with the live state, and calls `AtlantisUI.refresh(player, this)` only when it changed. Update
  tasks run on the pool, so the player can close the page or open another one while the new contents build.
  `refresh` shows the page again only while the open menu of the player shows it; `AtlantisUI.update` would open it
  again. Use `refresh` also after other work that ends later, such as a download, and `update` after a click on the
  page.
- **Do slow work once for each page.** Build what costs a request or a parse, such as the views of Pokémon from
  Showdown text, at the first build, and keep it in the page. A refresh uses it again.
- **A page without its data closes.** If a build cannot find its data, such as player data that loads or a deleted
  gym, it tells the player and closes the page. It does not throw on the pool.
- **A page that waits to open.** `AtlantisUI.open(player, page, true)` opens the page when the player has no other
  screen open. `AtlantisUI.isOpenOrWaiting(player, Kind.class::isInstance)` tells if a page of a kind is open or waits, `waitingPage(player)` and `openPage(player)` give each page, and
  `dropWaiting(player, Kind.class::isInstance)` removes a waiting page of that kind with the buttons that wait with
  it, on the server thread. `AtlantisUI.close(player)` closes the open page and drops any waiting page.

### The end of a page

Atlantis ends each page once, on the server thread: when the player closes it, when Atlantis or an addon closes it, at a
logout, a server stop, a respawn, a dimension change, the end credits, the death of a player with a draggable page, and
before the teardown of the addon.

- **The hooks run in this order:** `onClose`, `UEvent.DESTRUCT_PAGE`, `onChanged(player, inventory, true)` for a draggable
  page, `afterClose`. In each of them, `player.entity()` gives the player, and the inventory of the player is valid. At
  a logout and a server stop, the hooks run before the player and the player data are saved, so a change is saved too.
- **A draggable page gives its items back itself**, in `onChanged` with `closed` set. Atlantis does not do it. Take each
  item out of the page and give it to `player.entity().getInventory().placeItemBackInInventory(...)`. Do not keep a copy
  in the page.
- **Another page is not a close.** When a page replaces the open page, also at an update or a refresh, `onClose` and
  `afterClose` do not run. A draggable page gets its last `onChanged` then too.
- **`onClose` can refuse** with `false` only when the player closes the page or leaves the level. The page then opens
  again with its items. At a logout, a server stop, a teardown, the end credits and `AtlantisUI.close(player)`, the
  result has no effect. A draggable page also closes at the death of the player and cannot refuse then, because its items
  must drop with the inventory. Another page stays open behind the death screen and closes at the respawn.
- **A question page.** `onClose` can open a page such as "Discard changes?" and return `false`. The refused page waits
  while the question is open, and opens again when the player closes the question. To discard, the question calls
  `click.closePage()` or `AtlantisUI.close(player)`: the refused page then ends, and gets `onChanged` and `afterClose`,
  but not `onClose` again. It ends too if another page takes its place as the page that waits.
- **An exception in a hook** is logged, and the close goes on. The next hooks still run.

### Lists on more than one page

Do not open the page again to show the next part of a list. Put the buttons on the pages of group 0 with `.page(n)`,
and let Atlantis change the page.

- Put a list on the pages with `EditorButtons.paged(buttons, entries, slots, (entry, slot) -> ...)`. It returns the
  number of pages.
- Make the page buttons with `.prevPage()` and `.nextPage()`, at `navigation.previousPage()` and
  `navigation.nextPage()` (see [Navigation](#navigation)). They loop around at the ends. For no previous page button
  on the first page and no next page button on the last page, use
  `EditorButtons.pageButtons(buttons, pages, navigation, previous, next)`, where `previous` and `next` make a button
  with the name of the lang file and an item. Atlantis sets the index, the page and the click. The form without
  `previous` and `next` gives arrows with the names `button.previous_page` and `button.next_page` of the lang file of
  Atlantis.
- Give the handler of a list button its entry, not its slot.
- For a page number in the title, use `PageOptions.builder().pageTitle(page -> ...)`. Atlantis sends the new title
  when the page changes.
- To come back to the same page from another page, keep `click.page()` when a list button opens the other page, and
  give it to `PageOptions.builder().startPage(...)`.
- To show a change, use `AtlantisUI.update(player, page)`. It keeps the current pages if the open menu shows the same
  page object, or a page of the same class. A page of the editor kit must be the same object. Otherwise, and with
  `AtlantisUI.open`, the start page shows.

### Text from chat

To ask for a value that a button cannot give, such as a name, use `de.waterdu.atlantis.ui.api.ChatPrompt`. Do not
write a chat listener of your own.

AquaGyms' `TeamUI` asks for the URL of a PokePaste:

```java
private static final ChatPrompt URL = ChatPrompt.builder()
        .message(Tags.GRAY + "Type the URL of a PokePaste on " + Tags.WHITE + "https://pokepast.es" + Tags.GRAY + ", or " + Tags.WHITE + "cancel" + Tags.GRAY + ":")
        .validator(text -> Pokepaste.rawUrl(text) == null ? Tags.RED + "Type an https URL of a PokePaste on pokepast.es." : null)
        .build();
```

To ask from a page that is not an `EditorPage`, close the page, ask, and open the page again after the answer, or
after a cancel or a timeout, as `EditorPage` in Atlantis does. Open the page for the `PlayerReference`, because the
player can respawn before the answer, and then has a new `ServerPlayer`:

```java
AtlantisUI.close(entity);
var reloading = prompt.toBuilder().endsOnReload().build();
Runnable ask = () -> reloading.ask(entity, answer -> {
    onAnswer.accept(answer);
    if (reopen) {
        AtlantisUI.open(player, this);
    }
}, reason -> {
    if (reason == ChatPrompt.EndReason.CANCELLED || reason == ChatPrompt.EndReason.TIMED_OUT) {
        AtlantisUI.open(player, this);
    }
});
...
```

- The line that answers is not broadcast. The callbacks run on the server thread.
- A message that the builder does not set is a text of the lang file of Atlantis, read when the prompt sends it (see
  [Text](#7-text)). `prompt.ask` names the cancel word of the prompt. Set `cancelledMessage(null)`,
  `timedOutMessage(null)` or `reloadedMessage(null)` for no message.
- A validator gives an error message, or `null` for a valid answer. After an error, the prompt asks again.
- The prompt ends without an answer when the player types the cancel word (default `cancel`), when the time runs out
  (default five minutes, `timeout(...)`), when a page opens for the player, when another prompt asks, or when the
  player logs out. The second callback gets the `EndReason`.
- An answer that comes after a reload would change an object that the reload replaced. A prompt with
  `endsOnReload()` ends with `RELOADED` when a config of the addon is read again (not player data); the prompts of
  editor pages always do. `ChatPrompt.cancelOwnedBy(ID)` ends every prompt of the addon with `RELOADED`, for a reload
  of your own. At teardown, Atlantis drops the prompts of the addon without a callback. Do not open the old page again
  on `RELOADED`.
- Close the page before you ask, or open the next page in the callbacks: a page that opens ends the prompt.
- `ChatPrompt.askAll(player, prompts, answers -> ..., reason -> ...)` asks several prompts in order.
- The answer has no white space at its ends. For a text that can start or end with a space, such as a lang text, use
  `keepWhiteSpace()`: the chat of the client removes those spaces, so the player types the text in double quotes
  (`"Hello "`), and the message of the prompt must say so. Do not invent a sign of your own for a space.
- `prompt.toBuilder()` gives a builder with the settings of a prompt, and `andValidator(...)` adds a check after its
  validator.
- A test reads a prompt with `message()`, `keepsWhiteSpace()`, `cancelWord()`, `timeout()` and `endsOnReload()`, and
  checks its rules with `answerTo(typed)`: the answer for a typed text, or `null` for a cancel, an empty text or a text
  that the validator refuses. Do not read the fields of a prompt by reflection.
- A chat line holds at most 256 characters. For longer text, players type `/atlantis prompt append <text>` for each
  part, and then the last part. `/atlantis prompt answer <text>` and `/atlantis prompt cancel` work too. For a command
  of your own, call `ChatPrompt.answer(uuid, text)`.
- For an `EditorPage`, use `page.ask(player, prompt, answer -> ...)`. It closes the page, asks, and opens the page
  again. `page.askThen(player, prompt, answer -> ...)` does not open the page again after the answer, so the handler
  opens the next page, for example a new entry, or the page after work that ends later. Both open the page again after
  a cancel or a timeout, and code outside the page, such as the `onAdd` action of a `ListPage`, can call them.

### Editors

Build an admin editor from the editor kit in `de.waterdu.atlantis.ui.editor`. Do not write pages that edit one field.
An editor is for admins, so its titles, names, lore and prompts are English literals in the code, as the texts of the
kit are. Pages and messages for players use lang text (see [§7](#7-text)).

- **A `Binding` ties a value to the page.** It holds a getter, a setter and a save step. Each write goes through the
  setter and then saves, so a page never leaves a change that is not saved.

  | Call | Gives |
  |---|---|
  | `Binding.config(CONFIG, Settings.class)` | a target for the fields of a configuration, found again after a reload. It saves with `CONFIG.save(Settings.class)`. |
  | `target.section("queue")` | a target for the object in a field, with the save step of the target |
  | `target.section(MenuLayout.class, () -> menus().layout(Menu.GYMS))` | a target for an object that a method gives |
  | `Binding.target(this.gym, this.gym::save)` | a target for one object |
  | `target.field("amount")` | the binding of a field. A wrong name fails when the page builds. |
  | `Binding.of(Integer.class, getter, setter, save)` | a binding from lambdas, for a map entry or a value with a unit |
  | `binding.onChange(ConfigUI::refreshCommand)` | a binding that runs a task after each write |

- **A `SettingsPage` shows one button for each setting.** A click opens the kit page that edits the setting. "Go Back"
  returns to the same page of the settings, also from a page that a button of your own (`fields.button(...)`) opens
  with the settings as its parent.

  AquaGyms' `ConfigUI` is the settings page of its configuration. Its targets come from
  `Binding.config(AquaGyms.CONFIG, Settings.class)`:

  ```java
  public final class ConfigUI extends SettingsPage {
      ...
      public ConfigUI(ConfigTargets targets, @Nullable Page parent) {
          super("Configuration", parent);
          this.targets = targets;
      }

      @Override
      protected int rows() {
          return 2;
      }

      @Override
      protected void addFields(PlayerReference player, EditorFields fields) {
          for (var section : Section.values()) {
              ...
              var group = this.group(section);
              EditorFields.Field<?> field = group == null ? fields.page(section.title, () -> this.page(section)) : fields.group(section.title, group);
              field.icon(ConfigUI.icon(section));
              ...
          }
      }

      private @Nullable BiConsumer<SettingsPage, EditorFields> group(Section section) {
          var settings = this.targets.settings();
          return switch (section) {
              case BATTLES -> (page, fields) -> ConfigUI.battles(fields, settings.section("battle"));
              ...
              case COMMAND -> (page, fields) -> ConfigUI.command(page, fields, settings.section("playerCommand"));
              ...
          };
      }

      private static void battles(EditorFields fields, Binding.Target battle) {
          ...
          fields.number("Turn Time", battle.field("turnSeconds")).unit("s").steps(5, 10, 30).range(0, 600).lore(Tags.DARK_GRAY + "0 = no limit");
          ...
          fields.toggle("Leader Experience", battle.field("leadersGainExperience")).lore(Tags.DARK_GRAY + "Player leaders only");
      }

      private static void command(SettingsPage page, EditorFields fields, Binding.Target command) {
          Binding<String> name = command.<String>field("name").onChange(ConfigUI::refreshCommand);
          fields.text("Name", name)
                  .configure(text -> text.validator(ConfigUI::checkCommandName))
                  .value(Tags.WHITE + "/" + TextUtils.escape(String.valueOf(name.get())));
          ...
      }
  }
  ```

- **Structure an editor by what the admin wants to do.** Put the settings of one task in a group, such as "Battle",
  "Entry" or "Badge", not one group for each data class. Put the most used group first. Keep each page at about a
  dozen choices; a page that needs a second page of settings needs groups. Keep actions of the page, such as "Delete"
  or "Reset the Stats", in `addControls(...)`, in the action row at `this.navigation().action(column)` (see
  [Navigation](#navigation)).
- **`fields.group(name, (page, group) -> ...)`** adds a group: one button that opens a settings page of its own, with
  the rows that it needs. Groups can be in groups.
  - The button shows the values of the first four settings of the group, and how many more there are. Give it an item
    with `.icon(...)`, and a value of your own with `.value(...)`.
  - Give `page`, not `this`, as the parent of a page that a setting in the group opens, so that "Go Back" returns to
    the group. The function runs at each build of the parent page, to show the values, so it only adds fields.
  - `.requires(node, fallback)` on the group covers every setting in it.
  - A group with only one setting that the player may use shows that setting in its place. A group without settings
    takes no slot, and a group whose settings the player may not use shows a "No Permission" barrier.
  - `SettingsPage.of(title, parent, rows, (page, fields) -> ...)` makes the same page without a button, for example
    for a page that a list opens.
- **Each button has the same form, so add no text that the kit already shows.** The name is yellow, the value comes
  next (white when set, gray when not set, a toggle green or red), and then at most one line of your own that says
  what the setting does, in dark gray: `.lore(Tags.DARK_GRAY + "0 = none")`. Put the unit after the number with
  `.unit("second", "seconds")` (or `.unit("%")`), not in the name: the button and the number page show it. For a
  page, such as a list, give its state with `.value(Tags.WHITE + "3 Pokémon")`. Each kind of setting has its own item;
  change it with `.icon(item)`.
- **Layout.** The settings fill the page in order, in every chest row: "Go Back" and the page buttons are on the
  navigation bar below the chest ([Navigation](#navigation)), so give a page only the rows its settings need.
  `fields.gap()` leaves a slot empty, `fields.newRow()` starts the next row, and `fields.row(row -> ...)` puts related
  settings, such as the commands of one side of a battle, in a row of their own. A control in the chest covers a
  setting.
- **The title** of each editor page is the path to it, such as `Gyms > Fire > Battle`, from the titles of its editor
  parent pages. A path that is too wide loses its first parents. Give a page a title that names the thing it edits,
  such as the name of the gym, not "Gym". Override `menuTitle()` for a title of your own.
- **The kit pages** each edit one value. Each has a title, a binding and a parent page, and saves each change at once:

  | Page | Value | `EditorFields` method |
  |---|---|---|
  | `NumberPage` | `int`, `long`, `double`, `float`, `short`, `byte`; steps, bounds, unit, typed value | `number(...).steps(...).range(...).unit(...)` |
  | `EditorButtons.toggle` | `boolean` | `toggle(...)` |
  | `TextPage` | `String` or `Text`, typed in chat; `.prompt(prompt)` asks with a prompt of the addon | `text(...)` |
  | `ColorPage` | a color tag or a `DyeColor` | `color(...)` |
  | `ItemPage` | `ConfigurableItemStack`; registry, search, item in hand | `item(...)` |
  | `SlotPage`, `SlotListPage` | one slot, or a list of slots with a minimum; `SlotPage.none(-1)` adds "None" for a hidden button. For the place of a navigation button, `SlotPage.bar()` also offers the navigation bar of the menu and stores a column as `Navigation.barSlot(column)` (100 to 108, the same for each number of rows; the page that shows the button gets its index with `Navigation.of(rows).indexOf(slot)`), and `choice(name, lore, item, value)` adds values such as `null` for the standard place and `-1` for hidden. `validator(slot -> ...)` refuses a pick, such as a slot that another button has: the player gets the message and the old value stays. Do not refuse in the setter of the binding | `slot(...)`, `slots(...)` |
  | `LocationPage` | `LevelPosition` or `LocalPosition`; where you stand, block center | `location(...)` |
  | `ChoicePage` | an enum constant, or one value of a list | `choice(...)` |
  | `ListPage` | a list: add, remove, reorder, open an entry; `.removable(entry -> ...)` for a removal that does more, `.controls((page, player, buttons) -> ...)` for buttons of your own in the action row (`page.navigation().action(1)` to `action(8)`; "Add" is at `action(0)`), `.empty(() -> message)` for a message in 22 while the list has no entries | `page(name, () -> new ListPage<>(...))` |

  Give options of the opened page with `.configure(...)`, such as `.configure(TextPage::clearable)`.
- **Gates.** Gate the first page of the editor in its constructor. Each page below it gives a page of the editor as
  its parent, so the gate covers the whole editor, also the pages, controls and prompts of the addon:
  ```java
  public StartUI() {
      super("AquaGyms", null);
      this.requires(EDITOR, PermissionDefault.GAMEMASTER);
  }

  @Override
  protected void addFields(PlayerReference player, EditorFields fields) {
      fields.page("Gyms", () -> GymUI.list(ConfigTargets.live(), this.gyms, this))
              .icon(Items.IRON_INGOT)
              .value(Tags.WHITE + Layout.count(this.gyms.get().size(), "gym"))
              .requires(GYM, PermissionDefault.GAMEMASTER);
      ...
  }
  ```
  - `page.requires(node, fallback)` shows only a barrier and "Go Back" on the page and on its child pages.
    `field.requires(node, fallback)` shows a "No Permission" barrier in the slot of a setting, and gives the page that
    it opens the same gate. Give constant nodes, so that the permission manifest lists them.
  - The kit checks the gates at each build and again at each change: each click on a button of an editor page (the
    settings, the kit pages, lists, confirmed buttons and the controls and buttons of the addon), each answer to a
    prompt of `ask(...)`, and `ListPage.add(player, entry)`. A player who lost the node while the page was open
    changes nothing: they get one message (`editor.no_permission_to_change` in Atlantis' lang file), and the page goes
    back to the first page above it that they may still see, or closes. Code of the addon that changes something
    later, after a lookup or a wait, calls `page.allowsChange(player)` first.
  - A page without a gate is open to every player who can open it. Make such a page only when it is meant to be
    open to all.
- **The last page.** A click outside the screen keeps an editor page in `EditorHistory` and closes it. The command
  that opens the editor calls `EditorHistory.reopen(player)` first. It opens the kept page if the player still passes
  its gates, else the first page above it that the player may still see, and forgets the kept page. It gives the page
  that opens, or `null` when nothing opens: then the command opens the first page of the editor. Do not check the
  gates yourself.
  ```java
  if (EditorHistory.reopen(PlayerReference.get(player)) == null) {
      AtlantisUI.open(player, new StartUI());
  }
  ```
  Override `keptMessage()` in the first page to name the command. Atlantis forgets the page at logout, at a reload of
  the configs of the addon, and at teardown.
  At a reload, the chat prompts of editor pages of the addon end too, so an answer never writes to the old object.
- **Feedback.** Each change shows on the page at once. When a kit page refuses a change, it tells the player why in
  one red line. Do the same in your own buttons: refuse with one line, not with no reaction.
- For a page of your own that looks the same, extend `EditorPage` and implement `addPageButtons(...)`. It gets the
  title, "Go Back" on the navigation bar, gates, the outside click and `refresh(player)`; `navigation()` gives the
  places of its actions and page buttons. Override `rows()` (the default is 3) to give it only the rows its content
  needs, as the kit pages do: a single value in the middle of one row, at slot 4, with its controls on both sides.
  Override `showsInventory()` only for a page where the player uses the items of their inventory: its navigation is
  then in its last chest row. A kit page belongs to the addon that makes it, so Atlantis closes it at teardown.
- **Test each page** in a unit test with `AddonTesting.buttons(page, AddonTesting.operator())` (see
  [Pages in unit tests](#15-testing)). A binding finds its field when the page builds, so a wrong field name fails
  there. `AddonTesting.fieldCounts(page, AddonTesting.operator())` gives the number of settings of the page and of each
  group page under it, by title path, so a test can keep each page at about a dozen.
  `AddonTesting.navigationInChest(page, player)` gives the navigation buttons that a page leaves in its chest rows;
  assert that it is empty. Test a gate with `AddonTesting.deny(player, node)` after the page is built and
  `AddonTesting.click(page, player, button)`, which gives `false` for a refused click.

## 7. Text

**MiniMessage is the one format for text in Atlantis and in every addon.** Code builds text with `Text` and the `Tags`
constants. The texts of lang files and the defaults of config classes are written with MiniMessage tags, such as
`"<red>No spaces!"`.
Examples, docs, help lines and prompts that tell an owner or an admin how to color text show tags. Nothing that we
write uses a legacy `&` or `§` code or `ChatFormatting`. For owners, Atlantis still reads legacy codes in a file or in
typed text, so an old file keeps its look, but no default, example or help text shows that form.

`Text` compiles the tags (see [Adventure](ADVENTURE.md)).

**Atlantis follows the same rules.** Its code styles text with `Tags`, and the texts that it shows to players are in
its own lang file, `config/atlantis/lang.toml` (the class `de.waterdu.atlantis.Strings`). An owner changes or
translates them there once, for every addon. An addon gets them with no code, also in its unit tests, where they are the
defaults:

| Text | Paths in `config/atlantis/lang.toml` |
|---|---|
| the messages of a `ChatPrompt` that does not set them | `prompt.ask` (with `%cancel_word%`), `prompt.cancelled`, `prompt.timed_out`, `prompt.empty`, `prompt.reloaded`, `prompt.not_waiting`, `prompt.part_added` |
| the lore and the armed name of `ConfirmedButtons.confirmed(builder, action)` and `shiftConfirmed(builder, action)` | `button.click_twice_to_confirm`, `button.click_again_to_confirm`, `button.shift_click_to_confirm` |
| the names of `EditorButtons.previousPage`, `nextPage` and `back`, also through `pageButtons(buttons, pages, navigation)` | `button.previous_page`, `button.next_page`, `button.go_back` |
| the default replies of an `AddonCommand` | `command.not_a_player`, `command.failed`, `command.help_header`, `command.help_line`, `command.help_line_with_description`, `command.about_version`, `command.about_authors`, `format.unknown_version` |
| the reply of `CommandArgument.playerData(...)` without `unreadable`, for a player whose data cannot be read | `command.player_data_unreadable` (with `%player%`) |
| the refusal of an editor page to a player who cannot change its values | `editor.no_permission_to_change` |
| the prefixes of Atlantis, its error after a failed page task, its messages about Water, the texts of runtime levels, and the screen of a world that does not open | `prefixes`, `general.error`, the `credits` group, the other texts of the `format` group, `level.wait_to_enter`, `level.removed`, the `world_guard` group |

Pass the text of the addon when the text must look like the other texts of the addon, such as its prefix and colors, or
when the lang file of the addon has it: each of these APIs has an overload or a method to override that takes it, and
the text of the addon wins. The replies of `/atlantis` and the editor kit are for admins, so their text stays in the
code, as on the editor pages of an addon.

**Tags in code come from `de.waterdu.atlantis.util.text.Tags`.** Do not write a tag as a literal in code: a typing
error in a constant does not compile, and a typing error in a literal shows as text in the game.

- `Tags` holds the 16 named colors (`Tags.GRAY`, `Tags.LIGHT_PURPLE`, ...), `BOLD`, `ITALIC`, `UNDERLINED`,
  `STRIKETHROUGH`, `OBFUSCATED` and `RESET`, each the opening tag as a `String` constant. `Tags.close(tag)` gives the
  closing tag, and `Tags.hex(rgb)` the tag of an RGB color, such as `<#ff5555>`. For a tag that has no constant or
  helper, such as a gradient, put the text in the lang file.
- Write the qualified name, `Tags.GRAY`, not a static import.
- Write a line with several tags as one concatenation, with a constant before each part:
  ```java
  builder.loreLine(Tags.GRAY + "Search: " + Tags.WHITE + TextUtils.escape(this.filter));
  return Tags.GRAY + "Type " + expected + ", or " + Tags.WHITE + "cancel" + Tags.GRAY + ":";
  return (selected ? Tags.GREEN : Tags.WHITE) + name;
  ```
  A constant plus a literal is also a compile-time constant, so a `static final String`, a `case` label or an
  annotation can hold it.
- **Defaults in files keep their tags as text.** A text of the lang file and the default of a field in a config class
  are what the owner reads and changes in the file, so each is one literal, as the file shows it: tags and
  placeholders, never a legacy code. Atlantis' lang file has
  `click_twice_to_confirm = "<dark_gray>Click twice to confirm"`. A color in a config is a `String` field with a tag
  as its default, such as `"<white>"`. Code that builds text, an enum of colors, a constant of the addon and the text of
  an editor page use `Tags`. The build warns about a legacy code in the lang file, and a unit test checks the defaults
  of each config class: `assertThat(AddonTesting.legacyCodes(Settings.class)).isEmpty();`.
- **Tests.** Text that a test builds, such as a name or a lore line that it gives to a page, uses `Tags`. The
  expected value of an assertion keeps the literal that the player sees, so a wrong constant cannot hide. Values that
  stand for the data of a file or for typed text, and tests of the text compiler itself, keep literals too.
- Javadoc that names a tag, such as `{@code <gray>}`, stays as it is. A code example in Javadoc uses `Tags`.
- For lists, names and wool of colors, use `Colors.named()`, `Colors.friendlyName(tag)` and `Colors.wool(tag)`.
- A tag sets only what it names. `<gray>` keeps the bold of an earlier `<bold>`. Use `<reset>` to remove earlier
  styles.
- Lore lines of buttons are not italic unless a line sets italic. Do not start a lore line with `<reset>`.
- An owner's legacy codes still compile, so an old file keeps its look. Do not write them yourself, and do not tell
  owners to use them.
- Put names and other text that players can change through `TextUtils.escape`, so that tags and `&` codes in that text
  stay text. A `§` in it stays formatting.
- **Do not change stored text.** Gson makes `Text` values that can change, and `prepend(...)` and `append(...)`
  change them. A getter of a stored `Text` gives a copy with `immutable()`, on which `prepend` makes a new text.
  Without the copy, each call adds the color again, and the next save writes it to the file. AquaGyms'
  `Difficulty.formattedName()`:
  ```java
  return this.name.immutable().prepend(this.color);
  ```
- **Text that players see comes from the lang file:** messages, page titles, lore, and the texts of confirmed buttons.
  Do not make a sentence from parts in code, such as a possessive. Put the full sentence in one lang text with
  placeholders: AquaGyms' `viewTeamTitle` is `"%leader%'s %facility_kind% Team"`. Editor pages for admins are the one
  exception (see [Editors](#editors)).
- **Placeholders have names.** A placeholder that the addon defines, in a lang text, a broadcast or a command from a
  config, is a descriptive name in lower case between two `%` characters, with `_` between words: `%player%`,
  `%facility%`, `%leader_title%`. Never write a numbered argument, such as `%1`, a single `%` with one letter, such
  as `%p`, or a sign of your own, such as `@p`. Since 10.0.0 Atlantis does not fill `%1`: it stays text.
  - Use one name for each meaning in the whole addon: the player is `%player%` in every text and command.
  - Declare each name once, as a `de.waterdu.atlantis.util.text.Placeholder` constant, in one class of the addon.
    `Placeholder.of(name)` refuses a name that is not lower case letters, digits and `_`. Atlantis' own names are
    `Command.PLAYER`, `X`, `Y`, `Z` and `DIMENSION`; use `Command.PLAYER` for the player.
    ```java
    public static final Placeholder PLAYER = Command.PLAYER;
    public static final Placeholder FACILITY = Placeholder.of("facility");
    ```
  - Fill a lang text with `with(value)` on the constant. Each entry point takes the values in any order: the methods
    of `LangEntry` and its forms, `Message.get`, `Text.format`, `TextUtils.format` and the `Layout` methods.
    ```java
    // [view] team_title = "%leader%'s %facility_kind% Team"
    Strings.View.TeamTitle.format(Placeholders.LEADER.with(name), Placeholders.FACILITY_KIND.with(parent.facilityName()));
    ```
  - A value goes in as it is, in one pass: a `Text` as its raw text with its tags, so a formatted lang text can be a
    value; a Minecraft `Component` as its plain text; `null` as `null`. A placeholder in a value is not filled. Escape
    the text of players with `TextUtils.escape` first.
  - **A value keeps its look to itself:** the colors and decorations that it sets, with tags or an owner's legacy
    codes, end where the value ends, and a value without a look of its own takes the look of the text around it. So
    `<gray>Leader %leader%!` with the value `<aqua>Misty` shows a gray "!". A value cannot color the text after it:
    put that text in the value, or in the lang text.
  - A placeholder that gets no value stays in the text, so a placeholder of a placeholder mod still works. A value
    whose name the text does not have changes nothing, and Atlantis logs it at the debug level: the owner can remove
    a placeholder from a text.
  - A call whose entry is a variable, such as `venue.kind().promoted()`, passes the same values to each text that it
    can pick, so those texts use the same names.
  - Fill a command from a config with `de.waterdu.atlantis.util.server.Command` (see [Commands](#9-commands)):
    `placeholders(values...)` fills the names of the addon, `player(...)` fills `%player%`, `position(...)` fills
    `%x%`, `%y%`, `%z%` and `%dimension%`, and `extraPlayer(placeholder, player)` fills a name with the name of a
    player.
  - The build of the lang file fails on `%1` and `%p`. `LangEntry.placeholders()` gives the names of one text, for a
    test that checks them.
  - When a name changes, change it in the defaults and the docs. Old files need no alias.
- Set the name and lore of an item with `ItemUtils.setDisplayName` and `ItemUtils.setDisplayLore`.
- For ordinals, use `TextUtils.ordinal(n)` (`1st`, `11th`), or pick a lang entry by `TextUtils.ordinalSuffix(n)`. For
  a duration in days, hours and minutes, use `TimeUtils.formatDuration(millis, (unit, value) -> ...)`, and pick a lang
  entry by `unit`, such as `day` or `minutes`.
- For a CSV log, such as a log of results, use `CsvLog.of(path, header...)` and `append(values...)`. It escapes the
  values and writes off the server thread.

## 8. Permissions

Each permission is a node with a default. Give the default at the check, so that servers without a permission mod
work: `Permissions.check(source, "aquagyms.admin.viewteams", PermissionDefault.GAMEMASTER)`. See
[Permissions](PERMISSIONS.md).

- The addon plugin registers each node that is a constant. List the other nodes, such as nodes from a config, in a
  `@DynamicPermissions` method.
- **Do not make a node from typed text.** `"aquagyms.admin." + typed` checks `aquagyms.admin.Reload` for
  `/aquagyms Reload`. That node is not valid, and no permission mod or manifest knows it. Give each sub-command its own
  literal and `requires(node, default)` (see [§9](#9-commands)).
- **One node for one action.** Do not keep two nodes for the same action. A page that does the action of a command
  checks the node of the command: the command gives its node to the page. AquaGyms' `badge give` opens
  `BadgeManagerUI` with the node `aquagyms.admin.give`.
- **Check again at the click.** A handler that changes something checks the permission, the role and the settings
  again. The player can lose them while the page is open.
- **Check nodes from a config** with `PermissionRegistry.isValid(node)`.
- **Check offline players through a `PlayerReference`.** `Permissions.check(PlayerReference, ...)` returns `false`
  when the player is offline.
- To see the nodes that Atlantis knows, run `/atlantis permissions <addon id>` on the dev server.

## 9. Commands

Build a command with sub-commands as a Brigadier tree: extend
`de.waterdu.atlantis.util.server.command.AddonCommand`. Brigadier then parses, suggests and checks permissions for each
node, and each handler is a short sequence of lookups.

AquaGyms' root command adds the common sub-commands and a group for each part of the tree:

```java
public final class AquaGymsCommand extends AddonCommand {

    static final String ADMIN_RELOAD = "aquagyms.admin.reload";

    @Override
    public String name() {
        return CommandGroup.settings().playerCommand().name();
    }

    @Override
    protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
        root.executes(this.runAsPlayer(this::open));
        root.then(this.helpCommand());
        root.then(this.aboutCommand("about"));
        root.then(this.reloadCommand(ADMIN_RELOAD, PermissionDefault.GAMEMASTER));
        this.addGroups(
                root,
                new BadgeCommands(this),
                new LeaderCommands(this),
                new TeamCommands(this),
                new ProgressCommands(this),
                new LeaderActions(this),
                new EditorCommands(this),
                new InfoCommands(this)
        );
    }
    ...
}
```

`CommandGroup.settings()` reads the settings with `CONFIG.orElse`. A group builds its part of the tree.
`Arguments.venues(...)` adds the branches `gym <gym> <difficulty>` and `elitefour <elite_four> <stage> <difficulty>`:

```java
final class LeaderCommands extends CommandGroup {

    static final String ADD_GYM = "aquagyms.admin.addgymleader";
    static final String ADD_ELITE_FOUR = "aquagyms.admin.adde4leader";
    static final String REMOVE_GYM = "aquagyms.admin.removegymleader";
    static final String REMOVE_ELITE_FOUR = "aquagyms.admin.removee4leader";
    static final String CLEAR = "aquagyms.admin.removeallleaderships";

    LeaderCommands(AquaGymsCommand command) {
        super(command);
    }

    @Override
    protected void build(LiteralArgumentBuilder<CommandSourceStack> root) {
        var addGym = this.requires(ADD_GYM, PermissionDefault.GAMEMASTER);
        var addEliteFour = this.requires(ADD_ELITE_FOUR, PermissionDefault.GAMEMASTER);
        var removeGym = this.requires(REMOVE_GYM, PermissionDefault.GAMEMASTER);
        var removeEliteFour = this.requires(REMOVE_ELITE_FOUR, PermissionDefault.GAMEMASTER);
        var clear = this.requires(CLEAR, PermissionDefault.GAMEMASTER);

        var add = literal("add").requires(addGym.or(addEliteFour));
        Arguments.venues(add, addGym, addEliteFour, (difficulty, lookup) -> difficulty
                .then(Arguments.PLAYER.node().executes(this.run(context -> this.add(context, lookup))))
        );

        var remove = literal("remove").requires(removeGym.or(removeEliteFour));
        Arguments.venues(remove, removeGym, removeEliteFour, (difficulty, lookup) -> {
            var leader = Arguments.leader(lookup);
            difficulty.then(leader.node().executes(this.run(context -> this.remove(context, lookup, leader))));
        });

        root.then(literal("leader")
                .requires(addGym.or(addEliteFour).or(removeGym).or(removeEliteFour).or(clear))
                .then(add)
                .then(remove)
                .then(literal("clear").requires(clear).then(Arguments.PLAYER.node().executes(this.run(this::clear))))
        );
    }

    private void add(CommandContext<CommandSourceStack> context, Arguments.VenueLookup lookup) throws CommandSyntaxException {
        var dataId = lookup.data(context).uuid();
        this.later(context, Arguments.PLAYER.get(context), target -> {
            var data = CommandGroup.data(dataId);
            var venue = data.venue();
            ...
            if (!data.addLeader(target)) {
                throw CommandFailure.of(LeaderCommands.already(target.name(), venue));
            }

            this.reply(context, LeaderCommands.added(target.name(), venue));
            ...
        });
    }
    ...
    private static Text already(String name, Venue venue) {
        var facility = venue.facility().name();
        return switch (venue.kind()) {
            case GYM -> Strings.Already.GymLeader.warning(Placeholders.PLAYER.with(name), Placeholders.FACILITY.with(facility));
            case ELITE_FOUR -> Strings.Already.E4Leader.warning(Placeholders.PLAYER.with(name), Placeholders.FACILITY.with(facility));
            case CHAMPION -> Strings.Already.Champion.warning(Placeholders.PLAYER.with(name), Placeholders.FACILITY.with(facility));
        };
    }
    ...
}
```

`add` keeps the ID of the gym data, not the object, while it waits for the player data, and finds the gym data again
in the callback (see [Loading and reloading](#loading-and-reloading)).

| Member | Does |
|---|---|
| `name()`, `aliases()` | the names. Read them from a config with `CONFIG.orElse`, never with `CONFIG.get`. Atlantis puts them in lower case, and skips a name that another command already has, with a warning that names the command and how players can still reach it. So the addon needs no check of its own. |
| `build(root)` | adds the sub-commands to the root literal. It runs for each name and each build. |
| `register()`, `refresh()` | `register()` in the setup method. The command is built again when a read of a config changes the names. Call `refresh()` after an editor page changes them. |
| `requires(node, default)` | the requirement of a node. A sender without the node does not see it or the nodes below it. Atlantis declares the node. Add other tests with `.or(...)`. |
| `run(context -> ...)`, `runAsPlayer((context, player) -> ...)` | wrap a handler. A `CommandFailure` sends its message. `runAsPlayer` sends `notPlayerMessage()` to the console. |
| `later(context, future, value -> ...)` | continues on the server thread after a future, such as `CommandArgument.playerData`. |
| `reply(context, message)` | sends a message to the sender |
| `reloadCommand(node, default)`, `aboutCommand(literal)`, `helpCommand()` | common sub-commands. Override `reload()`, `reloadedMessage(...)`, `aboutMessages()`, `helpHeader(label)`, `helpLine(label, usage, description)` and `helpDescription(literal)` to change them, for example to lang text. The defaults of `about` and `help` are texts of the lang file of Atlantis (see [Text](#7-text)). `label` and `usage` come escaped. |
| `permissions()` | the nodes of the command with their defaults, for a `@DynamicPermissions` method if you need one |
| `AddonCommand.resend(player)` | sends the command tree to the player again. The client keeps the tree it got at login, so call it when data that a requirement reads changes, for example when a player gets or loses a role of the addon. |
| `AddonCommand.Group<C>`, `addGroups(root, groups...)` | a group of sub-commands in a class of its own, for a large command. A group has `literal`, `argument`, `requires`, `run`, `runAsPlayer`, `player`, `later` and `reply`, which act as those of the root, and `command()` gives the root. Call `this.addGroups(root, new LeaderCommands(this), ...)` in `build`. Do not write bridge methods in the root. |

`CommandArgument` gives the arguments. Keep each in a constant, add it with `ARG.node()` and read it with
`ARG.get(context)`:

| Factory | Value |
|---|---|
| `integer(name, min, max)`, `bool(name)`, `word(name)`, `text(name)` | the Brigadier types. `text` takes the rest of the input. |
| `player(name, notFound)` | an online player, by name |
| `playerData(name, CONFIG, Player.class, notFound)`, `playerData(name, CONFIG, Player.class, notFound, unreadable)` | a future of the player data of a player who can be offline, by name or UUID (with or without dashes). Continue with `later`. When the stored data of the player cannot be read (`ReadFailureException`), the future fails with `unreadable`, or else with `command.player_data_unreadable` of Atlantis' lang file; the storage logged the failure, so the command logs nothing more. Do not wrap the argument to catch it. |
| `named(name, values, notFound)`, `named(name, values, nameOf, notFound)` | one of a list of named values, such as gyms or difficulties. The sender types the key as plain text, without case, with `_` for spaces. |

- **Throw `CommandFailure.of(message)` to stop a handler** with a lang message. Do not nest `if` blocks for each
  check. Each lookup that can give nothing, such as the data of a difficulty or a player whose data is not in memory,
  ends with a lang `CommandFailure`, never with an exception.
- **Arguments name things by their ID** (see [The shape of the data](#the-shape-of-the-data)). Give `named(...)` a map
  from the ID to the thing, and show the display name in replies. When two kinds can have the same ID, such as a gym
  and an Elite Four, put a literal before each: `leader add gym <gym> ...` and `leader add elitefour <elite_four> ...`.
- **An action has one path.** A command and a page that do the same action call the same method, with the same
  checks, events and save: AquaGyms' `leader add` and the editor both call `GymData.addLeader(...)`.
- **Run a command from a config through `de.waterdu.atlantis.util.server.Command`.** It fills the placeholders after
  it reads the selectors, so a player named `@a` stays a name. Do not fill a command with `replace(...)` yourself.
  AquaGyms' `RewardCommand.run(...)`:
  ```java
  var venue = data == null ? null : data.venue();
  var facilityName = venue == null ? null : TextUtils.plain(venue.name());
  if (this.command != null && !this.command.isEmpty()) {
      Command.of(this.command).prepareContext()
              .player(player.name())
              .placeholders(RewardCommand.values(null, facilityName, leader))
              .execute();
  }
  ```

  `values` gives a `Placeholder.Value` only for a value that is not `null`, so a placeholder without a value stays in
  the command.
- **Messages get escaped input.** The `notFound` functions get the typed text through `TextUtils.escape`. Escape other
  typed text, such as `text(...)` values, before you show it. `ARG.typed(context)` gives the escaped typed text.
- **Use only the argument types of Brigadier and Minecraft.** The factories do, and read the value on the server. The
  server sends the command tree to each player with the type of each argument, and a vanilla client or a client of
  another loader reads only these types. With the type of another mod, such a client cannot join a Fabric server, and
  a NeoForge server hides the command from it. A type of the addon itself (a class that implements `ArgumentType`)
  stops the server from sending the tree, so no player can join. `VanillaArguments.isVanilla(type)` and
  `VanillaArguments.nonVanilla(node)` check a type and a tree, for example in a unit test after
  `Bootstrap.bootStrap()`. Atlantis logs a warning for each node with another type.

For a plain Brigadier command, use `CommandRegistry.register(...)`, or
`CommandRegistration.register(names, registrant)` when the names come from a config.

## 10. Events

Listen with `Mods.modLoader().event(UEvent.KEY).listen([priority,] payload -> InteractionResult)`. Return
`InteractionResult.PASS` to continue. A different result cancels a cancellable payload and skips the listeners after
it. The client part has events of its own (see [Client part](#client-part)).

| Event | Key |
|---|---|
| Chat | `UEvent.CHAT` (cancellable; `player()`, `text()`, `message()`) |
| Command | `UEvent.COMMAND` (cancellable; `source()`, `parse()`, `command()`, `rootLiteral()`) |
| Player hits or uses an entity | `UEvent.PLAYER_INTERACT_ENTITY` (cancellable; `action()` is `ATTACK`, `INTERACT` or `INTERACT_AT`) |
| Entity joins a level | `UEvent.ENTITY_JOIN_LEVEL` (cancellable; `loadedFromDisk()`) |
| Log in and log out | `UEvent.LOG_IN`, `UEvent.LOG_OUT` |
| Server tick | `UEvent.SERVER_TICK_PRE`, `UEvent.SERVER_TICK_POST` |
| Server lifecycle | `UEvent.SERVER_STARTING`, `STARTED`, `STOPPING`, `STOPPED` |
| Battle start | `UEvent.POKEMON_BATTLE_START_PRE` (cancellable), `POKEMON_BATTLE_START_POST` |
| Battle end | `UEvent.POKEMON_BATTLE_END` (`reason()`, `cause()`, `results()`, `winners()`, `losers()`). It fires for each type of end on both mods. |
| Experience | `UEvent.POKEMON_EXPERIENCE_GAIN` (cancellable; `fromBattle()`) |
| Capture, evolution, level up, faint, send out, trade | the other `UEvent.POKEMON_*` keys |

- **A right-click comes twice.** Clients send `INTERACT_AT` and then `INTERACT`, once for each hand. To take over
  right-clicks on an entity, cancel each action on it, and act only on `INTERACT` with `InteractionHand.MAIN_HAND`.
- **Do not cancel chat with `INTERCEPT_PACKET`.** That hook runs on the network thread before the server checks the
  chain of signed messages. If you drop a chat packet there, the chain breaks and the server kicks the player. Use
  `UEvent.CHAT`.
- **Send only vanilla packets.** Do not send a `ClientboundCustomPayloadPacket` of your own, with `INTERCEPT_PACKET`
  or with `connection.send`. A NeoForge server throws when code sends a payload on a channel that the client did not
  open, and a client ignores a payload that it does not know. To send data to the client part of the addon, use the
  messages of [§11](#11-networking).
- **Commands from all sources go through `COMMAND`,** also from the console and from command blocks. Check
  `source()`.
- **Find a command by its root literal,** and remove the namespace, so that `/pixelmon:endbattle` and `/endbattle`
  match.
- **If you cancel `ENTITY_JOIN_LEVEL` for an entity that loads from disk, the entity is removed permanently** when its
  chunk saves.

### Events of the addon

Give each event of the addon a key that the addon owns. Other addons and mods listen to it in the same way as to the
events of Atlantis.

```java
public final class AquaGymsEvents {

    public static final Key<UEvent<AddBadgeEvent>> ADD_BADGE = Key.of(AquaGyms.ID, "event/add_badge");
    ...

    /**
     * Fires the event.
     *
     * @param event the event
     * @param <E> the type of the event
     * @return {@code true} if a listener cancelled the event
     */
    @SuppressWarnings("unchecked")
    public static <E extends EventPayload> boolean post(E event) {
        var payload = Mods.modLoader().event((Key<UEvent<E>>) event.type()).emit(event);
        return payload instanceof Cancellable cancellable && cancellable.cancelled();
    }
    ...
}
```

- A payload that listeners only read is a record:
  `public record AddLeaderEvent(Player player, GymData data) implements EventPayload`.
- A payload that listeners can cancel or change is a class that implements `Cancellable`.
- Where the addon makes a value, such as a battle result, use an enum of the addon and not a wrapper of Atlantis.
  Wrappers come only from the Pokémon mod. AquaGyms uses `GymResult`.
- **A cancellable event carries what a listener needs to decide,** such as the player, the gym data and the leader.
  Give it an accessor for each, also when no code of the addon calls it: the rule "only the accessors that code calls"
  does not apply to the API of an addon.
- **Fire an event once for each action, from the one path of the action.** Then each way to do the action fires it.
  Do not fire it on a path that does not do the action: a battle that starts is not a cancelled challenge.
- **Fire a cancellable event before the side effect that it guards.** AquaGyms fires `StartBattleEvent` after the
  checks and before the fee, so a cancel takes nothing.
- **A cancel has a default message.** A listener that cancels does not have to give a text:

  ```java
  var event = new JoinQueueEvent(player, data);
  if (AquaGymsEvents.post(event)) {
      var message = event.errorMessage();
      return message == null || message.isEmpty() ? Strings.Join.QueueCancelled.format().get() : message;
  }
  ```
- **Do not fire an event with `null` data.** Find the thing first, and fire nothing if it does not exist.

### Occasions

An `Occasion` runs a sequence of moments for a group of players, such as a match in an arena. Atlantis brings its
members out of the arena when the occasion ends without them. It does this for each member that the occasion *moves*: it
sent the member to the start of a moment, the current moment or one before it has a start position, or a recovery
position is set. A member of any other occasion, such as a queue, stays where they are. A member who has a place in
another occasion that runs stays there, for example when the `onComplete` of a queue puts its members into a match, or
goes to its start, for example from a match back to the lobby of a tournament.

```java
var match = Occasion.builder()
        .recoveryPosition(LOBBY)
        .newMoment().startPosition(ARENA).build()
        .build();
match.addMembers(first, second);
match.teleportAllToStart();
```

- **Set a recovery position.** `recoveryPosition(...)` is for the occasion and `setSpecificRecoveryPosition(...)` for one
  member. Without one, a member that the occasion moved goes to the world spawn. Atlantis does not remember where the player
  stood before. If your addon teleports the members itself and no moment has a start position, set a recovery position, or
  the members stay in the arena.
- **A stop and a crash of the server need no code.** Each save of the player data holds the recovery position next to the
  position of the player. At the next login, the player goes there if the occasion does not run any more. This also covers
  a match that ended after the last save before a crash.
- **To keep the players after a restart, use a type** (see below), or add them again yourself: build the occasion in a
  `SERVER_STARTED` listener and call `addMembers` with their `PlayerReference`. A player who then logs in and stood in an
  arena goes to the start position of the current moment.
- **A teardown sends the online members back.** After an unload, or a reload whose setup failed, they go to their recovery
  positions at the next tick. No callback of the occasion runs. If the setup of a reinit or reload adds them to a new
  occasion that moves them, they go to the start position of its current moment. The new occasion must have a start
  position or a recovery position, else they go to the old recovery position.
- **The recovery level must be loaded.** If it is not, for example because the addon that owns the lobby is not loaded, the
  player goes to the world spawn, and does not go to the recovery position later. The same holds for an online player if the
  level has a runtime dimension type that was added after they joined.
- **Give a queue no recovery position.** A recovery position alone counts as moving the members. If an addon adds a player
  to such a queue before their login, the player stays in the old arena.
- **A copy of an offline player needs no connection.** Atlantis keeps the recovery in a `ServerPlayer` that a mod makes to
  edit an offline player. If the mod gives the copy a connection before it loads the data, the save of the copy drops the
  recovery.
- **A `LOG_IN` listener of an addon can run before the recovery.** It then sees the player in the arena. Use the priority
  `LOWEST`, or a `LOG_IN` handler of an occasion, to run after it.
- **Atlantis does not store inventories.** Take a kit back yourself, for example in a `LOG_IN` listener, or in
  `onSentBack` of a type.

#### Occasions that go on after a restart

Register an `OccasionType`, and Atlantis builds the occasion again after a stop or a crash of the server, or a reload of the
addon. The type is a key and a function that builds the occasion from a `CompoundTag`. `Arenas`, `Kits`, `Rewards` and `Fees`
are the code of the addon. `Kits.take` takes only the items of the kit, and `Fees` uses a bank, not the inventory. The example
has no Javadoc on purpose, to keep it short:

```java
@Addon
public final class MyAddon {

    private static final LevelPosition LOBBY = LevelPosition.of("minecraft:overworld", 0.5, 70, 0.5);
    private static final String KIT = "my_addon.kit";
    private static OccasionType match;

    @Addon.Setup
    static void setup() {
        match = OccasionType.register("my_addon:match", MyAddon::build)
                .onSentBack(MyAddon::takeKit)
                .onAbandoned(MyAddon::abandon);
    }

    static Occasion begin(String arena, ServerPlayer first, ServerPlayer second) {
        var data = new CompoundTag();
        data.putString("arena", arena);
        data.putUUID("first", first.getUUID());
        data.putUUID("second", second.getUUID());
        Fees.take(first.getUUID());
        Fees.take(second.getUUID());

        var occasion = match.start(data);
        occasion.addMembers(first, second);
        occasion.teleportAllToStart();
        occasion.forEachMember(MyAddon::giveKit, null);
        return occasion;
    }

    static void score(Occasion occasion) {
        occasion.data().putInt("score", occasion.data().getInt("score") + 1);
        occasion.checkpoint();
    }

    private static void build(Occasion.Builder builder, CompoundTag data) {
        var arena = data.getString("arena");
        Arenas.reserve(arena);
        builder.recoveryPosition(LOBBY).rejoinWindow(Duration.ofMinutes(3))
                .eventHandler(UEvent.LOG_IN, (event, occasion) -> giveKit((ServerPlayer) event.player()), PlayerEventPayload::player)
                .onPlayerRemoved((member, occasion) -> takeKitIfOnline(member))
                .onComplete(occasion -> {
                    occasion.forEachMember(Rewards::give, null);
                    Arenas.release(arena);
                });
        builder.newMoment("countdown").duration(200).startPosition(Arenas.position(arena))
                .onTick(MyAddon::nextWhenOver)
                .build();
        builder.newMoment("fight").duration(6000).timeout(60_000)
                .onStart(moment -> Arenas.openGates(arena))
                .onResume(moment -> {
                    Arenas.openGates(arena);
                    moment.occasion().forEachMember(MyAddon::giveKit, null);
                })
                .onTick(MyAddon::nextWhenOver)
                .build();
    }

    private static void giveKit(ServerPlayer player) {
        if (player.addTag(KIT)) {
            Kits.give(player);
        }
    }

    private static void takeKit(ServerPlayer player) {
        if (player.removeTag(KIT)) {
            Kits.take(player);
        }
    }

    private static void takeKitIfOnline(PlayerReference member) {
        var player = member.entity();
        if (player != null) {
            takeKit(player);
        }
    }

    private static void nextWhenOver(long tick, Moment moment) {
        if (moment.exceededDuration()) {
            moment.occasion().incrementMoment();
        }
    }

    private static void abandon(OccasionType.Abandoned match) {
        Arenas.release(match.data().getString("arena"));
        Fees.giveBack(match.data().getUUID("first"));
        Fees.giveBack(match.data().getUUID("second"));
    }
}
```

After a restart in the fight, the players log in at the lobby and read "Your event continues when all players are back, in
2:40 at the latest." When both are back, they go to the start position, `onResume` runs in place of `onStart`, and the fight
goes on with the time that was left. After a restart in the countdown, the match ends and the players get their fees
back.

- **Register in `@Addon.Setup`,** not in a static initializer. The key starts with the ID of your addon. The factory only adds
  to the builder and must not call `build()`. It runs again after each restart and reload, so it must be safe to repeat: do not
  take a fee in it. A reservation in memory, such as `Arenas.reserve`, is gone after a restart, so make it there again.
- **A moment resumes only with a name and `onResume`.** Make again in `onResume` what is only in memory, such as gates and boss
  bars. Leave it out for a countdown. Do not change the key or the names: the saved occasions have them.
- **Give rewards in `onComplete`,** or complete the occasion in the same call. The checkpoint is gone before `onComplete`, and
  the members leave in the same call, so a reward is never given twice and never with a fee. Do not give rewards in a moment
  that stays open, such as a podium: after a restart in it, the match ends as abandoned.
- **Put the players who paid into `data()` before `start`,** and give the fees back in `onAbandoned`, which runs once. Its
  `members()` are empty after a crash in the tick of the start. Keep the fee outside the player data, because the save of a
  player can be from before it. If the addon gives rewards before the end, look at `moment()` before you give a fee back.
- **Give the kit again in `onResume`, and in a `LOG_IN` handler of the occasion for a late member.** The save of a player can be
  from before the match, so they can come without a kit. Keep in the player data that they have it, as the example does with a
  tag. The tag and the inventory are from the same save, so a relog does not fill up what the player used.
- **`onSentBack` takes the kit back.** It runs for a player whose saved data is from a match that they are not in any more, at
  the login or when the match ends while it waits. Take only what the match gave, not the whole inventory. The player can already
  be in another match, whose kit they must keep. After a normal end, use `onPlayerRemoved`.
- **`data()` is the state of the occasion.** Keep there what the factory and the callbacks need. Atlantis saves it with each
  change of the members or the moment, and every 10 seconds. Call `checkpoint()` after a change that a crash must not lose.
- **No start and no end runs twice.** Atlantis saves a moment before its `onStart`, and the end before `onComplete`. `onEnd` and
  the `onTick` of the last 10 seconds can run again after a crash. Items that a player got after their last save are lost with
  that save, as in vanilla. Each change of a moment writes the file at once, so do not change moments in each tick.
- **The stop of the server is not a logout.** Atlantis saves the occasions after `SERVER_STOPPING`. From then on, an occasion of
  a type gets no ticks and no events. A `LOG_OUT` listener of the addon itself still runs, and Atlantis saves what it changes: a
  member that it removes at a stop is not in the match after the restart. Use a `LOG_OUT` handler of the occasion to remove
  members who leave. In single player, the host logs out before the stop, so that handler still runs for them.
- **An occasion waits for its members** for 2 minutes, or for the time of `rejoinWindow(...)`. If only some are back then, it goes
  on, and the `timeout` of the moment decides about the others. While it waits (`waiting()`), it does not tick and gets no
  events. A member who gets a place in another occasion leaves it. With `Duration.ZERO`, an occasion with members ends at each
  restart. A restart during the wait starts the time again.
- **Do not start the same occasion at each start of the server.** An occasion that resumes would then exist twice. In the
  `SERVER_STARTED` listener, look at `existing()` of the type first: it gives the `data()` of each occasion of the type, also of
  those that Atlantis builds again after the listener. If one cannot go on, `onAbandoned` runs, so start it again there.

  ```java
  if (arenas.existing().stream().noneMatch(data -> data.getString("arena").equals("spawn"))) {
      startArena("spawn");
  }
  ```
- **The arena level can come later.** A transient level is gone after a restart. Create it again in a `SERVER_STARTED` listener:
  the occasion waits for it in the same time. Atlantis does not reset blocks and entities, so do that in `onResume`.
- **An occasion ends instead** if its moment cannot resume, nobody comes back in time, the level is not there, the factory or
  `onResume` throws, or the type is not registered 2 minutes after the start. It also ends if the server crashes in the minute
  after it resumed, because it can be the cause. The log tells the reason, and the members get a text.
- **`onSentBack` and `onAbandoned` need the type.** If the addon is missing when the occasion ends, they do not run, also not
  later. If the file of the checkpoints cannot be read, `onAbandoned` does not run.
- **A reinit or reload** builds the occasion again at the next tick, without a wait. The online members stay where they are, or
  go to the start position if their level is gone. After an unload, or if the setup does not register the type, they go to their
  recovery positions.

## 11. Networking

An addon sends records between its server part and its client part with `de.waterdu.atlantis.network.Network`, on the
channel `atlantis:main`. The messages of an addon go only between the server and a client that has Atlantis and the
addon with the same messages and synced values. For any other client, a send returns `false` and sends nothing.
`player.client()` gives what the client of a player told the server at the join: `hasAtlantis()` and `hasAddon(id)`.

### Messages

```java
public record ClaimReward(String reward) implements AddonMessage {}

public record RewardClaimed(String reward, Text text) implements AddonMessage {}

@Addon.Setup
static void setup() {
    Network.onServer(ClaimReward.class, (player, message) -> ...);
    Network.onClient(RewardClaimed.class, message -> ...);
}
```

Send with `Network.toClient(player, message)`, `Network.toClients(message)`, which returns the number of players that
the message went to, or, on a client, `Network.toServer(message)`.

- **A message is a record that implements `AddonMessage`.** Its components are `boolean`, number types and their
  boxes, `String`, enums, `UUID`, `Text`, `ItemStack`, `ResourceLocation`, `BlockPos`, records, and `Optional`, `List`,
  `Set` and `Map` of these. Set elements and map keys are only boxes of `boolean` and number types, `String`, `UUID`,
  enums or `ResourceLocation`. A component is never `null`: use `Optional`. The build checks each record.
- **The ID of a message** is `<addon id>:<record name in snake case>`. To keep it when the record gets a new name, add
  `@MessageId`.
- **Set the handlers in the setup method.** A server handler runs on the server thread, and a client handler on the
  client main thread. The teardown removes them. An exception of a handler is logged, and the message is dropped.
- **Do not trust a message from a client.** Check that the player can do what the message asks, as for a click
  ([§6](#clicks)). The server removes the click events, hover events and insertions from each `Text` of a client, and
  makes its selector, score and NBT contents literal text. It validates each `ItemStack`, and applies the same rule to
  its texts.
- **A `Text` of a message can go into a config or data file.** The file keeps its colors and translatable parts, and the
  text of a client stays without events there. A method that makes another text, such as `append`, still keeps only the
  plain text. For an admin: an edit of `value` in the file does nothing while `component` is there. To change the text,
  replace the whole object with a string.
- **Keep messages small.** A message to the server is at most 1 MiB, and a message to a client at most 8 MiB.
- **Stay below the rate of a client.** All addons of a client share it: at most 1.25 MiB at once and 256 KiB each second
  after that, and at most 200 frames at once and 100 each second after that (a message takes one frame for each
  32 KiB). One message of 1 MiB can go right after the join, and the next one about 4 seconds later. A new connection
  does not reset the rate. Sends of the server have no rate.
- **Send few item stacks.** The server also limits the time to decode the messages of one client: 300 ms at once, and
  then 30 ms each second (`network_decode_burst_millis` and `network_decode_millis_per_second` in `atlantis.aon`). One
  message gets at most 50 ms (`network_decode_message_millis`). A full shulker box of items with names and lore takes
  about 2 ms on a fast machine, and messages without texts and stacks take almost nothing. Keep the stacks of one
  message below about 300 KB: a larger one can never go on a slow server with the default setting. To name an item that
  the server knows, send its slot or its ID. The server drops a message above a limit, and logs one line for each player
  and minute. A codec of your own item component counts too.
- **After a drop for the time, wait some seconds.** The reason of a failed request tells how many, with the default
  settings 1 to 12. Tries in the meantime cost nothing and do not make the wait longer. If the reason says that the
  message takes too long, send less in one message.
- **Send at most 256 item stacks in one message to the server.** Each `ItemStack` of the message counts, also in lists,
  maps and nested records, and also an empty one, so the number does not depend on how full a chest is. The stacks inside a
  stack, such as in a shulker box, do not count. The server drops a message with more, and a later try with the same
  stacks does not help. To send more, send parts, and let the server join them:

  ```java
  public record StoragePart(UUID storage, int firstSlot, List<ItemStack> stacks) implements AddonMessage {}

  for (var start = 0; start < stacks.size(); start += 256) {
      var part = List.copyOf(stacks.subList(start, Math.min(start + 256, stacks.size())));
      if (!Network.toServer(new StoragePart(storage, start, part))) {
          return false;
      }
  }
  ```

  After `false`, send this part and the later ones again later. Check each part as its own message, because a
  client can leave parts out. A message to a client has no such limit.
- **The clicks of Minecraft have a limit of their own.** The server also limits the time to read the item stacks in
  Minecraft's own click and creative slot packets, on the network thread: 100 ms each second and 2 seconds at once for one
  player (`network_item_packet_millis_per_second` in `atlantis.aon`, `0` turns it off). Above it, the menu gets no click,
  no item changes, and the client gets the container again. One packet that takes more than 500 ms disconnects the player.
  Honest players stay far below it, also with full shulker boxes. The codec of your own item component counts, so keep it
  fast. Give a component with a long list a stream codec (`networkSynchronized`): without one, a list of some thousand
  elements disconnects its player at each click. Packets of other mods are not limited.
- **`false` from `toServer` means that nothing went.** Then `Network.serverHasAddon(id)` tells if a later try can work:
  with `true`, the client is above its rate or the channel is not ready yet, so send again later. With `false`, the
  server does not have the addon with the same messages, or the addon is off there. Nothing goes until the next join, or
  until the server turns the addon on again.
- **`true` means sent, not handled.** The server drops what comes above its own, higher rate and tells nobody. A client
  with this version of Atlantis stays below it. When the player must know the result, use a request.
- **A send at `LOG_IN` can return `false` for a client of the other loader.** A NeoForge client on a Fabric server
  gets the channel some ticks after the join. For the state that a player needs at the join, use a synced value, or
  send again on a later tick while `player.client().hasAddon(id)` is true.
- **After a runtime load of a new addon, the players who were online get nothing of it until they join again:** a send
  to them returns `false`, and their synced values of the addon are not sent. An addon that was on when they joined, and
  that the server unloaded and loaded again, is on for them at once.

### Requests

A request gets a reply from the server. The reply has a type that a message component can have.

```java
public record Balance(UUID account) implements AddonRequest<Long> {}

Network.onRequest(Balance.class, (player, request) -> 5L);
Network.request(new Balance(account)).thenAccept(balance -> ...);
```

- `onRequest` takes a handler that returns the reply. For a reply that comes later, such as from a database, use
  `onRequestAsync`, whose handler returns a `CompletionStage` of the reply:
  `Network.onRequestAsync(Balance.class, (player, request) -> bank.balance(request.account()))`.
- The compiler checks the type of the reply: `5` or a stage in the `onRequest` above does not compile. A `null` reply
  fails the request.
- The future completes on the client main thread. It fails with `AddonRequestException`, whose `reason()` tells if the
  handler ran:

  | Reason | When | What to do |
  |---|---|---|
  | `REFUSED` | The handler refused the request. | Show the message to the player. |
  | `NOT_HANDLED` | Nothing happened: above the rate or the decode time, no channel, the addon is off, the server has no handler, 64 requests of this client still wait for their replies, or the handler said so. | Send again after some seconds if `Network.serverHasAddon(id)` is `true`. If it is `false`, send again only when it is `true`, such as after the next `JOIN_SERVER`. |
  | `UNKNOWN` | The handler possibly ran: 30 seconds without a reply, a closed connection, a reconfiguration of the player (such as for a runtime dimension type), a teardown of the addon, or a fault of the handler. | A request that only reads can go again. For one that changes something, see below. |

- To give the player a reason, throw `AddonRequestException` in the handler. Its message goes to the client, so it must
  hold nothing that the player may not see. Any other exception stays in the server log, and the client gets only "The
  handler of `<id>` failed", with `UNKNOWN`.
- **A handler checks, refuses, and only then changes something.** It gives `REFUSED` (the default) or `NOT_HANDLED` only
  if it changed nothing. After its first change, each failure is `UNKNOWN`:
  `new AddonRequestException(message, Reason.UNKNOWN)`.
- **A request that must not run two times, such as a purchase, never goes again as a new request after `UNKNOWN`.** Use
  one of these patterns:
  - **An ID of its own.** The client makes the ID one time for each purchase, and sends the same ID again. The server
    saves the ID with the purchase, and gives the saved result for an ID that it knows:

    ```java
    public record Buy(UUID purchase, String item) implements AddonRequest<Integer> {}

    Network.onRequest(Buy.class, (player, buy) -> {
        var data = ShopData.of(player);
        var known = data.purchases.get(buy.purchase());
        if (known != null) {
            return known;
        }

        if (data.points < PRICE) {
            throw new AddonRequestException("You need more points.");
        }

        return data.buy(buy.purchase(), buy.item());
    });
    ```

    `buy` takes the points and saves the ID in one step.

  - **A synced result,** for a handler that does its work at once, not in a stage. The server syncs what the purchase
    changes, such as the owned items. After `UNKNOWN`, the client reads the value and sends again only if the item is not
    in it. `Network.serverHasAddon(id)` tells when the value is right:
    - `true`, after a time-out or a fault of the handler: the client is still in the game and kept its values, and no
      `onChange` comes if nothing changed. Wait one second, because a change goes at the end of a server tick. Then read
      `local()` only if `serverHasAddon(id)` is still `true` and no `LEAVE_SERVER` came during the wait. Otherwise, go on as
      for `false`, because `local()` can give the default.
    - `false`, after a reconfiguration, a closed connection or an unload of the addon: wait for the next `onChange` of the
      value, which comes after the next `JOIN_SERVER` or when the addon is on again. Before it, `local()` gives the default.
      `serverHasAddon(id)` can be `true` one tick before the values are there.

    A server that stalls can still handle the first request after the time-out. If a second purchase must never happen,
    use an ID.

### Synced values

A synced value is a value that the server holds and that each client with the addon gets by itself, for example for a
HUD.

```java
public static Synced.PerPlayer<Integer> points;

@Addon.Setup
static void setup() {
    points = Synced.perPlayer("points", Integer.class, 0);
}
```

`Synced.global("season", String.class, "none")` gives one value for all players. The value belongs to the addon that
declares it.

| Side | Per player | Global |
|---|---|---|
| Server | `points.set(player, 10)`, `points.get(player)` | `season.set("winter")`, `season.get()` |
| Client | `points.local()`, `points.onChange(value -> ...)` | `season.local()`, `season.onChange(value -> ...)` |

`get` always reads the server and `local` always reads this client, on each thread and also in single player. `local()`
throws on a dedicated server, and `season.get()` throws on a client that has no server of its own.

**Client code never calls `get` or `set`.** The build fails for each one in the `client` source set, also in a lambda or
a method reference, and also for code that runs only in single player. Read with `local()` there. Only the server sets a
value, so put that code in `main`. The build does not find a method of `main` that calls `get` or `set` for client code.

- **Declare each value in the setup method, in a static field that is not final.** A reload runs the setup method
  again, and a handle of the old code does nothing.
- **The name is a string constant and the type is a class literal,** each given directly or through a local variable
  of the same method that is set once. A lambda is a method of its own: give it a `final` variable in Java, or a
  `const val` in Kotlin. The schema of the addon reads them from its code, and refuses a declaration that it cannot read.
  The build fails for such a declaration too, and names its line. So a helper method cannot take the name or the type as
  a parameter. A Kotlin `inline` function can, if Kotlin code calls it with a constant and a class literal.
- **The types are those of message components.** A generic type goes in a record: declare the record class. Arrays
  are not supported: use a `List` in a record.
- **Set a new value; do not change a value after it was set.** The server sends the changes at the end of each tick,
  and only the last value. A new connection gets every value, defaults included. The values of a player go when the
  player logs out.
- **A reconfiguration sends every value again.** The client forgets its values when the server reconfigures the player
  or a proxy moves the player. `local()` then gives the default until the values come after the login, and `onChange` runs
  for each value, also for one that did not change.
- **Draw from `local()`, not from a copy that `onChange` keeps.** The listeners do not run when the client forgets its
  values, so a copy stays old, for ever on a server without the addon.
- **An unload of the addon on the server tells the clients,** and so does a reload whose setup fails. At the end of the
  tick, each client forgets the values of the addon without a call of `onChange`, `local()` gives the default, and
  `Network.serverHasAddon(id)` is `false`. When the addon is on again, every value comes again, and `onChange` runs for
  each. A reload that works does not turn the addon off.
- **Remove a listener that ends before the addon,** such as the listener of a screen: `onChange` returns a
  `Synced.Listener` with `remove()`. The teardown removes the others.

A hotswap or reload that changes the messages or the synced values of an addon is refused. Restart the server.

## 12. Pokémon mods

`Mods.pokemon()` returns the `PokemonDelegate` of the installed Pokémon mod. Its wrappers (`UPokemon`, `UParty`,
`UBattle`, `UTrainer` and others) work the same on Pixelmon and Cobblemon.

- **Wrappers are views.** Each lookup returns a new wrapper, so do not compare wrappers with `==`. Compare their
  `uuid()`. Pokémon that come from Showdown text get a new UUID each time, so compare their Showdown text.
- **Find species with `Mods.pokemon().species(name)` and `hasSpecies(name)`.** They take each spelling that a player
  types or that a list shows (`Mr. Mime`, `mr_mime`, `Nidoran♀`, `Ho-Oh`) on both mods. To compare species names
  yourself, compare `SpeciesNames.key(name)`.
- **Write custom data with `editPersistentData`.** `pokemon.editPersistentData(tag -> tag.putBoolean("sold", true))`
  marks the Pokémon for the save. `persistentData()` is for reads: Cobblemon does not save a change to a tag that the
  addon kept.
- **`party.remove(...)`, `party.set(...)` and the same methods of the PC recall the Pokémon that leaves** and take its
  owner, so `party.remove(pokemon)` and then `pokemon.spawn(...)` releases it. Call them on the server thread.
  `spawn(...)` gives `null` when the level refuses the entity. In a `POKEMON_EVOLVE_PRE` listener, spawn it one tick
  later, because Pixelmon takes the entity that it knew out of the world after the listeners.
- **`add(...)` does not move a Pokémon.** Remove it from its old storage first, such as `party.remove(pokemon)` and then
  `pc.add(pokemon)`. Without the removal, both storages save it, so the player has it twice.
- **Store a Pokémon as `StoredPokemon`**, in configs and in data files: `StoredPokemon.of(pokemon)`, `actual()`, and
  `set(pokemon)` after a change. It keeps the saved data also while the mod cannot read it, for example because a data
  pack with its species is missing. Then `isReadable()` is `false` and `actual()` gives a placeholder, which is never
  saved. A field of type `UPokemon` has no such protection: one Pokémon that the mod cannot read makes the read of the
  whole file fail until an admin repairs it. To read a tag or JSON yourself, use `Mods.pokemon().parsePokemon(...)`,
  which throws. `pokemonFromTag` and `pokemonFromJson` give a placeholder, so never save their result.
- **A cancelled `POKEMON_HELD_ITEM_PRE` keeps all items where they are**, on both mods. `payload.setItem(stack)` gives the
  Pokémon a copy of another item, and the offered item is used up. A listener can close the screen or change the
  inventory: the change is then refused if the offered item or the held item moved. On Pixelmon, a listener must not
  take the offered item from the player itself, also not in a listener of Pixelmon's own `HeldItemChangedEvent.Pre`: the
  change is refused, and the item that it took is gone. On Cobblemon, the event also fires when a Pokémon picks up an item
  from the ground. The Pokémon tries a cancelled pick-up again at each tick, so send no message there without a limit. A
  change of a cosmetic item has no event.
- **Store your own types, not the types of the mod.** AquaGyms stores types as its `TypeHelper` enum, and converts
  from `UElementalType.name()`.
- **Name Pokémon items with `PokemonItems`.** Never type the ID of a mod item. Each constant knows its ID in
  Pixelmon, its ID in Cobblemon and a vanilla item that takes its place when the installed mod does not have it, and a
  unit test of Atlantis checks the IDs against both mods. Use `configurable()` for a config default (it is written
  with the ID of the mod that is installed then), `stack()` or `item()` for a button, `id()` for an ID in a command or
  a file, and `isFallback()` when the code must know that the real item is not there, such as before it bans an item.
  AquaGyms' `EliteFour` and `BattleRulesAG`:

  ```java
  private ConfigurableItemStack displayItem = PokemonItems.THUNDER_STONE.configurable();

  private void ban(PokemonItem item, ItemBan.Scope scope) {
      if (!item.isFallback()) {
          this.itemBans.add(new ItemBan(item.id(), scope));
      }
  }
  ```

  For a whole group, such as every medicine for a limit on healing items, use `PokemonItems.medicine()`;
  `pokeBalls()`, `battleItems()`, `gems()`, `zCrystals()`, `berries()` and `badges()` give the other groups.
  Only for an item that `PokemonItems` does not list, make your own with the same type, in a constant of the addon:
  `PokemonItem.of("pixelmon:shiny_charm", null, "minecraft:paper")`. `PokemonItems.namespace()` is for an ID that an
  owner types without a namespace, such as a held item in a rule.

### Battles

```java
var settings = BattleSettings.builder()
        .levelCap(50).raiseToCap(true)
        .format(UBattleFormat.SINGLES)
        .teamSize(6)
        .clauses(List.of("species_clause"))
        .fullHeal(true)
        .experience(false)
        .cloneTeams(true)
        .build();

var trainer = Mods.pokemon().spawnTrainer(level, position, yaw, Component.literal("Lt. Surge"));
trainer.setTeam(team);
trainer.setSkin("SomePlayerName");

Mods.pokemon().startTrainerBattle(player, chosenTeam, trainer, new TrainerSettings("tactical", null), settings)
        .thenAccept(battle -> {
            if (battle == null) {
                // The battle did not start.
            }
        });
```

- **Teams.** A `null` team is the real party of the player. A list can hold Pokémon from the PC, or Pokémon from
  Showdown text that exist nowhere. Set `cloneTeams(true)`, or `cloneTeam(side, true)` for one side, so that the
  battle does not change the originals. Side `0` is the first player of `startPlayerBattle` or the player of
  `startTrainerBattle`; side `1` is the second player. A trainer always battles with copies.
- **Full heal.** `fullHeal(true)` heals the Pokémon that fight. On a side with copies, only the copies are healed. On a side
  without, the real Pokémon are healed for good before the battle, and have the damage of that battle after it. There is
  no second heal at the end.
- **Team selection.** With `teamSelectTime` above `0` and no given teams, Pixelmon's selection screen opens first. All
  settings, also `cloneTeams`, `teamSize`, `format` and `teamPreview`, apply to the selected Pokémon. The screen shows no
  timer, so give the players at least 10 seconds: a shorter selection that runs out logs a warning.
- **Experience with copies.** A copy earns the experience, not the real Pokémon. To level the real Pokémon of a side,
  set `experience(true)` and `keepExperience(side, true)`. When the battle ends, each real Pokémon gains what its copy
  earned, with the level-ups, moves and evolutions of the mod, and nothing else of the copy goes back. The rules of the
  mod for experience apply (for example Cobblemon's `allowExperienceFromPvP`). With a level cap, Pixelmon gives no
  experience, and Cobblemon gives none when Pokémon are raised to the cap.

  ```java
  var settings = BattleSettings.builder()
          .cloneTeams(true)
          .experience(true)
          .keepExperience(0, playersLevel)
          .keepExperience(1, leadersLevel)
          .build();
  Mods.pokemon().startPlayerBattle(challenger, team, leader, leaderTeam, settings);
  ```
- **Futures.** A battle start returns `CompletableFuture<@Nullable UBattle<?>>`. It completes with `null` when the
  battle does not start, for example because a player is in a battle, a clause fails or a listener cancels it. Start
  battles on the server thread: then the future is complete when the call returns, on both mods (from Atlantis
  10.0.0). On Pixelmon with a team selection screen, it completes after the selection. If the selection stops first, it
  completes with `null`: when a player does not confirm in `teamSelectTime`, when either player logs out, when the
  battle cannot start after the selection (a player is in another battle, or a listener cancels the start), and when the
  server stops. If a player has too few usable Pokémon for the format, no screen opens. It never stays incomplete, so an
  addon needs no timer of its own for it. Check `hasDisconnected()` in the callback.
- **Know your battles.** Do not put NBT markers on entities to find your battles later. Keep a map in memory: put the
  challenger in a pending map before the start, move it to an active map with the key `battle.id()` in
  `POKEMON_BATTLE_START_POST`, and remove it in `POKEMON_BATTLE_END`. See AquaGyms' `GymBattles`. Remove the pending
  entry on each path where the start fails, or the next battle of the player counts as one of yours.
- **Results.** `BattleEventPayload.End.results()` gives each participant victory, defeat, draw or flee. Decide the
  outcome from `reason()` (`BattleEndReason`) first, then from the results:

  | `reason()` | Meaning | `cause()` |
  |---|---|---|
  | `NORMAL`, `CAPTURE` | The battle ended by its rules. Use the results. | `null` |
  | `FORFEIT`, `FLEE` | A side forfeited or fled. | The UUID of a participant of that side, or `null` for a flight with more than one player |
  | `DISCONNECT` | A player left the server or reconfigured. | The UUID of the player |
  | `DEATH` | A player or a trainer died. | Its UUID |
  | `COMMAND` | Abnormal (`isAbnormal()`): a command, a mod or an addon ended it with no winner. | The UUID of the player who ran the end battle command of the mod (`/endbattle`, `/stopbattle`), or `null` |
  | `SERVER_STOP`, `ERROR`, `OTHER` | Abnormal (`isAbnormal()`): treat the battle as if it did not occur. | `null` |

  Compare the cause with `participant.uuid()`, or use `isCause(participant)`, `causeParticipant()` and
  `result(uuid)`. Do not check the connection of a player yourself: Atlantis finds the player who left also when the
  mod ends the battle before the player is marked as disconnected (Cobblemon on Fabric). When the reason is not
  `NORMAL` or `CAPTURE`, the mods give draws, and Pixelmon can give results by health if its config says so. To
  treat the end battle command of a participant like a forfeit, compare the cause of a `COMMAND` end with the
  participant: `payload.reason() == BattleEndReason.COMMAND && challenger.equals(payload.cause())`. Do not listen to
  `UEvent.COMMAND` for it. The cause can be an operator who does not take part.
- **Ending battles.** `battle.end()` ends a battle with no winner (`COMMAND`); `battle.end(BattleEndReason.X)` gives
  another reason. `Mods.pokemon().battles()` lists the battles that run, and
  `Mods.pokemon().endBattles(battle -> myBattles.containsKey(battle.id()), BattleEndReason.SERVER_STOP)` ends yours
  in one call. The end event fires before the call returns, also in a `SERVER_STOPPING` listener, so record the end
  in the `POKEMON_BATTLE_END` listener only, not in a second path for the stop. Right after `SERVER_STOPPING`, Atlantis
  ends every battle that still runs with `SERVER_STOP`, before the data of the players is logged out.
- **NPC messages.** The NPCs of both mods have no fields for greeting, win or lose text. Send these as chat messages
  at the start and the end.
- **Right-clicks on trainers.** `spawnTrainer` makes an NPC with no interactions. Use `PLAYER_INTERACT_ENTITY` to
  start a challenge.

### The flow of a battle

An addon that starts battles with fees, teleports and NPCs must leave nothing behind on any path. AquaGyms'
`gym/queue/BattleStarts` and `gym/BattleWatcher` obey these rules:

- **A start is a set of phases, and each phase runs once.** Keep one state object for each start, with its phase:
  AquaGyms' `BattleStart.Phase` is `PAYING`, `WAITING` or `STARTING`. Do not call one method again with flags that tell
  how far it got.
- **Check before any side effect.** First check all that can refuse the start: both sides online and not in a battle,
  the challenge still live, the arena free, the teams valid. Then fire the cancellable start event. Then take the fee,
  as the last step.
- **Each failure after the fee gives the fee back,** through one refund method. Pay a share of the fee to the leader
  only after the battle started.
- **Reserve the arena at the match,** and release it at each exit: a failed start, a challenge that ends, a battle
  that ends. AquaGyms counts a reservation only while its challenge or start is live, so no exit can forget it. A
  reserved arena is in use for the queue and for a delete.
- **Save where a player stood once,** before the first teleport. Teleport back only a player whom the flow teleported.
  A player who is offline then goes back at the next login.
- **Each wait has a way out.** A start that waits for the economy or for the team selection of Pixelmon stops when a
  side logs out, when the addon is torn down, and after a time limit. Each stop gives the fee back. If the battle of a
  stopped start starts after all, end it at once.
- **The end of a battle has one cleanup path, and it always runs.** Put it in `finally`: give the fee back or pay it,
  fire the end event, remove the NPC, teleport both sides back, and save. Fire the end event before the NPC goes, so
  that listeners still find it:

  ```java
  private void end(GymBattles.Context context, @Nullable Ending ending) {
      var data = context.data();
      var stopped = ending == null || ending.reason() == BattleEndReason.SERVER_STOP;
      GymResult result = null;
      try {
          result = ending == null ? null : this.result(data, ending);
          this.record(context, data, result);
      } catch (RuntimeException e) {
          TridentLogger.error("Unable to record the end of a gym battle", e);
      } finally {
          this.finish(context, data, result, stopped);
      }
  }
  ```

  `Ending` holds what the end event said: the reason, the side of the cause and the results. A `null` ending is a
  battle that ends without an end event, such as at a teardown.
- **One table gives the outcome.** Map `reason()`, the side of `cause()` and the results to the outcome in one pure
  method with a unit test, such as AquaGyms' `BattleOutcome.of(...)`. Decide each case for each side: a disconnect, a
  death, a flight, a forfeit, the end battle command, and a server stop. Decide the death of an NPC too: if it gives
  the player the win, a player can win by killing the NPC. A server stop, and an end whose data is gone, give no
  winner and the fee back.

### Showdown text

`ShowdownFormat.read(Mods.pokemon(), text, formAliases)` reads Showdown team text into `UPokemon`s on both mods. It
finds species, abilities, moves, natures and balls by more than one spelling (`Swords Dance`, `swordsdance`,
`swords_dance`). `formAliases` maps Showdown formes to the form names of the mod where they are different, such as
`alola` to `Alolan`. It finds held items by ID in the namespace of the mod (`Choice Scarf` is
`cobblemon:choice_scarf`).

### Features that only one mod has

Check `Mods.pokemon().supports(PokemonFeature.X)`, and give the addon a fallback:

| Feature | Pixelmon 9.4.2 | Cobblemon 1.8.3 |
|---|---|---|
| `TRAINER_BATTLES`, `LEVEL_CAP`, `RAISE_TO_CAP`, `BATTLE_AI`, `IN_BATTLE_CLAUSES` | yes | yes |
| `TEAM_PREVIEW` | yes | no (Cobblemon ignores requests for team preview) |
| `TEAM_SELECTION_SCREEN` | yes | no |
| `TURN_TIMER` | yes | no |
| `BOSS_TIERS` | yes | no |
| `BATTLE_GIMMICKS` (mega, dynamax) | yes | no |

The lists of options come from the mod: `trainerAIs()` (Pixelmon AI IDs such as `tactical`; Cobblemon skill levels `0`
to `5`), `bossTiers()`, `battleGimmicks()` and `battleClauses()` (the datapack rules of Pixelmon, such as
`species_clause` and `ban/baton_pass_clause`; the `TeamClause` set of Atlantis on Cobblemon).

### Cobblemon 1.8

- `PokedexEntryProgress` is `UNREGISTERED`, `SEEN` or `OWNED`.
- `BATTLE_ENDED` fires for each type of end. `BATTLE_VICTORY` fires after the battle closes.
- The `BattleFormat` constants are shared. Always `copy(...)` them before you change rules or `adjustLevel`.
- `pvn` does not check if the NPC is in a battle, and with `adjustLevel` it changes the real Pokémon of the NPC.
  Atlantis gives the NPC new copies for each battle.

### When a feature is missing

Add it to Atlantis: a method on `PokemonDelegate` or on a wrapper, with the implementations in
`neoforge/.../mod/impl/pixelmon/` and `common/.../mod/impl/cobblemon/`. Check the real API with `javap` or a
decompiler (Vineflower is in the Gradle cache, from Loom), not from memory. Both mods changed much between versions.

An addon *can* compile against Pixelmon as a last step, but this breaks easily. The bootstrap of Atlantis loads each
annotated class on each loader, so a `@Bootstrapped` or config class that touches Pixelmon crashes Fabric. Also, the
events of Pixelmon need the NeoForge bus API to compile. If you must do this, keep the Pixelmon code in a separate
package with no Atlantis annotations, behind an interface, and enter it only after `Mods.isPresent("pixelmon")`.

## 13. Minecraft 1.21.1

- **Items have data components, not NBT.** Use `stack.get(DataComponents.CONTAINER)` and `BUNDLE_CONTENTS`, or
  `Mods.pokemon().containedItems(stack)` for bags and boxes. Skulls use `DataComponents.PROFILE`.
- **Make a `ResourceLocation`** with `ResourceLocation.parse`, `fromNamespaceAndPath` or `tryParse`.
- **Use `BuiltInRegistries`** for vanilla registries.
- **Persistent data of entities.** `Entity.getPersistentData()` is only on NeoForge. Use
  `EntityUtils.persistentData(entity)`, which works on both loaders.
- **Nullable.** `javax.annotation.Nullable` is not on the classpath. Use `org.jspecify.annotations.Nullable`.

## 14. Mixins

Use events first. If you need a mixin:

- Write it against Mojang names. There is no refmap, and Atlantis remaps the jar on Fabric production servers.
- Put a mixin that targets a client class in the `client` source set and in the `client` list of its config. The
  build fails if a class of the `client` source set is in the `mixins` or `server` list, because a dedicated server
  does not have it.
- List the config in `mixins` in `addon.json`. A mixin can target nearly any class, also a class that loads before mods
  are constructed. The classes that Trident's discovery loads itself (Trident, its logger, the bootstrapper, ClassGraph
  and some other Atlantis classes) get no mixins.
- A handler can run before the `@Addon.Setup`, on both loaders. It must work without the state that the setup method
  makes.
- On NeoForge, the universal Atlantis jar registers the configs before the game loads. `atlantis-neoforge` cannot.
  The universal jar leaves these configs to Trident, and Atlantis logs each one:
  - a config whose `parent` is not an early config of the same addon, also a config in a loop of parents
  - a config with `injectors.injectionPoints` or `injectors.dynamicSelectors`
  - a config with a `minVersion` above the running Mixin, or a `requiredFeatures` entry that is not active
  - a config with a `compatibilityLevel` that Mixin does not know or cannot change to, or that the Java or the ASM of
    the server does not support, such as `JAVA_22` on Java 21
  - a config with a value of a JSON type that Mixin cannot read, such as `"mixins": "X"`, or with the key `logger`
  - a config whose values the locator fails to check, such as a `minVersion` with a part above 32767
  - a config that the locator cannot read or copy

  Such a config applies only to classes that load after mods are constructed, or not at all: for an earlier target,
  Mixin fails with "loaded too early". A config that Mixin cannot create, for example because the jar does not have it or
  its JSON is not valid, is left out with an error that names the addon, the config and the cause. The other configs and
  the game still load.
- With `"required": true`, a mixin of the config that cannot apply at the launch (its class is missing or not valid, its
  target loaded too early, or a required injector fails) stops the game with Mixin's error, on both loaders, as for a
  mod. Use it for an addon that cannot work without its mixins. With `false`, the game starts without that mixin, and
  only Mixin's error is in the log. Use it only for mixins that the addon can miss. In both cases, a target that does
  not exist gives only a warning of Mixin, and a runtime load, reload or hotswap refuses a mixin class that is missing or
  not valid.
- Put the ID of the addon in the name of each config, such as `example.mixins.json` for `example`. If two addons, or an
  addon and a mod, use one name, only one of the configs applies.
- Use `@Accessor` and `@Invoker`. There are no access wideners.
- Reflection that finds Minecraft members by name breaks on Fabric production, because only references in bytecode
  are remapped.

## 15. Testing

Test on each combination that the addon supports: Fabric + Cobblemon, NeoForge + Pixelmon, NeoForge + Cobblemon. A
addon that compiles is not tested.

**Unit tests.** Put JUnit 5 tests in `src/test/java` and run `./gradlew test`. The addon plugin adds JUnit and gives
the tests the classpath of the main code: Atlantis and Minecraft. Test logic that needs no server, such as rules,
parsers, the shape of data and pages. The tests run without mixins, so methods that Atlantis injects into Minecraft
classes (such as `player.audience()`) do not exist there. Code that reads registries, items or the configs of Atlantis
must call `AddonTesting.bootstrap()` first (see "Pages in unit tests").

**What to unit test.** Put each rule that decides something in a method that takes plain values and changes nothing,
and test each case. AquaGyms tests the outcome table of its battles (`BattleOutcome.of`), the join rule of its pages
(`JoinState.of`), its ID rules (`Ids`), the team slots of its pages, cooldowns and fees:

```java
@Test
void aRefusalWinsOverAnOpenLeader() {
    assertEquals(JoinState.ON_COOLDOWN, JoinState.of(EnumSet.of(JoinState.ON_COOLDOWN), false, true, true));
    assertEquals(JoinState.IN_RUN, JoinState.of(EnumSet.of(JoinState.IN_RUN), true, true, true));
}
```

Also test:

- the shape of the data that Gson reads and writes, also from a file without some keys;
- that each lang entry that the code picks by a name, such as a unit of time, exists;
- the requirements of the command tree for each permission level, and that `VanillaArguments.nonVanilla(root)` is
  empty;
- each page, with `AddonTesting.buttons(...)`.

The requirements of an `AddonCommand` (`requires(node, default)`, `Permissions.check(CommandSourceStack, ...)`) work in
unit tests for sources that are not players. Make a `CommandSourceStack` with a permission level, or with a mock
`MinecraftServer` as its source and level 4 for the console, and test the node with `canUse(source)` or run the
command with a `CommandDispatcher`. A player source needs a player object, which unit tests do not have.

**Pages in unit tests.** Build the pages of the addon, editor pages too, with
`de.waterdu.atlantis.testing.AddonTesting`:

```java
@BeforeAll
static void bootstrap() {
    AddonTesting.bootstrap();
}

@Test
void aGatedPageBuildsForAPlayerWithTheNode() {
    var allowed = AddonTestingTest.names(new Gated(), AddonTesting.operator());
    var denied = AddonTestingTest.names(new Gated(), AddonTesting.player());

    assertThat(allowed).contains("Amount", "Icon", "Go Back").doesNotContain("No Permission");
    assertThat(denied).containsExactlyInAnyOrder("No Permission", "Go Back");
}

@Test
void theTestPokemonModGivesTheFeaturesOfTheTest() {
    assertThatThrownBy(Mods::pokemon).isInstanceOf(IllegalStateException.class);

    AddonTesting.pokemon().supports(PokemonFeature.BATTLE_AI).trainerAIs("one", "two");
    PokemonDelegate pokemon = Mods.pokemon();

    assertThat(pokemon.supports(PokemonFeature.BATTLE_AI)).isTrue();
    assertThat(pokemon.supports(PokemonFeature.BOSS_TIERS)).isFalse();
    assertThat(pokemon.trainerAIs()).containsExactly("one", "two");
    ...
}
```

These come from Atlantis' `AddonTestingTest`. `Gated` is a `SettingsPage` with `requires(...)`, a number and an item,
and `AddonTestingTest.names(page, player)` gives the plain names of `AddonTesting.buttons(page, player)`.

| Call | Gives |
|---|---|
| `AddonTesting.bootstrap()` | the registries of Minecraft (`SharedConstants`, `Bootstrap`), and a mod loader of Atlantis without a server. Call it before anything else; a second call does nothing. |
| `AddonTesting.player(nodes...)` | a test player without an operator level: the given nodes, and the nodes whose default is `ALL`. Each test player has a name, such as `Player1`, and Atlantis player data, so `skull()` gives a head with its name and UUID. |
| `AddonTesting.operator(nodes...)` | a test player at operator level 4: the given nodes, and every node whose default is not `NONE` |
| `AddonTesting.buttons(page, player)` | the buttons of a page, as the page builds them for the player |
| `AddonTesting.deny(player, nodes...)`, `AddonTesting.allow(player, nodes...)` | take nodes from a test player whatever their defaults, or give them (and end a deny), for example after a page is built |
| `AddonTesting.click(page, player, button)`, `click(page, player, button, mouse, style)` | clicks a button as a server does: the page checks the click first (the gates of an editor page), then the click handlers run. `false` if the page refused it. `Click.buttons()` is `null`, so a handler that changes the shown page fails here. |
| `AddonTesting.waitToOpen(player, page)` | makes a page wait to open for a test player, as `AtlantisUI.open(player, page, true)` does on a server, so `waitingPage`, `isOpenOrWaiting` and `dropWaiting` find it. The page never opens. |
| `AddonTesting.navigationInChest(page, player)` | the navigation buttons that a page puts in its chest rows; empty for a page that keeps its navigation below the chest |
| `AddonTesting.pokemon()` | a Pokémon mod for `Mods.pokemon()`, without features: `.supports(features...)`, `.supportsAll()`, `.trainerAIs(...)`, `.bossTiers(...)`, `.battleGimmicks(...)`, `.party(player, pokemon...)`, `.pc(player, pokemon...)`. Each call starts from none, with an empty party and PC for each player. Other methods throw. |
| `AddonTesting.noPokemon()` | no Pokémon mod again: `Mods.pokemon()` throws |
| `AddonTesting.configs(classes...)` | the configs of the addon in memory, each with a new default instance, and their mods ready: `CONFIG.get(...)`, `all(...)`, `loadedData(...)`, `isLoading()` work as on a server. No file is read or written. A second call of a class starts it from its defaults. |
| `AddonTesting.put(instance)` | adds data (`Data`) to its config, or replaces a config such as the settings. Returns the instance. |
| `AddonTesting.text(entry, text)`, `text(entry, message)` | changes the text of a lang entry, such as `Strings.Page.Previous`, until `clearConfigs()`. The other entries keep their defaults. Needs no `bootstrap()` and reads no lang file. |
| `AddonTesting.playerData(player, data)` | gives the data the UUID and the name of the test player and puts it, so `CONFIG.loadedData(Player.class, uuid)` gives it |
| `AddonTesting.beginLoad(modId)` | a load of the configs that the test ends with `complete()` or `fail()`. Until then `CONFIG.isLoading()` gives `true` and `CONFIG.loaded()` is not complete, so a test checks what waits for the files. Call it after `configs(...)`. |
| `AddonTesting.clearConfigs()` | gives each mod of `configs(...)` and `beginLoad(...)` the configs, the ready state and the load state that it had before the first call, also Atlantis. An addon is then loading again, as before its first load. The texts of `text(...)` go back too. Call it after each test. |
| `AddonTesting.legacyCodes(clazz)` | the legacy codes (`&c`, `§l`, `&#FF0000`) in the defaults of a config class, by field name; empty when every default uses tags. `&&` is not a code. Needs no `bootstrap()`. |

| Need | In a test |
|---|---|
| The head of a player | Make the player with `AddonTesting.player()`; `skull()` gives a head with its name and UUID. Any other UUID gives a plain head. |
| A party or a PC | `AddonTesting.pokemon().party(player, pokemon...)`, `.pc(player, pokemon...)` with your own `UPokemon` objects, for example Mockito mocks. They are empty until set, and `pokeBallItem` gives a snowball. |
| Configs of Atlantis | `AddonTesting.configs(de.waterdu.atlantis.Settings.class)` works. `clearConfigs()` gives Atlantis back its state, so later tests see the defaults again. |

A page takes its players as `PlayerReference`, so it builds in a unit test (see
[Players on pages](#players-on-pages)).

**Pages that read the configs of the addon.** Register the configs in `@BeforeEach`, put the data of the test, and
build the page. AquaGyms' `PageTests` registers the configs, and `ListPagesTest` builds the badges page:

```java
public static void setUp() {
    AddonTesting.bootstrap();
    AddonTesting.configs(Settings.class, Catalogue.class, Menus.class, Payouts.class, Gym.class, EliteFour.class, Player.class);
    TestState.install();
}

public static void tearDown() {
    TestState.remove();
    AddonTesting.clearConfigs();
}
```

```java
@BeforeEach
void setUp() {
    PageTests.setUp();
    this.viewer = AddonTesting.player();
    PageTests.data(this.viewer);
}

@AfterEach
void tearDown() {
    PageTests.tearDown();
}

@Test
void thePageButtonsOfTheBadgesShowOnlyWhereAPageIsAndTakeTheirNamesFromTheLangFile() {
    var data = PageTests.data(this.viewer);
    var gym = AddonTesting.put(TestFacilities.gym(Config.catalogue()));
    for (var i = 0; i < 61; i++) {
        data.badges().add(new Badge(gym.gymData().getFirst(), "Brock", "?"));
    }
    PageTests.rows(Menu.BADGES, 6);

    var buttons = PageTests.check(new BadgesUI(this.viewer), this.viewer);
    ...
    assertEquals(List.of(1), previous);
    assertEquals(List.of(0), next);
}
```

`PageTests.data(player)` is `AddonTesting.playerData(player, new Player())`. `PageTests.check(page, player)` builds
the buttons with `AddonTesting.buttons(page, player)` and asserts that `AddonTesting.navigationInChest(page, player)`
is empty, that no two buttons share a slot, that each navigation button is at `previousPage()`, `back()` or
`nextPage()`, that each action is at its column of the action row, and that each other button is in the chest rows.

**Lang texts in a test.** Each entry gives its default in a unit test. To change a text, call
`AddonTesting.text(entry, text)`; `AddonTesting.clearConfigs()` after the test gives the default back. tine-example's
`PlayersPageTest`:

```java
@Test
void thePageButtonsShowOnlyWhereAPageIsAndTakeTheirNamesFromTheLangFile() {
    ...
    AddonTesting.text(Strings.Page.Previous, "<blue>Back a Page");
    ...
}
```

The configs use the annotation of each class for the mod, and ignore its storage and storage provider. Set up
yourself what the addon makes in its `@Addon.Setup` or at server start, such as a queue or a battle watcher in a static
field, and the work that runs after a read, such as filling in missing defaults.

What Atlantis fakes after `bootstrap()`: `ServerUtils.server()` is `null` and the registries of the server are empty;
`ConfigurableItemStack.stack()` gives the item and the count of an item string, without the components that need the
registries of a server (an unknown item, such as an item of a Pokémon mod, is air); `CONFIG.orElse(...)` and the
settings of Atlantis give their defaults; the config directory is a temporary directory; the gates of pages and fields
(`requires(...)`, `player.permission(...)`) check the nodes of the test player. Still not there: online players,
levels, entities, battles and the mixins of Atlantis. An editor page can also bind to a config object of the test with
`Binding.target(object, () -> {})`, without `configs(...)`.

**Runs with a Pokémon mod.** Select the cells of the mods (see [Dev runs](#dev-runs)): NeoForge × Pixelmon, NeoForge ×
Cobblemon and Fabric × Cobblemon, and their Arclight cells for hybrid servers. Start the server run of a cell, wait for
`Done`, then start the client run of the same cell. The client has the same mod.

**Check at least this:**

- The addon loads (`♆ Loaded 1 addon`), and its configs have defaults for the installed mod.
- Each command, permission and menu works. Chat input works, and normal chat works after it.
- Each type of battle starts and ends: normally, by forfeit, by flight, by command, by disconnect, by death and by a
  server stop. The addon handles each end.
- A side logs out in each phase of a battle start, and during the battle. Fees go back, and players go back.
- A reload during a battle, during a battle start, and while a page or a chat prompt is open. A teardown
  (`/atlantis trident reinit <id>`) while a battle and a battle start run.
- Config files of an older version load with defaults for the missing keys. A data file that fails to read keeps the
  references to its data.
- Options that the mod does not support are disabled.
- On a Fabric production server, Atlantis remaps the jar when it first loads it (`config/atlantis/trident/.cache`).

**Production servers.** The dev runs load the addon as the dev addon (`-Datlantis.trident.dev`), from its folders or its
jar, not from `mods/` or `config/atlantis/trident/` as a production server does. Before a release, start the addon
on a production server of each loader. One Atlantis jar serves both: build it in the Atlantis repository with
`./gradlew universalJar` (`build/libs/atlantis-<version>+<mc>.jar`), and put it and the addon file in `mods/`, as
`<name>-<version>.addon` from `./gradlew addonFile` (see [Where the addon file goes](#2-project)). Fabric also needs Fabric API in `mods/`. Look for
`♆ Loaded 1 addon` and the setup method's log line, check that the loader logs no line about the addon file, and check that
`/atlantis trident list` shows the addon `from mods/<name>-<version>.addon`. Fabric's mod list in the log
shows Atlantis once, as `atlantis`, with its classes in the nested library `de_waterdu_atlantis_atlantis-fabric`. The
dev servers of Atlantis load Atlantis from the class path, so there put the addon in `config/atlantis/trident/`.

**Clients of the other loader.** These four cases work, and stay working with any addon that obeys
[Clients of every loader](#clients-of-every-loader):

| Server | Client |
|---|---|
| Fabric + Atlantis + addons | NeoForge, without Atlantis or with it |
| NeoForge + Atlantis + addons | Fabric (with Fabric API), without Atlantis or with it |

Vanilla clients and clients of the same loader join too. A mod with content on the server, such as a Pokémon mod,
decides for itself which clients can join; Atlantis cannot change that. To check an addon, join each production server
with a client of the other loader without Atlantis, and run a command of the addon. Use `online-mode=false` on a test
server only. A dev client joins at start with `--quickPlayMultiplayer 127.0.0.1:<port>`, as the client runs of the
addon plugin do. Use `127.0.0.1`, because `localhost` can resolve to IPv6, which the server does not listen on.

## 16. Review checklist

- [ ] Vanilla clients and clients of each loader can join: the addon sends only vanilla packets and its own messages,
  adds no registry entries or channels, and its commands use only argument types of Brigadier and Minecraft
  ([§1](#clients-of-every-loader)).
- [ ] `addon.json` is correct, and constants in Java are literals. No code checks that Atlantis is installed. Logs go
  through `TridentLogger`, without the name of the addon ([§2](#2-project)).
- [ ] Listeners, commands and placeholders register in the setup method, and no code reads configs while commands
  register. State is made in the setup method and cleared in the teardown method, which also ends the battles and flows
  of the addon with refunds. Threads come from `AddonContext`. Work for a server stop is in a `SERVER_STOPPING` listener
  ([§3](#3-lifecycle)).
- [ ] Page builds only read. Data that the pool reads is in concurrent collections. Nothing blocks the server thread,
  downloads have time limits, and code handles `null` from `CONFIG.loadedData`. Schedules that must last through a
  restart store the wall-clock time ([§3](#threads)).
- [ ] The economy is optional and asynchronous. Failed economy futures are handled, and a page asks for a balance
  once ([§4](#4-configs-and-data)).
- [ ] The addon has no loading flag of its own. It repairs its configs when a load completes, not in `READ_CONFIG`. A
  lookup that gives nothing removes nothing, and code that holds data across calls keeps IDs, not objects
  ([§4](#loading-and-reloading)).
- [ ] A read of player data that fails (`ReadFailureException`) makes no new data for the player, and the addon does
  not save its files itself at start ([§4](#loading-and-reloading)).
- [ ] Texts are in `META-INF/atlantis/lang.toml`, and code gets them through the generated class. Information messages
  are `prefixed`, positive results `success` and errors `warning`; other texts are `format`. Texts are grouped by the
  page, command or feature that uses them, with no group name repeated in a key ([§4](#lang-files)).
- [ ] Data has no text that the code parses, no list indexes or display names as references, and no fields that no
  code reads. Things that admins name have a `String` ID that they choose, repaired after each load. Settings are in
  sections, with the unit in the name of each time ([§4](#the-shape-of-the-data)).
- [ ] Getters and constructors only read. Each data object has one save path, called once for each change
  ([§4](#changes-and-saves)).
- [ ] An add makes what depends on it. A delete is refused while the thing is in use and says why, cleans up what
  refers to it in the same action, and keeps what players own ([§4](#adds-and-deletes)).
- [ ] Accessors have no `get`. Acronyms in names are words. No two classes share a simple name ([§5](#names)).
- [ ] Instance fields are private. Fields are `final` where Gson and editors do not set them. Classes that only hold
  values that do not change are records ([§5](#fields), [Records](#records)).
- [ ] Each class is `final`, unless it is abstract or another class extends it. Each class with only static members
  has a private constructor that calls `ExceptionUtils.throwCannotInstantiateClassException()` ([§5](#classes)).
- [ ] No `instanceof` chains on a kind, no codes in an `int` or a `boolean`, names for special numbers, and
  milliseconds in a `long` ([§5](#kinds-and-codes)).
- [ ] No Lombok, no Guava collection factories, and no `List.of` for a list that code changes. Locals use `var` where
  the initializer gives the type ([§5](#local-variables), [Collections](#collections)).
- [ ] Methods and fields do not use `Optional`. Values that can be absent are `@Nullable`, and absent is `null`, not
  a stand-in value. Of a pair of lookups, `get` never returns `null` and `find` is `@Nullable`
  ([§5](#values-that-can-be-absent)).
- [ ] Exceptions are logged with `TridentLogger`, never with `printStackTrace()` or dropped ([§5](#exceptions)).
- [ ] The code obeys the [code style](#code-style).
- [ ] The chest rows hold only content. Navigation is on the navigation bar in the inventory section, and actions are
  in the action row, each in the same column on every page, at the places of `Navigation`, never at counted slots.
  Only a page where the player uses the items of their inventory shows it, with its navigation in the last chest row
  ([§6](#navigation)).
- [ ] A page takes the players it shows or changes as `PlayerReference`, never `ServerPlayer`
  ([§6](#players-on-pages)).
- [ ] Buttons use `Button.builder()` with the correct lore method for each line. An option that the Pokémon mod does
  not support shows a gray button in its slot ([§6](#buttons)).
- [ ] Click logic is on the buttons, and handlers that change the game are `.sync()`. No action needs a middle
  click. Destructive buttons need a confirmation ([§6](#clicks)).
- [ ] Each click checks the live state, and a refused click says why. A button and its click use one rule. Slow work
  runs once for each page, and a page without its data closes ([§6](#live-state)).
- [ ] A list puts its buttons on pages with `.page(n)` and does not open the page again. Page buttons of a page for
  players take their names from the lang file ([§6](#lists-on-more-than-one-page)).
- [ ] Text from chat comes through `ChatPrompt`, not a chat listener of the addon ([§6](#text-from-chat)).
- [ ] Editors use the editor kit: bindings, `SettingsPage` and the kit pages, no page that edits one field
  ([§6](#editors)).
- [ ] The first page of each editor has its gate (`this.requires(node, default)` in its constructor), each page below
  has a page of the editor as its parent, and code that changes something after a click or a prompt calls
  `allowsChange(player)` first ([§6](#editors)).
- [ ] Editor pages have about a dozen settings at most, in groups by task, with no second page of settings. Units are
  in `.unit(...)`, not in names. Each button has at most one line of its own. Actions are in `addControls(...)`, in
  the action row ([§6](#editors)).
- [ ] Text uses MiniMessage tags. Code writes each tag with a constant of `Tags`, never as a literal; only the
  texts of the lang file, the defaults of config fields, assertions and test data keep tags as text. Text from
  players goes through `TextUtils.escape` ([§7](#7-text)).
- [ ] No default, example, help line or prompt holds a legacy `&` or `§` code or `ChatFormatting`. A test asserts
  `AddonTesting.legacyCodes(...)` is empty for each config class, and the build of the lang file warns about no legacy
  code ([§7](#7-text)).
- [ ] Stored `Text` is never changed in place. Text that players see comes from the lang file, as whole sentences,
  except on editor pages for admins ([§7](#7-text)).
- [ ] Placeholders are descriptive names between two `%`, such as `%player%`, never `%1`, `%p` or `@p`, in lang texts
  too. Each meaning has one name in the whole addon, declared once as a `Placeholder` constant, and each call fills it
  with `CONSTANT.with(value)` ([§7](#7-text)).
- [ ] Each permission check gives a `PermissionDefault`. A `@DynamicPermissions` method lists the nodes from configs.
  No node comes from typed text. One node for each action, also checked by the pages that do it, again at the click
  ([§8](#8-permissions)).
- [ ] Commands with sub-commands are `AddonCommand` trees. Command arguments take IDs, and each missing thing gives a
  lang `CommandFailure`. A command and a page that do the same action call one method. Commands from configs run
  through Atlantis `Command` ([§9](#9-commands)).
- [ ] Chat is cancelled through `UEvent.CHAT`, never through `INTERCEPT_PACKET` ([§10](#10-events)).
- [ ] Events of the addon have accessors for what a listener needs, and fire once, from the one path of the action,
  before its side effect, never with `null` data. A cancel has a default message ([§10](#events-of-the-addon)).
- [ ] Client code is in the `client` source set, and `client` in `addon.json` matches it. The `@Addon.Client` method
  changes no game state that is not thread-safe ([Client part](#client-part)).
- [ ] The addon works for a client without it. Server handlers check what a client asks. Synced values are declared
  in the setup method, in static fields that are not final, and client code reads them with `local()`
  ([§11](#11-networking)).
- [ ] No Pokémon mod classes. Features of one mod are behind `supports(...)`, config defaults suit the installed mod,
  and data stores types of the addon, not types of the mod. A Pokémon is stored as `StoredPokemon`
  ([§12](#12-pokémon-mods)).
- [ ] No ID of a Pokémon mod item is typed: items come from `PokemonItems`, and `PokemonItem.of(...)` only for an item
  that it does not list ([§12](#12-pokémon-mods)).
- [ ] The addon finds its battles in a map in memory, not by NBT markers ([§12](#battles)).
- [ ] A battle start runs in phases with one state object: checks first, the fee last, a refund at each later failure,
  and a way out of each wait. The end of a battle has one cleanup path that always runs, and one tested table gives
  the outcome ([§12](#the-flow-of-a-battle)).
- [ ] Mixins are used only where no event exists, with `@Accessor` and `@Invoker` for access, and are listed in
  `addon.json`. No reflection finds Minecraft members by name ([§14](#14-mixins)).
- [ ] The rules that decide something have unit tests. The addon works on each supported combination
  ([§15](#15-testing)).
