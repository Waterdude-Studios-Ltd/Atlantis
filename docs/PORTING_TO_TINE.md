# Porting a legacy Atlantis mod to a Tine

This guide is for turning an old Forge (1.16–1.20) Atlantis mod, usually one built on Pixelmon, into a **Tine**: a
single loader-agnostic jar that Atlantis loads on Minecraft 1.21.1 under NeoForge or Fabric, with Pixelmon or
Cobblemon. AquaGyms was the first mod ported this way, and its port is used as the worked example throughout (see
[Worked example](#13-worked-example-aquagyms)).

Firstly, read the [`tine-example`](../../tine-example) README for the basics of a Tine project.

## Contents

1. [Is a Tine the right fit?](#1-is-a-tine-the-right-fit)
2. [Project setup](#2-project-setup)
3. [Lifecycle](#3-lifecycle)
4. [Old Atlantis API to Atlantis 9](#4-old-atlantis-api-to-atlantis-9)
5. [Forge events to Atlantis events](#5-forge-events-to-atlantis-events)
6. [Your mod's own events](#6-your-mods-own-events)
7. [Pixelmon to the Atlantis Pokémon API](#7-pixelmon-to-the-atlantis-pokémon-api)
8. [Features only one Pokémon mod has](#8-features-only-one-pokémon-mod-has)
9. [Minecraft 1.20 to 1.21.1](#9-minecraft-120-to-1211)
10. [Java cleanup](#10-java-cleanup)
11. [Mixins in a Tine](#11-mixins-in-a-tine)
12. [Testing](#12-testing)
13. [Worked example: AquaGyms](#13-worked-example-aquagyms)
14. [Porting checklist](#14-porting-checklist)

## 1. Is a Tine the right fit?

A Tine compiles against `atlantis-common` and vanilla Minecraft only. It never sees NeoForge, Fabric, Pixelmon or
Cobblemon classes. That is what lets one jar run everywhere, and it sets the limits:

- **Server-side only.** Tines aren't loaded on the client. Anything a player sees must come from vanilla packets:
  chest menus (Atlantis pages), chat, items, entities the Pokémon mod already syncs.
- **No access transformers or access wideners.** Use `@Accessor`/`@Invoker` mixins instead.
- **No direct Pokémon mod calls.** Everything goes through `Mods.pokemon()` (see [§7](#7-pixelmon-to-the-atlantis-pokémon-api)).
  If something you need is missing, add it to Atlantis rather than reaching around it (see [§8](#8-features-only-one-pokémon-mod-has)).
- **No registries.** A Tine can't register blocks, items, entities or menus, because clients wouldn't know them.

If a mod needs any of those, it should stay a normal per-loader mod.

## 2. Project setup

1. Copy `tine-example` (or start from the existing Tine skeleton the mod was copied into). Keep `.gitignore`, the
   Gradle wrapper, `settings.gradle.kts` and `build.gradle.kts`.
2. Set the plugin version to the Atlantis version you target, in `build.gradle.kts`:
   ```kotlin
   plugins { id("de.waterdu.atlantis.tine") version "9.3.0" }
   ```
3. Delete `mods.toml`, `pack.mcmeta`, `META-INF/accesstransformer.cfg`, and any Forge-only resources.
4. Describe the mod in `src/main/resources/tine.json`. Only list `mixins` if the Tine actually has mixins; Tine
   events usually make them unnecessary.
   ```json
   {
     "$schema": "https://waterdu.de/atlantis/schemas/tine.schema.json",
     "id": "aquagyms",
     "version": "${version}",
     "name": "AquaGyms",
     "authors": ["Atlantis Development"],
     "atlantis": ">=${atlantisVersion}"
   }
   ```
   `${version}` and `${atlantisVersion}` are filled in at build time. Nothing else in the jar is templated, so
   constants like `"${mod_id}"` in Java code must become literals.
5. If the mod uses Lombok, remove it (see [§10](#lombok)). The Tine plugin does not add it. To compile while you
   port, add it for a short time:
   ```kotlin
   dependencies {
       compileOnly("org.projectlombok:lombok:1.18.34")
       annotationProcessor("org.projectlombok:lombok:1.18.34")
   }
   ```
6. Replace the `@Mod` class with a `@Tine` class and a `@Tine.Barb` entrypoint:
   ```java
   @Tine
   public final class AquaGyms {
       public static final String ID = "aquagyms";
       public static final AtlantisConfigProxy.Impl CONFIG = AtlantisConfigProxy.of(AquaGyms.ID);

       private AquaGyms() {}

       @Tine.Barb
       static void barb() {
           // register listeners, commands and placeholders here
       }
   }
   ```
   There can be only one `@Tine` class per jar. Delete any `AtlantisChecker`-style "is Atlantis installed" guard;
   `tine.json`'s `atlantis` range does that job.
7. Replace log4j loggers with `TridentLogger` (`info`, `warn`, `error`, `debug`, with `{}` placeholders). It prefixes
   every line with `♆`.
8. If the mod's version is shown anywhere, read it at runtime instead of from a templated constant:
   ```java
   Mods.modLoader().mods().stream().filter(mod -> mod.id().equals(ID)).map(ModInfo::version).findFirst().orElse("unknown");
   ```

### Dev runtime with a Pokémon mod

`./gradlew runServer` always runs Fabric. Add the Fabric build of Cobblemon to try the Tine with a Pokémon mod. Three
things are needed beyond the dependency itself, each found the hard way while porting AquaGyms:

```kotlin
plugins {
    id("de.waterdu.atlantis.tine") version "9.3.0"
    // No Kotlin sources: Loom only remaps the Kotlin metadata of Kotlin mods, such as Cobblemon on the dev runtime, when this is applied.
    kotlin("jvm") version "2.2.20"
}

repositories {
    exclusiveContent {
        forRepository { maven("https://maven.impactdev.net/repository/development/") { name = "ImpactDev" } }
        filter { includeGroup("com.cobblemon") }
    }
}

dependencies {
    // Transitive, because dev runs don't load the libraries Cobblemon bundles; its POM lists the same ones.
    modLocalRuntime("com.cobblemon:fabric:1.8.3+1.21.1")
}

configurations.matching { it.name.endsWith("untimeClasspath") }.configureEach {
    // Minecraft's newer icu4j would otherwise win, and the GraalJS that runs Cobblemon's Showdown can't use it.
    resolutionStrategy.force("com.ibm.icu:icu4j:71.1")
}
```

and `kotlin.stdlib.default.dependency=false` in `gradle.properties`, so the Kotlin plugin doesn't add the standard
library to the Tine. The symptoms if any of these is missing:

| Missing | Symptom |
|---|---|
| Kotlin plugin | `ClassNotFoundException: net.minecraft.class_2960` from `kotlin.reflect` while Cobblemon starts |
| Transitive dependency | `NoClassDefFoundError: kotlin/io/CloseableKt`, then `org/graalvm/polyglot/HostAccess` |
| icu4j pin | `NoClassDefFoundError: com/ibm/icu/text/DateFormat` on the "Cobblemon Showdown" thread, and the server hangs before `Done` |

None of this changes the built jar; it only affects the dev run. If you change the Atlantis or Cobblemon version
without changing the version string, delete `.gradle/loom-cache/remapped_mods/remapped/<group>` so Loom remaps them
again. Pixelmon is NeoForge-only; see [§12](#12-testing) for testing on NeoForge.

## 3. Lifecycle

| Forge | Tine |
|---|---|
| `@Mod` constructor, `FMLCommonSetupEvent` | `@Tine.Barb` (runs during mod construction, after `Mods` is ready) |
| `FMLLoadCompleteEvent` | `@Tine.Barb`, or `UEvent.SERVER_STARTING` if it needs other mods to be set up |
| `ServerStartingEvent` | `UEvent.SERVER_STARTING` (on NeoForge this fires before the server object exists; `server()` is null) |
| `ServerStartedEvent` | `UEvent.SERVER_STARTED` (configs are loaded by now) |
| `ServerStoppingEvent` / `ServerStoppedEvent` | `UEvent.SERVER_STOPPING` / `UEvent.SERVER_STOPPED` |
| `RegisterCommandsEvent` | `CommandRegistry.register(dispatcher -> ...)` from the Barb, or `ArgumentCommand.register()` |
| Config loaded callbacks | `UEvent.READ_CONFIG`, or `CONFIG.enqueue(...)` |

**Configs load after commands are first built.** Commands are registered while the server is being constructed,
before `onServerStarting` loads configs, so a command name read from a config isn't available yet. Don't call
`CONFIG.get(...)` while registering commands; it forces an early read. Use
`CONFIG.orElse(Settings.class, new Settings())` and re-register once configs have loaded. `ArgumentCommand` (below)
does this for you.

## 4. Old Atlantis API to Atlantis 9

Most renames are mechanical, and a script handles them well; AquaGyms' port did them across 90 files at once. Do
these first, then fix what's left by hand.

### Config and data

| Old | Atlantis 9 |
|---|---|
| `@AtlantisConfig(modID = ..., path = ...)` | `@FileBackedObject(mod = ..., path = ...)` |
| `loadOrder = LoadOrder.FIRST` | `order = LoadOrder.FIRST` |
| `lang = true` | `i18n = true` |
| `storageProviderClass` / `storageProviderMethod` | `providerClass` / `providerMethod` |
| `forceLoad = true` | `force = true` |
| `CONFIG.getFor(Class, key)` | `CONFIG.get(Class, key)` (a `CompletableFuture`) or `CONFIG.now(Class, key)` |
| `CONFIG.getAll(Class)` | `CONFIG.all(Class)` |
| `Data.getUUID()` | `Data.uuid()` (override it; you can keep `getUUID()` as an alias) |
| `Data.getUniqueName()` | `Data.identifier()` |
| `PlayerData.getName()` | `NamedData.name()`. **Override it**: the default returns the UUID. |
| `PlayerData.getPlayerEntity()` / `getReference()` | `entity()` / `reference()` |
| `DatabaseSettings.getStorage(modid)` | `DatabaseSettings.storage(modid)` |
| `de.waterdu.atlantis.playerdata.PlayerData` (Atlantis' own player record) | `AtlantisData.get(uuid)`; skulls via `AtlantisData.headItem(uuid)` |

### UI pages

| Old | Atlantis 9 |
|---|---|
| `getPageOptions(PlayerReference)` | `options(PlayerReference)` |
| `PageOptions.builder().setTitle(...).setRows(...).setInventoryHidden(...)` | `.title(...).rows(...).inventoryHidden(...)` |
| `options.getRows()` | `options.rows()` |
| `addButtons(PlayerReference, Set<Button>)` | `addButtons(PlayerReference, ButtonCollector)`; `collector.collect(button)` |
| `onButtonClick(PlayerReference, int, ClickState)` | click handlers on the buttons (see below). `onButtonClick(PlayerReference, int, Click)` is deprecated. |
| `clickState.getStyle() == ClickState.ClickStyle.SHIFT` | `click.style().isShift()` (also `isNormal()`) |
| `clickState.getButton() == ClickState.MouseButton.MIDDLE` | `click.button().isMiddle()` |
| `Button.builder().setName(...).setItem(...).setIndex(...).setLore(...).addLoreLine(...)` | `Button.builder().name(...).item(...).index(...).lore(...).loreLine(...)` |
| `Button.of(name, lore, item, index)` | `Button.builder()` (see below) |
| `.item(new ItemStack(Items.PAPER))` | `.item(Items.PAPER)`. `item(...)` also takes a `Block`, an item ID or a `ConfigurableItemStack`. |
| `container.getInnerContainer().getPage()` | `container.atlantisInventory().page()`; `AtlantisUI.currentContainer(player)` returns the container or `null` |

`Button` *instances* still have `setName`/`setItem`/`setIndex`; only the builder methods were renamed. Rename them
inside `Button.builder() ... .build()` and `new Button.Builder() ... .build()` chains only.

**Use the builder instead of `Button.of`.** `Button.of(name, lore, item, index)` is
`Button.builder().name(name).lore(lore).item(item).index(index)`. Give each line of the lore its own call, and pick the
method for each line:

| Method | Does | Use it for |
|---|---|---|
| `lore(text)` | replaces the lore with the text, split at each `\n` | the only lore of a new builder that the same chain builds or collects |
| `loreLine(text)` | adds the text as one line | a line that can never hold a `\n`: literals, constants and numbers |
| `loreLines(text)` | adds the text, split at each `\n` (Atlantis 9.3.2 and later) | lang text, names, other text from configs, multi-line values, and builders that a method returns |
| `blankLoreLine()` | adds an empty line | an empty line |

```java
buttons.collect(Button.builder()
        .name("<yellow>Display Index")
        .loreLine("<dark_gray>Left click +1")
        .loreLine("<dark_gray>Shift click -1")
        .item(Blocks.YELLOW_STAINED_GLASS_PANE)
        .index(19)
        .build()
);
```

- A second `lore(...)` removes the lines before it. AquaGyms' first conversion gave each line its own `lore(...)`, so
  its buttons showed only their last line.
- `Button.of` split lang text at each `\n`. `loreLines` does the same, so lang text with line breaks still shows as
  more than one line. `loreLine` would show it as one line.
- Give `.item(...)` the item or the block itself. `.item(new ItemStack(Blocks.STONE))` is the same as
  `.item(Blocks.STONE)`, because the builder makes a stack of one. Keep `new ItemStack(...)` only where the other branch
  of a conditional is already a stack.
- Keep the arguments in their old order. A counter such as `index(i++)` then counts as before.
- AquaGyms converted 243 calls with a script that reads the source with the JDK's parser (`com.sun.source`). It split
  the lore at literal `\n` and at `TextHelper.NEWLINE`. A regex cannot find the end of a multi-line call reliably.

**Put the click logic on the buttons.** `Page.onButtonClick` is deprecated. Move each branch of it to the button that
`addButtons` makes at that slot in the same state, then delete the override:

```java
buttons.collect(Button.builder()
        .name("<yellow>Display Index")
        .item(Blocks.YELLOW_STAINED_GLASS_PANE)
        .index(19)
        .sync()
        .onClick(click -> this.changeDisplayIndex(player, click))
        .build()
);
```

- `onClick(...)` runs for every click on the button. Keep the old `click.style()` and `click.button()` checks in the
  handler.
- `onButtonClick` ran on the server thread. A handler runs on the Atlantis thread pool, unless the button is `.sync()`.
  To keep the old thread, put `.sync()` before `.onClick(...)`.
- A click outside the screen (slot `-999`) has no button. Give the handler to
  `PageOptions.builder().outsideScreenClick(...)`. It runs off the server thread, so put the work in
  `Concurrency.sync(...)`. AquaGyms uses `LastEditorUI.saveOnOutsideClick(this)`.
- A handler runs only on a slot that has a button, but `onButtonClick` ran for every slot. Look for old logic that also
  reacted to empty slots, for example page buttons that are not shown on the first page, or list code that computed an
  entry from any slot. Give that logic a button, or remove it. AquaGyms removed it in several pages, because it was
  accidental.
- A check that ran before every click can be one `UEvent.PRESS_PAGE` listener. It runs before the handlers, and a
  result other than `InteractionResult.PASS` stops the click. AquaGyms stops clicks on slots that `PermGates` locks on
  pages that implement its `GatedPage` interface.
- A lambda cannot throw a checked exception. For reflection, use `ReflectionUtils.declaredField(type, name)`,
  `read(field, target)` and `write(field, target, value)` (Atlantis 9.3.3 and later). They throw unchecked exceptions.
  Move other bodies that throw into a private method that catches the exception.
- In a loop, copy the counter into an effectively final local before `index(i++)` changes it: `int slot = i;`.
- A method that makes a button for more than one page should return a `Button.Builder`, so that each page adds its own
  handler. `ButtonCollector.collect` takes a builder. AquaGyms keeps these methods in `helper/Buttons`. Its
  `Buttons.gated(player, page)` shows a barrier on the slots that `PermGates` locks.

### Items, levels, text, permissions

| Old | Atlantis 9 |
|---|---|
| `ParsedItemStack` | `ConfigurableItemStack` (same `of(...)`, `stack()`, `newStack()`) |
| `LazyLevel` | `ConfigurableLevel`; `getLevel()` is `get()`, `getKey()` is `key()` |
| `PermissionUtils.canUse` / `hasPermission` | `Permissions.check(source, node, PermissionDefault.X)` |
| `Concurrency.mainThread(...)` | `Concurrency.sync(...)` |
| `MessageUtils.sendToAllExcept(...)` | loop over `ServerUtils.players()` |
| `pixelmon.util.EconomyUtils` | `Mods.economy()` (asynchronous; see below) |
| `ForgeRegistries.ITEMS` | `BuiltInRegistries.ITEM` |
| `Entity.getPersistentData()` | `EntityUtils.persistentData(entity)` |
| `AtlantisCommand` | `ArgumentCommand` (see below) |

**Each permission is a node with a default.** Give the default at the check, for example
`Permissions.check(source, "aquagyms.viewteams", PermissionDefault.GAMEMASTER)`, so that servers without a permission
mod behave as before. The Tine plugin registers every constant node. Nodes from a config or from command arguments
(AquaGyms' `PermGates` and its `aquagyms.admin.<subcommand>` nodes) need a `@DynamicPermissions` method that lists
them. See [Permissions](PERMISSIONS.md).

- **Do not make a node from typed text.** `match` ignores case, so `"aquagyms.admin." + args[0]` checks
  `aquagyms.admin.Reload` for `/aquagyms Reload`. That node is not valid, and no permission mod or manifest knows it.
  Compare the argument with a list of the known subcommands, and let the `@DynamicPermissions` method return the
  same list. AquaGyms does this in `Command.isAdmin`.
- **Check nodes from a config.** `PermissionRegistry.isValid(node)` tells if a node from a config is valid.
- **Check offline players through a `PlayerReference`.** `Permissions.check(PlayerReference, ...)` returns `false`
  when the player is offline.

**The economy is asynchronous and optional.** `Mods.economy()` throws if there is no economy (Cobblemon without
Impactor, for example), so check `Mods.isDelegatePresent(EconomyDelegate.class)` first. `withdraw`, `deposit` and
`balance` return futures; finish the work with `Concurrency.sync(...)`. AquaGyms' `helper/EconomyHelper` wraps this:
fees are free when there's no economy, and menus use a cached balance (`canProbablyAfford`) because they can't
wait. The real check happens when the fee is taken.

### Text: `ChatFormatting` to MiniMessage

`Text` compiles MiniMessage formatting tags in Atlantis 9.3.1 and later (see [Adventure](ADVENTURE.md)). Replace each
`ChatFormatting` in a string with a tag:

| Old | Atlantis 9.3 |
|---|---|
| `ChatFormatting.AQUA + "Gyms"` | `"<aqua>Gyms"` |
| `ChatFormatting.GRAY + " - " + name + ChatFormatting.GRAY + " "` | `"<gray> - " + name + "<gray> "` |
| `(open ? ChatFormatting.GREEN : ChatFormatting.RED) + "Open"` | `(open ? "<green>" : "<red>") + "Open"` |
| `ChatFormatting.RESET + "" + ChatFormatting.GRAY + line` in lore | `"<gray>" + line` |
| `text.prepend(ChatFormatting.GRAY)` | `text.prepend("<gray>")` |
| a `ChatFormatting` color field in a config | a `String` field that holds a tag, such as `"<white>"` |
| `ChatFormatting.values()`, `getFriendlyName()`, wool from the color's metadata | `Colors.named()`, `Colors.friendlyName(tag)`, `Colors.wool(tag)` (Atlantis 9.3.3 and later) |

- Remove the `RESET` at the start of lore lines. Button lore lines are not italic unless a line sets italic.
- A tag sets only what it names. `<gray>` keeps the bold of an earlier `<bold>`, but `ChatFormatting.GRAY` turned it
  off. Where the old text relied on this, add `<reset>`. AquaGyms' `TextHelper.NEWLINE` is `"\n<reset><gray>"`.
- Color codes such as `&b` still compile. AquaGyms kept them in its config and lang defaults, so existing configs
  look the same.
- Pass names and other text that players can change through `TextUtils.escape`, so that tags in them stay text.
- Delete the mod's own copy of `ChatFormatting`, such as AquaGyms' `helper/ChatFormatting`.

### Helpers that Atlantis has

Old mods have their own copies of helpers that Atlantis now has. Delete the copy and use Atlantis 9.3.3 or later:

| Mod helper (AquaGyms) | Atlantis |
|---|---|
| `GuiHelper.getWoolForMetadata(metadata)` | `Colors.wool(tag)` |
| `LevelHelper.getWorldOrOverworld(level)` | `level.getOrOverworld()` on the `ConfigurableLevel` |
| `ModItems.pick`, `shared`, `namespace`, `isPixelmon` | `PokemonItems`, with the same methods |
| `Position` | `LocalPosition`: `new LocalPosition(blockPos, xRot, yRot)`, `LocalPosition.ZERO` |
| `RandomHelper.getRandomElementFromCollection(collection)` | `RandomUtils.element(collection)` |
| `RandomHelper.nextInt(bound)` | `RandomUtils.getRandom().nextInt(bound)` |
| `ReflectionHelper.field(type, name)` | `ReflectionUtils.declaredField(type, name)` |
| `field.get(target)`, `field.set(target, value)` in a `@SneakyThrows` method | `ReflectionUtils.read(field, target)`, `write(field, target, value)` |

### Commands: `ArgumentCommand`

Old mods parsed `String... args` themselves through `AtlantisCommand`. `de.waterdu.atlantis.util.server.ArgumentCommand`
keeps that style on Brigadier, so a large command class ports with a few signature changes:

| `AtlantisCommand` | `ArgumentCommand` |
|---|---|
| `getName()` | `name()` |
| `getAliases()` | `aliases()` |
| `execute(CommandContext, String... args) throws CommandRuntimeException` | `execute(CommandContext, String... args)` |
| `getTabCompletions(CommandContext, SuggestionsBuilder, String[] args)` | `suggestions(CommandContext, String... args)` (filtered by what's typed for you) |
| `getUsage`, `getRequiredPermissionLevel`, `checkPermission` | delete them; override `requirement()` with `CommandUtils.requires(node, default)` if needed |
| `match(arg, options...)`, `send(source, message)` | unchanged |
| registered in `RegisterCommandsEvent` | `new MyCommand().register()` in the Barb |

`register()` re-registers the command once the server has started, so names and aliases read from a config
(through `CONFIG.orElse`, see [§3](#3-lifecycle)) take effect without a reload.

### Atlantis 9.1 to 9.3

A Tine that was ported to Atlantis 9.1 needs these changes for 9.3. Set the plugin version, then fix the compile
errors. javac shows only 100 errors. To see all of them, add
`tasks.withType<JavaCompile>().configureEach { options.compilerArgs.addAll(listOf("-Xmaxerrs", "2000")) }` for the
time of the move.

| Atlantis 9.1 | Atlantis 9.3 |
|---|---|
| `ButtonCollector.add(button)`, `addAll(...)` | `collect(...)`. It also takes a `Button.Builder`. |
| `Permissions.canUse(source, node)`, `hasPermission(source, node)` | `Permissions.check(source, node, PermissionDefault.X)` |
| `AtlantisUI.currentContainer(player)` returns an `Optional` | It returns the container or `null`. |
| `container.getAquaUIInventory()` | `container.atlantisInventory()` |

- Rename `add` only where the receiver is a `ButtonCollector`. AquaGyms took the file and line of each error from
  the compile log and renamed only those 800 calls. A `List<Button>` called `buttons` stayed unchanged.
- Atlantis 9.3 does not read the permission groups in `config/atlantis/permissions/` anymore. Without a permission
  mod, the default of each check decides. These defaults keep what the 9.1 default groups gave:

  | Node | 9.1 default group | Default in 9.3 |
  |---|---|---|
  | `<mod>.user` and the nodes below it | `user` (all players) | `ALL` |
  | `<mod>.admin` and the nodes below it | `admin` (operators of level 2) | `GAMEMASTER` |
  | any other node | none (only the console) | `NONE` |

- 9.1's `hasPermission(Player, node)` returned `true` for a `null` player. Where the player can be offline, use
  `Permissions.check(PlayerReference, node, default)` instead. It returns `false` for an offline player.
- `generatePermissionManifest` lists each check whose node is built at runtime. The notice stays after a
  `@DynamicPermissions` method lists those nodes. To see the nodes that Atlantis knows, run
  `/atlantis permissions <tine id>` on the dev server.

## 5. Forge events to Atlantis events

Listen with `Mods.modLoader().event(UEvent.KEY).listen([priority,] payload -> InteractionResult)`. Return
`InteractionResult.PASS` to continue; anything else cancels a cancellable payload and skips later listeners.

| Forge / Pixelmon event | Atlantis |
|---|---|
| `ServerChatEvent` | `UEvent.CHAT` (cancellable; `player()`, `text()`, `message()`) |
| `CommandEvent` | `UEvent.COMMAND` (cancellable; `source()`, `parse()`, `command()`, `rootLiteral()`) |
| `PlayerInteractEvent.EntityInteract(Specific)`, `AttackEntityEvent` | `UEvent.PLAYER_INTERACT_ENTITY` (cancellable; `action()` is `ATTACK`, `INTERACT` or `INTERACT_AT`) |
| `EntityJoinLevelEvent` | `UEvent.ENTITY_JOIN_LEVEL` (cancellable; `loadedFromDisk()`) |
| `PlayerLoggedInEvent` / `PlayerLoggedOutEvent` | `UEvent.LOG_IN` / `UEvent.LOG_OUT` |
| `TickEvent.ServerTickEvent` (`phase == START`/`END`) | `UEvent.SERVER_TICK_PRE` / `SERVER_TICK_POST` |
| Server lifecycle events | `UEvent.SERVER_STARTING/STARTED/STOPPING/STOPPED` |
| `BattleStartedEvent.Pre` / `.Post` | `UEvent.POKEMON_BATTLE_START_PRE` (cancellable) / `POKEMON_BATTLE_START_POST` |
| `BattleEndEvent` | `UEvent.POKEMON_BATTLE_END` (`results()`, `winners()`, `losers()`); fires for every way a battle ends on both mods |
| `ExperienceGainEvent` | `UEvent.POKEMON_EXPERIENCE_GAIN` (cancellable; `fromBattle()`) |
| Capture, evolve, level up, faint, send out, trade, … | the other `UEvent.POKEMON_*` keys |

Some things to know:

- **A right-click arrives twice.** Clients send `INTERACT_AT` and then `INTERACT`, once per hand. To take over
  right-clicks on an entity, cancel every action on it and act only on `INTERACT` with `InteractionHand.MAIN_HAND`.
- **Don't cancel chat with `INTERCEPT_PACKET`.** That hook runs on the network thread before the signed message
  chain is checked; dropping a chat packet there breaks the chain and kicks the player. Use `UEvent.CHAT`.
- **Commands from any source go through `COMMAND`,** including the console and command blocks. Check `source()`.
- **Look up a command by its root literal,** and strip a namespace, so `/pixelmon:endbattle` and `/endbattle` match.
- **Cancelling `ENTITY_JOIN_LEVEL` for an entity loaded from disk removes it for good** once its chunk saves.

## 6. Your mod's own events

Forge `Event` subclasses posted on a private `IEventBus` become Atlantis payloads with keys your mod owns. Other
Tines and mods subscribe to them exactly like Atlantis' own events.

```java
public final class AquaGymsEvents {
    public static final Key<UEvent<AddBadgeEvent>> ADD_BADGE = Key.of(AquaGyms.ID, "event/add_badge");

    /** Fires the event, returning whether a listener cancelled it, like Forge's {@code post}. */
    @SuppressWarnings("unchecked")
    public static <E extends EventPayload> boolean post(E event) {
        var payload = Mods.modLoader().event((Key<UEvent<E>>) event.type()).emit(event);
        return payload instanceof Cancellable cancellable && cancellable.cancelled();
    }
}

@Getter
public class AddBadgeEvent implements EventPayload, Cancellable {
    private boolean cancelled = false;
    // ...the old fields and constructor, unchanged...

    @Override public Key<?> type() { return AquaGymsEvents.ADD_BADGE; }
    @Override public void cancel() { this.cancelled = true; }
    @Override public boolean cancelled() { return this.cancelled; }
}
```

Keeping the class names, packages and getters means the call sites only change from `EVENT_BUS.post(...)` to
`AquaGymsEvents.post(...)`. `@Cancelable` events implement `Cancellable`; `setCanceled(true)` becomes `cancel()`.

Fields typed as Pixelmon classes (`BattleResults`, `NPCTrainer`) must change type. Where your code needs to *create*
a value (for example forcing a result to `DEFEAT`), use your own enum rather than an Atlantis wrapper, because
wrappers only come from the Pokémon mod. AquaGyms uses `GymResult`.

## 7. Pixelmon to the Atlantis Pokémon API

`Mods.pokemon()` returns the `PokemonDelegate` for whichever Pokémon mod is installed. Its wrappers (`UPokemon`,
`UParty`, `UBattle`, …) behave the same on Pixelmon and Cobblemon.

| Pixelmon | Atlantis |
|---|---|
| `Pokemon` | `UPokemon<?>` |
| `StorageProxy.getParty(player)` / `getPCForPlayer` | `Mods.pokemon().party(PlayerReference.get(player))` / `.pc(...)` |
| `party.getAll()` (with nulls) / `getTeam()` | `party.all()` (no nulls), `party.get(slot)` |
| `PixelmonSpecies.fromName(name)` | `Mods.pokemon().hasSpecies(name)` then `.species(name)` |
| `species.getForms()`, `pokemon.getForm()` | `species.forms()`, `pokemon.form()` |
| `Element` | `UElementalType<?>` (`pokemon.types()`, `move.template().elementalType()`) |
| `pokemon.getPersistentData()` | `pokemon.persistentData()` |
| `pokemon.getMoveset()`, `Attack.ppLevel` | `pokemon.moveset().moves()`, `move.ppUps()` / `setPPUps(int)` |
| `pokemon.getHeldItemAsItemHeld()` | `pokemon.heldItem()` (an `ItemStack`, empty for none) |
| `SpriteItemHelper.getPhoto(pokemon)` | `pokemon.toItem()` |
| `PixelmonItems.poke_ball` | `Mods.pokemon().pokeBallItem("poke_ball")` |
| `BattleRegistry.getBattle(player)` | `Mods.pokemon().battle(player)` / `isInBattle(player)` |
| `BattleRegistry.startBattle(...)` | `startPlayerBattle(...)`, `startTrainerBattle(...)`, `startWildBattle(...)` |
| `BattleRules` + `BattleRuleRegistry.*` | `BattleSettings.builder()...build()` |
| `BattleClauseRegistry` | `Mods.pokemon().battleClauses()` / `battleClause(id)`; `clause.validate(team)` |
| `NPCTrainer` | `UTrainer<?>`: `Mods.pokemon().spawnTrainer(...)`, `trainer(entity)` |
| `bc.endBattle(BattleEndCause.FORFEIT, results)` | `battle.forfeit(loserParticipant)`; `battle.end()` ends it with no winner |
| `pps.retrieveAll(...)` | `party.retrieveAll()` |
| `PokemonConverterFactory.importText/getExportText` | `Mods.pokemon().importShowdown(text)` / `exportShowdown(team)`, or `ShowdownFormat` |
| `PokeBagItem.PokeBag` (and shulker box NBT) | `Mods.pokemon().containedItems(stack)` |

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
        .thenAccept(battle -> { if (battle == null) { /* couldn't start */ } });
```

- **Teams.** A `null` team means the player's real party. An explicit list may include PC Pokémon or Pokémon that
  don't exist anywhere (imported from Showdown text); set `cloneTeams` so nothing in the battle touches the
  originals. With `experience(false)`, cloning is forced on Cobblemon, since that's the only way to stop XP there.
- **Temporary parties are gone.** Old code swapped a team into the party with `setInTemporaryMode` and swapped it
  back afterwards. Pass the team to the battle instead.
- **Futures.** Battle starts return `CompletableFuture<@Nullable UBattle<?>>`, which completes with `null` when the
  battle couldn't start (someone's already battling, a clause failed, a listener cancelled it). On Pixelmon with a
  team selection screen, it completes after selection.
- **Tracking your battles.** Don't tag entities with NBT markers to recognize your battles later. Keep an
  in-memory map: put the challenger in a "pending" map before starting, move it to an "active" map keyed by
  `battle.id()` in `POKEMON_BATTLE_START_POST`, and take it out in `POKEMON_BATTLE_END`. See AquaGyms' `GymBattles`.
- **Results.** `BattleEventPayload.End.results()` maps every participant to victory, defeat, draw or flee. A battle
  that was stopped (a command, a disconnect, an error) gives everyone a draw.
- **NPC messages.** Neither mod's NPC has greeting, win or lose text fields any more; send them as chat messages
  yourself on start and end.
- **Right-clicking trainers.** `spawnTrainer` creates an NPC with no interactions. Use `PLAYER_INTERACT_ENTITY` to
  challenge it.

### Wrappers are views

Every lookup returns a new wrapper object, so never compare wrappers with `==`. Compare `uuid()`s, or for Pokémon
recreated from Showdown text (which get a new UUID each time), compare their Showdown text.

### Showdown text

`ShowdownFormat.read(Mods.pokemon(), text, formAliases)` parses Showdown team text into `UPokemon`s on both mods.
Species, abilities, moves, natures and balls are looked up by several spellings (`Swords Dance`, `swordsdance`,
`swords_dance`). `formAliases` maps Showdown formes to the mod's form names where they differ, such as `alola` to
`Alolan`. Held items are matched by id in the mod's namespace (`Choice Scarf` → `cobblemon:choice_scarf`).

## 8. Features only one Pokémon mod has

Check `Mods.pokemon().supports(PokemonFeature.X)` and degrade gracefully:

| Feature | Pixelmon 9.4.2 | Cobblemon 1.8.3 |
|---|---|---|
| `TRAINER_BATTLES`, `LEVEL_CAP`, `RAISE_TO_CAP`, `BATTLE_AI`, `IN_BATTLE_CLAUSES` | yes | yes |
| `TEAM_PREVIEW` | yes | no (Cobblemon ignores team preview requests) |
| `TEAM_SELECTION_SCREEN` | yes | no |
| `TURN_TIMER` | yes | no |
| `BOSS_TIERS` | yes | no |
| `BATTLE_GIMMICKS` (mega, dynamax) | yes | no |

Option lists come from the mod: `trainerAIs()` (Pixelmon AI ids such as `tactical`; Cobblemon skill levels `0`–`5`),
`bossTiers()`, `battleGimmicks()`, and `battleClauses()` (Pixelmon's datapack rules such as `species_clause` and
`ban/baton_pass_clause`; Cobblemon gets Atlantis' `TeamClause` set).

Patterns that worked in AquaGyms:

- **Keep menus stable.** Editors that address buttons by slot shouldn't hide unsupported options, or every later
  slot shifts. Show a grayed-out "Not supported by this Pokémon mod" button in the same slot and ignore its clicks.
- **Pick mod-specific defaults.** Config defaults that name items should come from whichever mod is installed when
  the default config is written. `PokemonItems.pick(pixelmonId, cobblemonId, vanillaId)` and
  `shared(path, vanillaId)` (for items both mods name the same, like `rare_candy`) do this, in Atlantis 9.3.3 and later.
- **Store your own types, not the mod's.** Replace `Element` fields with your own enum (AquaGyms reuses its
  `TypeHelper`) and convert from `UElementalType.name()`.
- **Hide fees without an economy.**

### What Pixelmon removed in 9.x

Code written for Pixelmon on 1.16–1.20 often used APIs that no longer exist in Pixelmon 9.4.2. These were checked
against the 9.4.2 jar:

- **Quests are gone.** There's no quest system at all (only `QuestItem`/`QuestEditorItem` items remain). Quest
  objectives and quest requirements must be removed. The research system (`ResearchObjective`) is the closest thing,
  but it's a different feature.
- `NPCTrainer` is gone; NPCs are `NPC` built with `NPC.builder()`.
- `BattleRuleRegistry` and `BattleClauseRegistry` are gone. Settings are `ContextKeys`, clauses are datapack
  `BattleRule`s in `PixelmonRegistry.BATTLE_RULE_REGISTRY`.
- `BattleController` is an interface; fields like `battleIndex`, `participants`, `battleTurn` and `battleEnded` are
  methods.
- Temporary party mode (`setInTemporaryMode`) is gone.
- `BattleBuilder.start()` needs `registryAccess(...)` set first, or it throws.
- NPC skins are set from a URL (`PlayerSkinURLTextureProvider`), not a player name. Atlantis' `PlayerSkins.find(name)`
  looks the URL up for you.

### Cobblemon 1.8 notes

- `PokedexEntryProgress` is now `UNREGISTERED`, `SEEN`, `OWNED`.
- `BATTLE_ENDED` fires for every way a battle ends, and `BATTLE_VICTORY` now fires after the battle has closed.
- `BattleFormat` constants are shared; always `copy(...)` them before changing rules or `adjustLevel`.
- `pvn` doesn't check whether the NPC is already battling, and with `adjustLevel` it changes the NPC's real Pokémon.
  Atlantis gives the NPC fresh copies for every battle.

### When something is missing

Add it to Atlantis: a method on `PokemonDelegate` or a wrapper, implemented in `neoforge/.../mod/impl/pixelmon/` and
`common/.../mod/impl/cobblemon/`. Check the real API with `javap` or a decompiler (Vineflower is in the Gradle cache,
from Loom) rather than from memory; both mods changed a lot between versions.

A Tine *can* compile against Pixelmon directly as a last resort, but it's fragile: Atlantis' bootstrap loads every
annotated class on every loader, so any `@Bootstrapped` or config class that touches Pixelmon crashes Fabric, and
Pixelmon's events need the NeoForge bus API to compile. If you must, keep the Pixelmon code in an isolated package
with no Atlantis annotations, behind an interface, entered only after `Mods.isPresent("pixelmon")`.

## 9. Minecraft 1.20 to 1.21.1

- **Item NBT is now data components.** `stack.getTag()`, `getTagElement("BlockEntityTag")` and
  `ContainerHelper.loadAllItems` on item NBT don't work. Use `stack.get(DataComponents.CONTAINER)` and
  `BUNDLE_CONTENTS`, or `Mods.pokemon().containedItems(stack)`. Names and lore go through
  `ItemUtils.setDisplayName`/`setDisplayLore`. Skulls use `DataComponents.PROFILE`.
- **`new ResourceLocation(...)` is gone.** Use `ResourceLocation.parse`, `fromNamespaceAndPath` or `tryParse`.
- **`CommandRuntimeException` is gone.**
- **`Entity.getPersistentData()` is NeoForge-only.** `EntityUtils.persistentData(entity)` works on both loaders (it's
  saved under `AtlantisData`).
- **`javax.annotation.Nullable` isn't on the classpath.** Use `org.jspecify.annotations.Nullable`.

## 10. Java cleanup

These changes do not depend on Atlantis, but every Aqua mod needs them. Make them after the port compiles, and
commit each one alone so that the diff stays easy to review.

### Lombok

Remove Lombok and write its members by hand. Java with Lombok is hard to convert to Kotlin, because the converter
cannot see the members that Lombok makes.

| Lombok | By hand |
|---|---|
| `@Getter` on `displayIndex` | `public int displayIndex()`. Name an accessor after its field, without `get`. |
| `@Getter` on a `boolean` such as `gym` | `public boolean isGym()` |
| `@Setter` | `public void setDisplayIndex(int displayIndex)` |
| `@NoArgsConstructor` | `public Category() {}`, where the class has another constructor. Gson and Atlantis configs make objects with it, and without it the field defaults are not set. A class without another constructor needs nothing. |
| `@AllArgsConstructor` | a constructor with every field, where code calls it |
| `@SneakyThrows` | `ReflectionUtils.read` and `write` (see [§4](#helpers-that-atlantis-has)), or a `try`/`catch` |

- Write only the members that code calls. AquaGyms needed 202 of the getters and 39 of the setters that Lombok made.
- An interface method that a Lombok getter implemented gets the new name too. AquaGyms' `NPCGym.getDimension()` became
  `dimension()`.
- A checked exception of the mod that `@SneakyThrows` hid can extend `RuntimeException`. AquaGyms'
  `PokemonImportException` did.
- Rename every other `getX` method to `x` too, also a method that calculates a value, such as AquaGyms'
  `Category.name()`. Rename a method together with the methods that override it. Keep the name of a method that
  overrides a method of Atlantis, Minecraft or Java.
- When the new name is taken by a method that returns the same value, delete the `getX` method and call the other one.
  AquaGyms' `Player.getUUID()` became calls to `uuid()`. Otherwise, pick another name: `TypeHelper.getName()` became
  `displayName()`, because `Enum.name()` is final.
- Search the strings for the old names. Atlantis finds some methods by name, such as
  `@FileBackedObject(providerMethod = "playerStorage")`.
- Remove `lombok.version` from `gradle.properties` and the Lombok dependencies from `build.gradle.kts`.

### `var`

Declare a local variable with `var` when its initializer gives the type:

```java
var sender = context.getSource();
for (var i = 0; i < colors.size(); i++) { ... }
for (var gate : gates) { ... }
```

Keep the type when the initializer is `null`, uses the diamond (`List<String> names = new ArrayList<>();`), or is a
lambda or a method reference. With `var`, these give no type or the wrong type. Keep it also where `var` gives another
type than the declaration, because the code then compiles but behaves differently:

| Declaration | Type with `var` |
|---|---|
| `long total = 0;` | `int` |
| `int slot = slots.get(i);` | `Integer` |
| `List<Gym> gyms = new CopyOnWriteArrayList<>(...);` | `CopyOnWriteArrayList<Gym>` |

AquaGyms compared the type of each variable before and after with the compiler, and kept the type of 29 variables. AquaGyms changed 1,107 declarations.

### Guava collection factories

Replace Guava's collection factories with the constructors of the collections:

| Guava | Java |
|---|---|
| `Lists.newArrayList()` | `new ArrayList<>()` |
| `Lists.newArrayList(collection)` | `new ArrayList<>(collection)` |
| `Lists.newArrayList(1, 2, 3)` | `new ArrayList<>(List.of(1, 2, 3))` |
| `list.addAll(Lists.newArrayList(array))` | `list.addAll(Arrays.asList(array))` |
| `Lists.newCopyOnWriteArrayList(collection)` | `new CopyOnWriteArrayList<>(collection)` |
| `Maps.newHashMap()` | `new HashMap<>()` |
| `Sets.newHashSet()` | `new HashSet<>()` |

- `List.of` makes a list that cannot change. Keep the `new ArrayList<>(...)` around it where code can change the
  list, such as a config default.
- `List.of` does not accept `null` elements. Use `Arrays.asList` for an array.
- Remove the Guava imports, and add the `java.util` imports to the group of `java` imports.

### Code style

Format the code to the Atlantis style:

- Put a space between `if`, `for`, `while`, `switch` or `catch` and its opening parenthesis.
- When a chain of calls continues over more than one line, put the closing parenthesis of the enclosing call on a new
  line, at the indent of the parent.
- Put a blank line after a guard clause. There is no blank line when only variable declarations come before it, or
  when the final `return` comes after it.
- Put a blank line between the logical sections of a method. Variable declarations can be part of a section. A method
  with only a guard and one other statement has no blank lines.
- Use the arrow form of `switch`.

## 11. Mixins in a Tine

Most legacy mods only needed mixins for things Atlantis events now cover. If you do need one:

- Write it against Mojang names; there is no refmap, and Atlantis remaps the jar on Fabric production servers.
- List the config in `tine.json`'s `mixins`.
- Don't target classes that load before Tines are discovered on NeoForge (during mod construction), or Mixin fails
  with "loaded too early". Packet listeners, menus and entities are fine.
- No access wideners; use `@Accessor` and `@Invoker`.
- Reflection that looks up Minecraft members by name breaks on Fabric production, because only bytecode references
  are remapped.

## 12. Testing

Test on every combination you claim to support: Fabric + Cobblemon, NeoForge + Pixelmon, NeoForge + Cobblemon.

**Fabric + Cobblemon (dev).** With Cobblemon on `modLocalRuntime` ([§2](#dev-runtime-with-a-pokémon-mod)), run
`./gradlew runServer`, wait for `Done`, then `./gradlew runClient`. The client needs Cobblemon too, which the dev
runtime gives it.

**NeoForge (Atlantis' dev server).**

1. Build the Tine: `./gradlew build` → `build/libs/<name>-<version>.jar`.
2. In the Atlantis repo, put the Pokémon mod in `neoforge/versions/1.21.1/run/mods/` (never both), and the Tine jar
   in `neoforge/versions/1.21.1/run/config/atlantis/trident/`.
   - **Pixelmon:** `Pixelmon-1.21.1-9.4.2-universal.jar` (Gradle downloads it into its cache when building
     Atlantis).
   - **Cobblemon:** `com.cobblemon:neoforge:1.8.3+1.21.1`, plus KotlinForForge 5.10 or later from
     `https://thedarkcolour.github.io/KotlinForForge/`. KotlinForForge is four jars:
     `kotlinforforge-neoforge` (only the Kotlin libraries), `kfflang-neoforge` (the language provider),
     `kffmod-neoforge` and `kfflib-neoforge`. With only the first, NeoForge reports that Cobblemon "needs language
     provider kotlinforforge".
   - Cobblemon 1.8.3 needs NeoForge newer than its declared `[21,)`; on 21.1.100 it fails with
     `NoSuchMethodError: Registry.getKeyOrNull`. Atlantis builds against 21.1.265.
3. Run `./gradlew :neoforge:1.21.1:runServer`. The NeoForge dev server stops when stdin closes, so drive it over RCON
   (`enable-rcon=true`, `rcon.password=...` in `server.properties`), and set `online-mode=false` to join with a dev
   client.

**What to check,** at least:

- The Tine loads (`♆ Loaded 1 Tine(s)`), and its configs generate with defaults that suit the installed mod.
- Every command, permission and menu works; chat input works, and normal chat still works afterwards.
- Every battle path starts, ends normally, ends by forfeit or command, and ends by a disconnect, and the end is
  handled each time.
- Mod-specific options are hidden or disabled where they aren't supported.
- On a Fabric production server, the jar is remapped on first load (`config/atlantis/trident/.cache`).

## 13. Worked example: AquaGyms

The AquaGyms port touched almost every file. The interesting parts:

| Area | Before | After |
|---|---|---|
| Entrypoint | `@Mod` with FML listeners and a private Forge bus | `AquaGyms` `@Tine` with a Barb |
| Events | 11 Forge `Event` classes on `AquaGyms.EVENT_BUS` | same classes as payloads, keys in `api/AquaGymsEvents` |
| Battle tracking | `GymID`/`GymChallenger` NBT on players and NPCs | in-memory `gym/GymBattles` |
| NPC battles | Pixelmon's own NPC battle, intercepted in `BattleStartedEvent` | `PLAYER_INTERACT_ENTITY` on permanent NPCs → `startTrainerBattle` |
| Team swapping | Pixelmon temporary party mode | explicit teams with `cloneTeams` |
| Showdown | a Pixelmon `PokemonConverterProxy` | `ShowdownFormat` (moved into Atlantis) |
| Rules | Pixelmon `BattleRules` | `BattleRulesAG.getBattleSettings(...)` |
| Team checks | `PlayerPartyStorage`, `PokeBagItem`, shulker NBT | `List<UPokemon<?>>`, `containedItems` |
| Fees | synchronous `EconomyUtils` | asynchronous `helper/EconomyHelper` |
| `/endbattle` | `CommandEvent` + `instanceof EndBattleCommand` | `UEvent.COMMAND` + root literal `endbattle`/`stopbattle` |
| Commands | `AtlantisCommand` | `ArgumentCommand` |
| Editor chat input | `ServerChatEvent` | `UEvent.CHAT` |
| Quests | three Pixelmon quest objectives | removed (no quest API in Pixelmon 9.4) |
| Permissions (9.3) | permission groups | nodes with `GAMEMASTER` defaults; `Command.adminNodes()` and `PermGates.gateNodes()` list the runtime nodes |
| Buttons (9.3) | 243 `Button.of(...)` calls; buttons copied between pages | `Button.builder()` chains with one `.loreLines(...)` for each line; shared buttons in `helper/Buttons` |
| Clicks (9.3) | `onButtonClick` in 41 pages | `.sync().onClick(...)` on each button; `GatedPage` and a `UEvent.PRESS_PAGE` listener for the `PermGates` check |
| Text (9.3) | `ChatFormatting` and a copy of it in `helper/ChatFormatting` | MiniMessage tags; color fields hold tags, and `ColorFieldUI` uses `Colors` |
| Helpers (9.3) | `GuiHelper`, `LevelHelper`, `ModItems`, `Position`, `RandomHelper`, `ReflectionHelper` | `Colors`, `ConfigurableLevel.getOrOverworld`, `PokemonItems`, `LocalPosition`, `RandomUtils`, `ReflectionUtils` |
| Java | Lombok, explicit local types, Guava collection factories | accessors by hand, `var`, constructors of `java.util` collections |

Testing found three Atlantis bugs that only show on a real server, all fixed in the same effort: Pixelmon battles
never started (`BattleBuilder` needed `registryAccess`), the Cobblemon integration never activated on 1.8 (Atlantis
looked for a `CobblemonKt` class that no longer exists), and Showdown formes like `Ninetales-Alola` lost their form on
Cobblemon. Treat "it compiles" as the start of testing, not the end.

Atlantis gained, in the same effort: Pixelmon 9.4.2 / Cobblemon 1.8.3 / NeoForge 21.1.265 support, the server lifecycle, chat,
command, entity interaction and entity join events, `EntityUtils.persistentData`, trainer battles and
`BattleSettings`, `UTrainer`, battle clauses, `PokemonFeature`, Showdown import and export, `containedItems`,
`PlayerSkins`, and `ArgumentCommand`.

## 14. Porting checklist

- [ ] Tine project builds with the right plugin version; `tine.json` is correct.
- [ ] `@Mod` → `@Tine` + `@Tine.Barb`; no templated constants or Atlantis checker left.
- [ ] Mechanical renames done ([§4](#4-old-atlantis-api-to-atlantis-9)).
- [ ] All Forge events moved to `UEvent`s; own events are payloads with own keys.
- [ ] No `com.pixelmonmod` imports; Pixelmon types replaced by wrappers or own enums.
- [ ] Removed Pixelmon features (quests, temporary parties) removed, not stubbed.
- [ ] Mod-specific features gated by `supports(...)`; config defaults picked per mod.
- [ ] Every permission check gives a `PermissionDefault`; nodes from configs are listed by a `@DynamicPermissions` method.
- [ ] No node is made from typed text; offline players are checked through a `PlayerReference`.
- [ ] Buttons use `Button.builder()`, not `Button.of`.
- [ ] No `onButtonClick` override is left; handlers that need the server thread are `.sync()`; clicks outside the
  screen use `outsideScreenClick`.
- [ ] Text uses MiniMessage tags; no `ChatFormatting` is left.
- [ ] The mod's copies of Atlantis helpers are deleted.
- [ ] Economy optional and asynchronous.
- [ ] Commands on `ArgumentCommand` or Brigadier; config-driven names use `CONFIG.orElse`.
- [ ] Item NBT replaced with data components.
- [ ] Lombok removed; accessors are named after their fields.
- [ ] Locals use `var` where the initializer gives the type; no Guava collection factories are left.
- [ ] Code follows the Atlantis style ([§10](#code-style)).
- [ ] Tested on Fabric + Cobblemon, NeoForge + Pixelmon and NeoForge + Cobblemon ([§12](#12-testing)).
