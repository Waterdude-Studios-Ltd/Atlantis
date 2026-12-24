package de.waterdu.atlantis.mojang;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Gets the current name of a player from the Mojang API.
 */
public class UsernameQuery implements Query<String> {

    private @Nullable AtlantisPlayer pd;
    private final UUID uuid;
    private final CompletableFuture<String> result;

    /**
     * Creates a query for the name of a player.
     *
     * @param uuid the UUID of the player
     */
    private UsernameQuery(UUID uuid) {
        this.uuid = uuid;
        this.result = new CompletableFuture<>();
    }

    /**
     * Creates a query for the name of a player. The query completes with an empty string if the player does not
     * exist or the request fails.
     *
     * @param uuid the UUID of the player
     * @return the query
     */
    public static UsernameQuery from(UUID uuid) {
        return new UsernameQuery(uuid);
    }

    /**
     * Updates the name in the player data and saves it when the request succeeds.
     *
     * @param pd the player data to update
     * @return this query
     */
    public UsernameQuery to(AtlantisPlayer pd) {
        this.pd = pd;
        return this;
    }

    /**
     * Requests the profile of the UUID and completes the future with its {@code name}.
     */
    @Override
    public void run() {
        var name = "";
        try {
            var response = MojangAPI.get(URI.create(MojangAPI.PROFILE_BY_UUID + UUIDQuery.undashed(this.uuid)));
            var profile = MojangProfile.parse(MojangAPI.body(response, "Username"));
            if (profile != null) {
                name = profile.name();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            AtlantisLogger.warn("Username query failed: {}", e.toString());
        }

        if (!name.isEmpty() && this.pd != null) {
            this.pd.setNameAndUpdate(name);
            this.pd.save();
        }

        this.result.complete(name);
    }

    /**
     * @return the future that completes with the name, or with an empty string if the player does not exist or the
     *     request fails
     */
    @Override
    public CompletableFuture<String> future() {
        return this.result;
    }
}
