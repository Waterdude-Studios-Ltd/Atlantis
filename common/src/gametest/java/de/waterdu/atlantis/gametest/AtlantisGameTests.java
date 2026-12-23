package de.waterdu.atlantis.gametest;

import de.waterdu.atlantis.gametest.command.AtlantisCommandGameTest;
import de.waterdu.atlantis.gametest.event.ActuallyHurtGameTest;
import de.waterdu.atlantis.gametest.event.VillagerTradeGameTest;
import de.waterdu.atlantis.gametest.event.ItemNameGameTest;
import de.waterdu.atlantis.gametest.event.LootTableGameTest;
import de.waterdu.atlantis.gametest.event.PacketInterceptGameTest;
import de.waterdu.atlantis.gametest.event.PlayerConnectionGameTest;
import de.waterdu.atlantis.gametest.event.RegistryInjectGameTest;
import de.waterdu.atlantis.gametest.event.ServerTickGameTest;
import de.waterdu.atlantis.gametest.ext.PlayerExtGameTest;
import de.waterdu.atlantis.gametest.file.PlayerDataGameTest;
import de.waterdu.atlantis.gametest.file.SettingsGameTest;
import de.waterdu.atlantis.gametest.level.ChunkLoaderGameTest;
import de.waterdu.atlantis.gametest.level.RuntimeLevelGameTest;
import de.waterdu.atlantis.gametest.level.RuntimeLevelSafetyGameTest;
import de.waterdu.atlantis.gametest.level.SchematicGameTest;
import de.waterdu.atlantis.gametest.level.StableWorldGameTest;
import de.waterdu.atlantis.gametest.loader.ModLoaderDelegateGameTest;
import de.waterdu.atlantis.gametest.network.ClientCompatibilityGameTest;
import de.waterdu.atlantis.gametest.network.FramesGameTest;
import de.waterdu.atlantis.gametest.network.HandshakeGameTest;
import de.waterdu.atlantis.gametest.network.ItemPacketsGameTest;
import de.waterdu.atlantis.gametest.network.MessagesGameTest;
import de.waterdu.atlantis.gametest.network.ReconfigurationWindowGameTest;
import de.waterdu.atlantis.gametest.network.SyncedGameTest;
import de.waterdu.atlantis.gametest.network.UntrustedTextGameTest;
import de.waterdu.atlantis.gametest.network.UntrustedWorkGameTest;
import de.waterdu.atlantis.gametest.occasion.OccasionGameTest;
import de.waterdu.atlantis.gametest.occasion.OccasionRecoveryGameTest;
import de.waterdu.atlantis.gametest.occasion.OccasionResumeGameTest;
import de.waterdu.atlantis.gametest.permission.PermissionsGameTest;
import de.waterdu.atlantis.gametest.registry.RegistryExtGameTest;
import de.waterdu.atlantis.gametest.trident.ClientPartGameTest;
import de.waterdu.atlantis.gametest.trident.EarlyMixinGameTest;
import de.waterdu.atlantis.gametest.trident.MixinReloadGameTest;
import de.waterdu.atlantis.gametest.trident.TridentGameTest;
import de.waterdu.atlantis.gametest.trident.WorldGuardGameTest;
import de.waterdu.atlantis.gametest.ui.AtlantisUIGameTest;
import de.waterdu.atlantis.gametest.ui.EditorGameTest;
import de.waterdu.atlantis.gametest.ui.HiddenInventoryGameTest;
import de.waterdu.atlantis.gametest.ui.PageClickGameTest;
import de.waterdu.atlantis.gametest.ui.PageEndGameTest;
import de.waterdu.atlantis.gametest.util.AdventureGameTest;
import de.waterdu.atlantis.gametest.util.ItemUtilsGameTest;
import de.waterdu.atlantis.gametest.util.LevelUtilsGameTest;
import de.waterdu.atlantis.gametest.util.ServerUtilsGameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.TestFunction;
import net.minecraft.world.level.block.Rotation;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Builds the {@link TestFunction}s for every {@link AtlantisGameTest} in {@link #TEST_CLASSES}. The test mod of each
 * loader returns these from a {@code @GameTestGenerator} method.
 */
public final class AtlantisGameTests {

    public static final String NAMESPACE = "atlantis_test";

    /**
     * The system property that turns the shared tests off, for the runs that test an integration with another mod.
     */
    private static final String SHARED_TESTS = "atlantis.test.shared";

    private static final List<Class<?>> TEST_CLASSES = List.of(
            SmokeGameTest.class,
            ActuallyHurtGameTest.class,
            VillagerTradeGameTest.class,
            PlayerExtGameTest.class,
            LootTableGameTest.class,
            ItemNameGameTest.class,
            PacketInterceptGameTest.class,
            RegistryInjectGameTest.class,
            ServerTickGameTest.class,
            PlayerConnectionGameTest.class,
            ModLoaderDelegateGameTest.class,
            PermissionsGameTest.class,
            AtlantisCommandGameTest.class,
            RegistryExtGameTest.class,
            AtlantisUIGameTest.class,
            EditorGameTest.class,
            HiddenInventoryGameTest.class,
            PageClickGameTest.class,
            PageEndGameTest.class,
            ChunkLoaderGameTest.class,
            RuntimeLevelGameTest.class,
            RuntimeLevelSafetyGameTest.class,
            SchematicGameTest.class,
            StableWorldGameTest.class,
            OccasionGameTest.class,
            OccasionRecoveryGameTest.class,
            OccasionResumeGameTest.class,
            ItemUtilsGameTest.class,
            ServerUtilsGameTest.class,
            SettingsGameTest.class,
            LevelUtilsGameTest.class,
            AdventureGameTest.class,
            PlayerDataGameTest.class,
            TridentGameTest.class,
            MixinReloadGameTest.class,
            EarlyMixinGameTest.class,
            WorldGuardGameTest.class,
            ClientPartGameTest.class,
            ClientCompatibilityGameTest.class,
            FramesGameTest.class,
            UntrustedTextGameTest.class,
            UntrustedWorkGameTest.class,
            ItemPacketsGameTest.class,
            HandshakeGameTest.class,
            ReconfigurationWindowGameTest.class,
            MessagesGameTest.class,
            SyncedGameTest.class
    );

    /**
     * Prevents instantiation.
     */
    private AtlantisGameTests() {}

    /**
     * Registers the GameTest level once, then creates a test function for each {@link AtlantisGameTest} method that
     * runs on the running loader. The methods of each class are sorted by name. If the system property
     * {@code atlantis.test.shared} is {@code false}, there are no functions.
     *
     * @param loaderClasses the test classes of the running loader, which run after the shared test classes
     * @return the test functions of all test classes
     */
    public static List<TestFunction> collect(Class<?>... loaderClasses) {
        if ("false".equals(System.getProperty(SHARED_TESTS))) {
            return List.of();
        }

        GameTestLevels.registerOnce();
        var classes = new ArrayList<Class<?>>(TEST_CLASSES);
        classes.addAll(List.of(loaderClasses));
        return AtlantisGameTests.functions(classes);
    }

    /**
     * Creates a test function for each {@link AtlantisGameTest} method of the classes that runs on the running loader.
     * The methods of each class are sorted by name. Also installs the {@link OfflineLogFilter}, because each GameTest run
     * collects its tests here.
     *
     * @param classes the test classes
     * @return the test functions
     */
    public static List<TestFunction> functions(List<Class<?>> classes) {
        OfflineLogFilter.installOnce();
        var loader = AtlantisGameTest.Loader.running();
        var functions = new ArrayList<TestFunction>();

        for (var testClass : classes) {
            var methods = new ArrayList<>(List.of(testClass.getDeclaredMethods()));
            methods.sort(Comparator.comparing(Method::getName));

            for (var method : methods) {
                var test = method.getAnnotation(AtlantisGameTest.class);
                if (test != null && (test.loader() == AtlantisGameTest.Loader.ANY || test.loader() == loader)) {
                    functions.add(toTestFunction(testClass, method, test));
                }
            }
        }

        return functions;
    }

    /**
     * Creates a test function from a test method. The test name is the class name and the method name, separated by
     * {@code .}, in lower case.
     *
     * @param testClass the class that declares the method
     * @param method the test method
     * @param test the annotation of the method
     * @return the test function that runs the method
     * @throws IllegalStateException if the method is not static or does not take only a {@link GameTestHelper}
     */
    private static TestFunction toTestFunction(Class<?> testClass, Method method, AtlantisGameTest test) {
        if (!Modifier.isStatic(method.getModifiers()) || method.getParameterCount() != 1 || method.getParameterTypes()[0] != GameTestHelper.class) {
            throw new IllegalStateException("@AtlantisGameTest method " + testClass.getName() + "#" + method.getName() + " must be static and take only a GameTestHelper");
        }

        method.setAccessible(true);
        var name = (testClass.getSimpleName() + "." + method.getName()).toLowerCase(Locale.ROOT);
        return new TestFunction(
                test.batch(),
                name,
                NAMESPACE + ":" + test.template(),
                Rotation.NONE,
                test.timeoutTicks(),
                test.setupTicks(),
                test.required(),
                false,
                1,
                1,
                false,
                helper -> invoke(method, helper)
        );
    }

    /**
     * Runs a static test method. A runtime exception or error that the method throws is thrown again as it is.
     *
     * @param method the test method
     * @param helper the helper of the running test
     * @throws IllegalStateException if the method is not accessible
     */
    private static void invoke(Method method, GameTestHelper helper) {
        try {
            method.invoke(null, helper);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }

            if (e.getCause() instanceof Error error) {
                throw error;
            }

            throw new RuntimeException(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }
}
