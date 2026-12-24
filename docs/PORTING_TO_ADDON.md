# Porting a legacy Atlantis mod to an addon

This guide is for turning an old Forge (1.16–1.20) Atlantis mod, usually one built on Pixelmon, into an **addon**: a
single loader-agnostic jar that Atlantis loads on Minecraft 1.21.1 under NeoForge or Fabric, with Pixelmon or
Cobblemon. AquaGyms was the first mod ported this way, and its port is used as the worked example throughout (see
[Worked example](#16-worked-example-aquagyms)).

This guide tells you how to move old code, and what to review and redesign on the way. Before you start, read the
[`tine-example`](../../tine-example) README for the basics of an addon project, and then the
[addon style guide](ADDON_STYLE_GUIDE.md), which gives the rules that the code must obey when you are done.

Work in this order: move the code ([§2](#2-project-setup) to [§10](#10-mixins)), review its logic
([§11](#11-bugs-that-a-port-carries)), redesign what has no local fix ([§12](#12-redesign-during-a-port)), test
([§14](#14-testing)) and deploy ([§15](#15-deployment)). The [working method](#13-working-method) applies to each
step.

## Contents

1. [Is an addon the right fit?](#1-is-an-addon-the-right-fit)
2. [Project setup](#2-project-setup)
3. [Lifecycle](#3-lifecycle)
4. [Old Atlantis API to Atlantis 9](#4-old-atlantis-api-to-atlantis-9)
5. [Forge events to Atlantis events](#5-forge-events-to-atlantis-events)
6. [Your mod's own events](#6-your-mods-own-events)
7. [Pixelmon to the Atlantis Pokémon API](#7-pixelmon-to-the-atlantis-pokémon-api)
8. [Minecraft 1.20 to 1.21.1](#8-minecraft-120-to-1211)
9. [Java cleanup](#9-java-cleanup)
10. [Mixins](#10-mixins)
11. [Bugs that a port carries](#11-bugs-that-a-port-carries)
12. [Redesign during a port](#12-redesign-during-a-port)
13. [Working method](#13-working-method)
14. [Testing](#14-testing)
15. [Deployment](#15-deployment)
16. [Worked example: AquaGyms](#16-worked-example-aquagyms)
17. [Porting checklist](#17-porting-checklist)

## 1. Is an addon the right fit?

An addon is server side only, unless it has a client part (see [Client part](ADDON_STYLE_GUIDE.md#client-part)). It
compiles against `atlantis-common` and vanilla Minecraft only, and cannot register blocks, items, entities or menus
(see [Limits of an addon](ADDON_STYLE_GUIDE.md#1-limits-of-an-addon)). If a mod needs any of
those, it should stay a normal per-loader mod.

## 2. Project setup

1. Copy `tine-example` (or start from the existing addon skeleton the mod was copied into). Keep `.gitignore`, the
   Gradle wrapper, `settings.gradle.kts` and `build.gradle.kts`.
2. Set the version of the settings plugin to the Atlantis version you target, in `settings.gradle.kts`, and apply the
   addon plugin without a version in `build.gradle.kts` (see [Dev runs](ADDON_STYLE_GUIDE.md#dev-runs)):
   ```kotlin
   plugins { id("de.waterdu.atlantis.addon.settings") version "10.0.0" }
   ```
   ```kotlin
   plugins { id("de.waterdu.atlantis.addon") }
   ```
3. Delete `mods.toml`, `pack.mcmeta`, `META-INF/accesstransformer.cfg`, and any Forge-only resources.
4. Write `src/main/resources/addon.json` (see [Project](ADDON_STYLE_GUIDE.md#2-project)). Constants like `"${mod_id}"`
   in Java code must become literals, because only `addon.json` is templated.
5. If the mod uses Lombok, remove it (see [§9](#lombok)). The addon plugin does not add it. To compile while you port,
   add it for a short time:
   ```kotlin
   dependencies {
       compileOnly("org.projectlombok:lombok:1.18.34")
       annotationProcessor("org.projectlombok:lombok:1.18.34")
   }
   ```
6. Replace the `@Mod` class with an `@Addon` class and an `@Addon.Setup` entrypoint (see
   [Project](ADDON_STYLE_GUIDE.md#2-project)). There can be only one `@Addon` class per jar. Delete any
   `AtlantisChecker`-style "is Atlantis installed" guard.
7. Replace log4j loggers with `TridentLogger`. Remove the name of the mod from the messages: `TridentLogger` puts it in
   front of each line (see [Project](ADDON_STYLE_GUIDE.md#2-project)).
8. If the mod's version is shown anywhere, read it at runtime instead of from a templated constant.

To run the addon with Pixelmon, Cobblemon or Vault, or on NeoForge or Arclight, select its cells (see
[Dev runs](ADDON_STYLE_GUIDE.md#dev-runs)).

## 3. Lifecycle

| Forge | Addon |
|---|---|
| `@Mod` constructor, `FMLCommonSetupEvent` | `@Addon.Setup` |
| `FMLLoadCompleteEvent` | `@Addon.Setup`, or `UEvent.SERVER_STARTING` if it needs other mods to be set up |
| `ServerStartingEvent` | `UEvent.SERVER_STARTING` (on NeoForge, `server()` is still `null`) |
| `ServerStartedEvent` | `UEvent.SERVER_STARTED` (configs are loaded by now) |
| `ServerStoppingEvent` / `ServerStoppedEvent` | `UEvent.SERVER_STOPPING` / `UEvent.SERVER_STOPPED` |
| `RegisterCommandsEvent` | `new MyCommand().register()` from the setup method (see [Commands](#commands-atlantiscommand-to-an-addoncommand-tree)), or `CommandRegistry.register(dispatcher -> ...)` |
| Config loaded callbacks | `CONFIG.loaded().thenAccept(...)` (see [Loading and reloading](ADDON_STYLE_GUIDE.md#loading-and-reloading)) |
| `PlayerLoggedInEvent` work that needs the data of the player | `PlayerData.onLogin(player)` |

Old code often read a command name from a config while it registered the command. In an addon, configs load after
commands are first built (see [Lifecycle](ADDON_STYLE_GUIDE.md#3-lifecycle)).

### Threads, state and logs

An addon can be torn down and set up again in a running server, so Atlantis owns its threads (see
[Teardown](ADDON_STYLE_GUIDE.md#teardown)). Atlantis 10.0.0 replaces these legacy patterns:

| Legacy | Atlantis 10.0.0 |
|---|---|
| a thread pool in a static initializer, such as `AtlantisThreadPool.createNewThreadPool(...)` | `AddonContext.of(ID).executor(name, threads)` in the setup method |
| a task on that pool to wait a moment, or a tick counter for a delay | `AddonContext.of(ID).scheduler().schedule(...)` |
| a thread of the mod | `AddonContext.of(ID).thread(name, task)` |
| no cleanup; static maps and queues that live until the server stops | an `@Addon.Teardown` method that clears them, and `onTeardown(action)` |
| a `try`/`catch` around a whole tick listener, so that one error does not stop the tick | nothing: Atlantis logs the error of a listener and calls the next listeners |
| `"[AquaGyms] "` in a log message | nothing: `TridentLogger` puts `♆ [AquaGyms]` in front |

Before you add the teardown method, list each static field of the mod. AquaGyms' Teardown ends the gym battles as a
server stop does, refunds and stops each battle start, and clears its maps.

## 4. Old Atlantis API to Atlantis 9

Most renames are mechanical, and a script handles them well; AquaGyms' port did them across 90 files at once. Do
these first, then fix what's left by hand.

### Config and data

| Old | Atlantis 9 |
|---|---|
| `@AtlantisConfig(modID = ..., path = ...)` | `@FileBackedObject(mod = ..., path = ...)` |
| `loadOrder = LoadOrder.FIRST` | `order = LoadOrder.FIRST` |
| `lang = true` | a lang file (see [Lang classes to lang files](#lang-classes-to-lang-files)) |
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
| `CONFIG.getFor(Player.class, uuid).getNow(null)` for an online player | `CONFIG.loadedData(Player.class, uuid)`, which gives `null` while the data loads. Handle the `null`. |
| a loop over `CONFIG.getAll(Gym.class)` to find one by its name or ID | `CONFIG.byIdentifier(Gym.class, id)` |
| a loading flag of the mod | `CONFIG.loaded()` and `CONFIG.isLoading()` |
| `CONFIG.load(X.class)` for each class in a reload command, and a reply at once | `CONFIG.reload(X.class, Y.class)`: one future for the whole load |
| a file that failed to read is renamed to `.invalid`, and the player gets new default data | the file stays as it is and is never saved over; `CONFIG.config(X.class).readFailures()` lists it; a read of one instance (`CONFIG.get(Player.class, uuid)`) completes with a `ReadFailureException`, and the player gets no data until the file reads |
| a save of every config at start, or of each file after a read | nothing: Atlantis writes a file at start only if its bytes change |
| `Concurrency.sync(...)` in `onLogin` for database storage | nothing: `onLogin` runs on the server thread for every storage |
| a UUID or a list index as the reference to a thing that an admin defines | a `String` ID that `identifier()` returns (see [The shape of the data](ADDON_STYLE_GUIDE.md#the-shape-of-the-data)) |

See [Loading and reloading](ADDON_STYLE_GUIDE.md#loading-and-reloading) for what a reload and a failed file mean for
references.

### UI pages

| Old | Atlantis 9 |
|---|---|
| `getPageOptions(PlayerReference)` | `options(PlayerReference)` |
| `PageOptions.builder().setTitle(...).setRows(...).setInventoryHidden(...)` | `.title(...).rows(...).inventoryNavigation()` |
| "Go Back", page buttons and "Close" in the last chest row, at slot numbers from a config | the places of `Navigation` below the chest: `previousPage()`, `back()`, `nextPage()`, `bar(column)`, actions at `action(column)`; drop the slot settings of these buttons (see [Navigation](ADDON_STYLE_GUIDE.md#navigation)) |
| `options.getRows()` | `options.rows()` |
| `addButtons(PlayerReference, Set<Button>)` | `addButtons(PlayerReference, ButtonCollector)`; `collector.collect(button)` |
| `onButtonClick(PlayerReference, int, ClickState)` | click handlers on the buttons (see below). `onButtonClick(PlayerReference, int, Click)` is only for clicks in slots without a button. |
| `clickState.getStyle() == ClickState.ClickStyle.SHIFT` | `click.style().isShift()` (also `isNormal()`) |
| `clickState.getButton() == ClickState.MouseButton.MIDDLE` | `click.button().isMiddle()` |
| `Button.builder().setName(...).setItem(...).setIndex(...).setLore(...).addLoreLine(...)` | `Button.builder().name(...).item(...).index(...).lore(...).loreLine(...)` |
| `Button.of(name, lore, item, index)` | `Button.builder()` (see below) |
| `.item(new ItemStack(Items.PAPER))` | `.item(Items.PAPER)` |
| `container.getInnerContainer().getPage()` | `container.atlantisInventory().page()`; `AtlantisUI.currentContainer(player)` returns the container or `null` |
| `AtlantisUI.open(player, new XUI(this))` to show a change | `AtlantisUI.update(player, page)` |
| a destructive button that acts on one click, or a confirm flag of the page | `ConfirmedButtons.confirmed(builder, lore, armedName, action)` or `shiftConfirmed(builder, lore, action)` (Atlantis 10.0.0) |

`Button` *instances* still have `setName`/`setItem`/`setIndex`; only the builder methods were renamed. Rename them
inside `Button.builder() ... .build()` and `new Button.Builder() ... .build()` chains only.

**Use the builder instead of `Button.of`.** `Button.of(name, lore, item, index)` is
`Button.builder().name(name).lore(lore).item(item).index(index)`. Give each line of the lore its own call, with the
method that [Buttons](ADDON_STYLE_GUIDE.md#buttons) gives for it.

- AquaGyms' first conversion gave each line its own `lore(...)`, so its buttons showed only their last line.
- `Button.of` split lang text at each `\n`. `loreLines` does the same, so lang text with line breaks still shows as
  more than one line. `loreLine` would show it as one line.
- Keep the arguments in their old order. A counter such as `index(i++)` then counts as before.
- AquaGyms converted 243 calls with a script that reads the source with the JDK's parser (`com.sun.source`). It split
  the lore at literal `\n` and at `TextHelper.NEWLINE`. A regex cannot find the end of a multi-line call reliably.

**Put the click logic on the buttons.** Move each branch of `onButtonClick` to the button that `addButtons` makes at
that slot in the same state, then delete the override (see [Clicks](ADDON_STYLE_GUIDE.md#clicks)).

- Keep the old `click.style()` and `click.button()` checks in the handler.
- `onButtonClick` ran on the server thread. To keep the old thread, put `.sync()` before `.onClick(...)`.
- Move the handling of slot `-999` to `PageOptions.builder().outsideScreenClick(...)`. An editor page of the kit
  already keeps itself in `EditorHistory` on that click (see [Editors](#editors-field-pages-to-the-editor-kit)).
- A handler runs only on a slot that has a button, but `onButtonClick` ran for every slot. Look for old logic that also
  reacted to empty slots, for example page buttons that are not shown on the first page, or list code that computed an
  entry from any slot. Give that logic a button, or remove it. AquaGyms removed it in several pages, because it was
  accidental.
- A check that ran before every click becomes one `UEvent.PRESS_PAGE` listener. A permission gate in an editor
  becomes `requires(node, fallback)` of the editor kit.
- Buttons that pages copied from each other become methods that return a `Button.Builder`. AquaGyms keeps them in
  `helper/Buttons`.

### Editors: field pages to the editor kit

Legacy mods have admin editors with one hand-written page for each kind of field. Replace them with the editor kit
(see [Editors](ADDON_STYLE_GUIDE.md#editors)):

| Old | Atlantis 10 |
|---|---|
| `clazz.getDeclaredField("turnTime")`, or a helper of the mod over it | `Binding.config(CONFIG, Settings.class).section("battle").field("turnSeconds")` |
| a field page with a config class and an instance, `instance != null ? instance : CONFIG.get(clazz)` | `Binding.target(object, save)`, `Binding.config(...)`, `target.section(...)` |
| "Save and Go Back", or a save only on some pages | every write saves through the binding; "Go Back" only goes back |
| `AtlantisUI.open(player, new XFieldUI(this))` to show a change | `refresh(player)` (`AtlantisUI.update`) |
| `NumericalFieldUI` with three steps and `(int)` casts | `NumberPage` / `fields.number(...)` with `.steps`, `.range` and typed values |
| `ColorFieldUI`, `ItemFieldUI`, `SlotFieldUI`, `SlotListFieldUI`, `LocationFieldUI` | `ColorPage`, `ItemPage`, `SlotPage`, `SlotListPage`, `LocationPage` |
| a slot picker that closes on a middle click | "Go Back" below the menu, any click |
| a chat listener that dispatches on field names | `TextPage`, or `ListPage.adds(prompt, parser)` |
| a list page whose handler looks up the entry by slot | `ListPage` with `.opens`, `.removable()`, `.reorderable()`, `.adds(...)` |
| a delete button on a plain or a shift click | `ConfirmedButtons.confirmed(...)` or `shiftConfirmed(...)` |
| a config of page class, slot and node (`PermGates`), checked when the page opens | `this.requires(node, fallback)` in the constructor of the first page, `field.requires(node, fallback)` for a part; the kit checks them again at each click, prompt answer and `ListPage.add` |
| an action that ends later, after a lookup or a wait, and changes data without a check | `if (page.allowsChange(player)) { ... }` before the change |
| a static map of the last page (`LastEditorUI`) | `EditorHistory.reopen(player)`: it opens the kept page while the player passes its gates, else the first page above it that the player may see, and gives `null` when nothing opens, so the command opens the first page |
| a settings page with `i++` slots over two pages | one `SettingsPage` with one `fields.x(...)` line for each setting |
| a small page of settings that has no class of its own | `SettingsPage.of(title, parent, rows, (page, fields) -> ...)` |
| a slot value `-1` that hides a button, which the slot picker cannot set | `fields.slot(...).configure(page -> page.none(-1))` |
| a list page with buttons of its own, or a delete that also cleans up | `ListPage.controls(...)`, `.removable(entry -> ...)` |
| a list entry that a wizard of chat lines makes, and that can only be deleted and typed again | `ListPage.opens(...)` to an edit page with a field for each value |
| a chat edit of lang text that loses the spaces at its ends | `TextPage.prompt(prompt)` with a `ChatPrompt` that has `keepWhiteSpace()` |

- Port the settings page first: list every setting in `addFields`, in the old order. The kit lays them out.
- Give each binding the name of the Java field, not the key in the file. A wrong name fails when the page builds, so
  build every page once in a unit test with `AddonTesting.buttons(page, AddonTesting.operator())` (see
  [Testing](ADDON_STYLE_GUIDE.md#15-testing)).
- A value in a unit other than the stored one, such as hours stored as milliseconds, becomes a `Binding.of(...)` or
  `binding.map(...)` that converts. A setting that rebuilds something, such as the command name, gets
  `.onChange(...)`.
- Keep pages that are specific to the addon, such as a team picker. Extend `EditorPage` so that they get "Go Back",
  gates and the outside click. Move their own actions to `navigation().action(column)` and use the chest row that
  "Go Back" and the controls held for content, or one row fewer.

### Items, levels, text, permissions

| Old | Atlantis 9 |
|---|---|
| `ParsedItemStack` | `ConfigurableItemStack` (same `of(...)`, `stack()`, `newStack()`) |
| `LazyLevel` | `ConfigurableLevel`; `getLevel()` is `get()`, `getKey()` is `key()` |
| `PermissionUtils.canUse` / `hasPermission` | `Permissions.check(source, node, PermissionDefault.X)` |
| `Concurrency.mainThread(...)` | `Concurrency.sync(...)` |
| `MessageUtils.sendToAllExcept(...)` | loop over `ServerUtils.players()` |
| `pixelmon.util.EconomyUtils` | `Mods.economy()` (asynchronous; see [Configs and data](ADDON_STYLE_GUIDE.md#4-configs-and-data)) |
| `ForgeRegistries.ITEMS` | `BuiltInRegistries.ITEM` |
| `Entity.getPersistentData()` | `EntityUtils.persistentData(entity)` |
| `AtlantisCommand` | `AddonCommand` (see [Commands](#commands-atlantiscommand-to-an-addoncommand-tree)) |

Give each permission check the default that keeps the old behaviour on servers without a permission mod, and list
the nodes from configs in a `@DynamicPermissions` method (see [Permissions](ADDON_STYLE_GUIDE.md#8-permissions)). Old
code often built a node from typed text, such as `"aquagyms.admin." + args[0]`: replace it. AquaGyms now gives each
sub-command a constant node, such as `aquagyms.admin.addgymleader`, through `requires(node, default)` of its
`AddonCommand`. It keeps the old node names, so servers keep their permissions, and it needs no `@DynamicPermissions`
method.

### Text: convert text to MiniMessage

MiniMessage is the one format for text in Atlantis and in every addon (see [Text](ADDON_STYLE_GUIDE.md#7-text)). A port
converts all text that the mod writes: code, the defaults of lang and config classes, examples, help lines and
prompts. Nothing of the addon keeps a legacy `&` or `§` code, `ChatFormatting` or `TextFormatting`. Owners' files are
not converted: Atlantis still reads their legacy codes, so an old file keeps its look.

**Code.** Replace each `ChatFormatting` (and `TextFormatting` of older Forge code) with a constant of `Tags`
(`de.waterdu.atlantis.util.text.Tags`, Atlantis 10.0.0 and later):

| Old | Atlantis 10 |
|---|---|
| `ChatFormatting.X` or `TextFormatting.X`, for each color and style, such as `ChatFormatting.DARK_AQUA` | `Tags.X`, such as `Tags.DARK_AQUA` |
| `ChatFormatting.AQUA + "Gyms"` | `Tags.AQUA + "Gyms"` |
| `ChatFormatting.GRAY + " - " + name + ChatFormatting.GRAY + " "` | `Tags.GRAY + " - " + name + Tags.GRAY + " "` |
| `(open ? ChatFormatting.GREEN : ChatFormatting.RED) + "Open"` | `(open ? Tags.GREEN : Tags.RED) + "Open"` |
| `ChatFormatting.RESET + "" + ChatFormatting.GRAY + line` in lore | `Tags.GRAY + line` |
| `text.prepend(ChatFormatting.GRAY)` | `text.prepend(Tags.GRAY)` |
| a `ChatFormatting` color field in a config | a `String` field that holds a tag, with a literal default such as `"<white>"` |
| `ChatFormatting.values()`, `getFriendlyName()`, wool from the color's metadata | `Colors.named()`, `Colors.friendlyName(tag)`, `Colors.wool(tag)` (Atlantis 9.3.3 and later) |
| a tag literal in code, such as `"<red>No spaces!"` | `Tags.RED + "No spaces!"` |
| `Text.builder().style(ChatFormatting.RED).append("Closed").build()` | `Text.of(Tags.RED + "Closed")` |

- `ChatFormatting.GRAY` turned off an earlier bold, but `Tags.GRAY` does not. Where the old text relied on this, close
  the style with `Tags.close(Tags.BOLD)` or add `Tags.RESET`, but not at the start of a lore line (see
  [Text](ADDON_STYLE_GUIDE.md#7-text)). AquaGyms' `TextHelper.NEWLINE` is `"\n" + Tags.GRAY`.

**Defaults.** Write the default of each lang and config field with tags, as one literal that the owner reads in the
file (not with `Tags` constants). Each legacy code becomes its tag. This is what Atlantis' reader of legacy codes
(`TextUtils.colorize`) accepts, in either case, after `&` or `§`:

| Legacy | MiniMessage |
|---|---|
| `&0` `&1` `&2` `&3` | `<black>` `<dark_blue>` `<dark_green>` `<dark_aqua>` |
| `&4` `&5` `&6` `&7` | `<dark_red>` `<dark_purple>` `<gold>` `<gray>` |
| `&8` `&9` `&a` `&b` | `<dark_gray>` `<blue>` `<green>` `<aqua>` |
| `&c` `&d` `&e` `&f` | `<red>` `<light_purple>` `<yellow>` `<white>` |
| `&k` `&l` `&m` `&n` `&o` | `<obfuscated>` `<bold>` `<strikethrough>` `<underlined>` `<italic>` |
| `&r` | the closing tags of what is open, such as `</bold>`, or `<reset>` (which also ends the tags before it; never at the start of a lore line) |
| `&&` (a literal `&`) | `&` |
| `&#FF5555` | `<#ff5555>` |
| `&#@55FFFF-00AAAA`, with more `-RRGGBB` for more colors | `<gradient:#55ffff:#00aaaa>...</gradient>`, closed where the next code was; with one color, `<#55ffff>` |
| `&#FF5555[lo]` or `&#@...[lo]`: the codes `k` to `o` in brackets right after a hex or gradient code | the color tag, then `<bold>`, `<italic>` and so on. The brackets also turn each decoration that they do not name off, so add `<!bold>` and the others where the text before set them; `[r]` turns all of them off. |
| empty brackets `[]` right after a hex or gradient code | nothing: they set no decoration and are not text |
| `\[` (a literal `[`, which keeps brackets after a hex code as text) | `[` |
| `&#` without 6 hex digits | the same text: it was never a code |

Traps (each one changes the look if you miss it):

- **A legacy color code turns the decorations off, a tag does not.** `&6&lGold &7plain` is
  `<gold><bold>Gold</bold> <gray>plain`: close the decoration where the next color code was.
- **Any code ends a hex or gradient color.** `&#FF5555Red&lBold` shows "Bold" bold without the red: it is
  `<#ff5555>Red</#ff5555><bold>Bold`.
- **`&r` and `<reset>`.** `<reset>` ends every tag before it, also a prefix that the text is appended to. Prefer the
  closing tag of what must end.
- **A code at the start of a value.** Since Atlantis 10.0.0 a value keeps its look to itself (see
  [Text](ADDON_STYLE_GUIDE.md#7-text)): a value such as `&bMisty` or `<aqua>Misty` no longer colors the text after
  it. A default that relied on that, such as `&7Leader %leader%!` where the "!" took the color of the leader, needs
  that color in its own text. The `&7` that ended a value's color before is now only the color of the text after it:
  keep it as `<gray>`.
- **Convert a prefix and its messages together.** A prefix is joined to a message as text, so a tag prefix in front
  of a legacy message, or the reverse, mixes the two forms; AquaGyms converted its messages first and its prefixes
  last, with the pins below green after each commit.

**Prove that the look did not change.** Before you convert, pin what a client shows for each text, part by part
(color and each decoration), with realistic values and with values that hold legacy codes, as an owner's file can.
Atlantis' `TextPinsTest` with its test helper `ShownText`, and AquaGyms' `LangLooksTest` (pins in `lang-looks.txt`,
its helper `helper/ShownText`), do this. Convert, and run the pins: a changed pin is a changed look. Then guard the
result: a unit test asserts `AddonTesting.legacyCodes(Settings.class)` is empty for each config class, the build of the
lang file warns about each legacy code in it, and a scan of the string constants of the compiled classes, such as
AquaGyms' `LegacyCodesTest`, finds legacy codes in code.
- Atlantis has texts for players in its own lang file: chat prompts, confirmed buttons, page and back buttons, and
  the `help` and `about` of an `AddonCommand` (see [Text](ADDON_STYLE_GUIDE.md#7-text)). Drop the mod's copy of such a
  text, unless it must look like the other texts of the addon.
- Delete the mod's own copy of `ChatFormatting`, such as AquaGyms' `helper/ChatFormatting`.
- Rename the placeholders of the old mod to descriptive names between two `%` (see
  [Text](ADDON_STYLE_GUIDE.md#7-text)): the `%p`, `%l` and `%g` of AquaGyms' battle broadcast became `%challenger%`,
  `%leader%` and `%venue%`, and the `@p`, `@l` and `@g` of its reward commands became `%player%`, `%leader%` and
  `%facility%`. Change the defaults and the docs; old files need no alias.
- Rename the numbered arguments of the lang texts too, because Atlantis 10.0.0 fills only names: `"%1's %2 Team"`
  becomes `"%leader%'s %facility_kind% Team"`, and its call `Config.format("viewTeamTitle", name, parent.facilityName())`
  becomes
  `Strings.View.TeamTitle.format(Placeholders.LEADER.with(name), Placeholders.FACILITY_KIND.with(parent.facilityName()))`
  (see [Lang classes to lang files](#lang-classes-to-lang-files)).
  - First list the meanings: one name for each value in the whole addon, declared once as a `Placeholder` constant.
    Reuse the names that the addon already has.
  - Change each text and its calls together. A call whose entry is a variable, such as `venue.kind().promoted()`,
    gets the same names in each text that it can pick.
  - The compiler finds each call: a plain value in place of a `Placeholder.Value` does not compile.
  - The build of the lang file fails on each `%1` or `%p` that stays.

### Lang classes to lang files

Since Atlantis 10, the texts of a mod or an addon are in one TOML lang file, `META-INF/atlantis/lang.toml`, and the
build generates a class of typed entries from it (see [Lang files](ADDON_STYLE_GUIDE.md#lang-files)). Lang classes and
their string keys are removed. Convert the lang classes of each mod in these steps. In Claude Code, the
`convert-lang-class` skill follows them.

0. **Move to Atlantis 10:** set the addon plugin to `10.0.0`, or for another mod `atlantis-common` and the
   `de.waterdu.atlantis.lang` plugin. `generateLangClass` exists only from 10. After a new local publish of the same
   version, build once with `--refresh-dependencies`.
1. **Find the lang classes:** each class with `@I18nFile` or `@FileBackedObject(i18n = true)`, and the wrapper that
   calls `CONFIG.format`, `formatPositive`, `formatNeutral` and `formatNegative`, such as AquaGyms' `helper/Config`. A
   mod with more than one lang class gets one lang file for all of them.
2. **Named placeholders first.** If a text has `%1` or `%p`, give it named placeholders as
   [Text](#text-convert-text-to-minimessage) tells, before you go on.
3. **List the texts:** every public `String` and `Message` field that is not `static`, in order, with its exact
   default. The key is the field name in snake case: `gymDoesntExist` is `gym_doesnt_exist`. An acronym is one word:
   `permanentNPCs` is `permanent_npcs`.
4. **Map the prefixes:** `prefixNeutral` to `prefixes.prefix`, `prefixPositive` to `prefixes.success` and
   `prefixNegative` to `prefixes.warning`. A missing one is the neutral prefix with `<green>` or `<red>` in place of
   its last color. If the class has no prefix, write a neutral prefix in the shape of Atlantis' own, the name of the
   mod in brackets and then the information color, such as `<black>[<aqua>Example<black>]<gray> `, and make the other
   two from it by the same rule.
5. **Group the keys:** put each text in a table of the page, command or feature that uses it, and drop the words
   that the table names from the key: `previous_page` of the players page becomes `previous` in `[page]`, and
   `gym_doesnt_exist` becomes `doesnt_exist` in `[gym]`. Find the user of each text from its call sites; a shared first
   word is a hint, not the rule. Nest a table for a part of a page or a sub-command. Keep a text at the top level only
   if many places use it. A key cannot be next to a table of the same name, such as `forfeit` next to `[forfeit]`;
   rename one of them. Check the names against the rules of [Lang files](ADDON_STYLE_GUIDE.md#lang-files). Have the
   table of each field and its path, the prefixes included, reviewed before you write the file.
6. **Write `src/main/resources/META-INF/atlantis/lang.toml`** with the `[prefixes]` table and every text exactly as it
   was, and run `./gradlew generateLangClass`. Fix what the generator reports.
   - A Java string literal is a valid TOML basic string when it uses only the escapes `\"`, `\\`, `\n`, `\t` and
     `\uXXXX`.
   - A `Message` with an article or a plural is an inline table: `day = { message = "%count% day", plural = "s" }`.
   - An addon gets the class from the addon plugin. Another mod applies the `de.waterdu.atlantis.lang` plugin and sets
     `atlantisLang { modId = ... }` to the mod ID that the loader gives the mod. With another ID, the entries give
     their defaults and Atlantis ignores `config/<id>/lang.toml`, with no error.
7. **Check the texts:** remove the lang annotation from the old class, so that it compiles as a plain class, and move
   its public `static` fields to another class. Add the temporary test below, with `PATHS` filled from the table of
   step 5 and `OldMessages` replaced by the old class. It compares the default of each old field with the entry at
   its path in the lang file. On Atlantis 10 the main code and the tests do not compile until the old calls and the
   old test helpers are gone: do steps 8 and 9, then run the test. Keep the old class until the test passes, then
   delete the test and the old class.
8. **Change the call sites:** `format("key", values)` to `Strings.Group.Key.format(values)`; `neutral`, `positive`
   and `negative` to `prefixed`, `success` and `warning`; a direct field read to `.format()`; a `Message` used with
   its article or plural to `article()` or `plural(count)`. A key that the code picks at runtime becomes a
   `LangEntry` that it picks. Delete the wrapper. A search for the old calls finds nothing. `CONFIG.reload()` with no
   classes reads the lang file too. A reload with classes, such as `CONFIG.reload(Gym.class, EliteFour.class)`, does
   not: also call `LangRegistry.reload(Strings.MOD)`, and if it gives `false`, report a failure.
9. **Tests:** replace `AddonTesting.placeholders` and `oldPlaceholders` with assertions on `LangEntry.placeholders()`,
   or delete them. Remove the lang classes from `AddonTesting.configs(...)` and `legacyCodes(...)`. A test that changed
   a text with `AddonTesting.put(langInstance)` now calls `AddonTesting.text(Strings.Group.Key, "text")` (see
   [Testing](ADDON_STYLE_GUIDE.md#15-testing)).
10. **Prefixes and colors:** after the test passed, choose `format`, `prefixed`, `success` or `warning` for each text
    by the rule of [Lang files](ADDON_STYLE_GUIDE.md#lang-files), and remove the color at the start of a text that its
    prefix now gives, such as the `<red>` of an error. This changes defaults, so it comes after the test.
11. **Docs and changelog:** update the docs and READMEs that name the lang class, its keys, `lang.json` or the removed
    `AddonTesting` methods. In the changelog, tell owners that `lang.json` is no longer read, and that they apply their
    edits again in `lang.toml`.

The test needs JUnit 5, which the addon plugin adds, and AssertJ. Add AssertJ for the time of the test, unless the
project has it:

```kotlin
dependencies {
    testImplementation("org.assertj:assertj-core:3.27.3")
}
```

`LangFile` also needs night-config at runtime. The test runtime of an addon gets it from `atlantis-fabric`. Another mod
adds `testRuntimeOnly("com.electronwill.night-config:toml:3.8.3")` if the test fails with a `NoClassDefFoundError` of
`com.electronwill.nightconfig`.

```java
class LangConversionTest {

    private static final Map<String, String> PATHS = Map.of("gymDoesntExist", "gym.doesnt_exist");

    @Test
    void everyOldTextIsInTheLangFile() throws Exception {
        var entries = LangFile.parse(new String(LangConversionTest.class.getResourceAsStream("/" + LangFile.PATH).readAllBytes(), StandardCharsets.UTF_8)).entries();
        var old = new OldMessages();
        for (var field : OldMessages.class.getFields()) {
            var value = field.get(old);
            var expected = value instanceof Message message ? message : Message.of(String.valueOf(value));
            var actual = entries.get(PATHS.get(field.getName()));
            assertThat(actual).as(field.getName()).isNotNull();
            assertThat(LangMerge.same(actual, expected)).as(field.getName()).isTrue();
        }
    }
}
```

`LangFile` and `LangMerge` are in `de.waterdu.atlantis.lang`, and `Message` in `de.waterdu.atlantis.file`. `Map.of`
takes at most ten pairs: for more, use `Map.ofEntries(Map.entry(...), ...)`.

### Helpers that Atlantis has

Old mods have their own copies of helpers that Atlantis now has. Delete the copy and use the helper of Atlantis. The
rows above `TextHelper.counter` need Atlantis 9.3.3 or later, the others, and the rows that say so, need 10.0.0.

| Mod helper (AquaGyms) | Atlantis |
|---|---|
| `GuiHelper.getWoolForMetadata(metadata)` | `Colors.wool(tag)` |
| `LevelHelper.getWorldOrOverworld(level)` | `level.getOrOverworld()` on the `ConfigurableLevel` |
| `ModItems.pick`, `shared` | a constant of `PokemonItems` (10.0.0), such as `PokemonItems.THUNDER_STONE.configurable()`; `PokemonItem.of(pixelmonId, cobblemonId, vanillaId)` only for an item that it does not list |
| `ModItems.namespace`, `isPixelmon` | `PokemonItems.namespace()`, `isPixelmon()` |
| the item paths of `PotionRestriction.MEDICINE` | `PokemonItems.medicine()` (10.0.0), the medicine of both mods; `pokeBalls()`, `battleItems()`, `gems()`, `zCrystals()`, `berries()` and `badges()` for the other groups |
| `Position` | `LocalPosition`: `new LocalPosition(blockPos, xRot, yRot)`, `LocalPosition.ZERO` |
| `RandomHelper.getRandomElementFromCollection(collection)` | `RandomUtils.element(collection)` |
| `RandomHelper.nextInt(bound)` | `RandomUtils.getRandom().nextInt(bound)` |
| `ReflectionHelper.field(type, name)` | `ReflectionUtils.declaredField(type, name)` |
| `field.get(target)`, `field.set(target, value)` in a `@SneakyThrows` method | `ReflectionUtils.read(field, target)`, `write(field, target, value)` |
| `TextHelper.counter(n)` | `TextUtils.ordinal(n)`, or pick a lang entry by `TextUtils.ordinalSuffix(n)` |
| `TimeHelper.millisecondsToHoursAndMinutes(millis)` | `TimeUtils.formatDuration(millis, (unit, value) -> ...)` |
| `Logger`, which wrote a CSV line | `CsvLog.of(path, header...)` and `append(values...)` |
| `CommandExecutor`, which put the name of the player in place of `@p` | `Command.of(text).prepareContext().player(name)` (`de.waterdu.atlantis.util.server.Command`), which fills `%player%` |
| `PlayerHelper.teleport(...)` | `LocalPosition.tryTeleport(entity, level, ignoreRotation)` |
| `getDeclaredField(name)` with `setAccessible(true)` | `ReflectionUtils.field(type, name)`, which also searches the superclasses |
| a method that sends the command tree to a player again | `AddonCommand.resend(player)` |

### Commands: `AtlantisCommand` to an `AddonCommand` tree

Old mods parsed `String... args` themselves through `AtlantisCommand`. Rebuild the command as a Brigadier tree on
`AddonCommand` (see [Commands](ADDON_STYLE_GUIDE.md#9-commands)). Brigadier then parses, suggests and checks
permissions, and most faults of the hand-written parser go away. AquaGyms' old parser let `1.5` through a number check
and then threw, built permission nodes from typed text, printed the lock flag where the name of a leader belonged, and
threw a `NullPointerException` for a badge or a difficulty that did not exist.

1. List each form of the old command: the arguments, the permission check, and what it does. Include each branch of
   `execute` and each suggestion.
2. Design the tree. Give each action one literal and one constant node, and group the literals by action
   (`leader add|remove`, `badge give|take`) instead of one name for each action (`addgymleader`, `removegymleader`).
   Keep the old node names where the action does not change, so that servers keep their permissions.
3. Write the old form, the new form and the node of each row in a table. The owner can then see that nothing is lost.
4. Build the root with the common sub-commands, then move one group of sub-commands in each commit. Until a group
   moves, the old command can serve it.
5. Delete the old command.

| `AtlantisCommand` | `AddonCommand` |
|---|---|
| `getName()`, `getAliases()` | `name()`, `aliases()`, read with `CONFIG.orElse` |
| `execute(CommandContext, String... args)` with a branch for each `args[0]` | `build(root)` with one literal for each sub-command, and `run(...)` or `runAsPlayer(...)` on each |
| `args[n]`, parsed by hand | a `CommandArgument` constant: `integer`, `bool`, `word`, `text`, `named`, `player`, `playerData` |
| `getTabCompletions(...)` | the suggestions of the arguments |
| `checkPermission`, `getRequiredPermissionLevel` | `requires(node, default)` on each literal |
| `send(source, message)` and `return` | `throw CommandFailure.of(message)`; `reply(context, message)` |
| `CONFIG.getFor(Player.class, name).getNow(null)` and a "not online" reply | `CommandArgument.playerData(...)`, then `later(context, future, ...)` |
| a reload branch | `reloadCommand(node, default)`; override `reload()` and `reloadedMessage(...)` |
| hard-coded about and help text | `aboutCommand(literal)`, `helpCommand()`; override `aboutMessages()`, `helpHeader`, `helpLine` and `helpDescription` for lang text |
| one large class | `AddonCommand.Group` classes, added with `addGroups(root, ...)` |
| registered in `RegisterCommandsEvent` | `new MyCommand().register()` in the setup method |

### Chat input

Legacy mods ask for text with a chat listener of their own. Replace it with `ChatPrompt` (see
[Text from chat](ADDON_STYLE_GUIDE.md#text-from-chat)):

| Legacy | Atlantis 10.0.0 |
|---|---|
| a `ServerChatEvent` listener and a map of the players who must type a value | `ChatPrompt.builder()...build()`, then `prompt.ask(player, answer -> ..., reason -> ...)` |
| a check in the listener that returns without a word on bad input | `validator(text -> ...)`: the player gets the error, and the prompt asks again |
| an input that waits until the player logs out | the cancel word, `timeout(...)`, and the end when a page opens or the configs are read again (`endsOnReload()`) |
| a command such as `/feedtext` for text longer than a chat line | `/atlantis prompt append <text>`, or `ChatPrompt.answer(uuid, text)` from a command of your own |
| several questions in a row | `ChatPrompt.askAll(player, prompts, answers -> ..., reason -> ...)` |
| an editor page that closes, asks and opens again | `EditorPage.ask(player, prompt, answer -> ...)` or `askThen(...)` |

### Atlantis 9.1 to 9.3

An addon that was ported to Atlantis 9.1 needs these changes for 9.3. Set the plugin version, then fix the compile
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
  `@DynamicPermissions` method lists those nodes.

### Atlantis 9.3 to 10

An addon that was built against Atlantis 9.3, where addons were called Tines, needs these changes for 10. The full list
is under "Breaking changes" in [`changelogs/10.0.0.md`](../changelogs/10.0.0.md).

| Atlantis 9.3 | Atlantis 10 |
|---|---|
| `@Tine`, `@Tine.Barb`, `@Tine.Unbarb`, and the classes `Tine*`, such as `TineContext` | `@Addon`, `@Addon.Setup`, `@Addon.Teardown`, and the classes `Addon*`, such as `AddonContext` |
| `tine.json`, the plugin `de.waterdu.atlantis.tine` with `tine { }` and `tine.*` properties | `addon.json`, the plugin `de.waterdu.atlantis.addon` with `addon { }` and `addon.*` properties (see [Project setup](#2-project-setup)) |
| a lang class (`@I18nFile`, `@FileBackedObject(i18n = true)`) and `CONFIG.format`, `formatPositive`, `formatNeutral`, `formatNegative` | a lang file and its generated class (see [Lang classes to lang files](#lang-classes-to-lang-files)) |
| `%1` and `%2` in lang texts, and `format(key, a, b)` | named placeholders, and `Strings.Group.Key.format(NAME_A.with(a), NAME_B.with(b))` (see [Text](#text-convert-text-to-minimessage)) |
| a method of Atlantis that returns an `Optional`, such as `ServerUtils.player(uuid)` or `ItemUtils.item(id)` | It returns the value or `null`. Replace `.orElse(null)` with the call, `.isPresent()` with `!= null`, and `.ifPresent(...)` or `.map(...)` with an `if`. |
| `PlayerReference.getSafely(player)`, `reference.entityDirect()`, `player.safeReference()` | `PlayerReference.find(player)`, `reference.entity()`, `player.reference()` |
| `Command.PLAYER_PLACEHOLDER` (`%p%`), `DIMENSION_PLACEHOLDER` (`%dim%`), `context.placeholder(key, value)` | `Command.PLAYER` (`%player%`), `Command.DIMENSION` (`%dimension%`), `context.placeholders(NAME.with(value))` |
| the package `de.waterdu.atlantis.comm` | `de.waterdu.atlantis.mojang` |
| `ArgumentCommand` | `AddonCommand` (see [Commands](#commands-atlantiscommand-to-an-addoncommand-tree)) |
| `AtlantisUI.FUTURE_OPEN`, `Page.CLOSURE_PAGE` | `AtlantisUI.waitingPage`, `dropWaiting`, `isOpenOrWaiting`; `AtlantisUI.close(player)` |
| `Text.builder()` | `Tags` and string concatenation, such as `Text.of(Tags.RED + "Closed")`; `Tags.hex(rgb)` for a hex color |
| `Atlantis.ERROR_MESSAGE`, `AtlantisCommand.PREFIX`, `BLUE`, `GRADIENT`, `MESSAGE_A`, `MESSAGE_B`, `MODLIST`, `UPDATE` | the texts of the addon; Atlantis keeps its own in its lang file (`de.waterdu.atlantis.Strings`) |
| `CONFIG.get(Player.class, uuid)` gives `null` when the file is broken | it completes with a `ReadFailureException`; make no new data then |
| `Settings.isUseErrorBin()`, `setUseErrorBin(...)` | removed: stale copies always go to `config/atlantis/bin/`, and a broken file is never moved |
| a value whose tag or code colors the text after it | a value keeps its look to itself: put that color in the lang text |
| defaults with `&` codes | defaults with tags (see [Text](#text-convert-text-to-minimessage)) |

Some classes moved to a package of their own subject. Only the imports change. The names start with
`de.waterdu.atlantis.`:

| Old package | New package | Classes |
|---|---|---|
| `file` | `file.comment` | `AonComment`, `AonCommenter` |
| `file` | `file.database` | `AllowedTypes`, `DatabaseEncoders`, `DatabaseSerializable`, `FieldHolder` |
| `file` | `lang` | `Message` |
| `level.runtime` | `level.runtime.spec` | `CopyOptions`, `LevelSource`, `RemoveOptions`, `RemoveReason`, `RuntimeLevelSpec`, `StorageMode` |
| `mod.impl.common.event.pokemon` | `mod.impl.common.event.pokemon.battle` | `BattleEventPayload`, `FaintEventPayload`, `MegaEvolveEventPayload` |
| `mod.impl.common.event.pokemon` | `mod.impl.common.event.pokemon.growth` | `EggHatchEventPayload`, `EvolveEventPayload`, `ExperienceGainEventPayload`, `FriendshipEventPayload`, `LevelUpEventPayload` |
| `mod.impl.common.event.pokemon` | `mod.impl.common.event.pokemon.ownership` | `CaptureEventPayload`, `ReceivedEventPayload`, `ReleaseEventPayload`, `StarterChosenEventPayload`, `TradeEventPayload` |
| `trident` | `trident.addon` | `AddonContainer`, `AddonMetadata`, `AddonSource`, `ClientPart` |
| `trident` | `trident.mixin` | `AddonMixinReloader` |
| `trident` | `trident.reload` | `AddonDiff`, `AddonLeakDetector`, `AddonReloader`, `TridentInstrumentation`, `TridentRedefinitionListener`, `TridentWatcher` |
| `ui.api` | `ui.api.button` | `Button`, `ButtonCollector`, `ButtonUpdateTask`, `Click`, `ConfirmedButtons`, `Decoration`, `Decorations` |
| `ui.api` | `ui.api.page` | `AtlantisPage`, `Navigation`, `Page`, `PageKey`, `PageOptions`, `PageRegistry` |
| `ui.editor` | `ui.editor.page` | `ChoicePage`, `ColorPage`, `ItemPage`, `ListPage`, `LocationPage`, `NumberPage`, `SettingsPage`, `SlotListPage`, `SlotPage`, `TextPage` |
| `util.java` | `util.java.math` | `DecimalPattern`, `NumberUtils`, `RandomUtils`, `Range` |
| `util.java` | `util.java.time` | `DateTimePattern`, `TimeUtils`, `Timezone` |

## 5. Forge events to Atlantis events

| Forge / Pixelmon event | Atlantis |
|---|---|
| `ServerChatEvent` | `UEvent.CHAT` |
| `CommandEvent` | `UEvent.COMMAND` |
| `PlayerInteractEvent.EntityInteract(Specific)`, `AttackEntityEvent` | `UEvent.PLAYER_INTERACT_ENTITY` |
| `EntityJoinLevelEvent` | `UEvent.ENTITY_JOIN_LEVEL` |
| `PlayerLoggedInEvent` / `PlayerLoggedOutEvent` | `UEvent.LOG_IN` / `UEvent.LOG_OUT` |
| `TickEvent.ServerTickEvent` (`phase == START`/`END`) | `UEvent.SERVER_TICK_PRE` / `SERVER_TICK_POST` |
| Server lifecycle events | `UEvent.SERVER_STARTING/STARTED/STOPPING/STOPPED` |
| `BattleStartedEvent.Pre` / `.Post` | `UEvent.POKEMON_BATTLE_START_PRE` / `POKEMON_BATTLE_START_POST` |
| `BattleEndEvent` | `UEvent.POKEMON_BATTLE_END` |
| `ExperienceGainEvent` | `UEvent.POKEMON_EXPERIENCE_GAIN` |
| Capture, evolve, level up, faint, send out, trade, … | the other `UEvent.POKEMON_*` keys |

Read [Events](ADDON_STYLE_GUIDE.md#10-events) for how the payloads behave. Old code often broke on these:

- Old right-click handlers ran once. `PLAYER_INTERACT_ENTITY` comes twice for each hand.
- `/endbattle` checks with `instanceof EndBattleCommand` become a check of the root literal, without the namespace.

## 6. Your mod's own events

Forge `Event` subclasses posted on a private `IEventBus` become Atlantis payloads with keys your mod owns (see
[Events of the addon](ADDON_STYLE_GUIDE.md#events-of-the-addon)).

- Keep the class names and packages, so that the call sites only change from `EVENT_BUS.post(...)` to
  `AquaGymsEvents.post(...)`.
- `@Cancelable` events implement `Cancellable`; `setCanceled(true)` becomes `cancel()`.
- Events that nothing changes after they are made become records. Several of AquaGyms' old events had no getters, so
  listeners could not read them. Six are records now. The five cancellable events, such as `StartBattleEvent` and
  `JoinQueueEvent`, stay classes, and get an accessor for each field, because a listener cannot decide to cancel what
  it cannot read.
- Fields typed as Pixelmon classes (`BattleResults`, `NPCTrainer`) must change type. Where your code needs to *create*
  a value, such as a result that is forced to `DEFEAT`, use your own enum. AquaGyms uses `GymResult`.

## 7. Pixelmon to the Atlantis Pokémon API

`Mods.pokemon()` returns the `PokemonDelegate` for whichever Pokémon mod is installed (see
[Pokémon mods](ADDON_STYLE_GUIDE.md#12-pokémon-mods)).

| Pixelmon | Atlantis |
|---|---|
| `Pokemon` | `UPokemon<?>` |
| a `Pokemon`, its NBT or its JSON in a config or data class | `StoredPokemon`: `StoredPokemon.of(pokemon)`, `.actual()`. It keeps the data of a Pokémon that the mod cannot read now; a `UPokemon` field makes the read of the file fail |
| `StorageProxy.getParty(player)` / `getPCForPlayer` | `Mods.pokemon().party(PlayerReference.get(player))` / `.pc(...)` |
| `party.getAll()` (with nulls) / `getTeam()` | `party.all()` (no nulls), `party.get(slot)` |
| `PixelmonSpecies.fromName(name)` | `Mods.pokemon().hasSpecies(name)` then `.species(name)` |
| `species.getForms()`, `pokemon.getForm()` | `species.forms()`, `pokemon.form()` |
| `Element` | `UElementalType<?>` (`pokemon.types()`, `move.template().elementalType()`) |
| `pokemon.getPersistentData()` | `pokemon.persistentData()` to read, `pokemon.editPersistentData(tag -> ...)` to write |
| `pokemon.getMoveset()`, `Attack.ppLevel` | `pokemon.moveset().moves()`, `move.ppUps()` / `setPPUps(int)` |
| `pokemon.getHeldItemAsItemHeld()` | `pokemon.heldItem()` (an `ItemStack`, empty for none) |
| `SpriteItemHelper.getPhoto(pokemon)` | `pokemon.toItem()` |
| `PixelmonItems.poke_ball`, and any other item of `PixelmonItems` | `PokemonItems.POKE_BALL.stack()`, the constant of the item; `Mods.pokemon().pokeBallItem(name)` for a ball that data names |
| `BattleRegistry.getBattle(player)` | `Mods.pokemon().battle(player)` / `isInBattle(player)` |
| `BattleRegistry.startBattle(...)` | `startPlayerBattle(...)`, `startTrainerBattle(...)`, `startWildBattle(...)` |
| `BattleRules` + `BattleRuleRegistry.*` | `BattleSettings.builder()...build()` |
| `BattleClauseRegistry` | `Mods.pokemon().battleClauses()` / `battleClause(id)`; `clause.validate(team)` |
| `NPCTrainer` | `UTrainer<?>`: `Mods.pokemon().spawnTrainer(...)`, `trainer(entity)` |
| `bc.endBattle(BattleEndCause.FORFEIT, results)` | `battle.forfeit(loserParticipant)`; `battle.end()` ends it with no winner |
| `pps.retrieveAll(...)` | `party.retrieveAll()` |
| `PokemonConverterFactory.importText/getExportText` | `Mods.pokemon().importShowdown(text)` / `exportShowdown(team)`, or `ShowdownFormat` |
| `PokeBagItem.PokeBag` (and shulker box NBT) | `Mods.pokemon().containedItems(stack)` |

- **Temporary parties are gone.** Old code swapped a team into the party with `setInTemporaryMode` and swapped it
  back afterwards. Pass the team to the battle instead, with `cloneTeams`.
- **NBT markers go.** Old code tagged players and NPCs to recognize its battles. Keep the battles in a map in memory
  (see [Battles](ADDON_STYLE_GUIDE.md#battles)).
- **Element fields** become an enum of the mod. AquaGyms reuses its `TypeHelper`.

### Battle ends and experience

Legacy battle end code guessed what happened from the results and from the connection of the players. Atlantis 10.0.0
tells it (see [Battles](ADDON_STYLE_GUIDE.md#battles)):

| Legacy | Atlantis 10.0.0 |
|---|---|
| `BattleEndEvent`: the cause, the results, and a check of `player.hasDisconnected()` | `payload.reason()` (`BattleEndReason`), `cause()`, `isCause(participant)`, `result(uuid)` |
| a `CommandEvent` listener that records who ran `/endbattle` | `reason() == BattleEndReason.COMMAND` and `cause()` |
| a loop over `BattleRegistry` in `ServerStoppingEvent` that ends the battles of the mod | `Mods.pokemon().endBattles(filter, BattleEndReason.SERVER_STOP)` in `SERVER_STOPPING` |
| `bc.endBattle(BattleEndCause.FORCE)` | `battle.end()`, or `battle.end(reason)` |
| a temporary party, and an `ExperienceGainEvent` listener that blocks one side | `cloneTeams(true)`, `experience(true)` and `keepExperience(side, ...)` |
| a timer that drops a Pixelmon team selection that does not answer | nothing: the start future completes with `null` |

Map the reason and the side of the cause to an outcome in one place. AquaGyms' `gym/BattleOutcome` is that table, and
`BattleOutcomeTest` checks each row.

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

If you need something that is missing, see [When a feature is missing](ADDON_STYLE_GUIDE.md#when-a-feature-is-missing).

## 8. Minecraft 1.20 to 1.21.1

- **Item NBT is now data components.** `stack.getTag()`, `getTagElement("BlockEntityTag")` and
  `ContainerHelper.loadAllItems` on item NBT don't work. Use `stack.get(DataComponents.CONTAINER)` and
  `BUNDLE_CONTENTS`, or `Mods.pokemon().containedItems(stack)`. Names and lore go through
  `ItemUtils.setDisplayName`/`setDisplayLore`. Skulls use `DataComponents.PROFILE`.
- **`new ResourceLocation(...)` is gone.** Use `ResourceLocation.parse`, `fromNamespaceAndPath` or `tryParse`.
- **`CommandRuntimeException` is gone.**
- **`Entity.getPersistentData()` is NeoForge-only.** `EntityUtils.persistentData(entity)` works on both loaders (it's
  saved under `AtlantisData`).
- **`javax.annotation.Nullable` isn't on the classpath.** Use `org.jspecify.annotations.Nullable`.

## 9. Java cleanup

These changes bring the code to the [Java rules](ADDON_STYLE_GUIDE.md#5-java) of the style guide. Make them after the
port compiles, and commit each one alone so that the diff stays easy to review. Most of them are mechanical: let the
compiler find the places to change, because a regex cannot see types.

### Lombok

Remove Lombok and write its members by hand.

| Lombok | By hand |
|---|---|
| `@Getter` on `displayIndex` | `public int displayIndex()` |
| `@Getter` on a `boolean` such as `gym` | `public boolean isGym()` |
| `@Setter` | `public void setDisplayIndex(int displayIndex)` |
| `@NoArgsConstructor` | `public Category() {}`, where the class has another constructor. A class without another constructor needs nothing. |
| `@AllArgsConstructor` | a constructor with every field, where code calls it |
| `@SneakyThrows` | `ReflectionUtils.read` and `write` (see [§4](#helpers-that-atlantis-has)), or a `try`/`catch` |

- Write only the members that code calls. AquaGyms needed 202 of the getters and 39 of the setters that Lombok made.
- An interface method that a Lombok getter implemented gets the new name too.
- A checked exception of the mod that `@SneakyThrows` hid can extend `RuntimeException`. AquaGyms'
  `PokemonImportException` did.
- Rename every other `getX` method to `x` too. Rename a method together with the methods that override it.
- When the new name is taken by a method that returns the same value, delete the `getX` method and call the other one.
  AquaGyms' `Player.getUUID()` became calls to `uuid()`.
- Search the strings for the old names. Atlantis finds some methods by name, such as
  `@FileBackedObject(providerMethod = "playerStorage")`.
- Remove `lombok.version` from `gradle.properties` and the Lombok dependencies from `build.gradle.kts`.

### `var`

Change each local declaration whose initializer gives the type to `var`, except the cases that the
[style guide](ADDON_STYLE_GUIDE.md#local-variables) lists. AquaGyms compared the type of each variable before and after
with the compiler, and kept the type of 29 variables. AquaGyms changed 1,107 declarations.

### Guava collection factories

| Guava | Java |
|---|---|
| `Lists.newArrayList()` | `new ArrayList<>()` |
| `Lists.newArrayList(collection)` | `new ArrayList<>(collection)` |
| `Lists.newArrayList(1, 2, 3)` | `new ArrayList<>(List.of(1, 2, 3))` |
| `list.addAll(Lists.newArrayList(array))` | `list.addAll(Arrays.asList(array))` |
| `Lists.newCopyOnWriteArrayList(collection)` | `new CopyOnWriteArrayList<>(collection)` |
| `Maps.newHashMap()` | `new HashMap<>()` |
| `Sets.newHashSet()` | `new HashSet<>()` |

Remove the Guava imports, and add the `java.util` imports to the group of `java` imports.

### Acronyms in names

Rename each field, local variable, parameter and method that has an acronym in upper case (see
[Names](ADDON_STYLE_GUIDE.md#names)). AquaGyms renamed about 40 names, such as `hasPermanentNPCs` and `uniqueID`.

- Make a list of the old and new names, and replace them at word boundaries. Then compile.
- Before you replace a name, search for it in strings. Old text with legacy codes, such as AquaGyms' old
  `"&eNPC Battle"` (now `"<yellow>NPC Battle"`), contains `eNPC`. Rename a field of an old lang class before you
  convert it to a lang file (see [Lang classes to lang files](#lang-classes-to-lang-files)): its key comes from the
  field name.
- Do not change methods of Atlantis, Minecraft or the Pokémon mod (`getUUID`, `trainerAIs`), or NBT keys.
- Each renamed field of a config or data class has a new key in the file (see
  [How Gson reads and writes data](ADDON_STYLE_GUIDE.md#how-gson-reads-and-writes-data)).

### Private fields

Make the instance fields private, then let the compiler find each access from another class. AquaGyms did this with a
script that read each "has private access" error, changed the access to the getter or the setter, and added the
accessors that were missing. Change these by hand:

- A toggle such as `settings.x = !settings.x` becomes `settings.setX(!settings.isX())`.
- A compound assignment such as `rules.enforcedCap += 5` becomes `rules.setEnforcedCap(rules.enforcedCap() + 5)`.
- A `protected` field that no subclass uses becomes `private`.
- Editors that find fields with `getDeclaredField` stop working when the fields are private or move into a
  superclass. Move the editors to the editor kit (see [Editors](#editors-field-pages-to-the-editor-kit)): its bindings
  find private fields and the fields of superclasses (see
  [Fields that editors set by name](ADDON_STYLE_GUIDE.md#fields-that-editors-set-by-name)).

### `final` fields

Add `final` to each private field of a class that Gson does not read, compile, and remove `final` where the compiler
says that the field is set again or is maybe not set. Repeat until the code compiles. AquaGyms kept `final` on 7 of
46 fields this way. The other classes already had `final` on most fields.

### Records

Change classes that only hold values that do not change into records (see [Records](ADDON_STYLE_GUIDE.md#records)).

- Remove the constructor without parameters. Gson does not need it for a record.
- Replace `clone()` with `copy()`, and remove `implements Cloneable`. A record that holds no list needs no copy.
  Code can share it.
- Replace the getters with the accessors of the record. A getter with another name, such as
  `challengerPlayerName()` for `challengerName`, goes.
- AquaGyms changed 18 classes, among them `Badge`, `LastFought`, `Challenge`, `QueueData`, `SpeciesAG` and six event
  payloads.

### Code style

Format the code to the [code style](ADDON_STYLE_GUIDE.md#code-style). AquaGyms did each rule in a separate commit.

## 10. Mixins

Most legacy mods only needed mixins for things that Atlantis events now cover. If you still need one, see
[Mixins](ADDON_STYLE_GUIDE.md#14-mixins).

## 11. Bugs that a port carries

A mechanical port moves the API calls and keeps the logic, with its bugs. Most defects that the review of the AquaGyms
port found were in the legacy mod too. Some came from the port itself, such as a setting whose reader the port
dropped. So after the port compiles, review the logic, not only the API moves.

Look for the patterns in these tables. Each one comes from the review of AquaGyms. The
[style guide](ADDON_STYLE_GUIDE.md) gives the rules that the fixed code obeys. Fix each one in its own commit (see
[Working method](#13-working-method)), and do the larger fixes in the order of [§12](#12-redesign-during-a-port).

### Stored data

| Look for | Why it breaks | In AquaGyms |
|---|---|---|
| A getter that removes entries, or that saves | A reload empties the data for a moment, and a file that failed to read hides its data. The getter then deletes good data for good. A save in a getter runs once for each button of a menu. | `badges()` removed each badge whose gym it could not find, and saved. `isOnCooldown` removed old entries and saved the whole gym on each call. |
| `prepend` or `append` on a `Text` field that Gson read | The field changes in place. Each call adds the tag again, and the next save writes it to the file. | `Difficulty.formattedName()` |
| A reference by list index or by display name | A reorder, a delete or a rename makes it point at another thing. | gym data IDs `<gym>-<index of the difficulty>#G`, stored in badges, requirements, challenges and NPC tags |
| Text that the code parses | Each read can fail, and a bad entry is lost or throws. | badges as strings with `\n` between the values; banned items as `held@<item>` |
| One fact stored in two places, with several methods that change it | The two places stop agreeing. | leadership in the gym data and in the player data; a remove by index changed only one side |
| Two values for "none" | Each check knows only one of them. | `champion` was `NIL_UUID` by default, but `isChampion()` tested `!= null`, so each new player was a champion |
| A change that no code saves, or a save for each field or button | The change is lost at a restart, or each click writes a whole file. | prizes paid at login, a reset of the stats, cleared cooldowns |
| A copy constructor | The copy shares state with the original, or loses a field. | A copied gym kept the NPC of the original. A copy of a reward lost `repeat`. |
| A setting or a field that no code reads | An admin changes it, and nothing happens. Compare the readers of each setting with the legacy code: the port can drop one. | `challengerLoseOnEndbattle` lost its reader in the port; `crownedAt` and `championSince` were never read |
| A delete that leaves references, or a delete as a side effect | The references throw later. Data goes when an admin only looks. | The constructor of the "Gym Data" page removed the data of each difficulty that the gym did not allow. A deleted Elite Four left the run of each player pointing at it. |

The legacy `Difficulty.formattedName()` added the colour to the stored name at each call:

```java
public Text formattedName() {
    return this.name.prepend(this.color);
}
```

AquaGyms now adds it to a copy:

```java
public Text formattedName() {
    return this.name.immutable().prepend(this.color);
}
```

### Logic

| Look for | Why it breaks | In AquaGyms |
|---|---|---|
| `int` arithmetic on milliseconds | It overflows: `hours * 3600000` is negative from 597 hours. | the demotion time of a champion |
| `y > 0` as the test for "a position is set" | Worlds of 1.21.1 go down to Y = -64. | `PlayerHelper.teleport` |
| `return false` in a loop that must `continue` | The loop stops at the first entry that does not apply. | `isItemBanned` never checked the second ban of the default list |
| A loop with no `break` after a match | One thing counts twice, or one event gives several results. | A Pokémon that matched two allowances counted twice. Each idle leader got a challenge for the same challenger. |
| `contains`, `remove` or `equals` across two types with the same name | It is always `false`. | `leaders.contains(player)` compared the file `Player` with the leader `Player`, so a player could be added twice |
| `equals` that accepts other types | It is not symmetric, and collections act at random. | the leader `Player.equals` accepted five types |
| A `while` loop that searches for an allowed value | It never ends when no value is allowed, on the server thread. | the first allowed difficulty of a gym |
| `nextInt(total)`, or a division by a count | It throws for 0. | reward weights of 0 or less; a menu with no slots for its list |
| A `HashSet` of objects without `equals` | Two equal draws give one prize. | prizes to give |
| A copy of a helper that Atlantis has | It has its own bugs. | ordinals gave `11st`; durations gave `0 minutes ` with a space at the end; the CSV log did not escape commas; on an offline-mode server, `@p` in a reward command became the selector `@a` for a player named `@a` |
| Defaults that name Pixelmon items | The item is air on Cobblemon. | the default item of a category was `pixelmon:poke_ball` |
| Lang text and its arguments | A wrong argument or key shows wrong text or nothing. | `%22` for argument 2, two arguments in the wrong order, a key with no field. Named placeholders (`%player%`) remove the first two. |

### Battle flow

| Look for | Why it breaks | In AquaGyms |
|---|---|---|
| A method that is entered again with flags for each step | Each entry runs from the top. Steps run twice, or in the wrong order, and the return value means a different thing on each path. | `Queue.startBattle(challenge, team, npc, waited, ...)`, entered up to three times for one battle |
| A side effect before a check | A failed check leaves the side effect. | The fee was taken before the team check and never refunded. With `giveFeeToLeader`, a leader with an invalid team got a fee on each attempt. |
| A location saved on each pass | The second pass saves the arena as the place to return to. | "Teleport back" sent players to the arena |
| No reservation between the match and the start | Two starts take one place. | one tick matched each queued challenger with the same NPC gym |
| An end handler with early returns | The cleanup at the end does not run. | When the challenger was offline, the NPC stayed, the leader stayed in the arena, and no end event fired. |
| An outcome that nobody decided | A disconnect, a flight, a death or a server stop gives a random result. | A server stop counted as a defeat of the challenger. A leader who fled gave the challenger nothing. |
| A tick counter for a schedule that must outlive a restart | The counter starts at 0 after each restart. | weekly leader rewards never paid out on a server that restarts each day |
| A start that waits for an answer, with no way out | If no answer comes, the arena stays reserved and the fee stays paid. | a Pixelmon team selection after a player logged out |
| A page that opens itself again when it closes | The page stays usable after what it shows has ended. | The team selection page came back after its challenge expired, and its Start button still worked. |

`startBattle` came from the legacy mod, where the fee check ran on the first entry and the teleport delay made a second
one:

```java
public boolean startBattle(Challenge challenge, Pokemon[] challengerTeam, boolean npc, boolean waited, Player gp, EliteFour eliteFour) {
    ...
    if (!waited && fee > 0) {
        if (!EconomyUtils.deductBalance(challenger, fee)) {
```

AquaGyms replaced it with one `BattleStart` object for each start, which goes through its phases once: check,
announce, pay, teleport, start. The checks have no side effects, the fee comes last, and each failure after the payment
refunds it (see [§12](#12-redesign-during-a-port)).

### Threads, pages and events

| Look for | Why it breaks | In AquaGyms |
|---|---|---|
| A blocking read of a URL or a file on the server thread | The server stops until it ends, with no time limit. | the PokePaste import |
| `getNow(null)` on player data, with no check for `null` | Player data loads after the login, so the value can be `null` for an online player. | 58 calls of `getNow(null)` in the legacy mod |
| A collection that a menu reads while the server thread writes it | Menus build on the Atlantis thread pool, so the read can throw `ConcurrentModificationException`. | the cooldown records of gym data |
| A static field that holds state | A reload of the addon keeps the old state, and a thread pool in a static initializer never stops. | the thread pool, the battle maps, the last editor page of each player |
| A click that acts on what the page showed | The state changed since the page opened. | A stale queue page made a second challenge for a player who had left the queue. |
| A handler that finds its entry by slot | Two entries on one slot both act, and a list that moves makes a second click act on the next entry. | categories with the same index; a double click deleted two rewards |
| A button and its click that use different rules | The button says one thing and the click does another. | The join button said "no leaders", but the click joined the queue. |
| A click that is refused without a message | The player cannot tell why nothing happened. | disabled join buttons |
| An exit only by a middle click | A client in survival mode sends no middle click in a container. | the slot pickers of the editor |
| A destructive action on one click | One wrong click forfeits or deletes. | the forfeit of a team selection and of an Elite Four run |
| An event without accessors | A listener cannot read it, so it cannot decide. | five cancellable events |
| An event that fires before the check, with `null` data, or not on every path | Listeners see things that did not happen, or miss things that did. | `JoinQueueEvent` fired before the queue check; the badge events fired with `null` data for an unknown badge |
| A reflective name in an editor | A rename of the field breaks the editor without a compile error. | each `getDeclaredField("...")` had to be checked after the acronym renames |
| A save followed at once by a read of the same file | Both run on other threads, so the read can bring back the old value. | text edits in the editor |

## 12. Redesign during a port

Some bugs of [§11](#11-bugs-that-a-port-carries) have no local fix, because they come from the shape of the data or of
a flow. Redesign those parts during the port, while the code is open anyway. Simplify the data to the
[shape that the style guide gives](ADDON_STYLE_GUIDE.md#the-shape-of-the-data). Old files then do not load, so first
make sure that the owner of the mod accepts this, or write a migration. The owner of AquaGyms accepted no migration.

### The order

AquaGyms did the rework in this order:

1. **Contained fixes.** Fix each bug that has a local fix, one commit each: arithmetic, conditions, lang text, copy
   constructors, defaults.
2. **Stable IDs, pure getters and one save path.** Replace each reference by index or by display name with an ID.
   Make each getter a pure read. Give each data object one method that saves it, and call it once for each logical
   change. AquaGyms' is `GymData.changed()`.
3. **One source of truth.** Where a fact is stored twice, give it one add path and one remove path that keep both
   sides in step. Rename classes that have the same name. AquaGyms renamed the leader `Player` to `Leader`.
4. **Deletes and reload.** Make each delete refuse while the thing is in use, say why, and remove the references to the
   thing in the same action. Make the code safe while a reload or a failed file hides data.
5. **The core flow.** Rewrite the flow that the mod exists for, as phases that each run once. For AquaGyms, this was
   the queue, the battle start and the battle end. Then have it reviewed by someone who did not write it (see
   [Working method](#13-working-method)).
6. **The model and the settings.** Put shared fields into a superclass, groups of fields into small classes, and
   fields that come in pairs into one class. Split a flat config into sections. Give each thing that an admin defines
   a `String` ID.
7. **Missing features into Atlantis.** What the addon needs and other addons will need goes into Atlantis (see
   [When a feature is missing](ADDON_STYLE_GUIDE.md#when-a-feature-is-missing)). Then adopt it in the addon.
8. **Menus, commands and editors**, on the new model and on the new Atlantis features.
9. **Cleanup.** Remove dead code, apply the code style, and do the
   [review checklist](ADDON_STYLE_GUIDE.md#16-review-checklist).

The order matters because each step is then written once, on the final shape:

- Menus, commands and editors read the model. If they come before it, they are written twice. The briefs for the
  AquaGyms menus were written before the model changed, and when they ran, most of their names and line numbers were
  wrong.
- Each later step uses the IDs and the save path of step 2, and the deletes of step 4 use the one remove path of
  step 3.
- A cleanup before the redesign removes code that the redesign deletes anyway, and a style pass on code that a later
  step rewrites is lost.

Decide the kind of ID with the owner before step 2. AquaGyms changed its references to UUIDs in step 2, and in step 6
the owner chose `String` IDs for the things that admins name, so the references changed twice.

### What AquaGyms redesigned

| Before | After |
|---|---|
| `int` indexes of categories and difficulties next to their UUIDs, and code that converted them at start | a `String` ID that the admin chooses |
| gym data IDs such as `<gym>-<index of the difficulty>#G` | the UUID of the gym data |
| the fields of `Gym` and `EliteFour`, in both classes | the superclass `Facility`, and the interface `Venue` for a place where a battle happens |
| `GymDataE4` and `GymDataChampion` with the same fields | one `EliteFourStage` with an `ordinal`: 0 to 3 for the members, 4 for the champion |
| 2 rule sets, 8 command lists and 12 counters in `GymData`, one of each for player leaders and NPC leaders | two `Versus` objects with rules, commands and `BattleStats` |
| the fee, cooldown, badge, NPC and battle fields in `GymData` | `Fee`, `Cooldown`, `BadgeSpec`, `NpcProfile` and `BattleOptions` |
| badges as strings with `\n` between the values, removed when their gym was not found | a list of `Badge` records, each with a `BadgeSnapshot`; the badge of a deleted gym stays and shows as "vintage" |
| banned items as `held@<item>` strings | `ItemBan` records with a scope |
| one flat `Settings` class | sections such as `QueueSettings` and `GymBattleSettings`; categories and difficulties in `Catalogue`; the look of the menus in `Menus` |
| 10 lists of decorations and a `switch` on a page number | `Menus`: a `MenuLayout` for each `Menu` constant, a `ButtonStyle` for each `MenuButton` constant |
| durations in mixed units | the unit in the name of the field, such as `demoteAfterHours`, and one getter that converts |
| a tick counter for the weekly leader rewards | the time of the last payout, in `Payouts` |
| `GymDataChampion.crownedAt`, `Player.championSince` and other fields that no code read | removed |

## 13. Working method

The port of a large mod and its review are a long series of changes. AquaGyms' review run made more than 600 commits.
This method held up:

1. **One change in each commit, and each commit compiles.** A refactor that a fix needs is a commit of its own,
   before the fix. The title states the new behaviour, such as `fix(queue): the fee is taken after the team check`.
   Before each commit, run `git status --short` and check that each changed file is staged. `git mv` and `git rm`
   stage their change at once, and twice in the AquaGyms run a mistyped `git add` then left a commit with only the
   move, which did not compile.
2. **Keep a ledger.** Write one line for each finding: its status (fixed, skipped or partial), the commit and a note.
   Also write each rename, changed signature and new helper, each decision about behaviour, each bug that you saw
   but did not fix, what needs a change to Atlantis, and what is not verified. Read the ledger before each step: the
   notes that started a step go stale while the code changes.
3. **Verify a finding before you fix it.** Trace the path in the code. Line numbers drift, so search by name. If the
   finding is wrong, or an earlier commit already fixed it, change nothing, and write `skipped` with the reason.
4. **Check each name that a string binds.** The compiler does not see editor bindings (`field("turnSeconds")`),
   `providerMethod` names, NBT keys or permission nodes. After a rename, search the strings for the old name.
   A unit test that builds each editor page finds a wrong field name (see
   [Editors](#editors-field-pages-to-the-editor-kit)).
5. **Write down what is not verified.** Without a server, a change to a page, a battle or a file format is only read
   and compiled. Write each such point in the ledger. The list is the test plan for the first run on a server (see
   [§14](#14-testing)).
6. **Ask the owner about behaviour.** Where the legacy behaviour is a bug, or a redesign changes it, the owner
   decides. For AquaGyms, the owner decided that badges of a deleted gym stay, that old files need no migration, and
   that admins choose the IDs. The run decided smaller points, such as "a leader who flees loses", and wrote each in
   the ledger for the owner to check.
7. **Have a rewritten core flow reviewed independently.** Give the reviewer the code, not your conclusions. After the
   rewrite of the AquaGyms queue and battle start, an independent review found eight more defects. Among them: a
   stale queue page made a challenge for a player who had left the queue, players in another battle were matched
   and teleported to the arena, and an Elite Four run gave the badge of the wrong stage.
8. **Run the mod on a real server before the release** (see [§14](#14-testing)). Unit tests and a compiler do not
   load the jar as a server does, and do not run a battle.

## 14. Testing

Test as [Testing](ADDON_STYLE_GUIDE.md#15-testing) says. A port that compiles is not a port that works: testing the
AquaGyms port found three Atlantis bugs that only show on a real server (see [§16](#16-worked-example-aquagyms)).

Legacy mods have no unit tests. From Atlantis 10.0.0, an addon has JUnit 5 in `src/test/java`, and `AddonTesting` builds
pages without a server. Write tests for the rules that the port changes or that a redesign makes pure. AquaGyms tests
its outcome table, its ID rule, cooldowns, fees, the battle settings of each side, the join state of the player pages,
the team slots and its command tree (`VanillaArguments`), and it builds each page of its menus and its editor.

Unit tests cannot load the jar as a server does, join a client or run a battle. For the first run on a server, start
from the list of what is not verified (see [§13](#13-working-method)). After its review run, AquaGyms' list held:

- each click path of the menus and the editor pages, and the pages that refresh themselves;
- the command tree that a client gets: the nodes that each sender sees, and the suggestions;
- the end of each type of battle on both Pokémon mods, with the reason and the cause that Atlantis gives;
- the experience that the real Pokémon get from their copies;
- a Pixelmon team selection that a logout or a server stop ends;
- a reload and a teardown while battles and battle starts run;
- the new data shapes, read and written by Gson in real files and in a database.

## 15. Deployment

The style guide tells where each file goes (see [Project](ADDON_STYLE_GUIDE.md#2-project) and
[Testing](ADDON_STYLE_GUIDE.md#15-testing)). For a port, also do this:

1. **Publish the Atlantis that the addon needs.** The version of the settings plugin in `settings.gradle.kts` is the
   Atlantis version, and the build puts `"atlantis": ">=<version>"` in `addon.json`. An addon that uses API of an
   Atlantis that is not released does not build for others, and does not load with an older Atlantis. While you work,
   publish Atlantis to the local Maven repository, and put `mavenLocal()` first in `pluginManagement.repositories` of
   `settings.gradle.kts`. After a second local publish of the same version, delete the Loom cache, as
   [Dev runs](ADDON_STYLE_GUIDE.md#dev-runs) says.
2. **Install one Atlantis jar.** From Atlantis 10.0.0, the universal jar `atlantis-<version>+<mc>.jar` runs on NeoForge
   and on Fabric. Put it in `mods/`.
3. **Ship the addon as a `.addon` file for `mods/`.** From Atlantis 10.0.0, Trident loads addons from `mods/` too, and
   from `*.addon` files. No loader reads a `*.addon` file, so no loader warns about it. Set
   `addon { addonFile = true }`, or run `./gradlew addonFile`, and give server owners `<name>-<version>.addon`. Publish
   the jar to Maven, not the `.addon` file.
4. **Remove the legacy mod.** Take the Forge jar of the legacy mod out of `mods/`. Tell server owners what happens to
   their old files: which keys the addon ignores and replaces with defaults, and what they must make again.
5. **Start the addon once on a production server of each loader** before the release.

## 16. Worked example: AquaGyms

The AquaGyms port touched almost every file. The interesting parts:

| Area | Before | After |
|---|---|---|
| Entrypoint | `@Mod` with FML listeners and a private Forge bus | `AquaGyms` `@Addon` with a setup method and a teardown method |
| Events | 11 Forge `Event` classes on `AquaGyms.EVENT_BUS`, several without getters | payloads with keys in `api/AquaGymsEvents`; six records, and five cancellable classes with accessors |
| Battle tracking | `GymID`/`GymChallenger` NBT on players and NPCs | in-memory `gym/GymBattles` |
| NPC battles | Pixelmon's own NPC battle, intercepted in `BattleStartedEvent` | `PLAYER_INTERACT_ENTITY` on permanent NPCs → `startTrainerBattle` |
| Team swapping | Pixelmon temporary party mode | explicit teams with `cloneTeams`; `keepExperience` for the experience settings |
| Battle start | `Queue.startBattle(..., waited, ...)`, entered again for each step | one `BattleStart` that goes through its phases once, in `gym/queue/BattleStarts`; arenas reserved in `gym/queue/Arenas` |
| Battle end | early returns, and checks of `hasDisconnected()` and of flee results | one end path in `BattleWatcher`; the outcome comes from `BattleEndReason` and the cause through `gym/BattleOutcome` |
| Showdown | a Pixelmon `PokemonConverterProxy` | `ShowdownFormat` (moved into Atlantis) |
| Rules | Pixelmon `BattleRules` | `BattleRulesAG.battleSettings(GymData, boolean npc)` |
| Team checks | `PlayerPartyStorage`, `PokeBagItem`, shulker NBT | `List<UPokemon<?>>`, `containedItems` |
| Fees | synchronous `EconomyUtils`, taken before the checks | asynchronous `helper/EconomyHelper`; the fee is taken after the checks, and each later failure refunds it |
| `/endbattle` | `CommandEvent` + `instanceof EndBattleCommand` | `UEvent.COMMAND` + root literal `endbattle`/`stopbattle` to block it; `End.cause()` names who ran it |
| Commands | `AtlantisCommand` with flat sub-commands | `AquaGymsCommand`, an `AddonCommand` with seven groups, such as `BadgeCommands` and `LeaderCommands` |
| Chat input | `ServerChatEvent` and a map of pending inputs in `TextListener` | `ChatPrompt`, through `EditorPage.ask` and `askThen` in the editor |
| Quests | three Pixelmon quest objectives | removed (no quest API in Pixelmon 9.4) |
| Permissions | permission groups | nodes with `GAMEMASTER` defaults; `requires(node, default)` on the command nodes and the editor fields |
| Buttons (9.3) | 243 `Button.of(...)` calls; buttons copied between pages | `Button.builder()` chains with one lore call for each line; shared buttons in `helper/Buttons` |
| Clicks (9.3) | `onButtonClick` in 41 pages | `.sync().onClick(...)` on each button |
| Menus | clicks that act on the state of the page, handlers that find their entry by slot | each click reads the live state again; the button and the click share one `ui/players/JoinState`; `ConfirmedButtons` for forfeits |
| Text (9.3) | `ChatFormatting` and a copy of it in `helper/ChatFormatting` | MiniMessage tags; color fields hold tags |
| Helpers | `GuiHelper`, `LevelHelper`, `ModItems`, `Position`, `RandomHelper`, `ReflectionHelper`, `CommandExecutor`, `Logger` | `Colors`, `ConfigurableLevel.getOrOverworld`, `PokemonItems`, `LocalPosition`, `RandomUtils`, `ReflectionUtils`, Atlantis `Command`, `CsvLog` |
| Java | Lombok, explicit local types, Guava collection factories, public fields, acronyms in upper case | accessors by hand, `var`, constructors of `java.util` collections, private and `final` fields, records, `isNpc`-style names |
| Config data | see [What AquaGyms redesigned](#what-aquagyms-redesigned) | |
| Editors | seven field pages with `getDeclaredField`, a chat listener, `PermGates` and `LastEditorUI` | the editor kit: bindings, `SettingsPage`, the kit pages, `ListPage`, `requires(...)` and `EditorHistory` |
| State | a thread pool in a static initializer, static maps that a reload kept | the scheduler and an executor of `AddonContext.of(ID)`; the teardown method ends the battles and clears the maps |
| Tests | none | JUnit tests in `src/test/java`; pages built with `AddonTesting` |

Testing found three Atlantis bugs that only show on a real server, all fixed in the same effort: Pixelmon battles
never started (`BattleBuilder` needed `registryAccess`), the Cobblemon integration never activated on 1.8 (Atlantis
looked for a `CobblemonKt` class that no longer exists), and Showdown formes like `Ninetales-Alola` lost their form on
Cobblemon. Treat "it compiles" as the start of testing, not the end.

Atlantis gained, in the first port: Pixelmon 9.4.2 / Cobblemon 1.8.3 / NeoForge 21.1.265 support, the server
lifecycle, chat, command, entity interaction and entity join events, `EntityUtils.persistentData`, trainer battles and
`BattleSettings`, `UTrainer`, battle clauses, `PokemonFeature`, Showdown import and export, `containedItems`,
`PlayerSkins`, and `ArgumentCommand` (removed in 10.0.0 for `AddonCommand`).

Atlantis 10.0.0 came from the review and rework of the port: `AddonCommand`, `ChatPrompt`, the editor kit,
`ConfirmedButtons`, `CONFIG.loaded()`, `reload(...)`, `readFailures()`, `loadedData` and `byIdentifier`,
`BattleEndReason` and the cause of an end, `keepExperience`, `endBattles`, `CsvLog`, `TextUtils.ordinal`,
`TimeUtils.formatDuration`, the executor of `AddonContext`, the addon name in the log, `AddonTesting`,
`VanillaArguments`, the universal jar, and addons in `mods/` and in `*.addon` files.

## 17. Porting checklist

- [ ] addon project builds with the right version of the settings plugin in `settings.gradle.kts`; `addon.json` is
  correct.
- [ ] `@Mod` → `@Addon` + `@Addon.Setup`; no templated constants or Atlantis checker left.
- [ ] Mechanical renames done ([§4](#4-old-atlantis-api-to-atlantis-9)).
- [ ] All Forge events moved to `UEvent`s; own events are payloads with own keys.
- [ ] No `com.pixelmonmod` imports; Pixelmon types replaced by wrappers or own enums.
- [ ] Removed Pixelmon features (quests, temporary parties) removed, not stubbed.
- [ ] No `Button.of` or `onButtonClick` override is left.
- [ ] The admin editor uses the editor kit; no page that edits one field is left.
- [ ] No `ChatFormatting` or `TextFormatting` is left; the mod's copies of Atlantis helpers are deleted.
- [ ] Text is converted to MiniMessage: no legacy code in code or defaults, the look pinned before and after,
  `AddonTesting.legacyCodes(...)` empty for each config class, and no legacy code warning from the build of the lang
  file ([§4](#text-convert-text-to-minimessage)).
- [ ] The lang classes are one lang file, the temporary test of the conversion passed and is deleted, and no old lang
  call is left ([§4](#lang-classes-to-lang-files)).
- [ ] The first page of the editor has its gate, and code that changes data later calls `allowsChange(player)`
  ([§4](#editors-field-pages-to-the-editor-kit)).
- [ ] Item NBT replaced with data components.
- [ ] Java cleanup done ([§9](#9-java-cleanup)).
- [ ] The logic is reviewed for the bugs of [§11](#11-bugs-that-a-port-carries), not only the API moves.
- [ ] Config data simplified ([§12](#12-redesign-during-a-port)), or the old shape kept on purpose. The owner accepts
  that old files do not load, or a migration exists.
- [ ] Each change is its own commit that compiles, and a ledger lists the decisions and what is not verified
  ([§13](#13-working-method)).
- [ ] Every item of the [review checklist](ADDON_STYLE_GUIDE.md#16-review-checklist) of the style guide is done.
- [ ] Tested on Fabric + Cobblemon, NeoForge + Pixelmon and NeoForge + Cobblemon ([§14](#14-testing)).
- [ ] The Atlantis version that the addon needs is published, and the addon starts on a production server of each loader
  from `mods/` ([§15](#15-deployment)).
