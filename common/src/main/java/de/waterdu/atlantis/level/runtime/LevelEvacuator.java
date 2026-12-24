package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.level.runtime.spec.RemoveReason;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Moves players out of a runtime level before it is removed.
 */
final class LevelEvacuator {

    private LevelEvacuator() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * A position that a player is moved to.
     *
     * @param level the target level
     * @param position the target position
     * @param yRot the yaw
     * @param xRot the pitch
     */
    record Target(ServerLevel level, Vec3 position, float yRot, float xRot) {}

    /**
     * Moves every player in the level to the exit target of the runtime level, and clears the respawn points of
     * online players that are in the level. Before the move, it closes the menu of each player, dismounts them, ends
     * their Pokémon battle and recalls their sent-out Pokémon. A player on the death screen respawns, except when the
     * server stops. An error for one player is logged and does not stop the evacuation of the others.
     *
     * @param runtime the runtime level
     * @param level the server level of the runtime level
     * @return the number of players that were moved
     */
    static int evacuate(RuntimeLevel runtime, ServerLevel level) {
        return LevelEvacuator.evacuate(runtime, level, true);
    }

    /**
     * Moves every player in the level to the exit target of the runtime level, as {@link #evacuate(RuntimeLevel,
     * ServerLevel)} does, but can keep the respawn points in the level, for a level that stays.
     *
     * @param runtime the runtime level
     * @param level the server level of the runtime level
     * @param clearRespawnPoints {@code true} to clear the respawn points of online players in the level
     * @return the number of players that were moved
     */
    static int evacuate(RuntimeLevel runtime, ServerLevel level, boolean clearRespawnPoints) {
        if (clearRespawnPoints) {
            LevelEvacuator.clearRespawnPoints(level.getServer(), level.dimension());
        }

        var players = LevelEvacuator.playersIn(level);
        if (players.isEmpty()) {
            return 0;
        }

        var owners = new HashSet<UUID>();
        for (var player : players) {
            owners.add(player.getUUID());

            try {
                LevelEvacuator.prepare(player);
            } catch (RuntimeException e) {
                LevelEvacuator.logFailure(runtime, player, e);
            }
        }

        LevelEvacuator.recallPokemon(level, owners);
        var moved = 0;
        for (var player : players) {
            try {
                if (LevelEvacuator.moveOut(runtime, level, player)) {
                    moved++;
                }
            } catch (RuntimeException e) {
                LevelEvacuator.logFailure(runtime, player, e);
            }
        }
        return moved;
    }

    /**
     * Finds the players who belong to a level: the players that the level lists, and the online players whose level it
     * is although the level does not list them. A player on the death screen is one of those: the game takes it out of
     * the level, but its connection still ticks it there.
     *
     * @param level the level
     * @return the players
     */
    static List<ServerPlayer> playersIn(ServerLevel level) {
        var players = new LinkedHashSet<>(level.players());
        for (var player : level.getServer().getPlayerList().getPlayers()) {
            if (player.serverLevel() == level) {
                players.add(player);
            }
        }
        return List.copyOf(players);
    }

    /**
     * Moves a player to the exit target of a runtime level. An online player who is dead, or who is no longer in the
     * level, respawns first, because the game does not change the level of such a player. When the server stops, it is
     * placed at the world spawn as it is instead: it is saved there, and respawns after the next login. A player whose
     * respawn fails is disconnected, because the player list may have lost it already.
     *
     * @param runtime the runtime level
     * @param level the server level of the runtime level
     * @param player the player
     * @return {@code true} if the player is in another level now
     */
    private static boolean moveOut(RuntimeLevel runtime, ServerLevel level, ServerPlayer player) {
        var online = player.server.getPlayerList().getPlayer(player.getUUID()) == player;
        var current = player;
        if (online && (player.isRemoved() || player.isDeadOrDying())) {
            if (runtime.removeReason() == RemoveReason.SHUTDOWN || RuntimeLevels.isStopping()) {
                LevelEvacuator.placeAtSpawn(player);
                return true;
            }

            try {
                current = LevelEvacuator.respawn(player);
            } catch (RuntimeException e) {
                LevelEvacuator.logFailure(runtime, player, e);
                LevelEvacuator.disconnectAfterFailedRespawn(player);
                return false;
            }
        }

        var target = LevelEvacuator.exitTarget(runtime, current);
        current.teleportTo(target.level(), target.position().x, target.position().y, target.position().z, target.yRot(), target.xRot());

        return current.serverLevel() != level;
    }

    /**
     * Disconnects a player whose respawn threw an error. If the respawn already put the new player entity into the
     * player list, the connection gets it first, so that the logout removes that entity. A player who died in a hardcore
     * world is a spectator then, as after a respawn without an error.
     *
     * @param player the player entity from before the respawn
     */
    private static void disconnectAfterFailedRespawn(ServerPlayer player) {
        var connection = player.connection;
        var listed = player.server.getPlayerList().getPlayer(player.getUUID());
        if (listed != null) {
            connection.player = listed;
        }

        AtlantisLogger.warn("{} is disconnected, because its respawn outside a runtime level failed", player.getScoreboardName());

        try {
            if (connection.player != player && player.isDeadOrDying()) {
                LevelEvacuator.endHardcoreLife(connection.player);
            }
        } finally {
            LevelEvacuator.disconnect(connection.player, TextUtils.asComponent(Strings.Level.Removed.format()));
        }
    }

    /**
     * Makes a player who respawned after a death a spectator if the world is hardcore, as the game does.
     *
     * @param respawned the new player entity
     */
    private static void endHardcoreLife(ServerPlayer respawned) {
        var server = respawned.server;
        if (!server.isHardcore()) {
            return;
        }

        respawned.setGameMode(GameType.SPECTATOR);
        respawned.level().getGameRules().getRule(GameRules.RULE_SPECTATORSGENERATECHUNKS).set(false, server);
    }

    /**
     * Respawns a player as the game does when the client asks for it on the death screen.
     *
     * @param player the player, who is online
     * @return the new player entity
     */
    private static ServerPlayer respawn(ServerPlayer player) {
        var server = player.server;
        var connection = player.connection;
        var dead = player.isDeadOrDying();
        player.wonGame = false;
        var respawned = server.getPlayerList().respawn(player, !dead, dead ? Entity.RemovalReason.KILLED : Entity.RemovalReason.CHANGED_DIMENSION);
        connection.player = respawned;

        if (dead) {
            LevelEvacuator.endHardcoreLife(respawned);
        }

        return respawned;
    }

    /**
     * Disconnects a player who could not be moved out of a level that closes. The player is placed at the world spawn
     * first, so that its connection does not tick it in the closed level until it is closed, which would block the
     * server.
     *
     * @param player the player
     * @param reason the reason that the client shows
     */
    static void disconnect(ServerPlayer player, Component reason) {
        LevelEvacuator.placeAtSpawn(player);
        player.connection.disconnect(reason);
    }

    /**
     * Takes a player out of its level and gives it the overworld as its level, at the world spawn, without adding it to
     * the players of the overworld. The player is then only saved, and its connection never ticks it in a closed level.
     *
     * @param player the player
     */
    private static void placeAtSpawn(ServerPlayer player) {
        player.stopRiding();

        if (!player.isRemoved()) {
            player.serverLevel().removePlayerImmediately(player, Entity.RemovalReason.UNLOADED_WITH_PLAYER);
        }

        var target = LevelEvacuator.spawnTarget(player);
        player.setServerLevel(target.level());
        player.moveTo(target.position(), target.yRot(), target.xRot());
    }

    /**
     * Logs that a player could not be moved, once for each player and level, because the evacuation is repeated in each
     * tick of the removal.
     *
     * @param runtime the runtime level
     * @param player the player
     * @param error the error
     */
    private static void logFailure(RuntimeLevel runtime, ServerPlayer player, RuntimeException error) {
        if (runtime.markEvacuationFailed(player.getUUID())) {
            AtlantisLogger.error("Cannot move " + player.getScoreboardName() + " out of the runtime level " + runtime.key().location(), error);
        }
    }

    /**
     * Closes the menu of the player, dismounts it and ends its Pokémon battle. A failure of the battle is logged.
     *
     * @param player the player to prepare
     */
    static void prepare(ServerPlayer player) {
        player.closeContainer();
        player.stopRiding();
        player.ejectPassengers();

        if (!Mods.isDelegatePresent(PokemonDelegate.class)) {
            return;
        }

        try {
            var battle = Mods.pokemon().battle(player);
            if (battle != null && !battle.hasEnded()) {
                battle.end();
            }
        } catch (RuntimeException e) {
            AtlantisLogger.error("Cannot end the battle of " + player.getScoreboardName() + " before moving it out of a runtime level", e);
        }
    }

    /**
     * Recalls the sent-out Pokémon in the level that belong to the given players.
     *
     * @param level the level
     * @param owners the UUIDs of the players
     */
    private static void recallPokemon(ServerLevel level, Set<UUID> owners) {
        if (!Mods.isDelegatePresent(PokemonDelegate.class)) {
            return;
        }

        var entities = new ArrayList<Entity>();
        level.getAllEntities().forEach(entities::add);

        for (var entity : entities) {
            try {
                var pokemon = Mods.pokemon().pokemonEntity(entity);
                if (pokemon != null && pokemon.ownerUUID() != null && owners.contains(pokemon.ownerUUID())) {
                    pokemon.recall();
                }
            } catch (RuntimeException e) {
                AtlantisLogger.error("Cannot recall a Pokémon before its owner leaves a runtime level", e);
            }
        }
    }

    /**
     * Finds where a player goes. It uses the exit function of the spec. If there is none, if it fails, or if its
     * level is not loaded, is the same level, does not accept players or has a runtime dimension type that the client
     * of the player does not have, it uses the world spawn.
     *
     * @param runtime the runtime level that the player leaves
     * @param player the player
     * @return the target
     */
    static Target exitTarget(RuntimeLevel runtime, ServerPlayer player) {
        var exit = runtime.spec().exit();
        if (exit != null) {
            try {
                var position = exit.apply(player);
                var level = position == null ? null : position.level();
                if (level != null && !level.dimension().equals(runtime.key()) && RuntimeLevels.acceptsPlayers(level.dimension()) && RuntimeDimensionTypes.knows(player, level.dimensionTypeRegistration())) {
                    return new Target(level, new Vec3(position.x(), position.y(), position.z()), position.yRot(), position.xRot());
                }

                AtlantisLogger.warn("The exit of {} for {} is not usable. The player goes to the world spawn.", runtime.key().location(), player.getScoreboardName());
            } catch (RuntimeException e) {
                AtlantisLogger.error("The exit function of " + runtime.key().location() + " failed. The player goes to the world spawn.", e);
            }
        }
        return LevelEvacuator.spawnTarget(player);
    }

    /**
     * Finds a safe position at the world spawn for the player.
     *
     * @param player the player
     * @return the target at the world spawn
     */
    static Target spawnTarget(ServerPlayer player) {
        var overworld = player.server.overworld();
        var position = player.adjustSpawnLocation(overworld, overworld.getSharedSpawnPos()).getBottomCenter();
        return new Target(overworld, position, overworld.getSharedSpawnAngle(), 0.0F);
    }

    /**
     * Clears the respawn points of online players that are in the level.
     *
     * @param server the server
     * @param key the key of the level
     */
    static void clearRespawnPoints(MinecraftServer server, ResourceKey<Level> key) {
        for (var player : server.getPlayerList().getPlayers()) {
            if (!player.getRespawnDimension().equals(key)) {
                continue;
            }

            try {
                player.setRespawnPosition(Level.OVERWORLD, null, 0.0F, false, false);
            } catch (RuntimeException e) {
                AtlantisLogger.error("Cannot clear the respawn point of " + player.getScoreboardName() + " in " + key.location(), e);
            }
        }
    }
}
