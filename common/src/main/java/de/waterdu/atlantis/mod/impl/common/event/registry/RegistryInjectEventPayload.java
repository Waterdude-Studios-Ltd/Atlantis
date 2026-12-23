package de.waterdu.atlantis.mod.impl.common.event.registry;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.mod.impl.common.event.EventPayload;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.config.Key;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.repository.KnownPack;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Holds the data of {@link UEvent#REGISTRY_INJECT}, which fires for each data-driven registry after it loads and
 * before it freezes. Listeners can add entries to the registry.
 */
public class RegistryInjectEventPayload implements EventPayload {

    private static final RegistrationInfo ATLANTIS_INFO = makeRegistrationInfoForMod(Atlantis.ID, Atlantis.VERSION);

    private final WritableRegistry<?> registry;
    private final RegistryOps.RegistryInfoLookup lookup;
    private final Set<ResourceKey<?>> registered = ConcurrentHashMap.newKeySet();
    private final Map<String, Throwable> failures = new ConcurrentHashMap<>();

    /**
     * Creates the payload for one registry and logs a debug message.
     *
     * @param registry the registry that listeners can add entries to
     * @param lookup the lookup for the other registries that are loading
     */
    public RegistryInjectEventPayload(WritableRegistry<?> registry, RegistryOps.RegistryInfoLookup lookup) {
        AtlantisLogger.debug("Injecting into registry {}", registry.key().location());
        this.registry = registry;
        this.lookup = lookup;
    }

    /**
     * Creates registration info with a stable lifecycle that marks entries as added by a mod.
     *
     * @param modId the ID of the mod that adds the entries
     * @param version the version of the mod
     * @return the registration info, with the known pack {@code atlantis:mod/<modId>}
     */
    public static RegistrationInfo makeRegistrationInfoForMod(String modId, String version) {
        return new RegistrationInfo(Optional.of(new KnownPack("atlantis", "mod/" + modId, version)), Lifecycle.stable());
    }

    /**
     * @return {@link UEvent#REGISTRY_INJECT}
     */
    @Override
    public Key<?> type() {
        return UEvent.REGISTRY_INJECT;
    }

    /**
     * Checks if this event is for the given registry.
     *
     * @param key the key of the registry to check
     * @return {@code true} if the registry of this event has that key
     */
    public boolean isForRegistry(ResourceKey<? extends Registry<?>> key) {
        return this.registry.key().equals(key);
    }

    /**
     * Gets the keys of the entries that listeners registered through this payload.
     *
     * @return an unmodifiable copy of the keys
     */
    public Set<ResourceKey<?>> registeredKeys() {
        return Set.copyOf(this.registered);
    }

    /**
     * Records that a listener of an addon threw, so that entries of the addon can be missing. The first failure of an
     * addon stays.
     *
     * @param addonId the ID of the addon
     * @param error what the listener threw
     */
    @ApiStatus.Internal
    public void recordFailure(String addonId, Throwable error) {
        this.failures.putIfAbsent(addonId, error);
    }

    /**
     * Gets the addons whose listeners threw.
     *
     * @return an immutable copy, with what the first listener of each addon threw, by addon ID
     */
    public Map<String, Throwable> failures() {
        return Map.copyOf(this.failures);
    }

    /**
     * Gets the name of the registry of this event.
     *
     * @return the location of its key, such as {@code minecraft:dimension}
     */
    public String registryName() {
        return this.registry.key().location().toString();
    }

    /**
     * Gets the keys of every entry that was registered in the registry of this event so far, also those of data packs.
     * An empty entry, as in {@link #contains}, does not count.
     *
     * @return an immutable copy of the keys
     */
    public Set<ResourceKey<?>> registryKeys() {
        return this.registry.registryKeySet().stream().filter(this::contains).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Gets the info of another registry that is loading.
     *
     * @param registry the key of the registry
     * @param <E> the type of the registry entries
     * @return the registry info, or {@code null} if the lookup does not know the registry
     */
    public <E> RegistryOps.@Nullable RegistryInfo<E> lookup(ResourceKey<? extends Registry<E>> registry) {
        return this.lookup.lookup(registry).orElse(null);
    }

    /**
     * Gets an entry of another registry through the lookup of the registry load. For a registry that is loading, the
     * lookup is the registration lookup of the registry, which creates an empty entry for a key that does not exist
     * and never returns empty. Such an entry must get a value before the registry freezes, or the freeze fails with
     * "Unbound values". To check if this registry has an entry, use {@link #contains} instead.
     *
     * @param registry the key of the registry
     * @param key the key of the entry
     * @param <E> the type of the registry entries
     * @return the holder of the entry, or {@code null} if the registry is not found
     */
    public <E> @Nullable Holder<E> get(ResourceKey<? extends Registry<E>> registry, ResourceKey<E> key) {
        var info = this.lookup(registry);
        return info == null ? null : info.getter().get(key).orElse(null);
    }

    /**
     * Checks if an entry was registered in the registry of this event. It does not create an entry. An empty entry,
     * which a lookup or a reference from another entry can create, does not count. The check uses the registration
     * info, because the registry binds the values of registered entries only when it freezes.
     *
     * @param key the key of the entry
     * @param <E> the type of the registry entries
     * @return {@code true} if an entry was registered with the key
     */
    @SuppressWarnings("unchecked")
    public <E> boolean contains(ResourceKey<E> key) {
        var registry = (WritableRegistry<E>) this.registry;
        return registry.registrationInfo(key).isPresent();
    }

    /**
     * Checks if the registry of this event holds an instance. A registry compares its values by identity, so an equal
     * instance does not count. Do not register one instance under two keys: newer NeoForge versions refuse it (21.1.265
     * throws, 21.1.100 does not), and otherwise the registry gives the last key and ID for both.
     *
     * @param value the instance
     * @param <E> the type of the registry entries
     * @return {@code true} if the instance is registered under any key
     */
    @SuppressWarnings("unchecked")
    public <E> boolean containsValue(E value) {
        var registry = (WritableRegistry<E>) this.registry;
        return registry.getResourceKey(value).isPresent();
    }

    /**
     * Registers a value in the registry of this event with the registration info of Atlantis.
     *
     * @param key the resource location of the entry, parsed with {@link ResourceLocation#parse}
     * @param value the value to register
     * @param <E> the type of the registry entries
     * @return the holder of the new entry
     */
    public <E> Holder<E> register(String key, E value) {
        return this.register(key, value, ATLANTIS_INFO);
    }

    /**
     * Registers a value in the registry of this event.
     *
     * @param key the resource location of the entry, parsed with {@link ResourceLocation#parse}
     * @param value the value to register
     * @param info the registration info of the entry
     * @param <E> the type of the registry entries
     * @return the holder of the new entry
     */
    @SuppressWarnings("unchecked")
    public <E> Holder<E> register(String key, E value, RegistrationInfo info) {
        return this.register((ResourceKey<E>) ResourceKey.create(this.registry.key(), ResourceLocation.parse(key)), value, info);
    }

    /**
     * Registers a value in the registry of this event with the registration info of Atlantis.
     *
     * @param key the key of the entry
     * @param value the value to register
     * @param <E> the type of the registry entries
     * @return the holder of the new entry
     */
    public <E> Holder<E> register(ResourceKey<E> key, E value) {
        return this.register(key, value, ATLANTIS_INFO);
    }

    /**
     * Registers a value in the registry of this event. The type of the value is not checked against the registry. The
     * key is added to {@link #registeredKeys()}. Do not register one instance under two keys, see
     * {@link #containsValue}.
     *
     * @param key the key of the entry
     * @param value the value to register
     * @param info the registration info of the entry
     * @param <E> the type of the registry entries
     * @return the holder of the new entry
     */
    @SuppressWarnings("unchecked")
    public <E> Holder<E> register(ResourceKey<E> key, E value, RegistrationInfo info) {
        var registry = (WritableRegistry<E>) this.registry;
        var holder = registry.register(key, value, info);
        this.registered.add(key);
        return holder;
    }

    /**
     * Gets the entry of the registry of this event if it exists. Otherwise it registers the value with the
     * registration info of Atlantis.
     *
     * @param key the key of the entry
     * @param value the value to register if the entry does not exist, or {@code null} to only use an existing entry
     * @param <E> the type of the registry entries
     * @return the holder of the existing or the new entry
     * @throws IllegalStateException if the entry does not exist and the value is {@code null}
     */
    @SuppressWarnings("unchecked")
    public <E> Holder<E> registerIfAbsent(ResourceKey<E> key, @Nullable E value) {
        var registry = (WritableRegistry<E>) this.registry;
        var existing = registry.getHolder(key);
        if (existing.isPresent() && this.contains(key)) {
            return existing.get();
        }

        if (value == null) {
            throw new IllegalStateException("Registry " + registry.key().location() + " has no entry " + key.location());
        }

        return this.register(key, value);
    }
}
