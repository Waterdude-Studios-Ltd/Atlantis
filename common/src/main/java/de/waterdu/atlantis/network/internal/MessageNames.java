package de.waterdu.atlantis.network.internal;

import de.waterdu.atlantis.util.java.ExceptionUtils;

/**
 * Gives the names of addon messages. It uses no class of Minecraft, because {@link AddonMessageValidator} uses it on
 * the processor path of an addon build, which has no Minecraft classes.
 */
final class MessageNames {

    /**
     * Prevents instantiation.
     */
    private MessageNames() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Converts a class name such as {@code PointsChanged} or {@code HTTPServerReady} to snake case, such as
     * {@code points_changed} or {@code http_server_ready}.
     *
     * @param name the class name
     * @return the name in snake case
     */
    static String snakeCase(String name) {
        var builder = new StringBuilder(name.length() + 4);
        for (var i = 0; i < name.length(); i++) {
            var c = name.charAt(i);
            if (Character.isUpperCase(c) && i > 0 && startsWord(name, i)) {
                builder.append('_');
            }

            builder.append(Character.toLowerCase(c));
        }

        return builder.toString();
    }

    /**
     * Checks a name with the rule of {@code ResourceLocation.isValidPath}.
     *
     * @param name the name part of a message ID
     * @return whether each character is {@code a-z}, {@code 0-9}, {@code _}, {@code -}, {@code .} or {@code /}
     */
    static boolean isValidPath(String name) {
        for (var i = 0; i < name.length(); i++) {
            var c = name.charAt(i);
            if (!(c == '_' || c == '-' || c == '/' || c == '.' || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) {
                return false;
            }
        }

        return true;
    }

    /**
     * @param name the class name
     * @param index the index of an uppercase character after the first character
     * @return whether the character starts a new word
     */
    private static boolean startsWord(String name, int index) {
        var previous = name.charAt(index - 1);
        if (!Character.isUpperCase(previous)) {
            return true;
        }
        return index + 1 < name.length() && Character.isLowerCase(name.charAt(index + 1));
    }
}
