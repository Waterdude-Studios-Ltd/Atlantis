package de.waterdu.atlantis.trident.addon;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Tells if an addon has a client part, from the {@code client} value of its {@code addon.json}.
 */
public enum ClientPart {

    /**
     * The addon has no client part. This is the default.
     */
    NONE,

    /**
     * The addon has a client part, and a client without the addon can join.
     */
    OPTIONAL,

    /**
     * The addon has a client part, and a client must have the addon in a version that {@code client_versions} allows.
     */
    REQUIRED;

    private static final String ALLOWED = Arrays.stream(ClientPart.values())
            .map(ClientPart::value)
            .collect(Collectors.joining(", "));

    /**
     * Parses a {@code client} value.
     *
     * @param value the value, or {@code null} if {@code addon.json} does not set it
     * @return the client part, {@link #NONE} for {@code null}
     * @throws IllegalArgumentException if the value is not {@code none}, {@code optional} or {@code required}
     */
    public static ClientPart parse(@Nullable String value) {
        if (value == null) {
            return NONE;
        }

        for (var part : ClientPart.values()) {
            if (part.value().equals(value)) {
                return part;
            }
        }

        throw new IllegalArgumentException("Unknown client value '" + value + "', it must be one of " + ALLOWED + ".");
    }

    /**
     * Gives the text that {@code addon.json} uses for this client part.
     *
     * @return the value, such as {@code optional}
     */
    public String value() {
        return this.name().toLowerCase(Locale.ROOT);
    }
}
