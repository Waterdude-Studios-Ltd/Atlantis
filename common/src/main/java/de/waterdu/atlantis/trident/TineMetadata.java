package de.waterdu.atlantis.trident;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import de.waterdu.atlantis.util.java.version.Version;
import de.waterdu.atlantis.util.java.version.VersionRange;
import org.jspecify.annotations.Nullable;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Holds the contents of the {@code tine.json} of a Tine.
 *
 * @param id the ID of the Tine. It may only contain {@code [a-z0-9_.-]}, and must start with a letter, a digit or
 *     {@code _}, so that it cannot be {@code .} or {@code ..}.
 * @param version the version of the Tine
 * @param name the display name of the Tine, or the ID if it is not set
 * @param authors the authors of the Tine
 * @param issues the URL of the issue tracker, or {@code null}
 * @param updatesUrl the URL of the update file in NeoForge's format, from {@code updates_url}, or {@code null}
 * @param atlantis the range of Atlantis versions that the Tine supports, {@code *} if it is not set
 * @param order the load order of the Tine among Tines with no dependency between them
 * @param depends the version ranges of the Tines or loader mods that the Tine needs, by ID
 * @param mixins the names of the mixin configs of the Tine
 * @param reloadable {@code true} if the Tine allows Trident to reinitialize and reload it at runtime
 * @param reloadStrategy how Trident replaces the classes of the Tine on a reload
 * @param reloadReplaysLogins {@code true} if a reinitialize or reload replays the login event for each online
 *     player to the Tine. This is {@code true} if it is not set.
 */
public record TineMetadata(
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
        Boolean reloadReplaysLogins
) {

    public static final String FILE_NAME = "tine.json";

    private static final Gson GSON = new Gson();
    private static final Pattern ID = Pattern.compile("[a-z0-9_][a-z0-9_.-]*");

    /**
     * Checks if a text is a valid Tine ID: lowercase letters, digits, {@code _}, {@code .} and {@code -}, and not
     * starting with {@code .} or {@code -}.
     *
     * @param id the text
     * @return {@code true} if the text is a valid Tine ID
     */
    public static boolean isValidId(String id) {
        return ID.matcher(id).matches();
    }

    /**
     * Creates the metadata. It validates the ID, version and version ranges, and replaces missing values with
     * defaults.
     *
     * @param id the ID of the Tine
     * @param version the version of the Tine
     * @param name the display name of the Tine, or {@code null} to use the ID
     * @param authors the authors of the Tine, or {@code null} for none
     * @param issues the URL of the issue tracker, or {@code null}
     * @param updatesUrl the URL of the update file in NeoForge's format, or {@code null}
     * @param atlantis the range of Atlantis versions that the Tine supports, or {@code null} for {@code *}
     * @param order the load order of the Tine
     * @param depends the version ranges of the needed Tines or loader mods by ID, or {@code null} for none
     * @param mixins the names of the mixin configs of the Tine, or {@code null} for none
     * @param reloadable {@code true} if the Tine allows reinitialize and reload at runtime
     * @param reloadStrategy how Trident replaces the classes on a reload, or {@code null} for
     *     {@link ReloadStrategy#REDEFINE}
     * @param reloadReplaysLogins {@code true} if a reload replays the login event, or {@code null} for {@code true}
     * @throws IllegalArgumentException if the ID, the version, the update URL or a version range is not valid
     */
    public TineMetadata {
        if (id == null || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Invalid Tine ID '" + id + "', IDs may only contain [a-z0-9_.-]");
        }

        if (version == null || Version.parse(version) == null) {
            throw new IllegalArgumentException("Invalid version '" + version + "' for Tine " + id);
        }

        if (updatesUrl != null && !TineMetadata.isHttpUrl(updatesUrl)) {
            throw new IllegalArgumentException("Invalid updates_url '" + updatesUrl + "' for Tine " + id + ", it must be an http or https URL");
        }

        name = name == null ? id : name;
        authors = authors == null ? List.of() : List.copyOf(authors);
        atlantis = atlantis == null ? "*" : atlantis;
        depends = depends == null ? Map.of() : Map.copyOf(depends);
        mixins = mixins == null ? List.of() : List.copyOf(mixins);
        reloadStrategy = reloadStrategy == null ? ReloadStrategy.REDEFINE : reloadStrategy;
        reloadReplaysLogins = reloadReplaysLogins == null || reloadReplaysLogins;

        VersionRange.parse(atlantis);
        depends.values().forEach(VersionRange::parse);
    }

    /**
     * Parses the metadata from the JSON contents of a {@code tine.json}.
     *
     * @param json the JSON contents
     * @return the metadata
     * @throws IllegalArgumentException if the JSON is empty or the metadata is not valid
     */
    public static TineMetadata parse(String json) {
        TineMetadata metadata;
        try {
            metadata = GSON.fromJson(json, TineMetadata.class);
        } catch (RuntimeException e) {
            if (e.getCause() instanceof IllegalArgumentException cause) {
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
     * @return the parsed range of Atlantis versions that the Tine supports
     */
    public VersionRange atlantisRange() {
        return VersionRange.parse(this.atlantis);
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
     * Tells how Trident replaces the classes of a Tine on a reload.
     */
    public enum ReloadStrategy {

        /**
         * Redefines the loaded classes in place. This is the only strategy that works with mixins.
         */
        @SerializedName("redefine")
        REDEFINE,

        /**
         * Loads each generation in a new class loader and drops the old one. Only Tines without mixins can use it.
         */
        @SerializedName("discard")
        DISCARD
    }
}
