package de.waterdu.atlantis.util.placeholder;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.java.ReflectionUtils;
import de.waterdu.atlantis.util.placeholder.impl.FPAPI;
import de.waterdu.atlantis.util.placeholder.impl.NoProvider;
import de.waterdu.atlantis.util.placeholder.impl.PlaceholderProvider;
import de.waterdu.atlantis.util.text.Text;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Replaces placeholders in text through the selected {@link PlaceholderProvider}. If FPAPI is present, it is added as
 * a provider.
 */
@Bootstrapped
public final class AtlantisPlaceholderProxy {

    private static final AtomicReference<PlaceholderProvider> PROVIDER = new AtomicReference<>(NoProvider.INSTANCE);
    private static final List<PlaceholderProvider> PROVIDERS = new CopyOnWriteArrayList<>();
    private static final List<Registration<?>> REGISTRATIONS = new CopyOnWriteArrayList<>();

    static {
        if (ReflectionUtils.doesClassExist("com.envyful.papi.forge.ForgePlaceholderAPI")) {
            AtlantisPlaceholderProxy.PROVIDERS.add(new FPAPI());
        }
    }

    private AtlantisPlaceholderProxy() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Sets the first added provider as the current provider. If no provider was added, the current provider does not
     * change.
     */
    @Entrypoint
    @SuppressWarnings("unused")
    private static void bootstrap() {
        for (var provider : AtlantisPlaceholderProxy.PROVIDERS) {
            AtlantisPlaceholderProxy.setProvider(provider);
            break;
        }
    }

    /**
     * Sets the current provider back to {@link NoProvider} and removes all added providers.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        AtlantisPlaceholderProxy.PROVIDER.set(NoProvider.INSTANCE);
        AtlantisPlaceholderProxy.PROVIDERS.clear();
        AtlantisPlaceholderProxy.REGISTRATIONS.clear();
    }

    /**
     * Atlantis uses only the first provider. It selects the provider at bootstrap, so add providers before that. The
     * calling addon owns the provider, and its teardown removes the provider.
     *
     * @param provider the provider to add
     */
    public static void addPlaceholderProvider(PlaceholderProvider provider) {
        AtlantisPlaceholderProxy.PROVIDERS.add(provider);
        AddonContext.recordForCaller(() -> AtlantisPlaceholderProxy.removeProvider(provider));
    }

    /**
     * Removes the provider. If it is the current provider, the first remaining provider becomes the current
     * provider, or {@link NoProvider} if none remains.
     *
     * @param provider the provider to remove
     */
    private static void removeProvider(PlaceholderProvider provider) {
        AtlantisPlaceholderProxy.PROVIDERS.remove(provider);
        var next = AtlantisPlaceholderProxy.PROVIDERS.isEmpty() ? NoProvider.INSTANCE : AtlantisPlaceholderProxy.PROVIDERS.getFirst();
        if (AtlantisPlaceholderProxy.PROVIDER.compareAndSet(provider, next)) {
            AtlantisPlaceholderProxy.replayRegistrations(next);
        }
    }

    /**
     * Listeners of the placeholder provider event can replace the provider. The extensions that were registered before
     * are registered with the new provider too, so extensions that addons register in their setup methods, before the
     * provider is selected, are kept.
     *
     * @param provider the provider to select
     */
    public static void setProvider(PlaceholderProvider provider) {
        var selected = Mods.events().emitSetPlaceholderProvider(provider).provider();
        var previous = AtlantisPlaceholderProxy.PROVIDER.getAndSet(selected);
        AtlantisPlaceholderProxy.replayRegistrations(selected);

        var owner = AddonOwnership.ownerOfObject(selected);
        if (owner == null) {
            owner = AddonOwnership.callerAddon();
        }

        if (owner != null) {
            AddonContext.of(owner).record(() -> {
                if (AtlantisPlaceholderProxy.PROVIDER.compareAndSet(selected, previous)) {
                    AtlantisPlaceholderProxy.replayRegistrations(previous);
                }
            });
        }
    }

    /**
     * Registers each kept extension with the provider, if it is not registered with it yet.
     *
     * @param provider the provider
     */
    private static void replayRegistrations(PlaceholderProvider provider) {
        for (var registration : AtlantisPlaceholderProxy.REGISTRATIONS) {
            registration.registerWith(provider);
        }
    }

    /**
     * Registers the extension with the current provider, and keeps it, so that a provider that is selected later gets
     * it too. Without a placeholder mod, the extension is only kept.
     *
     * @param <T> the type of the context object
     * @param id the ID of the placeholder manager
     * @param name the name of the placeholder manager
     * @param extension the extension to register
     * @param type the class of the context object
     */
    public static <T> void register(String id, String name, AtlantisPlaceholderExtension<T> extension, Class<T> type) {
        var owner = AddonOwnership.callerAddon();
        if (owner == null && extension != null) {
            owner = AddonOwnership.ownerOfObject(extension);
        }

        if (owner == null) {
            var registration = new Registration<>(id, name, extension, type);
            AtlantisPlaceholderProxy.REGISTRATIONS.add(registration);
            registration.registerWith(AtlantisPlaceholderProxy.PROVIDER.get());
            return;
        }

        var bound = new AddonBoundExtension<>(extension);
        var registration = new Registration<>(id, name, bound, type);
        AtlantisPlaceholderProxy.REGISTRATIONS.add(registration);
        registration.registerWith(AtlantisPlaceholderProxy.PROVIDER.get());
        AddonContext.of(owner).record(() -> {
            bound.release();
            AtlantisPlaceholderProxy.REGISTRATIONS.remove(registration);
        });
    }

    /**
     * Replaces the placeholders in the text with the current provider. A {@link UUID} context is passed to
     * {@link #replace(UUID, Text)}, so that the provider resolves it to a player.
     *
     * @param <T> the type of the context object
     * @param context the context object that the placeholders read from
     * @param text the text that contains the placeholders
     * @return the text with the placeholders replaced
     */
    public static <T> Text replace(T context, Text text) {
        if (context instanceof UUID uuid) {
            return AtlantisPlaceholderProxy.replace(uuid, text);
        }
        return AtlantisPlaceholderProxy.PROVIDER.get().replace(context, text);
    }

    /**
     * Replaces the placeholders in the text for a player with the current provider.
     *
     * @param uuid the UUID of the player
     * @param text the text that contains the placeholders
     * @return the text with the placeholders replaced
     */
    public static Text replace(UUID uuid, Text text) {
        return AtlantisPlaceholderProxy.PROVIDER.get().replace(uuid, text);
    }

    /**
     * Holds one registered extension and the providers it is registered with.
     *
     * @param id the ID of the placeholder manager
     * @param name the name of the placeholder manager
     * @param extension the extension
     * @param type the class of the context object
     * @param registeredWith the providers that have the extension, compared by identity
     * @param <T> the type of the context object
     */
    private record Registration<T>(String id, String name, AtlantisPlaceholderExtension<T> extension, Class<T> type, Set<PlaceholderProvider> registeredWith) {

        /**
         * Creates a registration that no provider has yet.
         *
         * @param id the ID of the placeholder manager
         * @param name the name of the placeholder manager
         * @param extension the extension
         * @param type the class of the context object
         */
        private Registration(String id, String name, AtlantisPlaceholderExtension<T> extension, Class<T> type) {
            this(id, name, extension, type, Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>())));
        }

        /**
         * Registers the extension with the provider, if the provider does not have it yet.
         *
         * @param provider the provider
         */
        private void registerWith(PlaceholderProvider provider) {
            if (this.registeredWith.add(provider)) {
                provider.register(this.id, this.name, this.extension, this.type);
            }
        }
    }

    /**
     * Wraps the placeholder extension of an addon. Placeholder mods cannot remove extensions, so the teardown of the
     * addon releases the wrapped extension, and then the wrapper matches no placeholder.
     *
     * @param <T> the type of the context object
     */
    private static final class AddonBoundExtension<T> implements AtlantisPlaceholderExtension<T> {

        private final String name;
        private final int priority;
        private final List<String> description;
        private final List<String> examples;
        private final AtomicReference<AtlantisPlaceholderExtension<T>> delegate;

        /**
         * Creates the wrapper and copies the fixed values of the extension.
         *
         * @param delegate the extension of the addon
         */
        private AddonBoundExtension(AtlantisPlaceholderExtension<T> delegate) {
            this.name = delegate.name();
            this.priority = delegate.priority();
            this.description = List.copyOf(delegate.description());
            this.examples = List.copyOf(delegate.examples());
            this.delegate = new AtomicReference<>(delegate);
        }

        /**
         * Releases the wrapped extension.
         */
        private void release() {
            this.delegate.set(null);
        }

        /**
         * @return the name of the extension
         */
        @Override
        public String name() {
            return this.name;
        }

        /**
         * @return the priority of the extension
         */
        @Override
        public int priority() {
            return this.priority;
        }

        /**
         * @return the description of the extension
         */
        @Override
        public List<String> description() {
            return this.description;
        }

        /**
         * @return the examples of the extension
         */
        @Override
        public List<String> examples() {
            return this.examples;
        }

        /**
         * @param object the context object
         * @param placeholder the placeholder to check
         * @return {@code false} after teardown, or else the result of the wrapped extension
         */
        @Override
        public boolean matches(T object, String placeholder) {
            var current = this.delegate.get();
            return current != null && current.matches(object, placeholder);
        }

        /**
         * @param object the context object
         * @param placeholder the placeholder to check
         * @return {@code false} after teardown, or else the result of the wrapped extension
         */
        @Override
        public boolean matchesObject(Object object, String placeholder) {
            var current = this.delegate.get();
            return current != null && current.matchesObject(object, placeholder);
        }

        /**
         * @param object the context object
         * @param placeholder the placeholder to parse
         * @return an empty string after teardown, or else the result of the wrapped extension
         */
        @Override
        public String parse(T object, String placeholder) {
            var current = this.delegate.get();
            return current == null ? "" : current.parse(object, placeholder);
        }

        /**
         * @param object the context object
         * @param placeholder the placeholder to parse
         * @return {@code null} after teardown, or else the result of the wrapped extension
         */
        @Override
        public String parseObject(Object object, String placeholder) {
            var current = this.delegate.get();
            return current == null ? null : current.parseObject(object, placeholder);
        }
    }
}
