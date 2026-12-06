package de.waterdu.atlantis.util.text.adventure;

import de.waterdu.atlantis.util.server.ServerUtils;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.permission.PermissionChecker;
import net.kyori.adventure.pointer.Pointers;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.util.TriState;

import java.util.Locale;

/**
 * Writes messages to the server console. The console has every permission. Content other than messages is ignored.
 */
final class ConsoleAudience implements Audience {

    static final ConsoleAudience INSTANCE = new ConsoleAudience();

    private static final Pointers POINTERS = Pointers.builder()
            .withStatic(Identity.NAME, "Server")
            .withStatic(Identity.LOCALE, Locale.US)
            .withStatic(PermissionChecker.POINTER, PermissionChecker.always(TriState.TRUE))
            .build();

    /**
     * Creates the console audience. Use {@link #INSTANCE}.
     */
    private ConsoleAudience() {
    }

    /**
     * Gets the pointers of the console: the name, locale and permission checker.
     *
     * @return the pointers
     */
    @Override
    public Pointers pointers() {
        return ConsoleAudience.POINTERS;
    }

    /**
     * Writes a message to the console. Does nothing if no server runs.
     *
     * @param message the message
     */
    @Override
    public void sendMessage(Component message) {
        var server = ServerUtils.server();
        if (server != null) {
            server.sendSystemMessage(Adventure.toNative(Adventure.render(message, Locale.US)));
        }
    }

    /**
     * Writes a message to the console. The chat type is ignored.
     *
     * @param message the message
     * @param boundChatType the chat type
     */
    @Override
    public void sendMessage(Component message, ChatType.Bound boundChatType) {
        this.sendMessage(message);
    }

    /**
     * Describes this audience.
     *
     * @return the name of this audience
     */
    @Override
    public String toString() {
        return "ConsoleAudience";
    }
}
