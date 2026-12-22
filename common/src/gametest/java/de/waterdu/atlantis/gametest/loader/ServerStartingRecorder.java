package de.waterdu.atlantis.gametest.loader;

import de.waterdu.atlantis.gametest.AtlantisGameTests;
import de.waterdu.atlantis.gametest.level.StoredLevels;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Records the server of each {@link UEvent#SERVER_STARTING} event, so that a game test can check it later. It also stores a
 * persistent runtime level at the start, as an earlier run of the server left it, and records if the level is there before
 * the first tick.
 */
@Bootstrapped
public final class ServerStartingRecorder {

    private static final AtomicReference<MinecraftServer> SERVER = new AtomicReference<>();
    private static final AtomicInteger STARTS = new AtomicInteger();
    private static final AtomicReference<Boolean> LEVEL_AT_START = new AtomicReference<>();

    /**
     * The key of the level that is stored at the start.
     */
    static final ResourceKey<Level> STORED_LEVEL = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "stored_at_start"));

    /**
     * Prevents instantiation.
     */
    private ServerStartingRecorder() {}

    /**
     * Subscribes to {@link UEvent#SERVER_STARTING}, when the store is loaded and no stored level exists yet, and to
     * {@link UEvent#SERVER_STARTED}.
     */
    @Entrypoint
    static void listen() {
        Mods.modLoader().event(UEvent.SERVER_STARTING).listen(payload -> {
            SERVER.set(payload.server());
            STARTS.incrementAndGet();
            StoredLevels.put(STORED_LEVEL, AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR.toString(), null, false);
            return InteractionResult.PASS;
        });
        Mods.modLoader().event(UEvent.SERVER_STARTED).listen(payload -> {
            var server = payload.server();
            LEVEL_AT_START.set(server != null && server.getTickCount() == 0 && server.getLevel(STORED_LEVEL) != null);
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
     * @return {@code true} if the stored level existed when the server had started, before its first tick
     */
    static boolean hadTheStoredLevel() {
        return Boolean.TRUE.equals(LEVEL_AT_START.get());
    }

    /**
     * @return how often {@link UEvent#SERVER_STARTING} fired
     */
    static int starts() {
        return STARTS.get();
    }
}
