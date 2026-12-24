package de.waterdu.atlantis.mojang;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Gets the UUID of a player name from the Mojang API.
 */
public class UUIDQuery implements Query<@Nullable UUID> {

    private @Nullable AtlantisPlayer pd;
    private final String name;
    private final CompletableFuture<@Nullable UUID> result;

    /**
     * Creates a query for the UUID of a player name.
     *
     * @param name the name of the player
     */
    private UUIDQuery(String name) {
        this.name = name;
        this.result = new CompletableFuture<>();
    }

    /**
     * Creates a query for the UUID of a player name. The query completes with {@code null} if the name is not valid,
     * no player has it or the request fails.
     *
     * @param name the name of the player, in any case
     * @return the query
     */
    public static UUIDQuery from(String name) {
        return new UUIDQuery(name);
    }

    /**
     * Sets the UUID in the player data and saves it when the request succeeds.
     *
     * @param pd the player data to update
     * @return this query
     */
    public UUIDQuery to(AtlantisPlayer pd) {
        this.pd = pd;
        return this;
    }

    /**
     * Requests the profile of the name and completes the future with its {@code id}. Does not send a request for a
     * name that {@link MojangAPI#isValidName(String)} refuses.
     */
    @Override
    public void run() {
        UUID uuid = null;
        if (MojangAPI.isValidName(this.name)) {
            try {
                var response = MojangAPI.get(URI.create(MojangAPI.PROFILE_BY_NAME + this.name));
                var profile = MojangProfile.parse(MojangAPI.body(response, "UUID"));
                if (profile != null) {
                    uuid = profile.uuid();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                AtlantisLogger.warn("UUID query failed: {}", e.toString());
            }
        } else {
            AtlantisLogger.debug("UUID query skipped: \"{}\" is not a valid name", this.name);
        }

        if (uuid != null && this.pd != null) {
            this.pd.setUUID(uuid);
            this.pd.save();
        }

        this.result.complete(uuid);
    }

    /**
     * @return the future that completes with the UUID, or with {@code null} if the name is not valid, no player has
     *     it or the request fails
     */
    @Override
    public CompletableFuture<@Nullable UUID> future() {
        return this.result;
    }

    /**
     * Writes a UUID without dashes, the form that the Mojang API uses.
     *
     * @param uuid the UUID
     * @return the 32 hexadecimal digits of the UUID
     */
    static String undashed(UUID uuid) {
        return uuid.toString().replace("-", "");
    }
}
