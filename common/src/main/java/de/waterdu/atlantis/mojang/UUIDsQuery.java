package de.waterdu.atlantis.mojang;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import de.waterdu.atlantis.AtlantisLogger;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Gets the UUIDs of many player names from the Mojang API, with one request for each
 * {@link MojangAPI#MAX_NAMES_PER_REQUEST} names.
 */
public class UUIDsQuery implements Query<Map<String, UUID>> {

    private final List<String> names;
    private final CompletableFuture<Map<String, UUID>> result;

    /**
     * Creates a query for the UUIDs of player names.
     *
     * @param names the valid names without duplicates
     */
    private UUIDsQuery(List<String> names) {
        this.names = names;
        this.result = new CompletableFuture<>();
    }

    /**
     * Creates a query for the UUIDs of player names. Names that {@link MojangAPI#isValidName(String)} refuses and
     * names that differ only in case are sent once or not at all.
     *
     * @param names the names of the players, in any case
     * @return the query
     */
    public static UUIDsQuery from(Collection<String> names) {
        var unique = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (var name : names) {
            if (MojangAPI.isValidName(name)) {
                unique.add(name);
            }
        }
        return new UUIDsQuery(List.copyOf(unique));
    }

    /**
     * Requests the profiles of the names in groups of {@link MojangAPI#MAX_NAMES_PER_REQUEST} and completes the
     * future with all UUIDs that were found. A group that fails is left out, and the other groups still count.
     */
    @Override
    public void run() {
        var uuids = new TreeMap<String, UUID>(String.CASE_INSENSITIVE_ORDER);
        for (var start = 0; start < this.names.size(); start += MojangAPI.MAX_NAMES_PER_REQUEST) {
            var group = new JsonArray();
            this.names.subList(start, Math.min(start + MojangAPI.MAX_NAMES_PER_REQUEST, this.names.size())).forEach(group::add);

            try {
                var response = MojangAPI.post(URI.create(MojangAPI.PROFILES_BY_NAMES), group);
                uuids.putAll(UUIDsQuery.parse(MojangAPI.body(response, "UUIDs")));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                AtlantisLogger.warn("UUIDs query failed: {}", e.toString());
            }
        }

        this.result.complete(Collections.unmodifiableMap(uuids));
    }

    /**
     * @return the future that completes with a map of the names as Mojang spells them to their UUIDs. The map
     *     ignores case, and it leaves out names that no player has.
     */
    @Override
    public CompletableFuture<Map<String, UUID>> future() {
        return this.result;
    }

    /**
     * Reads the profiles of a bulk response.
     *
     * @param json the body of the response
     * @return the names as Mojang spells them, with their UUIDs. Empty if the body is not an array.
     */
    static Map<String, UUID> parse(@Nullable JsonElement json) {
        var uuids = new TreeMap<String, UUID>(String.CASE_INSENSITIVE_ORDER);
        if (json instanceof JsonArray array) {
            for (var element : array) {
                var profile = MojangProfile.parse(element);
                if (profile != null) {
                    uuids.put(profile.name(), profile.uuid());
                }
            }
        }
        return uuids;
    }

    /**
     * @return the names that this query sends
     */
    List<String> names() {
        return this.names;
    }
}
