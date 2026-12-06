package de.waterdu.atlantis.mod;

import de.waterdu.atlantis.mod.proxy.ModProxy;
import de.waterdu.atlantis.mod.proxy.delegate.EconomyDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.test.LogCapture;
import de.waterdu.atlantis.util.bootstrap.Bootstrapped;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import net.minecraft.world.InteractionResult;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.mock;

/**
 * Runs the real {@code Mods.bootstrap()} entrypoint through the Bootstrapper. The TestModLoader is installed as the
 * mod loader.
 */
@ExtendWith(AtlantisTestEnvironment.class)
class ModsTest {

    static final List<String> SETUPS = new ArrayList<>();

    /**
     * Clears the recorded setups before each test.
     */
    @BeforeEach
    void clearSetups() {
        SETUPS.clear();
    }

    /**
     * Checks that NeoForge is not on the classpath of the common tests.
     */
    @Test
    void commonTestsRunAsFabric() {
        assertThat(classExists("net.neoforged.neoforge.common.NeoForge")).isFalse();
    }

    /**
     * Checks that an extension of a loaded mod becomes active and its setup runs.
     *
     * @param loader the test mod loader
     */
    @Test
    void activatesLoadedExtensionAndRunsItsSetup(TestModLoader loader) {
        extension("fake_mod", ModExtension.Priority.NORMAL, recording("fake_mod")).build();
        loader.loadMod("fake_mod");

        bootstrap(loader);

        assertThat(Mods.isPresent("fake_mod")).isTrue();
        assertThat(Mods.active("fake_mod").modId()).isEqualTo("fake_mod");
        assertThat(SETUPS).containsExactly("fake_mod");
    }

    /**
     * Checks that an extension with only a NeoForge proxy does not activate on the test loader.
     *
     * @param loader the test mod loader
     */
    @Test
    void skipsExtensionWithoutProxyForActiveLoader(TestModLoader loader) {
        ModExtension.builder()
                .modId("neoforge_only")
                .mainClass(ModsTest.class)
                .proxy(ModExtension.Loader.NEOFORGE, recording("neoforge_only"))
                .language(ModExtension.Language.JAVA)
                .build();
        loader.loadMod("neoforge_only");

        bootstrap(loader);

        assertThat(Mods.isPresent("neoforge_only")).isFalse();
        assertThat(SETUPS).isEmpty();
    }

    /**
     * Checks that an extension whose main class does not exist does not activate.
     *
     * @param loader the test mod loader
     */
    @Test
    void skipsExtensionWhoseMainClassIsMissing(TestModLoader loader) {
        ModExtension.builder()
                .modId("absent_mod")
                .mainClass("de.waterdu.atlantis.DoesNotExist")
                .proxy(ModExtension.Loader.ALL, recording("absent_mod"))
                .language(ModExtension.Language.JAVA)
                .build();
        loader.loadMod("absent_mod");

        bootstrap(loader);

        assertThat(Mods.isPresent("absent_mod")).isFalse();
        assertThat(SETUPS).isEmpty();
    }

    /**
     * Checks that an extension of a mod that is not loaded does not activate.
     *
     * @param loader the test mod loader
     */
    @Test
    void skipsExtensionThatIsNotLoaded(TestModLoader loader) {
        extension("not_loaded", ModExtension.Priority.NORMAL, recording("not_loaded")).build();

        bootstrap(loader);

        assertThat(Mods.isPresent("not_loaded")).isFalse();
        assertThat(SETUPS).isEmpty();
    }

    /**
     * Checks that a plugin extension does not activate without Bukkit, and that the extensions after it still
     * activate.
     *
     * @param loader the test mod loader
     */
    @Test
    void skipsPluginExtensionWithoutBukkitAndKeepsActivatingOthers(TestModLoader loader) {
        extension("fake_plugin", ModExtension.Priority.HIGHEST, recording("fake_plugin")).plugin().build();
        extension("fake_mod", ModExtension.Priority.LOWEST, recording("fake_mod")).build();
        loader.loadMod("fake_mod");

        bootstrap(loader);

        assertThat(Mods.isPresent("fake_plugin")).isFalse();
        assertThat(Mods.isPresent("fake_mod")).isTrue();
        assertThat(SETUPS).containsExactly("fake_mod");
    }

    /**
     * Checks that a plugin extension is not loaded where the Bukkit classes are missing, and that the check does not
     * throw.
     */
    @Test
    void pluginExtensionIsNotLoadedWithoutBukkit() {
        assertThat(extension("fake_plugin_check", ModExtension.Priority.LOW, recording("fake_plugin_check")).plugin().build().isPluginAndLoaded()).isFalse();
    }

    /**
     * Checks that the Vault extension does not activate without Bukkit, so there is no economy delegate.
     *
     * @param loader the test mod loader
     */
    @Test
    void skipsVaultWithoutBukkit(TestModLoader loader) {
        bootstrap(loader);

        assertThat(Mods.isPresent("vault")).isFalse();
        assertThat(Mods.isDelegatePresent(EconomyDelegate.class)).isFalse();
    }

    /**
     * Checks that the bootstrap activates the Atlantis extension.
     *
     * @param loader the test mod loader
     */
    @Test
    void activatesAtlantisItself(TestModLoader loader) {
        bootstrap(loader);

        assertThat(Mods.isPresent("atlantis")).isTrue();
    }

    /**
     * Checks that the setups of the extensions run from the highest priority to the lowest.
     *
     * @param loader the test mod loader
     */
    @Test
    void setsUpExtensionsInPriorityOrder(TestModLoader loader) {
        extension("lowest", ModExtension.Priority.LOWEST, recording("lowest")).build();
        extension("high", ModExtension.Priority.HIGH, recording("high")).build();
        extension("normal", ModExtension.Priority.NORMAL, recording("normal")).build();
        extension("low", ModExtension.Priority.LOW, recording("low")).build();
        loader.loadMod("lowest").loadMod("high").loadMod("normal").loadMod("low");

        bootstrap(loader);

        assertThat(SETUPS).containsExactly("high", "normal", "low", "lowest");
    }

    /**
     * Checks that the extension with the higher priority supplies a delegate when two extensions have the same one.
     * Both extensions still activate.
     *
     * @param loader the test mod loader
     */
    @Test
    void higherPriorityExtensionWinsADuplicateDelegate(TestModLoader loader) {
        var preferred = mock(PokemonDelegate.class);
        var other = mock(PokemonDelegate.class);
        extension("preferred", ModExtension.Priority.HIGH, () -> preferred).delegates(PokemonDelegate.class).build();
        extension("other", ModExtension.Priority.NORMAL, () -> other).delegates(PokemonDelegate.class).build();
        loader.loadMod("preferred").loadMod("other");

        bootstrap(loader);

        assertThat(Mods.<PokemonDelegate>pokemon()).isSameAs(preferred);
        assertThat(Mods.isPresent("other")).isTrue();
        assertThat(Mods.isDelegatePresent(PokemonDelegate.class)).isTrue();
    }

    /**
     * Checks that an extension whose setup fails is deactivated, that the extensions after it still activate, and that
     * an extension with a lower priority then supplies the delegate.
     *
     * @param loader the test mod loader
     */
    @Test
    void aFailingSetupDeactivatesTheExtensionAndKeepsActivatingOthers(TestModLoader loader) {
        var fallback = mock(PokemonDelegate.class);
        extension("broken", ModExtension.Priority.HIGH, () -> new ModProxy() {
            @Override
            public void setup() {
                throw new NoSuchMethodError("missing");
            }
        }).delegates(PokemonDelegate.class).build();
        extension("fallback", ModExtension.Priority.NORMAL, () -> fallback).delegates(PokemonDelegate.class).build();
        extension("later", ModExtension.Priority.LOW, recording("later")).build();
        loader.loadMod("broken").loadMod("fallback").loadMod("later");

        bootstrap(loader);

        assertThat(Mods.isPresent("broken")).isFalse();
        assertThat(Mods.<PokemonDelegate>pokemon()).isSameAs(fallback);
        assertThat(SETUPS).contains("later");
    }

    /**
     * Checks that an extension whose proxy cannot be created is deactivated and gives no delegate.
     *
     * @param loader the test mod loader
     */
    @Test
    void aFailingConstructorDeactivatesTheExtension(TestModLoader loader) {
        extension("unconstructable", ModExtension.Priority.HIGH, () -> {
            throw new IllegalStateException("broken");
        }).delegates(PokemonDelegate.class).build();

        loader.loadMod("unconstructable");

        bootstrap(loader);

        assertThat(Mods.isPresent("unconstructable")).isFalse();
        assertThat(Mods.isDelegatePresent(PokemonDelegate.class)).isFalse();
    }

    /**
     * Checks that, within one priority, the extension that registered first supplies a shared delegate, whatever the
     * hash order of the mod IDs, and that two Pokémon delegates are logged as an error.
     *
     * @param loader the test mod loader
     */
    @Test
    void theFirstRegisteredExtensionWinsWithinAPriority(TestModLoader loader) {
        var first = mock(PokemonDelegate.class);
        var second = mock(PokemonDelegate.class);
        extension("second-pokemon", ModExtension.Priority.HIGH, () -> first).delegates(PokemonDelegate.class).build();
        extension("first-pokemon", ModExtension.Priority.HIGH, () -> second).delegates(PokemonDelegate.class).build();
        loader.loadMod("second-pokemon").loadMod("first-pokemon");

        try (var log = LogCapture.atlantis()) {
            bootstrap(loader);

            assertThat(Mods.<PokemonDelegate>pokemon()).isSameAs(first);
            assertThat(log.events(Level.ERROR)).anySatisfy(event -> assertThat(event.getMessage().getFormattedMessage()).contains("not supported"));
        }
    }

    /**
     * Checks that {@link UEvent#REGISTER_MOD_EXTENSIONS} fires before the setup of every extension that is not a mod
     * loader, including the extensions of the highest priority.
     *
     * @param loader the test mod loader
     */
    @Test
    void registerModExtensionsFiresBeforeEverySetup(TestModLoader loader) {
        extension("highest", ModExtension.Priority.HIGHEST, recording("highest")).build();
        extension("high", ModExtension.Priority.HIGH, recording("high")).build();
        loader.loadMod("highest").loadMod("high");
        Mods.modLoader().event(UEvent.REGISTER_MOD_EXTENSIONS).listen(payload -> {
            SETUPS.add("event");
            return InteractionResult.PASS;
        });

        bootstrap(loader);

        assertThat(SETUPS).containsExactly("event", "highest", "high");
    }

    /**
     * Checks that an extension of the highest priority that a listener registers during
     * {@link UEvent#REGISTER_MOD_EXTENSIONS} activates.
     *
     * @param loader the test mod loader
     */
    @Test
    void aHighestPriorityExtensionRegisteredDuringTheEventIsActivated(TestModLoader loader) {
        loader.loadMod("late-highest");
        Mods.modLoader().event(UEvent.REGISTER_MOD_EXTENSIONS).listen(payload -> {
            payload.register(extension("late-highest", ModExtension.Priority.HIGHEST, recording("late-highest")).build());
            return InteractionResult.PASS;
        });

        bootstrap(loader);

        assertThat(Mods.isPresent("late-highest")).isTrue();
        assertThat(SETUPS).containsExactly("late-highest");
    }

    /**
     * Checks that an extension that a listener registers during {@link UEvent#REGISTER_MOD_EXTENSIONS} activates.
     *
     * @param loader the test mod loader
     */
    @Test
    void extensionRegisteredDuringTheEventIsActivated(TestModLoader loader) {
        loader.loadMod("late");
        Mods.modLoader().event(UEvent.REGISTER_MOD_EXTENSIONS).listen(payload -> {
            payload.register(extension("late", ModExtension.Priority.NORMAL, recording("late")).build());
            return InteractionResult.PASS;
        });

        bootstrap(loader);

        assertThat(Mods.isPresent("late")).isTrue();
        assertThat(SETUPS).containsExactly("late");
    }

    /**
     * Checks that the lookups and scopes find a proxy by mod ID and by delegate type.
     *
     * @param loader the test mod loader
     */
    @Test
    void looksUpProxiesByModIdAndDelegate(TestModLoader loader) {
        var economy = mock(EconomyDelegate.class);
        extension("economy_mod", ModExtension.Priority.NORMAL, () -> economy).delegates(EconomyDelegate.class).build();
        loader.loadMod("economy_mod");

        bootstrap(loader);

        assertThat(Mods.<EconomyDelegate<?>>economy()).isSameAs(economy);
        assertThat(Mods.<ModProxy>proxy("economy_mod")).isSameAs(economy);
        assertThat((Object) Mods.proxy(EconomyDelegate.class)).isSameAs(economy);
        assertThat(Mods.<TestModLoader>modLoader()).isSameAs(loader);
        var scoped = new ArrayList<Object>();
        Mods.economyScope(scoped::add);
        Mods.proxyScope("economy_mod", scoped::add);
        assertThat(scoped).containsExactly(economy, economy);
    }

    /**
     * Checks that a missing delegate throws {@link IllegalStateException}, and that a missing mod gives
     * {@link Mods#NONE}.
     *
     * @param loader the test mod loader
     */
    @Test
    void missingDelegateThrowsAndMissingModFallsBackToNone(TestModLoader loader) {
        bootstrap(loader);

        assertThat(Mods.isDelegatePresent(PokemonDelegate.class)).isFalse();
        assertThatIllegalStateException().isThrownBy(Mods::pokemon);
        assertThat(Mods.active("missing")).isSameAs(Mods.NONE);
    }

    /**
     * Checks that {@link Mods#forEach} and {@link Mods#forEachProxy} visit each active extension and its proxy.
     *
     * @param loader the test mod loader
     */
    @Test
    void forEachVisitsActiveExtensionsAndTheirProxies(TestModLoader loader) {
        extension("visited", ModExtension.Priority.NORMAL, recording("visited")).build();
        loader.loadMod("visited");
        bootstrap(loader);
        var ids = new ArrayList<String>();
        var proxies = new ArrayList<ModProxy>();

        Mods.forEach(extension -> ids.add(extension.modId()));
        Mods.forEachProxy(proxies::add);

        assertThat(ids).contains("visited", "atlantis", "atlantis_test_loader");
        assertThat(proxies).hasSameSizeAs(ids).contains(Mods.<ModProxy>proxy("visited"));
    }

    /**
     * Checks that a reflective constructor proxy of an absent mod causes no error when it is built or bootstrapped.
     *
     * @param loader the test mod loader
     */
    @Test
    void reflectiveConstructorProxyOfAbsentModIsNeverLinked(TestModLoader loader) {
        assertThatNoException().isThrownBy(() -> ModExtension.builder()
                .modId("absent_integration")
                .mainClass("com.example.absent.Main")
                .reflectiveConstructorProxy(ModExtension.Loader.NEOFORGE_AND_FABRIC, "com.example.absent.Proxy")
                .language(ModExtension.Language.JAVA)
                .build());
        loader.loadMod("absent_integration");

        assertThatNoException().isThrownBy(() -> bootstrap(loader));
        assertThat(Mods.isPresent("absent_integration")).isFalse();
    }

    /**
     * Checks that a reflective constructor proxy of a present mod is created and its setup runs.
     *
     * @param loader the test mod loader
     */
    @Test
    void reflectiveConstructorProxyOfPresentModIsCreated(TestModLoader loader) {
        ModExtension.builder()
                .modId("reflective")
                .mainClass(ModsTest.class)
                .reflectiveConstructorProxy(ModExtension.Loader.NEOFORGE_AND_FABRIC, ReflectiveProxy.class.getName())
                .language(ModExtension.Language.JAVA)
                .build();
        loader.loadMod("reflective");

        bootstrap(loader);

        assertThat(Mods.<ModProxy>proxy("reflective")).isInstanceOf(ReflectiveProxy.class);
        assertThat(SETUPS).containsExactly("reflective");
    }

    /**
     * Checks that {@link Mods#resetForTesting} removes the extensions that a test registered, but keeps Atlantis.
     *
     * @param loader the test mod loader
     */
    @Test
    void resetForgetsExtensionsRegisteredByTests(TestModLoader loader) {
        extension("forgotten", ModExtension.Priority.NORMAL, recording("forgotten")).build();
        Mods.resetForTesting();
        Bootstrapper.resetForTesting();
        Mods.activateForTesting(ModExtension.builder()
                .modId("atlantis_test_loader")
                .mainClass(ModsTest.class)
                .proxy(ModExtension.Loader.ALL, () -> loader)
                .delegates(de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate.class)
                .modLoader()
                .language(ModExtension.Language.JAVA)
                .priority(ModExtension.Priority.HIGHEST)
                .build());
        loader.loadMod("forgotten");

        bootstrap(loader);

        assertThat(Mods.isPresent("forgotten")).isFalse();
        assertThat(Mods.isPresent("atlantis")).isTrue();
    }

    /**
     * Reports {@link Mods} as a bootstrapped class and runs the Bootstrapper with the loader.
     *
     * @param loader the test mod loader
     */
    private static void bootstrap(TestModLoader loader) {
        loader.annotated(Bootstrapped.class, Mods.class);
        Bootstrapper.bootstrap(loader);
    }

    /**
     * Creates a builder for a Java extension with a proxy for all loaders and this test class as main class.
     *
     * @param modId the ID of the mod
     * @param priority the priority of the extension
     * @param proxy supplies the proxy
     * @return the builder
     */
    private static ModExtension.Builder extension(String modId, ModExtension.Priority priority, Supplier<? extends ModProxy> proxy) {
        return ModExtension.builder()
                .modId(modId)
                .mainClass(ModsTest.class)
                .proxy(ModExtension.Loader.ALL, proxy)
                .language(ModExtension.Language.JAVA)
                .priority(priority);
    }

    /**
     * Creates a supplier of proxies that add the name to {@link #SETUPS} when their setup runs.
     *
     * @param name the name to record
     * @return the proxy supplier
     */
    private static Supplier<ModProxy> recording(String name) {
        return () -> new ModProxy() {
            @Override
            public void setup() {
                SETUPS.add(name);
            }
        };
    }

    /**
     * Checks if a class exists, without initializing it.
     *
     * @param name the binary name of the class
     * @return {@code true} if the class loader of this test finds the class
     */
    private static boolean classExists(String name) {
        try {
            Class.forName(name, false, ModsTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * A proxy that a reflective constructor proxy creates by class name.
     */
    public static final class ReflectiveProxy implements ModProxy {

        /**
         * Creates the proxy.
         */
        public ReflectiveProxy() {}

        /**
         * Adds {@code reflective} to {@link #SETUPS}.
         */
        @Override
        public void setup() {
            SETUPS.add("reflective");
        }
    }
}
