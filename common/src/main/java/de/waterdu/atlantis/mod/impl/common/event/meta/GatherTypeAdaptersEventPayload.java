package de.waterdu.atlantis.mod.impl.common.event.meta;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.properties.stats.UEVs;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.config.Key;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gathers Gson type adapters from listeners.
 */
public class GatherTypeAdaptersEventPayload implements EventPayload {

    private final Map<Type, Object> typeAdapters = new ConcurrentHashMap<>();
    private final Map<Type, String> owners = new ConcurrentHashMap<>();

    /**
     * @return {@link UEvent#GATHER_TYPE_ADAPTERS}
     */
    @Override
    public Key<?> type() {
        return UEvent.GATHER_TYPE_ADAPTERS;
    }

    /**
     * @param adapterType the exact type that the adapter handles. Subtypes do not use the adapter.
     * @param adapter any object that {@link com.google.gson.GsonBuilder#registerTypeAdapter(Type, Object)} accepts
     */
    public void addTypeAdapter(Type adapterType, Object adapter) {
        this.typeAdapters.put(adapterType, adapter);

        var owner = AddonOwnership.callerAddon();
        if (owner == null) {
            this.owners.remove(adapterType);
        } else {
            this.owners.put(adapterType, owner);
        }
    }

    /**
     * {@link #addTypeAdapter(Type, Object)} for each pair of arguments.
     *
     * @param typeAdapterPairs a type, then its adapter, repeated. An odd count throws an
     *     {@link IllegalArgumentException}.
     */
    public void addTypeAdapters(Object... typeAdapterPairs) {
        if ((typeAdapterPairs.length & 1) == 1) {
            throw new IllegalArgumentException("Odd number of objects passed to paired varargs");
        }

        for (var i = 0; i < typeAdapterPairs.length; i += 2) {
            this.addTypeAdapter((Type) typeAdapterPairs[i], typeAdapterPairs[i + 1]);
        }
    }

    /**
     * Fires the event and puts the gathered adapters into {@code dest}.
     */
    public static void retrieve(Map<Type, Object> dest) {
        dest.putAll(Mods.modLoader().event(UEvent.GATHER_TYPE_ADAPTERS).emit(new GatherTypeAdaptersEventPayload()).typeAdapters);
    }

    /**
     * Fires the event, puts the gathered adapters into {@code dest}, and puts the addon that added each adapter into
     * {@code owners}. Adapters that no addon added have no owner.
     *
     * @param dest receives the adapters by type
     * @param owners receives the ID of the addon that added the adapter, by type
     */
    public static void retrieve(Map<Type, Object> dest, Map<Type, String> owners) {
        var payload = Mods.modLoader().event(UEvent.GATHER_TYPE_ADAPTERS).emit(new GatherTypeAdaptersEventPayload());
        dest.putAll(payload.typeAdapters);
        payload.typeAdapters.keySet().forEach(owners::remove);
        owners.putAll(payload.owners);
    }

    /**
     * Fires the event only to the listeners of the addon, for example after a reinitialize, and puts the gathered
     * adapters into {@code dest} and the owner of each adapter into {@code owners}.
     *
     * @param addonId the ID of the addon
     * @param dest receives the adapters by type
     * @param owners receives the ID of the addon that added the adapter, by type
     */
    public static void retrieveFor(String addonId, Map<Type, Object> dest, Map<Type, String> owners) {
        var payload = AddonOwnership.runAs(addonId, () -> ListenerEvent.of(UEvent.GATHER_TYPE_ADAPTERS).emitTo(addonId, new GatherTypeAdaptersEventPayload()));
        dest.putAll(payload.typeAdapters);
        payload.typeAdapters.keySet().forEach(owners::remove);
        owners.putAll(payload.owners);
    }
}
