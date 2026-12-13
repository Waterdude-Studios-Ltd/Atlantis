package de.waterdu.atlantis.mod.impl.common.battle;

import de.waterdu.atlantis.mod.proxy.delegate.ServerSession;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.BattleEndReason;
import de.waterdu.atlantis.mod.wrapper.pokemon.battle.UBattle;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.server.ServerUtils;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Works out why a battle ended for {@code BattleEventPayload.End}. The event bridges report what the mod tells, and
 * this class adds what the mod does not tell:
 * <ul>
 *     <li>An end that Atlantis asked for ({@code UBattle#end(BattleEndReason)}, {@code UBattle#forfeit}) keeps the
 *     reason that Atlantis gave.</li>
 *     <li>While the server stops, every abnormal end and every disconnect or death is {@link BattleEndReason#SERVER_STOP}.
 *     Pixelmon ends battles only when the players are removed at the stop, as a disconnect.</li>
 *     <li>Cobblemon stops a battle with no reason when a player leaves or dies. A player who is not in the player list,
 *     has disconnected, or whose connection is closed has left. On Fabric, Cobblemon stops the battle from the
 *     disconnect event of Fabric, before {@code ServerPlayer.disconnect()}, but the connection is already closed then.
 *     A participant with no health has died.</li>
 *     <li>The mods do not tell who ran their end battle command ({@code /endbattle} on Pixelmon, {@code /stopbattle} on
 *     Cobblemon). Both end the battle in the call of the command, so a {@link BattleEndReason#COMMAND} end while a
 *     command runs names the player or the entity that runs it.</li>
 * </ul>
 */
@ApiStatus.Internal
public final class BattleEnds {

    private static final Map<String, Ending> EXPECTED = new ConcurrentHashMap<>();
    private static final ThreadLocal<@Nullable UUID> COMMAND_SOURCE = new ThreadLocal<>();

    private BattleEnds() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Remembers the reason for an end that Atlantis asks the mod for. The next end event of the battle uses it.
     *
     * @param battle the ID of the battle
     * @param reason the reason
     * @param cause the UUID of the player or entity that caused the end, or {@code null}
     */
    public static void expect(String battle, BattleEndReason reason, @Nullable UUID cause) {
        EXPECTED.put(battle, new Ending(reason, cause));
    }

    /**
     * Remembers the reason for an end that Atlantis asks the mod for, unless a reason is already remembered for the
     * battle.
     *
     * @param battle the ID of the battle
     * @param reason the reason
     */
    public static void expectIfAbsent(String battle, BattleEndReason reason) {
        EXPECTED.putIfAbsent(battle, new Ending(reason, null));
    }

    /**
     * Forgets the reason for an end that Atlantis asked for, if the end event did not use it.
     *
     * @param battle the ID of the battle
     */
    public static void forget(String battle) {
        EXPECTED.remove(battle);
    }

    /**
     * Remembers the source of the command that the server performs now on this thread. Call it before the command
     * runs, and give the result to {@link #commandEnded(UUID)} after it ran, also if it fails.
     *
     * @param source the UUID of the player or the entity that runs the command, or {@code null} for a source with no
     *     entity, such as the console
     * @return the source that was remembered before, for a command that runs inside another command
     */
    public static @Nullable UUID commandStarted(@Nullable UUID source) {
        var previous = COMMAND_SOURCE.get();
        COMMAND_SOURCE.set(source);
        return previous;
    }

    /**
     * Restores the source of the command that ran before the command that ended.
     *
     * @param previous the result of {@link #commandStarted(UUID)}
     */
    public static void commandEnded(@Nullable UUID previous) {
        if (previous == null) {
            COMMAND_SOURCE.remove();
        } else {
            COMMAND_SOURCE.set(previous);
        }
    }

    /**
     * @return the UUID of the player or the entity that runs the command that the server performs now on this thread,
     *     or {@code null} if no command runs or its source has no entity
     */
    public static @Nullable UUID commandSource() {
        return COMMAND_SOURCE.get();
    }

    /**
     * Works out the reason and the cause of the end of a battle.
     *
     * @param battle the battle that ends
     * @param reported the reason that the mod tells
     * @param reportedCause the UUID of the participant that the mod names as the cause, or {@code null}
     * @return the reason and the cause
     */
    public static Ending ending(UBattle<?> battle, BattleEndReason reported, @Nullable UUID reportedCause) {
        UUID leaving = null;
        UUID dying = null;
        for (var participant : battle.participants()) {
            var uuid = participant.uuid();
            if (uuid == null) {
                continue;
            }

            if (leaving == null && participant.isPlayer() && BattleEnds.isLeaving(uuid)) {
                leaving = uuid;
            }

            if (dying == null && BattleEnds.isDying(participant.entity())) {
                dying = uuid;
            }
        }

        var cause = reported == BattleEndReason.COMMAND && reportedCause == null ? BattleEnds.commandSource() : reportedCause;
        return BattleEnds.resolve(EXPECTED.remove(battle.id()), reported, cause, BattleEnds.isServerStopping(), leaving, dying);
    }

    /**
     * Works out the reason and the cause of the end of a battle from what is known.
     *
     * @param expected the end that Atlantis asked for, or {@code null}
     * @param reported the reason that the mod tells
     * @param reportedCause the UUID of the participant that the mod names as the cause, or {@code null}
     * @param stopping {@code true} if the server stops
     * @param leaving the UUID of a player participant who left, or {@code null}
     * @param dying the UUID of a participant with no health, or {@code null}
     * @return the reason and the cause
     */
    public static Ending resolve(@Nullable Ending expected, BattleEndReason reported, @Nullable UUID reportedCause, boolean stopping, @Nullable UUID leaving, @Nullable UUID dying) {
        if (expected != null) {
            return expected;
        }

        var unclear = reported.isAbnormal() || reported == BattleEndReason.DISCONNECT || reported == BattleEndReason.DEATH;
        if (stopping && unclear) {
            return new Ending(BattleEndReason.SERVER_STOP, null);
        }

        return switch (reported) {
            case DISCONNECT -> new Ending(reported, leaving != null ? leaving : reportedCause);
            case DEATH -> new Ending(reported, dying != null ? dying : reportedCause);
            case COMMAND, OTHER -> {
                if (leaving != null) {
                    yield new Ending(BattleEndReason.DISCONNECT, leaving);
                }

                yield dying != null ? new Ending(BattleEndReason.DEATH, dying) : new Ending(reported, reportedCause);
            }
            default -> new Ending(reported, reportedCause);
        };
    }

    /**
     * Checks if the online player left the server or is about to.
     *
     * @param uuid the UUID of the player
     * @return {@code true} if the player is not in the player list, has disconnected, or has a closed connection
     */
    public static boolean isLeaving(UUID uuid) {
        var server = ServerUtils.server();
        if (server == null) {
            return false;
        }

        var player = server.getPlayerList().getPlayer(uuid);
        return player == null || player.hasDisconnected() || player.connection == null || !player.connection.isAcceptingMessages();
    }

    /**
     * Checks if the entity has died or is dying.
     *
     * @param entity the entity, or {@code null}
     * @return {@code true} if the entity is a living entity with no health
     */
    public static boolean isDying(@Nullable Entity entity) {
        return entity instanceof LivingEntity living && living.isDeadOrDying();
    }

    /**
     * Checks if the server stops. Mods can end battles in their own stop hooks before Atlantis runs its hook, so a
     * server that no longer runs also counts.
     *
     * @return {@code true} if the server stops or no server runs
     */
    public static boolean isServerStopping() {
        var server = ServerUtils.server();
        return ServerSession.isStopping() || server == null || !server.isRunning();
    }

    /**
     * Holds the reason and the cause of the end of a battle.
     *
     * @param reason the reason
     * @param cause the UUID of the player or entity that caused the end, or {@code null}
     */
    public record Ending(BattleEndReason reason, @Nullable UUID cause) {}
}
