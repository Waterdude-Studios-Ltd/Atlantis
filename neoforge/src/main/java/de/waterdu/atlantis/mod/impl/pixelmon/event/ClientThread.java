package de.waterdu.atlantis.mod.impl.pixelmon.event;

import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.util.thread.BlockableEventLoop;
import net.neoforged.fml.LogicalSide;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.util.LogicalSidedProvider;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

/**
 * Finds out if code runs on the main thread of the client. In single player, the client and the server share one process.
 */
@ApiStatus.Internal
public final class ClientThread {

    private ClientThread() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Checks if the current thread is the main thread of the client.
     *
     * @return {@code true} on that thread, {@code false} on each other thread and always on a dedicated server
     */
    static boolean isCurrent() {
        return ClientThread.isCurrent(FMLEnvironment.dist.isClient(), () -> LogicalSidedProvider.WORKQUEUE.get(LogicalSide.CLIENT));
    }

    /**
     * Checks if the current thread runs the event loop of the client.
     *
     * @param client {@code true} if the process has a client
     * @param loop gives the event loop of the client. It is not asked if the process has no client.
     * @return {@code true} if the current thread runs the loop
     */
    public static boolean isCurrent(boolean client, Supplier<? extends @Nullable BlockableEventLoop<?>> loop) {
        if (!client) {
            return false;
        }

        var current = loop.get();
        return current != null && current.isSameThread();
    }
}
