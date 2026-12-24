package de.waterdu.atlantis.gametest.trident;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.level.level.AtlantisLevel;
import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import de.waterdu.atlantis.level.level.InvalidAtlantisLevelException;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.trident.Trident;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.trident.reload.TridentInstrumentation;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.CsvOutput;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import org.jspecify.annotations.Nullable;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tests the runtime changes of addons with mixins, on the fixture addon {@value #ID}. Its mixin config has a plugin and
 * these mixins:
 * <ul>
 *     <li>{@code AppliedMixin} and {@code PluginMixin}, which mark each call of {@link CsvOutput#builder()} with their
 *     version. The plugin adds the second one, so the config does not list it.</li>
 *     <li>{@code DeclinedMixin}, which the plugin declines, {@code MissingTargetMixin}, whose target does not exist,
 *     and {@code OtherSideMixin}, which is for clients. They apply to nothing.</li>
 * </ul>
 * Only these tests load {@link CsvOutput}, so the first load of the addon finds a target that is not loaded, as a JVM
 * without the agent needs. On such a JVM, the mixins stay applied after an unload.
 */
public final class MixinReloadGameTest {

    private static final String ID = "trident_mixins";
    private static final String BROKEN_ID = "trident_broken";
    private static final String FAILED_ID = "trident_failed";
    private static final String MAIN_CLASS = "de.waterdu.tridentmixins.MixinFixtureAddon";
    private static final String APPLIED = "atlantis.test.mixins.applied";
    private static final String PLUGIN = "atlantis.test.mixins.plugin";
    private static final String LOAD_LATE = "atlantis.test.mixins.load_late";
    private static final String LATE = "atlantis.test.mixins.late";

    /**
     * Prevents instantiation.
     */
    private MixinReloadGameTest() {}

    /**
     * Checks that an addon with mixins that apply to nothing loads, that a hotswap changes the bodies of its mixins and
     * calls a class that the hotswap adds, that a change of the config itself applies if the JVM allows it, and that
     * the addon loads again after an unload.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_mixins_1", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void conditionalMixinsHotswapAndLoadAgain(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper, ID);
        var capabilities = TridentInstrumentation.capabilities();
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "mixins1").thenExecute(() -> MixinReloadGameTest.assertRunning(helper, fixture, 1));

        var redefinitions = new RedefinitionRecorder();
        fixture.change(sequence, "hotswap to mixins2", () -> {
            redefinitions.start();
            fixture.install("mixins2");
            return AddonReloader.hotswap(ID);
        }, result -> {
            redefinitions.stop();
            helper.assertTrue(redefinitions.byTrident().equals(capabilities.canRedefine() ? List.of(true) : List.of()), "the redefinitions of the mixin target do not come from Trident: " + redefinitions.byTrident());
            helper.assertTrue(result.success() == capabilities.canRedefine(), "unexpected result of the hotswap: " + result.messages());
            helper.assertTrue(!result.success() || result.messages().stream().anyMatch(message -> message.startsWith("Reloaded 2 mixins, retransformed 1 target")), "the hotswap did not reload the two applied mixins: " + result.messages());
            MixinReloadGameTest.assertRunning(helper, fixture, capabilities.canRedefine() ? 2 : 1);
        });

        fixture.change(sequence, "hotswap to the changed config", () -> {
            fixture.install("mixins3");
            return AddonReloader.hotswap(ID);
        }, result -> {
            helper.assertTrue(result.success() == capabilities.canChangeSchema(), "unexpected result of the hotswap of the config: " + result.messages());
            MixinReloadGameTest.assertRunning(helper, fixture, capabilities.canRedefine() ? 2 : 1);
        });

        fixture.unload(sequence);
        fixture.load(sequence, "mixins1").thenExecute(() -> MixinReloadGameTest.assertRunning(helper, fixture, 1));
        fixture.unload(sequence).thenExecute(() -> {
            helper.assertTrue(capabilities.canChangeSchema() != MixinReloadGameTest.mark(APPLIED).equals("1"), "the mixins of the unloaded addon are in the wrong state");
            fixture.deleteJar();
        }).thenSucceed();
    }

    /**
     * Checks that a hotswap whose mixin cannot apply changes nothing: the classes that it redefined before the mixins
     * get their old bodies again, the old mixins still run, and a later hotswap works.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_mixins_2", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void aFailedMixinIsRolledBack(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper, ID);
        var redefine = TridentInstrumentation.capabilities().canRedefine();
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "mixins1").thenExecute(() -> MixinReloadGameTest.assertRunning(helper, fixture, 1));

        fixture.change(sequence, "hotswap to the mixin that cannot apply", () -> {
            fixture.install("mixinsfail");
            return AddonReloader.hotswap(ID);
        }, result -> {
            helper.assertFalse(result.success(), "the hotswap succeeded: " + result.messages());
            helper.assertTrue(result.messages().stream().noneMatch(message -> message.contains("needs a restart")), "the rollback failed: " + result.messages());
            MixinReloadGameTest.assertRunning(helper, fixture, 1);
        });

        fixture.change(sequence, "hotswap to mixins2", () -> {
            fixture.install("mixins2");
            return AddonReloader.hotswap(ID);
        }, result -> {
            helper.assertTrue(result.success() == redefine, "unexpected result of the hotswap after the failure: " + result.messages());
            MixinReloadGameTest.assertRunning(helper, fixture, redefine ? 2 : 1);
        });

        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that a load that fails after an unload keeps the classes that the mixins need that stayed applied: their
     * handler can still load a class of the addon that was not loaded before.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_mixins_3", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void aFailedLoadKeepsTheClassesOfAppliedMixins(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper, ID);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.load(sequence, "mixins1").thenExecute(() -> MixinReloadGameTest.assertRunning(helper, fixture, 1));
        fixture.unload(sequence);

        fixture.change(sequence, "load of the mixin that cannot apply", () -> {
            fixture.install("mixinsfail");
            return AddonReloader.load(fixture.jar());
        }, result -> {
            helper.assertFalse(result.success(), "the load succeeded: " + result.messages());
            helper.assertFalse(Trident.isLoaded(ID), "the addon is loaded after the failed load");

            System.setProperty(LOAD_LATE, "true");
            try {
                var applied = MixinReloadGameTest.mark(APPLIED).equals("1");
                helper.assertTrue(applied != TridentInstrumentation.capabilities().canChangeSchema(), "the mixins of the unloaded addon are in the wrong state");
                helper.assertTrue(!applied || "loaded".equals(System.getProperty(LATE)), "the handler did not load the class of the addon");
            } finally {
                System.clearProperty(LOAD_LATE);
            }
        });

        fixture.load(sequence, "mixins1").thenExecute(() -> MixinReloadGameTest.assertRunning(helper, fixture, 1));
        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that a load fails if Mixin cannot prepare a mixin, although Mixin only logs the error of a config that is
     * not required, and that the addon loads after the mixin is fixed.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_mixins_4", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void aBrokenMixinFailsTheLoad(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper, BROKEN_ID);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.change(sequence, "load of the broken mixin", () -> {
            fixture.install("mixinsbroken");
            return AddonReloader.load(fixture.jar());
        }, result -> {
            helper.assertFalse(result.success(), "the load of a broken mixin succeeded: " + result.messages());
            helper.assertTrue(result.messages().getLast().contains("did not prepare the mixin classes de.waterdu.tridentbroken.mixin.InterfaceMixin"), "the failure does not name the mixin: " + result.messages());
            helper.assertFalse(Trident.isLoaded(BROKEN_ID), "the addon is loaded after the failed load");
        });

        fixture.load(sequence, "mixinsfixed");
        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that a load and a hotswap that add a mixin config that Mixin cannot create are refused without a partial
     * change, and that the addon still loads and changes after them.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_mixins_5", timeoutTicks = TridentFixture.TIMEOUT_TICKS)
    public static void aConfigThatMixinCannotCreateIsRefused(GameTestHelper helper) {
        var fixture = TridentFixture.create(helper, BROKEN_ID);
        var sequence = fixture.unloadLeftover(helper.startSequence());
        fixture.change(sequence, "load of the config that is its own parent", () -> {
            fixture.install("mixinsloop");
            return AddonReloader.load(fixture.jar());
        }, result -> {
            helper.assertFalse(result.success(), "the load succeeded: " + result.messages());
            helper.assertTrue(result.messages().getLast().contains("trident_loop.mixins.json"), "the failure does not name the config: " + result.messages());
            helper.assertFalse(Trident.isLoaded(BROKEN_ID), "the addon is loaded after the failed load");
        });

        fixture.load(sequence, "mixinsfixed");
        fixture.change(sequence, "hotswap to the config that is its own parent", () -> {
            fixture.install("mixinsloop");
            return AddonReloader.hotswap(BROKEN_ID);
        }, result -> {
            helper.assertFalse(result.success(), "the hotswap succeeded: " + result.messages());
            helper.assertTrue(result.messages().stream().noneMatch(message -> message.contains("needs a restart")), "the rollback failed: " + result.messages());
            helper.assertTrue(AddonReloader.state(BROKEN_ID) == AddonReloader.State.LOADED, "the addon is " + AddonReloader.state(BROKEN_ID));
        });

        fixture.unload(sequence);
        fixture.load(sequence, "mixinsfixed");
        fixture.unload(sequence).thenExecute(fixture::deleteJar).thenSucceed();
    }

    /**
     * Checks that the fixture addon {@value #FAILED_ID}, whose setup threw when the game started, is off, and that the
     * level that it registered before still exists and keeps the world stable.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest(batch = "trident_failed")
    public static void aFailedSetupAtTheStartKeepsOnlyItsContent(GameTestHelper helper) {
        helper.assertTrue(Trident.isLoaded(FAILED_ID), "the fixture addon is not known");
        helper.assertTrue(AddonReloader.state(FAILED_ID) == AddonReloader.State.FAILED, "the fixture addon is " + AddonReloader.state(FAILED_ID));
        helper.assertFalse(Boolean.getBoolean("atlantis.test.failed_teardown"), "the teardown method cleared what the level needs");
        helper.assertValueEqual(ListenerEvent.of(UEvent.SERVER_TICK_POST).countOwnedBy(FAILED_ID), 0, "tick listeners of the failed addon");

        var arena = ResourceLocation.fromNamespaceAndPath(FAILED_ID, "arena");
        var server = helper.getLevel().getServer();
        helper.assertTrue(server.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE).containsKey(arena), "the dimension type of the failed addon is not registered");
        helper.assertTrue(AtlantisLevelStems.contains(ResourceKey.create(Registries.LEVEL_STEM, arena)), "the level of the failed addon is not registered, so a world with it is experimental");
        helper.assertTrue(server.getWorldData().worldGenSettingsLifecycle() == Lifecycle.stable(), "the world is " + server.getWorldData().worldGenSettingsLifecycle());
        helper.succeed();
    }

    /**
     * Checks that the level and the chunk generator of an addon still work if a library at the end of its dependencies
     * failed to set up. The library and the addon between them registered no content, but the level needs their static
     * state and the chunk generator needs the config of the library. The world must be stable, also with the level in
     * it and without a record of its level stem.
     *
     * @param helper the helper of the running test
     * @throws InvalidAtlantisLevelException if the chunk generator fails
     */
    @AtlantisGameTest(batch = "trident_failed")
    public static void aLevelKeepsTheFailedLibraryThatItNeeds(GameTestHelper helper) throws InvalidAtlantisLevelException {
        for (var id : List.of("trident_failed_library", "trident_failed_middle", "trident_failed_dependent")) {
            helper.assertTrue(AddonReloader.state(id) == AddonReloader.State.FAILED, "the fixture addon " + id + " is " + AddonReloader.state(id));
        }

        var arena = ResourceKey.create(Registries.LEVEL_STEM, ResourceLocation.fromNamespaceAndPath("trident_failed_dependent", "middle_library_arena"));
        helper.assertTrue(AtlantisLevelStems.contains(arena), "the level of the dependent is not registered, so a world with it is experimental");

        var server = helper.getLevel().getServer();
        helper.assertTrue(server.getWorldData().worldGenSettingsLifecycle() == Lifecycle.stable(), "the world is " + server.getWorldData().worldGenSettingsLifecycle());

        AtlantisLevelStems.openNewWorld();
        helper.assertTrue(AtlantisLevelStems.stability(arena, Lifecycle.experimental()) == Lifecycle.stable(), "the level is experimental in a world without a record");

        var biomes = RegistryOps.RegistryInfo.fromRegistryLookup(server.registryAccess().lookupOrThrow(Registries.BIOME));
        var generator = AtlantisLevelRegistry.getChunkGenerator(ResourceLocation.fromNamespaceAndPath("trident_failed_dependent", "layers"), new AtlantisLevel(), biomes);
        helper.assertTrue(generator instanceof FlatLevelSource flat && flat.settings().getLayersInfo().getFirst().getHeight() == 3, "the chunk generator does not read the config of the library");
        helper.succeed();
    }

    /**
     * Checks that the addon is set up and that its class and both applied mixins have a version.
     *
     * @param helper the helper of the running test
     * @param fixture the fixture
     * @param version the version
     */
    private static void assertRunning(GameTestHelper helper, TridentFixture fixture, int version) {
        var expected = String.valueOf(version);
        helper.assertTrue(AddonReloader.state(ID) == AddonReloader.State.LOADED, "the fixture addon is " + AddonReloader.state(ID));
        helper.assertValueEqual(fixture.version(MAIN_CLASS), version, "version of the code");
        helper.assertValueEqual(MixinReloadGameTest.mark(APPLIED), expected, "version of the listed mixin");
        helper.assertValueEqual(MixinReloadGameTest.mark(PLUGIN), expected, "version of the mixin that the plugin adds");
    }

    /**
     * Calls the target method and reads what a mixin marked.
     *
     * @param property the system property that the mixin sets
     * @return the version of the mixin that ran, or {@code none}
     */
    private static String mark(String property) {
        System.clearProperty(property);
        CsvOutput.builder();
        return System.getProperty(property, "none");
    }

    /**
     * Records if each redefinition of {@link CsvOutput} runs inside {@link TridentInstrumentation#redefine}.
     */
    private static final class RedefinitionRecorder implements ClassFileTransformer {

        private final List<Boolean> byTrident = new CopyOnWriteArrayList<>();

        /**
         * Starts to record, if the agent is loaded.
         */
        private void start() {
            var instrumentation = TridentInstrumentation.get();
            if (instrumentation != null) {
                instrumentation.addTransformer(this);
            }
        }

        /**
         * Stops recording.
         */
        private void stop() {
            var instrumentation = TridentInstrumentation.get();
            if (instrumentation != null) {
                instrumentation.removeTransformer(this);
            }
        }

        /**
         * @return for each redefinition, {@code true} if Trident made it
         */
        private List<Boolean> byTrident() {
            return this.byTrident;
        }

        /**
         * Records a redefinition of {@link CsvOutput}.
         *
         * @param loader the class loader of the class
         * @param className the internal name of the class
         * @param redefined the class that is redefined, or {@code null} if the class loads
         * @param domain the protection domain of the class
         * @param bytes the new bytes
         * @return {@code null}, so that the bytes stay the same
         */
        @Override
        public byte @Nullable [] transform(@Nullable ClassLoader loader, String className, @Nullable Class<?> redefined, @Nullable ProtectionDomain domain, byte[] bytes) {
            if (redefined == CsvOutput.class) {
                this.byTrident.add(TridentInstrumentation.isRedefining());
            }
            return null;
        }
    }
}
