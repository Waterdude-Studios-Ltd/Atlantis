package de.waterdu.atlantis.mojang;

import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.playerdata.AtlantisPlayer;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Gets the signed skin of a player from the Mojang session server.
 */
public class SkinQuery implements Query<Skin> {

    private @Nullable AtlantisPlayer pd;
    private final UUID uuid;
    private final CompletableFuture<Skin> result;

    /**
     * Creates a query for the skin of a player.
     *
     * @param uuid the UUID of the player
     */
    private SkinQuery(UUID uuid) {
        this.uuid = uuid;
        this.result = new CompletableFuture<>();
    }

    /**
     * Creates a query for the skin of a player. The query completes with an empty {@link Skin} if the player does
     * not exist, has no skin or the request fails.
     *
     * @param uuid the UUID of the player
     * @return the query
     */
    public static SkinQuery from(UUID uuid) {
        return new SkinQuery(uuid);
    }

    /**
     * Stores the skin in the player data and saves it when the request succeeds.
     *
     * @param pd the player data to update
     * @return this query
     */
    public SkinQuery to(AtlantisPlayer pd) {
        this.pd = pd;
        return this;
    }

    /**
     * Requests the profile from the session server and reads its {@code textures} property. Then completes the
     * future with a {@link Skin} that holds the value and the signature of the property as Mojang sent them, so that
     * the signature matches and the model of the skin is kept.
     */
    @Override
    public void run() {
        var skin = new Skin();
        try {
            var response = MojangAPI.get(URI.create(MojangAPI.SESSION_PROFILE + UUIDQuery.undashed(this.uuid) + "?unsigned=false"));
            var profile = MojangProfile.parse(MojangAPI.body(response, "Skin"));
            if (profile != null) {
                skin = profile.skin();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            AtlantisLogger.warn("Skin query failed: {}", e.toString());
        }

        if (skin.hasSkin() && this.pd != null) {
            this.pd.setSkinObject(skin);
            this.pd.save();
        }

        this.result.complete(skin);
    }

    /**
     * @return the future that completes with the skin, or with an empty {@link Skin} if the player does not exist,
     *     has no skin or the request fails
     */
    @Override
    public CompletableFuture<Skin> future() {
        return this.result;
    }
}
