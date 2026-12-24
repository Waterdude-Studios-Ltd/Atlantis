package de.waterdu.atlantis.mod.impl.neoforge.modloader.event;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.object.ModObjectKey;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEventBus;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.TridentLogger;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Wraps a NeoForge {@link IEventBus}. Listeners that an addon adds through this wrapper stop on the teardown of the
 * addon. Listener objects are unregistered. NeoForge cannot remove lambda listeners, so a lambda listener is wrapped,
 * and the wrapper drops the lambda on teardown.
 */
public class NeoForgeEventBus extends UEventBus<IEventBus, Event> {

    public static final ModObjectKey TYPE = new ModObjectKey(Mods.NEOFORGE_ID, "event_bus");

    /**
     * Creates a wrapper for the event bus.
     *
     * @param bus the event bus to wrap
     */
    public NeoForgeEventBus(IEventBus bus) {
        super(TYPE, bus);
    }

    /**
     * Adds a listener to the NeoForge bus.
     *
     * @param clazz the class of the event
     * @param callback the callback to run when the bus posts the event
     * @param <E> the type of the event
     */
    @Override
    public <E extends Event> void listen(Class<E> clazz, Consumer<E> callback) {
        var owner = AddonOwnership.callerAddon();
        if (owner == null) {
            this.dereference().addListener(clazz, callback);
            return;
        }

        this.warnIfLate(owner, clazz.getName());
        var live = new AtomicReference<Consumer<E>>(callback);
        this.dereference().addListener(clazz, (E event) -> {
            var current = live.get();
            if (current != null) {
                current.accept(event);
            }
        });

        this.record(owner, () -> live.set(null));
    }

    /**
     * Posts the event on the NeoForge bus.
     *
     * @param event the event to post. It must be a NeoForge {@link Event}.
     * @return the event that the bus returns
     */
    @Override
    public Event post(Object event) {
        return this.dereference().post((Event) event);
    }

    /**
     * Registers the listener object on the NeoForge bus.
     *
     * @param listener the listener object
     */
    @Override
    public void register(Object listener) {
        this.dereference().register(listener);
        var owner = AddonOwnership.callerAddon();
        if (owner == null) {
            owner = NeoForgeEventBus.ownerOfListener(listener);
        }

        if (owner != null) {
            this.warnIfLate(owner, listener.toString());
            this.record(owner, () -> this.unregister(listener));
        }
    }

    /**
     * Records the undo action of a listener. A listener of the mod bus counts as content of the registries, because the
     * mod bus posts the events that register blocks, items and other entries. The addon then needs a restart for a reload or
     * unload, because these events do not come again.
     *
     * @param addonId the ID of the addon
     * @param undo the action that removes the listener
     */
    private void record(String addonId, Runnable undo) {
        var context = AddonContext.of(addonId);
        if (this.isModBus()) {
            context.recordContent(undo);
            AddonRegistries.markRestartRequired(addonId, "listens to the mod event bus of NeoForge");
        } else {
            context.record(undo);
        }
    }

    /**
     * @return {@code true} if this wraps the bus that NeoForge gave to the mod of Atlantis, which posts only during
     *     startup
     */
    private boolean isModBus() {
        return Mods.modLoader().modEventBus() == this;
    }

    /**
     * Logs a warning if an addon adds a listener to the mod bus after startup, because the mod bus posts its events
     * only during startup.
     *
     * @param addonId the ID of the addon
     * @param listener a description of the listener
     */
    private void warnIfLate(String addonId, String listener) {
        if (this.dereference() != NeoForge.EVENT_BUS && Mods.modLoader().server() != null) {
            TridentLogger.warn("Addon {} added the listener {} to the mod event bus after startup. The mod event bus does not post events after startup", addonId, listener);
        }
    }

    /**
     * @param listener a listener object, or a class with static listener methods
     * @return the ID of the addon that owns the listener, or {@code null} if no addon owns it
     */
    private static @Nullable String ownerOfListener(Object listener) {
        return listener instanceof Class<?> clazz ? AddonOwnership.ownerOf(clazz) : AddonOwnership.ownerOfObject(listener);
    }

    /**
     * Unregisters the listener object from the NeoForge bus.
     *
     * @param listener the listener object
     */
    @Override
    public void unregister(Object listener) {
        this.dereference().unregister(listener);
    }
}
