package de.waterdu.atlantis.gametest.event;

import com.mojang.serialization.Lifecycle;
import de.waterdu.atlantis.gametest.AtlantisGameTest;
import de.waterdu.atlantis.gametest.GameTestLevels;
import de.waterdu.atlantis.level.level.impl.AtlantisChunkGenerator;
import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

import java.util.List;

/**
 * GameTestLevels registers Atlantis levels through REGISTRY_INJECT before the server loads its registries.
 * A GameTest server builds its dimensions only from the flat preset. Thus, the server creates the level stem, but it
 * does not make a ServerLevel from it. A normal server makes the ServerLevel.
 */
public final class RegistryInjectGameTest {

    /**
     * Prevents instantiation.
     */
    private RegistryInjectGameTest() {}

    /**
     * Checks that the dimension type registry contains the injected dimension type and that the level holds it.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void dimensionTypeIsInjected(GameTestHelper helper) {
        var registry = helper.getLevel().getServer().registryAccess().registryOrThrow(Registries.DIMENSION_TYPE);
        var key = ResourceKey.create(Registries.DIMENSION_TYPE, GameTestLevels.INJECTED_KEY.location());

        helper.assertTrue(registry.containsKey(key), "dimension type was not injected");
        var holder = GameTestLevels.injected().dimensionType();
        helper.assertTrue(holder != null && holder.is(key), "the level's dimension type holder");
        helper.succeed();
    }

    /**
     * Checks that the level stem exists and has an {@link AtlantisChunkGenerator} and the dimension type of the level.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void levelStemIsBuiltWithItsGenerator(GameTestHelper helper) {
        var stem = GameTestLevels.injected().levelStem();

        helper.assertTrue(stem != null, "level stem was not injected");
        helper.assertTrue(stem.value().generator() instanceof AtlantisChunkGenerator, "level stem has the wrong generator");
        helper.assertTrue(stem.value().type() == GameTestLevels.injected().dimensionType(), "level stem has the wrong dimension type");
        helper.succeed();
    }

    /**
     * Checks that two levels with the unique dimension type have level stems of their own, and dimension types with
     * the same settings that the registry tells apart.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void uniqueLevelsHaveTheirOwnDimensionTypes(GameTestHelper helper) {
        var first = GameTestLevels.injected();
        var second = GameTestLevels.second();

        RegistryInjectGameTest.assertOwnInstances(helper, RegistryInjectGameTest.typeKey(GameTestLevels.INJECTED_KEY), RegistryInjectGameTest.typeKey(GameTestLevels.SECOND_KEY));
        helper.assertTrue(second.dimensionType() != null && second.dimensionType().is(GameTestLevels.SECOND_KEY.location()), "the dimension type holder of the second level");
        helper.assertTrue(second.levelStem() != null && second.levelStem().value() != first.levelStem().value(), "the second level has no level stem of its own");
        helper.assertTrue(second.levelStem().value().type() == second.dimensionType(), "the level stem of the second level has the wrong dimension type");
        helper.succeed();
    }

    /**
     * Checks that two levels whose dimension type function gives one shared instance have dimension types that the
     * registry tells apart.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void sharedFunctionValuesAreToldApart(GameTestHelper helper) {
        RegistryInjectGameTest.assertOwnInstances(helper, RegistryInjectGameTest.typeKey(GameTestLevels.SHARED_KEYS.get(0)), RegistryInjectGameTest.typeKey(GameTestLevels.SHARED_KEYS.get(1)));
        helper.succeed();
    }

    /**
     * Checks that the registry tells two declared dimension types with one shared instance apart.
     *
     * @param helper the helper of the running test
     */
    @AtlantisGameTest
    public static void sharedDeclarationsAreToldApart(GameTestHelper helper) {
        RegistryInjectGameTest.assertOwnInstances(helper, GameTestLevels.DECLARED_TYPE, GameTestLevels.DECLARED_AGAIN_TYPE);
        helper.succeed();
    }

    /**
     * Gets the key of the dimension type that is named after a level.
     *
     * @param level the key of the level
     * @return the key of the dimension type
     */
    private static ResourceKey<DimensionType> typeKey(ResourceKey<Level> level) {
        return ResourceKey.create(Registries.DIMENSION_TYPE, level.location());
    }

    /**
     * Checks that two dimension types have the same settings but not the same instance, and that the key, the ID and
     * the holder agree for each, also after the holder goes through the codec that packets use.
     *
     * @param helper the helper of the running test
     * @param first the key of the first dimension type
     * @param second the key of the second dimension type
     */
    private static void assertOwnInstances(GameTestHelper helper, ResourceKey<DimensionType> first, ResourceKey<DimensionType> second) {
        var access = helper.getLevel().getServer().registryAccess();
        var registry = access.registryOrThrow(Registries.DIMENSION_TYPE);
        for (var key : List.of(first, second)) {
            var holder = registry.getHolder(key).orElse(null);
            helper.assertTrue(holder != null, "the registry has no " + key.location());

            var value = holder.value();
            helper.assertTrue(key.location().equals(registry.getKey(value)), "getKey of " + key.location() + " gives " + registry.getKey(value));
            helper.assertTrue(registry.getHolder(registry.getId(value)).orElse(null) == holder, "getId of " + key.location() + " gives the ID of another entry");
            helper.assertTrue(registry.wrapAsHolder(value) == holder, "wrapAsHolder of " + key.location() + " gives another holder");

            var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), access);
            DimensionType.STREAM_CODEC.encode(buffer, holder);
            helper.assertTrue(DimensionType.STREAM_CODEC.decode(buffer).is(key), "a packet with " + key.location() + " gives another dimension type");
            helper.assertTrue(registry.registrationInfo(key).orElseThrow().lifecycle() == Lifecycle.stable(), key.location() + " is not stable");
        }

        helper.assertTrue(registry.getOrThrow(first) != registry.getOrThrow(second), first.location() + " and " + second.location() + " are one instance");
        helper.assertTrue(registry.getOrThrow(first).equals(registry.getOrThrow(second)), first.location() + " and " + second.location() + " have different settings");
    }
}
