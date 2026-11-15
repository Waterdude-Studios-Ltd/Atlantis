package de.waterdu.tridentfixture;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.Tine;
import de.waterdu.atlantis.util.server.CommandRegistry;
import net.minecraft.commands.Commands;
import net.minecraft.world.InteractionResult;

/**
 * The fixture Tine of the Trident GameTests, version 3. It adds the method {@link #extra()}, which is a schema
 * change. It registers one command and two listeners. The command returns {@link #version()}.
 */
@Tine
public final class TridentFixtureTine {

    /**
     * The name of the command of the Tine.
     */
    public static final String COMMAND = "tridentfixture";

    private TridentFixtureTine() {}

    /**
     * Registers the command and the listeners.
     */
    @Tine.Barb
    static void barb() {
        CommandRegistry.register(dispatcher -> dispatcher.register(Commands.literal(COMMAND).executes(context -> TridentFixtureTine.version())));
        Mods.modLoader().event(UEvent.SERVER_TICK_POST).listen(payload -> InteractionResult.PASS);
        Mods.modLoader().event(UEvent.LOG_IN).listen(payload -> InteractionResult.PASS);
    }

    /**
     * @return the version of the code that runs
     */
    public static int version() {
        return 3;
    }

    /**
     * @return a value that only version 3 has
     */
    public static int extra() {
        return 3;
    }
}
