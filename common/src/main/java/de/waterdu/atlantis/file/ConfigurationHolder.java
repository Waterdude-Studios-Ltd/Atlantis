package de.waterdu.atlantis.file;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.trident.AddonContext;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Caches the configuration instance of one configuration type. The configuration is fetched without a lock, so a
 * fetch that reads the config from storage can invalidate the holder without a deadlock.
 *
 * @param <C> the configuration type
 */
public class ConfigurationHolder<C extends Configuration> {

    private static final Map<Class<?>, ConfigurationHolder<?>> HOLDERS = new ConcurrentHashMap<>();

    private final Supplier<C> supplier;
    private final AtomicLong version = new AtomicLong();
    private volatile C value;

    /**
     * Creates a holder that gets the configuration from {@link AtlantisConfigProxy} on first use.
     *
     * @param modId the ID of the mod that owns the configuration
     * @param type the configuration class
     */
    private ConfigurationHolder(String modId, Class<C> type) {
        this.supplier = () -> AtlantisConfigProxy.of(modId).get(type);
    }

    /**
     * Removes all holders.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        HOLDERS.clear();
    }

    /**
     * @param type must be registered. See {@link AtlantisConfig#findOwnerMod(Class)}.
     */
    public static <C extends Configuration> ConfigurationHolder<C> of(Class<C> type) {
        return ConfigurationHolder.of(AtlantisConfig.findOwnerMod(type), type);
    }

    /**
     * There is one holder for each type.
     *
     * @param modId used only when the first holder for the type is created
     */
    @SuppressWarnings("unchecked")
    public static <C extends Configuration> ConfigurationHolder<C> of(String modId, Class<C> type) {
        var existing = (ConfigurationHolder<C>) HOLDERS.get(type);
        if (existing != null) {
            return existing;
        }

        var created = new ConfigurationHolder<>(modId, type);
        var kept = (ConfigurationHolder<C>) HOLDERS.putIfAbsent(type, created);
        if (kept != null) {
            return kept;
        }

        AddonContext.recordForOwnerOf(type, () -> HOLDERS.remove(type, created));
        return created;
    }

    /**
     * Clears the cached configuration of the holder for the type. The next {@link #get()} gets it again. Does nothing
     * if the type has no holder.
     *
     * @param type the configuration class
     */
    protected static void invalidateOf(Class<?> type) {
        var holder = HOLDERS.get(type);
        if (holder != null) {
            holder.invalidate();
        }
    }

    /**
     * Gets the cached configuration, or fetches it if none is cached. A fetch that an invalidation overtakes is
     * returned but not cached, so the next call fetches again.
     *
     * @return the configuration. Each read of the config from storage refreshes it.
     */
    public C get() {
        var cached = this.value;
        if (cached != null) {
            return cached;
        }

        var seen = this.version.get();
        var fetched = this.supplier.get();
        if (fetched != null && this.version.get() == seen) {
            this.value = fetched;
        }

        return fetched;
    }

    /**
     * Saves the cached configuration. See {@link Configuration#save()}.
     */
    public void save() {
        this.get().save();
    }

    /**
     * Clears the cached configuration. The next {@link #get()} gets it again.
     */
    public void invalidate() {
        this.version.incrementAndGet();
        this.value = null;
    }
}
