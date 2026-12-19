package de.waterdu.atlantis.util.server.command;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import de.waterdu.atlantis.util.text.Text;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.network.chat.Component;

/**
 * Stops a command and replies with a message, such as a lang message of the addon. Throw it from a handler of
 * {@link AddonCommand}, from a {@link CommandArgument} or from a handler of {@link AddonCommand#later}: the source gets
 * the message as it is, and the command gives {@code 0}. Thrown from a plain Brigadier handler, Minecraft shows the
 * message in red.
 *
 * <pre>{@code
 * var gym = GYM.get(context);
 * if (!gym.isOpen()) {
 *     throw CommandFailure.of(Strings.Gym.Closed.warning(Placeholders.GYM.with(gym.name())));
 * }
 * }</pre>
 */
public final class CommandFailure extends CommandSyntaxException {

    private static final SimpleCommandExceptionType TYPE = new SimpleCommandExceptionType(Component.literal("Command failed"));

    private final transient Object message;

    /**
     * Creates a failure. Use {@link #of(Object)}.
     *
     * @param message the message to send
     * @param component the message as a component, for Brigadier
     */
    private CommandFailure(Object message, Component component) {
        super(TYPE, component);
        this.message = message;
    }

    /**
     * Creates a failure with the message. Put text that the sender typed through {@link TextUtils#escape(String)}
     * before it goes into the message.
     *
     * @param message the message to send to the source: a {@link Text}, a {@link Component}, a {@link String} with
     *     formatting tags, or any value that {@link TextUtils#asText(Object)} accepts
     * @return the failure, to throw
     */
    public static CommandFailure of(Object message) {
        var component = message instanceof Component it ? it : TextUtils.asText(message).compile();
        return new CommandFailure(message, component);
    }

    /**
     * @return the message to send to the source, as it was given
     */
    public Object message() {
        return this.message;
    }

    /**
     * @return the message as {@link Text}. A {@link Component} message loses its styles.
     */
    public Text text() {
        return TextUtils.asText(this.message);
    }

    /**
     * @return this failure, without a stack trace, because it is an expected result and not an error
     */
    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
