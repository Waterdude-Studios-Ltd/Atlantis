package de.waterdu.atlantis.util.placeholder;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.trident.TineContext;
import de.waterdu.atlantis.trident.TineOwnership;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.java.ReflectionUtils;
import de.waterdu.atlantis.util.placeholder.impl.FPAPI;
import de.waterdu.atlantis.util.placeholder.impl.NoProvider;
import de.waterdu.atlantis.util.placeholder.impl.PlaceholderProvider;
import de.waterdu.atlantis.util.text.Text;

import java.util.List;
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

    static {
        if (ReflectionUtils.doesClassExist("com.envyful.papi.forge.ForgePlaceholderAPI")) {
            AtlantisPlaceholderProxy.addPlaceholderProvider(new FPAPI());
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
    }

    /**
     * Atlantis uses only the first provider. It selects the provider at bootstrap, so add providers before that.
     */
    public static void addPlaceholderProvider(PlaceholderProvider provider) {
        AtlantisPlaceholderProxy.PROVIDERS.add(provider);
        TineContext.recordForCaller(() -> AtlantisPlaceholderProxy.removeProvider(provider));
    }

    /**
     * Removes the provider. If it is the current provider, the first remaining provider becomes the current
     * provider, or {@link NoProvider} if none remains.
     *
     * @param provider the provider to remove
     */
    private static void removeProvider(PlaceholderProvider provider) {
        AtlantisPlaceholderProxy.PROVIDERS.remove(provider);
        if (AtlantisPlaceholderProxy.PROVIDER.get() == provider) {
            AtlantisPlaceholderProxy.PROVIDER.set(AtlantisPlaceholderProxy.PROVIDERS.isEmpty() ? NoProvider.INSTANCE : AtlantisPlaceholderProxy.PROVIDERS.getFirst());
        }
    }

    /**
     * Listeners of the placeholder provider event can replace the provider.
     * Extensions that are registered with the old provider are not moved.
     */
    public static void setProvider(PlaceholderProvider provider) {
        var selected = Mods.events().emitSetPlaceholderProvider(provider).provider();
        var previous = AtlantisPlaceholderProxy.PROVIDER.getAndSet(selected);
        TineOwnership.ownerOfObject(selected).or(TineOwnership::callerTine).ifPresent(owner -> TineContext.of(owner).record(() -> AtlantisPlaceholderProxy.PROVIDER.compareAndSet(selected, previous)));
    }

    /**
     * Registers the extension with the current provider. Without a placeholder mod, this does nothing.
     * Register extensions after bootstrap, because Atlantis selects the provider then.
     */
    public static <T> void register(String id, String name, AtlantisPlaceholderExtension<T> extension, Class<T> type) {
        var owner = extension == null ? TineOwnership.callerTine() : TineOwnership.callerTine().or(() -> TineOwnership.ownerOfObject(extension));
        if (owner.isEmpty()) {
            AtlantisPlaceholderProxy.PROVIDER.get().register(id, name, extension, type);
            return;
        }

        var bound = new TineBoundExtension<>(extension);
        AtlantisPlaceholderProxy.PROVIDER.get().register(id, name, bound, type);
        TineContext.of(owner.get()).record(bound::release);
    }

    /**
     * Replaces the placeholders in the text with the current provider.
     *
     * @param <T> the type of the context object
     * @param context the context object that the placeholders read from
     * @param text the text that contains the placeholders
     * @return the text with the placeholders replaced
     */
    public static <T> Text replace(T context, Text text) {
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
     * Wraps the placeholder extension of a Tine. Placeholder mods cannot remove extensions, so the teardown of the
     * Tine releases the wrapped extension, and then the wrapper matches no placeholder.
     *
     * @param <T> the type of the context object
     */
    private static final class TineBoundExtension<T> implements AtlantisPlaceholderExtension<T> {

        private final String name;
        private final int priority;
        private final List<String> description;
        private final List<String> examples;
        private final AtomicReference<AtlantisPlaceholderExtension<T>> delegate;

        /**
         * Creates the wrapper and copies the fixed values of the extension.
         *
         * @param delegate the extension of the Tine
         */
        private TineBoundExtension(AtlantisPlaceholderExtension<T> delegate) {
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
