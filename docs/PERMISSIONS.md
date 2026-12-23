# Permissions

Every permission in Atlantis is a node of its own, such as `atlantis.command.reload`. Atlantis checks each node
through the permission system of the platform, so a permission mod such as LuckPerms can grant or deny it. When no
permission mod sets a node, the default of the node decides.

## 1. For server admins

- Grant and deny nodes with your permission mod, for example `/lp user Steve permission set atlantis.command.reload true`.
- `/atlantis permissions [owner]` lists the known nodes with their defaults and the mods or addons that use them.
- Without a permission mod, the defaults apply:

| Default | Who has the node |
|---|---|
| `ALL` | everyone |
| `MODERATOR`, `GAMEMASTER`, `ADMIN`, `OWNER` | operators of level 1, 2, 3 or 4 and higher |
| `NONE` | nobody |

- The server console has every node. RCON is not the console: it has level 4, so it has each node except those with the
  default `NONE`. Command blocks and command block minecarts have level 2, functions have
  `function-permission-level`, and other entities have their own permission level. This is the same on Arclight, where a
  command block can run each vanilla command.
- Older versions of Atlantis used permission groups in `config/atlantis/permissions/`. Atlantis does not read them
  anymore. Grant the nodes with a permission mod instead.

### Platforms

| Platform | How nodes are checked |
|---|---|
| NeoForge | NeoForge's `PermissionAPI`. Atlantis registers the known nodes when the server starts, so LuckPerms lists them in its tab completion. A node that becomes known later works too, but LuckPerms does not suggest it. |
| Fabric | fabric-permissions-api. |
| Arclight | Arclight passes the checks to Bukkit (`compatibility.forward-permission`, on by default). Atlantis registers each node as a Bukkit permission. Bukkit has no operator levels, so a node with the default `ALL` gets Bukkit's `true`, and every other node gets `false`. A value that a plugin such as LuckPerms sets for the player decides. Without one, Atlantis checks the default itself: an operator below the level of the default does not have the node. A Bukkit plugin that asks for an Atlantis node directly gets `false` for an operator, unless a plugin gives them the node. If a plugin or `permissions.yml` registers a node itself, its Bukkit default counts, so `op` there gives the node to operators of every level. On Arclight Fabric, a deny of a permission mod does not count for an operator, except for `ALL` nodes, and Atlantis logs a warning at the start when a mod answers permission checks. On Arclight NeoForge, permission mods are not asked. Use a Bukkit plugin on both. Arclight does not pass checks of offline players to Bukkit, so the default decides for them. |

### Atlantis' nodes

| Node | Default | Allows |
|---|---|---|
| `atlantis.command` | `ALL` | `/atlantis` |
| `atlantis.command.<subcommand>` | `GAMEMASTER` | `mods`, `reload`, `permissions`, `logpages`, `schematics`, `decorate`, `testpage`, `levelinfo` and `goto` |
| `atlantis.notify.updates` | `GAMEMASTER` | the list of outdated mods at login |
| `atlantis.trident.manage` | `OWNER` | `/atlantis trident` |
| `atlantis.level.manage` | `OWNER` | `/atlantis level` |
| `atlantis.command.prompt` | `ALL` | `/atlantis prompt`, which answers a chat prompt of a mod |

## 2. For mod and addon authors

### Checking a node

Give the default at the check:

```java
if (Permissions.check(source, "example.command.reset", PermissionDefault.GAMEMASTER)) {
    // ...
}

player.hasPermission("example.feature", PermissionDefault.ALL);
CommandUtils.requires("example.command", PermissionDefault.ALL);
```

- `Permissions.check` takes a `ServerPlayer`, `Player`, `CommandSourceStack`, `CommandSource` or `PlayerReference`.
- A check of a `CommandSourceStack` uses the permissions of its player. With `/execute as <player>`, a check in a
  command handler thus uses that player, not the one who runs the command. Use `CommandUtils.requires` to check who
  runs the command.
- `Permissions.checkOffline(uuid, node, default)` checks a player who may be offline. On NeoForge with LuckPerms, it
  only knows players that LuckPerms has loaded.
- `hasPermission(node)` without a default uses the known default of the node, or `GAMEMASTER` if it has none.
- A node is lowercase segments of letters, digits, `_` and `-`, joined by dots. Start it with your mod ID.

### Registering nodes

Apply the Gradle plugin `de.waterdu.atlantis.permissions`. The addon plugin applies it for you.

```kotlin
plugins {
    id("de.waterdu.atlantis.permissions") version "<atlantis version>"
}
```

The plugin comes in the artifact of the addon plugin, which also brings ModDevGradle and idea-ext from the Gradle
Plugin Portal. If `pluginManagement.repositories` lists repositories without it, add `gradlePluginPortal()`.

- The plugin's `generatePermissionManifest` task reads the compiled classes and writes
  `META-INF/atlantis/permissions.json` into the jar. Atlantis reads it at startup.
- It finds every constant node passed to a check method (`check`, `checkOffline`, `hasPermission`, `permission`,
  `requires`, `requiresPlayer`, `sendToAllWithPerm`, `declare` or `reloadCommand`), with the default of the check.
  Java constants and
  Kotlin `const val` count as constants.
- The build fails if a node is not valid, or if two checks give one node different defaults.
- A constant in a local variable counts too, also when a lambda captures it.
- A check whose node comes from a parameter of its method is a wrapper and is skipped. In a lambda, this is the method
  that makes the lambda.
- `AddonCommand.requires(node, default)` is a check method too, and it also declares its node when the command is
  built, so a node that is not a constant needs no `@DynamicPermissions` method.
- A check whose node is built at runtime, or is a parameter of a lambda, is listed at the end of the task. Run with `--info` to see each one.

### Nodes that are not known at compile time

Return them from a `@DynamicPermissions` method. It must be static, take no parameters, and return a
`Collection<String>` or a `Map<String, PermissionDefault>`:

```java
@DynamicPermissions(PermissionDefault.GAMEMASTER)
static List<String> gateNodes() {
    return Gates.get().nodes();
}
```

- Atlantis calls it when the server starts, after the configs of the mod are read, and again after
  `/atlantis reload` or a reload of the addon.
- In Kotlin, put the function at the top level or add `@JvmStatic`.
- Without the Gradle plugin, call `Permissions.declare(node, default)` from an `@Entrypoint` instead.

A node that is neither in the manifest nor declared still works, with the default of the check. It is only missing
from `/atlantis permissions` and from the tab completion of LuckPerms on NeoForge.

### Addons

The nodes of an addon come from the manifest in its jar. A reload replaces them, and a teardown removes them.
