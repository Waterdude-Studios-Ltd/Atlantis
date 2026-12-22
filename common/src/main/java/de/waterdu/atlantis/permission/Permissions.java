package de.waterdu.atlantis.permission;

import de.waterdu.atlantis.mixin.player.MixinCommandSourceStackLevel;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BaseCommandBlock;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Checks permission nodes through the permission system of the platform: NeoForge's {@code PermissionAPI},
 * fabric-permissions-api, or Bukkit on a hybrid server. When no permission mod sets a node, the default of the check
 * decides. Players are checked through the platform. Other sources are checked against the default with their permission
 * level: command blocks have level 2, functions have the function permission level, and other entities have their own
 * level. The server console has every permission.
 */
public final class Permissions {

    private static final int CONSOLE_LEVEL = 4;

    private static volatile boolean directSource = true;
    private static volatile @Nullable Field sourceField;

    private Permissions() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if the player has the permission node. On a hybrid server, the check also follows the rules of
     * {@code BukkitPermissions}, so that the operator level of the default counts there too.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node
     */
    public static boolean check(ServerPlayer player, String node, PermissionDefault fallback) {
        if (Hybrid.PRESENT) {
            return BukkitPermissions.check(player, node, fallback, Mods.modLoader());
        }
        return Mods.modLoader().checkPermission(player, node, fallback);
    }

    /**
     * Checks if the player has the permission node, with {@link #check(ServerPlayer, String, PermissionDefault)}.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node. Always {@code true} for players that are not server players.
     */
    public static boolean check(Player player, String node, PermissionDefault fallback) {
        return !(player instanceof ServerPlayer serverPlayer) || Permissions.check(serverPlayer, node, fallback);
    }

    /**
     * Checks if the command source has the permission node. Players are checked with
     * {@link #check(ServerPlayer, String, PermissionDefault)}, with the nodes and the operator level of the player and not
     * with the permission level of the source. {@code /execute as <player>} makes the player the entity of the source, so
     * a check in the handler of a command then uses the permissions of that player, who can have more of them than the
     * player or the command block that runs the command. To check who runs the command, check the node in
     * {@code requires}, such as {@code CommandUtils.requires(node, default)}, which Minecraft tests with the source before
     * {@code /execute} changes it.
     *
     * @param source the command source to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node. Sources that are not players are checked against
     *     it with their permission level.
     * @return {@code true} if the source has the node. Always {@code true} for the server console, which is the server
     *     as a source with permission level 4. A function also runs as the server, but with the function permission
     *     level, so it is checked against the default.
     */
    public static boolean check(CommandSourceStack source, String node, PermissionDefault fallback) {
        if (source.getEntity() instanceof ServerPlayer player) {
            return Permissions.check(player, node, fallback);
        }

        if (Permissions.sourceOf(source) instanceof MinecraftServer && Permissions.hasLevel(source, CONSOLE_LEVEL)) {
            return true;
        }

        return fallback.test(source);
    }

    /**
     * Checks the permission level of a command source without the changes of Arclight, see
     * {@link PermissionDefault#test(CommandSourceStack)}.
     *
     * @param source the command source
     * @param level the lowest permission level that counts
     * @return {@code true} if the source has at least the level. The unit tests of an addon run Minecraft without mixins,
     *     so {@link CommandSourceStack#hasPermission(int)} decides there.
     */
    static boolean hasLevel(CommandSourceStack source, int level) {
        return (Object) source instanceof MixinCommandSourceStackLevel own ? own.atlantis$getPermissionLevel() >= level : source.hasPermission(level);
    }

    /**
     * Reads the {@link CommandSource} of a command source stack. The access widener and the access transformer of
     * Atlantis make the field public, so a server reads it directly. The unit tests of an addon run Minecraft without
     * them, and the direct read throws {@link IllegalAccessError}. From then on the field is read by reflection.
     *
     * @param stack the command source stack
     * @return the source, or {@code null} if the field cannot be read
     */
    static @Nullable CommandSource sourceOf(CommandSourceStack stack) {
        if (directSource) {
            try {
                return stack.source;
            } catch (IllegalAccessError e) {
                directSource = false;
            }
        }

        return Permissions.sourceByReflection(stack);
    }

    /**
     * Reads the {@link CommandSource} of a command source stack by reflection. It finds the field by its type, because
     * its name differs between the mappings of the runtimes.
     *
     * @param stack the command source stack
     * @return the source, or {@code null} if the field cannot be found or read
     */
    static @Nullable CommandSource sourceByReflection(CommandSourceStack stack) {
        try {
            var field = sourceField;
            if (field == null) {
                field = Arrays.stream(CommandSourceStack.class.getDeclaredFields())
                        .filter(candidate -> candidate.getType() == CommandSource.class && !Modifier.isStatic(candidate.getModifiers()))
                        .findFirst()
                        .orElse(null);
                if (field == null) {
                    return null;
                }

                field.setAccessible(true);
                sourceField = field;
            }

            return (CommandSource) field.get(stack);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Checks if the command source has the permission node. Players are checked with
     * {@link #check(ServerPlayer, String, PermissionDefault)}.
     *
     * @param source the command source to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node. Other entities are checked against it with their
     *     permission level, command blocks with level 2.
     * @return {@code true} if the source has the node. Always {@code true} for the server, always {@code false} for
     *     other sources.
     */
    public static boolean check(CommandSource source, String node, PermissionDefault fallback) {
        return switch (source) {
            case ServerPlayer player -> Permissions.check(player, node, fallback);
            case Entity entity -> fallback == PermissionDefault.ALL || (fallback != PermissionDefault.NONE && entity.hasPermissions(fallback.level()));
            case BaseCommandBlock ignored -> fallback.test(2);
            case MinecraftServer ignored -> true;
            default -> false;
        };
    }

    /**
     * Checks if the player has the permission node, with {@link #check(Player, String, PermissionDefault)}.
     *
     * @param player the player to check
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return {@code true} if the player has the node. {@code false} when the player is offline, except for a test
     *     player of {@code AddonTesting}.
     */
    public static boolean check(PlayerReference player, String node, PermissionDefault fallback) {
        var entity = player.entity();
        if (entity == null) {
            return Mods.modLoader().checkPermissionWithoutPlayer(player.uuid(), node, fallback);
        }
        return Permissions.check(entity, node, fallback);
    }

    /**
     * Checks if a player who may be offline has the permission node. NeoForge with LuckPerms only knows players that
     * LuckPerms has loaded. Arclight does not pass offline checks to Bukkit, so the default decides there.
     *
     * @param uuid the UUID of the player
     * @param node the permission node
     * @param fallback the value when no permission mod sets the node
     * @return a future that completes with {@code true} if the player has the node. Without a server, it completes
     *     with the default for a player without operator level.
     */
    public static CompletableFuture<Boolean> checkOffline(UUID uuid, String node, PermissionDefault fallback) {
        var server = ServerUtils.server();
        if (server == null) {
            return CompletableFuture.completedFuture(fallback == PermissionDefault.ALL);
        }

        var online = server.getPlayerList().getPlayer(uuid);
        if (online != null) {
            return CompletableFuture.completedFuture(Permissions.check(online, node, fallback));
        }

        return Mods.modLoader().checkOfflinePermission(server, uuid, node, fallback);
    }

    /**
     * Checks the permission node with its known default. See {@link #fallback(String)}.
     *
     * @param player the player to check
     * @param node the permission node
     * @return {@code true} if the player has the node. Always {@code true} for players that are not server players.
     */
    public static boolean hasPermission(Player player, String node) {
        return Permissions.check(player, node, Permissions.fallback(node));
    }

    /**
     * Checks the permission node with its known default. See {@link #fallback(String)}.
     *
     * @param source the command source to check
     * @param node the permission node
     * @return {@code true} if the source has the node
     */
    public static boolean hasPermission(CommandSourceStack source, String node) {
        return Permissions.check(source, node, Permissions.fallback(node));
    }

    /**
     * Checks the permission node with its known default. See {@link #fallback(String)}.
     *
     * @param source the command source to check
     * @param node the permission node
     * @return {@code true} if the source has the node
     */
    public static boolean hasPermission(CommandSource source, String node) {
        return Permissions.check(source, node, Permissions.fallback(node));
    }

    /**
     * Checks the permission node with its known default. See {@link #fallback(String)}.
     *
     * @param player the player to check
     * @param node the permission node
     * @return {@code true} if the player has the node. {@code false} when the player is offline.
     */
    public static boolean hasPermission(PlayerReference player, String node) {
        return Permissions.check(player, node, Permissions.fallback(node));
    }

    /**
     * Gets the default of a node from the permission manifests, the {@link DynamicPermissions} providers and
     * {@link #declare}.
     *
     * @param node the permission node
     * @return the known default, or {@link PermissionDefault#GAMEMASTER} if the node has none
     */
    public static PermissionDefault fallback(String node) {
        var known = PermissionRegistry.find(node);
        return known == null ? PermissionDefault.GAMEMASTER : known.fallback();
    }

    /**
     * Adds a node that is not known at compile time, for example from a config. A node that is added before the server
     * starts is registered on NeoForge, so that permission mods can list it. A node of an addon is removed when the
     * addon is torn down.
     *
     * @param node the permission node
     * @param fallback the default of the node
     * @return {@code true} if the node was added. {@code false} if it is not valid.
     */
    public static boolean declare(String node, PermissionDefault fallback) {
        return PermissionRegistry.declare(Objects.requireNonNullElse(AddonOwnership.callerAddon(), PermissionRegistry.DECLARED), node, fallback);
    }

    /**
     * @return the known nodes, sorted by name
     */
    public static Collection<PermissionRegistry.Node> nodes() {
        return PermissionRegistry.nodes();
    }

    /**
     * Checks if the player is an operator.
     *
     * @param player the player to check, or {@code null} for a check without an online player
     * @return {@code true} if the player is on the operator list, or is in creative mode and the owner of the
     *     singleplayer world. {@code false} when no server runs or the player is {@code null}, and for a guest of a world
     *     that is open to LAN who is not on the operator list.
     */
    public static boolean isOperator(@Nullable Player player) {
        return Permissions.isOperator(player, 1);
    }

    /**
     * Checks if the player is an operator with at least the permission level.
     *
     * @param player the player
     * @param permissionLevel the lowest operator level that counts
     * @return {@code true} if the player is on the operator list with at least the level, or is in creative mode and the
     *     owner of the singleplayer world. {@code false} when no server runs or the player is {@code null}, and for a
     *     guest of a world that is open to LAN who is not on the operator list with the level.
     */
    public static boolean isOperator(@Nullable Player player, int permissionLevel) {
        if (player == null) {
            return false;
        }

        var server = ServerUtils.server();
        var list = ServerUtils.playerList();
        if (list == null) {
            return false;
        }

        var entry = list.getOps().get(player.getGameProfile());
        return (entry != null && entry.getLevel() >= permissionLevel) || (server != null && server.isSingleplayerOwner(player.getGameProfile()) && player.isCreative());
    }

    /**
     * Holds whether the Bukkit API is present. The lookup runs once, when the first player is checked.
     */
    private static final class Hybrid {

        private static final boolean PRESENT = Mods.modLoader().isHybrid();

        private Hybrid() {
            ExceptionUtils.throwCannotInstantiateClassException();
        }
    }
}
