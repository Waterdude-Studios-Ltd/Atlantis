package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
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
    record Target(ServerLevel level, Vec3 position, float yRot, float xRot) {
    }

    /**
     * Moves every player in the level to the exit target of the runtime level, and clears the respawn points of
     * online players that are in the level. Before the move, it closes the menu of each player, dismounts them, ends
     * their Pokémon battle and recalls their sent-out Pokémon.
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
        var players = List.copyOf(level.players());
        if (!players.isEmpty()) {
            var owners = new HashSet<UUID>();
            for (var player : players) {
                LevelEvacuator.prepare(player);
                owners.add(player.getUUID());
            }

            LevelEvacuator.recallPokemon(level, owners);

            for (var player : players) {
                var target = LevelEvacuator.exitTarget(runtime, player);
                player.teleportTo(target.level(), target.position().x, target.position().y, target.position().z, target.yRot(), target.xRot());
            }
        }

        if (clearRespawnPoints) {
            LevelEvacuator.clearRespawnPoints(level.getServer(), level.dimension());
        }

        return players.size();
    }

    /**
     * Closes the menu of the player, dismounts it and ends its Pokémon battle. A failure is logged and does not stop
     * the evacuation.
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
            if (player.getRespawnDimension().equals(key)) {
                player.setRespawnPosition(Level.OVERWORLD, null, 0.0F, false, false);
            }
        }
    }
}
