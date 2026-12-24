# Trident hotswapping

Trident can change the code of a loaded addon while the server runs. This guide is for addon authors and server admins.
For addon basics, read the [`tine-example`](../../tine-example) README first.

## Contents

1. [Levels](#1-levels)
2. [What a JVM allows](#2-what-a-jvm-allows)
3. [The agent](#3-the-agent)
4. [Settings](#4-settings)
5. [Commands](#5-commands)
6. [Writing a reloadable addon](#6-writing-a-reloadable-addon)
7. [Leak check](#7-leak-check)
8. [Development with the addon plugin](#8-development-with-the-addon-plugin)

## 1. Levels

| Level | What it does | Needs |
| --- | --- | --- |
| **hotswap** | Redefines the changed classes in place. No addon code runs. Objects, listeners and static fields stay as they are. | The agent and hotswap turned on ([§4](#4-settings)) |
| **reinit** | Tears the addon down and initializes it again on the classes that are already loaded. Does not read a new jar. | `"reloadable": true` (or `--force`) |
| **reload** | Teardown, then redefines the classes from the new addon file or dev directories, then initializes the addon again. | The agent, hotswap turned on and `"reloadable": true` (or `--force`) |

Reinit and reload also act on every addon that depends on the addon, directly or not. Teardown runs in reverse
dependency order and init runs in dependency order. All steps that change the game run on the server thread between
ticks.

Before Trident changes anything, it compares the new classes with the loaded ones. If one change is not allowed on this
JVM (see [§2](#2-what-a-jvm-allows)), Trident refuses the whole change, lists the classes and members that caused it,
and changes nothing.

Hotswap, reload and a load of an addon that was unloaded also compare the lang file, `META-INF/atlantis/lang.toml`. A
text that is added or removed adds or removes a constant of the generated lang class, so Trident refuses the change,
names the lang file and the paths of the texts, and changes nothing: restart the server. A changed default applies
with the change. It replaces each text that the owner did not change in `config/<id>/lang.toml`. A change of the
order of the texts changes the order of the fields of the generated class: AddonDiff refuses it as a schema change on a
JVM without enhanced redefinition.

Trident applies a change as one transaction. Each step that ran (the class source, the class redefinitions, each mixin
step) records how to undo it. If a step fails, Trident undoes the steps that ran, in reverse order, and initializes the
addon again on the old classes. If an undo step also fails, the addon is marked `restartRequired`.

Classes that load after a change come from the generation that Trident applied, never from newer files on disk. This
is also true for a dev addon (`atlantis.trident.dev`): after a refused change, classes that load later still get the
old bytes.

## 2. What a JVM allows

A stock JVM can only redefine method bodies. The [JetBrains Runtime](https://github.com/JetBrains/JetBrainsRuntime)
(JBR) 21 with `-XX:+AllowEnhancedClassRedefinition` can also change the structure of a class. Use JBR for development
only. On a production server, expect body changes and reinit only.

| Change | Stock JVM | JBR + enhanced redefinition |
| --- | --- | --- |
| Method body, constructor body, lambda body | Yes | Yes |
| New or removed method or field | No | Yes |
| Changed signature, modifiers, superclass or interfaces | No | Yes |
| New class | Yes (loads from the new source) | Yes |
| Mixin: body of an existing handler, `@Overwrite` body, `@Unique` method body | Yes | Yes |
| Mixin: new or removed `@Inject`, `@Redirect` or `@ModifyX` | No (restart) | Yes |
| Mixin: new or removed `@Unique` member, `@Shadow` changes | No (restart) | Yes |
| Mixin: new or removed `@Accessor`/`@Invoker` mixin, new interface on the target | No (restart) | Yes |
| Mixin: new or removed mixin class, changed `@Mixin` targets or priority | No (restart) | Yes |
| New or removed mixin config in a hotswap or reload | No (restart) | Yes |
| Mixin config of a new addon (`load`) | Only for targets that are not loaded yet | Only for targets that are not loaded yet |

A mixin can apply to nothing: the plugin of its config declines it, its target does not exist, or it is for the other
side. Such a mixin does not stop a `load`, a hotswap or a reload. A mixin that Mixin cannot prepare for another reason,
such as an error in its class, fails the change.

Static initializers do not run again when a class is redefined. New static fields start at `null`, `0` or `false`.

Some registrations cannot be undone at runtime: registry injection, startup dimensions (`levels.json`) and item or block
registration. An addon that uses them is marked `restartRequired`. Trident refuses to reload or unload it. On NeoForge, each
listener on the mod event bus counts as item or block registration. On Fabric, an addon registers items and blocks directly,
which Trident cannot see: restart the server yourself in place of a reload or unload of such an addon. Reinit is still allowed, but what the addon registered stays registered, and the registry events do not fire again, so the addon
must not expect to register it a second time. Levels created with `RuntimeLevels` are removed with their addon instead;
see [Runtime levels](RUNTIME_LEVELS.md#8-addons).

On NeoForge, permission nodes are only registered when the server starts. A node that a reload adds still works with the
default of its check, but LuckPerms does not suggest it until the next start.

### Client parts

On a client, also in single player, the `@Addon.Client` method of an addon runs once, when the game starts (see the
[style guide](ADDON_STYLE_GUIDE.md#client-part)). After it ran, Trident refuses these changes until the game restarts:

- a reinit, reload, hotswap or unload of the addon;
- a reinit or reload of an addon that it depends on, because the teardown would reach the addon.

On a client, Trident also refuses a hotswap or reload that adds, removes or changes a client class, and a `load` of an
addon with a client part. On each side, it refuses a hotswap, a reload or a load after an unload that changes the
`client` value of `addon.json`, and a `required` addon cannot be reloaded or unloaded without a restart. An addon with `client: "none"`
stays reloadable in single player. A dedicated server has no client classes, so a change of only client classes does
not stop a reload there.

On each side, Trident refuses a hotswap, reload or load whose new classes break the `de.waterdu.atlantis.client` rule of
the style guide, also from the watcher, and the running code stays. On a client, a new class in `src/client` that uses
that package causes the same refusal while `client-classes.txt` does not list it: run `./gradlew generateClientClasses`,
then restart the game. The HotSwap of an IDE debugger redefines classes without Trident, so Trident cannot refuse these
changes.

## 3. The agent

Hotswap and reload need an instrumentation agent. Each Atlantis jar contains one
(`de.waterdu.atlantis.agent.AtlantisAgent`). Load it with `-javaagent`, before the `-jar` argument. The path is the
Atlantis jar in `mods/`, the same file that the loader loads as the mod.

Atlantis has three server jars. Put one of them in `mods/`, never two:

| Jar | Loaders |
|---|---|
| `atlantis-<version>+<mc>.jar` (the universal jar) | NeoForge and Fabric |
| `atlantis-neoforge-<version>+<mc>.jar` | NeoForge |
| `atlantis-fabric-<version>+<mc>.jar` | Fabric |

The universal jar holds the two loader jars, and each loader loads only its own. Its agent classes are in
`META-INF/versions/`, and the JVM finds them there. On the Waterdude maven it is `de.waterdu.atlantis:atlantis`.

**Fabric server:**

```sh
java -javaagent:mods/atlantis-<version>+<mc>.jar -jar fabric-server-launch.jar nogui
```

**NeoForge server:** add this line to `user_jvm_args.txt`, then start with `run.sh` or `run.bat` as usual:

```
-javaagent:mods/atlantis-<version>+<mc>.jar
```

With a loader jar, the path is `mods/atlantis-fabric-<version>+<mc>.jar` or `mods/atlantis-neoforge-<version>+<mc>.jar`.

With the universal jar, Fabric loads one mod, `atlantis`. Its classes are in a nested library jar, which Fabric's log
lists under it as `de_waterdu_atlantis_atlantis-fabric` and which Mod Menu hides with the other libraries.

With the universal jar, NeoForge puts the jar in its service layer, because the jar holds FML locators. The log
shows the NeoForge jar as `atlantis-neoforge-<version>+<mc>.jar` with `[parent: atlantis-<version>+<mc>.jar, locator:
Atlantis universal jar]`, and no line for the universal jar itself.

**Atlantis' own dev runs:** do not use the mod jar as the agent. Fabric Loader then sees Atlantis twice and can
pick the intermediary jar, which crashes the named dev runtime. Build the agent-only jar with
`./gradlew :fabric:1.21.1:agentJar` (or `:neoforge:1.21.1:agentJar`) and use
`-javaagent:<loader>/versions/1.21.1/build/agent/atlantis-agent-<loader>-<version>.jar`. The addon Gradle plugin is
not affected: see [Development with the addon plugin](#8-development-with-the-addon-plugin).

**JBR (development):** start the server with JBR 21's `java` and add `-XX:+AllowEnhancedClassRedefinition`. Do not
add `-Dmixin.hotSwap=true` or Mixin's jar as a `-javaagent`. Mixin's own agent then applies mixins again on each
redefinition, and Trident refuses mixin reloads while it is active.

`/atlantis trident status` shows if the agent is loaded and if enhanced redefinition is on. Without the agent, only
reinit is available.

## 4. Settings

Set these in `config/atlantis/atlantis.aon`. A system property (`-D<name>=<value>`) overrides the file.

| `atlantis.aon` key | System property | Default | What it does |
| --- | --- | --- | --- |
| `trident_hotswap_enabled` | `atlantis.trident.hotswap.enabled` | `false` | Allows `hotswap`, `reload`, `load` and `unload`. Reinit is always available for reloadable addons. |
| `trident_hotswap_attach` | `atlantis.trident.hotswap.attach` | `false` | Attaches the Atlantis agent with a helper process when the server did not start with `-javaagent`. |
| `trident_watch` | `atlantis.trident.watch` | `AUTO` | Watches the addon folders (the Trident directory and `mods/`) and the dev addon paths, and acts when files change. It acts on `*.addon` and `*.jar` files; in `mods/`, a `*.jar` file must be an addon and not a mod. Changes are debounced until writes stop. `AUTO` watches only when `atlantis.trident.dev` is set; `ON` and `OFF` (`true` and `false` as a property) always or never watch. |
| `trident_watch_action` | `atlantis.trident.watch.action` | `HOTSWAP` | What the watcher does on a change: `HOTSWAP`, `RELOAD` or `NOTIFY` (log only). |
| `trident_reload_replay_logins` | `atlantis.trident.reload.replayLogins` | `true` | Replays the login event of each online player to an addon after a reinit or reload. An addon can turn this off with `reloadReplaysLogins`. |
| `trident_require_all_addons` | `atlantis.trident.requireAllAddons` | `false` | Refuses to open a world when an installed addon failed or was skipped when the game started, or failed in a `REGISTRY_INJECT` listener while the world loaded. See [Worlds and incomplete addons](#worlds-and-incomplete-addons). |
| none | `atlantis.trident.dev` | none | One extra addon, as paths joined by the path separator, for example its classes and resources directories. |
| none | `atlantis.trident.mods` | `true` | Finds addons in the mods folder of the loader too. Trident reads it at discovery, before `atlantis.aon` loads, so it is a system property only. |

### Worlds and incomplete addons

Without an addon, the game drops the levels, blocks and items of the addon when it reads a world, and a save then
makes the loss final. With `trident_require_all_addons: true`, Atlantis does not open a world in that case:

- **Dedicated server:** the process ends with exit code 1, before the game opens the world folder. The error names each
  addon with its reason, and the setting. A host that restarts the server after an exit code other than 0, such as a
  panel or a Docker restart policy, starts it again and again until you fix the addon.
- **Single player:** a screen shows the same in place of the world, and its button goes back to the menu. This is also
  so for a new world, a copy made with Re-Create, and Optimize World. The log has every addon and the full reasons.

A second check runs when the levels and registries of the world are loaded, before the game writes `level.dat` or a
chunk. It finds an addon whose listener of `REGISTRY_INJECT` threw in this load, and a world that a mod opens in its own
way. The world folder then has its lock file, and nothing of a saved world is changed. The folder of a new world can
stay without `level.dat`: the list of worlds does not show it, and you can delete it.

Fix the addon, then start the game again. If you delete its file, the world opens and loses the content.

If `atlantis.aon` cannot be read, for example because it has a mistake, the setting is off, as by default: the world
opens, and one error says that the check did not run and why. The system property `atlantis.trident.requireAllAddons`
always decides alone and needs no file.

| Addon | Does it count? |
| --- | --- |
| Skipped at the start: a missing dependency, a wrong version, a shared class that uses the client API of Atlantis, an ID that two files or a mod also have, an invalid or unreadable file | Yes. A file that only lost against another file with the same ID does not count. |
| Failed at the start: `@Addon.Setup` or an entrypoint threw, an annotated class cannot load, or an addon that it depends on failed | Yes |
| Failed in a `REGISTRY_INJECT` listener while the world loaded | Yes, for this world. The next load decides again. |
| Failed when `load` added it | Yes, for the next world |
| Failed in a `reinit` or `reload` | For the next world, only if it registered levels or other registry content, or such an addon depends on it. The content stays registered, but the teardown can have cleared what it needs. |
| Set up by a later `reinit` or `load` | No longer, unless it has registry content, which only a start registers completely |
| Turned off by you: `unload`, no file in an addon folder (also a skipped file that you delete before you open the next world, if no other file has its ID), or `-Datlantis.trident.mods=false` for the mods folder | No |

A change while a world is open never closes that world. Mixin configs that do not apply, and a client part that fails,
do not count.

## 5. Commands

All commands are under `/atlantis trident` and need the permission `atlantis.trident.manage` (default: op level 4).
Long steps run off the server thread and send progress messages.

| Command | What it does |
| --- | --- |
| `status` | Agent, enhanced redefinition, strategies and the addon folders. For each addon: generation, `reloadable`, `restartRequired` and the last result. |
| `list` | Lists the loaded addons and the folder and file that each loads from. |
| `hotswap <id>` | Redefines the changed classes of the addon. |
| `reinit <id> [--force]` | Tears the addon down and initializes it again. |
| `reload <id> [--force]` | Teardown, redefinition from the new addon file or dev directories, then init. |
| `load <addon>` | `<addon>` is the name of an addon file (`*.addon` or `*.jar`) or the ID of a dev addon that is not loaded. Loads a new addon file from the Trident directory, or else from `mods/`. Loads a dev addon (`atlantis.trident.dev`) from its paths, after an `unload` or if the start skipped it because of a mistake that is fixed now. |
| `unload <id>` | Tears the addon down and removes it. The clients that are online turn its messages off and forget its synced values, until a later `load`. Refused if a loaded addon depends on it. Its classes stay defined, and on a stock JVM its mixins stay applied to loaded targets. A later `load` of the same addon is its next generation: Trident redefines its loaded classes and keeps the mixin configs that are still registered, so the same limits as a reload apply. |
| `result <number>` | Shows if a change is still running, finished or failed, with its messages. |
| `gc` | Runs the leak check now. |

`--force` lets Trident reinit or reload an addon that is not `reloadable`. Use it only when you know that the addon can
be torn down safely.

Hotswap and reload read the addon file that discovery would load now: of the files with the ID of the addon, the one
that comes first. The Trident directory comes before `mods/`, and in one folder a `*.addon` file comes before a `*.jar`
file. Thus, an addon moves to a file with a new name after an update, or to a `*.addon` file next to its `*.jar` file. The dev
addon always reads the paths of `atlantis.trident.dev`, also a folder that a build made after the start.

Each change (`hotswap`, `reinit`, `reload`, `load`, `unload`) gets a number, which its first message shows. The outcome
is sent when the change completes, on a later tick. A source that only gets the messages that a command sends while it
runs, such as RCON, reads the outcome with `result <number>`. Atlantis keeps the results of the last 64 changes.

## 6. Writing a reloadable addon

Opt in with `addon.json`:

```json
{
  "reloadable": true,
  "reloadReplaysLogins": true
}
```

- `reloadable` (default `false`): allows reinit and reload.
- `reloadReplaysLogins` (default `true`): after init, Trident sends the login event to the addon's listeners for each
  online player.
- `reloadStrategy` (default `redefine`): `discard` is reserved and not implemented yet.

### Teardown

Trident tracks what each addon registers and undoes it on teardown: event listeners, commands (the command tree is sent
again to online players), configs (saved first), bootstrap entries, mod extensions, scheduler tasks and threads started
through `AddonContext`, open Atlantis UIs of the addon, and its lang texts. Teardown runs in this order:

1. `@Addon.Persist`
2. Close the addon's UIs.
3. `@Addon.Teardown`
4. Undo the tracked registrations.
5. Save and unregister the configs. The player data of the online players is written too, also without a `save()`.
   `PlayerData.onLogout` does not run.
6. Remove the bootstrap entries.

Then init runs `@Addon.Setup`, the `@Entrypoint` methods and config registration. Trident replays the lifecycle events
that the addon missed (`SERVER_STARTING`, `SERVER_STARTED`, `LOG_IN`) to the addon's listeners only, then calls
`@Addon.Restore`. Before the `LOG_IN` replay, and also when it is off, Atlantis reads the addon's player data of each
online player. `PlayerData.onLogin` runs only when the replay is on.

### Rules

- **Set up static state in `@Addon.Setup`, not in static initializers or field initializers.** Static initializers do
  not run again.
- **Release what Trident cannot see in `@Addon.Teardown`:** static caches, external connections, open files, threads
  that you started yourself.
- **Do not store addon objects in Atlantis or game data** (player data, `PlayerExt` storage, shared caches). They keep
  the old code alive.

```java
@Addon
public final class ExampleAddon {

    private static Map<UUID, Integer> scores;

    @Addon.Setup
    static void setup() {
        scores = new ConcurrentHashMap<>();
    }

    @Addon.Teardown
    static void teardown() {
        scores = null;
    }

    @Addon.Persist
    static CompoundTag persist() {
        var tag = new CompoundTag();
        scores.forEach((id, score) -> tag.putInt(id.toString(), score));
        return tag;
    }

    @Addon.Restore
    static void restore(CompoundTag tag) {
        tag.getAllKeys().forEach(key -> scores.put(UUID.fromString(key), tag.getInt(key)));
    }
}
```

| Annotation | Signature | When |
| --- | --- | --- |
| `@Addon.Teardown` | `static void name()` | First step of teardown after `Persist`, in reverse load order |
| `@Addon.Persist` | `static CompoundTag name()` or `static JsonElement name()` | Before teardown |
| `@Addon.Restore` | `static void name(CompoundTag)` or `static void name(JsonElement)`, the type that `Persist` returns | After init and lifecycle catch-up |

The persisted state may only hold JDK, Minecraft or Atlantis types, never the addon's own classes.

If init fails, the addon goes into the `FAILED` state. If its `@Addon.Setup` ran, Trident calls `@Addon.Teardown`, then
undoes its partial registrations and logs the cause. Addons that depend on it stay torn down; Trident sets an addon up
only when all the addons that it depends on are loaded.

When the game starts, an addon whose `@Addon.Setup` throws, or whose main class cannot load, is turned off and `FAILED`
too, with the addons that depend on it. This happens after every setup and `@Entrypoint` method ran, so that each addon
registers its **registry content**: levels, dimension types, chunk generators and other registry entries. What an addon
that is off keeps, at the start and after a reinit or reload that fails:

- **Its registry content stays**, because a world can hold it. Without it, the game drops the data when it reads the
  world. What a failed setup did not register before it threw is missing.
- **What the content can need stays:** the configs and the static state of the addon, and of each addon that it depends
  on, directly or through others. So `@Addon.Teardown` and the `onTeardown` actions of these addons do not run before
  their next teardown. Threads that such an addon started without `AddonContext` run on. One limit: a reinit or reload
  calls the teardown first, so if the setup then fails early, the content that stays can miss the state that the teardown
  cleared, until a setup succeeds or the server restarts.
- **Everything else goes.** An addon that no content needs is torn down completely.

On NeoForge, every listener of the mod event bus (`Mods.modLoader().modEventBus()`) counts as registry content, also one
that registers nothing, such as a listener of `FMLCommonSetupEvent`, because Atlantis cannot tell them apart. Such a
listener still runs in an addon that is off. Do in it only what registers something, and do the rest in the setup method
or in a `SERVER_STARTING` listener.

A player can still enter a level of an addon that is off, but no listener of the addon guards it.

The log names the addons that are off and tells what to do. For an addon without registry content and client part,
`/atlantis trident reinit <id> --force` sets it and its dependents up again. For any other, restart: the registry events do
not fire again before the next world, a dimension type cannot be declared while a server runs, and the `@Addon.Client`
method runs only when the game starts.

## 7. Leak check

After a teardown, Trident keeps a weak reference to the addon's old `AddonContext`, which holds the registrations of
that generation. After the next garbage collection, Trident logs a warning if the context is still alive. The warning
does not name the holder; use a heap dump to find it. `/atlantis trident gc` runs the check at once.

Common holders:

- player data and `PlayerExt` storage;
- Caffeine caches with addon keys or values;
- `ThreadLocal`s;
- Gson type adapters;
- Brigadier command lambdas in old dispatchers;
- scheduler tasks.

## 8. Development with the addon plugin

The addon Gradle plugin gives a server run and a client run for each selected cell: a platform (NeoForge, Fabric,
Arclight NeoForge or Arclight Fabric) with an integration (none, Pixelmon, Cobblemon or Vault). The
[style guide](ADDON_STYLE_GUIDE.md#dev-runs) tells how to select the cells. Each server run is set up for hotswap:

- `-javaagent:` with Atlantis' agent (see the table);
- `-Datlantis.trident.hotswap.enabled=true` and `-Datlantis.trident.watch=true`;
- RCON in `run/<cell>/server/server.properties`, on the port of the cell, with a generated password that
  `prepareAddonRun<Cell>` keeps.

| Cells | Addon | Agent | IntelliJ run |
|---|---|---|---|
| Fabric × None | class and resource folders | the `atlantis-fabric` jar of the run | Application |
| Fabric × Cobblemon | jar | the universal jar in `mods/` | Gradle task |
| NeoForge | folders | an agent-only jar that the plugin takes from the universal jar | Application |
| Arclight NeoForge | folders | the universal jar in `mods/` | Gradle task |
| Arclight Fabric | jar | the universal jar in `mods/` | Gradle task |

A run that loads the addon from its folders needs only a compile, and the watcher sees each compile. A run that loads
the jar gets no watcher: use `addonReload`, which builds the jar first.

If the Atlantis jar has no agent, a NeoForge server run fails. Fabric × None logs a warning and starts without the
agent.

Workflow:

1. Start the server run of a cell: `./gradlew runAddonServer<Cell>`, such as `./gradlew runAddonServerFabricNone`, or
   the IntelliJ run "Addon Server (Fabric, None)". Start an Application run in debug mode for IDE HotSwap. The cell
   whose server started last is the active cell.
2. Change the code, then compile: `./gradlew classes`, or Build → Recompile in IntelliJ. The watcher sees the new
   classes and applies them with its action (`hotswap` by default). With the watcher on, compiling is enough.
3. For a full reload, run `./gradlew addonReload`. It compiles the addon, sends `atlantis trident reload <id>` over
   RCON to the server of the active cell, and waits for the result with `atlantis trident result <number>`. The task
   fails if the change fails. `--action=hotswap` and `--action=reinit` send those commands instead, and `--force` adds
   `--force`. `--cell <cell>`, such as `--cell neoforge-pixelmon`, sends to the server of another cell. If a selected
   cell loads the jar, `addonReload` always builds the jar.
4. To stop the server, run `./gradlew addonStop`. It sends `stop` over RCON to the server of the active cell (or of
   `--cell <cell>`) and waits until the server has saved and closed. `--all` stops each running server of the addon. If
   you cancel a Gradle run, Gradle ends the game JVM, and a Fabric server does not save its world.

With more than one selected cell and no active cell, `addonReload` and `addonStop` fail and ask for `--cell`.

Configure it in `build.gradle.kts`:

```kotlin
addon {
    hotswap {
        enabled = true          // agent, hotswap and watcher; Gradle property addon.hotswap.enabled
        jbr = false             // JBR 21 toolchain and enhanced redefinition; Gradle property addon.hotswap.jbr
        watch = true            // -Datlantis.trident.watch
        watchAction = "hotswap" // -Datlantis.trident.watch.action, Trident's default if not set
    }
}
```

`rconPort` is deprecated and has no effect. Each cell has its own ports: the server port is `25600 + 10 × p + 2 × i`,
where `p` is the platform (NeoForge 0, Fabric 1, Arclight NeoForge 2, Arclight Fabric 3) and `i` the integration (None
0, Pixelmon 1, Cobblemon 2, Vault 3). The RCON port is the server port plus 1. Fabric × None has 25610 and 25611. The
Gradle property `addon.runs.basePort` replaces 25600, and `addon.runs.serverIp` sets the address of the servers and of
RCON (see the [style guide](ADDON_STYLE_GUIDE.md#dev-runs)).

With `jbr = true`, the Gradle tasks of the server runs use a JBR 21 toolchain (`JvmVendorSpec.JETBRAINS`), and the runs
get `-XX:+AllowEnhancedClassRedefinition` (with `-XX:+IgnoreUnrecognizedVMOptions`, so that a stock JVM still starts).
Gradle must find an installed JBR 21; IntelliJ downloads JBRs to `~/Library/Java/JavaVirtualMachines` on macOS. The
IntelliJ runs that start a Gradle task get the toolchain. The IntelliJ Application runs (Fabric × None and NeoForge)
get the flags but use the JRE of the run configuration, so set it to a JBR 21.
