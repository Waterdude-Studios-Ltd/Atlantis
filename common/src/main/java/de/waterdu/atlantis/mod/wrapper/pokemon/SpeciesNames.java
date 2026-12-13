package de.waterdu.atlantis.mod.wrapper.pokemon;

import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.text.Normalizer;
import java.util.Locale;

/**
 * Compares the names of species as players type them. The lookups of both Pokémon mods give each name the same key,
 * so that every name that a mod shows or suggests finds its species.
 */
public final class SpeciesNames {

    private SpeciesNames() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gives the key of a species name: lower case, accents removed, {@code ♀} as {@code f} and {@code ♂} as {@code m},
     * and only letters and digits. {@code Mr. Mime}, {@code mr_mime} and {@code MrMime} give {@code mrmime};
     * {@code Ho-Oh} gives {@code hooh}; {@code Nidoran♀} gives {@code nidoranf}; {@code Farfetch'd} gives
     * {@code farfetchd}; {@code Flabébé} gives {@code flabebe}.
     *
     * @param name the name
     * @return the key, which is empty for a name without letters or digits
     */
    public static String key(String name) {
        var plain = Normalizer.normalize(name.replace("♀", "f").replace("♂", "m"), Normalizer.Form.NFD);
        var key = new StringBuilder(plain.length());
        for (var c : plain.toLowerCase(Locale.ROOT).toCharArray()) {
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9') {
                key.append(c);
            }
        }

        return key.toString();
    }

    /**
     * Checks if a typed name names a species with one of the names.
     *
     * @param typed the name as a player types it
     * @param names the names of the species, such as its ID and its display name
     * @return {@code true} if the key of the typed name is the key of one of the names
     */
    public static boolean matches(String typed, String... names) {
        var key = SpeciesNames.key(typed);
        if (key.isEmpty()) {
            return false;
        }

        for (var name : names) {
            if (name != null && key.equals(SpeciesNames.key(name))) {
                return true;
            }
        }

        return false;
    }
}
