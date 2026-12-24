package de.waterdu.atlantis.mojang;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import de.waterdu.atlantis.util.java.UUIDUtils;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

/**
 * Holds the UUID, the current name and the signed skin of a Minecraft account, as the Mojang session server sends
 * them.
 *
 * @param uuid the UUID of the account
 * @param name the current name of the account
 * @param skin the signed skin, empty if the account has no {@code textures} property
 */
public record MojangProfile(UUID uuid, String name, Skin skin) {

    /**
     * Creates a game profile with the UUID, the name and the skin of this profile, for example for a player head.
     *
     * @return the game profile, with a {@code textures} property if this profile has a skin
     */
    public GameProfile toGameProfile() {
        var profile = new GameProfile(this.uuid, this.name);
        if (this.skin.hasSkin()) {
            profile.getProperties().put("textures", this.skin.toProperty());
        }
        return profile;
    }

    /**
     * Reads a profile from a response of the Mojang API. The {@code properties} array is optional, because only the
     * session server sends it.
     *
     * @param json the body of the response
     * @return the profile, or {@code null} if the body has no {@code id} or no {@code name}
     */
    static @Nullable MojangProfile parse(@Nullable JsonElement json) {
        if (!(json instanceof JsonObject object) || !object.has("id") || !object.has("name")) {
            return null;
        }

        var uuid = UUIDUtils.fromString(object.get("id").getAsString());
        var name = object.get("name").getAsString();
        var skin = new Skin();
        if (object.get("properties") instanceof JsonArray properties) {
            for (var property : properties) {
                if (property instanceof JsonObject entry && entry.has("name") && entry.has("value") && "textures".equals(entry.get("name").getAsString())) {
                    skin = new Skin(entry.get("value").getAsString(), entry.has("signature") ? entry.get("signature").getAsString() : "");
                    break;
                }
            }
        }

        return new MojangProfile(uuid, name, skin);
    }
}
