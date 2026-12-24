package de.waterdu.atlantis.mojang;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.properties.Property;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Holds the Base64 texture value of a player skin and its signature.
 */
public class Skin {

    private String skin;
    private String signature;

    /**
     * Creates an empty skin with no texture and no signature.
     */
    public Skin() {
        this("", "");
    }

    /**
     * Creates a skin with a texture and a signature.
     *
     * @param skin the Base64 texture value, or an empty string for none
     * @param signature the signature of the texture, or an empty string for none
     */
    public Skin(String skin, String signature) {
        this.skin = skin;
        this.signature = signature;
    }

    /**
     * Checks if this skin has a texture value.
     *
     * @return {@code true} if the texture value is not empty
     */
    public boolean hasSkin() {
        return !this.skin.isEmpty();
    }

    /**
     * Checks if this skin has a signature.
     *
     * @return {@code true} if the signature is not empty
     */
    public boolean hasSignature() {
        return !this.signature.isEmpty();
    }

    /**
     * @return the Base64 texture value, or an empty string for none
     */
    public String skin() {
        return this.skin;
    }

    /**
     * Sets the texture value.
     *
     * @param skin the Base64 texture value, or an empty string for none
     */
    public void setSkin(String skin) {
        this.skin = skin;
    }

    /**
     * @return the signature of the texture, or an empty string for none
     */
    public String signature() {
        return this.signature;
    }

    /**
     * Sets the signature of the texture.
     *
     * @param signature the signature, or an empty string for none
     */
    public void setSignature(String signature) {
        this.signature = signature;
    }

    /**
     * Gets the URL of the skin texture from the texture value.
     *
     * @return the URL, or {@code null} if there is no skin texture or the value cannot be read
     */
    public @Nullable String skinUrl() {
        return this.textureUrl("SKIN");
    }

    /**
     * Gets the URL of the cape texture from the texture value.
     *
     * @return the URL, or {@code null} if there is no cape or the value cannot be read
     */
    public @Nullable String capeUrl() {
        return this.textureUrl("CAPE");
    }

    /**
     * Checks if the skin texture uses the slim model, with arms 3 pixels wide.
     *
     * @return {@code true} if the model of the skin texture is {@code slim}
     */
    public boolean isSlim() {
        var textures = this.textures();
        if (textures == null || !(textures.get("SKIN") instanceof JsonObject skin) || !(skin.get("metadata") instanceof JsonObject metadata)) {
            return false;
        }
        return metadata.has("model") && "slim".equals(metadata.get("model").getAsString());
    }

    /**
     * Creates the {@code textures} property of a game profile from this skin, so that a player head or a player
     * entity shows it.
     *
     * @return the property, with no signature if this skin has none
     */
    public Property toProperty() {
        return new Property("textures", this.skin, this.hasSignature() ? this.signature : null);
    }

    /**
     * Checks if the value was rebuilt by an older Atlantis version, which kept only the skin URL. Such a value has no
     * {@code profileId}, and its signature does not match it.
     *
     * @return {@code true} if the skin should be looked up again
     */
    public boolean isRebuilt() {
        if (!this.hasSkin()) {
            return false;
        }

        var json = this.decode();
        return json == null || !json.has("profileId");
    }

    /**
     * Gets the URL of one texture from the texture value.
     *
     * @param type the type of the texture, {@code SKIN} or {@code CAPE}
     * @return the URL, or {@code null} if there is no such texture or the value cannot be read
     */
    private @Nullable String textureUrl(String type) {
        var textures = this.textures();
        if (textures == null || !(textures.get(type) instanceof JsonObject texture) || !texture.has("url")) {
            return null;
        }
        return texture.get("url").getAsString();
    }

    /**
     * Gets the {@code textures} object from the texture value.
     *
     * @return the object, or {@code null} if there is none or the value cannot be read
     */
    private @Nullable JsonObject textures() {
        var json = this.decode();
        return json != null && json.get("textures") instanceof JsonObject textures ? textures : null;
    }

    /**
     * Decodes the Base64 texture value as JSON.
     *
     * @return the JSON object, or {@code null} if there is no value or the value cannot be read
     */
    private @Nullable JsonObject decode() {
        if (!this.hasSkin()) {
            return null;
        }

        try {
            return JsonParser.parseString(new String(Base64.getDecoder().decode(this.skin), StandardCharsets.UTF_8)) instanceof JsonObject json ? json : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
