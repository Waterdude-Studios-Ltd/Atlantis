package de.waterdu.atlantis.mod;

import com.google.common.annotations.VisibleForTesting;
import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.AtlantisLogger;
import de.waterdu.atlantis.client.AtlantisClient;
import de.waterdu.atlantis.client.ClientDelegate;
import de.waterdu.atlantis.mod.impl.common.event.meta.RegisterModExtensionsEventPayload;
import de.waterdu.atlantis.mod.impl.impactor.ImpactorProxy;
import de.waterdu.atlantis.mod.impl.vault.VaultProxy;
import de.waterdu.atlantis.mod.proxy.ModProxy;
import de.waterdu.atlantis.mod.proxy.delegate.EconomyDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Entrypoint;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Registers the mod extensions, activates the ones that are present, and gives access to their proxies and delegates.
 * Bootstraps at priority FIRST, before the other entrypoints.
 */
@Bootstrapped(Bootstrapped.Priority.FIRST)
public final class Mods {

    private static final Map<ModExtension.Priority, Map<String, ModExtension>> EXTENSIONS = new EnumMap<>(ModExtension.Priority.class) {{
        for (var priority : ModExtension.Priority.values()) {
            this.put(priority, new LinkedHashMap<>());
        }
    }};

    private static final ModExtension.Loader ACTIVE_LOADER;
    static {
        ModExtension.Loader loader;
        try {
            Class.forName("net.neoforged.neoforge.common.NeoForge", false, Mods.class.getClassLoader());
            loader = ModExtension.Loader.NEOFORGE;
        } catch (ClassNotFoundException e) {
            loader = ModExtension.Loader.FABRIC;
        }

        ACTIVE_LOADER = loader;
    }

    private static final String NO_CLIENT = "Mods.client() is only available on a client after Atlantis' client setup.";
    private static volatile @Nullable ClientDelegate client;

    private static final Map<String, ModExtension> ACTIVE = new HashMap<>();
    private static final Map<Class<? extends ModProxy>, ModExtension> ACTIVE_BY_DELEGATE = new HashMap<>();

    public static final String NEOFORGE_ID = "neoforge";
    public static final String FABRIC_ID = "fabric";

    public static final ModExtension NONE = ModExtension.builder()
            .modId(Atlantis.ID)
            .proxy(ModExtension.Loader.ALL, () -> new ModProxy() {})
            .mainClass("de.waterdu.atlantis.Atlantis")
            .language(ModExtension.Language.JAVA)
            .priority(ModExtension.Priority.LOWEST)
            .build();

    public static final ModExtension NEOFORGE = ModExtension.builder()
            .modId(NEOFORGE_ID)
            .mainClass("net.neoforged.neoforge.common.NeoForge")
            .reflectiveMethodProxy(
                    ModExtension.Loader.NEOFORGE,
                    "de.waterdu.atlantis.AtlantisNeoForge",
                    "proxy",
                    "instance"
            )
            .delegates(ModLoaderDelegate.class)
            .modLoader()
            .language(ModExtension.Language.JAVA)
            .priority(ModExtension.Priority.HIGHEST)
            .build();

    public static final ModExtension FABRIC = ModExtension.builder()
            .modId(FABRIC_ID)
            .mainClass("net.fabricmc.loader.api.FabricLoader")
            .reflectiveMethodProxy(
                    ModExtension.Loader.FABRIC,
                    "de.waterdu.atlantis.AtlantisFabric",
                    "proxy",
                    "instance"
            )
            .delegates(ModLoaderDelegate.class)
            .modLoader()
            .language(ModExtension.Language.JAVA)
            .priority(ModExtension.Priority.HIGHEST)
            .build();

    public static final ModExtension PIXELMON = ModExtension.builder()
            .modId("pixelmon")
            .mainClass("com.pixelmonmod.pixelmon.Pixelmon")
            .reflectiveConstructorProxy(ModExtension.Loader.NEOFORGE, "de.waterdu.atlantis.mod.impl.pixelmon.PixelmonProxy")
            .delegates(PokemonDelegate.class, EconomyDelegate.class)
            .language(ModExtension.Language.JAVA)
            .priority(ModExtension.Priority.HIGH)
            .build();

    public static final ModExtension COBBLEMON = ModExtension.builder()
            .modId("cobblemon")
            .mainClass("com.cobblemon.mod.common.Cobblemon")
            .reflectiveConstructorProxy(ModExtension.Loader.NEOFORGE_AND_FABRIC, "de.waterdu.atlantis.mod.impl.cobblemon.CobblemonProxy")
            .delegates(PokemonDelegate.class)
            .language(ModExtension.Language.KOTLIN)
            .priority(ModExtension.Priority.HIGH)
            .build();

    public static final ModExtension IMPACTOR = ModExtension.builder()
            .modId("impactor")
            .mainClass("net.impactdev.impactor.api.Impactor")
            .proxy(ModExtension.Loader.NEOFORGE_AND_FABRIC, ImpactorProxy::new)
            .delegates(EconomyDelegate.class)
            .language(ModExtension.Language.JAVA)
            .priority(ModExtension.Priority.LOW)
            .build();

    public static final ModExtension VAULT = ModExtension.builder()
            .modId("vault")
            .proxy(ModExtension.Loader.SPIGOT, VaultProxy::new)
            .delegates(EconomyDelegate.class)
            .plugin()
            .language(ModExtension.Language.JAVA)
            .priority(ModExtension.Priority.LOW)
            .build();

    private static final List<ModExtension> BUILT_IN = List.of(NONE, NEOFORGE, FABRIC, PIXELMON, COBBLEMON, IMPACTOR, VAULT);

    private Mods() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Activates the extensions without the checks of {@link #bootstrap()}. An existing delegate is not replaced.
     *
     * @param extensions the extensions to activate
     */
    @VisibleForTesting
    public static void activateForTesting(ModExtension... extensions) {
        for (var extension : extensions) {
            ACTIVE.put(extension.modId(), extension);

            for (var delegate : extension.delegateProxies()) {
                ACTIVE_BY_DELEGATE.putIfAbsent(delegate, extension);
            }
        }
    }

    /**
     * Deactivates all extensions, removes the client delegate, removes all registered extensions, and registers the
     * built-in extensions again.
     */
    @VisibleForTesting
    public static void resetForTesting() {
        client = null;
        ACTIVE.clear();
        ACTIVE_BY_DELEGATE.clear();
        EXTENSIONS.values().forEach(Map::clear);
        BUILT_IN.forEach(Mods::registerExtension);
    }

    /**
     * Activates the mod loader extension first, so that the loader is available. Then it emits
     * REGISTER_MOD_EXTENSIONS so that listeners can add extensions of any priority, including
     * {@link ModExtension.Priority#HIGHEST}. Then it activates each other present extension, from the highest priority
     * to the lowest, and calls {@link ModProxy#setup()} on the ones that are not mod loaders. When two extensions give
     * the same delegate, the one with the higher priority keeps it. Within a priority, the one that was registered
     * first keeps it, so Pixelmon wins over Cobblemon. More than one Pokémon mod is logged as an error, because it is
     * not supported.
     */
    @Entrypoint
    @SuppressWarnings("unused")
    private static void bootstrap() {
        for (var priority : ModExtension.Priority.values()) {
            for (var extension : EXTENSIONS.get(priority).values()) {
                if (extension.modLoader() && Mods.isActive(extension)) {
                    Mods.activate(extension);
                }
            }
        }

        Mods.modLoader().event(UEvent.REGISTER_MOD_EXTENSIONS).emit(new RegisterModExtensionsEventPayload()).applyExtensions(EXTENSIONS);

        for (var priority : ModExtension.Priority.values()) {
            for (var extension : EXTENSIONS.get(priority).values()) {
                if (ACTIVE.get(extension.modId()) != extension && Mods.isActive(extension)) {
                    Mods.activate(extension);
                }
            }
        }
    }

    /**
     * Activates the extension and gives it each delegate that no other active extension gives. Calls
     * {@link ModProxy#setup()} if the extension is not a mod loader. If the proxy cannot be created or set up, for
     * example because the version of the mod does not match, the error is logged and the extension is deactivated, so
     * that an extension with a lower priority can give its delegates.
     *
     * @param extension the extension to activate
     */
    private static void activate(ModExtension extension) {
        ACTIVE.put(extension.modId(), extension);
        var taken = new ArrayList<Class<? extends ModProxy>>();
        for (var delegate : extension.delegateProxies()) {
            if (ACTIVE_BY_DELEGATE.containsKey(delegate)) {
                if (delegate == PokemonDelegate.class) {
                    AtlantisLogger.error("Both {} and {} are installed. Using more than one Pokémon mod is not supported. Using {}", ACTIVE_BY_DELEGATE.get(delegate).modId(), extension.modId(), ACTIVE_BY_DELEGATE.get(delegate).modId());
                } else {
                    AtlantisLogger.warn("Duplicate delegate proxy {} used by mod {}, ignoring", delegate.getName(), extension.modId());
                }
            } else {
                ACTIVE_BY_DELEGATE.put(delegate, extension);
                taken.add(delegate);
            }
        }

        if (!extension.modLoader()) {
            try {
                extension.proxy(ACTIVE_LOADER).setup();
            } catch (RuntimeException | LinkageError e) {
                AtlantisLogger.error("Failed to set up the integration with {}, so it is turned off: {}", extension.modId(), e.toString());
                AtlantisLogger.debugBuilder().withThrowable(e).log();
                ACTIVE.remove(extension.modId(), extension);

                for (var delegate : taken) {
                    ACTIVE_BY_DELEGATE.remove(delegate, extension);
                }
            }
        }
    }

    /**
     * Checks if the extension must activate. It must support the active loader and its main class must exist. It must
     * also be a mod loader, a loaded mod or a loaded plugin.
     *
     * @param extension the extension to check
     * @return {@code true} if the extension must activate
     */
    private static boolean isActive(ModExtension extension) {
        if (!extension.supports(ACTIVE_LOADER) || !extension.mainClassPresent()) {
            return false;
        }
        return extension.modLoader() || Mods.modLoader().isModLoaded(extension.modId()) || extension.isPluginAndLoaded();
    }

    /**
     * Registration has no effect after {@code Mods} bootstraps. {@link ModExtension.Builder#build()} already registers the
     * extension.
     */
    public static void registerExtensions(ModExtension... extensions) {
        for (var extension : extensions) {
            registerExtension(extension);
        }
    }

    /**
     * Registration has no effect after {@code Mods} bootstraps. {@link ModExtension.Builder#build()} already registers the
     * extension.
     */
    public static void registerExtension(ModExtension extension) {
        EXTENSIONS.get(extension.priority()).put(extension.modId(), extension);
    }

    /**
     * Checks for an active extension, not for the mod itself. Use {@link ModLoaderDelegate#isModLoaded} for any mod.
     */
    public static boolean isPresent(String modId) {
        return ACTIVE.containsKey(modId);
    }

    /**
     * Checks if an active extension gives the delegate.
     *
     * @param delegate the delegate interface
     * @return {@code true} if an active extension gives the delegate
     */
    public static boolean isDelegatePresent(Class<? extends ModProxy> delegate) {
        return ACTIVE_BY_DELEGATE.containsKey(delegate);
    }

    /**
     * Applies the mapper to the proxy that gives the delegate. If no active extension gives it, gets the value from
     * {@code ifNotPresent}.
     *
     * @param delegate the delegate interface
     * @param ifNotPresent gives the value when the delegate is not present
     * @param mapper maps the proxy to the value
     * @param <T> the type of the value
     * @param <D> the type of the delegate
     * @return the mapped value, or the value from {@code ifNotPresent}
     */
    public static <T, D extends ModProxy> T mapDelegate(Class<D> delegate, Supplier<T> ifNotPresent, Function<D, T> mapper) {
        var extension = ACTIVE_BY_DELEGATE.get(delegate);
        if (extension == null) {
            return ifNotPresent.get();
        }
        return mapper.apply(extension.proxy(ACTIVE_LOADER));
    }

    /**
     * @return the mod's active extension, or {@link #NONE} if it has none
     */
    public static ModExtension active(String modId) {
        return ACTIVE.getOrDefault(modId, NONE);
    }

    /**
     * Runs the action for each active extension.
     *
     * @param forEach the action to run
     */
    public static void forEach(Consumer<ModExtension> forEach) {
        for (var extension : ACTIVE.values()) {
            forEach.accept(extension);
        }
    }

    /**
     * Runs the action for the proxy of each active extension, for the active loader.
     *
     * @param forEach the action to run
     */
    public static void forEachProxy(Consumer<ModProxy> forEach) {
        forEach(extension -> forEach.accept(extension.proxy(ACTIVE_LOADER)));
    }

    /**
     * @return the proxy of the mod's active extension. If the mod has no active extension, this is a {@link ModProxy}
     *     that does nothing, and the cast to {@code P} fails.
     */
    public static <P extends ModProxy> P proxy(String modId) {
        return active(modId).proxy(ACTIVE_LOADER);
    }

    /**
     * Throws {@link IllegalStateException} if no active extension provides the delegate. Use
     * {@link #isDelegatePresent} to check first.
     */
    public static <P extends ModProxy> P proxy(Class<P> delegate) {
        var extension = ACTIVE_BY_DELEGATE.get(delegate);
        if (extension == null) {
            throw new IllegalStateException("Delegate proxy extension not found");
        }
        return extension.proxy(ACTIVE_LOADER);
    }

    /**
     * Runs the scope with the proxy of the mod's active extension. If the mod has no active extension, the proxy is a
     * {@link ModProxy} that does nothing.
     *
     * @param modId the mod ID
     * @param scope receives the proxy
     * @param <P> the type of the proxy
     */
    public static <P extends ModProxy> void proxyScope(String modId, Consumer<P> scope) {
        scope.accept(active(modId).proxy(ACTIVE_LOADER));
    }

    /**
     * Runs the scope with the proxy that gives the delegate.
     *
     * @param delegate the delegate interface
     * @param scope receives the proxy
     * @param <P> the type of the delegate
     * @throws IllegalStateException if no active extension gives the delegate
     */
    public static <P extends ModProxy> void proxyScope(Class<P> delegate, Consumer<P> scope) {
        scope.accept(proxy(delegate));
    }

    /**
     * Gets the delegate of the active mod loader.
     *
     * @param <P> the type of the delegate
     * @return the mod loader delegate
     */
    @SuppressWarnings("unchecked")
    public static <P extends ModLoaderDelegate> P modLoader() {
        return (P) proxy(ModLoaderDelegate.class);
    }

    /**
     * Runs the scope with the delegate of the active mod loader.
     *
     * @param scope receives the mod loader delegate
     * @param <P> the type of the delegate
     */
    @SuppressWarnings("unchecked")
    public static <P extends ModLoaderDelegate> void modLoaderScope(Consumer<P> scope) {
        proxyScope(ModLoaderDelegate.class, (Consumer<ModLoaderDelegate>) scope);
    }

    /**
     * Throws {@link IllegalStateException} if no supported Pokémon mod is present.
     */
    @SuppressWarnings("unchecked")
    public static <P extends PokemonDelegate> P pokemon() {
        return (P) proxy(PokemonDelegate.class);
    }

    /**
     * Runs the scope with the delegate of the active Pokémon mod.
     *
     * @param scope receives the Pokémon delegate
     * @param <P> the type of the delegate
     * @throws IllegalStateException if no supported Pokémon mod is present
     */
    @SuppressWarnings("unchecked")
    public static <P extends PokemonDelegate> void pokemonScope(Consumer<P> scope) {
        proxyScope(PokemonDelegate.class, (Consumer<PokemonDelegate>) scope);
    }

    /**
     * Throws {@link IllegalStateException} if no supported economy mod or plugin is present.
     */
    @SuppressWarnings("unchecked")
    public static <P extends EconomyDelegate<?>> P economy() {
        return (P) proxy(EconomyDelegate.class);
    }

    /**
     * Runs the scope with the delegate of the active economy mod or plugin.
     *
     * @param scope receives the economy delegate
     * @param <P> the type of the delegate
     * @throws IllegalStateException if no supported economy mod or plugin is present
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static <P extends EconomyDelegate<?>> void economyScope(Consumer<P> scope) {
        proxyScope(EconomyDelegate.class, (Consumer) scope);
    }

    /**
     * Gets the client delegate, which gives the parts of the mod loader that are only on a client. Use it only in
     * client code, such as the {@link de.waterdu.atlantis.trident.Addon.Client} method of an addon and the code that it
     * calls. It is not available during {@link de.waterdu.atlantis.trident.Addon.Setup}, because on both loaders the
     * client setup of Atlantis runs after the setup methods of the addons. A dedicated server loads
     * {@link ClientDelegate}, because the bootstrap reads the methods of this class, but it never links or initializes
     * it.
     *
     * @return the client delegate
     * @throws IllegalStateException on a dedicated server, and on a client before the client entry point of Atlantis
     *     ran
     */
    public static ClientDelegate client() {
        var delegate = client;
        if (delegate == null) {
            throw new IllegalStateException(NO_CLIENT);
        }
        return delegate;
    }

    /**
     * Installs the client delegate. Only {@link AtlantisClient#start(ClientDelegate)} calls it, once on a client.
     *
     * @param delegate the client delegate of the loader
     * @throws IllegalStateException if a client delegate is installed already
     */
    @ApiStatus.Internal
    public static synchronized void installClient(ClientDelegate delegate) {
        if (client != null) {
            throw new IllegalStateException("Atlantis' client setup already ran.");
        }
        client = delegate;
    }

    /**
     * @return the emitter of the loader-neutral events that mixins fire
     */
    public static ModEvents events() {
        return ModEvents.INSTANCE;
    }
}
