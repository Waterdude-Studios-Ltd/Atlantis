package de.waterdu.atlantis.mod.wrapper.modloader.mod;

import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Holds the result of an update check for a mod.
 *
 * @param status the result of the check
 * @param target the version that the check found, or {@code null} if there is none
 * @param homepage the homepage from the update file, or {@code null} if there is none
 * @param changes the changelog of each version between the installed version and the target, oldest first
 */
public record VersionCheck(VersionStatus status, @Nullable String target, @Nullable String homepage, Map<String, String> changes) {

    public static final VersionCheck PENDING = new VersionCheck(VersionStatus.PENDING, null);
    public static final VersionCheck FAILED = new VersionCheck(VersionStatus.FAILED, null);
    public static final VersionCheck UNSUPPORTED = new VersionCheck(VersionStatus.UNSUPPORTED, null);
    public static final VersionCheck NO_URL = new VersionCheck(VersionStatus.NO_URL, null);

    /**
     * Creates the result with an unmodifiable copy of the changes that keeps their order.
     *
     * @param status the result of the check
     * @param target the version that the check found, or {@code null} if there is none
     * @param homepage the homepage from the update file, or {@code null} if there is none
     * @param changes the changelog of each version between the installed version and the target, or {@code null}
     *     for none
     */
    public VersionCheck {
        changes = changes == null || changes.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(changes));
    }

    /**
     * Creates the result with no homepage and no changes.
     *
     * @param status the result of the check
     * @param target the version that the check found, or {@code null} if there is none
     */
    public VersionCheck(VersionStatus status, @Nullable String target) {
        this(status, target, null, Map.of());
    }
}
