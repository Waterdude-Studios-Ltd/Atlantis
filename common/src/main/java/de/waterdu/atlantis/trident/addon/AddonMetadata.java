package de.waterdu.atlantis.trident.addon;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.annotations.SerializedName;
import de.waterdu.atlantis.util.java.version.Version;
import de.waterdu.atlantis.util.java.version.VersionRange;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Type;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Holds the contents of the {@code addon.json} of an addon.
 *
 * @param id the ID of the addon. It may only contain {@code [a-z0-9_.-]}, and must start with a letter, a digit or
 *     {@code _}, so that it cannot be {@code .} or {@code ..}.
 * @param version the version of the addon
 * @param name the display name of the addon, or the ID if it is not set
 * @param authors the authors of the addon
 * @param issues the URL of the issue tracker, or {@code null}
 * @param updatesUrl the URL of the update file in NeoForge's format, from {@code updates_url}, or {@code null}
 * @param atlantis the range of Atlantis versions that the addon supports, {@code *} if it is not set
 * @param order the load order of the addon among addons with no dependency between them
 * @param depends the version ranges of the addons or loader mods that the addon needs, by ID
 * @param mixins the names of the mixin configs of the addon
 * @param reloadable {@code true} if the addon allows Trident to reinitialize and reload it at runtime
 * @param reloadStrategy how Trident replaces the classes of the addon on a reload
 * @param reloadReplaysLogins {@code true} if a reinitialize or reload replays the login event for each online
 *     player to the addon. This is {@code true} if it is not set.
 * @param client tells if the addon has a client part, {@link ClientPart#NONE} if it is not set
 * @param clientVersions the versions of the addon that a client may have, from {@code client_versions}. This is
 *     exactly the version of the addon if it is not set.
 */
public record AddonMetadata(
        String id,
        String version,
        String name,
        List<String> authors,
        @Nullable String issues,
        @SerializedName("updates_url") @Nullable String updatesUrl,
        String atlantis,
        int order,
        Map<String, String> depends,
        List<String> mixins,
        boolean reloadable,
        ReloadStrategy reloadStrategy,
        Boolean reloadReplaysLogins,
        ClientPart client,
        @SerializedName("client_versions") VersionRange clientVersions
) {

    public static final String FILE_NAME = "addon.json";

    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(ClientPart.class, (JsonDeserializer<ClientPart>) AddonMetadata::readClient)
            .registerTypeAdapter(VersionRange.class, (JsonDeserializer<VersionRange>) AddonMetadata::readClientVersions)
            .create();
    private static final Pattern ID = Pattern.compile("[a-z0-9_][a-z0-9_.-]*");

    /**
     * Checks if a text is a valid addon ID: lowercase letters, digits, {@code _}, {@code .} and {@code -}, and not
     * starting with {@code .} or {@code -}.
     *
     * @param id the text
     * @return {@code true} if the text is a valid addon ID
     */
    public static boolean isValidId(String id) {
        return ID.matcher(id).matches();
    }

    /**
     * Creates the metadata. It validates the ID, version and version ranges, and replaces missing values with
     * defaults.
     *
     * @param id the ID of the addon
     * @param version the version of the addon
     * @param name the display name of the addon, or {@code null} to use the ID
     * @param authors the authors of the addon, or {@code null} for none
     * @param issues the URL of the issue tracker, or {@code null}
     * @param updatesUrl the URL of the update file in NeoForge's format, or {@code null}
     * @param atlantis the range of Atlantis versions that the addon supports, or {@code null} for {@code *}
     * @param order the load order of the addon
     * @param depends the version ranges of the needed addons or loader mods by ID, or {@code null} for none
     * @param mixins the names of the mixin configs of the addon, or {@code null} for none
     * @param reloadable {@code true} if the addon allows reinitialize and reload at runtime
     * @param reloadStrategy how Trident replaces the classes on a reload, or {@code null} for
     *     {@link ReloadStrategy#REDEFINE}
     * @param reloadReplaysLogins {@code true} if a reload replays the login event, or {@code null} for {@code true}
     * @param client tells if the addon has a client part, or {@code null} for {@link ClientPart#NONE}
     * @param clientVersions the versions of the addon that a client may have, or {@code null} for exactly the version
     *     of the addon
     * @throws IllegalArgumentException if the ID, the version, the update URL or a version range is not valid
     */
    public AddonMetadata {
        if (id == null || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid addon ID '" + id + "', IDs may only contain [a-z0-9_.-]");
        }

        if (version == null || Version.parse(version) == null) {
            throw new IllegalArgumentException("Invalid version '" + version + "' for addon " + id);
        }

        if (updatesUrl != null && !AddonMetadata.isHttpUrl(updatesUrl)) {
            throw new IllegalArgumentException("Invalid updates_url '" + updatesUrl + "' for addon " + id + ", it must be an http or https URL");
        }

        name = name == null ? id : name;
        authors = authors == null ? List.of() : List.copyOf(authors);
        atlantis = atlantis == null ? "*" : atlantis;
        depends = depends == null ? Map.of() : Map.copyOf(depends);
        mixins = mixins == null ? List.of() : List.copyOf(mixins);
        reloadStrategy = reloadStrategy == null ? ReloadStrategy.REDEFINE : reloadStrategy;
        reloadReplaysLogins = reloadReplaysLogins == null || reloadReplaysLogins;
        client = client == null ? ClientPart.NONE : client;
        clientVersions = clientVersions == null ? VersionRange.parse(version) : clientVersions;

        VersionRange.parse(atlantis);
        depends.values().forEach(VersionRange::parse);
    }

    /**
     * Parses the metadata from the JSON contents of an {@code addon.json}.
     *
     * @param json the JSON contents
     * @return the metadata
     * @throws IllegalArgumentException if the JSON is empty or the metadata is not valid
     */
    public static AddonMetadata parse(String json) {
        AddonMetadata metadata;
        try {
            metadata = GSON.fromJson(json, AddonMetadata.class);
        } catch (RuntimeException e) {
            if (!(e instanceof IllegalArgumentException) && e.getCause() instanceof IllegalArgumentException cause) {
                throw cause;
            }

            throw e;
        }

        if (metadata == null) {
            throw new IllegalArgumentException(FILE_NAME + " is empty");
        }

        return metadata;
    }

    /**
     * @return the parsed range of Atlantis versions that the addon supports
     */
    public VersionRange atlantisRange() {
        return VersionRange.parse(this.atlantis);
    }

    /**
     * Reads the {@code client} value of {@code addon.json}.
     *
     * @param json the value
     * @param type the type to read, {@link ClientPart}
     * @param context the context of the read
     * @return the client part
     * @throws IllegalArgumentException if the value is not {@code none}, {@code optional} or {@code required}
     */
    private static ClientPart readClient(JsonElement json, Type type, JsonDeserializationContext context) {
        if (!AddonMetadata.isString(json)) {
            throw new IllegalArgumentException("Invalid client " + json + ", it must be one of none, optional, required.");
        }
        return ClientPart.parse(json.getAsString());
    }

    /**
     * Reads the {@code client_versions} value of {@code addon.json}. It is the only {@link VersionRange} in the
     * metadata.
     *
     * @param json the value
     * @param type the type to read, {@link VersionRange}
     * @param context the context of the read
     * @return the range
     * @throws IllegalArgumentException if the value is not a valid version range
     */
    private static VersionRange readClientVersions(JsonElement json, Type type, JsonDeserializationContext context) {
        if (!AddonMetadata.isString(json)) {
            throw new IllegalArgumentException("Invalid client_versions " + json + ", it must be a version range string such as \">=1.2.0 <2.0.0\".");
        }

        var text = json.getAsString();
        try {
            return VersionRange.parse(text);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid client_versions '" + text + "', it must be a version range such as \">=1.2.0 <2.0.0\".", e);
        }
    }

    /**
     * Checks if a JSON value is a string.
     *
     * @param json the value
     * @return {@code true} if the value is a string
     */
    private static boolean isString(JsonElement json) {
        return json.isJsonPrimitive() && json.getAsJsonPrimitive().isString();
    }

    /**
     * @param url the URL to check
     * @return {@code true} if the URL parses as an absolute URI with an {@code http} or {@code https} scheme and a
     *     host
     */
    private static boolean isHttpUrl(String url) {
        try {
            var uri = new URI(url);
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())) && uri.getHost() != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Tells how Trident replaces the classes of an addon on a reload.
     */
    public enum ReloadStrategy {

        /**
         * Redefines the loaded classes in place. This is the only strategy that works with mixins.
         */
        @SerializedName("redefine")
        REDEFINE,

        /**
         * Loads each generation in a new class loader and drops the old one. Only addons without mixins can use it.
         */
        @SerializedName("discard")
        DISCARD
    }
}
