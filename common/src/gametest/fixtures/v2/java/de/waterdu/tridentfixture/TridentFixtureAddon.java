package de.waterdu.tridentfixture;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.Addon;
import de.waterdu.atlantis.util.server.CommandRegistry;
import net.minecraft.commands.Commands;
import net.minecraft.world.InteractionResult;

/**
 * The fixture addon of the Trident GameTests, version 2. Only the body of {@link #version()} differs from
 * version 1. It registers one command and two listeners. The command returns {@link #version()}.
 */
@Addon
public final class TridentFixtureAddon {

    /**
     * The name of the command of the addon.
     */
    public static final String COMMAND = "tridentfixture";

    private TridentFixtureAddon() {}

    /**
     * Registers the command and the listeners.
     */
    @Addon.Setup
    static void setup() {
        CommandRegistry.register(dispatcher -> dispatcher.register(Commands.literal(COMMAND).executes(context -> TridentFixtureAddon.version())));
        Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> InteractionResult.PASS);
        Mods.modLoader().event(UEvent.LOG_IN).listen(payload -> InteractionResult.PASS);
    }

    /**
     * @return the version of the code that runs
     */
    public static int version() {
        return 2;
    }
}
