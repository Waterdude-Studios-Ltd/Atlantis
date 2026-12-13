package de.waterdu.atlantis.util.server;

import com.mojang.brigadier.CommandDispatcher;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.world.InteractionResult;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Registers commands whose names come from a config, and builds them again when the names change. Configs load after
 * the first build of the commands, so the first build uses the fallback names. When the server has started, and after
 * each read of a config that changes the names, the commands are built again on the live dispatcher with
 * {@link CommandRegistry#refresh}, and the players get the new command tree. The registration belongs to the calling
 * Tine, like {@link CommandRegistry#register}.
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
     * Gives the names of a command from its main name and its aliases: the trimmed main name first, then each distinct
     * alias that is not blank, trimmed.
     *
     * @param name the main name
     * @param aliases the other names
     * @return the names, without duplicates
     */
    public static List<String> names(String name, Collection<String> aliases) {
        var names = new ArrayList<String>();
        names.add(name.trim());

        for (var alias : aliases) {
            if (!alias.isBlank() && !names.contains(alias.trim())) {
                names.add(alias.trim());
            }
        }

        return names;
    }

    /**
     * Builds the commands again on the live dispatcher, on the server thread, and sends the new command tree to the
     * players. Call it after code changes the names without a read of the config, for example an editor page. Does
     * nothing if no server runs.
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
