package de.waterdu.atlantis.util.text.adventure;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.permission.PermissionDefault;
import de.waterdu.atlantis.permission.Permissions;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.audience.ForwardingAudience;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * Makes Adventure audiences for players, command sources and the console. The audiences work on NeoForge and Fabric
 * without a platform mod. Players also get their audience from {@code player.audience()}.
 * <p>
 * Groups of players are {@link ForwardingAudience}s that find their players each time content is sent. Thus, a group
 * can be kept, and it reaches the players who are online at that time.
 */
public final class Audiences {

    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    private Audiences() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets the audience of a player.
     *
     * @param player the player
     * @return the audience, bound to the UUID of the player
     */
    public static PlayerAudience player(ServerPlayer player) {
        return Audiences.player(player.getUUID());
    }

    /**
     * Gets the audience of a player by UUID. The audience does nothing while the player is offline.
     *
     * @param uuid the UUID of the player
     * @return the audience
     */
    public static PlayerAudience player(UUID uuid) {
        return new PlayerAudience(uuid);
    }

    /**
     * Gets the audience of a command source. Messages go through the source. Other content goes to the player of the
     * source.
     *
     * @param source the command source
     * @return the audience
     */
    public static Audience source(CommandSourceStack source) {
        return new SourceAudience(source);
    }

    /**
     * Gets the audience of the server console.
     *
     * @return the audience
     */
    public static Audience console() {
        return ConsoleAudience.INSTANCE;
    }

    /**
     * Gets the audience of every online player.
     *
     * @return the audience
     */
    public static ForwardingAudience players() {
        return Audiences.matching(player -> true);
    }

    /**
     * Gets the audience of every online player and the console.
     *
     * @return the audience
     */
    public static ForwardingAudience all() {
        return () -> {
            var audiences = new ArrayList<Audience>();
            ServerUtils.forEachPlayer(player -> audiences.add(Audiences.player(player)));
            audiences.add(ConsoleAudience.INSTANCE);
            return audiences;
        };
    }

    /**
     * Gets the audience of the online players that match.
     *
     * @param predicate the test for each player
     * @return the audience
     */
    public static ForwardingAudience matching(Predicate<ServerPlayer> predicate) {
        return () -> {
            var audiences = new ArrayList<Audience>();
            ServerUtils.forEachPlayer(player -> {
                if (predicate.test(player)) {
                    audiences.add(Audiences.player(player));
                }
            });
            return audiences;
        };
    }

    /**
     * Gets the audience of the online players that have a permission node.
     *
     * @param node the permission node
     * @param fallback the value of the node when no permission mod sets it
     * @return the audience
     */
    public static ForwardingAudience permission(String node, PermissionDefault fallback) {
        return Audiences.matching(player -> Permissions.check(player, node, fallback));
    }

    /**
     * Gets the audience of the online players in a level.
     *
     * @param level the key of the level
     * @return the audience
     */
    public static ForwardingAudience level(ResourceKey<Level> level) {
        return Audiences.matching(player -> player.level().dimension() == level);
    }

    /**
     * Registers the listeners that hide boss bars from players who log out and call resource pack callbacks. Only the
     * first call has an effect.
     */
    public static void register() {
        if (Audiences.REGISTERED.getAndSet(true)) {
            return;
        }

        Mods.modLoader().event(UEvent.LOG_OUT).listen(payload -> {
            var uuid = payload.player().getUUID();
            AdventureBossBars.forget(uuid);
            AdventureResourcePacks.forget(uuid);
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.INTERCEPT_PACKET).listen(payload -> {
            if (payload.packet() instanceof ServerboundResourcePackPacket packet && payload.player() != null) {
                AdventureResourcePacks.handle(payload.player().getUUID(), packet);
            }
            return InteractionResult.PASS;
        });
    }
}
