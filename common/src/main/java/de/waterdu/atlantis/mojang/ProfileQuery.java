package de.waterdu.atlantis.mojang;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Gets the name and the signed skin of a player from the Mojang session server in one request.
 */
public class ProfileQuery implements Query<@Nullable MojangProfile> {

    private @Nullable AtlantisPlayer pd;
    private final UUID uuid;
    private final CompletableFuture<@Nullable MojangProfile> result;

    /**
     * Creates a query for the profile of a player.
     *
     * @param uuid the UUID of the player
     */
    private ProfileQuery(UUID uuid) {
        this.uuid = uuid;
        this.result = new CompletableFuture<>();
    }

    /**
     * Creates a query for the profile of a player. The query completes with {@code null} if the player does not
     * exist or the request fails.
     *
     * @param uuid the UUID of the player
     * @return the query
     */
    public static ProfileQuery from(UUID uuid) {
        return new ProfileQuery(uuid);
    }

    /**
     * Updates the name and the skin in the player data and saves it when the request succeeds.
     *
     * @param pd the player data to update
     * @return this query
     */
    public ProfileQuery to(AtlantisPlayer pd) {
        this.pd = pd;
        return this;
    }

    /**
     * Requests the profile with its signed {@code textures} property from the session server and completes the
     * future with it.
     */
    @Override
    public void run() {
        MojangProfile profile = null;
        try {
            var response = MojangAPI.get(URI.create(MojangAPI.SESSION_PROFILE + UUIDQuery.undashed(this.uuid) + "?unsigned=false"));
            profile = MojangProfile.parse(MojangAPI.body(response, "Profile"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            AtlantisLogger.warn("Profile query failed: {}", e.toString());
        }

        if (profile != null && this.pd != null) {
            this.pd.setNameAndUpdate(profile.name());

            if (profile.skin().hasSkin()) {
                this.pd.setSkinObject(profile.skin());
            }

            this.pd.save();
        }

        this.result.complete(profile);
    }

    /**
     * @return the future that completes with the profile, or with {@code null} if the player does not exist or the
     *     request fails
     */
    @Override
    public CompletableFuture<@Nullable MojangProfile> future() {
        return this.result;
    }
}
