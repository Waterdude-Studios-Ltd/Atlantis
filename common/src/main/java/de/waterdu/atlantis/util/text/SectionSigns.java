package de.waterdu.atlantis.util.text;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;

/**
 * Hides the {@code §} of legacy codes from MiniMessage, which throws an exception for them. The stand-in is a Unicode
 * noncharacter, so no text and no font of a resource pack uses it.
 */
@ApiStatus.Internal
public final class SectionSigns {

    private static final char SIGN = '\u00A7';
    private static final char STAND_IN = '\uFDD0';
    private static final char REPLACEMENT = '\uFFFD';

    private SectionSigns() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Replaces each {@code §} with the stand-in. A stand-in that the text already holds becomes the Unicode replacement
     * character, so that it cannot turn into a {@code §}.
     *
     * @param text the text
     * @return the text for MiniMessage
     */
    public static String hide(String text) {
        return text.replace(STAND_IN, REPLACEMENT).replace(SIGN, STAND_IN);
    }

    /**
     * Puts back each {@code §} that {@link #hide(String)} replaced.
     *
     * @param text the text
     * @return the text with its {@code §}
     */
    public static String show(String text) {
        return text.replace(STAND_IN, SIGN);
    }
}
