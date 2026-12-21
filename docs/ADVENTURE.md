# Adventure

Atlantis supports [Kyori Adventure](https://docs.advntr.dev/) on NeoForge and Fabric. It bundles Adventure 4.17.0,
so mods and addons can send Adventure components, titles, sounds, boss bars and books without a platform mod or a
Bukkit layer.

## 1. Setup

Nothing to install. Both loader jars carry the Adventure libraries:

| Library | Use |
|---|---|
| `adventure-api`, `adventure-key` | components, audiences, keys |
| `adventure-text-minimessage` | MiniMessage |
| `adventure-text-serializer-gson`, `-json`, `-legacy`, `-plain` | JSON, legacy and plain text |

The POMs of `atlantis-common`, `atlantis-neoforge` and `atlantis-fabric` declare these libraries as compile
dependencies, so an addon or a mod that depends on Atlantis compiles against them.

Other mods often bundle Adventure too, for example Impactor. Both loaders load only the highest version of a bundled
library, so all mods share one copy. Atlantis uses 4.17.0, the release of Paper 1.21.1, and only APIs that newer
4.x releases keep.

## 2. Audiences

Get an audience from a player, a player reference or `Audiences`:

```java
player.audience().sendMessage(Component.text("Hello", NamedTextColor.GREEN));
reference.audience().showTitle(Title.title(Component.text("Welcome"), Component.empty()));
Audiences.permission("mymod.notify", PermissionDefault.GAMEMASTER).sendActionBar(Component.text("Restart in 5 minutes"));
```

| Method | Audience |
|---|---|
| `Audiences.player(player)`, `Audiences.player(uuid)`, `player.audience()`, `reference.audience()` | one player |
| `Audiences.source(source)` | a command source. Messages go through the source. Other content goes to its player. |
| `Audiences.console()` | the server console |
| `Audiences.players()`, `Audiences.all()` | every online player, and also the console for `all()` |
| `Audiences.matching(predicate)`, `Audiences.permission(node, default)`, `Audiences.level(key)` | the online players that match |

- A player audience is bound to the UUID of the player. It stays valid after a respawn or a new login, and it does
  nothing while the player is offline.
- Group audiences find their players each time content is sent, so they can be kept in a field.
- Player audiences support messages, chat types, action bars, titles, the player list header and footer, sounds,
  boss bars, books and resource packs. Resource pack callbacks run on the server thread.
- Signed messages are sent without their signature, so the client shows them as unsigned.
- `deleteMessage` does nothing.
- Translatable components are translated for the client language with `GlobalTranslator`. Boss bar names are not
  translated, because all viewers share one boss bar.
- Sounds can follow `Sound.Emitter.self()`, another `PlayerAudience` or an entity from `Adventure.emitter(entity)`.

## 3. Components and text

`Adventure` converts between Adventure and Minecraft:

| Method | Does |
|---|---|
| `Adventure.toNative(component)` | Adventure to Minecraft |
| `Adventure.toAdventure(component)` | Minecraft to Adventure. Legacy codes such as `§c` become styles. |
| `Adventure.parse(string)`, `Adventure.compile(string)` | MiniMessage to an Adventure or a Minecraft component. A `§` code becomes a style, and a `&` code is text. |
| `Adventure.serialize(component)`, `Adventure.plain(component)` | a component to MiniMessage or to plain text |
| `Adventure.key(location)`, `Adventure.location(key)` | resource locations and keys |

`Text` works with Adventure too:

- MiniMessage is the one format for text (see [Text](ADDON_STYLE_GUIDE.md#7-text)). Text understands the MiniMessage
  formatting tags: `Text.of("<gold>Rank: <bold><#ff5555>Admin")`. These are the color and decoration tags,
  `gradient`, `rainbow`, `transition`, `reset`, `font` and `newline`. Other tags, such as `click` and `hover`, stay
  text, so text from players cannot add events.
- Text still reads the legacy codes of an owner's file or typed text, so an old file keeps its look: a code applies up
  to the next tag or code, and it also turns bold, italic and the other decorations off, which a tag does not. Do not
  write legacy codes yourself.
- A value filled into a text with `TextUtils.format` keeps its look to itself: what its tags or codes set ends where
  the value ends.
- Button lore lines are not italic unless a line sets italic. Minecraft shows other lore lines in italic.
- `Colors` works with colors stored as tags such as `<light_purple>`: `named()` lists the 16 named colors, and
  `friendlyName`, `next` and `wool` give the name, the next named color and the wool that shows a color.
- `Tags` holds the color and decoration tags and `<reset>` as constants for code, such as `Tags.GOLD + "Rank"`, with
  `Tags.close(tag)` and `Tags.hex(rgb)`. See [Text](ADDON_STYLE_GUIDE.md#7-text).
- `TextUtils.escape` makes `&` codes and formatting tags literal. A `§` stays formatting, because a client reads it as
  formatting in any text. Use it for names and other text that players can change. `\<red>` is a literal `<red>`.
- `Text.of("<click:run_command:/spawn>Spawn").miniMessage()` compiles with every MiniMessage tag. A `§` code
  becomes a style, and a `&` code is text. Do not use it for text that players can change. Placeholders are replaced
  before the text is parsed.
- `Text.of(component)` keeps the styling of an Adventure component as MiniMessage.
- `MessageUtils`, `TextUtils.asComponent` and `TextUtils.asText` accept Adventure components.

## 4. Configs

A config field of the type `net.kyori.adventure.text.Component` is stored as a MiniMessage string:

```json
{
  "welcome": "<gradient:aqua:blue>Welcome to the server!</gradient>"
}
```

A `Text` field with the MiniMessage flag is stored as an object:

```json
{
  "welcome": { "value": "<green>Welcome!", "miniMessage": true }
}
```
