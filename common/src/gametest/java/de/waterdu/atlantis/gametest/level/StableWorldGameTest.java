package de.waterdu.atlantis.gametest.level;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.AtlantisGameTests;
import de.waterdu.atlantis.gametest.GameTestLevels;
import de.waterdu.atlantis.level.level.AtlantisLevelStems;
import de.waterdu.atlantis.mod.impl.common.event.registry.RegistryInjectEventPayload;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.apache.commons.io.FileUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Checks that a level stem that Atlantis registered keeps the world-gen lifecycle of a world stable. A GameTest
 * server bakes its dimensions from the flat preset with an empty level stem registry, so its world never holds the
 * injected level. Thus, the tests bake the dimensions of the running server with the injected level stem, as a load
 * of a saved world and the creation of a new world do.
 */
public final class StableWorldGameTest {

    private static final ResourceKey<LevelStem> INJECTED = ResourceKey.create(Registries.LEVEL_STEM, GameTestLevels.INJECTED_KEY.location());
    private static final ResourceKey<LevelStem> ORPHAN = ResourceKey.create(Registries.LEVEL_STEM, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "orphan"));
    private static final ResourceKey<LevelStem> NOT_REGISTERED = ResourceKey.create(Registries.LEVEL_STEM, ResourceLocation.fromNamespaceAndPath(AtlantisGameTests.NAMESPACE, "not_registered"));

    /**
     * Prevents instantiation.
     */
    private StableWorldGameTest() {}

    /**
     * Checks that the load of the level stem registry recorded the level stem of the injected level, and only level
     * stems that were registered through REGISTRY_INJECT.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void injectedStemIsRecorded(GameTestHelper helper) {
        helper.assertTrue(AtlantisLevelStems.contains(INJECTED), "the level stem of the injected level is not recorded");
        helper.assertFalse(AtlantisLevelStems.contains(NOT_REGISTERED), "a level stem that nothing registered is recorded");
        helper.assertFalse(AtlantisLevelStems.contains(LevelStem.OVERWORLD), "the overworld is recorded");
        helper.succeed();
    }

    /**
     * Checks that the world of the running server has a stable world-gen lifecycle.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void runningWorldIsStable(GameTestHelper helper) {
        var data = helper.getLevel().getServer().getWorldData();

        helper.assertTrue(data.worldGenSettingsLifecycle() == Lifecycle.stable(), "the world-gen lifecycle of the running world is " + data.worldGenSettingsLifecycle());
        helper.succeed();
    }

    /**
     * Bakes the dimensions of the running server with the injected level stem in the level stem registry, as the
     * load of a saved world does with the level stems of its data packs. The result must be stable.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void injectedStemInTheRegistryIsStable(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var complete = new WorldDimensions(StableWorldGameTest.serverStems(server)).bake(StableWorldGameTest.registryWith(INJECTED));

        StableWorldGameTest.assertStable(helper, complete, INJECTED);
        helper.succeed();
    }

    /**
     * Bakes the dimensions of the running server with the injected level stem in the dimensions and in the level stem
     * registry, as the load of a world that saved the level stem in {@code level.dat} does. The result must be stable.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void injectedStemInTheSavedDimensionsIsStable(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var stems = StableWorldGameTest.serverStems(server);
        stems.put(INJECTED, StableWorldGameTest.injectedStem());
        var complete = new WorldDimensions(stems).bake(StableWorldGameTest.registryWith(INJECTED));

        StableWorldGameTest.assertStable(helper, complete, INJECTED);
        helper.succeed();
    }

    /**
     * Bakes the dimensions of the running server with the injected level stem only in the saved dimensions and an
     * empty level stem registry, as the Re-Create path does when it reads the dimensions of a world. The result must
     * be stable.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void injectedStemOnlyInTheSavedDimensionsIsStable(GameTestHelper helper) {
        var stems = StableWorldGameTest.serverStems(helper.getLevel().getServer());
        stems.put(INJECTED, StableWorldGameTest.injectedStem());
        var complete = new WorldDimensions(stems).bake(StableWorldGameTest.registryWith());

        StableWorldGameTest.assertStable(helper, complete, INJECTED);
        helper.succeed();
    }

    /**
     * Opens a world folder whose saved level stems file holds {@link #ORPHAN}, a key that this load did not register,
     * as after its level was removed. Bakes the dimensions of the running server with that level stem only in the
     * saved dimensions. The result must be stable. A new world is set again at the end, as the GameTest server has no
     * world record of its own.
     *
     * @param helper the helper of the running test
     * @throws IOException if the folder cannot be written
     */
    @AtlantisGameTest
    public static void orphanStemOfTheOpenWorldIsStable(GameTestHelper helper) throws IOException {
        var world = Files.createTempDirectory("atlantis-stems");
        try {
            var file = AtlantisLevelStems.file(world);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "{\"level_stems\":[\"" + ORPHAN.location() + "\"]}");
            AtlantisLevelStems.openWorld(world);

            var stems = StableWorldGameTest.serverStems(helper.getLevel().getServer());
            stems.put(ORPHAN, StableWorldGameTest.injectedStem());
            var complete = new WorldDimensions(stems).bake(StableWorldGameTest.registryWith());

            StableWorldGameTest.assertStable(helper, complete, ORPHAN);
        } finally {
            AtlantisLevelStems.openNewWorld();
            Files.deleteIfExists(AtlantisLevelStems.file(world));
            Files.deleteIfExists(AtlantisLevelStems.file(world).getParent());
            Files.deleteIfExists(world);
        }

        helper.succeed();
    }

    /**
     * Saves and loads a world as a dedicated server does, through its {@code level.dat}: the world is saved with the
     * injected level stem, its server never reaches {@code SERVER_STARTING}, and it then loads without the level. The
     * record of the level stem must be there before {@code level.dat}, and the world must be stable.
     *
     * @param helper the helper of the running test
     * @throws IOException if the world cannot be saved or loaded
     */
    @AtlantisGameTest
    public static void aRemovedLevelKeepsASavedWorldStable(GameTestHelper helper) throws IOException {
        var server = helper.getLevel().getServer();
        var worlds = Files.createTempDirectory("atlantis-worlds");
        var source = LevelStorageSource.createDefault(worlds);
        AtlantisLevelStems.openNewWorld();

        try {
            try (var access = source.createAccess("removed_level")) {
                access.saveDataTag(StableWorldGameTest.registriesWithInjectedStem(server), server.getWorldData());
                helper.assertTrue(Files.isRegularFile(AtlantisLevelStems.file(access.getLevelDirectory().path())), "level.dat was written without a record of the level stem");
            }

            StableWorldGameTest.recordLoad();
            helper.assertFalse(AtlantisLevelStems.contains(INJECTED), "the level is still registered");

            try (var access = source.createAccess("removed_level")) {
                var loaded = LevelStorageSource.getLevelDataAndDimensions(access.getDataTag(), WorldDataConfiguration.DEFAULT, StableWorldGameTest.registryWith(), server.registryAccess());

                StableWorldGameTest.assertStable(helper, loaded.dimensions(), INJECTED);
                helper.assertTrue(loaded.worldData().worldGenSettingsLifecycle() == Lifecycle.stable(), "the loaded world is " + loaded.worldData().worldGenSettingsLifecycle());
            }
        } finally {
            StableWorldGameTest.recordLoad(INJECTED);
            AtlantisLevelStems.openNewWorld();
            FileUtils.deleteDirectory(worlds.toFile());
        }

        helper.succeed();
    }

    /**
     * Loads a world that lost a level before Atlantis kept a record: its {@code level.dat} holds the level stem, no
     * file records it, and nothing registers it. The world must be experimental. After the owner trusts the level, the
     * next open must be stable.
     *
     * @param helper the helper of the running test
     * @throws IOException if the world cannot be saved or loaded
     */
    @AtlantisGameTest
    public static void aTrustedLevelMakesTheNextOpenStable(GameTestHelper helper) throws IOException {
        var server = helper.getLevel().getServer();
        var worlds = Files.createTempDirectory("atlantis-worlds");
        var source = LevelStorageSource.createDefault(worlds);
        AtlantisLevelStems.openNewWorld();

        try {
            StableWorldGameTest.recordLoad();

            try (var access = source.createAccess("lost_level")) {
                access.saveDataTag(StableWorldGameTest.registriesWithInjectedStem(server), server.getWorldData());
                helper.assertFalse(Files.exists(AtlantisLevelStems.file(access.getLevelDirectory().path())), "the lost level has a record");
            }

            try (var access = source.createAccess("lost_level")) {
                var loaded = LevelStorageSource.getLevelDataAndDimensions(access.getDataTag(), WorldDataConfiguration.DEFAULT, StableWorldGameTest.registryWith(), server.registryAccess());
                helper.assertTrue(loaded.worldData().worldGenSettingsLifecycle() == Lifecycle.experimental(), "the world with a lost level is " + loaded.worldData().worldGenSettingsLifecycle());

                var result = AtlantisLevelStems.trust(access.getLevelDirectory().path(), INJECTED, loaded.dimensions().dimensions().registryKeySet(), Set.of());
                helper.assertValueEqual(result, AtlantisLevelStems.Trust.TRUSTED, "the result for the lost level");
            }

            AtlantisLevelStems.openNewWorld();

            try (var access = source.createAccess("lost_level")) {
                var loaded = LevelStorageSource.getLevelDataAndDimensions(access.getDataTag(), WorldDataConfiguration.DEFAULT, StableWorldGameTest.registryWith(), server.registryAccess());

                StableWorldGameTest.assertStable(helper, loaded.dimensions(), INJECTED);
                helper.assertTrue(loaded.worldData().worldGenSettingsLifecycle() == Lifecycle.stable(), "the world with a trusted level is " + loaded.worldData().worldGenSettingsLifecycle());
            }
        } finally {
            StableWorldGameTest.recordLoad(INJECTED);
            AtlantisLevelStems.openNewWorld();
            FileUtils.deleteDirectory(worlds.toFile());
        }

        helper.succeed();
    }

    /**
     * Checks that {@code /atlantis level trust} refuses a level of Minecraft and one that the world does not save, with
     * the reason, and suggests neither.
     *
     * @param helper the helper of the running test
     * @throws CommandSyntaxException if the command cannot be parsed
     */
    @AtlantisGameTest
    public static void trustRefusesLevelsThatAreNotLost(GameTestHelper helper) throws CommandSyntaxException {
        var server = helper.getLevel().getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack();

        helper.assertValueEqual(dispatcher.execute("atlantis level trust minecraft:overworld", source), 0, "the result for the overworld");
        helper.assertValueEqual(dispatcher.execute("atlantis level trust " + NOT_REGISTERED.location(), source), 0, "the result for an unknown level");
        helper.assertFalse(AtlantisLevelStems.contains(LevelStem.OVERWORLD) || AtlantisLevelStems.contains(NOT_REGISTERED), "a refused level is recorded");

        var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse("atlantis level trust ", source)).join();
        helper.assertTrue(suggestions.getList().isEmpty(), "suggested " + suggestions.getList());
        helper.succeed();
    }

    /**
     * Records a load of the level stem registry in which listeners registered the keys.
     *
     * @param keys the keys
     */
    @SafeVarargs
    private static void recordLoad(ResourceKey<LevelStem>... keys) {
        var payload = new RegistryInjectEventPayload(new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable()), null);
        var stem = StableWorldGameTest.injectedStem();
        for (var key : keys) {
            payload.register(key, new LevelStem(stem.type(), stem.generator()));
        }

        AtlantisLevelStems.recordLoad(payload);
    }

    /**
     * Gives the registries of the running server with the level stems of a normal world and the injected level stem.
     *
     * @param server the running server
     * @return the registries
     */
    private static RegistryAccess registriesWithInjectedStem(MinecraftServer server) {
        var stems = new MappedRegistry<LevelStem>(Registries.LEVEL_STEM, Lifecycle.stable());
        var normal = server.registryAccess().registryOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.NORMAL).createWorldDimensions();
        normal.dimensions().forEach((key, stem) -> stems.register(key, stem, RegistrationInfo.BUILT_IN));
        stems.register(INJECTED, StableWorldGameTest.injectedStem(), RegistrationInfo.BUILT_IN);

        var others = server.registryAccess().registries().filter(entry -> !entry.key().equals(Registries.LEVEL_STEM));
        return new RegistryAccess.ImmutableRegistryAccess(Stream.concat(others, Stream.of(new RegistryAccess.RegistryEntry<>(Registries.LEVEL_STEM, stems.freeze()))));
    }

    /**
     * Bakes the dimensions of the running server with a registry that holds the injected level stem and a level stem
     * that Atlantis did not register. The injected level stem is stable, but the other one keeps the world
     * experimental.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void mixedStemsAreExperimental(GameTestHelper helper) {
        var complete = new WorldDimensions(StableWorldGameTest.serverStems(helper.getLevel().getServer())).bake(StableWorldGameTest.registryWith(INJECTED, NOT_REGISTERED));
        var injected = complete.dimensions().registrationInfo(INJECTED);
        var other = complete.dimensions().registrationInfo(NOT_REGISTERED);

        helper.assertTrue(injected.isPresent() && injected.get().lifecycle() == Lifecycle.stable(), "the injected level stem is not stable");
        helper.assertTrue(other.isPresent() && other.get().lifecycle() == Lifecycle.experimental(), "the level stem of another source is not experimental");
        helper.assertTrue(complete.lifecycle() == Lifecycle.experimental(), "the lifecycle with a level stem of another source is " + complete.lifecycle());
        helper.succeed();
    }

    /**
     * Bakes the dimensions of the running server with the injected level stem under a key that Atlantis did not
     * register. Vanilla marks such a level stem and the registry as experimental, and Atlantis must not change that.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void otherStemIsExperimental(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var complete = new WorldDimensions(StableWorldGameTest.serverStems(server)).bake(StableWorldGameTest.registryWith(NOT_REGISTERED));
        var info = complete.dimensions().registrationInfo(NOT_REGISTERED);

        helper.assertTrue(complete.lifecycle() == Lifecycle.experimental(), "the lifecycle with a level stem of another source is " + complete.lifecycle());
        helper.assertTrue(info.isPresent() && info.get().lifecycle() == Lifecycle.experimental(), "the level stem of another source is not experimental");
        helper.succeed();
    }

    /**
     * Gets the level stems of the running server.
     *
     * @param server the running server
     * @return a mutable map of the level stems of the server
     */
    private static Map<ResourceKey<LevelStem>, LevelStem> serverStems(MinecraftServer server) {
        var stems = new HashMap<ResourceKey<LevelStem>, LevelStem>();
        server.registryAccess().registryOrThrow(Registries.LEVEL_STEM).holders().forEach(holder -> stems.put(holder.key(), holder.value()));
        return stems;
    }

    /**
     * Gets the level stem of the injected level.
     *
     * @return the level stem
     */
    private static LevelStem injectedStem() {
        return GameTestLevels.injected().levelStem().value();
    }

    /**
     * Creates a frozen level stem registry that holds a copy of the level stem of the injected level under each key.
     * Each key gets its own copy, because NeoForge refuses a value that a registry already holds.
     *
     * @param keys the keys of the entries, none for an empty registry
     * @return the frozen registry
     */
    @SafeVarargs
    private static Registry<LevelStem> registryWith(ResourceKey<LevelStem>... keys) {
        var registry = new MappedRegistry<LevelStem>(Registries.LEVEL_STEM, Lifecycle.stable());
        var stem = StableWorldGameTest.injectedStem();
        for (var key : keys) {
            registry.register(key, new LevelStem(stem.type(), stem.generator()), new RegistrationInfo(Optional.empty(), Lifecycle.stable()));
        }

        return registry.freeze();
    }

    /**
     * Checks that the baked dimensions hold the level stem with a stable lifecycle, and that their registry is
     * stable.
     *
     * @param helper the helper of the running test
     * @param complete the baked dimensions
     * @param key the key of the level stem
     */
    private static void assertStable(GameTestHelper helper, WorldDimensions.Complete complete, ResourceKey<LevelStem> key) {
        var info = complete.dimensions().registrationInfo(key);

        helper.assertTrue(info.isPresent(), "the baked dimensions do not hold " + key.location());
        helper.assertTrue(info.get().lifecycle() == Lifecycle.stable(), "the lifecycle of " + key.location() + " is " + info.get().lifecycle());
        helper.assertTrue(complete.lifecycle() == Lifecycle.stable(), "the lifecycle of the baked dimensions is " + complete.lifecycle());
    }
}
