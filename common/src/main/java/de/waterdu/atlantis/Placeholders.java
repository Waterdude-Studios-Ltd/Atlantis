package de.waterdu.atlantis;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.Placeholder;

/**
 * The placeholders of the texts of {@link Strings}. Each name is declared once here.
 */
public final class Placeholders {

    /**
     * The command that the player typed, with its slash, such as {@code /example}.
     */
    public static final Placeholder COMMAND = Placeholder.of("command");
    /**
     * A sub-command with its arguments, such as {@code leader add <gym> <player>}.
     */
    public static final Placeholder USAGE = Placeholder.of("usage");
    /**
     * The description of a sub-command.
     */
    public static final Placeholder DESCRIPTION = Placeholder.of("description");
    /**
     * The name of a mod or an addon.
     */
    public static final Placeholder MOD = Placeholder.of("mod");
    /**
     * A list of names of mods.
     */
    public static final Placeholder MODS = Placeholder.of("mods");
    /**
     * The version of a mod or an addon.
     */
    public static final Placeholder VERSION = Placeholder.of("version");
    /**
     * The authors of a mod or an addon.
     */
    public static final Placeholder AUTHORS = Placeholder.of("authors");
    /**
     * The answer that cancels a chat prompt, such as {@code cancel}.
     */
    public static final Placeholder CANCEL_WORD = Placeholder.of("cancel_word");
    /**
     * The name or the UUID of a player, as the sender typed it.
     */
    public static final Placeholder PLAYER = Placeholder.of("player");

    /**
     * The ID or the file name of an addon.
     */
    public static final Placeholder ADDON = Placeholder.of("addon");
    /**
     * Why something failed.
     */
    public static final Placeholder REASON = Placeholder.of("reason");
    /**
     * The name of a setting or a system property.
     */
    public static final Placeholder SETTING = Placeholder.of("setting");
    /**
     * A number of things.
     */
    public static final Placeholder COUNT = Placeholder.of("count");

    /**
     * A time that is left, such as {@code 1:40}.
     */
    public static final Placeholder TIME = Placeholder.of("time");

    private Placeholders() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }
}
