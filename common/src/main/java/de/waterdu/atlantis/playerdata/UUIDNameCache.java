package de.waterdu.atlantis.playerdata;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.datatypes.Configuration;
import net.minecraft.Util;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

import java.util.Comparator;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Caches the names and UUIDs of players in both directions. The cache is saved in {@code uuids.json}.
 */
@FileBackedObject(mod = Atlantis.ID, path = "uuids.json")
public class UUIDNameCache implements Configuration {

    private final Map<String, UUID> map = new ConcurrentHashMap<>();
    private final transient Map<UUID, String> inverse = new ConcurrentHashMap<>();
    private final transient Set<String> doubled = ConcurrentHashMap.newKeySet();
    private transient volatile boolean indexed;

    /**
     * Gets the loaded cache. The first call after each load goes through all names once.
     *
     * @return the loaded cache
     */
    private static UUIDNameCache get() {
        var instance = Atlantis.CONFIG.<UUIDNameCache>get(UUIDNameCache.class);
        if (!instance.indexed) {
            instance.index();
        }

        return instance;
    }

    /**
     * Fills the map from UUID to name, and finds the names that an older version saved more than once in different cases.
     * A join removes the others of its name, because only a join tells who has the name now.
     */
    private synchronized void index() {
        if (this.indexed) {
            return;
        }

        var names = new HashSet<String>();
        for (var entry : this.map.entrySet()) {
            this.inverse.put(entry.getValue(), entry.getKey());

            var lowerCase = UUIDNameCache.lowerCase(entry.getKey());
            if (!names.add(lowerCase)) {
                this.doubled.add(lowerCase);
            }
        }

        this.indexed = true;
    }

    /**
     * @param name the name of a player
     * @return the name in lower case, which is equal for names that differ only in case
     */
    private static String lowerCase(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    /**
     * Saves the cache to its file.
     */
    private static void write() {
        Atlantis.CONFIG.save(UUIDNameCache.class);
    }

    /**
     * Adds the name and the UUID of the player.
     *
     * @param player the player
     */
    public static void add(Player player) {
        UUIDNameCache.add(player.getName().getString(), player.getUUID());
    }

    /**
     * Adds the name and the UUID, and removes the old entries of both. The case of the name does not matter for this,
     * because two players cannot have names that differ only in case. Saves the cache only when something changes.
     * Ignores an empty name and a name that is equal to the UUID. Call it only for a name that the player has now, as at a
     * join. For a name from stored data, use {@link #addIfUnknown}.
     *
     * @param name the name of the player
     * @param uuid the UUID of the player
     */
    public static void add(String name, UUID uuid) {
        if (!UUIDNameCache.isName(name, uuid)) {
            return;
        }

        var instance = UUIDNameCache.get();
        if (!uuid.equals(UUIDNameCache.get(name)) || !name.equals(UUIDNameCache.get(uuid)) || instance.doubled.contains(UUIDNameCache.lowerCase(name))) {
            synchronized (instance) {
                instance.map.put(name, uuid);
                instance.map.keySet().removeIf(other -> other.equalsIgnoreCase(name) && !other.equals(name));
                instance.doubled.remove(UUIDNameCache.lowerCase(name));
                instance.inverse.entrySet().removeIf(entry -> entry.getValue().equalsIgnoreCase(name) && !entry.getKey().equals(uuid));

                var previousName = instance.inverse.put(uuid, name);
                if (previousName != null && !previousName.equals(name)) {
                    instance.map.remove(previousName, uuid);
                }
            }

            UUIDNameCache.write();
        }
    }

    /**
     * Adds each name and UUID only if the cache knows neither of them, and saves the cache once if something changes.
     * Stored data can be older than the cache: its player can have another name now, and its name can belong to another
     * player. Thus, it changes no entry. The case of the name does not matter. Ignores the same names as
     * {@link #add(String, UUID)}.
     *
     * @param names the names in the stored data, by the UUID of the player
     */
    public static void addIfUnknown(Map<UUID, String> names) {
        if (names.entrySet().stream().noneMatch(entry -> UUIDNameCache.isName(entry.getValue(), entry.getKey()))) {
            return;
        }

        var instance = UUIDNameCache.get();
        var changed = false;
        synchronized (instance) {
            Set<String> known = null;
            for (var entry : names.entrySet()) {
                var uuid = entry.getKey();
                var name = entry.getValue();
                if (!UUIDNameCache.isName(name, uuid) || instance.inverse.containsKey(uuid) || instance.map.containsKey(name)) {
                    continue;
                }

                if (known == null) {
                    known = instance.map.keySet().stream().map(UUIDNameCache::lowerCase).collect(Collectors.toSet());
                }

                if (known.add(UUIDNameCache.lowerCase(name))) {
                    instance.map.put(name, uuid);
                    instance.inverse.put(uuid, name);
                    changed = true;
                }
            }
        }

        if (changed) {
            UUIDNameCache.write();
        }
    }

    /**
     * Checks if the cache can hold a name.
     *
     * @param name the name of the player
     * @param uuid the UUID of the player
     * @return {@code false} for an empty name and for a name that is equal to the UUID
     */
    private static boolean isName(String name, UUID uuid) {
        return !name.isEmpty() && !name.equalsIgnoreCase(uuid.toString());
    }

    /**
     * @param name the exact name. The lookup is case-sensitive.
     * @return {@link Util#NIL_UUID} when the name is not in the cache
     */
    public static UUID get(String name) {
        return UUIDNameCache.get().map.getOrDefault(name, Util.NIL_UUID);
    }

    /**
     * Finds the player who has the name now, as far as this server knows. An entry changes only when a player joins this
     * server. Stored data can only add a player and a name that are not in the cache.
     *
     * @param name the name. An entry with the same case is preferred, else the case does not matter, as in Minecraft.
     * @return the UUID, or {@code null} when the name is not in the cache or the cache is not loaded
     */
    public static @Nullable UUID find(String name) {
        var cache = Atlantis.CONFIG.<UUIDNameCache>orElse(UUIDNameCache.class, null);
        if (cache == null) {
            return null;
        }

        var exact = cache.map.get(name);
        if (exact != null) {
            return exact;
        }

        return cache.map.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue)
                .min(Comparator.comparing(UUID::toString))
                .orElse(null);
    }

    /**
     * @return an empty string when the UUID is not in the cache
     */
    public static String get(UUID uuid) {
        return UUIDNameCache.get().inverse.getOrDefault(uuid, "");
    }
}
