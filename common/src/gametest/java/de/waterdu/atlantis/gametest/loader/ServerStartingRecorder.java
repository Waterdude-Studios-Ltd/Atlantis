package de.waterdu.atlantis.gametest.loader;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionResult;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Records the server of each {@link UEvent#SERVER_STARTING} event, so that a game test can check it later.
 */
@Bootstrapped
public final class ServerStartingRecorder {

    private static final AtomicReference<MinecraftServer> SERVER = new AtomicReference<>();
    private static final AtomicInteger STARTS = new AtomicInteger();

    /**
     * Prevents instantiation.
     */
    private ServerStartingRecorder() {}

    /**
     * Subscribes to {@link UEvent#SERVER_STARTING}.
     */
    @Entrypoint
    static void listen() {
        Mods.modLoader().event(UEvent.SERVER_STARTING).listen(payload -> {
            SERVER.set(payload.server());
            STARTS.incrementAndGet();
            return InteractionResult.PASS;
        });
    }

    /**
     * @return the server of the last {@link UEvent#SERVER_STARTING} event, or {@code null} if it had none
     */
    static @Nullable MinecraftServer server() {
        return SERVER.get();
    }

    /**
     * @return how often {@link UEvent#SERVER_STARTING} fired
     */
    static int starts() {
        return STARTS.get();
    }
}
