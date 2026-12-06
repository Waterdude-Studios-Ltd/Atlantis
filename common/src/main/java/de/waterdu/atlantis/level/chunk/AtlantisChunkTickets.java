package de.waterdu.atlantis.level.chunk;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps chunks loaded with a ticket type of Atlantis instead of the vanilla force flag. Each owner of a chunk has its
 * own ticket, so one owner that stops loading a chunk does not unload it for another owner, or for {@code /forceload}.
 * The tickets load the chunk and tick its entities and block entities like a vanilla forced chunk.
 */
final class AtlantisChunkTickets {

    static final TicketType<String> TYPE = TicketType.create("atlantis", String::compareTo);

    private static final int DISTANCE = 2;
    private static final Set<Key> ACTIVE = ConcurrentHashMap.newKeySet();

    private AtlantisChunkTickets() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Identifies one ticket of Atlantis.
     *
     * @param level the key of the level
     * @param chunk the packed position of the chunk
     * @param owner the owner of the ticket
     */
    private record Key(ResourceKey<Level> level, long chunk, String owner) {}

    /**
     * Adds the ticket of the owner to the chunk.
     *
     * @param level the level of the chunk
     * @param x the chunk X coordinate
     * @param z the chunk Z coordinate
     * @param owner the owner of the ticket
     * @return {@code true} if the owner had no ticket on the chunk before
     */
    static boolean add(ServerLevel level, int x, int z, String owner) {
        if (!ACTIVE.add(new Key(level.dimension(), ChunkPos.asLong(x, z), owner))) {
            return false;
        }

        level.getChunkSource().addRegionTicket(TYPE, new ChunkPos(x, z), DISTANCE, owner);
        return true;
    }

    /**
     * Removes the ticket of the owner from the chunk. Tickets of other owners stay.
     *
     * @param level the level of the chunk
     * @param x the chunk X coordinate
     * @param z the chunk Z coordinate
     * @param owner the owner of the ticket
     * @return {@code true} if the owner had a ticket on the chunk
     */
    static boolean remove(ServerLevel level, int x, int z, String owner) {
        if (!ACTIVE.remove(new Key(level.dimension(), ChunkPos.asLong(x, z), owner))) {
            return false;
        }

        level.getChunkSource().removeRegionTicket(TYPE, new ChunkPos(x, z), DISTANCE, owner);
        return true;
    }

    /**
     * Checks if the owner has a ticket on the chunk.
     *
     * @param level the key of the level
     * @param x the chunk X coordinate
     * @param z the chunk Z coordinate
     * @param owner the owner of the ticket
     * @return {@code true} if the owner has a ticket on the chunk
     */
    static boolean has(ResourceKey<Level> level, int x, int z, String owner) {
        return ACTIVE.contains(new Key(level, ChunkPos.asLong(x, z), owner));
    }

    /**
     * Forgets the tickets of a level, for example when it is removed with its tickets.
     *
     * @param level the key of the level
     */
    static void forget(ResourceKey<Level> level) {
        ACTIVE.removeIf(key -> key.level().equals(level));
    }

    /**
     * Forgets every ticket. Atlantis calls this after the server stopped, because the tickets end with the server.
     */
    static void clear() {
        ACTIVE.clear();
    }
}
