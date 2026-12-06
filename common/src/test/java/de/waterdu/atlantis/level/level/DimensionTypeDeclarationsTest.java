package de.waterdu.atlantis.level.level;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.OptionalLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link DimensionTypeDeclarations}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class DimensionTypeDeclarationsTest {

    private static final DimensionType TALL = new DimensionType(OptionalLong.of(6000L), true, false, false, true, 1.0, true, false, -64, 384, 384, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, 0.5F, new DimensionType.MonsterSettings(false, false, ConstantInt.ZERO, 0));

    /**
     * Removes the dimension types that a test declared.
     */
    @AfterEach
    void clear() {
        DimensionTypeDeclarations.clearForTesting();
    }

    /**
     * Encodes a dimension type in the format of the file.
     *
     * @param type the dimension type
     * @return the JSON object of the dimension type
     */
    private static JsonObject encode(DimensionType type) {
        return DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, type).getOrThrow().getAsJsonObject();
    }

    /**
     * Checks that a dimension type in the data pack format is parsed with all its values.
     */
    @Test
    void parsesADimensionType() {
        var root = new JsonObject();
        root.add("atlantis:tall", encode(TALL));

        var parsed = DimensionTypeDeclarations.parse(root.toString());

        assertThat(parsed).containsOnlyKeys(ResourceLocation.fromNamespaceAndPath("atlantis", "tall"));
        assertThat(parsed.get(ResourceLocation.fromNamespaceAndPath("atlantis", "tall"))).isEqualTo(TALL);
    }

    /**
     * Checks that a key without a namespace gets the {@code minecraft} namespace.
     */
    @Test
    void keyWithoutNamespaceUsesMinecraft() {
        var root = new JsonObject();
        root.add("tall", encode(TALL));

        assertThat(DimensionTypeDeclarations.parse(root.toString())).containsOnlyKeys(ResourceLocation.withDefaultNamespace("tall"));
    }

    /**
     * Checks that an entry that is not valid is skipped and the other entries are kept.
     */
    @Test
    void skipsEntriesThatAreNotValid() {
        var broken = encode(TALL);
        broken.remove("height");
        var root = new JsonObject();
        root.add("atlantis:broken", broken);
        root.add("Not A Key!", encode(TALL));
        root.add("atlantis:good", encode(TALL));

        assertThat(DimensionTypeDeclarations.parse(root.toString())).containsOnlyKeys(ResourceLocation.fromNamespaceAndPath("atlantis", "good"));
    }

    /**
     * Checks that text that is not valid JSON, or not a JSON object, gives no dimension types.
     */
    @Test
    void textThatIsNotAnObjectGivesNothing() {
        assertThat(DimensionTypeDeclarations.parse("{ not json")).isEmpty();
        assertThat(DimensionTypeDeclarations.parse("[]")).isEmpty();
        assertThat(DimensionTypeDeclarations.parse("\"text\"")).isEmpty();
    }

    /**
     * Checks that a missing file is created with an empty object.
     *
     * @param dir a temporary directory
     * @throws IOException if the file cannot be read
     */
    @Test
    void missingFileIsCreatedEmpty(@TempDir Path dir) throws IOException {
        var file = dir.resolve("atlantis").resolve(DimensionTypeDeclarations.FILE_NAME);

        assertThat(DimensionTypeDeclarations.readOrCreate(file)).isEmpty();
        assertThat(Files.readString(file).trim()).isEqualTo("{}");
    }

    /**
     * Checks that an existing file is read and not changed.
     *
     * @param dir a temporary directory
     * @throws IOException if the file cannot be written or read
     */
    @Test
    void existingFileIsReadAndNotChanged(@TempDir Path dir) throws IOException {
        var root = new JsonObject();
        root.add("atlantis:tall", encode(TALL));
        var file = dir.resolve(DimensionTypeDeclarations.FILE_NAME);
        Files.writeString(file, root.toString());

        assertThat(DimensionTypeDeclarations.readOrCreate(file)).containsOnlyKeys(ResourceLocation.fromNamespaceAndPath("atlantis", "tall"));
        assertThat(Files.readString(file)).isEqualTo(root.toString());
    }

    /**
     * Checks that a declaration from code gives the registry key, lowercases the key and refuses a duplicate.
     */
    @Test
    void declarationFromCode() {
        var key = AtlantisLevelRegistry.declareDimensionType("Atlantis_Test", "Tall", TALL);

        assertThat(key).isEqualTo(ResourceKey.create(Registries.DIMENSION_TYPE, ResourceLocation.fromNamespaceAndPath("atlantis_test", "tall")));
        assertThat(DimensionTypeDeclarations.declared()).containsEntry(key.location(), TALL);
        assertThatThrownBy(() -> AtlantisLevelRegistry.declareDimensionType("atlantis_test", "tall", TALL))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already declared");
    }

    /**
     * Checks that the example of {@code dimension_types.json} in {@code docs/RUNTIME_LEVELS.md} parses.
     */
    @Test
    void documentedExampleParses() {
        var json = """
                {
                  "atlantis:tall": {
                    "ultrawarm": false, "natural": true, "coordinate_scale": 1.0, "has_skylight": true, "has_ceiling": false,
                    "ambient_light": 0.0, "monster_spawn_light_level": 0, "monster_spawn_block_light_limit": 0, "piglin_safe": false,
                    "bed_works": true, "respawn_anchor_works": false, "has_raids": true,
                    "logical_height": 384, "min_y": -64, "height": 384,
                    "infiniburn": "#minecraft:infiniburn_overworld", "effects": "minecraft:overworld"
                  }
                }
                """;

        var parsed = DimensionTypeDeclarations.parse(json);

        assertThat(parsed).containsOnlyKeys(ResourceLocation.fromNamespaceAndPath("atlantis", "tall"));
        assertThat(parsed.get(ResourceLocation.fromNamespaceAndPath("atlantis", "tall")).height()).isEqualTo(384);
    }

    /**
     * Checks that two instances of a dimension type with the same values are the same type, although their
     * {@code UniformInt} values are not equal, and that a type with other values is not.
     */
    @Test
    void typesWithTheSameValuesAreTheSame() {
        var first = DimensionTypeDeclarationsTest.uniform(0.25F);
        var second = DimensionTypeDeclarationsTest.uniform(0.25F);

        assertThat(first).isNotEqualTo(second);
        assertThat(DimensionTypeDeclarations.sameType(first, second)).isTrue();
        assertThat(DimensionTypeDeclarations.sameType(first, DimensionTypeDeclarationsTest.uniform(0.5F))).isFalse();
    }

    /**
     * Checks that a copy is a new instance that encodes the same.
     */
    @Test
    void aCopyIsANewInstanceOfTheSameType() {
        var type = DimensionTypeDeclarationsTest.uniform(0.25F);

        var copy = DimensionTypeDeclarations.copyOf(type);

        assertThat(copy).isNotSameAs(type);
        assertThat(DimensionTypeDeclarations.sameType(copy, type)).isTrue();
    }

    /**
     * Creates a dimension type whose monster spawn light level is a new {@code UniformInt}.
     *
     * @param ambientLight the ambient light of the type
     * @return the dimension type
     */
    private static DimensionType uniform(float ambientLight) {
        return new DimensionType(OptionalLong.of(18000L), false, false, false, false, 1.0, true, false, -32, 288, 288, BlockTags.INFINIBURN_OVERWORLD, BuiltinDimensionTypes.OVERWORLD_EFFECTS, ambientLight, new DimensionType.MonsterSettings(false, false, UniformInt.of(0, 7), 0));
    }
}
