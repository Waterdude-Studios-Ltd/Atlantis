package de.waterdu.atlantis.mod.version;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Holds the contents of an update file in the format of NeoForge's version checker.
 *
 * @param homepage the URL of the homepage, or {@code null} if the file has none
 * @param promos the promoted versions, by {@code <minecraft>-latest} and {@code <minecraft>-recommended}
 * @param changelogs the changelog of each version, by Minecraft version and then by mod version, in file order
 */
public record UpdateJson(@Nullable String homepage, Map<String, String> promos, Map<String, Map<String, String>> changelogs) {

    public static final String HOMEPAGE = "homepage";
    public static final String PROMOS = "promos";
    public static final String LATEST_SUFFIX = "-latest";
    public static final String RECOMMENDED_SUFFIX = "-recommended";

    /**
     * Creates the update file with unmodifiable copies of the maps that keep their order.
     *
     * @param homepage the URL of the homepage, or {@code null} if the file has none
     * @param promos the promoted versions, by {@code <minecraft>-latest} and {@code <minecraft>-recommended}
     * @param changelogs the changelog of each version, by Minecraft version and then by mod version
     */
    public UpdateJson {
        promos = Collections.unmodifiableMap(new LinkedHashMap<>(promos));
        var copy = new LinkedHashMap<String, Map<String, String>>();
        changelogs.forEach((key, value) -> copy.put(key, Collections.unmodifiableMap(new LinkedHashMap<>(value))));
        changelogs = Collections.unmodifiableMap(copy);
    }

    /**
     * Parses an update file. Every top-level object other than {@code promos} is read as the changelogs of a
     * Minecraft version. Values that are not strings are ignored.
     *
     * @param json the JSON contents of the file
     * @return the update file
     * @throws IllegalArgumentException if the JSON is not an object or has no {@code promos} object
     * @throws com.google.gson.JsonParseException if the JSON is malformed
     */
    public static UpdateJson parse(String json) {
        var element = JsonParser.parseString(json);
        if (!element.isJsonObject()) {
            throw new IllegalArgumentException("Update file is not a JSON object");
        }

        var root = element.getAsJsonObject();
        var promos = root.get(PROMOS);
        if (promos == null || !promos.isJsonObject()) {
            throw new IllegalArgumentException("Update file has no '" + PROMOS + "' object");
        }

        var changelogs = new LinkedHashMap<String, Map<String, String>>();
        for (var entry : root.entrySet()) {
            if (!entry.getKey().equals(PROMOS) && entry.getValue().isJsonObject()) {
                changelogs.put(entry.getKey(), UpdateJson.strings(entry.getValue().getAsJsonObject()));
            }
        }

        return new UpdateJson(UpdateJson.string(root.get(HOMEPAGE)), UpdateJson.strings(promos.getAsJsonObject()), changelogs);
    }

    /**
     * @param minecraft the Minecraft version
     * @return the latest version for the Minecraft version, or {@code null} if it is not set
     */
    public @Nullable String latest(String minecraft) {
        return this.promos.get(minecraft + LATEST_SUFFIX);
    }

    /**
     * @param minecraft the Minecraft version
     * @return the recommended version for the Minecraft version, or {@code null} if it is not set
     */
    public @Nullable String recommended(String minecraft) {
        return this.promos.get(minecraft + RECOMMENDED_SUFFIX);
    }

    /**
     * @param minecraft the Minecraft version
     * @return the changelog of each version for the Minecraft version, or an empty map if there is none
     */
    public Map<String, String> changelog(String minecraft) {
        return this.changelogs.getOrDefault(minecraft, Map.of());
    }

    /**
     * Collects the string values of the object.
     *
     * @param object the object
     * @return the string values by key, in object order
     */
    private static Map<String, String> strings(JsonObject object) {
        var map = new LinkedHashMap<String, String>();
        for (var entry : object.entrySet()) {
            var value = UpdateJson.string(entry.getValue());
            if (value != null) {
                map.put(entry.getKey(), value);
            }
        }
        return map;
    }

    /**
     * @param element the element, or {@code null}
     * @return the element as a string if it is a string primitive, otherwise {@code null}
     */
    private static @Nullable String string(@Nullable JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }
}
