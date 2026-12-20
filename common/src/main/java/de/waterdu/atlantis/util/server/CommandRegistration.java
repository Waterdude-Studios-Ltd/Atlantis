package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.world.InteractionResult;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Registers commands whose names come from a config, and builds them again when the names change. Configs load after
 * the first build of the commands, so the first build uses the fallback names. When the server has started, and after
 * each read of a config that changes the names, the commands are built again with {@link CommandRegistry#refresh}: on
 * the live dispatcher, or on Arclight on the source dispatcher of its command map. The players get the new command
 * tree. The registration belongs to the calling addon, like {@link CommandRegistry#register}.
 */
public final class CommandRegistration {

    private final Supplier<?> names;
    private final Consumer<CommandDispatcher<CommandSourceStack>> delegate;
    private final Consumer<CommandDispatcher<CommandSourceStack>> registrant;
    private volatile @Nullable Object built;
    private volatile boolean started;

    /**
     * Creates a registration. Use {@link #register(Supplier, Consumer)}.
     *
     * @param names gives the names of the commands
     * @param delegate adds the commands to a dispatcher
     */
    private CommandRegistration(Supplier<?> names, Consumer<CommandDispatcher<CommandSourceStack>> delegate) {
        this.names = names;
        this.delegate = delegate;
        this.registrant = this::run;
    }

    /**
     * Registers the commands with {@link CommandRegistry#register}. After the server has started, and after each read
     * of a config, the names are compared with the names of the last build. If they changed, the commands are built
     * again.
     *
     * @param names gives the names of the commands, or any value that changes when the commands must be built again.
     *     It is compared with {@link Object#equals}. It runs on the thread of the read of the config, so it must only
     *     read values in memory, for example with {@code CONFIG.orElse}.
     * @param registrant adds the commands to a dispatcher. It can run more than once.
     * @return the registration, for {@link #refresh()}
     */
    public static CommandRegistration register(Supplier<?> names, Consumer<CommandDispatcher<CommandSourceStack>> registrant) {
        var registration = new CommandRegistration(names, registrant);
        CommandRegistry.register(registration.registrant);
        Mods.modLoader().event(UEvent.SERVER_STARTED).listen(payload -> {
            registration.started = true;
            CommandRegistry.refresh(registration.registrant);
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.READ_CONFIG).listen(payload -> {
            if (registration.started && registration.isStale()) {
                registration.refresh();
            }

            return InteractionResult.PASS;
        });
        return registration;
    }

    /**
     * Gives the names of a command from its main name and its aliases: the main name first, then each distinct alias
     * that is not blank. Each name is trimmed and in lower case, because Brigadier literals are case-sensitive and
     * players type commands in lower case.
     *
     * @param name the main name
     * @param aliases the other names
     * @return the names, without duplicates
     */
    public static List<String> names(String name, Collection<String> aliases) {
        var names = new ArrayList<String>();
        names.add(name.trim().toLowerCase(Locale.ROOT));

        for (var alias : aliases) {
            var lower = alias.trim().toLowerCase(Locale.ROOT);
            if (!lower.isEmpty() && !names.contains(lower)) {
                names.add(lower);
            }
        }

        return names;
    }

    /**
     * Gives the names that no other command has in the dispatcher, and logs a warning for each other name. Brigadier
     * merges a command into another command with the same name and replaces its action, and a teardown or a refresh
     * removes only the added nodes, so the other command would stay broken. Call it just before the command adds its
     * names: a refresh removes the nodes of the command first, so its own names are free. A node that the running
     * registrant added in an earlier build, which a hybrid server can copy into a new dispatcher, is not another
     * command.
     *
     * <pre>{@code
     * for (var name : CommandRegistration.free(dispatcher, CommandRegistration.names(this.name(), this.aliases()), owner)) {
     *     dispatcher.register(Commands.literal(name).executes(...));
     * }
     * }</pre>
     *
     * @param dispatcher the dispatcher that the command adds its names to
     * @param names the names from {@link #names(String, Collection)}, the main name first
     * @param owner the ID of the addon or the mod of the command, for the warning, or {@code null} if unknown
     * @return the names that are not empty and that no command in the dispatcher has, in order
     */
    public static List<String> free(CommandDispatcher<CommandSourceStack> dispatcher, List<String> names, @Nullable String owner) {
        var free = new ArrayList<String>();
        var taken = new ArrayList<String>();
        for (var name : names) {
            if (name.isEmpty()) {
                continue;
            }

            var node = dispatcher.getRoot().getChild(name);
            if (node == null || CommandRegistry.isOwnNode(node)) {
                free.add(name);
            } else {
                taken.add(name);
            }
        }

        if (!taken.isEmpty()) {
            CommandRegistration.warnTaken(names, free, taken, owner);
        }

        return free;
    }

    /**
     * Logs which names of a command another command has, and how players can still use the command.
     *
     * @param names all names of the command, the main name first
     * @param free the names that the command gets
     * @param taken the names that another command has
     * @param owner the ID of the addon or the mod of the command, or {@code null}
     */
    private static void warnTaken(List<String> names, List<String> free, List<String> taken, @Nullable String owner) {
        var command = (owner == null ? "The command /" : owner + "'s command /") + names.getFirst();
        var list = "/" + String.join(", /", taken);
        if (!taken.contains(names.getFirst())) {
            AtlantisLogger.warn("{} does not use the alias {}, because another command already has that name. Choose another alias.", command, list);
            return;
        }

        var reachable = free.isEmpty() ? "Players cannot use it at all." : "Players can use it only through /" + String.join(", /", free) + ".";
        AtlantisLogger.warn("{} does not use the name {}, because another command already has that name. {} Choose another name.", command, list, reachable);
    }

    /**
     * Builds the commands again with {@link CommandRegistry#refresh}, on the server thread, and sends the new command
     * tree to the players. Call it after code changes the names without a read of the config, for example an editor
     * page. Does nothing if no server runs.
     */
    public void refresh() {
        var server = ServerUtils.server();
        if (server == null) {
            return;
        }

        server.execute(() -> CommandRegistry.refresh(this.registrant));
    }

    /**
     * @return {@code true} if the names differ from the names of the last build
     */
    public boolean isStale() {
        return !Objects.equals(this.names.get(), this.built);
    }

    /**
     * Records the names, then runs the registrant.
     *
     * @param dispatcher the dispatcher to add the commands to
     */
    private void run(CommandDispatcher<CommandSourceStack> dispatcher) {
        this.built = this.names.get();
        this.delegate.accept(dispatcher);
    }
}
