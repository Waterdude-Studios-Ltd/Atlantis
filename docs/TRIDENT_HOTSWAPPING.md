# Trident hotswapping

Trident can change the code of a loaded Tine while the server runs. This guide is for Tine authors and server admins.
For Tine basics, read the [`tine-example`](../../tine-example) README first.

## Contents

1. [Levels](#1-levels)
2. [What a JVM allows](#2-what-a-jvm-allows)
3. [The agent](#3-the-agent)
4. [Settings](#4-settings)
5. [Commands](#5-commands)
6. [Writing a reloadable Tine](#6-writing-a-reloadable-tine)
7. [Leak check](#7-leak-check)
8. [Development with the Tine plugin](#8-development-with-the-tine-plugin)

## 1. Levels

| Level | What it does | Needs |
| --- | --- | --- |
| **hotswap** | Redefines the changed classes in place. No Tine code runs. Objects, listeners and static fields stay as they are. | The agent and hotswap turned on ([§4](#4-settings)) |
| **reinit** | Tears the Tine down and initializes it again on the classes that are already loaded. Does not read a new jar. | `"reloadable": true` (or `--force`) |
| **reload** | Teardown, then redefines the classes from the new Tine file or dev directories, then initializes the Tine again. | The agent, hotswap turned on and `"reloadable": true` (or `--force`) |

Reinit and reload also act on every Tine that depends on the Tine, directly or not. Teardown runs in reverse dependency
order and init runs in dependency order. All steps that change the game run on the server thread between ticks.

Before Trident changes anything, it compares the new classes with the loaded ones. If one change is not allowed on this
JVM (see [§2](#2-what-a-jvm-allows)), Trident refuses the whole change, lists the classes and members that caused it,
and changes nothing.

Hotswap, reload and a load of a Tine that was unloaded also compare the lang file, `META-INF/atlantis/lang.toml`. A
text that is added or removed adds or removes a constant of the generated lang class, so Trident refuses the change,
names the lang file and the paths of the texts, and changes nothing: restart the server. A changed default applies
with the change. It replaces each text that the owner did not change in `config/<id>/lang.toml`. A change of the
order of the texts changes the order of the fields of the generated class: TineDiff refuses it as a schema change on a
JVM without enhanced redefinition.

Trident applies a change as one transaction. Each step that ran (the class source, the class redefinitions, each mixin
step) records how to undo it. If a step fails, Trident undoes the steps that ran, in reverse order, and initializes the
Tine again on the old classes. If an undo step also fails, the Tine is marked `restartRequired`.

Classes that load after a change come from the generation that Trident applied, never from newer files on disk. This
is also true for a dev Tine (`atlantis.trident.dev`): after a refused change, classes that load later still get the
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
| Mixin config of a new Tine (`load`) | Only for targets that are not loaded yet | Only for targets that are not loaded yet |

Static initializers do not run again when a class is redefined. New static fields start at `null`, `0` or `false`.

Some registrations cannot be undone at runtime: registry injection, startup dimensions (`levels.json`) and item or block
registration. A Tine that uses them is marked `restartRequired`. Trident refuses to reload or unload it. Reinit is still
allowed, but what the Tine registered stays registered, and the registry events do not fire again, so the Tine must not
expect to register it a second time. Levels created with `RuntimeLevels` are removed with their Tine instead; see
[Runtime levels](RUNTIME_LEVELS.md#8-tines).

On NeoForge, permission nodes are only registered when the server starts. A node that a reload adds still works with the
default of its check, but LuckPerms does not suggest it until the next start.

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

With the universal jar, NeoForge puts the jar in its service layer, because the jar holds two FML locators. The log
shows the NeoForge jar as `atlantis-neoforge-<version>+<mc>.jar` with `[parent: atlantis-<version>+<mc>.jar, locator:
Atlantis universal jar]`, and no line for the universal jar itself.

**Atlantis' own dev runs:** do not use the mod jar as the agent. Fabric Loader then sees Atlantis twice and can
pick the intermediary jar, which crashes the named dev runtime. Build the agent-only jar with
`./gradlew :fabric:1.21.1:agentJar` (or `:neoforge:1.21.1:agentJar`) and use
`-javaagent:<loader>/versions/1.21.1/build/agent/atlantis-agent-<loader>-<version>.jar`. The Tine Gradle plugin is
not affected, because its agent jar is the same file that the run loads as the mod.

**JBR (development):** start the server with JBR 21's `java` and add `-XX:+AllowEnhancedClassRedefinition`. Do not
add `-Dmixin.hotSwap=true` or Mixin's jar as a `-javaagent`. Mixin's own agent then applies mixins again on each
redefinition, and Trident refuses mixin reloads while it is active.

`/atlantis trident status` shows if the agent is loaded and if enhanced redefinition is on. Without the agent, only
reinit is available.

## 4. Settings

Set these in `config/atlantis/atlantis.aon`. A system property (`-D<name>=<value>`) overrides the file.

| `atlantis.aon` key | System property | Default | What it does |
| --- | --- | --- | --- |
| `tridentHotswapEnabled` | `atlantis.trident.hotswap.enabled` | `false` | Allows `hotswap`, `reload`, `load` and `unload`. Reinit is always available for reloadable Tines. |
| `tridentHotswapAttach` | `atlantis.trident.hotswap.attach` | `false` | Attaches the Atlantis agent with a helper process when the server did not start with `-javaagent`. |
| `tridentWatch` | `atlantis.trident.watch` | `AUTO` | Watches the Tine folders (the Trident directory and `mods/`) and the dev Tine paths, and acts when files change. It acts on `*.tine` and `*.jar` files; in `mods/`, a `*.jar` file must be a Tine and not a mod. Changes are debounced until writes stop. `AUTO` watches only when `atlantis.trident.dev` is set; `ON` and `OFF` (`true` and `false` as a property) always or never watch. |
| `tridentWatchAction` | `atlantis.trident.watch.action` | `HOTSWAP` | What the watcher does on a change: `HOTSWAP`, `RELOAD` or `NOTIFY` (log only). |
| `tridentReloadReplayLogins` | `atlantis.trident.reload.replayLogins` | `true` | Replays the login event of each online player to a Tine after a reinit or reload. A Tine can turn this off with `reloadReplaysLogins`. |
| none | `atlantis.trident.dev` | none | One extra Tine, as paths joined by the path separator, for example its classes and resources directories. |
| none | `atlantis.trident.mods` | `true` | Finds Tines in the mods folder of the loader too. Trident reads it at discovery, before `atlantis.aon` loads, so it is a system property only. |

## 5. Commands

All commands are under `/atlantis trident` and need the permission `atlantis.trident.manage` (default: op level 4).
Long steps run off the server thread and send progress messages.

| Command | What it does |
| --- | --- |
| `status` | Agent, enhanced redefinition, strategies and the Tine folders. For each Tine: generation, `reloadable`, `restartRequired` and the last result. |
| `list` | Lists the loaded Tines and the folder and file that each loads from. |
| `hotswap <id>` | Redefines the changed classes of the Tine. |
| `reinit <id> [--force]` | Tears the Tine down and initializes it again. |
| `reload <id> [--force]` | Teardown, redefinition from the new Tine file or dev directories, then init. |
| `load <file>` | Loads a new Tine file (`*.tine` or `*.jar`) from the Trident directory, or else from `mods/`. |
| `unload <id>` | Tears the Tine down and removes it. Refused if a loaded Tine depends on it. Its classes stay defined, and on a stock JVM its mixins stay applied to loaded targets. A later `load` of the same Tine is its next generation: Trident redefines its loaded classes and keeps the mixin configs that are still registered, so the same limits as a reload apply. |
| `result <number>` | Shows if a change is still running, finished or failed, with its messages. |
| `gc` | Runs the leak check now. |

`--force` lets Trident reinit or reload a Tine that is not `reloadable`. Use it only when you know that the Tine can
be torn down safely.

Hotswap and reload read the Tine file that discovery would load now: of the files with the ID of the Tine, the one
that comes first. The Trident directory comes before `mods/`, and in one folder a `*.tine` file comes before a `*.jar`
file. Thus, a Tine moves to a file with a new name after an update, or to a `*.tine` file next to its `*.jar` file.

Each change (`hotswap`, `reinit`, `reload`, `load`, `unload`) gets a number, which its first message shows. The outcome
is sent when the change completes, on a later tick. A source that only gets the messages that a command sends while it
runs, such as RCON, reads the outcome with `result <number>`. Atlantis keeps the results of the last 64 changes.

## 6. Writing a reloadable Tine

Opt in with `tine.json`:

```json
{
  "reloadable": true,
  "reloadReplaysLogins": true
}
```

- `reloadable` (default `false`): allows reinit and reload.
- `reloadReplaysLogins` (default `true`): after init, Trident sends the login event to the Tine's listeners for each
  online player.
- `reloadStrategy` (default `redefine`): `discard` is reserved and not implemented yet.

### Teardown

Trident tracks what each Tine registers and undoes it on teardown: event listeners, commands (the command tree is sent
again to online players), configs (saved first), bootstrap entries, mod extensions, scheduler tasks and threads started
through `TineContext`, open Atlantis UIs of the Tine, and its lang texts. Teardown runs in this order:

1. `@Tine.Persist`
2. Close the Tine's UIs.
3. `@Tine.Unbarb`
4. Undo the tracked registrations.
5. Save and unregister the configs.
6. Remove the bootstrap entries.

Then init runs `@Tine.Barb`, the `@Entrypoint` methods and config registration. Trident replays the lifecycle events
that the Tine missed (`SERVER_STARTING`, `SERVER_STARTED`, `LOG_IN`) to the Tine's listeners only, then calls
`@Tine.Restore`.

### Rules

- **Set up static state in `@Tine.Barb`, not in static initializers or field initializers.** Static initializers do not
  run again.
- **Release what Trident cannot see in `@Tine.Unbarb`:** static caches, external connections, open files, threads that
  you started yourself.
- **Do not store Tine objects in Atlantis or game data** (player data, `PlayerExt` storage, shared caches). They keep
  the old code alive.

```java
@Tine
public final class ExampleTine {

    private static Map<UUID, Integer> scores;

    @Tine.Barb
    static void barb() {
        scores = new ConcurrentHashMap<>();
    }

    @Tine.Unbarb
    static void unbarb() {
        scores = null;
    }

    @Tine.Persist
    static CompoundTag persist() {
        var tag = new CompoundTag();
        scores.forEach((id, score) -> tag.putInt(id.toString(), score));
        return tag;
    }

    @Tine.Restore
    static void restore(CompoundTag tag) {
        tag.getAllKeys().forEach(key -> scores.put(UUID.fromString(key), tag.getInt(key)));
    }
}
```

| Annotation | Signature | When |
| --- | --- | --- |
| `@Tine.Unbarb` | `static void name()` | First step of teardown after `Persist`, in reverse load order |
| `@Tine.Persist` | `static CompoundTag name()` or `static JsonElement name()` | Before teardown |
| `@Tine.Restore` | `static void name(CompoundTag)` or `static void name(JsonElement)`, the type that `Persist` returns | After init and lifecycle catch-up |

The persisted state may only hold JDK, Minecraft or Atlantis types, never the Tine's own classes.

If init fails, the Tine goes into the `FAILED` state. If its `@Tine.Barb` ran, Trident calls `@Tine.Unbarb`, then
undoes its partial registrations and logs the cause. Tines that depend on it stay torn down; Trident sets a Tine up
only when all the Tines that it depends on are loaded.

## 7. Leak check

After a teardown, Trident keeps a weak reference to the Tine's old `TineContext`, which holds the registrations of that
generation. After the next garbage collection, Trident logs a warning if the context is still alive. The warning does
not name the holder; use a heap dump to find it. `/atlantis trident gc` runs the check at once.

Common holders:

- player data and `PlayerExt` storage;
- Caffeine caches with Tine keys or values;
- `ThreadLocal`s;
- Gson type adapters;
- Brigadier command lambdas in old dispatchers;
- scheduler tasks.

## 8. Development with the Tine plugin

The Tine Gradle plugin sets up the **Tine Server** run for hotswap:

- `-javaagent:` with the Atlantis Fabric jar of the run;
- `-Datlantis.trident.hotswap.enabled=true` and `-Datlantis.trident.watch=true`;
- RCON in `run/server/server.properties`, with a generated password that `prepareTineRun` keeps.

The run loads the Tine from its class and resource folders (`-Datlantis.trident.dev`), not from the jar or the
`*.tine` file of `tineFile`, so a compile is enough and no archive is built.

Workflow:

1. Start the Tine Server run (`./gradlew runServer`, or the IntelliJ run configuration, in debug mode for IDE HotSwap).
2. Change the code, then compile: `./gradlew classes`, or Build → Recompile in IntelliJ. The watcher sees the new
   classes and applies them with its action (`hotswap` by default). With the watcher on, compiling is enough.
3. For a full reload, run `./gradlew tineReload`. It compiles the Tine, sends `atlantis trident reload <id>` over RCON,
   and waits for the result with `atlantis trident result <number>`. The task fails if the change fails.
   `--action=hotswap` and `--action=reinit` send those commands instead, and `--force` adds `--force`.

Configure it in `build.gradle.kts`:

```kotlin
tine {
    hotswap {
        enabled = true          // agent, hotswap, watcher and RCON; Gradle property tine.hotswap.enabled
        jbr = false             // JBR 21 toolchain and enhanced redefinition; Gradle property tine.hotswap.jbr
        watch = true            // -Datlantis.trident.watch
        watchAction = "hotswap" // -Datlantis.trident.watch.action, Trident's default if not set
        rconPort = 25575
    }
}
```

With `jbr = true`, the Gradle `runServer` task uses a JBR 21 toolchain (`JvmVendorSpec.JETBRAINS`), and the run gets
`-XX:+AllowEnhancedClassRedefinition` (with `-XX:+IgnoreUnrecognizedVMOptions`, so that a stock JVM still starts).
Gradle must find an installed JBR 21; IntelliJ downloads JBRs to `~/Library/Java/JavaVirtualMachines` on macOS. The
IntelliJ run configuration does not get the toolchain, so set its JRE to a JBR 21.

The plugin only adds `-javaagent` if the Atlantis Fabric jar has a `Premain-Class`. For an older Atlantis, it logs a
warning and the run starts without the agent.
